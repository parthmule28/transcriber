package com.parthmule.transcriber.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

internal enum class ExportFormat(val extension: String, val label: String, val description: String) {
    PlainText("txt", "Plain Text (.txt)", "Just the transcript"),
    Markdown("md", "Markdown (.md)", "Title, details, summary and paragraphs"),
    Subtitles("srt", "Subtitles (.srt)", "Approximate timing, in blocks of up to 5 minutes"),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ExportSheet(
    isTranslation: Boolean,
    onExport: (ExportFormat) -> Unit,
    onShareText: () -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    fun closeThen(action: () -> Unit) {
        scope.launch {
            sheetState.hide()
            onDismiss()
            action()
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(modifier = Modifier.padding(bottom = 16.dp)) {
            Text(
                text = "Share transcript",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            ExportFormat.entries.forEach { format ->
                val description = if (isTranslation && format == ExportFormat.Subtitles) {
                    "${format.description}. In the original language."
                } else {
                    format.description
                }
                ExportOption(format.label, description) { closeThen { onExport(format) } }
            }
            ExportOption("Share as message text", "Paste straight into a chat or email") {
                closeThen(onShareText)
            }
        }
    }
}

@Composable
private fun ExportOption(label: String, description: String, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(label) },
        supportingContent = { Text(description) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.clickable(role = Role.Button, onClick = onClick),
    )
}
