package com.parthmule.transcriber.network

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

    class RateLimited(
        retryAfterSeconds: Double? = null,
    ) : OpenRouterException(
        userMessage = "OpenRouter is rate limiting requests. Retrying shortly.",
        statusCode = 429,
        retryAfterSeconds = retryAfterSeconds,
    )

    class InvalidRequest(statusCode: Int = 400) : OpenRouterException(
        userMessage = "The audio chunk or transcription request was rejected.",
        statusCode = statusCode,
    )

    class Timeout(statusCode: Int? = 408) : OpenRouterException(
        userMessage = "The transcription request timed out. It may still have been billed.",
        statusCode = statusCode,
    )

    class ProviderFailure(statusCode: Int) : OpenRouterException(
        userMessage = "The upstream transcription provider returned an error.",
        statusCode = statusCode,
    )

    /** Not from OpenRouter: this part of the recording could not be prepared for upload. */
    class UnreadableAudio : OpenRouterException(
        userMessage = "Part of this audio could not be read. Resume to try it again.",
    )

    class NetworkFailure : OpenRouterException(
        userMessage = "Could not reach OpenRouter. Check your internet connection.",
    )
}
