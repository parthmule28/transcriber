package com.parthmule.transcriber.domain

import com.parthmule.transcriber.storage.JobStatus
import com.parthmule.transcriber.storage.TranscriptEntity
import java.util.Locale
import java.util.TimeZone
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TranscriptExporterTest {

    private fun transcript(
        text: String,
        durationSeconds: Double = 560.0,
        totalChunks: Int = 2,
        title: String = "Call with Mom",
    ) = TranscriptEntity(
        id = "job-1",
        title = title,
        cachedAudioPath = null,
        durationSeconds = durationSeconds,
        modelId = "openai/whisper-large-v3-turbo",
        status = JobStatus.COMPLETED.name,
        completedChunks = totalChunks,
        totalChunks = totalChunks,
        transcriptText = text,
        totalCost = 0.01,
        errorMessage = null,
        createdAtMillis = 1_798_016_400_000L, // 2026-12-23T09:00:00Z
        updatedAtMillis = 1_798_016_400_000L,
    )

    private fun exportSrt(chunks: Map<Int, String>, durationSeconds: Double, totalChunks: Int = chunks.size) =
        TranscriptExporter.toSrt(
            transcript(TranscriptAssembler.assemble(chunks), durationSeconds, totalChunks),
            chunks,
        )

    private data class Cue(val number: Int, val start: Long, val end: Long, val text: String)

    private fun parse(srt: String): List<Cue> = srt.trim().split("\n\n").map { block ->
        val lines = block.lines()
        assertEquals("cue has number, time and one text line: $block", 3, lines.size)
        val (start, end) = lines[1].split(" --> ").map(::millis)
        Cue(lines[0].toInt(), start, end, lines[2])
    }

    private fun millis(stamp: String): Long {
        val match = Regex("(\\d{2,}):([0-5]\\d):([0-5]\\d),(\\d{3})").matchEntire(stamp)
            ?: throw AssertionError("bad timestamp '$stamp'")
        val (h, m, s, ms) = match.destructured
        return ((h.toLong() * 60 + m.toLong()) * 60 + s.toLong()) * 1000 + ms.toLong()
    }

    private fun assertWellTimed(cues: List<Cue>, durationSeconds: Double) {
        assertEquals((1..cues.size).toList(), cues.map { it.number })
        assertEquals(0L, cues.first().start)
        assertEquals((durationSeconds * 1000).toLong(), cues.last().end)
        for (cue in cues) assertTrue("$cue", cue.start < cue.end)
        cues.zipWithNext { a, b -> assertEquals(a.end, b.start) }
    }

    @Test
    fun plainText_isTheTranscriptExactly() {
        assertEquals("First line.\n\nSecond line.\n", TranscriptExporter.toPlainText(transcript(" First line.\n\nSecond line. ")))
        assertEquals("", TranscriptExporter.toPlainText(transcript("  ")))
    }

    @Test
    fun markdown_hasTitleMetadataAndParagraphs() {
        assertEquals(
            """
            # Call with Mom

            Dec 23, 2026 · 9:20 · Whisper Large V3 Turbo

            First paragraph.

            Second paragraph.

            """.trimIndent(),
            TranscriptExporter.toMarkdown(
                transcript("First paragraph.\nSecond paragraph."),
                locale = Locale.US,
                timeZone = TimeZone.getTimeZone("UTC"),
            ),
        )
    }

    @Test
    fun markdown_includesTheSummaryWhenThereIsOne() {
        val summarized = transcript("First paragraph.").copy(
            summaryText = "They planned a trip.",
            actionItemsJson = """{"key_points":["Goa","In May"],"action_items":["Book flights"]}""",
        )
        fun export(entity: TranscriptEntity) =
            TranscriptExporter.toMarkdown(entity, Locale.US, TimeZone.getTimeZone("UTC"))

        assertEquals(
            """
            # Call with Mom

            Dec 23, 2026 · 9:20 · Whisper Large V3 Turbo

            ## Summary

            They planned a trip.

            ### Key points

            - Goa
            - In May

            ### Action items

            - Book flights

            ## Transcript

            First paragraph.

            """.trimIndent(),
            export(summarized),
        )
        val overviewOnly = export(summarized.copy(actionItemsJson = null))
        assertFalse(overviewOnly, "###" in overviewOnly)
    }

    @Test
    fun summaryText_isReadableInAChat() {
        val summary = TranscriptSummaryContent("Trip", "They planned a trip.", listOf("Goa", "In May"), listOf("Book flights"))
        assertEquals(
            "They planned a trip.\n\nKey points\n• Goa\n• In May\n\nAction items\n• Book flights",
            TranscriptExporter.summaryToText(summary),
        )
        assertEquals("Only this.", TranscriptExporter.summaryToText(TranscriptSummaryContent(null, "Only this.", emptyList(), emptyList())))
    }

    @Test
    fun markdown_omitsUnknownDuration() {
        val markdown = TranscriptExporter.toMarkdown(
            transcript("Text.", durationSeconds = 0.0),
            locale = Locale.US,
            timeZone = TimeZone.getTimeZone("UTC"),
        )
        assertTrue(markdown, markdown.contains("\nDec 23, 2026 · Whisper Large V3 Turbo\n"))
    }

    @Test
    fun srtTimestamp_handlesBoundaries() {
        assertEquals("00:00:00,000", TranscriptExporter.formatSrtTimestamp(0.0))
        assertEquals("00:00:59,999", TranscriptExporter.formatSrtTimestamp(59.999))
        assertEquals("00:01:00,000", TranscriptExporter.formatSrtTimestamp(59.9996))
        assertEquals("01:00:00,000", TranscriptExporter.formatSrtTimestamp(3600.0))
        assertEquals("03:25:45,678", TranscriptExporter.formatSrtTimestamp(12_345.678))
        assertEquals("00:00:00,000", TranscriptExporter.formatSrtTimestamp(-1.0))
    }

    @Test
    fun srt_singleChunkCoversWholeRecording() {
        assertEquals(
            "1\n00:00:00,000 --> 00:01:05,500\nHello Mom.\n",
            exportSrt(mapOf(0 to "Hello Mom."), durationSeconds = 65.5),
        )
    }

    @Test
    fun srt_multipleChunksUsePlannedStartsWithoutRepeatingOverlap() {
        assertEquals(
            """
            1
            00:00:00,000 --> 00:04:58,000
            We left early yesterday morning,

            2
            00:04:58,000 --> 00:09:20,000
            we visited Mom.

            """.trimIndent(),
            exportSrt(
                mapOf(0 to "We left early yesterday morning.", 1 to "Yesterday morning, we visited Mom."),
                durationSeconds = 560.0,
            ),
        )
    }

    @Test
    fun srt_longRecordingsStayInRange() {
        for (duration in listOf(3600.0, 10_800.0)) {
            val plan = ChunkPlanner.plan(duration)
            val cues = parse(exportSrt(plan.associate { it.index to "Unique${it.index} words number${it.index}." }, duration))

            assertEquals(plan.map { (it.startSeconds * 1000).toLong() }, cues.map { it.start })
            assertEquals(plan.map { "Unique${it.index} words number${it.index}." }, cues.map { it.text })
            assertWellTimed(cues, duration)
        }
    }

    @Test
    fun srt_missingPartLeavesAGapInsteadOfShiftingLaterParts() {
        val cues = parse(exportSrt(mapOf(0 to "Start here.", 2 to "End here."), durationSeconds = 800.0, totalChunks = 3))

        assertEquals(listOf(0L to 298_000L, 596_000L to 800_000L), cues.map { it.start to it.end })
        assertEquals(listOf("Start here.", "End here."), cues.map { it.text })
    }

    @Test
    fun srt_liveSegmentsAreSpreadOverTheRecording() {
        val chunks = (0 until 30).associateWith { "Live$it segment spoken$it." }
        val cues = parse(exportSrt(chunks, durationSeconds = 450.0))

        assertEquals(chunks.values.toList(), cues.map { it.text })
        assertWellTimed(cues, 450.0)
        assertTrue("longest ${cues.maxOf { it.end - it.start }}", cues.all { it.end - it.start < 30_000L })
    }

    @Test
    fun srt_usesEditedTextInOrderWithoutLosingWords() {
        val chunks = mapOf(
            0 to "The quick brown fox jumps over the lazy dog today.",
            1 to "Another sentence follows with several more words inside.",
        )
        val edited = "The quick red fox jumps over the lazy cat today.\n\nAnother sentence followed, with several more words inside it."

        val srt = TranscriptExporter.toSrt(transcript(edited), chunks)
        val cues = parse(srt)

        assertEquals(2, cues.size)
        assertEquals(edited.split(Regex("\\s+")), cues.flatMap { it.text.split(" ") })
        assertFalse(srt.contains("brown"))
        assertWellTimed(cues, 560.0)
    }

    @Test
    fun srt_splitsEditedTextWrittenWithoutSpaces() {
        val first = "これは最初の部分です。".repeat(20)
        val second = "これは二番目の部分です。".repeat(20)

        val cues = parse(TranscriptExporter.toSrt(transcript(first + second), mapOf(0 to first, 1 to second)))

        assertEquals(2, cues.size)
        assertEquals(first + second, cues.joinToString("") { it.text })
    }

    @Test
    fun srt_withoutChunksOrTextIsStillValid() {
        assertEquals(
            "1\n00:00:00,000 --> 00:09:20,000\nTyped by hand.\n",
            TranscriptExporter.toSrt(transcript("Typed by hand."), emptyMap()),
        )
        assertEquals("", TranscriptExporter.toSrt(transcript("  "), mapOf(0 to "")))
    }

    @Test
    fun srt_unknownDurationStillHasPositiveLength() {
        val cues = parse(TranscriptExporter.toSrt(transcript("Some text.", durationSeconds = 0.0), mapOf(0 to "Some text.")))
        assertTrue(cues.single().start < cues.single().end)
    }

    private val timed = listOf(
        TranscriptSegmentData(0.0, 1.5, "Hello Mom."),
        TranscriptSegmentData(1.5, 2.0, "How are you?"),
        TranscriptSegmentData(2.0, 3.25, "Bye."),
    )

    @Test
    fun srt_usesTheTimesOfSegments() {
        assertEquals(
            """
            1
            00:00:00,000 --> 00:00:01,500
            Hello Mom.

            2
            00:00:01,500 --> 00:00:02,000
            How are you?

            3
            00:00:02,000 --> 00:00:03,250
            Bye.

            """.trimIndent(),
            TranscriptExporter.toSrt(transcript("Hello Mom. How are you?\nBye."), mapOf(0 to "ignored"), timed),
        )
    }

    @Test
    fun srt_withSegments_keepsEdits() {
        val cues = parse(TranscriptExporter.toSrt(transcript("Hello Mum! Bye. See you."), emptyMap(), timed))

        assertEquals(listOf("Hello Mum!", "Bye. See you."), cues.map { it.text })
        assertEquals(listOf(0L to 1500L, 2000L to 3250L), cues.map { it.start to it.end })
    }

    @Test
    fun srt_segmentsThatOverlap_areShownOneAfterAnother() {
        val overlapping = listOf(TranscriptSegmentData(0.0, 4.0, "Hello."), TranscriptSegmentData(3.0, 5.0, "Hi."))
        val cues = parse(TranscriptExporter.toSrt(transcript("Hello. Hi."), emptyMap(), overlapping))
        assertEquals(listOf(0L to 3000L, 3000L to 5000L), cues.map { it.start to it.end })
    }

    @Test
    fun fileName_keepsReadableTitlesAndRemovesUnsafeCharacters() {
        assertEquals("Call with Mom.txt", TranscriptExporter.fileName("Call with Mom", "txt"))
        assertEquals("Call with Mom.md", TranscriptExporter.fileName("Call with Mom.m4a", "md"))
        assertEquals("Budget 3.5 review.srt", TranscriptExporter.fileName("Budget 3.5 review", "srt"))
        assertEquals("माँ से बात.srt", TranscriptExporter.fileName("माँ से बात", "srt"))
        assertEquals("a_b_c_d.txt", TranscriptExporter.fileName("a/b\\c:d", "txt"))
        assertEquals("_etc_passwd.txt", TranscriptExporter.fileName("../etc/passwd", "txt"))
        for (empty in listOf("", "   ", "..", ".")) {
            assertEquals("transcript.txt", TranscriptExporter.fileName(empty, "txt"))
        }
    }

    @Test
    fun fileName_fitsFileSystemLimit() {
        for (unit in listOf("a", "म", "😀")) {
            val name = TranscriptExporter.fileName(unit.repeat(300), "txt")
            assertTrue("$unit: ${name.toByteArray().size}", name.toByteArray().size <= 255)
            assertFalse("split emoji", name.contains('\uFFFD') || String(name.toByteArray()) != name)
        }
    }

    private val hourPlan = ChunkPlanner.plan(3600.0)

    /** Evenly long parts with distinct words, like real speech. */
    private val hourChunks = hourPlan.associate { chunk ->
        chunk.index to (0 until 60).joinToString(" ") { "c${chunk.index}w$it" } + "."
    }

    private fun exportEditedHour(edit: (String) -> String): List<Cue> = parse(
        TranscriptExporter.toSrt(
            transcript(edit(TranscriptAssembler.assemble(hourChunks)), 3600.0, hourPlan.size),
            hourChunks,
        ),
    )

    private fun cuesFor(indices: Iterable<Int>) =
        indices.map { (hourPlan[it].startSeconds * 1000).toLong() to hourChunks.getValue(it) }

    @Test
    fun srt_deletedIntroDoesNotShiftLaterCues() {
        val cues = exportEditedHour { it.removePrefix(hourChunks.getValue(0)) }
        assertEquals(cuesFor(1..hourPlan.lastIndex), cues.map { it.start to it.text })
    }

    @Test
    fun srt_longInsertionStaysInItsOwnCue() {
        val note = (0 until 300).joinToString(" ") { "note$it" }
        val cues = exportEditedHour { it.replace("c2w30", "c2w30 $note") }

        assertEquals(cuesFor(3..hourPlan.lastIndex), cues.drop(3).map { it.start to it.text })
        assertEquals(cuesFor(0..1), cues.take(2).map { it.start to it.text })
        assertTrue(cues[2].text.contains("note299"))
    }

    @Test
    fun srt_findsCueWhenItsOpeningWordsWereEdited() {
        val cues = exportEditedHour {
            it.removePrefix(hourChunks.getValue(0)).replace("c5w0 c5w1", "Corrected opening")
        }
        assertEquals(cuesFor(6..hourPlan.lastIndex), cues.drop(5).map { it.start to it.text })
        assertTrue(cues[4].text, cues[4].text.startsWith("Corrected opening c5w2"))
    }

    @Test
    fun srt_repeatedPhrasesAndRewritesStillProduceOrderedCues() {
        val chunks = hourPlan.associate { it.index to "Thank you very much. ".repeat(20).trim() }
        val text = TranscriptAssembler.assemble(chunks)
        for (edited in listOf(text.replaceFirst("Thank", "Bless"), "A completely new text. ".repeat(80).trim())) {
            val cues = parse(TranscriptExporter.toSrt(transcript(edited, 3600.0, hourPlan.size), chunks))
            assertEquals(edited, cues.joinToString(" ") { it.text })
            for (cue in cues) assertTrue("$cue", cue.start < cue.end)
        }
    }

    @Test
    fun srt_anyEditKeepsAllWordsInOrderedInRangeCues() {
        val random = Random(14)
        val vocabulary = listOf("yes", "okay", "नमस्ते", "これはテストです", "😀", "well,", "a", "thank you very much.")
        repeat(500) { round ->
            val live = round % 2 == 0
            val duration = if (live) 600.0 else 1500.0
            val count = if (live) random.nextInt(1, 40) else ChunkPlanner.plan(duration).size
            val chunks = (0 until count).associateWith {
                List(random.nextInt(0, 40)) { vocabulary.random(random) }.joinToString(" ")
            }
            val words = TranscriptAssembler.assemble(chunks).split(" ").toMutableList()
            repeat(random.nextInt(0, 6)) {
                val from = random.nextInt(0, words.size + 1)
                val to = random.nextInt(from, words.size + 1)
                if (random.nextBoolean()) words.subList(from, to).clear() else words.add(from, "inserted text")
            }
            val edited = words.joinToString(" ").trim()
            if (edited.isEmpty()) return@repeat

            val cues = parse(TranscriptExporter.toSrt(transcript(edited, duration, count), chunks))

            assertEquals("round $round", edited.filterNot { it == ' ' }, cues.joinToString("") { it.text }.filterNot { it == ' ' })
            assertTrue("round $round", cues.all { it.start < it.end && it.end <= duration * 1000 })
            cues.zipWithNext { a, b -> assertTrue("round $round: $a $b", a.end <= b.start) }
        }
    }
}
