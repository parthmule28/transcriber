package com.parthmule.transcriber.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TranscriptSummaryParserTest {
    private val json = """
        {"suggested_title":"Budget call","summary":"They agreed on a budget. Work starts Monday.",
         "key_points":["Budget is ₹40,000","Start on Monday"],"action_items":["Asha sends the invoice"]}
    """.trimIndent()
    private val expected = TranscriptSummaryContent(
        suggestedTitle = "Budget call",
        overview = "They agreed on a budget. Work starts Monday.",
        keyPoints = listOf("Budget is ₹40,000", "Start on Monday"),
        actionItems = listOf("Asha sends the invoice"),
    )

    @Test
    fun cleanJson() = assertEquals(expected, TranscriptSummaryParser.parse(json))

    @Test
    fun jsonInsideFencesOrProse() {
        for (wrapped in listOf("```json\n$json\n```", "```\n$json\n```", "Here is the summary:\n$json\nHope it helps!", "\n $json \n")) {
            assertEquals(expected, TranscriptSummaryParser.parse(wrapped))
        }
    }

    @Test
    fun missingOrNullFields_areEmpty() {
        assertEquals(
            TranscriptSummaryContent(null, "Short call.", emptyList(), emptyList()),
            TranscriptSummaryParser.parse("""{"summary":"Short call.","suggested_title":null,"key_points":null}"""),
        )
        assertEquals(
            TranscriptSummaryContent(null, "", listOf("Only a point"), emptyList()),
            TranscriptSummaryParser.parse("""{"key_points":["Only a point"]}"""),
        )
    }

    @Test
    fun looseLists_areCleanedUp() {
        val parsed = TranscriptSummaryParser.parse(
            """{"summary":"S","key_points":"One point","action_items":["- Call Asha",{"task":"Pay rent","owner":"Dev","due":null},"  ",7]}""",
        )
        assertEquals(listOf("One point"), parsed.keyPoints)
        assertEquals(listOf("Call Asha", "Pay rent · Dev", "7"), parsed.actionItems)
    }

    @Test
    fun title_isOneShortLineWithoutQuotes() {
        fun title(raw: String) = TranscriptSummaryParser.parse("""{"summary":"S","suggested_title":"$raw"}""").suggestedTitle
        assertEquals("Trip plan", title("""\"Trip\n plan\""""))
        assertNull(title("  "))
        assertTrue(title("word ".repeat(60))!!.length <= 80)
    }

    @Test
    fun plainText_isUsedAsTheSummary() {
        assertEquals(
            TranscriptSummaryContent(null, "They talked about the budget.", emptyList(), emptyList()),
            TranscriptSummaryParser.parse(" They talked about the budget.\n"),
        )
        assertEquals("Set {a, b} was discussed.", TranscriptSummaryParser.parse("Set {a, b} was discussed.").overview)
        assertEquals("Fenced words", TranscriptSummaryParser.parse("```\nFenced words\n```").overview)
    }

    @Test
    fun unbalancedBraces_areKeptAsText() {
        for (text in listOf("Smile :} then {", "Only }")) {
            assertEquals(text, TranscriptSummaryParser.parse(text).overview)
        }
    }

    @Test
    fun uselessOrBrokenJson_isEmpty() {
        val broken = listOf("""{"summary":"Never fini""", """{"summary":"Bad "quote" here"}""", """{"summary":"S",}""")
        for (content in broken + listOf("{}", """{"answer":"?"}""", """{"summary":"  "}""", "   ")) {
            assertTrue(content, TranscriptSummaryParser.parse(content).isEmpty)
        }
    }

    @Test
    fun lists_surviveStorage() {
        val stored = TranscriptSummaryParser.encodeLists(expected)
        assertEquals("""{"key_points":["Budget is ₹40,000","Start on Monday"],"action_items":["Asha sends the invoice"]}""", stored)
        assertEquals(expected, TranscriptSummaryParser.fromStorage("Budget call", expected.overview, stored))
        assertNull(TranscriptSummaryParser.fromStorage(null, null, null))
        assertEquals(
            TranscriptSummaryContent(null, "S", emptyList(), emptyList()),
            TranscriptSummaryParser.fromStorage(null, "S", "damaged"),
        )
    }
}
