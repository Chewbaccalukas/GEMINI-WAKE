package com.example.game.world3d

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import com.example.game.InventoryItem
import java.util.Locale
import kotlinx.coroutines.flow.Flow
import org.json.JSONArray
import org.json.JSONObject

/**
 * Camera perspective modes supported by the OpenGL ES 3.2 3D Viewport and
 * detachable [FloatingAdventureCameraController] on the Samsung Galaxy Note 20 5G.
 */
enum class AdventureCameraMode(val shortLabel: String, val displayName: String) {
    FIRST_PERSON("1st POV", "1st-Person POV"),
    THIRD_PERSON_FOLLOW("3rd Follow", "3rd-Person Follow Camera"),
    FREE_ORBIT_BUILDER("Orbit Build", "Free-Orbit World-Builder");

    companion object {
        fun fromString(raw: String?): AdventureCameraMode {
            if (raw.isNullOrBlank()) return THIRD_PERSON_FOLLOW
            return entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) } ?: THIRD_PERSON_FOLLOW
        }
    }
}

/**
 * Frame-rate pacing caps matching the Galaxy Note 20 5G's 60Hz/120Hz Dynamic AMOLED 2X display.
 */
enum class RenderFpsCap(val fps: Int, val frameIntervalMs: Long, val label: String) {
    FPS_30(30, 33L, "30 FPS"),
    FPS_60(60, 16L, "60 FPS"),
    FPS_120(120, 8L, "120 FPS");

    companion object {
        fun fromFps(fps: Int): RenderFpsCap = when {
            fps >= 100 -> FPS_120
            fps <= 35 -> FPS_30
            else -> FPS_60
        }
    }
}

/**
 * Structured waypoint emitted by Gemini (`[CAMERA_SPLINE: ...]` or `adventure_world_builder`)
 * for smooth Catmull-Rom / cubic Hermite camera auto-navigation during narrative turn transitions.
 */
data class CameraSplineKeyframe(
    val t: Float,
    val posX: Float,
    val posY: Float,
    val posZ: Float,
    val lookX: Float,
    val lookY: Float,
    val lookZ: Float,
    val fovDeg: Float = 62f
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("t", t.toDouble())
        put("posX", posX.toDouble())
        put("posY", posY.toDouble())
        put("posZ", posZ.toDouble())
        put("lookX", lookX.toDouble())
        put("lookY", lookY.toDouble())
        put("lookZ", lookZ.toDouble())
        put("fovDeg", fovDeg.toDouble())
    }

    companion object {
        fun fromJson(obj: JSONObject): CameraSplineKeyframe = CameraSplineKeyframe(
            t = obj.optDouble("t", 0.0).toFloat().coerceIn(0f, 1f),
            posX = obj.optDouble("posX", 0.0).toFloat(),
            posY = obj.optDouble("posY", 6.5).toFloat(),
            posZ = obj.optDouble("posZ", 14.0).toFloat(),
            lookX = obj.optDouble("lookX", 0.0).toFloat(),
            lookY = obj.optDouble("lookY", 1.5).toFloat(),
            lookZ = obj.optDouble("lookZ", 0.0).toFloat(),
            fovDeg = obj.optDouble("fovDeg", 62.0).toFloat().coerceIn(35f, 105f)
        )

        fun parseListFromJsonArray(arr: JSONArray?): List<CameraSplineKeyframe> {
            if (arr == null || arr.length() == 0) return emptyList()
            return buildList {
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { add(fromJson(it)) }
                }
            }.sortedBy { it.t }
        }
    }
}

/**
 * Deterministic Simplex-noise heightmap, biome shader palette, and directional sun lighting config.
 */
