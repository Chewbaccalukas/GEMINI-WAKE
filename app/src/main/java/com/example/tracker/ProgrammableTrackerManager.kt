package com.example.tracker

import android.content.Context
import android.net.Uri
import com.example.studio.conflict.ConflictResolutionAction
import com.example.studio.conflict.FileConflictState
import com.example.util.AppSettingsManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Locale

/**
 * Interactive Voice + Tap confirmation payload presented before committing a spoken
 * variable entry or calendar/task schedule to Room and the offline audit log.
 */
data class VoiceTrackerConfirmationState(
    val confirmationId: Long = System.currentTimeMillis(),
    val matchedWakePhrase: String,
    val summaryTitle: String,
    val summaryDetail: String,
    val proposedDefinition: TrackerDefinitionEntity? = null,
    val proposedEntry: TrackerEntryEntity? = null,
    val proposedSchedule: ScheduledTaskEntity? = null,
    val createdAtMs: Long = System.currentTimeMillis()
)

data class PendingTrackerConflictBundle(
    val conflictState: FileConflictState,
    val existingFileNames: List<String>,
    val pendingContent: String,
    val isImportOperation: Boolean = false
)

/**
 * Singleton reactive coordinator for the Programmable Voice Data Tracker, Scheduled Tasks,
 * Multimodal UPC/Coupon/Subscription Assets, Voice + Tap Confirmation flow, and SAF/FileProvider
 * document conflict resolution.
 */
object ProgrammableTrackerManager {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var observerJob: Job? = null
    private val confirmationMutex = Mutex()

    @Volatile
    private var boundDatabase: TrackerDatabase? = null

    @Volatile
    private var appContextRef: Context? = null

    private val _definitions = MutableStateFlow<List<TrackerDefinitionEntity>>(emptyList())
    val definitions: StateFlow<List<TrackerDefinitionEntity>> = _definitions.asStateFlow()

    private val _recentEntries = MutableStateFlow<List<TrackerEntryEntity>>(emptyList())
    val recentEntries: StateFlow<List<TrackerEntryEntity>> = _recentEntries.asStateFlow()

    private val _scheduledTasks = MutableStateFlow<List<ScheduledTaskEntity>>(emptyList())
    val scheduledTasks: StateFlow<List<ScheduledTaskEntity>> = _scheduledTasks.asStateFlow()

    private val _trackedAssets = MutableStateFlow<List<TrackedAssetRecordEntity>>(emptyList())
    val trackedAssets: StateFlow<List<TrackedAssetRecordEntity>> = _trackedAssets.asStateFlow()

    private val _pendingVoiceConfirmation = MutableStateFlow<VoiceTrackerConfirmationState?>(null)
    val pendingVoiceConfirmation: StateFlow<VoiceTrackerConfirmationState?> = _pendingVoiceConfirmation.asStateFlow()

    private val _activeFileConflict = MutableStateFlow<PendingTrackerConflictBundle?>(null)
    val activeFileConflict: StateFlow<PendingTrackerConflictBundle?> = _activeFileConflict.asStateFlow()

    private val _lastStatusBanner = MutableStateFlow<String?>(null)
    val lastStatusBanner: StateFlow<String?> = _lastStatusBanner.asStateFlow()

    fun ensureInitialized(context: Context, databaseOverride: TrackerDatabase? = null) {
        val appCtx = context.applicationContext ?: context
        appContextRef = appCtx
        val db = databaseOverride ?: boundDatabase ?: TrackerDatabase.getDatabase(appCtx)
        if (boundDatabase === db && observerJob?.isActive == true) return
        synchronized(this) {
            val resolvedDb = databaseOverride ?: boundDatabase ?: TrackerDatabase.getDatabase(appCtx)
            if (boundDatabase === resolvedDb && observerJob?.isActive == true) return
            boundDatabase = resolvedDb
            observerJob?.cancel()
            val dao = resolvedDb.trackerDao()
            observerJob = scope.launch {
                launch {
                    dao.observeDefinitions().collect { list ->
                        _definitions.value = list
                    }
                }
                launch {
                    dao.observeRecentEntries(150).collect { list ->
                        _recentEntries.value = list
                    }
                }
                launch {
                    dao.observeScheduledTasks().collect { list ->
                        _scheduledTasks.value = list
                    }
                }
                launch {
                    dao.observeTrackedAssets().collect { list ->
                        _trackedAssets.value = list
                    }
                }
            }
        }
    }

