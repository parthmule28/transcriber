package com.parthmule.transcriber.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.SuggestionChip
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.parthmule.transcriber.domain.Citations
import com.parthmule.transcriber.storage.TranscriptChatMessageEntity
import kotlinx.coroutines.delay

private const val MAX_QUESTION_CHARS = 2_000
private const val HOLD_QUESTION_MS = 300L

private val STARTERS = listOf(
    "Main takeaways" to "What are the main takeaways?",
    "List action items" to "List the action items, with who and by when if stated.",
    "Draft a WhatsApp update" to "Draft a short WhatsApp message that tells someone what was said.",
    "Key dates & numbers" to "What are the key dates and numbers?",
)

/**
 * The saved chat about a transcript, filling the screen. Closing it does not stop a running question.
 *
 * @param messages null until loaded
 * @param question the question being answered, or the last one if it failed
 * @param error why [question] failed
 * @param player plays the cited times, or null without audio
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TranscriptChatScreen(
    messages: List<TranscriptChatMessageEntity>?,
    question: String?,
    isAnswering: Boolean,
    error: String?,
    modelName: String,
    durationSeconds: Double,
    player: AudioPlayerController?,
    onAsk: (String) -> Unit,
    onCancel: () -> Unit,
    onClear: () -> Unit,
    onClose: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var input by rememberSaveable { mutableStateOf("") }
    var confirmClear by rememberSaveable { mutableStateOf(false) }
    val hasChat = !messages.isNullOrEmpty() || question != null

    BackHandler(onBack = onClose)

    // Material leaves out the camera cutout, which covers the side of the screen in landscape.
    val cutout = WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal)
    Scaffold(
        contentWindowInsets = ScaffoldDefaults.contentWindowInsets.union(cutout),
        topBar = {
            TopAppBar(
                windowInsets = TopAppBarDefaults.windowInsets.union(cutout),
                title = {
                    Column {
                        Text("Ask AI")
                        val cost = messages.orEmpty().mapNotNull { it.cost }
                        Text(
                            text = listOfNotNull(
                                modelName,
                                if (cost.isEmpty()) null else "${formatCost(cost.sum())} so far",
                            ).joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onClose) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    if (player != null && player.isPlaying) {
                        IconButton(
                            onClick = player::togglePlayback,
                            modifier = Modifier.semantics { contentDescription = "Pause" },
                        ) {
                            PauseBarsIcon(color = colors.onSurface, modifier = Modifier.size(18.dp))
                        }
                    }
                    if (hasChat) {
                        TextButton(onClick = { confirmClear = true }) { Text("Clear chat") }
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
            ChatMessages(
                messages = messages,
                question = question,
                isAnswering = isAnswering,
                error = error,
                modelName = modelName,
                durationSeconds = durationSeconds,
                player = player,
                onAsk = onAsk,
                onCancel = onCancel,
                modifier = Modifier.weight(1f),
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it.take(MAX_QUESTION_CHARS) },
                    modifier = Modifier.weight(1f),
                    placeholder = { Text("Ask about this recording") },
                    shape = RoundedCornerShape(28.dp),
                    maxLines = 4,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                )
                FilledIconButton(
                    onClick = {
                        onAsk(input.trim())
                        input = ""
                    },
                    enabled = input.isNotBlank() && !isAnswering && messages != null,
                    modifier = Modifier
                        .padding(bottom = 4.dp)
                        .size(48.dp),
                ) {
                    Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send")
                }
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear this chat?") },
            text = { Text("This deletes every question and answer about this transcript.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmClear = false
                        onClear()
                    },
                ) {
                    Text("Clear", color = colors.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun ChatMessages(
    messages: List<TranscriptChatMessageEntity>?,
    question: String?,
    isAnswering: Boolean,
    error: String?,
    modelName: String,
    durationSeconds: Double,
    player: AudioPlayerController?,
    onAsk: (String) -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier,
) {
    val listState = rememberLazyListState()
    val count = messages?.size

    // The question is done slightly before its saved messages arrive, so it stays until they do.
    var held by remember { mutableStateOf<Pair<String, Int?>?>(null) }
    LaunchedEffect(question) {
        if (question != null) {
            held = question to count
        } else {
            delay(HOLD_QUESTION_MS)
            held = null
        }
    }
    val shownQuestion = question ?: held?.takeIf { it.second == count }?.first

    LaunchedEffect(count, shownQuestion) {
        if (count == null) return@LaunchedEffect
        // A new answer is shown from its question on, since its start matters more than its end.
        val newest = if (shownQuestion != null) count else messages.indexOfLast { it.role == "user" }
        if (newest >= 0) listState.animateScrollToItem(newest)
    }

    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(messages.orEmpty(), key = { it.id }, contentType = { it.role }) { message ->
            if (message.role == "user") {
                QuestionBubble(message.content)
            } else {
                AnswerBubble(message.content, durationSeconds, player, isNewest = message.id == messages?.last()?.id)
            }
        }
        if (shownQuestion != null) {
            item(key = "question", contentType = "user") { QuestionBubble(shownQuestion) }
            item(key = "status") {
                if (isAnswering || question == null) {
                    AnsweringRow(onCancel)
                } else {
                    FailedRow(error ?: "This question was not answered.", onRetry = { onAsk(question) })
                }
            }
        }
        if (messages != null && messages.isEmpty() && shownQuestion == null) {
            item(key = "starters") { Starters(modelName, onAsk) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Starters(modelName: String, onAsk: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            text = "Ask anything about this recording. The transcript and this chat are sent to $modelName through " +
                "OpenRouter with zero data retention. Answers can be wrong, so check the times they cite.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            STARTERS.forEach { (label, question) ->
                SuggestionChip(onClick = { onAsk(question) }, label = { Text(label) })
            }
        }
    }
}

@Composable
private fun QuestionBubble(text: String) {
    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
        Surface(
            modifier = Modifier.widthIn(max = 320.dp),
            shape = RoundedCornerShape(20.dp, 20.dp, 4.dp, 20.dp),
            color = MaterialTheme.colorScheme.primaryContainer,
        ) {
            SelectionContainer {
                Text(
                    text = text,
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                )
            }
        }
    }
}

@Composable
private fun AnswerBubble(text: String, durationSeconds: Double, player: AudioPlayerController?, isNewest: Boolean) {
    val context = LocalContext.current
    val linkColor = MaterialTheme.colorScheme.primary
    val canPlay = player != null && player.error == null
    val linked = remember(text, durationSeconds, player, canPlay, linkColor) {
        if (player == null || !canPlay) {
            AnnotatedString(text)
        } else {
            linkTimes(text, durationSeconds, SpanStyle(linkColor, fontWeight = FontWeight.Medium), player::playFrom)
        }
    }
    Column(horizontalAlignment = Alignment.Start) {
        Surface(
            shape = RoundedCornerShape(20.dp, 20.dp, 20.dp, 4.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHighest,
        ) {
            SelectionContainer {
                Text(
                    text = linked,
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier
                        .semantics { if (isNewest) liveRegion = LiveRegionMode.Polite }
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                )
            }
        }
        TextButton(
            onClick = {
                context.getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText("Answer", text))
                // Newer versions of Android confirm this themselves.
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                    Toast.makeText(context, "Copied to clipboard.", Toast.LENGTH_SHORT).show()
                }
            },
        ) {
            Text("Copy")
        }
    }
}

private fun linkTimes(text: String, durationSeconds: Double, style: SpanStyle, onPlay: (Int) -> Unit) =
    buildAnnotatedString {
        append(text)
        for (citation in Citations.find(text, durationSeconds)) {
            addLink(
                LinkAnnotation.Clickable(
                    tag = "time",
                    styles = TextLinkStyles(style = style.copy(textDecoration = TextDecoration.Underline)),
                    linkInteractionListener = { onPlay(citation.seconds * 1000) },
                ),
                start = citation.range.first,
                end = citation.range.last + 1,
            )
        }
    }

@Composable
private fun AnsweringRow(onCancel: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
        Text(
            text = "Reading the transcript…",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        TextButton(onClick = onCancel) { Text("Cancel") }
    }
}

@Composable
private fun FailedRow(error: String, onRetry: () -> Unit) {
    Column {
        Text(
            text = error,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        TextButton(onClick = onRetry, contentPadding = PaddingValues(0.dp)) { Text("Try again") }
    }
}
