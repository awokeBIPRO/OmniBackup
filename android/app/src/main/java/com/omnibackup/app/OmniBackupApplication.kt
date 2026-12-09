package com.omnibackup.app

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.decode.VideoFrameDecoder
import com.omnibackup.app.data.api.BackupApiClient
import com.omnibackup.app.data.db.OmniBackupDatabase
import com.omnibackup.app.data.prefs.SettingsRepository
import com.omnibackup.app.sync.BackupEngine
import com.omnibackup.app.sync.MediaScanner

class OmniBackupApplication : Application(), ImageLoaderFactory {

    val database: OmniBackupDatabase by lazy {
        OmniBackupDatabase.getInstance(this)
    }

    val settingsRepository: SettingsRepository by lazy {
        SettingsRepository(this)
    }

    val apiClient: BackupApiClient by lazy {
        BackupApiClient()
    }

    val mediaScanner: MediaScanner by lazy {
        MediaScanner(
            context = this,
            mediaDao = database.mediaItemDao(),
            folderDao = database.folderRuleDao(),
            logDao = database.backupLogDao()
        )
    }

    val backupEngine: BackupEngine by lazy {
        BackupEngine(
            context = this,
            mediaDao = database.mediaItemDao(),
            logDao = database.backupLogDao(),
            scanner = mediaScanner,
            apiClient = apiClient
        )
    }

    override fun newImageLoader(): ImageLoader {
        return ImageLoader.Builder(this)
            .components {
                add(VideoFrameDecoder.Factory())
            }
            .crossfade(true)
            .build()
    }
}
