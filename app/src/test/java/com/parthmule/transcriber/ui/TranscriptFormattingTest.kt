package com.parthmule.transcriber.ui

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TranscriptFormattingTest {

    @Test
    fun splitIntoDisplayParagraphs_preservesBlankAndShortInputs() {
        assertTrue(splitIntoDisplayParagraphs("").isEmpty())
        assertTrue(splitIntoDisplayParagraphs("   \n\n  ").isEmpty())
        assertEquals(
            listOf("First paragraph.", "Second paragraph."),
            splitIntoDisplayParagraphs("First paragraph.\n\nSecond paragraph."),
        )
    }

    @Test
    fun splitIntoDisplayParagraphs_splitsLongSingleLineTranscriptWithoutLosingWords() {
        val sentence = "This is a realistic spoken sentence about testing long audio recordings. "
        val fullText = buildString {
            repeat(750) { append(sentence) }
        }.trim()
        assertTrue(fullText.length > 50_000)

        val paragraphs = splitIntoDisplayParagraphs(fullText, targetChars = 550)

        assertTrue("Expected ~90-120 paragraphs, got ${paragraphs.size}", paragraphs.size in 70..130)
        assertTrue(paragraphs.all { it.isNotBlank() && it.endsWith('.') })
        assertEquals(
            countWords(fullText),
            paragraphs.sumOf { countWords(it) },
        )
        assertEquals(
            fullText,
            paragraphs.joinToString(" "),
        )
    }

    @Test
    fun splitIntoDisplayParagraphs_fallsBackToSpacesWhenNoPunctuation() {
        val longRun = List(220) { "word$it" }.joinToString(" ")
        val paragraphs = splitIntoDisplayParagraphs(longRun, targetChars = 200)

        assertTrue(paragraphs.size >= 4)
        assertEquals(longRun, paragraphs.joinToString(" "))
    }

    @Test
    fun formatDuration_handlesMinutesHoursAndNegativeValues() {
        assertEquals("0:00", formatDuration(-5.0))
        assertEquals("0:42", formatDuration(42.8))
        assertEquals("5:03", formatDuration(303.0))
        assertEquals("1:42:22", formatDuration(6142.2))
    }

    @Test
    fun formatCost_usesTwoDecimalsForCentsAndFourBelowOneCent() {
        assertEquals("$0.0000", formatCost(0.0))
        assertEquals("$0.0034", formatCost(0.00339))
        assertEquals("$0.01", formatCost(0.01))
        assertEquals("$0.03", formatCost(0.0336))
    }

    @Test
    fun countWords_handlesBlankWhitespaceAndPunctuation() {
        assertEquals(0, countWords(""))
        assertEquals(0, countWords("   \n\t  "))
        assertEquals(4, countWords("Hello   world,\nfrom Android."))
    }

    @Test
    fun formatRelativeDate_labelsTodayYesterdayAndOlderDates() {
        val now = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 23, 14, 30, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val earlierToday = (now.clone() as Calendar).apply {
            set(Calendar.HOUR_OF_DAY, 8)
        }
        val yesterday = (now.clone() as Calendar).apply {
            add(Calendar.DAY_OF_YEAR, -1)
        }
        val olderSameYear = Calendar.getInstance().apply {
            set(2026, Calendar.OCTOBER, 5, 12, 0, 0)
        }
        val previousYear = Calendar.getInstance().apply {
            set(2025, Calendar.DECEMBER, 31, 12, 0, 0)
        }

        assertEquals("Today", formatRelativeDate(earlierToday.timeInMillis, now.timeInMillis))
        assertEquals("Yesterday", formatRelativeDate(yesterday.timeInMillis, now.timeInMillis))
        assertEquals(
            SimpleDateFormat("MMM d", Locale.getDefault()).format(Date(olderSameYear.timeInMillis)),
            formatRelativeDate(olderSameYear.timeInMillis, now.timeInMillis),
        )
        assertEquals(
            SimpleDateFormat("MMM d, yyyy", Locale.getDefault()).format(Date(previousYear.timeInMillis)),
            formatRelativeDate(previousYear.timeInMillis, now.timeInMillis),
        )
    }

    @Test
    fun findSearchMatchRanges_findsCaseInsensitiveNonOverlappingMatches() {
        assertTrue(findSearchMatchRanges("Hello world", "").isEmpty())
        assertTrue(findSearchMatchRanges("Hello world", "   ").isEmpty())
        assertTrue(findSearchMatchRanges("Hello world", "xyz").isEmpty())

        val ranges = findSearchMatchRanges("Mom called mom about MOM's notes.", "mom")
        assertEquals(listOf(0..2, 11..13, 21..23), ranges)

        val nonOverlapping = findSearchMatchRanges("aaaa", "aa")
        assertEquals(listOf(0..1, 2..3), nonOverlapping)
    }
}
