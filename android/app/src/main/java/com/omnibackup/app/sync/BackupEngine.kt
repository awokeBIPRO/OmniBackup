package com.omnibackup.app.sync

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.BatteryManager
import com.omnibackup.app.data.api.BackupApiClient
import com.omnibackup.app.data.api.CreateUploadRequest
import com.omnibackup.app.data.api.PatchResult
import com.omnibackup.app.data.db.BackupLogDao
import com.omnibackup.app.data.db.BackupLogEntity
import com.omnibackup.app.data.db.BackupStatus
import com.omnibackup.app.data.db.LogCategory
import com.omnibackup.app.data.db.LogLevel
import com.omnibackup.app.data.db.MediaItemDao
import com.omnibackup.app.data.db.MediaItemEntity
import com.omnibackup.app.data.prefs.BackupSettings
import com.omnibackup.app.data.prefs.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.min

data class ActiveBackupState(
    val isRunning: Boolean = false,
    val phase: String = "",
    val currentFileName: String? = null,
    val currentFileBytesUploaded: Long = 0L,
    val currentFileTotalBytes: Long = 0L,
    val completedInRun: Int = 0,
    val totalInRun: Int = 0,
    val activeWorkers: Int = 0,
    val resumedFromOffset: Long = 0L
) {
    val fileProgress: Float
        get() = if (currentFileTotalBytes > 0L) {
            (currentFileBytesUploaded.toFloat() / currentFileTotalBytes.toFloat()).coerceIn(0f, 1f)
        } else 0f
}

data class BackupRunSummary(
    val uploadedCount: Int,
    val deduplicatedCount: Int,
    val failedCount: Int,
    val serverUnreachable: Boolean = false,
    val remainingPending: Int = 0
)

