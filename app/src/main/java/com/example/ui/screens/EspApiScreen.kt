package com.example.ui.screens

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Api
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material.icons.rounded.Send
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.R
import com.example.data.ApiLogEntry
import com.example.data.BotSettings
import com.example.data.ServerState
import com.example.ui.components.ExpressiveCardHeader
import com.example.ui.components.ExpressiveInnerShape
import com.example.ui.components.ExpressivePillBadge
import com.example.ui.components.ExpressiveSectionCard
import com.example.ui.components.PillShape
import com.example.ui.components.ScallopIconBadge
import com.example.ui.theme.BotBridgeThemeTokens
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.M3EMotion

@Composable
fun EspApiScreen(
    settings: BotSettings,
    serverState: ServerState,
    apiLogs: List<ApiLogEntry>,
    lastLoopbackResponse: String?,
    onStartServer: () -> Unit,
    onStopServer: () -> Unit,
    onUpdatePort: (Int) -> Unit,
    onUpdateAutoSpeak: (Boolean) -> Unit,
    onUpdateTtsFallback: (Boolean) -> Unit,
    onUpdateKeepAwakeLock: (Boolean) -> Unit,
    onUpdateAutoStartServer: (Boolean) -> Unit,
    onUpdateApiAuthToken: (String) -> Unit = {},
    onUpdateUseAlarmClock: (Boolean) -> Unit = {},
    onUpdatePersona: (String) -> Unit,
    onRunLoopbackTest: (String) -> Unit,
    onClearLogs: () -> Unit,
    onCopiedNotice: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val semantic = BotBridgeThemeTokens.semantic
    val lifecycleOwner = LocalLifecycleOwner.current
    var portInput by rememberSaveable(settings.port) { mutableStateOf(settings.port.toString()) }
    var authTokenDraft by rememberSaveable(settings.apiAuthToken) { mutableStateOf(settings.apiAuthToken) }
    var loopbackPrompt by rememberSaveable { mutableStateOf("ESP32 loopback test") }
    var startServerAfterNotif by rememberSaveable { mutableStateOf(false) }
    var logFilter by rememberSaveable { mutableStateOf("ALL") }

    fun isBatteryUnrestricted(): Boolean {
        val pm = context.getSystemService(PowerManager::class.java)
        return pm?.isIgnoringBatteryOptimizations(context.packageName) ?: false
    }

    fun isNotifGranted(): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    }

    var batteryUnrestricted by remember { mutableStateOf(isBatteryUnrestricted()) }
    var notifGranted by remember { mutableStateOf(isNotifGranted()) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                batteryUnrestricted = isBatteryUnrestricted()
                notifGranted = isNotifGranted()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val notificationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        notifGranted = granted || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
        if (startServerAfterNotif) {
            startServerAfterNotif = false
            onStartServer()
        }
    }

    val espSnippet = remember(serverState.localIp, settings.port) {
        """
        #include <WiFi.h>
        #include <HTTPClient.h>

        const char* BOT_URL = "http://${serverState.localIp}:${settings.port}/api/chat";

        void sendToPhone(String msg) {
          HTTPClient http;
          http.begin(BOT_URL);
          http.addHeader("Content-Type", "application/json");
          String body = "{\"text\":\"" + msg + "\",\"include_audio_base64\":false}";
          int code = http.POST(body);
          if (code == 200) {
            Serial.println(http.getString()); // display_lines + audio_url
          }
          http.end();
        }
        """.trimIndent()
    }

    val heroBg by animateColorAsState(
        targetValue = if (serverState.isRunning) semantic.greenContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
        animationSpec = M3EMotion.effectsSpring(),
        label = "api_hero_bg"
    )
    val heroAccent by animateColorAsState(
        targetValue = if (serverState.isRunning) semantic.green else MaterialTheme.colorScheme.onSurfaceVariant,
        animationSpec = M3EMotion.effectsSpring(),
        label = "api_hero_accent"
    )

    Column(
        modifier = modifier
            .fillMaxSize()
            .widthIn(max = 720.dp)
    ) {
        // Bold expressive header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(text = stringResource(R.string.label_api_title), style = MaterialTheme.typography.headlineSmall)
                Text(
                    text = "Local Wi-Fi foreground service",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            ExpressivePillBadge(
                text = "${serverState.requestCount} REQS",
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                contentColor = MaterialTheme.colorScheme.onSurface
            )
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Expressive hero server control card
            item(key = "server_control") {
                ExpressiveSectionCard(
                    containerColor = heroBg,
                    contentPadding = 18.dp,
                    spacing = 14.dp
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        ScallopIconBadge(
                            icon = Icons.Rounded.Router,
                            containerColor = heroAccent.copy(alpha = 0.22f),
                            iconColor = heroAccent,
                            size = 56.dp,
                            iconSize = 28.dp,
                            lobes = 8,
                            spinning = serverState.isRunning
                        )
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(
                                text = if (serverState.isRunning) "Server running" else "Server stopped",
                                style = MaterialTheme.typography.titleLarge,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "http://${serverState.localIp}:${settings.port}",
                                fontFamily = JetBrainsMonoFontFamily,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (serverState.isRunning) semantic.green else semantic.blue
                            )
                        }
                    }

                    serverState.lastError?.let { err ->
                        Text(text = err, style = MaterialTheme.typography.bodySmall, color = semantic.danger)
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = portInput,
                            onValueChange = { raw ->
                                val digits = raw.filter { it.isDigit() }.take(5)
                                portInput = digits
                                digits.toIntOrNull()?.takeIf { it in 1024..65535 }?.let(onUpdatePort)
                            },
                            label = { Text("Port") },
                            singleLine = true,
                            enabled = !serverState.isRunning,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            shape = ExpressiveInnerShape,
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = MaterialTheme.colorScheme.primary,
                                unfocusedBorderColor = Color.Transparent,
                                focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = 0.7f),
                                disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = 0.5f),
                                disabledBorderColor = Color.Transparent
                            ),
                            modifier = Modifier
                                .width(112.dp)
                                .testTag("api_port_input")
                        )

                        Button(
                            onClick = {
                                if (serverState.isRunning) {
                                    onStopServer()
                                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                    ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                                ) {
                                    startServerAfterNotif = true
                                    notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                } else {
                                    onStartServer()
                                }
                            },
                            shape = PillShape,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (serverState.isRunning) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.primary,
                                contentColor = if (serverState.isRunning) semantic.danger else MaterialTheme.colorScheme.onPrimary
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .height(54.dp)
                                .testTag("toggle_server_button")
                        ) {
                            Icon(
                                imageVector = if (serverState.isRunning) Icons.Rounded.PowerSettingsNew else Icons.Rounded.PlayArrow,
                                contentDescription = null,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                if (serverState.isRunning) stringResource(R.string.action_stop_server_btn) else stringResource(R.string.action_start_server),
                                style = MaterialTheme.typography.labelLarge
                            )
                        }
                    }
                }
            }

            item(key = "background_execution") {
                BackgroundExecutionCard(
                    batteryUnrestricted = batteryUnrestricted,
                    notifGranted = notifGranted,
                    keepAwakeLock = settings.keepAwakeLock,
                    autoStartServer = settings.autoStartServer,
                    onOpenBatterySettings = {
                        val intent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                        val launched = runCatching { context.startActivity(intent) }.isSuccess
                        if (!launched) {
                            val fallback = Intent(
                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.fromParts("package", context.packageName, null)
                            )
                            runCatching { context.startActivity(fallback) }
                        }
                    },
                    onOpenAppInfo = {
                        val intent = Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.fromParts("package", context.packageName, null)
                        )
                        runCatching { context.startActivity(intent) }
                    },
                    onRequestNotifications = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            startServerAfterNotif = false
                            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    },
                    onToggleKeepAwake = onUpdateKeepAwakeLock,
                    onToggleAutoStart = onUpdateAutoStartServer
                )
            }

            item(key = "loopback_tester") {
                ExpressiveSectionCard {
                    ExpressiveCardHeader(
                        icon = Icons.Rounded.Wifi,
                        title = "Loopback test",
                        subtitle = "Send a local POST /api/chat payload",
                        badgeColor = semantic.blueContainer,
                        iconTint = semantic.blue
                    )
                    OutlinedTextField(
                        value = loopbackPrompt,
                        onValueChange = { loopbackPrompt = it },
                        singleLine = true,
                        label = { Text("text payload") },
                        shape = ExpressiveInnerShape,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = MaterialTheme.colorScheme.primary,
                            unfocusedBorderColor = Color.Transparent,
                            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("loopback_prompt_input")
                    )
                    Button(
                        onClick = { onRunLoopbackTest(loopbackPrompt) },
                        enabled = serverState.isRunning,
                        shape = PillShape,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp)
                            .testTag("loopback_test_button")
                    ) {
                        Icon(Icons.Rounded.Send, null, modifier = Modifier.size(17.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("POST /api/chat", style = MaterialTheme.typography.labelLarge)
                    }
                    lastLoopbackResponse?.let { resp ->
                        Surface(
                            shape = ExpressiveInnerShape,
                            color = MaterialTheme.colorScheme.surfaceContainerLowest,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = resp.take(560),
                                fontFamily = JetBrainsMonoFontFamily,
                                style = MaterialTheme.typography.labelSmall,
                                color = semantic.green,
                                modifier = Modifier.padding(12.dp)
                            )
                        }
                    }
                }
            }

            item(key = "endpoints") {
                ExpressiveSectionCard {
                    ExpressiveCardHeader(
                        icon = Icons.Rounded.Api,
                        title = "Endpoints",
                        subtitle = "Core HTTP API reference",
                        badgeColor = MaterialTheme.colorScheme.primaryContainer,
                        iconTint = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                    EndpointRow("GET", "/health", "Server, Nano status, preset, sample rate (always open)")
                    EndpointRow("POST", "/api/wake", "ESP32 wake word fired -> start phone VAD session")
                    EndpointRow("POST", "/api/audio", "Upload 16kHz PCM/WAV -> VAD + offline Vosk ASR -> chat")
                    EndpointRow("POST", "/api/chat", "Accepts optional preset ID/name + text")
                    EndpointRow("POST", "/api/chat/stream", "Chunked NDJSON audio stream as LLM generates")
                    EndpointRow("GET", "/api/audio/{id}", "Stream cached 16kHz mono WAV")
                    EndpointRow("GET", "/api/display", "Latest emotion tag & wrapped lines")
                    EndpointRow("GET", "/api/tools", "List registered agent tools and parameter schemas")
                    EndpointRow("GET", "/api/threads", "List saved conversation threads & active thread ID")
                    EndpointRow("GET", "/api/timers", "List active background countdown timers")
                }
            }

            item(key = "log_header") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Request log", style = MaterialTheme.typography.titleLarge)
                        IconButton(
                            onClick = onClearLogs,
                            modifier = Modifier.testTag("api_clear_logs_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.DeleteSweep,
                                contentDescription = stringResource(R.string.cd_clear_api_logs),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        listOf("ALL", "2xx", "4xx/5xx").forEach { chip ->
                            FilterChip(
                                selected = logFilter == chip,
                                onClick = { logFilter = chip },
                                label = { Text(chip, style = MaterialTheme.typography.labelLarge) },
                                modifier = Modifier.testTag("api_log_filter_${chip.replace("/", "_")}")
                            )
                        }
                    }
                }
            }

            val filteredApiLogs = when (logFilter) {
                "2xx" -> apiLogs.filter { it.statusCode in 200..299 }
                "4xx/5xx" -> apiLogs.filter { it.statusCode >= 400 }
                else -> apiLogs
            }

            if (filteredApiLogs.isEmpty()) {
                item(key = "empty_log") {
                    Text(
                        text = if (apiLogs.isEmpty()) "No requests recorded yet." else "No $logFilter requests.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp)
                    )
                }
            } else {
                items(items = filteredApiLogs.take(30), key = { it.id }) { entry ->
                    ApiLogCard(entry)
                }
            }

            item(key = "arduino_snippet") {
                ExpressiveSectionCard {
                    ExpressiveCardHeader(
                        icon = Icons.Rounded.Code,
                        title = "ESP32 starter snippet",
                        subtitle = "Arduino WiFi + HTTPClient template",
                        badgeColor = MaterialTheme.colorScheme.tertiaryContainer,
                        iconTint = MaterialTheme.colorScheme.onTertiaryContainer,
                        trailing = {
                            FilledTonalButton(
                                onClick = {
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    cm.setPrimaryClip(ClipData.newPlainText("ESP32 Snippet", espSnippet))
                                    onCopiedNotice("Copied Arduino snippet")
                                },
                                shape = PillShape,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                modifier = Modifier
                                    .height(48.dp)
                                    .testTag("copy_snippet_button")
                            ) {
                                Icon(Icons.Rounded.ContentCopy, null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.action_copy_snippet), style = MaterialTheme.typography.labelLarge)
                            }
                        }
                    )
                    Surface(
                        shape = ExpressiveInnerShape,
                        color = MaterialTheme.colorScheme.surfaceContainerLowest,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = espSnippet,
                            fontFamily = JetBrainsMonoFontFamily,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }
            }

            item(key = "settings") {
                ExpressiveSectionCard {
                    ExpressiveCardHeader(
                        icon = Icons.Rounded.Tune,
                        title = "Defaults",
                        subtitle = "Playback, fallback & active prompt",
                        badgeColor = MaterialTheme.colorScheme.secondaryContainer,
                        iconTint = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Auto-play replies", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "Speak synthesized audio on phone speaker",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = settings.autoSpeak,
                            onCheckedChange = onUpdateAutoSpeak,
                            colors = SwitchDefaults.colors(
                                checkedTrackColor = MaterialTheme.colorScheme.primary,
                                checkedThumbColor = MaterialTheme.colorScheme.onPrimary
                            )
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Direct TTS fallback", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "Return WAV audio even when Gemini Nano is unavailable",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = settings.ttsDirectFallback,
                            onCheckedChange = onUpdateTtsFallback,
                            colors = SwitchDefaults.colors(
                                checkedTrackColor = MaterialTheme.colorScheme.primary,
                                checkedThumbColor = MaterialTheme.colorScheme.onPrimary
                            )
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("System AlarmClock timers", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "Also open Android Clock app when the agent sets a timer",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = settings.useAlarmClockForTimers,
                            onCheckedChange = onUpdateUseAlarmClock,
                            colors = SwitchDefaults.colors(
                                checkedTrackColor = MaterialTheme.colorScheme.primary,
                                checkedThumbColor = MaterialTheme.colorScheme.onPrimary
                            ),
                            modifier = Modifier.testTag("alarm_clock_timers_switch")
                        )
                    }
                    OutlinedTextField(
                        value = authTokenDraft,
                        onValueChange = {
                            authTokenDraft = it
                            onUpdateApiAuthToken(it.trim())
                        },
                        label = { Text("Optional API auth token (blank = open LAN)") },
                        placeholder = { Text("Bearer / X-Api-Key secret") },
                        singleLine = true,
                        shape = ExpressiveInnerShape,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = MaterialTheme.colorScheme.primary,
                            unfocusedBorderColor = Color.Transparent,
                            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("api_auth_token_input")
                    )
                    OutlinedTextField(
                        value = settings.robotPersona,
                        onValueChange = onUpdatePersona,
                        label = { Text("Active system prompt") },
                        minLines = 2,
                        maxLines = 4,
                        shape = ExpressiveInnerShape,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = MaterialTheme.colorScheme.primary,
                            unfocusedBorderColor = Color.Transparent,
                            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            item(key = "api_bottom") { Spacer(modifier = Modifier.height(12.dp)) }
        }
    }
}

