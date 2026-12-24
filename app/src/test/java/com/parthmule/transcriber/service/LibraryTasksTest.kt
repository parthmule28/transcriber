package com.parthmule.transcriber.service

import com.parthmule.transcriber.domain.BackupResult
import com.parthmule.transcriber.storage.InMemoryTranscriptStore
import com.parthmule.transcriber.storage.JobStatus
import com.parthmule.transcriber.storage.TranscriptEntity
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LibraryTasksTest {
    private val store = InMemoryTranscriptStore()
    private val failure = "Could not save the backup. Check that there is enough free storage, then try again."

    private suspend fun add(id: String, text: String = "नमस्ते") = store.upsertTranscript(
        TranscriptEntity(
            id = id, title = id, cachedAudioPath = null, durationSeconds = 1.0, modelId = "m",
            status = JobStatus.COMPLETED.name, completedChunks = 1, totalChunks = 1, transcriptText = text,
            totalCost = null, errorMessage = null, createdAtMillis = 1L, updatedAtMillis = 1L,
        ),
    )

    @Test
    fun task_outlivesTheScreenAndRunsAlone() = runTest {
        val tasks = LibraryTasks(backgroundScope)
        val finish = CompletableDeferred<Unit>()
        val screen = launch {
            tasks.start(LibraryTask.EXPORT) {
                finish.await()
                "Exported 1 transcript."
            }
        }
        runCurrent()
        screen.cancel()
        tasks.start(LibraryTask.REMOVE_AUDIO) { error("must not run at the same time") }
        tasks.messageSeen()
        runCurrent()
        assertEquals(LibraryTaskState(LibraryTask.EXPORT), tasks.state.value)
        assertTrue(tasks.state.value.isRunning)

        finish.complete(Unit)
        runCurrent()
        assertEquals(LibraryTaskState(LibraryTask.EXPORT, "Exported 1 transcript."), tasks.state.value)
        assertFalse(tasks.state.value.isRunning)

        tasks.messageSeen()
        assertEquals(LibraryTaskState(), tasks.state.value)
    }

    @Test
    fun unexpectedError_isReportedWithoutDetails() = runTest {
        val tasks = LibraryTasks(backgroundScope)
        tasks.start(LibraryTask.REMOVE_AUDIO) { error("private") }
        runCurrent()
        assertEquals(LibraryTaskState(LibraryTask.REMOVE_AUDIO, "Something went wrong. Please try again."), tasks.state.value)
    }

    @Test
    fun backup_isSavedAsUtf8() = runTest {
        add("a")
        val file = ByteArrayOutputStream()
        val message = saveBackup(store, openOutput = { file }, discard = { error("the file is good") })
        assertEquals("Exported 1 transcript.", message)
        assertTrue("नमस्ते" in String(file.toByteArray(), Charsets.UTF_8))
    }

    @Test
    fun failedBackup_isExplainedAndNotLeftHalfWritten() = runTest {
        repeat(3) { add("t$it", text = "word ".repeat(5_000)) }
        class FullDisk(private val failOnClose: Boolean) : OutputStream() {
            var isClosed = false
            private var left = 20_000
            override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
            override fun write(b: ByteArray, off: Int, len: Int) {
                left -= len
                if (left < 0 && !failOnClose) throw IOException("ENOSPC private path")
            }
            override fun close() {
                isClosed = true
                if (failOnClose) throw IOException("ENOSPC")
            }
        }
        val disks = listOf(FullDisk(failOnClose = false), FullDisk(failOnClose = true))
        for (disk in disks) {
            var discarded = 0
            assertEquals(failure, saveBackup(store, { disk }, discard = { ++discarded == 1 }))
            assertEquals(1, discarded)
            assertTrue(disk.isClosed)
        }
        val undeletable = FullDisk(failOnClose = false)
        val leftover = "$failure Delete the incomplete file it left behind."
        assertEquals(leftover, saveBackup(store, { undeletable }, discard = { error("private") }))
        assertEquals(leftover, saveBackup(store, { FullDisk(failOnClose = false) }, discard = { false }))
    }

    @Test
    fun fileThatNeverOpened_isLeftAlone() = runTest {
        // The user may have picked an older backup to replace, which is still whole.
        add("a")
        for (openOutput in listOf<() -> OutputStream?>({ null }, { throw SecurityException("private") })) {
            var discarded = 0
            assertEquals(failure, saveBackup(store, openOutput, discard = { ++discarded == 1 }))
            assertEquals(0, discarded)
        }
    }

    @Test
    fun messages_countInPlainWords() {
        assertEquals("Exported 12 transcripts.", backupMessage(BackupResult(12, 0)))
        assertEquals(
            "Exported 12 transcripts. 1 recording could not be read, so the backup has only its name.",
            backupMessage(BackupResult(12, 1)),
        )
        assertEquals(
            "Exported 1 transcript. 2 recordings could not be read, so the backup has only their names.",
            backupMessage(BackupResult(1, 2)),
        )
        val freed = AudioUsage(6, 248_000_000L)
        assertEquals("Freed 248 MB from 6 recordings.", cleanupMessage(AudioCleanup(freed, anyFailed = false)))
        assertEquals("Freed 1.5 MB from 1 recording.", cleanupMessage(AudioCleanup(AudioUsage(1, 1_500_000L), false)))
        assertEquals(
            "Freed 248 MB from 6 recordings. Some audio could not be removed. Please try again.",
            cleanupMessage(AudioCleanup(freed, anyFailed = true)),
        )
        val none = AudioUsage(0, 0L)
        assertEquals("The audio could not be removed. Please try again.", cleanupMessage(AudioCleanup(none, anyFailed = true)))
        assertEquals("There was no audio to remove.", cleanupMessage(AudioCleanup(none, anyFailed = false)))
    }

    @Test
    fun library_countsTranscriptsAndTheirAudio() = runTest {
        assertEquals(LibraryInfo(0, AudioUsage(0, 0L)), observeLibrary(store, emptySet()) { emptySet() }.first())
        add("a")
        assertEquals(LibraryInfo(1, AudioUsage(0, 0L)), observeLibrary(store, emptySet()) { emptySet() }.first())
        assertEquals("waiting to be deleted", 0, observeLibrary(store, setOf("a")) { emptySet() }.first().transcriptCount)
        assertEquals("No completed audio stored", AudioUsage(0, 0L).describe())
        assertEquals("1.5 MB used by 1 completed recording", AudioUsage(1, 1_500_000L).describe())
        assertEquals("248 MB used by 6 completed recordings", AudioUsage(6, 248_000_000L).describe())
    }
}
