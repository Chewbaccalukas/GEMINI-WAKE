package com.example.nexus.ui

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.R
import com.example.ai.GeminiService
import com.example.data.db.AppDatabase
import com.example.data.model.ChatMessage
import com.example.data.model.ChatSession
import com.example.nexus.data.ChatThreadMessageEntity
import com.example.nexus.data.DiagnosticLogEntity
import com.example.nexus.data.FileVersionEntity
import com.example.nexus.data.NexusWorkspaceRepository
import com.example.nexus.data.SyncQueueOperationEntity
import com.example.nexus.data.TaskAndNoteEntity
import com.example.nexus.data.WorkspaceFileEntity
import com.example.nexus.engine.BatchRenamePreviewItem
import com.example.nexus.engine.BulkChatZipExporter
import com.example.nexus.engine.ChatExportFormat
import com.example.nexus.engine.ChatSessionTranscriptExporter
import com.example.nexus.engine.IntelligentExportFileNamer
import com.example.nexus.engine.MultiFormatAndCryptoEngine
import com.example.nexus.engine.PdfFontStyle
import com.example.nexus.engine.PdfMetadataEngine
import com.example.nexus.engine.PdfPreviewRenderer
import com.example.nexus.engine.RecentExportsBatchRenamer
import com.example.nexus.sync.BridgeSyncWorker
import com.example.studio.clipboard.LocalDiskVideoSnippetClipboard
import com.example.studio.conflict.ConflictAutoRenamer
import com.example.studio.conflict.ConflictResolutionAction
import com.example.studio.conflict.FileConflictState
import com.example.studio.conflict.ManualRenameValidationResult
import com.example.util.AppSettingsManager
import com.example.workspace.GoogleWorkspaceClient
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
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
import java.util.UUID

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

data class ChatExportSuccessEvent(
    val id: String = UUID.randomUUID().toString(),
    val fileName: String,
    val format: ChatExportFormat,
    val byteSize: Long,
    val destinationLabel: String,
    val driveStatusNote: String? = null
)

enum class SafExportRetryTarget {
    DIRECT_CHAT_SAF,
    DIALOG_CHAT_SAF,
    NONE
}

