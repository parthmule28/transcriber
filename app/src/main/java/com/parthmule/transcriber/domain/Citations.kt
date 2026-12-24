package com.parthmule.transcriber.domain

/** A time in the recording mentioned at [range] of an answer. */
internal data class Citation(val range: IntRange, val seconds: Int)

internal object Citations {
    private const val TIME = "(?:\\d{1,2}:[0-5]\\d:[0-5]\\d|\\d{1,2}:[0-5]\\d)"
    private val TIME_PATTERN = Regex(TIME)

    /** Models also cite ranges and lists, such as `[01:00-02:30]` and `[01:00, 02:30]`. */
    private val BRACKETS = Regex("\\[$TIME(?:\\s*[-–—,;]\\s*$TIME)*]")

    /** Finds times like `[12:34]`, leaving out any after the end. A duration of 0 is unknown. */
    fun find(text: String, durationSeconds: Double): List<Citation> =
        BRACKETS.findAll(text).flatMap { brackets ->
            val times = TIME_PATTERN.findAll(text.substring(brackets.range)).toList()
            times.map { time ->
                val start = brackets.range.first + time.range.first
                Citation(
                    range = if (times.size == 1) brackets.range else start until start + time.value.length,
                    seconds = time.value.split(':').fold(0) { total, part -> total * 60 + part.toInt() },
                )
            }
        }.filter { durationSeconds <= 0.0 || it.seconds <= durationSeconds }.toList()
}