    fun resetForTesting() {
        observerJob?.cancel()
        observerJob = null
        boundDatabase = null
        _definitions.value = emptyList()
        _recentEntries.value = emptyList()
        _scheduledTasks.value = emptyList()
        _trackedAssets.value = emptyList()
        _pendingVoiceConfirmation.value = null
        _activeFileConflict.value = null
        _lastStatusBanner.value = null
        com.example.voice.AudioStateMediator.setIsolatedModalActive("voice_tracker_confirmation", false)
        com.example.voice.AudioStateMediator.setIsolatedModalActive("tracker_file_conflict", false)
    }

    private fun dao(context: Context): TrackerDao {
        ensureInitialized(context)
        return (boundDatabase ?: TrackerDatabase.getDatabase(context)).trackerDao()
    }

    // =========================================================================
    // Direct CRUD + Critical Threshold / Dazzle Checks
    // =========================================================================

    suspend fun createOrUpdateDefinition(
        context: Context,
        name: String,
        unit: String = "",
        valueType: TrackerValueType = TrackerValueType.NUMBER,
        targetGoal: Double? = null,
        customWakeTrigger: String = ""
    ): TrackerDefinitionEntity {
        val d = dao(context)
        val existing = d.findDefinitionByName(name)
        val entity = (existing?.copy(
            unit = unit.trim(),
            valueType = valueType,
            targetGoal = targetGoal,
            customWakeTrigger = customWakeTrigger.trim()
        ) ?: TrackerDefinitionEntity(
            name = name.trim(),
            unit = unit.trim(),
            valueType = valueType,
            targetGoal = targetGoal,
            customWakeTrigger = customWakeTrigger.trim()
        ))
        val id = d.upsertDefinition(entity)
        val saved = entity.copy(trackerId = if (entity.trackerId > 0L) entity.trackerId else id)
        _definitions.value = d.getAllDefinitionsOnce()
        OfflineTrackerAuditLogger.appendEvent(
            context = context,
            eventType = "DEFINE_TRACKER",
            subject = saved.name,
            detail = "type=${saved.valueType.name}, unit=${saved.unit}, goal=${saved.targetGoal ?: "none"}, wake=${saved.customWakeTrigger}"
        )
        return saved
    }

    suspend fun recordEntry(
        context: Context,
        trackerId: Long,
        numericValue: Double? = null,
        textValue: String = "",
        source: TrackerSource = TrackerSource.VOICE,
        notes: String = "",
        recordedAt: Long = System.currentTimeMillis()
    ): TrackerEntryEntity {
        val d = dao(context)
        val entry = TrackerEntryEntity(
            trackerId = trackerId,
            numericValue = numericValue,
            textValue = textValue.trim(),
            source = source,
            notes = notes.trim(),
            recordedAt = recordedAt
        )
        val id = d.insertEntry(entry)
        val saved = entry.copy(entryId = id)
        _recentEntries.value = d.getAllEntriesOnce().take(150)

        val def = d.getDefinitionById(trackerId)
        OfflineTrackerAuditLogger.appendEvent(
            context = context,
            eventType = "LOG_ENTRY",
            subject = def?.name ?: "tracker#$trackerId",
            detail = "val=${numericValue ?: textValue}, unit=${def?.unit.orEmpty()}, src=${source.name}",
            timestampMs = recordedAt
        )

        // Trigger Critical Screen Edge Dazzle if target goal is met/exceeded on a numeric tracker
        val goal = def?.targetGoal
        if (def != null && goal != null && goal > 0.0 && numericValue != null) {
            val totalForDef = d.getEntriesForTrackerOnce(trackerId).mapNotNull { it.numericValue }.sum()
            if (totalForDef >= goal) {
                AppSettingsManager.triggerCriticalScreenDazzle(
                    context = context,
                    title = "Goal Reached: ${def.name}",
                    subtitle = "${OfflineTrackerAuditLogger.formatCompactDouble(totalForDef)} / ${OfflineTrackerAuditLogger.formatCompactDouble(goal)} ${def.unit}".trim(),
                    categoryLabel = "TRACKER_THRESHOLD"
                )
            }
        }
        return saved
    }

