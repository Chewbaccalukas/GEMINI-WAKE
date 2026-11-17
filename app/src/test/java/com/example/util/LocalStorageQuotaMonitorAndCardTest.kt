package com.example.util

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.example.ui.components.StorageLimitSettingsCard
import com.example.ui.theme.GeminiWakeTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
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
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowStatFs
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LocalStorageQuotaMonitorAndCardTest {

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
        // Simulate Samsung Galaxy Note 20 5G (SM-N981U) 128 GB UFS 3.1 partition (4096-byte blocks, 64 GiB available)
        ShadowStatFs.registerStats(context.cacheDir, 33_554_432, 16_777_216, 16_777_216)
        cleanupTrackedDirs()
    }

    @After
    fun tearDown() {
        cleanupTrackedDirs()
        ShadowStatFs.reset()
        runBlocking {
            AppSettingsManager.setLocalStudioStorageLimitMb(
                context = context,
                limitMb = AppSettingsManager.DEFAULT_LOCAL_STUDIO_STORAGE_LIMIT_MB
            )
        }
    }

    private fun cleanupTrackedDirs() {
        trackedDirNames.forEach { name ->
            File(context.cacheDir, name).deleteRecursively()
        }
    }

    private fun writeSizedFile(subDirName: String, relativePath: String, sizeBytes: Int, lastModifiedMs: Long? = null): File {
        val target = File(File(context.cacheDir, subDirName), relativePath)
        target.parentFile?.mkdirs()
        target.writeBytes(ByteArray(sizeBytes) { 0x5A })
        if (lastModifiedMs != null) {
            target.setLastModified(lastModifiedMs)
        }
        return target
    }

    @Test
    fun `LocalStorageQuotaMonitor tracks all Studio and 3D cache directories, reports StatFs bytes, and evaluates quota boundaries`() {
        val monitor1Mb = LocalStorageQuotaMonitor(context = context, limitMb = 1L)
        assertEquals(1L * 1024L * 1024L, monitor1Mb.storageLimitBytes)
        assertEquals("Empty or missing directories must report 0 bytes", 0L, monitor1Mb.getUsedStudioCacheBytes())
        assertEquals(16_777_216L * 4096L, monitor1Mb.getAvailableStorageBytes())
        assertFalse(monitor1Mb.isQuotaExceeded())

        // Write files across all 5 core directories agreed on (including nested subdirectories)
        writeSizedFile("studio_camera_clips", "clip_01.mp4", 300_000)
        writeSizedFile("video_snippet_clipboard", "trimmed/snip_01.mp4", 250_000)
        writeSizedFile("studio_photo_buffer", "frame_01.jpg", 150_000)
        writeSizedFile("studio_doc_buffer", "script_draft.docx", 100_000)
        writeSizedFile("3d_adventure_cache", "meshes/terrain_chunk.bin", 200_000)

        val expectedUsed = 300_000L + 250_000L + 150_000L + 100_000L + 200_000L // 1,000,000 bytes (< 1 MiB = 1,048,576)
        assertEquals(expectedUsed, monitor1Mb.getUsedStudioCacheBytes())
        assertFalse("1,000,000 bytes is still below 1 MiB (1,048,576 bytes)", monitor1Mb.isQuotaExceeded())
        assertTrue(monitor1Mb.canAllocateBytes(48_576L))
        assertFalse(monitor1Mb.canAllocateBytes(48_577L))

        // Simulate low physical partition space via StatFs (only 4 blocks = 16,384 bytes free)
        ShadowStatFs.registerStats(context.cacheDir, 33_554_432, 4, 4)
        assertEquals(16_384L, monitor1Mb.getAvailableStorageBytes())
        assertFalse("canAllocateBytes must reject writes exceeding physical StatFs available space", monitor1Mb.canAllocateBytes(20_000L))
        ShadowStatFs.registerStats(context.cacheDir, 33_554_432, 16_777_216, 16_777_216)

        // Add 60,000 bytes to exceed 1 MiB ceiling (1,060,000 >= 1,048,576)
        writeSizedFile("studio_camera_clips", "clip_02.mp4", 60_000)
        assertEquals(1_060_000L, monitor1Mb.getUsedStudioCacheBytes())
        assertTrue("Quota must report exceeded once used >= storageLimitBytes", monitor1Mb.isQuotaExceeded())

        val breakdown = monitor1Mb.getUsageBreakdown()
        assertEquals(360_000L, breakdown.cameraClipsBytes)
        assertEquals(250_000L, breakdown.videoClipboardBytes)
        assertEquals(150_000L, breakdown.photoBufferBytes)
        assertEquals(100_000L, breakdown.docBufferBytes)
        assertEquals(200_000L, breakdown.adventureCacheBytes)
        assertTrue(breakdown.isQuotaExceeded)
    }

    @Test
    fun `pruneOldestTemporaryFilesToFit evicts oldest files first while respecting protectedPaths`() {
        val monitor1Mb = LocalStorageQuotaMonitor(context = context, limitMb = 1L)
        val oldestProtected = writeSizedFile("video_snippet_clipboard", "selected_snip.mp4", 450_000, lastModifiedMs = 1_000L)
        val olderEvictable = writeSizedFile("studio_camera_clips", "old_take.mp4", 450_000, lastModifiedMs = 2_000L)
        val newerKeep = writeSizedFile("3d_adventure_cache", "recent_capture.mp4", 300_000, lastModifiedMs = 3_000L)

        assertTrue(monitor1Mb.isQuotaExceeded()) // 1,200,000 > 1,048,576

        val reclaimed = monitor1Mb.pruneOldestTemporaryFilesToFit(
            additionalBytesNeeded = 0L,
            protectedPaths = setOf(oldestProtected.absolutePath)
        )

        assertEquals(450_000L, reclaimed)
        assertTrue("Protected clipboard snippet must not be deleted", oldestProtected.exists())
        assertFalse("Oldest unprotected temporary file must be pruned", olderEvictable.exists())
        assertTrue("Newer file should remain once usage drops beneath ceiling", newerKeep.exists())
        assertFalse(monitor1Mb.isQuotaExceeded())
    }

    @Test
    fun `AppSettingsManager persists local_studio_storage_limit_mb in DataStore and wires dynamically into LocalStorageQuotaMonitor`() = runBlocking {
        AppSettingsManager.ensureInitialized(context)

        // Default is 1536 MB (1.5 GB)
        val initialLimit = AppSettingsManager.observeLocalStudioStorageLimitMb(context).first()
        assertEquals(1536L, initialLimit)

        // Update via DataStore suspend setter
        AppSettingsManager.setLocalStudioStorageLimitMb(context, 2L)
        assertEquals(2L, AppSettingsManager.localStudioStorageLimitMb.first())
        assertEquals(2L, AppSettingsManager.getLocalStudioStorageLimitMb(context))

        val dynamicMonitor = LocalStorageQuotaMonitor.observeFromDataStore(context).first()
        assertEquals(2L * 1024L * 1024L, dynamicMonitor.storageLimitBytes)
    }

    @Test
    fun `StorageLimitSettingsCard displays current limit, filters non-digits in edit mode, and invokes onLimitChanged on Save`() {
        var observedLimitMb by mutableLongStateOf(1536L)
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()

        try {
            controller.get().setContent {
                GeminiWakeTheme {
                    StorageLimitSettingsCard(
                        currentLimitMb = observedLimitMb,
                        onLimitChanged = { updated -> observedLimitMb = updated }
                    )
                }
            }

            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithText("Local Studio Storage Limit").assertIsDisplayed()
            composeTestRule.onNodeWithText("1536 MB").assertIsDisplayed()

            // Tap Edit -> enter mixed alphanumeric text -> digits only retained -> Save
            composeTestRule.onNodeWithTag("storage_limit_edit_button").performClick()
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("storage_limit_input").performTextClearance()
            composeTestRule.onNodeWithTag("storage_limit_input").performTextInput("20abc48")
            composeTestRule.onNodeWithTag("storage_limit_save_button").performClick()
            composeTestRule.waitForIdle()

            assertEquals(2048L, observedLimitMb)
            composeTestRule.onNodeWithText("2048 MB").assertIsDisplayed()
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
