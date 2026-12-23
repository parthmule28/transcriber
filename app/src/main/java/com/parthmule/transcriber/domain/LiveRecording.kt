package com.parthmule.transcriber.domain

import java.io.File

object LiveRecording {
    private const val MAX_SHORT_PART_SECONDS = 60.0

    /** More than anyone says in a 20 second segment, far less than five minutes of speech. */
    private const val MAX_SEGMENT_CHARS = 500

    /** Live capture is the only source of WAV files in the recordings folder. */
    fun isLiveAudio(audioFile: File): Boolean =
        audioFile.extension == "wav" && audioFile.parentFile?.name == "recordings"

    /**
     * Whether a live recording's saved parts are its 8-20 second live segments rather than parts
     * from [ChunkPlanner]. Both are stored under the same indices, so only the counts tell them
     * apart: a finished session has more segments than planned parts, and an interrupted one was
     * saved with every known segment complete.
     */
    fun hasLiveSegments(
        audioFile: File,
        completedChunks: Int,
        totalChunks: Int,
        durationSeconds: Double,
    ): Boolean {
        if (!isLiveAudio(audioFile) || completedChunks <= 0) return false
        val plannedParts = if (durationSeconds > 0.0) ChunkPlanner.plan(durationSeconds).size else 0
        return completedChunks >= totalChunks || totalChunks != plannedParts
    }

    /**
     * Whether [text] is more likely a live segment than a planned part of [partSeconds]. Resuming
     * in app versions up to 0.4.0 could count live segments as finished parts, which
     * [hasLiveSegments] cannot see. A quiet part may match too and is then transcribed again.
     */
    fun isTooShortForPart(text: String, partSeconds: Double): Boolean =
        partSeconds > MAX_SHORT_PART_SECONDS && text.length <= MAX_SEGMENT_CHARS
}
