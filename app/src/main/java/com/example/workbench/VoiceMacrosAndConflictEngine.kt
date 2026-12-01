package com.example.workbench

import android.content.Context
import android.util.Log
import com.example.briefing.BriefingUiState
import com.example.briefing.WorkspaceBriefingService
import com.example.data.db.AppDatabase
import com.example.nexus.data.NexusWorkspaceRepository
import com.example.sync.BackgroundChargingFlushWorker
import com.example.voice.TextToSpeechManager
import com.google.firebase.Firebase
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.generationConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

private const val TAG = "WorkbenchMacrosConflict"

enum class MacroStepType(val label: String) {
    RUN_WORKBENCH_BRIEFING("Play Calendar & Gmail Briefing"),
    SUMMARIZE_PRIORITY_CHATS("Summarize Recent Priority Chats"),
    EXPORT_NEXUS_NOTE("Save Digest to Nexus Markdown Note"),
    ARM_CHARGING_FLUSH("Arm Background Charging Flush")
}

data class VoiceMacroDefinition(
    val id: String,
    val title: String,
    val triggerPhrase: String,
    val steps: List<MacroStepType>
)

data class MacroExecutionProgress(
    val macroId: String,
    val macroTitle: String,
    val currentStepIndex: Int,
    val totalSteps: Int,
    val stepLabel: String,
    val isFinished: Boolean = false,
    val outputSummary: String = ""
)

/**
 * Pillar 5A: Chained Multi-Step Voice Macros Engine.
 * Persists user-editable multi-step routines in `filesDir/workbench_voice_macros.json`
 * (zero Room v29 schema changes) and executes them sequentially with live step telemetry.
 */
object VoiceMacroEngine {
    private const val MACROS_FILE = "workbench_voice_macros.json"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val summaryModel by lazy {
        Firebase.ai.generativeModel("gemini-3.8-flash")
    }

    private val _macros = MutableStateFlow<List<VoiceMacroDefinition>>(defaultMacros())
    val macros: StateFlow<List<VoiceMacroDefinition>> = _macros.asStateFlow()

    private val _progress = MutableStateFlow<MacroExecutionProgress?>(null)
    val progress: StateFlow<MacroExecutionProgress?> = _progress.asStateFlow()

    private var activeMacroJob: Job? = null

    fun defaultMacros(): List<VoiceMacroDefinition> = listOf(
        VoiceMacroDefinition(
            id = "macro_morning_workbench",
            title = "Morning Workbench",
            triggerPhrase = "Run Morning Workbench",
            steps = listOf(
                MacroStepType.RUN_WORKBENCH_BRIEFING,
                MacroStepType.SUMMARIZE_PRIORITY_CHATS,
                MacroStepType.ARM_CHARGING_FLUSH
            )
        ),
        VoiceMacroDefinition(
            id = "macro_end_of_day",
            title = "End of Day Wrap-Up",
            triggerPhrase = "Run End of Day",
            steps = listOf(
                MacroStepType.SUMMARIZE_PRIORITY_CHATS,
                MacroStepType.EXPORT_NEXUS_NOTE,
                MacroStepType.ARM_CHARGING_FLUSH
            )
        )
    )

