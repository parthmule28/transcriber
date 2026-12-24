package com.parthmule.transcriber.domain

import java.text.Normalizer
import java.util.Locale
import kotlin.math.ln

/** Picks the paragraphs of a long transcript that a question is most likely about. */
internal object ParagraphSearch {
    private const val K1 = 1.2
    private const val B = 0.75
    private const val GOLDEN_RATIO = 0.6180339887498949
    private val WORD = Regex("[\\p{L}\\p{M}\\p{N}]+")

    /** Positions of the [paragraphs] that share words with [query], best first by BM25. */
    fun rank(paragraphs: List<String>, query: String): List<Int> {
        val queryWords = words(query).toSet()
        if (queryWords.isEmpty() || paragraphs.isEmpty()) return emptyList()

        val wordCounts = IntArray(paragraphs.size)
        val matches = paragraphs.mapIndexed { index, paragraph ->
            val all = words(paragraph)
            wordCounts[index] = all.size
            all.filter { it in queryWords }.groupingBy { it }.eachCount()
        }
        val averageCount = wordCounts.average().coerceAtLeast(1.0)
        // Words like "the" are in nearly every paragraph and say nothing about which one is meant.
        val mostParagraphs = (paragraphs.size / 2).coerceAtLeast(2)
        val rarity = queryWords.associateWith { word ->
            val containing = matches.count { word in it }
            if (containing > mostParagraphs) 0.0 else ln(1 + (paragraphs.size - containing + 0.5) / (containing + 0.5))
        }
        val scores = matches.mapIndexed { index, counts ->
            val lengthPenalty = K1 * (1 - B + B * wordCounts[index] / averageCount)
            counts.entries.sumOf { (word, count) -> rarity.getValue(word) * count * (K1 + 1) / (count + lengthPenalty) }
        }
        return scores.indices.filter { scores[it] > 0 }.sortedByDescending { scores[it] }
    }

    /**
     * Chooses paragraphs of the given [sizes] up to [budget] in total and returns them in order:
     * the [ranked] ones with their neighbours, then others spread evenly over the whole text.
     * [spreadShare] of the budget is kept for the latter, so that weak matches cannot take it all.
     */
    fun select(sizes: IntArray, ranked: List<Int>, budget: Int, spreadShare: Double): List<Int> {
        val chosen = sortedSetOf<Int>()
        var used = 0
        fun add(index: Int, limit: Int = budget) {
            if (index !in sizes.indices || index in chosen || used + sizes[index] > limit) return
            chosen += index
            used += sizes[index]
        }
        val rankedLimit = (budget * (1 - spreadShare)).toInt()
        for (index in ranked) {
            add(index, rankedLimit)
            add(index - 1, rankedLimit)
            add(index + 1, rankedLimit)
        }
        // Steps of the golden ratio stay evenly spread wherever the budget runs out.
        for (step in 0 until sizes.size * 2) add((step * GOLDEN_RATIO % 1.0 * sizes.size).toInt())
        for (index in sizes.indices) add(index)
        return chosen.toList()
    }

    /** Scripts written without spaces are searched by pairs of characters. */
    private fun words(text: String): List<String> {
        val normalized = Normalizer.normalize(text, Normalizer.Form.NFC).lowercase(Locale.ROOT)
        return WORD.findAll(normalized).flatMap { splitByScript(it.value) }.flatMap { run ->
            if (run.length > 2 && isWithoutSpaces(run.first())) run.windowed(2) else listOf(run)
        }.toList()
    }

    /** Japanese often joins digits and Latin names to other words, as in "2024年の売上". */
    private fun splitByScript(word: String): List<String> {
        val runs = mutableListOf<String>()
        var start = 0
        for (i in 1 until word.length) {
            // Vowel signs and the Japanese long vowel mark belong to the letter before them.
            val startsRun = word[i].isLetterOrDigit() && word[i] != 'ー'
            if (startsRun && isWithoutSpaces(word[i]) != isWithoutSpaces(word[start])) {
                runs += word.substring(start, i)
                start = i
            }
        }
        return runs + word.substring(start)
    }

    private fun isWithoutSpaces(char: Char) = TextAligner.isWrittenWithoutSpaces(char.code)
}
