package com.parthmule.transcriber.service

import com.parthmule.transcriber.audio.WavWriter
import com.parthmule.transcriber.domain.TranscriptSegmentData
import com.parthmule.transcriber.storage.InMemoryTranscriptStore
import com.parthmule.transcriber.storage.JobStatus
import com.parthmule.transcriber.storage.TranscriptEntity
import com.parthmule.transcriber.storage.TranscriptStore
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Android destroying the service cancels the capture job, possibly right after a discard. */
@OptIn(ExperimentalCoroutinesApi::class)
class LiveRecordingFinisherTest {
    private val root = Files.createTempDirectory("live_finish_").toFile()
    private val audio = File(root, "recordings/live-1.wav").apply {
        parentFile!!.mkdirs()
        WavWriter(this).use { it.writeSamples(ShortArray(100)) }
    }
    private val segmentDir = File(root, "live_segments/live-1").apply {
        mkdirs()
        File(this, "seg_0001.wav").writeText("segment")
    }
    private val rows = InMemoryTranscriptStore()

    // Like Room, do nothing once the caller is cancelled.
    private val store = object : TranscriptStore by rows {
        override suspend fun upsertTranscript(entity: TranscriptEntity) {
            currentCoroutineContext().ensureActive()
            rows.upsertTranscript(entity)
        }

        override suspend fun deleteTranscript(id: String) {
            currentCoroutineContext().ensureActive()
            rows.deleteTranscript(id)
        }
    }
    private val session = TranscriptEntity(
        id = "live-1", title = "Standup", cachedAudioPath = audio.absolutePath,
        durationSeconds = 0.0, modelId = "m", status = JobStatus.RUNNING.name,
        completedChunks = 0, totalChunks = 0, transcriptText = "", totalCost = null,
        errorMessage = null, createdAtMillis = 1_000L, updatedAtMillis = 1_000L,
    )
    private var discarded = false
    private var finished: FinishedRecording? = null

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    private suspend fun finish(results: LiveSegmentResults, uploads: Job? = null) {
        finished = finishLiveRecording(
            store = store, session = session, audioFile = audio, segmentDir = segmentDir,
            uploads = uploads, isDiscarded = { discarded }, results = { results },
            probeDurationSeconds = { 45.0 }, nowMillis = { 2_000L },
        )
    }

    /** Records until cancelled, then finishes, as the service's capture job does. */
    private suspend fun TestScope.startCapture(results: LiveSegmentResults, uploads: Job? = null): Job {
        rows.upsertTranscript(session)
        val capture = launch {
            try {
                awaitCancellation()
            } finally {
                finish(results, uploads)
            }
        }
        runCurrent()
        return capture
    }

    private fun results(done: Int, total: Int, cost: Double? = 0.01, error: String? = null) =
        LiveSegmentResults((0 until done).associateWith { "Part $it." }, total, cost, error)

    @Test
    fun serviceDestroyedWhileRecording_keepsAudioAndText() = runTest {
        val capture = startCapture(results(done = 2, total = 3))

        capture.cancel()
        capture.join()

        assertTrue(audio.exists())
        val row = rows.getTranscript("live-1")!!
        assertEquals(JobStatus.PARTIAL.name, row.status)
        assertEquals("Part 0. Part 1.", row.transcriptText)
        assertEquals(2 to 3, row.completedChunks to row.totalChunks)
        assertEquals(45.0, row.durationSeconds, 0.0)
        assertNull(row.totalCost)
        assertTrue(row.errorMessage!!.contains("Transcribe full recording"))
        assertEquals("live-1", finished?.jobId)
        assertFalse(segmentDir.exists())
    }

    @Test
    fun serviceDestroyedBeforeAnyText_keepsAudio() = runTest {
        val capture = startCapture(results(done = 0, total = 1))

        capture.cancel()
        capture.join()

        assertTrue(audio.exists())
        val row = rows.getTranscript("live-1")!!
        assertEquals(JobStatus.RECORDED.name, row.status)
        assertTrue(row.errorMessage!!.contains("Transcribe now"))
        assertEquals(false, finished?.alreadyTranscribed)
    }

