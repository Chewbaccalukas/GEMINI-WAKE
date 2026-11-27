package com.example.reminder

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * Represents a scheduled contextual reminder tied to a specific [ChatSession] (`chatId`).
 */
data class ChatReminder(
    val id: String = UUID.randomUUID().toString(),
    val chatId: Long,
    val chatTitle: String,
    val taskText: String,
    val sourceText: String,
    val triggerAtEpochMs: Long,
    val createdAtEpochMs: Long = System.currentTimeMillis(),
    val isCompleted: Boolean = false,
    val hasFired: Boolean = false
) {
    val formattedDueLabel: String
        get() = ContextualReminderManager.formatDueTimestamp(triggerAtEpochMs)
}

/**
 * Represents a parsed natural-language reminder candidate surfaced in a confirmation chip
 * before scheduling.
 */
data class ReminderCandidate(
    val chatId: Long,
    val chatTitle: String,
    val taskText: String,
    val sourceText: String,
    val triggerAtEpochMs: Long
) {
    val formattedDueLabel: String
        get() = ContextualReminderManager.formatDueTimestamp(triggerAtEpochMs)
}

/**
 * Manages natural-language detection, persistence, notification delivery, and optional
 * voice announcements for contextual reminders within chats.
 */
object ContextualReminderManager {
    const val PREFS_NAME = "gemini_wake_contextual_reminders"
    const val KEY_REMINDERS_JSON = "contextual_reminders_json"
    const val NOTIFICATION_CHANNEL_ID = "contextual_chat_reminders_channel"
    const val EXTRA_REMINDER_CHAT_ID = "extra_reminder_chat_id"
    const val EXTRA_REMINDER_ID = "extra_reminder_id"

    private val _allReminders = MutableStateFlow<List<ChatReminder>>(emptyList())
    val allReminders: StateFlow<List<ChatReminder>> = _allReminders.asStateFlow()

    private val reminderPrefixRegex = Regex(
        pattern = "^(?:hey\\s+gemini[,\\s]+|okay\\s+gemini[,\\s]+|please\\s+)?(?:remind\\s+me\\s+(?:to\\s+|about\\s+)?|set\\s+(?:a\\s+)?reminder\\s+(?:to\\s+|for\\s+)?|don'?t\\s+let\\s+me\\s+forget\\s+to\\s+|remember\\s+to\\s+)(.+)$",
        option = RegexOption.IGNORE_CASE
    )

    private val inDurationRegex = Regex(
        pattern = "\\b(?:in)\\s+(\\d+)\\s*(minute|minutes|min|mins|hour|hours|hr|hrs|day|days)\\b",
        option = RegexOption.IGNORE_CASE
    )

    private val atClockTimeRegex = Regex(
        pattern = "\\b(?:at)\\s+(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm)?\\b",
        option = RegexOption.IGNORE_CASE
    )

    private val timeSuffixCleanupRegex = Regex(
        pattern = "\\b(?:in\\s+\\d+\\s*(?:minute|minutes|min|mins|hour|hours|hr|hrs|day|days)|tomorrow\\s*(?:morning|afternoon|evening|night)?|tonight|this\\s+(?:morning|afternoon|evening)|next\\s+week|at\\s+\\d{1,2}(?::\\d{2})?\\s*(?:am|pm)?)\\s*$",
        option = RegexOption.IGNORE_CASE
    )

