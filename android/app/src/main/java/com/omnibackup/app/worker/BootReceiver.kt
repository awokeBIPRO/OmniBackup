package com.omnibackup.app.worker

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.omnibackup.app.OmniBackupApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Re-arms all OmniBackup watchers and nightly schedules after device reboot or APK update.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) {
            return
        }
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val app = context.applicationContext as OmniBackupApplication
                val settings = app.settingsRepository.getSettings()
                BackupScheduler.syncSchedules(context.applicationContext, settings)
            } finally {
                pendingResult.finish()
            }
        }
    }
}
