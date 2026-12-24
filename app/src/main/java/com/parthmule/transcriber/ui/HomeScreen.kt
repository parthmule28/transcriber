package com.parthmule.transcriber.ui

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.BottomAppBar
import androidx.compose.material3.BottomAppBarDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.parthmule.transcriber.data.SttModelChoice
import com.parthmule.transcriber.service.ActiveJobState
import com.parthmule.transcriber.service.AiNotice
import com.parthmule.transcriber.service.AiTask
import com.parthmule.transcriber.service.RecordingServiceState
import com.parthmule.transcriber.storage.JobStatus
import com.parthmule.transcriber.storage.TranscriptSummary

private const val SHORT_SCREEN_DP = 500

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HomeScreen(
    sharedAudioUri: Uri?,
    hasApiKey: Boolean,
    zdrAcknowledged: Boolean,
    activeJob: ActiveJobState?,
    activeRecordingId: String?,
    /** Null until loaded. */
    transcripts: List<TranscriptSummary>?,
    pendingDeleteIds: Set<String>,
    aiTasks: Map<String, AiTask>,
    aiNotices: Map<String, AiNotice>,
    snackbarHostState: SnackbarHostState,
    searchQuery: String,
    isStartingJob: Boolean,
    sttModels: SttModelChoice,
    updateAvailable: Boolean,
    statusError: String?,
    onSearchQueryChange: (String) -> Unit,
    onDeleteSelected: (List<String>) -> Unit,
    onShareSelected: (List<String>) -> Unit,
    onAudioSelected: (Uri) -> Unit,
    onClearSelectedAudio: () -> Unit,
    onStartTranscription: (uri: Uri, title: String, withSpeakers: Boolean) -> Unit,
    onCancelTranscription: () -> Unit,
    onStartRecording: () -> Unit,
    onStartLiveRecording: () -> Unit,
    onPauseRecording: () -> Unit,
    onResumeRecording: () -> Unit,
    onStopRecording: () -> Unit,
    onDiscardRecording: () -> Unit,
    onOpenTranscript: (String) -> Unit,
    onOpenSettings: () -> Unit,
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val listState = rememberLazyListState()
    val readyToTranscribe = hasApiKey && zdrAcknowledged

    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var confirmDiscard by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf<Set<String>>(emptySet()) }

    val isRecording = activeRecordingId != null
    val visibleTranscripts = remember(transcripts, activeJob?.jobId, activeRecordingId, pendingDeleteIds) {
        visibleTranscripts(transcripts.orEmpty(), activeJob?.jobId, activeRecordingId, pendingDeleteIds)
    }
    val visibleIdSet = remember(visibleTranscripts) { visibleTranscripts.map { it.id }.toSet() }
    val activeSelectedIds = remember(selectedIds, visibleIdSet) { selectedIds.intersect(visibleIdSet) }
    val isSelectionMode = activeSelectedIds.isNotEmpty()
    // In landscape, a large top bar would leave next to nothing for the list.
    @Suppress("ConfigurationScreenWidthHeight") // Picks a layout, does not size one.
    val isShort = LocalConfiguration.current.screenHeightDp < SHORT_SCREEN_DP
    // The selection bar stays, so it must not take part in scrolling.
    val canBarScroll = { !isSelectionMode }
    val scrollBehavior = if (isShort) {
        TopAppBarDefaults.enterAlwaysScrollBehavior(canScroll = canBarScroll)
    } else {
        TopAppBarDefaults.exitUntilCollapsedScrollBehavior(canScroll = canBarScroll)
    }
    val canSearch = visibleTranscripts.isNotEmpty() || searchQuery.isNotBlank()
    val filteredTranscripts = visibleTranscripts

    BackHandler(enabled = isSelectionMode) {
        selectedIds = emptySet()
    }

    val audioPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            onAudioSelected(uri)
        }
    }

    val displayName = remember(sharedAudioUri) {
        sharedAudioUri?.let { uri -> resolveDisplayName(context.contentResolver, uri) }
    }

    // Kept here because the card leaves the composition when it is scrolled away.
    var speakersChosen by rememberSaveable(sharedAudioUri?.toString()) { mutableStateOf<Boolean?>(null) }

    val topCards = listOfNotNull(
        statusError?.let { "error $it" },
        sharedAudioUri?.takeIf { activeJob == null }?.let { "shared $it" },
        activeRecordingId?.let { "recording $it" },
        activeJob?.let { "job ${it.jobId}" },
    )
    var knownTopCards by rememberSaveable { mutableStateOf(emptyList<String>()) }
    LaunchedEffect(topCards) {
        // The list keeps its place when a card is added above it, which would hide the new card.
        // Not animated, so that a scroll in progress cannot stop it.
        if (!knownTopCards.containsAll(topCards)) listState.requestScrollToItem(0)
        knownTopCards = topCards
    }

    val colors = MaterialTheme.colorScheme

    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text("Discard recording?") },
            text = { Text("This recording will be deleted without saving.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDiscard = false
                        onDiscardRecording()
                    },
                ) {
                    Text("Discard", color = colors.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDiscard = false }) {
                    Text("Keep recording")
                }
            },
        )
    }

    Scaffold(
        contentWindowInsets = ScaffoldDefaults.contentWindowInsets.withSideCutout(),
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            val topBarInsets = TopAppBarDefaults.windowInsets.withSideCutout()
            if (isSelectionMode) {
                val allSelected = activeSelectedIds.size == visibleTranscripts.size && visibleTranscripts.isNotEmpty()
                TopAppBar(
                    windowInsets = topBarInsets,
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = colors.surfaceContainerHigh,
                    ),
                    navigationIcon = {
                        IconButton(onClick = { selectedIds = emptySet() }) {
                            Icon(Icons.Filled.Close, contentDescription = "Exit selection")
                        }
                    },
                    title = { Text("${activeSelectedIds.size} selected") },
                    actions = {
                        TextButton(
                            onClick = {
                                selectedIds = if (allSelected) emptySet() else visibleIdSet
                            },
                        ) {
                            Text(if (allSelected) "Clear" else "Select all")
                        }
                        IconButton(
                            onClick = {
                                val ids = activeSelectedIds.toList()
                                selectedIds = emptySet()
                                onShareSelected(ids)
                            },
                        ) {
                            Icon(Icons.Filled.Share, contentDescription = "Share selected")
                        }
                        IconButton(
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                val ids = activeSelectedIds.toList()
                                selectedIds = emptySet()
                                onDeleteSelected(ids)
                            },
                        ) {
                            Icon(
                                Icons.Filled.Delete,
                                contentDescription = "Delete selected",
                                tint = colors.error,
                            )
                        }
                    },
                )
            } else {
                val actions: @Composable RowScope.() -> Unit = {
                    if (canSearch) {
                        IconButton(
                            onClick = {
                                if (searchOpen) {
                                    searchOpen = false
                                    onSearchQueryChange("")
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
                    IconButton(onClick = onOpenSettings) {
                        BadgedBox(badge = { if (updateAvailable) Badge() }) {
                            Icon(
                                imageVector = Icons.Filled.Settings,
                                contentDescription = if (updateAvailable) {
                                    "Settings, update available"
                                } else {
                                    "Settings"
                                },
                            )
                        }
                    }
                }
                if (isShort) {
                    TopAppBar(
                        title = { Text("Transcriber") },
                        actions = actions,
                        windowInsets = topBarInsets,
                        scrollBehavior = scrollBehavior,
                    )
                } else {
                    LargeTopAppBar(
                        title = { Text("Transcriber") },
                        actions = actions,
                        windowInsets = topBarInsets,
                        scrollBehavior = scrollBehavior,
                    )
                }
            }
        },
        bottomBar = {
            if (!isSelectionMode && activeJob == null && !isRecording && !isStartingJob) {
                CreateBar(
                    onAddFile = { audioPickerLauncher.launch(arrayOf("audio/*")) },
                    onRecord = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onStartRecording()
                    },
                    onLive = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        if (readyToTranscribe) onStartLiveRecording() else onOpenSettings()
                    },
                )
            }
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
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = onSearchQueryChange,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    placeholder = { Text("Search titles or transcript text") },
                    singleLine = true,
                    shape = RoundedCornerShape(28.dp),
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { onSearchQueryChange("") }) {
                                Icon(Icons.Filled.Close, contentDescription = "Clear")
                            }
                        }
                    },
                )
            }

            // An empty list would forget the scroll position restored after a rotation.
            if (transcripts != null) LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (statusError != null) {
                    item(key = "error") {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(20.dp),
                            colors = CardDefaults.cardColors(containerColor = colors.errorContainer),
                        ) {
                            Text(
                                text = statusError,
                                modifier = Modifier.padding(16.dp),
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.onErrorContainer,
                            )
                        }
                    }
                }

                if (sharedAudioUri != null && activeJob == null) {
                    item(key = "shared") {
                        val resolvedTitle = displayName ?: sharedAudioUri.lastPathSegment ?: "Audio recording"
                        val withSpeakers = speakersChosen ?: sttModels.speakersByDefault
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(20.dp),
                            colors = CardDefaults.cardColors(containerColor = colors.secondaryContainer),
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Text(
                                    text = resolvedTitle,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = colors.onSecondaryContainer,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (isStartingJob) {
                                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                    Text(
                                        text = "Loading audio file…",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.onSecondaryContainer,
                                    )
                                } else if (!readyToTranscribe) {
                                    Text(
                                        text = "Finish setup in Settings to transcribe this file.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.onSecondaryContainer,
                                    )
                                } else {
                                    SpeakerChoice(
                                        models = sttModels,
                                        withSpeakers = withSpeakers,
                                        onChange = { speakersChosen = it },
                                    )
                                }
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    if (readyToTranscribe) {
                                        Button(
                                            onClick = { onStartTranscription(sharedAudioUri, resolvedTitle, withSpeakers) },
                                            enabled = !isStartingJob,
                                        ) {
                                            Text(if (isStartingJob) "Starting…" else "Transcribe")
                                        }
                                    } else {
                                        Button(onClick = onOpenSettings) {
                                            Text("Open Settings")
                                        }
                                    }
                                    TextButton(onClick = onClearSelectedAudio, enabled = !isStartingJob) {
                                        Text("Dismiss")
                                    }
                                }
                            }
                        }
                    }
                }

                if (isRecording) {
                    item(key = "recording") {
                        ActiveRecordingCard(
                            onPause = onPauseRecording,
                            onResume = onResumeRecording,
                            onStop = onStopRecording,
                            onDiscard = { elapsedMillis ->
                                if (elapsedMillis > 5_000L) {
                                    confirmDiscard = true
                                } else {
                                    onDiscardRecording()
                                }
                            },
                        )
                    }
                }

                if (activeJob != null) {
                    item(key = "job") {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(20.dp),
                            colors = CardDefaults.cardColors(containerColor = colors.primaryContainer),
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = activeJob.title,
                                        style = MaterialTheme.typography.titleMedium,
                                        color = colors.onPrimaryContainer,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    TextButton(onClick = onCancelTranscription) {
                                        Text("Cancel", color = colors.onPrimaryContainer)
                                    }
                                }

                                if (activeJob.totalChunks > 0) {
                                    val progress = (activeJob.completedChunks.toFloat() / activeJob.totalChunks.toFloat())
                                        .coerceIn(0f, 1f)
                                    LinearProgressIndicator(
                                        progress = { progress },
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                } else {
                                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = activeJob.statusLine,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.onPrimaryContainer,
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (activeJob.totalChunks > 0) {
                                        Text(
                                            text = "${activeJob.completedChunks} of ${activeJob.totalChunks}",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = colors.onPrimaryContainer,
                                        )
                                    }
                                }

                                if (activeJob.liveTranscript.isNotBlank()) {
                                    Text(
                                        text = activeJob.liveTranscript,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = colors.onPrimaryContainer,
                                        maxLines = 4,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }

                if (!readyToTranscribe) {
                    item(key = "setup") {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(20.dp),
                            colors = CardDefaults.cardColors(containerColor = colors.surfaceContainerHigh),
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = "Finish setup",
                                    style = MaterialTheme.typography.titleSmall,
                                )
                                Text(
                                    text = if (!hasApiKey) {
                                        "Add your OpenRouter API key in Settings to start transcribing."
                                    } else {
                                        "Confirm Zero Data Retention (ZDR) in Settings to start transcribing."
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.onSurfaceVariant,
                                )
                                TextButton(
                                    onClick = onOpenSettings,
                                    contentPadding = PaddingValues(0.dp),
                                ) {
                                    Text("Open Settings")
                                }
                            }
                        }
                    }
                }

                if (visibleTranscripts.isEmpty() && searchQuery.isNotBlank()) {
                    item(key = "no-results") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 48.dp, horizontal = 24.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "No matching recordings",
                                style = MaterialTheme.typography.bodyLarge,
                                color = colors.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                } else if (visibleTranscripts.isEmpty() && activeJob == null && !isRecording) {
                    item(key = "empty") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 72.dp, horizontal = 24.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "No recordings yet.\nTap Record, Add file, or share a voice note from WhatsApp.",
                                style = MaterialTheme.typography.bodyLarge,
                                color = colors.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                } else {
                    items(
                        items = filteredTranscripts,
                        key = { it.id },
                        contentType = { "summary" },
                    ) { item ->
                        val isSelected = item.id in activeSelectedIds
                        TranscriptSummaryCard(
                            item = item,
                            aiTask = aiTasks[item.id],
                            aiNotice = aiNotices[item.id],
                            isSelectionMode = isSelectionMode,
                            isSelected = isSelected,
                            onClick = {
                                if (isSelectionMode) {
                                    selectedIds = if (isSelected) selectedIds - item.id else selectedIds + item.id
                                } else {
                                    onOpenTranscript(item.id)
                                }
                            },
                            onLongClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                selectedIds = if (isSelected) selectedIds - item.id else selectedIds + item.id
                            },
                        )
                    }
                }
            }
        }
    }
}

