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
 */
sealed class OpenRouterException(
    val userMessage: String,
    val statusCode: Int? = null,
    val retryAfterSeconds: Double? = null,
) : Exception(userMessage) {

    class InvalidKey : OpenRouterException(
        userMessage = "The OpenRouter API key is invalid. Check it in Settings.",
        statusCode = 401,
    )

    class InsufficientCredits : OpenRouterException(
        userMessage = "The OpenRouter account or API key has insufficient credits.",
        statusCode = 402,
    )

    class InFlightBudget(
        retryAfterSeconds: Double? = null,
    ) : OpenRouterException(
        userMessage = "OpenRouter temporarily held credits for active requests. Retrying shortly.",
        statusCode = 402,
        retryAfterSeconds = retryAfterSeconds,
    )

    class Forbidden : OpenRouterException(
        userMessage = "Request blocked by API key guardrails or account restrictions.",
        statusCode = 403,
    )

    class ModelUnavailable : OpenRouterException(
        userMessage = "No zero-retention provider offers this model for your API key. Choose another model in Settings.",
        statusCode = 404,
    )

    class RateLimited(
        retryAfterSeconds: Double? = null,
    ) : OpenRouterException(
        userMessage = "OpenRouter is rate limiting requests. Retrying shortly.",
        statusCode = 429,
        retryAfterSeconds = retryAfterSeconds,
    )

    class InvalidRequest(statusCode: Int = 400) : OpenRouterException(
        userMessage = "OpenRouter rejected the request.",
        statusCode = statusCode,
    )

    class Timeout(statusCode: Int? = 408) : OpenRouterException(
        userMessage = "The request timed out. It may still have been billed.",
        statusCode = statusCode,
    )

    class ProviderFailure(
        statusCode: Int,
        retryAfterSeconds: Double? = null,
    ) : OpenRouterException(
        userMessage = "The model provider returned an error. Try again in a moment.",
        statusCode = statusCode,
        retryAfterSeconds = retryAfterSeconds,
    )

    /** The model's answer was cut off or held nothing usable. */
    class IncompleteAnswer : OpenRouterException(
        userMessage = "The AI model did not give a complete answer. Try again, or choose another model in Settings.",
    )

    /** Not from OpenRouter: this part of the recording could not be prepared for upload. */
    class UnreadableAudio : OpenRouterException(
        userMessage = "Part of this audio could not be read. Resume to try it again.",
    )

    class NetworkFailure : OpenRouterException(
        userMessage = "Could not reach OpenRouter. Check your internet connection.",
    )
}
