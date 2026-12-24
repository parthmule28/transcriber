package com.parthmule.transcriber.service

import com.parthmule.transcriber.audio.AudioExtractionSession
import com.parthmule.transcriber.audio.AudioProbeInfo
import com.parthmule.transcriber.audio.ExtractedChunk
import com.parthmule.transcriber.audio.WavWriter
import com.parthmule.transcriber.domain.AudioChunk
import com.parthmule.transcriber.domain.ChunkPlanner
import com.parthmule.transcriber.domain.ChunkSegmentsInput
import com.parthmule.transcriber.domain.LiveRecording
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
import kotlin.math.ceil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
 * resume-without-rebilling, and cleanup of temporary audio files.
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
    /** With [startOver], every part is transcribed again instead of only the missing ones. */
    suspend fun runJob(
        jobId: String,
        title: String,
        audioFile: File,
        apiKey: String,
        modelId: String,
        language: String? = null,
        startOver: Boolean = false,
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
        val completedParts = ConcurrentHashMap<Int, ChunkSegmentsInput>()
        // Labels only mean the same speakers as before while the parts they came from are kept.
        var speakerNamesJson: String? = null
        val fileToChunkIndex = ConcurrentHashMap<String, Int>()
        val missingCost = AtomicBoolean(false)

        // Live segments cannot be resumed, only replaced, like any transcript that is started over.
        // What is replaced stays saved until the first new part arrives, so an offline or cancelled
        // attempt loses nothing.
        var replacedTranscript = existingEntity?.takeIf {
            startOver || LiveRecording.hasLiveSegments(audioFile, it.completedChunks, it.totalChunks, it.durationSeconds)
        }
        val savePart = Mutex()

        suspend fun saveProgress(
            status: JobStatus,
            errorMessage: String? = null,
            totalCost: Double? = null,
        ): TranscriptEntity {
            val text = TranscriptAssembler.assemble(completedText)
            // The summary and translation were paid for; keep them as long as they still fit the text.
            val unchanged = existingEntity?.takeIf { it.transcriptText == text }
            // A finished transcript is still finished after a failed attempt to redo it.
            val isKept = replacedTranscript?.status == JobStatus.COMPLETED.name && status != JobStatus.RUNNING
            val entity = replacedTranscript?.copy(
                title = title,
                status = if (isKept) JobStatus.COMPLETED.name else status.name,
                errorMessage = when {
                    !isKept -> errorMessage
                    status == JobStatus.CANCELLED -> null
                    else -> errorMessage?.let { "The previous transcript was kept. $it" }
                },
                updatedAtMillis = nowMillis(),
            ) ?: TranscriptEntity(
                id = jobId,
                title = title,
                cachedAudioPath = sourceAudioPath,
                durationSeconds = durationSeconds,
                modelId = modelId,
                status = status.name,
                completedChunks = completedText.size,
                totalChunks = totalChunks,
                transcriptText = text,
                totalCost = totalCost,
                errorMessage = errorMessage,
                createdAtMillis = createdAt,
                updatedAtMillis = nowMillis(),
                summaryText = unchanged?.summaryText,
                actionItemsJson = unchanged?.actionItemsJson,
                suggestedTitle = unchanged?.suggestedTitle,
                summaryModelId = unchanged?.summaryModelId,
                summaryCost = unchanged?.summaryCost,
                translatedText = unchanged?.translatedText,
                translatedLanguage = unchanged?.translatedLanguage,
                speakerNamesJson = speakerNamesJson,
                chatMemorySummary = existingEntity?.chatMemorySummary,
                chatMemoryUpToMessageId = existingEntity?.chatMemoryUpToMessageId,
            )
            store.upsertTranscript(entity)
            return entity
        }

        /** The text is paid for and works without times, so failing here must not stop the job. */
        suspend fun saveSegments() {
            // Until a new part arrives, the saved segments are those of the replaced transcript.
            if (completedParts.isEmpty()) return
            try {
                store.replaceSegments(jobId, TranscriptAssembler.assembleSegments(completedParts.values.toList()))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Saved again with the next part and at the end.
            }
        }

        try {
            var savedChunks = if (replacedTranscript == null) store.getCompletedChunks(jobId) else emptyList()
            if (LiveRecording.isLiveAudio(audioFile) && savedChunks.isNotEmpty() && durationSeconds > 0.0) {
                val parts = ChunkPlanner.plan(durationSeconds)
                savedChunks = savedChunks.filter { chunk ->
                    val part = parts.getOrNull(chunk.chunkIndex)
                    part != null && !LiveRecording.isTooShortForPart(chunk.text, part.durationSeconds)
                }
                if (savedChunks.isEmpty()) replacedTranscript = existingEntity
            }
            if (savedChunks.isNotEmpty()) speakerNamesJson = existingEntity?.speakerNamesJson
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

            if (LiveRecording.isLiveAudio(audioFile)) WavWriter.repairHeader(audioFile)
            audioPreparer.openSession(audioFile).use { session ->
                val probe = session.info
                durationSeconds = probe.durationSeconds
                val planned = ChunkPlanner.plan(durationSeconds)
                val spanByIndex = planned.associateBy { it.index }
                totalChunks = planned.size

                saveProgress(JobStatus.RUNNING)

                val savedSegments = TranscriptAssembler.splitByPart(
                    segments = store.getSegments(jobId),
                    chunks = planned.filter { completedText.containsKey(it.index) },
                )
                for ((part, segments) in savedSegments) {
                    completedParts[part.index] = ChunkSegmentsInput(part, completedText.getValue(part.index), segments)
                }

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
                            // Not cancellable: replaced parts must never be deleted without a replacement.
                            withContext(NonCancellable) {
                                savePart.withLock {
                                    if (replacedTranscript != null) store.deleteChunks(jobId)
                                    store.saveChunk(jobId, chunkIndex, result.text, cost)
                                    completedText[chunkIndex] = result.text
                                    replacedTranscript = null
                                    completedParts[chunkIndex] = ChunkSegmentsInput(
                                        spanByIndex.getValue(chunkIndex), result.text, result.segments,
                                    )
                                    saveSegments()
                                }
                            }
                            if (cost == null) {
                                missingCost.set(true)
                            } else {
                                completedCosts[chunkIndex] = cost
                            }
                            saveProgress(JobStatus.RUNNING)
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
                        val extracted = try {
                            session.extractChunk(span, jobTempDir) { !ctx.isActive }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            ctx.ensureActive()
                            // One damaged part must not block the rest, but a missing file fails them all.
                            if (!audioFile.isFile) throw error
                            throw OpenRouterException.UnreadableAudio()
                        }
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
                        is ChunkEvent.Retrying -> {
                            val reason = when (event.error) {
                                is OpenRouterException.NetworkFailure -> "No internet"
                                is OpenRouterException.ProviderFailure -> "Service error"
                                else -> "OpenRouter busy"
                            }
                            val wait = ceil(event.delaySeconds).toInt().coerceAtLeast(1)
                            "$reason — retrying part ${event.index + 1} in ${wait}s…"
                        }
                        is ChunkEvent.Completed ->
                            "Done ${completedText.size} of $totalChunks parts"
                        is ChunkEvent.Failed ->
                            "Part ${event.index + 1} could not be transcribed."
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

                val isComplete = runReport.failedChunks.isEmpty() && completedText.size == totalChunks
                val finalStatus = when {
                    isComplete -> JobStatus.COMPLETED
                    completedText.isNotEmpty() || replacedTranscript != null -> JobStatus.PARTIAL
                    else -> JobStatus.FAILED
                }
                val totalCost = if (isComplete && totalChunks > 0 && !missingCost.get()) {
                    completedCosts.values.filterNotNull().sum()
                } else {
                    null
                }
                val errorMessage = runReport.primaryError()?.userMessage

                // Also covers parts whose segments were lost when an earlier run was interrupted.
                saveSegments()

                // The audio stays, to play it, follow cited times and transcribe it again.
                return saveProgress(status = finalStatus, errorMessage = errorMessage, totalCost = totalCost)
            }
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) {
                saveProgress(JobStatus.CANCELLED, "Transcription cancelled. You can resume anytime.")
            }
            throw cancelled
        } catch (error: Exception) {
            // Other messages come from Android and can hold file paths.
            val userMessage = when {
                error is OpenRouterException -> error.userMessage
                !audioFile.isFile -> "The audio file is no longer on this phone."
                else -> "This audio could not be read or saved. Check that the phone has free storage, then try again."
            }
            val hasText = completedText.isNotEmpty() || replacedTranscript != null
            return saveProgress(if (hasText) JobStatus.PARTIAL else JobStatus.FAILED, userMessage)
        } finally {
            jobTempDir.deleteRecursively()
        }
    }
}
