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
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Send
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.R
import com.example.data.ApiLogEntry
import com.example.data.BotSettings
import com.example.data.ServerState
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.SignalAmber
import com.example.ui.theme.SignalBlue
import com.example.ui.theme.SignalGreen
import com.example.ui.theme.StatusError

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
    onUpdatePersona: (String) -> Unit,
    onRunLoopbackTest: (String) -> Unit,
    onClearLogs: () -> Unit,
    onCopiedNotice: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var portInput by rememberSaveable(settings.port) { mutableStateOf(settings.port.toString()) }
    var loopbackPrompt by rememberSaveable { mutableStateOf("ESP32 loopback test") }
    var startServerAfterNotif by rememberSaveable { mutableStateOf(false) }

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

    Column(
        modifier = modifier
            .fillMaxSize()
            .widthIn(max = 720.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(text = "ESP32 HTTP API", style = MaterialTheme.typography.titleLarge)
                Text(
                    text = "Local Wi-Fi foreground service",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Text(
                text = "${serverState.requestCount} reqs",
                fontFamily = JetBrainsMonoFontFamily,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item(key = "server_control") {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(10.dp))
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(if (serverState.isRunning) SignalGreen else MaterialTheme.colorScheme.onSurfaceVariant)
                                )
                                Text(
                                    text = if (serverState.isRunning) "Running" else "Stopped",
                                    style = MaterialTheme.typography.titleSmall
                                )
                            }
                            Text(
                                text = "http://${serverState.localIp}:${settings.port}",
                                fontFamily = JetBrainsMonoFontFamily,
                                style = MaterialTheme.typography.labelMedium,
                                color = SignalBlue
                            )
                        }

                        serverState.lastError?.let { err ->
                            Text(text = err, style = MaterialTheme.typography.bodySmall, color = StatusError)
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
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
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier
                                    .width(108.dp)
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
                                shape = RoundedCornerShape(8.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (serverState.isRunning) StatusError else MaterialTheme.colorScheme.primary,
                                    contentColor = if (serverState.isRunning) MaterialTheme.colorScheme.onError else MaterialTheme.colorScheme.onPrimary
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(52.dp)
                                    .testTag("toggle_server_button")
                            ) {
                                Icon(
                                    imageVector = if (serverState.isRunning) Icons.Rounded.PowerSettingsNew else Icons.Rounded.PlayArrow,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(if (serverState.isRunning) "Stop server" else "Start server")
                            }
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
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(10.dp))
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text("Loopback request test", style = MaterialTheme.typography.titleSmall)
                        OutlinedTextField(
                            value = loopbackPrompt,
                            onValueChange = { loopbackPrompt = it },
                            singleLine = true,
                            label = { Text("text payload") },
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedButton(
                            onClick = { onRunLoopbackTest(loopbackPrompt) },
                            enabled = serverState.isRunning,
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("loopback_test_button")
                        ) {
                            Icon(Icons.Rounded.Send, null, modifier = Modifier.size(15.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("POST /api/chat")
                        }
                        lastLoopbackResponse?.let { resp ->
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLowest,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = resp.take(560),
                                    fontFamily = JetBrainsMonoFontFamily,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = SignalGreen,
                                    modifier = Modifier.padding(10.dp)
                                )
                            }
                        }
                    }
                }
            }

            item(key = "endpoints") {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(10.dp))
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text("Endpoints", style = MaterialTheme.typography.titleSmall)
                        EndpointRow("GET", "/health", "Server, Nano status, preset, sample rate")
                        EndpointRow("POST", "/api/wake", "ESP32 wake word fired -> start phone VAD session")
                        EndpointRow("POST", "/api/audio", "Upload 16kHz PCM/WAV -> VAD segments + stop flag")
                        EndpointRow("POST", "/api/chat", "Accepts optional preset ID/name + text")
                        EndpointRow("POST", "/api/chat/stream", "Chunked NDJSON audio stream as LLM generates")
                        EndpointRow("GET", "/api/audio/{id}", "Stream cached 16kHz mono WAV")
                        EndpointRow("GET", "/api/display", "Latest emotion tag & wrapped lines")
                    }
                }
            }

            item(key = "log_header") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Request log", style = MaterialTheme.typography.titleSmall)
                    IconButton(onClick = onClearLogs) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteSweep,
                            contentDescription = "Clear API logs",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            if (apiLogs.isEmpty()) {
                item(key = "empty_log") {
                    Text(
                        text = "No requests recorded yet.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                items(items = apiLogs.take(15), key = { it.id }) { entry ->
                    ApiLogCard(entry)
                }
            }

            item(key = "arduino_snippet") {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(10.dp))
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("ESP32 starter snippet", style = MaterialTheme.typography.titleSmall)
                            OutlinedButton(
                                onClick = {
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    cm.setPrimaryClip(ClipData.newPlainText("ESP32 Snippet", espSnippet))
                                    onCopiedNotice("Copied Arduino snippet")
                                },
                                shape = RoundedCornerShape(6.dp),
                                modifier = Modifier.testTag("copy_snippet_button")
                            ) {
                                Icon(Icons.Rounded.ContentCopy, null, modifier = Modifier.size(14.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.action_copy_snippet))
                            }
                        }
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLowest,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = espSnippet,
                                fontFamily = JetBrainsMonoFontFamily,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.padding(10.dp)
                            )
                        }
                    }
                }
            }

            item(key = "settings") {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(10.dp))
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text("Defaults", style = MaterialTheme.typography.titleSmall)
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
                                    checkedTrackColor = SignalGreen,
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
                                    checkedTrackColor = SignalGreen,
                                    checkedThumbColor = MaterialTheme.colorScheme.onPrimary
                                )
                            )
                        }
                        OutlinedTextField(
                            value = settings.robotPersona,
                            onValueChange = onUpdatePersona,
                            label = { Text("Active system prompt") },
                            minLines = 2,
                            maxLines = 4,
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }

            item(key = "api_bottom") { Spacer(modifier = Modifier.height(12.dp)) }
        }
    }
}

