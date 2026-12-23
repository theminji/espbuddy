package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ai.SystemPromptBuilder
import com.example.audio.TtsTextNormalizer
import com.example.audio.VadConfig
import com.example.data.BotSettings
import com.example.data.DspParams
import com.example.data.HuggingFaceModelRecommendation
import com.example.data.ImportedOnnxModel
import com.example.data.RECOMMENDED_HF_MODELS
import com.example.data.SavedVoicePreset
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.SignalAmber
import com.example.ui.theme.SignalBlue
import com.example.ui.theme.SignalGreen
import com.example.ui.theme.StatusError
import kotlin.math.roundToInt

@Composable
fun VoiceLabScreen(
    settings: BotSettings,
    isTtsReady: Boolean,
    importedModels: List<ImportedOnnxModel>,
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
    onTestVoice: () -> Unit,
    onPlayChirp: () -> Unit,
    onImportOnnx: (Uri) -> Unit,
    onSelectOnnx: (String?) -> Unit,
    onDeleteOnnx: (ImportedOnnxModel) -> Unit,
    onCopiedNotice: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val dsp = settings.dspParams
    val activePreset = settings.allPresets.firstOrNull { it.id == settings.selectedPresetId }
    var showSaveDialog by remember { mutableStateOf(false) }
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

    if (showSaveDialog) {
        SavePresetDialog(
            dsp = dsp,
            systemPrompt = settings.robotPersona,
            onDismiss = { showSaveDialog = false },
            onConfirm = { name, note ->
                onSaveNewPreset(name, note)
                showSaveDialog = false
            }
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .widthIn(max = 720.dp)
    ) {
        // Clean flat header bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(
                    text = "Voice & Prompt Lab",
                    style = MaterialTheme.typography.titleLarge
                )
                Text(
                    text = if (isTtsReady) "TTS ready  •  16 kHz PCM" else "TTS missing  •  chirp fallback",
                    fontFamily = JetBrainsMonoFontFamily,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isTtsReady) SignalGreen else SignalAmber
                )
            }
            Button(
                onClick = { showSaveDialog = true },
                shape = RoundedCornerShape(6.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                modifier = Modifier
                    .height(48.dp)
                    .testTag("save_preset_dialog_button")
            ) {
                Icon(Icons.Rounded.BookmarkAdd, null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Save preset", style = MaterialTheme.typography.labelLarge)
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Quick audio test row
            item(key = "quick_actions") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onTestVoice,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("test_voice_button")
                    ) {
                        Icon(Icons.Rounded.PlayArrow, null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Test voice")
                    }
                    OutlinedButton(
                        onClick = onPlayChirp,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("play_chirp_button")
                    ) {
                        Icon(Icons.Rounded.MusicNote, null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Chirp")
                    }
                    if (activePreset != null && !activePreset.isBuiltIn) {
                        Button(
                            onClick = { onUpdateExistingPreset(activePreset) },
                            shape = RoundedCornerShape(8.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                                contentColor = MaterialTheme.colorScheme.onBackground
                            ),
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("update_preset_button")
                        ) {
                            Icon(Icons.Rounded.Save, null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Update")
                        }
                    }
                }
            }

            // Custom system prompt editor (saved together with presets!)
            item(key = "system_prompt_editor") {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(10.dp))
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "System prompt",
                                style = MaterialTheme.typography.titleSmall
                            )
                            Text(
                                text = "Saved inside preset",
                                fontFamily = JetBrainsMonoFontFamily,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        OutlinedTextField(
                            value = settings.robotPersona,
                            onValueChange = onUpdatePersona,
                            minLines = 3,
                            maxLines = 6,
                            shape = RoundedCornerShape(8.dp),
                            placeholder = {
                                Text("Instructions sent to Gemini Nano before user input...")
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("system_prompt_input")
                        )
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLowest,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Text(
                                    text = "AUTO-APPENDED (even for saved presets)",
                                    fontFamily = JetBrainsMonoFontFamily,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = SignalGreen
                                )
                                Text(
                                    text = runtimeContextPreview,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }

            // Tools & TTS Text Preprocessing card
            item(key = "tools_and_normalizer") {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(10.dp))
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(text = "Tools & text preprocessing", style = MaterialTheme.typography.titleMedium)

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Enable simple tools", style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    "weather, time, battery, calc, coin, dice, timer",
                                    fontFamily = JetBrainsMonoFontFamily,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = settings.toolsEnabled,
                                onCheckedChange = onUpdateToolsEnabled,
                                colors = SwitchDefaults.colors(
                                    checkedTrackColor = SignalGreen,
                                    checkedThumbColor = MaterialTheme.colorScheme.onPrimary
                                ),
                                modifier = Modifier.testTag("tools_toggle")
                            )
                        }

                        OutlinedTextField(
                            value = settings.defaultCity,
                            onValueChange = onUpdateDefaultCity,
                            label = { Text("Default weather city") },
                            singleLine = true,
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("default_city_input")
                        )

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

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
                                    checkedTrackColor = SignalGreen,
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
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("normalizer_sample_input")
                        )
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLowest,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = TtsTextNormalizer.normalize(normalizerSample),
                                fontFamily = JetBrainsMonoFontFamily,
                                style = MaterialTheme.typography.labelSmall,
                                color = SignalBlue,
                                modifier = Modifier.padding(10.dp)
                            )
                        }
                    }
                }
            }

            // Voice Activity Detection (VAD) tuning card
            item(key = "vad_settings") {
                val vad = settings.vadConfig
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(10.dp))
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(text = "Voice Activity Detection (VAD)", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = "Runs on-phone over live mic and ESP32 /api/audio streams (16 kHz).",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        DspSliderRow(
                            label = "SNR margin above noise floor",
                            valueText = "+${"%.1f".format(vad.marginDb)} dB",
                            value = vad.marginDb,
                            range = 3f..20f,
                            onValueChange = { onUpdateVadConfig(vad.copy(marginDb = it)) }
                        )
                        DspSliderRow(
                            label = "Minimum energy gate",
                            valueText = "${vad.minEnergyDbfs.roundToInt()} dBFS",
                            value = vad.minEnergyDbfs,
                            range = -65f..-24f,
                            onValueChange = { onUpdateVadConfig(vad.copy(minEnergyDbfs = it)) }
                        )
                        DspSliderRow(
                            label = "Speech onset debounce",
                            valueText = "${vad.onsetMs} ms",
                            value = vad.onsetMs.toFloat(),
                            range = 60f..360f,
                            onValueChange = { onUpdateVadConfig(vad.copy(onsetMs = it.roundToInt())) }
                        )
                        DspSliderRow(
                            label = "End-of-speech silence",
                            valueText = "${vad.endSilenceMs} ms",
                            value = vad.endSilenceMs.toFloat(),
                            range = 300f..2000f,
                            onValueChange = { onUpdateVadConfig(vad.copy(endSilenceMs = it.roundToInt())) }
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Auto-trigger ASR on speech", style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    "Hands phone mic to SpeechRecognizer when VAD triggers",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = vad.autoTriggerAsr,
                                onCheckedChange = { onUpdateVadConfig(vad.copy(autoTriggerAsr = it)) },
                                colors = SwitchDefaults.colors(
                                    checkedTrackColor = SignalGreen,
                                    checkedThumbColor = MaterialTheme.colorScheme.onPrimary
                                ),
                                modifier = Modifier.testTag("vad_auto_asr_toggle")
                            )
                        }
                    }
                }
            }

            // Saved presets list (Custom first if any, then Built-in)
            item(key = "presets_header") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(text = "Presets", style = MaterialTheme.typography.titleMedium)
                    Text(
                        text = "${settings.customPresets.size} saved",
                        fontFamily = JetBrainsMonoFontFamily,
                        style = MaterialTheme.typography.labelSmall,
                        color = SignalBlue
                    )
                }
            }

            val orderedPresets = settings.customPresets + settings.allPresets.filter { it.isBuiltIn }
            items(items = orderedPresets, key = { it.id }) { preset ->
                PresetRowCard(
                    preset = preset,
                    selected = settings.selectedPresetId == preset.id,
                    onSelect = { onSelectPreset(preset) },
                    onDelete = { onDeletePreset(preset) }
                )
            }

            // DSP sliders
            item(key = "dsp_controls") {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(10.dp))
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(text = "DSP parameters", style = MaterialTheme.typography.titleMedium)
                        DspSliderRow(
                            label = "Pitch shift",
                            valueText = "${"%.2f".format(dsp.pitchShift)}x",
                            value = dsp.pitchShift,
                            range = 0.85f..1.55f,
                            onValueChange = { onUpdateDsp(dsp.copy(pitchShift = it)) }
                        )
                        DspSliderRow(
                            label = "Speaking rate",
                            valueText = "${"%.2f".format(dsp.speakingRate)}x",
                            value = dsp.speakingRate,
                            range = 0.75f..1.5f,
                            onValueChange = { onUpdateDsp(dsp.copy(speakingRate = it)) }
                        )
                        DspSliderRow(
                            label = "Ring-mod frequency",
                            valueText = "${dsp.ringModHz.roundToInt()} Hz",
                            value = dsp.ringModHz,
                            range = 0f..240f,
                            onValueChange = { onUpdateDsp(dsp.copy(ringModHz = it)) }
                        )
                        DspSliderRow(
                            label = "Ring-mod mix",
                            valueText = "${(dsp.ringModMix * 100).roundToInt()}%",
                            value = dsp.ringModMix,
                            range = 0f..0.75f,
                            onValueChange = { onUpdateDsp(dsp.copy(ringModMix = it)) }
                        )
                        DspSliderRow(
                            label = "Comb shimmer",
                            valueText = "${(dsp.combMix * 100).roundToInt()}%",
                            value = dsp.combMix,
                            range = 0f..0.6f,
                            onValueChange = { onUpdateDsp(dsp.copy(combMix = it)) }
                        )
                        DspSliderRow(
                            label = "Bit depth",
                            valueText = if (dsp.bitcrushBits >= 16) "16-bit (off)" else "${dsp.bitcrushBits}-bit",
                            value = dsp.bitcrushBits.toFloat(),
                            range = 5f..16f,
                            onValueChange = { onUpdateDsp(dsp.copy(bitcrushBits = it.roundToInt())) }
                        )

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Intro / outro chirp", style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    "Synthesize short sine sweeps around speech",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = dsp.robotChirpEnabled,
                                onCheckedChange = { onUpdateDsp(dsp.copy(robotChirpEnabled = it)) },
                                colors = SwitchDefaults.colors(
                                    checkedTrackColor = SignalGreen,
                                    checkedThumbColor = MaterialTheme.colorScheme.onPrimary
                                ),
                                modifier = Modifier.testTag("chirp_toggle")
                            )
                        }
                    }
                }
            }

            // ONNX model slot
            item(key = "onnx_slot") {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(10.dp))
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(text = "Hugging Face .onnx slot", style = MaterialTheme.typography.titleMedium)
                            Text(
                                text = "Import a downloaded .onnx file to validate its graph with ONNX Runtime.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        OutlinedButton(
                            onClick = { onnxPicker.launch(arrayOf("*/*")) },
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("import_onnx_button")
                        ) {
                            Icon(Icons.Rounded.UploadFile, null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(stringResource(R.string.action_import_onnx))
                        }

                        importedModels.forEach { model ->
                            val isActive = settings.activeOnnxModelId == model.id
                            Surface(
                                onClick = { onSelectOnnx(if (isActive) null else model.id) },
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .border(
                                        1.dp,
                                        if (isActive) SignalBlue else MaterialTheme.colorScheme.outlineVariant,
                                        RoundedCornerShape(8.dp)
                                    )
                            ) {
                                Row(
                                    modifier = Modifier.padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = model.fileName,
                                            fontFamily = JetBrainsMonoFontFamily,
                                            style = MaterialTheme.typography.labelMedium,
                                            color = if (model.validOnnx) SignalBlue else StatusError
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
                                            tint = StatusError
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Researched models list (clean flat reference cards)
            item(key = "hf_header") {
                Text(text = "Reference Hugging Face TTS models", style = MaterialTheme.typography.titleMedium)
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
    onSelect: () -> Unit,
    onDelete: () -> Unit
) {
    Surface(
        onClick = onSelect,
        shape = RoundedCornerShape(8.dp),
        color = if (selected) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier
            .fillMaxWidth()
            .border(
                width = 1.dp,
                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                shape = RoundedCornerShape(8.dp)
            )
            .testTag("voice_preset_${preset.id}")
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (selected) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp)
                )
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = preset.name,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    if (!preset.isBuiltIn) {
                        Text(
                            text = "SAVED",
                            fontFamily = JetBrainsMonoFontFamily,
                            style = MaterialTheme.typography.labelSmall,
                            color = SignalBlue,
                            modifier = Modifier
                                .background(MaterialTheme.colorScheme.tertiaryContainer, RoundedCornerShape(4.dp))
                                .padding(horizontal = 5.dp, vertical = 1.dp)
                        )
                    }
                }
                Text(
                    text = "${"%.2f".format(preset.dsp.pitchShift)}x  •  ${preset.dsp.ringModHz.roundToInt()}Hz  •  ${preset.dsp.bitcrushBits}b" +
                        if (preset.note.isNotBlank()) "  •  ${preset.note}" else "",
                    fontFamily = JetBrainsMonoFontFamily,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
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
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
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
    onDismiss: () -> Unit,
    onConfirm: (name: String, note: String) -> Unit
) {
    var name by rememberSaveable { mutableStateOf("") }
    var note by rememberSaveable { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        title = { Text("Save voice & prompt preset", style = MaterialTheme.typography.titleMedium) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Preset name") },
                    placeholder = { Text("e.g. Tiny Helper") },
                    singleLine = true,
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
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    text = "Includes DSP (${"%.2f".format(dsp.pitchShift)}x, ${dsp.ringModHz.roundToInt()}Hz, ${dsp.bitcrushBits}b) and current system prompt (${systemPrompt.length} chars).",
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
                modifier = Modifier.testTag("confirm_save_preset_button")
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

@Composable
private fun DspSliderRow(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit
) {
    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(text = label, style = MaterialTheme.typography.bodyMedium)
            Text(
                text = valueText,
                fontFamily = JetBrainsMonoFontFamily,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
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
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(10.dp))
    ) {
        Column(
            modifier = Modifier.padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(end = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = model.name,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "${model.sizeLabel}  •  ${model.sampleRate}",
                    fontFamily = JetBrainsMonoFontFamily,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Text(
                text = model.summary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(end = 8.dp)
            )
            Text(
                text = model.tuningNote,
                style = MaterialTheme.typography.bodySmall,
                color = SignalGreen,
                modifier = Modifier.padding(end = 8.dp)
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = model.repoId,
                    fontFamily = JetBrainsMonoFontFamily,
                    style = MaterialTheme.typography.labelSmall,
                    color = SignalBlue,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = onCopyRepo) {
                    Icon(
                        imageVector = Icons.Rounded.ContentCopy,
                        contentDescription = "Copy repository ID",
                        tint = SignalBlue,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
    }
}
