package com.example.util

import android.content.Context
import com.example.voice.KeywordDictionaryLogEntry
import com.example.voice.KeywordEvaluationOutcome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

data class KeywordDictionaryStatsSnapshot(
    val totalEvaluations: Int = 0,
    val matchedChatsCount: Int = 0,
    val matchedFunctionsCount: Int = 0,
    val ignoredConversationalCount: Int = 0,
    val cancelledByUserCount: Int = 0,
    val noMatchCount: Int = 0,
    val targetUnavailableOrDisabledCount: Int = 0,
    val matchRatePercent: Float = 0f,
    val averageParseLatencyMs: Double = 0.0,
    val topMatchedKeywords: List<Pair<String, Int>> = emptyList()
)

/**
 * Guard 4: Non-blocking asynchronous audit log pipeline for the Keyword Dictionary.
 * Uses a bounded [Channel] (`capacity = 64`, `BufferOverflow.DROP_OLDEST`) drained on
 * [Dispatchers.IO] into app-private storage (`filesDir`) so live speech recognition
 * callbacks never block on disk I/O.
 */
object KeywordDictionaryLogManager {

    const val LOG_CHANNEL_CAPACITY = 64
    const val MAX_RETAINED_LOGS = 500
    const val MAX_EXPORT_RECORDS = 500
    private const val LOG_FILE_NAME = "gemi_keyword_dictionary_log.jsonl"

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val isConsumerStarted = AtomicBoolean(false)
    private val isDiskLoaded = AtomicBoolean(false)
    private val memoryLock = Any()

    @Volatile
    private var appContextRef: Context? = null

    private val logChannel = Channel<KeywordDictionaryLogEntry>(
        capacity = LOG_CHANNEL_CAPACITY,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )

    private val memoryEntries = ArrayDeque<KeywordDictionaryLogEntry>(MAX_RETAINED_LOGS)

    private val _logEntries = MutableStateFlow<List<KeywordDictionaryLogEntry>>(emptyList())
    val logEntries: StateFlow<List<KeywordDictionaryLogEntry>> = _logEntries.asStateFlow()

    private val _statsSnapshot = MutableStateFlow(KeywordDictionaryStatsSnapshot())
    val statsSnapshot: StateFlow<KeywordDictionaryStatsSnapshot> = _statsSnapshot.asStateFlow()

    fun ensureInitialized(context: Context) {
        val appCtx = context.applicationContext
        appContextRef = appCtx
        startChannelConsumerIfNeeded()
        if (isDiskLoaded.compareAndSet(false, true)) {
            ioScope.launch {
                loadFromDiskInternal(appCtx)
            }
        }
    }

    /**
     * Non-blocking enqueue onto the bounded channel (`capacity = 64`, `DROP_OLDEST`).
     * Immediately updates the in-memory UI stream and schedules background disk persistence.
     */
    fun recordEvaluation(context: Context, entry: KeywordDictionaryLogEntry) {
        val appCtx = context.applicationContext
        appContextRef = appCtx
        startChannelConsumerIfNeeded()
        updateInMemoryRingAndStats(entry)
        logChannel.trySend(entry)
    }

    fun clearLogs(context: Context) {
        val appCtx = context.applicationContext
        appContextRef = appCtx
        synchronized(memoryLock) {
            memoryEntries.clear()
            _logEntries.value = emptyList()
            _statsSnapshot.value = KeywordDictionaryStatsSnapshot()
        }
        ioScope.launch {
            runCatching {
                val file = File(appCtx.filesDir, LOG_FILE_NAME)
                if (file.exists()) file.writeText("")
            }
        }
    }

    private fun startChannelConsumerIfNeeded() {
        if (!isConsumerStarted.compareAndSet(false, true)) return
        ioScope.launch {
            for (entry in logChannel) {
                val ctx = appContextRef ?: continue
                appendEntryToDiskInternal(ctx, entry)
            }
        }
    }

    private fun updateInMemoryRingAndStats(entry: KeywordDictionaryLogEntry) {
        val snapshotList: List<KeywordDictionaryLogEntry>
        synchronized(memoryLock) {
            memoryEntries.addFirst(entry)
            while (memoryEntries.size > MAX_RETAINED_LOGS) {
                memoryEntries.removeLast()
            }
            snapshotList = memoryEntries.toList()
        }
        _logEntries.value = snapshotList
        _statsSnapshot.value = computeStats(snapshotList)
    }

