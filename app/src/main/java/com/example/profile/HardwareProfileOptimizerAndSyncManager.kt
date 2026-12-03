package com.example.profile

import android.content.Context
import android.content.res.Configuration
import android.os.SystemClock
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.R
import com.example.ui.auth.GoogleAuthManager
import com.example.util.AppSettingsManager
import com.google.firebase.Firebase
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Source
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

private const val TAG = "HardwareProfileSyncMgr"

val Context.deviceProfilesDataStore: DataStore<Preferences> by preferencesDataStore(
    name = HardwareProfileOptimizerAndSyncManager.DATASTORE_NAME
)

data class PendingOfflineApplyPrompt(
    val proposedParameters: DeviceProfileParameters,
    val changeSummary: String,
    val reasonMessage: String = "Cloud sync unavailable — apply locally only or cancel?"
)

data class LivePostureState(
    val isLandscape: Boolean = false,
    val hasHardwareKeyboard: Boolean = false,
    val smallestScreenWidthDp: Int = 412
)

data class SyncCheckupReport(
    val status: SyncCheckupStatus,
    val detailMessage: String,
    val reconciledLkgEpochMs: Long = 0L,
    val timestampMs: Long = System.currentTimeMillis()
)

object HardwareProfileOptimizerAndSyncManager {
    const val DATASTORE_NAME = "gemi_device_profiles_v581"
    const val SYNC_CHECKUP_TIMEOUT_MS = 3_000L
    const val PRE_APPLY_SYNC_GUARD_TIMEOUT_MS = 2_500L
    const val ID_TOKEN_REFRESH_COOLDOWN_MS = 60_000L
    const val POSTURE_DEBOUNCE_MS = 300L

    const val PROBATION_CLEAN_TURNS_FOR_PROMOTION = 5
    const val PROBATION_WINDOW_DURATION_MS = 30L * 60L * 1000L // 30 minutes
    const val PROBATION_MIN_TURNS_WITH_WINDOW = 3
    const val DEAFNESS_MIN_ACTIVE_WINDOW_MS = 15L * 60L * 1000L // 15 active minutes
    const val DEAFNESS_MANUAL_MIC_FALLBACK_THRESHOLD = 3

    private val KEY_ACTIVE_OVERRIDE = stringPreferencesKey("manual_hardware_override_key")
    private fun profilePrefKey(target: HardwareTargetKey) =
        stringPreferencesKey("device_profile_json_${target.name}")

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _activeEnvelope = MutableStateFlow(
        HardwareProfileModels.defaultEnvelopeFor(HardwareTargetKey.detectFromBuild())
    )
    val activeEnvelope: StateFlow<DeviceProfileEnvelope> = _activeEnvelope.asStateFlow()

    private val _syncCheckupStatus = MutableStateFlow(SyncCheckupStatus.UNAUTHENTICATED)
    val syncCheckupStatus: StateFlow<SyncCheckupStatus> = _syncCheckupStatus.asStateFlow()

    private val _lastSyncCheckupMessage = MutableStateFlow("Sync checkup pending")
    val lastSyncCheckupMessage: StateFlow<String> = _lastSyncCheckupMessage.asStateFlow()

    private val _pendingOfflineApplyPrompt = MutableStateFlow<PendingOfflineApplyPrompt?>(null)
    val pendingOfflineApplyPrompt: StateFlow<PendingOfflineApplyPrompt?> = _pendingOfflineApplyPrompt.asStateFlow()

    private val _livePostureState = MutableStateFlow(LivePostureState())
    val livePostureState: StateFlow<LivePostureState> = _livePostureState.asStateFlow()

    private val _isRunningCalibration = MutableStateFlow(false)
    val isRunningCalibration: StateFlow<Boolean> = _isRunningCalibration.asStateFlow()

    private val _isRunningSyncCheckup = MutableStateFlow(false)
    val isRunningSyncCheckup: StateFlow<Boolean> = _isRunningSyncCheckup.asStateFlow()

    @Volatile
    private var initialized = false
    @Volatile
    private var lastForcedIdTokenRefreshElapsedMs: Long = -ID_TOKEN_REFRESH_COOLDOWN_MS
    private var postureDebounceJob: Job? = null
    private var impulseRetryJob: Job? = null

    private val aiTuningModel by lazy {
        val schema = Schema.obj(
            properties = mapOf(
                "rmsNoiseGateDbDelta" to Schema.double(description = "Recommended delta in dB between -4.0 and +4.0"),
                "silenceThresholdMsDelta" to Schema.integer(description = "Recommended silence delta in ms between -300 and +300"),
                "rationale" to Schema.string(description = "Brief 1-sentence acoustic explanation")
            )
        )
        Firebase.ai.generativeModel(
            modelName = "gemini-3.8-flash",
            generationConfig = generationConfig {
                responseMimeType = "application/json"
                responseSchema = schema
            }
        )
    }

    /**
     * Precision Fix #1: Keeps `AUTH_SESSION_STALE` strictly distinct from `SYNC_DEGRADED` whenever
     * `getIdToken(true)` or `get(Source.SERVER)` fails with `UNAUTHENTICATED`, `PERMISSION_DENIED`,
     * or a `FirebaseAuthException` so the UI surfaces a 1-tap "Refresh Sign-In" action.
     */
    fun classifySyncFailureToStatus(throwable: Throwable): SyncCheckupStatus {
        val chain = generateSequence(throwable) { it.cause }.toList()
        for (item in chain) {
            if (item is FirebaseAuthException) {
                return SyncCheckupStatus.AUTH_SESSION_STALE
            }
            if (item is FirebaseFirestoreException) {
                if (item.code == FirebaseFirestoreException.Code.UNAUTHENTICATED ||
                    item.code == FirebaseFirestoreException.Code.PERMISSION_DENIED
                ) {
                    return SyncCheckupStatus.AUTH_SESSION_STALE
                }
            }
            val msg = item.message.orEmpty().uppercase()
            if (msg.contains("UNAUTHENTICATED") ||
                msg.contains("PERMISSION_DENIED") ||
                msg.contains("TOKEN_EXPIRED") ||
                msg.contains("USER_TOKEN_EXPIRED")
            ) {
                return SyncCheckupStatus.AUTH_SESSION_STALE
            }
        }
        return SyncCheckupStatus.SYNC_DEGRADED
    }

