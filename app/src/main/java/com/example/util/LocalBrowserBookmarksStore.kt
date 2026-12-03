package com.example.util

import android.content.Context
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
import java.util.UUID

data class BrowserBookmarkRecord(
    val id: String,
    val url: String,
    val title: String,
    val chatId: Long? = null,
    val chatTitle: String? = null,
    val notes: String = "",
    val createdAtMs: Long = System.currentTimeMillis(),
    val lastVisitedAtMs: Long = System.currentTimeMillis()
) {
    val domainHost: String
        get() = runCatching { Uri.parse(url).host.orEmpty().lowercase(Locale.US) }.getOrDefault("")

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("url", url)
        put("title", title)
        put("chatId", chatId ?: -1L)
        put("chatTitle", chatTitle ?: "")
        put("notes", notes)
        put("createdAtMs", createdAtMs)
        put("lastVisitedAtMs", lastVisitedAtMs)
    }

    companion object {
        fun fromJson(obj: JSONObject): BrowserBookmarkRecord? {
            val id = obj.optString("id", "").trim()
            val rawUrl = obj.optString("url", "").trim()
            val normalizedUrl = InAppBrowserLauncher.normalizeHttpUrlOrNull(rawUrl) ?: return null
            if (id.isEmpty()) return null
            val rawChatId = obj.optLong("chatId", -1L)
            val resolvedChatId = rawChatId.takeIf { it > 0L }
            val rawChatTitle = obj.optString("chatTitle", "").trim().takeIf { it.isNotEmpty() }
            val title = obj.optString("title", "").trim().ifEmpty {
                WebLinkHistoryManager.extractDomain(normalizedUrl).ifBlank { normalizedUrl }
            }
            return BrowserBookmarkRecord(
                id = id,
                url = normalizedUrl,
                title = title,
                chatId = resolvedChatId,
                chatTitle = rawChatTitle,
                notes = obj.optString("notes", "").trim(),
                createdAtMs = obj.optLong("createdAtMs", 0L),
                lastVisitedAtMs = obj.optLong("lastVisitedAtMs", 0L)
            )
        }
    }
}

/**
 * Atomic, 100% offline flash persistence for contextual in-app WebView bookmarks
 * (`context.filesDir/local_state/browser_bookmarks.json`).
 *
 * Uses `.tmp` write + atomic rename (`Files.move` with `ATOMIC_MOVE` + `REPLACE_EXISTING` fallback)
 * and publishes updates through [bookmarks] [StateFlow] with zero cloud/auth gating.
 */
object LocalBrowserBookmarksStore {
    private const val TAG = "LocalBrowserBookmarksStore"
    private const val DIR_NAME = "local_state"
    private const val FILE_NAME = "browser_bookmarks.json"
    private const val TMP_FILE_NAME = "browser_bookmarks.json.tmp"
    private const val MAX_BOOKMARKS = 200

    private val ioLock = Any()
    private val _bookmarks = MutableStateFlow<List<BrowserBookmarkRecord>>(emptyList())
    val bookmarks: StateFlow<List<BrowserBookmarkRecord>> = _bookmarks.asStateFlow()

    @Volatile
    private var loadedFromDisk = false

    fun resolveStorageFile(context: Context): File {
        val appCtx = context.applicationContext ?: context
        return File(File(appCtx.filesDir, DIR_NAME), FILE_NAME)
    }

    fun ensureLoadedSynchronously(context: Context): List<BrowserBookmarkRecord> {
        val appCtx = context.applicationContext ?: context
        synchronized(ioLock) {
            if (loadedFromDisk) return _bookmarks.value
            val file = resolveStorageFile(appCtx)
            val loaded = if (file.exists() && file.length() > 0L) {
                parseJsonSafely(runCatching { file.readText(Charsets.UTF_8) }.getOrNull())
            } else {
                emptyList()
            }
            val normalized = loaded
                .distinctBy { normalizeKey(it.url) }
                .sortedWith(compareByDescending<BrowserBookmarkRecord> { it.lastVisitedAtMs }.thenByDescending { it.createdAtMs })
                .take(MAX_BOOKMARKS)
            _bookmarks.value = normalized
            loadedFromDisk = true
            return normalized
        }
    }

    fun isBookmarked(context: Context, rawUrl: String): Boolean {
        val normalized = InAppBrowserLauncher.normalizeHttpUrlOrNull(rawUrl) ?: return false
        val key = normalizeKey(normalized)
        return ensureLoadedSynchronously(context).any { normalizeKey(it.url) == key }
    }

    fun toggleBookmark(
        context: Context,
        rawUrl: String,
        title: String? = null,
        chatId: Long? = null,
        chatTitle: String? = null
    ): Boolean {
        val normalized = InAppBrowserLauncher.normalizeHttpUrlOrNull(rawUrl) ?: return false
        val appCtx = context.applicationContext ?: context
        synchronized(ioLock) {
            val current = ensureLoadedSynchronously(appCtx)
            val key = normalizeKey(normalized)
            val existing = current.firstOrNull { normalizeKey(it.url) == key }
            return if (existing != null) {
                val updated = current.filterNot { it.id == existing.id }
                _bookmarks.value = updated
                writeAtomicallyLocked(appCtx, updated)
                false
            } else {
                val now = System.currentTimeMillis()
                val cleanTitle = title?.trim()?.takeIf { it.isNotBlank() }
                    ?: WebLinkHistoryManager.extractDomain(normalized).ifBlank { normalized }
                val record = BrowserBookmarkRecord(
                    id = "bm_${UUID.randomUUID().toString().take(10)}",
                    url = normalized,
                    title = cleanTitle.take(140),
                    chatId = chatId?.takeIf { it > 0L },
                    chatTitle = chatTitle?.trim()?.takeIf { it.isNotBlank() },
                    createdAtMs = now,
                    lastVisitedAtMs = now
                )
                val updated = (listOf(record) + current)
                    .distinctBy { normalizeKey(it.url) }
                    .take(MAX_BOOKMARKS)
                _bookmarks.value = updated
                writeAtomicallyLocked(appCtx, updated)
                true
            }
        }
    }

