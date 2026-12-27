package com.example.data

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Local atomic JSON persistence for multi-thread conversations (including tool calls/results),
 * long-term memories, tasks, and persisted API logs. Writes are serialized onto a background
 * `Dispatchers.IO` coroutine using temp-file + atomic rename so UI and server callbacks never block.
 */
class AgentStore(context: Context) {

    private val appContext = context.applicationContext
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = false
    }
    private val prettyJson = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val ioMutex = Mutex()
    private val lock = Any()

    private val legacyConversationFile get() = File(appContext.filesDir, "agent_conversation.json")
    private val threadsMetaFile get() = File(appContext.filesDir, "agent_threads_meta.json")
    private val memoryFile get() = File(appContext.filesDir, "agent_memory.json")
    private val tasksFile get() = File(appContext.filesDir, "agent_tasks.json")
    private val apiLogsFile get() = File(appContext.filesDir, "api_logs.json")

    private fun threadTurnsFile(threadId: String): File {
        val safeId = threadId.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(36).ifBlank { DEFAULT_THREAD_ID }
        return File(appContext.filesDir, "agent_turns_$safeId.json")
    }

    companion object {
        const val MAX_CONVERSATION_TURNS = 240
        const val MAX_API_LOGS = 120
        const val DEFAULT_THREAD_ID = "default"
        const val DEFAULT_THREAD_TITLE = "Desk Chat"
    }

    private fun writeAtomic(file: File, content: String) {
        synchronized(lock) {
            runCatching {
                val parent = file.parentFile
                if (parent != null && !parent.exists()) parent.mkdirs()
                val tmp = File(file.parentFile, "${file.name}.tmp")
                tmp.writeText(content)
                if (!tmp.renameTo(file)) {
                    file.writeText(content)
                    tmp.delete()
                }
            }
        }
    }

    private fun deleteSafe(file: File) {
        synchronized(lock) {
            runCatching {
                if (file.exists()) file.delete()
            }
        }
    }

    fun loadThreadsMeta(): List<ConversationThreadMeta> = synchronized(lock) {
        val file = threadsMetaFile
        val existing = if (file.exists()) {
            runCatching { json.decodeFromString<List<ConversationThreadMeta>>(file.readText()) }
                .getOrDefault(emptyList())
        } else emptyList()

        if (existing.isNotEmpty()) return@synchronized existing

        // Migrate legacy single-thread conversation if present
        val legacy = legacyConversationFile
        val now = System.currentTimeMillis()
        if (legacy.exists()) {
            val legacyTurns = runCatching {
                json.decodeFromString<List<ChatTurn>>(legacy.readText())
            }.getOrDefault(emptyList())
            val migrated = ConversationThreadMeta(
                id = DEFAULT_THREAD_ID,
                title = DEFAULT_THREAD_TITLE,
                turnCount = legacyTurns.size,
                toolCallCount = legacyTurns.count { it.role == ChatTurn.Role.TOOL_CALL },
                updatedAtMs = legacyTurns.lastOrNull()?.timestampMs ?: now,
                createdAtMs = legacyTurns.firstOrNull()?.timestampMs ?: now
            )
            writeAtomic(threadTurnsFile(DEFAULT_THREAD_ID), json.encodeToString(legacyTurns))
            writeAtomic(threadsMetaFile, json.encodeToString(listOf(migrated)))
            deleteSafe(legacy)
            return@synchronized listOf(migrated)
        }

        val initial = listOf(
            ConversationThreadMeta(
                id = DEFAULT_THREAD_ID,
                title = DEFAULT_THREAD_TITLE,
                turnCount = 0,
                toolCallCount = 0,
                updatedAtMs = now,
                createdAtMs = now
            )
        )
        writeAtomic(threadsMetaFile, json.encodeToString(initial))
        return@synchronized initial
    }

    fun saveThreadsMetaAsync(threads: List<ConversationThreadMeta>) {
        val snapshot = threads.toList()
        ioScope.launch {
            ioMutex.withLock {
                writeAtomic(threadsMetaFile, json.encodeToString(snapshot))
            }
        }
    }

    fun loadThreadTurns(threadId: String): List<ChatTurn> = synchronized(lock) {
        val file = threadTurnsFile(threadId)
        if (!file.exists()) return emptyList()
        return runCatching {
            json.decodeFromString<List<ChatTurn>>(file.readText())
        }.getOrDefault(emptyList())
    }

    fun saveThreadTurnsAsync(threadId: String, turns: List<ChatTurn>) {
        val trimmed = if (turns.size > MAX_CONVERSATION_TURNS) {
            turns.takeLast(MAX_CONVERSATION_TURNS)
        } else {
            turns.toList()
        }
        ioScope.launch {
            ioMutex.withLock {
                writeAtomic(threadTurnsFile(threadId), json.encodeToString(trimmed))
            }
        }
    }

    fun deleteThreadTurnsAsync(threadId: String) {
        ioScope.launch {
            ioMutex.withLock {
                deleteSafe(threadTurnsFile(threadId))
            }
        }
    }

    // Backwards-compatible aliases
    fun loadConversation(): List<ChatTurn> = loadThreadTurns(DEFAULT_THREAD_ID)
    fun saveConversation(turns: List<ChatTurn>) = saveThreadTurnsAsync(DEFAULT_THREAD_ID, turns)
    fun clearConversation() = deleteThreadTurnsAsync(DEFAULT_THREAD_ID)

    fun loadMemories(): List<AgentMemoryEntry> = synchronized(lock) {
        val file = memoryFile
        if (!file.exists()) return emptyList()
        return runCatching {
            json.decodeFromString<List<AgentMemoryEntry>>(file.readText())
        }.getOrDefault(emptyList())
    }

    fun saveMemories(entries: List<AgentMemoryEntry>) {
        val snapshot = entries.toList()
        ioScope.launch {
            ioMutex.withLock {
                writeAtomic(memoryFile, json.encodeToString(snapshot))
            }
        }
    }

    fun clearMemories() {
        ioScope.launch {
            ioMutex.withLock {
                deleteSafe(memoryFile)
            }
        }
    }

    fun loadTasks(): List<AgentTask> = synchronized(lock) {
        val file = tasksFile
        if (!file.exists()) return emptyList()
        return runCatching {
            json.decodeFromString<List<AgentTask>>(file.readText())
        }.getOrDefault(emptyList())
    }

    fun saveTasks(tasks: List<AgentTask>) {
        val snapshot = tasks.toList()
        ioScope.launch {
            ioMutex.withLock {
                writeAtomic(tasksFile, json.encodeToString(snapshot))
            }
        }
    }

    fun clearTasks() {
        ioScope.launch {
            ioMutex.withLock {
                deleteSafe(tasksFile)
            }
        }
    }

    fun loadApiLogs(): List<ApiLogEntry> = synchronized(lock) {
        val file = apiLogsFile
        if (!file.exists()) return emptyList()
        return runCatching {
            json.decodeFromString<List<ApiLogEntry>>(file.readText())
        }.getOrDefault(emptyList()).take(MAX_API_LOGS)
    }

    fun saveApiLogsAsync(entries: List<ApiLogEntry>) {
        val snapshot = entries.take(MAX_API_LOGS)
        ioScope.launch {
            ioMutex.withLock {
                writeAtomic(apiLogsFile, json.encodeToString(snapshot))
            }
        }
    }

    fun clearApiLogsAsync() {
        ioScope.launch {
            ioMutex.withLock {
                deleteSafe(apiLogsFile)
            }
        }
    }

    fun exportThreadAsJson(meta: ConversationThreadMeta, turns: List<ChatTurn>): String {
        return prettyJson.encodeToString(turns)
    }

    fun exportThreadAsMarkdown(meta: ConversationThreadMeta, turns: List<ChatTurn>): String {
        val fmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.US)
            .withZone(ZoneId.systemDefault())
        return buildString {
            appendLine("# ${meta.title}")
            appendLine()
            appendLine("- Thread ID: `${meta.id}`")
            appendLine("- Messages: ${turns.size}")
            appendLine("- Exported: ${fmt.format(Instant.now())}")
            appendLine()
            appendLine("---")
            appendLine()
            for (turn in turns) {
                val ts = fmt.format(Instant.ofEpochMilli(turn.timestampMs))
                when (turn.role) {
                    ChatTurn.Role.USER -> appendLine("### User ($ts · ${turn.source})\n${turn.text}\n")
                    ChatTurn.Role.ROBOT -> appendLine("### BotBridge ($ts · ${turn.source})\n${turn.text}\n")
                    ChatTurn.Role.TOOL_CALL -> appendLine("> **Tool Call** `${turn.toolCall?.toolName ?: "tool"}`: `${turn.toolCall?.argumentsJson ?: turn.text}`\n")
                    ChatTurn.Role.TOOL_RESULT -> appendLine("> **Tool Result** (`${turn.toolCall?.durationMs ?: 0}ms`): ${turn.text}\n")
                    ChatTurn.Role.SYSTEM -> appendLine("_System ($ts): ${turn.text}_\n")
                }
            }
        }
    }
}
