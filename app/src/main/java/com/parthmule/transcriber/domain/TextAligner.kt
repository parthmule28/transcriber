package com.parthmule.transcriber.domain

import java.lang.Character.UnicodeScript
import java.util.Locale
import kotlin.math.roundToInt

/** [segments] with their words replaced by the matching part of the current [text], which may be blank. */
internal fun alignSegments(text: String, segments: List<TranscriptSegmentData>): List<TranscriptSegmentData> {
    val cuts = TextAligner.cuts(text, segments.map { it.text })
    return segments.mapIndexed { i, segment -> segment.copy(text = text.substring(cuts[i], cuts[i + 1])) }
}

internal val SENTENCE_ENDINGS = setOf('.', '!', '?', '。', '！', '？', '।')

/** Finds which part of a possibly edited text belongs to each of the units it was built from. */
internal object TextAligner {
    private val SCRIPTS_WITHOUT_SPACES = setOf(
        UnicodeScript.HAN, UnicodeScript.HIRAGANA, UnicodeScript.KATAKANA,
        UnicodeScript.THAI, UnicodeScript.LAO, UnicodeScript.KHMER, UnicodeScript.MYANMAR,
    )
    private val MARK_TYPES = setOf(
        Character.NON_SPACING_MARK.toInt(), Character.COMBINING_SPACING_MARK.toInt(), Character.ENCLOSING_MARK.toInt(),
    )

    private const val MAX_SNAP_TOKENS = 3

    private class Token(val start: Int, val word: String)

    /**
     * Returns `units.size + 1` positions in [text]. Unit `i` is the text from position `i` to
     * `i + 1`, so together the units always cover all of it, in order. Added words go to the unit
     * before them; a deleted unit gets an empty range.
     */
    fun cuts(text: String, units: List<String>): IntArray {
        val unitTokens = units.map(::tokenize)
        val original = unitTokens.flatten()
        val current = tokenize(text)
        val ids = HashMap<String, Int>()
        fun idsOf(tokens: List<Token>) = IntArray(tokens.size) { ids.getOrPut(tokens[it].word) { ids.size } }
        val matches = match(idsOf(original), idsOf(current))

        // The nearest matched original word at or after each position, or the end.
        val nextMatched = IntArray(original.size + 1) { original.size }
        for (i in original.indices.reversed()) nextMatched[i] = if (matches[i] >= 0) i else nextMatched[i + 1]

        fun startOf(token: Int) = if (token < current.size) current[token].start else text.length
        fun nearestSentenceStart(estimate: Int, allowed: IntRange): Int =
            (0..MAX_SNAP_TOKENS).flatMap { listOf(estimate + it, estimate - it) }.firstOrNull { token ->
                token in allowed && lastVisibleBefore(text, startOf(token)) in SENTENCE_ENDINGS
            } ?: estimate

        val cuts = IntArray(units.size + 1)
        var position = 0
        var lastMatched = -1
        for (unit in 1 until units.size) {
            repeat(unitTokens[unit - 1].size) {
                if (matches[position] >= 0) lastMatched = position
                position++
            }
            val before = if (lastMatched >= 0) matches[lastMatched] else -1
            val next = nextMatched[position]
            val after = if (next < original.size) matches[next] else current.size
            // Unmatched words between two matches are shared out in proportion.
            val originalGap = next - lastMatched - 1
            val share = if (originalGap == 0) 1.0 else (position - lastMatched - 1).toDouble() / originalGap
            val estimate = before + 1 + (share * (after - before - 1)).roundToInt()
            val token = if (originalGap == 0) estimate else nearestSentenceStart(estimate, before + 1..after)
            cuts[unit] = startOf(token)
        }
        if (units.isNotEmpty()) cuts[units.size] = text.length
        return cuts
    }

    private fun lastVisibleBefore(text: String, position: Int): Char? {
        var index = position - 1
        while (index >= 0 && text[index].isWhitespace()) index--
        return text.getOrNull(index)
    }

