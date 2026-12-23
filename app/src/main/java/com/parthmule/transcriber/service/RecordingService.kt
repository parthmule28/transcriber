package com.parthmule.transcriber.service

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
import android.media.AudioManager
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
import com.parthmule.transcriber.data.AndroidKeystoreCipher
import com.parthmule.transcriber.data.ApiKeyStore
import com.parthmule.transcriber.data.SharedPreferencesKeyValueStore
import com.parthmule.transcriber.storage.JobStatus
import com.parthmule.transcriber.storage.RoomTranscriptStore
import com.parthmule.transcriber.storage.TranscriptDatabase
import com.parthmule.transcriber.storage.TranscriptEntity
import com.parthmule.transcriber.ui.formatDuration
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
 * Foreground microphone recording service writing mono 64 kbps AAC `.m4a` files
 * into `filesDir/recordings/`. Handles AudioFocus interruptions cleanly by auto-pausing.
 */
class RecordingService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var mediaRecorder: MediaRecorder? = null
    private var outputFile: File? = null
    private var recordingId: String? = null
    private var startedAtWallMillis: Long = 0L
    private var accumulatedMillis: Long = 0L
    private var segmentStartElapsed: Long = 0L
    private var isPaused: Boolean = false
    private var statusNote: String? = null
    private var amplitudes: List<Float> = emptyList()
    private var tickerJob: Job? = null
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
        when (intent?.action) {
            ACTION_START -> startRecording()
            ACTION_PAUSE -> pauseRecording(note = null)
            ACTION_RESUME -> resumeRecording()
            ACTION_STOP -> stopAndSaveRecording()
            ACTION_DISCARD -> discardRecording()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        cleanupRecorder(deleteFile = false)
        tickerJob?.cancel()
        RecordingServiceState.updateActive(null)
        releaseWakeLock()
        abandonAudioFocus()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun startRecording() {
        if (mediaRecorder != null) return

        val initialNotification = buildNotification(elapsedMillis = 0L, paused = false)
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            initialNotification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
        )

        val availableBytes = runCatching { StatFs(filesDir.absolutePath).availableBytes }.getOrDefault(0L)
        if (availableBytes < MIN_FREE_BYTES) {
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

        mediaRecorder = recorder
        outputFile = targetFile
        recordingId = id
        startedAtWallMillis = System.currentTimeMillis()
        accumulatedMillis = 0L
        segmentStartElapsed = SystemClock.elapsedRealtime()
        isPaused = false
        statusNote = null
        amplitudes = emptyList()

        RecordingServiceState.updateActive(
            ActiveRecordingState(
                recordingId = id,
                elapsedMillis = 0L,
                isPaused = false,
                statusNote = null,
                amplitudes = emptyList(),
            ),
        )

        startTicker()
    }

    private fun pauseRecording(note: String?) {
        val recorder = mediaRecorder ?: return
        if (isPaused) return
        val pausedOk = runCatching { recorder.pause() }.isSuccess
        if (!pausedOk) return

        accumulatedMillis += (SystemClock.elapsedRealtime() - segmentStartElapsed).coerceAtLeast(0L)
        isPaused = true
        statusNote = note
        publishActiveStateAndNotification(updateNotif = true)
    }

    private fun resumeRecording() {
        val recorder = mediaRecorder ?: return
        if (!isPaused) return
        requestAudioFocus()
        val resumedOk = runCatching { recorder.resume() }.isSuccess
        if (!resumedOk) return

        segmentStartElapsed = SystemClock.elapsedRealtime()
        isPaused = false
        statusNote = null
        publishActiveStateAndNotification(updateNotif = true)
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

        if (!stoppedCleanly || !file.isFile || file.length() == 0L) {
            file.delete()
            RecordingServiceState.setError("Recording was too short to save.")
            stopForegroundAndSelf()
            return
        }

        serviceScope.launch {
            try {
                val durationSeconds = runCatching {
                    AudioChunkExtractor(this@RecordingService).probeDurationSeconds(Uri.fromFile(file))
                }.getOrElse {
                    (finalElapsedMillis / 1000.0).coerceAtLeast(0.1)
                }

                val title = formatDefaultRecordingTitle(wallMillis)
                val apiKeyStore = ApiKeyStore(
                    prefs = SharedPreferencesKeyValueStore(this@RecordingService),
                    cipher = AndroidKeystoreCipher(),
                )
                val modelId = apiKeyStore.selectedModelId()
                val store = RoomTranscriptStore(
                    TranscriptDatabase.getInstance(this@RecordingService).transcriptDao(),
                )
                val now = System.currentTimeMillis()
                store.upsertTranscript(
                    TranscriptEntity(
                        id = id,
                        title = title,
                        cachedAudioPath = file.absolutePath,
                        durationSeconds = durationSeconds,
                        modelId = modelId,
                        status = JobStatus.RECORDED.name,
                        completedChunks = 0,
                        totalChunks = 0,
                        transcriptText = "",
                        totalCost = null,
                        errorMessage = null,
                        createdAtMillis = now,
                        updatedAtMillis = now,
                    ),
                )
                RecordingServiceState.setFinished(
                    FinishedRecording(
                        jobId = id,
                        title = title,
                        audioPath = file.absolutePath,
                        durationSeconds = durationSeconds,
                    ),
                )
            } catch (_: Exception) {
                RecordingServiceState.setError("Could not save the recording.")
            } finally {
                stopForegroundAndSelf()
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
            ),
        )
        if (updateNotif) {
            val manager = getSystemService(NotificationManager::class.java)
            manager.notify(NOTIFICATION_ID, buildNotification(elapsed, isPaused))
        }
    }

    private fun currentElapsedMillis(): Long {
        return if (isPaused) {
            accumulatedMillis
        } else {
            accumulatedMillis + (SystemClock.elapsedRealtime() - segmentStartElapsed).coerceAtLeast(0L)
        }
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

    private fun buildNotification(elapsedMillis: Long, paused: Boolean): Notification {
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

        val label = if (paused) "Paused" else "Recording"
        val elapsedText = formatDuration(elapsedMillis / 1000.0)

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("$label · $elapsedText")
            .setContentText(statusNote ?: "Tap to return to Transcriber")
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(0, if (paused) "Resume" else "Pause", toggleActionIntent)
            .addAction(0, "Stop", stopActionIntent)
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Audio recording",
                NotificationManager.IMPORTANCE_LOW,
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun stopForegroundAndSelf() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    companion object {
        const val ACTION_START = "com.parthmule.transcriber.recording.START"
        const val ACTION_PAUSE = "com.parthmule.transcriber.recording.PAUSE"
        const val ACTION_RESUME = "com.parthmule.transcriber.recording.RESUME"
        const val ACTION_STOP = "com.parthmule.transcriber.recording.STOP"
        const val ACTION_DISCARD = "com.parthmule.transcriber.recording.DISCARD"

        private const val CHANNEL_ID = "recording_progress"
        private const val NOTIFICATION_ID = 1002
        private const val SAMPLE_RATE_HZ = 44_100
        private const val BIT_RATE_BPS = 64_000
        private const val TICK_INTERVAL_MILLIS = 100L
        private const val MIN_FREE_BYTES = 50L * 1024L * 1024L
        private const val MAX_WAKELOCK_MILLIS = 4L * 60L * 60L * 1000L

        fun start(context: Context) {
            ContextCompat.startForegroundService(
                context,
                Intent(context, RecordingService::class.java).apply { action = ACTION_START },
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
