package com.jirofetch.app.engine.muxer

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer

/**
 * Lossless A/V muxer combining separate adaptive video + audio files into an MP4
 * via MediaExtractor + MediaMuxer with zero re-encoding and preserved orientation.
 */
object LosslessAvMuxer {

    internal fun normalizeRotationDegrees(rawDegrees: Int): Int {
        val mod = ((rawDegrees % 360) + 360) % 360
        return when (((mod + 45) / 90) % 4) {
            1 -> 90
            2 -> 180
            3 -> 270
            else -> 0
        }
    }

    private fun extractRotationDegrees(videoFile: File, videoFormat: MediaFormat?): Int {
        if (videoFormat != null && videoFormat.containsKey(MediaFormat.KEY_ROTATION)) {
            val fromFmt = runCatching { videoFormat.getInteger(MediaFormat.KEY_ROTATION) }.getOrNull()
            if (fromFmt != null) return normalizeRotationDegrees(fromFmt)
        }
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(videoFile.absolutePath)
            val raw = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                ?.toIntOrNull() ?: 0
            normalizeRotationDegrees(raw)
        } catch (_: Throwable) {
            0
        } finally {
            runCatching { retriever.release() }
        }
    }

    suspend fun muxVideoAndAudio(
        videoFile: File,
        audioFile: File,
        outputMp4: File
    ): File = withContext(Dispatchers.IO) {
        require(videoFile.exists() && videoFile.length() > 0L) { "Video track missing" }
        require(audioFile.exists() && audioFile.length() > 0L) { "Audio track missing" }
        outputMp4.parentFile?.mkdirs()

        val tempOut = File(outputMp4.parentFile, "${outputMp4.name}.mux.tmp").apply {
            if (exists()) delete()
        }

        val videoExtractor = MediaExtractor()
        val audioExtractor = MediaExtractor()
        var muxer: MediaMuxer? = null

        try {
            videoExtractor.setDataSource(videoFile.absolutePath)
            audioExtractor.setDataSource(audioFile.absolutePath)

            var videoTrackIn = -1
            var videoFormat: MediaFormat? = null
            for (i in 0 until videoExtractor.trackCount) {
                val fmt = videoExtractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/")) {
                    videoTrackIn = i
                    videoFormat = fmt
                    break
                }
            }
            require(videoTrackIn >= 0 && videoFormat != null) { "No video track in ${videoFile.name}" }

            var audioTrackIn = -1
            var audioFormat: MediaFormat? = null
            for (i in 0 until audioExtractor.trackCount) {
                val fmt = audioExtractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) {
                    audioTrackIn = i
                    audioFormat = fmt
                    break
                }
            }
            require(audioTrackIn >= 0 && audioFormat != null) { "No audio track in ${audioFile.name}" }

            muxer = MediaMuxer(tempOut.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val orientationHint = extractRotationDegrees(videoFile, videoFormat)
            muxer.setOrientationHint(orientationHint)

            val videoTrackOut = muxer.addTrack(videoFormat)
            val audioTrackOut = muxer.addTrack(audioFormat)
            muxer.start()

            val bufferSize = maxOf(
                runCatching { videoFormat.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) }.getOrDefault(0),
                runCatching { audioFormat.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) }.getOrDefault(0),
                1024 * 1024
            )
            val buffer = ByteBuffer.allocate(bufferSize)
            val info = MediaCodec.BufferInfo()

            videoExtractor.selectTrack(videoTrackIn)
            while (true) {
                ensureActive()
                val size = videoExtractor.readSampleData(buffer, 0)
                if (size < 0) break
                info.offset = 0
                info.size = size
                info.presentationTimeUs = videoExtractor.sampleTime.coerceAtLeast(0L)
                info.flags = videoExtractor.sampleFlags
                muxer.writeSampleData(videoTrackOut, buffer, info)
                videoExtractor.advance()
            }

            audioExtractor.selectTrack(audioTrackIn)
            while (true) {
                ensureActive()
                val size = audioExtractor.readSampleData(buffer, 0)
                if (size < 0) break
                info.offset = 0
                info.size = size
                info.presentationTimeUs = audioExtractor.sampleTime.coerceAtLeast(0L)
                info.flags = audioExtractor.sampleFlags
                muxer.writeSampleData(audioTrackOut, buffer, info)
                audioExtractor.advance()
            }

            muxer.stop()
            muxer.release()
            muxer = null

            if (outputMp4.exists()) outputMp4.delete()
            check(tempOut.renameTo(outputMp4)) { "Failed to finalize ${outputMp4.name}" }
            outputMp4
        } catch (t: Throwable) {
            tempOut.delete()
            throw t
        } finally {
            runCatching { videoExtractor.release() }
            runCatching { audioExtractor.release() }
            runCatching { muxer?.release() }
        }
    }
}
