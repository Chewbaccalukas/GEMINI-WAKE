package com.example.game.world3d

import android.net.Uri
import android.view.TextureView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DragIndicator
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Terrain
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.ViewSidebar
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.example.R
import com.example.game.InventoryItem
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/**
 * Hardware-accelerated OpenGL ES 3.2 + `Media3 ExoPlayer` (`GL_TEXTURE_EXTERNAL_OES`) 3D Viewport
 * embedded in both `GameDrawerSheet` (`AdventureDrawerTab.WORLD_3D`) and `ChatDetailScreen` split-pane view.
 */
@Composable
fun Adventure3DViewportPanel(
    chatId: Long,
    loreContext: String,
    accentColor: Color,
    isCompactSplitPane: Boolean = false,
    onLootClaimedToInventory: (InventoryItem) -> Unit = {},
    onSpatialNarrativeAction: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val multiplayerCache = remember(context) { AdventureMultiplayerCache.getInstance(context) }
    val videoBridge = remember(context) { AdventureVideoStreamBridge.getInstance(context) }

    val worldState by multiplayerCache.worldState.collectAsState()
    val inboundVideo by videoBridge.inboundVideoState.collectAsState()
    val latestSpline by videoBridge.latestSplineKeyframes.collectAsState()

    var selectedSculptTool by rememberSaveable { mutableStateOf("RAISE_RAMPART") }
    var realmCodeInput by rememberSaveable { mutableStateOf(worldState.activeRealmId.orEmpty()) }
    var activeExoSlot by remember { mutableIntStateOf(0) }
    var viewportPixelSize by remember { mutableStateOf(IntSize(1, 1)) }

    LaunchedEffect(chatId) {
        multiplayerCache.bindToChatOrRealm(chatId, worldState.activeRealmId)
    }

    LaunchedEffect(latestSpline) {
        if (latestSpline.isNotEmpty()) {
            multiplayerCache.applySplineKeyframes(latestSpline)
        }
    }

    // On-demand Media3 ExoPlayer instances for zero-copy OES video skybox cross-fading.
    // Instantiated lazily only when an active video skybox asset arrives to avoid main-thread
    // codec/Looper allocation stalls when opening the 3D viewport.
    var primaryExoPlayer by remember(context) { mutableStateOf<ExoPlayer?>(null) }
    var secondaryExoPlayer by remember(context) { mutableStateOf<ExoPlayer?>(null) }
    var activeVideoSurfaces by remember(chatId) {
        mutableStateOf<Pair<android.view.Surface, android.view.Surface>?>(null)
    }

    val glRenderer = remember(chatId) {
        AdventureGlRenderer(
            onVideoSurfaceReady = { surface0, surface1 ->
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    activeVideoSurfaces = surface0 to surface1
                    runCatching { primaryExoPlayer?.setVideoSurface(surface0) }
                    runCatching { secondaryExoPlayer?.setVideoSurface(surface1) }
                }
            },
            onVideoSurfaceDestroyed = {
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    activeVideoSurfaces = null
                    runCatching { primaryExoPlayer?.clearVideoSurface() }
                    runCatching { secondaryExoPlayer?.clearVideoSurface() }
                }
            },
            onSplineTickProgress = { prog ->
                multiplayerCache.updateSplineProgress(prog)
            }
        )
    }

    LaunchedEffect(worldState) {
        glRenderer.updateWorldState(worldState)
    }

    LaunchedEffect(inboundVideo) {
        when (val v = inboundVideo) {
            is InboundVideoAssetState.Generating -> {
                multiplayerCache.updateActiveVideoAsset(null, v.stateHashSha256, "Streaming Video Skybox...")
            }
            is InboundVideoAssetState.Ready -> {
                val nextSlot = if (activeExoSlot == 0) 1 else 0
                activeExoSlot = nextSlot
                val targetPlayer = if (nextSlot == 0) {
                    primaryExoPlayer ?: runCatching {
                        ExoPlayer.Builder(context).build().apply {
                            repeatMode = Player.REPEAT_MODE_ALL
                            volume = 0f
                            activeVideoSurfaces?.first?.let { setVideoSurface(it) }
                        }
                    }.getOrNull()?.also { primaryExoPlayer = it }
                } else {
                    secondaryExoPlayer ?: runCatching {
                        ExoPlayer.Builder(context).build().apply {
                            repeatMode = Player.REPEAT_MODE_ALL
                            volume = 0f
                            activeVideoSurfaces?.second?.let { setVideoSurface(it) }
                        }
                    }.getOrNull()?.also { secondaryExoPlayer = it }
                }
                runCatching {
                    targetPlayer?.setMediaItem(MediaItem.fromUri(Uri.fromFile(v.mp4File)))
                    targetPlayer?.prepare()
                    targetPlayer?.playWhenReady = true
                }
                glRenderer.triggerVideoSlotCrossFade(nextSlot)
                multiplayerCache.updateActiveVideoAsset(
                    mp4Path = v.mp4File.absolutePath,
                    stateHash = v.stateHashSha256,
                    statusText = "${v.sourceLabel} • Active"
                )
            }
            is InboundVideoAssetState.OfflineQueued -> {
                multiplayerCache.updateActiveVideoAsset(null, v.stateHashSha256, v.reason)
            }
            is InboundVideoAssetState.Error -> {
                multiplayerCache.updateActiveVideoAsset(null, v.stateHashSha256, v.message)
            }
            InboundVideoAssetState.Idle -> Unit
        }
    }

    DisposableEffect(glRenderer) {
        onDispose {
            glRenderer.stopRenderLoop(awaitTerminationMs = 0L)
            runCatching { primaryExoPlayer?.release() }
            runCatching { secondaryExoPlayer?.release() }
            primaryExoPlayer = null
            secondaryExoPlayer = null
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag(if (isCompactSplitPane) "adventure_3d_split_pane_root" else "adventure_3d_drawer_panel_root"),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // 1. Hardware-Accelerated OpenGL ES 3.2 TextureView Surface
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(if (isCompactSplitPane) 210.dp else 250.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(Color.Black)
                .border(1.5.dp, accentColor.copy(alpha = 0.7f), RoundedCornerShape(16.dp))
                .onSizeChanged { viewportPixelSize = it }
                .pointerInput(chatId, selectedSculptTool) {
                    detectDragGestures { change, dragAmount ->
                        change.consume()
                        multiplayerCache.updateCameraAnglesAndZoom(
                            yawDeltaDeg = -dragAmount.x * 0.32f,
                            pitchDeltaDeg = -dragAmount.y * 0.22f
                        )
                    }
                }
                .pointerInput(chatId, selectedSculptTool, worldState.lootBeacons) {
                    detectTapGestures { tapOffset ->
                        val normX = tapOffset.x / viewportPixelSize.width.coerceAtLeast(1).toFloat()
                        val normY = tapOffset.y / viewportPixelSize.height.coerceAtLeast(1).toFloat()
                        val pose = glRenderer.lastComputedPose ?: SimplexTerrainAndSplineEngine.computeCameraPose(
                            worldState,
                            viewportPixelSize.width.coerceAtLeast(1),
                            viewportPixelSize.height.coerceAtLeast(1)
                        )
                        val hit = SimplexTerrainAndSplineEngine.raycastTerrain(
                            normScreenX = normX,
                            normScreenY = normY,
                            pose = pose,
                            config = worldState.terrainConfig,
                            sculptOffsets = worldState.sculptHeightOffsets
                        )
                        val hitBeacon = SimplexTerrainAndSplineEngine.findHitLootBeacon(hit, worldState.lootBeacons)
                        scope.launch {
                            if (hitBeacon != null) {
                                multiplayerCache.applyInteractiveSpatialEdit(
                                    chatId = chatId,
                                    actionType = "CLAIM_LOOT",
                                    worldX = hitBeacon.x,
                                    worldY = hitBeacon.y,
                                    worldZ = hitBeacon.z,
                                    lootBeaconToClaim = hitBeacon
                                )
                                onLootClaimedToInventory(hitBeacon.item)
                                onSpatialNarrativeAction(
                                    "[3D Viewport Action] I claimed ${hitBeacon.item.name} (${hitBeacon.item.rarityLabel}) in ${worldState.terrainConfig.biomeName}!"
                                )
                            } else {
                                val delta = multiplayerCache.applyInteractiveSpatialEdit(
                                    chatId = chatId,
                                    actionType = selectedSculptTool,
                                    worldX = hit[0],
                                    worldY = hit[1],
                                    worldZ = hit[2]
                                )
                                onSpatialNarrativeAction(
                                    "[3D World Edit: ${delta.deltaType}] Applied $selectedSculptTool at (${hit[0].roundToInt()}, ${hit[2].roundToInt()}) in ${worldState.terrainConfig.biomeName}."
                                )
                            }
                        }
                    }
                }
                .testTag("adventure_3d_gl_texture_box")
        ) {
            AndroidView(
                factory = { ctx ->
                    TextureView(ctx).apply {
                        isOpaque = true
                        surfaceTextureListener = glRenderer
                    }
                },
                modifier = Modifier.fillMaxSize()
            )

            // Top-Left Biome, Camera Mode & FPS Telemetry Pill
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = Color.Black.copy(alpha = 0.78f),
                border = BorderStroke(1.dp, accentColor.copy(alpha = 0.65f)),
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(8.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF10B981))
                    )
                    Text(
                        text = "${worldState.terrainConfig.biomeName} • ${worldState.cameraMode.shortLabel} • ${worldState.fpsCap.label}",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // Top-Right Quick Detachable HUD + Split-Pane Buttons (>= 48.dp touch targets)
            Row(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                IconButton(
                    onClick = { multiplayerCache.setFloatingHudVisible(!worldState.isFloatingHudVisible) },
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("adventure_3d_detach_hud_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.OpenInFull,
                        contentDescription = stringResource(R.string.adventure_3d_floating_hud_toggle),
                        tint = if (worldState.isFloatingHudVisible) accentColor else Color.White
                    )
                }
                IconButton(
                    onClick = { multiplayerCache.setSplitPaneVisible(!worldState.isSplitPaneVisible) },
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("adventure_3d_split_pane_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.ViewSidebar,
                        contentDescription = stringResource(R.string.adventure_3d_split_pane_toggle),
                        tint = if (worldState.isSplitPaneVisible) accentColor else Color.White
                    )
                }
            }

            // Bottom Video Skybox & Unclaimed Loot Overlay Strip
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = Color.Black.copy(alpha = 0.78f),
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(8.dp)
            ) {
                val activeLootCount = worldState.lootBeacons.count { !it.isClaimed }
                Text(
                    text = "${worldState.videoStreamStatus} • $activeLootCount 3D Loot Beacons (Tap terrain to sculpt/claim)",
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                    color = Color(0xFFCBD5E1),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
        }

        // 2. S-Pen Spatial World-Builder & Video Texture Action Row (>= 48.dp touch targets)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            listOf(
                "RAISE_RAMPART" to "Sculpt Ridge",
                "BUILD_BRIDGE" to "Build Bridge",
                "EXCAVATE_RUIN" to "Excavate Ruin"
            ).forEach { (toolCode, label) ->
                val selected = selectedSculptTool == toolCode
                FilledTonalButton(
                    onClick = { selectedSculptTool = toolCode },
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = if (selected) accentColor.copy(alpha = 0.28f) else Color(0xFF1E293B),
                        contentColor = if (selected) accentColor else Color(0xFFE2E8F0)
                    ),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("adventure_3d_tool_${toolCode.lowercase(Locale.US)}")
                ) {
                    Icon(
                        imageVector = Icons.Default.Terrain,
                        contentDescription = label,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(label, style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold))
                }
            }

            FilledTonalButton(
                onClick = {
                    val generated = AdventureWorldBuilderTool.generateWorldFromLoreAndAction(
                        biomeTheme = loreContext.ifBlank { worldState.terrainConfig.biomeName },
                        playerAction = "procedural biome shift",
                        loreText = loreContext
                    )
                    scope.launch {
                        val payload = org.json.JSONObject().apply {
                            put("terrainConfig", generated.terrainConfig.toJson())
                            put("placedObjects", org.json.JSONArray().apply { generated.placedObjects.forEach { put(it.toJson()) } })
                            put("lootBeacons", org.json.JSONArray().apply { generated.lootBeacons.forEach { put(it.toJson()) } })
                            put("cameraSpline", org.json.JSONArray().apply { generated.cameraSpline.forEach { put(it.toJson()) } })
                        }
                        multiplayerCache.recordAndSyncDelta(
                            AdventureWorldDeltaEntity(
                                deltaId = "delta_regen_${System.currentTimeMillis()}",
                                chatId = chatId,
                                realmId = worldState.activeRealmId,
                                authorUid = "local_player",
                                deltaType = "BIOME_SHIFT",
                                x = 0f,
                                y = 0f,
                                z = 0f,
                                biomeSeed = generated.terrainConfig.seed,
                                payloadJson = payload.toString()
                            )
                        )
                        videoBridge.requestEnvironmentVideoAsync(
                            chatId = chatId,
                            biomePrompt = generated.videoSkyboxPrompt,
                            seed = generated.terrainConfig.seed
                        )
                    }
                },
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("adventure_3d_stream_skybox_button")
            ) {
                Icon(
                    imageVector = Icons.Default.AutoAwesome,
                    contentDescription = stringResource(R.string.adventure_3d_generate_video_skybox),
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = stringResource(R.string.adventure_3d_generate_video_skybox),
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold)
                )
            }
        }

        // 3. Co-Op Shared Party Realm Sync Bar (Full mode inside Adventure Drawer)
        if (!isCompactSplitPane) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OutlinedTextField(
                    value = realmCodeInput,
                    onValueChange = { realmCodeInput = it },
                    singleLine = true,
                    placeholder = {
                        Text(
                            text = stringResource(R.string.adventure_3d_coop_realm_placeholder),
                            style = MaterialTheme.typography.labelSmall
                        )
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("adventure_3d_realm_input")
                )
                FilledTonalButton(
                    onClick = {
                        scope.launch {
                            multiplayerCache.createOrJoinPartyRealm(realmCodeInput, chatId)
                        }
                    },
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("adventure_3d_join_realm_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Groups,
                        contentDescription = "Join Co-Op Party Realm",
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = if (worldState.activeRealmId.isNullOrBlank()) "Join Co-Op" else "Synced",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold)
                    )
                }
            }
        }
    }
}

