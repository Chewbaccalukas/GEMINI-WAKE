package com.example

import com.example.ui.*
import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.MotionEvent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.model.ChatSession
import com.example.ui.MainViewModel
import com.example.ui.WakeWordViewModel
import com.example.ui.components.CreateEditChatDialog
import com.example.ui.components.GeminiCouplerDialog
import com.example.ui.components.ImportGeminiChatDialog
import com.example.ui.components.MemoryBufferBridgeDialog
import com.example.ui.screens.ChatDetailScreen
import com.example.ui.screens.CloudBackupVaultScreen
import com.example.ui.screens.DiagnosticLogScreen
import com.example.ui.screens.HistoryScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.VoiceInteractionHistoryScreen
import com.example.ui.screens.WakeWordRecordingScreen
import com.example.ui.screens.WakeWordSettingsScreen
import com.example.ui.auth.GoogleAuthManager
import com.example.ui.theme.AppTheme
import com.example.ui.theme.GeminiWakeTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.Analytics
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Workspaces
import androidx.compose.material3.minimumInteractiveComponentSize
import kotlinx.coroutines.launch
import com.example.importer.FileProcessingService
import com.example.ui.components.AudioPermissionRationaleDialog
import com.example.ui.components.showAudioGatedSnackbar
import com.example.util.WebLinkHistoryManager
import com.example.util.configureAppCheck
import com.example.voice.WakeWordVoiceService

sealed class Screen {
    object Home : Screen()
    object History : Screen()
    object VoiceInteractionHistory : Screen()
    object Settings : Screen()
    object WakeWordSettings : Screen()
    object WakeWordCalibration : Screen()
    object VoiceBookmarksSettings : Screen()
    object NeuralVoicesSettings : Screen()
    object CustomDictationSettings : Screen()
    object WakeWordStudio : Screen()
    object DiagnosticLog : Screen()
    object HiddenSyncDiagnostics : Screen()
    object CloudBackupVault : Screen()
    object TasksWindow : Screen()
    object RedditPostStudio : Screen()
    object RedditWatchedPosts : Screen()
    object HapticManager : Screen()
    object GeneralHapticElements : Screen()
    object AdaptiveHapticCalibration : Screen()
    object AnalyticsDashboard : Screen()
    data class Chat(val chatId: Long) : Screen()

    companion object {
        fun ChatDetail(chatId: Long): Screen = Chat(chatId)
    }
}

object AppRoutes {
    const val HOME = "home"
    const val CHAT = "chat"
    const val CHAT_PREFIX = "chat/"
    const val SETTINGS = "settings"
    const val WAKE_WORD_SETTINGS = "settings/wake_word"
    const val WAKE_WORD_SETTINGS_ALT = "wake_word_settings"
    const val WAKE_WORD_CALIBRATION = "settings/wake_word_calibration"
    const val WAKE_WORD_CALIBRATION_ALT = "wake_word_calibration"
    const val VOICE_BOOKMARKS = "settings/voice_bookmarks"
    const val VOICE_BOOKMARKS_ALT = "voice_bookmarks"
    const val NEURAL_VOICES_SETTINGS = "settings/neural_voices"
    const val NEURAL_VOICES_SETTINGS_ALT = "neural_voices_settings"
    const val CUSTOM_DICTATION_SETTINGS = "settings/custom_dictation"
    const val CUSTOM_DICTATION_SETTINGS_ALT = "custom_dictation_settings"
    const val SETTINGS_DIAGNOSTICS = "settings/diagnostics"
    const val SETTINGS_VOICE_HISTORY = "settings/voice_history"
    const val SETTINGS_KEYWORD_DICTIONARY = "settings/keyword_dictionary"
    const val SETTINGS_KEYWORD_DICTIONARY_ALT = "keyword_dictionary"
    const val STUDIO = "studio"
    const val HISTORY = "history"
    const val VOICE_INTERACTION_HISTORY = "voice_interaction_history"
    const val DIAGNOSTICS = "diagnostics"
    const val HIDDEN_SYNC_DIAGNOSTICS = "diagnostics/sync_log"
    const val CLOUD_VAULT = "cloud_vault"
    const val TASKS = "tasks"
    const val REDDIT_STUDIO = "reddit_studio"
    const val REDDIT_WATCHER = "reddit_watcher"
    const val HAPTIC_MANAGER = "settings/haptic_manager"
    const val HAPTIC_MANAGER_ALT = "haptic_manager"
    const val GENERAL_HAPTIC_ELEMENTS = "settings/general_haptic_elements"
    const val ADAPTIVE_HAPTIC_CALIBRATION = "settings/adaptive_haptic_calibration"
    const val ADAPTIVE_HAPTIC_CALIBRATION_ALT = "adaptive_haptic_calibration"
    const val ANALYTICS_DASHBOARD = "analytics_dashboard"
    const val ANALYTICS_DASHBOARD_ALT = "analytics"
    const val SETTINGS_ANALYTICS = "settings/analytics"

    fun isValidRoute(route: String?): Boolean {
        val clean = route?.trim() ?: return false
        if (clean.isEmpty()) return false
        return when {
            clean == HOME ||
                clean == CHAT ||
                clean == HISTORY ||
                clean == VOICE_INTERACTION_HISTORY ||
                clean == SETTINGS ||
                clean == WAKE_WORD_SETTINGS ||
                clean == WAKE_WORD_SETTINGS_ALT ||
                clean == WAKE_WORD_CALIBRATION ||
                clean == WAKE_WORD_CALIBRATION_ALT ||
                clean == VOICE_BOOKMARKS ||
                clean == VOICE_BOOKMARKS_ALT ||
                clean == NEURAL_VOICES_SETTINGS ||
                clean == NEURAL_VOICES_SETTINGS_ALT ||
                clean == CUSTOM_DICTATION_SETTINGS ||
                clean == CUSTOM_DICTATION_SETTINGS_ALT ||
                clean == SETTINGS_DIAGNOSTICS ||
                clean == SETTINGS_VOICE_HISTORY ||
                clean == SETTINGS_KEYWORD_DICTIONARY ||
                clean == SETTINGS_KEYWORD_DICTIONARY_ALT ||
                clean == STUDIO ||
                clean == DIAGNOSTICS ||
                clean == HIDDEN_SYNC_DIAGNOSTICS ||
                clean == CLOUD_VAULT ||
                clean == TASKS ||
                clean == REDDIT_STUDIO ||
                clean == REDDIT_WATCHER ||
                clean == HAPTIC_MANAGER ||
                clean == HAPTIC_MANAGER_ALT ||
                clean == GENERAL_HAPTIC_ELEMENTS ||
                clean == ADAPTIVE_HAPTIC_CALIBRATION ||
                clean == ADAPTIVE_HAPTIC_CALIBRATION_ALT ||
                clean == ANALYTICS_DASHBOARD ||
                clean == ANALYTICS_DASHBOARD_ALT ||
                clean == SETTINGS_ANALYTICS -> true
            clean.startsWith(CHAT_PREFIX) -> {
                val id = clean.removePrefix(CHAT_PREFIX).toLongOrNull()
                id != null && id > 0L
            }
            else -> false
        }
    }

    fun Screen.toAppRoute(): String = when (this) {
        is Screen.Home -> HOME
        is Screen.History -> HISTORY
        is Screen.VoiceInteractionHistory -> VOICE_INTERACTION_HISTORY
        is Screen.Settings -> SETTINGS
        is Screen.WakeWordSettings -> WAKE_WORD_SETTINGS
        is Screen.WakeWordCalibration -> WAKE_WORD_CALIBRATION
        is Screen.VoiceBookmarksSettings -> VOICE_BOOKMARKS
        is Screen.NeuralVoicesSettings -> NEURAL_VOICES_SETTINGS
        is Screen.CustomDictationSettings -> CUSTOM_DICTATION_SETTINGS
        is Screen.WakeWordStudio -> STUDIO
        is Screen.DiagnosticLog -> DIAGNOSTICS
        is Screen.HiddenSyncDiagnostics -> HIDDEN_SYNC_DIAGNOSTICS
        is Screen.CloudBackupVault -> CLOUD_VAULT
        is Screen.TasksWindow -> TASKS
        is Screen.RedditPostStudio -> REDDIT_STUDIO
        is Screen.RedditWatchedPosts -> REDDIT_WATCHER
        is Screen.HapticManager -> HAPTIC_MANAGER
        is Screen.GeneralHapticElements -> GENERAL_HAPTIC_ELEMENTS
        is Screen.AdaptiveHapticCalibration -> ADAPTIVE_HAPTIC_CALIBRATION
        is Screen.AnalyticsDashboard -> ANALYTICS_DASHBOARD
        is Screen.Chat -> "$CHAT_PREFIX$chatId"
    }
}

sealed interface PendingAudioAction {
    object ToggleListening : PendingAudioAction
    object StartVoiceRecording : PendingAudioAction
    object ToggleNeuralVoiceDictationMode : PendingAudioAction
    data class RecordWakeSnippet(val chatId: Long, val slotIndex: Int) : PendingAudioAction
    data class VoiceToText(val onResult: (String) -> Unit) : PendingAudioAction
}

class MainActivity : FragmentActivity() {

    private val viewModel: MainViewModel by viewModels()
    private val authViewModel: com.example.ui.auth.AuthViewModel by viewModels()
    private val wakeWordViewModel: WakeWordViewModel by viewModels {
        WakeWordViewModel.provideFactory(viewModel.wakeWordRepository)
    }
    private val sessionStatisticsViewModel: com.example.ui.SessionStatisticsViewModel by viewModels()
    private val nexusWorkspaceViewModel: com.example.nexus.ui.NexusWorkspaceViewModel by viewModels()
    private val incomingSharedText = mutableStateOf<String?>(null)
    private val incomingExternalWebUrl = mutableStateOf<String?>(null)
    private val incomingOpenBackupExport = mutableStateOf(false)
    private var isActivityResumed: Boolean = false
    private var lastStylusFsmGestureAtMs: Long = 0L
    private var boundWakeWordService: WakeWordVoiceService? = null
    private var isVoiceServiceBound: Boolean = false
    private val wakeWordServiceConnection = object : android.content.ServiceConnection {
        override fun onServiceConnected(name: android.content.ComponentName?, service: android.os.IBinder?) {
            val localBinder = service as? WakeWordVoiceService.LocalBinder
            boundWakeWordService = localBinder?.getService()
            WakeWordVoiceService.dispatchDiagnosticTrace(
                "ACTIVITY_SERVICE_BOUND",
                "connected=${boundWakeWordService != null}"
            )
        }

        override fun onServiceDisconnected(name: android.content.ComponentName?) {
            boundWakeWordService = null
            WakeWordVoiceService.dispatchDiagnosticTrace(
                "ACTIVITY_SERVICE_DISCONNECTED",
                "component=${name?.shortClassName ?: "unknown"}"
            )
        }
    }

    var currentScreen: Screen
        get() = viewModel.currentScreen.value
        set(value) {
            viewModel.navigateToScreen(value)
        }