    /**
     * Pure deterministic Cold-Boot Crash Sentinel evaluator:
     * If the app crashed mid-turn while in `PROBATION` (`activeTurnInFlight == true`), rolls back
     * immediately to `lkgSnapshot` and blacklists the offending delta for 14 days.
     */
    fun evaluateColdBootCrashSentinel(
        loaded: DeviceProfileEnvelope,
        nowEpochMs: Long = System.currentTimeMillis()
    ): Pair<DeviceProfileEnvelope, Boolean> {
        if (loaded.status == ProfileVerificationState.PROBATION && loaded.activeTurnInFlight) {
            val rolledBack = rollbackToLkgAndBlacklist(
                envelope = loaded.copy(activeTurnInFlight = false),
                reason = "Cold-boot crash sentinel rolled back mid-turn probation delta",
                nowEpochMs = nowEpochMs
            )
            return rolledBack to true
        }
        return loaded.copy(activeTurnInFlight = false) to false
    }

    /**
     * Pure monotonic `lkgEpochMs` reconciliation between local DataStore and Cloud Firestore LKG.
     * Never clobbers an active local `PROBATION` state, and unions non-expired `blacklistedDeltas`.
     */
    fun reconcileEnvelopeWithRemoteLkg(
        local: DeviceProfileEnvelope,
        remote: DeviceProfileEnvelope?,
        nowEpochMs: Long = System.currentTimeMillis()
    ): Pair<DeviceProfileEnvelope, Boolean> {
        if (remote == null) {
            val shouldPushLocal = local.lkgEpochMs > 0L || local.pendingCloudSync
            return local.copy(lastSyncCheckupStatus = SyncCheckupStatus.SYNC_VERIFIED) to shouldPushLocal
        }
        val mergedBlacklist = (local.blacklistedDeltas + remote.blacklistedDeltas)
            .filter { it.deltaHash.isNotBlank() && it.expiresAtEpochMs > nowEpochMs }
            .associateBy { it.deltaHash }
            .values
            .toList()
            .takeLast(BlacklistedDeltaEntry.MAX_ENTRIES)

        if (local.status == ProfileVerificationState.PROBATION) {
            val updatedLkgBase = if (remote.lkgEpochMs > local.lkgEpochMs) {
                local.copy(
                    lkgSnapshot = remote.lkgSnapshot,
                    lkgEpochMs = remote.lkgEpochMs,
                    lastSyncCheckupStatus = SyncCheckupStatus.SYNC_VERIFIED,
                    blacklistedDeltas = mergedBlacklist
                )
            } else {
                local.copy(
                    lastSyncCheckupStatus = SyncCheckupStatus.SYNC_VERIFIED,
                    blacklistedDeltas = mergedBlacklist
                )
            }
            return updatedLkgBase to false
        }

        return if (remote.lkgEpochMs > local.lkgEpochMs) {
            val hydrated = local.copy(
                profileRevision = maxOf(local.profileRevision, remote.profileRevision),
                lkgEpochMs = remote.lkgEpochMs,
                pendingCloudSync = false,
                lastSyncCheckupStatus = SyncCheckupStatus.SYNC_VERIFIED,
                autonomousTuningEnabled = remote.autonomousTuningEnabled,
                hasShownV581OptInCard = true,
                usagePosture = remote.usagePosture,
                primaryInputMode = remote.primaryInputMode,
                roomAcousticsIntent = remote.roomAcousticsIntent,
                status = ProfileVerificationState.STABLE_LKG,
                activeParameters = remote.lkgSnapshot,
                lkgSnapshot = remote.lkgSnapshot,
                lastChangeSummary = "Hydrated newer Cloud LKG (${remote.hardwareKey.name})",
                blacklistedDeltas = mergedBlacklist,
                activeAcousticSlot = remote.activeAcousticSlot,
                silentAutoSwapEnabled = remote.silentAutoSwapEnabled,
                quietSlotConfidence = maxOf(local.quietSlotConfidence, remote.quietSlotConfidence),
                noisySlotConfidence = maxOf(local.noisySlotConfidence, remote.noisySlotConfidence)
            ).sanitizeForPersistence(nowEpochMs)
            hydrated to false
        } else {
            val needsFlush = local.pendingCloudSync || local.lkgEpochMs > remote.lkgEpochMs
            local.copy(
                lastSyncCheckupStatus = SyncCheckupStatus.SYNC_VERIFIED,
                blacklistedDeltas = mergedBlacklist
            ).sanitizeForPersistence(nowEpochMs) to needsFlush
        }
    }

    /**
     * Evaluates probation promotion (`>= 5` clean turns OR `>= 30m` elapsed + `>= 3` clean turns,
     * reboot-safe via `elapsedRealtime` with wall-clock fallback).
     */
    fun evaluateProbationTurnCompleted(
        envelope: DeviceProfileEnvelope,
        nowElapsedMs: Long = SystemClock.elapsedRealtime(),
        nowWallMs: Long = System.currentTimeMillis()
    ): DeviceProfileEnvelope {
        if (envelope.status != ProfileVerificationState.PROBATION) {
            return envelope.copy(activeTurnInFlight = false)
        }
        val turns = envelope.probationVoiceTurnsCompleted + 1
        val elapsedProbationMs = if (nowElapsedMs >= envelope.probationStartedElapsedMs && envelope.probationStartedElapsedMs > 0L) {
            nowElapsedMs - envelope.probationStartedElapsedMs
        } else {
            (nowWallMs - envelope.probationStartedWallMs).coerceAtLeast(0L)
        }

        val shouldPromote = turns >= PROBATION_CLEAN_TURNS_FOR_PROMOTION ||
            (elapsedProbationMs >= PROBATION_WINDOW_DURATION_MS && turns >= PROBATION_MIN_TURNS_WITH_WINDOW)

        return if (shouldPromote) {
            envelope.copy(
                status = ProfileVerificationState.STABLE_LKG,
                lkgSnapshot = envelope.activeParameters,
                lkgEpochMs = maxOf(nowWallMs, envelope.lkgEpochMs + 1L),
                profileRevision = envelope.profileRevision + 1L,
                pendingCloudSync = true,
                probationVoiceTurnsCompleted = turns,
                activeTurnInFlight = false,
                pendingProbationDeltaHash = "",
                lastChangeSummary = "Verified & promoted to LKG after $turns clean voice turns"
            )
        } else {
            envelope.copy(
                probationVoiceTurnsCompleted = turns,
                activeTurnInFlight = false
            )
        }
    }

