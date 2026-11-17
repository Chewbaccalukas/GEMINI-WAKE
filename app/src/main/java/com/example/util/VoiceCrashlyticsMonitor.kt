package com.example.util

import android.content.Context
import android.os.Build
import android.util.Log
import com.example.BuildConfig
import com.google.firebase.crashlytics.FirebaseCrashlytics
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import timber.log.Timber
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Tagged non-fatal diagnostic exception used both for caught voice-assistant runtime anomalies
 * (when no underlying [Throwable] instance was thrown, e.g., SpeechRecognizer binder error codes or
 * watchdog stalls) and for user-triggered Settings Diagnostics verification.
 */
class VoiceAssistantDiagnosticException(
    val component: String,
    val operation: String,
    message: String,
    cause: Throwable? = null
) : RuntimeException("[$component::$operation] $message", cause)

data class RecordedVoiceExceptionEntry(
    val timestampEpochMs: Long,
    val formattedTimestamp: String,
    val component: String,
    val operation: String,
    val exceptionClass: String,
    val message: String,
    val metadataSummary: String
)

data class CrashlyticsTelemetrySnapshot(
    val collectionEnabled: Boolean = true,
    val verboseBreadcrumbsEnabled: Boolean = true,
    val firebaseSdkAvailable: Boolean = false,
    val recordedNonFatalCount: Int = 0,
    val recordedBreadcrumbCount: Int = 0,
    val customKeys: Map<String, String> = emptyMap(),
    val recentBreadcrumbs: List<String> = emptyList(),
    val recentNonFatals: List<RecordedVoiceExceptionEntry> = emptyList()
)

/**
 * Centralized Firebase Crashlytics stability monitor for Gemi's voice-activated assistant pipeline
 * (`WakeWordVoiceService`, `LocalKeywordSpotterEngine`, `WakeWordManager`,
 * `SpeechRecognitionCoordinator`, `VoiceCommandDispatcher`, `AudioRecorder`,
 * `TextToSpeechManager`, `StreamingVoicePlayer`, and `MainViewModel`).
 *
 * Safely bridges all calls to [FirebaseCrashlytics] while maintaining a bounded, thread-safe
 * in-memory mirror so Settings -> Diagnostics and local Robolectric unit tests can inspect
 * recorded non-fatal exceptions, custom keys, and state breadcrumbs deterministically.
 */
object VoiceCrashlyticsMonitor {

    private const val TAG = "VoiceCrashlytics"
    const val MAX_RECENT_BREADCRUMBS = 40
    const val MAX_RECENT_NON_FATALS = 25

    private val lock = Any()
    private val customKeysMap = ConcurrentHashMap<String, String>()
    private val breadcrumbsRing = ArrayDeque<String>(MAX_RECENT_BREADCRUMBS)
    private val nonFatalsRing = ArrayDeque<RecordedVoiceExceptionEntry>(MAX_RECENT_NON_FATALS)

    @Volatile
    private var collectionEnabledInternal: Boolean = true

    @Volatile
    private var verboseBreadcrumbsEnabledInternal: Boolean = true

    @Volatile
    private var firebaseSdkAvailableInternal: Boolean = false

    @Volatile
    private var totalNonFatalCount: Int = 0

    @Volatile
    private var totalBreadcrumbCount: Int = 0

    @Volatile
    private var isUncaughtHookInstalled: Boolean = false

    @Volatile
    private var installedTimberTree: Timber.Tree? = null

    private val _telemetrySnapshot = MutableStateFlow(CrashlyticsTelemetrySnapshot())
    val telemetrySnapshot: StateFlow<CrashlyticsTelemetrySnapshot> = _telemetrySnapshot.asStateFlow()

    private fun resolveCrashlyticsInstance(): FirebaseCrashlytics? {
        return try {
            FirebaseCrashlytics.getInstance().also {
                firebaseSdkAvailableInternal = true
            }
        } catch (_: Throwable) {
            firebaseSdkAvailableInternal = false
            null
        }
    }

