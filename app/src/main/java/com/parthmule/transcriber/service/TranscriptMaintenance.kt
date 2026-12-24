package com.parthmule.transcriber.service

import com.parthmule.transcriber.audio.WavWriter
import com.parthmule.transcriber.domain.LiveRecording
import com.parthmule.transcriber.network.OpenRouterException
import com.parthmule.transcriber.storage.JobStatus
import com.parthmule.transcriber.storage.TranscriptStore
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first

/** Transcripts a recording, import or transcription is writing to right now. */
internal fun activeTranscriptIds(): Set<String> = setOfNotNull(
    RecordingServiceState.activeRecording.value?.recordingId,
    audioImporter.active.value?.id,
    TranscriptionServiceState.activeJob.value?.jobId,
)

/** Deletes rows and their audio, skipping any still in use. Returns the deleted IDs. */
internal suspend fun deleteInactiveTranscripts(
    store: TranscriptStore,
    ids: List<String>,
    activeIds: () -> Set<String> = ::activeTranscriptIds,
): List<String> {
    val inactive = ids - activeIds()
    // Audio first: if the app dies in between, recovery must not list a deleted recording again.
    for (id in inactive) store.getTranscript(id)?.cachedAudioPath?.let { File(it).delete() }
    store.deleteTranscripts(inactive)
    return inactive
}

/**
 * Frees the space the audio takes and keeps the transcript. Returns false, changing nothing, if
 * the transcript is in use or its file cannot be deleted.
 */
internal suspend fun removeTranscriptAudio(
    store: TranscriptStore,
    id: String,
    activeIds: () -> Set<String> = ::activeTranscriptIds,
): Boolean {
    if (id in activeIds()) return false
    val audio = store.getTranscript(id)?.cachedAudioPath?.let(::File) ?: return true
    // Audio first, as in deleteInactiveTranscripts.
    if (!audio.delete() && audio.exists()) return false
    store.clearAudioPath(id)
    return true
}

/** Makes jobs that were running when the app died resumable, leaving the active ones alone. */
internal suspend fun recoverInterruptedJobs(
    store: TranscriptStore,
    activeIds: () -> Set<String> = ::activeTranscriptIds,
    nowMillis: () -> Long = System::currentTimeMillis,
) {
    for (summary in store.observeSummaries().first()) {
        if (summary.status != JobStatus.RUNNING.name || summary.id in activeIds()) continue
        // The job may have finished since the list was read.
        val entity = store.getTranscript(summary.id)?.takeIf { it.status == JobStatus.RUNNING.name } ?: continue
        entity.cachedAudioPath?.let(::File)?.takeIf(LiveRecording::isLiveAudio)?.let { liveAudio ->
            runCatching { WavWriter.repairHeader(liveAudio) }
        }
        store.upsertTranscript(
            entity.copy(
                status = if (entity.completedChunks > 0) JobStatus.PARTIAL.name else JobStatus.CANCELLED.name,
                errorMessage = "Interrupted previously. Use the button below to continue.",
                updatedAtMillis = nowMillis(),
            ),
        )
    }
}

/** Ends a job that cannot start because the API key is missing or unreadable, keeping any finished parts. */
internal suspend fun failJobWithoutKey(
    store: TranscriptStore,
    jobId: String,
    nowMillis: () -> Long = System::currentTimeMillis,
) {
    val entity = store.getTranscript(jobId)?.takeIf { it.status == JobStatus.RUNNING.name } ?: return
    store.upsertTranscript(
        entity.copy(
            status = if (entity.completedChunks > 0) JobStatus.PARTIAL.name else JobStatus.FAILED.name,
            errorMessage = OpenRouterException.InvalidKey().userMessage,
            updatedAtMillis = nowMillis(),
        ),
    )
}

/**
 * Runs every step even if one fails, and returns false if any did. Startup recovery writes to the
 * database, and a full disk must not keep the app from opening.
 */
internal suspend fun runRecovery(vararg steps: suspend () -> Unit): Boolean {
    var succeeded = true
    for (step in steps) {
        try {
            step()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            succeeded = false
        }
    }
    return succeeded
}

/**
 * Deletes imported audio that no transcript refers to, left when the app died during a copy.
 *
 * The order matters: an import is active before its file exists, and is listed before it stops
 * being active. Reading the files, then the active IDs, then the rows cannot miss one.
 */
internal suspend fun pruneOrphanedImports(
    store: TranscriptStore,
    pendingDir: File,
    activeIds: () -> Set<String> = ::activeTranscriptIds,
) {
    val files = pendingDir.listFiles { file -> file.extension == "audio" } ?: return
    val active = activeIds()
    val referenced = store.getCachedAudioPaths().map { File(it).name }.toSet()
    for (file in files) {
        if (file.nameWithoutExtension !in active && file.name !in referenced) file.delete()
    }
}