    /**
     * Active-Window Deafness & Error-Regression Watchdog:
     * Ignores overnight screen-off idle sleep by checking `activeWindowMsObserved >= 15 min`!
     */
    fun evaluateProbationWatchdog(
        envelope: DeviceProfileEnvelope,
        observedSrErrorRate: Float = 0f,
        nowEpochMs: Long = System.currentTimeMillis()
    ): DeviceProfileEnvelope {
        if (envelope.status != ProfileVerificationState.PROBATION) return envelope

        val baselineErr = envelope.baselineMetrics.srClientErrorRate
        val errorRegressed = observedSrErrorRate > (baselineErr + 0.15f)
        val manualFallbackDeafness = envelope.manualMicFallbackTapCount >= DEAFNESS_MANUAL_MIC_FALLBACK_THRESHOLD &&
            envelope.probationWakeTriggerCount == 0

        val activeHours = envelope.activeWindowMsObserved.toFloat() / 3_600_000f
        val observedWakeRate = if (activeHours > 0f) envelope.probationWakeTriggerCount / activeHours else 0f
        val activeWindowDeafness = envelope.activeWindowMsObserved >= DEAFNESS_MIN_ACTIVE_WINDOW_MS &&
            envelope.baselineMetrics.baselineWakeTriggersPerActiveHour >= 1.0f &&
            observedWakeRate < (envelope.baselineMetrics.baselineWakeTriggersPerActiveHour * 0.30f)

        return when {
            errorRegressed -> rollbackToLkgAndBlacklist(
                envelope = envelope,
                reason = "Auto-rolled back to LKG: SpeechRecognizer error rate regressed",
                nowEpochMs = nowEpochMs
            )
            manualFallbackDeafness -> rollbackToLkgAndBlacklist(
                envelope = envelope,
                reason = "Auto-rolled back to LKG: 3+ manual mic taps with 0 wake detections",
                nowEpochMs = nowEpochMs
            )
            activeWindowDeafness -> rollbackToLkgAndBlacklist(
                envelope = envelope,
                reason = "Auto-rolled back to LKG: active-window wake rate dropped >70%",
                nowEpochMs = nowEpochMs
            )
            else -> envelope
        }
    }

    fun rollbackToLkgAndBlacklist(
        envelope: DeviceProfileEnvelope,
        reason: String,
        nowEpochMs: Long = System.currentTimeMillis()
    ): DeviceProfileEnvelope {
        val hashToBlock = envelope.pendingProbationDeltaHash.ifBlank {
            HardwareProfileModels.computeDeltaHash(envelope.lkgSnapshot, envelope.activeParameters)
        }
        val updatedBlacklist = (
            envelope.blacklistedDeltas.filter { it.deltaHash != hashToBlock && it.expiresAtEpochMs > nowEpochMs } +
                BlacklistedDeltaEntry(
                    deltaHash = hashToBlock,
                    expiresAtEpochMs = nowEpochMs + BlacklistedDeltaEntry.TTL_MS,
                    reason = reason
                )
            ).takeLast(BlacklistedDeltaEntry.MAX_ENTRIES)

        return envelope.copy(
            status = ProfileVerificationState.STABLE_LKG,
            activeParameters = envelope.lkgSnapshot,
            activeTurnInFlight = false,
            probationVoiceTurnsCompleted = 0,
            activeWindowMsObserved = 0L,
            probationWakeTriggerCount = 0,
            manualMicFallbackTapCount = 0,
            pendingProbationDeltaHash = "",
            lastChangeSummary = reason,
            blacklistedDeltas = updatedBlacklist
        ).sanitizeForPersistence(nowEpochMs)
    }

    fun stageProbationCandidate(
        envelope: DeviceProfileEnvelope,
        candidate: DeviceProfileParameters,
        summary: String,
        nowElapsedMs: Long = SystemClock.elapsedRealtime(),
        nowWallMs: Long = System.currentTimeMillis()
    ): DeviceProfileEnvelope {
        val cleanCandidate = candidate.sanitizeFinite(envelope.hardwareKey)
        val deltaHash = HardwareProfileModels.computeDeltaHash(envelope.lkgSnapshot, cleanCandidate)
        return envelope.copy(
            status = ProfileVerificationState.PROBATION,
            activeParameters = cleanCandidate,
            probationStartedElapsedMs = nowElapsedMs,
            probationStartedWallMs = nowWallMs,
            probationVoiceTurnsCompleted = 0,
            activeTurnInFlight = false,
            activeWindowMsObserved = 0L,
            probationWakeTriggerCount = 0,
            manualMicFallbackTapCount = 0,
            pendingProbationDeltaHash = deltaHash,
            lastChangeSummary = summary
        ).sanitizeForPersistence(nowWallMs)
    }

