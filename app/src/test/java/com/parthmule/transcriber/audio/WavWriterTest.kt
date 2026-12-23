package com.parthmule.transcriber.audio

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Test

class WavWriterTest {

    @Test
    fun writesValidRiffWaveHeaderAndLittleEndianSamples() {
        val tempFile = File.createTempFile("wav_test_", ".wav")
        try {
            val samples = shortArrayOf(0, 1000, -1000, 32767, -32768)
            WavWriter(tempFile, sampleRate = 16_000, channels = 1).use { writer ->
                writer.writeSamples(samples)
            }

            val bytes = tempFile.readBytes()
            val dataSize = samples.size * 2
            assertEquals(WavWriter.HEADER_SIZE_BYTES + dataSize, bytes.size)

            assertEquals("RIFF", String(bytes, 0, 4, Charsets.US_ASCII))
            assertEquals("WAVE", String(bytes, 8, 4, Charsets.US_ASCII))
            assertEquals("fmt ", String(bytes, 12, 4, Charsets.US_ASCII))
            assertEquals("data", String(bytes, 36, 4, Charsets.US_ASCII))

            val header = ByteBuffer.wrap(bytes, 0, WavWriter.HEADER_SIZE_BYTES)
                .order(ByteOrder.LITTLE_ENDIAN)
            assertEquals(36 + dataSize, header.getInt(4))
            assertEquals(1.toShort(), header.getShort(20)) // PCM
            assertEquals(1.toShort(), header.getShort(22)) // mono
            assertEquals(16_000, header.getInt(24))
            assertEquals(32_000, header.getInt(28)) // byteRate
            assertEquals(16.toShort(), header.getShort(34)) // bitsPerSample
            assertEquals(dataSize, header.getInt(40))

            val pcm = ByteBuffer.wrap(bytes, WavWriter.HEADER_SIZE_BYTES, dataSize)
                .slice()
                .order(ByteOrder.LITTLE_ENDIAN)
            samples.forEach { expected ->
                assertEquals(expected, pcm.getShort())
            }
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun writesAcrossMultiple64kBufferFlushesCorrectly() {
        val tempFile = File.createTempFile("wav_flush_", ".wav")
        try {
            val totalSamples = 50_000
            val expected = ShortArray(totalSamples) { i -> ((i * 7) % 30_000 - 15_000).toShort() }
            WavWriter(tempFile, sampleRate = 16_000, channels = 1).use { writer ->
                var offset = 0
                while (offset < totalSamples) {
                    val end = minOf(offset + 4_096, totalSamples)
                    writer.writeSamples(expected.copyOfRange(offset, end))
                    offset = end
                }
            }

            val bytes = tempFile.readBytes()
            val dataSize = totalSamples * 2
            assertEquals(WavWriter.HEADER_SIZE_BYTES + dataSize, bytes.size)

            val header = ByteBuffer.wrap(bytes, 0, WavWriter.HEADER_SIZE_BYTES)
                .order(ByteOrder.LITTLE_ENDIAN)
            assertEquals(dataSize, header.getInt(40))

            val pcm = ByteBuffer.wrap(bytes, WavWriter.HEADER_SIZE_BYTES, dataSize)
                .slice()
                .order(ByteOrder.LITTLE_ENDIAN)
            assertEquals(expected[0], pcm.getShort(0))
            assertEquals(expected[25_000], pcm.getShort(25_000 * 2))
            assertEquals(expected[totalSamples - 1], pcm.getShort((totalSamples - 1) * 2))
        } finally {
            tempFile.delete()
        }
    }
}
