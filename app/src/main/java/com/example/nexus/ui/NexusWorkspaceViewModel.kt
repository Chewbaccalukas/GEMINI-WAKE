package com.example.nexus.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.ai.GeminiService
import com.example.data.db.AppDatabase
import com.example.nexus.data.ChatThreadMessageEntity
import com.example.nexus.data.DiagnosticLogEntity
import com.example.nexus.data.FileVersionEntity
import com.example.nexus.data.NexusWorkspaceRepository
import com.example.nexus.data.SyncQueueOperationEntity
import com.example.nexus.data.TaskAndNoteEntity
import com.example.nexus.data.WorkspaceFileEntity
import com.example.nexus.engine.MultiFormatAndCryptoEngine
import com.example.nexus.sync.BridgeSyncWorker
import com.example.studio.clipboard.LocalDiskVideoSnippetClipboard
import com.example.studio.conflict.ConflictAutoRenamer
import com.example.studio.conflict.ConflictResolutionAction
import com.example.studio.conflict.FileConflictState
import com.example.studio.conflict.ManualRenameValidationResult
import com.example.util.AppSettingsManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

enum class NexusOverlayPosture {
    MINIMIZED_PILL,
    SWIPE_SHEET_COLLAPSED,
    SWIPE_SHEET_HALF,
    SWIPE_SHEET_FULL,
    FLOATING_WINDOW;

    companion object {
        fun fromStored(raw: String?): NexusOverlayPosture {
            return entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) }
                ?: MINIMIZED_PILL
        }
    }
}

enum class NexusWorkspaceTab(val label: String) {
    FILES("Files"),
    CONVERTER("Convert"),
    CLIPS("Clips"),
    TASKS_VAULT("Vault"),
    SYNC_DIAGNOSTICS("Sync")
}

class NexusWorkspaceViewModel(application: Application) : AndroidViewModel(application) {

    private data class PendingNexusConflictContext(
        val conflictState: FileConflictState,
        val collidingExistingFileId: String,
        val targetFormat: String,
        val versionSummary: String
    )

    private val appContext = application.applicationContext
    private val defaultRepository: NexusWorkspaceRepository by lazy {
        val db = AppDatabase.getInstance(appContext)
        NexusWorkspaceRepository(appContext, db.nexusWorkspaceDao())
    }
    private val defaultGeminiService: GeminiService by lazy { GeminiService() }
    private val defaultVideoClipboard: LocalDiskVideoSnippetClipboard by lazy {
        val db = AppDatabase.getInstance(appContext)
        LocalDiskVideoSnippetClipboard(appContext, db.projectStudioDao())
    }

    private val _repositoryOverrideVersion = MutableStateFlow(0)

    internal var repositoryOverride: NexusWorkspaceRepository? = null
        set(value) {
            field = value
            _repositoryOverrideVersion.value += 1
        }
    internal var geminiServiceOverride: GeminiService? = null
    internal var videoClipboardOverride: LocalDiskVideoSnippetClipboard? = null

    val activeVideoClipboard: LocalDiskVideoSnippetClipboard
        get() = videoClipboardOverride ?: defaultVideoClipboard

    private val activeRepository: NexusWorkspaceRepository
        get() = repositoryOverride ?: defaultRepository

    private val _posture = MutableStateFlow(NexusOverlayPosture.MINIMIZED_PILL)
    val posture: StateFlow<NexusOverlayPosture> = _posture.asStateFlow()

    private val _selectedTab = MutableStateFlow(NexusWorkspaceTab.FILES)
    val selectedTab: StateFlow<NexusWorkspaceTab> = _selectedTab.asStateFlow()

    private val _selectedFileId = MutableStateFlow<String?>(null)
    val selectedFileId: StateFlow<String?> = _selectedFileId.asStateFlow()

    private val _editorTitle = MutableStateFlow("")
    val editorTitle: StateFlow<String> = _editorTitle.asStateFlow()

