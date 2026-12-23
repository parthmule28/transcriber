package com.parthmule.transcriber.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackControlsTest {
    @Test
    fun skipTarget_movesWithinTheRecording() {
        assertEquals(40_000, skipTarget(positionMs = 30_000, durationMs = 60_000, deltaMs = SKIP_MS))
        assertEquals(20_000, skipTarget(positionMs = 30_000, durationMs = 60_000, deltaMs = -SKIP_MS))
    }

    @Test
    fun skipTarget_stopsAtBothEnds() {
        assertEquals(0, skipTarget(positionMs = 4_000, durationMs = 60_000, deltaMs = -SKIP_MS))
        assertEquals(60_000, skipTarget(positionMs = 55_000, durationMs = 60_000, deltaMs = SKIP_MS))
        assertEquals(0, skipTarget(positionMs = 0, durationMs = 0, deltaMs = SKIP_MS))
    }

    @Test
    fun nextPlaybackSpeed_cyclesThroughAllSpeedsAndWraps() {
        val visited = generateSequence(1f, ::nextPlaybackSpeed).take(6).toList()
        assertEquals(listOf(1f, 1.25f, 1.5f, 2f, 0.75f, 1f), visited)
    }

    @Test
    fun nextPlaybackSpeed_recoversFromUnknownSpeed() {
        assertEquals(0.75f, nextPlaybackSpeed(3f))
    }

    @Test
    fun formatPlaybackSpeed_dropsTrailingZeros() {
        assertEquals(
            listOf("0.75x", "1x", "1.25x", "1.5x", "2x"),
            PLAYBACK_SPEEDS.map(::formatPlaybackSpeed),
        )
    }
}
