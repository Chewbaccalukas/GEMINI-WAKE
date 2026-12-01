package com.example.voice

import android.content.Context
import com.example.data.firebase.FirestoreKeywordDictionaryRuleDoc
import com.example.data.firebase.FirestoreWakeWordDoc
import com.example.data.model.SyncStatus
import com.example.data.model.WakeWord
import com.example.data.repository.FirebaseSyncRepository
import com.example.data.repository.WakeWordRepository
import com.example.util.AppSettingsManager
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Locale

data class WakeAndKeywordSyncStatus(
    val isSyncing: Boolean = false,
    val lastSyncedAtMs: Long = 0L,
    val syncedWakeWordCount: Int = 0,
    val syncedKeywordRuleCount: Int = 0,
    val lastSyncSummary: String = "Ready for cloud sync",
    val lastError: String? = null
)

data class WakeWordTimestampMergeResult(
    val localUpserts: List<WakeWord>,
    val remoteUpserts: List<WakeWord>,
    val deletedRemoteDocIds: List<String>
)

data class KeywordDictionaryMergeResult(
    val mergedActiveRules: List<KeywordDictionaryRule>,
    val mergedTombstones: Map<String, Long>,
    val remotePushRules: List<KeywordDictionaryRule>
)

/**
 * Bidirectional Cloud Firestore synchronization engine (#8) for custom [WakeWord] entries
 * (`/users/{uid}/wake_words/{wakeWordId}`) and [KeywordDictionaryRule] items
 * (`/users/{uid}/keyword_dictionary/{ruleId}`).
 *
 * Uses automatic timestamp merge (`updatedAtMs` / `updatedAt`) on Google Sign-In and edits,
 * with deletion tombstones (`isDeleted`) so removed rules never resurrect across devices.
 */
object WakeAndKeywordCloudSyncEngine {

    private val syncScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val syncMutex = Mutex()
    private var debouncedSyncJob: Job? = null
    private var liveKeywordObserverJob: Job? = null
    private var liveObservedUid: String? = null

    private val _syncStatus = MutableStateFlow(WakeAndKeywordSyncStatus())
    val syncStatus: StateFlow<WakeAndKeywordSyncStatus> = _syncStatus.asStateFlow()

