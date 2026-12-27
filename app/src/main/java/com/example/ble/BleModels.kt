package com.example.ble

import android.bluetooth.BluetoothDevice
import java.util.UUID

enum class BleConnectionState(val label: String) {
    DISCONNECTED("Disconnected"),
    BLUETOOTH_OFF("Bluetooth Off"),
    PERMISSION_REQUIRED("Permission Needed"),
    SCANNING("Scanning"),
    CONNECTING("Connecting"),
    DISCOVERING("Discovering Services"),
    SUBSCRIBING("Subscribing TX"),
    READY("Connected"),
    WAITING_RECONNECT("Reconnecting"),
    ERROR("Error")
}

data class BleDiscoveredDevice(
    val name: String,
    val address: String,
    val rssi: Int,
    val bondState: Int = BluetoothDevice.BOND_NONE,
    val lastSeenMs: Long = System.currentTimeMillis()
) {
    val bondLabel: String
        get() = when (bondState) {
            BluetoothDevice.BOND_BONDED -> "Bonded"
            BluetoothDevice.BOND_BONDING -> "Bonding"
            else -> "Unbonded"
        }
}

enum class BleLogDirection { TX, RX, SYS, LLM, ERR }

data class BleLogEntry(
    val id: String = UUID.randomUUID().toString().take(8),
    val direction: BleLogDirection,
    val summary: String,
    val bytes: Int = 0,
    val timestampMs: Long = System.currentTimeMillis()
)

data class BleUiState(
    val connectionState: BleConnectionState = BleConnectionState.DISCONNECTED,
    val statusDetail: String = "Idle — ready to scan for ${BleProtocol.DEVICE_NAME}",
    val isScanning: Boolean = false,
    val isBluetoothAvailable: Boolean = true,
    val isBluetoothEnabled: Boolean = false,
    val autoReconnect: Boolean = true,
    val targetDeviceAddress: String? = null,
    val targetDeviceName: String? = null,
    val bondState: Int = BluetoothDevice.BOND_NONE,
    val startSent: Boolean = false,
    val isProcessingPrompt: Boolean = false,
    val negotiatedMtu: Int = 23,
    val lastPrompt: String? = null,
    val lastReplyAscii: String? = null,
    val lastChunksSent: Int = 0,
    val binaryRxBytes: Long = 0L,
    val binaryTxBytes: Long = 0L,
    val lastAsrText: String? = null,
    val discoveredDevices: List<BleDiscoveredDevice> = emptyList(),
    val logs: List<BleLogEntry> = emptyList(),
    val lastError: String? = null
) {
    val isConnected: Boolean
        get() = connectionState == BleConnectionState.READY ||
            connectionState == BleConnectionState.DISCOVERING ||
            connectionState == BleConnectionState.SUBSCRIBING

    val bondLabel: String
        get() = when (bondState) {
            BluetoothDevice.BOND_BONDED -> "Bonded"
            BluetoothDevice.BOND_BONDING -> "Bonding"
            else -> "Unbonded"
        }
}