    private val _editorContent = MutableStateFlow("")
    val editorContent: StateFlow<String> = _editorContent.asStateFlow()

    private val _converterInput = MutableStateFlow("")
    val converterInput: StateFlow<String> = _converterInput.asStateFlow()

    private val _converterOutput = MutableStateFlow("")
    val converterOutput: StateFlow<String> = _converterOutput.asStateFlow()

    private val _vaultDraftTitle = MutableStateFlow("")
    val vaultDraftTitle: StateFlow<String> = _vaultDraftTitle.asStateFlow()

    private val _vaultDraftBody = MutableStateFlow("")
    val vaultDraftBody: StateFlow<String> = _vaultDraftBody.asStateFlow()

    private val _statusBanner = MutableStateFlow<String?>(null)
    val statusBanner: StateFlow<String?> = _statusBanner.asStateFlow()

    private val _pendingConflictContext = MutableStateFlow<PendingNexusConflictContext?>(null)
    private val _activeFileConflict = MutableStateFlow<FileConflictState?>(null)
    val activeFileConflict: StateFlow<FileConflictState?> = _activeFileConflict.asStateFlow()

    private val _isDocumentCombineSheetOpen = MutableStateFlow(false)
    val isDocumentCombineSheetOpen: StateFlow<Boolean> = _isDocumentCombineSheetOpen.asStateFlow()

    private var pendingSafExportBytes: ByteArray? = null
    private var pendingSafExportLabel: String = "export"

    @OptIn(ExperimentalCoroutinesApi::class)
    val workspaceFiles: StateFlow<List<WorkspaceFileEntity>> = _repositoryOverrideVersion
        .flatMapLatest { activeRepository.workspaceFiles }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    @OptIn(ExperimentalCoroutinesApi::class)
    val tasksAndNotes: StateFlow<List<TaskAndNoteEntity>> = _repositoryOverrideVersion
        .flatMapLatest { activeRepository.tasksAndNotes }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    @OptIn(ExperimentalCoroutinesApi::class)
    val pendingSyncCount: StateFlow<Int> = _repositoryOverrideVersion
        .flatMapLatest { activeRepository.pendingSyncCount }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    @OptIn(ExperimentalCoroutinesApi::class)
    val pendingSyncOps: StateFlow<List<SyncQueueOperationEntity>> = _repositoryOverrideVersion
        .flatMapLatest { activeRepository.pendingSyncOperations }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    @OptIn(ExperimentalCoroutinesApi::class)
    val diagnosticLogs: StateFlow<List<DiagnosticLogEntity>> = _repositoryOverrideVersion
        .flatMapLatest { activeRepository.diagnosticLogs }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _focusedSyncThreadId = MutableStateFlow<String?>(null)
    val focusedSyncThreadId: StateFlow<String?> = _focusedSyncThreadId.asStateFlow()