data class SimplexTerrainConfig(
    val seed: Long = 20260520L,
    val biomeName: String = "Astral Frontier",
    val octaves: Int = 4,
    val persistence: Float = 0.48f,
    val lacunarity: Float = 2.05f,
    val elevationScale: Float = 5.4f,
    val waterLevel: Float = -0.85f,
    val skyColorHex: String = "#0B192C",
    val groundColorHex: String = "#1E3A5F",
    val accentColorHex: String = "#38BDF8",
    val sunAzimuthDeg: Float = 42f,
    val sunElevationDeg: Float = 36f
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("seed", seed)
        put("biomeName", biomeName)
        put("octaves", octaves)
        put("persistence", persistence.toDouble())
        put("lacunarity", lacunarity.toDouble())
        put("elevationScale", elevationScale.toDouble())
        put("waterLevel", waterLevel.toDouble())
        put("skyColorHex", skyColorHex)
        put("groundColorHex", groundColorHex)
        put("accentColorHex", accentColorHex)
        put("sunAzimuthDeg", sunAzimuthDeg.toDouble())
        put("sunElevationDeg", sunElevationDeg.toDouble())
    }

    companion object {
        fun fromJson(obj: JSONObject?): SimplexTerrainConfig {
            if (obj == null) return SimplexTerrainConfig()
            return SimplexTerrainConfig(
                seed = obj.optLong("seed", 20260520L),
                biomeName = obj.optString("biomeName", "Astral Frontier").ifBlank { "Astral Frontier" },
                octaves = obj.optInt("octaves", 4).coerceIn(1, 7),
                persistence = obj.optDouble("persistence", 0.48).toFloat().coerceIn(0.15f, 0.85f),
                lacunarity = obj.optDouble("lacunarity", 2.05).toFloat().coerceIn(1.2f, 3.5f),
                elevationScale = obj.optDouble("elevationScale", 5.4).toFloat().coerceIn(0.5f, 16f),
                waterLevel = obj.optDouble("waterLevel", -0.85).toFloat().coerceIn(-8f, 6f),
                skyColorHex = obj.optString("skyColorHex", "#0B192C").ifBlank { "#0B192C" },
                groundColorHex = obj.optString("groundColorHex", "#1E3A5F").ifBlank { "#1E3A5F" },
                accentColorHex = obj.optString("accentColorHex", "#38BDF8").ifBlank { "#38BDF8" },
                sunAzimuthDeg = obj.optDouble("sunAzimuthDeg", 42.0).toFloat(),
                sunElevationDeg = obj.optDouble("sunElevationDeg", 36.0).toFloat().coerceIn(5f, 88f)
            )
        }
    }
}

/**
 * Procedural or player-constructed 3D object placed on the Simplex terrain mesh.
 */
data class PlacedWorldObject(
    val objectId: String,
    val archetype: String, // BRIDGE, RUIN, SPIRE, PORTAL, CAMP, EXCAVATION, MONOLITH
    val label: String,
    val x: Float,
    val y: Float,
    val z: Float,
    val scale: Float = 1.0f,
    val rotationDeg: Float = 0f,
    val colorHex: String = "#38BDF8",
    val authorUid: String = "local_player"
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("objectId", objectId)
        put("archetype", archetype)
        put("label", label)
        put("x", x.toDouble())
        put("y", y.toDouble())
        put("z", z.toDouble())
        put("scale", scale.toDouble())
        put("rotationDeg", rotationDeg.toDouble())
        put("colorHex", colorHex)
        put("authorUid", authorUid)
    }

    companion object {
        fun fromJson(obj: JSONObject): PlacedWorldObject = PlacedWorldObject(
            objectId = obj.optString("objectId", "obj_${System.nanoTime()}"),
            archetype = obj.optString("archetype", "MONOLITH").uppercase(Locale.US),
            label = obj.optString("label", "Ancient Structure"),
            x = obj.optDouble("x", 0.0).toFloat(),
            y = obj.optDouble("y", 0.0).toFloat(),
            z = obj.optDouble("z", 0.0).toFloat(),
            scale = obj.optDouble("scale", 1.0).toFloat().coerceIn(0.25f, 6f),
            rotationDeg = obj.optDouble("rotationDeg", 0.0).toFloat(),
            colorHex = obj.optString("colorHex", "#38BDF8"),
            authorUid = obj.optString("authorUid", "local_player")
        )
    }
}

