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
import com.omnibackup.app.data.prefs.SyncMode
import java.time.Duration
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit

object BackupScheduler {
    private const val WORK_PERIODIC = "omnibackup_periodic_auto"
    private const val WORK_CONTENT_TRIGGER = "omnibackup_media_trigger"
    private const val WORK_NIGHTLY = "omnibackup_nightly_schedule"
    private const val WORK_RETRY_DRAIN = "omnibackup_retry_drain"
    private const val WORK_MANUAL = "omnibackup_manual_now"

    fun syncSchedules(context: Context, settings: BackupSettings) {
        val wm = WorkManager.getInstance(context)
        if (!settings.autoBackupEnabled || !settings.isConfigured) {
            wm.cancelUniqueWork(WORK_PERIODIC)
            wm.cancelUniqueWork(WORK_CONTENT_TRIGGER)
            wm.cancelUniqueWork(WORK_NIGHTLY)
            return
        }

        // Instant mode (or Both): MediaStore ContentUri trigger + 30-min periodic watchdog
        if (settings.syncMode == SyncMode.INSTANT || settings.syncMode == SyncMode.BOTH) {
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
            scheduleContentTrigger(context, settings)
        } else {
            wm.cancelUniqueWork(WORK_PERIODIC)
            wm.cancelUniqueWork(WORK_CONTENT_TRIGGER)
        }

        // Scheduled nightly mode (or Both): runs at user's target HH:mm (default 03:00 AM)
        if (settings.syncMode == SyncMode.SCHEDULED || settings.syncMode == SyncMode.BOTH) {
            scheduleNightlyRun(context, settings, forceTomorrow = false)
        } else {
            wm.cancelUniqueWork(WORK_NIGHTLY)
        }
    }

    fun scheduleContentTrigger(context: Context, settings: BackupSettings) {
        if (!settings.isConfigured) return
        if (settings.syncMode != SyncMode.INSTANT && settings.syncMode != SyncMode.BOTH) return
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

    fun scheduleNightlyRun(
        context: Context,
        settings: BackupSettings,
        forceTomorrow: Boolean = false
    ) {
        if (!settings.isConfigured) return
        val delayMillis = computeDelayUntilNextSchedule(
            hour = settings.scheduleHour,
            minute = settings.scheduleMinute,
            forceTomorrow = forceTomorrow
        )
        val wm = WorkManager.getInstance(context)
        val constraints = buildAutoConstraints(settings, includeMediaTriggers = false)
        val req = OneTimeWorkRequestBuilder<BackupWorker>()
            .setConstraints(constraints)
            .setInitialDelay(delayMillis, TimeUnit.MILLISECONDS)
            .setInputData(workDataOf(BackupWorker.KEY_NIGHTLY_SCHEDULE to true))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
            .build()
        wm.enqueueUniqueWork(
            WORK_NIGHTLY,
            ExistingWorkPolicy.REPLACE,
            req
        )
    }

    /**
     * Schedules a polite backoff retry drain when server was temporarily offline or flaky.
     */
    fun scheduleRetryDrain(context: Context, settings: BackupSettings) {
        if (!settings.isConfigured) return
        val wm = WorkManager.getInstance(context)
        val constraints = buildAutoConstraints(settings, includeMediaTriggers = false)
        val req = OneTimeWorkRequestBuilder<BackupWorker>()
            .setConstraints(constraints)
            .setInitialDelay(5, TimeUnit.MINUTES)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 5, TimeUnit.MINUTES)
            .build()
        wm.enqueueUniqueWork(
            WORK_RETRY_DRAIN,
            ExistingWorkPolicy.KEEP,
            req
        )
    }

    /**
     * Manual "Upload Now" override: uses the dedicated START_STICKY BackupForegroundService
     * with WakeLock + WifiLock for maximum reliability, falling back to WorkManager if needed.
     */
    fun triggerUploadNow(context: Context, singleItemId: String? = null) {
        val startedFgs = runCatching {
            BackupForegroundService.start(context, singleItemId = singleItemId, ignoreBackoff = true)
        }.isSuccess

        if (!startedFgs) {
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
    }

    fun cancelActiveBackup(context: Context) {
        BackupForegroundService.stop(context)
        val wm = WorkManager.getInstance(context)
        wm.cancelUniqueWork(WORK_MANUAL)
        wm.cancelUniqueWork(WORK_CONTENT_TRIGGER)
        wm.cancelUniqueWork(WORK_RETRY_DRAIN)
    }

    fun computeDelayUntilNextSchedule(hour: Int, minute: Int, forceTomorrow: Boolean): Long {
        val now = ZonedDateTime.now()
        var target = now
            .withHour(hour.coerceIn(0, 23))
            .withMinute(minute.coerceIn(0, 59))
            .withSecond(0)
            .withNano(0)
        if (forceTomorrow || !target.isAfter(now.plusSeconds(30))) {
            target = target.plusDays(1)
        }
        return Duration.between(now, target).toMillis().coerceAtLeast(60_000L)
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
