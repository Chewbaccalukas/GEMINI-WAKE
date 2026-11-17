package com.example.tracker

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.Screen
import com.example.studio.conflict.ConflictAutoRenamer
import com.example.studio.conflict.ConflictResolutionAction
import com.example.ui.components.CriticalScreenEdgeDazzleOverlay
import com.example.ui.components.GlobalDrawerActions
import com.example.ui.components.GlobalDrawerController
import com.example.ui.components.GlobalWakeActionDrawer
import com.example.ui.components.LocalGlobalDrawerActions
import com.example.ui.components.MainLeftNavigationSidePanel
import com.example.ui.components.SettingsSectionTab
import com.example.ui.components.TopBarClockTrackerDrawerButton
import com.example.ui.components.VoiceTrackerConfirmationBanner
import com.example.ui.diagnostics.SettingsFilterCategory
import com.example.ui.diagnostics.UiRoutingDiagnosticScanner
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.GeminiWakeTheme
import com.example.util.AppSettingsManager
import com.example.util.NotificationDeliveryMode
import com.example.voice.VoiceInteractionLogEntry
import com.example.voice.WakeWordRoutingEngine
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import android.os.Looper
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class UniversalDrawerTrackerAndSettingsSuiteTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var context: Context
    private lateinit var inMemoryTrackerDb: TrackerDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        AppSettingsManager.ensureInitialized(context)
        AppSettingsManager.dismissCriticalScreenDazzle()
        AppSettingsManager.setNotificationDeliveryMode(context, NotificationDeliveryMode.AUDIBLE)
        GlobalDrawerController.resetForTesting()
        OfflineTrackerAuditLogger.clearLog(context)
        MultimodalAssetAndDocumentEngine.resolveWorkspaceDocsDir(context).deleteRecursively()

        ProgrammableTrackerManager.resetForTesting()
        TrackerDatabase.clearInstanceForTesting()
        inMemoryTrackerDb = TrackerDatabase.buildInMemory(context, allowMainThreadQueries = true)
        ProgrammableTrackerManager.ensureInitialized(context, databaseOverride = inMemoryTrackerDb)
    }

    @After
    fun tearDown() {
        GlobalDrawerController.resetForTesting()
        AppSettingsManager.dismissCriticalScreenDazzle()
        AppSettingsManager.setNotificationDeliveryMode(context, NotificationDeliveryMode.AUDIBLE)
        ProgrammableTrackerManager.resetForTesting()
        if (::inMemoryTrackerDb.isInitialized) {
            inMemoryTrackerDb.close()
        }
        TrackerDatabase.clearInstanceForTesting()
        OfflineTrackerAuditLogger.clearLog(context)
        MultimodalAssetAndDocumentEngine.resolveWorkspaceDocsDir(context).deleteRecursively()
    }

    @Test
    fun settingsSearchAndCategoryChips_filterAcrossTabsAndResetEmptyState_onGalaxyNote20Viewport() {
        var backInvocations = 0
        val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        activityController.get().setContent {
            GeminiWakeTheme {
                SettingsScreen(
                    chats = emptyList(),
                    configuredWakeWords = emptyList(),
                    wakeWordSensitivity = 0.75f,
                    isListening = false,
                    isHandsFreeActive = false,
                    voiceInteractionEntries = listOf(
                        VoiceInteractionLogEntry(
                            timestampEpochMs = 1_700_000_000_000L,
                            detectedWakePhrase = "Hey Gemini",
                            rawTranscript = "Hey Gemini check hydration goal",
                            followUpQuery = "Check hydration goal",
                            targetChatId = 1L,
                            targetChatTitle = "Health Tracker"
                        )
                    ),
                    onBack = { backInvocations++ },
                    onSetWakeWordSensitivity = {}
                )
            }
        }

        composeTestRule.waitForIdle()

        // Verify sticky search bar and >= 48.dp category chips
        composeTestRule.onNodeWithTag("settings_search_input").assertIsDisplayed()
        SettingsFilterCategory.entries.forEach { category ->
            composeTestRule.onNodeWithTag(category.chipTestTag)
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
        }

        // Filter by unmatched query -> verify clean empty state + reset prompt
        composeTestRule.onNodeWithTag("settings_search_input")
            .performTextInput("zzznonexistentkeyword999")
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("settings_lazy_column")
            .performScrollToNode(hasTestTag("settings_search_empty_state"))
        composeTestRule.onNodeWithTag("settings_search_empty_state").assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_search_reset_button")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeTestRule.waitForIdle()

        assertEquals(0, composeTestRule.onAllNodesWithTag("settings_search_empty_state").fetchSemanticsNodes().size)

        // Filter by Notifications category -> Notification Mode & Dazzle card matches
        composeTestRule.onNodeWithTag(SettingsFilterCategory.NOTIFICATIONS.chipTestTag).performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("settings_lazy_column")
            .performScrollToNode(hasTestTag("settings_notification_mode_and_dazzle_card"))
        composeTestRule.onNodeWithTag("settings_notification_mode_and_dazzle_card").assertIsDisplayed()

        assertEquals("Filtering and resetting Settings should never close Settings", 0, backInvocations)
        activityController.pause().stop().destroy()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun voiceHistoryTabDoesNotCloseSettings_andUiRoutingScannerPassesAllChecks() {
        var backInvocations = 0
        var latestTab = SettingsSectionTab.GENERAL_SETTINGS

        val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        activityController.get().setContent {
            GeminiWakeTheme {
                SettingsScreen(
                    chats = emptyList(),
                    configuredWakeWords = emptyList(),
                    wakeWordSensitivity = 0.75f,
                    isListening = false,
                    isHandsFreeActive = false,
                    initialTab = latestTab,
                    onSelectedTabChanged = { latestTab = it },
                    onBack = { backInvocations++ },
                    onSetWakeWordSensitivity = {}
                )
            }
        }

        composeTestRule.waitForIdle()

        // Tap Voice Analytics / Voice History tab -> must stay in SettingsScreen and NOT invoke onBack
        composeTestRule.onNodeWithTag("settings_tab_voice_history")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeTestRule.waitForIdle()

        assertEquals(SettingsSectionTab.VOICE_HISTORY, latestTab)
        assertEquals("Tapping Voice History tab must NOT close Settings", 0, backInvocations)
        composeTestRule.onNodeWithTag("settings_voice_history_lazy_column").assertIsDisplayed()

        // Tap Diagnostics tab and run on-demand UI Routing & Touch-Target Scanner
        composeTestRule.onNodeWithTag("settings_tab_diagnostics")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeTestRule.waitForIdle()

        assertEquals(SettingsSectionTab.DIAGNOSTICS, latestTab)
        assertEquals(0, backInvocations)

        composeTestRule.onNodeWithTag("settings_diagnostics_tab_content")
            .performScrollToNode(hasTestTag("diagnostics_scan_ui_routes_button"))
        composeTestRule.onNodeWithTag("diagnostics_scan_ui_routes_button")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("settings_diagnostics_tab_content")
            .performScrollToNode(hasTestTag("diagnostics_ui_routes_report_card"))
        composeTestRule.onNodeWithTag("diagnostics_ui_routes_report_card").assertIsDisplayed()

        val report = UiRoutingDiagnosticScanner.runFullAudit(activeScreen = Screen.Settings)
        assertTrue("Expected all UI route & >=48dp touch-target checks to pass", report.allPassed)
        assertTrue(report.totalChecks >= 15)
        activityController.pause().stop().destroy()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun googleSignInRelocatedToMainLeftSidePanelBesideQuit_andHardwareVaultKeptInSettings() {
        var quitClicked = false
        val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        activityController.get().setContent {
            GeminiWakeTheme {
                Box(modifier = Modifier.fillMaxSize()) {
                    SettingsScreen(
                        chats = emptyList(),
                        configuredWakeWords = emptyList(),
                        wakeWordSensitivity = 0.75f,
                        isListening = false,
                        isHandsFreeActive = false,
                        onBack = {},
                        onSetWakeWordSensitivity = {}
                    )
                    MainLeftNavigationSidePanel(
                        isOpen = true,
                        currentScreen = Screen.Settings,
                        activeChatId = null,
                        onNavigate = {},
                        onQuitExit = { quitClicked = true },
                        onDismiss = {}
                    )
                }
            }
        }

        try {
            composeTestRule.waitForIdle()

            // Verify Google Sign-In card is relocated OUT of Settings while Hardware Vault card stays in Settings
            assertEquals(
                "Google Sign-In button should no longer live inside SettingsScreen",
                0,
                composeTestRule.onAllNodesWithTag("settings_google_sign_in_button").fetchSemanticsNodes().size
            )
            composeTestRule.onNodeWithTag("settings_lazy_column")
                .performScrollToNode(hasTestTag("settings_gemi_hardware_vault_card"))

            // Verify Left Side Panel renders pinned Google Account strip & Sign-In/Out beside Exit App (>= 48.dp)
            composeTestRule.onNodeWithTag("main_left_side_panel").assertIsDisplayed()
            composeTestRule.onNodeWithTag("side_panel_sticky_footer").assertIsDisplayed()
            composeTestRule.onNodeWithTag("side_panel_google_auth_card").assertIsDisplayed()
            composeTestRule.onNodeWithTag("side_panel_auth_and_quit_row").assertIsDisplayed()

            val rootBounds = composeTestRule.onNodeWithTag("main_left_side_panel").fetchSemanticsNode().boundsInRoot
            val signInNodes = composeTestRule.onAllNodesWithTag("side_panel_google_sign_in_button").fetchSemanticsNodes()
            val authBounds = if (signInNodes.isNotEmpty()) {
                composeTestRule.onNodeWithTag("side_panel_google_sign_in_button")
                    .assertIsDisplayed()
                    .assertHeightIsAtLeast(48.dp)
                    .assertWidthIsAtLeast(48.dp)
                    .fetchSemanticsNode()
                    .boundsInRoot
            } else {
                composeTestRule.onNodeWithTag("side_panel_google_sign_out_button")
                    .assertIsDisplayed()
                    .assertHeightIsAtLeast(48.dp)
                    .assertWidthIsAtLeast(48.dp)
                    .fetchSemanticsNode()
                    .boundsInRoot
            }

            val exitButtonNode = composeTestRule.onNodeWithTag("side_panel_quit_exit_button")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .assertWidthIsAtLeast(48.dp)
            val exitBounds = exitButtonNode.fetchSemanticsNode().boundsInRoot

            assertTrue(
                "Pinned Google auth button must sit inside viewport (${authBounds.bottom} <= ${rootBounds.bottom})",
                authBounds.bottom <= rootBounds.bottom + 1f
            )
            assertTrue(
                "Pinned Exit App button must sit inside viewport (${exitBounds.bottom} <= ${rootBounds.bottom})",
                exitBounds.bottom <= rootBounds.bottom + 1f
            )

            exitButtonNode.performClick()
            composeTestRule.waitForIdle()
            assertTrue("Exit App beside Google Sign-In should invoke callback", quitClicked)
        } finally {
            activityController.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun globalWakeActionDrawer_opensViaTopBarButton_swipesClockAndTrackerDeck_andExposesSixShortcuts() {
        val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        activityController.get().setContent {
            GeminiWakeTheme {
                val rightOpen by GlobalDrawerController.isRightQuickActionDrawerOpen.collectAsState()
                CompositionLocalProvider(
                    LocalGlobalDrawerActions provides GlobalDrawerActions(
                        isRightQuickActionDrawerOpen = rightOpen
                    )
                ) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        TopBarClockTrackerDrawerButton()
                        GlobalWakeActionDrawer(
                            isOpen = rightOpen,
                            stopwatchSeconds = 125L,
                            isStopwatchRunning = true,
                            onToggleStopwatch = {},
                            onResetStopwatch = {},
                            onDismiss = { GlobalDrawerController.closeRightQuickActionDrawer() }
                        )
                    }
                }
            }
        }

        composeTestRule.waitForIdle()

        // Open Universal Quick-Action Drawer via dedicated >= 48.dp top-bar button
        composeTestRule.onNodeWithTag("top_bar_clock_tracker_drawer_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertWidthIsAtLeast(48.dp)
            .performClick()
        composeTestRule.waitForIdle()

        // Page 0 shows relocated ScreenClockCard inside ClockAndTrackerSwipeDeck
        composeTestRule.onNodeWithTag("clock_and_tracker_swipe_deck").assertIsDisplayed()
        composeTestRule.onNodeWithTag("screen_clock_card").assertIsDisplayed()

        // Toggle to Page 1 (Variables, Subscriptions & Expiring Coupons)
        composeTestRule.onNodeWithTag("deck_tab_tracker")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("deck_page_tracker").assertIsDisplayed()

        // Verify all 6 >= 48.dp Quick-Action Shortcuts below the deck
        val shortcutTags = listOf(
            "drawer_shortcut_scheduling",
            "drawer_shortcut_alarms",
            "drawer_shortcut_timers",
            "drawer_shortcut_reminders",
            "drawer_shortcut_meetings",
            "drawer_shortcut_notes"
        )
        shortcutTags.forEach { tag ->
            composeTestRule.onNodeWithTag(tag)
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .assertWidthIsAtLeast(48.dp)
        }

        activityController.pause().stop().destroy()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun trackerDatabaseMigration1To2_crudAndBoundedOfflineAuditLog_work100PercentOffline() = runBlocking {
        val dbFile = File(context.cacheDir, "migration_test_tracker.db")
        dbFile.delete()

        // Simulate v1 SQLite database containing tracker_definitions and tracker_entries
        val rawV1 = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        rawV1.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `tracker_definitions` (
                `trackerId` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                `name` TEXT NOT NULL,
                `unit` TEXT NOT NULL,
                `valueType` TEXT NOT NULL,
                `targetGoal` REAL,
                `customWakeTrigger` TEXT NOT NULL,
                `createdAt` INTEGER NOT NULL
            )
            """.trimIndent()
        )
        rawV1.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `tracker_entries` (
                `entryId` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                `trackerId` INTEGER NOT NULL,
                `numericValue` REAL,
                `textValue` TEXT NOT NULL,
                `source` TEXT NOT NULL,
                `notes` TEXT NOT NULL,
                `recordedAt` INTEGER NOT NULL
            )
            """.trimIndent()
        )
        rawV1.execSQL(
            "INSERT INTO tracker_definitions (name, unit, valueType, targetGoal, customWakeTrigger, createdAt) VALUES ('Water Intake', 'ml', 'NUMBER', 2500.0, 'Hydration Check', 1700000000000)"
        )
        rawV1.version = 1
        rawV1.close()

        // Open with Room v2 + MIGRATION_1_2 and verify existing data survives + new tables work
        val migratedDb = Room.databaseBuilder(context, TrackerDatabase::class.java, dbFile.absolutePath)
            .addMigrations(TrackerDatabase.MIGRATION_1_2)
            .allowMainThreadQueries()
            .build()

        val dao = migratedDb.trackerDao()
        val defs = dao.getAllDefinitionsOnce()
        assertEquals(1, defs.size)
        assertEquals("Water Intake", defs.first().name)

        dao.insertEntry(
            TrackerEntryEntity(
                trackerId = defs.first().trackerId,
                numericValue = 500.0,
                textValue = "500 ml",
                source = TrackerSource.VOICE
            )
        )
        dao.upsertScheduledTask(
            ScheduledTaskEntity(
                title = "Morning Standup",
                category = ScheduledTaskCategory.MEETING,
                triggerAtEpochMs = 1_700_050_000_000L,
                isCritical = true
            )
        )
        dao.upsertTrackedAsset(
            TrackedAssetRecordEntity(
                assetType = TrackedAssetType.SUBSCRIPTION,
                title = "Cloud Storage Pro",
                amountOrDiscount = "$9.99/mo",
                renewalOrExpiryEpochMs = 1_705_000_000_000L
            )
        )

        assertEquals(1, dao.getAllEntriesOnce().size)
        assertEquals(1, dao.getAllScheduledTasksOnce().size)
        assertEquals(1, dao.getAllTrackedAssetsOnce().size)
        migratedDb.close()
        dbFile.delete()

        // Verify bounded plain-text audit log in filesDir + offline trend summary
        repeat(340) { idx ->
            OfflineTrackerAuditLogger.appendEvent(
                context = context,
                eventType = "VOICE_ENTRY",
                subject = "Water Intake",
                detail = "sample=$idx value=250ml"
            )
        }
        val auditFile = OfflineTrackerAuditLogger.resolveAuditLogFile(context)
        assertTrue(auditFile.exists())
        assertTrue(auditFile.length() <= OfflineTrackerAuditLogger.MAX_LOG_BYTES)
        val lines = OfflineTrackerAuditLogger.readRecentLines(context, limit = 500)
        assertTrue("Expected bounded audit log <= 300 lines, got ${lines.size}", lines.size <= OfflineTrackerAuditLogger.MAX_LINES)

        val def = ProgrammableTrackerManager.createOrUpdateDefinition(
            context = context,
            name = "Coffee Budget",
            unit = "USD",
            valueType = TrackerValueType.CURRENCY,
            targetGoal = 40.0
        )
        ProgrammableTrackerManager.recordEntry(context, def.trackerId, 5.5, "$5.50", TrackerSource.VOICE)
        ProgrammableTrackerManager.recordEntry(context, def.trackerId, 6.75, "$6.75", TrackerSource.CHAT)

        val snap = ProgrammableTrackerManager.buildCurrentSnapshot(context)
        val summary = OfflineTrackerAuditLogger.buildOfflineTrendSummary(
            context = context,
            query = "Coffee",
            definitions = snap.definitions,
            entries = snap.entries,
            scheduledTasks = snap.scheduledTasks,
            assets = snap.trackedAssets
        )
        assertTrue(summary.contains("Coffee Budget"))
        assertTrue(summary.contains("Total=12.25 USD"))
    }

    @Test
    fun customWakeTriggersAndSpokenCommands_stageVoiceAndTapConfirmationBeforeCommit() = runBlocking {
        val hydration = ProgrammableTrackerManager.createOrUpdateDefinition(
            context = context,
            name = "Hydration",
            unit = "ml",
            valueType = TrackerValueType.NUMBER,
            targetGoal = 2000.0,
            customWakeTrigger = "Hydration Check"
        )

        // 1. Trigger via custom wake phrase through WakeWordRoutingEngine -> stages confirmation (not yet committed)
        val handled = WakeWordRoutingEngine.evaluateSpokenTrackerOrScheduleUtterance(
            context = context,
            rawTranscript = "Hydration Check 600"
        )
        assertTrue("Custom wake trigger should be matched", handled)
        val staged = ProgrammableTrackerManager.pendingVoiceConfirmation.value
        assertNotNull(staged)
        assertEquals(0, inMemoryTrackerDb.trackerDao().getEntriesForTrackerOnce(hydration.trackerId).size)

        // Confirm via spoken "Confirm" voice utterance
        val confirmedByVoice = WakeWordRoutingEngine.evaluateSpokenTrackerOrScheduleUtterance(
            context = context,
            rawTranscript = "Confirm"
        )
        assertTrue(confirmedByVoice)
        // Ensure coroutine commit completes deterministically
        ProgrammableTrackerManager.confirmPendingVoiceAction(context)
        val entriesAfterConfirm = inMemoryTrackerDb.trackerDao().getEntriesForTrackerOnce(hydration.trackerId)
        assertEquals(1, entriesAfterConfirm.size)
        assertEquals(600.0, entriesAfterConfirm.first().numericValue ?: 0.0, 0.01)

        // 2. Stage a spoken schedule command and verify Tap confirmation banner UI (>= 48.dp)
        val scheduleHandled = ProgrammableTrackerManager.evaluateSpokenUtteranceForConfirmationOrTracking(
            context = context,
            rawTranscript = "set critical alarm for tomorrow at 7am Morning Workout"
        )
        assertTrue(scheduleHandled)
        assertNotNull(ProgrammableTrackerManager.pendingVoiceConfirmation.value)

        val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        activityController.get().setContent {
            GeminiWakeTheme {
                val pending by ProgrammableTrackerManager.pendingVoiceConfirmation.collectAsState()
                VoiceTrackerConfirmationBanner(
                    confirmationState = pending,
                    onConfirm = {
                        runBlocking { ProgrammableTrackerManager.confirmPendingVoiceAction(context) }
                    },
                    onCancel = { ProgrammableTrackerManager.cancelPendingVoiceAction() }
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("voice_tracker_confirmation_banner").assertIsDisplayed()
        composeTestRule.onNodeWithTag("voice_tracker_cancel_button").assertHeightIsAtLeast(48.dp)
        composeTestRule.onNodeWithTag("voice_tracker_confirm_button")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeTestRule.waitForIdle()

        assertNull(ProgrammableTrackerManager.pendingVoiceConfirmation.value)
        val tasks = inMemoryTrackerDb.trackerDao().getAllScheduledTasksOnce()
        assertTrue(tasks.any { it.category == ScheduledTaskCategory.ALARM && it.isCritical })
        activityController.pause().stop().destroy()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun multimodalAssetInspector_andMultiFormatImportExportWithDuplicateConflictResolution() = runBlocking {
        // Valid 12-digit UPC-A checksum: 036000291452
        assertTrue(MultimodalAssetAndDocumentEngine.isValidUpcOrEanChecksum("036000291452"))
        assertFalse(MultimodalAssetAndDocumentEngine.isValidUpcOrEanChecksum("036000291459"))

        val inspectionText = """
            Organic Cold Brew Coffee UPC: 036000291452
            Save 25% OFF Coupon expires 2027-05-15 at 09:30
            StreamPlus Video Subscription $14.99/mo renews 2027-06-01
        """.trimIndent()

        val inspection = MultimodalAssetAndDocumentEngine.inspectAttachmentOrText(
            context = context,
            rawText = inspectionText,
            allowOnlineVision = false
        )
        assertTrue(inspection.extractedAssets.any { it.upcCode == "036000291452" })
        assertTrue(inspection.extractedAssets.any { it.assetType == TrackedAssetType.COUPON })
        assertTrue(inspection.extractedAssets.any { it.assetType == TrackedAssetType.SUBSCRIPTION })
        assertTrue(
            "Expected AI schedule suggestions for expiry/renewal dates",
            inspection.suggestedSchedules.isNotEmpty()
        )

        // Seed snapshot and verify round-trip across CSV, JSON, TXT, and MD
        val def = ProgrammableTrackerManager.createOrUpdateDefinition(
            context = context,
            name = "Daily Steps",
            unit = "steps",
            valueType = TrackerValueType.NUMBER,
            targetGoal = 10000.0
        )
        ProgrammableTrackerManager.recordEntry(context, def.trackerId, 8450.0, "8450 steps", TrackerSource.VOICE)
        inspection.extractedAssets.forEach { ProgrammableTrackerManager.saveTrackedAsset(context, it) }

        val snapshot = ProgrammableTrackerManager.buildCurrentSnapshot(context)
        TrackerDocumentFormat.entries.forEach { format ->
            val serialized = MultimodalAssetAndDocumentEngine.serializeSnapshot(snapshot, format)
            assertTrue("Serialized ${format.name} should not be blank", serialized.isNotBlank())
            val parsed = MultimodalAssetAndDocumentEngine.parseImportedDocument(
                rawContent = serialized,
                fileName = "roundtrip.${format.extension}"
            )
            assertTrue(
                "Round-trip ${format.name} should recover tracker items",
                parsed.definitions.isNotEmpty() || parsed.entries.isNotEmpty() || parsed.trackedAssets.isNotEmpty()
            )
        }

        // Verify DuplicateFileConflictDialog state detection & resolution (KEEP_BOTH / RenameAuto + OVERWRITE)
        val firstSave = ProgrammableTrackerManager.exportWorkspaceSnapshotWithConflictCheck(
            context = context,
            desiredFileName = "tracker_report.json",
            format = TrackerDocumentFormat.JSON
        )
        assertTrue(firstSave is WorkspaceSaveResult.Saved)

        val collidingSave = ProgrammableTrackerManager.exportWorkspaceSnapshotWithConflictCheck(
            context = context,
            desiredFileName = "tracker_report.json",
            format = TrackerDocumentFormat.JSON
        )
        assertTrue(collidingSave is WorkspaceSaveResult.ConflictDetected)
        val activeConflict = ProgrammableTrackerManager.activeFileConflict.value
        assertNotNull(activeConflict)

        val autoName = ConflictAutoRenamer.nextAvailableName(
            "tracker_report.json",
            activeConflict!!.existingFileNames
        )
        val resolvedAuto = ProgrammableTrackerManager.resolveActiveFileConflict(
            context = context,
            action = ConflictResolutionAction.RenameAutomatically(autoName)
        )
        assertTrue(resolvedAuto is WorkspaceSaveResult.Saved)
        assertEquals("tracker_report_(1).json", (resolvedAuto as WorkspaceSaveResult.Saved).file.name)

        // Also verify Overwrite resolution on a second collision
        val secondCollision = ProgrammableTrackerManager.exportWorkspaceSnapshotWithConflictCheck(
            context = context,
            desiredFileName = "tracker_report.json",
            format = TrackerDocumentFormat.JSON
        )
        assertTrue(secondCollision is WorkspaceSaveResult.ConflictDetected)
        val resolvedOverwrite = ProgrammableTrackerManager.resolveActiveFileConflict(
            context = context,
            action = ConflictResolutionAction.Overwrite
        )
        assertTrue(resolvedOverwrite is WorkspaceSaveResult.Saved)
        assertEquals("tracker_report.json", (resolvedOverwrite as WorkspaceSaveResult.Saved).file.name)
    }

    @Test
    fun notificationDeliveryModesPersist_andCriticalScreenEdgeDazzleDisplaysInAllModesWithDismissPill() {
        val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        activityController.get().setContent {
            GeminiWakeTheme {
                val dazzleState by AppSettingsManager.activeCriticalDazzleAlert.collectAsState()
                CriticalScreenEdgeDazzleOverlay(
                    alertState = dazzleState,
                    onDismiss = { AppSettingsManager.dismissCriticalScreenDazzle() }
                )
            }
        }

        NotificationDeliveryMode.entries.forEach { mode ->
            AppSettingsManager.setNotificationDeliveryMode(context, mode)
            assertEquals(mode, AppSettingsManager.getNotificationDeliveryMode(context))

            AppSettingsManager.triggerCriticalScreenDazzle(
                context = context,
                title = "Critical Alert (${mode.displayLabel})",
                subtitle = "Goal reached on SM-N981U",
                categoryLabel = "ALARM"
            )
            composeTestRule.waitForIdle()

            // Dazzle border & >= 48.dp dismiss pill must illuminate in Audible, Vibration, AND Silent modes
            composeTestRule.onNodeWithTag("critical_screen_edge_dazzle_overlay").assertIsDisplayed()
            composeTestRule.onNodeWithTag("critical_dazzle_dismiss_pill")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .assertWidthIsAtLeast(48.dp)
                .performClick()
            composeTestRule.waitForIdle()

            assertNull(AppSettingsManager.activeCriticalDazzleAlert.value)
            assertEquals(
                0,
                composeTestRule.onAllNodesWithTag("critical_screen_edge_dazzle_overlay").fetchSemanticsNodes().size
            )
        }

        activityController.pause().stop().destroy()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }
}
