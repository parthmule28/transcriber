package com.parthmule.transcriber.domain

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TextAlignerTest {
    /** The part of [text] given to each unit, checking that nothing is lost or reordered. */
    private fun pieces(text: String, units: List<String>): List<String> {
        val cuts = TextAligner.cuts(text, units)
        assertEquals(units.size + 1, cuts.size)
        assertEquals(0, cuts.first())
        assertEquals(text.length, cuts.last())
        val pieces = cuts.toList().zipWithNext { from, to -> text.substring(from, to) }
        assertEquals(text, pieces.joinToString(""))
        return pieces.map { it.trim() }
    }

    private val units = listOf("We left early.", "The road was empty.", "Mom made lunch.", "Then we slept.")

    @Test
    fun unchangedText_givesEachUnitItsOwnWords() {
        assertEquals(units, pieces(units.joinToString(" "), units))
        assertEquals(units, pieces(units.joinToString("\n\n"), units))
    }

    @Test
    fun correctedWords_stayWithTheirUnit() {
        assertEquals(
            listOf("He left early!", "The road was full.", "Mum made lunch.", "Then we slept."),
            pieces("He left early! The road was full. Mum made lunch. Then we slept.", units),
        )
    }

    @Test
    fun addedWords_joinTheUnitBefore() {
        assertEquals(
            listOf("We left early. It was cold.", "The road was empty.", "Mom made lunch.", "Then we slept. The end."),
            pieces("We left early. It was cold. The road was empty. Mom made lunch. Then we slept. The end.", units),
        )
    }

    @Test
    fun deletedUnits_areEmptyAndLaterOnesDoNotShift() {
        assertEquals(
            listOf("", "", "Mom made lunch.", "Then we slept."),
            pieces("Mom made lunch. Then we slept.", units),
        )
        assertEquals(listOf("", "", "", ""), pieces("", units))
    }

    @Test
    fun repeatedPhrases_doNotConfuseTheOrder() {
        val calls = List(40) { listOf("Yes.", "Okay then.", "Yes, number $it.", "Right.") }.flatten()
        assertEquals(calls, pieces(calls.joinToString(" "), calls))
        val edited = calls.toMutableList().apply { this[82] = "Yes, NUMBER twenty." }
        assertEquals(edited, pieces(edited.joinToString(" "), calls))
    }

    @Test
    fun textWithoutSpaces_isAlignedByCharacter() {
        val japanese = listOf("今日は天気がいい。", "公園に行きました。", "犬が走っていた。")
        assertEquals(japanese, pieces(japanese.joinToString(""), japanese))
        assertEquals(
            listOf("今日は天気が悪い。", "公園に行きました。", "犬が走っていた。"),
            pieces("今日は天気が悪い。公園に行きました。犬が走っていた。", japanese),
        )
    }

    @Test
    fun hindiVowelSigns_countAsPartOfTheWord() {
        val hindi = listOf("राम की किताब।", "राम का घर।", "राम के दोस्त।")
        assertEquals(hindi, pieces(hindi.joinToString(" "), hindi))
    }

    @Test
    fun unrelatedText_isSpreadInOrder() {
        val pieces = pieces((1..40).joinToString(" ") { "new$it" }, List(4) { u -> List(10) { "old$u-$it" }.joinToString(" ") })
        assertEquals(listOf("new1", "new11", "new21", "new31"), pieces.map { it.substringBefore(" ") })
    }

    @Test
    fun blankUnitsAndNoUnits_areAllowed() {
        assertEquals(listOf("", "Hello there."), pieces("Hello there.", listOf("  ", "Hello there.")).let { listOf(it[0], it[1]) })
        assertEquals(listOf(0), TextAligner.cuts("", emptyList()).toList().distinct())
    }

    @Test
    fun threeHourTranscriptWithManyEdits_isFast() {
        val random = Random(7)
        val words = List(2_000) { "word$it" }
        val long = List(3_000) { List(10) { words.random(random) }.joinToString(" ") + "." }
        val edited = long.map { if (random.nextInt(4) == 0) it.replace("word1", "changed") else it }
        val started = System.nanoTime()
        val pieces = pieces(edited.joinToString(" "), long)
        val millis = (System.nanoTime() - started) / 1_000_000

        val exact = pieces.zip(edited).count { (a, b) -> a == b }
        assertTrue("only $exact of 3000 exact", exact > 2_700)
        assertTrue("took $millis ms", millis < 3_000)
    }
}
