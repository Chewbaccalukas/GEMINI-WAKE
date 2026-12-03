package com.example.util

import android.content.Context
import android.util.Log
import com.example.profile.AcousticProfileSlot
import com.example.profile.ProfileVerificationState
import com.example.voice.WakeSensitivityAiTuner
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Atomic, 100% on-device settings, voice profile, auto-calibration, and decoupled haptic/visual state.
 *
 * Stored directly on device flash at `context.filesDir/local_state/local_settings_and_voice.json` via
 * `.tmp` write + atomic rename, mirrored in memory via [state].
 *
 * Standing invariants:
 * - Cold boot reads strictly from local disk synchronously with zero network/Firebase blocking.
 * - Cloud/Firestore is strictly a best-effort one-way backup mirror (seeded ONCE only on a fresh
 *   install when `local_settings_and_voice.json` does not exist on disk and a valid user exists;
 *   it NEVER blocks reads or overwrites an existing local file).
 */
data class LocalAutoCalibrationState(
    val micGainSensitivity: Float = WakeWordDataStoreManager.DEFAULT_WAKE_WORD_SENSITIVITY,
    val ambientNoiseFloorOffsetDb: Float = 0f,
    val rmsNoiseGateDb: Float = -46f,
    val silenceThresholdMs: Long = 2500L,
    val wakeSensitivityThreshold: Float = AppSettingsManager.DEFAULT_WAKE_WORD_SENSITIVITY_THRESHOLD,
    val activeAcousticSlot: String = AcousticProfileSlot.GENERAL.name,
    val calibrationConfidenceScore: Float = 0f,
    val probationCount: Int = 0,
    val probationStatus: String = ProfileVerificationState.STABLE_LKG.name,
    val lastChangeSummary: String = ""
) {
    fun sanitize(): LocalAutoCalibrationState {
        val safeMicGain = if (micGainSensitivity.isFinite()) {
            micGainSensitivity.coerceIn(WakeSensitivityAiTuner.MIN_SENSITIVITY, WakeSensitivityAiTuner.MAX_SENSITIVITY)
        } else {
            WakeWordDataStoreManager.DEFAULT_WAKE_WORD_SENSITIVITY
        }
        val safeOffset = if (ambientNoiseFloorOffsetDb.isFinite()) {
            ambientNoiseFloorOffsetDb.coerceIn(-25f, 25f)
        } else {
            0f
        }
        val safeGate = if (rmsNoiseGateDb.isFinite()) {
            rmsNoiseGateDb.coerceIn(-65f, -12f)
        } else {
            -46f
        }
        val safeSilence = if (silenceThresholdMs <= 0L) 0L else silenceThresholdMs.coerceIn(1500L, 15_000L)
        val safeWakeThresh = if (wakeSensitivityThreshold.isFinite()) {
            wakeSensitivityThreshold.coerceIn(
                AppSettingsManager.MIN_WAKE_WORD_SENSITIVITY_THRESHOLD,
                AppSettingsManager.MAX_WAKE_WORD_SENSITIVITY_THRESHOLD
            )
        } else {
            AppSettingsManager.DEFAULT_WAKE_WORD_SENSITIVITY_THRESHOLD
        }
        val safeConf = if (calibrationConfidenceScore.isFinite()) {
            calibrationConfidenceScore.coerceIn(0f, 1f)
        } else {
            0f
        }
        val safeSlot = runCatching { AcousticProfileSlot.valueOf(activeAcousticSlot).name }
            .getOrDefault(AcousticProfileSlot.GENERAL.name)
        val safeStatus = runCatching { ProfileVerificationState.valueOf(probationStatus).name }
            .getOrDefault(ProfileVerificationState.STABLE_LKG.name)
        return copy(
            micGainSensitivity = safeMicGain,
            ambientNoiseFloorOffsetDb = safeOffset,
            rmsNoiseGateDb = safeGate,
            silenceThresholdMs = safeSilence,
            wakeSensitivityThreshold = safeWakeThresh,
            activeAcousticSlot = safeSlot,
            calibrationConfidenceScore = safeConf,
            probationCount = probationCount.coerceIn(0, 5),
            probationStatus = safeStatus,
            lastChangeSummary = lastChangeSummary.take(280)
        )
    }
}

