package com.parthmule.transcriber.network

import com.parthmule.transcriber.domain.TranscriptAssembler
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.pow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

data class PreparedChunk(
    val index: Int,
    val file: File,
    val mimeType: String,
)

sealed interface ChunkEvent {
    data class Started(val index: Int, val total: Int) : ChunkEvent
    data class Retrying(
        val index: Int,
        val total: Int,
        val attempt: Int,
        val delaySeconds: Double,
        val statusCode: Int?,
    ) : ChunkEvent
    data class Completed(val index: Int, val total: Int, val partialTranscript: String) : ChunkEvent
    data class Failed(val index: Int, val total: Int, val error: OpenRouterException) : ChunkEvent
}

data class ChunkRunReport(
    val completedChunks: Map<Int, String>,
    val failedChunks: Map<Int, OpenRouterException>,
    val totalCost: Double?,
    val totalChunks: Int,
) {
    val isComplete: Boolean
        get() = failedChunks.isEmpty() && completedChunks.size == totalChunks

    fun assembledTranscript(): String = TranscriptAssembler.assemble(completedChunks)
}

/**
 * Runs audio chunks against [TranscriptionApi] using a decoupled producer–consumer
 * pipeline (`Channel(capacity = 2)`):
 *
 * - One dedicated producer extracts chunks sequentially (ideal for reusing a single
 *   `MediaExtractor`) without ever waiting on the upload [serialLock].
 * - Consumer workers upload chunks concurrently starting at [initialConcurrency]
 *   (default 2), automatically stepping down to 1 on `402` concurrent credit holds
 *   or `429` rate limits.
 */
