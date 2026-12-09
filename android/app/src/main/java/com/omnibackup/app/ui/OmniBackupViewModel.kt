package com.omnibackup.app.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.omnibackup.app.OmniBackupApplication
import com.omnibackup.app.data.api.HealthResponse
import com.omnibackup.app.data.db.BackupLogEntity
import com.omnibackup.app.data.db.BackupStatsSummary
import com.omnibackup.app.data.db.BackupStatus
import com.omnibackup.app.data.db.FolderRuleEntity
import com.omnibackup.app.data.db.LogCategory
import com.omnibackup.app.data.db.LogLevel
import com.omnibackup.app.data.db.MediaItemEntity
import com.omnibackup.app.data.prefs.BackupSettings
import com.omnibackup.app.data.prefs.DailyBatteryReport
import com.omnibackup.app.data.prefs.SyncMode
import com.omnibackup.app.sync.ActiveBackupState
import com.omnibackup.app.worker.BackupScheduler
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

sealed class ConnectionTestState {
    data object Idle : ConnectionTestState()
    data object Testing : ConnectionTestState()
    data class Connected(val health: HealthResponse) : ConnectionTestState()
    data class Failed(val message: String) : ConnectionTestState()
}

class OmniBackupViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as OmniBackupApplication
    private val db = app.database
    private val settingsRepo = app.settingsRepository

    val settings: StateFlow<BackupSettings> = settingsRepo.settingsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), BackupSettings())

    val batteryReport: StateFlow<DailyBatteryReport> = settingsRepo.batteryReportFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DailyBatteryReport())

    val stats: StateFlow<BackupStatsSummary> = db.mediaItemDao().observeStatsSummary()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), BackupStatsSummary())

    val allMedia: StateFlow<List<MediaItemEntity>> = db.mediaItemDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val folders: StateFlow<List<FolderRuleEntity>> = db.folderRuleDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val logs: StateFlow<List<BackupLogEntity>> = db.backupLogDao().observeRecent()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val activeBackup: StateFlow<ActiveBackupState> = app.backupEngine.activeState

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val _connectionState = MutableStateFlow<ConnectionTestState>(ConnectionTestState.Idle)
    val connectionState: StateFlow<ConnectionTestState> = _connectionState.asStateFlow()

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    init {
        viewModelScope.launch {
            settingsRepo.settingsFlow.collect { current ->
                BackupScheduler.syncSchedules(app, current)
            }
        }
    }

    fun clearStatusMessage() {
        _statusMessage.value = null
    }

    fun scanNow() {
        if (_isScanning.value) return
        viewModelScope.launch {
            _isScanning.value = true
            try {
                val res = app.mediaScanner.scanAllMedia()
                _statusMessage.value = "Found ${res.totalDiscovered} files across ${res.foldersDiscovered} folders (${res.newItems} new)"
            } catch (ex: Exception) {
                _statusMessage.value = "Scan failed: ${ex.message}"
            } finally {
                _isScanning.value = false
            }
        }
    }

    fun addCustomFolder(treeUri: Uri) {
        viewModelScope.launch {
            runCatching {
                app.contentResolver.takePersistableUriPermission(
                    treeUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            val rule = app.mediaScanner.addCustomFolder(treeUri)
            _statusMessage.value = "Added folder: ${rule.displayName} — scanning..."
            scanNow()
        }
    }

    fun removeCustomFolder(folderKey: String) {
        viewModelScope.launch {
            app.mediaScanner.removeCustomFolder(folderKey)
            _statusMessage.value = "Removed custom folder"
        }
    }

    fun uploadNow() {
        viewModelScope.launch {
            val s = settingsRepo.getSettings()
            if (!s.isConfigured) {
                _statusMessage.value = "Configure your server URL in Settings first"
                return@launch
            }
            db.mediaItemDao().retryAllFailed()
            db.backupLogDao().insert(
                BackupLogEntity(
                    level = LogLevel.INFO,
                    category = LogCategory.SYSTEM,
                    message = "Manual 'Upload Now' triggered (foreground service, ignoring WiFi/charging limits)"
                )
            )
            BackupScheduler.triggerUploadNow(app)
            _statusMessage.value = "Upload started in background service"
        }
    }

    fun uploadSingleItem(item: MediaItemEntity) {
        viewModelScope.launch {
            val s = settingsRepo.getSettings()
            if (!s.isConfigured) {
                _statusMessage.value = "Configure your server URL in Settings first"
                return@launch
            }
            if (item.status == BackupStatus.FAILED) {
                db.mediaItemDao().resetToPending(item.id)
            }
            BackupScheduler.triggerUploadNow(app, singleItemId = item.id)
            _statusMessage.value = "Queued ${item.displayName} for immediate upload"
        }
    }

    fun pauseUpload() {
        BackupScheduler.cancelActiveBackup(app)
        _statusMessage.value = "Paused upload — chunk progress saved for resume"
    }

    fun toggleFolder(folderKey: String, enabled: Boolean) {
        viewModelScope.launch {
            db.folderRuleDao().setEnabled(folderKey, enabled)
            db.backupLogDao().insert(
                BackupLogEntity(
                    level = LogLevel.INFO,
                    category = LogCategory.SYSTEM,
                    message = "${if (enabled) "Enabled" else "Disabled"} backup for folder: $folderKey"
                )
            )
        }
    }

    fun saveServerConfig(url: String, apiKey: String) {
        viewModelScope.launch {
            settingsRepo.updateServerConfig(url, apiKey)
            _statusMessage.value = "Server settings saved"
            testConnection(url.trim().trimEnd('/'), apiKey.trim())
        }
    }

    fun testConnection(urlOverride: String? = null, keyOverride: String? = null) {
        viewModelScope.launch {
            val s = settingsRepo.getSettings()
            val targetUrl = (urlOverride ?: s.serverUrl).trim().trimEnd('/')
            val targetKey = (keyOverride ?: s.apiKey).trim()
            if (targetUrl.isBlank()) {
                _connectionState.value = ConnectionTestState.Failed("Server URL is empty")
                return@launch
            }
            _connectionState.value = ConnectionTestState.Testing
            val res = app.apiClient.healthCheck(targetUrl, targetKey)
            _connectionState.value = res.fold(
                onSuccess = { ConnectionTestState.Connected(it) },
                onFailure = { ConnectionTestState.Failed(it.message ?: "Connection failed") }
            )
        }
    }

    fun setSyncMode(mode: SyncMode) {
        viewModelScope.launch {
            settingsRepo.setSyncMode(mode)
            _statusMessage.value = "Sync mode set to ${mode.label}"
        }
    }

    fun setScheduleTime(hour: Int, minute: Int) {
        viewModelScope.launch {
            settingsRepo.setScheduleTime(hour, minute)
            _statusMessage.value = "Nightly sync scheduled for %02d:%02d".format(hour, minute)
        }
    }

    fun setWifiOnly(wifiOnly: Boolean) {
        viewModelScope.launch { settingsRepo.setWifiOnly(wifiOnly) }
    }

    fun setChargingOnly(chargingOnly: Boolean) {
        viewModelScope.launch { settingsRepo.setChargingOnly(chargingOnly) }
    }

    fun setChunkSizeKb(kb: Int) {
        viewModelScope.launch { settingsRepo.setChunkSizeKb(kb) }
    }

    fun setMaxConcurrentUploads(count: Int) {
        viewModelScope.launch { settingsRepo.setMaxConcurrentUploads(count) }
    }

    fun setTranscodeLargeVideos(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setTranscodeLargeVideos(enabled) }
    }

    fun setTranscodeMinSizeMb(mb: Int) {
        viewModelScope.launch { settingsRepo.setTranscodeMinSizeMb(mb) }
    }

    fun setTranscodeMaxHeight(height: Int) {
        viewModelScope.launch { settingsRepo.setTranscodeMaxHeight(height) }
    }

    fun clearLogs() {
        viewModelScope.launch {
            db.backupLogDao().clearAll()
            _statusMessage.value = "Activity log cleared"
        }
    }
}
