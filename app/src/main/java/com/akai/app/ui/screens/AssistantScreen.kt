package com.akai.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.akai.app.data.AssistantState
import com.akai.app.data.ChatMessage
import com.akai.app.ui.AssistantViewModel
import com.akai.app.ui.components.AiOrb
import com.akai.app.ui.components.VoiceWaveform
import com.akai.app.ui.theme.AkaiAmber
import com.akai.app.ui.theme.AkaiBlue
import com.akai.app.ui.theme.AkaiGreen
import com.akai.app.ui.theme.AkaiPurple
import com.akai.app.ui.theme.AkaiTextMuted

/**
 * The main assistant screen: glowing orb, live waveform, status pill,
 * chat history, confirmation card, quick commands, text input and the
 * big microphone button. No login — the app opens straight here.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AssistantScreen(
    viewModel: AssistantViewModel,
    onSettingsClick: () -> Unit,
    onPermissionsClick: () -> Unit
) {
    val uiState by viewModel.uiState.collectAsState()
    var typedText by remember { mutableStateOf("") }
    val listState = rememberLazyListState()

    LaunchedEffect(uiState.messages.size) {
        if (uiState.messages.isNotEmpty()) {
            listState.animateScrollToItem(uiState.messages.size - 1)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("AK AI", fontWeight = FontWeight.Bold) },
                actions = {
                    IconButton(onClick = onPermissionsClick) {
                        Icon(Icons.Filled.Security, contentDescription = "Permissions")
                    }
                    IconButton(onClick = onSettingsClick) {
                        Icon(Icons.Filled.Settings, contentDescription = "Settings")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            StatusPill(state = uiState.state)

            AiOrb(state = uiState.state, orbSize = 230.dp)

            VoiceWaveform(
                active = uiState.state == AssistantState.LISTENING ||
                    uiState.state == AssistantState.SPEAKING,
                rmsDb = uiState.rmsDb,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp)
                    .padding(horizontal = 24.dp)
            )

            if (uiState.transcript.isNotBlank()) {
                Text(
                    text = "“${uiState.transcript}”",
                    fontStyle = FontStyle.Italic,
                    color = AkaiTextMuted,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
            if (uiState.error != null) {
                Text(
                    text = uiState.error!!,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }

            // Chat history
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(uiState.messages) { message ->
                    ChatBubble(message)
                }
            }

            // Confirmation card (calls / SMS / WhatsApp)
            if (uiState.pending != null && uiState.pendingPrompt != null) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .padding(12.dp)
                ) {
                    Text(text = uiState.pendingPrompt!!, fontWeight = FontWeight.SemiBold)
                    Row(modifier = Modifier.padding(top = 8.dp)) {
                        Button(onClick = { viewModel.confirmPending() }) { Text("Yes") }
                        Spacer(modifier = Modifier.width(8.dp))
                        OutlinedButton(onClick = { viewModel.cancelPending() }) { Text("No") }
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
            }

            // Quick commands — each one runs the real command pipeline.
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                QuickChip("Time") { viewModel.processTextCommand("what time is it") }
                QuickChip("Weather") { viewModel.processTextCommand("weather") }
                QuickChip("Open WhatsApp") { viewModel.processTextCommand("open whatsapp") }
                QuickChip("Set alarm") { viewModel.processTextCommand("set alarm for 7 am") }
            }
            Spacer(modifier = Modifier.height(8.dp))

            // Text input (same pipeline as voice — also the no-mic test path)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = typedText,
                    onValueChange = { typedText = it },
                    placeholder = { Text("Type a command…") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(8.dp))
                IconButton(
                    onClick = {
                        val text = typedText.trim()
                        if (text.isNotEmpty()) {
                            viewModel.processTextCommand(text)
                            typedText = ""
                        }
                    }
                ) {
                    Icon(Icons.Filled.Send, contentDescription = "Send")
                }
            }
            Spacer(modifier = Modifier.height(12.dp))

            // Big microphone button
            val micBrush = Brush.radialGradient(
                colors = listOf(AkaiPurple, AkaiBlue),
                radius = 140f
            )
            Box(
                modifier = Modifier
                    .size(88.dp)
                    .clip(CircleShape)
                    .background(micBrush),
                contentAlignment = Alignment.Center
            ) {
                IconButton(
                    onClick = { viewModel.toggleListening() },
                    modifier = Modifier.size(88.dp)
                ) {
                    Icon(
                        imageVector = if (uiState.state == AssistantState.LISTENING) Icons.Filled.MicOff else Icons.Filled.Mic,
                        contentDescription = if (uiState.state == AssistantState.LISTENING) "Stop listening" else "Start listening",
                        tint = Color.White,
                        modifier = Modifier.size(40.dp)
                    )
                }
            }
            Text(
                text = when (uiState.state) {
                    AssistantState.LISTENING -> "Listening… tap to stop"
                    AssistantState.PROCESSING -> "Thinking…"
                    AssistantState.SPEAKING -> "Speaking…"
                    AssistantState.IDLE -> "Tap the mic and speak"
                },
                color = AkaiTextMuted,
                modifier = Modifier.padding(top = 8.dp, bottom = 16.dp)
            )
        }
    }
}

@Composable
private fun StatusPill(state: AssistantState) {
    val (label, color) = when (state) {
        AssistantState.IDLE -> "IDLE" to Color.Gray
        AssistantState.LISTENING -> "LISTENING" to AkaiGreen
        AssistantState.PROCESSING -> "PROCESSING" to AkaiAmber
        AssistantState.SPEAKING -> "SPEAKING" to AkaiBlue
    }
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(horizontal = 14.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(10.dp)
                .clip(CircleShape)
                .background(color)
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(text = label, fontWeight = FontWeight.Bold, color = color)
    }
}

@Composable
private fun ChatBubble(message: ChatMessage) {
    val isUser = message.role == "user"
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(0.85f)
                .clip(
                    RoundedCornerShape(
                        topStart = 16.dp, topEnd = 16.dp,
                        bottomStart = if (isUser) 16.dp else 4.dp,
                        bottomEnd = if (isUser) 4.dp else 16.dp
                    )
                )
                .background(
                    if (isUser) AkaiPurple.copy(alpha = 0.85f)
                    else MaterialTheme.colorScheme.surfaceVariant
                )
                .padding(12.dp)
        ) {
            Text(text = message.text, color = Color.White)
        }
    }
}

@Composable
private fun QuickChip(label: String, onClick: () -> Unit) {
    AssistChip(onClick = onClick, label = { Text(label) })
}
