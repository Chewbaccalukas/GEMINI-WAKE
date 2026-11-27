package com.example.util

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.Instant

object LocalTranscriptLogger {
    private const val TAG = "LocalTranscriptLogger"
    private const val SUB_DIR = "CouplerLogs"
    private const val DEFAULT_FILENAME = "GemiWake_Running_Log.md"
    private val mutex = Mutex()

    private val _isWriting = MutableStateFlow(false)
    val isWriting: StateFlow<Boolean> = _isWriting.asStateFlow()

    // Track write timestamps for 12 five-minute buckets over the last hour
    private val writeTimestamps = mutableListOf<Long>()
    private var autoRepairedIssueCount = 0
    private val integrityRunTimestamps = mutableListOf<Long>()

    data class LogIntegrityResult(
        val isValid: Boolean,
        val turnCount: Int,
        val byteSize: Long,
        val message: String,
        val lastWriteFlushedCleanly: Boolean,
        val hasUnclosedBlocks: Boolean = false,
        val hasMalformedHeaders: Boolean = false
    )

    enum class DepthPreset(val label: String, val maxTurns: Int) {
        TURNS_50("50 Turns", 50),
        TURNS_150("150 Turns", 150),
        TURNS_500("500 Turns", 500),
        FULL("Full File / Unlimited", -1)
    }

    private var externalUri: Uri? = null
    private var lastFlushSuccessful: Boolean = true

    fun getAutoRepairedCount(): Int = autoRepairedIssueCount

    private fun recordIntegrityCheckRun() {
        val now = System.currentTimeMillis()
        synchronized(integrityRunTimestamps) {
            integrityRunTimestamps.add(now)
            val fourWeeksAgo = now - 28L * 24 * 3600 * 1000L
            integrityRunTimestamps.removeAll { it < fourWeeksAgo }
        }
    }

    fun getWeeklyIntegrityBuckets(): List<Int> {
        val now = System.currentTimeMillis()
        val buckets = IntArray(4)
        synchronized(integrityRunTimestamps) {
            val oneWeekMs = 7L * 24 * 3600 * 1000L
            for (ts in integrityRunTimestamps) {
                val ageMs = now - ts
                if (ageMs >= 0 && ageMs < 4L * oneWeekMs) {
                    val weekIndex = (ageMs / oneWeekMs).toInt().coerceIn(0, 3)
                    val normalizedIndex = 3 - weekIndex
                    buckets[normalizedIndex.coerceIn(0, 3)]++
                }
            }
        }
        return buckets.toList()
    }

    data class ArchivePreviewInfo(
        val fileNames: List<String>,
        val fileCount: Int,
        val totalSizeBytes: Long,
        val sampleLogTail: String
    )

