package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bluetooth
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Router
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.ui.BotBridgeViewModel
import com.example.ui.screens.BleScreen
import com.example.ui.screens.ConsoleScreen
import com.example.ui.screens.EspApiScreen
import com.example.ui.screens.VoiceLabScreen
import com.example.ui.theme.BotBridgeTheme
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

@Serializable
data object ConsoleRoute

@Serializable
data object VoiceLabRoute

@Serializable
data object BleRoute

@Serializable
data object EspApiRoute

private data class NavTab(
    val route: Any,
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String
)

private val NAV_TABS = listOf(
    NavTab(
        route = ConsoleRoute,
        labelRes = R.string.nav_console,
        selectedIcon = Icons.Rounded.Forum,
        unselectedIcon = Icons.Outlined.Forum,
        testTag = "nav_tab_console"
    ),
    NavTab(
        route = VoiceLabRoute,
        labelRes = R.string.nav_voice,
        selectedIcon = Icons.Rounded.GraphicEq,
        unselectedIcon = Icons.Outlined.GraphicEq,
        testTag = "nav_tab_voice"
    ),
    NavTab(
        route = BleRoute,
        labelRes = R.string.nav_ble,
        selectedIcon = Icons.Rounded.Bluetooth,
        unselectedIcon = Icons.Outlined.Bluetooth,
        testTag = "nav_tab_ble"
    ),
    NavTab(
        route = EspApiRoute,
        labelRes = R.string.nav_api,
        selectedIcon = Icons.Rounded.Router,
        unselectedIcon = Icons.Outlined.Router,
        testTag = "nav_tab_api"
    )
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            BotBridgeTheme {
                BotBridgeApp()
            }
        }
    }
}

