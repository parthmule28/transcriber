package com.parthmule.transcriber.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * One paragraph below its start time and speaker, if known.
 *
 * @param onPlay null when there is no audio to play
 * @param onRenameSpeaker null while the speakers may still change
 */
@Composable
internal fun TranscriptParagraph(
    text: AnnotatedString,
    startSeconds: Double?,
    speaker: String?,
    isActive: Boolean,
    fontSizeSp: Int,
    onPlay: (() -> Unit)?,
    onRenameSpeaker: (() -> Unit)?,
) {
    val colors = MaterialTheme.colorScheme
    Column {
        if (startSeconds != null) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val time = formatTimestamp(startSeconds)
                Pill(
                    text = time,
                    color = if (isActive) colors.primary else colors.surfaceContainerHigh,
                    contentColor = if (isActive) colors.onPrimary else colors.onSurfaceVariant,
                    actionDescription = "Play from $time",
                    onClick = onPlay,
                    modifier = Modifier.semantics { selected = isActive },
                )
                if (speaker != null) {
                    Pill(
                        text = speaker,
                        color = colors.secondaryContainer,
                        contentColor = colors.onSecondaryContainer,
                        actionDescription = "$speaker, rename",
                        onClick = onRenameSpeaker,
                    )
                }
            }
        }
        SelectionContainer {
            Text(
                text = text,
                style = MaterialTheme.typography.bodyLarge.copy(
                    fontSize = fontSizeSp.sp,
                    lineHeight = (fontSizeSp * 1.6f).sp,
                ),
                color = colors.onBackground,
            )
        }
    }
}

@Composable
private fun Pill(
    text: String,
    color: Color,
    contentColor: Color,
    actionDescription: String,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val label = @Composable {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
    if (onClick == null) {
        Surface(
            modifier = modifier.padding(bottom = 6.dp),
            shape = CircleShape,
            color = color,
            contentColor = contentColor,
            content = label,
        )
    } else {
        Surface(
            onClick = onClick,
            modifier = modifier.semantics { contentDescription = actionDescription },
            shape = CircleShape,
            color = color,
            contentColor = contentColor,
            content = label,
        )
    }
}

@Composable
internal fun RenameSpeakerDialog(
    currentName: String,
    onRename: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by remember { mutableStateOf(currentName) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rename speaker") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    placeholder = { Text("Name") },
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = "Renames every paragraph with this label. Leave it empty to go back to the number. " +
                        "In recordings over 5 minutes, one label can stand for different people.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onDismiss()
                    if (name.trim() != currentName) onRename(name)
                },
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}