    fun loadMacros(context: Context): List<VoiceMacroDefinition> {
        val file = File(context.applicationContext.filesDir, MACROS_FILE)
        if (!file.exists()) {
            val defaults = defaultMacros()
            _macros.value = defaults
            return defaults
        }
        val parsed = runCatching {
            val arr = JSONArray(file.readText())
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val stepsArr = obj.optJSONArray("steps") ?: JSONArray()
                    val steps = buildList {
                        for (s in 0 until stepsArr.length()) {
                            val raw = stepsArr.optString(s)
                            MacroStepType.entries.firstOrNull { it.name == raw }?.let { add(it) }
                        }
                    }
                    if (steps.isNotEmpty()) {
                        add(
                            VoiceMacroDefinition(
                                id = obj.optString("id", "macro_${UUID.randomUUID()}"),
                                title = obj.optString("title", "Custom Routine"),
                                triggerPhrase = obj.optString("triggerPhrase", "Run Custom Routine"),
                                steps = steps
                            )
                        )
                    }
                }
            }
        }.getOrNull().orEmpty()
        val resolved = parsed.ifEmpty { defaultMacros() }
        _macros.value = resolved
        return resolved
    }

    fun upsertMacro(context: Context, definition: VoiceMacroDefinition) {
        val current = loadMacros(context).toMutableList()
        val idx = current.indexOfFirst { it.id == definition.id }
        if (idx >= 0) current[idx] = definition else current.add(definition)
        saveMacros(context, current)
    }

    fun deleteMacro(context: Context, macroId: String) {
        val next = loadMacros(context).filterNot { it.id == macroId }
        saveMacros(context, next.ifEmpty { defaultMacros() })
    }

    private fun saveMacros(context: Context, list: List<VoiceMacroDefinition>) {
        _macros.value = list
        runCatching {
            val arr = JSONArray()
            for (m in list) {
                val stepsArr = JSONArray().apply { m.steps.forEach { put(it.name) } }
                arr.put(
                    JSONObject()
                        .put("id", m.id)
                        .put("title", m.title)
                        .put("triggerPhrase", m.triggerPhrase)
                        .put("steps", stepsArr)
                )
            }
            File(context.applicationContext.filesDir, MACROS_FILE).writeText(arr.toString())
        }
    }

    fun cancelActiveMacro() {
        activeMacroJob?.cancel()
        activeMacroJob = null
        _progress.value = null
    }

    fun runMacroAsync(context: Context, macroId: String, speakCompletion: Boolean = true) {
        val appCtx = context.applicationContext
        val macro = loadMacros(appCtx).firstOrNull { it.id == macroId } ?: return
        activeMacroJob?.cancel()
        activeMacroJob = scope.launch {
            executeMacroSuspend(appCtx, macro, speakCompletion)
        }
    }

    suspend fun executeMacroSuspend(
        context: Context,
        macro: VoiceMacroDefinition,
        speakCompletion: Boolean = false,
        stepAiOverride: (suspend (String) -> String)? = null
    ): MacroExecutionProgress = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val notes = mutableListOf<String>()
        var latestChatDigest = ""

        for ((idx, step) in macro.steps.withIndex()) {
            _progress.value = MacroExecutionProgress(
                macroId = macro.id,
                macroTitle = macro.title,
                currentStepIndex = idx + 1,
                totalSteps = macro.steps.size,
                stepLabel = step.label
            )
            when (step) {
                MacroStepType.RUN_WORKBENCH_BRIEFING -> {
                    val state = WorkspaceBriefingService.generateAndSpeakBriefing(
                        context = appCtx,
                        speakAloud = false,
                        synthesizerOverride = if (stepAiOverride != null) {
                            { evts, mails -> stepAiOverride("Events=${evts.size}, Mails=${mails.size}") }
                        } else null
                    )
                    when (state) {
                        is BriefingUiState.Ready -> notes.add("Briefing: ${state.spokenDigest}")
                        is BriefingUiState.Error -> notes.add("Briefing skipped (${state.message})")
                        else -> Unit
                    }
                }
                MacroStepType.SUMMARIZE_PRIORITY_CHATS -> {
                    val db = AppDatabase.getInstance(appCtx)
                    val chats = runCatching { db.chatDao().getAllChatsSync().take(5) }.getOrDefault(emptyList())
                    val snippet = chats.joinToString("; ") { "${it.title} (${it.category})" }
                        .ifBlank { "No active chats yet" }
                    latestChatDigest = if (stepAiOverride != null) {
                        stepAiOverride(snippet)
                    } else {
                        runCatching {
                            withTimeout(45_000L) {
                                summaryModel.generateContent(
                                    "Summarize these active workbench threads in 2 crisp sentences: $snippet"
                                ).text?.trim().orEmpty()
                            }
                        }.getOrDefault("Active threads: $snippet")
                    }
                    notes.add("Chats: $latestChatDigest")
                }
                MacroStepType.EXPORT_NEXUS_NOTE -> {
                    val db = AppDatabase.getInstance(appCtx)
                    val repo = NexusWorkspaceRepository(appCtx, db.nexusWorkspaceDao())
                    val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())
                    val content = buildString {
                        append("# ").append(macro.title).append(" • ").append(stamp).append("\n\n")
                        if (latestChatDigest.isNotBlank()) append(latestChatDigest).append("\n\n")
                        notes.forEach { n -> append("- ").append(n).append('\n') }
                    }
                    val saved = repo.saveWorkspaceFile(
                        name = "macro_${macro.id}_${System.currentTimeMillis() % 10000}.md",
                        format = "md",
                        content = content,
                        tagsCsv = "macro,routine,workbench",
                        versionSummary = "Generated by Voice Macro ${macro.title}"
                    )
                    notes.add("Saved Nexus note: ${saved.name}")
                }
                MacroStepType.ARM_CHARGING_FLUSH -> {
                    BackgroundChargingFlushWorker.ensureScheduled(
                        context = appCtx,
                        triggerImmediateWhenPending = true,
                        reason = "voice_macro_${macro.id}"
                    )
                    notes.add("Charging flush armed")
                }
            }
        }
        val finalSummary = notes.joinToString(" • ")
        val completed = MacroExecutionProgress(
            macroId = macro.id,
            macroTitle = macro.title,
            currentStepIndex = macro.steps.size,
            totalSteps = macro.steps.size,
            stepLabel = "Completed",
            isFinished = true,
            outputSummary = finalSummary
        )
        _progress.value = completed
        if (speakCompletion && finalSummary.isNotBlank()) {
            withContext(Dispatchers.Main) {
                TextToSpeechManager.getActiveInstance()?.speak("Completed ${macro.title}. $finalSummary")
            }
        }
        completed
    }
}

