package com.example.voice

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.example.util.AppSettingsManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

private const val TAG = "OfflineVoicePreCache"

/**
 * Execution lifecycle phase of background offline voice model pre-caching.
 */
enum class OfflineVoicePreCacheStatus {
    IDLE,
    CACHING,
    COMPLETED,
    ERROR
}

/**
 * Reactive progress snapshot observed by Settings UI when the user switches to
 * Pre-Cached Offline voice synthesis mode.
 */
data class OfflineVoicePreCacheState(
    val status: OfflineVoicePreCacheStatus = OfflineVoicePreCacheStatus.IDLE,
    val progressFraction: Float = 0f,
    val cachedCount: Int = 0,
    val totalCount: Int = TextToSpeechManager.RECOMMENDED_CLOUD_NEURAL_VOICE_PACKS.count { it.supportsOfflineSynthesis },
    val activeModelTitle: String = "",
    val errorMessage: String? = null,
    val lastCompletedEpochMs: Long = 0L
) {
    val progressPercent: Int
        get() = (progressFraction.coerceIn(0f, 1f) * 100f).toInt()

    val isComplete: Boolean
        get() = status == OfflineVoicePreCacheStatus.COMPLETED && totalCount > 0 && cachedCount >= totalCount
}

/**
 * WorkManager [CoroutineWorker] that pre-caches offline neural voice packs into app-private
 * storage (`filesDir/tts_voice_packs/`) on device boot and app launch so switching to
 * Pre-Cached Offline voice synthesis works reliably without network delays.
 */
class OfflineVoicePreCacheWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        return try {
            val resultState = preCacheAllOfflineVoiceModels(
                context = applicationContext,
                onWorkProgress = { state ->
                    setProgressAsync(
                        workDataOf(
                            KEY_PROGRESS_PERCENT to state.progressPercent,
                            KEY_CACHED_COUNT to state.cachedCount,
                            KEY_TOTAL_COUNT to state.totalCount,
                            KEY_ACTIVE_MODEL_TITLE to state.activeModelTitle
                        )
                    )
                }
            )
            if (resultState.status == OfflineVoicePreCacheStatus.ERROR) {
                if (runAttemptCount < 3) {
                    Result.retry()
                } else {
                    com.example.sync.BackgroundSyncSnackbarNotifier.notifySyncFailed(
                        workerLabel = "Offline voice cache",
                        detail = resultState.errorMessage
                    )
                    Result.failure()
                }
            } else {
                Result.success(
                    workDataOf(
                        KEY_PROGRESS_PERCENT to resultState.progressPercent,
                        KEY_CACHED_COUNT to resultState.cachedCount,
                        KEY_TOTAL_COUNT to resultState.totalCount
                    )
                )
            }
        } catch (t: Throwable) {
            com.example.util.rethrowIfCancellation(t)
            Log.w(TAG, "OfflineVoicePreCacheWorker failed: ${t.message}", t)
            val errMsg = t.message ?: "Unable to pre-cache offline voice models."
            _preCacheState.value = _preCacheState.value.copy(
                status = OfflineVoicePreCacheStatus.ERROR,
                errorMessage = errMsg
            )
            if (runAttemptCount < 3) {
                Result.retry()
            } else {
                com.example.sync.BackgroundSyncSnackbarNotifier.notifySyncFailed(
                    workerLabel = "Offline voice cache",
                    detail = t.localizedMessage
                )
                Result.failure()
            }
        }
    }

    companion object {
        const val UNIQUE_WORK_NAME = "gemi_offline_voice_model_precache"
        const val KEY_PROGRESS_PERCENT = "offline_voice_precache_percent"
        const val KEY_CACHED_COUNT = "offline_voice_precache_cached_count"
        const val KEY_TOTAL_COUNT = "offline_voice_precache_total_count"
        const val KEY_ACTIVE_MODEL_TITLE = "offline_voice_precache_active_title"

        private val _preCacheState = MutableStateFlow(OfflineVoicePreCacheState())
        val preCacheState: StateFlow<OfflineVoicePreCacheState> = _preCacheState.asStateFlow()

        /**
         * Synchronizes current on-disk offline voice pack counts without downloading.
         */
        fun refreshCachedStatus(context: Context): OfflineVoicePreCacheState {
            val appCtx = context.applicationContext ?: context
            AppSettingsManager.ensureInitialized(appCtx)
            val offlinePacks = TextToSpeechManager.RECOMMENDED_CLOUD_NEURAL_VOICE_PACKS.filter {
                it.supportsOfflineSynthesis
            }
            val synced = NeuralVoicePackManager.syncPersistedPacks(appCtx)
            val cachedCount = offlinePacks.count { pack ->
                synced[pack.voiceId]?.phase == VoicePackInstallPhase.DOWNLOADED
            }
            val total = offlinePacks.size.coerceAtLeast(1)
            val fraction = (cachedCount.toFloat() / total.toFloat()).coerceIn(0f, 1f)
            val status = when {
                _preCacheState.value.status == OfflineVoicePreCacheStatus.CACHING -> OfflineVoicePreCacheStatus.CACHING
                cachedCount >= offlinePacks.size && offlinePacks.isNotEmpty() -> OfflineVoicePreCacheStatus.COMPLETED
                else -> OfflineVoicePreCacheStatus.IDLE
            }
            val updated = _preCacheState.value.copy(
                status = status,
                progressFraction = if (status == OfflineVoicePreCacheStatus.CACHING) {
                    maxOf(_preCacheState.value.progressFraction, fraction)
                } else {
                    fraction
                },
                cachedCount = cachedCount,
                totalCount = offlinePacks.size,
                activeModelTitle = if (status == OfflineVoicePreCacheStatus.COMPLETED) {
                    "All $cachedCount offline voice models ready"
                } else {
                    _preCacheState.value.activeModelTitle
                }
            )
            _preCacheState.value = updated
            return updated
        }

        /**
         * Pre-caches all missing offline neural voice models into `filesDir/tts_voice_packs/`
         * and emits granular progress updates (`0f..1f`).
         */
        suspend fun preCacheAllOfflineVoiceModels(
            context: Context,
            onWorkProgress: ((OfflineVoicePreCacheState) -> Unit)? = null
        ): OfflineVoicePreCacheState {
            val appCtx = context.applicationContext ?: context
            AppSettingsManager.ensureInitialized(appCtx)
            val offlinePacks = TextToSpeechManager.RECOMMENDED_CLOUD_NEURAL_VOICE_PACKS.filter {
                it.supportsOfflineSynthesis
            }
            if (offlinePacks.isEmpty()) {
                val emptyDone = OfflineVoicePreCacheState(
                    status = OfflineVoicePreCacheStatus.COMPLETED,
                    progressFraction = 1f,
                    cachedCount = 0,
                    totalCount = 0,
                    activeModelTitle = "Offline voice engine ready",
                    lastCompletedEpochMs = System.currentTimeMillis()
                )
                _preCacheState.value = emptyDone
                onWorkProgress?.invoke(emptyDone)
                return emptyDone
            }

            val synced = NeuralVoicePackManager.syncPersistedPacks(appCtx)
            val alreadyCachedCount = offlinePacks.count { pack ->
                synced[pack.voiceId]?.phase == VoicePackInstallPhase.DOWNLOADED
            }

            if (alreadyCachedCount == offlinePacks.size) {
                val done = OfflineVoicePreCacheState(
                    status = OfflineVoicePreCacheStatus.COMPLETED,
                    progressFraction = 1f,
                    cachedCount = alreadyCachedCount,
                    totalCount = offlinePacks.size,
                    activeModelTitle = "All ${offlinePacks.size} offline voice models cached",
                    lastCompletedEpochMs = System.currentTimeMillis()
                )
                _preCacheState.value = done
                onWorkProgress?.invoke(done)
                return done
            }

            var cachedSoFar = alreadyCachedCount
            val initialFraction = (cachedSoFar.toFloat() / offlinePacks.size.toFloat()).coerceIn(0.05f, 0.99f)
            val startState = OfflineVoicePreCacheState(
                status = OfflineVoicePreCacheStatus.CACHING,
                progressFraction = initialFraction,
                cachedCount = cachedSoFar,
                totalCount = offlinePacks.size,
                activeModelTitle = "Preparing offline voice models…"
            )
            _preCacheState.value = startState
            onWorkProgress?.invoke(startState)

            var lastError: String? = null
            for (pack in offlinePacks) {
                val currentPhase = synced[pack.voiceId]?.phase
                if (currentPhase == VoicePackInstallPhase.DOWNLOADED) {
                    continue
                }
                val preStepState = OfflineVoicePreCacheState(
                    status = OfflineVoicePreCacheStatus.CACHING,
                    progressFraction = ((cachedSoFar + 0.35f) / offlinePacks.size.toFloat()).coerceIn(0.05f, 0.98f),
                    cachedCount = cachedSoFar,
                    totalCount = offlinePacks.size,
                    activeModelTitle = "Caching ${pack.title}…"
                )
                _preCacheState.value = preStepState
                onWorkProgress?.invoke(preStepState)

                val result = NeuralVoicePackManager.downloadAdditionalVoicePack(appCtx, pack)
                if (result.phase == VoicePackInstallPhase.DOWNLOADED) {
                    cachedSoFar++
                    val stepDone = OfflineVoicePreCacheState(
                        status = OfflineVoicePreCacheStatus.CACHING,
                        progressFraction = (cachedSoFar.toFloat() / offlinePacks.size.toFloat()).coerceIn(0f, 1f),
                        cachedCount = cachedSoFar,
                        totalCount = offlinePacks.size,
                        activeModelTitle = "Cached ${pack.title}"
                    )
                    _preCacheState.value = stepDone
                    onWorkProgress?.invoke(stepDone)
                } else {
                    lastError = result.errorMessage ?: "Failed to cache ${pack.title}"
                }
            }

            val finalState = if (cachedSoFar >= offlinePacks.size) {
                OfflineVoicePreCacheState(
                    status = OfflineVoicePreCacheStatus.COMPLETED,
                    progressFraction = 1f,
                    cachedCount = cachedSoFar,
                    totalCount = offlinePacks.size,
                    activeModelTitle = "All $cachedSoFar offline voice models ready",
                    lastCompletedEpochMs = System.currentTimeMillis()
                )
            } else {
                OfflineVoicePreCacheState(
                    status = OfflineVoicePreCacheStatus.ERROR,
                    progressFraction = (cachedSoFar.toFloat() / offlinePacks.size.toFloat()).coerceIn(0f, 1f),
                    cachedCount = cachedSoFar,
                    totalCount = offlinePacks.size,
                    activeModelTitle = "Cached $cachedSoFar of ${offlinePacks.size} models",
                    errorMessage = lastError
                )
            }
            _preCacheState.value = finalState
            onWorkProgress?.invoke(finalState)
            return finalState
        }

        /**
         * Enqueues the unique WorkManager pre-cache job on device boot or app startup.
         */
        fun enqueuePreCacheOnBootOrStart(
            context: Context,
            replaceIfRunning: Boolean = false
        ) {
            val appCtx = context.applicationContext ?: context
            val current = refreshCachedStatus(appCtx)
            if (current.isComplete && !replaceIfRunning) {
                return
            }
            if (current.status != OfflineVoicePreCacheStatus.CACHING) {
                _preCacheState.value = current.copy(
                    status = OfflineVoicePreCacheStatus.CACHING,
                    progressFraction = current.progressFraction.coerceAtLeast(0.08f),
                    activeModelTitle = "Queued offline voice model pre-caching…"
                )
            }
            runCatching {
                val request = OneTimeWorkRequestBuilder<OfflineVoicePreCacheWorker>()
                    .addTag(UNIQUE_WORK_NAME)
                    .build()
                WorkManager.getInstance(appCtx).enqueueUniqueWork(
                    UNIQUE_WORK_NAME,
                    if (replaceIfRunning) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
                    request
                )
            }.onFailure { err ->
                Log.w(TAG, "WorkManager enqueue skipped (unit test or uninitialized WorkManager): ${err.message}")
            }
        }

        fun resetForTesting() {
            _preCacheState.value = OfflineVoicePreCacheState()
        }

        fun setStateForTesting(state: OfflineVoicePreCacheState) {
            _preCacheState.value = state
        }
    }
}
