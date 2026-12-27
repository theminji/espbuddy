package com.example.ui

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.ai.AgentOrchestrator
import com.example.ai.GeminiNanoEngine
import com.example.audio.BargeInConfig
import com.example.audio.BargeInEngine
import com.example.audio.BargeInTelemetry
import com.example.audio.GenAiSpeechEngine
import com.example.audio.GenAiSpeechState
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
import com.example.audio.VoiceActivityDetector
import com.example.audio.VoskModelState
import com.example.ble.BleUiState
import com.example.data.ActiveTimer
import com.example.data.AgentMemoryEntry
import com.example.data.AgentTask
import com.example.data.ApiLogEntry
import com.example.data.BotSettings
import com.example.data.ChatTurn
import com.example.data.ConversationThreadMeta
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
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.Collections
import java.util.concurrent.atomic.AtomicLong
import java.io.File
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
    private val voskEngine = BridgeStateHolder.getVoskEngine(application)
    private val genAiSpeechEngine = GenAiSpeechEngine(application)

    private val sttEngine: SpeechRecognizerEngine = SpeechRecognizerEngine(
        context = application,
        onFinalTranscript = { transcript, elapsedMs ->
            if (_followUpActive.value && isExitFollowUpPhrase(transcript)) {
                stopFollowUpSession("Ended hands-free follow-up")
            } else {
                handleUserInput(transcript, source = "MIC", sttMs = elapsedMs)
            }
        },
        onErrorCallback = { errorCode ->
            if (!ttsEngine.isSpeaking.value && !_isBusy.value && BridgeStateHolder.displayFrame.value.listening) {
                BridgeStateHolder.updateDisplayFrame(
                    BridgeStateHolder.displayFrame.value.copy(
                        listening = false,
                        emotion = if (BridgeStateHolder.displayFrame.value.emotion == RobotEmotion.LISTENING) {
                            RobotEmotion.IDLE
                        } else {
                            BridgeStateHolder.displayFrame.value.emotion
                        }
                    )
                )
            }
            if (_followUpActive.value && !userStoppedFollowUp && !_isBusy.value) {
                val retryable = errorCode == android.speech.SpeechRecognizer.ERROR_NO_MATCH ||
                    errorCode == android.speech.SpeechRecognizer.ERROR_SPEECH_TIMEOUT
                if (retryable) {
                    scheduleFollowUpListen(delayMs = 550L)
                } else if (
                    errorCode == android.speech.SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ||
                    errorCode == android.speech.SpeechRecognizer.ERROR_AUDIO
                ) {
                    stopFollowUpSession("Mic unavailable — follow-up paused")
                }
            } else if (vadMonitorWanted && !_isBusy.value && !ttsEngine.isSpeaking.value) {
                val retryable = errorCode == android.speech.SpeechRecognizer.ERROR_NO_MATCH ||
                    errorCode == android.speech.SpeechRecognizer.ERROR_SPEECH_TIMEOUT
                if (retryable && hasMicPermission()) {
                    mainHandler.postDelayed({
                        if (vadMonitorWanted && !sttEngine.state.value.isListening &&
                            !ttsEngine.isSpeaking.value && !_isBusy.value
                        ) {
                            vadMonitor.start(settings.value.vadConfig)
                        }
                    }, 350L)
                }
            }
        }
    )

    private val vadMonitor: VadMicMonitor = VadMicMonitor(
        scope = viewModelScope,
        onSpeechTriggered = {
            val hasOfflineOrGenAi = genAiSpeechEngine.state.value is GenAiSpeechState.Available ||
                voskEngine.state.value is VoskModelState.Ready
            if (settings.value.vadConfig.autoTriggerAsr &&
                !sttEngine.state.value.isListening &&
                !_isBusy.value &&
                !ttsEngine.isSpeaking.value &&
                !hasOfflineOrGenAi
            ) {
                // Without GenAI Speech or offline Vosk, hand the mic off to SpeechRecognizer cleanly after AudioRecord closes
                mainHandler.post {
                    vadMonitor.stop()
                    BridgeStateHolder.updateDisplayFromText(
                        text = "Listening...",
                        emotion = RobotEmotion.LISTENING,
                        style = settings.value.displayStyle,
                        listening = true,
                        source = "VAD-ASR"
                    )
                    mainHandler.postDelayed({
                        if (vadMonitorWanted && !sttEngine.state.value.isListening &&
                            !_isBusy.value && !ttsEngine.isSpeaking.value
                        ) {
                            sttEngine.startListening()
                        }
                    }, 180L)
                }
            }
        },
        onSpeechEnded = {
            // Handled via onUtteranceCaptured when GenAI Speech or Vosk is ready
        },
        onUtteranceCaptured = { pcmBytes, sampleRate ->
            val genAiState = genAiSpeechEngine.state.value
            val genAiReady = genAiState is GenAiSpeechState.Available
            val voskReady = voskEngine.state.value is VoskModelState.Ready
            if (settings.value.vadConfig.autoTriggerAsr &&
                !_isBusy.value &&
                !ttsEngine.isSpeaking.value &&
                (genAiReady || voskReady)
            ) {
                viewModelScope.launch {
                    val t0 = System.currentTimeMillis()
                    val wavFile = withContext(Dispatchers.IO) {
                        genAiSpeechEngine.saveUserVoiceClip(pcmBytes, sampleRate)
                    }
                    var transcript = ""
                    var srcLabel = "VAD-VOSK"
                    var genAiErr: Throwable? = null
                    if (genAiReady && wavFile != null) {
                        val genRes = genAiSpeechEngine.transcribeWavFile(wavFile)
                        transcript = genRes.getOrNull()?.trim().orEmpty()
                        genAiErr = genRes.exceptionOrNull()
                        if (transcript.isNotEmpty()) {
                            srcLabel = if (genAiState.isAdvanced) "VAD-NANO" else "VAD-GENAI"
                        }
                    }
                    if (transcript.isEmpty() && voskReady) {
                        val voskRes = voskEngine.transcribePcmOrWav(pcmBytes, sampleRate)
                        transcript = voskRes.getOrNull()?.trim().orEmpty()
                        if (transcript.isNotEmpty()) {
                            srcLabel = "VAD-VOSK"
                        }
                    }
                    val elapsed = (System.currentTimeMillis() - t0).coerceAtLeast(0L)
                    if (transcript.isNotEmpty()) {
                        handleUserInput(
                            rawText = transcript,
                            source = srcLabel,
                            sttMs = elapsed,
                            userAudioPath = wavFile?.absolutePath
                        )
                    } else {
                        if (genAiErr != null) {
                            _toastMessage.value = "Transcription failed: ${genAiErr.localizedMessage ?: "unknown error"}"
                        }
                        if (BridgeStateHolder.displayFrame.value.listening && !sttEngine.state.value.isListening) {
                            BridgeStateHolder.updateDisplayFrame(
                                BridgeStateHolder.displayFrame.value.copy(
                                    listening = false,
                                    emotion = RobotEmotion.IDLE
                                )
                            )
                        }
                    }
                }
            }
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

    val voskState: StateFlow<VoskModelState> = voskEngine.state
    val genAiSpeechState: StateFlow<GenAiSpeechState> = genAiSpeechEngine.state

    private val bargeInEngine = BargeInEngine(
        scope = viewModelScope,
        voskEngine = voskEngine,
        onDuckChanged = { ducked, duckVolume ->
            ttsEngine.setDucking(ducked, duckVolume)
        },
        onInterruptConfirmed = { matchedKeyword ->
            mainHandler.post {
                val cfg = settings.value.bargeInConfig
                stopSpeaking()
                _toastMessage.value = "Interrupted (\"$matchedKeyword\")"
                if (cfg.autoResumeListeningAfterInterrupt) {
                    BridgeStateHolder.updateDisplayFromText(
                        text = "Listening...",
                        emotion = RobotEmotion.LISTENING,
                        style = settings.value.displayStyle,
                        listening = true,
                        source = "BARGE-IN"
                    )
                    // Give AudioRecord ~220ms to fully release the mic before SpeechRecognizer starts
                    mainHandler.postDelayed({
                        if (!sttEngine.state.value.isListening && !_isBusy.value) {
                            sttEngine.startListening()
                        }
                    }, 220L)
                }
            }
        }
    )
    val bargeInTelemetry: StateFlow<BargeInTelemetry> = bargeInEngine.telemetry

    val turns: StateFlow<List<ChatTurn>> = BridgeStateHolder.conversationTurns
    val threads: StateFlow<List<ConversationThreadMeta>> = BridgeStateHolder.threads
    val activeThreadId: StateFlow<String> = BridgeStateHolder.activeThreadId
    val contextTokensUsed: StateFlow<Int> = BridgeStateHolder.contextTokensUsed
    val agentMemories: StateFlow<List<AgentMemoryEntry>> = BridgeStateHolder.agentMemories
    val agentTasks: StateFlow<List<AgentTask>> = BridgeStateHolder.agentTasks
    val activeTimers: StateFlow<List<ActiveTimer>> = BridgeStateHolder.activeTimers

    private val _nanoToolsSupported = MutableStateFlow(false)
    val nanoToolsSupported: StateFlow<Boolean> = _nanoToolsSupported.asStateFlow()

    private val _isBusy = MutableStateFlow(false)
    val isBusy: StateFlow<Boolean> = _isBusy.asStateFlow()

    private val _activeToolLabel = MutableStateFlow<String?>(null)
    val activeToolLabel: StateFlow<String?> = _activeToolLabel.asStateFlow()

    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow()

    private val _lastLoopbackResponse = MutableStateFlow<String?>(null)
    val lastLoopbackResponse: StateFlow<String?> = _lastLoopbackResponse.asStateFlow()

    private val _followUpActive = MutableStateFlow(false)
    val followUpActive: StateFlow<Boolean> = _followUpActive.asStateFlow()

    private var activePipelineJob: Job? = null
    private var followUpListenJob: Job? = null
    private var userStoppedFollowUp = false
    @Volatile
    private var vadMonitorWanted = false
    private var wasBleConnected = false
    private var didCheckAutoStart = false

    init {
        BridgeStateHolder.ensureStoreInitialized(application)
        BridgeStateHolder.getTimerManager(application)
        BridgeStateHolder.registerTimerSpeechCallback { timer ->
            viewModelScope.launch {
                val msg = "${timer.label} finished."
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
        viewModelScope.launch {
            settingsStore.settingsFlow.collect { latest ->
                BridgeStateHolder.latestSettings = latest
                vadMonitor.updateConfig(latest.vadConfig)
                bargeInEngine.updateConfig(effectiveBargeInConfig(latest.bargeInConfig, _followUpActive.value))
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
            data class BargeInGate(
                val speaking: Boolean,
                val listening: Boolean,
                val config: BargeInConfig,
                val followUp: Boolean
            )
            combine(
                ttsEngine.isSpeaking,
                sttEngine.state.map { it.isListening }.distinctUntilChanged(),
                settings.map { it.bargeInConfig }.distinctUntilChanged(),
                _followUpActive
            ) { speaking, listening, cfg, followUp ->
                BargeInGate(speaking, listening, cfg, followUp)
            }.collect { gate ->
                val effectiveBargeIn = effectiveBargeInConfig(gate.config, gate.followUp)
                bargeInEngine.updateConfig(effectiveBargeIn)
                val hasMic = hasMicPermission()
                // Clear stuck OLED/status "Listening" indicator whenever STT is no longer listening
                if (!gate.listening && !gate.speaking && !_isBusy.value) {
                    val frame = BridgeStateHolder.displayFrame.value
                    if (frame.listening) {
                        BridgeStateHolder.updateDisplayFrame(
                            frame.copy(
                                listening = false,
                                emotion = if (frame.emotion == RobotEmotion.LISTENING) RobotEmotion.IDLE else frame.emotion,
                                rawText = if (frame.rawText.startsWith("Listening", ignoreCase = true) ||
                                    frame.rawText.startsWith("VAD detected", ignoreCase = true)
                                ) {
                                    "Ready. Waiting for input."
                                } else {
                                    frame.rawText
                                }
                            )
                        )
                    }
                }
                if (gate.speaking && effectiveBargeIn.enabled && hasMic && !gate.listening) {
                    // Release generic VAD monitor while speaking so BargeInEngine has exclusive AEC capture
                    if (vadMonitor.telemetry.value.isMonitoring) {
                        vadMonitor.stop()
                    }
                    bargeInEngine.startArming(effectiveBargeIn)
                } else {
                    if (!gate.speaking || !effectiveBargeIn.enabled || gate.listening) {
                        bargeInEngine.stop(keepStandby = effectiveBargeIn.enabled)
                    }
                    // Automatically resume standalone VAD after model finishes speaking
                    if (vadMonitorWanted && !gate.speaking && !gate.listening && hasMic &&
                        !vadMonitor.telemetry.value.isMonitoring && !_isBusy.value
                    ) {
                        vadMonitor.start(settings.value.vadConfig)
                    }
                }
            }
        }
        viewModelScope.launch {
            BridgeStateHolder.bleState.collect { ble ->
                val connected = ble.isConnected
                if (wasBleConnected && !connected && _followUpActive.value) {
                    // ESP32 powered off or disconnected — stop follow-up loop cleanly
                    stopFollowUpSession("ESP32 disconnected — follow-up paused")
                }
                wasBleConnected = connected
            }
        }
        viewModelScope.launch {
            nanoEngine.state.collect { state ->
                BridgeStateHolder.updateServerState {
                    it.copy(nanoStatusLabel = nanoEngine.statusCodeLabel(state))
                }
                if (state is NanoModelState.Available) {
                    _nanoToolsSupported.value = nanoEngine.supportsFunctionCalling()
                } else {
                    _nanoToolsSupported.value = false
                }
            }
        }
        viewModelScope.launch { nanoEngine.checkStatus() }
        viewModelScope.launch { genAiSpeechEngine.checkStatus() }
        viewModelScope.launch { onnxManager.refreshModels() }
        BridgeStateHolder.refreshLocalIp()
    }

    fun consumeToast() {
        _toastMessage.value = null
    }

    fun clearAgentMemories() {
        BridgeStateHolder.clearMemories(getApplication())
        _toastMessage.value = "Cleared saved memories"
    }

    fun clearAgentTasks() {
        BridgeStateHolder.clearTasks(getApplication())
        _toastMessage.value = "Cleared saved tasks"
    }

    fun addMemory(
        key: String,
        value: String,
        category: String,
        priority: Int? = null,
        pinned: Boolean = false
    ) {
        val initialPriority = priority?.coerceIn(1, 10) ?: 5
        val entry = AgentMemoryEntry(
            key = key,
            value = value,
            category = category,
            updatedAtMs = System.currentTimeMillis(),
            priority = initialPriority,
            pinned = pinned
        )
        BridgeStateHolder.updateMemories(getApplication()) { list ->
            list.filterNot { it.key.equals(key, ignoreCase = true) } + entry
        }
        if (priority == null && nanoEngine.state.value is NanoModelState.Available) {
            _toastMessage.value = "Saved \"$key\" — scoring importance..."
            viewModelScope.launch {
                val scored = AgentOrchestrator.scoreMemoryImportance(nanoEngine, key, value, category)
                BridgeStateHolder.updateMemories(getApplication()) { list ->
                    list.map {
                        if (it.key.equals(key, ignoreCase = true)) it.copy(priority = scored) else it
                    }
                }
                _toastMessage.value = "Scored \"$key\" as P$scored/10"
            }
        } else {
            _toastMessage.value = "Saved memory \"$key\" (P$initialPriority)"
        }
    }

    fun updateMemory(
        oldKey: String,
        newKey: String,
        value: String,
        category: String,
        priority: Int? = null,
        pinned: Boolean = false
    ) {
        val existing = BridgeStateHolder.agentMemories.value.firstOrNull {
            it.key.equals(oldKey, ignoreCase = true)
        }
        val initialPriority = priority?.coerceIn(1, 10) ?: existing?.priority?.coerceIn(1, 10) ?: 5
        val entry = AgentMemoryEntry(
            key = newKey,
            value = value,
            category = category,
            updatedAtMs = System.currentTimeMillis(),
            priority = initialPriority,
            pinned = pinned
        )
        BridgeStateHolder.updateMemories(getApplication()) { list ->
            list.filterNot { it.key.equals(oldKey, ignoreCase = true) || it.key.equals(newKey, ignoreCase = true) } + entry
        }
        if (priority == null && nanoEngine.state.value is NanoModelState.Available) {
            viewModelScope.launch {
                val scored = AgentOrchestrator.scoreMemoryImportance(nanoEngine, newKey, value, category)
                BridgeStateHolder.updateMemories(getApplication()) { list ->
                    list.map {
                        if (it.key.equals(newKey, ignoreCase = true)) it.copy(priority = scored) else it
                    }
                }
                _toastMessage.value = "Updated \"$newKey\" (P$scored/10)"
            }
        } else {
            _toastMessage.value = "Updated memory \"$newKey\""
        }
    }

    fun toggleMemoryPinned(key: String) {
        var nowPinned = false
        BridgeStateHolder.updateMemories(getApplication()) { list ->
            list.map {
                if (it.key.equals(key, ignoreCase = true)) {
                    nowPinned = !it.pinned
                    it.copy(pinned = nowPinned)
                } else it
            }
        }
        _toastMessage.value = if (nowPinned) "Pinned \"$key\"" else "Unpinned \"$key\""
    }

    fun rescoreAllMemories() {
        val snapshot = BridgeStateHolder.agentMemories.value
        if (snapshot.isEmpty()) return
        if (nanoEngine.state.value !is NanoModelState.Available) {
            _toastMessage.value = "Gemini Nano unavailable for auto-scoring"
            return
        }
        _toastMessage.value = "Scoring ${snapshot.size} memor(y/ies)..."
        viewModelScope.launch {
            val scores = mutableMapOf<String, Int>()
            for (entry in snapshot) {
                scores[entry.key.lowercase()] = AgentOrchestrator.scoreMemoryImportance(
                    nanoEngine = nanoEngine,
                    key = entry.key,
                    value = entry.value,
                    category = entry.category
                )
            }
            BridgeStateHolder.updateMemories(getApplication()) { list ->
                list.map { item ->
                    val s = scores[item.key.lowercase()]
                    if (s != null) item.copy(priority = s) else item
                }
            }
            _toastMessage.value = "Updated importance scores for ${scores.size} memor(y/ies)"
        }
    }

    fun deleteMemory(key: String) {
        BridgeStateHolder.updateMemories(getApplication()) { list ->
            list.filterNot { it.key.equals(key, ignoreCase = true) }
        }
    }

    fun addTask(title: String, due: String) {
        val task = AgentTask(id = UUID.randomUUID().toString().take(6), title = title, due = due, done = false)
        BridgeStateHolder.updateTasks(getApplication()) { it + task }
        _toastMessage.value = "Added task \"$title\""
    }

    fun updateTask(id: String, title: String, due: String) {
        BridgeStateHolder.updateTasks(getApplication()) { list ->
            list.map { if (it.id == id) it.copy(title = title, due = due) else it }
        }
    }

    fun toggleTaskDone(id: String) {
        BridgeStateHolder.updateTasks(getApplication()) { list ->
            list.map { if (it.id == id) it.copy(done = !it.done) else it }
        }
    }

    fun deleteTask(id: String) {
        BridgeStateHolder.updateTasks(getApplication()) { list ->
            list.filterNot { it.id == id }
        }
    }

    fun createNewThread(title: String? = null) {
        stopFollowUpSession()
        activePipelineJob?.cancel()
        activePipelineJob = null
        ttsEngine.stopPlayback()
        _isBusy.value = false
        _activeToolLabel.value = null
        BridgeStateHolder.createNewThread(getApplication(), title)
        _toastMessage.value = "Started a new chat thread"
    }

    fun switchThread(threadId: String) {
        stopFollowUpSession()
        activePipelineJob?.cancel()
        activePipelineJob = null
        _isBusy.value = false
        _activeToolLabel.value = null
        BridgeStateHolder.switchThread(getApplication(), threadId)
    }

    fun renameThread(threadId: String, title: String) {
        BridgeStateHolder.renameThread(getApplication(), threadId, title)
    }

    fun deleteThread(threadId: String) {
        BridgeStateHolder.deleteThread(getApplication(), threadId)
    }

    fun exportActiveThread(markdown: Boolean): Pair<String, String> {
        return BridgeStateHolder.exportActiveThread(getApplication(), markdown)
    }

    fun cancelTimer(timerId: String) {
        BridgeStateHolder.cancelTimer(getApplication(), timerId)
    }

    fun clearAllTimers() {
        BridgeStateHolder.clearAllTimers(getApplication())
    }

    fun downloadVoskModel() {
        viewModelScope.launch {
            val res = voskEngine.downloadDefaultModel()
            _toastMessage.value = if (res.isSuccess) {
                "Offline Vosk EN model ready"
            } else {
                "Download failed: ${res.exceptionOrNull()?.localizedMessage}"
            }
        }
    }

    fun importVoskModelZip(uri: Uri) {
        viewModelScope.launch {
            val res = voskEngine.importFromZipUri(uri)
            _toastMessage.value = if (res.isSuccess) {
                "Imported offline Vosk model"
            } else {
                "Import failed: ${res.exceptionOrNull()?.localizedMessage}"
            }
        }
    }

    fun deleteVoskModel() {
        viewModelScope.launch {
            voskEngine.deleteModel()
            _toastMessage.value = "Removed offline Vosk model"
        }
    }

    fun updateApiAuthToken(token: String) {
        viewModelScope.launch { settingsStore.updateApiAuthToken(token) }
    }

    fun updateBleStreamAudioDownlink(enabled: Boolean) {
        viewModelScope.launch { settingsStore.updateBleStreamAudioDownlink(enabled) }
    }

    fun updateUseAlarmClockForTimers(enabled: Boolean) {
        viewModelScope.launch { settingsStore.updateUseAlarmClockForTimers(enabled) }
    }

    fun startNewChat() {
        stopFollowUpSession()
        activePipelineJob?.cancel()
        activePipelineJob = null
        ttsEngine.stopPlayback()
        _isBusy.value = false
        _activeToolLabel.value = null
        BridgeStateHolder.clearConversation(getApplication())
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

    fun checkGenAiSpeech() {
        viewModelScope.launch {
            val result = genAiSpeechEngine.checkStatus()
            val label = when (result) {
                is GenAiSpeechState.Available -> "Ready (${result.modeLabel})"
                GenAiSpeechState.Downloadable -> "Download available"
                is GenAiSpeechState.Downloading -> "Downloading..."
                is GenAiSpeechState.Unavailable -> "Unavailable"
                is GenAiSpeechState.Error -> "Error: ${result.message}"
                GenAiSpeechState.Checking -> "Checking..."
            }
            _toastMessage.value = "GenAI Speech: $label"
        }
    }

    fun downloadGenAiSpeech() {
        viewModelScope.launch {
            val res = genAiSpeechEngine.downloadModel()
            res.onFailure {
                _toastMessage.value = "Speech download failed: ${it.localizedMessage ?: "error"}"
            }
        }
    }

    fun toggleListening() {
        mainHandler.post {
            if (sttEngine.state.value.isListening || _followUpActive.value) {
                stopFollowUpSession()
            } else {
                vadMonitor.stop()
                ttsEngine.stopPlayback()
                if (settings.value.autoFollowUp) {
                    userStoppedFollowUp = false
                    _followUpActive.value = true
                }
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

    fun toggleFollowUpSession() {
        if (_followUpActive.value) {
            stopFollowUpSession("Follow-up stopped")
        } else {
            val hasMic = ContextCompat.checkSelfPermission(
                getApplication(),
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            if (!hasMic) {
                _toastMessage.value = "Grant microphone permission to start follow-up mode"
                return
            }
            userStoppedFollowUp = false
            _followUpActive.value = true
            _toastMessage.value = "Hands-free follow-up active (say \"stop listening\" to exit)"
            if (!_isBusy.value && !ttsEngine.isSpeaking.value) {
                vadMonitor.stop()
                mainHandler.post {
                    BridgeStateHolder.updateDisplayFromText(
                        text = "Listening...",
                        emotion = RobotEmotion.LISTENING,
                        style = settings.value.displayStyle,
                        listening = true,
                        source = "FOLLOW-UP"
                    )
                    sttEngine.startListening()
                }
            }
        }
    }

    fun stopFollowUpSession(notice: String? = null) {
        userStoppedFollowUp = true
        followUpListenJob?.cancel()
        followUpListenJob = null
        _followUpActive.value = false
        bargeInEngine.stop(keepStandby = settings.value.bargeInConfig.enabled)
        mainHandler.post { sttEngine.stopListening(forceCancel = true) }
        if (notice != null) _toastMessage.value = notice
    }

    fun updateAutoFollowUp(enabled: Boolean) {
        if (!enabled && _followUpActive.value) {
            stopFollowUpSession()
        }
        viewModelScope.launch { settingsStore.updateAutoFollowUp(enabled) }
    }

    private fun scheduleFollowUpListen(delayMs: Long = 260L) {
        followUpListenJob?.cancel()
        followUpListenJob = viewModelScope.launch {
            delay(delayMs)
            if (!_followUpActive.value || userStoppedFollowUp || _isBusy.value || ttsEngine.isSpeaking.value) {
                return@launch
            }
            val hasMic = ContextCompat.checkSelfPermission(
                getApplication(),
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            if (!hasMic) {
                stopFollowUpSession("Mic permission required")
                return@launch
            }
            mainHandler.post {
                if (_followUpActive.value && !userStoppedFollowUp && !sttEngine.state.value.isListening) {
                    BridgeStateHolder.updateDisplayFromText(
                        text = "Listening for follow-up...",
                        emotion = RobotEmotion.LISTENING,
                        style = settings.value.displayStyle,
                        listening = true,
                        source = "FOLLOW-UP"
                    )
                    sttEngine.startListening()
                }
            }
        }
    }

    private fun effectiveBargeInConfig(cfg: BargeInConfig, followUp: Boolean): BargeInConfig {
        return if (cfg.enabled) cfg else cfg.copy(enabled = followUp)
    }

    private fun shouldUseCommAudio(current: BotSettings): Boolean {
        return (current.bargeInConfig.enabled || _followUpActive.value) && current.bargeInConfig.useAecAndNs
    }

    private fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(
            getApplication(),
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

    private fun isExitFollowUpPhrase(text: String): Boolean {
        val clean = text.trim().lowercase().replace(Regex("[^a-z0-9\\s]"), "")
        return clean in setOf(
            "stop listening",
            "exit",
            "goodbye",
            "bye",
            "bye bye",
            "thats all",
            "that is all",
            "never mind",
            "cancel",
            "stop chat",
            "end conversation"
        )
    }

    fun toggleVadMonitor() {
        if (vadMonitorWanted || vadMonitor.telemetry.value.isMonitoring) {
            vadMonitorWanted = false
            vadMonitor.stop()
            _toastMessage.value = "VAD monitor stopped"
        } else {
            if (!hasMicPermission()) {
                _toastMessage.value = "Grant microphone permission to start VAD"
                return
            }
            vadMonitorWanted = true
            mainHandler.post { sttEngine.stopListening(forceCancel = true) }
            val bargeInActive = effectiveBargeInConfig(settings.value.bargeInConfig, _followUpActive.value).enabled
            if (ttsEngine.isSpeaking.value && bargeInActive) {
                // Keep TTS playing and let BargeInEngine hold the AEC mic; VAD will auto-resume after reply
                _toastMessage.value = "VAD armed — barge-in monitoring while speaking"
            } else {
                vadMonitor.start(settings.value.vadConfig)
                _toastMessage.value = if (settings.value.vadConfig.autoTriggerAsr) {
                    "VAD + Auto-ASR active (16 kHz)"
                } else {
                    "VAD monitor active (enable Auto-ASR in Voice Lab to transcribe)"
                }
            }
        }
    }

    fun updateVadConfig(config: VadConfig) {
        vadMonitor.updateConfig(config)
        viewModelScope.launch { settingsStore.updateVadConfig(config) }
    }

    fun updateBargeInConfig(config: BargeInConfig) {
        bargeInEngine.updateConfig(effectiveBargeInConfig(config, _followUpActive.value))
        viewModelScope.launch { settingsStore.updateBargeInConfig(config) }
    }

    fun stopSpeaking() {
        followUpListenJob?.cancel()
        bargeInEngine.stop(keepStandby = settings.value.bargeInConfig.enabled)
        activePipelineJob?.cancel()
        activePipelineJob = null
        ttsEngine.stopPlayback()
        if (bleState.value.isConnected) {
            EspBridgeForegroundService.bleSendStopAudio(getApplication())
        }
        _isBusy.value = false
        BridgeStateHolder.updateDisplayFrame(displayFrame.value.copy(speaking = false))
    }

    fun handleUserInput(
        rawText: String,
        source: String = "UI",
        sttMs: Long = 0L,
        userAudioPath: String? = null
    ) {
        val text = rawText.trim()
        if (text.isEmpty() || _isBusy.value) return

        followUpListenJob?.cancel()
        if (sttEngine.state.value.isListening) {
            mainHandler.post { sttEngine.stopListening(forceCancel = true) }
        }
        activePipelineJob?.cancel()
        activePipelineJob = viewModelScope.launch {
            _isBusy.value = true
            _activeToolLabel.value = null
            val turnStartedAt = System.currentTimeMillis()
            val currentSettings = settings.value
            if (currentSettings.autoFollowUp && (source == "UI" || source == "MIC") && hasMicPermission()) {
                userStoppedFollowUp = false
                if (!_followUpActive.value) {
                    _followUpActive.value = true
                }
            }
            val userTurn = ChatTurn(
                id = UUID.randomUUID().toString().take(8),
                role = ChatTurn.Role.USER,
                text = text,
                emotion = RobotEmotion.CURIOUS,
                source = source,
                userAudioPath = userAudioPath
            )
            BridgeStateHolder.appendConversationTurn(getApplication(), userTurn)

            BridgeStateHolder.updateDisplayFromText(
                text = "Thinking...",
                emotion = RobotEmotion.THINKING,
                style = currentSettings.displayStyle,
                source = source
            )

            var llmMs = 0L
            val botTurnId = UUID.randomUUID().toString().take(8)
            var finalReply = ""
            var usedDirectTts = false
            var toolUsed: String? = null
            var toolMode = "none"
            var toolCalls: List<com.example.data.ToolCallRecord> = emptyList()
            var engineLabel = "Robot DSP 16kHz"

            val activeOnnxLabel = importedModels.value
                .firstOrNull { it.id == currentSettings.activeOnnxModelId }?.fileName

            // Double-buffered streaming pipeline:
            // textChannel (clauses) -> synthJob (TTS + DSP) -> audioChannel -> playJob (open AudioTrack)
            val textChannel = Channel<String>(Channel.UNLIMITED)
            val audioChannel = Channel<SynthesisResult>(Channel.UNLIMITED)
            val synthesizedChunks = Collections.synchronizedList(mutableListOf<com.example.audio.ProcessedRobotAudio>())
            val spokenSegments = Collections.synchronizedList(mutableListOf<String>())
            val totalTtsMs = AtomicLong(0L)
            val totalDspMs = AtomicLong(0L)
            val ttfaMs = AtomicLong(0L)
            val useCommAudio = shouldUseCommAudio(currentSettings)
            val playbackSession = if (currentSettings.autoSpeak) {
                ttsEngine.openStreamingPlayback(useVoiceCommunication = useCommAudio)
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
                        val chunker = SentenceStreamChunker()
                        var streamedAnyClause = false
                        val agentResult = AgentOrchestrator.run(
                            appContext = getApplication(),
                            nanoEngine = nanoEngine,
                            settings = currentSettings,
                            inputText = text,
                            source = source,
                            ttsOnly = false,
                            saveUserTurn = false,
                            onToolEvent = { record ->
                                _activeToolLabel.value = "${record.toolName} (${record.durationMs}ms)"
                                BridgeStateHolder.updateDisplayFromText(
                                    text = "Tool: ${record.toolName}",
                                    emotion = RobotEmotion.THINKING,
                                    style = currentSettings.displayStyle,
                                    source = "AGENT"
                                )
                            },
                            onFinalStreamChunk = { partial ->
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
                        )

                        llmMs = agentResult.llmMs
                        toolUsed = agentResult.lastToolName
                        toolMode = agentResult.toolMode
                        toolCalls = agentResult.toolCalls
                        usedDirectTts = !agentResult.usedGeminiNano
                        finalReply = if (agentResult.errorMessage != null) {
                            agentResult.errorMessage
                        } else {
                            agentResult.finalReply.ifBlank { text }
                        }

                        if (!streamedAnyClause) {
                            SentenceStreamChunker.splitComplete(finalReply).forEach { textChannel.send(it) }
                        } else {
                            chunker.flush()?.let { textChannel.send(it) }
                        }
                    } finally {
                        textChannel.close()
                    }

                    synthJob.join()
                    playJob.join()
                }
            } finally {
                playbackSession?.close()
                _activeToolLabel.value = null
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
                engineLabel = if (usedDirectTts) "Direct TTS • $engineLabel" else "Agent ($toolMode) • $engineLabel",
                toolUsed = toolUsed,
                toolCallCount = toolCalls.size,
                toolMode = toolMode,
                spokenText = if (combinedSpoken.isNotEmpty() && combinedSpoken != finalReply.trim()) combinedSpoken else null,
                ttfaMs = ttfaMs.get()
            )

            val finishedTurn = ChatTurn(
                id = botTurnId,
                role = ChatTurn.Role.ROBOT,
                text = finalReply,
                emotion = emotion,
                audioId = audioId,
                source = when {
                    toolCalls.isNotEmpty() -> "AGENT:${toolCalls.size}T"
                    usedDirectTts -> "TTS"
                    else -> "NANO"
                },
                trace = trace,
                toolCalls = toolCalls
            )

            BridgeStateHolder.upsertConversationTurn(getApplication(), finishedTurn)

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

            // Continue hands-free follow-up loop after normal reply finishes
            if (currentSettings.autoFollowUp && _followUpActive.value && !userStoppedFollowUp && hasMicPermission()) {
                scheduleFollowUpListen(delayMs = 260L)
            }
        }
    }

    // Concurrent timers are now hosted process-wide inside BridgeStateHolder.getTimerManager().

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
                ttsEngine.playProcessedAudio(clip, useVoiceCommunication = shouldUseCommAudio(settings.value))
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
                ttsEngine.playProcessedAudio(synth.audio, useVoiceCommunication = shouldUseCommAudio(settings.value))
                BridgeStateHolder.updateDisplayFrame(
                    BridgeStateHolder.displayFrame.value.copy(speaking = false)
                )
            }
        }
    }

    fun replayUserVoice(filePath: String, transcript: String) {
        viewModelScope.launch {
            val clip = withContext(Dispatchers.IO) {
                runCatching {
                    val file = File(filePath)
                    if (!file.exists() || file.length() <= 44L) return@runCatching null
                    val raw = file.readBytes()
                    val (samples, sr) = VoiceActivityDetector.decodePcmOrWav(raw, RobotDspProcessor.TARGET_SAMPLE_RATE)
                    if (samples.isEmpty()) return@runCatching null
                    com.example.audio.ProcessedRobotAudio(
                        wavBytes = raw,
                        pcmSamples = samples,
                        sampleRate = sr,
                        durationMs = (samples.size * 1000L) / sr.coerceAtLeast(1),
                        waveformBars = RobotDspProcessor.extractWaveformBars(samples, 24)
                    )
                }.getOrNull()
            }
            if (clip == null) {
                _toastMessage.value = "Saved voice clip is no longer available"
                return@launch
            }
            BridgeStateHolder.updateDisplayFromText(
                text = transcript,
                emotion = RobotEmotion.CURIOUS,
                style = settings.value.displayStyle,
                speaking = true,
                waveform = clip.waveformBars,
                source = "USER-CLIP"
            )
            ttsEngine.playProcessedAudio(clip, useVoiceCommunication = shouldUseCommAudio(settings.value))
            BridgeStateHolder.updateDisplayFrame(
                BridgeStateHolder.displayFrame.value.copy(speaking = false)
            )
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
            ttsEngine.playProcessedAudio(synth.audio, useVoiceCommunication = shouldUseCommAudio(currentSettings))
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
            ttsEngine.playProcessedAudio(chirp, useVoiceCommunication = shouldUseCommAudio(settings.value))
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
                    val token = settings.value.apiAuthToken.trim()
                    val conn = (URL("http://127.0.0.1:$port/api/chat").openConnection() as HttpURLConnection).apply {
                        requestMethod = "POST"
                        setRequestProperty("Content-Type", "application/json")
                        if (token.isNotEmpty()) {
                            setRequestProperty("Authorization", "Bearer $token")
                        }
                        connectTimeout = 5000
                        readTimeout = 20000
                        doOutput = true
                    }
                    val payload = buildJsonObject {
                        put("text", testText)
                        put("tts_only", true)
                        put("include_audio_base64", false)
                    }.toString()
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
        followUpListenJob?.cancel()
        vadMonitorWanted = false
        BridgeStateHolder.registerTimerSpeechCallback(null)
        bargeInEngine.stop(keepStandby = false)
        vadMonitor.stop()
        mainHandler.post { sttEngine.destroy() }
        ttsEngine.shutdown()
        genAiSpeechEngine.close()
        nanoEngine.close()
        super.onCleared()
    }
}
