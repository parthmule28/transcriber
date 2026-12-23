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

    private val plan = ChunkPlanner.plan(900.0)

    private fun segment(start: Double, end: Double, text: String, speaker: String? = null) =
        TranscriptSegmentData(start, end, text, speaker)

    private fun part(index: Int, vararg segments: TranscriptSegmentData, text: String = "") =
        ChunkSegmentsInput(plan[index], text, segments.toList())

    @Test
    fun segments_areOffsetByTheStartOfTheirPart() {
        assertEquals(
            listOf(
                segment(1.0, 4.0, "First.", "0"),
                segment(303.0, 306.5, "Second.", "1"),
                segment(601.0, 602.0, "Third."),
            ),
            TranscriptAssembler.assembleSegments(
                listOf(
                    part(2, segment(5.0, 6.0, "Third.")),
                    part(0, segment(1.0, 4.0, " First. ", "0")),
                    part(1, segment(5.0, 8.5, "Second.", "1")),
                ),
            ),
        )
    }

    @Test
    fun segmentsRepeatedInTheOverlap_areDropped() {
        assertEquals(
            listOf(segment(290.0, 300.0, "We will call Mom tomorrow morning."), segment(300.5, 303.0, "Then we leave.")),
            TranscriptAssembler.assembleSegments(
                listOf(
                    part(0, segment(290.0, 300.0, "We will call Mom tomorrow morning.")),
                    part(1, segment(0.0, 1.0, "Tomorrow"), segment(1.0, 2.0, "morning."), segment(2.5, 5.0, "Then we leave.")),
                ),
            ),
        )
    }

    @Test
    fun segmentPartlyInTheOverlap_keepsItsNewWords() {
        assertEquals(
            listOf(segment(295.0, 300.0, "Call Mom tomorrow morning."), segment(300.0, 304.0, "we can leave at nine.")),
            TranscriptAssembler.assembleSegments(
                listOf(
                    part(0, segment(295.0, 300.0, "Call Mom tomorrow morning.")),
                    part(1, segment(0.2, 6.0, "Tomorrow morning, we can leave at nine.")),
                ),
            ),
        )
    }

    @Test
    fun repeatedWordsOutsideTheOverlap_areKept() {
        val both = listOf(part(0, segment(290.0, 298.0, "Yes, of course.")), part(1, segment(0.0, 2.0, "Yes, of course.")))
        assertEquals(2, TranscriptAssembler.assembleSegments(both).size)
        val differentWords = listOf(part(0, segment(290.0, 300.0, "Goodbye.")), part(1, segment(0.5, 2.0, "Hello.")))
        assertEquals(listOf("Goodbye.", "Hello."), TranscriptAssembler.assembleSegments(differentWords).map { it.text })
    }

    @Test
    fun partWithoutSegments_becomesOneSegment() {
        assertEquals(
            listOf(segment(0.0, 300.0, "Plain text."), segment(299.0, 300.0, "Timed.").copy(startSeconds = 300.0, endSeconds = 301.0)),
            TranscriptAssembler.assembleSegments(
                listOf(part(0, text = "Plain text."), part(1, segment(2.0, 3.0, "Timed."))),
            ),
        )
        assertEquals(emptyList<TranscriptSegmentData>(), TranscriptAssembler.assembleSegments(listOf(part(0, text = "  "))))
    }

    @Test
    fun nonsenseTimes_areMadeUsable() {
        val fixed = TranscriptAssembler.assembleSegments(
            listOf(part(0, segment(-3.0, 2.0, "A."), segment(5.0, 1.0, "B."), segment(4.0, 900.0, "C."), segment(6.0, 7.0, " "))),
        )
        assertEquals(listOf("A.", "B.", "C."), fixed.map { it.text })
        assertEquals(listOf(0.0, 5.0, 5.0), fixed.map { it.startSeconds })
        assertEquals(listOf(2.0, 5.0, 300.0), fixed.map { it.endSeconds })
    }

    @Test
    fun assemblingStoredSegmentsAgain_changesNothing() {
        val parts = listOf(
            part(0, segment(290.0, 300.0, "Call Mom tomorrow morning.")),
            part(1, segment(0.25, 6.0, "Tomorrow morning, we leave."), segment(6.0, 9.0, "Bye.")),
        )
        for (completed in listOf(parts, parts.take(1), parts.drop(1))) {
            val once = TranscriptAssembler.assembleSegments(completed)
            val stored = TranscriptAssembler.splitByPart(once, completed.map { it.chunk })
            assertEquals(
                once,
                TranscriptAssembler.assembleSegments(stored.map { (chunk, segments) -> ChunkSegmentsInput(chunk, "", segments) }),
            )
        }
    }

    private fun reassemble(saved: List<TranscriptSegmentData>, vararg parts: ChunkSegmentsInput) =
        TranscriptAssembler.splitByPart(saved, parts.map { it.chunk }).map { (chunk, segments) ->
            ChunkSegmentsInput(chunk, parts.first { it.chunk == chunk }.text, segments)
        }.let(TranscriptAssembler::assembleSegments)

    @Test
    fun segmentsOfADiscardedPart_areNotGivenToTheOneBefore() {
        val kept = part(0, segment(5.0, 9.0, "Kept."), text = "Kept.")
        val saved = TranscriptAssembler.assembleSegments(listOf(kept, part(1, segment(150.0, 155.0, "Discarded."))))
        assertEquals(listOf(segment(5.0, 9.0, "Kept.")), reassemble(saved, kept))
    }

    @Test
    fun partWhoseSegmentsWereNeverSaved_isStillNoticed() {
        val first = part(0, segment(5.0, 9.0, "One."), segment(298.5, 300.0, "Two."), text = "One. Two.")
        val unsaved = part(1, text = "Three.")
        assertEquals(
            listOf("One.", "Two.", "Three."),
            reassemble(TranscriptAssembler.assembleSegments(listOf(first)), first, unsaved).map { it.text },
        )
    }

    @Test
    fun blankSegments_countAsNone() {
        assertEquals(
            listOf(segment(0.0, 300.0, "Spoken.")),
            TranscriptAssembler.assembleSegments(listOf(part(0, segment(1.0, 2.0, " "), text = "Spoken."))),
        )
    }
}
