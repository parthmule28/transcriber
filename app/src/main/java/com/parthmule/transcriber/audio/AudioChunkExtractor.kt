package com.parthmule.transcriber.audio

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Log
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.muxer.Mp4Muxer
import com.parthmule.transcriber.domain.AudioChunk
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.CancellationException

data class AudioProbeInfo(
    val durationSeconds: Double,
    val mimeType: String?,
)

data class ExtractedChunk(
    val index: Int,
    val file: File,
    val mimeType: String,
)

/**
 * Reusable single-file extraction session that keeps one [MediaExtractor] and one
 * direct [ByteBuffer] open across all chunks of a long recording.
 */
interface AudioExtractionSession : Closeable {
    val info: AudioProbeInfo
    fun extractChunk(
        chunk: AudioChunk,
        outputDir: File,
        isCancelled: () -> Boolean = { false },
    ): ExtractedChunk
}

/**
 * Extracts audio chunks natively using Android's MediaExtractor/MediaMuxer/MediaCodec
 * APIs — no FFmpeg binary needed.
 *
 * - Fast path: AAC tracks (`.m4a` from Voice Recorder) are remuxed directly with zero
 *   re-encoding (~1.8–4.8 MB per 5-minute chunk).
 * - Universal fallback: all other codecs (`.opus`, `.mp3`, `.ogg`, `.wav`, `.flac`)
 *   are decoded to 16 kHz mono WAV (~9.6 MB per 5-minute chunk) via a 64 KB buffer.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class AudioChunkExtractor(
    private val context: Context,
) {
    fun openSession(file: File): AudioExtractionSession = FileExtractionSession(file)

    fun probeAudio(uri: Uri): AudioProbeInfo {
        var durationSeconds: Double? = null
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            val ms = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()
            if (ms != null && ms > 0L) {
                durationSeconds = ms / 1000.0
            }
        } catch (_: Exception) {
            // Fall through to MediaExtractor below.
        } finally {
            try {
                retriever.release()
            } catch (_: Exception) {
                // Ignore release errors.
            }
        }

        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(context, uri, null)
            val trackIndex = findAudioTrack(extractor)
                ?: throw IllegalArgumentException("The selected file does not contain an audio track.")
            val format = extractor.getTrackFormat(trackIndex)
            val mimeType = format.getString(MediaFormat.KEY_MIME)
            val finalDuration = durationSeconds ?: run {
                val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) {
                    format.getLong(MediaFormat.KEY_DURATION)
                } else {
                    0L
                }
                require(durationUs > 0L) { "Could not determine the duration of this audio file." }
                durationUs / 1_000_000.0
            }
            AudioProbeInfo(durationSeconds = finalDuration, mimeType = mimeType)
        } finally {
            extractor.release()
        }
    }

    fun probeDurationSeconds(uri: Uri): Double = probeAudio(uri).durationSeconds

    fun extractChunk(
        uri: Uri,
        chunk: AudioChunk,
        outputDir: File,
        knownMimeType: String? = null,
        isCancelled: () -> Boolean = { false },
    ): ExtractedChunk {
        outputDir.mkdirs()
        val startMs = System.currentTimeMillis()
        val mime = knownMimeType ?: inspectAudioMime(uri)

        if (mime == AAC_MIME_TYPE) {
            val m4aFile = File(outputDir, chunkFileName(chunk.index, "m4a"))
            try {
                remuxAacWithExtractor(
                    extractor = MediaExtractor().also { it.setDataSource(context, uri, null) },
                    chunk = chunk,
                    outFile = m4aFile,
                    startMs = startMs,
                    isCancelled = isCancelled,
                )
                val size = m4aFile.length()
                if (size in 1L..MAX_UPLOAD_BYTES) {
                    return ExtractedChunk(chunk.index, m4aFile, "audio/mp4")
                }
            } catch (cancelled: CancellationException) {
                m4aFile.delete()
                throw cancelled
            } catch (e: Exception) {
                logDebug("chunk=${chunk.index} remux failed (${e.javaClass.simpleName}); falling back to wav")
            }
            m4aFile.delete()
        }

        val wavFile = File(outputDir, chunkFileName(chunk.index, "wav"))
        try {
            decodeToWavChunk(uri, chunk, wavFile, isCancelled)
        } catch (cancelled: CancellationException) {
            wavFile.delete()
            throw cancelled
        }
        val size = wavFile.length()
        check(size in 1L..MAX_UPLOAD_BYTES) {
            "Extracted audio chunk exceeds OpenRouter's upload size limit."
        }
        logDebug("chunk=${chunk.index} path=wav bytes=$size totalMs=${System.currentTimeMillis() - startMs}")
        return ExtractedChunk(chunk.index, wavFile, "audio/wav")
    }

    private inner class FileExtractionSession(
        private val file: File,
    ) : AudioExtractionSession {
        private val inputStream = FileInputStream(file)
        private val extractor = MediaExtractor()
        private val trackIndex: Int
        private val format: MediaFormat
        private val directBuffer: ByteBuffer
        override val info: AudioProbeInfo

        init {
            try {
                extractor.setDataSource(inputStream.fd)
                val foundTrack = findAudioTrack(extractor)
                    ?: throw IllegalArgumentException("The selected file does not contain an audio track.")
                trackIndex = foundTrack
                extractor.selectTrack(trackIndex)
                format = extractor.getTrackFormat(trackIndex)
                val mimeType = format.getString(MediaFormat.KEY_MIME)
                val durationSeconds = probeDuration(file, format)
                directBuffer = allocateDirectBuffer(format)
                info = AudioProbeInfo(durationSeconds = durationSeconds, mimeType = mimeType)
            } catch (e: Exception) {
                extractor.release()
                runCatching { inputStream.close() }
                throw e
            }
        }

        override fun extractChunk(
            chunk: AudioChunk,
            outputDir: File,
            isCancelled: () -> Boolean,
        ): ExtractedChunk {
            outputDir.mkdirs()
            val startMs = System.currentTimeMillis()
            if (info.mimeType == AAC_MIME_TYPE) {
                val m4aFile = File(outputDir, chunkFileName(chunk.index, "m4a"))
                try {
                    remuxAacWithExtractor(
                        extractor = extractor,
                        format = format,
                        buffer = directBuffer,
                        chunk = chunk,
                        outFile = m4aFile,
                        startMs = startMs,
                        isCancelled = isCancelled,
                    )
                    if (m4aFile.length() in 1L..MAX_UPLOAD_BYTES) {
                        return ExtractedChunk(chunk.index, m4aFile, "audio/mp4")
                    }
                } catch (cancelled: CancellationException) {
                    m4aFile.delete()
                    throw cancelled
                } catch (e: Exception) {
                    logDebug("chunk=${chunk.index} remux failed (${e.javaClass.simpleName}); falling back to wav")
                }
                m4aFile.delete()
            }

            val wavFile = File(outputDir, chunkFileName(chunk.index, "wav"))
            try {
                decodeToWavChunk(Uri.fromFile(file), chunk, wavFile, isCancelled)
            } catch (cancelled: CancellationException) {
                wavFile.delete()
                throw cancelled
            }
            val size = wavFile.length()
            check(size in 1L..MAX_UPLOAD_BYTES) {
                "Extracted audio chunk exceeds OpenRouter's upload size limit."
            }
            logDebug("chunk=${chunk.index} path=wav bytes=$size totalMs=${System.currentTimeMillis() - startMs}")
            return ExtractedChunk(chunk.index, wavFile, "audio/wav")
        }

        override fun close() {
            extractor.release()
            runCatching { inputStream.close() }
        }
    }

    private fun probeDuration(file: File, format: MediaFormat): Double {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.absolutePath)
            val ms = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()
            if (ms != null && ms > 0L) return ms / 1000.0
        } catch (_: Exception) {
            // Fall through to MediaFormat duration.
        } finally {
            runCatching { retriever.release() }
        }

        val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) {
            format.getLong(MediaFormat.KEY_DURATION)
        } else {
            0L
        }
        require(durationUs > 0L) { "Could not determine the duration of this audio file." }
        return durationUs / 1_000_000.0
    }

    private fun allocateDirectBuffer(format: MediaFormat): ByteBuffer {
        val maxInputSize = if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
            format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE).coerceAtLeast(DEFAULT_BUFFER_SIZE)
        } else {
            DEFAULT_BUFFER_SIZE
        }
        return ByteBuffer.allocateDirect(maxInputSize)
    }

    private fun inspectAudioMime(uri: Uri): String? {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(context, uri, null)
            val trackIndex = findAudioTrack(extractor) ?: return null
            extractor.getTrackFormat(trackIndex).getString(MediaFormat.KEY_MIME)
        } finally {
            extractor.release()
        }
    }

    private fun remuxAacWithExtractor(
        extractor: MediaExtractor,
        chunk: AudioChunk,
        outFile: File,
        startMs: Long,
        isCancelled: () -> Boolean,
    ) {
        try {
            val trackIndex = findAudioTrack(extractor)
                ?: throw IllegalArgumentException("No audio track found.")
            extractor.selectTrack(trackIndex)
            val format = extractor.getTrackFormat(trackIndex)
            val buffer = allocateDirectBuffer(format)
            remuxAacWithExtractor(extractor, format, buffer, chunk, outFile, startMs, isCancelled)
        } finally {
            extractor.release()
        }
    }

    private fun remuxAacWithExtractor(
        extractor: MediaExtractor,
        format: MediaFormat,
        buffer: ByteBuffer,
        chunk: AudioChunk,
        outFile: File,
        startMs: Long,
        isCancelled: () -> Boolean,
    ) {
        if (isCancelled()) throw CancellationException("Audio extraction cancelled.")
        val startUs = (chunk.startSeconds * 1_000_000.0).toLong()
        val endUs = (chunk.endSeconds * 1_000_000.0).toLong()

        val media3Format = buildMedia3AacFormat(format)
        var fos: FileOutputStream? = null
        var muxer: Mp4Muxer? = null
        var seekMs = 0L
        var readMs = 0L
        var muxMs = 0L
        var closeMs = 0L
        try {
            fos = FileOutputStream(outFile)
            muxer = Mp4Muxer.Builder(fos)
                .setSampleCopyEnabled(true)
                .setSampleBatchingEnabled(true)
                .setAttemptStreamableOutputEnabled(false)
                .build()
            val trackToken = muxer.addTrack(media3Format)

            val seekStart = System.currentTimeMillis()
            extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            var skipCount = 0
            // Fast-skip frames before startUs without reading sample payloads.
            while (true) {
                if ((skipCount++ and 63) == 0 && isCancelled()) {
                    throw CancellationException("Audio extraction cancelled.")
                }
                val ptsUs = extractor.sampleTime
                if (ptsUs < 0L || ptsUs >= startUs) break
                if (!extractor.advance()) break
            }
            seekMs = System.currentTimeMillis() - seekStart

            val info = MediaCodec.BufferInfo()
            var basePtsUs: Long? = null
            var lastWrittenPtsUs = -1L
            var frameCount = 0

            while (true) {
                if ((frameCount++ and 63) == 0 && isCancelled()) {
                    throw CancellationException("Audio extraction cancelled.")
                }
                val ptsUs = extractor.sampleTime
                if (ptsUs < 0L || ptsUs > endUs) break

                val readStart = System.currentTimeMillis()
                buffer.clear()
                val sampleSize = extractor.readSampleData(buffer, 0)
                if (sampleSize < 0) {
                    readMs += System.currentTimeMillis() - readStart
                    break
                }
                val sampleFlags = extractor.sampleFlags
                val hasMore = extractor.advance()
                readMs += System.currentTimeMillis() - readStart

                if (basePtsUs == null) basePtsUs = ptsUs
                val normalizedPts = (ptsUs - basePtsUs).coerceAtLeast(0L)
                val monotonicPts = if (lastWrittenPtsUs >= 0L && normalizedPts <= lastWrittenPtsUs) {
                    lastWrittenPtsUs + 1L
                } else {
                    normalizedPts
                }
                lastWrittenPtsUs = monotonicPts

                buffer.position(0)
                buffer.limit(sampleSize)
                info.set(
                    0,
                    sampleSize,
                    monotonicPts,
                    if ((sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
                        MediaCodec.BUFFER_FLAG_KEY_FRAME
                    } else {
                        0
                    },
                )
                val muxStart = System.currentTimeMillis()
                muxer.writeSampleData(trackToken, buffer, info)
                muxMs += System.currentTimeMillis() - muxStart

                if (!hasMore) break
            }

            check(basePtsUs != null) { "No AAC samples fell inside the requested chunk window." }
        } finally {
            val closeStart = System.currentTimeMillis()
            runCatching { muxer?.close() }
            runCatching { fos?.close() }
            closeMs = System.currentTimeMillis() - closeStart
        }

        val totalMs = System.currentTimeMillis() - startMs
        logDebug(
            "chunk=${chunk.index} path=media3-mp4 bytes=${outFile.length()} " +
                "seekMs=$seekMs readMs=$readMs muxMs=$muxMs closeMs=$closeMs totalMs=$totalMs",
        )
    }

    private fun buildMedia3AacFormat(format: MediaFormat): Format {
        val builder = Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_AAC)
            .setChannelCount(format.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
            .setSampleRate(format.getInteger(MediaFormat.KEY_SAMPLE_RATE))

        if (format.containsKey(MediaFormat.KEY_BIT_RATE)) {
            builder.setAverageBitrate(format.getInteger(MediaFormat.KEY_BIT_RATE))
        }

        val csd0 = format.getByteBuffer("csd-0")?.duplicate()
        if (csd0 != null && csd0.hasRemaining()) {
            val bytes = ByteArray(csd0.remaining())
            csd0.get(bytes)
            builder.setInitializationData(listOf(bytes))
        }

        return builder.build()
    }

    private fun decodeToWavChunk(
        uri: Uri,
        chunk: AudioChunk,
        outFile: File,
        isCancelled: () -> Boolean,
    ) {
        if (isCancelled()) throw CancellationException("Audio extraction cancelled.")
        val startUs = (chunk.startSeconds * 1_000_000.0).toLong()
        val endUs = (chunk.endSeconds * 1_000_000.0).toLong()

        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, uri, null)
            val trackIndex = findAudioTrack(extractor)
                ?: throw IllegalArgumentException("No audio track found.")
            extractor.selectTrack(trackIndex)
            val inputFormat = extractor.getTrackFormat(trackIndex)
            val mime = inputFormat.getString(MediaFormat.KEY_MIME)
                ?: throw IllegalArgumentException("Audio track is missing MIME type.")

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(inputFormat, null, null, 0)
            codec.start()

            extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            var channels = inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var sampleRate = inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)

            WavWriter(outFile).use { writer ->
                val info = MediaCodec.BufferInfo()
                var sawInputEos = false
                var sawOutputEos = false
                var loopCount = 0

                while (!sawOutputEos) {
                    if ((loopCount++ and 31) == 0 && isCancelled()) {
                        throw CancellationException("Audio extraction cancelled.")
                    }
                    if (!sawInputEos) {
                        val inIndex = codec.dequeueInputBuffer(CODEC_TIMEOUT_US)
                        if (inIndex >= 0) {
                            val inBuffer = codec.getInputBuffer(inIndex)!!
                            val sampleSize = extractor.readSampleData(inBuffer, 0)
                            val ptsUs = extractor.sampleTime
                            if (sampleSize < 0 || ptsUs > endUs) {
                                codec.queueInputBuffer(
                                    inIndex,
                                    0,
                                    0,
                                    0L,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                                )
                                sawInputEos = true
                            } else {
                                codec.queueInputBuffer(inIndex, 0, sampleSize, ptsUs, 0)
                                extractor.advance()
                            }
                        }
                    }

                    val outIndex = codec.dequeueOutputBuffer(info, CODEC_TIMEOUT_US)
                    when {
                        outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val outFormat = codec.outputFormat
                            if (outFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                                channels = outFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                            }
                            if (outFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                                sampleRate = outFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            }
                        }
                        outIndex >= 0 -> {
                            val outBuffer = codec.getOutputBuffer(outIndex)
                            if (outBuffer != null && info.size > 0 && info.presentationTimeUs >= startUs) {
                                outBuffer.position(info.offset)
                                outBuffer.limit(info.offset + info.size)
                                val shortCount = info.size / 2
                                val shorts = ShortArray(shortCount)
                                outBuffer.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(shorts)
                                val resampled = PcmResampler.downmixAndResampleTo16kMono(
                                    interleavedPcm16 = shorts,
                                    sampleCount = shortCount,
                                    channels = channels,
                                    inputSampleRate = sampleRate,
                                )
                                writer.writeSamples(resampled)
                            }
                            codec.releaseOutputBuffer(outIndex, false)
                            if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                sawOutputEos = true
                            }
                        }
                    }
                }
            }
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            extractor.release()
        }
    }

    private fun findAudioTrack(extractor: MediaExtractor): Int? {
        for (i in 0 until extractor.trackCount) {
            val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME)
            if (mime != null && mime.startsWith("audio/")) {
                return i
            }
        }
        return null
    }

    private fun chunkFileName(index: Int, extension: String): String =
        "chunk_${index.toString().padStart(4, '0')}.$extension"

    private fun logDebug(message: String) {
        runCatching { Log.d(TAG, message) }
    }

    private companion object {
        const val TAG = "AudioChunkExtractor"
        const val AAC_MIME_TYPE = "audio/mp4a-latm"
        const val DEFAULT_BUFFER_SIZE = 256 * 1024
        const val CODEC_TIMEOUT_US = 10_000L
        const val MAX_UPLOAD_BYTES = 24L * 1024L * 1024L
    }
}
