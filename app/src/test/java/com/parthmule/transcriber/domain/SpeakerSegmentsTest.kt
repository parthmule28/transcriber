package com.parthmule.transcriber.domain

import org.junit.Assert.assertEquals
import org.junit.Test

class SpeakerSegmentsTest {
    private fun words(vararg spoken: Pair<String, String?>): List<TimedWord> = spoken.mapIndexed { index, (text, speaker) ->
        TimedWord(index * 1.0, index + 0.9, text, speaker)
    }

    private fun segment(start: Double, end: Double, text: String, speaker: String? = null) =
        TranscriptSegmentData(start, end, text, speaker)

    @Test
    fun segmentIsSplitWhereTheSpeakerChanges() {
        assertEquals(
            listOf(
                segment(0.0, 1.9, "Hello there.", "0"),
                segment(2.0, 4.9, "Hi, how are", "1"),
                segment(5.0, 5.9, "you?", "1"),
            ),
            SpeakerSegments.build(
                text = "Hello there. Hi, how are you?",
                words = words("Hello" to "0", "there." to "0", "Hi" to "1", "how" to "1", "are" to "1", "you" to "1"),
                segments = listOf(segment(0.0, 5.0, "Hello there. Hi, how are"), segment(5.0, 6.0, "you?")),
            ),
        )
    }

    @Test
    fun segmentsWithTheirOwnSpeakers_areKept() {
        val labelled = listOf(segment(0.0, 1.0, "Hello.", "0"), segment(1.0, 2.0, "Hi.", "1"))
        assertEquals(labelled, SpeakerSegments.build("Hello. Hi.", words("Hello" to "1", "Hi" to "1"), labelled))
    }

    @Test
    fun wordsWithoutSpeakers_changeNothing() {
        val plain = listOf(segment(0.0, 2.0, "Hello. Hi."))
        assertEquals(plain, SpeakerSegments.build("Hello. Hi.", words("Hello" to null, "Hi" to null), plain))
        assertEquals(plain, SpeakerSegments.build("Hello. Hi.", emptyList(), plain))
        assertEquals(emptyList<TranscriptSegmentData>(), SpeakerSegments.build("Hello.", emptyList(), emptyList()))
    }

    @Test
    fun wordsAlone_becomeSentences() {
        val spoken = List(4) { listOf("One" to "0", "two" to "0", "three." to "0") }.flatten().toTypedArray()
        val built = SpeakerSegments.build(List(4) { "One two three." }.joinToString(" "), words(*spoken), emptyList())

        assertEquals(listOf(0.0, 6.0), built.map { it.startSeconds })
        assertEquals("One two three. One two three.", built.first().text)
    }

    @Test
    fun unlabelledWord_staysWithTheSpeakerBefore() {
        val built = SpeakerSegments.build(
            "Well um yes. No.", words("Well" to "0", "um" to null, "yes." to "0", "No." to "1"), emptyList(),
        )
        assertEquals(listOf("Well um yes." to "0", "No." to "1"), built.map { it.text to it.speakerId })
    }
}
