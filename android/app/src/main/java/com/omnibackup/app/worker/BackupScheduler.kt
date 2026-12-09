package com.omnibackup.app.worker

import android.content.Context
import android.provider.MediaStore
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.omnibackup.app.data.prefs.BackupSettings
import java.util.concurrent.TimeUnit

object BackupScheduler {
    private const val WORK_PERIODIC = "omnibackup_periodic_auto"
    private const val WORK_CONTENT_TRIGGER = "omnibackup_media_trigger"
    private const val WORK_MANUAL = "omnibackup_manual_now"

    fun syncSchedules(context: Context, settings: BackupSettings) {
        val wm = WorkManager.getInstance(context)
        if (!settings.autoBackupEnabled || !settings.isConfigured) {
            wm.cancelUniqueWork(WORK_PERIODIC)
            wm.cancelUniqueWork(WORK_CONTENT_TRIGGER)
            return
        }

        // 1. Periodic safety-net backup (every 30 minutes when constraints match)
        val periodicConstraints = buildAutoConstraints(settings, includeMediaTriggers = false)
        val periodicReq = PeriodicWorkRequestBuilder<BackupWorker>(30, TimeUnit.MINUTES)
            .setConstraints(periodicConstraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 5, TimeUnit.MINUTES)
            .build()
        wm.enqueueUniquePeriodicWork(
            WORK_PERIODIC,
            ExistingPeriodicWorkPolicy.UPDATE,
            periodicReq
        )

        // 2. Automatic new-media trigger (fires when new photos or videos appear in MediaStore)
        scheduleContentTrigger(context, settings)
    }

    fun scheduleContentTrigger(context: Context, settings: BackupSettings) {
        if (!settings.autoBackupEnabled || !settings.isConfigured) return
        val wm = WorkManager.getInstance(context)
        val triggerConstraints = buildAutoConstraints(settings, includeMediaTriggers = true)
        val triggerReq = OneTimeWorkRequestBuilder<BackupWorker>()
            .setConstraints(triggerConstraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 2, TimeUnit.MINUTES)
            .build()
        wm.enqueueUniqueWork(
            WORK_CONTENT_TRIGGER,
            ExistingWorkPolicy.REPLACE,
            triggerReq
        )
    }

    /**
     * Manual "Upload Now" override: ignores WiFi-only and Charging-only constraints
     * and runs immediately on any available network connection.
     */
    fun triggerUploadNow(context: Context, singleItemId: String? = null) {
        val wm = WorkManager.getInstance(context)
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val req = OneTimeWorkRequestBuilder<BackupWorker>()
            .setConstraints(constraints)
            .setInputData(
                workDataOf(
                    BackupWorker.KEY_MANUAL_OVERRIDE to true,
                    BackupWorker.KEY_SINGLE_ITEM_ID to singleItemId
                )
            )
            .build()
        wm.enqueueUniqueWork(
            WORK_MANUAL,
            ExistingWorkPolicy.REPLACE,
            req
        )
    }

    fun cancelActiveBackup(context: Context) {
        val wm = WorkManager.getInstance(context)
        wm.cancelUniqueWork(WORK_MANUAL)
        wm.cancelUniqueWork(WORK_CONTENT_TRIGGER)
    }

    private fun buildAutoConstraints(
        settings: BackupSettings,
        includeMediaTriggers: Boolean
    ): Constraints {
        val builder = Constraints.Builder()
            .setRequiredNetworkType(
                if (settings.wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED
            )
            .setRequiresCharging(settings.chargingOnly)

        if (includeMediaTriggers) {
            builder.addContentUriTrigger(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true)
            builder.addContentUriTrigger(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true)
            builder.setTriggerContentUpdateDelay(10, TimeUnit.SECONDS)
            builder.setTriggerContentMaxDelay(60, TimeUnit.SECONDS)
        }
        return builder.build()
    }
}
