package com.jirofetch.app.engine.extractor

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.google.gson.Gson
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull
import java.net.URI
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class ExtractionSnapshot(
    val currentUrl: String = "",
    val title: String = "",
    val thumbnailUrl: String? = null,
    val isLoading: Boolean = false,
    val hasFinishedScan: Boolean = false,
    val loadProgress: Int = 0,
    val errorMessage: String? = null,
    val mediaTracks: List<ExtractedMediaTrack> = emptyList(),
    val captionTracks: List<ExtractedCaptionTrack> = emptyList(),
    val logs: List<String> = emptyList()
)

private data class CapturedCaptionEvent(
    val url: String,
    val languageCode: String,
    val isAuto: Boolean,
    val body: String
)

/**
 * Holds a real Android WebView instance to load video pages interactively, passively observe
 * live stream and caption responses from the browser's own player, and inspect DOM metadata.
 */
class WebViewExtractorController(context: Context) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val gson = Gson()
    private val _snapshot = MutableStateFlow(ExtractionSnapshot())
    val snapshot: StateFlow<ExtractionSnapshot> = _snapshot.asStateFlow()

    private val rawMedia = mutableListOf<ExtractedMediaTrack>()
    private val rawCaptions = mutableListOf<ExtractedCaptionTrack>()
    private val capturedCaptionBodies = ConcurrentHashMap<String, String>()
    private val pendingWebFetches = ConcurrentHashMap<String, CompletableDeferred<String?>>()
    private val captionBodyEvents = MutableSharedFlow<CapturedCaptionEvent>(extraBufferCapacity = 16)
    private val liveMediaEvents = MutableSharedFlow<ExtractedMediaTrack>(extraBufferCapacity = 32)
    private val lock = Any()
    private var lastBaseKey: String = ""
    private var lastUserAgent: String = ""

    @SuppressLint("SetJavaScriptEnabled")
    val webView: WebView = WebView(context.applicationContext).apply {
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
        setBackgroundColor(android.graphics.Color.parseColor("#0A1020"))

        settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = true
            displayZoomControls = false
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            cacheMode = WebSettings.LOAD_DEFAULT
            userAgentString = userAgentString
                .replace("; wv", "")
                .replace("Version/4.0 ", "")
        }
        lastUserAgent = settings.userAgentString.orEmpty()

        addJavascriptInterface(Bridge(), "JiroFetchBridge")
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            runCatching {
                WebViewCompat.addDocumentStartJavaScript(this, DOCUMENT_START_SCRIPT_JS, setOf("*"))
            }
        }

        webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                _snapshot.update { it.copy(loadProgress = newProgress) }
                if (newProgress >= 30) {
                    installCaptionObserverJs()
                }
            }

            override fun onReceivedTitle(view: WebView?, title: String?) {
                val clean = title?.trim().orEmpty()
                if (clean.isNotBlank() && _snapshot.value.title.isBlank()) {
                    _snapshot.update { it.copy(title = clean) }
                }
            }
        }

        webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                if (url != null) handlePageTransition(url, forceReset = true)
                _snapshot.update { it.copy(isLoading = true, currentUrl = url ?: it.currentUrl) }
                installCaptionObserverJs()
            }

            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                if (url != null) {
                    val transition = handlePageTransition(url, forceReset = isReload)
                    if (transition) {
                        installCaptionObserverJs()
                        scheduleDomInspection(900L)
                        scheduleDomInspection(2200L)
                        scheduleMutedBufferProbe(1200L)
                    }
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                _snapshot.update {
                    it.copy(
                        isLoading = false,
                        hasFinishedScan = true,
                        currentUrl = url ?: it.currentUrl,
                        loadProgress = 100
                    )
                }
                installCaptionObserverJs()
                scheduleDomInspection(500L)
                scheduleDomInspection(1800L)
                scheduleMutedBufferProbe(900L)
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                if (request?.isForMainFrame == true) {
                    val desc = error?.description?.toString()?.takeIf { it.isNotBlank() } ?: "Page load error"
                    _snapshot.update {
                        it.copy(
                            isLoading = false,
                            hasFinishedScan = true,
                            errorMessage = desc
                        )
                    }
                    appendLog("Page error: $desc")
                }
            }

            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                val reqUrl = request?.url?.toString() ?: return null
                val headers = buildLiveRequestHeaders(reqUrl, request.requestHeaders)

                if (request.method.equals("GET", ignoreCase = true)) {
                    val mediaTrack = PlayerResponseParser.inferMediaTrackFromUrl(reqUrl, headers)
                    if (mediaTrack != null) {
                        addMediaTracks(listOf(mediaTrack), "Captured ${mediaTrack.qualityLabel}")
                        liveMediaEvents.tryEmit(mediaTrack)
                    }
                }

                val captionTrack = PlayerResponseParser.inferCaptionTrackFromUrl(reqUrl, headers)
                if (captionTrack != null) {
                    addCaptionTracks(listOf(captionTrack), "Captured caption ${captionTrack.languageCode}")
                }

                return null
            }
        }
    }

    fun ensureBrowserHasPage(candidateUrl: String) {
        mainHandler.post {
            val current = webView.url.orEmpty()
            if (current.isBlank() || current == "about:blank") {
                val target = normalizeInputUrl(candidateUrl).ifBlank { "https://m.youtube.com" }
                loadUrl(target)
            }
        }
    }

    fun loadUrl(rawUrl: String) {
        val normalized = normalizeInputUrl(rawUrl)
        if (normalized.isBlank()) return
        mainHandler.post {
            handlePageTransition(normalized, forceReset = true)
            appendLog("Loading $normalized")
            webView.loadUrl(normalized)
        }
    }

    fun mergeExternalTracks(
        title: String,
        thumbnailUrl: String?,
        mediaTracks: List<ExtractedMediaTrack>,
        captionTracks: List<ExtractedCaptionTrack>,
        note: String
    ) {
        _snapshot.update { cur ->
            cur.copy(
                title = cur.title.ifBlank { title },
                thumbnailUrl = cur.thumbnailUrl ?: thumbnailUrl
            )
        }
        if (mediaTracks.isNotEmpty()) {
            addMediaTracks(mediaTracks, note)
        }
        if (captionTracks.isNotEmpty()) {
            addCaptionTracks(captionTracks, "Found ${captionTracks.size} caption(s)")
        }
        if (note.isNotBlank()) appendLog(note)
    }

    fun reloadAndRescan() {
        mainHandler.post {
            val url = webView.url ?: _snapshot.value.currentUrl
            if (url.isNotBlank()) {
                handlePageTransition(url, forceReset = true)
                webView.reload()
            }
        }
    }

    fun scanNow() {
        mainHandler.post {
            installCaptionObserverJs()
            inspectDomAndPlayer()
        }
    }

    fun triggerCaptionsInPlayer() {
        mainHandler.post {
            installCaptionObserverJs()
            val js = """
                (function() {
                    var mp = document.getElementById('movie_player') || document.querySelector('.html5-video-player');
                    if (mp) {
                        try { if (typeof mp.loadModule === 'function') mp.loadModule('captions'); } catch(e) {}
                        try { if (typeof mp.toggleSubtitlesOn === 'function') mp.toggleSubtitlesOn(); } catch(e) {}
                    }
                    var btn = document.querySelector('.ytp-subtitles-button');
                    if (btn && btn.getAttribute('aria-pressed') !== 'true') btn.click();
                    return 'ok';
                })();
            """.trimIndent()
            webView.evaluateJavascript(js) { res ->
                appendLog("CC trigger: $res")
                scheduleDomInspection(700L)
            }
        }
    }

    fun togglePlaybackInWebView() {
        mainHandler.post {
            installCaptionObserverJs()
            val js = """
                (function() {
                    var v = document.querySelector('video');
                    if (!v) return 'no_video';
                    if (v.paused) {
                        v.muted = false;
                        var p = v.play();
                        if (p && p.catch) p.catch(function(){});
                        return 'playing';
                    }
                    v.pause();
                    return 'paused';
                })();
            """.trimIndent()
            webView.evaluateJavascript(js) { res ->
                appendLog("Player: $res")
                scheduleDomInspection(600L)
            }
        }
    }

    /**
     * Requests HD (1080p/720p MP4) inside the live player and buffers briefly muted so
     * adaptive `video/mp4` + `audio/mp4` CDN requests are captured cleanly.
     */
    suspend fun forceHdQualityProbe(timeoutMs: Long = 5000L): Boolean {
        val hadHdBefore = _snapshot.value.mediaTracks.any { (it.height ?: 0) >= 720 && it.mimeType.equals("video/mp4", true) }
        mainHandler.post { triggerMutedPlaybackForCapture(3800L, seekToRefresh = true) }
        val found = withTimeoutOrNull(timeoutMs) {
            liveMediaEvents
                .filter { (it.height ?: 0) >= 720 && it.mimeType.equals("video/mp4", true) }
                .first()
            true
        } ?: false
        mainHandler.post { inspectDomAndPlayer() }
        return found || hadHdBefore || _snapshot.value.mediaTracks.any { (it.height ?: 0) >= 720 && it.mimeType.equals("video/mp4", true) }
    }

    /**
     * Fetches the subtitle payload directly through the active WebView browser session:
     * 1) Returns immediately if the live player already loaded this language.
     * 2) Switches YouTube's live player to the selected language track and captures its response.
     * 3) Falls back to in-page `fetch(url, { credentials: 'include' })` inside WebView.
     */
    suspend fun fetchCaptionViaWebView(
        track: ExtractedCaptionTrack,
        timeoutMs: Long = 7500L
    ): String? {
        val exactKey = "${track.languageCode.lowercase()}_${track.isAutoGenerated}"
        val langKey = "lang:${track.languageCode.lowercase()}"
        capturedCaptionBodies[exactKey]?.takeIf { it.isNotBlank() }?.let { return it }
        capturedCaptionBodies[langKey]?.takeIf { it.isNotBlank() }?.let { return it }

        mainHandler.post {
            installCaptionObserverJs()
            val langJson = gson.toJson(track.languageCode)
            val vssJson = gson.toJson(track.vssId ?: "")
            val isAutoJs = if (track.isAutoGenerated) "true" else "false"
            val js = """
                (function(lang, vssId, isAuto) {
                    var mp = document.getElementById('movie_player') || document.querySelector('.html5-video-player');
                    if (mp) {
                        try { if (typeof mp.loadModule === 'function') mp.loadModule('captions'); } catch(e) {}
                        try {
                            var list = (typeof mp.getOption === 'function') ? (mp.getOption('captions', 'tracklist') || []) : [];
                            var target = null;
                            for (var i = 0; i < list.length; i++) {
                                var t = list[i];
                                if (vssId && t.vss_id === vssId) { target = t; break; }
                                if (t.languageCode && t.languageCode.toLowerCase() === lang.toLowerCase()) {
                                    if (!target || ((t.kind === 'asr') === isAuto)) target = t;
                                }
                            }
                            var opt = target || (vssId ? { languageCode: lang, vss_id: vssId } : { languageCode: lang });
                            if (typeof mp.setOption === 'function') {
                                mp.setOption('captions', 'track', {});
                                setTimeout(function() {
                                    try { mp.setOption('captions', 'track', opt); } catch(e2) {}
                                }, 80);
                            }
                            if (typeof mp.toggleSubtitlesOn === 'function') mp.toggleSubtitlesOn();
                        } catch(e) {}
                    }
                    var ccBtn = document.querySelector('.ytp-subtitles-button, button[aria-label*="Captions"], button[aria-label*="Subtitles"]');
                    if (ccBtn && ccBtn.getAttribute('aria-pressed') !== 'true') {
                        try { ccBtn.click(); } catch(e) {}
                    }
                    var v = document.querySelector('video');
                    if (v && v.paused) {
                        try {
                            v.setAttribute('data-jf-cap-probe', '1');
                            v.muted = true;
                            var p = v.play();
                            if (p && p.catch) p.catch(function(){});
                        } catch(e) {}
                    }
                })($langJson, $vssJson, $isAutoJs);
            """.trimIndent()
            runCatching { webView.evaluateJavascript(js, null) }
        }

        val captured = withTimeoutOrNull(timeoutMs) {
            captionBodyEvents
                .filter { ev ->
                    ev.body.isNotBlank() && (
                        ev.languageCode.equals(track.languageCode, ignoreCase = true) ||
                            ev.languageCode.startsWith(track.languageCode.substringBefore('-'), ignoreCase = true)
                        )
                }
                .first()
                .body
        }

        mainHandler.post {
            val stopJs = """
                (function(){
                    var v = document.querySelector('video[data-jf-cap-probe="1"]');
                    if (v) { v.removeAttribute('data-jf-cap-probe'); if (!v.paused) v.pause(); }
                })();
            """.trimIndent()
            runCatching { webView.evaluateJavascript(stopJs, null) }
        }

        if (!captured.isNullOrBlank()) return captured

        // Fallback: check cache again in case event fired before collector attached
        capturedCaptionBodies[exactKey]?.takeIf { it.isNotBlank() }?.let { return it }
        capturedCaptionBodies[langKey]?.takeIf { it.isNotBlank() }?.let { return it }

        // Final in-page WebView fetch fallback (useful for non-YouTube VTT/SRT or tokenized URLs)
        return fetchUrlInsideWebView(track.baseUrl, 4000L)
    }

    /**
     * Ensures Chromium has buffered at least one live googlevideo.com stream for the current video
     * before starting a parallel download (avoids HTTP 403 from unplayed ytInitialPlayerResponse URLs).
     */
    suspend fun ensureLiveMediaCaptured(timeoutMs: Long = 4500L): List<ExtractedMediaTrack> {
        val currentLive = _snapshot.value.mediaTracks.filter { it.source == TrackSource.LIVE_NETWORK }
        if (currentLive.isNotEmpty()) return _snapshot.value.mediaTracks

        mainHandler.post { triggerMutedPlaybackForCapture(2800L) }
        withTimeoutOrNull(timeoutMs) {
            liveMediaEvents.first()
        }
        return _snapshot.value.mediaTracks
    }

    private suspend fun fetchUrlInsideWebView(url: String, timeoutMs: Long): String? {
        val reqId = UUID.randomUUID().toString()
        val deferred = CompletableDeferred<String?>()
        pendingWebFetches[reqId] = deferred
        mainHandler.post {
            val urlJson = gson.toJson(url)
            val idJson = gson.toJson(reqId)
            val js = """
                (function(u, id) {
                    fetch(u, { credentials: 'include' })
                        .then(function(r) { return r.ok ? r.text() : ''; })
                        .then(function(t) { window.JiroFetchBridge.onDirectFetchResult(id, t || ''); })
                        .catch(function() { window.JiroFetchBridge.onDirectFetchResult(id, ''); });
                })($urlJson, $idJson);
            """.trimIndent()
            runCatching { webView.evaluateJavascript(js, null) }
                .onFailure { deferred.complete(null) }
        }
        return try {
            withTimeoutOrNull(timeoutMs) { deferred.await() }?.takeIf { it.isNotBlank() }
        } finally {
            pendingWebFetches.remove(reqId)
        }
    }

    fun getCurrentHeaders(targetUrl: String): Map<String, String> =
        buildPageHeaders(targetUrl)

    fun destroy() {
        mainHandler.post {
            webView.stopLoading()
            webView.destroy()
        }
    }

    private fun handlePageTransition(url: String, forceReset: Boolean): Boolean {
        val pageKey = extractNavigationKey(url)
        if (!forceReset && pageKey == lastBaseKey) return false
        lastBaseKey = pageKey
        synchronized(lock) {
            rawMedia.clear()
            rawCaptions.clear()
        }
        capturedCaptionBodies.clear()
        _snapshot.update {
            it.copy(
                currentUrl = url,
                title = "",
                thumbnailUrl = null,
                hasFinishedScan = false,
                errorMessage = null,
                mediaTracks = emptyList(),
                captionTracks = emptyList()
            )
        }
        return true
    }

    private fun installCaptionObserverJs() {
        runCatching { webView.evaluateJavascript(DOCUMENT_START_SCRIPT_JS, null) }
    }

    private fun scheduleDomInspection(delayMs: Long) {
        mainHandler.postDelayed({ inspectDomAndPlayer() }, delayMs)
    }

    private fun scheduleMutedBufferProbe(delayMs: Long) {
        mainHandler.postDelayed({ triggerMutedPlaybackForCapture(3200L, seekToRefresh = false) }, delayMs)
    }

    private fun triggerMutedPlaybackForCapture(durationMs: Long, seekToRefresh: Boolean = false) {
        installCaptionObserverJs()
        val seekJs = if (seekToRefresh) "true" else "false"
        val playJs = """
            (function(doSeek) {
                var mp = document.getElementById('movie_player') || document.querySelector('.html5-video-player');
                if (mp) {
                    try {
                        var levels = (typeof mp.getAvailableQualityLevels === 'function') ? (mp.getAvailableQualityLevels() || []) : [];
                        var targetQ = 'hd1080';
                        if (levels.indexOf('hd1080') === -1 && levels.indexOf('hd720') !== -1) {
                            targetQ = 'hd720';
                        } else if (levels.length > 0 && levels.indexOf('hd1080') === -1 && levels.indexOf('hd720') === -1) {
                            targetQ = levels[0];
                        }
                        if (typeof mp.setPlaybackQualityRange === 'function') {
                            mp.setPlaybackQualityRange(targetQ, 'hd1080');
                        }
                        if (typeof mp.setPlaybackQuality === 'function') {
                            mp.setPlaybackQuality(targetQ);
                        }
                    } catch(e) {}
                }
                var v = document.querySelector('video');
                if (v) {
                    v.setAttribute('data-jf-probe', '1');
                    v.muted = true;
                    if (v.paused) {
                        var p = v.play();
                        if (p && typeof p.catch === 'function') p.catch(function(){});
                    }
                    if (doSeek && isFinite(v.duration) && v.duration > 3) {
                        try { v.currentTime = Math.min(v.duration - 1, v.currentTime + 1.5); } catch(e) {}
                    }
                }
            })($seekJs);
        """.trimIndent()
        runCatching { webView.evaluateJavascript(playJs, null) }
        mainHandler.postDelayed({
            val pauseJs = """
                (function() {
                    var v = document.querySelector('video[data-jf-probe="1"]');
                    if (v) {
                        v.removeAttribute('data-jf-probe');
                        if (!v.paused) v.pause();
                    }
                })();
            """.trimIndent()
            runCatching { webView.evaluateJavascript(pauseJs, null) }
            inspectDomAndPlayer()
        }, durationMs)
    }

    private fun inspectDomAndPlayer() {
        val currentUrl = webView.url ?: _snapshot.value.currentUrl
        val js = """
            (function() {
                try {
                    var out = {
                        title: document.title || '',
                        thumbnail: null,
                        playerResponseJson: null,
                        domVideoUrls: [],
                        domCaptionTracks: []
                    };
                    var ogTitle = document.querySelector('meta[property="og:title"]');
                    if (ogTitle && ogTitle.content) out.title = ogTitle.content;
                    var ogImg = document.querySelector('meta[property="og:image"]');
                    if (ogImg && ogImg.content) out.thumbnail = ogImg.content;
                    var ogVid = document.querySelector('meta[property="og:video"], meta[property="og:video:url"], meta[property="og:video:secure_url"]');
                    if (ogVid && ogVid.content) out.domVideoUrls.push(ogVid.content);

                    var pr = null;
                    var mp = document.getElementById('movie_player') || document.querySelector('.html5-video-player');
                    if (mp && typeof mp.getPlayerResponse === 'function') {
                        pr = mp.getPlayerResponse();
                    }
                    if (!pr && window.ytInitialPlayerResponse) {
                        pr = window.ytInitialPlayerResponse;
                    }
                    if (pr) {
                        try { out.playerResponseJson = JSON.stringify(pr); } catch (e) {}
                    }

                    document.querySelectorAll('video, video source').forEach(function(el) {
                        var s = el.currentSrc || el.src;
                        if (s && s.indexOf('http') === 0) out.domVideoUrls.push(s);
                    });
                    document.querySelectorAll('track').forEach(function(t) {
                        if (t.src && t.src.indexOf('http') === 0) {
                            out.domCaptionTracks.push({
                                src: t.src,
                                srclang: t.srclang || '',
                                label: t.label || ''
                            });
                        }
                    });
                    window.JiroFetchBridge.onDomInspected(JSON.stringify(out), window.location.href);
                } catch (err) {
                    window.JiroFetchBridge.onDomError(String(err));
                }
            })();
        """.trimIndent()
        runCatching { webView.evaluateJavascript(js, null) }
        if (currentUrl.isNotBlank()) {
            _snapshot.update { it.copy(currentUrl = currentUrl) }
        }
    }

    private inner class Bridge {
        @JavascriptInterface
        fun onDomInspected(payloadJson: String, pageUrl: String) {
            val headers = buildPageHeaders(pageUrl)
            val parsed = PlayerResponseParser.parseBridgePayload(payloadJson, headers, pageUrl)
            _snapshot.update { cur ->
                cur.copy(
                    title = parsed.title.ifBlank { cur.title },
                    thumbnailUrl = parsed.thumbnailUrl ?: cur.thumbnailUrl
                )
            }
            if (parsed.mediaTracks.isNotEmpty()) {
                addMediaTracks(parsed.mediaTracks, "Found ${parsed.mediaTracks.size} page stream(s)")
            }
            if (parsed.captionTracks.isNotEmpty()) {
                addCaptionTracks(parsed.captionTracks, "Found ${parsed.captionTracks.size} caption track(s)")
            }
        }

        @JavascriptInterface
        fun onCaptionBodyCaptured(rawUrl: String, bodyText: String) {
            if (bodyText.isBlank()) return
            val fullUrl = PlayerResponseParser.resolveUrl(_snapshot.value.currentUrl, rawUrl)
            val q = PlayerResponseParser.parseQueryParams(fullUrl)
            val lang = (q["tlang"] ?: q["lang"] ?: "und").lowercase()
            val isAuto = q["kind"].equals("asr", ignoreCase = true)
            capturedCaptionBodies["${lang}_$isAuto"] = bodyText
            capturedCaptionBodies["lang:$lang"] = bodyText
            appendLog("Captured live subtitle body ($lang, ${bodyText.length} chars)")
            captionBodyEvents.tryEmit(
                CapturedCaptionEvent(
                    url = fullUrl,
                    languageCode = lang,
                    isAuto = isAuto,
                    body = bodyText
                )
            )
        }

        @JavascriptInterface
        fun onDirectFetchResult(reqId: String, bodyText: String) {
            pendingWebFetches.remove(reqId)?.complete(bodyText.takeIf { it.isNotBlank() })
        }

        @JavascriptInterface
        fun onDomError(err: String) {
            appendLog("DOM inspect note: $err")
        }
    }

    private fun addMediaTracks(tracks: List<ExtractedMediaTrack>, logMsg: String) {
        var addedAny = false
        val merged = synchronized(lock) {
            val before = rawMedia.size
            rawMedia += tracks
            val deduped = PlayerResponseParser.deduplicateMedia(rawMedia)
            rawMedia.clear()
            rawMedia.addAll(deduped)
            addedAny = rawMedia.size != before || tracks.any { t -> deduped.any { it.cleanUrl == t.cleanUrl } }
            deduped
        }
        _snapshot.update { it.copy(mediaTracks = merged) }
        if (addedAny) appendLog(logMsg)
    }

    private fun addCaptionTracks(tracks: List<ExtractedCaptionTrack>, logMsg: String) {
        val merged = synchronized(lock) {
            rawCaptions += tracks
            val deduped = PlayerResponseParser.deduplicateCaptions(rawCaptions)
            rawCaptions.clear()
            rawCaptions.addAll(deduped)
            deduped
        }
        _snapshot.update { it.copy(captionTracks = merged) }
        appendLog(logMsg)
    }

    private fun appendLog(msg: String) {
        _snapshot.update { cur ->
            if (cur.logs.lastOrNull() == msg) cur
            else cur.copy(logs = (cur.logs + msg).takeLast(30))
        }
    }

    /**
     * Preserves Chromium's exact live request headers for intercepted media/caption URLs
     * without injecting unrelated site cookies onto googlevideo.com CDN requests.
     */
    private fun buildLiveRequestHeaders(url: String, reqHeaders: Map<String, String>?): Map<String, String> {
        val out = linkedMapOf<String, String>()
        reqHeaders?.forEach { (k, v) ->
            if (!k.equals("Range", ignoreCase = true) && v.isNotBlank()) {
                out[k] = v
            }
        }
        if (out.keys.none { it.equals("User-Agent", ignoreCase = true) } && lastUserAgent.isNotBlank()) {
            out["User-Agent"] = lastUserAgent
        }
        if (!url.contains("googlevideo.com", ignoreCase = true)) {
            val cookie = runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull()
            if (!cookie.isNullOrBlank() && out.keys.none { it.equals("Cookie", ignoreCase = true) }) {
                out["Cookie"] = cookie
            }
        }
        return out
    }

    private fun buildPageHeaders(pageUrl: String): Map<String, String> {
        val out = linkedMapOf<String, String>()
        if (lastUserAgent.isNotBlank()) out["User-Agent"] = lastUserAgent
        val origin = runCatching {
            val u = URI(pageUrl)
            "${u.scheme}://${u.host}"
        }.getOrNull()
        if (!origin.isNullOrBlank()) {
            out["Referer"] = pageUrl
            out["Origin"] = origin
        }
        val cookie = runCatching { CookieManager.getInstance().getCookie(pageUrl) }.getOrNull()
        if (!cookie.isNullOrBlank()) out["Cookie"] = cookie
        return out
    }

    companion object {
        private val DOCUMENT_START_SCRIPT_JS = """
            (function() {
                if (window.__jfDocInit) return;
                window.__jfDocInit = true;

                // 1) Encourage HTML5 video players to serve editing-ready H.264 MP4 + AAC M4A instead of WebM/VP9/AV1
                try {
                    if (window.MediaSource && window.MediaSource.isTypeSupported) {
                        var origIsSupported = window.MediaSource.isTypeSupported.bind(window.MediaSource);
                        window.MediaSource.isTypeSupported = function(mime) {
                            if (typeof mime === 'string') {
                                var m = mime.toLowerCase();
                                if (m.indexOf('webm') !== -1 || m.indexOf('vp8') !== -1 ||
                                    m.indexOf('vp9') !== -1 || m.indexOf('vp09') !== -1 ||
                                    m.indexOf('opus') !== -1 || m.indexOf('av01') !== -1) {
                                    return false;
                                }
                            }
                            return origIsSupported(mime);
                        };
                    }
                } catch(e) {}

                // 2) Set YouTube player default preference to 1080p/720p instead of 360p mobile saver
                try {
                    if (window.location && window.location.hostname && window.location.hostname.indexOf('youtube.com') !== -1) {
                        var now = Date.now();
                        localStorage.setItem('yt-player-quality', JSON.stringify({
                            data: JSON.stringify({ quality: 1080, previousQuality: 720 }),
                            expiration: now + 2592000000,
                            creation: now
                        }));
                    }
                } catch(e) {}

                // 3) Observe live XHR/Fetch subtitle responses from player session
                try {
                    function isCapUrl(u) {
                        if (!u || typeof u !== 'string') return false;
                        var l = u.toLowerCase();
                        return l.indexOf('timedtext') !== -1 || l.indexOf('.vtt') !== -1 || l.indexOf('.srt') !== -1;
                    }
                    var origOpen = XMLHttpRequest.prototype.open;
                    var origSend = XMLHttpRequest.prototype.send;
                    XMLHttpRequest.prototype.open = function(method, url) {
                        this.__jfUrl = (typeof url === 'string') ? url : String(url || '');
                        return origOpen.apply(this, arguments);
                    };
                    XMLHttpRequest.prototype.send = function() {
                        if (isCapUrl(this.__jfUrl)) {
                            this.addEventListener('load', function() {
                                try {
                                    if (this.responseText && this.responseText.length > 0 && window.JiroFetchBridge) {
                                        window.JiroFetchBridge.onCaptionBodyCaptured(this.__jfUrl, this.responseText);
                                    }
                                } catch(e) {}
                            });
                        }
                        return origSend.apply(this, arguments);
                    };
                    if (window.fetch) {
                        var origFetch = window.fetch;
                        window.fetch = function(input, init) {
                            var u = (typeof input === 'string') ? input : (input && input.url ? input.url : '');
                            var p = origFetch.apply(this, arguments);
                            if (isCapUrl(u)) {
                                p.then(function(resp) {
                                    try {
                                        resp.clone().text().then(function(txt) {
                                            if (txt && txt.length > 0 && window.JiroFetchBridge) {
                                                window.JiroFetchBridge.onCaptionBodyCaptured(u, txt);
                                            }
                                        }).catch(function(){});
                                    } catch(e) {}
                                }).catch(function(){});
                            }
                            return p;
                        };
                    }
                } catch(e) {}
            })();
        """.trimIndent()

        fun normalizeInputUrl(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.isBlank()) return ""
            val match = Regex("""https?://[^\s]+""", RegexOption.IGNORE_CASE).find(trimmed)
            if (match != null) return match.value
            return if (trimmed.contains('.') && !trimmed.contains(' ')) "https://$trimmed" else trimmed
        }

        private fun extractNavigationKey(url: String): String {
            val params = PlayerResponseParser.parseQueryParams(url)
            val v = params["v"]
            if (!v.isNullOrBlank()) return "yt:$v"
            return url.substringBefore('#')
        }
    }
}
