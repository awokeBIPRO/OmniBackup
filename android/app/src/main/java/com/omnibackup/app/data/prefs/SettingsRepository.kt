package com.omnibackup.app.data.prefs

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore(name = "omnibackup_settings")

data class BackupSettings(
    val serverUrl: String = "",
    val apiKey: String = "",
    val autoBackupEnabled: Boolean = true,
    val wifiOnly: Boolean = true,
    val chargingOnly: Boolean = true,
    val chunkSizeKb: Int = 1024 // 1 MB chunks for reliable resumable uploads
) {
    val isConfigured: Boolean
        get() = serverUrl.isNotBlank()
}

class SettingsRepository(private val context: Context) {
    private object Keys {
        val SERVER_URL = stringPreferencesKey("server_url")
        val API_KEY = stringPreferencesKey("api_key")
        val AUTO_BACKUP = booleanPreferencesKey("auto_backup_enabled")
        val WIFI_ONLY = booleanPreferencesKey("wifi_only")
        val CHARGING_ONLY = booleanPreferencesKey("charging_only")
        val CHUNK_SIZE_KB = intPreferencesKey("chunk_size_kb")
    }

    val settingsFlow: Flow<BackupSettings> = context.dataStore.data.map { prefs ->
        BackupSettings(
            serverUrl = prefs[Keys.SERVER_URL].orEmpty(),
            apiKey = prefs[Keys.API_KEY].orEmpty(),
            autoBackupEnabled = prefs[Keys.AUTO_BACKUP] ?: true,
            wifiOnly = prefs[Keys.WIFI_ONLY] ?: true,
            chargingOnly = prefs[Keys.CHARGING_ONLY] ?: true,
            chunkSizeKb = prefs[Keys.CHUNK_SIZE_KB] ?: 1024
        )
    }

    suspend fun getSettings(): BackupSettings = settingsFlow.first()

    suspend fun updateServerConfig(url: String, apiKey: String) {
        val normalized = url.trim().trimEnd('/')
        context.dataStore.edit { prefs ->
            prefs[Keys.SERVER_URL] = normalized
            prefs[Keys.API_KEY] = apiKey.trim()
        }
    }

    suspend fun setAutoBackupEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.AUTO_BACKUP] = enabled }
    }

    suspend fun setWifiOnly(wifiOnly: Boolean) {
        context.dataStore.edit { it[Keys.WIFI_ONLY] = wifiOnly }
    }

    suspend fun setChargingOnly(chargingOnly: Boolean) {
        context.dataStore.edit { it[Keys.CHARGING_ONLY] = chargingOnly }
    }

    suspend fun setChunkSizeKb(chunkSizeKb: Int) {
        context.dataStore.edit { it[Keys.CHUNK_SIZE_KB] = chunkSizeKb.coerceIn(256, 8192) }
    }
}
