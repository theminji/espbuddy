package com.example.ble

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

/**
 * Native Android BLE central / GATT client for BotBridge-Robot (ESP32-C3).
 *
 * Strictly uses Bluetooth Low Energy (no Classic/SPP). All writes are serialized through
 * [opMutex] + callback-backed [CompletableDeferred] so `START\n` waits for CCCD subscription
 * and every <=20-byte response chunk waits for `onCharacteristicWrite` before sending the next.
 */
@SuppressLint("MissingPermission")
class BleGattManager(
    private val context: Context,
    private val scope: CoroutineScope,
    private val onPromptReceived: (String) -> Unit,
    private val onBinaryReceived: ((ByteArray) -> Unit)? = null
) : BleTransport {

    companion object {
        private const val MAX_LOGS = 80
        private const val SCAN_TIMEOUT_MS = 25_000L
        private const val GATT_OP_TIMEOUT_MS = 6_000L
        private const val RECONNECT_DELAY_MS = 1_500L
        private const val START_WRITE_MAX_RETRIES = 2

        fun requiredPermissions(): Array<String> {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                arrayOf(
                    Manifest.permission.BLUETOOTH_SCAN,
                    Manifest.permission.BLUETOOTH_CONNECT
                )
            } else {
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
            }
        }

        fun hasScanPermission(context: Context): Boolean {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_SCAN) ==
                    PackageManager.PERMISSION_GRANTED
            } else {
                ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
                    PackageManager.PERMISSION_GRANTED
            }
        }

        fun hasConnectPermission(context: Context): Boolean {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) ==
                    PackageManager.PERMISSION_GRANTED
            } else {
                true
            }
        }
    }

    private val bluetoothManager: BluetoothManager? =
        context.getSystemService(BluetoothManager::class.java)
    private val adapter: BluetoothAdapter?
        get() = bluetoothManager?.adapter
    private val scanner: BluetoothLeScanner?
        get() = adapter?.bluetoothLeScanner

    private val _uiState = MutableStateFlow(BleUiState())
    val uiState: StateFlow<BleUiState> = _uiState.asStateFlow()

    private val opMutex = Mutex()
    private val rxBufferLock = Any()
    private val rxBuffer = ByteArrayOutputStream()
    private val pcmBufferLock = Any()
    private val pcmBuffer = ByteArrayOutputStream()
    @Volatile
    private var inPcmStream = false
    private val MAX_PCM_BUFFER_BYTES = 4 * 1024 * 1024

    @Volatile
    private var gatt: BluetoothGatt? = null
    @Volatile
    private var rxChar: BluetoothGattCharacteristic? = null
    @Volatile
    private var txChar: BluetoothGattCharacteristic? = null
    @Volatile
    private var userRequestedDisconnect = false
    @Volatile
    private var autoReconnectEnabled = true
    @Volatile
    private var lastAddress: String? = null
    @Volatile
    private var lastName: String? = null
    @Volatile
    private var pendingDescriptorWrite: CompletableDeferred<Boolean>? = null
    @Volatile
    private var pendingCharWrite: CompletableDeferred<Boolean>? = null

    private var scanTimeoutJob: Job? = null
    private var reconnectJob: Job? = null
    private var rxFlushJob: Job? = null
    private var receiverRegistered = false

    private val systemReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            when (intent?.action) {
                BluetoothAdapter.ACTION_STATE_CHANGED -> {
                    val btState = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
                    val enabled = btState == BluetoothAdapter.STATE_ON
                    _uiState.update { it.copy(isBluetoothEnabled = enabled) }
                    if (!enabled) {
                        addLog(BleLogDirection.SYS, "Bluetooth adapter turned off")
                        stopScan()
                        closeGattOnly()
                        _uiState.update {
                            it.copy(
                                connectionState = BleConnectionState.BLUETOOTH_OFF,
                                statusDetail = "Turn on Bluetooth to connect",
                                startSent = false
                            )
                        }
                    } else if (autoReconnectEnabled && !userRequestedDisconnect && lastAddress != null) {
                        addLog(BleLogDirection.SYS, "Bluetooth re-enabled — resuming reconnect")
                        scheduleReconnect(lastAddress!!, lastName)
                    } else {
                        refreshAdapterStatus()
                    }
                }

                BluetoothDevice.ACTION_BOND_STATE_CHANGED -> {
                    val device = getParcelableDevice(intent) ?: return
                    val bond = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.BOND_NONE)
                    val addr = runCatching { device.address }.getOrNull() ?: return
                    _uiState.update { cur ->
                        val updatedList = cur.discoveredDevices.map {
                            if (it.address == addr) it.copy(bondState = bond) else it
                        }
                        cur.copy(
                            discoveredDevices = updatedList,
                            bondState = if (cur.targetDeviceAddress == addr) bond else cur.bondState
                        )
                    }
                    val bondLabel = when (bond) {
                        BluetoothDevice.BOND_BONDED -> "bonded"
                        BluetoothDevice.BOND_BONDING -> "bonding"
                        else -> "unbonded"
                    }
                    addLog(BleLogDirection.SYS, "Bond state for $addr: $bondLabel")
                }
            }
        }
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            handleScanResult(result)
        }

        override fun onBatchScanResults(results: MutableList<ScanResult>) {
            results.forEach(::handleScanResult)
        }

        override fun onScanFailed(errorCode: Int) {
            val msg = "BLE scan failed (code $errorCode)"
            addLog(BleLogDirection.ERR, msg)
            _uiState.update {
                it.copy(
                    isScanning = false,
                    connectionState = if (it.isConnected) it.connectionState else BleConnectionState.ERROR,
                    statusDetail = msg,
                    lastError = msg
                )
            }
        }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            val devAddr = runCatching { gatt.device.address }.getOrNull().orEmpty()
            val devName = safeDeviceName(gatt.device) ?: lastName ?: BleProtocol.DEVICE_NAME

            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                reconnectJob?.cancel()
                val bond = if (hasConnectPermission(context)) {
                    runCatching { gatt.device.bondState }.getOrDefault(BluetoothDevice.BOND_NONE)
                } else BluetoothDevice.BOND_NONE

                addLog(BleLogDirection.SYS, "Connected to $devName ($devAddr) — discovering services")
                _uiState.update {
                    it.copy(
                        connectionState = BleConnectionState.DISCOVERING,
                        statusDetail = "Discovering GATT services on $devName",
                        targetDeviceAddress = devAddr,
                        targetDeviceName = devName,
                        bondState = bond,
                        startSent = false,
                        lastError = null
                    )
                }
                if (hasConnectPermission(context)) {
                    val ok = gatt.discoverServices()
                    if (!ok) {
                        addLog(BleLogDirection.ERR, "discoverServices() returned false")
                    }
                }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                cancelPendingOps()
                rxChar = null
                txChar = null
                clearRxBuffer()
                closeGattOnly()

                if (!userRequestedDisconnect && autoReconnectEnabled && devAddr.isNotBlank()) {
                    addLog(BleLogDirection.SYS, "Disconnected (status=$status) — waiting for reconnect")
                    _uiState.update {
                        it.copy(
                            connectionState = BleConnectionState.WAITING_RECONNECT,
                            statusDetail = "Waiting for $devName to return in range",
                            startSent = false
                        )
                    }
                    scheduleReconnect(devAddr, devName)
                } else {
                    addLog(BleLogDirection.SYS, "Disconnected (status=$status)")
                    _uiState.update {
                        it.copy(
                            connectionState = BleConnectionState.DISCONNECTED,
                            statusDetail = "Disconnected",
                            startSent = false
                        )
                    }
                }
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                val msg = "Service discovery failed (status=$status)"
                addLog(BleLogDirection.ERR, msg)
                _uiState.update {
                    it.copy(
                        connectionState = BleConnectionState.ERROR,
                        statusDetail = msg,
                        lastError = msg
                    )
                }
                return
            }

            val service = gatt.getService(BleProtocol.SERVICE_UUID)
            if (service == null) {
                val msg = "BLE service ${BleProtocol.SERVICE_UUID} not found"
                addLog(BleLogDirection.ERR, msg)
                _uiState.update {
                    it.copy(
                        connectionState = BleConnectionState.ERROR,
                        statusDetail = msg,
                        lastError = msg
                    )
                }
                return
            }

            val rx = service.getCharacteristic(BleProtocol.RX_CHAR_UUID)
            val tx = service.getCharacteristic(BleProtocol.TX_CHAR_UUID)
            if (rx == null || tx == null) {
                val msg = "Missing RX/TX characteristics on BotBridge service"
                addLog(BleLogDirection.ERR, msg)
                _uiState.update {
                    it.copy(
                        connectionState = BleConnectionState.ERROR,
                        statusDetail = msg,
                        lastError = msg
                    )
                }
                return
            }

            rxChar = rx
            txChar = tx

            _uiState.update {
                it.copy(
                    connectionState = BleConnectionState.SUBSCRIBING,
                    statusDetail = "Subscribing to TX notifications..."
                )
            }

            // Run CCCD subscription + START\n write sequentially on IO scope, never blocking callback thread.
            scope.launch(Dispatchers.IO) {
                val subscribed = subscribeToTxNotifications(gatt, tx)
                if (!subscribed) {
                    val msg = "Failed to subscribe to TX notifications"
                    addLog(BleLogDirection.ERR, msg)
                    _uiState.update {
                        it.copy(
                            connectionState = BleConnectionState.ERROR,
                            statusDetail = msg,
                            lastError = msg
                        )
                    }
                    return@launch
                }

                addLog(BleLogDirection.SYS, "TX notifications enabled")
                _uiState.update {
                    it.copy(
                        connectionState = BleConnectionState.READY,
                        statusDetail = "Connected — sending START handshake",
                        lastError = null
                    )
                }

                // Exact test protocol step 3: write START\n to RX as a single write after CCCD succeeds.
                var startOk = false
                repeat(START_WRITE_MAX_RETRIES) { attempt ->
                    if (!startOk) {
                        if (attempt > 0) delay(150L)
                        startOk = sendRawCommand(BleProtocol.START_COMMAND)
                    }
                }
                _uiState.update {
                    it.copy(
                        startSent = startOk,
                        statusDetail = if (startOk) {
                            "Ready — START\\n sent, waiting for robot prompt"
                        } else {
                            "Connected (START\\n write failed)"
                        }
                    )
                }
            }
        }

        override fun onDescriptorWrite(
            gatt: BluetoothGatt,
            descriptor: BluetoothGattDescriptor,
            status: Int
        ) {
            if (descriptor.uuid == BleProtocol.CCCD_UUID) {
                pendingDescriptorWrite?.complete(status == BluetoothGatt.GATT_SUCCESS)
            }
        }

        override fun onCharacteristicWrite(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            if (characteristic.uuid == BleProtocol.RX_CHAR_UUID) {
                pendingCharWrite?.complete(status == BluetoothGatt.GATT_SUCCESS)
            }
        }

        // API 33+ callback receiving the byte array directly
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray
        ) {
            if (characteristic.uuid == BleProtocol.TX_CHAR_UUID) {
                handleIncomingTxBytes(value)
            }
        }

        // Pre-API 33 fallback
        @Deprecated("Deprecated in Java")
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic
        ) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU &&
                characteristic.uuid == BleProtocol.TX_CHAR_UUID
            ) {
                @Suppress("DEPRECATION")
                val value = characteristic.value ?: return
                handleIncomingTxBytes(value)
            }
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                _uiState.update { it.copy(negotiatedMtu = mtu) }
                addLog(BleLogDirection.SYS, "MTU changed to $mtu bytes (TX chunks remain <=20B)")
            }
        }
    }

    init {
        registerSystemReceiver()
        refreshAdapterStatus()
    }

    fun refreshAdapterStatus() {
        val btAdapter = adapter
        val hasLe = context.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)
        val enabled = btAdapter?.isEnabled == true
        val hasPerm = hasScanPermission(context) && hasConnectPermission(context)
        _uiState.update { cur ->
            val nextState = when {
                !hasLe || btAdapter == null -> BleConnectionState.ERROR
                !hasPerm -> BleConnectionState.PERMISSION_REQUIRED
                !enabled -> BleConnectionState.BLUETOOTH_OFF
                cur.connectionState == BleConnectionState.PERMISSION_REQUIRED ||
                    cur.connectionState == BleConnectionState.BLUETOOTH_OFF -> BleConnectionState.DISCONNECTED
                else -> cur.connectionState
            }
            cur.copy(
                isBluetoothAvailable = hasLe && btAdapter != null,
                isBluetoothEnabled = enabled,
                connectionState = nextState
            )
        }
    }

    override fun startScan() {
        refreshAdapterStatus()
        if (!hasScanPermission(context) || !hasConnectPermission(context)) {
            val msg = "Grant Bluetooth permissions to scan for ${BleProtocol.DEVICE_NAME}"
            addLog(BleLogDirection.ERR, msg)
            _uiState.update {
                it.copy(
                    connectionState = BleConnectionState.PERMISSION_REQUIRED,
                    statusDetail = msg,
                    lastError = msg
                )
            }
            return
        }
        val btAdapter = adapter
        if (btAdapter == null || !btAdapter.isEnabled) {
            val msg = "Bluetooth is turned off"
            _uiState.update {
                it.copy(
                    connectionState = BleConnectionState.BLUETOOTH_OFF,
                    statusDetail = msg,
                    isScanning = false
                )
            }
            return
        }

        val leScanner = scanner
        if (leScanner == null) {
            addLog(BleLogDirection.ERR, "BLE scanner unavailable")
            return
        }

        stopScan()

        val filter = ScanFilter.Builder()
            .setServiceUuid(ParcelUuid(BleProtocol.SERVICE_UUID))
            .build()
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()

        runCatching {
            leScanner.startScan(listOf(filter), settings, scanCallback)
            addLog(BleLogDirection.SYS, "Scanning for service ${BleProtocol.SERVICE_UUID}")
            _uiState.update {
                it.copy(
                    isScanning = true,
                    connectionState = if (it.isConnected) it.connectionState else BleConnectionState.SCANNING,
                    statusDetail = "Scanning for ${BleProtocol.DEVICE_NAME}...",
                    lastError = null
                )
            }
            scanTimeoutJob?.cancel()
            scanTimeoutJob = scope.launch {
                delay(SCAN_TIMEOUT_MS)
                stopScan()
            }
        }.onFailure { err ->
            val msg = "Scan start error: ${err.localizedMessage}"
            addLog(BleLogDirection.ERR, msg)
            _uiState.update {
                it.copy(
                    isScanning = false,
                    connectionState = BleConnectionState.ERROR,
                    statusDetail = msg,
                    lastError = msg
                )
            }
        }
    }

    override fun stopScan() {
        scanTimeoutJob?.cancel()
        scanTimeoutJob = null
        if (_uiState.value.isScanning && hasScanPermission(context)) {
            runCatching { scanner?.stopScan(scanCallback) }
        }
        _uiState.update { cur ->
            cur.copy(
                isScanning = false,
                connectionState = if (cur.connectionState == BleConnectionState.SCANNING) {
                    BleConnectionState.DISCONNECTED
                } else cur.connectionState,
                statusDetail = if (cur.connectionState == BleConnectionState.SCANNING) {
                    if (cur.discoveredDevices.isEmpty()) "No matching robot found" else "Scan complete — tap device to connect"
                } else cur.statusDetail
            )
        }
    }

    override fun connect(address: String, deviceName: String?) {
        stopScan()
        userRequestedDisconnect = false
        lastAddress = address
        lastName = deviceName ?: lastName ?: BleProtocol.DEVICE_NAME
        connectInternal(address, lastName, autoConnect = false)
    }

    private fun connectInternal(address: String, deviceName: String?, autoConnect: Boolean) {
        if (!hasConnectPermission(context)) {
            _uiState.update {
                it.copy(
                    connectionState = BleConnectionState.PERMISSION_REQUIRED,
                    statusDetail = "Bluetooth Connect permission required"
                )
            }
            return
        }
        val btAdapter = adapter
        if (btAdapter == null || !btAdapter.isEnabled) {
            _uiState.update {
                it.copy(
                    connectionState = BleConnectionState.BLUETOOTH_OFF,
                    statusDetail = "Bluetooth is turned off"
                )
            }
            return
        }

        val device = runCatching { btAdapter.getRemoteDevice(address) }.getOrNull()
        if (device == null) {
            addLog(BleLogDirection.ERR, "Invalid BLE address: $address")
            return
        }

        closeGattOnly()
        val label = deviceName ?: safeDeviceName(device) ?: BleProtocol.DEVICE_NAME
        val bond = runCatching { device.bondState }.getOrDefault(BluetoothDevice.BOND_NONE)
        addLog(
            BleLogDirection.SYS,
            if (autoConnect) "Auto-reconnecting to $label ($address)" else "Connecting to $label ($address)"
        )
        _uiState.update {
            it.copy(
                connectionState = if (autoConnect) BleConnectionState.WAITING_RECONNECT else BleConnectionState.CONNECTING,
                statusDetail = if (autoConnect) "Waiting for $label..." else "Connecting to $label...",
                targetDeviceAddress = address,
                targetDeviceName = label,
                bondState = bond,
                startSent = false,
                lastError = null
            )
        }

        gatt = device.connectGatt(
            context,
            autoConnect,
            gattCallback,
            BluetoothDevice.TRANSPORT_LE
        )
    }

    override fun disconnect() {
        userRequestedDisconnect = true
        reconnectJob?.cancel()
        stopScan()
        cancelPendingOps()
        clearRxBuffer()
        val active = gatt
        if (active != null && hasConnectPermission(context)) {
            runCatching { active.disconnect() }
        }
        closeGattOnly()
        rxChar = null
        txChar = null
        addLog(BleLogDirection.SYS, "Disconnected by user")
        _uiState.update {
            it.copy(
                connectionState = BleConnectionState.DISCONNECTED,
                statusDetail = "Disconnected",
                startSent = false
            )
        }
    }

    override fun setAutoReconnect(enabled: Boolean) {
        autoReconnectEnabled = enabled
        _uiState.update { it.copy(autoReconnect = enabled) }
        if (!enabled) reconnectJob?.cancel()
    }

    override fun requestBond(address: String): Boolean {
        if (!hasConnectPermission(context)) return false
        val device = runCatching { adapter?.getRemoteDevice(address) }.getOrNull() ?: return false
        return runCatching {
            val started = device.createBond()
            addLog(
                BleLogDirection.SYS,
                if (started) "Bonding requested for $address" else "Bonding already active or unsupported"
            )
            started
        }.getOrDefault(false)
    }

    override suspend fun sendRawCommand(command: String): Boolean {
        val bytes = command.toByteArray(StandardCharsets.UTF_8)
        val ok = writeRxAndAwait(bytes)
        val printable = command.replace("\n", "\\n").replace("\r", "\\r")
        addLog(
            if (ok) BleLogDirection.TX else BleLogDirection.ERR,
            if (ok) "Sent \"$printable\"" else "Failed to send \"$printable\"",
            bytes.size
        )
        return ok
    }

    override suspend fun sendResponseText(replyText: String): Int {
        val ascii = BleProtocol.toOledAscii(replyText)
        val chunks = BleProtocol.chunkAsciiWithNewline(ascii, BleProtocol.MAX_CHUNK_BYTES)
        var sentCount = 0
        for (chunk in chunks) {
            val ok = writeRxAndAwait(chunk)
            if (!ok) {
                addLog(BleLogDirection.ERR, "RX write aborted at chunk ${sentCount + 1}/${chunks.size}", chunk.size)
                break
            }
            sentCount++
        }
        val preview = ascii.take(64)
        addLog(
            BleLogDirection.TX,
            "Sent $sentCount/${chunks.size} chunk(s) (<=20B + \\n): \"$preview\"",
            ascii.length + 1
        )
        _uiState.update {
            it.copy(
                lastReplyAscii = ascii,
                lastChunksSent = sentCount
            )
        }
        return sentCount
    }

    /**
     * Streams synthesized audio frames back to the ESP32-C3 wrapped in `0xBB` binary frames.
     */
    override suspend fun sendBinaryFrame(payload: ByteArray, maxChunkBytes: Int): Int {
        val safeMax = maxChunkBytes.coerceIn(1, 512)
        var offset = 0
        var sentChunks = 0
        while (offset < payload.size) {
            val end = (offset + safeMax).coerceAtMost(payload.size)
            val chunk = payload.copyOfRange(offset, end)
            if (!writeRxAndAwait(chunk)) break
            sentChunks++
            offset = end
        }
        if (sentChunks > 0) {
            _uiState.update { it.copy(binaryTxBytes = it.binaryTxBytes + payload.size) }
        }
        return sentChunks
    }

    suspend fun sendAudioDownlink(pcm16Bytes: ByteArray): Int {
        if (pcm16Bytes.isEmpty()) return 0
        val mtuPayload = (_uiState.value.negotiatedMtu - 3).coerceIn(BleProtocol.MAX_CHUNK_BYTES, 240)
        val innerMax = (mtuPayload - BleBinaryFrame.HEADER_BYTES).coerceAtLeast(14)
        var totalChunks = 0
        var seq = 0
        var offset = 0
        while (offset < pcm16Bytes.size) {
            val end = (offset + innerMax).coerceAtMost(pcm16Bytes.size)
            val frame = BleBinaryFrame(
                kind = BlePacketKind.AUDIO_DOWNLINK,
                seq = seq++,
                payload = pcm16Bytes.copyOfRange(offset, end)
            )
            val sent = sendBinaryFrame(frame.encode(), mtuPayload)
            if (sent == 0) break
            totalChunks += sent
            offset = end
        }
        // Send END_PCM control frame
        sendBinaryFrame(BleBinaryFrame(BlePacketKind.CONTROL, seq, byteArrayOf(BleControlCmd.END_PCM)).encode(), mtuPayload)
        addLog(BleLogDirection.TX, "Audio downlink: ${pcm16Bytes.size}B PCM in $seq frame(s)", pcm16Bytes.size)
        return totalChunks
    }

    suspend fun sendStopAudioCommand(): Boolean {
        if (!_uiState.value.isConnected) return false
        val frame = BleBinaryFrame(
            kind = BlePacketKind.CONTROL,
            seq = 0,
            payload = byteArrayOf(BleControlCmd.STOP_AUDIO)
        ).encode()
        val ok = sendBinaryFrame(frame, BleProtocol.MAX_CHUNK_BYTES) > 0
        addLog(
            if (ok) BleLogDirection.TX else BleLogDirection.ERR,
            if (ok) "Sent STOP_AUDIO (barge-in cancel)" else "Failed to send STOP_AUDIO",
            frame.size
        )
        return ok
    }

    suspend fun sendListenFollowUpCommand(): Boolean {
        if (!_uiState.value.isConnected) return false
        val frame = BleBinaryFrame(
            kind = BlePacketKind.CONTROL,
            seq = 0,
            payload = byteArrayOf(BleControlCmd.LISTEN_FOLLOWUP)
        ).encode()
        val ok = sendBinaryFrame(frame, BleProtocol.MAX_CHUNK_BYTES) > 0
        addLog(
            if (ok) BleLogDirection.TX else BleLogDirection.ERR,
            if (ok) "Sent LISTEN_FOLLOWUP (auto-listen)" else "Failed to send LISTEN_FOLLOWUP",
            frame.size
        )
        return ok
    }

    fun recordLastAsr(text: String) {
        _uiState.update { it.copy(lastAsrText = text) }
        addLog(BleLogDirection.RX, "Offline ASR: \"$text\"")
    }

    fun setProcessingPrompt(active: Boolean, prompt: String? = null) {
        _uiState.update {
            it.copy(
                isProcessingPrompt = active,
                lastPrompt = prompt ?: it.lastPrompt,
                statusDetail = if (active) "Running Gemini Nano..." else it.statusDetail
            )
        }
    }

    fun addLlmLog(summary: String) {
        addLog(BleLogDirection.LLM, summary)
    }

    fun clearLogs() {
        _uiState.update { it.copy(logs = emptyList()) }
    }

    fun updateTargetFromSettings(address: String, name: String) {
        if (lastAddress == null && address.isNotBlank()) {
            lastAddress = address
            lastName = name.ifBlank { BleProtocol.DEVICE_NAME }
            _uiState.update {
                it.copy(
                    targetDeviceAddress = it.targetDeviceAddress ?: address,
                    targetDeviceName = it.targetDeviceName ?: lastName
                )
            }
        }
    }

    fun release() {
        userRequestedDisconnect = true
        reconnectJob?.cancel()
        scanTimeoutJob?.cancel()
        rxFlushJob?.cancel()
        stopScan()
        cancelPendingOps()
        closeGattOnly()
        unregisterSystemReceiver()
    }

    private suspend fun subscribeToTxNotifications(
        activeGatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic
    ): Boolean = opMutex.withLock {
        if (!hasConnectPermission(context)) return@withLock false
        val localOk = activeGatt.setCharacteristicNotification(characteristic, true)
        if (!localOk) return@withLock false

        val cccd = characteristic.getDescriptor(BleProtocol.CCCD_UUID) ?: return@withLock false
        val deferred = CompletableDeferred<Boolean>()
        pendingDescriptorWrite = deferred

        val initiated = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            activeGatt.writeDescriptor(
                cccd,
                BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            ) == BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            @Suppress("DEPRECATION")
            activeGatt.writeDescriptor(cccd)
        }

        if (!initiated) {
            pendingDescriptorWrite = null
            return@withLock false
        }

        val result = withTimeoutOrNull(GATT_OP_TIMEOUT_MS) { deferred.await() } ?: false
        pendingDescriptorWrite = null
        result
    }

    private suspend fun writeRxAndAwait(bytes: ByteArray): Boolean = opMutex.withLock {
        val activeGatt = gatt ?: return@withLock false
        val characteristic = rxChar ?: return@withLock false
        if (!hasConnectPermission(context)) return@withLock false

        val writeType = if (characteristic.properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0) {
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        } else {
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        }

        val deferred = CompletableDeferred<Boolean>()
        pendingCharWrite = deferred

        val initiated = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            activeGatt.writeCharacteristic(characteristic, bytes, writeType) ==
                BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            characteristic.writeType = writeType
            @Suppress("DEPRECATION")
            characteristic.value = bytes
            @Suppress("DEPRECATION")
            activeGatt.writeCharacteristic(characteristic)
        }

        if (!initiated) {
            pendingCharWrite = null
            return@withLock false
        }

        val result = withTimeoutOrNull(GATT_OP_TIMEOUT_MS) { deferred.await() } ?: false
        pendingCharWrite = null
        result
    }

    private fun handleScanResult(result: ScanResult) {
        val device = result.device ?: return
        val addr = runCatching { device.address }.getOrNull() ?: return
        val advName = result.scanRecord?.deviceName?.takeIf { it.isNotBlank() }
        val devName = safeDeviceName(device)
        val displayName = advName ?: devName ?: BleProtocol.DEVICE_NAME
        val bond = if (hasConnectPermission(context)) {
            runCatching { device.bondState }.getOrDefault(BluetoothDevice.BOND_NONE)
        } else BluetoothDevice.BOND_NONE

        val entry = BleDiscoveredDevice(
            name = displayName,
            address = addr,
            rssi = result.rssi,
            bondState = bond,
            lastSeenMs = System.currentTimeMillis()
        )
        _uiState.update { cur ->
            val existing = cur.discoveredDevices.filterNot { it.address == addr }
            val sorted = (existing + entry).sortedByDescending { it.rssi }
            cur.copy(discoveredDevices = sorted)
        }
    }

    private fun handleIncomingTxBytes(value: ByteArray) {
        if (value.isEmpty()) return

        // Route framed binary packets (0xBB magic header) away from UTF-8 text prompts
        if (BleBinaryFrame.isBinaryFrameStart(value)) {
            val frame = BleBinaryFrame.decode(value) ?: return
            handleBinaryFrame(frame)
            return
        }

        // If ESP32 is inside an active PCM stream without per-packet headers, append raw bytes
        if (inPcmStream) {
            synchronized(pcmBufferLock) {
                if (pcmBuffer.size() + value.size <= MAX_PCM_BUFFER_BYTES) {
                    pcmBuffer.write(value)
                }
            }
            _uiState.update { it.copy(binaryRxBytes = it.binaryRxBytes + value.size) }
            return
        }

        val completedPrompts = mutableListOf<String>()
        synchronized(rxBufferLock) {
            if (rxBuffer.size() + value.size > BleProtocol.MAX_PENDING_RX_BYTES) {
                rxBuffer.reset()
            }
            for (b in value) {
                if (b == '\n'.code.toByte() || b == '\r'.code.toByte()) {
                    if (rxBuffer.size() > 0) {
                        val line = String(rxBuffer.toByteArray(), StandardCharsets.UTF_8).trim()
                        rxBuffer.reset()
                        if (line.isNotEmpty()) completedPrompts.add(line)
                    }
                } else {
                    rxBuffer.write(b.toInt())
                }
            }
        }

        if (completedPrompts.isNotEmpty()) {
            rxFlushJob?.cancel()
            completedPrompts.forEach(::dispatchPrompt)
        } else {
            // Support ESP32 firmware that sends UTF-8 prompt notifications without a trailing newline.
            rxFlushJob?.cancel()
            rxFlushJob = scope.launch(Dispatchers.IO) {
                delay(BleProtocol.PROMPT_IDLE_FLUSH_MS)
                val flushed = synchronized(rxBufferLock) {
                    if (rxBuffer.size() == 0) null
                    else {
                        val text = String(rxBuffer.toByteArray(), StandardCharsets.UTF_8).trim()
                        rxBuffer.reset()
                        text.takeIf { it.isNotEmpty() }
                    }
                }
                flushed?.let(::dispatchPrompt)
            }
        }
    }

    private fun handleBinaryFrame(frame: BleBinaryFrame) {
        when (frame.kind) {
            BlePacketKind.CONTROL -> {
                when (frame.payload.firstOrNull()) {
                    BleControlCmd.START_PCM -> {
                        synchronized(pcmBufferLock) { pcmBuffer.reset() }
                        inPcmStream = true
                        addLog(BleLogDirection.RX, "PCM mic stream started")
                    }
                    BleControlCmd.END_PCM -> {
                        inPcmStream = false
                        val pcm = synchronized(pcmBufferLock) {
                            val bytes = pcmBuffer.toByteArray()
                            pcmBuffer.reset()
                            bytes
                        }
                        addLog(BleLogDirection.RX, "PCM mic stream ended (${pcm.size}B)", pcm.size)
                        if (pcm.isNotEmpty()) {
                            scope.launch(Dispatchers.IO) { onBinaryReceived?.invoke(pcm) }
                        }
                    }
                    BleControlCmd.CANCEL_PCM -> {
                        inPcmStream = false
                        synchronized(pcmBufferLock) { pcmBuffer.reset() }
                        addLog(BleLogDirection.SYS, "PCM mic stream cancelled")
                    }
                }
            }
            BlePacketKind.PCM_UPLINK -> {
                inPcmStream = true
                synchronized(pcmBufferLock) {
                    if (pcmBuffer.size() + frame.payload.size <= MAX_PCM_BUFFER_BYTES) {
                        pcmBuffer.write(frame.payload)
                    }
                }
                _uiState.update { it.copy(binaryRxBytes = it.binaryRxBytes + frame.payload.size) }
            }
            BlePacketKind.TEXT -> {
                val text = String(frame.payload, StandardCharsets.UTF_8).trim()
                if (text.isNotEmpty()) dispatchPrompt(text)
            }
            BlePacketKind.AUDIO_DOWNLINK -> Unit
        }
    }

    private fun dispatchPrompt(prompt: String) {
        addLog(BleLogDirection.RX, "Prompt: \"$prompt\"", prompt.toByteArray(StandardCharsets.UTF_8).size)
        _uiState.update { it.copy(lastPrompt = prompt) }
        scope.launch(Dispatchers.IO) {
            onPromptReceived(prompt)
        }
    }

    private fun scheduleReconnect(address: String, deviceName: String?) {
        reconnectJob?.cancel()
        reconnectJob = scope.launch(Dispatchers.IO) {
            delay(RECONNECT_DELAY_MS)
            if (!userRequestedDisconnect && autoReconnectEnabled && adapter?.isEnabled == true) {
                connectInternal(address, deviceName, autoConnect = true)
            }
        }
    }

    private fun cancelPendingOps() {
        pendingDescriptorWrite?.complete(false)
        pendingDescriptorWrite = null
        pendingCharWrite?.complete(false)
        pendingCharWrite = null
    }

    private fun clearRxBuffer() {
        rxFlushJob?.cancel()
        inPcmStream = false
        synchronized(rxBufferLock) { rxBuffer.reset() }
        synchronized(pcmBufferLock) { pcmBuffer.reset() }
    }

    private fun closeGattOnly() {
        val current = gatt
        gatt = null
        if (current != null && hasConnectPermission(context)) {
            runCatching { current.close() }
        }
    }

    private fun safeDeviceName(device: BluetoothDevice): String? {
        return if (hasConnectPermission(context)) {
            runCatching { device.name?.takeIf { it.isNotBlank() } }.getOrNull()
        } else null
    }

    private fun addLog(direction: BleLogDirection, summary: String, bytes: Int = 0) {
        val entry = BleLogEntry(direction = direction, summary = summary, bytes = bytes)
        _uiState.update { cur ->
            cur.copy(logs = (listOf(entry) + cur.logs).take(MAX_LOGS))
        }
    }

    private fun registerSystemReceiver() {
        if (receiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
        }
        runCatching {
            ContextCompat.registerReceiver(context, systemReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            receiverRegistered = true
        }
    }

    private fun unregisterSystemReceiver() {
        if (!receiverRegistered) return
        runCatching { context.unregisterReceiver(systemReceiver) }
        receiverRegistered = false
    }

    @Suppress("DEPRECATION")
    private fun getParcelableDevice(intent: Intent): BluetoothDevice? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        } else {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        }
    }
}
