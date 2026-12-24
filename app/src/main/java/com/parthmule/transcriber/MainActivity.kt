package com.parthmule.transcriber

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.database.SQLException
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract
import android.widget.Toast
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.DEFAULT_ARGS_KEY
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.MutableCreationExtras
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.parthmule.transcriber.audio.AudioChunkExtractor
import com.parthmule.transcriber.data.AndroidKeystoreCipher
import com.parthmule.transcriber.data.ApiKeyStore
import com.parthmule.transcriber.data.CuratedChatModels
import com.parthmule.transcriber.data.SharedPreferencesKeyValueStore
import com.parthmule.transcriber.domain.SpeakerNames
import com.parthmule.transcriber.network.OpenRouterChatClient
import com.parthmule.transcriber.network.OpenRouterClient
import com.parthmule.transcriber.network.OpenRouterException
import com.parthmule.transcriber.network.UpdateCheckResult
import com.parthmule.transcriber.network.UpdateChecker
import com.parthmule.transcriber.service.AiNotice
import com.parthmule.transcriber.service.AiTask
import com.parthmule.transcriber.service.AudioImport
import com.parthmule.transcriber.service.cleanupMessage
import com.parthmule.transcriber.service.ImportResult
import com.parthmule.transcriber.service.LibraryTask
import com.parthmule.transcriber.service.libraryTasks
import com.parthmule.transcriber.service.observeLibrary
import com.parthmule.transcriber.service.RecordingService
import com.parthmule.transcriber.service.RecordingServiceState
import com.parthmule.transcriber.service.removeCompletedAudio
import com.parthmule.transcriber.service.saveBackup
import com.parthmule.transcriber.service.TranscriptionService
import com.parthmule.transcriber.service.TranscriptionServiceState
import com.parthmule.transcriber.service.activeTranscriptIds
import com.parthmule.transcriber.service.askTranscript
import com.parthmule.transcriber.service.audioImporter
import com.parthmule.transcriber.service.deleteInactiveTranscripts
import com.parthmule.transcriber.service.importAudio
import com.parthmule.transcriber.service.pruneOrphanedImports
import com.parthmule.transcriber.service.recoverInterruptedJobs
import com.parthmule.transcriber.service.recoverOrphanedRecordings
import com.parthmule.transcriber.service.removeTranscriptAudio
import com.parthmule.transcriber.service.runRecovery
import com.parthmule.transcriber.service.summarizeTranscript
import com.parthmule.transcriber.service.transcriptAssistant
import com.parthmule.transcriber.service.translateTranscript
import com.parthmule.transcriber.storage.ExportCache
import com.parthmule.transcriber.storage.JobStatus
import com.parthmule.transcriber.storage.IMPORTS_FOLDER
import com.parthmule.transcriber.storage.RoomTranscriptStore
import com.parthmule.transcriber.storage.TranscriptDatabase
import com.parthmule.transcriber.storage.TranscriptSummary
import com.parthmule.transcriber.ui.HomeScreen
import com.parthmule.transcriber.ui.SelectedAudio
import com.parthmule.transcriber.ui.SettingsScreen
import com.parthmule.transcriber.ui.SpeakerChoice
import com.parthmule.transcriber.ui.TranscriptDetailScreen
import com.parthmule.transcriber.ui.TranscriptDraft
import com.parthmule.transcriber.ui.announceOnHome
import com.parthmule.transcriber.ui.formatBatchShareText
import com.parthmule.transcriber.ui.formatDuration
import com.parthmule.transcriber.ui.theme.TranscriberTheme
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val OPEN_LABEL = "Open"

private sealed interface Screen {
    data object Home : Screen
    data object Settings : Screen
    data class Detail(val jobId: String, val openChat: Boolean = false) : Screen
}

