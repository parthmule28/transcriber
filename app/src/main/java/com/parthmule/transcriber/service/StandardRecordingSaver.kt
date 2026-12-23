package com.parthmule.transcriber.service

import com.parthmule.transcriber.storage.JobStatus
import com.parthmule.transcriber.storage.TranscriptEntity
import com.parthmule.transcriber.storage.TranscriptStore
import java.io.File

/**
 * Lists a finished recording as ready to transcribe. Returns null after deleting a file that
 * holds nothing playable: `MediaRecorder` only writes a readable file when it stops cleanly.
 */
internal suspend fun saveStandardRecording(
    store: TranscriptStore,
    id: String,
    title: String,
    modelId: String,
    audioFile: File,
    stoppedCleanly: Boolean,
    probeDurationSeconds: () -> Double,
    nowMillis: () -> Long = System::currentTimeMillis,
): FinishedRecording? {
    if (!stoppedCleanly || audioFile.length() == 0L) {
        audioFile.delete()
        return null
    }
    val durationSeconds = probeDurationSeconds()
    store.upsertTranscript(recordedEntity(id, title, modelId, audioFile, durationSeconds, nowMillis()))
    return FinishedRecording(
        jobId = id,
        title = title,
        audioPath = audioFile.absolutePath,
        durationSeconds = durationSeconds,
    )
}

/**
 * Lists playable recordings that have audio but no row, left when the app died or the database
 * write failed right after recording. Unreadable files are skipped, never deleted.
 */
internal suspend fun recoverOrphanedRecordings(
    store: TranscriptStore,
    recordingsDir: File,
    modelId: String,
    activeIds: () -> Set<String>,
    probeDurationSeconds: (File) -> Double,
) {
    val recordings = recordingsDir.listFiles { file -> file.extension == "m4a" } ?: return
    for (file in recordings) {
        val id = file.nameWithoutExtension
        if (id in activeIds() || store.getTranscript(id) != null) continue
        val durationSeconds = runCatching { probeDurationSeconds(file) }.getOrNull() ?: continue
        val recordedAt = file.lastModified()
        store.upsertTranscript(
            recordedEntity(id, formatDefaultRecordingTitle(recordedAt), modelId, file, durationSeconds, recordedAt),
        )
    }
}

/** Audio that is saved but not transcribed yet. */
internal fun recordedEntity(
    id: String,
    title: String,
    modelId: String,
    audioFile: File,
    durationSeconds: Double,
    createdAtMillis: Long,
) = TranscriptEntity(
    id = id,
    title = title,
    cachedAudioPath = audioFile.absolutePath,
    durationSeconds = durationSeconds,
    modelId = modelId,
    status = JobStatus.RECORDED.name,
    completedChunks = 0,
    totalChunks = 0,
    transcriptText = "",
    totalCost = null,
    errorMessage = null,
    createdAtMillis = createdAtMillis,
    updatedAtMillis = createdAtMillis,
)
