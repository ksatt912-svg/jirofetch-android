package com.jirofetch.app.engine.srt

import com.jirofetch.app.engine.downloader.HttpClientFactory
import com.jirofetch.app.engine.extractor.ExtractedCaptionTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

object CaptionFetcher {

    fun withFormatParam(baseUrl: String, fmt: String): String {
        val stripped = baseUrl.replace(Regex("""(?<=[?&])fmt=[^&]*&?"""), "")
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
        val candidates = if (track.baseUrl.contains("timedtext", ignoreCase = true)) {
            listOf(
                withFormatParam(track.baseUrl, "json3"),
                withFormatParam(track.baseUrl, "vtt"),
                withFormatParam(track.baseUrl, "srv3"),
                track.baseUrl
            ).distinct()
        } else {
            listOf(track.baseUrl)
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
