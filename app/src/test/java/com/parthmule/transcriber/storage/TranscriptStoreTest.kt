package com.parthmule.transcriber.storage

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TranscriptStoreTest {

    private fun entity(id: String, createdAt: Long, text: String = "") = TranscriptEntity(
        id = id,
        title = "Recording $id",
        cachedAudioPath = "/tmp/$id.audio",
        durationSeconds = 120.0,
        modelId = "openai/whisper-large-v3-turbo",
        status = JobStatus.RUNNING.name,
        completedChunks = 0,
        totalChunks = 2,
        transcriptText = text,
        totalCost = null,
        errorMessage = null,
        createdAtMillis = createdAt,
        updatedAtMillis = createdAt,
    )

    @Test
    fun observeTranscripts_returnsNewestFirst() = runTest {
        val store = InMemoryTranscriptStore()
        store.upsertTranscript(entity("old", createdAt = 1000L))
        store.upsertTranscript(entity("new", createdAt = 2000L))

        val list = store.observeTranscripts().first()
        assertEquals(listOf("new", "old"), list.map { it.id })
    }

    @Test
    fun chunksAreSavedOrderedByIndexAndDeletedWithParent() = runTest {
        val store = InMemoryTranscriptStore()
        store.upsertTranscript(entity("job-1", createdAt = 1000L))
        store.saveChunk("job-1", 1, "second", 0.002)
        store.saveChunk("job-1", 0, "first", 0.001)

        val saved = store.getCompletedChunks("job-1")
        assertEquals(listOf(0, 1), saved.map { it.chunkIndex })
        assertEquals(listOf("first", "second"), saved.map { it.text })

        store.deleteTranscript("job-1")
        assertNull(store.getTranscript("job-1"))
        assertTrue(store.getCompletedChunks("job-1").isEmpty())
    }

    @Test
    fun updateTranscriptText_changesOnlyTextAndTimestamp() = runTest {
        val store = InMemoryTranscriptStore()
        val original = entity("job-1", createdAt = 1000L, text = "Helo Mom").copy(totalCost = 0.01)
        store.upsertTranscript(original)
        store.saveChunk("job-1", 0, "Helo Mom", 0.01)

        store.updateTranscriptText("job-1", "Hello Mum", updatedAtMillis = 5000L)

        assertEquals(
            original.copy(transcriptText = "Hello Mum", updatedAtMillis = 5000L),
            store.getTranscript("job-1"),
        )
        assertEquals(listOf("Helo Mom"), store.getCompletedChunks("job-1").map { it.text })
    }

    @Test
    fun updateTranscriptText_isUsedBySearch() = runTest {
        val store = InMemoryTranscriptStore()
        store.upsertTranscript(entity("job-1", createdAt = 1000L, text = "misheard"))

        store.updateTranscriptText("job-1", "corrected", updatedAtMillis = 5000L)

        assertEquals(listOf("job-1"), store.searchSummaries("corrected").first().map { it.id })
        assertTrue(store.searchSummaries("misheard").first().isEmpty())
    }

    @Test
    fun updateTranscriptText_doesNotRecreateDeletedTranscript() = runTest {
        val store = InMemoryTranscriptStore()
        store.updateTranscriptText("gone", "text", updatedAtMillis = 5000L)
        assertNull(store.getTranscript("gone"))
    }

    @Test
    fun updateTranscriptText_refusesToBlankATranscript() = runTest {
        val store = InMemoryTranscriptStore()
        store.upsertTranscript(entity("job-1", createdAt = 1000L, text = "Keep me"))

        val error = runCatching { store.updateTranscriptText("job-1", "  ", updatedAtMillis = 5000L) }.exceptionOrNull()

        assertTrue("$error", error is IllegalArgumentException)
        assertEquals("Keep me", store.getTranscript("job-1")!!.transcriptText)
    }

    @Test
    fun saveSummary_addsOnlyTheSummary() = runTest {
        val store = InMemoryTranscriptStore()
        val original = entity("job-1", createdAt = 1000L, text = "Hello Mom").copy(translatedText = "Hi")
        store.upsertTranscript(original)

        assertTrue(store.saveSummary("job-1", "Hello Mom", "A call.", "{}", "Call", "m", 0.001))

        assertEquals(
            original.copy(
                summaryText = "A call.", actionItemsJson = "{}", suggestedTitle = "Call",
                summaryModelId = "m", summaryCost = 0.001,
            ),
            store.getTranscript("job-1"),
        )
    }

    @Test
    fun saveTranslation_addsOnlyTheTranslation() = runTest {
        val store = InMemoryTranscriptStore()
        val original = entity("job-1", createdAt = 1000L, text = "नमस्ते").copy(summaryText = "A call.")
        store.upsertTranscript(original)

        assertTrue(store.saveTranslation("job-1", "नमस्ते", "Hello", "en"))

        assertEquals(
            original.copy(translatedText = "Hello", translatedLanguage = "en"),
            store.getTranscript("job-1"),
        )
    }

    @Test
    fun resultsForReplacedOrDeletedTranscripts_areRefused() = runTest {
        val store = InMemoryTranscriptStore()
        val replaced = entity("job-1", createdAt = 1000L, text = "New words")
        store.upsertTranscript(replaced)

        assertFalse(store.saveSummary("job-1", "Old words", "S", "{}", null, "m", null))
        assertFalse(store.saveTranslation("job-1", "Old words", "T", "en"))
        assertFalse(store.saveSummary("gone", "Old words", "S", "{}", null, "m", null))

        assertEquals(replaced, store.getTranscript("job-1"))
        assertNull(store.getTranscript("gone"))
    }
}
