package com.parthmule.transcriber.domain

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveRecordingTest {
    private val live = File("/data/recordings/a.wav")

    private fun hasLiveSegments(file: File, done: Int, total: Int, seconds: Double = 1000.0) =
        LiveRecording.hasLiveSegments(file, done, total, seconds)

    @Test
    fun recognisesLiveSegmentsAfterFailedUploadsOrACrash() {
        assertTrue(hasLiveSegments(live, done = 40, total = 50))
        assertTrue(hasLiveSegments(live, done = 4, total = 4))
        assertTrue(hasLiveSegments(live, done = 2, total = 2, seconds = 0.0))
    }

    @Test
    fun keepsPlannedPartsOfALiveRecording() {
        assertEquals(4, ChunkPlanner.plan(1000.0).size)
        assertFalse(hasLiveSegments(live, done = 1, total = 4))
        assertFalse(hasLiveSegments(live, done = 0, total = 50))
    }

    @Test
    fun neverMatchesOrdinaryRecordingsOrImports() {
        assertFalse(hasLiveSegments(File("/data/recordings/a.m4a"), done = 4, total = 4))
        assertFalse(hasLiveSegments(File("/data/pending/a.audio"), done = 4, total = 9))
        assertFalse(hasLiveSegments(File("/data/pending/a.wav"), done = 4, total = 9))
    }

    @Test
    fun tooShortForPart_spotsASegmentStoredAsALongPart() {
        val segment = "Two sentences of speech. That is all it holds."
        assertTrue(LiveRecording.isTooShortForPart(segment, partSeconds = 298.0))
        assertFalse("short last part", LiveRecording.isTooShortForPart(segment, partSeconds = 25.0))
        assertFalse(LiveRecording.isTooShortForPart("word ".repeat(300), partSeconds = 298.0))
    }
}
