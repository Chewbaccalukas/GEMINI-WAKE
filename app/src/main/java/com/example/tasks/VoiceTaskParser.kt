package com.example.tasks

import java.util.Calendar
import java.util.Locale

data class ParsedTaskResult(
    val title: String,
    val due: String? = null,
    val priority: String = "NORMAL"
)

object VoiceTaskParser {

    fun parseSpokenInput(spokenText: String): ParsedTaskResult {
        val clean = spokenText.trim()
        if (clean.isEmpty()) {
            return ParsedTaskResult(title = "New Task")
        }

        var priority = "NORMAL"
        val lower = clean.lowercase(Locale.ROOT)
        if (lower.contains("high priority") || lower.contains("urgent") || lower.contains("important")) {
            priority = "HIGH"
        }

        var dueDate: String? = null
        val calendar = Calendar.getInstance()

        when {
            lower.contains("tomorrow") -> {
                calendar.add(Calendar.DAY_OF_YEAR, 1)
                dueDate = String.format(Locale.ROOT, "%04d-%02d-%02d", calendar.get(Calendar.YEAR), calendar.get(Calendar.MONTH) + 1, calendar.get(Calendar.DAY_OF_MONTH))
            }
            lower.contains("today") -> {
                dueDate = String.format(Locale.ROOT, "%04d-%02d-%02d", calendar.get(Calendar.YEAR), calendar.get(Calendar.MONTH) + 1, calendar.get(Calendar.DAY_OF_MONTH))
            }
            lower.contains("next week") -> {
                calendar.add(Calendar.WEEK_OF_YEAR, 1)
                dueDate = String.format(Locale.ROOT, "%04d-%02d-%02d", calendar.get(Calendar.YEAR), calendar.get(Calendar.MONTH) + 1, calendar.get(Calendar.DAY_OF_MONTH))
            }
        }

        // Clean up priority keywords or due phrases from title if desired, or keep original title
        var title = clean
            .replace(Regex("(?i)\\b(high priority|urgent|important|tomorrow|today|next week)\\b"), "")
            .replace(Regex("\\s+"), " ")
            .trim()

        if (title.isEmpty()) {
            title = clean
        }

        return ParsedTaskResult(
            title = title,
            due = dueDate,
            priority = priority
        )
    }
}