    @OptIn(ExperimentalCoroutinesApi::class)
    val recentThreadMessages: StateFlow<List<ChatThreadMessageEntity>> = _repositoryOverrideVersion
        .flatMapLatest { activeRepository.recentThreadMessages }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    @OptIn(ExperimentalCoroutinesApi::class)
    val activeFileVersions: StateFlow<List<FileVersionEntity>> = _selectedFileId
        .flatMapLatest { id ->
            if (id.isNullOrBlank()) flowOf(emptyList()) else activeRepository.observeVersionsForFile(id)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    @Volatile
    private var hasExplicitPostureUpdate: Boolean = false

    init {
        _posture.value = NexusOverlayPosture.fromStored(AppSettingsManager.nexusOverlayMode.value)
        viewModelScope.launch(Dispatchers.IO) {
            AppSettingsManager.ensureInitialized(appContext)
            if (!hasExplicitPostureUpdate) {
                _posture.value = NexusOverlayPosture.fromStored(AppSettingsManager.nexusOverlayMode.value)
            }
            activeRepository.ensureStarterSeedData()
            val initialFiles = activeRepository.getAllFilesSync()
            val first = initialFiles.firstOrNull()
            if (first != null && _selectedFileId.value == null) {
                selectFile(first)
            }
        }
    }

    val isTabVisible: StateFlow<Boolean> = AppSettingsManager.nexusTabVisible

    fun setPosture(next: NexusOverlayPosture) {
        hasExplicitPostureUpdate = true
        _posture.value = next
        AppSettingsManager.setNexusOverlayMode(appContext, next.name)
    }

    fun setTabVisible(visible: Boolean) {
        AppSettingsManager.setNexusTabVisible(appContext, visible)
    }

    fun hideTabToSliver() {
        AppSettingsManager.setNexusTabVisible(appContext, false)
    }

    fun restoreTabFromSliver() {
        AppSettingsManager.setNexusTabVisible(appContext, true)
    }

    fun selectTab(tab: NexusWorkspaceTab) {
        _selectedTab.value = tab
    }

    fun setFocusedSyncThread(threadId: String?) {
        _focusedSyncThreadId.value = threadId
    }

    fun toggleQuickWorkspaceSheet() {
        if (!isTabVisible.value) {
            restoreTabFromSliver()
            setPosture(NexusOverlayPosture.SWIPE_SHEET_HALF)
            return
        }
        val next = if (_posture.value == NexusOverlayPosture.MINIMIZED_PILL) {
            NexusOverlayPosture.SWIPE_SHEET_HALF
        } else {
            NexusOverlayPosture.MINIMIZED_PILL
        }
        setPosture(next)
    }

    /**
     * Opens the attached Nexus Workspace prominently from navigation drawers or quick actions:
     * restores tab visibility if hidden, selects `FLOATING_WINDOW` on expanded tablets (`>= 600.dp`,
     * e.g. Lenovo IdeaTab Gen 2) and `SWIPE_SHEET_HALF` on compact handhelds (`SM-N981U`).
     */
    fun openWorkspaceProminently(
        isExpandedScreen: Boolean = false,
        initialTab: NexusWorkspaceTab? = null
    ) {
        if (!isTabVisible.value) {
            restoreTabFromSliver()
        }
        if (initialTab != null) {
            _selectedTab.value = initialTab
        }
        val targetPosture = if (isExpandedScreen) {
            NexusOverlayPosture.FLOATING_WINDOW
        } else {
            NexusOverlayPosture.SWIPE_SHEET_HALF
        }
        setPosture(targetPosture)
    }

    fun openSyncThreadFromQuickBar(threadId: String) {
        val cleanThreadId = threadId.trim().ifBlank { "multi_gemini_sync" }
        _focusedSyncThreadId.value = cleanThreadId
        val latestThreadTs = recentThreadMessages.value
            .asSequence()
            .filter { msg ->
                val resolvedId = msg.threadId.trim().ifBlank {
                    msg.channel.trim().removePrefix("#").ifBlank { "multi_gemini_sync" }
                }
                resolvedId == cleanThreadId
            }
            .maxOfOrNull { it.timestampMs } ?: 0L
        AppSettingsManager.markSyncThreadRead(
            appContext,
            cleanThreadId,
            maxOf(System.currentTimeMillis(), latestThreadTs)
        )
        if (!isTabVisible.value) {
            restoreTabFromSliver()
        }
        _selectedTab.value = NexusWorkspaceTab.SYNC_DIAGNOSTICS
        setPosture(NexusOverlayPosture.SWIPE_SHEET_HALF)
        _statusBanner.value = "Sync thread: $cleanThreadId"
    }

    fun clearStatusBanner() {
        _statusBanner.value = null
    }

    fun postStatus(message: String) {
        _statusBanner.value = message
    }

    fun selectFile(file: WorkspaceFileEntity) {
        _selectedFileId.value = file.id
        _editorTitle.value = file.name
        _editorContent.value = file.content
    }

    fun startNewFile(defaultName: String = "note_${System.currentTimeMillis() % 10000}.md") {
        _selectedFileId.value = null
        _editorTitle.value = defaultName
        _editorContent.value = ""
    }

    fun updateEditorTitle(title: String) {
        _editorTitle.value = title
    }

    fun updateEditorContent(content: String) {
        _editorContent.value = content
    }

    fun appendDictatedTextToEditor(spoken: String) {
        val clean = spoken.trim()
        if (clean.isEmpty()) return
        val current = _editorContent.value
        _editorContent.value = if (current.isBlank()) clean else "$current $clean"
        _statusBanner.value = "Dictated into File Editor"
    }

    fun saveActiveEditorFile() {
        val title = _editorTitle.value.trim().ifBlank { "workspace_note.md" }
        val content = _editorContent.value
        val currentId = _selectedFileId.value
        viewModelScope.launch(Dispatchers.IO) {
            saveOrInterceptWorkspaceFileInternal(
                currentEditingFileId = currentId,
                candidateName = title,
                format = NexusWorkspaceRepository.inferFormatFromName(title),
                content = content,
                versionSummary = if (!currentId.isNullOrBlank()) {
                    "Saved from Nexus Editor"
                } else {
                    "Created in Nexus Editor"
                }
            )
        }
    }

    internal suspend fun saveOrInterceptWorkspaceFileInternal(
        currentEditingFileId: String?,
        candidateName: String,
        format: String,
        content: String,
        versionSummary: String
    ): Boolean {
        val cleanName = candidateName.trim().ifBlank { "workspace_note.md" }
        val existingByName = activeRepository.getFileByName(cleanName)
        if (existingByName != null && existingByName.id != currentEditingFileId) {
            raiseDuplicateConflict(
                existing = existingByName,
                incomingFileName = cleanName,
                incomingContent = content,
                targetFormat = format,
                versionSummary = versionSummary
            )
            return false
        }

        val saved = if (!currentEditingFileId.isNullOrBlank()) {
            activeRepository.saveWorkspaceFile(
                id = currentEditingFileId,
                name = cleanName,
                format = format,
                content = content,
                versionSummary = versionSummary
            )
        } else {
            activeRepository.saveWorkspaceFile(
                name = cleanName,
                format = format,
                content = content,
                versionSummary = versionSummary
            )
        }
        _selectedFileId.value = saved.id
        _editorTitle.value = saved.name
        _editorContent.value = saved.content
        _statusBanner.value = "Saved ${saved.name} with version snapshot"
        return true
    }

    private fun raiseDuplicateConflict(
        existing: WorkspaceFileEntity,
        incomingFileName: String,
        incomingContent: String,
        targetFormat: String,
        versionSummary: String
    ) {
        val conflict = FileConflictState(
            existingFileName = existing.name,
            existingByteSize = existing.content.toByteArray(Charsets.UTF_8).size.toLong(),
            existingLastModifiedMs = existing.updatedAt,
            incomingFileName = incomingFileName,
            incomingByteSize = incomingContent.toByteArray(Charsets.UTF_8).size.toLong(),
            isTextDocument = ConflictAutoRenamer.isSupportedTextDocument(
                fileName = incomingFileName,
                mimeType = existing.mimeType
            ),
            existingTextPreview = existing.content,
            incomingTextContent = incomingContent
        )
        _pendingConflictContext.value = PendingNexusConflictContext(
            conflictState = conflict,
            collidingExistingFileId = existing.id,
            targetFormat = targetFormat,
            versionSummary = versionSummary
        )
        _isDocumentCombineSheetOpen.value = false
        _activeFileConflict.value = conflict
        _statusBanner.value = "Duplicate file conflict: ${existing.name}"
    }

    fun resolveFileConflict(action: ConflictResolutionAction) {
        val pending = _pendingConflictContext.value ?: return
        when (action) {
            ConflictResolutionAction.Cancel -> {
                clearConflictState()
                _statusBanner.value = "Canceled duplicate file save"
            }

            ConflictResolutionAction.OpenAiCombineEditor -> {
                _isDocumentCombineSheetOpen.value = true
            }

            ConflictResolutionAction.Overwrite -> {
                viewModelScope.launch(Dispatchers.IO) {
                    val saved = activeRepository.saveWorkspaceFile(
                        id = pending.collidingExistingFileId,
                        name = pending.conflictState.existingFileName,
                        format = pending.targetFormat,
                        content = pending.conflictState.incomingTextContent,
                        versionSummary = "Overwrote via Duplicate Conflict Dialog"
                    )
                    selectFile(saved)
                    _selectedTab.value = NexusWorkspaceTab.FILES
                    clearConflictState()
                    _statusBanner.value = "Overwrote ${saved.name}"
                }
            }

            is ConflictResolutionAction.RenameAutomatically -> {
                viewModelScope.launch(Dispatchers.IO) {
                    val allNames = activeRepository.getAllFilesSync().map { it.name }
                    val safeName = if (
                        ConflictAutoRenamer.validateManualName(action.generatedFileName, allNames) is ManualRenameValidationResult.Valid
                    ) {
                        action.generatedFileName.trim()
                    } else {
                        ConflictAutoRenamer.nextAvailableName(pending.conflictState.incomingFileName, allNames)
                    }
                    val saved = activeRepository.saveWorkspaceFile(
                        name = safeName,
                        format = NexusWorkspaceRepository.inferFormatFromName(safeName),
                        content = pending.conflictState.incomingTextContent,
                        versionSummary = "Auto-renamed via Duplicate Conflict Engine"
                    )
                    selectFile(saved)
                    _selectedTab.value = NexusWorkspaceTab.FILES
                    clearConflictState()
                    _statusBanner.value = "Saved as ${saved.name}"
                }
            }

            is ConflictResolutionAction.RenameManually -> {
                viewModelScope.launch(Dispatchers.IO) {
                    val allNames = activeRepository.getAllFilesSync().map { it.name }
                    when (val validation = ConflictAutoRenamer.validateManualName(action.customFileName, allNames)) {
                        is ManualRenameValidationResult.Valid -> {
                            val saved = activeRepository.saveWorkspaceFile(
                                name = validation.sanitizedFileName,
                                format = NexusWorkspaceRepository.inferFormatFromName(validation.sanitizedFileName),
                                content = pending.conflictState.incomingTextContent,
                                versionSummary = "Manually renamed via Duplicate Conflict Dialog"
                            )
                            selectFile(saved)
                            _selectedTab.value = NexusWorkspaceTab.FILES
                            clearConflictState()
                            _statusBanner.value = "Saved renamed file ${saved.name}"
                        }

                        ManualRenameValidationResult.BlankName -> {
                            _statusBanner.value = "Manual filename cannot be blank"
                        }

                        is ManualRenameValidationResult.CollidesWithExisting -> {
                            _statusBanner.value = "Filename collides with ${validation.collidingName}"
                        }
                    }
                }
            }
        }
    }

    fun requestAiSmartMerge(
        existingText: String,
        incomingText: String,
        onResult: (String) -> Unit
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val synthesized = synthesizeMergedDocumentInternal(existingText, incomingText)
            withContext(Dispatchers.Main) {
                onResult(synthesized)
            }
        }
    }

