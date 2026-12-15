package com.jirofetch.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.VideoFile
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.jirofetch.app.service.DownloadTaskUi
import com.jirofetch.app.service.LibraryItem
import com.jirofetch.app.service.TaskState
import com.jirofetch.app.ui.theme.FetchColors
import com.jirofetch.app.util.MediaStoreExportHelper
import java.io.File

@Composable
fun QueueScreen(
    tasks: List<DownloadTaskUi>,
    library: List<LibraryItem>,
    onCancelTask: (String) -> Unit,
    onRemoveTask: (String) -> Unit,
    onDeleteLibraryFile: (File) -> Unit,
    onShowMessage: (String) -> Unit = {}
) {
    val context = LocalContext.current

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (tasks.isNotEmpty()) {
            item {
                Text(
                    "Active & Recent Transfers",
                    style = MaterialTheme.typography.titleSmall,
                    color = FetchColors.ElectricBlue
                )
            }
            items(tasks, key = { it.id }) { task ->
                TaskCard(
                    task = task,
                    onCancel = { onCancelTask(task.id) },
                    onRemove = { onRemoveTask(task.id) },
                    onShare = { file ->
                        val mime = if (file.extension.equals("srt", true)) "application/x-subrip" else "video/mp4"
                        MediaStoreExportHelper.shareFile(context, file, mime, "Share ${file.name}")
                    }
                )
            }
        }

        item {
            Text(
                "Saved Library (${library.size})",
                style = MaterialTheme.typography.titleSmall,
                color = FetchColors.Amber
            )
        }

        if (library.isEmpty()) {
            item {
                Surface(
                    color = FetchColors.Surface,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, FetchColors.Hairline),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        "No saved MP4 or .SRT files yet. Downloaded videos are also exported to Movies/JiroFetch, and .SRT files to Download/JiroFetch.",
                        style = MaterialTheme.typography.bodySmall,
                        color = FetchColors.TextSecondary,
                        modifier = Modifier.padding(14.dp)
                    )
                }
            }
        } else {
            items(library, key = { it.file.absolutePath }) { item ->
                val mime = if (item.isVideo) "video/mp4" else "application/x-subrip"
                Card(
                    colors = CardDefaults.cardColors(containerColor = FetchColors.Surface),
                    border = BorderStroke(1.dp, FetchColors.Hairline),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            if (item.isVideo) Icons.Rounded.VideoFile else Icons.Rounded.Subtitles,
                            contentDescription = null,
                            tint = if (item.isVideo) FetchColors.ElectricBlue else FetchColors.Amber
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                item.file.name,
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                formatFileSize(item.sizeBytes),
                                style = MaterialTheme.typography.bodySmall,
                                color = FetchColors.TextSecondary
                            )
                        }
                        IconButton(onClick = {
                            runCatching { MediaStoreExportHelper.openFile(context, item.file, mime) }
                                .onFailure { onShowMessage("No app found to open ${item.file.extension.uppercase()} (tap Share instead)") }
                        }) {
                            Icon(Icons.Rounded.OpenInNew, contentDescription = "Open")
                        }
                        IconButton(onClick = {
                            MediaStoreExportHelper.shareFile(context, item.file, mime, "Share to JiroCap")
                        }) {
                            Icon(Icons.Rounded.Share, contentDescription = "Share")
                        }
                        IconButton(onClick = { onDeleteLibraryFile(item.file) }) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete", tint = FetchColors.Red)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TaskCard(
    task: DownloadTaskUi,
    onCancel: () -> Unit,
    onRemove: () -> Unit,
    onShare: (File) -> Unit
) {
    val active = task.state == TaskState.QUEUED || task.state == TaskState.DOWNLOADING || task.state == TaskState.MUXING
    Card(
        colors = CardDefaults.cardColors(containerColor = FetchColors.Surface),
        border = BorderStroke(1.dp, FetchColors.Hairline),
        shape = RoundedCornerShape(14.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        task.title,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val modeTag = if (task.usedQueryRange) "&range=" else "HTTP Range"
                    Text(
                        "${task.detailLabel} · $modeTag",
                        style = MaterialTheme.typography.bodySmall,
                        color = FetchColors.TextSecondary
                    )
                }
                if (task.state == TaskState.COMPLETED && task.outputFile != null) {
                    IconButton(onClick = { onShare(task.outputFile) }) {
                        Icon(Icons.Rounded.Share, contentDescription = "Share", tint = FetchColors.Green)
                    }
                }
                IconButton(onClick = if (active) onCancel else onRemove) {
                    Icon(Icons.Rounded.Close, contentDescription = if (active) "Cancel" else "Dismiss")
                }
            }

            if (active) {
                if (task.state == TaskState.MUXING || task.totalBytes <= 0L) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(4.dp)))
                } else {
                    LinearProgressIndicator(
                        progress = { task.progressFraction },
                        modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(4.dp))
                    )
                }
            }

            val statusText = when (task.state) {
                TaskState.QUEUED -> "Queued…"
                TaskState.DOWNLOADING -> {
                    val doneMb = task.downloadedBytes / (1024f * 1024f)
                    val speedMb = task.speedBytesPerSec / (1024f * 1024f)
                    if (task.totalBytes > 0L) {
                        val totalMb = task.totalBytes / (1024f * 1024f)
                        val pct = (task.progressFraction * 100f).toInt()
                        String.format("%.1f / %.1f MB (%d%%) · %.2f MB/s · %dw", doneMb, totalMb, pct, speedMb, task.workers)
                    } else {
                        String.format("%.1f MB · %.2f MB/s", doneMb, speedMb)
                    }
                }
                TaskState.MUXING -> "Lossless MediaMuxer (A+V)…"
                TaskState.COMPLETED -> "Done · ${formatFileSize(task.totalBytes)} (Saved to Movies/JiroFetch)"
                TaskState.FAILED -> "Error: ${task.errorMessage ?: "Failed"}"
                TaskState.CANCELLED -> "Cancelled"
            }

            val statusColor = when (task.state) {
                TaskState.COMPLETED -> FetchColors.Green
                TaskState.FAILED -> FetchColors.Red
                TaskState.MUXING -> FetchColors.Amber
                else -> FetchColors.ElectricBlue
            }

            Text(statusText, style = MaterialTheme.typography.labelMedium, color = statusColor)
        }
    }
}

private fun formatFileSize(bytes: Long): String {
    return when {
        bytes < 1024L -> "$bytes B"
        bytes < 1024L * 1024L -> String.format("%.1f KB", bytes / 1024f)
        else -> String.format("%.2f MB", bytes / (1024f * 1024f))
    }
}
