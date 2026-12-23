package com.example.ui.screens

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.Intent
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.BluetoothConnected
import androidx.compose.material.icons.rounded.BluetoothSearching
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Send
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.ble.BleConnectionState
import com.example.ble.BleDiscoveredDevice
import com.example.ble.BleGattManager
import com.example.ble.BleLogDirection
import com.example.ble.BleLogEntry
import com.example.ble.BleProtocol
import com.example.ble.BleUiState
import com.example.data.BotSettings
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.SignalAmber
import com.example.ui.theme.SignalBlue
import com.example.ui.theme.SignalGreen
import com.example.ui.theme.StatusError

@Composable
fun BleScreen(
    settings: BotSettings,
    bleState: BleUiState,
    onStartScan: () -> Unit,
    onStopScan: () -> Unit,
    onConnectDevice: (address: String, name: String) -> Unit,
    onDisconnect: () -> Unit,
    onSendStart: () -> Unit,
    onSendTestReply: (String) -> Unit,
    onRequestBond: (String) -> Unit,
    onToggleAutoReconnect: (Boolean) -> Unit,
    onClearLogs: () -> Unit,
    onRefreshStatus: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var testReplyDraft by rememberSaveable { mutableStateOf("Hello from BotBridge! Ready over BLE.") }
    var permissionNotice by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingAction by rememberSaveable { mutableStateOf("scan") }

    fun hasBlePermissions(): Boolean {
        return BleGattManager.hasScanPermission(context) && BleGattManager.hasConnectPermission(context)
    }

    var permsGranted by remember { mutableStateOf(hasBlePermissions()) }

    val btEnableLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        onRefreshStatus()
    }

    val blePermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val allGranted = results.values.all { it }
        permsGranted = allGranted || hasBlePermissions()
        if (permsGranted) {
            permissionNotice = null
            onRefreshStatus()
            if (pendingAction == "scan") onStartScan()
        } else {
            permissionNotice = "Bluetooth permissions are required to scan and connect to ${BleProtocol.DEVICE_NAME}."
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                permsGranted = hasBlePermissions()
                onRefreshStatus()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val statusColor = when (bleState.connectionState) {
        BleConnectionState.READY -> SignalGreen
        BleConnectionState.SCANNING,
        BleConnectionState.CONNECTING,
        BleConnectionState.DISCOVERING,
        BleConnectionState.SUBSCRIBING,
        BleConnectionState.WAITING_RECONNECT -> SignalBlue
        BleConnectionState.PERMISSION_REQUIRED,
        BleConnectionState.BLUETOOTH_OFF -> SignalAmber
        BleConnectionState.ERROR -> StatusError
        BleConnectionState.DISCONNECTED -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    val canReconnectLast = !bleState.isConnected &&
        settings.bleLastDeviceAddress.isNotBlank() &&
        bleState.connectionState != BleConnectionState.CONNECTING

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
                Text(text = "BLE Robot Link", style = MaterialTheme.typography.titleLarge)
                Text(
                    text = "Direct BLE GATT (no Wi-Fi or IP needed)",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainer)
                    .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(6.dp))
                    .padding(horizontal = 10.dp, vertical = 6.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(statusColor)
                )
                Text(
                    text = bleState.connectionState.label.uppercase(),
                    fontFamily = JetBrainsMonoFontFamily,
                    style = MaterialTheme.typography.labelSmall,
                    color = statusColor
                )
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Connection status & controls card
            item(key = "ble_status") {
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
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    imageVector = when {
                                        bleState.connectionState == BleConnectionState.READY -> Icons.Rounded.BluetoothConnected
                                        bleState.isScanning -> Icons.Rounded.BluetoothSearching
                                        else -> Icons.Rounded.Bluetooth
                                    },
                                    contentDescription = null,
                                    tint = statusColor,
                                    modifier = Modifier.size(20.dp)
                                )
                                Column {
                                    Text(
                                        text = bleState.targetDeviceName ?: BleProtocol.DEVICE_NAME,
                                        style = MaterialTheme.typography.titleSmall
                                    )
                                    Text(
                                        text = bleState.statusDetail,
                                        fontFamily = JetBrainsMonoFontFamily,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            if (bleState.isProcessingPrompt) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = SignalBlue
                                )
                            }
                        }

                        permissionNotice?.let { msg ->
                            Text(text = msg, style = MaterialTheme.typography.bodySmall, color = SignalAmber)
                        }

                        bleState.lastError?.let { err ->
                            Text(text = err, style = MaterialTheme.typography.bodySmall, color = StatusError)
                        }

                        // Action row
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (!permsGranted) {
                                Button(
                                    onClick = {
                                        pendingAction = "scan"
                                        blePermissionLauncher.launch(BleGattManager.requiredPermissions())
                                    },
                                    shape = RoundedCornerShape(8.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(48.dp)
                                        .testTag("ble_grant_permission_button")
                                ) {
                                    Text("Grant Bluetooth Access")
                                }
                            } else if (bleState.connectionState == BleConnectionState.BLUETOOTH_OFF) {
                                Button(
                                    onClick = {
                                        runCatching {
                                            btEnableLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
                                        }
                                    },
                                    shape = RoundedCornerShape(8.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(48.dp)
                                        .testTag("ble_enable_button")
                                ) {
                                    Text("Enable Bluetooth")
                                }
                            } else {
                                Button(
                                    onClick = {
                                        if (bleState.isScanning) {
                                            onStopScan()
                                        } else if (hasBlePermissions()) {
                                            onStartScan()
                                        } else {
                                            pendingAction = "scan"
                                            blePermissionLauncher.launch(BleGattManager.requiredPermissions())
                                        }
                                    },
                                    shape = RoundedCornerShape(8.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = if (bleState.isScanning) SignalAmber else MaterialTheme.colorScheme.primary
                                    ),
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(48.dp)
                                        .testTag("ble_scan_button")
                                ) {
                                    Icon(
                                        imageVector = if (bleState.isScanning) Icons.Rounded.Stop else Icons.Rounded.BluetoothSearching,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(if (bleState.isScanning) "Stop scan" else "Scan robot")
                                }
                            }

                            if (bleState.isConnected || bleState.connectionState == BleConnectionState.WAITING_RECONNECT) {
                                OutlinedButton(
                                    onClick = onDisconnect,
                                    shape = RoundedCornerShape(8.dp),
                                    modifier = Modifier
                                        .height(48.dp)
                                        .testTag("ble_disconnect_button")
                                ) {
                                    Icon(Icons.Rounded.LinkOff, null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Disconnect")
                                }
                            }
                        }

                        if (canReconnectLast && permsGranted && bleState.connectionState != BleConnectionState.BLUETOOTH_OFF) {
                            OutlinedButton(
                                onClick = {
                                    onConnectDevice(
                                        settings.bleLastDeviceAddress,
                                        settings.bleLastDeviceName.ifBlank { BleProtocol.DEVICE_NAME }
                                    )
                                },
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .testTag("ble_reconnect_last_button")
                            ) {
                                Text("Reconnect ${settings.bleLastDeviceName.ifBlank { BleProtocol.DEVICE_NAME }} (${settings.bleLastDeviceAddress})")
                            }
                        }

                        // Auto-reconnect toggle
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Auto-reconnect in range", style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    "Keeps BLE GATT alive in foreground service",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = settings.bleAutoReconnect,
                                onCheckedChange = onToggleAutoReconnect,
                                colors = SwitchDefaults.colors(
                                    checkedTrackColor = SignalGreen,
                                    checkedThumbColor = MaterialTheme.colorScheme.onPrimary
                                ),
                                modifier = Modifier.testTag("ble_auto_reconnect_switch")
                            )
                        }

                        // Bonding / authentication row
                        bleState.targetDeviceAddress?.let { addr ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Lock,
                                        contentDescription = null,
                                        tint = if (bleState.bondState == BluetoothDevice.BOND_BONDED) SignalGreen else SignalAmber,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = "Link auth: ${bleState.bondLabel}",
                                        fontFamily = JetBrainsMonoFontFamily,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (bleState.bondState == BluetoothDevice.BOND_BONDED) SignalGreen else SignalAmber
                                    )
                                }
                                if (bleState.bondState != BluetoothDevice.BOND_BONDED && permsGranted) {
                                    OutlinedButton(
                                        onClick = { onRequestBond(addr) },
                                        shape = RoundedCornerShape(6.dp),
                                        modifier = Modifier
                                            .height(48.dp)
                                            .testTag("ble_bond_button")
                                    ) {
                                        Text("Bond device")
                                    }
                                }
                            }
                        }

                        // Handshake status pills
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            StatusMiniChip("TX Notify", bleState.connectionState == BleConnectionState.READY)
                            StatusMiniChip("START\\n Sent", bleState.startSent)
                            StatusMiniChip("<=20B ASCII", true)
                        }
                    }
                }
            }

            // Discovered BLE peripherals
            item(key = "devices_header") {
                Text(
                    text = "Matching devices (${bleState.discoveredDevices.size})",
                    style = MaterialTheme.typography.titleSmall
                )
            }

            if (bleState.discoveredDevices.isEmpty()) {
                item(key = "no_devices") {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp))
                    ) {
                        Text(
                            text = "Scanning filters strictly by service UUID ${BleProtocol.SERVICE_UUID}. Power on ${BleProtocol.DEVICE_NAME} and tap Scan robot.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }
            } else {
                items(items = bleState.discoveredDevices, key = { it.address }) { device ->
                    DiscoveredDeviceRow(
                        device = device,
                        isSelected = bleState.targetDeviceAddress == device.address && bleState.isConnected,
                        onConnect = {
                            if (hasBlePermissions()) {
                                onConnectDevice(device.address, device.name)
                            } else {
                                pendingAction = "connect"
                                blePermissionLauncher.launch(BleGattManager.requiredPermissions())
                            }
                        }
                    )
                }
            }

            // Test protocol card
            item(key = "ble_test_protocol") {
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
                        Text("Protocol test controls", style = MaterialTheme.typography.titleSmall)

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = onSendStart,
                                enabled = bleState.connectionState == BleConnectionState.READY,
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .testTag("ble_send_start_button")
                            ) {
                                Icon(Icons.Rounded.PlayArrow, null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Send START\\n")
                            }
                        }

                        OutlinedTextField(
                            value = testReplyDraft,
                            onValueChange = { testReplyDraft = it },
                            label = { Text("Test RX reply (auto ASCII + <=20B chunks + \\n)") },
                            singleLine = true,
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        )

                        OutlinedButton(
                            onClick = { onSendTestReply(testReplyDraft) },
                            enabled = bleState.connectionState == BleConnectionState.READY && testReplyDraft.isNotBlank(),
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("ble_send_test_reply_button")
                        ) {
                            Icon(Icons.Rounded.Send, null, modifier = Modifier.size(15.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Send chunked ASCII to RX")
                        }

                        if (bleState.lastPrompt != null || bleState.lastReplyAscii != null) {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLowest,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    bleState.lastPrompt?.let {
                                        Text(
                                            text = "TX prompt: $it",
                                            fontFamily = JetBrainsMonoFontFamily,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = SignalBlue
                                        )
                                    }
                                    bleState.lastReplyAscii?.let {
                                        Text(
                                            text = "RX reply (${bleState.lastChunksSent} chunks): $it",
                                            fontFamily = JetBrainsMonoFontFamily,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = SignalGreen
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // UUID reference & security note
            item(key = "ble_uuids") {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(10.dp))
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text("GATT profile (BLE only)", style = MaterialTheme.typography.titleSmall)
                        Text(
                            text = "SVC  ${BleProtocol.SERVICE_UUID}\nRX   ${BleProtocol.RX_CHAR_UUID}  (Write)\nTX   ${BleProtocol.TX_CHAR_UUID}  (Notify)",
                            fontFamily = JetBrainsMonoFontFamily,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "Audio note: Test replies skip TTS/WAV synthesis. BleTransport.sendBinaryFrame() is ready for future PCM mic uplink and audio downlink. Bond/authenticate the robot before production use.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // Logs header
            item(key = "ble_log_header") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("BLE log", style = MaterialTheme.typography.titleSmall)
                    IconButton(onClick = onClearLogs) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteSweep,
                            contentDescription = "Clear BLE logs",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            if (bleState.logs.isEmpty()) {
                item(key = "ble_empty_log") {
                    Text(
                        text = "No BLE activity yet.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                items(items = bleState.logs.take(25), key = { it.id }) { entry ->
                    BleLogRow(entry)
                }
            }

            item(key = "ble_bottom") { Spacer(modifier = Modifier.height(12.dp)) }
        }
    }
}

@Composable
private fun StatusMiniChip(label: String, active: Boolean) {
    val color = if (active) SignalGreen else MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier
            .clip(RoundedCornerShape(4.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerLowest)
            .border(1.dp, if (active) SignalGreen.copy(alpha = 0.4f) else MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(4.dp))
            .padding(horizontal = 8.dp, vertical = 4.dp)
    ) {
        Box(
            modifier = Modifier
                .size(5.dp)
                .clip(CircleShape)
                .background(color)
        )
        Text(
            text = label,
            fontFamily = JetBrainsMonoFontFamily,
            style = MaterialTheme.typography.labelSmall,
            color = color
        )
    }
}

@Composable
private fun DiscoveredDeviceRow(
    device: BleDiscoveredDevice,
    isSelected: Boolean,
    onConnect: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier
            .fillMaxWidth()
            .border(
                width = 1.dp,
                color = if (isSelected) SignalGreen else MaterialTheme.colorScheme.outlineVariant,
                shape = RoundedCornerShape(8.dp)
            )
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(text = device.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                Text(
                    text = "${device.address}  •  ${device.rssi} dBm  •  ${device.bondLabel}",
                    fontFamily = JetBrainsMonoFontFamily,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            OutlinedButton(
                onClick = onConnect,
                enabled = !isSelected,
                shape = RoundedCornerShape(6.dp),
                modifier = Modifier
                    .height(48.dp)
                    .testTag("ble_connect_${device.address}")
            ) {
                Text(if (isSelected) "Connected" else "Connect")
            }
        }
    }
}

@Composable
private fun BleLogRow(entry: BleLogEntry) {
    val color = when (entry.direction) {
        BleLogDirection.RX -> SignalBlue
        BleLogDirection.TX -> SignalGreen
        BleLogDirection.LLM -> SignalAmber
        BleLogDirection.ERR -> StatusError
        BleLogDirection.SYS -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = entry.direction.name,
                fontFamily = JetBrainsMonoFontFamily,
                fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.labelSmall,
                color = color,
                modifier = Modifier.width(30.dp)
            )
            Text(
                text = entry.summary,
                fontFamily = JetBrainsMonoFontFamily,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f)
            )
            if (entry.bytes > 0) {
                Text(
                    text = "${entry.bytes}B",
                    fontFamily = JetBrainsMonoFontFamily,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