data class SafExportFailureEvent(
    val eventId: Long,
    val message: String,
    val canRetry: Boolean = true,
    val retryTarget: SafExportRetryTarget = SafExportRetryTarget.DIRECT_CHAT_SAF
)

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

    private val _isChatExportDialogOpen = MutableStateFlow(false)
    val isChatExportDialogOpen: StateFlow<Boolean> = _isChatExportDialogOpen.asStateFlow()

    private val _selectedChatExportFormat = MutableStateFlow(ChatExportFormat.PDF)
    val selectedChatExportFormat: StateFlow<ChatExportFormat> = _selectedChatExportFormat.asStateFlow()

    private val _isChatExportInProgress = MutableStateFlow(false)
    val isChatExportInProgress: StateFlow<Boolean> = _isChatExportInProgress.asStateFlow()

    private val _isWorkspacePdfExportInProgress = MutableStateFlow(false)
    val isWorkspacePdfExportInProgress: StateFlow<Boolean> = _isWorkspacePdfExportInProgress.asStateFlow()

    private val _isPdfGenerationInProgress = MutableStateFlow(false)
    val isPdfGenerationInProgress: StateFlow<Boolean> = _isPdfGenerationInProgress.asStateFlow()

    private val _pdfExportProgressLabel = MutableStateFlow<String?>(null)
    val pdfExportProgressLabel: StateFlow<String?> = _pdfExportProgressLabel.asStateFlow()

    private val _exportProgressFraction = MutableStateFlow<Float?>(null)
    val exportProgressFraction: StateFlow<Float?> = _exportProgressFraction.asStateFlow()

    private val _recentExports = MutableStateFlow<List<ChatSessionTranscriptExporter.RecentChatExportEntry>>(emptyList())
    val recentExports: StateFlow<List<ChatSessionTranscriptExporter.RecentChatExportEntry>> =
        _recentExports.asStateFlow()

    private val _selectedRecentExportIds = MutableStateFlow<Set<String>>(emptySet())
    val selectedRecentExportIds: StateFlow<Set<String>> = _selectedRecentExportIds.asStateFlow()

    private val _pdfPreviewSession = MutableStateFlow<PdfPreviewRenderer.PdfPreviewSession?>(null)
    val pdfPreviewSession: StateFlow<PdfPreviewRenderer.PdfPreviewSession?> = _pdfPreviewSession.asStateFlow()

    private val _selectedPdfFontStyle = MutableStateFlow(PdfFontStyle.SANS_SERIF)
    val selectedPdfFontStyle: StateFlow<PdfFontStyle> = _selectedPdfFontStyle.asStateFlow()

    private val _autoUploadToDriveEnabled = MutableStateFlow(false)
    val autoUploadToDriveEnabled: StateFlow<Boolean> = _autoUploadToDriveEnabled.asStateFlow()

    private val _isDriveAutoUploading = MutableStateFlow(false)
    val isDriveAutoUploading: StateFlow<Boolean> = _isDriveAutoUploading.asStateFlow()

    private val _lastDriveBackupStatus = MutableStateFlow<String?>(null)
    val lastDriveBackupStatus: StateFlow<String?> = _lastDriveBackupStatus.asStateFlow()

    private val _exportSuccessEvent = MutableStateFlow<ChatExportSuccessEvent?>(null)
    val exportSuccessEvent: StateFlow<ChatExportSuccessEvent?> = _exportSuccessEvent.asStateFlow()

    private val _headerExportSuccessActive = MutableStateFlow(false)
    val headerExportSuccessActive: StateFlow<Boolean> = _headerExportSuccessActive.asStateFlow()

    private val _safExportFailureEvent = MutableStateFlow<SafExportFailureEvent?>(null)
    val safExportFailureEvent: StateFlow<SafExportFailureEvent?> = _safExportFailureEvent.asStateFlow()

    private var headerExportSuccessJob: Job? = null
    private var safFailureEventCounter: Long = 0L

    @Volatile
    private var lastSafRetryTarget: SafExportRetryTarget = SafExportRetryTarget.DIRECT_CHAT_SAF

    @androidx.annotation.VisibleForTesting
    internal var safBytesWriterForTest: ((Context, Uri, ByteArray) -> Boolean)? = null

    private fun refreshPdfProgressFlag() {
        _isPdfGenerationInProgress.value =
            _isChatExportInProgress.value || _isWorkspacePdfExportInProgress.value
    }

    private fun resetExportProgressAndSuccessState() {
        headerExportSuccessJob?.cancel()
        _headerExportSuccessActive.value = false
        _isChatExportInProgress.value = false
        _isWorkspacePdfExportInProgress.value = false
        _exportProgressFraction.value = null
        _pdfExportProgressLabel.value = null
        refreshPdfProgressFlag()
    }

    private fun emitSafExportFailure(
        message: String,
        canRetry: Boolean = true,
        retryTarget: SafExportRetryTarget = lastSafRetryTarget
    ) {
        pendingSafExportBytes = null
        pendingSafExportFormat = null
        resetExportProgressAndSuccessState()
        _statusBanner.value = message
        _safExportFailureEvent.value = SafExportFailureEvent(
            eventId = ++safFailureEventCounter,
            message = message,
            canRetry = canRetry,
            retryTarget = retryTarget
        )
    }

    fun dismissSafExportFailure() {
        _safExportFailureEvent.value = null
    }

    fun reportSafExportFailure(
        message: String,
        canRetry: Boolean = true,
        retryTarget: SafExportRetryTarget = lastSafRetryTarget
    ) {
        emitSafExportFailure(
            message = message,
            canRetry = canRetry,
            retryTarget = retryTarget
        )
    }

    /**
     * Silently resets pending SAF payload and all progress indicators when the user cancels
     * the system document picker (`uri == null`).
     */
    fun cancelPendingSafExport() {
        pendingSafExportBytes = null
        pendingSafExportFormat = null
        pendingSafExportLabel = "export"
        resetExportProgressAndSuccessState()
    }

    private fun triggerHeaderExportSuccessPulse() {
        headerExportSuccessJob?.cancel()
        _headerExportSuccessActive.value = true
        headerExportSuccessJob = viewModelScope.launch {
            delay(2200L)
            _headerExportSuccessActive.value = false
        }
    }

    @androidx.annotation.VisibleForTesting
    internal fun setHeaderExportSuccessForTest(active: Boolean) {
        headerExportSuccessJob?.cancel()
        _headerExportSuccessActive.value = active
    }

    @androidx.annotation.VisibleForTesting
    internal fun setPdfGenerationInProgressForTest(
        active: Boolean,
        label: String? = null,
        progress: Float? = null
    ) {
        _isWorkspacePdfExportInProgress.value = active
        _pdfExportProgressLabel.value = label
        _exportProgressFraction.value = progress
        refreshPdfProgressFlag()
    }

    @Volatile
    private var pendingSafExportBytes: ByteArray? = null
    @Volatile
    private var pendingSafExportLabel: String = "export"
    @Volatile
    private var pendingSafExportFormat: ChatExportFormat? = null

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
        _selectedPdfFontStyle.value = ChatSessionTranscriptExporter.loadPdfFontStyle(appContext)
        _autoUploadToDriveEnabled.value = ChatSessionTranscriptExporter.isAutoUploadToDriveEnabled(appContext)
        viewModelScope.launch(Dispatchers.IO) {
            AppSettingsManager.ensureInitialized(appContext)
            if (!hasExplicitPostureUpdate) {
                _posture.value = NexusOverlayPosture.fromStored(AppSettingsManager.nexusOverlayMode.value)
            }
            activeRepository.ensureStarterSeedData()
            _recentExports.value = ChatSessionTranscriptExporter.loadRecentExports(appContext)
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
            withTimeout(60_000L) {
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
        val rawTitle = _editorTitle.value
        val body = _editorContent.value
        val fileName = IntelligentExportFileNamer.buildWorkspaceExportFileName(
            title = rawTitle,
            bodyContent = body,
            extension = "pdf"
        )
        pendingSafExportBytes = MultiFormatAndCryptoEngine.renderTextToPaginatedA4PdfBytes(
            title = rawTitle.ifBlank { "Gemi Workspace Document" },
            bodyText = body,
            fontStyle = _selectedPdfFontStyle.value,
            author = resolveExportAuthor()
        )
        pendingSafExportLabel = fileName
        pendingSafExportFormat = null
        return pendingSafExportLabel
    }

    fun stageExportCurrentFileAsPdfAsync(onReady: (String) -> Unit) {
        if (_isWorkspacePdfExportInProgress.value) return
        val rawTitle = _editorTitle.value
        val body = _editorContent.value
        val fontStyle = _selectedPdfFontStyle.value
        val author = resolveExportAuthor()
        val fileName = IntelligentExportFileNamer.buildWorkspaceExportFileName(
            title = rawTitle,
            bodyContent = body,
            extension = "pdf"
        )
        viewModelScope.launch(Dispatchers.IO) {
            _isWorkspacePdfExportInProgress.value = true
            _pdfExportProgressLabel.value = "Generating Formatted PDF ($fileName)…"
            refreshPdfProgressFlag()
            try {
                val bytes = MultiFormatAndCryptoEngine.renderTextToPaginatedA4PdfBytes(
                    title = rawTitle.ifBlank { "Gemi Workspace Document" },
                    bodyText = body,
                    fontStyle = fontStyle,
                    author = author
                )
                pendingSafExportBytes = bytes
                pendingSafExportLabel = fileName
                pendingSafExportFormat = null
                withContext(Dispatchers.Main) {
                    onReady(fileName)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                emitSafExportFailure(
                    message = appContext.getString(
                        R.string.nexus_saf_export_failed_generation,
                        t.localizedMessage ?: appContext.getString(R.string.nexus_saf_export_failed_unexpected)
                    ),
                    canRetry = false,
                    retryTarget = SafExportRetryTarget.NONE
                )
            } finally {
                _isWorkspacePdfExportInProgress.value = false
                _pdfExportProgressLabel.value = null
                refreshPdfProgressFlag()
            }
        }
    }

    fun stageExportCurrentFileAsDocx(): String {
        val rawTitle = _editorTitle.value
        val body = _editorContent.value
        val fileName = IntelligentExportFileNamer.buildWorkspaceExportFileName(
            title = rawTitle,
            bodyContent = body,
            extension = "docx"
        )
        pendingSafExportBytes = MultiFormatAndCryptoEngine.writeMarkdownOrTextToDocxBytes(body)
        pendingSafExportLabel = fileName
        return pendingSafExportLabel
    }

    fun stageExportDiagnostics(format: String, onReady: (String) -> Unit) {
        val isPdf = format.equals("pdf", ignoreCase = true)
        viewModelScope.launch(Dispatchers.IO) {
            if (isPdf) {
                _isWorkspacePdfExportInProgress.value = true
                _pdfExportProgressLabel.value = "Generating Diagnostics PDF…"
                refreshPdfProgressFlag()
            }
            try {
                val logs = activeRepository.getDiagnosticLogsSync(500)
                val (fileName, bytes) = when (format.lowercase()) {
                    "pdf" -> "gemi_diagnostics.pdf" to MultiFormatAndCryptoEngine.exportDiagnosticsToPdfBytes(logs)
                    "csv" -> "gemi_diagnostics.csv" to MultiFormatAndCryptoEngine.exportDiagnosticsToCsv(logs).toByteArray()
                    else -> "gemi_diagnostics.json" to MultiFormatAndCryptoEngine.exportDiagnosticsToJson(logs).toByteArray()
                }
                pendingSafExportBytes = bytes
                pendingSafExportLabel = fileName
                withContext(Dispatchers.Main) { onReady(fileName) }
            } finally {
                if (isPdf) {
                    _isWorkspacePdfExportInProgress.value = false
                    _pdfExportProgressLabel.value = null
                    refreshPdfProgressFlag()
                }
            }
        }
    }

    fun openChatExportDialog() {
        _isChatExportDialogOpen.value = true
        _exportSuccessEvent.value = null
        viewModelScope.launch(Dispatchers.IO) {
            val loaded = ChatSessionTranscriptExporter.loadRecentExports(appContext)
            _recentExports.value = loaded
            pruneSelectedRecentIds(loaded)
        }
    }

    fun dismissChatExportDialog() {
        _isChatExportDialogOpen.value = false
        _selectedRecentExportIds.value = emptySet()
        _exportSuccessEvent.value = null
    }

    fun selectChatExportFormat(format: ChatExportFormat) {
        _selectedChatExportFormat.value = format
    }

    fun selectPdfFontStyle(fontStyle: PdfFontStyle) {
        _selectedPdfFontStyle.value = fontStyle
        ChatSessionTranscriptExporter.savePdfFontStyle(appContext, fontStyle)
        _statusBanner.value = "PDF font style set to ${fontStyle.displayLabel}"
    }

    fun setAutoUploadToDriveEnabled(enabled: Boolean) {
        _autoUploadToDriveEnabled.value = enabled
        ChatSessionTranscriptExporter.setAutoUploadToDriveEnabled(appContext, enabled)
        if (!enabled) {
            _lastDriveBackupStatus.value = null
        }
        _statusBanner.value = if (enabled) {
            "Auto-upload to Drive/Gemi enabled"
        } else {
            "Auto-upload to Drive paused"
        }
    }

    fun clearExportSuccessEvent() {
        _exportSuccessEvent.value = null
    }

    fun resolveExportAuthor(): String {
        val user = runCatching { Firebase.auth.currentUser }.getOrNull()
        val display = user?.displayName?.trim()?.takeIf { it.isNotBlank() }
        val email = user?.email?.trim()?.takeIf { it.isNotBlank() }
        return display ?: email ?: "Gemi User"
    }

    fun applyBatchRenameToRecentExports(
        previews: List<BatchRenamePreviewItem>,
        onComplete: (Int) -> Unit = {}
    ) {
        if (previews.isEmpty()) {
            onComplete(0)
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val result = RecentExportsBatchRenamer.applyBatchRename(
                context = appContext,
                allRecentEntries = _recentExports.value,
                previews = previews
            )
            _recentExports.value = result.updatedEntries
            _selectedRecentExportIds.value = emptySet()
            _statusBanner.value = if (result.renamedCount > 0) {
                "Renamed ${result.renamedCount} export file${if (result.renamedCount == 1) "" else "s"}"
            } else {
                "No filenames changed"
            }
            withContext(Dispatchers.Main) {
                onComplete(result.renamedCount)
            }
        }
    }

    private fun launchDriveAutoUploadIfEnabled(
        fileName: String,
        mimeType: String,
        bytes: ByteArray,
        subjectDescription: String?
    ) {
        if (!_autoUploadToDriveEnabled.value || bytes.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            _isDriveAutoUploading.value = true
            _lastDriveBackupStatus.value = "Backing up $fileName to Drive/Gemi…"
            try {
                val client = GoogleWorkspaceClient.testOverrideClient ?: GoogleWorkspaceClient()
                val cachedFolderId = ChatSessionTranscriptExporter.loadGemiDriveFolderId(appContext)
                val response = client.uploadChatExportToGemiFolder(
                    fileName = fileName,
                    mimeType = mimeType,
                    contentBytes = bytes,
                    cachedFolderId = cachedFolderId,
                    description = subjectDescription,
                    context = appContext
                )
                val status = response.optString("status")
                when (status) {
                    "ok" -> {
                        val folderId = response.optString("folderId")
                        if (folderId.isNotBlank()) {
                            ChatSessionTranscriptExporter.saveGemiDriveFolderId(appContext, folderId)
                        }
                        val folderName = response.optString("folderName").ifBlank {
                            GoogleWorkspaceClient.GEMI_DEDICATED_FOLDER_NAME
                        }
                        val note = "Backed up to Drive/$folderName"
                        _lastDriveBackupStatus.value = note
                        _statusBanner.value = "$note ($fileName)"
                        val currentEvent = _exportSuccessEvent.value
                        if (currentEvent != null && currentEvent.fileName == fileName) {
                            _exportSuccessEvent.value = currentEvent.copy(driveStatusNote = note)
                        }
                    }
                    "unauthorized" -> {
                        val note = "Drive sign-in needed to back up to Gemi folder"
                        _lastDriveBackupStatus.value = note
                        val currentEvent = _exportSuccessEvent.value
                        if (currentEvent != null && currentEvent.fileName == fileName) {
                            _exportSuccessEvent.value = currentEvent.copy(driveStatusNote = note)
                        }
                    }
                    else -> {
                        val err = response.optString("error").ifBlank { "Drive backup failed" }
                        _lastDriveBackupStatus.value = err
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _lastDriveBackupStatus.value = t.localizedMessage ?: "Drive backup failed"
            } finally {
                _isDriveAutoUploading.value = false
            }
        }
    }

    fun toggleRecentExportSelection(entryId: String) {
        val current = _selectedRecentExportIds.value.toMutableSet()
        if (!current.add(entryId)) {
            current.remove(entryId)
        }
        _selectedRecentExportIds.value = current
    }

    fun toggleSelectAllRecentExports() {
        val availableIds = _recentExports.value.map { it.id }.toSet()
        _selectedRecentExportIds.value = if (_selectedRecentExportIds.value.size >= availableIds.size && availableIds.isNotEmpty()) {
            emptySet()
        } else {
            availableIds
        }
    }

    fun clearRecentExportSelection() {
        _selectedRecentExportIds.value = emptySet()
    }

    private fun pruneSelectedRecentIds(entries: List<ChatSessionTranscriptExporter.RecentChatExportEntry>) {
        val validIds = entries.map { it.id }.toSet()
        _selectedRecentExportIds.value = _selectedRecentExportIds.value.intersect(validIds)
    }

    fun generatePdfPreviewModal(
        context: Context,
        chat: ChatSession?,
        messages: List<ChatMessage>,
        exportTimestampMs: Long = System.currentTimeMillis()
    ) {
        val exportable = ChatSessionTranscriptExporter.filterAndNormalizeMessages(messages)
        if (exportable.isEmpty()) {
            _statusBanner.value = "No messages in current chat to preview"
            return
        }
        val fontStyle = _selectedPdfFontStyle.value
        val author = resolveExportAuthor()
        viewModelScope.launch(Dispatchers.IO) {
            _isChatExportInProgress.value = true
            _exportProgressFraction.value = 0.05f
            _pdfExportProgressLabel.value = "Generating PDF preview…"
            refreshPdfProgressFlag()
            try {
                _pdfPreviewSession.value?.closeCleanup()
                val session = PdfPreviewRenderer.openPreviewSession(
                    context = context,
                    chat = chat,
                    messages = messages,
                    exportedAtMs = exportTimestampMs,
                    fontStyle = fontStyle,
                    authorName = author,
                    onProgress = { fraction, label ->
                        _exportProgressFraction.value = fraction
                        _pdfExportProgressLabel.value = label
                    }
                )
                _pdfPreviewSession.value = session
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _statusBanner.value = "PDF preview failed: ${t.localizedMessage ?: "unexpected error"}"
            } finally {
                _isChatExportInProgress.value = false
                _exportProgressFraction.value = null
                _pdfExportProgressLabel.value = null
                refreshPdfProgressFlag()
            }
        }
    }

    fun dismissPdfPreviewModal() {
        val active = _pdfPreviewSession.value
        _pdfPreviewSession.value = null
        if (active != null) {
            viewModelScope.launch(Dispatchers.IO) {
                active.closeCleanup()
            }
        }
    }

    fun confirmSaveFromPdfPreview(
        onReady: (mimeType: String, suggestedFileName: String) -> Unit
    ) {
        val session = _pdfPreviewSession.value ?: return
        viewModelScope.launch(Dispatchers.IO) {
            pendingSafExportBytes = session.pdfBytes
            pendingSafExportLabel = session.fileName
            pendingSafExportFormat = ChatExportFormat.PDF
            val updatedRecent = ChatSessionTranscriptExporter.recordRecentExport(
                context = appContext,
                chatTitle = session.chatTitle,
                format = ChatExportFormat.PDF,
                fileName = session.fileName,
                messageCount = session.messageCount,
                bytes = session.pdfBytes,
                exportedAtMs = session.exportedAtMs
            )
            _recentExports.value = updatedRecent
            pruneSelectedRecentIds(updatedRecent)
            _exportSuccessEvent.value = ChatExportSuccessEvent(
                fileName = session.fileName,
                format = ChatExportFormat.PDF,
                byteSize = session.pdfBytes.size.toLong(),
                destinationLabel = "Created • Choose save location"
            )
            launchDriveAutoUploadIfEnabled(
                fileName = session.fileName,
                mimeType = ChatExportFormat.PDF.mimeType,
                bytes = session.pdfBytes,
                subjectDescription = "Gemi chat PDF: ${session.chatTitle}"
            )
            _pdfPreviewSession.value = null
            session.closeCleanup()
            withContext(Dispatchers.Main) {
                onReady(ChatExportFormat.PDF.mimeType, session.fileName)
            }
        }
    }

    fun confirmShareFromPdfPreview(
        context: Context,
        onLaunchShareIntent: ((Intent) -> Unit)? = null
    ) {
        val session = _pdfPreviewSession.value ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val tempFile = ChatSessionTranscriptExporter.writeTempChatExportBytesFile(
                context = context,
                fileName = session.fileName,
                bytes = session.pdfBytes,
                nowMs = session.exportedAtMs
            )
            val updatedRecent = ChatSessionTranscriptExporter.recordRecentExport(
                context = appContext,
                chatTitle = session.chatTitle,
                format = ChatExportFormat.PDF,
                fileName = session.fileName,
                messageCount = session.messageCount,
                bytes = session.pdfBytes,
                exportedAtMs = session.exportedAtMs
            )
            _recentExports.value = updatedRecent
            pruneSelectedRecentIds(updatedRecent)
            _exportSuccessEvent.value = ChatExportSuccessEvent(
                fileName = session.fileName,
                format = ChatExportFormat.PDF,
                byteSize = session.pdfBytes.size.toLong(),
                destinationLabel = "Shared"
            )
            launchDriveAutoUploadIfEnabled(
                fileName = session.fileName,
                mimeType = ChatExportFormat.PDF.mimeType,
                bytes = session.pdfBytes,
                subjectDescription = "Gemi chat PDF: ${session.chatTitle}"
            )
            val shareIntent = ChatSessionTranscriptExporter.createShareChatExportIntent(
                context = context,
                exportedFile = tempFile,
                format = ChatExportFormat.PDF,
                chatTitle = session.chatTitle
            )
            _pdfPreviewSession.value = null
            _isChatExportDialogOpen.value = false
            _statusBanner.value = "Ready to share ${session.fileName}"
            session.closeCleanup()
            withContext(Dispatchers.Main) {
                if (onLaunchShareIntent != null) {
                    onLaunchShareIntent(shareIntent)
                } else {
                    context.startActivity(shareIntent)
                }
            }
        }
    }

    fun stageArbitrarySafExport(
        bytes: ByteArray,
        fileName: String,
        mimeType: String
    ) {
        pendingSafExportBytes = bytes
        pendingSafExportLabel = fileName
        pendingSafExportFormat = if (mimeType.contains("pdf", ignoreCase = true)) {
            ChatExportFormat.PDF
        } else {
            ChatExportFormat.PLAIN_TEXT
        }
    }

    fun toggleChatExportFormat() {
        val next = if (_selectedChatExportFormat.value == ChatExportFormat.PDF) {
            ChatExportFormat.PLAIN_TEXT
        } else {
            ChatExportFormat.PDF
        }
        selectChatExportFormat(next)
        _statusBanner.value = if (next == ChatExportFormat.PDF) {
            "Export format: A4 PDF"
        } else {
            "Export format: Plain Text (.txt)"
        }
    }

    fun exportCurrentChatDirectToSaf(
        chat: ChatSession?,
        messages: List<ChatMessage>,
        exportTimestampMs: Long = System.currentTimeMillis(),
        onReady: (mimeType: String, suggestedFileName: String) -> Unit
    ) {
        headerExportSuccessJob?.cancel()
        _headerExportSuccessActive.value = false
        lastSafRetryTarget = SafExportRetryTarget.DIRECT_CHAT_SAF
        stageChatSessionExportForSaf(
            chat = chat,
            messages = messages,
            format = _selectedChatExportFormat.value,
            exportTimestampMs = exportTimestampMs,
            retryTarget = SafExportRetryTarget.DIRECT_CHAT_SAF,
            onReady = onReady
        )
    }

    fun stageChatSessionExportForSaf(
        chat: ChatSession?,
        messages: List<ChatMessage>,
        format: ChatExportFormat,
        exportTimestampMs: Long = System.currentTimeMillis(),
        retryTarget: SafExportRetryTarget = SafExportRetryTarget.DIALOG_CHAT_SAF,
        onReady: (mimeType: String, suggestedFileName: String) -> Unit
    ) {
        lastSafRetryTarget = retryTarget
        val exportable = ChatSessionTranscriptExporter.filterAndNormalizeMessages(messages)
        if (exportable.isEmpty()) {
            emitSafExportFailure(
                message = appContext.getString(R.string.nexus_saf_export_failed_empty),
                canRetry = false,
                retryTarget = retryTarget
            )
            return
        }
        val fontStyle = _selectedPdfFontStyle.value
        val author = resolveExportAuthor()
        viewModelScope.launch(Dispatchers.IO) {
            headerExportSuccessJob?.cancel()
            _headerExportSuccessActive.value = false
            _isChatExportInProgress.value = true
            _exportProgressFraction.value = 0.08f
            _pdfExportProgressLabel.value = if (format == ChatExportFormat.PDF) {
                "Generating Formatted PDF document…"
            } else {
                "Generating Plain Text (.txt) transcript…"
            }
            refreshPdfProgressFlag()
            try {
                val suggestedName = ChatSessionTranscriptExporter.buildSuggestedExportFileName(
                    chatTitle = chat?.title,
                    format = format,
                    timestampMs = exportTimestampMs,
                    messages = messages
                )
                val bytes = ChatSessionTranscriptExporter.generateExportBytes(
                    chat = chat,
                    messages = messages,
                    format = format,
                    exportedAtMs = exportTimestampMs,
                    fontStyle = fontStyle,
                    authorName = author,
                    onProgress = { fraction, label ->
                        _exportProgressFraction.value = fraction
                        _pdfExportProgressLabel.value = label
                    }
                )
                pendingSafExportBytes = bytes
                pendingSafExportLabel = suggestedName
                pendingSafExportFormat = format
                val updatedRecent = ChatSessionTranscriptExporter.recordRecentExport(
                    context = appContext,
                    chatTitle = chat?.title,
                    format = format,
                    fileName = suggestedName,
                    messageCount = exportable.size,
                    bytes = bytes,
                    exportedAtMs = exportTimestampMs
                )
                _recentExports.value = updatedRecent
                pruneSelectedRecentIds(updatedRecent)

                val metadataSubject = PdfMetadataEngine.buildChatPdfMetadata(
                    chat = chat,
                    messages = messages,
                    fontStyle = fontStyle,
                    exportedAtMs = exportTimestampMs,
                    authorOverride = author
                ).subject
                _exportSuccessEvent.value = ChatExportSuccessEvent(
                    fileName = suggestedName,
                    format = format,
                    byteSize = bytes.size.toLong(),
                    destinationLabel = "Created • Ready to save"
                )
                launchDriveAutoUploadIfEnabled(
                    fileName = suggestedName,
                    mimeType = format.mimeType,
                    bytes = bytes,
                    subjectDescription = metadataSubject
                )

                withContext(Dispatchers.Main) {
                    onReady(format.mimeType, suggestedName)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                emitSafExportFailure(
                    message = appContext.getString(
                        R.string.nexus_saf_export_failed_generation,
                        t.localizedMessage ?: appContext.getString(R.string.nexus_saf_export_failed_unexpected)
                    ),
                    canRetry = true,
                    retryTarget = retryTarget
                )
            } finally {
                _isChatExportInProgress.value = false
                _exportProgressFraction.value = null
                _pdfExportProgressLabel.value = null
                refreshPdfProgressFlag()
            }
        }
    }

    fun exportAndShareChatSession(
        context: Context,
        chat: ChatSession?,
        messages: List<ChatMessage>,
        format: ChatExportFormat,
        exportTimestampMs: Long = System.currentTimeMillis(),
        onLaunchShareIntent: ((Intent) -> Unit)? = null
    ) {
        val exportable = ChatSessionTranscriptExporter.filterAndNormalizeMessages(messages)
        if (exportable.isEmpty()) {
            _statusBanner.value = "No messages in current chat to share"
            return
        }
        val fontStyle = _selectedPdfFontStyle.value
        val author = resolveExportAuthor()
        viewModelScope.launch(Dispatchers.IO) {
            _isChatExportInProgress.value = true
            _exportProgressFraction.value = 0.08f
            _pdfExportProgressLabel.value = if (format == ChatExportFormat.PDF) {
                "Generating Formatted PDF document…"
            } else {
                "Generating Plain Text (.txt) transcript…"
            }
            refreshPdfProgressFlag()
            try {
                val exportedFile = ChatSessionTranscriptExporter.writeTempChatExportFile(
                    context = context,
                    chat = chat,
                    messages = messages,
                    format = format,
                    exportedAtMs = exportTimestampMs,
                    fontStyle = fontStyle,
                    authorName = author,
                    onProgress = { fraction, label ->
                        _exportProgressFraction.value = fraction
                        _pdfExportProgressLabel.value = label
                    }
                )
                val exportedBytes = runCatching { exportedFile.readBytes() }.getOrDefault(ByteArray(0))
                if (exportedBytes.isNotEmpty()) {
                    val updatedRecent = ChatSessionTranscriptExporter.recordRecentExport(
                        context = appContext,
                        chatTitle = chat?.title,
                        format = format,
                        fileName = exportedFile.name,
                        messageCount = exportable.size,
                        bytes = exportedBytes,
                        exportedAtMs = exportTimestampMs
                    )
                    _recentExports.value = updatedRecent
                    pruneSelectedRecentIds(updatedRecent)

                    val metadataSubject = PdfMetadataEngine.buildChatPdfMetadata(
                        chat = chat,
                        messages = messages,
                        fontStyle = fontStyle,
                        exportedAtMs = exportTimestampMs,
                        authorOverride = author
                    ).subject
                    _exportSuccessEvent.value = ChatExportSuccessEvent(
                        fileName = exportedFile.name,
                        format = format,
                        byteSize = exportedBytes.size.toLong(),
                        destinationLabel = "Ready to share"
                    )
                    triggerHeaderExportSuccessPulse()
                    launchDriveAutoUploadIfEnabled(
                        fileName = exportedFile.name,
                        mimeType = format.mimeType,
                        bytes = exportedBytes,
                        subjectDescription = metadataSubject
                    )
                }
                val shareIntent = ChatSessionTranscriptExporter.createShareChatExportIntent(
                    context = context,
                    exportedFile = exportedFile,
                    format = format,
                    chatTitle = chat?.title
                )
                delay(320)
                _isChatExportDialogOpen.value = false
                _statusBanner.value = "Ready to share ${exportedFile.name}"
                withContext(Dispatchers.Main) {
                    if (onLaunchShareIntent != null) {
                        onLaunchShareIntent(shareIntent)
                    } else {
                        context.startActivity(shareIntent)
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _statusBanner.value = "Share failed: ${t.localizedMessage ?: "unexpected error"}"
            } finally {
                _isChatExportInProgress.value = false
                _exportProgressFraction.value = null
                _pdfExportProgressLabel.value = null
                refreshPdfProgressFlag()
            }
        }
    }

    fun stageBulkZipExportForSaf(
        onReady: (mimeType: String, suggestedFileName: String) -> Unit
    ) {
        val selectedIds = _selectedRecentExportIds.value
        val selectedEntries = _recentExports.value.filter { it.id in selectedIds }
        if (selectedEntries.isEmpty()) {
            _statusBanner.value = "Select at least one recent export to package into ZIP"
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            _isChatExportInProgress.value = true
            _exportProgressFraction.value = 0.10f
            _pdfExportProgressLabel.value = "Packaging ${selectedEntries.size} conversations into ZIP…"
            refreshPdfProgressFlag()
            try {
                val result = BulkChatZipExporter.buildBulkZipArchive(
                    entries = selectedEntries,
                    onProgress = { fraction, label ->
                        _exportProgressFraction.value = fraction
                        _pdfExportProgressLabel.value = label
                    }
                )
                if (result.includedCount == 0 || result.zipBytes.isEmpty()) {
                    emitSafExportFailure(
                        message = "Selected export files are no longer available",
                        canRetry = false,
                        retryTarget = SafExportRetryTarget.NONE
                    )
                    return@launch
                }
                lastSafRetryTarget = SafExportRetryTarget.NONE
                pendingSafExportBytes = result.zipBytes
                pendingSafExportLabel = result.zipFileName
                _selectedRecentExportIds.value = emptySet()
                _isChatExportDialogOpen.value = false
                withContext(Dispatchers.Main) {
                    onReady(BulkChatZipExporter.ZIP_MIME_TYPE, result.zipFileName)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                emitSafExportFailure(
                    message = "Bulk ZIP export failed: ${t.localizedMessage ?: appContext.getString(R.string.nexus_saf_export_failed_unexpected)}",
                    canRetry = false,
                    retryTarget = SafExportRetryTarget.NONE
                )
            } finally {
                _isChatExportInProgress.value = false
                _exportProgressFraction.value = null
                _pdfExportProgressLabel.value = null
                refreshPdfProgressFlag()
            }
        }
    }

    fun exportAndShareBulkZip(
        context: Context,
        onLaunchShareIntent: ((Intent) -> Unit)? = null
    ) {
        val selectedIds = _selectedRecentExportIds.value
        val selectedEntries = _recentExports.value.filter { it.id in selectedIds }
        if (selectedEntries.isEmpty()) {
            _statusBanner.value = "Select at least one recent export to share as ZIP"
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            _isChatExportInProgress.value = true
            _exportProgressFraction.value = 0.10f
            _pdfExportProgressLabel.value = "Packaging ${selectedEntries.size} conversations into ZIP…"
            refreshPdfProgressFlag()
            try {
                val result = BulkChatZipExporter.buildBulkZipArchive(
                    entries = selectedEntries,
                    onProgress = { fraction, label ->
                        _exportProgressFraction.value = fraction
                        _pdfExportProgressLabel.value = label
                    }
                )
                if (result.includedCount == 0 || result.zipBytes.isEmpty()) {
                    _statusBanner.value = "Selected export files are no longer available"
                    return@launch
                }
                val zipFile = BulkChatZipExporter.writeTempBulkZipFile(
                    context = context,
                    zipFileName = result.zipFileName,
                    zipBytes = result.zipBytes
                )
                val shareIntent = BulkChatZipExporter.createShareBulkZipIntent(
                    context = context,
                    zipFile = zipFile,
                    includedCount = result.includedCount
                )
                _selectedRecentExportIds.value = emptySet()
                _isChatExportDialogOpen.value = false
                _statusBanner.value = "Ready to share ${result.zipFileName}"
                withContext(Dispatchers.Main) {
                    if (onLaunchShareIntent != null) {
                        onLaunchShareIntent(shareIntent)
                    } else {
                        context.startActivity(shareIntent)
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _statusBanner.value = "Bulk ZIP share failed: ${t.localizedMessage ?: "unexpected error"}"
            } finally {
                _isChatExportInProgress.value = false
                _exportProgressFraction.value = null
                _pdfExportProgressLabel.value = null
                refreshPdfProgressFlag()
            }
        }
    }

    fun stageRecentExportRedownloadForSaf(
        entry: ChatSessionTranscriptExporter.RecentChatExportEntry,
        onReady: (mimeType: String, suggestedFileName: String) -> Unit
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val bytes = ChatSessionTranscriptExporter.readRecentExportBytes(entry)
            if (bytes == null) {
                _recentExports.value = ChatSessionTranscriptExporter.loadRecentExports(appContext)
                _statusBanner.value = "File ${entry.fileName} is no longer available"
                return@launch
            }
            pendingSafExportBytes = bytes
            pendingSafExportLabel = entry.fileName
            _isChatExportDialogOpen.value = false
            withContext(Dispatchers.Main) {
                onReady(entry.format.mimeType, entry.fileName)
            }
        }
    }

    fun shareRecentExport(
        context: Context,
        entry: ChatSessionTranscriptExporter.RecentChatExportEntry,
        onLaunchShareIntent: ((Intent) -> Unit)? = null
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val file = java.io.File(entry.filePath)
            if (!file.exists()) {
                _recentExports.value = ChatSessionTranscriptExporter.loadRecentExports(appContext)
                _statusBanner.value = "File ${entry.fileName} is no longer available"
                return@launch
            }
            val shareIntent = ChatSessionTranscriptExporter.createShareChatExportIntent(
                context = context,
                exportedFile = file,
                format = entry.format,
                chatTitle = entry.chatTitle
            )
            _isChatExportDialogOpen.value = false
            _statusBanner.value = "Sharing ${entry.fileName}"
            withContext(Dispatchers.Main) {
                if (onLaunchShareIntent != null) {
                    onLaunchShareIntent(shareIntent)
                } else {
                    context.startActivity(shareIntent)
                }
            }
        }
    }

    fun openRecentExport(
        context: Context,
        entry: ChatSessionTranscriptExporter.RecentChatExportEntry,
        onLaunchIntent: ((Intent) -> Unit)? = null
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val file = java.io.File(entry.filePath)
            val viewIntent = ChatSessionTranscriptExporter.createViewRecentExportIntent(context, entry)
            if (!file.exists() || viewIntent == null) {
                _recentExports.value = ChatSessionTranscriptExporter.loadRecentExports(appContext)
                _statusBanner.value = "File ${entry.fileName} is no longer available"
                return@launch
            }
            val fallbackShare = ChatSessionTranscriptExporter.createShareChatExportIntent(
                context = context,
                exportedFile = file,
                format = entry.format,
                chatTitle = entry.chatTitle
            )
            _isChatExportDialogOpen.value = false
            withContext(Dispatchers.Main) {
                if (onLaunchIntent != null) {
                    onLaunchIntent(viewIntent)
                } else {
                    runCatching {
                        context.startActivity(viewIntent)
                    }.onFailure {
                        context.startActivity(fallbackShare)
                    }
                }
            }
        }
    }

    fun completePendingSafExport(uri: Uri) {
        val bytes = pendingSafExportBytes
        if (bytes == null) {
            emitSafExportFailure(
                message = appContext.getString(R.string.nexus_saf_export_failed_write, pendingSafExportLabel),
                canRetry = true,
                retryTarget = lastSafRetryTarget
            )
            return
        }
        val label = pendingSafExportLabel
        val stagedFormat = pendingSafExportFormat
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val writer = safBytesWriterForTest ?: { ctx, targetUri, payload ->
                    MultiFormatAndCryptoEngine.writeBytesToUri(ctx, targetUri, payload)
                }
                val ok = runCatching { writer(appContext, uri, bytes) }.getOrDefault(false)
                pendingSafExportBytes = null
                pendingSafExportFormat = null
                if (ok) {
                    _isChatExportInProgress.value = false
                    _isWorkspacePdfExportInProgress.value = false
                    _exportProgressFraction.value = null
                    _pdfExportProgressLabel.value = null
                    refreshPdfProgressFlag()
                    _statusBanner.value = "Exported $label"
                    if (stagedFormat != null) {
                        val existingDriveNote = _exportSuccessEvent.value
                            ?.takeIf { it.fileName == label }
                            ?.driveStatusNote
                        _exportSuccessEvent.value = ChatExportSuccessEvent(
                            fileName = label,
                            format = stagedFormat,
                            byteSize = bytes.size.toLong(),
                            destinationLabel = "Saved to device",
                            driveStatusNote = existingDriveNote
                        )
                    }
                    triggerHeaderExportSuccessPulse()
                } else {
                    emitSafExportFailure(
                        message = appContext.getString(R.string.nexus_saf_export_failed_write, label),
                        canRetry = true,
                        retryTarget = lastSafRetryTarget
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                emitSafExportFailure(
                    message = appContext.getString(R.string.nexus_saf_export_failed_write, label),
                    canRetry = true,
                    retryTarget = lastSafRetryTarget
                )
            }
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