    fun computeStats(entries: List<KeywordDictionaryLogEntry>): KeywordDictionaryStatsSnapshot {
        if (entries.isEmpty()) return KeywordDictionaryStatsSnapshot()
        var matchedChats = 0
        var matchedFunctions = 0
        var ignoredConversational = 0
        var cancelled = 0
        var noMatch = 0
        var unavailableOrDisabled = 0
        var totalLatency = 0.0
        val keywordCounts = mutableMapOf<String, Int>()

        entries.forEach { e ->
            totalLatency += e.parseDurationMs.coerceAtLeast(0.0)
            when (e.outcome) {
                KeywordEvaluationOutcome.MATCHED_CHAT -> {
                    matchedChats++
                    e.matchedKeyword?.takeIf { it.isNotBlank() }?.let { kw ->
                        keywordCounts[kw] = (keywordCounts[kw] ?: 0) + 1
                    }
                }
                KeywordEvaluationOutcome.MATCHED_FUNCTION -> {
                    matchedFunctions++
                    e.matchedKeyword?.takeIf { it.isNotBlank() }?.let { kw ->
                        keywordCounts[kw] = (keywordCounts[kw] ?: 0) + 1
                    }
                }
                KeywordEvaluationOutcome.IGNORED_CONVERSATIONAL_CONTEXT -> ignoredConversational++
                KeywordEvaluationOutcome.CANCELLED_BY_USER -> cancelled++
                KeywordEvaluationOutcome.NO_MATCH -> noMatch++
                KeywordEvaluationOutcome.DISABLED_RULE,
                KeywordEvaluationOutcome.TARGET_UNAVAILABLE -> unavailableOrDisabled++
            }
        }

        val positiveHits = matchedChats + matchedFunctions
        val matchRate = (positiveHits.toFloat() / entries.size.toFloat()) * 100f
        val avgLatency = totalLatency / entries.size.toDouble()
        val topKeywords = keywordCounts.entries
            .sortedByDescending { it.value }
            .take(5)
            .map { it.key to it.value }

        return KeywordDictionaryStatsSnapshot(
            totalEvaluations = entries.size,
            matchedChatsCount = matchedChats,
            matchedFunctionsCount = matchedFunctions,
            ignoredConversationalCount = ignoredConversational,
            cancelledByUserCount = cancelled,
            noMatchCount = noMatch,
            targetUnavailableOrDisabledCount = unavailableOrDisabled,
            matchRatePercent = matchRate,
            averageParseLatencyMs = avgLatency,
            topMatchedKeywords = topKeywords
        )
    }

    private fun loadFromDiskInternal(context: Context) {
        val file = File(context.filesDir, LOG_FILE_NAME)
        if (!file.exists()) return
        val loaded = runCatching {
            file.readLines()
                .asReversed()
                .asSequence()
                .mapNotNull { deserializeLine(it) }
                .take(MAX_RETAINED_LOGS)
                .toList()
        }.getOrDefault(emptyList())

        synchronized(memoryLock) {
            // Merge without dropping any entries queued before disk load finished
            val existingIds = memoryEntries.map { it.id }.toSet()
            loaded.forEach { diskEntry ->
                if (diskEntry.id !in existingIds && memoryEntries.size < MAX_RETAINED_LOGS) {
                    memoryEntries.addLast(diskEntry)
                }
            }
            val merged = memoryEntries.sortedByDescending { it.timestampMs }.take(MAX_RETAINED_LOGS)
            memoryEntries.clear()
            merged.forEach { memoryEntries.addLast(it) }
            _logEntries.value = memoryEntries.toList()
            _statsSnapshot.value = computeStats(_logEntries.value)
        }
    }

    private fun appendEntryToDiskInternal(context: Context, entry: KeywordDictionaryLogEntry) {
        runCatching {
            val file = File(context.filesDir, LOG_FILE_NAME)
            file.appendText(serializeLine(entry) + "\n")
            if (file.length() > 512L * 1024L) {
                val tailLines = file.readLines().takeLast(MAX_RETAINED_LOGS)
                file.writeText(tailLines.joinToString("\n") + if (tailLines.isNotEmpty()) "\n" else "")
            }
        }
    }

    internal fun serializeLine(entry: KeywordDictionaryLogEntry): String {
        return JSONObject().apply {
            put("id", entry.id)
            put("timestampMs", entry.timestampMs)
            put("spokenTranscript", entry.spokenTranscript)
            put("normalizedInput", entry.normalizedInput)
            put("wordCount", entry.wordCount)
            put("matchPositionTokenIndex", entry.matchPositionTokenIndex)
            put("outcome", entry.outcome.name)
            if (entry.matchedRuleId != null) put("matchedRuleId", entry.matchedRuleId)
            if (entry.matchedKeyword != null) put("matchedKeyword", entry.matchedKeyword)
            put("confidenceScore", entry.confidenceScore.toDouble())
            put("parseDurationMs", entry.parseDurationMs)
            put("resolvedTargetSummary", entry.resolvedTargetSummary)
            put("utteranceShapePassed", entry.utteranceShapePassed)
            put("confirmationCancelled", entry.confirmationCancelled)
            put("debugTrace", entry.debugTrace)
        }.toString()
    }

    internal fun deserializeLine(line: String): KeywordDictionaryLogEntry? {
        if (line.isBlank()) return null
        return runCatching {
            val obj = JSONObject(line)
            val outcomeName = obj.optString("outcome", KeywordEvaluationOutcome.NO_MATCH.name)
            val outcome = KeywordEvaluationOutcome.entries.firstOrNull { it.name == outcomeName }
                ?: KeywordEvaluationOutcome.NO_MATCH
            KeywordDictionaryLogEntry(
                id = obj.optString("id", UUID.randomUUID().toString()),
                timestampMs = obj.optLong("timestampMs", 0L),
                spokenTranscript = obj.optString("spokenTranscript", ""),
                normalizedInput = obj.optString("normalizedInput", ""),
                wordCount = obj.optInt("wordCount", 0),
                matchPositionTokenIndex = obj.optInt("matchPositionTokenIndex", -1),
                outcome = outcome,
                matchedRuleId = obj.optString("matchedRuleId", "").takeIf { it.isNotBlank() },
                matchedKeyword = obj.optString("matchedKeyword", "").takeIf { it.isNotBlank() },
                confidenceScore = obj.optDouble("confidenceScore", 0.0).toFloat(),
                parseDurationMs = obj.optDouble("parseDurationMs", 0.0),
                resolvedTargetSummary = obj.optString("resolvedTargetSummary", ""),
                utteranceShapePassed = obj.optBoolean("utteranceShapePassed", false),
                confirmationCancelled = obj.optBoolean("confirmationCancelled", false),
                debugTrace = obj.optString("debugTrace", "")
            )
        }.getOrNull()
    }
}
