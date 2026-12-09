package com.omnibackup.app.data.prefs

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.time.LocalDate

private val Context.dataStore by preferencesDataStore(name = "omnibackup_settings")

enum class SyncMode(val label: String, val description: String) {
    INSTANT("Instant", "Watches for new media continuously + periodic watchdog"),
    SCHEDULED("Scheduled", "Runs once daily at your chosen time (lowest battery impact)"),
    BOTH("Instant + Nightly", "Instant for new photos/videos + nightly full scan of custom folders"),
    MANUAL("Manual Only", "Only uploads when you tap Upload Now")
}

data class DailyBatteryReport(
    val dayKey: String = "",
    val activeUploadMs: Long = 0L,
    val bytesUploadedToday: Long = 0L,
    val filesUploadedToday: Int = 0,
    val videosTranscodedToday: Int = 0,
    val observedBatteryDropPct: Int = 0
)

data class BackupSettings(
    val serverUrl: String = "",
    val apiKey: String = "",
    val syncMode: SyncMode = SyncMode.BOTH,
    val scheduleHour: Int = 3, // 3:00 AM default
    val scheduleMinute: Int = 0,
    val wifiOnly: Boolean = true,
    val chargingOnly: Boolean = true,
    val chunkSizeKb: Int = 1024, // 1 MB chunks
    val maxConcurrentUploads: Int = 2, // Polite concurrency (1-4)
    val transcodeLargeVideos: Boolean = false,
    val transcodeMinSizeMb: Int = 50,
    val transcodeMaxHeight: Int = 1080 // 720 or 1080
) {
    val isConfigured: Boolean
        get() = serverUrl.isNotBlank()

    val autoBackupEnabled: Boolean
        get() = syncMode != SyncMode.MANUAL

    val formattedScheduleTime: String
        get() = "%02d:%02d".format(scheduleHour, scheduleMinute)
}

class SettingsRepository(private val context: Context) {
    private object Keys {
        val SERVER_URL = stringPreferencesKey("server_url")
        val API_KEY = stringPreferencesKey("api_key")
        val AUTO_BACKUP = booleanPreferencesKey("auto_backup_enabled")
        val SYNC_MODE = stringPreferencesKey("sync_mode")
        val SCHEDULE_HOUR = intPreferencesKey("schedule_hour")
        val SCHEDULE_MINUTE = intPreferencesKey("schedule_minute")
        val WIFI_ONLY = booleanPreferencesKey("wifi_only")
        val CHARGING_ONLY = booleanPreferencesKey("charging_only")
        val CHUNK_SIZE_KB = intPreferencesKey("chunk_size_kb")
        val MAX_CONCURRENT = intPreferencesKey("max_concurrent_uploads")
        val TRANSCODE_VIDEOS = booleanPreferencesKey("transcode_large_videos")
        val TRANSCODE_MIN_MB = intPreferencesKey("transcode_min_size_mb")
        val TRANSCODE_MAX_HEIGHT = intPreferencesKey("transcode_max_height")

        // Daily battery telemetry
        val TELEMETRY_DAY = stringPreferencesKey("telemetry_day")
        val TELEMETRY_ACTIVE_MS = longPreferencesKey("telemetry_active_ms")
        val TELEMETRY_BYTES = longPreferencesKey("telemetry_bytes")
        val TELEMETRY_FILES = intPreferencesKey("telemetry_files")
        val TELEMETRY_TRANSCODED = intPreferencesKey("telemetry_transcoded")
        val TELEMETRY_BATTERY_DROP = intPreferencesKey("telemetry_battery_drop")
    }

    val settingsFlow: Flow<BackupSettings> = context.dataStore.data.map { prefs ->
        val legacyAuto = prefs[Keys.AUTO_BACKUP] ?: true
        val parsedMode = prefs[Keys.SYNC_MODE]?.let { name ->
            runCatching { SyncMode.valueOf(name) }.getOrNull()
        } ?: if (legacyAuto) SyncMode.BOTH else SyncMode.MANUAL

        BackupSettings(
            serverUrl = prefs[Keys.SERVER_URL].orEmpty(),
            apiKey = prefs[Keys.API_KEY].orEmpty(),
            syncMode = parsedMode,
            scheduleHour = (prefs[Keys.SCHEDULE_HOUR] ?: 3).coerceIn(0, 23),
            scheduleMinute = (prefs[Keys.SCHEDULE_MINUTE] ?: 0).coerceIn(0, 59),
            wifiOnly = prefs[Keys.WIFI_ONLY] ?: true,
            chargingOnly = prefs[Keys.CHARGING_ONLY] ?: true,
            chunkSizeKb = prefs[Keys.CHUNK_SIZE_KB] ?: 1024,
            maxConcurrentUploads = (prefs[Keys.MAX_CONCURRENT] ?: 2).coerceIn(1, 4),
            transcodeLargeVideos = prefs[Keys.TRANSCODE_VIDEOS] ?: false,
            transcodeMinSizeMb = (prefs[Keys.TRANSCODE_MIN_MB] ?: 50).coerceIn(10, 500),
            transcodeMaxHeight = (prefs[Keys.TRANSCODE_MAX_HEIGHT] ?: 1080)
        )
    }

