package com.parthmule.transcriber.audio

import kotlin.math.abs
import kotlin.math.sqrt

/** A piece of speech and where it starts in everything recorded so far. */
class LiveSegment(val startSample: Long, val samples: ShortArray)

/**
 * Splits continuous 16 kHz mono PCM16 speech into near-live segments:
 * - Waits until at least [minSegmentMs] has accumulated before flushing on a natural pause
 *   ([silenceFlushMs] below [silenceRmsThreshold]).
 * - Force-flushes at [maxSegmentMs] during nonstop speech and carries [overlapMs] forward
 *   so words crossing a boundary aren't clipped (deduplicated by `TranscriptAssembler`).
 *
 * Pure Kotlin with zero Android dependencies for fast unit testing.
 */
class LiveSegmenter(
    private val sampleRate: Int = PcmResampler.TARGET_SAMPLE_RATE,
    private val minSegmentMs: Long = DEFAULT_MIN_SEGMENT_MS,
    private val maxSegmentMs: Long = DEFAULT_MAX_SEGMENT_MS,
    private val silenceFlushMs: Long = DEFAULT_SILENCE_FLUSH_MS,
    private val silenceRmsThreshold: Double = DEFAULT_SILENCE_RMS_THRESHOLD,
    private val overlapMs: Long = DEFAULT_OVERLAP_MS,
) {
    private val minSegmentSamples = msToSamples(minSegmentMs)
    private val maxSegmentSamples = msToSamples(maxSegmentMs)
    private val silenceFlushSamples = msToSamples(silenceFlushMs)
    private val overlapSamples = msToSamples(overlapMs).coerceAtMost(maxSegmentSamples / 2)

    private var buffer = ShortArray(maxSegmentSamples + sampleRate)
    private var bufferedCount = 0
    private var totalSamples = 0L
    private var consecutiveSilenceSamples = 0

    fun feed(samples: ShortArray, count: Int = samples.size): List<LiveSegment> {
        val usable = count.coerceIn(0, samples.size)
        if (usable == 0) return emptyList()

        val emitted = mutableListOf<LiveSegment>()
        var offset = 0

        while (offset < usable) {
            val remainingSpace = maxSegmentSamples - bufferedCount
            val step = (usable - offset).coerceAtMost(remainingSpace)
            appendSamples(samples, offset, step)

            val rms = computeRms(samples, offset, step)
            if (rms < silenceRmsThreshold) {
                consecutiveSilenceSamples += step
            } else {
                consecutiveSilenceSamples = 0
            }
            offset += step

            if (bufferedCount >= minSegmentSamples && consecutiveSilenceSamples >= silenceFlushSamples) {
                emitted += bufferedSegment()
                bufferedCount = 0
                consecutiveSilenceSamples = 0
            } else if (bufferedCount >= maxSegmentSamples) {
                emitted += bufferedSegment()
                val carry = overlapSamples.coerceAtMost(bufferedCount)
                if (carry > 0) {
                    System.arraycopy(buffer, bufferedCount - carry, buffer, 0, carry)
                }
                bufferedCount = carry
                consecutiveSilenceSamples = 0
            }
        }

        return emitted
    }

    fun flushRemaining(minTailMs: Long = DEFAULT_MIN_TAIL_MS): LiveSegment? {
        val minTailSamples = msToSamples(minTailMs)
        val result = if (bufferedCount >= minTailSamples) {
            bufferedSegment()
        } else {
            null
        }
        bufferedCount = 0
        consecutiveSilenceSamples = 0
        return result
    }

    private fun bufferedSegment() = LiveSegment(totalSamples - bufferedCount, buffer.copyOf(bufferedCount))

    private fun appendSamples(samples: ShortArray, offset: Int, count: Int) {
        if (bufferedCount + count > buffer.size) {
            buffer = buffer.copyOf((bufferedCount + count).coerceAtLeast(buffer.size * 2))
        }
        System.arraycopy(samples, offset, buffer, bufferedCount, count)
        bufferedCount += count
        totalSamples += count
    }

    private fun msToSamples(ms: Long): Int =
        ((sampleRate.toLong() * ms) / 1000L).toInt().coerceAtLeast(0)

    companion object {
        const val DEFAULT_MIN_SEGMENT_MS = 8_000L
        const val DEFAULT_MAX_SEGMENT_MS = 20_000L
        const val DEFAULT_SILENCE_FLUSH_MS = 450L
        const val DEFAULT_SILENCE_RMS_THRESHOLD = 450.0
        const val DEFAULT_OVERLAP_MS = 1_500L
        const val DEFAULT_MIN_TAIL_MS = 500L

        fun computeRms(samples: ShortArray, offset: Int = 0, count: Int = samples.size - offset): Double {
            if (count <= 0) return 0.0
            var sumSq = 0.0
            val end = (offset + count).coerceAtMost(samples.size)
            for (i in offset until end) {
                val s = samples[i].toDouble()
                sumSq += s * s
            }
            return sqrt(sumSq / (end - offset).coerceAtLeast(1))
        }

        fun computePeakAmplitude(samples: ShortArray, count: Int = samples.size): Int {
            val usable = count.coerceIn(0, samples.size)
            var peak = 0
            for (i in 0 until usable) {
                val mag = abs(samples[i].toInt()).coerceAtMost(32_767)
                if (mag > peak) peak = mag
            }
            return peak
        }
    }
}
