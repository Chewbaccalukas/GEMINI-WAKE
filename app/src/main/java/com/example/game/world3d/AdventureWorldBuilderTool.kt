package com.example.game.world3d

import android.content.Context
import com.example.data.db.AppDatabase
import com.example.game.AdventureEngine
import com.google.firebase.ai.type.FunctionDeclaration
import com.google.firebase.ai.type.Schema
import java.util.Locale
import java.util.Random
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Gemini Function Calling Tool (`adventure_world_builder`) that translates uploaded story lore
 * (`WorkspaceFileEntity` / attached lore documents) and player choices into:
 * - Deterministic Simplex-noise heightmaps (`SimplexTerrainConfig`),
 * - Biome shader & sun lighting presets,
 * - Procedural 3D object placements (bridges, ruins, spires, portals, camps),
 * - Seeded 3D rarity loot beacons (`World3DLootBeacon`), and
 * - Structured AI auto-navigation `CameraSplineKeyframe` paths + async video map skybox requests.
 */
object AdventureWorldBuilderTool {

    const val TOOL_NAME = "adventure_world_builder"

    val declaration: FunctionDeclaration = FunctionDeclaration(
        name = TOOL_NAME,
        description = "Generates or mutates the 3D Infinite Adventure Simplex terrain heightmap, biome lighting, procedural 3D structures, randomized loot drops, and camera spline waypoints from story lore and player actions.",
        parameters = mapOf(
            "biome_theme" to Schema.string(
                description = "Atmospheric biome theme or lore setting (e.g., 'astral_citadel', 'obsidian_cavern', 'sunken_archive', 'emerald_wilds', 'solar_desert')."
            ),
            "player_action" to Schema.string(
                description = "Spatial action or narrative turn description (e.g., 'build bridge across chasm', 'excavate ancient ruin', 'enter portal')."
            ),
            "lore_file_hint" to Schema.string(
                description = "Optional Nexus Workspace lore filename or keyword to weave into terrain generation."
            ),
            "seed_hint" to Schema.string(
                description = "Optional integer seed string for deterministic terrain, structure, and loot generation."
            )
        )
    )

    data class GeneratedWorldPayload(
        val terrainConfig: SimplexTerrainConfig,
        val placedObjects: List<PlacedWorldObject>,
        val lootBeacons: List<World3DLootBeacon>,
        val cameraSpline: List<CameraSplineKeyframe>,
        val loreExcerptUsed: String,
        val videoSkyboxPrompt: String
    )

