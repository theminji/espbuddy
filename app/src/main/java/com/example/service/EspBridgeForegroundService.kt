package com.example.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.R
import com.example.ai.ChatPipeline
import com.example.ai.GeminiNanoEngine
import com.example.audio.RobotDspProcessor
import com.example.audio.RobotTtsEngine
import com.example.audio.VoskModelState
import com.example.audio.VoiceActivityDetector
import com.example.ble.BleConnectionState
import com.example.ble.BleGattManager
import com.example.ble.BleProtocol
import com.example.data.ChatTurn
import com.example.data.PipelineTrace
import com.example.data.RobotEmotion
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Foreground Service keeping BOTH the local Wi-Fi HTTP API server and the native BLE GATT client
 * alive reliably in the background. Either transport can run independently—BLE requires no Wi-Fi
 * or IP address.
 */
class EspBridgeForegroundService : Service() {

    companion object {
        const val ACTION_START = "com.example.action.START_ESP_BRIDGE"
        const val ACTION_STOP = "com.example.action.STOP_ESP_BRIDGE"
        const val ACTION_UPDATE_LOCKS = "com.example.action.UPDATE_ESP_LOCKS"

        const val ACTION_BLE_SCAN_START = "com.example.action.BLE_SCAN_START"
        const val ACTION_BLE_SCAN_STOP = "com.example.action.BLE_SCAN_STOP"
        const val ACTION_BLE_CONNECT = "com.example.action.BLE_CONNECT"
        const val ACTION_BLE_DISCONNECT = "com.example.action.BLE_DISCONNECT"
        const val ACTION_BLE_SEND_START = "com.example.action.BLE_SEND_START"
        const val ACTION_BLE_SEND_TEST = "com.example.action.BLE_SEND_TEST"
        const val ACTION_BLE_BOND = "com.example.action.BLE_BOND"
        const val ACTION_BLE_AUTO_RECONNECT = "com.example.action.BLE_AUTO_RECONNECT"
        const val ACTION_BLE_CLEAR_LOGS = "com.example.action.BLE_CLEAR_LOGS"
        const val ACTION_BLE_REFRESH = "com.example.action.BLE_REFRESH"
        const val ACTION_BLE_STOP_AUDIO = "com.example.action.BLE_STOP_AUDIO"
        const val ACTION_CLEAR_TIMERS = "com.example.action.CLEAR_TIMERS"

        const val EXTRA_PORT = "extra_port"
        const val EXTRA_KEEP_AWAKE = "extra_keep_awake"
        const val EXTRA_BLE_ADDRESS = "extra_ble_address"
        const val EXTRA_BLE_NAME = "extra_ble_name"
        const val EXTRA_BLE_AUTO_RECONNECT = "extra_ble_auto_reconnect"
        const val EXTRA_BLE_TEST_TEXT = "extra_ble_test_text"

        private const val CHANNEL_ID = "botbridge_esp_api_channel"
        private const val NOTIFICATION_ID = 4207

        fun start(context: Context, port: Int) {
            dispatchStart(context, Intent(context, EspBridgeForegroundService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_PORT, port)
            })
        }

        fun updateLocks(context: Context, keepAwake: Boolean) {
            sendSimpleAction(context, Intent(context, EspBridgeForegroundService::class.java).apply {
                action = ACTION_UPDATE_LOCKS
                putExtra(EXTRA_KEEP_AWAKE, keepAwake)
            })
        }

        fun stop(context: Context) {
            sendSimpleAction(context, Intent(context, EspBridgeForegroundService::class.java).apply {
                action = ACTION_STOP
            })
        }

        fun bleScanStart(context: Context) {
            dispatchStart(context, Intent(context, EspBridgeForegroundService::class.java).apply {
                action = ACTION_BLE_SCAN_START
            })
        }

        fun bleScanStop(context: Context) {
            sendSimpleAction(context, Intent(context, EspBridgeForegroundService::class.java).apply {
                action = ACTION_BLE_SCAN_STOP
            })
        }

