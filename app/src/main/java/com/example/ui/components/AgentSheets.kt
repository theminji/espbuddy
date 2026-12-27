package com.example.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.ai.AgentOrchestrator
import com.example.ai.SystemPromptBuilder
import com.example.data.AgentMemoryEntry
import com.example.data.AgentTask
import com.example.data.ConversationThreadMeta
import com.example.ui.theme.BotBridgeThemeTokens
import com.example.ui.theme.JetBrainsMonoFontFamily

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ThreadsAndExportSheet(
    threads: List<ConversationThreadMeta>,
    activeThreadId: String,
    contextTokensUsed: Int,
    onDismiss: () -> Unit,
    onCreateThread: (String?) -> Unit,
    onSelectThread: (String) -> Unit,
    onRenameThread: (String, String) -> Unit,
    onDeleteThread: (String) -> Unit,
    onExportThread: (markdown: Boolean) -> Pair<String, String>,
    onNotice: (String) -> Unit
) {
    val context = LocalContext.current
    val semantic = BotBridgeThemeTokens.semantic
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var renameTarget by remember { mutableStateOf<ConversationThreadMeta?>(null) }
    var renameDraft by remember { mutableStateOf("") }

    if (renameTarget != null) {
        val target = renameTarget!!
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            shape = RoundedCornerShape(28.dp),
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            title = { Text("Rename chat", style = MaterialTheme.typography.headlineSmall) },
            text = {
                OutlinedTextField(
                    value = renameDraft,
                    onValueChange = { renameDraft = it },
                    singleLine = true,
                    shape = ExpressiveInnerShape,
                    label = { Text("Thread title") },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("rename_thread_input")
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (renameDraft.isNotBlank()) onRenameThread(target.id, renameDraft)
                        renameTarget = null
                    },
                    shape = PillShape,
                    modifier = Modifier.testTag("confirm_rename_thread_button")
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }, shape = PillShape) { Text("Cancel") }
            }
        )
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Conversations", style = MaterialTheme.typography.headlineSmall)
                    Text(
                        text = "${threads.size} saved thread(s)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Button(
                    onClick = {
                        onCreateThread(null)
                        onDismiss()
                    },
                    shape = PillShape,
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("create_thread_button")
                ) {
                    Icon(Icons.Rounded.Add, null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("New", style = MaterialTheme.typography.labelLarge)
                }
            }

            // Context window meter
            val budget = AgentOrchestrator.ESTIMATED_BUDGET_TOKENS
            val ratio = (contextTokensUsed.toFloat() / budget.toFloat()).coerceIn(0f, 1f)
            val barColor = when {
                ratio >= 0.85f -> semantic.danger
                ratio >= 0.65f -> semantic.amber
                else -> semantic.green
            }
            Surface(
                shape = ExpressiveInnerShape,
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "CONTEXT BUDGET (NANO)",
                            fontFamily = JetBrainsMonoFontFamily,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = barColor
                        )
                        Text(
                            text = "~$contextTokensUsed / $budget tok",
                            fontFamily = JetBrainsMonoFontFamily,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    LinearProgressIndicator(
                        progress = { ratio },
                        color = barColor,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(PillShape)
                    )
                    val activeSummary = threads.firstOrNull { it.id == activeThreadId }?.rollingSummary.orEmpty()
                    if (activeSummary.isNotBlank()) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "ROLLING SUMMARY",
                            fontFamily = JetBrainsMonoFontFamily,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = semantic.blue
                        )
                        Text(
                            text = activeSummary,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 4,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            // Export active chat buttons
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilledTonalButton(
                    onClick = {
                        val (title, content) = onExportThread(true)
                        shareText(context, "$title (Markdown)", content)
                    },
                    shape = PillShape,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("export_markdown_button")
                ) {
                    Icon(Icons.Rounded.Share, null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Export .md", style = MaterialTheme.typography.labelLarge)
                }
                FilledTonalButton(
                    onClick = {
                        val (title, content) = onExportThread(false)
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText(title, content))
                        onNotice("Copied $title JSON to clipboard")
                    },
                    shape = PillShape,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("export_json_button")
                ) {
                    Icon(Icons.Rounded.ContentCopy, null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Copy JSON", style = MaterialTheme.typography.labelLarge)
                }
            }

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(items = threads, key = { it.id }) { thread ->
                    val isActive = thread.id == activeThreadId
                    Surface(
                        onClick = {
                            onSelectThread(thread.id)
                            onDismiss()
                        },
                        shape = RoundedCornerShape(20.dp),
                        color = if (isActive) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("thread_item_${thread.id}")
                    ) {
                        Row(
                            modifier = Modifier.padding(start = 14.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = thread.title,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = if (isActive) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${thread.turnCount} turns  •  ${thread.toolCallCount} tool calls",
                                    fontFamily = JetBrainsMonoFontFamily,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (isActive) MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f) else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            IconButton(
                                onClick = {
                                    renameDraft = thread.title
                                    renameTarget = thread
                                }
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Edit,
                                    contentDescription = "Rename thread",
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            IconButton(
                                onClick = { onDeleteThread(thread.id) }
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.DeleteOutline,
                                    contentDescription = "Delete thread",
                                    tint = semantic.danger,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MemoryTasksManagerSheet(
    memories: List<AgentMemoryEntry>,
    tasks: List<AgentTask>,
    onDismiss: () -> Unit,
    onAddMemory: (key: String, value: String, category: String, priority: Int?, pinned: Boolean) -> Unit,
    onUpdateMemory: (oldKey: String, newKey: String, value: String, category: String, priority: Int?, pinned: Boolean) -> Unit,
    onToggleMemoryPinned: (key: String) -> Unit = {},
    onRescoreAllMemories: () -> Unit = {},
    onDeleteMemory: (key: String) -> Unit,
    onAddTask: (title: String, due: String) -> Unit,
    onUpdateTask: (id: String, title: String, due: String) -> Unit,
    onToggleTaskDone: (id: String) -> Unit,
    onDeleteTask: (id: String) -> Unit
) {
    val semantic = BotBridgeThemeTokens.semantic
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var selectedTab by rememberSaveable { mutableIntStateOf(0) } // 0 = Memories, 1 = Tasks
    var searchQuery by rememberSaveable { mutableStateOf("") }

    var editingMemory by remember { mutableStateOf<AgentMemoryEntry?>(null) }
    var showAddMemory by remember { mutableStateOf(false) }
    var editingTask by remember { mutableStateOf<AgentTask?>(null) }
    var showAddTask by remember { mutableStateOf(false) }

    if (showAddMemory || editingMemory != null) {
        val current = editingMemory
        var keyDraft by remember(current) { mutableStateOf(current?.key.orEmpty()) }
        var valDraft by remember(current) { mutableStateOf(current?.value.orEmpty()) }
        var catDraft by remember(current) { mutableStateOf(current?.category ?: "general") }
        var pinnedDraft by remember(current) { mutableStateOf(current?.pinned ?: false) }
        var autoScore by remember(current) { mutableStateOf(true) }
        var prioritySlider by remember(current) { mutableFloatStateOf((current?.priority ?: 5).coerceIn(1, 10).toFloat()) }
        AlertDialog(
            onDismissRequest = {
                showAddMemory = false
                editingMemory = null
            },
            shape = RoundedCornerShape(28.dp),
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            title = { Text(if (current == null) "Add memory" else "Edit memory", style = MaterialTheme.typography.headlineSmall) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = keyDraft,
                        onValueChange = { keyDraft = it },
                        label = { Text("Key") },
                        singleLine = true,
                        shape = ExpressiveInnerShape,
                        modifier = Modifier.fillMaxWidth().testTag("memory_key_input")
                    )
                    OutlinedTextField(
                        value = valDraft,
                        onValueChange = { valDraft = it },
                        label = { Text("Value") },
                        minLines = 2,
                        maxLines = 4,
                        shape = ExpressiveInnerShape,
                        modifier = Modifier.fillMaxWidth().testTag("memory_value_input")
                    )
                    OutlinedTextField(
                        value = catDraft,
                        onValueChange = { catDraft = it },
                        label = { Text("Category") },
                        singleLine = true,
                        shape = ExpressiveInnerShape,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Pin to prompt", style = MaterialTheme.typography.titleSmall)
                            Text(
                                "Never truncated when memories grow",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = pinnedDraft,
                            onCheckedChange = { pinnedDraft = it },
                            modifier = Modifier.testTag("memory_pin_switch")
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilterChip(
                            selected = autoScore,
                            onClick = { autoScore = true },
                            label = { Text("Auto score (AI)") },
                            shape = PillShape,
                            border = null,
                            modifier = Modifier.height(48.dp)
                        )
                        FilterChip(
                            selected = !autoScore,
                            onClick = { autoScore = false },
                            label = { Text("Manual P${prioritySlider.toInt()}") },
                            shape = PillShape,
                            border = null,
                            modifier = Modifier.height(48.dp)
                        )
                    }
                    if (!autoScore) {
                        Slider(
                            value = prioritySlider,
                            onValueChange = { prioritySlider = it },
                            valueRange = 1f..10f,
                            steps = 8,
                            modifier = Modifier.fillMaxWidth().testTag("memory_priority_slider")
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (keyDraft.isNotBlank() && valDraft.isNotBlank()) {
                            val chosenPriority = if (autoScore) null else prioritySlider.toInt().coerceIn(1, 10)
                            if (current == null) {
                                onAddMemory(
                                    keyDraft.trim(),
                                    valDraft.trim(),
                                    catDraft.trim().ifBlank { "general" },
                                    chosenPriority,
                                    pinnedDraft
                                )
                            } else {
                                onUpdateMemory(
                                    current.key,
                                    keyDraft.trim(),
                                    valDraft.trim(),
                                    catDraft.trim().ifBlank { "general" },
                                    chosenPriority,
                                    pinnedDraft
                                )
                            }
                        }
                        showAddMemory = false
                        editingMemory = null
                    },
                    enabled = keyDraft.isNotBlank() && valDraft.isNotBlank(),
                    shape = PillShape,
                    modifier = Modifier.testTag("confirm_memory_button")
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showAddMemory = false; editingMemory = null }, shape = PillShape) { Text("Cancel") }
            }
        )
    }

    if (showAddTask || editingTask != null) {
        val current = editingTask
        var titleDraft by remember(current) { mutableStateOf(current?.title.orEmpty()) }
        var dueDraft by remember(current) { mutableStateOf(current?.due.orEmpty()) }
        AlertDialog(
            onDismissRequest = {
                showAddTask = false
                editingTask = null
            },
            shape = RoundedCornerShape(28.dp),
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            title = { Text(if (current == null) "Add task" else "Edit task", style = MaterialTheme.typography.headlineSmall) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = titleDraft,
                        onValueChange = { titleDraft = it },
                        label = { Text("Title") },
                        singleLine = true,
                        shape = ExpressiveInnerShape,
                        modifier = Modifier.fillMaxWidth().testTag("task_title_input")
                    )
                    OutlinedTextField(
                        value = dueDraft,
                        onValueChange = { dueDraft = it },
                        label = { Text("Due (optional)") },
                        singleLine = true,
                        shape = ExpressiveInnerShape,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (titleDraft.isNotBlank()) {
                            if (current == null) {
                                onAddTask(titleDraft.trim(), dueDraft.trim())
                            } else {
                                onUpdateTask(current.id, titleDraft.trim(), dueDraft.trim())
                            }
                        }
                        showAddTask = false
                        editingTask = null
                    },
                    enabled = titleDraft.isNotBlank(),
                    shape = PillShape,
                    modifier = Modifier.testTag("confirm_task_button")
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showAddTask = false; editingTask = null }, shape = PillShape) { Text("Cancel") }
            }
        )
    }

    val q = searchQuery.trim().lowercase()
    val filteredMemories = remember(memories, q) {
        val sorted = SystemPromptBuilder.sortedMemories(memories)
        if (q.isEmpty()) sorted else sorted.filter {
            it.key.lowercase().contains(q) || it.value.lowercase().contains(q) || it.category.lowercase().contains(q)
        }
    }
    val filteredTasks = remember(tasks, q) {
        if (q.isEmpty()) tasks else tasks.filter {
            it.title.lowercase().contains(q) || it.due.lowercase().contains(q)
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Memories & Tasks", style = MaterialTheme.typography.headlineSmall)
                Button(
                    onClick = {
                        if (selectedTab == 0) showAddMemory = true else showAddTask = true
                    },
                    shape = PillShape,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("add_memory_or_task_button")
                ) {
                    Icon(Icons.Rounded.Add, null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(if (selectedTab == 0) "Memory" else "Task", style = MaterialTheme.typography.labelLarge)
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = selectedTab == 0,
                        onClick = { selectedTab = 0 },
                        label = { Text("Memories (${memories.size})") },
                        shape = PillShape,
                        border = null,
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                        ),
                        modifier = Modifier.height(48.dp).testTag("manager_tab_memories")
                    )
                    FilterChip(
                        selected = selectedTab == 1,
                        onClick = { selectedTab = 1 },
                        label = { Text("Tasks (${tasks.size})") },
                        shape = PillShape,
                        border = null,
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                        ),
                        modifier = Modifier.height(48.dp).testTag("manager_tab_tasks")
                    )
                }
                if (selectedTab == 0 && memories.isNotEmpty()) {
                    FilledTonalButton(
                        onClick = onRescoreAllMemories,
                        shape = PillShape,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("rescore_memories_button")
                    ) {
                        Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Score", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }

            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text("Search...") },
                leadingIcon = { Icon(Icons.Rounded.Search, null, modifier = Modifier.size(18.dp)) },
                trailingIcon = if (searchQuery.isNotEmpty()) {
                    {
                        IconButton(onClick = { searchQuery = "" }) {
                            Icon(Icons.Rounded.Close, contentDescription = "Clear search", modifier = Modifier.size(18.dp))
                        }
                    }
                } else null,
                singleLine = true,
                shape = PillShape,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = MaterialTheme.colorScheme.primary,
                    unfocusedBorderColor = Color.Transparent,
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("memory_task_search_input")
            )

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (selectedTab == 0) {
                    if (filteredMemories.isEmpty()) {
                        item {
                            Text(
                                text = "No matching memories saved.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(12.dp)
                            )
                        }
                    } else {
                        items(items = filteredMemories, key = { it.key }) { entry ->
                            val prio = entry.priority.coerceIn(1, 10)
                            val prioBg = when {
                                entry.pinned -> MaterialTheme.colorScheme.primaryContainer
                                prio >= 8 -> semantic.amber.copy(alpha = 0.22f)
                                prio >= 5 -> MaterialTheme.colorScheme.surfaceContainerHighest
                                else -> MaterialTheme.colorScheme.surfaceContainerHigh
                            }
                            val prioFg = when {
                                entry.pinned -> MaterialTheme.colorScheme.onPrimaryContainer
                                prio >= 8 -> semantic.amber
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            }
                            Surface(
                                shape = RoundedCornerShape(20.dp),
                                color = MaterialTheme.colorScheme.surfaceContainer,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(start = 14.dp, end = 2.dp, top = 8.dp, bottom = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Text(
                                                text = entry.key,
                                                fontFamily = JetBrainsMonoFontFamily,
                                                style = MaterialTheme.typography.labelMedium,
                                                fontWeight = FontWeight.Bold,
                                                color = MaterialTheme.colorScheme.primary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f, fill = false)
                                            )
                                            ExpressivePillBadge(
                                                text = "P$prio",
                                                containerColor = prioBg,
                                                contentColor = prioFg
                                            )
                                            if (!entry.category.equals("general", ignoreCase = true)) {
                                                ExpressivePillBadge(
                                                    text = entry.category,
                                                    containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                                                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                        }
                                        Text(
                                            text = entry.value,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                    }
                                    IconButton(
                                        onClick = { onToggleMemoryPinned(entry.key) },
                                        modifier = Modifier.testTag("pin_memory_${entry.key}")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.PushPin,
                                            contentDescription = if (entry.pinned) "Unpin memory" else "Pin memory",
                                            tint = if (entry.pinned) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                    IconButton(onClick = { editingMemory = entry }) {
                                        Icon(Icons.Rounded.Edit, contentDescription = "Edit memory", modifier = Modifier.size(18.dp))
                                    }
                                    IconButton(onClick = { onDeleteMemory(entry.key) }) {
                                        Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete memory", tint = semantic.danger, modifier = Modifier.size(18.dp))
                                    }
                                }
                            }
                        }
                    }
                } else {
                    if (filteredTasks.isEmpty()) {
                        item {
                            Text(
                                text = "No matching tasks saved.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(12.dp)
                            )
                        }
                    } else {
                        items(items = filteredTasks, key = { it.id }) { task ->
                            Surface(
                                shape = RoundedCornerShape(20.dp),
                                color = MaterialTheme.colorScheme.surfaceContainer,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    IconButton(onClick = { onToggleTaskDone(task.id) }) {
                                        Icon(
                                            imageVector = if (task.done) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                                            contentDescription = if (task.done) "Mark undone" else "Mark done",
                                            tint = if (task.done) semantic.green else MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = task.title,
                                            style = MaterialTheme.typography.bodyMedium,
                                            textDecoration = if (task.done) TextDecoration.LineThrough else null,
                                            color = if (task.done) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface
                                        )
                                        if (task.due.isNotBlank()) {
                                            Text(
                                                text = "Due: ${task.due}",
                                                fontFamily = JetBrainsMonoFontFamily,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = semantic.amber
                                            )
                                        }
                                    }
                                    IconButton(onClick = { editingTask = task }) {
                                        Icon(Icons.Rounded.Edit, contentDescription = "Edit task", modifier = Modifier.size(18.dp))
                                    }
                                    IconButton(onClick = { onDeleteTask(task.id) }) {
                                        Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete task", tint = semantic.danger, modifier = Modifier.size(18.dp))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun shareText(context: Context, subject: String, body: String) {
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, subject)
        putExtra(Intent.EXTRA_TEXT, body)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching {
        context.startActivity(Intent.createChooser(intent, "Export conversation").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
