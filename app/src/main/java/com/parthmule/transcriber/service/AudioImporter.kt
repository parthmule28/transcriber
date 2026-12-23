package com.parthmule.transcriber.service

import com.parthmule.transcriber.storage.TranscriptStore
import com.parthmule.transcriber.storage.copyImportedAudio
import java.io.File
import java.io.InputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal data class AudioImport(val id: String, val sourceUri: String, val title: String)

internal enum class ImportResult { STARTED, NOT_STARTED, UNREADABLE, NOT_SAVED }

internal data class ImportProblem(val import: AudioImport, val result: ImportResult)

/**
 * Runs one import at a time in [scope], outside any screen, so rotating or leaving the app does
 * not cancel it. The next screen picks up [active] and [problem].
 */
internal class AudioImporter(private val scope: CoroutineScope) {
    private val _active = MutableStateFlow<AudioImport?>(null)
    val active: StateFlow<AudioImport?> = _active.asStateFlow()

    private val _problem = MutableStateFlow<ImportProblem?>(null)
    val problem: StateFlow<ImportProblem?> = _problem.asStateFlow()

    /** Returns false, doing nothing, while another import is running. */
    fun start(import: AudioImport, run: suspend (AudioImport) -> ImportResult): Boolean {
        if (!_active.compareAndSet(null, import)) return false
        scope.launch {
            try {
                val result = try {
                    run(import)
                } catch (_: Exception) {
                    ImportResult.NOT_SAVED
                }
                if (result != ImportResult.STARTED) _problem.value = ImportProblem(import, result)
            } finally {
                _active.value = null
            }
        }
        return true
    }

    fun consumeProblem() {
        _problem.value = null
    }
}

internal val audioImporter = AudioImporter(CoroutineScope(SupervisorJob() + Dispatchers.IO))

/**
 * Copies the audio in and lists it before starting, so the file is never lost or hidden if
 * Android refuses to start the transcription, as it can while the app is in the background.
 */
internal suspend fun importAudio(
    import: AudioImport,
    store: TranscriptStore,
    pendingDir: File,
    modelId: String,
    openInput: () -> InputStream?,
    probeDurationSeconds: (File) -> Double,
    startTranscription: (File) -> Unit,
    nowMillis: () -> Long = System::currentTimeMillis,
): ImportResult {
    val audioFile = copyImportedAudio(File(pendingDir, "${import.id}.audio"), openInput)
        ?: return ImportResult.UNREADABLE
    // Unreadable formats are reported by the transcription itself.
    val durationSeconds = runCatching { probeDurationSeconds(audioFile) }.getOrDefault(0.0)
    try {
        store.upsertTranscript(
            recordedEntity(import.id, import.title, modelId, audioFile, durationSeconds, nowMillis()),
        )
    } catch (_: Exception) {
        audioFile.delete()
        return ImportResult.NOT_SAVED
    }
    return try {
        startTranscription(audioFile)
        ImportResult.STARTED
    } catch (_: Exception) {
        ImportResult.NOT_STARTED
    }
}
