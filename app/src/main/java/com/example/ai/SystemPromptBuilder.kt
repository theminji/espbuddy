package com.example.ai

import com.example.data.AgentMemoryEntry
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Dynamically appends saved long-term memories, live local date/time/timezone,
 * and the structured multi-turn tool-calling protocol to EVERY system prompt
 * (including previously saved custom presets and post-compaction reloads).
 */
object SystemPromptBuilder {

    const val DEFAULT_MAX_MEMORY_CHARS = 1400
    const val DEFAULT_MAX_SUMMARY_CHARS = 700

    private val DATE_TIME_FMT = DateTimeFormatter.ofPattern(
        "EEEE, MMMM d, yyyy 'at' h:mm a z",
        Locale.US
    )

    fun sortedMemories(memories: List<AgentMemoryEntry>): List<AgentMemoryEntry> {
        return memories.sortedWith(
            compareByDescending<AgentMemoryEntry> { it.pinned }
                .thenByDescending { it.priority.coerceIn(1, 10) }
                .thenByDescending { it.updatedAtMs }
        )
    }

    fun memoriesBlock(
        memories: List<AgentMemoryEntry>,
        maxChars: Int = DEFAULT_MAX_MEMORY_CHARS
    ): String {
        if (memories.isEmpty()) return ""
        val sorted = sortedMemories(memories)
        val header = "[Saved Memories — Always Remember]\nUse these persistent facts about the user (P10=critical, P1=minor; pinned memories never truncate):\n"
        val body = StringBuilder()
        var included = 0
        for (entry in sorted) {
            val key = entry.key.trim()
            val value = entry.value.trim()
            if (key.isEmpty() || value.isEmpty()) continue
            val cat = entry.category.trim()
            val prio = entry.priority.coerceIn(1, 10)
            val tags = buildString {
                if (entry.pinned) append("[PIN]")
                append("[P$prio]")
                if (cat.isNotEmpty() && !cat.equals("general", ignoreCase = true)) {
                    append("[$cat]")
                }
            }
            val line = "- $tags $key: $value\n"
            // Never truncate pinned memories; only enforce maxChars on non-pinned entries
            if (!entry.pinned && header.length + body.length + line.length > maxChars && included > 0) {
                break
            }
            body.append(line)
            included++
        }
        if (included == 0) return ""
        val omitted = sorted.size - included
        return buildString {
            append(header)
            append(body)
            if (omitted > 0) {
                append("- (+$omitted lower-priority saved; call list_memories to inspect all)\n")
            }
        }.trimEnd()
    }

    fun rollingSummaryBlock(
        summary: String,
        maxChars: Int = DEFAULT_MAX_SUMMARY_CHARS
    ): String {
        val clean = summary.trim()
        if (clean.isEmpty()) return ""
        val clipped = if (clean.length > maxChars) clean.take(maxChars - 3).trimEnd() + "..." else clean
        return "[Earlier Conversation Summary]\n$clipped"
    }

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
        nativeTools: Boolean = false,
        memories: List<AgentMemoryEntry> = emptyList(),
        rollingSummary: String = ""
    ): String {
        val memBlock = memoriesBlock(memories)
        val summaryBlock = rollingSummaryBlock(rollingSummary)
        return buildString {
            append(basePrompt.trim())
            if (memBlock.isNotBlank()) {
                append("\n\n")
                append(memBlock)
            }
            if (summaryBlock.isNotBlank()) {
                append("\n\n")
                append(summaryBlock)
            }
            append("\n\n")
            append(liveContextBlock(defaultCity))
            if (includeTools) {
                append("\n\n")
                append(if (nativeTools) nativeToolInstructions() else structuredToolInstructions())
            }
        }
    }
}
