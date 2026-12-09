package com.omnibackup.app.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

data class BackupStatsSummary(
    val totalCount: Int = 0,
    val backedUpCount: Int = 0,
    val pendingCount: Int = 0,
    val uploadingCount: Int = 0,
    val failedCount: Int = 0,
    val totalBackedUpBytes: Long = 0L,
    val totalPendingBytes: Long = 0L
)

@Dao
interface MediaItemDao {
    @Query("SELECT * FROM media_items ORDER BY dateModified DESC")
    fun observeAll(): Flow<List<MediaItemEntity>>

    @Query("SELECT * FROM media_items WHERE id = :id")
    suspend fun getById(id: String): MediaItemEntity?

    @Query("SELECT * FROM media_items")
    suspend fun getAllSnapshot(): List<MediaItemEntity>

    @Query(
        """
        SELECT m.* FROM media_items m
        INNER JOIN folder_rules f ON m.folderKey = f.folderKey
        WHERE f.enabled = 1 AND m.status IN ('PENDING', 'UPLOADING', 'FAILED')
        ORDER BY m.dateModified ASC
        """
    )
    suspend fun getPendingForEnabledFolders(): List<MediaItemEntity>

    @Query(
        """
        SELECT
            COUNT(*) AS totalCount,
            SUM(CASE WHEN status = 'BACKED_UP' THEN 1 ELSE 0 END) AS backedUpCount,
            SUM(CASE WHEN status = 'PENDING' THEN 1 ELSE 0 END) AS pendingCount,
            SUM(CASE WHEN status = 'UPLOADING' THEN 1 ELSE 0 END) AS uploadingCount,
            SUM(CASE WHEN status = 'FAILED' THEN 1 ELSE 0 END) AS failedCount,
            COALESCE(SUM(CASE WHEN status = 'BACKED_UP' THEN sizeBytes ELSE 0 END), 0) AS totalBackedUpBytes,
            COALESCE(SUM(CASE WHEN status IN ('PENDING', 'UPLOADING', 'FAILED') THEN (sizeBytes - uploadedBytes) ELSE 0 END), 0) AS totalPendingBytes
        FROM media_items m
        INNER JOIN folder_rules f ON m.folderKey = f.folderKey
        WHERE f.enabled = 1
        """
    )
    fun observeStatsSummary(): Flow<BackupStatsSummary>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<MediaItemEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(item: MediaItemEntity)

    @Query("UPDATE media_items SET sha256 = :sha256 WHERE id = :id")
    suspend fun updateHash(id: String, sha256: String)

    @Query(
        """
        UPDATE media_items
        SET status = :status,
            uploadId = :uploadId,
            uploadedBytes = :uploadedBytes,
            errorMessage = :errorMessage
        WHERE id = :id
        """
    )
    suspend fun updateUploadProgress(
        id: String,
        status: BackupStatus,
        uploadId: String?,
        uploadedBytes: Long,
        errorMessage: String?
    )

    @Query(
        """
        UPDATE media_items
        SET status = 'BACKED_UP',
            uploadId = NULL,
            uploadedBytes = sizeBytes,
            errorMessage = NULL,
            backedUpAt = :backedUpAt,
            serverPath = :serverPath
        WHERE id = :id
        """
    )
    suspend fun markBackedUp(id: String, backedUpAt: Long, serverPath: String?)

    @Query("UPDATE media_items SET status = 'PENDING', errorMessage = NULL WHERE id = :id")
    suspend fun resetToPending(id: String)

    @Query("UPDATE media_items SET status = 'PENDING', errorMessage = NULL WHERE status = 'FAILED'")
    suspend fun retryAllFailed()

    @Query("DELETE FROM media_items WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<String>)
}

@Dao
interface FolderRuleDao {
    @Query("SELECT * FROM folder_rules ORDER BY isAppMedia DESC, displayName ASC")
    fun observeAll(): Flow<List<FolderRuleEntity>>

    @Query("SELECT * FROM folder_rules")
    suspend fun getAllSnapshot(): List<FolderRuleEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(rules: List<FolderRuleEntity>)

    @Query("UPDATE folder_rules SET enabled = :enabled WHERE folderKey = :folderKey")
    suspend fun setEnabled(folderKey: String, enabled: Boolean)
}

@Dao
interface BackupLogDao {
    @Query("SELECT * FROM backup_logs ORDER BY timestamp DESC LIMIT 500")
    fun observeRecent(): Flow<List<BackupLogEntity>>

    @Insert
    suspend fun insert(log: BackupLogEntity)

    @Query("DELETE FROM backup_logs")
    suspend fun clearAll()

    @Query("DELETE FROM backup_logs WHERE id NOT IN (SELECT id FROM backup_logs ORDER BY timestamp DESC LIMIT 1000)")
    suspend fun pruneOld()
}
