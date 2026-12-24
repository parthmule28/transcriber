package com.parthmule.transcriber.network

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenRouterExceptionTest {
    private val errors = listOf(
        OpenRouterException.InvalidKey(),
        OpenRouterException.InsufficientCredits(),
        OpenRouterException.InFlightBudget(),
        OpenRouterException.Forbidden(),
        OpenRouterException.ModelUnavailable(),
        OpenRouterException.RateLimited(),
        OpenRouterException.InvalidRequest(),
        OpenRouterException.Timeout(),
        OpenRouterException.ProviderFailure(502),
        OpenRouterException.IncompleteAnswer(),
        OpenRouterException.UnreadableAudio(),
        OpenRouterException.NetworkFailure(),
    )

    @Test
    fun everyMessage_saysWhatToDoWithoutJargon() {
        val jargon = listOf(
            "guardrail", "rate limit", "in-flight", "zero-retention", "zdr", "provider", "api", "request", "credits for", "shortly",
        )
        val actions = listOf("try", "enter", "add", "check", "choose")
        for (message in errors.map { it.userMessage }) {
            val words = message.lowercase()
            for (term in jargon) assertFalse("\"$term\" in: $message", term in words)
            assertTrue("no next step: $message", actions.any { Regex("\\b$it\\b") in words })
            assertTrue("two short sentences: $message", message.endsWith(".") && message.length <= 140)
        }
    }

    @Test
    fun errorsThatMayBeBilled_sayThatTimeoutsCanCost() {
        assertTrue("billed" in OpenRouterException.Timeout().userMessage)
    }
}
