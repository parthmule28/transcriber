package com.parthmule.transcriber.service

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.sqrt

data class ActiveRecordingState(
    val recordingId: String,
    val elapsedMillis: Long,
    val isPaused: Boolean,
    val statusNote: String? = null,
    val amplitudes: List<Float> = emptyList(),
    val isLive: Boolean = false,
    val isFinalizing: Boolean = false,
    val liveTranscript: String = "",
    val liveStatus: String? = null,
    val completedSegments: Int = 0,
)

data class FinishedRecording(
    val jobId: String,
    val title: String,
    val audioPath: String,
    val durationSeconds: Double,
    val alreadyTranscribed: Boolean = false,
)

internal fun normalizeAmplitude(maxAmplitude: Int): Float {
    val clamped = maxAmplitude.coerceIn(0, MAX_RECORDER_AMPLITUDE)
    val curved = sqrt(clamped / MAX_RECORDER_AMPLITUDE.toFloat())
    return curved.coerceIn(MIN_BAR_AMPLITUDE, 1f)
}

internal fun appendAmplitude(
    history: List<Float>,
    sample: Float,
    maxBars: Int = MAX_WAVEFORM_BARS,
): List<Float> {
    if (maxBars <= 0) return emptyList()
    val clamped = sample.coerceIn(MIN_BAR_AMPLITUDE, 1f)
    val combined = history + clamped
    return if (combined.size <= maxBars) combined else combined.takeLast(maxBars)
}

internal fun formatDefaultRecordingTitle(epochMillis: Long): String {
    val formatted = SimpleDateFormat("MMM d, h:mm a", Locale.getDefault()).format(Date(epochMillis))
    return "Recording · $formatted"
}

private const val MAX_RECORDER_AMPLITUDE = 32_767
private const val MIN_BAR_AMPLITUDE = 0.06f
private const val MAX_WAVEFORM_BARS = 48