    fun upsertBookmark(
        context: Context,
        rawUrl: String,
        title: String? = null,
        chatId: Long? = null,
        chatTitle: String? = null,
        notes: String? = null
    ): BrowserBookmarkRecord? {
        val normalized = InAppBrowserLauncher.normalizeHttpUrlOrNull(rawUrl) ?: return null
        val appCtx = context.applicationContext ?: context
        synchronized(ioLock) {
            val current = ensureLoadedSynchronously(appCtx)
            val key = normalizeKey(normalized)
            val existing = current.firstOrNull { normalizeKey(it.url) == key }
            val now = System.currentTimeMillis()
            val cleanTitle = title?.trim()?.takeIf { it.isNotBlank() }
                ?: existing?.title
                ?: WebLinkHistoryManager.extractDomain(normalized).ifBlank { normalized }
            val nextRecord = BrowserBookmarkRecord(
                id = existing?.id ?: "bm_${UUID.randomUUID().toString().take(10)}",
                url = normalized,
                title = cleanTitle.take(140),
                chatId = chatId?.takeIf { it > 0L } ?: existing?.chatId,
                chatTitle = chatTitle?.trim()?.takeIf { it.isNotBlank() } ?: existing?.chatTitle,
                notes = notes?.trim() ?: existing?.notes.orEmpty(),
                createdAtMs = existing?.createdAtMs ?: now,
                lastVisitedAtMs = now
            )
            val updated = (listOf(nextRecord) + current.filterNot { it.id == nextRecord.id })
                .take(MAX_BOOKMARKS)
            _bookmarks.value = updated
            writeAtomicallyLocked(appCtx, updated)
            return nextRecord
        }
    }

    fun touchVisited(context: Context, rawUrl: String) {
        val normalized = InAppBrowserLauncher.normalizeHttpUrlOrNull(rawUrl) ?: return
        val appCtx = context.applicationContext ?: context
        synchronized(ioLock) {
            val current = ensureLoadedSynchronously(appCtx)
            val key = normalizeKey(normalized)
            val existing = current.firstOrNull { normalizeKey(it.url) == key } ?: return
            val updatedRecord = existing.copy(lastVisitedAtMs = System.currentTimeMillis())
            val updated = (listOf(updatedRecord) + current.filterNot { it.id == existing.id })
                .take(MAX_BOOKMARKS)
            _bookmarks.value = updated
            writeAtomicallyLocked(appCtx, updated)
        }
    }

    fun removeBookmark(context: Context, bookmarkId: String) {
        val appCtx = context.applicationContext ?: context
        synchronized(ioLock) {
            val current = ensureLoadedSynchronously(appCtx)
            val updated = current.filterNot { it.id == bookmarkId }
            if (updated.size != current.size) {
                _bookmarks.value = updated
                writeAtomicallyLocked(appCtx, updated)
            }
        }
    }

    fun filterForScope(
        allBookmarks: List<BrowserBookmarkRecord>,
        activeChatId: Long?,
        currentChatOnly: Boolean
    ): List<BrowserBookmarkRecord> {
        if (!currentChatOnly || activeChatId == null || activeChatId <= 0L) {
            return allBookmarks
        }
        return allBookmarks.filter { it.chatId == activeChatId }
    }

    private fun normalizeKey(url: String): String {
        return url.trim().trimEnd('/').lowercase(Locale.US)
    }

    private fun parseJsonSafely(raw: String?): List<BrowserBookmarkRecord> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val trimmed = raw.trim()
            val array = if (trimmed.startsWith("{")) {
                JSONObject(trimmed).optJSONArray("bookmarks") ?: JSONArray()
            } else {
                JSONArray(trimmed)
            }
            buildList {
                for (i in 0 until array.length()) {
                    val item = array.optJSONObject(i)?.let { BrowserBookmarkRecord.fromJson(it) }
                    if (item != null) add(item)
                }
            }
        }.getOrElse { err ->
            Log.w(TAG, "Failed parsing browser_bookmarks.json: ${err.message}")
            emptyList()
        }
    }

    private fun writeAtomicallyLocked(context: Context, items: List<BrowserBookmarkRecord>) {
        runCatching {
            val dir = File(context.filesDir, DIR_NAME)
            if (!dir.exists()) {
                dir.mkdirs()
            }
            val target = File(dir, FILE_NAME)
            val tmp = File(dir, TMP_FILE_NAME)
            val root = JSONObject().apply {
                put("version", 1)
                val arr = JSONArray()
                items.forEach { arr.put(it.toJson()) }
                put("bookmarks", arr)
            }
            FileOutputStream(tmp, false).use { fos ->
                fos.write(root.toString(2).toByteArray(Charsets.UTF_8))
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
                Files.move(
                    tmp.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING
                )
            }
        }.onFailure { err ->
            Log.e(TAG, "Atomic write failed for browser_bookmarks.json: ${err.message}", err)
        }
    }
}