    fun mergeWakeWordsByTimestamp(
        local: List<WakeWord>,
        remoteDocs: List<FirestoreWakeWordDoc>
    ): WakeWordTimestampMergeResult {
        val localByRemoteKey = linkedMapOf<String, WakeWord>()
        val localByPhraseKey = linkedMapOf<String, WakeWord>()
        for (item in local) {
            val remoteKey = item.remoteId?.takeIf { it.isNotBlank() }
                ?: FirestoreWakeWordDoc.docIdForWakeWord(item.id)
            localByRemoteKey[remoteKey] = item
            val phraseKey = "${item.triggerType.name}|${item.phrase.trim().lowercase(Locale.US)}"
            localByPhraseKey[phraseKey] = item
        }

        val remoteByKey = linkedMapOf<String, FirestoreWakeWordDoc>()
        for (doc in remoteDocs) {
            val key = doc.id.ifBlank { FirestoreWakeWordDoc.docIdForWakeWord(doc.localWakeWordId) }
            remoteByKey[key] = doc
        }

        val localUpserts = mutableListOf<WakeWord>()
        val remoteUpserts = mutableListOf<WakeWord>()
        val deletedRemoteDocIds = mutableListOf<String>()
        val matchedRemoteKeys = mutableSetOf<String>()

        for (localItem in local) {
            val primaryRemoteKey = localItem.remoteId?.takeIf { it.isNotBlank() }
                ?: FirestoreWakeWordDoc.docIdForWakeWord(localItem.id)
            val phraseKey = "${localItem.triggerType.name}|${localItem.phrase.trim().lowercase(Locale.US)}"
            val remoteDoc = remoteByKey[primaryRemoteKey]
                ?: remoteDocs.firstOrNull { doc ->
                    "${doc.triggerType}|${doc.phrase.trim().lowercase(Locale.US)}" == phraseKey
                }

            if (remoteDoc == null) {
                if (!localItem.isDeleted) {
                    remoteUpserts.add(localItem)
                }
                continue
            }

            val resolvedDocId = remoteDoc.id.ifBlank { primaryRemoteKey }
            matchedRemoteKeys.add(resolvedDocId)
            val remoteWake = remoteDoc.toWakeWord()
            val remoteUpdatedAtMs = remoteDoc.updatedAt?.toDate()?.time
                ?: remoteDoc.createdAt?.toDate()?.time
                ?: remoteWake.updatedAt

            if (localItem.isDeleted) {
                if (localItem.updatedAt >= remoteUpdatedAtMs) {
                    deletedRemoteDocIds.add(resolvedDocId)
                } else {
                    localUpserts.add(
                        remoteWake.copy(
                            id = localItem.id,
                            remoteId = resolvedDocId,
                            isDeleted = false,
                            syncStatus = SyncStatus.SYNCED
                        )
                    )
                }
            } else if (remoteUpdatedAtMs > localItem.updatedAt && localItem.syncStatus == SyncStatus.SYNCED) {
                localUpserts.add(
                    remoteWake.copy(
                        id = localItem.id,
                        remoteId = resolvedDocId,
                        syncStatus = SyncStatus.SYNCED
                    )
                )
            } else if (remoteUpdatedAtMs > localItem.updatedAt && localItem.updatedAt <= 0L) {
                localUpserts.add(
                    remoteWake.copy(
                        id = localItem.id,
                        remoteId = resolvedDocId,
                        syncStatus = SyncStatus.SYNCED
                    )
                )
            } else if (remoteUpdatedAtMs > localItem.updatedAt + 1_500L) {
                localUpserts.add(
                    remoteWake.copy(
                        id = localItem.id,
                        remoteId = resolvedDocId,
                        syncStatus = SyncStatus.SYNCED
                    )
                )
            } else if (localItem.updatedAt > remoteUpdatedAtMs || localItem.syncStatus != SyncStatus.SYNCED) {
                remoteUpserts.add(localItem.copy(remoteId = resolvedDocId))
            }
        }

        for ((key, remoteDoc) in remoteByKey) {
            if (key in matchedRemoteKeys) continue
            val phraseKey = "${remoteDoc.triggerType}|${remoteDoc.phrase.trim().lowercase(Locale.US)}"
            val phraseCollision = localByPhraseKey[phraseKey]
            if (phraseCollision != null) continue
            val remoteWake = remoteDoc.toWakeWord()
            localUpserts.add(
                remoteWake.copy(
                    id = if (remoteWake.id > 0L) remoteWake.id else 0L,
                    remoteId = key,
                    syncStatus = SyncStatus.SYNCED
                )
            )
        }

        return WakeWordTimestampMergeResult(
            localUpserts = localUpserts,
            remoteUpserts = remoteUpserts,
            deletedRemoteDocIds = deletedRemoteDocIds.distinct()
        )
    }

