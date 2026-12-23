package com.parthmule.transcriber.service

import com.parthmule.transcriber.audio.ExtractedChunk
import com.parthmule.transcriber.domain.AudioChunk
import com.parthmule.transcriber.network.ChunkTranscriptionResult
import com.parthmule.transcriber.network.KeyStatus
import com.parthmule.transcriber.network.TranscriptionApi
import com.parthmule.transcriber.network.TranscriptionUsage
import com.parthmule.transcriber.storage.InMemoryTranscriptStore
import com.parthmule.transcriber.storage.JobStatus
import java.io.File
import java.nio.file.Files
import java.util.Calendar
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordingStateTest {

    @Test
    fun clearActive_leavesANewerRecordingAlone() {
        val newer = ActiveRecordingState(recordingId = "new", elapsedMillis = 0L, isPaused = false)
        try {
            RecordingServiceState.updateActive(newer)
            RecordingServiceState.clearActive("old")
            assertEquals(newer, RecordingServiceState.activeRecording.value)

            RecordingServiceState.clearActive("new")
            assertNull(RecordingServiceState.activeRecording.value)
        } finally {
            RecordingServiceState.updateActive(null)
        }
    }

    @Test
    fun normalizeAmplitude_clampsAndCurvesSpeechLevels() {
        assertEquals(0.06f, normalizeAmplitude(-100), 0.001f)
        assertEquals(0.06f, normalizeAmplitude(0), 0.001f)
        assertEquals(1.0f, normalizeAmplitude(32_767), 0.001f)
        assertEquals(1.0f, normalizeAmplitude(99_999), 0.001f)

        val quietSpeech = normalizeAmplitude(3_276) // ~10% linear -> ~31.6% curved
        assertTrue(quietSpeech > 0.25f && quietSpeech < 0.4f)
    }

    @Test
    fun appendAmplitude_capsHistoryToMaxBars() {
        var history = emptyList<Float>()
        repeat(60) { i ->
            history = appendAmplitude(history, (i + 1) / 60f, maxBars = 48)
        }
        assertEquals(48, history.size)
        assertEquals(1.0f, history.last(), 0.001f)
    }

    @Test
    fun formatDefaultRecordingTitle_includesPrefixAndReadableDate() {
        val cal = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 23, 10, 55, 0)
        }
        val title = formatDefaultRecordingTitle(cal.timeInMillis)
        assertTrue(title.startsWith("Recording · "))
        assertTrue(title.contains("23"))
    }

    @Test
    fun completingInAppRecording_keepsSourceAudioForPlayback() = runTest {
        val tempRoot = Files.createTempDirectory("coord_keep_rec_").toFile()
        val recordingsDir = File(tempRoot, "recordings").apply { mkdirs() }
        val recordedAudio = File(recordingsDir, "rec-1.m4a").apply { writeText("audio") }
        try {
            val store = InMemoryTranscriptStore()
            val preparer = object : AudioSourcePreparer {
                override fun probeDurationSeconds(audioFile: File): Double = 60.0
                override fun extractChunk(audioFile: File, chunk: AudioChunk, outputDir: File): ExtractedChunk {
                    outputDir.mkdirs()
                    val out = File(outputDir, "chunk_${chunk.index}.m4a").apply { writeBytes(byteArrayOf(1)) }
                    return ExtractedChunk(chunk.index, out, "audio/mp4")
                }
            }
            val api = object : TranscriptionApi {
                override suspend fun checkKey(apiKey: String): KeyStatus = KeyStatus("k", 5.0, 0.0, true)
                override suspend fun listAvailableModels(apiKey: String): List<String> = emptyList()
                override suspend fun transcribeChunk(
                    apiKey: String,
                    audioFile: File,
                    mimeType: String,
                    model: String,
                    language: String?,
                ): ChunkTranscriptionResult =
                    ChunkTranscriptionResult("Saved recording transcript.", TranscriptionUsage(60.0, 0.001), "g0")
            }

            val coordinator = TranscriptionCoordinator(
                store = store,
                api = api,
                audioPreparer = preparer,
                tempRootDir = File(tempRoot, "chunks"),
                delayFn = {},
            )

            val result = coordinator.runJob(
                jobId = "rec-1",
                title = "Recording · Dec 23",
                audioFile = recordedAudio,
                apiKey = "sk-or-v1-test",
                modelId = "openai/whisper-large-v3-turbo",
            )

            assertEquals(JobStatus.COMPLETED.name, result.status)
            assertEquals(recordedAudio.absolutePath, result.cachedAudioPath)
            assertTrue(recordedAudio.exists())
        } finally {
            tempRoot.deleteRecursively()
        }
    }
}
