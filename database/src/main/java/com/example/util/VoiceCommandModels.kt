package com.example.util

import java.util.UUID

enum class VoiceCommandType(val displayLabel: String) {
    WAKE_WORD("Wake Word"),
    DICTATE("Voice Dictation"),
    VOICE_SEND("Voice Send"),
    VOICE_TURN("Voice Turn"),
    HEARTBEAT("Voice Heartbeat"),
    SLEEP("Sleep Mode"),
    WAKE_UP("Wake Up")
}

data class VoiceCommandHistoryEntry(
    val id: String = UUID.randomUUID().toString(),
    val commandType: VoiceCommandType,
    val triggerPhrase: String,
    val recognizedTranscript: String,
    val chatTitle: String? = null,
    val timestamp: Long = System.currentTimeMillis()
)