    /** Splits at spaces, and into single characters for scripts written without them. */
    private fun tokenize(text: String): List<Token> {
        val tokens = mutableListOf<Token>()
        var index = 0
        while (index < text.length) {
            val first = text.codePointAt(index)
            if (Character.isWhitespace(first)) {
                index += Character.charCount(first)
                continue
            }
            val start = index
            index += Character.charCount(first)
            val isSingle = isWrittenWithoutSpaces(first)
            while (index < text.length) {
                val next = text.codePointAt(index)
                val ends = Character.isWhitespace(next) || isWrittenWithoutSpaces(next) ||
                    (isSingle && Character.isLetterOrDigit(next))
                if (ends) break
                index += Character.charCount(next)
            }
            val raw = text.substring(start, index)
            val word = raw.trim { !it.isLetterOrDigit() && it.code.let(Character::getType) !in MARK_TYPES && !it.isSurrogate() }
            tokens += Token(start, word.ifEmpty { raw }.lowercase(Locale.ROOT))
        }
        return tokens
    }

    private fun isWrittenWithoutSpaces(codePoint: Int): Boolean =
        Character.isLetter(codePoint) && UnicodeScript.of(codePoint) in SCRIPTS_WITHOUT_SPACES

    private class Range(val aFrom: Int, val aTo: Int, val bFrom: Int, val bTo: Int)

    /**
     * For each item of [a], the index of the same item in [b], or -1. Matches never cross. This is
     * a patience diff: it matches equal ends, then items that occur once on both sides, and
     * repeats between those.
     */
    private fun match(a: IntArray, b: IntArray): IntArray {
        val matches = IntArray(a.size) { -1 }
        val pending = ArrayDeque(listOf(Range(0, a.size, 0, b.size)))
        while (pending.isNotEmpty()) {
            val range = pending.removeLast()
            var aFrom = range.aFrom
            var aTo = range.aTo
            var bFrom = range.bFrom
            var bTo = range.bTo
            while (aFrom < aTo && bFrom < bTo && a[aFrom] == b[bFrom]) matches[aFrom++] = bFrom++
            while (aFrom < aTo && bFrom < bTo && a[aTo - 1] == b[bTo - 1]) matches[--aTo] = --bTo
            if (aFrom == aTo || bFrom == bTo) continue

            var previousA = aFrom
            var previousB = bFrom
            for ((anchorA, anchorB) in longestIncreasing(uniquePairs(a, aFrom, aTo, b, bFrom, bTo))) {
                matches[anchorA] = anchorB
                pending += Range(previousA, anchorA, previousB, anchorB)
                previousA = anchorA + 1
                previousB = anchorB + 1
            }
            if (previousA > aFrom) pending += Range(previousA, aTo, previousB, bTo)
        }
        return matches
    }

    /** Positions of the items that occur exactly once in each range, in the order of [a]. */
    private fun uniquePairs(a: IntArray, aFrom: Int, aTo: Int, b: IntArray, bFrom: Int, bTo: Int): List<Pair<Int, Int>> {
        fun positions(items: IntArray, from: Int, to: Int): Map<Int, Int> {
            val seen = LinkedHashMap<Int, Int>()
            for (i in from until to) seen[items[i]] = if (items[i] in seen) -1 else i
            return seen
        }
        val inB = positions(b, bFrom, bTo)
        return positions(a, aFrom, aTo).mapNotNull { (item, inA) ->
            val other = inB[item] ?: -1
            if (inA >= 0 && other >= 0) inA to other else null
        }
    }

    /** The longest run of [pairs] whose second values increase. The first values already do. */
    private fun longestIncreasing(pairs: List<Pair<Int, Int>>): List<Pair<Int, Int>> {
        val lastOfLength = mutableListOf<Int>()
        val previous = IntArray(pairs.size) { -1 }
        for (i in pairs.indices) {
            val found = lastOfLength.binarySearchBy(pairs[i].second) { pairs[it].second }
            val length = if (found >= 0) found else -found - 1
            if (length > 0) previous[i] = lastOfLength[length - 1]
            if (length == lastOfLength.size) lastOfLength += i else lastOfLength[length] = i
        }
        return generateSequence(lastOfLength.lastOrNull()) { previous[it].takeIf { index -> index >= 0 } }
            .map { pairs[it] }.toList().asReversed()
    }
}
