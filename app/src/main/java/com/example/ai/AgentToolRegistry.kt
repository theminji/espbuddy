package com.example.ai

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.BatteryManager
import com.example.data.AgentMemoryEntry
import com.example.data.AgentTask
import com.example.data.ChatTurn
import com.example.service.BridgeStateHolder
import com.google.mlkit.genai.schema.tools.FunctionDeclaration
import com.google.mlkit.genai.schema.tools.FunctionSchema
import com.google.mlkit.genai.schema.tools.FunctionType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.net.URLEncoder
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt
import kotlin.random.Random

data class AgentToolParam(
    val name: String,
    val type: String, // "string" | "number" | "integer" | "boolean"
    val description: String,
    val required: Boolean = false
)

data class AgentToolSpec(
    val name: String,
    val category: String,
    val description: String,
    val params: List<AgentToolParam> = emptyList()
) {
    fun toFunctionDeclaration(): FunctionDeclaration {
        val props = params.associate { p ->
            val ft = when (p.type) {
                "integer" -> FunctionType.INTEGER
                "number" -> FunctionType.NUMBER
                "boolean" -> FunctionType.BOOLEAN
                else -> FunctionType.STRING
            }
            p.name to FunctionSchema(type = ft, description = p.description)
        }
        val req = params.filter { it.required }.map { it.name }
        return FunctionDeclaration(
            name = name,
            description = description,
            parameters = FunctionSchema(
                type = FunctionType.OBJECT,
                properties = props,
                required = req
            )
        )
    }

    fun compactSignature(): String {
        val argsText = params.joinToString(",") { p ->
            val opt = if (p.required) "" else "?"
            "${p.name}$opt:${p.type}"
        }
        return "$name($argsText): $description"
    }
}

data class AgentToolExecutionResult(
    val toolName: String,
    val resultJson: JsonObject,
    val summary: String,
    val success: Boolean,
    val durationMs: Long,
    val timerSeconds: Int? = null,
    val timerLabel: String? = null
)

/**
 * Typed registry of all agent tools available to BotBridge via ML Kit native function calling
 * and structured multi-turn JSON tool calls. Zero regex routing, zero mock outputs.
 */
object AgentToolRegistry {

    private val json = Json { ignoreUnknownKeys = true }

