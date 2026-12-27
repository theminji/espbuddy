package com.example.service

import android.content.Context
import android.util.Base64
import com.example.ai.AgentOrchestrator
import com.example.ai.AgentToolRegistry
import com.example.ai.ChatPipeline
import com.example.ai.GeminiNanoEngine
import com.example.audio.RobotDspProcessor
import com.example.audio.RobotTtsEngine
import com.example.audio.SentenceStreamChunker
import com.example.audio.VoiceActivityDetector
import com.example.data.ApiLogEntry
import com.example.data.ChatTurn
import com.example.data.PipelineTrace
import com.example.data.RobotEmotion
import fi.iki.elonen.NanoHTTPD
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.BufferedWriter
import java.io.ByteArrayInputStream
import java.io.OutputStreamWriter
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.Collections
import java.util.LinkedHashMap
import java.util.UUID
import java.util.concurrent.Executors

@Serializable
private data class ChatApiRequest(
    val text: String = "",
    val preset: String? = null,
    val tts_only: Boolean = false,
    val include_audio_base64: Boolean = true
)

/**
 * Hardened embedded HTTP server (NanoHTTPD) listening on the phone's local Wi-Fi network so an
 * ESP32 board can POST audio/text and receive processed 16kHz robot WAV + display frames.
 * Includes bounded thread pooling, optional Bearer/X-Api-Key auth, LRU VAD sessions, timeouts,
 * and offline Vosk ASR transcription on raw ESP32 PCM/WAV uploads.
 */
