package com.example.ai

import android.content.Context
import com.example.data.BotSettings
import com.example.data.ChatTurn
import com.example.data.NanoModelState
import com.example.data.RobotEmotion
import com.example.data.SavedVoicePreset
import com.example.data.ToolCallRecord
import com.example.service.BridgeStateHolder
import com.google.mlkit.genai.common.ExperimentalGenAiApi
import com.google.mlkit.genai.common.FunctionArgValue
import com.google.mlkit.genai.prompt.Content
import com.google.mlkit.genai.prompt.FunctionCallPart
import com.google.mlkit.genai.prompt.FunctionResponsePart
import com.google.mlkit.genai.prompt.TextPart
import com.google.mlkit.genai.prompt.content
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.UUID

data class AgentRunResult(
    val finalReply: String,
    val usedGeminiNano: Boolean,
    val toolCalls: List<ToolCallRecord>,
    val toolMode: String, // "native_fc" | "structured_json" | "none" | "tts_only"
    val llmMs: Long,
    val matchedPreset: SavedVoicePreset?,
    val errorMessage: String? = null
) {
    val lastToolName: String? get() = toolCalls.lastOrNull()?.toolName
}

private data class ParsedToolRequest(
    val name: String,
    val args: JsonObject
)

/**
 * Multi-turn AI Agent orchestrator powering Console UI, HTTP `/api/chat`, HTTP `/api/chat/stream`,
 * and BLE GATT RX prompts.
 *
 * - Uses ML Kit native function calling (`Feature.FUNCTION_CALLING` + `FunctionDeclaration`) when
 *   supported by the device's AICore runtime.
 * - Falls back to a strict structured JSON multi-turn tool-call loop (`{"tool":"...","args":{...}}`)
 *   when Gemini Nano is available without native function calling — NO regex-only tool routing.
 * - Saves every `TOOL_CALL` and `TOOL_RESULT` directly into the shared persisted conversation
 *   (`BridgeStateHolder` + `AgentStore`).
 * - Returns ONLY `finalReply` (clean plain natural text) so the ESP32 only speaks/displays the final answer.
 */
object AgentOrchestrator {

    private const val MAX_TOOL_ITERATIONS = 5
    private const val MAX_CONTEXT_TURNS = 10
    private const val COMPACTION_FIRST_BATCH = 2
    private const val COMPACTION_BATCH_SIZE = 4
    private const val MAX_DROPPED_TRANSCRIPT_CHARS = 1800
    const val MAX_PROMPT_CHARS = 9000
    const val MAX_TOOL_RESULT_CHARS = 900
    const val ESTIMATED_BUDGET_TOKENS = 2600
    private const val STREAM_GATE_MIN_CHARS = 24
    private val json = Json { ignoreUnknownKeys = true }

    fun estimateContextTokens(turns: List<ChatTurn> = BridgeStateHolder.conversationTurns.value): Int {
        val recent = turns.takeLast(MAX_CONTEXT_TURNS)
        val memoryChars = SystemPromptBuilder.memoriesBlock(BridgeStateHolder.agentMemories.value).length
        val summaryChars = SystemPromptBuilder.rollingSummaryBlock(
            BridgeStateHolder.getActiveThreadMeta()?.rollingSummary.orEmpty()
        ).length
        val chars = recent.sumOf { t ->
            t.text.length + (t.toolCall?.argumentsJson?.length ?: 0) + (t.toolCall?.resultJson?.length ?: 0)
        }
        return ((chars + memoryChars + summaryChars + 900) / 4).coerceAtLeast(0)
    }

