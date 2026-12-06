package com.example

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.ResolveInfo
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.browser.customtabs.CustomTabsService
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.example.data.firebase.FirestoreChatDoc
import com.example.haptics.HapticLightPreferenceRepository
import com.example.ui.MainViewModel
import com.example.ui.cleanShutdown
import com.example.ui.components.DeskStandAmbientRadarDock
import com.example.ui.screens.CloudBackupVaultScreen
import com.example.ui.theme.AppTheme
import com.example.ui.theme.GeminiWakeTheme
import com.example.util.InAppBrowserBridge
import com.example.util.InAppBrowserLaunchMode
import com.example.util.InAppBrowserLauncher
import com.example.util.NetworkConnectionState
import com.example.voice.AudioStateMediator
import com.example.voice.ServiceRecognitionState
import com.example.voice.SpeechRecognitionCoordinator
import com.example.voice.VoiceActivityPhase
import com.example.voice.VoiceActivityStateResolver
import com.example.voice.WakeWordVoiceService
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class TabletAndNote20ConsoleFixesTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var app: Application
    private lateinit var context: Context

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        context = app
        Shadows.shadowOf(app).grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        AudioStateMediator.resetForTest()
        HapticLightPreferenceRepository.resetForTest()
        WakeWordVoiceService.lastSameProcessServiceAudioFocusRequestEpochMs = 0L
        WakeWordVoiceService.lastSameProcessSpeechRecognizerStartEpochMs = 0L
        WakeWordVoiceService.setExternalSpeechRecognizerActive(false, cancelPendingCoordinatorTimers = false)
        WakeWordVoiceService.isForegroundCoordinatorListening = false
        WakeWordVoiceService.isForegroundCoordinatorOwningMic = false
    }

    @After
    fun tearDown() {
        WakeWordVoiceService.lastSameProcessServiceAudioFocusRequestEpochMs = 0L
        WakeWordVoiceService.lastSameProcessSpeechRecognizerStartEpochMs = 0L
        WakeWordVoiceService.setExternalSpeechRecognizerActive(false, cancelPendingCoordinatorTimers = false)
        WakeWordVoiceService.isForegroundCoordinatorListening = false
        WakeWordVoiceService.isForegroundCoordinatorOwningMic = false
        AudioStateMediator.resetForTest()
        HapticLightPreferenceRepository.resetForTest()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-xhdpi")
    fun compactRadarDock_renders38dpHorizontalStripWithRouteSlotAndToggle() {
        var toggled = 0
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
                GeminiWakeTheme(appTheme = AppTheme.DARK) {
                    DeskStandAmbientRadarDock(
                        visible = true,
                        isHandsFreeRadarActive = true,
                        isEngineListening = true,
                        audioRmsDb = -28f,
                        activeAcousticSlot = "AUTO_QUIET",
                        activeWakePhrase = "Hey Gemini",
                        onToggleRadar = { toggled++ },
                        onInstantBargeIn = {}
                    )
                }
            }
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("desk_stand_ambient_radar_dock")
                .assertIsDisplayed()
                .assertHeightIsEqualTo(38.dp)
            composeTestRule.onNodeWithTag("desk_stand_radar_pulse_dot").assertIsDisplayed()
            composeTestRule.onNodeWithTag("desk_stand_wake_and_route_text")
                .assertIsDisplayed()
                .assertTextContains("BUILTIN • AUTO_QUIET", substring = true)
            composeTestRule.onNodeWithTag("desk_stand_toggle_radar_button")
                .assertIsDisplayed()
                .performClick()
            assertEquals(1, toggled)
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun audioFocusContention_gboardTransientAndCanDuckYieldToPausedContentionAndResumeAfter150ms() {
        // Verify WakeWordVoiceService no longer ignores external transient loss simply because coordinator owns mic
        WakeWordVoiceService.setExternalSpeechRecognizerActive(true, cancelPendingCoordinatorTimers = false)
        WakeWordVoiceService.isForegroundCoordinatorOwningMic = true
        WakeWordVoiceService.lastSameProcessServiceAudioFocusRequestEpochMs = 0L
        assertFalse(
            "External transient audio focus loss must NOT be suppressed as a same-process bounce",
            WakeWordVoiceService.isSameProcessAudioFocusBounce(System.currentTimeMillis())
        )

        val viewModel = MainViewModel(app, SavedStateHandle())
        try {
            val coordinator = viewModel.speechRecognitionCoordinator
            assertEquals(150L, SpeechRecognitionCoordinator.AUDIOFOCUS_GAIN_REARM_DEBOUNCE_MS)

            coordinator.startDictation(userInitiated = true)
            coordinator.recognitionListener.onReadyForSpeech(android.os.Bundle())
            assertTrue(coordinator.isInChatDictationMode)
            assertTrue(coordinator.isListening.value)

            // Gboard voice input grabs mic -> AUDIOFOCUS_LOSS_TRANSIENT (-2)
            coordinator.handleAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            assertTrue(coordinator.isTransientAudioFocusLoss)
            assertFalse("Silence/restart loop must be cancelled on transient loss", coordinator.hasPendingRestart)
            assertFalse("Dictation must exit when external app locks mic", coordinator.isInChatDictationMode)
            assertFalse(coordinator.isListening.value)
            assertEquals(
                SpeechRecognitionCoordinator.SpeechLoopUiState.PAUSED_CONTENTION,
                coordinator.computeCurrentSpeechLoopUiState()
            )
            val pausedUiState = VoiceActivityStateResolver.resolve(
                serviceState = ServiceRecognitionState(),
                coordinatorLoopState = SpeechRecognitionCoordinator.SpeechLoopUiState.PAUSED_CONTENTION,
                isHandsFreeActive = true,
                isWakeManagerListening = false,
                isCoordinatorListening = false,
                isGenerating = false,
                isSleepMode = false,
                lowPowerModeEnabled = false,
                isInChatDictationActive = false,
                networkState = NetworkConnectionState.ONLINE_WIFI
            )
            assertEquals(VoiceActivityPhase.PAUSED, pausedUiState.phase)
            assertFalse(pausedUiState.isDictating)

            // AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK (-3) must also yield into PAUSED_CONTENTION
            coordinator.handleAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
            assertTrue(coordinator.isTransientAudioFocusLoss)
            assertEquals(
                SpeechRecognitionCoordinator.SpeechLoopUiState.PAUSED_CONTENTION,
                coordinator.computeCurrentSpeechLoopUiState()
            )

            // Re-enable continuous hands-free radar mode and confirm AUDIOFOCUS_GAIN debounces 150ms then resumes
            viewModel._isHandsFreeActive.value = true
            coordinator.handleAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
            assertFalse(coordinator.isTransientAudioFocusLoss)
            assertTrue(coordinator.hasPendingRestart)

            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(170L))
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertTrue(
                coordinator.traceHistory.value.any {
                    it.contains("stage=AUDIOFOCUS_GAIN_REARM_QUEUED") && it.contains("debounceMs=150")
                }
            )
        } finally {
            viewModel.cleanShutdown(null)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun inAppBrowser_routesViaCustomTabsByDefaultAndFormatsPageVisionOffMain() {
        val shadowPm = Shadows.shadowOf(context.packageManager)
        val shadowApp = Shadows.shadowOf(app)
        shadowApp.clearNextStartedActivities()

        val chromeResolve = ResolveInfo().apply {
            serviceInfo = ServiceInfo().apply {
                packageName = "com.android.chrome"
                name = "com.google.android.apps.chrome.CustomTabsConnectionService"
            }
        }
        shadowPm.addResolveInfoForIntent(
            Intent(CustomTabsService.ACTION_CUSTOM_TABS_CONNECTION),
            chromeResolve
        )

        val mode = InAppBrowserLauncher.openUrl(
            context = context,
            rawUrl = "https://developer.android.com/jetpack/compose",
            title = "Compose Docs"
        )
        assertEquals(InAppBrowserLaunchMode.CUSTOM_TABS, mode)
        assertNotNull(shadowApp.nextStartedActivity)

        val prefill = runBlocking {
            InAppBrowserBridge.buildPageVisionPrefillAsync(
                inspectionJson = JSONObject()
                    .put("title", "Compose Docs")
                    .put("url", "https://developer.android.com/jetpack/compose")
                    .put("visibleText", "Jetpack Compose   modern\n\n\n\ntoolkit"),
                fallbackUrl = "https://developer.android.com/jetpack/compose",
                fallbackTitle = "Fallback"
            )
        }
        assertTrue(prefill.contains("[PAGE VISION CONTEXT]"))
        assertTrue(prefill.contains("Title: Compose Docs"))
        assertTrue(prefill.contains("Jetpack Compose modern\n\ntoolkit"))
    }

    @Test
    fun cloudBackupVaultScreen_note20PortraitScrollsChatListAndPins48dpFooterAboveNavBar() {
        val sampleDocs = (1..8).map { idx ->
            FirestoreChatDoc(
                id = "doc_backup_$idx",
                userId = "uid_note20",
                localChatId = idx.toLong(),
                title = "Backup Session #$idx",
                wakeWord = "Hey Gemi $idx"
            )
        }
        val restoredTitles = mutableListOf<String>()
        var snapshotClicks = 0

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
                GeminiWakeTheme(appTheme = AppTheme.DARK) {
                    Box(modifier = Modifier.size(412.dp, 860.dp)) {
                        CloudBackupVaultScreen(
                            cloudChats = sampleDocs,
                            cloudMessages = emptyList(),
                            localChats = emptyList(),
                            userEmail = "note20@example.com",
                            userDisplayName = "Note 20 5G",
                            cloudSyncStatus = "Offline cache active (Cloud sync paused)",
                            isCloudOperationInProgress = false,
                            cloudVaultStatusMessage = null,
                            onBack = {},
                            onSyncNow = {},
                            onSignOut = {},
                            onRestoreToDevice = { restoredTitles.add(it.title) },
                            onDeleteFromCloud = {},
                            isSignedIn = true,
                            onReauthenticate = {},
                            onCreateSnapshot = { snapshotClicks++ }
                        )
                    }
                }
            }
            composeTestRule.waitForIdle()

            // Pinned action footer & 48dp+ primary buttons remain visible immediately at scroll 0
            composeTestRule.onNodeWithTag("cloud_vault_pinned_action_footer").assertIsDisplayed()
            composeTestRule.onNodeWithTag("cloud_vault_create_snapshot_button")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            assertEquals(1, snapshotClicks)

            composeTestRule.onNodeWithTag("cloud_vault_pinned_restore_button")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            assertEquals(listOf("Backup Session #1"), restoredTitles)

            // LazyColumn scrolls cleanly all the way down to the last chat backup & inline restore button
            composeTestRule.onNodeWithTag("cloud_vault_chats_list")
                .performScrollToNode(hasTestTag("restore_to_device_button_doc_backup_8"))
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("restore_to_device_button_doc_backup_8")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            assertEquals(listOf("Backup Session #1", "Backup Session #8"), restoredTitles)
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
