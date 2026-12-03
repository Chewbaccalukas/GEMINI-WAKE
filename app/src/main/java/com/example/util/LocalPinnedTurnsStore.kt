package com.example.util

import android.content.Context
import android.util.Log
import com.example.R
import com.example.data.model.ChatMessage
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale

/**
 * Durable on-device record for a pinned conversation turn saved in
 * `context.filesDir/local_state/pinned_turns.json`.
 */
data class PinnedTurnRecord(
    val id: Long,
    val chatId: Long,
    val role: String,
    val originalText: String,
    val editedText: String? = null,
    val timestamp: Long,
    val isPinned: Boolean = true
) {
    val effectiveText: String
        get() = editedText?.trim()?.takeIf { it.isNotBlank() } ?: originalText

    val hasEditedNote: Boolean
        get() = !editedText.isNullOrBlank() && editedText.trim() != originalText.trim()

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("chatId", chatId)
        put("role", role)
        put("originalText", originalText)
        put("editedText", editedText ?: "")
        put("timestamp", timestamp)
        put("isPinned", isPinned)
    }

    fun toFirestoreMap(): Map<String, Any> = hashMapOf(
        "id" to id,
        "chatId" to chatId,
        "role" to role,
        "originalText" to originalText.take(24_000),
        "editedText" to (editedText ?: "").take(24_000),
        "timestamp" to timestamp,
        "isPinned" to isPinned
    )

    companion object {
        fun fromJson(obj: JSONObject): PinnedTurnRecord? {
            val id = obj.optLong("id", 0L)
            if (id <= 0L) return null
            val chatId = obj.optLong("chatId", 0L)
            val rawRole = obj.optString("role", "gemini").trim().lowercase(Locale.US)
            val role = if (rawRole == "user") "user" else "gemini"
            val originalText = obj.optString("originalText", "")
            val rawEdited = obj.optString("editedText", "").trim().takeIf { it.isNotBlank() }
            val timestamp = obj.optLong("timestamp", 0L)
            val isPinned = obj.optBoolean("isPinned", true)
            return PinnedTurnRecord(
                id = id,
                chatId = chatId,
                role = role,
                originalText = originalText,
                editedText = rawEdited,
                timestamp = timestamp,
                isPinned = isPinned
            )
        }
    }
}

/**
 * Atomic, 100% on-device persistence for pinned turns (`context.filesDir/local_state/pinned_turns.json`).
 *
 * Standing invariants:
 * - Reads and writes execute strictly against local flash storage using `.tmp` write + atomic rename.
 * - Never blocks on network, Firebase Auth, or Firestore; `PERMISSION_DENIED` or expired tokens
 *   never prevent reading, pinning, editing, inserting, or unpinning turns.
 * - Optional one-way background Firestore mirror may back up pins asynchronously when signed in,
 *   but NEVER overwrites or wipes `pinned_turns.json`.
 */
object LocalPinnedTurnsStore {
    private const val TAG = "LocalPinnedTurnsStore"
    private const val DIR_NAME = "local_state"
    private const val FILE_NAME = "pinned_turns.json"
    private const val TMP_FILE_NAME = "pinned_turns.json.tmp"
    private const val FIRESTORE_SUBCOLLECTION = "local_state"
    private const val FIRESTORE_DOC_ID = "pinned_turns"
    private const val MAX_PROMPT_CONTEXT_CHARS = 10_000

    private val ioLock = Any()
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _pinnedTurns = MutableStateFlow<List<PinnedTurnRecord>>(emptyList())
    val pinnedTurns: StateFlow<List<PinnedTurnRecord>> = _pinnedTurns.asStateFlow()

    @Volatile
    private var loadedFromDisk = false

    fun resolveStorageFile(context: Context): File {
        val appCtx = context.applicationContext ?: context
        return File(File(appCtx.filesDir, DIR_NAME), FILE_NAME)
    }