    /**
     * Uses Gemini Nano to assign a 1-10 importance score for a saved memory so high-priority
     * facts stay inside the prompt budget even as the memory list grows.
     */
    suspend fun scoreMemoryImportance(
        nanoEngine: GeminiNanoEngine,
        key: String,
        value: String,
        category: String = "general"
    ): Int {
        if (nanoEngine.state.value !is NanoModelState.Available) return 5
        val prompt = buildString {
            appendLine("Rate the long-term importance of remembering this user memory on a scale of 1 to 10.")
            appendLine("9-10: identity, name, allergies, safety, medical, core permanent facts.")
            appendLine("6-8: ongoing projects, routines, strong preferences, key relationships, devices.")
            appendLine("3-5: helpful general facts or casual preferences.")
            appendLine("1-2: temporary or minor trivia.")
            appendLine("Memory: [$category] $key: $value")
            append("Reply with ONLY a single integer from 1 to 10.")
        }
        return runCatching {
            val raw = nanoEngine.generateRawPrompt(prompt, temperature = 0.0f, maxTokens = 8)
            Regex("\\b(10|[1-9])\\b").find(raw)?.groupValues?.get(1)?.toIntOrNull()?.coerceIn(1, 10) ?: 5
        }.getOrDefault(5)
    }

    private suspend fun maybeCompactRollingSummary(
        appContext: Context,
        nanoEngine: GeminiNanoEngine
    ): String {
        val meta = BridgeStateHolder.getActiveThreadMeta() ?: return ""
        val all = BridgeStateHolder.conversationTurns.value
        val candidate = if (all.lastOrNull()?.role == ChatTurn.Role.USER) all.dropLast(1) else all
        val overflowCount = (candidate.size - MAX_CONTEXT_TURNS).coerceAtLeast(0)
        if (overflowCount <= 0) return meta.rollingSummary

        val prevCount = if (meta.summarizedUpToTurnCount <= overflowCount) {
            meta.summarizedUpToTurnCount
        } else {
            // Conversation list was trimmed by MAX_CONVERSATION_TURNS cap; keep existing summary without failing
            return meta.rollingSummary
        }

        val threshold = if (meta.rollingSummary.isBlank()) COMPACTION_FIRST_BATCH else COMPACTION_BATCH_SIZE
        val delta = overflowCount - prevCount
        if (delta < threshold) return meta.rollingSummary

        val droppedSlice = candidate.subList(prevCount, overflowCount)
        val transcript = buildString {
            for (turn in droppedSlice) {
                val line = when (turn.role) {
                    ChatTurn.Role.USER -> "User: ${turn.text.take(220)}"
                    ChatTurn.Role.ROBOT -> "Assistant: ${turn.text.take(220)}"
                    ChatTurn.Role.TOOL_CALL -> "Tool(${turn.toolCall?.toolName ?: "tool"})"
                    ChatTurn.Role.TOOL_RESULT -> "Result: ${(turn.toolCall?.summary ?: turn.text).take(140)}"
                    ChatTurn.Role.SYSTEM -> "Note: ${turn.text.take(120)}"
                }
                if (length + line.length + 1 > MAX_DROPPED_TRANSCRIPT_CHARS) break
                appendLine(line)
            }
        }.trim()
        if (transcript.isEmpty()) return meta.rollingSummary

        val summaryPrompt = buildString {
            appendLine("Update this compact rolling summary of an ongoing conversation.")
            appendLine("Keep key decisions, names, ongoing topics, facts learned, and open questions.")
            appendLine("Write 2-4 concise plain-text sentences (under 90 words). No bullet points, no markdown, no JSON.")
            if (meta.rollingSummary.isNotBlank()) {
                appendLine()
                appendLine("[Previous Summary]")
                appendLine(meta.rollingSummary)
            }
            appendLine()
            appendLine("[Newly Archived Turns]")
            appendLine(transcript)
            append("\nUpdated Summary:")
        }

        val generated = runCatching {
            cleanFinalSpokenReply(nanoEngine.generateRawPrompt(summaryPrompt, temperature = 0.2f, maxTokens = 140))
        }.getOrNull().orEmpty()

        return if (generated.isNotBlank()) {
            val clipped = generated.take(SystemPromptBuilder.DEFAULT_MAX_SUMMARY_CHARS)
            BridgeStateHolder.updateThreadRollingSummary(appContext, meta.id, clipped, overflowCount)
            clipped
        } else {
            meta.rollingSummary
        }
    }

