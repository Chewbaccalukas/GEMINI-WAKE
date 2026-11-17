package com.example.studio.conflict

import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/**
 * Immutable snapshot describing a collision between an existing workspace/studio file
 * and an incoming file save, import, or conversion payload.
 */
data class FileConflictState(
    val existingFileName: String,
    val existingByteSize: Long,
    val existingLastModifiedMs: Long,
    val incomingFileName: String,
    val incomingByteSize: Long,
    val isTextDocument: Boolean = false,
    val existingTextPreview: String = "",
    val incomingTextContent: String = ""
)

/**
 * User-selected resolution outcome from [DuplicateFileConflictDialog].
 */
sealed class ConflictResolutionAction {
    data object Cancel : ConflictResolutionAction()
    data object Overwrite : ConflictResolutionAction()
    data class RenameAutomatically(val generatedFileName: String) : ConflictResolutionAction()
    data class RenameManually(val customFileName: String) : ConflictResolutionAction()
    data object OpenAiCombineEditor : ConflictResolutionAction()
}

/**
 * Validation state for manual rename entry in [DuplicateFileConflictDialog].
 */
sealed class ManualRenameValidationResult {
    data class Valid(val sanitizedFileName: String) : ManualRenameValidationResult()
    data object BlankName : ManualRenameValidationResult()
    data class CollidesWithExisting(val collidingName: String) : ManualRenameValidationResult()
}

/**
 * Deterministic filename auto-renamer and conflict helper utilities for Phase 1.6.
 *
 * Uses case-insensitive filename collision matching (matching Room `LOWER(name)` and Android
 * storage semantics) and splits base name / extension on the last `.` so extensions are preserved:
 * - `"notes.md"` -> `"notes_(1).md"`, `"notes_(2).md"`
 * - `"archive.backup.json"` -> `"archive.backup_(1).json"`
 * - `"README"` -> `"README_(1)"`
 * - `".env"` -> `".env_(1)"`
 */
object ConflictAutoRenamer {

    private val TRAILING_COUNTER_REGEX = Regex("""^(.*)_\((\d+)\)$""")

    private val SUPPORTED_TEXT_EXTENSIONS = setOf(
        "txt",
        "md",
        "markdown",
        "csv",
        "json",
        "xml",
        "yaml",
        "yml",
        "html",
        "htm",
        "log",
        "kt",
        "kts",
        "java",
        "py",
        "js",
        "ts",
        "tsx",
        "sql",
        "ini",
        "cfg",
        "properties",
        "docx"
    )

    /**
     * Generates the next available `"base_(1).ext"`, `"base_(2).ext"` filename that does not
     * collide (case-insensitively) with any entry in [existingNames].
     */
    fun nextAvailableName(
        originalName: String,
        existingNames: Collection<String>
    ): String {
        val sanitized = originalName.trim().ifBlank { "untitled" }
        val (rawBase, extWithDot) = splitBaseAndExtension(sanitized)

        val strippedCounterMatch = TRAILING_COUNTER_REGEX.matchEntire(rawBase)
        val canonicalBase = strippedCounterMatch
            ?.groupValues
            ?.getOrNull(1)
            ?.takeIf { it.isNotBlank() }
            ?: rawBase

        val normalizedExisting = existingNames
            .asSequence()
            .map { it.trim().lowercase(Locale.ROOT) }
            .filter { it.isNotEmpty() }
            .toSet()

        var index = 1
        while (true) {
            val candidate = "${canonicalBase}_($index)$extWithDot"
            if (candidate.lowercase(Locale.ROOT) !in normalizedExisting) {
                return candidate
            }
            index++
        }
    }

    /**
     * Splits [fileName] on its last `.` into `(baseName, extensionWithLeadingDot)`.
     * Leading-dot hidden files without a second dot (e.g., `".env"`) keep `".env"` as base
     * and `""` as extension.
     */
    fun splitBaseAndExtension(fileName: String): Pair<String, String> {
        val trimmed = fileName.trim()
        val lastDotIndex = trimmed.lastIndexOf('.')
        return if (lastDotIndex > 0 && lastDotIndex < trimmed.length - 1) {
            val base = trimmed.substring(0, lastDotIndex)
            val ext = trimmed.substring(lastDotIndex)
            base to ext
        } else {
            trimmed to ""
        }
    }

