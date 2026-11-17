package com.example.game.world3d

import android.content.Context
import android.util.Log
import com.example.R
import com.example.data.db.AppDatabase
import com.example.util.AppSettingsManager
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.SetOptions
import com.google.firebase.firestore.snapshots
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * In-memory + Room (`adventure_world_deltas`) + Cloud Firestore real-time co-op cache (`AdventureMultiplayerCache`).
 *
 * Reuses the main app's `GoogleAuthManager` (`FirebaseAuth`), named Firestore database
 * (`R.string.firestore_database_id`), and `AppSettingsManager.isStealthModeEnabled` privacy controls.
 *
 * Supports both:
 * 1. **Solo Per-Chat World Deltas**: `/users/{userId}/chats/{chatId}/world_deltas/{deltaId}`
 * 2. **Shared Party Realms (Co-Op)**: `/adventure_realms/{realmId}` and
 *    `/adventure_realms/{realmId}/world_deltas/{deltaId}` (with denormalized `memberUids`).
 */
class AdventureMultiplayerCache(
    context: Context,
    private val daoOverride: AdventureWorld3DDao? = null,
    private val firestoreOverride: FirebaseFirestore? = null,
    private val authOverride: FirebaseAuth? = null,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
) {
    private val appContext = context.applicationContext
    private val dao: AdventureWorld3DDao by lazy {
        daoOverride ?: AppDatabase.getDatabase(appContext).adventureWorld3DDao()
    }

    private fun resolveFirestore(): FirebaseFirestore? = runCatching {
        firestoreOverride ?: FirebaseFirestore.getInstance(
            appContext.getString(R.string.firestore_database_id)
        )
    }.getOrNull()

    private fun resolveAuth(): FirebaseAuth? = runCatching {
        authOverride ?: FirebaseAuth.getInstance()
    }.getOrNull()

    private val _worldState = MutableStateFlow(
        buildStarter3DState(chatId = 1L)
    )
    val worldState: StateFlow<AdventureWorld3DState> = _worldState.asStateFlow()

    private val _recentDeltas = MutableStateFlow<List<AdventureWorldDeltaEntity>>(emptyList())
    val recentDeltas: StateFlow<List<AdventureWorldDeltaEntity>> = _recentDeltas.asStateFlow()

    private var activeFirestoreListenerJob: Job? = null

    fun buildStarter3DState(chatId: Long): AdventureWorld3DState {
        val starterGenerated = AdventureWorldBuilderTool.generateWorldFromLoreAndAction(
            biomeTheme = "astral_frontier",
            playerAction = "awaken astral beacon",
            explicitSeed = 20260520L + chatId
        )
        return AdventureWorld3DState(
            chatId = chatId,
            terrainConfig = starterGenerated.terrainConfig,
            placedObjects = starterGenerated.placedObjects,
            lootBeacons = starterGenerated.lootBeacons,
            activeSplinePath = starterGenerated.cameraSpline,
            splineProgress = 1f
        )
    }

    /**
     * Loads cached Room deltas for [chatId] (and optional [realmId]) and attaches a real-time
     * Firestore snapshot listener when signed in and not in Stealth Mode.
     */
    fun bindToChatOrRealm(chatId: Long, realmId: String? = null) {
        scope.launch(Dispatchers.IO) {
            val base = buildStarter3DState(chatId).copy(
                activeRealmId = realmId?.takeIf { it.isNotBlank() },
                cameraMode = _worldState.value.cameraMode,
                fpsCap = _worldState.value.fpsCap,
                isSplitPaneVisible = _worldState.value.isSplitPaneVisible,
                isFloatingHudVisible = _worldState.value.isFloatingHudVisible
            )
            val storedDeltas = if (!realmId.isNullOrBlank()) {
                dao.getDeltasForRealmSync(realmId)
            } else {
                dao.getDeltasForChatSync(chatId)
            }
            _recentDeltas.value = storedDeltas
            _worldState.value = foldDeltasIntoState(base, storedDeltas)

            startRealtimeFirestoreListener(chatId, realmId)
        }
    }

    fun updateCameraMode(mode: AdventureCameraMode) {
        _worldState.update { it.copy(cameraMode = mode) }
    }

    fun updateFpsCap(cap: RenderFpsCap) {
        _worldState.update { it.copy(fpsCap = cap) }
    }

    fun setAutoNavigateSplines(enabled: Boolean) {
        _worldState.update { it.copy(autoNavigateSplines = enabled) }
    }

    fun setSplitPaneVisible(visible: Boolean) {
        _worldState.update { it.copy(isSplitPaneVisible = visible) }
    }

    fun setFloatingHudVisible(visible: Boolean) {
        _worldState.update { it.copy(isFloatingHudVisible = visible) }
    }

    fun updateCameraAnglesAndZoom(yawDeltaDeg: Float, pitchDeltaDeg: Float, zoomFactor: Float = 1f) {
        _worldState.update { cur ->
            cur.copy(
                playerYawDeg = (cur.playerYawDeg + yawDeltaDeg) % 360f,
                playerPitchDeg = (cur.playerPitchDeg + pitchDeltaDeg).coerceIn(-80f, 75f),
                orbitDistance = (cur.orbitDistance * zoomFactor).coerceIn(5f, 42f)
            )
        }
    }

    fun movePlayerPlanar(forwardStep: Float, strafeStep: Float) {
        _worldState.update { cur ->
            val rad = Math.toRadians(cur.playerYawDeg.toDouble())
            val nx = (cur.playerX + Math.sin(rad).toFloat() * forwardStep - Math.cos(rad).toFloat() * strafeStep)
                .coerceIn(-26f, 26f)
            val nz = (cur.playerZ + Math.cos(rad).toFloat() * forwardStep + Math.sin(rad).toFloat() * strafeStep)
                .coerceIn(-26f, 26f)
            val ny = SimplexTerrainAndSplineEngine.sampleHeight(nx, nz, cur.terrainConfig, cur.sculptHeightOffsets) + 1.6f
            cur.copy(playerX = nx, playerY = ny, playerZ = nz)
        }
    }

    fun applySplineKeyframes(keyframes: List<CameraSplineKeyframe>) {
        if (keyframes.isEmpty()) return
        _worldState.update {
            it.copy(
                activeSplinePath = keyframes,
                splineProgress = 0f
            )
        }
    }

    fun updateSplineProgress(progress: Float) {
        _worldState.update { it.copy(splineProgress = progress.coerceIn(0f, 1f)) }
    }

    fun updateActiveVideoAsset(mp4Path: String?, stateHash: String?, statusText: String) {
        _worldState.update {
            it.copy(
                activeVideoPath = mp4Path ?: it.activeVideoPath,
                activeVideoStateHash = stateHash ?: it.activeVideoStateHash,
                videoStreamStatus = statusText
            )
        }
    }

    /**
     * Creates or joins a shared co-op party realm (`/adventure_realms/{realmId}`) when authenticated.
     */
    suspend fun createOrJoinPartyRealm(realmCode: String, chatId: Long): Boolean = withContext(Dispatchers.IO) {
        val cleanId = realmCode.trim().replace(Regex("[^a-zA-Z0-9_\\-]"), "_").take(64)
        if (cleanId.isBlank()) return@withContext false

        _worldState.update { it.copy(activeRealmId = cleanId) }
        val user = resolveAuth()?.currentUser
        val fs = resolveFirestore()
        val stealth = AppSettingsManager.isStealthModeEnabled(appContext)
        if (user == null || fs == null || stealth) {
            bindToChatOrRealm(chatId, cleanId)
            return@withContext true
        }

        val realmRef = fs.collection(COLLECTION_ADVENTURE_REALMS).document(cleanId)
        try {
            val existing = realmRef.get().await()
            if (!existing.exists()) {
                val createMap = mapOf(
                    "realmId" to cleanId,
                    "hostUid" to user.uid,
                    "title" to "Co-Op Realm $cleanId",
                    "biomeSeed" to _worldState.value.terrainConfig.seed,
                    "memberUids" to listOf(user.uid),
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                realmRef.set(createMap).await()
            } else {
                @Suppress("UNCHECKED_CAST")
                val currentMembers = (existing.get("memberUids") as? List<String>).orEmpty()
                if (user.uid !in currentMembers && currentMembers.size < 16) {
                    realmRef.update(
                        mapOf(
                            "memberUids" to (currentMembers + user.uid).distinct(),
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    ).await()
                }
            }
            bindToChatOrRealm(chatId, cleanId)
            true
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            handleFirestoreError(e, "JOIN_OR_CREATE", "adventure_realms/$cleanId", user.uid)
            false
        }
    }

    /**
     * Records a local terrain sculpt, structure placement, or loot claim in Room + memory immediately,
     * syncs to Firestore (solo or co-op realm) when online/signed-in, and emits to [AdventureVideoStreamBridge].
     */
    suspend fun recordAndSyncDelta(
        delta: AdventureWorldDeltaEntity,
        narrativeDescription: String = ""
    ): AdventureWorldDeltaEntity = withContext(Dispatchers.IO) {
        val currentUid = resolveAuth()?.currentUser?.uid ?: delta.authorUid.ifBlank { "local_player" }
        val normalized = delta.copy(
            authorUid = currentUid,
            realmId = delta.realmId ?: _worldState.value.activeRealmId
        )
        dao.upsertDelta(normalized)

        val updatedList = (_recentDeltas.value.filterNot { it.deltaId == normalized.deltaId } + normalized)
            .sortedBy { it.createdAt }
        _recentDeltas.value = updatedList
        _worldState.update { foldDeltasIntoState(it, listOf(normalized)) }

        if (narrativeDescription.isNotBlank()) {
            AdventureVideoStreamBridge.getInstance(appContext).dispatchOutboundEventAsync(
                OutboundWorldEvent.TerrainOrObjectEdit(
                    chatId = normalized.chatId,
                    realmId = normalized.realmId,
                    delta = normalized,
                    narrativeDescription = narrativeDescription
                )
            )
        }

        pushDeltaToFirestoreIfAuthenticated(normalized)
        normalized
    }

    /**
     * Convenience helper for S-Pen / touch world-builder edits (sculpt terrain, build bridge, excavate ruin, claim loot).
     */
    suspend fun applyInteractiveSpatialEdit(
        chatId: Long,
        actionType: String,
        worldX: Float,
        worldY: Float,
        worldZ: Float,
        lootBeaconToClaim: World3DLootBeacon? = null
    ): AdventureWorldDeltaEntity {
        val seed = _worldState.value.terrainConfig.seed
        val deltaId = "delta_${UUID.randomUUID().toString().replace("-", "").take(16)}"
        val (resolvedDeltaType, payloadJson, narrative) = when (actionType.uppercase()) {
            "CLAIM_LOOT" -> {
                val beacon = lootBeaconToClaim ?: _worldState.value.lootBeacons.firstOrNull { !it.isClaimed }
                val p = JSONObject().apply {
                    put("beaconId", beacon?.beaconId ?: "none")
                    beacon?.item?.let { put("item", it.toJson()) }
                }
                Triple(
                    "CLAIM_LOOT",
                    p.toString(),
                    "I claimed the ${beacon?.item?.name ?: "frontier relic"} at (${worldX.toInt()}, ${worldZ.toInt()})."
                )
            }
            "BUILD_BRIDGE" -> {
                val obj = PlacedWorldObject(
                    objectId = "bridge_${System.currentTimeMillis() % 100_000}",
                    archetype = "BRIDGE",
                    label = "Constructed Span",
                    x = worldX,
                    y = worldY,
                    z = worldZ,
                    scale = 1.2f,
                    colorHex = "#38BDF8"
                )
                Triple(
                    "PLACE_OBJECT",
                    JSONObject().put("placedObject", obj.toJson()).toString(),
                    "I constructed a tactical bridge across (${worldX.toInt()}, ${worldZ.toInt()}) in the 3D world."
                )
            }
            "EXCAVATE_RUIN" -> {
                val p = JSONObject().apply {
                    put("cellX", kotlin.math.floor(worldX / 2f).toInt())
                    put("cellZ", kotlin.math.floor(worldZ / 2f).toInt())
                    put("heightDelta", -1.4)
                }
                Triple(
                    "TERRAIN_SCULPT",
                    p.toString(),
                    "I excavated the terrain ruins at (${worldX.toInt()}, ${worldZ.toInt()}), lowering the chamber floor."
                )
            }
            else -> {
                val p = JSONObject().apply {
                    put("cellX", kotlin.math.floor(worldX / 2f).toInt())
                    put("cellZ", kotlin.math.floor(worldZ / 2f).toInt())
                    put("heightDelta", 1.5)
                }
                Triple(
                    "TERRAIN_SCULPT",
                    p.toString(),
                    "I raised an earthen rampart at (${worldX.toInt()}, ${worldZ.toInt()}) in the 3D viewport."
                )
            }
        }

        val entity = AdventureWorldDeltaEntity(
            deltaId = deltaId,
            chatId = chatId,
            realmId = _worldState.value.activeRealmId,
            authorUid = resolveAuth()?.currentUser?.uid ?: "local_player",
            deltaType = resolvedDeltaType,
            x = worldX,
            y = worldY,
            z = worldZ,
            biomeSeed = seed,
            payloadJson = payloadJson,
            syncStatus = "PENDING"
        )
        return recordAndSyncDelta(entity, narrativeDescription = narrative)
    }

    private suspend fun pushDeltaToFirestoreIfAuthenticated(delta: AdventureWorldDeltaEntity) {
        val user = resolveAuth()?.currentUser ?: return
        val fs = resolveFirestore() ?: return
        if (AppSettingsManager.isStealthModeEnabled(appContext)) return

        try {
            val realmId = delta.realmId?.takeIf { it.isNotBlank() }
            if (realmId != null) {
                val realmSnap = fs.collection(COLLECTION_ADVENTURE_REALMS).document(realmId).get().await()
                @Suppress("UNCHECKED_CAST")
                val members = ((realmSnap.get("memberUids") as? List<String>).orEmpty() + user.uid).distinct()
                val docRef = fs.collection(COLLECTION_ADVENTURE_REALMS)
                    .document(realmId)
                    .collection(SUBCOLLECTION_WORLD_DELTAS)
                    .document(delta.deltaId)
                val map = mapOf(
                    "deltaId" to delta.deltaId,
                    "realmId" to realmId,
                    "chatId" to delta.chatId,
                    "authorUid" to user.uid,
                    "memberUids" to members,
                    "deltaType" to delta.deltaType,
                    "x" to delta.x.toDouble(),
                    "y" to delta.y.toDouble(),
                    "z" to delta.z.toDouble(),
                    "biomeSeed" to delta.biomeSeed,
                    "payloadJson" to delta.payloadJson.take(12_000),
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                docRef.set(map, SetOptions.merge()).await()
            } else {
                val chatDocId = "chat_${delta.chatId.coerceAtLeast(1L)}"
                val docRef = fs.collection("users")
                    .document(user.uid)
                    .collection("chats")
                    .document(chatDocId)
                    .collection(SUBCOLLECTION_WORLD_DELTAS)
                    .document(delta.deltaId)
                val map = mapOf(
                    "deltaId" to delta.deltaId,
                    "userId" to user.uid,
                    "chatId" to delta.chatId,
                    "authorUid" to user.uid,
                    "deltaType" to delta.deltaType,
                    "x" to delta.x.toDouble(),
                    "y" to delta.y.toDouble(),
                    "z" to delta.z.toDouble(),
                    "biomeSeed" to delta.biomeSeed,
                    "payloadJson" to delta.payloadJson.take(12_000),
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                docRef.set(map, SetOptions.merge()).await()
            }
            dao.markDeltaSyncStatus(delta.deltaId, "SYNCED")
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            handleFirestoreError(
                error = e,
                operationType = "CREATE_DELTA",
                path = delta.realmId?.let { "adventure_realms/$it/world_deltas/${delta.deltaId}" }
                    ?: "users/${user.uid}/chats/chat_${delta.chatId}/world_deltas/${delta.deltaId}",
                uid = user.uid
            )
        }
    }

    private fun startRealtimeFirestoreListener(chatId: Long, realmId: String?) {
        activeFirestoreListenerJob?.cancel()
        val user = resolveAuth()?.currentUser ?: return
        val fs = resolveFirestore() ?: return
        if (AppSettingsManager.isStealthModeEnabled(appContext)) return

        activeFirestoreListenerJob = scope.launch(Dispatchers.IO) {
            val query = if (!realmId.isNullOrBlank()) {
                fs.collection(COLLECTION_ADVENTURE_REALMS)
                    .document(realmId)
                    .collection(SUBCOLLECTION_WORLD_DELTAS)
                    .whereArrayContains("memberUids", user.uid)
            } else {
                fs.collection("users")
                    .document(user.uid)
                    .collection("chats")
                    .document("chat_${chatId.coerceAtLeast(1L)}")
                    .collection(SUBCOLLECTION_WORLD_DELTAS)
            }

            query.snapshots()
                .catch { e ->
                    handleFirestoreError(e, "LISTEN_DELTAS", realmId ?: "chat_$chatId", user.uid)
                }
                .collect { snap ->
                    val remoteEntities = snap.documents.mapNotNull { doc ->
                        val dId = doc.getString("deltaId") ?: doc.id
                        AdventureWorldDeltaEntity(
                            deltaId = dId,
                            chatId = doc.getLong("chatId") ?: chatId,
                            realmId = doc.getString("realmId"),
                            authorUid = doc.getString("authorUid") ?: user.uid,
                            deltaType = doc.getString("deltaType") ?: "TERRAIN_SCULPT",
                            x = (doc.getDouble("x") ?: 0.0).toFloat(),
                            y = (doc.getDouble("y") ?: 0.0).toFloat(),
                            z = (doc.getDouble("z") ?: 0.0).toFloat(),
                            biomeSeed = doc.getLong("biomeSeed") ?: 20260520L,
                            payloadJson = doc.getString("payloadJson").orEmpty(),
                            syncStatus = "SYNCED"
                        )
                    }
                    if (remoteEntities.isNotEmpty()) {
                        dao.upsertDeltas(remoteEntities)
                        val merged = (_recentDeltas.value + remoteEntities)
                            .associateBy { it.deltaId }
                            .values
                            .sortedBy { it.createdAt }
                        _recentDeltas.value = merged
                        _worldState.update { cur ->
                            foldDeltasIntoState(buildStarter3DState(chatId).copy(
                                activeRealmId = cur.activeRealmId,
                                cameraMode = cur.cameraMode,
                                fpsCap = cur.fpsCap,
                                autoNavigateSplines = cur.autoNavigateSplines,
                                isSplitPaneVisible = cur.isSplitPaneVisible,
                                isFloatingHudVisible = cur.isFloatingHudVisible,
                                activeVideoPath = cur.activeVideoPath,
                                activeVideoStateHash = cur.activeVideoStateHash,
                                videoStreamStatus = cur.videoStreamStatus
                            ), merged)
                        }
                    }
                }
        }
    }

    /**
     * Deterministically folds ordered [AdventureWorldDeltaEntity] mutations into [AdventureWorld3DState].
     */
    fun foldDeltasIntoState(
        initial: AdventureWorld3DState,
        deltas: List<AdventureWorldDeltaEntity>
    ): AdventureWorld3DState {
        var cur = initial
        for (d in deltas) {
            runCatching {
                val json = if (d.payloadJson.isNotBlank()) JSONObject(d.payloadJson) else JSONObject()
                when (d.deltaType.uppercase()) {
                    "TERRAIN_SCULPT" -> {
                        val cx = json.optInt("cellX", kotlin.math.floor(d.x / 2f).toInt())
                        val cz = json.optInt("cellZ", kotlin.math.floor(d.z / 2f).toInt())
                        val dh = json.optDouble("heightDelta", 1.2).toFloat()
                        val nextMap = cur.sculptHeightOffsets.toMutableMap()
                        val key = Pair(cx, cz)
                        nextMap[key] = ((nextMap[key] ?: 0f) + dh).coerceIn(-6f, 8f)
                        cur = cur.copy(sculptHeightOffsets = nextMap)
                    }
                    "PLACE_OBJECT" -> {
                        val objJson = json.optJSONObject("placedObject")
                        if (objJson != null) {
                            val obj = PlacedWorldObject.fromJson(objJson)
                            val dedup = cur.placedObjects.filterNot { it.objectId == obj.objectId } + obj
                            cur = cur.copy(placedObjects = dedup)
                        }
                    }
                    "CLAIM_LOOT" -> {
                        val beaconId = json.optString("beaconId", "")
                        if (beaconId.isNotBlank()) {
                            cur = cur.copy(
                                lootBeacons = cur.lootBeacons.map { b ->
                                    if (b.beaconId == beaconId) {
                                        b.copy(isClaimed = true, claimedByUid = d.authorUid)
                                    } else b
                                }
                            )
                        }
                    }
                    "BIOME_SHIFT" -> {
                        val nextTerrain = json.optJSONObject("terrainConfig")
                            ?.let { SimplexTerrainConfig.fromJson(it) }
                            ?: cur.terrainConfig.copy(seed = d.biomeSeed)
                        val objsArr = json.optJSONArray("placedObjects")
                        val nextObjs = if (objsArr != null) {
                            buildList {
                                for (i in 0 until objsArr.length()) {
                                    objsArr.optJSONObject(i)?.let { add(PlacedWorldObject.fromJson(it)) }
                                }
                            }
                        } else cur.placedObjects
                        val beaconsArr = json.optJSONArray("lootBeacons")
                        val nextBeacons = if (beaconsArr != null) {
                            buildList {
                                for (i in 0 until beaconsArr.length()) {
                                    beaconsArr.optJSONObject(i)?.let { add(World3DLootBeacon.fromJson(it)) }
                                }
                            }
                        } else cur.lootBeacons
                        val splineArr = CameraSplineKeyframe.parseListFromJsonArray(json.optJSONArray("cameraSpline"))
                        cur = cur.copy(
                            terrainConfig = nextTerrain,
                            placedObjects = nextObjs,
                            lootBeacons = nextBeacons,
                            activeSplinePath = if (splineArr.isNotEmpty()) splineArr else cur.activeSplinePath,
                            splineProgress = if (splineArr.isNotEmpty()) 0f else cur.splineProgress
                        )
                    }
                }
            }
        }
        return cur
    }

    private fun handleFirestoreError(
        error: Throwable,
        operationType: String,
        path: String,
        uid: String
    ) {
        val errJson = JSONObject()
            .put("operationType", operationType)
            .put("path", path)
            .put("currentUid", uid)
            .put("message", error.message ?: error.javaClass.simpleName)
        Log.w(TAG, "FirestoreErrorInfo: $errJson")
    }

    companion object {
        private const val TAG = "AdventureCoOpCache"
        const val COLLECTION_ADVENTURE_REALMS = "adventure_realms"
        const val SUBCOLLECTION_WORLD_DELTAS = "world_deltas"

        @Volatile
        private var INSTANCE: AdventureMultiplayerCache? = null

        fun getInstance(context: Context): AdventureMultiplayerCache {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: AdventureMultiplayerCache(context.applicationContext).also { INSTANCE = it }
            }
        }
    }
}
