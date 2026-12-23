package com.parthmule.transcriber.service

import com.parthmule.transcriber.audio.ExtractedChunk
import com.parthmule.transcriber.audio.WavWriter
import com.parthmule.transcriber.domain.AudioChunk
import com.parthmule.transcriber.domain.TranscriptSegmentData
import com.parthmule.transcriber.network.ChunkTranscriptionResult
import com.parthmule.transcriber.network.KeyStatus
import com.parthmule.transcriber.network.OpenRouterException
import com.parthmule.transcriber.network.TranscriptionApi
import com.parthmule.transcriber.network.TranscriptionUsage
import com.parthmule.transcriber.storage.InMemoryTranscriptStore
import com.parthmule.transcriber.storage.JobStatus
import com.parthmule.transcriber.storage.TranscriptEntity
import com.parthmule.transcriber.storage.TranscriptStore
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Live capture saves 8-20 second segments; resuming must not mistake them for 5-minute parts. */
class LiveRecordingResumeTest {
    private val root = Files.createTempDirectory("live_resume_").toFile()
    private val liveAudio = File(root, "recordings/live-1.wav").apply {
        parentFile!!.mkdirs()
        writeText("audio")
    }
    private var onDeleteChunks: () -> Unit = {}
    private var onDeleteChunksSuspend: suspend () -> Unit = {}
    private var headerWhenOpened: String? = null
    private val savedRows = InMemoryTranscriptStore()
    private val store = object : TranscriptStore by savedRows {
        override suspend fun deleteChunks(jobId: String) {
            onDeleteChunksSuspend()
            savedRows.deleteChunks(jobId)
            onDeleteChunks()
        }

        // Like Room, stop at a suspension point once the caller is cancelled.
        override suspend fun saveChunk(jobId: String, chunkIndex: Int, text: String, cost: Double?) {
            currentCoroutineContext().ensureActive()
            savedRows.saveChunk(jobId, chunkIndex, text, cost)
        }
    }
    private val requested = CopyOnWriteArrayList<Int>()

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun saveLiveRecording(done: Int, total: Int) = runBlocking {
        store.upsertTranscript(
            TranscriptEntity(
                id = "live-1", title = "Standup", cachedAudioPath = liveAudio.absolutePath,
                durationSeconds = DURATION, modelId = MODEL, status = JobStatus.PARTIAL.name,
                completedChunks = done, totalChunks = total, transcriptText = LIVE_TEXT,
                totalCost = null, errorMessage = "Some live segments could not upload.",
                createdAtMillis = 1_000L, updatedAtMillis = 1_000L,
            ),
        )
        repeat(done) { store.saveChunk("live-1", it, "live$it", 0.5) }
    }

    private suspend fun resume(workers: Int = 1, handler: suspend (Int) -> ChunkTranscriptionResult = ::fullPart): TranscriptEntity {
        requested.clear()
        val preparer = object : AudioSourcePreparer {
            override fun probeDurationSeconds(audioFile: File): Double {
                headerWhenOpened = audioFile.readText(Charsets.ISO_8859_1).take(4)
                return DURATION
            }
            override fun extractChunk(audioFile: File, chunk: AudioChunk, outputDir: File): ExtractedChunk {
                outputDir.mkdirs()
                val out = File(outputDir, "chunk_${chunk.index}.m4a").apply { writeText("x") }
                return ExtractedChunk(chunk.index, out, "audio/mp4")
            }
        }
        val api = object : TranscriptionApi {
            override suspend fun checkKey(apiKey: String) = KeyStatus("k", 5.0, 0.0, true)
            override suspend fun listAvailableModels(apiKey: String) = listOf(MODEL)
            override suspend fun transcribeChunk(
                apiKey: String, audioFile: File, mimeType: String, model: String, language: String?,
            ): ChunkTranscriptionResult {
                currentCoroutineContext().ensureActive() // a cancelled HTTP call fails too
                val index = audioFile.name.removePrefix("chunk_").removeSuffix(".m4a").toInt()
                requested += index
                return handler(index)
            }
        }
        return TranscriptionCoordinator(
            store = store, api = api, audioPreparer = preparer,
            tempRootDir = File(root, "chunks"), initialConcurrency = workers, delayFn = {},
        ).runJob("live-1", "Standup", liveAudio, "sk-or-v1-test", MODEL)
    }

    /** About as much text as five minutes of slow speech. */
    private fun longText(word: String) = (0 until 200).joinToString(" ") { "$word$it" } + "."

    private fun fullPart(index: Int) =
        ChunkTranscriptionResult("Full part$index.", TranscriptionUsage(300.0, 0.001), "g$index")

    private suspend fun assertLiveTranscriptKept(done: Int, total: Int) {
        val row = store.getTranscript("live-1")!!
        assertEquals(LIVE_TEXT, row.transcriptText)
        assertEquals(done to total, row.completedChunks to row.totalChunks)
        assertEquals((0 until done).map { "live$it" }, store.getCompletedChunks("live-1").map { it.text })
    }

    @Test
    fun resumeAfterFailedUploads_transcribesTheWholeRecording() = runTest {
        saveLiveRecording(done = 40, total = 50)

        val result = resume()

        assertEquals(listOf(0, 1, 2, 3), requested.sorted())
        assertEquals(JobStatus.COMPLETED.name, result.status)
        assertEquals("Full part0. Full part1. Full part2. Full part3.", result.transcriptText)
        assertEquals(4 to 4, result.completedChunks to result.totalChunks)
        assertEquals(0.004, result.totalCost!!, 1e-9)
        assertEquals(4, store.getCompletedChunks("live-1").size)
        assertTrue("live audio is kept", liveAudio.exists())
    }

