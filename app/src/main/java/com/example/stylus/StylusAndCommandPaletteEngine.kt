package com.example.stylus

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.net.Uri
import androidx.core.content.FileProvider
import com.example.data.model.ChatSession
import com.example.nexus.data.WorkspaceFileEntity
import com.example.profile.HardwareProfileOptimizerAndSyncManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.FileOutputStream
import java.util.Locale

enum class StylusQuickAction(val label: String, val description: String) {
    TOGGLE_DICTATION("Dictate", "Start or stop live voice dictation"),
    VOICE_BOOKMARK("Bookmark Turn", "Pin the latest chat turn as a Voice Bookmark"),
    RELOAD_LAST_TURN("Replay TTS", "Read aloud the most recent assistant reply"),
    OPEN_INK_CANVAS("Ink Sketch", "Open S-Pen / Stylus Ink-to-Prompt annotation canvas");

    companion object {
        fun fromName(raw: String?): StylusQuickAction =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: OPEN_INK_CANVAS
    }
}

data class InkPoint(
    val x: Float,
    val y: Float,
    val pressure: Float = 1.0f
)

data class InkStroke(
    val points: List<InkPoint>,
    val colorArgb: Int = Color.parseColor("#00E5FF"),
    val strokeWidthPx: Float = 8f
)

enum class CommandPaletteActionKind(val badge: String) {
    OPEN_CHAT("Chat"),
    OPEN_NEXUS_FILE("Nexus"),
    RUN_MACRO("Macro"),
    WORKBENCH_TOOL("Tool"),
    NAVIGATION("Route")
}

data class CommandPaletteEntry(
    val id: String,
    val title: String,
    val subtitle: String,
    val kind: CommandPaletteActionKind,
    val keywords: String = "",
    val targetChatId: Long? = null,
    val targetNexusFileId: String? = null,
    val targetMacroId: String? = null,
    val toolKey: String? = null
)

/**
 * Pillar 3: S-Pen / Stylus Ink-to-Prompt Compositor, Hardware Stylus Action Router,
 * IdeaTab Gen 2 Dual-Pane Split Controller, and `Ctrl+K` / `Cmd+K` Spotlight Command Palette Engine.
 */
object StylusAndCommandPaletteEngine {
    private const val PREFS_NAME = "gemi_stylus_workbench_prefs_v70"
    private const val KEY_PRIMARY_STYLUS_ACTION = "primary_stylus_action"
    private const val KEY_DUAL_PANE_SPLIT_ENABLED = "ideatab_dual_pane_split_enabled"

    private val _primaryStylusAction = MutableStateFlow(StylusQuickAction.TOGGLE_DICTATION)
    val primaryStylusAction: StateFlow<StylusQuickAction> = _primaryStylusAction.asStateFlow()

    private val _isStylusToolbarExpanded = MutableStateFlow(false)
    val isStylusToolbarExpanded: StateFlow<Boolean> = _isStylusToolbarExpanded.asStateFlow()

    private val _isInkCanvasOpen = MutableStateFlow(false)
    val isInkCanvasOpen: StateFlow<Boolean> = _isInkCanvasOpen.asStateFlow()

    private val _isCommandPaletteOpen = MutableStateFlow(false)
    val isCommandPaletteOpen: StateFlow<Boolean> = _isCommandPaletteOpen.asStateFlow()

    private val _isIdeaTabDualPaneEnabled = MutableStateFlow(false)
    val isIdeaTabDualPaneEnabled: StateFlow<Boolean> = _isIdeaTabDualPaneEnabled.asStateFlow()

    fun ensureInitialized(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        _primaryStylusAction.value = StylusQuickAction.fromName(
            prefs.getString(KEY_PRIMARY_STYLUS_ACTION, StylusQuickAction.TOGGLE_DICTATION.name)
        )
        val defaultSplit = HardwareProfileOptimizerAndSyncManager.activeEnvelope.value
            .activeParameters.enableLandscapeTwoPane
        _isIdeaTabDualPaneEnabled.value = prefs.getBoolean(KEY_DUAL_PANE_SPLIT_ENABLED, defaultSplit)
    }