@Composable
private fun EndpointRow(method: String, path: String, description: String) {
    val color = if (method == "POST") SignalAmber else SignalGreen
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = method,
            fontFamily = JetBrainsMonoFontFamily,
            fontWeight = FontWeight.Bold,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            modifier = Modifier
                .width(38.dp)
                .padding(top = 1.dp)
        )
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
    val statusColor = when (entry.statusCode) {
        in 200..299 -> SignalGreen
        in 400..499 -> SignalAmber
        else -> StatusError
    }
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "${entry.statusCode}",
                fontFamily = JetBrainsMonoFontFamily,
                fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.labelMedium,
                color = statusColor
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "${entry.method} ${entry.path}",
                    fontFamily = JetBrainsMonoFontFamily,
                    style = MaterialTheme.typography.labelMedium
                )
                Text(
                    text = "${entry.summary}  •  ${entry.clientIp}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Text(
                text = "${entry.latencyMs}ms",
                fontFamily = JetBrainsMonoFontFamily,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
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
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(10.dp))
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text("Background execution", style = MaterialTheme.typography.titleSmall)

            // Battery optimization status
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Battery optimization", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        text = if (batteryUnrestricted) "Unrestricted (recommended)" else "Optimized — may pause API when screen is off",
                        fontFamily = JetBrainsMonoFontFamily,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (batteryUnrestricted) SignalGreen else SignalAmber
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                OutlinedButton(
                    onClick = onOpenBatterySettings,
                    shape = RoundedCornerShape(6.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("battery_settings_button")
                ) {
                    Text(if (batteryUnrestricted) "Settings" else "Set free")
                }
            }

            // Notification permission status
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Foreground notification", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        text = if (notifGranted) "Granted" else "Needed so Android shows running status",
                        fontFamily = JetBrainsMonoFontFamily,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (notifGranted) SignalGreen else SignalAmber
                    )
                }
                if (!notifGranted) {
                    Spacer(modifier = Modifier.width(8.dp))
                    OutlinedButton(
                        onClick = onRequestNotifications,
                        shape = RoundedCornerShape(6.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("notif_permission_button")
                    ) {
                        Text("Allow")
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            // Keep CPU & Wi-Fi awake
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Keep CPU & Wi-Fi awake", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        text = "Holds WakeLock & low-latency WifiLock while API runs",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = keepAwakeLock,
                    onCheckedChange = onToggleKeepAwake,
                    colors = SwitchDefaults.colors(
                        checkedTrackColor = SignalGreen,
                        checkedThumbColor = MaterialTheme.colorScheme.onPrimary
                    ),
                    modifier = Modifier.testTag("keep_awake_switch")
                )
            }

            // Auto-start server on launch
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Auto-start API on app open", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        text = "Starts the background service automatically on launch",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = autoStartServer,
                    onCheckedChange = onToggleAutoStart,
                    colors = SwitchDefaults.colors(
                        checkedTrackColor = SignalGreen,
                        checkedThumbColor = MaterialTheme.colorScheme.onPrimary
                    ),
                    modifier = Modifier.testTag("auto_start_switch")
                )
            }

            OutlinedButton(
                onClick = onOpenAppInfo,
                shape = RoundedCornerShape(6.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("app_info_button")
            ) {
                Text("Open App Info (Battery -> Unrestricted)")
            }

            Text(
                text = "Note: On Android 15+, background dataSync services have a system time limit (6h/24h). Phone mic VAD stays foreground-only; ESP32 handles wake word.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