/**
 * Detachable, clamped, S-Pen draggable True-Black AMOLED (`#000000`) Floating Camera & FPS Pacing HUD
 * (`FloatingAdventureCameraController`) with `>= 48.dp` accessible touch targets.
 */
@Composable
fun FloatingAdventureCameraController(
    worldState: AdventureWorld3DState,
    accentColor: Color,
    onSelectCameraMode: (AdventureCameraMode) -> Unit,
    onSelectFpsCap: (RenderFpsCap) -> Unit,
    onToggleAutoSpline: (Boolean) -> Unit,
    onToggleSplitPane: (Boolean) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .testTag("floating_adventure_camera_controller_container")
    ) {
        val density = LocalDensity.current
        val maxW = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val maxH = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        val cardWidthPx = with(density) { 296.dp.toPx() }.coerceAtMost(maxW)
        val cardHeightPx = with(density) { 256.dp.toPx() }.coerceAtMost(maxH)

        var offsetX by remember { mutableFloatStateOf((maxW - cardWidthPx - 24f).coerceAtLeast(12f)) }
        var offsetY by remember { mutableFloatStateOf(96f.coerceAtMost((maxH - cardHeightPx).coerceAtLeast(0f))) }

        val clampedX = offsetX.coerceIn(0f, (maxW - cardWidthPx).coerceAtLeast(0f))
        val clampedY = offsetY.coerceIn(0f, (maxH - cardHeightPx).coerceAtLeast(0f))

        Surface(
            shape = RoundedCornerShape(18.dp),
            color = Color.Black, // True-Black AMOLED #000000 for Samsung Galaxy Note 20 5G
            border = BorderStroke(1.5.dp, accentColor),
            shadowElevation = 12.dp,
            modifier = Modifier
                .offset { IntOffset(clampedX.roundToInt(), clampedY.roundToInt()) }
                .widthIn(min = 268.dp, max = 304.dp)
                .pointerInput(Unit) {
                    detectDragGestures { change, dragAmount ->
                        change.consume()
                        offsetX = (offsetX + dragAmount.x).coerceIn(0f, (maxW - cardWidthPx).coerceAtLeast(0f))
                        offsetY = (offsetY + dragAmount.y).coerceIn(0f, (maxH - cardHeightPx).coerceAtLeast(0f))
                    }
                }
                .testTag("floating_adventure_camera_controller_card")
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // Header Handle Row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.DragIndicator,
                            contentDescription = "Drag Floating Camera HUD",
                            tint = accentColor,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Icon(
                            imageVector = Icons.Default.Videocam,
                            contentDescription = null,
                            tint = accentColor,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.adventure_3d_hud_title),
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontWeight = FontWeight.ExtraBold,
                                color = Color.White
                            )
                        )
                    }
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("floating_cam_close_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Close Floating Camera HUD",
                            tint = Color(0xFFCBD5E1)
                        )
                    }
                }

                // Camera Perspective Selector (1st POV / 3rd Follow / Orbit Builder)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    AdventureCameraMode.entries.forEach { mode ->
                        val active = worldState.cameraMode == mode
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (active) accentColor.copy(alpha = 0.25f) else Color(0xFF0F172A),
                            border = BorderStroke(1.dp, if (active) accentColor else Color(0xFF334155)),
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { onSelectCameraMode(mode) }
                                .testTag("floating_cam_mode_${mode.name.lowercase(Locale.US)}")
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 10.dp)
                            ) {
                                Text(
                                    text = mode.shortLabel,
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontWeight = if (active) FontWeight.ExtraBold else FontWeight.Medium,
                                        fontSize = 10.sp
                                    ),
                                    color = if (active) accentColor else Color(0xFFE2E8F0),
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }

                // Frame-Rate Pacing Selector (30 / 60 / 120 FPS for SM-N981U Dynamic AMOLED 2X)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Speed,
                        contentDescription = "Render Frame Rate Cap",
                        tint = Color(0xFF94A3B8),
                        modifier = Modifier.size(16.dp)
                    )
                    RenderFpsCap.entries.forEach { cap ->
                        val active = worldState.fpsCap == cap
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (active) Color(0xFF10B981).copy(alpha = 0.22f) else Color(0xFF0F172A),
                            border = BorderStroke(1.dp, if (active) Color(0xFF10B981) else Color(0xFF334155)),
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { onSelectFpsCap(cap) }
                                .testTag("floating_cam_fps_${cap.fps}")
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.padding(vertical = 10.dp)
                            ) {
                                Text(
                                    text = cap.label,
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontWeight = if (active) FontWeight.ExtraBold else FontWeight.Medium,
                                        fontSize = 10.sp
                                    ),
                                    color = if (active) Color(0xFF10B981) else Color(0xFFCBD5E1)
                                )
                            }
                        }
                    }
                }

                // Auto-Spline & Split-Pane Toggles
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.Public,
                            contentDescription = null,
                            tint = Color(0xFF94A3B8),
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "AI Camera Splines",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFFE2E8F0)
                        )
                    }
                    Switch(
                        checked = worldState.autoNavigateSplines,
                        onCheckedChange = onToggleAutoSpline,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("floating_cam_auto_spline_toggle")
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Dock Split 3D Viewport in Chat",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFFE2E8F0)
                    )
                    Switch(
                        checked = worldState.isSplitPaneVisible,
                        onCheckedChange = onToggleSplitPane,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("floating_cam_split_pane_toggle")
                    )
                }
            }
        }
    }
}