    val specs: List<AgentToolSpec> = listOf(
        // Web & Knowledge
        AgentToolSpec(
            name = "web_search",
            category = "Web",
            description = "Search the web for live facts, news, docs, or answers using DuckDuckGo and Wikipedia.",
            params = listOf(
                AgentToolParam("query", "string", "Search query keywords", required = true),
                AgentToolParam("max_results", "integer", "Max results (1-8, default 5)")
            )
        ),
        AgentToolSpec(
            name = "fetch_webpage",
            category = "Web",
            description = "Read plain text from a public https:// webpage URL (blocks private/local hosts).",
            params = listOf(
                AgentToolParam("url", "string", "Public https:// URL to fetch", required = true),
                AgentToolParam("max_chars", "integer", "Max text characters (200-4000, default 2200)")
            )
        ),
        AgentToolSpec(
            name = "wikipedia_summary",
            category = "Web",
            description = "Fetch a concise Wikipedia summary for a topic, person, place, or concept.",
            params = listOf(
                AgentToolParam("topic", "string", "Wikipedia article title or topic", required = true)
            )
        ),
        // Live Info & Context
        AgentToolSpec(
            name = "get_weather",
            category = "Info",
            description = "Get live weather conditions, wind, humidity, and today's high/low via Open-Meteo.",
            params = listOf(
                AgentToolParam("city", "string", "City name; omit to use the default city")
            )
        ),
        AgentToolSpec(
            name = "get_current_time",
            category = "Info",
            description = "Get the current local date, time, day of week, ISO timestamp, and timezone."
        ),
        AgentToolSpec(
            name = "get_device_status",
            category = "Device",
            description = "Get phone battery %, charging state, Wi-Fi IP, HTTP server status, BLE status, and Gemini Nano status."
        ),
        AgentToolSpec(
            name = "get_esp_status",
            category = "Device",
            description = "Get ESP32 bridge connection info (HTTP & BLE), display dimensions, and last OLED lines."
        ),
        // Math & Utilities
        AgentToolSpec(
            name = "calculate",
            category = "Utility",
            description = "Evaluate an arithmetic expression supporting +, -, *, /, ^, and parentheses.",
            params = listOf(
                AgentToolParam("expression", "string", "Math expression like (12+8)*3.5", required = true)
            )
        ),
        AgentToolSpec(
            name = "convert_units",
            category = "Utility",
            description = "Convert between temperature (c,f,k), length (mm,cm,m,km,in,ft,yd,mi), weight (mg,g,kg,oz,lb), volume (ml,l,cup,floz,gal), speed (mps,kph,mph), data (b,kb,mb,gb,tb), and time (s,min,hr,day).",
            params = listOf(
                AgentToolParam("value", "number", "Numeric value to convert", required = true),
                AgentToolParam("from_unit", "string", "Source unit symbol", required = true),
                AgentToolParam("to_unit", "string", "Target unit symbol", required = true)
            )
        ),
        AgentToolSpec(
            name = "flip_coin",
            category = "Utility",
            description = "Flip a fair coin returning heads or tails."
        ),
        AgentToolSpec(
            name = "roll_dice",
            category = "Utility",
            description = "Roll one or more polyhedral dice and return each roll and the total.",
            params = listOf(
                AgentToolParam("sides", "integer", "Number of sides (2-1000, default 6)"),
                AgentToolParam("count", "integer", "Number of dice (1-10, default 1)")
            )
        ),
        // Persistent Memory
        AgentToolSpec(
            name = "save_memory",
            category = "Memory",
            description = "Save or update a persistent note or fact remembered across chats.",
            params = listOf(
                AgentToolParam("key", "string", "Short identifier for this memory", required = true),
                AgentToolParam("value", "string", "Information to remember", required = true),
                AgentToolParam("category", "string", "Optional tag like preference, fact, or project"),
                AgentToolParam("priority", "integer", "Importance score 1-10 (10=critical identity/safety, 5=normal, 1=trivial)"),
                AgentToolParam("pinned", "boolean", "True to pin so this memory is never truncated")
            )
        ),
        AgentToolSpec(
            name = "recall_memory",
            category = "Memory",
            description = "Search saved long-term memories by keyword.",
            params = listOf(
                AgentToolParam("query", "string", "Keyword to search in saved memories", required = true)
            )
        ),
        AgentToolSpec(
            name = "list_memories",
            category = "Memory",
            description = "List all saved long-term memories."
        ),
        AgentToolSpec(
            name = "delete_memory",
            category = "Memory",
            description = "Delete a saved long-term memory by its key.",
            params = listOf(
                AgentToolParam("key", "string", "Memory key to remove", required = true)
            )
        ),
        // Tasks & Reminders
        AgentToolSpec(
            name = "add_task",
            category = "Tasks",
            description = "Add a persistent task or reminder item.",
            params = listOf(
                AgentToolParam("title", "string", "Short task description", required = true),
                AgentToolParam("due", "string", "Optional due date/time text")
            )
        ),
        AgentToolSpec(
            name = "list_tasks",
            category = "Tasks",
            description = "List saved tasks/reminders.",
            params = listOf(
                AgentToolParam("include_done", "boolean", "Include completed tasks (default false)")
            )
        ),
        AgentToolSpec(
            name = "complete_task",
            category = "Tasks",
            description = "Mark a task completed by ID or matching title.",
            params = listOf(
                AgentToolParam("id_or_title", "string", "Task ID or substring of title", required = true)
            )
        ),
        AgentToolSpec(
            name = "delete_task",
            category = "Tasks",
            description = "Delete a task by ID or matching title.",
            params = listOf(
                AgentToolParam("id_or_title", "string", "Task ID or substring of title", required = true)
            )
        ),
        // Timers & Device Actions
        AgentToolSpec(
            name = "set_timer",
            category = "Action",
            description = "Start a concurrent background countdown timer on the phone (supports multiple timers at once).",
            params = listOf(
                AgentToolParam("seconds", "integer", "Countdown duration in seconds (1-86400)", required = true),
                AgentToolParam("label", "string", "Short label for the timer")
            )
        ),
        AgentToolSpec(
            name = "open_url",
            category = "Action",
            description = "Open a public https:// URL in the phone's browser.",
            params = listOf(
                AgentToolParam("url", "string", "Public https:// URL to open", required = true)
            )
        ),
        AgentToolSpec(
            name = "set_clipboard",
            category = "Action",
            description = "Copy text to the phone clipboard.",
            params = listOf(
                AgentToolParam("text", "string", "Text to copy", required = true)
            )
        ),
        AgentToolSpec(
            name = "search_conversation",
            category = "Memory",
            description = "Search the current saved conversation history including previous tool calls and results.",
            params = listOf(
                AgentToolParam("query", "string", "Keyword to search in conversation", required = true)
            )
        )
    )

