package com.example.util

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Snapshot of real-time wake-word detection, audio input route (`BT` vs `BUILTIN`),
 * wake-to-stream handoff delay, and Gemini API streaming latency metrics rendered inside
 * the Silent Speech & Latency HUD.
 */
data class LatencyDebugMetrics(
    val wakeDetectionLatencyMs: Long? = null,
    val wakeToStreamDelayConfiguredMs: Long = AppSettingsManager.DEFAULT_VOICE_RESPONSE_DELAY_MS,
    val wakeToStreamActualMs: Long? = null,
    val activeAudioInputRoute: String = ROUTE_BUILTIN,
    val geminiTtftMs: Long? = null,
    val geminiLastChunkIntervalMs: Long? = null,
    val geminiAvgChunkIntervalMs: Long? = null,
    val geminiTotalStreamMs: Long? = null,
    val geminiChunkCount: Int = 0,
    val activeModelName: String = "",
    val isGeminiStreaming: Boolean = false,
    val lastUpdatedEpochMs: Long = 0L
) {
    companion object {
        const val ROUTE_BT = "BT"
        const val ROUTE_USB = "USB"
        const val ROUTE_BUILTIN = "BUILTIN"
    }
}

/**
 * Lightweight, zero-overhead telemetry collector and SQL `LIKE` escaper shared across
 * voice wake handoff, Gemini API streaming, and Room full-DB history search.
 */
object LatencyTelemetryTracker {

    private val _metrics = MutableStateFlow(LatencyDebugMetrics())
    val metrics: StateFlow<LatencyDebugMetrics> = _metrics.asStateFlow()

    @Volatile
    private var wakeMatchAtMs: Long = 0L

    @Volatile
    private var streamRequestStartAtMs: Long = 0L

    @Volatile
    private var lastChunkAtMs: Long = 0L

    @Volatile
    private var cumulativeChunkIntervalMs: Long = 0L

    /**
     * Escapes `\`, `%`, and `_` in user search queries for SQL `LIKE ... ESCAPE '\'`
     * so code identifiers (`wake_word_delay`) and percentages (`100%`) match literally.
     */
    fun escapeSqlLikeQuery(rawQuery: String): String {
        val trimmed = rawQuery.trim()
        if (trimmed.isEmpty()) return ""
        return buildString(trimmed.length + 8) {
            for (ch in trimmed) {
                when (ch) {
                    '\\', '%', '_' -> {
                        append('\\')
                        append(ch)
                    }
                    else -> append(ch)
                }
            }
        }
    }

    /**
     * Resolves the active audio route tag (`"BT"`, `"USB"`, or `"BUILTIN"`) with Bluetooth
     * maintaining output priority over USB, and reverting cleanly to `"BUILTIN"` when unplugged.
     */
    fun resolveActiveAudioInputRoute(context: Context?): String {
        if (context == null) return LatencyDebugMetrics.ROUTE_BUILTIN
        return runCatching {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                ?: return@runCatching LatencyDebugMetrics.ROUTE_BUILTIN
            if (am.isBluetoothScoOn) {
                return@runCatching LatencyDebugMetrics.ROUTE_BT
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val commType = am.communicationDevice?.type
                if (commType == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                    commType == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                    commType == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
                ) {
                    return@runCatching LatencyDebugMetrics.ROUTE_BT
                }
            }
            val outputs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            val inputs = am.getDevices(AudioManager.GET_DEVICES_INPUTS)
            val hasBtOutput = outputs.any { device ->
                device.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                    device.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                    (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                        device.type == AudioDeviceInfo.TYPE_BLE_HEADSET)
            }
            val hasActiveBtInput = inputs.any { device ->
                device.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                    (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                        device.type == AudioDeviceInfo.TYPE_BLE_HEADSET)
            }
            if (hasBtOutput || (hasActiveBtInput && (am.mode == AudioManager.MODE_IN_COMMUNICATION || am.isBluetoothScoAvailableOffCall))) {
                return@runCatching LatencyDebugMetrics.ROUTE_BT
            }
            val hasUsbPeripheral = outputs.any { isUsbOrWiredHeadsetType(it.type) } ||
                inputs.any { isUsbOrWiredHeadsetType(it.type) }
            if (hasUsbPeripheral) {
                LatencyDebugMetrics.ROUTE_USB
            } else {
                LatencyDebugMetrics.ROUTE_BUILTIN
            }
        }.getOrDefault(LatencyDebugMetrics.ROUTE_BUILTIN)
    }

    private fun isUsbOrWiredHeadsetType(type: Int): Boolean =
        type == AudioDeviceInfo.TYPE_USB_HEADSET ||
            type == AudioDeviceInfo.TYPE_USB_DEVICE ||
            type == AudioDeviceInfo.TYPE_WIRED_HEADSET

    fun recordWakeWordDetected(
        context: Context?,
        detectionLatencyMs: Long?,
        configuredDelayMs: Long = AppSettingsManager.getVoiceResponseDelayMs(context),
        nowMs: Long = System.currentTimeMillis()
    ) {
        wakeMatchAtMs = nowMs
        val route = resolveActiveAudioInputRoute(context)
        val sanitizedDetection = detectionLatencyMs?.coerceIn(0L, 60_000L)
        _metrics.value = _metrics.value.copy(
            wakeDetectionLatencyMs = sanitizedDetection ?: _metrics.value.wakeDetectionLatencyMs,
            wakeToStreamDelayConfiguredMs = configuredDelayMs.coerceIn(
                AppSettingsManager.MIN_VOICE_RESPONSE_DELAY_MS,
                AppSettingsManager.MAX_VOICE_RESPONSE_DELAY_MS
            ),
            activeAudioInputRoute = route,
            lastUpdatedEpochMs = nowMs
        )
    }

