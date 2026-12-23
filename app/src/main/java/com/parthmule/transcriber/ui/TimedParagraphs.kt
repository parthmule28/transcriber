package com.parthmule.transcriber.ui

import com.parthmule.transcriber.domain.SENTENCE_ENDINGS
import com.parthmule.transcriber.domain.TranscriptSegmentData
import com.parthmule.transcriber.domain.alignSegments
import java.util.Locale

private const val TARGET_CHARS = 550
private const val MAX_CHARS = 800
private const val MAX_SHARED_START_SECONDS = 30.0
private const val EARLY_POSITION_MS = 200

/** [startSeconds] is null when unknown, such as for the later paragraphs of one long segment. */
internal data class TimedParagraph(val text: String, val startSeconds: Double?, val speakerId: String?)

/**
 * Splits [text] into paragraphs that start where one of the [segments] does. The segments only
 * supply times and speakers, so edits to the text are kept. Without segments nothing is timed.
 */
internal fun buildTimedParagraphs(text: String, segments: List<TranscriptSegmentData>): List<TimedParagraph> {
    if (text.isBlank()) return emptyList()
    if (segments.isEmpty()) return splitIntoDisplayParagraphs(text).map { TimedParagraph(it, null, null) }

    val result = mutableListOf<TimedParagraph>()
    val current = StringBuilder()
    var start: Double? = null
    var speakerId: String? = null

    fun finish() {
        val paragraph = current.toString().trim()
        current.clear()
        val pieces = if (paragraph.length > MAX_CHARS) splitIntoDisplayParagraphs(paragraph) else listOf(paragraph)
        pieces.filter { it.isNotEmpty() }.forEachIndexed { index, piece ->
            result += TimedParagraph(piece, start.takeIf { index == 0 }, speakerId)
        }
    }

    for (segment in alignSegments(text, segments)) {
        var segmentHasText = false
        segment.text.split('\n').forEachIndexed { line, lineText ->
            if (line > 0) finish()
            if (lineText.isBlank()) return@forEachIndexed
            val isLongEnough = current.length >= TARGET_CHARS && current.trimEnd().lastOrNull() in SENTENCE_ENDINGS
            if (segment.speakerId != speakerId || isLongEnough || current.length + lineText.length > MAX_CHARS) finish()
            if (current.isBlank()) {
                // A line break inside a short segment reuses its start; in a long one that would mislead.
                val isStartKnown = !segmentHasText ||
                    segment.endSeconds - segment.startSeconds <= MAX_SHARED_START_SECONDS
                start = segment.startSeconds.takeIf { isStartKnown }
                speakerId = segment.speakerId
            }
            current.append(lineText)
            segmentHasText = true
        }
    }
    finish()
    return result
}

/** The last paragraph that has started at [positionMs], or -1. Of those that share a start, the first. */
internal fun activeParagraphIndex(paragraphs: List<TimedParagraph>, positionMs: Int): Int {
    // Just after a seek, players can report a position slightly before the target.
    val seconds = (positionMs + EARLY_POSITION_MS) / 1000.0
    val current = paragraphs.lastOrNull { it.startSeconds != null && it.startSeconds <= seconds } ?: return -1
    return paragraphs.indexOfFirst { it.startSeconds == current.startSeconds }
}

internal fun formatTimestamp(seconds: Double): String {
    val total = seconds.toInt()
    val hours = total / 3600
    val minutes = total / 60 % 60
    return if (hours > 0) {
        String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, total % 60)
    } else {
        String.format(Locale.ROOT, "%02d:%02d", minutes, total % 60)
    }
}