class EspLocalHttpServer(
    private val appContext: Context,
    port: Int,
    private val nanoEngine: GeminiNanoEngine,
    private val ttsEngine: RobotTtsEngine
) : NanoHTTPD(port) {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val streamExecutor = Executors.newFixedThreadPool(8) { runnable ->
        Thread(runnable, "BotBridge-Stream").apply { isDaemon = true }
    }

    private val activeVadSessions: MutableMap<String, VoiceActivityDetector> =
        Collections.synchronizedMap(object : LinkedHashMap<String, VoiceActivityDetector>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, VoiceActivityDetector>?): Boolean {
                return size > 16
            }
        })

    override fun stop() {
        streamExecutor.shutdownNow()
        super.stop()
    }

    override fun serve(session: IHTTPSession): Response {
        val startedAt = System.currentTimeMillis()
        val path = session.uri.orEmpty()
        val method = session.method
        val clientIp = session.remoteIpAddress ?: "unknown"
        val originHeader = session.headers["origin"]

        if (method == Method.OPTIONS) {
            return addCors(newFixedLengthResponse(Response.Status.NO_CONTENT, MIME_PLAINTEXT, ""), originHeader)
        }

        // Optional Bearer / X-Api-Key token enforcement (keeps /health open for liveness checks)
        val requiredToken = BridgeStateHolder.latestSettings.apiAuthToken.trim()
        if (requiredToken.isNotEmpty() && path != "/health" && !isAuthorized(session, requiredToken)) {
            val err = """{"error":"Unauthorized — supply Authorization: Bearer <token> or X-Api-Key header"}"""
            recordLog(method.name, path, 401, clientIp, "Rejected (invalid token)", startedAt, err.length)
            return addCors(newFixedLengthResponse(Response.Status.UNAUTHORIZED, "application/json", err), originHeader)
        }

        val response = try {
            when {
                method == Method.GET && path == "/health" -> handleHealth(clientIp, startedAt)
                method == Method.GET && path == "/api/display" -> handleDisplay(clientIp, startedAt)
                method == Method.GET && path == "/api/tools" -> handleListTools(clientIp, startedAt)
                method == Method.GET && path == "/api/threads" -> handleListThreads(clientIp, startedAt)
                method == Method.GET && path == "/api/timers" -> handleListTimers(clientIp, startedAt)
                method == Method.GET && path.startsWith("/api/audio/") -> {
                    val clipId = path.removePrefix("/api/audio/").trim()
                    handleGetAudio(clipId, clientIp, startedAt)
                }
                method == Method.POST && path == "/api/wake" -> handleWake(clientIp, startedAt)
                method == Method.POST && path == "/api/chat" -> handleChat(session, clientIp, startedAt)
                method == Method.POST && path == "/api/chat/stream" -> handleChatStream(session, clientIp, startedAt)
                method == Method.POST && path == "/api/audio" -> handleAudioUpload(session, clientIp, startedAt)
                else -> {
                    val body = buildJsonObject {
                        put("error", "Unknown endpoint")
                        put("endpoints", JsonArray(listOf(
                            JsonPrimitive("GET /health"),
                            JsonPrimitive("GET /api/display"),
                            JsonPrimitive("GET /api/tools"),
                            JsonPrimitive("GET /api/threads"),
                            JsonPrimitive("GET /api/timers"),
                            JsonPrimitive("GET /api/audio/{id}"),
                            JsonPrimitive("POST /api/wake"),
                            JsonPrimitive("POST /api/chat"),
                            JsonPrimitive("POST /api/chat/stream"),
                            JsonPrimitive("POST /api/audio")
                        )))
                    }.toString()
                    recordLog(method.name, path, 404, clientIp, "Not found", startedAt, body.length)
                    newFixedLengthResponse(Response.Status.NOT_FOUND, "application/json", body)
                }
            }
        } catch (t: Throwable) {
            val errJson = buildJsonObject {
                put("error", t.localizedMessage ?: "Internal server error")
            }.toString()
            recordLog(method.name, path, 500, clientIp, t.javaClass.simpleName, startedAt, errJson.length)
            newFixedLengthResponse(Response.Status.INTERNAL_ERROR, "application/json", errJson)
        }

        return addCors(response, originHeader)
    }

    private fun isAuthorized(session: IHTTPSession, expectedToken: String): Boolean {
        val authHeader = session.headers["authorization"]?.trim().orEmpty()
        val apiKey = session.headers["x-api-key"]?.trim().orEmpty()
        val bearer = if (authHeader.startsWith("Bearer ", ignoreCase = true)) {
            authHeader.substring(7).trim()
        } else ""
        return (bearer.isNotEmpty() && constantTimeEquals(bearer, expectedToken)) ||
            (apiKey.isNotEmpty() && constantTimeEquals(apiKey, expectedToken))
    }

    private fun constantTimeEquals(a: String, b: String): Boolean {
        val ab = a.toByteArray(Charsets.UTF_8)
        val bb = b.toByteArray(Charsets.UTF_8)
        if (ab.size != bb.size) return false
        var diff = 0
        for (i in ab.indices) diff = diff or (ab[i].toInt() xor bb[i].toInt())
        return diff == 0
    }

    private fun handleHealth(clientIp: String, startedAt: Long): Response {
        val state = BridgeStateHolder.serverState.value
        val settings = BridgeStateHolder.latestSettings
        val voskState = BridgeStateHolder.getVoskEngine(appContext).state.value
        val uptimeSec = if (state.startedAtMs > 0L) (System.currentTimeMillis() - state.startedAtMs) / 1000L else 0L
        val body = buildJsonObject {
            put("status", "ok")
            put("service", "BotBridge")
            put("ip", state.localIp)
            put("port", state.port)
            put("uptime_sec", uptimeSec)
            put("requests", state.requestCount)
            put("auth_enabled", settings.apiAuthToken.isNotBlank())
            put("nano_status", nanoEngine.statusCodeLabel())
            put("tts_ready", ttsEngine.isReady.value)
            put("vosk_ready", voskState is com.example.audio.VoskModelState.Ready)
            put("active_timers", BridgeStateHolder.activeTimers.value.size)
            put("preset", settings.selectedPresetId)
            put("sample_rate", RobotDspProcessor.TARGET_SAMPLE_RATE)
            put("vad_margin_db", settings.vadConfig.marginDb)
            put("vad_end_silence_ms", settings.vadConfig.endSilenceMs)
        }.toString()
        recordLog("GET", "/health", 200, clientIp, "Health check OK", startedAt, body.length)
        return newFixedLengthResponse(Response.Status.OK, "application/json", body)
    }

    private fun handleDisplay(clientIp: String, startedAt: Long): Response {
        val frame = BridgeStateHolder.displayFrame.value
        val body = buildJsonObject {
            put("lines", JsonArray(frame.lines.map { JsonPrimitive(it) }))
            put("raw_text", frame.rawText)
            put("emotion", frame.emotion.tag)
            put("speaking", frame.speaking)
            put("listening", frame.listening)
            put("source", frame.source)
            put("sample_rate", frame.sampleRate)
            put("updated_at_ms", frame.updatedAtMs)
        }.toString()
        recordLog("GET", "/api/display", 200, clientIp, "Display frame (${frame.emotion.tag})", startedAt, body.length)
        return newFixedLengthResponse(Response.Status.OK, "application/json", body)
    }

    private fun handleListTools(clientIp: String, startedAt: Long): Response {
        val body = buildJsonObject {
            put("count", AgentToolRegistry.specs.size)
            put("tools", JsonArray(AgentToolRegistry.specs.map { spec ->
                buildJsonObject {
                    put("name", spec.name)
                    put("category", spec.category)
                    put("description", spec.description)
                }
            }))
        }.toString()
        recordLog("GET", "/api/tools", 200, clientIp, "${AgentToolRegistry.specs.size} agent tools", startedAt, body.length)
        return newFixedLengthResponse(Response.Status.OK, "application/json", body)
    }

    private fun handleListThreads(clientIp: String, startedAt: Long): Response {
        val activeId = BridgeStateHolder.activeThreadId.value
        val threads = BridgeStateHolder.threads.value
        val body = buildJsonObject {
            put("active_thread_id", activeId)
            put("count", threads.size)
            put("threads", JsonArray(threads.map { t ->
                buildJsonObject {
                    put("id", t.id)
                    put("title", t.title)
                    put("turn_count", t.turnCount)
                    put("tool_call_count", t.toolCallCount)
                    put("updated_at_ms", t.updatedAtMs)
                }
            }))
        }.toString()
        recordLog("GET", "/api/threads", 200, clientIp, "${threads.size} thread(s)", startedAt, body.length)
        return newFixedLengthResponse(Response.Status.OK, "application/json", body)
    }

    private fun handleListTimers(clientIp: String, startedAt: Long): Response {
        val timers = BridgeStateHolder.activeTimers.value
        val body = buildJsonObject {
            put("count", timers.size)
            put("timers", JsonArray(timers.map { t ->
                buildJsonObject {
                    put("id", t.id)
                    put("label", t.label)
                    put("total_seconds", t.totalSeconds)
                    put("remaining_seconds", t.remainingSeconds)
                    put("fire_at_ms", t.fireAtMs)
                }
            }))
        }.toString()
        recordLog("GET", "/api/timers", 200, clientIp, "${timers.size} active timer(s)", startedAt, body.length)
        return newFixedLengthResponse(Response.Status.OK, "application/json", body)
    }

    private fun handleGetAudio(clipId: String, clientIp: String, startedAt: Long): Response {
        val clip = BridgeStateHolder.getAudio(clipId)
        if (clip == null) {
            val err = """{"error":"Audio clip expired or not found"}"""
            recordLog("GET", "/api/audio/$clipId", 404, clientIp, "Clip missing", startedAt, err.length)
            return newFixedLengthResponse(Response.Status.NOT_FOUND, "application/json", err)
        }
        recordLog("GET", "/api/audio/$clipId", 200, clientIp, "Streamed WAV (${clip.durationMs}ms)", startedAt, clip.wavBytes.size)
        return newFixedLengthResponse(
            Response.Status.OK,
            "audio/wav",
            ByteArrayInputStream(clip.wavBytes),
            clip.wavBytes.size.toLong()
        )
    }

    private fun handleWake(clientIp: String, startedAt: Long): Response {
        val settings = BridgeStateHolder.latestSettings
        val sessionId = UUID.randomUUID().toString().take(8)
        activeVadSessions[sessionId] = VoiceActivityDetector(settings.vadConfig)
        BridgeStateHolder.updateDisplayFromText(
            text = "Wake word detected. Listening...",
            emotion = RobotEmotion.LISTENING,
            style = settings.displayStyle,
            listening = true,
            source = "ESP32-WAKE"
        )
        val body = buildJsonObject {
            put("status", "awake")
            put("session_id", sessionId)
            put("pipeline", "esp32_wake -> phone_vad_vosk_llm_tts")
            put("sample_rate", settings.vadConfig.sampleRate)
            put("frame_ms", settings.vadConfig.frameMs)
            put("end_silence_ms", settings.vadConfig.endSilenceMs)
            put("margin_db", settings.vadConfig.marginDb)
        }.toString()
        recordLog("POST", "/api/wake", 200, clientIp, "Wake session $sessionId", startedAt, body.length)
        return newFixedLengthResponse(Response.Status.OK, "application/json", body)
    }

    private fun handleChat(session: IHTTPSession, clientIp: String, startedAt: Long): Response {
        val files = HashMap<String, String>()
        session.parseBody(files)
        val rawBody = files["postData"].orEmpty()
        val req = runCatching {
            if (rawBody.trimStart().startsWith("{")) {
                json.decodeFromString<ChatApiRequest>(rawBody)
            } else {
                ChatApiRequest(text = rawBody.trim())
            }
        }.getOrElse { ChatApiRequest(text = rawBody.trim()) }

        val inputText = req.text.trim()
        if (inputText.isEmpty()) {
            val err = """{"error":"Missing text field"}"""
            recordLog("POST", "/api/chat", 400, clientIp, "Empty text payload", startedAt, err.length)
            return newFixedLengthResponse(Response.Status.BAD_REQUEST, "application/json", err)
        }

        val settings = BridgeStateHolder.latestSettings
        val chatResult = runBlocking {
            withTimeoutOrNull(60_000L) {
                ChatPipeline.runChatText(
                    appContext = appContext,
                    nanoEngine = nanoEngine,
                    settings = settings,
                    inputText = inputText,
                    presetQuery = req.preset,
                    ttsOnly = req.tts_only,
                    source = "ESP32-HTTP"
                )
            }
        }
        if (chatResult == null) {
            val err = """{"error":"Agent inference timed out (60s)"}"""
            recordLog("POST", "/api/chat", 504, clientIp, "Timeout 60s", startedAt, err.length)
            return newFixedLengthResponse(Response.Status.INTERNAL_ERROR, "application/json", err)
        }

        if (chatResult.errorMessage != null) {
            val err = buildJsonObject {
                put("error", chatResult.errorMessage)
                put("hint", "Pass \"tts_only\": true to synthesize robot audio directly.")
            }.toString()
            recordLog("POST", "/api/chat", 503, clientIp, "Nano ${nanoEngine.statusCodeLabel()}", startedAt, err.length)
            return newFixedLengthResponse(Response.Status.SERVICE_UNAVAILABLE, "application/json", err)
        }

        val dsp = chatResult.matchedPreset?.dsp ?: settings.dspParams
        val replyText = chatResult.replyText
        val llmMs = chatResult.llmMs
        val usedNano = chatResult.usedGeminiNano
        val toolUsed = chatResult.toolUsed

        val synth = runBlocking {
            withTimeoutOrNull(25_000L) {
                ttsEngine.synthesize(
                    text = replyText,
                    params = dsp,
                    preprocessText = settings.preprocessTtsText
                )
            }
        } ?: run {
            val err = """{"error":"TTS synthesis timed out"}"""
            recordLog("POST", "/api/chat", 504, clientIp, "TTS timeout", startedAt, err.length)
            return newFixedLengthResponse(Response.Status.INTERNAL_ERROR, "application/json", err)
        }
        BridgeStateHolder.cacheAudio(synth.audioId, synth.audio)
        val emotion = RobotEmotion.fromText(replyText)
        val lines = BridgeStateHolder.wrapForDisplay(
            replyText,
            settings.displayStyle.maxCols,
            settings.displayStyle.maxRows
        )

        BridgeStateHolder.appendConversationTurn(
            appContext,
            ChatTurn(
                id = UUID.randomUUID().toString().take(8),
                role = ChatTurn.Role.ROBOT,
                text = replyText,
                emotion = emotion,
                audioId = synth.audioId,
                source = "ESP32-HTTP",
                toolCalls = chatResult.toolCalls,
                trace = PipelineTrace(
                    llmMs = llmMs,
                    ttsMs = synth.ttsMs,
                    dspMs = synth.dspMs,
                    wavBytes = synth.audio.wavBytes.size,
                    sampleRate = synth.audio.sampleRate,
                    durationMs = synth.audio.durationMs,
                    engineLabel = if (usedNano) "Agent • ${chatResult.toolMode}" else "Direct TTS",
                    toolUsed = toolUsed,
                    toolCallCount = chatResult.toolCalls.size,
                    toolMode = chatResult.toolMode,
                    spokenText = synth.spokenText.takeIf { it != replyText }
                )
            )
        )

        BridgeStateHolder.updateDisplayFromText(
            text = replyText,
            emotion = emotion,
            style = settings.displayStyle,
            speaking = false,
            waveform = synth.audio.waveformBars,
            source = toolUsed?.uppercase() ?: "ESP32"
        )

        val state = BridgeStateHolder.serverState.value
        val audioUrl = "http://${state.localIp}:${state.port}/api/audio/${synth.audioId}"
        val totalLatency = System.currentTimeMillis() - startedAt
        val payload = buildJsonObject {
            put("transcript", inputText)
            put("reply_text", replyText)
            put("spoken_text", synth.spokenText)
            if (toolUsed != null) put("tool_used", toolUsed)
            put("tool_call_count", chatResult.toolCalls.size)
            put("tool_mode", chatResult.toolMode)
            put("display_lines", JsonArray(lines.map { JsonPrimitive(it) }))
            put("emotion", emotion.tag)
            put("used_gemini_nano", usedNano)
            put("nano_status", nanoEngine.statusCodeLabel())
            put("audio_id", synth.audioId)
            put("audio_url", audioUrl)
            put("sample_rate", synth.audio.sampleRate)
            put("duration_ms", synth.audio.durationMs)
            put("wav_bytes", synth.audio.wavBytes.size)
            put("latency_ms", totalLatency)
            put("llm_ms", llmMs)
            put("tts_ms", synth.ttsMs)
            put("dsp_ms", synth.dspMs)
            put("listen_followup", settings.autoFollowUp)
            put("followup_enabled", settings.autoFollowUp)
            if (req.include_audio_base64) {
                put("audio_base64", Base64.encodeToString(synth.audio.wavBytes, Base64.NO_WRAP))
            }
        }.toString()

        recordLog("POST", "/api/chat", 200, clientIp, "ESP32 reply (${chatResult.toolCalls.size} tool(s), ${synth.audio.durationMs}ms WAV)", startedAt, payload.length)
        return newFixedLengthResponse(Response.Status.OK, "application/json", payload)
    }

    private fun handleChatStream(session: IHTTPSession, clientIp: String, startedAt: Long): Response {
        val files = HashMap<String, String>()
        session.parseBody(files)
        val rawBody = files["postData"].orEmpty()
        val req = runCatching {
            if (rawBody.trimStart().startsWith("{")) {
                json.decodeFromString<ChatApiRequest>(rawBody)
            } else {
                ChatApiRequest(text = rawBody.trim())
            }
        }.getOrElse { ChatApiRequest(text = rawBody.trim()) }

        val inputText = req.text.trim()
        if (inputText.isEmpty()) {
            val err = """{"error":"Missing text field"}"""
            recordLog("POST", "/api/chat/stream", 400, clientIp, "Empty text payload", startedAt, err.length)
            return newFixedLengthResponse(Response.Status.BAD_REQUEST, "application/json", err)
        }

        val settings = BridgeStateHolder.latestSettings
        val matchedPreset = if (req.preset != null) {
            settings.allPresets.firstOrNull {
                it.id.equals(req.preset, ignoreCase = true) || it.name.equals(req.preset, ignoreCase = true)
            }
        } else null
        val dsp = matchedPreset?.dsp ?: settings.dspParams

        val pipedIn = PipedInputStream(64 * 1024)
        val pipedOut = PipedOutputStream(pipedIn)

        streamExecutor.execute {
            val writer = BufferedWriter(OutputStreamWriter(pipedOut, Charsets.UTF_8))
            var totalBytesOut = 0
            fun writeEvent(obj: JsonObject) {
                val line = obj.toString() + "\n"
                totalBytesOut += line.length
                writer.write(line)
                writer.flush()
            }

            try {
                val serverState = BridgeStateHolder.serverState.value
                val baseUrl = "http://${serverState.localIp}:${serverState.port}"
                val mergedChunks = Collections.synchronizedList(mutableListOf<com.example.audio.ProcessedRobotAudio>())
                var finalReply = ""
                var usedNano = false
                var toolUsed: String? = null
                var toolCount = 0
                var toolMode = "none"
                var llmMs = 0L
                var ttfaMs = 0L
                var savedToolCalls: List<com.example.data.ToolCallRecord> = emptyList()

                runBlocking {
                    withTimeoutOrNull(90_000L) {
                        val textChannel = Channel<String>(Channel.UNLIMITED)
                        coroutineScope {
                            val consumer = launch(Dispatchers.IO) {
                                var idx = 0
                                for (clause in textChannel) {
                                    val synth = ttsEngine.synthesizeChunk(
                                        text = clause,
                                        params = dsp,
                                        addIntroChirp = (idx == 0),
                                        addOutroChirp = false,
                                        preprocessText = settings.preprocessTtsText
                                    )
                                    BridgeStateHolder.cacheAudio(synth.audioId, synth.audio)
                                    mergedChunks.add(synth.audio)
                                    if (ttfaMs == 0L) {
                                        ttfaMs = (System.currentTimeMillis() - startedAt).coerceAtLeast(1L)
                                    }
                                    writeEvent(buildJsonObject {
                                        put("event", "chunk")
                                        put("index", idx)
                                        put("text", clause)
                                        put("spoken_text", synth.spokenText)
                                        put("audio_id", synth.audioId)
                                        put("audio_url", "$baseUrl/api/audio/${synth.audioId}")
                                        put("sample_rate", synth.audio.sampleRate)
                                        put("duration_ms", synth.audio.durationMs)
                                        put("wav_bytes", synth.audio.wavBytes.size)
                                        if (req.include_audio_base64) {
                                            put("audio_base64", Base64.encodeToString(synth.audio.wavBytes, Base64.NO_WRAP))
                                        }
                                    })
                                    idx++
                                }
                            }

                            try {
                                val chunker = SentenceStreamChunker()
                                var streamedAny = false
                                val agentRes = AgentOrchestrator.run(
                                    appContext = appContext,
                                    nanoEngine = nanoEngine,
                                    settings = settings,
                                    inputText = inputText,
                                    source = "ESP32-STRM",
                                    presetQuery = req.preset,
                                    ttsOnly = req.tts_only,
                                    saveUserTurn = true,
                                    onFinalStreamChunk = { partial ->
                                        chunker.push(partial).forEach { clause ->
                                            streamedAny = true
                                            textChannel.trySend(clause)
                                        }
                                    }
                                )
                                llmMs = agentRes.llmMs
                                usedNano = agentRes.usedGeminiNano
                                toolUsed = agentRes.lastToolName
                                toolCount = agentRes.toolCalls.size
                                toolMode = agentRes.toolMode
                                savedToolCalls = agentRes.toolCalls

                                if (agentRes.errorMessage != null) {
                                    writeEvent(buildJsonObject {
                                        put("event", "error")
                                        put("error", agentRes.errorMessage)
                                    })
                                } else {
                                    finalReply = agentRes.finalReply
                                    if (!streamedAny) {
                                        SentenceStreamChunker.splitComplete(finalReply).forEach { textChannel.send(it) }
                                    } else {
                                        chunker.flush()?.let { textChannel.send(it) }
                                    }
                                }
                            } finally {
                                textChannel.close()
                            }
                            consumer.join()
                        }
                    }
                }

                val merged = RobotDspProcessor.combineChunksToProcessedAudio(mergedChunks.toList())
                val mergedId = UUID.randomUUID().toString().take(8)
                BridgeStateHolder.cacheAudio(mergedId, merged)
                val emotion = RobotEmotion.fromText(finalReply)
                val lines = BridgeStateHolder.wrapForDisplay(
                    finalReply,
                    settings.displayStyle.maxCols,
                    settings.displayStyle.maxRows
                )
                if (finalReply.isNotBlank()) {
                    BridgeStateHolder.appendConversationTurn(
                        appContext,
                        ChatTurn(
                            id = UUID.randomUUID().toString().take(8),
                            role = ChatTurn.Role.ROBOT,
                            text = finalReply,
                            emotion = emotion,
                            audioId = mergedId,
                            source = "ESP32-STRM",
                            toolCalls = savedToolCalls,
                            trace = PipelineTrace(
                                llmMs = llmMs,
                                wavBytes = merged.wavBytes.size,
                                sampleRate = merged.sampleRate,
                                durationMs = merged.durationMs,
                                engineLabel = if (usedNano) "Agent • $toolMode" else "Direct TTS",
                                toolUsed = toolUsed,
                                toolCallCount = toolCount,
                                toolMode = toolMode,
                                ttfaMs = ttfaMs
                            )
                        )
                    )
                }
                BridgeStateHolder.updateDisplayFromText(
                    text = finalReply,
                    emotion = emotion,
                    style = settings.displayStyle,
                    speaking = false,
                    waveform = merged.waveformBars,
                    source = toolUsed?.uppercase() ?: "ESP32-STRM"
                )
                writeEvent(buildJsonObject {
                    put("event", "done")
                    put("reply_text", finalReply)
                    if (toolUsed != null) put("tool_used", toolUsed)
                    put("tool_call_count", toolCount)
                    put("tool_mode", toolMode)
                    put("display_lines", JsonArray(lines.map { JsonPrimitive(it) }))
                    put("emotion", emotion.tag)
                    put("used_gemini_nano", usedNano)
                    put("audio_id", mergedId)
                    put("audio_url", "$baseUrl/api/audio/$mergedId")
                    put("chunks", mergedChunks.size)
                    put("ttfa_ms", ttfaMs)
                    put("total_ms", (System.currentTimeMillis() - startedAt).coerceAtLeast(1L))
                    put("listen_followup", settings.autoFollowUp)
                    put("followup_enabled", settings.autoFollowUp)
                })
                recordLog(
                    "POST",
                    "/api/chat/stream",
                    200,
                    clientIp,
                    "Streamed ${mergedChunks.size} chunk(s), $toolCount tool(s), ttfa ${ttfaMs}ms",
                    startedAt,
                    totalBytesOut
                )
            } catch (t: Throwable) {
                runCatching {
                    writeEvent(buildJsonObject {
                        put("event", "error")
                        put("error", t.localizedMessage ?: "Stream error")
                    })
                }
                recordLog("POST", "/api/chat/stream", 500, clientIp, t.javaClass.simpleName, startedAt, totalBytesOut)
            } finally {
                runCatching { writer.close() }
                runCatching { pipedOut.close() }
            }
        }

        return newChunkedResponse(Response.Status.OK, "application/x-ndjson", pipedIn)
    }

    /**
     * Unified audio upload handler:
     * 1. Runs phone-side VAD on raw 16kHz PCM/WAV.
     * 2. Uses `X-Transcript` when supplied, otherwise runs offline Vosk ASR (`vosk-model-small-en-us-0.15`).
     * 3. Routes transcript through `ChatPipeline` (Gemini Nano agent + tool calling) unless `X-Auto-Reply: false`.
     */
    private fun handleAudioUpload(session: IHTTPSession, clientIp: String, startedAt: Long): Response {
        val contentLength = session.headers["content-length"]?.toIntOrNull()?.coerceIn(0, 4 * 1024 * 1024) ?: 0
        val audioBytes = if (contentLength > 0) {
            val buf = ByteArray(contentLength)
            var totalRead = 0
            while (totalRead < contentLength) {
                val read = session.inputStream.read(buf, totalRead, contentLength - totalRead)
                if (read <= 0) break
                totalRead += read
            }
            if (totalRead == contentLength) buf else buf.copyOf(totalRead)
        } else {
            ByteArray(0)
        }

        val rms = RobotDspProcessor.computeWavRms(audioBytes)
        val companionTranscript = session.headers["x-transcript"]?.trim().orEmpty()
        val sessionId = session.headers["x-session-id"]?.trim().orEmpty()
        val autoReply = !session.headers["x-auto-reply"].equals("false", ignoreCase = true)
        val settings = BridgeStateHolder.latestSettings

        val vadReport = VoiceActivityDetector.analyzeAudioBuffer(audioBytes, settings.vadConfig)
        val vadSegmentsJson = JsonArray(
            vadReport.segments.map { seg ->
                buildJsonObject {
                    put("start_ms", seg.startMs)
                    put("end_ms", seg.endMs)
                    put("duration_ms", seg.durationMs)
                }
            }
        )

        if (vadReport.shouldStopStreaming && sessionId.isNotEmpty()) {
            activeVadSessions.remove(sessionId)
        }

        val vosk = BridgeStateHolder.getVoskEngine(appContext)
        var asrStatus = "header_transcript"
        var sttMs = 0L
        val resolvedTranscript = if (companionTranscript.isNotEmpty()) {
            companionTranscript
        } else if (audioBytes.isNotEmpty() && vosk.isInstalled()) {
            val t0 = System.currentTimeMillis()
            val asrRes = runBlocking {
                withTimeoutOrNull(25_000L) {
                    vosk.transcribePcmOrWav(audioBytes, settings.vadConfig.sampleRate)
                }
            }
            sttMs = (System.currentTimeMillis() - t0).coerceAtLeast(1L)
            when {
                asrRes == null -> {
                    asrStatus = "vosk_timeout"
                    ""
                }
                asrRes.isSuccess -> {
                    asrStatus = "vosk_ok"
                    asrRes.getOrDefault("")
                }
                else -> {
                    asrStatus = "vosk_error"
                    ""
                }
            }
        } else {
            asrStatus = if (vosk.isInstalled()) "empty_audio" else "vosk_model_not_installed"
            ""
        }

        if (resolvedTranscript.isNotEmpty() && autoReply) {
            val chatResult = runBlocking {
                withTimeoutOrNull(60_000L) {
                    ChatPipeline.runChatText(
                        appContext = appContext,
                        nanoEngine = nanoEngine,
                        settings = settings,
                        inputText = resolvedTranscript,
                        source = "ESP32-MIC"
                    )
                }
            }
            val replyText = chatResult?.replyText?.takeIf { it.isNotBlank() } ?: resolvedTranscript
            val synth = runBlocking {
                withTimeoutOrNull(25_000L) {
                    ttsEngine.synthesize(
                        text = replyText,
                        params = settings.dspParams,
                        preprocessText = settings.preprocessTtsText
                    )
                }
            }
            val emotion = RobotEmotion.fromText(replyText)
            if (synth != null) {
                BridgeStateHolder.cacheAudio(synth.audioId, synth.audio)
                BridgeStateHolder.appendConversationTurn(
                    appContext,
                    ChatTurn(
                        id = UUID.randomUUID().toString().take(8),
                        role = ChatTurn.Role.ROBOT,
                        text = replyText,
                        emotion = emotion,
                        audioId = synth.audioId,
                        source = "ESP32-MIC",
                        toolCalls = chatResult?.toolCalls.orEmpty(),
                        trace = PipelineTrace(
                            sttMs = sttMs,
                            llmMs = chatResult?.llmMs ?: 0L,
                            ttsMs = synth.ttsMs,
                            dspMs = synth.dspMs,
                            wavBytes = synth.audio.wavBytes.size,
                            sampleRate = synth.audio.sampleRate,
                            durationMs = synth.audio.durationMs,
                            engineLabel = if (chatResult?.usedGeminiNano == true) "Vosk+Agent" else "Vosk+TTS",
                            toolUsed = chatResult?.toolUsed,
                            toolCallCount = chatResult?.toolCalls?.size ?: 0,
                            toolMode = chatResult?.toolMode
                        )
                    )
                )
                BridgeStateHolder.updateDisplayFromText(
                    text = replyText,
                    emotion = emotion,
                    waveform = synth.audio.waveformBars,
                    source = "ESP32-MIC"
                )
            }
            val baseUrl = "http://${BridgeStateHolder.serverState.value.localIp}:$listeningPort"
            val body = buildJsonObject {
                put("received_bytes", audioBytes.size)
                put("rms", rms)
                put("speech_detected", vadReport.speechDetected)
                put("vad_state", vadReport.vadState)
                put("should_stop_streaming", vadReport.shouldStopStreaming)
                put("peak_dbfs", vadReport.peakDbfs)
                put("noise_floor_dbfs", vadReport.noiseFloorDbfs)
                put("threshold_dbfs", vadReport.thresholdDbfs)
                put("total_duration_ms", vadReport.totalDurationMs)
                put("speech_duration_ms", vadReport.speechDurationMs)
                put("trailing_silence_ms", vadReport.trailingSilenceMs)
                put("segments", vadSegmentsJson)
                put("asr_status", asrStatus)
                put("stt_ms", sttMs)
                put("transcript", resolvedTranscript)
                put("reply_text", replyText)
                put("tool_call_count", chatResult?.toolCalls?.size ?: 0)
                if (synth != null) {
                    put("spoken_text", synth.spokenText)
                    put("audio_id", synth.audioId)
                    put("audio_url", "$baseUrl/api/audio/${synth.audioId}")
                    put("sample_rate", synth.audio.sampleRate)
                    put("duration_ms", synth.audio.durationMs)
                    put("wav_bytes", synth.audio.wavBytes.size)
                }
                put("emotion", emotion.tag)
            }.toString()
            recordLog("POST", "/api/audio", 200, clientIp, "VAD:${vadReport.vadState} ASR:$asrStatus (${sttMs}ms)", startedAt, body.length)
            return newFixedLengthResponse(Response.Status.OK, "application/json", body)
        }

        val body = buildJsonObject {
            put("received_bytes", audioBytes.size)
            put("rms", rms)
            put("speech_detected", vadReport.speechDetected)
            put("vad_state", vadReport.vadState)
            put("should_stop_streaming", vadReport.shouldStopStreaming)
            put("peak_dbfs", vadReport.peakDbfs)
            put("noise_floor_dbfs", vadReport.noiseFloorDbfs)
            put("threshold_dbfs", vadReport.thresholdDbfs)
            put("total_duration_ms", vadReport.totalDurationMs)
            put("speech_duration_ms", vadReport.speechDurationMs)
            put("trailing_silence_ms", vadReport.trailingSilenceMs)
            put("segments", vadSegmentsJson)
            put("asr_status", asrStatus)
            put("stt_ms", sttMs)
            put("transcript", resolvedTranscript)
            put("note", if (vosk.isInstalled()) "VAD + offline Vosk ASR complete." else "Install vosk-model-small-en-us-0.15 in Voice Lab for offline ESP32 PCM transcription.")
        }.toString()
        recordLog("POST", "/api/audio", 200, clientIp, "VAD:${vadReport.vadState} ASR:$asrStatus", startedAt, body.length)
        return newFixedLengthResponse(Response.Status.OK, "application/json", body)
    }

    private fun recordLog(
        method: String,
        path: String,
        status: Int,
        clientIp: String,
        summary: String,
        startedAt: Long,
        bytesOut: Int
    ) {
        BridgeStateHolder.addLog(
            ApiLogEntry(
                id = UUID.randomUUID().toString().take(8),
                method = method,
                path = path,
                statusCode = status,
                clientIp = clientIp,
                summary = summary,
                latencyMs = (System.currentTimeMillis() - startedAt).coerceAtLeast(1L),
                bytesOut = bytesOut
            )
        )
    }

    private fun addCors(response: Response, originHeader: String?): Response {
        val allowOrigin = if (!originHeader.isNullOrBlank() &&
            (originHeader.startsWith("http://localhost") ||
                originHeader.startsWith("http://127.0.0.1") ||
                originHeader.startsWith("http://192.168.") ||
                originHeader.startsWith("http://10."))
        ) originHeader else "http://localhost"
        response.addHeader("Access-Control-Allow-Origin", allowOrigin)
        response.addHeader("Vary", "Origin")
        response.addHeader("Access-Control-Allow-Methods", "GET, POST, OPTIONS")
        response.addHeader("Access-Control-Allow-Headers", "Content-Type, Authorization, X-Api-Key, X-Transcript, X-Session-Id, X-Auto-Reply")
        return response
    }
}
