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
        assertEquals(8_500, emitted.first().samples.size)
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
        assertEquals(20_000, emitted.first().samples.size)

        val tail = segmenter.flushRemaining(minTailMs = 500)
        assertNotNull(tail)
        assertEquals(1_500, tail!!.samples.size)
        // Verify carried overlap matches exact trailing samples of segment 0.
        for (i in 0 until 1_500) {
            assertEquals(marker[20_000 - 1_500 + i], tail.samples[i])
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
        assertEquals(750, tail!!.samples.size)
    }

    @Test
    fun segments_knowWhereTheyStartInTheRecording() {
        val segmenter = LiveSegmenter(
            sampleRate = 1_000, minSegmentMs = 8_000, maxSegmentMs = 20_000, silenceFlushMs = 450, overlapMs = 1_500,
        )
        val afterPause = segmenter.feed(speechBlock(8_000)) + segmenter.feed(silenceBlock(500))
        val nonstop = segmenter.feed(speechBlock(45_000))
        val tail = segmenter.flushRemaining()!!

        assertEquals(listOf(0L), afterPause.map { it.startSample })
        assertEquals(listOf(8_500L, 27_000L), nonstop.map { it.startSample })
        assertEquals(45_500L, tail.startSample)
        assertEquals("ends with the recording", 53_500L, tail.startSample + tail.samples.size)

        segmenter.feed(speechBlock(300))
        assertNull("too short to send", segmenter.flushRemaining())
        segmenter.feed(speechBlock(1_000))
        assertEquals(53_800L, segmenter.flushRemaining()!!.startSample)
    }

    @Test
    fun computePeakAmplitude_handlesShortMinValueWithoutOverflow() {
        val samples = shortArrayOf(0, Short.MIN_VALUE, 12_345, -500)
        assertEquals(32_767, LiveSegmenter.computePeakAmplitude(samples))
    }
}