    private val specMap = specs.associateBy { it.name.lowercase(Locale.US) }

    fun findSpec(name: String): AgentToolSpec? = specMap[name.trim().lowercase(Locale.US)]

    fun mlKitDeclarations(): List<FunctionDeclaration> = specs.map { it.toFunctionDeclaration() }

    fun compactCatalogPrompt(): String = specs.joinToString("\n") { "- ${it.compactSignature()}" }

    suspend fun execute(
        context: Context,
        toolName: String,
        args: JsonObject,
        defaultCity: String,
        nanoStatusLabel: String = "UNKNOWN",
        nanoEngine: GeminiNanoEngine? = null
    ): AgentToolExecutionResult = withContext(Dispatchers.IO) {
        val startedAt = System.currentTimeMillis()
        val key = toolName.trim().lowercase(Locale.US)

        if (findSpec(key) == null) {
            val available = specs.joinToString(", ") { it.name }
            return@withContext AgentToolExecutionResult(
                toolName = toolName,
                resultJson = buildJsonObject {
                    put("error", "Unknown tool '$toolName'.")
                    put("available_tools", available)
                },
                summary = "Unknown tool: $toolName",
                success = false,
                durationMs = (System.currentTimeMillis() - startedAt).coerceAtLeast(1L)
            )
        }

        fun strArg(vararg names: String): String? =
            names.firstNotNullOfOrNull { args[it]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf(String::isNotEmpty) }

        fun intArg(vararg names: String): Int? =
            names.firstNotNullOfOrNull { args[it]?.jsonPrimitive?.intOrNull ?: args[it]?.jsonPrimitive?.contentOrNull?.toIntOrNull() }

        fun doubleArg(vararg names: String): Double? =
            names.firstNotNullOfOrNull { args[it]?.jsonPrimitive?.doubleOrNull ?: args[it]?.jsonPrimitive?.contentOrNull?.toDoubleOrNull() }

        fun boolArg(vararg names: String): Boolean? =
            names.firstNotNullOfOrNull { args[it]?.jsonPrimitive?.booleanOrNull ?: args[it]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull() }

        var timerSecs: Int? = null
        var timerLbl: String? = null
        var ok = true

        val (resultObj, summaryText) = try {
            when (key) {
                "web_search" -> {
                    val q = strArg("query", "q") ?: error("Missing required argument 'query'")
                    val maxRes = intArg("max_results", "limit") ?: 5
                    WebTools.webSearch(q, maxRes)
                }

                "fetch_webpage" -> {
                    val url = strArg("url") ?: error("Missing required argument 'url'")
                    val maxChars = intArg("max_chars") ?: 2200
                    WebTools.fetchWebpage(url, maxChars)
                }

                "wikipedia_summary" -> {
                    val topic = strArg("topic", "query", "title") ?: error("Missing required argument 'topic'")
                    WebTools.wikipediaSummary(topic)
                }

                "get_weather" -> {
                    val city = strArg("city", "location") ?: defaultCity.ifBlank { "Seattle" }
                    fetchOpenMeteoWeather(city)
                }

                "get_current_time" -> {
                    val now = ZonedDateTime.now()
                    val fmt = DateTimeFormatter.ofPattern("EEEE, MMMM d, yyyy 'at' h:mm a z", Locale.US)
                    val obj = buildJsonObject {
                        put("formatted", now.format(fmt))
                        put("iso", now.toOffsetDateTime().toString())
                        put("timezone", now.zone.id)
                        put("day_of_week", now.dayOfWeek.name.lowercase(Locale.US).replaceFirstChar { it.uppercase() })
                    }
                    obj to now.format(fmt)
                }

                "get_device_status" -> {
                    val bm = context.getSystemService(BatteryManager::class.java)
                    val pct = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
                    val charging = bm?.isCharging == true
                    val srv = BridgeStateHolder.serverState.value
                    val ble = BridgeStateHolder.bleState.value
                    val obj = buildJsonObject {
                        put("battery_percent", pct)
                        put("charging", charging)
                        put("local_ip", srv.localIp)
                        put("http_running", srv.isRunning)
                        put("http_port", srv.port)
                        put("ble_state", ble.connectionState.label)
                        put("ble_device", ble.targetDeviceName ?: "")
                        put("nano_status", nanoStatusLabel)
                        put("active_preset", srv.activePresetLabel)
                    }
                    obj to "Battery $pct%${if (charging) " charging" else ""}, HTTP ${if (srv.isRunning) "ON :${srv.port}" else "OFF"}, BLE ${ble.connectionState.label}"
                }

                "get_esp_status" -> {
                    val srv = BridgeStateHolder.serverState.value
                    val ble = BridgeStateHolder.bleState.value
                    val frame = BridgeStateHolder.displayFrame.value
                    val style = BridgeStateHolder.latestSettings.displayStyle
                    val obj = buildJsonObject {
                        put("http_running", srv.isRunning)
                        put("http_url", "http://${srv.localIp}:${srv.port}")
                        put("http_requests", srv.requestCount)
                        put("ble_connected", ble.isConnected)
                        put("ble_state", ble.connectionState.label)
                        put("ble_device", ble.targetDeviceName ?: "")
                        put("display_style", style.label)
                        put("display_cols", style.maxCols)
                        put("display_rows", style.maxRows)
                        put("last_lines", buildJsonArray { frame.lines.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } })
                    }
                    obj to "HTTP ${if (srv.isRunning) "ON" else "OFF"}, BLE ${ble.connectionState.label}, ${style.label}"
                }

                "calculate" -> {
                    val expr = strArg("expression", "expr") ?: error("Missing required argument 'expression'")
                    val value = RobotTools.evaluateMath(expr) ?: error("Invalid math expression: $expr")
                    if (!value.isFinite()) error("Result is not finite")
                    val formatted = formatNumber(value)
                    val obj = buildJsonObject {
                        put("expression", expr)
                        put("result", formatted)
                    }
                    obj to "$expr = $formatted"
                }

                "convert_units" -> {
                    val value = doubleArg("value", "amount") ?: error("Missing required argument 'value'")
                    val from = strArg("from_unit", "from") ?: error("Missing required argument 'from_unit'")
                    val to = strArg("to_unit", "to") ?: error("Missing required argument 'to_unit'")
                    val converted = convertUnits(value, from, to)
                        ?: error("Unsupported conversion: $from -> $to")
                    val formatted = formatNumber(converted)
                    val obj = buildJsonObject {
                        put("input", "${formatNumber(value)} $from")
                        put("output", "$formatted $to")
                        put("value", converted)
                    }
                    obj to "${formatNumber(value)} $from = $formatted $to"
                }

                "flip_coin" -> {
                    val side = if (Random.nextBoolean()) "heads" else "tails"
                    buildJsonObject { put("result", side) } to "Coin landed on $side"
                }

                "roll_dice" -> {
                    val sides = (intArg("sides") ?: 6).coerceIn(2, 1000)
                    val count = (intArg("count") ?: 1).coerceIn(1, 10)
                    val rolls = List(count) { Random.nextInt(1, sides + 1) }
                    val total = rolls.sum()
                    val obj = buildJsonObject {
                        put("sides", sides)
                        put("count", count)
                        put("rolls", buildJsonArray { rolls.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } })
                        put("total", total)
                    }
                    obj to "Rolled ${count}d$sides: ${rolls.joinToString(", ")} (total $total)"
                }

                "save_memory" -> {
                    val memKey = strArg("key", "name") ?: error("Missing required argument 'key'")
                    val value = strArg("value", "content", "note") ?: error("Missing required argument 'value'")
                    val category = strArg("category") ?: "general"
                    val existing = BridgeStateHolder.agentMemories.value.firstOrNull {
                        it.key.equals(memKey, ignoreCase = true)
                    }
                    val explicitPriority = intArg("priority", "importance")?.coerceIn(1, 10)
                    val priority = explicitPriority ?: if (nanoEngine != null) {
                        AgentOrchestrator.scoreMemoryImportance(
                            nanoEngine = nanoEngine,
                            key = memKey,
                            value = value,
                            category = category
                        )
                    } else {
                        existing?.priority?.coerceIn(1, 10) ?: 5
                    }
                    val pinned = boolArg("pinned", "pin") ?: existing?.pinned ?: false
                    val entry = AgentMemoryEntry(
                        key = memKey,
                        value = value,
                        category = category,
                        updatedAtMs = System.currentTimeMillis(),
                        priority = priority,
                        pinned = pinned
                    )
                    BridgeStateHolder.updateMemories(context) { list ->
                        list.filterNot { it.key.equals(memKey, ignoreCase = true) } + entry
                    }
                    buildJsonObject {
                        put("saved", true)
                        put("key", memKey)
                        put("value", value)
                        put("category", category)
                        put("priority", priority)
                        put("pinned", pinned)
                    } to "Saved memory '$memKey' (P$priority${if (pinned) ", pinned" else ""})"
                }

                "recall_memory" -> {
                    val q = strArg("query", "key")?.lowercase(Locale.US) ?: error("Missing required argument 'query'")
                    val matches = SystemPromptBuilder.sortedMemories(
                        BridgeStateHolder.agentMemories.value.filter {
                            it.key.lowercase(Locale.US).contains(q) ||
                                it.value.lowercase(Locale.US).contains(q) ||
                                it.category.lowercase(Locale.US).contains(q)
                        }
                    )
                    val obj = buildJsonObject {
                        put("query", q)
                        put("count", matches.size)
                        put("memories", buildJsonArray {
                            matches.forEach { m ->
                                add(buildJsonObject {
                                    put("key", m.key)
                                    put("value", m.value)
                                    put("category", m.category)
                                    put("priority", m.priority.coerceIn(1, 10))
                                    put("pinned", m.pinned)
                                })
                            }
                        })
                    }
                    obj to "Found ${matches.size} matching memory(s)"
                }

                "list_memories" -> {
                    val all = SystemPromptBuilder.sortedMemories(BridgeStateHolder.agentMemories.value)
                    val obj = buildJsonObject {
                        put("count", all.size)
                        put("memories", buildJsonArray {
                            all.forEach { m ->
                                add(buildJsonObject {
                                    put("key", m.key)
                                    put("value", m.value)
                                    put("category", m.category)
                                    put("priority", m.priority.coerceIn(1, 10))
                                    put("pinned", m.pinned)
                                })
                            }
                        })
                    }
                    obj to "${all.size} saved memory(s)"
                }

                "delete_memory" -> {
                    val memKey = strArg("key", "name") ?: error("Missing required argument 'key'")
                    var removed = false
                    BridgeStateHolder.updateMemories(context) { list ->
                        val next = list.filterNot { it.key.equals(memKey, ignoreCase = true) }
                        removed = next.size < list.size
                        next
                    }
                    buildJsonObject {
                        put("deleted", removed)
                        put("key", memKey)
                    } to if (removed) "Deleted memory '$memKey'" else "Memory '$memKey' not found"
                }

                "add_task" -> {
                    val title = strArg("title", "task", "name") ?: error("Missing required argument 'title'")
                    val due = strArg("due").orEmpty()
                    val task = AgentTask(
                        id = UUID.randomUUID().toString().take(6),
                        title = title,
                        due = due,
                        done = false
                    )
                    BridgeStateHolder.updateTasks(context) { it + task }
                    buildJsonObject {
                        put("id", task.id)
                        put("title", task.title)
                        put("due", task.due)
                        put("done", false)
                    } to "Added task '${task.title}'"
                }

                "list_tasks" -> {
                    val includeDone = boolArg("include_done") ?: false
                    val list = BridgeStateHolder.agentTasks.value.filter { includeDone || !it.done }
                    val obj = buildJsonObject {
                        put("count", list.size)
                        put("tasks", buildJsonArray {
                            list.forEach { t ->
                                add(buildJsonObject {
                                    put("id", t.id)
                                    put("title", t.title)
                                    put("due", t.due)
                                    put("done", t.done)
                                })
                            }
                        })
                    }
                    obj to "${list.size} task(s)"
                }

                "complete_task" -> {
                    val target = strArg("id_or_title", "id", "title") ?: error("Missing required argument 'id_or_title'")
                    val lower = target.lowercase(Locale.US)
                    var matchedTitle: String? = null
                    BridgeStateHolder.updateTasks(context) { list ->
                        list.map { t ->
                            if (matchedTitle == null && (t.id.equals(target, ignoreCase = true) || t.title.lowercase(Locale.US).contains(lower))) {
                                matchedTitle = t.title
                                t.copy(done = true)
                            } else t
                        }
                    }
                    buildJsonObject {
                        put("completed", matchedTitle != null)
                        put("title", matchedTitle ?: "")
                    } to (matchedTitle?.let { "Completed '$it'" } ?: "Task not found: $target")
                }

                "delete_task" -> {
                    val target = strArg("id_or_title", "id", "title") ?: error("Missing required argument 'id_or_title'")
                    val lower = target.lowercase(Locale.US)
                    var removedTitle: String? = null
                    BridgeStateHolder.updateTasks(context) { list ->
                        val idx = list.indexOfFirst {
                            it.id.equals(target, ignoreCase = true) || it.title.lowercase(Locale.US).contains(lower)
                        }
                        if (idx >= 0) {
                            removedTitle = list[idx].title
                            list.toMutableList().apply { removeAt(idx) }
                        } else list
                    }
                    buildJsonObject {
                        put("deleted", removedTitle != null)
                        put("title", removedTitle ?: "")
                    } to (removedTitle?.let { "Deleted task '$it'" } ?: "Task not found: $target")
                }

                "set_timer" -> {
                    val secs = (intArg("seconds", "duration") ?: error("Missing required argument 'seconds'"))
                        .coerceIn(1, 86400)
                    val label = strArg("label", "name") ?: "Timer"
                    timerSecs = secs
                    timerLbl = label
                    val timer = BridgeStateHolder.scheduleTimer(context, secs, label)
                    buildJsonObject {
                        put("scheduled", true)
                        put("timer_id", timer.id)
                        put("seconds", secs)
                        put("label", label)
                        put("active_count", BridgeStateHolder.activeTimers.value.size)
                    } to "Timer '$label' set for ${formatSeconds(secs)}"
                }

                "open_url" -> {
                    val rawUrl = strArg("url") ?: error("Missing required argument 'url'")
                    val lower = rawUrl.lowercase(Locale.US)
                    if (!lower.startsWith("https://")) error("Only https:// URLs can be opened")
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(rawUrl)).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(intent)
                    buildJsonObject {
                        put("opened", true)
                        put("url", rawUrl)
                    } to "Opened URL in browser"
                }