class ChunkTranscriptionRunner(
    private val api: TranscriptionApi,
    private val initialConcurrency: Int = DEFAULT_CONCURRENCY,
    private val maxRetries: Int = DEFAULT_MAX_RETRIES,
    private val baseRetryDelayMillis: Long = DEFAULT_BASE_RETRY_DELAY_MILLIS,
    private val maxRetryDelayMillis: Long = DEFAULT_MAX_RETRY_DELAY_MILLIS,
    private val delayFn: suspend (Long) -> Unit = ::delay,
) {
    suspend fun run(
        apiKey: String,
        model: String,
        chunks: List<PreparedChunk>,
        language: String? = "en",
        onEvent: (ChunkEvent) -> Unit = {},
    ): ChunkRunReport {
        val byIndex = chunks.associateBy { it.index }
        return runPipelined(
            apiKey = apiKey,
            model = model,
            chunkIndices = chunks.map { it.index },
            totalChunks = chunks.size,
            language = language,
            prepareChunk = { index -> byIndex.getValue(index) },
            onEvent = onEvent,
        )
    }

    suspend fun runPipelined(
        apiKey: String,
        model: String,
        chunkIndices: List<Int>,
        totalChunks: Int = chunkIndices.size,
        language: String? = "en",
        prepareChunk: suspend (index: Int) -> PreparedChunk,
        onChunkFinished: (PreparedChunk) -> Unit = {},
        onEvent: (ChunkEvent) -> Unit = {},
    ): ChunkRunReport = coroutineScope {
        val completed = ConcurrentHashMap<Int, String>()
        val failed = ConcurrentHashMap<Int, OpenRouterException>()
        val costs = ConcurrentHashMap<Int, Double?>()
        val hasMissingCost = AtomicInteger(0)

        val serialLock = Semaphore(1)
        val throttledToSerial = AtomicBoolean(false)
        val inFlight = AtomicInteger(0)
        val childCancellation = AtomicReference<CancellationException?>(null)
        val workerCount = initialConcurrency.coerceAtLeast(1)

        val channel = Channel<PreparedChunk>(
            capacity = PREFETCH_CAPACITY,
            onUndeliveredElement = { undelivered -> onChunkFinished(undelivered) },
        )

        val producer = launch {
            try {
                for (chunkIndex in chunkIndices) {
                    val prepared = try {
                        prepareChunk(chunkIndex)
                    } catch (cancelled: CancellationException) {
                        childCancellation.compareAndSet(null, cancelled)
                        throw cancelled
                    } catch (error: OpenRouterException) {
                        failed[chunkIndex] = error
                        onEvent(ChunkEvent.Failed(chunkIndex, totalChunks, error))
                        continue
                    }
                    channel.send(prepared)
                }
            } finally {
                channel.close()
            }
        }

        val consumers = (0 until workerCount).map {
            launch {
                for (prepared in channel) {
                    try {
                        if (throttledToSerial.get()) {
                            serialLock.withPermit {
                                processChunk(
                                    apiKey = apiKey,
                                    model = model,
                                    language = language,
                                    chunk = prepared,
                                    total = totalChunks,
                                    completed = completed,
                                    failed = failed,
                                    costs = costs,
                                    hasMissingCost = hasMissingCost,
                                    inFlight = inFlight,
                                    onThrottle = { throttledToSerial.set(true) },
                                    onEvent = onEvent,
                                )
                            }
                        } else {
                            processChunk(
                                apiKey = apiKey,
                                model = model,
                                language = language,
                                chunk = prepared,
                                total = totalChunks,
                                completed = completed,
                                failed = failed,
                                costs = costs,
                                hasMissingCost = hasMissingCost,
                                inFlight = inFlight,
                                onThrottle = { throttledToSerial.set(true) },
                                onEvent = onEvent,
                            )
                        }
                    } catch (cancelled: CancellationException) {
                        childCancellation.compareAndSet(null, cancelled)
                        producer.cancel()
                        throw cancelled
                    } finally {
                        onChunkFinished(prepared)
                    }
                }
            }
        }

        try {
            consumers.joinAll()
            producer.join()
        } catch (cancelled: CancellationException) {
            producer.cancel()
            consumers.forEach { it.cancel() }
            throw cancelled
        }

        childCancellation.get()?.let { throw it }

        val totalCost = if (
            failed.isEmpty() &&
            completed.size == chunkIndices.size &&
            chunkIndices.isNotEmpty() &&
            hasMissingCost.get() == 0
        ) {
            costs.values.filterNotNull().sum()
        } else {
            null
        }

        ChunkRunReport(
            completedChunks = completed.toMap(),
            failedChunks = failed.toMap(),
            totalCost = totalCost,
            totalChunks = totalChunks,
        )
    }

    private suspend fun processChunk(
        apiKey: String,
        model: String,
        language: String?,
        chunk: PreparedChunk,
        total: Int,
        completed: ConcurrentHashMap<Int, String>,
        failed: ConcurrentHashMap<Int, OpenRouterException>,
        costs: ConcurrentHashMap<Int, Double?>,
        hasMissingCost: AtomicInteger,
        inFlight: AtomicInteger,
        onThrottle: () -> Unit,
        onEvent: (ChunkEvent) -> Unit,
    ) {
        onEvent(ChunkEvent.Started(chunk.index, total))
        var attempt = 0
        while (true) {
            val concurrentAtCall = inFlight.incrementAndGet()
            try {
                val result = api.transcribeChunk(
                    apiKey = apiKey,
                    audioFile = chunk.file,
                    mimeType = chunk.mimeType,
                    model = model,
                    language = language,
                )
                completed[chunk.index] = result.text
                val cost = result.usage?.cost
                if (cost == null) {
                    hasMissingCost.incrementAndGet()
                } else {
                    costs[chunk.index] = cost
                }
                val partial = synchronized(completed) {
                    TranscriptAssembler.assemble(completed)
                }
                onEvent(ChunkEvent.Completed(chunk.index, total, partial))
                return
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: OpenRouterException) {
                val isConcurrentCreditHold =
                    error is OpenRouterException.InsufficientCredits && concurrentAtCall > 1
                val retryable = error is OpenRouterException.InFlightBudget ||
                    error is OpenRouterException.RateLimited ||
                    isConcurrentCreditHold
                if (retryable) {
                    onThrottle()
                }
                if (!retryable || attempt >= maxRetries) {
                    failed[chunk.index] = error
                    onEvent(ChunkEvent.Failed(chunk.index, total, error))
                    return
                }

                val rawDelayMillis = error.retryAfterSeconds
                    ?.let { ceil(it * 1000.0).toLong() }
                    ?: (baseRetryDelayMillis * 2.0.pow(attempt)).toLong()
                val cappedDelayMillis = min(rawDelayMillis.coerceAtLeast(0L), maxRetryDelayMillis)
                attempt += 1
                onEvent(
                    ChunkEvent.Retrying(
                        index = chunk.index,
                        total = total,
                        attempt = attempt,
                        delaySeconds = cappedDelayMillis / 1000.0,
                        statusCode = error.statusCode,
                    ),
                )
                delayFn(cappedDelayMillis)
            } finally {
                inFlight.decrementAndGet()
            }
        }
    }

    companion object {
        const val DEFAULT_CONCURRENCY = 2
        const val PREFETCH_CAPACITY = 2
        const val DEFAULT_MAX_RETRIES = 3
        const val DEFAULT_BASE_RETRY_DELAY_MILLIS = 2_000L
        const val DEFAULT_MAX_RETRY_DELAY_MILLIS = 10_000L
    }
}
