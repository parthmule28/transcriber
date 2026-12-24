package com.parthmule.transcriber.domain

import com.parthmule.transcriber.storage.InMemoryTranscriptStore
import com.parthmule.transcriber.storage.JobStatus
import com.parthmule.transcriber.storage.TranscriptChatMessageEntity
import com.parthmule.transcriber.storage.TranscriptEntity
import com.parthmule.transcriber.storage.TranscriptStore
import java.io.IOException
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TranscriptBackupTest {
    private val store = InMemoryTranscriptStore()

    private suspend fun add(
        title: String,
        text: String = "Text of $title.",
        status: JobStatus = JobStatus.COMPLETED,
        day: Int = 0,
        change: TranscriptEntity.() -> TranscriptEntity = { this },
    ) = store.upsertTranscript(
        TranscriptEntity(
            id = title, title = title, cachedAudioPath = "/private/$title.audio", durationSeconds = 560.0,
            modelId = "openai/whisper-large-v3-turbo", status = status.name, completedChunks = 1, totalChunks = 2,
            transcriptText = text, totalCost = 0.01, errorMessage = "Use the button below.",
            createdAtMillis = 1_798_016_400_000L + day * 86_400_000L, // 2026-12-23T09:00:00Z
            updatedAtMillis = 1L,
        ).change(),
    )

    private suspend fun chat(id: String, vararg messages: Pair<String, String>) = store.insertChatMessages(
        messages.map { (role, content) ->
            TranscriptChatMessageEntity(jobId = id, role = role, content = content, cost = 0.001, createdAtMillis = 1L)
        },
    )

    private suspend fun backup(store: TranscriptStore = this.store, out: Appendable = StringBuilder()): Pair<BackupResult, String> {
        val result = TranscriptExporter.writeBackup(store, out, emptySet(), Locale.US, TimeZone.getTimeZone("UTC"))
        return result to out.toString()
    }

    @Test
    fun everythingAboutATranscript_isWrittenNewestFirst() = runTest {
        add("Old note", text = "Just this.")
        add("Call with Mom", text = "First paragraph.\nSecond paragraph.", day = 1) {
            copy(
                summaryText = "They planned a trip.",
                actionItemsJson = """{"key_points":["Goa","In May"],"action_items":["Book flights"]}""",
                translatedText = "First translated.\n\nSecond translated.",
                translatedLanguage = "en",
            )
        }
        chat("Call with Mom", "user" to "When?", "assistant" to "In May [00:05].", "user" to "Who?", "assistant" to "Mom.")

        val (result, text) = backup()

        assertEquals(BackupResult(written = 2, unreadable = 0), result)
        assertEquals(
            """
            # Call with Mom

            Dec 24, 2026 · 9:20 · Whisper Large V3 Turbo

            ## Summary

            They planned a trip.

            ### Key points

            - Goa
            - In May

            ### Action items

            - Book flights

            ## Transcript

            First paragraph.

            Second paragraph.

            ## English translation

            First translated.

            Second translated.

            ## Questions and answers

            **You:** When?

            **AI:** In May [00:05].

            **You:** Who?

            **AI:** Mom.

            ---

            # Old note

            Dec 23, 2026 · 9:20 · Whisper Large V3 Turbo

            ## Transcript

            Just this.

            """.trimIndent(),
            text,
        )
    }

    @Test
    fun unfinishedTranscripts_sayWhatIsMissing() = runTest {
        val notes = mapOf(
            JobStatus.RECORDED to "Not transcribed yet.",
            JobStatus.RUNNING to "Still being transcribed when this backup was made.",
            JobStatus.PARTIAL to "Only part of this recording was transcribed.",
            JobStatus.FAILED to "Transcription did not finish.",
            JobStatus.CANCELLED to "Transcription did not finish.",
        )
        for ((status, note) in notes) {
            add("note", text = "Half.", status = status)
            val text = backup().second
            assertTrue(text, "Turbo\n\n*$note*\n\n## Transcript\n\nHalf.\n" in text)
            assertFalse("only makes sense in the app", "button below" in text)

            add("note", text = " ", status = status)
            assertTrue(backup().second.endsWith("*$note*\n\n## Transcript\n\n*No text.*\n"))
        }
    }

    @Test
    fun otherScriptsAndLongText_areKeptWhole() = runTest {
        val words = List(3_000) { "शब्द$it" }
        add("माँ से बात 😀", text = words.joinToString(" "))
        add("会議", text = "これはテストです。", day = 1)
        chat("会議", "user" to "誰？", "assistant" to "田中さん")

        val text = backup().second

        assertTrue("# माँ से बात 😀\n" in text && "これはテストです。" in text && "**AI:** 田中さん" in text)
        assertEquals(words, Regex("शब्द\\d+").findAll(text).map { it.value }.toList())
    }

    @Test
    fun speakers_areNamedWhenTheyChange() = runTest {
        add("Call", text = "Hello Mum. How are you? Fine. Bye.") { copy(speakerNamesJson = """{"0":"Ravi"}""") }
        store.replaceSegments(
            "Call",
            listOf(
                TranscriptSegmentData(0.0, 1.0, "Hello Mom.", "0"),
                TranscriptSegmentData(1.0, 2.0, "How are you?", "0"),
                TranscriptSegmentData(2.0, 3.0, "Fine.", "1"),
                TranscriptSegmentData(3.0, 4.0, "Bye.", "0"),
            ),
        )
        val text = backup().second
        assertTrue(text, text.endsWith("**Ravi:** Hello Mum. How are you?\n\n**Speaker 2:** Fine.\n\n**Ravi:** Bye.\n"))
    }

    @Test
    fun recordingsWaitingToBeDeleted_areLeftOut() = runTest {
        add("Kept")
        add("Private", day = 1)
        val out = StringBuilder()
        assertEquals(BackupResult(1, 0), TranscriptExporter.writeBackup(store, out, except = setOf("Private")))
        assertTrue("# Kept" in out && "Private" !in out)
    }

    @Test
    fun emptyLibrary_writesNothing() = runTest {
        assertEquals(BackupResult(0, 0) to "", backup())
    }

    @Test
    fun transcriptThatCannotBeRead_isNamedAndTheRestIsKept() = runTest {
        add("Good")
        add("Too big", day = 1)
        add("Deleted", day = 2)
        val failing = object : TranscriptStore by store {
            override fun observeSummaries() = store.observeSummaries()
            override suspend fun getTranscript(id: String) = when (id) {
                "Too big" -> throw IllegalStateException("Couldn't read row 0: private")
                "Deleted" -> null
                else -> store.getTranscript(id)
            }
        }

        val (result, text) = backup(failing)

        assertEquals(BackupResult(written = 1, unreadable = 1), result)
        assertTrue(text, text.startsWith("# Too big\n\n*This recording could not be read, so its text is missing here.*\n\n---\n\n# Good\n"))
        assertFalse("private" in text || "Deleted" in text)
    }

    @Test
    fun failedWritesAndCancellation_stopTheBackup() = runTest {
        add("One")
        add("Two")
        val full = object : Appendable {
            override fun append(text: CharSequence?): Appendable = throw IOException("No space left")
            override fun append(text: CharSequence?, start: Int, end: Int): Appendable = throw IOException("No space left")
            override fun append(char: Char): Appendable = throw IOException("No space left")
        }
        assertTrue(runCatching { backup(out = full) }.exceptionOrNull() is IOException)

        // A CancellationException is also an IllegalStateException, like a row that cannot be read.
        val cancelled = object : TranscriptStore by store {
            override suspend fun getTranscript(id: String) = throw CancellationException("closed")
        }
        assertTrue(runCatching { backup(cancelled) }.exceptionOrNull() is CancellationException)
    }

    @Test
    fun transcripts_areReadAndWrittenOneAtATime() = runTest {
        repeat(3) { add("n$it", day = it) }
        val out = StringBuilder()
        val writtenBefore = mutableListOf<Int>()
        val watching = object : TranscriptStore by store {
            override suspend fun getTranscript(id: String): TranscriptEntity? {
                writtenBefore += Regex("Text of").findAll(out).count()
                return store.getTranscript(id)
            }
        }
        backup(watching, out)
        assertEquals(listOf(0, 1, 2), writtenBefore)
    }
}
