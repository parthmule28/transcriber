package com.parthmule.transcriber.network

import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.currentTime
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

@OptIn(ExperimentalCoroutinesApi::class)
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

    /** Runs one part that fails with [error] every time, and returns the uploads and the waits. */
    private suspend fun uploadsWhenAlwaysFailing(error: OpenRouterException): Pair<Int, List<Long>> {
        val uploads = AtomicInteger(0)
        val waits = mutableListOf<Long>()
        val report = ChunkTranscriptionRunner(
            api = FakeTranscriptionApi {
                uploads.incrementAndGet()
                throw error
            },
            delayFn = { waits += it },
        ).run("key", "model", listOf(PreparedChunk(0, File("chunk_0.m4a"), "audio/mp4")))
        assertEquals(error, report.failedChunks[0])
        return uploads.get() to waits
    }

    @Test
    fun briefFailures_areRetriedWithGrowingWaitsUpToTheLimit() = runTest {
        for (
            error in listOf(
                OpenRouterException.NetworkFailure(),
                OpenRouterException.ProviderFailure(500),
                OpenRouterException.ProviderFailure(503),
                OpenRouterException.ProviderFailure(599),
            )
        ) {
            assertEquals("$error", 4 to listOf(2_000L, 4_000L, 8_000L), uploadsWhenAlwaysFailing(error))
        }
    }

    @Test
    fun providerFailure_waitsAsLongAsTheServerAsks() = runTest {
        val error = OpenRouterException.ProviderFailure(503, retryAfterSeconds = 5.0)
        assertEquals(4 to listOf(5_000L, 5_000L, 5_000L), uploadsWhenAlwaysFailing(error))
    }

    @Test
    fun failuresThatMayBeBilledOrWouldRepeat_areNotRetried() = runTest {
        for (
            error in listOf(
                OpenRouterException.Timeout(statusCode = null),
                OpenRouterException.Timeout(408),
                OpenRouterException.Timeout(504),
                OpenRouterException.Timeout(524),
                OpenRouterException.ProviderFailure(200),
                OpenRouterException.ProviderFailure(418),
                OpenRouterException.InvalidRequest(),
                OpenRouterException.InvalidKey(),
                OpenRouterException.Forbidden(),
                OpenRouterException.ModelUnavailable(),
                OpenRouterException.UnreadableAudio(),
            )
        ) {
            assertEquals("$error", 1 to emptyList<Long>(), uploadsWhenAlwaysFailing(error))
        }
    }

    /** The most parts uploading at once after part 0 failed once with [error]. */
    private suspend fun uploadsAtOnceAfter(error: OpenRouterException): Int {
        val active = AtomicInteger(0)
        val hasFailed = AtomicInteger(0)
        var mostAtOnce = 0
        val report = ChunkTranscriptionRunner(
            api = FakeTranscriptionApi { index ->
                if (index == 0 && hasFailed.compareAndSet(0, 1)) throw error
                try {
                    mostAtOnce = maxOf(mostAtOnce, active.incrementAndGet())
                    delay(5_000L)
                    ChunkTranscriptionResult("Part $index.", TranscriptionUsage(10.0, 0.001), "g$index")
                } finally {
                    active.decrementAndGet()
                }
            },
            initialConcurrency = 2,
        ).run("key", "model", (0..5).map { PreparedChunk(it, File("chunk_$it.m4a"), "audio/mp4") })
        assertTrue("$error", report.isComplete)
        return mostAtOnce
    }

    @Test
    fun briefFailure_doesNotSlowDownTheRestOfTheJob() = runTest {
        assertEquals(2, uploadsAtOnceAfter(OpenRouterException.NetworkFailure()))
        assertEquals(2, uploadsAtOnceAfter(OpenRouterException.ProviderFailure(502)))
        assertEquals("busy", 1, uploadsAtOnceAfter(OpenRouterException.RateLimited()))
        assertEquals("busy", 1, uploadsAtOnceAfter(OpenRouterException.InFlightBudget()))
    }

    @Test
    fun fatalError_stopsPartsThatAreWaitingToRetry() = runTest {
        val uploads = ConcurrentHashMap<Int, AtomicInteger>()
        val report = ChunkTranscriptionRunner(
            api = FakeTranscriptionApi { index ->
                uploads.computeIfAbsent(index) { AtomicInteger(0) }.incrementAndGet()
                if (index == 1) throw OpenRouterException.NetworkFailure()
                delay(1_000L)
                throw OpenRouterException.InvalidKey()
            },
            initialConcurrency = 2,
        ).run("key", "model", (0..1).map { PreparedChunk(it, File("chunk_$it.m4a"), "audio/mp4") })

        assertEquals(1, uploads.getValue(1).get())
        assertFalse(report.isComplete)
        assertTrue(report.primaryError() is OpenRouterException.InvalidKey)
    }

    @Test
    fun fatalError_stopsPartsThatAreWaitingForTheirTurn() = runTest {
        var uploadsOfPartOne = 0
        val report = ChunkTranscriptionRunner(
            api = FakeTranscriptionApi { index ->
                if (index == 1) {
                    uploadsOfPartOne++
                    throw OpenRouterException.RateLimited() // Leaves one upload at a time.
                }
                delay(5_000L) // Part 1 is done waiting and queues behind this upload.
                throw OpenRouterException.InvalidKey()
            },
            initialConcurrency = 2,
        ).run("key", "model", (0..1).map { PreparedChunk(it, File("chunk_$it.m4a"), "audio/mp4") })

        assertEquals(1, uploadsOfPartOne)
        assertTrue(report.primaryError() is OpenRouterException.InvalidKey)
    }

    @Test
    fun stayingOffline_stopsTheJobInsteadOfRetryingEveryPart() = runTest {
        val uploads = ConcurrentHashMap<Int, AtomicInteger>()
        val report = ChunkTranscriptionRunner(
            api = FakeTranscriptionApi { index ->
                uploads.computeIfAbsent(index) { AtomicInteger(0) }.incrementAndGet()
                throw OpenRouterException.NetworkFailure()
            },
        ).run("key", "model", (0..23).map { PreparedChunk(it, File("chunk_$it.m4a"), "audio/mp4") })

        assertEquals("only the two parts already started", setOf(0, 1), uploads.keys.toSet())
        assertEquals("all retries of one part", 14_000L, currentTime)
        assertTrue(report.fatalError is OpenRouterException.NetworkFailure)
        assertFalse(report.isComplete)
    }

    @Test
    fun connectionThatReturnsWithinTheRetries_finishesTheJob() = runTest {
        val report = ChunkTranscriptionRunner(
            api = FakeTranscriptionApi { index ->
                if (currentTime < 14_000L) throw OpenRouterException.NetworkFailure()
                ChunkTranscriptionResult("Part $index.", TranscriptionUsage(10.0, 0.001), "g$index")
            },
        ).run("key", "model", (0..5).map { PreparedChunk(it, File("chunk_$it.m4a"), "audio/mp4") })

        assertTrue(report.isComplete)
    }

    @Test
    fun serverErrorsOnOnePart_doNotStopTheOthers() = runTest {
        val report = ChunkTranscriptionRunner(
            api = FakeTranscriptionApi { index ->
                if (index == 0) throw OpenRouterException.ProviderFailure(503)
                ChunkTranscriptionResult("Part $index.", TranscriptionUsage(10.0, 0.001), "g$index")
            },
        ).run("key", "model", (0..5).map { PreparedChunk(it, File("chunk_$it.m4a"), "audio/mp4") })

        assertNull(report.fatalError)
        assertEquals((1..5).toSet(), report.completedChunks.keys)
    }

    @Test
    fun cancellingWhileAPartWaitsToRetry_stopsTheJob() = runTest {
        var uploads = 0
        val finished = mutableListOf<Int>()
        val job = launch {
            ChunkTranscriptionRunner(
                api = FakeTranscriptionApi {
                    uploads++
                    throw OpenRouterException.NetworkFailure()
                },
            ).runPipelined(
                apiKey = "key", model = "model", chunkIndices = listOf(0),
                prepareChunk = { PreparedChunk(it, File("chunk_$it.m4a"), "audio/mp4") },
                onChunkFinished = { finished += it.index },
            )
        }
        delay(1_000L)
        job.cancelAndJoin()

        assertTrue(job.isCancelled)
        assertEquals(1, uploads)
        assertEquals("its file is cleaned up", listOf(0), finished)
    }
}
