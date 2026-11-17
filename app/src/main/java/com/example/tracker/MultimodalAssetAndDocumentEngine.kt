package com.example.tracker

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import com.example.ai.ApiKeyManager
import com.example.ai.GeminiService
import com.example.studio.conflict.ConflictAutoRenamer
import com.example.studio.conflict.ConflictResolutionAction
import com.example.studio.conflict.FileConflictState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

enum class TrackerDocumentFormat(
    val extension: String,
    val mimeType: String,
    val displayLabel: String
) {
    CSV("csv", "text/csv", "CSV (.csv)"),
    JSON("json", "application/json", "JSON (.json)"),
    TXT("txt", "text/plain", "Plain Text (.txt)"),
    MD("md", "text/markdown", "Markdown (.md)");

    companion object {
        fun fromFileNameOrMime(fileName: String?, mimeType: String? = null): TrackerDocumentFormat {
            val cleanName = fileName?.trim()?.lowercase(Locale.US).orEmpty()
            val cleanMime = mimeType?.trim()?.lowercase(Locale.US).orEmpty()
            return when {
                cleanName.endsWith(".csv") || cleanMime.contains("csv") -> CSV
                cleanName.endsWith(".json") || cleanMime.contains("json") -> JSON
                cleanName.endsWith(".md") || cleanName.endsWith(".markdown") || cleanMime.contains("markdown") -> MD
                else -> TXT
            }
        }
    }
}

data class TrackerSnapshotBundle(
    val definitions: List<TrackerDefinitionEntity> = emptyList(),
    val entries: List<TrackerEntryEntity> = emptyList(),
    val scheduledTasks: List<ScheduledTaskEntity> = emptyList(),
    val trackedAssets: List<TrackedAssetRecordEntity> = emptyList()
)

data class MultimodalInspectionResult(
    val extractedAssets: List<TrackedAssetRecordEntity>,
    val suggestedSchedules: List<ScheduledTaskEntity>,
    val usedOnlineGeminiVision: Boolean,
    val summary: String
)

sealed class WorkspaceSaveResult {
    data class Saved(val file: File, val shareUri: Uri?) : WorkspaceSaveResult()
    data class ConflictDetected(
        val conflictState: FileConflictState,
        val existingFileNames: List<String>,
        val pendingContent: String
    ) : WorkspaceSaveResult()
}

/**
 * Hybrid Multimodal Image/UPC/Coupon/Subscription Inspector & Document Import/Export Engine.
 *
 * - Uses zero-permission Android Photo Picker / SAF URIs (`Uri`) and `FileProvider`.
 * - Runs deterministic offline UPC-A / EAN-13, coupon discount/expiry, subscription renewal,
 *   service detection, and date/time scheduling extraction immediately.
 * - Enriches with Gemini multimodal vision (`GeminiService.streamChatResponse`) when online and
 *   an API key is configured, falling back gracefully when offline.
 * - Supports full `.csv`, `.json`, `.txt`, and `.md` import & export with collision detection
 *   surfacing [FileConflictState] for [com.example.studio.conflict.DuplicateFileConflictDialog].
 */
object MultimodalAssetAndDocumentEngine {

    const val WORKSPACE_DOCS_DIR = "tracker_documents"
    const val EXPORT_CACHE_SUBPATH = "exports/tracker_exports"

    private val UPC_LABELLED_REGEX = Regex(
        """(?i)\b(?:upc|ean|barcode|gtin|sku)[\s:#-]*([0-9]{8,14})\b"""
    )
    private val RAW_BARCODE_REGEX = Regex("""\b([0-9]{12,13})\b""")
    private val COUPON_DISCOUNT_REGEX = Regex(
        """(?i)(\d{1,2}%\s*off|\$\d+(?:\.\d{1,2})?\s*off|bogo|buy\s+one\s+get\s+one|promo\s*code[:\s]+[A-Z0-9_-]{3,16})"""
    )
    private val PRICE_AMOUNT_REGEX = Regex("""\$\d+(?:\.\d{2})?(?:\s*/\s*(?:mo|month|yr|year))?""", RegexOption.IGNORE_CASE)
    private val ISO_DATE_TIME_REGEX = Regex("""\b(20\d{2})-(0[1-9]|1[0-2])-(0[1-9]|[12]\d|3[01])(?:\s+(?:at\s+)?([01]?\d|2[0-3]):([0-5]\d))?\b""")
    private val US_DATE_REGEX = Regex("""\b(0?[1-9]|1[0-2])/(0?[1-9]|[12]\d|3[01])/(20\d{2})\b""")

    fun resolveWorkspaceDocsDir(context: Context): File {
        return File(context.filesDir, WORKSPACE_DOCS_DIR).apply { mkdirs() }
    }

    fun resolveExportCacheDir(context: Context): File {
        return File(context.cacheDir, EXPORT_CACHE_SUBPATH).apply { mkdirs() }
    }

    fun listExistingWorkspaceFileNames(context: Context): List<String> {
        val dir = resolveWorkspaceDocsDir(context)
        return dir.listFiles()
            ?.filter { it.isFile }
            ?.map { it.name }
            ?.sorted()
            .orEmpty()
    }

    /**
     * Validates standard 12-digit UPC-A or 13-digit EAN-13 Modulo-10 check digits.
     */
    fun isValidUpcOrEanChecksum(digits: String): Boolean {
        val clean = digits.trim()
        if (clean.length != 12 && clean.length != 13) return false
        if (!clean.all { it.isDigit() }) return false
        return if (clean.length == 12) {
            var oddSum = 0
            var evenSum = 0
            for (i in 0 until 11) {
                val d = clean[i] - '0'
                if (i % 2 == 0) oddSum += d else evenSum += d
            }
            val expectedCheck = (10 - ((oddSum * 3 + evenSum) % 10)) % 10
            expectedCheck == (clean[11] - '0')
        } else {
            var sum = 0
            for (i in 0 until 12) {
                val d = clean[i] - '0'
                sum += if (i % 2 == 0) d else d * 3
            }
            val expectedCheck = (10 - (sum % 10)) % 10
            expectedCheck == (clean[12] - '0')
        }
    }

