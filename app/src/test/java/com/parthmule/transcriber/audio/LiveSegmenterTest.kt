package com.parthmule.transcriber.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveSegmenterTest {

    private fun speechBlock(samples: Int, amplitude: Short = 4_000): ShortArray =
        ShortArray(samples) { if (it % 2 == 0) amplitude else (-amplitude).toShort() }

    private fun silenceBlock(samples: Int): ShortArray = ShortArray(samples)

    @Test
    fun doesNotFlushOnSilenceBeforeMinSegmentDuration() {
        val segmenter = LiveSegmenter(sampleRate = 1_000, minSegmentMs = 8_000, maxSegmentMs = 20_000, silenceFlushMs = 450)
        assertTrue(segmenter.feed(speechBlock(3_000)).isEmpty())
        assertTrue(segmenter.feed(silenceBlock(1_000)).isEmpty())
    }

    @Test
    fun flushesCleanlyOnPauseAfterMinSegmentWithoutOverlap() {
        val segmenter = LiveSegmenter(
            sampleRate = 1_000,
            minSegmentMs = 8_000,
            maxSegmentMs = 20_000,
            silenceFlushMs = 450,
            overlapMs = 1_500,
        )
        assertTrue(segmenter.feed(speechBlock(8_000)).isEmpty())
        val emitted = segmenter.feed(silenceBlock(500))

        assertEquals(1, emitted.size)
        assertEquals(8_500, emitted.first().size)
        // Because it flushed on a natural pause, no overlap should remain queued.
        assertNull(segmenter.flushRemaining(minTailMs = 100))
    }

    @Test
    fun forceFlushesAtMaxSegmentDuringNonstopSpeechAndCarriesOverlap() {
        val segmenter = LiveSegmenter(
            sampleRate = 1_000,
            minSegmentMs = 8_000,
            maxSegmentMs = 20_000,
            silenceFlushMs = 450,
            overlapMs = 1_500,
        )
        val marker = ShortArray(20_000) { i -> ((i % 2000) + 1_000).toShort() }
        val emitted = segmenter.feed(marker)

        assertEquals(1, emitted.size)
        assertEquals(20_000, emitted.first().size)

        val tail = segmenter.flushRemaining(minTailMs = 500)
        assertNotNull(tail)
        assertEquals(1_500, tail!!.size)
        // Verify carried overlap matches exact trailing samples of segment 0.
        for (i in 0 until 1_500) {
            assertEquals(marker[20_000 - 1_500 + i], tail[i])
        }
    }

    @Test
    fun flushRemaining_emitsLongTailAndSkipsShortTail() {
        val segmenter = LiveSegmenter(sampleRate = 1_000, minSegmentMs = 8_000, maxSegmentMs = 20_000)
        segmenter.feed(speechBlock(300))
        assertNull(segmenter.flushRemaining(minTailMs = 500))

        segmenter.feed(speechBlock(750))
        val tail = segmenter.flushRemaining(minTailMs = 500)
        assertNotNull(tail)
        assertEquals(750, tail!!.size)
    }

    @Test
    fun computePeakAmplitude_handlesShortMinValueWithoutOverflow() {
        val samples = shortArrayOf(0, Short.MIN_VALUE, 12_345, -500)
        assertEquals(32_767, LiveSegmenter.computePeakAmplitude(samples))
    }
}