                "set_clipboard" -> {
                    val text = strArg("text", "content") ?: error("Missing required argument 'text'")
                    withContext(Dispatchers.Main) {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("BotBridge", text))
                    }
                    buildJsonObject {
                        put("copied", true)
                        put("length", text.length)
                    } to "Copied ${text.length} chars to clipboard"
                }

                "search_conversation" -> {
                    val q = strArg("query")?.lowercase(Locale.US) ?: error("Missing required argument 'query'")
                    val hits = BridgeStateHolder.conversationTurns.value.filter { turn ->
                        turn.text.lowercase(Locale.US).contains(q) ||
                            turn.toolCall?.toolName?.lowercase(Locale.US)?.contains(q) == true ||
                            turn.toolCall?.argumentsJson?.lowercase(Locale.US)?.contains(q) == true ||
                            turn.toolCall?.resultJson?.lowercase(Locale.US)?.contains(q) == true
                    }.takeLast(8)
                    val obj = buildJsonObject {
                        put("query", q)
                        put("count", hits.size)
                        put("matches", buildJsonArray {
                            hits.forEach { t ->
                                add(buildJsonObject {
                                    put("role", t.role.name)
                                    put("text", t.text.take(220))
                                    if (t.toolCall != null) {
                                        put("tool", t.toolCall.toolName)
                                        put("args", t.toolCall.argumentsJson.take(120))
                                    }
                                })
                            }
                        })
                    }
                    obj to "Found ${hits.size} conversation match(es)"
                }

                else -> error("Unhandled tool: $key")
            }
        } catch (t: Throwable) {
            ok = false
            val msg = t.localizedMessage ?: t.javaClass.simpleName
            buildJsonObject { put("error", msg) } to "Error: $msg"
        }

        val elapsed = (System.currentTimeMillis() - startedAt).coerceAtLeast(1L)
        AgentToolExecutionResult(
            toolName = key,
            resultJson = resultObj,
            summary = summaryText,
            success = ok,
            durationMs = elapsed,
            timerSeconds = timerSecs,
            timerLabel = timerLbl
        )
    }

    private fun fetchOpenMeteoWeather(city: String): Pair<JsonObject, String> {
        val encoded = URLEncoder.encode(city.trim(), "UTF-8")
        val geoJson = WebTools.httpGetSafe("https://geocoding-api.open-meteo.com/v1/search?name=$encoded&count=1&format=json")
        val results = json.parseToJsonElement(geoJson).jsonObject["results"]?.jsonArray
        val first = results?.firstOrNull()?.jsonObject ?: error("City not found: $city")

        val name = first["name"]?.jsonPrimitive?.contentOrNull ?: city
        val lat = first["latitude"]?.jsonPrimitive?.doubleOrNull ?: error("Invalid latitude")
        val lon = first["longitude"]?.jsonPrimitive?.doubleOrNull ?: error("Invalid longitude")

        val forecastUrl = "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon" +
            "&current=temperature_2m,apparent_temperature,relative_humidity_2m,weather_code,wind_speed_10m" +
            "&daily=temperature_2m_max,temperature_2m_min&temperature_unit=fahrenheit&wind_speed_unit=mph&forecast_days=1"
        val weatherJson = WebTools.httpGetSafe(forecastUrl)
        val root = json.parseToJsonElement(weatherJson).jsonObject
        val current = root["current"]?.jsonObject
        val daily = root["daily"]?.jsonObject

        val temp = current?.get("temperature_2m")?.jsonPrimitive?.doubleOrNull?.roundToInt()
        val feels = current?.get("apparent_temperature")?.jsonPrimitive?.doubleOrNull?.roundToInt()
        val humidity = current?.get("relative_humidity_2m")?.jsonPrimitive?.intOrNull
        val code = current?.get("weather_code")?.jsonPrimitive?.intOrNull ?: 0
        val wind = current?.get("wind_speed_10m")?.jsonPrimitive?.doubleOrNull?.roundToInt()
        val high = daily?.get("temperature_2m_max")?.jsonArray?.firstOrNull()?.jsonPrimitive?.doubleOrNull?.roundToInt()
        val low = daily?.get("temperature_2m_min")?.jsonArray?.firstOrNull()?.jsonPrimitive?.doubleOrNull?.roundToInt()
        val cond = wmoCodeLabel(code)

        val obj = buildJsonObject {
            put("city", name)
            put("condition", cond)
            if (temp != null) put("temp_f", temp)
            if (feels != null) put("feels_like_f", feels)
            if (humidity != null) put("humidity_pct", humidity)
            if (wind != null) put("wind_mph", wind)
            if (high != null) put("high_f", high)
            if (low != null) put("low_f", low)
        }
        val summary = buildString {
            append("$name: ")
            if (temp != null) append("${temp}F, ")
            append(cond)
            if (high != null && low != null) append(" (H ${high}F / L ${low}F)")
            if (wind != null && wind >= 5) append(", wind ${wind}mph")
        }
        return obj to summary
    }

    private fun wmoCodeLabel(code: Int): String = when (code) {
        0 -> "clear"
        1, 2 -> "partly cloudy"
        3 -> "overcast"
        45, 48 -> "foggy"
        51, 53, 55 -> "drizzling"
        61, 63, 65 -> "raining"
        71, 73, 75 -> "snowing"
        80, 81, 82 -> "rain showers"
        95, 96, 99 -> "thunderstorms"
        else -> "fair"
    }

    private fun formatNumber(value: Double): String {
        return if (value == value.roundToInt().toDouble() && kotlin.math.abs(value) < 1e9) {
            value.roundToInt().toString()
        } else {
            String.format(Locale.US, "%.4f", value).trimEnd('0').trimEnd('.')
        }
    }

    private fun formatSeconds(totalSeconds: Int): String {
        val hrs = totalSeconds / 3600
        val mins = (totalSeconds % 3600) / 60
        val secs = totalSeconds % 60
        return buildList {
            if (hrs > 0) add("$hrs ${if (hrs == 1) "hr" else "hrs"}")
            if (mins > 0) add("$mins ${if (mins == 1) "min" else "mins"}")
            if (secs > 0 || isEmpty()) add("$secs ${if (secs == 1) "sec" else "secs"}")
        }.joinToString(" ")
    }

    private fun convertUnits(value: Double, rawFrom: String, rawTo: String): Double? {
        val from = rawFrom.trim().lowercase(Locale.US).removeSuffix("s")
        val to = rawTo.trim().lowercase(Locale.US).removeSuffix("s")
        if (from == to) return value

        // Temperature
        val tempNorm = mapOf(
            "c" to "c", "celsius" to "c", "degc" to "c",
            "f" to "f", "fahrenheit" to "f", "degf" to "f",
            "k" to "k", "kelvin" to "k"
        )
        val tf = tempNorm[from]; val tt = tempNorm[to]
        if (tf != null && tt != null) {
            val c = when (tf) {
                "c" -> value
                "f" -> (value - 32.0) * 5.0 / 9.0
                else -> value - 273.15
            }
            return when (tt) {
                "c" -> c
                "f" -> c * 9.0 / 5.0 + 32.0
                else -> c + 273.15
            }
        }

        val groups = listOf(
            mapOf("mm" to 0.001, "cm" to 0.01, "m" to 1.0, "meter" to 1.0, "km" to 1000.0, "in" to 0.0254, "inch" to 0.0254, "ft" to 0.3048, "foot" to 0.3048, "feet" to 0.3048, "yd" to 0.9144, "mi" to 1609.344, "mile" to 1609.344),
            mapOf("mg" to 0.001, "g" to 1.0, "gram" to 1.0, "kg" to 1000.0, "oz" to 28.349523125, "lb" to 453.59237, "pound" to 453.59237),
            mapOf("ml" to 0.001, "l" to 1.0, "liter" to 1.0, "cup" to 0.236588, "floz" to 0.0295735, "gal" to 3.78541, "gallon" to 3.78541),
            mapOf("mps" to 1.0, "m/s" to 1.0, "kph" to 0.277777778, "km/h" to 0.277777778, "mph" to 0.44704),
            mapOf("b" to 1.0, "byte" to 1.0, "kb" to 1024.0, "mb" to 1024.0 * 1024.0, "gb" to 1024.0 * 1024.0 * 1024.0, "tb" to 1024.0 * 1024.0 * 1024.0 * 1024.0),
            mapOf("sec" to 1.0, "second" to 1.0, "min" to 60.0, "minute" to 60.0, "hr" to 3600.0, "hour" to 3600.0, "day" to 86400.0)
        )
        for (g in groups) {
            val fFactor = g[from]
            val tFactor = g[to]
            if (fFactor != null && tFactor != null) {
                return value * fFactor / tFactor
            }
        }
        return null
    }
}
