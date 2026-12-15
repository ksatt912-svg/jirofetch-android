package com.jirofetch.app.service

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.jirofetch.app.engine.downloader.HttpClientFactory
import com.jirofetch.app.engine.downloader.ParallelChunkDownloader
import com.jirofetch.app.engine.extractor.ExtractedMediaTrack
import com.jirofetch.app.engine.muxer.LosslessAvMuxer
import com.jirofetch.app.util.MediaStoreExportHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID

enum class TaskState {
    QUEUED,
    DOWNLOADING,
    MUXING,
    COMPLETED,
    FAILED,
    CANCELLED
}

data class DownloadTaskUi(
    val id: String,
    val title: String,
    val detailLabel: String,
    val state: TaskState,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = -1L,
    val speedBytesPerSec: Long = 0L,
    val workers: Int = 6,
    val usedQueryRange: Boolean = false,
    val outputFile: File? = null,
    val errorMessage: String? = null
) {
    val progressFraction: Float
        get() = if (totalBytes > 0L) (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
}

data class LibraryItem(
    val file: File,
    val isVideo: Boolean,
    val sizeBytes: Long,
    val lastModifiedMs: Long
)

object DownloadRepository {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = mutableMapOf<String, Job>()

    private val _tasks = MutableStateFlow<List<DownloadTaskUi>>(emptyList())
    val tasks: StateFlow<List<DownloadTaskUi>> = _tasks.asStateFlow()

    private val _library = MutableStateFlow<List<LibraryItem>>(emptyList())
    val library: StateFlow<List<LibraryItem>> = _library.asStateFlow()

    fun refreshLibrary(context: Context) {
        val dir = exportsDir(context)
        val items = dir.listFiles()
            ?.filter { it.isFile && !it.name.endsWith(".part") && !it.name.endsWith(".tmp") }
            ?.sortedByDescending { it.lastModified() }
            ?.map {
                LibraryItem(
                    file = it,
                    isVideo = it.extension.equals("mp4", true) || it.extension.equals("webm", true),
                    sizeBytes = it.length(),
                    lastModifiedMs = it.lastModified()
                )
            }
            .orEmpty()
        _library.value = items
    }

    fun deleteLibraryItem(context: Context, file: File) {
        runCatching { file.delete() }
        refreshLibrary(context)
    }

    fun enqueueSingleDownload(
        context: Context,
        title: String,
        url: String,
        headers: Map<String, String>,
        ext: String,
        detailLabel: String,
        workers: Int,
        chunkSizeBytes: Long,
        forceQueryRange: Boolean?,
        knownTotalBytes: Long = -1L
    ): String {
        val appCtx = context.applicationContext
        val id = UUID.randomUUID().toString()
        val safeName = MediaStoreExportHelper.sanitizeFileName(title, ext)
        val outFile = uniqueFile(exportsDir(appCtx), safeName)
        val preferQuery = forceQueryRange ?: ParallelChunkDownloader.shouldPreferQueryRange(url)

        val initial = DownloadTaskUi(
            id = id,
            title = safeName,
            detailLabel = detailLabel,
            state = TaskState.QUEUED,
            workers = workers,
            usedQueryRange = preferQuery
        )
        _tasks.update { listOf(initial) + it }
        ensureServiceStarted(appCtx)

        val job = scope.launch {
            var lastTickMs = System.currentTimeMillis()
            var lastTickBytes = 0L
            var currentSpeed = 0L
            try {
                updateTask(id) { it.copy(state = TaskState.DOWNLOADING) }
                ParallelChunkDownloader.download(
                    client = HttpClientFactory.shared,
                    url = url,
                    destFile = outFile,
                    headers = headers,
                    workers = workers,
                    chunkSizeBytes = chunkSizeBytes,
                    preferQueryRange = preferQuery,
                    knownTotalBytes = knownTotalBytes
                ) { prog ->
                    val now = System.currentTimeMillis()
                    val dt = now - lastTickMs
                    if (dt >= 450L) {
                        val db = (prog.downloadedBytes - lastTickBytes).coerceAtLeast(0L)
                        currentSpeed = (db * 1000L) / dt
                        lastTickMs = now
                        lastTickBytes = prog.downloadedBytes
                    }
                    updateTask(id) {
                        it.copy(
                            state = TaskState.DOWNLOADING,
                            downloadedBytes = prog.downloadedBytes,
                            totalBytes = prog.totalBytes,
                            speedBytesPerSec = currentSpeed,
                            workers = prog.workersUsed
                        )
                    }
                }
                if (ext.equals("mp4", true)) {
                    MediaStoreExportHelper.exportVideoToGallery(appCtx, outFile, outFile.nameWithoutExtension)
                }
                updateTask(id) {
                    it.copy(
                        state = TaskState.COMPLETED,
                        downloadedBytes = outFile.length(),
                        totalBytes = outFile.length(),
                        speedBytesPerSec = 0L,
                        outputFile = outFile
                    )
                }
                refreshLibrary(appCtx)
            } catch (_: CancellationException) {
                outFile.delete()
                updateTask(id) { it.copy(state = TaskState.CANCELLED, speedBytesPerSec = 0L) }
            } catch (t: Throwable) {
                outFile.delete()
                updateTask(id) {
                    it.copy(
                        state = TaskState.FAILED,
                        speedBytesPerSec = 0L,
                        errorMessage = t.message ?: "Download failed"
                    )
                }
            } finally {
                jobs.remove(id)
            }
        }
        jobs[id] = job
        return id
    }

    fun enqueueAdaptiveMuxDownload(
        context: Context,
        title: String,
        videoTrack: ExtractedMediaTrack,
        audioTrack: ExtractedMediaTrack,
        workers: Int,
        chunkSizeBytes: Long,
        forceQueryRange: Boolean?
    ): String {
        val appCtx = context.applicationContext
        val id = UUID.randomUUID().toString()
        val safeName = MediaStoreExportHelper.sanitizeFileName(title, "mp4")
        val finalMp4 = uniqueFile(exportsDir(appCtx), safeName)
        val scratchDir = File(appCtx.cacheDir, "mux_$id").apply { mkdirs() }
        val videoTemp = File(scratchDir, "video.mp4")
        val audioTemp = File(scratchDir, "audio.m4a")
        val preferQueryV = forceQueryRange ?: ParallelChunkDownloader.shouldPreferQueryRange(videoTrack.cleanUrl)
        val preferQueryA = forceQueryRange ?: ParallelChunkDownloader.shouldPreferQueryRange(audioTrack.cleanUrl)

        val initial = DownloadTaskUi(
            id = id,
            title = safeName,
            detailLabel = "${videoTrack.qualityLabel} + ${audioTrack.qualityLabel} · Mux",
            state = TaskState.QUEUED,
            workers = workers,
            usedQueryRange = preferQueryV
        )
        _tasks.update { listOf(initial) + it }
        ensureServiceStarted(appCtx)

        val job = scope.launch {
            var lastTickMs = System.currentTimeMillis()
            var lastTickBytes = 0L
            var currentSpeed = 0L
            try {
                updateTask(id) { it.copy(state = TaskState.DOWNLOADING) }
                var vDone = 0L
                var vTotal = videoTrack.contentLength ?: -1L
                var aTotal = audioTrack.contentLength ?: -1L

                ParallelChunkDownloader.download(
                    client = HttpClientFactory.shared,
                    url = videoTrack.cleanUrl,
                    destFile = videoTemp,
                    headers = videoTrack.headers,
                    workers = workers,
                    chunkSizeBytes = chunkSizeBytes,
                    preferQueryRange = preferQueryV,
                    knownTotalBytes = videoTrack.contentLength ?: -1L
                ) { prog ->
                    vDone = prog.downloadedBytes
                    if (prog.totalBytes > 0L) vTotal = prog.totalBytes
                    val now = System.currentTimeMillis()
                    val dt = now - lastTickMs
                    if (dt >= 450L) {
                        val db = (vDone - lastTickBytes).coerceAtLeast(0L)
                        currentSpeed = (db * 1000L) / dt
                        lastTickMs = now
                        lastTickBytes = vDone
                    }
                    val estTotal = if (vTotal > 0L && aTotal > 0L) vTotal + aTotal else vTotal
                    updateTask(id) {
                        it.copy(
                            state = TaskState.DOWNLOADING,
                            downloadedBytes = vDone,
                            totalBytes = estTotal,
                            speedBytesPerSec = currentSpeed,
                            workers = prog.workersUsed
                        )
                    }
                }

                lastTickMs = System.currentTimeMillis()
                lastTickBytes = 0L
                ParallelChunkDownloader.download(
                    client = HttpClientFactory.shared,
                    url = audioTrack.cleanUrl,
                    destFile = audioTemp,
                    headers = audioTrack.headers,
                    workers = minOf(workers, 4),
                    chunkSizeBytes = chunkSizeBytes,
                    preferQueryRange = preferQueryA,
                    knownTotalBytes = audioTrack.contentLength ?: -1L
                ) { prog ->
                    val aDone = prog.downloadedBytes
                    if (prog.totalBytes > 0L) aTotal = prog.totalBytes
                    val now = System.currentTimeMillis()
                    val dt = now - lastTickMs
                    if (dt >= 450L) {
                        val db = (aDone - lastTickBytes).coerceAtLeast(0L)
                        currentSpeed = (db * 1000L) / dt
                        lastTickMs = now
                        lastTickBytes = aDone
                    }
                    val combinedTotal = if (vTotal > 0L && aTotal > 0L) vTotal + aTotal else -1L
                    updateTask(id) {
                        it.copy(
                            state = TaskState.DOWNLOADING,
                            downloadedBytes = videoTemp.length() + aDone,
                            totalBytes = combinedTotal,
                            speedBytesPerSec = currentSpeed
                        )
                    }
                }

                updateTask(id) { it.copy(state = TaskState.MUXING, speedBytesPerSec = 0L) }
                LosslessAvMuxer.muxVideoAndAudio(videoTemp, audioTemp, finalMp4)
                MediaStoreExportHelper.exportVideoToGallery(appCtx, finalMp4, finalMp4.nameWithoutExtension)

                updateTask(id) {
                    it.copy(
                        state = TaskState.COMPLETED,
                        downloadedBytes = finalMp4.length(),
                        totalBytes = finalMp4.length(),
                        speedBytesPerSec = 0L,
                        outputFile = finalMp4
                    )
                }
                refreshLibrary(appCtx)
            } catch (_: CancellationException) {
                finalMp4.delete()
                updateTask(id) { it.copy(state = TaskState.CANCELLED, speedBytesPerSec = 0L) }
            } catch (t: Throwable) {
                finalMp4.delete()
                updateTask(id) {
                    it.copy(
                        state = TaskState.FAILED,
                        speedBytesPerSec = 0L,
                        errorMessage = t.message ?: "Mux/download failed"
                    )
                }
            } finally {
                scratchDir.deleteRecursively()
                jobs.remove(id)
            }
        }
        jobs[id] = job
        return id
    }

    fun cancelTask(taskId: String) {
        jobs[taskId]?.cancel()
    }

    fun removeTask(taskId: String) {
        jobs.remove(taskId)?.cancel()
        _tasks.update { list -> list.filterNot { it.id == taskId } }
    }

    private fun updateTask(id: String, transform: (DownloadTaskUi) -> DownloadTaskUi) {
        _tasks.update { list -> list.map { if (it.id == id) transform(it) else it } }
    }

    private fun ensureServiceStarted(context: Context) {
        val intent = Intent(context, DownloadForegroundService::class.java)
        runCatching { ContextCompat.startForegroundService(context, intent) }
    }

    private fun exportsDir(context: Context): File =
        File(context.getExternalFilesDir(null) ?: context.filesDir, "exports").apply { mkdirs() }

    private fun uniqueFile(dir: File, name: String): File {
        var candidate = File(dir, name)
        if (!candidate.exists()) return candidate
        val stem = name.substringBeforeLast('.')
        val ext = name.substringAfterLast('.', "")
        var idx = 1
        while (candidate.exists()) {
            val next = if (ext.isNotEmpty()) "${stem}_$idx.$ext" else "${stem}_$idx"
            candidate = File(dir, next)
            idx++
        }
        return candidate
    }
}