    /**
     * Hybrid Multimodal Inspection Pipeline:
     * 1. Parses text/caption/metadata deterministically offline for UPCs, coupons, subscriptions,
     *    services, and scheduled dates/times.
     * 2. When [allowOnlineVision] is true and [attachmentBytes] (e.g., photo from Android Photo Picker)
     *    plus an active Gemini key are present, runs online multimodal extraction and merges results.
     */
    suspend fun inspectAttachmentOrText(
        context: Context,
        rawText: String = "",
        attachmentBytes: ByteArray? = null,
        attachmentMimeType: String? = null,
        sourceLabel: String = "Attachment",
        allowOnlineVision: Boolean = true,
        geminiService: GeminiService? = null,
        nowMs: Long = System.currentTimeMillis()
    ): MultimodalInspectionResult = withContext(Dispatchers.IO) {
        val offlineResult = inspectOfflineDeterministic(
            rawText = rawText,
            sourceLabel = sourceLabel,
            hasBinaryImage = attachmentBytes != null && attachmentBytes.isNotEmpty(),
            nowMs = nowMs
        )

        val activeApiKey = runCatching {
            ApiKeyManager.getInstance(context).getActiveApiKey()
        }.getOrDefault("")

        if (!allowOnlineVision || activeApiKey.isBlank() || (attachmentBytes == null && rawText.isBlank())) {
            return@withContext offlineResult
        }

        val service = geminiService ?: GeminiService()
        try {
            val prompt = buildString {
                appendLine("Analyze the attached image/document and extract any Product UPC barcodes, Coupons, Subscriptions, or Services.")
                appendLine("Return ONLY a compact JSON object with keys: \"assets\" (array of {assetType: PRODUCT_UPC|SERVICE|COUPON|SUBSCRIPTION, title, upcCode, amountOrDiscount, dateIso}) and \"schedules\" (array of {title, category: ALARM|TIMER|REMINDER|MEETING|SCHEDULE|NOTE, dateIso, isCritical}).")
                if (rawText.isNotBlank()) {
                    appendLine("Context text:")
                    appendLine(rawText.take(2000))
                }
            }
            val sb = StringBuilder()
            withTimeout(12_000L) {
                service.streamChatResponse(
                    context = context,
                    systemInstruction = "You are a precise structured JSON extractor for UPC barcodes, coupons, subscriptions, and schedules. Output valid JSON only.",
                    history = emptyList(),
                    userPrompt = prompt,
                    attachmentBytes = attachmentBytes,
                    attachmentMimeType = attachmentMimeType,
                    requestAudio = false
                ).collect { chunk ->
                    sb.append(chunk)
                }
            }
            val parsedOnline = parseGeminiExtractionJson(sb.toString(), nowMs)
            if (parsedOnline != null && (parsedOnline.first.isNotEmpty() || parsedOnline.second.isNotEmpty())) {
                val mergedAssets = (parsedOnline.first + offlineResult.extractedAssets)
                    .distinctBy { "${it.assetType.name}:${it.title.lowercase(Locale.US)}:${it.upcCode}" }
                val mergedSchedules = (parsedOnline.second + offlineResult.suggestedSchedules)
                    .distinctBy { "${it.category.name}:${it.title.lowercase(Locale.US)}:${it.triggerAtEpochMs}" }
                return@withContext MultimodalInspectionResult(
                    extractedAssets = mergedAssets,
                    suggestedSchedules = mergedSchedules,
                    usedOnlineGeminiVision = true,
                    summary = "Inspected via Hybrid Parser + Gemini Vision (${mergedAssets.size} asset(s), ${mergedSchedules.size} schedule(s))"
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // Clean fallback to deterministic offline parser result
        }

        offlineResult
    }

    fun inspectOfflineDeterministic(
        rawText: String,
        sourceLabel: String = "Scan",
        hasBinaryImage: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ): MultimodalInspectionResult {
        val assets = mutableListOf<TrackedAssetRecordEntity>()
        val schedules = mutableListOf<ScheduledTaskEntity>()
        val lines = rawText.lines().map { it.trim() }.filter { it.isNotBlank() }

        val detectedDateMs = parseFirstEpochDateInText(rawText, nowMs)
        val firstPrice = PRICE_AMOUNT_REGEX.find(rawText)?.value.orEmpty()
        val couponMatch = COUPON_DISCOUNT_REGEX.find(rawText)?.value.orEmpty()

        // 1. Extract explicit labelled UPC/EAN codes + valid 12/13-digit barcodes
        val seenUpcs = LinkedHashSet<String>()
        UPC_LABELLED_REGEX.findAll(rawText).forEach { m ->
            seenUpcs.add(m.groupValues[1])
        }
        RAW_BARCODE_REGEX.findAll(rawText).forEach { m ->
            val candidate = m.groupValues[1]
            if (isValidUpcOrEanChecksum(candidate) || rawText.contains("upc", ignoreCase = true) || rawText.contains("barcode", ignoreCase = true)) {
                seenUpcs.add(candidate)
            }
        }

        val headlineTitle = lines.firstOrNull { line ->
            !line.startsWith("{") && line.length in 3..80
        } ?: sourceLabel.ifBlank { "Scanned Item" }

        for (upc in seenUpcs) {
            val meta = JSONObject().apply {
                put("source", sourceLabel)
                put("checksumValid", isValidUpcOrEanChecksum(upc))
            }.toString()
            assets.add(
                TrackedAssetRecordEntity(
                    assetType = TrackedAssetType.PRODUCT_UPC,
                    title = headlineTitle,
                    upcCode = upc,
                    amountOrDiscount = firstPrice,
                    renewalOrExpiryEpochMs = detectedDateMs,
                    metadataJson = meta
                )
            )
        }

        // 2. Coupon detection
        if (couponMatch.isNotBlank() || rawText.contains("coupon", ignoreCase = true) || rawText.contains("expires", ignoreCase = true) && couponMatch.isNotBlank()) {
            val expiryMs = detectedDateMs ?: (nowMs + 7L * 86_400_000L)
            val title = lines.firstOrNull {
                it.contains("coupon", ignoreCase = true) || it.contains("off", ignoreCase = true) || it.contains("promo", ignoreCase = true)
            } ?: "$headlineTitle Coupon"
            assets.add(
                TrackedAssetRecordEntity(
                    assetType = TrackedAssetType.COUPON,
                    title = title.take(80),
                    upcCode = seenUpcs.firstOrNull().orEmpty(),
                    amountOrDiscount = couponMatch.ifBlank { firstPrice.ifBlank { "Special Offer" } },
                    renewalOrExpiryEpochMs = expiryMs,
                    metadataJson = JSONObject().put("source", sourceLabel).toString()
                )
            )
            schedules.add(
                ScheduledTaskEntity(
                    title = "Redeem Coupon before expiry: ${title.take(50)}",
                    category = ScheduledTaskCategory.REMINDER,
                    triggerAtEpochMs = (expiryMs - 86_400_000L).coerceAtLeast(nowMs + 60_000L),
                    recurrenceRule = "ONCE",
                    isCritical = true,
                    isCompleted = false
                )
            )
        }

        // 3. Subscription detection
        val lowerText = rawText.lowercase(Locale.US)
        if (lowerText.contains("subscription") ||
            lowerText.contains("renews") ||
            lowerText.contains("monthly") ||
            lowerText.contains("/mo") ||
            lowerText.contains("membership") ||
            lowerText.contains("auto-renew")
        ) {
            val renewalMs = detectedDateMs ?: (nowMs + 30L * 86_400_000L)
            val subTitle = lines.firstOrNull {
                it.contains("subscription", ignoreCase = true) ||
                    it.contains("plan", ignoreCase = true) ||
                    it.contains("membership", ignoreCase = true) ||
                    it.contains("pro", ignoreCase = true) ||
                    it.contains("plus", ignoreCase = true)
            } ?: "$headlineTitle Subscription"
            val recurrence = if (lowerText.contains("annual") || lowerText.contains("year")) "YEARLY" else "MONTHLY"
            assets.add(
                TrackedAssetRecordEntity(
                    assetType = TrackedAssetType.SUBSCRIPTION,
                    title = subTitle.take(80),
                    upcCode = "",
                    amountOrDiscount = firstPrice.ifBlank { "Recurring" },
                    renewalOrExpiryEpochMs = renewalMs,
                    metadataJson = JSONObject().put("recurrence", recurrence).put("source", sourceLabel).toString()
                )
            )
            schedules.add(
                ScheduledTaskEntity(
                    title = "Subscription Renewal Check: ${subTitle.take(50)}",
                    category = ScheduledTaskCategory.SCHEDULE,
                    triggerAtEpochMs = renewalMs,
                    recurrenceRule = recurrence,
                    isCritical = true,
                    isCompleted = false
                )
            )
        }

        // 4. Service / Appointment detection
        if (lowerText.contains("service") || lowerText.contains("appointment") || lowerText.contains("consultation")) {
            val serviceMs = detectedDateMs ?: (nowMs + 3_600_000L * 24L)
            val srvTitle = lines.firstOrNull {
                it.contains("service", ignoreCase = true) || it.contains("appointment", ignoreCase = true)
            } ?: "$headlineTitle Service"
            assets.add(
                TrackedAssetRecordEntity(
                    assetType = TrackedAssetType.SERVICE,
                    title = srvTitle.take(80),
                    upcCode = "",
                    amountOrDiscount = firstPrice,
                    renewalOrExpiryEpochMs = serviceMs,
                    metadataJson = JSONObject().put("source", sourceLabel).toString()
                )
            )
            if (detectedDateMs != null) {
                schedules.add(
                    ScheduledTaskEntity(
                        title = srvTitle.take(70),
                        category = ScheduledTaskCategory.MEETING,
                        triggerAtEpochMs = serviceMs,
                        recurrenceRule = "",
                        isCritical = false,
                        isCompleted = false
                    )
                )
            }
        }

        // 5. Fallback if an image was picked with no text yet so user gets an actionable record
        if (assets.isEmpty() && hasBinaryImage) {
            assets.add(
                TrackedAssetRecordEntity(
                    assetType = TrackedAssetType.PRODUCT_UPC,
                    title = sourceLabel.ifBlank { "Captured Visual Asset" },
                    upcCode = "",
                    amountOrDiscount = firstPrice,
                    renewalOrExpiryEpochMs = detectedDateMs,
                    metadataJson = JSONObject().put("source", sourceLabel).put("offlineFallback", true).toString()
                )
            )
        }

        return MultimodalInspectionResult(
            extractedAssets = assets,
            suggestedSchedules = schedules,
            usedOnlineGeminiVision = false,
            summary = "Offline Inspector extracted ${assets.size} asset(s) and ${schedules.size} schedule(s)"
        )
    }

    private fun parseGeminiExtractionJson(
        rawResponse: String,
        nowMs: Long
    ): Pair<List<TrackedAssetRecordEntity>, List<ScheduledTaskEntity>>? {
        val start = rawResponse.indexOf('{')
        val end = rawResponse.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return runCatching {
            val root = JSONObject(rawResponse.substring(start, end + 1))
            val assetsOut = mutableListOf<TrackedAssetRecordEntity>()
            val schedulesOut = mutableListOf<ScheduledTaskEntity>()
            val assetsArr = root.optJSONArray("assets") ?: JSONArray()
            for (i in 0 until assetsArr.length()) {
                val obj = assetsArr.optJSONObject(i) ?: continue
                val title = obj.optString("title").trim()
                if (title.isBlank()) continue
                val dateMs = parseFirstEpochDateInText(obj.optString("dateIso"), nowMs)
                assetsOut.add(
                    TrackedAssetRecordEntity(
                        assetType = TrackedAssetType.fromName(obj.optString("assetType")),
                        title = title,
                        upcCode = obj.optString("upcCode").trim(),
                        amountOrDiscount = obj.optString("amountOrDiscount").trim(),
                        renewalOrExpiryEpochMs = dateMs,
                        metadataJson = JSONObject().put("geminiVision", true).toString()
                    )
                )
            }
            val schedArr = root.optJSONArray("schedules") ?: JSONArray()
            for (i in 0 until schedArr.length()) {
                val obj = schedArr.optJSONObject(i) ?: continue
                val title = obj.optString("title").trim()
                if (title.isBlank()) continue
                val triggerMs = parseFirstEpochDateInText(obj.optString("dateIso"), nowMs)
                    ?: (nowMs + 3_600_000L)
                schedulesOut.add(
                    ScheduledTaskEntity(
                        title = title,
                        category = ScheduledTaskCategory.fromName(obj.optString("category")),
                        triggerAtEpochMs = triggerMs,
                        recurrenceRule = obj.optString("recurrenceRule", ""),
                        isCritical = obj.optBoolean("isCritical", false),
                        isCompleted = false
                    )
                )
            }
            assetsOut to schedulesOut
        }.getOrNull()
    }

    fun parseFirstEpochDateInText(text: String, nowMs: Long = System.currentTimeMillis()): Long? {
        if (text.isBlank()) return null
        ISO_DATE_TIME_REGEX.find(text)?.let { match ->
            val year = match.groupValues[1].toIntOrNull() ?: return@let
            val month = (match.groupValues[2].toIntOrNull() ?: return@let) - 1
            val day = match.groupValues[3].toIntOrNull() ?: return@let
            val hour = match.groupValues[4].toIntOrNull() ?: 9
            val minute = match.groupValues[5].toIntOrNull() ?: 0
            val cal = Calendar.getInstance().apply {
                timeInMillis = nowMs
                set(Calendar.YEAR, year)
                set(Calendar.MONTH, month)
                set(Calendar.DAY_OF_MONTH, day)
                set(Calendar.HOUR_OF_DAY, hour)
                set(Calendar.MINUTE, minute)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            return cal.timeInMillis
        }
        US_DATE_REGEX.find(text)?.let { match ->
            val month = (match.groupValues[1].toIntOrNull() ?: return@let) - 1
            val day = match.groupValues[2].toIntOrNull() ?: return@let
            val year = match.groupValues[3].toIntOrNull() ?: return@let
            val cal = Calendar.getInstance().apply {
                timeInMillis = nowMs
                set(Calendar.YEAR, year)
                set(Calendar.MONTH, month)
                set(Calendar.DAY_OF_MONTH, day)
                set(Calendar.HOUR_OF_DAY, 9)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            return cal.timeInMillis
        }
        val lower = text.lowercase(Locale.US)
        if (lower.contains("tomorrow")) {
            return nowMs + 86_400_000L
        }
        Regex("""in\s+(\d{1,3})\s*(min|minute|minutes|hour|hours|day|days)""").find(lower)?.let { m ->
            val count = m.groupValues[1].toLongOrNull() ?: return@let
            val unit = m.groupValues[2]
            val delta = when {
                unit.startsWith("min") -> count * 60_000L
                unit.startsWith("hour") -> count * 3_600_000L
                else -> count * 86_400_000L
            }
            return nowMs + delta
        }
        return null
    }

    // =========================================================================
    // Multi-Format Document Serialization & Parsing (.csv, .json, .txt, .md)
    // =========================================================================

    fun serializeSnapshot(
        snapshot: TrackerSnapshotBundle,
        format: TrackerDocumentFormat
    ): String {
        return when (format) {
            TrackerDocumentFormat.JSON -> serializeAsJson(snapshot)
            TrackerDocumentFormat.CSV -> serializeAsCsv(snapshot)
            TrackerDocumentFormat.MD -> serializeAsMarkdown(snapshot)
            TrackerDocumentFormat.TXT -> serializeAsPlainText(snapshot)
        }
    }

    private fun serializeAsJson(snapshot: TrackerSnapshotBundle): String {
        val root = JSONObject()
        root.put("schema", "gemi_tracker_v1")

        val defsArr = JSONArray()
        snapshot.definitions.forEach { def ->
            defsArr.put(
                JSONObject().apply {
                    put("trackerId", def.trackerId)
                    put("name", def.name)
                    put("unit", def.unit)
                    put("valueType", def.valueType.name)
                    if (def.targetGoal != null) put("targetGoal", def.targetGoal)
                    put("customWakeTrigger", def.customWakeTrigger)
                    put("createdAt", def.createdAt)
                }
            )
        }
        root.put("definitions", defsArr)

        val entriesArr = JSONArray()
        snapshot.entries.forEach { entry ->
            entriesArr.put(
                JSONObject().apply {
                    put("entryId", entry.entryId)
                    put("trackerId", entry.trackerId)
                    if (entry.numericValue != null) put("numericValue", entry.numericValue)
                    put("textValue", entry.textValue)
                    put("source", entry.source.name)
                    put("notes", entry.notes)
                    put("recordedAt", entry.recordedAt)
                }
            )
        }
        root.put("entries", entriesArr)

        val tasksArr = JSONArray()
        snapshot.scheduledTasks.forEach { task ->
            tasksArr.put(
                JSONObject().apply {
                    put("taskId", task.taskId)
                    put("title", task.title)
                    put("category", task.category.name)
                    put("triggerAtEpochMs", task.triggerAtEpochMs)
                    put("recurrenceRule", task.recurrenceRule)
                    put("isCritical", task.isCritical)
                    put("isCompleted", task.isCompleted)
                }
            )
        }
        root.put("scheduledTasks", tasksArr)

        val assetsArr = JSONArray()
        snapshot.trackedAssets.forEach { asset ->
            assetsArr.put(
                JSONObject().apply {
                    put("recordId", asset.recordId)
                    put("assetType", asset.assetType.name)
                    put("title", asset.title)
                    put("upcCode", asset.upcCode)
                    put("amountOrDiscount", asset.amountOrDiscount)
                    if (asset.renewalOrExpiryEpochMs != null) {
                        put("renewalOrExpiryEpochMs", asset.renewalOrExpiryEpochMs)
                    }
                    put("metadataJson", asset.metadataJson)
                }
            )
        }
        root.put("trackedAssets", assetsArr)
        return root.toString(2)
    }

    private fun escapeCsv(raw: String): String {
        val clean = raw.replace("\r", " ").replace("\n", " ")
        return if (clean.contains(",") || clean.contains("\"")) {
            "\"${clean.replace("\"", "\"\"")}\""
        } else {
            clean
        }
    }

    private fun parseCsvRow(line: String): List<String> {
        val out = mutableListOf<String>()
        val current = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < line.length) {
            val ch = line[i]
            when {
                ch == '"' && inQuotes && i + 1 < line.length && line[i + 1] == '"' -> {
                    current.append('"')
                    i++
                }
                ch == '"' -> inQuotes = !inQuotes
                ch == ',' && !inQuotes -> {
                    out.add(current.toString())
                    current.clear()
                }
                else -> current.append(ch)
            }
            i++
        }
        out.add(current.toString())
        return out
    }

    private fun serializeAsCsv(snapshot: TrackerSnapshotBundle): String = buildString {
        appendLine("record_kind,id_or_ref,primary_name,secondary_type,value_or_amount,unit_or_upc,extra_trigger_or_rule,epoch_ms,flag_critical_or_notes")
        snapshot.definitions.forEach { d ->
            appendLine(
                listOf(
                    "DEFINITION",
                    d.trackerId.toString(),
                    escapeCsv(d.name),
                    d.valueType.name,
                    d.targetGoal?.toString().orEmpty(),
                    escapeCsv(d.unit),
                    escapeCsv(d.customWakeTrigger),
                    d.createdAt.toString(),
                    ""
                ).joinToString(",")
            )
        }
        snapshot.entries.forEach { e ->
            appendLine(
                listOf(
                    "ENTRY",
                    e.trackerId.toString(),
                    escapeCsv(e.textValue),
                    e.source.name,
                    e.numericValue?.toString().orEmpty(),
                    "",
                    "",
                    e.recordedAt.toString(),
                    escapeCsv(e.notes)
                ).joinToString(",")
            )
        }
        snapshot.scheduledTasks.forEach { t ->
            appendLine(
                listOf(
                    "SCHEDULE",
                    t.taskId.toString(),
                    escapeCsv(t.title),
                    t.category.name,
                    t.isCompleted.toString(),
                    "",
                    escapeCsv(t.recurrenceRule),
                    t.triggerAtEpochMs.toString(),
                    t.isCritical.toString()
                ).joinToString(",")
            )
        }
        snapshot.trackedAssets.forEach { a ->
            appendLine(
                listOf(
                    "ASSET",
                    a.recordId.toString(),
                    escapeCsv(a.title),
                    a.assetType.name,
                    escapeCsv(a.amountOrDiscount),
                    escapeCsv(a.upcCode),
                    "",
                    a.renewalOrExpiryEpochMs?.toString().orEmpty(),
                    escapeCsv(a.metadataJson)
                ).joinToString(",")
            )
        }
    }

    private fun serializeAsMarkdown(snapshot: TrackerSnapshotBundle): String = buildString {
        val df = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
        appendLine("# Gemi Programmable Tracker & Asset Export")
        appendLine()
        appendLine("## Tracked Variables")
        if (snapshot.definitions.isEmpty()) {
            appendLine("- None")
        } else {
            snapshot.definitions.forEach { d ->
                appendLine("- **${d.name}** | Type: `${d.valueType.name}` | Unit: `${d.unit}` | Goal: `${d.targetGoal ?: ""}` | Wake: `${d.customWakeTrigger}`")
            }
        }
        appendLine()
        appendLine("## Logged Entries")
        snapshot.entries.forEach { e ->
            appendLine("- ENTRY | TrackerId: `${e.trackerId}` | Value: `${e.numericValue ?: ""}` | Text: `${e.textValue}` | Source: `${e.source.name}` | At: `${e.recordedAt}`")
        }
        appendLine()
        appendLine("## Scheduled Tasks")
        snapshot.scheduledTasks.forEach { t ->
            appendLine("- SCHEDULE | Title: **${t.title}** | Category: `${t.category.name}` | TriggerMs: `${t.triggerAtEpochMs}` (${df.format(Date(t.triggerAtEpochMs))}) | Critical: `${t.isCritical}`")
        }
        appendLine()
        appendLine("## Tracked Subscriptions, Coupons & UPC Assets")
        snapshot.trackedAssets.forEach { a ->
            appendLine("- ASSET | Type: `${a.assetType.name}` | Title: **${a.title}** | UPC: `${a.upcCode}` | Amount: `${a.amountOrDiscount}` | ExpiryMs: `${a.renewalOrExpiryEpochMs ?: ""}`")
        }
    }

    private fun serializeAsPlainText(snapshot: TrackerSnapshotBundle): String = buildString {
        appendLine("GEMI_TRACKER_EXPORT_V1")
        snapshot.definitions.forEach { d ->
            appendLine("DEF|${d.trackerId}|${d.name.replace("|", "/")}|${d.unit.replace("|", "/")}|${d.valueType.name}|${d.targetGoal ?: ""}|${d.customWakeTrigger.replace("|", "/")}|${d.createdAt}")
        }
        snapshot.entries.forEach { e ->
            appendLine("ENT|${e.trackerId}|${e.numericValue ?: ""}|${e.textValue.replace("|", "/")}|${e.source.name}|${e.notes.replace("|", "/")}|${e.recordedAt}")
        }
        snapshot.scheduledTasks.forEach { t ->
            appendLine("TSK|${t.title.replace("|", "/")}|${t.category.name}|${t.triggerAtEpochMs}|${t.recurrenceRule.replace("|", "/")}|${t.isCritical}|${t.isCompleted}")
        }
        snapshot.trackedAssets.forEach { a ->
            appendLine("AST|${a.assetType.name}|${a.title.replace("|", "/")}|${a.upcCode}|${a.amountOrDiscount.replace("|", "/")}|${a.renewalOrExpiryEpochMs ?: ""}")
        }
    }

    /**
     * Parses `.json`, `.csv`, `.md`, or `.txt` tracker documents back into a [TrackerSnapshotBundle],
     * falling back to deterministic multimodal text inspection when unstructured notes/receipts are imported.
     */
    fun parseImportedDocument(
        rawContent: String,
        fileName: String? = null,
        mimeType: String? = null,
        nowMs: Long = System.currentTimeMillis()
    ): TrackerSnapshotBundle {
        val trimmed = rawContent.trim()
        if (trimmed.isEmpty()) return TrackerSnapshotBundle()

        val format = TrackerDocumentFormat.fromFileNameOrMime(fileName, mimeType)
        if (format == TrackerDocumentFormat.JSON || trimmed.startsWith("{")) {
            parseJsonSnapshot(trimmed)?.let { return it }
        }
        if (format == TrackerDocumentFormat.CSV || trimmed.startsWith("record_kind,")) {
            parseCsvSnapshot(trimmed, nowMs)?.let { return it }
        }
        if (trimmed.startsWith("GEMI_TRACKER_EXPORT_V1") || trimmed.lines().any { it.startsWith("DEF|") || it.startsWith("AST|") }) {
            return parsePlainTextSnapshot(trimmed, nowMs)
        }
        if (format == TrackerDocumentFormat.MD || trimmed.startsWith("# Gemi Programmable Tracker")) {
            parseMarkdownSnapshot(trimmed, nowMs)?.let { return it }
        }

        // Unstructured receipt / note / coupon text fallback
        val inspected = inspectOfflineDeterministic(
            rawText = trimmed,
            sourceLabel = fileName ?: "Imported Document",
            hasBinaryImage = false,
            nowMs = nowMs
        )
        return TrackerSnapshotBundle(
            scheduledTasks = inspected.suggestedSchedules,
            trackedAssets = inspected.extractedAssets
        )
    }

    private fun parseJsonSnapshot(raw: String): TrackerSnapshotBundle? = runCatching {
        val root = JSONObject(raw)
        val defs = mutableListOf<TrackerDefinitionEntity>()
        val entries = mutableListOf<TrackerEntryEntity>()
        val tasks = mutableListOf<ScheduledTaskEntity>()
        val assets = mutableListOf<TrackedAssetRecordEntity>()

        val defsArr = root.optJSONArray("definitions") ?: JSONArray()
        for (i in 0 until defsArr.length()) {
            val o = defsArr.optJSONObject(i) ?: continue
            defs.add(
                TrackerDefinitionEntity(
                    trackerId = o.optLong("trackerId", 0L),
                    name = o.optString("name", "Unnamed"),
                    unit = o.optString("unit", ""),
                    valueType = TrackerValueType.fromName(o.optString("valueType")),
                    targetGoal = if (o.has("targetGoal") && !o.isNull("targetGoal")) o.optDouble("targetGoal") else null,
                    customWakeTrigger = o.optString("customWakeTrigger", ""),
                    createdAt = o.optLong("createdAt", System.currentTimeMillis())
                )
            )
        }

        val entriesArr = root.optJSONArray("entries") ?: JSONArray()
        for (i in 0 until entriesArr.length()) {
            val o = entriesArr.optJSONObject(i) ?: continue
            entries.add(
                TrackerEntryEntity(
                    entryId = 0L,
                    trackerId = o.optLong("trackerId", 1L),
                    numericValue = if (o.has("numericValue") && !o.isNull("numericValue")) o.optDouble("numericValue") else null,
                    textValue = o.optString("textValue", ""),
                    source = TrackerSource.fromName(o.optString("source", "DOC_IMPORT")),
                    notes = o.optString("notes", ""),
                    recordedAt = o.optLong("recordedAt", System.currentTimeMillis())
                )
            )
        }

        val tasksArr = root.optJSONArray("scheduledTasks") ?: JSONArray()
        for (i in 0 until tasksArr.length()) {
            val o = tasksArr.optJSONObject(i) ?: continue
            tasks.add(
                ScheduledTaskEntity(
                    taskId = 0L,
                    title = o.optString("title", "Imported Task"),
                    category = ScheduledTaskCategory.fromName(o.optString("category")),
                    triggerAtEpochMs = o.optLong("triggerAtEpochMs", System.currentTimeMillis()),
                    recurrenceRule = o.optString("recurrenceRule", ""),
                    isCritical = o.optBoolean("isCritical", false),
                    isCompleted = o.optBoolean("isCompleted", false)
                )
            )
        }

        val assetsArr = root.optJSONArray("trackedAssets") ?: JSONArray()
        for (i in 0 until assetsArr.length()) {
            val o = assetsArr.optJSONObject(i) ?: continue
            assets.add(
                TrackedAssetRecordEntity(
                    recordId = 0L,
                    assetType = TrackedAssetType.fromName(o.optString("assetType")),
                    title = o.optString("title", "Imported Asset"),
                    upcCode = o.optString("upcCode", ""),
                    amountOrDiscount = o.optString("amountOrDiscount", ""),
                    renewalOrExpiryEpochMs = if (o.has("renewalOrExpiryEpochMs") && !o.isNull("renewalOrExpiryEpochMs")) {
                        o.optLong("renewalOrExpiryEpochMs")
                    } else null,
                    metadataJson = o.optString("metadataJson", "{}")
                )
            )
        }
        TrackerSnapshotBundle(defs, entries, tasks, assets)
    }.getOrNull()

    private fun parseCsvSnapshot(raw: String, nowMs: Long): TrackerSnapshotBundle? {
        val lines = raw.lines().filter { it.isNotBlank() }
        if (lines.isEmpty()) return null
        val defs = mutableListOf<TrackerDefinitionEntity>()
        val entries = mutableListOf<TrackerEntryEntity>()
        val tasks = mutableListOf<ScheduledTaskEntity>()
        val assets = mutableListOf<TrackedAssetRecordEntity>()

        lines.drop(if (lines.first().startsWith("record_kind", ignoreCase = true)) 1 else 0).forEach { line ->
            val cols = parseCsvRow(line)
            if (cols.size < 4) return@forEach
            when (cols[0].trim().uppercase(Locale.US)) {
                "DEFINITION" -> defs.add(
                    TrackerDefinitionEntity(
                        trackerId = cols.getOrNull(1)?.toLongOrNull() ?: 0L,
                        name = cols.getOrNull(2).orEmpty().ifBlank { "Imported Variable" },
                        valueType = TrackerValueType.fromName(cols.getOrNull(3)),
                        targetGoal = cols.getOrNull(4)?.toDoubleOrNull(),
                        unit = cols.getOrNull(5).orEmpty(),
                        customWakeTrigger = cols.getOrNull(6).orEmpty(),
                        createdAt = cols.getOrNull(7)?.toLongOrNull() ?: nowMs
                    )
                )
                "ENTRY" -> entries.add(
                    TrackerEntryEntity(
                        trackerId = cols.getOrNull(1)?.toLongOrNull() ?: 1L,
                        textValue = cols.getOrNull(2).orEmpty(),
                        source = TrackerSource.DOC_IMPORT,
                        numericValue = cols.getOrNull(4)?.toDoubleOrNull(),
                        recordedAt = cols.getOrNull(7)?.toLongOrNull() ?: nowMs,
                        notes = cols.getOrNull(8).orEmpty()
                    )
                )
                "SCHEDULE" -> tasks.add(
                    ScheduledTaskEntity(
                        title = cols.getOrNull(2).orEmpty().ifBlank { "Scheduled Task" },
                        category = ScheduledTaskCategory.fromName(cols.getOrNull(3)),
                        isCompleted = cols.getOrNull(4)?.toBooleanStrictOrNull() ?: false,
                        recurrenceRule = cols.getOrNull(6).orEmpty(),
                        triggerAtEpochMs = cols.getOrNull(7)?.toLongOrNull() ?: nowMs,
                        isCritical = cols.getOrNull(8)?.toBooleanStrictOrNull() ?: false
                    )
                )
                "ASSET" -> assets.add(
                    TrackedAssetRecordEntity(
                        title = cols.getOrNull(2).orEmpty().ifBlank { "Tracked Asset" },
                        assetType = TrackedAssetType.fromName(cols.getOrNull(3)),
                        amountOrDiscount = cols.getOrNull(4).orEmpty(),
                        upcCode = cols.getOrNull(5).orEmpty(),
                        renewalOrExpiryEpochMs = cols.getOrNull(7)?.toLongOrNull(),
                        metadataJson = cols.getOrNull(8).orEmpty().ifBlank { "{}" }
                    )
                )
            }
        }
        return if (defs.isEmpty() && entries.isEmpty() && tasks.isEmpty() && assets.isEmpty()) null
        else TrackerSnapshotBundle(defs, entries, tasks, assets)
    }

    private fun parsePlainTextSnapshot(raw: String, nowMs: Long): TrackerSnapshotBundle {
        val defs = mutableListOf<TrackerDefinitionEntity>()
        val entries = mutableListOf<TrackerEntryEntity>()
        val tasks = mutableListOf<ScheduledTaskEntity>()
        val assets = mutableListOf<TrackedAssetRecordEntity>()

        raw.lines().map { it.trim() }.forEach { line ->
            val p = line.split("|")
            when (p.firstOrNull()) {
                "DEF" -> if (p.size >= 5) {
                    defs.add(
                        TrackerDefinitionEntity(
                            trackerId = p.getOrNull(1)?.toLongOrNull() ?: 0L,
                            name = p.getOrNull(2).orEmpty(),
                            unit = p.getOrNull(3).orEmpty(),
                            valueType = TrackerValueType.fromName(p.getOrNull(4)),
                            targetGoal = p.getOrNull(5)?.toDoubleOrNull(),
                            customWakeTrigger = p.getOrNull(6).orEmpty(),
                            createdAt = p.getOrNull(7)?.toLongOrNull() ?: nowMs
                        )
                    )
                }
                "ENT" -> if (p.size >= 5) {
                    entries.add(
                        TrackerEntryEntity(
                            trackerId = p.getOrNull(1)?.toLongOrNull() ?: 1L,
                            numericValue = p.getOrNull(2)?.toDoubleOrNull(),
                            textValue = p.getOrNull(3).orEmpty(),
                            source = TrackerSource.DOC_IMPORT,
                            notes = p.getOrNull(5).orEmpty(),
                            recordedAt = p.getOrNull(6)?.toLongOrNull() ?: nowMs
                        )
                    )
                }
                "TSK" -> if (p.size >= 4) {
                    tasks.add(
                        ScheduledTaskEntity(
                            title = p.getOrNull(1).orEmpty(),
                            category = ScheduledTaskCategory.fromName(p.getOrNull(2)),
                            triggerAtEpochMs = p.getOrNull(3)?.toLongOrNull() ?: nowMs,
                            recurrenceRule = p.getOrNull(4).orEmpty(),
                            isCritical = p.getOrNull(5)?.toBooleanStrictOrNull() ?: false,
                            isCompleted = p.getOrNull(6)?.toBooleanStrictOrNull() ?: false
                        )
                    )
                }
                "AST" -> if (p.size >= 4) {
                    assets.add(
                        TrackedAssetRecordEntity(
                            assetType = TrackedAssetType.fromName(p.getOrNull(1)),
                            title = p.getOrNull(2).orEmpty(),
                            upcCode = p.getOrNull(3).orEmpty(),
                            amountOrDiscount = p.getOrNull(4).orEmpty(),
                            renewalOrExpiryEpochMs = p.getOrNull(5)?.toLongOrNull()
                        )
                    )
                }
            }
        }
        return TrackerSnapshotBundle(defs, entries, tasks, assets)
    }

    private fun parseMarkdownSnapshot(raw: String, nowMs: Long): TrackerSnapshotBundle? {
        val defs = mutableListOf<TrackerDefinitionEntity>()
        val entries = mutableListOf<TrackerEntryEntity>()
        val tasks = mutableListOf<ScheduledTaskEntity>()
        val assets = mutableListOf<TrackedAssetRecordEntity>()

        raw.lines().map { it.trim() }.forEach { line ->
            when {
                line.startsWith("- **") && line.contains("| Type:") -> {
                    val name = line.substringAfter("- **").substringBefore("**").trim()
                    val type = line.substringAfter("Type: `").substringBefore("`")
                    val unit = line.substringAfter("Unit: `", "").substringBefore("`")
                    val goal = line.substringAfter("Goal: `", "").substringBefore("`").toDoubleOrNull()
                    val wake = line.substringAfter("Wake: `", "").substringBefore("`")
                    if (name.isNotBlank()) {
                        defs.add(
                            TrackerDefinitionEntity(
                                name = name,
                                unit = unit,
                                valueType = TrackerValueType.fromName(type),
                                targetGoal = goal,
                                customWakeTrigger = wake,
                                createdAt = nowMs
                            )
                        )
                    }
                }
                line.startsWith("- ENTRY |") -> {
                    val trackerId = line.substringAfter("TrackerId: `", "1").substringBefore("`").toLongOrNull() ?: 1L
                    val value = line.substringAfter("Value: `", "").substringBefore("`").toDoubleOrNull()
                    val text = line.substringAfter("Text: `", "").substringBefore("`")
                    val at = line.substringAfter("At: `", "").substringBefore("`").toLongOrNull() ?: nowMs
                    entries.add(
                        TrackerEntryEntity(
                            trackerId = trackerId,
                            numericValue = value,
                            textValue = text,
                            source = TrackerSource.DOC_IMPORT,
                            recordedAt = at
                        )
                    )
                }
                line.startsWith("- SCHEDULE |") -> {
                    val title = line.substringAfter("Title: **").substringBefore("**").trim()
                    val cat = line.substringAfter("Category: `").substringBefore("`")
                    val triggerMs = line.substringAfter("TriggerMs: `").substringBefore("`").toLongOrNull() ?: nowMs
                    val critical = line.substringAfter("Critical: `", "false").substringBefore("`").toBooleanStrictOrNull() ?: false
                    if (title.isNotBlank()) {
                        tasks.add(
                            ScheduledTaskEntity(
                                title = title,
                                category = ScheduledTaskCategory.fromName(cat),
                                triggerAtEpochMs = triggerMs,
                                isCritical = critical
                            )
                        )
                    }
                }
                line.startsWith("- ASSET |") -> {
                    val type = line.substringAfter("Type: `").substringBefore("`")
                    val title = line.substringAfter("Title: **").substringBefore("**").trim()
                    val upc = line.substringAfter("UPC: `", "").substringBefore("`")
                    val amount = line.substringAfter("Amount: `", "").substringBefore("`")
                    val exp = line.substringAfter("ExpiryMs: `", "").substringBefore("`").toLongOrNull()
                    if (title.isNotBlank()) {
                        assets.add(
                            TrackedAssetRecordEntity(
                                assetType = TrackedAssetType.fromName(type),
                                title = title,
                                upcCode = upc,
                                amountOrDiscount = amount,
                                renewalOrExpiryEpochMs = exp
                            )
                        )
                    }
                }
            }
        }
        return if (defs.isEmpty() && entries.isEmpty() && tasks.isEmpty() && assets.isEmpty()) null
        else TrackerSnapshotBundle(defs, entries, tasks, assets)
    }

    // =========================================================================
    // Workspace Save, FileProvider Share & DuplicateFileConflictDialog Support
    // =========================================================================

    /**
     * Stages or writes [content] into the tracker workspace directory (`filesDir/tracker_documents`)
     * and mirrors to `cacheDir/exports/tracker_exports` for `FileProvider` sharing.
     *
     * If a file with [desiredFileName] (case-insensitive) already exists and [forceOverwrite] is false,
     * returns [WorkspaceSaveResult.ConflictDetected] populated with [FileConflictState] so
     * [com.example.studio.conflict.DuplicateFileConflictDialog] can resolve the collision.
     */
    fun saveDocumentWithConflictCheck(
        context: Context,
        desiredFileName: String,
        content: String,
        forceOverwrite: Boolean = false
    ): WorkspaceSaveResult {
        val cleanName = desiredFileName.trim().ifBlank { "tracker_export.json" }
        val workspaceDir = resolveWorkspaceDocsDir(context)
        val existingFiles = workspaceDir.listFiles()?.filter { it.isFile }.orEmpty()
        val collidingFile = existingFiles.firstOrNull {
            it.name.equals(cleanName, ignoreCase = true)
        }

        val incomingBytes = content.toByteArray(StandardCharsets.UTF_8)
        if (collidingFile != null && !forceOverwrite) {
            val existingPreview = runCatching {
                collidingFile.readText(StandardCharsets.UTF_8).take(4000)
            }.getOrDefault("")
            val conflict = FileConflictState(
                existingFileName = collidingFile.name,
                existingByteSize = collidingFile.length(),
                existingLastModifiedMs = collidingFile.lastModified(),
                incomingFileName = cleanName,
                incomingByteSize = incomingBytes.size.toLong(),
                isTextDocument = ConflictAutoRenamer.isSupportedTextDocument(cleanName),
                existingTextPreview = existingPreview,
                incomingTextContent = content
            )
            return WorkspaceSaveResult.ConflictDetected(
                conflictState = conflict,
                existingFileNames = existingFiles.map { it.name },
                pendingContent = content
            )
        }

        val targetFile = collidingFile ?: File(workspaceDir, cleanName)
        targetFile.writeBytes(incomingBytes)

        val exportMirror = File(resolveExportCacheDir(context), targetFile.name)
        exportMirror.writeBytes(incomingBytes)
        val shareUri = runCatching {
            FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                exportMirror
            )
        }.getOrNull()

        return WorkspaceSaveResult.Saved(file = targetFile, shareUri = shareUri)
    }