    /**
     * Deterministically synthesizes a complete 3D biome, structures, loot beacons, and camera spline
     * from lore context + player action.
     */
    fun generateWorldFromLoreAndAction(
        biomeTheme: String,
        playerAction: String,
        loreText: String = "",
        explicitSeed: Long? = null
    ): GeneratedWorldPayload {
        val combinedKey = "${biomeTheme.trim().lowercase(Locale.US)}|${playerAction.trim().lowercase(Locale.US)}|${loreText.take(256)}"
        val resolvedSeed = explicitSeed ?: (combinedKey.hashCode().toLong() xor 0x5DEECE66DL)
        val rng = Random(resolvedSeed)

        val lowerTheme = (biomeTheme + " " + loreText.take(300)).lowercase(Locale.US)
        val (biomeLabel, skyHex, groundHex, accentHex, elevScale, waterLvl) = when {
            lowerTheme.contains("obsidian") || lowerTheme.contains("cavern") || lowerTheme.contains("volcan") ->
                BiomePreset("Obsidian Rift", "#120914", "#2B192E", "#F43F5E", 6.8f, -1.6f)
            lowerTheme.contains("sunken") || lowerTheme.contains("ocean") || lowerTheme.contains("archive") ->
                BiomePreset("Sunken Archive", "#071E2E", "#123B52", "#38BDF8", 4.6f, 0.35f)
            lowerTheme.contains("emerald") || lowerTheme.contains("forest") || lowerTheme.contains("wild") ->
                BiomePreset("Emerald Leyline", "#091F1A", "#163F30", "#10B981", 5.1f, -0.75f)
            lowerTheme.contains("solar") || lowerTheme.contains("desert") || lowerTheme.contains("dune") ->
                BiomePreset("Sol-Forged Wastes", "#241608", "#4A2E14", "#F59E0B", 4.2f, -2.4f)
            else ->
                BiomePreset("Astral Frontier", "#0B192C", "#1E3A5F", "#C084FC", 5.6f, -0.85f)
        }

        val terrainConfig = SimplexTerrainConfig(
            seed = resolvedSeed,
            biomeName = biomeLabel,
            octaves = 4 + rng.nextInt(2),
            persistence = 0.44f + rng.nextFloat() * 0.14f,
            lacunarity = 1.95f + rng.nextFloat() * 0.28f,
            elevationScale = elevScale,
            waterLevel = waterLvl,
            skyColorHex = skyHex,
            groundColorHex = groundHex,
            accentColorHex = accentHex,
            sunAzimuthDeg = (25f + rng.nextFloat() * 130f),
            sunElevationDeg = (24f + rng.nextFloat() * 38f)
        )

        val lowerAction = playerAction.lowercase(Locale.US)
        val primaryArchetype = when {
            lowerAction.contains("bridge") -> "BRIDGE"
            lowerAction.contains("ruin") || lowerAction.contains("excavat") -> "RUIN"
            lowerAction.contains("portal") || lowerAction.contains("rift") -> "PORTAL"
            else -> "SPIRE"
        }

        val objects = buildList {
            val primaryX = (rng.nextFloat() - 0.5f) * 8f
            val primaryZ = -4f - rng.nextFloat() * 6f
            val primaryY = SimplexTerrainAndSplineEngine.sampleHeight(primaryX, primaryZ, terrainConfig)
            add(
                PlacedWorldObject(
                    objectId = "obj_primary_${kotlin.math.abs(resolvedSeed % 100_000L)}",
                    archetype = primaryArchetype,
                    label = "$biomeLabel ${primaryArchetype.lowercase(Locale.US).replaceFirstChar { it.uppercase() }}",
                    x = primaryX,
                    y = primaryY,
                    z = primaryZ,
                    scale = 1.25f,
                    rotationDeg = rng.nextFloat() * 180f,
                    colorHex = accentHex
                )
            )
            for (idx in 0 until 3) {
                val ox = (rng.nextFloat() - 0.5f) * 22f
                val oz = (rng.nextFloat() - 0.5f) * 22f
                val oy = SimplexTerrainAndSplineEngine.sampleHeight(ox, oz, terrainConfig)
                val arch = listOf("RUIN", "SPIRE", "MONOLITH")[idx % 3]
                add(
                    PlacedWorldObject(
                        objectId = "obj_${idx}_${kotlin.math.abs(resolvedSeed % 10_000L)}",
                        archetype = arch,
                        label = "Ancient $arch #${idx + 1}",
                        x = ox,
                        y = oy,
                        z = oz,
                        scale = 0.9f + rng.nextFloat() * 0.6f,
                        rotationDeg = rng.nextFloat() * 360f,
                        colorHex = accentHex
                    )
                )
            }
        }

        val beacons = buildList {
            for (bIdx in 0 until 2) {
                val lootSeed = resolvedSeed + (bIdx + 1) * 7919L
                val item = AdventureEngine.generateProceduralLoot(lootSeed)
                val bx = (rng.nextFloat() - 0.5f) * 14f
                val bz = -2f - rng.nextFloat() * 10f
                val by = SimplexTerrainAndSplineEngine.sampleHeight(bx, bz, terrainConfig)
                add(
                    World3DLootBeacon(
                        beaconId = "beacon_${kotlin.math.abs(lootSeed)}",
                        seed = lootSeed,
                        item = item,
                        x = bx,
                        y = by,
                        z = bz
                    )
                )
            }
        }

        val focal = objects.first()
        val spline = listOf(
            CameraSplineKeyframe(
                t = 0f,
                posX = 0f,
                posY = focal.y + 8.5f,
                posZ = 15f,
                lookX = focal.x,
                lookY = focal.y + 1.5f,
                lookZ = focal.z,
                fovDeg = 66f
            ),
            CameraSplineKeyframe(
                t = 0.5f,
                posX = focal.x * 0.55f + 3.5f,
                posY = focal.y + 5.2f,
                posZ = focal.z + 8.0f,
                lookX = focal.x,
                lookY = focal.y + 1.6f,
                lookZ = focal.z,
                fovDeg = 62f
            ),
            CameraSplineKeyframe(
                t = 1f,
                posX = focal.x,
                posY = focal.y + 3.4f,
                posZ = focal.z + 5.6f,
                lookX = focal.x,
                lookY = focal.y + 1.4f,
                lookZ = focal.z,
                fovDeg = 60f
            )
        )

        val loreSnippet = loreText.trim().take(180)
        val skyboxPrompt = buildString {
            append(biomeLabel).append(" panoramic 3D RPG horizon, ")
            append(playerAction.ifBlank { "cinematic exploration" })
            if (loreSnippet.isNotBlank()) {
                append(", lore: ").append(loreSnippet)
            }
        }

        return GeneratedWorldPayload(
            terrainConfig = terrainConfig,
            placedObjects = objects,
            lootBeacons = beacons,
            cameraSpline = spline,
            loreExcerptUsed = loreSnippet,
            videoSkyboxPrompt = skyboxPrompt
        )
    }

