package com.parthmule.transcriber.service

import com.parthmule.transcriber.audio.ExtractedChunk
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
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeAudioPreparer(
    private val durationSeconds: Double,
) : AudioSourcePreparer {
    val extractedIndices = mutableListOf<Int>()

    override fun probeDurationSeconds(audioFile: File): Double = durationSeconds

    override fun extractChunk(audioFile: File, chunk: AudioChunk, outputDir: File): ExtractedChunk {
        outputDir.mkdirs()
        extractedIndices += chunk.index
        val out = File(outputDir, "chunk_${chunk.index}.m4a").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        return ExtractedChunk(chunk.index, out, "audio/mp4")
    }
}

private class RecordingTranscriptionApi(
    private val handler: suspend (index: Int) -> ChunkTranscriptionResult,
) : TranscriptionApi {
    val requestedIndices = CopyOnWriteArrayList<Int>()
    val requestedLanguages = CopyOnWriteArrayList<String?>()

    override suspend fun checkKey(apiKey: String): KeyStatus = KeyStatus("k", 5.0, 0.0, true)

    override suspend fun listAvailableModels(apiKey: String): List<String> =
        listOf("openai/whisper-large-v3-turbo")

    override suspend fun transcribeChunk(
        apiKey: String,
        audioFile: File,
        mimeType: String,
        model: String,
        language: String?,
    ): ChunkTranscriptionResult {
        val index = audioFile.name.removePrefix("chunk_").removeSuffix(".m4a").toInt()
        requestedIndices += index
        requestedLanguages += language
        return handler(index)
    }
}

class TranscriptionCoordinatorTest {

