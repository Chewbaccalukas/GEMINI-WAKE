package com.example.ui.screens

import androidx.activity.compose.BackHandler
import kotlinx.coroutines.launch
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.runtime.collectAsState
import com.example.ui.components.gemiLightBorder
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material3.FilledTonalButton
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccessTime
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowForward
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Hearing
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Logout
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Workspaces
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Search
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import com.example.R
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.TextButton
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.Switch
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material.icons.filled.Storage
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import com.example.importer.ImportProgressState
import com.example.ui.components.ChatImportProgressBanner
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.model.ChatSession
import com.example.ui.components.VoiceWaveformVisualizer
import com.example.ui.components.WakeWordListeningStatusBanner
import com.example.ui.components.WakeWordSessionBarChartCard
import com.example.ui.components.WeeklyActivityHeatmapCard
import com.example.ui.components.computeWeeklyActivityHeatmap
import com.example.ui.components.getIconForName

import android.widget.Toast
import androidx.compose.material.icons.filled.History
import androidx.compose.ui.platform.LocalContext
import com.example.ui.components.ChatStopwatchItemToggle
import com.example.voice.VoiceEngineMode
import com.example.ui.components.WebSearchAndHistoryBar
import com.example.util.NetworkConnectionState
import com.example.util.VoiceCommandHistoryEntry
import com.example.util.WebLinkHistoryEntry

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
fun HomeScreen(
    chats: List<ChatSession>,
    isListening: Boolean,
    audioRmsDb: Float,
    statusMessage: String,
    lastHeardText: String,
    defaultPersistenceEnabled: Boolean = true,
    preserveCacheAcrossSessions: Boolean = true,
    heartbeatPingOnlyMode: Boolean = true,
    isHandsFreeActive: Boolean = false,
    dictateTrigger: String = "Dictate",
    sendTrigger: String = "Send",
    heartbeatTrigger: String = "Heartbeat",
    activeTimerChatIds: Set<Long> = emptySet(),
    liveTrackedSeconds: Map<Long, Long> = emptyMap(),
    voiceEngineMode: VoiceEngineMode = VoiceEngineMode.GEMINI_ORION,
    isOrionVoicePlaying: Boolean = false,
    onSetVoiceEngineMode: (VoiceEngineMode) -> Unit = {},
    onPlayOrionTestSample: () -> Unit = {},
    onToggleDefaultPersistence: (Boolean) -> Unit = {},
    onTogglePreserveCacheAcrossSessions: (Boolean) -> Unit = {},
    onToggleHeartbeatPingOnlyMode: (Boolean) -> Unit = {},
    onToggleHandsFree: (Boolean) -> Unit = {},
    onToggleListening: () -> Unit,
    onSelectChat: (Long) -> Unit,
    onCreateChat: () -> Unit,
    onEditChat: (ChatSession) -> Unit,
    onDeleteChat: (Long) -> Unit,
    onSetDefaultWakeChat: (Long) -> Unit,
    onOpenWakeSettings: () -> Unit,
    onOpenNeuralVoicesSettings: () -> Unit = {},
    onOpenCustomDictationSettings: () -> Unit = {},
    onOpenImportDialog: () -> Unit,
    onOpenCouplerDialog: () -> Unit = {},
    onToggleChatTimer: (Long) -> Unit = {},
    onResetChatTimer: (Long) -> Unit = {},
    importProgressState: ImportProgressState = ImportProgressState(),
    onCancelImport: () -> Unit = {},
    appTheme: com.example.ui.theme.AppTheme = com.example.ui.theme.AppTheme.SYSTEM,
    onSetAppTheme: (com.example.ui.theme.AppTheme) -> Unit = {},
    onNavigateToHistory: () -> Unit = {},
    onOpenControlSheet: () -> Unit = {},
    onPowerExit: () -> Unit = {},
    networkState: NetworkConnectionState = NetworkConnectionState.ONLINE_WIFI,
    onRefreshNetwork: () -> Unit = {},
    webLinkHistory: List<WebLinkHistoryEntry> = emptyList(),
    onSubmitWebSearchOrUrl: (String) -> Unit = {},
    onOpenWebHistoryEntry: (WebLinkHistoryEntry) -> Unit = {},
    onDeleteWebHistoryEntry: (String) -> Unit = {},
    onClearAllWebHistory: () -> Unit = {},
    voiceCommandHistory: List<VoiceCommandHistoryEntry> = emptyList(),
    onUseVoiceCommandTranscript: (VoiceCommandHistoryEntry) -> Unit = {},
    onDeleteVoiceCommandEntry: (String) -> Unit = {},
    onClearAllVoiceCommands: () -> Unit = {},
    onClearCorruptedHistory: () -> Unit = {},
    onTextInputFocusChanged: (Boolean) -> Unit = {},
    isSleepMode: Boolean = false,
    sleepModeReason: String = "",
    wakeReadyVisualCue: com.example.ui.WakeReadyCueState? = null,
    onEnterSleepMode: () -> Unit = {},
    onExitSleepMode: () -> Unit = {},
    onDismissWakeReadyCue: () -> Unit = {},
    onNavigateToSettings: () -> Unit = {},
    onOpenHiddenSyncDiagnostics: () -> Unit = {},
    onNavigateToWakeWordStudio: () -> Unit = {},
    onNavigateToDiagnostics: () -> Unit = {},
    userEmail: String? = null,
    userDisplayName: String? = null,
    cloudSyncStatus: String = "Synced with Cloud Firestore",
    onSyncNow: () -> Unit = {},
    onSignOut: () -> Unit = {},
    sessionStatisticsState: com.example.ui.SessionStatisticsUiState? = null,
    onSelectStatisticsDateRange: (com.example.ui.components.StatisticsDateRange) -> Unit = {},
    onQuickShareCsv: () -> Unit = {},
    onCreateNewWakeTargetChat: (title: String, wakePhrase: String) -> Unit = { _, _ -> },
    onOpenBackupExportDialog: () -> Unit = {},
    favoriteChatIds: Set<Long> = emptySet(),
    onToggleFavoriteChat: (Long) -> Unit = {},
    onOpenWakeFavoritesPicker: () -> Unit = {},
    pinnedChatIds: Set<Long> = emptySet(),
    onTogglePinChat: (Long) -> Unit = {},
    chatCategoryMap: Map<Long, String> = emptyMap(),
    chatTagsMap: Map<Long, Set<String>> = emptyMap(),
    availableCategories: List<String> = com.example.util.AppSettingsManager.DEFAULT_CHAT_CATEGORIES,
    onOpenBufferBridgeDialog: () -> Unit = {},
    onOpenSyncCompanionRelay: () -> Unit = {},
    onOpenCloudBackupVault: () -> Unit = {},
    onOpenTasksWindow: () -> Unit = {},
    onOpenRedditStudio: () -> Unit = {},
    onOpenRedditWatcher: () -> Unit = {},
    cleanMainScreenModeEnabled: Boolean = false,
    onToggleCleanMode: (Boolean) -> Unit = {},
    onClearChatThread: (Long) -> Unit = {},
    externalSelectedCategoryFilter: String? = null,
    onSelectCategoryFilter: ((String?) -> Unit)? = null,
    offlineQuestQueueingEnabled: Boolean? = null,
    pendingOfflineSyncCount: Int = 0,
    onToggleOfflineQuestQueueing: (() -> Unit)? = null,
    onNavigateToVoiceInteractionHistory: (() -> Unit)? = null,
    batteryOptimizationStatus: com.example.voice.BatteryOptimizationStatus? = null,
    isBatteryOptimizationBannerVisible: Boolean = false,
    onOpenBatterySettings: (() -> Unit)? = null,
    onShowBatteryDetailsDialog: (() -> Unit)? = null,
    onDismissBatteryBanner: (() -> Unit)? = null,
    savedContacts: List<com.example.util.ContactChatProfile> = emptyList(),
    allMessages: List<com.example.data.model.ChatMessage> = emptyList(),
    onLaunchSystemContactPicker: () -> Unit = {},
    onOpenOrInitiateContactChat: (com.example.util.ContactChatProfile) -> Unit = {},
    onAddManualContactChat: (displayName: String, customWakeWord: String, pinChat: Boolean) -> Unit = { _, _, _ -> },
    onTogglePinContactChat: (com.example.util.ContactChatProfile) -> Unit = {},
    onDeleteContactProfile: (com.example.util.ContactChatProfile) -> Unit = {},
    searchQuery: String = "",
    onSearchQueryChange: ((String) -> Unit)? = null,
    deepSearchMatchedChatIds: Set<Long> = emptySet(),
    deepSearchMessageSnippets: Map<Long, String> = emptyMap(),
    searchHistory: List<String> = emptyList(),
    onRecordSearchQuery: (String) -> Unit = {},
    onSelectSearchHistoryQuery: (String) -> Unit = {},
    onDeleteSearchHistoryQuery: (String) -> Unit = {},
    onClearSearchHistory: () -> Unit = {},
    activeRemindersByChatId: Map<Long, List<com.example.reminder.ChatReminder>> = emptyMap(),
    onAssignChatFolder: (chatId: Long, folder: String) -> Unit = { _, _ -> },
    onSwitchProfile: ((chatId: Long, openChat: Boolean) -> Unit)? = null,
    geminiModelTier: com.example.util.GeminiModelTier? = null,
    onSetGeminiModelTier: ((com.example.util.GeminiModelTier) -> Unit)? = null,
    geminiProcessingMode: com.example.util.GeminiProcessingMode? = null,
    onSetGeminiProcessingMode: ((com.example.util.GeminiProcessingMode) -> Unit)? = null,
    onVoiceToTextSearch: (() -> Unit)? = null,
    isVoiceToTextActive: Boolean = false,
    voiceToTextLiveTranscript: String = "",
    bufferMetrics: com.example.cache.BufferMetrics = com.example.cache.BufferMetrics(),
    onFlushRamBuffer: () -> Unit = {},
    isWakeRadarOpen: Boolean? = null,
    onToggleWakeRadar: (() -> Unit)? = null,
    onCloseWakeRadar: (() -> Unit)? = null,
    isAnalyticsDrawerOpen: Boolean? = null,
    onToggleAnalyticsDrawer: (() -> Unit)? = null,
    onCloseAnalyticsDrawer: (() -> Unit)? = null,
    isCloudSyncFlushing: Boolean = false,
    onFlushToCloud: () -> Unit = onSyncNow,
    activateTextInputEvent: Long = 0L,
    voiceActivityState: com.example.voice.VoiceActivityIndicatorState? = null,
    onToggleActivityListening: (() -> Unit)? = null,
    onCancelPendingActivityConfirmation: () -> Unit = {},
    onOpenVoiceDiagnostics: () -> Unit = onNavigateToDiagnostics,
    onLaunchArchiveImportPicker: (() -> Unit)? = null,
    onOpenAnalyticsDashboard: (() -> Unit)? = null,
    onBargeInVoice: (() -> Unit)? = null,
    onExplicitStopVoice: (() -> Unit)? = null,
    onOpenImportExportHub: () -> Unit = onOpenImportDialog,
    miniAudioState: com.example.ui.components.MiniAudioPlayerUiState = com.example.ui.components.MiniAudioPlayerUiState(),
    onToggleMiniAudioPlayPause: () -> Unit = {},
    onStopAndDismissMiniAudio: () -> Unit = {},
    renderCategoryCollapsedEdgePill: Boolean = true,
    onOpenWorkbenchHub: () -> Unit = { com.example.ui.workbench.WorkbenchOverlayController.openHubSheet() }
) {
    val context = LocalContext.current
    val globalGeminiModelTier by com.example.util.AppSettingsManager.geminiModelTier.collectAsState()
    val effectiveGeminiModelTier = geminiModelTier ?: globalGeminiModelTier
    val globalGeminiProcessingMode by com.example.util.AppSettingsManager.geminiProcessingMode.collectAsState()
    val effectiveGeminiProcessingMode = geminiProcessingMode ?: globalGeminiProcessingMode
    val globalOfflineQueueing by com.example.util.AppSettingsManager.offlineQuestQueueingEnabled.collectAsState()
    val effectiveOfflineCacheMode = offlineQuestQueueingEnabled ?: globalOfflineQueueing
    val lowPowerMode by com.example.util.AppSettingsManager.lowPowerModeEnabled.collectAsState()
    var selectedCategoryFilter by rememberSaveable { mutableStateOf(externalSelectedCategoryFilter) }
    androidx.compose.runtime.LaunchedEffect(externalSelectedCategoryFilter) {
        if (onSelectCategoryFilter != null && selectedCategoryFilter != externalSelectedCategoryFilter) {
            selectedCategoryFilter = externalSelectedCategoryFilter
        }
    }
    var localSearchQuery by rememberSaveable { mutableStateOf(searchQuery) }
    androidx.compose.runtime.LaunchedEffect(searchQuery) {
        if (onSearchQueryChange != null && localSearchQuery != searchQuery) {
            localSearchQuery = searchQuery
        }
    }
    val effectiveSearchQuery = when {
        isVoiceToTextActive && voiceToTextLiveTranscript.isNotBlank() -> voiceToTextLiveTranscript
        onSearchQueryChange != null -> searchQuery
        else -> localSearchQuery
    }

    var selectedTagFilter by rememberSaveable { mutableStateOf<String?>(null) }
    var isSideCategoryBarCollapsed by rememberSaveable { mutableStateOf(true) }
    val homeEdgeCategoriesSignal by com.example.ui.components.GlobalDrawerController.toggleCategoriesEdgeEvent.collectAsState()
    var lastHandledHomeEdgeCategoriesSignal by remember { mutableStateOf(homeEdgeCategoriesSignal) }
    androidx.compose.runtime.LaunchedEffect(homeEdgeCategoriesSignal) {
        if (homeEdgeCategoriesSignal > lastHandledHomeEdgeCategoriesSignal) {
            lastHandledHomeEdgeCategoriesSignal = homeEdgeCategoriesSignal
            isSideCategoryBarCollapsed = !isSideCategoryBarCollapsed
        }
    }
    // Isolated local fallback state when HomeScreen is rendered standalone in unit tests without ViewModel binding;
    // never reset by RMS, heartbeat, or route changes.
    var localWakeRadarOpen by rememberSaveable { mutableStateOf(false) }
    var localAnalyticsDrawerOpen by rememberSaveable { mutableStateOf(false) }
    var localAnalyticsDrawerOpenedEpochMs by rememberSaveable { mutableStateOf(0L) }
    val effectiveWakeRadarOpen = isWakeRadarOpen ?: localWakeRadarOpen
    val effectiveAnalyticsDrawerOpen = isAnalyticsDrawerOpen ?: localAnalyticsDrawerOpen
    val toggleWakeRadarAction: () -> Unit = {
        if (onToggleWakeRadar != null) {
            onToggleWakeRadar()
        } else {
            localWakeRadarOpen = !localWakeRadarOpen
        }
    }
    val closeWakeRadarAction: () -> Unit = {
        if (onCloseWakeRadar != null) {
            onCloseWakeRadar()
        } else {
            localWakeRadarOpen = false
        }
    }
    val toggleAnalyticsDrawerAction: () -> Unit = {
        if (onToggleAnalyticsDrawer != null) {
            onToggleAnalyticsDrawer()
        } else {
            val now = System.currentTimeMillis()
            if (!localAnalyticsDrawerOpen) {
                localAnalyticsDrawerOpen = true
                localAnalyticsDrawerOpenedEpochMs = now
            } else {
                if (now - localAnalyticsDrawerOpenedEpochMs >= 350L) {
                    localAnalyticsDrawerOpen = false
                }
            }
        }
    }
    val closeAnalyticsDrawerAction: () -> Unit = {
        if (onCloseAnalyticsDrawer != null) {
            onCloseAnalyticsDrawer()
        } else {
            val now = System.currentTimeMillis()
            if (now - localAnalyticsDrawerOpenedEpochMs >= 350L) {
                localAnalyticsDrawerOpen = false
            }
        }
    }
    var showOverflowMenu by remember { mutableStateOf(false) }
    var showFabActionMenu by rememberSaveable { mutableStateOf(false) }
    var showClearThreadPickerDialog by remember { mutableStateOf(false) }
    val homeListState = rememberLazyListState()
    var isHomeSearchFocused by remember { mutableStateOf(false) }
    val homeSearchFocusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current
    val homeView = androidx.compose.ui.platform.LocalView.current
    val completedImportNotice by com.example.importer.ZipChatImportPipeline.lastCompletedImportNotice.collectAsState()
    var lastHandledImportNoticeId by rememberSaveable { mutableStateOf("") }
    androidx.compose.runtime.LaunchedEffect(completedImportNotice?.noticeId) {
        val notice = completedImportNotice
        if (notice != null && notice.noticeId != lastHandledImportNoticeId) {
            lastHandledImportNoticeId = notice.noticeId
            selectedCategoryFilter = null
            onSelectCategoryFilter?.invoke(null)
            selectedTagFilter = null
            localSearchQuery = ""
            onSearchQueryChange?.invoke("")
            runCatching { homeListState.scrollToItem(0) }
        }
    }
    androidx.compose.runtime.LaunchedEffect(activateTextInputEvent) {
        if (activateTextInputEvent > 0L) {
            runCatching { homeSearchFocusRequester.requestFocus() }
            keyboardController?.show()
        }
    }
    val isNexusTabVisible by com.example.util.AppSettingsManager.nexusTabVisible.collectAsState()
    val isChatProfileTabVisible by com.example.util.AppSettingsManager.chatProfileTabVisible.collectAsState()
    val isChatProfileTabPinned by com.example.util.AppSettingsManager.chatProfileTabPinned.collectAsState()
    val homeCoroutineScope = androidx.compose.runtime.rememberCoroutineScope()
    val sensitivityWizardFlow = remember(context) {
        com.example.util.WakeWordDataStoreManager.observeSensitivityWizardState(context)
    }
    val sensitivityWizardPersisted by sensitivityWizardFlow.collectAsState(
        initial = com.example.util.WakeWordDataStoreManager.sensitivityWizardPersistedState.value
    )

    val filteredChats = remember(
        chats,
        effectiveSearchQuery,
        selectedCategoryFilter,
        selectedTagFilter,
        chatCategoryMap,
        chatTagsMap,
        pinnedChatIds,
        deepSearchMatchedChatIds,
        allMessages
    ) {
        val cleanQuery = effectiveSearchQuery.trim()
        val matched = chats.filter { chat ->
            val effectiveAssignedCat = chatCategoryMap[chat.id]?.takeIf { it.isNotBlank() }
                ?: chat.category.ifBlank { "General" }
            val matchesMessageHistory = cleanQuery.isNotEmpty() && (
                deepSearchMatchedChatIds.contains(chat.id) ||
                    allMessages.any { msg -> msg.chatId == chat.id && msg.content.contains(cleanQuery, ignoreCase = true) }
                )
            val matchesSearch = cleanQuery.isEmpty() ||
                chat.title.contains(cleanQuery, ignoreCase = true) ||
                (chat.summary?.contains(cleanQuery, ignoreCase = true) == true) ||
                chat.wakeWord.contains(cleanQuery, ignoreCase = true) ||
                effectiveAssignedCat.contains(cleanQuery, ignoreCase = true) ||
                matchesMessageHistory
            val matchesCat = com.example.ui.components.matchesCategoryFilter(
                chat = chat,
                categoryFilter = selectedCategoryFilter,
                assignedCategory = effectiveAssignedCat,
                tags = chatTagsMap[chat.id].orEmpty()
            )
            val matchesTag = selectedTagFilter.isNullOrBlank() ||
                chatTagsMap[chat.id]?.any { it.equals(selectedTagFilter, ignoreCase = true) } == true
            matchesSearch && matchesCat && matchesTag
        }
        com.example.util.AppSettingsManager.sortChatsWithPinnedFirst(
            chats = matched,
            pinnedIds = pinnedChatIds
        )
    }

    val allKnownTags = remember(chatTagsMap) {
        (com.example.util.AppSettingsManager.DEFAULT_SUGGESTED_TAGS + chatTagsMap.values.flatten())
            .map { it.trim().removePrefix("#").lowercase() }
            .filter { it.isNotBlank() }
            .distinct()
    }

    var chatPendingClearChannelHistory by remember { mutableStateOf<ChatSession?>(null) }

    val targetChat = chatPendingClearChannelHistory
    if (targetChat != null) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { chatPendingClearChannelHistory = null },
            modifier = Modifier.testTag("home_confirm_clear_channel_history_dialog"),
            title = {
                Text(
                    text = "Clear Channel History?",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                )
            },
            text = {
                Text(
                    text = "Clear all messages in \"${targetChat.title}\"? Your wake word, greeting, and channel settings will be kept.",
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                androidx.compose.material3.TextButton(
                    onClick = {
                        chatPendingClearChannelHistory = null
                        onClearChatThread(targetChat.id)
                        Toast.makeText(
                            context,
                            "Cleared channel history for \"${targetChat.title}\"",
                            Toast.LENGTH_SHORT
                        ).show()
                    },
                    modifier = Modifier.testTag("home_confirm_clear_channel_history_button")
                ) {
                    Text("Clear History", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(
                    onClick = { chatPendingClearChannelHistory = null },
                    modifier = Modifier.testTag("home_cancel_clear_channel_history_button")
                ) {
                    Text("Cancel")
                }
            }
        )
    }

    if (showClearThreadPickerDialog) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { showClearThreadPickerDialog = false },
            modifier = Modifier.testTag("clear_thread_picker_dialog"),
            title = {
                Text(
                    text = "Select Chat Thread to Clear",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                )
            },
            text = {
                if (chats.isEmpty()) {
                    Text(
                        text = "No chat threads available to clear.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(260.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(chats, key = { "clear_pick_${it.id}" }) { chatSession ->
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable {
                                        onClearChatThread(chatSession.id)
                                        showClearThreadPickerDialog = false
                                        Toast.makeText(
                                            context,
                                            "Cleared messages in \"${chatSession.title}\"",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                    .testTag("clear_thread_option_${chatSession.id}")
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = chatSession.title,
                                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                                        )
                                        Text(
                                            text = "Wake word: \"${chatSession.wakeWord}\"",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Icon(
                                        imageVector = Icons.Default.Delete,
                                        contentDescription = "Clear messages in ${chatSession.title}",
                                        tint = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { showClearThreadPickerDialog = false },
                    modifier = Modifier.testTag("clear_thread_cancel_button")
                ) {
                    Text("Cancel")
                }
            }
        )
    }

    val hasGlobalDrawerHost = com.example.ui.components.LocalHasGlobalDrawerHost.current
    val globalDrawerActions = com.example.ui.components.LocalGlobalDrawerActions.current
    val isStandaloneLeftDrawerOpen by com.example.ui.components.GlobalDrawerController.isLeftNavDrawerOpen.collectAsState()
    val isRightQuickDrawerOpen by com.example.ui.components.GlobalDrawerController.isRightQuickActionDrawerOpen.collectAsState()
    val anyGlobalDrawerOpen = isStandaloneLeftDrawerOpen ||
        isRightQuickDrawerOpen ||
        globalDrawerActions.isLeftNavDrawerOpen ||
        globalDrawerActions.isRightQuickActionDrawerOpen

    BackHandler(enabled = showFabActionMenu && !anyGlobalDrawerOpen) {
        showFabActionMenu = false
    }

    BackHandler(enabled = effectiveWakeRadarOpen && !anyGlobalDrawerOpen && !showFabActionMenu) {
        closeWakeRadarAction()
    }

    androidx.compose.foundation.layout.BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .onKeyEvent { keyEvent ->
                if (!isHomeSearchFocused &&
                    com.example.ui.components.isPlainEnterKey(keyEvent) &&
                    keyEvent.nativeKeyEvent.repeatCount == 0
                ) {
                    if (keyEvent.type == KeyEventType.KeyDown) {
                        runCatching { homeSearchFocusRequester.requestFocus() }
                        keyboardController?.show()
                    }
                    true
                } else {
                    false
                }
            }
    ) {
    val isCompactLandscape = com.example.ui.components.isCompactPhoneLandscape(maxWidth, maxHeight)
    val isCompactPhoneWidth = maxWidth < 600.dp

    val homeSecondaryControlsBlock: @Composable () -> Unit = {
        Column(modifier = Modifier.fillMaxWidth()) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        FilterChip(
                            selected = effectiveWakeRadarOpen,
                            onClick = toggleWakeRadarAction,
                            label = {
                                Text(
                                    text = stringResource(R.string.home_wake_radar_panel_title),
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Default.Hearing,
                                    contentDescription = stringResource(R.string.home_wake_radar_toggle_desc),
                                    modifier = Modifier.size(18.dp)
                                )
                            },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("home_wake_radar_toggle_button")
                                .minimumInteractiveComponentSize()
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        )

                        FilterChip(
                            selected = effectiveAnalyticsDrawerOpen,
                            onClick = toggleAnalyticsDrawerAction,
                            label = {
                                Text(
                                    text = stringResource(R.string.home_analytics_drawer_panel_title),
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Default.Tune,
                                    contentDescription = stringResource(R.string.home_analytics_drawer_toggle_desc),
                                    modifier = Modifier.size(18.dp)
                                )
                            },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("home_analytics_drawer_toggle_button")
                                .minimumInteractiveComponentSize()
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        )
                    }

                    com.example.ui.components.TurnBufferGaugeAndFlushBar(
                        metrics = bufferMetrics,
                        onFlushRamBuffer = onFlushRamBuffer,
                        tagPrefix = "home",
                        onOpenBufferDialog = onOpenBufferBridgeDialog,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                    )
                    OutlinedTextField(
                        value = effectiveSearchQuery,
                        onValueChange = { updated ->
                            localSearchQuery = updated
                            onSearchQueryChange?.invoke(updated)
                        },
                        placeholder = {
                            Text(
                                text = "Deep search chats, messages, topics, or wake words...",
                                style = MaterialTheme.typography.bodySmall
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Default.Search,
                                contentDescription = "Search Chats and Message History",
                                tint = MaterialTheme.colorScheme.primary
                            )
                        },
                        trailingIcon = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(end = 4.dp)
                            ) {
                                if (effectiveSearchQuery.isNotEmpty()) {
                                    IconButton(
                                        onClick = {
                                            localSearchQuery = ""
                                            onSearchQueryChange?.invoke("")
                                        },
                                        modifier = Modifier
                                            .minimumInteractiveComponentSize()
                                            .pointerHoverIcon(PointerIcon.Hand)
                                            .testTag("home_search_clear_button")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Clear,
                                            contentDescription = "Clear Search Query"
                                        )
                                    }
                                }
                                if (onVoiceToTextSearch != null) {
                                    IconButton(
                                        onClick = {
                                            onVoiceToTextSearch.invoke()
                                        },
                                        modifier = Modifier
                                            .minimumInteractiveComponentSize()
                                            .pointerHoverIcon(PointerIcon.Hand)
                                            .testTag("home_search_voice_to_text_button")
                                    ) {
                                        Icon(
                                            imageVector = if (isVoiceToTextActive) Icons.Default.Hearing else Icons.Default.Mic,
                                            contentDescription = if (isVoiceToTextActive) "Stop voice-to-text input" else "Start voice-to-text input",
                                            tint = if (isVoiceToTextActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        },
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                            imeAction = androidx.compose.ui.text.input.ImeAction.Search
                        ),
                        keyboardActions = androidx.compose.foundation.text.KeyboardActions(
                            onSearch = {
                                if (effectiveSearchQuery.isNotBlank()) {
                                    onRecordSearchQuery(effectiveSearchQuery.trim())
                                }
                            }
                        ),
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        textStyle = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 4.dp)
                            .focusRequester(homeSearchFocusRequester)
                            .onFocusChanged { focusState ->
                                isHomeSearchFocused = focusState.isFocused
                                onTextInputFocusChanged(focusState.isFocused)
                            }
                            .testTag("home_search_bar")
                    )

                    if (searchHistory.isNotEmpty()) {
                        LazyRow(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("home_search_history_row"),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            item(key = "recent_search_label") {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        imageVector = Icons.Default.History,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(13.dp)
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        text = "Recent:",
                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            items(
                                items = searchHistory,
                                key = { "search_history_chip_$it" }
                            ) { recentTerm ->
                                val isSelectedQuery = effectiveSearchQuery.trim().equals(recentTerm, ignoreCase = true)
                                Surface(
                                    shape = RoundedCornerShape(999.dp),
                                    color = if (isSelectedQuery) {
                                        MaterialTheme.colorScheme.primaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)
                                    },
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(999.dp))
                                        .clickable {
                                            localSearchQuery = recentTerm
                                            onSearchQueryChange?.invoke(recentTerm)
                                            onSelectSearchHistoryQuery(recentTerm)
                                        }
                                        .testTag("home_search_history_chip_${recentTerm.lowercase().replace(" ", "_")}")
                                ) {
                                    Row(
                                        modifier = Modifier.padding(start = 10.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = recentTerm,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (isSelectedQuery) {
                                                MaterialTheme.colorScheme.onPrimaryContainer
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            },
                                            maxLines = 1
                                        )
                                        Spacer(modifier = Modifier.width(2.dp))
                                        Box(
                                            contentAlignment = Alignment.Center,
                                            modifier = Modifier
                                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                                .minimumInteractiveComponentSize()
                                                .clickable { onDeleteSearchHistoryQuery(recentTerm) }
                                                .testTag("delete_search_history_chip_${recentTerm.lowercase().replace(" ", "_")}")
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Clear,
                                                contentDescription = "Remove $recentTerm from recent searches",
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(14.dp)
                                            )
                                        }
                                    }
                                }
                            }
                            item(key = "clear_all_recent_searches") {
                                TextButton(
                                    onClick = onClearSearchHistory,
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .minimumInteractiveComponentSize()
                                        .testTag("clear_all_search_history_button")
                                ) {
                                    Text(
                                        text = "Clear",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 2. Sticky Horizontal Category / Folder Filter Bar ("All", "General", "Work", "Personal", "Projects")
            com.example.ui.components.StickyHorizontalCategoryFilterBar(
                selectedCategory = selectedCategoryFilter,
                onSelectCategory = { newCategory ->
                    selectedCategoryFilter = newCategory
                    onSelectCategoryFilter?.invoke(newCategory)
                },
                chats = chats,
                chatCategoryMap = chatCategoryMap,
                chatTagsMap = chatTagsMap,
                availableCategories = availableCategories
            )

            // 2b. Quick-Access Online/Offline Mode Toggle & Gemini Model Tier Bar
            com.example.ui.components.HomeGeminiModelTierDropdownBar(
                selectedTier = effectiveGeminiModelTier,
                onSelectTier = { selected ->
                    if (onSetGeminiModelTier != null) {
                        onSetGeminiModelTier(selected)
                    } else {
                        com.example.util.AppSettingsManager.setGeminiModelTier(context, selected)
                    }
                },
                selectedProcessingMode = effectiveGeminiProcessingMode,
                onSelectProcessingMode = { mode ->
                    if (onSetGeminiProcessingMode != null) {
                        onSetGeminiProcessingMode(mode)
                    } else {
                        com.example.util.AppSettingsManager.setGeminiProcessingMode(context, mode)
                    }
                }
            )

            // 3. Compact, Auto-Hiding & Pinnable Chat Profiles Switcher (collapses on scroll, typing, or 4s idle)
            com.example.ui.components.CompactAutoHideChatProfileBar(
                chats = chats,
                tagPrefix = "home",
                isScrolling = homeListState.isScrollInProgress,
                isTyping = isHomeSearchFocused && effectiveSearchQuery.isNotEmpty(),
                onSelectProfile = { profileChat ->
                    if (onSwitchProfile != null) {
                        onSwitchProfile(profileChat.id, false)
                    } else {
                        onSetDefaultWakeChat(profileChat.id)
                    }
                },
                onCreateProfile = onCreateChat
            )
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            Column(modifier = Modifier.fillMaxWidth()) {
                TopAppBar(
                    navigationIcon = {
                        Box(modifier = Modifier.padding(end = 4.dp)) {
                            com.example.ui.components.TopBarLeftNavDrawerButton()
                        }
                    },
                    title = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(32.dp)
                                    .clip(CircleShape)
                                    .background(
                                        Brush.linearGradient(
                                            listOf(Color(0xFF38BDF8), Color(0xFFA855F7))
                                        )
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.AutoAwesome,
                                    contentDescription = null,
                                    tint = Color.White,
                                    modifier = Modifier.size(17.dp)
                                )
                            }
                            Column {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Text(
                                        text = "Gemini Wake",
                                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                        maxLines = 1,
                                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false)
                                    )
                                }
                                Text(
                                    text = when {
                                        lowPowerMode -> "Low Power Mode • UI Mic Ready"
                                        isSleepMode -> "Sleep mode"
                                        isListening -> "Hands-Free Active"
                                        isHandsFreeActive -> "Reconnecting / Paused"
                                        else -> "Standby"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = when {
                                        lowPowerMode -> Color(0xFFF59E0B)
                                        isListening && !isSleepMode -> Color(0xFF10B981)
                                        isHandsFreeActive && !isSleepMode -> Color(0xFFF59E0B)
                                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    maxLines = 1
                                )
                            }
                        }
                    },
                    actions = {
                        val adaptiveSyncResetPillEnabled by com.example.util.AppSettingsManager.adaptiveSyncResetPillEnabled.collectAsStateWithLifecycle()
                        com.example.ui.components.AdaptiveSyncPillRestoreChip(
                            visible = !adaptiveSyncResetPillEnabled && !cleanMainScreenModeEnabled,
                            onClick = { com.example.util.AppSettingsManager.setAdaptiveSyncResetPillEnabled(context, true) },
                            testTag = "home_restore_sync_pill_chip"
                        )

                        // Cloud Backup & Restore Vault Top-Bar Icon
                        IconButton(
                            onClick = onOpenCloudBackupVault,
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("home_cloud_summary_drawer_toggle")
                        ) {
                            Box(contentAlignment = Alignment.TopEnd) {
                                Icon(
                                    imageVector = Icons.Default.CloudDone,
                                    contentDescription = "Open Cloud Backup & Restore Vault",
                                    tint = MaterialTheme.colorScheme.primary
                                )
                                Box(
                                    modifier = Modifier
                                        .size(7.dp)
                                        .clip(CircleShape)
                                        .background(
                                            if (!userEmail.isNullOrBlank()) Color(0xFF10B981)
                                            else MaterialTheme.colorScheme.primary
                                        )
                                )
                            }
                        }

                        if (!isCompactPhoneWidth) {
                            com.example.ui.components.TopBarClockTrackerDrawerButton()
                        }

                        val settingsHaptic = androidx.compose.ui.platform.LocalHapticFeedback.current
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(48.dp)
                                .minimumInteractiveComponentSize()
                                .clip(CircleShape)
                                .combinedClickable(
                                    onClickLabel = "Open Settings",
                                    onLongClickLabel = "Open hidden Room-to-Firestore sync diagnostics",
                                    onClick = onNavigateToSettings,
                                    onLongClick = {
                                        settingsHaptic.performHapticFeedback(
                                            androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress
                                        )
                                        onOpenHiddenSyncDiagnostics()
                                    }
                                )
                                .testTag("home_settings_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Settings,
                                contentDescription = stringResource(R.string.settings_button_cd),
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }

                        if (!isCompactPhoneWidth) {
                            // Clean Mode Toggle Button (Inline on >= 600dp tablets; overflow menu on < 600dp phones)
                            IconButton(
                                onClick = { onToggleCleanMode(!cleanMainScreenModeEnabled) },
                                modifier = Modifier
                                    .size(48.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("clean_mode_toggle_button")
                            ) {
                                Icon(
                                    imageVector = if (cleanMainScreenModeEnabled) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                    contentDescription = "Toggle main screen UI overlays",
                                    tint = if (cleanMainScreenModeEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        // Top-Bar 3-Dot Overflow Drop-Down Menu
                        Box {
                            IconButton(
                                onClick = { showOverflowMenu = true },
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("home_overflow_menu_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.MoreVert,
                                    contentDescription = "More Actions Menu",
                                    tint = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            DropdownMenu(
                                expanded = showOverflowMenu,
                                onDismissRequest = { showOverflowMenu = false },
                                modifier = Modifier.gemiLightBorder(
                                    surfaceTarget = com.example.haptics.LightBorderSurfaceTarget.HOME_MENUS,
                                    cornerRadius = 12.dp
                                )
                            ) {
                                DropdownMenuItem(
                                    text = { Text("Workbench 5-Pillar Hub") },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Default.Workspaces,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary
                                        )
                                    },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .minimumInteractiveComponentSize()
                                        .testTag("home_menu_workbench_hub"),
                                    onClick = {
                                        showOverflowMenu = false
                                        onOpenWorkbenchHub()
                                    }
                                )
                                if (isCompactPhoneWidth) {
                                    DropdownMenuItem(
                                        text = { Text("Clocks & Trackers Drawer") },
                                        leadingIcon = {
                                            Icon(
                                                Icons.Default.AccessTime,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary
                                            )
                                        },
                                        modifier = Modifier
                                            .defaultMinSize(minHeight = 48.dp)
                                            .minimumInteractiveComponentSize()
                                            .testTag("home_menu_clock_tracker_drawer"),
                                        onClick = {
                                            showOverflowMenu = false
                                            com.example.ui.components.GlobalDrawerController.openRightQuickActionDrawer()
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                if (cleanMainScreenModeEnabled) {
                                                    "Show Overlays (Exit Clean Mode)"
                                                } else {
                                                    "Clean Mode (Hide Overlays)"
                                                }
                                            )
                                        },
                                        leadingIcon = {
                                            Icon(
                                                if (cleanMainScreenModeEnabled) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary
                                            )
                                        },
                                        modifier = Modifier
                                            .defaultMinSize(minHeight = 48.dp)
                                            .minimumInteractiveComponentSize()
                                            .testTag("clean_mode_toggle_button"),
                                        onClick = {
                                            showOverflowMenu = false
                                            onToggleCleanMode(!cleanMainScreenModeEnabled)
                                        }
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text("Diagnostic Log") },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Default.BugReport,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary
                                        )
                                    },
                                    modifier = Modifier.testTag("home_menu_diagnostic_log"),
                                    onClick = {
                                        showOverflowMenu = false
                                        onNavigateToDiagnostics()
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Two-Tier Buffer Settings") },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Default.Storage,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary
                                        )
                                    },
                                    modifier = Modifier.testTag("home_menu_buffer_settings"),
                                    onClick = {
                                        showOverflowMenu = false
                                        onOpenBufferBridgeDialog()
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Sync Companion Relay") },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Default.Sync,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary
                                        )
                                    },
                                    modifier = Modifier.testTag("home_menu_sync_companion_relay"),
                                    onClick = {
                                        showOverflowMenu = false
                                        onOpenSyncCompanionRelay()
                                    }
                                )
                                DropdownMenuItem(
                                    text = {
                                        val isSyncPillVisible = com.example.util.AppSettingsManager.adaptiveSyncResetPillEnabled.collectAsStateWithLifecycle().value
                                        Text(
                                            if (isSyncPillVisible) {
                                                "Hide Floating Sync Reset Pill"
                                            } else {
                                                "Show Floating Sync Reset Pill"
                                            }
                                        )
                                    },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Default.Sync,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary
                                        )
                                    },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .minimumInteractiveComponentSize()
                                        .testTag("home_menu_toggle_sync_pill"),
                                    onClick = {
                                        showOverflowMenu = false
                                        val currentlyEnabled = com.example.util.AppSettingsManager.isAdaptiveSyncResetPillEnabled(context)
                                        com.example.util.AppSettingsManager.setAdaptiveSyncResetPillEnabled(context, !currentlyEnabled)
                                    }
                                )
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = "Clear Thread",
                                            color = MaterialTheme.colorScheme.error
                                        )
                                    },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Default.Delete,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.error
                                        )
                                    },
                                    modifier = Modifier.testTag("home_menu_clear_thread"),
                                    onClick = {
                                        showOverflowMenu = false
                                        showClearThreadPickerDialog = true
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Cloud Backup & Restore Vault") },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Default.CloudDone,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary
                                        )
                                    },
                                    modifier = Modifier.testTag("home_menu_cloud_backup_vault"),
                                    onClick = {
                                        showOverflowMenu = false
                                        onOpenCloudBackupVault()
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Google Workspace Tasks Window") },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Default.CheckCircle,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary
                                        )
                                    },
                                    modifier = Modifier.testTag("home_menu_google_tasks"),
                                    onClick = {
                                        showOverflowMenu = false
                                        onOpenTasksWindow()
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Custom Wake Word Studio") },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Default.Mic,
                                            contentDescription = null
                                        )
                                    },
                                    onClick = {
                                        showOverflowMenu = false
                                        onNavigateToWakeWordStudio()
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.side_nav_reddit_studio_label)) },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Default.Edit,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary
                                        )
                                    },
                                    modifier = Modifier.testTag("home_menu_reddit_studio"),
                                    onClick = {
                                        showOverflowMenu = false
                                        onOpenRedditStudio()
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.side_nav_reddit_watcher_label)) },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Default.Notifications,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary
                                        )
                                    },
                                    modifier = Modifier.testTag("home_menu_reddit_watcher"),
                                    onClick = {
                                        showOverflowMenu = false
                                        onOpenRedditWatcher()
                                    }
                                )
                                if (onNavigateToVoiceInteractionHistory != null) {
                                    DropdownMenuItem(
                                        text = { Text("Voice Interaction History") },
                                        leadingIcon = {
                                            Icon(
                                                Icons.Default.Hearing,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary
                                            )
                                        },
                                        modifier = Modifier.testTag("home_menu_voice_interaction_history"),
                                        onClick = {
                                            showOverflowMenu = false
                                            onNavigateToVoiceInteractionHistory()
                                        }
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text("Import & Export Hub") },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Default.FolderOpen,
                                            contentDescription = null
                                        )
                                    },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .minimumInteractiveComponentSize()
                                        .testTag("home_menu_import_export_hub"),
                                    onClick = {
                                        showOverflowMenu = false
                                        onOpenImportExportHub()
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Import Chat or Context") },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Default.Download,
                                            contentDescription = null
                                        )
                                    },
                                    onClick = {
                                        showOverflowMenu = false
                                        onOpenImportDialog()
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Gemini Coupler & Piggyback") },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Default.SwapHoriz,
                                            contentDescription = null
                                        )
                                    },
                                    onClick = {
                                        showOverflowMenu = false
                                        onOpenCouplerDialog()
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Conversation & Voice History") },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Default.History,
                                            contentDescription = null
                                        )
                                    },
                                    onClick = {
                                        showOverflowMenu = false
                                        onNavigateToHistory()
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Gemini Control Sheet") },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Default.Tune,
                                            contentDescription = null
                                        )
                                    },
                                    onClick = {
                                        showOverflowMenu = false
                                        onOpenControlSheet()
                                    }
                                )
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = "Power Off / Exit App",
                                            color = MaterialTheme.colorScheme.error
                                        )
                                    },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Default.PowerSettingsNew,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.error
                                        )
                                    },
                                    onClick = {
                                        showOverflowMenu = false
                                        onPowerExit()
                                    }
                                )
                            }
                        }
                    },
                    expandedHeight = if (isCompactLandscape) 52.dp else TopAppBarDefaults.TopAppBarExpandedHeight,
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background
                    )
                )

                if (!isCompactLandscape) {
                    homeSecondaryControlsBlock()
                }
            }
        },
        floatingActionButton = {
            Column(
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                AnimatedVisibility(
                    visible = showFabActionMenu,
                    enter = fadeIn(),
                    exit = fadeOut()
                ) {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = Color(0xFF0A0D12).copy(alpha = 0.98f),
                        tonalElevation = 8.dp,
                        shadowElevation = 10.dp,
                        border = androidx.compose.foundation.BorderStroke(1.2.dp, Color(0xFF00E5FF).copy(alpha = 0.72f)),
                        modifier = Modifier
                            .widthIn(min = 220.dp, max = 272.dp)
                            .testTag("home_fab_action_menu")
                    ) {
                        Column(
                            modifier = Modifier.padding(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            // Primary Option 1: Import Chat (.zip / JSON)
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = Color(0xFF00E5FF).copy(alpha = 0.14f),
                                border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF00E5FF).copy(alpha = 0.65f)),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable {
                                        showFabActionMenu = false
                                        com.example.haptics.HapticFeedbackManager.triggerUiGestureTick(
                                            context = context,
                                            constantKind = com.example.haptics.HapticConstantKind.CONFIRM,
                                            triggerLabel = "FAB Import Chat (.zip / JSON)",
                                            view = homeView
                                        )
                                        (onLaunchArchiveImportPicker ?: onOpenImportDialog).invoke()
                                    }
                                    .testTag("fab_menu_import_chat_zip")
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.CloudDone,
                                        contentDescription = null,
                                        tint = Color(0xFF00E5FF),
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "Import Chat (.zip / JSON)",
                                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                            color = Color(0xFF00E5FF),
                                            maxLines = 1
                                        )
                                        Text(
                                            text = "Restore exported chat archive",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = Color(0xFF94A3B8),
                                            maxLines = 1
                                        )
                                    }
                                }
                            }

                            // Option 2: Blank New Chat
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = Color(0xFF10B981).copy(alpha = 0.12f),
                                border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF10B981).copy(alpha = 0.55f)),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable {
                                        showFabActionMenu = false
                                        com.example.haptics.HapticFeedbackManager.triggerUiGestureTick(
                                            context = context,
                                            constantKind = com.example.haptics.HapticConstantKind.CLOCK_TICK,
                                            triggerLabel = "FAB Blank New Chat",
                                            view = homeView
                                        )
                                        onCreateChat()
                                    }
                                    .testTag("fab_menu_blank_new_chat")
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Add,
                                        contentDescription = null,
                                        tint = Color(0xFF10B981),
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "Blank New Chat",
                                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                            color = Color(0xFFE2E8F0),
                                            maxLines = 1
                                        )
                                        Text(
                                            text = "Start a fresh Gemi conversation",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = Color(0xFF94A3B8),
                                            maxLines = 1
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                if (!isCompactLandscape && !showFabActionMenu) {
                    FloatingActionButton(
                        onClick = onQuickShareCsv,
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("fab_share_csv_statistics")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Share,
                            contentDescription = "Share Session Statistics CSV via FileProvider"
                        )
                    }
                }

                FloatingActionButton(
                    onClick = {
                        com.example.haptics.HapticFeedbackManager.triggerUiGestureTick(
                            context = context,
                            constantKind = com.example.haptics.HapticConstantKind.CLOCK_TICK,
                            triggerLabel = "Toggle Home + FAB Menu",
                            view = homeView
                        )
                        showFabActionMenu = !showFabActionMenu
                    },
                    containerColor = Color(0xFF0A0D12),
                    contentColor = Color(0xFF00E5FF),
                    modifier = Modifier
                        .defaultMinSize(minWidth = 56.dp, minHeight = 56.dp)
                        .gemiLightBorder(
                            surfaceTarget = com.example.haptics.LightBorderSurfaceTarget.HOME_CARDS,
                            cornerRadius = 16.dp
                        )
                        .testTag("create_chat_fab")
                ) {
                    Icon(
                        imageVector = if (showFabActionMenu) Icons.Default.Close else Icons.Default.Add,
                        contentDescription = if (showFabActionMenu) "Close Chat & Import Menu" else "Import Chat (.zip / JSON) or Blank New Chat"
                    )
                }
            }
        },
        bottomBar = {
            Column(modifier = Modifier.fillMaxWidth()) {
                com.example.ui.components.CompactMiniAudioPlayerBar(
                    state = miniAudioState,
                    onTogglePlayPause = onToggleMiniAudioPlayPause,
                    onStopAndDismiss = onStopAndDismissMiniAudio,
                    tagPrefix = "home"
                )
                com.example.ui.components.CompactBottomStatusDock(
                    networkState = networkState,
                    onRefreshNetwork = onRefreshNetwork,
                    isListening = isListening,
                    isHandsFreeActive = isHandsFreeActive,
                    isSleepMode = isSleepMode,
                    lowPowerMode = lowPowerMode,
                    audioRmsDb = audioRmsDb,
                    onStartOrToggleVoice = {
                        if (isSleepMode) {
                            onExitSleepMode()
                        } else if (onToggleActivityListening != null) {
                            onToggleActivityListening()
                        } else {
                            onToggleListening()
                        }
                    },
                    onBargeInVoice = {
                        (onBargeInVoice ?: onToggleListening).invoke()
                    },
                    onExplicitStopVoice = {
                        onExplicitStopVoice?.invoke()
                    },
                    onOpenVoiceDiagnostics = onOpenVoiceDiagnostics,
                    onSyncNow = onSyncNow,
                    testTagPrefix = "home",
                    applyNavigationBarInsets = true
                )
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)
        ) {
            Column(
                modifier = Modifier.fillMaxSize()
            ) {
                ChatImportProgressBanner(
                    progressState = importProgressState,
                    onCancelImport = onCancelImport,
                    onOpenImportedChat = onSelectChat
                )

                SleepModeVisualBanner(
                    isSleepMode = isSleepMode,
                    sleepReason = sleepModeReason,
                    onWakeUpTap = onExitSleepMode
                )

                WakeReadyVisualCueBanner(
                    cueState = wakeReadyVisualCue,
                    onOpenChat = onSelectChat,
                    onDismiss = onDismissWakeReadyCue
                )

                if (!isCompactLandscape) {
                    com.example.ui.components.MicrophonePermissionStatusBanner(
                        hideWhenGranted = true,
                        onActivateVoiceListening = onToggleListening,
                        testTag = "home_microphone_permission_banner",
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                    )
                }

                val savedWakeWordForIndicator by com.example.util.AppSettingsManager.customWakeWordPhrase.collectAsState()
                val screenOffSaverForIndicator by com.example.util.AppSettingsManager.screenOffBatterySaverEnabled.collectAsState()
                val pollingMsForIndicator by com.example.voice.WakeWordVoiceService.activeWakeWordPollingIntervalMs.collectAsState()
                val activeWakePhraseForIndicator = savedWakeWordForIndicator.ifBlank {
                    chats.firstOrNull { it.isDefaultWakeChat }?.wakeWord ?: "Hey Gemini"
                }
                val isHomeWakeListening = isListening && !isSleepMode && !lowPowerMode

                // Independent Latched Panel 1: Wake Word Radar Panel (never auto-closed by RMS/heartbeat or backdrop taps)
                AnimatedVisibility(
                    visible = effectiveWakeRadarOpen,
                    enter = fadeIn(),
                    exit = fadeOut()
                ) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        tonalElevation = 4.dp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("home_wake_radar_panel")
                            .pointerInput(Unit) {
                                detectTapGestures { /* Consume surface taps so scrim/backdrop handlers never close panel */ }
                            }
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 280.dp)
                                .verticalScroll(rememberScrollState())
                                .padding(bottom = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 4.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = stringResource(R.string.home_wake_radar_panel_title),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                IconButton(
                                    onClick = closeWakeRadarAction,
                                    modifier = Modifier
                                        .testTag("home_wake_radar_close_button")
                                        .minimumInteractiveComponentSize()
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = stringResource(R.string.home_wake_radar_close_desc)
                                    )
                                }
                            }

                            WakeWordListeningStatusBanner(
                                isListening = isListening && !isSleepMode && !lowPowerMode,
                                audioRmsDb = audioRmsDb,
                                activeWakePhrase = chats.firstOrNull { it.isDefaultWakeChat }?.wakeWord ?: "Hey Gemini",
                                lastHeardText = lastHeardText,
                                totalVoiceCommands = chats.sumOf { it.totalVoiceCommands }
                            )

                            Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp)) {
                                WakeWordRadarCard(
                                    isListening = isListening && !isSleepMode && !lowPowerMode,
                                    isHandsFreeActive = isHandsFreeActive && !isSleepMode && !lowPowerMode,
                                    audioRmsDb = audioRmsDb,
                                    statusMessage = statusMessage,
                                    lastHeardText = lastHeardText,
                                    onToggleListening = {
                                        if (isSleepMode) onExitSleepMode() else onToggleListening()
                                    },
                                    onOpenWakeSettings = onOpenWakeSettings
                                )
                            }

                            FlowRow(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 2.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                FilledTonalButton(
                                    onClick = onOpenWakeSettings,
                                    modifier = Modifier
                                        .testTag("home_wake_radar_settings_button")
                                        .minimumInteractiveComponentSize()
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Tune,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = stringResource(R.string.home_wake_radar_settings_button),
                                        style = MaterialTheme.typography.labelMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }

                                FilledTonalButton(
                                    onClick = onNavigateToWakeWordStudio,
                                    modifier = Modifier
                                        .testTag("open_wake_word_studio_button")
                                        .minimumInteractiveComponentSize()
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Mic,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = stringResource(R.string.home_wake_radar_studio_button),
                                        style = MaterialTheme.typography.labelMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }

                                androidx.compose.material3.OutlinedButton(
                                    onClick = { if (isSleepMode) onExitSleepMode() else onEnterSleepMode() },
                                    modifier = Modifier
                                        .testTag("home_sleep_mode_toggle_button")
                                        .minimumInteractiveComponentSize()
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                                ) {
                                    Icon(
                                        imageVector = if (isSleepMode) Icons.Default.Mic else Icons.Default.MicOff,
                                        contentDescription = null,
                                        modifier = Modifier.size(15.dp)
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        text = if (isSleepMode) "Wake Up" else "Sleep",
                                        style = MaterialTheme.typography.labelMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }

                // Independent Latched Panel 2: Analytics & Cloud Summary Drawer (never auto-closed by RMS/heartbeat or backdrop taps)
                AnimatedVisibility(
                    visible = effectiveAnalyticsDrawerOpen,
                    enter = fadeIn(),
                    exit = fadeOut()
                ) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        tonalElevation = 4.dp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("home_analytics_drawer_panel")
                            .pointerInput(Unit) {
                                detectTapGestures { /* Consume surface taps so scrim/backdrop handlers never close drawer */ }
                            }
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("home_cloud_summary_drawer")
                                .padding(bottom = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 4.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = stringResource(R.string.home_analytics_drawer_panel_title),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                IconButton(
                                    onClick = closeAnalyticsDrawerAction,
                                    modifier = Modifier
                                        .testTag("home_analytics_drawer_close_button")
                                        .minimumInteractiveComponentSize()
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = "Close Voice & Session Analytics Drawer"
                                    )
                                }
                            }

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 6.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                    .padding(horizontal = 12.dp, vertical = 6.dp)
                                    .testTag("cloud_sync_account_bar"),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    modifier = Modifier.weight(1f),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.CloudDone,
                                        contentDescription = "Cloud Firestore Sync",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Column {
                                        Text(
                                            text = userDisplayName?.takeIf { it.isNotBlank() }
                                                ?: userEmail?.takeIf { it.isNotBlank() }
                                                ?: "Cloud Firestore Sync",
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        Text(
                                            text = cloudSyncStatus,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    IconButton(
                                        onClick = onSyncNow,
                                        modifier = Modifier
                                            .testTag("cloud_sync_now_button")
                                            .minimumInteractiveComponentSize()
                                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Sync,
                                            contentDescription = "Sync Now with Cloud Firestore",
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                    if (!userEmail.isNullOrBlank() || !userDisplayName.isNullOrBlank()) {
                                        var showHomeSignOutConfirmDialog by remember { mutableStateOf(false) }
                                        if (showHomeSignOutConfirmDialog) {
                                            AlertDialog(
                                                onDismissRequest = { showHomeSignOutConfirmDialog = false },
                                                modifier = Modifier.testTag("home_confirm_sign_out_dialog"),
                                                title = { Text("Sign Out of Google Account?") },
                                                text = {
                                                    Text("Cloud sync will pause until you sign back in. Local Room conversations and wake words remain saved on this device.")
                                                },
                                                confirmButton = {
                                                    Button(
                                                        onClick = {
                                                            showHomeSignOutConfirmDialog = false
                                                            onSignOut()
                                                        },
                                                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                                                        modifier = Modifier.testTag("home_confirm_sign_out_button")
                                                    ) {
                                                        Text("Sign Out")
                                                    }
                                                },
                                                dismissButton = {
                                                    TextButton(
                                                        onClick = { showHomeSignOutConfirmDialog = false },
                                                        modifier = Modifier.testTag("home_cancel_sign_out_button")
                                                    ) {
                                                        Text("Cancel")
                                                    }
                                                }
                                            )
                                        }
                                        IconButton(
                                            onClick = { showHomeSignOutConfirmDialog = true },
                                            modifier = Modifier
                                                .testTag("google_sign_out_button")
                                                .minimumInteractiveComponentSize()
                                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Logout,
                                                contentDescription = "Sign Out of Google Account",
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    }
                                }
                            }

                            Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp)) {
                                WebSearchAndHistoryBar(
                                    historyEntries = webLinkHistory,
                                    onSubmitSearchOrUrl = onSubmitWebSearchOrUrl,
                                    onOpenHistoryEntry = onOpenWebHistoryEntry,
                                    onDeleteHistoryEntry = onDeleteWebHistoryEntry,
                                    onClearAllHistory = onClearAllWebHistory,
                                    voiceCommandEntries = voiceCommandHistory,
                                    onUseVoiceCommandTranscript = onUseVoiceCommandTranscript,
                                    onDeleteVoiceCommandEntry = onDeleteVoiceCommandEntry,
                                    onClearAllVoiceCommands = onClearAllVoiceCommands,
                                    onClearCorruptedHistory = onClearCorruptedHistory,
                                    onTextInputFocusChanged = onTextInputFocusChanged
                                )
                            }
                        }
                    }
                }

                // Maximized Conversation Threads Viewport
                LazyColumn(
                    state = homeListState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .imePadding()
                        .testTag("home_chats_lazy_column"),
                    contentPadding = PaddingValues(
                        start = 16.dp,
                        end = if (isSideCategoryBarCollapsed) 24.dp else 112.dp,
                        top = 10.dp,
                        bottom = 96.dp
                    ),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (isCompactLandscape) {
                        item(key = "home_compact_landscape_mic_banner") {
                            com.example.ui.components.MicrophonePermissionStatusBanner(
                                hideWhenGranted = true,
                                onActivateVoiceListening = onToggleListening,
                                testTag = "home_microphone_permission_banner"
                            )
                        }
                        item(key = "home_compact_landscape_controls_header") {
                            homeSecondaryControlsBlock()
                        }
                    }
                    if (sensitivityWizardPersisted.shouldShowUnconfiguredCard) {
                        item(key = "home_sensitivity_wizard_item") {
                            com.example.ui.components.SensitivityCalibrationWizardCard(
                                tagPrefix = "home",
                                onStartWizard = {
                                    com.example.voice.SensitivityCalibrationWizardEngine.openWizard(context)
                                },
                                onDismissCard = {
                                    homeCoroutineScope.launch {
                                        com.example.util.WakeWordDataStoreManager.dismissSensitivityWizard(context)
                                    }
                                }
                            )
                        }
                    }
                    if (!effectiveWakeRadarOpen) {
                        item(key = "home_wake_status_indicators") {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                com.example.ui.components.WakeWordScreenPulseAnimation(
                                    isActivelyListening = isHomeWakeListening,
                                    activeWakePhrase = activeWakePhraseForIndicator,
                                    audioRmsDb = audioRmsDb,
                                    pollingIntervalMs = pollingMsForIndicator,
                                    testTag = "home_wake_word_screen_pulse_animation"
                                )
                                com.example.ui.components.WakeWordGlowingStatusWidget(
                                    isActivelyListening = isHomeWakeListening,
                                    activeWakePhrase = activeWakePhraseForIndicator,
                                    screenOffBatterySaverEnabled = screenOffSaverForIndicator,
                                    pollingIntervalMs = pollingMsForIndicator,
                                    hideWhenInactive = true,
                                    testTag = "home_wake_word_glowing_status_widget",
                                    modifier = Modifier.padding(vertical = 2.dp)
                                )
                                com.example.ui.components.MicrophoneWakeWordListeningIndicator(
                                    isMicrophoneActiveAndListening = isHomeWakeListening,
                                    activeWakePhrase = activeWakePhraseForIndicator,
                                    audioRmsDb = audioRmsDb,
                                    lastHeardText = lastHeardText,
                                    hideWhenInactive = true,
                                    onToggleMicrophone = onToggleListening,
                                    testTag = "home_microphone_wake_word_listening_indicator"
                                )
                                com.example.ui.components.SubtleWakeWordRespondingIndicator(
                                    isActivelyListening = isHomeWakeListening,
                                    audioRmsDb = audioRmsDb,
                                    isWakeWordResponding = lastHeardText.isNotBlank(),
                                    testTag = "home_subtle_wake_word_responding_indicator",
                                    modifier = Modifier.padding(vertical = 2.dp)
                                )
                                com.example.ui.components.VoiceGestureReactiveIndicator(
                                    testTag = "home_voice_gesture_reactive_indicator",
                                    modifier = Modifier.padding(vertical = 2.dp)
                                )
                            }
                        }
                    }

                    if (effectiveAnalyticsDrawerOpen) {
                        item(key = "wake_session_bar_chart_dashboard") {
                            WakeWordSessionBarChartCard(
                                chats = chats,
                                voiceCommands = voiceCommandHistory,
                                statisticsState = sessionStatisticsState,
                                onSelectDateRange = onSelectStatisticsDateRange,
                                onSelectDefaultWakeChat = onSetDefaultWakeChat,
                                onCreateNewWakeTargetChat = onCreateNewWakeTargetChat,
                                onOpenExportDialog = onOpenBackupExportDialog,
                                onQuickShareCsv = onQuickShareCsv
                            )
                        }

                        item(key = "weekly_activity_heatmap_dashboard") {
                            val heatmapCells = remember(sessionStatisticsState, chats, voiceCommandHistory) {
                                sessionStatisticsState?.weeklyHeatmapCells?.takeIf { it.isNotEmpty() }
                                    ?: computeWeeklyActivityHeatmap(
                                        chats = chats,
                                        messages = emptyList(),
                                        voiceCommands = voiceCommandHistory
                                    )
                            }
                            val peakLabel = sessionStatisticsState?.peakHeatmapSlotLabel ?: "Peak Activity Slot"
                            WeeklyActivityHeatmapCard(
                                heatmapCells = heatmapCells,
                                peakSlotSummary = peakLabel,
                                onShareCsvClick = onQuickShareCsv
                            )
                        }
                    }

                    // Compact header with tag filter chips + active count — placed ABOVE secondary management cards
                    // so newly imported .zip / JSON chats (lastUpdatedAt = now) appear immediately at the top of "All"
                    item(key = "chat_category_and_tag_filter_bar") {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = if (selectedCategoryFilter.isNullOrBlank()) {
                                        "Your Chosen Chats"
                                    } else {
                                        "$selectedCategoryFilter Chats"
                                    },
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                                )
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    val pinnedCountInView = filteredChats.count { it.isPinned || pinnedChatIds.contains(it.id) }
                                    Text(
                                        text = if (pinnedCountInView > 0) {
                                            "📌 $pinnedCountInView pinned • ${filteredChats.size}/${chats.size}"
                                        } else {
                                            "${filteredChats.size} of ${chats.size} shown"
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (pinnedCountInView > 0) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        }
                                    )
                                    if (favoriteChatIds.isNotEmpty()) {
                                        TextButton(
                                            onClick = onOpenWakeFavoritesPicker,
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                            modifier = Modifier.testTag("home_open_favorites_picker_button")
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Star,
                                                contentDescription = null,
                                                modifier = Modifier.size(14.dp)
                                            )
                                            Spacer(modifier = Modifier.width(3.dp))
                                            Text(
                                                text = "Fav (${favoriteChatIds.size})",
                                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold)
                                            )
                                        }
                                    }
                                }
                            }

                            if (allKnownTags.isNotEmpty()) {
                                LazyRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("home_tag_filter_row")
                                ) {
                                    items(allKnownTags, key = { "tag_$it" }) { tag ->
                                        val isTagSelected = selectedTagFilter?.equals(tag, ignoreCase = true) == true
                                        Surface(
                                            shape = RoundedCornerShape(8.dp),
                                            color = if (isTagSelected) {
                                                MaterialTheme.colorScheme.secondaryContainer
                                            } else {
                                                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)
                                            },
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(8.dp))
                                                .clickable {
                                                    selectedTagFilter = if (isTagSelected) null else tag
                                                }
                                                .testTag("home_tag_chip_$tag")
                                        ) {
                                            Text(
                                                text = "#$tag",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = if (isTagSelected) FontWeight.Bold else FontWeight.Normal,
                                                color = if (isTagSelected) {
                                                    MaterialTheme.colorScheme.onSecondaryContainer
                                                } else {
                                                    MaterialTheme.colorScheme.onSurfaceVariant
                                                },
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (isBatteryOptimizationBannerVisible && batteryOptimizationStatus?.isRestricted == true) {
                        item(key = "home_battery_optimization_banner") {
                            com.example.ui.components.BatteryOptimizationWarningBanner(
                                statusSummary = batteryOptimizationStatus.statusSummary,
                                onOpenBatterySettings = { onOpenBatterySettings?.invoke() },
                                onShowDetailsDialog = onShowBatteryDetailsDialog,
                                onDismiss = { onDismissBatteryBanner?.invoke() }
                            )
                        }
                    }

                    if (chats.isEmpty()) {
                        item(key = "home_empty_state_view") {
                            com.example.ui.components.EmptyStateView(
                                onCreateNewChat = onCreateChat,
                                onOpenImportDialog = onOpenImportDialog
                            )
                        }
                    } else {
                        itemsIndexed(
                            items = filteredChats,
                            key = { _, chat -> "chat_${chat.id}_${chat.isPinned || pinnedChatIds.contains(chat.id)}" }
                        ) { _, chat ->
                            val isRunning = activeTimerChatIds.contains(chat.id)
                            val seconds = liveTrackedSeconds[chat.id] ?: chat.totalTrackedSeconds
                            val isPinned = chat.isPinned || pinnedChatIds.contains(chat.id)
                            val effectiveCategory = chatCategoryMap[chat.id]?.takeIf { it.isNotBlank() }
                                ?: chat.category.ifBlank { "General" }
                            val cleanSearch = effectiveSearchQuery.trim()
                            val matchedSnippet = if (cleanSearch.isNotBlank()) {
                                deepSearchMessageSnippets[chat.id]
                                    ?: allMessages.firstOrNull {
                                        it.chatId == chat.id && it.content.contains(cleanSearch, ignoreCase = true)
                                    }?.content?.replace('\n', ' ')?.take(90)
                            } else null
                            val chatReminders = activeRemindersByChatId[chat.id].orEmpty()
                            ChatSessionCard(
                                chat = chat,
                                trackedSeconds = seconds,
                                isTimerRunning = isRunning,
                                isPinned = isPinned,
                                category = effectiveCategory,
                                availableFolders = availableCategories,
                                tags = chatTagsMap[chat.id].orEmpty(),
                                matchedMessageSnippet = matchedSnippet,
                                activeReminders = chatReminders,
                                onClick = {
                                    if (cleanSearch.isNotBlank()) {
                                        onRecordSearchQuery(cleanSearch)
                                    }
                                    onSelectChat(chat.id)
                                },
                                onTogglePin = { onTogglePinChat(chat.id) },
                                onEdit = { onEditChat(chat) },
                                onDelete = { onDeleteChat(chat.id) },
                                onSetDefault = { onSetDefaultWakeChat(chat.id) },
                                onAssignFolder = { newFolder ->
                                    onAssignChatFolder(chat.id, newFolder)
                                },
                                onToggleTimer = { onToggleChatTimer(chat.id) },
                                onResetTimer = { onResetChatTimer(chat.id) },
                                onClearChannelHistory = { chatPendingClearChannelHistory = chat }
                            )
                        }
                    }

                    // Active Chats Visual Priority & Category Dashboard + Quiet Mode + Cross-Chat Search
                    item(key = "home_priority_and_search_dashboard") {
                        com.example.ui.components.ActiveChatsPriorityAndSearchDashboardCard(
                            chats = chats,
                            chatCategoryMap = chatCategoryMap,
                            onSelectChat = onSelectChat
                        )
                    }

                    // Device Contact List Integration & Contact Conversation Management
                    item(key = "home_contact_chats_management_card") {
                        com.example.ui.components.ContactChatsManagementCard(
                            savedContacts = savedContacts,
                            chats = chats,
                            allMessages = allMessages,
                            pinnedChatIds = pinnedChatIds,
                            onLaunchSystemContactPicker = onLaunchSystemContactPicker,
                            onOpenOrInitiateContactChat = onOpenOrInitiateContactChat,
                            onAddManualContactChat = onAddManualContactChat,
                            onTogglePinContactChat = onTogglePinContactChat,
                            onDeleteContactProfile = onDeleteContactProfile,
                            onNavigateToHistory = onNavigateToHistory
                        )
                    }

                    item {
                        Spacer(modifier = Modifier.height(72.dp))
                    }
                }
            }
        }
    }

    // Right-edge Collapsible + Vertically Draggable Category Filter Chip Bar ('All', 'Work', 'Personal', 'Projects')
    // Placed in full-screen BoxWithConstraints so it shares exact safe bounds & collision resolution with NexusWorkspaceOverlay
    com.example.ui.components.CollapsibleSideCategoryFilterBar(
        selectedCategory = selectedCategoryFilter,
        onSelectCategory = {
            selectedCategoryFilter = it
            onSelectCategoryFilter?.invoke(it)
        },
        isCollapsed = isSideCategoryBarCollapsed,
        onToggleCollapsed = { isSideCategoryBarCollapsed = !isSideCategoryBarCollapsed },
        chats = chats,
        chatCategoryMap = chatCategoryMap,
        isInChatInterface = false,
        testTagPrefix = "home",
        renderCollapsedEdgePill = renderCategoryCollapsedEdgePill,
        modifier = Modifier
            .fillMaxSize()
            .padding(end = 2.dp)
    )

    if (!hasGlobalDrawerHost) {
        com.example.ui.components.MainLeftNavigationSidePanel(
            isOpen = isStandaloneLeftDrawerOpen,
            currentScreen = com.example.Screen.Home,
            activeChatId = chats.firstOrNull { it.isDefaultWakeChat }?.id ?: chats.firstOrNull()?.id,
            onNavigate = { targetScreen ->
                when (targetScreen) {
                    is com.example.Screen.Home -> Unit
                    is com.example.Screen.Settings -> onNavigateToSettings()
                    is com.example.Screen.WakeWordSettings -> onOpenWakeSettings()
                    is com.example.Screen.WakeWordCalibration -> onOpenWakeSettings()
                    is com.example.Screen.VoiceBookmarksSettings -> onOpenWakeSettings()
                    is com.example.Screen.NeuralVoicesSettings -> onOpenNeuralVoicesSettings()
                    is com.example.Screen.CustomDictationSettings -> onOpenCustomDictationSettings()
                    is com.example.Screen.WakeWordStudio -> onNavigateToWakeWordStudio()
                    is com.example.Screen.History -> onNavigateToHistory()
                    is com.example.Screen.VoiceInteractionHistory ->
                        (onNavigateToVoiceInteractionHistory ?: onNavigateToHistory).invoke()
                    is com.example.Screen.DiagnosticLog -> onNavigateToDiagnostics()
                    is com.example.Screen.HiddenSyncDiagnostics -> onOpenHiddenSyncDiagnostics()
                    is com.example.Screen.CloudBackupVault -> onOpenCloudBackupVault()
                    is com.example.Screen.TasksWindow -> onOpenTasksWindow()
                    is com.example.Screen.RedditPostStudio -> onOpenRedditStudio()
                    is com.example.Screen.RedditWatchedPosts -> onOpenRedditWatcher()
                    is com.example.Screen.HapticManager -> onNavigateToSettings()
                    is com.example.Screen.GeneralHapticElements -> onNavigateToSettings()
                    is com.example.Screen.AdaptiveHapticCalibration -> onNavigateToSettings()
                    is com.example.Screen.AnalyticsDashboard -> (onOpenAnalyticsDashboard ?: onNavigateToDiagnostics).invoke()
                    is com.example.Screen.Chat -> onSelectChat(targetScreen.chatId)
                }
            },
            onQuitExit = onPowerExit,
            onDismiss = { com.example.ui.components.GlobalDrawerController.closeLeftNavDrawer() },
            signedInEmailOverride = userEmail,
            onOpenCloudBackupVault = onOpenCloudBackupVault,
            onOpenTasksWindow = onOpenTasksWindow
        )
    }
    }
}