    suspend fun run(
        appContext: Context,
        nanoEngine: GeminiNanoEngine,
        settings: BotSettings,
        inputText: String,
        source: String,
        presetQuery: String? = null,
        ttsOnly: Boolean = false,
        saveUserTurn: Boolean = true,
        onToolEvent: (ToolCallRecord) -> Unit = {},
        onFinalStreamChunk: ((String) -> Unit)? = null
    ): AgentRunResult {
        val trimmed = inputText.trim()
        BridgeStateHolder.ensureStoreInitialized(appContext)

        val matchedPreset = if (!presetQuery.isNullOrBlank()) {
            settings.allPresets.firstOrNull {
                it.id.equals(presetQuery, ignoreCase = true) ||
                    it.name.equals(presetQuery, ignoreCase = true)
            }
        } else null

        if (saveUserTurn && trimmed.isNotEmpty()) {
            BridgeStateHolder.appendConversationTurn(
                appContext,
                ChatTurn(
                    id = UUID.randomUUID().toString().take(8),
                    role = ChatTurn.Role.USER,
                    text = trimmed,
                    emotion = RobotEmotion.CURIOUS,
                    source = source
                )
            )
        }

        if (ttsOnly) {
            return AgentRunResult(
                finalReply = trimmed,
                usedGeminiNano = false,
                toolCalls = emptyList(),
                toolMode = "tts_only",
                llmMs = 0L,
                matchedPreset = matchedPreset
            )
        }

        val startedAt = System.currentTimeMillis()
        if (nanoEngine.state.value !is NanoModelState.Available) {
            val rechecked = nanoEngine.state.value
            if (rechecked !is NanoModelState.Available) {
                val elapsed = (System.currentTimeMillis() - startedAt).coerceAtLeast(1L)
                return if (settings.ttsDirectFallback) {
                    AgentRunResult(
                        finalReply = trimmed,
                        usedGeminiNano = false,
                        toolCalls = emptyList(),
                        toolMode = "none",
                        llmMs = elapsed,
                        matchedPreset = matchedPreset
                    )
                } else {
                    AgentRunResult(
                        finalReply = "",
                        usedGeminiNano = false,
                        toolCalls = emptyList(),
                        toolMode = "none",
                        llmMs = elapsed,
                        matchedPreset = matchedPreset,
                        errorMessage = "Gemini Nano is ${nanoEngine.statusCodeLabel()} on this phone"
                    )
                }
            }
        }

        val basePrompt = matchedPreset?.systemPrompt ?: settings.robotPersona
        val useNativeFc = settings.toolsEnabled && nanoEngine.supportsFunctionCalling()
        val rollingSummary = maybeCompactRollingSummary(appContext, nanoEngine)

        return try {
            if (useNativeFc) {
                runNativeFunctionCallingLoop(
                    appContext = appContext,
                    nanoEngine = nanoEngine,
                    settings = settings,
                    basePrompt = basePrompt,
                    rollingSummary = rollingSummary,
                    userText = trimmed,
                    source = source,
                    matchedPreset = matchedPreset,
                    startedAt = startedAt,
                    onToolEvent = onToolEvent,
                    onFinalStreamChunk = onFinalStreamChunk
                )
            } else {
                runStructuredJsonToolLoop(
                    appContext = appContext,
                    nanoEngine = nanoEngine,
                    settings = settings,
                    basePrompt = basePrompt,
                    rollingSummary = rollingSummary,
                    userText = trimmed,
                    source = source,
                    matchedPreset = matchedPreset,
                    startedAt = startedAt,
                    onToolEvent = onToolEvent,
                    onFinalStreamChunk = onFinalStreamChunk
                )
            }
        } catch (t: Throwable) {
            val elapsed = (System.currentTimeMillis() - startedAt).coerceAtLeast(1L)
            AgentRunResult(
                finalReply = if (settings.ttsDirectFallback) trimmed else "",
                usedGeminiNano = false,
                toolCalls = emptyList(),
                toolMode = if (useNativeFc) "native_fc" else "structured_json",
                llmMs = elapsed,
                matchedPreset = matchedPreset,
                errorMessage = if (settings.ttsDirectFallback) null else (t.localizedMessage ?: "Agent error")
            )
        }
    }

