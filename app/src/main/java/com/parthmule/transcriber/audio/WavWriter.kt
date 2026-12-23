package com.parthmule.transcriber.audio

import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Streams little-endian 16-bit PCM samples into a valid RIFF/WAVE file using
 * a 64 KB write buffer and patches the chunk sizes in the 44-byte header on [close].
 */
class WavWriter(
    file: File,
    private val sampleRate: Int = PcmResampler.TARGET_SAMPLE_RATE,
    private val channels: Int = 1,
) : Closeable {
    private val output: RandomAccessFile
    private val writeBuffer = ByteArray(WRITE_BUFFER_BYTES)
    private var bufferedBytes = 0
    private var dataBytesWritten: Long = 0L
    private var closed = false

    init {
        file.parentFile?.mkdirs()
        output = RandomAccessFile(file, "rw")
        output.setLength(0L)
        output.write(ByteArray(HEADER_SIZE_BYTES))
    }

    fun writeSamples(samples: ShortArray, count: Int = samples.size) {
        check(!closed) { "WavWriter is already closed." }
        val usable = count.coerceIn(0, samples.size)
        for (i in 0 until usable) {
            if (bufferedBytes + BYTES_PER_SAMPLE > writeBuffer.size) {
                flushBuffer()
            }
            val sample = samples[i].toInt()
            writeBuffer[bufferedBytes] = (sample and 0xFF).toByte()
            writeBuffer[bufferedBytes + 1] = ((sample ushr 8) and 0xFF).toByte()
            bufferedBytes += BYTES_PER_SAMPLE
        }
        dataBytesWritten += (usable * BYTES_PER_SAMPLE).toLong()
    }

    private fun flushBuffer() {
        if (bufferedBytes == 0) return
        output.write(writeBuffer, 0, bufferedBytes)
        bufferedBytes = 0
    }

    override fun close() {
        if (closed) return
        closed = true
        output.use { raf ->
            if (bufferedBytes > 0) {
                raf.write(writeBuffer, 0, bufferedBytes)
                bufferedBytes = 0
            }
            val header = buildHeader(
                dataSizeBytes = dataBytesWritten.toInt(),
                sampleRate = sampleRate,
                channels = channels,
            )
            raf.seek(0L)
            raf.write(header)
        }
    }

    companion object {
        const val HEADER_SIZE_BYTES = 44
        const val WRITE_BUFFER_BYTES = 65_536
        private const val BYTES_PER_SAMPLE = 2
        private const val BITS_PER_SAMPLE = 16

        /**
         * Writes the header of a recording whose process was killed before [close], which
         * leaves it blank and the audio unreadable. Other files are left alone.
         */
        fun repairHeader(
            file: File,
            sampleRate: Int = PcmResampler.TARGET_SAMPLE_RATE,
            channels: Int = 1,
        ) {
            if (file.length() <= HEADER_SIZE_BYTES) return
            RandomAccessFile(file, "rw").use { raf ->
                val header = ByteArray(HEADER_SIZE_BYTES)
                raf.readFully(header)
                if (header.any { it != 0.toByte() }) return
                val dataBytes = (raf.length() - HEADER_SIZE_BYTES).toInt()
                raf.seek(0L)
                raf.write(buildHeader(dataBytes - dataBytes % BYTES_PER_SAMPLE, sampleRate, channels))
            }
        }

        fun buildHeader(
            dataSizeBytes: Int,
            sampleRate: Int,
            channels: Int,
        ): ByteArray {
            val byteRate = sampleRate * channels * BYTES_PER_SAMPLE
            val blockAlign = (channels * BYTES_PER_SAMPLE).toShort()
            val riffChunkSize = 36 + dataSizeBytes

            return ByteBuffer.allocate(HEADER_SIZE_BYTES)
                .order(ByteOrder.LITTLE_ENDIAN)
                .apply {
                    put('R'.code.toByte())
                    put('I'.code.toByte())
                    put('F'.code.toByte())
                    put('F'.code.toByte())
                    putInt(riffChunkSize)
                    put('W'.code.toByte())
                    put('A'.code.toByte())
                    put('V'.code.toByte())
                    put('E'.code.toByte())
                    put('f'.code.toByte())
                    put('m'.code.toByte())
                    put('t'.code.toByte())
                    put(' '.code.toByte())
                    putInt(16) // PCM fmt chunk size
                    putShort(1) // PCM audio format
                    putShort(channels.toShort())
                    putInt(sampleRate)
                    putInt(byteRate)
                    putShort(blockAlign)
                    putShort(BITS_PER_SAMPLE.toShort())
                    put('d'.code.toByte())
                    put('a'.code.toByte())
                    put('t'.code.toByte())
                    put('a'.code.toByte())
                    putInt(dataSizeBytes)
                }
                .array()
        }
    }
}