    /**
     * Synchronously loads `pinned_turns.json` from local flash storage with zero network/Auth calls.
     */
    fun ensureLoadedSynchronously(context: Context): List<PinnedTurnRecord> {
        val appCtx = context.applicationContext ?: context
        synchronized(ioLock) {
            if (loadedFromDisk) {
                return _pinnedTurns.value
            }
            val file = resolveStorageFile(appCtx)
            val loaded = if (file.exists() && file.length() > 0L) {
                parseJsonArraySafely(runCatching { file.readText(Charsets.UTF_8) }.getOrNull())
            } else {
                emptyList()
            }
            val normalized = loaded.filter { it.isPinned && it.id > 0L }
                .distinctBy { it.id }
                .sortedWith(compareByDescending<PinnedTurnRecord> { it.timestamp }.thenByDescending { it.id })
            _pinnedTurns.value = normalized
            loadedFromDisk = true
            syncLegacyPinnedIdsLocked(appCtx, normalized)
            return normalized
        }
    }

    fun getActivePinsForChat(context: Context, chatId: Long): List<PinnedTurnRecord> {
        if (chatId <= 0L) return emptyList()
        return ensureLoadedSynchronously(context)
            .filter { it.isPinned && it.chatId == chatId }
            .sortedWith(compareBy<PinnedTurnRecord> { it.timestamp }.thenBy { it.id })
    }

    fun getAllActivePins(context: Context): List<PinnedTurnRecord> {
        return ensureLoadedSynchronously(context).filter { it.isPinned }
    }

    fun isMessagePinned(context: Context, messageId: Long): Boolean {
        if (messageId <= 0L) return false
        return ensureLoadedSynchronously(context).any { it.isPinned && it.id == messageId }
    }

    fun pinMessage(context: Context, message: ChatMessage): PinnedTurnRecord? {
        if (message.id <= 0L) return null
        val text = message.sanitizedTextContent.ifBlank {
            message.attachmentName?.trim()?.takeIf { it.isNotBlank() }?.let { "[Attachment: $it]" }.orEmpty()
        }.trim()
        if (text.isBlank()) return null
        val role = if (message.sender.equals("user", ignoreCase = true)) "user" else "gemini"
        return pinTurn(
            context = context,
            id = message.id,
            chatId = message.chatId,
            role = role,
            originalText = text,
            timestamp = message.timestamp.coerceAtLeast(System.currentTimeMillis())
        )
    }

    fun pinTurn(
        context: Context,
        id: Long,
        chatId: Long,
        role: String,
        originalText: String,
        timestamp: Long,
        editedText: String? = null
    ): PinnedTurnRecord {
        val appCtx = context.applicationContext ?: context
        val cleanRole = if (role.equals("user", ignoreCase = true)) "user" else "gemini"
        val cleanOriginal = originalText.trim()
        val cleanEdited = editedText?.trim()?.takeIf { it.isNotBlank() }
        val updatedList = synchronized(ioLock) {
            ensureLoadedSynchronously(appCtx)
            val existing = _pinnedTurns.value.firstOrNull { it.id == id }
            val record = PinnedTurnRecord(
                id = id,
                chatId = chatId,
                role = cleanRole,
                originalText = cleanOriginal.ifBlank { existing?.originalText.orEmpty() },
                editedText = cleanEdited ?: existing?.editedText,
                timestamp = timestamp.coerceAtLeast(1L),
                isPinned = true
            )
            val next = (listOf(record) + _pinnedTurns.value.filterNot { it.id == id })
                .sortedWith(compareByDescending<PinnedTurnRecord> { it.timestamp }.thenByDescending { it.id })
            _pinnedTurns.value = next
            writeAtomicallyLocked(appCtx, next)
            syncLegacyPinnedIdsLocked(appCtx, next)
            next
        }
        mirrorToFirestoreBackupNonBlocking(appCtx, updatedList)
        return updatedList.first { it.id == id }
    }

    fun unpinTurn(context: Context, id: Long): Boolean {
        if (id <= 0L) return false
        val appCtx = context.applicationContext ?: context
        val updatedList = synchronized(ioLock) {
            ensureLoadedSynchronously(appCtx)
            val next = _pinnedTurns.value.filterNot { it.id == id }
            _pinnedTurns.value = next
            writeAtomicallyLocked(appCtx, next)
            syncLegacyPinnedIdsLocked(appCtx, next)
            next
        }
        mirrorToFirestoreBackupNonBlocking(appCtx, updatedList)
        return false
    }

