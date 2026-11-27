package com.example.tracker

import android.content.Context
import java.io.File
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Maintains a bounded plain-text offline audit log inside `context.filesDir`
 * (`tracker_offline_audit.log`, capped at 256 KB / 300 entries) alongside Room
 * so variable tracking, historical audit trails, and AI trend queries operate 100% offline.
 */
object OfflineTrackerAuditLogger {

    const val AUDIT_LOG_FILE_NAME = "tracker_offline_audit.log"
    const val MAX_LOG_BYTES = 256 * 1024
    const val MAX_LINES = 300

    private val lock = Any()

    fun resolveAuditLogFile(context: Context): File {
        val dir = context.filesDir.apply { mkdirs() }
        return File(dir, AUDIT_LOG_FILE_NAME)
    }

    fun appendEvent(
        context: Context,
        eventType: String,
        subject: String,
        detail: String,
        timestampMs: Long = System.currentTimeMillis()
    ) {
        val cleanType = eventType.trim().uppercase(Locale.US).replace("|", "/")
        val cleanSubject = subject.trim().replace("\n", " ").replace("|", "/")
        val cleanDetail = detail.trim().replace("\n", " ").replace("|", "/")
        val isoTimestamp = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSZ", Locale.US)
            .format(Date(timestampMs))
        val line = "$isoTimestamp | $cleanType | $cleanSubject | $cleanDetail"

        synchronized(lock) {
            val file = resolveAuditLogFile(context)
            val existingLines = if (file.exists()) {
                runCatching { file.readLines(StandardCharsets.UTF_8) }.getOrDefault(emptyList())
            } else {
                emptyList()
            }
            val combined = (existingLines + line).takeLast(MAX_LINES).toMutableList()
            var joined = combined.joinToString("\n") + "\n"
            while (joined.toByteArray(StandardCharsets.UTF_8).size > MAX_LOG_BYTES && combined.size > 1) {
                combined.removeAt(0)
                joined = combined.joinToString("\n") + "\n"
            }
            runCatching {
                file.writeText(joined, StandardCharsets.UTF_8)
            }
        }
    }

    fun readRawLog(context: Context): String {
        synchronized(lock) {
            val file = resolveAuditLogFile(context)
            if (!file.exists()) return ""
            return runCatching { file.readText(StandardCharsets.UTF_8) }.getOrDefault("")
        }
    }

    fun readRecentLines(context: Context, limit: Int = 50): List<String> {
        synchronized(lock) {
            val file = resolveAuditLogFile(context)
            if (!file.exists()) return emptyList()
            return runCatching {
                file.readLines(StandardCharsets.UTF_8)
                    .filter { it.isNotBlank() }
                    .takeLast(limit.coerceAtLeast(1))
            }.getOrDefault(emptyList())
        }
    }

    fun clearLog(context: Context) {
        synchronized(lock) {
            runCatching { resolveAuditLogFile(context).delete() }
        }
    }

    /**
     * Generates a 100% offline deterministic trend & summary report across Room tracker
     * definitions, entries, active tasks, tracked subscriptions/coupons/UPCs, and the
     * bounded `filesDir` audit log so AI trend queries succeed even with zero connectivity.
     */
    fun buildOfflineTrendSummary(
        context: Context,
        query: String,
        definitions: List<TrackerDefinitionEntity>,
        entries: List<TrackerEntryEntity>,
        scheduledTasks: List<ScheduledTaskEntity>,
        assets: List<TrackedAssetRecordEntity>,
        nowMs: Long = System.currentTimeMillis()
    ): String {
        val normalizedQuery = query.trim().lowercase(Locale.US)
        val matchingDefs = if (normalizedQuery.isBlank()) {
            definitions
        } else {
            definitions.filter {
                it.name.lowercase(Locale.US).contains(normalizedQuery) ||
                    it.unit.lowercase(Locale.US).contains(normalizedQuery) ||
                    it.customWakeTrigger.lowercase(Locale.US).contains(normalizedQuery)
            }.ifEmpty { definitions }
        }

        val entriesByTracker = entries.groupBy { it.trackerId }
        val activeTasks = scheduledTasks.filter { !it.isCompleted }
        val expiringAssets = assets.filter { asset ->
            val ts = asset.renewalOrExpiryEpochMs ?: return@filter false
            ts >= nowMs - 86_400_000L
        }
        val auditLineCount = readRecentLines(context, limit = MAX_LINES).size

        return buildString {
            appendLine("=== Offline Programmable Tracker & Trend Summary ===")
            if (matchingDefs.isEmpty()) {
                appendLine("Tracked Variables: 0 configured")
            } else {
                matchingDefs.forEach { def ->
                    val rows = entriesByTracker[def.trackerId].orEmpty()
                    val numericValues = rows.mapNotNull { it.numericValue }
                    val sum = numericValues.sum()
                    val avg = if (numericValues.isNotEmpty()) sum / numericValues.size else 0.0
                    val latest = rows.maxByOrNull { it.recordedAt }
                    val goalStatus = def.targetGoal?.let { goal ->
                        if (goal > 0.0) {
                            val pct = ((sum / goal) * 100.0).toInt()
                            " | Goal: ${formatCompactDouble(sum)}/${formatCompactDouble(goal)} ${def.unit} ($pct%)"
                        } else ""
                    }.orEmpty()
                    val latestNumeric = latest?.numericValue
                    val latestDisplay = when {
                        latest == null -> "no entries"
                        latestNumeric != null -> "${formatCompactDouble(latestNumeric)} ${def.unit}".trim()
                        else -> latest.textValue
                    }
                    appendLine(
                        "• ${def.name} (${def.valueType.displayLabel}): ${rows.size} log(s), " +
                            "Total=${formatCompactDouble(sum)} ${def.unit}".trim() +
                            ", Avg=${formatCompactDouble(avg)}$goalStatus, Latest=$latestDisplay"
                    )
                }
            }
            appendLine("Active Scheduled Items: ${activeTasks.size} (${activeTasks.count { it.isCritical }} critical)")
            appendLine(
                "Tracked Assets: ${assets.size} total (" +
                    "${assets.count { it.assetType == TrackedAssetType.SUBSCRIPTION }} subscriptions, " +
                    "${assets.count { it.assetType == TrackedAssetType.COUPON }} coupons, " +
                    "${assets.count { it.assetType == TrackedAssetType.PRODUCT_UPC }} UPCs, " +
                    "${expiringAssets.size} upcoming renewals/expirations)"
            )
            append("Offline Audit Log Entries (${AUDIT_LOG_FILE_NAME}): $auditLineCount")
        }
    }

    internal fun formatCompactDouble(value: Double): String {
        return if (value % 1.0 == 0.0) {
            value.toLong().toString()
        } else {
            String.format(Locale.US, "%.2f", value)
        }
    }
}
