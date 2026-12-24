package com.parthmule.transcriber.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.database.SQLException
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomAppBar
import androidx.compose.material3.BottomAppBarDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.parthmule.transcriber.data.CuratedSttModels
import com.parthmule.transcriber.data.SttModelChoice
import com.parthmule.transcriber.domain.LiveRecording
import com.parthmule.transcriber.domain.SpeakerNames
import com.parthmule.transcriber.domain.TranscriptAssembler
import com.parthmule.transcriber.domain.TranscriptExporter
import com.parthmule.transcriber.domain.TranscriptSegmentData
import com.parthmule.transcriber.domain.TranscriptSummaryContent
import com.parthmule.transcriber.domain.TranscriptSummaryParser
import com.parthmule.transcriber.service.AiNotice
import com.parthmule.transcriber.service.AiTask
import com.parthmule.transcriber.storage.ExportCache
import com.parthmule.transcriber.storage.JobStatus
import com.parthmule.transcriber.storage.TranscriptChatMessageEntity
import com.parthmule.transcriber.storage.TranscriptEntity
import com.parthmule.transcriber.storage.isImportedAudio
import java.io.File
import java.io.IOException
import java.text.NumberFormat
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class ReaderSearchState(
    val hits: List<ParagraphSearchHit> = emptyList(),
    val hitIndicesByParagraph: Map<Int, List<Pair<Int, IntRange>>> = emptyMap(),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TranscriptDetailScreen(
    transcript: TranscriptEntity,
    isJobRunning: Boolean,
    isThisJobActive: Boolean,
    sttModels: SttModelChoice,
    aiTask: AiTask?,
    aiNotice: AiNotice?,
    /** Whether to show the chat first. Later changes have no effect. */
    startInChat: Boolean,
    /** Null until loaded. */
    chatMessages: List<TranscriptChatMessageEntity>?,
    chatQuestion: String?,
    chatModelName: String,
    draft: TranscriptDraft,
    exportCache: ExportCache,
    /** Null until loaded, and empty for transcripts without timestamps. */
    segments: List<TranscriptSegmentData>?,
    loadChunks: suspend () -> Map<Int, String>,
    onSaveText: suspend (String) -> Unit,
    onBack: () -> Unit,
    onRename: (TranscriptEntity, String) -> Unit,
    onRenameSpeaker: (TranscriptEntity, String, String) -> Unit,
    onRetry: (transcript: TranscriptEntity, modelId: String) -> Unit,
    onRetranscribe: (transcript: TranscriptEntity, withSpeakers: Boolean) -> Unit,
    onRemoveAudio: (TranscriptEntity) -> Unit,
    onDelete: (TranscriptEntity) -> Unit,
    onStartAi: (TranscriptEntity, AiTask) -> Unit,
    /** Returns false if AI is not set up yet, after showing where to do it. */
    onOpenChat: () -> Boolean,
    onAsk: (TranscriptEntity, String) -> Unit,
    onClearChat: (TranscriptEntity) -> Unit,
    onCancelAi: () -> Unit,
    onAiNoticeAnnounced: () -> Unit,
    onAiNoticeSeen: () -> Unit,
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val listState = rememberLazyListState()
    val playbackMemory = rememberSaveable(transcript.id, saver = PlaybackMemory.Saver) { PlaybackMemory() }

    var menuOpen by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var confirmRemoveAudio by remember { mutableStateOf(false) }
    var confirmRetranscribe by remember { mutableStateOf(false) }
    var shareOpen by remember { mutableStateOf(false) }
    var confirmResume by remember { mutableStateOf(false) }
    var renameOpen by remember { mutableStateOf(false) }
    var renamingSpeaker by remember { mutableStateOf<String?>(null) }
    var renameDraft by remember { mutableStateOf(transcript.title) }
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var activeHitIndex by rememberSaveable(searchQuery) { mutableIntStateOf(0) }
    var fontSizeSp by rememberSaveable { mutableIntStateOf(17) }

    var showTranslation by rememberSaveable(transcript.id) { mutableStateOf(false) }
    var chatOpen by rememberSaveable(transcript.id) { mutableStateOf(startInChat) }
    var summaryExpanded by rememberSaveable(transcript.id) { mutableStateOf(true) }

    val translation = transcript.translatedText?.takeIf { it.isNotBlank() }
    val isTranslationShown = showTranslation && translation != null
    // What is on screen, and so what gets searched, copied, shared and saved.
    val displayed = remember(transcript, isTranslationShown) {
        if (isTranslationShown) transcript.copy(transcriptText = translation.orEmpty()) else transcript
    }

    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/plain"),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val saved = withContext(Dispatchers.IO) {
                    try {
                        context.contentResolver.openOutputStream(uri)?.use { stream ->
                            stream.write(TranscriptExporter.toPlainText(displayed).toByteArray(Charsets.UTF_8))
                        } != null
                    } catch (_: Exception) {
                        false
                    }
                }
                snackbarHostState.showSnackbar(
                    if (saved) "Transcript saved." else "Could not save transcript file.",
                )
            }
        }
    }

    fun shareText() {
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, transcript.title)
            putExtra(Intent.EXTRA_TEXT, displayed.transcriptText)
        }
        context.startActivity(Intent.createChooser(sendIntent, "Share transcript"))
    }

    fun shareFile(format: ExportFormat) {
        scope.launch {
            val file = withContext(Dispatchers.IO) {
                val content = when (format) {
                    ExportFormat.PlainText -> TranscriptExporter.toPlainText(displayed)
                    ExportFormat.Markdown -> TranscriptExporter.toMarkdown(displayed)
                    ExportFormat.Subtitles -> TranscriptExporter.toSrt(transcript, loadChunks(), segments.orEmpty())
                }
                val fileName = TranscriptExporter.fileName(transcript.title, format.extension)
                try {
                    exportCache.write(fileName, content, System.currentTimeMillis())
                } catch (_: IOException) {
                    null
                }
            }
            if (file == null) {
                snackbarHostState.showSnackbar("Could not create the file.")
                return@launch
            }
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                // Messaging apps rarely accept Markdown or SubRip types; the extension carries the format.
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, transcript.title)
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(sendIntent, "Share ${file.name}"))
        }
    }

    val modelDisplayName = remember(transcript.modelId) {
        CuratedSttModels.ALL.firstOrNull { it.id == transcript.modelId }?.displayName
            ?: transcript.modelId
    }
    val cachedAudioFile = remember(transcript.cachedAudioPath) {
        transcript.cachedAudioPath?.let(::File)?.takeIf { it.isFile }
    }
    val canRetry = transcript.status != JobStatus.COMPLETED.name &&
        transcript.status != JobStatus.RUNNING.name &&
        cachedAudioFile != null
    // An AI result only fits the text it was made from.
    val canChangeText = transcript.status != JobStatus.RUNNING.name && !isThisJobActive && aiTask == null
    // A running job saves the names it started with.
    val canRenameSpeakers = transcript.status != JobStatus.RUNNING.name && !isThisJobActive
    val hasLiveSegments = cachedAudioFile != null && LiveRecording.hasLiveSegments(
        audioFile = cachedAudioFile,
        completedChunks = transcript.completedChunks,
        totalChunks = transcript.totalChunks,
        durationSeconds = transcript.durationSeconds,
    )

    val canChooseSpeakers = canRetry && canChooseSpeakersOnRetry(transcript.completedChunks, hasLiveSegments)
    var retrySpeakersChosen by rememberSaveable(transcript.id) { mutableStateOf<Boolean?>(null) }
    // Nothing was chosen yet for a recording saved for later. Anything else keeps the kind it has.
    val isUndecided = transcript.status == JobStatus.RECORDED.name &&
        cachedAudioFile != null && !isImportedAudio(cachedAudioFile)
    val retryWithSpeakers = retrySpeakersChosen
        ?: if (isUndecided) sttModels.speakersByDefault else sttModels.hadSpeakers(transcript.modelId)
    val retryModelId = if (canChooseSpeakers) {
        sttModels.model(retryWithSpeakers).id
    } else {
        sttModels.resumeModelId(transcript.modelId)
    }

    val paragraphs by produceState(
        initialValue = emptyList<TimedParagraph>(),
        key1 = displayed.transcriptText,
        key2 = segments,
        key3 = isTranslationShown,
    ) {
        // The segments are in the spoken language, so they cannot time the translation.
        val timing = if (isTranslationShown) emptyList() else segments ?: return@produceState
        value = withContext(Dispatchers.Default) {
            buildTimedParagraphs(displayed.transcriptText, timing)
        }
    }
    val speakerNames = remember(transcript.speakerNamesJson) { SpeakerNames.decode(transcript.speakerNamesJson) }

    val wordCount by produceState(
        initialValue = 0,
        key1 = displayed.transcriptText,
    ) {
        value = withContext(Dispatchers.Default) {
            countWords(displayed.transcriptText)
        }
    }

    val summary by produceState<TranscriptSummaryContent?>(
        initialValue = null,
        key1 = transcript.summaryText,
        key2 = transcript.actionItemsJson,
        key3 = transcript.suggestedTitle,
    ) {
        value = withContext(Dispatchers.Default) {
            TranscriptSummaryParser.fromStorage(
                transcript.suggestedTitle, transcript.summaryText, transcript.actionItemsJson,
            )
        }
    }

    val searchState by produceState(
        initialValue = ReaderSearchState(),
        key1 = paragraphs,
        key2 = searchQuery,
        key3 = searchOpen,
    ) {
        val needle = if (searchOpen) searchQuery.trim() else ""
        if (needle.isEmpty() || paragraphs.isEmpty()) {
            value = ReaderSearchState()
            return@produceState
        }
        value = withContext(Dispatchers.Default) {
            val hits = findParagraphSearchHits(paragraphs.map { it.text }, needle)
            val grouped = HashMap<Int, MutableList<Pair<Int, IntRange>>>()
            hits.forEachIndexed { hitIdx, hit ->
                grouped.getOrPut(hit.paragraphIndex) { mutableListOf() }.add(hitIdx to hit.range)
            }
            ReaderSearchState(hits = hits, hitIndicesByParagraph = grouped)
        }
    }

    val safeActiveHitIndex = if (searchState.hits.isEmpty()) {
        0
    } else {
        activeHitIndex.coerceIn(0, searchState.hits.lastIndex)
    }

    LaunchedEffect(searchState.hits, safeActiveHitIndex, searchOpen) {
        if (searchOpen && searchState.hits.isNotEmpty()) {
            val hit = searchState.hits[safeActiveHitIndex]
            // LazyColumn item 0 is the metadata header; paragraphs start at index 1.
            listState.animateScrollToItem(index = hit.paragraphIndex + 1)
        }
    }

    val colors = MaterialTheme.colorScheme

    if (draft.jobId == transcript.id) {
        TranscriptEditor(
            draft = draft,
            savedText = transcript.transcriptText,
            fontSizeSp = fontSizeSp,
            onSave = {
                val text = draft.beginSave()
                if (text != null) {
                    scope.launch {
                        try {
                            onSaveText(text)
                            draft.clear()
                        } catch (_: SQLException) {
                            Toast.makeText(context, "Could not save. Your edits are still here.", Toast.LENGTH_LONG).show()
                        } finally {
                            draft.endSave()
                        }
                    }
                }
            },
            onClose = draft::clear,
        )
        return
    }

    val player = cachedAudioFile?.let { rememberAudioPlayer(it, playbackMemory) }

    // Below the player, so that opening and closing the chat does not interrupt playback.
    if (chatOpen) {
        LaunchedEffect(aiNotice) {
            // Seen here, so it is not announced after closing the chat.
            if (aiNotice?.task == AiTask.CHAT && !aiNotice.isSeen) onAiNoticeSeen()
        }
        TranscriptChatScreen(
            messages = chatMessages,
            question = chatQuestion,
            isAnswering = aiTask == AiTask.CHAT,
            error = aiNotice?.takeIf { it.task == AiTask.CHAT && !it.succeeded }?.message,
            modelName = chatModelName,
            durationSeconds = transcript.durationSeconds,
            player = player,
            onAsk = { question -> onAsk(transcript, question) },
            onCancel = onCancelAi,
            onClear = { onClearChat(transcript) },
            onClose = { chatOpen = false },
        )
        return
    }

    val positionMs = player?.currentPositionMs?.collectAsStateWithLifecycle()
    // Read only through derived state, so that a new position recomposes just the rows it changes.
    val activeParagraph = remember(paragraphs, positionMs) {
        derivedStateOf {
            val position = positionMs?.value ?: 0
            if (position > 0) activeParagraphIndex(paragraphs, position) else -1
        }
    }
    val isPlayerScrolledAway by remember {
        derivedStateOf { listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 600 }
    }

    // Ends when the chat opens, so that "Answer ready" does not come back after closing it.
    val noticeScope = rememberCoroutineScope()
    LaunchedEffect(aiNotice) {
        if (aiNotice == null || aiNotice.isSeen) return@LaunchedEffect
        if (aiNotice.succeeded) {
            when (aiNotice.task) {
                AiTask.SUMMARY -> summaryExpanded = true
                AiTask.TRANSLATION -> showTranslation = true
                AiTask.CHAT -> Unit
            }
        }
        // Null if Home already said all of it.
        val announcement = aiNotice.announcement()
        if (announcement != null) {
            // In its own coroutine: changing the notice restarts this effect.
            noticeScope.launch {
                if (aiNotice.task == AiTask.CHAT) {
                    val result = snackbarHostState.showSnackbar(announcement, "Open", duration = SnackbarDuration.Long)
                    if (result == SnackbarResult.ActionPerformed) chatOpen = onOpenChat()
                } else {
                    snackbarHostState.showSnackbar(announcement)
                }
            }
        }
        // An answer is only seen in the chat.
        if (aiNotice.task != AiTask.CHAT) onAiNoticeSeen() else if (!aiNotice.isAnnounced) onAiNoticeAnnounced()
    }

    if (shareOpen) {
        ExportSheet(
            isTranslation = isTranslationShown,
            onExport = ::shareFile,
            onShareText = ::shareText,
            onDismiss = { shareOpen = false },
        )
    }

    renamingSpeaker?.let { speakerId ->
        RenameSpeakerDialog(
            currentName = SpeakerNames.label(speakerId, speakerNames),
            onRename = { name -> onRenameSpeaker(transcript, speakerId, name) },
            onDismiss = { renamingSpeaker = null },
        )
    }

    if (confirmResume) {
        AlertDialog(
            onDismissRequest = { confirmResume = false },
            title = { Text("Replace the current text?") },
            text = { Text("Continuing rebuilds this transcript from the original transcription. Any edits, summary and translation will be lost.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmResume = false
                        onRetry(transcript, retryModelId)
                    },
                ) {
                    Text("Continue")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmResume = false }) {
                    Text("Cancel")
                }
            },
        )
    }

    if (renameOpen) {
        val trimmedDraft = renameDraft.trim()
        AlertDialog(
            onDismissRequest = { renameOpen = false },
            title = { Text("Rename transcript") },
            text = {
                OutlinedTextField(
                    value = renameDraft,
                    onValueChange = { renameDraft = it },
                    singleLine = true,
                    placeholder = { Text("Title") },
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        renameOpen = false
                        onRename(transcript, trimmedDraft)
                    },
                    enabled = trimmedDraft.isNotEmpty(),
                ) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(onClick = { renameOpen = false }) {
                    Text("Cancel")
                }
            },
        )
    }

    if (confirmRetranscribe) {
        var withSpeakers by remember { mutableStateOf(sttModels.speakersByDefault) }
        AlertDialog(
            onDismissRequest = { confirmRetranscribe = false },
            title = { Text("Re-transcribe audio?") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text("This replaces the current text and removes any summary and translation. Every part is transcribed and billed again, in the language selected in Settings.")
                    SpeakerChoice(models = sttModels, withSpeakers = withSpeakers, onChange = { withSpeakers = it })
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmRetranscribe = false
                        onRetranscribe(transcript, withSpeakers)
                    },
                ) {
                    Text("Re-transcribe")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmRetranscribe = false }) {
                    Text("Cancel")
                }
            },
        )
    }

    if (confirmRemoveAudio && cachedAudioFile != null) {
        val size = remember(cachedAudioFile) { formatMegabytes(cachedAudioFile.length()) }
        val source = if (isImportedAudio(cachedAudioFile)) {
            "This is the app's own copy, so the file you added stays where it is."
        } else {
            "This recording exists only in this app and cannot be brought back."
        }
        AlertDialog(
            onDismissRequest = { confirmRemoveAudio = false },
            title = { Text("Remove audio?") },
            text = {
                Text(
                    "This frees $size. The transcript, summary and chat stay, but you can no longer play the audio " +
                        "or transcribe it again. $source",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmRemoveAudio = false
                        onRemoveAudio(transcript)
                    },
                ) {
                    Text("Remove", color = colors.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmRemoveAudio = false }) {
                    Text("Cancel")
                }
            },
        )
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete transcript?") },
            text = { Text("This removes the transcript from your phone permanently.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDelete = false
                        onDelete(transcript)
                    },
                ) {
                    Text("Delete", color = colors.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) {
                    Text("Cancel")
                }
            },
        )
    }

    Scaffold(
        contentWindowInsets = ScaffoldDefaults.contentWindowInsets.withSideCutout(),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        floatingActionButton = {
            if (player != null && player.isPlaying && isPlayerScrolledAway) {
                SmallFloatingActionButton(
                    onClick = player::togglePlayback,
                    modifier = Modifier.semantics { contentDescription = "Pause" },
                ) {
                    PauseBarsIcon(color = LocalContentColor.current, modifier = Modifier.size(18.dp))
                }
            }
        },
        topBar = {
            TopAppBar(
                windowInsets = TopAppBarDefaults.windowInsets.withSideCutout(),
                title = {
                    Text(
                        text = transcript.title,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.clickable(onClickLabel = "Rename") {
                            renameDraft = transcript.title
                            renameOpen = true
                        },
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                        )
                    }
                },
                actions = {
                    if (transcript.transcriptText.isNotBlank()) {
                        IconButton(
                            onClick = {
                                if (searchOpen) {
                                    searchOpen = false
                                    searchQuery = ""
                                } else {
                                    searchOpen = true
                                }
                            },
                        ) {
                            Icon(
                                imageVector = if (searchOpen) Icons.Filled.Close else Icons.Filled.Search,
                                contentDescription = if (searchOpen) "Close search" else "Search",
                            )
                        }
                    }
                    Box {
                        IconButton(onClick = { menuOpen = true }) {
                            Icon(
                                imageVector = Icons.Filled.MoreVert,
                                contentDescription = "More options",
                            )
                        }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            DropdownMenuItem(
                                text = { Text("Rename") },
                                onClick = {
                                    menuOpen = false
                                    renameDraft = transcript.title
                                    renameOpen = true
                                },
                            )
                            if (transcript.transcriptText.isNotBlank()) {
                                DropdownMenuItem(
                                    text = { Text(if (isTranslationShown) "Edit original text" else "Edit text") },
                                    onClick = {
                                        menuOpen = false
                                        // LazyColumn item 0 is the metadata header.
                                        val cursor = if (isTranslationShown) {
                                            0
                                        } else {
                                            paragraphOffset(
                                                transcript.transcriptText,
                                                paragraphs.map { it.text },
                                                listState.firstVisibleItemIndex - 1,
                                            )
                                        }
                                        showTranslation = false
                                        draft.start(transcript.id, transcript.transcriptText, cursor)
                                    },
                                    enabled = canChangeText,
                                )
                            }
                            if (cachedAudioFile != null && transcript.status == JobStatus.COMPLETED.name) {
                                DropdownMenuItem(
                                    text = { Text("Remove audio") },
                                    onClick = {
                                        menuOpen = false
                                        confirmRemoveAudio = true
                                    },
                                    enabled = !isThisJobActive,
                                )
                            }
                            DropdownMenuItem(
                                text = { Text("Delete") },
                                onClick = {
                                    menuOpen = false
                                    confirmDelete = true
                                },
                                enabled = !isThisJobActive,
                                colors = MenuDefaults.itemColors(textColor = colors.error),
                            )
                        }
                    }
                },
            )
        },
        bottomBar = {
            BottomAppBar(
                windowInsets = BottomAppBarDefaults.windowInsets.withSideCutout(),
                actions = {
                    TextButton(
                        onClick = { fontSizeSp = (fontSizeSp - 2).coerceAtLeast(14) },
                        enabled = fontSizeSp > 14,
                    ) {
                        Text("A-")
                    }
                    TextButton(
                        onClick = { fontSizeSp = (fontSizeSp + 2).coerceAtMost(24) },
                        enabled = fontSizeSp < 24,
                    ) {
                        Text("A+")
                    }
                    IconButton(
                        onClick = { shareOpen = true },
                        enabled = transcript.transcriptText.isNotBlank(),
                    ) {
                        Icon(Icons.Filled.Share, contentDescription = "Share")
                    }
                    TextButton(
                        onClick = { exportLauncher.launch(TranscriptExporter.fileName(transcript.title, "txt")) },
                        enabled = transcript.transcriptText.isNotBlank(),
                    ) {
                        Text("Save .txt")
                    }
                },
                floatingActionButton = {
                    FilledTonalButton(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            val clipboard = context.getSystemService(ClipboardManager::class.java)
                            clipboard.setPrimaryClip(
                                ClipData.newPlainText(displayed.title, displayed.transcriptText),
                            )
                            scope.launch { snackbarHostState.showSnackbar("Copied to clipboard.") }
                        },
                        enabled = transcript.transcriptText.isNotBlank(),
                    ) {
                        Text("Copy")
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)
                .imePadding(),
        ) {
            AnimatedVisibility(visible = searchOpen) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        modifier = Modifier.weight(1f),
                        placeholder = { Text("Find in transcript") },
                        singleLine = true,
                        shape = RoundedCornerShape(28.dp),
                        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                        trailingIcon = {
                            if (searchQuery.isNotEmpty()) {
                                IconButton(onClick = { searchQuery = "" }) {
                                    Icon(Icons.Filled.Close, contentDescription = "Clear")
                                }
                            }
                        },
                    )
                    if (searchQuery.isNotBlank()) {
                        val hitCount = searchState.hits.size
                        Text(
                            text = if (hitCount == 0) "0/0" else "${safeActiveHitIndex + 1}/$hitCount",
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 4.dp),
                        )
                        IconButton(
                            onClick = {
                                if (hitCount > 0) {
                                    activeHitIndex = if (safeActiveHitIndex == 0) {
                                        hitCount - 1
                                    } else {
                                        safeActiveHitIndex - 1
                                    }
                                }
                            },
                            enabled = hitCount > 0,
                        ) {
                            Icon(Icons.Filled.KeyboardArrowUp, contentDescription = "Previous match")
                        }
                        IconButton(
                            onClick = {
                                if (hitCount > 0) {
                                    activeHitIndex = (safeActiveHitIndex + 1) % hitCount
                                }
                            },
                            enabled = hitCount > 0,
                        ) {
                            Icon(Icons.Filled.KeyboardArrowDown, contentDescription = "Next match")
                        }
                    }
                }
            }

            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                item(key = "meta") {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            text = buildMetadataSummary(transcript, modelDisplayName, wordCount),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )

                        if (transcript.errorMessage != null) {
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(16.dp),
                                colors = CardDefaults.cardColors(containerColor = colors.errorContainer),
                            ) {
                                Text(
                                    text = transcript.errorMessage,
                                    modifier = Modifier.padding(14.dp),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.onErrorContainer,
                                )
                            }
                        }

                        if (player != null) {
                            AudioPlayerCard(player)
                        }

                        if (canChooseSpeakers) {
                            SpeakerChoice(
                                models = sttModels,
                                withSpeakers = retryWithSpeakers,
                                onChange = { retrySpeakersChosen = it },
                            )
                        }

                        if (canRetry) {
                            Button(
                                onClick = {
                                    if (hasLiveSegments) {
                                        // Redoes and bills the whole recording, so confirm like Start over.
                                        confirmRetranscribe = true
                                        return@Button
                                    }
                                    scope.launch {
                                        val edited = withContext(Dispatchers.Default) {
                                            TranscriptAssembler.isEdited(transcript.transcriptText, loadChunks())
                                        }
                                        val losesAiResults = transcript.summaryText != null || transcript.translatedText != null
                                        if (edited || losesAiResults) confirmResume = true else onRetry(transcript, retryModelId)
                                    }
                                },
                                enabled = !isJobRunning && aiTask == null,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    retryLabel(
                                        status = transcript.status,
                                        completedChunks = transcript.completedChunks,
                                        totalChunks = transcript.totalChunks,
                                        hasLiveSegments = hasLiveSegments,
                                    ),
                                )
                            }
                        }

                        // The button above already starts live recordings over.
                        if (cachedAudioFile != null &&
                            !(canRetry && hasLiveSegments) &&
                            canTranscribeFromScratch(transcript.status, transcript.completedChunks)
                        ) {
                            TextButton(
                                onClick = { confirmRetranscribe = true },
                                enabled = !isJobRunning && aiTask == null,
                                contentPadding = PaddingValues(0.dp),
                            ) {
                                Text(if (canRetry) "Start over" else "Re-transcribe")
                            }
                        }

                        if (transcript.transcriptText.isNotBlank()) {
                            AiActionChips(
                                runningTask = aiTask,
                                hasSummary = transcript.summaryText != null,
                                hasTranslation = translation != null,
                                enabled = canChangeText,
                                onStart = { task -> onStartAi(transcript, task) },
                                onOpenChat = { chatOpen = onOpenChat() },
                                onCancel = onCancelAi,
                            )
                        }

                        summary?.let { content ->
                            SummaryCard(
                                summary = content,
                                currentTitle = transcript.title,
                                modelId = transcript.summaryModelId,
                                cost = transcript.summaryCost,
                                expanded = summaryExpanded,
                                onToggle = { summaryExpanded = !summaryExpanded },
                                onCopy = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(
                                        ClipData.newPlainText(transcript.title, TranscriptExporter.summaryToText(content)),
                                    )
                                    scope.launch { snackbarHostState.showSnackbar("Summary copied.") }
                                },
                                onUseTitle = { title -> onRename(transcript, title) },
                            )
                        }

                        if (translation != null) {
                            TranslationToggle(
                                showTranslation = isTranslationShown,
                                onChange = { showTranslation = it },
                            )
                        }
                    }
                }

                if (transcript.transcriptText.isBlank()) {
                    item(key = "empty") {
                        Text(
                            text = "No transcript text yet.",
                            style = MaterialTheme.typography.bodyLarge,
                            color = colors.onSurfaceVariant,
                        )
                    }
                } else {
                    itemsIndexed(
                        items = paragraphs,
                        key = { index, _ -> "p-$index" },
                        contentType = { _, _ -> "paragraph" },
                    ) { index, paragraph ->
                        val hitEntries = searchState.hitIndicesByParagraph[index].orEmpty()
                        val highlighted = remember(paragraph.text, hitEntries, safeActiveHitIndex, colors) {
                            buildAnnotatedString {
                                append(paragraph.text)
                                val normalStyle = SpanStyle(
                                    background = colors.primaryContainer,
                                    color = colors.onPrimaryContainer,
                                    fontWeight = FontWeight.Medium,
                                )
                                val activeStyle = SpanStyle(
                                    background = colors.primary,
                                    color = colors.onPrimary,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                for ((hitIdx, range) in hitEntries) {
                                    // Hits for the previous paragraphs can stay on screen for a moment.
                                    if (range.last >= paragraph.text.length) continue
                                    addStyle(
                                        if (hitIdx == safeActiveHitIndex) activeStyle else normalStyle,
                                        range.first,
                                        range.last + 1,
                                    )
                                }
                            }
                        }
                        val isActive by remember(activeParagraph, index) {
                            derivedStateOf { activeParagraph.value == index }
                        }
                        TranscriptParagraph(
                            text = highlighted,
                            startSeconds = paragraph.startSeconds,
                            speaker = paragraph.speakerId?.let { SpeakerNames.label(it, speakerNames) },
                            isActive = isActive,
                            fontSizeSp = fontSizeSp,
                            onPlay = if (player != null && player.error == null && paragraph.startSeconds != null) {
                                { player.playFrom((paragraph.startSeconds * 1000).toInt()) }
                            } else {
                                null
                            },
                            onRenameSpeaker = if (canRenameSpeakers && paragraph.speakerId != null) {
                                { renamingSpeaker = paragraph.speakerId }
                            } else {
                                null
                            },
                        )
                    }
                }

                item(key = "bottom-space") { Spacer(modifier = Modifier.height(16.dp)) }
            }
        }
    }
}

private fun buildMetadataSummary(
    entity: TranscriptEntity,
    modelDisplayName: String,
    wordCount: Int,
): String {
    val parts = mutableListOf<String>()
    if (entity.durationSeconds > 0.0) {
        parts += formatDuration(entity.durationSeconds)
    }
    parts += modelDisplayName
    if (wordCount > 0) {
        val formatted = NumberFormat.getIntegerInstance(Locale.getDefault()).format(wordCount)
        parts += if (wordCount == 1) "1 word" else "$formatted words"
    }
    if (entity.status != JobStatus.COMPLETED.name) {
        parts += when (entity.status) {
            JobStatus.RECORDED.name -> "Saved"
            JobStatus.RUNNING.name -> "Running (${entity.completedChunks}/${entity.totalChunks})"
            JobStatus.PARTIAL.name -> "Partial (${entity.completedChunks}/${entity.totalChunks})"
            JobStatus.CANCELLED.name -> "Cancelled"
            else -> "Failed"
        }
    }
    entity.totalCost?.let { parts += formatCost(it) }
    return parts.joinToString(" · ")
}
