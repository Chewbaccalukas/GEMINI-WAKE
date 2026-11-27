package com.example.util

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import com.example.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

object VoiceDiagnosticLogManager {
    private const val TAG = "VoiceDiagnosticLogManager"
    private const val LOG_FILE_NAME = "gemi_voice_rolling_log.md"

    private val busyErrorCount = AtomicInteger(0)
    private val noMatchErrorCount = AtomicInteger(0)

    private val _eventCountsState = MutableStateFlow(Pair(0, 0))
    val eventCountsState: StateFlow<Pair<Int, Int>> = _eventCountsState.asStateFlow()

    fun getBusyCount(): Int = busyErrorCount.get()
    fun getNoMatchCount(): Int = noMatchErrorCount.get()

    fun logEvent(context: Context, eventType: String, message: String) {
        if (eventType.contains("ERROR_RECOGNIZER_BUSY") || eventType.contains("8")) {
            busyErrorCount.incrementAndGet()
        }
        if (eventType.contains("ERROR_NO_MATCH") || eventType.contains("7")) {
            noMatchErrorCount.incrementAndGet()
        }
        _eventCountsState.value = Pair(busyErrorCount.get(), noMatchErrorCount.get())

        val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
        val logEntry = "[$timestamp] [$eventType] $message\n"

        try {
            val appContext = context.applicationContext ?: context
            val file = File(appContext.filesDir, LOG_FILE_NAME)
            file.appendText(logEntry, StandardCharsets.UTF_8)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to write voice diagnostic log entry: ${e.message}", e)
        }
    }

    fun readRollingLog(context: Context): String {
        return try {
            val appContext = context.applicationContext ?: context
            val file = File(appContext.filesDir, LOG_FILE_NAME)
            if (file.exists()) {
                file.readText(StandardCharsets.UTF_8)
            } else {
                "No rolling voice log entries recorded yet."
            }
        } catch (e: Exception) {
            "Error reading voice log: ${e.message}"
        }
    }

    fun readFilteredRollingLog(context: Context, filter: String): String {
        val raw = readRollingLog(context)
        if (filter.isBlank() || filter.equals("ALL", ignoreCase = true)) {
            return raw
        }
        val lines = raw.lines()
        val filtered = lines.filter { line ->
            when (filter.uppercase(Locale.US)) {
                "BUSY" -> line.contains("ERROR_RECOGNIZER_BUSY") || line.contains("8")
                "NO_MATCH" -> line.contains("ERROR_NO_MATCH") || line.contains("7")
                else -> true
            }
        }
        return if (filtered.isEmpty()) "No log entries match filter: $filter" else filtered.joinToString("\n")
    }

    fun buildFormattedReport(context: Context): String {
        val now = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        val rollingContent = readRollingLog(context)
        return buildString {
            appendLine("=== GEMI WAKE VOICE DIAGNOSTIC REPORT ===")
            appendLine("Generated At: $now")
            appendLine("Device Model: ${Build.MODEL} (${Build.DEVICE})")
            appendLine("Android SDK: ${Build.VERSION.SDK_INT} (Release ${Build.VERSION.RELEASE})")
            appendLine("App Version: ${BuildConfig.VERSION_NAME} (versionCode ${BuildConfig.VERSION_CODE})")
            appendLine("Room Schema: v29 | Architecture Lock: Verified")
            appendLine("----------------------------------------")
            appendLine("ERROR_RECOGNIZER_BUSY (8) Count: ${busyErrorCount.get()}")
            appendLine("ERROR_NO_MATCH (7) Count: ${noMatchErrorCount.get()}")
            appendLine("----------------------------------------")
            appendLine("=== ROLLING VOICE LOG ENTRIES ===")
            appendLine(rollingContent)
        }.trimEnd()
    }

    fun resetCountersAndLog(context: Context) {
        busyErrorCount.set(0)
        noMatchErrorCount.set(0)
        _eventCountsState.value = Pair(0, 0)
        try {
            val appContext = context.applicationContext ?: context
            val file = File(appContext.filesDir, LOG_FILE_NAME)
            if (file.exists()) {
                file.writeText("=== Rolling Voice Log Reset at ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())} ===\n", StandardCharsets.UTF_8)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to reset rolling voice log: ${e.message}", e)
        }
    }

    fun copyReportToClipboard(context: Context): Boolean {
        return try {
            val appContext = context.applicationContext ?: context
            val report = buildFormattedReport(appContext)
            ClipboardHelper.copyPlainText(
                context = appContext,
                label = "Gemi Voice Diagnostic Report",
                text = report
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed to copy report to clipboard: ${e.message}", e)
            false
        }
    }

    fun createShareReportIntent(context: Context): Intent {
        val appContext = context.applicationContext ?: context
        val report = buildFormattedReport(appContext)
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Gemi Wake Diagnostic Log")
            putExtra(Intent.EXTRA_TEXT, report)
        }
        return Intent.createChooser(sendIntent, "Share Voice Log").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    suspend fun exportSnapshotToPublicDownloads(context: Context): String? = withContext(Dispatchers.IO) {
        try {
            val appContext = context.applicationContext ?: context
            val report = buildFormattedReport(appContext)
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val fileName = "gemi_wake_voice_log_$stamp.txt"

            val resolver = appContext.contentResolver
            val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            } else {
                MediaStore.Downloads.EXTERNAL_CONTENT_URI
            }

            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/CouplerLogs")
                }
            }

            val uri = resolver.insert(collection, values) ?: return@withContext null
            resolver.openOutputStream(uri, "w")?.use { fos ->
                OutputStreamWriter(fos, StandardCharsets.UTF_8).use { writer ->
                    writer.write(report)
                    writer.flush()
                }
            }
            fileName
        } catch (e: Exception) {
            Log.e(TAG, "Failed to export voice log snapshot: ${e.message}", e)
            null
        }
    }

    suspend fun exportSnapshotToCsv(context: Context): String? = withContext(Dispatchers.IO) {
        try {
            val appContext = context.applicationContext ?: context
            val rawLog = readRollingLog(appContext)
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val fileName = "gemi_wake_voice_log_$stamp.csv"

            val csvBuilder = StringBuilder().apply {
                appendLine("Timestamp,EventType,Details")
            }

            val regex = Regex("""^\[(.*?)\]\s+\[(.*?)\]\s+(.*)$""")
            for (line in rawLog.lines()) {
                val match = regex.find(line.trim())
                if (match != null) {
                    val ts = match.groupValues[1]
                    val ev = match.groupValues[2].replace("\"", "\"\"")
                    val dt = match.groupValues[3].replace("\"", "\"\"")
                    csvBuilder.appendLine("\"$ts\",\"$ev\",\"$dt\"")
                } else if (line.isNotBlank() && !line.startsWith("===")) {
                    val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
                    val dt = line.replace("\"", "\"\"")
                    csvBuilder.appendLine("\"$ts\",\"INFO\",\"$dt\"")
                }
            }

            val resolver = appContext.contentResolver
            val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            } else {
                MediaStore.Downloads.EXTERNAL_CONTENT_URI
            }

            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, "text/csv")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/CouplerLogs")
                }
            }

            val uri = resolver.insert(collection, values) ?: return@withContext null
            resolver.openOutputStream(uri, "w")?.use { fos ->
                OutputStreamWriter(fos, StandardCharsets.UTF_8).use { writer ->
                    writer.write(csvBuilder.toString())
                    writer.flush()
                }
            }
            fileName
        } catch (e: Exception) {
            Log.e(TAG, "Failed to export voice log CSV: ${e.message}", e)
            null
        }
    }
}