    val batteryReportFlow: Flow<DailyBatteryReport> = context.dataStore.data.map { prefs ->
        val today = LocalDate.now().toString()
        val storedDay = prefs[Keys.TELEMETRY_DAY].orEmpty()
        if (storedDay != today) {
            DailyBatteryReport(dayKey = today)
        } else {
            DailyBatteryReport(
                dayKey = today,
                activeUploadMs = prefs[Keys.TELEMETRY_ACTIVE_MS] ?: 0L,
                bytesUploadedToday = prefs[Keys.TELEMETRY_BYTES] ?: 0L,
                filesUploadedToday = prefs[Keys.TELEMETRY_FILES] ?: 0,
                videosTranscodedToday = prefs[Keys.TELEMETRY_TRANSCODED] ?: 0,
                observedBatteryDropPct = prefs[Keys.TELEMETRY_BATTERY_DROP] ?: 0
            )
        }
    }

    suspend fun getSettings(): BackupSettings = settingsFlow.first()

    suspend fun updateServerConfig(url: String, apiKey: String) {
        val normalized = url.trim().trimEnd('/')
        context.dataStore.edit { prefs ->
            prefs[Keys.SERVER_URL] = normalized
            prefs[Keys.API_KEY] = apiKey.trim()
        }
    }

    suspend fun setSyncMode(mode: SyncMode) {
        context.dataStore.edit {
            it[Keys.SYNC_MODE] = mode.name
            it[Keys.AUTO_BACKUP] = (mode != SyncMode.MANUAL)
        }
    }

    suspend fun setScheduleTime(hour: Int, minute: Int) {
        context.dataStore.edit {
            it[Keys.SCHEDULE_HOUR] = hour.coerceIn(0, 23)
            it[Keys.SCHEDULE_MINUTE] = minute.coerceIn(0, 59)
        }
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

    suspend fun setMaxConcurrentUploads(count: Int) {
        context.dataStore.edit { it[Keys.MAX_CONCURRENT] = count.coerceIn(1, 4) }
    }

    suspend fun setTranscodeLargeVideos(enabled: Boolean) {
        context.dataStore.edit { it[Keys.TRANSCODE_VIDEOS] = enabled }
    }

    suspend fun setTranscodeMinSizeMb(mb: Int) {
        context.dataStore.edit { it[Keys.TRANSCODE_MIN_MB] = mb.coerceIn(10, 500) }
    }

    suspend fun setTranscodeMaxHeight(height: Int) {
        context.dataStore.edit { it[Keys.TRANSCODE_MAX_HEIGHT] = if (height <= 720) 720 else 1080 }
    }

    suspend fun recordRunTelemetry(
        activeMs: Long,
        bytesUploaded: Long,
        filesUploaded: Int,
        videosTranscoded: Int,
        batteryDropPct: Int
    ) {
        val today = LocalDate.now().toString()
        context.dataStore.edit { prefs ->
            val isSameDay = prefs[Keys.TELEMETRY_DAY] == today
            prefs[Keys.TELEMETRY_DAY] = today
            prefs[Keys.TELEMETRY_ACTIVE_MS] = (if (isSameDay) prefs[Keys.TELEMETRY_ACTIVE_MS] ?: 0L else 0L) + activeMs
            prefs[Keys.TELEMETRY_BYTES] = (if (isSameDay) prefs[Keys.TELEMETRY_BYTES] ?: 0L else 0L) + bytesUploaded
            prefs[Keys.TELEMETRY_FILES] = (if (isSameDay) prefs[Keys.TELEMETRY_FILES] ?: 0 else 0) + filesUploaded
            prefs[Keys.TELEMETRY_TRANSCODED] = (if (isSameDay) prefs[Keys.TELEMETRY_TRANSCODED] ?: 0 else 0) + videosTranscoded
            prefs[Keys.TELEMETRY_BATTERY_DROP] = (if (isSameDay) prefs[Keys.TELEMETRY_BATTERY_DROP] ?: 0 else 0) + batteryDropPct.coerceAtLeast(0)
        }
    }
}
