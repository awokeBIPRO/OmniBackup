package com.omnibackup.app.data.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

enum class BackupStatus {
    PENDING,
    UPLOADING,
    BACKED_UP,
    FAILED,
    SKIPPED
}

enum class LogLevel {
    INFO,
    SUCCESS,
    WARNING,
    ERROR
}

enum class LogCategory {
    SCAN,
    UPLOAD,
    SYNC,
    SYSTEM
}

@Entity(
    tableName = "media_items",
    indices = [
        Index(value = ["status"]),
        Index(value = ["folderKey"]),
        Index(value = ["sha256"]),
        Index(value = ["dateModified"])
    ]
)
data class MediaItemEntity(
    @PrimaryKey
    val id: String, // "ms:<mediaStoreId>", "file:<canonicalPath>", or "saf:<docUri>"
    val contentUri: String, // content://... or file://...
    val displayName: String,
    val relativePath: String, // e.g., "DCIM/Camera", "Documents/Taxes", "SignalBackups"
    val folderKey: String, // normalized folder root key
    val folderDisplayName: String, // e.g., "Camera", "WhatsApp Images", "Signal Backups"
    val mimeType: String,
    val isVideo: Boolean,
    val sizeBytes: Long,
    val dateModified: Long, // epoch seconds
    val dateAdded: Long, // epoch seconds
    val sha256: String? = null,
    val status: BackupStatus = BackupStatus.PENDING,
    val uploadId: String? = null,
    val uploadedBytes: Long = 0L,
    val errorMessage: String? = null,
    val backedUpAt: Long? = null, // epoch millis
    val serverPath: String? = null,
    val isMedia: Boolean = true,
    val retryCount: Int = 0,
    val nextRetryAt: Long = 0L, // epoch millis
    val wasTranscoded: Boolean = false,
    val transcodedBytes: Long? = null
)

@Entity(
    tableName = "folder_rules"
)
data class FolderRuleEntity(
    @PrimaryKey
    val folderKey: String,
    val displayName: String,
    val enabled: Boolean,
    val isAppMedia: Boolean = false,
    val itemCount: Int = 0,
    val isCustomFolder: Boolean = false,
    val treeUri: String? = null // SAF persisted tree URI for user-picked arbitrary folders
)

@Entity(
    tableName = "backup_logs",
    indices = [Index(value = ["timestamp"])]
)
data class BackupLogEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val timestamp: Long = System.currentTimeMillis(),
    val level: LogLevel,
    val category: LogCategory,
    val message: String,
    val details: String? = null
)
