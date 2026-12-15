package com.jirofetch.app.ui.screens

import android.content.ClipboardManager
import android.content.Context
import android.view.ViewGroup
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Clear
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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import coil.compose.AsyncImage
import com.jirofetch.app.engine.extractor.ExtractionSnapshot
import com.jirofetch.app.engine.extractor.PlayerResponseParser
import com.jirofetch.app.engine.extractor.WebViewExtractorController
import com.jirofetch.app.service.DownloadTaskUi
import com.jirofetch.app.service.TaskState
import com.jirofetch.app.ui.DownloadMode
import com.jirofetch.app.ui.MainUiState
import com.jirofetch.app.ui.theme.FetchColors

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FetchScreen(
    ui: MainUiState,
    snapshot: ExtractionSnapshot,
    activeTasks: List<DownloadTaskUi>,
    extractor: WebViewExtractorController,
    onUrlChange: (String) -> Unit,
    onExtract: () -> Unit,
    onToggleWebView: () -> Unit,
    onModeChange: (DownloadMode) -> Unit,
    onSelectVideoOption: (String) -> Unit,
    onSelectCaption: (String) -> Unit,
    onToggleCleanMerge: (Boolean) -> Unit,
    onProbeHd: () -> Unit,
    onStartDownload: () -> Unit,
    onOpenQueue: () -> Unit,
    onOpenSrtLab: () -> Unit
) {
    val context = LocalContext.current
    val mp4Options = remember(snapshot.mediaTracks) {
        PlayerResponseParser.buildEditableMp4Options(snapshot.mediaTracks)
    }
    val hasDirectMp4Url = ui.urlInput.substringBefore('?').endsWith(".mp4", ignoreCase = true)
    val showChoiceCard = mp4Options.isNotEmpty() || snapshot.captionTracks.isNotEmpty() || hasDirectMp4Url

    val wantsVideo = ui.downloadMode == DownloadMode.VIDEO_ONLY || ui.downloadMode == DownloadMode.BOTH
    val wantsSrt = ui.downloadMode == DownloadMode.SRT_ONLY || ui.downloadMode == DownloadMode.BOTH
    val canDownloadVideo = !wantsVideo || mp4Options.isNotEmpty() || hasDirectMp4Url
    val canDownloadSrt = !wantsSrt || snapshot.captionTracks.isNotEmpty()
    val canStart = showChoiceCard && !ui.isFetchingCaption && (
        (wantsVideo && (mp4Options.isNotEmpty() || hasDirectMp4Url)) ||
            (wantsSrt && snapshot.captionTracks.isNotEmpty())
        )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(FetchColors.Canvas)
    ) {
        if (ui.showWebView) {
            Surface(color = FetchColors.Surface, modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = {
                            if (extractor.webView.canGoBack()) extractor.webView.goBack()
                        }) {
                            Icon(Icons.Rounded.ArrowBack, contentDescription = "Back")
                        }
                        TextButton(
                            onClick = { extractor.loadUrl("https://m.youtube.com") },
                            contentPadding = PaddingValues(horizontal = 6.dp)
                        ) {
                            Text(
                                "YouTube",
                                style = MaterialTheme.typography.labelLarge,
                                color = FetchColors.TextPrimary,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                        Spacer(Modifier.weight(1f))
                        TextButton(
                            onClick = onProbeHd,
                            contentPadding = PaddingValues(horizontal = 6.dp)
                        ) {
                            Text("HD", color = FetchColors.Amber, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
                        }
                        IconButton(onClick = { extractor.togglePlaybackInWebView() }) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = "Play/Pause")
                        }
                        IconButton(onClick = { extractor.triggerCaptionsInPlayer() }) {
                            Icon(Icons.Rounded.ClosedCaption, contentDescription = "Toggle CC")
                        }
                        IconButton(onClick = { extractor.scanNow() }) {
                            Icon(Icons.Rounded.Refresh, contentDescription = "Rescan")
                        }
                        TextButton(
                            onClick = onToggleWebView,
                            contentPadding = PaddingValues(horizontal = 8.dp)
                        ) {
                            Text("Done", color = FetchColors.ElectricBlue, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
                        }
                    }
                    if (snapshot.isLoading) {
                        LinearProgressIndicator(
                            progress = { (snapshot.loadProgress / 100f).coerceIn(0.05f, 1f) },
                            modifier = Modifier.fillMaxWidth().height(3.dp)
                        )
                    }
                }
            }
        }

        if (!ui.showWebView) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
        // Step 1: Link Input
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
                        "1. Video Link",
                        style = MaterialTheme.typography.titleMedium,
                        color = FetchColors.TextPrimary
                    )
                    OutlinedTextField(
                        value = ui.urlInput,
                        onValueChange = onUrlChange,
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        placeholder = { Text("Paste YouTube or video link here") },
                        trailingIcon = {
                            if (ui.urlInput.isNotEmpty()) {
                                IconButton(onClick = { onUrlChange("") }) {
                                    Icon(Icons.Rounded.Clear, contentDescription = "Clear")
                                }
                            } else {
                                IconButton(onClick = {
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    val clip = cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                                    if (clip.isNotBlank()) onUrlChange(clip)
                                }) {
                                    Icon(Icons.Rounded.ContentPaste, contentDescription = "Paste link")
                                }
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
                            Text("Extract Link")
                        }
                        OutlinedButton(onClick = onToggleWebView) {
                            Icon(Icons.Rounded.Language, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Browser")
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

        // Error banner if WebView failed cleanly
        if (!snapshot.errorMessage.isNullOrBlank()) {
            item {
                Surface(
                    color = FetchColors.SurfaceInset,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, FetchColors.Red),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        "Page error: ${snapshot.errorMessage}",
                        style = MaterialTheme.typography.bodySmall,
                        color = FetchColors.Red,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }
        }

        // Video info summary
        if (snapshot.title.isNotBlank() || snapshot.thumbnailUrl != null) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (!snapshot.thumbnailUrl.isNullOrBlank()) {
                        AsyncImage(
                            model = snapshot.thumbnailUrl,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.size(width = 96.dp, height = 54.dp).clip(RoundedCornerShape(10.dp))
                        )
                    }
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            snapshot.title.ifBlank { "Ready" },
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            "${mp4Options.size} .mp4 quality · ${snapshot.captionTracks.size} subtitle(s)",
                            style = MaterialTheme.typography.bodySmall,
                            color = FetchColors.ElectricBlue
                        )
                    }
                }
            }
        }

        // Step 2 & 3: Simple Guided Picker (Video / SRT / Both + Quality + Language)
        if (showChoiceCard) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = FetchColors.Surface),
                    border = BorderStroke(1.dp, FetchColors.Hairline),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        // What to download
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                "2. ဘာ Down မလဲ?",
                                style = MaterialTheme.typography.titleSmall,
                                color = FetchColors.TextPrimary
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                FilterChip(
                                    selected = ui.downloadMode == DownloadMode.VIDEO_ONLY,
                                    onClick = { onModeChange(DownloadMode.VIDEO_ONLY) },
                                    leadingIcon = { Icon(Icons.Rounded.Videocam, contentDescription = null, modifier = Modifier.size(16.dp)) },
                                    label = { Text("Video (.mp4)") }
                                )
                                FilterChip(
                                    selected = ui.downloadMode == DownloadMode.SRT_ONLY,
                                    onClick = { onModeChange(DownloadMode.SRT_ONLY) },
                                    leadingIcon = { Icon(Icons.Rounded.Subtitles, contentDescription = null, modifier = Modifier.size(16.dp)) },
                                    label = { Text("SRT (.srt)") }
                                )
                                FilterChip(
                                    selected = ui.downloadMode == DownloadMode.BOTH,
                                    onClick = { onModeChange(DownloadMode.BOTH) },
                                    label = { Text("Both (.mp4 + .srt)") }
                                )
                            }
                        }

                        // Video quality selector (.mp4 editing-ready only)
                        if (wantsVideo) {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    "Video Quality (.mp4 for editing)",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = FetchColors.ElectricBlue
                                )
                                if (mp4Options.isEmpty() && !hasDirectMp4Url) {
                                    Text(
                                        "No .mp4 stream detected yet. Open Browser and tap Play briefly if needed.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = FetchColors.TextSecondary
                                    )
                                } else {
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        mp4Options.forEach { opt ->
                                            FilterChip(
                                                selected = ui.selectedVideoOptionId == opt.id,
                                                onClick = { onSelectVideoOption(opt.id) },
                                                label = { Text("${opt.qualityLabel} · ${opt.detail}") }
                                            )
                                        }
                                    }
                                    val highestIsLow = mp4Options.all { it.resolutionScore < 7200 }
                                    if (highestIsLow && !hasDirectMp4Url) {
                                        TextButton(
                                            onClick = onProbeHd,
                                            enabled = !ui.isProbingHd,
                                            contentPadding = PaddingValues(0.dp)
                                        ) {
                                            if (ui.isProbingHd) {
                                                CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp, color = FetchColors.Amber)
                                                Spacer(Modifier.width(6.dp))
                                                Text(
                                                    "720p/1080p MP4 ရှာနေပါတယ်…",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = FetchColors.Amber
                                                )
                                            } else {
                                                Text(
                                                    "720p/1080p MP4 ရှာမယ် (Tap here)",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = FetchColors.Amber
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // Subtitle language selector (.srt)
                        if (wantsSrt) {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    "Subtitle Language (.srt)",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = FetchColors.Amber
                                )
                                if (snapshot.captionTracks.isEmpty()) {
                                    Text(
                                        "ဒီ video မှာ subtitle / CC မပါပါဘူး။",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = FetchColors.TextSecondary
                                    )
                                } else {
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        snapshot.captionTracks.forEach { cap ->
                                            val suffix = if (cap.isAutoGenerated) " (Auto)" else ""
                                            FilterChip(
                                                selected = ui.selectedCaptionId == cap.id,
                                                onClick = { onSelectCaption(cap.id) },
                                                label = { Text("${cap.label}$suffix") }
                                            )
                                        }
                                    }
                                    FilterChip(
                                        selected = ui.stripSoundTags && ui.smartMergeFragments,
                                        onClick = { onToggleCleanMerge(!(ui.stripSoundTags && ui.smartMergeFragments)) },
                                        label = { Text("Clean [Music] & merge broken lines") }
                                    )
                                }
                            }
                        }

                        // Primary CTA button
                        val ctaText = when (ui.downloadMode) {
                            DownloadMode.VIDEO_ONLY -> "Download .MP4"
                            DownloadMode.SRT_ONLY -> "Download Clean .SRT"
                            DownloadMode.BOTH -> when {
                                canDownloadVideo && canDownloadSrt -> "Download .MP4 + .SRT"
                                canDownloadVideo -> "Download .MP4"
                                else -> "Download Clean .SRT"
                            }
                        }

                        Button(
                            onClick = onStartDownload,
                            enabled = canStart,
                            modifier = Modifier.fillMaxWidth().height(48.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = FetchColors.Cobalt)
                        ) {
                            if (ui.isFetchingCaption) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = FetchColors.TextPrimary
                                )
                                Spacer(Modifier.width(8.dp))
                                Text("Preparing .SRT…", fontWeight = FontWeight.Bold)
                            } else {
                                Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(20.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(ctaText, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        } else if (snapshot.hasFinishedScan && !snapshot.isLoading) {
            item {
                Surface(
                    color = FetchColors.SurfaceInset,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("No .mp4 or caption found yet", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "Tap Browser above and play the video for a second so JiroFetch can capture the active stream.",
                            style = MaterialTheme.typography.bodySmall,
                            color = FetchColors.TextSecondary
                        )
                    }
                }
            }
        }

        // Inline live transfer summary so user sees progress immediately
        val currentTask = activeTasks.firstOrNull {
            it.state == TaskState.QUEUED || it.state == TaskState.DOWNLOADING || it.state == TaskState.MUXING
        }
        if (currentTask != null) {
            item {
                Surface(
                    color = FetchColors.Surface,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, FetchColors.ElectricBlue),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                currentTask.title,
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = onOpenQueue, contentPadding = PaddingValues(horizontal = 8.dp)) {
                                Text("Queue")
                            }
                        }
                        if (currentTask.state == TaskState.MUXING || currentTask.totalBytes <= 0L) {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(4.dp)))
                        } else {
                            LinearProgressIndicator(
                                progress = { currentTask.progressFraction },
                                modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(4.dp))
                            )
                        }
                        val speedMb = currentTask.speedBytesPerSec / (1024f * 1024f)
                        val pct = if (currentTask.totalBytes > 0L) (currentTask.progressFraction * 100f).toInt() else 0
                        Text(
                            if (currentTask.state == TaskState.MUXING) "Muxing .MP4…"
                            else String.format("%d%% · %.2f MB/s", pct, speedMb),
                            style = MaterialTheme.typography.labelMedium,
                            color = FetchColors.ElectricBlue
                        )
                    }
                }
            }
        }

        if (ui.lastSavedSrtFile != null && ui.srtResult.cues.isNotEmpty()) {
            item {
                Surface(
                    color = FetchColors.Surface,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, FetchColors.Amber),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(ui.lastSavedSrtFile.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${ui.srtResult.cues.size} cues saved to Download/JiroFetch", style = MaterialTheme.typography.bodySmall, color = FetchColors.TextSecondary)
                        }
                        TextButton(onClick = onOpenSrtLab) {
                            Text("Preview", color = FetchColors.Amber)
                        }
                    }
                }
            }
        }
            }
        }

        // Single non-overlapping WebView host slot at bottom (1dp when collapsed, full weight(1f) when Browser open)
        Box(
            modifier = if (ui.showWebView) {
                Modifier.fillMaxWidth().weight(1f).background(FetchColors.Canvas)
            } else {
                Modifier.fillMaxWidth().height(1.dp).clipToBounds()
            }
        ) {
            AndroidView(
                factory = {
                    (extractor.webView.parent as? ViewGroup)?.removeView(extractor.webView)
                    extractor.webView.apply {
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                    }
                },
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}