    @Test
    fun serviceDestroyedWhileFinalizing_savesWhatIsDone() = runTest {
        rows.upsertTranscript(session)
        val uploads = launch { awaitCancellation() }
        val finalizing = launch { finish(results(done = 1, total = 2), uploads) }
        runCurrent()

        finalizing.cancel()
        uploads.cancel()
        finalizing.join()

        assertTrue(audio.exists())
        assertEquals(JobStatus.PARTIAL.name, rows.getTranscript("live-1")!!.status)
    }

    @Test
    fun discard_removesAudioAndRow() = runTest {
        val capture = startCapture(results(done = 1, total = 1))

        discarded = true
        capture.cancel()
        capture.join()

        assertFalse(audio.exists())
        assertFalse(segmentDir.exists())
        assertNull(rows.getTranscript("live-1"))
        assertNull(finished)
    }

    @Test
    fun discard_isNotUndoneByAnUploadStillSaving() = runTest {
        val saved = CompletableDeferred<Unit>()
        val uploads = launch {
            try {
                awaitCancellation()
            } finally {
                withContext(NonCancellable) {
                    saved.await()
                    rows.upsertTranscript(session)
                }
            }
        }
        val capture = startCapture(results(done = 1, total = 1), uploads)

        discarded = true
        uploads.cancel()
        capture.cancel()
        runCurrent()
        saved.complete(Unit)
        capture.join()
        uploads.join()

        assertNull(rows.getTranscript("live-1"))
    }

    @Test
    fun discardWhileFinalizing_removesAudioAndRow() = runTest {
        rows.upsertTranscript(session)
        val uploads = launch { awaitCancellation() }
        val finalizing = launch { finish(results(done = 1, total = 2), uploads) }
        runCurrent()

        discarded = true
        uploads.cancel()
        finalizing.cancel()
        finalizing.join()

        assertFalse(audio.exists())
        assertNull(rows.getTranscript("live-1"))
    }

    @Test
    fun microphoneThatNeverWorked_leavesNoEmptyRecording() = runTest {
        WavWriter(audio).close()
        rows.upsertTranscript(session)

        finish(results(done = 0, total = 0))

        assertFalse(audio.exists())
        assertNull(rows.getTranscript("live-1"))
        assertNull(finished)
    }

    @Test
    fun normalStop_savesStatusCostAndErrors() = runTest {
        suspend fun saved(results: LiveSegmentResults): TranscriptEntity {
            finish(results)
            return rows.getTranscript("live-1")!!
        }

        val complete = saved(results(done = 3, total = 3))
        assertEquals(JobStatus.COMPLETED.name, complete.status)
        assertEquals(0.01, complete.totalCost!!, 0.0)
        assertNull(complete.errorMessage)
        assertEquals(1_000L to 2_000L, complete.createdAtMillis to complete.updatedAtMillis)
        assertEquals(true, finished?.alreadyTranscribed)

        assertNull(saved(results(done = 3, total = 3, cost = null)).totalCost)
        assertEquals("Bad key.", saved(results(done = 1, total = 3, error = "Bad key.")).errorMessage)

        val silent = saved(results(done = 0, total = 0))
        assertEquals(JobStatus.RECORDED.name, silent.status)
        assertNull(silent.errorMessage)
    }

    @Test
    fun savedRecording_keepsItsSegments() = runTest {
        rows.upsertTranscript(session)
        val segments = listOf(TranscriptSegmentData(0.0, 9.0, "Hello."), TranscriptSegmentData(9.0, 17.0, "Bye."))

        finish(LiveSegmentResults(mapOf(0 to "Hello.", 1 to "Bye."), totalSegments = 2, totalCost = null, segments = segments))

        assertEquals(segments, rows.getSegments("live-1"))
    }
}
