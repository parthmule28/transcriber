package com.parthmule.transcriber.storage

import com.parthmule.transcriber.domain.TranscriptSegmentData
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

    @Test
    fun segments_areReplacedInOrderAndDeletedWithPartsOrTranscript() = runTest {
        val store = InMemoryTranscriptStore()
        store.upsertTranscript(entity("job-1", createdAt = 1000L))
        val first = TranscriptSegmentData(0.0, 1.0, "Hello.", "0")
        val second = TranscriptSegmentData(1.0, 2.0, "Hi.", null)
        store.replaceSegments("job-1", listOf(second))
        store.replaceSegments("job-1", listOf(first, second))
        assertEquals(listOf(first, second), store.getSegments("job-1"))
        assertEquals(listOf(first, second), store.observeSegments("job-1").first())
        assertTrue(store.getSegments("job-2").isEmpty())

        store.deleteChunks("job-1")
        assertTrue(store.getSegments("job-1").isEmpty())

        store.replaceSegments("job-1", listOf(first))
        store.deleteTranscript("job-1")
        assertTrue(store.getSegments("job-1").isEmpty())
    }

    @Test
    fun saveSpeakerNames_changesNothingElse() = runTest {
        val store = InMemoryTranscriptStore()
        val original = entity("job-1", createdAt = 1000L, text = "Hello.")
        store.upsertTranscript(original)
        store.saveSpeakerNames("job-1", """{"0":"Asha"}""")
        assertEquals(original.copy(speakerNamesJson = """{"0":"Asha"}"""), store.getTranscript("job-1"))
        store.saveSpeakerNames("job-1", null)
        assertEquals(original, store.getTranscript("job-1"))
    }

    @Test
    fun chat_isKeptInOrderAndClearedWithItsMemory() = runTest {
        val store = InMemoryTranscriptStore()
        val original = entity("job-1", createdAt = 1000L, text = "Hello.")
        store.upsertTranscript(original)
        fun message(role: String, content: String, cost: Double? = null) =
            TranscriptChatMessageEntity(jobId = "job-1", role = role, content = content, cost = cost, createdAtMillis = 5L)

        store.insertChatMessages(listOf(message("user", "Who?"), message("assistant", "Asha.", 0.001)))
        store.insertChatMessages(listOf(message("user", "When?")))

        val saved = store.getChatMessages("job-1")
        assertEquals(listOf("Who?", "Asha.", "When?"), saved.map { it.content })
        assertEquals(saved.map { it.id }, saved.map { it.id }.distinct().sorted())
        assertTrue(saved.all { it.id > 0 })
        assertEquals(saved, store.observeChatMessages("job-1").first())
        assertTrue(store.getChatMessages("job-2").isEmpty())

        store.updateChatMemory("job-1", "They asked who.", saved[1].id)
        assertEquals(
            original.copy(chatMemorySummary = "They asked who.", chatMemoryUpToMessageId = saved[1].id),
            store.getTranscript("job-1"),
        )

        store.clearChat("job-1")
        assertTrue(store.getChatMessages("job-1").isEmpty())
        assertEquals(original, store.getTranscript("job-1"))
    }
}
