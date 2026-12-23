package com.parthmule.transcriber.domain

import com.parthmule.transcriber.storage.JobStatus
import com.parthmule.transcriber.storage.TranscriptEntity
import java.util.Locale
import java.util.TimeZone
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

    @Test
    fun srt_prefersSuppliedSegments() {
        val srt = TranscriptExporter.toSrt(
            transcript("ignored"),
            mapOf(0 to "ignored"),
            segments = listOf(
                TimedText(0.0, 1.5, " Hello\nMom. "),
                TimedText(1.5, 2.0, "  "),
                TimedText(2.0, 3.25, "Bye."),
            ),
        )
        assertEquals(
            "1\n00:00:00,000 --> 00:00:01,500\nHello Mom.\n\n2\n00:00:02,000 --> 00:00:03,250\nBye.\n",
            srt,
        )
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
}