    fun mergeKeywordRulesByTimestamp(
        localActive: List<KeywordDictionaryRule>,
        localTombstones: Map<String, Long>,
        remoteDocs: List<FirestoreKeywordDictionaryRuleDoc>
    ): KeywordDictionaryMergeResult {
        val localActiveById = localActive.associateBy {
            FirestoreKeywordDictionaryRuleDoc.sanitizeRuleId(it.id)
        }
        val remoteById = remoteDocs.associateBy { doc ->
            FirestoreKeywordDictionaryRuleDoc.sanitizeRuleId(doc.ruleId.ifBlank { doc.id })
        }

        val allIds = linkedSetOf<String>().apply {
            addAll(localActiveById.keys)
            addAll(localTombstones.keys.map { FirestoreKeywordDictionaryRuleDoc.sanitizeRuleId(it) })
            addAll(remoteById.keys)
        }

        val mergedActive = mutableListOf<KeywordDictionaryRule>()
        val mergedTombstones = linkedMapOf<String, Long>()
        val remotePushRules = mutableListOf<KeywordDictionaryRule>()

        for (safeId in allIds) {
            val localRule = localActiveById[safeId]
            val localTombstoneMs = localTombstones[safeId]
                ?: localTombstones.entries.firstOrNull {
                    FirestoreKeywordDictionaryRuleDoc.sanitizeRuleId(it.key) == safeId
                }?.value
            val remoteDoc = remoteById[safeId]
            val remoteRule = remoteDoc?.toRule()

            val localEffectiveUpdatedAt = maxOf(
                localRule?.updatedAtMs ?: -1L,
                localTombstoneMs ?: -1L
            )
            val localIsDeleted = (localTombstoneMs != null &&
                (localRule == null || localTombstoneMs >= localRule.updatedAtMs)) ||
                (localRule?.isDeleted == true)

            if (remoteRule == null) {
                if (localIsDeleted) {
                    val delTs = localEffectiveUpdatedAt.coerceAtLeast(System.currentTimeMillis())
                    mergedTombstones[safeId] = delTs
                    remotePushRules.add(
                        KeywordDictionaryRule(
                            id = safeId,
                            keyword = localRule?.keyword ?: "deleted",
                            createdAtMs = localRule?.createdAtMs ?: delTs,
                            updatedAtMs = delTs,
                            isDeleted = true
                        )
                    )
                } else if (localRule != null) {
                    val clean = localRule.copy(isDeleted = false)
                    mergedActive.add(clean)
                    remotePushRules.add(clean)
                }
                continue
            }

            val remoteUpdatedAt = remoteRule.updatedAtMs
            val useLocal = when {
                localEffectiveUpdatedAt < 0L -> false
                localEffectiveUpdatedAt > remoteUpdatedAt -> true
                remoteUpdatedAt > localEffectiveUpdatedAt -> false
                else -> !localIsDeleted && remoteRule.isDeleted
            }

            if (useLocal) {
                if (localIsDeleted) {
                    val delTs = localEffectiveUpdatedAt.coerceAtLeast(System.currentTimeMillis())
                    mergedTombstones[safeId] = delTs
                    remotePushRules.add(
                        KeywordDictionaryRule(
                            id = safeId,
                            keyword = (localRule?.keyword ?: remoteRule.keyword).ifBlank { "deleted" },
                            aliases = localRule?.aliases ?: remoteRule.aliases,
                            matchMode = localRule?.matchMode ?: remoteRule.matchMode,
                            targetType = localRule?.targetType ?: remoteRule.targetType,
                            targetChatId = localRule?.targetChatId ?: remoteRule.targetChatId,
                            targetChatTitle = localRule?.targetChatTitle ?: remoteRule.targetChatTitle,
                            targetTurnId = localRule?.targetTurnId ?: remoteRule.targetTurnId,
                            functionType = localRule?.functionType ?: remoteRule.functionType,
                            starterPrompt = localRule?.starterPrompt ?: remoteRule.starterPrompt,
                            requiresConfirmation = localRule?.requiresConfirmation ?: remoteRule.requiresConfirmation,
                            isEnabled = localRule?.isEnabled ?: remoteRule.isEnabled,
                            hitCount = maxOf(localRule?.hitCount ?: 0, remoteRule.hitCount),
                            lastTriggeredAtMs = maxOf(localRule?.lastTriggeredAtMs ?: 0L, remoteRule.lastTriggeredAtMs),
                            createdAtMs = remoteRule.createdAtMs.takeIf { it > 0L } ?: (localRule?.createdAtMs ?: delTs),
                            updatedAtMs = delTs,
                            isDeleted = true
                        )
                    )
                } else if (localRule != null) {
                    val mergedHits = maxOf(localRule.hitCount, remoteRule.hitCount)
                    val mergedLastHit = maxOf(localRule.lastTriggeredAtMs, remoteRule.lastTriggeredAtMs)
                    val winning = localRule.copy(
                        id = safeId,
                        hitCount = mergedHits,
                        lastTriggeredAtMs = mergedLastHit,
                        createdAtMs = remoteRule.createdAtMs.takeIf { it > 0L } ?: localRule.createdAtMs,
                        isDeleted = false
                    )
                    mergedActive.add(winning)
                    remotePushRules.add(winning)
                }
            } else {
                if (remoteRule.isDeleted) {
                    mergedTombstones[safeId] = remoteRule.updatedAtMs
                } else {
                    val mergedHits = maxOf(remoteRule.hitCount, localRule?.hitCount ?: 0)
                    val mergedLastHit = maxOf(remoteRule.lastTriggeredAtMs, localRule?.lastTriggeredAtMs ?: 0L)
                    val winning = remoteRule.copy(
                        id = safeId,
                        hitCount = mergedHits,
                        lastTriggeredAtMs = mergedLastHit,
                        isDeleted = false
                    )
                    mergedActive.add(winning)
                }
            }
        }

        mergedActive.sortByDescending { it.updatedAtMs }
        return KeywordDictionaryMergeResult(
            mergedActiveRules = mergedActive,
            mergedTombstones = mergedTombstones,
            remotePushRules = remotePushRules
        )
    }

