package com.example.nexus.engine

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Templated naming conventions available for batch-renaming files in Recent Exports.
 */
enum class BatchRenameConvention(
    val displayLabel: String,
    val description: String
) {
    DATE_PREFIX(
        displayLabel = "Date Prefix",
        description = "Prepend YYYY-MM-DD_ to each selected filename"
    ),
    CUSTOM_SUFFIX(
        displayLabel = "Custom Suffix",
        description = "Append a custom label before the file extension"
    ),
    TIMESTAMP_PREFIX(
        displayLabel = "Timestamp",
        description = "Apply YYYY-MM-DD_HH-mm-ss_ prefix to selected files"
    ),
    CUSTOM_PATTERN(
        displayLabel = "Pattern",
        description = "Compose names with {date}, {time}, {title}, {index}, {suffix}"
    )
}

data class BatchRenamePreviewItem(
    val entryId: String,
    val oldFileName: String,
    val newFileName: String
) {
    val isUnchanged: Boolean get() = oldFileName == newFileName
}

data class BatchRenameApplyResult(
    val updatedEntries: List<ChatSessionTranscriptExporter.RecentChatExportEntry>,
    val renamedCount: Int
)

/**
 * Deterministic, collision-safe batch renaming utility for [ChatSessionTranscriptExporter.RecentChatExportEntry]
 * files stored in the Nexus Recent Exports vault.
 */
object RecentExportsBatchRenamer {

    private val leadingDatePrefixRegex = Regex("""^\d{4}-\d{2}-\d{2}_""")
    private val leadingTimestampPrefixRegex = Regex("""^\d{4}-\d{2}-\d{2}_\d{2}-\d{2}-\d{2}_""")

    fun buildPreviewList(
        targetEntries: List<ChatSessionTranscriptExporter.RecentChatExportEntry>,
        allRecentEntries: List<ChatSessionTranscriptExporter.RecentChatExportEntry> = targetEntries,
        convention: BatchRenameConvention,
        customPrefix: String = "",
        customSuffix: String = "",
        customPattern: String = "{date}_{title}{suffix}",
        referenceTimestampMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): List<BatchRenamePreviewItem> {
        if (targetEntries.isEmpty()) return emptyList()

        val dateFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { this.timeZone = timeZone }
        val timeFmt = SimpleDateFormat("HH-mm-ss", Locale.US).apply { this.timeZone = timeZone }
        val targetIdSet = targetEntries.map { it.id }.toSet()

        // Reserve filenames of unselected recent entries so renames never collide.
        val usedLowerNames = allRecentEntries
            .filter { it.id !in targetIdSet }
            .map { it.fileName.lowercase(Locale.US) }
            .toMutableSet()

        val cleanCustomPrefix = sanitizeFileSegment(customPrefix)
        val cleanCustomSuffix = sanitizeFileSegment(customSuffix)

        return targetEntries.mapIndexed { index, entry ->
            val dotIdx = entry.fileName.lastIndexOf('.')
            val rawBase = if (dotIdx > 0) entry.fileName.substring(0, dotIdx) else entry.fileName
            val ext = if (dotIdx > 0) entry.fileName.substring(dotIdx).lowercase(Locale.US) else ".${entry.format.extension}"

            val entryTs = entry.exportedAtMs.takeIf { it > 0L } ?: referenceTimestampMs
            val dateToken = dateFmt.format(Date(entryTs))
            val timeToken = timeFmt.format(Date(entryTs))
            val strippedBase = rawBase
                .replace(leadingTimestampPrefixRegex, "")
                .replace(leadingDatePrefixRegex, "")
                .ifBlank { sanitizeFileSegment(entry.chatTitle).ifBlank { "Gemi_Export" } }
            val titleSlug = sanitizeFileSegment(entry.chatTitle)
                .ifBlank { strippedBase }
                .take(40)

            val candidateBaseRaw = when (convention) {
                BatchRenameConvention.DATE_PREFIX -> {
                    val baseWithoutOldDate = rawBase.replace(leadingTimestampPrefixRegex, "")
                        .replace(leadingDatePrefixRegex, "")
                        .ifBlank { strippedBase }
                    val parts = listOfNotNull(
                        dateToken,
                        cleanCustomPrefix.takeIf { it.isNotBlank() },
                        baseWithoutOldDate,
                        cleanCustomSuffix.takeIf { it.isNotBlank() }
                    )
                    parts.joinToString("_")
                }
                BatchRenameConvention.TIMESTAMP_PREFIX -> {
                    val baseWithoutOldTs = rawBase.replace(leadingTimestampPrefixRegex, "")
                        .replace(leadingDatePrefixRegex, "")
                        .ifBlank { strippedBase }
                    val parts = listOfNotNull(
                        "${dateToken}_${timeToken}",
                        cleanCustomPrefix.takeIf { it.isNotBlank() },
                        baseWithoutOldTs,
                        cleanCustomSuffix.takeIf { it.isNotBlank() }
                    )
                    parts.joinToString("_")
                }
                BatchRenameConvention.CUSTOM_SUFFIX -> {
                    val effectiveSuffix = cleanCustomSuffix.ifBlank { "Archived" }
                    val prefixPart = if (cleanCustomPrefix.isNotBlank()) "${cleanCustomPrefix}_" else ""
                    "$prefixPart${rawBase}_$effectiveSuffix"
                }
                BatchRenameConvention.CUSTOM_PATTERN -> {
                    val template = customPattern.trim().ifBlank { "{date}_{title}{suffix}" }
                    val suffixWithSep = if (cleanCustomSuffix.isNotBlank()) "_$cleanCustomSuffix" else ""
                    val prefixWithSep = if (cleanCustomPrefix.isNotBlank()) "${cleanCustomPrefix}_" else ""
                    template
                        .replace("{prefix}", cleanCustomPrefix)
                        .replace("{date}", dateToken)
                        .replace("{time}", timeToken)
                        .replace("{title}", titleSlug)
                        .replace("{name}", strippedBase)
                        .replace("{index}", String.format(Locale.US, "%02d", index + 1))
                        .replace("{suffix}", suffixWithSep)
                        .let { rendered ->
                            if (cleanCustomPrefix.isNotBlank() && !template.contains("{prefix}")) {
                                "$prefixWithSep$rendered"
                            } else {
                                rendered
                            }
                        }
                }
            }

            val cleanBase = sanitizeFileSegment(candidateBaseRaw)
                .ifBlank { "${dateToken}_Gemi_Export_${index + 1}" }
                .take(96)
            val uniqueFileName = deduplicateFileName("$cleanBase$ext", usedLowerNames)
            BatchRenamePreviewItem(
                entryId = entry.id,
                oldFileName = entry.fileName,
                newFileName = uniqueFileName
            )
        }
    }

