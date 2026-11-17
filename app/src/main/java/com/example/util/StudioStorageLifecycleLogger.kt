package com.example.util

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Snapshot summary of the local `studio_storage_lifecycle.log` file.
 */
data class StudioStorageLogSummary(
    val logText: String,
    val sizeBytes: Long,
    val eventCount: Int,
    val retainedDayCount: Int
)

/**
 * Dedicated helper to read, clear, copy, save via Storage Access Framework (`CreateDocument`),
 * and share as a `.txt` attachment via `FileProvider` (`EXTRA_STREAM` + temporary read URI grant).
 */
object StudioStorageLogHelper {

    const val EXPORT_CACHE_SUBDIR = "exports"
    const val DEFAULT_SHARE_FILE_NAME = "gemi_studio_storage_lifecycle.txt"

    fun readSummary(context: Context): StudioStorageLogSummary {
        val text = StudioStorageLifecycleLogger.readLogText(context)
        val sizeBytes = StudioStorageLifecycleLogger.getLogSizeBytes(context)
        val eventCount = StudioStorageLifecycleLogger.countEventsInText(text)
        val dayCount = StudioStorageLifecycleLogger.countRetainedDaysInText(text)
        return StudioStorageLogSummary(
            logText = text,
            sizeBytes = sizeBytes,
            eventCount = eventCount,
            retainedDayCount = dayCount
        )
    }

    fun readLog(context: Context): String = StudioStorageLifecycleLogger.readLogText(context)

    fun clearLog(context: Context): Boolean = StudioStorageLifecycleLogger.clearLog(context)

    fun copyToClipboard(
        context: Context,
        logTextOverride: String? = null
    ): String = StudioStorageLifecycleLogger.copyLogToClipboard(
        context = context,
        logTextOverride = logTextOverride
    )

    fun saveToSafUri(
        context: Context,
        destinationUri: Uri,
        logTextOverride: String? = null
    ): Boolean {
        val payload = (logTextOverride ?: StudioStorageLifecycleLogger.readLogText(context))
            .ifBlank { "No pruning or auto-upload lifecycle events recorded yet.\n" }
        return StudioStorageLifecycleLogger.writeTextToUri(context, destinationUri, payload)
    }

    /**
     * Writes a clean `.txt` snapshot into `cacheDir/exports/gemi_studio_storage_lifecycle.txt`
     * (mapped by `<cache-path name="shared_exports" path="exports/" />` in `res/xml/file_paths.xml`)
     * so external email/chat/file apps receive a `.txt` attachment with zero storage permissions.
     */
    fun prepareShareableTxtFile(
        context: Context,
        logTextOverride: String? = null
    ): File {
        val appContext = context.applicationContext ?: context
        val exportDir = File(appContext.cacheDir, EXPORT_CACHE_SUBDIR).apply {
            if (!exists()) mkdirs()
        }
        val txtFile = File(exportDir, DEFAULT_SHARE_FILE_NAME)
        val payload = (logTextOverride ?: StudioStorageLifecycleLogger.readLogText(appContext))
            .ifBlank { "No pruning or auto-upload lifecycle events recorded yet.\n" }
        txtFile.writeText(payload, StandardCharsets.UTF_8)
        return txtFile
    }

    fun getFileProviderUri(context: Context, file: File): Uri {
        val appContext = context.applicationContext ?: context
        val authority = "${appContext.packageName}.fileprovider"
        return try {
            FileProvider.getUriForFile(appContext, authority, file)
        } catch (_: IllegalArgumentException) {
            val expectedExportDir = File(appContext.cacheDir, EXPORT_CACHE_SUBDIR).canonicalFile
            val canonicalTarget = runCatching { file.canonicalFile }.getOrDefault(file.absoluteFile)
            if (canonicalTarget.parentFile == expectedExportDir) {
                Uri.Builder()
                    .scheme("content")
                    .authority(authority)
                    .appendPath("shared_exports")
                    .appendPath(file.name)
                    .build()
            } else {
                Uri.fromFile(file)
            }
        }
    }

