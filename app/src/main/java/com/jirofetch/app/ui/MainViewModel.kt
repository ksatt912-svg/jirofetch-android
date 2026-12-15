package com.jirofetch.app.ui

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.jirofetch.app.engine.extractor.ExtractedCaptionTrack
import com.jirofetch.app.engine.extractor.ExtractedMediaTrack
import com.jirofetch.app.engine.extractor.TrackKind
import com.jirofetch.app.engine.extractor.WebViewExtractorController
import com.jirofetch.app.engine.srt.CaptionFetcher
import com.jirofetch.app.engine.srt.SrtCleanOptions
import com.jirofetch.app.engine.srt.SrtConversionResult
import com.jirofetch.app.engine.srt.SrtConverterEngine
import com.jirofetch.app.service.DownloadRepository
import com.jirofetch.app.service.DownloadTaskUi
import com.jirofetch.app.service.LibraryItem
import com.jirofetch.app.util.MediaStoreExportHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

enum class AppTab {
    FETCH,
    SRT_LAB,
    QUEUE
}

data class MainUiState(
    val activeTab: AppTab = AppTab.FETCH,
    val urlInput: String = "",
    val showWebView: Boolean = false,
    val workers: Int = 6,
    val chunkSizeMb: Int = 2,
    val forceQueryRange: Boolean? = null,
    val isFetchingCaption: Boolean = false,
    val srtTitle: String = "subtitle_clean",
    val srtRawInput: String = "",
    val stripSoundTags: Boolean = true,
    val smartMergeFragments: Boolean = true,
    val srtResult: SrtConversionResult = SrtConverterEngine.convert(""),
    val lastSavedSrtFile: File? = null,
    val bannerMessage: String? = null
)

class MainViewModel(application: Application) : AndroidViewModel(application) {
    val extractor = WebViewExtractorController(application)
    val extractionSnapshot = extractor.snapshot
    val tasks: StateFlow<List<DownloadTaskUi>> = DownloadRepository.tasks
    val library: StateFlow<List<LibraryItem>> = DownloadRepository.library
        .stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    private val _ui = MutableStateFlow(MainUiState())
    val ui: StateFlow<MainUiState> = _ui.asStateFlow()

    fun selectTab(tab: AppTab) {
        _ui.update { it.copy(activeTab = tab) }
        if (tab == AppTab.QUEUE) {
            DownloadRepository.refreshLibrary(getApplication())
        }
    }

    fun updateUrlInput(url: String) {
        _ui.update { it.copy(urlInput = url) }
    }

    fun toggleWebView(visible: Boolean? = null) {
        _ui.update { cur -> cur.copy(showWebView = visible ?: !cur.showWebView) }
    }

    fun setWorkers(count: Int) {
        _ui.update { it.copy(workers = count.coerceIn(2, 8)) }
    }

    fun setChunkSizeMb(mb: Int) {
        _ui.update { it.copy(chunkSizeMb = mb.coerceIn(1, 8)) }
    }

    fun cycleQueryRangeMode() {
        _ui.update { cur ->
            val next = when (cur.forceQueryRange) {
                null -> true
                true -> false
                false -> null
            }
            cur.copy(forceQueryRange = next)
        }
    }

    fun clearBanner() {
        _ui.update { it.copy(bannerMessage = null) }
    }

    fun extractFromUrl(raw: String = _ui.value.urlInput) {
        val normalized = WebViewExtractorController.normalizeInputUrl(raw)
        if (normalized.isBlank()) {
            _ui.update { it.copy(bannerMessage = "Paste a valid video URL first") }
            return
        }
        _ui.update { it.copy(urlInput = normalized, activeTab = AppTab.FETCH) }
        extractor.loadUrl(normalized)
    }

