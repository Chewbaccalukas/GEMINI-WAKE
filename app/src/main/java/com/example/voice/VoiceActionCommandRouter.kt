package com.example.voice

import java.util.Locale

sealed interface VoiceActionCommandAction {
    data class CreateWorkspaceTask(
        val title: String,
        val dueDateTimeEpochMs: Long = 0L,
        val priority: String = "NORMAL",
        val listName: String = "Workspace Tasks",
        val rawTranscript: String
    ) : VoiceActionCommandAction

    data class BridgeControl(
        val commandType: BridgeCommandType,
        val targetPayload: String = "",
        val rawTranscript: String
    ) : VoiceActionCommandAction

    data class VoiceGestureTrigger(
        val shortcut: VoiceGestureShortcut,
        val rawTranscript: String
    ) : VoiceActionCommandAction

    data object None : VoiceActionCommandAction
}

enum class BridgeCommandType {
    TURN_ON_AUTONOMOUS_BRIDGE,
    PAUSE_TELLINOR_BRIDGE,
    RELAY_TO_TELLINOR
}

object VoiceActionCommandRouter {

    fun parseCommand(rawTranscript: String): VoiceActionCommandAction {
        val trimmed = rawTranscript.trim()
        if (trimmed.isBlank()) return VoiceActionCommandAction.None
        val lower = trimmed.lowercase(Locale.US)

        // 0. Customizable Voice Gestures (intercepted on final recognized transcripts before LLM dispatch)
        if (VoiceGestureManager.isMasterEnabled.value) {
            val cleanedWithoutWake = lower
                .replace(Regex("^(?:hey|ok|okay|hi)\\s+(?:gemini|gemi)\\b[,:\\s.!?-]*"), "")
                .trim()
                .ifBlank { lower }
            val activeShortcuts = VoiceGestureManager.shortcuts.value
                .filter { it.isEnabled && it.triggerPhrase.isNotBlank() }
                .sortedByDescending { it.triggerPhrase.length }
            for (shortcut in activeShortcuts) {
                val triggerLower = shortcut.triggerPhrase.trim().lowercase(Locale.US)
                if (lower == triggerLower ||
                    cleanedWithoutWake == triggerLower ||
                    lower.contains(triggerLower)
                ) {
                    return VoiceActionCommandAction.VoiceGestureTrigger(
                        shortcut = shortcut,
                        rawTranscript = trimmed
                    )
                }
            }
        }

        // 1. Autonomous Bridge Control Commands
        if (lower.contains("turn on autonomous bridge") || lower.contains("enable autonomous bridge")) {
            return VoiceActionCommandAction.BridgeControl(
                commandType = BridgeCommandType.TURN_ON_AUTONOMOUS_BRIDGE,
                rawTranscript = trimmed
            )
        }
        if (lower.contains("pause tellinor bridge") || lower.contains("stop tellinor bridge") || lower.contains("pause bridge")) {
            return VoiceActionCommandAction.BridgeControl(
                commandType = BridgeCommandType.PAUSE_TELLINOR_BRIDGE,
                rawTranscript = trimmed
            )
        }
        if (lower.startsWith("relay this to tellinor") || lower.startsWith("relay to tellinor")) {
            val payload = trimmed.substringAfter("tellinor").trim().removePrefix(":").trim()
            return VoiceActionCommandAction.BridgeControl(
                commandType = BridgeCommandType.RELAY_TO_TELLINOR,
                targetPayload = payload.ifBlank { trimmed },
                rawTranscript = trimmed
            )
        }

        // 2. Workspace / Google Tasks Creation Commands
        val taskPrefixes = listOf(
            "remind me to ",
            "remind me ",
            "create a task to ",
            "create task to ",
            "add to my workspace tasks ",
            "add task ",
            "workspace task "
        )

        var matchedPrefix: String? = null
        for (prefix in taskPrefixes) {
            if (lower.startsWith(prefix)) {
                matchedPrefix = prefix
                break
            }
        }

        if (matchedPrefix != null) {
            val taskBody = trimmed.substring(matchedPrefix.length).trim()
            if (taskBody.isNotBlank()) {
                val priority = when {
                    taskBody.lowercase(Locale.US).contains("high priority") -> "HIGH"
                    taskBody.lowercase(Locale.US).contains("low priority") -> "LOW"
                    else -> "NORMAL"
                }
                
                val cleanedTitle = taskBody
                    .replace(Regex("(?i)\\b(high|low|normal)\\s+priority\\b"), "")
                    .trim()

                return VoiceActionCommandAction.CreateWorkspaceTask(
                    title = cleanedTitle.ifBlank { taskBody },
                    dueDateTimeEpochMs = parseDueDateTime(cleanedTitle),
                    priority = priority,
                    listName = "Workspace Tasks",
                    rawTranscript = trimmed
                )
            }
        }

        return VoiceActionCommandAction.None
    }

    private fun parseDueDateTime(text: String): Long {
        val lower = text.lowercase(Locale.US)
        val now = System.currentTimeMillis()
        val oneDayMs = 24 * 60 * 60 * 1000L
        return when {
            lower.contains("tomorrow") -> now + oneDayMs
            lower.contains("next week") -> now + (7 * oneDayMs)
            lower.contains("in an hour") -> now + (60 * 60 * 1000L)
            else -> 0L
        }
    }
}
