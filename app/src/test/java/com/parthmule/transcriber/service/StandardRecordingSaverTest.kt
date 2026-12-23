package com.parthmule.transcriber.service

import com.parthmule.transcriber.storage.InMemoryTranscriptStore
import com.parthmule.transcriber.storage.JobStatus
import com.parthmule.transcriber.storage.TranscriptEntity
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StandardRecordingSaverTest {
    private val dir = Files.createTempDirectory("recordings_").toFile()
    private val store = InMemoryTranscriptStore()

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun recording(name: String, content: String = "audio") =
        File(dir, name).apply { writeText(content) }

    private suspend fun save(audio: File, stoppedCleanly: Boolean = true) = saveStandardRecording(
        store = store, id = "rec-1", title = "Recording", modelId = "m", audioFile = audio,
        stoppedCleanly = stoppedCleanly, probeDurationSeconds = { 12.0 }, nowMillis = { 5_000L },
    )

    private suspend fun recover(activeIds: Set<String> = emptySet()) = recoverOrphanedRecordings(
        store = store, recordingsDir = dir, modelId = "m", activeIds = { activeIds },
        probeDurationSeconds = { file -> if (file.readText() == "broken") error("unreadable") else 30.0 },
    )

    @Test
    fun save_addsRecordedRow() = runTest {
        val audio = recording("rec-1.m4a")

        val finished = save(audio)

        val row = store.getTranscript("rec-1")!!
        assertEquals(JobStatus.RECORDED.name, row.status)
        assertEquals(audio.absolutePath, row.cachedAudioPath)
        assertEquals(12.0, row.durationSeconds, 0.0)
        assertEquals(5_000L, row.createdAtMillis)
        assertEquals(FinishedRecording("rec-1", "Recording", audio.absolutePath, 12.0), finished)
    }

    @Test
    fun save_dropsRecordingsWithoutPlayableAudio() = runTest {
        val unfinished = recording("rec-1.m4a")
        assertNull(save(unfinished, stoppedCleanly = false))
        assertFalse(unfinished.exists())
        val empty = recording("rec-1.m4a", content = "")
        assertNull(save(empty))

        assertFalse(empty.exists())
        assertNull(store.getTranscript("rec-1"))
    }

    @Test
    fun recover_listsPlayableRecordingsThatHaveNoRow() = runTest {
        val lost = recording("lost.m4a").apply { setLastModified(1_700_000_000_000L) }

        recover()

        val row = store.getTranscript("lost")!!
        assertEquals(JobStatus.RECORDED.name, row.status)
        assertEquals(lost.absolutePath, row.cachedAudioPath)
        assertEquals(30.0, row.durationSeconds, 0.0)
        assertEquals(1_700_000_000_000L, row.createdAtMillis)
    }

    @Test
    fun recover_leavesEverythingElseAlone() = runTest {
        val known = TranscriptEntity(
            id = "known", title = "Known", cachedAudioPath = null, durationSeconds = 1.0, modelId = "m",
            status = JobStatus.COMPLETED.name, completedChunks = 1, totalChunks = 1, transcriptText = "Hi",
            totalCost = null, errorMessage = null, createdAtMillis = 1L, updatedAtMillis = 1L,
        )
        store.upsertTranscript(known)
        recording("known.m4a")
        recording("active.m4a")
        recording("live.wav")
        val broken = recording("broken.m4a", content = "broken")

        recover(activeIds = setOf("active"))

        assertEquals(listOf(known), store.observeTranscripts().first())
        assertTrue("never deletes audio", broken.exists())
    }

    @Test
    fun recover_withoutARecordingsFolder_doesNothing() = runTest {
        dir.deleteRecursively()
        recover()
        assertTrue(store.observeTranscripts().first().isEmpty())
    }
}
