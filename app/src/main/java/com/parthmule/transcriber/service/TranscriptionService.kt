package com.parthmule.transcriber.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.parthmule.transcriber.MainActivity
import com.parthmule.transcriber.audio.AudioChunkExtractor
import com.parthmule.transcriber.audio.AudioExtractionSession
import com.parthmule.transcriber.audio.AudioProbeInfo
import com.parthmule.transcriber.audio.ExtractedChunk
import com.parthmule.transcriber.data.AndroidKeystoreCipher
import com.parthmule.transcriber.data.ApiKeyStore
import com.parthmule.transcriber.data.SharedPreferencesKeyValueStore
import com.parthmule.transcriber.domain.AudioChunk
import com.parthmule.transcriber.network.OpenRouterClient
import com.parthmule.transcriber.network.OpenRouterException
import com.parthmule.transcriber.storage.RoomTranscriptStore
import com.parthmule.transcriber.storage.TranscriptDatabase
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

object TranscriptionServiceState {
    private val _activeJob = MutableStateFlow<ActiveJobState?>(null)
    val activeJob: StateFlow<ActiveJobState?> = _activeJob.asStateFlow()

    internal fun update(state: ActiveJobState?) {
        _activeJob.value = state
    }

    internal fun clear(jobId: String) {
        _activeJob.update { it?.takeUnless { active -> active.jobId == jobId } }
    }
}

class AndroidFileAudioPreparer(
    private val context: Context,
) : AudioSourcePreparer {
    private val extractor = AudioChunkExtractor(context.applicationContext)

    override fun probeDurationSeconds(audioFile: File): Double =
        extractor.probeDurationSeconds(Uri.fromFile(audioFile))

    override fun probeAudio(audioFile: File): AudioProbeInfo =
        extractor.probeAudio(Uri.fromFile(audioFile))

    override fun extractChunk(audioFile: File, chunk: AudioChunk, outputDir: File): ExtractedChunk =
        extractor.extractChunk(Uri.fromFile(audioFile), chunk, outputDir)

    override fun extractChunk(
        audioFile: File,
        chunk: AudioChunk,
        outputDir: File,
        knownMimeType: String?,
    ): ExtractedChunk =
        extractor.extractChunk(Uri.fromFile(audioFile), chunk, outputDir, knownMimeType)

    override fun openSession(audioFile: File): AudioExtractionSession =
        extractor.openSession(audioFile)
}

/**
 * Foreground Service keeping long (1–3 hour) transcriptions alive even when
 * the user locks their phone or switches apps.
 */
