package com.example.util

import android.content.Context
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

enum class EdgeDockSide {
    LEFT,
    RIGHT;

    companion object {
        fun fromRaw(raw: String?): EdgeDockSide {
            return if (raw?.trim()?.equals("LEFT", ignoreCase = true) == true) LEFT else RIGHT
        }
    }
}

enum class EdgeTabActionType(val defaultLabel: String) {
    NEXUS("Nexus"),
    WORKBENCH("Workbench"),
    CATEGORIES("Categories"),
    IN_APP_BROWSER("Browser"),
    BOOKMARKS("Bookmarks"),
    PINNED_TURNS("Pinned"),
    VOICE_DIAGNOSTICS("Voice HUD"),
    URL("Web Link"),
    PROMPT("Prompt"),
    CHAT_ROUTE("Chat");

    companion object {
        fun fromRaw(raw: String?): EdgeTabActionType {
            val clean = raw?.trim()?.uppercase(Locale.US).orEmpty()
            return entries.firstOrNull { it.name == clean } ?: PROMPT
        }
    }
}

data class CustomEdgeTabItem(
    val id: String,
    val label: String,
    val actionType: EdgeTabActionType,
    val targetValue: String = "",
    val isBuiltIn: Boolean = false,
    val orderIndex: Int = 0,
    val createdAtMs: Long = System.currentTimeMillis()
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("label", label)
        put("actionType", actionType.name)
        put("targetValue", targetValue)
        put("isBuiltIn", isBuiltIn)
        put("orderIndex", orderIndex)
        put("createdAtMs", createdAtMs)
    }

    companion object {
        fun fromJson(obj: JSONObject): CustomEdgeTabItem? {
            val id = obj.optString("id", "").trim()
            if (id.isEmpty()) return null
            val actionType = EdgeTabActionType.fromRaw(obj.optString("actionType", "PROMPT"))
            val label = obj.optString("label", "").trim().ifEmpty { actionType.defaultLabel }
            return CustomEdgeTabItem(
                id = id,
                label = label.take(28),
                actionType = actionType,
                targetValue = obj.optString("targetValue", "").trim().take(2048),
                isBuiltIn = obj.optBoolean("isBuiltIn", false),
                orderIndex = obj.optInt("orderIndex", 0),
                createdAtMs = obj.optLong("createdAtMs", 0L)
            )
        }
    }
}

data class EdgeRailConfig(
    val dockSide: EdgeDockSide = EdgeDockSide.RIGHT,
    val isRailCollapsed: Boolean = false,
    val normalizedY: Float = DEFAULT_RAIL_NORM_Y,
    val tabs: List<CustomEdgeTabItem> = defaultBuiltInTabs()
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("version", 1)
        put("dockSide", dockSide.name)
        put("isRailCollapsed", isRailCollapsed)
        put("normalizedY", normalizedY.toDouble())
        val arr = JSONArray()
        tabs.sortedBy { it.orderIndex }.forEachIndexed { idx, tab ->
            arr.put(tab.copy(orderIndex = idx).toJson())
        }
        put("tabs", arr)
    }

    companion object {
        const val DEFAULT_RAIL_NORM_Y = 0.34f
        const val BUILTIN_NEXUS_ID = "builtin_nexus"
        const val BUILTIN_WORKBENCH_ID = "builtin_workbench"
        const val BUILTIN_CATEGORIES_ID = "builtin_categories"
        const val BUILTIN_BROWSER_ID = "builtin_browser"
        const val BUILTIN_PINNED_ID = "builtin_pinned"

        fun defaultBuiltInTabs(): List<CustomEdgeTabItem> = listOf(
            CustomEdgeTabItem(
                id = BUILTIN_NEXUS_ID,
                label = "Nexus",
                actionType = EdgeTabActionType.NEXUS,
                isBuiltIn = true,
                orderIndex = 0,
                createdAtMs = 1L
            ),
            CustomEdgeTabItem(
                id = BUILTIN_WORKBENCH_ID,
                label = "Workbench",
                actionType = EdgeTabActionType.WORKBENCH,
                isBuiltIn = true,
                orderIndex = 1,
                createdAtMs = 2L
            ),
            CustomEdgeTabItem(
                id = BUILTIN_CATEGORIES_ID,
                label = "Categories",
                actionType = EdgeTabActionType.CATEGORIES,
                isBuiltIn = true,
                orderIndex = 2,
                createdAtMs = 3L
            ),
            CustomEdgeTabItem(
                id = BUILTIN_BROWSER_ID,
                label = "Browser",
                actionType = EdgeTabActionType.IN_APP_BROWSER,
                targetValue = "https://www.google.com",
                isBuiltIn = true,
                orderIndex = 3,
                createdAtMs = 4L
            ),
            CustomEdgeTabItem(
                id = BUILTIN_PINNED_ID,
                label = "Pinned",
                actionType = EdgeTabActionType.PINNED_TURNS,
                isBuiltIn = true,
                orderIndex = 4,
                createdAtMs = 5L
            )
        )

        fun fromJson(obj: JSONObject): EdgeRailConfig {
            val dockSide = EdgeDockSide.fromRaw(obj.optString("dockSide", EdgeDockSide.RIGHT.name))
            val isCollapsed = obj.optBoolean("isRailCollapsed", false)
            val normY = obj.optDouble("normalizedY", DEFAULT_RAIL_NORM_Y.toDouble())
                .toFloat()
                .let { if (it.isFinite()) it.coerceIn(0f, 1f) else DEFAULT_RAIL_NORM_Y }
            val arr = obj.optJSONArray("tabs")
            val parsed = buildList {
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val item = arr.optJSONObject(i)?.let { CustomEdgeTabItem.fromJson(it) }
                        if (item != null) add(item)
                    }
                }
            }
            val defaults = defaultBuiltInTabs()
            val merged = if (parsed.isEmpty()) {
                defaults
            } else {
                val existingIds = parsed.mapTo(HashSet()) { it.id }
                val missingBuiltIns = defaults.filter { it.id !in existingIds }
                (parsed + missingBuiltIns)
                    .distinctBy { it.id }
                    .sortedBy { it.orderIndex }
                    .mapIndexed { idx, item -> item.copy(orderIndex = idx) }
            }
            return EdgeRailConfig(
                dockSide = dockSide,
                isRailCollapsed = isCollapsed,
                normalizedY = normY,
                tabs = merged
            )
        }
    }
}