        fun bleConnect(context: Context, address: String, name: String) {
            dispatchStart(context, Intent(context, EspBridgeForegroundService::class.java).apply {
                action = ACTION_BLE_CONNECT
                putExtra(EXTRA_BLE_ADDRESS, address)
                putExtra(EXTRA_BLE_NAME, name)
            })
        }

        fun bleDisconnect(context: Context) {
            sendSimpleAction(context, Intent(context, EspBridgeForegroundService::class.java).apply {
                action = ACTION_BLE_DISCONNECT
            })
        }

        fun bleSendStart(context: Context) {
            sendSimpleAction(context, Intent(context, EspBridgeForegroundService::class.java).apply {
                action = ACTION_BLE_SEND_START
            })
        }

        fun bleSendTestReply(context: Context, text: String) {
            sendSimpleAction(context, Intent(context, EspBridgeForegroundService::class.java).apply {
                action = ACTION_BLE_SEND_TEST
                putExtra(EXTRA_BLE_TEST_TEXT, text)
            })
        }

        fun bleRequestBond(context: Context, address: String) {
            sendSimpleAction(context, Intent(context, EspBridgeForegroundService::class.java).apply {
                action = ACTION_BLE_BOND
                putExtra(EXTRA_BLE_ADDRESS, address)
            })
        }

        fun bleSetAutoReconnect(context: Context, enabled: Boolean) {
            sendSimpleAction(context, Intent(context, EspBridgeForegroundService::class.java).apply {
                action = ACTION_BLE_AUTO_RECONNECT
                putExtra(EXTRA_BLE_AUTO_RECONNECT, enabled)
            })
        }

        fun bleClearLogs(context: Context) {
            sendSimpleAction(context, Intent(context, EspBridgeForegroundService::class.java).apply {
                action = ACTION_BLE_CLEAR_LOGS
            })
        }

        fun bleRefreshStatus(context: Context) {
            sendSimpleAction(context, Intent(context, EspBridgeForegroundService::class.java).apply {
                action = ACTION_BLE_REFRESH
            })
        }

        fun bleSendStopAudio(context: Context) {
            sendSimpleAction(context, Intent(context, EspBridgeForegroundService::class.java).apply {
                action = ACTION_BLE_STOP_AUDIO
            })
        }

