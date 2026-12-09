package com.omnibackup.app.worker

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import com.omnibackup.app.OmniBackupApplication
import com.omnibackup.app.R

class BackupWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val app = applicationContext as OmniBackupApplication
        val settings = app.settingsRepository.getSettings()
        val isManual = inputData.getBoolean(KEY_MANUAL_OVERRIDE, false)
        val singleItemId = inputData.getString(KEY_SINGLE_ITEM_ID)

        if (!isManual && !settings.autoBackupEnabled) {
            return Result.success()
        }

        ensureNotificationChannel()
        runCatching {
            setForeground(createForegroundInfo("OmniBackup", "Preparing backup...", 0, 0))
        }

        val summary = app.backupEngine.runBackup(
            settings = settings,
            singleItemId = singleItemId,
            onProgressNotification = { title, detail, progress, max ->
                runCatching {
                    setForeground(createForegroundInfo(title, detail, progress, max))
                }
            }
        )

        // Re-arm the content URI trigger watcher so future photos/videos are caught automatically
        if (settings.autoBackupEnabled) {
            BackupScheduler.scheduleContentTrigger(applicationContext, settings)
        }

        return if (summary.failedCount > 0 && summary.uploadedCount == 0 && !isManual) {
            Result.retry()
        } else {
            Result.success()
        }
    }

    private fun ensureNotificationChannel() {
        val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Photo & Video Backup",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Shows progress while OmniBackup uploads photos and videos to your server"
        }
        manager.createNotificationChannel(channel)
    }

    private fun createForegroundInfo(
        title: String,
        detail: String,
        progress: Int,
        max: Int
    ): ForegroundInfo {
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(title)
            .setContentText(detail)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(max, progress, max == 0)
            .build()

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }

    companion object {
        const val CHANNEL_ID = "omnibackup_sync_channel"
        const val NOTIFICATION_ID = 4201
        const val KEY_MANUAL_OVERRIDE = "manual_override"
        const val KEY_SINGLE_ITEM_ID = "single_item_id"
    }
}
