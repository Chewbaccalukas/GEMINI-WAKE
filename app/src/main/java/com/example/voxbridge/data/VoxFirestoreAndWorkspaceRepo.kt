package com.example.voxbridge.data

import android.content.Context
import com.example.R
import com.example.data.firebase.OperationType
import com.example.data.firebase.handleFirestoreError
import com.example.nexus.data.NexusWorkspaceDao
import com.example.nexus.data.TaskAndNoteEntity
import com.example.voxbridge.crypto.VoxCryptoVaultManager
import com.example.voxbridge.crypto.WrappedDekBundle
import com.google.firebase.Firebase
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.SetOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.math.abs

data class VoxChannelConfig(
    val channelId: String,
    val title: String,
    val languageTag: String = "en-US",
    val pitch: Float = 1.0f,
    val speechRate: Float = 1.0f,
    val isEncrypted: Boolean = true,
    val chunkCount: Int = 0,
    val updatedAtMs: Long = System.currentTimeMillis()
)

data class VoxSyncedChunkItem(
    val chunkId: String,
    val channelId: String,
    val sequenceIndex: Int,
    val decodedText: String,
    val rawByteCount: Int,
    val compressedByteCount: Int,
    val languageTag: String
)

data class DailyProductivityBar(
    val dayLabel: String,
    val dayStartEpochMs: Long,
    val completedCount: Int,
    val pendingCount: Int
) {
    val totalCount: Int get() = completedCount + pendingCount
}

data class ProductivitySummary(
    val totalTasks: Int,
    val completedTasks: Int,
    val pendingTasks: Int,
    val completionRate: Float,
    val sevenDayBars: List<DailyProductivityBar>
)

/**
 * Named-database Firestore sync (`voxbridge_vault`, `voxbridge_channels`, `chunks`) +
 * Google Workspace REST integration (two-way Google Tasks latest-timestamp-wins sync,
 * Google Calendar event creation, and encrypted Drive `appDataFolder` snapshot backup).
 */
