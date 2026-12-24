package com.parthmule.transcriber.ui

import com.parthmule.transcriber.service.AiTask
import com.parthmule.transcriber.service.TranscriptAssistant
import com.parthmule.transcriber.service.nextToAnnounce
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first

/**
 * Announces finished AI tasks on Home, one at a time, until one is opened or this is cancelled.
 *
 * @param pendingDeleteIds transcripts that Undo can still bring back, or null while another
 * snackbar is showing
 * @param titleOf the title of a transcript, or null if it was deleted
 * @param show returns whether the user chose to open the transcript
 */
internal suspend fun announceOnHome(
    assistant: TranscriptAssistant,
    pendingDeleteIds: Flow<Set<String>?>,
    titleOf: suspend (jobId: String) -> String?,
    show: suspend (message: String) -> Boolean,
    onOpen: (jobId: String, inChat: Boolean) -> Unit,
) {
    while (true) {
        val jobId = combine(assistant.notices, pendingDeleteIds) { notices, deleting ->
            deleting?.let { nextToAnnounce(notices, it) }
        }.filterNotNull().first()
        val title = titleOf(jobId)
        val notice = assistant.notices.value[jobId] ?: continue
        if (title == null) {
            assistant.forget(jobId)
            continue
        }
        assistant.noticeAnnounced(jobId)
        val message = notice.homeAnnouncement(title) ?: continue
        if (show(message)) {
            // Home closes a moment later, which would cut the next announcement off.
            return onOpen(jobId, notice.task == AiTask.CHAT)
        }
    }
}
