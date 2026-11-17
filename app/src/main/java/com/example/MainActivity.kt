package com.example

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
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.fragment.app.FragmentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import com.example.ui.components.WakeWordSettingsDialog
import com.example.ui.screens.ChatDetailScreen
import com.example.ui.screens.CloudBackupVaultScreen
import com.example.ui.screens.DiagnosticLogScreen
import com.example.ui.screens.GoogleAuthScreen
import com.example.ui.screens.HistoryScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.VoiceInteractionHistoryScreen
import com.example.ui.screens.WakeWordRecordingScreen
import com.example.ui.auth.GoogleAuthManager
import com.example.ui.theme.AppTheme
import com.example.ui.theme.GeminiWakeTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import com.example.importer.FileProcessingService
import com.example.ui.components.AudioPermissionRationaleDialog
import com.example.util.WebLinkHistoryManager
import com.example.util.configureAppCheck
import com.example.voice.WakeWordVoiceService
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument

sealed class Screen {
    object Home : Screen()
    object History : Screen()
    object VoiceInteractionHistory : Screen()
    object Settings : Screen()
    object WakeWordStudio : Screen()
    object DiagnosticLog : Screen()
    object CloudBackupVault : Screen()
    object VoxBridgeStudio : Screen()
    data class Chat(val chatId: Long) : Screen()

    companion object {
        fun ChatDetail(chatId: Long): Screen = Chat(chatId)
    }
}

sealed interface PendingAudioAction {
    object ToggleListening : PendingAudioAction
    object StartVoiceRecording : PendingAudioAction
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
    var currentScreen: Screen
        get() = viewModel.currentScreen.value
        set(value) {
            viewModel.navigateToScreen(value)
        }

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
            val appTheme by viewModel.appTheme.collectAsStateWithLifecycle()
            val currentChat by viewModel.currentChat.collectAsStateWithLifecycle()
            val currentScreen by viewModel.currentScreen.collectAsStateWithLifecycle()

            val effectiveTheme = if (currentChat != null && currentChat!!.themeMode != AppTheme.SYSTEM) {
                currentChat!!.themeMode
            } else {
                appTheme
            }

            LaunchedEffect(currentScreen) {
                com.example.util.VoiceCrashlyticsMonitor.setVoiceCustomKey(
                    "active_screen",
                    currentScreen::class.simpleName ?: "Unknown"
                )
            }