    @OptIn(ExperimentalFoundationApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        // Mandatory App Check configuration with launch intent before super.onCreate or any lazy ViewModel/Firebase access
        configureAppCheck(this, intent)
        super.onCreate(savedInstanceState)

        if (timber.log.Timber.treeCount == 0) {
            timber.log.Timber.plant(timber.log.Timber.DebugTree())
        }
        com.example.util.VoiceCrashlyticsMonitor.initialize(this)

        if (hasActionableIncomingIntent(intent)) {
            handleIncomingIntent(intent)
        }

        enableEdgeToEdge()

        setContent {
            val rootComposeView = androidx.compose.ui.platform.LocalView.current
            DisposableEffect(rootComposeView) {
                com.example.haptics.HapticFeedbackManager.initContext(this@MainActivity.applicationContext)
                com.example.haptics.HapticFeedbackManager.attachActiveView(rootComposeView)
                onDispose {
                    com.example.haptics.HapticFeedbackManager.attachActiveView(null)
                }
            }
            val appTheme by viewModel.appTheme.collectAsStateWithLifecycle()
            val appColorPalette by viewModel.appColorPalette.collectAsStateWithLifecycle()
            val themeCustomizationState by com.example.ui.theme.ThemePreferenceRepository.themeState.collectAsStateWithLifecycle()
            val currentChat by viewModel.currentChat.collectAsStateWithLifecycle()
            val currentScreen by viewModel.currentScreen.collectAsStateWithLifecycle()

            val activeChatTheme = currentChat?.themeMode
            val effectiveTheme = if (activeChatTheme != null && activeChatTheme != AppTheme.SYSTEM) {
                activeChatTheme
            } else {
                appTheme
            }

            val isSystemDark = androidx.compose.foundation.isSystemInDarkTheme()
            val isDarkEffective = when (effectiveTheme) {
                AppTheme.LIGHT -> false
                AppTheme.DARK -> true
                AppTheme.SYSTEM -> isSystemDark
            }

            LaunchedEffect(themeCustomizationState.paletteId, isDarkEffective) {
                val barArgb = android.graphics.Color.argb(
                    255,
                    (themeCustomizationState.palette.systemBarColor.red * 255f).toInt(),
                    (themeCustomizationState.palette.systemBarColor.green * 255f).toInt(),
                    (themeCustomizationState.palette.systemBarColor.blue * 255f).toInt()
                )
                val barStyle = if (isDarkEffective) {
                    androidx.activity.SystemBarStyle.dark(barArgb)
                } else {
                    androidx.activity.SystemBarStyle.light(
                        scrim = android.graphics.Color.TRANSPARENT,
                        darkScrim = barArgb
                    )
                }
                enableEdgeToEdge(
                    statusBarStyle = barStyle,
                    navigationBarStyle = barStyle
                )
            }

            LaunchedEffect(currentScreen) {
                com.example.util.VoiceCrashlyticsMonitor.setVoiceCustomKey(
                    "active_screen",
                    currentScreen::class.simpleName ?: "Unknown"
                )
            }

            GeminiWakeTheme(
                appTheme = effectiveTheme,
                colorPalette = appColorPalette,
                themeCustomizationState = themeCustomizationState
            ) {
                val authFlow = remember { GoogleAuthManager.observeAuthState() }
                val managerUser by authFlow.collectAsStateWithLifecycle(
                    initialValue = GoogleAuthManager.authUiState.value.currentUser
                )
                val vmCurrentUser by authViewModel.currentUser.collectAsStateWithLifecycle()
                val currentUser = vmCurrentUser ?: managerUser
                val requireStartupLock by com.example.util.AppSettingsManager.requireStartupLock.collectAsStateWithLifecycle()
                val isStartupUnlocked by com.example.security.VaultSessionManager.isStartupUnlocked.collectAsStateWithLifecycle()

                val isLeftNavDrawerOpen by com.example.ui.components.GlobalDrawerController.isLeftNavDrawerOpen.collectAsStateWithLifecycle()
                val isRightQuickActionDrawerOpen by com.example.ui.components.GlobalDrawerController.isRightQuickActionDrawerOpen.collectAsStateWithLifecycle()
                var requestPowerExitFromSidePanel by remember { mutableStateOf(false) }
                var isFirstFrameRendered by remember { mutableStateOf(false) }

                LaunchedEffect(Unit) {
                    androidx.compose.runtime.withFrameNanos { }
                    isFirstFrameRendered = true
                    restorePersistedChatNavigationIfNeeded()
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        runCatching {
                            com.example.util.AppSettingsManager.ensureInitialized(
                                this@MainActivity.applicationContext
                            )
                        }
                        runCatching {
                            com.example.ui.theme.ThemePreferenceRepository.ensureInitialized(
                                this@MainActivity.applicationContext
                            )
                        }
                        runCatching {
                            com.example.haptics.HapticLightPreferenceRepository.ensureInitialized(
                                this@MainActivity.applicationContext
                            )
                        }
                        runCatching {
                            com.example.tracker.ProgrammableTrackerManager.ensureInitialized(
                                this@MainActivity.applicationContext
                            )
                        }
                        runCatching {
                            com.example.voice.HardwareShortcutManager.ensureInitialized(
                                this@MainActivity.applicationContext
                            )
                        }
                        runCatching {
                            com.example.ui.auth.AuthRepository.initialize(
                                this@MainActivity.applicationContext
                            )
                        }
                        runCatching {
                            com.example.util.RoomFirestoreSyncHistoryManager.initialize(
                                this@MainActivity.applicationContext
                            )
                        }
                        runCatching {
                            com.example.stylus.StylusAndCommandPaletteEngine.ensureInitialized(
                                this@MainActivity.applicationContext
                            )
                            com.example.workbench.VoiceMacroEngine.loadMacros(
                                this@MainActivity.applicationContext
                            )
                            com.example.workbench.SyncConflictResolverEngine.loadConflicts(
                                this@MainActivity.applicationContext
                            )
                            com.example.util.LocalCustomEdgeTabsStore.ensureLoadedSynchronously(
                                this@MainActivity.applicationContext
                            )
                            com.example.util.LocalBrowserBookmarksStore.ensureLoadedSynchronously(
                                this@MainActivity.applicationContext
                            )
                            com.example.util.LocalPinnedTurnsStore.ensureLoadedSynchronously(
                                this@MainActivity.applicationContext
                            )
                        }
                    }
                    if (currentUser == null) {
                        runCatching { GoogleAuthManager.attemptAutoSignIn(this@MainActivity) }
                    }
                }
                LaunchedEffect(Unit) {
                    com.example.voice.BatterySaverMonitorWorker.smartBatterySaverToastEvent.collect { toastMessage ->
                        Toast.makeText(this@MainActivity, toastMessage, Toast.LENGTH_SHORT).show()
                    }
                }
                LaunchedEffect(isFirstFrameRendered, currentUser?.uid) {
                    if (!isFirstFrameRendered) return@LaunchedEffect
                    val verifiedUser = currentUser
                        ?: runCatching { com.google.firebase.auth.FirebaseAuth.getInstance().currentUser }.getOrNull()
                        ?: GoogleAuthManager.authUiState.value.currentUser
                    if (verifiedUser != null) {
                        viewModel.onAuthStateChanged(verifiedUser)
                        authViewModel.syncDriveFileAccessToken(this@MainActivity.applicationContext)
                    } else if (authViewModel.currentUser.value == null &&
                        GoogleAuthManager.authUiState.value.currentUser == null &&
                        runCatching { com.google.firebase.auth.FirebaseAuth.getInstance().currentUser }.getOrNull() == null
                    ) {
                        viewModel.onAuthStateChanged(null)
                    }
                    runCatching {
                        com.example.continuity.ContinuityAndClipboardManager.startRealtimeObservers(
                            context = this@MainActivity.applicationContext,
                            userId = verifiedUser?.uid
                        )
                    }
                    runCatching {
                        com.example.profile.HardwareProfileOptimizerAndSyncManager.runInstallOrLoginSyncCheckup(
                            context = this@MainActivity.applicationContext,
                            forceIdTokenRefresh = false
                        )
                    }
                }
                val imeBottomPx = androidx.compose.foundation.layout.WindowInsets.ime.getBottom(
                    androidx.compose.ui.platform.LocalDensity.current
                )
                LaunchedEffect(isFirstFrameRendered, imeBottomPx > 0) {
                    if (isFirstFrameRendered) {
                        viewModel.onImeVisibilityChanged(imeBottomPx > 0)
                    }
                }
                val currentConfig = androidx.compose.ui.platform.LocalConfiguration.current
                LaunchedEffect(currentConfig.orientation, currentConfig.keyboard, currentConfig.hardKeyboardHidden, currentConfig.smallestScreenWidthDp) {
                    com.example.profile.HardwareProfileOptimizerAndSyncManager.onConfigurationPostureChanged(currentConfig)
                }
                val activeDeviceEnvelope by com.example.profile.HardwareProfileOptimizerAndSyncManager.activeEnvelope.collectAsStateWithLifecycle()
                val deviceSyncStatus by com.example.profile.HardwareProfileOptimizerAndSyncManager.syncCheckupStatus.collectAsStateWithLifecycle()
                val deviceSyncMessage by com.example.profile.HardwareProfileOptimizerAndSyncManager.lastSyncCheckupMessage.collectAsStateWithLifecycle()
                val isMicPausedRequiresForeground by com.example.voice.WakeWordVoiceService.isMicPausedRequiresForeground.collectAsStateWithLifecycle()
                val bannerScope = rememberCoroutineScope()

                androidx.compose.runtime.CompositionLocalProvider(
                    com.example.ui.components.LocalGlobalDrawerActions provides com.example.ui.components.GlobalDrawerActions(
                        isLeftNavDrawerOpen = isLeftNavDrawerOpen,
                        isRightQuickActionDrawerOpen = isRightQuickActionDrawerOpen
                    ),
                    com.example.ui.components.LocalHasGlobalDrawerHost provides true
                ) {
                    Surface(modifier = Modifier.fillMaxSize()) {
                        if (requireStartupLock && !isStartupUnlocked) {
                            com.example.nexus.ui.OptionalStartupVaultLockScreen(
                                onUnlocked = {
                                    com.example.security.VaultSessionManager.markUnlockedAll()
                                }
                            )
                        } else {
                            androidx.compose.foundation.layout.BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                                val useTabletNavigationRail = com.example.ui.components.isTrueTabletViewport(maxWidth, maxHeight)
                                val activeRailChatId by viewModel.currentChatId.collectAsStateWithLifecycle()
                                androidx.compose.foundation.layout.Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .pointerInput(Unit) {
                                            awaitEachGesture {
                                                val down = awaitFirstDown(
                                                    requireUnconsumed = false,
                                                    pass = PointerEventPass.Final
                                                )
                                                if (down.type != PointerType.Stylus) return@awaitEachGesture
                                                val up = waitForUpOrCancellation(pass = PointerEventPass.Final)
                                                if (up != null &&
                                                    !up.isConsumed &&
                                                    (up.position - down.position).getDistance() <= viewConfiguration.touchSlop
                                                ) {
                                                    triggerStylusVoiceFsmGesture()
                                                }
                                            }
                                        }
                                ) {
                                    androidx.compose.foundation.layout.Row(modifier = Modifier.fillMaxSize()) {
                                        if (useTabletNavigationRail) {
                                            androidx.compose.material3.NavigationRail(
                                                modifier = Modifier
                                                    .statusBarsPadding()
                                                    .navigationBarsPadding()
                                                    .testTag("tablet_navigation_rail"),
                                                header = {
                                                    androidx.compose.material3.IconButton(
                                                        onClick = { com.example.ui.components.GlobalDrawerController.openLeftNavDrawer() },
                                                        modifier = Modifier.testTag("rail_nav_menu")
                                                    ) {
                                                        androidx.compose.material3.Icon(
                                                            imageVector = Icons.Default.Menu,
                                                            contentDescription = "Open navigation menu"
                                                        )
                                                    }
                                                }
                                            ) {
                                                androidx.compose.material3.NavigationRailItem(
                                                    selected = currentScreen is Screen.Home,
                                                    onClick = { viewModel.navigateToScreen(Screen.Home) },
                                                    icon = {
                                                        androidx.compose.material3.Icon(
                                                            imageVector = Icons.Default.Home,
                                                            contentDescription = "Home"
                                                        )
                                                    },
                                                    label = { Text("Home") },
                                                    modifier = Modifier.testTag("rail_nav_home")
                                                )
                                                val railChatId = activeRailChatId
                                                if (railChatId != null && railChatId > 0L) {
                                                    androidx.compose.material3.NavigationRailItem(
                                                        selected = currentScreen is Screen.Chat,
                                                        onClick = { viewModel.navigateToScreen(Screen.Chat(railChatId)) },
                                                        icon = {
                                                            androidx.compose.material3.Icon(
                                                                imageVector = Icons.AutoMirrored.Filled.Chat,
                                                                contentDescription = "Chat"
                                                            )
                                                        },
                                                        label = { Text("Chat") },
                                                        modifier = Modifier.testTag("rail_nav_chat")
                                                    )
                                                }
                                                androidx.compose.material3.NavigationRailItem(
                                                    selected = currentScreen is Screen.AnalyticsDashboard,
                                                    onClick = { viewModel.navigateToScreen(Screen.AnalyticsDashboard) },
                                                    icon = {
                                                        androidx.compose.material3.Icon(
                                                            imageVector = Icons.Default.Analytics,
                                                            contentDescription = "Analytics"
                                                        )
                                                    },
                                                    label = { Text("Analytics") },
                                                    modifier = Modifier.testTag("rail_nav_analytics")
                                                )
                                                androidx.compose.material3.NavigationRailItem(
                                                    selected = currentScreen is Screen.WakeWordSettings,
                                                    onClick = { viewModel.navigateToScreen(Screen.WakeWordSettings) },
                                                    icon = {
                                                        androidx.compose.material3.Icon(
                                                            imageVector = Icons.Default.RecordVoiceOver,
                                                            contentDescription = "Wake"
                                                        )
                                                    },
                                                    label = { Text("Wake") },
                                                    modifier = Modifier.testTag("rail_nav_wake")
                                                )
                                                androidx.compose.material3.NavigationRailItem(
                                                    selected = currentScreen is Screen.History || currentScreen is Screen.VoiceInteractionHistory,
                                                    onClick = { viewModel.navigateToScreen(Screen.History) },
                                                    icon = {
                                                        androidx.compose.material3.Icon(
                                                            imageVector = Icons.Default.History,
                                                            contentDescription = "History"
                                                        )
                                                    },
                                                    label = { Text("History") },
                                                    modifier = Modifier.testTag("rail_nav_history")
                                                )
                                                val railSettingsHaptic = androidx.compose.ui.platform.LocalHapticFeedback.current
                                                androidx.compose.material3.NavigationRailItem(
                                                    selected = currentScreen is Screen.Settings,
                                                    onClick = { viewModel.navigateToScreen(Screen.Settings) },
                                                    icon = {
                                                        androidx.compose.foundation.layout.Box(
                                                            modifier = Modifier.combinedClickable(
                                                                onClick = { viewModel.navigateToScreen(Screen.Settings) },
                                                                onLongClick = {
                                                                    railSettingsHaptic.performHapticFeedback(
                                                                        androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress
                                                                    )
                                                                    viewModel.navigateToScreen(Screen.HiddenSyncDiagnostics)
                                                                }
                                                            )
                                                        ) {
                                                            androidx.compose.material3.Icon(
                                                                imageVector = Icons.Default.Settings,
                                                                contentDescription = "Settings"
                                                            )
                                                        }
                                                    },
                                                    label = { Text("Settings") },
                                                    modifier = Modifier.testTag("rail_nav_settings")
                                                )
                                            }
                                        }
                                        androidx.compose.foundation.layout.Column(
                                            modifier = Modifier
                                                .weight(1f)
                                                .fillMaxSize()
                                        ) {
                                            if (isFirstFrameRendered && currentScreen !is Screen.Settings) {
                                                com.example.ui.components.HardwareProfileProbationAndSyncBanner(
                                                    envelope = activeDeviceEnvelope,
                                                    syncStatus = deviceSyncStatus,
                                                    syncMessage = deviceSyncMessage,
                                                    isMicPausedRequiresForeground = isMicPausedRequiresForeground,
                                                    onRollBackProbation = {
                                                        com.example.profile.HardwareProfileOptimizerAndSyncManager.rollbackActiveProbationNow(
                                                            this@MainActivity.applicationContext
                                                        )
                                                    },
                                                    onRefreshSignIn = {
                                                        bannerScope.launch {
                                                            runCatching {
                                                                GoogleAuthManager.onGoogleSignInClicked(this@MainActivity)
                                                            }
                                                            com.example.profile.HardwareProfileOptimizerAndSyncManager.runInstallOrLoginSyncCheckup(
                                                                context = this@MainActivity.applicationContext,
                                                                forceIdTokenRefresh = true
                                                            )
                                                        }
                                                    },
                                                    onRetrySyncCheckup = {
                                                        bannerScope.launch {
                                                            com.example.profile.HardwareProfileOptimizerAndSyncManager.runInstallOrLoginSyncCheckup(
                                                                context = this@MainActivity.applicationContext,
                                                                forceIdTokenRefresh = true
                                                            )
                                                        }
                                                    },
                                                    onResumeMicFromForeground = {
                                                        com.example.voice.WakeWordVoiceService.resumeFromForegroundIfPausedByOs(
                                                            this@MainActivity.applicationContext
                                                        )
                                                    }
                                                )
                                                com.example.ui.components.GlobalAdaptiveSyncLowPowerBanner()
                                                val reauthBannerState by com.example.ui.auth.AuthRepository.reauthBannerState.collectAsStateWithLifecycle()
                                                if (reauthBannerState.isVisible) {
                                                    androidx.compose.material3.Surface(
                                                        color = androidx.compose.material3.MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.92f),
                                                        shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp),
                                                        tonalElevation = 2.dp,
                                                        modifier = androidx.compose.ui.Modifier
                                                            .fillMaxWidth()
                                                            .padding(horizontal = 12.dp, vertical = 4.dp)
                                                            .testTag("non_blocking_reauth_banner")
                                                    ) {
                                                        androidx.compose.foundation.layout.Row(
                                                            modifier = androidx.compose.ui.Modifier
                                                                .fillMaxWidth()
                                                                .padding(horizontal = 12.dp, vertical = 8.dp),
                                                            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                                                            horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)
                                                        ) {
                                                            androidx.compose.material3.Text(
                                                                text = reauthBannerState.message.ifBlank {
                                                                    "Cloud sync auth expired. Local chats, pins & settings stay active."
                                                                },
                                                                style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                                                                color = androidx.compose.material3.MaterialTheme.colorScheme.onSecondaryContainer,
                                                                modifier = androidx.compose.ui.Modifier.weight(1f)
                                                            )
                                                            androidx.compose.material3.TextButton(
                                                                onClick = { com.example.ui.auth.AuthRepository.dismissReauthBanner() },
                                                                modifier = androidx.compose.ui.Modifier
                                                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                                                    .minimumInteractiveComponentSize()
                                                                    .testTag("non_blocking_reauth_dismiss_button")
                                                            ) {
                                                                androidx.compose.material3.Text("Dismiss")
                                                            }
                                                            androidx.compose.material3.Button(
                                                                onClick = {
                                                                    bannerScope.launch {
                                                                        com.example.ui.auth.AuthRepository.reauthenticateInteractive(this@MainActivity)
                                                                    }
                                                                },
                                                                enabled = !reauthBannerState.isRefreshingToken,
                                                                modifier = androidx.compose.ui.Modifier
                                                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                                                    .minimumInteractiveComponentSize()
                                                                    .testTag("non_blocking_reauth_button")
                                                            ) {
                                                                androidx.compose.material3.Text(
                                                                    if (reauthBannerState.isRefreshingToken) "Refreshing…" else "Re-auth"
                                                                )
                                                            }
                                                        }
                                                    }
                                                }
                                                val remoteHandoffDoc by com.example.continuity.ContinuityAndClipboardManager
                                                    .remoteHandoffSession
                                                    .collectAsStateWithLifecycle()
                                                if (remoteHandoffDoc != null) {
                                                    com.example.ui.workbench.CrossDeviceContinuityBanner(
                                                        handoffDoc = remoteHandoffDoc,
                                                        onResumeHandoff = { doc, decryptedDraft ->
                                                            if (doc.activeChatId > 0L) {
                                                                viewModel.openChat(doc.activeChatId)
                                                            }
                                                            if (decryptedDraft.isNotBlank()) {
                                                                viewModel.setPendingComposerPrefillText(decryptedDraft)
                                                            }
                                                            com.example.continuity.ContinuityAndClipboardManager.dismissRemoteHandoffBanner()
                                                        },
                                                        onDismiss = {
                                                            com.example.continuity.ContinuityAndClipboardManager.dismissRemoteHandoffBanner()
                                                        }
                                                    )
                                                }
                                                if (currentScreen is Screen.Home) {
                                                    val authUiAtRoot by GoogleAuthManager.authUiState.collectAsStateWithLifecycle()
                                                    val isPermGateOpenAtRoot by viewModel.isPermissionGateDialogVisible.collectAsStateWithLifecycle()
                                                    val reqAudioAtRoot by viewModel.requiresAudioPermission.collectAsStateWithLifecycle()
                                                    val reqNotifAtRoot by viewModel.requiresNotificationPermission.collectAsStateWithLifecycle()
                                                    val tutorialDoneAtRoot by com.example.util.AppSettingsManager.hasCompletedVoiceGestureTutorial.collectAsStateWithLifecycle()
                                                    val hasMicPermGranted = ContextCompat.checkSelfPermission(
                                                        this@MainActivity,
                                                        Manifest.permission.RECORD_AUDIO
                                                    ) == PackageManager.PERMISSION_GRANTED
                                                    val startupSetupReady = hasMicPermGranted &&
                                                        !isPermGateOpenAtRoot &&
                                                        !reqAudioAtRoot &&
                                                        !reqNotifAtRoot &&
                                                        !authUiAtRoot.isLoading &&
                                                        currentUser != null &&
                                                        tutorialDoneAtRoot
                                                    com.example.ui.components.V581AutonomousTuningOptInCard(
                                                        envelope = activeDeviceEnvelope,
                                                        isStartupSetupComplete = startupSetupReady,
                                                        onEnableSmartTuning = { posture, inputMode, roomIntent ->
                                                            com.example.profile.HardwareProfileOptimizerAndSyncManager.setAutonomousTuningAndIntents(
                                                                context = this@MainActivity.applicationContext,
                                                                enabled = true,
                                                                posture = posture,
                                                                inputMode = inputMode,
                                                                roomIntent = roomIntent,
                                                                markOptInShown = true
                                                            )
                                                        },
                                                        onKeepManualOnly = {
                                                            com.example.profile.HardwareProfileOptimizerAndSyncManager.dismissV581OptInCard(
                                                                this@MainActivity.applicationContext
                                                            )
                                                        }
                                                    )
                                                }
                                            }
                                            val isDualPaneSplitEnabled by com.example.stylus.StylusAndCommandPaletteEngine
                                                .isIdeaTabDualPaneEnabled
                                                .collectAsStateWithLifecycle()
                                            val showIdeaTabSplitPane = useTabletNavigationRail &&
                                                isDualPaneSplitEnabled &&
                                                (currentScreen is Screen.Home || currentScreen is Screen.Chat)
                                            androidx.compose.foundation.layout.Row(
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .fillMaxSize()
                                            ) {
                                                androidx.compose.foundation.layout.Box(
                                                    modifier = Modifier
                                                        .weight(if (showIdeaTabSplitPane) 0.58f else 1f)
                                                        .fillMaxSize()
                                                ) {
                                                    MainApp(
                                                        viewModel = viewModel,
                                                        authViewModel = authViewModel,
                                                        wakeWordViewModelProvider = { wakeWordViewModel },
                                                        sessionStatisticsViewModel = if (isFirstFrameRendered) sessionStatisticsViewModel else null,
                                                        nexusWorkspaceViewModel = nexusWorkspaceViewModel,
                                                        isFirstFrameRendered = isFirstFrameRendered,
                                                        currentScreen = currentScreen,
                                                        onNavigate = { target ->
                                                            viewModel.navigateToScreen(target)
                                                        },
                                                        incomingSharedText = incomingSharedText.value,
                                                        incomingExternalWebUrl = incomingExternalWebUrl.value,
                                                        incomingOpenBackupExport = incomingOpenBackupExport.value,
                                                        onClearIncomingSharedText = { incomingSharedText.value = null },
                                                        onClearIncomingExternalWebUrl = { incomingExternalWebUrl.value = null },
                                                        onClearIncomingOpenBackupExport = { incomingOpenBackupExport.value = false },
                                                        renderGlobalOverlaysInMainApp = false,
                                                        externalPowerExitRequest = requestPowerExitFromSidePanel,
                                                        onConsumeExternalPowerExitRequest = { requestPowerExitFromSidePanel = false }
                                                    )

                                                    if (isFirstFrameRendered && (currentScreen is Screen.Home || currentScreen is Screen.Chat)) {
                                                        val railEdgeScope = rememberCoroutineScope()
                                                        val isCleanModeEnabledNow by viewModel.cleanMainScreenModeEnabled.collectAsStateWithLifecycle()
                                                        val nexusPostureNow by nexusWorkspaceViewModel.posture.collectAsStateWithLifecycle()
                                                        val nexusTabVisNow by nexusWorkspaceViewModel.isTabVisible.collectAsStateWithLifecycle()
                                                        val nexusPendingSync by nexusWorkspaceViewModel.pendingSyncCount.collectAsStateWithLifecycle()
                                                        val pinnedTurnsAllNow by com.example.util.LocalPinnedTurnsStore.pinnedTurns.collectAsStateWithLifecycle()
                                                        val railCategoryFilter by viewModel.selectedCategoryFilter.collectAsStateWithLifecycle()
                                                        val railAllChats by viewModel.allChats.collectAsStateWithLifecycle()
                                                        val activeChatScreenId = (currentScreen as? Screen.Chat)?.chatId
                                                        val railPinnedCount = remember(pinnedTurnsAllNow, activeChatScreenId) {
                                                            if (activeChatScreenId != null) {
                                                                pinnedTurnsAllNow.count { it.isPinned && it.chatId == activeChatScreenId }
                                                            } else {
                                                                pinnedTurnsAllNow.count { it.isPinned }
                                                            }
                                                        }

                                                        if (!isCleanModeEnabledNow) {
                                                            com.example.nexus.ui.NexusQuickAccessBarHost(
                                                                mainViewModel = viewModel,
                                                                nexusViewModel = nexusWorkspaceViewModel,
                                                                currentScreen = currentScreen,
                                                                effectiveTheme = effectiveTheme
                                                            )
                                                        }
                                                        if (!showIdeaTabSplitPane) {
                                                            if (!isCleanModeEnabledNow) {
                                                                com.example.nexus.ui.NexusWorkspaceOverlay(
                                                                    nexusViewModel = nexusWorkspaceViewModel,
                                                                    speechCoordinator = viewModel.speechRecognitionCoordinator,
                                                                    mainViewModel = viewModel,
                                                                    renderCollapsedEdgePill = false
                                                                )
                                                            }
                                                            com.example.ui.components.UnifiedDockableEdgeRailHost(
                                                                pendingSyncCount = nexusPendingSync,
                                                                pinnedTurnsCount = railPinnedCount,
                                                                activeCategoryLabel = railCategoryFilter ?: "All",
                                                                onTriggerTabAction = { edgeTab ->
                                                                    when (edgeTab.actionType) {
                                                                        com.example.util.EdgeTabActionType.NEXUS -> {
                                                                            if (!nexusTabVisNow) {
                                                                                nexusWorkspaceViewModel.restoreTabFromSliver()
                                                                                nexusWorkspaceViewModel.setPosture(
                                                                                    com.example.nexus.ui.NexusOverlayPosture.SWIPE_SHEET_HALF
                                                                                )
                                                                            } else if (nexusPostureNow == com.example.nexus.ui.NexusOverlayPosture.MINIMIZED_PILL) {
                                                                                nexusWorkspaceViewModel.setPosture(
                                                                                    com.example.nexus.ui.NexusOverlayPosture.SWIPE_SHEET_HALF
                                                                                )
                                                                            } else {
                                                                                nexusWorkspaceViewModel.setPosture(
                                                                                    com.example.nexus.ui.NexusOverlayPosture.MINIMIZED_PILL
                                                                                )
                                                                            }
                                                                        }
                                                                        com.example.util.EdgeTabActionType.WORKBENCH -> {
                                                                            com.example.ui.workbench.WorkbenchOverlayController.openHubSheet()
                                                                        }
                                                                        com.example.util.EdgeTabActionType.CATEGORIES -> {
                                                                            com.example.ui.components.GlobalDrawerController.requestToggleCategoriesPanel()
                                                                        }
                                                                        com.example.util.EdgeTabActionType.IN_APP_BROWSER -> {
                                                                            com.example.util.InAppBrowserLauncher.openUrl(
                                                                                context = this@MainActivity,
                                                                                rawUrl = edgeTab.targetValue.ifBlank { "https://www.google.com" },
                                                                                chatTitle = currentChat?.title
                                                                            )
                                                                        }
                                                                        com.example.util.EdgeTabActionType.BOOKMARKS -> {
                                                                            com.example.util.InAppBrowserLauncher.openUrl(
                                                                                context = this@MainActivity,
                                                                                rawUrl = "https://www.google.com",
                                                                                chatTitle = currentChat?.title,
                                                                                initialBookmarksOpen = true
                                                                            )
                                                                        }
                                                                        com.example.util.EdgeTabActionType.PINNED_TURNS -> {
                                                                            if (currentScreen is Screen.Chat) {
                                                                                com.example.ui.components.GlobalDrawerController.requestOpenPinnedTurnsSheet()
                                                                            } else {
                                                                                val targetChatId = currentChat?.id
                                                                                    ?: railAllChats.firstOrNull { !it.isDeleted && it.isDefaultWakeChat }?.id
                                                                                    ?: railAllChats.firstOrNull { !it.isDeleted }?.id
                                                                                if (targetChatId != null && targetChatId > 0L) {
                                                                                    viewModel.openChat(targetChatId)
                                                                                    railEdgeScope.launch {
                                                                                        kotlinx.coroutines.delay(140L)
                                                                                        com.example.ui.components.GlobalDrawerController.requestOpenPinnedTurnsSheet()
                                                                                    }
                                                                                } else {
                                                                                    viewModel.navigateToScreen(Screen.History)
                                                                                }
                                                                            }
                                                                        }
                                                                        com.example.util.EdgeTabActionType.VOICE_DIAGNOSTICS -> {
                                                                            viewModel.navigateToScreen(Screen.DiagnosticLog)
                                                                        }
                                                                        com.example.util.EdgeTabActionType.URL -> {
                                                                            com.example.util.InAppBrowserLauncher.openUrl(
                                                                                context = this@MainActivity,
                                                                                rawUrl = edgeTab.targetValue,
                                                                                title = edgeTab.label,
                                                                                chatTitle = currentChat?.title
                                                                            )
                                                                        }
                                                                        com.example.util.EdgeTabActionType.PROMPT -> {
                                                                            viewModel.openChatWithPageVisionContext(edgeTab.targetValue)
                                                                        }
                                                                        com.example.util.EdgeTabActionType.CHAT_ROUTE -> {
                                                                            edgeTab.targetValue.toLongOrNull()
                                                                                ?.takeIf { it > 0L }
                                                                                ?.let { targetId -> viewModel.openChat(targetId) }
                                                                        }
                                                                    }
                                                                },
                                                                testTagPrefix = "global"
                                                            )
                                                        }
                                                    }
                                                    if (isFirstFrameRendered) {
                                                        val timedWakeCueState by viewModel.timedWakeCueCardState.collectAsStateWithLifecycle()
                                                        com.example.ui.components.TimedWakeUpCueCardHost(
                                                            cueState = timedWakeCueState,
                                                            onSelectQuickAction = { action ->
                                                                viewModel.executeTimedWakeCueQuickAction(action)
                                                            },
                                                            onDismiss = {
                                                                com.example.profile.AcousticProfileVaultManager.dismissTimedWakeCueCard()
                                                            }
                                                        )
                                                    }
                                                }
                                                if (showIdeaTabSplitPane) {
                                                    com.example.ui.workbench.IdeaTabDualPaneNexusPane(
                                                        nexusViewModel = nexusWorkspaceViewModel,
                                                        onCloseSplit = {
                                                            com.example.stylus.StylusAndCommandPaletteEngine.setIdeaTabDualPaneEnabled(
                                                                this@MainActivity.applicationContext,
                                                                false
                                                            )
                                                        },
                                                        modifier = Modifier.weight(0.42f)
                                                    )
                                                }
                                            }
                                        }
                                    }

                                    if (isFirstFrameRendered || isLeftNavDrawerOpen || isRightQuickActionDrawerOpen) {
                                        MainGlobalDrawersAndAlertsLayer(
                                            viewModel = viewModel,
                                            authViewModel = authViewModel,
                                            nexusWorkspaceViewModel = nexusWorkspaceViewModel,
                                            currentScreen = currentScreen,
                                            onNavigate = { target -> viewModel.navigateToScreen(target) },
                                            onQuitExit = { requestPowerExitFromSidePanel = true }
                                        )
                                    }

                                    var hasEvaluatedSensitivityWizardAutoLaunch by androidx.compose.runtime.saveable.rememberSaveable {
                                        mutableStateOf(false)
                                    }
                                    val sensitivityWizardState by com.example.voice.SensitivityCalibrationWizardEngine
                                        .wizardState
                                        .collectAsStateWithLifecycle()
                                    val persistedSensitivityWizardFlow = remember(this@MainActivity.applicationContext) {
                                        com.example.util.WakeWordDataStoreManager.observeSensitivityWizardState(
                                            this@MainActivity.applicationContext
                                        )
                                    }
                                    val persistedSensitivityWizard by persistedSensitivityWizardFlow.collectAsStateWithLifecycle(
                                        initialValue = com.example.util.WakeWordDataStoreManager
                                            .refreshSensitivityWizardPersistedStateSync(
                                                this@MainActivity.applicationContext
                                            )
                                    )
                                    LaunchedEffect(Unit) {
                                        val appCtx = this@MainActivity.applicationContext
                                        com.example.data.firebase.VoiceSessionSnapshotStore.bindContext(appCtx)
                                        com.example.util.RoomFirestoreSyncStatusMonitor.ensureStarted(appCtx)
                                        com.example.sync.BackgroundChargingFlushWorker.ensureScheduled(
                                            context = appCtx,
                                            triggerImmediateWhenPending = true,
                                            reason = "app_launch"
                                        )
                                    }
                                    LaunchedEffect(
                                        isFirstFrameRendered,
                                        persistedSensitivityWizard.shouldAutoLaunchAtInstall,
                                        requireStartupLock,
                                        isStartupUnlocked
                                    ) {
                                        if (!isFirstFrameRendered) return@LaunchedEffect
                                        if (requireStartupLock && !isStartupUnlocked) return@LaunchedEffect
                                        if (!hasEvaluatedSensitivityWizardAutoLaunch) {
                                            hasEvaluatedSensitivityWizardAutoLaunch = true
                                            if (persistedSensitivityWizard.shouldAutoLaunchAtInstall &&
                                                !sensitivityWizardState.isDialogOpen
                                            ) {
                                                com.example.voice.SensitivityCalibrationWizardEngine.openWizard(
                                                    context = this@MainActivity.applicationContext,
                                                    startImmediately = false
                                                )
                                            }
                                        }
                                    }
                                    if (isFirstFrameRendered) {
                                        com.example.ui.components.SensitivityCalibrationWizardDialog(
                                            state = sensitivityWizardState,
                                            onBeginFromIntro = {
                                                com.example.voice.SensitivityCalibrationWizardEngine.advanceFromIntro(
                                                    context = this@MainActivity.applicationContext,
                                                    autoStartQuietTest = true
                                                )
                                            },
                                            onStartStepCountdown = {
                                                com.example.voice.SensitivityCalibrationWizardEngine.startCurrentStepCountdown(
                                                    context = this@MainActivity.applicationContext
                                                )
                                            },
                                            onSkipStep = {
                                                com.example.voice.SensitivityCalibrationWizardEngine.skipCurrentStep(
                                                    context = this@MainActivity.applicationContext
                                                )
                                            },
                                            onRerunWizard = {
                                                com.example.voice.SensitivityCalibrationWizardEngine.openWizard(
                                                    context = this@MainActivity.applicationContext,
                                                    startImmediately = true
                                                )
                                            },
                                            onDismissClose = {
                                                com.example.voice.SensitivityCalibrationWizardEngine.cancelAndClose()
                                            }
                                        )

                                        val wakeTrainerState by com.example.voice.WakeWordTrainerCoordinator
                                            .state
                                            .collectAsStateWithLifecycle()
                                        LaunchedEffect(Unit) {
                                            viewModel.bindWakeWordTrainerCallbacks()
                                            val savedBundle = viewModel.savedStateHandle
                                                .get<android.os.Bundle>(com.example.voice.WakeWordTrainerCoordinator.SAVED_STATE_KEY)
                                            com.example.voice.WakeWordTrainerCoordinator.restoreFromSavedBundle(
                                                context = this@MainActivity.applicationContext,
                                                bundle = savedBundle
                                            )
                                        }
                                        LaunchedEffect(wakeTrainerState) {
                                            viewModel.savedStateHandle[com.example.voice.WakeWordTrainerCoordinator.SAVED_STATE_KEY] =
                                                if (wakeTrainerState.isOpen) {
                                                    com.example.voice.WakeWordTrainerCoordinator.exportToSavedBundle()
                                                } else {
                                                    null
                                                }
                                        }
                                        com.example.ui.components.WakeWordTrainerWizardDialogHost(
                                            state = wakeTrainerState
                                        )

                                        val isHubOpen by com.example.ui.workbench.WorkbenchOverlayController.isHubSheetOpen.collectAsStateWithLifecycle()
                                        val isLiveVisionOpen by com.example.ui.workbench.WorkbenchOverlayController.isLiveVisionOpen.collectAsStateWithLifecycle()
                                        val isBriefingOpen by com.example.ui.workbench.WorkbenchOverlayController.isBriefingOpen.collectAsStateWithLifecycle()
                                        val isClipboardOpen by com.example.ui.workbench.WorkbenchOverlayController.isClipboardOpen.collectAsStateWithLifecycle()
                                        val isMacrosOpen by com.example.ui.workbench.WorkbenchOverlayController.isMacrosAndConflictsOpen.collectAsStateWithLifecycle()
                                        val isInkOpen by com.example.stylus.StylusAndCommandPaletteEngine.isInkCanvasOpen.collectAsStateWithLifecycle()
                                        val isPaletteOpen by com.example.stylus.StylusAndCommandPaletteEngine.isCommandPaletteOpen.collectAsStateWithLifecycle()
                                        val paletteRagDefault by com.example.ui.workbench.WorkbenchOverlayController.commandPaletteRagDefault.collectAsStateWithLifecycle()
                                        val pendingSharePayload by com.example.ui.workbench.WorkbenchOverlayController.pendingSharePayload.collectAsStateWithLifecycle()
                                        val allWorkbenchChats by viewModel.allChats.collectAsStateWithLifecycle()
                                        val allNexusFiles by nexusWorkspaceViewModel.workspaceFiles.collectAsStateWithLifecycle()
                                        val allWorkbenchMacros by com.example.workbench.VoiceMacroEngine.macros.collectAsStateWithLifecycle()
                                        val dualPaneActive by com.example.stylus.StylusAndCommandPaletteEngine.isIdeaTabDualPaneEnabled.collectAsStateWithLifecycle()

                                        com.example.ui.workbench.WorkbenchHubLauncherSheet(
                                            isOpen = isHubOpen,
                                            onOpenSpotlight = { rag ->
                                                com.example.ui.workbench.WorkbenchOverlayController.setCommandPaletteRagDefault(rag)
                                                com.example.stylus.StylusAndCommandPaletteEngine.openCommandPalette()
                                            },
                                            onOpenInkCanvas = {
                                                com.example.stylus.StylusAndCommandPaletteEngine.openInkCanvas()
                                            },
                                            onToggleDualPane = {
                                                com.example.stylus.StylusAndCommandPaletteEngine.toggleIdeaTabDualPane(
                                                    this@MainActivity.applicationContext
                                                )
                                            },
                                            onDismiss = {
                                                com.example.ui.workbench.WorkbenchOverlayController.closeHubSheet()
                                            }
                                        )

                                        if (isClipboardOpen) {
                                            com.example.ui.workbench.E2eeUniversalClipboardSheet(
                                                activeChatId = currentChat?.id,
                                                activeChatTitle = currentChat?.title.orEmpty(),
                                                onInsertIntoComposer = { plain ->
                                                    viewModel.setPendingComposerPrefillText(plain)
                                                },
                                                onDismiss = {
                                                    com.example.ui.workbench.WorkbenchOverlayController.closeClipboard()
                                                }
                                            )
                                        }

                                        com.example.ui.workbench.WorkspaceBriefingModalSheet(
                                            isOpen = isBriefingOpen,
                                            onDismiss = {
                                                com.example.ui.workbench.WorkbenchOverlayController.closeBriefing()
                                            }
                                        )

                                        com.example.ui.workbench.VoiceMacrosAndConflictSheet(
                                            isOpen = isMacrosOpen,
                                            onDismiss = {
                                                com.example.ui.workbench.WorkbenchOverlayController.closeMacrosAndConflicts()
                                            }
                                        )

                                        com.example.ui.workbench.ShareToGemiRoutingSheet(
                                            payload = pendingSharePayload,
                                            chats = allWorkbenchChats,
                                            onRouteToChat = { targetId, share ->
                                                if (targetId != null && targetId > 0L) {
                                                    viewModel.openChat(targetId)
                                                }
                                                if (share.textOrUrl.isNotBlank()) {
                                                    viewModel.setPendingComposerPrefillText(share.textOrUrl)
                                                }
                                                share.streamUris.forEach { uri ->
                                                    if (share.mimeType.startsWith("image/")) {
                                                        viewModel.stageImage(uri)
                                                    } else {
                                                        handlePickedFileUri(
                                                            uri = uri,
                                                            targetChatId = targetId ?: viewModel.currentChatId.value,
                                                            action = FileProcessingService.ACTION_PROCESS_FILE_IMPORT
                                                        )
                                                    }
                                                }
                                            },
                                            onDismiss = {
                                                com.example.ui.workbench.WorkbenchOverlayController.stageIncomingShare(null)
                                            }
                                        )

                                        com.example.ui.workbench.CommandPaletteAndRagDialog(
                                            isOpen = isPaletteOpen,
                                            initialRagMode = paletteRagDefault,
                                            chats = allWorkbenchChats,
                                            nexusFiles = allNexusFiles,
                                            macroTitlesAndIds = allWorkbenchMacros.map { it.id to it.title },
                                            isDualPaneActive = dualPaneActive,
                                            onExecuteEntry = { entry ->
                                                com.example.stylus.StylusAndCommandPaletteEngine.closeCommandPalette()
                                                when (entry.kind) {
                                                    com.example.stylus.CommandPaletteActionKind.OPEN_CHAT -> {
                                                        entry.targetChatId?.let { viewModel.openChat(it) }
                                                    }
                                                    com.example.stylus.CommandPaletteActionKind.OPEN_NEXUS_FILE -> {
                                                        allNexusFiles.firstOrNull { it.id == entry.targetNexusFileId }?.let { file ->
                                                            nexusWorkspaceViewModel.selectFile(file)
                                                            nexusWorkspaceViewModel.setPosture(
                                                                com.example.nexus.ui.NexusOverlayPosture.SWIPE_SHEET_HALF
                                                            )
                                                        }
                                                    }
                                                    com.example.stylus.CommandPaletteActionKind.RUN_MACRO -> {
                                                        entry.targetMacroId?.let { macroId ->
                                                            com.example.workbench.VoiceMacroEngine.runMacroAsync(
                                                                this@MainActivity.applicationContext,
                                                                macroId,
                                                                speakCompletion = true
                                                            )
                                                            com.example.ui.workbench.WorkbenchOverlayController.openMacrosAndConflicts()
                                                        }
                                                    }
                                                    com.example.stylus.CommandPaletteActionKind.WORKBENCH_TOOL,
                                                    com.example.stylus.CommandPaletteActionKind.NAVIGATION -> {
                                                        when (entry.toolKey) {
                                                            "LIVE_STUDIO" -> com.example.ui.workbench.WorkbenchOverlayController.openLiveVision()
                                                            "WORKSPACE_BRIEFING" -> com.example.ui.workbench.WorkbenchOverlayController.openBriefing()
                                                            "SEMANTIC_RAG" -> {
                                                                com.example.ui.workbench.WorkbenchOverlayController.setCommandPaletteRagDefault(true)
                                                                com.example.stylus.StylusAndCommandPaletteEngine.openCommandPalette()
                                                            }
                                                            "INK_CANVAS" -> com.example.stylus.StylusAndCommandPaletteEngine.openInkCanvas()
                                                            "E2EE_CLIPBOARD" -> com.example.ui.workbench.WorkbenchOverlayController.openClipboard()
                                                            "VOICE_MACROS", "CONFLICT_RESOLVER" ->
                                                                com.example.ui.workbench.WorkbenchOverlayController.openMacrosAndConflicts()
                                                            "TOGGLE_DUAL_PANE" ->
                                                                com.example.stylus.StylusAndCommandPaletteEngine.toggleIdeaTabDualPane(
                                                                    this@MainActivity.applicationContext
                                                                )
                                                            "NAV_SETTINGS" -> viewModel.navigateToScreen(Screen.Settings)
                                                            "NAV_WAKE" -> viewModel.navigateToScreen(Screen.WakeWordSettings)
                                                        }
                                                    }
                                                }
                                            },
                                            onOpenCitationHit = { hit ->
                                                com.example.stylus.StylusAndCommandPaletteEngine.closeCommandPalette()
                                                if (hit.chatId != null && hit.chatId > 0L) {
                                                    viewModel.openChat(hit.chatId)
                                                } else if (!hit.nexusFileId.isNullOrBlank()) {
                                                    allNexusFiles.firstOrNull { it.id == hit.nexusFileId }?.let { file ->
                                                        nexusWorkspaceViewModel.selectFile(file)
                                                        nexusWorkspaceViewModel.setPosture(
                                                            com.example.nexus.ui.NexusOverlayPosture.SWIPE_SHEET_HALF
                                                        )
                                                    }
                                                }
                                            },
                                            onDismiss = {
                                                com.example.stylus.StylusAndCommandPaletteEngine.closeCommandPalette()
                                            }
                                        )

                                        com.example.ui.workbench.StylusInkToPromptModal(
                                            isOpen = isInkOpen,
                                            onAttachSketchUri = { uri, caption ->
                                                viewModel.stageImage(uri)
                                                if (caption.isNotBlank()) {
                                                    viewModel.setPendingComposerPrefillText(caption)
                                                }
                                            },
                                            onClose = {
                                                com.example.stylus.StylusAndCommandPaletteEngine.closeInkCanvas()
                                            }
                                        )

                                        com.example.ui.workbench.GeminiLiveVisionStudioModal(
                                            isOpen = isLiveVisionOpen,
                                            onRequestSpeechDictation = { onSpoken ->
                                                viewModel.startVoiceToTextInput(onSpoken)
                                            },
                                            onClose = {
                                                com.example.ui.workbench.WorkbenchOverlayController.closeLiveVision()
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private var isBluetoothAudioReceiverRegistered = false
    private val bluetoothAudioRouteReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context?, intent: android.content.Intent?) {
            val action = intent?.action ?: return
            when (action) {
                android.media.AudioManager.ACTION_AUDIO_BECOMING_NOISY -> {
                    viewModel.speechRecognitionCoordinator.handleAudioRouteChanged("ACTION_AUDIO_BECOMING_NOISY")
                }
                android.media.AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED -> {
                    val scoState = intent.getIntExtra(
                        android.media.AudioManager.EXTRA_SCO_AUDIO_STATE,
                        android.media.AudioManager.SCO_AUDIO_STATE_DISCONNECTED
                    )
                    if (scoState == android.media.AudioManager.SCO_AUDIO_STATE_CONNECTED ||
                        scoState == android.media.AudioManager.SCO_AUDIO_STATE_DISCONNECTED
                    ) {
                        viewModel.speechRecognitionCoordinator.handleAudioRouteChanged(
                            "ACTION_SCO_AUDIO_STATE_UPDATED(state=$scoState)"
                        )
                    }
                }
            }
        }
    }

    private var isPlaybackReceiverRegistered = false
    private val playbackBroadcastReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context?, intent: android.content.Intent?) {
            if (intent?.action == com.example.util.ReplyNotificationHelper.ACTION_TOGGLE_AUDIO_PLAYBACK) {
                viewModel.toggleAudioPlayback()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (!isVoiceServiceBound) {
            runCatching {
                val serviceIntent = Intent(this, WakeWordVoiceService::class.java)
                isVoiceServiceBound = bindService(serviceIntent, wakeWordServiceConnection, Context.BIND_AUTO_CREATE)
            }
        }
        if (!isBluetoothAudioReceiverRegistered) {
            runCatching {
                val filter = android.content.IntentFilter().apply {
                    addAction(android.media.AudioManager.ACTION_AUDIO_BECOMING_NOISY)
                    addAction(android.media.AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED)
                }
                registerReceiver(bluetoothAudioRouteReceiver, filter)
                isBluetoothAudioReceiverRegistered = true
            }
        }
        if (!isPlaybackReceiverRegistered) {
            runCatching {
                val filter = android.content.IntentFilter(com.example.util.ReplyNotificationHelper.ACTION_TOGGLE_AUDIO_PLAYBACK)
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                    registerReceiver(playbackBroadcastReceiver, filter, android.content.Context.RECEIVER_NOT_EXPORTED)
                } else {
                    registerReceiver(playbackBroadcastReceiver, filter)
                }
                isPlaybackReceiverRegistered = true
            }
        }
        viewModel.onAppForegrounded()
        restorePersistedChatNavigationIfNeeded()
        // Pre-warm Chrome Custom Tabs off the critical launch frame so external web links open instantaneously
        window?.decorView?.post {
            com.example.util.InAppBrowserLauncher.warmUpCustomTabs(applicationContext)
        }
    }

    override fun onResume() {
        super.onResume()
        isActivityResumed = true
        viewModel.onAppResumed()
        com.example.voice.WakeWordVoiceService.resumeFromForegroundIfPausedByOs(applicationContext)
        restorePersistedChatNavigationIfNeeded()
    }

    override fun onPause() {
        isActivityResumed = false
        super.onPause()
        viewModel.onAppPaused()
    }

    override fun onStop() {
        isActivityResumed = false
        com.example.util.InAppBrowserLauncher.unbindCustomTabsService(applicationContext)
        if (isVoiceServiceBound) {
            runCatching { unbindService(wakeWordServiceConnection) }
            isVoiceServiceBound = false
            boundWakeWordService = null
        }
        if (isBluetoothAudioReceiverRegistered) {
            runCatching { unregisterReceiver(bluetoothAudioRouteReceiver) }
            isBluetoothAudioReceiverRegistered = false
        }
        if (isPlaybackReceiverRegistered) {
            runCatching { unregisterReceiver(playbackBroadcastReceiver) }
            isPlaybackReceiverRegistered = false
        }
        super.onStop()
        viewModel.onAppBackgrounded()
    }

    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent?): Boolean {
        val shortcutConfig = com.example.voice.HardwareShortcutManager.getConfig(this)
        if (shortcutConfig.matchesKeyEvent(event)) {
            val comboLabel = "${shortcutConfig.formattedComboLabel()} (In-App Key)"
            val callback = WakeWordVoiceService.onHardwareShortcutVoiceCaptureRequested
            if (callback != null) {
                callback.invoke(comboLabel)
            } else {
                com.example.voice.HardwareShortcutManager.recordTriggeredSource(comboLabel)
                WakeWordVoiceService.startServiceSafely(this, WakeWordVoiceService.ACTION_START_VOICE_SERVICE)
            }
            return true
        }
        when (keyCode) {
            android.view.KeyEvent.KEYCODE_K -> {
                if (event?.isCtrlPressed == true || event?.isMetaPressed == true) {
                    com.example.ui.workbench.WorkbenchOverlayController.setCommandPaletteRagDefault(
                        event.isShiftPressed
                    )
                    com.example.stylus.StylusAndCommandPaletteEngine.toggleCommandPalette()
                    return true
                }
            }
            android.view.KeyEvent.KEYCODE_MEDIA_PLAY,
            android.view.KeyEvent.KEYCODE_MEDIA_PAUSE,
            android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            android.view.KeyEvent.KEYCODE_HEADSETHOOK -> {
                viewModel.toggleAudioPlayback()
                return true
            }
            android.view.KeyEvent.KEYCODE_SPACE -> {
                if (event?.isCtrlPressed == true || event?.isAltPressed == true) {
                    viewModel.toggleAudioPlayback()
                    return true
                }
            }
            android.view.KeyEvent.KEYCODE_ENTER,
            android.view.KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                val unmodified = event != null &&
                    !event.isCtrlPressed &&
                    !event.isAltPressed &&
                    !event.isShiftPressed &&
                    !event.isMetaPressed &&
                    event.repeatCount == 0
                val screen = viewModel.currentScreen.value
                val onInputScreen = screen is Screen.Home || screen is Screen.Chat
                if (unmodified && onInputScreen && !viewModel.wakeWordManager.isTextInputFocused.value) {
                    viewModel.requestActivateTextInput()
                    return true
                }
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            // Strict Foreground Preservation Guard:
            // Only restore persisted chat when currently on Screen.Home; never override Screen.Settings or other sub-screens.
            val currentScreen = viewModel.currentScreen.value
            if (currentScreen is Screen.Home) {
                restorePersistedChatNavigationIfNeeded()
            }
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        configureAppCheck(this, intent)
        handleIncomingIntent(intent)
    }

    private fun restorePersistedChatNavigationIfNeeded() {
        val vmScreen = viewModel.currentScreen.value
        if (vmScreen !is Screen.Home) {
            return
        }
        if (viewModel.restoreActiveChatFromSavedStateIfPresent()) {
            return
        }
    }

    private fun hasActionableIncomingIntent(intent: android.content.Intent?): Boolean {
        if (intent == null) return false
        if (intent.getBooleanExtra("com.example.extra.INCOMING_INTENT_CONSUMED", false)) return false
        val action = intent.action
        if (action == android.content.Intent.ACTION_SEND ||
            action == android.content.Intent.ACTION_SEND_MULTIPLE ||
            action == android.content.Intent.ACTION_PROCESS_TEXT ||
            action == android.content.Intent.ACTION_ASSIST ||
            action == android.content.Intent.ACTION_VOICE_COMMAND ||
            action == com.example.coupler.GeminiCouplerBridge.TELLINOR_ACTION_PROJECT_COUPLER
        ) return true
        if (action == android.content.Intent.ACTION_VIEW && intent.data != null) return true
        val extras = intent.extras ?: return false
        return extras.getBoolean(com.example.heartbeat.BackupReminderWorker.EXTRA_OPEN_BACKUP_EXPORT, false) ||
            extras.getBoolean(com.example.studio.reddit.RedditReplyWatcherManager.EXTRA_OPEN_REDDIT_WATCHER, false) ||
            extras.getBoolean(com.example.util.ReplyNotificationHelper.EXTRA_VOICE_HEALTH_RETRY_LISTENING, false) ||
            extras.getBoolean(com.example.util.ReplyNotificationHelper.EXTRA_OPEN_VOICE_DIAGNOSTICS, false) ||
            extras.getBoolean(com.example.voice.HardwareShortcutManager.EXTRA_HARDWARE_SHORTCUT_CAPTURE, false) ||
            !extras.getString(com.example.widget.QuickVoiceWidgetProvider.EXTRA_QUICK_WIDGET_MODE).isNullOrBlank() ||
            extras.getLong(com.example.heartbeat.HeartbeatAlarmReceiver.EXTRA_TARGET_CHAT_ID, -1L) != -1L ||
            extras.getLong(com.example.reminder.ContextualReminderManager.EXTRA_REMINDER_CHAT_ID, -1L) != -1L ||
            extras.getLong(WakeWordVoiceService.EXTRA_WAKE_TARGET_CHAT_ID, -1L) != -1L ||
            !extras.getString(WakeWordVoiceService.EXTRA_WAKE_MATCHED_PHRASE).isNullOrBlank() ||
            !extras.getString(WakeWordVoiceService.EXTRA_WAKE_INITIAL_QUERY).isNullOrBlank()
    }

    private fun handleIncomingIntent(intent: android.content.Intent?) {
        if (intent == null) {
            restorePersistedChatNavigationIfNeeded()
            return
        }
        if (intent.getBooleanExtra("com.example.extra.INCOMING_INTENT_CONSUMED", false)) {
            restorePersistedChatNavigationIfNeeded()
            return
        }

        val openBackupExport = intent.getBooleanExtra(com.example.heartbeat.BackupReminderWorker.EXTRA_OPEN_BACKUP_EXPORT, false)
        if (openBackupExport) {
            incomingOpenBackupExport.value = true
        }
        val openRedditWatcher = intent.getBooleanExtra(
            com.example.studio.reddit.RedditReplyWatcherManager.EXTRA_OPEN_REDDIT_WATCHER,
            false
        )
        val retryVoiceHealthListening = intent.getBooleanExtra(
            com.example.util.ReplyNotificationHelper.EXTRA_VOICE_HEALTH_RETRY_LISTENING,
            false
        )
        val openVoiceHealthDiagnostics = intent.getBooleanExtra(
            com.example.util.ReplyNotificationHelper.EXTRA_OPEN_VOICE_DIAGNOSTICS,
            false
        )
        val hardwareShortcutCapture = intent.getBooleanExtra(
            com.example.voice.HardwareShortcutManager.EXTRA_HARDWARE_SHORTCUT_CAPTURE,
            false
        )
        val quickWidgetMode = intent.getStringExtra(
            com.example.widget.QuickVoiceWidgetProvider.EXTRA_QUICK_WIDGET_MODE
        )
        val isAssistOrVoiceIntent =
            intent.action == android.content.Intent.ACTION_ASSIST ||
                intent.action == android.content.Intent.ACTION_VOICE_COMMAND
        val targetChatId = intent.getLongExtra(com.example.heartbeat.HeartbeatAlarmReceiver.EXTRA_TARGET_CHAT_ID, -1L)
        val reminderChatId = intent.getLongExtra(com.example.reminder.ContextualReminderManager.EXTRA_REMINDER_CHAT_ID, -1L)
        val wakeTargetChatId = intent.getLongExtra(WakeWordVoiceService.EXTRA_WAKE_TARGET_CHAT_ID, -1L)
        val wakeMatchedPhrase = intent.getStringExtra(WakeWordVoiceService.EXTRA_WAKE_MATCHED_PHRASE)
        val wakeInitialQuery = intent.getStringExtra(WakeWordVoiceService.EXTRA_WAKE_INITIAL_QUERY)
        val isOneShotPayload = openBackupExport ||
            openRedditWatcher ||
            retryVoiceHealthListening ||
            openVoiceHealthDiagnostics ||
            hardwareShortcutCapture ||
            !quickWidgetMode.isNullOrBlank() ||
            isAssistOrVoiceIntent ||
            targetChatId != -1L ||
            reminderChatId != -1L ||
            wakeTargetChatId != -1L ||
            !wakeMatchedPhrase.isNullOrBlank() ||
            !wakeInitialQuery.isNullOrBlank() ||
            intent.action == android.content.Intent.ACTION_SEND ||
            intent.action == android.content.Intent.ACTION_SEND_MULTIPLE ||
            intent.action == android.content.Intent.ACTION_PROCESS_TEXT ||
            intent.action == com.example.coupler.GeminiCouplerBridge.TELLINOR_ACTION_PROJECT_COUPLER ||
            (intent.action == android.content.Intent.ACTION_VIEW && intent.data != null)
        if (isOneShotPayload) {
            intent.putExtra("com.example.extra.INCOMING_INTENT_CONSUMED", true)
        }
        if (!quickWidgetMode.isNullOrBlank()) {
            when (quickWidgetMode) {
                com.example.widget.QuickVoiceWidgetProvider.MODE_LIVE_VISION -> {
                    com.example.ui.workbench.WorkbenchOverlayController.openLiveVision()
                }
                com.example.widget.QuickVoiceWidgetProvider.MODE_HANDS_FREE -> {
                    viewModel.toggleHandsFreeVoice(true)
                }
                com.example.widget.QuickVoiceWidgetProvider.MODE_INSTANT_DICTATE -> {
                    WakeWordVoiceService.startServiceSafely(this, WakeWordVoiceService.ACTION_START_VOICE_SERVICE)
                    viewModel.onUserTappedInChatMicButton()
                }
            }
            return
        }
        if (hardwareShortcutCapture || (isAssistOrVoiceIntent && com.example.voice.HardwareShortcutManager.getConfig(this).assistIntentEnabled)) {
            val sourceLabel = if (hardwareShortcutCapture) {
                "Quick Settings Tile / Hardware Shortcut"
            } else {
                "System Assist / Voice Key"
            }
            val callback = WakeWordVoiceService.onHardwareShortcutVoiceCaptureRequested
            if (callback != null) {
                callback.invoke(sourceLabel)
            } else {
                com.example.voice.HardwareShortcutManager.recordTriggeredSource(sourceLabel)
                WakeWordVoiceService.startServiceSafely(this, WakeWordVoiceService.ACTION_START_VOICE_SERVICE)
            }
            return
        }
        if (retryVoiceHealthListening) {
            com.example.util.ReplyNotificationHelper.dismissVoiceHealthAlertNotification(this)
            viewModel.exitSleepModeAndResumeListening(reason = "Retried from Voice Health alert")
            return
        }
        if (openVoiceHealthDiagnostics) {
            com.example.util.ReplyNotificationHelper.dismissVoiceHealthAlertNotification(this)
            viewModel.navigateToSettingsTab(com.example.ui.components.SettingsSectionTab.DIAGNOSTICS)
            viewModel.navigateToScreen(Screen.Settings)
            return
        }
        if (openRedditWatcher) {
            viewModel.navigateToScreen(Screen.RedditWatchedPosts)
            return
        }

        if (!wakeMatchedPhrase.isNullOrBlank()) {
            WakeWordVoiceService.stopAndReleaseServiceAudioRecordSynchronously("wake_word_detected")
            if (!wakeInitialQuery.isNullOrBlank()) {
                viewModel.setPendingWakeQuery(wakeInitialQuery)
            }
        }
        val resolvedTargetChatId = when {
            wakeTargetChatId != -1L -> wakeTargetChatId
            reminderChatId != -1L -> reminderChatId
            targetChatId != -1L -> targetChatId
            else -> -1L
        }
        val wakeAutoStartListening = intent.getBooleanExtra(
            WakeWordVoiceService.EXTRA_WAKE_AUTO_START_LISTENING,
            wakeInitialQuery.isNullOrBlank()
        )
        if (wakeTargetChatId != -1L || !wakeMatchedPhrase.isNullOrBlank()) {
            nexusWorkspaceViewModel.setPosture(com.example.nexus.ui.NexusOverlayPosture.MINIMIZED_PILL)
            com.example.ui.components.GlobalDrawerController.closeLeftNavDrawer()
            com.example.ui.components.GlobalDrawerController.closeRightQuickActionDrawer()
            WakeWordVoiceService.cancelWakeWordReadyCueNotification(this)
            viewModel.handleIncomingBackgroundWakeIntent(
                matchedPhrase = wakeMatchedPhrase,
                explicitTargetChatId = wakeTargetChatId.takeIf { it > 0L },
                initialQuery = wakeInitialQuery,
                autoStartListening = wakeAutoStartListening
            )
        } else if (resolvedTargetChatId > 0L) {
            val availableChats = viewModel.allChats.value.ifEmpty { viewModel.getAvailableActiveChatsSync() }
            val validTarget = availableChats.firstOrNull { it.id == resolvedTargetChatId }
            if (validTarget != null) {
                viewModel.openChat(validTarget.id)
            } else if (availableChats.isEmpty()) {
                viewModel.triggerNoChatsFoundEmptyState(
                    matchedPhrase = "Hey Gemini",
                    initialQuery = null,
                    source = "incoming_target_intent"
                )
            }
        } else {
            // Do NOT reset currentScreen to Screen.Home on plain ACTION_MAIN or resume intents
            // if a chat is already open or persisted in SavedStateHandle[KEY_SAVED_ACTIVE_CHAT_ID]
            restorePersistedChatNavigationIfNeeded()
        }

        if (intent.action == android.content.Intent.ACTION_SEND_MULTIPLE) {
            @Suppress("DEPRECATION")
            val multiUris = intent.getParcelableArrayListExtra<android.net.Uri>(android.content.Intent.EXTRA_STREAM)
                ?.filterNotNull()
                .orEmpty()
            val textExtra = intent.getStringExtra(android.content.Intent.EXTRA_TEXT).orEmpty()
            if (multiUris.isNotEmpty() || textExtra.isNotBlank()) {
                com.example.ui.workbench.WorkbenchOverlayController.stageIncomingShare(
                    com.example.ui.workbench.IncomingWorkbenchSharePayload(
                        textOrUrl = textExtra,
                        streamUris = multiUris,
                        mimeType = intent.type ?: "image/*"
                    )
                )
            }
        } else if (intent.action == android.content.Intent.ACTION_SEND ||
            intent.action == android.content.Intent.ACTION_PROCESS_TEXT ||
            intent.action == com.example.coupler.GeminiCouplerBridge.TELLINOR_ACTION_PROJECT_COUPLER
        ) {
            val sharedTextPayload = intent.getStringExtra(android.content.Intent.EXTRA_TEXT)
                ?: intent.getStringExtra(android.content.Intent.EXTRA_PROCESS_TEXT)
            if (!sharedTextPayload.isNullOrBlank() &&
                com.example.coupler.GeminiCouplerBridge.isTellinorCouplerPayload(sharedTextPayload)
            ) {
                viewModel.ingestIncomingTellinorCouplerPayload(sharedTextPayload) { targetId ->
                    if (targetId > 0L) {
                        Toast.makeText(this, "Loaded Tellinor Coupler project session", Toast.LENGTH_SHORT).show()
                    }
                }
                return
            }
            if (intent.action == android.content.Intent.ACTION_PROCESS_TEXT ||
                intent.action == com.example.coupler.GeminiCouplerBridge.TELLINOR_ACTION_PROJECT_COUPLER
            ) {
                if (!sharedTextPayload.isNullOrBlank()) {
                    val activeId = viewModel.currentChatId.value
                    if (activeId != null && activeId > 0L) {
                        viewModel.setPendingComposerPrefillText(sharedTextPayload)
                        viewModel.openChat(activeId)
                    } else {
                        incomingSharedText.value = sharedTextPayload
                    }
                }
                return
            }
            if (intent.type?.startsWith("text/") == true || !sharedTextPayload.isNullOrBlank()) {
                @Suppress("DEPRECATION")
                val sharedUri = intent.getParcelableExtra<android.net.Uri>(android.content.Intent.EXTRA_STREAM)
                if (sharedUri != null) {
                    handlePickedFileUri(
                        uri = sharedUri,
                        targetChatId = viewModel.currentChatId.value,
                        action = FileProcessingService.ACTION_PROCESS_FILE_IMPORT
                    )
                } else if (!sharedTextPayload.isNullOrBlank()) {
                    val trimmed = sharedTextPayload.trim()
                    if (WebLinkHistoryManager.isDirectUrlOrDomain(trimmed)) {
                        val normalizedUrl = WebLinkHistoryManager.normalizeDirectUrl(trimmed)
                        viewModel.recordIncomingExternalLink(normalizedUrl)
                        incomingExternalWebUrl.value = normalizedUrl
                    } else {
                        incomingSharedText.value = sharedTextPayload
                    }
                }
            } else if (intent.type?.startsWith("image/") == true) {
                @Suppress("DEPRECATION")
                val imageUri = intent.getParcelableExtra<android.net.Uri>(android.content.Intent.EXTRA_STREAM)
                if (imageUri != null) {
                    viewModel.stageImage(imageUri)
                    Toast.makeText(this, "Incoming screenshot staged for Coupler!", Toast.LENGTH_SHORT).show()
                }
            } else if (intent.type == "application/pdf") {
                @Suppress("DEPRECATION")
                val pdfUri = intent.getParcelableExtra<android.net.Uri>(android.content.Intent.EXTRA_STREAM)
                if (pdfUri != null) {
                    com.example.ui.workbench.WorkbenchOverlayController.stageIncomingShare(
                        com.example.ui.workbench.IncomingWorkbenchSharePayload(
                            textOrUrl = sharedTextPayload.orEmpty(),
                            streamUris = listOf(pdfUri),
                            mimeType = "application/pdf"
                        )
                    )
                }
            } else {
                @Suppress("DEPRECATION")
                val streamUri = intent.getParcelableExtra<android.net.Uri>(android.content.Intent.EXTRA_STREAM)
                if (streamUri != null) {
                    handlePickedFileUri(
                        uri = streamUri,
                        targetChatId = viewModel.currentChatId.value,
                        action = FileProcessingService.ACTION_PROCESS_FILE_IMPORT
                    )
                }
            }
        } else if (intent.action == android.content.Intent.ACTION_VIEW) {
            val dataUri = intent.data
            if (dataUri != null) {
                val scheme = dataUri.scheme?.lowercase()
                if (com.example.mesh.MeshContracts.isSupportedMeshDeepLinkScheme(scheme) &&
                    dataUri.host.equals(com.example.mesh.MeshContracts.HOST_MESH, ignoreCase = true)
                ) {
                    val meshEnvelope = com.example.mesh.MeshCommandDispatcher.handleIncomingMeshDeepLinkIntent(this, intent)
                    val wsFromInvite = meshEnvelope?.workspaceId?.trim().orEmpty()
                    if (wsFromInvite.isNotBlank()) {
                        com.example.mesh.MeshPreferencesStore.setActiveWorkspaceId(this, wsFromInvite)
                        lifecycleScope.launch {
                            com.example.mesh.MeshCloudSyncRepository.publishCaptureNodePresence(
                                context = applicationContext,
                                isOnline = true,
                                lastCommandPrefix = "Workspace Join",
                                workspaceIdOverride = wsFromInvite
                            )
                        }
                    }
                    val targetChat = meshEnvelope?.chatId
                    if (targetChat != null && targetChat > 0L) {
                        viewModel.openChat(targetChat)
                    } else {
                        viewModel.navigateToSettingsTab(com.example.ui.components.SettingsSectionTab.DIAGNOSTICS)
                        viewModel.navigateToScreen(Screen.Settings)
                    }
                    Toast.makeText(
                        this,
                        "Hardware Mesh handoff: ${meshEnvelope?.title ?: "${scheme}://mesh"}",
                        Toast.LENGTH_SHORT
                    ).show()
                } else if (com.example.navigation.GemiDeepLinkRouter.isSupportedDeepLinkScheme(scheme)) {
                    val parsedDeepLink = com.example.navigation.GemiDeepLinkRouter.parseAndSanitize(dataUri)
                    if (parsedDeepLink is com.example.navigation.GemiDeepLinkTarget.Invalid) {
                        Toast.makeText(this, "Blocked unsafe link: ${parsedDeepLink.reason}", Toast.LENGTH_SHORT).show()
                    }
                    parsedDeepLink?.let { target ->
                        viewModel.executeGemiDeepLinkTarget(target) { urlString ->
                            viewModel.recordIncomingExternalLink(urlString)
                            incomingExternalWebUrl.value = urlString
                        }
                    }
                } else if (scheme == "http" || scheme == "https") {
                    val urlString = dataUri.toString()
                    viewModel.recordIncomingExternalLink(urlString)
                    incomingExternalWebUrl.value = urlString
                } else {
                    handlePickedFileUri(
                        uri = dataUri,
                        targetChatId = viewModel.currentChatId.value,
                        action = FileProcessingService.ACTION_PROCESS_FILE_IMPORT
                    )
                }
            }
        }
    }

    /**
     * Builds an ACTION_OPEN_DOCUMENT file picker Intent filtered specifically for
     * .md, .txt, .pdf, .doc, .html, and .json files.
     */
    fun createSupportedFilePickerIntent(): Intent = Companion.createSupportedFilePickerIntent()

    internal fun triggerStylusVoiceFsmGesture(): com.example.voice.VoiceFsmActionResult {
        val now = android.os.SystemClock.elapsedRealtime()
        if (lastStylusFsmGestureAtMs > 0L && (now - lastStylusFsmGestureAtMs) < 250L) {
            return com.example.voice.VoiceFsmActionResult.NoOp
        }
        lastStylusFsmGestureAtMs = now
        if (com.example.stylus.StylusAndCommandPaletteEngine.primaryStylusAction.value ==
            com.example.stylus.StylusQuickAction.OPEN_INK_CANVAS
        ) {
            com.example.stylus.StylusAndCommandPaletteEngine.openInkCanvas()
            return com.example.voice.VoiceFsmActionResult.NoOp
        }
        return viewModel.handleVoiceHudGesture(
            gesture = com.example.voice.VoiceFsmGesture.SPEN_BUTTON_OR_STYLUS_HUD,
            onOpenDiagnostics = {
                viewModel.navigateToSettingsTab(com.example.ui.components.SettingsSectionTab.DIAGNOSTICS)
                viewModel.navigateToScreen(Screen.Settings)
            }
        )
    }

    override fun dispatchGenericMotionEvent(ev: MotionEvent?): Boolean {
        if (com.example.voice.VoiceGestureManager.isStylusPrimaryButtonEvent(ev)) {
            triggerStylusVoiceFsmGesture()
            return true
        }
        return super.dispatchGenericMotionEvent(ev)
    }

    override fun dispatchTouchEvent(ev: MotionEvent?): Boolean {
        if (com.example.voice.VoiceGestureManager.isStylusPrimaryButtonEvent(ev)) {
            triggerStylusVoiceFsmGesture()
            return true
        }
        return super.dispatchTouchEvent(ev)
    }

    /**
     * File picker intent result handler that validates the selected URI against
     * supported formats (.md, .txt, .pdf, .doc, .html, .json), persists read URI permission,
     * and dispatches the URI to the background FileProcessingService.
     */
    fun handlePickedFileUri(
        uri: Uri?,
        targetChatId: Long? = viewModel.currentChatId.value,
        action: String = FileProcessingService.ACTION_PROCESS_FILE_IMPORT
    ): Boolean = Companion.handlePickedFileUri(this, uri, targetChatId, action)

    companion object {
        /**
         * Builds an ACTION_OPEN_DOCUMENT file picker Intent filtered specifically for
         * .md, .txt, .pdf, .doc, .html, and .json files.
         */
        fun createSupportedFilePickerIntent(): Intent {
            return FileProcessingService.createFilePickerIntent()
        }

        /**
         * Validates the selected file URI against .md, .txt, .pdf, .doc, .html, and .json formats,
         * persists read URI permission, and passes the URI to the background FileProcessingService.
         */
        fun handlePickedFileUri(
            context: Context,
            uri: Uri?,
            targetChatId: Long? = null,
            action: String = FileProcessingService.ACTION_PROCESS_FILE_IMPORT
        ): Boolean {
            if (uri == null) return false

            try {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: Exception) {}

            val fileName = FileProcessingService.resolveFileName(context, uri)
            val mimeType = FileProcessingService.resolveMimeType(context, uri, fileName)

            if (!FileProcessingService.isSupportedFile(fileName, mimeType)) {
                Toast.makeText(
                    context,
                    "Unsupported file type ($fileName). Please select a .md, .txt, .pdf, .zip, .doc, .html, or .json file.",
                    Toast.LENGTH_SHORT
                ).show()
                return false
            }

            FileProcessingService.startServiceForUri(
                context = context,
                uri = uri,
                targetChatId = targetChatId,
                action = action
            )
            return true
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainApp(
    viewModel: MainViewModel,
    authViewModel: com.example.ui.auth.AuthViewModel = androidx.lifecycle.viewmodel.compose.viewModel(),
    wakeWordViewModelProvider: () -> WakeWordViewModel = {
        WakeWordViewModel(viewModel.wakeWordRepository)
    },
    sessionStatisticsViewModel: com.example.ui.SessionStatisticsViewModel? = null,
    nexusWorkspaceViewModel: com.example.nexus.ui.NexusWorkspaceViewModel? = null,
    isFirstFrameRendered: Boolean = true,
    currentScreen: Screen,
    onNavigate: (Screen) -> Unit,
    incomingSharedText: String? = null,
    incomingExternalWebUrl: String? = null,
    incomingOpenBackupExport: Boolean = false,
    onClearIncomingSharedText: () -> Unit = {},
    onClearIncomingExternalWebUrl: () -> Unit = {},
    onClearIncomingOpenBackupExport: () -> Unit = {},
    renderGlobalOverlaysInMainApp: Boolean = true,
    externalPowerExitRequest: Boolean = false,
    onConsumeExternalPowerExitRequest: () -> Unit = {}
) {
    val context = androidx.compose.ui.platform.LocalContext.current

    val chats by viewModel.allChats.collectAsStateWithLifecycle()
    val currentChatId by viewModel.currentChatId.collectAsStateWithLifecycle()
    val currentChat by viewModel.currentChat.collectAsStateWithLifecycle()
    val sessionStatisticsState = sessionStatisticsViewModel?.uiState?.collectAsStateWithLifecycle()?.value

    // Persistence & Custom Prompts
    val defaultPersistenceEnabled by viewModel.defaultPersistenceEnabled.collectAsStateWithLifecycle()
    val preserveCacheAcrossSessions by viewModel.preserveCacheAcrossSessions.collectAsStateWithLifecycle()
    val heartbeatPingOnlyMode by viewModel.heartbeatPingOnlyMode.collectAsStateWithLifecycle()
    val customPrompts by viewModel.customPrompts.collectAsStateWithLifecycle()
    val appTheme by viewModel.appTheme.collectAsStateWithLifecycle()

    // Hands-Free Voice Dictation & Triggers
    val dictateTrigger by viewModel.dictateTrigger.collectAsStateWithLifecycle()
    val sendTrigger by viewModel.sendTrigger.collectAsStateWithLifecycle()
    val heartbeatTrigger by viewModel.heartbeatTrigger.collectAsStateWithLifecycle()
    val isHandsFreeActive by viewModel.isHandsFreeActive.collectAsStateWithLifecycle()
    val handsFreeVoiceState by viewModel.handsFreeVoiceState.collectAsStateWithLifecycle()
    val voiceActivityState by viewModel.voiceActivityState.collectAsStateWithLifecycle()
    val currentDraftText by viewModel.currentDraftText.collectAsStateWithLifecycle()
    val wakeRetriggerEventId by viewModel.wakeRetriggerEventId.collectAsStateWithLifecycle()
    val pendingWakeQuery by viewModel.pendingWakeQuery.collectAsStateWithLifecycle()
    val pendingVoiceNavigationRoute by viewModel.pendingVoiceNavigationRoute.collectAsStateWithLifecycle()
    val isNavigatingViaVoiceCommand by viewModel.isNavigatingViaVoiceCommand.collectAsStateWithLifecycle()
    val hasWindowFocus by viewModel.hasWindowFocus.collectAsStateWithLifecycle()

    // Active stopwatch/timer tracking state for listed chats
    val activeTimerChatIds by viewModel.activeTimerChatIds.collectAsStateWithLifecycle()
    val liveTrackedSeconds by viewModel.liveTrackedSeconds.collectAsStateWithLifecycle()
    val openChatTimerSeconds by viewModel.openChatTimerSeconds.collectAsStateWithLifecycle()
    val isOpenChatTimerRunning by viewModel.isOpenChatTimerRunning.collectAsStateWithLifecycle()
    val showUsageLimitsComparison by viewModel.showUsageLimitsComparison.collectAsStateWithLifecycle()

    // Buffered hot memory messages to prevent freezing
    val hotMessages by viewModel.hotMessages.collectAsStateWithLifecycle()
    val bufferMetrics by viewModel.bufferMetrics.collectAsStateWithLifecycle()
    val relayServerState by viewModel.relayServerState.collectAsStateWithLifecycle()
    val nexusBridgeState by viewModel.nexusBridgeState.collectAsStateWithLifecycle()
    val hasMoreOlderMessages by viewModel.hasMoreOlderMessages.collectAsStateWithLifecycle()
    val isLoadingOlder by viewModel.isLoadingOlder.collectAsStateWithLifecycle()

    val streamingText by viewModel.streamingText.collectAsStateWithLifecycle()
    val isGenerating by viewModel.isGenerating.collectAsStateWithLifecycle()
    val errorMessage by viewModel.errorMessage.collectAsStateWithLifecycle()
    val triggerBanner by viewModel.triggerBanner.collectAsStateWithLifecycle()
    val isAutoSpeakEnabled by viewModel.isAutoSpeakEnabled.collectAsStateWithLifecycle()
    val assistantVoiceVolume by viewModel.assistantVoiceVolume.collectAsStateWithLifecycle()
    val wakeWordSensitivity by viewModel.wakeWordSensitivity.collectAsStateWithLifecycle()
    val isSleepMode by viewModel.isSleepMode.collectAsStateWithLifecycle()
    val sleepModeReason by viewModel.sleepModeReason.collectAsStateWithLifecycle()
    val backgroundCueOnlyMode by viewModel.backgroundCueOnlyMode.collectAsStateWithLifecycle()
    val wakeReadyVisualCue by viewModel.wakeReadyVisualCue.collectAsStateWithLifecycle()
    val currentUserEmail by viewModel.currentUserEmail.collectAsStateWithLifecycle()
    val currentUserDisplayName by viewModel.currentUserDisplayName.collectAsStateWithLifecycle()
    val cloudSyncStatus by viewModel.cloudSyncStatus.collectAsStateWithLifecycle()
    val cloudBackupChats by viewModel.cloudBackupChats.collectAsStateWithLifecycle()
    val cloudBackupMessages by viewModel.cloudBackupMessages.collectAsStateWithLifecycle()
    val isCloudOperationInProgress by viewModel.isCloudOperationInProgress.collectAsStateWithLifecycle()
    val cloudVaultStatusMessage by viewModel.cloudVaultStatusMessage.collectAsStateWithLifecycle()
    val favoriteChatIds by viewModel.favoriteChatIds.collectAsStateWithLifecycle()
    val pinnedChatIds by viewModel.pinnedChatIds.collectAsStateWithLifecycle()
    val contextualRoutingEnabled by viewModel.contextualRoutingEnabled.collectAsStateWithLifecycle()
    val promptFavoritesOnWake by viewModel.promptFavoritesOnWake.collectAsStateWithLifecycle()
    val lastHygieneResetMessage by viewModel.lastHygieneResetMessage.collectAsStateWithLifecycle()
    val wakeConversationSummary by viewModel.wakeConversationSummary.collectAsStateWithLifecycle()
    val showWakeFavoritesPickerDialog by viewModel.showWakeFavoritesPickerDialog.collectAsStateWithLifecycle()
    val lastDetectedWakePhrase by viewModel.lastDetectedWakePhrase.collectAsStateWithLifecycle()
    val authScope = rememberCoroutineScope()

    var showControlSheet by remember { mutableStateOf(false) }
    var showImageGenDialog by remember { mutableStateOf(false) }
    var showPowerConfirmDialog by remember { mutableStateOf(false) }
    var showBackupExportDialog by remember { mutableStateOf(false) }
    var showImportExportHub by remember { mutableStateOf(false) }
    var pendingSafZipBytes by remember { mutableStateOf<ByteArray?>(null) }
    var pendingSafDocumentBytes by remember { mutableStateOf<ByteArray?>(null) }
    var pendingChatZipPromptChat by remember { mutableStateOf<ChatSession?>(null) }
    var pendingChatZipPromptMessages by remember { mutableStateOf<List<com.example.data.model.ChatMessage>>(emptyList()) }
    val chatPdfPreviewSession by viewModel.chatPdfPreviewSession.collectAsStateWithLifecycle()

    LaunchedEffect(externalPowerExitRequest) {
        if (externalPowerExitRequest) {
            showPowerConfirmDialog = true
            onConsumeExternalPowerExitRequest()
        }
    }

    LaunchedEffect(incomingOpenBackupExport) {
        if (incomingOpenBackupExport) {
            showBackupExportDialog = true
            onClearIncomingOpenBackupExport()
        }
    }

    val exportDocLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/plain")
    ) { uri: Uri? ->
        if (uri != null) {
            try {
                val content = viewModel.exportCurrentChatAsPlainText()
                context.contentResolver.openOutputStream(uri)?.use { stream ->
                    stream.write(content.toByteArray(Charsets.UTF_8))
                }
                Toast.makeText(context, "Chat exported successfully!", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Toast.makeText(context, "Export failed: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    val saveJsonBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri: Uri? ->
        if (uri != null) {
            sessionStatisticsViewModel?.saveBackupToDocumentUri(
                context = context,
                targetUri = uri,
                format = com.example.util.BackupExportFormat.JSON
            ) { _, msg ->
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            }
        }
    }

    val saveCsvBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/csv")
    ) { uri: Uri? ->
        if (uri != null) {
            sessionStatisticsViewModel?.saveBackupToDocumentUri(
                context = context,
                targetUri = uri,
                format = com.example.util.BackupExportFormat.CSV
            ) { _, msg ->
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            }
        }
    }

    val launchSaveBackupToDevice: (com.example.util.BackupExportFormat) -> Unit = { format ->
        val suggestedName = com.example.util.ChatLogJsonExporter.buildSuggestedBackupFileName(format)
        when (format) {
            com.example.util.BackupExportFormat.JSON -> saveJsonBackupLauncher.launch(suggestedName)
            com.example.util.BackupExportFormat.CSV -> saveCsvBackupLauncher.launch(suggestedName)
        }
    }

    val saveChatZipSafLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/zip")
    ) { uri: Uri? ->
        val bytes = pendingSafZipBytes
        pendingSafZipBytes = null
        if (uri != null && bytes != null) {
            authScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                val res = runCatching {
                    context.contentResolver.openOutputStream(uri)?.use { stream ->
                        stream.write(bytes)
                        stream.flush()
                    } ?: error("Unable to open SAF output stream")
                }
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                    res.onSuccess {
                        Toast.makeText(context, "Saved ZIP export via SAF.", Toast.LENGTH_SHORT).show()
                    }.onFailure { err ->
                        Toast.makeText(context, "ZIP SAF save failed: ${err.localizedMessage ?: "error"}", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    val saveWorkbenchDocumentSafLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("*/*")
    ) { uri: Uri? ->
        val bytes = pendingSafDocumentBytes
        pendingSafDocumentBytes = null
        if (uri != null && bytes != null) {
            authScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                val res = runCatching {
                    context.contentResolver.openOutputStream(uri)?.use { stream ->
                        stream.write(bytes)
                        stream.flush()
                    } ?: error("Unable to open SAF output stream")
                }
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                    res.onSuccess {
                        Toast.makeText(context, "Saved document via SAF.", Toast.LENGTH_SHORT).show()
                    }.onFailure { err ->
                        Toast.makeText(context, "Document SAF save failed: ${err.localizedMessage ?: "error"}", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    val openPdfForSplitLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            viewModel.openChatPdfPreviewFromUri(uri.toString())
        }
    }

    val hubImportFileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            val activity = context as? MainActivity
            val started = activity?.handlePickedFileUri(
                uri = uri,
                targetChatId = null,
                action = FileProcessingService.ACTION_PROCESS_IMPORT_HUB_FILE
            ) ?: run {
                FileProcessingService.startServiceForUri(
                    context = context,
                    uri = uri,
                    targetChatId = null,
                    action = FileProcessingService.ACTION_PROCESS_IMPORT_HUB_FILE
                )
                true
            }
            if (started) {
                Toast.makeText(context, "Importing selected archive / document offline…", Toast.LENGTH_SHORT).show()
            }
        }
    }

    val executeSingleChatZipExport: (ChatSession?, List<com.example.data.model.ChatMessage>, Boolean, Boolean) -> Unit = { chat, messages, includeLocalAttachments, saveViaSaf ->
        authScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val exportRes = runCatching {
                val built = com.example.nexus.engine.SingleChatZipExporter.buildSingleChatZipArchive(
                    context = context,
                    chat = chat,
                    messages = messages,
                    includeLocalAttachments = includeLocalAttachments
                )
                val savedFile = com.example.nexus.engine.SingleChatZipExporter.saveZipAtomicallyToLocalExports(
                    context = context,
                    fileName = built.fileName,
                    zipBytes = built.zipBytes
                )
                built to savedFile
            }
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                exportRes.onSuccess { (built, savedFile) ->
                    Toast.makeText(
                        context,
                        "Saved ${savedFile.name} (${built.messageCount} msgs, ${built.pinnedCount} pins, ${built.includedAttachmentFiles.size} file(s))",
                        Toast.LENGTH_LONG
                    ).show()
                    if (saveViaSaf) {
                        pendingSafZipBytes = built.zipBytes
                        saveChatZipSafLauncher.launch(built.fileName)
                    }
                }.onFailure { err ->
                    Toast.makeText(
                        context,
                        "Chat ZIP export failed: ${err.localizedMessage ?: "error"}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    val requestExportChatAsZipDirect: (ChatSession, List<com.example.data.model.ChatMessage>) -> Unit = { chat, messages ->
        val localAttachments = com.example.nexus.engine.SingleChatZipExporter.findLocalAttachmentsForChat(context, messages)
        if (localAttachments.isNotEmpty()) {
            pendingChatZipPromptChat = chat
            pendingChatZipPromptMessages = messages
        } else {
            executeSingleChatZipExport(chat, messages, false, true)
        }
    }

    val launchShareBackupFile: (com.example.util.BackupExportFormat) -> Unit = { format ->
        if (sessionStatisticsViewModel != null) {
            sessionStatisticsViewModel.shareBackup(
                context = context,
                format = format,
                onError = { err ->
                    Toast.makeText(context, "Export failed: $err", Toast.LENGTH_SHORT).show()
                }
            )
        } else {
            viewModel.shareChatInteractionLogsAsJson(
                context = context,
                chatId = null,
                onError = { err ->
                    Toast.makeText(context, "Export failed: $err", Toast.LENGTH_SHORT).show()
                }
            )
        }
    }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        if (uri != null) {
            val mimeType = context.contentResolver.getType(uri) ?: "image/jpeg"
            viewModel.stageMediaForAnalysis(uri, mimeType)
            Toast.makeText(context, "Media attached for analysis. Send a message to start.", Toast.LENGTH_SHORT).show()
        }
    }

    val handleCreateNewWakeTargetChat: (String, String) -> Unit = { newTitle, wakePhrase ->
        val newChat = com.example.data.model.ChatSession(
            title = newTitle.trim().ifBlank { "Voice Assistant Chat" },
            wakeWord = wakePhrase.trim().ifBlank { "Hey Gemini" },
            isDefaultWakeChat = true,
            isPersistent = defaultPersistenceEnabled
        )
        viewModel.saveChat(newChat) { newId ->
            viewModel.setDefaultWakeChat(newId)
            Toast.makeText(
                context,
                "Created \"${newChat.title}\" as active wake target chat!",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    val isListening by viewModel.isPassiveEngineActivelyListening.collectAsStateWithLifecycle()
    val isSpeechRecognizerListening by viewModel.isSpeechRecognizerListening.collectAsStateWithLifecycle()
    val speechRecognizerRmsDb by viewModel.speechRecognizerRmsDb.collectAsStateWithLifecycle()
    val isChatTurnRecording by viewModel.isChatTurnRecording.collectAsStateWithLifecycle()
    val isInChatDictationActive by viewModel.isInChatDictationActive.collectAsStateWithLifecycle()
    val isUserVoiceTurn by viewModel.isUserVoiceTurn.collectAsStateWithLifecycle()
    val rawAudioRmsDb by viewModel.wakeWordManager.audioRmsDb.collectAsStateWithLifecycle()
    val audioRmsDb = maxOf(rawAudioRmsDb, speechRecognizerRmsDb)
    val statusMessage by viewModel.wakeWordManager.statusMessage.collectAsStateWithLifecycle()
    val lastHeardText by viewModel.wakeWordManager.lastHeardText.collectAsStateWithLifecycle()
    val attachedImageUri by viewModel.attachedImageUri.collectAsStateWithLifecycle()
    val stagedAttachment by viewModel.stagedAttachment.collectAsStateWithLifecycle()
    val stagedImageUri by viewModel.stagedImageUri.collectAsStateWithLifecycle()
    val stagedImageInfo by viewModel.stagedImageInfo.collectAsStateWithLifecycle()
    val screenshotBanner by viewModel.screenshotBanner.collectAsStateWithLifecycle()
    val isOrionVoicePlaying by viewModel.isOrionVoicePlaying.collectAsStateWithLifecycle()
    val voiceEngineMode by viewModel.voiceEngineMode.collectAsStateWithLifecycle()
    val selectedVoice by viewModel.selectedVoice.collectAsStateWithLifecycle()
    val hasExclusiveAudioFocus by viewModel.hasExclusiveAudioFocus.collectAsStateWithLifecycle()
    val importProgressState by viewModel.importProgressState.collectAsStateWithLifecycle()
    val activeKeyType by viewModel.activeKeyType.collectAsStateWithLifecycle()
    val primaryApiKey by viewModel.primaryApiKey.collectAsStateWithLifecycle()
    val backupApiKey by viewModel.backupApiKey.collectAsStateWithLifecycle()
    val isTtsSpeaking by viewModel.isTtsSpeaking.collectAsStateWithLifecycle()
    val isAudioSpeaking = isOrionVoicePlaying || isTtsSpeaking
    val masterVolume by viewModel.masterVolume.collectAsStateWithLifecycle()
    val autoStopLimitSec by viewModel.autoStopLimitSec.collectAsStateWithLifecycle()
    val networkState by viewModel.networkState.collectAsStateWithLifecycle()
    val notifyActiveChatReplies by viewModel.notifyActiveChatReplies.collectAsStateWithLifecycle()
    val permissionsResetCount by viewModel.permissionsResetCount.collectAsStateWithLifecycle()
    val permissionRationaleEnabled by viewModel.permissionRationaleEnabled.collectAsStateWithLifecycle()
    val webLinkHistory by viewModel.webLinkHistory.collectAsStateWithLifecycle()
    val requiresAudioPermission by viewModel.requiresAudioPermission.collectAsStateWithLifecycle()
    val requiresNotificationPermission by viewModel.requiresNotificationPermission.collectAsStateWithLifecycle()
    val isPermissionGateDialogVisible by viewModel.isPermissionGateDialogVisible.collectAsStateWithLifecycle()
    val batteryOptimizationStatus by viewModel.batteryOptimizationStatus.collectAsStateWithLifecycle()
    val isBatteryOptimizationBannerVisible by viewModel.isBatteryOptimizationBannerVisible.collectAsStateWithLifecycle()
    val noChatsFoundMessage by viewModel.noChatsFoundMessage.collectAsStateWithLifecycle()
    val useGoogleSearch by viewModel.useGoogleSearch.collectAsStateWithLifecycle()
    val useGoogleMaps by viewModel.useGoogleMaps.collectAsStateWithLifecycle()
    val isWakeHandoffInProgress by viewModel.isWakeHandoffInProgress.collectAsStateWithLifecycle()

    var showCreateEditDialog by remember { mutableStateOf(false) }
    var showSelectCategoryDialog by remember { mutableStateOf(false) }
    var chatToEdit by remember { mutableStateOf<ChatSession?>(null) }
    var showBufferBridgeDialog by remember { mutableStateOf(false) }
    var showImportDialog by remember { mutableStateOf(false) }
    var importInitialText by remember { mutableStateOf("") }
    var pendingArchiveUri by remember { mutableStateOf<Uri?>(null) }
    var showArchivePromptDialog by remember { mutableStateOf(false) }

    var showCouplerDialog by remember { mutableStateOf(false) }
    var couplerInitialPayload by remember { mutableStateOf("") }
    var couplerInitialTab by remember { mutableIntStateOf(0) }
    val hasCompletedVoiceGestureTutorial by com.example.util.AppSettingsManager.hasCompletedVoiceGestureTutorial.collectAsStateWithLifecycle()
    var showVoiceGestureTutorialOverlay by rememberSaveable { mutableStateOf(false) }
    var hasAutoShownTutorialThisSession by rememberSaveable { mutableStateOf(false) }

    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            val resolvedTargetChatId = if (currentScreen is Screen.Chat) currentChatId else null
            val activity = context as? MainActivity
            val started = activity?.handlePickedFileUri(
                uri = uri,
                targetChatId = resolvedTargetChatId,
                action = FileProcessingService.ACTION_PROCESS_FILE_IMPORT
            ) ?: run {
                FileProcessingService.startServiceForUri(
                    context = context,
                    uri = uri,
                    targetChatId = resolvedTargetChatId,
                    action = FileProcessingService.ACTION_PROCESS_FILE_IMPORT
                )
                true
            }
            if (started) {
                Toast.makeText(context, "Importing chat archive...", Toast.LENGTH_SHORT).show()
            }
        }
    }

    // Handle incoming share intents (e.g. from standard Gemini app share button or web browser)
    LaunchedEffect(incomingSharedText) {
        if (!incomingSharedText.isNullOrBlank()) {
            couplerInitialPayload = incomingSharedText
            couplerInitialTab = 1 // Open Piggyback Load tab
            showCouplerDialog = true
            onClearIncomingSharedText()
        }
    }

    val cameraLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicturePreview()
    ) { bitmap: Bitmap? ->
        if (bitmap != null) {
            // Save bitmap to file and stage it
            val file = java.io.File(context.cacheDir, "staged_camera_${System.currentTimeMillis()}.jpg")
            file.outputStream().use { out ->
                bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, out)
            }
            val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            viewModel.stageFile(uri, context)
            com.example.coupler.GeminiCouplerBridge.stageImage(context, uri)
        }
    }

    val documentPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: Exception) {}

            val fileName = FileProcessingService.resolveFileName(context, uri)
            val mimeType = FileProcessingService.resolveMimeType(context, uri, fileName)

            if (FileProcessingService.isSupportedFile(fileName, mimeType)) {
                viewModel.stageFile(uri, context)
            } else {
                val msg = "Unsupported file ($fileName). Allowed: images, videos (.mp4/.mov/.webm), .pdf, .zip, .doc/.docx/.rtf, .txt, .md, .csv, .json, code files."
                viewModel.reportAttachmentStagingError(msg)
                Toast.makeText(
                    context,
                    msg,
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    LaunchedEffect(Unit) {
        FileProcessingService.stagedAttachmentFlow.collect { payload ->
            if (payload != null) {
                viewModel.stageAttachment(payload)
                FileProcessingService.consumeStagedAttachment()
            }
        }
    }

    // Audio Permission Management & Pending Action Execution
    var hasAudioPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
        )
    }

    var pendingAudioAction by remember { mutableStateOf<PendingAudioAction?>(null) }
    var showPermissionRationaleDialog by remember { mutableStateOf(false) }

    fun executePendingAction(action: PendingAudioAction) {
        when (action) {
            is PendingAudioAction.ToggleListening -> {
                viewModel.toggleHandsFreeVoice()
            }
            is PendingAudioAction.StartVoiceRecording -> {
                viewModel.onUserTappedInChatMicButton()
            }
            is PendingAudioAction.ToggleNeuralVoiceDictationMode -> {
                viewModel.toggleStandardChatVsNeuralVoiceDictationMode()
            }
            is PendingAudioAction.RecordWakeSnippet -> {
                viewModel.startRecordingWakeSnippet(action.chatId, action.slotIndex)
                Toast.makeText(context, "Recording snippet #${action.slotIndex + 1}...", Toast.LENGTH_SHORT).show()
            }
            is PendingAudioAction.VoiceToText -> {
                viewModel.startVoiceToTextInput(action.onResult)
            }
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasAudioPermission = granted
        val action = pendingAudioAction
        pendingAudioAction = null

        if (granted) {
            viewModel.onAudioPermissionResult(true)
            when (action) {
                is PendingAudioAction.ToggleListening -> {
                    if (!viewModel.isHandsFreeActive.value) {
                        viewModel.toggleHandsFreeVoice(true)
                    } else {
                        viewModel.speechRecognitionCoordinator.startListening(userInitiated = true)
                    }
                }
                is PendingAudioAction.StartVoiceRecording -> {
                    if (!viewModel.isInChatDictationActive.value) {
                        viewModel.onUserTappedInChatMicButton()
                    }
                }
                is PendingAudioAction.ToggleNeuralVoiceDictationMode -> {
                    viewModel.toggleStandardChatVsNeuralVoiceDictationMode()
                }
                is PendingAudioAction.RecordWakeSnippet -> {
                    executePendingAction(action)
                }
                is PendingAudioAction.VoiceToText -> {
                    viewModel.startVoiceToTextInput(action.onResult)
                }
                null -> {
                    Toast.makeText(context, "Microphone access enabled.", Toast.LENGTH_SHORT).show()
                }
            }
        } else {
            viewModel.onAudioPermissionResult(false)
            if (permissionRationaleEnabled) {
                showPermissionRationaleDialog = true
            }
        }
    }

    val requiredPermissionsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val audioGranted = results[Manifest.permission.RECORD_AUDIO] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        hasAudioPermission = audioGranted
        viewModel.onAudioPermissionResult(audioGranted)
        viewModel.refreshLocationPermissionState()
        val grantedCount = results.values.count { it }
        val totalRequested = results.size
        if (totalRequested > 0) {
            Toast.makeText(
                context,
                "Permissions updated ($grantedCount/$totalRequested granted).",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    fun launchRequiredPermissionsRequest() {
        requiredPermissionsLauncher.launch(com.example.voice.PermissionGuard.buildStartupPermissionsArray())
    }

    fun handleResetPermissions() {
        viewModel.resetPermissionsState()
        com.example.util.AppSettingsManager.resetRecordAudioPermissionRequested(context)
        showPermissionRationaleDialog = false
        pendingAudioAction = null
        hasAudioPermission = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        Toast.makeText(
            context,
            "In-app permission flags reset & rationale prompts re-enabled",
            Toast.LENGTH_SHORT
        ).show()
    }

    fun requestAudioPermissionAndExecute(action: PendingAudioAction) {
        hasAudioPermission = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        if (hasAudioPermission) {
            executePendingAction(action)
        } else {
            pendingAudioAction = action
            if (com.example.ui.components.isRecordAudioPermanentlyDenied(context)) {
                com.example.ui.components.openAppPermissionSettings(context)
            } else {
                com.example.util.AppSettingsManager.markRecordAudioPermissionRequested(context)
                permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
    }

    // Lifecycle Observer: Re-check permission on resume (e.g. returning from System App Settings)
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                val granted = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.RECORD_AUDIO
                ) == PackageManager.PERMISSION_GRANTED
                if (granted && !hasAudioPermission) {
                    hasAudioPermission = true
                    val action = pendingAudioAction
                    if (action != null) {
                        pendingAudioAction = null
                        executePendingAction(action)
                    }
                } else {
                    hasAudioPermission = granted
                }
                viewModel.refreshBatteryOptimizationStatus()
                viewModel.refreshLocationPermissionState()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    fun handleToggleListening() {
        requestAudioPermissionAndExecute(PendingAudioAction.ToggleListening)
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { _ -> }

    // Observe ViewModel microphone & notification permission requests:
    // If the in-app PermissionGateRequestDialog is not already open, launch the permission request or show the rationale dialog.
    LaunchedEffect(requiresAudioPermission, requiresNotificationPermission, isPermissionGateDialogVisible) {
        if (isPermissionGateDialogVisible) {
            // Wait for user to tap "Grant Permissions" in PermissionGateRequestDialog
            return@LaunchedEffect
        }
        if (requiresAudioPermission && requiresNotificationPermission && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            viewModel.consumeAudioPermissionRequest()
            viewModel.consumeNotificationPermissionRequest()
            requiredPermissionsLauncher.launch(
                arrayOf(
                    Manifest.permission.RECORD_AUDIO,
                    Manifest.permission.POST_NOTIFICATIONS
                )
            )
        } else if (requiresAudioPermission) {
            viewModel.consumeAudioPermissionRequest()
            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        } else if (requiresNotificationPermission) {
            viewModel.consumeNotificationPermissionRequest()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    LaunchedEffect(hasCompletedVoiceGestureTutorial, isPermissionGateDialogVisible) {
        if (!hasCompletedVoiceGestureTutorial && !isPermissionGateDialogVisible && !hasAutoShownTutorialThisSession) {
            hasAutoShownTutorialThisSession = true
            showVoiceGestureTutorialOverlay = true
        }
    }

    val navigateInApp: (Screen) -> Unit = { targetScreen ->
        com.example.ui.components.GlobalDrawerController.closeLeftNavDrawer()
        com.example.ui.components.GlobalDrawerController.closeRightQuickActionDrawer()
        onNavigate(targetScreen)
    }

    // Consume voice navigation commands (such as "open chat", "open history", "show history", "voice history")
    // purely in-memory via single-source AppRouteRegistry without ever calling startActivity() or external intents.
    LaunchedEffect(pendingVoiceNavigationRoute) {
        val route = pendingVoiceNavigationRoute
        if (route != null) {
            // Immediately clear/consume pending state so it cannot re-trigger on resume or recomposition
            viewModel.consumePendingVoiceNavigationRoute()
            val cleanRoute = route.trim()
            val resolvedFromRegistry = com.example.navigation.AppRouteRegistry.resolveRouteToScreen(
                rawRoute = cleanRoute,
                activeChatId = currentChatId
            )
            if (resolvedFromRegistry != null || AppRoutes.isValidRoute(cleanRoute)) {
                showControlSheet = false
                when {
                    cleanRoute == AppRoutes.SETTINGS -> {
                        viewModel.setRequestedSettingsTab(com.example.ui.components.SettingsSectionTab.GENERAL_SETTINGS)
                        navigateInApp(Screen.Settings)
                    }
                    cleanRoute == AppRoutes.SETTINGS_DIAGNOSTICS || cleanRoute == "open_voice_diagnostics" -> {
                        viewModel.navigateToSettingsTab(com.example.ui.components.SettingsSectionTab.DIAGNOSTICS)
                        navigateInApp(Screen.Settings)
                    }
                    cleanRoute == AppRoutes.SETTINGS_VOICE_HISTORY -> {
                        viewModel.navigateToSettingsTab(com.example.ui.components.SettingsSectionTab.VOICE_HISTORY)
                        navigateInApp(Screen.Settings)
                    }
                    cleanRoute == AppRoutes.SETTINGS_KEYWORD_DICTIONARY ||
                        cleanRoute == AppRoutes.SETTINGS_KEYWORD_DICTIONARY_ALT -> {
                        viewModel.navigateToSettingsTab(com.example.ui.components.SettingsSectionTab.KEYWORD_DICTIONARY)
                        navigateInApp(Screen.Settings)
                    }
                    cleanRoute == AppRoutes.CHAT -> {
                        viewModel.guardChatNavigationOrTriggerEmptyState(
                            targetChatId = currentChatId,
                            matchedPhrase = "Open Chat"
                        ) { validId ->
                            navigateInApp(Screen.Chat(validId))
                        }
                    }
                    cleanRoute.startsWith(AppRoutes.CHAT_PREFIX) -> {
                        val chatId = cleanRoute.removePrefix(AppRoutes.CHAT_PREFIX).toLongOrNull()
                        viewModel.guardChatNavigationOrTriggerEmptyState(
                            targetChatId = chatId,
                            matchedPhrase = "Open Chat"
                        ) { validId ->
                            navigateInApp(Screen.Chat(validId))
                        }
                    }
                    resolvedFromRegistry != null -> navigateInApp(resolvedFromRegistry)
                }
                androidx.compose.runtime.withFrameNanos { }
                viewModel.onVoiceNavigationDestinationCommitted(cleanRoute)
            }
        }
    }

    // Root-level continuous voice radar lifecycle across ALL screens (Home, ChatDetail, Settings, History, Studio).
    // Note: Do NOT key on transient hasWindowFocus changes here so notification shade pull-downs or dialogs
    // never bypass the strict 1500ms windowFocus debounce in SpeechRecognitionCoordinator and WakeWordManager.
    // Also guard against isWakeHandoffInProgress, isTtsSpeaking, and speechRecognitionCoordinator.isProcessing
    // so transitioning to ChatScreen never aggressively grabs the mic before the wake-word or TTS handoff finishes.
    val lowPowerModeEnabled by viewModel.lowPowerModeEnabled.collectAsStateWithLifecycle()
    val isLeftNavDrawerOpenInApp by com.example.ui.components.GlobalDrawerController.isLeftNavDrawerOpen.collectAsStateWithLifecycle()
    val isRightQuickActionDrawerOpenInApp by com.example.ui.components.GlobalDrawerController.isRightQuickActionDrawerOpen.collectAsStateWithLifecycle()

    LaunchedEffect(
        hasWindowFocus,
        isLeftNavDrawerOpenInApp,
        isRightQuickActionDrawerOpenInApp,
        showControlSheet,
        showBufferBridgeDialog,
        showCouplerDialog,
        showImportDialog,
        showImportExportHub,
        pendingChatZipPromptChat,
        showCreateEditDialog,
        showSelectCategoryDialog,
        showVoiceGestureTutorialOverlay
    ) {
        WakeWordVoiceService.hasActiveOverlayOrShade =
            !hasWindowFocus ||
                isLeftNavDrawerOpenInApp ||
                isRightQuickActionDrawerOpenInApp ||
                showControlSheet ||
                showBufferBridgeDialog ||
                showCouplerDialog ||
                showImportDialog ||
                showImportExportHub ||
                pendingChatZipPromptChat != null ||
                showCreateEditDialog ||
                showSelectCategoryDialog ||
                showVoiceGestureTutorialOverlay
    }

    LaunchedEffect(
        hasAudioPermission,
        isHandsFreeActive,
        lowPowerModeEnabled,
        isUserVoiceTurn,
        isInChatDictationActive,
        isSleepMode,
        isNavigatingViaVoiceCommand,
        isWakeHandoffInProgress,
        isTtsSpeaking,
        currentScreen
    ) {
        if (hasAudioPermission &&
            isHandsFreeActive &&
            !lowPowerModeEnabled &&
            !isSleepMode &&
            !isListening &&
            !isSpeechRecognizerListening &&
            !isInChatDictationActive &&
            !viewModel.speechRecognitionCoordinator.isInChatDictationMode &&
            !viewModel.isUiMicDebouncePending &&
            !viewModel.speechRecognitionCoordinator.hasPendingRestart &&
            !viewModel.speechRecognitionCoordinator.isProcessing &&
            !isUserVoiceTurn &&
            !isNavigatingViaVoiceCommand &&
            !isWakeHandoffInProgress &&
            !isTtsSpeaking &&
            !viewModel.textToSpeechManager.hasPendingSettlingDelay &&
            !viewModel.wakeWordManager.isTransitioningAudioState
        ) {
            // Bare foreground Screen.Home passively observes telemetry while MainViewModel owns
            // the single passive wake loop — never spawn a competing background AudioRecord simultaneously.
            WakeWordVoiceService.isForegroundHandsFreeClientActive = true
            WakeWordVoiceService.stopAndReleaseServiceAudioRecordSynchronously("foreground_viewmodel_owns_mic")
            viewModel.startContinuousWakeWordListening(userInitiated = false)
        }
    }

    // Automatically open or refresh the corresponding chat screen in-memory
    // when a wake word triggers a chat turn—never calling startActivity() or external intents.
    var lastHandledWakeRetriggerId by remember { mutableStateOf(wakeRetriggerEventId) }
    LaunchedEffect(wakeRetriggerEventId, triggerBanner, currentChatId, pendingWakeQuery, chats) {
        val targetId = currentChatId
        val isNewWakeRetrigger = wakeRetriggerEventId > lastHandledWakeRetriggerId
        if (isNewWakeRetrigger) {
            lastHandledWakeRetriggerId = wakeRetriggerEventId
        }
        val canNavigateFromCurrentScreen =
            com.example.navigation.AppRouteRegistry.allowsAutomaticWakeChatJump(currentScreen)
        if (!isNavigatingViaVoiceCommand &&
            canNavigateFromCurrentScreen &&
            (triggerBanner != null || !pendingWakeQuery.isNullOrBlank() || isNewWakeRetrigger) &&
            targetId != null &&
            targetId > 0L &&
            (chats.any { it.id == targetId && !it.isDeleted } ||
                (currentChat?.id == targetId && currentChat?.isDeleted == false) ||
                viewModel.wakeWordManager.getActiveChats().any { it.id == targetId && !it.isDeleted })
        ) {
            WakeWordVoiceService.stopAndReleaseServiceAudioRecordSynchronously("wake_word_detected")
            WakeWordVoiceService.cancelWakeWordReadyCueNotification(context)
            com.example.ui.components.GlobalDrawerController.closeLeftNavDrawer()
            com.example.ui.components.GlobalDrawerController.closeRightQuickActionDrawer()
            showControlSheet = false
            if (currentScreen != Screen.Chat(targetId)) {
                navigateInApp(Screen.Chat(targetId))
            }
        }
    }

    LaunchedEffect(heartbeatPingOnlyMode) {
        if (heartbeatPingOnlyMode && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    val activeChatForScreen = currentChat ?: (currentScreen as? Screen.Chat)?.let { screen ->
        chats.firstOrNull { it.id == screen.chatId && screen.chatId > 0L }
            ?: viewModel.wakeWordManager.getActiveChats().firstOrNull { it.id == screen.chatId && screen.chatId > 0L }
            ?: viewModel.resolveChatForScreen(screen.chatId)
    }

    val outerHasGlobalDrawerHost = com.example.ui.components.LocalHasGlobalDrawerHost.current

    androidx.compose.runtime.CompositionLocalProvider(
        com.example.ui.components.LocalGlobalDrawerActions provides com.example.ui.components.GlobalDrawerActions(
            isLeftNavDrawerOpen = isLeftNavDrawerOpenInApp,
            isRightQuickActionDrawerOpen = isRightQuickActionDrawerOpenInApp
        ),
        com.example.ui.components.LocalHasGlobalDrawerHost provides (outerHasGlobalDrawerHost || renderGlobalOverlaysInMainApp)
    ) {
    androidx.compose.foundation.layout.Box(modifier = Modifier.fillMaxSize()) {
    androidx.compose.animation.Crossfade(
        targetState = currentScreen,
        animationSpec = androidx.compose.animation.core.tween(180),
        label = "main_screen_crossfade"
    ) { screen ->
        val screenChatForRender = if (screen is Screen.Chat) {
            activeChatForScreen?.takeIf { it.id == screen.chatId }
                ?: chats.firstOrNull { it.id == screen.chatId && screen.chatId > 0L }
                ?: viewModel.wakeWordManager.getActiveChats().firstOrNull { it.id == screen.chatId && screen.chatId > 0L }
                ?: viewModel.resolveChatForScreen(screen.chatId)
        } else {
            null
        }
    if (screen is Screen.Chat && screenChatForRender == null) {
        androidx.compose.runtime.LaunchedEffect(screen.chatId) {
            viewModel.selectChat(screen.chatId)
        }
        androidx.compose.foundation.layout.Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            contentAlignment = androidx.compose.ui.Alignment.Center
        ) {
            com.example.ui.components.EmptyStateComponent(
                title = "No Chats Found",
                message = "The requested chat session was not found or no chats exist yet. Create a new chat to begin.",
                primaryButtonLabel = "Create New Chat",
                onCreateNewChat = {
                    viewModel.dismissNoChatsFoundDialog()
                    navigateInApp(Screen.Home)
                    chatToEdit = null
                    showCreateEditDialog = true
                },
                onOpenImportDialog = {
                    navigateInApp(Screen.Home)
                    importInitialText = ""
                    showImportDialog = true
                }
            )
        }
    } else if (screen is Screen.Chat && screenChatForRender != null) {
        androidx.compose.runtime.key(screenChatForRender.id) {
            MainChatDetailSection(
                viewModel = viewModel,
                sessionStatisticsViewModel = sessionStatisticsViewModel,
                activeChatForScreen = screenChatForRender,
                chats = chats,
                audioRmsDb = audioRmsDb,
                isAudioSpeaking = isAudioSpeaking,
                isListening = isListening,
                isSpeechRecognizerListening = isSpeechRecognizerListening,
                onNavigate = navigateInApp,
                onToggleHandsFree = { handleToggleListening() },
                onRequestVoiceRecording = {
                    requestAudioPermissionAndExecute(PendingAudioAction.StartVoiceRecording)
                },
                onToggleNeuralVoiceDictationMode = {
                    requestAudioPermissionAndExecute(PendingAudioAction.ToggleNeuralVoiceDictationMode)
                },
                onEditChat = {
                    chatToEdit = screenChatForRender
                    showCreateEditDialog = true
                },
                onOpenBufferBridgeDialog = { showBufferBridgeDialog = true },
                onOpenCouplerDialog = {
                    couplerInitialPayload = ""
                    couplerInitialTab = 0
                    showCouplerDialog = true
                },
                onTakePhoto = { cameraLauncher.launch(null) },
                onBrowseFiles = { documentPickerLauncher.launch(FileProcessingService.SUPPORTED_MIME_TYPES) },
                onOpenControlSheet = { showControlSheet = true },
                onOpenImportDialog = {
                    importInitialText = ""
                    showImportDialog = true
                },
                onPowerExit = { showPowerConfirmDialog = true },
                onOpenImageGeneration = { showImageGenDialog = true },
                onShareChatAsText = {
                    val vm = nexusWorkspaceViewModel
                    if (vm != null) {
                        vm.exportAndShareChatSession(
                            context = context,
                            chat = screenChatForRender,
                            messages = viewModel.hotMessages.value,
                            format = com.example.nexus.engine.ChatExportFormat.PLAIN_TEXT
                        )
                    } else {
                        val messages = viewModel.hotMessages.value
                        if (messages.isEmpty()) {
                            android.widget.Toast.makeText(
                                context,
                                com.example.R.string.chat_share_txt_empty,
                                android.widget.Toast.LENGTH_SHORT
                            ).show()
                        } else {
                            val txtFile = com.example.nexus.engine.ChatSessionTranscriptExporter.writeTempChatExportFile(
                                context = context,
                                chat = screenChatForRender,
                                messages = messages,
                                format = com.example.nexus.engine.ChatExportFormat.PLAIN_TEXT
                            )
                            val shareIntent = com.example.nexus.engine.ChatSessionTranscriptExporter.createShareChatExportIntent(
                                context = context,
                                exportedFile = txtFile,
                                format = com.example.nexus.engine.ChatExportFormat.PLAIN_TEXT,
                                chatTitle = screenChatForRender.title
                            )
                            context.startActivity(shareIntent)
                        }
                    }
                },
                onExportChatAsZip = {
                    requestExportChatAsZipDirect(screenChatForRender, viewModel.hotMessages.value)
                },
                onOpenImportExportHub = {
                    showImportExportHub = true
                },
                onOpenLocalPdfPickerForSplit = {
                    openPdfForSplitLauncher.launch(arrayOf("application/pdf"))
                }
            )
        }
    } else if (screen is Screen.WakeWordStudio) {
        MainWakeWordStudioSection(
            viewModel = viewModel,
            wakeWordViewModel = wakeWordViewModelProvider(),
            chats = chats,
            onNavigate = navigateInApp,
            onToggleListening = { handleToggleListening() },
            onRequestRecordSnippet = { chatId, slotIndex ->
                requestAudioPermissionAndExecute(PendingAudioAction.RecordWakeSnippet(chatId, slotIndex))
            }
        )
    } else if (screen is Screen.History) {
        val historyMessages by viewModel.allMessages.collectAsStateWithLifecycle()
        val historyVoiceCommands by viewModel.voiceCommandHistory.collectAsStateWithLifecycle()
        val historyChatCategoryMap by viewModel.chatCategoryMap.collectAsStateWithLifecycle()
        val historyAvailableCategories by viewModel.availableCategories.collectAsStateWithLifecycle()
        HistoryScreen(
            messages = historyMessages,
            chats = chats,
            onBack = { navigateInApp(viewModel.popBackStack(Screen.Home)) },
            onDeleteMessage = { viewModel.deleteMessage(it) },
            onClearCorruptedHistory = {
                val count = viewModel.clearCorruptedHistory()
                Toast.makeText(context, "History verified & repaired ($count entries cleaned).", Toast.LENGTH_SHORT).show()
            },
            onShareLogsAsJson = {
                launchShareBackupFile(com.example.util.BackupExportFormat.JSON)
            },
            onShareLogsAsCsv = {
                launchShareBackupFile(com.example.util.BackupExportFormat.CSV)
            },
            onOpenBackupExportDialog = { showBackupExportDialog = true },
            sessionStatisticsState = sessionStatisticsState,
            onSelectStatisticsDateRange = { range ->
                sessionStatisticsViewModel?.selectDateRange(range)
            },
            voiceCommands = historyVoiceCommands,
            onDeleteVoiceCommand = { id -> viewModel.deleteVoiceCommandEntry(id) },
            onOpenVoiceInteractionHistory = { navigateInApp(Screen.VoiceInteractionHistory) },
            onNavigateToChat = { chatId ->
                if (chatId > 0L) {
                    viewModel.selectChat(chatId)
                    navigateInApp(Screen.Chat(chatId))
                }
            },
            onJumpToMessage = { chatId, msgId ->
                viewModel.openChatAtMessage(chatId, msgId)
            },
            onSearchMessages = { q, sender ->
                viewModel.searchHistoryMessages(q, sender)
            },
            chatCategoryMap = historyChatCategoryMap,
            availableCategories = historyAvailableCategories,
            onInsertPinnedTextIntoDraft = { targetChatId, text ->
                if (targetChatId > 0L) {
                    viewModel.selectChat(targetChatId)
                    viewModel.setPendingComposerPrefillText(text)
                    navigateInApp(Screen.Chat(targetChatId))
                }
            },
            onReSendPinnedText = { targetChatId, text ->
                if (targetChatId > 0L) {
                    viewModel.selectChat(targetChatId)
                    navigateInApp(Screen.Chat(targetChatId))
                    viewModel.sendMessage(targetChatId, text)
                }
            },
            onOpenImportExportHub = { showImportExportHub = true }
        )
    } else if (screen is Screen.VoiceInteractionHistory) {
        MainVoiceInteractionHistorySection(
            viewModel = viewModel,
            onNavigate = navigateInApp
        )
    } else if (screen is Screen.DiagnosticLog) {
        MainDiagnosticLogSection(
            viewModel = viewModel,
            chats = chats,
            isSpeechRecognizerListening = isSpeechRecognizerListening,
            isListening = isListening,
            hasWindowFocus = hasWindowFocus,
            isSleepMode = isSleepMode,
            isNavigatingViaVoiceCommand = isNavigatingViaVoiceCommand,
            hasExclusiveAudioFocus = hasExclusiveAudioFocus,
            isHandsFreeActive = isHandsFreeActive,
            audioRmsDb = audioRmsDb,
            statusMessage = statusMessage,
            lastHeardText = lastHeardText,
            onNavigate = navigateInApp
        )
    } else if (screen is Screen.HiddenSyncDiagnostics) {
        com.example.ui.screens.HiddenSyncDiagnosticsScreen(
            onBack = { navigateInApp(viewModel.popBackStack(Screen.Home)) },
            onTriggerSyncNow = { viewModel.triggerManualCloudSync() }
        )
    } else if (screen is Screen.WakeWordSettings) {
        MainWakeWordSettingsSection(
            viewModel = viewModel,
            wakeWordViewModel = wakeWordViewModelProvider(),
            chats = chats,
            onNavigate = navigateInApp,
            onToggleListening = { handleToggleListening() },
            onCreateNewWakeTargetChat = handleCreateNewWakeTargetChat,
            onRequestRecordSnippet = { chatId, slotIndex ->
                requestAudioPermissionAndExecute(PendingAudioAction.RecordWakeSnippet(chatId, slotIndex))
            }
        )
    } else if (screen is Screen.WakeWordCalibration) {
        val calibWakeWordVm = wakeWordViewModelProvider()
        val configuredWakeWords by calibWakeWordVm.chatWakeWords.collectAsStateWithLifecycle()
        val currentSensitivity by viewModel.wakeWordSensitivity.collectAsStateWithLifecycle()
        val savedCustomPhrase by viewModel.customWakeWordPhrase.collectAsStateWithLifecycle()
        com.example.ui.screens.WakeWordCalibrationScreen(
            configuredWakeWords = configuredWakeWords,
            currentSensitivity = currentSensitivity,
            savedCustomWakeWordPhrase = savedCustomPhrase,
            onBack = { navigateInApp(viewModel.navigateBackFromWakeWordCalibration()) },
            onBeforeStartHardwareMic = { viewModel.pauseBackgroundAudioForCustomDictationCapture() },
            onAfterStopHardwareMic = { viewModel.resumeBackgroundAudioAfterCustomDictationCapture() },
            onApplyCalibration = { recommendation ->
                viewModel.applyWakeWordCalibrationRecommendation(recommendation)
                configuredWakeWords
                    .filter { it.phrase.equals(recommendation.phrase, ignoreCase = true) }
                    .forEach { matching ->
                        calibWakeWordVm.setWakeWordSensitivity(
                            matching.id,
                            recommendation.recommendedSensitivity
                        )
                    }
            }
        )
    } else if (screen is Screen.VoiceBookmarksSettings) {
        val bookmarkTriggers by viewModel.voiceBookmarkTriggers.collectAsStateWithLifecycle()
        val pinnedOptions by viewModel.pinnedTurnOptions.collectAsStateWithLifecycle()
        val isVoiceToTextActiveNow by viewModel.isVoiceToTextInputActive.collectAsStateWithLifecycle()
        val liveVttTranscript by viewModel.voiceToTextLiveTranscript.collectAsStateWithLifecycle()
        val activityStateNow by viewModel.voiceActivityState.collectAsStateWithLifecycle()
        com.example.ui.screens.VoiceBookmarksSettingsScreen(
            triggers = bookmarkTriggers,
            pinnedTurnOptions = pinnedOptions,
            onValidatePhrase = { rawPhrase, editingTriggerId ->
                viewModel.validateCustomWakeTriggerPhrase(rawPhrase, editingTriggerId)
            },
            onSaveTrigger = { id, rawPhrase, targetConversationId, targetTurnId, label, isEnabled ->
                viewModel.saveCustomWakeTrigger(
                    id = id,
                    rawPhrase = rawPhrase,
                    targetConversationId = targetConversationId,
                    targetTurnId = targetTurnId,
                    label = label,
                    isEnabled = isEnabled
                )
            },
            onToggleTriggerEnabled = { triggerId, enabled ->
                viewModel.toggleCustomWakeTriggerEnabled(triggerId, enabled)
            },
            onDeleteTrigger = { triggerId, onDeleted ->
                viewModel.deleteCustomWakeTrigger(triggerId, onDeleted)
            },
            onRestoreTrigger = { entity ->
                viewModel.restoreCustomWakeTrigger(entity)
            },
            onBack = { navigateInApp(viewModel.navigateBackFromVoiceBookmarksSettings()) },
            onJumpToBookmark = { conversationId, turnId ->
                viewModel.openChatAtMessage(conversationId, turnId)
            },
            isVoiceToTextActive = isVoiceToTextActiveNow,
            voiceToTextLiveTranscript = liveVttTranscript,
            onStartVoiceCapture = { onResult ->
                if (hasAudioPermission) {
                    viewModel.startVoiceToTextInput(onResult)
                } else {
                    requestAudioPermissionAndExecute(PendingAudioAction.VoiceToText(onResult))
                    false
                }
            },
            onStopVoiceCapture = { flushResult ->
                viewModel.stopVoiceToTextInput(flushResult = flushResult)
            },
            hasRecordAudioPermission = hasAudioPermission,
            onRequestAudioPermission = { launchRequiredPermissionsRequest() },
            voiceActivityState = activityStateNow,
            onToggleActivityListening = { viewModel.toggleActivityListeningPauseResume() },
            onCancelPendingActivityConfirmation = { viewModel.cancelPendingDictionaryConfirmation() }
        )
    } else if (screen is Screen.NeuralVoicesSettings) {
        com.example.ui.screens.NeuralVoicesSettingsScreen(
            onBack = { navigateInApp(viewModel.navigateBackFromNeuralVoicesSettings()) },
            isTtsSpeaking = isTtsSpeaking
        )
    } else if (screen is Screen.CustomDictationSettings) {
        com.example.ui.screens.CustomDictationSettingsScreen(
            onBack = { navigateInApp(viewModel.navigateBackFromCustomDictationSettings()) },
            onBeforeStartHardwareMic = { viewModel.pauseBackgroundAudioForCustomDictationCapture() },
            onAfterStopHardwareMic = { viewModel.resumeBackgroundAudioAfterCustomDictationCapture() },
            dictationSilenceThresholdSec = viewModel.dictationSilenceThresholdSec.collectAsStateWithLifecycle().value,
            onSetDictationSilenceThresholdSec = { sec -> viewModel.setDictationSilenceThresholdSec(sec) },
            autoSendAfterManualMicDictation = viewModel.autoSendAfterManualMicDictation.collectAsStateWithLifecycle().value,
            onToggleAutoSendAfterManualMicDictation = { enabled -> viewModel.setAutoSendAfterManualMicDictation(enabled) }
        )
    } else if (screen is Screen.Settings) {
        MainSettingsSection(
            viewModel = viewModel,
            authViewModel = authViewModel,
            wakeWordViewModel = wakeWordViewModelProvider(),
            chats = chats,
            sessionStatisticsState = sessionStatisticsState,
            onNavigate = navigateInApp,
            onToggleListening = { handleToggleListening() },
            onCreateNewWakeTargetChat = handleCreateNewWakeTargetChat,
            isAutoSpeakEnabled = isAutoSpeakEnabled,
            assistantVoiceVolume = assistantVoiceVolume,
            onSaveBackupToDevice = launchSaveBackupToDevice,
            onShareBackupFile = launchShareBackupFile,
            onRequestRecordSnippet = { chatId, slotIndex ->
                requestAudioPermissionAndExecute(PendingAudioAction.RecordWakeSnippet(chatId, slotIndex))
            },
            onRequestLocationPermissions = { launchRequiredPermissionsRequest() },
            onResetPermissions = { handleResetPermissions() },
            onReplayVoiceGestureTutorial = {
                hasAutoShownTutorialThisSession = true
                showVoiceGestureTutorialOverlay = true
            },
            onAfterFactoryResetSettings = {
                viewModel.onAuthStateChanged(null)
                viewModel.refreshBatteryDrainEstimate()
            }
        )
    } else if (screen is Screen.CloudBackupVault) {
        MainCloudBackupVaultSection(
            viewModel = viewModel,
            authViewModel = authViewModel,
            chats = chats,
            onNavigate = navigateInApp
        )
    } else if (screen is Screen.TasksWindow) {
        com.example.ui.screens.TasksWindowScreen(
            onNavigateBack = { navigateInApp(viewModel.navigateBackFromTasksWindow()) }
        )
    } else if (screen is Screen.RedditPostStudio) {
        com.example.studio.reddit.RedditPostStudioScreen(
            onNavigateBack = { navigateInApp(viewModel.navigateBackFromRedditStudio()) },
            onOpenReplyWatcher = { navigateInApp(Screen.RedditWatchedPosts) },
            geminiService = viewModel.geminiService,
            onRequestVoiceIdea = { onResult ->
                requestAudioPermissionAndExecute(PendingAudioAction.VoiceToText(onResult))
            }
        )
    } else if (screen is Screen.RedditWatchedPosts) {
        com.example.studio.reddit.RedditWatchedPostsScreen(
            onNavigateBack = { navigateInApp(viewModel.navigateBackFromRedditWatcher()) }
        )
    } else if (screen is Screen.HapticManager) {
        val hapticWakeVm = wakeWordViewModelProvider()
        val configuredWakeWords by hapticWakeVm.chatWakeWords.collectAsStateWithLifecycle()
        val customWakePhrase by viewModel.customWakeWordPhrase.collectAsStateWithLifecycle()
        val allKnownWakeWords = remember(configuredWakeWords, customWakePhrase, chats) {
            (listOf(customWakePhrase) + configuredWakeWords.map { it.phrase } + chats.map { it.wakeWord })
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinctBy { it.lowercase() }
        }
        com.example.ui.screens.HapticManagerScreen(
            knownWakeWords = allKnownWakeWords,
            onOpenGeneralElements = { navigateInApp(Screen.GeneralHapticElements) },
            onBack = { navigateInApp(viewModel.navigateBackFromHapticManager()) },
            onOpenAdaptiveCalibration = { navigateInApp(Screen.AdaptiveHapticCalibration) }
        )
    } else if (screen is Screen.AdaptiveHapticCalibration) {
        com.example.ui.screens.AdaptiveHapticCalibrationScreen(
            onBack = { navigateInApp(viewModel.navigateBackFromAdaptiveHapticCalibration()) }
        )
    } else if (screen is Screen.GeneralHapticElements) {
        val hapticWakeVm = wakeWordViewModelProvider()
        val configuredWakeWords by hapticWakeVm.chatWakeWords.collectAsStateWithLifecycle()
        val customWakePhrase by viewModel.customWakeWordPhrase.collectAsStateWithLifecycle()
        val allKnownWakeWords = remember(configuredWakeWords, customWakePhrase, chats) {
            (listOf(customWakePhrase) + configuredWakeWords.map { it.phrase } + chats.map { it.wakeWord })
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinctBy { it.lowercase() }
        }
        com.example.ui.screens.GeneralHapticElementsScreen(
            knownWakeWords = allKnownWakeWords,
            onBack = { navigateInApp(viewModel.navigateBackFromGeneralHapticElements()) }
        )
    } else if (screen is Screen.AnalyticsDashboard) {
        val analyticsWakeVm = wakeWordViewModelProvider()
        val configuredWakeWords by analyticsWakeVm.allWakeWords.collectAsStateWithLifecycle()
        val customWakePhrase by viewModel.customWakeWordPhrase.collectAsStateWithLifecycle()
        val allKnownWakeWords = remember(configuredWakeWords, customWakePhrase, chats) {
            (listOf(customWakePhrase) + configuredWakeWords.map { it.phrase } + chats.map { it.wakeWord })
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinctBy { it.lowercase() }
        }
        com.example.ui.screens.AnalyticsDashboardScreen(
            onBack = { navigateInApp(viewModel.navigateBackFromAnalyticsDashboard()) },
            sessionStatisticsState = sessionStatisticsState,
            knownWakeWords = allKnownWakeWords
        )
    } else {
        val isServiceSpeechRecognizerListening by com.example.voice.WakeWordVoiceService.isServiceSpeechRecognizerListening.collectAsStateWithLifecycle()
        val isServiceMicInitialized by com.example.voice.WakeWordVoiceService.isMicrophoneInitialized.collectAsStateWithLifecycle()
        MainHomeSection(
            viewModel = viewModel,
            authViewModel = authViewModel,
            sessionStatisticsViewModel = sessionStatisticsViewModel,
            sessionStatisticsState = sessionStatisticsState,
            chats = chats,
            isListening = isListening || isSpeechRecognizerListening || isServiceSpeechRecognizerListening || isServiceMicInitialized,
            audioRmsDb = audioRmsDb,
            statusMessage = statusMessage,
            lastHeardText = lastHeardText,
            onNavigate = navigateInApp,
            onToggleListening = { handleToggleListening() },
            onCreateChat = {
                chatToEdit = null
                showSelectCategoryDialog = true
            },
            onEditChat = { chat ->
                chatToEdit = chat
                showCreateEditDialog = true
            },
            onOpenImportDialog = {
                importInitialText = ""
                showImportDialog = true
            },
            onOpenCouplerDialog = {
                couplerInitialPayload = ""
                couplerInitialTab = 1
                showCouplerDialog = true
            },
            onOpenControlSheet = { showControlSheet = true },
            onPowerExit = { showPowerConfirmDialog = true },
            onCreateNewWakeTargetChat = handleCreateNewWakeTargetChat,
            onOpenBackupExportDialog = { showBackupExportDialog = true },
            onQuickShareCsv = { launchShareBackupFile(com.example.util.BackupExportFormat.CSV) },
            onOpenBufferBridgeDialog = { showBufferBridgeDialog = true },
            onRequestAudioAction = { action -> requestAudioPermissionAndExecute(action) },
            onOpenImportExportHub = { showImportExportHub = true }
        )
    }
    }

    MainAppWakeWordTopOverlay(
        viewModel = viewModel,
        chats = chats,
        isListening = isListening,
        isSpeechRecognizerListening = isSpeechRecognizerListening,
        isSleepMode = isSleepMode,
        lowPowerModeEnabled = lowPowerModeEnabled,
        isInChatDictationActive = isInChatDictationActive,
        currentScreen = currentScreen,
        audioRmsDb = audioRmsDb,
        lastHeardText = lastHeardText,
        showWakeFavoritesPickerDialog = showWakeFavoritesPickerDialog,
        lastDetectedWakePhrase = lastDetectedWakePhrase,
        favoriteChatIds = favoriteChatIds,
        noChatsFoundMessage = noChatsFoundMessage,
        onCreateFirstChatFromBanner = {
            viewModel.dismissNoChatsFoundDialog()
            chatToEdit = null
            showCreateEditDialog = true
        },
        onDismissNoChatsBanner = { viewModel.clearNoChatsFoundState() },
        onNavigate = { navigateInApp(it) }
    )

    val isSilentDebugHudEnabled by viewModel.silentDebugOverlayEnabled.collectAsStateWithLifecycle()
    if (isSilentDebugHudEnabled) {
        com.example.ui.components.SpeechRecognitionDebugHudOverlay(
            viewModel = viewModel,
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
        )
    }

    com.example.ui.components.InAppWebViewModalSheet(
        activeChatId = currentChat?.id,
        activeChatTitle = currentChat?.title,
        onAskGemiAboutPage = { url, title ->
            viewModel.openChatWithBrowserPageContext(url, title)
        },
        onPrefillPageVision = { formattedPageVision ->
            viewModel.openChatWithPageVisionContext(formattedPageVision)
        }
    )

    val activeChatPdfPreview = chatPdfPreviewSession
    if (activeChatPdfPreview != null) {
        com.example.nexus.ui.LightweightPdfPreviewModal(
            previewSession = activeChatPdfPreview,
            onDismiss = { viewModel.dismissChatPdfPreview() },
            onSaveSafDocument = { _, suggestedName, bytes ->
                pendingSafDocumentBytes = bytes
                saveWorkbenchDocumentSafLauncher.launch(suggestedName)
            },
            onLaunchShareFileIntent = { shareIntent ->
                runCatching { context.startActivity(shareIntent) }.onFailure { err ->
                    Toast.makeText(
                        context,
                        "Share failed: ${err.localizedMessage ?: "error"}",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            },
            onStageAttachmentPayload = { payload ->
                viewModel.stageAttachmentFromPdfWorkbench(payload)
            },
            onPrefillDraftText = { snippet ->
                viewModel.prefillDraftFromPdfWorkbench(snippet)
            }
        )
    }

    MainSystemGateDialogsSection(
        viewModel = viewModel,
        onLaunchRequiredPermissionsRequest = { launchRequiredPermissionsRequest() },
        onOpenCreateNewChatDialog = {
            chatToEdit = null
            showCreateEditDialog = true
        },
        onNavigate = navigateInApp
    )

    if (showImageGenDialog) {
        com.example.ui.components.ImageGenerationDialog(
            onDismiss = { showImageGenDialog = false },
            onGenerate = { prompt, ratio ->
                viewModel.generateImageAndPostToChat(prompt, ratio)
                showImageGenDialog = false
            }
        )
    }

    if (showBackupExportDialog) {
        com.example.ui.components.BackupExportDialog(
            statisticsState = sessionStatisticsState,
            onDismiss = { showBackupExportDialog = false },
            onSaveToDevice = launchSaveBackupToDevice,
            onShareFile = launchShareBackupFile
        )
    }

    if (!incomingExternalWebUrl.isNullOrBlank()) {
        AlertDialog(
            onDismissRequest = { onClearIncomingExternalWebUrl() },
            modifier = Modifier.testTag("incoming_web_link_dialog"),
            title = { Text("Web Link Opened") },
            text = {
                Text(
                    "Saved to your Web Link History:\n$incomingExternalWebUrl\n\nWould you like to analyze this link in Gemini Chat or open it in your default browser?"
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val urlToAnalyze = incomingExternalWebUrl
                        onClearIncomingExternalWebUrl()
                        val targetChat = currentChat
                            ?: chats.firstOrNull { it.isDefaultWakeChat }
                            ?: chats.firstOrNull()
                        if (targetChat != null) {
                            viewModel.selectChat(targetChat.id)
                            onNavigate(Screen.Chat(targetChat.id))
                            viewModel.sendMessage(
                                targetChat.id,
                                "Please analyze and summarize this web link: $urlToAnalyze"
                            )
                        } else {
                            Toast.makeText(context, "Create a chat first to analyze links.", Toast.LENGTH_SHORT).show()
                        }
                    },
                    modifier = Modifier.testTag("analyze_incoming_link_button")
                ) {
                    Text("Analyze in Gemini")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        val urlToOpen = incomingExternalWebUrl
                        onClearIncomingExternalWebUrl()
                        if (!urlToOpen.isNullOrBlank()) {
                            viewModel.openExternalUrlWithTransientGuard(context, urlToOpen)
                            com.example.util.InAppBrowserLauncher.openUrl(
                                context = context,
                                rawUrl = urlToOpen,
                                chatTitle = currentChat?.title,
                                recordHistoryAndBridge = false
                            )
                        }
                    },
                    modifier = Modifier.testTag("open_incoming_link_browser_button")
                ) {
                    Text("Open in Browser")
                }
            }
        )
    }

    if (showArchivePromptDialog && pendingArchiveUri != null) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = {
                showArchivePromptDialog = false
                pendingArchiveUri = null
            },
            title = { Text("Chat Archive Detected") },
            text = { Text("Would you like to import this archive as a new chat session, or attach it to the current chat for analysis?") },
            confirmButton = {
                androidx.compose.material3.TextButton(
                    onClick = {
                        val uri = pendingArchiveUri
                        showArchivePromptDialog = false
                        pendingArchiveUri = null
                        if (uri != null) {
                            val activity = context as? MainActivity
                            if (activity != null) {
                                activity.handlePickedFileUri(
                                    uri = uri,
                                    targetChatId = currentChatId,
                                    action = FileProcessingService.ACTION_PROCESS_FILE_IMPORT
                                )
                            } else {
                                viewModel.importChatArchive(uri, currentChatId)
                            }
                            Toast.makeText(context, "Started background archive import...", Toast.LENGTH_SHORT).show()
                        }
                    },
                    modifier = Modifier.testTag("import_as_new_chat_button")
                ) {
                    Text("Import as New Chat")
                }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(
                    onClick = {
                        val uri = pendingArchiveUri
                        showArchivePromptDialog = false
                        pendingArchiveUri = null
                        if (uri != null) {
                            viewModel.stageFile(uri, context)
                        }
                    },
                    modifier = Modifier.testTag("attach_to_current_chat_button")
                ) {
                    Text("Attach to Current Chat")
                }
            }
        )
    }

    if (showSelectCategoryDialog) {
        val availableCats by viewModel.availableCategories.collectAsStateWithLifecycle()
        val pendingCat by viewModel.pendingNewChatCategory.collectAsStateWithLifecycle()
        com.example.ui.components.SelectCategoryDialog(
            availableCategories = availableCats,
            initialCategory = pendingCat ?: "Work",
            onCategoryConfirmed = { chosenCategory ->
                viewModel.setPendingNewChatCategory(chosenCategory)
                showSelectCategoryDialog = false
                chatToEdit = null
                showCreateEditDialog = true
            },
            onDismiss = {
                showSelectCategoryDialog = false
            }
        )
    }

    if (showCreateEditDialog) {
        MainAppCreateEditChatModal(
            viewModel = viewModel,
            chatToEdit = chatToEdit,
            chats = chats,
            defaultPersistenceEnabled = defaultPersistenceEnabled,
            autoStopLimitSec = autoStopLimitSec,
            onRequestRecordSnippet = { chatId, slotIndex ->
                requestAudioPermissionAndExecute(PendingAudioAction.RecordWakeSnippet(chatId, slotIndex))
            },
            onDismissDialog = {
                showCreateEditDialog = false
                chatToEdit = null
            }
        )
    }

    if (showPermissionRationaleDialog) {
        AudioPermissionRationaleDialog(
            onDismiss = {
                showPermissionRationaleDialog = false
                pendingAudioAction = null
            },
            onRetryPermissionRequest = {
                permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            },
            onRequestFileAccess = {
                documentPickerLauncher.launch(FileProcessingService.SUPPORTED_MIME_TYPES)
            }
        )
    }

    if (showImportDialog) {
        ImportGeminiChatDialog(
            initialInput = importInitialText,
            defaultPersistence = defaultPersistenceEnabled,
            onDismiss = {
                showImportDialog = false
                importInitialText = ""
            },
            onImportComplete = { session, messages ->
                viewModel.importParsedChat(session, messages) { newId ->
                    showImportDialog = false
                    importInitialText = ""
                    Toast.makeText(
                        context,
                        "Imported \"${session.title}\" with wake word \"${session.wakeWord}\"!",
                        Toast.LENGTH_LONG
                    ).show()
                }
            },
            onChunkedImportStart = { session, messages, pacing, onProgress, onComplete ->
                viewModel.importParsedChatChunked(
                    session = session,
                    messages = messages,
                    pacing = pacing,
                    onProgress = onProgress,
                    onComplete = { newId ->
                        onComplete(newId)
                        showImportDialog = false
                        importInitialText = ""
                        Toast.makeText(
                            context,
                            "Imported \"${session.title}\" (${messages.size} messages) safely via chunked ingestion!",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                )
            },
            onBrowseImportFile = {
                documentPickerLauncher.launch(FileProcessingService.SUPPORTED_MIME_TYPES)
            }
        )
    }

    val activeBufferChat = currentChat
    if (showBufferBridgeDialog && activeBufferChat != null) {
        MemoryBufferBridgeDialog(
            chat = activeBufferChat,
            metrics = bufferMetrics,
            relayState = relayServerState,
            nexusBridgeState = nexusBridgeState,
            onReconnectNexusBridge = {
                viewModel.reconnectAndSyncNexusBridge()
                Toast.makeText(context, "Syncing window with Nexus Bridge", Toast.LENGTH_SHORT).show()
            },
            onSetBufferSizeLimit = { limit -> viewModel.setBufferSizeLimit(limit) },
            onSetUserTurnBufferLimit = { limit -> viewModel.setUserTurnBufferLimit(limit) },
            onSetMaxBufferTurns = { limit -> viewModel.setMaxBufferTurns(limit) },
            onFlushRamBuffer = {
                viewModel.flushRamAndTransientDiskBuffer()
                Toast.makeText(context, context.getString(R.string.turn_buffer_flushed_toast), Toast.LENGTH_SHORT).show()
            },
            onPurgeDiskCache = {
                viewModel.purgeDiskCache()
                Toast.makeText(context, "All disk caches purged & re-indexed", Toast.LENGTH_SHORT).show()
            },
            onClearIncomingDiskCache = {
                viewModel.clearIncomingDiskCache()
                Toast.makeText(context, "Cleared incoming (AI responses) disk buffer", Toast.LENGTH_SHORT).show()
            },
            onClearOutgoingDiskCache = {
                viewModel.clearOutgoingDiskCache()
                Toast.makeText(context, "Cleared outgoing (User queries) disk buffer", Toast.LENGTH_SHORT).show()
            },
            onOpenInChrome = {
                viewModel.openCurrentChatInChrome()
            },
            onCopyBridgePayload = {
                val payload = viewModel.getChromeBridgePayload()
                com.example.util.ClipboardHelper.copyPlainText(
                    context = context,
                    label = "Gemini Chrome Bridge",
                    text = payload,
                    toastMessage = "Sync package copied to clipboard"
                )
            },
            onImportFromChrome = { payload ->
                viewModel.importFromChrome(payload) { success ->
                    if (success) {
                        Toast.makeText(context, "Synced successfully from Chrome!", Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(context, "Invalid Chrome sync package", Toast.LENGTH_LONG).show()
                    }
                }
            },
            onOpenCouplerDialog = {
                couplerInitialPayload = ""
                couplerInitialTab = 0
                showCouplerDialog = true
            },
            onDismiss = { showBufferBridgeDialog = false }
        )
    }

    if (showCouplerDialog) {
        val rawMessages by viewModel.rawCurrentMessages.collectAsStateWithLifecycle()
        GeminiCouplerDialog(
            currentChat = currentChat,
            messages = rawMessages,
            initialPayload = couplerInitialPayload,
            initialTab = couplerInitialTab,
            onDismiss = {
                showCouplerDialog = false
                couplerInitialPayload = ""
            },
            onAppendToCurrentChat = { incoming ->
                currentChat?.let { chat ->
                    viewModel.appendPiggybackMessages(chat.id, incoming)
                }
            },
            onCreateCoupledChat = { title, wakeWord, messages ->
                viewModel.createCoupledChat(title, wakeWord, messages) { newId ->
                    viewModel.selectChat(newId)
                }
            },
            onRecordHandoff = {
                viewModel.recordCouplerHandoff()
            }
        )
    }

    if (showPowerConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showPowerConfirmDialog = false },
            title = { Text("Exit Application") },
            text = { Text("Are you sure you want to release microphone handles, stop voice listening, and exit Gemini Wake?") },
            confirmButton = {
                Button(
                    onClick = {
                        showPowerConfirmDialog = false
                        viewModel.cleanShutdown(context as? android.app.Activity)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("Exit Now")
                }
            },
            dismissButton = {
                TextButton(onClick = { showPowerConfirmDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    if (showImageGenDialog) {
        com.example.ui.components.ImageGenerationDialog(
            onDismiss = { showImageGenDialog = false },
            onGenerate = { prompt, ratio ->
                viewModel.generateImageAndPostToChat(prompt, ratio)
            }
        )
    }

    if (showControlSheet) {
        ModalBottomSheet(
            onDismissRequest = { showControlSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = MaterialTheme.colorScheme.surface,
            dragHandle = { BottomSheetDefaults.DragHandle() }
        ) {
            com.example.ui.components.GeminiControlSheet(
                chat = currentChat,
                bufferMetrics = bufferMetrics,
                appTheme = appTheme,
                onSetAppTheme = { viewModel.setAppTheme(it) },
                isHandsFreeActive = isHandsFreeActive,
                handsFreeVoiceState = handsFreeVoiceState,
                onToggleHandsFree = { viewModel.toggleHandsFreeVoice(it) },
                wakeWordSensitivity = wakeWordSensitivity,
                onSetWakeWordSensitivity = { viewModel.setWakeWordSensitivity(it) },
                stopwatchSeconds = openChatTimerSeconds,
                isStopwatchRunning = isOpenChatTimerRunning,
                onToggleStopwatch = { viewModel.toggleOpenChatTimer() },
                onResetStopwatch = { viewModel.resetOpenChatTimer() },
                onOpenCoupler = {
                    showControlSheet = false
                    couplerInitialPayload = ""
                    couplerInitialTab = 0
                    showCouplerDialog = true
                },
                onOpenBufferBridge = {
                    showControlSheet = false
                    showBufferBridgeDialog = true
                },
                useGoogleSearch = useGoogleSearch,
                onToggleGoogleSearch = { viewModel.setUseGoogleSearch(it) },
                useGoogleMaps = useGoogleMaps,
                onToggleGoogleMaps = { viewModel.setUseGoogleMaps(it) },
                onOpenImageGen = {
                    showControlSheet = false
                    showImageGenDialog = true
                },
                onAttachPhoto = {
                    showControlSheet = false
                    photoPickerLauncher.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                    )
                },
                onAttachVideo = {
                    showControlSheet = false
                    photoPickerLauncher.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)
                    )
                },
                assistantVoiceEnabled = isAutoSpeakEnabled,
                onToggleAssistantVoice = { viewModel.setAssistantVoiceEnabled(it) },
                assistantVoiceVolume = assistantVoiceVolume,
                onSetAssistantVoiceVolume = { viewModel.setAssistantVoiceVolume(it) },
                onOpenSettingsScreen = {
                    showControlSheet = false
                    navigateInApp(Screen.Settings)
                },
                onOpenDiagnosticLog = {
                    showControlSheet = false
                    navigateInApp(Screen.DiagnosticLog)
                },
                onEditChat = {
                    showControlSheet = false
                    chatToEdit = currentChat
                    showCreateEditDialog = true
                },
                onExportConversation = {
                    showControlSheet = false
                    val title = currentChat?.title ?: "chat"
                    val sanitized = title.replace("[^a-zA-Z0-9_-]".toRegex(), "_")
                    exportDocLauncher.launch("${sanitized}_export.txt")
                },
                onShareLogsAsJson = {
                    showControlSheet = false
                    if (sessionStatisticsViewModel != null) {
                        sessionStatisticsViewModel.shareBackup(
                            context = context,
                            format = com.example.util.BackupExportFormat.JSON,
                            chatId = currentChat?.id,
                            onError = { err ->
                                Toast.makeText(context, "JSON export failed: $err", Toast.LENGTH_SHORT).show()
                            }
                        )
                    } else {
                        viewModel.shareChatInteractionLogsAsJson(
                            context = context,
                            chatId = currentChat?.id,
                            onError = { err ->
                                Toast.makeText(context, "JSON export failed: $err", Toast.LENGTH_SHORT).show()
                            }
                        )
                    }
                },
                onShareLogsAsCsv = {
                    showControlSheet = false
                    sessionStatisticsViewModel?.shareBackup(
                        context = context,
                        format = com.example.util.BackupExportFormat.CSV,
                        chatId = currentChat?.id,
                        onError = { err ->
                            Toast.makeText(context, "CSV export failed: $err", Toast.LENGTH_SHORT).show()
                        }
                    )
                },
                notifyActiveChatReplies = notifyActiveChatReplies,
                permissionsResetCount = permissionsResetCount,
                onToggleNotifyActiveChatReplies = { enabled ->
                    viewModel.setNotifyActiveChatReplies(enabled)
                    if (enabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    }
                },
                onResetPermissions = { handleResetPermissions() },
                onRequestRequiredPermissions = { launchRequiredPermissionsRequest() },
                primaryApiKey = primaryApiKey,
                backupApiKey = backupApiKey,
                activeKeyType = activeKeyType,
                onSavePrimaryApiKey = { key ->
                    viewModel.setPrimaryApiKey(key)
                    Toast.makeText(context, "Saved Primary Gemini API Key", Toast.LENGTH_SHORT).show()
                },
                onSaveBackupApiKey = { key ->
                    viewModel.setBackupApiKey(key)
                },
                onToggleActiveKey = { viewModel.toggleActiveKey() },
                geminiModelTier = viewModel.geminiModelTier.collectAsStateWithLifecycle().value,
                onSetGeminiModelTier = { tier ->
                    viewModel.setGeminiModelTier(tier)
                    Toast.makeText(
                        context,
                        "Gemini model updated: ${tier.displayLabel} (${tier.modelName})",
                        Toast.LENGTH_SHORT
                    ).show()
                },
                geminiProcessingMode = viewModel.geminiProcessingMode.collectAsStateWithLifecycle().value,
                onSetGeminiProcessingMode = { mode ->
                    viewModel.setGeminiProcessingMode(mode)
                    Toast.makeText(
                        context,
                        "Gemini mode: ${mode.displayLabel}",
                        Toast.LENGTH_SHORT
                    ).show()
                },
                onOpenUniversalClockDrawer = {
                    showControlSheet = false
                    com.example.ui.components.GlobalDrawerController.openRightQuickActionDrawer()
                },
                onDismiss = { showControlSheet = false }
            )
        }
    }

    if (renderGlobalOverlaysInMainApp) {
        MainGlobalDrawersAndAlertsLayer(
            viewModel = viewModel,
            authViewModel = authViewModel,
            currentScreen = currentScreen,
            onNavigate = navigateInApp,
            onQuitExit = { showPowerConfirmDialog = true }
        )
    }

    if (showVoiceGestureTutorialOverlay) {
        com.example.ui.components.VoiceGestureTutorialOverlay(
            onDismiss = {
                showVoiceGestureTutorialOverlay = false
                com.example.util.AppSettingsManager.setVoiceGestureTutorialCompleted(context, true)
            },
            onComplete = {
                showVoiceGestureTutorialOverlay = false
                com.example.util.AppSettingsManager.setVoiceGestureTutorialCompleted(context, true)
            }
        )
    }

    val activeChatForHub = if (currentScreen is Screen.Chat) {
        chats.firstOrNull { it.id == currentScreen.chatId } ?: chats.firstOrNull { it.id == currentChatId }
    } else {
        chats.firstOrNull { it.id == currentChatId } ?: chats.firstOrNull()
    }
    val activeMessagesForHub = if (activeChatForHub != null && activeChatForHub.id == currentChatId) {
        hotMessages
    } else {
        emptyList()
    }
    com.example.ui.components.ImportExportHubSheet(
        isOpen = showImportExportHub,
        activeChat = activeChatForHub,
        activeChatMessages = activeMessagesForHub,
        onDismiss = { showImportExportHub = false },
        onExportActiveChatZip = { includeLocalAttachments, saveViaSaf ->
            executeSingleChatZipExport(
                activeChatForHub,
                activeMessagesForHub,
                includeLocalAttachments,
                saveViaSaf
            )
        },
        onExportActiveChatTxt = {
            if (activeChatForHub != null) {
                if (activeMessagesForHub.isEmpty()) {
                    Toast.makeText(context, R.string.chat_share_txt_empty, Toast.LENGTH_SHORT).show()
                } else {
                    val txtFile = com.example.nexus.engine.ChatSessionTranscriptExporter.writeTempChatExportFile(
                        context = context,
                        chat = activeChatForHub,
                        messages = activeMessagesForHub,
                        format = com.example.nexus.engine.ChatExportFormat.PLAIN_TEXT
                    )
                    val shareIntent = com.example.nexus.engine.ChatSessionTranscriptExporter.createShareChatExportIntent(
                        context = context,
                        exportedFile = txtFile,
                        format = com.example.nexus.engine.ChatExportFormat.PLAIN_TEXT,
                        chatTitle = activeChatForHub.title
                    )
                    context.startActivity(shareIntent)
                }
            }
        },
        onOpenJsonCsvBackupDialog = { showBackupExportDialog = true },
        onImportFileOrZipOrPdf = {
            hubImportFileLauncher.launch(FileProcessingService.SUPPORTED_MIME_TYPES)
        },
        onOpenPasteImportDialog = {
            importInitialText = ""
            showImportDialog = true
        },
        onShareLocalExportFile = { file ->
            runCatching {
                val shareIntent = com.example.nexus.engine.PdfPageRangeSplitEngine.createShareFileIntent(
                    context = context,
                    file = file,
                    mimeType = com.example.nexus.engine.PdfPageRangeSplitEngine.resolveMimeTypeForExportFile(file.name),
                    subjectTitle = file.nameWithoutExtension
                )
                context.startActivity(shareIntent)
            }.onFailure { err ->
                Toast.makeText(context, "Share failed: ${err.localizedMessage ?: "error"}", Toast.LENGTH_SHORT).show()
            }
        },
        onSaveLocalExportViaSaf = { file ->
            authScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                val bytes = runCatching { file.readBytes() }.getOrNull()
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                    if (bytes != null) {
                        if (file.extension.equals("zip", ignoreCase = true)) {
                            pendingSafZipBytes = bytes
                            saveChatZipSafLauncher.launch(file.name)
                        } else {
                            pendingSafDocumentBytes = bytes
                            saveWorkbenchDocumentSafLauncher.launch(file.name)
                        }
                    } else {
                        Toast.makeText(context, "Unable to read local export file.", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        },
        onOpenAndSplitPdf = {
            openPdfForSplitLauncher.launch(arrayOf("application/pdf"))
        },
        onPreviewSavedPdf = { file ->
            viewModel.openChatPdfPreviewFromFile(file, file.name)
        }
    )

    val directZipChat = pendingChatZipPromptChat
    if (directZipChat != null) {
        val attachmentsFound = remember(directZipChat.id, pendingChatZipPromptMessages) {
            com.example.nexus.engine.SingleChatZipExporter.findLocalAttachmentsForChat(context, pendingChatZipPromptMessages)
        }
        val sizeSummary = com.example.nexus.engine.ChatSessionTranscriptExporter.formatByteSizeLabel(
            attachmentsFound.sumOf { it.sizeBytes }
        )
        AlertDialog(
            onDismissRequest = { pendingChatZipPromptChat = null },
            modifier = Modifier.testTag("zip_embed_attachments_dialog"),
            title = { Text("Include Local Attachments?") },
            text = {
                Text(
                    "${attachmentsFound.size} offline attachment file(s) ($sizeSummary) are stored on disk for \"${directZipChat.title}\".\n\nBundle them inside `attachments/` in the ZIP archive, or export transcripts + pinned turns + attachment metadata only?"
                )
            },
            confirmButton = {
                androidx.compose.material3.Button(
                    onClick = {
                        val msgs = pendingChatZipPromptMessages
                        pendingChatZipPromptChat = null
                        executeSingleChatZipExport(directZipChat, msgs, true, true)
                    },
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("zip_embed_attachments_yes")
                ) {
                    Text("Include Attachments")
                }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(
                    onClick = {
                        val msgs = pendingChatZipPromptMessages
                        pendingChatZipPromptChat = null
                        executeSingleChatZipExport(directZipChat, msgs, false, true)
                    },
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("zip_embed_attachments_no")
                ) {
                    Text("Metadata Only")
                }
            }
        )
    }
    }
    }
}

@Composable
private fun MainGlobalDrawersAndAlertsLayer(
    viewModel: MainViewModel,
    authViewModel: com.example.ui.auth.AuthViewModel,
    nexusWorkspaceViewModel: com.example.nexus.ui.NexusWorkspaceViewModel? = null,
    currentScreen: Screen,
    onNavigate: (Screen) -> Unit,
    onQuitExit: () -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val layerScope = rememberCoroutineScope()

    val isLeftNavDrawerOpen by com.example.ui.components.GlobalDrawerController.isLeftNavDrawerOpen.collectAsStateWithLifecycle()
    val isRightQuickActionDrawerOpen by com.example.ui.components.GlobalDrawerController.isRightQuickActionDrawerOpen.collectAsStateWithLifecycle()
    val chats by viewModel.allChats.collectAsStateWithLifecycle()
    val currentChatId by viewModel.currentChatId.collectAsStateWithLifecycle()
    val currentChat by viewModel.currentChat.collectAsStateWithLifecycle()
    val defaultPersistenceEnabled by viewModel.defaultPersistenceEnabled.collectAsStateWithLifecycle()
    val openChatTimerSeconds by viewModel.openChatTimerSeconds.collectAsStateWithLifecycle()
    val isOpenChatTimerRunning by viewModel.isOpenChatTimerRunning.collectAsStateWithLifecycle()

    val pendingVoiceConfirmation by com.example.tracker.ProgrammableTrackerManager.pendingVoiceConfirmation.collectAsStateWithLifecycle()
    val activeTrackerFileConflict by com.example.tracker.ProgrammableTrackerManager.activeFileConflict.collectAsStateWithLifecycle()
    val activeCriticalDazzleAlert by com.example.util.AppSettingsManager.activeCriticalDazzleAlert.collectAsStateWithLifecycle()
    val wakeHandoffVisualState by viewModel.wakeHandoffVisualState.collectAsStateWithLifecycle()
    val liveAudioRmsDb by viewModel.speechRecognitionCoordinator.audioRmsDb.collectAsStateWithLifecycle()
    val offlineQuestQueueingEnabled by viewModel.offlineQuestQueueingEnabled.collectAsStateWithLifecycle()
    val adventureStateForOverlay by viewModel.adventureState.collectAsStateWithLifecycle()
    val relayServerState by viewModel.relayServerState.collectAsStateWithLifecycle()
    val overlayVoiceActivityState by viewModel.voiceActivityState.collectAsStateWithLifecycle()
    val navigationGateState by viewModel.navigationGateState.collectAsStateWithLifecycle()
    val inAppVisualAlert by com.example.voice.AudioStateMediator.inAppVisualAlert.collectAsStateWithLifecycle()
    val audioDiscipline by com.example.voice.AudioStateMediator.disciplineState.collectAsStateWithLifecycle()
    val cleanMainScreenModeEnabled by viewModel.cleanMainScreenModeEnabled.collectAsStateWithLifecycle()
    val adaptiveSyncResetPillEnabled by com.example.util.AppSettingsManager.adaptiveSyncResetPillEnabled.collectAsStateWithLifecycle()
    val showOverlayStatusPills = !cleanMainScreenModeEnabled &&
        currentScreen !is Screen.Settings &&
        currentScreen !is Screen.HiddenSyncDiagnostics
    val showAdaptiveSyncResetPill = !cleanMainScreenModeEnabled &&
        adaptiveSyncResetPillEnabled &&
        (currentScreen is Screen.Home || currentScreen is Screen.Chat)

    LaunchedEffect(adventureStateForOverlay.pendingOfflineSyncCount) {
        com.example.util.RoomFirestoreSyncStatusMonitor.updateAdventurePendingCount(
            adventureStateForOverlay.pendingOfflineSyncCount
        )
    }

    LaunchedEffect(inAppVisualAlert?.id) {
        val alert = inAppVisualAlert ?: return@LaunchedEffect
        kotlinx.coroutines.delay(3500L)
        com.example.voice.AudioStateMediator.consumeInAppVisualAlert(alert.id)
    }

    androidx.compose.foundation.layout.Box(modifier = Modifier.fillMaxSize()) {
        com.example.ui.components.DraggableSyncStatusBarPill(
            isOfflineLocalOnlyMode = offlineQuestQueueingEnabled,
            pendingQueuedCount = adventureStateForOverlay.pendingOfflineSyncCount,
            onToggleSyncMode = { viewModel.toggleOfflineQuestQueueingMode() },
            visible = showOverlayStatusPills,
            activityState = overlayVoiceActivityState,
            gateState = navigationGateState,
            onToggleActivityListening = { viewModel.toggleActivityListeningPauseResume() },
            onCancelPendingConfirmation = { viewModel.cancelPendingDictionaryConfirmation() },
            onOpenVoiceDiagnostics = {
                viewModel.navigateToSettingsTab(com.example.ui.components.SettingsSectionTab.DIAGNOSTICS)
                onNavigate(Screen.Settings)
            },
            onBargeInAndResumeListening = {
                viewModel.bargeInTtsAndRearmListening("activity_pill_barge_in")
            },
            onExplicitStopHandsFree = {
                viewModel.explicitStopHandsFreeVoice("activity_pill_swipe_dismiss")
            }
        )

        com.example.ui.components.DraggableChromeBridgeHealthPill(
            relayServerState = relayServerState,
            onOpenDiagnostics = {
                viewModel.navigateToSettingsTab(com.example.ui.components.SettingsSectionTab.DIAGNOSTICS)
                onNavigate(Screen.Settings)
            },
            visible = showOverlayStatusPills
        )

        com.example.ui.components.DraggableAdaptiveSyncResetPill(
            visible = showAdaptiveSyncResetPill,
            onOpenAdaptiveSyncSettings = {
                viewModel.navigateToSettingsTab(com.example.ui.components.SettingsSectionTab.GENERAL_SETTINGS)
                onNavigate(Screen.Settings)
            }
        )

        androidx.compose.foundation.layout.Column(
            modifier = Modifier
                .align(androidx.compose.ui.Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = 56.dp),
            horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally,
            verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)
        ) {
            com.example.ui.components.AudioGatedInAppVisualBanner(
                alert = inAppVisualAlert,
                isHandsFreePausedForPlayback = audioDiscipline.isHandsFreePausedForUserPlayback,
                onDismiss = {
                    inAppVisualAlert?.let {
                        com.example.voice.AudioStateMediator.consumeInAppVisualAlert(it.id)
                    }
                }
            )

            com.example.ui.components.VoiceTrackerConfirmationBanner(
                confirmationState = pendingVoiceConfirmation,
                onConfirm = {
                    layerScope.launch {
                        com.example.tracker.ProgrammableTrackerManager.confirmPendingVoiceAction(context)
                    }
                },
                onCancel = {
                    com.example.tracker.ProgrammableTrackerManager.cancelPendingVoiceAction()
                }
            )
        }

        com.example.ui.components.MainLeftNavigationSidePanel(
            isOpen = isLeftNavDrawerOpen,
            currentScreen = currentScreen,
            activeChatId = currentChatId,
            onNavigate = onNavigate,
            onQuitExit = onQuitExit,
            onDismiss = { com.example.ui.components.GlobalDrawerController.closeLeftNavDrawer() },
            authViewModel = authViewModel,
            onOpenCloudBackupVault = {
                viewModel.openCloudBackupVault(authViewModel.currentUser.value)
            },
            onOpenNexusWorkspace = {
                com.example.ui.components.GlobalDrawerController.closeLeftNavDrawer()
                com.example.ui.components.GlobalDrawerController.closeRightQuickActionDrawer()
                if (currentScreen !is Screen.Home && currentScreen !is Screen.Chat) {
                    onNavigate(Screen.Home)
                }
                nexusWorkspaceViewModel?.openWorkspaceProminently(
                    isExpandedScreen = context.resources.configuration.screenWidthDp >= 600
                )
            },
            onOpenTasksWindow = {
                viewModel.openTasksWindow()
            }
        )

        com.example.ui.components.GlobalWakeActionDrawer(
            isOpen = isRightQuickActionDrawerOpen,
            stopwatchSeconds = openChatTimerSeconds,
            isStopwatchRunning = isOpenChatTimerRunning,
            onToggleStopwatch = { viewModel.toggleOpenChatTimer() },
            onResetStopwatch = { viewModel.resetOpenChatTimer() },
            onDispatchPromptToChat = { prompt ->
                val targetChat = currentChat
                    ?: chats.firstOrNull { it.isDefaultWakeChat }
                    ?: chats.firstOrNull()
                if (targetChat != null) {
                    viewModel.selectChat(targetChat.id)
                    onNavigate(Screen.Chat(targetChat.id))
                    viewModel.sendMessage(targetChat.id, prompt)
                } else {
                    val quickChat = ChatSession(
                        title = "Quick Action Assistant",
                        wakeWord = "Hey Gemini",
                        isDefaultWakeChat = true,
                        isPersistent = defaultPersistenceEnabled
                    )
                    viewModel.saveChat(quickChat) { newId ->
                        viewModel.selectChat(newId)
                        onNavigate(Screen.Chat(newId))
                        viewModel.sendMessage(newId, prompt)
                    }
                }
            },
            onDismiss = { com.example.ui.components.GlobalDrawerController.closeRightQuickActionDrawer() }
        )

        val conflictBundle = activeTrackerFileConflict
        if (conflictBundle != null) {
            com.example.studio.conflict.DuplicateFileConflictDialog(
                conflict = conflictBundle.conflictState,
                existingFileNames = conflictBundle.existingFileNames,
                onResolve = { action ->
                    layerScope.launch {
                        com.example.tracker.ProgrammableTrackerManager.resolveActiveFileConflict(
                            context = context,
                            action = action
                        )
                    }
                }
            )
        }

        com.example.ui.components.CriticalScreenEdgeDazzleOverlay(
            alertState = activeCriticalDazzleAlert,
            onDismiss = { com.example.util.AppSettingsManager.dismissCriticalScreenDazzle() }
        )

        com.example.ui.components.WakeWordHandoffOverlay(
            handoffState = wakeHandoffVisualState,
            liveRmsDb = liveAudioRmsDb,
            onDismiss = { viewModel.dismissWakeHandoffVisualIndicator() },
            onOpenTargetChat = { targetChatId ->
                val phrase = wakeHandoffVisualState?.matchedPhrase ?: "Hey Gemini"
                viewModel.dismissWakeHandoffVisualIndicator()
                viewModel.openChat(targetChatId)
                onNavigate(Screen.Chat(targetChatId))
                viewModel.startHandsFreeInChatDictationAfterWake(phrase)
            }
        )

        val restoredChatEvent by viewModel.restoredChatSnackbarEvent.collectAsStateWithLifecycle()
        val backgroundSyncFailureEvent by com.example.sync.BackgroundSyncSnackbarNotifier.snackbarEvent.collectAsStateWithLifecycle()
        val globalRestoreSnackbarHostState = remember { androidx.compose.material3.SnackbarHostState() }
        LaunchedEffect(backgroundSyncFailureEvent?.eventId) {
            val syncErr = backgroundSyncFailureEvent ?: return@LaunchedEffect
            val msg = syncErr.message.ifBlank {
                context.getString(R.string.background_sync_failed_snackbar, syncErr.workerLabel)
            }
            com.example.sync.BackgroundSyncSnackbarNotifier.consume(syncErr.eventId)
            globalRestoreSnackbarHostState.showAudioGatedSnackbar(
                context = context,
                message = msg,
                withDismissAction = true,
                duration = androidx.compose.material3.SnackbarDuration.Long,
                category = "BACKGROUND_SYNC_FAILED"
            )
        }
        if (currentScreen !is Screen.CloudBackupVault) {
            LaunchedEffect(restoredChatEvent?.eventId) {
                val event = restoredChatEvent ?: return@LaunchedEffect
                val msg = context.getString(R.string.restored_chat_snackbar_message, event.chatTitle)
                val openLabel = context.getString(R.string.restored_chat_snackbar_action_open)
                viewModel.consumeRestoredChatSnackbarEvent()
                val res = globalRestoreSnackbarHostState.showAudioGatedSnackbar(
                    context = context,
                    message = msg,
                    actionLabel = openLabel,
                    withDismissAction = true,
                    duration = androidx.compose.material3.SnackbarDuration.Long,
                    category = "CLOUD_RESTORE"
                )
                if (res == androidx.compose.material3.SnackbarResult.ActionPerformed) {
                    viewModel.openRestoredChatInIdleComposerMode(event.chatId)
                }
            }
            androidx.compose.material3.SnackbarHost(
                hostState = globalRestoreSnackbarHostState,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp)
                    .testTag("restored_chat_snackbar_host")
            )
        }
    }
}

@Composable
private fun MainChatDetailSection(
    viewModel: MainViewModel,
    sessionStatisticsViewModel: com.example.ui.SessionStatisticsViewModel?,
    activeChatForScreen: ChatSession,
    chats: List<ChatSession>,
    audioRmsDb: Float,
    isAudioSpeaking: Boolean,
    isListening: Boolean,
    isSpeechRecognizerListening: Boolean,
    onNavigate: (Screen) -> Unit,
    onToggleHandsFree: () -> Unit,
    onRequestVoiceRecording: () -> Unit,
    onToggleNeuralVoiceDictationMode: () -> Unit = {},
    onEditChat: () -> Unit,
    onOpenBufferBridgeDialog: () -> Unit,
    onOpenCouplerDialog: () -> Unit,
    onTakePhoto: () -> Unit,
    onBrowseFiles: () -> Unit,
    onOpenControlSheet: () -> Unit,
    onOpenImportDialog: () -> Unit,
    onPowerExit: () -> Unit,
    onOpenImageGeneration: () -> Unit,
    onShareChatAsText: (() -> Unit)? = null,
    onExportChatAsZip: (() -> Unit)? = null,
    onOpenImportExportHub: (() -> Unit)? = null,
    onOpenLocalPdfPickerForSplit: (() -> Unit)? = null
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val hotMessages by viewModel.hotMessages.collectAsStateWithLifecycle()
    val streamingText by viewModel.streamingText.collectAsStateWithLifecycle()
    val isGenerating by viewModel.isGenerating.collectAsStateWithLifecycle()
    val isTurnWatchdogPromptVisible by viewModel.isTurnWatchdogPromptVisible.collectAsStateWithLifecycle()
    val errorMessage by viewModel.errorMessage.collectAsStateWithLifecycle()
    val triggerBanner by viewModel.triggerBanner.collectAsStateWithLifecycle()
    val isAutoSpeakEnabled by viewModel.isAutoSpeakEnabled.collectAsStateWithLifecycle()
    val bufferMetrics by viewModel.bufferMetrics.collectAsStateWithLifecycle()
    val hasMoreOlderMessages by viewModel.hasMoreOlderMessages.collectAsStateWithLifecycle()
    val isLoadingOlder by viewModel.isLoadingOlder.collectAsStateWithLifecycle()
    val customPrompts by viewModel.customPrompts.collectAsStateWithLifecycle()
    val openChatTimerSeconds by viewModel.openChatTimerSeconds.collectAsStateWithLifecycle()
    val isOpenChatTimerRunning by viewModel.isOpenChatTimerRunning.collectAsStateWithLifecycle()
    val showUsageLimitsComparison by viewModel.showUsageLimitsComparison.collectAsStateWithLifecycle()
    val isHandsFreeActive by viewModel.isHandsFreeActive.collectAsStateWithLifecycle()
    val handsFreeVoiceState by viewModel.handsFreeVoiceState.collectAsStateWithLifecycle()
    val voiceActivityState by viewModel.voiceActivityState.collectAsStateWithLifecycle()
    val dictateTrigger by viewModel.dictateTrigger.collectAsStateWithLifecycle()
    val sendTrigger by viewModel.sendTrigger.collectAsStateWithLifecycle()
    val heartbeatTrigger by viewModel.heartbeatTrigger.collectAsStateWithLifecycle()
    val currentDraftText by viewModel.currentDraftText.collectAsStateWithLifecycle()
    val stagedImageUri by viewModel.stagedImageUri.collectAsStateWithLifecycle()
    val stagedImageInfo by viewModel.stagedImageInfo.collectAsStateWithLifecycle()
    val screenshotBanner by viewModel.screenshotBanner.collectAsStateWithLifecycle()
    val importProgressState by viewModel.importProgressState.collectAsStateWithLifecycle()
    val activeKeyType by viewModel.activeKeyType.collectAsStateWithLifecycle()
    val stagedAttachment by viewModel.stagedAttachment.collectAsStateWithLifecycle()
    val isStagingAttachment by viewModel.isStagingAttachment.collectAsStateWithLifecycle()
    val attachmentStagingError by viewModel.attachmentStagingError.collectAsStateWithLifecycle()
    val isChatTurnRecording by viewModel.isChatTurnRecording.collectAsStateWithLifecycle()
    val isInChatDictationActive by viewModel.isInChatDictationActive.collectAsStateWithLifecycle()
    val isSpeechRecognizerListeningInChat by viewModel.isSpeechRecognizerListening.collectAsStateWithLifecycle()
    val networkState by viewModel.networkState.collectAsStateWithLifecycle()
    val webLinkHistory by viewModel.webLinkHistory.collectAsStateWithLifecycle()
    val voiceCommandHistory by viewModel.voiceCommandHistory.collectAsStateWithLifecycle()
    val wakeRetriggerEventId by viewModel.wakeRetriggerEventId.collectAsStateWithLifecycle()
    val isSleepMode by viewModel.isSleepMode.collectAsStateWithLifecycle()
    val sleepModeReason by viewModel.sleepModeReason.collectAsStateWithLifecycle()
    val lastHeardText by viewModel.wakeWordManager.lastHeardText.collectAsStateWithLifecycle()
    val wakeConversationSummary by viewModel.wakeConversationSummary.collectAsStateWithLifecycle()
    val favoriteChatIds by viewModel.favoriteChatIds.collectAsStateWithLifecycle()
    val pinnedChatIds by viewModel.pinnedChatIds.collectAsStateWithLifecycle()
    val chatCategoryMap by viewModel.chatCategoryMap.collectAsStateWithLifecycle()
    val chatTagsMap by viewModel.chatTagsMap.collectAsStateWithLifecycle()
    val messageCategoryMap by viewModel.messageCategoryMap.collectAsStateWithLifecycle()
    val attachedImageUri by viewModel.attachedImageUri.collectAsStateWithLifecycle()
    val pendingWakeQuery by viewModel.pendingWakeQuery.collectAsStateWithLifecycle()
    val currentChat by viewModel.currentChat.collectAsStateWithLifecycle()
    val currentlyPlayingMessageId by viewModel.currentlyPlayingMessageId.collectAsStateWithLifecycle()
    val isAudioTrackPlaying by viewModel.isAudioTrackPlaying.collectAsStateWithLifecycle()
    val playbackProgress by viewModel.playbackProgress.collectAsStateWithLifecycle()
    val playbackSpeed by viewModel.playbackSpeed.collectAsStateWithLifecycle()
    val currentPositionMs by viewModel.currentPositionMs.collectAsStateWithLifecycle()
    val durationMs by viewModel.durationMs.collectAsStateWithLifecycle()
    val isAudioMuted by viewModel.isAudioMuted.collectAsStateWithLifecycle()
    val audioSleepTimerMinutes by viewModel.audioSleepTimerMinutes.collectAsStateWithLifecycle()
    val convertingAudioMessageIds by viewModel.convertingAudioMessageIds.collectAsStateWithLifecycle()
    val recentAudioTracks by viewModel.recentAudioTracks.collectAsStateWithLifecycle()
    val equalizerPalette by viewModel.equalizerPalette.collectAsStateWithLifecycle()
    val equalizerSensitivity by viewModel.equalizerSensitivity.collectAsStateWithLifecycle()
    var showClearChannelHistoryConfirmDialog by remember(activeChatForScreen.id) { mutableStateOf(false) }
    val highlightedSearchMessageId by viewModel.highlightedSearchMessageId.collectAsStateWithLifecycle()
    val smartReplyState by viewModel.smartReplyState.collectAsStateWithLifecycle()
    val isCloudSyncFlushing by viewModel.isCloudSyncFlushing.collectAsStateWithLifecycle()

    ChatDetailScreen(
        chat = activeChatForScreen,
        messages = hotMessages,
        streamingText = streamingText,
        isGenerating = isGenerating,
        isTurnWatchdogPromptVisible = isTurnWatchdogPromptVisible,
        onCancelActiveTurn = { viewModel.cancelActiveGenerationTurn() },
        smartReplyState = smartReplyState,
        onRetrySmartChips = { viewModel.retrySmartRepliesForActiveChat(activeChatForScreen.id, hotMessages) },
        onDismissSmartChips = { viewModel.dismissSmartReplies() },
        isCloudSyncFlushing = isCloudSyncFlushing,
        onFlushToCloud = { viewModel.flushActiveChatToCloud(activeChatForScreen.id) },
        errorMessage = errorMessage,
        triggerBanner = triggerBanner,
        isAutoSpeakEnabled = isAutoSpeakEnabled,
        isSpeaking = isAudioSpeaking,
        bufferMetrics = bufferMetrics,
        hasMoreOlderMessages = hasMoreOlderMessages,
        isLoadingOlder = isLoadingOlder,
        customPrompts = customPrompts,
        onBack = { onNavigate(viewModel.popBackStack(Screen.Home)) },
        highlightedMessageId = highlightedSearchMessageId,
        onConsumeHighlightedMessage = { viewModel.clearHighlightedSearchMessage() },
        onSendMessage = { text ->
            viewModel.sendMessage(activeChatForScreen.id, text)
        },
        onToggleAutoSpeak = { viewModel.toggleAutoSpeak() },
        onSpeakText = { text -> viewModel.speakMessage(text) },
        onStopSpeaking = { viewModel.stopSpeaking() },
        onClearHistory = { showClearChannelHistoryConfirmDialog = true },
        onEditChat = onEditChat,
        onLoadOlderMessages = { viewModel.loadOlderMessages() },
        onOpenBufferBridgeDialog = onOpenBufferBridgeDialog,
        onOpenCouplerDialog = onOpenCouplerDialog,
        onDismissTriggerBanner = { viewModel.clearTriggerBanner() },
        onToggleChatPersistence = { viewModel.toggleChatPersistence(activeChatForScreen.id) },
        openChatTimerSeconds = openChatTimerSeconds,
        isOpenChatTimerRunning = isOpenChatTimerRunning,
        showUsageLimitsComparison = showUsageLimitsComparison,
        onToggleOpenChatTimer = { viewModel.toggleOpenChatTimer() },
        onResetOpenChatTimer = { viewModel.resetOpenChatTimer() },
        onToggleUsageLimitsComparison = { enabled -> viewModel.toggleUsageLimitsComparison(enabled) },
        onAddCustomPrompt = { pTitle, pText -> viewModel.addCustomPrompt(pTitle, pText) },
        onDeleteCustomPrompt = { id -> viewModel.deleteCustomPrompt(id) },
        isHandsFreeActive = isHandsFreeActive,
        handsFreeVoiceState = handsFreeVoiceState,
        dictateTrigger = dictateTrigger,
        sendTrigger = sendTrigger,
        heartbeatTrigger = heartbeatTrigger,
        draftSpokenText = currentDraftText,
        onToggleHandsFree = onToggleHandsFree,
        stagedImageUri = stagedImageUri,
        stagedImageInfo = stagedImageInfo,
        screenshotBanner = screenshotBanner,
        onDismissScreenshotBanner = { viewModel.dismissScreenshotBanner() },
        onRemoveStagedImage = { viewModel.clearStagedImage() },
        onDispatchScreenshotToCoupler = { prompt ->
            currentChat?.id?.let { id ->
                viewModel.dispatchScreenshotToCoupler(id, prompt)
                viewModel.clearStagedImage()
            }
        },
        importProgressState = importProgressState,
        onCancelImport = { viewModel.cancelChatImport() },
        activeKeyType = activeKeyType,
        onToggleActiveKey = { viewModel.toggleActiveKey() },
        onTakePhoto = onTakePhoto,
        onBrowseFiles = onBrowseFiles,
        stagedAttachment = stagedAttachment,
        isStagingAttachment = isStagingAttachment,
        attachmentStagingError = attachmentStagingError,
        onDismissAttachmentStagingError = { viewModel.clearAttachmentStagingError() },
        onClearStagedAttachment = { viewModel.clearStagedAttachment() },
        onUpdateChatTheme = { theme ->
            currentChat?.id?.let { id ->
                viewModel.updateChatTheme(id, theme)
            }
        },
        onOpenControlSheet = onOpenControlSheet,
        onOpenImportDialog = onOpenImportDialog,
        onPowerExit = onPowerExit,
        isVoiceRecording = isChatTurnRecording,
        isInChatDictationActive = isInChatDictationActive ||
            (isSpeechRecognizerListeningInChat && viewModel.speechRecognitionCoordinator.isInChatDictationMode),
        audioRmsDb = audioRmsDb,
        viewModel = viewModel,
        onStartVoiceRecording = onRequestVoiceRecording,
        onToggleInChatDictation = onRequestVoiceRecording,
        activeVoiceEngineMode = viewModel.voiceEngineMode.collectAsStateWithLifecycle().value,
        onToggleNeuralVoiceDictationMode = onToggleNeuralVoiceDictationMode,
        onSendVoiceRecording = { promptText -> viewModel.finishVoiceRecordingAndSend(promptText) },
        onCancelVoiceRecording = { viewModel.cancelVoiceRecording() },
        networkState = networkState,
        onRefreshNetwork = { viewModel.refreshNetworkStatus() },
        webLinkHistory = webLinkHistory,
        onOpenChatLink = { url, label ->
            val entry = viewModel.recordChatLinkOpened(url, label, currentChat?.title)
            val targetUrl = entry?.url ?: url
            viewModel.openExternalUrlWithTransientGuard(context, targetUrl)
            com.example.util.InAppBrowserLauncher.openUrl(
                context = context,
                rawUrl = targetUrl,
                title = label,
                chatTitle = currentChat?.title,
                recordHistoryAndBridge = false
            )
        },
        onSubmitWebSearchOrUrl = { queryOrUrl ->
            val entry = viewModel.submitWebSearchOrUrl(queryOrUrl)
            if (entry != null) {
                viewModel.openExternalUrlWithTransientGuard(context, entry.url)
                com.example.util.InAppBrowserLauncher.openUrl(
                    context = context,
                    rawUrl = entry.url,
                    title = entry.titleOrQuery,
                    chatTitle = currentChat?.title,
                    recordHistoryAndBridge = false
                )
            }
        },
        onOpenWebHistoryEntry = { entry ->
            viewModel.submitWebSearchOrUrl(entry.url)
            viewModel.openExternalUrlWithTransientGuard(context, entry.url)
            com.example.util.InAppBrowserLauncher.openUrl(
                context = context,
                rawUrl = entry.url,
                title = entry.titleOrQuery,
                chatTitle = entry.chatTitle ?: currentChat?.title,
                recordHistoryAndBridge = false
            )
        },
        onDeleteWebHistoryEntry = { id -> viewModel.deleteWebHistoryEntry(id) },
        onClearAllWebHistory = { viewModel.clearAllWebHistory() },
        voiceCommandHistory = voiceCommandHistory,
        onDeleteVoiceCommandEntry = { id -> viewModel.deleteVoiceCommandEntry(id) },
        onClearAllVoiceCommands = { viewModel.clearAllVoiceCommandHistory() },
        onClearCorruptedHistory = {
            val count = viewModel.clearCorruptedHistory()
            Toast.makeText(context, "History verified & repaired ($count entries cleaned).", Toast.LENGTH_SHORT).show()
        },
        onTextInputFocusChanged = { focused -> viewModel.onTextInputFocusChanged(focused) },
        wakeRetriggerEventId = wakeRetriggerEventId,
        isSleepMode = isSleepMode,
        sleepModeReason = sleepModeReason,
        onEnterSleepMode = { viewModel.enterSleepMode("Manual sleep mode enabled") },
        onExitSleepMode = { viewModel.exitSleepModeAndResumeListening() },
        onShareLogsAsJson = {
            if (sessionStatisticsViewModel != null) {
                sessionStatisticsViewModel.shareBackup(
                    context = context,
                    format = com.example.util.BackupExportFormat.JSON,
                    chatId = currentChat?.id,
                    onError = { err ->
                        Toast.makeText(context, "JSON export failed: $err", Toast.LENGTH_SHORT).show()
                    }
                )
            } else {
                viewModel.shareChatInteractionLogsAsJson(
                    context = context,
                    chatId = currentChat?.id,
                    onError = { err ->
                        Toast.makeText(context, "JSON export failed: $err", Toast.LENGTH_SHORT).show()
                    }
                )
            }
        },
        onShareLogsAsCsv = {
            sessionStatisticsViewModel?.shareBackup(
                context = context,
                format = com.example.util.BackupExportFormat.CSV,
                chatId = currentChat?.id,
                onError = { err ->
                    Toast.makeText(context, "CSV export failed: $err", Toast.LENGTH_SHORT).show()
                }
            )
        },
        onShareChatAsText = onShareChatAsText,
        onExportChatAsZip = onExportChatAsZip,
        onOpenImportExportHub = onOpenImportExportHub,
        onOpenPdfPreview = { uriString, fileName, fallbackBytes ->
            viewModel.openChatPdfPreviewFromUri(
                uriString = uriString,
                fileNameHint = fileName,
                fallbackBytes = fallbackBytes
            )
        },
        onOpenLocalPdfPickerForSplit = onOpenLocalPdfPickerForSplit,
        isWakeWordListening = isListening ||
            isSpeechRecognizerListening ||
            com.example.voice.WakeWordVoiceService.isServiceSpeechRecognizerListening.collectAsStateWithLifecycle().value ||
            com.example.voice.WakeWordVoiceService.isMicrophoneInitialized.collectAsStateWithLifecycle().value,
        lastHeardText = lastHeardText,
        wakeConversationSummary = wakeConversationSummary?.takeIf { it.chatId == activeChatForScreen.id },
        onGenerateWakeAiSummary = { viewModel.generateWakeAiSummary() },
        onOpenWakeFavoritesPicker = { viewModel.openWakeFavoritesPicker() },
        onDismissWakeSummary = { viewModel.dismissWakeConversationSummary() },
        isFavoriteChat = favoriteChatIds.contains(activeChatForScreen.id),
        onToggleFavoriteChat = {
            val isNowFav = viewModel.toggleFavoriteChat(activeChatForScreen.id)
            Toast.makeText(
                context,
                if (isNowFav) "Added \"${activeChatForScreen.title}\" to Favorite Wake Chats" else "Removed from Favorite Wake Chats",
                Toast.LENGTH_SHORT
            ).show()
        },
        isPinnedChat = activeChatForScreen.isPinned || pinnedChatIds.contains(activeChatForScreen.id),
        onTogglePinChat = {
            val isNowPinned = viewModel.togglePinnedChat(activeChatForScreen.id)
            Toast.makeText(
                context,
                if (isNowPinned) "Pinned \"${activeChatForScreen.title}\" to top of list" else "Unpinned \"${activeChatForScreen.title}\"",
                Toast.LENGTH_SHORT
            ).show()
        },
        chatCategory = chatCategoryMap[activeChatForScreen.id],
        chatTags = chatTagsMap[activeChatForScreen.id].orEmpty(),
        allChats = chats,
        chatCategoryMap = chatCategoryMap,
        messageCategoryMap = messageCategoryMap,
        onSelectChatFromCategoryBar = { targetId ->
            viewModel.selectChat(targetId)
            onNavigate(Screen.Chat(targetId))
        },
        onAnalyzeMedia = { uri, mimeType ->
            viewModel.stageMediaForAnalysis(uri, mimeType)
            Toast.makeText(context, "Media attached for analysis. Send a message to start.", Toast.LENGTH_SHORT).show()
        },
        onOpenImageGeneration = onOpenImageGeneration,
        onReassignChatCategory = { newCategory ->
            viewModel.reassignChatAndMessagesCategory(activeChatForScreen.id, newCategory)
            Toast.makeText(
                context,
                "Assigned \"${activeChatForScreen.title}\" & messages to $newCategory",
                Toast.LENGTH_SHORT
            ).show()
        },
        attachedImageUri = attachedImageUri,
        onStageAttachedImageUri = { uri ->
            viewModel.stageAttachedImageUri(uri, context)
        },
        onClearAttachedImage = { viewModel.clearAttachedImage() },
        onCheckAndStageClipboardImage = { viewModel.checkAndStageClipboardImage(context, forceFromUserAction = true) },
        onUpdateChatAppearance = { paletteId, backgroundStyle, primaryHex ->
            viewModel.updateChatAppearance(
                chatId = activeChatForScreen.id,
                colorPaletteId = paletteId,
                backgroundStyle = backgroundStyle,
                themeColorHex = primaryHex
            )
        },
        pendingWakeQuery = pendingWakeQuery,
        onConsumePendingWakeQuery = { viewModel.consumePendingWakeQuery() },
        pendingReminderCandidate = viewModel.pendingReminderCandidate.collectAsStateWithLifecycle().value?.takeIf {
            it.chatId == activeChatForScreen.id
        },
        chatReminders = viewModel.allReminders.collectAsStateWithLifecycle().value.filter {
            it.chatId == activeChatForScreen.id && !it.isCompleted
        },
        onConfirmReminderCandidate = { candidate ->
            viewModel.confirmPendingReminderCandidate(candidate)
            Toast.makeText(
                context,
                "Reminder set: \"${candidate.taskText}\" (${candidate.formattedDueLabel})",
                Toast.LENGTH_SHORT
            ).show()
        },
        onDismissReminderCandidate = {
            viewModel.dismissPendingReminderCandidate()
        },
        onCompleteReminder = { reminderId ->
            viewModel.completeReminder(reminderId)
            Toast.makeText(context, "Reminder completed!", Toast.LENGTH_SHORT).show()
        },
        onDeleteReminder = { reminderId ->
            viewModel.deleteReminder(reminderId)
        },
        currentlyPlayingMessageId = currentlyPlayingMessageId,
        isAudioTrackPlaying = isAudioTrackPlaying,
        playbackProgress = playbackProgress,
        playbackSpeed = playbackSpeed,
        currentPositionMs = currentPositionMs,
        durationMs = durationMs,
        isAudioMuted = isAudioMuted,
        sleepTimerMinutes = audioSleepTimerMinutes,
        convertingAudioMessageIds = convertingAudioMessageIds,
        onReadAloud = { viewModel.generateAudioForMessage(it) },
        onToggleAudio = { id, uri -> viewModel.playMessageAudio(id, uri) },
        onSeekAudio = { viewModel.seekMessageAudio(it) },
        onPlaybackSpeedChange = { viewModel.setPlaybackSpeed(it) },
        onToggleAudioMute = { viewModel.toggleAudioMute() },
        onSkipBackward = { viewModel.skipMessageAudio(-10_000L) },
        onSkipForward = { viewModel.skipMessageAudio(10_000L) },
        onSetSleepTimer = { viewModel.setAudioSleepTimer(it) },
        recentHistory = recentAudioTracks,
        onSelectHistoryTrack = { item -> viewModel.playMessageAudio(item.messageId, item.audioUri, item.title, item.artist) },
        equalizerPalette = equalizerPalette,
        equalizerSensitivity = equalizerSensitivity,
        onEqualizerSettingsChange = { palette, sens -> viewModel.setEqualizerCustomization(palette, sens) },
        onFlushRamBuffer = {
            viewModel.flushRamAndTransientDiskBuffer()
            Toast.makeText(context, context.getString(R.string.turn_buffer_flushed_toast), Toast.LENGTH_SHORT).show()
        },
        voiceActivityState = voiceActivityState,
        onToggleActivityListening = { viewModel.toggleActivityListeningPauseResume() },
        onCancelPendingActivityConfirmation = { viewModel.cancelPendingDictionaryConfirmation() },
        onOpenVoiceDiagnostics = {
            viewModel.navigateToSettingsTab(com.example.ui.components.SettingsSectionTab.DIAGNOSTICS)
            onNavigate(Screen.Settings)
        },
        miniAudioState = viewModel.miniAudioPlayerState.collectAsStateWithLifecycle().value,
        onToggleMiniAudioPlayPause = { viewModel.toggleMiniAudioPlayPause() },
        onStopAndDismissMiniAudio = { viewModel.stopAndDismissMiniAudio() },
        renderCategoryCollapsedEdgePill = false
    )

    if (showClearChannelHistoryConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showClearChannelHistoryConfirmDialog = false },
            modifier = Modifier.testTag("confirm_clear_channel_history_dialog"),
            title = { Text("Clear Channel History?") },
            text = {
                Text(
                    "Clear all messages in \"${activeChatForScreen.title}\"? Your wake word, greeting, and channel settings will be kept."
                )
            },
            confirmButton = {
                androidx.compose.material3.TextButton(
                    onClick = {
                        showClearChannelHistoryConfirmDialog = false
                        viewModel.clearChatHistory(activeChatForScreen.id)
                        Toast.makeText(
                            context,
                            "Cleared channel history for \"${activeChatForScreen.title}\"",
                            Toast.LENGTH_SHORT
                        ).show()
                    },
                    modifier = Modifier.testTag("confirm_clear_channel_history_button")
                ) {
                    Text("Clear History", color = androidx.compose.material3.MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(
                    onClick = { showClearChannelHistoryConfirmDialog = false },
                    modifier = Modifier.testTag("cancel_clear_channel_history_button")
                ) {
                    Text("Cancel")
                }
            }
        )
    }

}

@Composable
private fun MainHomeSection(
    viewModel: MainViewModel,
    authViewModel: com.example.ui.auth.AuthViewModel = androidx.lifecycle.viewmodel.compose.viewModel(),
    sessionStatisticsViewModel: com.example.ui.SessionStatisticsViewModel?,
    sessionStatisticsState: com.example.ui.SessionStatisticsUiState?,
    chats: List<ChatSession>,
    isListening: Boolean,
    audioRmsDb: Float,
    statusMessage: String,
    lastHeardText: String,
    onNavigate: (Screen) -> Unit,
    onToggleListening: () -> Unit,
    onCreateChat: () -> Unit,
    onEditChat: (ChatSession) -> Unit,
    onOpenImportDialog: () -> Unit,
    onOpenCouplerDialog: () -> Unit,
    onOpenControlSheet: () -> Unit,
    onPowerExit: () -> Unit,
    onCreateNewWakeTargetChat: (String, String) -> Unit,
    onOpenBackupExportDialog: () -> Unit,
    onQuickShareCsv: () -> Unit,
    onOpenBufferBridgeDialog: () -> Unit,
    onRequestAudioAction: (PendingAudioAction) -> Unit = {},
    onOpenImportExportHub: () -> Unit = onOpenImportDialog
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val allMessages by viewModel.allMessages.collectAsStateWithLifecycle()
    var chatPendingDelete by remember { mutableStateOf<com.example.data.model.ChatSession?>(null) }
    val defaultPersistenceEnabled by viewModel.defaultPersistenceEnabled.collectAsStateWithLifecycle()
    val preserveCacheAcrossSessions by viewModel.preserveCacheAcrossSessions.collectAsStateWithLifecycle()
    val heartbeatPingOnlyMode by viewModel.heartbeatPingOnlyMode.collectAsStateWithLifecycle()
    val isHandsFreeActive by viewModel.isHandsFreeActive.collectAsStateWithLifecycle()
    val voiceActivityState by viewModel.voiceActivityState.collectAsStateWithLifecycle()
    val dictateTrigger by viewModel.dictateTrigger.collectAsStateWithLifecycle()
    val sendTrigger by viewModel.sendTrigger.collectAsStateWithLifecycle()
    val heartbeatTrigger by viewModel.heartbeatTrigger.collectAsStateWithLifecycle()
    val activeTimerChatIds by viewModel.activeTimerChatIds.collectAsStateWithLifecycle()
    val liveTrackedSeconds by viewModel.liveTrackedSeconds.collectAsStateWithLifecycle()
    val voiceEngineMode by viewModel.voiceEngineMode.collectAsStateWithLifecycle()
    val isOrionVoicePlaying by viewModel.isOrionVoicePlaying.collectAsStateWithLifecycle()
    val isSleepMode by viewModel.isSleepMode.collectAsStateWithLifecycle()
    val sleepModeReason by viewModel.sleepModeReason.collectAsStateWithLifecycle()
    val wakeReadyVisualCue by viewModel.wakeReadyVisualCue.collectAsStateWithLifecycle()
    val importProgressState by viewModel.importProgressState.collectAsStateWithLifecycle()
    val appTheme by viewModel.appTheme.collectAsStateWithLifecycle()
    val networkState by viewModel.networkState.collectAsStateWithLifecycle()
    val webLinkHistory by viewModel.webLinkHistory.collectAsStateWithLifecycle()
    val voiceCommandHistory by viewModel.voiceCommandHistory.collectAsStateWithLifecycle()
    val vmEmail by authViewModel.googleAccountEmail.collectAsStateWithLifecycle()
    val vmName by authViewModel.googleAccountName.collectAsStateWithLifecycle()
    val mainVmEmail by viewModel.currentUserEmail.collectAsStateWithLifecycle()
    val mainVmName by viewModel.currentUserDisplayName.collectAsStateWithLifecycle()
    val currentUserEmail = vmEmail ?: mainVmEmail
    val currentUserDisplayName = vmName ?: mainVmName
    val cloudSyncStatus by viewModel.cloudSyncStatus.collectAsStateWithLifecycle()
    val favoriteChatIds by viewModel.favoriteChatIds.collectAsStateWithLifecycle()
    val pinnedChatIds by viewModel.pinnedChatIds.collectAsStateWithLifecycle()
    val chatCategoryMap by viewModel.chatCategoryMap.collectAsStateWithLifecycle()
    val chatTagsMap by viewModel.chatTagsMap.collectAsStateWithLifecycle()
    val availableCategories by viewModel.availableCategories.collectAsStateWithLifecycle()
    val selectedCategoryFilter by viewModel.selectedCategoryFilter.collectAsStateWithLifecycle()
    val homeSearchQuery by viewModel.homeSearchQuery.collectAsStateWithLifecycle()
    val deepSearchMatchedChatIds by viewModel.deepSearchMatchedChatIds.collectAsStateWithLifecycle()
    val deepSearchMessageSnippets by viewModel.deepSearchMessageSnippets.collectAsStateWithLifecycle()
    val searchHistory by viewModel.searchHistory.collectAsStateWithLifecycle()
    val allReminders by viewModel.allReminders.collectAsStateWithLifecycle()
    val offlineQuestQueueingEnabled by viewModel.offlineQuestQueueingEnabled.collectAsStateWithLifecycle()
    val adventureStateForTopBar by viewModel.adventureState.collectAsStateWithLifecycle()
    val batteryOptimizationStatus by viewModel.batteryOptimizationStatus.collectAsStateWithLifecycle()
    val isBatteryOptimizationBannerVisible by viewModel.isBatteryOptimizationBannerVisible.collectAsStateWithLifecycle()
    val savedContacts by viewModel.savedContacts.collectAsStateWithLifecycle()
    val isVoiceToTextInputActive by viewModel.isVoiceToTextInputActive.collectAsStateWithLifecycle()
    val voiceToTextLiveTranscript by viewModel.voiceToTextLiveTranscript.collectAsStateWithLifecycle()
    val bufferMetrics by viewModel.bufferMetrics.collectAsStateWithLifecycle()
    val isCloudSyncFlushing by viewModel.isCloudSyncFlushing.collectAsStateWithLifecycle()
    val cleanMainScreenModeEnabled by viewModel.cleanMainScreenModeEnabled.collectAsStateWithLifecycle()
    val activateTextInputEvent by viewModel.activateTextInputEvent.collectAsStateWithLifecycle()

    val contactPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickContact()
    ) { contactUri: Uri? ->
        if (contactUri != null) {
            viewModel.onContactPickedFromSystem(contactUri) { chatId ->
                if (chatId > 0L) {
                    onNavigate(Screen.ChatDetail(chatId))
                }
            }
        }
    }

    val homeArchiveImportPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            val activity = context as? MainActivity
            val started = activity?.handlePickedFileUri(
                uri = uri,
                targetChatId = null,
                action = FileProcessingService.ACTION_PROCESS_FILE_IMPORT
            ) ?: run {
                FileProcessingService.startServiceForUri(
                    context = context,
                    uri = uri,
                    targetChatId = null,
                    action = FileProcessingService.ACTION_PROCESS_FILE_IMPORT
                )
                true
            }
            if (started) {
                Toast.makeText(context, "Importing chat archive...", Toast.LENGTH_SHORT).show()
            }
        }
    }

    HomeScreen(
        chats = chats,
        isListening = isListening,
        audioRmsDb = audioRmsDb,
        statusMessage = statusMessage,
        lastHeardText = lastHeardText,
        defaultPersistenceEnabled = defaultPersistenceEnabled,
        preserveCacheAcrossSessions = preserveCacheAcrossSessions,
        heartbeatPingOnlyMode = heartbeatPingOnlyMode,
        isHandsFreeActive = isHandsFreeActive,
        dictateTrigger = dictateTrigger,
        sendTrigger = sendTrigger,
        heartbeatTrigger = heartbeatTrigger,
        activeTimerChatIds = activeTimerChatIds,
        liveTrackedSeconds = liveTrackedSeconds,
        voiceEngineMode = voiceEngineMode,
        isOrionVoicePlaying = isOrionVoicePlaying,
        onSetVoiceEngineMode = { viewModel.setVoiceEngineMode(it) },
        onPlayOrionTestSample = { viewModel.playOrionTestSample() },
        onToggleDefaultPersistence = { enabled -> viewModel.setDefaultPersistenceEnabled(enabled) },
        onTogglePreserveCacheAcrossSessions = { enabled -> viewModel.setPreserveCacheAcrossSessions(enabled) },
        onToggleHeartbeatPingOnlyMode = { enabled -> viewModel.setHeartbeatPingOnlyMode(enabled) },
        onToggleHandsFree = { enabled -> viewModel.toggleHandsFreeVoice(enabled) },
        onToggleListening = onToggleListening,
        onSelectChat = { id ->
            if (id > 0L) {
                viewModel.selectChat(id)
                onNavigate(Screen.Chat(id))
            }
        },
        onCreateChat = onCreateChat,
        onEditChat = onEditChat,
        onDeleteChat = { id ->
            val target = chats.firstOrNull { it.id == id }
            if (target != null) {
                chatPendingDelete = target
            } else {
                viewModel.deleteChat(id)
            }
        },
        onSetDefaultWakeChat = { id -> viewModel.setDefaultWakeChat(id) },
        onOpenWakeSettings = { onNavigate(Screen.WakeWordSettings) },
        onOpenNeuralVoicesSettings = { onNavigate(Screen.NeuralVoicesSettings) },
        onOpenCustomDictationSettings = { onNavigate(Screen.CustomDictationSettings) },
        onNavigateToSettings = { onNavigate(Screen.Settings) },
        onOpenHiddenSyncDiagnostics = { onNavigate(Screen.HiddenSyncDiagnostics) },
        onNavigateToWakeWordStudio = { onNavigate(Screen.WakeWordStudio) },
        onNavigateToDiagnostics = { onNavigate(Screen.DiagnosticLog) },
        isSleepMode = isSleepMode,
        sleepModeReason = sleepModeReason,
        wakeReadyVisualCue = wakeReadyVisualCue,
        onEnterSleepMode = { viewModel.enterSleepMode("Manual sleep mode enabled") },
        onExitSleepMode = { viewModel.exitSleepModeAndResumeListening() },
        onDismissWakeReadyCue = { viewModel.dismissWakeReadyVisualCue() },
        onOpenImportDialog = onOpenImportDialog,
        onOpenCouplerDialog = onOpenCouplerDialog,
        onToggleChatTimer = { id -> viewModel.toggleChatTimer(id) },
        onResetChatTimer = { id -> viewModel.resetChatTimer(id) },
        importProgressState = importProgressState,
        onCancelImport = { viewModel.cancelChatImport() },
        appTheme = appTheme,
        onSetAppTheme = { viewModel.setAppTheme(it) },
        onNavigateToHistory = { onNavigate(Screen.History) },
        onOpenControlSheet = onOpenControlSheet,
        onPowerExit = onPowerExit,
        networkState = networkState,
        onRefreshNetwork = { viewModel.refreshNetworkStatus() },
        webLinkHistory = webLinkHistory,
        onSubmitWebSearchOrUrl = { queryOrUrl ->
            val entry = viewModel.submitWebSearchOrUrl(queryOrUrl)
            if (entry != null) {
                viewModel.openExternalUrlWithTransientGuard(context, entry.url)
                com.example.util.InAppBrowserLauncher.openUrl(
                    context = context,
                    rawUrl = entry.url,
                    title = entry.titleOrQuery,
                    recordHistoryAndBridge = false
                )
            }
        },
        onOpenWebHistoryEntry = { entry ->
            viewModel.submitWebSearchOrUrl(entry.url)
            viewModel.openExternalUrlWithTransientGuard(context, entry.url)
            com.example.util.InAppBrowserLauncher.openUrl(
                context = context,
                rawUrl = entry.url,
                title = entry.titleOrQuery,
                chatTitle = entry.chatTitle,
                recordHistoryAndBridge = false
            )
        },
        onDeleteWebHistoryEntry = { id -> viewModel.deleteWebHistoryEntry(id) },
        onClearAllWebHistory = { viewModel.clearAllWebHistory() },
        voiceCommandHistory = voiceCommandHistory,
        onUseVoiceCommandTranscript = { voiceEntry ->
            Toast.makeText(
                context,
                "Loaded transcript: \"${voiceEntry.recognizedTranscript}\"",
                Toast.LENGTH_SHORT
            ).show()
        },
        onDeleteVoiceCommandEntry = { id -> viewModel.deleteVoiceCommandEntry(id) },
        onClearAllVoiceCommands = { viewModel.clearAllVoiceCommandHistory() },
        onClearCorruptedHistory = {
            val count = viewModel.clearCorruptedHistory()
            Toast.makeText(context, "History verified & repaired ($count entries cleaned).", Toast.LENGTH_SHORT).show()
        },
        onTextInputFocusChanged = { focused -> viewModel.onTextInputFocusChanged(focused) },
        userEmail = currentUserEmail,
        userDisplayName = currentUserDisplayName,
        cloudSyncStatus = cloudSyncStatus,
        isCloudSyncFlushing = isCloudSyncFlushing,
        onFlushToCloud = { viewModel.flushActiveChatToCloud(null) },
        activateTextInputEvent = activateTextInputEvent,
        onSyncNow = {
            viewModel.flushActiveChatToCloud(null)
        },
        onSignOut = {
            authViewModel.signOut(context) {
                viewModel.onAuthStateChanged(null)
                Toast.makeText(context, "Signed out of Google Account.", Toast.LENGTH_SHORT).show()
            }
        },
        sessionStatisticsState = sessionStatisticsState,
        onSelectStatisticsDateRange = { range ->
            sessionStatisticsViewModel?.selectDateRange(range)
        },
        onQuickShareCsv = onQuickShareCsv,
        favoriteChatIds = favoriteChatIds,
        onToggleFavoriteChat = { chatId ->
            val isNowFav = viewModel.toggleFavoriteChat(chatId)
            Toast.makeText(
                context,
                if (isNowFav) "Added to Favorite Wake Chats" else "Removed from Favorite Wake Chats",
                Toast.LENGTH_SHORT
            ).show()
        },
        pinnedChatIds = pinnedChatIds,
        onTogglePinChat = { chatId ->
            val isNowPinned = viewModel.togglePinnedChat(chatId)
            Toast.makeText(
                context,
                if (isNowPinned) "Pinned chat to top of list" else "Unpinned chat",
                Toast.LENGTH_SHORT
            ).show()
        },
        onOpenWakeFavoritesPicker = { viewModel.openWakeFavoritesPicker() },
        onCreateNewWakeTargetChat = onCreateNewWakeTargetChat,
        onOpenBackupExportDialog = onOpenBackupExportDialog,
        chatCategoryMap = chatCategoryMap,
        chatTagsMap = chatTagsMap,
        availableCategories = availableCategories,
        onOpenBufferBridgeDialog = onOpenBufferBridgeDialog,
        onOpenSyncCompanionRelay = onOpenBufferBridgeDialog,
        onOpenCloudBackupVault = { viewModel.openCloudBackupVault(authViewModel.currentUser.value) },
        onOpenTasksWindow = { viewModel.openTasksWindow() },
        onOpenRedditStudio = { viewModel.openRedditPostStudio() },
        onOpenRedditWatcher = { viewModel.openRedditWatchedPosts() },
        cleanMainScreenModeEnabled = cleanMainScreenModeEnabled,
        onToggleCleanMode = { viewModel.setCleanMainScreenModeEnabled(it) },
        onClearChatThread = { chatId -> viewModel.clearChatHistory(chatId) },
        externalSelectedCategoryFilter = selectedCategoryFilter,
        onSelectCategoryFilter = { category -> viewModel.setSelectedCategoryFilter(category) },
        offlineQuestQueueingEnabled = offlineQuestQueueingEnabled,
        pendingOfflineSyncCount = adventureStateForTopBar.pendingOfflineSyncCount,
        onToggleOfflineQuestQueueing = { viewModel.toggleOfflineQuestQueueingMode() },
        onNavigateToVoiceInteractionHistory = { onNavigate(Screen.VoiceInteractionHistory) },
        batteryOptimizationStatus = batteryOptimizationStatus,
        isBatteryOptimizationBannerVisible = isBatteryOptimizationBannerVisible,
        onOpenBatterySettings = { viewModel.openBatteryOptimizationSettings() },
        onShowBatteryDetailsDialog = { viewModel.triggerBatteryOptimizationAlert(showDialog = true) },
        onDismissBatteryBanner = { viewModel.dismissBatteryOptimizationBanner() },
        savedContacts = savedContacts,
        allMessages = allMessages,
        onLaunchSystemContactPicker = { contactPickerLauncher.launch(null) },
        onOpenOrInitiateContactChat = { profile ->
            viewModel.openContactProfileChat(profile) { chatId ->
                if (chatId > 0L) {
                    onNavigate(Screen.ChatDetail(chatId))
                }
            }
        },
        onAddManualContactChat = { name, wakeWord, pin ->
            viewModel.initiateOrOpenContactChat(
                displayName = name,
                customWakeWord = wakeWord,
                pinChat = pin
            ) { chatId ->
                if (chatId > 0L) {
                    onNavigate(Screen.ChatDetail(chatId))
                }
            }
        },
        onTogglePinContactChat = { profile ->
            val isNowPinned = viewModel.togglePinContactChat(profile)
            Toast.makeText(
                context,
                if (isNowPinned) "Pinned ${profile.displayName} chat" else "Unpinned ${profile.displayName} chat",
                Toast.LENGTH_SHORT
            ).show()
        },
        onDeleteContactProfile = { profile ->
            viewModel.removeContactChatProfile(profile)
        },
        searchQuery = homeSearchQuery,
        onSearchQueryChange = { query -> viewModel.setHomeSearchQuery(query) },
        deepSearchMatchedChatIds = deepSearchMatchedChatIds,
        deepSearchMessageSnippets = deepSearchMessageSnippets,
        searchHistory = searchHistory,
        onRecordSearchQuery = { query -> viewModel.recordSearchQueryToHistory(query) },
        onSelectSearchHistoryQuery = { query -> viewModel.selectSearchHistoryQuery(query) },
        onDeleteSearchHistoryQuery = { query -> viewModel.removeSearchHistoryQuery(query) },
        onClearSearchHistory = { viewModel.clearSearchHistory() },
        activeRemindersByChatId = remember(allReminders) {
            allReminders.filter { !it.isCompleted }.groupBy { it.chatId }
        },
        onAssignChatFolder = { chatId, folder ->
            viewModel.assignChatFolder(chatId, folder)
            Toast.makeText(context, "Moved chat to \"$folder\" folder", Toast.LENGTH_SHORT).show()
        },
        onSwitchProfile = { chatId, openNow ->
            viewModel.switchActiveChatProfile(chatId, openNow)
            if (openNow && chatId > 0L) {
                onNavigate(Screen.ChatDetail(chatId))
            }
        },
        geminiModelTier = viewModel.geminiModelTier.collectAsStateWithLifecycle().value,
        onSetGeminiModelTier = { tier ->
            viewModel.setGeminiModelTier(tier)
            Toast.makeText(
                context,
                "Model tier: ${tier.displayLabel} (${tier.modelName})",
                Toast.LENGTH_SHORT
            ).show()
        },
        geminiProcessingMode = viewModel.geminiProcessingMode.collectAsStateWithLifecycle().value,
        onSetGeminiProcessingMode = { mode ->
            viewModel.setGeminiProcessingMode(mode)
            Toast.makeText(
                context,
                "Gemini mode: ${mode.displayLabel}",
                Toast.LENGTH_SHORT
            ).show()
        },
        onVoiceToTextSearch = {
            onRequestAudioAction(
                PendingAudioAction.VoiceToText { query ->
                    viewModel.setHomeSearchQuery(query)
                }
            )
        },
        isVoiceToTextActive = isVoiceToTextInputActive,
        voiceToTextLiveTranscript = voiceToTextLiveTranscript,
        bufferMetrics = bufferMetrics,
        onFlushRamBuffer = {
            viewModel.flushRamAndTransientDiskBuffer()
            Toast.makeText(context, context.getString(R.string.turn_buffer_flushed_toast), Toast.LENGTH_SHORT).show()
        },
        isWakeRadarOpen = viewModel.isWakeRadarOpen.collectAsStateWithLifecycle().value,
        onToggleWakeRadar = { viewModel.toggleWakeRadar() },
        onCloseWakeRadar = { viewModel.setWakeRadarOpen(false) },
        isAnalyticsDrawerOpen = viewModel.isAnalyticsDrawerOpen.collectAsStateWithLifecycle().value,
        onToggleAnalyticsDrawer = { viewModel.toggleAnalyticsDrawer() },
        onCloseAnalyticsDrawer = { viewModel.setAnalyticsDrawerOpen(false) },
        voiceActivityState = voiceActivityState,
        onToggleActivityListening = { viewModel.toggleActivityListeningPauseResume() },
        onCancelPendingActivityConfirmation = { viewModel.cancelPendingDictionaryConfirmation() },
        onOpenVoiceDiagnostics = {
            viewModel.navigateToSettingsTab(com.example.ui.components.SettingsSectionTab.DIAGNOSTICS)
            onNavigate(Screen.Settings)
        },
        onLaunchArchiveImportPicker = {
            homeArchiveImportPickerLauncher.launch(
                arrayOf(
                    "application/zip",
                    "application/x-zip-compressed",
                    "application/json",
                    "text/plain",
                    "*/*"
                )
            )
        },
        onOpenAnalyticsDashboard = {
            onNavigate(Screen.AnalyticsDashboard)
        },
        onBargeInVoice = {
            viewModel.bargeInTtsAndRearmListening("home_bottom_dock_barge_in")
        },
        onExplicitStopVoice = {
            viewModel.explicitStopHandsFreeVoice("home_bottom_dock_explicit_stop")
        },
        onOpenImportExportHub = onOpenImportExportHub,
        miniAudioState = viewModel.miniAudioPlayerState.collectAsStateWithLifecycle().value,
        onToggleMiniAudioPlayPause = { viewModel.toggleMiniAudioPlayPause() },
        onStopAndDismissMiniAudio = { viewModel.stopAndDismissMiniAudio() },
        renderCategoryCollapsedEdgePill = false
    )

    val chatToDelete = chatPendingDelete
    if (chatToDelete != null) {
        AlertDialog(
            onDismissRequest = { chatPendingDelete = null },
            modifier = Modifier.testTag("confirm_delete_chat_dialog"),
            title = { Text("Delete Chat Log?") },
            text = {
                Text(
                    "Permanently delete chat log \"${chatToDelete.title}\"? All messages, custom wake words, and chat data stored locally will be removed."
                )
            },
            confirmButton = {
                androidx.compose.material3.TextButton(
                    onClick = {
                        chatPendingDelete = null
                        viewModel.deleteChat(chatToDelete.id)
                        Toast.makeText(
                            context,
                            "Deleted chat log \"${chatToDelete.title}\"",
                            Toast.LENGTH_SHORT
                        ).show()
                    },
                    modifier = Modifier.testTag("confirm_delete_chat_button")
                ) {
                    Text("Delete", color = androidx.compose.material3.MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(
                    onClick = { chatPendingDelete = null },
                    modifier = Modifier.testTag("cancel_delete_chat_button")
                ) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun MainVoiceInteractionHistorySection(
    viewModel: MainViewModel,
    onNavigate: (Screen) -> Unit
) {
    val voiceInteractionHistory by viewModel.voiceInteractionHistory.collectAsStateWithLifecycle()
    val batteryOptimizationStatus by viewModel.batteryOptimizationStatus.collectAsStateWithLifecycle()
    VoiceInteractionHistoryScreen(
        entries = voiceInteractionHistory,
        batteryOptimizationStatus = batteryOptimizationStatus,
        onBack = { onNavigate(Screen.Home) },
        onOpenChat = { targetChatId ->
            viewModel.guardChatNavigationOrTriggerEmptyState(
                targetChatId = targetChatId,
                matchedPhrase = "Voice History Open Chat"
            ) { validId ->
                onNavigate(Screen.Chat(validId))
            }
        },
        onSimulateWakeDetection = {
            viewModel.simulateWakeWordDetectionDiagnostic(
                navigateToChatOnMatch = false
            )
        },
        onClearHistory = {
            viewModel.clearVoiceInteractionHistory()
        },
        onRetriggerWakeEvent = { entry ->
            viewModel.retriggerWakeEventFromLog(entry)
        },
        onOpenBatterySettings = {
            viewModel.openBatteryOptimizationSettings()
        },
        onShowBatteryDetailsDialog = {
            viewModel.triggerBatteryOptimizationAlert(showDialog = true)
        },
        onDismissBatteryBanner = {
            viewModel.dismissBatteryOptimizationBanner()
        }
    )
}

@Composable
private fun MainDiagnosticLogSection(
    viewModel: MainViewModel,
    chats: List<ChatSession>,
    isSpeechRecognizerListening: Boolean,
    isListening: Boolean,
    hasWindowFocus: Boolean,
    isSleepMode: Boolean,
    isNavigatingViaVoiceCommand: Boolean,
    hasExclusiveAudioFocus: Boolean,
    isHandsFreeActive: Boolean,
    audioRmsDb: Float,
    statusMessage: String,
    lastHeardText: String,
    onNavigate: (Screen) -> Unit
) {
    val speechTraceHistory by viewModel.speechTraceHistory.collectAsStateWithLifecycle()
    val wakeWordLogs by viewModel.wakeWordLogs.collectAsStateWithLifecycle()
    val coordinatorMutexSnapshot by viewModel.coordinatorMutexSnapshot.collectAsStateWithLifecycle()
    DiagnosticLogScreen(
        speechTraceHistory = speechTraceHistory,
        wakeWordLogs = wakeWordLogs,
        mutexSnapshot = coordinatorMutexSnapshot,
        isSpeechRecognizerListening = isSpeechRecognizerListening,
        isWakeManagerListening = isListening,
        hasWindowFocus = hasWindowFocus,
        isSleepMode = isSleepMode,
        isNavigatingViaVoiceCommand = isNavigatingViaVoiceCommand,
        hasExclusiveAudioFocus = hasExclusiveAudioFocus,
        isHandsFreeActive = isHandsFreeActive,
        audioRmsDb = audioRmsDb,
        statusMessage = statusMessage,
        lastHeardText = lastHeardText,
        activeWakePhrase = chats.firstOrNull { it.isDefaultWakeChat }?.wakeWord ?: "Hey Gemini",
        onBack = { onNavigate(Screen.Home) },
        onToggleRecognizer = {
            viewModel.toggleDiagnosticSpeechRecognizer()
        },
        onSimulateWakeEvent = { phrase ->
            viewModel.simulateDiagnosticWakeWordEvent(wakePhrase = phrase)
        },
        onResetMutexLocks = {
            viewModel.resetDiagnosticAudioMutexLocks()
        },
        onClearLogs = {
            viewModel.clearDiagnosticTraceLogs()
        },
        onBuildDiagnosticReport = {
            viewModel.buildDiagnosticReportText()
        },
        onCopyDiagnosticReport = { ctx ->
            viewModel.copyDiagnosticReportToClipboard(ctx)
        },
        onOpenDiagnosticsSettings = {
            viewModel.navigateToSettingsTab(com.example.ui.components.SettingsSectionTab.DIAGNOSTICS)
            onNavigate(Screen.Settings)
        },
        onRetriggerVoiceCommand = { record ->
            viewModel.retriggerVoiceCommandFromHistory(record)
        }
    )
}

@Composable
private fun MainCloudBackupVaultSection(
    viewModel: MainViewModel,
    authViewModel: com.example.ui.auth.AuthViewModel = androidx.lifecycle.viewmodel.compose.viewModel(),
    chats: List<ChatSession>,
    onNavigate: (Screen) -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val cloudBackupChats by viewModel.cloudBackupChats.collectAsStateWithLifecycle()
    val cloudBackupMessages by viewModel.cloudBackupMessages.collectAsStateWithLifecycle()
    val vmEmail by authViewModel.googleAccountEmail.collectAsStateWithLifecycle()
    val vmName by authViewModel.googleAccountName.collectAsStateWithLifecycle()
    val mainVmEmail by viewModel.currentUserEmail.collectAsStateWithLifecycle()
    val mainVmName by viewModel.currentUserDisplayName.collectAsStateWithLifecycle()
    val currentUserEmail = vmEmail ?: mainVmEmail
    val currentUserDisplayName = vmName ?: mainVmName
    val cloudSyncStatus by viewModel.cloudSyncStatus.collectAsStateWithLifecycle()
    val isCloudOperationInProgress by viewModel.isCloudOperationInProgress.collectAsStateWithLifecycle()
    val cloudVaultStatusMessage by viewModel.cloudVaultStatusMessage.collectAsStateWithLifecycle()
    val restoredChatEvent by viewModel.restoredChatSnackbarEvent.collectAsStateWithLifecycle()

    val vmUser by authViewModel.currentUser.collectAsStateWithLifecycle()
    val mainVmUid by viewModel.currentUserUid.collectAsStateWithLifecycle()
    val effectiveSignedIn = vmUser != null ||
        !mainVmUid.isNullOrBlank() ||
        !currentUserEmail.isNullOrBlank() ||
        !currentUserDisplayName.isNullOrBlank()

    LaunchedEffect(vmUser?.uid) {
        viewModel.rehydrateAuthSessionNonDestructively(vmUser)
    }

    CloudBackupVaultScreen(
        cloudChats = cloudBackupChats,
        cloudMessages = cloudBackupMessages,
        localChats = chats,
        userEmail = currentUserEmail,
        userDisplayName = currentUserDisplayName,
        cloudSyncStatus = cloudSyncStatus,
        isCloudOperationInProgress = isCloudOperationInProgress,
        cloudVaultStatusMessage = cloudVaultStatusMessage,
        onBack = { onNavigate(viewModel.navigateBackFromCloudBackupVault()) },
        onSyncNow = {
            viewModel.triggerManualCloudSync()
            Toast.makeText(context, "Refreshing Cloud Backup Vault...", Toast.LENGTH_SHORT).show()
        },
        onSignOut = {
            authViewModel.signOut(context) {
                viewModel.onAuthStateChanged(null)
                Toast.makeText(context, "Signed out of Google Account.", Toast.LENGTH_SHORT).show()
            }
        },
        onRestoreToDevice = { cloudDoc ->
            viewModel.restoreChatFromCloud(cloudDoc)
        },
        onDeleteFromCloud = { cloudDoc ->
            viewModel.deleteChatFromCloud(cloudDoc)
        },
        onSelectWakeTargetChat = { cloudDoc ->
            viewModel.selectFirestoreChatAsWakeTarget(cloudDoc, multiSyncToCloud = true)
            Toast.makeText(
                context,
                "Multi-synced \"${cloudDoc.title}\" as wake-word target!",
                Toast.LENGTH_SHORT
            ).show()
        },
        restoredChatEvent = restoredChatEvent,
        onConsumeRestoredChatEvent = { viewModel.consumeRestoredChatSnackbarEvent() },
        onOpenRestoredChatInIdleMode = { restoredId ->
            viewModel.openRestoredChatInIdleComposerMode(restoredId)
        },
        isSignedIn = effectiveSignedIn,
        onReauthenticate = {
            authViewModel.signInWithCredentialManager(
                context = context,
                syncDriveToken = true,
                onSuccess = {
                    viewModel.rehydrateAuthSessionNonDestructively(authViewModel.currentUser.value)
                    viewModel.triggerManualCloudSync()
                },
                onError = { err ->
                    Toast.makeText(context, err, Toast.LENGTH_SHORT).show()
                }
            )
        }
    )
}

@Composable
private fun MainSystemGateDialogsSection(
    viewModel: MainViewModel,
    onLaunchRequiredPermissionsRequest: () -> Unit,
    onOpenCreateNewChatDialog: () -> Unit,
    onNavigate: (Screen) -> Unit
) {
    val isPermissionGateDialogVisible by viewModel.isPermissionGateDialogVisible.collectAsStateWithLifecycle()
    val missingPermissionsForDialog by viewModel.missingPermissionsForDialog.collectAsStateWithLifecycle()
    val batteryOptimizationStatus by viewModel.batteryOptimizationStatus.collectAsStateWithLifecycle()
    val isBatteryOptimizationDialogVisible by viewModel.isBatteryOptimizationDialogVisible.collectAsStateWithLifecycle()
    val showNoChatsFoundDialog by viewModel.showNoChatsFoundDialog.collectAsStateWithLifecycle()
    val noChatsFoundMessage by viewModel.noChatsFoundMessage.collectAsStateWithLifecycle()
    val pendingWakePhraseForNewChat by viewModel.pendingWakePhraseForNewChat.collectAsStateWithLifecycle()

    if (isPermissionGateDialogVisible) {
        com.example.ui.components.PermissionGateRequestDialog(
            missingPermissions = missingPermissionsForDialog,
            onGrantPermissions = {
                viewModel.dismissPermissionGateDialog()
                viewModel.consumeAudioPermissionRequest()
                viewModel.consumeNotificationPermissionRequest()
                onLaunchRequiredPermissionsRequest()
            },
            onDismiss = {
                viewModel.dismissPermissionGateDialog()
            }
        )
    }

    if (isBatteryOptimizationDialogVisible && batteryOptimizationStatus.isRestricted) {
        com.example.ui.components.BatteryOptimizationAlertDialog(
            status = batteryOptimizationStatus,
            onOpenBatterySettings = {
                viewModel.openBatteryOptimizationSettings()
            },
            onDismiss = {
                viewModel.dismissBatteryOptimizationDialog()
            }
        )
    }

    if (showNoChatsFoundDialog) {
        AlertDialog(
            onDismissRequest = { viewModel.dismissNoChatsFoundDialog() },
            modifier = Modifier.testTag("no_chats_found_wake_dialog"),
            title = { Text("No Chats Found") },
            text = {
                Text(
                    noChatsFoundMessage
                        ?: "Wake word detected, but no chat sessions exist yet. Create your first chat to start talking with Gemini."
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.dismissNoChatsFoundDialog()
                        onOpenCreateNewChatDialog()
                    },
                    modifier = Modifier.testTag("create_first_wake_chat_button")
                ) {
                    Text("Create New Chat")
                }
            },
            dismissButton = {
                androidx.compose.foundation.layout.Row(
                    horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)
                ) {
                    TextButton(
                        onClick = {
                            viewModel.createFirstChatFromEmptyWakeState(
                                title = "Gemini Chat",
                                wakePhrase = pendingWakePhraseForNewChat ?: "Hey Gemini"
                            ) { newChatId ->
                                onNavigate(Screen.Chat(newChatId))
                            }
                        },
                        modifier = Modifier.testTag("quick_default_wake_chat_button")
                    ) {
                        Text("Quick Default")
                    }
                    TextButton(
                        onClick = { viewModel.dismissNoChatsFoundDialog() },
                        modifier = Modifier.testTag("dismiss_no_chats_found_dialog_button")
                    ) {
                        Text("Dismiss")
                    }
                }
            }
        )
    }
}

@Composable
private fun MainWakeWordStudioSection(
    viewModel: MainViewModel,
    wakeWordViewModel: WakeWordViewModel,
    chats: List<ChatSession>,
    onNavigate: (Screen) -> Unit,
    onToggleListening: () -> Unit,
    onRequestRecordSnippet: (Long, Int) -> Unit
) {
    val allWakeWordSamples by viewModel.allWakeWordSamples.collectAsStateWithLifecycle()
    val isListening by viewModel.isPassiveEngineActivelyListening.collectAsStateWithLifecycle()
    val isSleepMode by viewModel.isSleepMode.collectAsStateWithLifecycle()
    val sleepModeReason by viewModel.sleepModeReason.collectAsStateWithLifecycle()
    val backgroundCueOnlyMode by viewModel.backgroundCueOnlyMode.collectAsStateWithLifecycle()
    val wakeReadyVisualCue by viewModel.wakeReadyVisualCue.collectAsStateWithLifecycle()
    val rawAudioRmsDb by viewModel.wakeWordManager.audioRmsDb.collectAsStateWithLifecycle()
    val speechRecognizerRmsDb by viewModel.speechRecognizerRmsDb.collectAsStateWithLifecycle()
    val audioRmsDb = maxOf(rawAudioRmsDb, speechRecognizerRmsDb)
    val statusMessage by viewModel.wakeWordManager.statusMessage.collectAsStateWithLifecycle()
    val wakeWordSensitivity by viewModel.wakeWordSensitivity.collectAsStateWithLifecycle()
    val activeRecordingSlot by viewModel.activeRecordingSlot.collectAsStateWithLifecycle()
    val recordingDurationMs by viewModel.snippetRecordingDurationMs.collectAsStateWithLifecycle()
    val currentlyPlayingPath by viewModel.currentlyPlayingSnippetPath.collectAsStateWithLifecycle()
    val isSnippetPaused by viewModel.isSnippetPaused.collectAsStateWithLifecycle()
    val configuredWakeWords by wakeWordViewModel.chatWakeWords.collectAsStateWithLifecycle()
    val pinnedTurnOptions by viewModel.pinnedTurnOptions.collectAsStateWithLifecycle()
    val context = androidx.compose.ui.platform.LocalContext.current

    WakeWordRecordingScreen(
        chats = chats,
        configuredWakeWords = configuredWakeWords,
        allSamples = allWakeWordSamples,
        isListening = isListening,
        isSleepMode = isSleepMode,
        sleepModeReason = sleepModeReason,
        backgroundCueOnlyMode = backgroundCueOnlyMode,
        wakeReadyVisualCue = wakeReadyVisualCue,
        audioRmsDb = audioRmsDb,
        statusMessage = statusMessage,
        wakeWordSensitivity = wakeWordSensitivity,
        activeRecordingSlot = activeRecordingSlot,
        recordingDurationMs = recordingDurationMs,
        currentlyPlayingPath = currentlyPlayingPath,
        isSnippetPaused = isSnippetPaused,
        getSamplesFlow = { chatId -> viewModel.getSamplesForChatFlow(chatId) },
        onBack = { onNavigate(viewModel.navigateBackFromWakeWordStudio()) },
        onToggleListening = onToggleListening,
        onEnterSleepMode = { viewModel.enterSleepMode("Manual sleep mode enabled") },
        onExitSleepMode = { viewModel.exitSleepModeAndResumeListening() },
        onToggleBackgroundCueOnlyMode = { viewModel.setBackgroundCueOnlyMode(it) },
        onDismissWakeReadyCue = { viewModel.dismissWakeReadyVisualCue() },
        onSetWakeWordSensitivity = { viewModel.setWakeWordSensitivity(it) },
        onSetWakeWordSensitivityLevel = { viewModel.setWakeWordSensitivityLevel(it) },
        onStartSnippetRecording = onRequestRecordSnippet,
        onStopSnippetRecording = { chatId, slotIndex ->
            viewModel.stopRecordingWakeSnippet(chatId, slotIndex)
        },
        onPlaySnippetPreview = { filePath -> viewModel.playSnippetPreview(filePath) },
        onPauseSnippetPreview = { viewModel.pauseSnippetPreview() },
        onResumeSnippetPreview = { viewModel.resumeSnippetPreview() },
        onDeleteSampleById = { chatId, sampleId, filePath ->
            viewModel.deleteWakeWordSampleById(chatId, sampleId, filePath)
        },
        onDeleteAllSamplesForChat = { chatId -> viewModel.deleteWakeWordSamples(chatId) },
        onSaveCustomWakeWordWithSamples = { phrase, chatId, sensitivity ->
            viewModel.saveCustomWakeWordWithSamples(phrase, chatId, sensitivity)
        },
        onSaveCustomWakeWordWithNewChat = { phrase, newChatTitle, sensitivity ->
            viewModel.addCustomWakeWordWithNewChat(
                phrase = phrase,
                newChatTitle = newChatTitle,
                sensitivity = sensitivity
            )
        },
        onSetIndividualWakeWordSensitivity = { id, sensitivity ->
            viewModel.setIndividualWakeWordSensitivity(id, sensitivity)
        },
        onReassignWakeWordToChat = { wakeWordId, targetChatId ->
            viewModel.reassignWakeWordToChat(wakeWordId, targetChatId)
        },
        onToggleWakeWordEnabled = { id, enabled -> wakeWordViewModel.toggleWakeWordEnabled(id, enabled) },
        onDeleteWakeWord = { id -> wakeWordViewModel.removeWakeWordById(id) },
        onTriggerWakeWordAndOpenChat = { wakeWord ->
            val targetId = wakeWord.effectiveTargetChatId?.takeIf { id -> chats.any { it.id == id && !it.isDeleted } }
                ?: chats.firstOrNull { !it.isDeleted && it.wakeWord.equals(wakeWord.phrase, ignoreCase = true) }?.id
                ?: chats.firstOrNull { !it.isDeleted && it.isDefaultWakeChat }?.id
                ?: chats.firstOrNull { !it.isDeleted }?.id
                ?: 0L
            if (targetId > 0L) {
                viewModel.selectChat(targetId)
                onNavigate(Screen.Chat(targetId))
                viewModel.wakeWordManager.onKeywordHit(
                    keyword = wakeWord.phrase,
                    initialQuery = "",
                    targetChatIdOverride = targetId
                )
            } else {
                viewModel.triggerNoChatsFoundEmptyState(
                    matchedPhrase = wakeWord.phrase.ifBlank { "Hey Gemini" },
                    source = "wake_word_studio"
                )
            }
        },
        onOpenChat = { chatId ->
            viewModel.selectChat(chatId)
            onNavigate(Screen.Chat(chatId))
        },
        pinnedTurnOptions = pinnedTurnOptions,
        onExecuteThreeWordRoute = { route ->
            viewModel.executeThreeWordVoiceRoute(route) { url ->
                viewModel.recordIncomingExternalLink(url)
            }
        },
        onOpenDeepLinkUri = { uriString ->
            val target = com.example.navigation.GemiDeepLinkRouter.parseAndSanitize(android.net.Uri.parse(uriString))
            target?.let {
                viewModel.executeGemiDeepLinkTarget(it) { url ->
                    viewModel.recordIncomingExternalLink(url)
                }
            }
        }
    )
}

@Suppress("DEPRECATION")
@Composable
private fun MainSettingsSection(
    viewModel: MainViewModel,
    authViewModel: com.example.ui.auth.AuthViewModel = androidx.lifecycle.viewmodel.compose.viewModel(),
    wakeWordViewModel: WakeWordViewModel,
    chats: List<ChatSession>,
    sessionStatisticsState: com.example.ui.SessionStatisticsUiState?,
    onNavigate: (Screen) -> Unit,
    onToggleListening: () -> Unit,
    onCreateNewWakeTargetChat: (String, String) -> Unit,
    isAutoSpeakEnabled: Boolean,
    assistantVoiceVolume: Float,
    onSaveBackupToDevice: (com.example.util.BackupExportFormat) -> Unit,
    onShareBackupFile: (com.example.util.BackupExportFormat) -> Unit,
    onRequestRecordSnippet: (Long, Int) -> Unit = { _, _ -> },
    onRequestLocationPermissions: () -> Unit = {},
    onResetPermissions: () -> Unit = {},
    onReplayVoiceGestureTutorial: () -> Unit = {},
    onAfterFactoryResetSettings: () -> Unit = {}
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var cacheActionPendingClear by remember { mutableStateOf<String?>(null) }
    val settingsDriveSignInLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val task = com.google.android.gms.auth.api.signin.GoogleSignIn.getSignedInAccountFromIntent(result.data)
        authViewModel.handleGoogleSignInResult(
            context = context,
            completedTask = task,
            onSuccess = {
                Toast.makeText(context, "Google Drive scope authorized!", Toast.LENGTH_SHORT).show()
            },
            onError = { err ->
                Toast.makeText(context, err.localizedMessage ?: "Google Sign-In failed.", Toast.LENGTH_SHORT).show()
            }
        )
    }
    val settingsConsentSenderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { _ ->
        authViewModel.syncDriveFileAccessToken(context) { token ->
            if (!token.isNullOrBlank()) {
                Toast.makeText(context, "Google Drive & Docs connected for Gemini Tools!", Toast.LENGTH_SHORT).show()
            }
        }
    }
    val configuredWakeWords by wakeWordViewModel.chatWakeWords.collectAsStateWithLifecycle()
    val wakeWordSensitivity by viewModel.wakeWordSensitivity.collectAsStateWithLifecycle()
    val isListening by viewModel.isPassiveEngineActivelyListening.collectAsStateWithLifecycle()
    val isHandsFreeActive by viewModel.isHandsFreeActive.collectAsStateWithLifecycle()
    val isSleepMode by viewModel.isSleepMode.collectAsStateWithLifecycle()
    val sleepModeReason by viewModel.sleepModeReason.collectAsStateWithLifecycle()
    val rawAudioRmsDb by viewModel.wakeWordManager.audioRmsDb.collectAsStateWithLifecycle()
    val speechRecognizerRmsDb by viewModel.speechRecognizerRmsDb.collectAsStateWithLifecycle()
    val audioRmsDb = maxOf(rawAudioRmsDb, speechRecognizerRmsDb)
    val statusMessage by viewModel.wakeWordManager.statusMessage.collectAsStateWithLifecycle()
    val lastHeardText by viewModel.wakeWordManager.lastHeardText.collectAsStateWithLifecycle()
    val dictateTrigger by viewModel.dictateTrigger.collectAsStateWithLifecycle()
    val sendTrigger by viewModel.sendTrigger.collectAsStateWithLifecycle()
    val heartbeatTrigger by viewModel.heartbeatTrigger.collectAsStateWithLifecycle()
    val relayServerState by viewModel.relayServerState.collectAsStateWithLifecycle()
    val lastHygieneResetMessage by viewModel.lastHygieneResetMessage.collectAsStateWithLifecycle()
    val favoriteChatIds by viewModel.favoriteChatIds.collectAsStateWithLifecycle()
    val contextualRoutingEnabled by viewModel.contextualRoutingEnabled.collectAsStateWithLifecycle()
    val promptFavoritesOnWake by viewModel.promptFavoritesOnWake.collectAsStateWithLifecycle()
    val allWakeWordSamples by viewModel.allWakeWordSamples.collectAsStateWithLifecycle()
    val activeRecordingSlot by viewModel.activeRecordingSlot.collectAsStateWithLifecycle()
    val recordingDurationMs by viewModel.snippetRecordingDurationMs.collectAsStateWithLifecycle()
    val currentlyPlayingPath by viewModel.currentlyPlayingSnippetPath.collectAsStateWithLifecycle()
    val voiceEngineMode by viewModel.voiceEngineMode.collectAsStateWithLifecycle()
    val masterVolume by viewModel.masterVolume.collectAsStateWithLifecycle()
    val autoStopLimitSec by viewModel.autoStopLimitSec.collectAsStateWithLifecycle()
    val defaultPersistenceEnabled by viewModel.defaultPersistenceEnabled.collectAsStateWithLifecycle()
    val preserveCacheAcrossSessions by viewModel.preserveCacheAcrossSessions.collectAsStateWithLifecycle()
    val bufferMetrics by viewModel.bufferMetrics.collectAsStateWithLifecycle()
    val lowPowerModeEnabled by viewModel.lowPowerModeEnabled.collectAsStateWithLifecycle()
    val batteryDrainEstimate by viewModel.batteryDrainEstimate.collectAsStateWithLifecycle()
    val offlineQuestQueueingEnabled by viewModel.offlineQuestQueueingEnabled.collectAsStateWithLifecycle()
    val adventureState by viewModel.adventureState.collectAsStateWithLifecycle()
    val savedCustomWakeWordPhrase by viewModel.customWakeWordPhrase.collectAsStateWithLifecycle()
    val screenOffBatterySaverEnabled by viewModel.screenOffBatterySaverEnabled.collectAsStateWithLifecycle()
    val activeWakeWordPollingIntervalMs by viewModel.activeWakeWordPollingIntervalMs.collectAsStateWithLifecycle()
    val cloudBackupChats by viewModel.cloudBackupChats.collectAsStateWithLifecycle()
    val defaultWakeRoutingMode by viewModel.defaultWakeRoutingMode.collectAsStateWithLifecycle()
    val designatedWakeFavoriteChatId by viewModel.designatedWakeFavoriteChatId.collectAsStateWithLifecycle()
    val locationPermissionState by viewModel.locationPermissionState.collectAsStateWithLifecycle()
    val isTrainingCustomWakeTemplate by viewModel.isTrainingCustomWakeTemplate.collectAsStateWithLifecycle()
    val customWakeTemplateStatusMessage by viewModel.customWakeTemplateStatusMessage.collectAsStateWithLifecycle()
    val workspaceAccessToken by GoogleAuthManager.workspaceAccessToken.collectAsStateWithLifecycle()
    val requestedSettingsTab by viewModel.requestedSettingsTab.collectAsStateWithLifecycle()
    val settingsScope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        viewModel.refreshBatteryDrainEstimate()
    }

    SettingsScreen(
        chats = chats,
        configuredWakeWords = configuredWakeWords,
        wakeWordSensitivity = wakeWordSensitivity,
        isListening = isListening,
        isHandsFreeActive = isHandsFreeActive,
        isSleepMode = isSleepMode,
        sleepModeReason = sleepModeReason,
        audioRmsDb = audioRmsDb,
        statusMessage = statusMessage,
        lastHeardText = lastHeardText,
        dictateTrigger = dictateTrigger,
        sendTrigger = sendTrigger,
        heartbeatTrigger = heartbeatTrigger,
        onBack = { onNavigate(viewModel.navigateBackFromSettings()) },
        onSetWakeWordSensitivity = { viewModel.setWakeWordSensitivity(it) },
        onSetWakeWordSensitivityLevel = { viewModel.setWakeWordSensitivityLevel(it) },
        onToggleListening = onToggleListening,
        onToggleHandsFree = { viewModel.toggleHandsFreeVoice(it) },
        onExitSleepMode = { viewModel.exitSleepModeAndResumeListening() },
        onAddCustomWakeWord = { chatId, phrase, sensitivity ->
            viewModel.addCustomWakeWord(chatId = chatId, phrase = phrase, sensitivity = sensitivity)
        },
        onAddCustomWakeWordWithAction = { chatId, phrase, sensitivity, actionType, newChatTitle, starterPrompt ->
            viewModel.addCustomWakeWord(
                chatId = chatId,
                phrase = phrase,
                sensitivity = sensitivity,
                actionType = actionType,
                newChatTitle = newChatTitle,
                starterPrompt = starterPrompt
            )
        },
        onAddCustomWakeWordWithNewChat = { phrase, newChatTitle, sensitivity ->
            viewModel.addCustomWakeWordWithNewChat(
                phrase = phrase,
                newChatTitle = newChatTitle,
                sensitivity = sensitivity
            )
        },
        onUpdateWakeWordPhrase = { id, newPhrase ->
            viewModel.updateConfiguredWakeWordPhrase(id, newPhrase)
        },
        onUpdateWakeWordActionAndPrompt = { wakeWordId, phrase, actionType, newChatTitle, starterPrompt ->
            viewModel.updateWakeWordActionAndPrompt(
                wakeWordId = wakeWordId,
                phrase = phrase,
                actionType = actionType,
                newChatTitle = newChatTitle,
                starterPrompt = starterPrompt
            )
        },
        onToggleWakeWordEnabled = { id, enabled ->
            viewModel.toggleConfiguredWakeWord(id, enabled)
        },
        onDeleteWakeWord = { id ->
            viewModel.deleteConfiguredWakeWord(id)
        },
        onSetIndividualWakeWordSensitivity = { id, sensitivity ->
            viewModel.setIndividualWakeWordSensitivity(id, sensitivity)
        },
        onReassignWakeWordToChat = { wakeWordId, targetChatId ->
            viewModel.reassignWakeWordToChat(wakeWordId, targetChatId)
        },
        onUpdateChatSessionWakeWord = { chatSession, newWakeWord ->
            viewModel.saveChat(chatSession.copy(wakeWord = newWakeWord.trim()))
        },
        onUpdateDictateTrigger = { viewModel.setDictateTrigger(it) },
        onUpdateSendTrigger = { viewModel.setSendTrigger(it) },
        onUpdateHeartbeatTrigger = { viewModel.setHeartbeatTrigger(it) },
        onResetTriggersToDefaults = { viewModel.resetTriggersToDefaults() },
        onOpenWakeWordStudio = { onNavigate(Screen.WakeWordStudio) },
        onOpenWakeWordSettings = { onNavigate(Screen.WakeWordSettings) },
        onOpenVoiceBookmarks = { onNavigate(Screen.VoiceBookmarksSettings) },
        voiceBookmarkCount = viewModel.voiceBookmarkTriggers.collectAsStateWithLifecycle().value.count { it.isEnabled && !it.isOrphaned },
        onOpenNeuralVoicesSettings = { onNavigate(Screen.NeuralVoicesSettings) },
        onOpenCustomDictationSettings = { onNavigate(Screen.CustomDictationSettings) },
        onOpenHapticManager = { onNavigate(Screen.HapticManager) },
        onOpenAdaptiveHapticCalibration = { onNavigate(Screen.AdaptiveHapticCalibration) },
        onOpenAnalyticsDashboard = { onNavigate(Screen.AnalyticsDashboard) },
        onTriggerCloudSyncNow = { viewModel.triggerManualCloudSync() },
        onRetriggerVoiceCommand = { record -> viewModel.retriggerVoiceCommandFromHistory(record) },
        onOpenDiagnosticLog = { onNavigate(Screen.DiagnosticLog) },
        onOpenChat = { chatId ->
            viewModel.selectChat(chatId)
            onNavigate(Screen.Chat(chatId))
        },
        onSetDefaultWakeChat = { chatId -> viewModel.setDefaultWakeChat(chatId) },
        onCreateNewWakeTargetChat = onCreateNewWakeTargetChat,
        sessionStatisticsState = sessionStatisticsState,
        onSaveBackupToDevice = onSaveBackupToDevice,
        onShareBackupFile = onShareBackupFile,
        relayServerState = relayServerState,
        onToggleRelayServer = { enabled -> viewModel.toggleRelayServer(enabled) },
        onRotateRelaySessionToken = {
            val newToken = viewModel.rotateRelaySessionToken()
            Toast.makeText(context, "Session token rotated: ${newToken.take(8)}…", Toast.LENGTH_SHORT).show()
        },
        onCopyRelaySessionToken = { token ->
            com.example.util.ClipboardHelper.copyPlainText(
                context = context,
                label = "Gemini Wake Relay Session Token",
                text = token,
                toastMessage = "Relay session token copied to clipboard!"
            )
        },
        onForceResetAndClearHygiene = {
            cacheActionPendingClear = "system_hygiene"
        },
        lastHygieneResetMessage = lastHygieneResetMessage,
        favoriteChatIds = favoriteChatIds,
        onToggleFavoriteChat = { chatId -> viewModel.toggleFavoriteChat(chatId) },
        contextualRoutingEnabled = contextualRoutingEnabled,
        onToggleContextualRouting = { enabled -> viewModel.setContextualRoutingEnabled(enabled) },
        promptFavoritesOnWake = promptFavoritesOnWake,
        onTogglePromptFavoritesOnWake = { enabled -> viewModel.setPromptFavoritesOnWake(enabled) },
        allSamples = allWakeWordSamples,
        activeRecordingSlot = activeRecordingSlot,
        recordingDurationMs = recordingDurationMs,
        currentlyPlayingPath = currentlyPlayingPath,
        onStartSnippetRecording = onRequestRecordSnippet,
        onStopSnippetRecording = { chatId, slotIndex ->
            viewModel.stopRecordingWakeSnippet(chatId, slotIndex)
        },
        onPlaySnippetPreview = { filePath -> viewModel.playSnippetPreview(filePath) },
        onStopSnippetPreview = { viewModel.stopSnippetPreview() },
        onDeleteSampleById = { chatId, sampleId, filePath ->
            viewModel.deleteWakeWordSampleById(chatId, sampleId, filePath)
        },
        voiceEngineMode = voiceEngineMode,
        onSetVoiceEngineMode = { viewModel.setVoiceEngineMode(it) },
        masterVolume = masterVolume,
        onSetMasterVolume = { viewModel.setMasterVolume(it) },
        assistantVoiceEnabled = isAutoSpeakEnabled,
        onToggleAssistantVoice = { viewModel.setAssistantVoiceEnabled(it) },
        assistantVoiceVolume = assistantVoiceVolume,
        onSetAssistantVoiceVolume = { viewModel.setAssistantVoiceVolume(it) },
        autoStopLimitSec = autoStopLimitSec,
        onSetAutoStopLimit = { viewModel.setAutoStopLimit(it) },
        defaultPersistenceEnabled = defaultPersistenceEnabled,
        onToggleDefaultPersistence = { viewModel.setDefaultPersistenceEnabled(it) },
        preserveCacheAcrossSessions = preserveCacheAcrossSessions,
        onTogglePreserveCacheAcrossSessions = { viewModel.setPreserveCacheAcrossSessions(it) },
        bufferMetrics = bufferMetrics,
        userTurnBufferLimit = bufferMetrics.userTurnBufferLimit,
        onSetUserTurnBufferLimit = { limit -> viewModel.setUserTurnBufferLimit(limit) },
        maxBufferTurns = bufferMetrics.maxBufferTurns,
        onSetMaxBufferTurns = { limit -> viewModel.setMaxBufferTurns(limit) },
        onClearActiveInMemoryBuffer = {
            cacheActionPendingClear = "ram_window"
        },
        onFlushRamAndDiskBuffer = {
            viewModel.flushRamAndTransientDiskBuffer()
            Toast.makeText(
                context,
                context.getString(R.string.turn_buffer_flushed_toast),
                Toast.LENGTH_SHORT
            ).show()
        },
        onPurgeStagedDiskCache = {
            cacheActionPendingClear = "ephemeral_disk"
        },
        onCreateGeneralLogFile = {
            viewModel.createAndCopyGeneralLogFileToClipboard(context)
        },
        lowPowerModeEnabled = lowPowerModeEnabled,
        onToggleLowPowerMode = { enabled ->
            viewModel.setLowPowerModeEnabled(enabled)
        },
        batteryDrainEstimate = batteryDrainEstimate,
        offlineQuestQueueingEnabled = offlineQuestQueueingEnabled,
        onToggleOfflineQuestQueueing = { enabled ->
            viewModel.setOfflineQuestQueueingEnabled(enabled, triggerHaptic = true)
        },
        pendingOfflineSyncCount = adventureState.pendingOfflineSyncCount,
        savedCustomWakeWordPhrase = savedCustomWakeWordPhrase,
        onSaveCustomWakeWordToPrefs = { phrase ->
            viewModel.saveCustomWakeWordToPrefs(phrase)
        },
        onResetCustomWakeWordInPrefs = {
            viewModel.resetCustomWakeWordInPrefs()
        },
        onSimulateWakeWordDiagnostic = { phrase ->
            viewModel.simulateWakeWordDetectionDiagnostic(wakePhraseOverride = phrase)
        },
        screenOffBatterySaverEnabled = screenOffBatterySaverEnabled,
        onToggleScreenOffBatterySaver = { enabled ->
            viewModel.setScreenOffBatterySaverEnabled(enabled)
        },
        activeWakeWordPollingIntervalMs = activeWakeWordPollingIntervalMs,
        cloudBackupChats = cloudBackupChats,
        onSelectFirestoreWakeChat = { cloudDoc ->
            viewModel.selectFirestoreChatAsWakeTarget(cloudDoc, multiSyncToCloud = true)
            Toast.makeText(
                context,
                "Multi-synced \"${cloudDoc.title}\" as wake-word target!",
                Toast.LENGTH_SHORT
            ).show()
        },
        predefinedWakeWords = viewModel.predefinedWakeWords,
        onSelectPredefinedWakeWord = { phrase ->
            viewModel.selectPredefinedWakeWord(phrase)
            Toast.makeText(context, "Wake word set to \"$phrase\"", Toast.LENGTH_SHORT).show()
        },
        isTrainingCustomWakeTemplate = isTrainingCustomWakeTemplate,
        customWakeTemplateStatusMessage = customWakeTemplateStatusMessage,
        onTrainCustomWakeWordTemplate = { phrase ->
            viewModel.trainCustomWakeWordTemplate(phrase)
        },
        defaultWakeRoutingMode = defaultWakeRoutingMode,
        onSetDefaultWakeRoutingMode = { mode ->
            viewModel.setDefaultWakeRoutingMode(mode)
        },
        designatedWakeFavoriteChatId = designatedWakeFavoriteChatId,
        onSetDesignatedWakeFavoriteChatId = { chatId ->
            viewModel.setDesignatedWakeFavoriteChatId(chatId)
        },
        locationPermissionState = locationPermissionState,
        onRequestLocationPermissions = onRequestLocationPermissions,
        isWorkspaceConnected = !workspaceAccessToken.isNullOrBlank(),
        onConnectGoogleWorkspace = {
            settingsScope.launch {
                val res = GoogleAuthManager.requestWorkspaceReadWriteAuthorization(context)
                if (res != null && !res.accessToken.isNullOrBlank() && !res.hasResolution()) {
                    Toast.makeText(context, "Google Drive & Docs connected for Gemini Tools!", Toast.LENGTH_SHORT).show()
                } else if (res?.hasResolution() == true && res.pendingIntent != null) {
                    val resolutionPendingIntent = res.pendingIntent
                    if (resolutionPendingIntent != null) {
                        runCatching {
                            settingsConsentSenderLauncher.launch(
                                androidx.activity.result.IntentSenderRequest.Builder(resolutionPendingIntent.intentSender).build()
                            )
                        }.onFailure {
                            Toast.makeText(context, "Google Workspace OAuth authorization requested.", Toast.LENGTH_SHORT).show()
                        }
                    }
                } else {
                    runCatching {
                        settingsDriveSignInLauncher.launch(
                            authViewModel.getGoogleSignInClient(context).signInIntent
                        )
                    }.onFailure {
                        Toast.makeText(context, "Google Workspace OAuth authorization requested.", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        },
        geminiModelTier = viewModel.geminiModelTier.collectAsStateWithLifecycle().value,
        onSetGeminiModelTier = { tier ->
            viewModel.setGeminiModelTier(tier)
            Toast.makeText(
                context,
                "Model tier: ${tier.displayLabel} (${tier.modelName})",
                Toast.LENGTH_SHORT
            ).show()
        },
        geminiProcessingMode = viewModel.geminiProcessingMode.collectAsStateWithLifecycle().value,
        onSetGeminiProcessingMode = { mode ->
            viewModel.setGeminiProcessingMode(mode)
            Toast.makeText(
                context,
                "Gemini mode: ${mode.displayLabel}",
                Toast.LENGTH_SHORT
            ).show()
        },
        voiceInteractionEntries = viewModel.voiceInteractionHistory.collectAsStateWithLifecycle().value,
        wakeWordLogs = viewModel.wakeWordLogs.collectAsStateWithLifecycle().value,
        onClearVoiceHistory = {
            viewModel.clearVoiceInteractionHistory()
        },
        initialTab = requestedSettingsTab,
        onSelectedTabChanged = { updatedTab ->
            viewModel.setRequestedSettingsTab(updatedTab)
        },
        appTheme = viewModel.appTheme.collectAsStateWithLifecycle().value,
        onSetAppTheme = { theme -> viewModel.setAppTheme(theme) },
        colorPalette = viewModel.appColorPalette.collectAsStateWithLifecycle().value,
        onSetColorPalette = { palette -> viewModel.setAppColorPalette(palette) },
        voiceActivityState = viewModel.voiceActivityState.collectAsStateWithLifecycle().value,
        onToggleActivityListening = { viewModel.toggleActivityListeningPauseResume() },
        onCancelPendingActivityConfirmation = { viewModel.cancelPendingDictionaryConfirmation() },
        keywordDictionaryRules = viewModel.keywordDictionaryRules.collectAsStateWithLifecycle().value,
        keywordDictionaryLogs = viewModel.keywordDictionaryLogs.collectAsStateWithLifecycle().value,
        keywordDictionaryStats = viewModel.keywordDictionaryStats.collectAsStateWithLifecycle().value,
        onUpsertKeywordRule = { rule -> viewModel.upsertKeywordDictionaryRule(rule) },
        onDeleteKeywordRule = { ruleId -> viewModel.deleteKeywordDictionaryRule(ruleId) },
        onToggleKeywordRuleEnabled = { ruleId, enabled -> viewModel.toggleKeywordDictionaryRuleEnabled(ruleId, enabled) },
        onInstallKeywordPresets = { viewModel.installDefaultKeywordDictionaryPresets() },
        onEvaluateKeywordDryRun = { spoken -> viewModel.evaluateKeywordDictionaryDryRun(spoken) },
        onClearKeywordLogs = { viewModel.clearKeywordDictionaryLogs() },
        onSaveCustomWakeWordAssociation = { phrase, targetChatId ->
            viewModel.saveCustomWakeWordAssociation(phrase, targetChatId)
        },
        notifyActiveChatReplies = viewModel.notifyActiveChatReplies.collectAsStateWithLifecycle().value,
        onToggleNotifyActiveChatReplies = { enabled ->
            viewModel.setNotifyActiveChatReplies(enabled)
        },
        permissionsResetCount = viewModel.permissionsResetCount.collectAsStateWithLifecycle().value,
        onResetPermissions = onResetPermissions,
        onRetriggerWakeEvent = { entry ->
            viewModel.retriggerWakeEventFromLog(entry)
        },
        onReplayVoiceGestureTutorial = onReplayVoiceGestureTutorial,
        wakeSensitivityConfig = viewModel.wakeSensitivityConfig.collectAsStateWithLifecycle().value,
        onToggleAiAutoSensitivity = { enabled -> viewModel.setAiAutoSensitivityEnabled(enabled) },
        onSensitivitySliderChanged = { value -> viewModel.onSensitivitySliderChanged(value) },
        onResetAiSensitivityBias = { viewModel.resetAiSensitivityBias() },
        onRunAiSensitivityCalibrationNow = { viewModel.runAiSensitivityCalibrationNow() },
        onFactoryResetSettings = {
            com.example.util.AppSettingsManager.resetSettingsToDefaultsPreservingChatsAndPins(context)
        },
        onAfterFactoryResetSettings = onAfterFactoryResetSettings
    )

    val actionType = cacheActionPendingClear
    if (actionType != null) {
        val dialogTitle = when (actionType) {
            "ram_window" -> "Clear Active RAM Window?"
            "ephemeral_disk" -> "Purge Ephemeral Disk Cache?"
            else -> "Run System Hygiene Reset?"
        }
        val dialogMessage = when (actionType) {
            "ram_window" -> "Clear active in-memory RAM window (reset hot messages count to 0)? Your persistent Room database chat logs will be kept."
            "ephemeral_disk" -> "Purge ephemeral disk cache and flush active audio turn buffers? Your permanent chat logs and Room database records will be kept safe."
            else -> "Run System Hygiene forceResetAndClear? This stops relay sockets, clears audio buffers, and flushes ephemeral cache files without wiping Room database tables."
        }
        AlertDialog(
            onDismissRequest = { cacheActionPendingClear = null },
            modifier = Modifier.testTag("confirm_clear_cache_dialog"),
            title = { Text(dialogTitle) },
            text = { Text(dialogMessage) },
            confirmButton = {
                androidx.compose.material3.TextButton(
                    onClick = {
                        cacheActionPendingClear = null
                        when (actionType) {
                            "ram_window" -> {
                                viewModel.clearActiveInMemoryBuffer()
                                Toast.makeText(
                                    context,
                                    "Cleared active in-memory RAM window (hot messages reset to 0).",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                            "ephemeral_disk" -> {
                                val report = viewModel.forceResetAndClear()
                                Toast.makeText(
                                    context,
                                    report.summaryMessage,
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                            else -> {
                                val report = viewModel.forceResetAndClearSystemHygiene()
                                Toast.makeText(
                                    context,
                                    report.summaryMessage,
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                    },
                    modifier = Modifier.testTag("confirm_clear_cache_button")
                ) {
                    Text("Confirm", color = androidx.compose.material3.MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(
                    onClick = { cacheActionPendingClear = null },
                    modifier = Modifier.testTag("cancel_clear_cache_button")
                ) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun MainWakeWordSettingsSection(
    viewModel: MainViewModel,
    wakeWordViewModel: WakeWordViewModel,
    chats: List<ChatSession>,
    onNavigate: (Screen) -> Unit,
    onToggleListening: () -> Unit,
    onCreateNewWakeTargetChat: (String, String) -> Unit,
    onRequestRecordSnippet: (Long, Int) -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val configuredWakeWords by wakeWordViewModel.chatWakeWords.collectAsStateWithLifecycle()
    val wakeWordSensitivity by viewModel.wakeWordSensitivity.collectAsStateWithLifecycle()
    val isListening by viewModel.isPassiveEngineActivelyListening.collectAsStateWithLifecycle()
    val isHandsFreeActive by viewModel.isHandsFreeActive.collectAsStateWithLifecycle()
    val isSleepMode by viewModel.isSleepMode.collectAsStateWithLifecycle()
    val sleepModeReason by viewModel.sleepModeReason.collectAsStateWithLifecycle()
    val rawAudioRmsDb by viewModel.wakeWordManager.audioRmsDb.collectAsStateWithLifecycle()
    val speechRecognizerRmsDb by viewModel.speechRecognizerRmsDb.collectAsStateWithLifecycle()
    val audioRmsDb = maxOf(rawAudioRmsDb, speechRecognizerRmsDb)
    val statusMessage by viewModel.wakeWordManager.statusMessage.collectAsStateWithLifecycle()
    val lastHeardText by viewModel.wakeWordManager.lastHeardText.collectAsStateWithLifecycle()
    val dictateTrigger by viewModel.dictateTrigger.collectAsStateWithLifecycle()
    val sendTrigger by viewModel.sendTrigger.collectAsStateWithLifecycle()
    val heartbeatTrigger by viewModel.heartbeatTrigger.collectAsStateWithLifecycle()
    val favoriteChatIds by viewModel.favoriteChatIds.collectAsStateWithLifecycle()
    val contextualRoutingEnabled by viewModel.contextualRoutingEnabled.collectAsStateWithLifecycle()
    val promptFavoritesOnWake by viewModel.promptFavoritesOnWake.collectAsStateWithLifecycle()
    val allWakeWordSamples by viewModel.allWakeWordSamples.collectAsStateWithLifecycle()
    val activeRecordingSlot by viewModel.activeRecordingSlot.collectAsStateWithLifecycle()
    val recordingDurationMs by viewModel.snippetRecordingDurationMs.collectAsStateWithLifecycle()
    val currentlyPlayingPath by viewModel.currentlyPlayingSnippetPath.collectAsStateWithLifecycle()
    val lowPowerModeEnabled by viewModel.lowPowerModeEnabled.collectAsStateWithLifecycle()
    val offlineQuestQueueingEnabled by viewModel.offlineQuestQueueingEnabled.collectAsStateWithLifecycle()
    val adventureState by viewModel.adventureState.collectAsStateWithLifecycle()
    val savedCustomWakeWordPhrase by viewModel.customWakeWordPhrase.collectAsStateWithLifecycle()
    val screenOffBatterySaverEnabled by viewModel.screenOffBatterySaverEnabled.collectAsStateWithLifecycle()
    val activeWakeWordPollingIntervalMs by viewModel.activeWakeWordPollingIntervalMs.collectAsStateWithLifecycle()
    val cloudBackupChats by viewModel.cloudBackupChats.collectAsStateWithLifecycle()
    val defaultWakeRoutingMode by viewModel.defaultWakeRoutingMode.collectAsStateWithLifecycle()
    val designatedWakeFavoriteChatId by viewModel.designatedWakeFavoriteChatId.collectAsStateWithLifecycle()
    val isTrainingCustomWakeTemplate by viewModel.isTrainingCustomWakeTemplate.collectAsStateWithLifecycle()
    val customWakeTemplateStatusMessage by viewModel.customWakeTemplateStatusMessage.collectAsStateWithLifecycle()

    WakeWordSettingsScreen(
        chats = chats,
        configuredWakeWords = configuredWakeWords,
        wakeWordSensitivity = wakeWordSensitivity,
        isListening = isListening,
        isHandsFreeActive = isHandsFreeActive,
        isSleepMode = isSleepMode,
        sleepModeReason = sleepModeReason,
        audioRmsDb = audioRmsDb,
        statusMessage = statusMessage,
        lastHeardText = lastHeardText,
        dictateTrigger = dictateTrigger,
        sendTrigger = sendTrigger,
        heartbeatTrigger = heartbeatTrigger,
        onBack = { onNavigate(viewModel.navigateBackFromWakeWordSettings()) },
        onSetWakeWordSensitivity = { viewModel.setWakeWordSensitivity(it) },
        onSetWakeWordSensitivityLevel = { viewModel.setWakeWordSensitivityLevel(it) },
        onToggleListening = onToggleListening,
        onToggleHandsFree = { viewModel.toggleHandsFreeVoice(it) },
        onExitSleepMode = { viewModel.exitSleepModeAndResumeListening() },
        onAddCustomWakeWord = { chatId, phrase, sensitivity ->
            viewModel.addCustomWakeWord(chatId = chatId, phrase = phrase, sensitivity = sensitivity)
        },
        onAddCustomWakeWordWithAction = { chatId, phrase, sensitivity, actionType, newChatTitle, starterPrompt ->
            viewModel.addCustomWakeWord(
                chatId = chatId,
                phrase = phrase,
                sensitivity = sensitivity,
                actionType = actionType,
                newChatTitle = newChatTitle,
                starterPrompt = starterPrompt
            )
        },
        onAddCustomWakeWordWithNewChat = { phrase, newChatTitle, sensitivity ->
            viewModel.addCustomWakeWordWithNewChat(
                phrase = phrase,
                newChatTitle = newChatTitle,
                sensitivity = sensitivity
            )
        },
        onUpdateWakeWordPhrase = { id, newPhrase ->
            viewModel.updateConfiguredWakeWordPhrase(id, newPhrase)
        },
        onUpdateWakeWordActionAndPrompt = { wakeWordId, phrase, actionType, newChatTitle, starterPrompt ->
            viewModel.updateWakeWordActionAndPrompt(
                wakeWordId = wakeWordId,
                phrase = phrase,
                actionType = actionType,
                newChatTitle = newChatTitle,
                starterPrompt = starterPrompt
            )
        },
        onToggleWakeWordEnabled = { id, enabled ->
            viewModel.toggleConfiguredWakeWord(id, enabled)
        },
        onDeleteWakeWord = { id ->
            viewModel.deleteConfiguredWakeWord(id)
        },
        onSetIndividualWakeWordSensitivity = { id, sensitivity ->
            viewModel.setIndividualWakeWordSensitivity(id, sensitivity)
        },
        onReassignWakeWordToChat = { wakeWordId, targetChatId ->
            viewModel.reassignWakeWordToChat(wakeWordId, targetChatId)
        },
        onUpdateChatSessionWakeWord = { chatSession, newWakeWord ->
            viewModel.saveChat(chatSession.copy(wakeWord = newWakeWord.trim()))
        },
        onUpdateDictateTrigger = { viewModel.setDictateTrigger(it) },
        onUpdateSendTrigger = { viewModel.setSendTrigger(it) },
        onUpdateHeartbeatTrigger = { viewModel.setHeartbeatTrigger(it) },
        onResetTriggersToDefaults = { viewModel.resetTriggersToDefaults() },
        onOpenWakeWordStudio = { onNavigate(Screen.WakeWordStudio) },
        onOpenDiagnostics = {
            viewModel.navigateToSettingsTab(com.example.ui.components.SettingsSectionTab.DIAGNOSTICS)
            onNavigate(Screen.Settings)
        },
        onOpenChat = { chatId ->
            viewModel.selectChat(chatId)
            onNavigate(Screen.Chat(chatId))
        },
        onSetDefaultWakeChat = { chatId -> viewModel.setDefaultWakeChat(chatId) },
        onCreateNewWakeTargetChat = onCreateNewWakeTargetChat,
        favoriteChatIds = favoriteChatIds,
        onToggleFavoriteChat = { chatId -> viewModel.toggleFavoriteChat(chatId) },
        contextualRoutingEnabled = contextualRoutingEnabled,
        onToggleContextualRouting = { enabled -> viewModel.setContextualRoutingEnabled(enabled) },
        promptFavoritesOnWake = promptFavoritesOnWake,
        onTogglePromptFavoritesOnWake = { enabled -> viewModel.setPromptFavoritesOnWake(enabled) },
        allSamples = allWakeWordSamples,
        activeRecordingSlot = activeRecordingSlot,
        recordingDurationMs = recordingDurationMs,
        currentlyPlayingPath = currentlyPlayingPath,
        onStartSnippetRecording = onRequestRecordSnippet,
        onStopSnippetRecording = { chatId, slotIndex ->
            viewModel.stopRecordingWakeSnippet(chatId, slotIndex)
        },
        onPlaySnippetPreview = { filePath -> viewModel.playSnippetPreview(filePath) },
        onStopSnippetPreview = { viewModel.stopSnippetPreview() },
        lowPowerModeEnabled = lowPowerModeEnabled,
        offlineQuestQueueingEnabled = offlineQuestQueueingEnabled,
        onToggleOfflineQuestQueueing = { enabled ->
            viewModel.setOfflineQuestQueueingEnabled(enabled, triggerHaptic = true)
        },
        pendingOfflineSyncCount = adventureState.pendingOfflineSyncCount,
        savedCustomWakeWordPhrase = savedCustomWakeWordPhrase,
        onSaveCustomWakeWordToPrefs = { phrase ->
            viewModel.saveCustomWakeWordToPrefs(phrase)
        },
        onResetCustomWakeWordInPrefs = {
            viewModel.resetCustomWakeWordInPrefs()
        },
        onSimulateWakeWordDiagnostic = { phrase ->
            viewModel.simulateWakeWordDetectionDiagnostic(wakePhraseOverride = phrase)
        },
        screenOffBatterySaverEnabled = screenOffBatterySaverEnabled,
        activeWakeWordPollingIntervalMs = activeWakeWordPollingIntervalMs,
        cloudBackupChats = cloudBackupChats,
        onSelectFirestoreWakeChat = { cloudDoc ->
            viewModel.selectFirestoreChatAsWakeTarget(cloudDoc, multiSyncToCloud = true)
            Toast.makeText(
                context,
                "Multi-synced \"${cloudDoc.title}\" as wake-word target!",
                Toast.LENGTH_SHORT
            ).show()
        },
        predefinedWakeWords = viewModel.predefinedWakeWords,
        onSelectPredefinedWakeWord = { phrase ->
            viewModel.selectPredefinedWakeWord(phrase)
            Toast.makeText(context, "Wake word set to \"$phrase\"", Toast.LENGTH_SHORT).show()
        },
        isTrainingCustomWakeTemplate = isTrainingCustomWakeTemplate,
        customWakeTemplateStatusMessage = customWakeTemplateStatusMessage,
        onTrainCustomWakeWordTemplate = { phrase ->
            viewModel.trainCustomWakeWordTemplate(phrase)
        },
        defaultWakeRoutingMode = defaultWakeRoutingMode,
        onSetDefaultWakeRoutingMode = { mode ->
            viewModel.setDefaultWakeRoutingMode(mode)
        },
        designatedWakeFavoriteChatId = designatedWakeFavoriteChatId,
        onSetDesignatedWakeFavoriteChatId = { chatId ->
            viewModel.setDesignatedWakeFavoriteChatId(chatId)
        },
        onOpenWakeWordCalibration = { onNavigate(Screen.WakeWordCalibration) },
        voiceActivityState = viewModel.voiceActivityState.collectAsStateWithLifecycle().value,
        onToggleActivityListening = { viewModel.toggleActivityListeningPauseResume() },
        onCancelPendingActivityConfirmation = { viewModel.cancelPendingDictionaryConfirmation() },
        onOpenKeywordDictionary = {
            viewModel.navigateToSettingsTab(com.example.ui.components.SettingsSectionTab.KEYWORD_DICTIONARY)
            onNavigate(Screen.Settings)
        },
        onOpenVoiceBookmarks = { onNavigate(Screen.VoiceBookmarksSettings) },
        onSaveCustomWakeWordAssociation = { phrase, targetChatId ->
            viewModel.saveCustomWakeWordAssociation(phrase, targetChatId)
        },
        wakeSensitivityConfig = viewModel.wakeSensitivityConfig.collectAsStateWithLifecycle().value,
        onToggleAiAutoSensitivity = { enabled -> viewModel.setAiAutoSensitivityEnabled(enabled) },
        onSensitivitySliderChanged = { value -> viewModel.onSensitivitySliderChanged(value) },
        onResetAiSensitivityBias = { viewModel.resetAiSensitivityBias() },
        onRunAiSensitivityCalibrationNow = { viewModel.runAiSensitivityCalibrationNow() },
        onLaunchPersonaChat = { profile ->
            viewModel.openOrLaunchPersonaProfile(profile)
        }
    )
}

@Composable
private fun MainAppWakeWordTopOverlay(
    viewModel: MainViewModel,
    chats: List<com.example.data.model.ChatSession>,
    isListening: Boolean,
    isSpeechRecognizerListening: Boolean,
    isSleepMode: Boolean,
    lowPowerModeEnabled: Boolean,
    isInChatDictationActive: Boolean,
    currentScreen: Screen,
    audioRmsDb: Float,
    lastHeardText: String,
    showWakeFavoritesPickerDialog: Boolean,
    lastDetectedWakePhrase: String,
    favoriteChatIds: Set<Long>,
    noChatsFoundMessage: String?,
    onCreateFirstChatFromBanner: () -> Unit,
    onDismissNoChatsBanner: () -> Unit,
    onNavigate: (Screen) -> Unit
) {
    val isServiceSpeechRecognizerListening by WakeWordVoiceService.isServiceSpeechRecognizerListening.collectAsStateWithLifecycle()
    val isServiceMicInitialized by WakeWordVoiceService.isMicrophoneInitialized.collectAsStateWithLifecycle()
    val savedDataStoreWakePhrase by viewModel.dataStoreCustomWakeWordPhrase.collectAsStateWithLifecycle()
    val savedPrefsWakePhrase by viewModel.customWakeWordPhrase.collectAsStateWithLifecycle()
    val effectiveOverlayWakePhrase = savedDataStoreWakePhrase.ifBlank {
        savedPrefsWakePhrase.ifBlank {
            chats.firstOrNull { it.isDefaultWakeChat }?.wakeWord ?: "Hey Gemini"
        }
    }
    val isHandsFreeModeEnabled by viewModel.isHandsFreeModeEnabled.collectAsStateWithLifecycle()
    val showFloatingOverlayForRoute = com.example.navigation.AppRouteRegistry.showsFloatingWakeOverlay(currentScreen)
    val isOverlayWakeWordListening = (
        isListening ||
            isSpeechRecognizerListening ||
            isServiceSpeechRecognizerListening ||
            isServiceMicInitialized
        ) &&
        !isSleepMode &&
        !lowPowerModeEnabled &&
        !isInChatDictationActive &&
        (showFloatingOverlayForRoute || currentScreen is Screen.Chat)
    val showMovableHandsFreePill = (currentScreen is Screen.Home || currentScreen is Screen.Chat) &&
        (isOverlayWakeWordListening || (isHandsFreeModeEnabled && !isSleepMode && !lowPowerModeEnabled && !isInChatDictationActive))

    val activeOverlayPollingIntervalMs by viewModel.activeWakeWordPollingIntervalMs.collectAsStateWithLifecycle()
    val pendingWakeOverlay by viewModel.pendingWakeActivationOverlay.collectAsStateWithLifecycle()

    androidx.compose.foundation.layout.Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = androidx.compose.ui.Alignment.TopCenter
    ) {
        androidx.compose.foundation.layout.Column(
            horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally
        ) {
            if (!noChatsFoundMessage.isNullOrBlank()) {
                androidx.compose.material3.Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                        .testTag("no_chats_found_status_banner"),
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    tonalElevation = 4.dp
                ) {
                    androidx.compose.foundation.layout.Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.SpaceBetween
                    ) {
                        androidx.compose.foundation.layout.Column(
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(
                                text = "No Chats Found",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                            Text(
                                text = noChatsFoundMessage,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                        }
                        androidx.compose.foundation.layout.Row(
                            horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp),
                            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                        ) {
                            Button(
                                onClick = onCreateFirstChatFromBanner,
                                modifier = Modifier.testTag("banner_create_first_chat_button")
                            ) {
                                Text("Create Chat")
                            }
                            TextButton(
                                onClick = onDismissNoChatsBanner,
                                modifier = Modifier.testTag("banner_dismiss_no_chats_button")
                            ) {
                                Text("Dismiss")
                            }
                        }
                    }
                }
            }
            com.example.ui.components.WakeWordContextualSuggestionOverlay(
                overlayState = pendingWakeOverlay,
                onSelectSuggestion = { selectedChat ->
                    viewModel.confirmWakeActivationChatSelection(selectedChat)
                    onNavigate(Screen.Chat(selectedChat.id))
                },
                onProceedToPreselectedChat = { preselectedChat ->
                    viewModel.confirmWakeActivationChatSelection(preselectedChat)
                    onNavigate(Screen.Chat(preselectedChat.id))
                },
                onDismiss = {
                    viewModel.dismissPendingWakeActivationOverlay()
                }
            )
            // Subtle non-blocking wake-word screen pulse only; top app bars remain 100% unobstructed and
            // live voice FSM controls live in CompactBottomStatusDock on Home & Chat.
            if (showFloatingOverlayForRoute && currentScreen !is Screen.Home && currentScreen !is Screen.Settings) {
                com.example.ui.components.WakeWordScreenPulseAnimation(
                    isActivelyListening = isOverlayWakeWordListening,
                    activeWakePhrase = effectiveOverlayWakePhrase,
                    audioRmsDb = audioRmsDb,
                    pollingIntervalMs = activeOverlayPollingIntervalMs,
                    testTag = "wake_word_screen_pulse_animation"
                )
            }
        }
    }

    if (showWakeFavoritesPickerDialog) {
        val categoryMap = viewModel.chatCategoryMap.collectAsStateWithLifecycle().value
        val matchedCategory = viewModel.matchedWakeCategory.collectAsStateWithLifecycle().value
        val rankedSuggestions = remember(chats, favoriteChatIds) {
            com.example.voice.WakeWordRoutingEngine.rankContextualChatSuggestions(
                chats = chats,
                favoriteChatIds = favoriteChatIds
            )
        }
        val fallbackChat = remember(chats) {
            com.example.voice.WakeWordRoutingEngine.resolveFallbackChat(chats)
        }
        val favoriteChatsList = remember(chats, favoriteChatIds) {
            chats.filter { favoriteChatIds.contains(it.id) }
        }
        com.example.ui.components.WakeFavoritesAndSuggestionsDialog(
            spokenWakePhrase = lastDetectedWakePhrase,
            favoriteChats = favoriteChatsList,
            contextualSuggestions = rankedSuggestions,
            fallbackChat = fallbackChat,
            favoriteChatIds = favoriteChatIds,
            onSelectChat = { selectedChat ->
                viewModel.dismissWakeFavoritesPicker()
                viewModel.selectChat(selectedChat.id)
                onNavigate(Screen.Chat(selectedChat.id))
            },
            onToggleFavorite = { chatId ->
                viewModel.toggleFavoriteChat(chatId)
            },
            onDismiss = { viewModel.dismissWakeFavoritesPicker() },
            chatCategoryMap = categoryMap,
            initialCategoryFilter = matchedCategory
        )
    }
}

@Composable
private fun MainAppCreateEditChatModal(
    viewModel: MainViewModel,
    chatToEdit: com.example.data.model.ChatSession?,
    chats: List<com.example.data.model.ChatSession>,
    defaultPersistenceEnabled: Boolean,
    autoStopLimitSec: Int,
    onRequestRecordSnippet: (Long, Int) -> Unit,
    onDismissDialog: () -> Unit
) {
    val appContextForTrainer = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val enrollmentRecording by viewModel.isWakeWordEnrollmentRecording.collectAsStateWithLifecycle()
    val activeRecordingSlot by viewModel.activeRecordingSlot.collectAsStateWithLifecycle()
    val recordingDurationMs by viewModel.snippetRecordingDurationMs.collectAsStateWithLifecycle()
    val currentlyPlayingPath by viewModel.currentlyPlayingSnippetPath.collectAsStateWithLifecycle()
    val playbackProgress by viewModel.snippetPlaybackProgress.collectAsStateWithLifecycle()
    val playbackPositionMs by viewModel.snippetPlaybackPositionMs.collectAsStateWithLifecycle()
    val playbackDurationMs by viewModel.snippetPlaybackDurationMs.collectAsStateWithLifecycle()
    val isSnippetPaused by viewModel.isSnippetPaused.collectAsStateWithLifecycle()
    val pendingCategory by viewModel.pendingNewChatCategory.collectAsStateWithLifecycle()

    CreateEditChatDialog(
        initialChat = chatToEdit,
        existingChats = chats,
        defaultPersistence = defaultPersistenceEnabled,
        isEnrollmentRecording = enrollmentRecording,
        activeRecordingSlot = activeRecordingSlot,
        recordingDurationMs = recordingDurationMs,
        currentlyPlayingPath = currentlyPlayingPath,
        playbackProgress = playbackProgress,
        playbackPositionMs = playbackPositionMs,
        playbackDurationMs = playbackDurationMs,
        isSnippetPaused = isSnippetPaused,
        autoStopLimitSec = autoStopLimitSec,
        onSetAutoStopLimit = { viewModel.setAutoStopLimit(it) },
        onStartSnippetRecording = onRequestRecordSnippet,
        onStopSnippetRecording = { chatId, slotIndex ->
            viewModel.stopRecordingWakeSnippet(chatId, slotIndex)
        },
        onPlaySnippetPreview = { filePath ->
            viewModel.playSnippetPreview(filePath)
        },
        onPauseSnippetPreview = {
            viewModel.pauseSnippetPreview()
        },
        onResumeSnippetPreview = {
            viewModel.resumeSnippetPreview()
        },
        onStopSnippetPreview = {
            viewModel.stopSnippetPreview()
        },
        onPlayAllSnippets = {
            chatToEdit?.let { viewModel.playAllWakeSnippets(it.id) }
        },
        onDeleteSampleById = { chatId, sampleId, filePath ->
            viewModel.deleteWakeWordSampleById(chatId, sampleId, filePath)
        },
        onStartEnrollment = { viewModel.startWakeWordEnrollment(it) },
        onStopEnrollment = { viewModel.stopWakeWordEnrollment() },
        onSaveSample = { chatId, index, pcm -> viewModel.saveWakeWordSample(chatId, index, pcm) },
        onDeleteSamples = { chatId -> viewModel.deleteWakeWordSamples(chatId) },
        getSamplesFlow = { chatId -> viewModel.getSamplesForChatFlow(chatId) },
        onDismiss = {
            viewModel.cancelRecordingWakeSnippet()
            viewModel.stopSnippetPreview()
            onDismissDialog()
        },
        onSave = { savedChat ->
            val previousWake = chatToEdit?.wakeWord
            viewModel.cancelRecordingWakeSnippet()
            viewModel.stopSnippetPreview()
            viewModel.saveChat(savedChat) { savedId ->
                val resolvedId = savedId.takeIf { it > 0L } ?: chatToEdit?.id
                com.example.voice.WakeWordTrainerCoordinator.openTrainerIfPhraseChanged(
                    context = appContextForTrainer,
                    previousPhrase = previousWake,
                    candidatePhrase = savedChat.wakeWord,
                    chatId = resolvedId,
                    chatTitle = savedChat.title,
                    entrySource = if (chatToEdit == null) "create_chat_dialog" else "edit_chat_dialog"
                )
                onDismissDialog()
            }
        },
        initialCategory = chatToEdit?.let { viewModel.chatCategoryMap.collectAsStateWithLifecycle().value[it.id] }
            ?: pendingCategory
            ?: "Work",
        initialTags = chatToEdit?.let { viewModel.chatTagsMap.collectAsStateWithLifecycle().value[it.id] }.orEmpty(),
        availableCategories = viewModel.availableCategories.collectAsStateWithLifecycle().value,
        onSaveCategoryAndTags = { selectedCat, selectedTags ->
            val targetId = chatToEdit?.id ?: 0L
            if (targetId > 0L) {
                viewModel.setChatCategoryAndTags(targetId, selectedCat, selectedTags)
            } else {
                viewModel.setPendingNewChatCategory(selectedCat, selectedTags)
            }
        }
    )
}