    fun startDirectUrlDownload(rawUrl: String = _ui.value.urlInput) {
        val normalized = WebViewExtractorController.normalizeInputUrl(rawUrl)
        if (!normalized.startsWith("http", ignoreCase = true)) {
            _ui.update { it.copy(bannerMessage = "Enter a valid http(s) media link") }
            return
        }
        val state = _ui.value
        val guessExt = when {
            normalized.substringBefore('?').endsWith(".m4a", true) -> "m4a"
            normalized.substringBefore('?').endsWith(".mp3", true) -> "mp3"
            normalized.substringBefore('?').endsWith(".webm", true) -> "webm"
            else -> "mp4"
        }
        val title = extractionSnapshot.value.title.ifBlank { "JiroFetch_Video" }
        DownloadRepository.enqueueSingleDownload(
            context = getApplication(),
            title = title,
            url = normalized,
            headers = extractor.getCurrentHeaders(normalized),
            ext = guessExt,
            detailLabel = "Direct · ${state.workers}w × ${state.chunkSizeMb}MB",
            workers = state.workers,
            chunkSizeBytes = state.chunkSizeMb * 1024L * 1024L,
            forceQueryRange = state.forceQueryRange
        )
        _ui.update {
            it.copy(
                activeTab = AppTab.QUEUE,
                bannerMessage = "Started parallel chunked download (${state.workers} workers)"
            )
        }
    }

    fun startTrackDownload(track: ExtractedMediaTrack) {
        val state = _ui.value
        val title = extractionSnapshot.value.title.ifBlank { "JiroFetch_Video" }
        val ext = when {
            track.mimeType.contains("webm", true) -> "webm"
            track.kind == TrackKind.AUDIO_ONLY -> if (track.mimeType.contains("mpeg", true)) "mp3" else "m4a"
            else -> "mp4"
        }
        DownloadRepository.enqueueSingleDownload(
            context = getApplication(),
            title = title,
            url = track.cleanUrl,
            headers = track.headers,
            ext = ext,
            detailLabel = "${track.qualityLabel} · ${state.workers}w × ${state.chunkSizeMb}MB",
            workers = state.workers,
            chunkSizeBytes = state.chunkSizeMb * 1024L * 1024L,
            forceQueryRange = state.forceQueryRange
        )
        _ui.update {
            it.copy(
                activeTab = AppTab.QUEUE,
                bannerMessage = "Downloading ${track.qualityLabel} with ${state.workers} chunk workers"
            )
        }
    }

    fun startAdaptiveMuxDownload(videoTrack: ExtractedMediaTrack, audioTrack: ExtractedMediaTrack) {
        val state = _ui.value
        val title = extractionSnapshot.value.title.ifBlank { "JiroFetch_HD" }
        DownloadRepository.enqueueAdaptiveMuxDownload(
            context = getApplication(),
            title = title,
            videoTrack = videoTrack,
            audioTrack = audioTrack,
            workers = state.workers,
            chunkSizeBytes = state.chunkSizeMb * 1024L * 1024L,
            forceQueryRange = state.forceQueryRange
        )
        _ui.update {
            it.copy(
                activeTab = AppTab.QUEUE,
                bannerMessage = "Downloading ${videoTrack.qualityLabel} + Audio for lossless MediaMuxer"
            )
        }
    }

    fun fetchCaptionToSrt(captionTrack: ExtractedCaptionTrack) {
        if (_ui.value.isFetchingCaption) return
        _ui.update { it.copy(isFetchingCaption = true, bannerMessage = null) }
        viewModelScope.launch {
            val state = _ui.value
            val options = SrtCleanOptions(
                stripSoundTags = state.stripSoundTags,
                smartMergeFragments = state.smartMergeFragments
            )
            val result = runCatching { CaptionFetcher.fetchAndConvert(captionTrack, options) }
            result.onSuccess { converted ->
                val videoTitle = extractionSnapshot.value.title.ifBlank { "subtitle" }
                val baseTitle = "${videoTitle}_${captionTrack.languageCode}"
                _ui.update {
                    it.copy(
                        isFetchingCaption = false,
                        activeTab = AppTab.SRT_LAB,
                        srtTitle = baseTitle,
                        srtRawInput = converted.srtText,
                        srtResult = converted,
                        bannerMessage = "Extracted ${converted.cues.size} clean cues (${converted.detectedFormat.name})"
                    )
                }
            }.onFailure { err ->
                _ui.update {
                    it.copy(
                        isFetchingCaption = false,
                        bannerMessage = "Caption fetch failed: ${err.message}"
                    )
                }
            }
        }
    }

