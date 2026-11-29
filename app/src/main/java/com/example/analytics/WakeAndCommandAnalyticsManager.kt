package com.example.analytics

import android.content.Context
import android.content.SharedPreferences
import com.example.util.MultiFormatReportExporter
import com.example.util.StructuredReportDocument
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID

enum class AnalyticsTimeRange(
    val displayLabel: String,
    val windowMs: Long?
) {
    LAST_7_DAYS("7D", 7L * 24L * 60L * 60L * 1000L),
    LAST_30_DAYS("30D", 30L * 24L * 60L * 60L * 1000L),
    ALL_TIME("All-Time", null)
}

enum class AnalyticsCategoryFilter(val displayLabel: String) {
    ALL("All"),
    WAKE_WORDS("Wake Words"),
    KEYWORDS("Keywords"),
    COMMANDS("Voice Commands")
}

enum class AnalyticsTriggerCategory(val label: String) {
    WAKE_WORD("Wake Word"),
    KEYWORD("Keyword"),
    COMMAND("Command")
}

data class AssistantEngagementMetrics(
    val totalSessions: Int = 0,
    val wakeTriggeredSessions: Int = 0,
    val wakeSessionSharePct: Float = 0f,
    val totalMessages: Int = 0,
    val trackedMinutes: Long = 0L,
    val avgWakeDetectionMs: Long? = null,
    val avgResponseTtftMs: Long? = null,
    val activeAudioRoute: String = "BUILTIN",
    val keywordHitCount: Int = 0,
    val peakUsageSlot: String = "No peak slot yet"
)

data class AnalyticsTriggerEvent(
    val id: String = UUID.randomUUID().toString(),
    val phraseOrCommand: String,
    val category: AnalyticsTriggerCategory,
    val success: Boolean,
    val targetSummary: String = "",
    val confidence: Float = 1f,
    val timestampMs: Long = System.currentTimeMillis()
)

data class CommandHistoryRecord(
    val id: String = UUID.randomUUID().toString(),
    val commandText: String,
    val actionSummary: String,
    val routeOrTarget: String = "",
    val matchedWakePhrase: String = "",
    val success: Boolean = true,
    val timestampMs: Long = System.currentTimeMillis()
)

data class AnalyticsItemMetric(
    val label: String,
    val shortLabel: String,
    val category: AnalyticsTriggerCategory,
    val attempts: Int,
    val successes: Int,
    val failures: Int,
    val successRatePct: Float,
    val lastTriggeredAtMs: Long
)

data class AnalyticsTrendPoint(
    val label: String,
    val attempts: Int,
    val successes: Int,
    val successRatePct: Float
)

data class AnalyticsDashboardSnapshot(
    val timeRange: AnalyticsTimeRange,
    val categoryFilter: AnalyticsCategoryFilter,
    val totalAttempts: Int,
    val totalSuccesses: Int,
    val overallSuccessRatePct: Float,
    val topWakePhrase: String,
    val topCommand: String,
    val items: List<AnalyticsItemMetric>,
    val trendPoints: List<AnalyticsTrendPoint>,
    val recent20Commands: List<CommandHistoryRecord>,
    val generatedAtMs: Long = System.currentTimeMillis(),
    val topKeyword: String = "None yet",
    val wakeWordEventCount: Int = 0,
    val keywordEventCount: Int = 0,
    val commandEventCount: Int = 0,
    val engagementMetrics: AssistantEngagementMetrics = AssistantEngagementMetrics()
)

data class WakeWordSeriesMeta(
    val phrase: String,
    val normalizedKey: String,
    val totalHits30d: Int,
    val successHits30d: Int,
    val successRatePct: Float,
    val sharePct: Float,
    val activeDaysCount: Int,
    val peakDayLabel: String,
    val peakDayHits: Int,
    val lastTriggeredAtMs: Long,
    val colorIndex: Int
)

enum class WakeWordAnalyticsGranularity(val displayLabel: String) {
    DAILY("Daily"),
    WEEKLY("Weekly")
}

data class WakeWordDailyUsagePoint(
    val dayIndex: Int,
    val dayStartMs: Long,
    val dateLabel: String,
    val shortLabel: String,
    val totalHits: Int,
    val countsByNormalizedPhrase: Map<String, Int>
)

data class WakeWordWeeklyUsagePoint(
    val weekIndex: Int,
    val weekStartMs: Long,
    val weekEndMs: Long,
    val weekLabel: String,
    val rangeLabel: String,
    val totalHits: Int,
    val countsByNormalizedPhrase: Map<String, Int>
)

data class WakeWord30DayUsageSnapshot(
    val windowDays: Int = 30,
    val totalWakeHits30d: Int,
    val activeWakeWordsCount: Int,
    val topWakeWord: String,
    val peakDayLabel: String,
    val peakDayHits: Int,
    val dailyAverageHits: Float,
    val series: List<WakeWordSeriesMeta>,
    val dailyPoints: List<WakeWordDailyUsagePoint>,
    val availablePhrases: List<String>,
    val generatedAtMs: Long = System.currentTimeMillis(),
    val weeklyPoints: List<WakeWordWeeklyUsagePoint> = emptyList(),
    val peakWeekLabel: String = "None yet",
    val peakWeekHits: Int = 0,
    val weeklyAverageHits: Float = 0f
)

/**
 * Tracks custom wake-word and voice-command execution analytics (#2) as well as
 * the bounded 20-entry recent voice command log (#5) in SharedPreferences JSON
 * without modifying the Room database schema.
 */
object WakeAndCommandAnalyticsManager {

    private const val PREFS_NAME = "gemi_wake_command_analytics_v1"
    private const val KEY_EVENTS_JSON = "analytics_events_json_v1"
    private const val KEY_RECENT_COMMANDS_JSON = "recent_20_commands_json_v1"
    private const val MAX_STORED_EVENTS = 2500
    const val WAKE_WORD_30D_WINDOW_DAYS = 30
    private const val ONE_DAY_MS = 86_400_000L
    const val MAX_COMMAND_HISTORY_ENTRIES = 20

    private val lock = Any()
    @Volatile
    private var isInitialized = false

    private val _events = MutableStateFlow<List<AnalyticsTriggerEvent>>(emptyList())
    val events: StateFlow<List<AnalyticsTriggerEvent>> = _events.asStateFlow()

    private val _recent20Commands = MutableStateFlow<List<CommandHistoryRecord>>(emptyList())
    val recent20Commands: StateFlow<List<CommandHistoryRecord>> = _recent20Commands.asStateFlow()

    fun ensureInitialized(context: Context) {
        if (isInitialized) return
        synchronized(lock) {
            if (isInitialized) return
            val sp = prefs(context)
            _events.value = parseEvents(sp.getString(KEY_EVENTS_JSON, null))
            _recent20Commands.value = parseCommands(sp.getString(KEY_RECENT_COMMANDS_JSON, null))
            isInitialized = true
        }
    }

    fun resetForTests() {
        synchronized(lock) {
            _events.value = emptyList()
            _recent20Commands.value = emptyList()
            isInitialized = false
        }
    }

    fun recordWakeAttempt(
        context: Context? = null,
        phrase: String,
        success: Boolean,
        targetSummary: String = "",
        confidence: Float = 1f,
        timestampMs: Long = System.currentTimeMillis()
    ) {
        val clean = phrase.trim()
        if (clean.isEmpty()) return
        context?.let { ensureInitialized(it) }
        val event = AnalyticsTriggerEvent(
            phraseOrCommand = clean,
            category = AnalyticsTriggerCategory.WAKE_WORD,
            success = success,
            targetSummary = targetSummary.trim(),
            confidence = confidence.coerceIn(0f, 1f),
            timestampMs = timestampMs
        )
        appendEvent(context, event)
    }

    fun recordKeywordUsage(
        context: Context? = null,
        keyword: String,
        actionSummary: String,
        routeOrTarget: String = "",
        spokenTranscript: String = keyword,
        success: Boolean = true,
        addToRecentCommands: Boolean = true,
        timestampMs: Long = System.currentTimeMillis()
    ) {
        val cleanKeyword = keyword.trim()
        if (cleanKeyword.isEmpty()) return
        context?.let { ensureInitialized(it) }
        val event = AnalyticsTriggerEvent(
            phraseOrCommand = cleanKeyword,
            category = AnalyticsTriggerCategory.KEYWORD,
            success = success,
            targetSummary = actionSummary.trim(),
            confidence = if (success) 1f else 0.4f,
            timestampMs = timestampMs
        )
        appendEvent(context, event)

        if (addToRecentCommands) {
            val cleanTranscript = spokenTranscript.trim().ifBlank { cleanKeyword }
            val record = CommandHistoryRecord(
                commandText = cleanTranscript,
                actionSummary = actionSummary.trim().ifBlank { "Keyword: $cleanKeyword" },
                routeOrTarget = routeOrTarget.trim(),
                matchedWakePhrase = cleanKeyword,
                success = success,
                timestampMs = timestampMs
            )
            synchronized(lock) {
                val updated = (listOf(record) + _recent20Commands.value)
                    .take(MAX_COMMAND_HISTORY_ENTRIES)
                _recent20Commands.value = updated
                if (context != null) {
                    prefs(context).edit()
                        .putString(KEY_RECENT_COMMANDS_JSON, serializeCommands(updated))
                        .apply()
                }
            }
        }
    }

