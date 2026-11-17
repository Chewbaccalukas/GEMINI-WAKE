package com.example.voice

import android.Manifest
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Result of checking required runtime permissions (`RECORD_AUDIO` and API 33+ `POST_NOTIFICATIONS`)
 * before starting `WakeWordVoiceService`, performing audio operations, or executing wake-word intent routing.
 */
data class PermissionCheckResult(
    val isGranted: Boolean,
    val missingPermissions: List<String>,
    val hasRecordAudio: Boolean,
    val hasPostNotifications: Boolean
)

/**
 * Result of checking whether system battery savers or app-specific battery optimizations
 * are restricting background wake-word listening.
 */
data class BatteryOptimizationStatus(
    val isIgnoringBatteryOptimizations: Boolean,
    val isPowerSaveModeActive: Boolean,
    val isAppBackgroundRestricted: Boolean,
    val isRestricted: Boolean,
    val statusSummary: String
)

/**
 * Centralized permission-gate & battery-optimization helper that wraps all wake-word service
 * activation calls, audio capture operations, and wake-word intent routing to verify:
 * 1. `RECORD_AUDIO` and `POST_NOTIFICATIONS` (on Android 13 / API 33+) runtime permissions.
 * 2. System Battery Optimization status (`PowerManager.isIgnoringBatteryOptimizations`,
 *    `PowerManager.isPowerSaveMode`, and `ActivityManager.isBackgroundRestricted`), alerting users
 *    when background wake-word listening is restricted by system battery savers.
 *
 * Ensures graceful degradation if permissions are missing and triggers in-app request/alert dialogs
 * rather than allowing `startForegroundService()` or background listening to fail silently.
 */
object PermissionGuard {
    private const val TAG = "PermissionGuard"

    /**
     * Optional override for JVM/Robolectric tests (`true` = force granted, `false` = force denied, `null` = check OS).
     */
    @Volatile
    var permissionOverrideForTesting: Boolean? = null

    /**
     * Optional override for battery optimization restriction tests (`true` = force restricted,
     * `false` = force unrestricted, `null` = query OS PowerManager / ActivityManager).
     */
    @Volatile
    var batteryOptimizationRestrictedOverrideForTesting: Boolean? = null

    @Volatile
    var blockedServiceActivationCount: Int = 0
        private set

    @Volatile
    var blockedAudioOperationCount: Int = 0
        private set

    @Volatile
    var blockedIntentRoutingCount: Int = 0
        private set

    @Volatile
    var batteryRestrictionAlertCount: Int = 0
        private set

    private val _lastBlockedPermissions = MutableStateFlow<List<String>>(emptyList())
    val lastBlockedPermissions: StateFlow<List<String>> = _lastBlockedPermissions.asStateFlow()

    private val _lastBlockedReason = MutableStateFlow<String?>(null)
    val lastBlockedReason: StateFlow<String?> = _lastBlockedReason.asStateFlow()

    private val _lastBatteryOptimizationStatus = MutableStateFlow<BatteryOptimizationStatus?>(null)
    val lastBatteryOptimizationStatus: StateFlow<BatteryOptimizationStatus?> =
        _lastBatteryOptimizationStatus.asStateFlow()

    /**
     * Global listener notified whenever a guarded service activation, audio operation, or intent
     * routing call is blocked due to missing `RECORD_AUDIO` or `POST_NOTIFICATIONS` permissions.
     * Used by `MainViewModel` to surface the in-app permission request rationale dialog.
     */
    @Volatile
    var onGlobalMissingPermissionsDetected: ((missingPermissions: List<String>, reason: String) -> Unit)? = null

    /**
     * Global listener notified whenever [checkBatteryOptimization] or
     * [guardBackgroundWakeListeningWithBatteryCheck] detects that system battery savers are
     * restricting background wake-word listening.
     */
    @Volatile
    var onBatteryOptimizationRestrictedDetected: ((status: BatteryOptimizationStatus, reason: String) -> Unit)? = null

