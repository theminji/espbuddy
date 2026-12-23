package com.example.service

import com.example.audio.ProcessedRobotAudio
import com.example.ble.BleUiState
import com.example.data.ApiLogEntry
import com.example.data.BotSettings
import com.example.data.DisplayStyle
import com.example.data.EspDisplayFrame
import com.example.data.RobotEmotion
import com.example.data.ServerState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.LinkedHashMap

/**
 * Shared singleton bridge coordinating state between Compose UI and the background
 * EspBridgeForegroundService HTTP API server.
 */
object BridgeStateHolder {

    private const val MAX_CACHED_CLIPS = 12
    private const val MAX_LOG_ENTRIES = 60

    private val _serverState = MutableStateFlow(ServerState(localIp = findLocalIpv4()))
    val serverState: StateFlow<ServerState> = _serverState.asStateFlow()

    private val _displayFrame = MutableStateFlow(EspDisplayFrame())
    val displayFrame: StateFlow<EspDisplayFrame> = _displayFrame.asStateFlow()

    private val _apiLogs = MutableStateFlow<List<ApiLogEntry>>(emptyList())
    val apiLogs: StateFlow<List<ApiLogEntry>> = _apiLogs.asStateFlow()

    private val _bleState = MutableStateFlow(BleUiState())
    val bleState: StateFlow<BleUiState> = _bleState.asStateFlow()

    @Volatile
    var latestSettings: BotSettings = BotSettings()

    private val audioCache = object : LinkedHashMap<String, ProcessedRobotAudio>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ProcessedRobotAudio>?): Boolean {
            return size > MAX_CACHED_CLIPS
        }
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
        _apiLogs.update { current ->
            (listOf(entry) + current).take(MAX_LOG_ENTRIES)
        }
        _serverState.update { it.copy(requestCount = it.requestCount + 1) }
    }

    fun clearLogs() {
        _apiLogs.value = emptyList()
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
