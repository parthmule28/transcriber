package com.parthmule.transcriber.domain

import com.parthmule.transcriber.data.CuratedSttModels
import com.parthmule.transcriber.storage.JobStatus
import com.parthmule.transcriber.storage.TranscriptChatMessageEntity
import com.parthmule.transcriber.storage.TranscriptEntity
import com.parthmule.transcriber.storage.TranscriptStore
import com.parthmule.transcriber.ui.buildTimedParagraphs
import com.parthmule.transcriber.ui.formatDuration
import com.parthmule.transcriber.ui.splitIntoDisplayParagraphs
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first

/** [unreadable] transcripts are only named in the backup. */
data class BackupResult(val written: Int, val unreadable: Int)

/** Formats transcripts as the content of a shareable file. */
object TranscriptExporter {
    private val WHITESPACE = Regex("\\s+")
    private val UNSAFE_FILENAME_CHARS = Regex("[\\\\/:*?\"<>|\\p{Cntrl}]")
    private val FILE_EXTENSION = Regex("\\.[A-Za-z][A-Za-z0-9]{1,4}$")
    private const val MAX_FILENAME_BYTES = 200
    private const val MAX_SNAP_CHARS = 30
    private const val PROBE_CHARS = 30
    private val PROBE_SHIFTS = listOf(0, -PROBE_CHARS, PROBE_CHARS, -2 * PROBE_CHARS, 2 * PROBE_CHARS)

    fun toPlainText(transcript: TranscriptEntity): String {
        val text = transcript.transcriptText.trim()
        return if (text.isEmpty()) "" else text + "\n"
    }

    fun toMarkdown(
        transcript: TranscriptEntity,
        locale: Locale = Locale.getDefault(),
        timeZone: TimeZone = TimeZone.getDefault(),
    ): String {
        val summary = summaryToMarkdown(transcript)
        val blocks = headerToMarkdown(transcript, locale, timeZone) + summary +
            (if (summary.isEmpty()) emptyList() else listOf("## Transcript")) +
            splitIntoDisplayParagraphs(transcript.transcriptText)
        return blocks.joinToString("\n\n", postfix = "\n")
    }

    private fun headerToMarkdown(transcript: TranscriptEntity, locale: Locale, timeZone: TimeZone): List<String> {
        val date = SimpleDateFormat("MMM d, yyyy", locale)
            .apply { this.timeZone = timeZone }
            .format(Date(transcript.createdAtMillis))
        val duration = transcript.durationSeconds.takeIf { it > 0.0 }?.let(::formatDuration)
        val model = CuratedSttModels.ALL.firstOrNull { it.id == transcript.modelId }?.displayName
            ?: transcript.modelId
        return listOf("# ${transcript.title}", listOfNotNull(date, duration, model).joinToString(" · "))
    }

    /**
     * Writes every transcript with its summary, translation and chat to [out] as one Markdown
     * document, newest first, leaving out the IDs in [except]. Only one transcript is in memory at a time.
     */
    suspend fun writeBackup(
        store: TranscriptStore,
        out: Appendable,
        except: Set<String> = emptySet(),
        locale: Locale = Locale.getDefault(),
        timeZone: TimeZone = TimeZone.getDefault(),
    ): BackupResult {
        var written = 0
        var unreadable = 0
        for (listed in store.observeSummaries().first()) {
            if (listed.id in except) continue
            val blocks = try {
                val transcript = store.getTranscript(listed.id) ?: continue // Deleted in the meantime.
                backupBlocks(
                    transcript, store.getSegments(listed.id), store.getChatMessages(listed.id), locale, timeZone,
                ).also { written++ }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Android cannot read rows over 2 MB. One of those must not cost the rest of the backup.
                unreadable++
                listOf("# ${listed.title}", "*This recording could not be read, so its text is missing here.*")
            }
            if (written + unreadable > 1) out.append("\n---\n\n")
            blocks.forEachIndexed { index, block ->
                if (index > 0) out.append("\n\n")
                out.append(block)
            }
            out.append("\n")
        }
        return BackupResult(written, unreadable)
    }

    private fun backupBlocks(
        transcript: TranscriptEntity,
        segments: List<TranscriptSegmentData>,
        chat: List<TranscriptChatMessageEntity>,
        locale: Locale,
        timeZone: TimeZone,
    ): List<String> {
        val note = when (transcript.status) {
            JobStatus.COMPLETED.name -> null
            JobStatus.RECORDED.name -> "Not transcribed yet."
            JobStatus.RUNNING.name -> "Still being transcribed when this backup was made."
            JobStatus.PARTIAL.name -> "Only part of this recording was transcribed."
            else -> "Transcription did not finish."
        }
        fun section(heading: String, blocks: List<String>) = if (blocks.isEmpty()) blocks else listOf(heading) + blocks
        return headerToMarkdown(transcript, locale, timeZone) +
            listOfNotNull(note?.let { "*$it*" }) +
            summaryToMarkdown(transcript) +
            "## Transcript" +
            spokenParagraphs(transcript, segments).ifEmpty { listOf("*No text.*") } +
            section("## English translation", splitIntoDisplayParagraphs(transcript.translatedText.orEmpty())) +
            section(
                "## Questions and answers",
                chat.map { "**${if (it.role == "user") "You" else "AI"}:** ${it.content}" },
            )
    }

