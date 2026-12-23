package com.parthmule.transcriber.ui

internal const val SKIP_MS = 10_000

internal val PLAYBACK_SPEEDS = listOf(0.75f, 1f, 1.25f, 1.5f, 2f)

internal fun skipTarget(positionMs: Int, durationMs: Int, deltaMs: Int): Int =
    (positionMs + deltaMs).coerceIn(0, durationMs.coerceAtLeast(0))

internal fun nextPlaybackSpeed(current: Float): Float =
    PLAYBACK_SPEEDS[(PLAYBACK_SPEEDS.indexOf(current) + 1) % PLAYBACK_SPEEDS.size]

internal fun formatPlaybackSpeed(speed: Float): String = "${speed.toString().removeSuffix(".0")}x"
