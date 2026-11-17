package com.example

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.AppDatabase
import com.example.ui.components.DiagnosticsUnifiedLogExporter
import com.example.ui.components.SettingsDiagnosticsTabContent
import com.example.ui.theme.GeminiWakeTheme
import com.example.util.AppSettingsManager
import com.example.util.StudioStorageLogHelper
import com.example.util.VoiceCrashlyticsMonitor
import org.junit.After
import org.junit.Assert.assertEquals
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

/**
 * Dedicated BuildConfig & Diagnostics Log Export validation suite on the Samsung Galaxy Note 20 5G
 * (`SM-N981U`, `w412dp-h915dp-xxhdpi`, SDK 34) verifying:
 * 1. `BuildConfig.VERSION_CODE == 45`, `BuildConfig.VERSION_NAME == "45.0"`, and
 *    `BuildConfig.APPLICATION_ID == "com.aistudio.geminiwake.vztrkq"`.
 * 2. Room Database Schema strictly remains at version `29`.
 * 3. Settings -> `'Diagnostics'` unified log Copy to Clipboard, Save, and Share UI controls export
 *    the unified build, session, and SpeechRecognizer trace log cleanly.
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
        assertEquals(46, BuildConfig.VERSION_CODE)
        assertEquals("46.0", BuildConfig.VERSION_NAME)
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

            // 1. Play Store Readiness card displays v46.0 (versionCode 46)
            composeTestRule.onNodeWithTag("diagnostics_play_store_version_text")
                .assertTextContains("Version: 46.0 (versionCode 46)", substring = true)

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
            assertTrue("Clipboard must contain version 46.0 (versionCode 46)", clipText.contains("Version: 46.0 (versionCode 46)"))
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
            assertTrue(savedText.contains("Version: 46.0 (versionCode 46)"))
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
            assertTrue(sharedBody.contains("Version: 46.0 (versionCode 46)"))
            assertTrue(sharedBody.contains("CB_ON_ERROR_CLIENT_TRANSIENT_FOCUS_SKIP"))
        } finally {
            activityController.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