@Composable
private fun EndpointRow(method: String, path: String, description: String) {
    val semantic = BotBridgeThemeTokens.semantic
    val (color, bg) = if (method == "POST") {
        semantic.amber to semantic.amberContainer
    } else {
        semantic.green to semantic.greenContainer
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            modifier = Modifier
                .width(46.dp)
                .clip(PillShape)
                .background(bg)
                .padding(vertical = 3.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = method,
                fontFamily = JetBrainsMonoFontFamily,
                fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.labelSmall,
                color = color
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = path,
                fontFamily = JetBrainsMonoFontFamily,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun ApiLogCard(entry: ApiLogEntry) {
    val semantic = BotBridgeThemeTokens.semantic
    var expanded by rememberSaveable(entry.id) { mutableStateOf(false) }
    val (statusColor, statusBg) = when (entry.statusCode) {
        in 200..299 -> semantic.green to semantic.greenContainer
        in 400..499 -> semantic.amber to semantic.amberContainer
        else -> semantic.danger to MaterialTheme.colorScheme.errorContainer
    }
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier
            .fillMaxWidth()
            .clickable { expanded = !expanded }
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = if (expanded) Alignment.Top else Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .clip(PillShape)
                    .background(statusBg)
                    .padding(horizontal = 9.dp, vertical = 4.dp)
            ) {
                Text(
                    text = "${entry.statusCode}",
                    fontFamily = JetBrainsMonoFontFamily,
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.labelSmall,
                    color = statusColor
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "${entry.method} ${entry.path}",
                    fontFamily = JetBrainsMonoFontFamily,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "${entry.summary}  •  ${entry.clientIp}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = if (expanded) Int.MAX_VALUE else 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Text(
                text = "${entry.latencyMs}ms",
                fontFamily = JetBrainsMonoFontFamily,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Icon(
                imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                contentDescription = if (expanded) "Collapse details" else "Expand details",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

@Composable
private fun BackgroundExecutionCard(
    batteryUnrestricted: Boolean,
    notifGranted: Boolean,
    keepAwakeLock: Boolean,
    autoStartServer: Boolean,
    onOpenBatterySettings: () -> Unit,
    onOpenAppInfo: () -> Unit,
    onRequestNotifications: () -> Unit,
    onToggleKeepAwake: (Boolean) -> Unit,
    onToggleAutoStart: (Boolean) -> Unit
) {
    val semantic = BotBridgeThemeTokens.semantic
    ExpressiveSectionCard {
        ExpressiveCardHeader(
            icon = Icons.Rounded.BatteryChargingFull,
            title = "Background execution",
            subtitle = "Keep BotBridge reachable with screen off",
            badgeColor = if (batteryUnrestricted && notifGranted) semantic.greenContainer else semantic.amberContainer,
            iconTint = if (batteryUnrestricted && notifGranted) semantic.green else semantic.amber
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Battery optimization", style = MaterialTheme.typography.bodyMedium)
                Text(
                    text = if (batteryUnrestricted) "Unrestricted (recommended)" else "Optimized — may pause API",
                    fontFamily = JetBrainsMonoFontFamily,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (batteryUnrestricted) semantic.green else semantic.amber
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            FilledTonalButton(
                onClick = onOpenBatterySettings,
                shape = PillShape,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                modifier = Modifier
                    .height(48.dp)
                    .testTag("battery_settings_button")
            ) {
                Text(if (batteryUnrestricted) "Settings" else "Set free", style = MaterialTheme.typography.labelLarge)
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Foreground notification", style = MaterialTheme.typography.bodyMedium)
                Text(
                    text = if (notifGranted) "Granted" else "Needed to show running status",
                    fontFamily = JetBrainsMonoFontFamily,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (notifGranted) semantic.green else semantic.amber
                )
            }
            if (!notifGranted) {
                Spacer(modifier = Modifier.width(8.dp))
                FilledTonalButton(
                    onClick = onRequestNotifications,
                    shape = PillShape,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("notif_permission_button")
                ) {
                    Text("Allow", style = MaterialTheme.typography.labelLarge)
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Keep CPU & Wi-Fi awake", style = MaterialTheme.typography.bodyMedium)
                Text(
                    text = "Holds WakeLock & low-latency WifiLock",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(
                checked = keepAwakeLock,
                onCheckedChange = onToggleKeepAwake,
                colors = SwitchDefaults.colors(
                    checkedTrackColor = MaterialTheme.colorScheme.primary,
                    checkedThumbColor = MaterialTheme.colorScheme.onPrimary
                ),
                modifier = Modifier.testTag("keep_awake_switch")
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Auto-start API on app open", style = MaterialTheme.typography.bodyMedium)
                Text(
                    text = "Starts the background service on launch",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(
                checked = autoStartServer,
                onCheckedChange = onToggleAutoStart,
                colors = SwitchDefaults.colors(
                    checkedTrackColor = MaterialTheme.colorScheme.primary,
                    checkedThumbColor = MaterialTheme.colorScheme.onPrimary
                ),
                modifier = Modifier.testTag("auto_start_switch")
            )
        }

        FilledTonalButton(
            onClick = onOpenAppInfo,
            shape = PillShape,
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .testTag("app_info_button")
        ) {
            Text("Open App Info (Battery -> Unrestricted)", style = MaterialTheme.typography.labelLarge)
        }

        Text(
            text = "On Android 15+, background dataSync services have a system time limit (6h/24h). Phone mic VAD stays foreground-only; ESP32 handles wake word.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