    fun setPrimaryStylusAction(context: Context, action: StylusQuickAction) {
        _primaryStylusAction.value = action
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_PRIMARY_STYLUS_ACTION, action.name)
            .apply()
    }

    fun setStylusToolbarExpanded(expanded: Boolean) {
        _isStylusToolbarExpanded.value = expanded
    }

    fun openInkCanvas() {
        _isInkCanvasOpen.value = true
    }

    fun closeInkCanvas() {
        _isInkCanvasOpen.value = false
    }

    fun openCommandPalette() {
        _isCommandPaletteOpen.value = true
    }

    fun closeCommandPalette() {
        _isCommandPaletteOpen.value = false
    }

    fun toggleCommandPalette() {
        _isCommandPaletteOpen.value = !_isCommandPaletteOpen.value
    }

    fun setIdeaTabDualPaneEnabled(context: Context, enabled: Boolean) {
        _isIdeaTabDualPaneEnabled.value = enabled
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_DUAL_PANE_SPLIT_ENABLED, enabled)
            .apply()
    }

    fun toggleIdeaTabDualPane(context: Context): Boolean {
        val next = !_isIdeaTabDualPaneEnabled.value
        setIdeaTabDualPaneEnabled(context, next)
        return next
    }

    /**
     * Composites freehand S-Pen / Stylus ink strokes onto either a dark workbench canvas
     * or an optional background screenshot/image, scaling coordinates cleanly.
     */
    fun compositeInkStrokesOntoBitmap(
        strokes: List<InkStroke>,
        canvasWidthPx: Int,
        canvasHeightPx: Int,
        baseBitmap: Bitmap? = null,
        backgroundColorArgb: Int = Color.parseColor("#0B1120")
    ): Bitmap {
        val safeW = canvasWidthPx.coerceIn(64, 2048)
        val safeH = canvasHeightPx.coerceIn(64, 2048)
        val out = Bitmap.createBitmap(safeW, safeH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        if (baseBitmap != null) {
            val scaledBg = Bitmap.createScaledBitmap(baseBitmap, safeW, safeH, true)
            canvas.drawBitmap(scaledBg, 0f, 0f, null)
        } else {
            canvas.drawColor(backgroundColorArgb)
        }

        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        for (stroke in strokes) {
            val pts = stroke.points
            if (pts.isEmpty()) continue
            val avgPressure = pts.map { it.pressure.coerceIn(0.25f, 1.8f) }.average().toFloat()
            paint.color = stroke.colorArgb
            paint.strokeWidth = (stroke.strokeWidthPx * avgPressure).coerceIn(2f, 42f)

            if (pts.size == 1) {
                canvas.drawPoint(pts[0].x, pts[0].y, paint)
            } else {
                val path = Path()
                path.moveTo(pts[0].x, pts[0].y)
                for (i in 1 until pts.size) {
                    val prev = pts[i - 1]
                    val curr = pts[i]
                    val midX = (prev.x + curr.x) * 0.5f
                    val midY = (prev.y + curr.y) * 0.5f
                    path.quadTo(prev.x, prev.y, midX, midY)
                }
                val last = pts.last()
                path.lineTo(last.x, last.y)
                canvas.drawPath(path, paint)
            }
        }
        return out
    }

    /**
     * Writes the composited ink PNG into `cacheDir/exports/` (covered by `@xml/file_paths`)
     * and returns a grantable `content://` URI via `${applicationId}.fileprovider`.
     */
    fun exportAnnotatedBitmapToUri(context: Context, bitmap: Bitmap): Uri {
        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        val file = File(dir, "gemi_spen_ink_${System.currentTimeMillis()}.png")
        FileOutputStream(file).use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 95, out)
            out.flush()
        }
        return FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file
        )
    }

    fun buildAndFilterCommandPalette(
        query: String,
        chats: List<ChatSession>,
        nexusFiles: List<WorkspaceFileEntity>,
        macroTitlesAndIds: List<Pair<String, String>> = emptyList(),
        isDualPaneActive: Boolean = false
    ): List<CommandPaletteEntry> {
        val builtInTools = listOf(
            CommandPaletteEntry(
                id = "tool_live_vision",
                title = "Open Gemini Live Voice & Camera Studio",
                subtitle = "Real-time CameraX preview, spoken barge-in & Snap to Nexus Note",
                kind = CommandPaletteActionKind.WORKBENCH_TOOL,
                keywords = "live camera vision multimodal barge in snap photo video",
                toolKey = "LIVE_STUDIO"
            ),
            CommandPaletteEntry(
                id = "tool_briefing",
                title = "Play Spoken Calendar & Gmail Briefing",
                subtitle = "Google Calendar agenda + unread Gmail digest & dictated reply drafts",
                kind = CommandPaletteActionKind.WORKBENCH_TOOL,
                keywords = "calendar gmail email schedule briefing morning agenda oauth",
                toolKey = "WORKSPACE_BRIEFING"
            ),
            CommandPaletteEntry(
                id = "tool_semantic_rag",
                title = "Search Workbench Memory (Hybrid Semantic + BM25 RAG)",
                subtitle = "Jump directly to cited chat turns and Nexus Markdown notes",
                kind = CommandPaletteActionKind.WORKBENCH_TOOL,
                keywords = "rag semantic search memory citations bm25 vector",
                toolKey = "SEMANTIC_RAG"
            ),
            CommandPaletteEntry(
                id = "tool_ink_canvas",
                title = "Open S-Pen / Stylus Ink-to-Prompt Canvas",
                subtitle = "Sketch diagrams or circle screenshots and attach directly to Gemini",
                kind = CommandPaletteActionKind.WORKBENCH_TOOL,
                keywords = "spen stylus draw sketch ink annotate note 20 ideatab",
                toolKey = "INK_CANVAS"
            ),
            CommandPaletteEntry(
                id = "tool_e2ee_clipboard",
                title = "Open E2EE Universal Clipboard & Handoff",
                subtitle = "AES-256-GCM encrypted snippets between Note 20 5G and IdeaTab Gen 2",
                kind = CommandPaletteActionKind.WORKBENCH_TOOL,
                keywords = "clipboard handoff continuity e2ee voxbridge copy paste sync",
                toolKey = "E2EE_CLIPBOARD"
            ),
            CommandPaletteEntry(
                id = "tool_voice_macros",
                title = "Run or Edit Chained Voice Macros",
                subtitle = "Multi-step routines (Briefing -> Summarize -> Export -> Charging Flush)",
                kind = CommandPaletteActionKind.WORKBENCH_TOOL,
                keywords = "voice macro routine workflow chain automation",
                toolKey = "VOICE_MACROS"
            ),
            CommandPaletteEntry(
                id = "tool_conflict_merge",
                title = "Sync Conflict AI Diff & Smart Merge",
                subtitle = "Compare divergent Local vs. Cloud edits and synthesize with Gemini",
                kind = CommandPaletteActionKind.WORKBENCH_TOOL,
                keywords = "conflict merge diff sync cloud local resolve",
                toolKey = "CONFLICT_RESOLVER"
            ),
            CommandPaletteEntry(
                id = "tool_dual_pane_toggle",
                title = if (isDualPaneActive) "Disable Dual-Pane Chat + Nexus Split" else "Enable Dual-Pane Chat + Nexus Split",
                subtitle = "Side-by-side live Chat and Nexus Markdown editor on IdeaTab Gen 2 / Landscape",
                kind = CommandPaletteActionKind.WORKBENCH_TOOL,
                keywords = "dual pane split screen tablet ideatab nexus side by side",
                toolKey = "TOGGLE_DUAL_PANE"
            ),
            CommandPaletteEntry(
                id = "nav_settings",
                title = "Open App & Audio Settings",
                subtitle = "Voice output, charging flush, palettes & diagnostics",
                kind = CommandPaletteActionKind.NAVIGATION,
                keywords = "settings preferences audio sync",
                toolKey = "NAV_SETTINGS"
            ),
            CommandPaletteEntry(
                id = "nav_wake_settings",
                title = "Open Wake Word & Sensitivity Studio",
                subtitle = "Custom wake phrases, calibration & 4-slot acoustic vault",
                kind = CommandPaletteActionKind.NAVIGATION,
                keywords = "wake word sensitivity calibration acoustic",
                toolKey = "NAV_WAKE"
            )
        )

        val macroEntries = macroTitlesAndIds.map { (id, title) ->
            CommandPaletteEntry(
                id = "macro_$id",
                title = "Run Macro: $title",
                subtitle = "Execute multi-step workbench routine",
                kind = CommandPaletteActionKind.RUN_MACRO,
                keywords = "macro routine $title",
                targetMacroId = id
            )
        }

        val chatEntries = chats.take(40).map { chat ->
            CommandPaletteEntry(
                id = "chat_${chat.id}",
                title = chat.title,
                subtitle = "Wake: \"${chat.wakeWord}\" • ${chat.category}",
                kind = CommandPaletteActionKind.OPEN_CHAT,
                keywords = "${chat.title} ${chat.wakeWord} ${chat.category}",
                targetChatId = chat.id
            )
        }

        val fileEntries = nexusFiles.take(40).map { file ->
            CommandPaletteEntry(
                id = "nexus_${file.id}",
                title = file.name,
                subtitle = "Nexus ${file.format.uppercase(Locale.US)} • ${file.content.length} chars",
                kind = CommandPaletteActionKind.OPEN_NEXUS_FILE,
                keywords = "${file.name} ${file.tagsCsv} ${file.format}",
                targetNexusFileId = file.id
            )
        }

        val all = builtInTools + macroEntries + chatEntries + fileEntries
        val q = query.trim().lowercase(Locale.US)
        if (q.isEmpty()) return all.take(25)

        val tokens = q.split(Regex("\\s+")).filter { it.isNotEmpty() }
        return all.mapNotNull { entry ->
            val hayTitle = entry.title.lowercase(Locale.US)
            val hayAll = "$hayTitle ${entry.subtitle.lowercase(Locale.US)} ${entry.keywords.lowercase(Locale.US)}"
            if (!tokens.all { hayAll.contains(it) }) return@mapNotNull null
            var score = 10
            if (hayTitle.startsWith(q)) score += 50
            else if (hayTitle.contains(q)) score += 25
            if (entry.kind == CommandPaletteActionKind.WORKBENCH_TOOL) score += 5
            entry to score
        }
            .sortedByDescending { it.second }
            .map { it.first }
            .take(30)
    }
}
