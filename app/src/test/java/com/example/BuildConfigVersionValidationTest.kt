package com.example

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Looper
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.AppDatabase
import com.example.data.model.ChatSession
import com.example.ui.components.ChatInputBar
import com.example.ui.components.DiagnosticsUnifiedLogExporter
import com.example.ui.components.SettingsDiagnosticsTabContent
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.WakeWordSettingsScreen
import com.example.ui.theme.AppColorPalette
import com.example.ui.theme.AppTheme
import com.example.ui.theme.GeminiWakeTheme
import com.example.ui.theme.resolveGemiColorScheme
import com.example.ui.theme.resolveGemiExtendedColors
import com.example.util.AppSettingsManager
import com.example.util.StudioStorageLogHelper
import com.example.util.VoiceCrashlyticsMonitor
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
import java.io.File

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import kotlinx.coroutines.flow.first
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.geometry.Offset
import com.example.ui.components.MovableHandsFreePillOverlay
import com.example.ui.components.computeClampedHandsFreePillOffset
import com.example.ui.screens.ChatBottomInputBar

/**
 * Dedicated BuildConfig & Diagnostics Log Export validation suite on the Samsung Galaxy Note 20 5G
 * (`SM-N981U`, `w412dp-h915dp-xxhdpi`, SDK 34) and Lenovo IdeaTab Gen 2 (`w800dp-h1280dp-xhdpi`) verifying:
 * 1. `BuildConfig.VERSION_CODE == 53`, `BuildConfig.VERSION_NAME == "53.0"`, and
 *    `BuildConfig.APPLICATION_ID == "com.aistudio.geminiwake.vztrkq"`.
 * 2. Room Database Schema strictly remains at version `29`.
 * 3. Settings -> `'Diagnostics'` unified log Copy to Clipboard, Save, and Share UI controls export
 *    the unified build, session, and SpeechRecognizer trace log cleanly.
 * 4. Compact `ChatBottomInputBar` & `ChatInputBar` single-line `"Ask Gemini..."` layout,
 *    draggable `MovableHandsFreePillOverlay` below the `7 / 100 turns` memory banner,
 *    `Prefer Built-In Microphone`, and `Voice & TTS Output` downloader/picker controls.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class BuildConfigVersionValidationTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        AppSettingsManager.ensureInitialized(context)
        VoiceCrashlyticsMonitor.clearSessionMirror(resetTogglesForTesting = true)
        VoiceCrashlyticsMonitor.initialize(context)
        File(context.cacheDir, StudioStorageLogHelper.EXPORT_CACHE_SUBDIR).deleteRecursively()
    }

    @After
    fun tearDown() {
        File(context.cacheDir, StudioStorageLogHelper.EXPORT_CACHE_SUBDIR).deleteRecursively()
        VoiceCrashlyticsMonitor.clearSessionMirror(resetTogglesForTesting = false)
    }

    @Test
    fun buildConfigConstants_reportVersion37_0_packageId_andRoomSchema29() {
        assertEquals("com.aistudio.geminiwake.vztrkq", BuildConfig.APPLICATION_ID)
        assertEquals(77, BuildConfig.VERSION_CODE)
        assertEquals("77.0", BuildConfig.VERSION_NAME)
        assertTrue(BuildConfig.BUILD_TYPE.isNotBlank())

        val memDb = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setJournalMode(RoomDatabase.JournalMode.TRUNCATE)
            .build()
        try {
            assertEquals("Room Database Schema must remain strictly v29", 29, memDb.openHelper.writableDatabase.version)
        } finally {
            memDb.close()
        }
    }

    @Test
    fun settingsDiagnosticsTab_copiesSavesAndSharesUnifiedBuildSessionAndSrTraceLog() {
        VoiceCrashlyticsMonitor.logVoiceBreadcrumb(
            stage = "SR_TRANSIENT_FOCUS_SKIP",
            details = "CB_ON_ERROR_CLIENT_TRANSIENT_FOCUS_SKIP processing=false extSrActive=false loopState=PAUSED_OR_IDLE"
        )

        val customSessionSection = """
            Active Chats: 3 | Voice Engine: Native TTS
            Hands-Free Radar Active: true | Mic Listening: false | Sleep Mode: false
        """.trimIndent()

        val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val activity = activityController.get()
            Shadows.shadowOf(activity).clearNextStartedActivities()

            activity.setContent {
                GeminiWakeTheme {
                    SettingsDiagnosticsTabContent(
                        onBuildGeneralLogText = { customSessionSection }
                    )
                }
            }
            composeTestRule.waitForIdle()

            // 1. Scroll LazyColumn to Play Store Readiness card (below 60m telemetry & packet flow cards) and verify v77.0 (versionCode 77)
            composeTestRule.onNodeWithTag("settings_diagnostics_tab_content")
                .performScrollToKey("diagnostics_play_store_readiness_card")
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("diagnostics_play_store_version_text")
                .assertTextContains("Version: 77.0 (versionCode 77)", substring = true)

            // 2. Scroll LazyColumn to the Session & SpeechRecognizer Diagnostic Logs card
            composeTestRule.onNodeWithTag("settings_diagnostics_tab_content")
                .performScrollToKey("diagnostics_session_and_mutex_card")
            composeTestRule.waitForIdle()

            // Copy Log button copies unified BuildConfig + Session + SR Trace report to ClipboardManager
            composeTestRule.onNodeWithTag("diagnostics_copy_unified_log_button")
                .performScrollTo()
                .assertIsDisplayed()
                .performClick()
            composeTestRule.waitForIdle()

            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clipText = clipboard.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
            assertTrue("Clipboard must contain unified report header", clipText.contains("=== GEMI UNIFIED DIAGNOSTIC LOG REPORT ==="))
            assertTrue("Clipboard must contain version 77.0 (versionCode 77)", clipText.contains("Version: 77.0 (versionCode 77)"))
            assertTrue("Clipboard must contain session section", clipText.contains("Active Chats: 3"))
            assertTrue("Clipboard must contain SR trace breadcrumb", clipText.contains("CB_ON_ERROR_CLIENT_TRANSIENT_FOCUS_SKIP"))

            composeTestRule.onNodeWithTag("diagnostics_unified_log_status_text")
                .assertTextContains("Copied unified log", substring = true)

            // 3. Save Log button writes snapshot to cacheDir/exports/gemi_unified_diagnostics.txt
            composeTestRule.onNodeWithTag("diagnostics_save_unified_log_button")
                .performScrollTo()
                .assertIsDisplayed()
                .performClick()
            composeTestRule.waitForIdle()

            val savedFile = File(
                File(context.cacheDir, StudioStorageLogHelper.EXPORT_CACHE_SUBDIR),
                DiagnosticsUnifiedLogExporter.UNIFIED_EXPORT_FILE_NAME
            )
            assertTrue("Saved diagnostic snapshot file must exist", savedFile.exists())
            val savedText = savedFile.readText()
            assertTrue(savedText.contains("Application ID: com.aistudio.geminiwake.vztrkq"))
            assertTrue(savedText.contains("Version: 77.0 (versionCode 77)"))
            assertTrue(savedText.contains("CB_ON_ERROR_CLIENT_TRANSIENT_FOCUS_SKIP"))

            // 4. Share Log button dispatches ACTION_CHOOSER wrapping ACTION_SEND with plain-text & FileProvider stream
            composeTestRule.onNodeWithTag("diagnostics_share_unified_log_button")
                .performScrollTo()
                .assertIsDisplayed()
                .performClick()
            composeTestRule.waitForIdle()

            val nextStarted = Shadows.shadowOf(activity).nextStartedActivity
            assertNotNull("Share Log button must launch chooser intent", nextStarted)
            assertEquals(Intent.ACTION_CHOOSER, nextStarted.action)
            @Suppress("DEPRECATION")
            val wrappedSend = nextStarted.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
            assertNotNull("Chooser must wrap ACTION_SEND intent", wrappedSend)
            assertEquals(Intent.ACTION_SEND, wrappedSend?.action)
            val sharedBody = wrappedSend?.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
            assertTrue(sharedBody.contains("Version: 77.0 (versionCode 77)"))
            assertTrue(sharedBody.contains("CB_ON_ERROR_CLIENT_TRANSIENT_FOCUS_SKIP"))
        } finally {
            activityController.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun v50_settingsGatewayPurgesDuplicates_andWakeWordSettingsScreenRendersDedicatedControls() {
        val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            var onWakeWordRoute by mutableStateOf(false)
            val sampleChats = listOf(ChatSession(id = 1L, title = "Note 20 Workbench", wakeWord = "hey gemini"))

            activityController.get().setContent {
                GeminiWakeTheme {
                    if (onWakeWordRoute) {
                        WakeWordSettingsScreen(
                            chats = sampleChats,
                            configuredWakeWords = emptyList(),
                            wakeWordSensitivity = 0.78f,
                            isListening = false,
                            isHandsFreeActive = false,
                            onBack = { onWakeWordRoute = false },
                            onSetWakeWordSensitivity = {}
                        )
                    } else {
                        SettingsScreen(
                            chats = sampleChats,
                            configuredWakeWords = emptyList(),
                            wakeWordSensitivity = 0.78f,
                            isListening = false,
                            isHandsFreeActive = false,
                            onBack = {},
                            onSetWakeWordSensitivity = {},
                            onOpenWakeWordSettings = { onWakeWordRoute = true }
                        )
                    }
                }
            }
            composeTestRule.waitForIdle()

            // 1. General Settings exposes single Wake Word & Sensitivity gateway card and purges duplicate wake cards
            composeTestRule.onNodeWithTag("settings_lazy_column")
                .performScrollToKey("settings_wake_word_gateway_item")
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("settings_open_wake_word_settings_card").assertIsDisplayed()
            composeTestRule.onNodeWithTag("settings_open_wake_word_settings_button").assertIsDisplayed()
            assertEquals(
                "Duplicate wake sensitivity card must be purged from General Settings",
                0,
                composeTestRule.onAllNodesWithTag("settings_sensitivity_card").fetchSemanticsNodes().size
            )
            assertEquals(
                "Duplicate wake aliases card must be purged from General Settings",
                0,
                composeTestRule.onAllNodesWithTag("settings_voice_wake_sensitivity_aliases_card").fetchSemanticsNodes().size
            )
            assertEquals(
                "Duplicate add wake word card must be purged from General Settings",
                0,
                composeTestRule.onAllNodesWithTag("settings_add_wake_word_card").fetchSemanticsNodes().size
            )

            // 2. Tap gateway button -> navigates to dedicated WakeWordSettingsScreen
            composeTestRule.onNodeWithTag("settings_open_wake_word_settings_button").performClick()
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("wake_word_settings_screen").assertIsDisplayed()
            composeTestRule.onNodeWithTag("wake_word_settings_lazy_column")
                .performScrollToKey("wake_settings_sensitivity_card")
            composeTestRule.onNodeWithTag("settings_sensitivity_card").assertIsDisplayed()

            composeTestRule.onNodeWithTag("wake_word_settings_lazy_column")
                .performScrollToKey("wake_settings_far_field_aliases_card")
            composeTestRule.onNodeWithTag("settings_voice_wake_sensitivity_aliases_card").assertIsDisplayed()

            composeTestRule.onNodeWithTag("wake_word_settings_lazy_column")
                .performScrollToKey("wake_settings_add_wake_word_card")
            composeTestRule.onNodeWithTag("settings_add_wake_word_card").assertIsDisplayed()

            // 3. Tap back button -> returns cleanly to General Settings
            composeTestRule.onNodeWithTag("wake_word_settings_back_button").performClick()
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("settings_lazy_column")
                .performScrollToKey("settings_wake_word_gateway_item")
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("settings_open_wake_word_settings_card").assertIsDisplayed()
        } finally {
            activityController.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun v50_dualColorPalettes_exactHexTokens_andSettingsSelectionPersistence() {
        // 1. Hunter Green, Yellow & Blue (Default) — Dark / Cyber-AMOLED & Light tokens
        val hunterDark = resolveGemiColorScheme(AppColorPalette.HUNTER_GREEN_YELLOW_BLUE, darkTheme = true)
        val hunterDarkExt = resolveGemiExtendedColors(AppColorPalette.HUNTER_GREEN_YELLOW_BLUE, darkTheme = true)
        assertEquals(Color(0xFF0B1F16), hunterDark.background)
        assertEquals(Color(0xFF102A1E), hunterDark.surface)
        assertEquals(Color(0xFF133325), hunterDark.surfaceContainer)
        assertEquals(Color(0xFF194230), hunterDark.surfaceContainerHigh)
        assertEquals(Color(0xFF2C664C), hunterDark.outline)
        assertEquals(Color(0xFFF2FBF6), hunterDark.onBackground)
        assertEquals(Color(0xFF3B9EFF), hunterDark.primary)
        assertEquals(Color(0xFFFFD54F), hunterDarkExt.wakeWordHighlight)
        assertEquals(Color(0xFFFFD54F), hunterDarkExt.rmsPeakTick)

        val hunterLight = resolveGemiColorScheme(AppColorPalette.HUNTER_GREEN_YELLOW_BLUE, darkTheme = false)
        val hunterLightExt = resolveGemiExtendedColors(AppColorPalette.HUNTER_GREEN_YELLOW_BLUE, darkTheme = false)
        assertEquals(Color(0xFFF4F9F5), hunterLight.background)
        assertEquals(Color(0xFFFFFFFF), hunterLight.surface)
        assertEquals(Color(0xFFE6F1EA), hunterLight.surfaceContainer)
        assertEquals(Color(0xFFD7E8DD), hunterLight.surfaceContainerHigh)
        assertEquals(Color(0xFF145A32), hunterLight.secondary)
        assertEquals(Color(0xFF145A32), hunterLightExt.headerAndCompactPill)
        assertEquals(Color(0xFF1565C0), hunterLight.primary)
        assertEquals(Color(0xFFFBC02D), hunterLightExt.wakeWordHighlight)

        // 2. Midnight Blue & Teal (Alternate) — Dark / Cyber-AMOLED & Light tokens
        val midnightDark = resolveGemiColorScheme(AppColorPalette.MIDNIGHT_BLUE_TEAL, darkTheme = true)
        assertEquals(Color(0xFF0A1324), midnightDark.background)
        assertEquals(Color(0xFF0E1A30), midnightDark.surface)
        assertEquals(Color(0xFF132340), midnightDark.surfaceContainer)
        assertEquals(Color(0xFF192E52), midnightDark.surfaceContainerHigh)
        assertEquals(Color(0xFF2C4875), midnightDark.outline)
        assertEquals(Color(0xFFEEF4FF), midnightDark.onBackground)
        assertEquals(Color(0xFF2CE5C6), midnightDark.primary)
        assertEquals(Color(0xFF18B8A2), midnightDark.secondary)

        val midnightLight = resolveGemiColorScheme(AppColorPalette.MIDNIGHT_BLUE_TEAL, darkTheme = false)
        assertEquals(Color(0xFFFDF9E7), midnightLight.background)
        assertEquals(Color(0xFFFFFDF4), midnightLight.surface)
        assertEquals(Color(0xFFF6EED2), midnightLight.surfaceContainer)
        assertEquals(Color(0xFFEDE2BE), midnightLight.surfaceContainerHigh)
        assertEquals(Color(0xFF101D33), midnightLight.onBackground)
        assertEquals(Color(0xFF006E63), midnightLight.primary)
        assertEquals(Color(0xFF0B877A), midnightLight.secondary)

        // 3. Verify SettingsScreen palette & mode selection persists without touching Room v29
        AppSettingsManager.setAppColorPalette(context, AppColorPalette.HUNTER_GREEN_YELLOW_BLUE)
        AppSettingsManager.setGlobalAppTheme(context, AppTheme.SYSTEM)

        val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val sampleChats = listOf(ChatSession(id = 1L, title = "Palette Workbench", wakeWord = "hey gemini"))
            activityController.get().setContent {
                GeminiWakeTheme {
                    SettingsScreen(
                        chats = sampleChats,
                        configuredWakeWords = emptyList(),
                        wakeWordSensitivity = 0.78f,
                        isListening = false,
                        isHandsFreeActive = false,
                        onBack = {},
                        onSetWakeWordSensitivity = {}
                    )
                }
            }
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("settings_lazy_column")
                .performScrollToKey("settings_color_palette_item")
            composeTestRule.onNodeWithTag("settings_color_palette_card").assertIsDisplayed()

            composeTestRule.onNodeWithTag("settings_palette_card_midnight").performClick()
            composeTestRule.waitForIdle()
            assertEquals(AppColorPalette.MIDNIGHT_BLUE_TEAL, AppSettingsManager.getAppColorPalette(context))

            composeTestRule.onNodeWithTag("settings_theme_chip_dark").performClick()
            composeTestRule.waitForIdle()
            assertEquals(AppTheme.DARK, AppSettingsManager.getGlobalAppTheme(context))

            composeTestRule.onNodeWithTag("settings_theme_chip_light").performClick()
            composeTestRule.waitForIdle()
            assertEquals(AppTheme.LIGHT, AppSettingsManager.getGlobalAppTheme(context))

            composeTestRule.onNodeWithTag("settings_palette_card_hunter").performClick()
            composeTestRule.waitForIdle()
            assertEquals(AppColorPalette.HUNTER_GREEN_YELLOW_BLUE, AppSettingsManager.getAppColorPalette(context))
        } finally {
            AppSettingsManager.setGlobalAppTheme(context, AppTheme.SYSTEM)
            activityController.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    @Config(sdk = [34], qualifiers = "w800dp-h1280dp-xhdpi")
    fun v50_compact48dpMicReadyPills_andBigMicPermissionRouting_ideaTabAndNote20() {
        val shadowApp = Shadows.shadowOf(context as android.app.Application)
        shadowApp.grantPermissions(Manifest.permission.RECORD_AUDIO)

        val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            var showWakeScreen by mutableStateOf(false)
            var showChatBar by mutableStateOf(false)
            var grantedDictationCount = 0
            val sampleChats = listOf(ChatSession(id = 1L, title = "IdeaTab Gen 2", wakeWord = "hey gemini"))

            activityController.get().setContent {
                GeminiWakeTheme {
                    when {
                        showChatBar -> {
                            ChatInputBar(
                                inputText = TextFieldValue(""),
                                onInputChange = {},
                                onSend = {},
                                attachedMediaUris = emptyList(),
                                onAddMedia = {},
                                onRemoveMedia = {},
                                isGenerating = false,
                                isSending = false,
                                isInChatDictationActive = false,
                                onToggleInChatDictation = { grantedDictationCount++ }
                            )
                        }
                        showWakeScreen -> {
                            WakeWordSettingsScreen(
                                chats = sampleChats,
                                configuredWakeWords = emptyList(),
                                wakeWordSensitivity = 0.78f,
                                isListening = false,
                                isHandsFreeActive = false,
                                onBack = { showWakeScreen = false },
                                onSetWakeWordSensitivity = {}
                            )
                        }
                        else -> {
                            SettingsScreen(
                                chats = sampleChats,
                                configuredWakeWords = emptyList(),
                                wakeWordSensitivity = 0.78f,
                                isListening = false,
                                isHandsFreeActive = false,
                                onBack = {},
                                onSetWakeWordSensitivity = {},
                                onOpenWakeWordSettings = { showWakeScreen = true }
                            )
                        }
                    }
                }
            }
            composeTestRule.waitForIdle()

            // 1. General Settings compact 48dp Mic Ready, SAF Files, and Settings pills
            composeTestRule.onNodeWithTag("settings_lazy_column")
                .performScrollToKey("settings_mic_permission_item")
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("settings_microphone_permission_banner_grant_mic_button")
                .assertIsDisplayed()
                .assertHeightIsEqualTo(48.dp)
                .assertTextContains("Mic Ready", substring = true)
            composeTestRule.onNodeWithTag("settings_microphone_permission_banner_grant_file_button")
                .assertIsDisplayed()
                .assertHeightIsEqualTo(48.dp)
            composeTestRule.onNodeWithTag("settings_microphone_permission_banner_open_settings_button")
                .assertIsDisplayed()
                .assertHeightIsEqualTo(48.dp)

            // 2. WakeWordSettingsScreen compact 48dp Mic Ready pills
            showWakeScreen = true
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("wake_word_settings_lazy_column")
                .performScrollToKey("wake_settings_mic_permission")
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("wake_settings_microphone_permission_banner_grant_mic_button")
                .assertIsDisplayed()
                .assertHeightIsEqualTo(48.dp)
                .assertTextContains("Mic Ready", substring = true)

            // 3. Big Mic Button -> RECORD_AUDIO permission routing when ungranted vs granted
            shadowApp.denyPermissions(Manifest.permission.RECORD_AUDIO)
            AppSettingsManager.resetRecordAudioPermissionRequested(context)
            assertFalse(AppSettingsManager.hasRequestedRecordAudioBefore(context))

            showChatBar = true
            composeTestRule.waitForIdle()

            // First ungranted tap requests RECORD_AUDIO (marks requested flag, does NOT invoke dictation without permission)
            composeTestRule.onNodeWithTag("chat_input_mic_button")
                .assertIsDisplayed()
                .assertHeightIsEqualTo(48.dp)
                .performClick()
            composeTestRule.waitForIdle()
            assertTrue(
                "Ungranted big mic tap must trigger RECORD_AUDIO permission request",
                AppSettingsManager.hasRequestedRecordAudioBefore(context)
            )
            assertEquals(0, grantedDictationCount)

            // Permanently denied tap (requested before + shouldShowRequestPermissionRationale == false) opens App Details Settings
            Shadows.shadowOf(activityController.get()).clearNextStartedActivities()
            composeTestRule.onNodeWithTag("chat_input_mic_button").performClick()
            composeTestRule.waitForIdle()
            val settingsIntent = Shadows.shadowOf(activityController.get()).nextStartedActivity
            assertNotNull("Permanently denied big mic tap must open App Permission Settings", settingsIntent)
            assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, settingsIntent.action)

            // Once RECORD_AUDIO is granted, tapping big mic button toggles active voice listening
            shadowApp.grantPermissions(Manifest.permission.RECORD_AUDIO)
            composeTestRule.onNodeWithTag("chat_input_mic_button").performClick()
            composeTestRule.waitForIdle()
            assertEquals(1, grantedDictationCount)
        } finally {
            shadowApp.grantPermissions(Manifest.permission.RECORD_AUDIO)
            AppSettingsManager.resetRecordAudioPermissionRequested(context)
            activityController.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun v52_chatBottomInputBarAndChatInputBar_renderSingleLineAskGeminiPlaceholder_andCompact4ElementRow_onNote20() {
        val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            var renderStandaloneBar by mutableStateOf(false)
            activityController.get().setContent {
                GeminiWakeTheme {
                    if (renderStandaloneBar) {
                        ChatInputBar(
                            inputText = TextFieldValue(""),
                            onInputChange = {},
                            onSend = {},
                            attachedMediaUris = emptyList(),
                            onAddMedia = {},
                            onRemoveMedia = {},
                            isGenerating = false,
                            isSending = false
                        )
                    } else {
                        ChatBottomInputBar(
                            inputText = TextFieldValue(""),
                            onInputChange = {},
                            onSend = {},
                            isGenerating = false,
                            isSending = false
                        )
                    }
                }
            }
            composeTestRule.waitForIdle()

            // 1. Verify docked ChatBottomInputBar on Samsung Galaxy Note 20 5G (w412dp)
            composeTestRule.onNodeWithTag("chat_bottom_composer_surface").assertIsDisplayed()
            composeTestRule.onNodeWithTag("chat_bottom_utility_strip").assertIsDisplayed()
            composeTestRule.onNodeWithTag("toggle_custom_prompts_button").assertIsDisplayed()
            composeTestRule.onNodeWithTag("attach_image_picker_button").assertIsDisplayed()
            composeTestRule.onNodeWithTag("paste_clipboard_image_button").assertIsDisplayed()
            composeTestRule.onNodeWithTag("toggle_floating_input_button").assertIsDisplayed()

            // Main composer row has ONLY [+], [TextField], [48dp Mic], and [48dp Send]
            composeTestRule.onNodeWithTag("attachment_button")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .assertWidthIsAtLeast(48.dp)
            composeTestRule.onNodeWithTag("start_voice_button")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .assertWidthIsAtLeast(48.dp)
            composeTestRule.onNodeWithTag("send_message_button")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .assertWidthIsAtLeast(48.dp)

            val dockedFieldNode = composeTestRule.onNodeWithTag("chat_input_textfield")
                .assertIsDisplayed()
                .assertWidthIsAtLeast(180.dp) // Generously >= 120.dp on 412dp Note 20 5G
                .fetchSemanticsNode()
            val density = activityController.get().resources.displayMetrics.density
            val dockedFieldHeightDp = dockedFieldNode.boundsInRoot.height / density
            assertTrue(
                "Ask Gemini... placeholder must render on a single horizontal line without vertical wrapping (actual=${dockedFieldHeightDp}dp)",
                dockedFieldHeightDp <= 68f
            )

            val dockedSurfaceHeightDp = composeTestRule.onNodeWithTag("chat_bottom_composer_surface")
                .fetchSemanticsNode().boundsInRoot.height / density
            assertTrue(
                "Docked bottom composer Surface must stay sleek and compact (actual=${dockedSurfaceHeightDp}dp)",
                dockedSurfaceHeightDp <= 128f
            )

            // 2. Verify standalone ChatInputBar on Samsung Galaxy Note 20 5G (w412dp)
            renderStandaloneBar = true
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("media_attachment_button")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
            composeTestRule.onNodeWithTag("chat_input_mic_button")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
            composeTestRule.onNodeWithTag("send_message_button")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)

            val standaloneFieldNode = composeTestRule.onNodeWithTag("chat_input_text_field")
                .assertIsDisplayed()
                .assertWidthIsAtLeast(180.dp)
                .fetchSemanticsNode()
            val standaloneFieldHeightDp = standaloneFieldNode.boundsInRoot.height / density
            assertTrue(
                "Standalone ChatInputBar Ask Gemini... placeholder must remain single-line (actual=${standaloneFieldHeightDp}dp)",
                standaloneFieldHeightDp <= 68f
            )
        } finally {
            activityController.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun v52_movableHandsFreePill_restsBelowMemoryBanner_dragsClampsPersistsResets_andVoiceTtsSettingsCard() {
        AppSettingsManager.resetHandsFreePillNormalizedOffset(context)
        AppSettingsManager.setPreferBuiltInMicEnabled(context, true)

        // 1. Verify clamping math & clean resting position below the 7 / 100 turns memory banner on Note 20 5G & IdeaTab Gen 2
        val note20Default = computeClampedHandsFreePillOffset(
            normX = AppSettingsManager.DEFAULT_HANDS_FREE_PILL_NORM_X,
            normY = AppSettingsManager.DEFAULT_HANDS_FREE_PILL_NORM_Y,
            containerWidthPx = 412,
            containerHeightPx = 915,
            pillWidthPx = 250,
            pillHeightPx = 48,
            safeLeftPx = 8,
            safeTopPx = 32,
            safeRightPx = 8,
            safeBottomPx = 56
        )
        assertTrue(
            "Default Hands-Free Pill Y (${note20Default.y}) must sit cleanly below 204dp top bar + 7/100 turns memory banner on Note 20 5G",
            note20Default.y >= 210 && note20Default.y <= 320
        )

        val ideaTabDefault = computeClampedHandsFreePillOffset(
            normX = AppSettingsManager.DEFAULT_HANDS_FREE_PILL_NORM_X,
            normY = AppSettingsManager.DEFAULT_HANDS_FREE_PILL_NORM_Y,
            containerWidthPx = 800,
            containerHeightPx = 1280,
            pillWidthPx = 260,
            pillHeightPx = 48,
            safeLeftPx = 8,
            safeTopPx = 32,
            safeRightPx = 8,
            safeBottomPx = 56
        )
        assertTrue(
            "Default Hands-Free Pill Y (${ideaTabDefault.y}) must sit cleanly below memory banner on IdeaTab Gen 2",
            ideaTabDefault.y >= 220 && ideaTabDefault.y <= 420
        )

        // Extreme off-screen / IME keyboard clamping check
        val clampedExtreme = computeClampedHandsFreePillOffset(
            normX = 5.0f,
            normY = 5.0f,
            containerWidthPx = 412,
            containerHeightPx = 915,
            pillWidthPx = 250,
            pillHeightPx = 48,
            safeLeftPx = 8,
            safeTopPx = 32,
            safeRightPx = 8,
            safeBottomPx = 340 // IME keyboard open
        )
        assertEquals(412 - 8 - 250, clampedExtreme.x)
        assertEquals(915 - 340 - 48, clampedExtreme.y)

        // 2. Render MovableHandsFreePillOverlay & SettingsScreen in Compose
        val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            var showSettings by mutableStateOf(false)
            var handsFreeEnabled by mutableStateOf(true)
            val sampleChats = listOf(ChatSession(id = 1L, title = "Workbench", wakeWord = "hey gemini"))

            activityController.get().setContent {
                GeminiWakeTheme {
                    if (showSettings) {
                        SettingsScreen(
                            chats = sampleChats,
                            configuredWakeWords = emptyList(),
                            wakeWordSensitivity = 0.78f,
                            isListening = true,
                            isHandsFreeActive = handsFreeEnabled,
                            onBack = { showSettings = false },
                            onSetWakeWordSensitivity = {}
                        )
                    } else {
                        Box(modifier = androidx.compose.ui.Modifier.fillMaxSize()) {
                            MovableHandsFreePillOverlay(
                                visible = true,
                                isActivelyListening = true,
                                isHandsFreeEnabled = handsFreeEnabled,
                                activeWakePhrase = "Hey Gemini",
                                onToggleHandsFree = { handsFreeEnabled = it }
                            )
                        }
                    }
                }
            }
            composeTestRule.waitForIdle()

            // Verify >= 48dp touch targets on drag grip and toggle button
            composeTestRule.onNodeWithTag("movable_hands_free_pill").assertIsDisplayed()
            composeTestRule.onNodeWithTag("movable_hands_free_pill_drag_grip")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .assertWidthIsAtLeast(48.dp)
            composeTestRule.onNodeWithTag("movable_hands_free_pill_toggle_button")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .assertWidthIsAtLeast(48.dp)

            // Drag pill downward & right -> persists normalized coordinates in AppSettingsManager
            composeTestRule.onNodeWithTag("movable_hands_free_pill_drag_grip")
                .performTouchInput {
                    swipe(start = center, end = center + Offset(80f, 220f), durationMillis = 180L)
                }
            composeTestRule.waitForIdle()

            val (savedXAfterDrag, savedYAfterDrag) = AppSettingsManager.getHandsFreePillNormalizedOffset(context)
            assertTrue(
                "Dragging Hands-Free Pill must persist updated normalized Y (${savedYAfterDrag})",
                savedYAfterDrag > AppSettingsManager.DEFAULT_HANDS_FREE_PILL_NORM_Y
            )

            // Double-tap drag grip -> resets back to default (0.50f, 0.25f)
            composeTestRule.onNodeWithTag("movable_hands_free_pill_drag_grip")
                .performTouchInput { doubleClick() }
            composeTestRule.waitForIdle()

            val (resetX, resetY) = AppSettingsManager.getHandsFreePillNormalizedOffset(context)
            assertEquals(AppSettingsManager.DEFAULT_HANDS_FREE_PILL_NORM_X, resetX, 0.001f)
            assertEquals(AppSettingsManager.DEFAULT_HANDS_FREE_PILL_NORM_Y, resetY, 0.001f)
            assertTrue("savedXAfterDrag sanity check ($savedXAfterDrag)", savedXAfterDrag in 0f..1f)

            // Verify General Settings Prefer Built-In Microphone & Voice/TTS Output controls
            showSettings = true
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("settings_lazy_column")
                .performScrollToKey("settings_voice_output_item")
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("settings_prefer_built_in_mic_switch")
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
            assertTrue(AppSettingsManager.isPreferBuiltInMicEnabled(context))

            composeTestRule.onNodeWithTag("tts_engine_status_pill")
                .performScrollTo()
                .assertIsDisplayed()
            composeTestRule.onNodeWithTag("tts_install_voice_data_button")
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
            composeTestRule.onNodeWithTag("tts_test_voice_button")
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
        } finally {
            AppSettingsManager.resetHandsFreePillNormalizedOffset(context)
            AppSettingsManager.setPreferBuiltInMicEnabled(context, true)
            activityController.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    @Config(sdk = [34], qualifiers = "w800dp-h1280dp-xhdpi")
    fun v52_chatInputBar_rendersStablyAcrossWindowWidths_onIdeaTabGen2_andNarrowSplitPane() {
        val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            var narrowSplitWidth by mutableStateOf(false)
            activityController.get().setContent {
                GeminiWakeTheme {
                    Box(
                        modifier = if (narrowSplitWidth) {
                            androidx.compose.ui.Modifier.width(320.dp)
                        } else {
                            androidx.compose.ui.Modifier.fillMaxSize()
                        }
                    ) {
                        ChatInputBar(
                            inputText = TextFieldValue(""),
                            onInputChange = {},
                            onSend = {},
                            attachedMediaUris = emptyList(),
                            onAddMedia = {},
                            onRemoveMedia = {},
                            isGenerating = false,
                            isSending = false
                        )
                    }
                }
            }
            composeTestRule.waitForIdle()
            val density = activityController.get().resources.displayMetrics.density

            // 1. Wide tablet window (Lenovo IdeaTab Gen 2 w800dp)
            composeTestRule.onNodeWithTag("media_attachment_button")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .assertWidthIsAtLeast(48.dp)
            composeTestRule.onNodeWithTag("chat_input_mic_button")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .assertWidthIsAtLeast(48.dp)
            composeTestRule.onNodeWithTag("send_message_button")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .assertWidthIsAtLeast(48.dp)

            val wideFieldBounds = composeTestRule.onNodeWithTag("chat_input_text_field")
                .assertIsDisplayed()
                .assertWidthIsAtLeast(500.dp)
                .fetchSemanticsNode().boundsInRoot
            val wideFieldHeightDp = wideFieldBounds.height / density
            assertTrue(
                "IdeaTab Gen 2 w800dp Ask Gemini... placeholder must remain single-line (actual=${wideFieldHeightDp}dp)",
                wideFieldHeightDp <= 68f
            )

            // Verify '+' tray opens cleanly
            composeTestRule.onNodeWithTag("media_attachment_button").performClick()
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("plus_tray_pick_visual_media_item").assertIsDisplayed()

            // 2. Narrow 320dp split-window width check: text field keeps >= 120.dp min width and 48dp buttons remain stable
            narrowSplitWidth = true
            composeTestRule.waitForIdle()

            val narrowFieldBounds = composeTestRule.onNodeWithTag("chat_input_text_field")
                .assertIsDisplayed()
                .assertWidthIsAtLeast(120.dp)
                .fetchSemanticsNode().boundsInRoot
            val narrowFieldHeightDp = narrowFieldBounds.height / density
            assertTrue(
                "Narrow 320dp split-pane Ask Gemini... placeholder must remain single-line without wrapping (actual=${narrowFieldHeightDp}dp)",
                narrowFieldHeightDp <= 68f
            )
            composeTestRule.onNodeWithTag("media_attachment_button").assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
            composeTestRule.onNodeWithTag("chat_input_mic_button").assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
            composeTestRule.onNodeWithTag("send_message_button").assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
        } finally {
            activityController.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun v52_settingsWakeBatteryIndicator_dataStorePillPersistence_cloudVoicePacks_andHapticToggles() {
        com.example.voice.BatterySaverMonitorWorker.resetTestingOverrides()
        com.example.voice.BatterySaverMonitorWorker.powerSaveModeOverrideForTesting = false
        com.example.voice.BatterySaverMonitorWorker.batteryPercentOverrideForTesting = 82
        com.example.voice.BatterySaverMonitorWorker.isChargingOverrideForTesting = false
        com.example.voice.BatterySaverMonitorWorker.evaluateAndApplyBatteryState(context)

        AppSettingsManager.setWakeWordDetectedHapticEnabled(context, true)
        AppSettingsManager.setTtsEngineSwitchHapticEnabled(context, true)
        AppSettingsManager.resetHandsFreePillNormalizedOffset(context)
        com.example.voice.AudioCommandSanitizer.resetHapticDiagnosticsForTest()

        // 1. Verify DataStore persistence round-trip for Hands-Free Pill coordinates
        kotlinx.coroutines.runBlocking {
            AppSettingsManager.saveHandsFreePillNormalizedOffsetToDataStore(context, 0.64f, 0.38f)
            val observed = AppSettingsManager.observeHandsFreePillNormalizedOffset(context).first()
            assertEquals(0.64f, observed.first, 0.001f)
            assertEquals(0.38f, observed.second, 0.001f)
        }

        val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val sampleChats = listOf(ChatSession(id = 1L, title = "Workbench", wakeWord = "hey gemini"))
            activityController.get().setContent {
                GeminiWakeTheme {
                    SettingsScreen(
                        chats = sampleChats,
                        configuredWakeWords = emptyList(),
                        wakeWordSensitivity = 0.78f,
                        isListening = true,
                        isHandsFreeActive = true,
                        onBack = {},
                        onSetWakeWordSensitivity = {}
                    )
                }
            }
            composeTestRule.waitForIdle()

            // 2. Scroll to Low Power Mode card & verify real-time 15% Wake Battery-Saver Indicator (DISABLED at 82%)
            composeTestRule.onNodeWithTag("settings_lazy_column")
                .performScrollToKey("settings_low_power_item")
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("settings_wake_battery_saver_indicator_card")
                .performScrollTo()
                .assertIsDisplayed()
            composeTestRule.onNodeWithTag("settings_wake_battery_saver_status_badge", useUnmergedTree = true)
                .assertTextContains("DISABLED", substring = true)

            // Drop battery below 15% (12% unplugged) -> indicator updates in real time to ACTIVE
            com.example.voice.BatterySaverMonitorWorker.batteryPercentOverrideForTesting = 12
            com.example.voice.BatterySaverMonitorWorker.evaluateAndApplyBatteryState(context)
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("settings_wake_battery_saver_status_badge", useUnmergedTree = true)
                .assertTextContains("ACTIVE", substring = true)

            // 3. Scroll to Unified Voice & TTS card -> verify direct preview button, Cloud Voice Packs, and Haptic switches
            composeTestRule.onNodeWithTag("settings_lazy_column")
                .performScrollToKey("settings_voice_output_item")
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("settings_unified_voice_preview_button")
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)

            composeTestRule.onNodeWithTag("tts_cloud_voice_packs_section")
                .performScrollTo()
                .assertIsDisplayed()
            composeTestRule.onNodeWithTag("tts_cloud_pack_action_en-us-x-iom-network")
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)

            composeTestRule.onNodeWithTag("voice_tts_haptic_feedback_section")
                .performScrollTo()
                .assertIsDisplayed()
            composeTestRule.onNodeWithTag("wake_word_haptic_feedback_switch")
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
            composeTestRule.onNodeWithTag("tts_engine_switch_haptic_switch")
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)

            // Toggle wake-word haptic switch OFF -> playWakeWordHaptic returns false
            composeTestRule.onNodeWithTag("wake_word_haptic_feedback_switch").performClick()
            composeTestRule.waitForIdle()
            assertFalse(AppSettingsManager.isWakeWordDetectedHapticEnabled(context))
            assertFalse(com.example.voice.AudioCommandSanitizer.playWakeWordHaptic(context, "hey gemini"))

            // Toggle TTS engine switch haptic OFF -> playTtsEngineSwitchHaptic returns false
            composeTestRule.onNodeWithTag("tts_engine_switch_haptic_switch").performClick()
            composeTestRule.waitForIdle()
            assertFalse(AppSettingsManager.isTtsEngineSwitchHapticEnabled(context))
            assertFalse(com.example.voice.AudioCommandSanitizer.playTtsEngineSwitchHaptic(context, "System Neural TTS"))
        } finally {
            com.example.voice.BatterySaverMonitorWorker.resetTestingOverrides()
            AppSettingsManager.setWakeWordDetectedHapticEnabled(context, true)
            AppSettingsManager.setTtsEngineSwitchHapticEnabled(context, true)
            AppSettingsManager.resetHandsFreePillNormalizedOffset(context)
            activityController.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun v54_chatSentimentVisualIndicator_andNeuralTtsSentimentScaledHaptics() {
        com.example.voice.MessageSentimentHapticEngine.resetDiagnosticsForTest()
        AppSettingsManager.setTtsSentimentHapticEnabled(context, true)
        AppSettingsManager.setTtsSentimentHapticScale(context, 1.0f)

        // 1. Verify sentiment analysis scoring & intensity-proportional haptic amplitudes
        val neutralScore = com.example.voice.MessageSentimentHapticEngine.analyzeSentiment(
            "The file is located in the project folder."
        )
        val mildPositiveScore = com.example.voice.MessageSentimentHapticEngine.analyzeSentiment(
            "Good update, the configuration is ready."
        )
        val strongPositiveScore = com.example.voice.MessageSentimentHapticEngine.analyzeSentiment(
            "Awesome! Everything succeeded brilliantly and passed all checks!"
        )
        val negatedNegativeScore = com.example.voice.MessageSentimentHapticEngine.analyzeSentiment(
            "This build is not good and failed with a critical crash!"
        )

        assertEquals(com.example.voice.SentimentBand.NEUTRAL, neutralScore.band)
        assertTrue("Strong positive score (${strongPositiveScore.score}) must exceed mild positive (${mildPositiveScore.score})", strongPositiveScore.score > mildPositiveScore.score)
        assertTrue("Negated & critical error text must score negative (${negatedNegativeScore.score})", negatedNegativeScore.score <= -0.55f)
        assertEquals(com.example.voice.SentimentBand.STRONG_NEGATIVE, negatedNegativeScore.band)

        // Verify hardware VibrationEffect waveform peak amplitudes vary monotonically with sentiment intensity
        assertTrue(
            "Mild positive peak amplitude (${mildPositiveScore.peakAmplitude}) > neutral (${neutralScore.peakAmplitude})",
            mildPositiveScore.peakAmplitude > neutralScore.peakAmplitude
        )
        assertTrue(
            "Strong positive peak amplitude (${strongPositiveScore.peakAmplitude}) > mild positive (${mildPositiveScore.peakAmplitude})",
            strongPositiveScore.peakAmplitude > mildPositiveScore.peakAmplitude
        )
        assertTrue(
            "Strong negative urgent alert peak amplitude (${negatedNegativeScore.peakAmplitude}) > neutral (${neutralScore.peakAmplitude})",
            negatedNegativeScore.peakAmplitude > neutralScore.peakAmplitude
        )

        // Verify user intensity scale modulates output amplitude
        val scaledLow = com.example.voice.MessageSentimentHapticEngine.analyzeSentiment(
            "Awesome! Everything succeeded brilliantly!",
            intensityScale = 0.5f
        )
        val scaledHigh = com.example.voice.MessageSentimentHapticEngine.analyzeSentiment(
            "Awesome! Everything succeeded brilliantly!",
            intensityScale = 1.4f
        )
        assertTrue(scaledHigh.peakAmplitude > scaledLow.peakAmplitude)

        // 2. Verify Neural TTS engines (TextToSpeechManager & StreamingVoicePlayer) trigger live haptic state
        val ttsScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined)
        val ttsManager = com.example.voice.TextToSpeechManager(
            context = context,
            scope = ttsScope,
            mainDispatcher = kotlinx.coroutines.Dispatchers.Unconfined
        )
        val orionPlayer = com.example.voice.StreamingVoicePlayer(
            scope = ttsScope,
            mainDispatcher = kotlinx.coroutines.Dispatchers.Unconfined
        )

        val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val positiveMsg = com.example.data.model.ChatMessage(
                id = 101L,
                chatId = 1L,
                sender = "gemini",
                content = "Fantastic! All tests passed and deployment succeeded!",
                timestamp = System.currentTimeMillis()
            )
            val criticalMsg = com.example.data.model.ChatMessage(
                id = 102L,
                chatId = 1L,
                sender = "gemini",
                content = "⚠️ Critical error: connection failed and crashed!",
                timestamp = System.currentTimeMillis()
            )

            activityController.get().setContent {
                GeminiWakeTheme {
                    androidx.compose.foundation.layout.Column {
                        com.example.ui.components.ChatLiveTtsSentimentBanner()
                        com.example.ui.components.ChatMessageRow(message = positiveMsg)
                        com.example.ui.screens.ChatMessageBubble(
                            message = criticalMsg,
                            onCopy = {},
                            onSpeak = {}
                        )
                    }
                }
            }
            composeTestRule.waitForIdle()

            // Verify inline chat sentiment & haptic intensity pills render on incoming assistant messages
            composeTestRule.onNodeWithTag("chat_message_sentiment_indicator_101")
                .assertIsDisplayed()
            composeTestRule.onNodeWithTag("chat_message_sentiment_label_101", useUnmergedTree = true)
                .assertTextContains("Positive", substring = true)

            composeTestRule.onNodeWithTag("chat_message_sentiment_indicator_102")
                .assertIsDisplayed()
            composeTestRule.onNodeWithTag("chat_message_sentiment_label_102", useUnmergedTree = true)
                .assertTextContains("Critical", substring = true)

            // Trigger Orion Neural TTS sentiment haptic for message 101 -> live chat banner & active message icon illuminate
            val dispatched = orionPlayer.triggerOrionSentimentHaptic(
                context = context,
                text = positiveMsg.content,
                messageId = 101L
            )
            assertNotNull(dispatched)
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("chat_live_tts_sentiment_banner").assertIsDisplayed()
            composeTestRule.onNodeWithTag("chat_live_tts_sentiment_title", useUnmergedTree = true)
                .assertTextContains("Orion Neural TTS", substring = true)
            composeTestRule.onNodeWithTag("chat_message_sentiment_active_tts_icon_101", useUnmergedTree = true)
                .assertIsDisplayed()

            // Stopping Orion playback marks the live neural TTS sentiment banner idle
            orionPlayer.stop()
            composeTestRule.waitForIdle()
            assertFalse(com.example.voice.MessageSentimentHapticEngine.liveTtsHapticState.value.isActive)

            // Trigger System Neural TTS via TextToSpeechManager.speak for message 102
            com.example.voice.MessageSentimentHapticEngine.resetDiagnosticsForTest()
            ttsManager.speak(criticalMsg.content, messageId = 102L)
            composeTestRule.waitForIdle()
            assertEquals(
                com.example.voice.SentimentBand.STRONG_NEGATIVE,
                com.example.voice.MessageSentimentHapticEngine.liveTtsHapticState.value.sentiment.band
            )
        } finally {
            ttsManager.shutdown()
            orionPlayer.release()
            com.example.voice.MessageSentimentHapticEngine.resetDiagnosticsForTest()
            AppSettingsManager.setTtsSentimentHapticEnabled(context, true)
            AppSettingsManager.setTtsSentimentHapticScale(context, 1.0f)
            activityController.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun v65_handsFreeRadarUiResync_showsPausedWhenToggleOnAndEngineNullified() {
        val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            com.example.voice.AudioStateMediator.updateVoiceSessionState(com.example.voice.VoiceSessionState.IDLE)
            var isToggleEnabled by mutableStateOf(true)
            var isEngineListening by mutableStateOf(false)

            activityController.get().setContent {
                GeminiWakeTheme {
                    androidx.compose.foundation.layout.Column {
                        com.example.ui.components.TopBarHandsFreeRadarPill(
                            isActive = isEngineListening,
                            audioRmsDb = 0f,
                            isSleepMode = false,
                            onToggle = { isToggleEnabled = !isToggleEnabled },
                            testTagPrefix = "home",
                            isToggleEnabled = isToggleEnabled
                        )
                        com.example.ui.components.HandsFreeRadarStatusPill(
                            isHandsFreeModeEnabled = isToggleEnabled,
                            isActivelyListeningForWakeWord = isEngineListening,
                            audioRmsDb = 0f
                        )
                        com.example.ui.components.HandsFreeRadarSwitchRow(
                            isHandsFreeModeEnabled = isToggleEnabled,
                            onSetHandsFreeModeEnabled = { isToggleEnabled = it },
                            switchTestTag = "resync_test_hands_free_switch",
                            isActivelyListening = isEngineListening
                        )
                        Box(modifier = androidx.compose.ui.Modifier.fillMaxSize()) {
                            MovableHandsFreePillOverlay(
                                visible = isToggleEnabled,
                                isActivelyListening = isEngineListening,
                                isHandsFreeEnabled = isToggleEnabled,
                                activeWakePhrase = "Hey Gemini",
                                onToggleHandsFree = { isToggleEnabled = it }
                            )
                        }
                    }
                }
            }
            composeTestRule.waitForIdle()

            // When user toggle is ON but engine capture is nullified/false (FSM == IDLE), UI stays ON and renders Paused / Conv Idle
            composeTestRule.onNodeWithTag("home_topbar_hands_free_pill")
                .assertIsDisplayed()
                .assertTextContains("Paused", substring = true)
            assertEquals(
                "TopBar green ripple must NOT render while engine is nullified",
                0,
                composeTestRule.onAllNodesWithTag("home_topbar_hands_free_ripple", useUnmergedTree = true).fetchSemanticsNodes().size
            )
            composeTestRule.onNodeWithTag("hands_free_radar_active_pill")
                .assertIsDisplayed()
            composeTestRule.onNode(
                hasText("Conv Idle", substring = true) and hasAnyAncestor(hasTestTag("hands_free_radar_active_pill"))
            ).assertIsDisplayed()
            composeTestRule.onNodeWithTag("hands_free_radar_switch_row")
                .assertIsDisplayed()
            composeTestRule.onNode(
                hasText("FSM: IDLE • Continuous loop ready", substring = true) and hasAnyAncestor(hasTestTag("hands_free_radar_switch_row"))
            ).assertIsDisplayed()
            composeTestRule.onNodeWithTag("active_wake_word_overlay_label", useUnmergedTree = true)
                .assertTextContains("LISTENING • \"Hey Gemini\"", substring = true)

            // Once engine re-binds (isEngineListening = true, FSM == LISTENING), UI transitions cleanly to Radar / Conv ON
            isEngineListening = true
            com.example.voice.AudioStateMediator.updateVoiceSessionState(com.example.voice.VoiceSessionState.LISTENING)
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("home_topbar_hands_free_pill")
                .assertTextContains("Radar", substring = true)
            composeTestRule.onNode(
                hasText("Conv ON", substring = true) and hasAnyAncestor(hasTestTag("hands_free_radar_active_pill"))
            ).assertIsDisplayed()
            composeTestRule.onNode(
                hasText("FSM: LISTENING • VAD 1800ms", substring = true) and hasAnyAncestor(hasTestTag("hands_free_radar_switch_row"))
            ).assertIsDisplayed()
            composeTestRule.onNodeWithTag("active_wake_word_overlay_label", useUnmergedTree = true)
                .assertTextContains("LISTENING • Speak or say \"Hey Gemini\"", substring = true)
        } finally {
            com.example.voice.AudioStateMediator.updateVoiceSessionState(com.example.voice.VoiceSessionState.IDLE)
            activityController.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