    @OptIn(ExperimentalGenAiApi::class)
    private suspend fun runNativeFunctionCallingLoop(
        appContext: Context,
        nanoEngine: GeminiNanoEngine,
        settings: BotSettings,
        basePrompt: String,
        rollingSummary: String,
        userText: String,
        source: String,
        matchedPreset: SavedVoicePreset?,
        startedAt: Long,
        onToolEvent: (ToolCallRecord) -> Unit,
        onFinalStreamChunk: ((String) -> Unit)?
    ): AgentRunResult {
        val initialUserSuffix = "Conversation context:\n${buildCompactHistoryContext(excludeLastUser = true)}\nUser request: $userText"
        fun buildInitialNativePrompt(): String {
            val sys = SystemPromptBuilder.buildEffectivePrompt(
                basePrompt = basePrompt,
                defaultCity = settings.defaultCity,
                includeTools = true,
                nativeTools = true,
                memories = BridgeStateHolder.agentMemories.value,
                rollingSummary = BridgeStateHolder.getActiveThreadMeta()?.rollingSummary ?: rollingSummary
            )
            return "$sys\n\n$initialUserSuffix"
        }
        val declarations = AgentToolRegistry.mlKitDeclarations()
        val history = mutableListOf<Content>()
        history.add(content(Content.Role.USER) {
            addPart(TextPart(buildInitialNativePrompt()))
        })

        val toolRecords = mutableListOf<ToolCallRecord>()
        var finalText = ""

        for (step in 1..MAX_TOOL_ITERATIONS + 1) {
            val activeTools = if (step <= MAX_TOOL_ITERATIONS) declarations else emptyList()
            val response = nanoEngine.generateWithNativeTools(history, activeTools)
            val candidate = response.candidates.firstOrNull()
            val calls = candidate?.functionCalls.orEmpty()

            if (calls.isEmpty() || step > MAX_TOOL_ITERATIONS) {
                finalText = cleanFinalSpokenReply(candidate?.text.orEmpty())
                break
            }

            val responseParts = mutableListOf<FunctionResponsePart>()
            history.add(content(Content.Role.MODEL) {
                for (call in calls) {
                    addPart(FunctionCallPart(call))
                }
            })

            for (call in calls) {
                val argsJson = functionArgsToJsonObject(call.arguments)
                val exec = AgentToolRegistry.execute(
                    context = appContext,
                    toolName = call.name,
                    args = argsJson,
                    defaultCity = settings.defaultCity,
                    nanoStatusLabel = nanoEngine.statusCodeLabel(),
                    nanoEngine = nanoEngine
                )
                val record = ToolCallRecord(
                    id = UUID.randomUUID().toString().take(8),
                    toolName = exec.toolName,
                    argumentsJson = argsJson.toString(),
                    resultJson = exec.resultJson.toString(),
                    summary = exec.summary,
                    success = exec.success,
                    durationMs = exec.durationMs,
                    turnIndex = step
                )
                toolRecords.add(record)
                saveToolTurnsToConversation(appContext, record, source)
                onToolEvent(record)

                val compactResult = summarizeToolResult(exec.toolName, exec.resultJson.toString(), exec.summary)
                val responseMap = mapOf(
                    "status" to if (exec.success) "ok" else "error",
                    "summary" to exec.summary.take(240),
                    "result" to compactResult
                )
                responseParts.add(
                    FunctionResponsePart(
                        id = call.id,
                        name = call.name,
                        response = responseMap
                    )
                )
            }

            val memoriesChanged = toolRecords.any {
                it.toolName == "save_memory" || it.toolName == "delete_memory"
            }
            val didCompact = trimNativeHistory(history)
            if (didCompact || memoriesChanged) {
                // Reload latest saved memories right at the beginning after compaction or memory edits
                history[0] = content(Content.Role.USER) {
                    addPart(TextPart(buildInitialNativePrompt()))
                }
            }

            history.add(content(Content.Role.USER) {
                for (part in responseParts) {
                    addPart(part)
                }
            })
        }

        if (finalText.isBlank() && toolRecords.isNotEmpty()) {
            // Reload memories at the beginning before final synthesis turn
            history[0] = content(Content.Role.USER) {
                addPart(TextPart(buildInitialNativePrompt()))
            }
            history.add(content(Content.Role.USER) {
                addPart(TextPart("Now give a concise plain-text final answer for the user using those tool results."))
            })
            val synth = nanoEngine.generateWithNativeTools(history, emptyList())
            finalText = cleanFinalSpokenReply(synth.candidates.firstOrNull()?.text.orEmpty())
                .ifBlank { toolRecords.last().summary }
        }

        if (finalText.isNotBlank()) {
            onFinalStreamChunk?.invoke(finalText)
        }

        return AgentRunResult(
            finalReply = finalText,
            usedGeminiNano = true,
            toolCalls = toolRecords,
            toolMode = "native_fc",
            llmMs = (System.currentTimeMillis() - startedAt).coerceAtLeast(1L),
            matchedPreset = matchedPreset
        )
    }

