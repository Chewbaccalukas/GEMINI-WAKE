package com.example

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.Bundle
import android.speech.SpeechRecognizer
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.example.nexus.ui.NexusOverlayPosture
import com.example.nexus.ui.NexusWorkspaceOverlay
import com.example.nexus.ui.NexusWorkspaceViewModel
import com.example.ui.MainViewModel
import com.example.ui.VerifiedAuthIdentity
import com.example.ui.cancelVoiceRecording
import com.example.ui.cleanShutdown
import com.example.ui.completeVoiceTurnAndRearmIfIdle
import com.example.ui.reloadLastResponse
import com.example.ui.sendMessage
import com.example.ui.components.GlobalDrawerController
import com.example.ui.components.MainLeftNavigationSidePanel
import com.example.ui.navigateBackFromCloudBackupVault
import com.example.ui.navigateBackFromTasksWindow
import com.example.ui.onImeVisibilityChanged
import com.example.ui.onTextInputFocusChanged
import com.example.ui.openCloudBackupVault
import com.example.ui.openTasksWindow
import com.example.ui.rearmHandsFreeListeningIfEligible
import com.example.ui.rehydrateAuthIdentityNonDestructively
import com.example.ui.screens.CloudBackupVaultScreen
import com.example.ui.screens.TasksWindowScreen
import com.example.ui.sendDictationFromSilencePrompt
import com.example.ui.stopDictationFromSilencePrompt
import com.example.ui.theme.GeminiWakeTheme
import com.example.util.AppSettingsManager
import com.example.util.SafeMultiWindowLauncher
import com.example.voice.SpeechRecognitionCoordinator
import com.example.voice.WakeWordVoiceService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class DictationWorkspaceAndCloudVaultHardeningTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var app: Application
    private lateinit var context: Context

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        context = app
        AppSettingsManager.ensureInitialized(context)
        WakeWordVoiceService.setHandsFreeSuspendedForStopSendOrTts(false, "test_setup")
        WakeWordVoiceService.setExternalSpeechRecognizerActive(false, cancelPendingCoordinatorTimers = false)
        WakeWordVoiceService.setIntentionallyPaused(false)
    }

    @Test
    fun workstream1_stopMicKeepsDraft_redXDiscardsDraft_andLateSessionCallbacksDropSilently() {
        val viewModel = MainViewModel(app, SavedStateHandle())
        try {
            val coordinator = viewModel.speechRecognitionCoordinator

            // Simulate active dictation with spoken segment + live partial preview
            viewModel._isInChatDictationActive.value = true
            coordinator.setInChatDictationMode(true)
            val sessionBeforeStop = coordinator.currentActiveSessionId
            val boundSession1Listener = coordinator.createSessionBoundRecognitionListener(sessionBeforeStop)

            val initialResults = Bundle().apply {
                putStringArrayList(
                    SpeechRecognizer.RESULTS_RECOGNITION,
                    arrayListOf("drafting architecture notes")
                )
            }
            boundSession1Listener.onResults(initialResults)
            viewModel._dictationPreviewText.value = "for Bailey tablet"

            val preserved = viewModel.stopDictationFromSilencePrompt()

            // 1. Stop Mic unconditionally tears down capture & increments sessionId, keeping draft text
            assertTrue(coordinator.currentActiveSessionId > sessionBeforeStop)
            assertTrue(coordinator.manualStopLatched.get())
            assertFalse(coordinator.isListening.value)
            assertFalse(WakeWordVoiceService.isExternalSpeechRecognizerActive.value)
            assertFalse(viewModel.isInChatDictationActive.value)
            assertTrue(preserved.contains("drafting architecture notes"))
            assertTrue(preserved.contains("for Bailey tablet"))
            assertEquals(preserved, viewModel.currentDraftText.value)

            // 2. Late SpeechRecognizer callbacks from invalidated session drop silently without re-arming or mutating draft
            val staleSendBundle = Bundle().apply {
                putStringArrayList(
                    SpeechRecognizer.RESULTS_RECOGNITION,
                    arrayListOf("send")
                )
            }
            boundSession1Listener.onResults(staleSendBundle)
            boundSession1Listener.onError(SpeechRecognizer.ERROR_NO_MATCH)
            assertEquals(preserved, viewModel.currentDraftText.value)
            assertFalse(coordinator.isListening.value)

            // 3. Starting a fresh dictation session clears manualStopLatched, yet stale Session 1 callbacks STILL drop,
            //    and Red X (cancelVoiceRecording) runs shared teardown and discards uncommitted turn
            viewModel._isInChatDictationActive.value = true
            coordinator.setInChatDictationMode(true)
            assertFalse(coordinator.manualStopLatched.get())
            boundSession1Listener.onResults(staleSendBundle)
            assertEquals(preserved, viewModel.currentDraftText.value)

            viewModel._dictationPreviewText.value = "discard me"
            val sessionBeforeCancel = coordinator.currentActiveSessionId
            viewModel.cancelVoiceRecording()

            assertTrue(coordinator.currentActiveSessionId > sessionBeforeCancel)
            assertEquals("", viewModel.currentDraftText.value)
            assertEquals("", viewModel.dictationPreviewText.value)
            assertFalse(coordinator.isListening.value)
            assertFalse(WakeWordVoiceService.isExternalSpeechRecognizerActive.value)
        } finally {
            viewModel.cleanShutdown(null)
        }
    }

    @Test
    fun workstream1_handsFreeSuspendedBeforeSend_blocksSendSelfDictationUntilTtsSettles() {
        val viewModel = MainViewModel(app, SavedStateHandle())
        try {
            val coordinator = viewModel.speechRecognitionCoordinator
            viewModel._isHandsFreeActive.value = true
            viewModel._isInChatDictationActive.value = true
            coordinator.setInChatDictationMode(true)
            val preSendSessionListener = coordinator.createSessionBoundRecognitionListener(coordinator.currentActiveSessionId)
            viewModel._dictationPreviewText.value = "Check Samsung Note 20 microphone gate"

            val dispatched = viewModel.sendDictationFromSilencePrompt()
            assertTrue(dispatched)

            // Immediately upon send dispatch, hands-free MUST be suspended so chimes or spoken "send" cannot self-dictate
            assertTrue(coordinator.isHandsFreeSuspendedForStopSendOrTts)
            assertTrue(WakeWordVoiceService.isHandsFreeSuspendedForStopSendOrTts)
            assertFalse(coordinator.isListening.value)
            assertFalse(WakeWordVoiceService.isExternalSpeechRecognizerActive.value)

            // Attempted background rearm while suspended must be blocked
            viewModel.rearmHandsFreeListeningIfEligible(reason = "premature_rearm_attempt")
            assertFalse(coordinator.isListening.value)

            // Late "send" partial/result callback must be dropped and never appended to outgoing prompt
            val lateSendBundle = Bundle().apply {
                putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf("send"))
            }
            preSendSessionListener.onResults(lateSendBundle)
            assertEquals("Check Samsung Note 20 microphone gate", viewModel.lastDispatchedVoicePrompt.value)

            // Once generation & TTS playback finish and settle, suspension clears cleanly
            viewModel._isGenerating.value = false
            viewModel.completeVoiceTurnAndRearmIfIdle("post_tts_hands_free_wake_rearm")
            assertFalse(coordinator.isHandsFreeSuspendedForStopSendOrTts)
            assertFalse(WakeWordVoiceService.isHandsFreeSuspendedForStopSendOrTts)
        } finally {
            viewModel.cleanShutdown(null)
        }
    }

    @Test
    fun workstream1_enforces2500msRuntimeSilenceFloor_8sStallWatchdog_andGboardImeRelease() {
        // 1. Verify 2500ms runtime floor while preserving 1500ms schema constant & 0ms Manual Off
        assertEquals(1500L, AppSettingsManager.MIN_DICTATION_SILENCE_FLOOR_MS)
        assertEquals(0L, SpeechRecognitionCoordinator.clampRuntimeDictationSilenceThresholdMs(0L))
        assertEquals(2500L, SpeechRecognitionCoordinator.clampRuntimeDictationSilenceThresholdMs(1500L))
        assertEquals(2500L, SpeechRecognitionCoordinator.clampRuntimeDictationSilenceThresholdMs(1800L))
        assertEquals(3200L, SpeechRecognitionCoordinator.clampRuntimeDictationSilenceThresholdMs(3200L))

        // 2. Verify 8-second mid-speech stall watchdog resets hung session to IDLE while staging draft
        val testDispatcher = StandardTestDispatcher()
        val testScope = TestScope(testDispatcher)
        var stagedPartialFromWatchdog: String? = null
        val watchdogCoordinator = SpeechRecognitionCoordinator(
            context = context,
            scope = testScope,
            mainDispatcher = testDispatcher,
            clockMs = { testScope.testScheduler.currentTime + 1_000_000L },
            dictationSilenceThresholdMsProvider = { 3500L },
            onDictationErrorClientPartialStaged = { staged -> stagedPartialFromWatchdog = staged }
        )

        watchdogCoordinator.setInChatDictationMode(true)
        watchdogCoordinator.recognitionListener.onReadyForSpeech(null)
        val partialBundle = Bundle().apply {
            putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf("Lenovo Bailey partial thought"))
        }
        watchdogCoordinator.recognitionListener.onPartialResults(partialBundle)
        watchdogCoordinator.recognitionListener.onEndOfSpeech()
        testScope.runCurrent()

        // Before 8000ms elapses, watchdog has not fired
        testScope.advanceTimeBy(7900L)
        testScope.runCurrent()
        assertEquals(null, stagedPartialFromWatchdog)

        // At 8000ms without speech progress, watchdog tears down hung session & stages partial draft
        testScope.advanceTimeBy(200L)
        testScope.runCurrent()
        assertEquals("Lenovo Bailey partial thought", stagedPartialFromWatchdog)
        assertFalse(watchdogCoordinator.isListening.value)
        assertFalse(WakeWordVoiceService.isExternalSpeechRecognizerActive.value)
        testScope.cancel()

        // 3. Opening Gboard / IME tears down active dictation keeping draft and abandons audio focus
        val viewModel = MainViewModel(app, SavedStateHandle())
        try {
            viewModel._isInChatDictationActive.value = true
            viewModel.speechRecognitionCoordinator.setInChatDictationMode(true)
            viewModel._dictationPreviewText.value = "keep draft when switching to Gboard"

            viewModel.onImeVisibilityChanged(true)
            assertTrue(viewModel.wakeWordManager.isTextInputFocused.value)
            assertFalse(viewModel.isInChatDictationActive.value)
            assertFalse(viewModel.speechRecognitionCoordinator.isListening.value)
            assertFalse(WakeWordVoiceService.isExternalSpeechRecognizerActive.value)
            assertEquals("keep draft when switching to Gboard", viewModel.currentDraftText.value)

            viewModel.onTextInputFocusChanged(false)
            assertFalse(viewModel.wakeWordManager.isTextInputFocused.value)
        } finally {
            viewModel.cleanShutdown(null)
        }
    }

    @Test
    @Config(sdk = [34], qualifiers = "w800dp-h1280dp-xhdpi")
    fun workstream2_baileyMultiWindowManifest_narrowSplitBounds_andTasksEntryWorkCleanly() {
        // 1. Verify AndroidManifest declares multi-window / ZUI 17.5 configChanges on MainActivity
        val pm = context.packageManager
        val activityInfo = pm.getActivityInfo(
            android.content.ComponentName(context, MainActivity::class.java),
            0
        )
        val requiredMask = ActivityInfo.CONFIG_SCREEN_SIZE or
            ActivityInfo.CONFIG_SMALLEST_SCREEN_SIZE or
            ActivityInfo.CONFIG_SCREEN_LAYOUT or
            ActivityInfo.CONFIG_ORIENTATION
        assertEquals(requiredMask, activityInfo.configChanges and requiredMask)

        // 2. SafeMultiWindowLauncher strips FLAG_ACTIVITY_LAUNCH_ADJACENT on ZUI 17.5 SecurityException and retries cleanly
        var capturedFallbackFlags = -1
        val zuiSplitHostContext = object : android.content.ContextWrapper(context) {
            override fun startActivity(intent: Intent?) {
                val flags = intent?.flags ?: 0
                if ((flags and Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT) != 0) {
                    throw SecurityException("ZUI 17.5 adjacent launch rejected in attached split")
                }
                capturedFallbackFlags = flags
            }
        }
        val adjacentIntent = Intent("com.example.MULTIWINDOW_TARGET").apply {
            addFlags(Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
        }
        assertTrue(SafeMultiWindowLauncher.launchActivitySafely(zuiSplitHostContext, adjacentIntent))
        assertEquals(0, capturedFallbackFlags and Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT)
        assertEquals(0, capturedFallbackFlags and Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
        assertFalse(
            SafeMultiWindowLauncher.launchActivitySafely(
                zuiSplitHostContext,
                adjacentIntent,
                stripAdjacentOnRetry = false
            )
        )

        // 3. NexusWorkspaceViewModel.openWorkspaceProminently selects FLOATING_WINDOW on Bailey (800dp)
        //    and NexusWorkspaceOverlay survives ultra-small split bounds (24dp) + narrow split bounds (200dp)
        val nexusVm = NexusWorkspaceViewModel(app)
        nexusVm.hideTabToSliver()
        nexusVm.openWorkspaceProminently(isExpandedScreen = true)
        assertTrue(nexusVm.isTabVisible.value)
        assertEquals(NexusOverlayPosture.FLOATING_WINDOW, nexusVm.posture.value)

        val mainVm = MainViewModel(app, SavedStateHandle())
        try {
            GlobalDrawerController.openLeftNavDrawer()
            mainVm.openTasksWindow()
            assertFalse(GlobalDrawerController.isLeftNavDrawerOpen.value)
            assertEquals(Screen.TasksWindow, mainVm.currentScreen.value)
            assertEquals(Screen.Home, mainVm.navigateBackFromTasksWindow())
        } finally {
            mainVm.cleanShutdown(null)
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val dummyCoordinator = SpeechRecognitionCoordinator(
            context = context,
            scope = scope
        )

        var backPressedFromTasks = false
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            GeminiWakeTheme {
                ColumnHostForMultiWindowTest(
                    nexusVm = nexusVm,
                    coordinator = dummyCoordinator,
                    onTasksBack = { backPressedFromTasks = true }
                )
            }
        }
        composeTestRule.waitForIdle()

        // Narrow 200dp docked floating window renders without coerceIn crash
        composeTestRule.onNodeWithTag("nexus_floating_window_container").assertIsDisplayed()
        // TasksWindowScreen renders on Bailey 800dp tablet two-pane with >= 48dp Back button
        composeTestRule.onNodeWithTag("tasks_window_back_button")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeTestRule.waitForIdle()
        assertTrue(backPressedFromTasks)
        scope.cancel()
    }

    @Test
    fun workstream3_drawerCloudBackupVaultPreservesAuth_andSignOutRequiresExplicitConfirmation() {
        val viewModel = MainViewModel(app, SavedStateHandle())
        try {
            val verifiedIdentity = VerifiedAuthIdentity(
                uid = "uid_bailey_note20_test",
                email = "teammate@example.com",
                displayName = "Gemi Workbench"
            )

            // Seed signed-in user, then simulate drifted/cleared ViewModel UID before opening Cloud Vault from drawer
            viewModel.rehydrateAuthIdentityNonDestructively(verifiedIdentity)
            assertEquals("uid_bailey_note20_test", viewModel.currentUserUid.value)
            viewModel._currentUserUid.value = null
            GlobalDrawerController.openLeftNavDrawer()

            viewModel.openCloudBackupVault(activeIdentityHint = verifiedIdentity)
            assertFalse(GlobalDrawerController.isLeftNavDrawerOpen.value)
            assertEquals(Screen.CloudBackupVault, viewModel.currentScreen.value)
            assertEquals("uid_bailey_note20_test", viewModel.currentUserUid.value)
            assertEquals("teammate@example.com", viewModel.currentUserEmail.value)
            assertEquals("Gemi Workbench", viewModel.currentUserDisplayName.value)

            // Opening CloudBackupVault again without passing a hint preserves existing signed-in UID (never logs out)
            viewModel.openCloudBackupVault()
            assertEquals("uid_bailey_note20_test", viewModel.currentUserUid.value)

            // Navigating back from Cloud Vault returns cleanly to Home
            val backTarget = viewModel.navigateBackFromCloudBackupVault()
            assertEquals(Screen.Home, backTarget)
            assertEquals("uid_bailey_note20_test", viewModel.currentUserUid.value)
        } finally {
            viewModel.cleanShutdown(null)
        }

        // Verify Drawer Cloud Vault entry routes to openCloudBackupVault without signing out,
        // and both Drawer Sign Out and CloudBackupVault Sign Out require explicit confirmation dialog
        var cloudVaultOpenedCount = 0
        var tasksOpenedCount = 0
        var nexusOpenedCount = 0
        var vaultSignOutConfirmedCount = 0
        var isDrawerOpen by mutableStateOf(true)

        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            GeminiWakeTheme {
                Box(modifier = Modifier.size(412.dp, 915.dp)) {
                    CloudBackupVaultScreen(
                        cloudChats = emptyList(),
                        cloudMessages = emptyList(),
                        localChats = emptyList(),
                        userEmail = "teammate@example.com",
                        userDisplayName = "Gemi Workbench",
                        cloudSyncStatus = "Offline cache active (Cloud sync paused)",
                        isCloudOperationInProgress = false,
                        cloudVaultStatusMessage = null,
                        onBack = {},
                        onSyncNow = {},
                        onSignOut = { vaultSignOutConfirmedCount += 1 },
                        onRestoreToDevice = {},
                        onDeleteFromCloud = {},
                        isSignedIn = true,
                        onReauthenticate = {}
                    )
                    MainLeftNavigationSidePanel(
                        isOpen = isDrawerOpen,
                        currentScreen = Screen.Home,
                        activeChatId = null,
                        onNavigate = {},
                        onQuitExit = {},
                        onDismiss = {},
                        signedInEmailOverride = "teammate@example.com",
                        onOpenCloudBackupVault = { cloudVaultOpenedCount += 1 },
                        onOpenNexusWorkspace = { nexusOpenedCount += 1 },
                        onOpenTasksWindow = { tasksOpenedCount += 1 }
                    )
                }
            }
        }
        composeTestRule.waitForIdle()

        // 1. Drawer entries for Nexus Workspace, Google Tasks, and Cloud Backup Vault scroll into view & fire cleanly
        composeTestRule.onNodeWithTag("side_nav_nexus_workspace").performScrollTo().performClick()
        composeTestRule.onNodeWithTag("side_nav_google_tasks").performScrollTo().performClick()
        composeTestRule.onNodeWithTag("side_nav_cloud_vault").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        assertEquals(1, nexusOpenedCount)
        assertEquals(1, tasksOpenedCount)
        assertEquals(1, cloudVaultOpenedCount)
        assertEquals(0, vaultSignOutConfirmedCount)

        // 2. Tapping side_panel_google_sign_out_button opens confirmation dialog instead of logging out immediately
        composeTestRule.onNodeWithTag("side_panel_google_sign_out_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("confirm_sign_out_dialog").assertIsDisplayed()
        composeTestRule.onNodeWithTag("cancel_sign_out_button").performClick()
        composeTestRule.waitForIdle()

        // Close drawer scrim so CloudBackupVaultScreen underneath is directly interactive
        isDrawerOpen = false
        composeTestRule.waitForIdle()

        // 3. CloudBackupVaultScreen shows non-destructive Retry Sync / Refresh Auth banner when paused
        //    and gates cloud_vault_sign_out_button behind confirmation dialog
        composeTestRule.onNodeWithTag("cloud_vault_reauth_banner").assertIsDisplayed()
        composeTestRule.onNodeWithTag("cloud_vault_sign_out_button").performClick()
        composeTestRule.waitForIdle()
        assertEquals(0, vaultSignOutConfirmedCount)
        composeTestRule.onNodeWithTag("cloud_vault_confirm_sign_out_dialog").assertIsDisplayed()
        composeTestRule.onNodeWithTag("cloud_vault_confirm_sign_out_button").performClick()
        composeTestRule.waitForIdle()
        assertEquals(1, vaultSignOutConfirmedCount)
    }

    @Test
    fun workstream1_manualMode_neverEntersPassiveListening_afterContinuationOrSettle() {
        val viewModel = MainViewModel(app, SavedStateHandle())
        try {
            val coordinator = viewModel.speechRecognitionCoordinator
            // Ensure Hands-Free Radar is OFF (Manual Mode)
            viewModel._isHandsFreeActive.value = false
            assertEquals(
                com.example.voice.SpeechRecognitionCoordinator.SpeechLoopUiState.PAUSED_OR_IDLE,
                coordinator.computeCurrentSpeechLoopUiState()
            )

            // Start dictation: state must be DICTATING
            coordinator.setInChatDictationMode(true)
            assertEquals(
                com.example.voice.SpeechRecognitionCoordinator.SpeechLoopUiState.DICTATING,
                coordinator.computeCurrentSpeechLoopUiState()
            )

            // When dictation finishes, state must return to PAUSED_OR_IDLE, NEVER PASSIVE_LISTENING
            coordinator.setInChatDictationMode(false)
            assertEquals(
                com.example.voice.SpeechRecognitionCoordinator.SpeechLoopUiState.PAUSED_OR_IDLE,
                coordinator.computeCurrentSpeechLoopUiState()
            )
        } finally {
            viewModel.cleanShutdown(null)
        }
    }

    @Test
    fun workstream2_spokenSendTriggerAndSilenceFloorEnforcement() {
        // 1. Spoken send trigger detection
        assertTrue(com.example.voice.AudioCommandSanitizer.containsSendTrigger("Here is my question send"))
        assertTrue(com.example.voice.AudioCommandSanitizer.containsSendTrigger("send message"))
        assertFalse(com.example.voice.AudioCommandSanitizer.containsSendTrigger("sending a letter to my friend"))

        // 2. Silence threshold >= 2500ms runtime floor enforcement
        val viewModel = MainViewModel(app, SavedStateHandle())
        try {
            val coordinator = viewModel.speechRecognitionCoordinator
            val effectiveMs = coordinator.resolveEffectiveDictationSilenceFinalizeMs()
            assertTrue("Dictation silence finalize threshold must clamp >= 2500ms", effectiveMs >= 2500L)
        } finally {
            viewModel.cleanShutdown(null)
        }
    }

    @Test
    fun workstream4_inChatAcousticWarningBanner_deterministicDismissAndAutoDismiss() {
        val viewModel = MainViewModel(app, SavedStateHandle())
        try {
            val vaultManager = com.example.profile.AcousticProfileVaultManager
            vaultManager.resetStateForTest()
            vaultManager.setChatSessionActive(true)

            // Publish notice
            vaultManager.publishInChatBanner(
                com.example.profile.InChatAcousticWarningBannerState.AutoSwapNotice(
                    eventId = 101L,
                    fromSlot = com.example.profile.AcousticProfileSlot.AUTO_QUIET,
                    toSlot = com.example.profile.AcousticProfileSlot.AUTO_NOISY,
                    message = "Auto-switched to Auto-Noisy profile",
                    autoDismissMs = 6000L,
                    createdAtMs = System.currentTimeMillis()
                )
            )
            assertEquals(101L, vaultManager.inChatWarningBanner.value?.eventId)

            // Deterministic dismiss via viewModel
            viewModel.dismissInChatAcousticWarningBanner()
            assertEquals(null, vaultManager.inChatWarningBanner.value)
            assertTrue(vaultManager.isManuallyDismissedBySession)

            // Subsequent emissions suppressed during the session
            vaultManager.publishInChatBanner(
                com.example.profile.InChatAcousticWarningBannerState.LowConfidenceWarning(
                    eventId = 102L,
                    targetSlot = com.example.profile.AcousticProfileSlot.AUTO_NOISY,
                    currentConfidence = 0.5f,
                    message = "Needs calibration",
                    pinned = true,
                    createdAtMs = System.currentTimeMillis()
                )
            )
            assertEquals(null, vaultManager.inChatWarningBanner.value)
        } finally {
            viewModel.cleanShutdown(null)
        }
    }

    @Test
    fun workstream5_stalledTurnRecovery_reloadResetsLocksWithoutClearingThread() {
        val viewModel = MainViewModel(app, SavedStateHandle())
        try {
            val coordinator = viewModel.speechRecognitionCoordinator
            // Simulate a stalled turn with locks set
            viewModel._isGenerating.value = true
            viewModel._errorMessage.value = "Network timed out"
            coordinator.setProcessingState(true)
            coordinator.setHandsFreeSuspendedForStopSendOrTts(true, "test_stalled")

            // Invoke reloadLastResponse
            viewModel.reloadLastResponse(1L)

            // Verify locks are reset
            assertFalse(viewModel.isGenerating.value)
            assertEquals(null, viewModel.errorMessage.value)
            assertFalse(coordinator.isProcessing)
            assertFalse(coordinator.isHandsFreeSuspendedForStopSendOrTts)
        } finally {
            viewModel.cleanShutdown(null)
        }
    }

    @Test
    fun workstream6_largePastedText_autoStagedAndDispatchedCleanly() {
        val viewModel = MainViewModel(app, SavedStateHandle())
        try {
            val largeText = "A".repeat(15_000)
            viewModel.stagePastedText(largeText)
            assertEquals(15_000, viewModel.stagedPastedText.value?.length)

            // Clearing staged text
            viewModel.clearStagedPastedText()
            assertEquals(null, viewModel.stagedPastedText.value)

            // Re-stage and verify sendMessage consumes staged text without locking
            viewModel.stagePastedText(largeText)
            viewModel.sendMessage(
                chatId = 1L,
                text = "Summarize this log",
                triggeredByWakeWord = false
            )
            assertEquals(null, viewModel.stagedPastedText.value)
        } finally {
            viewModel.cleanShutdown(null)
        }
    }
}

@androidx.compose.runtime.Composable
private fun ColumnHostForMultiWindowTest(
    nexusVm: NexusWorkspaceViewModel,
    coordinator: SpeechRecognitionCoordinator,
    onTasksBack: () -> Unit
) {
    androidx.compose.foundation.layout.Column {
        // Transitional 24dp x 24dp split-window animation frame: must not crash
        Box(modifier = Modifier.size(24.dp, 24.dp)) {
            NexusWorkspaceOverlay(
                nexusViewModel = nexusVm,
                speechCoordinator = coordinator
            )
        }
        // Narrow 200dp x 260dp docked split-window frame (< 280dp / < 320dp): must clamp cleanly without coerceIn crash
        Box(modifier = Modifier.size(200.dp, 260.dp)) {
            NexusWorkspaceOverlay(
                nexusViewModel = nexusVm,
                speechCoordinator = coordinator
            )
        }
        // Full Bailey tablet TasksWindowScreen host
        Box(modifier = Modifier.size(800.dp, 640.dp)) {
            TasksWindowScreen(onNavigateBack = onTasksBack)
        }
    }
}