    internal suspend fun synthesizeMergedDocumentInternal(
        existingText: String,
        incomingText: String
    ): String {
        val service = geminiServiceOverride ?: defaultGeminiService
        val mergePrompt = buildString {
            appendLine("Intelligently merge the following two document drafts into a single cohesive document.")
            appendLine("Preserve all distinct facts, headings, tasks, and metrics without duplicate repetition.")
            appendLine("Return ONLY the merged document content without surrounding commentary.")
            appendLine()
            appendLine("=== EXISTING VERSION ===")
            appendLine(existingText)
            appendLine()
            appendLine("=== INCOMING VERSION ===")
            append(incomingText)
        }
        return try {
            val sb = StringBuilder()
            withTimeout(15_000L) {
                service.streamChatResponse(
                    context = appContext,
                    systemInstruction = "You are an expert technical editor merging conflicting workspace document versions cleanly.",
                    history = emptyList(),
                    userPrompt = mergePrompt,
                    requestAudio = false
                ).collect { chunk ->
                    sb.append(chunk)
                }
            }
            val aiOutput = sb.toString().trim()
            if (aiOutput.isNotBlank()) {
                _statusBanner.value = "AI Studio synthesized both drafts"
                aiOutput
            } else {
                _statusBanner.value = "Applied structured smart merge fallback"
                ConflictAutoRenamer.buildOfflineSmartMergeFallback(existingText, incomingText)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            _statusBanner.value = "Offline — applied local smart merge synthesis"
            ConflictAutoRenamer.buildOfflineSmartMergeFallback(existingText, incomingText)
        }
    }

    fun saveCombinedConflictDocument(
        targetFileName: String,
        combinedContent: String
    ) {
        val pending = _pendingConflictContext.value
        val resolvedName = targetFileName.trim().ifBlank {
            pending?.conflictState?.existingFileName ?: "combined_document.md"
        }
        viewModelScope.launch(Dispatchers.IO) {
            val existingMatch = activeRepository.getFileByName(resolvedName)
            val format = NexusWorkspaceRepository.inferFormatFromName(resolvedName)
            val saved = if (existingMatch != null) {
                activeRepository.saveWorkspaceFile(
                    id = existingMatch.id,
                    name = existingMatch.name,
                    format = format,
                    content = combinedContent,
                    versionSummary = "Saved combined draft via AI Studio Merge"
                )
            } else {
                activeRepository.saveWorkspaceFile(
                    name = resolvedName,
                    format = format,
                    content = combinedContent,
                    versionSummary = "Created combined file via AI Studio Merge"
                )
            }
            selectFile(saved)
            _selectedTab.value = NexusWorkspaceTab.FILES
            clearConflictState()
            _statusBanner.value = "Saved combined file ${saved.name}"
        }
    }

    fun cancelCombineSheet() {
        clearConflictState()
        _statusBanner.value = "Canceled document merge"
    }

    private fun clearConflictState() {
        _isDocumentCombineSheetOpen.value = false
        _activeFileConflict.value = null
        _pendingConflictContext.value = null
    }

    fun restoreVersion(version: FileVersionEntity) {
        val fileId = _selectedFileId.value ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val restored = activeRepository.restoreFileVersion(fileId, version)
            if (restored != null) {
                _editorContent.value = restored.content
                _statusBanner.value = "Restored v${version.versionNumber} of ${restored.name}"
            }
        }
    }

