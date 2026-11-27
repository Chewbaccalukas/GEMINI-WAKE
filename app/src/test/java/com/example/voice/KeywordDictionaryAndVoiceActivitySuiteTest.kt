package com.example.voice

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.ClipboardManager
import android.content.Context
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
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.ChatSession
import com.example.ui.components.DraggableSyncStatusBarPill
import com.example.ui.components.SettingsKeywordDictionaryTabContent
import com.example.ui.components.TopBarVoiceActivityBadge
import com.example.ui.theme.AppTheme
import com.example.ui.theme.GeminiWakeTheme
import com.example.util.AppSettingsManager
import com.example.util.KeywordDictionaryLogExporter
import com.example.util.KeywordDictionaryLogManager
import com.example.util.KeywordDictionaryStatsSnapshot
import com.example.util.KeywordLogExportFormat
import com.example.util.ReplyNotificationHelper
import org.json.JSONObject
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
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class KeywordDictionaryAndVoiceActivitySuiteTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        AppSettingsManager.ensureInitialized(context)
        KeywordDictionaryLogManager.ensureInitialized(context)
        KeywordDictionaryLogManager.clearLogs(context)
        ReplyNotificationHelper.resetVoiceHealthAlertCooldownForTest()
    }

    @After
    fun tearDown() {
        composeTestRule.mainClock.autoAdvance = true
        KeywordDictionaryLogManager.clearLogs(context)
        ReplyNotificationHelper.resetVoiceHealthAlertCooldownForTest()
    }

    @Test
    fun guard1_utteranceShapeFilterTriggersShortAndBoundaryCommands_andIgnoresLongMidSentenceDictation() {
        val rules = listOf(
            KeywordDictionaryRule(
                id = "rule_settings",
                keyword = "open settings",
                aliases = listOf("app settings"),
                matchMode = KeywordMatchMode.WHOLE_WORD,
                targetType = KeywordTargetType.APP_FUNCTION,
                functionType = KeywordAppFunction.OPEN_SETTINGS
            ),
            KeywordDictionaryRule(
                id = "rule_budget_chat",
                keyword = "budget tracker",
                aliases = listOf("finance sheet"),
                matchMode = KeywordMatchMode.WHOLE_WORD,
                targetType = KeywordTargetType.CHAT_ID,
                targetChatId = 42L,
                targetChatTitle = "Monthly Budget"
            )
        )

        // 1. Short <= 6 words triggers cleanly even when preceded by filler words
        val shortHit = KeywordDictionaryEngine.evaluateSpokenInput(
            spokenTranscript = "please switch to budget tracker now",
            rules = rules,
            availableChatIds = setOf(42L)
        )
        assertEquals(KeywordEvaluationOutcome.MATCHED_CHAT, shortHit.outcome)
        assertEquals("rule_budget_chat", shortHit.matchedRule?.id)
        assertTrue(shortHit.utteranceShapePassed)
        assertTrue(shortHit.requiresCancellableConfirmation)

        // 2. Long > 6 words triggers ONLY when keyword begins at tokens 1..3 (index 0..2)
        val boundaryLongHit = KeywordDictionaryEngine.evaluateSpokenInput(
            spokenTranscript = "hey open settings right away so I can review my audio profile",
            rules = rules,
            availableChatIds = setOf(42L)
        )
        assertEquals(KeywordEvaluationOutcome.MATCHED_FUNCTION, boundaryLongHit.outcome)
        assertEquals("rule_settings", boundaryLongHit.matchedRule?.id)
        assertEquals(1, boundaryLongHit.matchPositionTokenIndex)
        assertTrue(boundaryLongHit.utteranceShapePassed)

        // 3. Long > 6 words with mid-sentence match (index >= 3) is safely ignored as conversational dictation
        val midSentenceIgnored = KeywordDictionaryEngine.evaluateSpokenInput(
            spokenTranscript = "I had to open settings on my home router yesterday afternoon",
            rules = rules,
            availableChatIds = setOf(42L)
        )
        assertEquals(KeywordEvaluationOutcome.IGNORED_CONVERSATIONAL_CONTEXT, midSentenceIgnored.outcome)
        assertFalse(midSentenceIgnored.utteranceShapePassed)
        assertNull(midSentenceIgnored.matchedRule)
    }

    @Test
    fun dictionarySearchFiltersByKeywordAliasChatIdAndTargetType() {
        val rules = listOf(
            KeywordDictionaryRule(
                id = "r1",
                keyword = "work notes",
                aliases = listOf("standup summary"),
                targetType = KeywordTargetType.CHAT_ID,
                targetChatId = 108L,
                targetChatTitle = "Engineering Standup",
                isEnabled = true
            ),
            KeywordDictionaryRule(
                id = "r2",
                keyword = "quiet toggle",
                targetType = KeywordTargetType.APP_FUNCTION,
                functionType = KeywordAppFunction.TOGGLE_QUIET_MODE,
                isEnabled = false
            )
        )

        assertEquals(1, KeywordDictionaryEngine.filterRules(rules, "standup").size)
        assertEquals(1, KeywordDictionaryEngine.filterRules(rules, "108").size)
        assertEquals(
            1,
            KeywordDictionaryEngine.filterRules(rules, "", KeywordTargetType.APP_FUNCTION, onlyEnabled = false).size
        )
        assertEquals(1, KeywordDictionaryEngine.filterRules(rules, "", null, onlyEnabled = true).size)
    }

    @Test
    fun guard4_exporterCapsAt500RecordsAndProducesValidOutputsForAllSixFormats() {
        val rules = listOf(
            KeywordDictionaryRule(
                id = "rule_chat_7",
                keyword = "travel plan",
                targetType = KeywordTargetType.CHAT_ID,
                targetChatId = 7L,
                targetChatTitle = "Japan Trip"
            )
        )
        val entries = (1..620).map { idx ->
            KeywordDictionaryLogEntry(
                id = "log_$idx",
                timestampMs = 1_700_000_000_000L + idx * 1000L,
                spokenTranscript = "travel plan item $idx",
                normalizedInput = "travel plan item $idx",
                wordCount = 4,
                matchPositionTokenIndex = 0,
                outcome = KeywordEvaluationOutcome.MATCHED_CHAT,
                matchedRuleId = "rule_chat_7",
                matchedKeyword = "travel plan",
                confidenceScore = 0.96f,
                parseDurationMs = 0.42,
                resolvedTargetSummary = "Japan Trip (#7)",
                utteranceShapePassed = true,
                debugTrace = "Matched #7"
            )
        }
        val stats = KeywordDictionaryStatsSnapshot(
            totalEvaluations = 620,
            matchedChatsCount = 620,
            matchRatePercent = 100f,
            averageParseLatencyMs = 0.42
        )

        val txt = KeywordDictionaryLogExporter.buildTxtReport(rules, entries, stats)
        assertTrue(txt.contains("Records Included: 500 (Max cap: 500)"))

        val md = KeywordDictionaryLogExporter.buildMarkdownReport(rules, entries, stats)
        assertTrue(md.contains("# Gemi Applied Keyword Dictionary Log Catalog"))
        assertTrue(md.contains("| Metric | Value |"))

        val jsonStr = KeywordDictionaryLogExporter.buildJsonReport(rules, entries, stats)
        val jsonObj = JSONObject(jsonStr)
        assertEquals(500, jsonObj.getInt("exportedRecordCount"))
        assertEquals(500, jsonObj.getJSONArray("entries").length())

        val csv = KeywordDictionaryLogExporter.buildCsvReport(entries)
        val csvDataRows = csv.trim().lines().drop(1)
        assertEquals(500, csvDataRows.size)

        val docxBytes = KeywordDictionaryLogExporter.buildDocxBytes(rules, entries, stats)
        assertTrue(docxBytes.size > 200)
        assertEquals('P'.code.toByte(), docxBytes[0])
        assertEquals('K'.code.toByte(), docxBytes[1])
        val zipEntries = mutableSetOf<String>()
        ZipInputStream(ByteArrayInputStream(docxBytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                zipEntries.add(entry.name)
                entry = zis.nextEntry
            }
        }
        assertTrue("[Content_Types].xml" in zipEntries)
        assertTrue("_rels/.rels" in zipEntries)
        assertTrue("word/document.xml" in zipEntries)

        val pdfBytes = KeywordDictionaryLogExporter.buildPdfBytes(rules, entries, stats)
        assertTrue(pdfBytes.size > 100)
        val pdfHeader = String(pdfBytes.copyOfRange(0, 5), Charsets.US_ASCII)
        assertEquals("%PDF-", pdfHeader)
    }

    @Test
    fun guard3_voiceHealthAlertsSuppressAmbientSilenceAndSoundWhileListening() {
        val app = context.applicationContext as Application
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)

        assertTrue(ReplyNotificationHelper.isAmbientSilenceError(SpeechRecognizer.ERROR_NO_MATCH))
        assertTrue(ReplyNotificationHelper.isAmbientSilenceError(SpeechRecognizer.ERROR_SPEECH_TIMEOUT))
        assertFalse(ReplyNotificationHelper.isAmbientSilenceError(SpeechRecognizer.ERROR_NETWORK))

        assertTrue(
            ReplyNotificationHelper.shouldSuppressAudibleVoiceHealthSound(
                ServiceRecognitionPhase.PASSIVE_WAKE,
                SpeechRecognitionCoordinator.SpeechLoopUiState.PAUSED_OR_IDLE
            )
        )
        assertTrue(
            ReplyNotificationHelper.shouldSuppressAudibleVoiceHealthSound(
                ServiceRecognitionPhase.RECONNECTING,
                SpeechRecognitionCoordinator.SpeechLoopUiState.PAUSED_OR_IDLE
            )
        )

        // Ambient silence must NOT post a notification even when listening
        val silencePosted = ReplyNotificationHelper.notifyVoiceHealthAlertIfListening(
            context = context,
            isListeningModeActive = true,
            title = "Silence",
            message = "No speech",
            alertKey = "silence",
            errorCode = SpeechRecognizer.ERROR_NO_MATCH
        )
        assertFalse(silencePosted)

        // Real network error while listening DOES post a low-importance silent notification
        val realPosted = ReplyNotificationHelper.notifyVoiceHealthAlertIfListening(
            context = context,
            isListeningModeActive = true,
            title = "Gemi Voice Service Error (Network Error)",
            message = "Connectivity lost while listening.",
            alertKey = "error_network",
            errorCode = SpeechRecognizer.ERROR_NETWORK,
            servicePhase = ServiceRecognitionPhase.PASSIVE_WAKE,
            coordinatorLoopState = SpeechRecognitionCoordinator.SpeechLoopUiState.PASSIVE_LISTENING
        )
        assertTrue(realPosted)

        val notifMgr = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = notifMgr.getNotificationChannel(ReplyNotificationHelper.VOICE_HEALTH_CHANNEL_ID)
        assertNotNull(channel)
        assertEquals(NotificationManager.IMPORTANCE_LOW, channel.importance)
    }

    @Test
    fun guard2_draggableCapsuleSegmentsActivityTapZoneFromSyncAndDragZone() {
        var activityTaps = 0
        var syncTaps = 0
        var cancelledConfirm = false

        val listeningState = VoiceActivityIndicatorState(
            phase = VoiceActivityPhase.LISTENING,
            statusDetail = "Listening (Hands-Free)"
        )

        composeTestRule.mainClock.autoAdvance = false
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
                GeminiWakeTheme(appTheme = AppTheme.DARK) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        DraggableSyncStatusBarPill(
                            isOfflineLocalOnlyMode = false,
                            pendingQueuedCount = 0,
                            onToggleSyncMode = { syncTaps++ },
                            activityState = listeningState,
                            onToggleActivityListening = { activityTaps++ },
                            onCancelPendingConfirmation = { cancelledConfirm = true }
                        )
                    }
                }
            }
            composeTestRule.mainClock.advanceTimeBy(200L)

            val activityZone = composeTestRule.onNodeWithTag("voice_activity_pill_zone")
            activityZone.assertIsDisplayed()
            activityZone.assertWidthIsAtLeast(48.dp)
            activityZone.assertHeightIsAtLeast(48.dp)
            activityZone.performClick()
            composeTestRule.mainClock.advanceTimeBy(200L)

            assertEquals(1, activityTaps)
            assertEquals(0, syncTaps)

            val syncZone = composeTestRule.onNodeWithTag("sync_status_pill_toggle_button")
            syncZone.assertIsDisplayed()
            syncZone.assertWidthIsAtLeast(48.dp)
            syncZone.assertHeightIsAtLeast(48.dp)
            syncZone.performClick()
            composeTestRule.mainClock.advanceTimeBy(200L)

            assertEquals(1, activityTaps)
            assertEquals(1, syncTaps)
            assertFalse(cancelledConfirm)
        } finally {
            composeTestRule.mainClock.autoAdvance = true
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun topBarVoiceActivityBadgeReflectsPhasesAndPendingConfirmationCancel() {
        var activityState by mutableStateOf(
            VoiceActivityIndicatorState(phase = VoiceActivityPhase.PAUSED, statusDetail = "Paused")
        )
        var cancelled = false
        var toggled = 0

        composeTestRule.mainClock.autoAdvance = false
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
                GeminiWakeTheme(appTheme = AppTheme.LIGHT) {
                    TopBarVoiceActivityBadge(
                        activityState = activityState,
                        onToggleListening = { toggled++ },
                        onCancelPendingConfirmation = { cancelled = true }
                    )
                }
            }
            composeTestRule.mainClock.advanceTimeBy(200L)
            composeTestRule.onNodeWithTag("top_bar_voice_activity_badge")
                .assertTextContains("Paused", substring = true)
            composeTestRule.onNodeWithTag("top_bar_voice_activity_badge").performClick()
            assertEquals(1, toggled)

            activityState = VoiceActivityIndicatorState(
                phase = VoiceActivityPhase.RECONNECTING,
                statusDetail = "Reconnecting mic"
            )
            composeTestRule.mainClock.advanceTimeBy(200L)
            composeTestRule.onNodeWithTag("top_bar_voice_activity_badge")
                .assertTextContains("Reconnecting", substring = true)

            activityState = VoiceActivityIndicatorState(
                phase = VoiceActivityPhase.LISTENING,
                pendingConfirmation = PendingDictionaryConfirmation(
                    confirmationId = 1L,
                    ruleId = "r1",
                    matchedKeyword = "budget",
                    targetLabel = "Monthly Budget (#42)",
                    targetChatId = 42L,
                    spokenTranscript = "open budget",
                    remainingMs = 1200L
                )
            )
            composeTestRule.mainClock.advanceTimeBy(200L)
            composeTestRule.onNodeWithTag("top_bar_voice_activity_badge")
                .assertTextContains("Cancel: Monthly Budget (#42)", substring = true)
            composeTestRule.onNodeWithTag("top_bar_voice_activity_badge").performClick()
            assertTrue(cancelled)
        } finally {
            composeTestRule.mainClock.autoAdvance = true
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun settingsKeywordDictionaryTabSearchesRulesRunsDryTestAndExportsFormats() {
        val sampleRules = listOf(
            KeywordDictionaryRule(
                id = "rule_alpha",
                keyword = "alpha notes",
                aliases = listOf("project alpha"),
                targetType = KeywordTargetType.CHAT_ID,
                targetChatId = 15L,
                targetChatTitle = "Alpha Workspace"
            ),
            KeywordDictionaryRule(
                id = "rule_beta",
                keyword = "open diagnostics",
                targetType = KeywordTargetType.APP_FUNCTION,
                functionType = KeywordAppFunction.OPEN_VOICE_DIAGNOSTICS
            )
        )
        val sampleChats = listOf(ChatSession(id = 15L, title = "Alpha Workspace", wakeWord = "alpha"))
        val sampleLog = KeywordDictionaryLogEntry(
            id = "e1",
            spokenTranscript = "alpha notes",
            normalizedInput = "alpha notes",
            wordCount = 2,
            matchPositionTokenIndex = 0,
            outcome = KeywordEvaluationOutcome.MATCHED_CHAT,
            matchedRuleId = "rule_alpha",
            matchedKeyword = "alpha notes",
            resolvedTargetSummary = "Alpha Workspace (#15)",
            utteranceShapePassed = true,
            debugTrace = "Matched chat #15"
        )

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
                GeminiWakeTheme(appTheme = AppTheme.LIGHT) {
                    SettingsKeywordDictionaryTabContent(
                        rules = sampleRules,
                        availableChats = sampleChats,
                        logEntries = listOf(sampleLog),
                        statsSnapshot = KeywordDictionaryStatsSnapshot(
                            totalEvaluations = 1,
                            matchedChatsCount = 1,
                            matchRatePercent = 100f
                        ),
                        onUpsertRule = {},
                        onDeleteRule = {},
                        onToggleRuleEnabled = { _, _ -> },
                        onInstallPresets = {},
                        onEvaluateDryRun = { spoken ->
                            KeywordDictionaryEngine.evaluateSpokenInput(
                                spokenTranscript = spoken,
                                rules = sampleRules,
                                availableChatIds = setOf(15L)
                            )
                        },
                        onClearLogs = {},
                        onOpenWakeWordSettings = {},
                        onOpenChat = {}
                    )
                }
            }
            composeTestRule.waitForIdle()

            // Search filters down to matching rule
            composeTestRule.onNodeWithTag("keyword_dict_search_input").performTextInput("alpha")
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("keyword_dict_rule_card_rule_alpha").assertIsDisplayed()

            // Scroll LazyColumn to log catalog card and verify all 6 export format controls
            composeTestRule.onNodeWithTag("settings_keyword_dictionary_tab_list")
                .performScrollToKey("kw_log_catalog_card")
            composeTestRule.waitForIdle()
            KeywordLogExportFormat.entries.forEach { fmt ->
                composeTestRule.onNodeWithTag("keyword_dict_export_format_${fmt.extension}")
                    .performScrollTo()
                    .assertIsDisplayed()
            }
            composeTestRule.onNodeWithTag("keyword_dict_export_format_md").performScrollTo().performClick()
            composeTestRule.onNodeWithTag("keyword_dict_copy_log_button").performScrollTo().performClick()
            composeTestRule.waitForIdle()

            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clipText = clipboard.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
            assertTrue(clipText.contains("# Gemi Applied Keyword Dictionary Log Catalog"))
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
