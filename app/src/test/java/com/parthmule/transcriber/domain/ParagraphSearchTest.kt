package com.parthmule.transcriber.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ParagraphSearchTest {
    private val filler = List(30) { "We talked about the weather and the road for a while." }

    @Test
    fun rareWords_outrankCommonOnes() {
        val paragraphs = filler + "The budget is nine lakh." + filler + "The road budget and the weather."
        assertEquals(listOf(30, 61), ParagraphSearch.rank(paragraphs, "What about the BUDGET?").take(2).sorted())
        assertEquals(30, ParagraphSearch.rank(paragraphs, "nine lakh budget").first())
    }

    @Test
    fun noSharedWords_matchNothing() {
        assertEquals(emptyList<Int>(), ParagraphSearch.rank(filler, "zebra"))
        assertEquals(emptyList<Int>(), ParagraphSearch.rank(filler, " ?! "))
        assertEquals(emptyList<Int>(), ParagraphSearch.rank(emptyList(), "road"))
    }

    @Test
    fun wordsFoundEverywhere_doNotCount() {
        assertEquals(emptyList<Int>(), ParagraphSearch.rank(filler, "the weather"))
        assertEquals(listOf(30), ParagraphSearch.rank(filler + "The passport.", "the passport"))
    }

    @Test
    fun hindiAndJapanese_areSearchable() {
        val hindi = listOf("हम घर गए।", "राम की किताब मेज़ पर है।", "फिर खाना खाया।")
        assertEquals(1, ParagraphSearch.rank(hindi, "किताब कहाँ है?").first())
        val japanese = listOf("今日は天気がいい。", "公園に行きました。", "犬が走っていた。")
        assertEquals(1, ParagraphSearch.rank(japanese, "公園はどこ").first())
    }

    @Test
    fun selection_takesNeighboursWithinTheBudgetInOrder() {
        val sizes = IntArray(20) { 10 }
        assertEquals(listOf(4, 5, 6), ParagraphSearch.select(sizes, ranked = listOf(5), budget = 30, spreadShare = 0.0))
        assertEquals(listOf(0, 1, 18, 19), ParagraphSearch.select(sizes, listOf(19, 0), budget = 40, spreadShare = 0.0))
    }

    @Test
    fun leftoverBudget_isSpreadOverTheWholeText() {
        val chosen = ParagraphSearch.select(IntArray(100) { 10 }, ranked = emptyList(), budget = 200, spreadShare = 0.3)
        assertEquals(20, chosen.size)
        assertEquals(chosen.sorted(), chosen)
        for (quarter in 0..3) assertTrue("$chosen", chosen.count { it / 25 == quarter } in 4..6)
    }

    @Test
    fun everythingIsTaken_whenItFits() {
        assertEquals((0..99).toList(), ParagraphSearch.select(IntArray(100) { 10 }, listOf(3), budget = 1_000, spreadShare = 0.3))
        assertEquals(listOf(1), ParagraphSearch.select(intArrayOf(50, 5, 50), listOf(0), budget = 10, spreadShare = 0.3))
    }

    @Test
    fun manyMatches_leaveRoomForTheRest() {
        val chosen = ParagraphSearch.select(IntArray(100) { 10 }, ranked = (0..49).toList(), budget = 400, spreadShare = 0.3)
        assertEquals(40, chosen.size)
        assertTrue("$chosen", chosen.count { it >= 50 } >= 5)
    }

    @Test
    fun topicOfTheRecording_isStillSearched() {
        val paragraphs = List(100) { if (it % 3 == 0) "They discussed the budget again." else "They discussed the weather again." }
        val ranked = ParagraphSearch.rank(paragraphs, "What did they say about the budget?")
        assertEquals((0..99 step 3).toList(), ranked.sorted())
    }

    @Test
    fun japaneseNextToDigitsOrLatin_isSearchable() {
        val japanese = listOf("天気がいい。", "2024年の売上は三億円でした", "Zoomの会議は金曜日です", "犬がいた。", "終わり。")
        assertEquals(1, ParagraphSearch.rank(japanese, "売上はいくら").first())
        assertEquals(2, ParagraphSearch.rank(japanese, "会議はいつ").first())
        assertEquals(2, ParagraphSearch.rank(japanese, "zoom").first())
    }

    @Test
    fun differentEncodingsOfTheSameLetters_match() {
        val composed = "\u095C"
        val decomposed = "\u0921\u093C"
        assertEquals(listOf(0), ParagraphSearch.rank(listOf("ब${composed}ा घर", "छोटा"), "ब${decomposed}ा"))
    }
}