    suspend fun getArchivePreviewInfo(context: Context): ArchivePreviewInfo = withContext(Dispatchers.IO) {
        mutex.withLock {
            val fileNames = mutableListOf<String>()
            var fileCount = 0
            var totalSizeBytes = 0L
            val sampleLogTail = loadTranscriptTail(context, DepthPreset.TURNS_50)

            try {
                val resolver = context.contentResolver
                val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                } else {
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI
                }
                val projection = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE)
                val selection = "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?"
                val selectionArgs = arrayOf("%Download/$SUB_DIR%")

                resolver.query(collection, projection, selection, selectionArgs, null)?.use { cursor ->
                    val nameCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                    val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
                    while (cursor.moveToNext()) {
                        val name = cursor.getString(nameCol)
                        val size = cursor.getLong(sizeCol)
                        if (name != null && !name.endsWith(".zip")) {
                            fileNames.add(name)
                            fileCount++
                            totalSizeBytes += if (size > 0) size else 0L
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to query archive preview files: ${e.message}")
            }
            ArchivePreviewInfo(fileNames, fileCount, totalSizeBytes, sampleLogTail)
        }
    }

    data class PruneResult(
        val deletedCount: Int,
        val bytesReclaimed: Long
    )

    suspend fun pruneOrphanedBackups(context: Context, retentionDays: Int = 30): PruneResult = withContext(Dispatchers.IO) {
        mutex.withLock {
            var prunedCount = 0
            var bytesReclaimed = 0L
            try {
                val resolver = context.contentResolver
                val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                } else {
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI
                }
                val projection = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.DATE_ADDED, MediaStore.MediaColumns.SIZE)
                val selection = "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ? AND ${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?"
                val selectionArgs = arrayOf("%Download/$SUB_DIR%", "%.bak.md")

                val retentionMs = retentionDays.toLong() * 24 * 3600 * 1000L
                val cutoffTime = System.currentTimeMillis() - retentionMs

                resolver.query(collection, projection, selection, selectionArgs, null)?.use { cursor ->
                    val idCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                    val nameCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                    val addedCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED)
                    val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)

                    while (cursor.moveToNext()) {
                        val id = cursor.getLong(idCol)
                        val name = cursor.getString(nameCol)
                        val dateAddedSec = cursor.getLong(addedCol)
                        val fileSize = cursor.getLong(sizeCol)
                        val dateAddedMs = if (dateAddedSec > 0) dateAddedSec * 1000L else {
                            parseTimestampFromBakName(name) ?: 0L
                        }

                        if (dateAddedMs > 0 && dateAddedMs < cutoffTime) {
                            val fileUri = android.content.ContentUris.withAppendedId(collection, id)
                            try {
                                val deleted = resolver.delete(fileUri, null, null)
                                if (deleted > 0) {
                                    prunedCount++
                                    bytesReclaimed += if (fileSize > 0) fileSize else 1024L
                                    Log.i(TAG, "Pruned orphaned backup file: $name (age exceeds $retentionDays days)")
                                }
                            } catch (e: Exception) {
                                Log.w(TAG, "Failed to delete backup file $name: ${e.message}")
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error pruning orphaned backups: ${e.message}", e)
            }
            PruneResult(prunedCount, bytesReclaimed)
        }
    }

    private fun parseTimestampFromBakName(name: String?): Long? {
        if (name == null) return null
        return try {
            val parts = name.removeSuffix(".bak.md").split("_")
            parts.lastOrNull()?.toLongOrNull()
        } catch (e: Exception) {
            null
        }
    }

    fun setExternalUri(context: Context, uri: Uri?) {
        externalUri = uri
        if (uri != null) {
            try {
                val takeFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                context.contentResolver.takePersistableUriPermission(uri, takeFlags)
                Log.i(TAG, "Persistable URI permission granted for: $uri")
            } catch (e: Exception) {
                Log.w(TAG, "Failed to take persistable URI permission: ${e.message}")
            }
        }
    }

    private fun recordWriteTimestamp() {
        val now = System.currentTimeMillis()
        synchronized(writeTimestamps) {
            writeTimestamps.add(now)
            // Prune timestamps older than 1 hour (3600,000 ms)
            val oneHourAgo = now - 3600000L
            writeTimestamps.removeAll { it < oneHourAgo }
        }
    }

    fun getHourlyWriteBuckets(): List<Int> {
        val now = System.currentTimeMillis()
        val buckets = IntArray(12) // 12 buckets of 5 minutes each = 60 minutes
        synchronized(writeTimestamps) {
            val oneHourAgo = now - 3600000L
            for (ts in writeTimestamps) {
                if (ts >= oneHourAgo) {
                    val ageMs = now - ts
                    val bucketIndex = (ageMs / (5 * 60 * 1000L)).toInt().coerceIn(0, 11)
                    // Bucket 0 is most recent (0-5 mins ago), Bucket 11 is 55-60 mins ago
                    val normalizedIndex = 11 - bucketIndex
                    buckets[normalizedIndex.coerceIn(0, 11)]++
                }
            }
        }
        return buckets.toList()
    }

    suspend fun appendLogEntry(context: Context, sender: String, content: String): Boolean = withContext(Dispatchers.IO) {
        _isWriting.value = true
        try {
            mutex.withLock {
                val timestamp = Instant.now().toString()
                val entry = "\n## [$timestamp] $sender\n$content\n\n---\n"
                try {
                    val uri = getOrCreateTargetUri(context)
                    if (uri != null) {
                        context.contentResolver.openOutputStream(uri, "wa")?.use { fos ->
                            OutputStreamWriter(fos, StandardCharsets.UTF_8).use { writer ->
                                writer.write(entry)
                                writer.flush()
                            }
                        } ?: run {
                            lastFlushSuccessful = false
                            return@withContext false
                        }
                        lastFlushSuccessful = true
                        recordWriteTimestamp()
                        return@withContext true
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Error appending to transcript log: ${e.message}", e)
                    lastFlushSuccessful = false
                }
                false
            }
        } finally {
            _isWriting.value = false
        }
    }

    suspend fun verifyLogIntegrity(context: Context): LogIntegrityResult = withContext(Dispatchers.IO) {
        mutex.withLock {
            recordIntegrityCheckRun()
            try {
                val uri = getOrCreateTargetUri(context)
                if (uri == null) {
                    return@withContext LogIntegrityResult(false, 0, 0L, "No active log file found or created.", false)
                }
                var byteSize = 0L
                val contentBuilder = StringBuilder()
                context.contentResolver.openInputStream(uri)?.use { fis ->
                    BufferedReader(InputStreamReader(fis, StandardCharsets.UTF_8)).use { reader ->
                        var line = reader.readLine()
                        while (line != null) {
                            contentBuilder.append(line).append("\n")
                            byteSize += (line.length + 1).toLong()
                            line = reader.readLine()
                        }
                    }
                }
                val fullText = contentBuilder.toString()
                if (byteSize <= 0 && fullText.isBlank()) {
                    return@withContext LogIntegrityResult(false, 0, byteSize, "Log file is empty.", lastFlushSuccessful, hasUnclosedBlocks = false, hasMalformedHeaders = true)
                }

                val hasValidHeaders = fullText.contains("## [") || fullText.contains("=== [PROJECT COUPLER:") || fullText.contains("# Gemi Wake up")
                val hasMalformedHeaders = !hasValidHeaders

                // Check for unclosed project coupler framing blocks: count start vs end tags
                val startFramingCount = fullText.split("=== [PROJECT COUPLER:").size - 1
                val endFramingCount = fullText.split("=== END PROJECT COUPLER").size - 1
                val hasUnclosedBlocks = startFramingCount > endFramingCount

                val turnCount = fullText.split("## [").size.coerceAtLeast(1) - 1 + if (fullText.contains("# Gemi Wake up")) 1 else 0

                val isValid = hasValidHeaders && !hasUnclosedBlocks && byteSize > 0 && lastFlushSuccessful
                val message = if (isValid) {
                    "Log integrity valid: $turnCount turns detected ($byteSize bytes)."
                } else if (hasUnclosedBlocks) {
                    "Log integrity check failed: Unclosed project coupler framing block detected."
                } else if (hasMalformedHeaders) {
                    "Log integrity check failed: Malformed or missing Markdown headers."
                } else {
                    "Log integrity check failed: structural markers missing or corrupt."
                }
                LogIntegrityResult(
                    isValid = isValid,
                    turnCount = turnCount.coerceAtLeast(1),
                    byteSize = byteSize,
                    message = message,
                    lastWriteFlushedCleanly = lastFlushSuccessful,
                    hasUnclosedBlocks = hasUnclosedBlocks,
                    hasMalformedHeaders = hasMalformedHeaders
                )
            } catch (e: Exception) {
                Log.e(TAG, "Error verifying log integrity: ${e.message}", e)
                LogIntegrityResult(false, 0, 0L, "Integrity error: ${e.message}", false, hasUnclosedBlocks = false, hasMalformedHeaders = true)
            }
        }
    }

    suspend fun repairLogStructure(context: Context): LogIntegrityResult = withContext(Dispatchers.IO) {
        mutex.withLock {
            autoRepairedIssueCount++
            try {
                val uri = getOrCreateTargetUri(context)
                if (uri == null) {
                    return@withContext LogIntegrityResult(false, 0, 0L, "No log file to repair.", false)
                }

                // 1. Read existing content
                val contentBuilder = StringBuilder()
                context.contentResolver.openInputStream(uri)?.use { fis ->
                    BufferedReader(InputStreamReader(fis, StandardCharsets.UTF_8)).use { reader ->
                        var line = reader.readLine()
                        while (line != null) {
                            contentBuilder.append(line).append("\n")
                            line = reader.readLine()
                        }
                    }
                }
                val originalText = contentBuilder.toString()

                // 2. Create timestamped backup file (.bak.md)
                try {
                    val backupName = "GemiWake_Running_Log_${System.currentTimeMillis()}.bak.md"
                    val resolver = context.contentResolver
                    val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                    } else {
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI
                    }
                    val values = ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, backupName)
                        put(MediaStore.MediaColumns.MIME_TYPE, "text/markdown")
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/$SUB_DIR")
                        }
                    }
                    resolver.insert(collection, values)?.let { bakUri ->
                        resolver.openOutputStream(bakUri, "w")?.use { fos ->
                            OutputStreamWriter(fos, StandardCharsets.UTF_8).use { writer ->
                                writer.write(originalText)
                                writer.flush()
                            }
                        }
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to create backup during repair: ${e.message}")
                }

                // 3. Heal structure
                var healedText = originalText
                if (!healedText.contains("# Gemi Wake up")) {
                    healedText = "# Gemi Wake up - Running Log (Repaired)\nInitialized at ${Instant.now()}\n\n---\n\n$healedText"
                }

                val startCount = healedText.split("=== [PROJECT COUPLER:").size - 1
                val endCount = healedText.split("=== END PROJECT COUPLER").size - 1
                if (startCount > endCount) {
                    // Append missing end framing blocks
                    val missing = startCount - endCount
                    repeat(missing) {
                        healedText += "\n=== END PROJECT COUPLER ===\n"
                    }
                }

                // 4. Write healed content back
                context.contentResolver.openOutputStream(uri, "w")?.use { fos ->
                    OutputStreamWriter(fos, StandardCharsets.UTF_8).use { writer ->
                        writer.write(healedText)
                        writer.flush()
                    }
                }
                lastFlushSuccessful = true
                Log.i(TAG, "Log structure successfully repaired.")
            } catch (e: Exception) {
                Log.e(TAG, "Error repairing log structure: ${e.message}", e)
            }
        }
        verifyLogIntegrity(context)
    }

    suspend fun exportFullArchiveZip(context: Context): Uri? = withContext(Dispatchers.IO) {
        mutex.withLock {
            try {
                val resolver = context.contentResolver
                val zipName = "GemiWake_Coupler_Archive_${System.currentTimeMillis()}.zip"
                val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                } else {
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI
                }
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, zipName)
                    put(MediaStore.MediaColumns.MIME_TYPE, "application/zip")
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/$SUB_DIR")
                    }
                }

                val zipUri = resolver.insert(collection, values) ?: return@withContext null

                val includedFiles = mutableListOf<String>()
                var totalBytesZipped = 0L
                var totalTurnCountEst = 0

                resolver.openOutputStream(zipUri, "w")?.use { fos ->
                    ZipOutputStream(fos).use { zos ->
                        // Gather running log and any backup files from Downloads/CouplerLogs
                        val projection = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE)
                        val selection = "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?"
                        val selectionArgs = arrayOf("%Download/$SUB_DIR%")

                        resolver.query(collection, projection, selection, selectionArgs, null)?.use { cursor ->
                            val idCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                            val nameCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                            val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
                            while (cursor.moveToNext()) {
                                val id = cursor.getLong(idCol)
                                val name = cursor.getString(nameCol)
                                val size = cursor.getLong(sizeCol)
                                if (name != null && !name.endsWith(".zip") && name != "Summary.md") {
                                    includedFiles.add(name)
                                    if (size > 0) totalBytesZipped += size
                                    val fileUri = android.content.ContentUris.withAppendedId(collection, id)
                                    try {
                                        resolver.openInputStream(fileUri)?.use { fis ->
                                            zos.putNextEntry(ZipEntry(name))
                                            val bytes = fis.readBytes()
                                            zos.write(bytes)
                                            zos.closeEntry()
                                            val text = String(bytes, StandardCharsets.UTF_8)
                                            totalTurnCountEst += text.split("## [").size.coerceAtLeast(1) - 1
                                        }
                                    } catch (e: Exception) {
                                        Log.w(TAG, "Failed to zip file $name: ${e.message}")
                                    }
                                }
                            }
                        }

                        // Generate and bundle Summary.md inside the archive
                        val summaryMd = buildString {
                            appendLine("# Gemi Wake up - Coupler Archive Summary")
                            appendLine("Exported Timestamp: ${Instant.now()}")
                            appendLine("Included Files Count: ${includedFiles.size}")
                            appendLine("Files List: ${includedFiles.joinToString(", ")}")
                            appendLine("Total Turn Count: $totalTurnCountEst")
                            appendLine("Total Auto-Repaired Issues: $autoRepairedIssueCount")
                            appendLine("Total Integrity Checks Performed: ${integrityRunTimestamps.size}")
                            appendLine("Total Uncompressed Size: $totalBytesZipped bytes")
                            appendLine("")
                            appendLine("---")
                        }
                        zos.putNextEntry(ZipEntry("Summary.md"))
                        zos.write(summaryMd.toByteArray(StandardCharsets.UTF_8))
                        zos.closeEntry()
                    }
                }
                Log.i(TAG, "Full archive successfully exported to $zipUri with Summary.md")
                zipUri
            } catch (e: Exception) {
                Log.e(TAG, "Failed to export full archive ZIP: ${e.message}", e)
                null
            }
        }
    }

    suspend fun loadTranscriptTail(context: Context, preset: DepthPreset): String = withContext(Dispatchers.IO) {
        mutex.withLock {
            try {
                val uri = getOrCreateTargetUri(context) ?: return@withContext "No active log file."
                val lines = mutableListOf<String>()
                context.contentResolver.openInputStream(uri)?.use { fis ->
                    BufferedReader(InputStreamReader(fis, StandardCharsets.UTF_8)).use { reader ->
                        var line = reader.readLine()
                        while (line != null) {
                            lines.add(line)
                            line = reader.readLine()
                        }
                    }
                }

                if (preset.maxTurns <= 0 || lines.size <= preset.maxTurns * 4) {
                    return@withContext lines.joinToString("\n")
                }

                val turnChunks = lines.joinToString("\n").split("\n## [")
                if (turnChunks.size <= preset.maxTurns) {
                    return@withContext lines.joinToString("\n")
                }

                val tailChunks = turnChunks.takeLast(preset.maxTurns)
                return@withContext "## [" + tailChunks.joinToString("\n## [")
            } catch (e: Exception) {
                Log.e(TAG, "Error reading transcript tail: ${e.message}", e)
                return@withContext "Error loading log: ${e.message}"
            }
        }
    }

    suspend fun importExternalTranscript(context: Context, uri: Uri): Int = withContext(Dispatchers.IO) {
        mutex.withLock {
            try {
                var importedCount = 0
                context.contentResolver.openInputStream(uri)?.use { fis ->
                    BufferedReader(InputStreamReader(fis, StandardCharsets.UTF_8)).use { reader ->
                        var text = reader.readText()
                        if (text.isNotBlank()) {
                            appendLogEntry(context, "Importer", "Imported external transcript from $uri\n$text")
                            importedCount = text.split("## [").size.coerceAtLeast(1)
                        }
                    }
                }
                importedCount
            } catch (e: Exception) {
                Log.e(TAG, "Failed to import external transcript: ${e.message}", e)
                0
            }
        }
    }

    private fun getOrCreateTargetUri(context: Context): Uri? {
        if (externalUri != null) {
            return externalUri
        }

        val resolver: ContentResolver = context.contentResolver
        val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        } else {
            MediaStore.Downloads.EXTERNAL_CONTENT_URI
        }

        val projection = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME)
        val selection = "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ? AND ${MediaStore.MediaColumns.DISPLAY_NAME} = ?"
        val selectionArgs = arrayOf("%Download/$SUB_DIR%", DEFAULT_FILENAME)

        resolver.query(collection, projection, selection, selectionArgs, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val id = cursor.getLong(idColumn)
                return android.content.ContentUris.withAppendedId(collection, id)
            }
        }

        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, DEFAULT_FILENAME)
            put(MediaStore.MediaColumns.MIME_TYPE, "text/markdown")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/$SUB_DIR")
            }
        }

        return resolver.insert(collection, values)?.also { uri ->
            try {
                resolver.openOutputStream(uri, "w")?.use { fos ->
                    OutputStreamWriter(fos, StandardCharsets.UTF_8).use { writer ->
                        writer.write("# Gemi Wake up - Running Log\nInitialized at ${Instant.now()}\n\n---\n")
                        writer.flush()
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error initializing running log file: ${e.message}", e)
            }
        }
    }
}
