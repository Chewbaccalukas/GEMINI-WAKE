package com.example.nexus.engine

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import com.example.data.model.ChatMessage
import com.example.data.model.ChatSession
import com.example.media.MediaAttachmentManager
import com.example.util.ChatLogJsonExporter
import com.example.util.LocalPinnedTurnsStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Local-first single-chat `.zip` archive exporter.
 *
 * Bundles:
 * - `transcript.md`
 * - `transcript.json`
 * - `pinned_turns.json` (scoped to this chat from [LocalPinnedTurnsStore])
 * - `attachments_manifest.json`
 * - Optional `attachments/<filename>` binaries when [includeLocalAttachments] is `true`
 *
 * Persists exports atomically into `context.filesDir/exports/` for zero-network reliability,
 * and supports SAF `CreateDocument("application/zip")` + Android Share Sheet intents.
 */
object SingleChatZipExporter {

    private const val EXPORTS_DIR_NAME = "exports"
    private const val MAX_SINGLE_EMBEDDED_ATTACHMENT_BYTES = 10L * 1024L * 1024L
    private const val MAX_TOTAL_EMBEDDED_ATTACHMENTS_BYTES = 24L * 1024L * 1024L

    data class LocalChatAttachmentFile(
        val messageId: Long,
        val displayName: String,
        val mimeType: String,
        val localFile: File,
        val sizeBytes: Long,
        val zipEntryPath: String
    )

    data class SingleChatZipResult(
        val fileName: String,
        val zipBytes: ByteArray,
        val messageCount: Int,
        val pinnedCount: Int,
        val includedAttachmentFiles: List<LocalChatAttachmentFile>,
        val totalAttachmentReferences: Int
    )

    fun getExportsDir(context: Context): File {
        val appCtx = context.applicationContext ?: context
        return File(appCtx.filesDir, EXPORTS_DIR_NAME).apply {
            if (!exists()) mkdirs()
        }
    }

    fun listSavedLocalExports(context: Context): List<File> {
        val dir = getExportsDir(context)
        return dir.listFiles()
            ?.filter { it.isFile && !it.name.endsWith(".tmp") }
            ?.sortedByDescending { it.lastModified() }
            .orEmpty()
    }

    /**
     * Scans messages in the chat and returns all readable on-device local attachment files
     * (in `filesDir/offline_attachments/`, `file://` URIs, or app-private cache).
     */
    fun findLocalAttachmentsForChat(
        context: Context,
        messages: List<ChatMessage>
    ): List<LocalChatAttachmentFile> {
        val offlineDir = MediaAttachmentManager.getOfflineAttachmentsDir(context)
        val usedZipPaths = HashSet<String>()
        val results = mutableListOf<LocalChatAttachmentFile>()
        val seenDiskPaths = HashSet<String>()

        for (msg in messages.filter { !it.isDeleted }) {
            val candidateUriStr = msg.attachmentUri?.takeIf { it.isNotBlank() }
                ?: msg.imageUri?.takeIf { it.isNotBlank() }
                ?: continue
            val resolvedFile = resolveReadableLocalFile(context, candidateUriStr, msg.attachmentName, offlineDir)
                ?: continue
            val canonical = runCatching { resolvedFile.canonicalPath }.getOrDefault(resolvedFile.absolutePath)
            if (!seenDiskPaths.add(canonical)) continue

            val rawDisplayName = msg.attachmentName?.trim()?.takeIf { it.isNotBlank() }
                ?: resolvedFile.name
            val safeName = sanitizeZipFileComponent(rawDisplayName)
            val uniqueEntry = resolveUniqueAttachmentEntryPath(safeName, usedZipPaths)
            results.add(
                LocalChatAttachmentFile(
                    messageId = msg.id,
                    displayName = rawDisplayName,
                    mimeType = msg.attachmentMimeType ?: "application/octet-stream",
                    localFile = resolvedFile,
                    sizeBytes = resolvedFile.length().coerceAtLeast(0L),
                    zipEntryPath = uniqueEntry
                )
            )
        }
        return results
    }