    /**
     * Builds an Android Share Sheet chooser `Intent` attaching the `.txt` log file via
     * `FileProvider` (`Intent.EXTRA_STREAM` + `ClipData` + `FLAG_GRANT_READ_URI_PERMISSION`)
     * alongside plain-text fallback in `Intent.EXTRA_TEXT`.
     */
    fun createShareLogFileIntent(
        context: Context,
        subject: String = "Gemi Studio Storage Lifecycle Log",
        logTextOverride: String? = null
    ): Intent {
        val txtFile = prepareShareableTxtFile(context, logTextOverride)
        val bodyText = txtFile.readText(StandardCharsets.UTF_8)
        val contentUri = runCatching { getFileProviderUri(context, txtFile) }.getOrNull()

        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, subject)
            putExtra(Intent.EXTRA_TEXT, bodyText)
            if (contentUri != null) {
                putExtra(Intent.EXTRA_STREAM, contentUri)
                clipData = ClipData.newRawUri(subject, contentUri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
        return Intent.createChooser(sendIntent, subject).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (contentUri != null) {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
    }
}

/**
 * Bounded, thread-safe local plain-text logger (`files/logs/studio_storage_lifecycle.log`)
 * that records daily Studio 3-tier cache pruning passes and Google Drive background chunk
 * auto-upload statuses for on-device storage diagnostics.
 *
 * Stored inside `context.filesDir` (not `cacheDir`) so cache pruning never deletes diagnostic
 * history, retaining up to [MAX_RETENTION_DAYS] (30 days) of `=== YYYY-MM-DD ===` daily sections
 * and capped at [MAX_LOG_BYTES] (512 KB) via line-preserving rolling trim.
 */
object StudioStorageLifecycleLogger {

    const val LOG_SUBDIR_NAME = "logs"
    const val LOG_FILE_NAME = "studio_storage_lifecycle.log"
    const val MAX_LOG_BYTES: Long = 512L * 1024L
    const val MAX_RETENTION_DAYS: Int = 30
    private const val MILLIS_PER_DAY: Long = 24L * 60L * 60L * 1000L
    private val DAY_BANNER_REGEX = Regex("""^===\s*(\d{4}-\d{2}-\d{2})\s*===$""")

    private val fileLock = Any()

    fun getLogFile(context: Context): File {
        val appContext = context.applicationContext ?: context
        val logDir = File(appContext.filesDir, LOG_SUBDIR_NAME)
        if (!logDir.exists()) {
            logDir.mkdirs()
        }
        return File(logDir, LOG_FILE_NAME)
    }

    /**
     * Records a 3-tier cache pruning event with a daily date header (`=== YYYY-MM-DD ===`).
     */
    fun logPruningEvent(
        context: Context,
        report: StudioPruneReport,
        triggerSource: String = "AUTO",
        nowMs: Long = System.currentTimeMillis(),
        maxBytesOverride: Long = MAX_LOG_BYTES,
        maxRetentionDaysOverride: Int = MAX_RETENTION_DAYS
    ): Boolean {
        if (!AppSettingsManager.isStudioLifecycleLoggingEnabled(context)) return false
        val beforeMb = formatMb(report.initialUsedBytes)
        val afterMb = formatMb(report.finalUsedBytes)
        val reclaimedMb = formatMb(report.bytesReclaimed)
        val ts = formatTimestamp(nowMs)
        val line = "[$ts] [PRUNE] trigger=$triggerSource | usedBefore=${beforeMb}MB -> usedAfter=${afterMb}MB | " +
            "reclaimed=${reclaimedMb}MB | tier1Files=${report.tier1FilesDeleted} (rows=${report.tier1RowsRemoved}) | " +
            "tier2Mp4s=${report.tier2FilesDeleted} | lowWaterMark=${report.lowWaterMarkReached}"
        return appendLogLineInternal(
            context = context,
            line = line,
            nowMs = nowMs,
            maxBytes = maxBytesOverride,
            maxRetentionDays = maxRetentionDaysOverride
        )
    }

    /**
     * Records an automatic Google Drive chunk upload status (`SUCCESS`, `DEFERRED_AUTH`,
     * `FAILED`, or `MISSING_LOCAL_FILE`) with a daily date header (`=== YYYY-MM-DD ===`).
     */
    fun logAutoUploadStatus(
        context: Context,
        wifiOnly: Boolean,
        status: String,
        assetId: String,
        partIndex: Int = 0,
        isPartialFile: Boolean = false,
        boundDriveFolderId: String? = null,
        remoteDriveFileId: String? = null,
        detail: String = "",
        nowMs: Long = System.currentTimeMillis(),
        maxBytesOverride: Long = MAX_LOG_BYTES,
        maxRetentionDaysOverride: Int = MAX_RETENTION_DAYS
    ): Boolean {
        if (!AppSettingsManager.isStudioLifecycleLoggingEnabled(context)) return false
        val ts = formatTimestamp(nowMs)
        val networkLabel = if (wifiOnly) "WIFI_ONLY" else "ANY_CONNECTED"
        val partLabel = if (isPartialFile) {
            String.format(Locale.US, "PART_%03d", if (partIndex <= 0) 1 else partIndex)
        } else {
            "FULL"
        }
        val folderLabel = boundDriveFolderId?.takeIf { it.isNotBlank() } ?: "root"
        val driveIdLabel = remoteDriveFileId?.takeIf { it.isNotBlank() } ?: "none"
        val suffix = if (detail.isNotBlank()) " | detail=$detail" else ""
        val line = "[$ts] [AUTO_UPLOAD] mode=$networkLabel | status=$status | assetId=$assetId | " +
            "part=$partLabel | folder=$folderLabel | driveFileId=$driveIdLabel$suffix"
        return appendLogLineInternal(
            context = context,
            line = line,
            nowMs = nowMs,
            maxBytes = maxBytesOverride,
            maxRetentionDays = maxRetentionDaysOverride
        )
    }

    /**
     * Records a summary line at the end of a [StudioDriveOffloadWorker] batch execution.
     */
    fun logOffloadCycleSummary(
        context: Context,
        wifiOnly: Boolean,
        uploadedCount: Int,
        deferredAuthCount: Int,
        failedCount: Int,
        bytesReclaimed: Long,
        nowMs: Long = System.currentTimeMillis(),
        maxBytesOverride: Long = MAX_LOG_BYTES,
        maxRetentionDaysOverride: Int = MAX_RETENTION_DAYS
    ): Boolean {
        if (!AppSettingsManager.isStudioLifecycleLoggingEnabled(context)) return false
        val ts = formatTimestamp(nowMs)
        val networkLabel = if (wifiOnly) "WIFI_ONLY" else "ANY_CONNECTED"
        val reclaimedMb = formatMb(bytesReclaimed)
        val line = "[$ts] [AUTO_UPLOAD_CYCLE] mode=$networkLabel | uploaded=$uploadedCount | " +
            "deferredAuth=$deferredAuthCount | failed=$failedCount | pruned=${reclaimedMb}MB"
        return appendLogLineInternal(
            context = context,
            line = line,
            nowMs = nowMs,
            maxBytes = maxBytesOverride,
            maxRetentionDays = maxRetentionDaysOverride
        )
    }

    fun readLogText(context: Context): String {
        synchronized(fileLock) {
            val file = getLogFile(context)
            if (!file.exists() || !file.isFile) return ""
            return runCatching { file.readText(StandardCharsets.UTF_8) }.getOrDefault("")
        }
    }

    fun getLogSizeBytes(context: Context): Long {
        synchronized(fileLock) {
            val file = getLogFile(context)
            return if (file.exists() && file.isFile) file.length() else 0L
        }
    }

    fun getRecordedEventCount(context: Context): Int {
        return countEventsInText(readLogText(context))
    }

    fun getRetainedDayCount(context: Context): Int {
        return countRetainedDaysInText(readLogText(context))
    }

    internal fun countEventsInText(raw: String): Int {
        if (raw.isBlank()) return 0
        return raw.lineSequence().count { line ->
            val trimmed = line.trim()
            trimmed.isNotEmpty() && !trimmed.startsWith("===")
        }
    }

    internal fun countRetainedDaysInText(raw: String): Int {
        if (raw.isBlank()) return 0
        return raw.lineSequence()
            .mapNotNull { DAY_BANNER_REGEX.matchEntire(it.trim())?.groupValues?.getOrNull(1) }
            .distinct()
            .count()
    }

    fun clearLog(context: Context): Boolean {
        synchronized(fileLock) {
            val file = getLogFile(context)
            return runCatching {
                if (file.exists()) {
                    file.writeText("", StandardCharsets.UTF_8)
                }
                true
            }.getOrDefault(false)
        }
    }

    fun copyLogToClipboard(
        context: Context,
        logTextOverride: String? = null,
        clipLabel: String = "Studio Storage Lifecycle Log"
    ): String {
        val content = (logTextOverride ?: readLogText(context)).ifBlank {
            "No Studio storage pruning or auto-upload events recorded yet."
        }
        runCatching {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            clipboard?.setPrimaryClip(ClipData.newPlainText(clipLabel, content))
        }
        return content
    }

    fun writeTextToUri(context: Context, uri: Uri, content: String): Boolean {
        return runCatching {
            context.contentResolver.openOutputStream(uri)?.use { stream ->
                stream.write(content.toByteArray(StandardCharsets.UTF_8))
                stream.flush()
            } != null
        }.getOrDefault(false)
    }

    fun createShareTextIntent(subject: String, content: String): Intent {
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, subject)
            putExtra(Intent.EXTRA_TEXT, content)
        }
        return Intent.createChooser(sendIntent, subject).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    /**
     * Convenience delegate to [StudioStorageLogHelper.createShareLogFileIntent] for sharing
     * the lifecycle log as a `FileProvider` `.txt` attachment.
     */
    fun createShareLogFileIntent(
        context: Context,
        subject: String = "Gemi Studio Storage Lifecycle Log",
        logTextOverride: String? = null
    ): Intent {
        return StudioStorageLogHelper.createShareLogFileIntent(
            context = context,
            subject = subject,
            logTextOverride = logTextOverride
        )
    }

    private fun appendLogLineInternal(
        context: Context,
        line: String,
        nowMs: Long,
        maxBytes: Long,
        maxRetentionDays: Int
    ): Boolean {
        val safeMaxBytes = maxBytes.coerceAtLeast(512L)
        val safeRetentionDays = maxRetentionDays.coerceAtLeast(1)
        synchronized(fileLock) {
            return runCatching {
                val file = getLogFile(context)
                val existingText = if (file.exists() && file.isFile) {
                    file.readText(StandardCharsets.UTF_8)
                } else {
                    ""
                }
                val dayBanner = "=== ${formatDay(nowMs)} ==="
                val needsDayBanner = !existingText.lineSequence().any { it.trim() == dayBanner }

                val updatedBuilder = StringBuilder(existingText.length + line.length + 32)
                if (existingText.isNotEmpty()) {
                    updatedBuilder.append(existingText)
                    if (!existingText.endsWith('\n')) {
                        updatedBuilder.append('\n')
                    }
                }
                if (needsDayBanner) {
                    updatedBuilder.append(dayBanner).append('\n')
                }
                updatedBuilder.append(line).append('\n')

                val datePrunedText = enforceDailyRetentionCap(
                    text = updatedBuilder.toString(),
                    referenceEpochMs = nowMs,
                    maxRetentionDays = safeRetentionDays
                )
                val trimmedText = enforceRollingCap(datePrunedText, safeMaxBytes)
                file.parentFile?.mkdirs()
                file.writeText(trimmedText, StandardCharsets.UTF_8)
                true
            }.getOrDefault(false)
        }
    }

    /**
     * Retains only `=== YYYY-MM-DD ===` sections within the most recent [maxRetentionDays] window
     * relative to the newest date present (or [referenceEpochMs]), discarding expired daily blocks.
     */
    internal fun enforceDailyRetentionCap(
        text: String,
        referenceEpochMs: Long,
        maxRetentionDays: Int = MAX_RETENTION_DAYS
    ): String {
        if (text.isBlank()) return ""
        val lines = text.lines().filter { it.isNotEmpty() }
        if (lines.isEmpty()) return ""

        val parser = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
            isLenient = false
        }

        data class DaySection(val dateStr: String?, val epochMs: Long?, val sectionLines: MutableList<String>)

        val sections = mutableListOf<DaySection>()
        var currentSection: DaySection? = null

        for (rawLine in lines) {
            val match = DAY_BANNER_REGEX.matchEntire(rawLine.trim())
            if (match != null) {
                val dayStr = match.groupValues[1]
                val parsedMs = runCatching { parser.parse(dayStr)?.time }.getOrNull()
                val nextSection = DaySection(dayStr, parsedMs, mutableListOf(rawLine))
                sections.add(nextSection)
                currentSection = nextSection
            } else {
                if (currentSection == null) {
                    val preamble = DaySection(null, null, mutableListOf(rawLine))
                    sections.add(preamble)
                    currentSection = preamble
                } else {
                    currentSection.sectionLines.add(rawLine)
                }
            }
        }

        val referenceDayEpoch = runCatching {
            parser.parse(formatDay(referenceEpochMs))?.time
        }.getOrNull() ?: referenceEpochMs
        val maxObservedDayEpoch = sections.mapNotNull { it.epochMs }.maxOrNull() ?: referenceDayEpoch
        val anchorEpoch = maxOf(referenceDayEpoch, maxObservedDayEpoch)
        val cutoffEpochMs = anchorEpoch - ((maxRetentionDays.coerceAtLeast(1) - 1).toLong() * MILLIS_PER_DAY)

        val retainedLines = mutableListOf<String>()
        for (section in sections) {
            val dayEpoch = section.epochMs
            if (dayEpoch == null || dayEpoch >= cutoffEpochMs) {
                // Only keep a banner section if it has at least one event line
                val hasEvents = section.dateStr == null || section.sectionLines.size > 1
                if (hasEvents) {
                    retainedLines.addAll(section.sectionLines)
                }
            }
        }

        return if (retainedLines.isEmpty()) {
            ""
        } else {
            retainedLines.joinToString(separator = "\n", postfix = "\n")
        }
    }

