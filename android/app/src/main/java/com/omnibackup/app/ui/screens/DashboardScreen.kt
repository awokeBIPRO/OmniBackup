package com.omnibackup.app.ui.screens

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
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
import androidx.compose.material.icons.filled.BatteryAlert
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
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.VideoSettings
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.omnibackup.app.data.db.BackupStatsSummary
import com.omnibackup.app.data.prefs.BackupSettings
import com.omnibackup.app.data.prefs.DailyBatteryReport
import com.omnibackup.app.data.prefs.SyncMode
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
    batteryReport: DailyBatteryReport,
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
    val context = LocalContext.current
    val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    val isBatteryExempt = pm.isIgnoringBatteryOptimizations(context.packageName)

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
                        text = "Grant photo & video permission so OmniBackup can discover Camera, Pictures, Movies, and WhatsApp Media. You can also add arbitrary folders (Documents, Signal backups) in Settings.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Spacer(Modifier.height(12.dp))
                    Button(onClick = onRequestPermission) {
                        Text("Grant Media Permission")
                    }
                }
            }
        }

        // Always-on background protection prompt
        if (!isBatteryExempt) {
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.tertiaryContainer
                )
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.BatteryAlert, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "Keep Background Backup Always-On",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Android battery optimization can kill long background uploads. Exempt OmniBackup so backups never stop halfway.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Spacer(Modifier.height(10.dp))
                    Button(
                        onClick = {
                            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                                data = Uri.parse("package:${context.packageName}")
                            }
                            runCatching { context.startActivity(intent) }
                        }
                    ) {
                        Icon(Icons.Filled.Shield, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Disable Battery Kill for OmniBackup")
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
                        text = "Point OmniBackup to your VPS or home NAS endpoint to start backing up photos, videos, Documents, and Signal backups.",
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
                        } else if (activeBackup.activeWorkers > 1) {
                            Text(
                                text = "${activeBackup.activeWorkers}x parallel",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold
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
                            text = if (pendingTotal == 0 && stats.totalCount > 0) "All Backed Up" else "$pendingTotal Queued",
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
                        label = "Queued",
                        value = (stats.pendingCount + stats.uploadingCount).toString()
                    )
                    StatBadge(
                        icon = Icons.Filled.Error,
                        tint = RoseError,
                        label = "Retry Queue",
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
                        text = "${BackupEngine.formatBytes(stats.totalPendingBytes)} queued. \"Upload Now\" runs via Foreground Service and overrides WiFi/charging limits.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // Active Schedule, Transcode & Reliability Summary
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "Backup Mode & Rules",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Schedule, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = when (settings.syncMode) {
                            SyncMode.INSTANT -> "Instant mode (watches new media + 30m watchdog)"
                            SyncMode.SCHEDULED -> "Nightly schedule at ${settings.formattedScheduleTime} (lowest battery)"
                            SyncMode.BOTH -> "Instant media + nightly full sync at ${settings.formattedScheduleTime}"
                            SyncMode.MANUAL -> "Manual only"
                        },
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Wifi, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = buildString {
                            append(if (settings.wifiOnly) "WiFi only" else "Any network")
                            append(" • ")
                            append(if (settings.chargingOnly) "Charging only" else "On battery allowed")
                            append(" • ${settings.maxConcurrentUploads}x polite queue")
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (settings.transcodeLargeVideos) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.VideoSettings, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "Transcoding videos >${settings.transcodeMinSizeMb} MB → ${settings.transcodeMaxHeight}p (originals kept on phone)",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = if (isBatteryExempt) Icons.Filled.Shield else Icons.Filled.BatteryAlert,
                        contentDescription = null,
                        tint = if (isBatteryExempt) EmeraldGreen else AmberPending,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = if (isBatteryExempt) "Always-on protection active (unrestricted background)" else "Battery optimization active (tap banner above)",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (isBatteryExempt) EmeraldGreen else AmberPending
                    )
                }
                if (settings.isConfigured) {
                    val serverLabel = when (connectionState) {
                        is ConnectionTestState.Connected -> "Connected to ${settings.serverUrl} (v${connectionState.health.version})"
                        is ConnectionTestState.Failed -> "Server offline: ${connectionState.message} (files safely queued)"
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
                    Text("Browse Backed Up vs Queued Files")
                }
            }
        }

        // Daily Battery & Transfer Telemetry Card
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.BatteryChargingFull, contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "Today's Battery & Transfer Report",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                val activeSec = batteryReport.activeUploadMs / 1000L
                val activeText = if (activeSec >= 60) "${activeSec / 60}m ${activeSec % 60}s" else "${activeSec}s"
                Text(
                    text = "Uploaded today: ${batteryReport.filesUploadedToday} file(s) • ${BackupEngine.formatBytes(batteryReport.bytesUploadedToday)} in $activeText",
                    style = MaterialTheme.typography.bodySmall
                )
                if (batteryReport.videosTranscodedToday > 0) {
                    Text(
                        text = "Videos transcoded today: ${batteryReport.videosTranscodedToday}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                val dropText = if (settings.chargingOnly && batteryReport.observedBatteryDropPct == 0) {
                    "~0% on battery (runs while charging)"
                } else {
                    "${batteryReport.observedBatteryDropPct}% observed uncharged drop today"
                }
                Text(
                    text = "Battery impact: $dropText • Typical daily idle cost: <0.5% (Scheduled) / 1–2% (Instant)",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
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
