package com.parthmule.transcriber

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.parthmule.transcriber.audio.AudioChunkExtractor
import com.parthmule.transcriber.audio.WavWriter
import com.parthmule.transcriber.data.AndroidKeystoreCipher
import com.parthmule.transcriber.data.ApiKeyStore
import com.parthmule.transcriber.data.SharedPreferencesKeyValueStore
import com.parthmule.transcriber.domain.LiveRecording
import com.parthmule.transcriber.network.OpenRouterClient
import com.parthmule.transcriber.network.UpdateCheckResult
import com.parthmule.transcriber.network.UpdateChecker
import com.parthmule.transcriber.service.RecordingService
import com.parthmule.transcriber.service.RecordingServiceState
import com.parthmule.transcriber.service.TranscriptionService
import com.parthmule.transcriber.service.TranscriptionServiceState
import com.parthmule.transcriber.service.recoverOrphanedRecordings
import com.parthmule.transcriber.storage.ExportCache
import com.parthmule.transcriber.storage.JobStatus
import com.parthmule.transcriber.storage.RoomTranscriptStore
import com.parthmule.transcriber.storage.TranscriptDatabase
import com.parthmule.transcriber.storage.TranscriptSummary
import com.parthmule.transcriber.ui.HomeScreen
import com.parthmule.transcriber.ui.SettingsScreen
import com.parthmule.transcriber.ui.TranscriptDetailScreen
import com.parthmule.transcriber.ui.TranscriptDraft
import com.parthmule.transcriber.ui.formatBatchShareText
import com.parthmule.transcriber.ui.formatDuration
import com.parthmule.transcriber.ui.theme.TranscriberTheme
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private sealed interface Screen {
    data object Home : Screen
    data object Settings : Screen
    data class Detail(val jobId: String) : Screen
}

class MainActivity : ComponentActivity() {
    private val selectedAudioUri = mutableStateOf<Uri?>(null)
    private val transcriptDraft: TranscriptDraft by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        selectedAudioUri.value = extractSharedAudioUri(intent)

        val apiKeyStore = ApiKeyStore(
            prefs = SharedPreferencesKeyValueStore(this),
            cipher = AndroidKeystoreCipher(),
        )
        val openRouterClient = OpenRouterClient()
        val updateChecker = UpdateChecker()
        val transcriptStore = RoomTranscriptStore(
            TranscriptDatabase.getInstance(this).transcriptDao(),
        )

        val exportCache = ExportCache(File(cacheDir, "exports"))