/**
 * Atomic, 100% offline flash persistence for the unified dockable edge tab rail
 * (`context.filesDir/local_state/custom_edge_tabs.json`).
 *
 * Uses `.tmp` write + atomic rename (`Files.move` with `ATOMIC_MOVE` + `REPLACE_EXISTING` fallback)
 * and publishes updates through [edgeRailConfig] [StateFlow] with zero cloud/auth dependency.
 */
object LocalCustomEdgeTabsStore {
    private const val TAG = "LocalCustomEdgeTabsStore"
    private const val DIR_NAME = "local_state"
    private const val FILE_NAME = "custom_edge_tabs.json"
    private const val TMP_FILE_NAME = "custom_edge_tabs.json.tmp"

    private val ioLock = Any()
    private val _edgeRailConfig = MutableStateFlow(EdgeRailConfig())
    val edgeRailConfig: StateFlow<EdgeRailConfig> = _edgeRailConfig.asStateFlow()

    @Volatile
    private var loadedFromDisk = false

    fun resolveStorageFile(context: Context): File {
        val appCtx = context.applicationContext ?: context
        return File(File(appCtx.filesDir, DIR_NAME), FILE_NAME)
    }

    fun ensureLoadedSynchronously(context: Context): EdgeRailConfig {
        val appCtx = context.applicationContext ?: context
        synchronized(ioLock) {
            if (loadedFromDisk) return _edgeRailConfig.value
            val file = resolveStorageFile(appCtx)
            val parsed = if (file.exists() && file.length() > 0L) {
                runCatching {
                    val raw = file.readText(Charsets.UTF_8)
                    EdgeRailConfig.fromJson(JSONObject(raw))
                }.getOrElse { err ->
                    Log.w(TAG, "Failed parsing custom_edge_tabs.json; resetting defaults: ${err.message}")
                    EdgeRailConfig()
                }
            } else {
                EdgeRailConfig()
            }
            _edgeRailConfig.value = parsed
            loadedFromDisk = true
            if (!file.exists()) {
                writeAtomicallyLocked(appCtx, parsed)
            }
            return parsed
        }
    }

    fun setDockSide(context: Context, side: EdgeDockSide): EdgeRailConfig {
        return updateConfig(context) { current ->
            current.copy(dockSide = side)
        }
    }

    fun toggleDockSide(context: Context): EdgeRailConfig {
        return updateConfig(context) { current ->
            val next = if (current.dockSide == EdgeDockSide.RIGHT) EdgeDockSide.LEFT else EdgeDockSide.RIGHT
            current.copy(dockSide = next)
        }
    }

    fun setRailCollapsed(context: Context, collapsed: Boolean): EdgeRailConfig {
        return updateConfig(context) { current ->
            current.copy(isRailCollapsed = collapsed)
        }
    }

    fun setNormalizedY(context: Context, normY: Float): EdgeRailConfig {
        val clamped = if (normY.isFinite()) normY.coerceIn(0f, 1f) else EdgeRailConfig.DEFAULT_RAIL_NORM_Y
        return updateConfig(context) { current ->
            current.copy(normalizedY = clamped)
        }
    }

