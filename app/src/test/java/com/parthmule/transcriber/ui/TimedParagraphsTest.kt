package com.parthmule.transcriber.ui

import com.parthmule.transcriber.domain.TranscriptSegmentData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TimedParagraphsTest {
    private fun segments(vararg spoken: Pair<String, String?>) = spoken.mapIndexed { i, (text, speaker) ->
        TranscriptSegmentData(i * 10.0, i * 10.0 + 9, text, speaker)
    }

    private fun words(text: String) = text.split(Regex("\\s+"))

    @Test
    fun withoutSegments_paragraphsAreAsBeforeAndUntimed() {
        val text = "First line.\nSecond line."
        assertEquals(
            splitIntoDisplayParagraphs(text).map { TimedParagraph(it, null, null) },
            buildTimedParagraphs(text, emptyList()),
        )
    }

    @Test
    fun speakerChange_startsAParagraph() {
        assertEquals(
            listOf(
                TimedParagraph("Hello. How are you?", 0.0, "0"),
                TimedParagraph("Fine.", 20.0, "1"),
                TimedParagraph("Good.", 30.0, "0"),
            ),
            buildTimedParagraphs(
                "Hello. How are you? Fine. Good.",
                segments("Hello." to "0", "How are you?" to "0", "Fine." to "1", "Good." to "0"),
            ),
        )
    }

    @Test
    fun longSpeech_breaksAtSentenceEnds() {
        val spoken = List(40) { "This is sentence number $it, spoken" to null }
            .mapIndexed { i, (text, _) -> (if (i % 2 == 1) "$text." else text) to null as String? }
        val text = spoken.joinToString(" ") { it.first }

        val paragraphs = buildTimedParagraphs(text, segments(*spoken.toTypedArray()))

        assertTrue("${paragraphs.size}", paragraphs.size in 3..6)
        assertTrue(paragraphs.all { it.text.endsWith(".") && it.text.length <= 800 })
        assertEquals(paragraphs.map { it.startSeconds }, paragraphs.map { it.startSeconds!! }.sorted())
        assertEquals(words(text), paragraphs.flatMap { words(it.text) })
    }

    @Test
    fun editedText_isShownAtTheRightTimeWithTheUsersLineBreaks() {
        assertEquals(
            listOf(TimedParagraph("Hallo there.", 0.0, null), TimedParagraph("Bye now. Really.", 20.0, null)),
            buildTimedParagraphs("Hallo there.\n\nBye now. Really.", segments("Hello there." to null, "How are you?" to null, "Bye now." to null)),
        )
    }

    @Test
    fun partWithoutTimestamps_showsItsTimeOnlyOnce() {
        val text = List(60) { "Sentence number $it is here." }.joinToString(" ")
        val paragraphs = buildTimedParagraphs(text, listOf(TranscriptSegmentData(300.0, 600.0, text)))

        assertTrue(paragraphs.size > 1)
        assertEquals(300.0, paragraphs.first().startSeconds!!, 0.0)
        assertTrue(paragraphs.drop(1).all { it.startSeconds == null })
        assertEquals(words(text), paragraphs.flatMap { words(it.text) })
    }

    @Test
    fun activeParagraph_isTheLastOneThatHasStarted() {
        val paragraphs = listOf(
            TimedParagraph("a", 5.0, null), TimedParagraph("b", 10.0, null),
            TimedParagraph("c", null, null), TimedParagraph("d", 20.0, null),
        )
        assertEquals(-1, activeParagraphIndex(paragraphs, 1_000))
        assertEquals(0, activeParagraphIndex(paragraphs, 5_000))
        assertEquals("players can report slightly early after a seek", 1, activeParagraphIndex(paragraphs, 9_900))
        assertEquals(1, activeParagraphIndex(paragraphs, 19_000))
        assertEquals(3, activeParagraphIndex(paragraphs, 90_000))
        assertEquals(-1, activeParagraphIndex(emptyList(), 0))
    }

    @Test
    fun timestamps_haveMinutesAndHoursWhenNeeded() {
        assertEquals("00:00", formatTimestamp(0.4))
        assertEquals("05:09", formatTimestamp(309.9))
        assertEquals("1:02:03", formatTimestamp(3723.0))
    }

    @Test
    fun paragraphs_canBeFoundInTheTextForEditing() {
        val text = "Hello there.\n\nHow are you? Fine."
        val paragraphs = buildTimedParagraphs(text, segments("Hello there." to "0", "How are you?" to "0", "Fine." to "1"))
        assertEquals(text.indexOf("Fine"), paragraphOffset(text, paragraphs.map { it.text }, 2))
        assertNull(paragraphs.getOrNull(3))
    }

    @Test
    fun paragraphsFromOneSegment_highlightTheFirst() {
        val paragraphs = buildTimedParagraphs("Hello.\nHow are you?", segments("Hello. How are you?" to null))
        assertEquals(listOf(0.0, 0.0), paragraphs.map { it.startSeconds })
        assertEquals(0, activeParagraphIndex(paragraphs, 1_000))
    }
}
