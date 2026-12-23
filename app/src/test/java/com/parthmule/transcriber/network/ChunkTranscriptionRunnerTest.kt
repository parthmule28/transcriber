package com.parthmule.transcriber.network

import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeTranscriptionApi(
    private val handler: suspend (index: Int) -> ChunkTranscriptionResult,
) : TranscriptionApi {
    override suspend fun checkKey(apiKey: String): KeyStatus =
        KeyStatus("test", 1.0, 0.0, true)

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
        return handler(index)
    }
}

class ChunkTranscriptionRunnerTest {

    @Test
    fun runsMultipleChunks_deduplicatesOverlapAndSumsCosts() = runTest {
        val chunks = listOf(
            PreparedChunk(0, File("chunk_0.m4a"), "audio/mp4"),
            PreparedChunk(1, File("chunk_1.m4a"), "audio/mp4"),
        )
        val api = FakeTranscriptionApi { index ->
            if (index == 0) {
                ChunkTranscriptionResult("We left early yesterday morning.", TranscriptionUsage(300.0, 0.001), "g0")
            } else {
                ChunkTranscriptionResult("Yesterday morning, we visited Mom.", TranscriptionUsage(200.0, 0.002), "g1")
            }
        }

        val runner = ChunkTranscriptionRunner(api, delayFn = {})
        val report = runner.run(
            apiKey = "sk-or-v1-test",
            model = "openai/whisper-large-v3-turbo",
            chunks = chunks,
        )

        assertTrue(report.isComplete)
        assertEquals("We left early yesterday morning, we visited Mom.", report.assembledTranscript())
        assertEquals(0.003, report.totalCost!!, 0.00001)
    }

    @Test
    fun inFlightBudgetError_retriesWithCappedDelayAndSucceeds() = runTest {
        val attempts = AtomicInteger(0)
        val delays = mutableListOf<Long>()
        val events = mutableListOf<ChunkEvent>()

        val api = FakeTranscriptionApi {
            if (attempts.incrementAndGet() == 1) {
                throw OpenRouterException.InFlightBudget(retryAfterSeconds = 3600.0)
            }
            ChunkTranscriptionResult("Recovered", TranscriptionUsage(10.0, 0.001), "g0")
        }

        val runner = ChunkTranscriptionRunner(
            api = api,
            maxRetryDelayMillis = 10_000L,
            delayFn = { delays += it },
        )
        val report = runner.run(
            apiKey = "sk-or-v1-test",
            model = "openai/whisper-large-v3-turbo",
            chunks = listOf(PreparedChunk(0, File("chunk_0.m4a"), "audio/mp4")),
            onEvent = { events += it },
        )

        assertTrue(report.isComplete)
        assertEquals(2, attempts.get())
        assertEquals(listOf(10_000L), delays)
        assertTrue(events.any { it is ChunkEvent.Retrying })
    }

    @Test
    fun partialFailure_keepsCompletedChunksAndSuppressesTotalCost() = runTest {
        val chunks = listOf(
            PreparedChunk(0, File("chunk_0.m4a"), "audio/mp4"),
            PreparedChunk(1, File("chunk_1.m4a"), "audio/mp4"),
        )
        val api = FakeTranscriptionApi { index ->
            if (index == 1) throw OpenRouterException.Forbidden()
            ChunkTranscriptionResult("Chunk zero ok.", TranscriptionUsage(60.0, 0.001), "g0")
        }

        val runner = ChunkTranscriptionRunner(api, delayFn = {})
        val report = runner.run(
            apiKey = "sk-or-v1-test",
            model = "openai/whisper-large-v3-turbo",
            chunks = chunks,
        )

        assertFalse(report.isComplete)
        assertEquals("Chunk zero ok.", report.assembledTranscript())
        assertTrue(report.failedChunks[1] is OpenRouterException.Forbidden)
        assertNull(report.totalCost)
    }
}
