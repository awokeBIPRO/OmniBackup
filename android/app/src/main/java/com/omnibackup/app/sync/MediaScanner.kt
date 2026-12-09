package com.omnibackup.app.sync

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.documentfile.provider.DocumentFile
import com.omnibackup.app.data.db.BackupLogDao
import com.omnibackup.app.data.db.BackupLogEntity
import com.omnibackup.app.data.db.BackupStatus
import com.omnibackup.app.data.db.FolderRuleDao
import com.omnibackup.app.data.db.FolderRuleEntity
import com.omnibackup.app.data.db.LogCategory
import com.omnibackup.app.data.db.LogLevel
import com.omnibackup.app.data.db.MediaItemDao
import com.omnibackup.app.data.db.MediaItemEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

data class ScanResult(
    val totalDiscovered: Int,
    val newItems: Int,
    val removedItems: Int,
    val foldersDiscovered: Int
)

class MediaScanner(
    private val context: Context,
    private val mediaDao: MediaItemDao,
    private val folderDao: FolderRuleDao,
    private val logDao: BackupLogDao
) {
    private val mediaExtensions = setOf(
        "jpg", "jpeg", "png", "webp", "heic", "heif", "gif", "dng", "raw", "bmp", "avif",
        "mp4", "mkv", "mov", "avi", "3gp", "webm", "m4v"
    )
    private val videoExtensions = setOf("mp4", "mkv", "mov", "avi", "3gp", "webm", "m4v")

    suspend fun addCustomFolder(treeUri: Uri): FolderRuleEntity = withContext(Dispatchers.IO) {
        val doc = DocumentFile.fromTreeUri(context, treeUri)
        val displayName = doc?.name?.takeIf { it.isNotBlank() }
            ?: deriveFolderLabelFromTreeUri(treeUri)
        val folderKey = deriveFolderKeyFromTreeUri(treeUri, displayName)

        val rule = FolderRuleEntity(
            folderKey = folderKey,
            displayName = displayName,
            enabled = true,
            isAppMedia = false,
            itemCount = 0,
            isCustomFolder = true,
            treeUri = treeUri.toString()
        )
        folderDao.upsert(rule)
        logDao.insert(
            BackupLogEntity(
                level = LogLevel.INFO,
                category = LogCategory.SYSTEM,
                message = "Added custom folder: $displayName",
                details = folderKey
            )
        )
        rule
    }

    suspend fun removeCustomFolder(folderKey: String) = withContext(Dispatchers.IO) {
        folderDao.deleteByKey(folderKey)
        mediaDao.deleteByFolderKey(folderKey)
        logDao.insert(
            BackupLogEntity(
                level = LogLevel.INFO,
                category = LogCategory.SYSTEM,
                message = "Removed custom folder: $folderKey"
            )
        )
    }

    suspend fun scanAllMedia(): ScanResult = withContext(Dispatchers.IO) {
        val existingById = mediaDao.getAllSnapshot().associateBy { it.id }
        val existingFolders = folderDao.getAllSnapshot().associateBy { it.folderKey }

        val discovered = LinkedHashMap<String, MediaItemEntity>()
        val seenFileKeys = HashSet<String>()

        // 1. Scan MediaStore Images
        scanMediaStoreCollection(
            collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            isVideo = false,
            existingById = existingById,
            discovered = discovered,
            seenFileKeys = seenFileKeys
        )

        // 2. Scan MediaStore Videos
        scanMediaStoreCollection(
            collection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            isVideo = true,
            existingById = existingById,
            discovered = discovered,
            seenFileKeys = seenFileKeys
        )

        // 3. Direct filesystem scan for WhatsApp & App Media folders (captures Sent / .nomedia folders when All Files Access is granted)
        if (hasAllFilesAccess()) {
            scanAppMediaDirectories(
                existingById = existingById,
                discovered = discovered,
                seenFileKeys = seenFileKeys
            )
        }

        // 4. Scan user-selected arbitrary SAF folders (Documents, Signal backups, app folders, etc. — ALL file types!)
        val customFolders = existingFolders.values.filter { it.isCustomFolder && !it.treeUri.isNullOrBlank() }
        for (customRule in customFolders) {
            scanSafCustomFolder(
                rule = customRule,
                existingById = existingById,
                discovered = discovered,
                seenFileKeys = seenFileKeys
            )
        }

        // Compute folder counts & rules
        val folderGroups = discovered.values.groupBy { it.folderKey }
        val mergedRules = LinkedHashMap<String, FolderRuleEntity>()
        for (rule in existingFolders.values) {
            mergedRules[rule.folderKey] = rule.copy(itemCount = 0)
        }

        for ((folderKey, items) in folderGroups) {
            val existingRule = existingFolders[folderKey]
            val sample = items.first()
            if (existingRule != null && existingRule.isCustomFolder) {
                mergedRules[folderKey] = existingRule.copy(itemCount = items.size)
            } else {
                val isAppMedia = isAppMediaFolder(folderKey)
                val defaultEnabled = existingRule?.enabled ?: shouldEnableByDefault(folderKey)
                mergedRules[folderKey] = FolderRuleEntity(
                    folderKey = folderKey,
                    displayName = existingRule?.displayName ?: sample.folderDisplayName,
                    enabled = defaultEnabled,
                    isAppMedia = isAppMedia,
                    itemCount = items.size,
                    isCustomFolder = false,
                    treeUri = null
                )
            }
        }

        // Persist in batches
        val allDiscovered = discovered.values.toList()
        allDiscovered.chunked(250).forEach { batch ->
            mediaDao.upsertAll(batch)
        }
        folderDao.upsertAll(mergedRules.values.toList())

        // Remove items that no longer exist on the device
        val removedIds = existingById.keys.filter { it !in discovered.keys }
        removedIds.chunked(250).forEach { batch ->
            mediaDao.deleteByIds(batch)
        }

        val newCount = allDiscovered.count { it.id !in existingById }
        if (newCount > 0 || removedIds.isNotEmpty()) {
            logDao.insert(
                BackupLogEntity(
                    level = LogLevel.INFO,
                    category = LogCategory.SCAN,
                    message = "Scanned ${allDiscovered.size} files ($newCount new, ${removedIds.size} removed)",
                    details = "Across ${mergedRules.size} folders (${customFolders.size} custom)"
                )
            )
        }

        ScanResult(
            totalDiscovered = allDiscovered.size,
            newItems = newCount,
            removedItems = removedIds.size,
            foldersDiscovered = mergedRules.size
        )
    }

    private fun scanSafCustomFolder(
        rule: FolderRuleEntity,
        existingById: Map<String, MediaItemEntity>,
        discovered: MutableMap<String, MediaItemEntity>,
        seenFileKeys: MutableSet<String>
    ) {
        val treeUriStr = rule.treeUri ?: return
        val rootDoc = runCatching {
            DocumentFile.fromTreeUri(context, Uri.parse(treeUriStr))
        }.getOrNull() ?: return

        if (!rootDoc.exists() || !rootDoc.isDirectory) return

        fun walk(dir: DocumentFile, relSubPath: String, depth: Int) {
            if (depth > 8) return
            val children = runCatching { dir.listFiles() }.getOrNull() ?: return
            for (child in children) {
                val name = child.name ?: continue
                if (name.startsWith(".trashed", ignoreCase = true) || name == ".nomedia") continue

                if (child.isDirectory) {
                    val nextSub = if (relSubPath.isBlank()) name else "$relSubPath/$name"
                    walk(child, nextSub, depth + 1)
                } else if (child.isFile) {
                    val sizeBytes = child.length()
                    if (sizeBytes <= 0L) continue

                    val relPath = if (relSubPath.isBlank()) rule.folderKey else "${rule.folderKey}/$relSubPath"
                    val dedupKey = "${relPath.lowercase()}/${name.lowercase()}/$sizeBytes"
                    if (dedupKey in seenFileKeys) continue
                    seenFileKeys.add(dedupKey)

                    val ext = name.substringAfterLast('.', "").lowercase()
                    val mimeType = child.type?.takeIf { it.isNotBlank() }
                        ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
                        ?: "application/octet-stream"
                    val isVideo = mimeType.startsWith("video/") || ext in videoExtensions
                    val isMedia = isVideo || mimeType.startsWith("image/") || ext in mediaExtensions
                    val modSec = (child.lastModified() / 1000L).coerceAtLeast(0L)
                    val uriStr = child.uri.toString()
                    val entityId = "saf:$uriStr"

                    discovered[entityId] = mergeWithExisting(
                        existing = existingById[entityId],
                        id = entityId,
                        contentUri = uriStr,
                        displayName = name,
                        relativePath = relPath,
                        folderKey = rule.folderKey,
                        folderDisplayName = rule.displayName,
                        mimeType = mimeType,
                        isVideo = isVideo,
                        isMedia = isMedia,
                        sizeBytes = sizeBytes,
                        dateModified = modSec,
                        dateAdded = modSec
                    )
                }
            }
        }

        walk(rootDoc, "", 0)
    }

    private fun scanMediaStoreCollection(
        collection: Uri,
        isVideo: Boolean,
        existingById: Map<String, MediaItemEntity>,
        discovered: MutableMap<String, MediaItemEntity>,
        seenFileKeys: MutableSet<String>
    ) {
        val projection = buildList {
            add(MediaStore.MediaColumns._ID)
            add(MediaStore.MediaColumns.DISPLAY_NAME)
            add(MediaStore.MediaColumns.MIME_TYPE)
            add(MediaStore.MediaColumns.SIZE)
            add(MediaStore.MediaColumns.DATE_MODIFIED)
            add(MediaStore.MediaColumns.DATE_ADDED)
            add(MediaStore.MediaColumns.BUCKET_DISPLAY_NAME)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                add(MediaStore.MediaColumns.RELATIVE_PATH)
            } else {
                @Suppress("DEPRECATION")
                add(MediaStore.MediaColumns.DATA)
            }
        }.toTypedArray()

        val selection = "${MediaStore.MediaColumns.SIZE} > 0"
        val sortOrder = "${MediaStore.MediaColumns.DATE_MODIFIED} DESC"

        runCatching {
            context.contentResolver.query(collection, projection, selection, null, sortOrder)?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
                val modCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)
                val addedCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED)
                val bucketCol = cursor.getColumnIndex(MediaStore.MediaColumns.BUCKET_DISPLAY_NAME)
                val relPathCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    cursor.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH)
                } else -1
                @Suppress("DEPRECATION")
                val dataCol = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                    cursor.getColumnIndex(MediaStore.MediaColumns.DATA)
                } else -1

                while (cursor.moveToNext()) {
                    val mediaId = cursor.getLong(idCol)
                    val displayName = cursor.getString(nameCol) ?: continue
                    val sizeBytes = cursor.getLong(sizeCol)
                    if (sizeBytes <= 0L) continue
                    val mimeType = cursor.getString(mimeCol) ?: if (isVideo) "video/*" else "image/*"
                    val dateModified = cursor.getLong(modCol)
                    val dateAdded = cursor.getLong(addedCol)
                    val bucketName = if (bucketCol >= 0) cursor.getString(bucketCol) else null

                    val rawRelPath = when {
                        relPathCol >= 0 -> cursor.getString(relPathCol).orEmpty()
                        dataCol >= 0 -> extractRelativeDir(cursor.getString(dataCol).orEmpty())
                        else -> bucketName.orEmpty()
                    }
                    val folderKey = normalizeFolderKey(rawRelPath.ifBlank { bucketName ?: "Unsorted" })
                    val folderDisplayName = friendlyFolderName(folderKey, bucketName)

                    val entityId = "ms:$mediaId"
                    val contentUri = ContentUris.withAppendedId(collection, mediaId).toString()

                    val dedupKey = "${folderKey.lowercase()}/${displayName.lowercase()}/$sizeBytes"
                    seenFileKeys.add(dedupKey)

                    discovered[entityId] = mergeWithExisting(
                        existing = existingById[entityId],
                        id = entityId,
                        contentUri = contentUri,
                        displayName = displayName,
                        relativePath = folderKey,
                        folderKey = folderKey,
                        folderDisplayName = folderDisplayName,
                        mimeType = mimeType,
                        isVideo = isVideo,
                        isMedia = true,
                        sizeBytes = sizeBytes,
                        dateModified = dateModified,
                        dateAdded = dateAdded
                    )
                }
            }
        }
    }

    private fun scanAppMediaDirectories(
        existingById: Map<String, MediaItemEntity>,
        discovered: MutableMap<String, MediaItemEntity>,
        seenFileKeys: MutableSet<String>
    ) {
        val extRoot = Environment.getExternalStorageDirectory() ?: return
        val appMediaRoots = listOf(
            File(extRoot, "Android/media/com.whatsapp/WhatsApp/Media"),
            File(extRoot, "WhatsApp/Media"),
            File(extRoot, "Android/media/com.whatsapp.w4b/WhatsApp Business/Media"),
            File(extRoot, "WhatsApp Business/Media"),
            File(extRoot, "Android/media/org.telegram.messenger/Telegram"),
            File(extRoot, "Telegram")
        )

        for (root in appMediaRoots) {
            if (!root.exists() || !root.isDirectory) continue
            root.walkTopDown()
                .maxDepth(5)
                .filter { it.isFile && !it.isHidden && it.length() > 0L }
                .forEach { file ->
                    val ext = file.extension.lowercase()
                    if (ext !in mediaExtensions) return@forEach
                    val parentName = file.parentFile?.name.orEmpty()
                    if (parentName.equals(".Statuses", ignoreCase = true) ||
                        parentName.equals("WhatsApp Stickers", ignoreCase = true) ||
                        parentName.equals("WhatsApp Animated Gifs", ignoreCase = true)
                    ) {
                        return@forEach
                    }

                    val relDir = runCatching {
                        file.parentFile?.relativeTo(extRoot)?.path?.replace('\\', '/')
                    }.getOrNull() ?: return@forEach

                    val folderKey = normalizeFolderKey(relDir)
                    val sizeBytes = file.length()
                    val dedupKey = "${folderKey.lowercase()}/${file.name.lowercase()}/$sizeBytes"
                    if (dedupKey in seenFileKeys) return@forEach
                    seenFileKeys.add(dedupKey)

                    val isVideo = ext in videoExtensions
                    val mimeType = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
                        ?: if (isVideo) "video/*" else "image/*"
                    val modSec = file.lastModified() / 1000L
                    val entityId = "file:${file.absolutePath}"
                    val fileUri = Uri.fromFile(file).toString()

                    discovered[entityId] = mergeWithExisting(
                        existing = existingById[entityId],
                        id = entityId,
                        contentUri = fileUri,
                        displayName = file.name,
                        relativePath = folderKey,
                        folderKey = folderKey,
                        folderDisplayName = friendlyFolderName(folderKey, file.parentFile?.name),
                        mimeType = mimeType,
                        isVideo = isVideo,
                        isMedia = true,
                        sizeBytes = sizeBytes,
                        dateModified = modSec,
                        dateAdded = modSec
                    )
                }
        }
    }

    private fun mergeWithExisting(
        existing: MediaItemEntity?,
        id: String,
        contentUri: String,
        displayName: String,
        relativePath: String,
        folderKey: String,
        folderDisplayName: String,
        mimeType: String,
        isVideo: Boolean,
        isMedia: Boolean,
        sizeBytes: Long,
        dateModified: Long,
        dateAdded: Long
    ): MediaItemEntity {
        if (existing != null) {
            val unchanged = existing.sizeBytes == sizeBytes && existing.dateModified == dateModified
            return if (unchanged) {
                existing.copy(
                    contentUri = contentUri,
                    displayName = displayName,
                    relativePath = relativePath,
                    folderKey = folderKey,
                    folderDisplayName = folderDisplayName,
                    mimeType = mimeType,
                    isMedia = isMedia
                )
            } else {
                existing.copy(
                    contentUri = contentUri,
                    displayName = displayName,
                    relativePath = relativePath,
                    folderKey = folderKey,
                    folderDisplayName = folderDisplayName,
                    mimeType = mimeType,
                    isVideo = isVideo,
                    isMedia = isMedia,
                    sizeBytes = sizeBytes,
                    dateModified = dateModified,
                    sha256 = null,
                    status = BackupStatus.PENDING,
                    uploadId = null,
                    uploadedBytes = 0L,
                    retryCount = 0,
                    nextRetryAt = 0L,
                    wasTranscoded = false,
                    transcodedBytes = null,
                    errorMessage = null
                )
            }
        }

        return MediaItemEntity(
            id = id,
            contentUri = contentUri,
            displayName = displayName,
            relativePath = relativePath,
            folderKey = folderKey,
            folderDisplayName = folderDisplayName,
            mimeType = mimeType,
            isVideo = isVideo,
            isMedia = isMedia,
            sizeBytes = sizeBytes,
            dateModified = dateModified,
            dateAdded = dateAdded,
            status = BackupStatus.PENDING
        )
    }

    private fun deriveFolderKeyFromTreeUri(treeUri: Uri, fallbackName: String): String {
        val lastSeg = Uri.decode(treeUri.lastPathSegment.orEmpty())
        val afterColon = lastSeg.substringAfter(':', "").trim('/', '\\')
        return if (afterColon.isNotBlank()) {
            normalizeFolderKey(afterColon)
        } else {
            "Custom/${normalizeFolderKey(fallbackName)}"
        }
    }

    private fun deriveFolderLabelFromTreeUri(treeUri: Uri): String {
        val lastSeg = Uri.decode(treeUri.lastPathSegment.orEmpty())
        val afterColon = lastSeg.substringAfter(':', lastSeg).trim('/', '\\')
        return afterColon.substringAfterLast('/').ifBlank { "Custom Folder" }
    }

    private fun normalizeFolderKey(raw: String): String {
        return raw.replace('\\', '/').trim('/').ifBlank { "Unsorted" }
    }

    private fun extractRelativeDir(fullPath: String): String {
        val extRoot = Environment.getExternalStorageDirectory()?.absolutePath.orEmpty()
        val dir = File(fullPath).parent.orEmpty()
        return if (extRoot.isNotBlank() && dir.startsWith(extRoot)) {
            dir.removePrefix(extRoot).trim('/', '\\')
        } else {
            dir.trim('/', '\\')
        }
    }

    private fun friendlyFolderName(folderKey: String, bucketName: String?): String {
        val lower = folderKey.lowercase()
        return when {
            lower.contains("whatsapp images/sent") -> "WhatsApp Images (Sent)"
            lower.contains("whatsapp video/sent") -> "WhatsApp Video (Sent)"
            lower.contains("whatsapp images") -> "WhatsApp Images"
            lower.contains("whatsapp video") -> "WhatsApp Video"
            lower.contains("whatsapp") -> "WhatsApp Media (${folderKey.substringAfterLast('/')})"
            lower == "dcim/camera" -> "Camera"
            lower.contains("screenshots") -> "Screenshots"
            !bucketName.isNullOrBlank() -> bucketName
            else -> folderKey.substringAfterLast('/')
        }
    }

    private fun isAppMediaFolder(folderKey: String): Boolean {
        val lower = folderKey.lowercase()
        return lower.contains("whatsapp") ||
            lower.contains("telegram") ||
            lower.contains("instagram") ||
            lower.contains("signal") ||
            lower.contains("android/media")
    }

    private fun shouldEnableByDefault(folderKey: String): Boolean {
        val lower = folderKey.lowercase()
        return lower.startsWith("dcim") ||
            lower.startsWith("pictures") ||
            lower.startsWith("movies") ||
            lower.contains("whatsapp") ||
            lower.contains("telegram")
    }

    companion object {
        fun hasAllFilesAccess(): Boolean {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Environment.isExternalStorageManager()
            } else {
                true
            }
        }
    }
}
