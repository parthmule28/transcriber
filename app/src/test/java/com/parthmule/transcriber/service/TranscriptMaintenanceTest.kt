package com.parthmule.transcriber.service

import com.parthmule.transcriber.audio.WavWriter
import com.parthmule.transcriber.storage.InMemoryTranscriptStore
import com.parthmule.transcriber.storage.JobStatus
import com.parthmule.transcriber.storage.TranscriptEntity
import com.parthmule.transcriber.storage.TranscriptStore
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TranscriptMaintenanceTest {
    private val root = Files.createTempDirectory("maintenance_").toFile()
    private val store = InMemoryTranscriptStore()

    @After
    fun tearDown() {
        root.deleteRecursively()
        RecordingServiceState.updateActive(null)
        TranscriptionServiceState.update(null)
    }

    private suspend fun add(
        id: String,
        status: JobStatus = JobStatus.RUNNING,
        done: Int = 0,
        audio: File = File(root, "$id.audio").apply { writeText("audio") },
    ): File {
        store.upsertTranscript(
            TranscriptEntity(
                id = id, title = id, cachedAudioPath = audio.absolutePath, durationSeconds = 1.0,
                modelId = "m", status = status.name, completedChunks = done, totalChunks = 4,
                transcriptText = "", totalCost = null, errorMessage = null,
                createdAtMillis = 1L, updatedAtMillis = 1L,
            ),
        )
        return audio
    }

    @Test
    fun activeTranscriptIds_coversRecordingAndTranscription() {
        assertEquals(emptySet<String>(), activeTranscriptIds())
        RecordingServiceState.updateActive(ActiveRecordingState("rec", 0L, isPaused = false))
        TranscriptionServiceState.update(ActiveJobState("job", "t", "m", 0, 1, "", ""))
        assertEquals(setOf("rec", "job"), activeTranscriptIds())
    }

    @Test
    fun endingJob_doesNotClearANewerOne() {
        val newer = ActiveJobState("new", "t", "m", 0, 1, "", "")
        TranscriptionServiceState.update(newer)
        TranscriptionServiceState.clear("old")
        assertEquals(newer, TranscriptionServiceState.activeJob.value)
        TranscriptionServiceState.clear("new")
        assertNull(TranscriptionServiceState.activeJob.value)
    }

    @Test
    fun delete_removesRowsAndAudioButNeverActiveOnes() = runTest {
        val done = add("done", JobStatus.COMPLETED)
        val live = add("live")
        val job = add("job")

        val deleted = deleteInactiveTranscripts(store, listOf("done", "live", "job"), { setOf("live", "job") })

        assertEquals(listOf("done"), deleted)
        assertNull(store.getTranscript("done"))
        assertFalse(done.exists())
        assertNotNull(store.getTranscript("live"))
        assertNotNull(store.getTranscript("job"))
        assertTrue(live.exists() && job.exists())
    }

    @Test
    fun delete_removesTheAudioBeforeTheRow() = runTest {
        // The other way round, a crash in between leaves audio that recovery would list again.
        val audio = add("done", JobStatus.COMPLETED)
        var audioExisted: Boolean? = null
        val checking = object : TranscriptStore by store {
            override suspend fun deleteTranscripts(ids: List<String>): List<String> {
                audioExisted = audio.exists()
                return store.deleteTranscripts(ids)
            }
        }

        deleteInactiveTranscripts(checking, listOf("done"), { emptySet() })

        assertEquals(false, audioExisted)
        assertNull(store.getTranscript("done"))
    }

    @Test
    fun recoverySteps_runEvenWhenAnEarlierOneFails() = runTest {
        var secondRan = false
        assertFalse(runRecovery({ error("disk full") }, { secondRan = true }))
        assertTrue(secondRan)
        assertTrue(runRecovery({ }, { }))
    }

    @Test(expected = CancellationException::class)
    fun recoverySteps_stopWhenCancelled() = runTest {
        runRecovery({ throw CancellationException("closed") })
    }

    @Test
    fun recovery_skipsOnlyTheActiveRows() = runTest {
        add("active-job")
        add("active-recording")
        add("stale-partial", done = 2)
        add("stale-empty")
        add("finished", JobStatus.COMPLETED)

        recoverInterruptedJobs(store, { setOf("active-job", "active-recording") }, nowMillis = { 9L })

        suspend fun status(id: String) = store.getTranscript(id)!!.status
        assertEquals(JobStatus.RUNNING.name, status("active-job"))
        assertEquals(JobStatus.RUNNING.name, status("active-recording"))
        assertEquals(JobStatus.PARTIAL.name, status("stale-partial"))
        assertEquals(JobStatus.CANCELLED.name, status("stale-empty"))
        assertEquals(JobStatus.COMPLETED.name, status("finished"))
        val stale = store.getTranscript("stale-partial")!!
        assertEquals(9L, stale.updatedAtMillis)
        assertNotNull(stale.errorMessage)
    }

    @Test
    fun recovery_repairsInterruptedLiveAudio() = runTest {
        val wav = File(root, "recordings/live.wav").apply {
            parentFile!!.mkdirs()
            writeBytes(ByteArray(WavWriter.HEADER_SIZE_BYTES + 100))
        }
        add("live", audio = wav)

        recoverInterruptedJobs(store, { emptySet() })

        assertEquals("RIFF", String(wav.readBytes(), 0, 4, Charsets.US_ASCII))
    }
}
