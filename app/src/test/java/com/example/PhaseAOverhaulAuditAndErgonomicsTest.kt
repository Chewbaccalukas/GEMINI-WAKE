package com.example

import android.content.Context
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.AppDatabase
import com.example.data.repository.VoiceBookmarkSaveResult
import com.example.haptics.HapticFeedbackManager
import com.example.ui.components.GemiObsidianChromeTokens
import com.example.ui.components.isCompactPhoneLandscape
import com.example.ui.components.isTrueTabletViewport
import com.example.ui.screens.AdaptiveHapticCalibrationScreen
import com.example.ui.screens.CloudBackupVaultScreen
import com.example.ui.screens.CustomDictationSettingsScreen
import com.example.ui.screens.GoogleAuthScreen
import com.example.ui.screens.HapticManagerScreen
import com.example.ui.screens.VoiceBookmarksSettingsScreen
import com.example.ui.theme.AppTheme
import com.example.ui.theme.GeminiWakeTheme
import com.example.util.AppSettingsManager
import com.example.util.rethrowIfCancellation
import com.example.util.runSuspendCatching
import com.example.voice.TriggerPhraseValidationResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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

/**
 * Targeted Phase A Organizational Restructure & Stabilization Overhaul verification suite
 * for Gemi Wake up (`com.aistudio.geminiwake.vztrkq`), calibrated for:
 * - Samsung Galaxy Note 20 5G (`SM-N981U`, `412x915dp` portrait / `915x412dp` landscape)
 * - Lenovo IdeaTab Gen 2 (`TB336FU`, `800x1280dp` portrait / `1280x800dp` landscape)
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class PhaseAOverhaulAuditAndErgonomicsTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        AppSettingsManager.ensureInitialized(context)
        HapticFeedbackManager.initContext(context)
        HapticFeedbackManager.resetForTest()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    @After
    fun tearDown() {
        HapticFeedbackManager.resetForTest()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    // =========================================================================
    // 1. Coroutine Cancellation Safety & Core Invariants
    // =========================================================================

    @Test
    fun coroutineCancellationSafety_rethrowsCancellationAndCatchesNonCancellation() = runBlocking {
        try {
            runSuspendCatching {
                throw CancellationException("parent scope cancelled")
            }
            fail("Expected CancellationException to propagate out of runSuspendCatching")
        } catch (expected: CancellationException) {
            assertEquals("parent scope cancelled", expected.message)
        }

        val failureResult = runSuspendCatching {
            throw IllegalStateException("recoverable network failure")
        }
        assertTrue(failureResult.isFailure)
        assertEquals("recoverable network failure", failureResult.exceptionOrNull()?.message)

        try {
            rethrowIfCancellation(CancellationException("direct cancel"))
            fail("Expected rethrowIfCancellation to rethrow CancellationException")
        } catch (expected: CancellationException) {
            assertEquals("direct cancel", expected.message)
        }

        // Non-cancellation throwables must not be rethrown by rethrowIfCancellation
        rethrowIfCancellation(IllegalArgumentException("non-cancellation"))
    }

    @Test
    fun gemiObsidianTokens_andHardwareViewportClassification_andDbVersion29Invariant() {
        assertEquals(Color(0xFF0A0D12), GemiObsidianChromeTokens.ObsidianSurface)
        assertEquals(Color(0xFF00E5FF), GemiObsidianChromeTokens.ElectricCyan)
        assertEquals(Color(0xFF10B981), GemiObsidianChromeTokens.SignalEmerald)
        assertEquals(52.dp, GemiObsidianChromeTokens.CompactLandscapeTopBarHeight)

        // Galaxy Note 20 5G Portrait (412x915dp)
        assertFalse(isCompactPhoneLandscape(maxWidth = 412.dp, maxHeight = 915.dp))
        assertFalse(isTrueTabletViewport(maxWidth = 412.dp, maxHeight = 915.dp))

        // Galaxy Note 20 5G Landscape (915x412dp) -> compact phone landscape, NOT true tablet
        assertTrue(isCompactPhoneLandscape(maxWidth = 915.dp, maxHeight = 412.dp))
        assertFalse(isTrueTabletViewport(maxWidth = 915.dp, maxHeight = 412.dp))

        // Lenovo IdeaTab Gen 2 Portrait (800x1280dp) -> true tablet, NOT compact phone landscape
        assertFalse(isCompactPhoneLandscape(maxWidth = 800.dp, maxHeight = 1280.dp))
        assertTrue(isTrueTabletViewport(maxWidth = 800.dp, maxHeight = 1280.dp))

        // Lenovo IdeaTab Gen 2 Landscape (1280x800dp) -> true tablet, NOT compact phone landscape
        assertFalse(isCompactPhoneLandscape(maxWidth = 1280.dp, maxHeight = 800.dp))
        assertTrue(isTrueTabletViewport(maxWidth = 1280.dp, maxHeight = 800.dp))

        // Strict Gemi Wake up invariant: compiled Room AppDatabase locked at version = 29
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            assertEquals(29, db.openHelper.readableDatabase.version)
        } finally {
            db.close()
        }
    }

    // =========================================================================
    // 2. Secondary Screens: Unobstructed >= 48dp Back Buttons & Zero Top-Bar Pills
    // =========================================================================

    @Test
    @Config(qualifiers = "w915dp-h412dp-xxhdpi")
    fun secondaryScreens_compactPhoneLandscape_haveNoObstructingTopBarPills_and48dpBackButtons() {
        var backClicks = 0
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        controller.get().setContent {
            GeminiWakeTheme(appTheme = AppTheme.DARK) {
                VoiceBookmarksSettingsScreen(
                    triggers = emptyList(),
                    pinnedTurnOptions = emptyList(),
                    onValidatePhrase = { _, _ ->
                        TriggerPhraseValidationResult(
                            isValid = true,
                            normalizedPhrase = "open notes",
                            syllableCount = 3
                        )
                    },
                    onSaveTrigger = { _, _, _, _, _, _ -> VoiceBookmarkSaveResult.InvalidTarget("noop") },
                    onToggleTriggerEnabled = { _, _ -> },
                    onDeleteTrigger = { _, _ -> },
                    onRestoreTrigger = {},
                    onBack = { backClicks++ }
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("voice_bookmarks_back_button")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(1, backClicks)

        // Retired top-bar pills must NOT be mounted
        assertEquals(0, composeTestRule.onAllNodesWithTag("global_top_bar_sync_status_indicator").fetchSemanticsNodes().size)
        assertEquals(0, composeTestRule.onAllNodesWithTag("voice_bookmarks_top_bar_voice_activity_badge").fetchSemanticsNodes().size)

        // Also check CustomDictationSettingsScreen in Note 20 5G landscape (single-column, no top pills)
        var dictationBackClicks = 0
        controller.get().setContent {
            GeminiWakeTheme(appTheme = AppTheme.DARK) {
                CustomDictationSettingsScreen(onBack = { dictationBackClicks++ })
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("custom_dictation_back_button")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(1, dictationBackClicks)
        assertEquals(0, composeTestRule.onAllNodesWithTag("custom_dictation_top_bar_sync_mode_indicator").fetchSemanticsNodes().size)
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun hapticAndVaultSecondaryScreens_note20Portrait_haveCleanTopBars_and48dpBackButtons() {
        var hapticBackClicks = 0
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        controller.get().setContent {
            GeminiWakeTheme(appTheme = AppTheme.DARK) {
                HapticManagerScreen(
                    knownWakeWords = listOf("Hey Gemini"),
                    onOpenGeneralElements = {},
                    onBack = { hapticBackClicks++ }
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("haptic_manager_back_button")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(1, hapticBackClicks)
        assertEquals(0, composeTestRule.onAllNodesWithTag("haptic_manager_top_bar_sync_mode_indicator").fetchSemanticsNodes().size)

        var calBackClicks = 0
        controller.get().setContent {
            GeminiWakeTheme(appTheme = AppTheme.DARK) {
                AdaptiveHapticCalibrationScreen(onBack = { calBackClicks++ })
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("adaptive_cal_back_button")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(1, calBackClicks)
        assertEquals(0, composeTestRule.onAllNodesWithTag("adaptive_cal_top_bar_sync_mode_indicator").fetchSemanticsNodes().size)

        var vaultBackClicks = 0
        controller.get().setContent {
            GeminiWakeTheme(appTheme = AppTheme.DARK) {
                CloudBackupVaultScreen(
                    cloudChats = emptyList(),
                    cloudMessages = emptyList(),
                    localChats = emptyList(),
                    userEmail = "workbench@example.com",
                    userDisplayName = "Workbench",
                    cloudSyncStatus = "Synced",
                    isCloudOperationInProgress = false,
                    cloudVaultStatusMessage = null,
                    onBack = { vaultBackClicks++ },
                    onSyncNow = {},
                    onSignOut = {},
                    onRestoreToDevice = {},
                    onDeleteFromCloud = {}
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("cloud_vault_back_button")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(1, vaultBackClicks)
        assertEquals(0, composeTestRule.onAllNodesWithTag("cloud_vault_top_bar_sync_mode_indicator").fetchSemanticsNodes().size)
    }

    // =========================================================================
    // 3. GoogleAuthScreen Ergonomics Across Note 20 5G & Lenovo IdeaTab Gen 2
    // =========================================================================

    @Test
    @Config(qualifiers = "w915dp-h412dp-xxhdpi")
    fun googleAuthScreen_note20CompactLandscape_keepsSignInButtonVisibleAnd48dp() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        controller.get().setContent {
            GeminiWakeTheme(appTheme = AppTheme.DARK) {
                GoogleAuthScreen(onSignedIn = {})
            }
        }
        composeTestRule.waitForIdle()
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        composeTestRule.onNodeWithTag("google_auth_screen").assertIsDisplayed()
        composeTestRule.onNodeWithTag("google_auth_scroll_container").assertIsDisplayed()
        composeTestRule.onNodeWithTag("google_sign_in_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    @Config(qualifiers = "w800dp-h1280dp-xhdpi")
    fun googleAuthScreen_lenovoIdeaTabPortrait_rendersCenteredScrollableWith48dpSignIn() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        controller.get().setContent {
            GeminiWakeTheme(appTheme = AppTheme.DARK) {
                GoogleAuthScreen(onSignedIn = {})
            }
        }
        composeTestRule.waitForIdle()
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        composeTestRule.onNodeWithTag("google_auth_screen").assertIsDisplayed()
        composeTestRule.onNodeWithTag("google_auth_scroll_container").assertIsDisplayed()
        composeTestRule.onNodeWithTag("google_sign_in_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-xhdpi")
    fun googleAuthScreen_lenovoIdeaTabLandscape_rendersCleanlyWith48dpSignIn() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        controller.get().setContent {
            GeminiWakeTheme(appTheme = AppTheme.DARK) {
                GoogleAuthScreen(onSignedIn = {})
            }
        }
        composeTestRule.waitForIdle()
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        composeTestRule.onNodeWithTag("google_auth_screen").assertIsDisplayed()
        composeTestRule.onNodeWithTag("google_auth_scroll_container").assertIsDisplayed()
        composeTestRule.onNodeWithTag("google_sign_in_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
    }
}
