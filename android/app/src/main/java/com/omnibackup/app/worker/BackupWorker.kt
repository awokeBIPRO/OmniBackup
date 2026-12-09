package com.omnibackup.app.worker

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import com.omnibackup.app.OmniBackupApplication
import com.omnibackup.app.R
import com.omnibackup.app.data.prefs.SyncMode

class BackupWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val app = applicationContext as OmniBackupApplication
        val settings = app.settingsRepository.getSettings()
        val isManual = inputData.getBoolean(KEY_MANUAL_OVERRIDE, false)
        val isNightly = inputData.getBoolean(KEY_NIGHTLY_SCHEDULE, false)
        val singleItemId = inputData.getString(KEY_SINGLE_ITEM_ID)

        if (!isManual && !settings.autoBackupEnabled) {
            return Result.success()
        }

        ensureNotificationChannel()
        runCatching {
            setForeground(createForegroundInfo("OmniBackup", "Preparing background backup...", 0, 0))
        }

        val pm = applicationContext.getSystemService(Context.POWER_SERVICE) as PowerManager
        val wakeLock = runCatching {
            pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "OmniBackup::WorkerWakeLock").apply {
                setReferenceCounted(false)
                acquire(60 * 60 * 1000L) // Up to 60 min per worker wake
            }
        }.getOrNull()

        val summary = try {
            app.backupEngine.runBackup(
                settings = settings,
                singleItemId = singleItemId,
                ignoreBackoff = isManual,
                onProgressNotification = { title, detail, progress, max ->
                    runCatching {
                        setForeground(createForegroundInfo(title, detail, progress, max))
                    }
                }
            )
        } finally {
            runCatching { if (wakeLock?.isHeld == true) wakeLock.release() }
        }

        // Re-arm watchers & next nightly schedule after every run
        if (settings.syncMode == SyncMode.INSTANT || settings.syncMode == SyncMode.BOTH) {
            BackupScheduler.scheduleContentTrigger(applicationContext, settings)
        }
        if (isNightly && (settings.syncMode == SyncMode.SCHEDULED || settings.syncMode == SyncMode.BOTH)) {
            BackupScheduler.scheduleNightlyRun(applicationContext, settings, forceTomorrow = true)
        }

        return when {
            summary.serverUnreachable && !isManual -> Result.retry()
            summary.remainingPending > 0 && summary.failedCount > 0 && !isManual -> Result.retry()
            else -> Result.success()
        }
    }

    private fun ensureNotificationChannel() {
        val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Photo & File Backup",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Shows progress while OmniBackup uploads files to your server"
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
        const val KEY_NIGHTLY_SCHEDULE = "nightly_schedule"
        const val KEY_SINGLE_ITEM_ID = "single_item_id"
    }
}
