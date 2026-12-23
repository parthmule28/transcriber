package com.parthmule.transcriber.storage

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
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
}
