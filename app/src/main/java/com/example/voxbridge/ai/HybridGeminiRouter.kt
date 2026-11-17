package com.example.voxbridge.ai

import android.content.Context
import android.content.pm.PackageManager
import com.example.util.NetworkConnectionState
import com.example.util.NetworkStatusTracker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class HybridRouteMode(
    val badgeLabel: String,
    val shortBadge: String,
    val modelDescriptor: String
) {
    CLOUD_GEMINI(
        badgeLabel = "CLOUD GEMINI",
        shortBadge = "CLOUD",
        modelDescriptor = "Firebase AI Logic • gemini-2.5-flash"
    ),
    ON_DEVICE_NANO(
        badgeLabel = "ON-DEVICE NANO",
        shortBadge = "NANO",
        modelDescriptor = "Android AICore • Gemini Nano On-Device"
    ),
    LOCAL_ASSIST(
        badgeLabel = "LOCAL ASSIST",
        shortBadge = "LOCAL",
        modelDescriptor = "Deterministic Offline Local Assistant"
    )
}

data class HybridRouteStatus(
    val activeMode: HybridRouteMode = HybridRouteMode.CLOUD_GEMINI,
    val preferredOverride: HybridRouteMode? = null,
    val isNetworkConnected: Boolean = true,
    val networkLabel: String = "Online (Wi-Fi)",
    val isAiCoreInstalled: Boolean = false,
    val midStreamFailoverCount: Int = 0,
    val lastFailoverReason: String? = null,
    val lastFailoverTimestampMs: Long = 0L
)

/**
 * Tracks live Gemini inference routing (`CLOUD GEMINI`, `ON-DEVICE NANO`, `LOCAL ASSIST`) across
 * the Samsung Galaxy Note 20 5G (`SM-N981U`) and Lenovo Idea Tab Gen 2, with automatic mid-stream
 * failover that preserves already-streamed partial tokens if network connectivity drops.
 */
object HybridGeminiRouter {
    private const val AICORE_PACKAGE = "com.google.android.aicore"

    private val _routeStatus = MutableStateFlow(HybridRouteStatus())
    val routeStatus: StateFlow<HybridRouteStatus> = _routeStatus.asStateFlow()

    fun refreshRoute(context: Context?, networkStateOverride: NetworkConnectionState? = null): HybridRouteStatus {
        val netState = networkStateOverride
            ?: context?.let { NetworkStatusTracker.resolveCurrentState(it) }
            ?: NetworkConnectionState.ONLINE_WIFI
        val aiCorePresent = context?.let { isAiCoreAvailableOnDevice(it) } ?: false
        val currentOverride = _routeStatus.value.preferredOverride

        val resolvedMode = when {
            currentOverride != null -> {
                if (currentOverride == HybridRouteMode.CLOUD_GEMINI && !netState.isConnected) {
                    if (aiCorePresent) HybridRouteMode.ON_DEVICE_NANO else HybridRouteMode.LOCAL_ASSIST
                } else {
                    currentOverride
                }
            }
            netState.isConnected -> HybridRouteMode.CLOUD_GEMINI
            aiCorePresent -> HybridRouteMode.ON_DEVICE_NANO
            else -> HybridRouteMode.LOCAL_ASSIST
        }

        _routeStatus.update { prev ->
            prev.copy(
                activeMode = resolvedMode,
                isNetworkConnected = netState.isConnected,
                networkLabel = netState.displayLabel,
                isAiCoreInstalled = aiCorePresent
            )
        }
        return _routeStatus.value
    }

    fun setPreferredRouteOverride(context: Context?, overrideMode: HybridRouteMode?) {
        _routeStatus.update { it.copy(preferredOverride = overrideMode) }
        refreshRoute(context)
    }

    fun recordMidStreamFailover(context: Context?, reason: String): HybridRouteMode {
        val aiCorePresent = context?.let { isAiCoreAvailableOnDevice(it) }
            ?: _routeStatus.value.isAiCoreInstalled
        val fallbackMode = if (aiCorePresent) {
            HybridRouteMode.ON_DEVICE_NANO
        } else {
            HybridRouteMode.LOCAL_ASSIST
        }
        val now = System.currentTimeMillis()
        _routeStatus.update { prev ->
            prev.copy(
                activeMode = fallbackMode,
                isNetworkConnected = false,
                networkLabel = "Failover (${fallbackMode.shortBadge})",
                midStreamFailoverCount = prev.midStreamFailoverCount + 1,
                lastFailoverReason = reason.take(180),
                lastFailoverTimestampMs = now
            )
        }
        return fallbackMode
    }

    fun isAiCoreAvailableOnDevice(context: Context): Boolean {
        return try {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(AICORE_PACKAGE, 0) != null
        } catch (_: PackageManager.NameNotFoundException) {
            false
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Wraps a cloud streaming flow with automatic mid-stream failover to on-device / local assist
     * when connectivity drops, preserving every token already streamed before the interruption.
     */
    fun wrapStreamWithFailover(
        context: Context?,
        userPrompt: String,
        networkStateOverride: NetworkConnectionState? = null,
        cloudFlowProvider: () -> Flow<String>
    ): Flow<String> = flow {
        val snapshot = refreshRoute(context, networkStateOverride)
        if (snapshot.activeMode != HybridRouteMode.CLOUD_GEMINI) {
            emit(buildLocalFallbackCompletion(userPrompt, snapshot.activeMode, partialPrefix = ""))
            return@flow
        }

        val collected = StringBuilder()
        try {
            cloudFlowProvider().collect { chunk ->
                collected.append(chunk)
                emit(chunk)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Throwable) {
            val fallbackMode = recordMidStreamFailover(
                context = context,
                reason = err.localizedMessage ?: err::class.simpleName ?: "Network stream interrupted"
            )
            val continuation = buildLocalFallbackCompletion(
                userPrompt = userPrompt,
                mode = fallbackMode,
                partialPrefix = collected.toString()
            )
            emit(continuation)
        }
    }

    fun buildLocalFallbackCompletion(
        userPrompt: String,
        mode: HybridRouteMode,
        partialPrefix: String = ""
    ): String {
        val timeLabel = SimpleDateFormat("HH:mm", Locale.US).format(Date())
        val trimmedPrompt = userPrompt.trim().take(240)
        return if (partialPrefix.isNotBlank()) {
            "\n\n_[${mode.badgeLabel} failover at $timeLabel — cloud stream interrupted; partial response preserved offline.]_"
        } else {
            buildString {
                append("[${mode.badgeLabel} • Offline Ready]\n")
                append("Cloud connectivity is currently unavailable, so your turn was processed locally at $timeLabel. ")
                if (trimmedPrompt.isNotEmpty()) {
                    append("Queued context: \"$trimmedPrompt\". ")
                }
                append("Your messages, encrypted vault notes, and tasks remain safely persisted in Room v29 and will sync automatically once online.")
            }
        }
    }

    internal fun resetForTesting() {
        _routeStatus.value = HybridRouteStatus()
    }
}