    fun recordCommandExecution(
        context: Context? = null,
        commandText: String,
        actionSummary: String,
        routeOrTarget: String = "",
        matchedWakePhrase: String = "",
        success: Boolean = true,
        timestampMs: Long = System.currentTimeMillis(),
        category: AnalyticsTriggerCategory = AnalyticsTriggerCategory.COMMAND
    ) {
        val cleanCmd = commandText.trim()
        if (cleanCmd.isEmpty()) return
        context?.let { ensureInitialized(it) }
        val event = AnalyticsTriggerEvent(
            phraseOrCommand = cleanCmd,
            category = category,
            success = success,
            targetSummary = actionSummary.trim(),
            confidence = if (success) 1f else 0.4f,
            timestampMs = timestampMs
        )
        appendEvent(context, event)

        val record = CommandHistoryRecord(
            commandText = cleanCmd,
            actionSummary = actionSummary.trim().ifBlank { "Executed" },
            routeOrTarget = routeOrTarget.trim(),
            matchedWakePhrase = matchedWakePhrase.trim(),
            success = success,
            timestampMs = timestampMs
        )
        synchronized(lock) {
            val updated = (listOf(record) + _recent20Commands.value)
                .take(MAX_COMMAND_HISTORY_ENTRIES)
            _recent20Commands.value = updated
            if (context != null) {
                prefs(context).edit()
                    .putString(KEY_RECENT_COMMANDS_JSON, serializeCommands(updated))
                    .apply()
            }
        }
    }

    fun clearRecentCommandHistory(context: Context? = null) {
        synchronized(lock) {
            _recent20Commands.value = emptyList()
            if (context != null) {
                prefs(context).edit().remove(KEY_RECENT_COMMANDS_JSON).apply()
            }
        }
    }

    fun clearAnalyticsEvents(context: Context? = null) {
        synchronized(lock) {
            _events.value = emptyList()
            if (context != null) {
                prefs(context).edit().remove(KEY_EVENTS_JSON).apply()
            }
        }
    }

    fun buildDashboardSnapshot(
        timeRange: AnalyticsTimeRange,
        categoryFilter: AnalyticsCategoryFilter,
        nowMs: Long = System.currentTimeMillis(),
        eventsOverride: List<AnalyticsTriggerEvent>? = null,
        commandsOverride: List<CommandHistoryRecord>? = null,
        engagementMetrics: AssistantEngagementMetrics? = null
    ): AnalyticsDashboardSnapshot {
        val rawEvents = eventsOverride ?: _events.value
        val commands = (commandsOverride ?: _recent20Commands.value).take(MAX_COMMAND_HISTORY_ENTRIES)
        return aggregateSnapshot(
            rawEvents = rawEvents,
            recentCommands = commands,
            timeRange = timeRange,
            categoryFilter = categoryFilter,
            nowMs = nowMs,
            engagementMetrics = engagementMetrics
        )
    }

    fun aggregateSnapshot(
        rawEvents: List<AnalyticsTriggerEvent>,
        recentCommands: List<CommandHistoryRecord>,
        timeRange: AnalyticsTimeRange,
        categoryFilter: AnalyticsCategoryFilter,
        nowMs: Long = System.currentTimeMillis(),
        engagementMetrics: AssistantEngagementMetrics? = null
    ): AnalyticsDashboardSnapshot {
        val cutoff = timeRange.windowMs?.let { nowMs - it }
        val timeFiltered = rawEvents.filter { ev ->
            cutoff == null || ev.timestampMs >= cutoff
        }
        val filtered = timeFiltered.filter { ev ->
            when (categoryFilter) {
                AnalyticsCategoryFilter.ALL -> true
                AnalyticsCategoryFilter.WAKE_WORDS -> ev.category == AnalyticsTriggerCategory.WAKE_WORD
                AnalyticsCategoryFilter.KEYWORDS -> ev.category == AnalyticsTriggerCategory.KEYWORD
                AnalyticsCategoryFilter.COMMANDS -> ev.category == AnalyticsTriggerCategory.COMMAND
            }
        }

        val grouped = filtered.groupBy {
            "${it.category.name}::${it.phraseOrCommand.trim().lowercase(Locale.US)}"
        }
        val items = grouped.values.map { list ->
            val representative = list.maxByOrNull { it.timestampMs } ?: list.first()
            val attempts = list.size
            val successes = list.count { it.success }
            val failures = attempts - successes
            val rate = if (attempts > 0) (successes * 100f) / attempts else 0f
            val display = representative.phraseOrCommand
            val short = if (display.length > 12) display.take(11) + "…" else display
            AnalyticsItemMetric(
                label = display,
                shortLabel = short,
                category = representative.category,
                attempts = attempts,
                successes = successes,
                failures = failures,
                successRatePct = rate,
                lastTriggeredAtMs = list.maxOf { it.timestampMs }
            )
        }.sortedWith(
            compareByDescending<AnalyticsItemMetric> { it.attempts }
                .thenByDescending { it.successRatePct }
                .thenBy { it.label.lowercase(Locale.US) }
        )

        val totalAttempts = filtered.size
        val totalSuccesses = filtered.count { it.success }
        val overallSuccessPct = if (totalAttempts > 0) (totalSuccesses * 100f) / totalAttempts else 0f

        val wakeEvents = timeFiltered.filter { it.category == AnalyticsTriggerCategory.WAKE_WORD }
        val keywordEvents = timeFiltered.filter { it.category == AnalyticsTriggerCategory.KEYWORD }
        val commandEvents = timeFiltered.filter { it.category == AnalyticsTriggerCategory.COMMAND }

        val topWake = wakeEvents
            .groupBy { it.phraseOrCommand.trim().lowercase(Locale.US) }
            .maxByOrNull { it.value.size }
            ?.value?.firstOrNull()?.phraseOrCommand ?: "None yet"

        val topKeyword = keywordEvents
            .groupBy { it.phraseOrCommand.trim().lowercase(Locale.US) }
            .maxByOrNull { it.value.size }
            ?.value?.firstOrNull()?.phraseOrCommand ?: "None yet"

        val topCommand = commandEvents
            .groupBy { it.phraseOrCommand.trim().lowercase(Locale.US) }
            .maxByOrNull { it.value.size }
            ?.value?.firstOrNull()?.phraseOrCommand ?: "None yet"

        val dayFormat = SimpleDateFormat("MM/dd", Locale.US)
        val trendPoints = filtered
            .groupBy { dayFormat.format(Date(it.timestampMs)) }
            .entries
            .sortedBy { it.value.minOf { ev -> ev.timestampMs } }
            .takeLast(10)
            .map { (dayLabel, dayEvents) ->
                val count = dayEvents.size
                val succ = dayEvents.count { it.success }
                AnalyticsTrendPoint(
                    label = dayLabel,
                    attempts = count,
                    successes = succ,
                    successRatePct = if (count > 0) (succ * 100f) / count else 0f
                )
            }

        val resolvedEngagement = (engagementMetrics ?: AssistantEngagementMetrics()).let { base ->
            base.copy(keywordHitCount = maxOf(base.keywordHitCount, keywordEvents.size))
        }

        return AnalyticsDashboardSnapshot(
            timeRange = timeRange,
            categoryFilter = categoryFilter,
            totalAttempts = totalAttempts,
            totalSuccesses = totalSuccesses,
            overallSuccessRatePct = overallSuccessPct,
            topWakePhrase = topWake,
            topCommand = topCommand,
            items = items,
            trendPoints = trendPoints,
            recent20Commands = recentCommands.take(MAX_COMMAND_HISTORY_ENTRIES),
            generatedAtMs = nowMs,
            topKeyword = topKeyword,
            wakeWordEventCount = wakeEvents.size,
            keywordEventCount = keywordEvents.size,
            commandEventCount = commandEvents.size,
            engagementMetrics = resolvedEngagement
        )
    }