    suspend fun ensureInitialized(context: Context) {
        if (initialized) return
        val appCtx = context.applicationContext ?: context
        val swDp = runCatching { appCtx.resources.configuration.smallestScreenWidthDp }.getOrDefault(412)
        val detectedKey = HardwareProfileModels.defaultEnvelopeFor(
            HardwareTargetKey.detectFromBuild(smallestScreenWidthDp = swDp)
        ).hardwareKey

        val prefs = appCtx.deviceProfilesDataStore.data
            .catch { emit(emptyPreferences()) }
            .first()
        val manualOverride = HardwareTargetKey.fromNameOrNull(prefs[KEY_ACTIVE_OVERRIDE])
        val targetKey = manualOverride ?: detectedKey
        val decodeOutcome = HardwareProfileModels.decodeEnvelopeSafely(
            rawJson = prefs[profilePrefKey(targetKey)],
            fallbackKey = targetKey
        )
        val localStore = com.example.util.LocalSettingsAndVoiceStore.ensureLoadedSynchronously(appCtx)
        val hasLocalCalibrationOverride = decodeOutcome.recoveredFromCorruptJson ||
            (prefs[profilePrefKey(targetKey)].isNullOrBlank() && localStore.updatedAtMs > 0L)
        val hydratedEnvelope = if (hasLocalCalibrationOverride) {
            val restoredStatus = runCatching {
                ProfileVerificationState.valueOf(localStore.autoCalibration.probationStatus)
            }.getOrDefault(ProfileVerificationState.STABLE_LKG)
            val restoredParams = decodeOutcome.envelope.activeParameters.copy(
                rmsNoiseGateDb = localStore.autoCalibration.rmsNoiseGateDb,
                silenceThresholdMs = localStore.autoCalibration.silenceThresholdMs,
                wakeSensitivityThreshold = localStore.autoCalibration.wakeSensitivityThreshold
            ).sanitizeFinite(targetKey)
            decodeOutcome.envelope.copy(
                manualHardwareOverride = manualOverride,
                status = restoredStatus,
                activeParameters = restoredParams,
                probationVoiceTurnsCompleted = localStore.autoCalibration.probationCount.coerceIn(0, 5),
                lastChangeSummary = localStore.autoCalibration.lastChangeSummary.ifBlank {
                    decodeOutcome.envelope.lastChangeSummary
                }
            )
        } else {
            decodeOutcome.envelope.copy(manualHardwareOverride = manualOverride)
        }
        val (checkedEnvelope, rolledBackOnBoot) = evaluateColdBootCrashSentinel(hydratedEnvelope)
        _activeEnvelope.value = checkedEnvelope
        initialized = true
        if (decodeOutcome.recoveredFromCorruptJson || rolledBackOnBoot) {
            persistEnvelopeInternal(appCtx, checkedEnvelope)
        } else {
            AcousticTuningManager.syncFromEnvelope(appCtx, checkedEnvelope)
        }
        mirrorParametersToRuntimeSettings(appCtx, checkedEnvelope.activeParameters)
    }

    /**
     * Precision Fix #3: Clears `activeTurnInFlight = false` during graceful service/task teardown
     * (`WakeWordVoiceService.onTaskRemoved()` / `onDestroy()`) so manually swiping/closing the app
     * mid-turn NEVER falsely triggers a cold-boot crash-sentinel blacklist!
     */
    fun clearActiveTurnInFlightGracefully(context: Context?) {
        val current = _activeEnvelope.value
        if (!current.activeTurnInFlight) return
        val cleared = current.copy(activeTurnInFlight = false)
        _activeEnvelope.value = cleared
        val appCtx = context?.applicationContext ?: context ?: return
        scope.launch(NonCancellable) {
            runCatching { persistEnvelopeInternal(appCtx, cleared) }
        }
    }

    fun onVoiceTurnStarted(context: Context?) {
        val current = _activeEnvelope.value
        if (current.status != ProfileVerificationState.PROBATION || current.activeTurnInFlight) return
        val next = current.copy(activeTurnInFlight = true)
        _activeEnvelope.value = next
        if (context != null) {
            scope.launch { runCatching { persistEnvelopeInternal(context.applicationContext, next) } }
        }
    }

    fun onVoiceTurnCompletedCleanly(context: Context?) {
        val prev = _activeEnvelope.value
        val next = evaluateProbationTurnCompleted(prev)
        _activeEnvelope.value = next
        if (context != null) {
            val appCtx = context.applicationContext
            scope.launch {
                runCatching { persistEnvelopeInternal(appCtx, next) }
                if (prev.status == ProfileVerificationState.PROBATION &&
                    next.status == ProfileVerificationState.STABLE_LKG
                ) {
                    pushLkgToFirestoreIfSignedIn(appCtx, next)
                }
            }
        }
    }

    fun recordManualMicFallbackTap(context: Context?) {
        val prev = _activeEnvelope.value
        if (prev.status != ProfileVerificationState.PROBATION) return
        val incremented = prev.copy(
            manualMicFallbackTapCount = prev.manualMicFallbackTapCount + 1,
            activeTurnInFlight = false
        )
        val evaluated = evaluateProbationWatchdog(incremented)
        _activeEnvelope.value = evaluated
        if (context != null) {
            val appCtx = context.applicationContext
            mirrorParametersToRuntimeSettings(appCtx, evaluated.activeParameters)
            scope.launch { runCatching { persistEnvelopeInternal(appCtx, evaluated) } }
        }
    }

    fun recordWakeDetectionObserved(context: Context?) {
        val prev = _activeEnvelope.value
        if (prev.status != ProfileVerificationState.PROBATION) return
        val next = prev.copy(probationWakeTriggerCount = prev.probationWakeTriggerCount + 1)
        _activeEnvelope.value = next
        if (context != null) {
            scope.launch { runCatching { persistEnvelopeInternal(context.applicationContext, next) } }
        }
    }

    fun recordActiveScreenWindowDelta(deltaActiveMs: Long, context: Context? = null) {
        if (deltaActiveMs <= 0L) return
        val prev = _activeEnvelope.value
        if (prev.status != ProfileVerificationState.PROBATION) return
        val updated = evaluateProbationWatchdog(
            prev.copy(activeWindowMsObserved = prev.activeWindowMsObserved + deltaActiveMs)
        )
        _activeEnvelope.value = updated
        if (context != null) {
            val appCtx = context.applicationContext
            mirrorParametersToRuntimeSettings(appCtx, updated.activeParameters)
            scope.launch { runCatching { persistEnvelopeInternal(appCtx, updated) } }
        }
    }

