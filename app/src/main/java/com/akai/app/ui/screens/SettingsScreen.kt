package com.akai.app.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.akai.app.data.SettingsStore
import com.akai.app.ui.AssistantViewModel
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Settings: language, voice, speech rate/pitch, backend URL, behaviour
 * toggles, reminders, and about. Every control does something real —
 * there are no placeholder rows.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    viewModel: AssistantViewModel,
    onBack: () -> Unit,
    onPermissionsClick: () -> Unit
) {
    val uiState by viewModel.uiState.collectAsState()
    val reminders by viewModel.reminders.collectAsState()
    var languageDialog by remember { mutableStateOf(false) }
    var voiceDialog by remember { mutableStateOf(false) }
    var clearDialog by remember { mutableStateOf(false) }
    var backendText by remember(uiState.backendUrl) { mutableStateOf(uiState.backendUrl) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp)
                .verticalScroll(rememberScrollState())
        ) {
            SectionHeader("Voice & Language")
            SettingRow(
                title = "Assistant language",
                subtitle = SettingsStore.SUPPORTED_LANGUAGES
                    .firstOrNull { it.first == uiState.language }?.second ?: uiState.language,
                onClick = { languageDialog = true }
            )
            SettingRow(
                title = "Voice",
                subtitle = if (uiState.ttsVoice.isBlank()) "Default voice"
                else uiState.ttsVoice,
                onClick = { voiceDialog = true }
            )
            Text("Speech rate: ${"%.1f".format(uiState.speechRate)}x", fontWeight = FontWeight.SemiBold)
            Slider(
                value = uiState.speechRate,
                onValueChange = { viewModel.setSpeechRate(it) },
                valueRange = 0.5f..2.0f,
                steps = 14
            )
            Text("Pitch: ${"%.1f".format(uiState.pitch)}", fontWeight = FontWeight.SemiBold)
            Slider(
                value = uiState.pitch,
                onValueChange = { viewModel.setPitch(it) },
                valueRange = 0.5f..2.0f,
                steps = 14
            )

            SectionHeader("AI chat (optional)")
            Text(
                "Leave empty to use only the offline engine. Paste your backend URL " +
                    "to enable Gemini AI answers (see README for the free Render setup)."
            )
            Spacer(modifier = Modifier.height(8.dp))
            OutlinedTextField(
                value = backendText,
                onValueChange = { backendText = it },
                label = { Text("Backend URL") },
                placeholder = { Text("https://ak-ai-backend.onrender.com") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(modifier = Modifier.height(8.dp))
            Row {
                Button(onClick = { viewModel.setBackendUrl(backendText) }) { Text("Save") }
                Spacer(modifier = Modifier.width(8.dp))
                OutlinedButton(onClick = { viewModel.testBackend() }) { Text("Test") }
            }
            if (uiState.backendStatus != null) {
                Text(uiState.backendStatus!!, modifier = Modifier.padding(top = 8.dp))
            }

            SectionHeader("Behaviour")
            ToggleRow(
                title = "Continuous conversation",
                subtitle = "Listen again automatically after each reply",
                checked = uiState.continuous,
                onCheckedChange = { viewModel.setContinuous(it) }
            )
            ToggleRow(
                title = "Wake word “Hey AK”",
                subtitle = "Keeps the microphone listening in the background. Uses more battery.",
                checked = uiState.wakeWord,
                onCheckedChange = { viewModel.setWakeWord(it) }
            )
            ToggleRow(
                title = "Remember context",
                subtitle = "Save chat history on this device (off by default)",
                checked = uiState.rememberContext,
                onCheckedChange = { viewModel.setRememberContext(it) }
            )
            ToggleRow(
                title = "Confirm before calling",
                subtitle = "Always ask “Call Sara?” before dialling",
                checked = uiState.confirmCalls,
                onCheckedChange = { viewModel.setConfirmCalls(it) }
            )
            ToggleRow(
                title = "Confirm before sending SMS",
                subtitle = "Read the message back before sending",
                checked = uiState.confirmSms,
                onCheckedChange = { viewModel.setConfirmSms(it) }
            )

            SectionHeader("Reminders (${reminders.size})")
            if (reminders.isEmpty()) {
                Text("No reminders yet. Say “remind me to drink water in 20 minutes”.")
            } else {
                reminders.forEach { reminder ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(reminder.text, fontWeight = FontWeight.SemiBold)
                            Text(
                                Instant.ofEpochMilli(reminder.timeMillis)
                                    .atZone(ZoneId.systemDefault())
                                    .format(DateTimeFormatter.ofPattern("EEE d MMM, h:mm a", Locale.ENGLISH))
                            )
                        }
                        IconButton(onClick = { viewModel.deleteReminder(reminder.id) }) {
                            Icon(Icons.Filled.Delete, contentDescription = "Delete reminder")
                        }
                    }
                }
            }

            SectionHeader("Permissions & data")
            OutlinedButton(
                onClick = onPermissionsClick,
                modifier = Modifier.fillMaxWidth()
            ) { Text("Manage permissions") }
            Spacer(modifier = Modifier.height(8.dp))
            OutlinedButton(
                onClick = { clearDialog = true },
                modifier = Modifier.fillMaxWidth()
            ) { Text("Clear chat history") }

            SectionHeader("About")
            Text("AK AI v1.0.0 — your voice assistant.")
            Text("No account needed. Your voice stays on this device, except when you use the optional AI backend you configure yourself.")
            Text("Weather uses Open-Meteo (no key). No API keys are stored in this app.")
            Spacer(modifier = Modifier.height(24.dp))
        }
    }

    if (languageDialog) {
        AlertDialog(
            onDismissRequest = { languageDialog = false },
            title = { Text("Assistant language") },
            text = {
                Column {
                    Text("“Auto-detect” uses your device language. True per-phrase detection is not supported by Android's recognizer.")
                    SettingsStore.SUPPORTED_LANGUAGES.forEach { (tag, label) ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    viewModel.setLanguage(tag)
                                    languageDialog = false
                                }
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = uiState.language == tag,
                                onClick = {
                                    viewModel.setLanguage(tag)
                                    languageDialog = false
                                }
                            )
                            Text(label)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { languageDialog = false }) { Text("Close") } }
        )
    }

    if (voiceDialog) {
        AlertDialog(
            onDismissRequest = { voiceDialog = false },
            title = { Text("Voice") },
            text = {
                Column {
                    if (uiState.availableVoices.isEmpty()) {
                        Text("No extra voices are installed for this language on this device. The default voice will be used.")
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                viewModel.setTtsVoice("")
                                voiceDialog = false
                            }
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = uiState.ttsVoice.isBlank(),
                            onClick = {
                                viewModel.setTtsVoice("")
                                voiceDialog = false
                            }
                        )
                        Text("Default voice")
                    }
                    uiState.availableVoices.forEach { name ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    viewModel.setTtsVoice(name)
                                    voiceDialog = false
                                }
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = uiState.ttsVoice == name,
                                onClick = {
                                    viewModel.setTtsVoice(name)
                                    voiceDialog = false
                                }
                            )
                            Text(name)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { voiceDialog = false }) { Text("Close") } }
        )
    }

    if (clearDialog) {
        AlertDialog(
            onDismissRequest = { clearDialog = false },
            title = { Text("Clear chat history?") },
            text = { Text("This deletes the conversation shown on the assistant screen.") },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.clearHistory()
                    clearDialog = false
                }) { Text("Clear") }
            },
            dismissButton = {
                TextButton(onClick = { clearDialog = false }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun SectionHeader(title: String) {
    Text(
        text = title,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(top = 20.dp, bottom = 8.dp)
    )
}

@Composable
private fun SettingRow(title: String, subtitle: String, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp)
    ) {
        Text(title, fontWeight = FontWeight.SemiBold)
        Text(subtitle)
    }
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.SemiBold)
            Text(subtitle)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
