package com.omnibackup.app.worker

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.omnibackup.app.MainActivity
import com.omnibackup.app.OmniBackupApplication
import com.omnibackup.app.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Dedicated always-on Foreground Service for reliable long-running uploads and video transcoding.
 * Holds partial WakeLock + WifiLock while active and uses START_STICKY so Android automatically
 * restores interrupted sessions.
 */
class BackupForegroundService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var activeJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            activeJob?.cancel()
            releaseLocks()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        ensureNotificationChannel()
        val initialNotification = buildNotification("OmniBackup", "Preparing reliable backup...", 0, 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                initialNotification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIFICATION_ID, initialNotification)
        }

        val singleItemId = intent?.getStringExtra(EXTRA_SINGLE_ITEM_ID)
        val ignoreBackoff = intent?.getBooleanExtra(EXTRA_IGNORE_BACKOFF, true) ?: true

        if (activeJob?.isActive != true) {
            acquireLocks()
            activeJob = serviceScope.launch {
                val app = applicationContext as OmniBackupApplication
                try {
                    val settings = app.settingsRepository.getSettings()
                    val summary = app.backupEngine.runBackup(
                        settings = settings,
                        singleItemId = singleItemId,
                        ignoreBackoff = ignoreBackoff,
                        onProgressNotification = { title, detail, progress, max ->
                            updateNotification(title, detail, progress, max)
                        }
                    )

                    // If items remain (e.g. server was temporarily down), schedule WorkManager backoff retry
                    if (summary.remainingPending > 0 && settings.autoBackupEnabled) {
                        BackupScheduler.scheduleRetryDrain(applicationContext, settings)
                    }
                    BackupScheduler.syncSchedules(applicationContext, settings)
                } finally {
                    releaseLocks()
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
        }

        return START_STICKY
    }

    override fun onDestroy() {
        activeJob?.cancel()
        releaseLocks()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun acquireLocks() {
        runCatching {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "OmniBackup::BackupServiceWakeLock").apply {
                setReferenceCounted(false)
                // Safety 2-hour cap per session so a hung state can never drain battery forever
                acquire(2 * 60 * 60 * 1000L)
            }
        }
        runCatching {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                @Suppress("DEPRECATION")
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wifiLock = wm.createWifiLock(mode, "OmniBackup::BackupWifiLock").apply {
                setReferenceCounted(false)
                acquire()
            }
        }
    }

    private fun releaseLocks() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        runCatching { if (wifiLock?.isHeld == true) wifiLock?.release() }
        wakeLock = null
        wifiLock = null
    }

    private fun ensureNotificationChannel() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            BackupWorker.CHANNEL_ID,
            "Photo & File Backup",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Shows progress while OmniBackup uploads your files reliably in the background"
        }
        manager.createNotificationChannel(channel)
    }

    private fun updateNotification(title: String, detail: String, progress: Int, max: Int) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(NOTIFICATION_ID, buildNotification(title, detail, progress, max))
    }

    private fun buildNotification(title: String, detail: String, progress: Int, max: Int): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val pauseIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, BackupForegroundService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, BackupWorker.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(title)
            .setContentText(detail)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(max, progress, max == 0)
            .addAction(0, "Pause", pauseIntent)
            .build()
    }

    companion object {
        const val NOTIFICATION_ID = 4202
        const val ACTION_START = "com.omnibackup.app.ACTION_START_BACKUP"
        const val ACTION_STOP = "com.omnibackup.app.ACTION_STOP_BACKUP"
        const val EXTRA_SINGLE_ITEM_ID = "single_item_id"
        const val EXTRA_IGNORE_BACKOFF = "ignore_backoff"

        fun start(context: Context, singleItemId: String? = null, ignoreBackoff: Boolean = true) {
            val intent = Intent(context, BackupForegroundService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_SINGLE_ITEM_ID, singleItemId)
                putExtra(EXTRA_IGNORE_BACKOFF, ignoreBackoff)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, BackupForegroundService::class.java).apply {
                action = ACTION_STOP
            }
            runCatching { context.startService(intent) }
        }
    }
}
