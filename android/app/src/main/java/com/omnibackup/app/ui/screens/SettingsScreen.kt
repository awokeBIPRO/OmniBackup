package com.omnibackup.app.ui.screens

import android.app.TimePickerDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.VideoSettings
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.omnibackup.app.data.db.FolderRuleEntity
import com.omnibackup.app.data.prefs.BackupSettings
import com.omnibackup.app.data.prefs.SyncMode
import com.omnibackup.app.sync.BackupEngine
import com.omnibackup.app.sync.MediaScanner
import com.omnibackup.app.ui.ConnectionTestState
import com.omnibackup.app.ui.theme.AmberPending
import com.omnibackup.app.ui.theme.EmeraldGreen
import com.omnibackup.app.ui.theme.RoseError

@Composable
fun SettingsScreen(
    settings: BackupSettings,
    folders: List<FolderRuleEntity>,
    connectionState: ConnectionTestState,
    onSaveServer: (url: String, apiKey: String) -> Unit,
    onTestConnection: (url: String, apiKey: String) -> Unit,
    onSyncModeChanged: (SyncMode) -> Unit,
    onScheduleTimeChanged: (hour: Int, minute: Int) -> Unit,
    onWifiOnlyChanged: (Boolean) -> Unit,
    onChargingOnlyChanged: (Boolean) -> Unit,
    onChunkSizeChanged: (Int) -> Unit,
    onMaxConcurrentChanged: (Int) -> Unit,
    onTranscodeEnabledChanged: (Boolean) -> Unit,
    onTranscodeMinSizeChanged: (Int) -> Unit,
    onTranscodeMaxHeightChanged: (Int) -> Unit,
    onToggleFolder: (folderKey: String, enabled: Boolean) -> Unit,
    onAddCustomFolder: (Uri) -> Unit,
    onRemoveCustomFolder: (folderKey: String) -> Unit,
    onScanNow: () -> Unit
) {
    val context = LocalContext.current
    var urlInput by remember { mutableStateOf(settings.serverUrl) }
    var apiKeyInput by remember { mutableStateOf(settings.apiKey) }
    val hasAllFilesAccess = MediaScanner.hasAllFilesAccess()
    val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    val isBatteryExempt = pm.isIgnoringBatteryOptimizations(context.packageName)

    val customFolderPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri != null) {
            onAddCustomFolder(treeUri)
        }
    }

    LaunchedEffect(settings.serverUrl, settings.apiKey) {
        if (urlInput.isBlank() && settings.serverUrl.isNotBlank()) {
            urlInput = settings.serverUrl
        }
        if (apiKeyInput.isBlank() && settings.apiKey.isNotBlank()) {
            apiKeyInput = settings.apiKey
        }
    }

    val customFolders = remember(folders) { folders.filter { it.isCustomFolder } }
    val mediaFolders = remember(folders) { folders.filter { !it.isCustomFolder } }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // 1. Server Endpoint Card
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "Personal Server / NAS",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                OutlinedTextField(
                    value = urlInput,
                    onValueChange = { urlInput = it },
                    label = { Text("Server URL") },
                    placeholder = { Text("https://backup.yourdomain.com or http://192.168.1.50:8090") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = apiKeyInput,
                    onValueChange = { apiKeyInput = it },
                    label = { Text("API Key (Bearer Token)") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = { onSaveServer(urlInput, apiKeyInput) },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Save & Verify")
                    }
                    OutlinedButton(
                        onClick = { onTestConnection(urlInput, apiKeyInput) }
                    ) {
                        Text("Test")
                    }
                }

                when (connectionState) {
                    ConnectionTestState.Testing -> {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                            Text("Connecting...", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    is ConnectionTestState.Connected -> {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = EmeraldGreen, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "Connected (v${connectionState.health.version}) • ${connectionState.health.totalFiles} files (${BackupEngine.formatBytes(connectionState.health.totalBytes)}) on server",
                                style = MaterialTheme.typography.bodySmall,
                                color = EmeraldGreen
                            )
                        }
                    }
                    is ConnectionTestState.Failed -> {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.Error, contentDescription = null, tint = RoseError, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = connectionState.message,
                                style = MaterialTheme.typography.bodySmall,
                                color = RoseError
                            )
                        }
                    }
                    ConnectionTestState.Idle -> Unit
                }
            }
        }

        // 2. Always-On Reliability Card
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Filled.Shield,
                        contentDescription = null,
                        tint = if (isBatteryExempt) EmeraldGreen else AmberPending
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "Always-On Background Reliability",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                }
                Text(
                    text = if (isBatteryExempt) {
                        "Unrestricted background execution is enabled. OmniBackup uses a START_STICKY foreground service with WakeLock/WifiLock and auto-rearms after device reboots."
                    } else {
                        "Android battery optimization may kill long uploads. Disable battery optimization for OmniBackup so backups never stop halfway."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (!isBatteryExempt) {
                    Button(
                        onClick = {
                            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                                data = Uri.parse("package:${context.packageName}")
                            }
                            runCatching { context.startActivity(intent) }
                        }
                    ) {
                        Text("Exempt From Battery Optimization")
                    }
                }
            }
        }

        // 3. Sync Schedule & Mode Card
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Schedule, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "Sync Mode & Schedule",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    SyncMode.entries.forEach { mode ->
                        FilterChip(
                            selected = settings.syncMode == mode,
                            onClick = { onSyncModeChanged(mode) },
                            label = { Text(mode.label) }
                        )
                    }
                }
                Text(
                    text = settings.syncMode.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (settings.syncMode == SyncMode.SCHEDULED || settings.syncMode == SyncMode.BOTH) {
                    HorizontalDivider()
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text(
                                text = "Scheduled Sync Time",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = "Runs daily at ${settings.formattedScheduleTime}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        OutlinedButton(
                            onClick = {
                                TimePickerDialog(
                                    context,
                                    { _, h, m -> onScheduleTimeChanged(h, m) },
                                    settings.scheduleHour,
                                    settings.scheduleMinute,
                                    true
                                ).show()
                            }
                        ) {
                            Text("Change (${settings.formattedScheduleTime})")
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        listOf(1 to "01:00", 2 to "02:00", 3 to "03:00", 4 to "04:00", 23 to "23:00").forEach { (h, label) ->
                            FilterChip(
                                selected = settings.scheduleHour == h && settings.scheduleMinute == 0,
                                onClick = { onScheduleTimeChanged(h, 0) },
                                label = { Text(label) }
                            )
                        }
                    }
                }

                HorizontalDivider()
                SettingSwitchRow(
                    title = "WiFi Only (Default)",
                    subtitle = "Wait for unmetered WiFi before auto-uploading",
                    checked = settings.wifiOnly,
                    onCheckedChange = onWifiOnlyChanged
                )
                HorizontalDivider()
                SettingSwitchRow(
                    title = "While Charging Only (Default)",
                    subtitle = "Only auto-upload when plugged in (~0% battery drain)",
                    checked = settings.chargingOnly,
                    onCheckedChange = onChargingOnlyChanged
                )
            }
        }

        // 4. Video Transcoding Card (Keep Original on Phone)
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.VideoSettings, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "Large Video Transcoding",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                }
                SettingSwitchRow(
                    title = "Transcode Large Videos Before Upload",
                    subtitle = "Hardware-encodes a smaller H.264 copy for slow uplinks while keeping the untouched original on your phone",
                    checked = settings.transcodeLargeVideos,
                    onCheckedChange = onTranscodeEnabledChanged
                )

                if (settings.transcodeLargeVideos) {
                    HorizontalDivider()
                    Text(
                        text = "Only transcode videos larger than:",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        listOf(25, 50, 100, 250).forEach { mb ->
                            FilterChip(
                                selected = settings.transcodeMinSizeMb == mb,
                                onClick = { onTranscodeMinSizeChanged(mb) },
                                label = { Text("$mb MB") }
                            )
                        }
                    }

                    Text(
                        text = "Target resolution:",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = settings.transcodeMaxHeight == 720,
                            onClick = { onTranscodeMaxHeightChanged(720) },
                            label = { Text("720p (~2.5 Mbps)") }
                        )
                        FilterChip(
                            selected = settings.transcodeMaxHeight == 1080,
                            onClick = { onTranscodeMaxHeightChanged(1080) },
                            label = { Text("1080p (~4.5 Mbps)") }
                        )
                    }
                }
            }
        }

        // 5. Polite Queue, Concurrency & Chunking Card
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Polite Draining & Resumable Transfers",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "Queues everything offline when your server is down, drains politely with bounded concurrency, trips a circuit breaker if flaky, and retries with exponential backoff (never loses a file).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Text(
                    text = "Max concurrent uploads:",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(1, 2, 3, 4).forEach { count ->
                        FilterChip(
                            selected = settings.maxConcurrentUploads == count,
                            onClick = { onMaxConcurrentChanged(count) },
                            label = { Text("$count") }
                        )
                    }
                }

                Text(
                    text = "Resumable chunk size:",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(512, 1024, 2048, 4096).forEach { kb ->
                        FilterChip(
                            selected = settings.chunkSizeKb == kb,
                            onClick = { onChunkSizeChanged(kb) },
                            label = { Text(if (kb >= 1024) "${kb / 1024} MB" else "$kb KB") }
                        )
                    }
                }
            }
        }

        // 6. Custom Arbitrary Folders (Documents, Signal Backups, Any Folder!)
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Custom Folders (Any Files)",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Button(onClick = { customFolderPicker.launch(null) }) {
                        Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Add Folder")
                    }
                }

                Text(
                    text = "Pick any folder on your phone (Documents, Signal backups, Downloads, app folders). Backs up ALL file types recursively while preserving subfolder paths.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (customFolders.isEmpty()) {
                    Text(
                        text = "No custom folders added yet. Tap \"Add Folder\" to pick Documents, Signal backups, or any directory.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    customFolders.forEachIndexed { idx, folder ->
                        if (idx > 0) HorizontalDivider()
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = folder.displayName,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    text = "${folder.folderKey} (${folder.itemCount} files)",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = folder.enabled,
                                onCheckedChange = { onToggleFolder(folder.folderKey, it) }
                            )
                            IconButton(onClick = { onRemoveCustomFolder(folder.folderKey) }) {
                                Icon(
                                    imageVector = Icons.Filled.Delete,
                                    contentDescription = "Remove folder",
                                    tint = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                    }
                }
            }
        }

        // 7. WhatsApp & Hidden App Media Deep Access Card (Android 11+)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.FolderOpen, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "WhatsApp & Hidden App Media",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Text(
                        text = if (hasAllFilesAccess) {
                            "All Files Access is enabled — OmniBackup directly scans Android/media/com.whatsapp/WhatsApp/Media including Sent & .nomedia folders."
                        } else {
                            "Standard media access already finds visible WhatsApp Images & Videos. Grant All Files Access to also back up WhatsApp Sent & .nomedia folders."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (!hasAllFilesAccess) {
                        OutlinedButton(
                            onClick = {
                                val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                                    data = Uri.parse("package:${context.packageName}")
                                }
                                runCatching { context.startActivity(intent) }
                            }
                        ) {
                            Text("Enable All Files Access")
                        }
                    }
                }
            }
        }

        // 8. Auto-Discovered Media Folders Card
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Media Folders (${mediaFolders.count { it.enabled }}/${mediaFolders.size})",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    OutlinedButton(onClick = onScanNow) {
                        Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Rescan")
                    }
                }

                if (mediaFolders.isEmpty()) {
                    Text(
                        text = "Tap Rescan after granting media permissions to list your Camera, WhatsApp Media, and app folders.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    mediaFolders.forEachIndexed { idx, folder ->
                        if (idx > 0) HorizontalDivider()
                        SettingSwitchRow(
                            title = if (folder.isAppMedia) "${folder.displayName} • App Media" else folder.displayName,
                            subtitle = "${folder.folderKey} (${folder.itemCount} files)",
                            checked = folder.enabled,
                            onCheckedChange = { onToggleFolder(folder.folderKey, it) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
