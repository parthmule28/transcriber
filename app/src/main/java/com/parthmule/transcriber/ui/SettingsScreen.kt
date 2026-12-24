package com.parthmule.transcriber.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.parthmule.transcriber.BuildConfig
import com.parthmule.transcriber.data.ApiKeyStore
import com.parthmule.transcriber.data.CuratedChatModels
import com.parthmule.transcriber.data.CuratedLanguages
import com.parthmule.transcriber.data.CuratedSttModels
import com.parthmule.transcriber.network.OpenRouterException
import com.parthmule.transcriber.network.Release
import com.parthmule.transcriber.network.TranscriptionApi
import com.parthmule.transcriber.network.UpdateCheckResult
import com.parthmule.transcriber.service.LibraryInfo
import com.parthmule.transcriber.service.LibraryTask
import com.parthmule.transcriber.service.LibraryTaskState
import com.parthmule.transcriber.service.counted
import com.parthmule.transcriber.service.describe
import java.time.LocalDate
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val OPENROUTER_KEYS_URL = "https://openrouter.ai/settings/keys"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsScreen(
    apiKeyStore: ApiKeyStore,
    apiClient: TranscriptionApi,
    availableUpdate: Release?,
    library: LibraryInfo?,
    libraryTask: LibraryTaskState,
    onExportAll: (Uri) -> Unit,
    onRemoveCompletedAudio: () -> Unit,
    onCheckForUpdates: suspend () -> UpdateCheckResult,
    onBack: () -> Unit,
    onSettingsChanged: () -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme

    var hasSavedKey by remember { mutableStateOf(apiKeyStore.hasStoredKeyCiphertext()) }
    var keyInput by remember { mutableStateOf("") }
    var showKey by remember { mutableStateOf(false) }
    var zdrAcknowledged by remember { mutableStateOf(apiKeyStore.isZdrAcknowledged()) }
    var selectedModelId by remember { mutableStateOf(apiKeyStore.selectedModelId()) }
    var selectedChatModelId by remember { mutableStateOf(apiKeyStore.selectedChatModelId()) }
    var selectedLanguageCode by remember { mutableStateOf(apiKeyStore.selectedLanguageCode()) }
    var showLanguagePicker by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var testingKey by remember { mutableStateOf(false) }
    var checkingForUpdates by remember { mutableStateOf(false) }
    var updateMessage by remember { mutableStateOf<String?>(null) }
    val scrollState = rememberScrollState()

    LaunchedEffect(Unit) {
        hasSavedKey = withContext(Dispatchers.IO) { apiKeyStore.hasKey() }
    }

    if (showLanguagePicker) {
        LanguagePickerDialog(
            selectedCode = selectedLanguageCode,
            onSelect = { code ->
                selectedLanguageCode = code
                apiKeyStore.setSelectedLanguageCode(code)
                showLanguagePicker = false
            },
            onDismiss = { showLanguagePicker = false },
        )
    }

    Scaffold(
        contentWindowInsets = ScaffoldDefaults.contentWindowInsets.withSideCutout(),
        topBar = {
            TopAppBar(
                windowInsets = TopAppBarDefaults.windowInsets.withSideCutout(),
                title = { Text("Settings") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                        )
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .imePadding()
                .verticalScroll(scrollState)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (availableUpdate != null) {
                UpdateBanner(
                    release = availableUpdate,
                    onDownload = {
                        try {
                            context.startActivity(
                                Intent(Intent.ACTION_VIEW, Uri.parse(availableUpdate.downloadUrl)),
                            )
                        } catch (_: ActivityNotFoundException) {
                            Toast.makeText(context, "No browser found to open the download.", Toast.LENGTH_LONG).show()
                        }
                    },
                )
            }

            Text(
                text = "API Key",
                style = MaterialTheme.typography.titleSmall,
                color = colors.primary,
                modifier = Modifier.padding(start = 8.dp, top = 4.dp),
            )
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = colors.surfaceContainerLow),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = if (hasSavedKey) {
                            "Encrypted on this phone with Android Keystore."
                        } else {
                            "Paste an OpenRouter API key with Zero Data Retention enabled."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )

                    OutlinedTextField(
                        value = keyInput,
                        onValueChange = { keyInput = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(if (hasSavedKey) "Replace API key" else "API key") },
                        placeholder = { Text("sk-or-v1-...") },
                        singleLine = true,
                        visualTransformation = if (showKey) {
                            VisualTransformation.None
                        } else {
                            PasswordVisualTransformation()
                        },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        trailingIcon = {
                            TextButton(onClick = { showKey = !showKey }) {
                                Text(if (showKey) "Hide" else "Show")
                            }
                        },
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                val trimmed = keyInput.trim()
                                if (trimmed.isEmpty()) {
                                    statusMessage = "Paste a non-empty OpenRouter API key first."
                                    return@Button
                                }
                                scope.launch {
                                    withContext(Dispatchers.IO) {
                                        apiKeyStore.saveKey(trimmed)
                                    }
                                    keyInput = ""
                                    showKey = false
                                    hasSavedKey = true
                                    zdrAcknowledged = apiKeyStore.isZdrAcknowledged()
                                    onSettingsChanged()
                                    statusMessage = "API key saved securely in Android Keystore."
                                }
                            },
                        ) {
                            Text("Save")
                        }

                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    withContext(Dispatchers.IO) {
                                        apiKeyStore.forgetKey()
                                    }
                                    keyInput = ""
                                    hasSavedKey = false
                                    zdrAcknowledged = false
                                    onSettingsChanged()
                                    statusMessage = "Saved API key removed."
                                }
                            },
                            enabled = hasSavedKey,
                        ) {
                            Text("Forget")
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(
                            onClick = {
                                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(OPENROUTER_KEYS_URL))
                                context.startActivity(intent)
                            },
                        ) {
                            Text("Get Key")
                        }

                        TextButton(
                            enabled = hasSavedKey && !testingKey,
                            onClick = {
                                testingKey = true
                                statusMessage = "Checking key and approved ZDR models…"
                                scope.launch {
                                    val result = withContext(Dispatchers.IO) {
                                        val savedKey = apiKeyStore.loadKey()
                                            ?: return@withContext "No saved API key found."
                                        try {
                                            val keyStatus = apiClient.checkKey(savedKey)
                                            val models = apiClient.listAvailableModels(savedKey)
                                            val zdrLabel = if (keyStatus.zdrEnforcedForOpenAi == true) {
                                                "ZDR enforced"
                                            } else {
                                                "ZDR not confirmed on key"
                                            }
                                            val remaining = keyStatus.limitRemaining?.let {
                                                String.format(Locale.US, " · $%.2f cap remaining", it)
                                            }.orEmpty()
                                            "Key OK (${keyStatus.label ?: "active"}): $zdrLabel$remaining · ${models.size} curated model(s) ready."
                                        } catch (error: OpenRouterException) {
                                            error.userMessage
                                        }
                                    }
                                    statusMessage = result
                                    testingKey = false
                                }
                            },
                        ) {
                            Text(if (testingKey) "Testing…" else "Test Key")
                        }
                    }

                    if (statusMessage != null) {
                        Text(
                            text = statusMessage!!,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                    }
                }
            }

            Text(
                text = "Privacy",
                style = MaterialTheme.typography.titleSmall,
                color = colors.primary,
                modifier = Modifier.padding(start = 8.dp, top = 12.dp),
            )
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = colors.surfaceContainerLow),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Confirm Zero Data Retention",
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        Text(
                            text = "Requests always send provider zdr=true. Confirm your OpenRouter guardrail also enforces ZDR.",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = zdrAcknowledged,
                        onCheckedChange = { checked ->
                            zdrAcknowledged = checked
                            apiKeyStore.setZdrAcknowledged(checked)
                            onSettingsChanged()
                        },
                    )
                }
            }

            Text(
                text = "Transcription Model",
                style = MaterialTheme.typography.titleSmall,
                color = colors.primary,
                modifier = Modifier.padding(start = 8.dp, top = 12.dp),
            )
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = colors.surfaceContainerLow),
            ) {
                Column {
                    CuratedSttModels.ALL.forEachIndexed { index, model ->
                        ModelRow(
                            name = model.displayName,
                            details = model.priceHint,
                            selected = model.id == selectedModelId,
                            onSelect = {
                                selectedModelId = model.id
                                apiKeyStore.setSelectedModelId(model.id)
                                onSettingsChanged()
                            },
                            showDivider = index < CuratedSttModels.ALL.lastIndex,
                        )
                    }
                }
            }
            Text(
                text = "You can still choose With speakers for each transcription. Speaker labels are consistent " +
                    "within 5-minute chunks; longer recordings may re-number speakers across chunks.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 8.dp),
            )

            Text(
                text = "Language",
                style = MaterialTheme.typography.titleSmall,
                color = colors.primary,
                modifier = Modifier.padding(start = 8.dp, top = 12.dp),
            )
            Card(
                onClick = { showLanguagePicker = true },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = colors.surfaceContainerLow),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Spoken language",
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        Text(
                            text = "Used for imported files and live recordings.",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                    }
                    Text(
                        text = CuratedLanguages.ALL.first { it.code == selectedLanguageCode }.displayName,
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.primary,
                    )
                }
            }

            Text(
                text = "AI Model (Summary & Chat)",
                style = MaterialTheme.typography.titleSmall,
                color = colors.primary,
                modifier = Modifier.padding(start = 8.dp, top = 12.dp),
            )
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = colors.surfaceContainerLow),
            ) {
                Column {
                    Text(
                        text = "Transcript text is sent to this model only when you ask for a summary, translation or answer.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp),
                    )
                    CuratedChatModels.ALL.forEachIndexed { index, model ->
                        ModelRow(
                            name = model.displayName,
                            details = "${model.priceHint} · ${model.contextLabel}",
                            selected = model.id == selectedChatModelId,
                            onSelect = {
                                selectedChatModelId = model.id
                                apiKeyStore.setSelectedChatModelId(model.id)
                            },
                            showDivider = index < CuratedChatModels.ALL.lastIndex,
                        )
                    }
                }
            }

            Text(
                text = "Data & Storage",
                style = MaterialTheme.typography.titleSmall,
                color = colors.primary,
                modifier = Modifier.padding(start = 8.dp, top = 12.dp),
            )
            DataStorageCard(library, libraryTask, onExportAll, onRemoveCompletedAudio)

            Text(
                text = "About",
                style = MaterialTheme.typography.titleSmall,
                color = colors.primary,
                modifier = Modifier.padding(start = 8.dp, top = 12.dp),
            )
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = colors.surfaceContainerLow),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Version ${BuildConfig.VERSION_NAME}",
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        updateMessage?.let { message ->
                            Text(
                                text = message,
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                            )
                        }
                    }
                    TextButton(
                        enabled = !checkingForUpdates,
                        onClick = {
                            checkingForUpdates = true
                            updateMessage = null
                            scope.launch {
                                val result = onCheckForUpdates()
                                checkingForUpdates = false
                                updateMessage = when (result) {
                                    is UpdateCheckResult.Available -> "Version ${result.release.version} is available."
                                    UpdateCheckResult.UpToDate -> "You're on the latest version."
                                    UpdateCheckResult.Failed -> "Couldn't check for updates. Try again later."
                                }
                                if (result is UpdateCheckResult.Available) {
                                    scrollState.animateScrollTo(0)
                                }
                            }
                        },
                    ) {
                        Text(if (checkingForUpdates) "Checking…" else "Check for updates")
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

/** [library] is null while it is being read. */
@Composable
private fun DataStorageCard(
    library: LibraryInfo?,
    task: LibraryTaskState,
    onExportAll: (Uri) -> Unit,
    onRemoveCompletedAudio: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val isIdle = !task.isRunning
    val audio = library?.completedAudio
    var confirmRemoval by rememberSaveable { mutableStateOf(false) }
    val backupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/markdown"),
    ) { uri -> if (uri != null) onExportAll(uri) }

    if (confirmRemoval && audio != null && audio.count > 0) {
        AlertDialog(
            onDismissRequest = { confirmRemoval = false },
            title = { Text("Remove completed audio?") },
            text = {
                Text(
                    "This frees ${formatMegabytes(audio.bytes)} from ${counted(audio.count, "recording")}. " +
                        "Transcripts, summaries and chats stay, but you can no longer play this audio or transcribe " +
                        "it again. Recordings made in this app cannot be brought back.",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmRemoval = false
                        onRemoveCompletedAudio()
                    },
                ) {
                    Text("Remove", color = colors.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmRemoval = false }) { Text("Cancel") }
            },
        )
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = colors.surfaceContainerLow),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column {
                Text(text = "Backup", style = MaterialTheme.typography.bodyLarge)
                Text(
                    text = if (library?.transcriptCount == 0) {
                        "There are no transcripts to export yet."
                    } else {
                        "Save every transcript, summary and chat as one readable file, for example before " +
                            "changing phones. Audio is not included, and the file cannot be loaded back into the app."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            }
            OutlinedButton(
                onClick = { backupLauncher.launch("transcriber-backup-${LocalDate.now()}.md") },
                enabled = isIdle && library != null && library.transcriptCount > 0,
            ) {
                Text(if (task.isRunning && task.task == LibraryTask.EXPORT) "Exporting…" else "Export all transcripts")
            }

            TaskMessage(task, LibraryTask.EXPORT)

            HorizontalDivider(color = colors.outlineVariant)

            Column {
                Text(text = "Audio", style = MaterialTheme.typography.bodyLarge)
                Text(
                    text = audio?.describe() ?: "Checking…",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            }
            OutlinedButton(
                onClick = { confirmRemoval = true },
                enabled = isIdle && audio != null && audio.count > 0,
            ) {
                Text(if (task.isRunning && task.task == LibraryTask.REMOVE_AUDIO) "Removing…" else "Remove completed audio")
            }
            TaskMessage(task, LibraryTask.REMOVE_AUDIO)
        }
    }
}