    /**
     * Evaluates whether `RECORD_AUDIO` and `POST_NOTIFICATIONS` (API 33+) are currently granted.
     */
    fun checkPermissions(context: Context): PermissionCheckResult {
        val effectiveOverride = permissionOverrideForTesting
            ?: WakeWordVoiceService.permissionCheckOverrideForTesting
        if (effectiveOverride == true) {
            return PermissionCheckResult(
                isGranted = true,
                missingPermissions = emptyList(),
                hasRecordAudio = true,
                hasPostNotifications = true
            )
        }
        if (effectiveOverride == false) {
            val missing = buildList {
                add(Manifest.permission.RECORD_AUDIO)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    add(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
            return PermissionCheckResult(
                isGranted = false,
                missingPermissions = missing,
                hasRecordAudio = false,
                hasPostNotifications = false
            )
        }

        val hasAudio = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        val hasNotifications = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

        val missing = buildList {
            if (!hasAudio) add(Manifest.permission.RECORD_AUDIO)
            if (!hasNotifications && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        return PermissionCheckResult(
            isGranted = missing.isEmpty(),
            missingPermissions = missing,
            hasRecordAudio = hasAudio,
            hasPostNotifications = hasNotifications
        )
    }

    /**
     * Evaluates whether system battery savers or app battery optimizations are restricting
     * the app's ability to run background wake-word listening.
     */
    fun checkBatteryOptimization(context: Context): BatteryOptimizationStatus {
        val override = batteryOptimizationRestrictedOverrideForTesting
        if (override == true) {
            val restrictedStatus = BatteryOptimizationStatus(
                isIgnoringBatteryOptimizations = false,
                isPowerSaveModeActive = true,
                isAppBackgroundRestricted = true,
                isRestricted = true,
                statusSummary = "Background wake-word listening is restricted by system Battery Optimization / Power Saver."
            )
            _lastBatteryOptimizationStatus.value = restrictedStatus
            return restrictedStatus
        }
        if (override == false) {
            val unrestrictedStatus = BatteryOptimizationStatus(
                isIgnoringBatteryOptimizations = true,
                isPowerSaveModeActive = false,
                isAppBackgroundRestricted = false,
                isRestricted = false,
                statusSummary = "Unrestricted: Background wake-word listening is exempt from battery optimizations."
            )
            _lastBatteryOptimizationStatus.value = unrestrictedStatus
            return unrestrictedStatus
        }

        val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager

        val isIgnoringOptimizations = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && powerManager != null) {
                powerManager.isIgnoringBatteryOptimizations(context.packageName)
            } else {
                true
            }
        } catch (_: Throwable) {
            true
        }

        val isPowerSaveMode = try {
            powerManager?.isPowerSaveMode == true
        } catch (_: Throwable) {
            false
        }

        val isBgRestricted = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && activityManager != null) {
                activityManager.isBackgroundRestricted
            } else {
                false
            }
        } catch (_: Throwable) {
            false
        }

        val isRestricted = !isIgnoringOptimizations || isPowerSaveMode || isBgRestricted
        val reasons = buildList {
            if (!isIgnoringOptimizations) add("Battery Optimization Active")
            if (isPowerSaveMode) add("System Power Saver On")
            if (isBgRestricted) add("Background Execution Restricted")
        }
        val summary = if (isRestricted) {
            "Background wake-word listening may be interrupted (${reasons.joinToString(", ")}). Set battery usage to Unrestricted."
        } else {
            "Unrestricted: Background wake-word listening is active without battery restrictions."
        }

        val status = BatteryOptimizationStatus(
            isIgnoringBatteryOptimizations = isIgnoringOptimizations,
            isPowerSaveModeActive = isPowerSaveMode,
            isAppBackgroundRestricted = isBgRestricted,
            isRestricted = isRestricted,
            statusSummary = summary
        )
        _lastBatteryOptimizationStatus.value = status
        return status
    }

    /**
     * Returns `true` if system battery savers or battery optimizations are currently restricting
     * the app's background wake-word listening capability.
     */
    fun isBatteryOptimizationRestricted(context: Context): Boolean {
        return checkBatteryOptimization(context).isRestricted
    }

