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
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel

/**
 * The transcript edit in progress. It lives in a ViewModel rather than saved instance state
 * because a multi-hour transcript can exceed the saved-state size limit and crash the app.
 */
class TranscriptDraft : ViewModel() {
    var jobId by mutableStateOf<String?>(null)
        private set
    var value by mutableStateOf(TextFieldValue())
    var isSaving by mutableStateOf(false)
        private set

    val isEditing: Boolean
        get() = jobId != null

    fun start(jobId: String, text: String, cursor: Int) {
        value = TextFieldValue(text, TextRange(cursor))
        this.jobId = jobId
    }

    /** The text to save, or null when there is nothing to save or a save is already running. */
    fun beginSave(): String? {
        val text = value.text.trim()
        if (jobId == null || isSaving || text.isEmpty()) return null
        isSaving = true
        return text
    }

    fun endSave() {
        isSaving = false
    }

    fun clear() {
        jobId = null
        value = TextFieldValue()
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
    val modified = draft.value.text != savedText

    fun cancel() {
        if (modified) confirmDiscard = true else onClose()
    }

    BackHandler(onBack = ::cancel)

    // Focus scrolls the field to the cursor, which starts at the paragraph being read.
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }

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
        contentWindowInsets = ScaffoldDefaults.contentWindowInsets.withSideCutout(),
        topBar = {
            TopAppBar(
                windowInsets = TopAppBarDefaults.windowInsets.withSideCutout(),
                title = { Text("Edit transcript") },
                navigationIcon = {
                    IconButton(onClick = ::cancel) {
                        Icon(Icons.Filled.Close, contentDescription = "Cancel")
                    }
                },
                actions = {
                    TextButton(onClick = onSave, enabled = modified && !draft.isSaving && draft.value.text.isNotBlank()) {
                        Text("Save")
                    }
                },
            )
        },
    ) { innerPadding ->
        TextField(
            value = draft.value,
            onValueChange = { draft.value = it },
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)
                .imePadding()
                .focusRequester(focusRequester),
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
