package com.example

import android.content.Context
import android.os.Looper
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.analytics.AnalyticsCategoryFilter
import com.example.analytics.AnalyticsTimeRange
import com.example.analytics.AnalyticsTriggerCategory
import com.example.analytics.AnalyticsTriggerEvent
import com.example.analytics.AssistantEngagementMetrics
import com.example.analytics.CommandHistoryRecord
import com.example.analytics.WakeAndCommandAnalyticsManager
import com.example.data.firebase.FirestoreKeywordDictionaryRuleDoc
import com.example.data.firebase.FirestoreWakeWordDoc
import com.example.data.model.SyncStatus
import com.example.data.model.WakeWord
import com.example.navigation.AppRouteRegistry
import com.example.navigation.NavigationBackStackState
import com.example.ui.SessionStatisticsUiState
import com.example.ui.components.AdaptiveSamplingSettingsCard
import com.example.ui.components.DiagnosticsCommandHistory20Card
import com.example.ui.components.MainLeftNavigationSidePanel
import com.example.ui.components.VoiceOutputSettingsCard
import com.example.ui.components.WakeWordScreenPulseAnimation
import com.example.ui.components.WaveformThemeSettingsCard
import com.example.ui.diagnostics.UiRoutingDiagnosticScanner
import com.example.ui.screens.AnalyticsDashboardScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.GeminiWakeTheme
import com.example.util.AdaptiveSamplingMode
import com.example.util.AppSettingsManager
import com.example.util.GemiReportFormat
import com.example.util.ListeningWaveformTheme
import com.example.util.MultiFormatReportExporter
import com.example.voice.HardwareShortcutConfig
import com.example.voice.HardwareShortcutManager
import com.example.voice.HardwareShortcutPreset
import com.example.voice.KeywordAppFunction
import com.example.voice.KeywordDictionaryRule
import com.example.voice.NeuralVoiceAudioConverter
import com.example.voice.TextToSpeechManager
import com.example.voice.WakeAndKeywordCloudSyncEngine
import com.example.voice.WakeWordVoiceService
import com.google.firebase.Timestamp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.util.Date

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class GemiUpgradeAndRoutingTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        WakeAndCommandAnalyticsManager.resetForTests()
        WakeAndCommandAnalyticsManager.clearAnalyticsEvents(context)
        WakeAndCommandAnalyticsManager.clearRecentCommandHistory(context)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    @After
    fun tearDown() {
        WakeAndCommandAnalyticsManager.resetForTests()
        WakeAndCommandAnalyticsManager.clearAnalyticsEvents(context)
        WakeAndCommandAnalyticsManager.clearRecentCommandHistory(context)
        WakeWordVoiceService.setAppInBackground(false)
        WakeWordVoiceService.setDeviceScreenInteractiveState(true)
        WakeWordVoiceService.setAdaptiveSamplingMode(AdaptiveSamplingMode.BALANCED_ADAPTIVE)
        AppSettingsManager.setTtsSpeechPitch(context, AppSettingsManager.DEFAULT_TTS_SPEECH_PITCH)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    // -------------------------------------------------------------------------
    // Track A: Typed Back-Stack & AppRouteRegistry
    // -------------------------------------------------------------------------

    @Test
    fun navigationBackStack_pushesDeduplicatesAndPopsDeterministically() {
        var stack = NavigationBackStackState()
        assertEquals(Screen.Home, stack.current)
        assertFalse(stack.canPop)

        stack = stack.navigateTo(Screen.Settings)
        assertEquals(Screen.Settings, stack.current)
        assertTrue(stack.canPop)

        // Duplicate push should be a no-op
        val same = stack.navigateTo(Screen.Settings)
        assertEquals(listOf(Screen.Home, Screen.Settings), same.entries)

        // Push deep settings child
        stack = stack.navigateTo(Screen.HapticManager)
        stack = stack.navigateTo(Screen.GeneralHapticElements)
        assertEquals(
            listOf(Screen.Home, Screen.Settings, Screen.HapticManager, Screen.GeneralHapticElements),
            stack.entries
        )

        // Stepping up via popBackStack unwinds one level at a time
        val (afterPop1, dest1) = stack.popBackStack()
        assertEquals(Screen.HapticManager, dest1)
        val (afterPop2, dest2) = afterPop1.popBackStack()
        assertEquals(Screen.Settings, dest2)
        val (afterPop3, dest3) = afterPop2.popBackStack()
        assertEquals(Screen.Home, dest3)
        assertFalse(afterPop3.canPop)

        // Switching directly between two chats replaces top Chat instead of accumulating chat stack
        val chatStack = NavigationBackStackState()
            .navigateTo(Screen.Chat(10L))
            .navigateTo(Screen.Chat(20L))
        assertEquals(listOf(Screen.Home, Screen.Chat(20L)), chatStack.entries)
    }

    @Test
    fun appRouteRegistry_resolvesRoutesGuardsAndOverlays() {
        assertEquals(Screen.AnalyticsDashboard, AppRouteRegistry.resolveRouteToScreen("analytics_dashboard"))
        assertEquals(Screen.AnalyticsDashboard, AppRouteRegistry.resolveRouteToScreen("analytics"))
        assertEquals(Screen.HapticManager, AppRouteRegistry.resolveRouteToScreen("settings/haptic_manager"))
        assertEquals(Screen.Chat(42L), AppRouteRegistry.resolveRouteToScreen("chat/42"))
        assertEquals("analytics_dashboard", AppRouteRegistry.canonicalRouteFor(Screen.AnalyticsDashboard))

        assertTrue(AppRouteRegistry.allowsAutomaticWakeChatJump(Screen.Home))
        assertTrue(AppRouteRegistry.allowsAutomaticWakeChatJump(Screen.Chat(1L)))
        assertFalse(AppRouteRegistry.allowsAutomaticWakeChatJump(Screen.Settings))
        assertFalse(AppRouteRegistry.allowsAutomaticWakeChatJump(Screen.AnalyticsDashboard))

        assertTrue(AppRouteRegistry.showsFloatingWakeOverlay(Screen.Home))
        assertTrue(AppRouteRegistry.showsFloatingWakeOverlay(Screen.History))
        assertFalse(AppRouteRegistry.showsFloatingWakeOverlay(Screen.Settings))
        assertFalse(AppRouteRegistry.showsFloatingWakeOverlay(Screen.AnalyticsDashboard))

        assertTrue(AppRoutes.isValidRoute(AppRoutes.ANALYTICS_DASHBOARD))
    }

    @Test
    fun uiRoutingDiagnosticScanner_passesAllAuditChecksIncludingUpgrades() {
        val report = UiRoutingDiagnosticScanner.runFullAudit(activeScreen = Screen.AnalyticsDashboard)
        assertTrue(
            "Expected full routing audit to pass but failed: ${report.checks.filter { !it.passed }}",
            report.allPassed
        )
        assertTrue(report.checks.any { it.checkId == "route_analytics_dashboard" && it.passed })
        assertTrue(report.checks.any { it.checkId == "tablet_navigation_rail" && it.passed })
        assertTrue(report.checks.any { it.checkId == "side_nav_analytics" && it.passed })
    }

    // -------------------------------------------------------------------------
    // #1 Hardware Keyboard Shortcuts
    // -------------------------------------------------------------------------

    @Test
    fun hardwareShortcutManager_matchesCombosAndPersistsJsonRoundTrip() {
        HardwareShortcutManager.applyPreset(context, HardwareShortcutPreset.CTRL_SPACE)
        val cfg = HardwareShortcutManager.getConfig(context)
        assertEquals("Ctrl + Space", cfg.formattedComboLabel())
        assertTrue(
            cfg.matchesKeyInputs(
                keyCode = KeyEvent.KEYCODE_SPACE,
                isCtrlPressed = true,
                isAltPressed = false,
                isShiftPressed = false,
                isMetaPressed = false
            )
        )
        assertFalse(
            cfg.matchesKeyInputs(
                keyCode = KeyEvent.KEYCODE_SPACE,
                isCtrlPressed = false,
                isAltPressed = false,
                isShiftPressed = false,
                isMetaPressed = false
            )
        )

        HardwareShortcutManager.applyPreset(context, HardwareShortcutPreset.F9)
        val f9Cfg = HardwareShortcutManager.getConfig(context)
        assertEquals("F9", f9Cfg.formattedComboLabel())
        assertTrue(
            f9Cfg.matchesKeyInputs(
                keyCode = KeyEvent.KEYCODE_F9,
                isCtrlPressed = false,
                isAltPressed = false,
                isShiftPressed = false,
                isMetaPressed = false
            )
        )

        val roundTripped = HardwareShortcutManager.fromJson(HardwareShortcutManager.toJson(f9Cfg))
        assertEquals(f9Cfg, roundTripped)
        assertTrue(HardwareShortcutConfig.isModifierOnlyKey(KeyEvent.KEYCODE_CTRL_LEFT))
        assertFalse(HardwareShortcutConfig.isModifierOnlyKey(KeyEvent.KEYCODE_SPACE))
    }

    // -------------------------------------------------------------------------
    // #2 & #5 Analytics Aggregation, Last 20 Command History, and 5-Format Export
    // -------------------------------------------------------------------------

    @Test
    fun analyticsManager_capsCommandHistoryAt20AndAggregatesMetrics() {
        val now = System.currentTimeMillis()
        for (i in 1..25) {
            WakeAndCommandAnalyticsManager.recordCommandExecution(
                context = context,
                commandText = "voice command $i",
                actionSummary = "Action $i",
                routeOrTarget = "chat/$i",
                matchedWakePhrase = "Hey Gemi",
                success = i % 5 != 0,
                timestampMs = now + i * 100L
            )
        }
        WakeAndCommandAnalyticsManager.recordWakeAttempt(
            context = context,
            phrase = "Hey Gemi",
            success = true,
            targetSummary = "Daily Notes",
            timestampMs = now + 5_000L
        )
        WakeAndCommandAnalyticsManager.recordWakeAttempt(
            context = context,
            phrase = "Hey Gemi",
            success = false,
            targetSummary = "Noise",
            timestampMs = now + 6_000L
        )

        val recent = WakeAndCommandAnalyticsManager.recent20Commands.value
        assertEquals(20, recent.size)
        assertEquals("voice command 25", recent.first().commandText)
        assertEquals("voice command 6", recent.last().commandText)

        val snapshotAll = WakeAndCommandAnalyticsManager.buildDashboardSnapshot(
            timeRange = AnalyticsTimeRange.ALL_TIME,
            categoryFilter = AnalyticsCategoryFilter.ALL
        )
        assertEquals(27, snapshotAll.totalAttempts)
        assertEquals("Hey Gemi", snapshotAll.topWakePhrase)

        val wakeOnly = WakeAndCommandAnalyticsManager.buildDashboardSnapshot(
            timeRange = AnalyticsTimeRange.LAST_7_DAYS,
            categoryFilter = AnalyticsCategoryFilter.WAKE_WORDS
        )
        assertEquals(2, wakeOnly.totalAttempts)
        assertEquals(1, wakeOnly.totalSuccesses)
        assertEquals(50f, wakeOnly.overallSuccessRatePct, 0.01f)
    }

    @Test
    fun multiFormatReportExporter_generatesAll5FormatsIncludingDocAndPdf() {
        val sampleEvents = listOf(
            AnalyticsTriggerEvent(
                phraseOrCommand = "Hey Gemi",
                category = AnalyticsTriggerCategory.WAKE_WORD,
                success = true,
                targetSummary = "Workspace"
            ),
            AnalyticsTriggerEvent(
                phraseOrCommand = "Open Analytics",
                category = AnalyticsTriggerCategory.COMMAND,
                success = true,
                targetSummary = "Dashboard"
            )
        )
        val sampleCommands = listOf(
            CommandHistoryRecord(
                commandText = "Open Analytics",
                actionSummary = "Navigated to Analytics",
                routeOrTarget = "analytics_dashboard",
                matchedWakePhrase = "Hey Gemi",
                success = true
            )
        )
        val snapshot = WakeAndCommandAnalyticsManager.aggregateSnapshot(
            rawEvents = sampleEvents,
            recentCommands = sampleCommands,
            timeRange = AnalyticsTimeRange.ALL_TIME,
            categoryFilter = AnalyticsCategoryFilter.ALL
        )
        val doc = WakeAndCommandAnalyticsManager.buildAnalyticsReportDocument(snapshot)

        val jsonOut = ByteArrayOutputStream().also {
            MultiFormatReportExporter.writeReportToStream(it, GemiReportFormat.JSON, doc)
        }.toString(Charsets.UTF_8.name())
        assertTrue(jsonOut.contains("Hey Gemi"))

        val mdOut = ByteArrayOutputStream().also {
            MultiFormatReportExporter.writeReportToStream(it, GemiReportFormat.MD, doc)
        }.toString(Charsets.UTF_8.name())
        assertTrue(mdOut.contains("# ") || mdOut.contains("|"))

        val txtOut = ByteArrayOutputStream().also {
            MultiFormatReportExporter.writeReportToStream(it, GemiReportFormat.TXT, doc)
        }.toString(Charsets.UTF_8.name())
        assertTrue(txtOut.contains("Open Analytics"))

        val docOut = ByteArrayOutputStream().also {
            MultiFormatReportExporter.writeReportToStream(it, GemiReportFormat.DOC, doc)
        }.toString(Charsets.UTF_8.name())
        assertTrue(docOut.contains("xmlns:w=\"urn:schemas-microsoft-com:office:word\""))
        assertTrue(docOut.contains("<table>"))

        val pdfBytes = MultiFormatReportExporter.writePdfBytes(doc)
        assertTrue(pdfBytes.size > 100)
        assertTrue(String(pdfBytes.take(5).toByteArray(), Charsets.US_ASCII).startsWith("%PDF-"))
    }

    // -------------------------------------------------------------------------
    // #4 Pitch, #6 Adaptive Sampling, #7 Waveform Theme
    // -------------------------------------------------------------------------

    @Test
    fun appSettingsManager_clampsVoicePitchAndPersistsSamplingAndWaveformTheme() {
        AppSettingsManager.setTtsSpeechPitch(context, 3.8f)
        assertEquals(AppSettingsManager.MAX_TTS_SPEECH_PITCH, AppSettingsManager.getTtsSpeechPitch(context), 0.001f)

        AppSettingsManager.setTtsSpeechPitch(context, 0.1f)
        assertEquals(AppSettingsManager.MIN_TTS_SPEECH_PITCH, AppSettingsManager.getTtsSpeechPitch(context), 0.001f)

        AppSettingsManager.setTtsSpeechPitch(context, Float.NaN)
        assertEquals(AppSettingsManager.DEFAULT_TTS_SPEECH_PITCH, AppSettingsManager.getTtsSpeechPitch(context), 0.001f)

        AppSettingsManager.setTtsSpeechPitch(context, 1.35f)
        assertEquals(1.35f, AppSettingsManager.ttsSpeechPitch.value, 0.001f)

        AppSettingsManager.setAdaptiveSamplingMode(context, AdaptiveSamplingMode.ULTRA_BATTERY_SAVER)
        assertEquals(AdaptiveSamplingMode.ULTRA_BATTERY_SAVER, AppSettingsManager.adaptiveSamplingModeState.value)
        assertEquals(5, AdaptiveSamplingMode.ULTRA_BATTERY_SAVER.backgroundStride)

        AppSettingsManager.setListeningWaveformTheme(context, ListeningWaveformTheme.NEON_PULSE_WAVE)
        assertEquals(ListeningWaveformTheme.NEON_PULSE_WAVE, AppSettingsManager.listeningWaveformThemeState.value)
    }

    // -------------------------------------------------------------------------
    // #8 Bidirectional Cloud Sync Timestamp Conflict Merge
    // -------------------------------------------------------------------------

    @Test
    fun cloudSyncEngine_mergesWakeWordsAndKeywordRulesByNewestTimestampAndTombstone() {
        val olderLocalWake = WakeWord(
            id = 5L,
            chatId = 1L,
            phrase = "Hey Gemi",
            sensitivity = 0.60f,
            updatedAt = 10_000L,
            syncStatus = SyncStatus.SYNCED,
            remoteId = "ww_5"
        )
        val newerRemoteDoc = FirestoreWakeWordDoc(
            id = "ww_5",
            localWakeWordId = 5L,
            chatId = 1L,
            phrase = "Hey Gemi Updated",
            sensitivity = 0.85,
            updatedAt = Timestamp(Date(25_000L))
        )
        val localOnlyNew = WakeWord(
            id = 9L,
            chatId = 2L,
            phrase = "Computer",
            sensitivity = 0.72f,
            updatedAt = 30_000L,
            syncStatus = SyncStatus.PENDING
        )

        val wakeMerge = WakeAndKeywordCloudSyncEngine.mergeWakeWordsByTimestamp(
            local = listOf(olderLocalWake, localOnlyNew),
            remoteDocs = listOf(newerRemoteDoc)
        )
        assertTrue(wakeMerge.localUpserts.any { it.id == 5L && it.phrase == "Hey Gemi Updated" })
        assertTrue(wakeMerge.remoteUpserts.any { it.id == 9L && it.phrase == "Computer" })

        val rule1LocalOld = KeywordDictionaryRule(
            id = "rule-1",
            keyword = "daily standup",
            functionType = KeywordAppFunction.OPEN_CHAT,
            updatedAtMs = 5_000L
        )
        val rule1RemoteNew = FirestoreKeywordDictionaryRuleDoc(
            id = "rule-1",
            ruleId = "rule-1",
            keyword = "daily standup pro",
            updatedAtMs = 15_000L
        )
        val rule2DeletedRemote = FirestoreKeywordDictionaryRuleDoc(
            id = "rule-2",
            ruleId = "rule-2",
            keyword = "obsolete rule",
            updatedAtMs = 8_000L,
            isDeleted = false
        )
        val keywordMerge = WakeAndKeywordCloudSyncEngine.mergeKeywordRulesByTimestamp(
            localActive = listOf(rule1LocalOld),
            localTombstones = mapOf("rule-2" to 20_000L),
            remoteDocs = listOf(rule1RemoteNew, rule2DeletedRemote)
        )
        assertEquals("daily standup pro", keywordMerge.mergedActiveRules.first { it.id == "rule-1" }.keyword)
        assertFalse(keywordMerge.mergedActiveRules.any { it.id == "rule-2" })
        assertTrue(keywordMerge.mergedTombstones.containsKey("rule-2"))
        assertTrue(keywordMerge.remotePushRules.any { it.id == "rule-2" && it.isDeleted })
    }

    // -------------------------------------------------------------------------
    // Compose UI Tests (Analytics Dashboard, Command History 20, Pitch, Drawer)
    // -------------------------------------------------------------------------

    @Test
    fun analyticsDashboardScreen_rendersChartsFiltersAndFiveExportFormats() {
        WakeAndCommandAnalyticsManager.recordWakeAttempt(
            context = context,
            phrase = "Hey Gemi",
            success = true,
            targetSummary = "Home"
        )
        WakeAndCommandAnalyticsManager.recordCommandExecution(
            context = context,
            commandText = "Open Settings",
            actionSummary = "Opened Settings",
            routeOrTarget = "settings",
            success = true
        )

        var backPressed = false
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            GeminiWakeTheme {
                AnalyticsDashboardScreen(
                    onBack = { backPressed = true }
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("analytics_dashboard_screen").assertIsDisplayed()
        composeTestRule.onNodeWithTag("recharts_frequency_success_chart_card").assertIsDisplayed()
        composeTestRule.onNodeWithTag("analytics_dashboard_list")
            .performScrollToNode(hasTestTag("analytics_export_card"))
        composeTestRule.onNodeWithTag("analytics_export_card").assertIsDisplayed()
        for (ext in listOf("json", "md", "txt", "doc", "pdf")) {
            composeTestRule.onNodeWithTag("analytics_export_format_$ext").assertIsDisplayed()
        }
        composeTestRule.onNodeWithTag("analytics_dashboard_back_button").performClick()
        composeTestRule.waitForIdle()
        assertTrue(backPressed)
    }

    @Test
    fun diagnosticsCommandHistory20Card_retriggersCommandAndShowsExportControls() {
        WakeAndCommandAnalyticsManager.recordCommandExecution(
            context = context,
            commandText = "Summarize unread notes",
            actionSummary = "Routed to Chat #4",
            routeOrTarget = "chat/4",
            matchedWakePhrase = "Hey Gemi",
            success = true
        )
        val recordedId = WakeAndCommandAnalyticsManager.recent20Commands.value.first().id
        var retriggered: CommandHistoryRecord? = null
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            GeminiWakeTheme {
                Column {
                    DiagnosticsCommandHistory20Card(
                        onRetriggerCommand = { retriggered = it }
                    )
                }
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("diagnostics_command_history_20_card").assertIsDisplayed()
        composeTestRule.onNodeWithText("1/20").assertIsDisplayed()
        for (ext in listOf("json", "md", "txt", "doc", "pdf")) {
            composeTestRule.onNodeWithTag("cmd_history_format_$ext").assertIsDisplayed()
        }
        composeTestRule.onNodeWithTag("cmd_history_retrigger_$recordedId").performClick()
        composeTestRule.waitForIdle()
        assertEquals("Summarize unread notes", retriggered?.commandText)
    }

    @Test
    fun voiceOutputCard_rendersVoicePitchSliderAndResetButton() {
        AppSettingsManager.setTtsSpeechPitch(context, 1.50f)
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            GeminiWakeTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    VoiceOutputSettingsCard(
                        voiceEngineMode = com.example.voice.VoiceEngineMode.SYSTEM_TTS,
                        isOrionVoicePlaying = false,
                        masterVolume = 1.0f,
                        assistantVoiceEnabled = true,
                        assistantVoiceVolume = 1.0f,
                        onSelectVoiceEngineMode = {},
                        onPlayOrionTestSample = {},
                        onSetMasterVolume = {},
                        onToggleAssistantVoice = {},
                        onSetAssistantVoiceVolume = {}
                    )
                }
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("voice_card_pitch_slider").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("voice_card_pitch_reset_button").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        assertEquals(AppSettingsManager.DEFAULT_TTS_SPEECH_PITCH, AppSettingsManager.ttsSpeechPitch.value, 0.01f)
    }

    @Test
    fun sideNavigationDrawer_displaysGroupedCategoriesAndNewRoutes() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            GeminiWakeTheme {
                MainLeftNavigationSidePanel(
                    isOpen = true,
                    currentScreen = Screen.AnalyticsDashboard,
                    activeChatId = 1L,
                    onNavigate = {},
                    onDismiss = {},
                    onQuitExit = {}
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("CORE").assertIsDisplayed()
        composeTestRule.onNodeWithText("VOICE & AUDIO").assertIsDisplayed()
        composeTestRule.onNodeWithText("ANALYTICS & LOGS").assertIsDisplayed()
        composeTestRule.onNodeWithTag("side_nav_analytics").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("side_nav_haptic_manager").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun analyticsManager_tracksKeywordUsageAndEngagementInAll5Exports() {
        WakeAndCommandAnalyticsManager.recordWakeAttempt(
            context = context,
            phrase = "Hey Gemi",
            success = true,
            targetSummary = "Home"
        )
        WakeAndCommandAnalyticsManager.recordKeywordUsage(
            context = context,
            keyword = "daily standup",
            actionSummary = "Opened Daily Standup chat",
            routeOrTarget = "chat/7",
            spokenTranscript = "daily standup",
            success = true
        )
        WakeAndCommandAnalyticsManager.recordKeywordUsage(
            context = context,
            keyword = "daily standup",
            actionSummary = "Opened Daily Standup chat",
            routeOrTarget = "chat/7",
            spokenTranscript = "daily standup",
            success = true
        )

        val engagement = AssistantEngagementMetrics(
            totalSessions = 14,
            wakeTriggeredSessions = 9,
            wakeSessionSharePct = 64.3f,
            totalMessages = 88,
            trackedMinutes = 42L,
            avgWakeDetectionMs = 135L,
            avgResponseTtftMs = 410L,
            activeAudioRoute = "BT",
            keywordHitCount = 2,
            peakUsageSlot = "Wed Morning"
        )
        val snapshot = WakeAndCommandAnalyticsManager.buildDashboardSnapshot(
            timeRange = AnalyticsTimeRange.ALL_TIME,
            categoryFilter = AnalyticsCategoryFilter.ALL,
            engagementMetrics = engagement
        )
        assertEquals("daily standup", snapshot.topKeyword)
        assertEquals(2, snapshot.keywordEventCount)
        assertEquals(1, snapshot.wakeWordEventCount)
        assertEquals(14, snapshot.engagementMetrics.totalSessions)
        assertEquals(88, snapshot.engagementMetrics.totalMessages)

        val keywordFiltered = WakeAndCommandAnalyticsManager.buildDashboardSnapshot(
            timeRange = AnalyticsTimeRange.ALL_TIME,
            categoryFilter = AnalyticsCategoryFilter.KEYWORDS,
            engagementMetrics = engagement
        )
        assertEquals(2, keywordFiltered.totalAttempts)
        assertEquals("daily standup", keywordFiltered.items.first().label)

        val doc = WakeAndCommandAnalyticsManager.buildAnalyticsReportDocument(snapshot)
        for (fmt in listOf(GemiReportFormat.JSON, GemiReportFormat.MD, GemiReportFormat.TXT, GemiReportFormat.DOC)) {
            val rendered = ByteArrayOutputStream().also {
                MultiFormatReportExporter.writeReportToStream(it, fmt, doc)
            }.toString(Charsets.UTF_8.name())
            assertTrue("Expected keyword in ${fmt.extension}", rendered.contains("daily standup"))
            assertTrue("Expected engagement sessions in ${fmt.extension}", rendered.contains("14"))
            assertTrue("Expected peak slot in ${fmt.extension}", rendered.contains("Wed Morning"))
        }
        val pdfBytes = MultiFormatReportExporter.writePdfBytes(doc)
        assertTrue(pdfBytes.size > 150)
    }

    @Test
    fun wakeWordService_adaptiveBackgroundSamplingThrottlesAndBoostsOnSpeechEnergy() {
        WakeWordVoiceService.setAppInBackground(false)
        WakeWordVoiceService.setDeviceScreenInteractiveState(true)
        WakeWordVoiceService.setAdaptiveSamplingMode(AdaptiveSamplingMode.BALANCED_ADAPTIVE)
        assertEquals(1, WakeWordVoiceService.activePcmAnalysisStride.value)
        assertEquals(60L, WakeWordVoiceService.activeWakeWordPollingIntervalMs.value)

        // Move to background -> throttles to 1/3 stride & 220ms polling
        WakeWordVoiceService.setAppInBackground(true)
        assertEquals(3, WakeWordVoiceService.activePcmAnalysisStride.value)
        assertEquals(220L, WakeWordVoiceService.activeWakeWordPollingIntervalMs.value)

        // Ultra battery saver in background -> 1/5 stride & 450ms polling
        WakeWordVoiceService.setAdaptiveSamplingMode(AdaptiveSamplingMode.ULTRA_BATTERY_SAVER)
        assertEquals(5, WakeWordVoiceService.activePcmAnalysisStride.value)
        assertEquals(450L, WakeWordVoiceService.activeWakeWordPollingIntervalMs.value)

        // Speech energy boost maintains responsiveness immediately even while backgrounded
        assertEquals(
            1,
            WakeWordVoiceService.resolveAdaptivePcmStride(
                mode = AdaptiveSamplingMode.ULTRA_BATTERY_SAVER,
                isAppInBackground = true,
                isScreenInteractive = true,
                recentSpeechEnergyDetected = true
            )
        )
        assertEquals(
            60L,
            WakeWordVoiceService.resolveEffectivePollingIntervalMs(
                isScreenInteractive = true,
                mode = AdaptiveSamplingMode.ULTRA_BATTERY_SAVER,
                isAppInBackground = true,
                recentSpeechEnergyDetected = true
            )
        )
    }

    @Test
    fun voiceOutputCard_pitchPresetsUpdatePitchAndMeetTouchTargetMinimums() {
        AppSettingsManager.setTtsSpeechPitch(context, 1.0f)
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            GeminiWakeTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    VoiceOutputSettingsCard(
                        voiceEngineMode = com.example.voice.VoiceEngineMode.SYSTEM_TTS,
                        isOrionVoicePlaying = false,
                        masterVolume = 1.0f,
                        assistantVoiceEnabled = true,
                        assistantVoiceVolume = 1.0f,
                        onSelectVoiceEngineMode = {},
                        onPlayOrionTestSample = {},
                        onSetMasterVolume = {},
                        onToggleAssistantVoice = {},
                        onSetAssistantVoiceVolume = {}
                    )
                }
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("voice_card_pitch_reset_button")
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
        composeTestRule.onNodeWithTag("voice_card_pitch_preset_bright")
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeTestRule.waitForIdle()
        assertEquals(1.20f, AppSettingsManager.ttsSpeechPitch.value, 0.01f)

        composeTestRule.onNodeWithTag("voice_card_pitch_preset_deep")
            .performScrollTo()
            .performClick()
        composeTestRule.waitForIdle()
        assertEquals(0.85f, AppSettingsManager.ttsSpeechPitch.value, 0.01f)
    }

    @Test
    @Config(sdk = [34], qualifiers = "w800dp-h1280dp-mdpi")
    fun analyticsDashboardAndAdaptiveCard_renderKeywordEngagementOnTablet() {
        WakeAndCommandAnalyticsManager.recordWakeAttempt(
            context = context,
            phrase = "Hey Gemi",
            success = true,
            targetSummary = "Home"
        )
        WakeAndCommandAnalyticsManager.recordKeywordUsage(
            context = context,
            keyword = "project status",
            actionSummary = "Opened Project Status",
            routeOrTarget = "chat/9",
            success = true
        )
        WakeWordVoiceService.setAppInBackground(true)
        WakeWordVoiceService.setAdaptiveSamplingMode(AdaptiveSamplingMode.BALANCED_ADAPTIVE)

        val stats = SessionStatisticsUiState(
            allTimeSessionsCount = 12,
            allTimeWakeTriggeredSessionsCount = 8,
            allTimeMessagesCount = 54,
            allTimeTrackedSeconds = 1_800L,
            peakHeatmapSlotLabel = "Thu Afternoon",
            isLoading = false
        )

        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            GeminiWakeTheme {
                Box(modifier = Modifier.width(800.dp)) {
                    AnalyticsDashboardScreen(
                        onBack = {},
                        sessionStatisticsState = stats
                    )
                }
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("analytics_kpi_top_keyword")
            .assertIsDisplayed()
            .assert(hasAnyDescendant(hasText("project status", substring = true)))
        composeTestRule.onNodeWithTag("analytics_kpi_engagement").assertIsDisplayed()
        composeTestRule.onNodeWithTag("analytics_dashboard_list")
            .performScrollToNode(hasTestTag("recharts_keyword_engagement_chart_card"))
        composeTestRule.onNodeWithTag("recharts_keyword_engagement_chart_card")
            .assertIsDisplayed()
            .assert(hasAnyDescendant(hasText("project status", substring = true)))
        composeTestRule.onNodeWithTag("analytics_engagement_summary_panel")
            .performScrollTo()
            .assertIsDisplayed()
            .assert(hasAnyDescendant(hasText("Sessions: 12 total", substring = true)))
    }

    @Test
    fun adaptiveSamplingCard_displaysLiveBackgroundPosture() {
        WakeWordVoiceService.setAppInBackground(true)
        WakeWordVoiceService.setAdaptiveSamplingMode(AdaptiveSamplingMode.BALANCED_ADAPTIVE)
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            GeminiWakeTheme {
                AdaptiveSamplingSettingsCard()
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("settings_adaptive_sampling_card").assertIsDisplayed()
        composeTestRule.onNodeWithTag("adaptive_sampling_posture_text").assertIsDisplayed()
        composeTestRule.onNodeWithText("Background Throttled", substring = true).assertIsDisplayed()
        composeTestRule.onNodeWithTag("adaptive_sampling_telemetry_badge").assertIsDisplayed()
    }

    @Test
    fun settingsScreen_voiceFeedbackPitchSliderUpdatesAppSettingsAndActiveTtsPitch() {
        AppSettingsManager.setTtsSpeechPitch(context, 1.00f)
        val ttsScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val ttsManager = TextToSpeechManager(
            context = context,
            scope = ttsScope,
            mainDispatcher = Dispatchers.Main.immediate
        )
        try {
            val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
            activity.setContent {
                GeminiWakeTheme {
                    SettingsScreen(
                        chats = emptyList(),
                        configuredWakeWords = emptyList(),
                        wakeWordSensitivity = 0.75f,
                        isListening = false,
                        isHandsFreeActive = false,
                        assistantVoiceEnabled = true,
                        onBack = {},
                        onSetWakeWordSensitivity = {}
                    )
                }
            }
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("settings_lazy_column")
                .performScrollToNode(hasTestTag("settings_voice_pitch_slider_touch_target"))
            composeTestRule.onNodeWithTag("settings_voice_pitch_slider_touch_target")
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
            composeTestRule.onNodeWithTag("settings_voice_pitch_slider")
                .performScrollTo()
                .assertIsDisplayed()
                .performSemanticsAction(SemanticsActions.SetProgress) { setProgress ->
                    setProgress(1.35f)
                }
            composeTestRule.waitForIdle()

            assertEquals(1.35f, AppSettingsManager.ttsSpeechPitch.value, 0.01f)
            assertEquals(1.35f, ttsManager.lastAppliedPitch, 0.01f)
            composeTestRule.onNodeWithText("1.35x (Bright)", substring = true)
                .performScrollTo()
                .assertIsDisplayed()

            // Speaking a Gemini response applies the latest saved Voice Feedback Pitch
            ttsManager.onInit(android.speech.tts.TextToSpeech.SUCCESS)
            ttsManager.speak("Here is Gemini's spoken response.")
            assertEquals(1.35f, ttsManager.lastAppliedPitch, 0.01f)

            // Reset restores default 1.00x and updates active TTS instance
            composeTestRule.onNodeWithTag("settings_voice_pitch_reset_button")
                .performScrollTo()
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            composeTestRule.waitForIdle()
            assertEquals(AppSettingsManager.DEFAULT_TTS_SPEECH_PITCH, AppSettingsManager.ttsSpeechPitch.value, 0.01f)
            assertEquals(AppSettingsManager.DEFAULT_TTS_SPEECH_PITCH, ttsManager.lastAppliedPitch, 0.01f)
        } finally {
            ttsManager.shutdown()
            ttsScope.cancel()
        }
    }

    @Test
    fun neuralVoiceAudioConverter_buildOfflineAcousticSpeechWav_appliesPitchScale() {
        val deepWav = NeuralVoiceAudioConverter.buildOfflineAcousticSpeechWav(
            text = "Gemini voice feedback pitch test",
            voicePersona = "Fenrir",
            pitchScale = 0.85f
        )
        val brightWav = NeuralVoiceAudioConverter.buildOfflineAcousticSpeechWav(
            text = "Gemini voice feedback pitch test",
            voicePersona = "Fenrir",
            pitchScale = 1.45f
        )
        assertTrue(NeuralVoiceAudioConverter.isRiffWavHeader(deepWav))
        assertTrue(NeuralVoiceAudioConverter.isRiffWavHeader(brightWav))
        assertFalse(deepWav.contentEquals(brightWav))
    }

    @Test
    fun listeningWaveformTheme_fromNameResolvesPulseLineAndAuroraAliases() {
        assertEquals(ListeningWaveformTheme.NEON_PULSE_WAVE, ListeningWaveformTheme.fromName("Pulse"))
        assertEquals(ListeningWaveformTheme.SIGNAL_LINE, ListeningWaveformTheme.fromName("Line"))
        assertEquals(ListeningWaveformTheme.SIGNAL_LINE, ListeningWaveformTheme.fromName("Signal Line"))
        assertEquals(ListeningWaveformTheme.AURORA_RIBBON, ListeningWaveformTheme.fromName("Aurora"))
    }

    @Test
    fun settingsScreen_listeningWaveformSelectionUpdatesIndicatorAndTouchTargets() {
        AppSettingsManager.setListeningWaveformTheme(context, ListeningWaveformTheme.HARMONIC_BARS)
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            GeminiWakeTheme {
                Column {
                    WakeWordScreenPulseAnimation(
                        isActivelyListening = true,
                        activeWakePhrase = "Hey Gemini",
                        audioRmsDb = 5.5f
                    )
                    SettingsScreen(
                        chats = emptyList(),
                        configuredWakeWords = emptyList(),
                        wakeWordSensitivity = 0.75f,
                        isListening = true,
                        isHandsFreeActive = true,
                        assistantVoiceEnabled = true,
                        onBack = {},
                        onSetWakeWordSensitivity = {}
                    )
                }
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("wake_word_screen_pulse_animation_waveform").assertIsDisplayed()

        composeTestRule.onNodeWithTag("settings_lazy_column")
            .performScrollToNode(hasTestTag("settings_waveform_theme_card"))
        composeTestRule.onNodeWithTag("settings_waveform_theme_card").assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_waveform_live_preview_canvas")
            .performScrollTo()
            .assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_waveform_test_pulse_button")
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeTestRule.waitForIdle()

        // Select Pulse, then Signal Line, then Aurora styles and verify persistence + semantics
        composeTestRule.onNodeWithTag("settings_lazy_column")
            .performScrollToNode(hasTestTag("waveform_theme_option_neon_pulse_wave"))
        composeTestRule.onNodeWithTag("waveform_theme_option_neon_pulse_wave")
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeTestRule.waitForIdle()
        assertEquals(ListeningWaveformTheme.NEON_PULSE_WAVE, AppSettingsManager.listeningWaveformThemeState.value)
        composeTestRule.onNodeWithTag("waveform_theme_option_neon_pulse_wave").assertIsSelected()

        composeTestRule.onNodeWithTag("settings_lazy_column")
            .performScrollToNode(hasTestTag("waveform_theme_option_signal_line"))
        composeTestRule.onNodeWithTag("waveform_theme_option_signal_line")
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeTestRule.waitForIdle()
        assertEquals(ListeningWaveformTheme.SIGNAL_LINE, AppSettingsManager.listeningWaveformThemeState.value)
        composeTestRule.onNodeWithTag("waveform_theme_option_signal_line").assertIsSelected()

        composeTestRule.onNodeWithTag("settings_lazy_column")
            .performScrollToNode(hasTestTag("waveform_theme_option_aurora_ribbon"))
        composeTestRule.onNodeWithTag("waveform_theme_option_aurora_ribbon")
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeTestRule.waitForIdle()
        assertEquals(ListeningWaveformTheme.AURORA_RIBBON, AppSettingsManager.listeningWaveformThemeState.value)
        composeTestRule.onNodeWithTag("waveform_theme_option_aurora_ribbon").assertIsSelected()
        composeTestRule.onNodeWithText("Active: Aurora Ribbon", substring = true)
            .performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    @Config(sdk = [34], qualifiers = "w800dp-h1280dp-mdpi")
    fun waveformThemeSettingsCard_rendersCleanlyOnTabletViewport() {
        AppSettingsManager.setListeningWaveformTheme(context, ListeningWaveformTheme.HARMONIC_BARS)
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            GeminiWakeTheme {
                Box(modifier = Modifier.width(720.dp).verticalScroll(rememberScrollState())) {
                    WaveformThemeSettingsCard()
                }
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("settings_waveform_theme_card").assertIsDisplayed()
        composeTestRule.onNodeWithTag("waveform_theme_option_neon_pulse_wave")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeTestRule.onNodeWithTag("waveform_theme_option_signal_line")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("waveform_theme_option_aurora_ribbon")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        assertEquals(ListeningWaveformTheme.SIGNAL_LINE, AppSettingsManager.listeningWaveformThemeState.value)
    }
}
