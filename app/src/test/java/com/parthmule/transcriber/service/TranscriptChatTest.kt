package com.parthmule.transcriber.service

import com.parthmule.transcriber.domain.TranscriptSegmentData
import com.parthmule.transcriber.network.ChatApi
import com.parthmule.transcriber.network.ChatCompletionResult
import com.parthmule.transcriber.network.ChatMessagePayload
import com.parthmule.transcriber.network.OpenRouterException
import com.parthmule.transcriber.storage.InMemoryTranscriptStore
import com.parthmule.transcriber.storage.JobStatus
import com.parthmule.transcriber.storage.TranscriptChatMessageEntity
import com.parthmule.transcriber.storage.TranscriptEntity
import com.parthmule.transcriber.storage.TranscriptStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TranscriptChatTest {
    private data class Request(val messages: List<ChatMessagePayload>, val effort: String, val maxTokens: Int?) {
        val isCompaction get() = "200 words" in messages.first().content
    }

    private class FakeChatApi(private val answer: suspend (Request) -> ChatCompletionResult) : ChatApi {
        val requests = mutableListOf<Request>()

        override suspend fun complete(
            apiKey: String, model: String, messages: List<ChatMessagePayload>, reasoningEffort: String,
            expectJsonObject: Boolean, maxTokens: Int?,
        ): ChatCompletionResult {
            val request = Request(messages, reasoningEffort, maxTokens)
            requests += request
            return answer(request)
        }
    }

    private val store = InMemoryTranscriptStore()

    private suspend fun save(text: String = "Hello Asha. The bill is due on Friday.") {
        store.upsertTranscript(
            TranscriptEntity(
                id = "job-1", title = "Call", cachedAudioPath = null, durationSeconds = 60.0, modelId = "m",
                status = JobStatus.COMPLETED.name, completedChunks = 1, totalChunks = 1, transcriptText = text,
                totalCost = null, errorMessage = null, createdAtMillis = 1L, updatedAtMillis = 1L,
                speakerNamesJson = """{"0":"Ravi"}""",
            ),
        )
        store.replaceSegments("job-1", listOf(TranscriptSegmentData(5.0, 9.0, text, "0")))
    }

    private suspend fun saveMessages(count: Int) = store.insertChatMessages(
        List(count) {
            TranscriptChatMessageEntity(
                jobId = "job-1", role = if (it % 2 == 0) "user" else "assistant", content = "old ${it + 1}",
                cost = null, createdAtMillis = 0L,
            )
        },
    )

    private fun result(content: String, cost: Double? = 0.001, isCutOff: Boolean = false) =
        ChatCompletionResult(content, 10, 5, 0, cost, "gen", isCutOff)

    private suspend fun ask(
        api: ChatApi,
        question: String = "When is it due?",
        model: String = "deepseek/deepseek-v4.1-flash",
        store: TranscriptStore = this.store,
    ) = askTranscript(store, api, "key", model, "job-1", question, nowMillis = { 7L })

    @Test
    fun answer_isSavedWithItsQuestionAndCost() = runTest {
        save()
        val api = FakeChatApi { result("On **Friday** [00:05].", cost = 0.0004) }

        assertTrue(ask(api).succeeded)

        val request = api.requests.single()
        assertEquals("reasoning would use up the answer limit", "none", request.effort)
        assertTrue("credit is held for the limit", request.maxTokens!! in 1_000..8_000)
        assertTrue("[00:05] Ravi: Hello Asha." in request.messages[1].content)
        assertEquals("When is it due?", request.messages.last().content)
        val saved = store.getChatMessages("job-1")
        assertEquals(
            listOf(Triple("user", "When is it due?", null), Triple("assistant", "On Friday [00:05].", 0.0004)),
            saved.map { Triple(it.role, it.content, it.cost) },
        )
        assertTrue(saved.all { it.createdAtMillis == 7L })
    }

    @Test
    fun secondQuestion_sendsTheFirstExchange() = runTest {
        save()
        ask(FakeChatApi { result("On Friday.") })
        val api = FakeChatApi { result("Ravi.") }
        ask(api, "Who said so?")
        assertEquals(
            listOf("When is it due?", "On Friday.", "Who said so?"),
            api.requests.single().messages.drop(2).map { it.content },
        )
    }

    @Test
    fun longChat_isCompactedBeforeTheQuestion() = runTest {
        save()
        saveMessages(12)
        val api = FakeChatApi { if (it.isCompaction) result("Notes.", 0.0001) else result("Friday.", 0.001) }

        ask(api)

        val (compaction, question) = api.requests
        assertEquals("none", compaction.effort)
        assertTrue("room for 200 words in any language", compaction.maxTokens!! in 800..1_500)
        assertTrue("old 6" in compaction.messages.last().content && "old 7" !in compaction.messages.last().content)
        assertTrue("Notes." in question.messages[2].content)
        assertEquals((7..12).map { "old $it" } + "When is it due?", question.messages.drop(3).map { it.content })
        val saved = store.getTranscript("job-1")!!
        assertEquals("Notes.", saved.chatMemorySummary)
        assertEquals(6L, saved.chatMemoryUpToMessageId)
        assertEquals("both requests are counted", 0.0011, store.getChatMessages("job-1").last().cost!!, 1e-9)
    }

    @Test
    fun modelsThatAlwaysReason_getRoomForItWhenCompacting() = runTest {
        save()
        saveMessages(12)
        val api = FakeChatApi { result("ok") }
        ask(api, model = "z-ai/glm-5.3-flash")
        assertTrue(api.requests.first().maxTokens!! > 1_000)
    }

    @Test
    fun modelsThatAlwaysReason_getRoomForItWhenAnswering() = runTest {
        save()
        val api = FakeChatApi { result("ok") }
        ask(api)
        ask(api, model = "z-ai/glm-5.3-flash")
        assertEquals(listOf<Int?>(8_000, 10_000), api.requests.map { it.maxTokens })
    }

    @Test
    fun failedCompaction_changesNothingAndStillAnswers() = runTest {
        for (failure in listOf<() -> ChatCompletionResult>(
            { throw OpenRouterException.Timeout() },
            { result("", isCutOff = true) },
            { result("Half of the no", isCutOff = true) },
        )) {
            store.clearChat("job-1")
            save()
            saveMessages(12)
            val api = FakeChatApi { if (it.isCompaction) failure() else result("Friday.") }

            assertTrue(ask(api).succeeded)

            assertNull(store.getTranscript("job-1")!!.chatMemorySummary)
            assertEquals(10 + 1, api.requests.last().messages.drop(2).size)
        }
    }

    @Test
    fun compactionErrorsThatAlsoStopTheQuestion_areNotRepeated() = runTest {
        save()
        saveMessages(12)
        val api = FakeChatApi { throw OpenRouterException.InvalidKey() }
        assertEquals(OpenRouterException.InvalidKey().userMessage, ask(api).message)
        assertEquals(1, api.requests.size)
    }

    @Test
    fun cutOffAnswer_isKeptAndMarked() = runTest {
        save()
        assertTrue(ask(FakeChatApi { result("The bill is", isCutOff = true) }).succeeded)
        val advice = "Ask a more specific question, or choose another model in Settings."
        assertEquals("The bill is…\n\n(This answer was cut off. $advice)", store.getChatMessages("job-1").last().content)

        val empty = ask(FakeChatApi { result(" ", isCutOff = true) })
        assertFalse(empty.succeeded)
        assertEquals("The AI could not finish its answer. $advice", empty.message)
        assertEquals(2, store.getChatMessages("job-1").size)
    }

    @Test
    fun failures_saveNothingAndExplain() = runTest {
        save()
        val offline = ask(FakeChatApi { throw OpenRouterException.NetworkFailure() })
        assertFalse(offline.succeeded)
        assertEquals(OpenRouterException.NetworkFailure().userMessage, offline.message)

        val full = object : TranscriptStore by store {
            override suspend fun insertChatMessages(messages: List<TranscriptChatMessageEntity>) = error("disk full: private text")
        }
        val unsaved = ask(FakeChatApi { result("Friday.") }, store = full)
        assertFalse(unsaved.succeeded || "private text" in unsaved.message)
        assertTrue("billed" in unsaved.message)
        assertTrue(store.getChatMessages("job-1").isEmpty())
    }

    @Test
    fun cancelling_savesNothing() = runTest {
        save()
        val outcome = runCatching { ask(FakeChatApi { throw CancellationException() }) }
        assertTrue(outcome.exceptionOrNull() is CancellationException)
        assertTrue(store.getChatMessages("job-1").isEmpty())
    }

    @Test
    fun deletedTranscript_costsNothing() = runTest {
        val api = FakeChatApi { result("ok") }
        assertFalse(ask(api).succeeded)
        assertTrue(api.requests.isEmpty())
    }

    @Test
    fun costOfUnusableCompaction_isCounted() = runTest {
        save()
        saveMessages(12)
        ask(FakeChatApi { if (it.isCompaction) result("Half", 0.0001, isCutOff = true) else result("Friday.", 0.001) })
        assertEquals(0.0011, store.getChatMessages("job-1").last().cost!!, 1e-9)
    }

    @Test
    fun cancellingWhileTheAnswerIsSaved_keepsIt() = runTest {
        save()
        val saving = CompletableDeferred<Unit>()
        val slow = object : TranscriptStore by store {
            override suspend fun insertChatMessages(messages: List<TranscriptChatMessageEntity>) {
                saving.complete(Unit)
                delay(100)
                store.insertChatMessages(messages)
            }
        }
        val assistant = TranscriptAssistant(backgroundScope)
        assistant.ask("job-1", "When?") { ask(FakeChatApi { result("Friday.") }, "When?", store = slow) }
        saving.await()
        assistant.cancel("job-1")
        assistant.active.first { it.isEmpty() }

        assertEquals(listOf("When?", "Friday."), store.getChatMessages("job-1").map { it.content })
        assertTrue(assistant.questions.value.isEmpty())
        assertTrue(assistant.notices.value.values.none { !it.succeeded })
    }
}