    fun buildSuggestedZipFileName(
        chat: ChatSession?,
        timestampMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): String {
        val stamp = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).apply {
            this.timeZone = timeZone
        }.format(Date(timestampMs.coerceAtLeast(0L)))
        val titleSlug = (chat?.title?.trim().orEmpty().ifBlank { "Gemi_Chat" })
            .replace(Regex("[^A-Za-z0-9._-]+"), "_")
            .trim('_')
            .take(40)
            .ifBlank { "Gemi_Chat" }
        return "${stamp}_${titleSlug}_bundle.zip"
    }

    fun buildSingleChatZipArchive(
        context: Context,
        chat: ChatSession?,
        messages: List<ChatMessage>,
        includeLocalAttachments: Boolean = false,
        timestampMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): SingleChatZipResult {
        val appCtx = context.applicationContext ?: context
        val chatId = chat?.id ?: messages.firstOrNull { it.chatId > 0L }?.chatId ?: 0L
        val turns = ChatSessionTranscriptExporter.filterAndNormalizeMessages(messages, timeZone)
        val pinsForChat = LocalPinnedTurnsStore.getActivePinsForChat(appCtx, chatId)
        val pinnedIds = pinsForChat.mapTo(HashSet()) { it.id }
        val localAttachments = findLocalAttachmentsForChat(appCtx, messages)
        val attachmentByMsgId = localAttachments.associateBy { it.messageId }

        val embeddedAttachments = if (includeLocalAttachments) {
            val selected = mutableListOf<LocalChatAttachmentFile>()
            var totalEmbeddedBytes = 0L
            for (att in localAttachments) {
                if (att.sizeBytes <= MAX_SINGLE_EMBEDDED_ATTACHMENT_BYTES &&
                    totalEmbeddedBytes + att.sizeBytes <= MAX_TOTAL_EMBEDDED_ATTACHMENTS_BYTES
                ) {
                    selected.add(att)
                    totalEmbeddedBytes += att.sizeBytes
                }
            }
            selected
        } else {
            emptyList()
        }
        val embeddedByMsgId = embeddedAttachments.associateBy { it.messageId }

        val exportFormatter = SimpleDateFormat("yyyy-MM-dd HH:mm:ss z", Locale.US).apply {
            this.timeZone = timeZone
        }
        val exportedLabel = exportFormatter.format(Date(timestampMs.coerceAtLeast(0L)))
        val chatTitle = ChatSessionTranscriptExporter.resolveChatDisplayTitle(chat)

        // 1. transcript.md
        val markdownSb = StringBuilder().apply {
            appendLine("# $chatTitle")
            appendLine()
            appendLine("- **Exported:** $exportedLabel")
            appendLine("- **Messages:** ${turns.size}")
            appendLine("- **Pinned Turns:** ${pinsForChat.size}")
            if (!chat?.wakeWord.isNullOrBlank()) {
                appendLine("- **Wake Word:** `${chat?.wakeWord}`")
            }
            appendLine("- **Embedded Local Attachments:** ${if (includeLocalAttachments) "${embeddedAttachments.size} file(s)" else "Metadata only"}")
            appendLine()
            appendLine("---")
            appendLine()
            if (turns.isEmpty()) {
                appendLine("_No messages recorded in this chat session yet._")
            } else {
                for (turn in turns) {
                    val pinTag = if (turn.id in pinnedIds) " `[PINNED]`" else ""
                    appendLine("### ${turn.senderLabel}$pinTag — ${turn.formattedTimestamp}")
                    appendLine()
                    appendLine(turn.bodyText)
                    embeddedByMsgId[turn.id]?.let { att ->
                        appendLine()
                        appendLine("> Local file bundled: `${att.zipEntryPath}` (${ChatSessionTranscriptExporter.formatByteSizeLabel(att.sizeBytes)})")
                    }
                    appendLine()
                    appendLine("---")
                    appendLine()
                }
            }
        }

        // 2. transcript.json
        val transcriptJson = JSONObject().apply {
            put("format", "gemi_single_chat_bundle_v1")
            put("chatId", chatId)
            put("title", chatTitle)
            put("wakeWord", chat?.wakeWord ?: "")
            put("category", chat?.category ?: "General")
            put("exportedAtMs", timestampMs)
            put("exportedLabel", exportedLabel)
            put("messageCount", turns.size)
            put("pinnedCount", pinsForChat.size)
            put("includeLocalAttachments", includeLocalAttachments)
            val msgsArr = JSONArray()
            messages.filter { !it.isDeleted }
                .sortedWith(compareBy<ChatMessage> { it.timestamp }.thenBy { it.id })
                .forEach { msg ->
                    val attMatch = attachmentByMsgId[msg.id]
                    val embeddedMatch = embeddedByMsgId[msg.id]
                    msgsArr.put(
                        JSONObject().apply {
                            put("id", msg.id)
                            put("chatId", msg.chatId)
                            put("sender", msg.sender)
                            put("timestamp", msg.timestamp)
                            put("content", msg.sanitizedTextContent)
                            put("isPinned", msg.id in pinnedIds)
                            put("attachmentName", msg.attachmentName ?: attMatch?.displayName ?: "")
                            put("attachmentMimeType", msg.attachmentMimeType ?: attMatch?.mimeType ?: "")
                            put("attachmentUri", msg.attachmentUri ?: msg.imageUri ?: "")
                            put("embeddedZipPath", embeddedMatch?.zipEntryPath ?: "")
                        }
                    )
                }
            put("messages", msgsArr)
        }.toString(2)

        // 3. pinned_turns.json (active chat pins)
        val pinnedTurnsJson = LocalPinnedTurnsStore.exportPinnedTurnsJsonString(appCtx, chatId)

        // 4. attachments_manifest.json
        val allAttachmentRefs = messages.filter {
            !it.isDeleted && (!it.attachmentUri.isNullOrBlank() || !it.imageUri.isNullOrBlank() || !it.attachmentName.isNullOrBlank())
        }
        val manifestJson = JSONObject().apply {
            put("chatId", chatId)
            put("chatTitle", chatTitle)
            put("includeLocalAttachments", includeLocalAttachments)
            put("totalReferencedAttachments", allAttachmentRefs.size)
            put("embeddedFileCount", embeddedAttachments.size)
            val items = JSONArray()
            for (msg in allAttachmentRefs) {
                val localMatch = attachmentByMsgId[msg.id]
                val embeddedMatch = embeddedByMsgId[msg.id]
                items.put(
                    JSONObject().apply {
                        put("messageId", msg.id)
                        put("fileName", msg.attachmentName ?: localMatch?.displayName ?: "attachment")
                        put("mimeType", msg.attachmentMimeType ?: localMatch?.mimeType ?: "application/octet-stream")
                        put("sourceUri", msg.attachmentUri ?: msg.imageUri ?: "")
                        put("localFileAvailable", localMatch != null)
                        put("sizeBytes", localMatch?.sizeBytes ?: 0L)
                        put("embeddedInZip", embeddedMatch != null)
                        put("zipEntryPath", embeddedMatch?.zipEntryPath ?: "")
                    }
                )
            }
            put("attachments", items)
        }.toString(2)

        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            zos.putNextEntry(ZipEntry("transcript.md"))
            zos.write(markdownSb.toString().toByteArray(StandardCharsets.UTF_8))
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("transcript.json"))
            zos.write(transcriptJson.toByteArray(StandardCharsets.UTF_8))
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("pinned_turns.json"))
            zos.write(pinnedTurnsJson.toByteArray(StandardCharsets.UTF_8))
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("attachments_manifest.json"))
            zos.write(manifestJson.toByteArray(StandardCharsets.UTF_8))
            zos.closeEntry()

            for (att in embeddedAttachments) {
                runCatching {
                    val bytes = att.localFile.readBytes()
                    zos.putNextEntry(ZipEntry(att.zipEntryPath))
                    zos.write(bytes)
                    zos.closeEntry()
                }
            }
        }

        val zipFileName = buildSuggestedZipFileName(chat, timestampMs, timeZone)
        return SingleChatZipResult(
            fileName = zipFileName,
            zipBytes = baos.toByteArray(),
            messageCount = turns.size,
            pinnedCount = pinsForChat.size,
            includedAttachmentFiles = embeddedAttachments,
            totalAttachmentReferences = allAttachmentRefs.size
        )
    }

    /**
     * Atomically writes [zipBytes] to `context.filesDir/exports/[fileName]` via `.tmp` write + rename.
     */
    fun saveZipAtomicallyToLocalExports(
        context: Context,
        fileName: String,
        zipBytes: ByteArray
    ): File {
        val dir = getExportsDir(context)
        val safeName = sanitizeZipFileComponent(fileName).ifBlank { "chat_export.zip" }
        val target = File(dir, safeName)
        val tmp = File(dir, "$safeName.tmp")
        FileOutputStream(tmp, false).use { fos ->
            fos.write(zipBytes)
            fos.flush()
            runCatching { fos.fd.sync() }
        }
        try {
            Files.move(
                tmp.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE
            )
        } catch (_: AtomicMoveNotSupportedException) {
            if (!tmp.renameTo(target)) {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        }
        return target
    }

    fun createShareZipIntent(
        context: Context,
        zipFile: File,
        chatTitle: String?
    ): Intent {
        val resolvedTitle = chatTitle?.trim()?.takeIf { it.isNotBlank() } ?: "Gemi Chat"
        val contentUri = ChatLogJsonExporter.generateTemporarySharedFileUri(context, zipFile)
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = BulkChatZipExporter.ZIP_MIME_TYPE
            putExtra(Intent.EXTRA_STREAM, contentUri)
            putExtra(Intent.EXTRA_SUBJECT, "Gemi Chat ZIP Export — $resolvedTitle")
            putExtra(
                Intent.EXTRA_TEXT,
                "Attached single-chat ZIP archive for \"$resolvedTitle\" (${zipFile.name}) including transcript.md, transcript.json, pinned_turns.json, and attachments_manifest.json."
            )
            clipData = ClipData.newRawUri(zipFile.name, contentUri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            val resInfoList = context.packageManager.queryIntentActivities(
                sendIntent,
                PackageManager.MATCH_DEFAULT_ONLY
            )
            for (info in resInfoList) {
                val pkg = info.activityInfo?.packageName ?: continue
                context.grantUriPermission(pkg, contentUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        } catch (_: Throwable) {}

        return Intent.createChooser(sendIntent, "Share Chat ZIP Bundle").apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (context !is Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
    }

    private fun resolveReadableLocalFile(
        context: Context,
        uriString: String,
        attachmentName: String?,
        offlineDir: File
    ): File? {
        val directPath = File(uriString)
        if (directPath.exists() && directPath.isFile && directPath.canRead()) {
            return directPath
        }
        val parsed = runCatching { Uri.parse(uriString) }.getOrNull()
        if (parsed != null && "file".equals(parsed.scheme, ignoreCase = true)) {
            val p = parsed.path
            if (!p.isNullOrBlank()) {
                val f = File(p)
                if (f.exists() && f.isFile && f.canRead()) return f
            }
        }
        val candidateLeaf = parsed?.lastPathSegment?.substringAfterLast('/')
            ?: attachmentName?.trim()
        if (!candidateLeaf.isNullOrBlank()) {
            val inOffline = File(offlineDir, candidateLeaf)
            if (inOffline.exists() && inOffline.isFile && inOffline.canRead()) return inOffline
            val inCache = File(context.cacheDir, candidateLeaf)
            if (inCache.exists() && inCache.isFile && inCache.canRead()) return inCache
        }
        return null
    }

    private fun sanitizeZipFileComponent(raw: String): String {
        return raw.substringAfterLast('/')
            .substringAfterLast('\\')
            .replace(Regex("[^A-Za-z0-9._-]+"), "_")
            .trim('_')
            .ifBlank { "attachment.bin" }
    }

    private fun resolveUniqueAttachmentEntryPath(fileName: String, used: MutableSet<String>): String {
        val basePath = "attachments/$fileName"
        if (used.add(basePath)) return basePath
        val dot = fileName.lastIndexOf('.')
        val stem = if (dot > 0) fileName.substring(0, dot) else fileName
        val ext = if (dot > 0) fileName.substring(dot) else ""
        var i = 2
        while (true) {
            val candidate = "attachments/${stem}_$i$ext"
            if (used.add(candidate)) return candidate
            i++
        }
    }
}
