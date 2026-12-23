package com.parthmule.transcriber.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test

class TranscriptAssemblerTest {

    @Test
    fun assemblesChunksInIndexOrder() {
        val text = TranscriptAssembler.assemble(
            mapOf(
                2 to "third part.",
                0 to "First part,",
                1 to "second part,",
            ),
        )

        assertEquals("First part, second part, third part.", text)
    }

    @Test
    fun deduplicatesOverlappingBoundaryWordsIgnoringCaseAndPunctuation() {
        val text = TranscriptAssembler.assemble(
            mapOf(
                0 to "We will call Mom tomorrow morning.",
                1 to "Tomorrow morning, we can leave at nine.",
            ),
        )

        assertEquals("We will call Mom tomorrow morning, we can leave at nine.", text)
    }

    @Test
    fun doesNotDropNonOverlappingText() {
        val text = TranscriptAssembler.assemble(
            mapOf(
                0 to "Hello world",
                1 to "this is the next sentence",
            ),
        )

        assertEquals("Hello world this is the next sentence", text)
    }

    @Test
    fun skipsBlankChunks() {
        val text = TranscriptAssembler.assemble(
            mapOf(
                0 to "First sentence.",
                1 to "   ",
                2 to "Second sentence.",
            ),
        )

        assertEquals("First sentence. Second sentence.", text)
    }

    @Test
    fun emptyMap_returnsEmptyString() {
        assertEquals("", TranscriptAssembler.assemble(emptyMap()))
    }

    @Test
    fun preservesSentencePeriodWhenNextChunkStartsNewSentence() {
        val text = TranscriptAssembler.assemble(
            mapOf(
                0 to "We finished the call.",
                1 to "The call. Next topic is budget.",
            ),
        )

        assertEquals("We finished the call. Next topic is budget.", text)
    }

    @Test
    fun isEdited_detectsTextThatDiffersFromSavedParts() {
        val parts = mapOf(0 to "We left early yesterday morning.", 1 to "Yesterday morning, we visited Mom.")
        val assembled = TranscriptAssembler.assemble(parts)

        assertFalse(TranscriptAssembler.isEdited(assembled, parts))
        assertFalse(TranscriptAssembler.isEdited("  $assembled\n", parts))
        assertTrue(TranscriptAssembler.isEdited(assembled.replace("Mom", "Mum"), parts))
        assertTrue(TranscriptAssembler.isEdited(assembled.replace(". ", ".\n\n").replace(", ", ",\n"), parts))
    }

    @Test
    fun isEdited_isFalseWhenNothingWouldBeLost() {
        assertFalse(TranscriptAssembler.isEdited("", mapOf(0 to "Saved part.")))
        assertFalse(TranscriptAssembler.isEdited("   ", emptyMap()))
    }
}
