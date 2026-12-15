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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.net.URI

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

/**
 * Holds a real Android WebView instance to load video pages interactively, capture
 * live browser stream/caption requests, and inspect page/player metadata exposed by the DOM.
 */
class WebViewExtractorController(context: Context) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val _snapshot = MutableStateFlow(ExtractionSnapshot())
    val snapshot: StateFlow<ExtractionSnapshot> = _snapshot.asStateFlow()

    private val rawMedia = mutableListOf<ExtractedMediaTrack>()
    private val rawCaptions = mutableListOf<ExtractedCaptionTrack>()
    private val lock = Any()
    private var lastBaseKey: String = ""
    private var lastUserAgent: String = ""

    @SuppressLint("SetJavaScriptEnabled")
    val webView: WebView = WebView(context.applicationContext).apply {
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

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
        }
        lastUserAgent = settings.userAgentString.orEmpty()

        addJavascriptInterface(Bridge(), "JiroFetchBridge")

        webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                _snapshot.update { it.copy(loadProgress = newProgress) }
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
            }

            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                if (url != null) {
                    val transition = handlePageTransition(url, forceReset = isReload)
                    if (transition) {
                        scheduleDomInspection(900L)
                        scheduleDomInspection(2200L)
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
                val headers = buildHeaders(reqUrl, request.requestHeaders)

                val mediaTrack = PlayerResponseParser.inferMediaTrackFromUrl(reqUrl, headers)
                if (mediaTrack != null) {
                    addMediaTracks(listOf(mediaTrack), "Captured ${mediaTrack.qualityLabel}")
                }

                val captionTrack = PlayerResponseParser.inferCaptionTrackFromUrl(reqUrl, headers)
                if (captionTrack != null) {
                    addCaptionTracks(listOf(captionTrack), "Captured caption ${captionTrack.languageCode}")
                }

                return null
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
        mainHandler.post { inspectDomAndPlayer() }
    }

    fun triggerCaptionsInPlayer() {
        mainHandler.post {
            val js = """
                (function() {
                    var btn = document.querySelector('.ytp-subtitles-button');
                    if (btn) {
                        var pressed = btn.getAttribute('aria-pressed');
                        if (pressed !== 'true') btn.click();
                        return 'clicked_ytp_cc';
                    }
                    var v = document.querySelector('video');
                    if (v && v.textTracks && v.textTracks.length > 0) {
                        for (var i = 0; i < v.textTracks.length; i++) {
                            if (v.textTracks[i].mode !== 'showing') v.textTracks[i].mode = 'showing';
                        }
                        return 'enabled_text_tracks';
                    }
                    return 'no_cc_button';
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
            val js = """
                (function() {
                    var v = document.querySelector('video');
                    if (!v) return 'no_video';
                    if (v.paused) { v.muted = false; v.play(); return 'playing'; }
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

    fun getCurrentHeaders(targetUrl: String): Map<String, String> =
        buildHeaders(targetUrl, emptyMap())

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

    private fun scheduleDomInspection(delayMs: Long) {
        mainHandler.postDelayed({ inspectDomAndPlayer() }, delayMs)
    }

    private fun scheduleMutedBufferProbe(delayMs: Long) {
        mainHandler.postDelayed({
            val playJs = """
                (function() {
                    var v = document.querySelector('video');
                    if (v && v.paused) {
                        v.setAttribute('data-jf-probe', '1');
                        v.muted = true;
                        var p = v.play();
                        if (p && typeof p.catch === 'function') p.catch(function(){});
                    }
                })();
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
            }, 2200L)
        }, delayMs)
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
                    if (window.ytInitialPlayerResponse) {
                        pr = window.ytInitialPlayerResponse;
                    } else {
                        var mp = document.getElementById('movie_player');
                        if (mp && typeof mp.getPlayerResponse === 'function') {
                            pr = mp.getPlayerResponse();
                        }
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
            val headers = buildHeaders(pageUrl, emptyMap())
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

    private fun buildHeaders(url: String, reqHeaders: Map<String, String>): Map<String, String> {
        val out = linkedMapOf<String, String>()
        reqHeaders.forEach { (k, v) ->
            if (!k.equals("Range", ignoreCase = true) && v.isNotBlank()) {
                out[k] = v
            }
        }
        if (out.keys.none { it.equals("User-Agent", ignoreCase = true) } && lastUserAgent.isNotBlank()) {
            out["User-Agent"] = lastUserAgent
        }
        val cookie = runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull()
        if (!cookie.isNullOrBlank() && out.keys.none { it.equals("Cookie", ignoreCase = true) }) {
            out["Cookie"] = cookie
        }
        val pageOrigin = runCatching {
            val u = URI(_snapshot.value.currentUrl.ifBlank { url })
            "${u.scheme}://${u.host}"
        }.getOrNull()
        if (!pageOrigin.isNullOrBlank()) {
            out.putIfAbsent("Referer", _snapshot.value.currentUrl.ifBlank { "$pageOrigin/" })
            out.putIfAbsent("Origin", pageOrigin)
        }
        return out
    }

    companion object {
        fun normalizeInputUrl(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.isBlank()) return ""
            // Handle share-sheet text that includes title + URL like "Check this https://youtu.be/..."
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
