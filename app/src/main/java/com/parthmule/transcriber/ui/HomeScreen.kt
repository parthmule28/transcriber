package com.parthmule.transcriber.ui

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.parthmule.transcriber.service.ActiveJobState
import com.parthmule.transcriber.storage.JobStatus
import com.parthmule.transcriber.storage.TranscriptSummary

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    sharedAudioUri: Uri?,
    hasApiKey: Boolean,
    zdrAcknowledged: Boolean,
    activeJob: ActiveJobState?,
    transcripts: List<TranscriptSummary>,
    isStartingJob: Boolean,
    statusError: String?,
    onAudioSelected: (Uri) -> Unit,
    onClearSelectedAudio: () -> Unit,
    onStartTranscription: (Uri, String) -> Unit,
    onCancelTranscription: () -> Unit,
    onOpenTranscript: (String) -> Unit,
    onOpenSettings: () -> Unit,
) {
    val context = LocalContext.current
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val readyToTranscribe = hasApiKey && zdrAcknowledged

    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }

    val visibleTranscripts = remember(transcripts, activeJob?.jobId) {
        val activeId = activeJob?.jobId
        if (activeId == null) transcripts else transcripts.filterNot { it.id == activeId }
    }
    val canSearch = visibleTranscripts.size >= 3
    val filteredTranscripts = remember(visibleTranscripts, searchQuery, searchOpen, canSearch) {
        val query = if (canSearch && searchOpen) searchQuery.trim() else ""
        if (query.isEmpty()) {
            visibleTranscripts
        } else {
            visibleTranscripts.filter { item ->
                item.title.contains(query, ignoreCase = true) ||
                    item.previewText.contains(query, ignoreCase = true)
            }
        }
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

    val colors = MaterialTheme.colorScheme

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeTopAppBar(
                title = { Text("Transcriber") },
                actions = {
                    if (canSearch) {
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
                    IconButton(onClick = onOpenSettings) {
                        Icon(
                            imageVector = Icons.Filled.Settings,
                            contentDescription = "Settings",
                        )
                    }
                },
                scrollBehavior = scrollBehavior,
            )
        },
        floatingActionButton = {
            if (activeJob == null && !isStartingJob) {
                ExtendedFloatingActionButton(
                    onClick = { audioPickerLauncher.launch(arrayOf("audio/*")) },
                    icon = { Icon(Icons.Filled.Add, contentDescription = null) },
                    text = { Text("Import audio") },
                )
            }
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (canSearch && searchOpen) {
                item(key = "search") {
                    AnimatedVisibility(visible = true) {
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            modifier = Modifier.fillMaxWidth(),
                            placeholder = { Text("Search recordings") },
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
                val resolvedTitle = displayName ?: sharedAudioUri.lastPathSegment ?: "Audio recording"
                item(key = "selected") {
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
                            }
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (readyToTranscribe) {
                                    Button(
                                        onClick = { onStartTranscription(sharedAudioUri, resolvedTitle) },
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

            if (activeJob != null) {
                item(key = "active-${activeJob.jobId}") {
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

            if (visibleTranscripts.isEmpty() && activeJob == null) {
                item(key = "empty") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 72.dp, horizontal = 24.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "No transcripts yet.\nTap Import audio or share a recording from Voice Recorder or WhatsApp.",
                            style = MaterialTheme.typography.bodyLarge,
                            color = colors.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            } else if (filteredTranscripts.isEmpty() && visibleTranscripts.isNotEmpty()) {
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
            } else {
                items(
                    items = filteredTranscripts,
                    key = { it.id },
                    contentType = { "summary" },
                ) { item ->
                    TranscriptSummaryCard(
                        item = item,
                        onClick = { onOpenTranscript(item.id) },
                    )
                }
            }

            item(key = "fab-spacer") { Spacer(modifier = Modifier.height(88.dp)) }
        }
    }
}

@Composable
private fun TranscriptSummaryCard(
    item: TranscriptSummary,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = colors.surfaceContainerLow),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = item.title,
                style = MaterialTheme.typography.titleMedium,
                color = colors.onSurface,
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
