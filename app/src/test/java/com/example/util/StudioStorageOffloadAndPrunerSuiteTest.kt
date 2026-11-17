package com.example.util

import android.content.ClipboardManager
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.testing.TestListenableWorkerBuilder
import com.example.data.dao.ProjectStudioDao
import com.example.data.db.AppDatabase
import com.example.data.model.ChatSession
import com.example.data.model.MediaAssetQueueEntity
import com.example.data.model.ProjectStudioEntity
import com.example.data.model.VideoClipboardSnippetEntity
import com.example.ui.components.SettingsDiagnosticsTabContent
import com.example.ui.components.SettingsSectionTab
import com.example.ui.components.SettingsTopTabSelector
import com.example.ui.components.StorageLimitSettingsCard
import com.example.ui.components.computeStudioStorageFillFraction
import com.example.ui.components.resolveStudioStorageBarColor
import com.example.ui.theme.GeminiWakeTheme
import com.example.voice.VoiceCommandAction
import com.example.voice.VoiceCommandDispatcher
import com.example.voice.VoiceScreenDestination
import com.example.voice.WakeWordRoutingEngine
import com.example.workspace.GoogleWorkspaceClient
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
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
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowStatFs
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class StudioStorageOffloadAndPrunerSuiteTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var studioDao: ProjectStudioDao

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
        StudioStorageLifecycleLogger.clearLog(context)
        runBlocking {
            AppSettingsManager.setStudioLifecycleLoggingEnabled(context, true)
        }

        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        studioDao = db.projectStudioDao()
        StudioDriveOffloadWorker.testDatabaseOverride = db
        GoogleWorkspaceClient.testOverrideClient = null
    }

    @After
    fun tearDown() {
        StudioDriveOffloadWorker.testDatabaseOverride = null
        GoogleWorkspaceClient.testOverrideClient = null
        db.close()
        cleanupTrackedDirs()
        StudioStorageLifecycleLogger.clearLog(context)
        ShadowStatFs.reset()
        runBlocking {
            AppSettingsManager.setLocalStudioStorageLimitMb(
                context = context,
                limitMb = AppSettingsManager.DEFAULT_LOCAL_STUDIO_STORAGE_LIMIT_MB
            )
            AppSettingsManager.setStudioDriveUploadWifiOnly(
                context = context,
                wifiOnly = AppSettingsManager.DEFAULT_STUDIO_DRIVE_UPLOAD_WIFI_ONLY
            )
            AppSettingsManager.setStudioLifecycleLoggingEnabled(
                context = context,
                enabled = AppSettingsManager.DEFAULT_STUDIO_LIFECYCLE_LOGGING_ENABLED
            )
        }
    }

    private fun cleanupTrackedDirs() {
        trackedDirNames.forEach { name ->
            File(context.cacheDir, name).deleteRecursively()
        }
    }

    private fun writeStudioFile(
        subDirName: String,
        relativePath: String,
        sizeBytes: Int,
        fillByte: Byte = 0x42,
        lastModifiedMs: Long? = null
    ): File {
        val target = File(File(context.cacheDir, subDirName), relativePath)
        target.parentFile?.mkdirs()
        target.writeBytes(ByteArray(sizeBytes) { idx -> (fillByte.toInt() + (idx % 13)).toByte() })
        if (lastModifiedMs != null) {
            target.setLastModified(lastModifiedMs)
        }
        return target
    }

    @Test
    fun `AppSettingsManager persists studio_drive_upload_wifi_only in DataStore with default true`() = runBlocking {
        AppSettingsManager.ensureInitialized(context)

        assertTrue(AppSettingsManager.observeStudioDriveUploadWifiOnly(context).first())
        assertTrue(AppSettingsManager.studioDriveUploadWifiOnly.first())
        assertTrue(AppSettingsManager.isStudioDriveUploadWifiOnly(context))

        AppSettingsManager.setStudioDriveUploadWifiOnly(context, false)
        assertFalse(AppSettingsManager.studioDriveUploadWifiOnly.first())
        assertFalse(AppSettingsManager.observeStudioDriveUploadWifiOnly(context).first())
        assertFalse(AppSettingsManager.isStudioDriveUploadWifiOnly(context))

        AppSettingsManager.setStudioDriveUploadWifiOnly(true)
        assertTrue(AppSettingsManager.studioDriveUploadWifiOnly.first())
    }

    @Test
    fun `LocalStorageQuotaMonitor evaluates 80 percent high-water mark, 50 percent low-water mark, and 256 MB critical partition floor`() {
        val monitor1Mb = LocalStorageQuotaMonitor(context = context, limitMb = 1L)
        // 1 MiB = 1,048,576 bytes -> 50% = 524,288 bytes; 80% = 838,860.8 bytes (>= 838,861 bytes)
        assertTrue(monitor1Mb.isLowWaterMarkReached())
        assertFalse(monitor1Mb.isHighWaterMarkReached())

        // Write exact 524,288 bytes (50.0%)
        val lowFile = writeStudioFile("studio_camera_clips", "half_mark.mp4", 524_288)
        assertTrue("524,288 / 1,048,576 == 50% must satisfy <= 50% low-water mark", monitor1Mb.isLowWaterMarkReached())
        assertFalse(monitor1Mb.isHighWaterMarkReached())

        // Add 1 byte -> 524,289 (> 50%)
        val nudgeFile = writeStudioFile("studio_photo_buffer", "one_byte.bin", 1)
        assertFalse("524,289 / 1,048,576 > 50% must clear low-water mark", monitor1Mb.isLowWaterMarkReached())

        // Bring total to 838,860 bytes (79.9999%) -> still below 80%
        nudgeFile.delete()
        lowFile.delete()
        writeStudioFile("studio_camera_clips", "just_under_80.mp4", 838_860)
        assertFalse(monitor1Mb.isHighWaterMarkReached())

        // Add 1 byte -> 838,861 bytes (>= 80.0%) -> triggers high-water mark
        writeStudioFile("studio_photo_buffer", "push_80.bin", 1)
        assertTrue("838,861 / 1,048,576 >= 80% must trigger high-water mark", monitor1Mb.isHighWaterMarkReached())

        // Verify 256 MB critical physical partition floor in canAllocateBytes()
        cleanupTrackedDirs()
        val generousMonitor = LocalStorageQuotaMonitor(context = context, limitMb = 1536L)
        // Register exactly 260 MiB available on physical partition (260 * 1024 * 1024 / 4096 = 66,560 blocks)
        ShadowStatFs.registerStats(context.cacheDir, 33_554_432, 66_560, 66_560)
        val fourMb = 4L * LocalStorageQuotaMonitor.BYTES_PER_MB
        assertTrue(
            "Allocating 4 MiB when 260 MiB is free leaves exactly 256 MiB floor -> allowed",
            generousMonitor.canAllocateBytes(fourMb)
        )
        assertFalse(
            "Allocating 4 MiB + 1 byte drops physical free space below 256 MiB floor -> rejected",
            generousMonitor.canAllocateBytes(fourMb + 1L)
        )
    }

    @Test
    fun `StorageLimitSettingsCard renders proportional Canvas bar chart, color thresholds, readout, Wi-Fi switch, and Sync & Prune Now`() {
        // Verify threshold color math directly
        assertEquals(Color(0xFF10B981), resolveStudioStorageBarColor(computeStudioStorageFillFraction(790L, 1000L)))
        assertEquals(Color(0xFFF59E0B), resolveStudioStorageBarColor(computeStudioStorageFillFraction(800L, 1000L)))
        assertEquals(Color(0xFFF59E0B), resolveStudioStorageBarColor(computeStudioStorageFillFraction(940L, 1000L)))
        assertEquals(Color(0xFFEF4444), resolveStudioStorageBarColor(computeStudioStorageFillFraction(950L, 1000L)))

        var wifiOnlyState by mutableStateOf(true)
        var syncPruneClicks = 0
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()

        try {
            controller.get().setContent {
                GeminiWakeTheme {
                    StorageLimitSettingsCard(
                        currentLimitMb = 1000L,
                        onLimitChanged = {},
                        usedStudioCacheBytes = 800L * LocalStorageQuotaMonitor.BYTES_PER_MB,
                        storageLimitBytes = 1000L * LocalStorageQuotaMonitor.BYTES_PER_MB,
                        availableStorageBytes = 64L * 1024L * 1024L * 1024L,
                        wifiOnlyOffload = wifiOnlyState,
                        onWifiOnlyOffloadChanged = { wifiOnlyState = it },
                        onSyncAndPruneNow = { syncPruneClicks++ }
                    )
                }
            }

            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("studio_storage_canvas_bar").assertIsDisplayed()
            composeTestRule.onNodeWithText("Used: 800 MB / Total: 1000 MB (80%)").assertIsDisplayed()
            composeTestRule.onNodeWithText("64.00 GB free").assertIsDisplayed()
            composeTestRule.onNodeWithText("Wi-Fi Only Drive Offload").assertIsDisplayed()

            composeTestRule.onNodeWithTag("studio_wifi_only_offload_switch").assertIsOn()
            composeTestRule.onNodeWithTag("studio_wifi_only_offload_switch").performClick()
            composeTestRule.waitForIdle()
            assertFalse(wifiOnlyState)
            composeTestRule.onNodeWithTag("studio_wifi_only_offload_switch").assertIsOff()

            composeTestRule.onNodeWithTag("studio_sync_and_prune_now_button").performClick()
            composeTestRule.waitForIdle()
            assertEquals(1, syncPruneClicks)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun `StudioStoragePruner executes 3-tier non-destructive eviction down to 50 percent low-water mark while protecting raw captures`() = runBlocking {
        val monitor1Mb = LocalStorageQuotaMonitor(context = context, limitMb = 1L)
        // 1 MiB = 1,048,576 bytes; 50% low-water mark = 524,288 bytes
        studioDao.upsertProjectStudio(
            ProjectStudioEntity(
                projectId = "proj_prune",
                boundDriveFolderId = "folder_prune_1"
            )
        )

        // Tier 1: Unselected scratch snippet (250 KB) + Selected snippet (150 KB)
        val unselectedFile = writeStudioFile("video_snippet_clipboard", "scratch_unselected.mp4", 250_000, fillByte = 0x11, lastModifiedMs = 1_000L)
        val selectedFile = writeStudioFile("video_snippet_clipboard", "timeline_selected.mp4", 150_000, fillByte = 0x22, lastModifiedMs = 1_500L)
        studioDao.upsertVideoSnippet(
            VideoClipboardSnippetEntity(
                snippetId = "snip_unselected",
                projectId = "proj_prune",
                sourceVideoId = "src_1",
                localClipPath = unselectedFile.absolutePath,
                startMs = 0L,
                endMs = 3_000L,
                sha256Checksum = StudioAssetFileResolver.computeSha256Hex(unselectedFile),
                isSelected = false,
                createdAt = 1_000L
            )
        )
        studioDao.upsertVideoSnippet(
            VideoClipboardSnippetEntity(
                snippetId = "snip_selected",
                projectId = "proj_prune",
                sourceVideoId = "src_1",
                localClipPath = selectedFile.absolutePath,
                startMs = 3_000L,
                endMs = 6_000L,
                sha256Checksum = StudioAssetFileResolver.computeSha256Hex(selectedFile),
                isSelected = true,
                selectionOrderIndex = 0,
                createdAt = 1_500L
            )
        )

        // Tier 2:
        //  - unsyncedMp4 (100 KB, remoteDriveFileId = null -> MUST NOT BE DELETED even though oldest!)
        //  - syncedPrefixMp4 (250 KB, matched by assetId prefix, remoteDriveFileId != null -> DELETED)
        //  - syncedShaMp4 (200 KB, custom filename matched by SHA-256 fallback, remoteDriveFileId != null -> DELETED)
        val unsyncedMp4 = writeStudioFile("studio_rendered_videos", "asset_unsynced_export.mp4", 100_000, fillByte = 0x31, lastModifiedMs = 500L)
        val syncedPrefixMp4 = writeStudioFile("studio_rendered_videos", "asset_synced_prefix_final.mp4", 250_000, fillByte = 0x41, lastModifiedMs = 2_000L)
        val syncedShaMp4 = writeStudioFile("studio_rendered_videos", "renamed_master_cut.mp4", 200_000, fillByte = 0x51, lastModifiedMs = 3_000L)

        studioDao.upsertMediaAssets(
            listOf(
                MediaAssetQueueEntity(
                    assetId = "asset_unsynced",
                    projectId = "proj_prune",
                    partIndex = 0,
                    priority = 10,
                    remoteDriveFileId = null,
                    localFileDeleted = false,
                    sha256Checksum = StudioAssetFileResolver.computeSha256Hex(unsyncedMp4),
                    mimeCategory = "video/mp4",
                    byteSize = unsyncedMp4.length()
                ),
                MediaAssetQueueEntity(
                    assetId = "asset_synced_prefix",
                    projectId = "proj_prune",
                    partIndex = 0,
                    priority = 5,
                    remoteDriveFileId = "drive_id_prefix_1",
                    localFileDeleted = false,
                    sha256Checksum = "different_or_unused_sha",
                    mimeCategory = "video/mp4",
                    byteSize = syncedPrefixMp4.length()
                ),
                MediaAssetQueueEntity(
                    assetId = "asset_synced_sha",
                    projectId = "proj_prune",
                    partIndex = 0,
                    priority = 5,
                    remoteDriveFileId = "drive_id_sha_2",
                    localFileDeleted = false,
                    sha256Checksum = StudioAssetFileResolver.computeSha256Hex(syncedShaMp4),
                    mimeCategory = "video/mp4",
                    byteSize = syncedShaMp4.length()
                )
            )
        )

        // Tier 3: Raw camera clips & 3D captures (180 KB total -> STRICTLY PROTECTED)
        val rawCameraClip = writeStudioFile("studio_camera_clips", "raw_camera_take.mp4", 100_000, fillByte = 0x61, lastModifiedMs = 100L)
        val raw3dCapture = writeStudioFile("studio_3d_captures", "scan_mesh_capture.bin", 80_000, fillByte = 0x71, lastModifiedMs = 200L)

        // Initial total = 250k + 150k + 100k + 250k + 200k + 100k + 80k = 1,130,000 bytes (> 80% of 1 MiB)
        assertEquals(1_130_000L, monitor1Mb.getUsedStudioCacheBytes())
        assertTrue(monitor1Mb.isHighWaterMarkReached())

        val pruner = StudioStoragePruner(
            context = context,
            projectStudioDao = studioDao,
            quotaMonitor = monitor1Mb
        )
        val report = pruner.prune()

        // Tier 1 deleted unselectedFile (250k -> 880k), Tier 2 deleted syncedPrefixMp4 (250k -> 630k) + syncedShaMp4 (200k -> 430k <= 524,288!)
        assertTrue(report.lowWaterMarkReached)
        assertEquals(700_000L, report.bytesReclaimed)
        assertEquals(430_000L, monitor1Mb.getUsedStudioCacheBytes())
        assertTrue(monitor1Mb.isLowWaterMarkReached())

        // Tier 1 invariants
        assertFalse("Unselected snippet file must be deleted", unselectedFile.exists())
        assertNull("Unselected snippet DB row must be removed", studioDao.getSnippetByIdSync("snip_unselected"))
        assertTrue("Selected snippet file must be preserved", selectedFile.exists())
        assertNotNull("Selected snippet DB row must be preserved", studioDao.getSnippetByIdSync("snip_selected"))

        // Tier 2 invariants
        assertTrue("Unsynced rendered MP4 (remoteDriveFileId == null) must NEVER be deleted", unsyncedMp4.exists())
        assertFalse(studioDao.getAssetByIdSync("asset_unsynced")!!.localFileDeleted)
        assertFalse("Synced prefix-matched MP4 must be deleted", syncedPrefixMp4.exists())
        assertTrue(studioDao.getAssetByIdSync("asset_synced_prefix")!!.localFileDeleted)
        assertFalse("Synced SHA-256-matched MP4 must be deleted", syncedShaMp4.exists())
        assertTrue(studioDao.getAssetByIdSync("asset_synced_sha")!!.localFileDeleted)

        // Tier 3 invariants
        assertTrue("Tier 3 studio_camera_clips must be strictly protected", rawCameraClip.exists())
        assertTrue("Tier 3 studio_3d_captures must be strictly protected", raw3dCapture.exists())

        // Even if Tier 3 alone exceeds 80%, StudioStoragePruner must NEVER touch Tier 3 files
        val bigRawClip = writeStudioFile("studio_camera_clips", "large_4k_take.mp4", 600_000, fillByte = 0x7A)
        assertTrue(monitor1Mb.isHighWaterMarkReached())
        val secondReport = pruner.prune()
        assertEquals(0L, secondReport.bytesReclaimed)
        assertTrue(bigRawClip.exists())
        assertTrue(rawCameraClip.exists())
        assertTrue(raw3dCapture.exists())
    }

    @Test
    fun `StudioDriveOffloadWorker enforces Wi-Fi and battery constraints, uploads PART_001 first by priority DESC partIndex ASC, binds folder, and prunes`() = runBlocking {
        // 1. Verify WorkManager Constraints builder
        val wifiConstraints = StudioDriveOffloadWorker.buildConstraints(wifiOnly = true)
        assertEquals(NetworkType.UNMETERED, wifiConstraints.requiredNetworkType)
        assertTrue(wifiConstraints.requiresBatteryNotLow())

        val cellularConstraints = StudioDriveOffloadWorker.buildConstraints(wifiOnly = false)
        assertEquals(NetworkType.CONNECTED, cellularConstraints.requiredNetworkType)
        assertTrue(cellularConstraints.requiresBatteryNotLow())

        // 2. Configure 1 MiB ceiling so initial 900 KB rendered chunks exceed 80% high-water mark
        AppSettingsManager.setLocalStudioStorageLimitMb(context, 1L)

        studioDao.upsertProjectStudio(
            ProjectStudioEntity(
                projectId = "proj_offload",
                boundDriveFolderId = "drive_folder_note20_studio"
            )
        )

        // Create 3 rendered chunk files totaling 900,000 bytes (> 838,861 high-water mark)
        val highPart2File = writeStudioFile("studio_rendered_videos", "chunk_high_p2_PART_002.mp4", 300_000, fillByte = 0x12, lastModifiedMs = 2_000L)
        val highPart1File = writeStudioFile("studio_rendered_videos", "chunk_high_p1_PART_001.mp4", 300_000, fillByte = 0x11, lastModifiedMs = 1_000L)
        val lowPart1ShaFile = writeStudioFile("studio_rendered_videos", "custom_export_timeline.mp4", 300_000, fillByte = 0x33, lastModifiedMs = 3_000L)

        // Insert out-of-order to verify SQL `priority DESC, partIndex ASC` ordering
        studioDao.upsertMediaAssets(
            listOf(
                MediaAssetQueueEntity(
                    assetId = "chunk_high_p2",
                    projectId = "proj_offload",
                    partIndex = 2,
                    priority = 100,
                    isPartialFile = true,
                    remoteDriveFileId = null,
                    localFileDeleted = false,
                    sha256Checksum = StudioAssetFileResolver.computeSha256Hex(highPart2File),
                    mimeCategory = "video/mp4",
                    byteSize = highPart2File.length()
                ),
                MediaAssetQueueEntity(
                    assetId = "low_priority_sha_only",
                    projectId = "proj_offload",
                    partIndex = 1,
                    priority = 10,
                    isPartialFile = true,
                    remoteDriveFileId = null,
                    localFileDeleted = false,
                    sha256Checksum = StudioAssetFileResolver.computeSha256Hex(lowPart1ShaFile),
                    mimeCategory = "video/mp4",
                    byteSize = lowPart1ShaFile.length()
                ),
                MediaAssetQueueEntity(
                    assetId = "chunk_high_p1",
                    projectId = "proj_offload",
                    partIndex = 1,
                    priority = 100,
                    isPartialFile = true,
                    remoteDriveFileId = null,
                    localFileDeleted = false,
                    sha256Checksum = StudioAssetFileResolver.computeSha256Hex(highPart1File),
                    mimeCategory = "video/mp4",
                    byteSize = highPart1File.length()
                )
            )
        )

        data class RecordedUpload(
            val uploadedFileName: String,
            val sourcePath: String,
            val boundFolderId: String?,
            val mimeType: String
        )

        val recordedUploads = mutableListOf<RecordedUpload>()
        GoogleWorkspaceClient.testOverrideClient = object : GoogleWorkspaceClient({ "fake_oauth_token" }) {
            override suspend fun uploadStudioFileStreamToDrive(
                localFile: File,
                fileName: String,
                mimeType: String,
                boundDriveFolderId: String?,
                existingDriveFileId: String?,
                context: Context?
            ): JSONObject {
                assertTrue("Worker must stream an existing local file", localFile.exists())
                recordedUploads.add(
                    RecordedUpload(
                        uploadedFileName = fileName,
                        sourcePath = localFile.name,
                        boundFolderId = boundDriveFolderId,
                        mimeType = mimeType
                    )
                )
                return JSONObject()
                    .put("status", "ok")
                    .put("driveFileId", "drv_${recordedUploads.size}_${fileName}")
                    .put("name", fileName)
            }
        }

        val worker = TestListenableWorkerBuilder<StudioDriveOffloadWorker>(context).build()
        val result = worker.doWork()

        assertTrue("Worker should succeed", result is ListenableWorker.Result.Success)
        assertEquals(3, recordedUploads.size)

        // Verify strict `priority DESC, partIndex ASC` upload order (PART_001 before PART_002, then lower priority)
        assertEquals("chunk_high_p1_PART_001.mp4", recordedUploads[0].uploadedFileName)
        assertEquals("chunk_high_p2_PART_002.mp4", recordedUploads[1].uploadedFileName)
        assertEquals("custom_export_timeline_PART_001.mp4", recordedUploads[2].uploadedFileName)

        // Verify project Drive folder binding on all 3 uploads
        recordedUploads.forEach { upload ->
            assertEquals("drive_folder_note20_studio", upload.boundFolderId)
            assertEquals("video/mp4", upload.mimeType)
        }

        // Verify remoteDriveFileId persisted in Room
        val updatedP1 = studioDao.getAssetByIdSync("chunk_high_p1")!!
        val updatedP2 = studioDao.getAssetByIdSync("chunk_high_p2")!!
        val updatedLow = studioDao.getAssetByIdSync("low_priority_sha_only")!!
        assertEquals("drv_1_chunk_high_p1_PART_001.mp4", updatedP1.remoteDriveFileId)
        assertEquals("drv_2_chunk_high_p2_PART_002.mp4", updatedP2.remoteDriveFileId)
        assertEquals("drv_3_custom_export_timeline_PART_001.mp4", updatedLow.remoteDriveFileId)

        // Verify StudioStoragePruner ran automatically and reclaimed 2 of the 3 synced 300 KB files
        // (900 KB -> 600 KB -> 300 KB <= 524,288 bytes low-water mark; 3rd file preserved once <= 50%!)
        val monitorAfter = LocalStorageQuotaMonitor(context = context, limitMb = 1L)
        assertEquals(300_000L, monitorAfter.getUsedStudioCacheBytes())
        assertTrue(monitorAfter.isLowWaterMarkReached())
        assertTrue(updatedP1.localFileDeleted)
        assertTrue(updatedP2.localFileDeleted)
        assertFalse("Pruning halts immediately once <= 50% low-water mark is reached", updatedLow.localFileDeleted)
        assertTrue(lowPart1ShaFile.exists())

        // Verify StudioStorageLifecycleLogger captured AUTO_UPLOAD + PRUNE + AUTO_UPLOAD_CYCLE entries
        val lifecycleLog = StudioStorageLifecycleLogger.readLogText(context)
        assertTrue(lifecycleLog.contains("[AUTO_UPLOAD]"))
        assertTrue(lifecycleLog.contains("assetId=chunk_high_p1"))
        assertTrue(lifecycleLog.contains("part=PART_001"))
        assertTrue(lifecycleLog.contains("[PRUNE] trigger=AUTO_OFFLOAD_WORKER"))
        assertTrue(lifecycleLog.contains("[AUTO_UPLOAD_CYCLE]"))
    }

    @Test
    fun `StorageLimitSettingsCard displays 5-directory space breakdown with exact MB and share plus View Log Copy and Clear dialog`() {
        val mb = LocalStorageQuotaMonitor.BYTES_PER_MB
        val breakdown = StudioStorageBreakdown(
            cameraClipsBytes = 200L * mb,       // 40%
            videoClipboardBytes = 125L * mb,    // 25%
            photoBufferBytes = 75L * mb,        // 15%
            docBufferBytes = 50L * mb,          // 10%
            adventureCacheBytes = 50L * mb,     // 10%
            renderedVideosBytes = 0L,
            usedStudioCacheBytes = 500L * mb,
            limitMb = 1000L,
            storageLimitBytes = 1000L * mb,
            availableStorageBytes = 64L * 1024L * mb,
            isQuotaExceeded = false
        )

        // Seed daily pruning & auto-upload lifecycle log entries across two dates
        val day1EpochMs = 1_763_000_000_000L
        val day2EpochMs = day1EpochMs + 86_400_000L
        StudioStorageLifecycleLogger.logPruningEvent(
            context = context,
            report = StudioPruneReport(
                initialUsedBytes = 900L * mb,
                finalUsedBytes = 450L * mb,
                bytesReclaimed = 450L * mb,
                tier1FilesDeleted = 2,
                tier1RowsRemoved = 2,
                tier2FilesDeleted = 1,
                tier2AssetsMarkedDeleted = 1,
                lowWaterMarkReached = true
            ),
            triggerSource = "DAILY_SCHEDULE",
            nowMs = day1EpochMs
        )
        StudioStorageLifecycleLogger.logAutoUploadStatus(
            context = context,
            wifiOnly = true,
            status = "SUCCESS",
            assetId = "clip_galaxy_note20",
            partIndex = 1,
            isPartialFile = true,
            boundDriveFolderId = "folder_note20",
            remoteDriveFileId = "drv_xyz_001",
            nowMs = day2EpochMs
        )

        val logBeforeDialog = StudioStorageLifecycleLogger.readLogText(context)
        assertEquals("Log file must reside inside context.filesDir/logs", File(File(context.filesDir, "logs"), "studio_storage_lifecycle.log"), StudioStorageLifecycleLogger.getLogFile(context))
        assertEquals(2, StudioStorageLifecycleLogger.getRecordedEventCount(context))
        assertTrue(logBeforeDialog.lines().count { it.trim().startsWith("===") } >= 2)

        var diagnosticsOpened = 0
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
                GeminiWakeTheme {
                    StorageLimitSettingsCard(
                        currentLimitMb = 1000L,
                        onLimitChanged = {},
                        usageBreakdown = breakdown,
                        onOpenDiagnosticsTab = { diagnosticsOpened++ }
                    )
                }
            }

            composeTestRule.waitForIdle()

            // Verify 5-directory breakdown bar and exact MB + share rows
            composeTestRule.onNodeWithTag("studio_five_dir_breakdown_section").assertIsDisplayed()
            composeTestRule.onNodeWithTag("studio_five_dir_segmented_bar").assertIsDisplayed()
            composeTestRule.onNodeWithTag("studio_dir_value_camera", useUnmergedTree = true).assertTextContains("200.0 MB (40%)")
            composeTestRule.onNodeWithTag("studio_dir_value_clipboard", useUnmergedTree = true).assertTextContains("125.0 MB (25%)")
            composeTestRule.onNodeWithTag("studio_dir_value_photo", useUnmergedTree = true).assertTextContains("75.0 MB (15%)")
            composeTestRule.onNodeWithTag("studio_dir_value_doc", useUnmergedTree = true).assertTextContains("50.0 MB (10%)")
            composeTestRule.onNodeWithTag("studio_dir_value_adventure", useUnmergedTree = true).assertTextContains("50.0 MB (10%)")

            // Verify Diagnostics shortcut button
            composeTestRule.onNodeWithTag("studio_open_diagnostics_tab_button").performClick()
            composeTestRule.waitForIdle()
            assertEquals(1, diagnosticsOpened)

            // Open View Log dialog, verify Copy to Clipboard and Clear actions
            composeTestRule.onNodeWithTag("studio_view_storage_log_button").performClick()
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("studio_storage_log_dialog").assertIsDisplayed()
            composeTestRule.onNodeWithTag("studio_storage_log_content_text", useUnmergedTree = true)
                .assertTextContains("clip_galaxy_note20", substring = true)

            composeTestRule.onNodeWithTag("studio_storage_log_copy_button").performClick()
            composeTestRule.waitForIdle()
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val copiedText = clipboard.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
            assertTrue(copiedText.contains("clip_galaxy_note20"))
            assertTrue(copiedText.contains("DAILY_SCHEDULE"))

            composeTestRule.onNodeWithTag("studio_storage_log_clear_button").performClick()
            composeTestRule.waitForIdle()
            assertEquals("", StudioStorageLifecycleLogger.readLogText(context))
            composeTestRule.onNodeWithTag("studio_storage_log_content_text", useUnmergedTree = true)
                .assertTextContains("No pruning or auto-upload lifecycle events recorded yet.", substring = true)

            composeTestRule.onNodeWithTag("studio_storage_log_close_button").performClick()
            composeTestRule.waitForIdle()
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun `StudioStorageLifecycleLogger enforces rolling byte cap and respects studio_lifecycle_logging_enabled setting`() = runBlocking {
        // 1. Verify rolling cap preserves newest lines without exceeding maxBytes
        for (idx in 1..25) {
            StudioStorageLifecycleLogger.logAutoUploadStatus(
                context = context,
                wifiOnly = true,
                status = "SUCCESS",
                assetId = "rolling_asset_$idx",
                partIndex = idx,
                isPartialFile = true,
                boundDriveFolderId = "folder_cap_test",
                remoteDriveFileId = "drv_cap_$idx",
                maxBytesOverride = 1024L
            )
        }
        assertTrue(StudioStorageLifecycleLogger.getLogSizeBytes(context) <= 1024L)
        val cappedText = StudioStorageLifecycleLogger.readLogText(context)
        assertTrue("Newest entry must be retained after rolling trim", cappedText.contains("rolling_asset_25"))
        assertFalse("Oldest entry must be evicted by rolling trim", cappedText.contains("rolling_asset_1 "))

        // 2. Verify disabling studio_lifecycle_logging_enabled suppresses new entries
        StudioStorageLifecycleLogger.clearLog(context)
        AppSettingsManager.setStudioLifecycleLoggingEnabled(context, false)
        assertFalse(AppSettingsManager.isStudioLifecycleLoggingEnabled(context))
        val loggedWhenDisabled = StudioStorageLifecycleLogger.logAutoUploadStatus(
            context = context,
            wifiOnly = false,
            status = "SUCCESS",
            assetId = "should_not_record"
        )
        assertFalse(loggedWhenDisabled)
        assertEquals("", StudioStorageLifecycleLogger.readLogText(context))
    }

    @Test
    fun `Settings Diagnostics tab consolidates log settings and exports and voice routing resolves settings diagnostics`() {
        // 1. Verify VoiceCommandDispatcher & WakeWordRoutingEngine routing updates
        val parsedSettingsDiag = VoiceCommandDispatcher.parseScreenDestination("open settings diagnostics")
        assertEquals(VoiceScreenDestination.SETTINGS_DIAGNOSTICS, parsedSettingsDiag)
        assertEquals("settings/diagnostics", parsedSettingsDiag?.route)

        val parsedStorageLogs = VoiceCommandDispatcher.parseScreenDestination("storage logs")
        assertEquals(VoiceScreenDestination.SETTINGS_DIAGNOSTICS, parsedStorageLogs)

        val parsedTraceLogs = VoiceCommandDispatcher.parseScreenDestination("open diagnostic log")
        assertEquals(VoiceScreenDestination.DIAGNOSTICS, parsedTraceLogs)
        assertEquals("diagnostics", parsedTraceLogs?.route)

        val dummyChats = listOf(
            ChatSession(id = 1L, title = "Storage Logs Planning", wakeWord = "Hey Plan")
        )
        assertNull(
            "System phrase 'open storage logs' must route to Settings Diagnostics rather than matching a chat title",
            WakeWordRoutingEngine.parseSpokenChatSwitchOrOpenCommand(
                rawTranscript = "Hey Gemini open storage logs",
                chats = dummyChats
            )
        )

        // 2. Verify 3-tab SettingsTopTabSelector + SettingsDiagnosticsTabContent UI actions
        var activeTab by mutableStateOf(SettingsSectionTab.GENERAL_SETTINGS)
        var openedMutexTraceCount = 0
        var savedJsonCount = 0
        var openedVoiceHistoryExportCount = 0

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
                GeminiWakeTheme {
                    Column {
                        SettingsTopTabSelector(
                            selectedTab = activeTab,
                            voiceHistoryCount = 3,
                            onSelectTab = { activeTab = it }
                        )
                        if (activeTab == SettingsSectionTab.DIAGNOSTICS) {
                            SettingsDiagnosticsTabContent(
                                onOpenDiagnosticLog = { openedMutexTraceCount++ },
                                onSaveBackupToDevice = { format ->
                                    if (format == BackupExportFormat.JSON) savedJsonCount++
                                },
                                onOpenVoiceHistoryTab = { openedVoiceHistoryExportCount++ }
                            )
                        }
                    }
                }
            }

            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("settings_tab_diagnostics").assertIsDisplayed()
            composeTestRule.onNodeWithTag("settings_tab_diagnostics").performClick()
            composeTestRule.waitForIdle()
            assertEquals(SettingsSectionTab.DIAGNOSTICS, activeTab)

            // Verify Studio Storage Lifecycle Log card in Diagnostics
            composeTestRule.onNodeWithTag("settings_diagnostics_storage_log_card").assertIsDisplayed()
            composeTestRule.onNodeWithTag("settings_studio_lifecycle_logging_switch").assertIsOn()
            composeTestRule.onNodeWithTag("diagnostics_export_storage_log_button").assertIsDisplayed()
            composeTestRule.onNodeWithTag("diagnostics_share_storage_log_button").assertIsDisplayed()

            // Scroll to Session & SpeechRecognizer Diagnostics card and verify trace log link
            composeTestRule.onNodeWithTag("settings_diagnostics_tab_content")
                .performScrollToNode(hasTestTag("settings_open_diagnostic_log_card_button"))
            composeTestRule.onNodeWithTag("settings_open_diagnostic_log_card_button").performClick()
            composeTestRule.waitForIdle()
            assertEquals(1, openedMutexTraceCount)

            // Scroll to Backup & Audit Log Exports card and verify JSON export + Voice History route
            composeTestRule.onNodeWithTag("settings_diagnostics_tab_content")
                .performScrollToNode(hasTestTag("settings_save_json_backup_button"))
            composeTestRule.onNodeWithTag("settings_save_json_backup_button").performClick()
            composeTestRule.waitForIdle()
            assertEquals(1, savedJsonCount)

            composeTestRule.onNodeWithTag("settings_diagnostics_tab_content")
                .performScrollToNode(hasTestTag("diagnostics_open_voice_history_export_button"))
            composeTestRule.onNodeWithTag("diagnostics_open_voice_history_export_button").performClick()
            composeTestRule.waitForIdle()
            assertEquals(1, openedVoiceHistoryExportCount)
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
