package com.parthmule.transcriber.service

import com.parthmule.transcriber.audio.WavWriter
import com.parthmule.transcriber.network.OpenRouterException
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

    @Test
    fun prune_removesOnlyImportsNothingRefersTo() = runTest {
        val pending = File(root, "pending").apply { mkdirs() }
        fun file(name: String) = File(pending, name).apply { writeText("audio") }
        val orphan = file("orphan.audio")
        val leftover = file("finished.audio")
        val copying = file("copying.audio")
        val failed = file("failed.audio")
        val other = file("notes.txt")
        add("failed", JobStatus.FAILED, audio = failed)
        add("finished", JobStatus.COMPLETED)
        store.upsertTranscript(store.getTranscript("finished")!!.copy(cachedAudioPath = null))

        pruneOrphanedImports(store, pending, { setOf("copying") })

        assertFalse(orphan.exists())
        assertFalse("its transcript no longer needs it", leftover.exists())
        assertTrue("still being copied", copying.exists())
        assertTrue("needed to resume", failed.exists())
        assertTrue(other.exists())
        assertEquals(failed.absolutePath, store.getTranscript("failed")!!.cachedAudioPath)
    }

    @Test
    fun prune_keepsAnImportThatFinishesMeanwhile() = runTest {
        val pending = File(root, "pending").apply { mkdirs() }
        val audio = File(pending, "import.audio").apply { writeText("audio") }
        var copying = true
        val finishing = object : TranscriptStore by store {
            override suspend fun getCachedAudioPaths(): List<String> {
                val before = store.getCachedAudioPaths()
                add("import", JobStatus.RECORDED, audio = audio)
                copying = false
                return before
            }
        }

        pruneOrphanedImports(finishing, pending, { if (copying) setOf("import") else emptySet() })

        assertTrue(audio.exists())
    }

    @Test
    fun prune_keepsACopyThatStartsMeanwhile() = runTest {
        val pending = File(root, "pending").apply { mkdirs() }
        val starting = File(pending, "starting.audio")

        pruneOrphanedImports(store, pending, { emptySet<String>().also { starting.writeText("audio") } })

        assertTrue(starting.exists())
    }

    @Test
    fun prune_withoutAPendingFolder_doesNothing() = runTest {
        pruneOrphanedImports(store, File(root, "missing"), { emptySet() })
    }

    @Test
    fun prune_keepsTheAudioOfCompletedImports() = runTest {
        val pending = File(root, "pending").apply { mkdirs() }
        val audio = File(pending, "import.audio").apply { writeText("audio") }
        add("import", JobStatus.COMPLETED, audio = audio)
        assertEquals(listOf(audio.absolutePath), store.getCachedAudioPaths())

        pruneOrphanedImports(store, pending, { emptySet() })

        assertEquals("audio", audio.readText())
        assertEquals(audio.absolutePath, store.getTranscript("import")!!.cachedAudioPath)
    }

    @Test
    fun removeAudio_keepsEverythingElse() = runTest {
        val audio = add("done", JobStatus.COMPLETED, done = 4)
        val other = add("other", JobStatus.COMPLETED)
        store.upsertTranscript(store.getTranscript("done")!!.copy(transcriptText = "Text", summaryText = "Summary"))
        val before = store.getTranscript("done")!!

        assertTrue(removeTranscriptAudio(store, "done", { emptySet() }))

        assertFalse(audio.exists())
        assertTrue(other.exists())
        assertEquals(before.copy(cachedAudioPath = null), store.getTranscript("done"))
    }

    @Test
    fun removeAudio_leavesActiveTranscriptsAlone() = runTest {
        val audio = add("job", JobStatus.COMPLETED)
        assertFalse(removeTranscriptAudio(store, "job", { setOf("job") }))
        assertTrue(audio.exists())
        assertEquals(audio.absolutePath, store.getTranscript("job")!!.cachedAudioPath)
    }

    @Test
    fun removeAudio_deletesTheFileFirstAndKeepsThePathIfThatFails() = runTest {
        var existed: Boolean? = null
        val audio = add("done", JobStatus.COMPLETED)
        val checking = object : TranscriptStore by store {
            override suspend fun clearAudioPath(id: String) {
                existed = audio.exists()
                store.clearAudioPath(id)
            }
        }
        removeTranscriptAudio(checking, "done", { emptySet() })
        assertEquals("recovery must not list a removed recording again", false, existed)

        val undeletable = File(root, "folder.audio").apply { mkdirs() }
        File(undeletable, "file").writeText("x")
        add("stuck", JobStatus.COMPLETED, audio = undeletable)
        assertFalse(removeTranscriptAudio(store, "stuck", { emptySet() }))
        assertEquals(undeletable.absolutePath, store.getTranscript("stuck")!!.cachedAudioPath)
    }

    @Test
    fun jobWithoutAKey_doesNotStayRunning() = runTest {
        add("new")
        add("half-done", done = 2)
        add("finished", JobStatus.COMPLETED)
        add("waiting", JobStatus.RECORDED)
        val before = listOf("finished", "waiting").map { store.getTranscript(it) }

        for (id in listOf("new", "half-done", "finished", "waiting", "deleted")) {
            failJobWithoutKey(store, id, nowMillis = { 9L })
        }

        val message = OpenRouterException.InvalidKey().userMessage
        val failed = store.getTranscript("new")!!
        assertEquals(listOf(JobStatus.FAILED.name, message, 9L), listOf(failed.status, failed.errorMessage, failed.updatedAtMillis))
        val partial = store.getTranscript("half-done")!!
        assertEquals(listOf(JobStatus.PARTIAL.name, message, 2), listOf(partial.status, partial.errorMessage, partial.completedChunks))
        assertEquals("not running, so left alone", before, listOf("finished", "waiting").map { store.getTranscript(it) })
        assertNull(store.getTranscript("deleted"))
    }
}
