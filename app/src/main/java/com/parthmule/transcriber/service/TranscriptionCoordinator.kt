package com.parthmule.transcriber.service

import com.parthmule.transcriber.audio.AudioExtractionSession
import com.parthmule.transcriber.audio.AudioProbeInfo
import com.parthmule.transcriber.audio.ExtractedChunk
import com.parthmule.transcriber.domain.AudioChunk
import com.parthmule.transcriber.domain.ChunkPlanner
import com.parthmule.transcriber.domain.TranscriptAssembler
import com.parthmule.transcriber.network.ChunkEvent
import com.parthmule.transcriber.network.ChunkTranscriptionResult
import com.parthmule.transcriber.network.ChunkTranscriptionRunner
import com.parthmule.transcriber.network.KeyStatus
import com.parthmule.transcriber.network.OpenRouterException
import com.parthmule.transcriber.network.PreparedChunk
import com.parthmule.transcriber.network.TranscriptionApi
import com.parthmule.transcriber.storage.JobStatus
import com.parthmule.transcriber.storage.TranscriptEntity
import com.parthmule.transcriber.storage.TranscriptStore
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

interface AudioSourcePreparer {
    fun probeDurationSeconds(audioFile: File): Double

    fun probeAudio(audioFile: File): AudioProbeInfo =
        AudioProbeInfo(durationSeconds = probeDurationSeconds(audioFile), mimeType = null)

    fun extractChunk(audioFile: File, chunk: AudioChunk, outputDir: File): ExtractedChunk

    fun extractChunk(
        audioFile: File,
        chunk: AudioChunk,
        outputDir: File,
        knownMimeType: String?,
    ): ExtractedChunk = extractChunk(audioFile, chunk, outputDir)

    fun openSession(audioFile: File): AudioExtractionSession = object : AudioExtractionSession {
        override val info: AudioProbeInfo by lazy { probeAudio(audioFile) }
        override fun extractChunk(
            chunk: AudioChunk,
            outputDir: File,
            isCancelled: () -> Boolean,
        ): ExtractedChunk =
            this@AudioSourcePreparer.extractChunk(audioFile, chunk, outputDir, info.mimeType)
        override fun close() {}
    }
}

data class ActiveJobState(
    val jobId: String,
    val title: String,
    val modelId: String,
    val completedChunks: Int,
    val totalChunks: Int,
    val statusLine: String,
    val liveTranscript: String,
)

/**
 * Coordinates pipelined chunk extraction, OpenRouter transcription, Room checkpointing,
 * resume-without-rebilling, and cleanup of temporary/cached audio files.
 */