    /**
     * Initializes Crashlytics collection state from [AppSettingsManager], seeds baseline hardware &
     * release metadata (`SM-N981U` / build profile, `versionCode = 34`), plants the Crashlytics
     * [Timber.Tree], and installs an uncaught exception enrichment hook that flushes final voice
     * pipeline state before delegating to the previous handler.
     */
    fun initialize(context: Context) {
        val appCtx = context.applicationContext ?: context
        runCatching { AppSettingsManager.ensureInitialized(appCtx) }
        val enabled = AppSettingsManager.isCrashlyticsCollectionEnabled(appCtx)
        val verbose = AppSettingsManager.isCrashlyticsVerboseVoiceLogsEnabled(appCtx)
        collectionEnabledInternal = enabled
        verboseBreadcrumbsEnabledInternal = verbose

        val crashlytics = resolveCrashlyticsInstance()
        runCatching {
            crashlytics?.isCrashlyticsCollectionEnabled = enabled
        }

        setBaselineDeviceAndReleaseKeys()
        installTimberBridgeIfNeeded()
        installUncaughtExceptionEnrichmentHookIfNeeded()
        refreshSnapshot()
    }

    private fun setBaselineDeviceAndReleaseKeys() {
        val deviceLabel = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
        setVoiceCustomKey("app_version_code", BuildConfig.VERSION_CODE.toString())
        setVoiceCustomKey("app_version_name", BuildConfig.VERSION_NAME)
        setVoiceCustomKey("device_model", deviceLabel.ifBlank { "SM-N981U" })
        setVoiceCustomKey("android_sdk_int", Build.VERSION.SDK_INT.toString())
        customKeysMap.putIfAbsent("voice_loop_state", "PAUSED_OR_IDLE")
        customKeysMap.putIfAbsent("wake_handoff_stage", "IDLE")
        customKeysMap.putIfAbsent("wake_service_running", "false")
    }

