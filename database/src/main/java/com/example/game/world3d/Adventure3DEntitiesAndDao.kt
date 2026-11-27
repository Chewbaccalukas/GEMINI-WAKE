package com.example.game.world3d

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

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
