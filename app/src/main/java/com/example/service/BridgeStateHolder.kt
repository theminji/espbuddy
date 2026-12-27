package com.example.service

import android.content.Context
import com.example.ai.SystemPromptBuilder
import com.example.audio.ProcessedRobotAudio
import com.example.audio.VoskAsrEngine
import com.example.ble.BleUiState
import com.example.data.ActiveTimer
import com.example.data.AgentMemoryEntry
import com.example.data.AgentStore
import com.example.data.AgentTask
import com.example.data.ApiLogEntry
import com.example.data.BotSettings
import com.example.data.ChatTurn
import com.example.data.ConversationThreadMeta
import com.example.data.DisplayStyle
import com.example.data.EspDisplayFrame
import com.example.data.RobotEmotion
import com.example.data.ServerState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.LinkedHashMap
import java.util.UUID

/**
 * Shared singleton bridge coordinating state between Compose UI, the background
 * EspBridgeForegroundService HTTP API server, BLE GATT client, Vosk offline ASR,
 * multi-timer scheduler, and multi-thread AgentStore.
 */
object BridgeStateHolder {

    private const val MAX_CACHED_CLIPS = 12
    private const val MAX_LOG_ENTRIES = 120

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Volatile
    private var agentStore: AgentStore? = null

    @Volatile
    private var storeInitialized = false

    @Volatile
    private var voskEngineInstance: VoskAsrEngine? = null

    @Volatile
    private var timerManagerInstance: TimerManager? = null

    @Volatile
    private var timerCollectorJob: kotlinx.coroutines.Job? = null

    private val _serverState = MutableStateFlow(ServerState(localIp = findLocalIpv4()))
    val serverState: StateFlow<ServerState> = _serverState.asStateFlow()

    private val _displayFrame = MutableStateFlow(EspDisplayFrame())
    val displayFrame: StateFlow<EspDisplayFrame> = _displayFrame.asStateFlow()

    private val _apiLogs = MutableStateFlow<List<ApiLogEntry>>(emptyList())
    val apiLogs: StateFlow<List<ApiLogEntry>> = _apiLogs.asStateFlow()

    private val _bleState = MutableStateFlow(BleUiState())
    val bleState: StateFlow<BleUiState> = _bleState.asStateFlow()

    private val _threads = MutableStateFlow<List<ConversationThreadMeta>>(emptyList())
    val threads: StateFlow<List<ConversationThreadMeta>> = _threads.asStateFlow()

    private val _activeThreadId = MutableStateFlow(AgentStore.DEFAULT_THREAD_ID)
    val activeThreadId: StateFlow<String> = _activeThreadId.asStateFlow()

    private val _conversationTurns = MutableStateFlow<List<ChatTurn>>(emptyList())
    val conversationTurns: StateFlow<List<ChatTurn>> = _conversationTurns.asStateFlow()

    private val _agentMemories = MutableStateFlow<List<AgentMemoryEntry>>(emptyList())
    val agentMemories: StateFlow<List<AgentMemoryEntry>> = _agentMemories.asStateFlow()

    private val _agentTasks = MutableStateFlow<List<AgentTask>>(emptyList())
    val agentTasks: StateFlow<List<AgentTask>> = _agentTasks.asStateFlow()

    private val _activeTimers = MutableStateFlow<List<ActiveTimer>>(emptyList())
    val activeTimers: StateFlow<List<ActiveTimer>> = _activeTimers.asStateFlow()

    private val _contextTokensUsed = MutableStateFlow(0)
    val contextTokensUsed: StateFlow<Int> = _contextTokensUsed.asStateFlow()

    @Volatile
    private var timerSpeechCallback: ((ActiveTimer) -> Unit)? = null

    @Volatile
    var latestSettings: BotSettings = BotSettings()

