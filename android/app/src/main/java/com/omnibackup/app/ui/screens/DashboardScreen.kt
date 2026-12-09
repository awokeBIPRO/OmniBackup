package com.omnibackup.app.ui.screens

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
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.omnibackup.app.data.db.BackupStatsSummary
import com.omnibackup.app.data.prefs.BackupSettings
import com.omnibackup.app.sync.ActiveBackupState
import com.omnibackup.app.sync.BackupEngine
import com.omnibackup.app.ui.ConnectionTestState
import com.omnibackup.app.ui.theme.AmberPending
import com.omnibackup.app.ui.theme.EmeraldGreen
import com.omnibackup.app.ui.theme.RoseError

@Composable
fun DashboardScreen(
    stats: BackupStatsSummary,
    settings: BackupSettings,
    activeBackup: ActiveBackupState,
    isScanning: Boolean,
    connectionState: ConnectionTestState,
    hasMediaPermission: Boolean,
    onRequestPermission: () -> Unit,
    onUploadNow: () -> Unit,
    onPauseUpload: () -> Unit,
    onScanNow: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenGallery: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        if (!hasMediaPermission) {
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer
                )
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "Media Access Required",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Grant photo & video permission so OmniBackup can discover your Camera, Pictures, Movies, and WhatsApp Media folders.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Spacer(Modifier.height(12.dp))
                    Button(onClick = onRequestPermission) {
                        Text("Grant Media Permission")
                    }
                }
            }
        }

        if (!settings.isConfigured) {
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.secondaryContainer
                )
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.CloudOff, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "Connect Your Server",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "Point OmniBackup to your VPS or home NAS endpoint to start backing up originals with zero compression.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Spacer(Modifier.height(12.dp))
                    Button(onClick = onOpenSettings) {
                        Text("Configure Server")
                    }
                }
            }
        }

        // Active Upload Card
        if (activeBackup.isRunning) {
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer
                )
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = activeBackup.phase.ifBlank { "Uploading..." },
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        if (activeBackup.resumedFromOffset > 0L) {
                            Text(
                                text = "Resumed",
                                style = MaterialTheme.typography.labelMedium,
                                color = EmeraldGreen,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    activeBackup.currentFileName?.let { fileName ->
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = fileName,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Spacer(Modifier.height(10.dp))
                    if (activeBackup.currentFileTotalBytes > 0L) {
                        LinearProgressIndicator(
                            progress = { activeBackup.fileProgress },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "${BackupEngine.formatBytes(activeBackup.currentFileBytesUploaded)} / ${BackupEngine.formatBytes(activeBackup.currentFileTotalBytes)} (${(activeBackup.fileProgress * 100).toInt()}%)",
                            style = MaterialTheme.typography.bodySmall
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }

                    Spacer(Modifier.height(12.dp))
                    OutlinedButton(onClick = onPauseUpload) {
                        Icon(Icons.Filled.Pause, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Pause (Saves Progress)")
                    }
                }
            }
        }

        // Overview Stats Card
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp)) {
                val pendingTotal = stats.pendingCount + stats.uploadingCount + stats.failedCount
                val completion = if (stats.totalCount > 0) {
                    stats.backedUpCount.toFloat() / stats.totalCount.toFloat()
                } else 1f

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = if (pendingTotal == 0 && stats.totalCount > 0) "All Backed Up" else "$pendingTotal Pending",
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "${stats.backedUpCount} of ${stats.totalCount} files • ${BackupEngine.formatBytes(stats.totalBackedUpBytes)} stored",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Icon(
                        imageVector = if (pendingTotal == 0 && stats.totalCount > 0) Icons.Filled.CloudDone else Icons.Filled.CloudUpload,
                        contentDescription = null,
                        tint = if (pendingTotal == 0 && stats.totalCount > 0) EmeraldGreen else MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(36.dp)
                    )
                }

                Spacer(Modifier.height(14.dp))
                LinearProgressIndicator(
                    progress = { completion },
                    modifier = Modifier.fillMaxWidth()
                )

                Spacer(Modifier.height(16.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    StatBadge(
                        icon = Icons.Filled.CheckCircle,
                        tint = EmeraldGreen,
                        label = "Backed Up",
                        value = stats.backedUpCount.toString()
                    )
                    StatBadge(
                        icon = Icons.Filled.Schedule,
                        tint = AmberPending,
                        label = "Pending",
                        value = (stats.pendingCount + stats.uploadingCount).toString()
                    )
                    StatBadge(
                        icon = Icons.Filled.Error,
                        tint = RoseError,
                        label = "Failed",
                        value = stats.failedCount.toString()
                    )
                }

                Spacer(Modifier.height(18.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = onUploadNow,
                        enabled = !activeBackup.isRunning && settings.isConfigured,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Filled.CloudUpload, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Upload Now")
                    }

                    FilledTonalButton(
                        onClick = onScanNow,
                        enabled = !isScanning
                    ) {
                        Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (isScanning) "Scanning..." else "Scan")
                    }
                }

                if (stats.totalPendingBytes > 0L) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "${BackupEngine.formatBytes(stats.totalPendingBytes)} remaining to upload. \"Upload Now\" overrides WiFi & charging limits.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // Auto-backup Constraints & Server Summary
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Automatic Backup Rules",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Wifi, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = when {
                            !settings.autoBackupEnabled -> "Auto-backup paused (manual only)"
                            settings.wifiOnly && settings.chargingOnly -> "Auto-uploads new media on WiFi while charging"
                            settings.wifiOnly -> "Auto-uploads new media on WiFi only"
                            settings.chargingOnly -> "Auto-uploads new media while charging"
                            else -> "Auto-uploads new media on any network"
                        },
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
                if (settings.chargingOnly && settings.autoBackupEnabled) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.BatteryChargingFull, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "Resumable chunks (${settings.chunkSizeKb} KB) • SHA-256 deduplicated",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                if (settings.isConfigured) {
                    val serverLabel = when (connectionState) {
                        is ConnectionTestState.Connected -> "Connected to ${settings.serverUrl} (v${connectionState.health.version})"
                        is ConnectionTestState.Failed -> "Server error: ${connectionState.message}"
                        else -> "Server: ${settings.serverUrl}"
                    }
                    Text(
                        text = serverLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                OutlinedButton(
                    onClick = onOpenGallery,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Filled.Folder, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Browse Backed Up vs Pending Gallery")
                }
            }
        }
    }
}

@Composable
private fun StatBadge(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    tint: androidx.compose.ui.graphics.Color,
    label: String,
    value: String
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(22.dp))
        Spacer(Modifier.height(4.dp))
        Text(text = value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
