package com.parthmule.transcriber.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel

/**
 * The transcript edit in progress. It lives in a ViewModel rather than saved instance state
 * because a multi-hour transcript can exceed the saved-state size limit and crash the app.
 */
class TranscriptDraft : ViewModel() {
    var jobId by mutableStateOf<String?>(null)
        private set
    var text by mutableStateOf("")

    fun start(jobId: String, text: String) {
        this.text = text
        this.jobId = jobId
    }

    fun clear() {
        jobId = null
        text = ""
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TranscriptEditor(
    draft: TranscriptDraft,
    savedText: String,
    fontSizeSp: Int,
    onSave: () -> Unit,
    onClose: () -> Unit,
) {
    var confirmDiscard by remember { mutableStateOf(false) }
    val modified = draft.text != savedText

    fun cancel() {
        if (modified) confirmDiscard = true else onClose()
    }

    BackHandler(onBack = ::cancel)

    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text("Discard changes?") },
            text = { Text("Your edits to this transcript will be lost.") },
            confirmButton = {
                TextButton(onClick = onClose) {
                    Text("Discard", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDiscard = false }) { Text("Keep editing") }
            },
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Edit transcript") },
                navigationIcon = {
                    IconButton(onClick = ::cancel) {
                        Icon(Icons.Filled.Close, contentDescription = "Cancel")
                    }
                },
                actions = {
                    TextButton(onClick = onSave, enabled = modified && draft.text.isNotBlank()) {
                        Text("Save")
                    }
                },
            )
        },
    ) { innerPadding ->
        TextField(
            value = draft.text,
            onValueChange = { draft.text = it },
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)
                .imePadding(),
            textStyle = MaterialTheme.typography.bodyLarge.copy(
                fontSize = fontSizeSp.sp,
                lineHeight = (fontSizeSp * 1.6f).sp,
            ),
            placeholder = { Text("Transcript text") },
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            colors = TextFieldDefaults.colors(
                focusedContainerColor = Color.Transparent,
                unfocusedContainerColor = Color.Transparent,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
            ),
        )
    }
}
