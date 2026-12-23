package com.parthmule.transcriber.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChunkPlannerTest {

    @Test
    fun shortClip_returnsSingleChunk() {
        val chunks = ChunkPlanner.plan(totalDurationSeconds = 45.0)

        assertEquals(1, chunks.size)
        assertEquals(AudioChunk(0, 0.0, 45.0), chunks[0])
    }

    @Test
    fun exactFiveMinuteClip_returnsSingleChunk() {
        val chunks = ChunkPlanner.plan(totalDurationSeconds = ChunkPlanner.DEFAULT_CHUNK_SECONDS)

        assertEquals(1, chunks.size)
        assertEquals(0.0, chunks[0].startSeconds, 0.0001)
        assertEquals(300.0, chunks[0].durationSeconds, 0.0001)
    }

    @Test
    fun tenMinuteClip_splitsIntoTwoOverlappingChunks() {
        val chunks = ChunkPlanner.plan(totalDurationSeconds = 561.0)

        assertEquals(2, chunks.size)
        assertEquals(0.0, chunks[0].startSeconds, 0.0001)
        assertEquals(300.0, chunks[0].endSeconds, 0.0001)
        assertEquals(298.0, chunks[1].startSeconds, 0.0001)
        assertEquals(561.0, chunks[1].endSeconds, 0.0001)
    }

    @Test
    fun threeHourRecording_coversEntireDurationWithoutGaps() {
        val threeHours = 3.0 * 60.0 * 60.0
        val chunks = ChunkPlanner.plan(totalDurationSeconds = threeHours)

        assertEquals(37, chunks.size)
        assertEquals(0.0, chunks.first().startSeconds, 0.0001)
        assertEquals(threeHours, chunks.last().endSeconds, 0.0001)

        chunks.forEachIndexed { expectedIndex, chunk ->
            assertEquals(expectedIndex, chunk.index)
            assertTrue(chunk.durationSeconds <= ChunkPlanner.DEFAULT_CHUNK_SECONDS + ChunkPlanner.SILENCE_SNAP_WINDOW_SECONDS)
            assertTrue(chunk.durationSeconds > 0.0)
        }

        for (i in 1 until chunks.size) {
            val previous = chunks[i - 1]
            val current = chunks[i]
            assertEquals(ChunkPlanner.DEFAULT_OVERLAP_SECONDS, previous.endSeconds - current.startSeconds, 0.0001)
        }
    }

    @Test
    fun snapsSplitToNearestQuietMidpointWithinWindow() {
        val chunks = ChunkPlanner.plan(
            totalDurationSeconds = 500.0,
            quietMidpointsSeconds = listOf(270.0, 294.5, 311.0, 350.0),
        )

        assertEquals(2, chunks.size)
        assertEquals(294.5, chunks[0].endSeconds, 0.0001)
        assertEquals(292.5, chunks[1].startSeconds, 0.0001)
        assertEquals(500.0, chunks[1].endSeconds, 0.0001)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsZeroDuration() {
        ChunkPlanner.plan(totalDurationSeconds = 0.0)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsOverlapLargerThanChunkSize() {
        ChunkPlanner.plan(
            totalDurationSeconds = 120.0,
            targetChunkSeconds = 10.0,
            overlapSeconds = 10.0,
        )
    }

    @Test
    fun slightlyOverTargetDuration_absorbsTinyTailIntoSingleChunk() {
        val chunks = ChunkPlanner.plan(totalDurationSeconds = 305.0)

        assertEquals(1, chunks.size)
        assertEquals(0.0, chunks[0].startSeconds, 0.0001)
        assertEquals(305.0, chunks[0].durationSeconds, 0.0001)
    }

    @Test
    fun silenceSnapDoesNotLeaveTinyTailChunk() {
        val chunks = ChunkPlanner.plan(
            totalDurationSeconds = 605.0,
            quietMidpointsSeconds = listOf(304.9),
        )

        assertEquals(2, chunks.size)
        assertEquals(304.9, chunks[0].endSeconds, 0.0001)
        assertEquals(302.9, chunks[1].startSeconds, 0.0001)
        assertEquals(605.0, chunks[1].endSeconds, 0.0001)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNegativeSilenceSnapWindow() {
        ChunkPlanner.plan(
            totalDurationSeconds = 120.0,
            silenceSnapWindowSeconds = -1.0,
        )
    }
}
