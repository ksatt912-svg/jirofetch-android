package com.jirofetch.app.engine.downloader

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

data class DownloadProgress(
    val downloadedBytes: Long,
    val totalBytes: Long,
    val workersUsed: Int,
    val chunked: Boolean
)

data class DownloadResult(
    val file: File,
    val totalBytes: Long,
    val usedChunked: Boolean,
    val workersUsed: Int
)

/**
 * High-speed parallel HTTP Range / query-range downloader using a 1-byte probe (`bytes=0-0`),
 * bounded coroutine workers, retry with progress rollback, `.part` atomic commit, and
 * lock-free direct-offset `FileChannel.write(ByteBuffer, position)` writes.
 */
object ParallelChunkDownloader {
    private val STALE_QUERY_PARAMS = Regex("(?<=[?&])(?:range|rn|rbuf)=[^&]*&?")
    private const val STREAM_BUFFER_SIZE = 64 * 1024
    private const val MAX_RETRIES_PER_CHUNK = 3

    fun stripRangeParams(rawUrl: String): String =
        rawUrl.replace(STALE_QUERY_PARAMS, "")
            .replace("?&", "?")
            .trimEnd('?', '&')

    fun appendQueryRange(baseUrl: String, start: Long, end: Long): String {
        val clean = stripRangeParams(baseUrl)
        val sep = if ('?' in clean) '&' else '?'
        return "$clean${sep}range=$start-$end"
    }

    internal fun shouldPreferQueryRange(url: String): Boolean =
        url.contains("googlevideo.com", ignoreCase = true)

    internal fun parseTotalBytesFromContentRange(contentRange: String?): Long {
        if (contentRange.isNullOrBlank()) return -1L
        val totalPart = contentRange.substringAfterLast('/', "").trim()
        if (totalPart.isEmpty() || totalPart == "*") return -1L
        return totalPart.toLongOrNull()?.takeIf { it > 0L } ?: -1L
    }

    internal fun buildChunks(totalBytes: Long, chunkSizeBytes: Long): List<LongRange> {
        if (totalBytes <= 0L) return emptyList()
        val safeChunk = chunkSizeBytes.coerceAtLeast(64L * 1024L)
        val chunks = mutableListOf<LongRange>()
        var start = 0L
        while (start < totalBytes) {
            val end = minOf(start + safeChunk - 1L, totalBytes - 1L)
            chunks += (start..end)
            start = end + 1L
        }
        return chunks
    }