    private suspend fun runStructuredJsonToolLoop(
        appContext: Context,
        nanoEngine: GeminiNanoEngine,
        settings: BotSettings,
        basePrompt: String,
        rollingSummary: String,
        userText: String,
        source: String,
        matchedPreset: SavedVoicePreset?,
        startedAt: Long,
        onToolEvent: (ToolCallRecord) -> Unit,
        onFinalStreamChunk: ((String) -> Unit)?
    ): AgentRunResult {
        var activeSummary = BridgeStateHolder.getActiveThreadMeta()?.rollingSummary ?: rollingSummary
        var activeSystemPrompt = SystemPromptBuilder.buildEffectivePrompt(
            basePrompt = basePrompt,
            defaultCity = settings.defaultCity,
            includeTools = settings.toolsEnabled,
            nativeTools = false,
            memories = BridgeStateHolder.agentMemories.value,
            rollingSummary = activeSummary
        )

        val scratchpad = StringBuilder()
        val recentHistory = buildCompactHistoryContext(excludeLastUser = true)
        if (recentHistory.isNotBlank()) {
            scratchpad.appendLine("[Recent Conversation]")
            scratchpad.appendLine(recentHistory)
        }
        scratchpad.appendLine("User: $userText")

        val toolRecords = mutableListOf<ToolCallRecord>()
        var finalText = ""

        if (!settings.toolsEnabled) {
            val prompt = "$activeSystemPrompt\n\n$scratchpad\nAssistant:"
            finalText = if (onFinalStreamChunk != null) {
                nanoEngine.generatePromptStreaming(prompt) { partial ->
                    onFinalStreamChunk(partial)
                }
            } else {
                nanoEngine.generateRawPrompt(prompt, temperature = 0.5f, maxTokens = 256)
            }
            return AgentRunResult(
                finalReply = cleanFinalSpokenReply(finalText),
                usedGeminiNano = true,
                toolCalls = emptyList(),
                toolMode = "none",
                llmMs = (System.currentTimeMillis() - startedAt).coerceAtLeast(1L),
                matchedPreset = matchedPreset
            )
        }

        for (step in 1..MAX_TOOL_ITERATIONS) {
            val didCompact = trimScratchpad(scratchpad, MAX_PROMPT_CHARS - activeSystemPrompt.length - 400)
            if (didCompact) {
                // Reload latest saved memories + rolling summary right at the beginning after compaction
                activeSummary = BridgeStateHolder.getActiveThreadMeta()?.rollingSummary ?: activeSummary
                activeSystemPrompt = SystemPromptBuilder.buildEffectivePrompt(
                    basePrompt = basePrompt,
                    defaultCity = settings.defaultCity,
                    includeTools = settings.toolsEnabled,
                    nativeTools = false,
                    memories = BridgeStateHolder.agentMemories.value,
                    rollingSummary = activeSummary
                )
            }
            val prompt = buildString {
                appendLine(activeSystemPrompt)
                appendLine()
                append(scratchpad)
                append("\nAssistant:")
            }

            // Stream only after buffering enough leading chars to prove the output is NOT a JSON tool call
            val rawOutput = if (onFinalStreamChunk != null) {
                var blockedAsJson = false
                var gateOpen = false
                var lastSent = ""
                nanoEngine.generatePromptStreaming(prompt) { partial ->
                    val lead = partial.trimStart()
                    if (looksLikeToolCallPrefix(lead)) {
                        blockedAsJson = true
                    }
                    if (!blockedAsJson) {
                        if (!gateOpen && (lead.length >= STREAM_GATE_MIN_CHARS ||
                                (lead.length >= 12 && (lead.contains('.') || lead.contains('!') || lead.contains('?'))))
                        ) {
                            gateOpen = true
                        }
                        if (gateOpen && partial != lastSent) {
                            lastSent = partial
                            onFinalStreamChunk(partial)
                        }
                    }
                }
            } else {
                nanoEngine.generateRawPrompt(prompt, temperature = 0.25f, maxTokens = 256)
            }

            val parsedCall = parseStructuredToolCall(rawOutput)
            if (parsedCall == null) {
                finalText = cleanFinalSpokenReply(rawOutput)
                // If reply was shorter than the gate threshold, emit it now in one clean chunk
                if (onFinalStreamChunk != null && finalText.isNotBlank() && finalText.length < STREAM_GATE_MIN_CHARS) {
                    onFinalStreamChunk(finalText)
                }
                break
            }

            val exec = AgentToolRegistry.execute(
                context = appContext,
                toolName = parsedCall.name,
                args = parsedCall.args,
                defaultCity = settings.defaultCity,
                nanoStatusLabel = nanoEngine.statusCodeLabel(),
                nanoEngine = nanoEngine
            )
            val record = ToolCallRecord(
                id = UUID.randomUUID().toString().take(8),
                toolName = exec.toolName,
                argumentsJson = parsedCall.args.toString(),
                resultJson = exec.resultJson.toString(),
                summary = exec.summary,
                success = exec.success,
                durationMs = exec.durationMs,
                turnIndex = step
            )
            toolRecords.add(record)
            saveToolTurnsToConversation(appContext, record, source)
            onToolEvent(record)

            val compactResult = summarizeToolResult(exec.toolName, exec.resultJson.toString(), exec.summary)
            scratchpad.appendLine("""Assistant: {"tool":"${exec.toolName}","args":${parsedCall.args}}""")
            scratchpad.appendLine("""[Tool Result for ${exec.toolName}]: $compactResult""")
            if (exec.toolName == "save_memory" || exec.toolName == "delete_memory") {
                activeSystemPrompt = SystemPromptBuilder.buildEffectivePrompt(
                    basePrompt = basePrompt,
                    defaultCity = settings.defaultCity,
                    includeTools = settings.toolsEnabled,
                    nativeTools = false,
                    memories = BridgeStateHolder.agentMemories.value,
                    rollingSummary = activeSummary
                )
            }
        }

        // If the loop exhausted max tool iterations without plain text, run one final synthesis pass
        if (finalText.isBlank()) {
            val memBlock = SystemPromptBuilder.memoriesBlock(BridgeStateHolder.agentMemories.value)
            val summaryBlock = SystemPromptBuilder.rollingSummaryBlock(activeSummary)
            val synthesisPrompt = buildString {
                appendLine(basePrompt.trim())
                if (memBlock.isNotBlank()) {
                    appendLine()
                    appendLine(memBlock)
                }
                if (summaryBlock.isNotBlank()) {
                    appendLine()
                    appendLine(summaryBlock)
                }
                appendLine()
                appendLine(SystemPromptBuilder.liveContextBlock(settings.defaultCity))
                appendLine()
                append(scratchpad)
                appendLine()
                appendLine("Write ONLY a concise plain-text final answer using the tool results above. No JSON, no markdown, no tool names.")
                append("Assistant:")
            }
            val synth = if (onFinalStreamChunk != null) {
                nanoEngine.generatePromptStreaming(synthesisPrompt) { partial ->
                    onFinalStreamChunk(partial)
                }
            } else {
                nanoEngine.generateRawPrompt(synthesisPrompt, temperature = 0.45f, maxTokens = 180)
            }
            finalText = cleanFinalSpokenReply(synth).ifBlank {
                toolRecords.lastOrNull()?.summary.orEmpty()
            }
        }

        return AgentRunResult(
            finalReply = finalText,
            usedGeminiNano = true,
            toolCalls = toolRecords,
            toolMode = "structured_json",
            llmMs = (System.currentTimeMillis() - startedAt).coerceAtLeast(1L),
            matchedPreset = matchedPreset
        )
    }

