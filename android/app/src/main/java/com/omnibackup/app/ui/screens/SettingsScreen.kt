package com.omnibackup.app.ui.screens

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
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
import com.omnibackup.app.sync.BackupEngine
import com.omnibackup.app.sync.MediaScanner
import com.omnibackup.app.ui.ConnectionTestState
import com.omnibackup.app.ui.theme.EmeraldGreen
import com.omnibackup.app.ui.theme.RoseError

@Composable
fun SettingsScreen(
    settings: BackupSettings,
    folders: List<FolderRuleEntity>,
    connectionState: ConnectionTestState,
    onSaveServer: (url: String, apiKey: String) -> Unit,
    onTestConnection: (url: String, apiKey: String) -> Unit,
    onAutoBackupChanged: (Boolean) -> Unit,
    onWifiOnlyChanged: (Boolean) -> Unit,
    onChargingOnlyChanged: (Boolean) -> Unit,
    onChunkSizeChanged: (Int) -> Unit,
    onToggleFolder: (folderKey: String, enabled: Boolean) -> Unit,
    onScanNow: () -> Unit
) {
    val context = LocalContext.current
    var urlInput by remember { mutableStateOf(settings.serverUrl) }
    var apiKeyInput by remember { mutableStateOf(settings.apiKey) }
    val hasAllFilesAccess = MediaScanner.hasAllFilesAccess()

    LaunchedEffect(settings.serverUrl, settings.apiKey) {
        if (urlInput.isBlank() && settings.serverUrl.isNotBlank()) {
            urlInput = settings.serverUrl
        }
        if (apiKeyInput.isBlank() && settings.apiKey.isNotBlank()) {
            apiKeyInput = settings.apiKey
        }
    }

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

        // 2. Backup Rules Card
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "Backup Constraints",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                SettingSwitchRow(
                    title = "Automatic Backup",
                    subtitle = "Detect new photos & videos as they appear",
                    checked = settings.autoBackupEnabled,
                    onCheckedChange = onAutoBackupChanged
                )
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
                    subtitle = "Only auto-upload when plugged in",
                    checked = settings.chargingOnly,
                    onCheckedChange = onChargingOnlyChanged
                )
                HorizontalDivider()
                Text(
                    text = "Resumable Chunk Size",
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

        // 3. WhatsApp & App Media Deep Access Card (Android 11+)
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

        // 4. Folder Selection Card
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
                        text = "Backed Up Folders (${folders.count { it.enabled }}/${folders.size})",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    OutlinedButton(onClick = onScanNow) {
                        Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Rescan")
                    }
                }

                if (folders.isEmpty()) {
                    Text(
                        text = "Tap Rescan after granting media permissions to list your Camera, WhatsApp Media, and app folders.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    folders.forEachIndexed { idx, folder ->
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