    suspend fun scheduleTask(
        context: Context,
        title: String,
        category: ScheduledTaskCategory,
        triggerAtEpochMs: Long,
        recurrenceRule: String = "",
        isCritical: Boolean = false
    ): ScheduledTaskEntity {
        val d = dao(context)
        val task = ScheduledTaskEntity(
            title = title.trim(),
            category = category,
            triggerAtEpochMs = triggerAtEpochMs,
            recurrenceRule = recurrenceRule.trim(),
            isCritical = isCritical,
            isCompleted = false
        )
        val id = d.upsertScheduledTask(task)
        val saved = task.copy(taskId = id)
        _scheduledTasks.value = d.getAllScheduledTasksOnce()
        OfflineTrackerAuditLogger.appendEvent(
            context = context,
            eventType = "SCHEDULE_${category.name}",
            subject = saved.title,
            detail = "triggerAt=$triggerAtEpochMs, recurrence=${saved.recurrenceRule}, critical=$isCritical"
        )
        if (isCritical && triggerAtEpochMs <= System.currentTimeMillis() + 60_000L) {
            AppSettingsManager.triggerCriticalScreenDazzle(
                context = context,
                title = "Critical ${category.displayLabel}: ${saved.title}",
                subtitle = "Scheduled critical alert active",
                categoryLabel = category.name
            )
        }
        return saved
    }

    suspend fun toggleTaskCompleted(context: Context, taskId: Long, completed: Boolean) {
        val d = dao(context)
        d.setTaskCompleted(taskId, completed)
        _scheduledTasks.value = d.getAllScheduledTasksOnce()
    }

    suspend fun triggerTaskDazzleNow(context: Context, task: ScheduledTaskEntity) {
        AppSettingsManager.triggerCriticalScreenDazzle(
            context = context,
            title = "${task.category.displayLabel}: ${task.title}",
            subtitle = if (task.isCritical) "Critical scheduled alert" else "Active timer / alarm alert",
            categoryLabel = task.category.name
        )
    }

    suspend fun saveTrackedAsset(
        context: Context,
        record: TrackedAssetRecordEntity
    ): TrackedAssetRecordEntity {
        val d = dao(context)
        val id = d.upsertTrackedAsset(record)
        val saved = record.copy(recordId = if (record.recordId > 0L) record.recordId else id)
        _trackedAssets.value = d.getAllTrackedAssetsOnce()
        OfflineTrackerAuditLogger.appendEvent(
            context = context,
            eventType = "TRACK_ASSET_${saved.assetType.name}",
            subject = saved.title,
            detail = "upc=${saved.upcCode}, amount=${saved.amountOrDiscount}, expiry=${saved.renewalOrExpiryEpochMs ?: "none"}"
        )
        return saved
    }

    // =========================================================================
    // Spoken Custom Wake Triggers & Voice + Tap Confirmation Flow
    // =========================================================================

    /**
     * Evaluates whether a spoken utterance is confirming or cancelling the active
     * [pendingVoiceConfirmation] banner (strictly gated via [com.example.voice.CommandUtteranceFilter]),
     * or triggering a new custom tracker wake word / spoken tracking or scheduling command.
     *
     * Returns `true` if the transcript was handled by the tracker/confirmation pipeline.
     */
    fun evaluateSpokenUtteranceForConfirmationOrTracking(
        context: Context,
        rawTranscript: String,
        nowMs: Long = System.currentTimeMillis(),
        voiceActivityState: com.example.voice.VoiceActivityState = com.example.voice.AudioStateMediator.voiceActivityState.value,
        customWakeWords: Collection<String> = emptyList()
    ): Boolean {
        ensureInitialized(context)
        val clean = rawTranscript.trim()
        if (clean.isEmpty()) return false

        // During active dictation, never confirm/cancel isolated modals or mutate confirmation banners.
        if (voiceActivityState == com.example.voice.VoiceActivityState.DICTATING) {
            return false
        }

        // 1. If a confirmation banner is currently pending, require strict qualification via CommandUtteranceFilter.
        val currentPending = _pendingVoiceConfirmation.value
        if (currentPending != null) {
            val resolvedWakeWords = (
                customWakeWords +
                    _definitions.value.mapNotNull { it.customWakeTrigger.takeIf { trigger -> trigger.isNotBlank() } }
                ).distinct()
            when (
                com.example.voice.CommandUtteranceFilter.evaluateModalCommand(
                    rawTranscript = clean,
                    voiceActivityState = voiceActivityState,
                    customWakeWords = resolvedWakeWords
                )
            ) {
                is com.example.voice.ModalUtteranceFilterResult.QualifiedConfirm -> {
                    scope.launch { confirmPendingVoiceAction(context) }
                    return true
                }
                is com.example.voice.ModalUtteranceFilterResult.QualifiedCancel -> {
                    cancelPendingVoiceAction()
                    return true
                }
                is com.example.voice.ModalUtteranceFilterResult.BlockedDuringDictation -> return false
                is com.example.voice.ModalUtteranceFilterResult.RejectedConversational -> {
                    // Reject conversational speech while an isolated confirmation prompt is displayed.
                    return false
                }
            }
        }

        // 2. Match against configured custom tracker wake triggers + spoken tracking/scheduling syntax
        val parsed = parseSpokenTrackerOrScheduleProposal(
            rawTranscript = clean,
            definitions = _definitions.value,
            nowMs = nowMs
        ) ?: return false

        _pendingVoiceConfirmation.value = parsed
        com.example.voice.AudioStateMediator.setIsolatedModalActive("voice_tracker_confirmation", true)
        _lastStatusBanner.value = "Confirm voice action: ${parsed.summaryTitle}"
        return true
    }