    fun togglePinMessage(context: Context, message: ChatMessage): Boolean {
        if (message.id <= 0L) return false
        return if (isMessagePinned(context, message.id)) {
            unpinTurn(context, message.id)
            false
        } else {
            pinMessage(context, message) != null
        }
    }

    fun updateEditedText(context: Context, id: Long, newEditedText: String): PinnedTurnRecord? {
        if (id <= 0L) return null
        val appCtx = context.applicationContext ?: context
        val trimmed = newEditedText.trim()
        var result: PinnedTurnRecord? = null
        val updatedList = synchronized(ioLock) {
            ensureLoadedSynchronously(appCtx)
            val next = _pinnedTurns.value.map { item ->
                if (item.id == id) {
                    val cleanEdited = when {
                        trimmed.isBlank() -> null
                        trimmed == item.originalText.trim() -> null
                        else -> trimmed
                    }
                    item.copy(editedText = cleanEdited).also { result = it }
                } else {
                    item
                }
            }
            _pinnedTurns.value = next
            writeAtomicallyLocked(appCtx, next)
            next
        }
        if (result != null) {
            mirrorToFirestoreBackupNonBlocking(appCtx, updatedList)
        }
        return result
    }

    /**
     * Hydrates any legacy ID-only pins (from `AppSettingsManager.pinnedMessageIds`) that have not yet
     * been persisted with full text payloads in `pinned_turns.json`.
     */
    fun seedMissingLegacyPinsFromMessages(
        context: Context,
        legacyPinnedIds: Set<Long>,
        messages: List<ChatMessage>
    ) {
        if (legacyPinnedIds.isEmpty() || messages.isEmpty()) return
        val appCtx = context.applicationContext ?: context
        val candidates = messages.filter { it.id > 0L && it.id in legacyPinnedIds && !it.isDeleted }
        if (candidates.isEmpty()) return

        var changed = false
        val updatedList = synchronized(ioLock) {
            ensureLoadedSynchronously(appCtx)
            val existingIds = _pinnedTurns.value.mapTo(HashSet()) { it.id }
            val missingRecords = candidates.mapNotNull { msg ->
                if (msg.id in existingIds) return@mapNotNull null
                val text = msg.sanitizedTextContent.ifBlank {
                    msg.attachmentName?.trim()?.takeIf { it.isNotBlank() }?.let { "[Attachment: $it]" }.orEmpty()
                }.trim()
                if (text.isBlank()) return@mapNotNull null
                val role = if (msg.sender.equals("user", ignoreCase = true)) "user" else "gemini"
                PinnedTurnRecord(
                    id = msg.id,
                    chatId = msg.chatId,
                    role = role,
                    originalText = text,
                    editedText = null,
                    timestamp = msg.timestamp.coerceAtLeast(1L),
                    isPinned = true
                )
            }
            if (missingRecords.isEmpty()) {
                _pinnedTurns.value
            } else {
                changed = true
                val next = (_pinnedTurns.value + missingRecords)
                    .distinctBy { it.id }
                    .sortedWith(compareByDescending<PinnedTurnRecord> { it.timestamp }.thenByDescending { it.id })
                _pinnedTurns.value = next
                writeAtomicallyLocked(appCtx, next)
                syncLegacyPinnedIdsLocked(appCtx, next)
                next
            }
        }
        if (changed) {
            mirrorToFirestoreBackupNonBlocking(appCtx, updatedList)
        }
    }

