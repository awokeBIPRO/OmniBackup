package com.omnibackup.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.omnibackup.app.ui.screens.DashboardScreen
import com.omnibackup.app.ui.screens.GalleryScreen
import com.omnibackup.app.ui.screens.LogsScreen
import com.omnibackup.app.ui.screens.SettingsScreen

enum class AppTab(val label: String, val icon: ImageVector) {
    DASHBOARD("Backup", Icons.Filled.CloudUpload),
    GALLERY("Files", Icons.Filled.PhotoLibrary),
    LOGS("Activity", Icons.Filled.History),
    SETTINGS("Settings", Icons.Filled.Settings)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OmniBackupApp(vm: OmniBackupViewModel = viewModel()) {
    val context = LocalContext.current
    var currentTab by rememberSaveable { mutableStateOf(AppTab.DASHBOARD) }
    val snackbarHostState = remember { SnackbarHostState() }

    val settings by vm.settings.collectAsStateWithLifecycle()
    val batteryReport by vm.batteryReport.collectAsStateWithLifecycle()
    val stats by vm.stats.collectAsStateWithLifecycle()
    val allMedia by vm.allMedia.collectAsStateWithLifecycle()
    val folders by vm.folders.collectAsStateWithLifecycle()
    val logs by vm.logs.collectAsStateWithLifecycle()
    val activeBackup by vm.activeBackup.collectAsStateWithLifecycle()
    val isScanning by vm.isScanning.collectAsStateWithLifecycle()
    val connectionState by vm.connectionState.collectAsStateWithLifecycle()
    val statusMessage by vm.statusMessage.collectAsStateWithLifecycle()

    val requiredPermissions = remember {
        buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.READ_MEDIA_IMAGES)
                add(Manifest.permission.READ_MEDIA_VIDEO)
                add(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                add(Manifest.permission.READ_EXTERNAL_STORAGE)
            }
        }
    }

    var hasMediaPermission by remember {
        mutableStateOf(
            requiredPermissions
                .filter { it != Manifest.permission.POST_NOTIFICATIONS }
                .all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }
        )
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        hasMediaPermission = requiredPermissions
            .filter { it != Manifest.permission.POST_NOTIFICATIONS }
            .all { results[it] == true || ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }
        if (hasMediaPermission) {
            vm.scanNow()
        }
    }

    LaunchedEffect(hasMediaPermission) {
        if (hasMediaPermission) {
            vm.scanNow()
        }
    }

    LaunchedEffect(statusMessage) {
        statusMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            vm.clearStatusMessage()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = when (currentTab) {
                            AppTab.DASHBOARD -> "OmniBackup"
                            AppTab.GALLERY -> "Files & Gallery"
                            AppTab.LOGS -> "Activity Log"
                            AppTab.SETTINGS -> "Settings"
                        }
                    )
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            NavigationBar {
                AppTab.entries.forEach { tab ->
                    NavigationBarItem(
                        selected = currentTab == tab,
                        onClick = { currentTab = tab },
                        icon = { Icon(tab.icon, contentDescription = tab.label) },
                        label = { Text(tab.label) }
                    )
                }
            }
        }
    ) { innerPadding ->
        Box(modifier = Modifier.padding(innerPadding)) {
            when (currentTab) {
                AppTab.DASHBOARD -> DashboardScreen(
                    stats = stats,
                    settings = settings,
                    batteryReport = batteryReport,
                    activeBackup = activeBackup,
                    isScanning = isScanning,
                    connectionState = connectionState,
                    hasMediaPermission = hasMediaPermission,
                    onRequestPermission = { permissionLauncher.launch(requiredPermissions.toTypedArray()) },
                    onUploadNow = { vm.uploadNow() },
                    onPauseUpload = { vm.pauseUpload() },
                    onScanNow = { vm.scanNow() },
                    onOpenSettings = { currentTab = AppTab.SETTINGS },
                    onOpenGallery = { currentTab = AppTab.GALLERY }
                )

                AppTab.GALLERY -> GalleryScreen(
                    items = allMedia,
                    folders = folders,
                    onUploadItem = { vm.uploadSingleItem(it) },
                    onScanNow = { vm.scanNow() }
                )

                AppTab.LOGS -> LogsScreen(
                    logs = logs,
                    onClearLogs = { vm.clearLogs() }
                )

                AppTab.SETTINGS -> SettingsScreen(
                    settings = settings,
                    folders = folders,
                    connectionState = connectionState,
                    onSaveServer = { url, key -> vm.saveServerConfig(url, key) },
                    onTestConnection = { url, key -> vm.testConnection(url, key) },
                    onSyncModeChanged = { vm.setSyncMode(it) },
                    onScheduleTimeChanged = { h, m -> vm.setScheduleTime(h, m) },
                    onWifiOnlyChanged = { vm.setWifiOnly(it) },
                    onChargingOnlyChanged = { vm.setChargingOnly(it) },
                    onChunkSizeChanged = { vm.setChunkSizeKb(it) },
                    onMaxConcurrentChanged = { vm.setMaxConcurrentUploads(it) },
                    onTranscodeEnabledChanged = { vm.setTranscodeLargeVideos(it) },
                    onTranscodeMinSizeChanged = { vm.setTranscodeMinSizeMb(it) },
                    onTranscodeMaxHeightChanged = { vm.setTranscodeMaxHeight(it) },
                    onToggleFolder = { key, enabled -> vm.toggleFolder(key, enabled) },
                    onAddCustomFolder = { uri -> vm.addCustomFolder(uri) },
                    onRemoveCustomFolder = { key -> vm.removeCustomFolder(key) },
                    onScanNow = { vm.scanNow() }
                )
            }
        }
    }
}
