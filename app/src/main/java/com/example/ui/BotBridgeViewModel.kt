package com.example.ui

import android.app.Application
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.ai.GeminiNanoEngine
import com.example.ai.RobotToolCall
import com.example.ai.RobotTools
import com.example.ai.SystemPromptBuilder
import com.example.audio.OnnxModelManager
import com.example.audio.RobotDspProcessor
import com.example.audio.RobotTtsEngine
import com.example.audio.SentenceStreamChunker
import com.example.audio.SpeechRecognizerEngine
import com.example.audio.SttUiState
import com.example.audio.SynthesisResult
import com.example.audio.VadConfig
import com.example.audio.VadMicMonitor
import com.example.audio.VadTelemetry
import com.example.ble.BleUiState
import com.example.data.ApiLogEntry
import com.example.data.BotSettings
import com.example.data.ChatTurn
import com.example.data.DisplayStyle
import com.example.data.DspParams
import com.example.data.EspDisplayFrame
import com.example.data.ImportedOnnxModel
import com.example.data.NanoModelState
import com.example.data.PipelineTrace
import com.example.data.RobotEmotion
import com.example.data.SavedVoicePreset
import com.example.data.ServerState
import com.example.data.SettingsStore
import com.example.service.BridgeStateHolder
import com.example.service.EspBridgeForegroundService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Collections
import java.util.concurrent.atomic.AtomicLong
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

class BotBridgeViewModel(application: Application) : AndroidViewModel(application) {

    private val settingsStore = SettingsStore(application)
    private val nanoEngine = GeminiNanoEngine()
    private val ttsEngine = RobotTtsEngine(application)
    private val onnxManager = OnnxModelManager(application)
    private val mainHandler = Handler(Looper.getMainLooper())

    private val sttEngine = SpeechRecognizerEngine(application) { transcript, elapsedMs ->
        handleUserInput(transcript, source = "MIC", sttMs = elapsedMs)
    }

    private val vadMonitor: VadMicMonitor = VadMicMonitor(
        scope = viewModelScope,
        onSpeechTriggered = {
            if (settings.value.vadConfig.autoTriggerAsr && !sttEngine.state.value.isListening && !_isBusy.value) {
                mainHandler.post {
                    // Release AudioRecord before starting SpeechRecognizer so the mic is free
                    vadMonitor.stop()
                    ttsEngine.stopPlayback()
                    BridgeStateHolder.updateDisplayFromText(
                        text = "VAD detected speech...",
                        emotion = RobotEmotion.LISTENING,
                        style = settings.value.displayStyle,
                        listening = true,
                        source = "VAD-ASR"
                    )
                    sttEngine.startListening()
                }
            }
        },
        onSpeechEnded = {
            // Optional end-of-speech telemetry hook
        }
    )