    fun scheduleSyncAfterLocalEdit(
        context: Context,
        wakeWordRepository: WakeWordRepository? = null,
        reason: String = "local_edit"
    ) {
        val appCtx = context.applicationContext ?: context
        val uid = runCatching { Firebase.auth.currentUser?.uid }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: return
        debouncedSyncJob?.cancel()
        debouncedSyncJob = syncScope.launch {
            delay(1_000L)
            syncAllForUser(
                context = appCtx,
                userId = uid,
                wakeWordRepository = wakeWordRepository,
                triggerReason = reason
            )
        }
    }

    fun startLiveKeywordDictionaryObserver(context: Context, userId: String) {
        val cleanUid = userId.trim()
        if (cleanUid.isBlank()) return
        if (liveObservedUid == cleanUid && liveKeywordObserverJob?.isActive == true) return
        val appCtx = context.applicationContext ?: context
        liveObservedUid = cleanUid
        liveKeywordObserverJob?.cancel()
        liveKeywordObserverJob = syncScope.launch {
            runCatching {
                val repo = FirebaseSyncRepository(appCtx)
                repo.observeKeywordDictionaryRules(cleanUid).collect { remoteDocs ->
                    val merge = mergeKeywordRulesByTimestamp(
                        localActive = AppSettingsManager.getKeywordDictionaryRules(appCtx),
                        localTombstones = AppSettingsManager.getKeywordDictionaryTombstones(appCtx),
                        remoteDocs = remoteDocs
                    )
                    AppSettingsManager.replaceMergedKeywordDictionaryState(
                        context = appCtx,
                        activeRules = merge.mergedActiveRules,
                        tombstones = merge.mergedTombstones
                    )
                }
            }.onFailure { err ->
                if (err is CancellationException) throw err
                _syncStatus.value = _syncStatus.value.copy(lastError = err.message)
            }
        }
    }

    fun stopLiveObservers() {
        liveKeywordObserverJob?.cancel()
        liveKeywordObserverJob = null
        liveObservedUid = null
    }

    fun clearSyncErrorState() {
        val cur = _syncStatus.value
        if (!cur.lastError.isNullOrBlank()) {
            _syncStatus.value = cur.copy(
                lastError = null,
                lastSyncSummary = "Sync error auto-reset • Ready"
            )
        }
    }

