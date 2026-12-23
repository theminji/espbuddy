package com.example.ai

import android.content.Context
import com.example.data.BotSettings
import com.example.data.NanoModelState
import com.example.data.SavedVoicePreset

data class ChatTextResult(
    val replyText: String,
    val usedGeminiNano: Boolean,
    val toolUsed: String?,
    val llmMs: Long,
    val matchedPreset: SavedVoicePreset?,
    val errorMessage: String? = null
)

/**
 * Shared text generation pipeline used by both HTTP `POST /api/chat` and the BLE GATT transport.
 * Runs pure tool routing + Gemini Nano inference with zero audio/TTS generation so text-only
 * transports (like the ESP32-C3 BLE test protocol) stay fast and responsive.
 */
object ChatPipeline {

    suspend fun runChatText(
        appContext: Context,
        nanoEngine: GeminiNanoEngine,
        settings: BotSettings,
        inputText: String,
        presetQuery: String? = null,
        ttsOnly: Boolean = false
    ): ChatTextResult {
        val trimmed = inputText.trim()
        val matchedPreset = if (!presetQuery.isNullOrBlank()) {
            settings.allPresets.firstOrNull {
                it.id.equals(presetQuery, ignoreCase = true) ||
                    it.name.equals(presetQuery, ignoreCase = true)
            }
        } else null

        val basePrompt = matchedPreset?.systemPrompt ?: settings.robotPersona
        val effectivePrompt = SystemPromptBuilder.buildEffectivePrompt(
            basePrompt = basePrompt,
            defaultCity = settings.defaultCity,
            includeTools = settings.toolsEnabled
        )

        var llmMs = 0L
        var usedNano = false
        var toolUsed: String? = null

        val directTool = if (!ttsOnly && settings.toolsEnabled) {
            RobotTools.detectDirectTool(trimmed)
        } else null

        if (directTool != null) {
            val t0 = System.currentTimeMillis()
            val toolResult = RobotTools.execute(appContext, directTool, settings.defaultCity)
            llmMs = System.currentTimeMillis() - t0
            toolUsed = toolResult.toolName
            return ChatTextResult(
                replyText = toolResult.spokenReply,
                usedGeminiNano = false,
                toolUsed = toolUsed,
                llmMs = llmMs,
                matchedPreset = matchedPreset
            )
        }

        if (!ttsOnly && nanoEngine.state.value is NanoModelState.Available) {
            val l0 = System.currentTimeMillis()
            val generated = runCatching {
                nanoEngine.generateReplyStreaming(trimmed, effectivePrompt) {}
            }.getOrNull()
            val modelTool = if (settings.toolsEnabled && generated != null) {
                RobotTools.parseToolLine(generated)
            } else null

            val resolved = if (modelTool != null) {
                val toolResult = RobotTools.execute(appContext, modelTool, settings.defaultCity)
                toolUsed = toolResult.toolName
                toolResult.spokenReply
            } else {
                generated
            }
            llmMs = System.currentTimeMillis() - l0

            if (!resolved.isNullOrBlank()) {
                usedNano = true
                return ChatTextResult(
                    replyText = resolved,
                    usedGeminiNano = usedNano,
                    toolUsed = toolUsed,
                    llmMs = llmMs,
                    matchedPreset = matchedPreset
                )
            }

            return if (settings.ttsDirectFallback) {
                ChatTextResult(
                    replyText = trimmed,
                    usedGeminiNano = false,
                    toolUsed = null,
                    llmMs = llmMs,
                    matchedPreset = matchedPreset
                )
            } else {
                ChatTextResult(
                    replyText = "",
                    usedGeminiNano = false,
                    toolUsed = null,
                    llmMs = llmMs,
                    matchedPreset = matchedPreset,
                    errorMessage = "Gemini Nano failed to generate a reply"
                )
            }
        }

        if (ttsOnly || settings.ttsDirectFallback) {
            return ChatTextResult(
                replyText = trimmed,
                usedGeminiNano = false,
                toolUsed = null,
                llmMs = llmMs,
                matchedPreset = matchedPreset
            )
        }

        return ChatTextResult(
            replyText = "",
            usedGeminiNano = false,
            toolUsed = null,
            llmMs = llmMs,
            matchedPreset = matchedPreset,
            errorMessage = "Gemini Nano is ${nanoEngine.statusCodeLabel()} on this phone"
        )
    }
}
