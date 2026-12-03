package com.example.profile

import android.content.Context
import com.example.util.LocalSettingsAndVoiceStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Coordinates acoustic tuning probation progress (`0/5`..`5/5` turns) across both typed and voice turns,
 * committing converged tuning permanently to `local_settings_and_voice.json` at 5 turns and exposing
 * direct rollback controls.
 */
object AcousticTuningManager {

    private val _probationCount = MutableStateFlow(0)
    val probationCount: StateFlow<Int> = _probationCount.asStateFlow()

    private val _isInProbation = MutableStateFlow(false)
    val isInProbation: StateFlow<Boolean> = _isInProbation.asStateFlow()

    /**
     * Advances probation progress by 1 turn (`1/5..5/5`) when [HardwareProfileOptimizerAndSyncManager]
     * is actively in [ProfileVerificationState.PROBATION], and commits the updated calibration
     * and probation state atomically to `local_settings_and_voice.json`.
     */
    fun onTurnCompleted(context: Context, isVoiceTurn: Boolean = false) {
        val appCtx = context.applicationContext ?: context
        val prevEnvelope = HardwareProfileOptimizerAndSyncManager.activeEnvelope.value
        if (prevEnvelope.status == ProfileVerificationState.PROBATION) {
            HardwareProfileOptimizerAndSyncManager.onVoiceTurnCompletedCleanly(appCtx)
        }
        syncFromEnvelope(appCtx, HardwareProfileOptimizerAndSyncManager.activeEnvelope.value)
    }

    fun rollbackTuning(context: Context) {
        val appCtx = context.applicationContext ?: context
        HardwareProfileOptimizerAndSyncManager.rollbackActiveProbationNow(appCtx)
        syncFromEnvelope(appCtx, HardwareProfileOptimizerAndSyncManager.activeEnvelope.value)
    }

    fun syncFromEnvelope(context: Context, envelope: DeviceProfileEnvelope) {
        val appCtx = context.applicationContext ?: context
        val count = if (envelope.status == ProfileVerificationState.PROBATION) {
            envelope.probationVoiceTurnsCompleted.coerceIn(0, 5)
        } else {
            0
        }
        _probationCount.value = count
        _isInProbation.value = envelope.status == ProfileVerificationState.PROBATION
        LocalSettingsAndVoiceStore.updateAndPersist(appCtx) { current ->
            current.copy(
                autoCalibration = current.autoCalibration.copy(
                    rmsNoiseGateDb = envelope.activeParameters.rmsNoiseGateDb,
                    silenceThresholdMs = envelope.activeParameters.silenceThresholdMs,
                    wakeSensitivityThreshold = envelope.activeParameters.wakeSensitivityThreshold,
                    probationCount = count,
                    probationStatus = envelope.status.name,
                    lastChangeSummary = envelope.lastChangeSummary
                )
            )
        }
    }
}
