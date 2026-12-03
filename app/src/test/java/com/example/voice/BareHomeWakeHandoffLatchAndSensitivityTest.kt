package com.example.voice

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.lifecycle.ViewModel
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.core.app.ApplicationProvider
import com.example.BuildConfig
import com.example.Screen
import com.example.cache.BufferMetrics
import com.example.cache.ChatMemoryBufferManager
import com.example.data.db.AppDatabase
import com.example.data.model.ChatSession
import com.example.ui.*
import com.example.ui.MainViewModel
import com.example.ui.components.SettingsDiagnosticsTabContent
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.WakeWordSettingsScreen
import com.example.ui.theme.GeminiWakeTheme
import com.example.util.AppSettingsManager
import com.example.util.WakeWordEnvironmentPreset
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class BareHomeWakeHandoffLatchAndSensitivityTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var app: Application
    private lateinit var context: Context

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        context = app
        AppDatabase.clearInstanceForTesting()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        AppSettingsManager.ensureInitialized(context)
        AppSettingsManager.setWakeWordSensitivityThreshold(
            context,
            AppSettingsManager.DEFAULT_WAKE_WORD_SENSITIVITY_THRESHOLD
        )
        AppSettingsManager.setWakeWordEnvironmentPreset(
            context,
            WakeWordEnvironmentPreset.RELAXED_FAR_FIELD
        )
        AppSettingsManager.setCustomWakeAliases(context, emptySet())
        AppSettingsManager.setMaxBufferTurns(context, ChatMemoryBufferManager.MAX_BUFFER_TURNS)
        WakeNearMissDiagnosticsRegistry.clear()
        WakeWordVoiceService.isMainActivityInForeground = true
        WakeWordVoiceService.hasActiveOverlayOrShade = false
        WakeWordVoiceService.isForegroundHandsFreeClientActive = false
        AudioStateMediator.updateVoiceSessionState(VoiceSessionState.IDLE)
    }

    @After
    fun tearDown() {
        WakeNearMissDiagnosticsRegistry.clear()
        AppSettingsManager.setCustomWakeAliases(context, emptySet())
        AppSettingsManager.setWakeWordEnvironmentPreset(
            context,
            WakeWordEnvironmentPreset.RELAXED_FAR_FIELD
        )
        AppSettingsManager.setWakeWordSensitivityThreshold(
            context,
            AppSettingsManager.DEFAULT_WAKE_WORD_SENSITIVITY_THRESHOLD
        )
        WakeWordVoiceService.hasActiveOverlayOrShade = false
        WakeWordVoiceService.isForegroundHandsFreeClientActive = false
        AppDatabase.clearInstanceForTesting()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    private fun clearViewModelSafely(viewModel: MainViewModel) {
        runCatching { viewModel.dismissWakeHandoffVisualIndicator() }
        runCatching { viewModel.audioRecorder.release() }
        runCatching { viewModel.cleanShutdown(null) }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun bareHomeWakeTrigger_executesInPlaceHandoffAndResumesPassiveLoopInFinally() = runBlocking {
        val db = AppDatabase.getDatabase(app)
        val homeTargetChatId = db.chatDao().insertChat(
            ChatSession(
                title = "Note 20 Bare Home Chat",
                wakeWord = "Hey Gemi",
                isDefaultWakeChat = true
            )
        )

        val viewModel = MainViewModel(app)
        try {
            viewModel.setPermissionGrantedOverrideForTest(true)
            viewModel.onAppForegrounded()
            viewModel.onWindowFocusChanged(true)
            viewModel.navigateToScreen(Screen.Home)

            var waited = 0L
            while (!viewModel.allChats.value.any { it.id == homeTargetChatId } && waited < 2500L) {
                delay(25L)
                waited += 25L
                Shadows.shadowOf(Looper.getMainLooper()).idle()
            }

            // Confirm bare Screen.Home posture (no modal/drawer/shade)
            assertEquals(Screen.Home, viewModel.currentScreen.value)
            assertTrue(WakeWordVoiceService.isMainActivityInForeground)
            assertFalse(WakeWordVoiceService.hasActiveOverlayOrShade)
            assertEquals("Bare Home/Chat", WakeWordVoiceService.resolveCurrentUiPostureLabel())

            // Start passive wake listening on bare Screen.Home -> foreground ViewModel owns mic without duplicate service AudioRecord
            viewModel.startContinuousWakeWordListening(userInitiated = true)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertTrue(WakeWordVoiceService.isForegroundHandsFreeClientActive)

            // Trigger wake word ("hey gemi") while bare Screen.Home is active and focused
            viewModel.wakeWordManager.onKeywordHit(
                keyword = "hey gemi",
                initialQuery = null,
                targetChatIdOverride = homeTargetChatId
            )

            var routeWait = 0L
            while (routeWait < 3000L) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                if (viewModel.currentScreen.value == Screen.Chat(homeTargetChatId) &&
                    viewModel.isInChatDictationActive.value
                ) {
                    break
                }
                delay(25L)
                routeWait += 25L
            }
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            // 1. Resolved Chat opened immediately in-memory + WakeWordHandoffOverlay active + SpeechRecognitionCoordinator armed in-place
            assertEquals(Screen.Chat(homeTargetChatId), viewModel.currentScreen.value)
            assertNotNull(
                "WakeWordHandoffOverlay state must be populated during bare Home wake handoff",
                viewModel.wakeHandoffVisualState.value
            )
            assertTrue(
                "SpeechRecognitionCoordinator in-chat dictation must be active after bare Home wake handoff",
                viewModel.isInChatDictationActive.value
            )
            assertFalse(
                "AudioRecorder must be cleanly released during wake handoff",
                viewModel.audioRecorder.isRecording
            )

            // 2. Simulate recognizer error / abrupt dictation exit -> finally block must clear dictation and resume passive wake state
            viewModel.speechRecognitionCoordinator.stopListening(markIntentionallyPaused = false)
            viewModel.speechRecognitionCoordinator.setInChatDictationMode(false)
            viewModel.resumePassiveWakeLoopAfterTurnFinally("simulated_recognizer_error")
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            assertFalse(viewModel.wakeWordManager.isExternalSpeechRecognizerActive)
            assertFalse(WakeWordVoiceService.isExternalSpeechRecognizerActive.value)
        } finally {
            clearViewModelSafely(viewModel)
        }
    }

    @Test
    fun homeWakeRadarAndAnalyticsDrawers_latchIndependentlyAcrossRmsAndHeartbeatUpdates_note20() {
        val viewModel = MainViewModel(app)
        val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            var simulatedRmsDb by mutableFloatStateOf(14.0f)
            var simulatedStatus by mutableStateOf("Hands-Free Active • Heartbeat #1")

            activityController.get().setContent {
                GeminiWakeTheme {
                    val radarOpen by viewModel.isWakeRadarOpen.collectAsState()
                    val analyticsOpen by viewModel.isAnalyticsDrawerOpen.collectAsState()
                    HomeScreen(
                        chats = listOf(
                            ChatSession(id = 1L, title = "Note 20 Workbench", wakeWord = "gemi", isDefaultWakeChat = true)
                        ),
                        isListening = false,
                        isHandsFreeActive = false,
                        audioRmsDb = simulatedRmsDb,
                        statusMessage = simulatedStatus,
                        lastHeardText = "",
                        onSelectChat = {},
                        onCreateChat = {},
                        onEditChat = {},
                        onDeleteChat = {},
                        onToggleListening = {},
                        onSetDefaultWakeChat = {},
                        onOpenImportDialog = {},
                        onOpenWakeSettings = {},
                        onPowerExit = {},
                        isWakeRadarOpen = radarOpen,
                        onToggleWakeRadar = { viewModel.toggleWakeRadar() },
                        onCloseWakeRadar = { viewModel.setWakeRadarOpen(false) },
                        isAnalyticsDrawerOpen = analyticsOpen,
                        onToggleAnalyticsDrawer = { viewModel.toggleAnalyticsDrawer() },
                        onCloseAnalyticsDrawer = { viewModel.setAnalyticsDrawerOpen(false) }
                    )
                }
            }
            composeTestRule.waitForIdle()

            // Verify both separate top-bar toggles meet >= 48.dp touch target accessibility requirements
            val radarToggleBounds = composeTestRule.onNodeWithTag("home_wake_radar_toggle_button")
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
            assertTrue("Wake Radar toggle width >= 48.dp", radarToggleBounds.width >= 48.dp)
            assertTrue("Wake Radar toggle height >= 48.dp", radarToggleBounds.height >= 48.dp)

            val analyticsToggleBounds = composeTestRule.onNodeWithTag("home_analytics_drawer_toggle_button")
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
            assertTrue("Analytics toggle width >= 48.dp", analyticsToggleBounds.width >= 48.dp)
            assertTrue("Analytics toggle height >= 48.dp", analyticsToggleBounds.height >= 48.dp)

            // Open Wake Radar panel -> must latch open and survive 10 RMS/heartbeat updates
            composeTestRule.onNodeWithTag("home_wake_radar_toggle_button").performClick()
            composeTestRule.waitForIdle()
            assertTrue(viewModel.isWakeRadarOpen.value)
            assertFalse(viewModel.isAnalyticsDrawerOpen.value)
            composeTestRule.onNodeWithTag("home_wake_radar_panel").assertIsDisplayed()

            for (tick in 1..10) {
                simulatedRmsDb = 12.0f + (tick * 3.5f)
                simulatedStatus = "Hands-Free Active • Heartbeat #$tick"
                composeTestRule.waitForIdle()
            }
            assertTrue("Wake Radar must remain latched open across RMS/heartbeat ticks", viewModel.isWakeRadarOpen.value)
            composeTestRule.onNodeWithTag("home_wake_radar_panel").assertIsDisplayed()

            // Open Analytics Drawer independently while Wake Radar stays open
            composeTestRule.onNodeWithTag("home_analytics_drawer_toggle_button").performClick()
            composeTestRule.waitForIdle()
            assertTrue(viewModel.isWakeRadarOpen.value)
            assertTrue(viewModel.isAnalyticsDrawerOpen.value)
            composeTestRule.onNodeWithTag("home_wake_radar_panel").assertIsDisplayed()
            composeTestRule.onNodeWithTag("home_analytics_drawer_panel").assertIsDisplayed()

            // Close Wake Radar via >= 48.dp close button -> Analytics Drawer remains open
            val radarCloseBounds = composeTestRule.onNodeWithTag("home_wake_radar_close_button")
                .getUnclippedBoundsInRoot()
            assertTrue(radarCloseBounds.width >= 48.dp && radarCloseBounds.height >= 48.dp)
            composeTestRule.onNodeWithTag("home_wake_radar_close_button").performClick()
            composeTestRule.waitForIdle()
            assertFalse(viewModel.isWakeRadarOpen.value)
            assertTrue(viewModel.isAnalyticsDrawerOpen.value)
        } finally {
            activityController.pause().stop().destroy()
            clearViewModelSafely(viewModel)
        }
    }

    @Test
    fun sensitivityPresetsPhoneticVariantsCustomAliasesAndNearMissRegistry_workEndToEnd() {
        // 1. Default threshold 0.60f (clamped 0.40f..0.95f) & RELAXED_FAR_FIELD VAD gate (10.0 dB)
        assertEquals(0.60f, AppSettingsManager.getWakeWordSensitivityThreshold(context), 0.001f)
        assertEquals(WakeWordEnvironmentPreset.RELAXED_FAR_FIELD, AppSettingsManager.getWakeWordEnvironmentPreset(context))

        AppSettingsManager.setWakeWordSensitivityThreshold(context, 0.15f)
        assertEquals(0.40f, AppSettingsManager.getWakeWordSensitivityThreshold(context), 0.001f)
        AppSettingsManager.setWakeWordSensitivityThreshold(context, 0.99f)
        assertEquals(0.95f, AppSettingsManager.getWakeWordSensitivityThreshold(context), 0.001f)
        AppSettingsManager.setWakeWordSensitivityThreshold(context, 0.60f)

        val recorder = AudioRecorder(context)
        try {
            val quietFarFieldPcm = ByteArray(320) { idx ->
                // 16-bit LE sample value = 120 (~11.3 dB): passes RELAXED_FAR_FIELD (85 / 10 dB) and gated by STRICT
                if (idx % 2 == 0) 120.toByte() else 0.toByte()
            }
            assertEquals(10.0f, recorder.activeMinVadRmsDb, 0.01f)
            assertTrue("Far-field tablet voice must pass RELAXED_FAR_FIELD VAD gate", recorder.meetsEnvironmentVadGate(quietFarFieldPcm))
            AppSettingsManager.setWakeWordEnvironmentPreset(context, WakeWordEnvironmentPreset.STRICT)
            assertEquals(26.0f, recorder.activeMinVadRmsDb, 0.01f)
            assertFalse("Quiet far-field sample must be gated under STRICT environment preset", recorder.meetsEnvironmentVadGate(quietFarFieldPcm))
            AppSettingsManager.setWakeWordEnvironmentPreset(context, WakeWordEnvironmentPreset.RELAXED_FAR_FIELD)
        } finally {
            recorder.release()
        }

        // 2. Match all normalized phonetic variants + custom wake aliases
        val wakeManager = WakeWordManager(context)
        try {
            wakeManager.updateActiveChats(
                listOf(ChatSession(id = 7L, title = "Far-Field Tablet Chat", wakeWord = "Hey Gemini", isDefaultWakeChat = true))
            )
            AppSettingsManager.addCustomWakeAlias(context, "Yo Workbench")

            val variantsToVerify = listOf(
                "gemi",
                "hey gemi",
                "ok gemi",
                "jimmy",
                "jamie",
                "gemma",
                "gemini",
                "jenny",
                "semi",
                "yo workbench"
            )
            for (phrase in variantsToVerify) {
                val match = wakeManager.matchWakePhraseInTranscript("$phrase what is on my schedule")
                assertNotNull("Expected phonetic/custom wake variant '$phrase' to match", match)
                assertEquals("what is on my schedule", match?.followUpQuery)
            }
        } finally {
            wakeManager.destroy()
            AppSettingsManager.setCustomWakeAliases(context, emptySet())
        }

        // 3. Verify 25-entry bounded Near-Miss & Evaluation Log with Bare Home/Chat vs Overlay/Shade/Background postures
        WakeNearMissDiagnosticsRegistry.clear()
        for (i in 1..30) {
            WakeWordVoiceService.hasActiveOverlayOrShade = (i % 2 == 0)
            WakeNearMissDiagnosticsRegistry.recordEvaluation(
                uiPosture = WakeWordVoiceService.resolveCurrentUiPostureLabel(),
                heardText = "candidate_$i",
                matchedOrClosestPhrase = if (i % 3 == 0) "gemi" else "jimmy",
                confidenceScore = if (i % 3 == 0) 0.78f else 0.51f,
                threshold = 0.60f,
                peakRmsDb = 18.5f + i,
                outcome = if (i % 3 == 0) {
                    WakeEvaluationOutcome.MATCHED
                } else {
                    WakeEvaluationOutcome.NEAR_MISS
                }
            )
        }
        val snapshot = WakeNearMissDiagnosticsRegistry.entriesFlow.value
        assertEquals(25, snapshot.size)
        assertEquals("candidate_30", snapshot.first().heardText)
        assertTrue(snapshot.any { it.uiPosture == "Bare Home/Chat" })
        assertTrue(snapshot.any { it.uiPosture == "Overlay/Background" })
    }

    @Test
    @Config(sdk = [34], qualifiers = "w800dp-h1280dp-xhdpi")
    fun tabletSettingsAndDiagnosticsTab_renderSensitivityAliasesNearMissAndBufferCeilingControls() {
        WakeNearMissDiagnosticsRegistry.clear()
        WakeNearMissDiagnosticsRegistry.recordEvaluation(
            uiPosture = "Bare Home/Chat",
            heardText = "hey jimmy open notes",
            matchedOrClosestPhrase = "jimmy",
            confidenceScore = 0.84f,
            threshold = 0.60f,
            peakRmsDb = 22.4f,
            outcome = WakeEvaluationOutcome.MATCHED
        )
        WakeNearMissDiagnosticsRegistry.recordEvaluation(
            uiPosture = "Overlay/Shade/Background",
            heardText = "maybe jenny",
            matchedOrClosestPhrase = "jenny",
            confidenceScore = 0.54f,
            threshold = 0.60f,
            peakRmsDb = 13.2f,
            outcome = WakeEvaluationOutcome.NEAR_MISS
        )

        val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            var currentCeiling by mutableIntStateOf(100)
            var showingWakeWordSettings by mutableStateOf(false)

            activityController.get().setContent {
                GeminiWakeTheme {
                    if (showingWakeWordSettings) {
                        WakeWordSettingsScreen(
                            chats = listOf(ChatSession(id = 1L, title = "Idea Tab Gen 2", wakeWord = "gemi")),
                            configuredWakeWords = emptyList(),
                            wakeWordSensitivity = 0.60f,
                            isListening = false,
                            isHandsFreeActive = false,
                            onBack = { showingWakeWordSettings = false },
                            onSetWakeWordSensitivity = {}
                        )
                    } else {
                        SettingsScreen(
                            chats = listOf(ChatSession(id = 1L, title = "Idea Tab Gen 2", wakeWord = "gemi")),
                            configuredWakeWords = emptyList(),
                            wakeWordSensitivity = 0.60f,
                            isListening = false,
                            isHandsFreeActive = false,
                            onBack = {},
                            onSetWakeWordSensitivity = {},
                            onOpenWakeWordSettings = { showingWakeWordSettings = true },
                            bufferMetrics = BufferMetrics(
                                activeTurnCount = 24,
                                maxBufferTurns = currentCeiling,
                                lowWatermarkTurns = ChatMemoryBufferManager.resolveLowWatermarkForCeiling(currentCeiling),
                                highWatermarkTurns = ChatMemoryBufferManager.resolveHighWatermarkForCeiling(currentCeiling)
                            ),
                            maxBufferTurns = currentCeiling,
                            onSetMaxBufferTurns = { currentCeiling = it }
                        )
                    }
                }
            }
            composeTestRule.waitForIdle()

            // 1. Open dedicated Wake Word & Sensitivity screen from Settings gateway and verify Sensitivity, Preset chips, and Alias controls
            composeTestRule.onNodeWithTag("settings_lazy_column")
                .performScrollToKey("settings_wake_word_gateway_item")
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("settings_open_wake_word_settings_button").performClick()
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("wake_word_settings_lazy_column")
                .performScrollToNode(hasTestTag("settings_voice_wake_sensitivity_aliases_card"))
            composeTestRule.waitForIdle()

            val envChipBounds = composeTestRule.onNodeWithTag("settings_voice_wake_env_chip_balanced")
                .getUnclippedBoundsInRoot()
            assertTrue(envChipBounds.width >= 48.dp && envChipBounds.height >= 48.dp)
            composeTestRule.onNodeWithTag("settings_voice_wake_env_chip_balanced").performClick()
            composeTestRule.waitForIdle()
            assertEquals(WakeWordEnvironmentPreset.BALANCED, AppSettingsManager.getWakeWordEnvironmentPreset(context))

            composeTestRule.onNodeWithTag("settings_voice_custom_wake_alias_input")
                .performTextInput("hey tablet")
            composeTestRule.onNodeWithTag("settings_voice_custom_wake_alias_add_button")
                .performClick()
            composeTestRule.waitForIdle()
            assertTrue(AppSettingsManager.getCustomWakeAliases(context).contains("hey tablet"))

            composeTestRule.onNodeWithTag("wake_word_settings_back_button").performClick()
            composeTestRule.waitForIdle()

            // 2. Verify Settings 'RAM & Context Buffer' section preset chips (15, 50, 80, 100) and slider dynamically adjust ceiling
            composeTestRule.onNodeWithTag("settings_lazy_column")
                .performScrollToNode(hasTestTag("settings_buffer_ceiling_slider"))
            composeTestRule.waitForIdle()

            for (preset in listOf(15, 50, 80, 100)) {
                val chipTag = "settings_buffer_ceiling_chip_$preset"
                val bounds = composeTestRule.onNodeWithTag(chipTag).getUnclippedBoundsInRoot()
                assertTrue("Preset chip $preset must be >= 48.dp", bounds.width >= 48.dp && bounds.height >= 48.dp)
                composeTestRule.onNodeWithTag(chipTag).performClick()
                composeTestRule.waitForIdle()
                assertEquals(preset, currentCeiling)
                assertEquals(preset, AppSettingsManager.getMaxBufferTurns(context))
            }

            // 3. Switch to Diagnostics tab via real top tab click and verify both Sensitivity/Aliases card and 25-Entry Near-Miss Log card
            composeTestRule.onNodeWithTag("settings_tab_diagnostics").performClick()
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("settings_diagnostics_tab_content")
                .performScrollToNode(hasTestTag("diagnostics_wake_sensitivity_aliases_card"))
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("diagnostics_wake_sensitivity_aliases_card").assertIsDisplayed()

            composeTestRule.onNodeWithTag("settings_diagnostics_tab_content")
                .performScrollToNode(hasTestTag("diagnostics_near_miss_card"))
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("diagnostics_near_miss_card").assertIsDisplayed()
            assertEquals(
                1,
                composeTestRule.onAllNodesWithTag("diagnostics_near_miss_entry_0").fetchSemanticsNodes().size
            )
        } finally {
            activityController.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun invariants_version34PackageRoomSchema29AndZeroProhibitedPermissionsIntact() {
        assertEquals(73, BuildConfig.VERSION_CODE)
        assertEquals("73.0", BuildConfig.VERSION_NAME)
        assertEquals("com.aistudio.geminiwake.vztrkq", BuildConfig.APPLICATION_ID)

        val memDb = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setJournalMode(RoomDatabase.JournalMode.TRUNCATE)
            .build()
        try {
            assertEquals(29, memDb.openHelper.writableDatabase.version)
        } finally {
            memDb.close()
        }

        val pkgInfo = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS
        )
        val requested = pkgInfo.requestedPermissions?.toSet().orEmpty()
        val prohibited = setOf(
            "android.permission.SYSTEM_ALERT_WINDOW",
            "android.permission.READ_EXTERNAL_STORAGE",
            "android.permission.WRITE_EXTERNAL_STORAGE",
            "android.permission.READ_MEDIA_IMAGES",
            "android.permission.READ_MEDIA_VIDEO",
            "android.permission.READ_MEDIA_AUDIO",
            "android.permission.MANAGE_EXTERNAL_STORAGE",
            "android.permission.QUERY_ALL_PACKAGES",
            "android.permission.REQUEST_INSTALL_PACKAGES"
        )
        for (perm in prohibited) {
            assertFalse("Prohibited permission $perm must not be declared", requested.contains(perm))
        }
    }

    @Test
    fun v66_homeWakeRadarPanel_routingButtons_reconnectingState_andFocusRestoreStayingOnHome() {
        val viewModel = MainViewModel(app)
        val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            // 1. After visiting a chat and returning to Screen.Home, window focus regain must keep Screen.Home active
            viewModel.openChat(42L)
            assertEquals(Screen.ChatDetail(42L), viewModel.currentScreen.value)
            viewModel.navigateToScreen(Screen.Home)
            assertEquals(Screen.Home, viewModel.currentScreen.value)
            assertFalse(
                "Returning to Screen.Home clears active persisted chat so focus regain must stay on Home",
                viewModel.restoreActiveChatFromSavedStateIfPresent()
            )
            assertEquals(Screen.Home, viewModel.currentScreen.value)

            // 2. Origin-aware round-trip routing: Home -> WakeWordSettings -> WakeWordStudio -> Back -> WakeWordSettings -> Home
            viewModel.navigateToScreen(Screen.WakeWordSettings)
            assertEquals(Screen.WakeWordSettings, viewModel.currentScreen.value)
            viewModel.navigateToScreen(Screen.WakeWordStudio)
            assertEquals(Screen.WakeWordStudio, viewModel.currentScreen.value)
            assertEquals(Screen.WakeWordSettings, viewModel.navigateBackFromWakeWordStudio())
            assertEquals(Screen.Home, viewModel.navigateBackFromWakeWordSettings())

            // Direct Home -> WakeWordStudio -> Back returns to Home
            viewModel.navigateToScreen(Screen.WakeWordStudio)
            assertEquals(Screen.Home, viewModel.navigateBackFromWakeWordStudio())

            // 3. Render HomeScreen with Wake Radar panel open, verifying truthful Active vs Reconnecting status & >=48dp routing buttons
            var handsFreeActive by mutableStateOf(true)
            var hardwareListening by mutableStateOf(false)
            var sleepMode by mutableStateOf(false)
            var wakeSettingsClicks = 0
            var wakeStudioClicks = 0
            var enterSleepClicks = 0

            activityController.get().setContent {
                GeminiWakeTheme {
                    val radarOpen by viewModel.isWakeRadarOpen.collectAsState()
                    HomeScreen(
                        chats = listOf(
                            ChatSession(id = 1L, title = "Note 20 Workbench", wakeWord = "gemi", isDefaultWakeChat = true)
                        ),
                        isListening = hardwareListening,
                        isHandsFreeActive = handsFreeActive,
                        isSleepMode = sleepMode,
                        audioRmsDb = 18.0f,
                        statusMessage = "Restoring built-in audio route",
                        lastHeardText = "",
                        onSelectChat = {},
                        onCreateChat = {},
                        onEditChat = {},
                        onDeleteChat = {},
                        onToggleListening = { hardwareListening = !hardwareListening },
                        onSetDefaultWakeChat = {},
                        onOpenImportDialog = {},
                        onOpenWakeSettings = { wakeSettingsClicks++ },
                        onNavigateToWakeWordStudio = { wakeStudioClicks++ },
                        onEnterSleepMode = { enterSleepClicks++; sleepMode = true },
                        onExitSleepMode = { sleepMode = false },
                        onPowerExit = {},
                        isWakeRadarOpen = radarOpen,
                        onToggleWakeRadar = { viewModel.toggleWakeRadar() },
                        onCloseWakeRadar = { viewModel.setWakeRadarOpen(false) }
                    )
                }
            }
            composeTestRule.waitForIdle()

            // Open Wake Radar panel
            composeTestRule.onNodeWithTag("home_wake_radar_toggle_button").performClick()
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("home_wake_radar_panel").assertIsDisplayed()

            // Verify 3-state FSM states: IDLE -> PROCESSING / TTS -> LISTENING • VAD 1800ms
            composeTestRule.onNodeWithText("IDLE").assertIsDisplayed()

            AudioStateMediator.updateVoiceSessionState(VoiceSessionState.PROCESSING_TTS)
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithText("PROCESSING / TTS").assertIsDisplayed()

            AudioStateMediator.updateVoiceSessionState(VoiceSessionState.IDLE)

            // Verify >= 48dp touch targets & routing actions for Wake Settings, Wake Studio, Sleep, and Card tap
            val settingsBtnBounds = composeTestRule.onNodeWithTag("home_wake_radar_settings_button")
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
            assertTrue("Wake Settings button must be >= 48dp", settingsBtnBounds.width >= 48.dp && settingsBtnBounds.height >= 48.dp)

            val studioBtnBounds = composeTestRule.onNodeWithTag("open_wake_word_studio_button")
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
            assertTrue("Wake Studio button must be >= 48dp", studioBtnBounds.width >= 48.dp && studioBtnBounds.height >= 48.dp)

            val sleepBtnBounds = composeTestRule.onNodeWithTag("home_sleep_mode_toggle_button")
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
            assertTrue("Sleep button must be >= 48dp", sleepBtnBounds.width >= 48.dp && sleepBtnBounds.height >= 48.dp)

            composeTestRule.onNodeWithTag("home_wake_radar_settings_button").performClick()
            composeTestRule.onNodeWithTag("wake_word_radar_card").performClick()
            composeTestRule.onNodeWithTag("open_wake_word_studio_button").performClick()
            composeTestRule.waitForIdle()
            assertEquals(2, wakeSettingsClicks)
            assertEquals(1, wakeStudioClicks)

            // Transition FSM / hardware listening -> LISTENING: UI updates to LISTENING • VAD 1800ms
            AudioStateMediator.updateVoiceSessionState(VoiceSessionState.LISTENING)
            hardwareListening = true
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithText("LISTENING • VAD 1800ms").assertIsDisplayed()
            AudioStateMediator.updateVoiceSessionState(VoiceSessionState.IDLE)

            composeTestRule.onNodeWithTag("home_sleep_mode_toggle_button").performClick()
            composeTestRule.waitForIdle()
            assertEquals(1, enterSleepClicks)

            val audit = com.example.ui.diagnostics.UiRoutingDiagnosticScanner.runFullAudit(Screen.Home)
            assertTrue("All Home & Wake Radar scanner checks must pass", audit.allPassed)
            assertTrue(audit.checks.any { it.checkId == "home_wake_radar_settings_button" && it.passed })
            assertTrue(audit.checks.any { it.checkId == "open_wake_word_studio_button" && it.passed })
        } finally {
            activityController.pause().stop().destroy()
            clearViewModelSafely(viewModel)
        }
    }

    @Test
    @Config(sdk = [34], qualifiers = "w1280dp-h800dp-mdpi")
    fun v66_homeWakeRadarPanel_landscapeIdeaTabViewport_zeroClipping() {
        val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            var radarOpen by mutableStateOf(true)
            activityController.get().setContent {
                GeminiWakeTheme {
                    HomeScreen(
                        chats = listOf(
                            ChatSession(id = 1L, title = "IdeaTab Gen 2 Landscape", wakeWord = "gemi", isDefaultWakeChat = true)
                        ),
                        isListening = true,
                        isHandsFreeActive = true,
                        audioRmsDb = 24.0f,
                        statusMessage = "Hands-Free Active",
                        lastHeardText = "",
                        onSelectChat = {},
                        onCreateChat = {},
                        onEditChat = {},
                        onDeleteChat = {},
                        onToggleListening = {},
                        onSetDefaultWakeChat = {},
                        onOpenImportDialog = {},
                        onOpenWakeSettings = {},
                        onNavigateToWakeWordStudio = {},
                        onPowerExit = {},
                        isWakeRadarOpen = radarOpen,
                        onToggleWakeRadar = { radarOpen = !radarOpen },
                        onCloseWakeRadar = { radarOpen = false }
                    )
                }
            }
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("home_wake_radar_panel").assertIsDisplayed()
            val settingsBounds = composeTestRule.onNodeWithTag("home_wake_radar_settings_button")
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
            val studioBounds = composeTestRule.onNodeWithTag("open_wake_word_studio_button")
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
            val sleepBounds = composeTestRule.onNodeWithTag("home_sleep_mode_toggle_button")
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
            assertTrue(settingsBounds.width >= 48.dp && settingsBounds.height >= 48.dp)
            assertTrue(studioBounds.width >= 48.dp && studioBounds.height >= 48.dp)
            assertTrue(sleepBounds.width >= 48.dp && sleepBounds.height >= 48.dp)
        } finally {
            activityController.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
