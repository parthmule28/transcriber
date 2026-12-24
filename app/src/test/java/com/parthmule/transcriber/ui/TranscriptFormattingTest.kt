package com.parthmule.transcriber.ui

import com.parthmule.transcriber.storage.InMemoryTranscriptStore
import com.parthmule.transcriber.storage.JobStatus
import com.parthmule.transcriber.storage.TranscriptEntity
import com.parthmule.transcriber.storage.TranscriptSummary
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TranscriptFormattingTest {

    @Test
    fun retryLabel_onlyPromisesToResumeWhenPartsAreKept() {
        fun label(status: JobStatus, done: Int, total: Int, live: Boolean = false) =
            retryLabel(status.name, done, total, hasLiveSegments = live)

        assertEquals("Transcribe now", label(JobStatus.RECORDED, 0, 0))
        assertEquals("Resume (2/5 done)", label(JobStatus.PARTIAL, 2, 5))
        assertEquals("Retry Transcription", label(JobStatus.FAILED, 0, 5))
        assertEquals("Transcribe full recording", label(JobStatus.PARTIAL, 40, 50, live = true))
        assertEquals("Transcribe full recording", label(JobStatus.CANCELLED, 40, 50, live = true))
    }

    @Test
    fun canTranscribeFromScratch_coversFinishedAndInterruptedJobsWithSavedParts() {
        assertTrue(canTranscribeFromScratch(JobStatus.COMPLETED.name, completedChunks = 2))
        for (status in listOf(JobStatus.PARTIAL, JobStatus.CANCELLED, JobStatus.FAILED)) {
            assertTrue("$status", canTranscribeFromScratch(status.name, completedChunks = 1))
            assertFalse("$status", canTranscribeFromScratch(status.name, completedChunks = 0))
        }
        assertFalse(canTranscribeFromScratch(JobStatus.RUNNING.name, completedChunks = 1))
        assertFalse(canTranscribeFromScratch(JobStatus.RECORDED.name, completedChunks = 0))
    }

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

    @Test
    fun findParagraphSearchHits_flattensMatchesAcrossParagraphsInOrder() {
        val paragraphs = listOf(
            "Opening notes from Monday.",
            "Nothing relevant here.",
            "Follow up with Mom about Monday plans and monday groceries.",
        )
        assertTrue(findParagraphSearchHits(paragraphs, "   ").isEmpty())

        val hits = findParagraphSearchHits(paragraphs, "monday")
        assertEquals(
            listOf(
                ParagraphSearchHit(0, 19..24),
                ParagraphSearchHit(2, 25..30),
                ParagraphSearchHit(2, 42..47),
            ),
            hits,
        )
    }

    @Test
    fun storeSearchAndRename_matchesFullTextBeyondPreviewAndUpdatesTitle() = runTest {
        val store = InMemoryTranscriptStore()
        val deepText = "Intro ".repeat(60) + "uniqueKeywordDeepInside"
        assertTrue(deepText.length > 200)

        store.upsertTranscript(
            TranscriptEntity(
                id = "job-1",
                title = "Recording 001",
                cachedAudioPath = null,
                durationSeconds = 120.0,
                modelId = "openai/whisper-large-v3-turbo",
                status = JobStatus.COMPLETED.name,
                completedChunks = 1,
                totalChunks = 1,
                transcriptText = deepText,
                totalCost = 0.001,
                errorMessage = null,
                createdAtMillis = 1_000L,
                updatedAtMillis = 1_000L,
            ),
        )

        val deepMatches = store.searchSummaries("uniquekeyworddeepinside").first()
        assertEquals(1, deepMatches.size)
        assertEquals("job-1", deepMatches.first().id)

        store.renameTranscript("job-1", "  Mom Sunday Call  ", updatedAtMillis = 2_000L)
        val renamed = store.getTranscript("job-1")!!
        assertEquals("Mom Sunday Call", renamed.title)
        assertEquals(2_000L, renamed.updatedAtMillis)

        val titleMatches = store.searchSummaries("Sunday").first()
        assertEquals(listOf("Mom Sunday Call"), titleMatches.map { it.title })
    }

    @Test
    fun batchDeleteAndShare_removesSelectedAudioPathsAndFormatsNonBlankText() = runTest {
        val store = InMemoryTranscriptStore()
        val first = TranscriptEntity(
            id = "a", title = "First Call", cachedAudioPath = "/tmp/a.m4a",
            durationSeconds = 60.0, modelId = "openai/whisper-large-v3-turbo",
            status = JobStatus.COMPLETED.name, completedChunks = 1, totalChunks = 1,
            transcriptText = "Hello from call one.", totalCost = 0.001, errorMessage = null,
            createdAtMillis = 1_000L, updatedAtMillis = 1_000L,
        )
        val second = first.copy(
            id = "b", title = "Empty Note", cachedAudioPath = "/tmp/b.m4a",
            status = JobStatus.RECORDED.name, transcriptText = "   ", createdAtMillis = 2_000L,
        )
        val third = first.copy(
            id = "c", title = "Second Call", cachedAudioPath = null,
            transcriptText = "Hello from call two.", createdAtMillis = 3_000L,
        )
        store.upsertTranscript(first)
        store.upsertTranscript(second)
        store.upsertTranscript(third)

        val fetched = store.getTranscriptsByIds(listOf("a", "b", "c"))
        assertEquals(
            "Second Call\n\nHello from call two.\n\n---\n\nFirst Call\n\nHello from call one.",
            formatBatchShareText(fetched),
        )

        val deletedPaths = store.deleteTranscripts(listOf("a", "b"))
        assertEquals(listOf("/tmp/a.m4a", "/tmp/b.m4a"), deletedPaths)
        assertEquals(listOf("c"), store.observeSummaries().first().map { it.id })
    }

    @Test
    fun paragraphOffset_findsDisplayedParagraphInOriginalText() {
        val text = "Yes.\n\nYes.\n" + "This sentence is repeated many times over. ".repeat(60).trim() + "\nThe end."
        val paragraphs = splitIntoDisplayParagraphs(text)
        assertTrue(paragraphs.size > 5)

        paragraphs.forEachIndexed { index, paragraph ->
            assertTrue("$index", text.startsWith(paragraph, paragraphOffset(text, paragraphs, index)))
        }
        val offsets = paragraphs.indices.map { paragraphOffset(text, paragraphs, it) }
        assertEquals("each paragraph has its own place", offsets.distinct().sorted(), offsets)
        assertEquals(0, paragraphOffset(text, paragraphs, -1))
        assertEquals(offsets.last(), paragraphOffset(text, paragraphs, 999))
        assertEquals(0, paragraphOffset("", emptyList(), 0))
    }

    @Test
    fun visibleTranscripts_hidesActiveAndPendingDeleteRows() {
        fun row(id: String) = TranscriptSummary(id, id, 1.0, "m", JobStatus.RUNNING.name, 0, 0, "", null, 1L, 1L)
        val rows = listOf("job", "live", "deleting", "done").map(::row)

        fun visible(job: String?, recording: String?, deleting: Set<String>) =
            visibleTranscripts(rows, job, recording, deleting).map { it.id }

        assertEquals(listOf("done"), visible("job", "live", setOf("deleting")))
        assertEquals(listOf("job", "live", "deleting", "done"), visible(null, null, emptySet()))
    }

    @Test
    fun formatCost_neverShowsARealCostAsZero() {
        assertEquals("$0.0004", formatCost(0.0004))
        assertEquals("under $0.0001", formatCost(0.00002))
        assertEquals("$0.0000", formatCost(0.0))
        assertEquals("$0.12", formatCost(0.12))
    }

    @Test
    fun fileSizes_areShownInMegabytes() {
        assertEquals("under 0.1 MB", formatMegabytes(20_000))
        assertEquals("0.1 MB", formatMegabytes(100_000))
        assertEquals("4.3 MB", formatMegabytes(4_260_000))
        assertEquals("173 MB", formatMegabytes(172_800_000))
        assertEquals("1382 MB", formatMegabytes(1_382_400_000))
    }

    @Test
    fun speakerChoice_isOfferedOnlyWhileNothingIsTranscribed() {
        assertTrue(canChooseSpeakersOnRetry(completedChunks = 0, hasLiveSegments = false))
        assertFalse("finished parts keep their kind", canChooseSpeakersOnRetry(completedChunks = 1, hasLiveSegments = false))
        assertFalse("asked in the dialog", canChooseSpeakersOnRetry(completedChunks = 0, hasLiveSegments = true))
    }
}