class TranscriptionCoordinator(
    private val store: TranscriptStore,
    private val api: TranscriptionApi,
    private val audioPreparer: AudioSourcePreparer,
    private val tempRootDir: File,
    private val initialConcurrency: Int = ChunkTranscriptionRunner.DEFAULT_CONCURRENCY,
    private val delayFn: suspend (Long) -> Unit = ::delay,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {
    suspend fun runJob(
        jobId: String,
        title: String,
        audioFile: File,
        apiKey: String,
        modelId: String,
        language: String? = null,
        onProgress: (ActiveJobState) -> Unit = {},
    ): TranscriptEntity {
        val existingEntity = store.getTranscript(jobId)
        val createdAt = existingEntity?.createdAtMillis ?: nowMillis()
        val jobTempDir = File(tempRootDir, jobId)
        val sourceAudioPath = audioFile.absolutePath

        var durationSeconds = existingEntity?.durationSeconds ?: 0.0
        var totalChunks = existingEntity?.totalChunks ?: 0
        val completedText = ConcurrentHashMap<Int, String>()
        val completedCosts = ConcurrentHashMap<Int, Double?>()
        val fileToChunkIndex = ConcurrentHashMap<String, Int>()
        val missingCost = AtomicBoolean(false)

        try {
            val savedChunks = store.getCompletedChunks(jobId)
            for (chunk in savedChunks) {
                completedText[chunk.chunkIndex] = chunk.text
                if (chunk.cost == null) {
                    missingCost.set(true)
                } else {
                    completedCosts[chunk.chunkIndex] = chunk.cost
                }
            }

            onProgress(
                ActiveJobState(
                    jobId = jobId,
                    title = title,
                    modelId = modelId,
                    completedChunks = completedText.size,
                    totalChunks = totalChunks,
                    statusLine = "Preparing audio…",
                    liveTranscript = TranscriptAssembler.assemble(completedText),
                ),
            )

            audioPreparer.openSession(audioFile).use { session ->
                val probe = session.info
                durationSeconds = probe.durationSeconds
                val planned = ChunkPlanner.plan(durationSeconds)
                val spanByIndex = planned.associateBy { it.index }
                totalChunks = planned.size

                val initialText = TranscriptAssembler.assemble(completedText)
                store.upsertTranscript(
                    TranscriptEntity(
                        id = jobId,
                        title = title,
                        cachedAudioPath = sourceAudioPath,
                        durationSeconds = durationSeconds,
                        modelId = modelId,
                        status = JobStatus.RUNNING.name,
                        completedChunks = completedText.size,
                        totalChunks = totalChunks,
                        transcriptText = initialText,
                        totalCost = null,
                        errorMessage = null,
                        createdAtMillis = createdAt,
                        updatedAtMillis = nowMillis(),
                    ),
                )

                val missingIndices = planned
                    .filter { !completedText.containsKey(it.index) }
                    .map { it.index }

                val checkpointingApi = object : TranscriptionApi {
                    override suspend fun checkKey(apiKey: String): KeyStatus = api.checkKey(apiKey)

                    override suspend fun listAvailableModels(apiKey: String): List<String> =
                        api.listAvailableModels(apiKey)

                    override suspend fun transcribeChunk(
                        apiKey: String,
                        audioFile: File,
                        mimeType: String,
                        model: String,
                        language: String?,
                    ): ChunkTranscriptionResult {
                        val result = api.transcribeChunk(apiKey, audioFile, mimeType, model, language)
                        val chunkIndex = fileToChunkIndex[audioFile.absolutePath]
                        if (chunkIndex != null) {
                            val cost = result.usage?.cost
                            store.saveChunk(jobId, chunkIndex, result.text, cost)
                            completedText[chunkIndex] = result.text
                            if (cost == null) {
                                missingCost.set(true)
                            } else {
                                completedCosts[chunkIndex] = cost
                            }
                            val assembled = TranscriptAssembler.assemble(completedText)
                            store.upsertTranscript(
                                TranscriptEntity(
                                    id = jobId,
                                    title = title,
                                    cachedAudioPath = sourceAudioPath,
                                    durationSeconds = durationSeconds,
                                    modelId = modelId,
                                    status = JobStatus.RUNNING.name,
                                    completedChunks = completedText.size,
                                    totalChunks = totalChunks,
                                    transcriptText = assembled,
                                    totalCost = null,
                                    errorMessage = null,
                                    createdAtMillis = createdAt,
                                    updatedAtMillis = nowMillis(),
                                ),
                            )
                        }
                        return result
                    }
                }

                val runner = ChunkTranscriptionRunner(
                    api = checkpointingApi,
                    initialConcurrency = initialConcurrency,
                    delayFn = delayFn,
                )
                val runReport = runner.runPipelined(
                    apiKey = apiKey,
                    model = modelId,
                    chunkIndices = missingIndices,
                    totalChunks = totalChunks,
                    language = language,
                    prepareChunk = { index ->
                        val span = spanByIndex.getValue(index)
                        if (completedText.isEmpty()) {
                            onProgress(
                                ActiveJobState(
                                    jobId = jobId,
                                    title = title,
                                    modelId = modelId,
                                    completedChunks = 0,
                                    totalChunks = totalChunks,
                                    statusLine = "Preparing part ${index + 1} of $totalChunks…",
                                    liveTranscript = "",
                                ),
                            )
                        }
                        val ctx = currentCoroutineContext()
                        val extracted = session.extractChunk(span, jobTempDir) { !ctx.isActive }
                        fileToChunkIndex[extracted.file.absolutePath] = span.index
                        PreparedChunk(span.index, extracted.file, extracted.mimeType)
                    },
                    onChunkFinished = { prepared ->
                        prepared.file.delete()
                    },
                ) { event ->
                    val liveText = TranscriptAssembler.assemble(completedText)
                    val statusLine = when (event) {
                        is ChunkEvent.Started ->
                            "Transcribing part ${event.index + 1} of $totalChunks…"
                        is ChunkEvent.Retrying ->
                            "Part ${event.index + 1} retrying in ${event.delaySeconds.toInt()}s…"
                        is ChunkEvent.Completed ->
                            "Done ${completedText.size} of $totalChunks parts"
                        is ChunkEvent.Failed ->
                            "Part ${event.index + 1} failed: ${event.error.userMessage}"
                    }
                    onProgress(
                        ActiveJobState(
                            jobId = jobId,
                            title = title,
                            modelId = modelId,
                            completedChunks = completedText.size,
                            totalChunks = totalChunks,
                            statusLine = statusLine,
                            liveTranscript = liveText,
                        ),
                    )
                }

                val finalText = TranscriptAssembler.assemble(completedText)
                val isComplete = runReport.failedChunks.isEmpty() && completedText.size == totalChunks
                val finalStatus = when {
                    isComplete -> JobStatus.COMPLETED
                    completedText.isNotEmpty() -> JobStatus.PARTIAL
                    else -> JobStatus.FAILED
                }
                val totalCost = if (isComplete && totalChunks > 0 && !missingCost.get()) {
                    completedCosts.values.filterNotNull().sum()
                } else {
                    null
                }
                val errorMessage = runReport.primaryError()?.userMessage
                val keepSourceAudio = audioFile.parentFile?.name == "recordings"
                val remainingCachedPath = if (isComplete && !keepSourceAudio) {
                    audioFile.delete()
                    null
                } else {
                    sourceAudioPath
                }

                val finalEntity = TranscriptEntity(
                    id = jobId,
                    title = title,
                    cachedAudioPath = remainingCachedPath,
                    durationSeconds = durationSeconds,
                    modelId = modelId,
                    status = finalStatus.name,
                    completedChunks = completedText.size,
                    totalChunks = totalChunks,
                    transcriptText = finalText,
                    totalCost = totalCost,
                    errorMessage = errorMessage,
                    createdAtMillis = createdAt,
                    updatedAtMillis = nowMillis(),
                )
                store.upsertTranscript(finalEntity)
                return finalEntity
            }
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) {
                store.upsertTranscript(
                    TranscriptEntity(
                        id = jobId,
                        title = title,
                        cachedAudioPath = sourceAudioPath,
                        durationSeconds = durationSeconds,
                        modelId = modelId,
                        status = JobStatus.CANCELLED.name,
                        completedChunks = completedText.size,
                        totalChunks = totalChunks,
                        transcriptText = TranscriptAssembler.assemble(completedText),
                        totalCost = null,
                        errorMessage = "Transcription cancelled. You can resume anytime.",
                        createdAtMillis = createdAt,
                        updatedAtMillis = nowMillis(),
                    ),
                )
            }
            throw cancelled
        } catch (error: Exception) {
            val userMessage = (error as? OpenRouterException)?.userMessage
                ?: error.message?.takeIf { it.isNotBlank() }
                ?: "Could not prepare or transcribe this audio file."
            val failedEntity = TranscriptEntity(
                id = jobId,
                title = title,
                cachedAudioPath = sourceAudioPath,
                durationSeconds = durationSeconds,
                modelId = modelId,
                status = if (completedText.isNotEmpty()) JobStatus.PARTIAL.name else JobStatus.FAILED.name,
                completedChunks = completedText.size,
                totalChunks = totalChunks,
                transcriptText = TranscriptAssembler.assemble(completedText),
                totalCost = null,
                errorMessage = userMessage,
                createdAtMillis = createdAt,
                updatedAtMillis = nowMillis(),
            )
            store.upsertTranscript(failedEntity)
            return failedEntity
        } finally {
            jobTempDir.deleteRecursively()
        }
    }
}
