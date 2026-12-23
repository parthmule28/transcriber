package com.parthmule.transcriber.audio

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import com.parthmule.transcriber.domain.AudioChunk
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class ExtractedChunk(
    val index: Int,
    val file: File,
    val mimeType: String,
)

/**
 * Extracts audio chunks natively using Android's MediaExtractor/MediaMuxer/MediaCodec
 * APIs — no FFmpeg binary needed.
 *
 * - Fast path: AAC tracks (`.m4a` from Samsung Voice Recorder) are remuxed directly
 *   with zero re-encoding (~20 ms and ~1.8 MB per 5-minute chunk).
 * - Universal fallback: all other codecs (`.opus`, `.mp3`, `.ogg`, `.wav`, `.flac`)
 *   are decoded to 16 kHz mono WAV (~9.6 MB per 5-minute chunk).
 */
class AudioChunkExtractor(
    private val context: Context,
) {
    fun probeDurationSeconds(uri: Uri): Double {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            val ms = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()
            if (ms != null && ms > 0L) {
                return ms / 1000.0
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
        try {
            extractor.setDataSource(context, uri, null)
            val trackIndex = findAudioTrack(extractor)
                ?: throw IllegalArgumentException("The selected file does not contain an audio track.")
            val format = extractor.getTrackFormat(trackIndex)
            val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) {
                format.getLong(MediaFormat.KEY_DURATION)
            } else {
                0L
            }
            require(durationUs > 0L) { "Could not determine the duration of this audio file." }
            return durationUs / 1_000_000.0
        } finally {
            extractor.release()
        }
    }

    fun extractChunk(
        uri: Uri,
        chunk: AudioChunk,
        outputDir: File,
    ): ExtractedChunk {
        outputDir.mkdirs()
        val mime = inspectAudioMime(uri)
        if (mime == AAC_MIME_TYPE) {
            val m4aFile = File(outputDir, chunkFileName(chunk.index, "m4a"))
            try {
                remuxAacChunk(uri, chunk, m4aFile)
                if (m4aFile.length() in 1L..MAX_UPLOAD_BYTES) {
                    return ExtractedChunk(chunk.index, m4aFile, "audio/mp4")
                }
            } catch (_: Exception) {
                // Fall back to universal decode path below.
            }
            m4aFile.delete()
        }

        val wavFile = File(outputDir, chunkFileName(chunk.index, "wav"))
        decodeToWavChunk(uri, chunk, wavFile)
        check(wavFile.length() in 1L..MAX_UPLOAD_BYTES) {
            "Extracted audio chunk exceeds OpenRouter's upload size limit."
        }
        return ExtractedChunk(chunk.index, wavFile, "audio/wav")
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

    private fun remuxAacChunk(uri: Uri, chunk: AudioChunk, outFile: File) {
        val startUs = (chunk.startSeconds * 1_000_000.0).toLong()
        val endUs = (chunk.endSeconds * 1_000_000.0).toLong()

        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        try {
            extractor.setDataSource(context, uri, null)
            val trackIndex = findAudioTrack(extractor)
                ?: throw IllegalArgumentException("No audio track found.")
            extractor.selectTrack(trackIndex)
            val format = extractor.getTrackFormat(trackIndex)
            val maxInputSize = if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE).coerceAtLeast(DEFAULT_BUFFER_SIZE)
            } else {
                DEFAULT_BUFFER_SIZE
            }

            muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val muxerTrack = muxer.addTrack(format)
            muxer.start()

            extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val buffer = ByteBuffer.allocate(maxInputSize)
            val info = MediaCodec.BufferInfo()
            var basePtsUs: Long? = null

            while (true) {
                val sampleSize = extractor.readSampleData(buffer, 0)
                if (sampleSize < 0) break

                val ptsUs = extractor.sampleTime
                if (ptsUs > endUs) break
                if (ptsUs >= startUs) {
                    if (basePtsUs == null) basePtsUs = ptsUs
                    info.offset = 0
                    info.size = sampleSize
                    info.presentationTimeUs = (ptsUs - basePtsUs).coerceAtLeast(0L)
                    info.flags = extractor.sampleFlags
                    muxer.writeSampleData(muxerTrack, buffer, info)
                }
                extractor.advance()
            }

            check(basePtsUs != null) { "No AAC samples fell inside the requested chunk window." }
        } finally {
            try {
                muxer?.stop()
            } catch (_: Exception) {
                // Ignore stop failure when no samples were written.
            }
            try {
                muxer?.release()
            } catch (_: Exception) {
                // Ignore release errors.
            }
            extractor.release()
        }
    }

    private fun decodeToWavChunk(uri: Uri, chunk: AudioChunk, outFile: File) {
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

                while (!sawOutputEos) {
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
            try {
                codec?.stop()
            } catch (_: Exception) {
                // Ignore stop errors.
            }
            try {
                codec?.release()
            } catch (_: Exception) {
                // Ignore release errors.
            }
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

    private companion object {
        const val AAC_MIME_TYPE = "audio/mp4a-latm"
        const val DEFAULT_BUFFER_SIZE = 256 * 1024
        const val CODEC_TIMEOUT_US = 10_000L
        const val MAX_UPLOAD_BYTES = 24L * 1024L * 1024L
    }
}
