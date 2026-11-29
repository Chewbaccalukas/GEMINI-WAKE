package com.example.voice

import android.content.Context
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class VoiceGestureShortcut(
    val id: String,
    val triggerPhrase: String,
    val actionType: VoiceGestureActionType,
    val isEnabled: Boolean = true,
    val targetChatId: Long? = null,
    val targetChatTitle: String? = null
)

enum class VoiceGestureActionType {
    CLEAR_DASHBOARD,
    TOGGLE_OFFLINE_ONLINE_AI,
    OPEN_CHAT_AND_DICTATE,
    CUSTOM_ACTION
}

data class VoiceGestureLogEntry(
    val timestamp: Long,
    val commandPhrase: String,
    val actionExecuted: String,
    val success: Boolean,
    val details: String
) {
    fun toFormattedString(): String {
        val dateStr = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(timestamp))
        return "[$dateStr] [Voice-Gesture] Phrase: \"$commandPhrase\" | Action: $actionExecuted | Success: $success | Details: $details"
    }

    fun toMarkdownString(): String {
        val dateStr = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(timestamp))
        return "- **$dateStr** | Voice Gesture: *\"$commandPhrase\"* -> **$actionExecuted** (Success: `$success`)\n  - Details: $details\n"
    }
}

sealed interface VoiceGestureVisualState {
    data object Idle : VoiceGestureVisualState
    data class Triggered(
        val shortcut: VoiceGestureShortcut,
        val timestampMs: Long = System.currentTimeMillis()
    ) : VoiceGestureVisualState
}

object VoiceGestureManager {
    private const val PREFS_NAME = "voice_gesture_shortcuts_prefs"
    private const val KEY_ENABLED = "voice_gestures_master_enabled"
    private const val KEY_SHORTCUTS = "voice_gestures_shortcuts_json"
    private const val KEY_LOGS = "voice_gestures_logs_json"
    private const val MAX_LOGS = 100

    private val _isMasterEnabled = MutableStateFlow(true)
    val isMasterEnabled: StateFlow<Boolean> = _isMasterEnabled.asStateFlow()

    private val _shortcuts = MutableStateFlow<List<VoiceGestureShortcut>>(emptyList())
    val shortcuts: StateFlow<List<VoiceGestureShortcut>> = _shortcuts.asStateFlow()

    private val _reactionLogs = MutableStateFlow<List<VoiceGestureLogEntry>>(emptyList())
    val reactionLogs: StateFlow<List<VoiceGestureLogEntry>> = _reactionLogs.asStateFlow()

    private val _visualState = MutableStateFlow<VoiceGestureVisualState>(VoiceGestureVisualState.Idle)
    val visualState: StateFlow<VoiceGestureVisualState> = _visualState.asStateFlow()

    private var decayJob: Job? = null

    fun triggerVisualState(context: Context, shortcut: VoiceGestureShortcut) {
        decayJob?.cancel()
        _visualState.value = VoiceGestureVisualState.Triggered(shortcut)
        decayJob = CoroutineScope(Dispatchers.Main + SupervisorJob()).launch {
            delay(1500L)
            _visualState.value = VoiceGestureVisualState.Idle
        }
    }

    fun init(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        _isMasterEnabled.value = prefs.getBoolean(KEY_ENABLED, true)
        
        val shortcutsJson = prefs.getString(KEY_SHORTCUTS, null)
        _shortcuts.value = if (!shortcutsJson.isNullOrBlank()) {
            parseShortcutsJson(shortcutsJson)
        } else {
            getDefaultShortcuts()
        }

        val logsJson = prefs.getString(KEY_LOGS, null)
        if (!logsJson.isNullOrBlank()) {
            _reactionLogs.value = parseLogsJson(logsJson)
        }
    }