@Composable
fun BotBridgeApp(
    viewModel: BotBridgeViewModel = viewModel()
) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentDest = backStackEntry?.destination
    val snackbarHostState = remember { SnackbarHostState() }
    val uiScope = rememberCoroutineScope()

    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val nanoState by viewModel.nanoState.collectAsStateWithLifecycle()
    val sttState by viewModel.sttState.collectAsStateWithLifecycle()
    val vadTelemetry by viewModel.vadTelemetry.collectAsStateWithLifecycle()
    val isTtsReady by viewModel.isTtsReady.collectAsStateWithLifecycle()
    val isSpeaking by viewModel.isSpeaking.collectAsStateWithLifecycle()
    val playbackLevel by viewModel.playbackLevel.collectAsStateWithLifecycle()
    val importedModels by viewModel.importedModels.collectAsStateWithLifecycle()
    val serverState by viewModel.serverState.collectAsStateWithLifecycle()
    val bleState by viewModel.bleState.collectAsStateWithLifecycle()
    val displayFrame by viewModel.displayFrame.collectAsStateWithLifecycle()
    val apiLogs by viewModel.apiLogs.collectAsStateWithLifecycle()
    val turns by viewModel.turns.collectAsStateWithLifecycle()
    val isBusy by viewModel.isBusy.collectAsStateWithLifecycle()
    val toastMessage by viewModel.toastMessage.collectAsStateWithLifecycle()
    val lastLoopbackResponse by viewModel.lastLoopbackResponse.collectAsStateWithLifecycle()

    LaunchedEffect(toastMessage) {
        toastMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.consumeToast()
        }
    }

    val navigateToTab: (Any) -> Unit = { route ->
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 600.dp

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = MaterialTheme.colorScheme.background,
            contentWindowInsets = WindowInsets.safeDrawing,
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            bottomBar = {
                if (!useRail) {
                    NavigationBar(
                        containerColor = MaterialTheme.colorScheme.surface,
                        tonalElevation = 0.dp
                    ) {
                        NAV_TABS.forEach { tab ->
                            val selected = currentDest?.hasRoute(tab.route::class) == true
                            NavigationBarItem(
                                selected = selected,
                                onClick = { navigateToTab(tab.route) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = stringResource(tab.labelRes)
                                    )
                                },
                                label = {
                                    Text(
                                        text = stringResource(tab.labelRes),
                                        style = MaterialTheme.typography.labelLarge
                                    )
                                },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = MaterialTheme.colorScheme.onBackground,
                                    selectedTextColor = MaterialTheme.colorScheme.onBackground,
                                    indicatorColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                                ),
                                modifier = Modifier.testTag(tab.testTag)
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .imePadding()
            ) {
                if (useRail) {
                    NavigationRail(containerColor = MaterialTheme.colorScheme.surface) {
                        NAV_TABS.forEach { tab ->
                            val selected = currentDest?.hasRoute(tab.route::class) == true
                            NavigationRailItem(
                                selected = selected,
                                onClick = { navigateToTab(tab.route) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = stringResource(tab.labelRes)
                                    )
                                },
                                label = { Text(stringResource(tab.labelRes)) },
                                colors = NavigationRailItemDefaults.colors(
                                    selectedIconColor = MaterialTheme.colorScheme.onBackground,
                                    selectedTextColor = MaterialTheme.colorScheme.onBackground,
                                    indicatorColor = MaterialTheme.colorScheme.surfaceContainerHigh
                                ),
                                modifier = Modifier.testTag(tab.testTag)
                            )
                        }
                    }
                }

                NavHost(
                    navController = navController,
                    startDestination = ConsoleRoute,
                    modifier = Modifier.fillMaxSize()
                ) {
                    composable<ConsoleRoute> {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.TopCenter
                        ) {
                            ConsoleScreen(
                                settings = settings,
                                nanoState = nanoState,
                                sttState = sttState,
                                vadTelemetry = vadTelemetry,
                                serverState = serverState,
                                bleState = bleState,
                                displayFrame = displayFrame,
                                turns = turns,
                                isBusy = isBusy,
                                isSpeaking = isSpeaking,
                                playbackLevel = playbackLevel,
                                onNewChat = viewModel::startNewChat,
                                onSendMessage = { viewModel.handleUserInput(it, source = "UI") },
                                onToggleMic = viewModel::toggleListening,
                                onToggleVad = viewModel::toggleVadMonitor,
                                onStopSpeaking = viewModel::stopSpeaking,
                                onReplayAudio = viewModel::replayAudio,
                                onSelectDisplayStyle = viewModel::selectDisplayStyle,
                                onSelectPreset = viewModel::selectPreset,
                                onCheckNano = viewModel::checkGeminiNano,
                                onDownloadNano = viewModel::downloadGeminiNano,
                                onOpenBleTab = { navigateToTab(BleRoute) },
                                onOpenApiTab = { navigateToTab(EspApiRoute) }
                            )
                        }
                    }

                    composable<VoiceLabRoute> {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.TopCenter
                        ) {
                            VoiceLabScreen(
                                settings = settings,
                                isTtsReady = isTtsReady,
                                importedModels = importedModels,
                                onSelectPreset = viewModel::selectPreset,
                                onSaveNewPreset = viewModel::saveNewPreset,
                                onUpdateExistingPreset = viewModel::updateExistingPreset,
                                onDeletePreset = viewModel::deletePreset,
                                onUpdateDsp = viewModel::updateDsp,
                                onUpdatePersona = viewModel::updatePersona,
                                onUpdateDefaultCity = viewModel::updateDefaultCity,
                                onUpdatePreprocessTts = viewModel::updatePreprocessTts,
                                onUpdateToolsEnabled = viewModel::updateToolsEnabled,
                                onUpdateVadConfig = viewModel::updateVadConfig,
                                onTestVoice = { viewModel.testVoiceSample() },
                                onPlayChirp = viewModel::playChirpPreview,
                                onImportOnnx = viewModel::importOnnxModel,
                                onSelectOnnx = viewModel::selectOnnxModel,
                                onDeleteOnnx = viewModel::deleteOnnxModel,
                                onCopiedNotice = { msg ->
                                    uiScope.launch { snackbarHostState.showSnackbar(msg) }
                                }
                            )
                        }
                    }

                    composable<BleRoute> {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.TopCenter
                        ) {
                            BleScreen(
                                settings = settings,
                                bleState = bleState,
                                onStartScan = viewModel::startBleScan,
                                onStopScan = viewModel::stopBleScan,
                                onConnectDevice = viewModel::connectBleDevice,
                                onDisconnect = viewModel::disconnectBle,
                                onSendStart = viewModel::sendBleStartCommand,
                                onSendTestReply = viewModel::sendBleTestReply,
                                onRequestBond = viewModel::requestBleBond,
                                onToggleAutoReconnect = viewModel::updateBleAutoReconnect,
                                onClearLogs = viewModel::clearBleLogs,
                                onRefreshStatus = viewModel::refreshBleStatus
                            )
                        }
                    }

                    composable<EspApiRoute> {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.TopCenter
                        ) {
                            EspApiScreen(
                                settings = settings,
                                serverState = serverState,
                                apiLogs = apiLogs,
                                lastLoopbackResponse = lastLoopbackResponse,
                                onStartServer = viewModel::startApiServer,
                                onStopServer = viewModel::stopApiServer,
                                onUpdatePort = viewModel::updatePort,
                                onUpdateAutoSpeak = viewModel::updateAutoSpeak,
                                onUpdateTtsFallback = viewModel::updateTtsDirectFallback,
                                onUpdateKeepAwakeLock = viewModel::updateKeepAwakeLock,
                                onUpdateAutoStartServer = viewModel::updateAutoStartServer,
                                onUpdatePersona = viewModel::updatePersona,
                                onRunLoopbackTest = viewModel::sendLoopbackEsp32Test,
                                onClearLogs = viewModel::clearLogs,
                                onCopiedNotice = { msg ->
                                    uiScope.launch { snackbarHostState.showSnackbar(msg) }
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}
