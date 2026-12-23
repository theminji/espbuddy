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
import com.example.ai.GeminiNanoEngine
import com.example.audio.RobotTtsEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Foreground Service keeping the local Wi-Fi HTTP API server running reliably in the background
 * for ESP32 hardware companions.
 */
class EspBridgeForegroundService : Service() {

    companion object {
        const val ACTION_START = "com.example.action.START_ESP_BRIDGE"
        const val ACTION_STOP = "com.example.action.STOP_ESP_BRIDGE"
        const val ACTION_UPDATE_LOCKS = "com.example.action.UPDATE_ESP_LOCKS"
        const val EXTRA_PORT = "extra_port"
        const val EXTRA_KEEP_AWAKE = "extra_keep_awake"
        private const val CHANNEL_ID = "botbridge_esp_api_channel"
        private const val NOTIFICATION_ID = 4207

        fun start(context: Context, port: Int) {
            val intent = Intent(context, EspBridgeForegroundService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_PORT, port)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun updateLocks(context: Context, keepAwake: Boolean) {
            val intent = Intent(context, EspBridgeForegroundService::class.java).apply {
                action = ACTION_UPDATE_LOCKS
                putExtra(EXTRA_KEEP_AWAKE, keepAwake)
            }
            runCatching { context.startService(intent) }
        }

        fun stop(context: Context) {
            val intent = Intent(context, EspBridgeForegroundService::class.java).apply {
                action = ACTION_STOP
            }
            runCatching { context.startService(intent) }
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var server: EspLocalHttpServer? = null
    private var nanoEngine: GeminiNanoEngine? = null
    private var ttsEngine: RobotTtsEngine? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        nanoEngine = GeminiNanoEngine()
        ttsEngine = RobotTtsEngine(applicationContext)
        serviceScope.launch {
            nanoEngine?.checkStatus()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopServerAndSelf()
            return START_NOT_STICKY
        }

        if (intent?.action == ACTION_UPDATE_LOCKS) {
            val keepAwake = intent.getBooleanExtra(EXTRA_KEEP_AWAKE, BridgeStateHolder.latestSettings.keepAwakeLock)
            if (server != null) {
                if (keepAwake) acquireLocks() else releaseLocks()
            }
            return START_STICKY
        }

        val port = (intent?.getIntExtra(EXTRA_PORT, BridgeStateHolder.latestSettings.port)
            ?: BridgeStateHolder.latestSettings.port).coerceIn(1024, 65535)
        val ip = BridgeStateHolder.refreshLocalIp()

        val notification = buildNotification(ip, port)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        if (BridgeStateHolder.latestSettings.keepAwakeLock) {
            acquireLocks()
        } else {
            releaseLocks()
        }

        startHttpServer(port, ip)
        return START_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Android 15+ enforces a time limit on dataSync foreground services while backgrounded.
        BridgeStateHolder.updateServerState {
            it.copy(lastError = "Android paused the background service (time limit reached). Tap Start server to resume.")
        }
        stopServerAndSelf()
    }

    private fun acquireLocks() {
        runCatching {
            if (wakeLock == null) {
                val pm = getSystemService(PowerManager::class.java)
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BotBridge::ServerWakeLock").apply {
                    setReferenceCounted(false)
                }
            }
            if (wakeLock?.isHeld == false) {
                wakeLock?.acquire()
            }
        }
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
            if (wifiLock?.isHeld == false) {
                wifiLock?.acquire()
            }
        }
    }

    private fun releaseLocks() {
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
        runCatching {
            if (wifiLock?.isHeld == true) wifiLock?.release()
        }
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
        } catch (t: Throwable) {
            releaseLocks()
            BridgeStateHolder.updateServerState {
                it.copy(
                    isRunning = false,
                    port = port,
                    localIp = ip,
                    lastError = t.localizedMessage ?: "Failed to bind port $port"
                )
            }
            stopSelf()
        }
    }

    private fun stopServerAndSelf() {
        releaseLocks()
        runCatching { server?.stop() }
        server = null
        BridgeStateHolder.updateServerState { it.copy(isRunning = false) }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        releaseLocks()
        runCatching { server?.stop() }
        server = null
        BridgeStateHolder.updateServerState { it.copy(isRunning = false) }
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

    private fun buildNotification(ip: String, port: Int): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, EspBridgeForegroundService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText("Listening at http://$ip:$port")
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(0, getString(R.string.action_stop_server), stopIntent)
            .build()
    }
}
