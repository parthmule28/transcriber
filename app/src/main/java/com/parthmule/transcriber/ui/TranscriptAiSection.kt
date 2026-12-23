package com.parthmule.transcriber.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.parthmule.transcriber.data.CuratedChatModels
import com.parthmule.transcriber.domain.TranscriptSummaryContent
import com.parthmule.transcriber.service.AiTask

/** Starts summaries, translations and the chat; while one is running it can only be cancelled. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AiActionChips(
    runningTask: AiTask?,
    hasSummary: Boolean,
    hasTranslation: Boolean,
    enabled: Boolean,
    onStart: (AiTask) -> Unit,
    onOpenChat: () -> Unit,
    onCancel: () -> Unit,
) {
    val runningIcon = @Composable {
        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
    }

    @Composable
    fun ActionChip(task: AiTask, label: String, runningLabel: String) {
        val isRunning = runningTask == task
        AssistChip(
            onClick = { onStart(task) },
            label = { Text(if (isRunning) runningLabel else label) },
            enabled = enabled && runningTask == null,
            leadingIcon = if (isRunning) runningIcon else null,
        )
    }

    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        val isAnswering = runningTask == AiTask.CHAT
        AssistChip(
            onClick = onOpenChat,
            label = { Text(if (isAnswering) "Answering…" else "Ask AI") },
            // The chat can be opened again while it answers.
            enabled = isAnswering || (enabled && runningTask == null),
            leadingIcon = if (isAnswering) runningIcon else null,
        )
        ActionChip(AiTask.SUMMARY, if (hasSummary) "Regenerate" else "Summarize", "Summarizing…")
        ActionChip(AiTask.TRANSLATION, if (hasTranslation) "Translate again" else "Translate to English", "Translating…")
        if (runningTask != null) {
            TextButton(onClick = onCancel) { Text("Cancel") }
        }
    }
}

@Composable
internal fun SummaryCard(
    summary: TranscriptSummaryContent,
    currentTitle: String,
    modelId: String?,
    cost: Double?,
    expanded: Boolean,
    onToggle: () -> Unit,
    onCopy: () -> Unit,
    onUseTitle: (String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = colors.surfaceContainerLow),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(
                    role = Role.Button,
                    onClickLabel = if (expanded) "Collapse" else "Expand",
                    onClick = onToggle,
                )
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Summary & Action Items",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier
                    .weight(1f)
                    .semantics { heading() },
            )
            Icon(
                imageVector = if (expanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                contentDescription = null,
                tint = colors.onSurfaceVariant,
            )
        }
        AnimatedVisibility(visible = expanded) {
            Column(
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                SelectionContainer {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (summary.overview.isNotEmpty()) {
                            Text(text = summary.overview, style = MaterialTheme.typography.bodyMedium)
                        }
                        BulletSection("Key points", summary.keyPoints)
                        BulletSection("Action items", summary.actionItems)
                    }
                }
                Text(
                    text = listOfNotNull(
                        "AI-generated",
                        CuratedChatModels.byId(modelId)?.displayName ?: modelId,
                        cost?.let(::formatCost),
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
                Column {
                    val title = summary.suggestedTitle
                    if (title != null && title != currentTitle) {
                        TextButton(onClick = { onUseTitle(title) }, contentPadding = PaddingValues(0.dp)) {
                            Text("Use title: $title")
                        }
                    }
                    TextButton(onClick = onCopy, contentPadding = PaddingValues(0.dp)) {
                        Text("Copy summary")
                    }
                }
            }
        }
    }
}

@Composable
private fun BulletSection(heading: String, items: List<String>) {
    if (items.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = heading,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
        )
        items.forEach { item ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(text = "•", style = MaterialTheme.typography.bodyMedium)
                Text(text = item, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TranslationToggle(showTranslation: Boolean, onChange: (Boolean) -> Unit) {
    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
        listOf("Original" to false, "English" to true).forEachIndexed { index, (label, isTranslation) ->
            SegmentedButton(
                selected = showTranslation == isTranslation,
                onClick = { onChange(isTranslation) },
                shape = SegmentedButtonDefaults.itemShape(index = index, count = 2),
            ) {
                Text(label)
            }
        }
    }
}
