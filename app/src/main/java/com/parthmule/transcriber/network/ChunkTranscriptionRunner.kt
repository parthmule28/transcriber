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
import kotlinx.coroutines.channels.ClosedSendChannelException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore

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
        val error: OpenRouterException,
    ) : ChunkEvent
    data class Completed(val index: Int, val total: Int, val partialTranscript: String) : ChunkEvent
    data class Failed(val index: Int, val total: Int, val error: OpenRouterException) : ChunkEvent
}

data class ChunkRunReport(
    val completedChunks: Map<Int, String>,
    val failedChunks: Map<Int, OpenRouterException>,
    val totalCost: Double?,
    val totalChunks: Int,
    val fatalError: OpenRouterException? = null,
) {
    val isComplete: Boolean
        get() = failedChunks.isEmpty() && completedChunks.size == totalChunks

    fun assembledTranscript(): String = TranscriptAssembler.assemble(completedChunks)

    fun primaryError(): OpenRouterException? =
        fatalError ?: failedChunks.entries.minByOrNull { it.key }?.value
}

/**
 * Runs audio chunks against [TranscriptionApi] using a decoupled producer–consumer
 * pipeline (`Channel(capacity = 2)`):
 *
 * - One dedicated producer extracts chunks sequentially (ideal for reusing a single
 *   `MediaExtractor`) without ever waiting on `uploadGate`.
 * - Consumer workers upload chunks concurrently starting at [initialConcurrency]
 *   (default 2), automatically stepping down to 1 on `402` concurrent credit holds
 *   or `429` rate limits.
 * - Lost connections and `5xx` errors are retried without slowing down. Timeouts are not
 *   retried, because the provider may have finished, and billed, that chunk.
 * - A connection that stays lost through every retry stops the job, as a refused key does.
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
        language: String? = null,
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
        language: String? = null,
        prepareChunk: suspend (index: Int) -> PreparedChunk,
        onChunkFinished: (PreparedChunk) -> Unit = {},
        onEvent: (ChunkEvent) -> Unit = {},
    ): ChunkRunReport = coroutineScope {
        val completed = ConcurrentHashMap<Int, String>()
        val failed = ConcurrentHashMap<Int, OpenRouterException>()
        val costs = ConcurrentHashMap<Int, Double?>()
        val hasMissingCost = AtomicInteger(0)

        val workerCount = initialConcurrency.coerceAtLeast(1)
        val uploadGate = Semaphore(workerCount)
        val retiredPermits = AtomicInteger(0)
        val maxRetirablePermits = workerCount - 1
        fun tryRetirePermit(): Boolean {
            while (true) {
                val current = retiredPermits.get()
                if (current >= maxRetirablePermits) return false
                if (retiredPermits.compareAndSet(current, current + 1)) return true
            }
        }
        val throttledToSerial = AtomicBoolean(false)
        val inFlight = AtomicInteger(0)
        val fatalError = AtomicReference<OpenRouterException?>(null)
        val childCancellation = AtomicReference<CancellationException?>(null)

        val channel = Channel<PreparedChunk>(
            capacity = PREFETCH_CAPACITY,
            onUndeliveredElement = { undelivered -> onChunkFinished(undelivered) },
        )

        val producer = launch {
            try {
                for (chunkIndex in chunkIndices) {
                    if (fatalError.get() != null) break
                    val prepared = try {
                        prepareChunk(chunkIndex)
                    } catch (cancelled: CancellationException) {
                        if (fatalError.get() == null) {
                            childCancellation.compareAndSet(null, cancelled)
                        }
                        throw cancelled
                    } catch (error: OpenRouterException) {
                        failed[chunkIndex] = error
                        onEvent(ChunkEvent.Failed(chunkIndex, totalChunks, error))
                        continue
                    }
                    try {
                        channel.send(prepared)
                    } catch (_: ClosedSendChannelException) {
                        onChunkFinished(prepared)
                        break
                    } catch (cancelled: CancellationException) {
                        onChunkFinished(prepared)
                        if (fatalError.get() == null) {
                            childCancellation.compareAndSet(null, cancelled)
                        }
                        throw cancelled
                    }
                }
            } finally {
                channel.close()
            }
        }

        fun onFatalError(error: OpenRouterException) {
            if (fatalError.compareAndSet(null, error)) {
                producer.cancel()
                channel.close()
            }
        }

        val consumers = (0 until workerCount).map {
            launch {
                for (prepared in channel) {
                    try {
                        if (fatalError.get() != null) continue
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
                            uploadGate = uploadGate,
                            throttledToSerial = throttledToSerial,
                            tryRetirePermit = ::tryRetirePermit,
                            hasFatalError = { fatalError.get() != null },
                            onFatalError = ::onFatalError,
                            onEvent = onEvent,
                        )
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
            fatalError = fatalError.get(),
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
        uploadGate: Semaphore,
        throttledToSerial: AtomicBoolean,
        tryRetirePermit: () -> Boolean,
        hasFatalError: () -> Boolean,
        onFatalError: (OpenRouterException) -> Unit,
        onEvent: (ChunkEvent) -> Unit,
    ) {
        onEvent(ChunkEvent.Started(chunk.index, total))
        var attempt = 0
        while (true) {
            uploadGate.acquire()
            // Another part may have stopped the job while this one waited to retry or for its turn.
            if (hasFatalError()) {
                uploadGate.release()
                return
            }
            val concurrentAtCall = inFlight.incrementAndGet()
            var retryError: OpenRouterException? = null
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
                val isBusy = error is OpenRouterException.InFlightBudget ||
                    error is OpenRouterException.RateLimited ||
                    isConcurrentCreditHold
                val isBriefFailure = error is OpenRouterException.NetworkFailure ||
                    (error is OpenRouterException.ProviderFailure && error.statusCode in 500..599)
                val retryable = isBusy || isBriefFailure
                // Uploading fewer parts at once only helps when OpenRouter is busy.
                if (isBusy) {
                    throttledToSerial.set(true)
                }
                if (!retryable || attempt >= maxRetries) {
                    failed[chunk.index] = error
                    onEvent(ChunkEvent.Failed(chunk.index, total, error))
                    val isFatalJobError = error is OpenRouterException.InvalidKey ||
                        error is OpenRouterException.Forbidden ||
                        // Out of retries, so the phone is offline and the other parts would fail too.
                        error is OpenRouterException.NetworkFailure ||
                        (error is OpenRouterException.InsufficientCredits && !isConcurrentCreditHold)
                    if (isFatalJobError) {
                        onFatalError(error)
                    }
                    return
                }
                retryError = error
            } finally {
                inFlight.decrementAndGet()
                val shouldRetire = throttledToSerial.get() && tryRetirePermit()
                if (!shouldRetire) {
                    uploadGate.release()
                }
            }

            val error = retryError ?: return
            if (hasFatalError()) return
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
                    error = error,
                ),
            )
            delayFn(cappedDelayMillis)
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