class BackupEngine(
    private val context: Context,
    private val mediaDao: MediaItemDao,
    private val logDao: BackupLogDao,
    private val scanner: MediaScanner,
    private val apiClient: BackupApiClient,
    private val transcoder: VideoTranscoder,
    private val settingsRepository: SettingsRepository
) {
    private val _activeState = MutableStateFlow(ActiveBackupState())
    val activeState: StateFlow<ActiveBackupState> = _activeState.asStateFlow()

    // Prevent two overlapping backup runs from running concurrently
    private val runMutex = Mutex()

    suspend fun runBackup(
        settings: BackupSettings,
        singleItemId: String? = null,
        ignoreBackoff: Boolean = false,
        onProgressNotification: (suspend (title: String, detail: String, progress: Int, max: Int) -> Unit)? = null
    ): BackupRunSummary = withContext(Dispatchers.IO) {
        if (!runMutex.tryLock()) {
            return@withContext BackupRunSummary(0, 0, 0)
        }

        val startTimeMs = System.currentTimeMillis()
        val startBattery = readBatteryInfo()
        val bytesUploadedInRun = AtomicLong(0L)
        val videosTranscodedInRun = AtomicInteger(0)
        val uploadedCount = AtomicInteger(0)
        val deduplicatedCount = AtomicInteger(0)
        val failedCount = AtomicInteger(0)

        try {
            if (!settings.isConfigured) {
                log(LogLevel.WARNING, LogCategory.SYSTEM, "Backup skipped: server URL is not configured")
                return@withContext BackupRunSummary(0, 0, 0)
            }

            _activeState.value = ActiveBackupState(isRunning = true, phase = "Scanning folders...")
            onProgressNotification?.invoke("OmniBackup", "Scanning folders & custom directories...", 0, 0)

            // Step 1: Always scan locally even if server is offline — queues everything safely in Room DB!
            if (singleItemId == null) {
                scanner.scanAllMedia()
            }

            // Step 2: Load due items (respecting per-item exponential backoff unless manual override)
            val queue: List<MediaItemEntity> = if (singleItemId != null) {
                listOfNotNull(mediaDao.getById(singleItemId))
            } else {
                mediaDao.getPendingForEnabledFolders(
                    nowMillis = System.currentTimeMillis(),
                    ignoreBackoff = ignoreBackoff
                )
            }

            if (queue.isEmpty()) {
                val totalPending = mediaDao.countPendingForEnabledFolders()
                if (totalPending > 0) {
                    log(
                        LogLevel.INFO,
                        LogCategory.SYNC,
                        "$totalPending file(s) waiting in backoff queue for retry"
                    )
                }
                return@withContext BackupRunSummary(0, 0, 0, remainingPending = totalPending)
            }

            // Step 3: Probe server health BEFORE draining (prevents hammering an offline server!)
            _activeState.value = _activeState.value.copy(phase = "Checking server availability...")
            val health = apiClient.healthCheck(settings.serverUrl, settings.apiKey)
            if (health.isFailure) {
                val err = health.exceptionOrNull()?.message ?: "Server unreachable"
                log(
                    LogLevel.WARNING,
                    LogCategory.SYNC,
                    "Server offline — ${queue.size} file(s) safely queued for later drain",
                    err
                )
                return@withContext BackupRunSummary(
                    uploadedCount = 0,
                    deduplicatedCount = 0,
                    failedCount = 0,
                    serverUnreachable = true,
                    remainingPending = queue.size
                )
            }

            log(
                LogLevel.INFO,
                LogCategory.SYNC,
                "Draining ${queue.size} queued file(s) (concurrency: ${settings.maxConcurrentUploads})"
            )

            // Step 4: Fingerprint unhashed items & batch deduplicate against server
            _activeState.value = _activeState.value.copy(
                phase = "Checking server for duplicates...",
                totalInRun = queue.size
            )

            val hashedItems = ArrayList<MediaItemEntity>(queue.size)
            for ((index, item) in queue.withIndex()) {
                currentCoroutineContext().ensureActive()
                val hash = item.sha256 ?: runCatching {
                    _activeState.value = _activeState.value.copy(
                        phase = "Fingerprinting (${index + 1}/${queue.size})...",
                        currentFileName = item.displayName
                    )
                    HashingUtil.sha256(context, item.contentUri).also { h ->
                        mediaDao.updateHash(item.id, h)
                    }
                }.getOrElse { ex ->
                    failedCount.incrementAndGet()
                    recordBackoffFailure(item, item.uploadId, item.uploadedBytes, "Read error: ${ex.message}")
                    log(LogLevel.ERROR, LogCategory.UPLOAD, "Failed to read ${item.displayName}", ex.message)
                    null
                }
                if (hash != null) {
                    hashedItems.add(item.copy(sha256 = hash))
                }
            }

            val serverStatusByHash = HashMap<String, com.omnibackup.app.data.api.CheckItemResult>()
            hashedItems.mapNotNull { it.sha256 }.distinct().chunked(100).forEach { hashBatch ->
                apiClient.checkHashes(settings.serverUrl, settings.apiKey, hashBatch)
                    .getOrNull()
                    ?.forEach { res -> serverStatusByHash[res.sha256] = res }
            }

            val toUpload = ArrayList<MediaItemEntity>()
            for (item in hashedItems) {
                val serverInfo = serverStatusByHash[item.sha256]
                when (serverInfo?.status) {
                    "backed_up" -> {
                        mediaDao.markBackedUp(
                            id = item.id,
                            backedUpAt = System.currentTimeMillis(),
                            serverPath = serverInfo.storedPath
                        )
                        deduplicatedCount.incrementAndGet()
                    }
                    "partial" -> {
                        val updated = item.copy(
                            uploadId = serverInfo.uploadId,
                            uploadedBytes = serverInfo.offset
                        )
                        mediaDao.updateUploadProgress(
                            id = item.id,
                            status = BackupStatus.PENDING,
                            uploadId = serverInfo.uploadId,
                            uploadedBytes = serverInfo.offset,
                            errorMessage = null
                        )
                        toUpload.add(updated)
                    }
                    else -> toUpload.add(item)
                }
            }

            if (deduplicatedCount.get() > 0) {
                log(
                    LogLevel.SUCCESS,
                    LogCategory.SYNC,
                    "Skipped ${deduplicatedCount.get()} file(s) already on server (deduplicated)"
                )
            }

            // Step 5: Polite concurrent draining with bounded semaphore + circuit breaker
            val concurrency = settings.maxConcurrentUploads.coerceIn(1, 4)
            val uploadSemaphore = Semaphore(concurrency)
            // Serialize hardware video transcoding (only 1 video transcodes at a time to protect battery & thermals)
            val transcodeSemaphore = Semaphore(1)
            val chunkSizeBytes = settings.chunkSizeKb.coerceIn(256, 8192) * 1024
            val consecutiveServerFailures = AtomicInteger(0)
            val circuitBroken = AtomicBoolean(false)
            val activeWorkers = AtomicInteger(0)
            val doneCounter = AtomicInteger(0)
            val isLargeBacklog = toUpload.size > 15

            supervisorScope {
                val jobs = toUpload.map { item ->
                    async(Dispatchers.IO) {
                        uploadSemaphore.withPermit {
                            if (circuitBroken.get()) return@withPermit
                            currentCoroutineContext().ensureActive()

                            // Polite breather when draining a big offline backlog so VPS/NAS stays responsive
                            if (isLargeBacklog) {
                                delay(300L)
                            }

                            val workersNow = activeWorkers.incrementAndGet()
                            try {
                                val outcome = uploadSingleItemResumable(
                                    item = item,
                                    settings = settings,
                                    chunkSizeBytes = chunkSizeBytes,
                                    completedSoFar = doneCounter.get(),
                                    total = toUpload.size,
                                    activeWorkerCount = workersNow,
                                    transcodeSemaphore = transcodeSemaphore,
                                    bytesCounter = bytesUploadedInRun,
                                    transcodedCounter = videosTranscodedInRun,
                                    onProgressNotification = onProgressNotification
                                )

                                val doneNow = doneCounter.incrementAndGet()
                                _activeState.value = _activeState.value.copy(
                                    completedInRun = doneNow,
                                    totalInRun = toUpload.size
                                )

                                when (outcome) {
                                    UploadOutcome.SUCCESS -> {
                                        uploadedCount.incrementAndGet()
                                        consecutiveServerFailures.set(0)
                                    }
                                    UploadOutcome.TRANSIENT_FAILURE -> {
                                        failedCount.incrementAndGet()
                                        val streak = consecutiveServerFailures.incrementAndGet()
                                        if (streak >= 3 && circuitBroken.compareAndSet(false, true)) {
                                            log(
                                                LogLevel.WARNING,
                                                LogCategory.SYNC,
                                                "Server looks flaky (3 consecutive failures) — pausing drain politely and retrying later with backoff"
                                            )
                                        }
                                    }
                                    UploadOutcome.LOCAL_FAILURE -> {
                                        failedCount.incrementAndGet()
                                    }
                                }
                            } finally {
                                activeWorkers.decrementAndGet()
                            }
                        }
                    }
                }
                jobs.awaitAll()
            }

            val remaining = mediaDao.countPendingForEnabledFolders()
            log(
                if (failedCount.get() == 0 && !circuitBroken.get()) LogLevel.SUCCESS else LogLevel.WARNING,
                LogCategory.SYNC,
                "Backup run complete: ${uploadedCount.get()} uploaded, ${deduplicatedCount.get()} already on server, ${failedCount.get()} deferred ($remaining remaining)"
            )
            logDao.pruneOld()

            return@withContext BackupRunSummary(
                uploadedCount = uploadedCount.get(),
                deduplicatedCount = deduplicatedCount.get(),
                failedCount = failedCount.get(),
                serverUnreachable = circuitBroken.get(),
                remainingPending = remaining
            )
        } catch (ce: CancellationException) {
            log(LogLevel.INFO, LogCategory.SYNC, "Backup paused — all chunk progress saved for seamless resume")
            throw ce
        } finally {
            // Record daily battery & upload telemetry
            val elapsedMs = (System.currentTimeMillis() - startTimeMs).coerceAtLeast(0L)
            val endBattery = readBatteryInfo()
            val batteryDrop = if (!startBattery.isCharging && !endBattery.isCharging && startBattery.levelPct >= 0 && endBattery.levelPct >= 0) {
                (startBattery.levelPct - endBattery.levelPct).coerceAtLeast(0)
            } else 0
            if (bytesUploadedInRun.get() > 0L || uploadedCount.get() > 0 || elapsedMs > 3_000L) {
                runCatching {
                    settingsRepository.recordRunTelemetry(
                        activeMs = elapsedMs,
                        bytesUploaded = bytesUploadedInRun.get(),
                        filesUploaded = uploadedCount.get(),
                        videosTranscoded = videosTranscodedInRun.get(),
                        batteryDropPct = batteryDrop
                    )
                }
            }
            _activeState.value = ActiveBackupState(isRunning = false)
            runMutex.unlock()
        }
    }

    private enum class UploadOutcome {
        SUCCESS,
        TRANSIENT_FAILURE,
        LOCAL_FAILURE
    }

    private suspend fun uploadSingleItemResumable(
        item: MediaItemEntity,
        settings: BackupSettings,
        chunkSizeBytes: Int,
        completedSoFar: Int,
        total: Int,
        activeWorkerCount: Int,
        transcodeSemaphore: Semaphore,
        bytesCounter: AtomicLong,
        transcodedCounter: AtomicInteger,
        onProgressNotification: (suspend (title: String, detail: String, progress: Int, max: Int) -> Unit)?
    ): UploadOutcome {
        val originalHash = item.sha256 ?: return UploadOutcome.LOCAL_FAILURE

        // Optional video transcoding for large videos (keeps untouched original on phone!)
        var uploadSourceUri = item.contentUri
        var uploadHash = originalHash
        var uploadOriginalHash: String? = null
        var uploadSize = item.sizeBytes
        var uploadFilename = item.displayName
        var uploadMimeType = item.mimeType
        var transcodedFile: File? = null

        val minTranscodeBytes = settings.transcodeMinSizeMb.toLong() * 1024L * 1024L
        if (settings.transcodeLargeVideos && item.isVideo && item.sizeBytes >= minTranscodeBytes) {
            transcodeSemaphore.withPermit {
                currentCoroutineContext().ensureActive()
                _activeState.value = _activeState.value.copy(
                    isRunning = true,
                    phase = "Transcoding video (${settings.transcodeMaxHeight}p)...",
                    currentFileName = item.displayName,
                    activeWorkers = activeWorkerCount
                )
                onProgressNotification?.invoke(
                    "Transcoding video (${completedSoFar + 1}/$total)",
                    "${item.displayName} → ${settings.transcodeMaxHeight}p (original kept on phone)",
                    0,
                    0
                )

                val result = transcoder.transcodeIfSmaller(
                    sourceUriString = item.contentUri,
                    originalSizeBytes = item.sizeBytes,
                    originalHash = originalHash,
                    maxHeight = settings.transcodeMaxHeight
                )
                if (result != null) {
                    transcodedFile = result.file
                    uploadSourceUri = Uri.fromFile(result.file).toString()
                    uploadHash = result.sha256
                    uploadOriginalHash = originalHash
                    uploadSize = result.sizeBytes
                    uploadMimeType = "video/mp4"
                    val base = item.displayName.substringBeforeLast('.')
                    uploadFilename = "$base.mp4"
                    transcodedCounter.incrementAndGet()
                    log(
                        LogLevel.INFO,
                        LogCategory.UPLOAD,
                        "Transcoded ${item.displayName}: ${formatBytes(item.sizeBytes)} → ${formatBytes(result.sizeBytes)} (original preserved on phone)"
                    )
                } else {
                    log(
                        LogLevel.INFO,
                        LogCategory.UPLOAD,
                        "Uploading original ${item.displayName} (already compact or transcode skipped)"
                    )
                }
            }
        }

        // Initiate or resume session on server
        val createRes = apiClient.createOrResumeUpload(
            baseUrl = settings.serverUrl,
            apiKey = settings.apiKey,
            req = CreateUploadRequest(
                sha256 = uploadHash,
                originalSha256 = uploadOriginalHash,
                filename = uploadFilename,
                relativePath = item.relativePath,
                size = uploadSize,
                mimeType = uploadMimeType,
                modifiedAt = item.dateModified
            )
        ).getOrElse { ex ->
            recordBackoffFailure(item, item.uploadId, item.uploadedBytes, ex.message)
            log(LogLevel.WARNING, LogCategory.UPLOAD, "Deferred ${item.displayName} (will retry with backoff)", ex.message)
            return UploadOutcome.TRANSIENT_FAILURE
        }

        if (createRes.status == "already_exists") {
            transcoder.cleanupFile(transcodedFile)
            mediaDao.markBackedUp(
                id = item.id,
                backedUpAt = System.currentTimeMillis(),
                serverPath = createRes.storedPath,
                wasTranscoded = transcodedFile != null,
                transcodedBytes = transcodedFile?.length()
            )
            log(LogLevel.INFO, LogCategory.UPLOAD, "${item.displayName} already exists on server")
            return UploadOutcome.SUCCESS
        }

        val uploadId = createRes.uploadId ?: run {
            recordBackoffFailure(item, null, 0L, "Server returned empty upload ID")
            return UploadOutcome.TRANSIENT_FAILURE
        }

        var currentOffset = createRes.offset
        val resumedFrom = if (createRes.status == "resuming" && currentOffset > 0L) currentOffset else 0L
        if (resumedFrom > 0L) {
            log(
                LogLevel.INFO,
                LogCategory.UPLOAD,
                "Resuming ${item.displayName} from ${formatBytes(resumedFrom)} / ${formatBytes(uploadSize)}"
            )
        }

        mediaDao.updateUploadProgress(
            id = item.id,
            status = BackupStatus.UPLOADING,
            uploadId = uploadId,
            uploadedBytes = currentOffset,
            errorMessage = null
        )

        var retries = 0
        val buffer = ByteArray(chunkSizeBytes)

        while (currentOffset < uploadSize) {
            currentCoroutineContext().ensureActive()

            _activeState.value = ActiveBackupState(
                isRunning = true,
                phase = if (resumedFrom > 0L) "Resuming (${completedSoFar + 1}/$total)" else "Uploading (${completedSoFar + 1}/$total)",
                currentFileName = item.displayName,
                currentFileBytesUploaded = currentOffset,
                currentFileTotalBytes = uploadSize,
                completedInRun = completedSoFar,
                totalInRun = total,
                activeWorkers = activeWorkerCount,
                resumedFromOffset = resumedFrom
            )

            val pct = if (uploadSize > 0) ((currentOffset * 100) / uploadSize).toInt() else 0
            onProgressNotification?.invoke(
                "Backing up (${completedSoFar + 1}/$total • ${activeWorkerCount}x)",
                "${item.displayName} • ${formatBytes(currentOffset)} / ${formatBytes(uploadSize)}",
                pct,
                100
            )

            val bytesRead = try {
                HashingUtil.openInputStream(context, uploadSourceUri).use { stream ->
                    HashingUtil.skipFully(stream, currentOffset)
                    var totalRead = 0
                    while (totalRead < buffer.size) {
                        val n = stream.read(buffer, totalRead, buffer.size - totalRead)
                        if (n <= 0) break
                        totalRead += n
                    }
                    totalRead
                }
            } catch (ex: Exception) {
                recordBackoffFailure(item, uploadId, currentOffset, "File read error: ${ex.message}")
                log(LogLevel.ERROR, LogCategory.UPLOAD, "Read error on ${item.displayName}", ex.message)
                return UploadOutcome.LOCAL_FAILURE
            }

            if (bytesRead <= 0) {
                recordBackoffFailure(item, uploadId, currentOffset, "Unexpected EOF at offset $currentOffset")
                return UploadOutcome.LOCAL_FAILURE
            }

            val patchResult = apiClient.uploadChunk(
                baseUrl = settings.serverUrl,
                apiKey = settings.apiKey,
                uploadId = uploadId,
                offset = currentOffset,
                chunkBytes = buffer,
                length = bytesRead
            )

            if (patchResult.isFailure) {
                val errMsg = patchResult.exceptionOrNull()?.message ?: "Network error"
                // Keep transcoded temp file + server .part offset so next retry resumes cleanly!
                recordBackoffFailure(
                    item = item,
                    uploadId = uploadId,
                    uploadedBytes = currentOffset,
                    errorMessage = "Interrupted at ${formatBytes(currentOffset)}: $errMsg"
                )
                log(
                    LogLevel.WARNING,
                    LogCategory.UPLOAD,
                    "Interrupted ${item.displayName} at ${formatBytes(currentOffset)} — will resume with backoff",
                    errMsg
                )
                return UploadOutcome.TRANSIENT_FAILURE
            }

            when (val res = patchResult.getOrThrow()) {
                is PatchResult.InProgress -> {
                    val delta = (res.newOffset - currentOffset).coerceAtLeast(0L)
                    bytesCounter.addAndGet(delta)
                    currentOffset = res.newOffset
                    retries = 0
                    mediaDao.updateUploadProgress(
                        id = item.id,
                        status = BackupStatus.UPLOADING,
                        uploadId = uploadId,
                        uploadedBytes = currentOffset,
                        errorMessage = null
                    )
                }
                is PatchResult.Completed -> {
                    bytesCounter.addAndGet(bytesRead.toLong())
                    val wasTranscoded = transcodedFile != null
                    val finalTranscodedSize = transcodedFile?.length()
                    transcoder.cleanupFile(transcodedFile)
                    mediaDao.markBackedUp(
                        id = item.id,
                        backedUpAt = System.currentTimeMillis(),
                        serverPath = res.storedPath,
                        wasTranscoded = wasTranscoded,
                        transcodedBytes = finalTranscodedSize
                    )
                    log(
                        LogLevel.SUCCESS,
                        LogCategory.UPLOAD,
                        "Backed up ${item.displayName} (${formatBytes(uploadSize)}${if (wasTranscoded) ", transcoded" else ""})",
                        res.storedPath?.let { "Saved to $it" }
                    )
                    return UploadOutcome.SUCCESS
                }
                is PatchResult.OffsetConflict -> {
                    retries++
                    if (retries > 3) {
                        recordBackoffFailure(item, uploadId, res.serverOffset, "Repeated offset conflict")
                        return UploadOutcome.TRANSIENT_FAILURE
                    }
                    currentOffset = res.serverOffset
                    mediaDao.updateUploadProgress(
                        id = item.id,
                        status = BackupStatus.UPLOADING,
                        uploadId = uploadId,
                        uploadedBytes = currentOffset,
                        errorMessage = null
                    )
                }
                is PatchResult.HashMismatch -> {
                    transcoder.cleanupFile(transcodedFile)
                    recordBackoffFailure(item, null, 0L, res.message)
                    log(LogLevel.ERROR, LogCategory.UPLOAD, "Checksum mismatch for ${item.displayName}", res.message)
                    return UploadOutcome.TRANSIENT_FAILURE
                }
                is PatchResult.NotFound -> {
                    recordBackoffFailure(item, null, 0L, res.message)
                    log(LogLevel.WARNING, LogCategory.UPLOAD, "Upload session expired for ${item.displayName}", res.message)
                    return UploadOutcome.TRANSIENT_FAILURE
                }
            }
        }

        transcoder.cleanupFile(transcodedFile)
        return UploadOutcome.SUCCESS
    }

    private suspend fun recordBackoffFailure(
        item: MediaItemEntity,
        uploadId: String?,
        uploadedBytes: Long,
        errorMessage: String?
    ) {
        val nextAttempt = item.retryCount + 1
        // Exponential backoff: 30s, 1m, 2m, 4m, 8m, 16m, ... capped at 6 hours (never drops the file!)
        val backoffSec = min(30L * (1L shl (nextAttempt - 1).coerceAtMost(10)), 6L * 3600L)
        val nextRetryAt = System.currentTimeMillis() + backoffSec * 1000L
        mediaDao.recordRetryFailure(
            id = item.id,
            uploadId = uploadId,
            uploadedBytes = uploadedBytes,
            retryCount = nextAttempt,
            nextRetryAt = nextRetryAt,
            errorMessage = errorMessage
        )
    }

    private data class BatterySnapshot(val levelPct: Int, val isCharging: Boolean)

    private fun readBatteryInfo(): BatterySnapshot {
        return runCatching {
            val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
            val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
            val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL
            val pct = if (level >= 0 && scale > 0) (level * 100) / scale else -1
            BatterySnapshot(pct, charging)
        }.getOrDefault(BatterySnapshot(-1, false))
    }

    private suspend fun log(level: LogLevel, category: LogCategory, message: String, details: String? = null) {
        logDao.insert(
            BackupLogEntity(
                level = level,
                category = category,
                message = message,
                details = details
            )
        )
    }

    companion object {
        fun formatBytes(bytes: Long): String {
            if (bytes < 1024) return "$bytes B"
            val kb = bytes / 1024.0
            if (kb < 1024) return "%.1f KB".format(kb)
            val mb = kb / 1024.0
            if (mb < 1024) return "%.1f MB".format(mb)
            val gb = mb / 1024.0
            return "%.2f GB".format(gb)
        }
    }
}