data class LocalSettingsAndVoiceState(
    val schemaVersion: Int = 1,
    val isTtsEnabled: Boolean = true,
    val selectedNeuralVoiceProfile: String = "Fenrir",
    val voiceEngineMode: String = "GEMINI_ORION",
    val selectedTtsEngine: String = AppSettingsManager.DEFAULT_SELECTED_TTS_ENGINE,
    val selectedTtsVoiceName: String = "",
    val ttsSpeechRate: Float = AppSettingsManager.DEFAULT_TTS_SPEECH_RATE,
    val ttsSpeechPitch: Float = AppSettingsManager.DEFAULT_TTS_SPEECH_PITCH,
    val autoCalibration: LocalAutoCalibrationState = LocalAutoCalibrationState(),
    val isHapticEnabled: Boolean = true,
    val isVisualPulseEnabled: Boolean = true,
    val updatedAtMs: Long = 0L
) {
    fun sanitize(): LocalSettingsAndVoiceState {
        val safeRate = if (ttsSpeechRate.isFinite()) {
            ttsSpeechRate.coerceIn(AppSettingsManager.MIN_TTS_SPEECH_RATE, AppSettingsManager.MAX_TTS_SPEECH_RATE)
        } else {
            AppSettingsManager.DEFAULT_TTS_SPEECH_RATE
        }
        val safePitch = if (ttsSpeechPitch.isFinite()) {
            ttsSpeechPitch.coerceIn(AppSettingsManager.MIN_TTS_SPEECH_PITCH, AppSettingsManager.MAX_TTS_SPEECH_PITCH)
        } else {
            AppSettingsManager.DEFAULT_TTS_SPEECH_PITCH
        }
        val safeProfile = selectedNeuralVoiceProfile.trim().ifBlank { "Fenrir" }
        val safeEngineMode = voiceEngineMode.trim().ifBlank { "GEMINI_ORION" }
        val safeTtsEngine = selectedTtsEngine.trim().ifBlank { AppSettingsManager.DEFAULT_SELECTED_TTS_ENGINE }
        return copy(
            schemaVersion = 1,
            selectedNeuralVoiceProfile = safeProfile,
            voiceEngineMode = safeEngineMode,
            selectedTtsEngine = safeTtsEngine,
            selectedTtsVoiceName = selectedTtsVoiceName.trim(),
            ttsSpeechRate = safeRate,
            ttsSpeechPitch = safePitch,
            autoCalibration = autoCalibration.sanitize(),
            updatedAtMs = updatedAtMs.coerceAtLeast(0L)
        )
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("schemaVersion", schemaVersion)
        put("isTtsEnabled", isTtsEnabled)
        put("selectedNeuralVoiceProfile", selectedNeuralVoiceProfile)
        put("voiceEngineMode", voiceEngineMode)
        put("selectedTtsEngine", selectedTtsEngine)
        put("selectedTtsVoiceName", selectedTtsVoiceName)
        put("ttsSpeechRate", ttsSpeechRate.toDouble())
        put("ttsSpeechPitch", ttsSpeechPitch.toDouble())
        put("isHapticEnabled", isHapticEnabled)
        put("isVisualPulseEnabled", isVisualPulseEnabled)
        put("updatedAtMs", updatedAtMs)
        put("autoCalibration", JSONObject().apply {
            put("micGainSensitivity", autoCalibration.micGainSensitivity.toDouble())
            put("ambientNoiseFloorOffsetDb", autoCalibration.ambientNoiseFloorOffsetDb.toDouble())
            put("rmsNoiseGateDb", autoCalibration.rmsNoiseGateDb.toDouble())
            put("silenceThresholdMs", autoCalibration.silenceThresholdMs)
            put("wakeSensitivityThreshold", autoCalibration.wakeSensitivityThreshold.toDouble())
            put("activeAcousticSlot", autoCalibration.activeAcousticSlot)
            put("calibrationConfidenceScore", autoCalibration.calibrationConfidenceScore.toDouble())
            put("probationCount", autoCalibration.probationCount)
            put("probationStatus", autoCalibration.probationStatus)
            put("lastChangeSummary", autoCalibration.lastChangeSummary)
        })
    }

    fun toFirestoreMap(): Map<String, Any> = hashMapOf(
        "schemaVersion" to schemaVersion,
        "isTtsEnabled" to isTtsEnabled,
        "selectedNeuralVoiceProfile" to selectedNeuralVoiceProfile,
        "voiceEngineMode" to voiceEngineMode,
        "selectedTtsEngine" to selectedTtsEngine,
        "selectedTtsVoiceName" to selectedTtsVoiceName,
        "ttsSpeechRate" to ttsSpeechRate.toDouble(),
        "ttsSpeechPitch" to ttsSpeechPitch.toDouble(),
        "isHapticEnabled" to isHapticEnabled,
        "isVisualPulseEnabled" to isVisualPulseEnabled,
        "updatedAtMs" to updatedAtMs,
        "micGainSensitivity" to autoCalibration.micGainSensitivity.toDouble(),
        "ambientNoiseFloorOffsetDb" to autoCalibration.ambientNoiseFloorOffsetDb.toDouble(),
        "rmsNoiseGateDb" to autoCalibration.rmsNoiseGateDb.toDouble(),
        "silenceThresholdMs" to autoCalibration.silenceThresholdMs,
        "wakeSensitivityThreshold" to autoCalibration.wakeSensitivityThreshold.toDouble(),
        "activeAcousticSlot" to autoCalibration.activeAcousticSlot,
        "calibrationConfidenceScore" to autoCalibration.calibrationConfidenceScore.toDouble(),
        "probationCount" to autoCalibration.probationCount,
        "probationStatus" to autoCalibration.probationStatus,
        "lastChangeSummary" to autoCalibration.lastChangeSummary
    )

    companion object {
        fun fromJson(obj: JSONObject): LocalSettingsAndVoiceState {
            val calObj = obj.optJSONObject("autoCalibration") ?: JSONObject()
            val cal = LocalAutoCalibrationState(
                micGainSensitivity = calObj.optDouble(
                    "micGainSensitivity",
                    WakeWordDataStoreManager.DEFAULT_WAKE_WORD_SENSITIVITY.toDouble()
                ).toFloat(),
                ambientNoiseFloorOffsetDb = calObj.optDouble("ambientNoiseFloorOffsetDb", 0.0).toFloat(),
                rmsNoiseGateDb = calObj.optDouble("rmsNoiseGateDb", -46.0).toFloat(),
                silenceThresholdMs = calObj.optLong("silenceThresholdMs", 2500L),
                wakeSensitivityThreshold = calObj.optDouble(
                    "wakeSensitivityThreshold",
                    AppSettingsManager.DEFAULT_WAKE_WORD_SENSITIVITY_THRESHOLD.toDouble()
                ).toFloat(),
                activeAcousticSlot = calObj.optString("activeAcousticSlot", AcousticProfileSlot.GENERAL.name),
                calibrationConfidenceScore = calObj.optDouble("calibrationConfidenceScore", 0.0).toFloat(),
                probationCount = calObj.optInt("probationCount", 0),
                probationStatus = calObj.optString("probationStatus", ProfileVerificationState.STABLE_LKG.name),
                lastChangeSummary = calObj.optString("lastChangeSummary", "")
            )
            return LocalSettingsAndVoiceState(
                schemaVersion = obj.optInt("schemaVersion", 1),
                isTtsEnabled = obj.optBoolean("isTtsEnabled", true),
                selectedNeuralVoiceProfile = obj.optString("selectedNeuralVoiceProfile", "Fenrir"),
                voiceEngineMode = obj.optString("voiceEngineMode", "GEMINI_ORION"),
                selectedTtsEngine = obj.optString("selectedTtsEngine", AppSettingsManager.DEFAULT_SELECTED_TTS_ENGINE),
                selectedTtsVoiceName = obj.optString("selectedTtsVoiceName", ""),
                ttsSpeechRate = obj.optDouble("ttsSpeechRate", AppSettingsManager.DEFAULT_TTS_SPEECH_RATE.toDouble()).toFloat(),
                ttsSpeechPitch = obj.optDouble("ttsSpeechPitch", AppSettingsManager.DEFAULT_TTS_SPEECH_PITCH.toDouble()).toFloat(),
                autoCalibration = cal,
                isHapticEnabled = obj.optBoolean("isHapticEnabled", true),
                isVisualPulseEnabled = obj.optBoolean("isVisualPulseEnabled", true),
                updatedAtMs = obj.optLong("updatedAtMs", 0L)
            ).sanitize()
        }

        fun fromFirestoreMap(map: Map<String, Any?>): LocalSettingsAndVoiceState {
            val cal = LocalAutoCalibrationState(
                micGainSensitivity = (map["micGainSensitivity"] as? Number)?.toFloat()
                    ?: WakeWordDataStoreManager.DEFAULT_WAKE_WORD_SENSITIVITY,
                ambientNoiseFloorOffsetDb = (map["ambientNoiseFloorOffsetDb"] as? Number)?.toFloat() ?: 0f,
                rmsNoiseGateDb = (map["rmsNoiseGateDb"] as? Number)?.toFloat() ?: -46f,
                silenceThresholdMs = (map["silenceThresholdMs"] as? Number)?.toLong() ?: 2500L,
                wakeSensitivityThreshold = (map["wakeSensitivityThreshold"] as? Number)?.toFloat()
                    ?: AppSettingsManager.DEFAULT_WAKE_WORD_SENSITIVITY_THRESHOLD,
                activeAcousticSlot = (map["activeAcousticSlot"] as? String) ?: AcousticProfileSlot.GENERAL.name,
                calibrationConfidenceScore = (map["calibrationConfidenceScore"] as? Number)?.toFloat() ?: 0f,
                probationCount = (map["probationCount"] as? Number)?.toInt() ?: 0,
                probationStatus = (map["probationStatus"] as? String) ?: ProfileVerificationState.STABLE_LKG.name,
                lastChangeSummary = (map["lastChangeSummary"] as? String).orEmpty()
            )
            return LocalSettingsAndVoiceState(
                schemaVersion = (map["schemaVersion"] as? Number)?.toInt() ?: 1,
                isTtsEnabled = (map["isTtsEnabled"] as? Boolean) ?: true,
                selectedNeuralVoiceProfile = (map["selectedNeuralVoiceProfile"] as? String) ?: "Fenrir",
                voiceEngineMode = (map["voiceEngineMode"] as? String) ?: "GEMINI_ORION",
                selectedTtsEngine = (map["selectedTtsEngine"] as? String) ?: AppSettingsManager.DEFAULT_SELECTED_TTS_ENGINE,
                selectedTtsVoiceName = (map["selectedTtsVoiceName"] as? String).orEmpty(),
                ttsSpeechRate = (map["ttsSpeechRate"] as? Number)?.toFloat() ?: AppSettingsManager.DEFAULT_TTS_SPEECH_RATE,
                ttsSpeechPitch = (map["ttsSpeechPitch"] as? Number)?.toFloat() ?: AppSettingsManager.DEFAULT_TTS_SPEECH_PITCH,
                autoCalibration = cal,
                isHapticEnabled = (map["isHapticEnabled"] as? Boolean) ?: true,
                isVisualPulseEnabled = (map["isVisualPulseEnabled"] as? Boolean) ?: true,
                updatedAtMs = (map["updatedAtMs"] as? Number)?.toLong() ?: System.currentTimeMillis()
            ).sanitize()
        }
    }
}

