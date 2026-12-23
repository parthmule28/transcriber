package com.parthmule.transcriber.domain

/** A transcribed part and its segments, timed from the start of the part. */
data class ChunkSegmentsInput(
    val chunk: AudioChunk,
    val text: String,
    val segments: List<TranscriptSegmentData>,
)

/**
 * Joins transcribed chunks in index order and removes repeated words caused by
 * chunk overlap boundaries.
 */
object TranscriptAssembler {
    private const val MIN_OVERLAP_WORDS = 2
    private const val MAX_OVERLAP_WORDS = 12
    private const val OVERLAP_TOLERANCE_SECONDS = 0.5
    private const val ROUNDING_SECONDS = 0.01

    fun assemble(chunks: Map<Int, String>): String {
        val ordered = chunks.entries
            .sortedBy { it.key }
            .map { it.value.trim() }
            .filter { it.isNotEmpty() }

        if (ordered.isEmpty()) return ""

        val mergedWords = ordered.first().split(WHITESPACE).toMutableList()

        for (nextChunk in ordered.drop(1)) {
            val nextWords = nextChunk.split(WHITESPACE)
            val overlap = findOverlapWordCount(mergedWords, nextWords)
            if (overlap > 0 && nextWords.size > overlap) {
                val nextFirstChar = nextWords[overlap].firstOrNull { it.isLetter() }
                val prevTail = mergedWords.last()
                if (nextFirstChar != null && nextFirstChar.isLowerCase() && prevTail.lastOrNull() in SENTENCE_ENDINGS) {
                    val prevStem = prevTail.trimEnd { !it.isLetterOrDigit() }
                    val incomingPunctuation = nextWords[overlap - 1].takeLastWhile { !it.isLetterOrDigit() }
                    mergedWords[mergedWords.lastIndex] = prevStem + incomingPunctuation
                }
            }
            mergedWords.addAll(nextWords.drop(overlap))
        }

        return mergedWords.joinToString(" ")
    }

    /**
     * Joins the segments of all [parts], timed from the start of the recording. Words repeated in
     * the overlap between parts are removed. A part without segments becomes a single one, so its
     * text is not mistaken for that of the part before it.
     */
    fun assembleSegments(parts: List<ChunkSegmentsInput>): List<TranscriptSegmentData> {
        val result = mutableListOf<TranscriptSegmentData>()
        for ((chunk, text, segments) in parts.sortedBy { it.chunk.index }) {
            val previousEnd = result.lastOrNull()?.endSeconds ?: 0.0
            val previousWords = result.takeLast(MAX_OVERLAP_WORDS)
                .flatMap { it.text.split(WHITESPACE) }
                .takeLast(MAX_OVERLAP_WORDS)
            val whole = TranscriptSegmentData(0.0, chunk.durationSeconds, text)
            for (segment in segments.filter { it.text.isNotBlank() }.ifEmpty { listOf(whole) }) {
                var start = chunk.startSeconds + segment.startSeconds.coerceIn(0.0, chunk.durationSeconds)
                val end = chunk.startSeconds + segment.endSeconds.coerceIn(0.0, chunk.durationSeconds)
                var words = segment.text.trim().split(WHITESPACE)
                if (start < previousEnd - OVERLAP_TOLERANCE_SECONDS) {
                    words = dropRepeated(previousWords, words)
                    start = previousEnd
                }
                val remaining = words.joinToString(" ")
                if (remaining.isBlank()) continue
                start = start.coerceAtLeast(result.lastOrNull()?.startSeconds ?: 0.0)
                result += TranscriptSegmentData(start, end.coerceAtLeast(start), remaining, segment.speakerId)
            }
        }
        return result
    }

    private fun dropRepeated(previousWords: List<String>, words: List<String>): List<String> {
        val normalized = words.map(::normalize)
        val isRepeated = previousWords.map(::normalize).windowed(words.size).any { it == normalized }
        return if (isRepeated) emptyList() else words.drop(findOverlapWordCount(previousWords, words))
    }

    /**
     * Undoes [assembleSegments] for saved segments, giving each of the finished [chunks] its own,
     * timed from its start again. Segments of other parts are left out, because those parts will
     * be transcribed again.
     */
    fun splitByPart(
        segments: List<TranscriptSegmentData>,
        chunks: List<AudioChunk>,
    ): Map<AudioChunk, List<TranscriptSegmentData>> {
        val ordered = chunks.sortedBy { it.index }
        // The first match, so that a segment in the overlap does not hide that the next part has none.
        val byChunk = segments.groupBy { segment ->
            ordered.firstOrNull {
                it.startSeconds <= segment.startSeconds && segment.endSeconds <= it.endSeconds + ROUNDING_SECONDS
            }
        }
        return ordered.associateWith { chunk ->
            byChunk[chunk].orEmpty().map {
                it.copy(
                    startSeconds = it.startSeconds - chunk.startSeconds,
                    endSeconds = it.endSeconds - chunk.startSeconds,
                )
            }
        }
    }

    /** True if [transcriptText] has content that rebuilding from [chunks] would replace. */
    fun isEdited(transcriptText: String, chunks: Map<Int, String>): Boolean =
        transcriptText.isNotBlank() && transcriptText.trim() != assemble(chunks)

    private fun findOverlapWordCount(existing: List<String>, incoming: List<String>): Int {
        val maxCandidate = minOf(MAX_OVERLAP_WORDS, existing.size, incoming.size)
        for (size in maxCandidate downTo MIN_OVERLAP_WORDS) {
            var allMatch = true
            for (offset in 0 until size) {
                val left = normalize(existing[existing.size - size + offset])
                val right = normalize(incoming[offset])
                if (left.isEmpty() || left != right) {
                    allMatch = false
                    break
                }
            }
            if (allMatch) return size
        }
        return 0
    }

    private fun normalize(word: String): String {
        return word.lowercase().trim { !it.isLetterOrDigit() }
    }

    private val SENTENCE_ENDINGS = setOf('.', '!', '?')
    private val WHITESPACE = Regex("\\s+")
}