    /**
     * 3-Stage Bounded (`3s`) Install & Login Sync Checkup:
     * Stage A: Firebase Auth `getIdToken(true)` (60s cooldown) + silent Workspace OAuth refresh on IO.
     * Stage B: Live `get(Source.SERVER)` on `users/{uid}/device_profiles/{hardwareKey}`.
     * Stage C: Monotonic `lkgEpochMs` reconciliation without clobbering active `PROBATION`.
     */
    suspend fun runInstallOrLoginSyncCheckup(
        context: Context,
        forceIdTokenRefresh: Boolean = false
    ): SyncCheckupReport = withContext(Dispatchers.IO) {
        ensureInitialized(context)
        val appCtx = context.applicationContext ?: context
        _isRunningSyncCheckup.value = true
        try {
            val user = runCatching { FirebaseAuth.getInstance().currentUser }.getOrNull()
            if (user == null || user.uid.isBlank()) {
                _syncCheckupStatus.value = SyncCheckupStatus.UNAUTHENTICATED
                val msg = "Not signed in — hardware profile operating locally."
                _lastSyncCheckupMessage.value = msg
                val updated = _activeEnvelope.value.copy(lastSyncCheckupStatus = SyncCheckupStatus.UNAUTHENTICATED)
                _activeEnvelope.value = updated
                persistEnvelopeInternal(appCtx, updated)
                return@withContext SyncCheckupReport(SyncCheckupStatus.UNAUTHENTICATED, msg)
            }

            val report = withTimeout(SYNC_CHECKUP_TIMEOUT_MS) {
                // Stage A: Auth & silent OAuth backup token refresh
                val nowElapsed = SystemClock.elapsedRealtime()
                val shouldForceToken = forceIdTokenRefresh ||
                    (nowElapsed - lastForcedIdTokenRefreshElapsedMs >= ID_TOKEN_REFRESH_COOLDOWN_MS)
                user.getIdToken(shouldForceToken).await()
                if (shouldForceToken) {
                    lastForcedIdTokenRefreshElapsedMs = nowElapsed
                }
                runCatching { GoogleAuthManager.refreshWorkspaceAccessTokenSilently(appCtx) }

                // Stage B: Live Source.SERVER probe on named Firestore DB
                val localEnv = _activeEnvelope.value
                val db = FirebaseFirestore.getInstance(appCtx.getString(R.string.firestore_database_id))
                val docRef = db.collection("users")
                    .document(user.uid)
                    .collection("device_profiles")
                    .document(localEnv.hardwareKey.name)

                val serverSnap = docRef.get(Source.SERVER).await()
                val remoteEnv = if (serverSnap.exists() && serverSnap.data != null) {
                    HardwareProfileModels.fromFirestoreMap(serverSnap.data.orEmpty(), localEnv.hardwareKey)
                } else {
                    null
                }

                // Stage C: Monotonic lkgEpochMs reconciliation
                val (reconciled, shouldFlushLocal) = reconcileEnvelopeWithRemoteLkg(localEnv, remoteEnv)
                val finalEnv = if (shouldFlushLocal) {
                    val stamped = if (reconciled.lkgEpochMs <= 0L) {
                        reconciled.copy(lkgEpochMs = System.currentTimeMillis())
                    } else {
                        reconciled
                    }
                    docRef.set(stamped.toFirestoreWriteMap(user.uid)).await()
                    stamped.copy(pendingCloudSync = false, lastSyncCheckupStatus = SyncCheckupStatus.SYNC_VERIFIED)
                } else {
                    reconciled
                }

                _activeEnvelope.value = finalEnv
                _syncCheckupStatus.value = SyncCheckupStatus.SYNC_VERIFIED
                val detail = "Cloud LKG verified (${finalEnv.hardwareKey.displayName})"
                _lastSyncCheckupMessage.value = detail
                persistEnvelopeInternal(appCtx, finalEnv)
                mirrorParametersToRuntimeSettings(appCtx, finalEnv.activeParameters)
                SyncCheckupReport(
                    status = SyncCheckupStatus.SYNC_VERIFIED,
                    detailMessage = detail,
                    reconciledLkgEpochMs = finalEnv.lkgEpochMs
                )
            }
            report
        } catch (ce: CancellationException) {
            if (ce !is TimeoutCancellationException) throw ce
            val degraded = SyncCheckupStatus.SYNC_DEGRADED
            _syncCheckupStatus.value = degraded
            val msg = "Cloud sync timed out (>3s) — using local LKG profile."
            _lastSyncCheckupMessage.value = msg
            val updated = _activeEnvelope.value.copy(lastSyncCheckupStatus = degraded)
            _activeEnvelope.value = updated
            runCatching { persistEnvelopeInternal(appCtx, updated) }
            SyncCheckupReport(degraded, msg)
        } catch (t: Throwable) {
            val status = classifySyncFailureToStatus(t)
            _syncCheckupStatus.value = status
            val msg = if (status == SyncCheckupStatus.AUTH_SESSION_STALE) {
                "Sign-in session expired or permission denied — tap Refresh Sign-In."
            } else {
                "Cloud sync unreachable (${t.javaClass.simpleName}) — local LKG active."
            }
            _lastSyncCheckupMessage.value = msg
            val updated = _activeEnvelope.value.copy(lastSyncCheckupStatus = status)
            _activeEnvelope.value = updated
            runCatching { persistEnvelopeInternal(appCtx, updated) }
            SyncCheckupReport(status, msg)
        } finally {
            _isRunningSyncCheckup.value = false
        }
    }

