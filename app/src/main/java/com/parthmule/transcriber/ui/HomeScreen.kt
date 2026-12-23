package com.parthmule.transcriber.ui

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.parthmule.transcriber.service.ActiveJobState
import com.parthmule.transcriber.storage.JobStatus
import com.parthmule.transcriber.storage.TranscriptEntity

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    sharedAudioUri: Uri?,
    hasApiKey: Boolean,
    zdrAcknowledged: Boolean,
    activeJob: ActiveJobState?,
    transcripts: List<TranscriptEntity>,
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
    val readyToTranscribe = hasApiKey && zdrAcknowledged
    val visibleTranscripts = remember(transcripts, activeJob?.jobId) {
        val activeId = activeJob?.jobId
        if (activeId == null) transcripts else transcripts.filterNot { it.id == activeId }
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

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "Transcriber",
                        fontWeight = FontWeight.SemiBold,
                    )
                },
                actions = {
                    IconButton(onClick = onOpenSettings) {
                        Icon(
                            imageVector = Icons.Filled.Settings,
                            contentDescription = "Settings",
                        )
                    }
                },
            )
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Pick an audio file or share a voice note from Samsung Voice Recorder or WhatsApp.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (!readyToTranscribe) {
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant,
                        ),
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = "One-time setup needed",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = if (!hasApiKey) {
                                    "Add your OpenRouter API key in Settings before transcribing."
                                } else {
                                    "Confirm Zero Data Retention (ZDR) in Settings before transcribing."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            OutlinedButton(onClick = onOpenSettings) {
                                Text("Open Settings")
                            }
                        }
                    }
                }
            }

            item {
                Button(
                    onClick = { audioPickerLauncher.launch(arrayOf("audio/*")) },
                    enabled = activeJob == null && !isStartingJob,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(58.dp),
                    shape = RoundedCornerShape(16.dp),
                ) {
                    Text(
                        text = "Choose Audio File",
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
            }

            if (statusError != null) {
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer,
                        ),
                    ) {
                        Text(
                            text = statusError,
                            modifier = Modifier.padding(14.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                    }
                }
            }

            if (sharedAudioUri != null && activeJob == null) {
                val resolvedTitle = displayName ?: sharedAudioUri.lastPathSegment ?: "Audio recording"
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant,
                        ),
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = "Selected audio",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Text(
                                text = resolvedTitle,
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.Medium,
                            )
                            if (isStartingJob) {
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                Text(
                                    text = "Loading audio file…",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            } else if (!readyToTranscribe) {
                                Text(
                                    text = "Finish setup in Settings (API key + ZDR) to transcribe.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
                                    Text("Clear")
                                }
                            }
                        }
                    }
                }
            }

            if (activeJob != null) {
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant,
                        ),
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
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Transcribing",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                    Text(
                                        text = activeJob.title,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                TextButton(onClick = onCancelTranscription) {
                                    Text("Cancel")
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
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.weight(1f),
                                )
                                if (activeJob.totalChunks > 0) {
                                    Text(
                                        text = "${activeJob.completedChunks}/${activeJob.totalChunks} done",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }

                            if (activeJob.liveTranscript.isNotBlank()) {
                                Text(
                                    text = activeJob.liveTranscript,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 5,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }

            item {
                Text(
                    text = "Recent Transcripts",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }

            if (visibleTranscripts.isEmpty() && activeJob == null) {
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    ) {
                        Text(
                            text = "No transcripts yet. Choose a file to get started.",
                            modifier = Modifier.padding(20.dp),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            } else if (visibleTranscripts.isEmpty()) {
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    ) {
                        Text(
                            text = "Your active transcript will appear here when finished.",
                            modifier = Modifier.padding(20.dp),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            } else {
                items(visibleTranscripts, key = { it.id }) { item ->
                    TranscriptHistoryCard(
                        entity = item,
                        onClick = { onOpenTranscript(item.id) },
                    )
                }
            }

            item { Spacer(modifier = Modifier.height(20.dp)) }
        }
    }
}

@Composable
private fun TranscriptHistoryCard(
    entity: TranscriptEntity,
    onClick: () -> Unit,
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = entity.title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val statusLabel = when (entity.status) {
                JobStatus.COMPLETED.name -> "Complete"
                JobStatus.RUNNING.name -> "Running (${entity.completedChunks}/${entity.totalChunks})"
                JobStatus.PARTIAL.name -> "Partial (${entity.completedChunks}/${entity.totalChunks})"
                JobStatus.CANCELLED.name -> "Cancelled"
                else -> "Failed"
            }
            val meta = buildString {
                if (entity.durationSeconds > 0.0) {
                    append(formatDuration(entity.durationSeconds))
                    append(" · ")
                }
                append(statusLabel)
                entity.totalCost?.let { append(String.format(" · $%.4f", it)) }
            }
            Text(
                text = meta,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            if (entity.transcriptText.isNotBlank()) {
                Text(
                    text = entity.transcriptText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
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