    /**
     * Validates a user-entered manual filename for non-blankness and case-insensitive uniqueness
     * against [existingNames].
     */
    fun validateManualName(
        customName: String,
        existingNames: Collection<String>
    ): ManualRenameValidationResult {
        val trimmed = customName.trim()
        if (trimmed.isEmpty()) {
            return ManualRenameValidationResult.BlankName
        }
        val candidateLower = trimmed.lowercase(Locale.ROOT)
        val match = existingNames.firstOrNull { existing ->
            existing.trim().lowercase(Locale.ROOT) == candidateLower
        }
        return if (match != null) {
            ManualRenameValidationResult.CollidesWithExisting(match.trim())
        } else {
            ManualRenameValidationResult.Valid(trimmed)
        }
    }

    /**
     * Determines whether a file is eligible for side-by-side text preview and AI Studio smart merge.
     */
    fun isSupportedTextDocument(fileName: String, mimeType: String? = null): Boolean {
        val normalizedMime = mimeType?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (
            normalizedMime.startsWith("text/") ||
            normalizedMime == "application/json" ||
            normalizedMime == "application/xml" ||
            normalizedMime.contains("wordprocessingml.document")
        ) {
            return true
        }
        val (_, extWithDot) = splitBaseAndExtension(fileName)
        val ext = extWithDot.removePrefix(".").lowercase(Locale.ROOT)
        return ext in SUPPORTED_TEXT_EXTENSIONS
    }

    /**
     * Builds the initial structured combined draft pre-filled into [DocumentConflictCombineSheet]
     * before AI synthesis runs, and serves as a clean deterministic fallback when offline.
     */
    fun buildStructuredCombinedDraft(
        existingText: String,
        incomingText: String,
        existingLabel: String = "Existing Version",
        incomingLabel: String = "Incoming Version"
    ): String {
        val cleanExisting = existingText.trim()
        val cleanIncoming = incomingText.trim()
        return when {
            cleanExisting.isEmpty() && cleanIncoming.isEmpty() -> ""
            cleanExisting.isEmpty() -> cleanIncoming
            cleanIncoming.isEmpty() -> cleanExisting
            cleanExisting == cleanIncoming -> cleanExisting
            else -> buildString {
                appendLine("## $existingLabel")
                appendLine(cleanExisting)
                appendLine()
                appendLine("---")
                appendLine()
                appendLine("## $incomingLabel")
                append(cleanIncoming)
            }
        }
    }

    /**
     * Deterministic smart-merge synthesis used as an offline fallback if cloud AI is unreachable:
     * deduplicates identical paragraphs/lines while preserving unique sections from both drafts in order.
     */
    fun buildOfflineSmartMergeFallback(existingText: String, incomingText: String): String {
        val cleanExisting = existingText.trim()
        val cleanIncoming = incomingText.trim()
        if (cleanExisting.isEmpty()) return cleanIncoming
        if (cleanIncoming.isEmpty()) return cleanExisting
        if (cleanExisting == cleanIncoming) return cleanExisting

        val existingBlocks = cleanExisting
            .split(Regex("""\n\s*\n"""))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        val incomingBlocks = cleanIncoming
            .split(Regex("""\n\s*\n"""))
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        val seenNormalized = LinkedHashSet<String>()
        val mergedBlocks = ArrayList<String>(existingBlocks.size + incomingBlocks.size)

        for (block in existingBlocks + incomingBlocks) {
            val key = block.replace(Regex("""\s+"""), " ").lowercase(Locale.ROOT)
            if (seenNormalized.add(key)) {
                mergedBlocks.add(block)
            }
        }
        return mergedBlocks.joinToString("\n\n")
    }

    /**
     * Formats exact byte counts alongside human-readable KB/MB units for conflict comparison cards.
     */
    fun formatByteSize(bytes: Long): String {
        val clamped = bytes.coerceAtLeast(0L)
        val exactFormatted = NumberFormat.getIntegerInstance(Locale.US).format(clamped)
        return when {
            clamped < 1_024L -> "$exactFormatted B"
            clamped < 1_024L * 1_024L -> {
                val kb = clamped / 1_024.0
                String.format(Locale.US, "%s B (%.1f KB)", exactFormatted, kb)
            }
            else -> {
                val mb = clamped / (1_024.0 * 1_024.0)
                String.format(Locale.US, "%s B (%.2f MB)", exactFormatted, mb)
            }
        }
    }

    /**
     * Formats absolute byte difference for delta badges.
     */
    fun formatByteDeltaAbs(existingBytes: Long, incomingBytes: Long): String {
        val diff = abs(incomingBytes - existingBytes)
        return formatByteSize(diff)
    }

    /**
     * Formats epoch milliseconds for compact metadata display.
     */
    fun formatLastModified(epochMs: Long): String {
        if (epochMs <= 0L) return "Unknown"
        val formatter = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
        return formatter.format(Date(epochMs))
    }
}