    private fun saveToolTurnsToConversation(
        context: Context,
        record: ToolCallRecord,
        source: String
    ) {
        BridgeStateHolder.appendConversationTurn(
            context,
            ChatTurn(
                id = "tc_${record.id}",
                role = ChatTurn.Role.TOOL_CALL,
                text = "${record.toolName}(${record.argumentsJson})",
                emotion = RobotEmotion.THINKING,
                source = source,
                toolCall = record
            )
        )
        BridgeStateHolder.appendConversationTurn(
            context,
            ChatTurn(
                id = "tr_${record.id}",
                role = ChatTurn.Role.TOOL_RESULT,
                text = record.summary.ifBlank { record.resultJson.take(180) },
                emotion = if (record.success) RobotEmotion.CURIOUS else RobotEmotion.ERROR,
                source = source,
                toolCall = record
            )
        )
    }

    private fun buildCompactHistoryContext(excludeLastUser: Boolean): String {
        val all = BridgeStateHolder.conversationTurns.value
        val candidate = if (excludeLastUser && all.lastOrNull()?.role == ChatTurn.Role.USER) {
            all.dropLast(1)
        } else {
            all
        }
        val wasCompacted = candidate.size > MAX_CONTEXT_TURNS
        val slice = candidate.takeLast(MAX_CONTEXT_TURNS)

        val formatted = slice.joinToString("\n") { turn ->
            when (turn.role) {
                ChatTurn.Role.USER -> "User: ${turn.text.take(260)}"
                ChatTurn.Role.ROBOT -> "Assistant: ${turn.text.take(260)}"
                ChatTurn.Role.TOOL_CALL -> {
                    val tc = turn.toolCall
                    if (tc != null) """Assistant: {"tool":"${tc.toolName}","args":${tc.argumentsJson.take(160)}}"""
                    else "Assistant: ${turn.text.take(200)}"
                }
                ChatTurn.Role.TOOL_RESULT -> {
                    val tc = turn.toolCall
                    if (tc != null) "[Tool Result for ${tc.toolName}]: ${summarizeToolResult(tc.toolName, tc.resultJson, tc.summary).take(320)}"
                    else "[Tool Result]: ${turn.text.take(260)}"
                }
                ChatTurn.Role.SYSTEM -> "System: ${turn.text.take(180)}"
            }
        }
        return if (wasCompacted && (BridgeStateHolder.agentMemories.value.isNotEmpty() || BridgeStateHolder.getActiveThreadMeta()?.rollingSummary?.isNotBlank() == true)) {
            "[Earlier turns compacted into summary; saved memories & rolling summary loaded above]\n$formatted"
        } else {
            formatted
        }
    }

