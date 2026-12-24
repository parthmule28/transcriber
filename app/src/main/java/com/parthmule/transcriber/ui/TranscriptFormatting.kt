package com.parthmule.transcriber.ui

import com.parthmule.transcriber.storage.JobStatus
import com.parthmule.transcriber.storage.TranscriptEntity
import com.parthmule.transcriber.storage.TranscriptSummary
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

internal fun splitIntoDisplayParagraphs(
    text: String,
    targetChars: Int = 550,
): List<String> {
    if (text.isBlank()) return emptyList()
    val safeTarget = targetChars.coerceAtLeast(80)
    val maxSearchWindow = safeTarget + 250
    val result = mutableListOf<String>()

    val blocks = text.split(Regex("\\n+"))
    for (rawBlock in blocks) {
        val block = rawBlock.trim()
        if (block.isEmpty()) continue
        if (block.length <= safeTarget) {
            result += block
            continue
        }

        var start = 0
        val len = block.length
        while (start < len) {
            while (start < len && block[start].isWhitespace()) start++
            if (start >= len) break
            val remaining = len - start
            if (remaining <= safeTarget) {
                val tail = block.substring(start).trim()
                if (tail.isNotEmpty()) result += tail
                break
            }

            val searchFrom = start + safeTarget
            val searchLimit = (start + maxSearchWindow).coerceAtMost(len)
            var splitEnd = -1

            for (i in searchFrom until searchLimit) {
                val c = block[i]
                if ((c == '.' || c == '?' || c == '!') &&
                    (i + 1 == len || block[i + 1].isWhitespace())
                ) {
                    splitEnd = i + 1
                    break
                }
            }

            if (splitEnd < 0) {
                for (i in searchLimit - 1 downTo searchFrom) {
                    if (block[i].isWhitespace()) {
                        splitEnd = i
                        break
                    }
                }
            }

            if (splitEnd < 0) {
                for (i in searchLimit until len) {
                    if (block[i].isWhitespace()) {
                        splitEnd = i
                        break
                    }
                }
            }

            if (splitEnd < 0) {
                val tail = block.substring(start).trim()
                if (tail.isNotEmpty()) result += tail
                break
            }

            val chunk = block.substring(start, splitEnd).trim()
            if (chunk.isNotEmpty()) result += chunk
            start = splitEnd
        }
    }

    return result
}

internal fun formatDuration(seconds: Double): String {
    val totalSeconds = seconds.toLong().coerceAtLeast(0L)
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val secs = totalSeconds % 60L
    return if (hours > 0L) {
        String.format(Locale.US, "%d:%02d:%02d", hours, minutes, secs)
    } else {
        String.format(Locale.US, "%d:%02d", minutes, secs)
    }
}

internal fun formatCost(cost: Double): String {
    return when {
        cost >= 0.01 -> String.format(Locale.US, "$%.2f", cost)
        cost > 0.0 && cost < 0.00005 -> "under $0.0001"
        else -> String.format(Locale.US, "$%.4f", cost)
    }
}

/** A file size in the decimal units that Android's storage settings show. */
internal fun formatMegabytes(bytes: Long): String {
    val megabytes = bytes / 1_000_000.0
    return when {
        megabytes < 0.1 -> "under 0.1 MB"
        megabytes < 10 -> String.format(Locale.US, "%.1f MB", megabytes)
        else -> String.format(Locale.US, "%.0f MB", megabytes)
    }
}

internal fun countWords(text: String): Int {
    val trimmed = text.trim()
    if (trimmed.isEmpty()) return 0
    return trimmed.split(Regex("\\s+")).size
}