/**
 * Randomized 3D loot beacon rendered as a pulsing rarity pillar in the 3D world.
 */
data class World3DLootBeacon(
    val beaconId: String,
    val seed: Long,
    val item: InventoryItem,
    val x: Float,
    val y: Float,
    val z: Float,
    val isClaimed: Boolean = false,
    val claimedByUid: String? = null
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("beaconId", beaconId)
        put("seed", seed)
        put("item", item.toJson())
        put("x", x.toDouble())
        put("y", y.toDouble())
        put("z", z.toDouble())
        put("isClaimed", isClaimed)
        if (!claimedByUid.isNullOrBlank()) put("claimedByUid", claimedByUid)
    }

    companion object {
        fun fromJson(obj: JSONObject): World3DLootBeacon {
            val seed = obj.optLong("seed", 424242L)
            val itemObj = obj.optJSONObject("item")
            val item = if (itemObj != null) {
                InventoryItem.fromJson(itemObj)
            } else {
                com.example.game.AdventureEngine.generateProceduralLoot(seed)
            }
            return World3DLootBeacon(
                beaconId = obj.optString("beaconId", "loot_beacon_$seed"),
                seed = seed,
                item = item,
                x = obj.optDouble("x", 0.0).toFloat(),
                y = obj.optDouble("y", 0.0).toFloat(),
                z = obj.optDouble("z", 0.0).toFloat(),
                isClaimed = obj.optBoolean("isClaimed", false),
                claimedByUid = obj.optString("claimedByUid", "").takeIf { it.isNotBlank() }
            )
        }
    }
}

/**
 * Unified reactive 3D world & camera state per chat / co-op realm.
 */
data class AdventureWorld3DState(
    val chatId: Long = 1L,
    val activeRealmId: String? = null,
    val cameraMode: AdventureCameraMode = AdventureCameraMode.THIRD_PERSON_FOLLOW,
    val fpsCap: RenderFpsCap = RenderFpsCap.FPS_60,
    val autoNavigateSplines: Boolean = true,
    val isSplitPaneVisible: Boolean = false,
    val isFloatingHudVisible: Boolean = false,
    val playerX: Float = 0f,
    val playerY: Float = 1.6f,
    val playerZ: Float = 6f,
    val playerYawDeg: Float = 180f,
    val playerPitchDeg: Float = -12f,
    val orbitDistance: Float = 14f,
    val terrainConfig: SimplexTerrainConfig = SimplexTerrainConfig(),
    val placedObjects: List<PlacedWorldObject> = emptyList(),
    val lootBeacons: List<World3DLootBeacon> = emptyList(),
    val activeSplinePath: List<CameraSplineKeyframe> = emptyList(),
    val splineProgress: Float = 1f,
    val activeVideoPath: String? = null,
    val activeVideoStateHash: String? = null,
    val videoStreamStatus: String = "Idle • Procedural Skybox",
    val sculptHeightOffsets: Map<Pair<Int, Int>, Float> = emptyMap()
)

/**
 * Room Entity (`adventure_asset_cache`) added in `MIGRATION_25_26`.
 * Tracks SHA-256 indexed MP4 video map textures and procedural 3D assets on disk with LRU eviction.
 */
@Entity(
    tableName = "adventure_asset_cache",
    indices = [
        Index(value = ["chatId"]),
        Index(value = ["lastAccessedAt"]),
        Index(value = ["syncStatus"])
    ]
)
data class AdventureAssetCacheEntity(
    @PrimaryKey
    val stateHashSha256: String,
    val chatId: Long,
    val assetType: String, // VIDEO_TEXTURE_MP4, TERRAIN_SNAPSHOT
    val promptSummary: String,
    val localFilePath: String,
    val byteSize: Long,
    val durationMs: Long,
    val lastAccessedAt: Long = System.currentTimeMillis(),
    val syncStatus: String = "CACHED_LOCAL",
    val createdAt: Long = System.currentTimeMillis()
)

