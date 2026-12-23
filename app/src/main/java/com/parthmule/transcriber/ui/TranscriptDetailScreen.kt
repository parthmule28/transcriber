package com.parthmule.transcriber.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.parthmule.transcriber.data.CuratedSttModels
import com.parthmule.transcriber.storage.JobStatus
import com.parthmule.transcriber.storage.TranscriptEntity
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TranscriptDetailScreen(
    transcript: TranscriptEntity,
    isJobRunning: Boolean,
    onBack: () -> Unit,
    onRetry: (TranscriptEntity) -> Unit,
    onDelete: (TranscriptEntity) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    var confirmDelete by remember { mutableStateOf(false) }

    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/plain"),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val saved = withContext(Dispatchers.IO) {
                    try {
                        context.contentResolver.openOutputStream(uri)?.use { stream ->
                            stream.write(transcript.transcriptText.toByteArray(Charsets.UTF_8))
                        } != null
                    } catch (_: Exception) {
                        false
                    }
                }
                snackbarHostState.showSnackbar(
                    if (saved) "Transcript exported." else "Could not save transcript file.",
                )
            }
        }
    }

    val modelDisplayName = remember(transcript.modelId) {
        CuratedSttModels.ALL.firstOrNull { it.id == transcript.modelId }?.displayName
            ?: transcript.modelId
    }
    val canRetry = transcript.status != JobStatus.COMPLETED.name &&
        transcript.status != JobStatus.RUNNING.name &&
        transcript.cachedAudioPath?.let { File(it).isFile } == true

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
                    Text("Delete", color = MaterialTheme.colorScheme.error)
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
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = transcript.title,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        fontWeight = FontWeight.SemiBold,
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
                    IconButton(onClick = { confirmDelete = true }) {
                        Icon(
                            imageVector = Icons.Filled.Delete,
                            contentDescription = "Delete",
                        )
                    }
                },
            )
        },
        bottomBar = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = {
                        val clipboard = context.getSystemService(ClipboardManager::class.java)
                        clipboard.setPrimaryClip(
                            ClipData.newPlainText(transcript.title, transcript.transcriptText),
                        )
                        scope.launch { snackbarHostState.showSnackbar("Copied to clipboard.") }
                    },
                    enabled = transcript.transcriptText.isNotBlank(),
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Copy")
                }

                OutlinedButton(
                    onClick = {
                        val sendIntent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_SUBJECT, transcript.title)
                            putExtra(Intent.EXTRA_TEXT, transcript.transcriptText)
                        }
                        context.startActivity(Intent.createChooser(sendIntent, "Share transcript"))
                    },
                    enabled = transcript.transcriptText.isNotBlank(),
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Share")
                }

                OutlinedButton(
                    onClick = { exportLauncher.launch(suggestTxtFilename(transcript.title)) },
                    enabled = transcript.transcriptText.isNotBlank(),
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Save .txt")
                }
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = buildMetadataSummary(transcript, modelDisplayName),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (transcript.errorMessage != null) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                    ),
                ) {
                    Text(
                        text = transcript.errorMessage,
                        modifier = Modifier.padding(14.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                    )
                }
            }

            if (canRetry) {
                Button(
                    onClick = { onRetry(transcript) },
                    enabled = !isJobRunning,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        if (transcript.completedChunks > 0) {
                            "Resume (${transcript.completedChunks}/${transcript.totalChunks} done)"
                        } else {
                            "Retry Transcription"
                        },
                    )
                }
            }

            SelectionContainer {
                Text(
                    text = transcript.transcriptText.ifBlank { "No transcript text yet." },
                    style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 26.sp),
                    color = MaterialTheme.colorScheme.onBackground,
                )
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

private fun buildMetadataSummary(entity: TranscriptEntity, modelDisplayName: String): String {
    val parts = mutableListOf<String>()
    if (entity.durationSeconds > 0.0) {
        parts += formatDuration(entity.durationSeconds)
    }
    parts += modelDisplayName
    parts += when (entity.status) {
        JobStatus.COMPLETED.name -> "Complete"
        JobStatus.RUNNING.name -> "Running (${entity.completedChunks}/${entity.totalChunks})"
        JobStatus.PARTIAL.name -> "Partial (${entity.completedChunks}/${entity.totalChunks})"
        JobStatus.CANCELLED.name -> "Cancelled"
        else -> "Failed"
    }
    entity.totalCost?.let { parts += String.format("$%.4f", it) }
    return parts.joinToString(" · ")
}

private fun suggestTxtFilename(title: String): String {
    val withoutExtension = title.substringBeforeLast('.', missingDelimiterValue = title)
    val sanitized = withoutExtension.replace(Regex("[^A-Za-z0-9._ -]"), "_").trim().ifEmpty { "transcript" }
    return "$sanitized.txt"
}

internal fun formatDuration(seconds: Double): String {
    val totalSeconds = seconds.toLong().coerceAtLeast(0L)
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val secs = totalSeconds % 60L
    return if (hours > 0L) {
        String.format("%d:%02d:%02d", hours, minutes, secs)
    } else {
        String.format("%d:%02d", minutes, secs)
    }
}