object LocalSettingsAndVoiceStore {
    private const val TAG = "LocalSettingsVoiceStore"
    private const val DIR_NAME = "local_state"
    private const val FILE_NAME = "local_settings_and_voice.json"
    private const val TMP_FILE_NAME = "local_settings_and_voice.json.tmp"
    private const val FIRESTORE_SUBCOLLECTION = "local_state"
    private const val FIRESTORE_DOC_ID = "settings_and_voice"

    private val ioLock = Any()
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow(LocalSettingsAndVoiceState())
    val state: StateFlow<LocalSettingsAndVoiceState> = _state.asStateFlow()

    @Volatile
    private var loadedFromDisk = false

    @Volatile
    private var wasFileMissingOnBoot = false

    @Volatile
    private var hasExplicitLocalWriteSinceBoot = false

    @Volatile
    private var hasAttemptedFirestoreSeed = false

    fun resolveStorageFile(context: Context): File {
        val dir = File((context.applicationContext ?: context).filesDir, DIR_NAME)
        return File(dir, FILE_NAME)
    }

    /**
     * Synchronously loads `local_settings_and_voice.json` on cold boot before Firebase/Auth init.
     * Always sets `isTtsEnabled` to `true` on initial install unless explicitly persisted as `false`.
     */
    fun ensureLoadedSynchronously(context: Context): LocalSettingsAndVoiceState {
        val appCtx = context.applicationContext ?: context
        synchronized(ioLock) {
            if (loadedFromDisk) {
                return _state.value
            }
            val targetFile = resolveStorageFile(appCtx)
            if (targetFile.exists() && targetFile.length() > 0L) {
                val parsed = runCatching {
                    val raw = targetFile.readText(Charsets.UTF_8)
                    LocalSettingsAndVoiceState.fromJson(JSONObject(raw))
                }.getOrNull()
                if (parsed != null) {
                    _state.value = parsed
                    loadedFromDisk = true
                    wasFileMissingOnBoot = false
                    return parsed
                }
            }

            // Missing or unreadable file on boot -> seed defaults synchronously from local prefs (with TTS default ON = true)
            wasFileMissingOnBoot = true
            val appPrefs = appCtx.getSharedPreferences("gemini_wake_settings", Context.MODE_PRIVATE)
            val profile = appPrefs.getString(AppSettingsManager.KEY_SELECTED_ORION_VOICE_PERSONA, null)
                ?.trim()?.takeIf { it.isNotBlank() }
                ?: appPrefs.getString("selected_voice", "Fenrir")?.trim()?.takeIf { it.isNotBlank() }
                ?: "Fenrir"
            val engineMode = appPrefs.getString("voice_engine_mode", "GEMINI_ORION")?.trim().orEmpty()
                .ifBlank { "GEMINI_ORION" }
            val ttsEngine = appPrefs.getString(
                AppSettingsManager.KEY_SELECTED_TTS_ENGINE,
                AppSettingsManager.DEFAULT_SELECTED_TTS_ENGINE
            ).orEmpty().ifBlank { AppSettingsManager.DEFAULT_SELECTED_TTS_ENGINE }
            val ttsVoice = appPrefs.getString(AppSettingsManager.KEY_SELECTED_TTS_VOICE_NAME, "").orEmpty()
            val ttsRate = appPrefs.getFloat(AppSettingsManager.KEY_TTS_SPEECH_RATE, AppSettingsManager.DEFAULT_TTS_SPEECH_RATE)
            val ttsPitch = appPrefs.getFloat(AppSettingsManager.KEY_TTS_SPEECH_PITCH, AppSettingsManager.DEFAULT_TTS_SPEECH_PITCH)
            val wakeThresh = appPrefs.getFloat(
                AppSettingsManager.KEY_WAKE_WORD_SENSITIVITY_THRESHOLD,
                AppSettingsManager.DEFAULT_WAKE_WORD_SENSITIVITY_THRESHOLD
            )
            // Default Voice ON (`true`) unless the user explicitly persisted a local toggle earlier
            val defaultTtsOn = if (appPrefs.contains("auto_speak_enabled")) {
                appPrefs.getBoolean("auto_speak_enabled", true)
            } else {
                true
            }
            val initial = LocalSettingsAndVoiceState(
                isTtsEnabled = defaultTtsOn,
                selectedNeuralVoiceProfile = profile,
                voiceEngineMode = engineMode,
                selectedTtsEngine = ttsEngine,
                selectedTtsVoiceName = ttsVoice,
                ttsSpeechRate = ttsRate,
                ttsSpeechPitch = ttsPitch,
                autoCalibration = LocalAutoCalibrationState(
                    wakeSensitivityThreshold = wakeThresh
                ),
                isHapticEnabled = true,
                isVisualPulseEnabled = true,
                updatedAtMs = 0L
            ).sanitize()

            _state.value = initial
            loadedFromDisk = true
            writeAtomicallyLocked(appCtx, initial)
            return initial
        }
    }

