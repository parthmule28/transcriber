package com.parthmule.transcriber.service

import com.parthmule.transcriber.network.ChatApi
import com.parthmule.transcriber.network.ChatCompletionResult
import com.parthmule.transcriber.network.ChatMessagePayload
import com.parthmule.transcriber.network.OpenRouterException
import com.parthmule.transcriber.storage.InMemoryTranscriptStore
import com.parthmule.transcriber.storage.JobStatus
import com.parthmule.transcriber.storage.TranscriptEntity
import com.parthmule.transcriber.storage.TranscriptStore
import com.parthmule.transcriber.ui.formatCost
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TranscriptAssistantTest {
    private data class Request(
        val model: String,
        val messages: List<ChatMessagePayload>,
        val effort: String,
        val json: Boolean,
        val maxTokens: Int?,
    ) {
        val text get() = messages.last().content
    }

    private class FakeChatApi(private val answer: suspend (Request) -> ChatCompletionResult) : ChatApi {
        val requests = mutableListOf<Request>()
        var running = 0
        var mostAtOnce = 0

        override suspend fun complete(
            apiKey: String,
            model: String,
            messages: List<ChatMessagePayload>,
            reasoningEffort: String,
            expectJsonObject: Boolean,
            maxTokens: Int?,
        ): ChatCompletionResult {
            val request = Request(model, messages, reasoningEffort, expectJsonObject, maxTokens)
            requests += request
            running++
            mostAtOnce = maxOf(mostAtOnce, running)
            try {
                return answer(request)
            } finally {
                running--
            }
        }
    }

    private val store = InMemoryTranscriptStore()

    private suspend fun save(text: String) = store.upsertTranscript(
        TranscriptEntity(
            id = "job-1", title = "Recording", cachedAudioPath = null, durationSeconds = 60.0, modelId = "m",
            status = JobStatus.COMPLETED.name, completedChunks = 1, totalChunks = 1, transcriptText = text,
            totalCost = null, errorMessage = null, createdAtMillis = 1L, updatedAtMillis = 1L,
        ),
    )

    private fun result(content: String, cost: Double? = 0.001, isCutOff: Boolean = false) =
        ChatCompletionResult(content, 10, 5, 0, cost, "gen", isCutOff)

    private suspend fun summarize(api: ChatApi, store: TranscriptStore = this.store) =
        summarizeTranscript(store, api, "key", "chat-model", "job-1")

    private suspend fun translate(api: ChatApi) = translateTranscript(store, api, "key", "chat-model", "job-1")

    private val summaryJson =
        """{"suggested_title":"Trip","summary":"A trip.","key_points":["Goa"],"action_items":["Book"]}"""

    @Test
    fun summary_isRequestedAsBoundedJsonAndSavedWithItsCost() = runTest {
        save("We go to Goa.")
        val api = FakeChatApi { result(summaryJson, cost = 0.0004) }

        val notice = summarize(api)

        val request = api.requests.single()
        assertEquals("chat-model", request.model)
        assertEquals("none", request.effort)
        assertTrue(request.json)
        assertTrue("credit is held for the limit", request.maxTokens!! in 1_000..16_000)
        assertEquals(listOf("system", "user"), request.messages.map { it.role })
        assertTrue("We go to Goa." in request.text)
        assertFalse("instructions stay fixed", "Goa" in request.messages.first().content)
        for (key in listOf("JSON", "suggested_title", "summary", "key_points", "action_items")) {
            assertTrue(key, key in request.messages.first().content)
        }
        val saved = store.getTranscript("job-1")!!
        assertEquals("A trip.", saved.summaryText)
        assertEquals("""{"key_points":["Goa"],"action_items":["Book"]}""", saved.actionItemsJson)
        assertEquals("Trip", saved.suggestedTitle)
        assertEquals("chat-model", saved.summaryModelId)
        assertEquals(0.0004, saved.summaryCost!!, 0.0)
        assertEquals("Recording", saved.title)
        assertTrue(notice.succeeded)
        assertEquals("Summary ready · $0.0004", notice.message)
    }

    @Test
    fun incompleteAnswers_areNeverSaved() = runTest {
        save("Text.")
        for (bad in listOf(result("""{"summary":"Half""", isCutOff = true), result("{}"))) {
            val notice = summarize(FakeChatApi { bad })
            assertFalse(notice.succeeded)
            assertEquals(OpenRouterException.IncompleteAnswer().userMessage, notice.message)
        }
        assertFalse(translate(FakeChatApi { result("Half a", isCutOff = true) }).succeeded)

        assertNull(store.getTranscript("job-1")!!.summaryText)
        assertNull(store.getTranscript("job-1")!!.translatedText)
    }

    @Test
    fun resultForReplacedText_isNotSaved() = runTest {
        save("Old text.")
        val notice = summarize(
            FakeChatApi {
                save("New text.")
                result(summaryJson)
            },
        )

        assertFalse(notice.succeeded)
        assertNull(store.getTranscript("job-1")!!.summaryText)
    }

    @Test
    fun deletedTranscript_costsNothing() = runTest {
        val api = FakeChatApi { result(summaryJson) }
        assertFalse(summarize(api).succeeded)
        assertFalse(translate(api).succeeded)
        assertEquals(0, api.requests.size)
    }

    @Test
    fun failures_keepThePreviousResultAndExplain() = runTest {
        save("Text.")
        summarize(FakeChatApi { result(summaryJson) })
        val before = store.getTranscript("job-1")

        val offline = summarize(FakeChatApi { throw OpenRouterException.NetworkFailure() })
        val full = object : TranscriptStore by store {
            override suspend fun saveSummary(
                id: String, sourceText: String, summaryText: String, actionItemsJson: String,
                suggestedTitle: String?, modelId: String, cost: Double?,
            ): Boolean = error("disk full: private text")
        }
        val unsaved = summarize(FakeChatApi { result(summaryJson) }, full)

        assertEquals(OpenRouterException.NetworkFailure().userMessage, offline.message)
        assertFalse(unsaved.succeeded || offline.succeeded)
        assertFalse("private text" in unsaved.message)
        assertEquals(before, store.getTranscript("job-1"))
    }

    @Test
    fun longTranslation_isSplitRunInParallelAndJoinedInOrder() = runTest {
        val sentences = (1..900).map { "Sentence number $it is here." }
        save(sentences.joinToString(" "))
        val api = FakeChatApi { request ->
            delay(if ("number 1 is" in request.text) 5_000 else 100)
            result(request.text.uppercase(), cost = 0.001)
        }

        val notice = translate(api)

        assertTrue("${api.requests.size}", api.requests.size in 3..6)
        assertEquals(3, api.mostAtOnce)
        for (request in api.requests) {
            assertTrue(request.text.length <= 8_000)
            assertTrue("cut between sentences", request.text.endsWith("."))
            assertFalse(request.json)
            assertTrue(request.maxTokens!! in 4_000..16_000)
        }
        val saved = store.getTranscript("job-1")!!
        assertEquals(
            sentences.map { it.uppercase() },
            saved.translatedText!!.replace("\n\n", " ").split(Regex("(?<=\\.) ")),
        )
        assertEquals("en", saved.translatedLanguage)
        assertEquals("Translated to English · ${formatCost(0.001 * api.requests.size)}", notice.message)
    }

    @Test
    fun translation_withOneFailedPart_savesNothing() = runTest {
        save("word ".repeat(5_000))
        var calls = 0
        val api = FakeChatApi { if (++calls == 2) throw OpenRouterException.InvalidKey() else result("ok") }

        val notice = translate(api)

        assertEquals(
            OpenRouterException.InvalidKey().userMessage + " What was already translated may still be billed.",
            notice.message,
        )
        assertNull(store.getTranscript("job-1")!!.translatedText)
    }

    @Test
    fun translationTimeout_warnsAboutBillingOnce() = runTest {
        save("word ".repeat(5_000))
        var calls = 0
        val api = FakeChatApi { if (++calls == 2) throw OpenRouterException.Timeout() else result("ok") }
        assertEquals(OpenRouterException.Timeout().userMessage, translate(api).message)
    }

    @Test
    fun unknownCost_isNotShownAsZero() = runTest {
        save("Text.")
        assertEquals("Translated to English", translate(FakeChatApi { result("ok", cost = null) }).message)
    }

    @Test
    fun splitting_neverLosesTextOrBreaksCharacters() {
        val texts = listOf(
            "short",
            "a b ".repeat(300),
            "नमस्ते। ".repeat(80),
            "こんにちは。".repeat(80),
            "無".repeat(450),
            "😀".repeat(230),
            "line one\nline two\n\n".repeat(30),
        )
        for (text in texts) {
            val parts = splitForTranslation(text, maxChars = 101)
            assertTrue(parts.all { it.length <= 101 && it.isNotBlank() })
            assertTrue(parts.none { it.first().isLowSurrogate() || it.last().isHighSurrogate() })
            assertEquals(text.filterNot { it.isWhitespace() }, parts.joinToString("").filterNot { it.isWhitespace() })
        }
        assertEquals(emptyList<String>(), splitForTranslation(" \n ", 101))
    }

    @Test
    fun temporaryErrors_areRetriedAFewTimes() = runTest {
        save("Text.")
        var failures = 2
        val api = FakeChatApi {
            if (failures-- > 0) throw OpenRouterException.RateLimited(retryAfterSeconds = 3.0)
            result(summaryJson)
        }
        assertTrue(summarize(api).succeeded)
        assertEquals(6_000L, currentTime)

        val busy = FakeChatApi { throw OpenRouterException.ProviderFailure(503) }
        assertFalse(summarize(busy).succeeded)
        assertEquals(3, busy.requests.size)
    }

    @Test
    fun errorsThatMayHaveBeenBilled_areNotRetried() = runTest {
        save("Text.")
        for (error in listOf(
            OpenRouterException.Timeout(),
            OpenRouterException.ProviderFailure(200),
            OpenRouterException.InsufficientCredits(),
            OpenRouterException.InvalidKey(),
        )) {
            val api = FakeChatApi { throw error }
            assertEquals(error.userMessage, summarize(api).message)
            assertEquals(1, api.requests.size)
        }
    }

    private fun TestScope.assistant() = TranscriptAssistant(backgroundScope)
    private val done = AiNotice(AiTask.SUMMARY, true, "Done")

    @Test
    fun leavingTheScreen_doesNotCancelTheTask() = runTest {
        val assistant = assistant()
        val answered = CompletableDeferred<Unit>()
        val screen = launch {
            assistant.start("job-1", AiTask.SUMMARY) {
                answered.await()
                done
            }
        }
        runCurrent()
        screen.cancel()
        assertEquals(mapOf("job-1" to AiTask.SUMMARY), assistant.active.value)

        answered.complete(Unit)
        runCurrent()

        assertEquals(emptyMap<String, AiTask>(), assistant.active.value)
        assertEquals(mapOf("job-1" to done), assistant.notices.value)
        assistant.noticeSeen("job-1")
        assertEquals(emptyMap<String, AiNotice>(), assistant.notices.value)
    }

    @Test
    fun secondTap_isIgnoredButOtherTranscriptsCanRun() = runTest {
        val assistant = assistant()
        var runs = 0
        val work: suspend () -> AiNotice = {
            runs++
            awaitCancellation()
        }

        assertTrue(assistant.start("job-1", AiTask.SUMMARY, work))
        assertFalse(assistant.start("job-1", AiTask.SUMMARY, work))
        assertFalse(assistant.start("job-1", AiTask.TRANSLATION, work))
        assertTrue(assistant.start("job-2", AiTask.SUMMARY, work))
        runCurrent()
        assertEquals(2, runs)
    }

    @Test
    fun cancel_freesTheTranscriptAndMentionsBilling() = runTest {
        val assistant = assistant()
        assistant.start("job-1", AiTask.SUMMARY) { awaitCancellation() }
        assistant.cancel("job-1")
        runCurrent()
        assertTrue("cancelled before it began", assistant.active.value.isEmpty())

        assistant.start("job-1", AiTask.SUMMARY) { awaitCancellation() }
        runCurrent()
        assistant.cancel("job-1")
        runCurrent()

        assertTrue(assistant.active.value.isEmpty())
        val notice = assistant.notices.value.getValue("job-1")
        assertFalse(notice.succeeded)
        assertEquals("Cancelled. Work already done may still be billed.", notice.message)
        assertTrue(assistant.start("job-1", AiTask.TRANSLATION) { done })
    }

    @Test
    fun question_isShownUntilAnsweredAndKeptIfItFails() = runTest {
        val assistant = assistant()
        val answered = CompletableDeferred<AiNotice>()
        assistant.ask("job-1", "When?") { answered.await() }
        runCurrent()
        assertEquals(mapOf("job-1" to "When?"), assistant.questions.value)
        assertFalse(assistant.ask("job-1", "Who?") { done })
        assertEquals(mapOf("job-1" to "When?"), assistant.questions.value)

        answered.complete(AiNotice(AiTask.CHAT, false, "Offline"))
        runCurrent()
        assertEquals(mapOf("job-1" to "When?"), assistant.questions.value)
        assertEquals("Offline", assistant.notices.value["job-1"]?.message)

        assistant.ask("job-1", "When?") { AiNotice(AiTask.CHAT, true, "") }
        runCurrent()
        assertTrue(assistant.questions.value.isEmpty())
    }

    @Test
    fun clearing_waitsForTheRunningQuestionAndForgetsIt() = runTest {
        val assistant = assistant()
        val events = mutableListOf<String>()
        assistant.ask("job-1", "When?") {
            try {
                awaitCancellation()
            } finally {
                withContext(NonCancellable) { delay(100) }
                events += "stopped"
            }
        }
        runCurrent()

        assistant.clearChat("job-1") { events += "cleared" }

        assertEquals(listOf("stopped", "cleared"), events)
        assertTrue(assistant.questions.value.isEmpty())
        assertTrue(assistant.notices.value.isEmpty())
        assertTrue(assistant.active.value.isEmpty())
    }

    @Test
    fun otherTasks_keepAnUnansweredQuestion() = runTest {
        val assistant = assistant()
        assistant.ask("job-1", "When?") { AiNotice(AiTask.CHAT, false, "Offline") }
        runCurrent()
        assistant.start("job-1", AiTask.SUMMARY) { done }
        runCurrent()
        assertEquals(mapOf("job-1" to "When?"), assistant.questions.value)
    }

    @Test
    fun nothingCanBeAskedWhileClearing() = runTest {
        val assistant = assistant()
        var cleared = false
        val screen = launch {
            assistant.clearChat("job-1") {
                delay(100)
                cleared = true
            }
        }
        runCurrent()
        assertFalse(assistant.ask("job-1", "When?") { done })
        screen.cancel()
        delay(200)
        assertTrue("rotation does not stop it halfway", cleared)
        assertTrue(assistant.ask("job-1", "When?") { done })
    }

    @Test
    fun failedClear_isReportedAndFreesTheTranscript() = runTest {
        // Like the app's scope, where one failure does not end the others.
        val assistant = TranscriptAssistant(CoroutineScope(backgroundScope.coroutineContext + SupervisorJob()))
        val outcome = runCatching { assistant.clearChat("job-1") { error("disk full") } }
        assertTrue(outcome.exceptionOrNull() is IllegalStateException)
        assertTrue(assistant.ask("job-1", "When?") { done })
    }

    @Test
    fun announcedNotice_staysUntilItsResultIsSeen() = runTest {
        val assistant = assistant()
        assistant.ask("job-1", "When?") { AiNotice(AiTask.CHAT, true, "") }
        runCurrent()

        assistant.noticeAnnounced("job-1")
        val announced = assistant.notices.value.getValue("job-1")
        assertNull("not announced twice", announced.announcement())
        assertEquals("Answer ready", announced.cardLabel())

        assistant.noticeSeen("job-1")
        assertNull(assistant.notices.value["job-1"])
        assistant.noticeAnnounced("job-1")
        assertNull("announcing does not bring it back", assistant.notices.value["job-1"])
    }

    @Test
    fun seenNotice_staysOnlyForAFailedQuestion() = runTest {
        val assistant = assistant()
        assistant.ask("job-1", "When?") { AiNotice(AiTask.CHAT, false, "Offline") }
        runCurrent()

        assistant.noticeSeen("job-1")
        val seen = assistant.notices.value.getValue("job-1")
        assertEquals("the chat still shows why", "Offline", seen.message)
        assertNull("seen in the chat, so not announced after it", seen.announcement())
        assertNull(seen.cardLabel())
        assertEquals("When?", assistant.questions.value["job-1"])

        assistant.ask("job-1", "When?") { AiNotice(AiTask.CHAT, true, "") }
        runCurrent()
        assertEquals("a new answer is announced again", "Answer ready", assistant.notices.value.getValue("job-1").announcement())

        assistant.start("job-2", AiTask.SUMMARY) { AiNotice(AiTask.SUMMARY, false, "Offline") }
        runCurrent()
        assistant.noticeSeen("job-2")
        assertNull(assistant.notices.value["job-2"])
    }

    @Test
    fun cardLabels_nameTheTaskAndItsOutcome() {
        assertEquals(
            listOf("Summarizing…", "Translating…", "Answering…"),
            AiTask.entries.map { it.runningLabel },
        )
        assertEquals(
            listOf("Summary ready", "Translation ready", "Answer ready"),
            AiTask.entries.map { AiNotice(it, true, "x").cardLabel() },
        )
        assertEquals(
            listOf("Couldn't summarize", "Couldn't translate", "Couldn't answer"),
            AiTask.entries.map { AiNotice(it, false, "x").cardLabel() },
        )
    }

    @Test
    fun homeAnnouncement_namesTheTranscript() = runTest {
        assertEquals("Answer ready · Standup", AiNotice(AiTask.CHAT, true, "").homeAnnouncement("Standup"))
        assertEquals("Summary ready · Standup", done.copy(message = "Summary ready · $0.0004").homeAnnouncement("Standup"))
        for (task in AiTask.entries) {
            val failed = AiNotice(task, false, "Offline")
            assertEquals("${task.failedLabel} · Standup", failed.homeAnnouncement("Standup"))
        }
        assertEquals("Answer ready · " + "a".repeat(40) + "…", AiNotice(AiTask.CHAT, true, "").homeAnnouncement("a".repeat(41)))

        val assistant = assistant()
        assistant.start("job-1", AiTask.SUMMARY) { awaitCancellation() }
        assistant.cancel("job-1")
        runCurrent()
        val cancelled = assistant.notices.value.getValue("job-1")
        assertNull("the user did this", cancelled.homeAnnouncement("Standup"))
        assertNull(cancelled.cardLabel())
    }

    @Test
    fun nextToAnnounce_skipsWhatWasSaidAndWhatIsBeingDeleted() {
        val ready = AiNotice(AiTask.CHAT, true, "")
        val notices = mapOf("said" to ready.copy(isAnnounced = true), "deleting" to ready, "new" to ready)
        assertEquals("new", nextToAnnounce(notices, setOf("deleting")))
        assertEquals("undone", "deleting", nextToAnnounce(notices, emptySet()))
        assertNull(nextToAnnounce(notices - "new", setOf("deleting")))
    }

    @Test
    fun announcement_isShortForQuestionsAndEmptyOnceShown() = runTest {
        val failed = AiNotice(AiTask.CHAT, false, "Offline")
        assertEquals("Answer ready", AiNotice(AiTask.CHAT, true, "").announcement())
        assertEquals("Couldn't answer", failed.announcement())
        assertNull(failed.copy(isAnnounced = true).announcement())
        assertEquals("Done", done.announcement())
        assertNull(done.copy(isAnnounced = true).announcement())

        val failedSummary = AiNotice(AiTask.SUMMARY, false, "Offline", isAnnounced = true)
        assertEquals("Home did not say why", "Offline", failedSummary.announcement())
        assertNull(failedSummary.copy(isSeen = true).announcement())

        val assistant = TranscriptAssistant(backgroundScope)
        assistant.ask("job-1", "When?") { awaitCancellation() }
        assistant.cancel("job-1")
        runCurrent()
        assertEquals(
            "the user stopped it, nothing went wrong",
            "Cancelled. Work already done may still be billed.",
            assistant.notices.value.getValue("job-1").announcement(),
        )
    }
}