    fun togglePinFile(fileId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            activeRepository.toggleFilePin(fileId)
        }
    }

    fun deleteFile(fileId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            activeRepository.deleteWorkspaceFile(fileId)
            if (_selectedFileId.value == fileId) {
                val remaining = activeRepository.getAllFilesSync().firstOrNull()
                if (remaining != null) selectFile(remaining) else startNewFile()
            }
            _statusBanner.value = "Deleted file"
        }
    }

    // SAF Open & Export
    fun importFromSafUri(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val imported = MultiFormatAndCryptoEngine.readDocumentFromUri(appContext, uri)
                val existingByName = activeRepository.getFileByName(imported.fileName)
                if (existingByName != null) {
                    _selectedTab.value = NexusWorkspaceTab.FILES
                    raiseDuplicateConflict(
                        existing = existingByName,
                        incomingFileName = imported.fileName,
                        incomingContent = imported.textContent,
                        targetFormat = imported.format,
                        versionSummary = "Imported via Android SAF"
                    )
                } else {
                    val saved = activeRepository.saveWorkspaceFile(
                        name = imported.fileName,
                        format = imported.format,
                        content = imported.textContent,
                        versionSummary = "Imported via Android SAF"
                    )
                    selectFile(saved)
                    _selectedTab.value = NexusWorkspaceTab.FILES
                    _statusBanner.value = "Imported ${saved.name}"
                }
            }.onFailure { e ->
                _statusBanner.value = "SAF import error: ${e.localizedMessage}"
            }
        }
    }

    fun stageExportCurrentFileAsPdf(): String {
        val name = _editorTitle.value.substringBeforeLast('.').ifBlank { "gemi_document" }
        pendingSafExportBytes = MultiFormatAndCryptoEngine.renderTextToPaginatedA4PdfBytes(
            title = _editorTitle.value.ifBlank { "Gemi Workspace Document" },
            bodyText = _editorContent.value
        )
        pendingSafExportLabel = "$name.pdf"
        return pendingSafExportLabel
    }

    fun stageExportCurrentFileAsDocx(): String {
        val name = _editorTitle.value.substringBeforeLast('.').ifBlank { "gemi_document" }
        pendingSafExportBytes = MultiFormatAndCryptoEngine.writeMarkdownOrTextToDocxBytes(_editorContent.value)
        pendingSafExportLabel = "$name.docx"
        return pendingSafExportLabel
    }

    fun stageExportDiagnostics(format: String, onReady: (String) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            val logs = activeRepository.getDiagnosticLogsSync(500)
            val (fileName, bytes) = when (format.lowercase()) {
                "pdf" -> "gemi_diagnostics.pdf" to MultiFormatAndCryptoEngine.exportDiagnosticsToPdfBytes(logs)
                "csv" -> "gemi_diagnostics.csv" to MultiFormatAndCryptoEngine.exportDiagnosticsToCsv(logs).toByteArray()
                else -> "gemi_diagnostics.json" to MultiFormatAndCryptoEngine.exportDiagnosticsToJson(logs).toByteArray()
            }
            pendingSafExportBytes = bytes
            pendingSafExportLabel = fileName
            launch(Dispatchers.Main) { onReady(fileName) }
        }
    }

    fun completePendingSafExport(uri: Uri) {
        val bytes = pendingSafExportBytes ?: return
        val label = pendingSafExportLabel
        viewModelScope.launch(Dispatchers.IO) {
            val ok = MultiFormatAndCryptoEngine.writeBytesToUri(appContext, uri, bytes)
            pendingSafExportBytes = null
            _statusBanner.value = if (ok) "Exported $label" else "Export failed for $label"
        }
    }

    // Multi-Format Converter
    fun updateConverterInput(text: String) {
        _converterInput.value = text
    }

    fun loadActiveFileIntoConverter() {
        _converterInput.value = _editorContent.value
        _statusBanner.value = "Loaded ${_editorTitle.value.ifBlank { "editor buffer" }} into Converter"
    }

    fun runConversion(mode: String) {
        val input = _converterInput.value
        runCatching {
            val output = when (mode) {
                "CSV_TO_JSON" -> MultiFormatAndCryptoEngine.csvToJson(input)
                "JSON_TO_CSV" -> MultiFormatAndCryptoEngine.jsonToCsv(input)
                "CSV_TO_MD" -> MultiFormatAndCryptoEngine.csvToMarkdownTable(input)
                else -> input
            }
            _converterOutput.value = output
            _statusBanner.value = "Converted ($mode)"
        }.onFailure { e ->
            _statusBanner.value = "Conversion error: ${e.localizedMessage}"
        }
    }

    fun saveConvertedOutputAsFile(extension: String) {
        val out = _converterOutput.value
        if (out.isBlank()) return
        val base = _editorTitle.value.substringBeforeLast('.').ifBlank { "converted" }
        val candidateName = "${base}_converted.$extension"
        viewModelScope.launch(Dispatchers.IO) {
            val existingByName = activeRepository.getFileByName(candidateName)
            if (existingByName != null) {
                raiseDuplicateConflict(
                    existing = existingByName,
                    incomingFileName = candidateName,
                    incomingContent = out,
                    targetFormat = extension,
                    versionSummary = "Saved from Multi-Format Converter"
                )
            } else {
                val saved = activeRepository.saveWorkspaceFile(
                    name = candidateName,
                    format = extension,
                    content = out,
                    versionSummary = "Saved from Multi-Format Converter"
                )
                selectFile(saved)
                _statusBanner.value = "Saved ${saved.name}"
            }
        }
    }

    // Tasks & Encrypted Vault Notes
    fun updateVaultDraftTitle(title: String) {
        _vaultDraftTitle.value = title
    }

    fun updateVaultDraftBody(body: String) {
        _vaultDraftBody.value = body
    }

    fun appendDictatedTextToVaultDraft(spoken: String) {
        val clean = spoken.trim()
        if (clean.isEmpty()) return
        val current = _vaultDraftBody.value
        _vaultDraftBody.value = if (current.isBlank()) clean else "$current $clean"
        _statusBanner.value = "Dictated into Vault Note"
    }

    fun addQuickTask(title: String) {
        val clean = title.trim()
        if (clean.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            activeRepository.saveTask(title = clean, details = _vaultDraftBody.value.trim())
            _vaultDraftTitle.value = ""
            _vaultDraftBody.value = ""
            _statusBanner.value = "Added task '$clean'"
        }
    }

    fun saveEncryptedVaultNote() {
        val title = _vaultDraftTitle.value.trim().ifBlank { "Vault Note" }
        val body = _vaultDraftBody.value.trim()
        if (body.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            activeRepository.saveVaultNote(title = title, plainText = body, encryptAtRest = true)
            _vaultDraftTitle.value = ""
            _vaultDraftBody.value = ""
            _statusBanner.value = "Encrypted '$title' with AndroidKeyStore AES-256-GCM"
        }
    }

    fun toggleTaskDone(itemId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            activeRepository.toggleTaskCompleted(itemId)
        }
    }

    fun deleteTaskOrNote(itemId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            activeRepository.deleteTaskOrNote(itemId)
        }
    }

    fun decryptNotePreview(note: TaskAndNoteEntity): String =
        activeRepository.readVaultNotePlaintext(note)

    // Cloud Sync Queue (`[WM-02]`)
    fun queueActiveFileToDrive() {
        val id = _selectedFileId.value ?: return
        viewModelScope.launch(Dispatchers.IO) {
            activeRepository.enqueueDriveMultipartBackup(id)
            BridgeSyncWorker.enqueueOneTimeSync(appContext)
            _statusBanner.value = "Queued Drive v3 multipart backup ([WM-02])"
        }
    }

    fun queueActiveFileToGoogleDocsAst() {
        val id = _selectedFileId.value ?: return
        viewModelScope.launch(Dispatchers.IO) {
            activeRepository.enqueueGoogleDocsAstExport(id)
            BridgeSyncWorker.enqueueOneTimeSync(appContext)
            _statusBanner.value = "Queued Google Docs v1 AST export ([WM-02])"
        }
    }

    fun triggerSyncNow() {
        viewModelScope.launch(Dispatchers.IO) {
            val db = AppDatabase.getInstance(appContext)
            val summary = BridgeSyncWorker.drainPendingOperations(appContext, db.nexusWorkspaceDao())
            BridgeSyncWorker.enqueueOneTimeSync(appContext)
            _statusBanner.value =
                "[WM-02] Synced ${summary.completedCount}, deferred ${summary.deferredAuthCount}, retries ${summary.failedCount}"
        }
    }
}