    fun resetNormalizedY(context: Context): EdgeRailConfig {
        return setNormalizedY(context, EdgeRailConfig.DEFAULT_RAIL_NORM_Y)
    }

    fun addCustomTab(
        context: Context,
        label: String,
        actionType: EdgeTabActionType,
        targetValue: String = ""
    ): CustomEdgeTabItem? {
        val cleanLabel = label.trim().ifEmpty { actionType.defaultLabel }.take(28)
        val cleanTarget = targetValue.trim().take(2048)
        if (actionType == EdgeTabActionType.URL) {
            val normalizedUrl = InAppBrowserLauncher.normalizeHttpUrlOrNull(cleanTarget) ?: return null
            val created = CustomEdgeTabItem(
                id = "custom_${UUID.randomUUID().toString().take(8)}",
                label = cleanLabel,
                actionType = actionType,
                targetValue = normalizedUrl,
                isBuiltIn = false,
                orderIndex = _edgeRailConfig.value.tabs.size,
                createdAtMs = System.currentTimeMillis()
            )
            updateConfig(context) { current ->
                val updated = (current.tabs + created).mapIndexed { idx, item -> item.copy(orderIndex = idx) }
                current.copy(tabs = updated, isRailCollapsed = false)
            }
            return created
        }
        val created = CustomEdgeTabItem(
            id = "custom_${UUID.randomUUID().toString().take(8)}",
            label = cleanLabel,
            actionType = actionType,
            targetValue = cleanTarget,
            isBuiltIn = false,
            orderIndex = _edgeRailConfig.value.tabs.size,
            createdAtMs = System.currentTimeMillis()
        )
        updateConfig(context) { current ->
            val updated = (current.tabs + created).mapIndexed { idx, item -> item.copy(orderIndex = idx) }
            current.copy(tabs = updated, isRailCollapsed = false)
        }
        return created
    }

    fun renameTab(context: Context, tabId: String, newLabel: String): EdgeRailConfig {
        val clean = newLabel.trim().take(28)
        if (clean.isEmpty()) return ensureLoadedSynchronously(context)
        return updateConfig(context) { current ->
            val updated = current.tabs.map { tab ->
                if (tab.id == tabId) tab.copy(label = clean) else tab
            }
            current.copy(tabs = updated)
        }
    }

    fun moveTab(context: Context, tabId: String, delta: Int): EdgeRailConfig {
        if (delta == 0) return ensureLoadedSynchronously(context)
        return updateConfig(context) { current ->
            val sorted = current.tabs.sortedBy { it.orderIndex }.toMutableList()
            val idx = sorted.indexOfFirst { it.id == tabId }
            if (idx < 0) return@updateConfig current
            val targetIdx = (idx + delta).coerceIn(0, sorted.lastIndex)
            if (targetIdx == idx) return@updateConfig current
            val moved = sorted.removeAt(idx)
            sorted.add(targetIdx, moved)
            current.copy(tabs = sorted.mapIndexed { i, t -> t.copy(orderIndex = i) })
        }
    }

    fun removeTab(context: Context, tabId: String): EdgeRailConfig {
        return updateConfig(context) { current ->
            val target = current.tabs.firstOrNull { it.id == tabId } ?: return@updateConfig current
            if (target.isBuiltIn) {
                return@updateConfig current
            }
            val updated = current.tabs
                .filterNot { it.id == tabId }
                .sortedBy { it.orderIndex }
                .mapIndexed { i, t -> t.copy(orderIndex = i) }
            current.copy(tabs = updated)
        }
    }

    private inline fun updateConfig(
        context: Context,
        transform: (EdgeRailConfig) -> EdgeRailConfig
    ): EdgeRailConfig {
        val appCtx = context.applicationContext ?: context
        synchronized(ioLock) {
            val base = ensureLoadedSynchronously(appCtx)
            val next = transform(base)
            _edgeRailConfig.value = next
            writeAtomicallyLocked(appCtx, next)
            return next
        }
    }

    private fun writeAtomicallyLocked(context: Context, config: EdgeRailConfig) {
        runCatching {
            val dir = File(context.filesDir, DIR_NAME)
            if (!dir.exists()) {
                dir.mkdirs()
            }
            val target = File(dir, FILE_NAME)
            val tmp = File(dir, TMP_FILE_NAME)
            val serialized = config.toJson().toString(2)
            FileOutputStream(tmp, false).use { fos ->
                fos.write(serialized.toByteArray(Charsets.UTF_8))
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
            Log.e(TAG, "Atomic write failed for custom_edge_tabs.json: ${err.message}", err)
        }
    }
}
