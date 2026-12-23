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
            mergedWords.addAll(nextWords.drop(overlap))
        }

        return mergedWords.joinToString(" ")
    }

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

    private val WHITESPACE = Regex("\\s+")
}