internal fun formatRelativeDate(
    epochMillis: Long,
    nowMillis: Long = System.currentTimeMillis(),
): String {
    val target = Calendar.getInstance().apply { timeInMillis = epochMillis }
    val now = Calendar.getInstance().apply { timeInMillis = nowMillis }
    val sameYear = target.get(Calendar.YEAR) == now.get(Calendar.YEAR)
    if (sameYear && target.get(Calendar.DAY_OF_YEAR) == now.get(Calendar.DAY_OF_YEAR)) {
        return "Today"
    }
    val yesterday = (now.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -1) }
    if (target.get(Calendar.YEAR) == yesterday.get(Calendar.YEAR) &&
        target.get(Calendar.DAY_OF_YEAR) == yesterday.get(Calendar.DAY_OF_YEAR)
    ) {
        return "Yesterday"
    }
    val pattern = if (sameYear) "MMM d" else "MMM d, yyyy"
    return SimpleDateFormat(pattern, Locale.getDefault()).format(Date(epochMillis))
}

internal data class ParagraphSearchHit(
    val paragraphIndex: Int,
    val range: IntRange,
)

internal fun findParagraphSearchHits(
    paragraphs: List<String>,
    query: String,
): List<ParagraphSearchHit> {
    val needle = query.trim()
    if (needle.isEmpty() || paragraphs.isEmpty()) return emptyList()
    val hits = mutableListOf<ParagraphSearchHit>()
    for (index in paragraphs.indices) {
        val ranges = findSearchMatchRanges(paragraphs[index], needle)
        for (range in ranges) {
            hits += ParagraphSearchHit(paragraphIndex = index, range = range)
        }
    }
    return hits
}

internal fun findSearchMatchRanges(
    text: String,
    query: String,
): List<IntRange> {
    val needle = query.trim()
    if (needle.isEmpty() || text.isEmpty()) return emptyList()
    val matches = mutableListOf<IntRange>()
    var startIndex = 0
    while (startIndex <= text.length - needle.length) {
        val found = text.indexOf(needle, startIndex = startIndex, ignoreCase = true)
        if (found < 0) break
        matches += found until (found + needle.length)
        startIndex = found + needle.length
    }
    return matches
}

internal fun formatBatchShareText(items: List<TranscriptEntity>): String {
    return items
        .filter { it.transcriptText.isNotBlank() }
        .joinToString(separator = "\n\n---\n\n") { entity ->
            "${entity.title}\n\n${entity.transcriptText.trim()}"
        }
}

/**
 * Whether to offer discarding saved parts and transcribing again. Interrupted jobs need this
 * because Resume keeps finished parts, including any made with the wrong language or model.
 */
internal fun canTranscribeFromScratch(status: String, completedChunks: Int): Boolean = when (status) {
    JobStatus.COMPLETED.name -> true
    JobStatus.PARTIAL.name, JobStatus.CANCELLED.name, JobStatus.FAILED.name -> completedChunks > 0
    else -> false
}

/** Where [paragraphs] item [index] starts in the [text] it was split from. */
internal fun paragraphOffset(text: String, paragraphs: List<String>, index: Int): Int {
    var offset = 0
    var searchFrom = 0
    for (paragraph in paragraphs.take(index + 1)) {
        offset = text.indexOf(paragraph, startIndex = searchFrom).takeIf { it >= 0 } ?: return offset
        searchFrom = offset + paragraph.length
    }
    return offset
}

/** Finished parts keep their kind, and live segments are replaced from a dialog that asks. */
internal fun canChooseSpeakersOnRetry(completedChunks: Int, hasLiveSegments: Boolean): Boolean =
    completedChunks == 0 && !hasLiveSegments

/** Label for continuing an unfinished job. Live segments are replaced, so they are never "resumed". */
internal fun retryLabel(
    status: String,
    completedChunks: Int,
    totalChunks: Int,
    hasLiveSegments: Boolean,
): String = when {
    status == JobStatus.RECORDED.name -> "Transcribe now"
    hasLiveSegments -> "Transcribe full recording"
    completedChunks > 0 -> "Resume ($completedChunks/$totalChunks done)"
    else -> "Retry Transcription"
}

/** The Home list without rows shown elsewhere (the active job or recording) or awaiting deletion. */
internal fun visibleTranscripts(
    transcripts: List<TranscriptSummary>,
    activeJobId: String?,
    activeRecordingId: String?,
    pendingDeleteIds: Set<String>,
): List<TranscriptSummary> = transcripts.filterNot {
    it.id == activeJobId || it.id == activeRecordingId || it.id in pendingDeleteIds
}
