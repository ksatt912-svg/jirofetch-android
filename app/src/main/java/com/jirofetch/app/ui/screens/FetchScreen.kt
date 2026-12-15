package com.jirofetch.app.ui.screens

import android.content.ClipboardManager
import android.content.Context
import android.view.ViewGroup
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.ClosedCaption
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import coil.compose.AsyncImage
import com.jirofetch.app.engine.extractor.ExtractedCaptionTrack
import com.jirofetch.app.engine.extractor.ExtractedMediaTrack
import com.jirofetch.app.engine.extractor.ExtractionSnapshot
import com.jirofetch.app.engine.extractor.TrackKind
import com.jirofetch.app.engine.extractor.WebViewExtractorController
import com.jirofetch.app.ui.MainUiState
import com.jirofetch.app.ui.theme.FetchColors

@Composable
fun FetchScreen(
    ui: MainUiState,
    snapshot: ExtractionSnapshot,
    extractor: WebViewExtractorController,
    onUrlChange: (String) -> Unit,
    onExtract: () -> Unit,
    onDirectDownload: () -> Unit,
    onToggleWebView: () -> Unit,
    onWorkersChange: (Int) -> Unit,
    onChunkSizeChange: (Int) -> Unit,
    onCycleRangeMode: () -> Unit,
    onDownloadSingle: (ExtractedMediaTrack) -> Unit,
    onDownloadMuxPair: (ExtractedMediaTrack, ExtractedMediaTrack) -> Unit,
    onFetchCaption: (ExtractedCaptionTrack) -> Unit
) {
    val context = LocalContext.current

    val muxedTracks = snapshot.mediaTracks.filter { it.kind == TrackKind.MUXED_VIDEO }
    val videoOnlyTracks = snapshot.mediaTracks.filter { it.kind == TrackKind.VIDEO_ONLY }
    val audioTracks = snapshot.mediaTracks.filter { it.kind == TrackKind.AUDIO_ONLY }
    val bestAudio = audioTracks.firstOrNull { it.mimeType == "audio/mp4" } ?: audioTracks.firstOrNull()

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = FetchColors.Surface),
                border = BorderStroke(1.dp, FetchColors.Hairline),
                shape = RoundedCornerShape(16.dp)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        "Video Link / Page Extractor",
                        style = MaterialTheme.typography.titleMedium,
                        color = FetchColors.TextPrimary
                    )
                    OutlinedTextField(
                        value = ui.urlInput,
                        onValueChange = onUrlChange,
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        placeholder = { Text("https://youtu.be/... or direct .mp4 URL") },
                        trailingIcon = {
                            IconButton(onClick = {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                val clip = cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                                if (clip.isNotBlank()) onUrlChange(clip)
                            }) {
                                Icon(Icons.Rounded.ContentPaste, contentDescription = "Paste link")
                            }
                        }
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = onExtract,
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(containerColor = FetchColors.Cobalt)
                        ) {
                            Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Extract Page")
                        }
                        OutlinedButton(onClick = onDirectDownload) {
                            Icon(Icons.Rounded.Bolt, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Direct")
                        }
                        OutlinedButton(onClick = onToggleWebView) {
                            Icon(Icons.Rounded.Language, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(if (ui.showWebView) "Hide" else "Browser")
                        }
                    }
                    if (snapshot.isLoading) {
                        LinearProgressIndicator(
                            progress = { (snapshot.loadProgress / 100f).coerceIn(0.05f, 1f) },
                            modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(4.dp))
                        )
                    }
                }
            }
        }

        // Parallel chunked downloader settings strip
        item {
            Surface(
                color = FetchColors.Surface,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, FetchColors.Hairline)
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "Parallel Engine",
                            style = MaterialTheme.typography.titleSmall,
                            color = FetchColors.ElectricBlue
                        )
                        val modeLabel = when (ui.forceQueryRange) {
                            null -> "Range: Auto"
                            true -> "Range: &range= Force"
                            false -> "Range: HTTP Header"
                        }
                        TextButton(onClick = onCycleRangeMode, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)) {
                            Text(modeLabel, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Workers:", style = MaterialTheme.typography.labelMedium, color = FetchColors.TextSecondary)
                        listOf(4, 6, 8).forEach { w ->
                            FilterChip(
                                selected = ui.workers == w,
                                onClick = { onWorkersChange(w) },
                                label = { Text("${w}x") }
                            )
                        }
                        Spacer(Modifier.weight(1f))
                        Text("Chunk:", style = MaterialTheme.typography.labelMedium, color = FetchColors.TextSecondary)
                        listOf(1, 2, 4).forEach { mb ->
                            FilterChip(
                                selected = ui.chunkSizeMb == mb,
                                onClick = { onChunkSizeChange(mb) },
                                label = { Text("${mb}MB") }
                            )
                        }
                    }
                }
            }
        }

        // Always keep WebView attached so Chromium player runs JS cleanly even when collapsed
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = FetchColors.Surface),
                border = if (ui.showWebView) BorderStroke(1.dp, FetchColors.Hairline) else null,
                shape = RoundedCornerShape(16.dp),
                modifier = if (ui.showWebView) Modifier.fillMaxWidth() else Modifier.fillMaxWidth().height(1.dp).alpha(0f)
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    if (ui.showWebView) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "Live Browser",
                                style = MaterialTheme.typography.titleSmall,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = { extractor.togglePlaybackInWebView() }) {
                                Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                                Text("Play")
                            }
                            TextButton(onClick = { extractor.triggerCaptionsInPlayer() }) {
                                Icon(Icons.Rounded.ClosedCaption, contentDescription = null, modifier = Modifier.size(16.dp))
                                Text("CC")
                            }
                            IconButton(onClick = { extractor.scanNow() }) {
                                Icon(Icons.Rounded.Refresh, contentDescription = "Scan streams")
                            }
                        }
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(if (ui.showWebView) 320.dp else 1.dp)
                            .background(FetchColors.SurfaceInset)
                    ) {
                        AndroidView(
                            factory = {
                                (extractor.webView.parent as? ViewGroup)?.removeView(extractor.webView)
                                extractor.webView
                            },
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
            }
        }

        // Video info summary card
        if (snapshot.title.isNotBlank() || snapshot.thumbnailUrl != null) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = FetchColors.Surface),
                    border = BorderStroke(1.dp, FetchColors.Hairline),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (!snapshot.thumbnailUrl.isNullOrBlank()) {
                            AsyncImage(
                                model = snapshot.thumbnailUrl,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.size(width = 104.dp, height = 60.dp).clip(RoundedCornerShape(10.dp))
                            )
                        }
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                snapshot.title.ifBlank { "Detected Media" },
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                "${snapshot.mediaTracks.size} stream(s) · ${snapshot.captionTracks.size} caption(s)",
                                style = MaterialTheme.typography.bodySmall,
                                color = FetchColors.ElectricBlue
                            )
                        }
                    }
                }
            }
        }

        // Caption tracks -> 1-tap Clean .SRT extraction
        if (snapshot.captionTracks.isNotEmpty()) {
            item {
                Text(
                    "Detected Captions -> Clean .SRT",
                    style = MaterialTheme.typography.titleSmall,
                    color = FetchColors.Amber
                )
            }
            items(snapshot.captionTracks, key = { it.id }) { cap ->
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
                        Icon(Icons.Rounded.Subtitles, contentDescription = null, tint = FetchColors.Amber)
                        Column(modifier = Modifier.weight(1f)) {
                            Text(cap.label, style = MaterialTheme.typography.titleSmall)
                            Text(
                                "${cap.languageCode} · ${if (cap.isAutoGenerated) "Auto-generated" else "Official / Timed"}",
                                style = MaterialTheme.typography.bodySmall,
                                color = FetchColors.TextSecondary
                            )
                        }
                        Button(
                            onClick = { onFetchCaption(cap) },
                            enabled = !ui.isFetchingCaption,
                            colors = ButtonDefaults.buttonColors(containerColor = FetchColors.Amber, contentColor = FetchColors.Canvas)
                        ) {
                            if (ui.isFetchingCaption) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            } else {
                                Text("Get .SRT", fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        }

        // Adaptive HD MP4 + Audio Mux options
        if (videoOnlyTracks.isNotEmpty() && bestAudio != null) {
            item {
                Text(
                    "HD Video + Audio (Lossless MediaMuxer)",
                    style = MaterialTheme.typography.titleSmall,
                    color = FetchColors.Green
                )
            }
            items(videoOnlyTracks.filter { it.mimeType == "video/mp4" }.ifEmpty { videoOnlyTracks }, key = { "mux_${it.id}" }) { vid ->
                StreamRowCard(
                    title = "${vid.qualityLabel} + Audio (MP4)",
                    subtitle = formatSizeAndMime(vid.contentLength, bestAudio.contentLength, vid.mimeType),
                    actionLabel = "Fast Mux",
                    accentColor = FetchColors.Green,
                    onClick = { onDownloadMuxPair(vid, bestAudio) }
                )
            }
        }

        // Direct / Muxed / Audio-only tracks
        if (muxedTracks.isNotEmpty() || audioTracks.isNotEmpty()) {
            item {
                Text(
                    "Direct Streams & Audio",
                    style = MaterialTheme.typography.titleSmall,
                    color = FetchColors.ElectricBlue
                )
            }
            items(muxedTracks + audioTracks, key = { it.id }) { track ->
                StreamRowCard(
                    title = track.qualityLabel,
                    subtitle = formatSingleSize(track.contentLength, track.mimeType),
                    actionLabel = "Download",
                    accentColor = FetchColors.ElectricBlue,
                    onClick = { onDownloadSingle(track) }
                )
            }
        }

        // Extractor hint when empty
        if (snapshot.mediaTracks.isEmpty() && snapshot.captionTracks.isEmpty()) {
            item {
                Surface(
                    color = FetchColors.SurfaceInset,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            "Tip: Real WebView Capture",
                            style = MaterialTheme.typography.titleSmall,
                            color = FetchColors.ElectricBlue
                        )
                        Text(
                            "1. Paste a video link and tap Extract Page.\n" +
                                "2. Tap Browser if a page asks for Play, CC, or sign-in — streams & captions are captured automatically as the player loads.",
                            style = MaterialTheme.typography.bodySmall,
                            color = FetchColors.TextSecondary
                        )
                    }
                }
            }
        }

        if (snapshot.logs.isNotEmpty()) {
            item {
                Text(
                    snapshot.logs.takeLast(4).joinToString("\n"),
                    style = MaterialTheme.typography.labelSmall,
                    color = FetchColors.TextSecondary
                )
            }
        }
    }
}

