package com.parthmule.transcriber.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.parthmule.transcriber.data.ApiKeyStore
import com.parthmule.transcriber.data.CuratedSttModels
import com.parthmule.transcriber.network.OpenRouterException
import com.parthmule.transcriber.network.TranscriptionApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val OPENROUTER_KEYS_URL = "https://openrouter.ai/settings/keys"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    apiKeyStore: ApiKeyStore,
    apiClient: TranscriptionApi,
    onBack: () -> Unit,
    onSettingsChanged: () -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var hasSavedKey by remember { mutableStateOf(apiKeyStore.hasStoredKeyCiphertext()) }
    var keyInput by remember { mutableStateOf("") }
    var showKey by remember { mutableStateOf(false) }
    var zdrAcknowledged by remember { mutableStateOf(apiKeyStore.isZdrAcknowledged()) }
    var selectedModelId by remember { mutableStateOf(apiKeyStore.selectedModelId()) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var testingKey by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        hasSavedKey = withContext(Dispatchers.IO) { apiKeyStore.hasKey() }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings", fontWeight = FontWeight.SemiBold) },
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
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = "OpenRouter API Key",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = if (hasSavedKey) {
                            "A key is encrypted on this phone using Android Keystore."
                        } else {
                            "Paste a dedicated OpenRouter inference key with ZDR guardrail enabled."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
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
                            Text("Save Key")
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
                        OutlinedButton(
                            onClick = {
                                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(OPENROUTER_KEYS_URL))
                                context.startActivity(intent)
                            },
                        ) {
                            Text("Get Key")
                        }

                        OutlinedButton(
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
                                                String.format(" · $%.2f cap remaining", it)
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
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }

            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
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
                            text = "Confirm Zero Data Retention (ZDR)",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = "Requests always send provider zdr=true, and your OpenRouter guardrail should also enforce ZDR.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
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

            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "Transcription Model (ZDR)",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    CuratedSttModels.ALL.forEach { model ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    selectedModelId = model.id
                                    apiKeyStore.setSelectedModelId(model.id)
                                }
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = model.id == selectedModelId,
                                onClick = {
                                    selectedModelId = model.id
                                    apiKeyStore.setSelectedModelId(model.id)
                                },
                            )
                            Column(modifier = Modifier.padding(start = 8.dp)) {
                                Text(
                                    text = model.displayName,
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.Medium,
                                )
                                Text(
                                    text = model.priceHint,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
