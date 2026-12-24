package com.parthmule.transcriber.service

import com.parthmule.transcriber.domain.BackupResult
import com.parthmule.transcriber.domain.TranscriptExporter
import com.parthmule.transcriber.storage.TranscriptStore
import com.parthmule.transcriber.ui.formatMegabytes
import java.io.OutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal enum class LibraryTask { EXPORT, REMOVE_AUDIO }

/** [task] is running, or has ended with [message], which stays until it is seen. */
internal data class LibraryTaskState(val task: LibraryTask? = null, val message: String? = null) {
    val isRunning get() = task != null && message == null
}

/**
 * Runs one task over the whole library at a time. It outlives the screen, because rotating the
 * phone or leaving Settings must not cut a backup short.
 */
internal class LibraryTasks(private val scope: CoroutineScope) {
    private val _state = MutableStateFlow(LibraryTaskState())
    val state: StateFlow<LibraryTaskState> = _state.asStateFlow()

    /** Does nothing if a task is running. [work] returns the message to show. */
    fun start(task: LibraryTask, work: suspend () -> String) {
        val idle = _state.value
        if (idle.isRunning || !_state.compareAndSet(idle, LibraryTaskState(task))) return
        scope.launch {
            val message = try {
                work()
            } catch (cancelled: CancellationException) {
                _state.value = LibraryTaskState()
                throw cancelled
            } catch (_: Exception) {
                "Something went wrong. Please try again."
            }
            _state.value = LibraryTaskState(task, message)
        }
    }

    fun messageSeen() = _state.update { if (it.isRunning) it else LibraryTaskState() }
}

internal val libraryTasks = LibraryTasks(CoroutineScope(SupervisorJob() + Dispatchers.IO))

internal data class LibraryInfo(val transcriptCount: Int, val completedAudio: AudioUsage)

/** What Settings offers to export and remove, without the transcripts in [except]. */
internal fun observeLibrary(
    store: TranscriptStore,
    except: Set<String> = emptySet(),
    activeIds: () -> Set<String> = ::activeTranscriptIds,
): Flow<LibraryInfo> = store.observeSummaries().map { summaries ->
    LibraryInfo(summaries.count { it.id !in except }, completedAudioUsage(store) { activeIds() + except })
}

/**
 * Writes the backup to the file the user chose and returns the message to show. [discard] deletes
 * that file if writing stops halfway, because half a backup looks just like a whole one, and
 * returns whether it could.
 */
internal suspend fun saveBackup(
    store: TranscriptStore,
    openOutput: () -> OutputStream?,
    discard: () -> Boolean,
    except: Set<String> = emptySet(),
): String {
    var isOpen = false
    return try {
        val output = checkNotNull(openOutput())
        isOpen = true
        backupMessage(output.bufferedWriter().use { TranscriptExporter.writeBackup(store, it, except) })
    } catch (cancelled: CancellationException) {
        if (isOpen) runCatching(discard)
        throw cancelled
    } catch (_: Exception) {
        // If it never opened, it may be an older backup that is still whole.
        val isLeftBehind = isOpen && !runCatching(discard).getOrDefault(false)
        "Could not save the backup. Check that there is enough free storage, then try again." +
            if (isLeftBehind) " Delete the incomplete file it left behind." else ""
    }
}

internal fun backupMessage(result: BackupResult): String {
    val exported = "Exported ${counted(result.written, "transcript")}."
    if (result.unreadable == 0) return exported
    val names = if (result.unreadable == 1) "its name" else "their names"
    return "$exported ${counted(result.unreadable, "recording")} could not be read, so the backup has only $names."
}

internal fun cleanupMessage(cleanup: AudioCleanup): String {
    val (count, bytes) = cleanup.freed
    if (count == 0) {
        return if (cleanup.anyFailed) "The audio could not be removed. Please try again." else "There was no audio to remove."
    }
    val freed = "Freed ${formatMegabytes(bytes)} from ${counted(count, "recording")}."
    return if (cleanup.anyFailed) "$freed Some audio could not be removed. Please try again." else freed
}

internal fun AudioUsage.describe(): String =
    if (count == 0) "No completed audio stored" else "${formatMegabytes(bytes)} used by ${counted(count, "completed recording")}"

internal fun counted(count: Int, noun: String): String = "$count $noun${if (count == 1) "" else "s"}"