    /**
     * Builds the `[PERSISTENT PINNED CONTEXT]` prompt block for [chatId], prepended to outgoing
     * Gemini requests (`editedText` if edited, else `originalText`).
     */
    fun buildPersistentPinnedContextBlock(context: Context, chatId: Long): String {
        val activeForChat = getActivePinsForChat(context, chatId)
        if (activeForChat.isEmpty()) return ""
        val sb = StringBuilder("[PERSISTENT PINNED CONTEXT]\n")
        for ((index, pin) in activeForChat.withIndex()) {
            val resolved = pin.effectiveText.trim()
            if (resolved.isBlank()) continue
            val roleLabel = if (pin.role.equals("user", ignoreCase = true)) "User" else "Gemini"
            val entry = "${index + 1}. [$roleLabel]: $resolved\n"
            if (sb.length + entry.length > MAX_PROMPT_CONTEXT_CHARS) {
                val remaining = (MAX_PROMPT_CONTEXT_CHARS - sb.length).coerceAtLeast(0)
                if (remaining > 24) {
                    sb.append(entry.take(remaining)).append("...\n")
                }
                break
            }
            sb.append(entry)
        }
        sb.append("[/PERSISTENT PINNED CONTEXT]")
        return sb.toString()
    }

    /**
     * Exports local pinned turns (optionally scoped to a specific [chatId]) as pretty JSON text
     * for single-chat `.zip` archives (`pinned_turns.json`).
     */
    fun exportPinnedTurnsJsonString(context: Context, chatId: Long? = null): String {
        val records = if (chatId != null && chatId > 0L) {
            getActivePinsForChat(context, chatId)
        } else {
            getAllActivePins(context)
        }
        val arr = JSONArray()
        records.forEach { arr.put(it.toJson()) }
        return arr.toString(2)
    }

    private fun parseJsonArraySafely(raw: String?): List<PinnedTurnRecord> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val trimmed = raw.trim()
            val array = if (trimmed.startsWith("{")) {
                JSONObject(trimmed).optJSONArray("pins") ?: JSONArray()
            } else {
                JSONArray(trimmed)
            }
            val list = ArrayList<PinnedTurnRecord>(array.length())
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                PinnedTurnRecord.fromJson(obj)?.let { list.add(it) }
            }
            list
        }.getOrDefault(emptyList())
    }

    private fun syncLegacyPinnedIdsLocked(context: Context, records: List<PinnedTurnRecord>) {
        val activeIds = records.asSequence().filter { it.isPinned && it.id > 0L }.map { it.id }.toSet()
        runCatching {
            AppSettingsManager.replacePinnedMessageIdsFromStore(context, activeIds)
        }
    }

    private fun writeAtomicallyLocked(context: Context, records: List<PinnedTurnRecord>) {
        try {
            val dir = File(context.filesDir, DIR_NAME)
            if (!dir.exists()) {
                dir.mkdirs()
            }
            val target = File(dir, FILE_NAME)
            val tmp = File(dir, TMP_FILE_NAME)
            val arr = JSONArray()
            records.forEach { arr.put(it.toJson()) }
            val payload = arr.toString(2).toByteArray(Charsets.UTF_8)
            FileOutputStream(tmp, false).use { fos ->
                fos.write(payload)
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
        } catch (t: Throwable) {
            Log.e(TAG, "Failed atomic write to pinned_turns.json: ${t.message}")
        }
    }

    /**
     * Strictly optional non-blocking one-way backup mirror. Never throws, never blocks local reads,
     * and never overwrites `pinned_turns.json` from Firestore.
     */
    private fun mirrorToFirestoreBackupNonBlocking(
        context: Context,
        records: List<PinnedTurnRecord>
    ) {
        val uid = runCatching { FirebaseAuth.getInstance().currentUser?.uid }.getOrNull()
            ?.trim()?.takeIf { it.isNotEmpty() } ?: return
        ioScope.launch {
            runCatching {
                val dbId = context.getString(R.string.firestore_database_id)
                val payload = hashMapOf(
                    "updatedAtMs" to System.currentTimeMillis(),
                    "pins" to records.take(200).map { it.toFirestoreMap() }
                )
                FirebaseFirestore.getInstance(dbId)
                    .collection("users")
                    .document(uid)
                    .collection(FIRESTORE_SUBCOLLECTION)
                    .document(FIRESTORE_DOC_ID)
                    .set(payload)
                    .await()
            }
        }
    }
}
