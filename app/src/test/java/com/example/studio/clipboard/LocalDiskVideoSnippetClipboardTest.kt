package com.example.studio.clipboard

import android.app.Application
import android.content.Context
import android.net.Uri
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.BuildConfig
import com.example.data.dao.ProjectStudioDao
import com.example.data.db.AppDatabase
import com.example.nexus.data.NexusWorkspaceRepository
import com.example.nexus.ui.NexusOverlayPosture
import com.example.nexus.ui.NexusWorkspaceOverlay
import com.example.nexus.ui.NexusWorkspaceViewModel
import com.example.ui.theme.AppTheme
import com.example.ui.theme.GeminiWakeTheme
import com.example.util.AppSettingsManager
import com.example.util.LocalStorageQuotaMonitor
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
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowStatFs
import java.io.File
import java.security.MessageDigest

/**
 * Phase 2A Verification Suite for [LocalDiskVideoSnippetClipboard], [VideoSnippetClipboardPanel],
 * and Nexus Workspace `CLIPS` tab integration on the Samsung Galaxy Note 20 5G (`SM-N981U`,
 * `412dp × 915dp` / `w412dp-h915dp-xxhdpi`).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class LocalDiskVideoSnippetClipboardTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var context: Context
    private lateinit var database: AppDatabase
    private lateinit var projectStudioDao: ProjectStudioDao
    private lateinit var sourceTempDir: File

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
        // Simulate Samsung Galaxy Note 20 5G (SM-N981U) 128 GB UFS 3.1 partition (64 GiB free)
        ShadowStatFs.registerStats(context.cacheDir, 33_554_432, 16_777_216, 16_777_216)
        cleanupTrackedDirs()

        sourceTempDir = File(context.filesDir, "test_video_sources").apply {
            deleteRecursively()
            mkdirs()
        }

        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        projectStudioDao = database.projectStudioDao()
        AppSettingsManager.ensureInitialized(context)
    }

    @After
    fun tearDown() {
        runCatching { database.close() }
        cleanupTrackedDirs()
        runCatching { sourceTempDir.deleteRecursively() }
        ShadowStatFs.reset()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    private fun cleanupTrackedDirs() {
        trackedDirNames.forEach { dirName ->
            File(context.cacheDir, dirName).deleteRecursively()
        }
    }

    private fun createSyntheticVideoFile(
        fileName: String,
        sizeBytes: Int,
        seedByte: Byte
    ): File {
        val file = File(sourceTempDir, fileName)
        file.parentFile?.mkdirs()
        val payload = ByteArray(sizeBytes) { idx ->
            ((seedByte.toInt() + (idx * 31)) and 0xFF).toByte()
        }
        file.writeBytes(payload)
        return file
    }

    @Test
    fun `quota guard rejects clips when Studio quota is full or 256 MB physical floor is breached`() = runBlocking {
        // 1. Studio quota check (1 MiB = 1,048,576 bytes; 80% HWM = 838,860 bytes)
        val quota1Mb = LocalStorageQuotaMonitor(context = context, limitMb = 1L)
        val clipboard1Mb = LocalDiskVideoSnippetClipboard(
            context = context,
            projectStudioDao = projectStudioDao,
            quotaMonitor = quota1Mb
        )

        val clip850Kb = createSyntheticVideoFile("note20_clip_850kb.mp4", 850_000, 0x11)
        val firstStage = clipboard1Mb.stageVideoFile(
            sourceFile = clip850Kb,
            endMs = 8_000L
        )
        assertTrue("850 KB clip must fit beneath 1 MiB ceiling", firstStage is StageClipResult.Staged)
        val stagedFirst = firstStage as StageClipResult.Staged
        assertTrue("850 KB / 1 MiB (~81%) must flag 80% High-Water Mark", stagedFirst.isHighWaterMarkReached)
        assertEquals(850_000L, quota1Mb.getVideoClipboardBytes())

        // Attempting to add 250 KB exceeds 1 MiB (850,000 + 250,000 = 1,100,000 > 1,048,576)
        val clip250KbOverflow = createSyntheticVideoFile("note20_clip_overflow.mp4", 250_000, 0x22)
        val quotaRejected = clipboard1Mb.stageVideoFile(
            sourceFile = clip250KbOverflow,
            endMs = 5_000L
        )
        assertTrue("Clip exceeding Studio quota must be rejected", quotaRejected is StageClipResult.QuotaExceeded)
        val rejectedDetails = quotaRejected as StageClipResult.QuotaExceeded
        assertFalse(rejectedDetails.isPhysicalFloorBreached)
        assertEquals(250_000L, rejectedDetails.requestedBytes)
        assertEquals("Only the first staged clip row should exist in Room", 1, clipboard1Mb.getOrderedSnippetsSync().size)
        assertEquals("No overflow bytes may be written to video_snippet_clipboard", 850_000L, quota1Mb.getVideoClipboardBytes())

        // Also verify URI-based import rejects when Studio quota is full
        val uriRejected = clipboard1Mb.stageVideoUri(
            uri = Uri.fromFile(clip250KbOverflow),
            endMs = 5_000L
        )
        assertTrue("URI import must also enforce Studio quota", uriRejected is StageClipResult.QuotaExceeded)

        // 2. Physical 256 MB floor check even when 1536 MB Studio quota has plenty of headroom
        val default1536MbMonitor = LocalStorageQuotaMonitor(
            context = context,
            limitMb = LocalStorageQuotaMonitor.DEFAULT_STORAGE_LIMIT_MB
        )
        val clipboardDefaultQuota = LocalDiskVideoSnippetClipboard(
            context = context,
            projectStudioDao = projectStudioDao,
            quotaMonitor = default1536MbMonitor
        )

        // Simulate 256 MiB + 64 KiB free on device partition (65,552 blocks * 4096 = 268,500,992 bytes)
        ShadowStatFs.registerStats(context.cacheDir, 33_554_432, 65_552, 65_552)
        val clip200Kb = createSyntheticVideoFile("floor_breach_200kb.mp4", 200_000, 0x33)
        val floorRejected = clipboardDefaultQuota.stageVideoFile(
            sourceFile = clip200Kb,
            endMs = 4_000L
        )
        assertTrue(
            "Clip dropping device partition below 256 MB floor must be rejected",
            floorRejected is StageClipResult.QuotaExceeded
        )
        assertTrue((floorRejected as StageClipResult.QuotaExceeded).isPhysicalFloorBreached)
        assertEquals("Still only 1 clip in Room after physical floor rejection", 1, clipboardDefaultQuota.getOrderedSnippetsSync().size)
    }

    @Test
    fun `streaming SHA-256 deduplicates identical multi-chunk clips across files and URIs`() = runBlocking {
        val clipboard = LocalDiskVideoSnippetClipboard(
            context = context,
            projectStudioDao = projectStudioDao,
            quotaMonitor = LocalStorageQuotaMonitor(context, limitMb = 1536L)
        )

        // Create two 28 KB files (> 3 x 8 KB streaming chunks) with identical bytes and one distinct file
        val originalClip = createSyntheticVideoFile("broll_scene_a.mp4", 28_672, 0x4A)
        val duplicateCopy = File(sourceTempDir, "broll_scene_a_renamed_copy.mp4").apply {
            writeBytes(originalClip.readBytes())
        }
        val distinctClip = createSyntheticVideoFile("broll_scene_b.mp4", 28_672, 0x7F)

        val expectedSha = MessageDigest.getInstance("SHA-256")
            .digest(originalClip.readBytes())
            .joinToString("") { "%02x".format(it) }

        val computedSha = clipboard.computeStreamingSha256(originalClip)
        assertEquals(64, computedSha.length)
        assertEquals(expectedSha, computedSha)

        val stage1 = clipboard.stageVideoFile(sourceFile = originalClip, endMs = 6_500L)
        assertTrue(stage1 is StageClipResult.Staged)
        val firstEntity = (stage1 as StageClipResult.Staged).snippet
        assertEquals(expectedSha, firstEntity.sha256Checksum)

        // Duplicate file import with different filename must be caught by SHA-256
        val duplicateFileResult = clipboard.stageVideoFile(sourceFile = duplicateCopy, endMs = 6_500L)
        assertTrue(duplicateFileResult is StageClipResult.DuplicateClip)
        assertEquals(firstEntity.snippetId, (duplicateFileResult as StageClipResult.DuplicateClip).existingSnippet.snippetId)

        // Duplicate content URI stream import (simulate content:// or file:// URI)
        val duplicateUriResult = clipboard.stageVideoUri(uri = Uri.fromFile(duplicateCopy), endMs = 6_500L)
        assertTrue(duplicateUriResult is StageClipResult.DuplicateClip)

        // Distinct payload succeeds and receives selectionOrderIndex = 1
        val stage2 = clipboard.stageVideoFile(sourceFile = distinctClip, endMs = 9_200L)
        assertTrue(stage2 is StageClipResult.Staged)
        val secondEntity = (stage2 as StageClipResult.Staged).snippet
        assertEquals(1, secondEntity.selectionOrderIndex)

        val stored = clipboard.getOrderedSnippetsSync()
        assertEquals(2, stored.size)
        val cachedFiles = clipboard.clipboardDirectory.listFiles()?.filter { it.isFile }.orEmpty()
        assertEquals("Exactly 2 unique files should exist in video_snippet_clipboard", 2, cachedFiles.size)
    }

    @Test
    fun `trim bounds validation, selection toggles, order swaps, and originalStateJson undo restore persist in Room`() = runBlocking {
        val clipboard = LocalDiskVideoSnippetClipboard(
            context = context,
            projectStudioDao = projectStudioDao,
            quotaMonitor = LocalStorageQuotaMonitor(context, limitMb = 1536L)
        )

        val clipA = (clipboard.stageVideoFile(
            sourceFile = createSyntheticVideoFile("clip_alpha.mp4", 16_384, 0x01),
            startMs = 0L,
            endMs = 10_000L
        ) as StageClipResult.Staged).snippet

        val clipB = (clipboard.stageVideoFile(
            sourceFile = createSyntheticVideoFile("clip_beta.mp4", 16_384, 0x02),
            startMs = 0L,
            endMs = 8_000L
        ) as StageClipResult.Staged).snippet

        val clipC = (clipboard.stageVideoFile(
            sourceFile = createSyntheticVideoFile("clip_gamma.mp4", 16_384, 0x03),
            startMs = 0L,
            endMs = 12_000L
        ) as StageClipResult.Staged).snippet

        assertEquals(listOf(clipA.snippetId, clipB.snippetId, clipC.snippetId), clipboard.getOrderedSnippetsSync().map { it.snippetId })
        assertEquals("{}", clipA.originalStateJson)
        assertFalse(LocalDiskVideoSnippetClipboard.hasOriginalStateSnapshot(clipA.originalStateJson))

        // Invalid trim bounds must be rejected without mutating originalStateJson
        assertTrue(clipboard.trimSnippet(clipA.snippetId, -50L, 4_000L) is TrimClipResult.InvalidBounds)
        assertTrue(clipboard.trimSnippet(clipA.snippetId, 5_000L, 5_000L) is TrimClipResult.InvalidBounds)
        assertTrue(clipboard.trimSnippet(clipA.snippetId, 7_000L, 3_000L) is TrimClipResult.InvalidBounds)
        assertEquals("{}", projectStudioDao.getSnippetByIdSync(clipA.snippetId)?.originalStateJson)

        // First valid trim captures originalStateJson (0..10_000, orderIndex = 0)
        val trim1 = clipboard.trimSnippet(clipA.snippetId, 1_200L, 7_200L)
        assertTrue(trim1 is TrimClipResult.Updated)
        val afterTrim1 = (trim1 as TrimClipResult.Updated).snippet
        assertEquals(1_200L, afterTrim1.startMs)
        assertEquals(7_200L, afterTrim1.endMs)
        assertEquals(6_000L, afterTrim1.durationMs)
        assertTrue(LocalDiskVideoSnippetClipboard.hasOriginalStateSnapshot(afterTrim1.originalStateJson))

        // Second valid trim preserves the ORIGINAL baseline (0..10_000, orderIndex = 0)
        val trim2 = clipboard.trimSnippet(clipA.snippetId, 2_500L, 6_000L) as TrimClipResult.Updated
        val parsedBaseline = LocalDiskVideoSnippetClipboard.parseOriginalStateSnapshot(trim2.snippet.originalStateJson)
        assertNotNull(parsedBaseline)
        assertEquals(0L, parsedBaseline?.startMs)
        assertEquals(10_000L, parsedBaseline?.endMs)
        assertEquals(10_000L, parsedBaseline?.durationMs)
        assertEquals(0, parsedBaseline?.selectionOrderIndex)

        // Toggle isSelected and move clipA down twice (0 -> 1 -> 2)
        val toggled = clipboard.toggleSnippetSelection(clipA.snippetId)
        assertTrue(toggled?.isSelected == true)
        assertTrue(clipboard.moveSnippetDown(clipA.snippetId))
        assertTrue(clipboard.moveSnippetDown(clipA.snippetId))

        val reordered = clipboard.getOrderedSnippetsSync()
        assertEquals(
            listOf(clipB.snippetId, clipC.snippetId, clipA.snippetId),
            reordered.map { it.snippetId }
        )
        assertEquals(listOf(0, 1, 2), reordered.map { it.selectionOrderIndex })

        // Non-destructive Undo on clipA restores original bounds (0..10_000) AND original order index (0)
        val restored = clipboard.undoSnippetEdits(clipA.snippetId)
        assertNotNull(restored)
        assertEquals(0L, restored?.startMs)
        assertEquals(10_000L, restored?.endMs)
        assertEquals(10_000L, restored?.durationMs)
        assertEquals(0, restored?.selectionOrderIndex)
        assertEquals("{}", restored?.originalStateJson)
        assertTrue("Selection checkbox state remains preserved across trim/order undo", restored?.isSelected == true)

        val afterUndoOrder = clipboard.getOrderedSnippetsSync()
        assertEquals(
            listOf(clipA.snippetId, clipB.snippetId, clipC.snippetId),
            afterUndoOrder.map { it.snippetId }
        )
        // Untouched peers whose indices shifted back to baseline also clear their snapshots
        assertEquals("{}", afterUndoOrder[1].originalStateJson)
        assertEquals("{}", afterUndoOrder[2].originalStateJson)
        assertNull("Repeated undo when already at original state returns null", clipboard.undoSnippetEdits(clipA.snippetId))
    }

    @Test
    fun `NexusWorkspaceOverlay Clips tab and VideoSnippetClipboardPanel execute trim, reorder, Drive badge, undo, and delete on 412x915dp`() {
        assertEquals(46, BuildConfig.VERSION_CODE)
        assertEquals("46.0", BuildConfig.VERSION_NAME)

        val clipboard = LocalDiskVideoSnippetClipboard(
            context = context,
            projectStudioDao = projectStudioDao,
            quotaMonitor = LocalStorageQuotaMonitor(context, limitMb = 1536L)
        )

        val (firstClip, secondClip) = runBlocking {
            val c1 = (clipboard.stageVideoFile(
                sourceFile = createSyntheticVideoFile("galaxy_intro.mp4", 20_480, 0x51),
                startMs = 0L,
                endMs = 9_000L
            ) as StageClipResult.Staged).snippet
            val c2 = (clipboard.stageVideoFile(
                sourceFile = createSyntheticVideoFile("galaxy_outro.mp4", 12_288, 0x62),
                startMs = 0L,
                endMs = 6_000L
            ) as StageClipResult.Staged).snippet
            c1 to c2
        }

        val app = ApplicationProvider.getApplicationContext<Application>()
        val nexusViewModel = NexusWorkspaceViewModel(app).apply {
            repositoryOverride = NexusWorkspaceRepository(context, database.nexusWorkspaceDao())
            videoClipboardOverride = clipboard
            restoreTabFromSliver()
            setPosture(NexusOverlayPosture.SWIPE_SHEET_FULL)
        }

        val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            activityController.get().setContent {
                GeminiWakeTheme(appTheme = AppTheme.DARK) {
                    NexusWorkspaceOverlay(
                        nexusViewModel = nexusViewModel,
                        speechCoordinator = null
                    )
                }
            }
            composeTestRule.waitForIdle()

            // Navigate to dedicated Clips tab inside Nexus Workspace
            composeTestRule.onNodeWithTag("nexus_tab_clips").assertIsDisplayed().performClick()
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("video_snippet_clipboard_panel").assertIsDisplayed()
            composeTestRule.onNodeWithTag("video_clipboard_quota_card").assertIsDisplayed()
            composeTestRule.onNodeWithTag("video_clipboard_import_button").assertIsDisplayed()

            val id1 = firstClip.snippetId
            val id2 = secondClip.snippetId

            fun awaitUiCondition(predicate: () -> Boolean) {
                composeTestRule.waitUntil(timeoutMillis = 5_000L) {
                    Shadows.shadowOf(Looper.getMainLooper()).idle()
                    predicate()
                }
                composeTestRule.waitForIdle()
            }

            awaitUiCondition {
                composeTestRule.onAllNodesWithText("galaxy_intro.mp4", useUnmergedTree = true)
                    .fetchSemanticsNodes().isNotEmpty()
            }

            // Verify initial snippet row metadata & disabled Undo button when originalStateJson == "{}"
            composeTestRule.onNodeWithTag("video_clipboard_list")
                .performScrollToNode(hasTestTag("video_snippet_row_$id1"))
            composeTestRule.onNodeWithTag("video_snippet_filename_$id1", useUnmergedTree = true)
                .assertTextContains("galaxy_intro.mp4")
            composeTestRule.onNodeWithTag("video_snippet_range_$id1", useUnmergedTree = true)
                .assertTextContains("0 ms – 9000 ms")
            composeTestRule.onNodeWithTag("video_snippet_duration_$id1", useUnmergedTree = true)
                .assertTextContains("Duration: 9.00s (9000 ms)", substring = true)
            composeTestRule.onNodeWithTag("video_snippet_size_$id1", useUnmergedTree = true)
                .assertTextContains("20.0 KB")
            composeTestRule.onNodeWithTag("video_snippet_drive_badge_$id1")
                .assertTextContains("Local Cache", substring = true)
            composeTestRule.onNodeWithTag("video_snippet_undo_$id1").assertIsNotEnabled()

            // Toggle selection checkbox & queue for Drive backup, then mark saved to Drive
            composeTestRule.onNodeWithTag("video_snippet_checkbox_$id1").performScrollTo().performClick()
            awaitUiCondition {
                runBlocking { projectStudioDao.getSnippetByIdSync(id1)?.isSelected == true }
            }

            runBlocking {
                clipboard.queueSnippetForDriveBackup(snippetId = id1, enqueueWorker = false)
            }
            awaitUiCondition {
                composeTestRule.onAllNodesWithText("Drive Queued", substring = true)
                    .fetchSemanticsNodes().isNotEmpty()
            }
            composeTestRule.onNodeWithTag("video_snippet_drive_badge_$id1")
                .assertTextContains("Drive Queued", substring = true)

            runBlocking {
                clipboard.markSnippetSavedToDrive(snippetId = id1, isSavedToDrive = true)
            }
            awaitUiCondition {
                composeTestRule.onAllNodesWithText("Saved to Drive", substring = true)
                    .fetchSemanticsNodes().isNotEmpty()
            }
            composeTestRule.onNodeWithTag("video_snippet_drive_badge_$id1")
                .assertTextContains("Saved to Drive", substring = true)

            // Open inline Trim Range Editor, enter new ms bounds, and Apply Trim
            composeTestRule.onNodeWithTag("video_snippet_trim_toggle_$id1").performScrollTo().performClick()
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("video_snippet_trim_slider_$id1").performScrollTo().assertIsDisplayed()

            composeTestRule.onNodeWithTag("video_snippet_trim_start_input_$id1").performScrollTo().performTextClearance()
            composeTestRule.onNodeWithTag("video_snippet_trim_start_input_$id1").performTextInput("1500")
            composeTestRule.onNodeWithTag("video_snippet_trim_end_input_$id1").performScrollTo().performTextClearance()
            composeTestRule.onNodeWithTag("video_snippet_trim_end_input_$id1").performTextInput("7500")
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("video_snippet_trim_apply_$id1")
                .performScrollTo()
                .assertIsEnabled()
                .performClick()
            awaitUiCondition {
                composeTestRule.onAllNodesWithText("1500 ms – 7500 ms", useUnmergedTree = true)
                    .fetchSemanticsNodes().isNotEmpty()
            }

            composeTestRule.onNodeWithTag("video_clipboard_list")
                .performScrollToNode(hasTestTag("video_snippet_row_$id1"))
            composeTestRule.onNodeWithTag("video_snippet_range_$id1", useUnmergedTree = true)
                .assertTextContains("1500 ms – 7500 ms")
            composeTestRule.onNodeWithTag("video_snippet_duration_$id1", useUnmergedTree = true)
                .assertTextContains("Duration: 6.00s (6000 ms)", substring = true)
            composeTestRule.onNodeWithTag("video_snippet_undo_$id1").performScrollTo().assertIsEnabled()

            // Reorder firstClip down below secondClip
            composeTestRule.onNodeWithTag("video_snippet_move_down_$id1").performScrollTo().performClick()
            awaitUiCondition {
                runBlocking { clipboard.getOrderedSnippetsSync().map { it.snippetId } == listOf(id2, id1) }
            }
            assertEquals(
                listOf(id2, id1),
                runBlocking { clipboard.getOrderedSnippetsSync().map { it.snippetId } }
            )

            // Click Undo on id1 -> restores BOTH original trim bounds (0..9000 ms) AND original order (#1)
            composeTestRule.onNodeWithTag("video_clipboard_list")
                .performScrollToNode(hasTestTag("video_snippet_row_$id1"))
            composeTestRule.onNodeWithTag("video_snippet_undo_$id1").performScrollTo().performClick()
            awaitUiCondition {
                composeTestRule.onAllNodesWithText("0 ms – 9000 ms", useUnmergedTree = true)
                    .fetchSemanticsNodes().isNotEmpty() &&
                    runBlocking { clipboard.getOrderedSnippetsSync().map { it.snippetId } == listOf(id1, id2) }
            }

            composeTestRule.onNodeWithTag("video_clipboard_list")
                .performScrollToNode(hasTestTag("video_snippet_row_$id1"))
            composeTestRule.onNodeWithTag("video_snippet_range_$id1", useUnmergedTree = true)
                .assertTextContains("0 ms – 9000 ms")
            composeTestRule.onNodeWithTag("video_snippet_undo_$id1").performScrollTo().assertIsNotEnabled()
            assertEquals(
                listOf(id1, id2),
                runBlocking { clipboard.getOrderedSnippetsSync().map { it.snippetId } }
            )

            // Delete secondClip and verify DB row + staged cache file cleanup
            val secondStagedFile = File(secondClip.localClipPath)
            assertTrue(secondStagedFile.exists())

            composeTestRule.onNodeWithTag("video_clipboard_list")
                .performScrollToNode(hasTestTag("video_snippet_row_$id2"))
            composeTestRule.onNodeWithTag("video_snippet_delete_$id2").performScrollTo().performClick()
            awaitUiCondition {
                runBlocking { projectStudioDao.getSnippetByIdSync(id2) == null }
            }

            assertNull(runBlocking { projectStudioDao.getSnippetByIdSync(id2) })
            assertFalse("Deleted snippet file must be removed from video_snippet_clipboard", secondStagedFile.exists())
        } finally {
            activityController.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