    fun applyBatchRename(
        context: Context,
        allRecentEntries: List<ChatSessionTranscriptExporter.RecentChatExportEntry>,
        previews: List<BatchRenamePreviewItem>
    ): BatchRenameApplyResult {
        if (allRecentEntries.isEmpty() || previews.isEmpty()) {
            return BatchRenameApplyResult(updatedEntries = allRecentEntries, renamedCount = 0)
        }
        val previewById = previews.associateBy { it.entryId }
        var renamedCount = 0

        val updatedList = allRecentEntries.map { entry ->
            val target = previewById[entry.id]
            if (target == null || target.newFileName.isBlank() || target.newFileName == entry.fileName) {
                entry
            } else {
                val srcFile = File(entry.filePath)
                if (!srcFile.exists() || !srcFile.isFile) {
                    entry
                } else {
                    val parentDir = srcFile.parentFile ?: File(context.filesDir, "recent_chat_exports").apply {
                        if (!exists()) mkdirs()
                    }
                    val destFile = resolveAvailableDiskTarget(parentDir, target.newFileName, srcFile)
                    val moved = runCatching {
                        if (srcFile.absolutePath == destFile.absolutePath) {
                            true
                        } else if (srcFile.renameTo(destFile)) {
                            true
                        } else {
                            srcFile.copyTo(destFile, overwrite = true)
                            srcFile.delete()
                            destFile.exists()
                        }
                    }.getOrDefault(false)

                    if (moved) {
                        renamedCount += 1
                        entry.copy(
                            fileName = destFile.name,
                            filePath = destFile.absolutePath,
                            byteSize = destFile.length().takeIf { it > 0L } ?: entry.byteSize
                        )
                    } else {
                        entry
                    }
                }
            }
        }

        ChatSessionTranscriptExporter.persistUpdatedRecentExports(context, updatedList)
        return BatchRenameApplyResult(
            updatedEntries = updatedList,
            renamedCount = renamedCount
        )
    }

    private fun resolveAvailableDiskTarget(parentDir: File, desiredName: String, sourceFile: File): File {
        val direct = File(parentDir, desiredName)
        if (!direct.exists() || direct.absolutePath == sourceFile.absolutePath) {
            return direct
        }
        val dotIdx = desiredName.lastIndexOf('.')
        val base = if (dotIdx > 0) desiredName.substring(0, dotIdx) else desiredName
        val ext = if (dotIdx > 0) desiredName.substring(dotIdx) else ""
        var counter = 2
        while (counter < 1000) {
            val candidate = File(parentDir, "${base}_$counter$ext")
            if (!candidate.exists() || candidate.absolutePath == sourceFile.absolutePath) {
                return candidate
            }
            counter++
        }
        return File(parentDir, "${System.nanoTime()}_$desiredName")
    }

    private fun deduplicateFileName(
        candidateFileName: String,
        usedLowerNames: MutableSet<String>
    ): String {
        if (usedLowerNames.add(candidateFileName.lowercase(Locale.US))) {
            return candidateFileName
        }
        val dotIdx = candidateFileName.lastIndexOf('.')
        val base = if (dotIdx > 0) candidateFileName.substring(0, dotIdx) else candidateFileName
        val ext = if (dotIdx > 0) candidateFileName.substring(dotIdx) else ""
        var counter = 2
        while (counter < 1000) {
            val numbered = "${base}_$counter$ext"
            if (usedLowerNames.add(numbered.lowercase(Locale.US))) {
                return numbered
            }
            counter++
        }
        return "${System.nanoTime()}_$candidateFileName"
    }

    internal fun sanitizeFileSegment(raw: String): String {
        return raw.trim()
            .replace(Regex("""[/\\:*?"<>|]+"""), "_")
            .replace(Regex("""\s+"""), "_")
            .replace(Regex("""[^A-Za-z0-9._-]"""), "_")
            .replace(Regex("""_+"""), "_")
            .trim('_', '.')
    }
}