    fun initialize(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_REMINDERS_JSON, null)
        _allReminders.value = parseRemindersJson(raw)
        ensureNotificationChannel(context)
    }

    /**
     * Parses a user message or voice transcript (e.g., `"Remind me to buy milk tomorrow"`)
     * into a [ReminderCandidate] for the active chat.
     */
    fun parseReminderCandidate(
        text: String,
        chatId: Long,
        chatTitle: String,
        nowMs: Long = System.currentTimeMillis()
    ): ReminderCandidate? {
        if (chatId <= 0L) return null
        val cleaned = text.trim()
        if (cleaned.length < 6) return null

        val match = reminderPrefixRegex.find(cleaned) ?: return null
        val body = match.groupValues[1].trim().trimEnd('.', '!', '?')
        if (body.isBlank()) return null

        val triggerAtMs = resolveTriggerTimeMs(body, nowMs)
        val extractedTask = body
            .replace(timeSuffixCleanupRegex, "")
            .trim()
            .trimEnd(',', '.', '!', '?')
            .ifBlank { body }
            .replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.getDefault()) else it.toString() }

        return ReminderCandidate(
            chatId = chatId,
            chatTitle = chatTitle.ifBlank { "Chat #$chatId" },
            taskText = extractedTask,
            sourceText = cleaned,
            triggerAtEpochMs = triggerAtMs
        )
    }

    /**
     * Resolves natural-language relative or calendar time expressions into an epoch timestamp.
     */
    fun resolveTriggerTimeMs(
        phrase: String,
        nowMs: Long = System.currentTimeMillis()
    ): Long {
        val lower = phrase.lowercase(Locale.US)

        // 1. "in X minutes / hours / days"
        val durationMatch = inDurationRegex.find(lower)
        if (durationMatch != null) {
            val amount = durationMatch.groupValues[1].toLongOrNull()?.coerceAtLeast(1L) ?: 1L
            val unit = durationMatch.groupValues[2].lowercase(Locale.US)
            val deltaMs = when {
                unit.startsWith("min") -> amount * 60_000L
                unit.startsWith("h") -> amount * 3_600_000L
                unit.startsWith("d") -> amount * 86_400_000L
                else -> amount * 3_600_000L
            }
            return nowMs + deltaMs
        }

        val cal = Calendar.getInstance().apply { timeInMillis = nowMs }

        // 2. Check explicit clock time ("at 5pm", "at 9:30 am")
        val clockMatch = atClockTimeRegex.find(lower)
        val hasTomorrow = lower.contains("tomorrow")
        val hasNextWeek = lower.contains("next week")

        if (hasNextWeek) {
            cal.add(Calendar.DAY_OF_YEAR, 7)
            cal.set(Calendar.HOUR_OF_DAY, 9)
            cal.set(Calendar.MINUTE, 0)
            cal.set(Calendar.SECOND, 0)
            cal.set(Calendar.MILLISECOND, 0)
            return cal.timeInMillis
        }

        if (hasTomorrow) {
            cal.add(Calendar.DAY_OF_YEAR, 1)
            when {
                lower.contains("afternoon") -> cal.set(Calendar.HOUR_OF_DAY, 14)
                lower.contains("evening") || lower.contains("night") -> cal.set(Calendar.HOUR_OF_DAY, 19)
                else -> cal.set(Calendar.HOUR_OF_DAY, 9)
            }
            cal.set(Calendar.MINUTE, 0)
            cal.set(Calendar.SECOND, 0)
            cal.set(Calendar.MILLISECOND, 0)
        } else if (lower.contains("tonight") || lower.contains("this evening")) {
            cal.set(Calendar.HOUR_OF_DAY, 20)
            cal.set(Calendar.MINUTE, 0)
            cal.set(Calendar.SECOND, 0)
            cal.set(Calendar.MILLISECOND, 0)
            if (cal.timeInMillis <= nowMs) {
                cal.add(Calendar.DAY_OF_YEAR, 1)
            }
        } else if (lower.contains("this afternoon")) {
            cal.set(Calendar.HOUR_OF_DAY, 15)
            cal.set(Calendar.MINUTE, 0)
            cal.set(Calendar.SECOND, 0)
            cal.set(Calendar.MILLISECOND, 0)
            if (cal.timeInMillis <= nowMs) {
                cal.add(Calendar.DAY_OF_YEAR, 1)
            }
        }

        if (clockMatch != null) {
            val rawHour = clockMatch.groupValues[1].toIntOrNull() ?: 9
            val rawMinute = clockMatch.groupValues[2].toIntOrNull() ?: 0
            val amPm = clockMatch.groupValues[3].lowercase(Locale.US)
            val hour24 = when {
                amPm == "pm" && rawHour in 1..11 -> rawHour + 12
                amPm == "am" && rawHour == 12 -> 0
                else -> rawHour.coerceIn(0, 23)
            }
            cal.set(Calendar.HOUR_OF_DAY, hour24)
            cal.set(Calendar.MINUTE, rawMinute.coerceIn(0, 59))
            cal.set(Calendar.SECOND, 0)
            cal.set(Calendar.MILLISECOND, 0)
            if (!hasTomorrow && cal.timeInMillis <= nowMs) {
                cal.add(Calendar.DAY_OF_YEAR, 1)
            }
            return cal.timeInMillis
        }

        if (hasTomorrow || lower.contains("tonight") || lower.contains("this evening") || lower.contains("this afternoon")) {
            return cal.timeInMillis
        }

        // Default: +1 hour from now
        return nowMs + 3_600_000L
    }

    fun formatDueTimestamp(epochMs: Long): String {
        val formatter = SimpleDateFormat("MMM d, h:mm a", Locale.getDefault())
        return formatter.format(Date(epochMs))
    }

    suspend fun confirmCandidateReminder(
        context: Context,
        candidate: ReminderCandidate
    ): ChatReminder = withContext(Dispatchers.IO) {
        val reminder = ChatReminder(
            chatId = candidate.chatId,
            chatTitle = candidate.chatTitle,
            taskText = candidate.taskText,
            sourceText = candidate.sourceText,
            triggerAtEpochMs = candidate.triggerAtEpochMs
        )
        val updated = (_allReminders.value + reminder).sortedBy { it.triggerAtEpochMs }
        saveRemindersInternal(context, updated)
        reminder
    }

    suspend fun addCustomReminder(
        context: Context,
        chatId: Long,
        chatTitle: String,
        taskText: String,
        triggerAtEpochMs: Long
    ): ChatReminder = withContext(Dispatchers.IO) {
        val cleanTask = taskText.trim()
        val reminder = ChatReminder(
            chatId = chatId,
            chatTitle = chatTitle.ifBlank { "Chat #$chatId" },
            taskText = cleanTask,
            sourceText = cleanTask,
            triggerAtEpochMs = triggerAtEpochMs
        )
        val updated = (_allReminders.value + reminder).sortedBy { it.triggerAtEpochMs }
        saveRemindersInternal(context, updated)
        reminder
    }

    suspend fun completeReminder(
        context: Context,
        reminderId: String
    ) = withContext(Dispatchers.IO) {
        val updated = _allReminders.value.map { item ->
            if (item.id == reminderId) item.copy(isCompleted = true, hasFired = true) else item
        }
        saveRemindersInternal(context, updated)
    }

    suspend fun deleteReminder(
        context: Context,
        reminderId: String
    ) = withContext(Dispatchers.IO) {
        val updated = _allReminders.value.filterNot { it.id == reminderId }
        saveRemindersInternal(context, updated)
    }

    fun getActiveRemindersForChat(chatId: Long): List<ChatReminder> {
        return _allReminders.value
            .filter { it.chatId == chatId && !it.isCompleted }
            .sortedBy { it.triggerAtEpochMs }
    }

    /**
     * Checks for any due reminders (`triggerAtEpochMs <= nowMs && !isCompleted && !hasFired`),
     * posts a system notification that deep-links to the reminder's chat, and invokes
     * [onVoiceAnnouncement] when voice alerts are enabled.
     */
    suspend fun evaluateAndFireDueReminders(
        context: Context,
        nowMs: Long = System.currentTimeMillis(),
        onVoiceAnnouncement: ((ChatReminder) -> Unit)? = null
    ): List<ChatReminder> = withContext(Dispatchers.IO) {
        val current = _allReminders.value
        val dueList = current.filter { !it.isCompleted && !it.hasFired && it.triggerAtEpochMs <= nowMs }
        if (dueList.isEmpty()) return@withContext emptyList()

        val dueIds = dueList.map { it.id }.toSet()
        val updated = current.map { item ->
            if (dueIds.contains(item.id)) item.copy(hasFired = true) else item
        }
        saveRemindersInternal(context, updated)

        for (due in dueList) {
            postReminderNotification(context, due)
            onVoiceAnnouncement?.invoke(due)
        }
        dueList
    }

    private fun saveRemindersInternal(context: Context, list: List<ChatReminder>) {
        _allReminders.value = list
        val arr = JSONArray()
        for (item in list) {
            arr.put(
                JSONObject()
                    .put("id", item.id)
                    .put("chatId", item.chatId)
                    .put("chatTitle", item.chatTitle)
                    .put("taskText", item.taskText)
                    .put("sourceText", item.sourceText)
                    .put("triggerAtEpochMs", item.triggerAtEpochMs)
                    .put("createdAtEpochMs", item.createdAtEpochMs)
                    .put("isCompleted", item.isCompleted)
                    .put("hasFired", item.hasFired)
            )
        }
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_REMINDERS_JSON, arr.toString()).apply()
    }

    private fun parseRemindersJson(raw: String?): List<ChatReminder> {
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            val result = ArrayList<ChatReminder>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("id", "")
                val chatId = obj.optLong("chatId", -1L)
                val taskText = obj.optString("taskText", "")
                if (id.isNotBlank() && chatId > 0L && taskText.isNotBlank()) {
                    result.add(
                        ChatReminder(
                            id = id,
                            chatId = chatId,
                            chatTitle = obj.optString("chatTitle", "Chat #$chatId"),
                            taskText = taskText,
                            sourceText = obj.optString("sourceText", taskText),
                            triggerAtEpochMs = obj.optLong("triggerAtEpochMs", 0L),
                            createdAtEpochMs = obj.optLong("createdAtEpochMs", 0L),
                            isCompleted = obj.optBoolean("isCompleted", false),
                            hasFired = obj.optBoolean("hasFired", false)
                        )
                    )
                }
            }
            result.sortedBy { it.triggerAtEpochMs }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun ensureNotificationChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (nm.getNotificationChannel(NOTIFICATION_CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    NOTIFICATION_CHANNEL_ID,
                    "Contextual Chat Reminders",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "Notifications for contextual task reminders scheduled inside chats"
                }
                nm.createNotificationChannel(channel)
            }
            val silentId = "${NOTIFICATION_CHANNEL_ID}_visual"
            if (nm.getNotificationChannel(silentId) == null) {
                val silentChannel = NotificationChannel(
                    silentId,
                    "Contextual Chat Reminders (Visual)",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Visual-only reminder alerts used while microphone is active"
                    setSound(null, null)
                    enableVibration(false)
                }
                nm.createNotificationChannel(silentChannel)
            }
        }
    }

    fun postReminderNotification(context: Context, reminder: ChatReminder) {
        ensureNotificationChannel(context)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val hasPerm = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!hasPerm) return
        }

        val launchIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_REMINDER_CHAT_ID, reminder.chatId)
            putExtra(EXTRA_REMINDER_ID, reminder.id)
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            reminder.id.hashCode(),
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val audioGated = com.example.voice.AudioStateMediator.shouldSuppressAudibleFeedback()
        val channelId = if (audioGated) "${NOTIFICATION_CHANNEL_ID}_visual" else NOTIFICATION_CHANNEL_ID
        val titleText = "Reminder • ${reminder.chatTitle}"
        val builder = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(titleText)
            .setContentText(reminder.taskText)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)

        if (audioGated) {
            builder.setPriority(NotificationCompat.PRIORITY_LOW)
                .setSound(null)
                .setVibrate(longArrayOf(0L))
                .setSilent(true)
            com.example.voice.AudioStateMediator.dispatchSystemCue(
                context = context,
                category = "CHAT_REMINDER",
                summary = "$titleText: ${reminder.taskText}",
                hapticPattern = com.example.voice.HapticPatternType.VOICE_COMMAND_TRIGGERED,
                emitVisualBanner = true,
                audibleAction = {}
            )
        } else {
            builder.setPriority(NotificationCompat.PRIORITY_HIGH)
        }

        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        nm?.notify(reminder.id.hashCode(), builder.build())
    }
}
