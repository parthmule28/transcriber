package com.parthmule.transcriber.audio

import kotlin.math.roundToInt

/**
 * Pure Kotlin helper that converts interleaved 16-bit PCM from any channel count
 * and sample rate into 16 kHz mono PCM suitable for OpenRouter transcription.
 */
object PcmResampler {
    const val TARGET_SAMPLE_RATE = 16_000

    fun downmixAndResampleTo16kMono(
        interleavedPcm16: ShortArray,
        sampleCount: Int,
        channels: Int,
        inputSampleRate: Int,
    ): ShortArray {
        require(channels >= 1) { "channels must be >= 1" }
        require(inputSampleRate >= 1) { "inputSampleRate must be >= 1" }
        val usableSamples = sampleCount.coerceIn(0, interleavedPcm16.size)
        val frameCount = usableSamples / channels
        if (frameCount == 0) return ShortArray(0)

        val mono = FloatArray(frameCount)
        if (channels == 1) {
            for (i in 0 until frameCount) {
                mono[i] = interleavedPcm16[i].toFloat()
            }
        } else {
            val divisor = channels.toFloat()
            for (i in 0 until frameCount) {
                var sum = 0f
                val base = i * channels
                for (ch in 0 until channels) {
                    sum += interleavedPcm16[base + ch].toFloat()
                }
                mono[i] = sum / divisor
            }
        }

        if (inputSampleRate == TARGET_SAMPLE_RATE) {
            return ShortArray(frameCount) { i -> clampToShort(mono[i]) }
        }

        val ratio = inputSampleRate.toDouble() / TARGET_SAMPLE_RATE.toDouble()
        val outputLength = (frameCount / ratio).toInt().coerceAtLeast(1)
        val output = ShortArray(outputLength)

        for (outIndex in 0 until outputLength) {
            val srcPos = outIndex * ratio
            val srcIndex = srcPos.toInt().coerceIn(0, frameCount - 1)
            val nextIndex = (srcIndex + 1).coerceAtMost(frameCount - 1)
            val frac = (srcPos - srcIndex).toFloat()
            val sample = mono[srcIndex] + (mono[nextIndex] - mono[srcIndex]) * frac
            output[outIndex] = clampToShort(sample)
        }

        return output
    }

    private fun clampToShort(value: Float): Short {
        return value.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
    }
}
