package com.example.ui.screens

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.BluetoothConnected
import androidx.compose.material.icons.rounded.BluetoothSearching
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.Send
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.R
import com.example.ble.BleConnectionState
import com.example.ble.BleDiscoveredDevice
import com.example.ble.BleGattManager
import com.example.ble.BleLogDirection
import com.example.ble.BleLogEntry
import com.example.ble.BleProtocol
import com.example.ble.BleUiState
import com.example.data.BotSettings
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
    onToggleAudioDownlink: (Boolean) -> Unit = {},
    onClearLogs: () -> Unit,
    onRefreshStatus: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val semantic = BotBridgeThemeTokens.semantic
    val lifecycleOwner = LocalLifecycleOwner.current
    var testReplyDraft by rememberSaveable { mutableStateOf("Hello from BotBridge! Ready over BLE.") }
    var permissionNotice by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingAction by rememberSaveable { mutableStateOf("scan") }
    var logFilter by rememberSaveable { mutableStateOf("ALL") }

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

    val statusColor by animateColorAsState(
        targetValue = when (bleState.connectionState) {
            BleConnectionState.READY -> semantic.green
            BleConnectionState.SCANNING,
            BleConnectionState.CONNECTING,
            BleConnectionState.DISCOVERING,
            BleConnectionState.SUBSCRIBING,
            BleConnectionState.WAITING_RECONNECT -> semantic.blue
            BleConnectionState.PERMISSION_REQUIRED,
            BleConnectionState.BLUETOOTH_OFF -> semantic.amber
            BleConnectionState.ERROR -> semantic.danger
            BleConnectionState.DISCONNECTED -> MaterialTheme.colorScheme.onSurfaceVariant
        },
        animationSpec = M3EMotion.effectsSpring(),
        label = "ble_status_color"
    )
    val heroTint by animateColorAsState(
        targetValue = when (bleState.connectionState) {
            BleConnectionState.READY -> semantic.greenContainer
            BleConnectionState.SCANNING,
            BleConnectionState.CONNECTING,
            BleConnectionState.DISCOVERING,
            BleConnectionState.SUBSCRIBING,
            BleConnectionState.WAITING_RECONNECT -> MaterialTheme.colorScheme.primaryContainer
            BleConnectionState.ERROR -> MaterialTheme.colorScheme.errorContainer
            BleConnectionState.PERMISSION_REQUIRED,
            BleConnectionState.BLUETOOTH_OFF -> semantic.amberContainer
            BleConnectionState.DISCONNECTED -> MaterialTheme.colorScheme.surfaceContainerHigh
        },
        animationSpec = M3EMotion.effectsSpring(),
        label = "ble_hero_bg"
    )

    val isActiveTransition = bleState.isScanning ||
        bleState.connectionState == BleConnectionState.CONNECTING ||
        bleState.connectionState == BleConnectionState.DISCOVERING ||
        bleState.connectionState == BleConnectionState.SUBSCRIBING ||
        bleState.connectionState == BleConnectionState.WAITING_RECONNECT

    val canReconnectLast = !bleState.isConnected &&
        settings.bleLastDeviceAddress.isNotBlank() &&
        bleState.connectionState != BleConnectionState.CONNECTING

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
                Text(text = stringResource(R.string.label_ble_title), style = MaterialTheme.typography.headlineSmall)
                Text(
                    text = "Direct GATT • no Wi-Fi or IP needed",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            ExpressivePillBadge(
                text = bleState.connectionState.label.uppercase(),
                containerColor = heroTint,
                contentColor = statusColor,
                dotColor = statusColor
            )
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Expressive hero connection card
            item(key = "ble_status") {
                ExpressiveSectionCard(
                    containerColor = heroTint,
                    contentPadding = 18.dp,
                    spacing = 14.dp
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        ScallopIconBadge(
                            icon = when {
                                bleState.connectionState == BleConnectionState.READY -> Icons.Rounded.BluetoothConnected
                                bleState.isScanning -> Icons.Rounded.BluetoothSearching
                                else -> Icons.Rounded.Bluetooth
                            },
                            containerColor = statusColor.copy(alpha = 0.22f),
                            iconColor = statusColor,
                            size = 56.dp,
                            iconSize = 28.dp,
                            lobes = 10,
                            spinning = isActiveTransition
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = bleState.targetDeviceName ?: BleProtocol.DEVICE_NAME,
                                style = MaterialTheme.typography.titleLarge,
                                color = MaterialTheme.colorScheme.onSurface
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
                        if (bleState.isProcessingPrompt) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(22.dp),
                                strokeWidth = 2.5.dp,
                                color = statusColor
                            )
                        }
                    }

                    permissionNotice?.let { msg ->
                        Text(text = msg, style = MaterialTheme.typography.bodySmall, color = semantic.amber)
                    }

                    bleState.lastError?.let { err ->
                        Text(text = err, style = MaterialTheme.typography.bodySmall, color = semantic.danger)
                    }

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
                                shape = PillShape,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(52.dp)
                                    .testTag("ble_grant_permission_button")
                            ) {
                                Text(stringResource(R.string.action_grant_ble), style = MaterialTheme.typography.labelLarge)
                            }
                        } else if (bleState.connectionState == BleConnectionState.BLUETOOTH_OFF) {
                            Button(
                                onClick = {
                                    runCatching {
                                        btEnableLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
                                    }
                                },
                                shape = PillShape,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(52.dp)
                                    .testTag("ble_enable_button")
                            ) {
                                Text(stringResource(R.string.action_enable_bt), style = MaterialTheme.typography.labelLarge)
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
                                shape = PillShape,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (bleState.isScanning) semantic.amber else MaterialTheme.colorScheme.primary,
                                    contentColor = if (bleState.isScanning) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.onPrimary
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(52.dp)
                                    .testTag("ble_scan_button")
                            ) {
                                Icon(
                                    imageVector = if (bleState.isScanning) Icons.Rounded.Stop else Icons.Rounded.BluetoothSearching,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    if (bleState.isScanning) stringResource(R.string.action_stop_scan) else stringResource(R.string.action_scan_robot),
                                    style = MaterialTheme.typography.labelLarge
                                )
                            }
                        }

                        if (bleState.isConnected || bleState.connectionState == BleConnectionState.WAITING_RECONNECT) {
                            FilledTonalButton(
                                onClick = onDisconnect,
                                shape = PillShape,
                                colors = ButtonDefaults.filledTonalButtonColors(
                                    containerColor = MaterialTheme.colorScheme.errorContainer,
                                    contentColor = semantic.danger
                                ),
                                modifier = Modifier
                                    .height(52.dp)
                                    .testTag("ble_disconnect_button")
                            ) {
                                Icon(Icons.Rounded.LinkOff, null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Drop", style = MaterialTheme.typography.labelLarge)
                            }
                        }
                    }

                    if (canReconnectLast && permsGranted && bleState.connectionState != BleConnectionState.BLUETOOTH_OFF) {
                        FilledTonalButton(
                            onClick = {
                                onConnectDevice(
                                    settings.bleLastDeviceAddress,
                                    settings.bleLastDeviceName.ifBlank { BleProtocol.DEVICE_NAME }
                                )
                            },
                            shape = PillShape,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("ble_reconnect_last_button")
                        ) {
                            Text(
                                "Reconnect ${settings.bleLastDeviceName.ifBlank { BleProtocol.DEVICE_NAME }} (${settings.bleLastDeviceAddress})",
                                style = MaterialTheme.typography.labelLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    // Handshake status pills
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        StatusMiniPill("TX Notify", bleState.connectionState == BleConnectionState.READY)
                        StatusMiniPill("START\\n Sent", bleState.startSent)
                        StatusMiniPill("0xBB PCM", bleState.binaryRxBytes > 0 || bleState.binaryTxBytes > 0)
                    }

                    if (bleState.binaryRxBytes > 0 || bleState.binaryTxBytes > 0 || !bleState.lastAsrText.isNullOrBlank()) {
                        Surface(
                            shape = ExpressiveInnerShape,
                            color = MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = 0.8f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = "PCM stream: RX ${bleState.binaryRxBytes}B  •  TX ${bleState.binaryTxBytes}B",
                                    fontFamily = JetBrainsMonoFontFamily,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                bleState.lastAsrText?.takeIf { it.isNotBlank() }?.let { asr ->
                                    Text(
                                        text = "Last BLE ASR: $asr",
                                        fontFamily = JetBrainsMonoFontFamily,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = semantic.blue,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Auto-reconnect & bonding settings card
            item(key = "ble_settings_card") {
                ExpressiveSectionCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Auto-reconnect in range", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "Keeps BLE GATT alive inside foreground service",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = settings.bleAutoReconnect,
                            onCheckedChange = onToggleAutoReconnect,
                            colors = SwitchDefaults.colors(
                                checkedTrackColor = MaterialTheme.colorScheme.primary,
                                checkedThumbColor = MaterialTheme.colorScheme.onPrimary
                            ),
                            modifier = Modifier.testTag("ble_auto_reconnect_switch")
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Stream PCM audio downlink", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "Send 0xBB binary audio frames back to ESP32 speaker",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = settings.bleStreamAudioDownlink,
                            onCheckedChange = onToggleAudioDownlink,
                            colors = SwitchDefaults.colors(
                                checkedTrackColor = MaterialTheme.colorScheme.primary,
                                checkedThumbColor = MaterialTheme.colorScheme.onPrimary
                            ),
                            modifier = Modifier.testTag("ble_audio_downlink_switch")
                        )
                    }

                    bleState.targetDeviceAddress?.let { addr ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Lock,
                                    contentDescription = null,
                                    tint = if (bleState.bondState == BluetoothDevice.BOND_BONDED) semantic.green else semantic.amber,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = "Link auth: ${bleState.bondLabel}",
                                    fontFamily = JetBrainsMonoFontFamily,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (bleState.bondState == BluetoothDevice.BOND_BONDED) semantic.green else semantic.amber
                                )
                            }
                            if (bleState.bondState != BluetoothDevice.BOND_BONDED && permsGranted) {
                                FilledTonalButton(
                                    onClick = { onRequestBond(addr) },
                                    shape = PillShape,
                                    modifier = Modifier
                                        .height(48.dp)
                                        .testTag("ble_bond_button")
                                ) {
                                    Text("Bond", style = MaterialTheme.typography.labelLarge)
                                }
                            }
                        }
                    }
                }
            }

            // Discovered peripherals
            item(key = "devices_header") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Matching devices",
                        style = MaterialTheme.typography.titleLarge
                    )
                    ExpressivePillBadge(
                        text = "${bleState.discoveredDevices.size}",
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        contentColor = MaterialTheme.colorScheme.onSurface
                    )
                }
            }

            if (bleState.discoveredDevices.isEmpty()) {
                item(key = "no_devices") {
                    ExpressiveSectionCard(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        contentPadding = 16.dp
                    ) {
                        Text(
                            text = "Scanning filters strictly by service UUID ${BleProtocol.SERVICE_UUID}. Power on ${BleProtocol.DEVICE_NAME} and tap Scan robot.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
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

            // Protocol test card
            item(key = "ble_test_protocol") {
                ExpressiveSectionCard {
                    ExpressiveCardHeader(
                        icon = Icons.Rounded.Science,
                        title = "Protocol test",
                        subtitle = "Send START\\n or chunked ASCII reply",
                        badgeColor = MaterialTheme.colorScheme.tertiaryContainer,
                        iconTint = MaterialTheme.colorScheme.onTertiaryContainer
                    )

                    FilledTonalButton(
                        onClick = onSendStart,
                        enabled = bleState.connectionState == BleConnectionState.READY,
                        shape = PillShape,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("ble_send_start_button")
                    ) {
                        Icon(Icons.Rounded.PlayArrow, null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Send START\\n", style = MaterialTheme.typography.labelLarge)
                    }

                    OutlinedTextField(
                        value = testReplyDraft,
                        onValueChange = { testReplyDraft = it },
                        label = { Text("Test RX reply (<=20B chunks + \\n)") },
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
                            .testTag("ble_test_reply_input")
                    )

                    Button(
                        onClick = { onSendTestReply(testReplyDraft) },
                        enabled = bleState.connectionState == BleConnectionState.READY && testReplyDraft.isNotBlank(),
                        shape = PillShape,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp)
                            .testTag("ble_send_test_reply_button")
                    ) {
                        Icon(Icons.Rounded.Send, null, modifier = Modifier.size(17.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Send chunked ASCII to RX", style = MaterialTheme.typography.labelLarge)
                    }

                    if (bleState.lastPrompt != null || bleState.lastReplyAscii != null) {
                        Surface(
                            shape = ExpressiveInnerShape,
                            color = MaterialTheme.colorScheme.surfaceContainerLowest,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                bleState.lastPrompt?.let {
                                    Text(
                                        text = "TX prompt: $it",
                                        fontFamily = JetBrainsMonoFontFamily,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = semantic.blue
                                    )
                                }
                                bleState.lastReplyAscii?.let {
                                    Text(
                                        text = "RX reply (${bleState.lastChunksSent} chunks): $it",
                                        fontFamily = JetBrainsMonoFontFamily,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = semantic.green
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // GATT Profile reference
            item(key = "ble_uuids") {
                ExpressiveSectionCard {
                    ExpressiveCardHeader(
                        icon = Icons.Rounded.VerifiedUser,
                        title = "GATT profile",
                        subtitle = "BLE only — ready for future binary audio frames",
                        badgeColor = semantic.blueContainer,
                        iconTint = semantic.blue
                    )
                    Surface(
                        shape = ExpressiveInnerShape,
                        color = MaterialTheme.colorScheme.surfaceContainerLowest,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "SVC  ${BleProtocol.SERVICE_UUID}\nRX   ${BleProtocol.RX_CHAR_UUID}  (Write)\nTX   ${BleProtocol.TX_CHAR_UUID}  (Notify)",
                            fontFamily = JetBrainsMonoFontFamily,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                    Text(
                        text = "Test replies skip TTS/WAV synthesis. BleTransport.sendBinaryFrame() is ready for future PCM mic uplink and audio downlink. Bond/authenticate before production use.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Logs header
            item(key = "ble_log_header") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("BLE log", style = MaterialTheme.typography.titleLarge)
                        IconButton(
                            onClick = onClearLogs,
                            modifier = Modifier.testTag("ble_clear_logs_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.DeleteSweep,
                                contentDescription = stringResource(R.string.cd_clear_ble_logs),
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
                        listOf("ALL", "TX", "RX", "LLM", "ERR").forEach { tag ->
                            FilterChip(
                                selected = logFilter == tag,
                                onClick = { logFilter = tag },
                                label = { Text(tag, style = MaterialTheme.typography.labelLarge) },
                                modifier = Modifier.testTag("ble_log_filter_${tag.lowercase()}")
                            )
                        }
                    }
                }
            }

            val filteredBleLogs = when (logFilter) {
                "TX" -> bleState.logs.filter { it.direction == BleLogDirection.TX }
                "RX" -> bleState.logs.filter { it.direction == BleLogDirection.RX }
                "LLM" -> bleState.logs.filter { it.direction == BleLogDirection.LLM }
                "ERR" -> bleState.logs.filter { it.direction == BleLogDirection.ERR }
                else -> bleState.logs
            }

            if (filteredBleLogs.isEmpty()) {
                item(key = "ble_empty_log") {
                    Text(
                        text = if (bleState.logs.isEmpty()) "No BLE activity yet." else "No $logFilter entries.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp)
                    )
                }
            } else {
                items(items = filteredBleLogs.take(40), key = { it.id }) { entry ->
                    BleLogRow(entry)
                }
            }

            item(key = "ble_bottom") { Spacer(modifier = Modifier.height(12.dp)) }
        }
    }
}

@Composable
private fun StatusMiniPill(label: String, active: Boolean) {
    val semantic = BotBridgeThemeTokens.semantic
    ExpressivePillBadge(
        text = label,
        containerColor = if (active) semantic.greenContainer.copy(alpha = 0.85f) else MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = 0.65f),
        contentColor = if (active) semantic.green else MaterialTheme.colorScheme.onSurfaceVariant,
        dotColor = if (active) semantic.green else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
    )
}

@Composable
private fun DiscoveredDeviceRow(
    device: BleDiscoveredDevice,
    isSelected: Boolean,
    onConnect: () -> Unit
) {
    val semantic = BotBridgeThemeTokens.semantic
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = if (isSelected) semantic.greenContainer else MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = device.name,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "${device.address}  •  ${device.rssi} dBm  •  ${device.bondLabel}",
                    fontFamily = JetBrainsMonoFontFamily,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            FilledTonalButton(
                onClick = onConnect,
                enabled = !isSelected,
                shape = PillShape,
                modifier = Modifier
                    .height(48.dp)
                    .testTag("ble_connect_${device.address}")
            ) {
                Text(if (isSelected) "Connected" else "Connect", style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@Composable
private fun BleLogRow(entry: BleLogEntry) {
    val semantic = BotBridgeThemeTokens.semantic
    var expanded by rememberSaveable(entry.id) { mutableStateOf(false) }
    val (color, bg) = when (entry.direction) {
        BleLogDirection.RX -> semantic.blue to semantic.blueContainer
        BleLogDirection.TX -> semantic.green to semantic.greenContainer
        BleLogDirection.LLM -> semantic.amber to semantic.amberContainer
        BleLogDirection.ERR -> semantic.danger to MaterialTheme.colorScheme.errorContainer
        BleLogDirection.SYS -> MaterialTheme.colorScheme.onSurfaceVariant to MaterialTheme.colorScheme.surfaceContainerHigh
    }
    Surface(
        shape = RoundedCornerShape(18.dp),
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
                    .background(bg)
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            ) {
                Text(
                    text = entry.direction.name,
                    fontFamily = JetBrainsMonoFontFamily,
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.labelSmall,
                    color = color
                )
            }
            Text(
                text = entry.summary,
                fontFamily = JetBrainsMonoFontFamily,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = if (expanded) Int.MAX_VALUE else 2,
                overflow = TextOverflow.Ellipsis,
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
            Icon(
                imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                contentDescription = if (expanded) "Collapse log" else "Expand log",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}
