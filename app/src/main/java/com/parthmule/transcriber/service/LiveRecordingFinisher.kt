package com.parthmule.transcriber.service

import com.parthmule.transcriber.audio.WavWriter
import com.parthmule.transcriber.domain.TranscriptAssembler
import com.parthmule.transcriber.domain.TranscriptSegmentData
import com.parthmule.transcriber.storage.JobStatus
import com.parthmule.transcriber.storage.TranscriptEntity
import com.parthmule.transcriber.storage.TranscriptStore
import java.io.File
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** What a live session has transcribed so far. [totalSegments] includes failed and unsent ones. */
internal data class LiveSegmentResults(
    val texts: Map<Int, String>,
    val totalSegments: Int,
    /** Null when the cost of any segment is unknown. */
    val totalCost: Double?,
    val fatalError: String? = null,
    val segments: List<TranscriptSegmentData> = emptyList(),
)

/**
 * Ends a live session: saves it, or deletes it only if the user discarded it or the microphone
 * never delivered any audio. Returns null when deleted.
 *
 * Runs to the end even if the caller is cancelled, which happens when Android destroys the
 * service. Cancel [uploads] first to avoid waiting for them.
 */
internal suspend fun finishLiveRecording(
    store: TranscriptStore,
    session: TranscriptEntity,
    audioFile: File,
    segmentDir: File,
    uploads: Job?,
    isDiscarded: () -> Boolean,
    results: () -> LiveSegmentResults,
    probeDurationSeconds: () -> Double,
    nowMillis: () -> Long = System::currentTimeMillis,
): FinishedRecording? = withContext(NonCancellable) {
    // Wait first: an upload that is still saving would bring a deleted row back.
    uploads?.join()
    val segments = results()
    val hasNothing = segments.texts.isEmpty() && audioFile.length() <= WavWriter.HEADER_SIZE_BYTES
    if (isDiscarded() || hasNothing) {
        audioFile.delete()
        segmentDir.deleteRecursively()
        runCatching { store.deleteTranscript(session.id) }
        return@withContext null
    }

    val doneCount = segments.texts.size
    val hasGaps = doneCount < segments.totalSegments
    val status = when {
        doneCount == 0 -> JobStatus.RECORDED
        hasGaps -> JobStatus.PARTIAL
        else -> JobStatus.COMPLETED
    }
    val durationSeconds = probeDurationSeconds()
    store.upsertTranscript(
        session.copy(
            cachedAudioPath = audioFile.absolutePath,
            durationSeconds = durationSeconds,
            status = status.name,
            completedChunks = doneCount,
            totalChunks = segments.totalSegments,
            transcriptText = TranscriptAssembler.assemble(segments.texts),
            totalCost = segments.totalCost.takeIf { status == JobStatus.COMPLETED },
            errorMessage = segments.fatalError ?: when {
                !hasGaps -> null
                doneCount == 0 -> "Live transcription did not finish. Audio is saved safely — tap Transcribe now."
                else -> "Some of this recording was not transcribed live. Audio is saved safely — " +
                    "tap Transcribe full recording to redo it from the audio."
            },
            updatedAtMillis = nowMillis(),
        ),
    )
    // The transcript is already saved and works without times, so this failing must not lose it.
    if (segments.segments.isNotEmpty()) runCatching { store.replaceSegments(session.id, segments.segments) }
    segmentDir.deleteRecursively()
    FinishedRecording(
        jobId = session.id,
        title = session.title,
        audioPath = audioFile.absolutePath,
        durationSeconds = durationSeconds,
        alreadyTranscribed = doneCount > 0,
    )
}