    fun setMasterEnabled(context: Context, enabled: Boolean) {
        _isMasterEnabled.value = enabled
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_ENABLED, enabled).apply()
    }

    fun saveShortcuts(context: Context, newShortcuts: List<VoiceGestureShortcut>) {
        _shortcuts.value = newShortcuts
        val jsonArray = JSONArray()
        for (sc in newShortcuts) {
            val obj = JSONObject().apply {
                put("id", sc.id)
                put("triggerPhrase", sc.triggerPhrase)
                put("actionType", sc.actionType.name)
                put("isEnabled", sc.isEnabled)
                if (sc.targetChatId != null && sc.targetChatId > 0L) {
                    put("targetChatId", sc.targetChatId)
                }
                if (!sc.targetChatTitle.isNullOrBlank()) {
                    put("targetChatTitle", sc.targetChatTitle)
                }
            }
            jsonArray.put(obj)
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_SHORTCUTS, jsonArray.toString()).apply()
    }

    fun logReaction(context: Context, entry: VoiceGestureLogEntry) {
        val currentList = _reactionLogs.value.toMutableList()
        currentList.add(0, entry) // newest first
        if (currentList.size > MAX_LOGS) {
            currentList.removeAt(currentList.size - 1)
        }
        _reactionLogs.value = currentList

        // Persist
        val jsonArray = JSONArray()
        for (log in currentList) {
            val obj = JSONObject().apply {
                put("timestamp", log.timestamp)
                put("commandPhrase", log.commandPhrase)
                put("actionExecuted", log.actionExecuted)
                put("success", log.success)
                put("details", log.details)
            }
            jsonArray.put(obj)
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_LOGS, jsonArray.toString()).apply()
    }

    fun clearLogs(context: Context) {
        _reactionLogs.value = emptyList()
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().remove(KEY_LOGS).apply()
    }

    private fun getDefaultShortcuts(): List<VoiceGestureShortcut> {
        return listOf(
            VoiceGestureShortcut("1", "clear dashboard", VoiceGestureActionType.CLEAR_DASHBOARD, true),
            VoiceGestureShortcut("2", "switch to offline ai", VoiceGestureActionType.TOGGLE_OFFLINE_ONLINE_AI, true),
            VoiceGestureShortcut("3", "switch to online ai", VoiceGestureActionType.TOGGLE_OFFLINE_ONLINE_AI, true),
            VoiceGestureShortcut("4", "toggle ai mode", VoiceGestureActionType.TOGGLE_OFFLINE_ONLINE_AI, true)
        )
    }

    private fun parseShortcutsJson(jsonStr: String): List<VoiceGestureShortcut> {
        val list = mutableListOf<VoiceGestureShortcut>()
        try {
            val arr = JSONArray(jsonStr)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val parsedChatId = obj.optLong("targetChatId", -1L).takeIf { it > 0L }
                val parsedChatTitle = obj.optString("targetChatTitle", "").trim().takeIf { it.isNotBlank() }
                list.add(
                    VoiceGestureShortcut(
                        id = obj.optString("id", i.toString()),
                        triggerPhrase = obj.optString("triggerPhrase", ""),
                        actionType = try { VoiceGestureActionType.valueOf(obj.optString("actionType", "CUSTOM_ACTION")) } catch (e: Exception) { VoiceGestureActionType.CUSTOM_ACTION },
                        isEnabled = obj.optBoolean("isEnabled", true),
                        targetChatId = parsedChatId,
                        targetChatTitle = parsedChatTitle
                    )
                )
            }
        } catch (e: Exception) {
            return getDefaultShortcuts()
        }
        return list.ifEmpty { getDefaultShortcuts() }
    }

    private fun parseLogsJson(jsonStr: String): List<VoiceGestureLogEntry> {
        val list = mutableListOf<VoiceGestureLogEntry>()
        try {
            val arr = JSONArray(jsonStr)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                list.add(
                    VoiceGestureLogEntry(
                        timestamp = obj.optLong("timestamp", System.currentTimeMillis()),
                        commandPhrase = obj.optString("commandPhrase", ""),
                        actionExecuted = obj.optString("actionExecuted", ""),
                        success = obj.optBoolean("success", true),
                        details = obj.optString("details", "")
                    )
                )
            }
        } catch (e: Exception) {
            return emptyList()
        }
        return list
    }

    fun exportLogsAsTxt(): String {
        val sb = StringBuilder()
        sb.append("=== GEMINI VOICE GESTURE REACTION LOGS ===\n")
        sb.append("Generated: ${Date()}\n\n")
        for (log in _reactionLogs.value) {
            sb.append(log.toFormattedString()).append("\n")
        }
        return sb.toString()
    }

    fun exportLogsAsMd(): String {
        val sb = StringBuilder()
        sb.append("# Gemini Voice Gesture Reaction Logs\n\n")
        sb.append("Generated: ${Date()}\n\n")
        for (log in _reactionLogs.value) {
            sb.append(log.toMarkdownString()).append("\n")
        }
        return sb.toString()
    }
}