    /**
     * Checks battery optimization status and alerts listeners ([onRestricted] and
     * [onBatteryOptimizationRestrictedDetected]) if background wake-word listening is being
     * restricted by system battery savers.
     */
    fun guardBackgroundWakeListeningWithBatteryCheck(
        context: Context,
        reason: String = "background_wake_listening",
        onRestricted: ((BatteryOptimizationStatus) -> Unit)? = null
    ): BatteryOptimizationStatus {
        val status = checkBatteryOptimization(context)
        if (status.isRestricted) {
            batteryRestrictionAlertCount++
            Log.w(
                TAG,
                "PermissionGuard detected battery optimization restriction ($reason): ${status.statusSummary}"
            )
            onRestricted?.invoke(status)
            onBatteryOptimizationRestrictedDetected?.invoke(status, reason)
        }
        return status
    }

    /**
     * Creates a compliant Android system [Intent] to open the Battery Optimization Settings list
     * (`Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS`) so the user can exempt the app from
     * background battery restrictions.
     */
    fun createBatteryOptimizationSettingsIntent(context: Context): Intent {
        return Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    /**
     * Creates a fallback [Intent] to open the app's system details page (`Settings.ACTION_APPLICATION_DETAILS_SETTINGS`).
     */
    fun createAppDetailsSettingsIntent(context: Context): Intent {
        return Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", context.packageName, null)
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    /**
     * Opens the system Battery Optimization Settings screen (with safe fallback to App Details).
     */
    fun openBatteryOptimizationSettings(context: Context): Boolean {
        return try {
            context.startActivity(createBatteryOptimizationSettingsIntent(context))
            true
        } catch (_: Throwable) {
            try {
                context.startActivity(createAppDetailsSettingsIntent(context))
                true
            } catch (_: Throwable) {
                false
            }
        }
    }

    /**
     * Structured location permission state to gracefully support Precise, Approximate/One-Time,
     * and Denied states without crashing or blocking core audio features.
     */
    enum class LocationPermissionState(val displayLabel: String) {
        PRECISE_GRANTED("Precise & Approximate Location Granted"),
        APPROXIMATE_ONLY("Approximate / One-Time Location Granted"),
        DENIED("Location Not Granted (Optional for Audio Routing)")
    }

    fun hasFineLocationPermission(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun hasCoarseLocationPermission(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun hasAnyLocationPermission(context: Context): Boolean {
        return hasFineLocationPermission(context) || hasCoarseLocationPermission(context)
    }

    fun checkLocationPermissionState(context: Context): LocationPermissionState {
        return when {
            hasFineLocationPermission(context) -> LocationPermissionState.PRECISE_GRANTED
            hasCoarseLocationPermission(context) -> LocationPermissionState.APPROXIMATE_ONLY
            else -> LocationPermissionState.DENIED
        }
    }

    /**
     * Builds the array of runtime permissions requested at startup or when the user triggers
     * the permissions prompt in MainActivity / Settings (including `ACCESS_FINE_LOCATION` and
     * `ACCESS_COARSE_LOCATION` alongside Microphone, Camera, and Notifications).
     */
    fun buildStartupPermissionsArray(): Array<String> {
        val list = mutableListOf(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.CAMERA,
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            list.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        return list.toTypedArray()
    }

    /**
     * Returns the list of missing required permissions (`RECORD_AUDIO` and/or `POST_NOTIFICATIONS`).
     */
    fun getMissingPermissions(context: Context): List<String> {
        return checkPermissions(context).missingPermissions
    }

    /**
     * Returns `true` only when both `RECORD_AUDIO` and `POST_NOTIFICATIONS` (on API 33+) are granted.
     */
    fun hasAllRequiredPermissions(context: Context): Boolean {
        return checkPermissions(context).isGranted
    }

    /**
     * Returns human-readable labels for the given Android permission constants.
     */
    fun formatMissingPermissionLabels(permissions: List<String>): List<String> {
        return permissions.map { perm ->
            when (perm) {
                Manifest.permission.RECORD_AUDIO -> "Microphone (RECORD_AUDIO)"
                Manifest.permission.POST_NOTIFICATIONS -> "Notifications (POST_NOTIFICATIONS)"
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION -> "Location (Required for background stability and audio routing)"
                else -> perm.substringAfterLast('.')
            }
        }.distinct()
    }

    /**
     * Wraps a wake-word foreground service activation call (`WakeWordVoiceService` start/promotion).
     * If `RECORD_AUDIO` or `POST_NOTIFICATIONS` is missing, prevents service execution and triggers
     * the in-app permission request dialog callback. Also evaluates battery optimization restrictions
     * so users are alerted if system battery savers may throttle background listening.
     */
    fun guardServiceActivation(
        context: Context,
        reason: String = "service_activation",
        onMissingPermissions: ((List<String>) -> Unit)? = null,
        action: () -> Unit
    ): Boolean {
        val check = checkPermissions(context)
        if (!check.isGranted) {
            blockedServiceActivationCount++
            _lastBlockedPermissions.value = check.missingPermissions
            _lastBlockedReason.value = reason
            Log.w(
                TAG,
                "PermissionGuard blocked service activation ($reason): missing=${check.missingPermissions.joinToString()}"
            )
            onMissingPermissions?.invoke(check.missingPermissions)
            onGlobalMissingPermissionsDetected?.invoke(check.missingPermissions, reason)
            return false
        }
        guardBackgroundWakeListeningWithBatteryCheck(context = context, reason = reason)
        action()
        return true
    }

    /**
     * Wraps an audio capture or speech recognition operation.
     * Verifies `RECORD_AUDIO` and `POST_NOTIFICATIONS` before executing [action], degrading
     * gracefully and triggering the in-app request dialog if missing.
     */
    fun guardAudioOperation(
        context: Context,
        reason: String = "audio_operation",
        requireNotificationsForForegroundService: Boolean = true,
        onMissingPermissions: ((List<String>) -> Unit)? = null,
        action: () -> Unit
    ): Boolean {
        val check = checkPermissions(context)
        val relevantMissing = if (requireNotificationsForForegroundService) {
            check.missingPermissions
        } else {
            check.missingPermissions.filter { it == Manifest.permission.RECORD_AUDIO }
        }
        if (relevantMissing.isNotEmpty()) {
            blockedAudioOperationCount++
            _lastBlockedPermissions.value = relevantMissing
            _lastBlockedReason.value = reason
            Log.w(
                TAG,
                "PermissionGuard blocked audio operation ($reason): missing=${relevantMissing.joinToString()}"
            )
            onMissingPermissions?.invoke(relevantMissing)
            onGlobalMissingPermissionsDetected?.invoke(relevantMissing, reason)
            return false
        }
        action()
        return true
    }

    /**
     * Wraps wake-word intent routing (`WakeWordRoutingEngine` / `MainViewModel`).
     * Verifies `RECORD_AUDIO` and `POST_NOTIFICATIONS` before initiating service-backed intent
     * routing; if missing, prevents execution and triggers the in-app permission request dialog.
     */
    fun guardIntentRouting(
        context: Context,
        reason: String = "intent_routing",
        onMissingPermissions: ((List<String>) -> Unit)? = null,
        action: () -> Unit
    ): Boolean {
        val check = checkPermissions(context)
        if (!check.isGranted) {
            blockedIntentRoutingCount++
            _lastBlockedPermissions.value = check.missingPermissions
            _lastBlockedReason.value = reason
            Log.w(
                TAG,
                "PermissionGuard blocked intent routing ($reason): missing=${check.missingPermissions.joinToString()}"
            )
            onMissingPermissions?.invoke(check.missingPermissions)
            onGlobalMissingPermissionsDetected?.invoke(check.missingPermissions, reason)
            return false
        }
        action()
        return true
    }

    /**
     * Resets telemetry counters and overrides for unit testing.
     */
    fun resetForTesting() {
        permissionOverrideForTesting = null
        batteryOptimizationRestrictedOverrideForTesting = null
        blockedServiceActivationCount = 0
        blockedAudioOperationCount = 0
        blockedIntentRoutingCount = 0
        batteryRestrictionAlertCount = 0
        _lastBlockedPermissions.value = emptyList()
        _lastBlockedReason.value = null
        _lastBatteryOptimizationStatus.value = null
    }
}