    fun stageConfirmation(state: VoiceTrackerConfirmationState) {
        _pendingVoiceConfirmation.value = state
        com.example.voice.AudioStateMediator.setIsolatedModalActive("voice_tracker_confirmation", true)
    }

    suspend fun confirmPendingVoiceAction(context: Context): Boolean = confirmationMutex.withLock {
        val pending = _pendingVoiceConfirmation.getAndUpdate { null } ?: return false
        com.example.voice.AudioStateMediator.setIsolatedModalActive("voice_tracker_confirmation", false)

        var targetTrackerId = pending.proposedEntry?.trackerId ?: 0L
        if (pending.proposedDefinition != null) {
            val savedDef = createOrUpdateDefinition(
                context = context,
                name = pending.proposedDefinition.name,
                unit = pending.proposedDefinition.unit,
                valueType = pending.proposedDefinition.valueType,
                targetGoal = pending.proposedDefinition.targetGoal,
                customWakeTrigger = pending.proposedDefinition.customWakeTrigger
            )
            targetTrackerId = savedDef.trackerId
        }
        if (pending.proposedEntry != null && targetTrackerId > 0L) {
            recordEntry(
                context = context,
                trackerId = targetTrackerId,
                numericValue = pending.proposedEntry.numericValue,
                textValue = pending.proposedEntry.textValue,
                source = pending.proposedEntry.source,
                notes = pending.proposedEntry.notes,
                recordedAt = pending.proposedEntry.recordedAt
            )
        }
        if (pending.proposedSchedule != null) {
            scheduleTask(
                context = context,
                title = pending.proposedSchedule.title,
                category = pending.proposedSchedule.category,
                triggerAtEpochMs = pending.proposedSchedule.triggerAtEpochMs,
                recurrenceRule = pending.proposedSchedule.recurrenceRule,
                isCritical = pending.proposedSchedule.isCritical
            )
        }
        _lastStatusBanner.value = "Saved: ${pending.summaryTitle}"
        true
    }

    fun cancelPendingVoiceAction() {
        val dismissed = _pendingVoiceConfirmation.value
        _pendingVoiceConfirmation.value = null
        com.example.voice.AudioStateMediator.setIsolatedModalActive("voice_tracker_confirmation", false)
        if (dismissed != null) {
            _lastStatusBanner.value = "Cancelled: ${dismissed.summaryTitle}"
        }
    }