    /** Paragraphs as on screen, with the speaker's name where the speaker changes. */
    private fun spokenParagraphs(transcript: TranscriptEntity, segments: List<TranscriptSegmentData>): List<String> {
        if (segments.none { it.speakerId != null }) return splitIntoDisplayParagraphs(transcript.transcriptText)
        val names = SpeakerNames.decode(transcript.speakerNamesJson)
        var previous: String? = null
        return buildTimedParagraphs(transcript.transcriptText, segments).map { paragraph ->
            val speaker = paragraph.speakerId?.takeIf { it != previous }
            previous = paragraph.speakerId
            if (speaker == null) paragraph.text else "**${SpeakerNames.label(speaker, names)}:** ${paragraph.text}"
        }
    }

    /** The summary as plain text for the clipboard. */
    fun summaryToText(summary: TranscriptSummaryContent): String {
        fun section(heading: String, items: List<String>) =
            if (items.isEmpty()) "" else items.joinToString("\n", prefix = "$heading\n") { "• $it" }
        return listOf(
            summary.overview,
            section("Key points", summary.keyPoints),
            section("Action items", summary.actionItems),
        ).filter { it.isNotEmpty() }.joinToString("\n\n")
    }

    private fun summaryToMarkdown(transcript: TranscriptEntity): List<String> {
        val summary = TranscriptSummaryParser.fromStorage(
            transcript.suggestedTitle, transcript.summaryText, transcript.actionItemsJson,
        ) ?: return emptyList()
        fun section(heading: String, items: List<String>) =
            if (items.isEmpty()) emptyList() else listOf("### $heading", items.joinToString("\n") { "- $it" })
        return listOf("## Summary") +
            listOf(summary.overview).filter { it.isNotEmpty() } +
            section("Key points", summary.keyPoints) +
            section("Action items", summary.actionItems)
    }

    /**
     * Makes one cue per segment, or per saved chunk when there are no segments. The words always
     * come from the transcript, so that edits are kept.
     */
    fun toSrt(
        transcript: TranscriptEntity,
        chunks: Map<Int, String>,
        segments: List<TranscriptSegmentData> = emptyList(),
    ): String {
        val source = if (segments.isEmpty()) {
            cuesFromChunks(transcript, chunks)
        } else {
            alignSegments(transcript.transcriptText, segments)
        }
        val cues = source
            .map { it.copy(text = collapseWhitespace(it.text)) }
            .filter { it.text.isNotEmpty() }
        return cues.mapIndexed { index, cue ->
            val nextStart = cues.getOrNull(index + 1)?.startSeconds?.takeIf { it > cue.startSeconds }
            val end = cue.endSeconds.coerceAtMost(nextStart ?: cue.endSeconds).coerceAtLeast(cue.startSeconds + 0.001)
            "${index + 1}\n${formatSrtTimestamp(cue.startSeconds)} --> ${formatSrtTimestamp(end)}\n${cue.text}\n"
        }.joinToString("\n")
    }

    internal fun formatSrtTimestamp(seconds: Double): String {
        val totalMillis = (seconds * 1000).roundToLong().coerceAtLeast(0L)
        return String.format(
            Locale.US,
            "%02d:%02d:%02d,%03d",
            totalMillis / 3_600_000,
            totalMillis / 60_000 % 60,
            totalMillis / 1000 % 60,
            totalMillis % 1000,
        )
    }

    fun fileName(title: String, extension: String): String {
        val cleaned = title
            .replace(FILE_EXTENSION, "")
            .replace(UNSAFE_FILENAME_CHARS, "_")
            .trim { it.isWhitespace() || it == '.' }
        val base = StringBuilder()
        var bytes = 0
        for (codePoint in cleaned.codePoints()) {
            val character = String(Character.toChars(codePoint))
            bytes += character.toByteArray(Charsets.UTF_8).size
            if (bytes > MAX_FILENAME_BYTES) break
            base.append(character)
        }
        return "${base.trim().ifEmpty { "transcript" }}.$extension"
    }