    private fun looksLikeToolCallPrefix(lead: String): Boolean {
        if (lead.isEmpty()) return false
        if (lead.startsWith("{") || lead.startsWith("```") || (lead.length < 3 && "```".startsWith(lead))) {
            return true
        }
        val lower = lead.lowercase()
        return lower.contains("\"tool\"") || lower.contains("\"tool_call\"") || lower.contains("\"function\"")
    }

    private fun summarizeToolResult(toolName: String, rawJson: String, summary: String): String {
        val trimmed = rawJson.trim()
        if (trimmed.length <= MAX_TOOL_RESULT_CHARS) return trimmed
        // Prefer concise summary + clipped payload for large web/fetch tool outputs
        val snippet = trimmed.replace(Regex("\\s+"), " ").take(MAX_TOOL_RESULT_CHARS - 80)
        return if (summary.isNotBlank()) {
            "$summary | data: $snippet... [truncated]"
        } else {
            "$snippet... [truncated ${trimmed.length - snippet.length} chars of $toolName]"
        }
    }

    private fun trimScratchpad(scratchpad: StringBuilder, maxChars: Int): Boolean {
        val safeMax = maxChars.coerceAtLeast(1800)
        if (scratchpad.length <= safeMax) return false
        val full = scratchpad.toString()
        val lines = full.lines()
        // Always keep the latest user line + most recent tool interactions within budget
        val userIdx = lines.indexOfLast { it.startsWith("User: ") }
        val userLine = if (userIdx >= 0) lines[userIdx] else ""
        val tail = mutableListOf<String>()
        var used = userLine.length + 72
        for (i in lines.lastIndex downTo 0) {
            if (i == userIdx) continue
            val line = lines[i]
            if (used + line.length + 1 > safeMax) break
            tail.add(0, line)
            used += line.length + 1
        }
        scratchpad.clear()
        scratchpad.appendLine("[Older context compacted; saved memories reloaded at start]")
        if (userLine.isNotBlank()) scratchpad.appendLine(userLine)
        for (line in tail) scratchpad.appendLine(line)
        return true
    }

