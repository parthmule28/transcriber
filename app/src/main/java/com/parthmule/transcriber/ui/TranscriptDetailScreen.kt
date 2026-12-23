package com.parthmule.transcriber.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomAppBar
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.parthmule.transcriber.data.CuratedSttModels
import com.parthmule.transcriber.storage.JobStatus
import com.parthmule.transcriber.storage.TranscriptEntity
import java.io.File
import java.text.NumberFormat
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class ReaderSearchState(
    val matchCount: Int = 0,
    val rangesByParagraph: Map<Int, List<IntRange>> = emptyMap(),
)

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
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var fontSizeSp by rememberSaveable { mutableIntStateOf(17) }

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
                    if (saved) "Transcript saved." else "Could not save transcript file.",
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

    val paragraphs by produceState(
        initialValue = emptyList<String>(),
        key1 = transcript.transcriptText,
    ) {
        value = withContext(Dispatchers.Default) {
            splitIntoDisplayParagraphs(transcript.transcriptText)
        }
    }

    val wordCount by produceState(
        initialValue = 0,
        key1 = transcript.transcriptText,
    ) {
        value = withContext(Dispatchers.Default) {
            countWords(transcript.transcriptText)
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
            var totalMatches = 0
            val byParagraph = HashMap<Int, List<IntRange>>()
            for (i in paragraphs.indices) {
                val ranges = findSearchMatchRanges(paragraphs[i], needle)
                if (ranges.isNotEmpty()) {
                    byParagraph[i] = ranges
                    totalMatches += ranges.size
                }
            }
            ReaderSearchState(matchCount = totalMatches, rangesByParagraph = byParagraph)
        }
    }

    val colors = MaterialTheme.colorScheme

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
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = transcript.title,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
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
            BottomAppBar(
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
                        onClick = {
                            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_SUBJECT, transcript.title)
                                putExtra(Intent.EXTRA_TEXT, transcript.transcriptText)
                            }
                            context.startActivity(Intent.createChooser(sendIntent, "Share transcript"))
                        },
                        enabled = transcript.transcriptText.isNotBlank(),
                    ) {
                        Icon(Icons.Filled.Share, contentDescription = "Share")
                    }
                    TextButton(
                        onClick = { exportLauncher.launch(suggestTxtFilename(transcript.title)) },
                        enabled = transcript.transcriptText.isNotBlank(),
                    ) {
                        Text("Save .txt")
                    }
                },
                floatingActionButton = {
                    FilledTonalButton(
                        onClick = {
                            val clipboard = context.getSystemService(ClipboardManager::class.java)
                            clipboard.setPrimaryClip(
                                ClipData.newPlainText(transcript.title, transcript.transcriptText),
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
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (searchOpen) {
                item(key = "search") {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            modifier = Modifier.fillMaxWidth(),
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
                            val matchLabel = when (searchState.matchCount) {
                                0 -> "No matches"
                                1 -> "1 match"
                                else -> "${searchState.matchCount} matches"
                            }
                            Text(
                                text = matchLabel,
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.onSurfaceVariant,
                                modifier = Modifier.padding(start = 8.dp),
                            )
                        }
                    }
                }
            }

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
                    val ranges = searchState.rangesByParagraph[index]
                    SelectionContainer {
                        if (ranges.isNullOrEmpty()) {
                            Text(
                                text = paragraph,
                                style = MaterialTheme.typography.bodyLarge.copy(
                                    fontSize = fontSizeSp.sp,
                                    lineHeight = (fontSizeSp * 1.6f).sp,
                                ),
                                color = colors.onBackground,
                            )
                        } else {
                            val highlighted = remember(
                                paragraph,
                                ranges,
                                colors.primaryContainer,
                                colors.onPrimaryContainer,
                            ) {
                                buildAnnotatedString {
                                    append(paragraph)
                                    val style = SpanStyle(
                                        background = colors.primaryContainer,
                                        color = colors.onPrimaryContainer,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    for (range in ranges) {
                                        addStyle(style, range.first, range.last + 1)
                                    }
                                }
                            }
                            Text(
                                text = highlighted,
                                style = MaterialTheme.typography.bodyLarge.copy(
                                    fontSize = fontSizeSp.sp,
                                    lineHeight = (fontSizeSp * 1.6f).sp,
                                ),
                                color = colors.onBackground,
                            )
                        }
                    }
                }
            }

            item(key = "bottom-space") { Spacer(modifier = Modifier.height(16.dp)) }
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
            JobStatus.RUNNING.name -> "Running (${entity.completedChunks}/${entity.totalChunks})"
            JobStatus.PARTIAL.name -> "Partial (${entity.completedChunks}/${entity.totalChunks})"
            JobStatus.CANCELLED.name -> "Cancelled"
            else -> "Failed"
        }
    }
    entity.totalCost?.let { parts += formatCost(it) }
    return parts.joinToString(" · ")
}

private fun suggestTxtFilename(title: String): String {
    val withoutExtension = title.substringBeforeLast('.', missingDelimiterValue = title)
    val sanitized = withoutExtension.replace(Regex("[^A-Za-z0-9._ -]"), "_").trim().ifEmpty { "transcript" }
    return "$sanitized.txt"
}