    /**
     * Pure deterministic parser matching:
     * 1. Custom wake triggers on [TrackerDefinitionEntity.customWakeTrigger] (e.g., `"Hydration Check 500"`).
     * 2. Spoken variable logging (e.g., `"Hey Gemini log 3 glasses of water"`, `"track $24.50 for groceries"`).
     * 3. Spoken scheduling/alarm/timer/reminder/meeting/note commands
     *    (e.g., `"set critical alarm for tomorrow at 7am Morning Run"`, `"schedule meeting Team Sync"`).
     */
    fun parseSpokenTrackerOrScheduleProposal(
        rawTranscript: String,
        definitions: List<TrackerDefinitionEntity>,
        nowMs: Long = System.currentTimeMillis()
    ): VoiceTrackerConfirmationState? {
        val trimmed = rawTranscript.trim()
        if (trimmed.isEmpty()) return null

        val strippedPrefix = trimmed.replace(
            Regex("^(?:hey\\s+gemini|ok\\s+gemini|okay\\s+gemini|hi\\s+gemini|gemini)[,\\s:!-]*", RegexOption.IGNORE_CASE),
            ""
        ).trim()

        // A. Check configured customWakeTrigger on TrackerDefinitionEntity (longest phrase first)
        val sortedWakeDefs = definitions
            .filter { it.customWakeTrigger.isNotBlank() }
            .sortedByDescending { it.customWakeTrigger.length }
        for (def in sortedWakeDefs) {
            val trigger = def.customWakeTrigger.trim()
            val regex = Regex("^(?:hey\\s+|ok\\s+)?${Regex.escape(trigger)}\\b[,:\\s-]*(.*)$", RegexOption.IGNORE_CASE)
            val match = regex.find(trimmed) ?: regex.find(strippedPrefix)
            if (match != null) {
                val remainder = match.groupValues[1].trim()
                val num = Regex("""-?\d+(?:\.\d+)?""").find(remainder)?.value?.toDoubleOrNull()
                    ?: if (def.valueType == TrackerValueType.NUMBER) 1.0 else null
                val displayVal = num?.let { "${OfflineTrackerAuditLogger.formatCompactDouble(it)} ${def.unit}".trim() }
                    ?: remainder.ifBlank { "1 entry" }
                return VoiceTrackerConfirmationState(
                    matchedWakePhrase = trigger,
                    summaryTitle = "Log ${def.name}: $displayVal",
                    summaryDetail = "Matched custom tracker trigger \"$trigger\" • Say \"Confirm\" or tap Confirm to save.",
                    proposedDefinition = null,
                    proposedEntry = TrackerEntryEntity(
                        trackerId = def.trackerId,
                        numericValue = num,
                        textValue = remainder,
                        source = TrackerSource.VOICE,
                        notes = "Triggered via \"$trigger\"",
                        recordedAt = nowMs
                    ),
                    createdAtMs = nowMs
                )
            }
        }

        // B. Spoken scheduling / alarm / timer / reminder / meetingcommands
        val schedRegex = Regex(
            """^(?:please\s+)?(?:set|create|add|schedule)\s+(?:a\s+|an\s+)?(critical\s+)?(alarm|timer|reminder|meeting|schedule|note)\b[:\s-]*(.+)$""",
            RegexOption.IGNORE_CASE
        )
        schedRegex.find(strippedPrefix)?.let { m ->
            val isCritical = m.groupValues[1].isNotBlank() || strippedPrefix.contains("critical", ignoreCase = true)
            val catRaw = m.groupValues[2].uppercase(Locale.US)
            val body = m.groupValues[3].trim()
            val category = ScheduledTaskCategory.fromName(catRaw)
            val triggerAt = MultimodalAssetAndDocumentEngine.parseFirstEpochDateInText(body, nowMs)
                ?: (nowMs + if (category == ScheduledTaskCategory.TIMER) 15 * 60_000L else 60 * 60_000L)
            return VoiceTrackerConfirmationState(
                matchedWakePhrase = category.displayLabel,
                summaryTitle = "${if (isCritical) "Critical " else ""}${category.displayLabel}: $body",
                summaryDetail = "Say \"Confirm\" or tap Confirm to schedule in Room & offline log.",
                proposedSchedule = ScheduledTaskEntity(
                    title = body.ifBlank { "Voice ${category.displayLabel}" },
                    category = category,
                    triggerAtEpochMs = triggerAt,
                    isCritical = isCritical
                ),
                createdAtMs = nowMs
            )
        }

        // C. Spoken variable logging ("log 3 cups of coffee", "track $18.50 lunch")
        val logRegex = Regex(
            """^(?:please\s+)?(?:log|track|record)\s+(\$?-?\d+(?:\.\d+)?)\s*([a-zA-Z%]*)\s*(?:of\s+|for\s+)?([a-zA-Z][a-zA-Z0-9\s_-]{1,36})$""",
            RegexOption.IGNORE_CASE
        )
        logRegex.find(strippedPrefix)?.let { m ->
            val rawAmount = m.groupValues[1]
            val isCurrency = rawAmount.startsWith("$")
            val numVal = rawAmount.removePrefix("$").toDoubleOrNull() ?: return null
            val unit = if (isCurrency) "USD" else m.groupValues[2].trim()
            val varName = m.groupValues[3].trim().replaceFirstChar { it.uppercase(Locale.US) }
            val existingDef = definitions.firstOrNull {
                it.name.equals(varName, ignoreCase = true)
            }
            val defToCreate = if (existingDef == null) {
                TrackerDefinitionEntity(
                    name = varName,
                    unit = unit,
                    valueType = if (isCurrency) TrackerValueType.CURRENCY else TrackerValueType.NUMBER
                )
            } else null

            return VoiceTrackerConfirmationState(
                matchedWakePhrase = "Voice Tracker",
                summaryTitle = "Track $varName: ${OfflineTrackerAuditLogger.formatCompactDouble(numVal)} $unit".trim(),
                summaryDetail = "Say \"Confirm\" or tap Confirm to commit variable entry.",
                proposedDefinition = defToCreate,
                proposedEntry = TrackerEntryEntity(
                    trackerId = existingDef?.trackerId ?: 0L,
                    numericValue = numVal,
                    textValue = "$numVal $unit".trim(),
                    source = TrackerSource.VOICE,
                    recordedAt = nowMs
                ),
                createdAtMs = nowMs
            )
        }

        return null
    }

