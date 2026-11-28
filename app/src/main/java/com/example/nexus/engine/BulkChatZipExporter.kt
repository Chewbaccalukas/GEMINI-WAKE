package com.example.nexus.engine

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import com.example.util.ChatLogJsonExporter
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Packages multiple selected [ChatSessionTranscriptExporter.RecentChatExportEntry] conversations
 * into a single standard `.zip` archive with an `EXPORT_MANIFEST.txt` summary and builds Android
 * Share / SAF delivery helpers.
 */
object BulkChatZipExporter {

    private const val EXPORT_SUBDIR = "exports"
    const val ZIP_MIME_TYPE = "application/zip"

    data class BulkZipBuildResult(
        val zipFileName: String,
        val zipBytes: ByteArray,
        val includedCount: Int,
        val includedEntryNames: List<String>,
        val manifestText: String
    )

    fun buildBulkZipArchive(
        entries: List<ChatSessionTranscriptExporter.RecentChatExportEntry>,
        timestampMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault(),
        onProgress: ((Float, String) -> Unit)? = null
    ): BulkZipBuildResult {
        val availableEntries = entries.mapNotNull { entry ->
            val bytes = ChatSessionTranscriptExporter.readRecentExportBytes(entry) ?: return@mapNotNull null
            entry to bytes
        }
        val zipFileName = IntelligentExportFileNamer.buildBulkZipFileName(
            selectedCount = availableEntries.size.coerceAtLeast(entries.size.coerceAtLeast(1)),
            timestampMs = timestampMs,
            timeZone = timeZone
        )
        if (availableEntries.isEmpty()) {
            return BulkZipBuildResult(
                zipFileName = zipFileName,
                zipBytes = ByteArray(0),
                includedCount = 0,
                includedEntryNames = emptyList(),
                manifestText = ""
            )
        }

        val usedNames = HashSet<String>()
        val includedNames = mutableListOf<String>()
        val dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss z", Locale.US).apply {
            this.timeZone = timeZone
        }
        val manifest = StringBuilder().apply {
            appendLine("Gemi Nexus Workspace — Bulk Chat Export Archive")
            appendLine("Generated: ${dateFormat.format(Date(timestampMs.coerceAtLeast(0L)))}")
            appendLine("Included Conversations: ${availableEntries.size}")
            appendLine("------------------------------------------------------------")
        }

        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            val total = availableEntries.size
            availableEntries.forEachIndexed { index, (entry, payloadBytes) ->
                val progress = 0.15f + (0.75f * ((index + 1).toFloat() / total.toFloat()))
                onProgress?.invoke(progress.coerceIn(0.15f, 0.90f), "Archiving ${index + 1} of $total: ${entry.fileName}…")
                val entryName = resolveUniqueZipEntryName(entry.fileName, usedNames)
                includedNames.add(entryName)
                zos.putNextEntry(ZipEntry(entryName))
                zos.write(payloadBytes)
                zos.closeEntry()

                val sizeLabel = ChatSessionTranscriptExporter.formatByteSizeLabel(payloadBytes.size.toLong())
                val exportedLabel = dateFormat.format(Date(entry.exportedAtMs.coerceAtLeast(0L)))
                manifest.appendLine(
                    "${index + 1}. $entryName | Chat: ${entry.chatTitle} | Format: ${entry.format.shortLabel} | " +
                        "${entry.messageCount} msgs | $sizeLabel | Exported: $exportedLabel"
                )
            }

            onProgress?.invoke(0.95f, "Writing archive manifest…")
            val manifestString = manifest.toString()
            zos.putNextEntry(ZipEntry("EXPORT_MANIFEST.txt"))
            zos.write(manifestString.toByteArray(StandardCharsets.UTF_8))
            zos.closeEntry()
        }

        val finalManifest = manifest.toString()
        onProgress?.invoke(1.0f, "ZIP archive ready (${availableEntries.size} files)")
        return BulkZipBuildResult(
            zipFileName = zipFileName,
            zipBytes = baos.toByteArray(),
            includedCount = availableEntries.size,
            includedEntryNames = includedNames,
            manifestText = finalManifest
        )
    }

    fun writeTempBulkZipFile(
        context: Context,
        zipFileName: String,
        zipBytes: ByteArray,
        outputDir: File = File(context.cacheDir, EXPORT_SUBDIR),
        nowMs: Long = System.currentTimeMillis()
    ): File {
        if (!outputDir.exists()) {
            outputDir.mkdirs()
        }
        ChatLogJsonExporter.pruneExpiredTempExportFiles(outputDir, nowMs = nowMs)
        val outFile = File(outputDir, zipFileName)
        outFile.writeBytes(zipBytes)
        return outFile
    }

    fun createShareBulkZipIntent(
        context: Context,
        zipFile: File,
        includedCount: Int
    ): Intent {
        val contentUri = ChatLogJsonExporter.generateTemporarySharedFileUri(context, zipFile)
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = ZIP_MIME_TYPE
            putExtra(Intent.EXTRA_STREAM, contentUri)
            putExtra(Intent.EXTRA_SUBJECT, "Gemi Bulk Chat Export ($includedCount conversations)")
            putExtra(
                Intent.EXTRA_TEXT,
                "Attached ZIP archive containing $includedCount exported Gemi chat conversations (${zipFile.name})."
            )
            clipData = ClipData.newRawUri(zipFile.name, contentUri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

        try {
            val resInfoList = context.packageManager.queryIntentActivities(
                sendIntent,
                PackageManager.MATCH_DEFAULT_ONLY
            )
            for (resolveInfo in resInfoList) {
                val packageName = resolveInfo.activityInfo?.packageName ?: continue
                context.grantUriPermission(
                    packageName,
                    contentUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
        } catch (_: Throwable) {
        }

        return Intent.createChooser(sendIntent, "Share Bulk Chat Export (.zip)").apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (context !is Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
    }

    private fun resolveUniqueZipEntryName(rawName: String, used: MutableSet<String>): String {
        val clean = rawName.substringAfterLast('/').substringAfterLast('\\').ifBlank { "chat_export.txt" }
        if (used.add(clean)) return clean
        val dotIdx = clean.lastIndexOf('.')
        val base = if (dotIdx > 0) clean.substring(0, dotIdx) else clean
        val ext = if (dotIdx > 0) clean.substring(dotIdx) else ""
        var counter = 2
        while (true) {
            val candidate = "${base}_$counter$ext"
            if (used.add(candidate)) return candidate
            counter++
        }
    }
}
