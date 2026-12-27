package com.example.ai

import android.content.Context
import com.example.data.BotSettings
import com.example.data.SavedVoicePreset
import com.example.data.ToolCallRecord

data class ChatTextResult(
    val replyText: String,
    val usedGeminiNano: Boolean,
    val toolUsed: String?,
    val toolCalls: List<ToolCallRecord> = emptyList(),
    val toolMode: String = "none",
    val llmMs: Long,
    val matchedPreset: SavedVoicePreset?,
    val errorMessage: String? = null
)

/**
 * Shared text generation pipeline used by HTTP `POST /api/chat` and the BLE GATT transport.
 * Delegates to [AgentOrchestrator] for true multi-turn tool calling, saves all tool calls in
 * the conversation history, and returns ONLY the final user-facing reply to the ESP32.
 */
object ChatPipeline {

    suspend fun runChatText(
        appContext: Context,
        nanoEngine: GeminiNanoEngine,
        settings: BotSettings,
        inputText: String,
        presetQuery: String? = null,
        ttsOnly: Boolean = false,
        source: String = "ESP32"
    ): ChatTextResult {
        val result = AgentOrchestrator.run(
            appContext = appContext,
            nanoEngine = nanoEngine,
            settings = settings,
            inputText = inputText,
            source = source,
            presetQuery = presetQuery,
            ttsOnly = ttsOnly,
            saveUserTurn = true
        )
        return ChatTextResult(
            replyText = result.finalReply,
            usedGeminiNano = result.usedGeminiNano,
            toolUsed = result.lastToolName,
            toolCalls = result.toolCalls,
            toolMode = result.toolMode,
            llmMs = result.llmMs,
            matchedPreset = result.matchedPreset,
            errorMessage = result.errorMessage
        )
    }
}
