package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ai.AgentToolRegistry
import com.example.ai.SystemPromptBuilder
import com.example.audio.TtsTextNormalizer
import com.example.audio.BargeInConfig
import com.example.audio.BargeInState
import com.example.audio.BargeInTelemetry
import com.example.audio.GenAiSpeechState
import com.example.audio.VadConfig
import com.example.audio.VoskModelState
import com.example.data.AgentMemoryEntry
import com.example.data.AgentTask
import com.example.data.BotSettings
import com.example.data.DspParams
import com.example.data.HuggingFaceModelRecommendation
import com.example.data.ImportedOnnxModel
import com.example.data.RECOMMENDED_HF_MODELS
import com.example.data.SavedVoicePreset
import com.example.ui.components.ExpressiveCardHeader
import com.example.ui.components.ExpressiveInnerShape
import com.example.ui.components.ExpressivePillBadge
import com.example.ui.components.ExpressiveSectionCard
import com.example.ui.components.MemoryTasksManagerSheet
import com.example.ui.components.PillShape
import com.example.ui.components.ScallopBadgeShape
import com.example.ui.components.ScallopIconBadge
import com.example.ui.theme.BotBridgeThemeTokens
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.M3EMotion
import kotlin.math.roundToInt

@Composable
fun VoiceLabScreen(
    settings: BotSettings,
    isTtsReady: Boolean,
    importedModels: List<ImportedOnnxModel>,
    voskState: VoskModelState = VoskModelState.NotInstalled,
    genAiSpeechState: GenAiSpeechState = GenAiSpeechState.Checking,
    onCheckGenAiSpeech: () -> Unit = {},
    onDownloadGenAiSpeech: () -> Unit = {},
    memories: List<AgentMemoryEntry> = emptyList(),
    tasks: List<AgentTask> = emptyList(),
    savedMemoryCount: Int = memories.size,
    savedTaskCount: Int = tasks.size,
    onClearMemories: () -> Unit = {},
    onClearTasks: () -> Unit = {},
    onAddMemory: (String, String, String, Int?, Boolean) -> Unit = { _, _, _, _, _ -> },
    onUpdateMemory: (String, String, String, String, Int?, Boolean) -> Unit = { _, _, _, _, _, _ -> },
    onToggleMemoryPinned: (String) -> Unit = {},
    onRescoreAllMemories: () -> Unit = {},
    onDeleteMemory: (String) -> Unit = {},
    onAddTask: (String, String) -> Unit = { _, _ -> },
    onUpdateTask: (String, String, String) -> Unit = { _, _, _ -> },
    onToggleTaskDone: (String) -> Unit = {},
    onDeleteTask: (String) -> Unit = {},
    onDownloadVosk: () -> Unit = {},
    onImportVoskZip: (Uri) -> Unit = {},
    onDeleteVosk: () -> Unit = {},
    onSelectPreset: (SavedVoicePreset) -> Unit,
    onSaveNewPreset: (name: String, note: String) -> Unit,
    onUpdateExistingPreset: (SavedVoicePreset) -> Unit,
    onDeletePreset: (SavedVoicePreset) -> Unit,
    onUpdateDsp: (DspParams) -> Unit,
    onUpdatePersona: (String) -> Unit,
    onUpdateDefaultCity: (String) -> Unit,
    onUpdatePreprocessTts: (Boolean) -> Unit,
    onUpdateToolsEnabled: (Boolean) -> Unit,
    onUpdateVadConfig: (VadConfig) -> Unit,
    bargeInTelemetry: BargeInTelemetry = BargeInTelemetry(),
    onUpdateBargeInConfig: (BargeInConfig) -> Unit = {},
    onUpdateAutoFollowUp: (Boolean) -> Unit = {},
    onTestVoice: () -> Unit,
    onPlayChirp: () -> Unit,
    onImportOnnx: (Uri) -> Unit,
    onSelectOnnx: (String?) -> Unit,
    onDeleteOnnx: (ImportedOnnxModel) -> Unit,
    onCopiedNotice: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val semantic = BotBridgeThemeTokens.semantic
    val dsp = settings.dspParams
    val activePreset = settings.allPresets.firstOrNull { it.id == settings.selectedPresetId }
    val hasUnsavedEdits = activePreset != null && !activePreset.isBuiltIn && (
        activePreset.dsp != dsp || activePreset.systemPrompt.trim() != settings.robotPersona.trim()
    )
    var showSaveDialog by remember { mutableStateOf(false) }
    var showManagerSheet by rememberSaveable { mutableStateOf(false) }
    var normalizerSample by rememberSaveable {
        mutableStateOf("Today is 2026-12-23 at 14:05. It's 72°F and the ESP32 is $12.50.")
    }
    val runtimeContextPreview = remember(settings.defaultCity, settings.toolsEnabled) {
        SystemPromptBuilder.liveContextBlock(settings.defaultCity)
    }

    val onnxPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri?.let(onImportOnnx)
    }

    val voskZipPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri?.let(onImportVoskZip)
    }

    if (showSaveDialog) {
        SavePresetDialog(
            dsp = dsp,
            systemPrompt = settings.robotPersona,
            existingNames = settings.allPresets.map { it.name },
            onDismiss = { showSaveDialog = false },
            onConfirm = { name, note ->
                onSaveNewPreset(name, note)
                showSaveDialog = false
            }
        )
    }

    if (showManagerSheet) {
        MemoryTasksManagerSheet(
            memories = memories,
            tasks = tasks,
            onDismiss = { showManagerSheet = false },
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

    Column(
        modifier = modifier
            .fillMaxSize()
            .widthIn(max = 720.dp)
    ) {
        // Bold expressive header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.label_voice_lab_title),
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onBackground
                )
                ExpressivePillBadge(
                    text = if (isTtsReady) "TTS READY • 16 kHz" else "CHIRP FALLBACK",
                    containerColor = if (isTtsReady) semantic.greenContainer else semantic.amberContainer,
                    contentColor = if (isTtsReady) semantic.green else semantic.amber,
                    dotColor = if (isTtsReady) semantic.green else semantic.amber,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
            Button(
                onClick = { showSaveDialog = true },
                shape = PillShape,
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                modifier = Modifier
                    .height(48.dp)
                    .testTag("save_preset_dialog_button")
            ) {
                Icon(Icons.Rounded.BookmarkAdd, null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(stringResource(R.string.action_save), style = MaterialTheme.typography.labelLarge)
            }
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Expressive pill quick-test row
            item(key = "quick_actions") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilledTonalButton(
                        onClick = onTestVoice,
                        shape = PillShape,
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .height(50.dp)
                            .testTag("test_voice_button")
                    ) {
                        Icon(Icons.Rounded.PlayArrow, null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Test voice", style = MaterialTheme.typography.labelLarge)
                    }
                    FilledTonalButton(
                        onClick = onPlayChirp,
                        shape = PillShape,
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                        ),
                        modifier = Modifier
                            .height(50.dp)
                            .testTag("play_chirp_button")
                    ) {
                        Icon(Icons.Rounded.MusicNote, null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Chirp", style = MaterialTheme.typography.labelLarge)
                    }
                    if (activePreset != null && !activePreset.isBuiltIn) {
                        Button(
                            onClick = { onUpdateExistingPreset(activePreset) },
                            shape = PillShape,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.tertiary,
                                contentColor = MaterialTheme.colorScheme.onTertiary
                            ),
                            modifier = Modifier
                                .height(50.dp)
                                .testTag("update_preset_button")
                        ) {
                            Icon(Icons.Rounded.Save, null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Update", style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }

            // System prompt card
            item(key = "system_prompt_editor") {
                ExpressiveSectionCard {
                    ExpressiveCardHeader(
                        icon = Icons.Rounded.RecordVoiceOver,
                        title = "System prompt",
                        subtitle = "Saved together with each voice preset",
                        badgeColor = MaterialTheme.colorScheme.primaryContainer,
                        iconTint = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                    OutlinedTextField(
                        value = settings.robotPersona,
                        onValueChange = onUpdatePersona,
                        minLines = 3,
                        maxLines = 6,
                        shape = ExpressiveInnerShape,
                        placeholder = { Text("Instructions sent to Gemini Nano before user input...") },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = MaterialTheme.colorScheme.primary,
                            unfocusedBorderColor = Color.Transparent,
                            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("system_prompt_input")
                    )
                    Surface(
                        shape = ExpressiveInnerShape,
                        color = semantic.greenContainer.copy(alpha = 0.72f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = "AUTO-APPENDED RUNTIME CONTEXT",
                                fontFamily = JetBrainsMonoFontFamily,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = semantic.green
                            )
                            Text(
                                text = runtimeContextPreview,
                                fontFamily = JetBrainsMonoFontFamily,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }
            }

            // Agent Tools & TTS Text Preprocessing card
            item(key = "tools_and_normalizer") {
                ExpressiveSectionCard {
                    ExpressiveCardHeader(
                        icon = Icons.Rounded.Build,
                        title = "Agent tools & text prep",
                        subtitle = "Multi-turn tool loop + speech normalization",
                        badgeColor = semantic.blueContainer,
                        iconTint = semantic.blue
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Enable agent tools (${AgentToolRegistry.specs.size})", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "Native ML Kit calls with JSON fallback",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = settings.toolsEnabled,
                            onCheckedChange = onUpdateToolsEnabled,
                            colors = SwitchDefaults.colors(
                                checkedTrackColor = MaterialTheme.colorScheme.primary,
                                checkedThumbColor = MaterialTheme.colorScheme.onPrimary
                            ),
                            modifier = Modifier.testTag("tools_toggle")
                        )
                    }

                    var showAllTools by rememberSaveable { mutableStateOf(false) }
                    Surface(
                        onClick = { showAllTools = !showAllTools },
                        shape = ExpressiveInnerShape,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("toggle_tool_catalog_button")
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "REGISTERED TOOLS (${AgentToolRegistry.specs.size})",
                                    fontFamily = JetBrainsMonoFontFamily,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = semantic.blue
                                )
                                Icon(
                                    imageVector = if (showAllTools) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                    contentDescription = if (showAllTools) "Hide tools" else "Show all tools",
                                    tint = semantic.blue,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            AnimatedVisibility(
                                visible = showAllTools,
                                enter = fadeIn(M3EMotion.effectsSpring()) + expandVertically(M3EMotion.spatialSpring()),
                                exit = fadeOut(M3EMotion.effectsSpring()) + shrinkVertically(M3EMotion.spatialSpring())
                            ) {
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    AgentToolRegistry.specs.forEach { spec ->
                                        Column {
                                            Text(
                                                text = "${spec.name} [${spec.category}]",
                                                fontFamily = JetBrainsMonoFontFamily,
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.Bold,
                                                color = MaterialTheme.colorScheme.onSurface
                                            )
                                            Text(
                                                text = spec.description,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                }
                            }
                            if (!showAllTools) {
                                Text(
                                    text = AgentToolRegistry.specs.joinToString(", ") { it.name },
                                    fontFamily = JetBrainsMonoFontFamily,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    FilledTonalButton(
                        onClick = { showManagerSheet = true },
                        shape = PillShape,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("manage_memories_tasks_button")
                    ) {
                        Text(
                            "${stringResource(R.string.action_manage_memory)} ($savedMemoryCount / $savedTaskCount)",
                            style = MaterialTheme.typography.labelLarge
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilledTonalButton(
                            onClick = onClearMemories,
                            enabled = savedMemoryCount > 0,
                            shape = PillShape,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("clear_memories_button")
                        ) {
                            Text("Clear Mem ($savedMemoryCount)", style = MaterialTheme.typography.labelLarge)
                        }
                        FilledTonalButton(
                            onClick = onClearTasks,
                            enabled = savedTaskCount > 0,
                            shape = PillShape,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("clear_tasks_button")
                        ) {
                            Text("Clear Tasks ($savedTaskCount)", style = MaterialTheme.typography.labelLarge)
                        }
                    }

                    OutlinedTextField(
                        value = settings.defaultCity,
                        onValueChange = onUpdateDefaultCity,
                        label = { Text("Default weather city") },
                        singleLine = true,
                        shape = ExpressiveInnerShape,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = MaterialTheme.colorScheme.primary,
                            unfocusedBorderColor = Color.Transparent,
                            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("default_city_input")
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Preprocess TTS text", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "Expand numbers, dates, times, currency & units",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = settings.preprocessTtsText,
                            onCheckedChange = onUpdatePreprocessTts,
                            colors = SwitchDefaults.colors(
                                checkedTrackColor = MaterialTheme.colorScheme.primary,
                                checkedThumbColor = MaterialTheme.colorScheme.onPrimary
                            ),
                            modifier = Modifier.testTag("preprocess_tts_toggle")
                        )
                    }

                    OutlinedTextField(
                        value = normalizerSample,
                        onValueChange = { normalizerSample = it },
                        label = { Text("Normalizer test input") },
                        singleLine = false,
                        maxLines = 2,
                        shape = ExpressiveInnerShape,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = MaterialTheme.colorScheme.primary,
                            unfocusedBorderColor = Color.Transparent,
                            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("normalizer_sample_input")
                    )
                    Surface(
                        shape = ExpressiveInnerShape,
                        color = semantic.blueContainer.copy(alpha = 0.72f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = TtsTextNormalizer.normalize(normalizerSample),
                            fontFamily = JetBrainsMonoFontFamily,
                            style = MaterialTheme.typography.labelSmall,
                            color = semantic.blue,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }
            }

            // VAD tuning card
            item(key = "vad_settings") {
                val vad = settings.vadConfig
                ExpressiveSectionCard {
                    ExpressiveCardHeader(
                        icon = Icons.Rounded.Mic,
                        title = "Voice Activity Detection",
                        subtitle = "Runs on-phone at 16 kHz PCM",
                        badgeColor = MaterialTheme.colorScheme.secondaryContainer,
                        iconTint = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                    ExpressiveSliderRow(
                        label = "SNR margin above noise floor",
                        valueText = "+${"%.1f".format(vad.marginDb)} dB",
                        value = vad.marginDb,
                        range = 3f..20f,
                        onValueChange = { onUpdateVadConfig(vad.copy(marginDb = it)) }
                    )
                    ExpressiveSliderRow(
                        label = "Minimum energy gate",
                        valueText = "${vad.minEnergyDbfs.roundToInt()} dBFS",
                        value = vad.minEnergyDbfs,
                        range = -65f..-24f,
                        onValueChange = { onUpdateVadConfig(vad.copy(minEnergyDbfs = it)) }
                    )
                    ExpressiveSliderRow(
                        label = "Speech onset debounce",
                        valueText = "${vad.onsetMs} ms",
                        value = vad.onsetMs.toFloat(),
                        range = 60f..360f,
                        onValueChange = { onUpdateVadConfig(vad.copy(onsetMs = it.roundToInt())) }
                    )
                    ExpressiveSliderRow(
                        label = "End-of-speech silence",
                        valueText = "${vad.endSilenceMs} ms",
                        value = vad.endSilenceMs.toFloat(),
                        range = 300f..2000f,
                        onValueChange = { onUpdateVadConfig(vad.copy(endSilenceMs = it.roundToInt())) }
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Auto-trigger ASR on speech", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "Hands phone mic to SpeechRecognizer on onset",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = vad.autoTriggerAsr,
                            onCheckedChange = { onUpdateVadConfig(vad.copy(autoTriggerAsr = it)) },
                            colors = SwitchDefaults.colors(
                                checkedTrackColor = MaterialTheme.colorScheme.primary,
                                checkedThumbColor = MaterialTheme.colorScheme.onPrimary
                            ),
                            modifier = Modifier.testTag("vad_auto_asr_toggle")
                        )
                    }
                }
            }

            // Hands-free Barge-In (AEC + Duck-then-Cancel + Stop Grammar) card
            item(key = "barge_in_settings") {
                val bi = settings.bargeInConfig
                val voskReady = voskState is VoskModelState.Ready
                ExpressiveSectionCard {
                    ExpressiveCardHeader(
                        icon = Icons.Rounded.GraphicEq,
                        title = stringResource(R.string.label_barge_in_title),
                        subtitle = stringResource(R.string.label_barge_in_subtitle),
                        badgeColor = when (bargeInTelemetry.state) {
                            BargeInState.DUCKED -> semantic.amberContainer
                            BargeInState.ARMED -> semantic.greenContainer
                            BargeInState.INTERRUPTED -> semantic.blueContainer
                            else -> MaterialTheme.colorScheme.tertiaryContainer
                        },
                        iconTint = when (bargeInTelemetry.state) {
                            BargeInState.DUCKED -> semantic.amber
                            BargeInState.ARMED -> semantic.green
                            BargeInState.INTERRUPTED -> semantic.blue
                            else -> MaterialTheme.colorScheme.onTertiaryContainer
                        }
                    )

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ExpressivePillBadge(
                            text = if (bargeInTelemetry.aecAvailable) "AEC HW" else "AEC N/A",
                            containerColor = if (bargeInTelemetry.aecAvailable && bi.useAecAndNs) semantic.greenContainer else MaterialTheme.colorScheme.surfaceContainerHighest,
                            contentColor = if (bargeInTelemetry.aecAvailable && bi.useAecAndNs) semantic.green else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        ExpressivePillBadge(
                            text = if (voskReady) "VOSK KWS" else "NO VOSK",
                            containerColor = if (voskReady) semantic.blueContainer else semantic.amberContainer,
                            contentColor = if (voskReady) semantic.blue else semantic.amber
                        )
                        ExpressivePillBadge(
                            text = bargeInTelemetry.state.label,
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            contentColor = MaterialTheme.colorScheme.onSurface
                        )
                        if (bargeInTelemetry.state == BargeInState.ARMED || bargeInTelemetry.state == BargeInState.DUCKED) {
                            ExpressivePillBadge(
                                text = "${bargeInTelemetry.energyDbfs.toInt()}/${bargeInTelemetry.thresholdDbfs.toInt()} dB",
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                                contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Enable voice interrupt", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "Arms automatically while BotBridge is speaking",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = bi.enabled,
                            onCheckedChange = { onUpdateBargeInConfig(bi.copy(enabled = it)) },
                            colors = SwitchDefaults.colors(
                                checkedTrackColor = MaterialTheme.colorScheme.primary,
                                checkedThumbColor = MaterialTheme.colorScheme.onPrimary
                            ),
                            modifier = Modifier.testTag("barge_in_enabled_toggle")
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Auto follow-up listening", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "Reopens mic after every reply until stopped or ESP powers off",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = settings.autoFollowUp,
                            onCheckedChange = onUpdateAutoFollowUp,
                            colors = SwitchDefaults.colors(
                                checkedTrackColor = MaterialTheme.colorScheme.primary,
                                checkedThumbColor = MaterialTheme.colorScheme.onPrimary
                            ),
                            modifier = Modifier.testTag("auto_followup_toggle")
                        )
                    }

                    if (bi.enabled) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Echo canceller & noise suppressor", style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    "Uses VOICE_COMMUNICATION path to ignore self-speech",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = bi.useAecAndNs,
                                onCheckedChange = { onUpdateBargeInConfig(bi.copy(useAecAndNs = it)) },
                                colors = SwitchDefaults.colors(
                                    checkedTrackColor = MaterialTheme.colorScheme.primary,
                                    checkedThumbColor = MaterialTheme.colorScheme.onPrimary
                                ),
                                modifier = Modifier.testTag("barge_in_aec_toggle")
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Require stop keyword or wake phrase", style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    "Ignores background conversations via Vosk grammar",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = bi.requireKeyword,
                                onCheckedChange = { onUpdateBargeInConfig(bi.copy(requireKeyword = it)) },
                                colors = SwitchDefaults.colors(
                                    checkedTrackColor = MaterialTheme.colorScheme.primary,
                                    checkedThumbColor = MaterialTheme.colorScheme.onPrimary
                                ),
                                modifier = Modifier.testTag("barge_in_keyword_toggle")
                            )
                        }

                        OutlinedTextField(
                            value = bi.wakePhrase,
                            onValueChange = { onUpdateBargeInConfig(bi.copy(wakePhrase = it)) },
                            label = { Text("Optional wake phrase (e.g. hey bot)") },
                            singleLine = true,
                            shape = ExpressiveInnerShape,
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = MaterialTheme.colorScheme.primary,
                                unfocusedBorderColor = Color.Transparent,
                                focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("barge_in_wake_input")
                        )

                        OutlinedTextField(
                            value = bi.stopKeywords,
                            onValueChange = { onUpdateBargeInConfig(bi.copy(stopKeywords = it)) },
                            label = { Text("Stop keywords (comma-separated)") },
                            minLines = 1,
                            maxLines = 2,
                            shape = ExpressiveInnerShape,
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = MaterialTheme.colorScheme.primary,
                                unfocusedBorderColor = Color.Transparent,
                                focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("barge_in_keywords_input")
                        )

                        ExpressiveSliderRow(
                            label = "Duck volume during check",
                            valueText = "${(bi.duckVolume * 100).roundToInt()}%",
                            value = bi.duckVolume,
                            range = 0.05f..0.50f,
                            onValueChange = { onUpdateBargeInConfig(bi.copy(duckVolume = it)) }
                        )
                        ExpressiveSliderRow(
                            label = "Barge-in SNR margin",
                            valueText = "+${"%.1f".format(bi.marginDb)} dB",
                            value = bi.marginDb,
                            range = 6f..22f,
                            onValueChange = { onUpdateBargeInConfig(bi.copy(marginDb = it)) }
                        )
                        ExpressiveSliderRow(
                            label = "Speech onset to duck",
                            valueText = "${bi.onsetMs} ms",
                            value = bi.onsetMs.toFloat(),
                            range = 150f..600f,
                            onValueChange = { onUpdateBargeInConfig(bi.copy(onsetMs = it.roundToInt())) }
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Listen immediately after interrupt", style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    "Opens STT right after cancelling reply",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = bi.autoResumeListeningAfterInterrupt,
                                onCheckedChange = { onUpdateBargeInConfig(bi.copy(autoResumeListeningAfterInterrupt = it)) },
                                colors = SwitchDefaults.colors(
                                    checkedTrackColor = MaterialTheme.colorScheme.primary,
                                    checkedThumbColor = MaterialTheme.colorScheme.onPrimary
                                ),
                                modifier = Modifier.testTag("barge_in_autoresume_toggle")
                            )
                        }

                        if (!voskReady) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("Fallback without Vosk", style = MaterialTheme.typography.bodyMedium)
                                    Text(
                                        "Allow sustained loud speech to cancel without keyword check",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = semantic.amber
                                    )
                                }
                                Switch(
                                    checked = bi.allowVoiceCancelWithoutVosk,
                                    onCheckedChange = { onUpdateBargeInConfig(bi.copy(allowVoiceCancelWithoutVosk = it)) },
                                    colors = SwitchDefaults.colors(
                                        checkedTrackColor = MaterialTheme.colorScheme.primary,
                                        checkedThumbColor = MaterialTheme.colorScheme.onPrimary
                                    ),
                                    modifier = Modifier.testTag("barge_in_fallback_toggle")
                                )
                            }
                        }

                        bargeInTelemetry.error?.let { err ->
                            Text(text = err, style = MaterialTheme.typography.bodySmall, color = semantic.danger)
                        }
                    }

                    Text(
                        text = "Tip: keep mic and speaker on the same device (phone or ESP32-S3 with ESP-SR) so echo cancellation stays locked without wireless drift.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // ML Kit GenAI Speech Recognition (isolated WAV transcription + saved user voice clips)
            item(key = "genai_speech_asr") {
                val isReady = genAiSpeechState is GenAiSpeechState.Available
                val isChecking = genAiSpeechState is GenAiSpeechState.Checking
                val isDownloading = genAiSpeechState is GenAiSpeechState.Downloading
                ExpressiveSectionCard {
                    ExpressiveCardHeader(
                        icon = Icons.Rounded.AutoAwesome,
                        title = "GenAI Speech Recognition",
                        subtitle = "Isolated Gemini Nano-backed transcription for saved voice clips",
                        badgeColor = when {
                            isReady -> semantic.greenContainer
                            isDownloading || genAiSpeechState is GenAiSpeechState.Downloadable -> semantic.blueContainer
                            else -> semantic.amberContainer
                        },
                        iconTint = when {
                            isReady -> semantic.green
                            isDownloading || genAiSpeechState is GenAiSpeechState.Downloadable -> semantic.blue
                            else -> semantic.amber
                        }
                    )
                    when (genAiSpeechState) {
                        is GenAiSpeechState.Available -> {
                            ExpressivePillBadge(
                                text = if (genAiSpeechState.isAdvanced) {
                                    "NANO ASR • ${genAiSpeechState.modeLabel}"
                                } else {
                                    "BASIC ASR • ${genAiSpeechState.modeLabel}"
                                },
                                containerColor = semantic.greenContainer,
                                contentColor = semantic.green,
                                dotColor = semantic.green
                            )
                            Text(
                                text = "VAD utterances are saved as WAV clips in chat and transcribed in a separate call outside Gemini Nano conversation history.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        GenAiSpeechState.Checking -> {
                            Text(
                                text = "Checking ML Kit GenAI Speech Recognition availability...",
                                fontFamily = JetBrainsMonoFontFamily,
                                style = MaterialTheme.typography.labelSmall,
                                color = semantic.amber
                            )
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(6.dp).clip(PillShape))
                        }
                        GenAiSpeechState.Downloadable -> {
                            Text(
                                text = "Speech model is downloadable on this device. Falls back to Vosk / Android STT until ready.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        is GenAiSpeechState.Downloading -> {
                            val mb = genAiSpeechState.bytesDownloaded / (1024f * 1024f)
                            Text(
                                text = if (mb > 0f) "Downloading speech pack • ${"%.1f".format(mb)} MB..." else "Downloading speech pack...",
                                fontFamily = JetBrainsMonoFontFamily,
                                style = MaterialTheme.typography.labelSmall,
                                color = semantic.blue
                            )
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(6.dp).clip(PillShape))
                        }
                        is GenAiSpeechState.Unavailable -> {
                            Text(
                                text = "${genAiSpeechState.reason} Using Vosk / Android STT fallback.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        is GenAiSpeechState.Error -> {
                            Text(
                                text = genAiSpeechState.message,
                                style = MaterialTheme.typography.bodySmall,
                                color = semantic.danger
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (genAiSpeechState is GenAiSpeechState.Downloadable) {
                            Button(
                                onClick = onDownloadGenAiSpeech,
                                shape = PillShape,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("download_genai_speech_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Download,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text("Download")
                            }
                        }
                        FilledTonalButton(
                            onClick = onCheckGenAiSpeech,
                            enabled = !isChecking && !isDownloading,
                            shape = PillShape,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("check_genai_speech_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text("Check Status")
                        }
                    }
                }
            }

            // Offline ASR (Vosk Small EN) card for ESP32 PCM audio over HTTP or BLE
            item(key = "vosk_offline_asr") {
                val isReady = voskState is VoskModelState.Ready
                val isBusyVosk = voskState is VoskModelState.Downloading ||
                    voskState is VoskModelState.Extracting ||
                    voskState is VoskModelState.Loading
                ExpressiveSectionCard {
                    ExpressiveCardHeader(
                        icon = Icons.Rounded.Mic,
                        title = "Offline ASR (Vosk Small EN)",
                        subtitle = "Fast ~40 MB on-device speech-to-text for ESP32 PCM",
                        badgeColor = if (isReady) semantic.greenContainer else semantic.blueContainer,
                        iconTint = if (isReady) semantic.green else semantic.blue
                    )
                    when (voskState) {
                        is VoskModelState.NotInstalled -> {
                            Text(
                                text = "Not installed. Download once or import a local Vosk .zip archive so /api/audio and BLE mic streams transcribe offline.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        is VoskModelState.Downloading -> {
                            val mbDone = voskState.bytesDownloaded / (1024f * 1024f)
                            val mbTotal = if (voskState.totalBytes > 0) voskState.totalBytes / (1024f * 1024f) else 0f
                            Text(
                                text = if (mbTotal > 0f) "Downloading ${"%.1f".format(mbDone)} / ${"%.1f".format(mbTotal)} MB..." else "Downloading ${"%.1f".format(mbDone)} MB...",
                                fontFamily = JetBrainsMonoFontFamily,
                                style = MaterialTheme.typography.labelSmall,
                                color = semantic.blue
                            )
                            LinearProgressIndicator(
                                progress = { voskState.progress.coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth().height(6.dp).clip(PillShape)
                            )
                        }
                        VoskModelState.Extracting -> {
                            Text("Extracting archive securely...", fontFamily = JetBrainsMonoFontFamily, style = MaterialTheme.typography.labelSmall, color = semantic.blue)
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(6.dp).clip(PillShape))
                        }
                        VoskModelState.Loading -> {
                            Text("Loading acoustic graph into memory...", fontFamily = JetBrainsMonoFontFamily, style = MaterialTheme.typography.labelSmall, color = semantic.amber)
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(6.dp).clip(PillShape))
                        }
                        is VoskModelState.Ready -> {
                            val mb = voskState.sizeBytes / (1024f * 1024f)
                            ExpressivePillBadge(
                                text = "READY • ${voskState.modelName} (${"%.1f".format(mb)} MB)",
                                containerColor = semantic.greenContainer,
                                contentColor = semantic.green,
                                dotColor = semantic.green
                            )
                        }
                        is VoskModelState.Error -> {
                            Text(
                                text = voskState.message,
                                style = MaterialTheme.typography.bodySmall,
                                color = semantic.danger
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = onDownloadVosk,
                            enabled = !isBusyVosk,
                            shape = PillShape,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("download_vosk_button")
                        ) {
                            Icon(Icons.Rounded.Download, null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(if (isReady) "Re-download" else stringResource(R.string.action_download_vosk), style = MaterialTheme.typography.labelLarge, maxLines = 1)
                        }
                        if (isReady) {
                            IconButton(
                                onClick = onDeleteVosk,
                                modifier = Modifier.testTag("delete_vosk_button")
                            ) {
                                Icon(Icons.Rounded.DeleteOutline, contentDescription = stringResource(R.string.cd_delete_model), tint = semantic.danger)
                            }
                        }
                    }
                    FilledTonalButton(
                        onClick = { voskZipPicker.launch(arrayOf("application/zip", "application/octet-stream", "*/*")) },
                        enabled = !isBusyVosk,
                        shape = PillShape,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("import_vosk_zip_button")
                    ) {
                        Icon(Icons.Rounded.UploadFile, null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.action_import_vosk), style = MaterialTheme.typography.labelLarge)
                    }
                }
            }

            // Saved presets list
            item(key = "presets_header") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Presets",
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    ExpressivePillBadge(
                        text = "${settings.customPresets.size} SAVED",
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
            }

            val orderedPresets = settings.customPresets + settings.allPresets.filter { it.isBuiltIn }
            items(items = orderedPresets, key = { it.id }) { preset ->
                val isSelected = settings.selectedPresetId == preset.id
                PresetRowCard(
                    preset = preset,
                    selected = isSelected,
                    hasUnsavedEdits = isSelected && hasUnsavedEdits,
                    onSelect = { onSelectPreset(preset) },
                    onDelete = { onDeletePreset(preset) }
                )
            }

            // DSP sliders card
            item(key = "dsp_controls") {
                ExpressiveSectionCard {
                    ExpressiveCardHeader(
                        icon = Icons.Rounded.Tune,
                        title = "DSP voice shaping",
                        subtitle = "Pitch, modulation, shimmer & bitcrush",
                        badgeColor = MaterialTheme.colorScheme.tertiaryContainer,
                        iconTint = MaterialTheme.colorScheme.onTertiaryContainer
                    )
                    ExpressiveSliderRow(
                        label = "Pitch shift",
                        valueText = "${"%.2f".format(dsp.pitchShift)}x",
                        value = dsp.pitchShift,
                        range = 0.85f..1.55f,
                        onValueChange = { onUpdateDsp(dsp.copy(pitchShift = it)) }
                    )
                    ExpressiveSliderRow(
                        label = "Speaking rate",
                        valueText = "${"%.2f".format(dsp.speakingRate)}x",
                        value = dsp.speakingRate,
                        range = 0.75f..1.5f,
                        onValueChange = { onUpdateDsp(dsp.copy(speakingRate = it)) }
                    )
                    ExpressiveSliderRow(
                        label = "Ring-mod frequency",
                        valueText = "${dsp.ringModHz.roundToInt()} Hz",
                        value = dsp.ringModHz,
                        range = 0f..240f,
                        onValueChange = { onUpdateDsp(dsp.copy(ringModHz = it)) }
                    )
                    ExpressiveSliderRow(
                        label = "Ring-mod mix",
                        valueText = "${(dsp.ringModMix * 100).roundToInt()}%",
                        value = dsp.ringModMix,
                        range = 0f..0.75f,
                        onValueChange = { onUpdateDsp(dsp.copy(ringModMix = it)) }
                    )
                    ExpressiveSliderRow(
                        label = "Comb shimmer",
                        valueText = "${(dsp.combMix * 100).roundToInt()}%",
                        value = dsp.combMix,
                        range = 0f..0.6f,
                        onValueChange = { onUpdateDsp(dsp.copy(combMix = it)) }
                    )
                    ExpressiveSliderRow(
                        label = "Bit depth",
                        valueText = if (dsp.bitcrushBits >= 16) "16-bit (off)" else "${dsp.bitcrushBits}-bit",
                        value = dsp.bitcrushBits.toFloat(),
                        range = 5f..16f,
                        onValueChange = { onUpdateDsp(dsp.copy(bitcrushBits = it.roundToInt())) }
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Intro / outro chirp", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "Synthesize playful sine sweeps around speech",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = dsp.robotChirpEnabled,
                            onCheckedChange = { onUpdateDsp(dsp.copy(robotChirpEnabled = it)) },
                            colors = SwitchDefaults.colors(
                                checkedTrackColor = MaterialTheme.colorScheme.primary,
                                checkedThumbColor = MaterialTheme.colorScheme.onPrimary
                            ),
                            modifier = Modifier.testTag("chirp_toggle")
                        )
                    }
                }
            }

            // ONNX model slot
            item(key = "onnx_slot") {
                ExpressiveSectionCard {
                    ExpressiveCardHeader(
                        icon = Icons.Rounded.Memory,
                        title = "Hugging Face .onnx slot",
                        subtitle = "Validate downloaded graphs with ONNX Runtime",
                        badgeColor = semantic.blueContainer,
                        iconTint = semantic.blue
                    )
                    FilledTonalButton(
                        onClick = { onnxPicker.launch(arrayOf("*/*")) },
                        shape = PillShape,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp)
                            .testTag("import_onnx_button")
                    ) {
                        Icon(Icons.Rounded.UploadFile, null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.action_import_onnx), style = MaterialTheme.typography.labelLarge)
                    }

                    importedModels.forEach { model ->
                        val isActive = settings.activeOnnxModelId == model.id
                        Surface(
                            onClick = { onSelectOnnx(if (isActive) null else model.id) },
                            shape = ExpressiveInnerShape,
                            color = if (isActive) semantic.blueContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = model.fileName,
                                        fontFamily = JetBrainsMonoFontFamily,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (model.validOnnx) semantic.blue else semantic.danger
                                    )
                                    Text(
                                        text = "${"%.1f".format(model.sizeBytes / (1024f * 1024f))} MB  •  ${model.statusNote}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                IconButton(onClick = { onDeleteOnnx(model) }) {
                                    Icon(
                                        imageVector = Icons.Rounded.DeleteOutline,
                                        contentDescription = stringResource(R.string.cd_delete_model),
                                        tint = semantic.danger
                                    )
                                }
                            }
                        }
                    }
                }
            }

            item(key = "hf_header") {
                Text(
                    text = "Reference TTS models",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.padding(horizontal = 4.dp)
                )
            }

            items(items = RECOMMENDED_HF_MODELS, key = { it.id }) { rec ->
                HfModelCard(
                    model = rec,
                    onCopyRepo = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("Hugging Face Repo", rec.repoId))
                        onCopiedNotice("Copied ${rec.repoId}")
                    }
                )
            }

            item(key = "lab_bottom") { Spacer(modifier = Modifier.height(12.dp)) }
        }
    }
}

@Composable
private fun PresetRowCard(
    preset: SavedVoicePreset,
    selected: Boolean,
    hasUnsavedEdits: Boolean = false,
    onSelect: () -> Unit,
    onDelete: () -> Unit
) {
    Surface(
        onClick = onSelect,
        shape = RoundedCornerShape(22.dp),
        color = if (selected) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainer
        },
        modifier = Modifier
            .fillMaxWidth()
            .testTag("voice_preset_${preset.id}")
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (selected) {
                ScallopIconBadge(
                    icon = Icons.Rounded.Check,
                    containerColor = MaterialTheme.colorScheme.primary,
                    iconColor = MaterialTheme.colorScheme.onPrimary,
                    size = 38.dp,
                    iconSize = 20.dp,
                    lobes = 8
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(ScallopBadgeShape(lobes = 8, depthFraction = 0.08f))
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (preset.isBuiltIn) Icons.Rounded.AutoAwesome else Icons.Rounded.GraphicEq,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = preset.name,
                        style = MaterialTheme.typography.titleSmall,
                        color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface
                    )
                    if (hasUnsavedEdits) {
                        val sem = BotBridgeThemeTokens.semantic
                        ExpressivePillBadge(
                            text = "UNSAVED",
                            containerColor = sem.amberContainer,
                            contentColor = sem.amber
                        )
                    } else if (!preset.isBuiltIn) {
                        ExpressivePillBadge(
                            text = "SAVED",
                            containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                            contentColor = MaterialTheme.colorScheme.onTertiaryContainer
                        )
                    }
                }
                Text(
                    text = "${"%.2f".format(preset.dsp.pitchShift)}x  •  ${preset.dsp.ringModHz.roundToInt()}Hz  •  ${preset.dsp.bitcrushBits}b" +
                        if (preset.note.isNotBlank()) "  •  ${preset.note}" else "",
                    fontFamily = JetBrainsMonoFontFamily,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (selected) {
                        MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f)
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
            }
            if (!preset.isBuiltIn) {
                IconButton(
                    onClick = onDelete,
                    modifier = Modifier.testTag("delete_preset_${preset.id}")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteOutline,
                        contentDescription = "Delete preset",
                        tint = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp)
                    )
                }
            } else {
                Spacer(modifier = Modifier.width(8.dp))
            }
        }
    }
}

@Composable
private fun SavePresetDialog(
    dsp: DspParams,
    systemPrompt: String,
    existingNames: List<String> = emptyList(),
    onDismiss: () -> Unit,
    onConfirm: (name: String, note: String) -> Unit
) {
    val semantic = BotBridgeThemeTokens.semantic
    var name by rememberSaveable { mutableStateOf("") }
    var note by rememberSaveable { mutableStateOf("") }
    val duplicateExists = name.trim().isNotEmpty() && existingNames.any { it.equals(name.trim(), ignoreCase = true) }

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(28.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        title = { Text("Save voice preset", style = MaterialTheme.typography.headlineSmall) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Preset name") },
                    placeholder = { Text("e.g. Tiny Helper") },
                    isError = duplicateExists,
                    supportingText = if (duplicateExists) {
                        { Text("A preset with this name already exists.", color = semantic.amber) }
                    } else null,
                    singleLine = true,
                    shape = ExpressiveInnerShape,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("preset_name_input")
                )
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it },
                    label = { Text("Note (optional)") },
                    placeholder = { Text("e.g. Higher chirp for TFT") },
                    singleLine = true,
                    shape = ExpressiveInnerShape,
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    text = "Includes DSP (${"%.2f".format(dsp.pitchShift)}x, ${dsp.ringModHz.roundToInt()}Hz, ${dsp.bitcrushBits}b) and system prompt (${systemPrompt.length} chars).",
                    fontFamily = JetBrainsMonoFontFamily,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(name, note) },
                enabled = name.isNotBlank(),
                shape = PillShape,
                modifier = Modifier.testTag("confirm_save_preset_button")
            ) {
                Text(if (duplicateExists) "Save copy" else stringResource(R.string.action_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, shape = PillShape) {
                Text("Cancel")
            }
        }
    )
}

@Composable
private fun ExpressiveSliderRow(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(text = label, style = MaterialTheme.typography.bodyMedium)
            ExpressivePillBadge(
                text = valueText,
                containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                contentColor = MaterialTheme.colorScheme.primary
            )
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onValueChange,
            valueRange = range,
            colors = SliderDefaults.colors(
                thumbColor = MaterialTheme.colorScheme.primary,
                activeTrackColor = MaterialTheme.colorScheme.primary,
                inactiveTrackColor = MaterialTheme.colorScheme.surfaceContainerHighest
            )
        )
    }
}

@Composable
private fun HfModelCard(
    model: HuggingFaceModelRecommendation,
    onCopyRepo: () -> Unit
) {
    val semantic = BotBridgeThemeTokens.semantic
    ExpressiveSectionCard(
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        contentPadding = 16.dp,
        spacing = 6.dp
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = model.name,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            ExpressivePillBadge(
                text = "${model.sizeLabel} • ${model.sampleRate}",
                containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Text(
            text = model.summary,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = model.tuningNote,
            style = MaterialTheme.typography.bodySmall,
            color = semantic.green
        )
        Surface(
            shape = PillShape,
            color = semantic.blueContainer.copy(alpha = 0.65f),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier.padding(start = 14.dp, end = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = model.repoId,
                    fontFamily = JetBrainsMonoFontFamily,
                    style = MaterialTheme.typography.labelSmall,
                    color = semantic.blue,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = onCopyRepo) {
                    Icon(
                        imageVector = Icons.Rounded.ContentCopy,
                        contentDescription = "Copy repository ID",
                        tint = semantic.blue,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}
