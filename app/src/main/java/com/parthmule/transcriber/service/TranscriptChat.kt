package com.parthmule.transcriber.service

import com.parthmule.transcriber.data.CuratedChatModels
import com.parthmule.transcriber.domain.ChatSource
import com.parthmule.transcriber.domain.SpeakerNames
import com.parthmule.transcriber.domain.TranscriptChatMemory
import com.parthmule.transcriber.network.ChatApi
import com.parthmule.transcriber.network.ChatCompletionResult
import com.parthmule.transcriber.network.OpenRouterException
import com.parthmule.transcriber.storage.TranscriptChatMessageEntity
import com.parthmule.transcriber.storage.TranscriptStore
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private const val CHAT_ANSWER_TOKENS = 8_000
private const val CUT_OFF_ADVICE = "Ask a more specific question, or choose another model in Settings."

/** 200 words can take 300 tokens in English and several times that in Hindi. */
private const val COMPACTION_TOKENS = 1_000
private const val REASONING_TOKENS = 2_000

/** Reasoning counts towards the output limit, so models that cannot skip it need room for it. */
private fun reasoningTokens(modelId: String): Int =
    if (CuratedChatModels.byId(modelId)?.alwaysReasons == true) REASONING_TOKENS else 0

/** Answers [question] about a transcript and saves both together, so no question is left without an answer. */
internal suspend fun askTranscript(
    store: TranscriptStore,
    api: ChatApi,
    apiKey: String,
    modelId: String,
    jobId: String,
    question: String,
    nowMillis: () -> Long = System::currentTimeMillis,
): AiNotice = noticeFor(AiTask.CHAT) {
    val transcript = store.getTranscript(jobId)?.takeIf { it.transcriptText.isNotBlank() }
        ?: return AiNotice(AiTask.CHAT, false, "This transcript has no text to ask about.")
    val messages = store.getChatMessages(jobId)
    var memory = transcript.chatMemorySummary
    var memoryUpTo = transcript.chatMemoryUpToMessageId

    val oldest = TranscriptChatMemory.toCompact(messages, memoryUpTo)
    val compaction = if (oldest.isEmpty()) null else compact(api, apiKey, modelId, memory, oldest)
    // Notes that were cut off would lose the newest messages for good.
    if (compaction != null && !compaction.isCutOff) {
        memory = compaction.content.trim()
        memoryUpTo = oldest.last().id
        store.updateChatMemory(jobId, memory, memoryUpTo)
    }

    val source = ChatSource(
        text = transcript.transcriptText,
        segments = store.getSegments(jobId),
        speakerNames = SpeakerNames.decode(transcript.speakerNamesJson),
        summary = transcript.summaryText,
    )
    val previousQuestion = messages.lastOrNull { it.role == "user" }?.content
    val answer = try {
        // Without reasoning, which can use up the whole limit before the answer starts.
        api.completeWithRetry(
            apiKey = apiKey,
            modelId = modelId,
            messages = TranscriptChatMemory.prompt(
                context = TranscriptChatMemory.context(source, question, previousQuestion),
                memory = memory,
                recent = TranscriptChatMemory.recent(messages, memoryUpTo),
                question = question,
            ),
            reasoningEffort = "none",
            maxTokens = CHAT_ANSWER_TOKENS + reasoningTokens(modelId),
            allowCutOff = true,
        )
    } catch (_: OpenRouterException.IncompleteAnswer) {
        return AiNotice(AiTask.CHAT, false, "The AI could not finish its answer. $CUT_OFF_ADVICE")
    }

    val text = TranscriptChatMemory.cleanAnswer(answer.content)
    val now = nowMillis()
    val costs = listOfNotNull(compaction, answer).map { it.cost }
    val exchange = listOf(
        TranscriptChatMessageEntity(
            jobId = jobId, role = "user", content = question, cost = null, createdAtMillis = now,
        ),
        TranscriptChatMessageEntity(
            jobId = jobId,
            role = "assistant",
            content = if (answer.isCutOff) "$text…\n\n(This answer was cut off. $CUT_OFF_ADVICE)" else text,
            cost = if (null in costs) null else costs.filterNotNull().sum(),
            createdAtMillis = now,
        ),
    )
    currentCoroutineContext().ensureActive()
    // Room can save the rows and still report a cancellation, which would offer to ask again.
    withContext(NonCancellable) {
        try {
            store.insertChatMessages(exchange)
            AiNotice(AiTask.CHAT, succeeded = true, message = "")
        } catch (_: Exception) {
            AiNotice(
                AiTask.CHAT, false,
                "The answer could not be saved, but may still be billed. Free up some storage, then try again.",
            )
        }
    }
}

/** The new notes, which may be cut off, or null if this failed in a way that need not stop the question. */
private suspend fun compact(
    api: ChatApi,
    apiKey: String,
    modelId: String,
    memory: String?,
    oldest: List<TranscriptChatMessageEntity>,
): ChatCompletionResult? = try {
    api.completeWithRetry(
        apiKey = apiKey,
        modelId = modelId,
        messages = TranscriptChatMemory.compactionPrompt(memory, oldest),
        maxTokens = COMPACTION_TOKENS + reasoningTokens(modelId),
        allowCutOff = true,
    )
} catch (error: OpenRouterException) {
    when (error) {
        is OpenRouterException.InvalidKey,
        is OpenRouterException.Forbidden,
        is OpenRouterException.InsufficientCredits,
        is OpenRouterException.NetworkFailure,
        -> throw error
        else -> null
    }
}