    /**
     * Applies a [ConflictResolutionAction] chosen in [com.example.studio.conflict.DuplicateFileConflictDialog].
     */
    fun applyConflictResolution(
        context: Context,
        conflict: FileConflictState,
        pendingContent: String,
        action: ConflictResolutionAction
    ): WorkspaceSaveResult? {
        return when (action) {
            ConflictResolutionAction.Cancel -> null
            ConflictResolutionAction.Overwrite -> {
                saveDocumentWithConflictCheck(
                    context = context,
                    desiredFileName = conflict.existingFileName,
                    content = pendingContent,
                    forceOverwrite = true
                )
            }
            is ConflictResolutionAction.RenameAutomatically -> {
                saveDocumentWithConflictCheck(
                    context = context,
                    desiredFileName = action.generatedFileName,
                    content = pendingContent,
                    forceOverwrite = true
                )
            }
            is ConflictResolutionAction.RenameManually -> {
                saveDocumentWithConflictCheck(
                    context = context,
                    desiredFileName = action.customFileName,
                    content = pendingContent,
                    forceOverwrite = true
                )
            }
            ConflictResolutionAction.OpenAiCombineEditor -> {
                val mergedContent = ConflictAutoRenamer.buildOfflineSmartMergeFallback(
                    existingText = conflict.existingTextPreview,
                    incomingText = pendingContent
                )
                saveDocumentWithConflictCheck(
                    context = context,
                    desiredFileName = conflict.existingFileName,
                    content = mergedContent,
                    forceOverwrite = true
                )
            }
        }
    }