    fun recordWakeToAudioStreamStarted(
        context: Context?,
        configuredDelayMs: Long,
        explicitActualMs: Long? = null,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val route = resolveActiveAudioInputRoute(context)
        val measuredActual = explicitActualMs ?: if (wakeMatchAtMs in 1L..nowMs) {
            (nowMs - wakeMatchAtMs).coerceIn(0L, 60_000L)
        } else {
            configuredDelayMs
        }
        _metrics.value = _metrics.value.copy(
            wakeToStreamDelayConfiguredMs = configuredDelayMs.coerceIn(
                AppSettingsManager.MIN_VOICE_RESPONSE_DELAY_MS,
                AppSettingsManager.MAX_VOICE_RESPONSE_DELAY_MS
            ),
            wakeToStreamActualMs = measuredActual,
            activeAudioInputRoute = route,
            lastUpdatedEpochMs = nowMs
        )
    }

    fun refreshAudioRoute(context: Context?) {
        val route = resolveActiveAudioInputRoute(context)
        if (_metrics.value.activeAudioInputRoute != route) {
            _metrics.value = _metrics.value.copy(
                activeAudioInputRoute = route,
                lastUpdatedEpochMs = System.currentTimeMillis()
            )
        }
    }

    fun forceAudioInputRoute(route: String) {
        if (_metrics.value.activeAudioInputRoute != route) {
            _metrics.value = _metrics.value.copy(
                activeAudioInputRoute = route,
                lastUpdatedEpochMs = System.currentTimeMillis()
            )
        }
    }

    fun onGeminiStreamStarted(
        modelName: String,
        nowMs: Long = System.currentTimeMillis()
    ) {
        streamRequestStartAtMs = nowMs
        lastChunkAtMs = 0L
        cumulativeChunkIntervalMs = 0L
        _metrics.value = _metrics.value.copy(
            geminiTtftMs = null,
            geminiLastChunkIntervalMs = null,
            geminiAvgChunkIntervalMs = null,
            geminiTotalStreamMs = null,
            geminiChunkCount = 0,
            activeModelName = modelName,
            isGeminiStreaming = true,
            lastUpdatedEpochMs = nowMs
        )
    }

    fun onGeminiStreamChunkReceived(nowMs: Long = System.currentTimeMillis()) {
        val current = _metrics.value
        val nextCount = current.geminiChunkCount + 1
        val startMs = streamRequestStartAtMs
        val ttft = if (nextCount == 1 && startMs > 0L) {
            (nowMs - startMs).coerceAtLeast(0L)
        } else {
            current.geminiTtftMs
        }
        val interval = if (nextCount > 1 && lastChunkAtMs > 0L) {
            (nowMs - lastChunkAtMs).coerceAtLeast(0L)
        } else {
            null
        }
        if (interval != null) {
            cumulativeChunkIntervalMs += interval
        }
        val avgInterval = if (nextCount > 1) {
            cumulativeChunkIntervalMs / (nextCount - 1)
        } else {
            null
        }
        lastChunkAtMs = nowMs
        val elapsedTotal = if (startMs > 0L) (nowMs - startMs).coerceAtLeast(0L) else null
        _metrics.value = current.copy(
            geminiTtftMs = ttft,
            geminiLastChunkIntervalMs = interval ?: current.geminiLastChunkIntervalMs,
            geminiAvgChunkIntervalMs = avgInterval ?: current.geminiAvgChunkIntervalMs,
            geminiTotalStreamMs = elapsedTotal,
            geminiChunkCount = nextCount,
            isGeminiStreaming = true,
            lastUpdatedEpochMs = nowMs
        )
    }

    fun onGeminiStreamCompleted(nowMs: Long = System.currentTimeMillis()) {
        val current = _metrics.value
        val startMs = streamRequestStartAtMs
        val total = if (startMs > 0L) (nowMs - startMs).coerceAtLeast(0L) else current.geminiTotalStreamMs
        _metrics.value = current.copy(
            geminiTotalStreamMs = total,
            isGeminiStreaming = false,
            lastUpdatedEpochMs = nowMs
        )
    }

    fun buildClipboardSummary(): String {
        val m = _metrics.value
        return buildString {
            appendLine("=== Latency & Audio Route Telemetry ===")
            appendLine("Audio Route: ${m.activeAudioInputRoute}")
            appendLine("Wake Detection Latency: ${m.wakeDetectionLatencyMs?.let { "${it}ms" } ?: "n/a"}")
            appendLine("Voice Response Delay: cfg=${m.wakeToStreamDelayConfiguredMs}ms | actual=${m.wakeToStreamActualMs?.let { "${it}ms" } ?: "n/a"}")
            appendLine("Gemini Model: ${m.activeModelName.ifBlank { "n/a" }}")
            appendLine("Gemini TTFT: ${m.geminiTtftMs?.let { "${it}ms" } ?: "n/a"} | Chunks: ${m.geminiChunkCount} | Cadence(avg/last): ${m.geminiAvgChunkIntervalMs?.let { "${it}ms" } ?: "-"}/${m.geminiLastChunkIntervalMs?.let { "${it}ms" } ?: "-"} | Total: ${m.geminiTotalStreamMs?.let { "${it}ms" } ?: "n/a"}")
        }
    }

    fun resetForTest() {
        wakeMatchAtMs = 0L
        streamRequestStartAtMs = 0L
        lastChunkAtMs = 0L
        cumulativeChunkIntervalMs = 0L
        _metrics.value = LatencyDebugMetrics()
    }
}
