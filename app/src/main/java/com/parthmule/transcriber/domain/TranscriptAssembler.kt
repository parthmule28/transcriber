package com.parthmule.transcriber.domain

/**
 * Joins transcribed chunks in index order and removes repeated words caused by
 * chunk overlap boundaries.
 */
object TranscriptAssembler {
    private const val MIN_OVERLAP_WORDS = 2
    private const val MAX_OVERLAP_WORDS = 12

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