    /**
     * Executes the `adventure_world_builder` tool call on `Dispatchers.IO`, reading any matching
     * `WorkspaceFileEntity` lore documents from Room, persisting the world delta, and queueing
     * asynchronous video skybox streaming via [AdventureVideoStreamBridge].
     */
    suspend fun executeToolCall(
        args: Map<String, String>,
        context: Context?,
        chatId: Long = 1L
    ): JSONObject = withContext(Dispatchers.IO) {
        val biomeTheme = args["biome_theme"].orEmpty().ifBlank { "astral_frontier" }
        val playerAction = args["player_action"].orEmpty().ifBlank { "explore uncharted frontier" }
        val loreHint = args["lore_file_hint"].orEmpty().trim()
        val explicitSeed = args["seed_hint"]?.trim()?.filter { it.isDigit() || it == '-' }?.toLongOrNull()

        var loreContent = ""
        if (context != null) {
            runCatching {
                val db = AppDatabase.getDatabase(context)
                val files = db.nexusWorkspaceDao().getAllWorkspaceFilesSync()
                val matchedFile = if (loreHint.isNotBlank()) {
                    files.firstOrNull {
                        it.name.contains(loreHint, ignoreCase = true) ||
                            it.tagsCsv.contains(loreHint, ignoreCase = true)
                    }
                } else {
                    files.firstOrNull { it.format.equals("md", ignoreCase = true) }
                }
                if (matchedFile != null) {
                    loreContent = matchedFile.content.take(1_500)
                }
            }
        }

        val generated = generateWorldFromLoreAndAction(
            biomeTheme = biomeTheme,
            playerAction = playerAction,
            loreText = loreContent,
            explicitSeed = explicitSeed
        )

        val payloadJson = JSONObject().apply {
            put("terrainConfig", generated.terrainConfig.toJson())
            put("placedObjects", JSONArray().apply { generated.placedObjects.forEach { put(it.toJson()) } })
            put("lootBeacons", JSONArray().apply { generated.lootBeacons.forEach { put(it.toJson()) } })
            put("cameraSpline", JSONArray().apply { generated.cameraSpline.forEach { put(it.toJson()) } })
            put("videoSkyboxPrompt", generated.videoSkyboxPrompt)
        }

        if (context != null) {
            runCatching {
                val delta = AdventureWorldDeltaEntity(
                    deltaId = "delta_${UUID.randomUUID().toString().replace("-", "").take(16)}",
                    chatId = chatId,
                    realmId = null,
                    authorUid = "gemini_world_builder",
                    deltaType = "BIOME_SHIFT",
                    x = generated.placedObjects.firstOrNull()?.x ?: 0f,
                    y = generated.placedObjects.firstOrNull()?.y ?: 0f,
                    z = generated.placedObjects.firstOrNull()?.z ?: 0f,
                    biomeSeed = generated.terrainConfig.seed,
                    payloadJson = payloadJson.toString(),
                    syncStatus = "PENDING"
                )
                AdventureMultiplayerCache.getInstance(context).recordAndSyncDelta(delta)
                AdventureVideoStreamBridge.getInstance(context).requestEnvironmentVideoAsync(
                    chatId = chatId,
                    biomePrompt = generated.videoSkyboxPrompt,
                    seed = generated.terrainConfig.seed
                )
            }
        }

        JSONObject()
            .put("status", "ok")
            .put("biomeName", generated.terrainConfig.biomeName)
            .put("seed", generated.terrainConfig.seed)
            .put("placedObjectCount", generated.placedObjects.size)
            .put("lootDropsGenerated", JSONArray().apply {
                generated.lootBeacons.forEach { put(it.item.name) }
            })
            .put("cameraWaypoints", generated.cameraSpline.size)
            .put("loreExcerptUsed", generated.loreExcerptUsed)
            .put("worldState", payloadJson)
    }

    private data class BiomePreset(
        val name: String,
        val skyHex: String,
        val groundHex: String,
        val accentHex: String,
        val elevationScale: Float,
        val waterLevel: Float
    )
}