    // =========================================================================
    // Document Import / Export & DuplicateFileConflictDialog Orchestration
    // =========================================================================

    suspend fun buildCurrentSnapshot(context: Context): TrackerSnapshotBundle {
        val d = dao(context)
        return TrackerSnapshotBundle(
            definitions = d.getAllDefinitionsOnce(),
            entries = d.getAllEntriesOnce(),
            scheduledTasks = d.getAllScheduledTasksOnce(),
            trackedAssets = d.getAllTrackedAssetsOnce()
        )
    }

    suspend fun ingestSnapshotBundle(context: Context, bundle: TrackerSnapshotBundle): Int {
        val d = dao(context)
        var importedCount = 0
        val idRemap = mutableMapOf<Long, Long>()
        bundle.definitions.forEach { incomingDef ->
            val existing = d.findDefinitionByName(incomingDef.name)
            val savedId = if (existing != null) {
                existing.trackerId
            } else {
                d.upsertDefinition(incomingDef.copy(trackerId = 0L))
            }
            if (incomingDef.trackerId > 0L) {
                idRemap[incomingDef.trackerId] = savedId
            }
            importedCount++
        }
        bundle.entries.forEach { entry ->
            val resolvedTrackerId = idRemap[entry.trackerId]
                ?: d.getDefinitionById(entry.trackerId)?.trackerId
                ?: d.getAllDefinitionsOnce().firstOrNull()?.trackerId
                ?: d.upsertDefinition(TrackerDefinitionEntity(name = "Imported Metric"))
            d.insertEntry(entry.copy(entryId = 0L, trackerId = resolvedTrackerId))
            importedCount++
        }
        bundle.scheduledTasks.forEach { task ->
            d.upsertScheduledTask(task.copy(taskId = 0L))
            importedCount++
        }
        bundle.trackedAssets.forEach { asset ->
            d.upsertTrackedAsset(asset.copy(recordId = 0L))
            importedCount++
        }
        _definitions.value = d.getAllDefinitionsOnce()
        _recentEntries.value = d.getAllEntriesOnce().take(150)
        _scheduledTasks.value = d.getAllScheduledTasksOnce()
        _trackedAssets.value = d.getAllTrackedAssetsOnce()
        OfflineTrackerAuditLogger.appendEvent(
            context = context,
            eventType = "DOC_IMPORT",
            subject = "Snapshot Bundle",
            detail = "imported=$importedCount item(s)"
        )
        return importedCount
    }

