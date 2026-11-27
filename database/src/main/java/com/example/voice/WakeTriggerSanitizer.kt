package com.example.voice

/**
 * Pure-Kotlin wake word trigger vocabulary and leading/standalone prefix stripper shared
 * across Room entities (`:database`) and [AudioCommandSanitizer] (`:app`).
 */
object WakeTriggerSanitizer {
    val DEFAULT_WAKE_WORDS = listOf(
        "hey gemini",
        "ok gemini",
        "okay gemini",
        "hi gemini",
        "hey jimmy",
        "ok jimmy",
        "okay jimmy",
        "hi jimmy",
        "gemini",
        "jimmy",
        "open"
    )

    /**
     * Strips any leading or standalone wake word trigger (e.g. "open", custom chat wakeWord,
     * "hey gemini", "hey jimmy") from spoken or buffered text so the wake word itself is never
     * injected into the user prompt or Gemini chat message.
     */
    fun stripWakeWordTrigger(
        rawText: String,
        customWakeWords: Collection<String> = emptyList()
    ): String {
        var cleaned = rawText.trim()
        if (cleaned.isBlank()) return ""

        val wakeTargets = (customWakeWords.map { it.trim() } + DEFAULT_WAKE_WORDS)
            .filter { it.isNotBlank() }
            .distinctBy { it.lowercase() }
            // Sort longest first so multi-word wake phrases ("hey gemini", "hey jimmy") match before single words ("gemini", "jimmy")
            .sortedByDescending { it.length }

        var changed = true
        while (changed && cleaned.isNotBlank()) {
            changed = false
            for (wake in wakeTargets) {
                val escapedWake = Regex.escape(wake)
                val standaloneRegex = Regex("(?i)^[,\\s.!?-]*(?:(?:hey|ok|okay|hi)\\s+)?$escapedWake[,\\s.!?-]*$")
                if (standaloneRegex.matches(cleaned)) {
                    return ""
                }
                val leadingRegex = Regex("(?i)^[,\\s.!?-]*(?:(?:hey|ok|okay|hi)\\s+)?$escapedWake\\b[,:\\s.!?;-]*")
                if (leadingRegex.containsMatchIn(cleaned)) {
                    cleaned = cleaned.replaceFirst(leadingRegex, "").trim()
                    changed = true
                }
            }
        }
        return cleaned
    }
}