    /**
     * Atomically updates local state and persists to `local_settings_and_voice.json` immediately.
     * Cloud backup is strictly a non-blocking one-way mirror.
     */
    fun updateAndPersist(
        context: Context,
        mirrorToCloud: Boolean = true,
        transform: (LocalSettingsAndVoiceState) -> LocalSettingsAndVoiceState
    ): LocalSettingsAndVoiceState {
        val appCtx = context.applicationContext ?: context
        val updated = synchronized(ioLock) {
            if (!loadedFromDisk) {
                ensureLoadedSynchronously(appCtx)
            }
            hasExplicitLocalWriteSinceBoot = true
            val next = transform(_state.value)
                .copy(updatedAtMs = System.currentTimeMillis())
                .sanitize()
            _state.value = next
            writeAtomicallyLocked(appCtx, next)
            next
        }
        if (mirrorToCloud) {
            mirrorToFirestoreBackupNonBlocking(appCtx, updated)
        }
        return updated
    }

    /**
     * Seeds ONCE from Firestore ONLY if `local_settings_and_voice.json` was missing on boot
     * and the user has not already modified local settings on this device.
     * Never blocks local reads and never overwrites an existing local file.
     */
    fun seedFromFirestoreOnceIfLocalMissingAsync(
        context: Context,
        onSeeded: ((LocalSettingsAndVoiceState) -> Unit)? = null
    ) {
        val appCtx = context.applicationContext ?: context
        ensureLoadedSynchronously(appCtx)
        if (!wasFileMissingOnBoot || hasExplicitLocalWriteSinceBoot || hasAttemptedFirestoreSeed) {
            return
        }
        hasAttemptedFirestoreSeed = true
        val uid = runCatching { FirebaseAuth.getInstance().currentUser?.uid }.getOrNull()
            ?.trim()?.takeIf { it.isNotEmpty() } ?: return

        ioScope.launch {
            runCatching {
                val dbId = appCtx.getString(com.example.R.string.firestore_database_id)
                val docSnap = FirebaseFirestore.getInstance(dbId)
                    .collection("users")
                    .document(uid)
                    .collection(FIRESTORE_SUBCOLLECTION)
                    .document(FIRESTORE_DOC_ID)
                    .get()
                    .await()
                val remoteData = docSnap.data
                if (docSnap.exists() && !remoteData.isNullOrEmpty()) {
                    val seededState = synchronized(ioLock) {
                        if (!wasFileMissingOnBoot || hasExplicitLocalWriteSinceBoot) {
                            null
                        } else {
                            val parsed = LocalSettingsAndVoiceState.fromFirestoreMap(remoteData)
                            _state.value = parsed
                            writeAtomicallyLocked(appCtx, parsed)
                            wasFileMissingOnBoot = false
                            parsed
                        }
                    }
                    if (seededState != null) {
                        onSeeded?.invoke(seededState)
                    }
                }
            }.onFailure { err ->
                com.example.ui.auth.AuthRepository.onFirestorePermissionDenied(appCtx, err)
                Log.d(TAG, "Optional one-time Firestore seed skipped/unavailable offline: ${err.message}")
            }
        }
    }