/**
 * Room Entity (`adventure_world_deltas`) added in `MIGRATION_25_26`.
 * Stores offline-first solo & co-op spatial edits (terrain sculpts, bridges, ruins, loot claims).
 */
@Entity(
    tableName = "adventure_world_deltas",
    indices = [
        Index(value = ["chatId"]),
        Index(value = ["realmId"]),
        Index(value = ["syncStatus"]),
        Index(value = ["createdAt"])
    ]
)
data class AdventureWorldDeltaEntity(
    @PrimaryKey
    val deltaId: String,
    val chatId: Long,
    val realmId: String? = null,
    val authorUid: String,
    val deltaType: String, // TERRAIN_SCULPT, PLACE_OBJECT, CLAIM_LOOT, BIOME_SHIFT, PLAYER_POSE
    val x: Float,
    val y: Float,
    val z: Float,
    val biomeSeed: Long,
    val payloadJson: String,
    val syncStatus: String = "PENDING",
    val createdAt: Long = System.currentTimeMillis()
)

/**
 * Room DAO for `adventure_asset_cache` (LRU video/asset cache) and `adventure_world_deltas` (multiplayer turn/spatial cache).
 */
@Dao
interface AdventureWorld3DDao {

    @Query("SELECT * FROM adventure_asset_cache WHERE chatId = :chatId ORDER BY lastAccessedAt DESC")
    fun observeAssetsForChat(chatId: Long): Flow<List<AdventureAssetCacheEntity>>

    @Query("SELECT * FROM adventure_asset_cache WHERE stateHashSha256 = :hash LIMIT 1")
    suspend fun getAssetByHashSync(hash: String): AdventureAssetCacheEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAsset(entity: AdventureAssetCacheEntity)

    @Query("UPDATE adventure_asset_cache SET lastAccessedAt = :accessedAt WHERE stateHashSha256 = :hash")
    suspend fun touchAssetAccess(hash: String, accessedAt: Long = System.currentTimeMillis())

    @Query("DELETE FROM adventure_asset_cache WHERE stateHashSha256 = :hash")
    suspend fun deleteAssetByHash(hash: String)

    @Query("SELECT * FROM adventure_asset_cache ORDER BY lastAccessedAt ASC")
    suspend fun getLeastRecentlyAccessedAssetsSync(): List<AdventureAssetCacheEntity>

    @Query("SELECT COALESCE(SUM(byteSize), 0) FROM adventure_asset_cache")
    suspend fun getTotalCachedBytesSync(): Long

    @Query("SELECT * FROM adventure_world_deltas WHERE chatId = :chatId ORDER BY createdAt ASC")
    fun observeDeltasForChat(chatId: Long): Flow<List<AdventureWorldDeltaEntity>>

    @Query("SELECT * FROM adventure_world_deltas WHERE realmId = :realmId ORDER BY createdAt ASC")
    fun observeDeltasForRealm(realmId: String): Flow<List<AdventureWorldDeltaEntity>>

    @Query("SELECT * FROM adventure_world_deltas WHERE chatId = :chatId ORDER BY createdAt ASC")
    suspend fun getDeltasForChatSync(chatId: Long): List<AdventureWorldDeltaEntity>

    @Query("SELECT * FROM adventure_world_deltas WHERE realmId = :realmId ORDER BY createdAt ASC")
    suspend fun getDeltasForRealmSync(realmId: String): List<AdventureWorldDeltaEntity>

    @Query("SELECT * FROM adventure_world_deltas WHERE syncStatus = 'PENDING' ORDER BY createdAt ASC")
    suspend fun getPendingSyncDeltasSync(): List<AdventureWorldDeltaEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertDelta(delta: AdventureWorldDeltaEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertDeltas(deltas: List<AdventureWorldDeltaEntity>)

    @Query("UPDATE adventure_world_deltas SET syncStatus = :status WHERE deltaId = :deltaId")
    suspend fun markDeltaSyncStatus(deltaId: String, status: String)
}
