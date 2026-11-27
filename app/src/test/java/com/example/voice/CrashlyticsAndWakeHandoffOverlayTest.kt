package com.example.voice

import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.os.Looper
import android.speech.SpeechRecognizer
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.test.core.app.ApplicationProvider
import com.example.BuildConfig
import com.example.ui.*
import com.example.ui.MainViewModel
import com.example.ui.components.SettingsDiagnosticsTabContent
import com.example.ui.components.WakeHandoffStage
import com.example.ui.components.WakeHandoffVisualState
import com.example.ui.components.WakeWordHandoffOverlay
import com.example.ui.diagnostics.UiRoutingDiagnosticScanner
import com.example.ui.theme.AppTheme
import com.example.ui.theme.GeminiWakeTheme
import com.example.util.AppSettingsManager
import com.example.util.VoiceCrashlyticsMonitor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * End-to-end Robolectric verification suite on the Samsung Galaxy Note 20 5G (`SM-N981U`,
 * `w412dp-h915dp-xxhdpi`, SDK 34) covering:
 * 1. `versionCode = 44` / `versionName = "44.0"` and Play Console manifest hygiene (`AD_ID` removal).
 * 2. `VoiceCrashlyticsMonitor` telemetry across `SpeechRecognitionCoordinator` hardware/binder errors,
 *    `VoiceCommandDispatcher` runtime exceptions, verbose breadcrumbs, and Settings opt-out toggles.
 * 3. `SettingsDiagnosticsTabContent` Crashlytics stability card, `>= 48dp` interactive targets, and
 *    manual non-fatal probe recording.
 * 4. `WakeWordHandoffOverlay` Dynamic AMOLED 2X edge pulse + floating top pill, custom wake badge,
 *    live stage progression (`DETECTED` -> `ROUTING_HANDOFF` -> `MIC_READY`), auto-hide when mic opens,
 *    and `CALIBRATION_ONLY` `"Open Chat"` quick action.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class CrashlyticsAndWakeHandoffOverlayTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        AppSettingsManager.ensureInitialized(context)
        VoiceCrashlyticsMonitor.clearSessionMirror(resetTogglesForTesting = true)
        VoiceCrashlyticsMonitor.setCollectionEnabled(context, true)
        VoiceCrashlyticsMonitor.setVerboseVoiceLogsEnabled(context, true)
        VoiceCrashlyticsMonitor.clearSessionMirror(resetTogglesForTesting = false)
    }

    @After
    fun tearDown() {
        composeTestRule.mainClock.autoAdvance = true
        VoiceCrashlyticsMonitor.setCollectionEnabled(context, true)
        VoiceCrashlyticsMonitor.setVerboseVoiceLogsEnabled(context, true)
        VoiceCrashlyticsMonitor.clearSessionMirror(resetTogglesForTesting = false)
    }

    @Test
    fun version34AndManifestHygiene_areConfiguredForPlayPublishing() {
        assertEquals("com.aistudio.geminiwake.vztrkq", BuildConfig.APPLICATION_ID)
        assertEquals(59, BuildConfig.VERSION_CODE)
        assertEquals("58.1", BuildConfig.VERSION_NAME)

        val pkgInfo = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS
        )
        val requestedPermissions = pkgInfo.requestedPermissions?.toSet().orEmpty()
        assertFalse(
            "AD_ID must remain stripped even with Firebase Crashlytics integrated",
            requestedPermissions.contains("com.google.android.gms.permission.AD_ID")
        )

        val routeReport = UiRoutingDiagnosticScanner.runFullAudit()
        assertTrue("All UI routes and >=48dp touch targets must pass", routeReport.allPassed)
        assertTrue(
            routeReport.checks.any { it.checkId == "wake_handoff_dismiss_button" }
        )
        assertTrue(
            routeReport.checks.any { it.checkId == "settings_crashlytics_collection_switch" }
        )
    }

    @Test
    fun voiceCrashlyticsMonitor_capturesCoordinatorAnomalies_dispatcherExceptions_andRespectsSettingsToggles() {
        VoiceCrashlyticsMonitor.initialize(context)
        val initialSnapshot = VoiceCrashlyticsMonitor.telemetrySnapshot.value
        assertEquals("59", initialSnapshot.customKeys["app_version_code"])
        assertEquals("58.1", initialSnapshot.customKeys["app_version_name"])

        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val coordinator = SpeechRecognitionCoordinator(
            context = context,
            scope = testScope,
            autoStartOnWindowFocus = false
        )
        try {
            // 1. Non-silence SpeechRecognizer hardware error (ERROR_AUDIO = 3) records non-fatal anomaly + custom key
            coordinator.recognitionListener.onError(SpeechRecognizer.ERROR_AUDIO)

            val afterSrError = VoiceCrashlyticsMonitor.telemetrySnapshot.value
            assertEquals("ERROR_AUDIO(3)", afterSrError.customKeys["last_sr_error"])
            assertEquals(1, afterSrError.recordedNonFatalCount)
            assertEquals("SpeechRecognitionCoordinator", afterSrError.recentNonFatals.first().component)
            assertTrue(afterSrError.recentNonFatals.first().operation.contains("ERROR_AUDIO"))
            assertTrue("Expected sanitized SR:* breadcrumbs", afterSrError.recordedBreadcrumbCount > 0)

            // 2. VoiceCommandDispatcher runtime exception in callback is captured before rethrowing
            val dispatcher = VoiceCommandDispatcher(coordinator)
            val failingCallbacks = object : VoiceCommandDispatcher.Callbacks {
                override fun onNavigateToScreen(
                    destination: VoiceScreenDestination,
                    rawTranscript: String
                ): Boolean {
                    throw IllegalStateException("Simulated navigation binder fault on SM-N981U")
                }

                override fun onSelectCategoryFilter(
                    category: String?,
                    displayLabel: String,
                    rawTranscript: String
                ): Boolean = false

                override fun onClearChatHistory(targetChatId: Long?): Boolean = false
                override fun onReadLastReply(targetChatId: Long?): Boolean = false
                override fun onSetChatPinned(targetChatId: Long?, pinned: Boolean): Boolean = false
                override fun onSetThemeMode(theme: AppTheme, label: String): Boolean = false
                override fun onSetThemePalette(
                    paletteId: String,
                    backgroundStyle: String,
                    primaryHex: String,
                    label: String
                ): Boolean = false

                override fun onOpenExternalUrl(urlOrQuery: String, rawTranscript: String): Boolean = false
                override fun onCommandCompletedAndRearm(action: VoiceCommandAction, reason: String) {}
            }

            try {
                dispatcher.executeAction(
                    action = VoiceCommandAction.NavigateToScreen(
                        destination = VoiceScreenDestination.SETTINGS_DIAGNOSTICS,
                        rawTranscript = "open diagnostics"
                    ),
                    targetChatId = 42L,
                    callbacks = failingCallbacks
                )
                fail("Expected IllegalStateException to propagate after Crashlytics capture")
            } catch (expected: IllegalStateException) {
                assertTrue(expected.message!!.contains("SM-N981U"))
            }

            val afterDispatcherError = VoiceCrashlyticsMonitor.telemetrySnapshot.value
            assertEquals(2, afterDispatcherError.recordedNonFatalCount)
            assertEquals("NavigateToScreen", afterDispatcherError.customKeys["last_voice_command_action"])
            assertEquals("VoiceCommandDispatcher", afterDispatcherError.recentNonFatals.first().component)
            assertEquals("IllegalStateException", afterDispatcherError.recentNonFatals.first().exceptionClass)

            // 3. Disabling Crashlytics collection via Settings toggle suppresses further non-fatals & breadcrumbs
            val countBeforeDisable = afterDispatcherError.recordedNonFatalCount
            val crumbsBeforeDisable = afterDispatcherError.recordedBreadcrumbCount
            VoiceCrashlyticsMonitor.setCollectionEnabled(context, false)
            assertFalse(AppSettingsManager.isCrashlyticsCollectionEnabled(context))

            VoiceCrashlyticsMonitor.logVoiceBreadcrumb("SHOULD_SKIP", "Opted out")
            VoiceCrashlyticsMonitor.recordVoiceAnomaly("WakeWordVoiceService", "test_skip", "Should not record")
            assertNull(VoiceCrashlyticsMonitor.recordTestNonFatalDiagnostic("SM-N981U"))

            val afterOptOut = VoiceCrashlyticsMonitor.telemetrySnapshot.value
            assertEquals(countBeforeDisable, afterOptOut.recordedNonFatalCount)
            assertEquals(crumbsBeforeDisable, afterOptOut.recordedBreadcrumbCount)

            // 4. Re-enabling collection restores manual verification probe recording
            VoiceCrashlyticsMonitor.setCollectionEnabled(context, true)
            val probe = VoiceCrashlyticsMonitor.recordTestNonFatalDiagnostic("Samsung SM-N981U")
            assertNotNull(probe)
            assertEquals("SettingsDiagnostics", probe!!.component)
            assertEquals(countBeforeDisable + 1, VoiceCrashlyticsMonitor.telemetrySnapshot.value.recordedNonFatalCount)
        } finally {
            coordinator.destroy()
            testScope.cancel()
        }
    }

    @Test
    fun settingsDiagnosticsTab_rendersCrashlyticsCard_togglesCollection_andRecordsTestProbe_with48dpTargets() {
        val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            activityController.get().setContent {
                GeminiWakeTheme(appTheme = AppTheme.DARK) {
                    SettingsDiagnosticsTabContent()
                }
            }
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("settings_diagnostics_tab_content")
                .performScrollToNode(hasTestTag("settings_diagnostics_crashlytics_card"))
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("settings_diagnostics_crashlytics_card").assertIsDisplayed()
            composeTestRule.onNodeWithTag("settings_crashlytics_status_badge")
                .assertTextEquals("ACTIVE")

            val switchBounds = composeTestRule.onNodeWithTag("settings_crashlytics_collection_switch")
                .assertIsOn()
                .getUnclippedBoundsInRoot()
            assertTrue(
                "Crashlytics collection switch must meet >=48dp touch target (${switchBounds.width} x ${switchBounds.height})",
                switchBounds.width >= 48.dp && switchBounds.height >= 48.dp
            )

            // Scroll so bottom buttons of Crashlytics card are fully visible on 412x915dp
            composeTestRule.onNodeWithTag("settings_diagnostics_tab_content")
                .performScrollToNode(hasTestTag("diagnostics_crashlytics_test_nonfatal_button"))
            composeTestRule.waitForIdle()

            val probeBtnBounds = composeTestRule.onNodeWithTag("diagnostics_crashlytics_test_nonfatal_button")
                .getUnclippedBoundsInRoot()
            assertTrue(
                "Test Non-Fatal button must meet >=48dp touch target (${probeBtnBounds.width} x ${probeBtnBounds.height})",
                probeBtnBounds.width >= 48.dp && probeBtnBounds.height >= 48.dp
            )

            // Verify structured coroutine CancellationException is strictly ignored and never reported as a crash/non-fatal
            val countBeforeCancelCheck = VoiceCrashlyticsMonitor.telemetrySnapshot.value.recordedNonFatalCount
            VoiceCrashlyticsMonitor.recordVoiceException(
                component = "WakeWordVoiceService",
                operation = "observeWakeWordRepository",
                throwable = kotlinx.coroutines.CancellationException("Normal service scope shutdown")
            )
            assertEquals(
                "CancellationException must never be reported as a Crashlytics non-fatal",
                countBeforeCancelCheck,
                VoiceCrashlyticsMonitor.telemetrySnapshot.value.recordedNonFatalCount
            )

            // Clear session mirror via UI button first, then record test non-fatal diagnostic probe
            composeTestRule.onNodeWithTag("diagnostics_crashlytics_clear_button").performClick()
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("diagnostics_crashlytics_counts_text")
                .assertTextContains("Non-Fatal Events: 0", substring = true)

            composeTestRule.onNodeWithTag("diagnostics_crashlytics_test_nonfatal_button").performClick()
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("diagnostics_crashlytics_counts_text")
                .assertTextContains("Non-Fatal Events: 1", substring = true)
            composeTestRule.onNodeWithTag("diagnostics_crashlytics_last_nonfatal_text")
                .assertTextContains("SettingsDiagnostics::manual_verification_probe", substring = true)

            // Toggle collection OFF and verify PAUSED badge + persisted AppSettingsManager state
            composeTestRule.onNodeWithTag("settings_crashlytics_collection_switch").performClick()
            composeTestRule.waitForIdle()

            assertFalse(AppSettingsManager.isCrashlyticsCollectionEnabled(context))
            composeTestRule.onNodeWithTag("settings_crashlytics_collection_switch").assertIsOff()
            composeTestRule.onNodeWithTag("settings_crashlytics_status_badge")
                .assertTextEquals("PAUSED")
        } finally {
            activityController.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun wakeWordHandoffOverlay_rendersCustomWakeBadge_progressesStages_autoHidesWhenMicOpens_andSupportsCalibrationAction() {
        val application = ApplicationProvider.getApplicationContext<Application>()
        val mainViewModel = MainViewModel(application)

        // 1. Verify MainViewModel custom wake detection + live handoff stage state machine + auto-hide when mic opens
        assertTrue(mainViewModel.isCustomWakePhrase("Hey Nova"))
        assertFalse(mainViewModel.isCustomWakePhrase("Hey Gemini"))

        mainViewModel.triggerWakeHandoffVisualIndicator(
            matchedPhrase = "Hey Nova",
            targetChatId = 7L,
            targetChatTitle = "Galaxy Workbench",
            initialStage = WakeHandoffStage.DETECTED
        )
        val detectedState = mainViewModel.wakeHandoffVisualState.value
        assertNotNull(detectedState)
        assertEquals("Hey Nova", detectedState!!.matchedPhrase)
        assertTrue(detectedState.isCustomWakeWord)
        assertEquals(WakeHandoffStage.DETECTED, detectedState.stage)
        assertEquals("DETECTED", VoiceCrashlyticsMonitor.telemetrySnapshot.value.customKeys["wake_handoff_stage"])

        mainViewModel.updateWakeHandoffVisualStage(stage = WakeHandoffStage.ROUTING_HANDOFF)
        assertEquals(WakeHandoffStage.ROUTING_HANDOFF, mainViewModel.wakeHandoffVisualState.value?.stage)

        // Simulate in-chat SpeechRecognizer opening the mic -> transitions to MIC_READY then auto-hides after 650ms
        mainViewModel.notifyWakeHandoffMicOpened()
        assertEquals(WakeHandoffStage.MIC_READY, mainViewModel.wakeHandoffVisualState.value?.stage)

        Shadows.shadowOf(Looper.getMainLooper()).idleFor(
            Duration.ofMillis(MainViewModel.WAKE_HANDOFF_MIC_READY_AUTO_HIDE_MS + 150L)
        )
        assertNull(
            "Wake-word handoff indicator must auto-hide cleanly once mic opens",
            mainViewModel.wakeHandoffVisualState.value
        )
        assertEquals("IDLE", VoiceCrashlyticsMonitor.telemetrySnapshot.value.customKeys["wake_handoff_stage"])

        // 2. Verify Compose UI rendering on 412x915dp Note 20 5G viewport (manual clock for infinite AMOLED pulse)
        composeTestRule.mainClock.autoAdvance = false
        var uiState by mutableStateOf<WakeHandoffVisualState?>(
            WakeHandoffVisualState(
                eventId = 101L,
                matchedPhrase = "Hey Nova",
                isCustomWakeWord = true,
                targetChatId = 7L,
                targetChatTitle = "Galaxy Workbench",
                stage = WakeHandoffStage.DETECTED
            )
        )
        var openedTargetChatId: Long? = null
        var dismissedCount = 0

        val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            activityController.get().setContent {
                GeminiWakeTheme(appTheme = AppTheme.DARK) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        WakeWordHandoffOverlay(
                            handoffState = uiState,
                            liveRmsDb = 6.5f,
                            onDismiss = {
                                dismissedCount++
                                uiState = null
                            },
                            onOpenTargetChat = { chatId ->
                                openedTargetChatId = chatId
                                uiState = null
                            }
                        )
                    }
                }
            }
            composeTestRule.mainClock.advanceTimeBy(300L)

            composeTestRule.onNodeWithTag("wake_word_handoff_overlay").assertIsDisplayed()
            composeTestRule.onNodeWithTag("wake_handoff_edge_pulse_canvas").assertIsDisplayed()
            composeTestRule.onNodeWithTag("wake_handoff_floating_pill").assertIsDisplayed()
            composeTestRule.onNodeWithTag("wake_handoff_badge_text", useUnmergedTree = true)
                .assertTextEquals("CUSTOM WAKE")
            composeTestRule.onNodeWithTag("wake_handoff_phrase_text", useUnmergedTree = true)
                .assertTextEquals("\"Hey Nova\"")
            composeTestRule.onNodeWithTag("wake_handoff_target_chat_text", useUnmergedTree = true)
                .assertTextEquals("→ Galaxy Workbench")
            composeTestRule.onNodeWithTag("wake_handoff_stage_text", useUnmergedTree = true)
                .assertTextContains("1/3 • Wake Word Detected", substring = true)

            val pillBounds = composeTestRule.onNodeWithTag("wake_handoff_floating_pill")
                .getUnclippedBoundsInRoot()
            assertTrue(
                "Floating pill must fit cleanly within 412dp Note 20 5G width (got ${pillBounds.width})",
                pillBounds.width <= 396.dp
            )

            val dismissBounds = composeTestRule.onNodeWithTag("wake_handoff_dismiss_button")
                .getUnclippedBoundsInRoot()
            assertTrue(
                "Dismiss button must meet >=48dp touch target (${dismissBounds.width} x ${dismissBounds.height})",
                dismissBounds.width >= 48.dp && dismissBounds.height >= 48.dp
            )

            // Advance through live stages to CALIBRATION_ONLY and verify "Open Chat" CTA
            uiState = uiState?.copy(stage = WakeHandoffStage.ROUTING_HANDOFF)
            composeTestRule.mainClock.advanceTimeBy(150L)
            composeTestRule.onNodeWithTag("wake_handoff_stage_text", useUnmergedTree = true)
                .assertTextContains("2/3 • Releasing Spotter", substring = true)

            uiState = uiState?.copy(stage = WakeHandoffStage.CALIBRATION_ONLY)
            composeTestRule.mainClock.advanceTimeBy(150L)
            val openChatBounds = composeTestRule.onNodeWithTag("wake_handoff_open_chat_button")
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
            assertTrue(
                "Open Chat button must meet >=48dp touch target (${openChatBounds.width} x ${openChatBounds.height})",
                openChatBounds.width >= 48.dp && openChatBounds.height >= 48.dp
            )

            composeTestRule.onNodeWithTag("wake_handoff_open_chat_button").performClick()
            composeTestRule.mainClock.advanceTimeBy(350L)
            assertEquals(7L, openedTargetChatId)
            assertEquals(
                0,
                composeTestRule.onAllNodesWithTag("wake_handoff_floating_pill").fetchSemanticsNodes().size
            )
        } finally {
            composeTestRule.mainClock.autoAdvance = true
            activityController.pause().stop().destroy()
            runCatching { mainViewModel.dismissWakeHandoffVisualIndicator() }
            runCatching { mainViewModel.cleanShutdown(null) }
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
