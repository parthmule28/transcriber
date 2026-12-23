package com.parthmule.transcriber.domain

import kotlin.math.abs

data class AudioChunk(
    val index: Int,
    val startSeconds: Double,
    val durationSeconds: Double,
) {
    val endSeconds: Double
        get() = startSeconds + durationSeconds
}

/**
 * Splits audio of any length (from seconds to 3+ hours) into overlapping chunks
 * sized for fast, reliable OpenRouter multipart uploads.
 *
 * A 5-minute chunk stays well below OpenRouter's 25 MB upload limit and 60s
 * timeout while turning a 3-hour recording into ~36 clean requests.
 */
object ChunkPlanner {
    const val DEFAULT_CHUNK_SECONDS: Double = 300.0
    const val DEFAULT_OVERLAP_SECONDS: Double = 2.0
    const val SILENCE_SNAP_WINDOW_SECONDS: Double = 15.0

    fun plan(
        totalDurationSeconds: Double,
        quietMidpointsSeconds: List<Double> = emptyList(),
        targetChunkSeconds: Double = DEFAULT_CHUNK_SECONDS,
        overlapSeconds: Double = DEFAULT_OVERLAP_SECONDS,
        silenceSnapWindowSeconds: Double = SILENCE_SNAP_WINDOW_SECONDS,
    ): List<AudioChunk> {
        require(totalDurationSeconds.isFinite() && totalDurationSeconds > 0.0) {
            "totalDurationSeconds must be positive and finite."
        }
        require(targetChunkSeconds.isFinite() && targetChunkSeconds > 0.0) {
            "targetChunkSeconds must be positive and finite."
        }
        require(overlapSeconds.isFinite() && overlapSeconds >= 0.0) {
            "overlapSeconds must be non-negative and finite."
        }
        require(overlapSeconds < targetChunkSeconds) {
            "overlapSeconds must be smaller than targetChunkSeconds."
        }
        require(silenceSnapWindowSeconds.isFinite() && silenceSnapWindowSeconds >= 0.0) {
            "silenceSnapWindowSeconds must be non-negative and finite."
        }

        if (totalDurationSeconds <= targetChunkSeconds + silenceSnapWindowSeconds) {
            return listOf(AudioChunk(index = 0, startSeconds = 0.0, durationSeconds = totalDurationSeconds))
        }

        val sortedQuiet = quietMidpointsSeconds
            .filter { it.isFinite() && it > 0.0 && it < totalDurationSeconds }
            .sorted()

        val chunks = mutableListOf<AudioChunk>()
        var start = 0.0
        var index = 0

        while (start < totalDurationSeconds) {
            val remaining = totalDurationSeconds - start
            if (remaining <= targetChunkSeconds + silenceSnapWindowSeconds) {
                chunks += AudioChunk(
                    index = index,
                    startSeconds = start,
                    durationSeconds = remaining,
                )
                break
            }

            val idealSplit = start + targetChunkSeconds
            val minWindow = (idealSplit - silenceSnapWindowSeconds).coerceAtLeast(start + overlapSeconds + 0.001)
            val maxWindow = (idealSplit + silenceSnapWindowSeconds)
                .coerceAtMost(totalDurationSeconds - overlapSeconds - silenceSnapWindowSeconds)

            val split = if (minWindow <= maxWindow) {
                sortedQuiet
                    .filter { it in minWindow..maxWindow }
                    .minByOrNull { abs(it - idealSplit) }
                    ?: idealSplit
            } else {
                idealSplit
            }

            chunks += AudioChunk(
                index = index,
                startSeconds = start,
                durationSeconds = split - start,
            )

            start = split - overlapSeconds
            index += 1
        }

        return chunks
    }
}
