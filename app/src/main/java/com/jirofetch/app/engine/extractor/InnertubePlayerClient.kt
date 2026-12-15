package com.jirofetch.app.engine.extractor

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.jirofetch.app.engine.downloader.HttpClientFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

data class InnertubeFetchResult(
    val title: String = "",
    val thumbnailUrl: String? = null,
    val mediaTracks: List<ExtractedMediaTrack> = emptyList(),
    val captionTracks: List<ExtractedCaptionTrack> = emptyList(),
    val statusNote: String = ""
)

/**
 * Fetches direct adaptive `.mp4` (`1080p`, `720p`, `480p`, `360p`) and `.m4a` audio streams
 * from YouTube's public `youtubei/v1/player` API (non-SABR GET URLs suitable for parallel
 * HTTP range chunk downloads + lossless MediaMuxer).
 */
object InnertubePlayerClient {
    private const val PLAYER_URL = "https://www.youtube.com/youtubei/v1/player?prettyPrint=false"
    private const val VR_UA =
        "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"
    private const val IOS_UA =
        "com.google.ios.youtube/19.45.4 (iPhone16,2; U; CPU iOS 18_1_0 like Mac OS X;)"

    private val videoIdPatterns = listOf(
        Regex("""(?:[?&]v=|youtu\.be/|/shorts/|/embed/|/live/)([A-Za-z0-9_-]{11})""")
    )

    fun extractVideoId(rawUrl: String): String? {
        for (regex in videoIdPatterns) {
            val match = regex.find(rawUrl)
            if (match != null) return match.groupValues[1]
        }
        return null
    }

    suspend fun fetchDirectStreams(
        videoId: String,
        client: OkHttpClient = HttpClientFactory.shared
    ): InnertubeFetchResult = withContext(Dispatchers.IO) {
        val clientsToTry = listOf(
            ClientProfile(
                name = "ANDROID_VR",
                version = "1.60.19",
                userAgent = VR_UA,
                extraFields = mapOf("androidSdkVersion" to 32)
            ),
            ClientProfile(
                name = "IOS",
                version = "19.45.4",
                userAgent = IOS_UA,
                extraFields = mapOf("deviceMake" to "Apple", "deviceModel" to "iPhone16,2")
            )
        )

        var lastNote = "No direct streams"
        for (profile in clientsToTry) {
            val res = runCatching { queryClient(videoId, profile, client) }.getOrNull()
            if (res != null && res.mediaTracks.isNotEmpty()) {
                return@withContext res
            }
            if (res != null && res.statusNote.isNotBlank()) {
                lastNote = res.statusNote
            }
        }
        InnertubeFetchResult(statusNote = lastNote)
    }

    private data class ClientProfile(
        val name: String,
        val version: String,
        val userAgent: String,
        val extraFields: Map<String, Any> = emptyMap()
    )

    private fun queryClient(
        videoId: String,
        profile: ClientProfile,
        httpClient: OkHttpClient
    ): InnertubeFetchResult {
        val clientObj = JsonObject().apply {
            addProperty("clientName", profile.name)
            addProperty("clientVersion", profile.version)
            addProperty("hl", "en")
            addProperty("gl", "US")
            profile.extraFields.forEach { (k, v) ->
                when (v) {
                    is Number -> addProperty(k, v)
                    is String -> addProperty(k, v)
                    is Boolean -> addProperty(k, v)
                }
            }
        }
        val contextObj = JsonObject().apply { add("client", clientObj) }
        val payload = JsonObject().apply {
            addProperty("videoId", videoId)
            add("context", contextObj)
            addProperty("contentCheckOk", true)
            addProperty("racyCheckOk", true)
        }

        val req = Request.Builder()
            .url(PLAYER_URL)
            .header("Content-Type", "application/json")
            .header("User-Agent", profile.userAgent)
            .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        val rawJson = httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                return InnertubeFetchResult(statusNote = "${profile.name} HTTP ${resp.code}")
            }
            resp.body?.string().orEmpty()
        }
        if (rawJson.isBlank()) return InnertubeFetchResult(statusNote = "${profile.name} empty")

        val root = runCatching { JsonParser.parseString(rawJson).asJsonObject }.getOrNull()
            ?: return InnertubeFetchResult(statusNote = "${profile.name} invalid JSON")

        val status = root.getAsJsonObject("playabilityStatus")?.get("status")?.asString.orEmpty()
        val reason = root.getAsJsonObject("playabilityStatus")?.get("reason")?.asString.orEmpty()
        if (!status.equals("OK", ignoreCase = true)) {
            return InnertubeFetchResult(statusNote = "${profile.name}: $status $reason".trim())
        }

        val headers = mapOf("User-Agent" to profile.userAgent)
        val parsed = PlayerResponseParser.parsePlayerResponseObject(
            pr = root,
            headers = headers,
            pageUrl = "https://www.youtube.com/watch?v=$videoId",
            sourceOverride = TrackSource.INNERTUBE_DIRECT
        )
        return InnertubeFetchResult(
            title = parsed.title,
            thumbnailUrl = parsed.thumbnailUrl,
            mediaTracks = parsed.mediaTracks,
            captionTracks = parsed.captionTracks,
            statusNote = "${profile.name}: ${parsed.mediaTracks.size} direct stream(s)"
        )
    }
}
