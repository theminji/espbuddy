package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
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
import com.example.ui.components.PillShape
import com.example.ui.screens.BleScreen
import com.example.ui.screens.ConsoleScreen
import com.example.ui.screens.EspApiScreen
import com.example.ui.screens.VoiceLabScreen
import com.example.ui.theme.BotBridgeTheme
import com.example.ui.theme.M3EMotion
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
    val bargeInTelemetry by viewModel.bargeInTelemetry.collectAsStateWithLifecycle()
    val followUpActive by viewModel.followUpActive.collectAsStateWithLifecycle()
    val isTtsReady by viewModel.isTtsReady.collectAsStateWithLifecycle()
    val isSpeaking by viewModel.isSpeaking.collectAsStateWithLifecycle()
    val playbackLevel by viewModel.playbackLevel.collectAsStateWithLifecycle()
    val importedModels by viewModel.importedModels.collectAsStateWithLifecycle()
    val serverState by viewModel.serverState.collectAsStateWithLifecycle()
    val bleState by viewModel.bleState.collectAsStateWithLifecycle()
    val displayFrame by viewModel.displayFrame.collectAsStateWithLifecycle()
    val apiLogs by viewModel.apiLogs.collectAsStateWithLifecycle()
    val turns by viewModel.turns.collectAsStateWithLifecycle()
    val threads by viewModel.threads.collectAsStateWithLifecycle()
    val activeThreadId by viewModel.activeThreadId.collectAsStateWithLifecycle()
    val contextTokensUsed by viewModel.contextTokensUsed.collectAsStateWithLifecycle()
    val activeTimers by viewModel.activeTimers.collectAsStateWithLifecycle()
    val voskState by viewModel.voskState.collectAsStateWithLifecycle()
    val genAiSpeechState by viewModel.genAiSpeechState.collectAsStateWithLifecycle()
    val agentMemories by viewModel.agentMemories.collectAsStateWithLifecycle()
    val agentTasks by viewModel.agentTasks.collectAsStateWithLifecycle()
    val nanoToolsSupported by viewModel.nanoToolsSupported.collectAsStateWithLifecycle()
    val activeToolLabel by viewModel.activeToolLabel.collectAsStateWithLifecycle()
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
                    ExpressiveFloatingNavBar(
                        currentDestMatches = { tab -> currentDest?.hasRoute(tab.route::class) == true },
                        onSelectTab = { tab -> navigateToTab(tab.route) }
                    )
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
                    NavigationRail(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.padding(vertical = 8.dp)
                    ) {
                        Spacer(modifier = Modifier.height(12.dp))
                        NAV_TABS.forEach { tab ->
                            val selected = currentDest?.hasRoute(tab.route::class) == true
                            val iconScale by animateFloatAsState(
                                targetValue = if (selected) 1.12f else 1f,
                                animationSpec = M3EMotion.spatialSpring(),
                                label = "rail_icon_scale"
                            )
                            NavigationRailItem(
                                selected = selected,
                                onClick = { navigateToTab(tab.route) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = stringResource(tab.labelRes),
                                        modifier = Modifier.graphicsLayer {
                                            scaleX = iconScale
                                            scaleY = iconScale
                                        }
                                    )
                                },
                                label = {
                                    Text(
                                        text = stringResource(tab.labelRes),
                                        style = MaterialTheme.typography.labelLarge
                                    )
                                },
                                colors = NavigationRailItemDefaults.colors(
                                    selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                    selectedTextColor = MaterialTheme.colorScheme.onSurface,
                                    indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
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
                                bargeInTelemetry = bargeInTelemetry,
                                serverState = serverState,
                                bleState = bleState,
                                displayFrame = displayFrame,
                                turns = turns,
                                threads = threads,
                                activeThreadId = activeThreadId,
                                contextTokensUsed = contextTokensUsed,
                                activeTimers = activeTimers,
                                memories = agentMemories,
                                tasks = agentTasks,
                                onAddMemory = viewModel::addMemory,
                                onUpdateMemory = viewModel::updateMemory,
                                onToggleMemoryPinned = viewModel::toggleMemoryPinned,
                                onRescoreAllMemories = viewModel::rescoreAllMemories,
                                onDeleteMemory = viewModel::deleteMemory,
                                onAddTask = viewModel::addTask,
                                onUpdateTask = viewModel::updateTask,
                                onToggleTaskDone = viewModel::toggleTaskDone,
                                onDeleteTask = viewModel::deleteTask,
                                isBusy = isBusy,
                                isSpeaking = isSpeaking,
                                playbackLevel = playbackLevel,
                                nanoToolsSupported = nanoToolsSupported,
                                activeToolLabel = activeToolLabel,
                                onNewChat = viewModel::startNewChat,
                                onCreateThread = viewModel::createNewThread,
                                onSelectThread = viewModel::switchThread,
                                onRenameThread = viewModel::renameThread,
                                onDeleteThread = viewModel::deleteThread,
                                onExportThread = viewModel::exportActiveThread,
                                onCancelTimer = viewModel::cancelTimer,
                                onNotice = { msg ->
                                    uiScope.launch { snackbarHostState.showSnackbar(msg) }
                                },
                                onSendMessage = { viewModel.handleUserInput(it, source = "UI") },
                                onToggleMic = viewModel::toggleListening,
                                followUpActive = followUpActive,
                                onToggleFollowUp = viewModel::toggleFollowUpSession,
                                onToggleVad = viewModel::toggleVadMonitor,
                                onStopSpeaking = viewModel::stopSpeaking,
                                onReplayAudio = viewModel::replayAudio,
                                onReplayUserAudio = viewModel::replayUserVoice,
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
                                voskState = voskState,
                                genAiSpeechState = genAiSpeechState,
                                onCheckGenAiSpeech = viewModel::checkGenAiSpeech,
                                onDownloadGenAiSpeech = viewModel::downloadGenAiSpeech,
                                memories = agentMemories,
                                tasks = agentTasks,
                                savedMemoryCount = agentMemories.size,
                                savedTaskCount = agentTasks.size,
                                onClearMemories = viewModel::clearAgentMemories,
                                onClearTasks = viewModel::clearAgentTasks,
                                onAddMemory = viewModel::addMemory,
                                onUpdateMemory = viewModel::updateMemory,
                                onToggleMemoryPinned = viewModel::toggleMemoryPinned,
                                onRescoreAllMemories = viewModel::rescoreAllMemories,
                                onDeleteMemory = viewModel::deleteMemory,
                                onAddTask = viewModel::addTask,
                                onUpdateTask = viewModel::updateTask,
                                onToggleTaskDone = viewModel::toggleTaskDone,
                                onDeleteTask = viewModel::deleteTask,
                                onDownloadVosk = viewModel::downloadVoskModel,
                                onImportVoskZip = viewModel::importVoskModelZip,
                                onDeleteVosk = viewModel::deleteVoskModel,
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
                                bargeInTelemetry = bargeInTelemetry,
                                onUpdateBargeInConfig = viewModel::updateBargeInConfig,
                                onUpdateAutoFollowUp = viewModel::updateAutoFollowUp,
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
                                onToggleAudioDownlink = viewModel::updateBleStreamAudioDownlink,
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
                                onUpdateApiAuthToken = viewModel::updateApiAuthToken,
                                onUpdateUseAlarmClock = viewModel::updateUseAlarmClockForTimers,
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

@Composable
private fun ExpressiveFloatingNavBar(
    currentDestMatches: (NavTab) -> Boolean,
    onSelectTab: (NavTab) -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            shape = RoundedCornerShape(32.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            shadowElevation = 6.dp,
            tonalElevation = 4.dp,
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 460.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                NAV_TABS.forEach { tab ->
                    val selected = currentDestMatches(tab)
                    val indicatorBg by animateColorAsState(
                        targetValue = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                        animationSpec = M3EMotion.effectsSpring(),
                        label = "nav_pill_bg"
                    )
                    val contentTint by animateColorAsState(
                        targetValue = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                        animationSpec = M3EMotion.effectsSpring(),
                        label = "nav_pill_tint"
                    )
                    val iconScale by animateFloatAsState(
                        targetValue = if (selected) 1.1f else 0.96f,
                        animationSpec = M3EMotion.spatialSpring(),
                        label = "nav_icon_scale"
                    )
                    val interactionSource = remember { MutableInteractionSource() }

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(56.dp)
                            .clip(PillShape)
                            .background(indicatorBg)
                            .clickable(
                                interactionSource = interactionSource,
                                indication = null,
                                onClick = { onSelectTab(tab) }
                            )
                            .testTag(tab.testTag),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Icon(
                                imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                contentDescription = stringResource(tab.labelRes),
                                tint = contentTint,
                                modifier = Modifier
                                    .size(22.dp)
                                    .graphicsLayer {
                                        scaleX = iconScale
                                        scaleY = iconScale
                                    }
                            )
                            Text(
                                text = stringResource(tab.labelRes),
                                style = MaterialTheme.typography.labelLarge,
                                color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}