class VoxFirestoreAndWorkspaceRepo(
    private val context: Context,
    private val nexusDao: NexusWorkspaceDao,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()
) {
    companion object {
        const val GOOGLE_TASKS_ENDPOINT = "https://tasks.googleapis.com/tasks/v1/lists/@default/tasks"
        const val GOOGLE_CALENDAR_EVENTS_ENDPOINT = "https://www.googleapis.com/calendar/v3/calendars/primary/events"
        const val DRIVE_FILES_ENDPOINT = "https://www.googleapis.com/drive/v3/files"
        const val DRIVE_UPLOAD_ENDPOINT = "https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart"
        const val BACKUP_FILENAME = "voxbridge_e2ee_backup.json"
        const val TIMESTAMP_DELTA_TOLERANCE_MS = 1_000L

        /**
         * Computes 7-day productivity bar buckets and completion donut rate.
         * Strictly enforces `if (totalTasks == 0) 0f else completed / total` to prevent `NaN`.
         */
        fun computeProductivitySummary(
            items: List<TaskAndNoteEntity>,
            nowEpochMs: Long = System.currentTimeMillis()
        ): ProductivitySummary {
            val tasks = items.filter { it.itemType == TaskAndNoteEntity.TYPE_TASK }
            val totalTasks = tasks.size
            val completedTasks = tasks.count { it.isCompleted }
            val pendingTasks = (totalTasks - completedTasks).coerceAtLeast(0)
            val completionRate = if (totalTasks == 0) {
                0f
            } else {
                (completedTasks.toFloat() / totalTasks.toFloat()).coerceIn(0f, 1f)
            }

            val dayFmt = SimpleDateFormat("EEE", Locale.US)
            val cal = Calendar.getInstance().apply {
                timeInMillis = nowEpochMs
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            val todayStart = cal.timeInMillis
            val dayMs = 86_400_000L
            val bars = (6 downTo 0).map { daysAgo ->
                val bucketStart = todayStart - (daysAgo * dayMs)
                val bucketEnd = bucketStart + dayMs
                val dayTasks = tasks.filter { task ->
                    val ts = task.updatedAt.takeIf { it > 0L } ?: task.createdAt
                    ts in bucketStart until bucketEnd
                }
                DailyProductivityBar(
                    dayLabel = dayFmt.format(Date(bucketStart)),
                    dayStartEpochMs = bucketStart,
                    completedCount = dayTasks.count { it.isCompleted },
                    pendingCount = dayTasks.count { !it.isCompleted }
                )
            }
            return ProductivitySummary(
                totalTasks = totalTasks,
                completedTasks = completedTasks,
                pendingTasks = pendingTasks,
                completionRate = completionRate,
                sevenDayBars = bars
            )
        }
    }

    private fun resolveNamedFirestore(): FirebaseFirestore? {
        return try {
            val dbId = context.getString(R.string.firestore_database_id)
            FirebaseFirestore.getInstance(FirebaseApp.getInstance(), dbId)
        } catch (_: Exception) {
            null
        }
    }

    private fun currentUid(): String? = try {
        Firebase.auth.currentUser?.uid?.takeIf { it.isNotBlank() }
    } catch (_: Exception) {
        null
    }

    // =========================================================================
    // 1. Firestore Multi-Device Vault & Encrypted Channel Chunks
    // =========================================================================

    suspend fun uploadWrappedDekBundle(bundle: WrappedDekBundle): Boolean = withContext(Dispatchers.IO) {
        val uid = currentUid() ?: return@withContext false
        val db = resolveNamedFirestore() ?: return@withContext false
        val path = "users/$uid/voxbridge_vault/${bundle.docId}"
        try {
            val docRef = db.collection("users").document(uid)
                .collection("voxbridge_vault").document(bundle.docId)
            val snap = docRef.get().await()
            val payload = hashMapOf<String, Any>(
                "userId" to uid,
                "docId" to bundle.docId,
                "saltB64" to bundle.saltB64,
                "ivB64" to bundle.ivB64,
                "wrappedDekB64" to bundle.wrappedDekB64,
                "dekFingerprintHex" to bundle.dekFingerprintHex,
                "iterations" to bundle.iterations,
                "chatId" to bundle.chatId,
                "updatedAt" to FieldValue.serverTimestamp()
            )
            if (!snap.exists()) {
                payload["createdAt"] = FieldValue.serverTimestamp()
                docRef.set(payload).await()
            } else {
                payload["createdAt"] = snap.getTimestamp("createdAt") ?: FieldValue.serverTimestamp()
                docRef.set(payload, SetOptions.merge()).await()
            }
            true
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            false
        }
    }

    suspend fun downloadWrappedDekBundle(docId: String = "master_dek_wrap"): WrappedDekBundle? =
        withContext(Dispatchers.IO) {
            val uid = currentUid() ?: return@withContext null
            val db = resolveNamedFirestore() ?: return@withContext null
            val path = "users/$uid/voxbridge_vault/$docId"
            try {
                val snap = db.collection("users").document(uid)
                    .collection("voxbridge_vault").document(docId)
                    .get().await()
                if (!snap.exists()) return@withContext null
                WrappedDekBundle(
                    docId = snap.getString("docId") ?: docId,
                    saltB64 = snap.getString("saltB64") ?: return@withContext null,
                    ivB64 = snap.getString("ivB64") ?: return@withContext null,
                    wrappedDekB64 = snap.getString("wrappedDekB64") ?: return@withContext null,
                    dekFingerprintHex = snap.getString("dekFingerprintHex").orEmpty(),
                    iterations = (snap.getLong("iterations") ?: 210_000L).toInt(),
                    chatId = snap.getLong("chatId") ?: 0L
                )
            } catch (e: Exception) {
                handleFirestoreError(e, OperationType.GET, path)
                null
            }
        }

    suspend fun syncChannelAndEncryptedChunk(
        channel: VoxChannelConfig,
        chunkText: String
    ): VoxSyncedChunkItem = withContext(Dispatchers.IO) {
        val encrypted = VoxCryptoVaultManager.compressAndEncryptChunk(
            context = context,
            channelId = channel.channelId,
            rawBytes = chunkText.toByteArray(StandardCharsets.UTF_8)
        )
        val chunkId = "chunk_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}"
        val seqIdx = channel.chunkCount
        val localItem = VoxSyncedChunkItem(
            chunkId = chunkId,
            channelId = channel.channelId,
            sequenceIndex = seqIdx,
            decodedText = chunkText,
            rawByteCount = encrypted.rawByteCount,
            compressedByteCount = encrypted.compressedByteCount,
            languageTag = channel.languageTag
        )

        val uid = currentUid()
        val db = resolveNamedFirestore()
        if (uid != null && db != null) {
            val chanPath = "users/$uid/voxbridge_channels/${channel.channelId}"
            try {
                val chanRef = db.collection("users").document(uid)
                    .collection("voxbridge_channels").document(channel.channelId)
                val chanSnap = chanRef.get().await()
                val chanMap = hashMapOf<String, Any>(
                    "userId" to uid,
                    "channelId" to channel.channelId,
                    "title" to channel.title.take(120),
                    "languageTag" to channel.languageTag,
                    "pitch" to channel.pitch.toDouble(),
                    "speechRate" to channel.speechRate.toDouble(),
                    "isEncrypted" to true,
                    "chunkCount" to (seqIdx + 1),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                if (!chanSnap.exists()) {
                    chanMap["createdAt"] = FieldValue.serverTimestamp()
                    chanRef.set(chanMap).await()
                } else {
                    chanMap["createdAt"] = chanSnap.getTimestamp("createdAt") ?: FieldValue.serverTimestamp()
                    chanRef.set(chanMap, SetOptions.merge()).await()
                }

                val chunkPath = "$chanPath/chunks/$chunkId"
                try {
                    chanRef.collection("chunks").document(chunkId).set(
                        hashMapOf(
                            "userId" to uid,
                            "channelId" to channel.channelId,
                            "chunkId" to chunkId,
                            "sequenceIndex" to seqIdx,
                            "ivB64" to encrypted.ivB64,
                            "compressedCipherB64" to encrypted.compressedCipherB64,
                            "rawByteCount" to encrypted.rawByteCount,
                            "compressedByteCount" to encrypted.compressedByteCount,
                            "languageTag" to channel.languageTag,
                            "createdAt" to FieldValue.serverTimestamp(),
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    ).await()
                } catch (ce: Exception) {
                    handleFirestoreError(ce, OperationType.CREATE, chunkPath)
                }
            } catch (e: Exception) {
                handleFirestoreError(e, OperationType.WRITE, chanPath)
            }
        }
        localItem
    }

    // =========================================================================
    // 2. Two-Way Google Tasks Sync (Latest-Timestamp-Wins > 1000ms)
    // =========================================================================

    suspend fun syncGoogleTasksTwoWay(accessToken: String): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val getReq = Request.Builder()
                .url("$GOOGLE_TASKS_ENDPOINT?showCompleted=true&showHidden=true&maxResults=100")
                .addHeader("Authorization", "Bearer $accessToken")
                .get()
                .build()
            val listBody = httpClient.newCall(getReq).execute().use { resp ->
                if (!resp.isSuccessful) error("Google Tasks HTTP ${resp.code}")
                resp.body?.string().orEmpty()
            }
            val remoteItems = JSONObject(listBody.ifBlank { "{}" }).optJSONArray("items") ?: JSONArray()
            val localTasks = nexusDao.getAllTasksAndNotesSync()
                .filter { it.itemType == TaskAndNoteEntity.TYPE_TASK }
                .associateBy { it.itemId }

            var reconciled = 0
            val seenRemoteIds = HashSet<String>()
            for (i in 0 until remoteItems.length()) {
                val obj = remoteItems.optJSONObject(i) ?: continue
                val remoteId = obj.optString("id").takeIf { it.isNotBlank() } ?: continue
                val localKey = "gtask_$remoteId"
                seenRemoteIds.add(localKey)
                val title = obj.optString("title", "Untitled Task").ifBlank { "Untitled Task" }
                val notes = obj.optString("notes", "")
                val completed = obj.optString("status") == "completed"
                val remoteUpdatedMs = parseRfc3339Millis(obj.optString("updated"))
                val existingLocal = localTasks[localKey]

                if (existingLocal == null) {
                    nexusDao.upsertTaskOrNote(
                        TaskAndNoteEntity(
                            itemId = localKey,
                            itemType = TaskAndNoteEntity.TYPE_TASK,
                            title = title,
                            plainContent = notes,
                            isCompleted = completed,
                            syncStatus = "SYNCED",
                            createdAt = remoteUpdatedMs,
                            updatedAt = remoteUpdatedMs
                        )
                    )
                    reconciled++
                } else if (abs(remoteUpdatedMs - existingLocal.updatedAt) > TIMESTAMP_DELTA_TOLERANCE_MS) {
                    if (remoteUpdatedMs > existingLocal.updatedAt) {
                        nexusDao.upsertTaskOrNote(
                            existingLocal.copy(
                                title = title,
                                plainContent = notes,
                                isCompleted = completed,
                                syncStatus = "SYNCED",
                                updatedAt = remoteUpdatedMs
                            )
                        )
                    } else {
                        patchRemoteGoogleTask(accessToken, remoteId, existingLocal)
                        nexusDao.upsertTaskOrNote(existingLocal.copy(syncStatus = "SYNCED"))
                    }
                    reconciled++
                }
            }

            // Push purely local tasks upward to Google Tasks
            for ((itemId, local) in localTasks) {
                if (itemId !in seenRemoteIds && !itemId.startsWith("gtask_")) {
                    val createdRemoteId = createRemoteGoogleTask(accessToken, local)
                    if (!createdRemoteId.isNullOrBlank()) {
                        nexusDao.deleteTaskOrNoteById(itemId)
                        nexusDao.upsertTaskOrNote(
                            local.copy(
                                itemId = "gtask_$createdRemoteId",
                                syncStatus = "SYNCED"
                            )
                        )
                        reconciled++
                    }
                }
            }
            reconciled
        }
    }

    private fun createRemoteGoogleTask(accessToken: String, task: TaskAndNoteEntity): String? {
        val json = JSONObject().apply {
            put("title", task.title)
            put("notes", task.plainContent)
            put("status", if (task.isCompleted) "completed" else "needsAction")
        }
        val req = Request.Builder()
            .url(GOOGLE_TASKS_ENDPOINT)
            .addHeader("Authorization", "Bearer $accessToken")
            .post(json.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        return httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@use null
            JSONObject(resp.body?.string().orEmpty().ifBlank { "{}" }).optString("id").takeIf { it.isNotBlank() }
        }
    }

    private fun patchRemoteGoogleTask(accessToken: String, remoteId: String, task: TaskAndNoteEntity) {
        val json = JSONObject().apply {
            put("id", remoteId)
            put("title", task.title)
            put("notes", task.plainContent)
            put("status", if (task.isCompleted) "completed" else "needsAction")
        }
        val req = Request.Builder()
            .url("$GOOGLE_TASKS_ENDPOINT/$remoteId")
            .addHeader("Authorization", "Bearer $accessToken")
            .patch(json.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        httpClient.newCall(req).execute().close()
    }

    // =========================================================================
    // 3. Google Calendar Primary Event Creation
    // =========================================================================

    suspend fun createCalendarEventForTask(
        accessToken: String,
        summary: String,
        description: String,
        startEpochMs: Long = System.currentTimeMillis() + 3_600_000L,
        durationMinutes: Int = 30
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val endEpochMs = startEpochMs + (durationMinutes.coerceAtLeast(15) * 60_000L)
            val payload = JSONObject().apply {
                put("summary", summary.ifBlank { "VoxBridge Scheduled Task" })
                put("description", description)
                put("start", JSONObject().put("dateTime", formatRfc3339(startEpochMs)))
                put("end", JSONObject().put("dateTime", formatRfc3339(endEpochMs)))
            }
            val req = Request.Builder()
                .url(GOOGLE_CALENDAR_EVENTS_ENDPOINT)
                .addHeader("Authorization", "Bearer $accessToken")
                .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("Calendar API HTTP ${resp.code}")
                val body = JSONObject(resp.body?.string().orEmpty().ifBlank { "{}" })
                body.optString("htmlLink").ifBlank { body.optString("id", "created") }
            }
        }
    }

    // =========================================================================
    // 4. Encrypted Google Drive `appDataFolder` Snapshot (`voxbridge_e2ee_backup.json`)
    // =========================================================================

    suspend fun uploadEncryptedAppDataSnapshot(accessToken: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val tasks = nexusDao.getAllTasksAndNotesSync()
            val arr = JSONArray()
            tasks.forEach { item ->
                arr.put(
                    JSONObject().apply {
                        put("itemId", item.itemId)
                        put("itemType", item.itemType)
                        put("title", item.title)
                        put("plainContent", item.plainContent)
                        put("isCompleted", item.isCompleted)
                        put("priority", item.priority)
                        put("updatedAt", item.updatedAt)
                    }
                )
            }
            val rawJsonBytes = JSONObject()
                .put("schema", "voxbridge_v1_3_appdata")
                .put("exportedAt", System.currentTimeMillis())
                .put("items", arr)
                .toString()
                .toByteArray(StandardCharsets.UTF_8)

            val encrypted = VoxCryptoVaultManager.compressAndEncryptChunk(
                context = context,
                channelId = "drive_appdata_backup",
                rawBytes = rawJsonBytes
            )
            val envelopeJson = JSONObject()
                .put("version", "VXB_APPDATA_V1")
                .put("dekFingerprint", VoxCryptoVaultManager.getDekFingerprintHex(context))
                .put("ivB64", encrypted.ivB64)
                .put("compressedCipherB64", encrypted.compressedCipherB64)
                .put("rawByteCount", encrypted.rawByteCount)
                .toString()

            val boundary = "voxbridge_boundary_${UUID.randomUUID().toString().take(8)}"
            val metadataJson = JSONObject()
                .put("name", BACKUP_FILENAME)
                .put("parents", JSONArray().put("appDataFolder"))
                .toString()
            val multipartBody = buildString {
                append("--$boundary\r\n")
                append("Content-Type: application/json; charset=UTF-8\r\n\r\n")
                append(metadataJson).append("\r\n")
                append("--$boundary\r\n")
                append("Content-Type: application/json\r\n\r\n")
                append(envelopeJson).append("\r\n")
                append("--$boundary--")
            }

            val req = Request.Builder()
                .url(DRIVE_UPLOAD_ENDPOINT)
                .addHeader("Authorization", "Bearer $accessToken")
                .post(multipartBody.toRequestBody("multipart/related; boundary=$boundary".toMediaType()))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("Drive appDataFolder HTTP ${resp.code}")
                val id = JSONObject(resp.body?.string().orEmpty().ifBlank { "{}" }).optString("id", BACKUP_FILENAME)
                id
            }
        }
    }

    suspend fun restoreEncryptedAppDataSnapshot(accessToken: String): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val listUrl = "$DRIVE_FILES_ENDPOINT?spaces=appDataFolder&q=name%3D'$BACKUP_FILENAME'&orderBy=modifiedTime%20desc&pageSize=1"
            val listReq = Request.Builder()
                .url(listUrl)
                .addHeader("Authorization", "Bearer $accessToken")
                .get()
                .build()
            val fileId = httpClient.newCall(listReq).execute().use { resp ->
                if (!resp.isSuccessful) error("Drive list HTTP ${resp.code}")
                val files = JSONObject(resp.body?.string().orEmpty().ifBlank { "{}" }).optJSONArray("files")
                files?.optJSONObject(0)?.optString("id").orEmpty()
            }
            if (fileId.isBlank()) return@runCatching 0

            val dlReq = Request.Builder()
                .url("$DRIVE_FILES_ENDPOINT/$fileId?alt=media")
                .addHeader("Authorization", "Bearer $accessToken")
                .get()
                .build()
            val rawEnvelope = httpClient.newCall(dlReq).execute().use { resp ->
                if (!resp.isSuccessful) error("Drive media HTTP ${resp.code}")
                resp.body?.string().orEmpty()
            }
            val envObj = JSONObject(rawEnvelope)
            val plainBytes = VoxCryptoVaultManager.decryptAndDecompressChunk(
                context = context,
                channelId = "drive_appdata_backup",
                ivB64 = envObj.getString("ivB64"),
                compressedCipherB64 = envObj.getString("compressedCipherB64")
            )
            val root = JSONObject(String(plainBytes, StandardCharsets.UTF_8))
            val arr = root.optJSONArray("items") ?: JSONArray()
            var restored = 0
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val id = item.optString("itemId").takeIf { it.isNotBlank() } ?: continue
                nexusDao.upsertTaskOrNote(
                    TaskAndNoteEntity(
                        itemId = id,
                        itemType = item.optString("itemType", TaskAndNoteEntity.TYPE_TASK),
                        title = item.optString("title", "Restored Task"),
                        plainContent = item.optString("plainContent", ""),
                        isCompleted = item.optBoolean("isCompleted", false),
                        priority = item.optString("priority", "NORMAL"),
                        syncStatus = "SYNCED",
                        updatedAt = item.optLong("updatedAt", System.currentTimeMillis())
                    )
                )
                restored++
            }
            restored
        }
    }

    private fun parseRfc3339Millis(raw: String): Long {
        if (raw.isBlank()) return System.currentTimeMillis()
        val patterns = listOf("yyyy-MM-dd'T'HH:mm:ss.SSSX", "yyyy-MM-dd'T'HH:mm:ssX")
        for (p in patterns) {
            runCatching {
                val sdf = SimpleDateFormat(p, Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
                sdf.parse(raw)?.time
            }.getOrNull()?.let { return it }
        }
        return System.currentTimeMillis()
    }

    private fun formatRfc3339(epochMs: Long): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        return sdf.format(Date(epochMs))
    }
}
