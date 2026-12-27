package com.example.ai

import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Dynamically appends live local date, time, timezone, and the structured multi-turn tool-calling
 * protocol to EVERY system prompt (including previously saved custom presets).
 */
object SystemPromptBuilder {

    private val DATE_TIME_FMT = DateTimeFormatter.ofPattern(
        "EEEE, MMMM d, yyyy 'at' h:mm a z",
        Locale.US
    )

    fun liveContextBlock(defaultCity: String = ""): String {
        val nowText = ZonedDateTime.now().format(DATE_TIME_FMT)
        return buildString {
            append("[Runtime context]\n")
            append("Current local date and time: ")
            append(nowText)
            append(".")
            if (defaultCity.isNotBlank()) {
                append(" Default weather city: ")
                append(defaultCity.trim())
                append(".")
            }
        }
    }

    fun structuredToolInstructions(): String = buildString {
        appendLine("[Agent Tools]")
        appendLine("You can call tools in multiple steps before giving your final spoken reply.")
        appendLine("To call a tool, respond ONLY with one JSON object:")
        appendLine("""{"tool":"tool_name","args":{"param":"value"}}""")
        appendLine("You will receive a [Tool Result] JSON message and may call another tool or write your final plain-text answer.")
        appendLine("When ready to answer the user, respond in plain natural text ONLY (no JSON, no tool names, no markdown).")
        appendLine("Available tools:")
        append(AgentToolRegistry.compactCatalogPrompt())
    }

    fun nativeToolInstructions(): String = buildString {
        appendLine("[Agent Instructions]")
        appendLine("Use the provided function tools whenever you need live web data, weather, time, device status, calculations, memories, tasks, or device actions.")
        appendLine("You may call tools sequentially across multiple turns until you have enough information.")
        appendLine("Your final response will be spoken aloud and shown on a small ESP32 screen, so reply concisely in plain natural text without JSON or markdown.")
    }

    fun buildEffectivePrompt(
        basePrompt: String,
        defaultCity: String = "",
        includeTools: Boolean = true,
        nativeTools: Boolean = false
    ): String {
        return buildString {
            append(basePrompt.trim())
            append("\n\n")
            append(liveContextBlock(defaultCity))
            if (includeTools) {
                append("\n\n")
                append(if (nativeTools) nativeToolInstructions() else structuredToolInstructions())
            }
        }
    }
}