            GeminiWakeTheme(appTheme = effectiveTheme) {
                val authFlow = remember { GoogleAuthManager.observeAuthState() }
                val managerUser by authFlow.collectAsStateWithLifecycle(
                    initialValue = try {
                        com.google.firebase.auth.FirebaseAuth.getInstance().currentUser
                    } catch (_: Exception) {
                        null
                    }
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
                            com.example.tracker.ProgrammableTrackerManager.ensureInitialized(
                                this@MainActivity.applicationContext
                            )
                        }
                    }
                    if (currentUser == null) {
                        runCatching { GoogleAuthManager.attemptAutoSignIn(this@MainActivity) }
                    }
                }
                LaunchedEffect(isFirstFrameRendered, currentUser?.uid) {
                    if (!isFirstFrameRendered) return@LaunchedEffect
                    viewModel.onAuthStateChanged(currentUser)
                    if (currentUser != null) {
                        authViewModel.syncDriveFileAccessToken(this@MainActivity.applicationContext)
                    }
                }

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
                                val useTabletNavigationRail = maxWidth >= 600.dp
                                androidx.compose.foundation.layout.Box(modifier = Modifier.fillMaxSize()) {
                                    androidx.compose.foundation.layout.Row(modifier = Modifier.fillMaxSize()) {
                                        if (useTabletNavigationRail) {
                                            com.example.voxbridge.ui.AdaptiveMainNavigationRail(
                                                currentScreen = currentScreen,
                                                activeChatId = currentChat?.id,
                                                onNavigate = { target ->
                                                    viewModel.navigateToScreen(target)
                                                }
                                            )
                                        }
                                        androidx.compose.foundation.layout.Box(
                                            modifier = Modifier
                                                .weight(1f)
                                                .fillMaxSize()
                                        ) {
                                            MainApp(
                                                viewModel = viewModel,
                                                authViewModel = authViewModel,
                                                wakeWordViewModelProvider = { wakeWordViewModel },
                                                sessionStatisticsViewModel = if (isFirstFrameRendered) sessionStatisticsViewModel else null,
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
                                                com.example.nexus.ui.NexusQuickAccessBarHost(
                                                    mainViewModel = viewModel,
                                                    nexusViewModel = nexusWorkspaceViewModel,
                                                    currentScreen = currentScreen,
                                                    effectiveTheme = effectiveTheme
                                                )
                                                com.example.nexus.ui.NexusWorkspaceOverlay(
                                                    nexusViewModel = nexusWorkspaceViewModel,
                                                    speechCoordinator = viewModel.speechRecognitionCoordinator
                                                )
                                            }
                                        }
                                    }

                                    if (isFirstFrameRendered || isLeftNavDrawerOpen || isRightQuickActionDrawerOpen) {
                                        MainGlobalDrawersAndAlertsLayer(
                                            viewModel = viewModel,
                                            authViewModel = authViewModel,
                                            currentScreen = currentScreen,
                                            onNavigate = { target -> viewModel.navigateToScreen(target) },
                                            onQuitExit = { requestPowerExitFromSidePanel = true }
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
    }

    override fun onResume() {
        super.onResume()
        restorePersistedChatNavigationIfNeeded()
    }

    override fun onPause() {
        super.onPause()
        viewModel.onAppPaused()
    }

    override fun onStop() {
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
        when (keyCode) {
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
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        viewModel.onWindowFocusChanged(hasFocus)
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
        if (action == android.content.Intent.ACTION_SEND) return true
        if (action == android.content.Intent.ACTION_VIEW && intent.data != null) return true
        val extras = intent.extras ?: return false
        return extras.getBoolean(com.example.heartbeat.BackupReminderWorker.EXTRA_OPEN_BACKUP_EXPORT, false) ||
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
        val targetChatId = intent.getLongExtra(com.example.heartbeat.HeartbeatAlarmReceiver.EXTRA_TARGET_CHAT_ID, -1L)
        val reminderChatId = intent.getLongExtra(com.example.reminder.ContextualReminderManager.EXTRA_REMINDER_CHAT_ID, -1L)
        val wakeTargetChatId = intent.getLongExtra(WakeWordVoiceService.EXTRA_WAKE_TARGET_CHAT_ID, -1L)
        val wakeMatchedPhrase = intent.getStringExtra(WakeWordVoiceService.EXTRA_WAKE_MATCHED_PHRASE)
        val wakeInitialQuery = intent.getStringExtra(WakeWordVoiceService.EXTRA_WAKE_INITIAL_QUERY)
        val isOneShotPayload = openBackupExport ||
            targetChatId != -1L ||
            reminderChatId != -1L ||
            wakeTargetChatId != -1L ||
            !wakeMatchedPhrase.isNullOrBlank() ||
            !wakeInitialQuery.isNullOrBlank() ||
            intent.action == android.content.Intent.ACTION_SEND ||
            (intent.action == android.content.Intent.ACTION_VIEW && intent.data != null)
        if (isOneShotPayload) {
            intent.putExtra("com.example.extra.INCOMING_INTENT_CONSUMED", true)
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

        if (intent.action == android.content.Intent.ACTION_SEND) {
            if (intent.type?.startsWith("text/") == true) {
                val sharedUri = intent.getParcelableExtra<android.net.Uri>(android.content.Intent.EXTRA_STREAM)
                if (sharedUri != null) {
                    handlePickedFileUri(
                        uri = sharedUri,
                        targetChatId = viewModel.currentChatId.value,
                        action = FileProcessingService.ACTION_PROCESS_FILE_IMPORT
                    )
                } else {
                    val sharedText = intent.getStringExtra(android.content.Intent.EXTRA_TEXT)
                    if (!sharedText.isNullOrBlank()) {
                        val trimmed = sharedText.trim()
                        if (WebLinkHistoryManager.isDirectUrlOrDomain(trimmed)) {
                            val normalizedUrl = WebLinkHistoryManager.normalizeDirectUrl(trimmed)
                            viewModel.recordIncomingExternalLink(normalizedUrl)
                            incomingExternalWebUrl.value = normalizedUrl
                        } else {
                            incomingSharedText.value = sharedText
                        }
                    }
                }
            } else if (intent.type?.startsWith("image/") == true) {
                val imageUri = intent.getParcelableExtra<android.net.Uri>(android.content.Intent.EXTRA_STREAM)
                if (imageUri != null) {
                    viewModel.stageImage(imageUri)
                    Toast.makeText(this, "Incoming screenshot staged for Coupler!", Toast.LENGTH_SHORT).show()
                }
            } else {
                val streamUri = intent.getParcelableExtra<android.net.Uri>(android.content.Intent.EXTRA_STREAM)
                if (streamUri != null) {
                    handlePickedFileUri(
                        uri = streamUri,
                        targetChatId = viewModel.currentChatId.value,
                        action = FileProcessingService.ACTION_PROCESS_FILE_IMPORT
                    )
                }
            }
        } else if (intent.action == android.content.Intent.ACTION_VIEW && intent.data != null) {
            val dataUri = intent.data!!
            val scheme = dataUri.scheme?.lowercase()
            if (scheme == "http" || scheme == "https") {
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

    /**
     * Builds an ACTION_OPEN_DOCUMENT file picker Intent filtered specifically for
     * .md, .txt, .pdf, .doc, .html, and .json files.
     */
    fun createSupportedFilePickerIntent(): Intent = Companion.createSupportedFilePickerIntent()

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
                    "Unsupported file type ($fileName). Please select a .md, .txt, .pdf, .doc, .html, or .json file.",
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
    val allMessages = if (isFirstFrameRendered || currentScreen is Screen.History) {
        viewModel.allMessages.collectAsStateWithLifecycle().value
    } else {
        emptyList()
    }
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

    val isListening by viewModel.wakeWordManager.isListening.collectAsStateWithLifecycle()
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
    val voiceCommandHistory by viewModel.voiceCommandHistory.collectAsStateWithLifecycle()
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

    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            val activity = context as? MainActivity
            val started = activity?.handlePickedFileUri(
                uri = uri,
                targetChatId = currentChatId,
                action = FileProcessingService.ACTION_PROCESS_FILE_IMPORT
            ) ?: run {
                FileProcessingService.startServiceForUri(
                    context = context,
                    uri = uri,
                    targetChatId = currentChatId,
                    action = FileProcessingService.ACTION_PROCESS_FILE_IMPORT
                )
                true
            }
            if (started) {
                Toast.makeText(context, "Processing file in background service...", Toast.LENGTH_SHORT).show()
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
                if (com.example.cache.ChatMemoryBufferManager.isPdfAttachment(fileName, mimeType, uri.toString()) ||
                    mimeType.startsWith("image/", ignoreCase = true)
                ) {
                    viewModel.stageFile(uri, context)
                    Toast.makeText(context, "Attached $fileName", Toast.LENGTH_SHORT).show()
                } else {
                    pendingArchiveUri = uri
                    showArchivePromptDialog = true
                }
            } else {
                Toast.makeText(
                    context,
                    "Unsupported file ($fileName). Allowed: .md, .txt, .pdf, .doc, .html, .json",
                    Toast.LENGTH_SHORT
                ).show()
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
            // Restore foreground window focus immediately after the system permission dialog closes
            viewModel.onWindowFocusChanged(true)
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
        val permsToRequest = mutableListOf(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.CAMERA,
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permsToRequest.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        requiredPermissionsLauncher.launch(permsToRequest.toTypedArray())
    }

    fun handleResetPermissions() {
        viewModel.resetPermissionsState()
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
            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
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

    val navController = rememberNavController()

    fun isValidNavHostRoute(route: String?): Boolean {
        val clean = route?.trim() ?: return false
        if (clean.isEmpty()) return false
        return when {
            clean == "home" ||
                clean == "chat" ||
                clean == "history" ||
                clean == "voice_interaction_history" ||
                clean == "settings" ||
                clean == "settings/diagnostics" ||
                clean == "settings/voice_history" ||
                clean == "studio" ||
                clean == "diagnostics" ||
                clean == "cloud_vault" ||
                clean == "voxbridge_studio" -> true
            clean.startsWith("chat/") -> {
                val id = clean.removePrefix("chat/").toLongOrNull()
                id != null && id > 0L
            }
            else -> false
        }
    }

    fun navigateNavControllerSafely(targetRoute: String) {
        if (!isValidNavHostRoute(targetRoute)) return
        runCatching {
            val currentRoute = navController.currentDestination?.route
            if (currentRoute != null && currentRoute != targetRoute) {
                navController.navigate(targetRoute) {
                    launchSingleTop = true
                    restoreState = true
                }
            }
        }
    }

    val navigateInApp: (Screen) -> Unit = { targetScreen ->
        onNavigate(targetScreen)
        val targetRoute = when (targetScreen) {
            is Screen.Home -> "home"
            is Screen.History -> "history"
            is Screen.VoiceInteractionHistory -> "voice_interaction_history"
            is Screen.Settings -> "settings"
            is Screen.WakeWordStudio -> "studio"
            is Screen.DiagnosticLog -> "diagnostics"
            is Screen.CloudBackupVault -> "cloud_vault"
            is Screen.VoxBridgeStudio -> "voxbridge_studio"
            is Screen.Chat -> "chat/${targetScreen.chatId}"
        }
        navigateNavControllerSafely(targetRoute)
    }

    LaunchedEffect(currentScreen) {
        val targetRoute = when (val s = currentScreen) {
            is Screen.Home -> "home"
            is Screen.History -> "history"
            is Screen.VoiceInteractionHistory -> "voice_interaction_history"
            is Screen.Settings -> "settings"
            is Screen.WakeWordStudio -> "studio"
            is Screen.DiagnosticLog -> "diagnostics"
            is Screen.CloudBackupVault -> "cloud_vault"
            is Screen.VoxBridgeStudio -> "voxbridge_studio"
            is Screen.Chat -> "chat/${s.chatId}"
        }
        navigateNavControllerSafely(targetRoute)
    }

    // Consume voice navigation commands (such as "open chat", "open history", "show history", "voice history")
    // purely in-memory via root NavController without ever calling startActivity() or external intents.
    LaunchedEffect(pendingVoiceNavigationRoute) {
        val route = pendingVoiceNavigationRoute
        if (route != null) {
            // Immediately clear/consume pending state so it cannot re-trigger on resume or recomposition
            viewModel.consumePendingVoiceNavigationRoute()
            val cleanRoute = route.trim()
            if (isValidNavHostRoute(cleanRoute)) {
                showControlSheet = false
                when {
                    cleanRoute == "history" -> {
                        onNavigate(Screen.History)
                        runCatching {
                            if (navController.currentDestination != null) {
                                navController.navigate("history") {
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            }
                        }
                    }
                    cleanRoute == "voice_interaction_history" -> navigateInApp(Screen.VoiceInteractionHistory)
                    cleanRoute == "home" -> navigateInApp(Screen.Home)
                    cleanRoute == "settings" -> {
                        viewModel.setRequestedSettingsTab(com.example.ui.components.SettingsSectionTab.GENERAL_SETTINGS)
                        navigateInApp(Screen.Settings)
                    }
                    cleanRoute == "settings/diagnostics" -> {
                        viewModel.navigateToSettingsTab(com.example.ui.components.SettingsSectionTab.DIAGNOSTICS)
                        navigateInApp(Screen.Settings)
                    }
                    cleanRoute == "settings/voice_history" -> {
                        viewModel.navigateToSettingsTab(com.example.ui.components.SettingsSectionTab.VOICE_HISTORY)
                        navigateInApp(Screen.Settings)
                    }
                    cleanRoute == "studio" -> navigateInApp(Screen.WakeWordStudio)
                    cleanRoute == "diagnostics" -> navigateInApp(Screen.DiagnosticLog)
                    cleanRoute == "chat" -> {
                        viewModel.guardChatNavigationOrTriggerEmptyState(
                            targetChatId = currentChatId,
                            matchedPhrase = "Open Chat"
                        ) { validId ->
                            navigateInApp(Screen.Chat(validId))
                        }
                    }
                    cleanRoute.startsWith("chat/") -> {
                        val chatId = cleanRoute.removePrefix("chat/").toLongOrNull()
                        viewModel.guardChatNavigationOrTriggerEmptyState(
                            targetChatId = chatId,
                            matchedPhrase = "Open Chat"
                        ) { validId ->
                            navigateInApp(Screen.Chat(validId))
                        }
                    }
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
    val offlineQuestQueueingEnabled by viewModel.offlineQuestQueueingEnabled.collectAsStateWithLifecycle()
    val adventureStateForTopBar by viewModel.adventureState.collectAsStateWithLifecycle()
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
        showCreateEditDialog,
        showSelectCategoryDialog
    ) {
        WakeWordVoiceService.hasActiveOverlayOrShade =
            !hasWindowFocus ||
                isLeftNavDrawerOpenInApp ||
                isRightQuickActionDrawerOpenInApp ||
                showControlSheet ||
                showBufferBridgeDialog ||
                showCouplerDialog ||
                showImportDialog ||
                showCreateEditDialog ||
                showSelectCategoryDialog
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
        if (hasWindowFocus &&
            hasAudioPermission &&
            isHandsFreeActive &&
            !lowPowerModeEnabled &&
            !isSleepMode &&
            !isListening &&
            !isSpeechRecognizerListening &&
            !isInChatDictationActive &&
            !viewModel.speechRecognitionCoordinator.isInChatDictationMode &&
            !viewModel.isUiMicDebouncePending &&
            !viewModel.speechRecognitionCoordinator.hasPendingRestart &&
            !viewModel.speechRecognitionCoordinator.hasPendingWindowFocusDebounce &&
            !viewModel.speechRecognitionCoordinator.isProcessing &&
            !isUserVoiceTurn &&
            !isNavigatingViaVoiceCommand &&
            !isWakeHandoffInProgress &&
            !isTtsSpeaking &&
            !viewModel.textToSpeechManager.hasPendingSettlingDelay &&
            !viewModel.wakeWordManager.isTransitioningAudioState &&
            !com.example.voxbridge.voice.VoxNeuralVoiceController.composerState.value.isPassiveWakePausedByComposer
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
            currentScreen !is Screen.Settings &&
                currentScreen !is Screen.WakeWordStudio &&
                currentScreen !is Screen.VoxBridgeStudio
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
    if (currentScreen is Screen.Chat && activeChatForScreen == null) {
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
    } else if (currentScreen is Screen.Chat && activeChatForScreen != null) {
        androidx.compose.runtime.key(activeChatForScreen.id) {
            MainChatDetailSection(
                viewModel = viewModel,
                sessionStatisticsViewModel = sessionStatisticsViewModel,
                activeChatForScreen = activeChatForScreen,
                chats = chats,
                audioRmsDb = audioRmsDb,
                isAudioSpeaking = isAudioSpeaking,
                isListening = isListening,
                isSpeechRecognizerListening = isSpeechRecognizerListening,
                onNavigate = navigateInApp,
                onToggleHandsFree = { handleToggleListening() },
                onEditChat = {
                    chatToEdit = activeChatForScreen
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
                onOpenImageGeneration = { showImageGenDialog = true }
            )
        }
    } else if (currentScreen is Screen.WakeWordStudio) {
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
    } else if (currentScreen is Screen.History) {
        val historyChatCategoryMap by viewModel.chatCategoryMap.collectAsStateWithLifecycle()
        val historyAvailableCategories by viewModel.availableCategories.collectAsStateWithLifecycle()
        HistoryScreen(
            messages = allMessages,
            chats = chats,
            onBack = { navigateInApp(Screen.Home) },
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
            voiceCommands = voiceCommandHistory,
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
            availableCategories = historyAvailableCategories
        )
    } else if (currentScreen is Screen.VoiceInteractionHistory) {
        MainVoiceInteractionHistorySection(
            viewModel = viewModel,
            onNavigate = navigateInApp
        )
    } else if (currentScreen is Screen.DiagnosticLog) {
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
    } else if (currentScreen is Screen.Settings) {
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
            onRequestLocationPermissions = { launchRequiredPermissionsRequest() }
        )
    } else if (currentScreen is Screen.CloudBackupVault) {
        MainCloudBackupVaultSection(
            viewModel = viewModel,
            authViewModel = authViewModel,
            chats = chats,
            onNavigate = navigateInApp
        )
    } else if (currentScreen is Screen.VoxBridgeStudio) {
        com.example.voxbridge.ui.VoxBridgeStudioScreen(
            onBack = { navigateInApp(Screen.Home) }
        )
    } else {
        val isServiceSpeechRecognizerListening by com.example.voice.WakeWordVoiceService.isServiceSpeechRecognizerListening.collectAsStateWithLifecycle()
        MainHomeSection(
            viewModel = viewModel,
            authViewModel = authViewModel,
            sessionStatisticsViewModel = sessionStatisticsViewModel,
            sessionStatisticsState = sessionStatisticsState,
            chats = chats,
            allMessages = allMessages,
            isListening = isListening || isSpeechRecognizerListening || isServiceSpeechRecognizerListening,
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
            onRequestAudioAction = { action -> requestAudioPermissionAndExecute(action) }
        )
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
                            val activity = context as? MainActivity
                            if (activity != null) {
                                activity.handlePickedFileUri(
                                    uri = uri,
                                    targetChatId = currentChatId,
                                    action = FileProcessingService.ACTION_PROCESS_FILE_CONTEXT
                                )
                            } else {
                                viewModel.stageFile(uri, context)
                            }
                            Toast.makeText(context, "File attached to current chat via background service.", Toast.LENGTH_SHORT).show()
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

    if (showBufferBridgeDialog && currentChat != null) {
        MemoryBufferBridgeDialog(
            chat = currentChat!!,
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
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val clip = ClipData.newPlainText("Gemini Chrome Bridge", payload)
                clipboard.setPrimaryClip(clip)
                Toast.makeText(context, "Sync package copied to clipboard", Toast.LENGTH_SHORT).show()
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
    }
    }
}

@Composable
private fun MainGlobalDrawersAndAlertsLayer(
    viewModel: MainViewModel,
    authViewModel: com.example.ui.auth.AuthViewModel,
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

    androidx.compose.foundation.layout.Box(modifier = Modifier.fillMaxSize()) {
        com.example.ui.components.VoiceTrackerConfirmationBanner(
            confirmationState = pendingVoiceConfirmation,
            onConfirm = {
                layerScope.launch {
                    com.example.tracker.ProgrammableTrackerManager.confirmPendingVoiceAction(context)
                }
            },
            onCancel = {
                com.example.tracker.ProgrammableTrackerManager.cancelPendingVoiceAction()
            },
            modifier = Modifier
                .align(androidx.compose.ui.Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = 56.dp)
        )

        com.example.ui.components.MainLeftNavigationSidePanel(
            isOpen = isLeftNavDrawerOpen,
            currentScreen = currentScreen,
            activeChatId = currentChatId,
            onNavigate = onNavigate,
            onQuitExit = onQuitExit,
            onDismiss = { com.example.ui.components.GlobalDrawerController.closeLeftNavDrawer() },
            authViewModel = authViewModel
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
        val globalRestoreSnackbarHostState = remember { androidx.compose.material3.SnackbarHostState() }
        if (currentScreen !is Screen.CloudBackupVault) {
            LaunchedEffect(restoredChatEvent?.eventId) {
                val event = restoredChatEvent ?: return@LaunchedEffect
                val msg = context.getString(R.string.restored_chat_snackbar_message, event.chatTitle)
                val openLabel = context.getString(R.string.restored_chat_snackbar_action_open)
                viewModel.consumeRestoredChatSnackbarEvent()
                val res = globalRestoreSnackbarHostState.showSnackbar(
                    message = msg,
                    actionLabel = openLabel,
                    withDismissAction = true,
                    duration = androidx.compose.material3.SnackbarDuration.Long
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
    onEditChat: () -> Unit,
    onOpenBufferBridgeDialog: () -> Unit,
    onOpenCouplerDialog: () -> Unit,
    onTakePhoto: () -> Unit,
    onBrowseFiles: () -> Unit,
    onOpenControlSheet: () -> Unit,
    onOpenImportDialog: () -> Unit,
    onPowerExit: () -> Unit,
    onOpenImageGeneration: () -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val hotMessages by viewModel.hotMessages.collectAsStateWithLifecycle()
    val streamingText by viewModel.streamingText.collectAsStateWithLifecycle()
    val isGenerating by viewModel.isGenerating.collectAsStateWithLifecycle()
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
    val recentAudioTracks by viewModel.recentAudioTracks.collectAsStateWithLifecycle()
    val equalizerPalette by viewModel.equalizerPalette.collectAsStateWithLifecycle()
    val equalizerSensitivity by viewModel.equalizerSensitivity.collectAsStateWithLifecycle()
    var showClearChannelHistoryConfirmDialog by remember(activeChatForScreen.id) { mutableStateOf(false) }
    val highlightedSearchMessageId by viewModel.highlightedSearchMessageId.collectAsStateWithLifecycle()

    ChatDetailScreen(
        chat = activeChatForScreen,
        messages = hotMessages,
        streamingText = streamingText,
        isGenerating = isGenerating,
        errorMessage = errorMessage,
        triggerBanner = triggerBanner,
        isAutoSpeakEnabled = isAutoSpeakEnabled,
        isSpeaking = isAudioSpeaking,
        bufferMetrics = bufferMetrics,
        hasMoreOlderMessages = hasMoreOlderMessages,
        isLoadingOlder = isLoadingOlder,
        customPrompts = customPrompts,
        onBack = { onNavigate(Screen.Home) },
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
        onStartVoiceRecording = { viewModel.onUserTappedInChatMicButton() },
        onToggleInChatDictation = { viewModel.onUserTappedInChatMicButton() },
        onSendVoiceRecording = { promptText -> viewModel.finishVoiceRecordingAndSend(promptText) },
        onCancelVoiceRecording = { viewModel.cancelVoiceRecording() },
        networkState = networkState,
        onRefreshNetwork = { viewModel.refreshNetworkStatus() },
        webLinkHistory = webLinkHistory,
        onOpenChatLink = { url, label ->
            val entry = viewModel.recordChatLinkOpened(url, label, currentChat?.title)
            val targetUrl = entry?.url ?: url
            viewModel.openExternalUrlWithTransientGuard(context, targetUrl)
        },
        onSubmitWebSearchOrUrl = { queryOrUrl ->
            val entry = viewModel.submitWebSearchOrUrl(queryOrUrl)
            if (entry != null) {
                viewModel.openExternalUrlWithTransientGuard(context, entry.url)
            }
        },
        onOpenWebHistoryEntry = { entry ->
            viewModel.submitWebSearchOrUrl(entry.url)
            viewModel.openExternalUrlWithTransientGuard(context, entry.url)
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
        isWakeWordListening = isListening || isSpeechRecognizerListening,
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
        onCheckAndStageClipboardImage = { viewModel.checkAndStageClipboardImage(context) },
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
        }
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
    allMessages: List<com.example.data.model.ChatMessage>,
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
    onRequestAudioAction: (PendingAudioAction) -> Unit = {}
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val defaultPersistenceEnabled by viewModel.defaultPersistenceEnabled.collectAsStateWithLifecycle()
    val preserveCacheAcrossSessions by viewModel.preserveCacheAcrossSessions.collectAsStateWithLifecycle()
    val heartbeatPingOnlyMode by viewModel.heartbeatPingOnlyMode.collectAsStateWithLifecycle()
    val isHandsFreeActive by viewModel.isHandsFreeActive.collectAsStateWithLifecycle()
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
        onDeleteChat = { id -> viewModel.deleteChat(id) },
        onSetDefaultWakeChat = { id -> viewModel.setDefaultWakeChat(id) },
        onOpenWakeSettings = { onNavigate(Screen.Settings) },
        onNavigateToSettings = { onNavigate(Screen.Settings) },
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
            }
        },
        onOpenWebHistoryEntry = { entry ->
            viewModel.submitWebSearchOrUrl(entry.url)
            viewModel.openExternalUrlWithTransientGuard(context, entry.url)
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
        onSyncNow = {
            viewModel.triggerManualCloudSync()
            Toast.makeText(context, "Syncing with Cloud Firestore...", Toast.LENGTH_SHORT).show()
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
        onOpenCloudBackupVault = { onNavigate(Screen.CloudBackupVault) },
        onOpenVoxBridgeStudio = { onNavigate(Screen.VoxBridgeStudio) },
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
        onCloseAnalyticsDrawer = { viewModel.setAnalyticsDrawerOpen(false) }
    )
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

    CloudBackupVaultScreen(
        cloudChats = cloudBackupChats,
        cloudMessages = cloudBackupMessages,
        localChats = chats,
        userEmail = currentUserEmail,
        userDisplayName = currentUserDisplayName,
        cloudSyncStatus = cloudSyncStatus,
        isCloudOperationInProgress = isCloudOperationInProgress,
        cloudVaultStatusMessage = cloudVaultStatusMessage,
        onBack = { onNavigate(Screen.Home) },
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
    val isListening by viewModel.wakeWordManager.isListening.collectAsStateWithLifecycle()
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
        onBack = { onNavigate(Screen.Home) },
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
    onRequestLocationPermissions: () -> Unit = {}
) {
    val context = androidx.compose.ui.platform.LocalContext.current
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
    val isListening by viewModel.wakeWordManager.isListening.collectAsStateWithLifecycle()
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
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clip = ClipData.newPlainText("Gemini Wake Relay Session Token", token)
            clipboard.setPrimaryClip(clip)
            Toast.makeText(context, "Relay session token copied to clipboard!", Toast.LENGTH_SHORT).show()
        },
        onForceResetAndClearHygiene = {
            val report = viewModel.forceResetAndClearSystemHygiene()
            Toast.makeText(context, report.summaryMessage, Toast.LENGTH_LONG).show()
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
            viewModel.clearActiveInMemoryBuffer()
            Toast.makeText(
                context,
                "Cleared active in-memory RAM window (hot messages reset to 0).",
                Toast.LENGTH_SHORT
            ).show()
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
            val report = viewModel.forceResetAndClear()
            Toast.makeText(
                context,
                report.summaryMessage,
                Toast.LENGTH_SHORT
            ).show()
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
                    runCatching {
                        settingsConsentSenderLauncher.launch(
                            androidx.activity.result.IntentSenderRequest.Builder(res.pendingIntent!!.intentSender).build()
                        )
                    }.onFailure {
                        Toast.makeText(context, "Google Workspace OAuth authorization requested.", Toast.LENGTH_SHORT).show()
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
        voiceInteractionEntries = viewModel.voiceInteractionHistory.collectAsStateWithLifecycle().value,
        wakeWordLogs = viewModel.wakeWordLogs.collectAsStateWithLifecycle().value,
        onClearVoiceHistory = {
            viewModel.clearVoiceInteractionHistory()
        },
        initialTab = requestedSettingsTab,
        onSelectedTabChanged = { updatedTab ->
            viewModel.setRequestedSettingsTab(updatedTab)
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
    val savedDataStoreWakePhrase by viewModel.dataStoreCustomWakeWordPhrase.collectAsStateWithLifecycle()
    val savedPrefsWakePhrase by viewModel.customWakeWordPhrase.collectAsStateWithLifecycle()
    val effectiveOverlayWakePhrase = savedDataStoreWakePhrase.ifBlank {
        savedPrefsWakePhrase.ifBlank {
            chats.firstOrNull { it.isDefaultWakeChat }?.wakeWord ?: "Hey Gemini"
        }
    }
    val isOverlayWakeWordListening = (isListening || isSpeechRecognizerListening || isServiceSpeechRecognizerListening) &&
        !isSleepMode &&
        !lowPowerModeEnabled &&
        !isInChatDictationActive &&
        currentScreen !is Screen.Settings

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
            com.example.ui.components.ActiveWakeWordListeningOverlay(
                isActivelyListening = isOverlayWakeWordListening,
                activeWakePhrase = effectiveOverlayWakePhrase,
                audioRmsDb = audioRmsDb,
                lastHeardText = lastHeardText,
                onClick = { onNavigate(Screen.Settings) }
            )
            com.example.ui.components.WakeWordScreenPulseAnimation(
                isActivelyListening = isOverlayWakeWordListening && currentScreen !is Screen.Home,
                activeWakePhrase = effectiveOverlayWakePhrase,
                audioRmsDb = audioRmsDb,
                pollingIntervalMs = activeOverlayPollingIntervalMs,
                testTag = "wake_word_screen_pulse_animation"
            )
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
            viewModel.cancelRecordingWakeSnippet()
            viewModel.stopSnippetPreview()
            viewModel.saveChat(savedChat) { _ ->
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



