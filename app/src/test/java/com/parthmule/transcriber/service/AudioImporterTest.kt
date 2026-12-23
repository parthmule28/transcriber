package com.parthmule.transcriber.service

import com.parthmule.transcriber.storage.InMemoryTranscriptStore
import com.parthmule.transcriber.storage.JobStatus
import com.parthmule.transcriber.storage.TranscriptEntity
import com.parthmule.transcriber.storage.TranscriptStore
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AudioImporterTest {
    private val pending = File(Files.createTempDirectory("import_").toFile(), "pending")
    private val store = InMemoryTranscriptStore()
    private val import = AudioImport("job-1", "content://song", "Song")
    private val started = mutableListOf<File>()

    @After
    fun tearDown() {
        pending.parentFile!!.deleteRecursively()
        audioImporter.consumeProblem()
    }

    private suspend fun runImport(
        store: TranscriptStore = this.store,
        openInput: () -> InputStream? = { ByteArrayInputStream("audio".toByteArray()) },
        start: (File) -> Unit = { started += it },
    ) = importAudio(
        import = import, store = store, pendingDir = pending, modelId = "m", openInput = openInput,
        probeDurationSeconds = { 42.0 }, startTranscription = start, nowMillis = { 7L },
    )

    @Test
    fun import_listsTheFileBeforeStartingIt() = runTest {
        var rowAtStart: TranscriptEntity? = null
        val result = importAudio(
            import, store, pending, "m", { ByteArrayInputStream("audio".toByteArray()) }, { 42.0 },
            startTranscription = { file ->
                started += file
                rowAtStart = runBlocking { store.getTranscript("job-1") }
            },
            nowMillis = { 7L },
        )

        val audio = File(pending, "job-1.audio")
        assertEquals(ImportResult.STARTED, result)
        assertEquals(listOf(audio), started)
        assertEquals("audio", audio.readText())
        val row = rowAtStart!!
        assertEquals("Song", row.title)
        assertEquals(JobStatus.RECORDED.name, row.status)
        assertEquals(audio.absolutePath, row.cachedAudioPath)
        assertEquals(42.0, row.durationSeconds, 0.0)
        assertEquals(7L, row.createdAtMillis)
    }

    @Test
    fun startBlockedByAndroid_keepsTheImportListed() = runTest {
        val result = runImport(start = { throw IllegalStateException("app is in the background") })

        assertEquals(ImportResult.NOT_STARTED, result)
        assertEquals(JobStatus.RECORDED.name, store.getTranscript("job-1")!!.status)
        assertTrue(File(pending, "job-1.audio").exists())
    }

    @Test
    fun unreadableSource_leavesNothingBehind() = runTest {
        assertEquals(ImportResult.UNREADABLE, runImport(openInput = { null }))
        assertNull(store.getTranscript("job-1"))
        assertFalse(File(pending, "job-1.audio").exists())
        assertTrue(started.isEmpty())
    }

    @Test
    fun failedSave_leavesNoHiddenAudio() = runTest {
        val full = object : TranscriptStore by store {
            override suspend fun upsertTranscript(entity: TranscriptEntity) = error("disk full")
        }

        assertEquals(ImportResult.NOT_SAVED, runImport(store = full))
        assertFalse(File(pending, "job-1.audio").exists())
        assertTrue(started.isEmpty())
    }

    @Test
    fun leavingTheScreen_doesNotCancelTheImport() = runTest {
        val importer = AudioImporter(backgroundScope)
        val copied = CompletableDeferred<Unit>()
        var finished = false
        val screen = launch {
            importer.start(import) {
                copied.await()
                finished = true
                ImportResult.STARTED
            }
        }
        runCurrent()
        screen.cancel()
        assertEquals("shown again after rotation", import, importer.active.value)

        copied.complete(Unit)
        runCurrent()

        assertTrue(finished)
        assertNull(importer.active.value)
        assertNull(importer.problem.value)
    }

    @Test
    fun secondImport_isRefusedWhileOneIsRunning() = runTest {
        val importer = AudioImporter(backgroundScope)
        val copied = CompletableDeferred<Unit>()
        var runs = 0
        val work: suspend (AudioImport) -> ImportResult = {
            runs++
            copied.await()
            ImportResult.STARTED
        }

        assertTrue(importer.start(import, work))
        assertFalse(importer.start(import.copy(id = "job-2"), work))
        runCurrent()
        assertEquals(1, runs)

        copied.complete(Unit)
        runCurrent()
        assertTrue(importer.start(import.copy(id = "job-3"), work))
    }

    @Test
    fun problems_waitUntilAScreenShowsThem() = runTest {
        val importer = AudioImporter(backgroundScope)

        importer.start(import) { ImportResult.UNREADABLE }
        runCurrent()
        assertEquals(ImportProblem(import, ImportResult.UNREADABLE), importer.problem.value)
        assertNull(importer.active.value)

        importer.consumeProblem()
        importer.start(import) { error("unexpected") }
        runCurrent()
        assertEquals(ImportResult.NOT_SAVED, importer.problem.value?.result)
        assertNull("never stuck", importer.active.value)
    }

    @Test
    fun runningImport_countsAsActive() = runTest {
        val copied = CompletableDeferred<Unit>()
        audioImporter.start(import) {
            copied.await()
            ImportResult.STARTED
        }
        assertTrue("job-1" in activeTranscriptIds())
        copied.complete(Unit)
        audioImporter.active.first { it == null }
    }
}
