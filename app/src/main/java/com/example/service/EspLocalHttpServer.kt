package com.example.service

import android.content.Context
import android.util.Base64
import com.example.ai.GeminiNanoEngine
import com.example.ai.RobotTools
import com.example.ai.SystemPromptBuilder
import com.example.audio.RobotDspProcessor
import com.example.audio.RobotTtsEngine
import com.example.audio.SentenceStreamChunker
import com.example.audio.VoiceActivityDetector
import com.example.data.ApiLogEntry
import com.example.data.NanoModelState
import com.example.data.RobotEmotion
import fi.iki.elonen.NanoHTTPD
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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
 * Real embedded HTTP server (NanoHTTPD) listening on the phone's local Wi-Fi network so an
 * ESP32 board can POST audio/text and receive processed 16kHz robot WAV + display frames.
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

    private val streamExecutor = Executors.newCachedThreadPool()

    override fun stop() {
        streamExecutor.shutdownNow()
        super.stop()
    }

    override fun serve(session: IHTTPSession): Response {
        val startedAt = System.currentTimeMillis()
        val path = session.uri.orEmpty()
        val method = session.method
        val clientIp = session.remoteIpAddress ?: "unknown"

        if (method == Method.OPTIONS) {
            return addCors(newFixedLengthResponse(Response.Status.NO_CONTENT, MIME_PLAINTEXT, ""))
        }

        val response = try {
            when {
                method == Method.GET && path == "/health" -> handleHealth(clientIp, startedAt)
                method == Method.GET && path == "/api/display" -> handleDisplay(clientIp, startedAt)
                method == Method.GET && path.startsWith("/api/audio/") -> {
                    val clipId = path.removePrefix("/api/audio/").trim()
                    handleGetAudio(clipId, clientIp, startedAt)
                }
                method == Method.POST && path == "/api/wake" -> handleWake(session, clientIp, startedAt)
                method == Method.POST && path == "/api/chat" -> handleChat(session, clientIp, startedAt)
                method == Method.POST && path == "/api/chat/stream" -> handleChatStream(session, clientIp, startedAt)
                method == Method.POST && path == "/api/audio" -> handleAudioUpload(session, clientIp, startedAt)
                else -> {
                    val body = buildJsonObject {
                        put("error", "Unknown endpoint")
                        put("endpoints", JsonArray(listOf(
                            JsonPrimitive("GET /health"),
                            JsonPrimitive("GET /api/display"),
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

        return addCors(response)
    }

    private fun handleHealth(clientIp: String, startedAt: Long): Response {
        val state = BridgeStateHolder.serverState.value
        val settings = BridgeStateHolder.latestSettings
        val uptimeSec = if (state.startedAtMs > 0L) (System.currentTimeMillis() - state.startedAtMs) / 1000L else 0L
        val body = buildJsonObject {
            put("status", "ok")
            put("service", "BotBridge")
            put("ip", state.localIp)
            put("port", state.port)
            put("uptime_sec", uptimeSec)
            put("requests", state.requestCount)
            put("nano_status", nanoEngine.statusCodeLabel())
            put("tts_ready", ttsEngine.isReady.value)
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

    private val activeVadSessions = java.util.concurrent.ConcurrentHashMap<String, VoiceActivityDetector>()

    private fun handleWake(session: IHTTPSession, clientIp: String, startedAt: Long): Response {
        val settings = BridgeStateHolder.latestSettings
        val sessionId = UUID.randomUUID().toString().take(8)
        activeVadSessions[sessionId] = VoiceActivityDetector(settings.vadConfig)
        if (activeVadSessions.size > 16) {
            activeVadSessions.keys.firstOrNull()?.let { activeVadSessions.remove(it) }
        }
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
            put("pipeline", "esp32_wake -> phone_vad_asr_llm_tts")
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
        val matchedPreset = if (req.preset != null) {
            settings.allPresets.firstOrNull {
                it.id.equals(req.preset, ignoreCase = true) || it.name.equals(req.preset, ignoreCase = true)
            }
        } else null
        val dsp = matchedPreset?.dsp ?: settings.dspParams
        val basePrompt = matchedPreset?.systemPrompt ?: settings.robotPersona
        val effectivePrompt = SystemPromptBuilder.buildEffectivePrompt(
            basePrompt = basePrompt,
            defaultCity = settings.defaultCity,
            includeTools = settings.toolsEnabled
        )

        var llmMs = 0L
        var usedNano = false
        var toolUsed: String? = null

        val directTool = if (!req.tts_only && settings.toolsEnabled) {
            RobotTools.detectDirectTool(inputText)
        } else null

        val replyText = if (directTool != null) {
            val toolResult = runBlocking {
                RobotTools.execute(appContext, directTool, settings.defaultCity)
            }
            toolUsed = toolResult.toolName
            toolResult.spokenReply
        } else if (!req.tts_only && nanoEngine.state.value is NanoModelState.Available) {
            val l0 = System.currentTimeMillis()
            val generated = runCatching {
                runBlocking {
                    nanoEngine.generateReplyStreaming(inputText, effectivePrompt) {}
                }
            }.getOrNull()
            val modelTool = if (settings.toolsEnabled && generated != null) {
                RobotTools.parseToolLine(generated)
            } else null

            val resolved = if (modelTool != null) {
                val toolResult = runBlocking {
                    RobotTools.execute(appContext, modelTool, settings.defaultCity)
                }
                toolUsed = toolResult.toolName
                toolResult.spokenReply
            } else {
                generated
            }
            llmMs = System.currentTimeMillis() - l0
            if (!resolved.isNullOrBlank()) {
                usedNano = true
                resolved
            } else if (settings.ttsDirectFallback) {
                inputText
            } else {
                val err = """{"error":"Gemini Nano failed to generate a reply"}"""
                recordLog("POST", "/api/chat", 503, clientIp, "Nano failed", startedAt, err.length)
                return newFixedLengthResponse(Response.Status.SERVICE_UNAVAILABLE, "application/json", err)
            }
        } else if (req.tts_only || settings.ttsDirectFallback) {
            inputText
        } else {
            val status = nanoEngine.statusCodeLabel()
            val err = buildJsonObject {
                put("error", "Gemini Nano is $status on this phone")
                put("hint", "Pass \"tts_only\": true to synthesize robot audio directly.")
            }.toString()
            recordLog("POST", "/api/chat", 503, clientIp, "Nano $status", startedAt, err.length)
            return newFixedLengthResponse(Response.Status.SERVICE_UNAVAILABLE, "application/json", err)
        }

        val synth = runBlocking {
            ttsEngine.synthesize(
                text = replyText,
                params = dsp,
                preprocessText = settings.preprocessTtsText
            )
        }
        BridgeStateHolder.cacheAudio(synth.audioId, synth.audio)
        val emotion = RobotEmotion.fromText(replyText)
        val lines = BridgeStateHolder.wrapForDisplay(
            replyText,
            settings.displayStyle.maxCols,
            settings.displayStyle.maxRows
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
            if (req.include_audio_base64) {
                put("audio_base64", Base64.encodeToString(synth.audio.wavBytes, Base64.NO_WRAP))
            }
        }.toString()

        recordLog("POST", "/api/chat", 200, clientIp, "ESP32 reply (${synth.audio.durationMs}ms WAV)", startedAt, payload.length)
        return newFixedLengthResponse(Response.Status.OK, "application/json", payload)
    }

    /**
     * Streams synthesized TTS audio clauses as newline-delimited JSON (NDJSON) over HTTP chunked
     * transfer encoding so an ESP32 can start playing audio before Gemini Nano finishes generating.
     */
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
        val basePrompt = matchedPreset?.systemPrompt ?: settings.robotPersona
        val effectivePrompt = SystemPromptBuilder.buildEffectivePrompt(
            basePrompt = basePrompt,
            defaultCity = settings.defaultCity,
            includeTools = settings.toolsEnabled
        )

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
                val mergedChunks = java.util.Collections.synchronizedList(mutableListOf<com.example.audio.ProcessedRobotAudio>())
                var finalReply = ""
                var usedNano = false
                var toolUsed: String? = null
                var ttfaMs = 0L

                runBlocking {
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

                        val directTool = if (!req.tts_only && settings.toolsEnabled) {
                            RobotTools.detectDirectTool(inputText)
                        } else null

                        try {
                            if (directTool != null) {
                                val res = RobotTools.execute(appContext, directTool, settings.defaultCity)
                                toolUsed = res.toolName
                                finalReply = res.spokenReply
                                SentenceStreamChunker.splitComplete(finalReply).forEach { textChannel.send(it) }
                            } else if (!req.tts_only && nanoEngine.state.value is NanoModelState.Available) {
                                val chunker = SentenceStreamChunker()
                                var streamedAny = false
                                val generated = runCatching {
                                    nanoEngine.generateReplyStreaming(inputText, effectivePrompt) { partial ->
                                        chunker.push(partial).forEach { clause ->
                                            streamedAny = true
                                            textChannel.trySend(clause)
                                        }
                                    }
                                }.getOrNull()
                                val modelTool = if (settings.toolsEnabled && !streamedAny && generated != null) {
                                    RobotTools.parseToolLine(generated)
                                } else null
                                if (modelTool != null) {
                                    val res = RobotTools.execute(appContext, modelTool, settings.defaultCity)
                                    toolUsed = res.toolName
                                    finalReply = res.spokenReply
                                    usedNano = true
                                    SentenceStreamChunker.splitComplete(finalReply).forEach { textChannel.send(it) }
                                } else if (!generated.isNullOrBlank()) {
                                    usedNano = true
                                    finalReply = generated
                                    chunker.flush()?.let { textChannel.send(it) }
                                } else if (settings.ttsDirectFallback) {
                                    finalReply = inputText
                                    SentenceStreamChunker.splitComplete(finalReply).forEach { textChannel.send(it) }
                                } else {
                                    writeEvent(buildJsonObject {
                                        put("event", "error")
                                        put("error", "Gemini Nano failed to generate a reply")
                                    })
                                }
                            } else if (req.tts_only || settings.ttsDirectFallback) {
                                finalReply = inputText
                                SentenceStreamChunker.splitComplete(finalReply).forEach { textChannel.send(it) }
                            } else {
                                writeEvent(buildJsonObject {
                                    put("event", "error")
                                    put("error", "Gemini Nano is ${nanoEngine.statusCodeLabel()}")
                                })
                            }
                        } finally {
                            textChannel.close()
                        }
                        consumer.join()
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
                    put("display_lines", JsonArray(lines.map { JsonPrimitive(it) }))
                    put("emotion", emotion.tag)
                    put("used_gemini_nano", usedNano)
                    put("audio_id", mergedId)
                    put("audio_url", "$baseUrl/api/audio/$mergedId")
                    put("chunks", mergedChunks.size)
                    put("ttfa_ms", ttfaMs)
                    put("total_ms", (System.currentTimeMillis() - startedAt).coerceAtLeast(1L))
                })
                recordLog(
                    "POST",
                    "/api/chat/stream",
                    200,
                    clientIp,
                    "Streamed ${mergedChunks.size} chunk(s), ttfa ${ttfaMs}ms",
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
        val settings = BridgeStateHolder.latestSettings

        // Run real phone-side VAD on the uploaded ESP32 PCM/WAV buffer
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

        if (companionTranscript.isNotEmpty()) {
            val synth = runBlocking {
                ttsEngine.synthesize(
                    text = companionTranscript,
                    params = settings.dspParams,
                    preprocessText = settings.preprocessTtsText
                )
            }
            BridgeStateHolder.cacheAudio(synth.audioId, synth.audio)
            val emotion = RobotEmotion.fromText(companionTranscript)
            BridgeStateHolder.updateDisplayFromText(
                text = companionTranscript,
                emotion = emotion,
                waveform = synth.audio.waveformBars,
                source = "ESP32-MIC"
            )
            val body = buildJsonObject {
                put("received_bytes", audioBytes.size)
                put("rms", rms)
                put("speech_detected", vadReport.speechDetected)
                put("vad_state", vadReport.vadState)
                put("should_stop_streaming", vadReport.shouldStopStreaming)
                put("peak_dbfs", vadReport.peakDbfs)
                put("noise_floor_dbfs", vadReport.noiseFloorDbfs)
                put("threshold_dbfs", vadReport.thresholdDbfs)
                put("speech_duration_ms", vadReport.speechDurationMs)
                put("trailing_silence_ms", vadReport.trailingSilenceMs)
                put("segments", vadSegmentsJson)
                put("transcript", companionTranscript)
                put("spoken_text", synth.spokenText)
                put("audio_id", synth.audioId)
                put("audio_url", "http://${BridgeStateHolder.serverState.value.localIp}:${listeningPort}/api/audio/${synth.audioId}")
                put("emotion", emotion.tag)
            }.toString()
            recordLog("POST", "/api/audio", 200, clientIp, "VAD:${vadReport.vadState} + transcript", startedAt, body.length)
            return newFixedLengthResponse(Response.Status.OK, "application/json", body)
        }

        val body = buildJsonObject {
            put("received_bytes", audioBytes.size)
            put("rms", rms)
            put("clip_id", UUID.randomUUID().toString().take(8))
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
            put("asr_status", "raw_pcm_requires_whisper_or_vosk_model")
            put("note", "Phone VAD analyzed ${vadReport.totalDurationMs}ms (${vadReport.segments.size} segment(s)). Android SpeechRecognizer reads the phone mic; send X-Transcript or plug in an offline Whisper/Vosk model for raw ESP32 I2S ASR.")
        }.toString()
        recordLog("POST", "/api/audio", 200, clientIp, "VAD:${vadReport.vadState} (${vadReport.speechDurationMs}ms speech)", startedAt, body.length)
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

    private fun addCors(response: Response): Response {
        response.addHeader("Access-Control-Allow-Origin", "*")
        response.addHeader("Access-Control-Allow-Methods", "GET, POST, OPTIONS")
        response.addHeader("Access-Control-Allow-Headers", "Content-Type, X-Transcript, X-Session-Id")
        return response
    }
}