    suspend fun exportWorkspaceSnapshotWithConflictCheck(
        context: Context,
        desiredFileName: String,
        format: TrackerDocumentFormat,
        forceOverwrite: Boolean = false
    ): WorkspaceSaveResult {
        val snapshot = buildCurrentSnapshot(context)
        val content = MultimodalAssetAndDocumentEngine.serializeSnapshot(snapshot, format)
        val result = MultimodalAssetAndDocumentEngine.saveDocumentWithConflictCheck(
            context = context,
            desiredFileName = desiredFileName,
            content = content,
            forceOverwrite = forceOverwrite
        )
        when (result) {
            is WorkspaceSaveResult.Saved -> {
                _lastStatusBanner.value = "Exported ${result.file.name}"
                OfflineTrackerAuditLogger.appendEvent(
                    context = context,
                    eventType = "DOC_EXPORT",
                    subject = result.file.name,
                    detail = "format=${format.name}, bytes=${result.file.length()}"
                )
            }
            is WorkspaceSaveResult.ConflictDetected -> {
                _activeFileConflict.value = PendingTrackerConflictBundle(
                    conflictState = result.conflictState,
                    existingFileNames = result.existingFileNames,
                    pendingContent = result.pendingContent,
                    isImportOperation = false
                )
                com.example.voice.AudioStateMediator.setIsolatedModalActive("tracker_file_conflict", true)
            }
        }
        return result
    }

    suspend fun importDocumentWithConflictCheck(
        context: Context,
        fileName: String,
        content: String,
        mimeType: String? = null,
        forceOverwrite: Boolean = false
    ): WorkspaceSaveResult {
        val saveRes = MultimodalAssetAndDocumentEngine.saveDocumentWithConflictCheck(
            context = context,
            desiredFileName = fileName,
            content = content,
            forceOverwrite = forceOverwrite
        )
        when (saveRes) {
            is WorkspaceSaveResult.Saved -> {
                val parsed = MultimodalAssetAndDocumentEngine.parseImportedDocument(
                    rawContent = content,
                    fileName = saveRes.file.name,
                    mimeType = mimeType
                )
                val count = ingestSnapshotBundle(context, parsed)
                _lastStatusBanner.value = "Imported ${saveRes.file.name} ($count item(s))"
            }
            is WorkspaceSaveResult.ConflictDetected -> {
                _activeFileConflict.value = PendingTrackerConflictBundle(
                    conflictState = saveRes.conflictState,
                    existingFileNames = saveRes.existingFileNames,
                    pendingContent = content,
                    isImportOperation = true
                )
                com.example.voice.AudioStateMediator.setIsolatedModalActive("tracker_file_conflict", true)
            }
        }
        return saveRes
    }

    suspend fun resolveActiveFileConflict(
        context: Context,
        action: ConflictResolutionAction
    ): WorkspaceSaveResult? {
        val pending = _activeFileConflict.value ?: return null
        _activeFileConflict.value = null
        com.example.voice.AudioStateMediator.setIsolatedModalActive("tracker_file_conflict", false)
        val outcome = MultimodalAssetAndDocumentEngine.applyConflictResolution(
            context = context,
            conflict = pending.conflictState,
            pendingContent = pending.pendingContent,
            action = action
        )
        if (outcome is WorkspaceSaveResult.Saved) {
            if (pending.isImportOperation) {
                val finalContent = runCatching { outcome.file.readText() }.getOrDefault(pending.pendingContent)
                val bundle = MultimodalAssetAndDocumentEngine.parseImportedDocument(
                    rawContent = finalContent,
                    fileName = outcome.file.name
                )
                val count = ingestSnapshotBundle(context, bundle)
                _lastStatusBanner.value = "Resolved & imported ${outcome.file.name} ($count item(s))"
            } else {
                _lastStatusBanner.value = "Resolved & saved ${outcome.file.name}"
            }
        }
        return outcome
    }

    suspend fun inspectAndPersistUri(
        context: Context,
        uri: Uri,
        sourceLabel: String = "Scanned Attachment",
        allowOnlineVision: Boolean = true
    ): MultimodalInspectionResult {
        val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull()
        val (bytes, text) = MultimodalAssetAndDocumentEngine.readBytesAndTextFromUri(context, uri)
        val result = MultimodalAssetAndDocumentEngine.inspectAttachmentOrText(
            context = context,
            rawText = text,
            attachmentBytes = bytes,
            attachmentMimeType = mime,
            sourceLabel = sourceLabel,
            allowOnlineVision = allowOnlineVision
        )
        result.extractedAssets.forEach { saveTrackedAsset(context, it) }
        result.suggestedSchedules.forEach { task ->
            scheduleTask(
                context = context,
                title = task.title,
                category = task.category,
                triggerAtEpochMs = task.triggerAtEpochMs,
                recurrenceRule = task.recurrenceRule,
                isCritical = task.isCritical
            )
        }
        _lastStatusBanner.value = result.summary
        return result
    }
}