        private fun dispatchStart(context: Context, intent: Intent) {
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }
        }

        private fun sendSimpleAction(context: Context, intent: Intent) {
            runCatching { context.startService(intent) }
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var server: EspLocalHttpServer? = null
    private var nanoEngine: GeminiNanoEngine? = null
    private var ttsEngine: RobotTtsEngine? = null
    private var bleManager: BleGattManager? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var inForeground = false

    override fun onCreate() {
        super.onCreate()
        BridgeStateHolder.ensureStoreInitialized(applicationContext)
        createNotificationChannel()
        val nano = GeminiNanoEngine().also { nanoEngine = it }
        ttsEngine = RobotTtsEngine(applicationContext)
        val ble = BleGattManager(
            context = applicationContext,
            scope = serviceScope,
            onPromptReceived = ::handleBlePrompt,
            onBinaryReceived = ::handleBleAudioUplink
        ).also { bleManager = it }

        val vosk = BridgeStateHolder.getVoskEngine(applicationContext)
        BridgeStateHolder.getTimerManager(applicationContext)

        ble.setAutoReconnect(BridgeStateHolder.latestSettings.bleAutoReconnect)
        ble.updateTargetFromSettings(
            BridgeStateHolder.latestSettings.bleLastDeviceAddress,
            BridgeStateHolder.latestSettings.bleLastDeviceName
        )

        serviceScope.launch {
            nano.checkStatus()
        }
        serviceScope.launch {
            if (vosk.isInstalled()) vosk.ensureLoaded()
        }
        serviceScope.launch {
            ble.uiState.collect { state ->
                BridgeStateHolder.updateBleState(state)
                if (inForeground) {
                    updateNotification()
                }
            }
        }
        serviceScope.launch {
            BridgeStateHolder.activeTimers.collect {
                if (inForeground) updateNotification()
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action ?: ACTION_START
        val ble = bleManager ?: return START_NOT_STICKY

        when (action) {
            ACTION_STOP -> {
                stopHttpServerOnly()
                maybeStopSelf()
                return START_NOT_STICKY
            }

            ACTION_UPDATE_LOCKS -> {
                val keepAwake = intent?.getBooleanExtra(EXTRA_KEEP_AWAKE, BridgeStateHolder.latestSettings.keepAwakeLock)
                    ?: BridgeStateHolder.latestSettings.keepAwakeLock
                syncLocks(keepAwake)
                return START_STICKY
            }

            ACTION_BLE_SCAN_START -> {
                ensureForeground(wantConnectedDevice = true, wantDataSync = server != null)
                ble.startScan()
                syncLocks(BridgeStateHolder.latestSettings.keepAwakeLock)
                return START_STICKY
            }

            ACTION_BLE_SCAN_STOP -> {
                ble.stopScan()
                maybeStopSelf()
                return START_STICKY
            }

            ACTION_BLE_CONNECT -> {
                val addr = intent?.getStringExtra(EXTRA_BLE_ADDRESS).orEmpty()
                val name = intent?.getStringExtra(EXTRA_BLE_NAME)
                if (addr.isNotBlank()) {
                    ensureForeground(wantConnectedDevice = true, wantDataSync = server != null)
                    ble.connect(addr, name)
                    syncLocks(BridgeStateHolder.latestSettings.keepAwakeLock)
                }
                return START_STICKY
            }

            ACTION_BLE_DISCONNECT -> {
                ble.disconnect()
                syncLocks(BridgeStateHolder.latestSettings.keepAwakeLock)
                maybeStopSelf()
                return START_NOT_STICKY
            }

            ACTION_BLE_SEND_START -> {
                serviceScope.launch { ble.sendRawCommand(BleProtocol.START_COMMAND) }
                return START_STICKY
            }

            ACTION_BLE_SEND_TEST -> {
                val text = intent?.getStringExtra(EXTRA_BLE_TEST_TEXT).orEmpty()
                if (text.isNotBlank()) {
                    serviceScope.launch { ble.sendResponseText(text) }
                }
                return START_STICKY
            }

            ACTION_BLE_BOND -> {
                val addr = intent?.getStringExtra(EXTRA_BLE_ADDRESS).orEmpty()
                if (addr.isNotBlank()) ble.requestBond(addr)
                return START_STICKY
            }

            ACTION_BLE_AUTO_RECONNECT -> {
                val enabled = intent?.getBooleanExtra(EXTRA_BLE_AUTO_RECONNECT, true) ?: true
                ble.setAutoReconnect(enabled)
                return START_STICKY
            }

            ACTION_BLE_CLEAR_LOGS -> {
                ble.clearLogs()
                return START_STICKY
            }

            ACTION_BLE_REFRESH -> {
                ble.refreshAdapterStatus()
                return START_STICKY
            }

            ACTION_BLE_STOP_AUDIO -> {
                serviceScope.launch { ble.sendStopAudioCommand() }
                return START_STICKY
            }

            ACTION_CLEAR_TIMERS -> {
                BridgeStateHolder.clearAllTimers(applicationContext)
                if (inForeground) updateNotification()
                return START_STICKY
            }

            else -> {
                val port = (intent?.getIntExtra(EXTRA_PORT, BridgeStateHolder.latestSettings.port)
                    ?: BridgeStateHolder.latestSettings.port).coerceIn(1024, 65535)
                val ip = BridgeStateHolder.refreshLocalIp()
                ensureForeground(wantConnectedDevice = isBleActive(), wantDataSync = true)
                startHttpServer(port, ip)
                syncLocks(BridgeStateHolder.latestSettings.keepAwakeLock)
                return START_STICKY
            }
        }
    }

    /**
     * Handles incoming UTF-8 prompts from ESP32-C3 TX notifications using the exact same
     * tool-routing + Gemini Nano logic as HTTP POST /api/chat, skipping TTS/audio generation
     * for low-latency text-only BLE responses.
     */
    private fun handleBlePrompt(prompt: String) {
        val ble = bleManager ?: return
        val nano = nanoEngine ?: return
        val settings = BridgeStateHolder.latestSettings

        serviceScope.launch(Dispatchers.IO) {
            ble.setProcessingPrompt(true, prompt)
            BridgeStateHolder.updateDisplayFromText(
                text = prompt,
                emotion = RobotEmotion.THINKING,
                style = settings.displayStyle,
                source = "BLE-RX"
            )

            val result = ChatPipeline.runChatText(
                appContext = applicationContext,
                nanoEngine = nano,
                settings = settings,
                inputText = prompt,
                ttsOnly = false,
                source = "ESP32-BLE"
            )

            val replyText = if (result.errorMessage != null) {
                ble.addLlmLog("Fallback reply: ${result.errorMessage}")
                "Gemini Nano unavailable"
            } else {
                val toolTag = if (result.toolCalls.isNotEmpty()) "${result.toolCalls.size} tool(s)" else "no tools"
                val tag = if (result.usedGeminiNano) "${result.toolMode} • $toolTag" else "fallback"
                ble.addLlmLog("[$tag ${result.llmMs}ms] \"${result.replyText.take(60)}\"")
                result.replyText
            }

            // Save final reply in shared conversation history alongside all saved tool calls.
            BridgeStateHolder.appendConversationTurn(
                applicationContext,
                ChatTurn(
                    id = UUID.randomUUID().toString().take(8),
                    role = ChatTurn.Role.ROBOT,
                    text = replyText,
                    emotion = RobotEmotion.fromText(replyText),
                    source = "ESP32-BLE",
                    toolCalls = result.toolCalls,
                    trace = PipelineTrace(
                        llmMs = result.llmMs,
                        engineLabel = if (result.usedGeminiNano) "Agent • ${result.toolMode}" else "BLE fallback",
                        toolUsed = result.toolUsed,
                        toolCallCount = result.toolCalls.size,
                        toolMode = result.toolMode
                    )
                )
            )

            // Only the final plain-text answer is sent over BLE RX to the ESP32.
            val oledAscii = BleProtocol.toOledAscii(replyText)
            BridgeStateHolder.updateDisplayFromText(
                text = oledAscii,
                emotion = RobotEmotion.fromText(replyText),
                style = settings.displayStyle,
                speaking = false,
                source = "BLE"
            )

            val shouldStreamDownlink = settings.bleStreamAudioDownlink
            if (shouldStreamDownlink) {
                val tts = ttsEngine
                if (tts != null) {
                    val synth = runCatching {
                        tts.synthesize(
                            text = replyText,
                            params = settings.dspParams,
                            preprocessText = settings.preprocessTtsText
                        )
                    }.getOrNull()
                    if (synth != null) {
                        val pcmBytes = stripWavHeader(synth.audio.wavBytes)
                        if (pcmBytes.isNotEmpty()) {
                            ble.sendAudioDownlink(pcmBytes)
                        }
                    }
                }
            }

            ble.sendResponseText(oledAscii)
            if (settings.autoFollowUp && ble.uiState.value.isConnected) {
                ble.sendListenFollowUpCommand()
                BridgeStateHolder.updateDisplayFromText(
                    text = "Listening for follow-up...",
                    emotion = RobotEmotion.LISTENING,
                    style = settings.displayStyle,
                    listening = true,
                    source = "BLE"
                )
            }
            ble.setProcessingPrompt(false)
        }
    }

    private fun handleBleAudioUplink(rawPcmBytes: ByteArray) {
        val ble = bleManager ?: return
        val settings = BridgeStateHolder.latestSettings
        val vosk = BridgeStateHolder.getVoskEngine(applicationContext)
        serviceScope.launch(Dispatchers.IO) {
            val vadReport = VoiceActivityDetector.analyzeAudioBuffer(rawPcmBytes, settings.vadConfig)
            if (!vadReport.speechDetected) {
                ble.addLlmLog("BLE PCM ignored (no speech detected)")
                return@launch
            }
            if (!vosk.isInstalled()) {
                ble.addLlmLog("BLE PCM received (${rawPcmBytes.size}B) — install Vosk model in Voice Lab")
                return@launch
            }
            ble.setProcessingPrompt(true, "Transcribing BLE audio...")
            val asrRes = vosk.transcribePcmOrWav(rawPcmBytes, settings.vadConfig.sampleRate)
            val transcript = asrRes.getOrNull()?.trim().orEmpty()
            if (transcript.isNotEmpty()) {
                ble.recordLastAsr(transcript)
                handleBlePrompt(transcript)
            } else {
                ble.addLlmLog("BLE offline ASR returned empty transcript")
                ble.setProcessingPrompt(false)
            }
        }
    }

    private fun stripWavHeader(wavBytes: ByteArray): ByteArray {
        if (wavBytes.size <= 44) return ByteArray(0)
        return if (wavBytes[0] == 'R'.code.toByte() && wavBytes[1] == 'I'.code.toByte()) {
            wavBytes.copyOfRange(44, wavBytes.size)
        } else wavBytes
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Android 15+ enforces a time limit on dataSync foreground services while backgrounded.
        // Stop ONLY the HTTP server on DATA_SYNC timeout so BLE (connectedDevice) + timers stay alive!
        val isDataSyncTimeout = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            (fgsType and ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) != 0
        val isConnectedDeviceTimeout = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            (fgsType and ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE) != 0

        if (isDataSyncTimeout && !isConnectedDeviceTimeout) {
            BridgeStateHolder.updateServerState {
                it.copy(lastError = "Android paused HTTP dataSync (time limit). BLE stays active — tap Start Server to resume HTTP.")
            }
            stopHttpServerOnly()
            if (isBleActive()) {
                ensureForeground(wantConnectedDevice = true, wantDataSync = false)
                updateNotification()
            } else {
                maybeStopSelf()
            }
            return
        }

        BridgeStateHolder.updateServerState {
            it.copy(lastError = "Android paused background service (time limit reached). Tap Start to resume.")
        }
        stopHttpServerOnly()
        if (isBleActive()) {
            bleManager?.disconnect()
        }
        maybeStopSelf()
    }

    private fun isBleActive(): Boolean {
        val s = bleManager?.uiState?.value ?: return false
        return s.isScanning ||
            s.isConnected ||
            s.connectionState == BleConnectionState.CONNECTING ||
            s.connectionState == BleConnectionState.WAITING_RECONNECT
    }

    private fun ensureForeground(wantConnectedDevice: Boolean, wantDataSync: Boolean) {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            var fgsType = 0
            if (wantDataSync) fgsType = fgsType or ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            if (wantConnectedDevice && BleGattManager.hasConnectPermission(this)) {
                fgsType = fgsType or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            }
            if (fgsType == 0) fgsType = ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            runCatching {
                startForeground(NOTIFICATION_ID, notification, fgsType)
                inForeground = true
            }.onFailure {
                // Fallback to dataSync if Android denies connectedDevice without runtime permission
                runCatching {
                    startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
                    inForeground = true
                }
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val fgsType = if (wantDataSync) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            startForeground(NOTIFICATION_ID, notification, fgsType)
            inForeground = true
        } else {
            startForeground(NOTIFICATION_ID, notification)
            inForeground = true
        }
    }

    private fun syncLocks(keepAwake: Boolean) {
        val needCpuLock = keepAwake && (server != null || isBleActive())
        val needWifiLock = keepAwake && server != null

        if (needCpuLock) {
            runCatching {
                if (wakeLock == null) {
                    val pm = getSystemService(PowerManager::class.java)
                    wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BotBridge::ServerWakeLock").apply {
                        setReferenceCounted(false)
                    }
                }
                if (wakeLock?.isHeld == false) wakeLock?.acquire()
            }
        } else {
            runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        }

        if (needWifiLock) {
            runCatching {
                if (wifiLock == null) {
                    val wm = applicationContext.getSystemService(WifiManager::class.java)
                    @Suppress("DEPRECATION")
                    val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                    } else {
                        WifiManager.WIFI_MODE_FULL_HIGH_PERF
                    }
                    wifiLock = wm.createWifiLock(mode, "BotBridge::ServerWifiLock").apply {
                        setReferenceCounted(false)
                    }
                }
                if (wifiLock?.isHeld == false) wifiLock?.acquire()
            }
        } else {
            runCatching { if (wifiLock?.isHeld == true) wifiLock?.release() }
        }
    }

    private fun releaseAllLocks() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        runCatching { if (wifiLock?.isHeld == true) wifiLock?.release() }
    }

    private fun startHttpServer(port: Int, ip: String) {
        runCatching { server?.stop() }
        val nano = nanoEngine ?: GeminiNanoEngine().also { nanoEngine = it }
        val tts = ttsEngine ?: RobotTtsEngine(applicationContext).also { ttsEngine = it }
        try {
            val newServer = EspLocalHttpServer(applicationContext, port, nano, tts)
            newServer.start(fi.iki.elonen.NanoHTTPD.SOCKET_READ_TIMEOUT, false)
            server = newServer
            BridgeStateHolder.updateServerState {
                it.copy(
                    isRunning = true,
                    port = port,
                    localIp = ip,
                    startedAtMs = System.currentTimeMillis(),
                    lastError = null,
                    nanoStatusLabel = nano.statusCodeLabel()
                )
            }
            updateNotification()
        } catch (t: Throwable) {
            BridgeStateHolder.updateServerState {
                it.copy(
                    isRunning = false,
                    port = port,
                    localIp = ip,
                    lastError = t.localizedMessage ?: "Failed to bind port $port"
                )
            }
            maybeStopSelf()
        }
    }

    private fun stopHttpServerOnly() {
        runCatching { server?.stop() }
        server = null
        BridgeStateHolder.updateServerState { it.copy(isRunning = false) }
        syncLocks(BridgeStateHolder.latestSettings.keepAwakeLock)
        if (inForeground) updateNotification()
    }

    private fun maybeStopSelf() {
        if (server == null && !isBleActive()) {
            releaseAllLocks()
            stopForeground(STOP_FOREGROUND_REMOVE)
            inForeground = false
            stopSelf()
        }
    }

    override fun onDestroy() {
        releaseAllLocks()
        runCatching { server?.stop() }
        server = null
        BridgeStateHolder.updateServerState { it.copy(isRunning = false) }
        bleManager?.release()
        bleManager = null
        ttsEngine?.shutdown()
        nanoEngine?.close()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notification_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.notification_channel_desc)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun updateNotification() {
        runCatching {
            val manager = getSystemService(NotificationManager::class.java)
            manager.notify(NOTIFICATION_ID, buildNotification())
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopHttpIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, EspBridgeForegroundService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopBleIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, EspBridgeForegroundService::class.java).apply { action = ACTION_BLE_DISCONNECT },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val clearTimersIntent = PendingIntent.getService(
            this,
            3,
            Intent(this, EspBridgeForegroundService::class.java).apply { action = ACTION_CLEAR_TIMERS },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val srv = BridgeStateHolder.serverState.value
        val ble = bleManager?.uiState?.value
        val voskReady = BridgeStateHolder.getVoskEngine(applicationContext).state.value is VoskModelState.Ready
        val timersCount = BridgeStateHolder.activeTimers.value.size
        val parts = buildList {
            if (server != null) add("HTTP :${srv.port}")
            if (ble != null && isBleActive()) {
                val dev = ble.targetDeviceName ?: BleProtocol.DEVICE_NAME
                add("BLE: ${ble.connectionState.label} ($dev)")
            }
            if (voskReady) add("Vosk")
            if (timersCount > 0) add("$timersCount timer${if (timersCount == 1) "" else "s"}")
        }
        val contentText = parts.joinToString("  •  ").ifBlank { getString(R.string.notification_idle_body) }

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(contentText)
            .setOngoing(true)
            .setContentIntent(openIntent)

        if (server != null) {
            builder.addAction(0, getString(R.string.action_stop_server), stopHttpIntent)
        }
        if (ble != null && isBleActive()) {
            builder.addAction(0, getString(R.string.action_disconnect_ble), stopBleIntent)
        }
        if (timersCount > 0) {
            builder.addAction(0, getString(R.string.action_clear_timers), clearTimersIntent)
        }
        return builder.build()
    }
}