    private fun installTimberBridgeIfNeeded() {
        synchronized(lock) {
            if (installedTimberTree != null) return
            val tree = object : Timber.Tree() {
                override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
                    if (!collectionEnabledInternal) return
                    val cleanTag = tag ?: "GemiVoice"
                    val isVoiceRelated = cleanTag.contains("Speech", ignoreCase = true) ||
                        cleanTag.contains("Wake", ignoreCase = true) ||
                        cleanTag.contains("Voice", ignoreCase = true) ||
                        cleanTag.contains("Audio", ignoreCase = true) ||
                        cleanTag.contains("TTS", ignoreCase = true) ||
                        message.contains("[SR-Trace]", ignoreCase = true)
                    if (t != null && priority >= Log.WARN) {
                        recordVoiceException(
                            component = cleanTag,
                            operation = "timber_log",
                            throwable = t,
                            metadata = mapOf("log_message" to message.take(160))
                        )
                    } else if (priority >= Log.WARN && isVoiceRelated) {
                        logVoiceBreadcrumb("TIMBER_${priorityLabel(priority)}:$cleanTag", message)
                    }
                }
            }
            runCatching {
                Timber.plant(tree)
                installedTimberTree = tree
            }
        }
    }

    private fun priorityLabel(priority: Int): String = when (priority) {
        Log.WARN -> "WARN"
        Log.ERROR -> "ERROR"
        Log.ASSERT -> "WTF"
        else -> "INFO"
    }

    private fun installUncaughtExceptionEnrichmentHookIfNeeded() {
        if (isUncaughtHookInstalled) return
        synchronized(lock) {
            if (isUncaughtHookInstalled) return
            val previous = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
                runCatching {
                    if (collectionEnabledInternal) {
                        setVoiceCustomKey("fatal_crash_thread", thread.name)
                        logVoiceBreadcrumb(
                            stage = "UNCAUGHT_FATAL_EXCEPTION",
                            details = "thread=${thread.name} type=${throwable::class.java.simpleName} msg=${throwable.message?.take(120)}"
                        )
                    }
                }
                previous?.uncaughtException(thread, throwable)
            }
            isUncaughtHookInstalled = true
        }
    }

    /**
     * Updates whether Firebase Crashlytics collection is enabled and persists via [AppSettingsManager].
     */
    fun setCollectionEnabled(context: Context?, enabled: Boolean) {
        collectionEnabledInternal = enabled
        if (context != null) {
            AppSettingsManager.setCrashlyticsCollectionEnabled(context, enabled)
        }
        runCatching {
            resolveCrashlyticsInstance()?.isCrashlyticsCollectionEnabled = enabled
        }
        refreshSnapshot()
    }

    /**
     * Updates whether verbose voice pipeline state breadcrumbs & custom keys are attached to Crashlytics reports.
     */
    fun setVerboseVoiceLogsEnabled(context: Context?, enabled: Boolean) {
        verboseBreadcrumbsEnabledInternal = enabled
        if (context != null) {
            AppSettingsManager.setCrashlyticsVerboseVoiceLogsEnabled(context, enabled)
        }
        if (enabled && collectionEnabledInternal) {
            logVoiceBreadcrumb("VERBOSE_DIAGNOSTICS_ENABLED", "Verbose voice state breadcrumbs enabled")
        } else {
            refreshSnapshot()
        }
    }

    val isCollectionEnabled: Boolean
        get() = collectionEnabledInternal

    val isVerboseVoiceLogsEnabled: Boolean
        get() = verboseBreadcrumbsEnabledInternal

    /**
     * Sets a structured custom key in both the local mirror and [FirebaseCrashlytics] (when enabled).
     */
    fun setVoiceCustomKey(key: String, value: String) {
        val cleanKey = key.trim().take(64)
        if (cleanKey.isEmpty()) return
        val cleanVal = value.trim().take(256)
        customKeysMap[cleanKey] = cleanVal
        if (collectionEnabledInternal) {
            runCatching {
                resolveCrashlyticsInstance()?.setCustomKey(cleanKey, cleanVal)
            }
        }
        refreshSnapshot()
    }

    /**
     * Records a sanitized voice-assistant state breadcrumb (never logging raw private chat bodies)
     * when both Crashlytics collection and verbose voice breadcrumbs are enabled.
     */
    fun logVoiceBreadcrumb(stage: String, details: String) {
        if (!collectionEnabledInternal || !verboseBreadcrumbsEnabledInternal) return
        val now = System.currentTimeMillis()
        val timeLabel = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date(now))
        val cleanStage = stage.trim().take(64)
        val cleanDetails = details.trim().replace('\n', ' ').take(220)
        val line = "[$timeLabel] $cleanStage | $cleanDetails"

        synchronized(lock) {
            totalBreadcrumbCount++
            while (breadcrumbsRing.size >= MAX_RECENT_BREADCRUMBS) {
                breadcrumbsRing.removeFirst()
            }
            breadcrumbsRing.addLast(line)
        }
        runCatching {
            resolveCrashlyticsInstance()?.log("$cleanStage: $cleanDetails")
        }
        refreshSnapshot()
    }

    /**
     * Records a caught runtime exception from any voice-activated assistant subsystem into
     * Firebase Crashlytics (`recordException`) along with contextual metadata keys.
     */
    fun recordVoiceException(
        component: String,
        operation: String,
        throwable: Throwable,
        metadata: Map<String, String> = emptyMap()
    ) {
        if (throwable is kotlinx.coroutines.CancellationException) return
        if (!collectionEnabledInternal) return
        val now = System.currentTimeMillis()
        val stamp = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date(now))
        val cleanComponent = component.trim().ifBlank { "VoicePipeline" }
        val cleanOperation = operation.trim().ifBlank { "execution" }
        val metaSummary = metadata.entries.joinToString(", ") { "${it.key}=${it.value.take(64)}" }

        val entry = RecordedVoiceExceptionEntry(
            timestampEpochMs = now,
            formattedTimestamp = stamp,
            component = cleanComponent,
            operation = cleanOperation,
            exceptionClass = throwable::class.java.simpleName.ifBlank { "Throwable" },
            message = (throwable.message ?: "No message").take(200),
            metadataSummary = metaSummary
        )

        synchronized(lock) {
            totalNonFatalCount++
            while (nonFatalsRing.size >= MAX_RECENT_NON_FATALS) {
                nonFatalsRing.removeFirst()
            }
            nonFatalsRing.addLast(entry)
        }

        customKeysMap["last_voice_error_component"] = cleanComponent
        customKeysMap["last_voice_error_operation"] = cleanOperation
        metadata.forEach { (k, v) ->
            val safeKey = "voice_${k.trim().take(48)}"
            customKeysMap[safeKey] = v.trim().take(128)
        }

        runCatching {
            val crashlytics = resolveCrashlyticsInstance()
            if (crashlytics != null) {
                crashlytics.setCustomKey("last_voice_error_component", cleanComponent)
                crashlytics.setCustomKey("last_voice_error_operation", cleanOperation)
                if (verboseBreadcrumbsEnabledInternal) {
                    metadata.forEach { (k, v) ->
                        crashlytics.setCustomKey("voice_${k.trim().take(48)}", v.trim().take(128))
                    }
                    crashlytics.log("NON_FATAL [$cleanComponent::$cleanOperation] ${entry.exceptionClass}: ${entry.message}")
                }
                crashlytics.recordException(throwable)
            }
        }
        refreshSnapshot()
    }

    /**
     * Convenience helper for recording non-throwable voice runtime errors (e.g., `SpeechRecognizer`
     * hardware/binder error codes, `AudioRecord` negative read codes, or watchdog stalls).
     */
    fun recordVoiceAnomaly(
        component: String,
        operation: String,
        reason: String,
        metadata: Map<String, String> = emptyMap()
    ) {
        if (!collectionEnabledInternal) return
        val synthetic = VoiceAssistantDiagnosticException(
            component = component,
            operation = operation,
            message = reason
        )
        recordVoiceException(
            component = component,
            operation = operation,
            throwable = synthetic,
            metadata = metadata
        )
    }

    /**
     * Creates a [CoroutineExceptionHandler] that automatically reports uncaught coroutine failures
     * in voice-assistant scopes to Crashlytics before allowing supervisor isolation to continue.
     */
    fun createVoiceCoroutineExceptionHandler(
        component: String,
        operation: String = "coroutine_scope"
    ): CoroutineExceptionHandler = CoroutineExceptionHandler { _, throwable ->
        Log.e(TAG, "Uncaught coroutine exception in $component ($operation): ${throwable.message}", throwable)
        recordVoiceException(
            component = component,
            operation = operation,
            throwable = throwable,
            metadata = mapOf("uncaught_coroutine" to "true")
        )
    }

    /**
     * Triggered from Settings -> Diagnostics to verify end-to-end non-fatal Crashlytics telemetry
     * without crashing or interrupting active voice sessions.
     */
    fun recordTestNonFatalDiagnostic(deviceProfile: String = "${Build.MANUFACTURER} ${Build.MODEL}".trim()): RecordedVoiceExceptionEntry? {
        if (!collectionEnabledInternal) return null
        val diagException = VoiceAssistantDiagnosticException(
            component = "SettingsDiagnostics",
            operation = "manual_verification_probe",
            message = "Verified Crashlytics voice stability pipeline on $deviceProfile (v${BuildConfig.VERSION_NAME} / code ${BuildConfig.VERSION_CODE})"
        )
        recordVoiceException(
            component = "SettingsDiagnostics",
            operation = "manual_verification_probe",
            throwable = diagException,
            metadata = mapOf(
                "probe" to "manual_test_non_fatal",
                "version_code" to BuildConfig.VERSION_CODE.toString()
            )
        )
        return synchronized(lock) { nonFatalsRing.lastOrNull() }
    }

    /**
     * Clears the in-memory session mirror counters & ring buffers (used in Settings Diagnostics & tests).
     */
    fun clearSessionMirror(resetTogglesForTesting: Boolean = false) {
        synchronized(lock) {
            breadcrumbsRing.clear()
            nonFatalsRing.clear()
            totalNonFatalCount = 0
            totalBreadcrumbCount = 0
        }
        customKeysMap.clear()
        if (resetTogglesForTesting) {
            collectionEnabledInternal = true
            verboseBreadcrumbsEnabledInternal = true
        }
        setBaselineDeviceAndReleaseKeys()
        refreshSnapshot()
    }

    private fun refreshSnapshot() {
        val (crumbs, errors, nonFatalTotal, crumbTotal) = synchronized(lock) {
            Quadruple(
                breadcrumbsRing.toList(),
                nonFatalsRing.toList().asReversed(),
                totalNonFatalCount,
                totalBreadcrumbCount
            )
        }
        _telemetrySnapshot.value = CrashlyticsTelemetrySnapshot(
            collectionEnabled = collectionEnabledInternal,
            verboseBreadcrumbsEnabled = verboseBreadcrumbsEnabledInternal,
            firebaseSdkAvailable = firebaseSdkAvailableInternal,
            recordedNonFatalCount = nonFatalTotal,
            recordedBreadcrumbCount = crumbTotal,
            customKeys = customKeysMap.toMap(),
            recentBreadcrumbs = crumbs.asReversed(),
            recentNonFatals = errors
        )
    }

    private data class Quadruple<A, B, C, D>(
        val first: A,
        val second: B,
        val third: C,
        val fourth: D
    )
}
