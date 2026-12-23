package com.parthmule.transcriber.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioPlayerControllerTest {
    private class FakeEngine : AudioEngine {
        val calls = mutableListOf<String>()
        var canStart = true
        override var positionMs = 0
        override fun start(): Boolean = canStart.also { calls += "start" }
        override fun pause() { calls += "pause" }
        override fun seekTo(positionMs: Int) {
            calls += "seek $positionMs"
            this.positionMs = positionMs
        }
        override fun setSpeed(speed: Float) { calls += "speed $speed" }
        override fun release() { calls += "release" }
    }

    private val engine = FakeEngine()
    private val memory = PlaybackMemory()
    private val player = AudioPlayerController(memory).apply { attach(engine) }

    private fun prepare(durationMs: Int = 60_000) {
        player.onPrepared(durationMs)
        engine.calls.clear()
    }

    @Test
    fun playFrom_seeksAndPlays() {
        prepare()
        player.playFrom(12_000)

        assertEquals(listOf("seek 12000", "start", "speed 1.0"), engine.calls)
        assertTrue(player.isPlaying)
        assertEquals(12_000, player.currentPositionMs.value)
    }

    @Test
    fun playFrom_whilePlaying_onlySeeks() {
        prepare()
        player.playFrom(12_000)
        engine.calls.clear()
        player.playFrom(30_000)
        assertEquals(listOf("seek 30000", "speed 1.0"), engine.calls)
    }

    @Test
    fun playFrom_beforeTheFileIsReady_startsOnceItIs() {
        player.playFrom(12_000)
        assertTrue(engine.calls.isEmpty())
        player.onPrepared(60_000)
        assertEquals(listOf("seek 12000", "start", "speed 1.0"), engine.calls)
    }

    @Test
    fun seekTo_whilePaused_neverSetsSpeedBecauseThatWouldStartPlayback() {
        prepare()
        player.cycleSpeed()
        player.seekTo(5_000)
        assertEquals(listOf("seek 5000"), engine.calls)
        assertFalse(player.isPlaying)
        player.togglePlayback()
        assertEquals("speed 1.25", engine.calls.last())
    }

    @Test
    fun positionsOutsideTheFile_areLimited() {
        prepare(durationMs = 10_000)
        player.playFrom(99_000)
        assertEquals(10_000, player.currentPositionMs.value)
        player.seekTo(-5)
        assertEquals(0, player.currentPositionMs.value)
    }

    @Test
    fun playAfterTheEnd_startsAgain() {
        prepare()
        player.playFrom(50_000)
        player.onCompleted()
        assertFalse(player.isPlaying)
        assertEquals(60_000, player.currentPositionMs.value)
        engine.calls.clear()
        player.togglePlayback()
        assertEquals(listOf("seek 0", "start", "speed 1.0"), engine.calls)
    }

    @Test
    fun placeAndSpeed_surviveANewPlayer() {
        prepare()
        player.cycleSpeed()
        player.togglePlayback()
        engine.positionMs = 7_000
        player.tick()
        player.release()
        assertFalse(player.isPlaying)

        val nextEngine = FakeEngine()
        val next = AudioPlayerController(memory).apply { attach(nextEngine) }
        next.onPrepared(60_000)

        assertEquals(listOf("seek 7000"), nextEngine.calls)
        assertEquals(7_000, next.currentPositionMs.value)
        assertEquals(1.25f, next.speed)
    }

    @Test
    fun failures_stopPlaybackAndExplain() {
        prepare()
        engine.canStart = false
        player.togglePlayback()
        assertFalse(player.isPlaying)

        player.onFailed("Unable to play this audio file.")
        assertEquals("Unable to play this audio file.", player.error)
        assertFalse(player.isPrepared)
        engine.calls.clear()
        player.playFrom(1_000)
        assertTrue(engine.calls.isEmpty())
    }

    @Test
    fun unknownDuration_doesNotLimitSeeking() {
        prepare(durationMs = -1)
        player.playFrom(12_000)
        assertEquals("seek 12000", engine.calls.first())
    }
}