    private fun cuesFromChunks(transcript: TranscriptEntity, chunks: Map<Int, String>): List<TranscriptSegmentData> {
        val text = collapseWhitespace(transcript.transcriptText)
        val duration = transcript.durationSeconds.coerceAtLeast(1.0)
        val parts = chunks.toSortedMap().filterValues { it.isNotBlank() }.toList()
        if (parts.isEmpty()) return listOf(TranscriptSegmentData(0.0, duration, text))

        // Characters each chunk added to the assembled text, after overlap removal.
        val lengths = parts.mapIndexed { i, (_, partText) ->
            if (i == 0) {
                TranscriptAssembler.assemble(mapOf(0 to partText)).length
            } else {
                val previous = parts[i - 1].second
                TranscriptAssembler.assemble(mapOf(0 to previous, 1 to partText)).length -
                    TranscriptAssembler.assemble(mapOf(0 to previous)).length
            }.coerceAtLeast(0)
        }
        // Fraction of the original text that comes before each chunk, then 1.0 for the end.
        val total = lengths.sum().toDouble()
        val fractions = lengths.runningFold(0) { sum, length -> sum + length }.map { it / total }

        val original = TranscriptAssembler.assemble(parts.toMap())
        val originalCuts = fractions.drop(1).dropLast(1)
            .map { snapToWordBoundary(original, (it * original.length).roundToInt()) }
        val cuts = listOf(0) + locateCuts(original, text, originalCuts) + text.length

        // Live recordings save short segments, so their indices do not match the 5-minute plan.
        val plan = ChunkPlanner.plan(duration).takeIf { plan ->
            transcript.totalChunks == plan.size && parts.last().first < plan.size
        }

        return parts.mapIndexed { i, (index, _) ->
            val cueText = text.substring(cuts[i], cuts[i + 1])
            if (plan != null) {
                TranscriptSegmentData(plan[index].startSeconds, plan.getOrNull(index + 1)?.startSeconds ?: duration, cueText)
            } else {
                TranscriptSegmentData(fractions[i] * duration, fractions[i + 1] * duration, cueText)
            }
        }
    }

    /**
     * Finds where [cuts] in the [original] text fall in the [edited] text. Each cut is located
     * by unchanged words near it; cuts without any are placed proportionally between the others.
     */
    private fun locateCuts(original: String, edited: String, cuts: List<Int>): List<Int> {
        if (original == edited) return cuts
        val located = arrayOfNulls<Int>(cuts.size)
        var previous = 0
        cuts.forEachIndexed { i, cut ->
            findCut(original, edited, cut)?.takeIf { it >= previous }?.let {
                located[i] = it
                previous = it
            }
        }

        var before = 0 to 0
        return cuts.mapIndexed { i, cut ->
            val found = located[i] ?: run {
                val next = (i + 1..cuts.lastIndex).firstOrNull { located[it] != null }
                val after = if (next != null) cuts[next] to located[next]!! else original.length to edited.length
                val progress = (cut - before.first).toDouble() / (after.first - before.first).coerceAtLeast(1)
                val estimate = before.second + (progress * (after.second - before.second)).roundToInt()
                snapToWordBoundary(edited, estimate).coerceIn(before.second, after.second)
            }
            before = cut to found
            found
        }
    }

    private fun findCut(original: String, edited: String, cut: Int): Int? {
        val wordStart = if (original.getOrNull(cut) == ' ') cut + 1 else cut
        for (shift in PROBE_SHIFTS) {
            val from = wordStart + shift
            if (from < 0 || from + PROBE_CHARS > original.length) continue
            val probe = original.substring(from, from + PROBE_CHARS)
            val position = uniqueIndexOf(edited, probe) ?: continue
            // A phrase that repeats in the original could match the wrong place.
            if (uniqueIndexOf(original, probe) == null) continue
            return snapToWordBoundary(edited, (position - shift).coerceIn(0, edited.length))
        }
        return null
    }

    private fun uniqueIndexOf(text: String, probe: String): Int? {
        val first = text.indexOf(probe)
        return first.takeIf { it >= 0 && text.indexOf(probe, startIndex = it + 1) < 0 }
    }

    /** Moves [cut] to the nearest word boundary, or leaves it for scripts written without spaces. */
    private fun snapToWordBoundary(text: String, cut: Int): Int {
        fun isBoundary(position: Int) = position == 0 || position == text.length ||
            text.getOrNull(position) == ' ' || text.getOrNull(position - 1) == ' '

        for (distance in 0..MAX_SNAP_CHARS) {
            if (isBoundary(cut + distance)) return cut + distance
            if (isBoundary(cut - distance)) return cut - distance
        }
        return if (text[cut].isLowSurrogate()) cut + 1 else cut
    }

    private fun collapseWhitespace(text: String): String = text.trim().replace(WHITESPACE, " ")
}