@OptIn(ExperimentalFoundationApi::class)
@Composable
fun WakeWordRadarCard(
    isListening: Boolean,
    audioRmsDb: Float,
    statusMessage: String,
    lastHeardText: String,
    onToggleListening: () -> Unit,
    onOpenWakeSettings: () -> Unit,
    isHandsFreeActive: Boolean = isListening
) {
    val voiceSessionState by com.example.voice.AudioStateMediator.voiceSessionState.collectAsState()
    val hwEffects by com.example.voice.AudioStateMediator.hardwareEffectsStatus.collectAsState()
    val isFsmListening = voiceSessionState == com.example.voice.VoiceSessionState.LISTENING ||
        (voiceSessionState == com.example.voice.VoiceSessionState.IDLE && isListening)
    val isFsmProcessing = voiceSessionState == com.example.voice.VoiceSessionState.PROCESSING_TTS
    val activeAccent = Color(0xFF10B981)
    val processingAccent = Color(0xFF38BDF8)
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .testTag("wake_word_radar_card"),
        shape = RoundedCornerShape(26.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
        ),
        border = when {
            isFsmListening -> androidx.compose.foundation.BorderStroke(1.5.dp, activeAccent.copy(alpha = 0.55f))
            isFsmProcessing -> androidx.compose.foundation.BorderStroke(1.5.dp, processingAccent.copy(alpha = 0.55f))
            else -> null
        },
        onClick = onOpenWakeSettings
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            // 1. Unified 3-State FSM Status Section
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(
                            when {
                                isFsmListening -> activeAccent
                                isFsmProcessing -> processingAccent
                                else -> MaterialTheme.colorScheme.outline
                            }
                        )
                )
                Spacer(modifier = Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f, fill = false)) {
                    Text(
                        text = when {
                            isFsmListening -> stringResource(R.string.wake_radar_card_active_label)
                            isFsmProcessing -> stringResource(R.string.wake_radar_card_reconnecting_label)
                            else -> stringResource(R.string.wake_radar_card_paused_label)
                        },
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold, fontSize = 10.sp),
                        color = when {
                            isFsmListening -> activeAccent
                            isFsmProcessing -> processingAccent
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val effectsTag = buildString {
                        append("VAD 1.8s")
                        if (hwEffects.aecActive) append(" • AEC")
                        if (hwEffects.nsActive) append(" • NS")
                    }
                    if (lastHeardText.isNotBlank() && isFsmListening) {
                        Text(
                            text = "Heard: \"$lastHeardText\"",
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    } else {
                        Text(
                            text = if (isFsmProcessing) {
                                stringResource(R.string.wake_radar_card_reconnecting_hint)
                            } else if (isFsmListening) {
                                effectsTag
                            } else {
                                stringResource(R.string.wake_radar_card_settings_hint)
                            },
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            // 2. Waveform Visualizer Section
            VoiceWaveformVisualizer(
                isListening = isFsmListening,
                audioRmsDb = audioRmsDb,
                modifier = Modifier.weight(0.95f).padding(horizontal = 6.dp),
                height = 24.dp,
                barCount = 18
            )

            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                modifier = Modifier
                    .size(18.dp)
                    .padding(end = 2.dp)
            )

            // 3. Toggle Button Section (primary color + secondary highlight ring, 48dp touch target, RECORD_AUDIO permission gate & long-press sheet)
            val hudExtendedColors = com.example.ui.theme.LocalGemiExtendedColors.current
            var lastHudClickAtMs by remember { androidx.compose.runtime.mutableLongStateOf(0L) }
            val currentOnToggleListening by androidx.compose.runtime.rememberUpdatedState(onToggleListening)
            val hudMicPermController = com.example.ui.components.rememberPrimaryMicPermissionController(
                onGrantedTap = { currentOnToggleListening() }
            )
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .clip(CircleShape)
                    .combinedClickable(
                        onClick = {
                            val now = System.currentTimeMillis()
                            if (lastHudClickAtMs > 0L && (now - lastHudClickAtMs) < com.example.ui.components.MIN_RADAR_PILL_CLICK_DEBOUNCE_MS) {
                                return@combinedClickable
                            }
                            lastHudClickAtMs = now
                            if (isFsmListening || isFsmProcessing) {
                                currentOnToggleListening()
                            } else {
                                hudMicPermController.onMicTap()
                            }
                        },
                        onLongClick = { hudMicPermController.onMicLongPress() }
                    )
                    .testTag("toggle_listening_hud_button")
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(
                            when {
                                isFsmListening -> MaterialTheme.colorScheme.errorContainer
                                isFsmProcessing -> processingAccent.copy(alpha = 0.2f)
                                else -> MaterialTheme.colorScheme.primary
                            }
                        )
                        .border(
                            width = 1.5.dp,
                            color = when {
                                isFsmListening -> hudExtendedColors.wakeWordHighlight
                                isFsmProcessing -> processingAccent
                                else -> hudExtendedColors.micHighlightRing
                            },
                            shape = CircleShape
                        )
                ) {
                    Icon(
                        imageVector = if (isFsmListening || isFsmProcessing) Icons.Default.MicOff else Icons.Default.Mic,
                        contentDescription = when {
                            isFsmListening || isFsmProcessing -> "Pause Conversation Listening"
                            !hudMicPermController.isMicPermissionGranted -> "Grant Microphone Permission"
                            else -> "Enable Conversation Listening"
                        },
                        tint = when {
                            isFsmListening -> MaterialTheme.colorScheme.error
                            isFsmProcessing -> processingAccent
                            else -> MaterialTheme.colorScheme.onPrimary
                        },
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ChatSessionCard(
    chat: ChatSession,
    trackedSeconds: Long = 0L,
    isTimerRunning: Boolean = false,
    isPinned: Boolean = false,
    category: String? = null,
    availableFolders: List<String> = listOf("General", "Work", "Personal", "Projects"),
    tags: Set<String> = emptySet(),
    matchedMessageSnippet: String? = null,
    activeReminders: List<com.example.reminder.ChatReminder> = emptyList(),
    onClick: () -> Unit,
    onTogglePin: () -> Unit = {},
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onSetDefault: () -> Unit,
    onAssignFolder: (String) -> Unit = {},
    onToggleTimer: () -> Unit = {},
    onResetTimer: () -> Unit = {},
    onClearChannelHistory: () -> Unit = {}
) {
    var menuExpanded by remember { mutableStateOf(false) }
    var showFolderDialog by remember { mutableStateOf(false) }
    val effectiveFolder = category?.trim()?.takeIf { it.isNotBlank() }
        ?: chat.category.trim().ifBlank { "General" }
    val accentColor = remember(chat.themeColorHex) {
        try {
            Color(android.graphics.Color.parseColor(chat.themeColorHex.trim()))
        } catch (_: Throwable) {
            Color(0xFF38BDF8)
        }
    }

    if (showFolderDialog) {
        val folderChoices = remember(availableFolders, effectiveFolder) {
            (listOf("General", "Work", "Personal", "Projects") + availableFolders + listOf(effectiveFolder))
                .map { it.trim() }
                .filter { it.isNotBlank() }
                .distinctBy { it.lowercase() }
        }
        var customFolderInput by remember { mutableStateOf("") }
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { showFolderDialog = false },
            modifier = Modifier.testTag("assign_folder_dialog_${chat.id}"),
            title = {
                Text(
                    text = "Assign Folder for \"${chat.title}\"",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Select a folder or enter a custom category:",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    folderChoices.forEach { folderOption ->
                        val isCurrent = folderOption.equals(effectiveFolder, ignoreCase = true)
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (isCurrent) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable {
                                    onAssignFolder(folderOption)
                                    showFolderDialog = false
                                }
                                .testTag("assign_folder_option_${chat.id}_${folderOption.lowercase()}")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        imageVector = Icons.Default.Folder,
                                        contentDescription = null,
                                        tint = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = folderOption,
                                        style = MaterialTheme.typography.bodyMedium.copy(
                                            fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium
                                        )
                                    )
                                }
                                if (isCurrent) {
                                    Text(
                                        text = "Active",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                        }
                    }
                    OutlinedTextField(
                        value = customFolderInput,
                        onValueChange = { customFolderInput = it },
                        placeholder = { Text("Or new folder name...") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("assign_custom_folder_input_${chat.id}")
                    )
                }
            },
            confirmButton = {
                if (customFolderInput.isNotBlank()) {
                    Button(
                        onClick = {
                            onAssignFolder(customFolderInput.trim())
                            showFolderDialog = false
                        },
                        modifier = Modifier.testTag("assign_custom_folder_save_${chat.id}")
                    ) {
                        Text("Save Folder")
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { showFolderDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .gemiLightBorder(
                surfaceTarget = com.example.haptics.LightBorderSurfaceTarget.HOME_CARDS,
                cornerRadius = 16.dp
            )
            .clip(RoundedCornerShape(16.dp))
            .combinedClickable(
                onClick = onClick,
                onLongClick = { showFolderDialog = true }
            )
            .testTag("chat_card_${chat.id}"),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (isPinned) {
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.22f)
            } else {
                MaterialTheme.colorScheme.surface
            }
        ),
        border = when {
            isPinned -> androidx.compose.foundation.BorderStroke(1.5.dp, accentColor.copy(alpha = 0.8f))
            chat.isDefaultWakeChat -> androidx.compose.foundation.BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
            else -> androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.2f))
        }
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(accentColor.copy(alpha = 0.15f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = getIconForName(chat.iconName),
                        contentDescription = null,
                        tint = accentColor,
                        modifier = Modifier.size(24.dp)
                    )
                }

                Spacer(modifier = Modifier.width(12.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = chat.title,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold)
                        )
                        if (isPinned) {
                            Spacer(modifier = Modifier.width(6.dp))
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = accentColor.copy(alpha = 0.18f),
                                modifier = Modifier.testTag("chat_pinned_badge_${chat.id}")
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.PushPin,
                                        contentDescription = "Pinned to Top",
                                        tint = accentColor,
                                        modifier = Modifier.size(11.dp)
                                    )
                                    Spacer(modifier = Modifier.width(3.dp))
                                    Text(
                                        text = "Pinned",
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 10.sp
                                        ),
                                        color = accentColor
                                    )
                                }
                            }
                        }
                        if (chat.isDefaultWakeChat) {
                            Spacer(modifier = Modifier.width(6.dp))
                            Icon(
                                imageVector = Icons.Default.Star,
                                contentDescription = "Default Wake Target",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }

                    // Auto-Generated Chat Summary Subtitle (3-5 words)
                    if (!chat.summary.isNullOrBlank()) {
                        Spacer(modifier = Modifier.height(3.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.testTag("home_chat_summary_${chat.id}")
                        ) {
                            Icon(
                                imageVector = Icons.Default.AutoAwesome,
                                contentDescription = "Auto Summary",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(13.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = chat.summary.orEmpty(),
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(4.dp))

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val cardExtendedColors = com.example.ui.theme.LocalGemiExtendedColors.current
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                .border(
                                    width = 1.dp,
                                    color = cardExtendedColors.wakeWordHighlight.copy(alpha = 0.45f),
                                    shape = RoundedCornerShape(6.dp)
                                )
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Default.Mic,
                                    contentDescription = null,
                                    tint = cardExtendedColors.wakeWordHighlight,
                                    modifier = Modifier.size(12.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = "\"${chat.wakeWord}\"",
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }

                        Spacer(modifier = Modifier.width(6.dp))
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(
                                    if (chat.isPersistent) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f)
                                    else MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.6f)
                                )
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = if (chat.isPersistent) "💾 Disk" else "⚡ RAM",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                                color = if (chat.isPersistent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.tertiary
                            )
                        }

                        Spacer(modifier = Modifier.width(6.dp))
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f))
                                .clickable { showFolderDialog = true }
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                                .testTag("chat_folder_badge_${chat.id}")
                        ) {
                            Text(
                                text = "📁 $effectiveFolder",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                        }

                        if (chat.isDefaultWakeChat) {
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "Default Target",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }

                    if (tags.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            tags.take(4).forEach { tag ->
                                Text(
                                    text = "#$tag",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.85f)
                                )
                            }
                        }
                    }

                    if (activeReminders.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.85f),
                            modifier = Modifier.testTag("home_chat_reminder_badge_${chat.id}")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = "⏰ ${activeReminders.size} Reminder${if (activeReminders.size == 1) "" else "s"}: ${activeReminders.first().taskText}",
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                                    maxLines = 1,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    if (!matchedMessageSnippet.isNullOrBlank()) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                            modifier = Modifier.testTag("home_chat_deep_search_snippet_${chat.id}")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Search,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(12.dp)
                                )
                                Text(
                                    text = "Matched message: \"$matchedMessageSnippet\"",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    maxLines = 2,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    if (chat.greetingMessage.isNotBlank()) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Greeting: \"${chat.greetingMessage}\"",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("home_chat_greeting_preview_${chat.id}")
                        )
                    }
                }

                IconButton(
                    onClick = onTogglePin,
                    modifier = Modifier.testTag("chat_pin_button_${chat.id}")
                ) {
                    Icon(
                        imageVector = if (isPinned) Icons.Default.PushPin else Icons.Outlined.PushPin,
                        contentDescription = if (isPinned) "Unpin Chat from Top" else "Pin Chat to Top",
                        tint = if (isPinned) accentColor else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp)
                    )
                }

                Box {
                    IconButton(
                        onClick = { menuExpanded = true },
                        modifier = Modifier.testTag("chat_card_menu_${chat.id}")
                    ) {
                        Icon(Icons.Default.MoreVert, contentDescription = "More options")
                    }

                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                        modifier = Modifier.gemiLightBorder(
                            surfaceTarget = com.example.haptics.LightBorderSurfaceTarget.HOME_MENUS,
                            cornerRadius = 12.dp
                        )
                    ) {
                        DropdownMenuItem(
                            text = { Text("Open Chat") },
                            leadingIcon = { Icon(Icons.Default.ArrowForward, contentDescription = null) },
                            onClick = {
                                menuExpanded = false
                                onClick()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Change Folder ($effectiveFolder)...") },
                            leadingIcon = { Icon(Icons.Default.Folder, contentDescription = null) },
                            modifier = Modifier.testTag("chat_menu_change_folder_${chat.id}"),
                            onClick = {
                                menuExpanded = false
                                showFolderDialog = true
                            }
                        )
                        DropdownMenuItem(
                            text = { Text(if (isPinned) "Unpin from Top" else "Pin to Top of List") },
                            leadingIcon = {
                                Icon(
                                    imageVector = if (isPinned) Icons.Default.PushPin else Icons.Outlined.PushPin,
                                    contentDescription = null,
                                    tint = if (isPinned) accentColor else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            },
                            modifier = Modifier.testTag("chat_menu_toggle_pin_${chat.id}"),
                            onClick = {
                                menuExpanded = false
                                onTogglePin()
                            }
                        )
                        if (!chat.isDefaultWakeChat) {
                            DropdownMenuItem(
                                text = { Text("Set as Default Wake Target") },
                                leadingIcon = { Icon(Icons.Default.Star, contentDescription = null) },
                                onClick = {
                                    menuExpanded = false
                                    onSetDefault()
                                }
                            )
                        }
                        DropdownMenuItem(
                            text = { Text("Edit Chat, Greeting & Wake Word") },
                            leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null) },
                            onClick = {
                                menuExpanded = false
                                onEdit()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Clear Channel History", color = MaterialTheme.colorScheme.error) },
                            leadingIcon = {
                                Icon(
                                    Icons.Default.DeleteSweep,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error
                                )
                            },
                            modifier = Modifier.testTag("chat_menu_clear_channel_history_${chat.id}"),
                            onClick = {
                                menuExpanded = false
                                onClearChannelHistory()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Delete Chat", color = MaterialTheme.colorScheme.error) },
                            leadingIcon = { Icon(Icons.Default.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
                            onClick = {
                                menuExpanded = false
                                onDelete()
                            }
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Stopwatch / Timer UI graphic toggle to track time on this listed chat
            ChatStopwatchItemToggle(
                chatId = chat.id,
                seconds = trackedSeconds,
                isRunning = isTimerRunning,
                accentColor = accentColor,
                onToggle = onToggleTimer,
                onReset = onResetTimer,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
fun ImportGeminiBannerCard(onOpenImportDialog: () -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("import_gemini_banner_card"),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        ),
        border = androidx.compose.foundation.BorderStroke(
            1.dp,
            MaterialTheme.colorScheme.primary.copy(alpha = 0.3f)
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Download,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(24.dp)
                )
            }
            Spacer(modifier = Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Load Preexisting Gemini Chat",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "Import via share link or transcript & assign a voice wake word.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Button(
                onClick = onOpenImportDialog,
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                modifier = Modifier.testTag("banner_import_button")
            ) {
                Text(
                    text = "Import",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold)
                )
            }
        }
    }
}

@Composable
fun EmptyChatsPlaceholder(
    onCreateChat: () -> Unit,
    onOpenImportDialog: () -> Unit
) {
    com.example.ui.components.EmptyStateView(
        onCreateNewChat = onCreateChat,
        onOpenImportDialog = onOpenImportDialog
    )
}



@Composable
fun DefaultPersistenceSettingsCard(
    defaultPersistenceEnabled: Boolean,
    onToggleDefaultPersistence: (Boolean) -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("default_persistence_card"),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.Storage,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column {
                    Text(
                        text = "Default Storage Persistence",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
                    )
                    Text(
                        text = if (defaultPersistenceEnabled) "New chats default to SQLite disk persistence" else "New chats default to ephemeral RAM buffers",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            androidx.compose.material3.Switch(
                checked = defaultPersistenceEnabled,
                onCheckedChange = onToggleDefaultPersistence,
                modifier = Modifier.testTag("global_persistence_switch")
            )
        }
    }
}

@Composable
fun CachePreservationSettingsCard(
    preserveCacheEnabled: Boolean,
    onTogglePreserveCache: (Boolean) -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("preserve_cache_card"),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.Save,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column {
                    Text(
                        text = "Preserve Cache Across Sessions",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
                    )
                    Text(
                        text = if (preserveCacheEnabled)
                            "Cleanly closes sockets while preserving staged disk buffers and message history"
                        else
                            "Session switches execute nuclear wipe of local bridge caches",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            androidx.compose.material3.Switch(
                checked = preserveCacheEnabled,
                onCheckedChange = onTogglePreserveCache,
                modifier = Modifier.testTag("preserve_cache_switch")
            )
        }
    }
}

@Composable
fun HeartbeatModeSettingsCard(
    heartbeatEnabled: Boolean,
    onToggleHeartbeat: (Boolean) -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("heartbeat_settings_card"),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.Bolt,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.secondary,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column {
                    Text(
                        text = "Heartbeat Ping Only (Background)",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
                    )
                    Text(
                        text = if (heartbeatEnabled)
                            "Tears down heavy HTTP bridge when minimized, maintaining low-power AlarmManager heartbeat & alarm alerts"
                        else
                            "Keeps continuous HTTP bridge running while minimized",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            androidx.compose.material3.Switch(
                checked = heartbeatEnabled,
                onCheckedChange = onToggleHeartbeat,
                modifier = Modifier.testTag("heartbeat_ping_switch")
            )
        }
    }
}

@Composable
fun HandsFreeVoiceSettingsCard(
    isHandsFreeActive: Boolean,
    dictateTrigger: String,
    sendTrigger: String,
    heartbeatTrigger: String,
    onToggleHandsFree: (Boolean) -> Unit,
    onOpenWakeSettings: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("hands_free_settings_card"),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
        ),
        border = if (isHandsFreeActive) {
            androidx.compose.foundation.BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.6f))
        } else null
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.Hearing,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column {
                        Text(
                            text = "Hands-Free Voice Dictation",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
                        )
                        Text(
                            text = if (isHandsFreeActive)
                                "Real-time voice stream typing directly into chat input"
                            else
                                "Paused - toggle to activate continuous voice triggers",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                androidx.compose.material3.Switch(
                    checked = isHandsFreeActive,
                    onCheckedChange = onToggleHandsFree,
                    modifier = Modifier.testTag("hands_free_global_switch")
                )
            }

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.7f),
                onClick = onOpenWakeSettings
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Configured Trigger Words:",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = "🎤 \"$dictateTrigger\"",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = "🚀 \"$sendTrigger\"",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = "⚡ \"$heartbeatTrigger\"",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.secondary
                            )
                        }
                    }
                    Icon(
                        imageVector = Icons.Default.ArrowForward,
                        contentDescription = "Edit Triggers",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
    }
}
