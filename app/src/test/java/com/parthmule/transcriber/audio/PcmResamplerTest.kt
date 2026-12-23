package com.parthmule.transcriber.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class PcmResamplerTest {

    @Test
    fun mono16k_passesThroughUnchanged() {
        val input = shortArrayOf(0, 1000, -1000, 12345)

        val output = PcmResampler.downmixAndResampleTo16kMono(
            interleavedPcm16 = input,
            sampleCount = input.size,
            channels = 1,
            inputSampleRate = 16_000,
        )

        assertArrayEquals(input, output)
    }

    @Test
    fun stereo16k_averagesChannelsToMono() {
        val input = shortArrayOf(1000, 3000, -2000, 2000, 500, 500)

        val output = PcmResampler.downmixAndResampleTo16kMono(
            interleavedPcm16 = input,
            sampleCount = input.size,
            channels = 2,
            inputSampleRate = 16_000,
        )

        assertArrayEquals(shortArrayOf(2000, 0, 500), output)
    }

    @Test
    fun mono48k_downsamplesToOneThirdLength() {
        val input = ShortArray(480) { 4000 }

        val output = PcmResampler.downmixAndResampleTo16kMono(
            interleavedPcm16 = input,
            sampleCount = input.size,
            channels = 1,
            inputSampleRate = 48_000,
        )

        assertEquals(160, output.size)
        output.forEach { sample -> assertEquals(4000.toShort(), sample) }
    }

    @Test
    fun emptyInput_returnsEmptyArray() {
        val output = PcmResampler.downmixAndResampleTo16kMono(
            interleavedPcm16 = ShortArray(0),
            sampleCount = 0,
            channels = 2,
            inputSampleRate = 48_000,
        )

        assertEquals(0, output.size)
    }
}