    @Test
    fun fullMultiChunkJob_savesCheckpointsAssemblesTextAndKeepsAudioCopy() = runTest {
        val tempRoot = Files.createTempDirectory("coord_full_").toFile()
        val cachedAudio = File(tempRoot, "source.audio").apply { writeText("audio") }
        try {
            val store = InMemoryTranscriptStore()
            val preparer = FakeAudioPreparer(durationSeconds = 560.0) // 2 chunks
            val api = RecordingTranscriptionApi { index ->
                if (index == 0) {
                    ChunkTranscriptionResult("We left early yesterday morning.", TranscriptionUsage(300.0, 0.001), "g0")
                } else {
                    ChunkTranscriptionResult("Yesterday morning, we visited Mom.", TranscriptionUsage(262.0, 0.002), "g1")
                }
            }

            val coordinator = TranscriptionCoordinator(
                store = store,
                api = api,
                audioPreparer = preparer,
                tempRootDir = File(tempRoot, "chunks"),
                delayFn = {},
            )

            val result = coordinator.runJob(
                jobId = "job-1",
                title = "Call with Mom",
                audioFile = cachedAudio,
                apiKey = "sk-or-v1-test",
                modelId = "openai/whisper-large-v3-turbo",
            )

            assertEquals(JobStatus.COMPLETED.name, result.status)
            assertEquals("We left early yesterday morning, we visited Mom.", result.transcriptText)
            assertEquals(2, result.completedChunks)
            assertEquals(2, result.totalChunks)
            assertEquals(0.003, result.totalCost!!, 0.00001)
            assertEquals(cachedAudio.absolutePath, result.cachedAudioPath)
            assertTrue("needed to play it and to transcribe it again", cachedAudio.exists())
            assertEquals(2, store.getCompletedChunks("job-1").size)
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun selectedLanguage_isAppliedToEveryChunk() = runTest {
        assertEquals(listOf("hi", "hi"), languagesSentForTwoChunkJob { coordinator, audio ->
            coordinator.runJob("job-hi", "Call", audio, "sk-or-v1-test", "openai/whisper-large-v3-turbo", language = "hi")
        })
    }

    @Test
    fun language_defaultsToAutoDetectForEveryChunk() = runTest {
        assertEquals(listOf(null, null), languagesSentForTwoChunkJob { coordinator, audio ->
            coordinator.runJob("job-auto", "Call", audio, "sk-or-v1-test", "openai/whisper-large-v3-turbo")
        })
    }

    private suspend fun languagesSentForTwoChunkJob(
        run: suspend (TranscriptionCoordinator, File) -> Unit,
    ): List<String?> {
        val tempRoot = Files.createTempDirectory("coord_lang_").toFile()
        try {
            val audio = File(tempRoot, "source.audio").apply { writeText("audio") }
            val api = RecordingTranscriptionApi { index ->
                ChunkTranscriptionResult("Part $index.", TranscriptionUsage(260.0, 0.001), "g$index")
            }
            val coordinator = TranscriptionCoordinator(
                store = InMemoryTranscriptStore(),
                api = api,
                audioPreparer = FakeAudioPreparer(durationSeconds = 560.0),
                tempRootDir = File(tempRoot, "chunks"),
                delayFn = {},
            )
            run(coordinator, audio)
            return api.requestedLanguages.toList()
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun resumingPartialJob_skipsCompletedChunksAndNeverRebillsThem() = runTest {
        val tempRoot = Files.createTempDirectory("coord_resume_").toFile()
        val cachedAudio = File(tempRoot, "source.audio").apply { writeText("audio") }
        try {
            val store = InMemoryTranscriptStore()
            store.saveChunk("job-resume", 0, "Already finished part one.", 0.001)

            val preparer = FakeAudioPreparer(durationSeconds = 560.0) // 2 chunks: 0 and 1
            val api = RecordingTranscriptionApi { index ->
                ChunkTranscriptionResult("Finished part ${index + 1}.", TranscriptionUsage(260.0, 0.002), "g$index")
            }

            val coordinator = TranscriptionCoordinator(
                store = store,
                api = api,
                audioPreparer = preparer,
                tempRootDir = File(tempRoot, "chunks"),
                delayFn = {},
            )

            val result = coordinator.runJob(
                jobId = "job-resume",
                title = "Resumed recording",
                audioFile = cachedAudio,
                apiKey = "sk-or-v1-test",
                modelId = "openai/whisper-large-v3-turbo",
            )

            assertEquals(listOf(1), preparer.extractedIndices)
            assertEquals(listOf(1), api.requestedIndices.toList())
            assertEquals(JobStatus.COMPLETED.name, result.status)
            assertEquals("Already finished part one. Finished part 2.", result.transcriptText)
            assertEquals(0.003, result.totalCost!!, 0.00001)
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun cancellation_preservesCompletedChunksAndMarksCancelled() = runTest {
        val tempRoot = Files.createTempDirectory("coord_cancel_").toFile()
        val cachedAudio = File(tempRoot, "source.audio").apply { writeText("audio") }
        try {
            val store = InMemoryTranscriptStore()
            val preparer = FakeAudioPreparer(durationSeconds = 560.0)
            val api = RecordingTranscriptionApi { index ->
                if (index == 0) {
                    ChunkTranscriptionResult("Saved chunk zero.", TranscriptionUsage(300.0, 0.001), "g0")
                } else {
                    throw CancellationException("user cancelled")
                }
            }

            val coordinator = TranscriptionCoordinator(
                store = store,
                api = api,
                audioPreparer = preparer,
                tempRootDir = File(tempRoot, "chunks"),
                initialConcurrency = 1,
                delayFn = {},
            )

            var cancelledThrown = false
            try {
                coordinator.runJob(
                    jobId = "job-cancel",
                    title = "Cancelled job",
                    audioFile = cachedAudio,
                    apiKey = "sk-or-v1-test",
                    modelId = "openai/whisper-large-v3-turbo",
                )
            } catch (_: CancellationException) {
                cancelledThrown = true
            }

            assertTrue(cancelledThrown)
            val persisted = store.getTranscript("job-cancel")!!
            assertEquals(JobStatus.CANCELLED.name, persisted.status)
            assertEquals(1, persisted.completedChunks)
            assertEquals("Saved chunk zero.", persisted.transcriptText)
            assertEquals(cachedAudio.absolutePath, persisted.cachedAudioPath)
            assertTrue(cachedAudio.exists())
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun pipelinedExecution_startsUploadingFirstChunkBeforeExtractingSecondChunk() = runTest {
        val tempRoot = Files.createTempDirectory("coord_pipe_").toFile()
        val cachedAudio = File(tempRoot, "source.audio").apply { writeText("audio") }
        val timeline = CopyOnWriteArrayList<String>()
        try {
            val store = InMemoryTranscriptStore()
            val preparer = object : AudioSourcePreparer {
                override fun probeDurationSeconds(audioFile: File): Double = 1150.0 // 4 chunks

                override fun extractChunk(
                    audioFile: File,
                    chunk: AudioChunk,
                    outputDir: File,
                ): ExtractedChunk {
                    outputDir.mkdirs()
                    timeline += "extract:${chunk.index}"
                    val out = File(outputDir, "chunk_${chunk.index}.m4a").apply {
                        writeBytes(byteArrayOf(1, 2, 3))
                    }
                    return ExtractedChunk(chunk.index, out, "audio/mp4")
                }
            }
            val api = RecordingTranscriptionApi { index ->
                timeline += "upload:$index"
                ChunkTranscriptionResult("Chunk $index.", TranscriptionUsage(280.0, 0.001), "g$index")
            }

            val coordinator = TranscriptionCoordinator(
                store = store,
                api = api,
                audioPreparer = preparer,
                tempRootDir = File(tempRoot, "chunks"),
                initialConcurrency = 1,
                delayFn = {},
            )

            val result = coordinator.runJob(
                jobId = "job-pipe",
                title = "Pipelined recording",
                audioFile = cachedAudio,
                apiKey = "sk-or-v1-test",
                modelId = "openai/whisper-large-v3-turbo",
            )

            assertEquals(JobStatus.COMPLETED.name, result.status)
            val upload0Idx = timeline.indexOf("upload:0")
            val extract3Idx = timeline.indexOf("extract:3")
            assertTrue(upload0Idx >= 0 && extract3Idx >= 0)
            assertTrue("Expected upload:0 before extract:3, got $timeline", upload0Idx < extract3Idx)
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun externalJobCancel_persistsCancelledStatusEvenWhenCoroutineIsCancelled() = runTest {
        val tempRoot = Files.createTempDirectory("coord_ext_cancel_").toFile()
        val cachedAudio = File(tempRoot, "source.audio").apply { writeText("audio") }
        try {
            val backingStore = InMemoryTranscriptStore()
            val cancellableStore = object : com.parthmule.transcriber.storage.TranscriptStore by backingStore {
                override suspend fun upsertTranscript(entity: com.parthmule.transcriber.storage.TranscriptEntity) {
                    currentCoroutineContext().ensureActive()
                    backingStore.upsertTranscript(entity)
                }
            }
            val chunk1Started = CompletableDeferred<Unit>()
            val neverFinishes = CompletableDeferred<ChunkTranscriptionResult>()

            val preparer = FakeAudioPreparer(durationSeconds = 560.0)
            val api = RecordingTranscriptionApi { index ->
                if (index == 0) {
                    ChunkTranscriptionResult("Saved chunk zero.", TranscriptionUsage(300.0, 0.001), "g0")
                } else {
                    chunk1Started.complete(Unit)
                    neverFinishes.await()
                }
            }

            val coordinator = TranscriptionCoordinator(
                store = cancellableStore,
                api = api,
                audioPreparer = preparer,
                tempRootDir = File(tempRoot, "chunks"),
                initialConcurrency = 1,
                delayFn = {},
            )

            val job = launch {
                coordinator.runJob(
                    jobId = "job-ext-cancel",
                    title = "Cancelled externally",
                    audioFile = cachedAudio,
                    apiKey = "sk-or-v1-test",
                    modelId = "openai/whisper-large-v3-turbo",
                )
            }

            chunk1Started.await()
            job.cancelAndJoin()

            val persisted = backingStore.getTranscript("job-ext-cancel")!!
            assertEquals(JobStatus.CANCELLED.name, persisted.status)
            assertEquals(1, persisted.completedChunks)
            assertEquals("Saved chunk zero.", persisted.transcriptText)
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun importedAudio_survivesWhenTheFinishedTranscriptCannotBeSaved() = runTest {
        val saved = InMemoryTranscriptStore()
        var diskFull = true
        val store = object : TranscriptStore by saved {
            override suspend fun upsertTranscript(entity: TranscriptEntity) {
                if (diskFull && entity.status == JobStatus.COMPLETED.name) error("disk full")
                saved.upsertTranscript(entity)
            }
        }
        withImportedAudio { audio, run ->
            val failed = run(store, FakeAudioPreparer(560.0))

            assertTrue(audio.exists())
            assertEquals(JobStatus.PARTIAL.name, failed.status)
            assertEquals(audio.absolutePath, failed.cachedAudioPath)

            diskFull = false
            assertEquals(JobStatus.COMPLETED.name, run(store, FakeAudioPreparer(560.0)).status)
            assertTrue(audio.exists())
        }
    }

    @Test
    fun unreadablePart_doesNotStopLaterParts() = runTest {
        val store = InMemoryTranscriptStore()
        withImportedAudio { audio, run ->
            val result = run(store, FailingPreparer { index -> if (index == 1) error("codec died") })

            assertEquals(JobStatus.PARTIAL.name, result.status)
            assertEquals(3 to 4, result.completedChunks to result.totalChunks)
            assertEquals(listOf(0, 2, 3), store.getCompletedChunks("job").map { it.chunkIndex })
            assertEquals(OpenRouterException.UnreadableAudio().userMessage, result.errorMessage)
            assertTrue("kept for another attempt", audio.exists())
        }
    }

    @Test
    fun missingSourceFile_stopsTheJob() = runTest {
        val attempted = mutableListOf<Int>()
        withImportedAudio { audio, run ->
            val result = run(
                InMemoryTranscriptStore(),
                FailingPreparer { index ->
                    attempted += index
                    if (index == 1) {
                        audio.delete()
                        error("source is gone")
                    }
                },
            )

            assertEquals(listOf(0, 1), attempted)
            assertEquals("The audio file is no longer on this phone.", result.errorMessage)
        }
    }

    @Test
    fun cancelledExtraction_cancelsTheJobInsteadOfSkippingThePart() = runTest {
        val store = InMemoryTranscriptStore()
        withImportedAudio { _, run ->
            runCatching {
                run(store, FailingPreparer { index -> if (index == 1) throw CancellationException("stop") })
            }
            assertEquals(JobStatus.CANCELLED.name, store.getTranscript("job")!!.status)
        }
    }

    private class FailingPreparer(private val beforeExtract: (Int) -> Unit) : AudioSourcePreparer {
        private val working = FakeAudioPreparer(durationSeconds = 1150.0) // 4 chunks

        override fun probeDurationSeconds(audioFile: File) = working.probeDurationSeconds(audioFile)

        override fun extractChunk(audioFile: File, chunk: AudioChunk, outputDir: File): ExtractedChunk {
            beforeExtract(chunk.index)
            return working.extractChunk(audioFile, chunk, outputDir)
        }
    }

    /** Resumes a two-part job whose first part, "First part.", is saved and summarized. */
    private suspend fun resumeSummarizedJob(
        savedText: String = "First part.",
        secondPart: suspend () -> ChunkTranscriptionResult,
    ): TranscriptEntity {
        val root = Files.createTempDirectory("coord_ai_").toFile()
        try {
            val audio = File(root, "source.audio").apply { writeText("audio") }
            val store = InMemoryTranscriptStore()
            store.upsertTranscript(
                TranscriptEntity(
                    id = "job-1", title = "Call", cachedAudioPath = audio.absolutePath, durationSeconds = 560.0,
                    modelId = "m", status = JobStatus.PARTIAL.name, completedChunks = 1, totalChunks = 2,
                    transcriptText = savedText, totalCost = null, errorMessage = null,
                    createdAtMillis = 1L, updatedAtMillis = 1L,
                    summaryText = "A call.", actionItemsJson = "{}", suggestedTitle = "T", summaryModelId = "c",
                    summaryCost = 0.001, translatedText = "Translated", translatedLanguage = "en",
                ),
            )
            store.saveChunk("job-1", 0, "First part.", 0.001)
            return TranscriptionCoordinator(
                store = store,
                api = RecordingTranscriptionApi { secondPart() },
                audioPreparer = FakeAudioPreparer(durationSeconds = 560.0),
                tempRootDir = File(root, "chunks"),
                delayFn = {},
            ).runJob("job-1", "Call", audio, "key", "openai/whisper-large-v3-turbo")
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun failedResume_keepsTheSummaryAndTranslation() = runTest {
        val result = resumeSummarizedJob { throw OpenRouterException.NetworkFailure() }

        assertEquals(JobStatus.PARTIAL.name, result.status)
        assertEquals("First part.", result.transcriptText)
        assertEquals("A call.", result.summaryText)
        assertEquals("{}", result.actionItemsJson)
        assertEquals("T", result.suggestedTitle)
        assertEquals("c", result.summaryModelId)
        assertEquals(0.001, result.summaryCost!!, 0.0)
        assertEquals("Translated", result.translatedText)
        assertEquals("en", result.translatedLanguage)
    }

    @Test
    fun newText_dropsTheOldSummaryAndTranslation() = runTest {
        val longer = resumeSummarizedJob { ChunkTranscriptionResult("Second part.", null, null) }
        assertEquals("First part. Second part.", longer.transcriptText)
        assertNull(longer.summaryText)
        assertNull(longer.translatedText)

        val editsReplaced = resumeSummarizedJob(savedText = "Edited part.") { throw OpenRouterException.NetworkFailure() }
        assertEquals("First part.", editsReplaced.transcriptText)
        assertNull(editsReplaced.summaryText)
        assertNull(editsReplaced.translatedText)
    }

    private suspend fun withImportedAudio(
        block: suspend (File, suspend (TranscriptStore, AudioSourcePreparer) -> TranscriptEntity) -> Unit,
    ) {
        val tempRoot = Files.createTempDirectory("coord_import_").toFile()
        try {
            val audio = File(tempRoot, "pending/job.audio").apply {
                parentFile!!.mkdirs()
                writeText("audio")
            }
            block(audio) { store, preparer ->
                TranscriptionCoordinator(
                    store = store,
                    api = RecordingTranscriptionApi { index ->
                        ChunkTranscriptionResult("Part $index.", TranscriptionUsage(300.0, 0.001), "g$index")
                    },
                    audioPreparer = preparer,
                    tempRootDir = File(tempRoot, "chunks"),
                    delayFn = {},
                ).runJob("job", "Call", audio, "sk-or-v1-test", "openai/whisper-large-v3-turbo")
            }
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    private fun timed(start: Double, end: Double, text: String, speaker: String? = null) =
        TranscriptSegmentData(start, end, text, speaker)

    private suspend fun runTimedJob(
        store: TranscriptStore,
        handler: suspend (Int) -> ChunkTranscriptionResult,
    ): TranscriptEntity {
        val root = Files.createTempDirectory("coord_timed_").toFile()
        try {
            val audio = File(root, "source.audio").apply { writeText("audio") }
            return TranscriptionCoordinator(
                store = store, api = RecordingTranscriptionApi(handler),
                audioPreparer = FakeAudioPreparer(durationSeconds = 560.0),
                tempRootDir = File(root, "chunks"), delayFn = {},
            ).runJob("job-1", "Call", audio, "key", "openai/whisper-large-v3-turbo")
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun segments_areSavedWithTimesInTheRecording() = runTest {
        val store = InMemoryTranscriptStore()
        runTimedJob(store) { index ->
            if (index == 0) {
                ChunkTranscriptionResult("One. Two.", null, null, listOf(timed(0.0, 4.0, "One.", "0"), timed(5.0, 9.0, "Two.", "1")))
            } else {
                ChunkTranscriptionResult("Three.", null, null, listOf(timed(12.0, 14.0, "Three.")))
            }
        }

        assertEquals(
            listOf(timed(0.0, 4.0, "One.", "0"), timed(5.0, 9.0, "Two.", "1"), timed(310.0, 312.0, "Three.")),
            store.getSegments("job-1"),
        )
    }

    @Test
    fun resume_keepsSavedSegmentsAndSpeakerNames() = runTest {
        val store = InMemoryTranscriptStore()
        runTimedJob(store) { index ->
            if (index == 1) throw OpenRouterException.NetworkFailure()
            ChunkTranscriptionResult("One.", null, null, listOf(timed(1.0, 4.0, "One.", "0")))
        }
        assertEquals(listOf(timed(1.0, 4.0, "One.", "0")), store.getSegments("job-1"))
        store.saveSpeakerNames("job-1", """{"0":"Asha"}""")

        val resumed = runTimedJob(store) { ChunkTranscriptionResult("Two.", null, null, listOf(timed(2.0, 4.0, "Two.", "0"))) }

        assertEquals("One. Two.", resumed.transcriptText)
        assertEquals("""{"0":"Asha"}""", resumed.speakerNamesJson)
        assertEquals(listOf(timed(1.0, 4.0, "One.", "0"), timed(300.0, 302.0, "Two.", "0")), store.getSegments("job-1"))
    }

    @Test
    fun partsWithoutTimestamps_getOneSegmentEachEvenFromOlderVersions() = runTest {
        val store = InMemoryTranscriptStore()
        store.upsertTranscript(
            TranscriptEntity(
                id = "job-1", title = "Call", cachedAudioPath = null, durationSeconds = 560.0, modelId = "m",
                status = JobStatus.PARTIAL.name, completedChunks = 1, totalChunks = 2, transcriptText = "Old part.",
                totalCost = null, errorMessage = null, createdAtMillis = 1L, updatedAtMillis = 1L,
            ),
        )
        store.saveChunk("job-1", 0, "Old part.", 0.001)

        runTimedJob(store) { ChunkTranscriptionResult("New part.", null, null) }

        assertEquals(
            listOf(timed(0.0, 300.0, "Old part."), timed(300.0, 560.0, "New part.")),
            store.getSegments("job-1"),
        )
    }

    @Test
    fun startingOver_dropsSpeakerNames() = runTest {
        val store = InMemoryTranscriptStore()
        runTimedJob(store) { ChunkTranscriptionResult("One.", null, null) }
        store.saveSpeakerNames("job-1", """{"0":"Asha"}""")
        store.deleteChunks("job-1")

        assertNull(runTimedJob(store) { ChunkTranscriptionResult("One again.", null, null) }.speakerNamesJson)
    }

    @Test
    fun failingToSaveSegments_keepsTheTextAndIsRepairedByTheNextSave() = runTest {
        val rows = InMemoryTranscriptStore()
        var failures = 2
        val store = object : TranscriptStore by rows {
            override suspend fun replaceSegments(jobId: String, segments: List<TranscriptSegmentData>) {
                if (failures-- > 0) throw java.io.IOException("disk full")
                rows.replaceSegments(jobId, segments)
            }
        }

        val saved = runTimedJob(store) { index ->
            ChunkTranscriptionResult("Part$index.", null, null, listOf(timed(5.0, 6.0, "Part$index.")))
        }

        assertEquals(JobStatus.COMPLETED.name, saved.status)
        assertEquals("Part0. Part1.", saved.transcriptText)
        assertEquals(listOf(timed(5.0, 6.0, "Part0."), timed(303.0, 304.0, "Part1.")), rows.getSegments("job-1"))
    }

    @Test
    fun resumeWithNothingLeftToTranscribe_stillTimesPartsWithoutSegments() = runTest {
        val store = InMemoryTranscriptStore()
        runTimedJob(store) { index ->
            ChunkTranscriptionResult("Part$index.", null, null, listOf(timed(5.0, 6.0, "Part$index.")))
        }
        store.replaceSegments("job-1", listOf(timed(5.0, 6.0, "Part0.")))

        runTimedJob(store) { error("nothing is missing") }

        assertEquals(
            listOf(timed(5.0, 6.0, "Part0."), timed(298.0, 560.0, "Part1.")),
            store.getSegments("job-1"),
        )
    }

    @Test
    fun chatMemory_survivesTranscribingAgain() = runTest {
        val store = InMemoryTranscriptStore()
        runTimedJob(store) { ChunkTranscriptionResult("One.", null, null) }
        store.updateChatMemory("job-1", "They asked who.", 6L)
        store.deleteChunks("job-1")

        val again = runTimedJob(store) { ChunkTranscriptionResult("Different.", null, null) }

        assertEquals("They asked who.", again.chatMemorySummary)
        assertEquals(6L, again.chatMemoryUpToMessageId)
    }

    private suspend fun InMemoryTranscriptStore.startOver(
        audio: File,
        answer: suspend (Int) -> ChunkTranscriptionResult,
    ) = TranscriptionCoordinator(
        store = this, api = RecordingTranscriptionApi { answer(it) }, audioPreparer = FakeAudioPreparer(560.0),
        tempRootDir = File(audio.parentFile, "again"), initialConcurrency = 1, delayFn = {},
    ).runJob("job", "Call", audio, "sk-or-v1-test", "nvidia/nemotron-3.5-transcribe", startOver = true)

    @Test
    fun startingOver_keepsAFinishedTranscriptUntilTheFirstNewPart() = runTest {
        val store = InMemoryTranscriptStore()
        withImportedAudio { audio, run ->
            run(store, FakeAudioPreparer(560.0))
            store.updateTranscriptText("job", "Edited text.")
            val finished = store.getTranscript("job")!!.copy(summaryText = "Paid for")
            store.upsertTranscript(finished)
            val parts = store.getCompletedChunks("job")
            fun TranscriptEntity.ignoringTimeAndError() = copy(updatedAtMillis = 0, errorMessage = null)

            val failed = store.startOver(audio) { throw OpenRouterException.InvalidKey() }
            assertEquals(finished.ignoringTimeAndError(), failed.ignoringTimeAndError())
            assertEquals(
                "The previous transcript was kept. " + OpenRouterException.InvalidKey().userMessage,
                failed.errorMessage,
            )

            runCatching { store.startOver(audio) { throw CancellationException("user cancelled") } }
            val cancelled = store.getTranscript("job")!!
            assertEquals(finished.ignoringTimeAndError(), cancelled.ignoringTimeAndError())
            assertNull("the user knows", cancelled.errorMessage)
            assertEquals(parts, store.getCompletedChunks("job"))

            val asked = mutableListOf<Int>()
            val redone = store.startOver(audio) { index ->
                if (asked.isEmpty()) assertEquals("Edited text.", store.getTranscript("job")!!.transcriptText)
                asked += index
                ChunkTranscriptionResult("New part$index.", TranscriptionUsage(300.0, 0.001), "g$index")
            }
            assertEquals("finished parts are not reused", listOf(0, 1), asked)
            assertEquals("New part0. New part1.", redone.transcriptText)
            assertEquals(JobStatus.COMPLETED.name, redone.status)
            assertEquals("nvidia/nemotron-3.5-transcribe", redone.modelId)
            assertNull(redone.summaryText)
        }
    }

    @Test
    fun retryStatus_saysWhyAndNeverShowsZeroSeconds() = runTest {
        val expected = listOf(
            OpenRouterException.NetworkFailure() to "No internet — retrying part 1 in 2s…",
            OpenRouterException.RateLimited(retryAfterSeconds = 0.2) to "OpenRouter busy — retrying part 1 in 1s…",
            OpenRouterException.InFlightBudget(retryAfterSeconds = 1.2) to "OpenRouter busy — retrying part 1 in 2s…",
            OpenRouterException.ProviderFailure(503, retryAfterSeconds = 3.0) to "Service error — retrying part 1 in 3s…",
        )
        for ((error, status) in expected) {
            assertEquals(listOf(status), retryStatuses(error))
        }
        // Credit held by the other upload: two parts, so that it is worth a retry.
        assertEquals(
            listOf("OpenRouter busy — retrying part 2 in 2s…"),
            retryStatuses(OpenRouterException.InsufficientCredits(), durationSeconds = 600.0, failingCall = 2),
        )
    }

    /** The retry lines shown when only upload number [failingCall] fails, with [error]. */
    private suspend fun retryStatuses(
        error: OpenRouterException,
        durationSeconds: Double = 60.0,
        failingCall: Int = 1,
    ): List<String> {
        val root = Files.createTempDirectory("coord_retry_").toFile()
        try {
            var calls = 0
            val lines = mutableListOf<String>()
            val result = TranscriptionCoordinator(
                store = InMemoryTranscriptStore(),
                api = RecordingTranscriptionApi {
                    if (++calls == failingCall) throw error
                    delay(1_000L)
                    ChunkTranscriptionResult("Done.", TranscriptionUsage(60.0, 0.001), "g")
                },
                audioPreparer = FakeAudioPreparer(durationSeconds), tempRootDir = File(root, "chunks"),
            ).runJob("job", "Call", File(root, "a.audio").apply { writeText("audio") }, "key", "openai/whisper-large-v3-turbo") {
                lines += it.statusLine
            }
            assertEquals(JobStatus.COMPLETED.name, result.status)
            return lines.filter { "retrying" in it }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun unexpectedError_isExplainedWithoutItsDetails() = runTest {
        val root = Files.createTempDirectory("coord_plain_").toFile()
        try {
            val audio = File(root, "a.audio").apply { writeText("audio") }
            for (message in listOf("Failed to instantiate extractor: /data/user/0/private.audio", "", null)) {
                val result = TranscriptionCoordinator(
                    store = InMemoryTranscriptStore(),
                    api = RecordingTranscriptionApi { error("unused") },
                    audioPreparer = object : AudioSourcePreparer {
                        override fun probeDurationSeconds(audioFile: File): Double = throw IOException(message)
                        override fun extractChunk(audioFile: File, chunk: AudioChunk, outputDir: File) = error("unused")
                    },
                    tempRootDir = File(root, "chunks"),
                ).runJob("job", "Call", audio, "key", "openai/whisper-large-v3-turbo")

                assertEquals(JobStatus.FAILED.name, result.status)
                assertEquals(
                    "This audio could not be read or saved. Check that the phone has free storage, then try again.",
                    result.errorMessage,
                )
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun failedPart_doesNotSoundLikeTheWholeJobStopped() = runTest {
        val lines = mutableListOf<String>()
        val root = Files.createTempDirectory("coord_failed_").toFile()
        try {
            val result = TranscriptionCoordinator(
                store = InMemoryTranscriptStore(),
                api = RecordingTranscriptionApi { throw OpenRouterException.Timeout() },
                audioPreparer = FakeAudioPreparer(60.0), tempRootDir = File(root, "chunks"),
            ).runJob("job", "Call", File(root, "a.audio").apply { writeText("audio") }, "key", "openai/whisper-large-v3-turbo") {
                lines += it.statusLine
            }
            assertEquals("Part 1 could not be transcribed.", lines.last())
            assertEquals(OpenRouterException.Timeout().userMessage, result.errorMessage)
        } finally {
            root.deleteRecursively()
        }
    }
}