    /**
     * 2.5s Pre-Apply Firestore Sync Guard:
     * - In Manual mode, verifies Firestore reachability (`2.5s`). If unreachable while signed in,
     *   notifies the user BEFORE applying ("Cloud sync unavailable — apply locally only or cancel?").
     * - In Autonomous mode, defers non-urgent tuning while offline so split-brain LKG never occurs.
     */
    suspend fun proposeProfileParameterUpdate(
        context: Context,
        proposedParameters: DeviceProfileParameters,
        changeSummary: String,
        isAutonomousUpdate: Boolean
    ): Boolean = withContext(Dispatchers.IO) {
        ensureInitialized(context)
        val appCtx = context.applicationContext ?: context
        val current = _activeEnvelope.value
        val cleanProposed = proposedParameters.sanitizeFinite(current.hardwareKey)
        val user = runCatching { FirebaseAuth.getInstance().currentUser }.getOrNull()

        if (user == null || user.uid.isBlank()) {
            if (isAutonomousUpdate) {
                val staged = stageProbationCandidate(current, cleanProposed, changeSummary)
                _activeEnvelope.value = staged
                persistEnvelopeInternal(appCtx, staged)
                mirrorParametersToRuntimeSettings(appCtx, staged.activeParameters)
            } else {
                val now = System.currentTimeMillis()
                val updated = current.copy(
                    status = ProfileVerificationState.STABLE_LKG,
                    activeParameters = cleanProposed,
                    lkgSnapshot = cleanProposed,
                    lkgEpochMs = now,
                    profileRevision = current.profileRevision + 1L,
                    pendingCloudSync = true,
                    lastChangeSummary = changeSummary
                ).sanitizeForPersistence(now)
                _activeEnvelope.value = updated
                persistEnvelopeInternal(appCtx, updated)
                mirrorParametersToRuntimeSettings(appCtx, updated.activeParameters)
            }
            return@withContext true
        }

        // Verify live server reachability within bounded 2.5s guard
        val serverReachable = try {
            withTimeout(PRE_APPLY_SYNC_GUARD_TIMEOUT_MS) {
                val db = FirebaseFirestore.getInstance(appCtx.getString(R.string.firestore_database_id))
                db.collection("users")
                    .document(user.uid)
                    .collection("device_profiles")
                    .document(current.hardwareKey.name)
                    .get(Source.SERVER)
                    .await()
                true
            }
        } catch (ce: CancellationException) {
            if (ce !is TimeoutCancellationException) throw ce
            _syncCheckupStatus.value = SyncCheckupStatus.SYNC_DEGRADED
            false
        } catch (t: Throwable) {
            _syncCheckupStatus.value = classifySyncFailureToStatus(t)
            false
        }

        if (!serverReachable) {
            if (isAutonomousUpdate) {
                Log.i(TAG, "Autonomous profile update deferred while Firestore unreachable")
                return@withContext false
            }
            _pendingOfflineApplyPrompt.value = PendingOfflineApplyPrompt(
                proposedParameters = cleanProposed,
                changeSummary = changeSummary
            )
            return@withContext false
        }

        _syncCheckupStatus.value = SyncCheckupStatus.SYNC_VERIFIED
        if (isAutonomousUpdate) {
            val staged = stageProbationCandidate(current, cleanProposed, changeSummary)
            _activeEnvelope.value = staged
            persistEnvelopeInternal(appCtx, staged)
            mirrorParametersToRuntimeSettings(appCtx, staged.activeParameters)
        } else {
            val now = System.currentTimeMillis()
            val committed = current.copy(
                status = ProfileVerificationState.STABLE_LKG,
                activeParameters = cleanProposed,
                lkgSnapshot = cleanProposed,
                lkgEpochMs = maxOf(now, current.lkgEpochMs + 1L),
                profileRevision = current.profileRevision + 1L,
                pendingCloudSync = false,
                lastSyncCheckupStatus = SyncCheckupStatus.SYNC_VERIFIED,
                lastChangeSummary = changeSummary
            ).sanitizeForPersistence(now)
            _activeEnvelope.value = committed
            persistEnvelopeInternal(appCtx, committed)
            mirrorParametersToRuntimeSettings(appCtx, committed.activeParameters)
            pushLkgToFirestoreIfSignedIn(appCtx, committed)
        }
        true
    }

    fun confirmOfflineLocalApply(context: Context) {
        val prompt = _pendingOfflineApplyPrompt.value ?: return
        _pendingOfflineApplyPrompt.value = null
        val appCtx = context.applicationContext ?: context
        val current = _activeEnvelope.value
        val now = System.currentTimeMillis()
        val localUpdated = current.copy(
            status = ProfileVerificationState.STABLE_LKG,
            activeParameters = prompt.proposedParameters,
            lkgSnapshot = prompt.proposedParameters,
            lkgEpochMs = maxOf(now, current.lkgEpochMs + 1L),
            profileRevision = current.profileRevision + 1L,
            pendingCloudSync = true,
            lastChangeSummary = "${prompt.changeSummary} (Local-only, pending cloud sync)"
        ).sanitizeForPersistence(now)
        _activeEnvelope.value = localUpdated
        mirrorParametersToRuntimeSettings(appCtx, localUpdated.activeParameters)
        scope.launch { runCatching { persistEnvelopeInternal(appCtx, localUpdated) } }
    }

    fun cancelOfflineLocalApply() {
        _pendingOfflineApplyPrompt.value = null
    }

    fun selectHardwareTarget(context: Context, manualOverride: HardwareTargetKey?) {
        val appCtx = context.applicationContext ?: context
        scope.launch {
            ensureInitialized(appCtx)
            appCtx.deviceProfilesDataStore.edit { prefs ->
                if (manualOverride == null) {
                    prefs.remove(KEY_ACTIVE_OVERRIDE)
                } else {
                    prefs[KEY_ACTIVE_OVERRIDE] = manualOverride.name
                }
            }
            val swDp = runCatching { appCtx.resources.configuration.smallestScreenWidthDp }.getOrDefault(412)
            val resolvedKey = manualOverride ?: HardwareTargetKey.detectFromBuild(smallestScreenWidthDp = swDp)
            val raw = appCtx.deviceProfilesDataStore.data.catch { emit(emptyPreferences()) }
                .first()[profilePrefKey(resolvedKey)]
            val loaded = HardwareProfileModels.decodeEnvelopeSafely(raw, resolvedKey)
                .envelope
                .copy(manualHardwareOverride = manualOverride)
            _activeEnvelope.value = loaded
            persistEnvelopeInternal(appCtx, loaded)
            mirrorParametersToRuntimeSettings(appCtx, loaded.activeParameters)
            AcousticProfileVaultManager.onHardwareTargetChanged(appCtx, loaded.hardwareKey)
        }
    }

    fun syncAcousticVaultSummaryHealth(
        context: Context,
        activeSlotName: String,
        silentAutoSwapEnabled: Boolean,
        quietSlotConfidence: Float,
        noisySlotConfidence: Float
    ) {
        val appCtx = context.applicationContext ?: context
        val current = _activeEnvelope.value
        val safeSlot = AcousticProfileSlot.fromName(activeSlotName).name
        if (current.activeAcousticSlot == safeSlot &&
            current.silentAutoSwapEnabled == silentAutoSwapEnabled &&
            kotlin.math.abs(current.quietSlotConfidence - quietSlotConfidence) < 0.005f &&
            kotlin.math.abs(current.noisySlotConfidence - noisySlotConfidence) < 0.005f
        ) {
            return
        }
        val now = System.currentTimeMillis()
        val updated = current.copy(
            activeAcousticSlot = safeSlot,
            silentAutoSwapEnabled = silentAutoSwapEnabled,
            quietSlotConfidence = quietSlotConfidence,
            noisySlotConfidence = noisySlotConfidence,
            lkgEpochMs = maxOf(now, current.lkgEpochMs + 1L),
            profileRevision = current.profileRevision + 1L,
            pendingCloudSync = true
        ).sanitizeForPersistence(now)
        _activeEnvelope.value = updated
        scope.launch {
            persistEnvelopeInternal(appCtx, updated)
            pushLkgToFirestoreIfSignedIn(appCtx, updated)
        }
    }

