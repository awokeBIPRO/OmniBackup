package com.omnibackup.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.omnibackup.app.data.db.BackupStatus
import com.omnibackup.app.data.db.FolderRuleEntity
import com.omnibackup.app.data.db.MediaItemEntity
import com.omnibackup.app.sync.BackupEngine
import com.omnibackup.app.ui.theme.AmberPending
import com.omnibackup.app.ui.theme.EmeraldGreen
import com.omnibackup.app.ui.theme.RoseError
import com.omnibackup.app.ui.theme.SkyBlue
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class GalleryFilter(val label: String) {
    ALL("All"),
    BACKED_UP("Backed Up"),
    PENDING("Pending"),
    FAILED("Failed")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GalleryScreen(
    items: List<MediaItemEntity>,
    folders: List<FolderRuleEntity>,
    onUploadItem: (MediaItemEntity) -> Unit,
    onScanNow: () -> Unit
) {
    var statusFilter by remember { mutableStateOf(GalleryFilter.ALL) }
    var selectedFolderKey by remember { mutableStateOf<String?>(null) }
    var selectedItem by remember { mutableStateOf<MediaItemEntity?>(null) }

    val filtered = remember(items, statusFilter, selectedFolderKey) {
        items.filter { item ->
            val statusMatches = when (statusFilter) {
                GalleryFilter.ALL -> true
                GalleryFilter.BACKED_UP -> item.status == BackupStatus.BACKED_UP
                GalleryFilter.PENDING -> item.status == BackupStatus.PENDING || item.status == BackupStatus.UPLOADING
                GalleryFilter.FAILED -> item.status == BackupStatus.FAILED
            }
            val folderMatches = selectedFolderKey == null || item.folderKey == selectedFolderKey
            statusMatches && folderMatches
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Status Filter Row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            GalleryFilter.entries.forEach { filter ->
                val count = when (filter) {
                    GalleryFilter.ALL -> items.size
                    GalleryFilter.BACKED_UP -> items.count { it.status == BackupStatus.BACKED_UP }
                    GalleryFilter.PENDING -> items.count { it.status == BackupStatus.PENDING || it.status == BackupStatus.UPLOADING }
                    GalleryFilter.FAILED -> items.count { it.status == BackupStatus.FAILED }
                }
                FilterChip(
                    selected = statusFilter == filter,
                    onClick = { statusFilter = filter },
                    label = { Text("${filter.label} ($count)") }
                )
            }
        }

        // Folder Filter Row
        if (folders.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = selectedFolderKey == null,
                    onClick = { selectedFolderKey = null },
                    label = { Text("All Folders") }
                )
                folders.filter { it.itemCount > 0 }.forEach { folder ->
                    FilterChip(
                        selected = selectedFolderKey == folder.folderKey,
                        onClick = {
                            selectedFolderKey = if (selectedFolderKey == folder.folderKey) null else folder.folderKey
                        },
                        label = { Text("${folder.displayName} (${folder.itemCount})") }
                    )
                }
            }
        }

        if (filtered.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = "No media matches this filter",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedButton(onClick = onScanNow) {
                        Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Rescan Device")
                    }
                }
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                contentPadding = PaddingValues(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(filtered, key = { it.id }) { item ->
                    MediaThumbnailTile(
                        item = item,
                        onClick = { selectedItem = item }
                    )
                }
            }
        }
    }

    selectedItem?.let { item ->
        ModalBottomSheet(onDismissRequest = { selectedItem = null }) {
            MediaDetailSheet(
                item = item,
                onUploadClick = {
                    onUploadItem(item)
                    selectedItem = null
                }
            )
        }
    }
}

@Composable
private fun MediaThumbnailTile(
    item: MediaItemEntity,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(6.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable(onClick = onClick)
    ) {
        AsyncImage(
            model = item.contentUri,
            contentDescription = item.displayName,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize()
        )

        if (item.isVideo) {
            Icon(
                imageVector = Icons.Filled.PlayCircle,
                contentDescription = "Video",
                tint = Color.White.copy(alpha = 0.9f),
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(6.dp)
                    .size(22.dp)
            )
        }

        // Status Badge
        val (icon, tint) = when (item.status) {
            BackupStatus.BACKED_UP -> Icons.Filled.CheckCircle to EmeraldGreen
            BackupStatus.UPLOADING -> Icons.Filled.CloudUpload to SkyBlue
            BackupStatus.FAILED -> Icons.Filled.Error to RoseError
            else -> Icons.Filled.Schedule to AmberPending
        }

        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(5.dp)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.6f))
                .padding(3.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = item.status.name,
                tint = tint,
                modifier = Modifier.size(16.dp)
            )
        }

        // Partial resume progress bar on tile
        if (item.status != BackupStatus.BACKED_UP && item.uploadedBytes > 0L && item.sizeBytes > 0L) {
            LinearProgressIndicator(
                progress = { (item.uploadedBytes.toFloat() / item.sizeBytes.toFloat()).coerceIn(0f, 1f) },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(4.dp)
            )
        }
    }
}

@Composable
private fun MediaDetailSheet(
    item: MediaItemEntity,
    onUploadClick: () -> Unit
) {
    val dateFormat = remember { SimpleDateFormat("MMM d, yyyy HH:mm", Locale.getDefault()) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 8.dp)
            .padding(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        AsyncImage(
            model = item.contentUri,
            contentDescription = item.displayName,
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .fillMaxWidth()
                .height(220.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
        )

        Text(
            text = item.displayName,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )

        DetailRow("Status", item.status.name.replace('_', ' '))
        DetailRow("Folder", item.relativePath)
        DetailRow("Size", BackupEngine.formatBytes(item.sizeBytes))
        DetailRow("Modified", dateFormat.format(Date(item.dateModified * 1000L)))

        if (item.uploadedBytes > 0L && item.status != BackupStatus.BACKED_UP) {
            val pct = if (item.sizeBytes > 0) (item.uploadedBytes * 100 / item.sizeBytes) else 0
            DetailRow(
                "Resume Offset",
                "${BackupEngine.formatBytes(item.uploadedBytes)} / ${BackupEngine.formatBytes(item.sizeBytes)} ($pct%)"
            )
        }
        item.serverPath?.let { DetailRow("Server Path", it) }
        item.sha256?.let { DetailRow("SHA-256", "${it.take(16)}...") }
        item.errorMessage?.let {
            Text(
                text = "Error: $it",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        }

        if (item.status != BackupStatus.BACKED_UP) {
            Spacer(Modifier.height(4.dp))
            Button(
                onClick = onUploadClick,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Filled.CloudUpload, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(if (item.uploadedBytes > 0L) "Resume Upload Now" else "Upload Now")
            }
        }
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.width(12.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
