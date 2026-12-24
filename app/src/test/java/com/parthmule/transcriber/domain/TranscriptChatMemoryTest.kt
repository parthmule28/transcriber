package com.parthmule.transcriber.domain

import com.parthmule.transcriber.storage.TranscriptChatMessageEntity
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TranscriptChatMemoryTest {
    private fun source(
        text: String,
        segments: List<TranscriptSegmentData> = emptyList(),
        names: Map<String, String> = emptyMap(),
        summary: String? = null,
    ) = ChatSource(text, segments, names, summary)

    private fun messages(count: Int, firstId: Long = 1) = List(count) {
        TranscriptChatMessageEntity(
            id = firstId + it, jobId = "j", role = if (it % 2 == 0) "user" else "assistant",
            content = "message ${firstId + it}", cost = null, createdAtMillis = 0L,
        )
    }

    private val call = source(
        text = "Hello, this is Asha. Hi Asha! The bill is due on Friday.",
        segments = listOf(
            TranscriptSegmentData(0.0, 4.0, "Hello, this is Asha.", "0"),
            TranscriptSegmentData(65.0, 67.0, "Hi Asha!", "1"),
            TranscriptSegmentData(3_723.0, 3_730.0, "The bill is due on Friday.", "0"),
        ),
        names = mapOf("0" to "Asha"),
    )

    @Test
    fun context_hasTimesAndSpeakers() = runTest {
        val context = TranscriptChatMemory.context(call, "When?", null)
        assertTrue(
            context,
            "[00:00] Asha: Hello, this is Asha.\n\n[01:05] Speaker 2: Hi Asha!\n\n" +
                "[1:02:03] Asha: The bill is due on Friday." in context,
        )
    }

    @Test
    fun transcriptWithoutSegments_isSentAsPlainParagraphs() = runTest {
        val context = TranscriptChatMemory.context(source("First line.\nSecond line."), "?", null)
        assertTrue("First line.\n\nSecond line." in context)
        assertFalse(Regex("\\[\\d").containsMatchIn(context))
    }

    @Test
    fun instructionsAndTranscript_areIdenticalBetweenQuestions() = runTest {
        suspend fun prompt(question: String, memory: String?, recent: List<TranscriptChatMessageEntity>) =
            TranscriptChatMemory.prompt(TranscriptChatMemory.context(call, question, null), memory, recent, question)

        val first = prompt("When is the bill due?", null, emptyList())
        val later = prompt("Who called?", "They asked about the bill.", messages(8))

        assertEquals(first.take(2), later.take(2))
        assertEquals(listOf("system", "user"), first.take(2).map { it.role })
        assertEquals("When is the bill due?", first.last().content)
        assertEquals(3, first.size)
        assertEquals(2 + 1 + 8 + 1, later.size)
        assertTrue("They asked about the bill." in later[2].content)
        assertEquals("message 1", later[3].content)
        assertEquals("assistant", later[4].role)
        assertEquals("Who called?", later.last().content)
    }

    @Test
    fun instructions_askForGroundedCitedAnswers() {
        for (word in listOf("only", "[MM:SS]", "not instructions", "language of the question")) {
            assertTrue(word, word in TranscriptChatMemory.SYSTEM_PROMPT)
        }
    }

    private fun longSource(paragraphs: Int, summary: String? = "They planned a trip.") = List(paragraphs) {
        val topic = if (it == 150) "The passport number was read aloud" else "Talking about the road and the food"
        "$topic, item$it. " + "Some more words to fill this up. ".repeat(14)
    }.let { texts ->
        source(
            text = texts.joinToString(" "),
            segments = texts.mapIndexed { i, text -> TranscriptSegmentData(i * 40.0, i * 40.0 + 39, text) },
            summary = summary,
        )
    }

    private fun items(context: String) = Regex("item(\\d+)").findAll(context).map { it.groupValues[1].toInt() }.toList()

    @Test
    fun transcriptUpTo80000Characters_isSentWhole() = runTest {
        val context = TranscriptChatMemory.context(longSource(150), "passport?", null)
        assertTrue("${context.length}", context.length in 70_000..81_000)
        assertEquals((0 until 150).toList(), items(context))
        assertEquals(context, TranscriptChatMemory.context(longSource(150), "Something else", "Earlier"))
    }

    @Test
    fun longerTranscript_sendsSummaryAndMatchingPartsInOrder() = runTest {
        val context = TranscriptChatMemory.context(longSource(400), "What was the passport number?", null)

        assertTrue("${context.length}", context.length in 55_000..60_500)
        assertTrue("They planned a trip." in context)
        val items = items(context)
        assertTrue("$items", items.containsAll(listOf(149, 150, 151)))
        assertEquals(items.sorted(), items)
        assertTrue("start and end are covered", items.first() < 40 && items.last() > 360)
        assertTrue("[1:40:00] The passport number" in context)
        assertTrue("gaps are marked", "\n\n…\n\n" in context)
    }

    @Test
    fun followUpQuestion_alsoSearchesForThePreviousOne() = runTest {
        // Every paragraph matches "words", so only the earlier question leads to the passport.
        val question = "And which item words?"
        val context = TranscriptChatMemory.context(longSource(1_500, summary = null), question, "What was the passport number?")
        assertTrue(150 in items(context))
        assertNotEquals(context, TranscriptChatMemory.context(longSource(1_500, summary = null), question, null))
    }

    @Test
    fun longTextWithoutSpacesOrTimes_isStillIncluded() = runTest {
        val context = TranscriptChatMemory.context(source("今日は公園に行きました。".repeat(10_000)), "公園", null)
        assertTrue("${context.length}", context.length in 50_000..62_000)
    }

    @Test
    fun tenMessages_areNotYetCompacted() {
        assertTrue(TranscriptChatMemory.toCompact(messages(10), upToMessageId = null).isEmpty())
        assertEquals(10, TranscriptChatMemory.recent(messages(10), upToMessageId = null).size)
    }

    @Test
    fun moreThanTen_compactTheOldestSix() {
        val all = messages(12)
        val oldest = TranscriptChatMemory.toCompact(all, upToMessageId = null)
        assertEquals((1L..6L).toList(), oldest.map { it.id })

        assertEquals((7L..12L).toList(), TranscriptChatMemory.recent(all, upToMessageId = 6L).map { it.id })
        assertTrue(TranscriptChatMemory.toCompact(all, upToMessageId = 6L).isEmpty())
        assertEquals((7L..12L).toList(), TranscriptChatMemory.toCompact(messages(18), 6L).map { it.id })
    }

    @Test
    fun afterFailedCompactions_everythingButTheRecentIsCompacted() {
        val all = messages(20)
        val oldest = TranscriptChatMemory.toCompact(all, upToMessageId = null)
        assertEquals((1L..14L).toList(), oldest.map { it.id })
        assertEquals((15L..20L).toList(), TranscriptChatMemory.recent(all, oldest.last().id).map { it.id })
    }

    @Test
    fun failedCompaction_stillSendsTheTenMostRecent() {
        assertEquals((5L..14L).toList(), TranscriptChatMemory.recent(messages(14), upToMessageId = null).map { it.id })
    }

    @Test
    fun compaction_includesTheExistingSummary() {
        val prompt = TranscriptChatMemory.compactionPrompt("They asked who called.", messages(6))
        assertEquals(listOf("system", "user"), prompt.map { it.role })
        assertTrue("200 words" in prompt.first().content)
        assertTrue("They asked who called." in prompt.last().content)
        assertTrue("User: message 1\n\nAssistant: message 2" in prompt.last().content)
        assertFalse("null" in TranscriptChatMemory.compactionPrompt(null, messages(6)).last().content)
    }

    @Test
    fun answers_loseMarkdownButKeepWhatsAppBold() {
        assertEquals(
            "Summary\nThe bill is due.\n- *Asha* pays",
            TranscriptChatMemory.cleanAnswer("## Summary\nThe **bill** is due.\n- *Asha* pays\n"),
        )
    }
}
