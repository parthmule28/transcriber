package com.parthmule.transcriber.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.StatFs
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.parthmule.transcriber.MainActivity
import com.parthmule.transcriber.audio.AudioChunkExtractor
import com.parthmule.transcriber.audio.LiveSegment
import com.parthmule.transcriber.audio.LiveSegmenter
import com.parthmule.transcriber.audio.PcmResampler
import com.parthmule.transcriber.audio.WavWriter
import com.parthmule.transcriber.audio.readMicrophone
import com.parthmule.transcriber.data.AndroidKeystoreCipher
import com.parthmule.transcriber.data.ApiKeyStore
import com.parthmule.transcriber.data.SharedPreferencesKeyValueStore
import com.parthmule.transcriber.domain.AudioChunk
import com.parthmule.transcriber.domain.ChunkSegmentsInput
import com.parthmule.transcriber.domain.TranscriptAssembler
import com.parthmule.transcriber.network.OpenRouterClient
import com.parthmule.transcriber.network.OpenRouterException
import com.parthmule.transcriber.storage.JobStatus
import com.parthmule.transcriber.storage.RoomTranscriptStore
import com.parthmule.transcriber.storage.TranscriptDatabase
import com.parthmule.transcriber.storage.TranscriptEntity
import com.parthmule.transcriber.ui.formatDuration
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.ceil
import kotlin.math.min
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

object RecordingServiceState {
    private val _activeRecording = MutableStateFlow<ActiveRecordingState?>(null)
    val activeRecording: StateFlow<ActiveRecordingState?> = _activeRecording.asStateFlow()

    private val _lastFinishedRecording = MutableStateFlow<FinishedRecording?>(null)
    val lastFinishedRecording: StateFlow<FinishedRecording?> = _lastFinishedRecording.asStateFlow()

    private val _recordingError = MutableStateFlow<String?>(null)
    val recordingError: StateFlow<String?> = _recordingError.asStateFlow()

    internal fun updateActive(state: ActiveRecordingState?) {
        _activeRecording.value = state
    }

    internal fun clearActive(recordingId: String) {
        _activeRecording.update { it?.takeUnless { active -> active.recordingId == recordingId } }
    }

    internal fun setFinished(finished: FinishedRecording) {
        _lastFinishedRecording.value = finished
    }

    fun consumeFinishedRecording() {
        _lastFinishedRecording.value = null
    }

    internal fun setError(message: String) {
        _recordingError.value = message
    }

    fun clearError() {
        _recordingError.value = null
    }
}

/**
 * Foreground microphone recording service supporting two modes:
 * - Standard (`ACTION_START`): compact mono 64 kbps AAC `.m4a` via `MediaRecorder`.
 * - Live (`ACTION_START_LIVE`): 16 kHz mono PCM16 `.wav` via `AudioRecord` + silence-aware
 *   near-live segment uploads through OpenRouter ZDR with full local audio backup.
 */