/** How [task] ended, below its button and read aloud by TalkBack. */
@Composable
private fun TaskMessage(state: LibraryTaskState, task: LibraryTask) {
    val message = state.message?.takeIf { state.task == task } ?: return
    Text(
        text = message,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.bodyMedium,
    )
}

@Composable
private fun ModelRow(
    name: String,
    details: String,
    selected: Boolean,
    onSelect: () -> Unit,
    showDivider: Boolean,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
            .padding(horizontal = 24.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        RadioButton(selected = selected, onClick = null)
        Column {
            Text(text = name, style = MaterialTheme.typography.bodyLarge)
            Text(text = details, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
    }
    if (showDivider) {
        HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp), color = colors.outlineVariant)
    }
}

@Composable
private fun UpdateBanner(
    release: Release,
    onDownload: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = colors.secondaryContainer,
            contentColor = colors.onSecondaryContainer,
        ),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(text = "Update available", style = MaterialTheme.typography.titleMedium)
            release.notesPreview?.let { notes ->
                Text(
                    text = notes,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 5,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Button(onClick = onDownload) {
                Text("Download v${release.version}")
            }
        }
    }
}

@Composable
private fun LanguagePickerDialog(
    selectedCode: String?,
    onSelect: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Spoken language") },
        text = {
            Column(
                modifier = Modifier
                    .selectableGroup()
                    .verticalScroll(rememberScrollState()),
            ) {
                CuratedLanguages.ALL.forEach { language ->
                    val selected = language.code == selectedCode
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .selectable(
                                selected = selected,
                                role = Role.RadioButton,
                                onClick = { onSelect(language.code) },
                            )
                            .padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        RadioButton(selected = selected, onClick = null)
                        Text(text = language.displayName, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}
