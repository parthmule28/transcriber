package com.parthmule.transcriber.network

import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.delay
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

    @Test
    fun concurrentInsufficientCredits_stepsDownToSerialAndRetries() = runTest {
        val attemptsByChunk = mutableMapOf<Int, Int>()
        val bothInFlight = kotlinx.coroutines.CompletableDeferred<Unit>()
        val entered = AtomicInteger(0)

        val api = FakeTranscriptionApi { index ->
            val attempt = synchronized(attemptsByChunk) {
                val next = (attemptsByChunk[index] ?: 0) + 1
                attemptsByChunk[index] = next
                next
            }
            if (attempt == 1) {
                if (entered.incrementAndGet() == 2) {
                    bothInFlight.complete(Unit)
                }
                bothInFlight.await()
                if (index == 1) {
                    throw OpenRouterException.InsufficientCredits()
                }
            }
            ChunkTranscriptionResult("Part $index done.", TranscriptionUsage(10.0, 0.001), "g$index")
        }

        val runner = ChunkTranscriptionRunner(
            api = api,
            initialConcurrency = 2,
            delayFn = {},
        )
        val report = runner.run(
            apiKey = "sk-or-v1-test",
            model = "openai/whisper-large-v3-turbo",
            chunks = listOf(
                PreparedChunk(0, File("chunk_0.m4a"), "audio/mp4"),
                PreparedChunk(1, File("chunk_1.m4a"), "audio/mp4"),
            ),
        )

        assertTrue(report.isComplete)
        assertEquals(2, attemptsByChunk[1])
    }

    @Test
    fun soloInsufficientCredits_failsWithoutRetrying() = runTest {
        val attempts = AtomicInteger(0)
        val api = FakeTranscriptionApi {
            attempts.incrementAndGet()
            throw OpenRouterException.InsufficientCredits()
        }

        val runner = ChunkTranscriptionRunner(api = api, initialConcurrency = 1, delayFn = {})
        val report = runner.run(
            apiKey = "sk-or-v1-test",
            model = "openai/whisper-large-v3-turbo",
            chunks = listOf(PreparedChunk(0, File("chunk_0.m4a"), "audio/mp4")),
        )

        assertFalse(report.isComplete)
        assertEquals(1, attempts.get())
        assertTrue(report.failedChunks[0] is OpenRouterException.InsufficientCredits)
    }

    @Test
    fun producerExtractsNextChunkWhilePreviousChunkIsUploadingAtSerialConcurrency() = runTest {
        val chunk0UploadStarted = kotlinx.coroutines.CompletableDeferred<Unit>()
        val chunk1Extracted = kotlinx.coroutines.CompletableDeferred<Unit>()

        val api = FakeTranscriptionApi { index ->
            if (index == 0) {
                chunk0UploadStarted.complete(Unit)
                // Wait until producer finishes extracting chunk 1 BEFORE chunk 0 finishes uploading.
                chunk1Extracted.await()
            }
            ChunkTranscriptionResult("Part $index done.", TranscriptionUsage(10.0, 0.001), "g$index")
        }

        val runner = ChunkTranscriptionRunner(api = api, initialConcurrency = 1, delayFn = {})
        val report = runner.runPipelined(
            apiKey = "sk-or-v1-test",
            model = "openai/whisper-large-v3-turbo",
            chunkIndices = listOf(0, 1),
            prepareChunk = { index ->
                if (index == 1) {
                    chunk0UploadStarted.await()
                    chunk1Extracted.complete(Unit)
                }
                PreparedChunk(index, File("chunk_$index.m4a"), "audio/mp4")
            },
        )

        assertTrue(report.isComplete)
        assertTrue(chunk1Extracted.isCompleted)
    }

    @Test
    fun inFlightBudgetDuringConcurrentStart_serializesRetriesWithoutColliding() = runTest {
        val active = AtomicInteger(0)
        val attemptsByChunk = ConcurrentHashMap<Int, AtomicInteger>()

        val api = FakeTranscriptionApi { index ->
            attemptsByChunk.computeIfAbsent(index) { AtomicInteger(0) }.incrementAndGet()
            try {
                if (active.incrementAndGet() > 1) {
                    throw OpenRouterException.InFlightBudget(retryAfterSeconds = 1.0)
                }
                delay(5_000L)
                ChunkTranscriptionResult("Part $index done.", TranscriptionUsage(10.0, 0.001), "g$index")
            } finally {
                active.decrementAndGet()
            }
        }

        val runner = ChunkTranscriptionRunner(
            api = api,
            initialConcurrency = 2,
            maxRetries = 3,
            delayFn = { delay(it) },
        )
        val report = runner.run(
            apiKey = "sk-or-v1-test",
            model = "openai/whisper-large-v3-turbo",
            chunks = (0..4).map { PreparedChunk(it, File("chunk_$it.m4a"), "audio/mp4") },
        )

        assertTrue(report.isComplete)
        assertTrue(report.failedChunks.isEmpty())
        assertEquals(5, report.completedChunks.size)
        assertEquals(2, attemptsByChunk[1]?.get())
        assertEquals(1, attemptsByChunk[2]?.get())
        assertEquals(1, attemptsByChunk[3]?.get())
        assertEquals(1, attemptsByChunk[4]?.get())
    }

    @Test
    fun invalidKey_failsFastWithoutPreparingOrUploadingRemainingChunks() = runTest {
        val preparedIndices = ConcurrentHashMap.newKeySet<Int>()
        val finishedIndices = ConcurrentHashMap.newKeySet<Int>()
        val uploadedIndices = ConcurrentHashMap.newKeySet<Int>()

        val api = FakeTranscriptionApi { index ->
            uploadedIndices.add(index)
            when (index) {
                0 -> throw OpenRouterException.InvalidKey()
                1 -> throw OpenRouterException.NetworkFailure()
                else -> ChunkTranscriptionResult("Part $index", TranscriptionUsage(10.0, 0.001), "g$index")
            }
        }

        val runner = ChunkTranscriptionRunner(
            api = api,
            initialConcurrency = 2,
            delayFn = { delay(it) },
        )
        val report = runner.runPipelined(
            apiKey = "sk-or-v1-expired",
            model = "openai/whisper-large-v3-turbo",
            chunkIndices = (0..9).toList(),
            prepareChunk = { index ->
                if (index >= 2) {
                    delay(100L)
                }
                preparedIndices.add(index)
                PreparedChunk(index, File("chunk_$index.m4a"), "audio/mp4")
            },
            onChunkFinished = { prepared ->
                finishedIndices.add(prepared.index)
            },
        )

        assertFalse(report.isComplete)
        assertTrue(report.fatalError is OpenRouterException.InvalidKey)
        assertTrue(report.primaryError() is OpenRouterException.InvalidKey)
        assertTrue((2..9).none { it in uploadedIndices })
        assertTrue(preparedIndices.size < 10)
        assertEquals(preparedIndices.toSet(), finishedIndices.toSet())
    }
}
