package com.example.tasks

enum class TaskConversionReason(val displayLabel: String) {
    PRIORITY_CHAT("Priority Chat"),
    PINNED_MESSAGE("Pinned Message"),
    URGENT_CUE("Urgent Cue");

    companion object {
        fun fromRaw(raw: String?): TaskConversionReason? {
            if (raw.isNullOrBlank()) return null
            return entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) }
        }
    }
}

data class GoogleTaskList(
    val id: String,
    val title: String,
    val updated: String? = null
)

data class GoogleTaskItem(
    val id: String,
    val title: String,
    val notes: String? = null,
    val status: String = "needsAction", // "needsAction" or "completed"
    val due: String? = null, // ISO string or human readable
    val listId: String,
    val priority: String = "NORMAL", // NORMAL, HIGH, URGENT
    val updatedAtEpochMs: Long = System.currentTimeMillis(),
    val sourceMessageId: Long? = null,
    val sourceChatId: Long? = null,
    val conversionReason: String? = null
) {
    val isAutoConvertedFromChat: Boolean
        get() = sourceMessageId != null || !conversionReason.isNullOrBlank()
}

data class PrioritizedTaskListenerTelemetry(
    val isListening: Boolean = false,
    val autoConvertEnabled: Boolean = true,
    val geminiRefinementEnabled: Boolean = true,
    val lastConvertedTitle: String? = null,
    val lastConversionReason: TaskConversionReason? = null,
    val lastConvertedMessageId: Long? = null,
    val convertedCount: Int = 0,
    val pendingQueueCount: Int = 0,
    val lastSyncOutcome: String = "Idle",
    val usedGeminiRefinementOnLastConversion: Boolean = false,
    val updatedAtEpochMs: Long = 0L
)