    val settings: StateFlow<BotSettings> = settingsStore.settingsFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = BotSettings()
    )

    val nanoState: StateFlow<NanoModelState> = nanoEngine.state
    val sttState: StateFlow<SttUiState> = sttEngine.state
    val vadTelemetry: StateFlow<VadTelemetry> = vadMonitor.telemetry
    val isTtsReady: StateFlow<Boolean> = ttsEngine.isReady
    val isSpeaking: StateFlow<Boolean> = ttsEngine.isSpeaking
    val playbackLevel: StateFlow<Float> = ttsEngine.playbackLevel
    val importedModels: StateFlow<List<ImportedOnnxModel>> = onnxManager.models

    val serverState: StateFlow<ServerState> = BridgeStateHolder.serverState
    val bleState: StateFlow<BleUiState> = BridgeStateHolder.bleState
    val displayFrame: StateFlow<EspDisplayFrame> = BridgeStateHolder.displayFrame
    val apiLogs: StateFlow<List<ApiLogEntry>> = BridgeStateHolder.apiLogs

    private val _turns = MutableStateFlow<List<ChatTurn>>(emptyList())
    val turns: StateFlow<List<ChatTurn>> = _turns.asStateFlow()

    private val _isBusy = MutableStateFlow(false)
    val isBusy: StateFlow<Boolean> = _isBusy.asStateFlow()

    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow()

    private val _lastLoopbackResponse = MutableStateFlow<String?>(null)
    val lastLoopbackResponse: StateFlow<String?> = _lastLoopbackResponse.asStateFlow()

    private var timerJob: Job? = null
    private var activePipelineJob: Job? = null
    private var didCheckAutoStart = false

    init {
        viewModelScope.launch {
            settingsStore.settingsFlow.collect { latest ->
                BridgeStateHolder.latestSettings = latest
                vadMonitor.updateConfig(latest.vadConfig)
                val presetLabel = latest.allPresets.firstOrNull { it.id == latest.selectedPresetId }?.name ?: "Custom"
                val onnxName = onnxManager.models.value.firstOrNull { it.id == latest.activeOnnxModelId }?.fileName
                BridgeStateHolder.updateServerState {
                    it.copy(activePresetLabel = presetLabel, activeOnnxName = onnxName)
                }
                if (!didCheckAutoStart) {
                    didCheckAutoStart = true
                    if (latest.autoStartServer && !serverState.value.isRunning) {
                        BridgeStateHolder.refreshLocalIp()
                        EspBridgeForegroundService.start(getApplication(), latest.port)
                    }
                }
            }
        }
        viewModelScope.launch {
            nanoEngine.state.collect { state ->
                BridgeStateHolder.updateServerState {
                    it.copy(nanoStatusLabel = nanoEngine.statusCodeLabel(state))
                }
            }
        }
        viewModelScope.launch { nanoEngine.checkStatus() }
        viewModelScope.launch { onnxManager.refreshModels() }
        BridgeStateHolder.refreshLocalIp()
    }

    fun consumeToast() {
        _toastMessage.value = null
    }

    fun startNewChat() {
        activePipelineJob?.cancel()
        activePipelineJob = null
        mainHandler.post { sttEngine.stopListening() }
        ttsEngine.stopPlayback()
        _isBusy.value = false
        _turns.value = emptyList()
        BridgeStateHolder.updateDisplayFromText(
            text = "Ready. Waiting for input.",
            emotion = RobotEmotion.IDLE,
            style = settings.value.displayStyle,
            speaking = false,
            listening = false,
            waveform = List(24) { 0.08f },
            source = "LOCAL"
        )
        _toastMessage.value = "Started a new chat"
    }

    fun checkGeminiNano() {
        viewModelScope.launch {
            val result = nanoEngine.checkStatus()
            _toastMessage.value = "Gemini Nano: ${nanoEngine.statusCodeLabel(result)}"
        }
    }

    fun downloadGeminiNano() {
        viewModelScope.launch { nanoEngine.downloadModel() }
    }

    fun toggleListening() {
        mainHandler.post {
            if (sttEngine.state.value.isListening) {
                sttEngine.stopListening()
            } else {
                vadMonitor.stop()
                ttsEngine.stopPlayback()
                BridgeStateHolder.updateDisplayFromText(
                    text = "Listening...",
                    emotion = RobotEmotion.LISTENING,
                    style = settings.value.displayStyle,
                    listening = true,
                    source = "MIC"
                )
                sttEngine.startListening()
            }
        }
    }

    fun toggleVadMonitor() {
        if (vadMonitor.telemetry.value.isMonitoring) {
            vadMonitor.stop()
            _toastMessage.value = "VAD monitor stopped"
        } else {
            mainHandler.post { sttEngine.stopListening() }
            ttsEngine.stopPlayback()
            vadMonitor.start(settings.value.vadConfig)
            _toastMessage.value = "VAD monitor active (16 kHz)"
        }
    }

    fun updateVadConfig(config: VadConfig) {
        vadMonitor.updateConfig(config)
        viewModelScope.launch { settingsStore.updateVadConfig(config) }
    }

    fun stopSpeaking() {
        activePipelineJob?.cancel()
        activePipelineJob = null
        ttsEngine.stopPlayback()
        _isBusy.value = false
        BridgeStateHolder.updateDisplayFrame(displayFrame.value.copy(speaking = false))
    }

    fun handleUserInput(
        rawText: String,
        source: String = "UI",
        sttMs: Long = 0L
    ) {
        val text = rawText.trim()
        if (text.isEmpty() || _isBusy.value) return

        activePipelineJob?.cancel()
        activePipelineJob = viewModelScope.launch {
            _isBusy.value = true
            val turnStartedAt = System.currentTimeMillis()
            val currentSettings = settings.value
            val userTurn = ChatTurn(
                id = UUID.randomUUID().toString().take(8),
                role = ChatTurn.Role.USER,
                text = text,
                emotion = RobotEmotion.CURIOUS,
                source = source
            )
            _turns.update { it + userTurn }

            BridgeStateHolder.updateDisplayFromText(
                text = "Processing...",
                emotion = RobotEmotion.THINKING,
                style = currentSettings.displayStyle,
                source = source
            )

            var llmMs = 0L
            val botTurnId = UUID.randomUUID().toString().take(8)
            var finalReply = ""
            var usedDirectTts = false
            var toolUsed: String? = null
            var engineLabel = "Robot DSP 16kHz"

            val activeOnnxLabel = importedModels.value
                .firstOrNull { it.id == currentSettings.activeOnnxModelId }?.fileName

            val effectivePrompt = SystemPromptBuilder.buildEffectivePrompt(
                basePrompt = currentSettings.robotPersona,
                defaultCity = currentSettings.defaultCity,
                includeTools = currentSettings.toolsEnabled
            )

            val directTool = if (currentSettings.toolsEnabled) RobotTools.detectDirectTool(text) else null

            // Double-buffered streaming pipeline:
            // textChannel (clauses) -> synthJob (TTS + DSP) -> audioChannel -> playJob (open AudioTrack)
            val textChannel = Channel<String>(Channel.UNLIMITED)
            val audioChannel = Channel<SynthesisResult>(Channel.UNLIMITED)
            val synthesizedChunks = Collections.synchronizedList(mutableListOf<com.example.audio.ProcessedRobotAudio>())
            val spokenSegments = Collections.synchronizedList(mutableListOf<String>())
            val totalTtsMs = AtomicLong(0L)
            val totalDspMs = AtomicLong(0L)
            val ttfaMs = AtomicLong(0L)
            val playbackSession = if (currentSettings.autoSpeak) {
                ttsEngine.openStreamingPlayback()
            } else null

            try {
                coroutineScope {
                    val synthJob = launch(Dispatchers.IO) {
                        var chunkIndex = 0
                        try {
                            for (clause in textChannel) {
                                val res = ttsEngine.synthesizeChunk(
                                    text = clause,
                                    params = currentSettings.dspParams,
                                    addIntroChirp = (chunkIndex == 0),
                                    addOutroChirp = false,
                                    activeOnnxLabel = activeOnnxLabel,
                                    preprocessText = currentSettings.preprocessTtsText
                                )
                                chunkIndex++
                                totalTtsMs.addAndGet(res.ttsMs)
                                totalDspMs.addAndGet(res.dspMs)
                                engineLabel = res.engineLabel
                                spokenSegments.add(res.spokenText)
                                synthesizedChunks.add(res.audio)
                                audioChannel.send(res)
                            }
                            // Add a tiny trailing chirp after the final clause if enabled.
                            if (chunkIndex > 0 && currentSettings.dspParams.robotChirpEnabled) {
                                val outroRaw = RobotDspProcessor.synthesizeRobotChirp(
                                    sampleRate = RobotDspProcessor.TARGET_SAMPLE_RATE,
                                    rising = false,
                                    baseHz = 920f
                                )
                                val outroPcm = ShortArray(outroRaw.size) { i ->
                                    (outroRaw[i].coerceIn(-1f, 1f) * 28000f).toInt().toShort()
                                }
                                val outroAudio = com.example.audio.ProcessedRobotAudio(
                                    wavBytes = RobotDspProcessor.encodePcm16ToWav(outroPcm, RobotDspProcessor.TARGET_SAMPLE_RATE),
                                    pcmSamples = outroPcm,
                                    sampleRate = RobotDspProcessor.TARGET_SAMPLE_RATE,
                                    durationMs = (outroPcm.size * 1000L) / RobotDspProcessor.TARGET_SAMPLE_RATE,
                                    waveformBars = RobotDspProcessor.extractWaveformBars(outroPcm, 24)
                                )
                                synthesizedChunks.add(outroAudio)
                                audioChannel.send(
                                    SynthesisResult(
                                        audioId = "outro",
                                        audio = outroAudio,
                                        ttsMs = 0L,
                                        dspMs = 0L,
                                        engineLabel = engineLabel,
                                        spokenText = ""
                                    )
                                )
                            }
                        } finally {
                            audioChannel.close()
                        }
                    }

                    val playJob = launch(Dispatchers.IO) {
                        var firstFrame = true
                        for (res in audioChannel) {
                            if (firstFrame) {
                                firstFrame = false
                                ttfaMs.compareAndSet(0L, (System.currentTimeMillis() - turnStartedAt).coerceAtLeast(1L))
                            }
                            if (playbackSession != null) {
                                BridgeStateHolder.updateDisplayFrame(
                                    BridgeStateHolder.displayFrame.value.copy(
                                        speaking = true,
                                        waveform = res.audio.waveformBars
                                    )
                                )
                                playbackSession.writeChunk(res.audio)
                            }
                        }
                    }

                    try {
                        if (directTool != null) {
                            val t0 = System.currentTimeMillis()
                            val result = RobotTools.execute(getApplication(), directTool, currentSettings.defaultCity)
                            llmMs = System.currentTimeMillis() - t0
                            toolUsed = result.toolName
                            finalReply = result.spokenReply
                            if (result.timerSeconds != null) {
                                scheduleTimer(result.timerSeconds, result.timerLabel ?: "Timer")
                            }
                            SentenceStreamChunker.splitComplete(finalReply).forEach { textChannel.send(it) }
                        } else if (nanoState.value is NanoModelState.Available) {
                            val l0 = System.currentTimeMillis()
                            val chunker = SentenceStreamChunker()
                            var streamedAnyClause = false
                            _turns.update {
                                it + ChatTurn(
                                    id = botTurnId,
                                    role = ChatTurn.Role.ROBOT,
                                    text = "...",
                                    emotion = RobotEmotion.THINKING,
                                    source = "NANO"
                                )
                            }
                            val streamed = runCatching {
                                nanoEngine.generateReplyStreaming(text, effectivePrompt) { partial ->
                                    _turns.update { list ->
                                        list.map { turn ->
                                            if (turn.id == botTurnId) turn.copy(text = partial) else turn
                                        }
                                    }
                                    BridgeStateHolder.updateDisplayFromText(
                                        text = partial,
                                        emotion = RobotEmotion.fromText(partial),
                                        style = currentSettings.displayStyle,
                                        speaking = ttfaMs.get() > 0L,
                                        source = "NANO"
                                    )
                                    val readyClauses = chunker.push(partial)
                                    for (clause in readyClauses) {
                                        streamedAnyClause = true
                                        textChannel.trySend(clause)
                                    }
                                }
                            }
                            val rawModelOutput = streamed.getOrNull()?.takeIf { it.isNotBlank() }
                            val modelTool = if (currentSettings.toolsEnabled && !streamedAnyClause && rawModelOutput != null) {
                                RobotTools.parseToolLine(rawModelOutput)
                            } else null

                            if (modelTool != null) {
                                val result = RobotTools.execute(getApplication(), modelTool, currentSettings.defaultCity)
                                toolUsed = result.toolName
                                finalReply = result.spokenReply
                                if (result.timerSeconds != null) {
                                    scheduleTimer(result.timerSeconds, result.timerLabel ?: "Timer")
                                }
                                SentenceStreamChunker.splitComplete(finalReply).forEach { textChannel.send(it) }
                            } else if (rawModelOutput != null) {
                                finalReply = rawModelOutput
                                chunker.flush()?.let { textChannel.send(it) }
                            } else if (!streamedAnyClause) {
                                usedDirectTts = true
                                finalReply = text
                                SentenceStreamChunker.splitComplete(finalReply).forEach { textChannel.send(it) }
                            } else {
                                chunker.flush()?.let { textChannel.send(it) }
                                finalReply = spokenSegments.joinToString(" ").ifBlank { text }
                            }
                            llmMs = System.currentTimeMillis() - l0
                        } else {
                            usedDirectTts = true
                            finalReply = text
                            SentenceStreamChunker.splitComplete(finalReply).forEach { textChannel.send(it) }
                        }
                    } finally {
                        textChannel.close()
                    }

                    synthJob.join()
                    playJob.join()
                }
            } finally {
                playbackSession?.close()
            }

            val mergedAudio = RobotDspProcessor.combineChunksToProcessedAudio(synthesizedChunks.toList())
            val audioId = UUID.randomUUID().toString().take(8)
            BridgeStateHolder.cacheAudio(audioId, mergedAudio)
            val combinedSpoken = spokenSegments.joinToString(" ").trim()
            val emotion = RobotEmotion.fromText(finalReply)

            val trace = PipelineTrace(
                sttMs = sttMs,
                llmMs = llmMs,
                ttsMs = totalTtsMs.get(),
                dspMs = totalDspMs.get(),
                wavBytes = mergedAudio.wavBytes.size,
                sampleRate = mergedAudio.sampleRate,
                durationMs = mergedAudio.durationMs,
                engineLabel = if (usedDirectTts) "Direct TTS • $engineLabel" else "Nano • $engineLabel",
                toolUsed = toolUsed,
                spokenText = if (combinedSpoken.isNotEmpty() && combinedSpoken != finalReply.trim()) combinedSpoken else null,
                ttfaMs = ttfaMs.get()
            )

            val resolvedTool = toolUsed
            val finishedTurn = ChatTurn(
                id = botTurnId,
                role = ChatTurn.Role.ROBOT,
                text = finalReply,
                emotion = emotion,
                audioId = audioId,
                source = when {
                    resolvedTool != null -> "TOOL:${resolvedTool.uppercase()}"
                    usedDirectTts -> "TTS"
                    else -> "NANO"
                },
                trace = trace
            )

            _turns.update { list ->
                if (list.any { it.id == botTurnId }) {
                    list.map { if (it.id == botTurnId) finishedTurn else it }
                } else {
                    list + finishedTurn
                }
            }

            BridgeStateHolder.updateDisplayFromText(
                text = finalReply,
                emotion = emotion,
                style = currentSettings.displayStyle,
                speaking = false,
                waveform = mergedAudio.waveformBars,
                source = toolUsed?.uppercase() ?: if (usedDirectTts) "TTS" else "NANO"
            )

            _isBusy.value = false
            activePipelineJob = null
        }
    }

    private fun scheduleTimer(seconds: Int, label: String) {
        timerJob?.cancel()
        timerJob = viewModelScope.launch {
            delay(seconds * 1000L)
            val msg = "$label finished."
            _toastMessage.value = msg
            BridgeStateHolder.updateDisplayFromText(
                text = msg,
                emotion = RobotEmotion.EXCITED,
                style = settings.value.displayStyle,
                speaking = true,
                source = "TIMER"
            )
            val synth = ttsEngine.synthesize(
                text = msg,
                params = settings.value.dspParams,
                preprocessText = settings.value.preprocessTtsText
            )
            ttsEngine.playProcessedAudio(synth.audio)
            BridgeStateHolder.updateDisplayFrame(
                BridgeStateHolder.displayFrame.value.copy(speaking = false)
            )
        }
    }

    fun replayAudio(audioId: String, text: String, emotion: RobotEmotion) {
        val clip = BridgeStateHolder.getAudio(audioId)
        viewModelScope.launch {
            if (clip != null) {
                BridgeStateHolder.updateDisplayFromText(
                    text = text,
                    emotion = emotion,
                    style = settings.value.displayStyle,
                    speaking = true,
                    waveform = clip.waveformBars,
                    source = "REPLAY"
                )
                ttsEngine.playProcessedAudio(clip)
                BridgeStateHolder.updateDisplayFrame(
                    BridgeStateHolder.displayFrame.value.copy(speaking = false)
                )
            } else {
                val synth = ttsEngine.synthesize(text, settings.value.dspParams)
                BridgeStateHolder.cacheAudio(synth.audioId, synth.audio)
                BridgeStateHolder.updateDisplayFromText(
                    text = text,
                    emotion = emotion,
                    style = settings.value.displayStyle,
                    speaking = true,
                    waveform = synth.audio.waveformBars,
                    source = "REPLAY"
                )
                ttsEngine.playProcessedAudio(synth.audio)
                BridgeStateHolder.updateDisplayFrame(
                    BridgeStateHolder.displayFrame.value.copy(speaking = false)
                )
            }
        }
    }

    fun testVoiceSample(sampleText: String = "System check complete. Audio output calibrated at sixteen kilohertz.") {
        viewModelScope.launch {
            val currentSettings = settings.value
            val synth = ttsEngine.synthesize(sampleText, currentSettings.dspParams)
            BridgeStateHolder.cacheAudio(synth.audioId, synth.audio)
            BridgeStateHolder.updateDisplayFromText(
                text = sampleText,
                emotion = RobotEmotion.HAPPY,
                style = currentSettings.displayStyle,
                speaking = true,
                waveform = synth.audio.waveformBars,
                source = "TEST"
            )
            ttsEngine.playProcessedAudio(synth.audio)
            BridgeStateHolder.updateDisplayFrame(
                BridgeStateHolder.displayFrame.value.copy(speaking = false)
            )
        }
    }

    fun playChirpPreview() {
        viewModelScope.launch {
            val chirp = RobotDspProcessor.generateChirpOnly(settings.value.dspParams, excited = true)
            BridgeStateHolder.updateDisplayFromText(
                text = "[Chirp tone]",
                emotion = RobotEmotion.HAPPY,
                style = settings.value.displayStyle,
                speaking = true,
                waveform = chirp.waveformBars,
                source = "CHIRP"
            )
            ttsEngine.playProcessedAudio(chirp)
            BridgeStateHolder.updateDisplayFrame(
                BridgeStateHolder.displayFrame.value.copy(speaking = false)
            )
        }
    }

    fun selectPreset(preset: SavedVoicePreset) {
        viewModelScope.launch {
            settingsStore.applyPreset(preset)
            _toastMessage.value = "Loaded preset \"${preset.name}\""
        }
    }

    fun saveNewPreset(name: String, note: String = "") {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        val current = settings.value
        val preset = SavedVoicePreset(
            id = "custom_${UUID.randomUUID().toString().take(8)}",
            name = trimmed,
            note = note.trim(),
            dsp = current.dspParams,
            systemPrompt = current.robotPersona.trim(),
            isBuiltIn = false
        )
        viewModelScope.launch {
            settingsStore.saveCustomPreset(preset)
            _toastMessage.value = "Saved preset \"${preset.name}\""
        }
    }

    fun updateExistingPreset(existing: SavedVoicePreset) {
        if (existing.isBuiltIn) return
        val current = settings.value
        val updated = existing.copy(
            dsp = current.dspParams,
            systemPrompt = current.robotPersona.trim()
        )
        viewModelScope.launch {
            settingsStore.saveCustomPreset(updated)
            _toastMessage.value = "Updated preset \"${updated.name}\""
        }
    }

    fun deletePreset(preset: SavedVoicePreset) {
        if (preset.isBuiltIn) return
        viewModelScope.launch {
            settingsStore.deleteCustomPreset(preset.id)
            _toastMessage.value = "Deleted preset \"${preset.name}\""
        }
    }

    fun updateDsp(params: DspParams) {
        viewModelScope.launch {
            settingsStore.updateDsp(params, presetId = settings.value.selectedPresetId)
        }
    }

    fun selectDisplayStyle(style: DisplayStyle) {
        viewModelScope.launch {
            settingsStore.updateDisplayStyle(style)
            val current = BridgeStateHolder.displayFrame.value
            BridgeStateHolder.updateDisplayFromText(
                text = current.rawText,
                emotion = current.emotion,
                style = style,
                speaking = current.speaking,
                listening = current.listening,
                waveform = current.waveform,
                source = current.source
            )
        }
    }

    fun updatePort(port: Int) {
        viewModelScope.launch { settingsStore.updatePort(port) }
    }

    fun updateAutoSpeak(enabled: Boolean) {
        viewModelScope.launch { settingsStore.updateAutoSpeak(enabled) }
    }

    fun updateTtsDirectFallback(enabled: Boolean) {
        viewModelScope.launch { settingsStore.updateTtsDirectFallback(enabled) }
    }

    fun updatePersona(persona: String) {
        viewModelScope.launch { settingsStore.updatePersona(persona) }
    }

    fun updateDefaultCity(city: String) {
        viewModelScope.launch { settingsStore.updateDefaultCity(city) }
    }

    fun updatePreprocessTts(enabled: Boolean) {
        viewModelScope.launch { settingsStore.updatePreprocessTts(enabled) }
    }

    fun updateToolsEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsStore.updateToolsEnabled(enabled) }
    }

    fun updateKeepAwakeLock(enabled: Boolean) {
        viewModelScope.launch {
            settingsStore.updateKeepAwakeLock(enabled)
            if (serverState.value.isRunning) {
                EspBridgeForegroundService.updateLocks(getApplication(), enabled)
            }
        }
    }

    fun updateAutoStartServer(enabled: Boolean) {
        viewModelScope.launch { settingsStore.updateAutoStartServer(enabled) }
    }

    fun importOnnxModel(uri: Uri) {
        viewModelScope.launch {
            val result = onnxManager.importFromUri(uri)
            result.onSuccess { model ->
                if (model.validOnnx) {
                    settingsStore.updateActiveOnnxId(model.id)
                    _toastMessage.value = "Loaded ${model.fileName}"
                } else {
                    _toastMessage.value = model.statusNote
                }
            }.onFailure { err ->
                _toastMessage.value = "Import failed: ${err.localizedMessage}"
            }
        }
    }

    fun selectOnnxModel(modelId: String?) {
        viewModelScope.launch { settingsStore.updateActiveOnnxId(modelId) }
    }

    fun deleteOnnxModel(model: ImportedOnnxModel) {
        viewModelScope.launch {
            if (settings.value.activeOnnxModelId == model.id) {
                settingsStore.updateActiveOnnxId(null)
            }
            onnxManager.deleteModel(model)
            _toastMessage.value = "Removed ${model.fileName}"
        }
    }

    fun startApiServer() {
        val port = settings.value.port
        BridgeStateHolder.refreshLocalIp()
        EspBridgeForegroundService.start(getApplication(), port)
        _toastMessage.value = "Starting server on port $port"
    }

    fun stopApiServer() {
        EspBridgeForegroundService.stop(getApplication())
        _toastMessage.value = "Server stopped"
    }

    fun clearLogs() {
        BridgeStateHolder.clearLogs()
    }

    fun startBleScan() {
        EspBridgeForegroundService.bleScanStart(getApplication())
    }

    fun stopBleScan() {
        EspBridgeForegroundService.bleScanStop(getApplication())
    }

    fun connectBleDevice(address: String, name: String) {
        viewModelScope.launch {
            settingsStore.updateBleLastDevice(address, name)
        }
        EspBridgeForegroundService.bleConnect(getApplication(), address, name)
    }

    fun disconnectBle() {
        EspBridgeForegroundService.bleDisconnect(getApplication())
    }

    fun sendBleStartCommand() {
        EspBridgeForegroundService.bleSendStart(getApplication())
    }

    fun sendBleTestReply(text: String) {
        EspBridgeForegroundService.bleSendTestReply(getApplication(), text)
    }

    fun requestBleBond(address: String) {
        EspBridgeForegroundService.bleRequestBond(getApplication(), address)
    }

    fun updateBleAutoReconnect(enabled: Boolean) {
        viewModelScope.launch {
            settingsStore.updateBleAutoReconnect(enabled)
        }
        EspBridgeForegroundService.bleSetAutoReconnect(getApplication(), enabled)
    }

    fun clearBleLogs() {
        EspBridgeForegroundService.bleClearLogs(getApplication())
    }

    fun refreshBleStatus() {
        EspBridgeForegroundService.bleRefreshStatus(getApplication())
    }

    fun sendLoopbackEsp32Test(testText: String = "ESP32 loopback test message") {
        val port = serverState.value.port
        if (!serverState.value.isRunning) {
            _toastMessage.value = "Start the API server first."
            return
        }
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                try {
                    val conn = (URL("http://127.0.0.1:$port/api/chat").openConnection() as HttpURLConnection).apply {
                        requestMethod = "POST"
                        setRequestProperty("Content-Type", "application/json")
                        connectTimeout = 5000
                        readTimeout = 20000
                        doOutput = true
                    }
                    val safeText = testText.replace("\"", "\\\"")
                    val payload = """{"text":"$safeText","tts_only":true,"include_audio_base64":false}"""
                    OutputStreamWriter(conn.outputStream).use { it.write(payload) }
                    val code = conn.responseCode
                    val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                    val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
                    conn.disconnect()
                    "HTTP $code\n$body"
                } catch (t: Throwable) {
                    "Request failed: ${t.localizedMessage}"
                }
            }
            _lastLoopbackResponse.value = result
        }
    }

    override fun onCleared() {
        vadMonitor.stop()
        mainHandler.post { sttEngine.destroy() }
        ttsEngine.shutdown()
        nanoEngine.close()
        super.onCleared()
    }
}