    suspend fun syncAllForUser(
        context: Context,
        userId: String,
        wakeWordRepository: WakeWordRepository? = null,
        triggerReason: String = "sign_in"
    ): WakeAndKeywordSyncStatus {
        val appCtx = context.applicationContext ?: context
        val cleanUid = userId.trim()
        if (cleanUid.isBlank()) {
            com.example.util.RoomFirestoreSyncHistoryManager.recordSyncEvent(
                context = appCtx,
                operation = "WAKE_KEYWORD_CLOUD_SYNC",
                docPath = "users/(signed_out)/wake_words",
                outcome = com.example.util.RoomFirestoreSyncOutcome.DEFERRED_AUTH,
                latencyMs = 0L,
                summary = "Deferred wake-word & dictionary sync ($triggerReason)"
            )
            return WakeAndKeywordSyncStatus(
                isSyncing = false,
                lastSyncSummary = "Sign in with Google to sync across devices",
                lastError = "Not signed in"
            ).also { _syncStatus.value = it }
        }
        val isManualTrigger = triggerReason.contains("manual", ignoreCase = true) ||
            triggerReason.contains("widget", ignoreCase = true) ||
            triggerReason.contains("diagnostics", ignoreCase = true)
        if (!isManualTrigger && BatterySaverMonitorWorker.isLowBatterySyncBlocked(appCtx)) {
            com.example.util.RoomFirestoreSyncHistoryManager.recordSyncEvent(
                context = appCtx,
                operation = "WAKE_KEYWORD_CLOUD_SYNC",
                docPath = "users/$cleanUid/wake_words",
                outcome = com.example.util.RoomFirestoreSyncOutcome.OFFLINE_QUEUED,
                latencyMs = 0L,
                summary = "Sync paused for low battery ($triggerReason) — toggle manual sync on Home Widget to override"
            )
            return WakeAndKeywordSyncStatus(
                isSyncing = false,
                lastSyncSummary = "Paused for low battery (toggle manual sync on widget to override)"
            ).also { _syncStatus.value = it }
        }
        return syncMutex.withLock {
            val startedMs = System.currentTimeMillis()
            _syncStatus.value = _syncStatus.value.copy(
                isSyncing = true,
                lastError = null,
                lastSyncSummary = "Merging wake words & keyword dictionary..."
            )
            try {
                val repo = FirebaseSyncRepository(appCtx)
                var mergedWakeCount = 0

                if (wakeWordRepository != null) {
                    val localWake = wakeWordRepository.getAllWakeWordsSync()
                    val remoteWakeDocs = repo.fetchWakeWordsOnce(cleanUid)
                    val wakeMerge = mergeWakeWordsByTimestamp(localWake, remoteWakeDocs)
                    wakeMerge.localUpserts.forEach { remoteItem ->
                        wakeWordRepository.upsertRemoteWakeWord(
                            remoteItem.copy(
                                userId = cleanUid,
                                syncStatus = SyncStatus.SYNCED,
                                lastSyncedAt = System.currentTimeMillis()
                            )
                        )
                    }
                    wakeMerge.remoteUpserts.forEach { localItem ->
                        val docId = repo.upsertWakeWord(cleanUid, localItem)
                        if (localItem.id > 0L) {
                            wakeWordRepository.markWakeWordSynced(
                                id = localItem.id,
                                remoteId = docId,
                                userId = cleanUid,
                                syncedAt = System.currentTimeMillis()
                            )
                        }
                    }
                    wakeMerge.deletedRemoteDocIds.forEach { docId ->
                        runCatching { repo.deleteWakeWordByDocId(cleanUid, docId) }
                    }
                    mergedWakeCount = wakeWordRepository.getAllWakeWordsSync().count { !it.isDeleted }
                }

                val remoteRules = repo.fetchKeywordDictionaryRulesOnce(cleanUid)
                val localActive = AppSettingsManager.getKeywordDictionaryRules(appCtx)
                val localTombstones = AppSettingsManager.getKeywordDictionaryTombstones(appCtx)
                val dictMerge = mergeKeywordRulesByTimestamp(
                    localActive = localActive,
                    localTombstones = localTombstones,
                    remoteDocs = remoteRules
                )
                AppSettingsManager.replaceMergedKeywordDictionaryState(
                    context = appCtx,
                    activeRules = dictMerge.mergedActiveRules,
                    tombstones = dictMerge.mergedTombstones
                )
                dictMerge.remotePushRules.forEach { ruleToPush ->
                    repo.upsertKeywordDictionaryRule(cleanUid, ruleToPush)
                }

                startLiveKeywordDictionaryObserver(appCtx, cleanUid)

                val now = System.currentTimeMillis()
                val elapsed = (now - startedMs).coerceAtLeast(1L)
                val summaryText = "Synced $mergedWakeCount wake words & ${dictMerge.mergedActiveRules.size} rules ($triggerReason)"
                com.example.util.RoomFirestoreSyncHistoryManager.recordSyncEvent(
                    context = appCtx,
                    operation = "WAKE_KEYWORD_CLOUD_SYNC",
                    docPath = "users/$cleanUid/wake_words",
                    outcome = com.example.util.RoomFirestoreSyncOutcome.SYNCED,
                    latencyMs = elapsed,
                    summary = summaryText,
                    timestampMs = now
                )
                WakeAndKeywordSyncStatus(
                    isSyncing = false,
                    lastSyncedAtMs = now,
                    syncedWakeWordCount = mergedWakeCount,
                    syncedKeywordRuleCount = dictMerge.mergedActiveRules.size,
                    lastSyncSummary = summaryText,
                    lastError = null
                ).also { _syncStatus.value = it }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val now = System.currentTimeMillis()
                val elapsed = (now - startedMs).coerceAtLeast(1L)
                com.example.util.RoomFirestoreSyncHistoryManager.recordSyncEvent(
                    context = appCtx,
                    operation = "WAKE_KEYWORD_CLOUD_SYNC",
                    docPath = "users/$cleanUid/wake_words",
                    outcome = com.example.util.RoomFirestoreSyncOutcome.FAILED,
                    latencyMs = elapsed,
                    summary = "Wake-word & dictionary sync failed ($triggerReason)",
                    errorMessage = e.message ?: "Sync failed",
                    timestampMs = now
                )
                WakeAndKeywordSyncStatus(
                    isSyncing = false,
                    lastSyncedAtMs = _syncStatus.value.lastSyncedAtMs,
                    syncedWakeWordCount = _syncStatus.value.syncedWakeWordCount,
                    syncedKeywordRuleCount = _syncStatus.value.syncedKeywordRuleCount,
                    lastSyncSummary = "Cloud sync paused: ${e.message ?: "Network error"}",
                    lastError = e.message ?: "Sync failed"
                ).also { _syncStatus.value = it }
            }
        }
    }
}