    @Test
    fun resumeAfterCrash_transcribesTheWholeRecordingEvenWhenCountsMatchThePlan() = runTest {
        saveLiveRecording(done = 4, total = 4)

        val result = resume()

        assertEquals(listOf(0, 1, 2, 3), requested.sorted())
        assertEquals("Full part0. Full part1. Full part2. Full part3.", result.transcriptText)
    }

    @Test
    fun failedResume_keepsLiveTranscriptAndCanBeRetried() = runTest {
        saveLiveRecording(done = 40, total = 50)

        val failed = resume { throw OpenRouterException.InvalidKey() }

        assertEquals(JobStatus.PARTIAL.name, failed.status)
        assertEquals(OpenRouterException.InvalidKey().userMessage, failed.errorMessage)
        assertLiveTranscriptKept(done = 40, total = 50)

        assertEquals(JobStatus.COMPLETED.name, resume().status)
        assertEquals(listOf(0, 1, 2, 3), requested.sorted())
    }

    @Test
    fun cancelledResume_keepsLiveTranscript() = runTest {
        saveLiveRecording(done = 40, total = 50)

        runCatching { resume { throw CancellationException("user cancelled") } }

        assertEquals(JobStatus.CANCELLED.name, store.getTranscript("live-1")!!.status)
        assertLiveTranscriptKept(done = 40, total = 50)
    }

    @Test
    fun liveTranscriptStaysOnDiskUntilTheFirstNewPartArrives() = runTest {
        saveLiveRecording(done = 40, total = 50)

        resume { index ->
            if (index == 0) {
                assertLiveTranscriptKept(done = 40, total = 50)
                assertEquals(JobStatus.RUNNING.name, store.getTranscript("live-1")!!.status)
            }
            fullPart(index)
        }
        assertEquals(JobStatus.COMPLETED.name, store.getTranscript("live-1")!!.status)
    }

    @Test
    fun cancellingWhileTheFirstPartIsSaved_keepsThatPart() = runTest {
        saveLiveRecording(done = 40, total = 50)
        lateinit var job: Job
        onDeleteChunks = { job.cancel() }

        job = launch { resume() }
        job.join()

        val row = store.getTranscript("live-1")!!
        assertEquals(JobStatus.CANCELLED.name, row.status)
        assertEquals("Full part0.", row.transcriptText)
        assertEquals(1 to 4, row.completedChunks to row.totalChunks)
    }

    @Test
    fun interruptedRecording_isMadeReadableBeforeItIsOpened() = runTest {
        saveLiveRecording(done = 4, total = 4)
        liveAudio.writeBytes(ByteArray(WavWriter.HEADER_SIZE_BYTES + 100))

        resume()

        assertEquals("RIFF", headerWhenOpened)
    }

    @Test
    fun resumeAlreadyTriedByAnOlderVersion_replacesLiveSegmentsCountedAsParts() = runTest {
        // The old Resume counted two live segments as parts 0 and 1 of 4, then failed.
        saveLiveRecording(done = 2, total = 4)

        val failed = resume { throw OpenRouterException.InsufficientCredits() }
        assertEquals(LIVE_TEXT, failed.transcriptText)

        val result = resume()
        assertEquals(listOf(0, 1, 2, 3), requested.sorted())
        assertEquals("Full part0. Full part1. Full part2. Full part3.", result.transcriptText)
    }

    @Test
    fun resumeAlreadyTriedByAnOlderVersion_keepsItsRealParts() = runTest {
        saveLiveRecording(done = 1, total = 4)
        val realPart = longText("real")
        store.saveChunk("live-1", 2, realPart, 0.001)

        val result = resume()

        assertEquals(listOf(0, 1, 3), requested.sorted())
        assertEquals("Full part0. Full part1. $realPart Full part3.", result.transcriptText)
    }

    @Test
    fun partsFinishingTogether_areAllSaved() = runTest {
        saveLiveRecording(done = 40, total = 50)
        // Both workers reach the swap at once.
        onDeleteChunksSuspend = { yield() }

        val result = resume(workers = 2)

        assertEquals(JobStatus.COMPLETED.name, result.status)
        assertEquals(
            listOf("Full part0.", "Full part1.", "Full part2.", "Full part3."),
            store.getCompletedChunks("live-1").map { it.text },
        )
    }

    @Test
    fun secondResume_keepsPartsFromTheFirstWithoutBillingAgain() = runTest {
        saveLiveRecording(done = 40, total = 50)
        val part0 = longText("first")
        val first = resume {
            if (it == 0) fullPart(0).copy(text = part0) else throw OpenRouterException.InsufficientCredits()
        }
        assertEquals(part0, first.transcriptText)
        assertEquals(1 to 4, first.completedChunks to first.totalChunks)

        val second = resume()

        assertEquals(listOf(1, 2, 3), requested.sorted())
        assertEquals("$part0 Full part1. Full part2. Full part3.", second.transcriptText)
    }

    private companion object {
        const val DURATION = 1000.0 // planned as 4 parts
        const val MODEL = "openai/whisper-large-v3-turbo"
        const val LIVE_TEXT = "What was heard live."
    }

    @Test
    fun liveSegments_stayUntilTheFirstFullPartReplacesThem() = runTest {
        val live = listOf(TranscriptSegmentData(0.0, 9.0, "live"))
        saveLiveRecording(done = 40, total = 50)
        store.replaceSegments("live-1", live)

        resume { throw OpenRouterException.NetworkFailure() }
        assertEquals(live, store.getSegments("live-1"))

        resume()
        assertEquals(
            listOf("Full part0.", "Full part1.", "Full part2.", "Full part3."),
            store.getSegments("live-1").map { it.text },
        )
    }
}