    fun setAutonomousTuningAndIntents(
        context: Context,
        enabled: Boolean,
        posture: UsagePostureIntent = _activeEnvelope.value.usagePosture,
        inputMode: PrimaryInputIntent = _activeEnvelope.value.primaryInputMode,
        roomIntent: RoomAcousticsIntent = _activeEnvelope.value.roomAcousticsIntent,
        markOptInShown: Boolean = true
    ) {
        val appCtx = context.applicationContext ?: context
        val updated = _activeEnvelope.value.copy(
            autonomousTuningEnabled = enabled,
            hasShownV581OptInCard = markOptInShown || _activeEnvelope.value.hasShownV581OptInCard,
            usagePosture = posture,
            primaryInputMode = inputMode,
            roomAcousticsIntent = roomIntent,
            pendingCloudSync = true
        )
        _activeEnvelope.value = updated
        scope.launch {
            persistEnvelopeInternal(appCtx, updated)
            pushLkgToFirestoreIfSignedIn(appCtx, updated)
        }
    }

    fun dismissV581OptInCard(context: Context) {
        val appCtx = context.applicationContext ?: context
        val updated = _activeEnvelope.value.copy(hasShownV581OptInCard = true)
        _activeEnvelope.value = updated
        scope.launch { persistEnvelopeInternal(appCtx, updated) }
    }

    fun rollbackActiveProbationNow(context: Context) {
        val appCtx = context.applicationContext ?: context
        val current = _activeEnvelope.value
        val rolled = rollbackToLkgAndBlacklist(
            envelope = current,
            reason = "Rolled back to Last Known Good (LKG) by user"
        )
        _activeEnvelope.value = rolled
        mirrorParametersToRuntimeSettings(appCtx, rolled.activeParameters)
        AcousticTuningManager.syncFromEnvelope(appCtx, rolled)
        scope.launch {
            persistEnvelopeInternal(appCtx, rolled)
            pushLkgToFirestoreIfSignedIn(appCtx, rolled)
        }
    }

    fun resetCalibrationHistoryAndBlacklist(context: Context) {
        val appCtx = context.applicationContext ?: context
        val current = _activeEnvelope.value
        val defaults = HardwareProfileModels.defaultParametersFor(current.hardwareKey)
        val now = System.currentTimeMillis()
        val reset = current.copy(
            status = ProfileVerificationState.STABLE_LKG,
            activeParameters = defaults,
            lkgSnapshot = defaults,
            lkgEpochMs = maxOf(now, current.lkgEpochMs + 1L),
            profileRevision = current.profileRevision + 1L,
            pendingCloudSync = true,
            probationVoiceTurnsCompleted = 0,
            activeTurnInFlight = false,
            activeWindowMsObserved = 0L,
            probationWakeTriggerCount = 0,
            manualMicFallbackTapCount = 0,
            pendingProbationDeltaHash = "",
            blacklistedDeltas = emptyList(),
            lastChangeSummary = "Reset to ${current.hardwareKey.displayName} factory defaults & cleared blacklist"
        )
        _activeEnvelope.value = reset
        mirrorParametersToRuntimeSettings(appCtx, defaults)
        scope.launch {
            persistEnvelopeInternal(appCtx, reset)
            pushLkgToFirestoreIfSignedIn(appCtx, reset)
        }
    }

    /**
     * Manual 1-tap "Run AI Diagnostic Calibration Now" combining 1.5s bark-proof acoustic floor
     * sampling with structured `Firebase.ai` (`gemini-3.8-flash`) refinement, clamped to `±4 dB` / `±300ms`.
     */
    suspend fun runAiDiagnosticCalibrationNow(
        context: Context,
        isVoicePipelineBusy: () -> Boolean = { false }
    ): CalibrationAnalysisResult = withContext(Dispatchers.IO) {
        ensureInitialized(context)
        val appCtx = context.applicationContext ?: context
        _isRunningCalibration.value = true
        try {
            val current = _activeEnvelope.value
            val dspResult = AcousticRoomNoiseCalibrator.captureAndAnalyzeIdleRoomNoise(
                context = appCtx,
                envelope = current,
                isVoicePipelineBusy = isVoicePipelineBusy
            )
            if (dspResult.status == CalibrationStatus.CALIBRATION_ABORTED_IMPULSE_NOISE &&
                current.autonomousTuningEnabled
            ) {
                impulseRetryJob?.cancel()
                impulseRetryJob = scope.launch {
                    delay(AcousticRoomNoiseCalibrator.IMPULSE_RETRY_DELAY_MS)
                    runAiDiagnosticCalibrationNow(appCtx, isVoicePipelineBusy)
                }
                return@withContext dspResult
            }
            if (dspResult.status != CalibrationStatus.SUCCESS) {
                val noted = current.copy(lastChangeSummary = dspResult.summary)
                _activeEnvelope.value = noted
                persistEnvelopeInternal(appCtx, noted)
                return@withContext dspResult
            }

            // Optional structured Gemini 3.8 Flash refinement strictly bounded within ±4 dB / ±300ms
            var finalCandidate = dspResult.recommendedParameters
            var rationale = dspResult.summary
            runCatching {
                val prompt = "Hardware=${current.hardwareKey.name}, RoomIntent=${current.roomAcousticsIntent.name}, " +
                    "MeasuredFloorDbfs=${dspResult.measuredFloorDbfs}, CurrentGateDb=${current.activeParameters.rmsNoiseGateDb}, " +
                    "CurrentSilenceMs=${current.activeParameters.silenceThresholdMs}. Suggest safe micro-deltas."
                val response = withTimeout(60_000L) { aiTuningModel.generateContent(prompt) }
                val jsonText = response.text
                if (!jsonText.isNullOrBlank()) {
                    val parsed = JSONObject(jsonText)
                    val aiGateDelta = parsed.optDouble("rmsNoiseGateDbDelta", 0.0).toFloat()
                        .let { if (it.isFinite()) it.coerceIn(-4.0f, 4.0f) else 0f }
                    val aiSilDelta = parsed.optLong("silenceThresholdMsDelta", 0L).coerceIn(-300L, 300L)
                    val aiRationale = parsed.optString("rationale", "").trim()
                    val refinedSil = if (current.activeParameters.silenceThresholdMs == 0L) {
                        0L
                    } else {
                        HardwareProfileModels.clampSilenceThresholdMs(
                            current.activeParameters.silenceThresholdMs + aiSilDelta
                        )
                    }
                    val candidate = current.activeParameters.copy(
                        rmsNoiseGateDb = (current.activeParameters.rmsNoiseGateDb + aiGateDelta).coerceIn(-65f, -12f),
                        silenceThresholdMs = refinedSil
                    ).sanitizeFinite(current.hardwareKey)
                    val hash = HardwareProfileModels.computeDeltaHash(current.lkgSnapshot, candidate)
                    if (current.blacklistedDeltas.none { it.deltaHash == hash }) {
                        finalCandidate = candidate
                        if (aiRationale.isNotEmpty()) rationale = aiRationale
                    }
                }
            }

            val staged = stageProbationCandidate(current, finalCandidate, rationale)
            _activeEnvelope.value = staged
            persistEnvelopeInternal(appCtx, staged)
            mirrorParametersToRuntimeSettings(appCtx, staged.activeParameters)

            val measuredEqDb = AcousticProfileVaultManager.mapToEquivalentRoomDb(
                rawValue = dspResult.measuredFloorDbfs,
                isDbfsInput = true
            )
            val stdDevProxy = kotlin.math.abs(dspResult.p75SubFrameDbfs - dspResult.medianSubFrameDbfs)
            val spikeRatio = dspResult.impulseSpikeFrameCount.toFloat() / AcousticRoomNoiseCalibrator.SUB_FRAME_COUNT.toFloat()
            AcousticProfileVaultManager.recordSlotCalibrationOutcome(
                context = appCtx,
                measuredEqDb = measuredEqDb,
                recommendedGateDbfs = finalCandidate.rmsNoiseGateDb,
                silenceThresholdMs = finalCandidate.silenceThresholdMs,
                sampleDurationMs = AcousticRoomNoiseCalibrator.SUB_FRAME_COUNT * AcousticRoomNoiseCalibrator.SUB_FRAME_DURATION_MS,
                baselineStdDevDb = stdDevProxy,
                impulseSpikeRatio = spikeRatio
            )
            dspResult.copy(recommendedParameters = finalCandidate, summary = rationale)
        } finally {
            _isRunningCalibration.value = false
        }
    }