class TranscriptionService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var currentJob: Job? = null
    private var latestStartId: Int = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        when (intent?.action) {
            ACTION_CANCEL -> {
                TranscriptionServiceState.activeJob.value?.let { active ->
                    val cancelling = active.copy(statusLine = "Cancelling…")
                    TranscriptionServiceState.update(cancelling)
                    updateNotification(
                        title = cancelling.title,
                        statusLine = cancelling.statusLine,
                        completed = cancelling.completedChunks,
                        total = cancelling.totalChunks,
                    )
                }
                currentJob?.cancel()
                return START_NOT_STICKY
            }

            ACTION_START -> {
                // Already in the foreground, showing the running job's progress.
                if (currentJob?.isActive == true) return START_NOT_STICKY

                val jobId = intent.getStringExtra(EXTRA_JOB_ID)
                val title = intent.getStringExtra(EXTRA_TITLE) ?: "Audio recording"
                val audioPath = intent.getStringExtra(EXTRA_AUDIO_PATH)
                val chosenModelId = intent.getStringExtra(EXTRA_MODEL_ID)
                val startOver = intent.getBooleanExtra(EXTRA_START_OVER, false)
                if (jobId.isNullOrBlank() || audioPath.isNullOrBlank()) {
                    stopSelf()
                    return START_NOT_STICKY
                }

                startForegroundWithNotification(
                    title = title,
                    statusLine = "Starting transcription…",
                    completed = 0,
                    total = 0,
                )

                // Marks the job active at once, so its transcript cannot be deleted while it starts.
                TranscriptionServiceState.update(
                    ActiveJobState(
                        jobId = jobId,
                        title = title,
                        modelId = "",
                        completedChunks = 0,
                        totalChunks = 0,
                        statusLine = "Starting transcription…",
                        liveTranscript = "",
                    ),
                )

                currentJob = serviceScope.launch {
                    val wakeLock = acquireWakeLock()
                    try {
                        // Reading the key calls the Android Keystore, which can be slow.
                        val apiKeyStore = ApiKeyStore(
                            prefs = SharedPreferencesKeyValueStore(this@TranscriptionService),
                            cipher = AndroidKeystoreCipher(),
                        )
                        val apiKey = apiKeyStore.loadKey()
                        val store = RoomTranscriptStore(
                            TranscriptDatabase.getInstance(this@TranscriptionService).transcriptDao(),
                        )
                        if (apiKey == null) {
                            RecordingServiceState.setError(OpenRouterException.InvalidKey().userMessage)
                            failJobWithoutKey(store, jobId)
                            return@launch
                        }
                        val coordinator = TranscriptionCoordinator(
                            store = store,
                            api = OpenRouterClient(),
                            audioPreparer = AndroidFileAudioPreparer(this@TranscriptionService),
                            tempRootDir = File(cacheDir, "transcriber_chunks"),
                        )
                        coordinator.runJob(
                            jobId = jobId,
                            title = title,
                            audioFile = File(audioPath),
                            apiKey = apiKey,
                            modelId = apiKeyStore.jobModelId(chosenModelId),
                            language = apiKeyStore.selectedLanguageCode(),
                            startOver = startOver,
                        ) { state ->
                            TranscriptionServiceState.update(state)
                            updateNotification(
                                title = state.title,
                                statusLine = state.statusLine,
                                completed = state.completedChunks,
                                total = state.totalChunks,
                            )
                        }
                    } catch (_: CancellationException) {
                        // Cancellation state already persisted by coordinator.
                    } catch (_: Exception) {
                        // Even the failure could not be saved, so the row stays RUNNING until recovery.
                        RecordingServiceState.setError(
                            "Could not save this transcription. Free up some storage, then restart the app to resume.",
                        )
                    } finally {
                        releaseWakeLock(wakeLock)
                        val endedJob = coroutineContext.job
                        // On the main thread, so a new start sees either a running job or none.
                        withContext(NonCancellable + Dispatchers.Main) {
                            // A job started while this one was cancelling owns the service now.
                            if (currentJob === endedJob) {
                                currentJob = null
                                TranscriptionServiceState.clear(jobId)
                                stopForegroundAndSelf()
                            }
                        }
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        currentJob?.cancel()
        TranscriptionServiceState.update(null)
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun startForegroundWithNotification(
        title: String,
        statusLine: String,
        completed: Int,
        total: Int,
    ) {
        val notification = buildNotification(title, statusLine, completed, total)
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            notification,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            } else {
                0
            },
        )
    }

    private fun updateNotification(
        title: String,
        statusLine: String,
        completed: Int,
        total: Int,
    ) {
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(NOTIFICATION_ID, buildNotification(title, statusLine, completed, total))
    }

    private fun buildNotification(
        title: String,
        statusLine: String,
        completed: Int,
        total: Int,
    ): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val cancelIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, TranscriptionService::class.java).apply { action = ACTION_CANCEL },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(title)
            .setContentText(statusLine)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(total.coerceAtLeast(1), completed, total <= 0)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Cancel", cancelIntent)
            .build()
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Transcription progress",
            NotificationManager.IMPORTANCE_LOW,
        )
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun acquireWakeLock(): PowerManager.WakeLock? {
        return try {
            val pm = getSystemService(PowerManager::class.java)
            pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "transcriber:job").apply {
                acquire(MAX_WAKELOCK_MILLIS)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun releaseWakeLock(wakeLock: PowerManager.WakeLock?) {
        try {
            if (wakeLock?.isHeld == true) wakeLock.release()
        } catch (_: Exception) {
            // Ignore release errors.
        }
    }

    private fun stopForegroundAndSelf() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        // With the ID, a start that is still on its way keeps the service alive.
        stopSelf(latestStartId)
    }

    companion object {
        const val ACTION_START = "com.parthmule.transcriber.action.START"
        const val ACTION_CANCEL = "com.parthmule.transcriber.action.CANCEL"
        const val EXTRA_JOB_ID = "extra_job_id"
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_AUDIO_PATH = "extra_audio_path"
        const val EXTRA_MODEL_ID = "extra_model_id"
        const val EXTRA_START_OVER = "extra_start_over"

        private const val CHANNEL_ID = "transcription_progress"
        private const val NOTIFICATION_ID = 1001
        private const val MAX_WAKELOCK_MILLIS = 4L * 60L * 60L * 1000L

        fun start(
            context: Context,
            jobId: String,
            title: String,
            audioFile: File,
            modelId: String,
            startOver: Boolean = false,
        ) {
            val intent = Intent(context, TranscriptionService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_JOB_ID, jobId)
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_AUDIO_PATH, audioFile.absolutePath)
                putExtra(EXTRA_MODEL_ID, modelId)
                putExtra(EXTRA_START_OVER, startOver)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun cancel(context: Context) {
            val intent = Intent(context, TranscriptionService::class.java).apply {
                action = ACTION_CANCEL
            }
            context.startService(intent)
        }
    }
}
