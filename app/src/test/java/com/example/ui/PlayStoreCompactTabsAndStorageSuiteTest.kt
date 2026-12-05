package com.example.ui

import android.app.Application
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import com.example.BuildConfig
import com.example.R
import com.example.cache.BufferMetrics
import com.example.data.model.ChatSession
import com.example.nexus.ui.NexusOverlayPosture
import com.example.nexus.ui.NexusWorkspaceOverlay
import com.example.nexus.ui.NexusWorkspaceViewModel
import com.example.ui.components.CompactAutoHideChatProfileBar
import com.example.ui.components.GeminiControlSheet
import com.example.ui.components.SettingsDiagnosticsTabContent
import com.example.ui.theme.AppTheme
import com.example.ui.theme.GeminiWakeTheme
import com.example.util.AppSettingsManager
import com.example.util.LocalStorageQuotaMonitor
import com.example.util.StudioPruneReport
import com.example.util.StudioStorageLifecycleLogger
import com.example.util.StudioStorageLogHelper
import com.example.util.StudioTrackedDirectory
import com.example.voice.HandsFreeVoiceState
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
import org.robolectric.shadows.ShadowStatFs
import java.io.File
import java.nio.charset.StandardCharsets

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class PlayStoreCompactTabsAndStorageSuiteTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var context: Context

    private val trackedDirNames = listOf(
        LocalStorageQuotaMonitor.DIR_STUDIO_CAMERA_CLIPS,
        LocalStorageQuotaMonitor.DIR_VIDEO_SNIPPET_CLIPBOARD,
        LocalStorageQuotaMonitor.DIR_STUDIO_PHOTO_BUFFER,
        LocalStorageQuotaMonitor.DIR_STUDIO_DOC_BUFFER,
        LocalStorageQuotaMonitor.DIR_3D_ADVENTURE_CACHE,
        LocalStorageQuotaMonitor.DIR_STUDIO_3D_CAPTURES,
        LocalStorageQuotaMonitor.DIR_STUDIO_RENDERED_VIDEOS,
        LocalStorageQuotaMonitor.DIR_ADVENTURE_VIDEO_CACHE
    )

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.cacheDir.mkdirs()
        // Simulate Samsung Galaxy Note 20 5G (SM-N981U) 128 GB UFS 3.1 partition
        ShadowStatFs.registerStats(context.cacheDir, 33_554_432, 16_777_216, 16_777_216)

        AppSettingsManager.ensureInitialized(context)
        resetChromeAndStorageState()
    }

    @After
    fun tearDown() {
        resetChromeAndStorageState()
    }

    private fun resetChromeAndStorageState() {
        AppSettingsManager.setNexusTabVisible(context, true)
        AppSettingsManager.setNexusOverlayMode(context, AppSettingsManager.DEFAULT_NEXUS_OVERLAY_MODE)
        AppSettingsManager.setChatProfileTabVisible(context, true)
        AppSettingsManager.setChatProfileTabPinned(context, false)
        AppSettingsManager.setChatProfileAutoHideEnabled(context, true)
        runBlocking {
            AppSettingsManager.setStudioLifecycleLoggingEnabled(context, true)
        }
        StudioStorageLogHelper.clearLog(context)
        trackedDirNames.forEach { dirName ->
            File(context.cacheDir, dirName).deleteRecursively()
        }
        File(context.cacheDir, StudioStorageLogHelper.EXPORT_CACHE_SUBDIR).deleteRecursively()
    }

    @Test
    fun playStoreUpdateReadiness_verifiesVersionCode30_manifestHygiene_andDiagnosticsCard() {
        assertEquals("com.aistudio.geminiwake.vztrkq", BuildConfig.APPLICATION_ID)
        assertEquals(76, BuildConfig.VERSION_CODE)
        assertEquals("76.0", BuildConfig.VERSION_NAME)

        // Adaptive launcher icons must exist and never regress
        assertTrue(R.mipmap.ic_launcher != 0)
        assertTrue(R.mipmap.ic_launcher_round != 0)
        assertEquals("Gemi", context.getString(R.string.app_name))

        // Verify strict Play Console manifest hygiene: zero prohibited/legacy storage or AD_ID permissions
        val pkgInfo = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS
        )
        val requestedPermissions = pkgInfo.requestedPermissions?.toSet().orEmpty()
        val forbiddenPermissions = setOf(
            "android.permission.READ_EXTERNAL_STORAGE",
            "android.permission.WRITE_EXTERNAL_STORAGE",
            "android.permission.READ_MEDIA_IMAGES",
            "android.permission.READ_MEDIA_VIDEO",
            "android.permission.READ_MEDIA_AUDIO",
            "android.permission.REQUEST_INSTALL_PACKAGES",
            "android.permission.FOREGROUND_SERVICE_REMOTE_MESSAGING",
            "com.google.android.gms.permission.AD_ID"
        )
        forbiddenPermissions.forEach { forbidden ->
            assertFalse(
                "Manifest must strip prohibited Play Store permission: $forbidden",
                requestedPermissions.contains(forbidden)
            )
        }

        val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            activityController.get().setContent {
                GeminiWakeTheme {
                    SettingsDiagnosticsTabContent()
                }
            }
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("settings_diagnostics_tab_content")
                .performScrollToKey("diagnostics_play_store_readiness_card")
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("settings_diagnostics_play_store_card").assertIsDisplayed()
            composeTestRule.onNodeWithTag("diagnostics_play_store_version_text")
                .assertTextContains("Version: 76.0 (versionCode 76)", substring = true)
        } finally {
            activityController.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun quotaMonitorFiveTrackedDirectories_strictAdventureParity_and30DayLifecycleLogExportHelper() {
        fun writeSizedFile(dirName: String, fileName: String, sizeBytes: Int) {
            val dir = File(context.cacheDir, dirName).apply { mkdirs() }
            File(dir, fileName).writeBytes(ByteArray(sizeBytes) { 0x2A })
        }

        writeSizedFile(LocalStorageQuotaMonitor.DIR_STUDIO_CAMERA_CLIPS, "clip.mp4", 110_000)
        writeSizedFile(LocalStorageQuotaMonitor.DIR_VIDEO_SNIPPET_CLIPBOARD, "snip.mp4", 220_000)
        writeSizedFile(LocalStorageQuotaMonitor.DIR_STUDIO_PHOTO_BUFFER, "photo.jpg", 330_000)
        writeSizedFile(LocalStorageQuotaMonitor.DIR_STUDIO_DOC_BUFFER, "doc.pdf", 440_000)
        writeSizedFile(LocalStorageQuotaMonitor.DIR_3D_ADVENTURE_CACHE, "mesh.glb", 550_000)
        // Auxiliary 3D captures folder must NOT inflate strict 3d_adventure_cache byte count,
        // while still being accounted for in total usedStudioCacheBytes!
        writeSizedFile(LocalStorageQuotaMonitor.DIR_STUDIO_3D_CAPTURES, "aux_capture.png", 77_000)

        val monitor = LocalStorageQuotaMonitor(context = context, limitMb = 500L)
        assertEquals(110_000L, monitor.getCameraClipsBytes())
        assertEquals(220_000L, monitor.getVideoClipboardBytes())
        assertEquals(330_000L, monitor.getPhotoBufferBytes())
        assertEquals(440_000L, monitor.getDocBufferBytes())
        assertEquals(550_000L, monitor.getAdventureCacheBytes())

        val dirMap = monitor.getTrackedDirectoryBytesMap()
        assertEquals(5, dirMap.size)
        assertEquals(110_000L, dirMap[StudioTrackedDirectory.CAMERA_CLIPS])
        assertEquals(220_000L, dirMap[StudioTrackedDirectory.VIDEO_CLIPBOARD])
        assertEquals(330_000L, dirMap[StudioTrackedDirectory.PHOTO_BUFFER])
        assertEquals(440_000L, dirMap[StudioTrackedDirectory.DOC_BUFFER])
        assertEquals(550_000L, dirMap[StudioTrackedDirectory.ADVENTURE_CACHE])

        val breakdown = monitor.getUsageBreakdown()
        assertEquals(550_000L, breakdown.adventureCacheBytes)
        assertEquals(77_000L, breakdown.auxiliary3dCapturesBytes)
        assertEquals(1_650_000L, breakdown.fiveTrackedDirectoriesTotalBytes)
        assertEquals(1_727_000L, breakdown.usedStudioCacheBytes)

        // Seed 35 consecutive calendar days into StudioStorageLifecycleLogger and verify 30-day retention cap
        val baseDayMs = 1_760_000_000_000L // fixed anchor timestamp
        val oneDayMs = 24L * 60L * 60L * 1000L
        for (dayOffset in 0 until 35) {
            val eventMs = baseDayMs + (dayOffset * oneDayMs)
            StudioStorageLifecycleLogger.logAutoUploadStatus(
                context = context,
                wifiOnly = true,
                status = "SUCCESS",
                assetId = "asset_day_$dayOffset",
                nowMs = eventMs
            )
        }
        val pruneReport = StudioPruneReport(
            initialUsedBytes = 420L * 1024L * 1024L,
            finalUsedBytes = 210L * 1024L * 1024L,
            bytesReclaimed = 210L * 1024L * 1024L,
            tier1FilesDeleted = 3,
            tier1RowsRemoved = 3,
            tier2FilesDeleted = 1,
            tier2AssetsMarkedDeleted = 1,
            lowWaterMarkReached = true
        )
        StudioStorageLifecycleLogger.logPruningEvent(
            context = context,
            report = pruneReport,
            triggerSource = "MANUAL",
            nowMs = baseDayMs + (34 * oneDayMs) + 5_000L
        )

        val summary = StudioStorageLogHelper.readSummary(context)
        assertEquals(30, summary.retainedDayCount)
        assertEquals(31, summary.eventCount) // 30 daily upload events (days 5..34) + 1 prune event on day 34
        assertFalse(summary.logText.contains("asset_day_0"))
        assertFalse(summary.logText.contains("asset_day_4"))
        assertTrue(summary.logText.contains("asset_day_5"))
        assertTrue(summary.logText.contains("asset_day_34"))
        assertTrue(summary.logText.contains("[PRUNE] trigger=MANUAL"))

        // Verify FileProvider .txt attachment share intent
        val shareChooser = StudioStorageLogHelper.createShareLogFileIntent(context)
        assertEquals(Intent.ACTION_CHOOSER, shareChooser.action)
        @Suppress("DEPRECATION")
        val innerSendIntent = shareChooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
        assertNotNull(innerSendIntent)
        assertEquals(Intent.ACTION_SEND, innerSendIntent!!.action)
        assertEquals("text/plain", innerSendIntent.type)
        @Suppress("DEPRECATION")
        val streamUri = innerSendIntent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
        assertNotNull("Share intent must attach a FileProvider EXTRA_STREAM .txt Uri", streamUri)
        assertEquals("content", streamUri!!.scheme)
        assertEquals("${context.packageName}.fileprovider", streamUri.authority)
        assertTrue(
            "Share intent must grant temporary read URI permission",
            (innerSendIntent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0
        )

        // Verify SAF save round-trip using a local file:// Uri resolved by ContentResolver
        val safDestFile = File(context.cacheDir, "saf_exported_lifecycle_log.txt")
        val savedOk = StudioStorageLogHelper.saveToSafUri(
            context = context,
            destinationUri = Uri.fromFile(safDestFile)
        )
        assertTrue(savedOk)
        val safSavedContent = safDestFile.readText(StandardCharsets.UTF_8)
        assertTrue(safSavedContent.contains("asset_day_34"))

        // Verify clipboard copy & clear
        val copied = StudioStorageLogHelper.copyToClipboard(context)
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        assertEquals(copied, clipboard.primaryClip?.getItemAt(0)?.text?.toString())

        assertTrue(StudioStorageLogHelper.clearLog(context))
        assertEquals("", StudioStorageLogHelper.readLog(context))
        assertEquals(0, StudioStorageLogHelper.readSummary(context).eventCount)
    }

    @Test
    fun compactNexusOverlay_hidesToEdgeSliver_andRestoresViaSliverOrControlSheet() {
        val application = ApplicationProvider.getApplicationContext<Application>()
        val nexusViewModel = NexusWorkspaceViewModel(application)
        assertEquals(NexusOverlayPosture.MINIMIZED_PILL, nexusViewModel.posture.value)
        assertTrue(AppSettingsManager.isNexusTabVisible(context))

        var showControlSheet by mutableStateOf(false)

        val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            activityController.get().setContent {
                GeminiWakeTheme {
                    Box(modifier = Modifier.fillMaxSize()) {
                        if (showControlSheet) {
                            GeminiControlSheet(
                                chat = null,
                                bufferMetrics = BufferMetrics(),
                                appTheme = AppTheme.SYSTEM,
                                onSetAppTheme = {},
                                isHandsFreeActive = false,
                                handsFreeVoiceState = HandsFreeVoiceState.IDLE,
                                onToggleHandsFree = {},
                                wakeWordSensitivity = 0.5f,
                                onSetWakeWordSensitivity = {},
                                stopwatchSeconds = 0L,
                                isStopwatchRunning = false,
                                onToggleStopwatch = {},
                                onResetStopwatch = {},
                                onOpenCoupler = {},
                                onOpenBufferBridge = {},
                                onEditChat = {},
                                onExportConversation = {},
                                onDismiss = { showControlSheet = false }
                            )
                        }
                        NexusWorkspaceOverlay(
                            nexusViewModel = nexusViewModel,
                            speechCoordinator = null
                        )
                    }
                }
            }
            composeTestRule.waitForIdle()

            // Cold launch shows compact upper-right minimized pill
            composeTestRule.onNodeWithTag("nexus_minimized_pill").assertIsDisplayed()
            assertEquals(0, composeTestRule.onAllNodesWithTag("nexus_hidden_restore_sliver").fetchSemanticsNodes().size)

            // Hide from pill -> collapses into ultra-thin edge restore sliver & persists false
            composeTestRule.onNodeWithTag("nexus_hide_to_sliver_button").performClick()
            composeTestRule.waitForIdle()

            assertFalse(AppSettingsManager.isNexusTabVisible(context))
            assertEquals(0, composeTestRule.onAllNodesWithTag("nexus_minimized_pill").fetchSemanticsNodes().size)
            composeTestRule.onNodeWithTag("nexus_hidden_restore_sliver").assertIsDisplayed()

            // Restore with a single tap on the edge sliver
            composeTestRule.onNodeWithTag("nexus_hidden_restore_sliver").performClick()
            composeTestRule.waitForIdle()

            assertTrue(AppSettingsManager.isNexusTabVisible(context))
            composeTestRule.onNodeWithTag("nexus_minimized_pill").assertIsDisplayed()

            // Expand into swipe sheet, then hide using the compact header's Hide button
            composeTestRule.onNodeWithTag("nexus_minimized_pill").performClick()
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("nexus_swipe_sheet_container").assertIsDisplayed()

            composeTestRule.onNodeWithTag("nexus_header_hide_button").performClick()
            composeTestRule.waitForIdle()
            assertFalse(AppSettingsManager.isNexusTabVisible(context))
            composeTestRule.onNodeWithTag("nexus_hidden_restore_sliver").assertIsDisplayed()

            // Open GeminiControlSheet and toggle Nexus back ON via control_sheet_nexus_tab_switch
            showControlSheet = true
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("control_sheet_nexus_tab_switch")
                .performScrollTo()
                .assertIsOff()
                .performClick()
            composeTestRule.waitForIdle()

            assertTrue(AppSettingsManager.isNexusTabVisible(context))
            composeTestRule.onNodeWithTag("control_sheet_nexus_tab_switch").assertIsOn()
            composeTestRule.onNodeWithTag("nexus_minimized_pill").assertIsDisplayed()
        } finally {
            activityController.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun compactChatProfileBar_autoHidesOnScrollTypingOr4sIdle_andSupportsPinAndHideOnHomeAndChat() {
        val sampleProfiles = listOf(
            ChatSession(id = 1L, title = "Daily Desk", wakeWord = "hey gemi", isDefaultWakeChat = true),
            ChatSession(id = 2L, title = "Code Lab", wakeWord = "code mode", isDefaultWakeChat = false)
        )

        var homeScrolling by mutableStateOf(false)
        var chatTyping by mutableStateOf(false)

        val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            activityController.get().setContent {
                GeminiWakeTheme {
                    Column {
                        CompactAutoHideChatProfileBar(
                            chats = sampleProfiles,
                            tagPrefix = "home",
                            isScrolling = homeScrolling,
                            isTyping = false,
                            onSelectProfile = {},
                            onCreateProfile = {}
                        )
                        CompactAutoHideChatProfileBar(
                            chats = sampleProfiles,
                            tagPrefix = "chat",
                            activeChatIdOverride = 2L,
                            isScrolling = false,
                            isTyping = chatTyping,
                            onSelectProfile = {}
                        )
                    }
                }
            }
            composeTestRule.waitForIdle()

            // Initially expanded on both Home and Chat
            composeTestRule.onNodeWithTag("home_profile_switcher_bar").assertIsDisplayed()
            composeTestRule.onNodeWithTag("home_profile_chip_1").assertIsDisplayed()
            composeTestRule.onNodeWithTag("home_add_profile_button").assertIsDisplayed()
            composeTestRule.onNodeWithTag("chat_profile_switcher_bar").assertIsDisplayed()
            composeTestRule.onNodeWithTag("chat_profile_chip_2").assertIsDisplayed()

            // 1. Auto-hide on scroll (Home) and typing (Chat)
            homeScrolling = true
            chatTyping = true
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("home_profile_collapsed_chip").assertIsDisplayed()
            composeTestRule.onNodeWithTag("chat_profile_collapsed_chip").assertIsDisplayed()
            assertEquals(0, composeTestRule.onAllNodesWithTag("home_profile_chip_1").fetchSemanticsNodes().size)

            // 2. Single tap on collapsed chip re-expands immediately once scroll/typing stops
            homeScrolling = false
            chatTyping = false
            composeTestRule.waitForIdle()
            // Remains latched in collapsed state after scroll stops until user taps!
            composeTestRule.onNodeWithTag("home_profile_collapsed_chip").assertIsDisplayed()

            composeTestRule.onNodeWithTag("home_profile_collapsed_chip").performClick()
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("home_profile_chip_1").assertIsDisplayed()

            // 3. 4-second inactivity auto-collapse when unpinned
            composeTestRule.mainClock.advanceTimeBy(4_200L)
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("home_profile_collapsed_chip").assertIsDisplayed()

            // 4. Pinning locks both Home & Chat profile strips open across scroll, typing & >4s idle
            composeTestRule.onNodeWithTag("home_profile_pin_button").performClick()
            composeTestRule.waitForIdle()
            assertTrue(AppSettingsManager.isChatProfileTabPinned(context))

            homeScrolling = true
            chatTyping = true
            composeTestRule.mainClock.advanceTimeBy(5_000L)
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("home_profile_chip_1").assertIsDisplayed()
            composeTestRule.onNodeWithTag("chat_profile_chip_2").assertIsDisplayed()

            // 5. Hide button tucks the Chat Profile bar away completely (persisted in AppSettingsManager)
            composeTestRule.onNodeWithTag("home_profile_hide_button").performClick()
            composeTestRule.waitForIdle()
            assertFalse(AppSettingsManager.isChatProfileTabVisible(context))
            assertEquals(0, composeTestRule.onAllNodesWithTag("home_profile_switcher_bar").fetchSemanticsNodes().size)
            assertEquals(0, composeTestRule.onAllNodesWithTag("chat_profile_switcher_bar").fetchSemanticsNodes().size)
        } finally {
            activityController.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