    @OptIn(ExperimentalGenAiApi::class)
    private fun trimNativeHistory(history: MutableList<Content>, maxEntries: Int = 9): Boolean {
        // Keep initial system+user entry (index 0) and most recent tool exchanges
        var removed = false
        while (history.size > maxEntries) {
            history.removeAt(1)
            removed = true
        }
        return removed
    }

    private fun parseStructuredToolCall(raw: String): ParsedToolRequest? {
        val candidateJson = extractJsonObject(raw) ?: return null
        val obj = runCatching { json.parseToJsonElement(candidateJson).jsonObject }.getOrNull() ?: return null

        // Support {"tool":"...","args":{...}} or {"name":"...","arguments":{...}} or {"tool_call":{"name":"...","args":{...}}}
        val inner = (obj["tool_call"] as? JsonObject) ?: obj
        val name = inner["tool"]?.jsonPrimitive?.contentOrNull
            ?: inner["name"]?.jsonPrimitive?.contentOrNull
            ?: inner["function"]?.jsonPrimitive?.contentOrNull
            ?: return null

        val argsElement = inner["args"] ?: inner["arguments"] ?: inner["parameters"]
        val argsObj = when (argsElement) {
            is JsonObject -> argsElement
            is JsonPrimitive -> runCatching { json.parseToJsonElement(argsElement.content).jsonObject }.getOrDefault(JsonObject(emptyMap()))
            else -> JsonObject(emptyMap())
        }
        return ParsedToolRequest(name = name.trim(), args = argsObj)
    }

    private fun extractJsonObject(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val unfenced = trimmed
            .removePrefix("```json")
            .removePrefix("```JSON")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        if (unfenced.startsWith("{") && unfenced.endsWith("}")) return unfenced
        val firstBrace = unfenced.indexOf('{')
        val lastBrace = unfenced.lastIndexOf('}')
        if (firstBrace >= 0 && lastBrace > firstBrace) {
            val maybe = unfenced.substring(firstBrace, lastBrace + 1)
            if (maybe.contains("\"tool\"") || maybe.contains("\"tool_call\"") || maybe.contains("\"function\"") || maybe.contains("\"name\"")) {
                return maybe
            }
        }
        return null
    }

    private fun cleanFinalSpokenReply(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        // Strip accidental markdown code fences or bold markers before speaking
        return trimmed
            .replace(Regex("```[a-zA-Z]*\\s*"), "")
            .replace("```", "")
            .replace(Regex("\\*\\*([^*]+)\\*\\*"), "$1")
            .replace(Regex("\\*([^*]+)\\*"), "$1")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun functionArgsToJsonObject(args: Map<String, FunctionArgValue>): JsonObject {
        return buildJsonObject {
            args.forEach { (k, v) ->
                put(k, argValueToJsonElement(v))
            }
        }
    }

    private fun argValueToJsonElement(value: FunctionArgValue): JsonElement = when (value) {
        is FunctionArgValue.StringValue -> JsonPrimitive(value.value)
        is FunctionArgValue.IntValue -> JsonPrimitive(value.value)
        is FunctionArgValue.DoubleValue -> JsonPrimitive(value.value)
        is FunctionArgValue.BoolValue -> JsonPrimitive(value.value)
        is FunctionArgValue.ListValue -> buildJsonArray { value.values.forEach { add(argValueToJsonElement(it)) } }
        is FunctionArgValue.MapValue -> buildJsonObject { value.map.forEach { (mk, mv) -> put(mk, argValueToJsonElement(mv)) } }
        else -> JsonNull
    }
}
