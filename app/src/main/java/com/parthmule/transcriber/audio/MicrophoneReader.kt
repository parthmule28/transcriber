package com.parthmule.transcriber.audio

import kotlinx.coroutines.delay

/**
 * Passes sample counts from [read] to [onSamples] while [keepGoing]. Returns false when the
 * microphone failed: `AudioRecord.read` reports that as a negative count and never recovers.
 */
internal suspend fun readMicrophone(
    keepGoing: () -> Boolean,
    read: () -> Int,
    onSamples: suspend (Int) -> Unit,
): Boolean {
    while (keepGoing()) {
        val count = read()
        if (count < 0) return false
        if (count == 0) {
            delay(EMPTY_READ_DELAY_MILLIS)
            continue
        }
        onSamples(count)
    }
    return true
}

private const val EMPTY_READ_DELAY_MILLIS = 20L
