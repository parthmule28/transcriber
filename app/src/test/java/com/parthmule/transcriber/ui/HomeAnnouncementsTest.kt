package com.parthmule.transcriber.ui

import com.parthmule.transcriber.service.AiNotice
import com.parthmule.transcriber.service.AiTask
import com.parthmule.transcriber.service.TranscriptAssistant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HomeAnnouncementsTest {
    private val titles = mutableMapOf("a" to "Standup", "b" to "Lecture")
    private val pendingDeleteIds = MutableStateFlow<Set<String>?>(emptySet())
    private val shown = mutableListOf<String>()
    private val opened = mutableListOf<Pair<String, Boolean>>()
    private var closed = CompletableDeferred<Boolean>()

    private fun TestScope.home(assistant: TranscriptAssistant) = backgroundScope.launch {
        announceOnHome(
            assistant = assistant,
            pendingDeleteIds = pendingDeleteIds,
            titleOf = { titles[it] },
            show = { message ->
                shown += message
                closed = CompletableDeferred()
                closed.await()
            },
            onOpen = { jobId, inChat -> opened += jobId to inChat },
        )
    }

    private fun TestScope.finish(assistant: TranscriptAssistant, jobId: String, task: AiTask) {
        assistant.start(jobId, task) { AiNotice(task, true, "") }
        runCurrent()
    }

    @Test
    fun results_areAnnouncedOneAtATimeUntilOneIsOpened() = runTest {
        val assistant = TranscriptAssistant(backgroundScope)
        home(assistant)
        finish(assistant, "a", AiTask.CHAT)
        finish(assistant, "b", AiTask.SUMMARY)
        assertEquals(listOf("Answer ready · Standup"), shown)

        closed.complete(true)
        runCurrent()
        assertEquals(listOf("a" to true), opened)
        assertEquals("Home is about to close, which would cut the next one off", 1, shown.size)

        home(assistant)
        runCurrent()
        assertEquals(listOf("Answer ready · Standup", "Summary ready · Lecture"), shown)

        finish(assistant, "a", AiTask.TRANSLATION)
        closed.complete(false)
        runCurrent()
        assertEquals("Translation ready · Standup", shown.last())
        closed.complete(true)
        runCurrent()
        assertEquals(listOf("a" to true, "a" to false), opened)
    }

    @Test
    fun result_isNotAnnouncedAgainAfterLeavingHome() = runTest {
        val assistant = TranscriptAssistant(backgroundScope)
        val home = home(assistant)
        finish(assistant, "a", AiTask.CHAT)
        home.cancel()
        runCurrent()

        home(assistant)
        runCurrent()

        assertEquals(1, shown.size)
        val notice = assistant.notices.value.getValue("a")
        assertNull("nor on the transcript", notice.announcement())
        assertEquals("the card still says so", "Answer ready", notice.cardLabel())
    }

    @Test
    fun result_waitsForUndoAndIsDroppedOnceDeleted() = runTest {
        val assistant = TranscriptAssistant(backgroundScope)
        pendingDeleteIds.value = null
        home(assistant)
        finish(assistant, "a", AiTask.CHAT)
        finish(assistant, "b", AiTask.CHAT)
        assertEquals("another snackbar is showing", emptyList<String>(), shown)

        titles -= "a"
        pendingDeleteIds.value = setOf("b")
        runCurrent()
        assertEquals(emptyList<String>(), shown)
        assertNull(assistant.notices.value["a"])

        pendingDeleteIds.value = emptySet()
        runCurrent()
        assertEquals(listOf("Answer ready · Lecture"), shown)
    }

    @Test
    fun deletedTranscript_leavesNoQuestionBehind() = runTest {
        val assistant = TranscriptAssistant(backgroundScope)
        assistant.ask("gone", "When?") { AiNotice(AiTask.CHAT, false, "Offline") }
        runCurrent()

        home(assistant)
        runCurrent()

        assertEquals(emptyMap<String, AiNotice>(), assistant.notices.value)
        assertEquals(emptyMap<String, String>(), assistant.questions.value)
        assertEquals(emptyList<String>(), shown)
    }
}
