package com.example.ai

import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Dynamically appends live local date, time, timezone, and a compact tool-calling guide
 * to EVERY system prompt (including previously saved custom presets).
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

    fun compactToolInstructions(): String = """
        [Tools]
        If you need live info, reply ONLY with one line:
        TOOL: weather <city>
        TOOL: time
        TOOL: battery
        TOOL: calc <expression>
        TOOL: coin
        TOOL: dice <sides>
        TOOL: timer <seconds> <label>
    """.trimIndent()

    fun buildEffectivePrompt(
        basePrompt: String,
        defaultCity: String = "",
        includeTools: Boolean = true
    ): String {
        return buildString {
            append(basePrompt.trim())
            append("\n\n")
            append(liveContextBlock(defaultCity))
            if (includeTools) {
                append("\n\n")
                append(compactToolInstructions())
            }
        }
    }
}