    /**
     * Aggregates wake-word trigger frequency per specific wake phrase over the trailing 30 calendar days.
     * Always emits 30 consecutive [WakeWordDailyUsagePoint] buckets (oldest to today, zero-filled for inactive days)
     * so Recharts-style multi-series bar and line charts display an uninterrupted 30-day timeline.
     */
    fun buildLast30DaysWakeWordUsageSnapshot(
        nowMs: Long = System.currentTimeMillis(),
        eventsOverride: List<AnalyticsTriggerEvent>? = null,
        knownWakeWords: List<String> = emptyList()
    ): WakeWord30DayUsageSnapshot {
        val rawEvents = eventsOverride ?: _events.value
        val todayStartCal = Calendar.getInstance().apply {
            timeInMillis = nowMs
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val todayStartMs = todayStartCal.timeInMillis
        val windowStartCal = Calendar.getInstance().apply {
            timeInMillis = todayStartMs
            add(Calendar.DAY_OF_YEAR, -(WAKE_WORD_30D_WINDOW_DAYS - 1))
        }
        val windowStartMs = windowStartCal.timeInMillis
        val windowEndMs = todayStartMs + ONE_DAY_MS - 1L

        val dayBounds = (0 until WAKE_WORD_30D_WINDOW_DAYS).map { idx ->
            val cal = Calendar.getInstance().apply {
                timeInMillis = windowStartMs
                add(Calendar.DAY_OF_YEAR, idx)
            }
            val start = cal.timeInMillis
            val end = if (idx == WAKE_WORD_30D_WINDOW_DAYS - 1) {
                maxOf(start + ONE_DAY_MS - 1L, nowMs)
            } else {
                start + ONE_DAY_MS - 1L
            }
            start to end
        }

        val wakeEvents30d = rawEvents.filter { ev ->
            ev.category == AnalyticsTriggerCategory.WAKE_WORD &&
                ev.timestampMs in windowStartMs..maxOf(windowEndMs, nowMs)
        }

        val dateFormat = SimpleDateFormat("MM/dd", Locale.US)

        // Track display casing & events per normalized wake phrase key
        val eventsByKey = linkedMapOf<String, MutableList<AnalyticsTriggerEvent>>()
        val displayPhraseByKey = linkedMapOf<String, String>()

        wakeEvents30d.forEach { ev ->
            val cleanPhrase = ev.phraseOrCommand.trim()
            if (cleanPhrase.isEmpty()) return@forEach
            val key = cleanPhrase.lowercase(Locale.US)
            eventsByKey.getOrPut(key) { mutableListOf() }.add(ev)
            val existingNewestTs = eventsByKey[key]?.maxOfOrNull { it.timestampMs } ?: 0L
            if (!displayPhraseByKey.containsKey(key) || ev.timestampMs >= existingNewestTs) {
                displayPhraseByKey[key] = cleanPhrase
            }
        }

        knownWakeWords.forEach { rawKnown ->
            val cleanKnown = rawKnown.trim()
            if (cleanKnown.isNotEmpty()) {
                val key = cleanKnown.lowercase(Locale.US)
                if (!displayPhraseByKey.containsKey(key)) {
                    displayPhraseByKey[key] = cleanKnown
                }
            }
        }

        val dailyCountsPerDay: Array<MutableMap<String, Int>> = Array(WAKE_WORD_30D_WINDOW_DAYS) {
            linkedMapOf()
        }

        wakeEvents30d.forEach { ev ->
            val cleanPhrase = ev.phraseOrCommand.trim()
            if (cleanPhrase.isEmpty()) return@forEach
            val key = cleanPhrase.lowercase(Locale.US)
            val dayIdx = dayBounds.indexOfFirst { (start, end) ->
                ev.timestampMs in start..end
            }
            if (dayIdx in 0 until WAKE_WORD_30D_WINDOW_DAYS) {
                val dayMap = dailyCountsPerDay[dayIdx]
                dayMap[key] = (dayMap[key] ?: 0) + 1
            }
        }

        val dailyPoints = dayBounds.mapIndexed { idx, (start, _) ->
            val dateLabel = dateFormat.format(Date(start))
            val shortLabel = if (idx == WAKE_WORD_30D_WINDOW_DAYS - 1) "Today" else dateLabel
            val counts = dailyCountsPerDay[idx].toMap()
            WakeWordDailyUsagePoint(
                dayIndex = idx,
                dayStartMs = start,
                dateLabel = dateLabel,
                shortLabel = shortLabel,
                totalHits = counts.values.sum(),
                countsByNormalizedPhrase = counts
            )
        }

        val totalWakeHits30d = wakeEvents30d.size

        val unsortedSeries = displayPhraseByKey.entries.map { (key, displayPhrase) ->
            val phraseEvents = eventsByKey[key].orEmpty()
            val totalHits = phraseEvents.size
            val successes = phraseEvents.count { it.success }
            val successRate = if (totalHits > 0) (successes * 100f) / totalHits else 0f
            val sharePct = if (totalWakeHits30d > 0) (totalHits * 100f) / totalWakeHits30d else 0f
            var activeDays = 0
            var peakDayHits = 0
            var peakDayLabel = "-"
            dailyPoints.forEach { pt ->
                val dayHits = pt.countsByNormalizedPhrase[key] ?: 0
                if (dayHits > 0) {
                    activeDays++
                    if (dayHits >= peakDayHits) {
                        peakDayHits = dayHits
                        peakDayLabel = pt.dateLabel
                    }
                }
            }
            val lastTs = phraseEvents.maxOfOrNull { it.timestampMs } ?: 0L
            WakeWordSeriesMeta(
                phrase = displayPhrase,
                normalizedKey = key,
                totalHits30d = totalHits,
                successHits30d = successes,
                successRatePct = successRate,
                sharePct = sharePct,
                activeDaysCount = activeDays,
                peakDayLabel = peakDayLabel,
                peakDayHits = peakDayHits,
                lastTriggeredAtMs = lastTs,
                colorIndex = 0
            )
        }.sortedWith(
            compareByDescending<WakeWordSeriesMeta> { it.totalHits30d }
                .thenByDescending { it.successRatePct }
                .thenBy { it.phrase.lowercase(Locale.US) }
        )

        val series = unsortedSeries.mapIndexed { index, item ->
            item.copy(colorIndex = index)
        }

        val activeWakeWordsCount = series.count { it.totalHits30d > 0 }
        val topWakeWord = series.firstOrNull { it.totalHits30d > 0 }?.phrase ?: "None yet"
        val peakDayPoint = dailyPoints.maxByOrNull { it.totalHits }
        val peakDayHits = peakDayPoint?.totalHits ?: 0
        val peakDayLabel = if (peakDayHits > 0 && peakDayPoint != null) {
            peakDayPoint.dateLabel
        } else {
            "None yet"
        }

        // Aggregate the 30-day window into contiguous chronological weekly buckets
        val weekBuckets = dailyPoints.chunked(7)
        val weeklyPoints = weekBuckets.mapIndexed { weekIndex, chunk ->
            val firstDay = chunk.first()
            val lastDay = chunk.last()
            val combinedCounts = linkedMapOf<String, Int>()
            chunk.forEach { dayPt ->
                dayPt.countsByNormalizedPhrase.forEach { (phraseKey, count) ->
                    combinedCounts[phraseKey] = (combinedCounts[phraseKey] ?: 0) + count
                }
            }
            val weekNumLabel = if (weekIndex == weekBuckets.lastIndex) "This Wk" else "Wk ${weekIndex + 1}"
            val rangeLabel = if (firstDay.dateLabel == lastDay.dateLabel) {
                firstDay.dateLabel
            } else {
                "${firstDay.dateLabel}–${lastDay.dateLabel}"
            }
            WakeWordWeeklyUsagePoint(
                weekIndex = weekIndex,
                weekStartMs = firstDay.dayStartMs,
                weekEndMs = lastDay.dayStartMs + ONE_DAY_MS - 1L,
                weekLabel = weekNumLabel,
                rangeLabel = rangeLabel,
                totalHits = combinedCounts.values.sum(),
                countsByNormalizedPhrase = combinedCounts.toMap()
            )
        }
        val peakWeekPoint = weeklyPoints.maxByOrNull { it.totalHits }
        val peakWeekHits = peakWeekPoint?.totalHits ?: 0
        val peakWeekLabel = if (peakWeekHits > 0 && peakWeekPoint != null) {
            "${peakWeekPoint.weekLabel} (${peakWeekPoint.rangeLabel})"
        } else {
            "None yet"
        }
        val weeklyAverageHits = if (weeklyPoints.isNotEmpty()) {
            totalWakeHits30d.toFloat() / weeklyPoints.size.toFloat()
        } else {
            0f
        }

        return WakeWord30DayUsageSnapshot(
            windowDays = WAKE_WORD_30D_WINDOW_DAYS,
            totalWakeHits30d = totalWakeHits30d,
            activeWakeWordsCount = activeWakeWordsCount,
            topWakeWord = topWakeWord,
            peakDayLabel = peakDayLabel,
            peakDayHits = peakDayHits,
            dailyAverageHits = totalWakeHits30d.toFloat() / WAKE_WORD_30D_WINDOW_DAYS.toFloat(),
            series = series,
            dailyPoints = dailyPoints,
            availablePhrases = series.map { it.phrase },
            generatedAtMs = nowMs,
            weeklyPoints = weeklyPoints,
            peakWeekLabel = peakWeekLabel,
            peakWeekHits = peakWeekHits,
            weeklyAverageHits = weeklyAverageHits
        )
    }

    fun buildAnalyticsReportDocument(
        snapshot: AnalyticsDashboardSnapshot,
        wakeWord30DaySnapshot: WakeWord30DayUsageSnapshot? = null
    ): StructuredReportDocument {
        val dateFmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        val generatedLabel = dateFmt.format(Date(snapshot.generatedAtMs))
        val eng = snapshot.engagementMetrics

        val jsonRoot = JSONObject().apply {
            put("reportType", "GemiWakeAndCommandAnalytics")
            put("generatedAtMs", snapshot.generatedAtMs)
            put("generatedAt", generatedLabel)
            put("timeRange", snapshot.timeRange.displayLabel)
            put("categoryFilter", snapshot.categoryFilter.displayLabel)
            put("totalAttempts", snapshot.totalAttempts)
            put("totalSuccesses", snapshot.totalSuccesses)
            put("overallSuccessRatePct", String.format(Locale.US, "%.1f", snapshot.overallSuccessRatePct).toDouble())
            put("wakeWordEventCount", snapshot.wakeWordEventCount)
            put("keywordEventCount", snapshot.keywordEventCount)
            put("commandEventCount", snapshot.commandEventCount)
            put("topWakePhrase", snapshot.topWakePhrase)
            put("topKeyword", snapshot.topKeyword)
            put("topCommand", snapshot.topCommand)
            put(
                "engagementMetrics",
                JSONObject().apply {
                    put("totalSessions", eng.totalSessions)
                    put("wakeTriggeredSessions", eng.wakeTriggeredSessions)
                    put("wakeSessionSharePct", String.format(Locale.US, "%.1f", eng.wakeSessionSharePct).toDouble())
                    put("totalMessages", eng.totalMessages)
                    put("trackedMinutes", eng.trackedMinutes)
                    put("keywordHitCount", eng.keywordHitCount)
                    put("activeAudioRoute", eng.activeAudioRoute)
                    put("peakUsageSlot", eng.peakUsageSlot)
                    eng.avgWakeDetectionMs?.let { put("avgWakeDetectionMs", it) }
                    eng.avgResponseTtftMs?.let { put("avgResponseTtftMs", it) }
                }
            )
            put(
                "metrics",
                JSONArray().apply {
                    snapshot.items.forEach { item ->
                        put(
                            JSONObject().apply {
                                put("label", item.label)
                                put("category", item.category.label)
                                put("attempts", item.attempts)
                                put("successes", item.successes)
                                put("failures", item.failures)
                                put("successRatePct", String.format(Locale.US, "%.1f", item.successRatePct).toDouble())
                                put("lastTriggeredAtMs", item.lastTriggeredAtMs)
                            }
                        )
                    }
                }
            )
            put(
                "trend",
                JSONArray().apply {
                    snapshot.trendPoints.forEach { pt ->
                        put(
                            JSONObject().apply {
                                put("label", pt.label)
                                put("attempts", pt.attempts)
                                put("successes", pt.successes)
                                put("successRatePct", String.format(Locale.US, "%.1f", pt.successRatePct).toDouble())
                            }
                        )
                    }
                }
            )
            if (wakeWord30DaySnapshot != null) {
                put(
                    "wakeWord30DayUsage",
                    JSONObject().apply {
                        put("windowDays", wakeWord30DaySnapshot.windowDays)
                        put("totalWakeHits30d", wakeWord30DaySnapshot.totalWakeHits30d)
                        put("activeWakeWordsCount", wakeWord30DaySnapshot.activeWakeWordsCount)
                        put("topWakeWord", wakeWord30DaySnapshot.topWakeWord)
                        put("peakDayLabel", wakeWord30DaySnapshot.peakDayLabel)
                        put("peakDayHits", wakeWord30DaySnapshot.peakDayHits)
                        put(
                            "series",
                            JSONArray().apply {
                                wakeWord30DaySnapshot.series.forEach { s ->
                                    put(
                                        JSONObject().apply {
                                            put("phrase", s.phrase)
                                            put("totalHits30d", s.totalHits30d)
                                            put("successHits30d", s.successHits30d)
                                            put("sharePct", String.format(Locale.US, "%.1f", s.sharePct).toDouble())
                                            put("activeDaysCount", s.activeDaysCount)
                                            put("peakDayLabel", s.peakDayLabel)
                                            put("peakDayHits", s.peakDayHits)
                                        }
                                    )
                                }
                            }
                        )
                    }
                )
            }
        }

        val md = buildString {
            appendLine("# Gemi Wake Word, Keyword & Engagement Analytics")
            appendLine()
            appendLine("- **Generated**: $generatedLabel")
            appendLine("- **Window**: ${snapshot.timeRange.displayLabel} | **Filter**: ${snapshot.categoryFilter.displayLabel}")
            appendLine("- **Total Triggers**: ${snapshot.totalAttempts} (${snapshot.totalSuccesses} succeeded)")
            appendLine("- **Success Rate**: ${String.format(Locale.US, "%.1f%%", snapshot.overallSuccessRatePct)}")
            appendLine("- **Wake Word Hits**: ${snapshot.wakeWordEventCount} (Top: ${snapshot.topWakePhrase})")
            appendLine("- **Keyword Usage Hits**: ${snapshot.keywordEventCount} (Top: ${snapshot.topKeyword})")
            appendLine("- **Voice Command Hits**: ${snapshot.commandEventCount} (Top: ${snapshot.topCommand})")
            appendLine()
            appendLine("## Assistant Engagement Metrics")
            appendLine("- **Sessions**: ${eng.totalSessions} (${eng.wakeTriggeredSessions} wake-triggered, ${String.format(Locale.US, "%.1f%%", eng.wakeSessionSharePct)})")
            appendLine("- **Messages Exchanged**: ${eng.totalMessages} | **Active Time**: ${eng.trackedMinutes}m")
            appendLine("- **Audio Route**: ${eng.activeAudioRoute} | **Peak Window**: ${eng.peakUsageSlot}")
            appendLine("- **Latency**: Wake ${eng.avgWakeDetectionMs?.let { "${it}ms" } ?: "N/A"} | TTFT ${eng.avgResponseTtftMs?.let { "${it}ms" } ?: "N/A"}")
            appendLine()
            appendLine("| Phrase / Keyword / Command | Category | Frequency | Succeeded | Success Rate |")
            appendLine("| --- | --- | ---: | ---: | ---: |")
            if (snapshot.items.isEmpty()) {
                appendLine("| (No triggers recorded in window) | - | 0 | 0 | 0.0% |")
            } else {
                snapshot.items.forEach { item ->
                    appendLine(
                        "| ${item.label.replace("|", "\\|")} | ${item.category.label} | ${item.attempts} | ${item.successes} | ${String.format(Locale.US, "%.1f%%", item.successRatePct)} |"
                    )
                }
            }
            if (wakeWord30DaySnapshot != null) {
                appendLine()
                appendLine("## 30-Day Specific Wake Word Usage Frequency")
                appendLine("- **Total 30D Wake Triggers**: ${wakeWord30DaySnapshot.totalWakeHits30d} | **Top Wake Word**: ${wakeWord30DaySnapshot.topWakeWord} | **Peak Day**: ${wakeWord30DaySnapshot.peakDayLabel} (${wakeWord30DaySnapshot.peakDayHits}x)")
                appendLine()
                appendLine("| Wake Word | 30D Hits | Share % | Active Days | Peak Day |")
                appendLine("| --- | ---: | ---: | ---: | --- |")
                wakeWord30DaySnapshot.series.forEach { s ->
                    appendLine(
                        "| ${s.phrase.replace("|", "\\|")} | ${s.totalHits30d} | ${String.format(Locale.US, "%.1f%%", s.sharePct)} | ${s.activeDaysCount}/30 | ${s.peakDayLabel} (${s.peakDayHits}x) |"
                    )
                }
            }
        }

        val txt = buildString {
            appendLine("GEMI WAKE WORD, KEYWORD & ENGAGEMENT ANALYTICS")
            appendLine("Generated: $generatedLabel")
            appendLine("Window: ${snapshot.timeRange.displayLabel} | Filter: ${snapshot.categoryFilter.displayLabel}")
            appendLine("Total Triggers: ${snapshot.totalAttempts} | Successes: ${snapshot.totalSuccesses} | Rate: ${String.format(Locale.US, "%.1f%%", snapshot.overallSuccessRatePct)}")
            appendLine("Wake Words: ${snapshot.wakeWordEventCount} (Top: ${snapshot.topWakePhrase})")
            appendLine("Keyword Usage: ${snapshot.keywordEventCount} (Top: ${snapshot.topKeyword})")
            appendLine("Voice Commands: ${snapshot.commandEventCount} (Top: ${snapshot.topCommand})")
            appendLine("Engagement: ${eng.totalSessions} sessions (${eng.wakeTriggeredSessions} wake, ${String.format(Locale.US, "%.1f%%", eng.wakeSessionSharePct)}) | ${eng.totalMessages} msgs | ${eng.trackedMinutes}m active")
            appendLine("Telemetry: Route=${eng.activeAudioRoute} | Peak=${eng.peakUsageSlot} | Wake=${eng.avgWakeDetectionMs ?: -1}ms | TTFT=${eng.avgResponseTtftMs ?: -1}ms")
            appendLine("------------------------------------------------------------")
            if (snapshot.items.isEmpty()) {
                appendLine("No events recorded in the selected window.")
            } else {
                snapshot.items.forEachIndexed { idx, item ->
                    appendLine(
                        "${idx + 1}. [${item.category.label}] ${item.label} -> ${item.attempts} hits (${item.successes} ok, ${String.format(Locale.US, "%.1f%%", item.successRatePct)})"
                    )
                }
            }
            if (wakeWord30DaySnapshot != null) {
                appendLine("------------------------------------------------------------")
                appendLine("30-DAY SPECIFIC WAKE WORD USAGE (${wakeWord30DaySnapshot.totalWakeHits30d} total, Peak: ${wakeWord30DaySnapshot.peakDayLabel} @ ${wakeWord30DaySnapshot.peakDayHits}x)")
                wakeWord30DaySnapshot.series.forEachIndexed { idx, s ->
                    appendLine(
                        "${idx + 1}. \"${s.phrase}\" -> ${s.totalHits30d} hits (${String.format(Locale.US, "%.1f%%", s.sharePct)}, ${s.activeDaysCount}/30 active days, peak ${s.peakDayLabel} ${s.peakDayHits}x)"
                    )
                }
            }
        }

        val htmlBody = buildString {
            appendLine(
                "<p><strong>Window:</strong> ${MultiFormatReportExporter.escapeHtml(snapshot.timeRange.displayLabel)} &nbsp;|&nbsp; " +
                    "<strong>Filter:</strong> ${MultiFormatReportExporter.escapeHtml(snapshot.categoryFilter.displayLabel)} &nbsp;|&nbsp; " +
                    "<strong>Total:</strong> ${snapshot.totalAttempts} &nbsp;|&nbsp; " +
                    "<strong>Success Rate:</strong> ${String.format(Locale.US, "%.1f%%", snapshot.overallSuccessRatePct)}</p>"
            )
            appendLine(
                "<p><strong>Wake Words:</strong> ${snapshot.wakeWordEventCount} (${MultiFormatReportExporter.escapeHtml(snapshot.topWakePhrase)}) &nbsp;|&nbsp; " +
                    "<strong>Keywords:</strong> ${snapshot.keywordEventCount} (${MultiFormatReportExporter.escapeHtml(snapshot.topKeyword)}) &nbsp;|&nbsp; " +
                    "<strong>Commands:</strong> ${snapshot.commandEventCount} (${MultiFormatReportExporter.escapeHtml(snapshot.topCommand)})</p>"
            )
            appendLine("<h2>Assistant Engagement Metrics</h2>")
            appendLine(
                "<table><thead><tr><th>Sessions</th><th>Wake Share</th><th>Messages</th><th>Active Mins</th><th>Audio Route</th><th>Peak Window</th></tr></thead>" +
                    "<tbody><tr><td>${eng.totalSessions} (${eng.wakeTriggeredSessions} wake)</td>" +
                    "<td>${String.format(Locale.US, "%.1f%%", eng.wakeSessionSharePct)}</td>" +
                    "<td>${eng.totalMessages}</td><td>${eng.trackedMinutes}m</td>" +
                    "<td>${MultiFormatReportExporter.escapeHtml(eng.activeAudioRoute)}</td>" +
                    "<td>${MultiFormatReportExporter.escapeHtml(eng.peakUsageSlot)}</td></tr></tbody></table>"
            )
            appendLine("<h2>Wake Frequency, Keyword Usage &amp; Command Reliability</h2>")
            appendLine("<table><thead><tr><th>Phrase / Keyword / Command</th><th>Category</th><th>Frequency</th><th>Succeeded</th><th>Success Rate</th></tr></thead><tbody>")
            if (snapshot.items.isEmpty()) {
                appendLine("<tr><td colspan='5'>No analytics events recorded yet.</td></tr>")
            } else {
                snapshot.items.forEach { item ->
                    val cls = if (item.successRatePct >= 75f) "badge-ok" else "badge-warn"
                    appendLine(
                        "<tr><td>${MultiFormatReportExporter.escapeHtml(item.label)}</td>" +
                            "<td>${MultiFormatReportExporter.escapeHtml(item.category.label)}</td>" +
                            "<td>${item.attempts}</td><td>${item.successes}</td>" +
                            "<td class='$cls'>${String.format(Locale.US, "%.1f%%", item.successRatePct)}</td></tr>"
                    )
                }
            }
            appendLine("</tbody></table>")
            if (wakeWord30DaySnapshot != null) {
                appendLine("<h2>30-Day Specific Wake Word Usage Frequency</h2>")
                appendLine("<p><strong>30D Wake Hits:</strong> ${wakeWord30DaySnapshot.totalWakeHits30d} &nbsp;|&nbsp; <strong>Top Wake Word:</strong> ${MultiFormatReportExporter.escapeHtml(wakeWord30DaySnapshot.topWakeWord)} &nbsp;|&nbsp; <strong>Peak Day:</strong> ${MultiFormatReportExporter.escapeHtml(wakeWord30DaySnapshot.peakDayLabel)} (${wakeWord30DaySnapshot.peakDayHits}x)</p>")
                appendLine("<table><thead><tr><th>Wake Word</th><th>30D Hits</th><th>Share %</th><th>Active Days</th><th>Peak Day</th></tr></thead><tbody>")
                wakeWord30DaySnapshot.series.forEach { s ->
                    appendLine(
                        "<tr><td>${MultiFormatReportExporter.escapeHtml(s.phrase)}</td>" +
                            "<td>${s.totalHits30d}</td><td>${String.format(Locale.US, "%.1f%%", s.sharePct)}</td>" +
                            "<td>${s.activeDaysCount}/30</td><td>${MultiFormatReportExporter.escapeHtml(s.peakDayLabel)} (${s.peakDayHits}x)</td></tr>"
                    )
                }
                appendLine("</tbody></table>")
            }
        }

        val pdfLines = buildList {
            add("Window: ${snapshot.timeRange.displayLabel} | Filter: ${snapshot.categoryFilter.displayLabel}")
            add("Total Triggers: ${snapshot.totalAttempts} | Succeeded: ${snapshot.totalSuccesses} (${String.format(Locale.US, "%.1f%%", snapshot.overallSuccessRatePct)})")
            add("Wake Words: ${snapshot.wakeWordEventCount} (Top: ${snapshot.topWakePhrase})")
            add("Keyword Usage: ${snapshot.keywordEventCount} (Top: ${snapshot.topKeyword})")
            add("Voice Commands: ${snapshot.commandEventCount} (Top: ${snapshot.topCommand})")
            add("Engagement: ${eng.totalSessions} sessions (${eng.wakeTriggeredSessions} wake), ${eng.totalMessages} msgs, ${eng.trackedMinutes}m")
            add("Route: ${eng.activeAudioRoute} | Peak: ${eng.peakUsageSlot}")
            add("")
            add("Wake, Keyword & Command Breakdown:")
            if (snapshot.items.isEmpty()) {
                add("  (No triggers recorded yet)")
            } else {
                snapshot.items.forEachIndexed { idx, item ->
                    add(
                        "${idx + 1}. ${item.label} [${item.category.label}] - ${item.attempts}x (${item.successes} ok, ${String.format(Locale.US, "%.1f%%", item.successRatePct)})"
                    )
                }
            }
            if (wakeWord30DaySnapshot != null) {
                add("")
                add("30-Day Specific Wake Word Usage (${wakeWord30DaySnapshot.totalWakeHits30d} hits, Peak: ${wakeWord30DaySnapshot.peakDayLabel} @ ${wakeWord30DaySnapshot.peakDayHits}x):")
                wakeWord30DaySnapshot.series.forEachIndexed { idx, s ->
                    add("  ${idx + 1}. ${s.phrase}: ${s.totalHits30d} hits (${String.format(Locale.US, "%.1f%%", s.sharePct)}, ${s.activeDaysCount}/30 days)")
                }
            }
        }

        val csv = buildString {
            appendLine("record_type,window,category,label,attempts_or_hits,successes,failures,success_rate_pct,share_pct,active_days,peak_day")
            if (snapshot.items.isEmpty() && (wakeWord30DaySnapshot == null || wakeWord30DaySnapshot.series.isEmpty())) {
                appendLine(
                    listOf(
                        "summary",
                        MultiFormatReportExporter.escapeCsvField(snapshot.timeRange.displayLabel),
                        MultiFormatReportExporter.escapeCsvField(snapshot.categoryFilter.displayLabel),
                        "No triggers recorded",
                        "0",
                        "0",
                        "0",
                        "0.0",
                        "0.0",
                        "0/30",
                        "-"
                    ).joinToString(",")
                )
            } else {
                snapshot.items.forEach { item ->
                    appendLine(
                        listOf(
                            "window_metric",
                            MultiFormatReportExporter.escapeCsvField(snapshot.timeRange.displayLabel),
                            MultiFormatReportExporter.escapeCsvField(item.category.label),
                            MultiFormatReportExporter.escapeCsvField(item.label),
                            item.attempts.toString(),
                            item.successes.toString(),
                            item.failures.toString(),
                            String.format(Locale.US, "%.1f", item.successRatePct),
                            "",
                            "",
                            ""
                        ).joinToString(",")
                    )
                }
                if (wakeWord30DaySnapshot != null) {
                    wakeWord30DaySnapshot.series.forEach { s ->
                        appendLine(
                            listOf(
                                "wake_word_30d_summary",
                                "Last 30 Days",
                                "Wake Word",
                                MultiFormatReportExporter.escapeCsvField(s.phrase),
                                s.totalHits30d.toString(),
                                s.successHits30d.toString(),
                                (s.totalHits30d - s.successHits30d).coerceAtLeast(0).toString(),
                                String.format(Locale.US, "%.1f", s.successRatePct),
                                String.format(Locale.US, "%.1f", s.sharePct),
                                "${s.activeDaysCount}/30",
                                MultiFormatReportExporter.escapeCsvField("${s.peakDayLabel} (${s.peakDayHits}x)")
                            ).joinToString(",")
                        )
                    }
                }
            }
        }

        return StructuredReportDocument(
            title = "Gemi Analytics Dashboard Report",
            subtitle = "Wake Word Frequency, Keyword Usage & Assistant Engagement",
            generatedAtLabel = generatedLabel,
            jsonContent = jsonRoot.toString(2),
            markdownContent = md,
            plainTextContent = txt,
            htmlBodyContent = htmlBody,
            pdfLines = pdfLines,
            csvContent = csv
        )
    }

    /**
     * Builds a dedicated export document focused on the user's 30-day specific wake-word usage data
     * for JSON, CSV, and PDF (as well as MD/TXT/DOC) exports.
     */
    fun buildWakeWordUsageReportDocument(
        wakeWord30DaySnapshot: WakeWord30DayUsageSnapshot,
        selectedPhraseKey: String? = null
    ): StructuredReportDocument {
        val dateFmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        val isoDayFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val generatedLabel = dateFmt.format(Date(wakeWord30DaySnapshot.generatedAtMs))
        val cleanSelectedKey = selectedPhraseKey?.trim()?.lowercase(Locale.US)?.takeIf { it.isNotEmpty() }
        val targetSeries = if (cleanSelectedKey != null) {
            wakeWord30DaySnapshot.series.filter { it.normalizedKey == cleanSelectedKey }
                .ifEmpty { wakeWord30DaySnapshot.series }
        } else {
            wakeWord30DaySnapshot.series
        }
        val activeFilterLabel = if (cleanSelectedKey != null && targetSeries.size == 1) {
            targetSeries.first().phrase
        } else {
            "All Wake Words"
        }

        val jsonRoot = JSONObject().apply {
            put("reportType", "GemiWakeWordUsage30DayReport")
            put("generatedAtMs", wakeWord30DaySnapshot.generatedAtMs)
            put("generatedAt", generatedLabel)
            put("windowDays", wakeWord30DaySnapshot.windowDays)
            put("phraseFilter", activeFilterLabel)
            put("totalWakeHits30d", targetSeries.sumOf { it.totalHits30d })
            put("activeWakeWordsCount", targetSeries.count { it.totalHits30d > 0 })
            put("topWakeWord", wakeWord30DaySnapshot.topWakeWord)
            put("peakDayLabel", wakeWord30DaySnapshot.peakDayLabel)
            put("peakDayHits", wakeWord30DaySnapshot.peakDayHits)
            put("dailyAverageHits", String.format(Locale.US, "%.2f", wakeWord30DaySnapshot.dailyAverageHits).toDouble())
            put(
                "wakeWords",
                JSONArray().apply {
                    targetSeries.forEach { s ->
                        put(
                            JSONObject().apply {
                                put("phrase", s.phrase)
                                put("totalHits30d", s.totalHits30d)
                                put("successHits30d", s.successHits30d)
                                put("failureHits30d", (s.totalHits30d - s.successHits30d).coerceAtLeast(0))
                                put("successRatePct", String.format(Locale.US, "%.1f", s.successRatePct).toDouble())
                                put("sharePct", String.format(Locale.US, "%.1f", s.sharePct).toDouble())
                                put("activeDaysCount", s.activeDaysCount)
                                put("peakDayLabel", s.peakDayLabel)
                                put("peakDayHits", s.peakDayHits)
                                put("lastTriggeredAtMs", s.lastTriggeredAtMs)
                            }
                        )
                    }
                }
            )
            put(
                "dailyTimeline",
                JSONArray().apply {
                    wakeWord30DaySnapshot.dailyPoints.forEach { pt ->
                        val filteredCounts = if (cleanSelectedKey != null && targetSeries.size == 1) {
                            val key = targetSeries.first().normalizedKey
                            val hits = pt.countsByNormalizedPhrase[key] ?: 0
                            if (hits > 0) mapOf(targetSeries.first().phrase to hits) else emptyMap()
                        } else {
                            pt.countsByNormalizedPhrase.entries.associate { (normKey, hits) ->
                                val display = wakeWord30DaySnapshot.series
                                    .firstOrNull { it.normalizedKey == normKey }?.phrase ?: normKey
                                display to hits
                            }
                        }
                        put(
                            JSONObject().apply {
                                put("dayIndex", pt.dayIndex)
                                put("isoDate", isoDayFmt.format(Date(pt.dayStartMs)))
                                put("dateLabel", pt.dateLabel)
                                put("shortLabel", pt.shortLabel)
                                put("totalHits", filteredCounts.values.sum())
                                put(
                                    "countsByWakeWord",
                                    JSONObject().apply {
                                        filteredCounts.forEach { (phrase, hits) -> put(phrase, hits) }
                                    }
                                )
                            }
                        )
                    }
                }
            )
        }

        val csv = buildWakeWordUsageCsv(
            wakeWord30DaySnapshot = wakeWord30DaySnapshot,
            targetSeries = targetSeries,
            isoDayFmt = isoDayFmt
        )

        val md = buildString {
            appendLine("# Gemi 30-Day Specific Wake Word Usage Report")
            appendLine()
            appendLine("- **Generated**: $generatedLabel")
            appendLine("- **Filter**: $activeFilterLabel | **Window**: Last ${wakeWord30DaySnapshot.windowDays} Days")
            appendLine("- **Total Wake Hits**: ${targetSeries.sumOf { it.totalHits30d }} | **Top Wake Word**: ${wakeWord30DaySnapshot.topWakeWord} | **Peak Day**: ${wakeWord30DaySnapshot.peakDayLabel} (${wakeWord30DaySnapshot.peakDayHits}x)")
            appendLine()
            appendLine("| Wake Word | 30D Hits | Succeeded | Success Rate | Share % | Active Days | Peak Day |")
            appendLine("| --- | ---: | ---: | ---: | ---: | ---: | --- |")
            if (targetSeries.isEmpty()) {
                appendLine("| (No wake words recorded) | 0 | 0 | 0.0% | 0.0% | 0/30 | - |")
            } else {
                targetSeries.forEach { s ->
                    appendLine(
                        "| ${s.phrase.replace("|", "\\|")} | ${s.totalHits30d} | ${s.successHits30d} | " +
                            "${String.format(Locale.US, "%.1f%%", s.successRatePct)} | " +
                            "${String.format(Locale.US, "%.1f%%", s.sharePct)} | ${s.activeDaysCount}/30 | ${s.peakDayLabel} (${s.peakDayHits}x) |"
                    )
                }
            }
        }

        val txt = buildString {
            appendLine("GEMI 30-DAY SPECIFIC WAKE WORD USAGE REPORT")
            appendLine("Generated: $generatedLabel | Filter: $activeFilterLabel")
            appendLine("Total 30D Wake Hits: ${targetSeries.sumOf { it.totalHits30d }} | Top: ${wakeWord30DaySnapshot.topWakeWord} | Peak: ${wakeWord30DaySnapshot.peakDayLabel} (${wakeWord30DaySnapshot.peakDayHits}x)")
            appendLine("------------------------------------------------------------")
            if (targetSeries.isEmpty()) {
                appendLine("No wake word usage recorded in the last 30 days.")
            } else {
                targetSeries.forEachIndexed { idx, s ->
                    appendLine(
                        "${idx + 1}. \"${s.phrase}\" -> ${s.totalHits30d} hits (${s.successHits30d} ok, " +
                            "${String.format(Locale.US, "%.1f%%", s.successRatePct)}, share ${String.format(Locale.US, "%.1f%%", s.sharePct)}, " +
                            "${s.activeDaysCount}/30 active days, peak ${s.peakDayLabel} ${s.peakDayHits}x)"
                    )
                }
            }
        }

        val htmlBody = buildString {
            appendLine(
                "<p><strong>Window:</strong> Last ${wakeWord30DaySnapshot.windowDays} Days &nbsp;|&nbsp; " +
                    "<strong>Filter:</strong> ${MultiFormatReportExporter.escapeHtml(activeFilterLabel)} &nbsp;|&nbsp; " +
                    "<strong>Total Hits:</strong> ${targetSeries.sumOf { it.totalHits30d }} &nbsp;|&nbsp; " +
                    "<strong>Peak Day:</strong> ${MultiFormatReportExporter.escapeHtml(wakeWord30DaySnapshot.peakDayLabel)} (${wakeWord30DaySnapshot.peakDayHits}x)</p>"
            )
            appendLine("<h2>Specific Wake Word Totals</h2>")
            appendLine("<table><thead><tr><th>Wake Word</th><th>30D Hits</th><th>Succeeded</th><th>Success Rate</th><th>Share %</th><th>Active Days</th><th>Peak Day</th></tr></thead><tbody>")
            if (targetSeries.isEmpty()) {
                appendLine("<tr><td colspan='7'>No wake word triggers recorded in the last 30 days.</td></tr>")
            } else {
                targetSeries.forEach { s ->
                    appendLine(
                        "<tr><td>${MultiFormatReportExporter.escapeHtml(s.phrase)}</td>" +
                            "<td>${s.totalHits30d}</td><td>${s.successHits30d}</td>" +
                            "<td>${String.format(Locale.US, "%.1f%%", s.successRatePct)}</td>" +
                            "<td>${String.format(Locale.US, "%.1f%%", s.sharePct)}</td>" +
                            "<td>${s.activeDaysCount}/30</td>" +
                            "<td>${MultiFormatReportExporter.escapeHtml(s.peakDayLabel)} (${s.peakDayHits}x)</td></tr>"
                    )
                }
            }
            appendLine("</tbody></table>")
        }

        val pdfLines = buildList {
            add("Filter: $activeFilterLabel | Window: Last ${wakeWord30DaySnapshot.windowDays} Days")
            add("Total 30D Wake Hits: ${targetSeries.sumOf { it.totalHits30d }} | Top: ${wakeWord30DaySnapshot.topWakeWord}")
            add("Peak Day: ${wakeWord30DaySnapshot.peakDayLabel} (${wakeWord30DaySnapshot.peakDayHits} hits) | Daily Avg: ${String.format(Locale.US, "%.2f", wakeWord30DaySnapshot.dailyAverageHits)}")
            add("")
            add("Specific Wake Word Breakdown:")
            if (targetSeries.isEmpty()) {
                add("  (No wake word usage recorded in the last 30 days)")
            } else {
                targetSeries.forEachIndexed { idx, s ->
                    add(
                        "${idx + 1}. ${s.phrase}: ${s.totalHits30d} hits (${s.successHits30d} ok, " +
                            "${String.format(Locale.US, "%.1f%%", s.successRatePct)} success, " +
                            "${String.format(Locale.US, "%.1f%%", s.sharePct)} share, ${s.activeDaysCount}/30 days, peak ${s.peakDayLabel})"
                    )
                }
            }
            val activeDays = wakeWord30DaySnapshot.dailyPoints.filter { pt ->
                targetSeries.sumOf { s -> pt.countsByNormalizedPhrase[s.normalizedKey] ?: 0 } > 0
            }
            if (activeDays.isNotEmpty()) {
                add("")
                add("Active Daily Counts (MM/dd):")
                activeDays.forEach { pt ->
                    val perPhrase = targetSeries.mapNotNull { s ->
                        val c = pt.countsByNormalizedPhrase[s.normalizedKey] ?: 0
                        if (c > 0) "${s.phrase}=$c" else null
                    }.joinToString(", ")
                    val totalDay = targetSeries.sumOf { s -> pt.countsByNormalizedPhrase[s.normalizedKey] ?: 0 }
                    add("  ${pt.dateLabel} (${pt.shortLabel}): $totalDay total [$perPhrase]")
                }
            }
        }

        return StructuredReportDocument(
            title = "Gemi 30-Day Wake Word Usage",
            subtitle = "Specific Wake Phrase Frequency & Reliability ($activeFilterLabel)",
            generatedAtLabel = generatedLabel,
            jsonContent = jsonRoot.toString(2),
            markdownContent = md,
            plainTextContent = txt,
            htmlBodyContent = htmlBody,
            pdfLines = pdfLines,
            csvContent = csv
        )
    }

    private fun buildWakeWordUsageCsv(
        wakeWord30DaySnapshot: WakeWord30DayUsageSnapshot,
        targetSeries: List<WakeWordSeriesMeta>,
        isoDayFmt: SimpleDateFormat
    ): String = buildString {
        appendLine("record_type,date,date_label,wake_word,hits,succeeded,success_rate_pct,share_pct,active_days,peak_day")
        if (targetSeries.isEmpty()) {
            appendLine("summary,,,No wake word triggers recorded,0,0,0.0,0.0,0/30,-")
        } else {
            targetSeries.forEach { s ->
                appendLine(
                    listOf(
                        "summary",
                        "",
                        "Last 30 Days",
                        MultiFormatReportExporter.escapeCsvField(s.phrase),
                        s.totalHits30d.toString(),
                        s.successHits30d.toString(),
                        String.format(Locale.US, "%.1f", s.successRatePct),
                        String.format(Locale.US, "%.1f", s.sharePct),
                        "${s.activeDaysCount}/30",
                        MultiFormatReportExporter.escapeCsvField("${s.peakDayLabel} (${s.peakDayHits}x)")
                    ).joinToString(",")
                )
            }
        }
        wakeWord30DaySnapshot.dailyPoints.forEach { pt ->
            val iso = isoDayFmt.format(Date(pt.dayStartMs))
            val dayTotal = targetSeries.sumOf { s -> pt.countsByNormalizedPhrase[s.normalizedKey] ?: 0 }
            appendLine(
                listOf(
                    "daily_total",
                    iso,
                    MultiFormatReportExporter.escapeCsvField(pt.dateLabel),
                    "ALL_SELECTED",
                    dayTotal.toString(),
                    "",
                    "",
                    "",
                    "",
                    ""
                ).joinToString(",")
            )
            targetSeries.forEach { s ->
                val hits = pt.countsByNormalizedPhrase[s.normalizedKey] ?: 0
                if (hits > 0) {
                    appendLine(
                        listOf(
                            "daily_phrase",
                            iso,
                            MultiFormatReportExporter.escapeCsvField(pt.dateLabel),
                            MultiFormatReportExporter.escapeCsvField(s.phrase),
                            hits.toString(),
                            "",
                            "",
                            "",
                            "",
                            ""
                        ).joinToString(",")
                    )
                }
            }
        }
    }

    fun buildCommandHistoryReportDocument(
        commands: List<CommandHistoryRecord>,
        nowMs: Long = System.currentTimeMillis()
    ): StructuredReportDocument {
        val dateFmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        val generatedLabel = dateFmt.format(Date(nowMs))
        val top20 = commands.take(MAX_COMMAND_HISTORY_ENTRIES)

        val jsonRoot = JSONObject().apply {
            put("reportType", "GemiVoiceCommandHistoryLast20")
            put("generatedAtMs", nowMs)
            put("generatedAt", generatedLabel)
            put("count", top20.size)
            put(
                "commands",
                JSONArray().apply {
                    top20.forEachIndexed { idx, cmd ->
                        put(
                            JSONObject().apply {
                                put("index", idx + 1)
                                put("id", cmd.id)
                                put("commandText", cmd.commandText)
                                put("actionSummary", cmd.actionSummary)
                                put("routeOrTarget", cmd.routeOrTarget)
                                put("matchedWakePhrase", cmd.matchedWakePhrase)
                                put("success", cmd.success)
                                put("timestampMs", cmd.timestampMs)
                                put("timestampFormatted", dateFmt.format(Date(cmd.timestampMs)))
                            }
                        )
                    }
                }
            )
        }

        val md = buildString {
            appendLine("# Gemi Voice Command History (Last 20)")
            appendLine()
            appendLine("- **Generated**: $generatedLabel")
            appendLine("- **Entries**: ${top20.size} / $MAX_COMMAND_HISTORY_ENTRIES")
            appendLine()
            appendLine("| # | Time | Spoken Command | Outcome | Status |")
            appendLine("| ---: | --- | --- | --- | --- |")
            if (top20.isEmpty()) {
                appendLine("| - | - | (No recent voice commands logged) | - | - |")
            } else {
                top20.forEachIndexed { idx, cmd ->
                    val ts = dateFmt.format(Date(cmd.timestampMs))
                    val status = if (cmd.success) "Success" else "Failed"
                    appendLine(
                        "| ${idx + 1} | $ts | ${cmd.commandText.replace("|", "\\|")} | ${cmd.actionSummary.replace("|", "\\|")} | $status |"
                    )
                }
            }
        }

        val txt = buildString {
            appendLine("GEMI VOICE COMMAND HISTORY (LAST 20)")
            appendLine("Generated: $generatedLabel | Count: ${top20.size}")
            appendLine("------------------------------------------------------------")
            if (top20.isEmpty()) {
                appendLine("No recent voice commands recorded.")
            } else {
                top20.forEachIndexed { idx, cmd ->
                    val ts = dateFmt.format(Date(cmd.timestampMs))
                    val status = if (cmd.success) "OK" else "FAIL"
                    appendLine("${idx + 1}. [$ts] [$status] \"${cmd.commandText}\" -> ${cmd.actionSummary}")
                }
            }
        }

        val htmlBody = buildString {
            appendLine("<p><strong>Recorded Commands:</strong> ${top20.size} (max $MAX_COMMAND_HISTORY_ENTRIES)</p>")
            appendLine("<table><thead><tr><th>#</th><th>Timestamp</th><th>Spoken Command</th><th>Action / Target</th><th>Status</th></tr></thead><tbody>")
            if (top20.isEmpty()) {
                appendLine("<tr><td colspan='5'>No recent voice commands recorded yet.</td></tr>")
            } else {
                top20.forEachIndexed { idx, cmd ->
                    val ts = dateFmt.format(Date(cmd.timestampMs))
                    val cls = if (cmd.success) "badge-ok" else "badge-warn"
                    val status = if (cmd.success) "OK" else "FAIL"
                    appendLine(
                        "<tr><td>${idx + 1}</td><td>$ts</td>" +
                            "<td>${MultiFormatReportExporter.escapeHtml(cmd.commandText)}</td>" +
                            "<td>${MultiFormatReportExporter.escapeHtml(cmd.actionSummary)}</td>" +
                            "<td class='$cls'>$status</td></tr>"
                    )
                }
            }
            appendLine("</tbody></table>")
        }

        val pdfLines = buildList {
            add("Recorded Voice Commands: ${top20.size} / $MAX_COMMAND_HISTORY_ENTRIES")
            add("")
            if (top20.isEmpty()) {
                add("  (No recent voice commands recorded)")
            } else {
                top20.forEachIndexed { idx, cmd ->
                    val ts = dateFmt.format(Date(cmd.timestampMs))
                    val status = if (cmd.success) "OK" else "FAIL"
                    add("${idx + 1}. [$ts] [$status] \"${cmd.commandText}\" -> ${cmd.actionSummary}")
                }
            }
        }

        return StructuredReportDocument(
            title = "Gemi Voice Command History (Last 20)",
            subtitle = "Diagnostics Debug & Replay Log",
            generatedAtLabel = generatedLabel,
            jsonContent = jsonRoot.toString(2),
            markdownContent = md,
            plainTextContent = txt,
            htmlBodyContent = htmlBody,
            pdfLines = pdfLines
        )
    }

    private fun appendEvent(context: Context?, event: AnalyticsTriggerEvent) {
        synchronized(lock) {
            val updated = (listOf(event) + _events.value).take(MAX_STORED_EVENTS)
            _events.value = updated
            if (context != null) {
                prefs(context).edit()
                    .putString(KEY_EVENTS_JSON, serializeEvents(updated))
                    .apply()
            }
        }
    }

    private fun serializeEvents(list: List<AnalyticsTriggerEvent>): String {
        val arr = JSONArray()
        list.forEach { ev ->
            arr.put(
                JSONObject().apply {
                    put("id", ev.id)
                    put("phraseOrCommand", ev.phraseOrCommand)
                    put("category", ev.category.name)
                    put("success", ev.success)
                    put("targetSummary", ev.targetSummary)
                    put("confidence", ev.confidence.toDouble())
                    put("timestampMs", ev.timestampMs)
                }
            )
        }
        return arr.toString()
    }

    private fun parseEvents(raw: String?): List<AnalyticsTriggerEvent> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val phrase = obj.optString("phraseOrCommand", "").trim()
                    if (phrase.isEmpty()) continue
                    val cat = runCatching {
                        AnalyticsTriggerCategory.valueOf(obj.optString("category", "WAKE_WORD"))
                    }.getOrDefault(AnalyticsTriggerCategory.WAKE_WORD)
                    add(
                        AnalyticsTriggerEvent(
                            id = obj.optString("id", UUID.randomUUID().toString()),
                            phraseOrCommand = phrase,
                            category = cat,
                            success = obj.optBoolean("success", true),
                            targetSummary = obj.optString("targetSummary", ""),
                            confidence = obj.optDouble("confidence", 1.0).toFloat(),
                            timestampMs = obj.optLong("timestampMs", System.currentTimeMillis())
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun serializeCommands(list: List<CommandHistoryRecord>): String {
        val arr = JSONArray()
        list.take(MAX_COMMAND_HISTORY_ENTRIES).forEach { cmd ->
            arr.put(
                JSONObject().apply {
                    put("id", cmd.id)
                    put("commandText", cmd.commandText)
                    put("actionSummary", cmd.actionSummary)
                    put("routeOrTarget", cmd.routeOrTarget)
                    put("matchedWakePhrase", cmd.matchedWakePhrase)
                    put("success", cmd.success)
                    put("timestampMs", cmd.timestampMs)
                }
            )
        }
        return arr.toString()
    }

    private fun parseCommands(raw: String?): List<CommandHistoryRecord> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val text = obj.optString("commandText", "").trim()
                    if (text.isEmpty()) continue
                    add(
                        CommandHistoryRecord(
                            id = obj.optString("id", UUID.randomUUID().toString()),
                            commandText = text,
                            actionSummary = obj.optString("actionSummary", "Executed"),
                            routeOrTarget = obj.optString("routeOrTarget", ""),
                            matchedWakePhrase = obj.optString("matchedWakePhrase", ""),
                            success = obj.optBoolean("success", true),
                            timestampMs = obj.optLong("timestampMs", System.currentTimeMillis())
                        )
                    )
                }
            }.take(MAX_COMMAND_HISTORY_ENTRIES)
        }.getOrDefault(emptyList())
    }

    private fun prefs(context: Context): SharedPreferences {
        val appCtx = context.applicationContext ?: context
        return appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }
}
