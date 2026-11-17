package com.example.game.world3d

import android.content.Context
import android.graphics.Bitmap
import androidx.activity.compose.setContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.fragment.app.FragmentActivity
import androidx.test.core.app.ApplicationProvider
import com.example.ai.ActiveKeyType
import com.example.ai.ApiKeyManager
import com.example.ai.GeminiRepository
import com.example.data.db.AppDatabase
import com.example.game.AdventureDrawerTab
import com.example.game.AdventureEngine
import com.example.game.AdventureInlineEvent
import com.example.nexus.data.NexusSeedData
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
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
import org.robolectric.annotation.Config

/**
 * Verification suite for the Infinite Adventure 3D Viewport, Procedural World-Builder,
 * Duplex Video Texture Bridge (`AdventureVideoStreamBridge`), and Co-Op `AdventureMultiplayerCache`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Adventure3DEngineSuiteTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var context: Context
    private lateinit var inMemoryDb: AppDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        inMemoryDb = AppDatabase.buildInMemory(context, allowMainThreadQueries = true)
    }

    @After
    fun tearDown() {
        inMemoryDb.close()
        AppDatabase.clearInstanceForTesting()
    }

    @Test
    fun simplexTerrain_sceneMesh_catmullRomSpline_andSPenRaycast_areDeterministicAndBounded() {
        val config = SimplexTerrainConfig(
            seed = 981520L,
            biomeName = "Obsidian Rift",
            octaves = 4,
            elevationScale = 5.5f,
            waterLevel = -1.0f
        )

        val h1 = SimplexTerrainAndSplineEngine.sampleHeight(4.2f, -6.8f, config)
        val h2 = SimplexTerrainAndSplineEngine.sampleHeight(4.2f, -6.8f, config)
        assertEquals("Simplex heightmap must be 100% deterministic for identical seed & coords", h1, h2, 0.0001f)
        assertTrue("Terrain height must respect waterLevel floor", h1 >= config.waterLevel)

        // Build scene mesh with 1 bridge + 1 unclaimed loot beacon
        val bridge = PlacedWorldObject(
            objectId = "bridge_1",
            archetype = "BRIDGE",
            label = "Obsidian Span",
            x = 0f,
            y = 1f,
            z = -3f
        )
        val beacon = World3DLootBeacon(
            beaconId = "beacon_77",
            seed = 77L,
            item = AdventureEngine.generateProceduralLoot(77L),
            x = 1.2f,
            y = 1.0f,
            z = -2.0f
        )
        val mesh = SimplexTerrainAndSplineEngine.buildSceneMesh(
            config = config,
            placedObjects = listOf(bridge),
            lootBeacons = listOf(beacon),
            gridCells = 16
        )
        assertTrue(mesh.vertexCount > 16 * 16 * 6)
        assertEquals(mesh.vertexCount * ProceduralMeshBuffer.FLOATS_PER_VERTEX, mesh.vertices.size)

        // Catmull-Rom camera spline interpolation across 3 AI waypoints
        val keyframes = listOf(
            CameraSplineKeyframe(0f, 0f, 8f, 14f, 0f, 1f, 0f, 64f),
            CameraSplineKeyframe(0.5f, 3f, 5f, 7f, 0f, 1.5f, -2f, 62f),
            CameraSplineKeyframe(1f, 0f, 3f, 2f, 0f, 1.4f, -5f, 60f)
        )
        val midKf = SimplexTerrainAndSplineEngine.interpolateCameraSpline(keyframes, 0.5f)
        assertEquals(3f, midKf.posX, 0.01f)
        assertEquals(62f, midKf.fovDeg, 0.01f)

        // Camera modes (1st POV, 3rd Follow, Orbit Builder) + S-Pen raycast + loot hit-test
        val state3rd = AdventureWorld3DState(
            cameraMode = AdventureCameraMode.THIRD_PERSON_FOLLOW,
            terrainConfig = config,
            lootBeacons = listOf(beacon),
            activeSplinePath = emptyList()
        )
        val pose = SimplexTerrainAndSplineEngine.computeCameraPose(state3rd, 1080, 2400)
        val hit = SimplexTerrainAndSplineEngine.raycastTerrain(0.5f, 0.5f, pose, config)
        assertEquals(3, hit.size)
        val hitBeacon = SimplexTerrainAndSplineEngine.findHitLootBeacon(
            floatArrayOf(beacon.x + 0.3f, beacon.y, beacon.z - 0.2f),
            listOf(beacon)
        )
        assertNotNull(hitBeacon)
        assertEquals("beacon_77", hitBeacon?.beaconId)

        // OES shader cross-fade stepper
        val renderer = AdventureGlRenderer()
        val stepped = renderer.stepCrossFadeAlpha(0f, targetSlot = 1, dtSec = 0.25f)
        assertTrue(stepped > 0f && stepped <= 1f)
    }

    @Test
    fun adventureWorldBuilderTool_andInlineSplineAndWorldDeltaMarkers_generateConsistentWorlds(): Unit = runBlocking {
        assertTrue(AdventureDrawerTab.entries.contains(AdventureDrawerTab.WORLD_3D))
        assertEquals("adventure_world_builder", AdventureWorldBuilderTool.TOOL_NAME)
        assertNotNull(AdventureWorldBuilderTool.declaration)

        // Seed starter lore into Nexus DAO and invoke adventure_world_builder
        NexusSeedData.seedSqlIdempotently(inMemoryDb.openHelper.writableDatabase)
        val generated = AdventureWorldBuilderTool.generateWorldFromLoreAndAction(
            biomeTheme = "sunken_archive",
            playerAction = "build bridge across sunken rift",
            loreText = "The Sunken Archive of Vaelor holds crystal conduits.",
            explicitSeed = 424242L
        )
        assertEquals("Sunken Archive", generated.terrainConfig.biomeName)
        assertEquals("BRIDGE", generated.placedObjects.first().archetype)
        assertEquals(2, generated.lootBeacons.size)
        assertEquals(3, generated.cameraSpline.size)

        // Verify GeminiRepository routes adventure_world_builder
        val toolJson = GeminiRepository.getInstance().executeWorkspaceFunctionCall(
            functionName = AdventureWorldBuilderTool.TOOL_NAME,
            args = mapOf(
                "biome_theme" to "obsidian_cavern",
                "player_action" to "excavate ancient ruin",
                "seed_hint" to "888111"
            ),
            context = context
        )
        assertEquals("ok", toolJson.getString("status"))
        assertEquals("Obsidian Rift", toolJson.getString("biomeName"))

        // Verify inline [CAMERA_SPLINE: ...] and [WORLD_DELTA: ...] marker parsing
        val rawAiTurn = """
            As you cross the threshold, molten crystal bridges rise from the abyss!
            [CAMERA_SPLINE: {"prompt":"Obsidian Rift Sanctuary","keyframes":[{"t":0.0,"posX":0.0,"posY":8.0,"posZ":14.0,"lookX":0.0,"lookY":1.5,"lookZ":0.0},{"t":1.0,"posX":1.5,"posY":3.5,"posZ":5.0,"lookX":0.0,"lookY":1.5,"lookZ":-3.0}]}]
            [WORLD_DELTA: {"deltaType":"BIOME_SHIFT","seed":902104,"summary":"Molten Crystal Span"}]
        """.trimIndent()
        val parsed = AdventureEngine.parseInlineMarkers(rawAiTurn)
        assertFalse(parsed.cleanedText.contains("[CAMERA_SPLINE"))
        assertFalse(parsed.cleanedText.contains("[WORLD_DELTA"))
        assertEquals(2, parsed.events.size)
        assertTrue(parsed.events[0] is AdventureInlineEvent.CameraSplineTransition)
        assertTrue(parsed.events[1] is AdventureInlineEvent.WorldDeltaApplied)
    }

    @Test
    fun adventureVideoStreamBridge_lruCacheEviction_offlineQueue_duplexOutbound_andApiKeyFailover(): Unit = runBlocking {
        val dao = inMemoryDb.adventureWorld3DDao()
        val bridge = AdventureVideoStreamBridge(
            context = context,
            daoOverride = dao,
            scope = CoroutineScope(Dispatchers.Unconfined)
        )

        // 1. Outbound non-blocking channel dispatch
        val commitEvent = OutboundWorldEvent.SpatialTurnCommit(
            chatId = 5L,
            actionSummary = "Scouted ridge at (4, -6)",
            playerX = 4f,
            playerY = 2.2f,
            playerZ = -6f,
            cameraMode = AdventureCameraMode.FIRST_PERSON
        )
        bridge.dispatchOutboundEventAsync(commitEvent)
        val received = bridge.outboundEventsFlow.first()
        assertEquals(commitEvent, received)

        // 2. Offline request queues cleanly in Room with QUEUED_OFFLINE
        val offlineRes = bridge.resolveOrGenerateEnvironmentVideo(
            chatId = 5L,
            biomePrompt = "Offline Nebula Spire",
            seed = 101L,
            isOnline = false
        )
        assertTrue(offlineRes is InboundVideoAssetState.OfflineQueued)
        val queuedHash = (offlineRes as InboundVideoAssetState.OfflineQueued).stateHashSha256
        assertEquals("QUEUED_OFFLINE", dao.getAssetByHashSync(queuedHash)?.syncStatus)

        // 3. Online synthesis -> MP4 container + SHA-256 cache hit + byte-bounded LRU eviction
        val bmp = Bitmap.createBitmap(64, 36, Bitmap.Config.ARGB_8888)
        val ready1 = bridge.resolveOrGenerateEnvironmentVideo(
            chatId = 5L,
            biomePrompt = "Astral Horizon Alpha",
            seed = 201L,
            isOnline = true,
            syntheticGeneratorForTest = { file -> bridge.writeMinimalIsoMp4Container(file, bmp) }
        )
        assertTrue(ready1 is InboundVideoAssetState.Ready)
        val r1 = ready1 as InboundVideoAssetState.Ready
        assertFalse(r1.fromCache)
        assertTrue(r1.mp4File.exists() && r1.mp4File.length() > 32L)

        // Second request for same prompt + seed hits SHA-256 LRU cache immediately
        val hit1 = bridge.resolveOrGenerateEnvironmentVideo(
            chatId = 5L,
            biomePrompt = "Astral Horizon Alpha",
            seed = 201L,
            isOnline = true
        )
        assertTrue((hit1 as InboundVideoAssetState.Ready).fromCache)

        // Generate a second asset and enforce a tight 100-byte budget -> evicts older asset cleanly
        Thread.sleep(10L)
        val ready2 = bridge.resolveOrGenerateEnvironmentVideo(
            chatId = 5L,
            biomePrompt = "Astral Horizon Beta",
            seed = 202L,
            isOnline = true,
            syntheticGeneratorForTest = { file -> bridge.writeMinimalIsoMp4Container(file, bmp) }
        ) as InboundVideoAssetState.Ready
        val evicted = bridge.enforceLruCacheBudget(maxBytes = ready2.mp4File.length())
        assertTrue("LRU budget enforcement must evict older MP4 entries", evicted >= 1)

        // 4. Verify shared ApiKeyManager HTTP 429 primary -> backup key failover
        val keyMgr = ApiKeyManager.getInstance(context)
        keyMgr.setPrimaryApiKey("test_primary_key")
        keyMgr.setBackupApiKey("test_backup_key")
        keyMgr.resetToPrimary()
        assertEquals(ActiveKeyType.PRIMARY, keyMgr.activeKeyType.value)
        assertTrue(keyMgr.isQuotaOr429Error(IllegalStateException("HTTP 429 RESOURCE_EXHAUSTED")))
        assertTrue(keyMgr.handleQuotaExhaustionAndFailover())
        assertEquals(ActiveKeyType.BACKUP, keyMgr.activeKeyType.value)
        assertEquals("test_backup_key", keyMgr.getActiveApiKey())
        keyMgr.setPrimaryApiKey("")
        keyMgr.setBackupApiKey("")
        keyMgr.resetToPrimary()
        File(context.cacheDir, AdventureVideoStreamBridge.CACHE_SUBDIR).deleteRecursively()
    }

    @Test
    fun adventureMultiplayerCache_foldsSpatialDeltas_andFloatingCameraHudSwitchesCameraAndFps(): Unit = runBlocking {
        val dao = inMemoryDb.adventureWorld3DDao()
        val cache = AdventureMultiplayerCache(
            context = context,
            daoOverride = dao,
            firestoreOverride = null,
            authOverride = null,
            scope = CoroutineScope(Dispatchers.Unconfined)
        )

        val initialBeacons = cache.worldState.value.lootBeacons
        assertTrue(initialBeacons.isNotEmpty())

        // 1. Build bridge delta + sculpt delta + loot claim delta
        cache.applyInteractiveSpatialEdit(chatId = 1L, actionType = "BUILD_BRIDGE", worldX = 2f, worldY = 1f, worldZ = -4f)
        cache.applyInteractiveSpatialEdit(chatId = 1L, actionType = "RAISE_RAMPART", worldX = 4f, worldY = 1f, worldZ = -2f)
        cache.applyInteractiveSpatialEdit(
            chatId = 1L,
            actionType = "CLAIM_LOOT",
            worldX = initialBeacons.first().x,
            worldY = initialBeacons.first().y,
            worldZ = initialBeacons.first().z,
            lootBeaconToClaim = initialBeacons.first()
        )

        val afterEdits = cache.worldState.value
        assertTrue(afterEdits.placedObjects.any { it.archetype == "BRIDGE" })
        assertTrue(afterEdits.sculptHeightOffsets.isNotEmpty())
        assertTrue(afterEdits.lootBeacons.first { it.beaconId == initialBeacons.first().beaconId }.isClaimed)
        assertEquals(3, dao.getDeltasForChatSync(1L).size)

        // 2. Render FloatingAdventureCameraController & toggle 1st POV, Orbit Builder, and 120 FPS
        var selectedMode = AdventureCameraMode.THIRD_PERSON_FOLLOW
        var selectedFps = RenderFpsCap.FPS_60

        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup()
        controller.get().setContent {
            FloatingAdventureCameraController(
                worldState = afterEdits.copy(cameraMode = selectedMode, fpsCap = selectedFps),
                accentColor = Color(0xFF38BDF8),
                onSelectCameraMode = { selectedMode = it },
                onSelectFpsCap = { selectedFps = it },
                onToggleAutoSpline = {},
                onToggleSplitPane = {},
                onDismiss = {}
            )
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("floating_adventure_camera_controller_card").assertIsDisplayed()
        composeTestRule.onNodeWithTag("floating_cam_mode_first_person").performClick()
        composeTestRule.waitForIdle()
        assertEquals(AdventureCameraMode.FIRST_PERSON, selectedMode)

        composeTestRule.onNodeWithTag("floating_cam_mode_free_orbit_builder").performClick()
        composeTestRule.waitForIdle()
        assertEquals(AdventureCameraMode.FREE_ORBIT_BUILDER, selectedMode)

        composeTestRule.onNodeWithTag("floating_cam_fps_120").performClick()
        composeTestRule.waitForIdle()
        assertEquals(RenderFpsCap.FPS_120, selectedFps)
        controller.pause().stop().destroy()
    }
}