/** The three ways to start a transcript. Widths follow label length so they fit a 360dp screen. */
@Composable
private fun CreateBar(
    onAddFile: () -> Unit,
    onRecord: () -> Unit,
    onLive: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    BottomAppBar(
        contentPadding = PaddingValues(horizontal = 12.dp),
        windowInsets = BottomAppBarDefaults.windowInsets.withSideCutout(),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CreateButton(
                label = "Add file",
                containerColor = colors.secondaryContainer,
                contentColor = colors.onSecondaryContainer,
                onClick = onAddFile,
                modifier = Modifier.weight(1.25f),
            ) {
                Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
            }
            CreateButton(
                label = "Record",
                containerColor = colors.secondaryContainer,
                contentColor = colors.onSecondaryContainer,
                onClick = onRecord,
                modifier = Modifier.weight(1.1f),
            ) {
                RecordDot(colors.onSecondaryContainer)
            }
            CreateButton(
                label = "Live",
                containerColor = colors.errorContainer,
                contentColor = colors.onErrorContainer,
                onClick = onLive,
                modifier = Modifier.weight(0.9f),
            ) {
                RecordDot(colors.error)
            }
        }
    }
}

@Composable
private fun CreateButton(
    label: String,
    containerColor: Color,
    contentColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: @Composable () -> Unit,
) {
    FilledTonalButton(
        onClick = onClick,
        modifier = modifier.heightIn(min = 48.dp),
        colors = ButtonDefaults.filledTonalButtonColors(
            containerColor = containerColor,
            contentColor = contentColor,
        ),
        contentPadding = PaddingValues(horizontal = 8.dp),
    ) {
        icon()
        Spacer(modifier = Modifier.width(8.dp))
        Text(text = label, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun RecordDot(color: Color) {
    Box(
        modifier = Modifier
            .size(10.dp)
            .background(color, CircleShape),
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TranscriptSummaryCard(
    item: TranscriptSummary,
    aiTask: AiTask?,
    aiNotice: AiNotice?,
    isSelectionMode: Boolean,
    isSelected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(20.dp)
    Surface(
        shape = shape,
        color = if (isSelected) colors.secondaryContainer else colors.surfaceContainerLow,
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick,
            ),
    ) {
        Row(
            modifier = Modifier.padding(
                start = if (isSelectionMode) 8.dp else 18.dp,
                end = 18.dp,
                top = 14.dp,
                bottom = 14.dp,
            ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (isSelectionMode) {
                Checkbox(
                    checked = isSelected,
                    onCheckedChange = { onClick() },
                    modifier = Modifier.padding(end = 6.dp),
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = if (isSelected) colors.onSecondaryContainer else colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )

                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val meta = buildString {
                        append(formatRelativeDate(item.updatedAtMillis))
                        if (item.durationSeconds > 0.0) {
                            append(" · ")
                            append(formatDuration(item.durationSeconds))
                        }
                        item.totalCost?.let {
                            append(" · ")
                            append(formatCost(it))
                        }
                    }
                    Text(
                        text = meta,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )

                    if (item.status != JobStatus.COMPLETED.name) {
                        val (label, color) = when (item.status) {
                            JobStatus.RECORDED.name ->
                                "Saved · Ready to transcribe" to colors.primary
                            JobStatus.RUNNING.name ->
                                "Running (${item.completedChunks}/${item.totalChunks})" to colors.primary
                            JobStatus.PARTIAL.name ->
                                "Partial (${item.completedChunks}/${item.totalChunks})" to colors.error
                            JobStatus.CANCELLED.name ->
                                "Cancelled" to colors.onSurfaceVariant
                            else ->
                                "Failed" to colors.error
                        }
                        Text(
                            text = "· $label",
                            style = MaterialTheme.typography.bodySmall,
                            color = color,
                        )
                    }
                }

                val aiLabel = aiTask?.runningLabel ?: aiNotice?.cardLabel()
                if (aiLabel != null) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (aiTask != null) {
                            CircularProgressIndicator(modifier = Modifier.size(12.dp), strokeWidth = 1.5.dp)
                        }
                        Text(
                            text = aiLabel,
                            style = MaterialTheme.typography.labelMedium,
                            color = if (aiTask == null && aiNotice?.succeeded == false) colors.error else colors.primary,
                        )
                    }
                }

                if (item.previewText.isNotBlank()) {
                    Text(
                        text = item.previewText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun ActiveRecordingCard(
    onPause: () -> Unit,
    onResume: () -> Unit,
    onStop: () -> Unit,
    onDiscard: (elapsedMillis: Long) -> Unit,
) {
    val activeRecording by RecordingServiceState.activeRecording.collectAsStateWithLifecycle()
    val recording = activeRecording ?: return
    val colors = MaterialTheme.colorScheme
    val transcriptScrollState = rememberScrollState()
    LaunchedEffect(recording.liveTranscript) {
        if (recording.liveTranscript.isNotBlank()) {
            transcriptScrollState.animateScrollTo(transcriptScrollState.maxValue)
        }
    }

    val badgeLabel = when {
        recording.isFinalizing -> "Finalizing…"
        recording.isPaused -> "Paused"
        recording.isLive -> "Live"
        else -> "Recording"
    }
    val indicatorColor = when {
        recording.isFinalizing -> colors.primary
        recording.isPaused -> colors.outline
        else -> colors.error
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = colors.surfaceContainerHigh),
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .background(indicatorColor, CircleShape),
                    )
                    Text(
                        text = badgeLabel,
                        style = MaterialTheme.typography.titleSmall,
                        color = if (recording.isPaused) colors.onSurfaceVariant else indicatorColor,
                    )
                }
                Text(
                    text = formatDuration(recording.elapsedMillis / 1000.0),
                    style = MaterialTheme.typography.headlineMedium,
                    color = colors.onSurface,
                )
            }

            if (recording.isFinalizing) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            val subStatus = recording.statusNote ?: if (recording.isLive) recording.liveStatus else null
            if (!subStatus.isNullOrBlank()) {
                Text(
                    text = subStatus,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            }

            LiveWaveform(
                amplitudes = recording.amplitudes,
                barColor = if (recording.isPaused) colors.outline else colors.error,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
            )

            if (recording.isLive && recording.liveTranscript.isNotBlank()) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = colors.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = recording.liveTranscript,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurface,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 180.dp)
                            .verticalScroll(transcriptScrollState)
                            .padding(12.dp),
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilledTonalButton(
                    enabled = !recording.isFinalizing,
                    onClick = if (recording.isPaused) onResume else onPause,
                ) {
                    Text(if (recording.isPaused) "Resume" else "Pause")
                }
                Button(
                    enabled = !recording.isFinalizing,
                    onClick = onStop,
                ) {
                    Text(if (recording.isFinalizing) "Saving…" else "Stop & Save")
                }
                Spacer(modifier = Modifier.weight(1f))
                TextButton(
                    enabled = !recording.isFinalizing,
                    onClick = { onDiscard(recording.elapsedMillis) },
                ) {
                    Text("Discard", color = colors.error)
                }
            }
        }
    }
}

@Composable
private fun LiveWaveform(
    amplitudes: List<Float>,
    barColor: Color,
    modifier: Modifier = Modifier,
) {
    val maxBars = 48
    Canvas(modifier = modifier) {
        val step = size.width / maxBars.toFloat()
        val barWidth = (step * 0.56f).coerceAtLeast(2f)
        val radius = CornerRadius(barWidth / 2f, barWidth / 2f)
        val offset = (maxBars - amplitudes.size).coerceAtLeast(0)
        for (i in 0 until maxBars) {
            val amp = if (i < offset) 0.06f else amplitudes[i - offset]
            val barHeight = (size.height * amp).coerceAtLeast(barWidth)
            val top = (size.height - barHeight) / 2f
            drawRoundRect(
                color = if (i < offset) barColor.copy(alpha = 0.25f) else barColor,
                topLeft = Offset(x = i * step + (step - barWidth) / 2f, y = top),
                size = Size(width = barWidth, height = barHeight),
                cornerRadius = radius,
            )
        }
    }
}

private fun resolveDisplayName(
    contentResolver: ContentResolver,
    uri: Uri,
): String? {
    return try {
        contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0) cursor.getString(index) else null
            } else {
                null
            }
        }
    } catch (_: SecurityException) {
        null
    }
}