@Composable
private fun StreamRowCard(
    title: String,
    subtitle: String,
    actionLabel: String,
    accentColor: androidx.compose.ui.graphics.Color,
    onClick: () -> Unit
) {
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
            Icon(Icons.Rounded.Videocam, contentDescription = null, tint = accentColor)
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = FetchColors.TextSecondary)
            }
            Button(
                onClick = onClick,
                colors = ButtonDefaults.buttonColors(containerColor = accentColor, contentColor = FetchColors.Canvas)
            ) {
                Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(actionLabel, fontWeight = FontWeight.Bold)
            }
        }
    }
}

private fun formatSingleSize(bytes: Long?, mime: String): String {
    val sizeStr = if (bytes != null && bytes > 0L) {
        String.format("%.1f MB", bytes / (1024f * 1024f))
    } else {
        "Size unknown"
    }
    return "$sizeStr · $mime"
}

private fun formatSizeAndMime(vBytes: Long?, aBytes: Long?, mime: String): String {
    val total = if (vBytes != null && aBytes != null) vBytes + aBytes else vBytes
    val sizeStr = if (total != null && total > 0L) {
        "~${String.format("%.1f MB", total / (1024f * 1024f))}"
    } else {
        "Adaptive stream"
    }
    return "$sizeStr · $mime + M4A"
}