    /**
     * Atomically resets `local_settings_and_voice.json` back to factory defaults on device flash storage.
     * Never wipes Room chats, pinned turns, or local attachments/exports.
     */
    fun resetToDefaults(context: Context): LocalSettingsAndVoiceState {
        val appCtx = context.applicationContext ?: context
        val resetSnapshot = LocalSettingsAndVoiceState(
            updatedAtMs = System.currentTimeMillis()
        ).sanitize()
        synchronized(ioLock) {
            _state.value = resetSnapshot
            loadedFromDisk = true
            wasFileMissingOnBoot = false
            hasExplicitLocalWriteSinceBoot = true
            writeAtomicallyLocked(appCtx, resetSnapshot)
        }
        return resetSnapshot
    }

    private fun mirrorToFirestoreBackupNonBlocking(
        context: Context,
        snapshot: LocalSettingsAndVoiceState
    ) {
        val uid = runCatching { FirebaseAuth.getInstance().currentUser?.uid }.getOrNull()
            ?.trim()?.takeIf { it.isNotEmpty() } ?: return
        ioScope.launch {
            runCatching {
                val dbId = context.getString(com.example.R.string.firestore_database_id)
                FirebaseFirestore.getInstance(dbId)
                    .collection("users")
                    .document(uid)
                    .collection(FIRESTORE_SUBCOLLECTION)
                    .document(FIRESTORE_DOC_ID)
                    .set(snapshot.toFirestoreMap())
                    .await()
            }.onFailure { err ->
                com.example.ui.auth.AuthRepository.onFirestorePermissionDenied(context, err)
            }
        }
    }

    private fun writeAtomicallyLocked(context: Context, snapshot: LocalSettingsAndVoiceState) {
        try {
            val dir = File(context.filesDir, DIR_NAME)
            if (!dir.exists()) {
                dir.mkdirs()
            }
            val target = File(dir, FILE_NAME)
            val tmp = File(dir, TMP_FILE_NAME)
            val payload = snapshot.toJson().toString(2).toByteArray(Charsets.UTF_8)
            FileOutputStream(tmp, false).use { fos ->
                fos.write(payload)
                fos.flush()
                runCatching { fos.fd.sync() }
            }
            try {
                Files.move(
                    tmp.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                )
            } catch (_: AtomicMoveNotSupportedException) {
                if (!tmp.renameTo(target)) {
                    Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Failed atomic write to local_settings_and_voice.json: ${t.message}")
        }
    }
}