        setContent {
            TranscriberTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                val scope = rememberCoroutineScope()
                var screenKind by rememberSaveable { mutableStateOf("home") }
                var detailJobId by rememberSaveable { mutableStateOf<String?>(null) }
                val currentScreen: Screen = when {
                    screenKind == "settings" -> Screen.Settings
                    screenKind == "detail" && detailJobId != null -> Screen.Detail(detailJobId!!)
                    else -> Screen.Home
                }
                fun navigateTo(screen: Screen) {
                    when (screen) {
                        Screen.Home -> {
                            screenKind = "home"
                            detailJobId = null
                        }
                        Screen.Settings -> {
                            screenKind = "settings"
                            detailJobId = null
                        }
                        is Screen.Detail -> {
                            screenKind = "detail"
                            detailJobId = screen.jobId
                        }
                    }
                }
                var hasApiKey by remember { mutableStateOf(apiKeyStore.hasStoredKeyCiphertext()) }
                var zdrAcknowledged by remember { mutableStateOf(apiKeyStore.isZdrAcknowledged()) }
                var availableUpdate by remember {
                    mutableStateOf(apiKeyStore.availableUpdate(BuildConfig.VERSION_NAME))
                }
                var isStartingJob by remember { mutableStateOf(false) }
                var statusError by remember { mutableStateOf<String?>(null) }
                var homeSearchQuery by rememberSaveable { mutableStateOf("") }
                var pendingDeleteIds by remember { mutableStateOf<Set<String>>(emptySet()) }
                val homeSnackbarHostState = remember { SnackbarHostState() }

                fun deleteWithUndo(ids: List<String>) {
                    if (ids.isEmpty()) return
                    val idSet = ids.toSet()
                    pendingDeleteIds = pendingDeleteIds + idSet
                    scope.launch {
                        val label = if (ids.size == 1) {
                            "Deleted 1 recording"
                        } else {
                            "Deleted ${ids.size} recordings"
                        }
                        val result = homeSnackbarHostState.showSnackbar(
                            message = label,
                            actionLabel = "Undo",
                            duration = SnackbarDuration.Long,
                        )
                        if (result == SnackbarResult.ActionPerformed) {
                            pendingDeleteIds = pendingDeleteIds - idSet
                        } else {
                            withContext(NonCancellable + Dispatchers.IO) {
                                val paths = transcriptStore.deleteTranscripts(ids)
                                paths.forEach { File(it).delete() }
                                exportCache.clear()
                            }
                            pendingDeleteIds = pendingDeleteIds - idSet
                        }
                    }
                }

                fun shareMultipleTranscripts(ids: List<String>) {
                    if (ids.isEmpty()) return
                    scope.launch {
                        val combined = withContext(Dispatchers.IO) {
                            val items = transcriptStore.getTranscriptsByIds(ids)
                            formatBatchShareText(items)
                        }
                        if (combined.isBlank()) {
                            homeSnackbarHostState.showSnackbar("Selected recordings have no transcript text yet.")
                        } else {
                            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_SUBJECT, "Transcriber export (${ids.size})")
                                putExtra(Intent.EXTRA_TEXT, combined)
                            }
                            startActivity(Intent.createChooser(sendIntent, "Share transcripts"))
                        }
                    }
                }

                val transcripts: List<TranscriptSummary> by remember(homeSearchQuery) {
                    if (homeSearchQuery.isBlank()) {
                        transcriptStore.observeSummaries()
                    } else {
                        transcriptStore.searchSummaries(homeSearchQuery)
                    }
                }.collectAsStateWithLifecycle(initialValue = emptyList())
                val activeJob by TranscriptionServiceState.activeJob.collectAsStateWithLifecycle()
                val isRecording by remember {
                    RecordingServiceState.activeRecording
                        .map { it != null }
                        .distinctUntilChanged()
                }.collectAsStateWithLifecycle(initialValue = false)
                val lastFinishedRecording by RecordingServiceState.lastFinishedRecording.collectAsStateWithLifecycle()
                val recordingError by RecordingServiceState.recordingError.collectAsStateWithLifecycle()

                LaunchedEffect(recordingError) {
                    val err = recordingError
                    if (err != null) {
                        statusError = err
                        RecordingServiceState.clearError()
                    }
                }

                LaunchedEffect(Unit) {
                    val verifiedKey = withContext(Dispatchers.IO) {
                        apiKeyStore.hasKey()
                    }
                    hasApiKey = verifiedKey
                }

                LaunchedEffect(Unit) {
                    if (TranscriptionServiceState.activeJob.value == null &&
                        RecordingServiceState.activeRecording.value == null
                    ) {
                        withContext(Dispatchers.IO) {
                            val existing = transcriptStore.observeSummaries().first()
                            for (summary in existing) {
                                if (summary.status == JobStatus.RUNNING.name) {
                                    val entity = transcriptStore.getTranscript(summary.id) ?: continue
                                    val recoveredStatus = if (entity.completedChunks > 0) {
                                        JobStatus.PARTIAL.name
                                    } else {
                                        JobStatus.CANCELLED.name
                                    }
                                    val liveAudio = entity.cachedAudioPath?.let(::File)
                                        ?.takeIf(LiveRecording::isLiveAudio)
                                    if (liveAudio != null) {
                                        runCatching { WavWriter.repairHeader(liveAudio) }
                                    }
                                    transcriptStore.upsertTranscript(
                                        entity.copy(
                                            status = recoveredStatus,
                                            errorMessage = "Interrupted previously. Use the button below to continue.",
                                            updatedAtMillis = System.currentTimeMillis(),
                                        ),
                                    )
                                }
                            }
                        }
                    }
                }

                LaunchedEffect(Unit) {
                    withContext(Dispatchers.IO) {
                        recoverOrphanedRecordings(
                            store = transcriptStore,
                            recordingsDir = File(filesDir, "recordings"),
                            modelId = apiKeyStore.selectedModelId(),
                            activeIds = {
                                setOfNotNull(RecordingServiceState.activeRecording.value?.recordingId)
                            },
                            probeDurationSeconds = { file ->
                                AudioChunkExtractor(this@MainActivity).probeDurationSeconds(Uri.fromFile(file))
                            },
                        )
                    }
                }

                suspend fun checkForUpdates(): UpdateCheckResult {
                    val result = updateChecker.refresh(
                        store = apiKeyStore,
                        installedVersion = BuildConfig.VERSION_NAME,
                        nowMillis = System.currentTimeMillis(),
                    )
                    when (result) {
                        is UpdateCheckResult.Available -> availableUpdate = result.release
                        UpdateCheckResult.UpToDate -> availableUpdate = null
                        UpdateCheckResult.Failed -> Unit
                    }
                    return result
                }

                LaunchedEffect(Unit) {
                    if (apiKeyStore.isUpdateCheckDue(System.currentTimeMillis())) {
                        checkForUpdates()
                    }
                }

                val notificationPermissionLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestPermission(),
                ) { _ ->
                    // Foreground service still runs even if notification permission is declined.
                }

                var pendingLiveRecord by remember { mutableStateOf(false) }

                val recordAudioPermissionLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestPermission(),
                ) { granted ->
                    val startLive = pendingLiveRecord
                    pendingLiveRecord = false
                    if (granted) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                            ContextCompat.checkSelfPermission(
                                this@MainActivity,
                                Manifest.permission.POST_NOTIFICATIONS,
                            ) != PackageManager.PERMISSION_GRANTED
                        ) {
                            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                        if (startLive) {
                            RecordingService.startLive(this@MainActivity)
                        } else {
                            RecordingService.start(this@MainActivity)
                        }
                    } else {
                        statusError = "Microphone permission is required to record audio."
                    }
                }

                fun startRecordingWithPermission(live: Boolean) {
                    statusError = null
                    val granted = ContextCompat.checkSelfPermission(
                        this@MainActivity,
                        Manifest.permission.RECORD_AUDIO,
                    ) == PackageManager.PERMISSION_GRANTED
                    if (granted) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                            ContextCompat.checkSelfPermission(
                                this@MainActivity,
                                Manifest.permission.POST_NOTIFICATIONS,
                            ) != PackageManager.PERMISSION_GRANTED
                        ) {
                            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                        if (live) {
                            RecordingService.startLive(this@MainActivity)
                        } else {
                            RecordingService.start(this@MainActivity)
                        }
                    } else {
                        pendingLiveRecord = live
                        recordAudioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    }
                }

                val finishedRecording = lastFinishedRecording
                if (finishedRecording != null) {
                    var titleDraft by remember(finishedRecording.jobId) {
                        mutableStateOf(finishedRecording.title)
                    }
                    val trimmedTitle = titleDraft.trim().ifEmpty { finishedRecording.title }
                    val readyToTranscribe = hasApiKey && zdrAcknowledged

                    AlertDialog(
                        onDismissRequest = {
                            RecordingServiceState.consumeFinishedRecording()
                        },
                        title = {
                            Text(
                                if (finishedRecording.alreadyTranscribed) {
                                    "Live transcript saved"
                                } else {
                                    "Recording saved"
                                },
                            )
                        },
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(
                                    text = formatDuration(finishedRecording.durationSeconds),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                OutlinedTextField(
                                    value = titleDraft,
                                    onValueChange = { titleDraft = it },
                                    singleLine = true,
                                    label = { Text("Title") },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        },
                        confirmButton = {
                            TextButton(
                                onClick = {
                                    RecordingServiceState.consumeFinishedRecording()
                                    scope.launch {
                                        if (trimmedTitle != finishedRecording.title) {
                                            withContext(Dispatchers.IO) {
                                                transcriptStore.renameTranscript(finishedRecording.jobId, trimmedTitle)
                                            }
                                        }
                                        if (finishedRecording.alreadyTranscribed) {
                                            navigateTo(Screen.Detail(finishedRecording.jobId))
                                        } else if (readyToTranscribe) {
                                            TranscriptionService.start(
                                                context = this@MainActivity,
                                                jobId = finishedRecording.jobId,
                                                title = trimmedTitle,
                                                audioFile = File(finishedRecording.audioPath),
                                            )
                                        } else {
                                            navigateTo(Screen.Settings)
                                        }
                                    }
                                },
                            ) {
                                Text(
                                    when {
                                        finishedRecording.alreadyTranscribed -> "View transcript"
                                        readyToTranscribe -> "Transcribe now"
                                        else -> "Open Settings"
                                    },
                                )
                            }
                        },
                        dismissButton = {
                            TextButton(
                                onClick = {
                                    RecordingServiceState.consumeFinishedRecording()
                                    if (trimmedTitle != finishedRecording.title) {
                                        scope.launch {
                                            withContext(Dispatchers.IO) {
                                                transcriptStore.renameTranscript(finishedRecording.jobId, trimmedTitle)
                                            }
                                        }
                                    }
                                },
                            ) {
                                Text(if (finishedRecording.alreadyTranscribed) "Done" else "Save for later")
                            }
                        },
                    )
                }

                fun refreshSettingsState() {
                    zdrAcknowledged = apiKeyStore.isZdrAcknowledged()
                    hasApiKey = apiKeyStore.hasStoredKeyCiphertext()
                    scope.launch {
                        hasApiKey = withContext(Dispatchers.IO) { apiKeyStore.hasKey() }
                    }
                }

                BackHandler(enabled = currentScreen != Screen.Home) {
                    if (currentScreen == Screen.Settings) {
                        refreshSettingsState()
                    }
                    navigateTo(Screen.Home)
                }

                when (val screen = currentScreen) {
                    Screen.Settings -> SettingsScreen(
                        apiKeyStore = apiKeyStore,
                        apiClient = openRouterClient,
                        availableUpdate = availableUpdate,
                        onCheckForUpdates = { checkForUpdates() },
                        onBack = {
                            refreshSettingsState()
                            navigateTo(Screen.Home)
                        },
                        onSettingsChanged = {
                            refreshSettingsState()
                        },
                    )

                    is Screen.Detail -> {
                        val entity by remember(screen.jobId) {
                            transcriptStore.observeTranscript(screen.jobId)
                        }.collectAsStateWithLifecycle(initialValue = null)
                        val loaded = entity
                        if (loaded != null) {
                            TranscriptDetailScreen(
                                transcript = loaded,
                                isJobRunning = activeJob != null,
                                isThisJobActive = activeJob?.jobId == loaded.id,
                                draft = transcriptDraft,
                                exportCache = exportCache,
                                loadChunks = {
                                    withContext(Dispatchers.IO) {
                                        transcriptStore.getCompletedChunks(loaded.id)
                                            .associate { it.chunkIndex to it.text }
                                    }
                                },
                                onSaveText = { text ->
                                    withContext(Dispatchers.IO) {
                                        transcriptStore.updateTranscriptText(loaded.id, text)
                                    }
                                },
                                onBack = { navigateTo(Screen.Home) },
                                onRename = { target, newTitle ->
                                    scope.launch {
                                        withContext(Dispatchers.IO) {
                                            transcriptStore.renameTranscript(target.id, newTitle)
                                        }
                                    }
                                },
                                onRetry = { target ->
                                    if (target.status == JobStatus.RECORDED.name && (!hasApiKey || !zdrAcknowledged)) {
                                        navigateTo(Screen.Settings)
                                    } else {
                                        val cachedFile = target.cachedAudioPath?.let(::File)
                                        if (cachedFile != null && cachedFile.isFile) {
                                            TranscriptionService.start(
                                                context = this@MainActivity,
                                                jobId = target.id,
                                                title = target.title,
                                                audioFile = cachedFile,
                                            )
                                            navigateTo(Screen.Home)
                                        }
                                    }
                                },
                                onRetranscribe = { target ->
                                    if (!hasApiKey || !zdrAcknowledged) {
                                        navigateTo(Screen.Settings)
                                    } else {
                                        val cachedFile = target.cachedAudioPath?.let(::File)
                                        if (cachedFile != null && cachedFile.isFile) {
                                            scope.launch {
                                                // The job replaces live segments itself, once it has new text.
                                                val hasLiveSegments = LiveRecording.hasLiveSegments(
                                                    audioFile = cachedFile,
                                                    completedChunks = target.completedChunks,
                                                    totalChunks = target.totalChunks,
                                                    durationSeconds = target.durationSeconds,
                                                )
                                                if (!hasLiveSegments) {
                                                    withContext(Dispatchers.IO) {
                                                        transcriptStore.deleteChunks(target.id)
                                                    }
                                                }
                                                TranscriptionService.start(
                                                    context = this@MainActivity,
                                                    jobId = target.id,
                                                    title = target.title,
                                                    audioFile = cachedFile,
                                                )
                                                navigateTo(Screen.Home)
                                            }
                                        }
                                    }
                                },
                                onDelete = { target ->
                                    scope.launch {
                                        withContext(Dispatchers.IO) {
                                            target.cachedAudioPath?.let { path ->
                                                File(path).delete()
                                            }
                                            transcriptStore.deleteTranscript(target.id)
                                            exportCache.clear()
                                        }
                                        navigateTo(Screen.Home)
                                    }
                                },
                            )
                        }
                    }

                    Screen.Home -> HomeScreen(
                        sharedAudioUri = selectedAudioUri.value,
                        hasApiKey = hasApiKey,
                        zdrAcknowledged = zdrAcknowledged,
                        activeJob = activeJob,
                        isRecording = isRecording,
                        transcripts = transcripts,
                        pendingDeleteIds = pendingDeleteIds,
                        snackbarHostState = homeSnackbarHostState,
                        searchQuery = homeSearchQuery,
                        isStartingJob = isStartingJob,
                        updateAvailable = availableUpdate != null,
                        statusError = statusError,
                        onSearchQueryChange = { homeSearchQuery = it },
                        onDeleteSelected = { ids -> deleteWithUndo(ids) },
                        onShareSelected = { ids -> shareMultipleTranscripts(ids) },
                        onAudioSelected = { uri ->
                            statusError = null
                            selectedAudioUri.value = uri
                        },
                        onClearSelectedAudio = {
                            statusError = null
                            selectedAudioUri.value = null
                        },
                        onStartTranscription = { uri, title ->
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                ContextCompat.checkSelfPermission(
                                    this@MainActivity,
                                    Manifest.permission.POST_NOTIFICATIONS,
                                ) != PackageManager.PERMISSION_GRANTED
                            ) {
                                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }
                            isStartingJob = true
                            statusError = null
                            scope.launch {
                                val copiedFile = withContext(Dispatchers.IO) {
                                    copyAudioToPendingDir(uri)
                                }
                                isStartingJob = false
                                if (copiedFile == null) {
                                    statusError = "Could not read the selected audio file. Please try again."
                                } else {
                                    val jobId = copiedFile.nameWithoutExtension
                                    selectedAudioUri.value = null
                                    TranscriptionService.start(
                                        context = this@MainActivity,
                                        jobId = jobId,
                                        title = title,
                                        audioFile = copiedFile,
                                    )
                                }
                            }
                        },
                        onCancelTranscription = {
                            TranscriptionService.cancel(this@MainActivity)
                        },
                        onStartRecording = { startRecordingWithPermission(live = false) },
                        onStartLiveRecording = { startRecordingWithPermission(live = true) },
                        onPauseRecording = { RecordingService.pause(this@MainActivity) },
                        onResumeRecording = { RecordingService.resume(this@MainActivity) },
                        onStopRecording = { RecordingService.stop(this@MainActivity) },
                        onDiscardRecording = { RecordingService.discard(this@MainActivity) },
                        onOpenTranscript = { jobId ->
                            navigateTo(Screen.Detail(jobId))
                        },
                        onOpenSettings = {
                            statusError = null
                            navigateTo(Screen.Settings)
                        },
                    )
                }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        extractSharedAudioUri(intent)?.let { uri ->
            selectedAudioUri.value = uri
        }
    }

    private fun copyAudioToPendingDir(uri: Uri): File? {
        return try {
            val pendingDir = File(filesDir, "pending").apply { mkdirs() }
            val jobId = UUID.randomUUID().toString()
            val destination = File(pendingDir, "$jobId.audio")
            val input = contentResolver.openInputStream(uri) ?: return null
            input.use { src ->
                destination.outputStream().use { dst ->
                    src.copyTo(dst)
                }
            }
            destination.takeIf { it.length() > 0L } ?: run {
                destination.delete()
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun extractSharedAudioUri(intent: Intent?): Uri? {
        if (intent?.action != Intent.ACTION_SEND) return null
        val type = intent.type ?: return null
        if (!type.startsWith("audio/")) return null

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_STREAM)
        }
    }
}