    /**
     * Debounces live orientation / physical keyboard posture changes (`300ms`) without mutating
     * persisted `lkgSnapshot` or triggering Firestore writes.
     */
    fun onConfigurationPostureChanged(configuration: Configuration) {
        postureDebounceJob?.cancel()
        postureDebounceJob = scope.launch {
            delay(POSTURE_DEBOUNCE_MS)
            _livePostureState.value = LivePostureState(
                isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE,
                hasHardwareKeyboard = configuration.keyboard == Configuration.KEYBOARD_QWERTY &&
                    configuration.hardKeyboardHidden == Configuration.HARDKEYBOARDHIDDEN_NO,
                smallestScreenWidthDp = configuration.smallestScreenWidthDp
            )
        }
    }

    private suspend fun persistEnvelopeInternal(context: Context, envelope: DeviceProfileEnvelope) {
        val clean = envelope.sanitizeForPersistence()
        val encoded = HardwareProfileModels.encodeEnvelopeToJson(clean)
        context.deviceProfilesDataStore.edit { prefs ->
            prefs[profilePrefKey(clean.hardwareKey)] = encoded
        }
        com.example.util.LocalSettingsAndVoiceStore.updateAndPersist(context, mirrorToCloud = false) { current ->
            val pCount = if (clean.status == ProfileVerificationState.PROBATION) {
                clean.probationVoiceTurnsCompleted.coerceIn(0, 5)
            } else {
                0
            }
            current.copy(
                autoCalibration = current.autoCalibration.copy(
                    rmsNoiseGateDb = clean.activeParameters.rmsNoiseGateDb,
                    silenceThresholdMs = clean.activeParameters.silenceThresholdMs,
                    wakeSensitivityThreshold = clean.activeParameters.wakeSensitivityThreshold,
                    probationCount = pCount,
                    probationStatus = clean.status.name,
                    lastChangeSummary = clean.lastChangeSummary
                )
            )
        }
    }

    private suspend fun pushLkgToFirestoreIfSignedIn(context: Context, envelope: DeviceProfileEnvelope) {
        val user = runCatching { FirebaseAuth.getInstance().currentUser }.getOrNull() ?: return
        if (user.uid.isBlank()) return
        try {
            val db = FirebaseFirestore.getInstance(context.getString(R.string.firestore_database_id))
            db.collection("users")
                .document(user.uid)
                .collection("device_profiles")
                .document(envelope.hardwareKey.name)
                .set(envelope.toFirestoreWriteMap(user.uid))
                .await()
            val synced = _activeEnvelope.value.copy(
                pendingCloudSync = false,
                lastSyncCheckupStatus = SyncCheckupStatus.SYNC_VERIFIED
            )
            _activeEnvelope.value = synced
            _syncCheckupStatus.value = SyncCheckupStatus.SYNC_VERIFIED
            persistEnvelopeInternal(context, synced)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            val status = classifySyncFailureToStatus(t)
            _syncCheckupStatus.value = status
            val flagged = _activeEnvelope.value.copy(
                pendingCloudSync = true,
                lastSyncCheckupStatus = status
            )
            _activeEnvelope.value = flagged
            runCatching { persistEnvelopeInternal(context, flagged) }
        }
    }

    private fun mirrorParametersToRuntimeSettings(context: Context, params: DeviceProfileParameters) {
        runCatching {
            AppSettingsManager.setWakeWordSensitivityThreshold(context, params.wakeSensitivityThreshold)
            AppSettingsManager.setPreferBuiltInMicEnabled(context, params.preferBuiltInMic)
            val sec = if (params.silenceThresholdMs <= 0L) {
                0
            } else {
                ((params.silenceThresholdMs + 500L) / 1000L).toInt().coerceIn(2, 15)
            }
            AppSettingsManager.setDictationSilenceThresholdSec(context, sec)
        }
    }
}
