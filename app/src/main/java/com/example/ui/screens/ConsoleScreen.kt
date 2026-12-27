package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SmartToy
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.example.R
import com.example.audio.BargeInState
import com.example.audio.BargeInTelemetry
import com.example.audio.SttUiState
import com.example.audio.VadState
import com.example.audio.VadTelemetry
import com.example.ble.BleConnectionState
import com.example.ble.BleUiState
import com.example.ai.AgentOrchestrator
import com.example.data.ActiveTimer
import com.example.data.AgentMemoryEntry
import com.example.data.AgentTask
import com.example.data.BotSettings
import com.example.data.ChatTurn
import com.example.data.ConversationThreadMeta
import com.example.data.DisplayStyle
import com.example.data.EspDisplayFrame
import com.example.data.NanoModelState
import com.example.data.RobotEmotion
import com.example.data.SavedVoicePreset
import com.example.data.ServerState
import com.example.service.TimerManager
import com.example.ui.components.EspOutputPreview
import com.example.ui.components.ExpressiveCardShape
import com.example.ui.components.ExpressivePillBadge
import com.example.ui.components.ExpressiveSectionCard
import com.example.ui.components.MemoryTasksManagerSheet
import com.example.ui.components.PillShape
import com.example.ui.components.ScallopIconBadge
import com.example.ui.components.ThreadsAndExportSheet
import com.example.ui.theme.BotBridgeThemeTokens
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.M3EMotion

