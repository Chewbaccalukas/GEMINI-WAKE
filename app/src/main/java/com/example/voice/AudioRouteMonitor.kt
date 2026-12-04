package com.example.voice

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioRecord
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.example.util.AppSettingsManager
import com.example.util.LatencyDebugMetrics
import com.example.util.LatencyTelemetryTracker
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class AudioRouteSnapshot(
    val routeTag: String = LatencyDebugMetrics.ROUTE_BUILTIN,
    val isBluetoothConnected: Boolean = false,
    val isUsbConnected: Boolean = false,
    val hasUsbMicInput: Boolean = false
)

/**
 * Coordinates microphone input & TTS/player output routing across built-in hardware,
 * Bluetooth SCO / BLE / A2DP peripherals, and USB headphones (`TYPE_USB_HEADSET`,
 * `TYPE_USB_DEVICE`, `TYPE_WIRED_HEADSET`) on Samsung Galaxy Note 20 5G (`SM-N981U`)
 * and Lenovo IdeaTab Gen 2.
 *
 * Output priority: Bluetooth (`BT`) > USB headphones (`USB`) > Built-in speaker (`BUILTIN`).
 * Input priority: USB mic (when USB has an input endpoint AND built-in mic lock is off) > Built-in mic.
 */
object AudioRouteMonitor {

    private const val TAG = "AudioRouteMonitor"

    private var registeredContext: Context? = null

    @Volatile
    private var isAudioDeviceCallbackRegistered = false

    private val _routeState = MutableStateFlow(AudioRouteSnapshot())
    val routeState: StateFlow<AudioRouteSnapshot> = _routeState.asStateFlow()

    @Volatile
    private var onOutputRouteUpdatedListener: (() -> Unit)? = null

    fun setOnOutputRouteUpdatedListener(listener: (() -> Unit)?) {
        onOutputRouteUpdatedListener = listener
    }

    fun isUsbAudioType(type: Int): Boolean =
        type == AudioDeviceInfo.TYPE_USB_HEADSET ||
            type == AudioDeviceInfo.TYPE_USB_DEVICE ||
            type == AudioDeviceInfo.TYPE_WIRED_HEADSET