    suspend fun download(
        client: OkHttpClient,
        url: String,
        destFile: File,
        headers: Map<String, String> = emptyMap(),
        workers: Int = 6,
        chunkSizeBytes: Long = 2L * 1024L * 1024L,
        preferQueryRange: Boolean = shouldPreferQueryRange(url),
        onProgress: (DownloadProgress) -> Unit = {}
    ): DownloadResult = withContext(Dispatchers.IO) {
        val cleanUrl = if (preferQueryRange) stripRangeParams(url) else url
        val probeUrl = if (preferQueryRange) appendQueryRange(cleanUrl, 0L, 0L) else cleanUrl
        val probeReq = Request.Builder()
            .url(probeUrl)
            .apply {
                headers.forEach { (k, v) -> if (k.isNotBlank() && v.isNotBlank()) header(k, v) }
                if (!preferQueryRange) header("Range", "bytes=0-0")
            }
            .build()

        var totalBytes = -1L
        var supportsRanges = false
        client.newCall(probeReq).execute().use { resp ->
            if (!resp.isSuccessful && resp.code != 206) {
                error("Probe failed with HTTP ${resp.code}")
            }
            val acceptRanges = resp.header("Accept-Ranges")?.trim().orEmpty()
            if (resp.code == 206 && !acceptRanges.equals("none", ignoreCase = true)) {
                totalBytes = parseTotalBytesFromContentRange(resp.header("Content-Range"))
                supportsRanges = totalBytes > 0L
            }
            if (totalBytes <= 0L) {
                totalBytes = resp.header("Content-Length")?.toLongOrNull()?.takeIf { it > 0L } ?: -1L
            }
        }

        val partFile = File(destFile.parentFile, "${destFile.name}.part").apply {
            parentFile?.mkdirs()
            if (exists()) delete()
        }

        val effectiveWorkers = workers.coerceIn(1, 8)
        if (!supportsRanges || totalBytes <= chunkSizeBytes || effectiveWorkers == 1) {
            return@withContext singleStreamFallback(
                client = client,
                url = cleanUrl,
                headers = headers,
                partFile = partFile,
                destFile = destFile,
                knownTotalBytes = totalBytes,
                onProgress = onProgress
            )
        }

        val chunks = buildChunks(totalBytes, chunkSizeBytes)
        val workerCount = effectiveWorkers.coerceIn(1, chunks.size)
        val nextIdx = AtomicInteger(0)
        val downloaded = AtomicLong(0L)

        try {
            RandomAccessFile(partFile, "rw").use { raf ->
                raf.setLength(totalBytes)
                val channel = raf.channel
                coroutineScope {
                    List(workerCount) {
                        launch(Dispatchers.IO) {
                            val buf = ByteArray(STREAM_BUFFER_SIZE)
                            while (isActive) {
                                val idx = nextIdx.getAndIncrement()
                                if (idx >= chunks.size) break
                                val range = chunks[idx]
                                val start = range.first
                                val end = range.last
                                var attempt = 0
                                while (true) {
                                    ensureActive()
                                    var chunkWritten = 0L
                                    try {
                                        val reqUrl = if (preferQueryRange) {
                                            appendQueryRange(cleanUrl, start, end)
                                        } else {
                                            cleanUrl
                                        }
                                        val req = Request.Builder()
                                            .url(reqUrl)
                                            .apply {
                                                headers.forEach { (k, v) ->
                                                    if (k.isNotBlank() && v.isNotBlank()) header(k, v)
                                                }
                                                if (!preferQueryRange) header("Range", "bytes=$start-$end")
                                            }
                                            .build()
                                        client.newCall(req).execute().use { resp ->
                                            if (resp.code != 206 && !(preferQueryRange && resp.isSuccessful)) {
                                                error("Chunk HTTP ${resp.code} for $start-$end")
                                            }
                                            val body = resp.body ?: error("Empty response body")
                                            val stream = body.byteStream()
                                            var pos = start
                                            val expectedMax = end - start + 1L
                                            while (isActive) {
                                                val n = stream.read(buf)
                                                if (n <= 0) break
                                                val safeLen = minOf(n.toLong(), expectedMax - chunkWritten).toInt()
                                                if (safeLen <= 0) break
                                                val bb = ByteBuffer.wrap(buf, 0, safeLen)
                                                while (bb.hasRemaining()) {
                                                    pos += channel.write(bb, pos)
                                                }
                                                chunkWritten += safeLen
                                                val doneNow = downloaded.addAndGet(safeLen.toLong())
                                                onProgress(
                                                    DownloadProgress(
                                                        downloadedBytes = doneNow.coerceAtMost(totalBytes),
                                                        totalBytes = totalBytes,
                                                        workersUsed = workerCount,
                                                        chunked = true
                                                    )
                                                )
                                            }
                                            if (chunkWritten < expectedMax) {
                                                error("Incomplete chunk $start-$end: got $chunkWritten / $expectedMax")
                                            }
                                        }
                                        break
                                    } catch (t: Throwable) {
                                        if (chunkWritten > 0L) downloaded.addAndGet(-chunkWritten)
                                        if (t is CancellationException) throw t
                                        if (++attempt >= MAX_RETRIES_PER_CHUNK) throw t
                                        delay(350L * attempt)
                                    }
                                }
                            }
                        }
                    }.joinAll()
                }
            }

            if (destFile.exists()) destFile.delete()
            check(partFile.renameTo(destFile)) { "Failed to rename ${partFile.name}" }
            DownloadResult(
                file = destFile,
                totalBytes = destFile.length(),
                usedChunked = true,
                workersUsed = workerCount
            )
        } catch (t: Throwable) {
            partFile.delete()
            throw t
        }
    }

    private suspend fun singleStreamFallback(
        client: OkHttpClient,
        url: String,
        headers: Map<String, String>,
        partFile: File,
        destFile: File,
        knownTotalBytes: Long,
        onProgress: (DownloadProgress) -> Unit
    ): DownloadResult = coroutineScope {
        try {
            val req = Request.Builder()
                .url(url)
                .apply {
                    headers.forEach { (k, v) -> if (k.isNotBlank() && v.isNotBlank()) header(k, v) }
                }
                .build()
            var written = 0L
            var total = knownTotalBytes
            client.newCall(req).execute().use { resp ->
                check(resp.isSuccessful) { "HTTP ${resp.code}" }
                val body = resp.body ?: error("Empty response body")
                if (total <= 0L) total = body.contentLength()
                val stream = body.byteStream()
                val buf = ByteArray(STREAM_BUFFER_SIZE)
                partFile.outputStream().use { out ->
                    while (isActive) {
                        val n = stream.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        written += n
                        onProgress(
                            DownloadProgress(
                                downloadedBytes = written,
                                totalBytes = total,
                                workersUsed = 1,
                                chunked = false
                            )
                        )
                    }
                }
            }
            if (destFile.exists()) destFile.delete()
            check(partFile.renameTo(destFile)) { "Failed to rename ${partFile.name}" }
            DownloadResult(
                file = destFile,
                totalBytes = destFile.length(),
                usedChunked = false,
                workersUsed = 1
            )
        } catch (t: Throwable) {
            partFile.delete()
            throw t
        }
    }
}