    internal fun enforceRollingCap(text: String, maxBytes: Long): String {
        val rawBytes = text.toByteArray(StandardCharsets.UTF_8)
        if (rawBytes.size <= maxBytes) return text

        val lines = text.lines().filter { it.isNotEmpty() }
        if (lines.isEmpty()) return ""

        val keptFromNewest = ArrayDeque<String>()
        var accumulatedBytes = 0
        for (idx in lines.indices.reversed()) {
            val candidate = lines[idx]
            val lineBytes = candidate.toByteArray(StandardCharsets.UTF_8).size + 1 // + '\n'
            if (accumulatedBytes + lineBytes > maxBytes) {
                if (keptFromNewest.isEmpty()) {
                    val truncated = candidate.take((maxBytes.toInt() - 1).coerceAtLeast(1))
                    keptFromNewest.addFirst(truncated)
                }
                break
            }
            keptFromNewest.addFirst(candidate)
            accumulatedBytes += lineBytes
        }
        return keptFromNewest.joinToString(separator = "\n", postfix = "\n")
    }

    private fun formatDay(epochMs: Long): String {
        return SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(epochMs))
    }

    private fun formatTimestamp(epochMs: Long): String {
        return SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date(epochMs))
    }

    private fun formatMb(bytes: Long): String {
        return String.format(
            Locale.US,
            "%.2f",
            bytes.coerceAtLeast(0L).toDouble() / LocalStorageQuotaMonitor.BYTES_PER_MB.toDouble()
        )
    }
}