    fun isBluetoothOutputType(type: Int): Boolean =
        type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
            type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && type == AudioDeviceInfo.TYPE_BLE_HEADSET)

    private val audioDeviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            if (addedDevices.isNullOrEmpty()) return
            val ctx = registeredContext ?: return
            val usbAdded = addedDevices.any { isUsbAudioType(it.type) }
            val btAdded = addedDevices.any { isBluetoothOutputType(it.type) }
            if (usbAdded || btAdded) {
                Log.d(TAG, "Audio peripheral added (usb=$usbAdded, bt=$btAdded)")
                refreshRouteTelemetryAndOutputs(ctx)
                if (usbAdded && !btAdded && !AppSettingsManager.isPreferBuiltInMicEnabled(ctx)) {
                    // Only rebind capture to USB mic when built-in lock is disabled and an input endpoint exists
                    if (resolveUsbInputDevice(ctx) != null) {
                        SpeechRecognitionCoordinator.getActiveInstance()?.handleAudioRouteChanged("usb_mic_added")
                        WakeWordVoiceService.getActiveInstance()?.handleBluetoothOrAudioRouteChanged("usb_mic_added")
                    }
                }
            }
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            if (removedDevices.isNullOrEmpty()) return
            val ctx = registeredContext
            val btDisconnected = removedDevices.any { dev ->
                dev.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                    (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && dev.type == AudioDeviceInfo.TYPE_BLE_HEADSET) ||
                    dev.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                    (dev.isSource && (
                        dev.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && dev.type == AudioDeviceInfo.TYPE_BLE_HEADSET)
                    ))
            }
            val usbRemoved = removedDevices.any { isUsbAudioType(it.type) }
            if (btDisconnected) {
                Log.d(TAG, "Bluetooth audio device disconnected in onAudioDevicesRemoved")
                if (ctx != null) {
                    handleBluetoothDisconnectFallback(ctx, "onAudioDevicesRemoved")
                }
            } else if (usbRemoved && ctx != null) {
                Log.d(TAG, "USB audio peripheral disconnected in onAudioDevicesRemoved")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                    runCatching {
                        val commType = am?.communicationDevice?.type
                        if (commType != null && isUsbAudioType(commType)) {
                            am.clearCommunicationDevice()
                        }
                    }
                }
                refreshRouteTelemetryAndOutputs(ctx)
                if (!AppSettingsManager.isPreferBuiltInMicEnabled(ctx)) {
                    SpeechRecognitionCoordinator.getActiveInstance()?.handleAudioRouteChanged("usb_device_removed")
                    WakeWordVoiceService.getActiveInstance()?.handleBluetoothOrAudioRouteChanged("usb_device_removed")
                }
            }
        }
    }

    /**
     * Registers an [AudioDeviceCallback] on [AudioManager] to monitor USB & Bluetooth attach/detach events.
     */
    fun registerAudioDeviceCallback(context: Context) {
        val appCtx = context.applicationContext ?: context
        registeredContext = appCtx
        refreshRouteTelemetryAndOutputs(appCtx)
        if (isAudioDeviceCallbackRegistered) return
        val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        try {
            am.registerAudioDeviceCallback(audioDeviceCallback, Handler(Looper.getMainLooper()))
            isAudioDeviceCallbackRegistered = true
            Log.d(TAG, "AudioDeviceCallback registered successfully")
        } catch (e: Throwable) {
            Log.w(TAG, "Failed to register AudioDeviceCallback: ${e.message}")
        }
    }

    fun isBluetoothOutputConnected(context: Context): Boolean {
        val am = (context.applicationContext ?: context).getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return false
        return runCatching {
            am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { isBluetoothOutputType(it.type) }
        }.getOrDefault(false)
    }

    fun resolveUsbOutputDevice(context: Context): AudioDeviceInfo? {
        val am = (context.applicationContext ?: context).getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return null
        val outputs = runCatching { am.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }.getOrNull() ?: return null
        return outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_USB_HEADSET }
            ?: outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_USB_DEVICE }
            ?: outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET }
    }

    fun resolveUsbInputDevice(context: Context): AudioDeviceInfo? {
        val am = (context.applicationContext ?: context).getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return null
        val inputs = runCatching { am.getDevices(AudioManager.GET_DEVICES_INPUTS) }.getOrNull() ?: return null
        return inputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_USB_HEADSET }
            ?: inputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_USB_DEVICE }
            ?: inputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET }
    }

    /**
     * Resolves preferred audio output device with priority:
     * 1. Bluetooth audio (`A2DP` / `BLE_HEADSET` / `SCO`)
     * 2. USB headphones (`TYPE_USB_HEADSET`, `TYPE_USB_DEVICE`, `TYPE_WIRED_HEADSET`)
     * 3. `null` (default built-in speaker)
     */
    fun resolvePreferredOutputDevice(context: Context?): AudioDeviceInfo? {
        if (context == null) return null
        val appCtx = context.applicationContext ?: context
        val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return null
        val outputs = runCatching { am.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }.getOrNull() ?: return null
        val btOut = outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }
            ?: (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLE_HEADSET }
            } else null)
            ?: outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
        if (btOut != null) return btOut

        return outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_USB_HEADSET }
            ?: outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_USB_DEVICE }
            ?: outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET }
    }

    /**
     * Resolves preferred microphone input device:
     * - When [preferBuiltInMic] is `true`, always stays on `TYPE_BUILTIN_MIC`.
     * - Otherwise uses connected USB headset microphone if available, falling back to `TYPE_BUILTIN_MIC`
     *   if the USB peripheral has no input endpoint.
     */
    fun resolvePreferredInputDevice(
        context: Context?,
        preferBuiltInMic: Boolean = context != null && AppSettingsManager.isPreferBuiltInMicEnabled(context)
    ): AudioDeviceInfo? {
        if (context == null) return null
        val appCtx = context.applicationContext ?: context
        val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return null
        val inputs = runCatching { am.getDevices(AudioManager.GET_DEVICES_INPUTS) }.getOrNull() ?: return null
        if (!preferBuiltInMic) {
            val usbIn = inputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_USB_HEADSET }
                ?: inputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_USB_DEVICE }
                ?: inputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET }
            if (usbIn != null) return usbIn
        }
        return inputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
    }

    /**
     * Applies preferred USB headset communication device on API 31+ when Bluetooth is NOT active
     * and speaker bleed must be prevented, while respecting built-in mic lock and reverting cleanly
     * when unplugged.
     */
    fun applyPreferredOutputRouting(context: Context?) {
        if (context == null) return
        val appCtx = context.applicationContext ?: context
        val am = runCatching { appCtx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager }.getOrNull() ?: return
        val hasBt = isBluetoothOutputConnected(appCtx)
        val usbOut = if (hasBt) null else resolveUsbOutputDevice(appCtx)

        if (usbOut != null) {
            runCatching {
                @Suppress("DEPRECATION")
                if (am.isSpeakerphoneOn) {
                    am.isSpeakerphoneOn = false
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val preferBuiltIn = AppSettingsManager.isPreferBuiltInMicEnabled(appCtx)
                val usbHasInput = resolveUsbInputDevice(appCtx) != null
                if (!preferBuiltIn || !usbHasInput) {
                    runCatching {
                        val usbComm = am.availableCommunicationDevices.firstOrNull { it.type == usbOut.type }
                            ?: am.availableCommunicationDevices.firstOrNull { isUsbAudioType(it.type) }
                        if (usbComm != null) {
                            am.setCommunicationDevice(usbComm)
                        }
                    }
                }
            }
        } else if (!hasBt && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching {
                val currentCommType = am.communicationDevice?.type
                if (currentCommType != null && isUsbAudioType(currentCommType)) {
                    am.clearCommunicationDevice()
                }
            }
        }
    }

    fun refreshRouteTelemetryAndOutputs(context: Context?) {
        if (context == null) return
        val appCtx = context.applicationContext ?: context
        applyPreferredOutputRouting(appCtx)
        val hasBt = isBluetoothOutputConnected(appCtx)
        val usbOut = resolveUsbOutputDevice(appCtx)
        val usbIn = resolveUsbInputDevice(appCtx)
        val tag = when {
            hasBt -> LatencyDebugMetrics.ROUTE_BT
            usbOut != null || usbIn != null -> LatencyDebugMetrics.ROUTE_USB
            else -> LatencyDebugMetrics.ROUTE_BUILTIN
        }
        _routeState.value = AudioRouteSnapshot(
            routeTag = tag,
            isBluetoothConnected = hasBt,
            isUsbConnected = usbOut != null || usbIn != null,
            hasUsbMicInput = usbIn != null
        )
        val activeDeviceType = when {
            hasBt -> AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
            usbOut != null -> usbOut.type
            usbIn != null -> usbIn.type
            else -> AudioDeviceInfo.TYPE_BUILTIN_MIC
        }
        AudioStateMediator.onAudioDeviceTypeChanged(
            audioDeviceType = activeDeviceType,
            source = "AudioRouteMonitor.refresh:$tag"
        )
        LatencyTelemetryTracker.forceAudioInputRoute(tag)
        StreamingVoicePlayer.getActiveInstance()?.refreshAudioOutputRoute()
        TextToSpeechManager.getActiveInstance()?.refreshAudioOutputRoute()
        onOutputRouteUpdatedListener?.invoke()
    }

    /**
     * Immediately applies fallback to the built-in microphone on Bluetooth disconnect:
     * 1. Calls audioManager.clearCommunicationDevice() (API 31+)
     * 2. Selects AudioDeviceInfo.TYPE_BUILTIN_MIC from availableCommunicationDevices via setCommunicationDevice(...)
     * 3. Updates active route state to BUILTIN (or USB if still connected)
     * 4. Cleanly restarts AudioRecord / SpeechRecognizer so rms never stays pinned at 0.0dB.
     */
    fun handleBluetoothDisconnectFallback(context: Context, reason: String = "bluetooth_disconnect") {
        val appCtx = context.applicationContext
        val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        if (am != null) {
            runCatching {
                @Suppress("DEPRECATION")
                if (am.isBluetoothScoOn) {
                    am.stopBluetoothSco()
                    am.isBluetoothScoOn = false
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                runCatching {
                    am.clearCommunicationDevice()
                    val builtInMic = am.availableCommunicationDevices.firstOrNull {
                        it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC
                    }
                    if (builtInMic != null) {
                        am.setCommunicationDevice(builtInMic)
                        Log.d(TAG, "Fallback communication device set to TYPE_BUILTIN_MIC")
                    }
                }
            }
        }
        val usbStillConnected = resolveUsbOutputDevice(appCtx) != null || resolveUsbInputDevice(appCtx) != null
        val resolvedTag = if (usbStillConnected) LatencyDebugMetrics.ROUTE_USB else LatencyDebugMetrics.ROUTE_BUILTIN
        LatencyTelemetryTracker.forceAudioInputRoute(resolvedTag)
        if (usbStillConnected) {
            applyPreferredOutputRouting(appCtx)
        }
        StreamingVoicePlayer.getActiveInstance()?.refreshAudioOutputRoute()
        TextToSpeechManager.getActiveInstance()?.refreshAudioOutputRoute()
        onOutputRouteUpdatedListener?.invoke()
        // Cleanly restart AudioRecord / SpeechRecognizer so rms never stays pinned at 0.0dB
        SpeechRecognitionCoordinator.getActiveInstance()?.handleAudioRouteChanged("bluetooth_disconnect:$reason")
        WakeWordVoiceService.getActiveInstance()?.handleBluetoothOrAudioRouteChanged("bluetooth_disconnect:$reason")
    }

    /**
     * Returns `true` when [reason] represents a Bluetooth SCO connect, PAN, or noisy route announcement
     * that should be ignored while [preferBuiltInMic] is `true` so capture stays locked on the built-in mic.
     *
     * Explicit disconnect events (`ACTION_SCO_AUDIO_STATE_UPDATED(state=0)`, `device_removed`, or
     * `bluetooth_disconnect`) are NOT suppressed so built-in mic fallback cleanly executes.
     */
    fun shouldIgnoreBluetoothRouteSwap(
        reason: String,
        preferBuiltInMic: Boolean = AppSettingsManager.preferBuiltInMic.value
    ): Boolean {
        if (!preferBuiltInMic) return false
        val normalized = reason.trim()
        val isExplicitDisconnectOrUsb =
            normalized.contains("ACTION_SCO_AUDIO_STATE_UPDATED(state=0)", ignoreCase = true) ||
                (normalized.contains("SCO_AUDIO_STATE", ignoreCase = true) &&
                    normalized.contains("state=0", ignoreCase = true)) ||
                normalized.contains("device_removed", ignoreCase = true) ||
                normalized.contains("bluetooth_disconnect", ignoreCase = true) ||
                normalized.contains("bt_disconnect", ignoreCase = true) ||
                normalized.contains("usb_", ignoreCase = true)
        if (isExplicitDisconnectOrUsb) {
            return false
        }
        return normalized.contains("ACTION_SCO_AUDIO_STATE_UPDATED", ignoreCase = true) ||
            normalized.contains("ACTION_AUDIO_BECOMING_NOISY", ignoreCase = true) ||
            normalized.contains("bluetooth", ignoreCase = true) ||
            normalized.contains("bt_pan", ignoreCase = true) ||
            normalized.contains("headset", ignoreCase = true)
    }

    /**
     * Ensures Bluetooth SCO is turned off and clears any Bluetooth SCO/BLE communication device override
     * when [preferBuiltInMic] is `true`.
     */
    fun lockAudioManagerToBuiltInMicIfPreferred(
        context: Context,
        preferBuiltInMic: Boolean = AppSettingsManager.isPreferBuiltInMicEnabled(context)
    ): Boolean {
        if (!preferBuiltInMic) return false
        val am = runCatching {
            context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        }.getOrNull() ?: return false

        runCatching {
            @Suppress("DEPRECATION")
            if (am.isBluetoothScoOn) {
                am.stopBluetoothSco()
                am.isBluetoothScoOn = false
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching {
                am.clearCommunicationDevice()
                val builtInMic = am.availableCommunicationDevices.firstOrNull {
                    it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC
                }
                if (builtInMic != null) {
                    am.setCommunicationDevice(builtInMic)
                }
            }
        }
        return true
    }

    /**
     * Binds [audioRecord] to USB mic when plugged in & [preferBuiltInMic] is `false`, or explicitly
     * to [AudioDeviceInfo.TYPE_BUILTIN_MIC] when [preferBuiltInMic] is `true` or USB has no mic input.
     */
    fun bindPreferredInputDevice(
        context: Context,
        audioRecord: AudioRecord?,
        preferBuiltInMic: Boolean = AppSettingsManager.isPreferBuiltInMicEnabled(context)
    ): Boolean {
        if (audioRecord == null) return false
        if (preferBuiltInMic) {
            return lockAudioRecordToBuiltInMicIfPreferred(context, audioRecord, preferBuiltInMic = true)
        }
        return try {
            val preferred = resolvePreferredInputDevice(context, preferBuiltInMic = false)
            if (preferred != null) {
                audioRecord.setPreferredDevice(preferred)
            } else {
                false
            }
        } catch (e: Throwable) {
            Log.w(TAG, "Unable to bind AudioRecord preferred input device: ${e.message}")
            false
        }
    }

    /**
     * Explicitly binds [audioRecord] to [AudioDeviceInfo.TYPE_BUILTIN_MIC] when [preferBuiltInMic] is `true`.
     */
    fun lockAudioRecordToBuiltInMicIfPreferred(
        context: Context,
        audioRecord: AudioRecord?,
        preferBuiltInMic: Boolean = AppSettingsManager.isPreferBuiltInMicEnabled(context)
    ): Boolean {
        if (audioRecord == null) return false
        if (!preferBuiltInMic) {
            return bindPreferredInputDevice(context, audioRecord, preferBuiltInMic = false)
        }
        lockAudioManagerToBuiltInMicIfPreferred(context, preferBuiltInMic = true)
        return try {
            val am = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                ?: return false
            val builtInMic = am.getDevices(AudioManager.GET_DEVICES_INPUTS)
                .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
            if (builtInMic != null) {
                audioRecord.setPreferredDevice(builtInMic)
            } else {
                false
            }
        } catch (e: Throwable) {
            Log.w(TAG, "Unable to lock AudioRecord preferred device to built-in mic: ${e.message}")
            false
        }
    }
}