    private val audioCache = object : LinkedHashMap<String, ProcessedRobotAudio>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ProcessedRobotAudio>?): Boolean {
            return size > MAX_CACHED_CLIPS
        }
    }

    fun getVoskEngine(context: Context): VoskAsrEngine {
        voskEngineInstance?.let { return it }
        return synchronized(this) {
            voskEngineInstance ?: VoskAsrEngine(context.applicationContext).also {
                voskEngineInstance = it
            }
        }
    }

    fun getTimerManager(context: Context): TimerManager {
        timerManagerInstance?.let { return it }
        return synchronized(this) {
            timerManagerInstance ?: TimerManager(context.applicationContext).also { tm ->
                timerManagerInstance = tm
                tm.onTimerFired = { timer ->
                    timerSpeechCallback?.invoke(timer)
                }
                timerCollectorJob?.cancel()
                timerCollectorJob = scope.launch {
                    tm.activeTimers.collect { list ->
                        _activeTimers.value = list
                    }
                }
            }
        }
    }

    fun registerTimerSpeechCallback(cb: ((ActiveTimer) -> Unit)?) {
        timerSpeechCallback = cb
    }

    fun scheduleTimer(context: Context, seconds: Int, label: String): ActiveTimer {
        val tm = getTimerManager(context)
        return tm.scheduleTimer(
            seconds = seconds,
            label = label,
            useSystemAlarmClock = latestSettings.useAlarmClockForTimers
        )
    }

    fun cancelTimer(context: Context, timerId: String): Boolean {
        return getTimerManager(context).cancelTimer(timerId)
    }

    fun clearAllTimers(context: Context) {
        getTimerManager(context).clearAll()
    }

    fun ensureStoreInitialized(context: Context): AgentStore {
        agentStore?.let { return it }
        return synchronized(this) {
            agentStore ?: AgentStore(context.applicationContext).also { store ->
                agentStore = store
                if (!storeInitialized) {
                    storeInitialized = true
                    val loadedThreads = store.loadThreadsMeta()
                    _threads.value = loadedThreads
                    val activeId = loadedThreads.first().id
                    _activeThreadId.value = activeId
                    val turns = store.loadThreadTurns(activeId)
                    _conversationTurns.value = turns
                    _agentMemories.value = store.loadMemories()
                    _agentTasks.value = store.loadTasks()
                    _apiLogs.value = store.loadApiLogs()
                    recomputeContextTokens(turns)
                }
            }
        }
    }

    fun getActiveThreadMeta(): ConversationThreadMeta? {
        val activeId = _activeThreadId.value
        return _threads.value.firstOrNull { it.id == activeId }
    }

    fun updateThreadRollingSummary(
        context: Context,
        threadId: String,
        summary: String,
        summarizedUpToTurnCount: Int
    ) {
        val store = ensureStoreInitialized(context)
        val cleanSummary = summary.trim().take(700)
        val updated = _threads.value.map { meta ->
            if (meta.id == threadId) {
                meta.copy(
                    rollingSummary = cleanSummary,
                    summarizedUpToTurnCount = summarizedUpToTurnCount.coerceAtLeast(0)
                )
            } else meta
        }
        _threads.value = updated
        recomputeContextTokens()
        store.saveThreadsMetaAsync(updated)
    }

    fun recomputeContextTokens(turns: List<ChatTurn> = _conversationTurns.value) {
        val recent = turns.takeLast(10)
        val memoryChars = SystemPromptBuilder.memoriesBlock(_agentMemories.value).length
        val summaryChars = SystemPromptBuilder.rollingSummaryBlock(getActiveThreadMeta()?.rollingSummary.orEmpty()).length
        val chars = recent.sumOf { t ->
            t.text.length + (t.toolCall?.argumentsJson?.length ?: 0) + (t.toolCall?.resultJson?.length ?: 0)
        }
        // Rough 4 chars/token estimate for display meter against Nano's practical prompt budget
        _contextTokensUsed.value = ((chars + memoryChars + summaryChars + 900) / 4).coerceAtLeast(0)
    }

    fun createNewThread(context: Context, title: String? = null): ConversationThreadMeta {
        val store = ensureStoreInitialized(context)
        val now = System.currentTimeMillis()
        val id = "t_${UUID.randomUUID().toString().take(8)}"
        val count = _threads.value.size + 1
        val meta = ConversationThreadMeta(
            id = id,
            title = title?.trim()?.take(48)?.ifBlank { null } ?: "Chat $count",
            turnCount = 0,
            toolCallCount = 0,
            updatedAtMs = now,
            createdAtMs = now
        )
        val updatedThreads = listOf(meta) + _threads.value
        _threads.value = updatedThreads
        _activeThreadId.value = id
        _conversationTurns.value = emptyList()
        recomputeContextTokens(emptyList())
        store.saveThreadsMetaAsync(updatedThreads)
        store.saveThreadTurnsAsync(id, emptyList())
        return meta
    }

    fun switchThread(context: Context, threadId: String) {
        val store = ensureStoreInitialized(context)
        if (_threads.value.none { it.id == threadId }) return
        _activeThreadId.value = threadId
        val turns = store.loadThreadTurns(threadId)
        _conversationTurns.value = turns
        recomputeContextTokens(turns)
    }

    fun renameThread(context: Context, threadId: String, newTitle: String) {
        val clean = newTitle.trim().take(48)
        if (clean.isEmpty()) return
        val store = ensureStoreInitialized(context)
        val updated = _threads.value.map {
            if (it.id == threadId) it.copy(title = clean, updatedAtMs = System.currentTimeMillis()) else it
        }
        _threads.value = updated
        store.saveThreadsMetaAsync(updated)
    }

    fun deleteThread(context: Context, threadId: String) {
        val store = ensureStoreInitialized(context)
        val remaining = _threads.value.filterNot { it.id == threadId }
        store.deleteThreadTurnsAsync(threadId)
        if (remaining.isEmpty()) {
            val now = System.currentTimeMillis()
            val fresh = ConversationThreadMeta(
                id = AgentStore.DEFAULT_THREAD_ID,
                title = AgentStore.DEFAULT_THREAD_TITLE,
                turnCount = 0,
                toolCallCount = 0,
                updatedAtMs = now,
                createdAtMs = now
            )
            _threads.value = listOf(fresh)
            _activeThreadId.value = fresh.id
            _conversationTurns.value = emptyList()
            recomputeContextTokens(emptyList())
            store.saveThreadsMetaAsync(listOf(fresh))
            store.saveThreadTurnsAsync(fresh.id, emptyList())
        } else {
            _threads.value = remaining
            store.saveThreadsMetaAsync(remaining)
            if (_activeThreadId.value == threadId) {
                val nextId = remaining.first().id
                _activeThreadId.value = nextId
                val turns = store.loadThreadTurns(nextId)
                _conversationTurns.value = turns
                recomputeContextTokens(turns)
            }
        }
    }

    fun exportActiveThread(context: Context, markdown: Boolean): Pair<String, String> {
        val store = ensureStoreInitialized(context)
        val meta = _threads.value.firstOrNull { it.id == _activeThreadId.value }
            ?: ConversationThreadMeta(_activeThreadId.value, AgentStore.DEFAULT_THREAD_TITLE)
        val turns = _conversationTurns.value
        val content = if (markdown) {
            store.exportThreadAsMarkdown(meta, turns)
        } else {
            store.exportThreadAsJson(meta, turns)
        }
        return meta.title to content
    }

    private fun syncActiveThreadMeta(store: AgentStore, turns: List<ChatTurn>) {
        val threadId = _activeThreadId.value
        val now = System.currentTimeMillis()
        val toolCount = turns.count { it.role == ChatTurn.Role.TOOL_CALL }
        val updated = _threads.value.map { meta ->
            if (meta.id == threadId) {
                val autoTitle = if (meta.turnCount == 0 && meta.title.startsWith("Chat ") && turns.any { it.role == ChatTurn.Role.USER }) {
                    turns.first { it.role == ChatTurn.Role.USER }.text.trim().take(28)
                } else meta.title
                meta.copy(
                    title = autoTitle,
                    turnCount = turns.size,
                    toolCallCount = toolCount,
                    updatedAtMs = now
                )
            } else meta
        }.sortedByDescending { it.updatedAtMs }
        _threads.value = updated
        store.saveThreadsMetaAsync(updated)
    }

    fun appendConversationTurn(context: Context, turn: ChatTurn) {
        val store = ensureStoreInitialized(context)
        val updated = (_conversationTurns.value + turn).let { list ->
            if (list.size > AgentStore.MAX_CONVERSATION_TURNS) list.takeLast(AgentStore.MAX_CONVERSATION_TURNS) else list
        }
        _conversationTurns.value = updated
        recomputeContextTokens(updated)
        store.saveThreadTurnsAsync(_activeThreadId.value, updated)
        syncActiveThreadMeta(store, updated)
    }

    fun upsertConversationTurn(context: Context, turn: ChatTurn) {
        val store = ensureStoreInitialized(context)
        val current = _conversationTurns.value
        val updated = if (current.any { it.id == turn.id }) {
            current.map { if (it.id == turn.id) turn else it }
        } else {
            current + turn
        }.let { list ->
            if (list.size > AgentStore.MAX_CONVERSATION_TURNS) list.takeLast(AgentStore.MAX_CONVERSATION_TURNS) else list
        }
        _conversationTurns.value = updated
        recomputeContextTokens(updated)
        store.saveThreadTurnsAsync(_activeThreadId.value, updated)
        syncActiveThreadMeta(store, updated)
    }

    fun updateConversationTurnInMemory(turnId: String, transform: (ChatTurn) -> ChatTurn) {
        _conversationTurns.update { list ->
            list.map { if (it.id == turnId) transform(it) else it }
        }
    }

    fun clearConversation(context: Context) {
        val store = ensureStoreInitialized(context)
        val activeId = _activeThreadId.value
        val updatedThreads = _threads.value.map { meta ->
            if (meta.id == activeId) meta.copy(rollingSummary = "", summarizedUpToTurnCount = 0) else meta
        }
        _threads.value = updatedThreads
        _conversationTurns.value = emptyList()
        recomputeContextTokens(emptyList())
        store.saveThreadsMetaAsync(updatedThreads)
        store.saveThreadTurnsAsync(activeId, emptyList())
        syncActiveThreadMeta(store, emptyList())
    }

    fun updateMemories(context: Context, transform: (List<AgentMemoryEntry>) -> List<AgentMemoryEntry>): List<AgentMemoryEntry> {
        val store = ensureStoreInitialized(context)
        val updated = transform(_agentMemories.value)
        _agentMemories.value = updated
        recomputeContextTokens()
        store.saveMemories(updated)
        return updated
    }

    fun clearMemories(context: Context) {
        val store = ensureStoreInitialized(context)
        _agentMemories.value = emptyList()
        recomputeContextTokens()
        store.clearMemories()
    }

    fun updateTasks(context: Context, transform: (List<AgentTask>) -> List<AgentTask>): List<AgentTask> {
        val store = ensureStoreInitialized(context)
        val updated = transform(_agentTasks.value)
        _agentTasks.value = updated
        store.saveTasks(updated)
        return updated
    }

    fun clearTasks(context: Context) {
        val store = ensureStoreInitialized(context)
        _agentTasks.value = emptyList()
        store.clearTasks()
    }

    fun cacheAudio(id: String, audio: ProcessedRobotAudio) {
        synchronized(audioCache) {
            audioCache[id] = audio
        }
    }

    fun getAudio(id: String): ProcessedRobotAudio? {
        synchronized(audioCache) {
            return audioCache[id]
        }
    }

    fun updateServerState(transform: (ServerState) -> ServerState) {
        _serverState.update(transform)
    }

    fun updateDisplayFrame(frame: EspDisplayFrame) {
        _displayFrame.value = frame
    }

    fun updateBleState(state: BleUiState) {
        _bleState.value = state
    }

    fun updateDisplayFromText(
        text: String,
        emotion: RobotEmotion,
        style: DisplayStyle = latestSettings.displayStyle,
        speaking: Boolean = false,
        listening: Boolean = false,
        waveform: List<Float> = _displayFrame.value.waveform,
        source: String = "LOCAL"
    ) {
        _displayFrame.value = EspDisplayFrame(
            lines = wrapForDisplay(text, style.maxCols, style.maxRows),
            rawText = text,
            emotion = emotion,
            speaking = speaking,
            listening = listening,
            waveform = waveform,
            source = source,
            sampleRate = 16000,
            updatedAtMs = System.currentTimeMillis()
        )
    }

    fun addLog(entry: ApiLogEntry) {
        val updated = (listOf(entry) + _apiLogs.value).take(MAX_LOG_ENTRIES)
        _apiLogs.value = updated
        _serverState.update { it.copy(requestCount = it.requestCount + 1) }
        agentStore?.saveApiLogsAsync(updated)
    }

    fun clearLogs() {
        _apiLogs.value = emptyList()
        agentStore?.clearApiLogsAsync()
    }

    fun refreshLocalIp(): String {
        val ip = findLocalIpv4()
        _serverState.update { it.copy(localIp = ip) }
        return ip
    }

    fun wrapForDisplay(text: String, maxCols: Int = 20, maxRows: Int = 4): List<String> {
        val words = text.replace('\n', ' ').split(Regex("\\s+")).filter { it.isNotBlank() }
        if (words.isEmpty()) return listOf("READY")
        val lines = mutableListOf<String>()
        val current = StringBuilder()
        for (word in words) {
            val candidateLen = if (current.isEmpty()) word.length else current.length + 1 + word.length
            if (candidateLen <= maxCols) {
                if (current.isNotEmpty()) current.append(' ')
                current.append(word)
            } else {
                if (current.isNotEmpty()) {
                    lines.add(current.toString())
                    current.clear()
                }
                if (word.length > maxCols) {
                    current.append(word.take(maxCols - 1)).append("…")
                } else {
                    current.append(word)
                }
            }
            if (lines.size >= maxRows) break
        }
        if (current.isNotEmpty() && lines.size < maxRows) {
            lines.add(current.toString())
        }
        return lines
    }

    private fun findLocalIpv4(): String {
        return try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return "127.0.0.1"
            for (nif in interfaces) {
                if (!nif.isUp || nif.isLoopback) continue
                for (addr in nif.inetAddresses) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val ip = addr.hostAddress
                        if (!ip.isNullOrBlank()) return ip
                    }
                }
            }
            "127.0.0.1"
        } catch (_: Throwable) {
            "127.0.0.1"
        }
    }
}