@Composable
fun ConsoleScreen(
    settings: BotSettings,
    nanoState: NanoModelState,
    sttState: SttUiState,
    vadTelemetry: VadTelemetry,
    bargeInTelemetry: BargeInTelemetry = BargeInTelemetry(),
    serverState: ServerState,
    bleState: BleUiState,
    displayFrame: EspDisplayFrame,
    turns: List<ChatTurn>,
    threads: List<ConversationThreadMeta> = emptyList(),
    activeThreadId: String = "default",
    contextTokensUsed: Int = 0,
    activeTimers: List<ActiveTimer> = emptyList(),
    memories: List<AgentMemoryEntry> = emptyList(),
    tasks: List<AgentTask> = emptyList(),
    onAddMemory: (String, String, String, Int?, Boolean) -> Unit = { _, _, _, _, _ -> },
    onUpdateMemory: (String, String, String, String, Int?, Boolean) -> Unit = { _, _, _, _, _, _ -> },
    onToggleMemoryPinned: (String) -> Unit = {},
    onRescoreAllMemories: () -> Unit = {},
    onDeleteMemory: (String) -> Unit = {},
    onAddTask: (String, String) -> Unit = { _, _ -> },
    onUpdateTask: (String, String, String) -> Unit = { _, _, _ -> },
    onToggleTaskDone: (String) -> Unit = {},
    onDeleteTask: (String) -> Unit = {},
    isBusy: Boolean,
    isSpeaking: Boolean,
    playbackLevel: Float,
    nanoToolsSupported: Boolean = false,
    activeToolLabel: String? = null,
    onNewChat: () -> Unit,
    onCreateThread: (String?) -> Unit = { onNewChat() },
    onSelectThread: (String) -> Unit = {},
    onRenameThread: (String, String) -> Unit = { _, _ -> },
    onDeleteThread: (String) -> Unit = {},
    onExportThread: (Boolean) -> Pair<String, String> = { "Chat" to "" },
    onCancelTimer: (String) -> Unit = {},
    onNotice: (String) -> Unit = {},
    onSendMessage: (String) -> Unit,
    onToggleMic: () -> Unit,
    followUpActive: Boolean = false,
    onToggleFollowUp: () -> Unit = {},
    onToggleVad: () -> Unit,
    onStopSpeaking: () -> Unit,
    onReplayAudio: (String, String, RobotEmotion) -> Unit,
    onReplayUserAudio: (String, String) -> Unit = { _, _ -> },
    onSelectDisplayStyle: (DisplayStyle) -> Unit,
    onSelectPreset: (SavedVoicePreset) -> Unit,
    onCheckNano: () -> Unit,
    onDownloadNano: () -> Unit,
    onOpenBleTab: () -> Unit,
    onOpenApiTab: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val semantic = BotBridgeThemeTokens.semantic
    var draftText by rememberSaveable { mutableStateOf("") }
    var micPermissionMessage by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingPermissionAction by rememberSaveable { mutableStateOf("mic") }
    var showThreadsSheet by rememberSaveable { mutableStateOf(false) }
    var showMemorySheet by rememberSaveable { mutableStateOf(false) }
    val listState = rememberLazyListState()

    if (showThreadsSheet) {
        ThreadsAndExportSheet(
            threads = threads,
            activeThreadId = activeThreadId,
            contextTokensUsed = contextTokensUsed,
            onDismiss = { showThreadsSheet = false },
            onCreateThread = onCreateThread,
            onSelectThread = onSelectThread,
            onRenameThread = onRenameThread,
            onDeleteThread = onDeleteThread,
            onExportThread = onExportThread,
            onNotice = onNotice
        )
    }

    if (showMemorySheet) {
        MemoryTasksManagerSheet(
            memories = memories,
            tasks = tasks,
            onDismiss = { showMemorySheet = false },
            onAddMemory = onAddMemory,
            onUpdateMemory = onUpdateMemory,
            onToggleMemoryPinned = onToggleMemoryPinned,
            onRescoreAllMemories = onRescoreAllMemories,
            onDeleteMemory = onDeleteMemory,
            onAddTask = onAddTask,
            onUpdateTask = onUpdateTask,
            onToggleTaskDone = onToggleTaskDone,
            onDeleteTask = onDeleteTask
        )
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            micPermissionMessage = null
            when (pendingPermissionAction) {
                "vad" -> onToggleVad()
                "followup" -> onToggleFollowUp()
                else -> onToggleMic()
            }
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
        // Clean top bar: connectivity pills on the left, Threads & New actions on the right
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val bleColor = when (bleState.connectionState) {
                    BleConnectionState.READY -> semantic.green
                    BleConnectionState.SCANNING,
                    BleConnectionState.CONNECTING,
                    BleConnectionState.DISCOVERING,
                    BleConnectionState.SUBSCRIBING,
                    BleConnectionState.WAITING_RECONNECT -> semantic.blue
                    BleConnectionState.ERROR -> semantic.danger
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                }
                val bleBg = when (bleState.connectionState) {
                    BleConnectionState.READY -> semantic.greenContainer
                    BleConnectionState.ERROR -> MaterialTheme.colorScheme.errorContainer
                    else -> MaterialTheme.colorScheme.surfaceContainerHigh
                }
                Surface(
                    onClick = onOpenBleTab,
                    shape = PillShape,
                    color = bleBg,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("ble_status_pill")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(PillShape)
                                .background(bleColor)
                        )
                        val blePillLabel = when (bleState.connectionState) {
                            BleConnectionState.READY -> "BLE ON"
                            BleConnectionState.SCANNING,
                            BleConnectionState.CONNECTING,
                            BleConnectionState.DISCOVERING,
                            BleConnectionState.SUBSCRIBING,
                            BleConnectionState.WAITING_RECONNECT -> "BLE..."
                            BleConnectionState.ERROR -> "BLE ERR"
                            else -> "BLE OFF"
                        }
                        Text(
                            text = blePillLabel,
                            fontFamily = JetBrainsMonoFontFamily,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = bleColor,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }

                val apiColor = if (serverState.isRunning) semantic.green else MaterialTheme.colorScheme.onSurfaceVariant
                val apiBg = if (serverState.isRunning) semantic.greenContainer else MaterialTheme.colorScheme.surfaceContainerHigh
                Surface(
                    onClick = onOpenApiTab,
                    shape = PillShape,
                    color = apiBg,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("api_status_pill")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(PillShape)
                                .background(apiColor)
                        )
                        Text(
                            text = if (serverState.isRunning) ":${serverState.port}" else "HTTP",
                            fontFamily = JetBrainsMonoFontFamily,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = apiColor,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                IconButton(
                    onClick = { showThreadsSheet = true },
                    modifier = Modifier.testTag("threads_sheet_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Forum,
                        contentDescription = stringResource(R.string.cd_threads_button),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp)
                    )
                }

                FilledTonalButton(
                    onClick = {
                        draftText = ""
                        onNewChat()
                    },
                    shape = PillShape,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                    ),
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("new_chat_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = stringResource(R.string.action_new_chat),
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }

        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item(key = "esp_output") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    EspOutputPreview(
                        frame = displayFrame,
                        displayStyle = settings.displayStyle,
                        audioLevel = activeAudioLevel
                    )

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        DisplayStyle.entries.forEach { style ->
                            val selected = settings.displayStyle == style
                            FilterChip(
                                selected = selected,
                                onClick = { onSelectDisplayStyle(style) },
                                label = {
                                    Text(
                                        text = style.label,
                                        style = MaterialTheme.typography.labelLarge
                                    )
                                },
                                shape = PillShape,
                                border = null,
                                colors = FilterChipDefaults.filterChipColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                                    labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    selectedContainerColor = MaterialTheme.colorScheme.tertiaryContainer,
                                    selectedLabelColor = MaterialTheme.colorScheme.onTertiaryContainer
                                ),
                                modifier = Modifier
                                    .height(48.dp)
                                    .testTag("display_chip_${style.name.lowercase()}")
                            )
                        }
                    }
                }
            }

            item(key = "nano_strip") {
                ExpressiveNanoStatusCard(
                    state = nanoState,
                    nanoToolsSupported = nanoToolsSupported,
                    onCheck = onCheckNano,
                    onDownload = onDownloadNano
                )
            }

            val activeRollingSummary = threads.firstOrNull { it.id == activeThreadId }?.rollingSummary.orEmpty()
            if (memories.isNotEmpty() || activeRollingSummary.isNotBlank()) {
                item(key = "memory_summary_pills") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (memories.isNotEmpty()) {
                            val pinnedCount = memories.count { it.pinned }
                            val memLabel = if (pinnedCount > 0) {
                                "${memories.size} memories • $pinnedCount pinned"
                            } else {
                                "${memories.size} ${if (memories.size == 1) "memory" else "memories"} loaded"
                            }
                            Surface(
                                onClick = { showMemorySheet = true },
                                shape = PillShape,
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("active_memory_pill")
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Psychology,
                                        contentDescription = "Manage saved memories",
                                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = memLabel,
                                        fontFamily = JetBrainsMonoFontFamily,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                        }
                        if (activeRollingSummary.isNotBlank()) {
                            Surface(
                                onClick = { showThreadsSheet = true },
                                shape = PillShape,
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("rolling_summary_pill")
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.AutoStories,
                                        contentDescription = "View rolling compaction summary",
                                        tint = semantic.blue,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = "Summary active",
                                        fontFamily = JetBrainsMonoFontFamily,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = semantic.blue,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (activeTimers.isNotEmpty()) {
                item(key = "active_timers_strip") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        activeTimers.forEach { timer ->
                            Surface(
                                shape = PillShape,
                                color = semantic.amberContainer,
                                modifier = Modifier.height(48.dp)
                            ) {
                                Row(
                                    modifier = Modifier.padding(start = 12.dp, end = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Timer,
                                        contentDescription = null,
                                        tint = semantic.amber,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = "${timer.label} ${TimerManager.formatDuration(timer.remainingSeconds)}",
                                        fontFamily = JetBrainsMonoFontFamily,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = semantic.amber
                                    )
                                    IconButton(
                                        onClick = { onCancelTimer(timer.id) },
                                        modifier = Modifier.testTag("cancel_timer_${timer.id}")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Close,
                                            contentDescription = "Cancel timer",
                                            tint = semantic.amber,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (turns.isNotEmpty()) {
                item(key = "context_budget_chip") {
                    val budget = AgentOrchestrator.ESTIMATED_BUDGET_TOKENS
                    val ratio = (contextTokensUsed.toFloat() / budget.toFloat()).coerceIn(0f, 1f)
                    val chipColor = if (ratio >= 0.8f) semantic.amber else MaterialTheme.colorScheme.onSurfaceVariant
                    val chipBg = if (ratio >= 0.8f) semantic.amberContainer else MaterialTheme.colorScheme.surfaceContainerLow
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val activeTitle = threads.firstOrNull { it.id == activeThreadId }?.title ?: "Desk Chat"
                        Text(
                            text = activeTitle,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        ExpressivePillBadge(
                            text = "~${contextTokensUsed}/${budget} TOK",
                            containerColor = chipBg,
                            contentColor = chipColor
                        )
                    }
                }
            }

            item(key = "vad_strip") {
                ExpressiveVadCard(
                    telemetry = vadTelemetry,
                    bargeIn = bargeInTelemetry,
                    followUpActive = followUpActive,
                    autoTriggerAsr = settings.vadConfig.autoTriggerAsr,
                    onToggleFollowUp = {
                        val granted = ContextCompat.checkSelfPermission(
                            context,
                            Manifest.permission.RECORD_AUDIO
                        ) == PackageManager.PERMISSION_GRANTED
                        if (granted) {
                            micPermissionMessage = null
                            onToggleFollowUp()
                        } else {
                            pendingPermissionAction = "followup"
                            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    },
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
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    settings.allPresets.forEach { preset ->
                        val selected = settings.selectedPresetId == preset.id
                        FilterChip(
                            selected = selected,
                            onClick = { onSelectPreset(preset) },
                            label = {
                                Text(
                                    text = if (preset.isBuiltIn) preset.name else "${preset.name} *",
                                    style = MaterialTheme.typography.labelLarge
                                )
                            },
                            shape = PillShape,
                            border = null,
                            colors = FilterChipDefaults.filterChipColors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainer,
                                labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                selectedContainerColor = MaterialTheme.colorScheme.primary,
                                selectedLabelColor = MaterialTheme.colorScheme.onPrimary
                            ),
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("preset_chip_${preset.id}")
                        )
                    }
                }
            }

            if (turns.isEmpty()) {
                item(key = "empty_chat") {
                    ExpressiveSectionCard(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        contentPadding = 20.dp,
                        spacing = 10.dp
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            ScallopIconBadge(
                                icon = Icons.Rounded.SmartToy,
                                containerColor = MaterialTheme.colorScheme.primaryContainer,
                                iconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                size = 48.dp,
                                iconSize = 24.dp,
                                lobes = 8
                            )
                            Column {
                                Text(
                                    text = "Ready for a new chat",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "${activePreset?.name ?: "Custom"}  •  ${"%.2f".format(settings.dspParams.pitchShift)}x  •  ${settings.dspParams.bitcrushBits}-bit",
                                    fontFamily = JetBrainsMonoFontFamily,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                        Text(
                            text = settings.robotPersona,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            } else {
                items(items = turns, key = { it.id }) { turn ->
                    when (turn.role) {
                        ChatTurn.Role.TOOL_CALL, ChatTurn.Role.TOOL_RESULT -> ToolTraceRow(turn = turn)
                        else -> ChatTurnRow(
                            turn = turn,
                            onReplay = {
                                if (turn.role == ChatTurn.Role.USER && !turn.userAudioPath.isNullOrBlank()) {
                                    onReplayUserAudio(turn.userAudioPath, turn.text)
                                } else {
                                    turn.audioId?.let { id -> onReplayAudio(id, turn.text, turn.emotion) }
                                }
                            }
                        )
                    }
                }
            }

            if (activeToolLabel != null) {
                item(key = "active_tool_strip") {
                    Surface(
                        shape = PillShape,
                        color = semantic.amberContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            ScallopIconBadge(
                                icon = Icons.Rounded.Build,
                                containerColor = semantic.amber.copy(alpha = 0.2f),
                                iconColor = semantic.amber,
                                size = 32.dp,
                                iconSize = 16.dp,
                                lobes = 8,
                                spinning = true
                            )
                            Text(
                                text = "AGENT CALL  •  $activeToolLabel",
                                fontFamily = JetBrainsMonoFontFamily,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = semantic.amber,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            item(key = "bottom_spacer") {
                Spacer(modifier = Modifier.height(8.dp))
            }
        }

        // Animated live STT / permission banner
        AnimatedVisibility(
            visible = sttState.isListening || sttState.lastError != null || micPermissionMessage != null,
            enter = fadeIn(M3EMotion.effectsSpring()) + expandVertically(M3EMotion.spatialSpring()),
            exit = fadeOut(M3EMotion.effectsSpring()) + shrinkVertically(M3EMotion.spatialSpring())
        ) {
            val bannerText = when {
                sttState.isListening && sttState.partialText.isNotBlank() -> sttState.partialText
                sttState.isListening -> if (sttState.isOnDevice) "Listening on-device..." else "Listening..."
                micPermissionMessage != null -> micPermissionMessage.orEmpty()
                else -> sttState.lastError.orEmpty()
            }
            val bannerBg = if (sttState.isListening) semantic.amberContainer else MaterialTheme.colorScheme.errorContainer
            val bannerInk = if (sttState.isListening) semantic.amber else semantic.danger
            Surface(
                shape = PillShape,
                color = bannerBg,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Mic,
                        contentDescription = null,
                        tint = bannerInk,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = bannerText,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                        color = bannerInk,
                        maxLines = 2
                    )
                }
            }
        }

        // Expressive pill composer bar
        Surface(
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val micBg by animateColorAsState(
                    targetValue = if (sttState.isListening) semantic.amber else MaterialTheme.colorScheme.secondaryContainer,
                    animationSpec = M3EMotion.effectsSpring(),
                    label = "mic_btn_bg"
                )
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
                    shape = PillShape,
                    color = micBg,
                    modifier = Modifier
                        .size(50.dp)
                        .testTag("mic_button")
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = if (sttState.isListening) Icons.Rounded.Stop else Icons.Rounded.Mic,
                            contentDescription = stringResource(R.string.cd_mic_button),
                            tint = if (sttState.isListening) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }

                OutlinedTextField(
                    value = draftText,
                    onValueChange = { draftText = it },
                    placeholder = {
                        Text(
                            text = stringResource(R.string.hint_prompt_input),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    },
                    singleLine = true,
                    shape = PillShape,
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
                        unfocusedBorderColor = Color.Transparent,
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("prompt_input")
                )

                if (isSpeaking) {
                    Surface(
                        onClick = onStopSpeaking,
                        shape = PillShape,
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier = Modifier
                            .size(50.dp)
                            .testTag("stop_speaking_button")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.Stop,
                                contentDescription = stringResource(R.string.action_stop),
                                tint = semantic.danger,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }
                } else {
                    val canSend = draftText.isNotBlank() && !isBusy
                    val sendBg by animateColorAsState(
                        targetValue = if (canSend) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest,
                        animationSpec = M3EMotion.effectsSpring(),
                        label = "send_btn_bg"
                    )
                    Surface(
                        onClick = {
                            if (canSend) {
                                onSendMessage(draftText)
                                draftText = ""
                            }
                        },
                        shape = PillShape,
                        color = sendBg,
                        modifier = Modifier
                            .size(50.dp)
                            .testTag("send_button")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            if (isBusy) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    strokeWidth = 2.5.dp,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.Send,
                                    contentDescription = stringResource(R.string.cd_send_button),
                                    tint = if (canSend) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ExpressiveNanoStatusCard(
    state: NanoModelState,
    nanoToolsSupported: Boolean,
    onCheck: () -> Unit,
    onDownload: () -> Unit
) {
    val semantic = BotBridgeThemeTokens.semantic
    val badgeBg = when (state) {
        NanoModelState.Available -> semantic.greenContainer
        NanoModelState.Downloadable, is NanoModelState.Downloading -> semantic.blueContainer
        is NanoModelState.Unavailable, is NanoModelState.Error -> semantic.amberContainer
        NanoModelState.Checking -> MaterialTheme.colorScheme.surfaceContainerHighest
    }
    val accentColor = when (state) {
        NanoModelState.Available -> semantic.green
        NanoModelState.Downloadable, is NanoModelState.Downloading -> semantic.blue
        is NanoModelState.Unavailable, is NanoModelState.Error -> semantic.amber
        NanoModelState.Checking -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val text = when (state) {
        NanoModelState.Checking -> "Checking Gemini Nano via AICore..."
        NanoModelState.Available -> if (nanoToolsSupported) {
            "Gemini Nano ready • native tool calls"
        } else {
            "Gemini Nano ready • JSON tool loop"
        }
        NanoModelState.Downloadable -> "Gemini Nano ready to download"
        is NanoModelState.Downloading -> {
            val mb = state.bytesDownloaded / (1024f * 1024f)
            if (mb > 0f) "Downloading Nano • ${"%.1f".format(mb)} MB" else "Downloading Gemini Nano..."
        }
        is NanoModelState.Unavailable -> "Nano unavailable • direct TTS fallback"
        is NanoModelState.Error -> "Nano error: ${state.message}"
    }

    Surface(
        shape = ExpressiveCardShape,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            ScallopIconBadge(
                icon = Icons.Rounded.AutoAwesome,
                containerColor = badgeBg,
                iconColor = accentColor,
                size = 36.dp,
                iconSize = 18.dp,
                lobes = 8,
                spinning = state is NanoModelState.Downloading || state == NanoModelState.Checking
            )
            Text(
                text = text,
                fontFamily = JetBrainsMonoFontFamily,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurface,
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
                            tint = semantic.blue,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
                is NanoModelState.Downloading, NanoModelState.Checking -> {
                    Box(
                        modifier = Modifier.size(48.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.5.dp,
                            color = accentColor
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
                            modifier = Modifier.size(20.dp)
                        )
                    }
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
    val semantic = BotBridgeThemeTokens.semantic
    val isUser = turn.role == ChatTurn.Role.USER
    val bubbleShape = if (isUser) {
        RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp, bottomStart = 24.dp, bottomEnd = 6.dp)
    } else {
        RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp, bottomStart = 6.dp, bottomEnd = 24.dp)
    }
    val bubbleBg = if (isUser) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val textColor = if (isUser) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSurface
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (isUser) Alignment.End else Alignment.Start
    ) {
        Surface(
            shape = bubbleShape,
            color = bubbleBg,
            modifier = Modifier.widthIn(max = 560.dp)
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (isUser) "YOU  •  ${turn.source}" else "BOTBRIDGE  •  ${turn.source}",
                        fontFamily = JetBrainsMonoFontFamily,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = if (isUser) MaterialTheme.colorScheme.primary else semantic.green
                    )
                    val canReplay = (!isUser && turn.audioId != null) || (isUser && !turn.userAudioPath.isNullOrBlank())
                    if (canReplay) {
                        Row(
                            modifier = Modifier
                                .clip(PillShape)
                                .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                                .clickable(onClick = onReplay)
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.PlayArrow,
                                contentDescription = stringResource(R.string.cd_play_audio),
                                tint = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = "Play",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }

                Text(
                    text = turn.text,
                    style = MaterialTheme.typography.bodyLarge,
                    color = textColor
                )

                turn.trace?.let { trace ->
                    val metrics = buildList {
                        if (trace.toolCallCount > 0) add("${trace.toolCallCount} tool(s)")
                        else trace.toolUsed?.let { add("tool:$it") }
                        trace.toolMode?.takeIf { it != "none" && it != "tts_only" }?.let { add(it) }
                        if (trace.ttfaMs > 0) add("ttfa ${trace.ttfaMs}ms")
                        if (trace.sttMs > 0) add("stt ${trace.sttMs}ms")
                        if (trace.llmMs > 0) add("llm ${trace.llmMs}ms")
                        if (trace.ttsMs > 0) add("tts ${trace.ttsMs}ms")
                        if (trace.dspMs > 0) add("dsp ${trace.dspMs}ms")
                        if (trace.wavBytes > 0) add("${trace.wavBytes / 1024}KB")
                    }.joinToString("  /  ")
                    if (metrics.isNotEmpty()) {
                        Text(
                            text = metrics,
                            fontFamily = JetBrainsMonoFontFamily,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    trace.spokenText?.let { spoken ->
                        Text(
                            text = "tts: \"$spoken\"",
                            fontFamily = JetBrainsMonoFontFamily,
                            style = MaterialTheme.typography.labelSmall,
                            color = semantic.blue
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ToolTraceRow(turn: ChatTurn) {
    val semantic = BotBridgeThemeTokens.semantic
    var expanded by rememberSaveable(turn.id) { mutableStateOf(false) }
    val isCall = turn.role == ChatTurn.Role.TOOL_CALL
    val tc = turn.toolCall
    val accent = when {
        isCall -> semantic.amber
        tc?.success == false -> semantic.danger
        else -> semantic.blue
    }
    val container = when {
        isCall -> semantic.amberContainer.copy(alpha = 0.65f)
        tc?.success == false -> MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.65f)
        else -> semantic.blueContainer.copy(alpha = 0.65f)
    }
    val header = if (isCall) {
        "CALL #${tc?.turnIndex ?: 1}  •  ${tc?.toolName ?: "tool"}"
    } else {
        "RESULT #${tc?.turnIndex ?: 1}  •  ${tc?.toolName ?: "tool"}  (${tc?.durationMs ?: 0}ms)"
    }
    val preview = if (isCall) {
        tc?.argumentsJson ?: turn.text
    } else {
        tc?.summary?.ifBlank { turn.text } ?: turn.text
    }
    val detail = if (isCall) tc?.argumentsJson else tc?.resultJson

    Surface(
        onClick = { expanded = !expanded },
        shape = RoundedCornerShape(18.dp),
        color = container,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("tool_trace_${turn.id}")
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = header,
                    fontFamily = JetBrainsMonoFontFamily,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = accent,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Icon(
                    imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = if (expanded) "Collapse tool trace" else "Expand tool trace",
                    tint = accent,
                    modifier = Modifier.size(18.dp)
                )
            }
            Text(
                text = preview,
                fontFamily = JetBrainsMonoFontFamily,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = if (expanded) 12 else 2,
                overflow = TextOverflow.Ellipsis
            )
            AnimatedVisibility(
                visible = expanded && !detail.isNullOrBlank(),
                enter = fadeIn(M3EMotion.effectsSpring()) + expandVertically(M3EMotion.spatialSpring()),
                exit = fadeOut(M3EMotion.effectsSpring()) + shrinkVertically(M3EMotion.spatialSpring())
            ) {
                Text(
                    text = detail.orEmpty(),
                    fontFamily = JetBrainsMonoFontFamily,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = 0.7f))
                        .padding(10.dp)
                )
            }
        }
    }
}

@Composable
private fun ExpressiveVadCard(
    telemetry: VadTelemetry,
    bargeIn: BargeInTelemetry = BargeInTelemetry(),
    followUpActive: Boolean = false,
    autoTriggerAsr: Boolean = false,
    onToggleFollowUp: () -> Unit = {},
    onToggle: () -> Unit
) {
    val semantic = BotBridgeThemeTokens.semantic
    val bargeInLive = !telemetry.isMonitoring &&
        (bargeIn.state == BargeInState.ARMED || bargeIn.state == BargeInState.DUCKED)
    val activeEnergy = if (bargeInLive) bargeIn.energyDbfs else telemetry.energyDbfs
    val activeThreshold = if (bargeInLive) bargeIn.thresholdDbfs else telemetry.thresholdDbfs
    val showingLive = telemetry.isMonitoring || bargeInLive

    val stateColor = when {
        bargeInLive && bargeIn.state == BargeInState.DUCKED -> semantic.amber
        bargeInLive && bargeIn.state == BargeInState.ARMED -> semantic.green
        telemetry.state == VadState.SPEECH || telemetry.state == VadState.ONSET -> semantic.green
        telemetry.state == VadState.TRAILING_SILENCE -> semantic.amber
        telemetry.state == VadState.END_OF_SPEECH -> semantic.blue
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val levelFrac = ((activeEnergy + 72f) / 72f).coerceIn(0f, 1f)
    val threshFrac = ((activeThreshold + 72f) / 72f).coerceIn(0f, 1f)

    ExpressiveSectionCard(
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        contentPadding = 14.dp,
        spacing = 10.dp
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.weight(1f)
            ) {
                ScallopIconBadge(
                    icon = Icons.Rounded.GraphicEq,
                    containerColor = if (showingLive) stateColor.copy(alpha = 0.18f) else MaterialTheme.colorScheme.surfaceContainerHighest,
                    iconColor = if (showingLive) stateColor else MaterialTheme.colorScheme.onSurfaceVariant,
                    size = 38.dp,
                    iconSize = 19.dp,
                    lobes = 8,
                    spinning = (telemetry.isMonitoring && (telemetry.state == VadState.SPEECH || telemetry.state == VadState.ONSET)) ||
                        (bargeInLive && bargeIn.state == BargeInState.DUCKED)
                )
                Column {
                    Text(
                        text = when {
                            telemetry.isMonitoring -> "VAD • ${telemetry.state.name}"
                            bargeInLive -> "Barge-In • ${bargeIn.state.label}"
                            else -> "Voice Activity"
                        },
                        style = MaterialTheme.typography.titleSmall,
                        color = if (showingLive) stateColor else MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = telemetry.error ?: when {
                            telemetry.isMonitoring -> "${telemetry.energyDbfs.toInt()} dBFS  •  thr ${telemetry.thresholdDbfs.toInt()}  •  utt ${telemetry.completedUtterances}"
                            bargeInLive -> "${bargeIn.energyDbfs.toInt()} dBFS  •  thr ${bargeIn.thresholdDbfs.toInt()}  •  AEC live"
                            autoTriggerAsr -> "Idle • Auto-ASR ready"
                            else -> "Idle • monitor only (Auto-ASR off)"
                        },
                        fontFamily = JetBrainsMonoFontFamily,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (telemetry.error != null) semantic.danger else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (telemetry.isMonitoring) {
                Button(
                    onClick = onToggle,
                    shape = PillShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                        contentColor = semantic.danger
                    ),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("vad_toggle_button")
                ) {
                    Text("Stop", style = MaterialTheme.typography.labelLarge)
                }
            } else {
                FilledTonalButton(
                    onClick = onToggle,
                    shape = PillShape,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("vad_toggle_button")
                ) {
                    Text("Start VAD", style = MaterialTheme.typography.labelLarge)
                }
            }
        }

        // Expressive thick pill dBFS meter bar with adaptive threshold marker
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(10.dp)
                .clip(PillShape)
                .background(MaterialTheme.colorScheme.surfaceContainerHighest)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(if (showingLive) levelFrac else 0.04f)
                    .height(10.dp)
                    .clip(PillShape)
                    .background(stateColor)
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth(threshFrac)
                    .height(10.dp),
                contentAlignment = Alignment.CenterEnd
            ) {
                Box(
                    modifier = Modifier
                        .width(4.dp)
                        .height(10.dp)
                        .clip(PillShape)
                        .background(semantic.amber)
                )
            }
        }

        if (bargeIn.state != BargeInState.OFF || followUpActive) {
            val (bColor, bBg) = when {
                bargeIn.state == BargeInState.DUCKED -> semantic.amber to semantic.amberContainer
                bargeIn.state == BargeInState.ARMED -> semantic.green to semantic.greenContainer
                bargeIn.state == BargeInState.INTERRUPTED -> semantic.blue to semantic.blueContainer
                followUpActive -> semantic.green to semantic.greenContainer
                else -> MaterialTheme.colorScheme.onSurfaceVariant to MaterialTheme.colorScheme.surfaceContainerHigh
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (followUpActive) {
                    ExpressivePillBadge(
                        text = "FOLLOW-UP LOOP",
                        containerColor = semantic.greenContainer,
                        contentColor = semantic.green,
                        dotColor = semantic.green
                    )
                }
                if (bargeIn.state != BargeInState.OFF) {
                    ExpressivePillBadge(
                        text = "BARGE-IN • ${bargeIn.state.label}",
                        containerColor = bBg,
                        contentColor = bColor,
                        dotColor = bColor
                    )
                }
                if (bargeIn.aecActive) {
                    ExpressivePillBadge(
                        text = "AEC",
                        containerColor = semantic.greenContainer,
                        contentColor = semantic.green
                    )
                }
                if (bargeIn.voskGrammarActive) {
                    ExpressivePillBadge(
                        text = "KWS",
                        containerColor = semantic.blueContainer,
                        contentColor = semantic.blue
                    )
                }
                if (bargeIn.state == BargeInState.ARMED || bargeIn.state == BargeInState.DUCKED) {
                    ExpressivePillBadge(
                        text = "${bargeIn.energyDbfs.toInt()}/${bargeIn.thresholdDbfs.toInt()} dB",
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                bargeIn.lastMatchedKeyword?.let { kw ->
                    Text(
                        text = "last: \"$kw\"",
                        fontFamily = JetBrainsMonoFontFamily,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            bargeIn.error?.let { err ->
                Text(
                    text = err,
                    style = MaterialTheme.typography.labelSmall,
                    color = semantic.danger,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically
        ) {
            FilledTonalButton(
                onClick = onToggleFollowUp,
                shape = PillShape,
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = if (followUpActive) semantic.greenContainer else MaterialTheme.colorScheme.surfaceContainerHighest,
                    contentColor = if (followUpActive) semantic.green else MaterialTheme.colorScheme.onSurface
                ),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                modifier = Modifier
                    .height(48.dp)
                    .testTag("followup_toggle_button")
            ) {
                Icon(
                    imageVector = if (followUpActive) Icons.Rounded.Stop else Icons.Rounded.Mic,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = if (followUpActive) stringResource(R.string.action_end_followup) else stringResource(R.string.action_followup),
                    style = MaterialTheme.typography.labelLarge
                )
            }
        }
    }
}
