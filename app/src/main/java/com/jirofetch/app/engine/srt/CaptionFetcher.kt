package com.jirofetch.app.engine.srt

import com.jirofetch.app.engine.downloader.HttpClientFactory
import com.jirofetch.app.engine.extractor.ExtractedCaptionTrack
import com.jirofetch.app.engine.extractor.PlayerResponseParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

object CaptionFetcher {

    fun normalizeTrackUrl(baseUrl: String): String =
        PlayerResponseParser.resolveUrl("https://www.youtube.com/", baseUrl)

    fun withFormatParam(baseUrl: String, fmt: String): String {
        val absolute = normalizeTrackUrl(baseUrl)
        val stripped = absolute.replace(Regex("""(?<=[?&])fmt=[^&]*&?"""), "")
            .replace("?&", "?")
            .trimEnd('?', '&')
        val sep = if ('?' in stripped) '&' else '?'
        return "$stripped${sep}fmt=$fmt"
    }

    suspend fun fetchAndConvert(
        track: ExtractedCaptionTrack,
        options: SrtCleanOptions = SrtCleanOptions(),
        client: OkHttpClient = HttpClientFactory.shared
    ): SrtConversionResult = withContext(Dispatchers.IO) {
        val resolvedBase = normalizeTrackUrl(track.baseUrl)
        val candidates = if (resolvedBase.contains("timedtext", ignoreCase = true)) {
            listOf(
                withFormatParam(resolvedBase, "json3"),
                withFormatParam(resolvedBase, "vtt"),
                withFormatParam(resolvedBase, "srv3"),
                resolvedBase
            ).distinct()
        } else {
            listOf(resolvedBase)
        }

        var lastError: String? = null
        for (url in candidates) {
            val req = Request.Builder()
                .url(url)
                .apply {
                    track.headers.forEach { (k, v) ->
                        if (k.isNotBlank() && v.isNotBlank()) header(k, v)
                    }
                }
                .build()
            val bodyText = runCatching {
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        lastError = "HTTP ${resp.code}"
                        return@use ""
                    }
                    resp.body?.string().orEmpty()
                }
            }.onFailure { lastError = it.message }.getOrDefault("")

            if (bodyText.isNotBlank()) {
                val converted = SrtConverterEngine.convert(bodyText, options)
                if (converted.cues.isNotEmpty()) {
                    return@withContext converted
                }
            }
        }
        error("Could not extract subtitle cues (${lastError ?: "empty response"})")
    }
}