    fun writeTextToSafUri(context: Context, destinationUri: Uri, content: String): Boolean {
        return runCatching {
            context.contentResolver.openOutputStream(destinationUri)?.use { out ->
                out.write(content.toByteArray(StandardCharsets.UTF_8))
                out.flush()
            } != null
        }.getOrDefault(false)
    }

    fun readBytesAndTextFromUri(context: Context, uri: Uri): Pair<ByteArray?, String> {
        val bytes = runCatching {
            context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
        }.getOrNull()
        val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull().orEmpty()
        val isBinaryMediaOrPdf = mime.startsWith("image/", ignoreCase = true) ||
            com.example.cache.ChatMemoryBufferManager.isPdfAttachment(null, mime, uri.toString()) ||
            com.example.cache.ChatMemoryBufferManager.hasPdfMagicHeader(bytes)
        val decodedText = if (bytes != null && !isBinaryMediaOrPdf) {
            runCatching { String(bytes, StandardCharsets.UTF_8) }.getOrDefault("")
        } else {
            ""
        }
        return bytes to decodedText
    }

    fun buildShareExportIntent(
        context: Context,
        fileName: String,
        content: String,
        format: TrackerDocumentFormat
    ): Intent? {
        val exportFile = File(resolveExportCacheDir(context), fileName)
        runCatching { exportFile.writeText(content, StandardCharsets.UTF_8) }.onFailure { return null }
        val uri = runCatching {
            FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                exportFile
            )
        }.getOrNull() ?: return null

        return Intent(Intent.ACTION_SEND).apply {
            type = format.mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "Gemi Tracker Export ($fileName)")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}