class RecordingService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // Standard MediaRecorder state
    private var mediaRecorder: MediaRecorder? = null
    private var outputFile: File? = null
    @Volatile private var recordingId: String? = null
    private var startedAtWallMillis: Long = 0L
    private var accumulatedMillis: Long = 0L
    private var segmentStartElapsed: Long = 0L
    @Volatile private var isPaused: Boolean = false
    private var statusNote: String? = null
    private var amplitudes: List<Float> = emptyList()
    private var tickerJob: Job? = null

    // Live AudioRecord state
    private var isLiveMode: Boolean = false
    @Volatile private var isFinalizingLive: Boolean = false
    private val liveCaptureRunning = AtomicBoolean(false)
    private val liveDiscardRequested = AtomicBoolean(false)
    private var liveCaptureJob: Job? = null
    private var liveUploadJob: Job? = null
    private var liveStopJob: Job? = null
    private var liveTitle: String = ""
    private var liveModelId: String = ""
    @Volatile private var liveTranscript: String = ""
    @Volatile private var liveStatus: String? = null
    private val liveCompletedSegments = AtomicInteger(0)
    private var liveTempDir: File? = null

    private var latestStartId: Int = 0
    private var wakeLock: PowerManager.WakeLock? = null
    private var audioFocusRequest: AudioFocusRequest? = null

    private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { change ->
        if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
            pauseRecording(note = "Paused (audio interrupted)")
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        when (intent?.action) {
            ACTION_START -> startStandardRecording()
            ACTION_START_LIVE -> startLiveRecording()
            ACTION_PAUSE -> pauseRecording(note = null)
            ACTION_RESUME -> resumeRecording()
            ACTION_STOP -> if (isLiveMode) stopAndSaveLiveRecording() else stopAndSaveRecording()
            ACTION_DISCARD -> if (isLiveMode) discardLiveRecording() else discardRecording()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        if (mediaRecorder != null) stopAndSaveRecording()
        // Not a discard: the cancelled capture job still saves what was recorded.
        liveCaptureRunning.set(false)
        liveUploadJob?.cancel()
        liveCaptureJob?.cancel()
        cleanupRecorder(deleteFile = false)
        tickerJob?.cancel()
        RecordingServiceState.updateActive(null)
        releaseWakeLock()
        abandonAudioFocus()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun startStandardRecording() {
        if (mediaRecorder != null || isLiveMode) return

        val initialNotification = buildNotification(elapsedMillis = 0L, paused = false, live = false)
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            initialNotification,
            microphoneServiceType(),
        )

        if (!hasEnoughStorage()) {
            RecordingServiceState.setError("Not enough storage space to start recording.")
            stopForegroundAndSelf()
            return
        }

        val id = UUID.randomUUID().toString()
        val recordingsDir = File(filesDir, "recordings").apply { mkdirs() }
        val targetFile = File(recordingsDir, "$id.m4a")

        val recorder = createMediaRecorder()
        try {
            recorder.apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setAudioChannels(1)
                setAudioSamplingRate(SAMPLE_RATE_HZ)
                setAudioEncodingBitRate(BIT_RATE_BPS)
                setOutputFile(targetFile.absolutePath)
                prepare()
                start()
            }
        } catch (_: Exception) {
            runCatching { recorder.release() }
            targetFile.delete()
            RecordingServiceState.setError("Could not start microphone recording.")
            stopForegroundAndSelf()
            return
        }

        requestAudioFocus()
        acquireWakeLock()

        isLiveMode = false
        mediaRecorder = recorder
        outputFile = targetFile
        recordingId = id
        startedAtWallMillis = System.currentTimeMillis()
        accumulatedMillis = 0L
        segmentStartElapsed = SystemClock.elapsedRealtime()
        isPaused = false
        statusNote = null
        amplitudes = emptyList()

        publishActiveStateAndNotification(updateNotif = false)
        startTicker()
    }

    @SuppressLint("MissingPermission")
    private fun startLiveRecording() {
        if (mediaRecorder != null || isLiveMode) return

        val initialNotification = buildNotification(elapsedMillis = 0L, paused = false, live = true)
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            initialNotification,
            microphoneServiceType(),
        )

        if (!hasEnoughStorage()) {
            RecordingServiceState.setError("Not enough storage space to start live transcription.")
            stopForegroundAndSelf()
            return
        }

        isLiveMode = true
        isFinalizingLive = false
        liveDiscardRequested.set(false)
        liveCaptureRunning.set(true)
        liveCompletedSegments.set(0)
        liveTranscript = ""
        liveStatus = "Starting microphone…"
        startedAtWallMillis = System.currentTimeMillis()
        accumulatedMillis = 0L
        segmentStartElapsed = SystemClock.elapsedRealtime()
        isPaused = false
        statusNote = null
        amplitudes = emptyList()

        val id = UUID.randomUUID().toString()
        val title = formatDefaultRecordingTitle(startedAtWallMillis)
        val recordingsDir = File(filesDir, "recordings").apply { mkdirs() }
        val fullWavFile = File(recordingsDir, "$id.wav")
        val segDir = File(cacheDir, "live_segments/$id").apply { mkdirs() }

        recordingId = id
        outputFile = fullWavFile
        liveTitle = title
        liveTempDir = segDir

        publishActiveStateAndNotification(updateNotif = true)

        liveCaptureJob = serviceScope.launch {
            val apiKeyStore = ApiKeyStore(
                prefs = SharedPreferencesKeyValueStore(this@RecordingService),
                cipher = AndroidKeystoreCipher(),
            )
            val apiKey = apiKeyStore.loadKey()
            val modelId = apiKeyStore.selectedModelId()
            val language = apiKeyStore.selectedLanguageCode()
            if (apiKey == null) {
                RecordingServiceState.setError("Add an OpenRouter API key in Settings before starting live transcription.")
                segDir.deleteRecursively()
                endLiveSession(id)
                return@launch
            }
            liveModelId = modelId

            val minBuf = AudioRecord.getMinBufferSize(
                PcmResampler.TARGET_SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
            if (minBuf <= 0) {
                RecordingServiceState.setError("Microphone does not support 16 kHz recording.")
                segDir.deleteRecursively()
                endLiveSession(id)
                return@launch
            }

            val bufferSize = maxOf(minBuf * 2, LIVE_READ_SAMPLES * 2 * 4)
            val audioRecord = try {
                AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    PcmResampler.TARGET_SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferSize,
                )
            } catch (_: SecurityException) {
                RecordingServiceState.setError("Microphone permission is required for live transcription.")
                segDir.deleteRecursively()
                endLiveSession(id)
                return@launch
            } catch (_: Exception) {
                RecordingServiceState.setError("Could not initialize microphone.")
                segDir.deleteRecursively()
                endLiveSession(id)
                return@launch
            }

            if (audioRecord.state != AudioRecord.STATE_INITIALIZED) {
                runCatching { audioRecord.release() }
                RecordingServiceState.setError("Could not initialize microphone.")
                segDir.deleteRecursively()
                endLiveSession(id)
                return@launch
            }

            val store = RoomTranscriptStore(
                TranscriptDatabase.getInstance(this@RecordingService).transcriptDao(),
            )
            val session = TranscriptEntity(
                id = id,
                title = title,
                cachedAudioPath = fullWavFile.absolutePath,
                durationSeconds = 0.0,
                modelId = modelId,
                status = JobStatus.RUNNING.name,
                completedChunks = 0,
                totalChunks = 0,
                transcriptText = "",
                totalCost = null,
                errorMessage = null,
                createdAtMillis = startedAtWallMillis,
                updatedAtMillis = startedAtWallMillis,
            )
            store.upsertTranscript(session)

            requestAudioFocus()
            acquireWakeLock()

            val uploadChannel = Channel<Pair<AudioChunk, File>>(Channel.UNLIMITED)
            val completedTexts = ConcurrentHashMap<Int, String>()
            val completedParts = ConcurrentHashMap<Int, ChunkSegmentsInput>()
            val completedCosts = ConcurrentHashMap<Int, Double?>()
            val missingCost = AtomicBoolean(false)
            // Speakers would be numbered from scratch in every short segment.
            val api = OpenRouterClient(labelSpeakers = false)
            var fatalAuthError: String? = null

            liveUploadJob = serviceScope.launch {
                for ((segment, segFile) in uploadChannel) {
                    val segIndex = segment.index
                    if (liveDiscardRequested.get()) {
                        segFile.delete()
                        continue
                    }
                    try {
                        liveStatus = "Transcribing segment ${segIndex + 1}…"
                        publishActiveStateAndNotification(updateNotif = false)

                        var attempt = 0
                        var success = false
                        while (!success && !liveDiscardRequested.get()) {
                            try {
                                val result = api.transcribeChunk(
                                    apiKey = apiKey,
                                    audioFile = segFile,
                                    mimeType = "audio/wav",
                                    model = modelId,
                                    language = language,
                                )
                                completedTexts[segIndex] = result.text
                                completedParts[segIndex] = ChunkSegmentsInput(segment, result.text, result.segments)
                                val cost = result.usage?.cost
                                if (cost == null) {
                                    missingCost.set(true)
                                } else {
                                    completedCosts[segIndex] = cost
                                }
                                val assembled = TranscriptAssembler.assemble(completedTexts)
                                liveTranscript = assembled
                                val doneCount = completedTexts.size
                                liveCompletedSegments.set(doneCount)
                                liveStatus = if (isFinalizingLive) {
                                    "Finalizing transcript…"
                                } else {
                                    "$doneCount segment${if (doneCount == 1) "" else "s"} transcribed"
                                }
                                store.upsertTranscript(
                                    TranscriptEntity(
                                        id = id,
                                        title = title,
                                        cachedAudioPath = fullWavFile.absolutePath,
                                        durationSeconds = currentElapsedMillis() / 1000.0,
                                        modelId = modelId,
                                        status = JobStatus.RUNNING.name,
                                        completedChunks = doneCount,
                                        totalChunks = doneCount,
                                        transcriptText = assembled,
                                        totalCost = null,
                                        errorMessage = null,
                                        createdAtMillis = startedAtWallMillis,
                                        updatedAtMillis = System.currentTimeMillis(),
                                    ),
                                )
                                // After the row: a kill in between must not leave a segment that looks like a full part.
                                store.saveChunk(id, segIndex, result.text, cost)
                                store.replaceSegments(
                                    id,
                                    TranscriptAssembler.assembleSegments(completedParts.values.toList()),
                                )
                                publishActiveStateAndNotification(updateNotif = true)
                                success = true
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (error: OpenRouterException) {
                                val retryable = error is OpenRouterException.InFlightBudget ||
                                    error is OpenRouterException.RateLimited
                                if (retryable && attempt < LIVE_MAX_RETRIES) {
                                    val waitMs = error.retryAfterSeconds
                                        ?.let { ceil(it * 1000.0).toLong() }
                                        ?: (2_000L * (attempt + 1))
                                    attempt += 1
                                    delay(min(waitMs.coerceAtLeast(500L), 5_000L))
                                } else {
                                    if (error is OpenRouterException.InvalidKey ||
                                        error is OpenRouterException.Forbidden ||
                                        error is OpenRouterException.InsufficientCredits
                                    ) {
                                        fatalAuthError = error.userMessage
                                        // The reason is shown with the saved recording.
                                        liveStatus = "Live transcript stopped — audio still recording safely"
                                    } else {
                                        liveStatus = "Offline — audio still recording safely"
                                    }
                                    publishActiveStateAndNotification(updateNotif = false)
                                    break
                                }
                            } catch (_: Exception) {
                                // A failed checkpoint, such as a full disk. The final save tries again.
                                liveStatus = "Could not save progress — still recording"
                                publishActiveStateAndNotification(updateNotif = false)
                                break
                            }
                        }
                    } finally {
                        segFile.delete()
                    }
                }
            }

            val segmenter = LiveSegmenter()
            var nextSegmentIndex = 0
            val readBuffer = ShortArray(LIVE_READ_SAMPLES)
            var wavWriter: WavWriter? = null
            var tickCount = 0

            try {
                wavWriter = WavWriter(fullWavFile, sampleRate = PcmResampler.TARGET_SAMPLE_RATE, channels = 1)
                audioRecord.startRecording()
                liveStatus = "Listening…"
                publishActiveStateAndNotification(updateNotif = true)

                val microphoneOk = readMicrophone(
                    keepGoing = { isActive && liveCaptureRunning.get() && !liveDiscardRequested.get() },
                    read = { audioRecord.read(readBuffer, 0, readBuffer.size) },
                ) { read ->
                    if (isPaused) return@readMicrophone

                    wavWriter.writeSamples(readBuffer, read)
                    val peak = LiveSegmenter.computePeakAmplitude(readBuffer, read)
                    amplitudes = appendAmplitude(amplitudes, normalizeAmplitude(peak))

                    val emittedSegments = segmenter.feed(readBuffer, read)
                    for (segment in emittedSegments) {
                        val segIdx = nextSegmentIndex++
                        val segFile = File(segDir, "seg_${segIdx.toString().padStart(4, '0')}.wav")
                        WavWriter(segFile, sampleRate = PcmResampler.TARGET_SAMPLE_RATE, channels = 1).use {
                            it.writeSamples(segment.samples)
                        }
                        uploadChannel.send(segment.toAudioChunk(segIdx) to segFile)
                    }

                    publishActiveStateAndNotification(updateNotif = tickCount % 10 == 0)
                    tickCount += 1
                }
                if (!microphoneOk) {
                    RecordingServiceState.setError(
                        "The microphone stopped working. Anything recorded before that is saved.",
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                RecordingServiceState.setError("Live recording stopped unexpectedly.")
            } finally {
                runCatching { audioRecord.stop() }
                runCatching { audioRecord.release() }
                runCatching { wavWriter?.close() }
                if (!liveDiscardRequested.get()) {
                    val tail = segmenter.flushRemaining()
                    if (tail != null) {
                        val segIdx = nextSegmentIndex++
                        val segFile = File(segDir, "seg_${segIdx.toString().padStart(4, '0')}.wav")
                        runCatching {
                            WavWriter(segFile, sampleRate = PcmResampler.TARGET_SAMPLE_RATE, channels = 1).use {
                                it.writeSamples(tail.samples)
                            }
                            uploadChannel.send(tail.toAudioChunk(segIdx) to segFile)
                        }
                    }
                }
                uploadChannel.close()
                val finished = try {
                    finishLiveRecording(
                        store = store,
                        session = session,
                        audioFile = fullWavFile,
                        segmentDir = segDir,
                        uploads = liveUploadJob,
                        isDiscarded = liveDiscardRequested::get,
                        results = {
                            LiveSegmentResults(
                                texts = completedTexts,
                                totalSegments = nextSegmentIndex,
                                totalCost = if (missingCost.get()) null else completedCosts.values.filterNotNull().sum(),
                                fatalError = fatalAuthError,
                                segments = TranscriptAssembler.assembleSegments(completedParts.values.toList()),
                            )
                        },
                        probeDurationSeconds = {
                            runCatching {
                                AudioChunkExtractor(this@RecordingService)
                                    .probeDurationSeconds(Uri.fromFile(fullWavFile))
                            }.getOrElse {
                                (currentElapsedMillis() / 1000.0).coerceAtLeast(0.1)
                            }
                        },
                    )
                } catch (_: Exception) {
                    // The row is still RUNNING, so the next app start recovers it.
                    RecordingServiceState.setError(
                        "Could not finish saving this recording. Its audio is kept; restart the app to recover it.",
                    )
                    null
                }
                if (finished != null) RecordingServiceState.setFinished(finished)
                releaseWakeLock()
                abandonAudioFocus()
                endLiveSession(id)
            }
        }
    }

    private fun pauseRecording(note: String?) {
        if (isPaused || isFinalizingLive) return
        if (isLiveMode) {
            accumulatedMillis += (SystemClock.elapsedRealtime() - segmentStartElapsed).coerceAtLeast(0L)
            isPaused = true
            statusNote = note
            publishActiveStateAndNotification(updateNotif = true)
            return
        }

        val recorder = mediaRecorder ?: return
        val pausedOk = runCatching { recorder.pause() }.isSuccess
        if (!pausedOk) return

        accumulatedMillis += (SystemClock.elapsedRealtime() - segmentStartElapsed).coerceAtLeast(0L)
        isPaused = true
        statusNote = note
        publishActiveStateAndNotification(updateNotif = true)
    }

    private fun resumeRecording() {
        if (!isPaused || isFinalizingLive) return
        requestAudioFocus()
        if (isLiveMode) {
            segmentStartElapsed = SystemClock.elapsedRealtime()
            isPaused = false
            statusNote = null
            publishActiveStateAndNotification(updateNotif = true)
            return
        }

        val recorder = mediaRecorder ?: return
        val resumedOk = runCatching { recorder.resume() }.isSuccess
        if (!resumedOk) return

        segmentStartElapsed = SystemClock.elapsedRealtime()
        isPaused = false
        statusNote = null
        publishActiveStateAndNotification(updateNotif = true)
    }

    private fun stopAndSaveLiveRecording() {
        if (isFinalizingLive) return
        isFinalizingLive = true
        liveStatus = "Finalizing transcript…"
        publishActiveStateAndNotification(updateNotif = true)
        liveCaptureRunning.set(false)
        liveStopJob?.cancel()
    }

    private fun discardLiveRecording() {
        liveDiscardRequested.set(true)
        liveCaptureRunning.set(false)
        // The capture job sees the flag and cleans up. Cancelling it during startup would skip that.
        liveUploadJob?.cancel()
        RecordingServiceState.updateActive(null)
    }

    private fun stopAndSaveRecording() {
        val recorder = mediaRecorder
        val file = outputFile
        val id = recordingId
        if (recorder == null || file == null || id == null) {
            stopForegroundAndSelf()
            return
        }

        tickerJob?.cancel()
        val finalElapsedMillis = currentElapsedMillis()
        val wallMillis = startedAtWallMillis

        val stoppedCleanly = runCatching { recorder.stop() }.isSuccess
        runCatching { recorder.release() }
        mediaRecorder = null
        outputFile = null
        recordingId = null
        releaseWakeLock()
        abandonAudioFocus()
        RecordingServiceState.updateActive(null)

        // Outlives this service, which Android may be destroying right now.
        val appContext = applicationContext
        saveScope.launch {
            try {
                val finished = saveStandardRecording(
                    store = RoomTranscriptStore(TranscriptDatabase.getInstance(appContext).transcriptDao()),
                    id = id,
                    title = formatDefaultRecordingTitle(wallMillis),
                    modelId = ApiKeyStore(
                        prefs = SharedPreferencesKeyValueStore(appContext),
                        cipher = AndroidKeystoreCipher(),
                    ).selectedModelId(),
                    audioFile = file,
                    stoppedCleanly = stoppedCleanly,
                    probeDurationSeconds = {
                        runCatching {
                            AudioChunkExtractor(appContext).probeDurationSeconds(Uri.fromFile(file))
                        }.getOrElse {
                            (finalElapsedMillis / 1000.0).coerceAtLeast(0.1)
                        }
                    },
                )
                if (finished != null) {
                    RecordingServiceState.setFinished(finished)
                } else {
                    RecordingServiceState.setError("Recording was too short to save.")
                }
            } catch (_: Exception) {
                RecordingServiceState.setError(
                    "Could not save the recording. Its audio is kept; restart the app to recover it.",
                )
            } finally {
                stopIfIdle()
            }
        }
    }

    private fun discardRecording() {
        tickerJob?.cancel()
        cleanupRecorder(deleteFile = true)
        RecordingServiceState.updateActive(null)
        releaseWakeLock()
        abandonAudioFocus()
        stopForegroundAndSelf()
    }

    /** Runs on the main thread, where recordings start, so a new one never sees a half-reset state. */
    private fun endLiveSession(id: String) {
        saveScope.launch(Dispatchers.Main) {
            // Cleared by onDestroy. A new service may be recording by now, so leave its state alone.
            if (recordingId == id) {
                resetLiveState()
                stopForegroundAndSelf()
            } else {
                // The last update may have landed after onDestroy removed these.
                RecordingServiceState.clearActive(id)
                getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
            }
        }
    }

    private fun resetLiveState() {
        isLiveMode = false
        isFinalizingLive = false
        liveCaptureRunning.set(false)
        liveDiscardRequested.set(false)
        recordingId = null
        outputFile = null
        liveTempDir = null
        RecordingServiceState.updateActive(null)
    }

    private fun startTicker() {
        tickerJob?.cancel()
        tickerJob = serviceScope.launch {
            var tickCount = 0
            while (isActive && mediaRecorder != null) {
                if (!isPaused) {
                    val rawAmp = runCatching { mediaRecorder?.maxAmplitude ?: 0 }.getOrDefault(0)
                    amplitudes = appendAmplitude(amplitudes, normalizeAmplitude(rawAmp))
                    publishActiveStateAndNotification(updateNotif = tickCount % 10 == 0)
                }
                tickCount += 1
                delay(TICK_INTERVAL_MILLIS)
            }
        }
    }

    private fun publishActiveStateAndNotification(updateNotif: Boolean) {
        val id = recordingId ?: return
        val elapsed = currentElapsedMillis()
        RecordingServiceState.updateActive(
            ActiveRecordingState(
                recordingId = id,
                elapsedMillis = elapsed,
                isPaused = isPaused,
                statusNote = statusNote,
                amplitudes = amplitudes,
                isLive = isLiveMode,
                isFinalizing = isFinalizingLive,
                liveTranscript = liveTranscript,
                liveStatus = liveStatus,
                completedSegments = liveCompletedSegments.get(),
            ),
        )
        if (updateNotif) {
            val manager = getSystemService(NotificationManager::class.java)
            manager.notify(NOTIFICATION_ID, buildNotification(elapsed, isPaused, isLiveMode))
        }
    }

    private fun currentElapsedMillis(): Long {
        return if (isPaused || isFinalizingLive) {
            accumulatedMillis
        } else {
            accumulatedMillis + (SystemClock.elapsedRealtime() - segmentStartElapsed).coerceAtLeast(0L)
        }
    }

    private fun hasEnoughStorage(): Boolean {
        val availableBytes = runCatching { StatFs(filesDir.absolutePath).availableBytes }.getOrDefault(0L)
        return availableBytes >= MIN_FREE_BYTES
    }

    private fun createMediaRecorder(): MediaRecorder {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            MediaRecorder(this)
        } else {
            @Suppress("DEPRECATION")
            MediaRecorder()
        }
    }

    private fun cleanupRecorder(deleteFile: Boolean) {
        val recorder = mediaRecorder
        mediaRecorder = null
        if (recorder != null) {
            runCatching { recorder.stop() }
            runCatching { recorder.release() }
        }
        val file = outputFile
        outputFile = null
        recordingId = null
        if (deleteFile) {
            file?.delete()
        }
    }

    private fun requestAudioFocus() {
        val audioManager = getSystemService(AudioManager::class.java)
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setOnAudioFocusChangeListener(audioFocusListener)
            .build()
        audioFocusRequest = request
        runCatching { audioManager.requestAudioFocus(request) }
    }

    private fun abandonAudioFocus() {
        val request = audioFocusRequest ?: return
        audioFocusRequest = null
        val audioManager = getSystemService(AudioManager::class.java)
        runCatching { audioManager.abandonAudioFocusRequest(request) }
    }

    private fun acquireWakeLock() {
        wakeLock = runCatching {
            val pm = getSystemService(PowerManager::class.java)
            pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "transcriber:record").apply {
                acquire(MAX_WAKELOCK_MILLIS)
            }
        }.getOrNull()
    }

    private fun releaseWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
        wakeLock = null
    }

    private fun buildNotification(elapsedMillis: Long, paused: Boolean, live: Boolean): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val toggleActionIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, RecordingService::class.java).apply {
                action = if (paused) ACTION_RESUME else ACTION_PAUSE
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stopActionIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, RecordingService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val label = when {
            isFinalizingLive -> "Finalizing"
            paused -> "Paused"
            live -> "Live"
            else -> "Recording"
        }
        val elapsedText = formatDuration(elapsedMillis / 1000.0)
        val text = if (live && !liveStatus.isNullOrBlank()) {
            liveStatus
        } else {
            statusNote ?: "Tap to return to Transcriber"
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("$label · $elapsedText")
            .setContentText(text)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(0, if (paused) "Resume" else "Pause", toggleActionIntent)
            .addAction(0, "Stop", stopActionIntent)
            .build()
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Audio recording",
            NotificationManager.IMPORTANCE_LOW,
        )
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun microphoneServiceType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        } else {
            0
        }

    /** For background work that has ended. Checks on the main thread, where recordings start. */
    private fun stopIfIdle() {
        saveScope.launch(Dispatchers.Main) {
            if (recordingId == null && !isLiveMode) stopForegroundAndSelf()
        }
    }

    private fun stopForegroundAndSelf() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        // With the ID, a start that is still on its way keeps the service alive.
        stopSelf(latestStartId)
    }

    companion object {
        const val ACTION_START = "com.parthmule.transcriber.recording.START"
        const val ACTION_START_LIVE = "com.parthmule.transcriber.recording.START_LIVE"
        const val ACTION_PAUSE = "com.parthmule.transcriber.recording.PAUSE"
        const val ACTION_RESUME = "com.parthmule.transcriber.recording.RESUME"
        const val ACTION_STOP = "com.parthmule.transcriber.recording.STOP"
        const val ACTION_DISCARD = "com.parthmule.transcriber.recording.DISCARD"

        private val saveScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        private const val CHANNEL_ID = "recording_progress"
        private const val NOTIFICATION_ID = 1002
        private const val SAMPLE_RATE_HZ = 44_100
        private const val BIT_RATE_BPS = 64_000
        private const val LIVE_READ_SAMPLES = 1_600 // 100ms at 16 kHz
        private const val LIVE_MAX_RETRIES = 2
        private const val TICK_INTERVAL_MILLIS = 100L
        private const val MIN_FREE_BYTES = 50L * 1024L * 1024L
        private const val MAX_WAKELOCK_MILLIS = 4L * 60L * 60L * 1000L

        fun start(context: Context) {
            ContextCompat.startForegroundService(
                context,
                Intent(context, RecordingService::class.java).apply { action = ACTION_START },
            )
        }

        fun startLive(context: Context) {
            ContextCompat.startForegroundService(
                context,
                Intent(context, RecordingService::class.java).apply { action = ACTION_START_LIVE },
            )
        }

        fun pause(context: Context) {
            context.startService(
                Intent(context, RecordingService::class.java).apply { action = ACTION_PAUSE },
            )
        }

        fun resume(context: Context) {
            context.startService(
                Intent(context, RecordingService::class.java).apply { action = ACTION_RESUME },
            )
        }

        fun stop(context: Context) {
            context.startService(
                Intent(context, RecordingService::class.java).apply { action = ACTION_STOP },
            )
        }

        fun discard(context: Context) {
            context.startService(
                Intent(context, RecordingService::class.java).apply { action = ACTION_DISCARD },
            )
        }
    }
}

private fun LiveSegment.toAudioChunk(index: Int) = AudioChunk(
    index = index,
    startSeconds = startSample / PcmResampler.TARGET_SAMPLE_RATE.toDouble(),
    durationSeconds = samples.size / PcmResampler.TARGET_SAMPLE_RATE.toDouble(),
)
