package com.omnibackup.app.sync

import android.content.Context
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

data class ActiveBackupState(
    val isRunning: Boolean = false,
    val phase: String = "",
    val currentFileName: String? = null,
    val currentFileBytesUploaded: Long = 0L,
    val currentFileTotalBytes: Long = 0L,
    val completedInRun: Int = 0,
    val totalInRun: Int = 0,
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
    val failedCount: Int
)

class BackupEngine(
    private val context: Context,
    private val mediaDao: MediaItemDao,
    private val logDao: BackupLogDao,
    private val scanner: MediaScanner,
    private val apiClient: BackupApiClient
) {
    private val _activeState = MutableStateFlow(ActiveBackupState())
    val activeState: StateFlow<ActiveBackupState> = _activeState.asStateFlow()

    suspend fun runBackup(
        settings: BackupSettings,
        singleItemId: String? = null,
        onProgressNotification: (suspend (title: String, detail: String, progress: Int, max: Int) -> Unit)? = null
    ): BackupRunSummary = withContext(Dispatchers.IO) {
        if (!settings.isConfigured) {
            log(LogLevel.WARNING, LogCategory.SYSTEM, "Backup skipped: server URL is not configured")
            return@withContext BackupRunSummary(0, 0, 0)
        }

        _activeState.value = ActiveBackupState(isRunning = true, phase = "Scanning media folders...")
        onProgressNotification?.invoke("OmniBackup", "Scanning photos and videos...", 0, 0)

        var uploadedCount = 0
        var deduplicatedCount = 0
        var failedCount = 0

        try {
            // Step 1: Scan device media (unless uploading a single requested file)
            if (singleItemId == null) {
                scanner.scanAllMedia()
            }

            // Step 2: Check server connectivity
            val health = apiClient.healthCheck(settings.serverUrl, settings.apiKey)
            if (health.isFailure) {
                val err = health.exceptionOrNull()?.message ?: "Unable to reach server"
                log(LogLevel.ERROR, LogCategory.SYNC, "Server unreachable: $err")
                return@withContext BackupRunSummary(0, 0, 1)
            }

            // Step 3: Load pending items
            val queue: List<MediaItemEntity> = if (singleItemId != null) {
                listOfNotNull(mediaDao.getById(singleItemId))
            } else {
                mediaDao.getPendingForEnabledFolders()
            }

            if (queue.isEmpty()) {
                log(LogLevel.INFO, LogCategory.SYNC, "Everything is already backed up")
                return@withContext BackupRunSummary(0, 0, 0)
            }

            log(
                LogLevel.INFO,
                LogCategory.SYNC,
                "Starting backup of ${queue.size} pending item(s)"
            )

            // Step 4: Hash items that don't have a cached SHA-256 yet, then batch-check with server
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
                    failedCount++
                    mediaDao.updateUploadProgress(
                        id = item.id,
                        status = BackupStatus.FAILED,
                        uploadId = item.uploadId,
                        uploadedBytes = item.uploadedBytes,
                        errorMessage = "Read error: ${ex.message}"
                    )
                    log(LogLevel.ERROR, LogCategory.UPLOAD, "Failed to read ${item.displayName}", ex.message)
                    null
                }
                if (hash != null) {
                    hashedItems.add(item.copy(sha256 = hash))
                }
            }

            // Batch deduplication check with server (in chunks of 100 hashes)
            val serverStatusByHash = HashMap<String, com.omnibackup.app.data.api.CheckItemResult>()
            hashedItems.mapNotNull { it.sha256 }.distinct().chunked(100).forEach { hashBatch ->
                apiClient.checkHashes(settings.serverUrl, settings.apiKey, hashBatch)
                    .getOrNull()
                    ?.forEach { res -> serverStatusByHash[res.sha256] = res }
            }

            val toUpload = ArrayList<MediaItemEntity>()
            for (item in hashedItems) {
                val serverInfo = serverStatusByHash[item.sha256]
                if (serverInfo?.status == "backed_up") {
                    mediaDao.markBackedUp(
                        id = item.id,
                        backedUpAt = System.currentTimeMillis(),
                        serverPath = serverInfo.storedPath
                    )
                    deduplicatedCount++
                } else if (serverInfo?.status == "partial") {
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
                } else {
                    toUpload.add(item)
                }
            }

            if (deduplicatedCount > 0) {
                log(
                    LogLevel.SUCCESS,
                    LogCategory.SYNC,
                    "Skipped $deduplicatedCount file(s) already on server (deduplicated)"
                )
            }

            // Step 5: Upload remaining files with resumable chunked transfers
            val chunkSizeBytes = settings.chunkSizeKb.coerceIn(256, 8192) * 1024
            for ((idx, item) in toUpload.withIndex()) {
                currentCoroutineContext().ensureActive()
                val ok = uploadSingleItemResumable(
                    item = item,
                    settings = settings,
                    chunkSizeBytes = chunkSizeBytes,
                    index = idx,
                    total = toUpload.size,
                    onProgressNotification = onProgressNotification
                )
                if (ok) uploadedCount++ else failedCount++
            }

            log(
                if (failedCount == 0) LogLevel.SUCCESS else LogLevel.WARNING,
                LogCategory.SYNC,
                "Backup finished: $uploadedCount uploaded, $deduplicatedCount already on server, $failedCount failed"
            )
            logDao.pruneOld()

            return@withContext BackupRunSummary(uploadedCount, deduplicatedCount, failedCount)
        } catch (ce: CancellationException) {
            log(LogLevel.INFO, LogCategory.SYNC, "Backup paused/cancelled — progress saved for resume")
            throw ce
        } finally {
            _activeState.value = ActiveBackupState(isRunning = false)
        }
    }

    private suspend fun uploadSingleItemResumable(
        item: MediaItemEntity,
        settings: BackupSettings,
        chunkSizeBytes: Int,
        index: Int,
        total: Int,
        onProgressNotification: (suspend (title: String, detail: String, progress: Int, max: Int) -> Unit)?
    ): Boolean {
        val hash = item.sha256 ?: return false

        // Initiate or resume session on server
        val createRes = apiClient.createOrResumeUpload(
            baseUrl = settings.serverUrl,
            apiKey = settings.apiKey,
            req = CreateUploadRequest(
                sha256 = hash,
                filename = item.displayName,
                relativePath = item.relativePath,
                size = item.sizeBytes,
                mimeType = item.mimeType,
                modifiedAt = item.dateModified
            )
        ).getOrElse { ex ->
            mediaDao.updateUploadProgress(
                id = item.id,
                status = BackupStatus.FAILED,
                uploadId = item.uploadId,
                uploadedBytes = item.uploadedBytes,
                errorMessage = ex.message
            )
            log(LogLevel.ERROR, LogCategory.UPLOAD, "Could not start upload for ${item.displayName}", ex.message)
            return false
        }

        if (createRes.status == "already_exists") {
            mediaDao.markBackedUp(item.id, System.currentTimeMillis(), createRes.storedPath)
            log(LogLevel.INFO, LogCategory.UPLOAD, "${item.displayName} already exists on server")
            return true
        }

        val uploadId = createRes.uploadId ?: run {
            mediaDao.updateUploadProgress(item.id, BackupStatus.FAILED, null, 0L, "Server returned empty upload ID")
            return false
        }

        var currentOffset = createRes.offset
        val resumedFrom = if (createRes.status == "resuming" && currentOffset > 0L) currentOffset else 0L
        if (resumedFrom > 0L) {
            log(
                LogLevel.INFO,
                LogCategory.UPLOAD,
                "Resuming ${item.displayName} from ${formatBytes(resumedFrom)} / ${formatBytes(item.sizeBytes)}"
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

        while (currentOffset < item.sizeBytes) {
            currentCoroutineContext().ensureActive()

            _activeState.value = ActiveBackupState(
                isRunning = true,
                phase = if (resumedFrom > 0L) "Resuming upload (${index + 1}/$total)" else "Uploading (${index + 1}/$total)",
                currentFileName = item.displayName,
                currentFileBytesUploaded = currentOffset,
                currentFileTotalBytes = item.sizeBytes,
                completedInRun = index,
                totalInRun = total,
                resumedFromOffset = resumedFrom
            )

            val pct = if (item.sizeBytes > 0) ((currentOffset * 100) / item.sizeBytes).toInt() else 0
            onProgressNotification?.invoke(
                "Backing up (${index + 1}/$total)",
                "${item.displayName} • ${formatBytes(currentOffset)} / ${formatBytes(item.sizeBytes)}",
                pct,
                100
            )

            // Read exact chunk starting at currentOffset
            val bytesRead = try {
                HashingUtil.openInputStream(context, item.contentUri).use { stream ->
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
                mediaDao.updateUploadProgress(
                    id = item.id,
                    status = BackupStatus.FAILED,
                    uploadId = uploadId,
                    uploadedBytes = currentOffset,
                    errorMessage = "File read error: ${ex.message}"
                )
                log(LogLevel.ERROR, LogCategory.UPLOAD, "Read error on ${item.displayName}", ex.message)
                return false
            }

            if (bytesRead <= 0) {
                mediaDao.updateUploadProgress(
                    id = item.id,
                    status = BackupStatus.FAILED,
                    uploadId = uploadId,
                    uploadedBytes = currentOffset,
                    errorMessage = "Unexpected end of file at offset $currentOffset"
                )
                return false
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
                // Save current progress so next run resumes cleanly from here!
                mediaDao.updateUploadProgress(
                    id = item.id,
                    status = BackupStatus.FAILED,
                    uploadId = uploadId,
                    uploadedBytes = currentOffset,
                    errorMessage = "Interrupted at ${formatBytes(currentOffset)}: $errMsg"
                )
                log(
                    LogLevel.WARNING,
                    LogCategory.UPLOAD,
                    "Upload interrupted for ${item.displayName} at ${formatBytes(currentOffset)} (will resume)",
                    errMsg
                )
                return false
            }

            when (val res = patchResult.getOrThrow()) {
                is PatchResult.InProgress -> {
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
                    mediaDao.markBackedUp(item.id, System.currentTimeMillis(), res.storedPath)
                    _activeState.value = _activeState.value.copy(
                        currentFileBytesUploaded = item.sizeBytes,
                        completedInRun = index + 1
                    )
                    log(
                        LogLevel.SUCCESS,
                        LogCategory.UPLOAD,
                        "Backed up ${item.displayName} (${formatBytes(item.sizeBytes)})",
                        res.storedPath?.let { "Saved to $it" }
                    )
                    return true
                }
                is PatchResult.OffsetConflict -> {
                    // Self-heal by seeking to exact byte offset reported by the server!
                    retries++
                    if (retries > 3) {
                        mediaDao.updateUploadProgress(
                            id = item.id,
                            status = BackupStatus.FAILED,
                            uploadId = uploadId,
                            uploadedBytes = res.serverOffset,
                            errorMessage = "Repeated offset conflict"
                        )
                        return false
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
                    mediaDao.updateUploadProgress(
                        id = item.id,
                        status = BackupStatus.FAILED,
                        uploadId = null,
                        uploadedBytes = 0L,
                        errorMessage = res.message
                    )
                    log(LogLevel.ERROR, LogCategory.UPLOAD, "Checksum mismatch for ${item.displayName}", res.message)
                    return false
                }
                is PatchResult.NotFound -> {
                    mediaDao.updateUploadProgress(
                        id = item.id,
                        status = BackupStatus.FAILED,
                        uploadId = null,
                        uploadedBytes = 0L,
                        errorMessage = res.message
                    )
                    log(LogLevel.WARNING, LogCategory.UPLOAD, "Upload session expired for ${item.displayName}", res.message)
                    return false
                }
            }
        }

        return true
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
