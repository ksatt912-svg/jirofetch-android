package com.jirofetch.app

import com.jirofetch.app.engine.downloader.HttpClientFactory
import com.jirofetch.app.engine.downloader.ParallelChunkDownloader
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ParallelChunkDownloaderTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `stripRangeParams removes consecutive stale params cleanly`() {
        val url = "https://rr1---sn.googlevideo.com/videoplayback?expire=999&range=0-999&rn=4&rbuf=1234&mime=video/mp4"
        val clean = ParallelChunkDownloader.stripRangeParams(url)
        assertEquals(
            "https://rr1---sn.googlevideo.com/videoplayback?expire=999&mime=video/mp4",
            clean
        )

        val appended = ParallelChunkDownloader.appendQueryRange(url, 100L, 299L)
        assertEquals(
            "https://rr1---sn.googlevideo.com/videoplayback?expire=999&mime=video/mp4&range=100-299",
            appended
        )
    }

    @Test
    fun `stripRangeParams keeps query params starting with myrange intact`() {
        val url = "https://cdn.example.com/file?myrange=42&range=0-10"
        assertEquals("https://cdn.example.com/file?myrange=42", ParallelChunkDownloader.stripRangeParams(url))
    }

    @Test
    fun `parallel range download reassembles exact payload via MockWebServer`() = runTest {
        val payload = ByteArray(450 * 1024) { idx -> ((idx * 31 + 7) and 0xFF).toByte() }
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val rangeHdr = request.getHeader("Range") ?: return MockResponse().setResponseCode(500)
                val match = Regex("""bytes=(\d+)-(\d+)""").matchEntire(rangeHdr)
                    ?: return MockResponse().setResponseCode(400)
                val start = match.groupValues[1].toInt()
                val end = minOf(match.groupValues[2].toInt(), payload.size - 1)
                val slice = payload.copyOfRange(start, end + 1)
                val buf = Buffer().write(slice)
                return MockResponse()
                    .setResponseCode(206)
                    .setHeader("Accept-Ranges", "bytes")
                    .setHeader("Content-Range", "bytes $start-$end/${payload.size}")
                    .setBody(buf)
            }
        }
        server.start()
        try {
            val dest = tmp.newFile("range_out.bin").apply { delete() }
            val result = ParallelChunkDownloader.download(
                client = HttpClientFactory.create(8),
                url = server.url("/video.mp4").toString(),
                destFile = dest,
                workers = 4,
                chunkSizeBytes = 100L * 1024L,
                preferQueryRange = false
            )
            assertTrue(result.usedChunked)
            assertEquals(payload.size.toLong(), dest.length())
            assertArrayEquals(payload, dest.readBytes())
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `query range mode downloads via &range query param when enabled`() = runTest {
        val payload = ByteArray(320 * 1024) { idx -> (idx % 251).toByte() }
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val qRange = request.requestUrl?.queryParameter("range")
                    ?: return MockResponse().setResponseCode(400)
                val parts = qRange.split('-')
                val start = parts[0].toInt()
                val end = minOf(parts[1].toInt(), payload.size - 1)
                val slice = payload.copyOfRange(start, end + 1)
                return MockResponse()
                    .setResponseCode(206)
                    .setHeader("Content-Range", "bytes $start-$end/${payload.size}")
                    .setBody(Buffer().write(slice))
            }
        }
        server.start()
        try {
            val dest = tmp.newFile("qrange_out.bin").apply { delete() }
            val result = ParallelChunkDownloader.download(
                client = HttpClientFactory.create(8),
                url = server.url("/videoplayback?expire=10&range=0-1&rn=2").toString(),
                destFile = dest,
                workers = 4,
                chunkSizeBytes = 64L * 1024L,
                preferQueryRange = true
            )
            assertTrue(result.usedChunked)
            assertArrayEquals(payload, dest.readBytes())
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `falls back cleanly to single stream when server returns 200 without range support`() = runTest {
        val payload = ByteArray(150 * 1024) { 0x5A }
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return MockResponse()
                    .setResponseCode(200)
                    .setHeader("Accept-Ranges", "none")
                    .setBody(Buffer().write(payload))
            }
        }
        server.start()
        try {
            val dest = tmp.newFile("single_out.bin").apply { delete() }
            val result = ParallelChunkDownloader.download(
                client = HttpClientFactory.create(4),
                url = server.url("/plain.mp4").toString(),
                destFile = dest,
                workers = 4,
                chunkSizeBytes = 64L * 1024L,
                preferQueryRange = false
            )
            assertFalse(result.usedChunked)
            assertEquals(1, result.workersUsed)
            assertArrayEquals(payload, dest.readBytes())
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `googlevideo query-range mode handles HTTP 200 1-byte probe using clen query param`() = runTest {
        val payload = ByteArray(260 * 1024) { idx -> ((idx * 17 + 3) and 0xFF).toByte() }
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val qRange = request.requestUrl?.queryParameter("range")
                    ?: return MockResponse().setResponseCode(400)
                val parts = qRange.split('-')
                val start = parts[0].toInt()
                val end = minOf(parts[1].toInt(), payload.size - 1)
                val slice = payload.copyOfRange(start, end + 1)
                // Simulate GoogleVideo returning HTTP 200 OK (no Content-Range header) for &range=
                return MockResponse()
                    .setResponseCode(200)
                    .setBody(Buffer().write(slice))
            }
        }
        server.start()
        try {
            val dest = tmp.newFile("gv200_out.bin").apply { delete() }
            val result = ParallelChunkDownloader.download(
                client = HttpClientFactory.create(8),
                url = server.url("/videoplayback?itag=18&clen=${payload.size}&range=0-99").toString(),
                destFile = dest,
                workers = 4,
                chunkSizeBytes = 64L * 1024L,
                preferQueryRange = true
            )
            assertTrue(result.usedChunked)
            assertEquals(payload.size.toLong(), dest.length())
            assertArrayEquals(payload, dest.readBytes())
        } finally {
            server.shutdown()
        }
    }
}