    fun updateSrtRawInput(raw: String) {
        val cur = _ui.value
        val converted = SrtConverterEngine.convert(
            raw,
            SrtCleanOptions(stripSoundTags = cur.stripSoundTags, smartMergeFragments = cur.smartMergeFragments)
        )
        _ui.update { it.copy(srtRawInput = raw, srtResult = converted) }
    }

    fun updateSrtTitle(title: String) {
        _ui.update { it.copy(srtTitle = title) }
    }

    fun setStripSoundTags(enabled: Boolean) {
        val cur = _ui.value
        val converted = SrtConverterEngine.convert(
            cur.srtRawInput,
            SrtCleanOptions(stripSoundTags = enabled, smartMergeFragments = cur.smartMergeFragments)
        )
        _ui.update { it.copy(stripSoundTags = enabled, srtResult = converted) }
    }

    fun setSmartMerge(enabled: Boolean) {
        val cur = _ui.value
        val converted = SrtConverterEngine.convert(
            cur.srtRawInput,
            SrtCleanOptions(stripSoundTags = cur.stripSoundTags, smartMergeFragments = enabled)
        )
        _ui.update { it.copy(smartMergeFragments = enabled, srtResult = converted) }
    }

    fun loadTranscriptFromUri(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val content = runCatching {
                getApplication<Application>().contentResolver.openInputStream(uri)
                    ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                    .orEmpty()
            }.getOrDefault("")
            if (content.isNotBlank()) {
                val cur = _ui.value
                val converted = SrtConverterEngine.convert(
                    content,
                    SrtCleanOptions(stripSoundTags = cur.stripSoundTags, smartMergeFragments = cur.smartMergeFragments)
                )
                _ui.update {
                    it.copy(
                        srtRawInput = content,
                        srtResult = converted,
                        bannerMessage = "Loaded ${converted.cues.size} cues (${converted.detectedFormat.name})"
                    )
                }
            } else {
                _ui.update { it.copy(bannerMessage = "Could not read file") }
            }
        }
    }

    fun copyCleanSrt() {
        val srt = _ui.value.srtResult.srtText
        if (srt.isBlank()) {
            _ui.update { it.copy(bannerMessage = "Nothing to copy") }
            return
        }
        val cm = getApplication<Application>().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("Clean SRT", srt))
        _ui.update { it.copy(bannerMessage = "Copied ${_ui.value.srtResult.cues.size} SRT cues to clipboard") }
    }

    fun saveCleanSrt(shareAfter: Boolean = false) {
        val cur = _ui.value
        val srt = cur.srtResult.srtText
        if (srt.isBlank()) {
            _ui.update { it.copy(bannerMessage = "No cues to save") }
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val (localFile, _) = MediaStoreExportHelper.exportSrtToDownloads(
                getApplication(),
                srt,
                cur.srtTitle.ifBlank { "JiroFetch_sub" }
            )
            DownloadRepository.refreshLibrary(getApplication())
            _ui.update {
                it.copy(
                    lastSavedSrtFile = localFile,
                    bannerMessage = "Saved ${localFile.name} to Download/JiroFetch"
                )
            }
            if (shareAfter) {
                MediaStoreExportHelper.shareFile(
                    getApplication(),
                    localFile,
                    "application/x-subrip",
                    "Share .SRT (Open in JiroCap)"
                )
            }
        }
    }

    fun cancelTask(id: String) = DownloadRepository.cancelTask(id)
    fun removeTask(id: String) = DownloadRepository.removeTask(id)
    fun deleteLibraryFile(file: File) = DownloadRepository.deleteLibraryItem(getApplication(), file)

    override fun onCleared() {
        extractor.destroy()
        super.onCleared()
    }
}
