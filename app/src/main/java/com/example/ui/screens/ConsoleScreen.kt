package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.example.R
import com.example.audio.SttUiState
import com.example.audio.VadState
import com.example.audio.VadTelemetry
import com.example.ble.BleConnectionState
import com.example.ble.BleUiState
import com.example.data.BotSettings
import com.example.data.ChatTurn
import com.example.data.DisplayStyle
import com.example.data.EspDisplayFrame
import com.example.data.NanoModelState
import com.example.data.RobotEmotion
import com.example.data.SavedVoicePreset
import com.example.data.ServerState
import com.example.ui.components.EspOutputPreview
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.SignalAmber
import com.example.ui.theme.SignalBlue
import com.example.ui.theme.SignalGreen
import com.example.ui.theme.StatusError

@Composable
fun ConsoleScreen(
    settings: BotSettings,
    nanoState: NanoModelState,
    sttState: SttUiState,
    vadTelemetry: VadTelemetry,
    serverState: ServerState,
    bleState: BleUiState,
    displayFrame: EspDisplayFrame,
    turns: List<ChatTurn>,
    isBusy: Boolean,
    isSpeaking: Boolean,
    playbackLevel: Float,
    onNewChat: () -> Unit,
    onSendMessage: (String) -> Unit,
    onToggleMic: () -> Unit,
    onToggleVad: () -> Unit,
    onStopSpeaking: () -> Unit,
    onReplayAudio: (String, String, RobotEmotion) -> Unit,
    onSelectDisplayStyle: (DisplayStyle) -> Unit,
    onSelectPreset: (SavedVoicePreset) -> Unit,
    onCheckNano: () -> Unit,
    onDownloadNano: () -> Unit,
    onOpenBleTab: () -> Unit,
    onOpenApiTab: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var draftText by rememberSaveable { mutableStateOf("") }
    var micPermissionMessage by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingPermissionAction by rememberSaveable { mutableStateOf("mic") }
    val listState = rememberLazyListState()

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            micPermissionMessage = null
            if (pendingPermissionAction == "vad") onToggleVad() else onToggleMic()
        } else {
            micPermissionMessage = "Microphone permission is required for VAD and speech-to-text."
        }
    }

    LaunchedEffect(turns.size) {
        if (turns.isNotEmpty()) {
            listState.animateScrollToItem(turns.size + 1)
        }
    }

    val activeAudioLevel = if (sttState.isListening) sttState.rmsLevel else playbackLevel
    val activePreset = settings.allPresets.firstOrNull { it.id == settings.selectedPresetId }

    Column(
        modifier = modifier
            .fillMaxSize()
            .widthIn(max = 720.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // Minimal top toolbar with New Chat + API status pill
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "BotBridge",
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onBackground
            )

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                val bleColor = when (bleState.connectionState) {
                    BleConnectionState.READY -> SignalGreen
                    BleConnectionState.SCANNING,
                    BleConnectionState.CONNECTING,
                    BleConnectionState.DISCOVERING,
                    BleConnectionState.SUBSCRIBING,
                    BleConnectionState.WAITING_RECONNECT -> SignalBlue
                    BleConnectionState.ERROR -> StatusError
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                }
                Surface(
                    onClick = onOpenBleTab,
                    shape = RoundedCornerShape(6.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier
                        .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(6.dp))
                        .testTag("ble_status_pill")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(bleColor)
                        )
                        Text(
                            text = if (bleState.connectionState == BleConnectionState.READY) "BLE ON" else "BLE",
                            fontFamily = JetBrainsMonoFontFamily,
                            style = MaterialTheme.typography.labelSmall,
                            color = bleColor
                        )
                    }
                }

                Surface(
                    onClick = onOpenApiTab,
                    shape = RoundedCornerShape(6.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier
                        .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(6.dp))
                        .testTag("api_status_pill")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(if (serverState.isRunning) SignalGreen else MaterialTheme.colorScheme.onSurfaceVariant)
                        )
                        Text(
                            text = if (serverState.isRunning) ":${serverState.port}" else "HTTP",
                            fontFamily = JetBrainsMonoFontFamily,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (serverState.isRunning) SignalGreen else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                OutlinedButton(
                    onClick = {
                        draftText = ""
                        onNewChat()
                    },
                    shape = RoundedCornerShape(6.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("new_chat_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("New chat", style = MaterialTheme.typography.labelLarge)
                }
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item(key = "esp_output") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    EspOutputPreview(
                        frame = displayFrame,
                        displayStyle = settings.displayStyle,
                        audioLevel = activeAudioLevel
                    )

                    // Compact display wrap width selector + Nano status strip
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        DisplayStyle.entries.forEach { style ->
                            FilterChip(
                                selected = settings.displayStyle == style,
                                onClick = { onSelectDisplayStyle(style) },
                                label = {
                                    Text(
                                        text = style.label,
                                        fontFamily = JetBrainsMonoFontFamily,
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                },
                                shape = RoundedCornerShape(6.dp),
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    selectedLabelColor = MaterialTheme.colorScheme.onBackground
                                ),
                                modifier = Modifier.testTag("display_chip_${style.name.lowercase()}")
                            )
                        }
                    }
                }
            }

            item(key = "nano_strip") {
                CompactNanoStatusBar(
                    state = nanoState,
                    onCheck = onCheckNano,
                    onDownload = onDownloadNano
                )
            }

            item(key = "vad_strip") {
                CompactVadStrip(
                    telemetry = vadTelemetry,
                    onToggle = {
                        val granted = ContextCompat.checkSelfPermission(
                            context,
                            Manifest.permission.RECORD_AUDIO
                        ) == PackageManager.PERMISSION_GRANTED
                        if (granted) {
                            micPermissionMessage = null
                            onToggleVad()
                        } else {
                            pendingPermissionAction = "vad"
                            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    }
                )
            }

            item(key = "preset_strip") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    settings.allPresets.forEach { preset ->
                        FilterChip(
                            selected = settings.selectedPresetId == preset.id,
                            onClick = { onSelectPreset(preset) },
                            label = {
                                Text(
                                    text = if (preset.isBuiltIn) preset.name else "${preset.name} *",
                                    style = MaterialTheme.typography.labelMedium
                                )
                            },
                            shape = RoundedCornerShape(6.dp),
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = MaterialTheme.colorScheme.primary,
                                selectedLabelColor = MaterialTheme.colorScheme.onPrimary
                            ),
                            modifier = Modifier.testTag("preset_chip_${preset.id}")
                        )
                    }
                }
            }

            if (turns.isEmpty()) {
                item(key = "empty_chat") {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(10.dp))
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "New session",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "Preset: ${activePreset?.name ?: "Custom"} (${"%.2f".format(settings.dspParams.pitchShift)}x pitch, ${settings.dspParams.bitcrushBits}-bit)",
                                fontFamily = JetBrainsMonoFontFamily,
                                style = MaterialTheme.typography.labelSmall,
                                color = SignalBlue
                            )
                            Text(
                                text = settings.robotPersona,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            } else {
                items(items = turns, key = { it.id }) { turn ->
                    ChatTurnRow(
                        turn = turn,
                        onReplay = {
                            turn.audioId?.let { id -> onReplayAudio(id, turn.text, turn.emotion) }
                        }
                    )
                }
            }

            item(key = "bottom_spacer") {
                Spacer(modifier = Modifier.height(4.dp))
            }
        }

        // Live STT or permission feedback strip
        AnimatedVisibility(visible = sttState.isListening || sttState.lastError != null || micPermissionMessage != null) {
            val bannerText = when {
                sttState.isListening && sttState.partialText.isNotBlank() -> sttState.partialText
                sttState.isListening -> if (sttState.isOnDevice) "Listening (on-device)" else "Listening"
                micPermissionMessage != null -> micPermissionMessage.orEmpty()
                else -> sttState.lastError.orEmpty()
            }
            val bannerBg = if (sttState.isListening) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.errorContainer
            val bannerInk = if (sttState.isListening) SignalAmber else StatusError
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(bannerBg)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Mic,
                    contentDescription = null,
                    tint = bannerInk,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = bannerText,
                    style = MaterialTheme.typography.bodySmall,
                    color = bannerInk,
                    maxLines = 2
                )
            }
        }

        // Docked flat input composer
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Surface(
                onClick = {
                    val granted = ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.RECORD_AUDIO
                    ) == PackageManager.PERMISSION_GRANTED
                    if (granted) {
                        micPermissionMessage = null
                        onToggleMic()
                    } else {
                        pendingPermissionAction = "mic"
                        micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    }
                },
                shape = RoundedCornerShape(10.dp),
                color = if (sttState.isListening) SignalAmber else MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier
                    .size(48.dp)
                    .border(
                        width = 1.dp,
                        color = if (sttState.isListening) SignalAmber else MaterialTheme.colorScheme.outline,
                        shape = RoundedCornerShape(10.dp)
                    )
                    .testTag("mic_button")
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = if (sttState.isListening) Icons.Rounded.Stop else Icons.Rounded.Mic,
                        contentDescription = stringResource(R.string.cd_mic_button),
                        tint = if (sttState.isListening) MaterialTheme.colorScheme.onSecondary else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }

            OutlinedTextField(
                value = draftText,
                onValueChange = { draftText = it },
                placeholder = {
                    Text(
                        text = "Type message or test phrase...",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                },
                singleLine = true,
                shape = RoundedCornerShape(10.dp),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(
                    onSend = {
                        if (draftText.isNotBlank() && !isBusy) {
                            onSendMessage(draftText)
                            draftText = ""
                        }
                    }
                ),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = MaterialTheme.colorScheme.primary,
                    unfocusedBorderColor = MaterialTheme.colorScheme.outline,
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLowest
                ),
                modifier = Modifier
                    .weight(1f)
                    .testTag("prompt_input")
            )

            if (isSpeaking) {
                Surface(
                    onClick = onStopSpeaking,
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("stop_speaking_button")
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.Stop,
                            contentDescription = stringResource(R.string.action_stop),
                            tint = StatusError,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            } else {
                Surface(
                    onClick = {
                        if (draftText.isNotBlank() && !isBusy) {
                            onSendMessage(draftText)
                            draftText = ""
                        }
                    },
                    shape = RoundedCornerShape(10.dp),
                    color = if (draftText.isNotBlank() && !isBusy) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHigh
                    },
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("send_button")
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        if (isBusy) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        } else {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.Send,
                                contentDescription = stringResource(R.string.cd_send_button),
                                tint = if (draftText.isNotBlank()) {
                                    MaterialTheme.colorScheme.onPrimary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CompactNanoStatusBar(
    state: NanoModelState,
    onCheck: () -> Unit,
    onDownload: () -> Unit
) {
    val dotColor = when (state) {
        NanoModelState.Available -> SignalGreen
        NanoModelState.Downloadable, is NanoModelState.Downloading -> SignalBlue
        is NanoModelState.Unavailable, is NanoModelState.Error -> SignalAmber
        NanoModelState.Checking -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val text = when (state) {
        NanoModelState.Checking -> "Gemini Nano: checking AICore..."
        NanoModelState.Available -> "Gemini Nano: ready on-device"
        NanoModelState.Downloadable -> "Gemini Nano: ready to download"
        is NanoModelState.Downloading -> {
            val mb = state.bytesDownloaded / (1024f * 1024f)
            if (mb > 0f) "Gemini Nano: downloading ${"%.1f".format(mb)} MB" else "Gemini Nano: downloading..."
        }
        is NanoModelState.Unavailable -> "Gemini Nano unavailable — using direct TTS output"
        is NanoModelState.Error -> "Gemini Nano error: ${state.message}"
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp))
            .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(dotColor)
        )
        Text(
            text = text,
            fontFamily = JetBrainsMonoFontFamily,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        when (state) {
            NanoModelState.Downloadable -> {
                IconButton(
                    onClick = onDownload,
                    modifier = Modifier.testTag("download_nano_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Download,
                        contentDescription = stringResource(R.string.action_download_nano),
                        tint = SignalBlue,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
            is NanoModelState.Downloading, NanoModelState.Checking -> {
                Box(
                    modifier = Modifier.size(48.dp),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = dotColor
                    )
                }
            }
            else -> {
                IconButton(
                    onClick = onCheck,
                    modifier = Modifier.testTag("check_nano_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = stringResource(R.string.action_check_nano),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun ChatTurnRow(
    turn: ChatTurn,
    onReplay: () -> Unit
) {
    val isUser = turn.role == ChatTurn.Role.USER
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (isUser) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(10.dp))
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (isUser) "USER  •  ${turn.source}" else "ASSISTANT  •  ${turn.source}",
                    fontFamily = JetBrainsMonoFontFamily,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Medium,
                    color = if (isUser) SignalBlue else SignalGreen
                )
                if (!isUser && turn.audioId != null) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .clickable(onClick = onReplay)
                            .padding(horizontal = 6.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = stringResource(R.string.cd_play_audio),
                            tint = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(15.dp)
                        )
                        Text(
                            text = "Play",
                            fontFamily = JetBrainsMonoFontFamily,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }

            Text(
                text = turn.text,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface
            )

            turn.trace?.let { trace ->
                val metrics = buildList {
                    trace.toolUsed?.let { add("tool:$it") }
                    if (trace.ttfaMs > 0) add("ttfa ${trace.ttfaMs}ms")
                    if (trace.sttMs > 0) add("stt ${trace.sttMs}ms")
                    if (trace.llmMs > 0) add("llm ${trace.llmMs}ms")
                    add("tts ${trace.ttsMs}ms")
                    add("dsp ${trace.dspMs}ms")
                    add("${trace.wavBytes / 1024}KB")
                }.joinToString("  /  ")
                Text(
                    text = metrics,
                    fontFamily = JetBrainsMonoFontFamily,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                trace.spokenText?.let { spoken ->
                    Text(
                        text = "tts: \"$spoken\"",
                        fontFamily = JetBrainsMonoFontFamily,
                        style = MaterialTheme.typography.labelSmall,
                        color = SignalBlue.copy(alpha = 0.85f)
                    )
                }
            }
        }
    }
}

@Composable
private fun CompactVadStrip(
    telemetry: VadTelemetry,
    onToggle: () -> Unit
) {
    val stateColor = when (telemetry.state) {
        VadState.SPEECH, VadState.ONSET -> SignalGreen
        VadState.TRAILING_SILENCE -> SignalAmber
        VadState.END_OF_SPEECH -> SignalBlue
        VadState.IDLE -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val levelFrac = ((telemetry.energyDbfs + 72f) / 72f).coerceIn(0f, 1f)
    val threshFrac = ((telemetry.thresholdDbfs + 72f) / 72f).coerceIn(0f, 1f)

    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp))
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(if (telemetry.isMonitoring) stateColor else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f))
                    )
                    Text(
                        text = if (telemetry.isMonitoring) "VAD  •  ${telemetry.state.name}" else "VAD  •  IDLE",
                        fontFamily = JetBrainsMonoFontFamily,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (telemetry.isMonitoring) stateColor else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                OutlinedButton(
                    onClick = onToggle,
                    shape = RoundedCornerShape(6.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("vad_toggle_button")
                ) {
                    Text(
                        text = if (telemetry.isMonitoring) "Stop VAD" else "Start VAD",
                        fontFamily = JetBrainsMonoFontFamily,
                        style = MaterialTheme.typography.labelSmall
                    )
                }
            }

            // dBFS meter bar with adaptive threshold marker
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerLowest)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(if (telemetry.isMonitoring) levelFrac else 0.02f)
                        .height(6.dp)
                        .background(stateColor)
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth(threshFrac)
                        .height(6.dp),
                    contentAlignment = Alignment.CenterEnd
                ) {
                    Box(
                        modifier = Modifier
                            .width(2.dp)
                            .height(6.dp)
                            .background(SignalAmber)
                    )
                }
            }

            Text(
                text = telemetry.error ?: if (telemetry.isMonitoring) {
                    "${telemetry.energyDbfs.toInt()} dBFS  /  floor ${telemetry.noiseFloorDbfs.toInt()}  /  thr ${telemetry.thresholdDbfs.toInt()}  /  zcr ${"%.2f".format(telemetry.zcr)}  /  utt ${telemetry.completedUtterances}"
                } else {
                    "ESP32 wake word -> phone VAD, ASR, LLM, TTS"
                },
                fontFamily = JetBrainsMonoFontFamily,
                style = MaterialTheme.typography.labelSmall,
                color = if (telemetry.error != null) StatusError else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