class MainActivity : ComponentActivity() {
    private val selectedAudio: SelectedAudio by viewModels(
        extrasProducer = {
            // By default the sharing app's intent extras would be read into our saved state, and
            // one this app cannot unpack would crash it.
            MutableCreationExtras(defaultViewModelCreationExtras).apply { set(DEFAULT_ARGS_KEY, Bundle()) }
        },
    )
    private val sharedAudioArrived = mutableStateOf(false)
    private val transcriptDraft: TranscriptDraft by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        selectedAudio.onLaunch(
            sharedUri = extractSharedAudioUri(intent)?.toString(),
            isRestored = savedInstanceState != null,
            isFromRecents = intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0,
        )

        val apiKeyStore = ApiKeyStore(
            prefs = SharedPreferencesKeyValueStore(this),
            cipher = AndroidKeystoreCipher(),
        )
        val openRouterClient = OpenRouterClient()
        val chatClient = OpenRouterChatClient()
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
                var detailOpensChat by rememberSaveable { mutableStateOf(false) }
                val currentScreen: Screen = when {
                    screenKind == "settings" -> Screen.Settings
                    screenKind == "detail" && detailJobId != null -> Screen.Detail(detailJobId!!, detailOpensChat)
                    else -> Screen.Home
                }
                fun navigateTo(screen: Screen) {
                    if (screenKind == "settings") libraryTasks.messageSeen()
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
                            detailOpensChat = screen.openChat
                        }
                    }
                }
                var hasApiKey by remember { mutableStateOf(apiKeyStore.hasStoredKeyCiphertext()) }
                var zdrAcknowledged by remember { mutableStateOf(apiKeyStore.isZdrAcknowledged()) }
                var sttModels by remember { mutableStateOf(apiKeyStore.sttModelChoice()) }
                var availableUpdate by remember {
                    mutableStateOf(apiKeyStore.availableUpdate(BuildConfig.VERSION_NAME))
                }
                var statusError by remember { mutableStateOf<String?>(null) }
                var homeSearchQuery by rememberSaveable { mutableStateOf("") }
                var pendingDeleteIds by remember { mutableStateOf<Set<String>>(emptySet()) }
                val homeSnackbarHostState = remember { SnackbarHostState() }

                fun deleteWithUndo(selectedIds: List<String>) {
                    val ids = selectedIds - activeTranscriptIds()
                    if (ids.isEmpty()) return
                    val idSet = ids.toSet()
                    pendingDeleteIds = pendingDeleteIds + idSet
                    scope.launch {
                        val label = if (ids.size == 1) {
                            "Deleted 1 recording"
                        } else {
                            "Deleted ${ids.size} recordings"
                        }
                        // Undo should not have to wait for this. An earlier Undo keeps its time.
                        homeSnackbarHostState.currentSnackbarData
                            ?.takeIf { it.visuals.actionLabel == OPEN_LABEL }
                            ?.dismiss()
                        val result = homeSnackbarHostState.showSnackbar(
                            message = label,
                            actionLabel = "Undo",
                            duration = SnackbarDuration.Long,
                        )
                        if (result == SnackbarResult.ActionPerformed) {
                            pendingDeleteIds = pendingDeleteIds - idSet
                        } else {
                            withContext(NonCancellable + Dispatchers.IO) {
                                // Checked again: a job may have started while Undo was showing.
                                deleteInactiveTranscripts(transcriptStore, ids).forEach(transcriptAssistant::cancel)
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

                val transcripts: List<TranscriptSummary>? by remember(homeSearchQuery) {
                    if (homeSearchQuery.isBlank()) {
                        transcriptStore.observeSummaries()
                    } else {
                        transcriptStore.searchSummaries(homeSearchQuery)
                    }
                }.collectAsStateWithLifecycle(initialValue = null)
                val selectedAudioUri by selectedAudio.uri.collectAsStateWithLifecycle()
                val activeImport by audioImporter.active.collectAsStateWithLifecycle()
                val importProblem by audioImporter.problem.collectAsStateWithLifecycle()
                val activeJob by TranscriptionServiceState.activeJob.collectAsStateWithLifecycle()
                val aiTasks by transcriptAssistant.active.collectAsStateWithLifecycle()
                val aiNotices by transcriptAssistant.notices.collectAsStateWithLifecycle()
                val chatQuestions by transcriptAssistant.questions.collectAsStateWithLifecycle()
                val activeRecordingId by remember {
                    RecordingServiceState.activeRecording
                        .map { it?.recordingId }
                        .distinctUntilChanged()
                }.collectAsStateWithLifecycle(
                    // Known at once, so that a rotation does not make its card look new.
                    initialValue = remember { RecordingServiceState.activeRecording.value?.recordingId },
                )
                val lastFinishedRecording by RecordingServiceState.lastFinishedRecording.collectAsStateWithLifecycle()
                val recordingError by RecordingServiceState.recordingError.collectAsStateWithLifecycle()

                LaunchedEffect(recordingError) {
                    val err = recordingError
                    if (err != null) {
                        statusError = err
                        RecordingServiceState.clearError()
                    }
                }

                LaunchedEffect(importProblem) {
                    val problem = importProblem ?: return@LaunchedEffect
                    statusError = when (problem.result) {
                        ImportResult.NOT_STARTED ->
                            "The file was added, but transcription could not start. Open it and tap Transcribe now."
                        ImportResult.NOT_SAVED ->
                            "Could not save the audio file. Free up some storage, then try again."
                        else ->
                            "Could not copy the selected audio file. Check that it is still available and " +
                                "that your phone has free storage."
                    }
                    audioImporter.consumeProblem()
                }

                val startedImportId by selectedAudio.importId.collectAsStateWithLifecycle()
                LaunchedEffect(startedImportId) {
                    if (startedImportId != null) {
                        audioImporter.active.first { it == null }
                        selectedAudio.importEnded(isListed = { id -> transcriptStore.getTranscript(id) != null })
                    }
                }

                LaunchedEffect(Unit) {
                    val verifiedKey = withContext(Dispatchers.IO) {
                        apiKeyStore.hasKey()
                    }
                    hasApiKey = verifiedKey
                }

                LaunchedEffect(Unit) {
                    val recovered = withContext(Dispatchers.IO) {
                        runRecovery(
                            { pruneOrphanedImports(transcriptStore, File(filesDir, IMPORTS_FOLDER)) },
                            { recoverInterruptedJobs(transcriptStore) },
                            {
                                recoverOrphanedRecordings(
                                    store = transcriptStore,
                                    recordingsDir = File(filesDir, "recordings"),
                                    modelId = apiKeyStore.selectedModelId(),
                                    activeIds = ::activeTranscriptIds,
                                    probeDurationSeconds = { file ->
                                        AudioChunkExtractor(this@MainActivity).probeDurationSeconds(Uri.fromFile(file))
                                    },
                                )
                            },
                        )
                    }
                    if (!recovered) {
                        statusError = "Could not recover interrupted recordings. Free up some storage, " +
                            "then restart the app."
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
                    var withSpeakers by remember(finishedRecording.jobId) {
                        mutableStateOf(sttModels.speakersByDefault)
                    }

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
                            Column(
                                modifier = Modifier.verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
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
                                if (!finishedRecording.alreadyTranscribed && readyToTranscribe) {
                                    SpeakerChoice(
                                        models = sttModels,
                                        withSpeakers = withSpeakers,
                                        onChange = { withSpeakers = it },
                                    )
                                }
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
                                                modelId = sttModels.model(withSpeakers).id,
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
                    sttModels = apiKeyStore.sttModelChoice()
                    hasApiKey = apiKeyStore.hasStoredKeyCiphertext()
                    scope.launch {
                        hasApiKey = withContext(Dispatchers.IO) { apiKeyStore.hasKey() }
                    }
                }

                val showSharedAudio = sharedAudioArrived.value
                LaunchedEffect(showSharedAudio) {
                    if (showSharedAudio) {
                        if (currentScreen == Screen.Settings) refreshSettingsState()
                        navigateTo(Screen.Home)
                        sharedAudioArrived.value = false
                    }
                }

                BackHandler(enabled = currentScreen != Screen.Home) {
                    if (currentScreen == Screen.Settings) {
                        refreshSettingsState()
                    }
                    navigateTo(Screen.Home)
                }

                when (val screen = currentScreen) {
                    Screen.Settings -> {
                        val libraryTask by libraryTasks.state.collectAsStateWithLifecycle()
                        // Also read again when a job ends, because its audio does not count until then.
                        val library by remember(
                            libraryTask.isRunning, activeJob?.jobId, activeRecordingId, pendingDeleteIds,
                        ) {
                            observeLibrary(transcriptStore, except = pendingDeleteIds).flowOn(Dispatchers.IO)
                        }.collectAsStateWithLifecycle(initialValue = null)
                        SettingsScreen(
                            apiKeyStore = apiKeyStore,
                            apiClient = openRouterClient,
                            availableUpdate = availableUpdate,
                            library = library,
                            libraryTask = libraryTask,
                            onExportAll = { uri ->
                                val resolver = applicationContext.contentResolver
                                // Deleted for the user, though Undo on Home can still bring them back.
                                val deletedIds = pendingDeleteIds
                                libraryTasks.start(LibraryTask.EXPORT) {
                                    saveBackup(
                                        store = transcriptStore,
                                        // Without "t", the end of a longer file that is replaced would stay.
                                        openOutput = { resolver.openOutputStream(uri, "wt") },
                                        discard = { DocumentsContract.deleteDocument(resolver, uri) },
                                        except = deletedIds,
                                    )
                                }
                            },
                            onRemoveCompletedAudio = {
                                // Undo must bring these back with their audio.
                                val deletedIds = pendingDeleteIds
                                libraryTasks.start(LibraryTask.REMOVE_AUDIO) {
                                    cleanupMessage(removeCompletedAudio(transcriptStore) { activeTranscriptIds() + deletedIds })
                                }
                            },
                            onCheckForUpdates = { checkForUpdates() },
                            onBack = {
                                refreshSettingsState()
                                navigateTo(Screen.Home)
                            },
                            onSettingsChanged = {
                                refreshSettingsState()
                            },
                        )
                    }

                    is Screen.Detail -> {
                        val entity by remember(screen.jobId) {
                            transcriptStore.observeTranscript(screen.jobId)
                        }.collectAsStateWithLifecycle(initialValue = null)
                        val segments by remember(screen.jobId) {
                            transcriptStore.observeSegments(screen.jobId)
                        }.collectAsStateWithLifecycle(initialValue = null)
                        val chatMessages by remember(screen.jobId) {
                            transcriptStore.observeChatMessages(screen.jobId)
                        }.collectAsStateWithLifecycle(initialValue = null)
                        val chatModelName = remember(screen.jobId) {
                            CuratedChatModels.byId(apiKeyStore.selectedChatModelId())?.displayName.orEmpty()
                        }
                        // Until the new one loads this is the previous transcript, whose open dialogs
                        // must not carry over.
                        val loaded = entity?.takeIf { it.id == screen.jobId }
                        if (loaded != null) {
                            TranscriptDetailScreen(
                                transcript = loaded,
                                isJobRunning = activeJob != null || activeImport != null,
                                isThisJobActive = activeJob?.jobId == loaded.id,
                                sttModels = sttModels,
                                aiTask = aiTasks[loaded.id],
                                aiNotice = aiNotices[loaded.id],
                                startInChat = screen.openChat && hasApiKey && zdrAcknowledged,
                                chatMessages = chatMessages,
                                chatQuestion = chatQuestions[loaded.id],
                                chatModelName = chatModelName,
                                draft = transcriptDraft,
                                exportCache = exportCache,
                                segments = segments,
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
                                onRenameSpeaker = { target, speakerId, name ->
                                    scope.launch {
                                        withContext(Dispatchers.IO) {
                                            transcriptStore.saveSpeakerNames(
                                                target.id,
                                                SpeakerNames.rename(target.speakerNamesJson, speakerId, name),
                                            )
                                        }
                                    }
                                },
                                onRetry = { target, modelId ->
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
                                                modelId = modelId,
                                            )
                                            navigateTo(Screen.Home)
                                        }
                                    }
                                },
                                onRetranscribe = { target, withSpeakers ->
                                    if (!hasApiKey || !zdrAcknowledged) {
                                        navigateTo(Screen.Settings)
                                    } else {
                                        val cachedFile = target.cachedAudioPath?.let(::File)
                                        if (cachedFile != null && cachedFile.isFile) {
                                            TranscriptionService.start(
                                                context = this@MainActivity,
                                                jobId = target.id,
                                                title = target.title,
                                                audioFile = cachedFile,
                                                modelId = sttModels.model(withSpeakers).id,
                                                startOver = true,
                                            )
                                            navigateTo(Screen.Home)
                                        }
                                    }
                                },
                                onRemoveAudio = { target ->
                                    scope.launch {
                                        val removed = try {
                                            withContext(Dispatchers.IO) {
                                                removeTranscriptAudio(transcriptStore, target.id)
                                            }
                                        } catch (_: SQLException) {
                                            false
                                        }
                                        if (!removed) {
                                            Toast.makeText(this@MainActivity, "Could not remove the audio.", Toast.LENGTH_LONG).show()
                                        }
                                    }
                                },
                                onDelete = { target ->
                                    scope.launch {
                                        val deleted = withContext(Dispatchers.IO) {
                                            deleteInactiveTranscripts(transcriptStore, listOf(target.id))
                                                .onEach(transcriptAssistant::cancel)
                                                .also { exportCache.clear() }
                                        }
                                        if (deleted.isNotEmpty()) navigateTo(Screen.Home)
                                    }
                                },
                                onStartAi = { target, task ->
                                    if (!hasApiKey || !zdrAcknowledged) {
                                        navigateTo(Screen.Settings)
                                    } else {
                                        val modelId = apiKeyStore.selectedChatModelId()
                                        transcriptAssistant.start(target.id, task) {
                                            val apiKey = withContext(Dispatchers.IO) { apiKeyStore.loadKey() }
                                            when {
                                                apiKey == null -> AiNotice(task, false, OpenRouterException.InvalidKey().userMessage)
                                                task == AiTask.SUMMARY ->
                                                    summarizeTranscript(transcriptStore, chatClient, apiKey, modelId, target.id)
                                                else ->
                                                    translateTranscript(transcriptStore, chatClient, apiKey, modelId, target.id)
                                            }
                                        }
                                    }
                                },
                                onOpenChat = {
                                    val isReady = hasApiKey && zdrAcknowledged
                                    if (!isReady) navigateTo(Screen.Settings)
                                    isReady
                                },
                                onAsk = { target, question ->
                                    val modelId = apiKeyStore.selectedChatModelId()
                                    transcriptAssistant.ask(target.id, question) {
                                        val apiKey = withContext(Dispatchers.IO) { apiKeyStore.loadKey() }
                                        if (apiKey == null) {
                                            AiNotice(AiTask.CHAT, false, OpenRouterException.InvalidKey().userMessage)
                                        } else {
                                            askTranscript(transcriptStore, chatClient, apiKey, modelId, target.id, question)
                                        }
                                    }
                                },
                                onClearChat = { target ->
                                    scope.launch {
                                        try {
                                            transcriptAssistant.clearChat(target.id) {
                                                withContext(Dispatchers.IO) { transcriptStore.clearChat(target.id) }
                                            }
                                        } catch (_: SQLException) {
                                            Toast.makeText(this@MainActivity, "Could not clear the chat.", Toast.LENGTH_LONG).show()
                                        }
                                    }
                                },
                                onCancelAi = { transcriptAssistant.cancel(loaded.id) },
                                onAiNoticeAnnounced = { transcriptAssistant.noticeAnnounced(loaded.id) },
                                onAiNoticeSeen = { transcriptAssistant.noticeSeen(loaded.id) },
                            )
                        }
                    }

                    Screen.Home -> {
                        // Leaving Home ends this, and with it the snackbar.
                        LaunchedEffect(Unit) {
                            announceOnHome(
                                assistant = transcriptAssistant,
                                pendingDeleteIds = snapshotFlow {
                                    pendingDeleteIds.takeIf { homeSnackbarHostState.currentSnackbarData == null }
                                },
                                // Not from the list, which a search may have narrowed.
                                titleOf = { jobId -> transcriptStore.getTranscript(jobId)?.title },
                                show = { message ->
                                    homeSnackbarHostState.showSnackbar(
                                        message = message,
                                        actionLabel = OPEN_LABEL,
                                        duration = SnackbarDuration.Long,
                                    ) == SnackbarResult.ActionPerformed
                                },
                                onOpen = { jobId, inChat -> navigateTo(Screen.Detail(jobId, openChat = inChat)) },
                            )
                        }
                        HomeScreen(
                            sharedAudioUri = (activeImport?.sourceUri ?: selectedAudioUri)?.let(Uri::parse),
                            hasApiKey = hasApiKey,
                            zdrAcknowledged = zdrAcknowledged,
                            activeJob = activeJob,
                            activeRecordingId = activeRecordingId,
                            transcripts = transcripts,
                            pendingDeleteIds = pendingDeleteIds,
                            aiTasks = aiTasks,
                            aiNotices = aiNotices,
                            snackbarHostState = homeSnackbarHostState,
                            searchQuery = homeSearchQuery,
                            isStartingJob = activeImport != null,
                            sttModels = sttModels,
                            updateAvailable = availableUpdate != null,
                            statusError = statusError,
                            onSearchQueryChange = { homeSearchQuery = it },
                            onDeleteSelected = { ids -> deleteWithUndo(ids) },
                            onShareSelected = { ids -> shareMultipleTranscripts(ids) },
                            onAudioSelected = { uri ->
                                statusError = null
                                selectedAudio.select(uri.toString())
                            },
                            onClearSelectedAudio = {
                                statusError = null
                                selectedAudio.select(null)
                            },
                            onStartTranscription = { uri, title, withSpeakers ->
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                    ContextCompat.checkSelfPermission(
                                        this@MainActivity,
                                        Manifest.permission.POST_NOTIFICATIONS,
                                    ) != PackageManager.PERMISSION_GRANTED
                                ) {
                                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                }
                                statusError = null
                                val appContext = applicationContext
                                val modelId = sttModels.model(withSpeakers).id
                                val newImport = AudioImport(UUID.randomUUID().toString(), uri.toString(), title)
                                val started = audioImporter.start(newImport) { import ->
                                    importAudio(
                                        import = import,
                                        store = transcriptStore,
                                        pendingDir = File(appContext.filesDir, IMPORTS_FOLDER),
                                        modelId = modelId,
                                        openInput = { appContext.contentResolver.openInputStream(uri) },
                                        probeDurationSeconds = { file ->
                                            AudioChunkExtractor(appContext).probeDurationSeconds(Uri.fromFile(file))
                                        },
                                        startTranscription = { file ->
                                            TranscriptionService.start(appContext, import.id, title, file, modelId)
                                        },
                                    )
                                }
                                if (started) selectedAudio.importStarted(newImport.id, newImport.sourceUri)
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
                                val notice = aiNotices[jobId]
                                val hasUnseenAnswer = notice?.task == AiTask.CHAT && notice.cardLabel() != null
                                navigateTo(Screen.Detail(jobId, openChat = hasUnseenAnswer && jobId !in aiTasks))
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
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        extractSharedAudioUri(intent)?.let { uri ->
            selectedAudio.select(uri.toString())
            // Never leave an unsaved edit; the shared file then waits on Home.
            sharedAudioArrived.value = !transcriptDraft.isEditing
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
