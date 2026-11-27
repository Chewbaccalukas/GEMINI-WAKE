package com.example.voice

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioRecord
import android.os.Build
import android.util.Log
import com.example.util.AppSettingsManager

/**
 * Coordinates microphone input routing across built-in device microphones and Bluetooth SCO / BLE / PAN
 * peripherals on Samsung Galaxy Note 20 5G (`SM-N981U`) and Lenovo IdeaTab Gen 2.
 *
 * When [AppSettingsManager.preferBuiltInMic] is `true` (default), Bluetooth SCO / PAN audio route swaps
 * are ignored and capture remains locked on the device's built-in microphone (`TYPE_BUILTIN_MIC`),
 * while preserving explicit `state=0` Bluetooth SCO disconnect cleanup and `extSrActive` guards.
 */
object AudioRouteMonitor {

    private const val TAG = "AudioRouteMonitor"

    /**
     * Returns `true` when [reason] represents a Bluetooth SCO connect, PAN, or noisy route announcement
     * that should be ignored while [preferBuiltInMic] is `true` so capture stays locked on the built-in mic.
     *
     * Explicit `ACTION_SCO_AUDIO_STATE_UPDATED(state=0)` disconnect events are NOT suppressed when invoked
     * directly so the existing `350ms` default-route fallback guard remains intact.
     */
    fun shouldIgnoreBluetoothRouteSwap(
        reason: String,
        preferBuiltInMic: Boolean = AppSettingsManager.preferBuiltInMic.value
    ): Boolean {
        if (!preferBuiltInMic) return false
        val normalized = reason.trim()
        val isExplicitScoDisconnect =
            normalized.contains("ACTION_SCO_AUDIO_STATE_UPDATED(state=0)", ignoreCase = true) ||
                (normalized.contains("SCO_AUDIO_STATE", ignoreCase = true) &&
                    normalized.contains("state=0", ignoreCase = true))
        if (isExplicitScoDisconnect) {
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
                val commDevice = am.communicationDevice
                if (commDevice != null && (
                        commDevice.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                            commDevice.type == AudioDeviceInfo.TYPE_BLE_HEADSET
                        )
                ) {
                    am.clearCommunicationDevice()
                }
            }
        }
        return true
    }

    /**
     * Explicitly binds [audioRecord] to [AudioDeviceInfo.TYPE_BUILTIN_MIC] when [preferBuiltInMic] is `true`.
     */
    fun lockAudioRecordToBuiltInMicIfPreferred(
        context: Context,
        audioRecord: AudioRecord?,
        preferBuiltInMic: Boolean = AppSettingsManager.isPreferBuiltInMicEnabled(context)
    ): Boolean {
        if (!preferBuiltInMic || audioRecord == null) return false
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