enum class ConflictEntityKind(val badge: String) {
    NEXUS_FILE("Nexus File"),
    CHAT_SUMMARY("Chat Summary"),
    WAKE_PHRASE("Wake Phrase")
}

data class StagedSyncConflict(
    val conflictId: String,
    val entityKind: ConflictEntityKind,
    val targetId: String,
    val title: String,
    val localDeviceLabel: String,
    val remoteDeviceLabel: String,
    val localText: String,
    val remoteText: String,
    val detectedAtMs: Long = System.currentTimeMillis(),
    val aiMergedDraft: String? = null
)

/**
 * Pillar 5B: Sync Conflict AI Diff & Smart Merge Engine.
 * Stages divergent Local vs. Cloud edits in `filesDir/workbench_sync_conflicts.json`
 * and synthesizes lossless merged output using `Firebase.ai` (`gemini-3.8-flash` + `Schema.obj`).
 */
object SyncConflictResolverEngine {
    private const val CONFLICTS_FILE = "workbench_sync_conflicts.json"

    private val mergeSchema by lazy {
        Schema.obj(
            properties = mapOf(
                "mergedText" to Schema.string(description = "Unified lossless merge preserving both Note 20 5G and IdeaTab Gen 2 edits"),
                "changeRationale" to Schema.string(description = "Brief 1-sentence explanation of how divergent lines were reconciled")
            )
        )
    }

