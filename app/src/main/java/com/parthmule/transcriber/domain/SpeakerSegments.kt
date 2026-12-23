package com.parthmule.transcriber.domain

/** One timed piece of speech. [speakerId] is a label such as "0", unique only within a part. */
data class TranscriptSegmentData(
    val startSeconds: Double,
    val endSeconds: Double,
    val text: String,
    val speakerId: String? = null,
)

internal data class TimedWord(
    val startSeconds: Double,
    val endSeconds: Double,
    val text: String,
    val speakerId: String?,
)

/** Works out who said each segment. Providers may label segments, words or both, or send only words. */
internal object SpeakerSegments {
    private const val MIN_SENTENCE_SECONDS = 5.0
    private val SENTENCE_ENDINGS = setOf('.', '!', '?', '。', '！', '？', '।')

    /** Splits [segments] of [text] wherever the speaker of the [words] changes. */
    fun build(
        text: String,
        words: List<TimedWord>,
        segments: List<TranscriptSegmentData>,
    ): List<TranscriptSegmentData> {
        val isLabelled = segments.isNotEmpty() && segments.all { it.speakerId != null }
        val addsNothing = segments.isNotEmpty() && words.all { it.speakerId == null }
        if (words.isEmpty() || isLabelled || addsNothing) return segments

        // The words come without the spaces and some of the punctuation of the text.
        val cuts = TextAligner.cuts(text, words.map { it.text })
        val result = mutableListOf<TranscriptSegmentData>()
        var first = 0
        var speaker = words.first().speakerId
        var nextSegment = 1

        fun finish(end: Int) {
            val spoken = text.substring(cuts[first], cuts[end]).trim()
            if (spoken.isNotEmpty()) {
                result += TranscriptSegmentData(words[first].startSeconds, words[end - 1].endSeconds, spoken, speaker)
            }
            first = end
        }

        for (i in 1 until words.size) {
            val word = words[i]
            val speakerChanges = word.speakerId != null && speaker != null && word.speakerId != speaker
            val middle = (word.startSeconds + word.endSeconds) / 2
            val segmentBefore = nextSegment
            while (nextSegment < segments.size && middle >= segments[nextSegment].startSeconds) nextSegment++
            val segmentStarts = nextSegment > segmentBefore
            val sentenceEnds = segments.isEmpty() && words[i - 1].text.trim().lastOrNull() in SENTENCE_ENDINGS &&
                words[i - 1].endSeconds - words[first].startSeconds >= MIN_SENTENCE_SECONDS
            if (speakerChanges || segmentStarts || sentenceEnds) finish(i)
            speaker = word.speakerId ?: speaker
        }
        finish(words.size)
        return result
    }
}
