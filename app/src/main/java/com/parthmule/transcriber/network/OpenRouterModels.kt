package com.parthmule.transcriber.network

import com.parthmule.transcriber.domain.TranscriptSegmentData

data class KeyStatus(
    val label: String?,
    val limitRemaining: Double?,
    val usage: Double?,
    val zdrEnforcedForOpenAi: Boolean?,
)

data class TranscriptionUsage(
    val seconds: Double?,
    val cost: Double?,
)

data class ChunkTranscriptionResult(
    val text: String,
    val usage: TranscriptionUsage?,
    val generationId: String?,
    /** Empty when the provider gave no timestamps. Times start at the beginning of the chunk. */
    val segments: List<TranscriptSegmentData> = emptyList(),
)

data class ChatMessagePayload(
    val role: String,
    val content: String,
)

data class ChatCompletionResult(
    val content: String,
    val promptTokens: Int?,
    val completionTokens: Int?,
    val cachedTokens: Int?,
    val cost: Double?,
    val generationId: String?,
    /** The model did not say it finished, for example at an output limit, so [content] may be incomplete or empty. */
    val isCutOff: Boolean = false,
)

/**
 * Safe error hierarchy for OpenRouter requests. Error messages are static so
 * API keys and untrusted upstream response bodies can never leak into UI/logs.
 * Each says what happened and what to do next, for transcription and AI tasks alike.
 */
sealed class OpenRouterException(
    val userMessage: String,
    val statusCode: Int? = null,
    val retryAfterSeconds: Double? = null,
) : Exception(userMessage) {

    class InvalidKey : OpenRouterException(
        userMessage = "The OpenRouter key is missing or no longer works. Enter it again in Settings.",
        statusCode = 401,
    )

    class InsufficientCredits : OpenRouterException(
        userMessage = "There is not enough OpenRouter credit left. Add credit or raise the key's limit at openrouter.ai, then try again.",
        statusCode = 402,
    )

    class InFlightBudget(
        retryAfterSeconds: Double? = null,
    ) : OpenRouterException(
        userMessage = "OpenRouter is still busy with earlier work. Wait a minute, then try again.",
        statusCode = 402,
        retryAfterSeconds = retryAfterSeconds,
    )

    class Forbidden : OpenRouterException(
        userMessage = "OpenRouter did not allow this. Check the key's settings at openrouter.ai, or enter a different key in Settings.",
        statusCode = 403,
    )

    class ModelUnavailable : OpenRouterException(
        userMessage = "This AI model is not available privately right now. Try again later, or choose another model in Settings and start over.",
        statusCode = 404,
    )

    class RateLimited(
        retryAfterSeconds: Double? = null,
    ) : OpenRouterException(
        userMessage = "OpenRouter is busy right now. Wait a minute, then try again.",
        statusCode = 429,
        retryAfterSeconds = retryAfterSeconds,
    )

    class InvalidRequest(statusCode: Int = 400) : OpenRouterException(
        userMessage = "OpenRouter could not process this. Try again, or choose another model in Settings and start over.",
        statusCode = statusCode,
    )

    class Timeout(statusCode: Int? = 408) : OpenRouterException(
        userMessage = "This took too long and was stopped. It may still be billed. Check your internet connection, then try again.",
        statusCode = statusCode,
    )

    class ProviderFailure(
        statusCode: Int,
        retryAfterSeconds: Double? = null,
    ) : OpenRouterException(
        userMessage = "The AI service had a problem. Wait a minute, then try again.",
        statusCode = statusCode,
        retryAfterSeconds = retryAfterSeconds,
    )

    /** The model's answer was cut off or held nothing usable. */
    class IncompleteAnswer : OpenRouterException(
        userMessage = "The AI answer was not complete. Try again, or choose another model in Settings.",
    )

    /** Not from OpenRouter: this part of the recording could not be prepared for upload. */
    class UnreadableAudio : OpenRouterException(
        userMessage = "Part of this audio could not be read. Use the button below to try again.",
    )

    class NetworkFailure : OpenRouterException(
        userMessage = "Could not reach OpenRouter. Check your Wi-Fi or mobile data, then try again.",
    )
}