    private val mergeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-3.8-flash",
            generationConfig = generationConfig {
                responseMimeType = "application/json"
                responseSchema = mergeSchema
            }
        )
    }

    private val _conflicts = MutableStateFlow<List<StagedSyncConflict>>(emptyList())
    val conflicts: StateFlow<List<StagedSyncConflict>> = _conflicts.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    fun loadConflicts(context: Context): List<StagedSyncConflict> {
        val file = File(context.applicationContext.filesDir, CONFLICTS_FILE)
        if (!file.exists()) {
            _conflicts.value = emptyList()
            return emptyList()
        }
        val list = runCatching {
            val arr = JSONArray(file.readText())
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val kind = ConflictEntityKind.entries.firstOrNull {
                        it.name == o.optString("entityKind")
                    } ?: ConflictEntityKind.NEXUS_FILE
                    add(
                        StagedSyncConflict(
                            conflictId = o.optString("conflictId"),
                            entityKind = kind,
                            targetId = o.optString("targetId"),
                            title = o.optString("title"),
                            localDeviceLabel = o.optString("localDeviceLabel", "Local Device"),
                            remoteDeviceLabel = o.optString("remoteDeviceLabel", "Peer Device"),
                            localText = o.optString("localText"),
                            remoteText = o.optString("remoteText"),
                            detectedAtMs = o.optLong("detectedAtMs", 0L),
                            aiMergedDraft = o.optString("aiMergedDraft").takeIf { it.isNotBlank() }
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
        _conflicts.value = list
        return list
    }

    fun stageConflict(context: Context, conflict: StagedSyncConflict) {
        if (conflict.localText.trim() == conflict.remoteText.trim()) return
        val next = loadConflicts(context)
            .filterNot { it.conflictId == conflict.conflictId } + conflict
        persistConflicts(context, next)
    }

    suspend fun generateAiSmartMerge(
        context: Context,
        conflictId: String,
        mergerOverride: (suspend (StagedSyncConflict) -> String)? = null
    ): Result<String> = withContext(Dispatchers.IO) {
        val current = loadConflicts(context)
        val target = current.firstOrNull { it.conflictId == conflictId }
            ?: return@withContext Result.failure(IllegalArgumentException("Conflict not found."))
        try {
            val merged = if (mergerOverride != null) {
                mergerOverride(target)
            } else {
                val prompt = buildString {
                    append("Merge these two divergent edits of \"").append(target.title)
                    append("\" without losing any unique facts, tasks, or headings.\n\n")
                    append("--- ").append(target.localDeviceLabel).append(" Version ---\n")
                    append(target.localText).append("\n\n")
                    append("--- ").append(target.remoteDeviceLabel).append(" Version ---\n")
                    append(target.remoteText)
                }
                val resp = withTimeout(60_000L) { mergeModel.generateContent(prompt) }
                val raw = resp.text ?: throw IllegalStateException("Empty merge response.")
                JSONObject(raw).getString("mergedText")
            }
            val updated = current.map {
                if (it.conflictId == conflictId) it.copy(aiMergedDraft = merged) else it
            }
            persistConflicts(context, updated)
            _errorMessage.value = null
            Result.success(merged)
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "AI Smart Merge timed out", e)
            _errorMessage.value = "AI Smart Merge timed out after 60s."
            Result.failure(e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "AI Smart Merge failed", e)
            _errorMessage.value = e.localizedMessage ?: "AI Smart Merge failed."
            Result.failure(e)
        }
    }

    suspend fun applyConflictResolution(
        context: Context,
        conflictId: String,
        chosenContent: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val current = loadConflicts(appCtx)
        val target = current.firstOrNull { it.conflictId == conflictId }
            ?: return@withContext Result.failure(IllegalArgumentException("Conflict not found."))
        return@withContext runCatching {
            if (target.entityKind == ConflictEntityKind.NEXUS_FILE) {
                val db = AppDatabase.getInstance(appCtx)
                val repo = NexusWorkspaceRepository(appCtx, db.nexusWorkspaceDao())
                repo.saveWorkspaceFile(
                    id = target.targetId.ifBlank { "file_${UUID.randomUUID()}" },
                    name = target.title.ifBlank { "merged_note.md" },
                    content = chosenContent,
                    versionSummary = "Resolved multi-device sync conflict"
                )
            }
            persistConflicts(appCtx, current.filterNot { it.conflictId == conflictId })
        }
    }

    private fun persistConflicts(context: Context, list: List<StagedSyncConflict>) {
        _conflicts.value = list
        runCatching {
            val arr = JSONArray()
            for (c in list) {
                arr.put(
                    JSONObject()
                        .put("conflictId", c.conflictId)
                        .put("entityKind", c.entityKind.name)
                        .put("targetId", c.targetId)
                        .put("title", c.title)
                        .put("localDeviceLabel", c.localDeviceLabel)
                        .put("remoteDeviceLabel", c.remoteDeviceLabel)
                        .put("localText", c.localText)
                        .put("remoteText", c.remoteText)
                        .put("detectedAtMs", c.detectedAtMs)
                        .put("aiMergedDraft", c.aiMergedDraft.orEmpty())
                )
            }
            File(context.applicationContext.filesDir, CONFLICTS_FILE).writeText(arr.toString())
        }
    }
}
