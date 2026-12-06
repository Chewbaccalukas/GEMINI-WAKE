package com.example.ui.screens

import com.example.ui.*
import com.example.ui.components.gemiLightBorder
import android.content.ClipboardManager
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Hearing
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.AccessTime
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Workspaces
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.foundation.Image
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import android.graphics.BitmapFactory
import com.example.voice.HandsFreeVoiceState
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.VideoFile
import coil.compose.AsyncImage
import coil.compose.SubcomposeAsyncImage
import coil.request.ImageRequest
import com.example.media.ImageExportHelper
import com.example.media.MediaAttachmentManager
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.input.key.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.importer.ImportProgressState
import com.example.ui.components.ChatImportProgressBanner
import com.example.ai.ActiveKeyType
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Folder
import com.example.ui.components.VoiceWaveformVisualizer
import com.example.ui.components.WakeWordListeningStatusBanner
import com.example.ui.components.ForceImeSendActionScope
import com.example.ui.components.handleEnterToSend
import com.example.ui.components.isPlainEnterKey
import com.example.data.model.ChatMessage
import com.example.data.model.ChatSession
import com.example.coupler.StagedImageInfo
import android.net.Uri
import com.example.ui.components.StagedImageTray
import com.example.ui.components.ScreenshotHeadsUpBanner
import com.example.ui.TriggerBanner
import com.example.ui.components.getIconForName
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Lightbulb
import com.example.data.model.PromptTemplate
import com.example.ui.components.BottomBarNetworkStatusIcon
import com.example.ui.components.CreatePromptDialog
import com.example.ui.components.FloatingMovableChatInput
import com.example.ui.components.WebSearchAndHistoryBar
import com.example.util.NetworkConnectionState
import com.example.util.VoiceCommandHistoryEntry
import com.example.util.WebLinkHistoryEntry
import com.example.util.WebLinkHistoryManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.OpenWith
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.VerticalAlignBottom
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.material3.HorizontalDivider
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.res.stringResource
import com.example.R
import com.example.ui.components.ChatCustomizableBackgroundLayer
import com.example.ui.components.ChatOptionsDrawerOverlay
import com.example.ui.components.ChatSecondaryControlsStrip
import com.example.ui.components.CompactMiniAudioPlayerBar
import com.example.ui.components.MarkdownMessageContent
import com.example.ui.components.MiniAudioPlayerUiState
import com.example.ui.components.PREDEFINED_CHAT_COLOR_PALETTES
import com.example.ui.components.PinnedTurnsSheet
import com.example.ui.components.ProceduralChatWallpaper
import com.example.ui.components.ThemePickerBottomSheet
import com.example.ui.components.wakeWordListeningAmbientGlow
import com.example.ui.theme.ChatWallpaperPreset
import com.example.ui.theme.GemiThemePalette
import com.example.ui.theme.LocalChatThemeColors
import com.example.ui.theme.ThemePreferenceRepository
import com.example.util.AppSettingsManager
import com.example.util.LocalPinnedTurnsStore
import com.example.util.PinnedTurnRecord
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatDetailScreen(
    chat: ChatSession,
    messages: List<ChatMessage>,
    streamingText: String?,
    isGenerating: Boolean,
    errorMessage: String?,
    triggerBanner: TriggerBanner?,
    isAutoSpeakEnabled: Boolean,
    isSpeaking: Boolean,
    bufferMetrics: com.example.cache.BufferMetrics,
    hasMoreOlderMessages: Boolean,
    isLoadingOlder: Boolean,
    openChatTimerSeconds: Long = 0L,
    isOpenChatTimerRunning: Boolean = false,
    showUsageLimitsComparison: Boolean = true,
    customPrompts: List<PromptTemplate> = emptyList(),
    onBack: () -> Unit,
    onSendMessage: (String) -> Unit,
    onToggleAutoSpeak: () -> Unit,
    onSpeakText: (String) -> Unit,
    onStopSpeaking: () -> Unit,
    onClearHistory: () -> Unit,
    onEditChat: () -> Unit,
    onLoadOlderMessages: () -> Unit,
    onOpenBufferBridgeDialog: () -> Unit,
    onOpenCouplerDialog: () -> Unit = {},
    onDismissTriggerBanner: () -> Unit,
    onToggleChatPersistence: () -> Unit = {},
    onToggleOpenChatTimer: () -> Unit = {},
    onResetOpenChatTimer: () -> Unit = {},
    onToggleUsageLimitsComparison: (Boolean) -> Unit = {},
    onAddCustomPrompt: (String, String) -> Unit = { _, _ -> },
    onDeleteCustomPrompt: (String) -> Unit = {},
    isHandsFreeActive: Boolean = false,
    handsFreeVoiceState: HandsFreeVoiceState = HandsFreeVoiceState.IDLE,
    dictateTrigger: String = "Dictate",
    sendTrigger: String = "Send",
    heartbeatTrigger: String = "Heartbeat",
    draftSpokenText: String = "",
    onToggleHandsFree: () -> Unit = {},
    stagedImageUri: Uri? = null,
    stagedImageInfo: StagedImageInfo? = null,
    screenshotBanner: StagedImageInfo? = null,
    onDismissScreenshotBanner: () -> Unit = {},
    onRemoveStagedImage: () -> Unit = {},
    onDispatchScreenshotToCoupler: (String) -> Unit = {},
    importProgressState: ImportProgressState = ImportProgressState(),
    onCancelImport: () -> Unit = {},
    activeKeyType: ActiveKeyType = ActiveKeyType.PRIMARY,
    onToggleActiveKey: () -> Unit = {},
    onTakePhoto: () -> Unit = {},
    onBrowseFiles: () -> Unit = {},
    stagedAttachment: com.example.ui.AttachmentPayload? = null,
    onClearStagedAttachment: () -> Unit = {},
    onUpdateChatTheme: (com.example.ui.theme.AppTheme) -> Unit = {},
    isVoiceRecording: Boolean = false,
    isInChatDictationActive: Boolean = false,
    audioRmsDb: Float = 0f,
    viewModel: com.example.ui.MainViewModel? = null,
    onStartVoiceRecording: () -> Unit = {},
    onToggleInChatDictation: () -> Unit = {
        if (viewModel != null) {
            viewModel.onUserTappedInChatMicButton()
        } else {
            onStartVoiceRecording()
        }
    },
    activeVoiceEngineMode: com.example.voice.VoiceEngineMode = com.example.voice.VoiceEngineMode.GEMINI_ORION,
    onToggleNeuralVoiceDictationMode: (() -> Unit)? = null,
    onSendVoiceRecording: (String) -> Unit = {},
    onCancelVoiceRecording: () -> Unit = {},
    onOpenControlSheet: () -> Unit = {},
    onOpenImportDialog: () -> Unit = {},
    onPowerExit: () -> Unit = {},
    networkState: NetworkConnectionState = NetworkConnectionState.ONLINE_WIFI,
    onRefreshNetwork: () -> Unit = {},
    webLinkHistory: List<WebLinkHistoryEntry> = emptyList(),
    onOpenChatLink: (String, String?) -> Unit = { _, _ -> },
    onSubmitWebSearchOrUrl: (String) -> Unit = {},
    onOpenWebHistoryEntry: (WebLinkHistoryEntry) -> Unit = {},
    onDeleteWebHistoryEntry: (String) -> Unit = {},
    onClearAllWebHistory: () -> Unit = {},
    voiceCommandHistory: List<VoiceCommandHistoryEntry> = emptyList(),
    onDeleteVoiceCommandEntry: (String) -> Unit = {},
    onClearAllVoiceCommands: () -> Unit = {},
    onClearCorruptedHistory: () -> Unit = {},
    onTextInputFocusChanged: (Boolean) -> Unit = {},
    wakeRetriggerEventId: Long = 0L,
    isSleepMode: Boolean = false,
    sleepModeReason: String = "",
    onEnterSleepMode: () -> Unit = {},
    onExitSleepMode: () -> Unit = {},
    onShareLogsAsJson: () -> Unit = {},
    onShareLogsAsCsv: () -> Unit = {},
    isWakeWordListening: Boolean = false,
    lastHeardText: String = "",
    wakeConversationSummary: com.example.voice.WakeConversationSummary? = null,
    isFavoriteChat: Boolean = false,
    onToggleFavoriteChat: () -> Unit = {},
    isPinnedChat: Boolean = false,
    onTogglePinChat: () -> Unit = {},
    onGenerateWakeAiSummary: () -> Unit = {},
    onOpenWakeFavoritesPicker: () -> Unit = {},
    onDismissWakeSummary: () -> Unit = {},
    chatCategory: String? = null,
    chatTags: Set<String> = emptySet(),
    allChats: List<ChatSession> = emptyList(),
    chatCategoryMap: Map<Long, String> = emptyMap(),
    messageCategoryMap: Map<Long, String> = emptyMap(),
    onSelectChatFromCategoryBar: (Long) -> Unit = {},
    highlightedMessageId: Long? = null,
    onConsumeHighlightedMessage: () -> Unit = {},
    onReassignChatCategory: (String) -> Unit = {},
    attachedImageUri: Uri? = stagedAttachment?.uri?.takeIf { stagedAttachment.mimeType.startsWith("image/") },
    onStageAttachedImageUri: (Uri?) -> Unit = {},
    onClearAttachedImage: () -> Unit = onClearStagedAttachment,
    onCheckAndStageClipboardImage: () -> Boolean = { false },
    onUpdateChatAppearance: (paletteId: String, backgroundStyle: String, primaryHex: String) -> Unit = { _, _, _ -> },
    pendingWakeQuery: String? = null,
    onConsumePendingWakeQuery: () -> String? = { pendingWakeQuery },
    pendingReminderCandidate: com.example.reminder.ReminderCandidate? = null,
    chatReminders: List<com.example.reminder.ChatReminder> = emptyList(),
    onConfirmReminderCandidate: (com.example.reminder.ReminderCandidate) -> Unit = {},
    onDismissReminderCandidate: () -> Unit = {},
    onCompleteReminder: (String) -> Unit = {},
    onDeleteReminder: (String) -> Unit = {},
    onAnalyzeMedia: (Uri, String) -> Unit = { _, _ -> },
    onOpenImageGeneration: () -> Unit = {},
    currentlyPlayingMessageId: Long? = null,
    isAudioTrackPlaying: Boolean = false,
    playbackProgress: Float = 0f,
    playbackSpeed: Float = 1.0f,
    currentPositionMs: Long = 0L,
    durationMs: Long = 0L,
    isAudioMuted: Boolean = false,
    sleepTimerMinutes: Int? = null,
    convertingAudioMessageIds: Set<Long> = emptySet(),
    onReadAloud: (Long) -> Unit = {},
    onToggleAudio: (Long, String) -> Unit = { _, _ -> },
    onSeekAudio: (Float) -> Unit = {},
    onPlaybackSpeedChange: (Float) -> Unit = {},
    onToggleAudioMute: () -> Unit = {},
    onSkipBackward: (() -> Unit)? = null,
    onSkipForward: (() -> Unit)? = null,
    onSetSleepTimer: ((Int?) -> Unit)? = null,
    recentHistory: List<com.example.ui.components.AudioHistoryItem> = emptyList(),
    onSelectHistoryTrack: ((com.example.ui.components.AudioHistoryItem) -> Unit)? = null,
    equalizerPalette: com.example.ui.components.EqualizerPalette = com.example.ui.components.EqualizerPalette.ACCENT,
    equalizerSensitivity: Float = 1.0f,
    onEqualizerSettingsChange: ((com.example.ui.components.EqualizerPalette, Float) -> Unit)? = null,
    onFlushRamBuffer: () -> Unit = { viewModel?.flushRamAndTransientDiskBuffer() },
    smartReplyState: com.example.ai.SmartReplyUiState? = null,
    onSelectSmartChip: ((com.example.ai.SmartReplyChip) -> Unit)? = null,
    onRetrySmartChips: (() -> Unit)? = null,
    onDismissSmartChips: (() -> Unit)? = null,
    isCloudSyncFlushing: Boolean = false,
    onFlushToCloud: () -> Unit = { viewModel?.flushActiveChatToCloud(chat.id) },
    activateTextInputEvent: Long = 0L,
    isStagingAttachment: Boolean = false,
    attachmentStagingError: String? = null,
    onDismissAttachmentStagingError: () -> Unit = { viewModel?.clearAttachmentStagingError() },
    voiceActivityState: com.example.voice.VoiceActivityIndicatorState? = null,
    onToggleActivityListening: (() -> Unit)? = null,
    onCancelPendingActivityConfirmation: () -> Unit = { viewModel?.cancelPendingDictionaryConfirmation() },
    onOpenVoiceDiagnostics: () -> Unit = {},
    isTurnWatchdogPromptVisible: Boolean = false,
    onCancelActiveTurn: () -> Unit = { viewModel?.cancelActiveGenerationTurn() },
    onShareChatAsText: (() -> Unit)? = null,
    onExportChatAsZip: (() -> Unit)? = null,
    onOpenImportExportHub: (() -> Unit)? = null,
    miniAudioState: MiniAudioPlayerUiState = MiniAudioPlayerUiState(),
    onToggleMiniAudioPlayPause: () -> Unit = { viewModel?.toggleMiniAudioPlayPause() },
    onStopAndDismissMiniAudio: () -> Unit = { viewModel?.stopAndDismissMiniAudio() },
    renderCategoryCollapsedEdgePill: Boolean = true,
    onOpenPdfPreview: ((uriString: String, fileName: String?, fallbackBytes: ByteArray?) -> Unit)? = if (viewModel != null) {
        { uri, name, bytes -> viewModel.openChatPdfPreviewFromUri(uri, name, bytes) }
    } else {
        null
    },
    onOpenLocalPdfPickerForSplit: (() -> Unit)? = null
) {


    var fallbackChatOptionsDrawerOpen by remember(chat.id) { mutableStateOf(false) }
    val vmChatOptionsDrawerOpen = viewModel?.isChatOptionsDrawerOpen?.collectAsState()?.value
    val isChatOptionsDrawerOpen = vmChatOptionsDrawerOpen ?: fallbackChatOptionsDrawerOpen
    val vmTurnWatchdogPromptVisible = viewModel?.isTurnWatchdogPromptVisible?.collectAsStateWithLifecycle()?.value == true
    val effectiveTurnWatchdogPromptVisible = isTurnWatchdogPromptVisible || vmTurnWatchdogPromptVisible
    val inChatAcousticBanner by com.example.profile.AcousticProfileVaultManager.inChatWarningBanner.collectAsState()
    val localCtxForAcousticBanner = androidx.compose.ui.platform.LocalContext.current

    androidx.compose.runtime.DisposableEffect(chat.id) {
        com.example.profile.AcousticProfileVaultManager.setChatSessionActive(true)
        onDispose {
            com.example.profile.AcousticProfileVaultManager.setChatSessionActive(false)
        }
    }
    val openChatOptionsDrawer: () -> Unit = {
        if (viewModel != null) {
            viewModel.openChatOptionsDrawer()
        } else {
            fallbackChatOptionsDrawerOpen = true
        }
    }
    val closeChatOptionsDrawer: () -> Unit = {
        if (viewModel != null) {
            viewModel.closeChatOptionsDrawer()
        } else {
            fallbackChatOptionsDrawerOpen = false
        }
    }

    BackHandler(enabled = !isChatOptionsDrawerOpen) {
        onBack()
    }
    BackHandler(enabled = isChatOptionsDrawerOpen) {
        closeChatOptionsDrawer()
    }

    val context = LocalContext.current
    val shareTxtScope = rememberCoroutineScope()
    val shareChatAsPlainTextAction: () -> Unit = {
        if (onShareChatAsText != null) {
            onShareChatAsText.invoke()
        } else {
            val exportable = com.example.nexus.engine.ChatSessionTranscriptExporter.filterAndNormalizeMessages(messages)
            if (exportable.isEmpty()) {
                Toast.makeText(
                    context,
                    context.getString(R.string.chat_share_txt_empty),
                    Toast.LENGTH_SHORT
                ).show()
            } else {
                shareTxtScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    val tempFile = com.example.nexus.engine.ChatSessionTranscriptExporter.writeTempChatExportFile(
                        context = context,
                        chat = chat,
                        messages = messages,
                        format = com.example.nexus.engine.ChatExportFormat.PLAIN_TEXT
                    )
                    val shareIntent = com.example.nexus.engine.ChatSessionTranscriptExporter.createShareChatExportIntent(
                        context = context,
                        exportedFile = tempFile,
                        format = com.example.nexus.engine.ChatExportFormat.PLAIN_TEXT,
                        chatTitle = chat.title
                    )
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                        context.startActivity(shareIntent)
                    }
                }
            }
        }
    }
    var inputText by remember(chat.id) { mutableStateOf(TextFieldValue("")) }
    var isSending by remember { mutableStateOf(false) }
    var showPromptsBar by remember(chat.id) { mutableStateOf(false) }
    var showCreatePromptDialog by remember(chat.id) { mutableStateOf(false) }
    var showThemeCustomizationDialog by remember(chat.id) { mutableStateOf(false) }
    var showWebHistoryBar by remember(chat.id) { mutableStateOf(false) }
    var isSummaryCardVisible by remember(chat.id) { mutableStateOf(false) }
    var isSummaryCardExpanded by remember(chat.id) { mutableStateOf(false) }
    var isChatCategoryBarCollapsed by remember(chat.id) { mutableStateOf(true) }
    var selectedChatCategoryFilter by remember(chat.id, chatCategory) { mutableStateOf<String?>(chatCategory) }
    var isInputFloating by remember(chat.id) { mutableStateOf(false) }
    var isFloatingCollapsedToDot by remember(chat.id) { mutableStateOf(false) }
    var floatingAnchorX by remember(chat.id) { mutableStateOf(0.08f) }
    var floatingAnchorY by remember(chat.id) { mutableStateOf(0.68f) }
    var floatingContainerWidthPx by remember(chat.id) { mutableIntStateOf(0) }
    var floatingContainerHeightPx by remember(chat.id) { mutableIntStateOf(0) }
    var isComposerInputFocused by remember(chat.id) { mutableStateOf(false) }
    val composerFocusRequester = remember(chat.id) { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current
    var pendingAutoFocusFloating by remember(chat.id) { mutableStateOf(false) }
    val vmActivateTextInputEvent = viewModel?.activateTextInputEvent?.collectAsState()?.value ?: 0L
    val vmFocusComposerOnlyEvent = viewModel?.focusComposerOnlyEvent?.collectAsState()?.value ?: 0L
    val effectiveActivateTextInputEvent = activateTextInputEvent + vmActivateTextInputEvent
    val vmStagingAttachment = viewModel?.isStagingAttachment?.collectAsState()?.value ?: false
    val effectiveIsStagingAttachment = isStagingAttachment || vmStagingAttachment
    val vmStagingError = viewModel?.attachmentStagingError?.collectAsState()?.value
    val effectiveAttachmentStagingError = attachmentStagingError ?: vmStagingError
    val activateComposerInput: () -> Unit = {
        if (isInputFloating && isFloatingCollapsedToDot) {
            isFloatingCollapsedToDot = false
            pendingAutoFocusFloating = true
        } else {
            runCatching { composerFocusRequester.requestFocus() }
            keyboardController?.show()
        }
    }
    LaunchedEffect(effectiveActivateTextInputEvent) {
        if (effectiveActivateTextInputEvent > 0L) {
            activateComposerInput()
        }
    }
    LaunchedEffect(vmFocusComposerOnlyEvent) {
        if (vmFocusComposerOnlyEvent > 0L) {
            if (isInputFloating && isFloatingCollapsedToDot) {
                isFloatingCollapsedToDot = false
                kotlinx.coroutines.yield()
            }
            viewModel?.markManualMicFocusRequested(1800L)
            runCatching { composerFocusRequester.requestFocus() }
        }
    }
    LaunchedEffect(isInputFloating, isFloatingCollapsedToDot, pendingAutoFocusFloating) {
        if (pendingAutoFocusFloating && (!isInputFloating || !isFloatingCollapsedToDot)) {
            kotlinx.coroutines.yield()
            runCatching { composerFocusRequester.requestFocus() }
            keyboardController?.show()
            pendingAutoFocusFloating = false
        }
    }
    val isNexusTabVisible by com.example.util.AppSettingsManager.nexusTabVisible.collectAsState()
    val isChatProfileTabVisible by com.example.util.AppSettingsManager.chatProfileTabVisible.collectAsState()
    val isChatProfileTabPinned by com.example.util.AppSettingsManager.chatProfileTabPinned.collectAsState()
    val isChatResponseDazzlerEnabled by com.example.util.AppSettingsManager.chatResponseDazzlerEnabled.collectAsState()
    val chatResponseDazzlerIntensity by com.example.util.AppSettingsManager.chatResponseDazzlerIntensity.collectAsState()
    val isChatResponseDazzlerHapticEnabled by com.example.util.AppSettingsManager.chatResponseDazzlerHapticEnabled.collectAsState()
    val isQuietModeEnabled by com.example.util.AppSettingsManager.quietModeEnabled.collectAsState()
    val listState = rememberLazyListState()
    var pulsingJumpMessageId by remember(chat.id) { mutableStateOf<Long?>(null) }
    val allPinnedTurns by LocalPinnedTurnsStore.pinnedTurns.collectAsStateWithLifecycle()
    val currentChatPinnedTurns = remember(allPinnedTurns, chat.id) {
        allPinnedTurns.filter { it.isPinned && it.chatId == chat.id }
    }
    var showPinnedTurnsSheet by remember(chat.id) { mutableStateOf(false) }
    var showHeaderOverflowMenu by remember(chat.id) { mutableStateOf(false) }
    var isSPenDockExpanded by remember(chat.id) { mutableStateOf(false) }
    val activeDeviceEnvelope by com.example.profile.HardwareProfileOptimizerAndSyncManager.activeEnvelope.collectAsStateWithLifecycle()
    val vmCleanMainScreenModeEnabled = viewModel?.cleanMainScreenModeEnabled?.collectAsStateWithLifecycle()?.value ?: false
    val localConfigForErgonomics = androidx.compose.ui.platform.LocalConfiguration.current

    val edgeCategoriesSignal by com.example.ui.components.GlobalDrawerController.toggleCategoriesEdgeEvent.collectAsStateWithLifecycle()
    var lastHandledEdgeCategoriesSignal by remember { mutableStateOf(edgeCategoriesSignal) }
    LaunchedEffect(edgeCategoriesSignal) {
        if (edgeCategoriesSignal > lastHandledEdgeCategoriesSignal) {
            lastHandledEdgeCategoriesSignal = edgeCategoriesSignal
            isChatCategoryBarCollapsed = !isChatCategoryBarCollapsed
        }
    }

    val edgePinnedTurnsSignal by com.example.ui.components.GlobalDrawerController.openPinnedTurnsEdgeEvent.collectAsStateWithLifecycle()
    var lastHandledEdgePinnedTurnsSignal by remember { mutableStateOf(edgePinnedTurnsSignal) }
    LaunchedEffect(edgePinnedTurnsSignal) {
        if (edgePinnedTurnsSignal > lastHandledEdgePinnedTurnsSignal) {
            lastHandledEdgePinnedTurnsSignal = edgePinnedTurnsSignal
            showPinnedTurnsSheet = true
        }
    }

    // Multimodal Photo & Video Picker (up to 3 items)
    val attachImagePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 3)
    ) { uris: List<Uri> ->
        if (uris.isNotEmpty()) {
            uris.forEach { uri ->
                try {
                    context.contentResolver.takePersistableUriPermission(
                        uri,
                        android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                } catch (_: Exception) {}
            }
            if (viewModel != null) {
                viewModel.addMediaAttachments(uris, context)
            } else {
                onStageAttachedImageUri(uris.first())
            }
        }
    }

    // Photo Picker for Media Analysis (Images & Video)
    val analyzeMediaPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        if (uri != null) {
            val mimeType = context.contentResolver.getType(uri) ?: "image/jpeg"
            onAnalyzeMedia(uri, mimeType)
        }
    }

    // Photo Picker for Custom Chat Background Image
    val customBackgroundPhotoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        if (uri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: Exception) {}
            val matchedPalette = PREDEFINED_CHAT_COLOR_PALETTES.firstOrNull { it.id == chat.colorPaletteId }
            val hex = matchedPalette?.primaryHex ?: chat.themeColorHex
            onUpdateChatAppearance(chat.colorPaletteId, "custom:$uri", hex)
        }
    }

    val vmClipboardSnapshot by (viewModel?.clipboardSnapshot?.collectAsState()
        ?: remember { mutableStateOf<com.example.util.ClipboardSnapshot?>(null) })

    // Helper to inspect system ClipboardManager.primaryClipDescription for image/* and copy URI into offline_attachments
    val tryPasteImageFromClipboard: (Boolean) -> Boolean = { showFeedbackToast ->
        val clipboard = com.example.util.ClipboardHelper.resolveClipboardManager(context)
        val hasImageMime = clipboard?.primaryClipDescription?.hasMimeType("image/*") == true ||
            com.example.util.ClipboardHelper.hasClipboardImage(context)
        val handledByViewModel = if (viewModel != null) {
            viewModel.checkAndStageClipboardImage(context, forceFromUserAction = showFeedbackToast)
        } else {
            onCheckAndStageClipboardImage()
        }
        if (handledByViewModel) {
            if (showFeedbackToast) {
                Toast.makeText(context, "Image pasted from clipboard", Toast.LENGTH_SHORT).show()
            }
            true
        } else if (viewModel == null && hasImageMime) {
            val foundPair = com.example.util.ClipboardHelper.findReadableImageWithMime(context)
            if (foundPair != null) {
                shareTxtScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    val copied = com.example.media.MediaAttachmentManager.copyClipboardImageToOfflineAttachments(
                        context = context,
                        uri = foundPair.first,
                        mimeTypeHint = foundPair.second
                    )
                    if (copied is com.example.media.CachedCopyResult.Success) {
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                            onStageAttachedImageUri(copied.uri)
                            if (showFeedbackToast) {
                                Toast.makeText(context, "Image pasted from clipboard", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }
                true
            } else {
                if (showFeedbackToast) {
                    Toast.makeText(context, "No image (PNG/JPEG) found on clipboard", Toast.LENGTH_SHORT).show()
                }
                false
            }
        } else {
            if (showFeedbackToast) {
                Toast.makeText(context, "No image (PNG/JPEG) found on clipboard", Toast.LENGTH_SHORT).show()
            }
            false
        }
    }

    LaunchedEffect(
        chat.id,
        isComposerInputFocused,
        attachedImageUri,
        stagedAttachment,
        vmClipboardSnapshot?.clipFingerprint
    ) {
        if (attachedImageUri == null && stagedAttachment == null) {
            val snapshotHasImage = vmClipboardSnapshot?.imageUri != null
            if (isComposerInputFocused || snapshotHasImage) {
                delay(120L)
                tryPasteImageFromClipboard(false)
            }
        }
    }

    val themeCustomization by ThemePreferenceRepository.themeState.collectAsStateWithLifecycle()
    val chatThemeColors = LocalChatThemeColors.current
    val matchedStudioPalette = remember(chat.colorPaletteId) {
        GemiThemePalette.entries.firstOrNull {
            it.id.equals(chat.colorPaletteId, ignoreCase = true) ||
                it.displayName.equals(chat.colorPaletteId, ignoreCase = true)
        }
    }
    val matchedPalette = remember(chat.colorPaletteId) {
        PREDEFINED_CHAT_COLOR_PALETTES.firstOrNull { it.id.equals(chat.colorPaletteId, ignoreCase = true) }
    }
    val accentColor = when {
        matchedStudioPalette != null -> chatThemeColors.primaryAccent
        chat.colorPaletteId.isBlank() || chat.colorPaletteId.equals("DEFAULT", ignoreCase = true) -> chatThemeColors.primaryAccent
        matchedPalette != null -> matchedPalette.primaryColor
        else -> chatThemeColors.primaryAccent
    }

    // STRICT SESSION ISOLATION & PLACEHOLDER FILTERING:
    // Filter messages strictly to this chat.id and exclude empty/legacy audio placeholders
    val isolatedMessages = remember(chat.id, messages) {
        messages.filter { it.chatId == chat.id && it.hasPersistableContent }
    }

    // Re-key LaunchedEffect(chat.id) so switching between different chats immediately purges active state & scrolls to fresh thread.
    // Preserve any pending incoming Tellinor Coupler / PROCESS_TEXT prefill without truncation.
    LaunchedEffect(chat.id) {
        viewModel?.onEnterChatScreen(chat.id)
        onConsumePendingWakeQuery()
        isSummaryCardVisible = false
        isSummaryCardExpanded = false
        val incomingPrefill = viewModel?.consumePendingComposerPrefillText()
        inputText = if (!incomingPrefill.isNullOrBlank()) {
            TextFieldValue(
                text = incomingPrefill,
                selection = androidx.compose.ui.text.TextRange(incomingPrefill.length)
            )
        } else {
            TextFieldValue("")
        }
        isSending = false
        closeChatOptionsDrawer()
        showPromptsBar = false
        if (isolatedMessages.isNotEmpty() && highlightedMessageId == null) {
            val headerOffset = if (hasMoreOlderMessages) 1 else 0
            listState.scrollToItem((headerOffset + isolatedMessages.size - 1).coerceAtLeast(0))
        } else if (isolatedMessages.isEmpty()) {
            listState.scrollToItem(0)
        }
    }

    val livePendingPrefill = viewModel?.pendingComposerPrefillText?.collectAsState()?.value
    LaunchedEffect(chat.id, livePendingPrefill) {
        if (!livePendingPrefill.isNullOrBlank()) {
            val consumed = viewModel.consumePendingComposerPrefillText()
            if (!consumed.isNullOrBlank()) {
                inputText = TextFieldValue(
                    text = consumed,
                    selection = androidx.compose.ui.text.TextRange(consumed.length)
                )
            }
        }
    }

    LaunchedEffect(chat.id, inputText) {
        viewModel?.syncActivePromptInputState(
            text = inputText.text,
            selectionStart = inputText.selection.start,
            selectionEnd = inputText.selection.end
        )
    }

    val restoredBufferEvent = viewModel?.restoredPromptBufferEvent?.collectAsState()?.value
    LaunchedEffect(chat.id, restoredBufferEvent?.eventId) {
        val event = restoredBufferEvent ?: return@LaunchedEffect
        val maxLen = event.text.length
        inputText = TextFieldValue(
            text = event.text,
            selection = androidx.compose.ui.text.TextRange(
                start = event.selectionStart.coerceIn(0, maxLen),
                end = event.selectionEnd.coerceIn(0, maxLen)
            )
        )
        viewModel.consumeRestoredPromptBufferEvent()
    }

    // Voice recognition is decoupled from the bottom text input box:
    // When a wake-word or voice trigger executes, keep inputText completely blank and do NOT request focus or trigger the soft keyboard (IME).
    LaunchedEffect(wakeRetriggerEventId) {
        if (wakeRetriggerEventId > 0L) {
            inputText = TextFieldValue("")
            isSending = false
        }
    }

    // When manual in-chat voice dictation is active, mirror the live spoken transcript into the composer
    // text field in real time so the user can see their words while speaking, and clear it once auto-sent
    // (or keep staged partial text in the composer for manual review if ERROR_CLIENT(5) interrupted dictation).
    val isDictationScopedToComposer = isInChatDictationActive
    val vmDictationPreviewText = viewModel?.dictationPreviewText?.collectAsState()?.value.orEmpty()
    var wasInChatDictationActive by remember { mutableStateOf(false) }
    LaunchedEffect(isInChatDictationActive, vmDictationPreviewText, lastHeardText, draftSpokenText) {
        if (isInChatDictationActive) {
            wasInChatDictationActive = true
            val liveTranscript = vmDictationPreviewText.trim()
                .ifBlank { lastHeardText.trim() }
                .ifBlank { draftSpokenText.trim() }
            if (liveTranscript.isNotBlank() && inputText.text.trim() != liveTranscript) {
                inputText = TextFieldValue(
                    text = liveTranscript,
                    selection = androidx.compose.ui.text.TextRange(liveTranscript.length)
                )
            }
        } else if (wasInChatDictationActive) {
            wasInChatDictationActive = false
            val stagedFallback = draftSpokenText.trim()
            if (stagedFallback.isNotBlank()) {
                inputText = TextFieldValue(
                    text = stagedFallback,
                    selection = androidx.compose.ui.text.TextRange(stagedFallback.length)
                )
            } else {
                inputText = TextFieldValue("")
            }
        } else if (draftSpokenText.isNotBlank() && inputText.text.isBlank()) {
            val stagedFallback = draftSpokenText.trim()
            inputText = TextFieldValue(
                text = stagedFallback,
                selection = androidx.compose.ui.text.TextRange(stagedFallback.length)
            )
        }
    }

    val density = androidx.compose.ui.platform.LocalDensity.current
    val imeBottomPx = WindowInsets.ime.getBottom(density)
    val isImeOpen = imeBottomPx > 0
    val latestMessage = isolatedMessages.lastOrNull()
    val latestAssistantMessageId = remember(isolatedMessages) {
        isolatedMessages.lastOrNull { !it.sender.equals("user", ignoreCase = true) }?.id
    }
    val vmSmartReplyState = viewModel?.smartReplyState?.collectAsState()?.value
    val resolvedSmartReplyState = smartReplyState ?: vmSmartReplyState ?: com.example.ai.SmartReplyUiState.Idle

    LaunchedEffect(
        chat.id,
        isolatedMessages.size,
        latestMessage?.id,
        latestMessage?.updatedAt,
        isGenerating
    ) {
        val activeVm = viewModel ?: return@LaunchedEffect
        if (isGenerating || isolatedMessages.isEmpty()) {
            activeVm.clearSmartRepliesForActiveTurn()
        } else {
            activeVm.requestSmartRepliesForConversation(
                chatId = chat.id,
                recentMessages = isolatedMessages
            )
        }
    }

    LaunchedEffect(chat.id, highlightedMessageId) {
        val targetId = highlightedMessageId ?: return@LaunchedEffect
        val (currentMessages, hasOlder, layoutCount) = androidx.compose.runtime.snapshotFlow {
            Triple(isolatedMessages, hasMoreOlderMessages, listState.layoutInfo.totalItemsCount)
        }.first { (msgs, _, _) -> msgs.any { it.id == targetId } }

        val idx = currentMessages.indexOfFirst { it.id == targetId }
        if (idx >= 0) {
            val headerOffset = if (hasOlder) 1 else 0
            val fallbackTotal = headerOffset + currentMessages.size
            val effectiveTotal = if (layoutCount > 0) layoutCount else fallbackTotal
            // Yield so LazyColumn completes measurement/layout after older-page hydration before animating scroll
            kotlinx.coroutines.yield()
            val refreshedCount = listState.layoutInfo.totalItemsCount
            val maxBound = ((if (refreshedCount > 0) refreshedCount else effectiveTotal) - 1).coerceAtLeast(0)
            val boundedTargetIndex = (headerOffset + idx).coerceIn(0, maxBound)
            try {
                val currentTop = listState.firstVisibleItemIndex
                if (kotlin.math.abs(currentTop - boundedTargetIndex) > 16) {
                    val prePosition = if (currentTop > boundedTargetIndex) {
                        (boundedTargetIndex + 3).coerceIn(0, maxBound)
                    } else {
                        (boundedTargetIndex - 3).coerceIn(0, maxBound)
                    }
                    listState.scrollToItem(prePosition)
                }
                listState.animateScrollToItem(boundedTargetIndex)
            } catch (e: IndexOutOfBoundsException) {
                android.util.Log.e("ChatDetailScreen", "Swallowed bounded jump scroll exception", e)
            }
            pulsingJumpMessageId = targetId
            delay(1400L)
            pulsingJumpMessageId = null
            onConsumeHighlightedMessage()
        }
    }

    LaunchedEffect(messages.size) {
        if (highlightedMessageId == null && pulsingJumpMessageId == null && messages.isNotEmpty()) {
            try {
                listState.animateScrollToItem(messages.size - 1)
            } catch (e: IndexOutOfBoundsException) {
                Log.e("ChatDetailScreen", "Swallowed scroll bounds exception", e)
            }
        }
    }

    // Scroll to the newly imported messages immediately when a chat import completes
    LaunchedEffect(importProgressState.completedChatId, importProgressState.importedCount, importProgressState.isImporting) {
        if (!importProgressState.isImporting && importProgressState.importedCount > 0 &&
            (importProgressState.completedChatId == null || importProgressState.completedChatId == chat.id)
        ) {
            if (isolatedMessages.isNotEmpty() && highlightedMessageId == null && pulsingJumpMessageId == null) {
                try {
                    listState.animateScrollToItem(isolatedMessages.size - 1)
                } catch (e: IndexOutOfBoundsException) {
                    Log.e("ChatDetailScreen", "Swallowed scroll bounds exception on import completion", e)
                }
            }
        }
    }

    // Automatically scroll to the bottom whenever a new turn is added at the end of the conversation
    // (especially after a wake-word trigger), during streaming responses, or when the keyboard opens,
    // without jumping to the bottom when older messages are prepended or a bookmark jump is active.
    LaunchedEffect(
        latestMessage?.id,
        latestMessage?.timestamp,
        latestMessage?.triggeredByWakeWord,
        wakeRetriggerEventId,
        streamingText,
        isImeOpen,
        isolatedMessages.size
    ) {
        if (highlightedMessageId == null && pulsingJumpMessageId == null &&
            (isolatedMessages.isNotEmpty() || streamingText != null)
        ) {
            val headerCount = if (hasMoreOlderMessages) 1 else 0
            val streamingCount = if (streamingText != null) 1 else 0
            val totalItems = headerCount + isolatedMessages.size + streamingCount
            if (totalItems > 0) {
                try {
                    val layoutTotal = listState.layoutInfo.totalItemsCount
                    val safeMaxIndex = if (layoutTotal > 0) {
                        minOf(totalItems - 1, layoutTotal - 1)
                    } else {
                        totalItems - 1
                    }
                    if (safeMaxIndex >= 0) {
                        listState.animateScrollToItem(safeMaxIndex)
                    }
                } catch (e: IndexOutOfBoundsException) {
                    Log.e("ChatDetailScreen", "Swallowed scroll bounds exception", e)
                }
            }
        }
    }

    val adventureScope = rememberCoroutineScope()
    var fallbackAdventureState by remember(chat.id) {
        mutableStateOf(com.example.game.AdventureGameState(chatId = chat.id))
    }
    val vmAdventureState = viewModel?.adventureState?.collectAsState()?.value
    val activeAdventureState = vmAdventureState ?: fallbackAdventureState
    val adventureMultiplayerCache = remember(context) {
        com.example.game.world3d.AdventureMultiplayerCache.getInstance(context)
    }
    val world3DState by adventureMultiplayerCache.worldState.collectAsState()

    val adventureDrawerState = rememberDrawerState(initialValue = DrawerValue.Closed)

    // Sync ViewModel drawer open/close state (including voice commands "open inventory", "check quests", "close drawer") with ModalNavigationDrawer
    LaunchedEffect(activeAdventureState.isDrawerOpen) {
        if (activeAdventureState.isDrawerOpen && !adventureDrawerState.isOpen) {
            adventureDrawerState.open()
        } else if (!activeAdventureState.isDrawerOpen && adventureDrawerState.isOpen) {
            adventureDrawerState.close()
        }
    }

    // Sync manual swipe open/close gestures on ModalNavigationDrawer back to ViewModel
    LaunchedEffect(adventureDrawerState.currentValue) {
        val isOpenNow = adventureDrawerState.currentValue == DrawerValue.Open
        if (viewModel != null) {
            if (isOpenNow && !activeAdventureState.isDrawerOpen) {
                viewModel.openAdventureDrawer(activeAdventureState.activeDrawerTab)
            } else if (!isOpenNow && activeAdventureState.isDrawerOpen) {
                viewModel.closeAdventureDrawer()
            }
        } else {
            fallbackAdventureState = fallbackAdventureState.copy(isDrawerOpen = isOpenNow)
        }
    }

    val leftEdgeBackExclusionPx = with(density) { 28.dp.toPx() }
    val drawerOpenSwipeThresholdPx = with(density) { 56.dp.toPx() }
    val drawerTouchSlopPx = with(density) { 10.dp.toPx() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onKeyEvent { keyEvent ->
                if (!isComposerInputFocused &&
                    com.example.ui.components.isPlainEnterKey(keyEvent) &&
                    keyEvent.nativeKeyEvent.repeatCount == 0
                ) {
                    if (keyEvent.type == KeyEventType.KeyDown) {
                        activateComposerInput()
                    }
                    true
                } else {
                    false
                }
            }
            .pointerInput(chat.id, isChatOptionsDrawerOpen, activeAdventureState.isDrawerOpen) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    // Preserve Samsung One UI's narrow left-edge system Back gesture zone and
                    // do not compete while the options drawer or Adventure drawer is already open.
                    if (isChatOptionsDrawerOpen || activeAdventureState.isDrawerOpen) return@awaitEachGesture
                    if (down.position.x <= leftEdgeBackExclusionPx) return@awaitEachGesture

                    var totalDx = 0f
                    var totalDy = 0f
                    var lockedAxis = false
                    var trackingHorizontal = false
                    var lastPos = down.position

                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id }
                            ?: event.changes.firstOrNull()
                            ?: break
                        if (!change.pressed) break

                        val delta = change.position - lastPos
                        lastPos = change.position
                        totalDx += delta.x
                        totalDy += delta.y

                        if (!lockedAxis && (abs(totalDx) > drawerTouchSlopPx || abs(totalDy) > drawerTouchSlopPx)) {
                            lockedAxis = true
                            // Only claim dominant left-to-right swipes; vertical scrolling passes untouched to LazyColumn.
                            trackingHorizontal = totalDx > 0f && abs(totalDx) > abs(totalDy) * 1.25f
                        }

                        if (trackingHorizontal) {
                            change.consume()
                            if (totalDx >= drawerOpenSwipeThresholdPx) {
                                openChatOptionsDrawer()
                                break
                            }
                        }
                    }
                }
            }
    ) {
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        ModalNavigationDrawer(
            drawerState = adventureDrawerState,
            gesturesEnabled = true,
            drawerContent = {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    com.example.ui.components.GameDrawerSheet(
                        adventureState = activeAdventureState,
                        accentColor = accentColor,
                        onSelectTab = { tab ->
                            if (viewModel != null) {
                                viewModel.selectAdventureDrawerTab(tab)
                            } else {
                                fallbackAdventureState = fallbackAdventureState.copy(activeDrawerTab = tab)
                            }
                        },
                        onToggleAdventureMode = { enabled ->
                            if (viewModel != null) {
                                viewModel.setAdventureModeEnabled(enabled)
                            } else {
                                fallbackAdventureState = fallbackAdventureState.copy(isAdventureModeEnabled = enabled)
                            }
                        },
                        onManualSave = {
                            if (viewModel != null) {
                                viewModel.saveAdventureGameManually()
                            } else {
                                fallbackAdventureState = fallbackAdventureState.copy(
                                    unsavedPlaySeconds = 0L,
                                    lastSavedAt = System.currentTimeMillis(),
                                    isSaveSentinelAlertVisible = false,
                                    statusBannerMessage = "Campaign saved locally"
                                )
                            }
                        },
                        onSelectDifficulty = { diff ->
                            if (viewModel != null) {
                                viewModel.setAdventureDifficulty(diff)
                            } else {
                                fallbackAdventureState = fallbackAdventureState.copy(
                                    settings = fallbackAdventureState.settings.copy(difficulty = diff)
                                )
                            }
                        },
                        onToggleAutoSaveOnQuest = { enabled ->
                            if (viewModel != null) {
                                viewModel.setAdventureAutoSaveOnQuest(enabled)
                            } else {
                                fallbackAdventureState = fallbackAdventureState.copy(
                                    settings = fallbackAdventureState.settings.copy(autoSaveOnQuest = enabled)
                                )
                            }
                        },
                        onToggleNotifications = { enabled ->
                            if (viewModel != null) {
                                viewModel.setAdventureNotificationsEnabled(enabled)
                            } else {
                                fallbackAdventureState = fallbackAdventureState.copy(
                                    settings = fallbackAdventureState.settings.copy(notificationsEnabled = enabled)
                                )
                            }
                        },
                        onUpdateLoreContext = { lore ->
                            if (viewModel != null) {
                                viewModel.updateAdventureLoreContext(lore)
                            } else {
                                fallbackAdventureState = fallbackAdventureState.copy(
                                    settings = fallbackAdventureState.settings.copy(loreContext = lore)
                                )
                            }
                        },
                        onAttachLoreDocument = { uri, mime ->
                            viewModel?.attachDocumentToAdventure(uri, mime)
                        },
                        onUpdateCharacterProfile = { cName, cClass ->
                            if (viewModel != null) {
                                viewModel.updateAdventureCharacterProfile(cName, cClass)
                            } else {
                                fallbackAdventureState = fallbackAdventureState.copy(
                                    characterName = cName,
                                    characterClass = cClass
                                )
                            }
                        },
                        onUpdateCharacterPortrait = { uri ->
                            if (viewModel != null) {
                                viewModel.updateAdventureCharacterPortrait(uri)
                            } else {
                                fallbackAdventureState = fallbackAdventureState.copy(
                                    characterPortraitUri = uri.toString()
                                )
                            }
                        },
                        onUseOrInspectItem = { item ->
                            if (viewModel != null) {
                                viewModel.useOrInspectAdventureItem(item)
                            } else {
                                onSendMessage("[Adventure Action] I use/inspect my ${item.name} (${item.description}).")
                                fallbackAdventureState = fallbackAdventureState.copy(isDrawerOpen = false)
                            }
                            adventureScope.launch { adventureDrawerState.close() }
                        },
                        onRollProceduralLoot = {
                            if (viewModel != null) {
                                viewModel.rollAndAddProceduralLoot()
                            } else {
                                val loot = com.example.game.AdventureEngine.generateProceduralLoot(System.currentTimeMillis())
                                fallbackAdventureState = fallbackAdventureState.copy(
                                    inventory = listOf(loot) + fallbackAdventureState.inventory
                                )
                            }
                        },
                        onToggleQuestCompleted = { questId ->
                            if (viewModel != null) {
                                viewModel.toggleAdventureQuestCompleted(questId)
                            } else {
                                fallbackAdventureState = fallbackAdventureState.copy(
                                    quests = fallbackAdventureState.quests.map {
                                        if (it.id == questId) it.copy(isCompleted = !it.isCompleted) else it
                                    }
                                )
                            }
                        },
                        onAddCustomQuest = { qTitle, qDesc, qXp ->
                            if (viewModel != null) {
                                viewModel.addCustomAdventureQuest(qTitle, qDesc, qXp)
                            } else {
                                val newQ = com.example.game.AdventureQuest(
                                    id = "quest_${System.currentTimeMillis()}",
                                    title = qTitle,
                                    description = qDesc,
                                    isCompleted = false,
                                    xpReward = qXp
                                )
                                fallbackAdventureState = fallbackAdventureState.copy(
                                    quests = listOf(newQ) + fallbackAdventureState.quests
                                )
                            }
                        },
                        onSaveGlobalPreset = {
                            viewModel?.saveAdventureGlobalPreset()
                        },
                        onLoadGlobalPreset = {
                            viewModel?.loadAdventureGlobalPreset()
                        },
                        onDismissStatusBanner = {
                            if (viewModel != null) {
                                viewModel.dismissAdventureStatusBanner()
                            } else {
                                fallbackAdventureState = fallbackAdventureState.copy(statusBannerMessage = null)
                            }
                        },
                        onCloseDrawer = {
                            if (viewModel != null) {
                                viewModel.closeAdventureDrawer()
                            } else {
                                fallbackAdventureState = fallbackAdventureState.copy(isDrawerOpen = false)
                            }
                            adventureScope.launch { adventureDrawerState.close() }
                        },
                        onSelectQuestFilter = { filter ->
                            if (viewModel != null) {
                                viewModel.setAdventureQuestFilter(filter)
                            } else {
                                fallbackAdventureState = fallbackAdventureState.copy(
                                    settings = fallbackAdventureState.settings.copy(questFilter = filter)
                                )
                            }
                        },
                        onSelectQuestSortOrder = { sortOrder ->
                            if (viewModel != null) {
                                viewModel.setAdventureQuestSortOrder(sortOrder)
                            } else {
                                fallbackAdventureState = fallbackAdventureState.copy(
                                    settings = fallbackAdventureState.settings.copy(questSortOrder = sortOrder)
                                )
                            }
                        },
                        onQuestSearchQueryChange = { query ->
                            if (viewModel != null) {
                                viewModel.setAdventureQuestSearchQuery(query)
                            } else {
                                fallbackAdventureState = fallbackAdventureState.copy(questSearchQuery = query)
                            }
                        },
                        onIncrementQuestStep = { questId ->
                            if (viewModel != null) {
                                viewModel.incrementAdventureQuestStep(questId)
                            } else {
                                fallbackAdventureState = fallbackAdventureState.copy(
                                    quests = fallbackAdventureState.quests.map { q ->
                                        if (q.id == questId && !q.isCompleted) {
                                            val next = (q.safeCurrentStep + 1).coerceAtMost(q.safeTotalSteps)
                                            q.copy(
                                                currentStep = next,
                                                isCompleted = next >= q.safeTotalSteps
                                            )
                                        } else q
                                    }
                                )
                            }
                        },
                        onShareQuestProgressImage = {
                            if (viewModel != null) {
                                viewModel.shareAdventureQuestProgressImage(context)
                            } else {
                                com.example.game.AdventureEngine.shareQuestProgressSummaryImage(
                                    context = context,
                                    state = activeAdventureState
                                )
                            }
                        },
                        onRefreshDailyChallenge = {
                            viewModel?.ensureDailyChallengeQuest()
                        },
                        onAddCustomQuestDetailed = { qTitle, qDesc, qXp, qSteps, qPriority ->
                            if (viewModel != null) {
                                viewModel.addCustomAdventureQuest(
                                    title = qTitle,
                                    description = qDesc,
                                    xpReward = qXp,
                                    totalSteps = qSteps,
                                    priority = qPriority
                                )
                            } else {
                                val newQ = com.example.game.AdventureQuest(
                                    id = "quest_${System.currentTimeMillis()}",
                                    title = qTitle,
                                    description = qDesc,
                                    isCompleted = false,
                                    xpReward = qXp,
                                    currentStep = 0,
                                    totalSteps = qSteps.coerceAtLeast(1),
                                    priority = qPriority
                                )
                                fallbackAdventureState = fallbackAdventureState.copy(
                                    quests = listOf(newQ) + fallbackAdventureState.quests
                                )
                            }
                        },
                        onToggleStealthMode = { enabled ->
                            if (viewModel != null) {
                                viewModel.setAdventureStealthMode(enabled)
                            } else {
                                fallbackAdventureState = fallbackAdventureState.copy(
                                    isStealthMode = enabled,
                                    isOnline = !enabled
                                )
                            }
                        },
                        onSpatialNarrativeAction = { spatialSummary ->
                            onSendMessage(spatialSummary)
                        },
                        onLootClaimedFrom3D = { claimedItem ->
                            if (viewModel != null) {
                                viewModel.applyInlineAdventureEvents(
                                    listOf(com.example.game.AdventureInlineEvent.LootDropped(claimedItem, System.currentTimeMillis()))
                                )
                            } else {
                                fallbackAdventureState = fallbackAdventureState.copy(
                                    inventory = listOf(claimedItem) + fallbackAdventureState.inventory
                                )
                            }
                        }
                    )
                }
            }
        ) {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                androidx.compose.foundation.layout.BoxWithConstraints(
                    modifier = Modifier.fillMaxSize()
                ) {
                val isCompactLandscape = com.example.ui.components.isCompactPhoneLandscape(maxWidth, maxHeight)
                val chatLowPowerMode by AppSettingsManager.lowPowerModeEnabled.collectAsState()
                val chatView = androidx.compose.ui.platform.LocalView.current
                val isServiceMicInitializedInChat by com.example.voice.WakeWordVoiceService.isMicrophoneInitialized.collectAsStateWithLifecycle()
                val isActivelyListeningInChat = (
                    isWakeWordListening ||
                        isVoiceRecording ||
                        isServiceMicInitializedInChat
                    ) && !isSleepMode
                val isHandsFreeRadarEnabled = isHandsFreeActive && !isSleepMode
                val requestHandsFreeRadarToggle = com.example.ui.components.rememberHandsFreeToggleAction(
                    isHandsFreeModeEnabled = isHandsFreeRadarEnabled,
                    onSetHandsFreeModeEnabled = { wantEnabled ->
                        if (wantEnabled && isSleepMode) {
                            onExitSleepMode()
                        } else if (viewModel != null) {
                            viewModel.setHandsFreeModeEnabled(wantEnabled)
                        } else if (wantEnabled != isHandsFreeActive) {
                            onToggleHandsFree()
                        }
                    }
                )

                Scaffold(
                    contentWindowInsets = WindowInsets(0, 0, 0, 0),
                    topBar = {
                        Column(modifier = Modifier.fillMaxWidth()) {
                        TopAppBar(
                navigationIcon = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(end = 6.dp)
                    ) {
                        IconButton(
                            onClick = {
                                com.example.haptics.HapticFeedbackManager.triggerUiGestureTick(
                                    context = context,
                                    constantKind = com.example.haptics.HapticConstantKind.CLOCK_TICK,
                                    triggerLabel = "Chat Back Navigation",
                                    view = chatView
                                )
                                onBack()
                            },
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("chat_back_button")
                        ) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                        }
                        com.example.ui.components.TopBarLeftNavDrawerButton(
                            testTag = "chat_top_bar_left_nav_drawer_button"
                        )
                    }
                },
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(start = 4.dp, end = 4.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(30.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(accentColor.copy(alpha = 0.2f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = getIconForName(chat.iconName),
                                contentDescription = null,
                                tint = accentColor,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f, fill = false)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = chat.title,
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                if (isPinnedChat) {
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Icon(
                                        imageVector = Icons.Default.PushPin,
                                        contentDescription = "Pinned to Top of Chat List",
                                        tint = accentColor,
                                        modifier = Modifier
                                            .size(14.dp)
                                            .testTag("chat_detail_pinned_indicator")
                                    )
                                }
                                if (chat.isDefaultWakeChat) {
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Icon(
                                        imageVector = Icons.Default.Star,
                                        contentDescription = "Default Wake Target",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(14.dp)
                                    )
                                }
                            }
                            Text(
                                text = buildString {
                                    append("Wake: \"${chat.wakeWord}\"")
                                    if (!chatCategory.isNullOrBlank()) {
                                        append(" • $chatCategory")
                                    }
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                },
                actions = {
                    val chatAdaptiveSyncResetPillEnabled by AppSettingsManager.adaptiveSyncResetPillEnabled.collectAsStateWithLifecycle()
                    com.example.ui.components.AdaptiveSyncPillRestoreChip(
                        visible = !chatAdaptiveSyncResetPillEnabled && !vmCleanMainScreenModeEnabled,
                        onClick = { AppSettingsManager.setAdaptiveSyncResetPillEnabled(context, true) },
                        testTag = "chat_restore_sync_pill_chip"
                    )

                    if (isSpeaking) {
                        IconButton(
                            onClick = onStopSpeaking,
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("stop_speaking_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Stop,
                                contentDescription = "Stop Speech",
                                tint = MaterialTheme.colorScheme.error
                            )
                        }
                    }

                    Box {
                        IconButton(
                            onClick = { showHeaderOverflowMenu = true },
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("chat_header_overflow_menu_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.MoreVert,
                                contentDescription = "More Chat Actions",
                                tint = MaterialTheme.colorScheme.onSurface
                            )
                        }

                        DropdownMenu(
                            expanded = showHeaderOverflowMenu,
                            onDismissRequest = { showHeaderOverflowMenu = false },
                            modifier = Modifier.testTag("chat_header_overflow_menu")
                        ) {
                            DropdownMenuItem(
                                text = { Text("In-App Web Browser") },
                                leadingIcon = { Icon(Icons.Default.Public, contentDescription = null) },
                                onClick = {
                                    showHeaderOverflowMenu = false
                                    com.example.util.InAppBrowserLauncher.openUrl(
                                        context = context,
                                        rawUrl = "https://www.google.com",
                                        chatTitle = chat.title
                                    )
                                },
                                modifier = Modifier.testTag("chat_overflow_in_app_browser_item")
                            )
                            DropdownMenuItem(
                                text = { Text("Browser Bookmarks") },
                                leadingIcon = { Icon(Icons.Default.Bookmark, contentDescription = null) },
                                onClick = {
                                    showHeaderOverflowMenu = false
                                    com.example.util.InAppBrowserLauncher.openUrl(
                                        context = context,
                                        rawUrl = "https://www.google.com",
                                        chatTitle = chat.title,
                                        initialBookmarksOpen = true
                                    )
                                },
                                modifier = Modifier.testTag("chat_overflow_browser_bookmarks_item")
                            )
                            DropdownMenuItem(
                                text = {
                                    Text("Category Filter (${chatCategory ?: selectedChatCategoryFilter ?: "All"})")
                                },
                                leadingIcon = { Icon(Icons.Default.Folder, contentDescription = null) },
                                onClick = {
                                    showHeaderOverflowMenu = false
                                    isChatCategoryBarCollapsed = !isChatCategoryBarCollapsed
                                },
                                modifier = Modifier.testTag("chat_header_category_filter_toggle")
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        if (isSummaryCardVisible && isSummaryCardExpanded) {
                                            "Hide Conversation Summary"
                                        } else {
                                            "Show Conversation Summary"
                                        }
                                    )
                                },
                                leadingIcon = { Icon(Icons.Default.Description, contentDescription = null) },
                                onClick = {
                                    showHeaderOverflowMenu = false
                                    if (!isSummaryCardVisible) {
                                        isSummaryCardVisible = true
                                        isSummaryCardExpanded = true
                                    } else {
                                        isSummaryCardExpanded = !isSummaryCardExpanded
                                        isSummaryCardVisible = isSummaryCardExpanded
                                    }
                                },
                                modifier = Modifier.testTag("chat_header_summary_toggle_button")
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        if (activeAdventureState.isDrawerOpen) {
                                            "Close Adventure Engine"
                                        } else {
                                            "Infinite Adventure Engine"
                                        }
                                    )
                                },
                                leadingIcon = { Icon(Icons.Default.AutoAwesome, contentDescription = null) },
                                onClick = {
                                    showHeaderOverflowMenu = false
                                    val nextOpen = !activeAdventureState.isDrawerOpen
                                    if (viewModel != null) {
                                        if (nextOpen) {
                                            viewModel.openAdventureDrawer()
                                        } else {
                                            viewModel.closeAdventureDrawer()
                                        }
                                    } else {
                                        fallbackAdventureState = fallbackAdventureState.copy(isDrawerOpen = nextOpen)
                                    }
                                    adventureScope.launch {
                                        if (nextOpen) adventureDrawerState.open() else adventureDrawerState.close()
                                    }
                                },
                                modifier = Modifier.testTag("chat_header_adventure_drawer_button")
                            )
                            DropdownMenuItem(
                                text = { Text("API Key Tier: ${activeKeyType.shortLabel}") },
                                leadingIcon = { Icon(Icons.Default.Bolt, contentDescription = null) },
                                onClick = {
                                    showHeaderOverflowMenu = false
                                    onToggleActiveKey()
                                },
                                modifier = Modifier.testTag("api_key_status_pill")
                            )
                            DropdownMenuItem(
                                text = { Text("Share Transcript (TXT)") },
                                leadingIcon = { Icon(Icons.Default.Share, contentDescription = null) },
                                onClick = {
                                    showHeaderOverflowMenu = false
                                    shareChatAsPlainTextAction()
                                },
                                modifier = Modifier.testTag("chat_header_share_txt_button")
                            )
                            DropdownMenuItem(
                                text = { Text("Import / Export Hub") },
                                leadingIcon = { Icon(Icons.Default.Download, contentDescription = null) },
                                onClick = {
                                    showHeaderOverflowMenu = false
                                    (onOpenImportExportHub ?: onOpenImportDialog).invoke()
                                },
                                modifier = Modifier.testTag("chat_overflow_import_export_hub_item")
                            )
                            DropdownMenuItem(
                                text = { Text("Clocks & Trackers Drawer") },
                                leadingIcon = { Icon(Icons.Default.AccessTime, contentDescription = null) },
                                onClick = {
                                    showHeaderOverflowMenu = false
                                    com.example.ui.components.GlobalDrawerController.openRightQuickActionDrawer()
                                },
                                modifier = Modifier.testTag("top_bar_clock_tracker_drawer_button")
                            )
                            DropdownMenuItem(
                                text = { Text("Workbench 5-Pillar Hub") },
                                leadingIcon = { Icon(Icons.Default.Workspaces, contentDescription = null) },
                                onClick = {
                                    showHeaderOverflowMenu = false
                                    com.example.ui.workbench.WorkbenchOverlayController.openHubSheet()
                                },
                                modifier = Modifier.testTag("chat_overflow_workbench_hub_item")
                            )
                            DropdownMenuItem(
                                text = {
                                    val isSyncPillVisible = AppSettingsManager.adaptiveSyncResetPillEnabled.collectAsStateWithLifecycle().value
                                    Text(
                                        if (isSyncPillVisible) {
                                            "Hide Floating Sync Reset Pill"
                                        } else {
                                            "Show Floating Sync Reset Pill"
                                        }
                                    )
                                },
                                leadingIcon = { Icon(Icons.Default.Sync, contentDescription = null) },
                                onClick = {
                                    showHeaderOverflowMenu = false
                                    val currentlyEnabled = AppSettingsManager.isAdaptiveSyncResetPillEnabled(context)
                                    AppSettingsManager.setAdaptiveSyncResetPillEnabled(context, !currentlyEnabled)
                                },
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("chat_overflow_toggle_sync_pill")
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
                                if (isImeOpen) {
                                    Surface(
                                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 8.dp, vertical = 2.dp),
                                            horizontalArrangement = Arrangement.Start,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            IconButton(
                                                onClick = openChatOptionsDrawer,
                                                modifier = Modifier
                                                    .size(48.dp)
                                                    .minimumInteractiveComponentSize()
                                                    .testTag("chat_options_drawer_toggle_button")
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Default.Tune,
                                                    contentDescription = "Open Chat Options",
                                                    tint = accentColor,
                                                    modifier = Modifier.size(20.dp)
                                                )
                                            }
                                        }
                                    }
                                } else {
                                    ChatSecondaryControlsStrip(
                                        chat = chat,
                                        accentColor = accentColor,
                                        isAutoSpeakEnabled = isAutoSpeakEnabled,
                                        isSleepMode = isSleepMode,
                                        isNexusTabVisible = isNexusTabVisible,
                                        pinnedTurnsCount = currentChatPinnedTurns.size,
                                        onOpenPinnedTurns = { showPinnedTurnsSheet = true },
                                        onOpenInAppBrowser = {
                                            com.example.util.InAppBrowserLauncher.openUrl(
                                                context = context,
                                                rawUrl = "https://www.google.com",
                                                chatTitle = chat.title
                                            )
                                        },
                                        onOpenDrawer = openChatOptionsDrawer
                                    )
                                }
                            }
                        }
                    },
        bottomBar = {
            Column(modifier = Modifier.fillMaxWidth()) {
                AnimatedVisibility(
                    visible = screenshotBanner != null,
                    enter = fadeIn() + slideInVertically { it },
                    exit = fadeOut() + slideOutVertically { it }
                ) {
                    if (screenshotBanner != null) {
                        ScreenshotHeadsUpBanner(
                            imageInfo = screenshotBanner,
                            onDismiss = onDismissScreenshotBanner,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                        )
                    }
                }

                AnimatedVisibility(
                    visible = stagedImageUri != null,
                    enter = fadeIn() + slideInVertically { it },
                    exit = fadeOut() + slideOutVertically { it }
                ) {
                    if (stagedImageUri != null) {
                        StagedImageTray(
                            stagedImageUri = stagedImageUri,
                            stagedImageInfo = stagedImageInfo,
                            onRemove = onRemoveStagedImage,
                            onDispatchToCoupler = { onDispatchScreenshotToCoupler(inputText.text) },
                            promptText = inputText.text,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                        )
                    }
                }

                if (!isImeOpen && !isCompactLandscape) {
                    // Multimodal & Vision Tool Row (spacious portrait / tablet)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 12.dp, vertical = 2.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        AssistChip(
                            onClick = {
                                analyzeMediaPickerLauncher.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                )
                            },
                            label = { Text("Analyze Photo", style = MaterialTheme.typography.labelSmall) },
                            leadingIcon = { Icon(Icons.Default.CameraAlt, contentDescription = null, modifier = Modifier.size(16.dp)) },
                            colors = AssistChipDefaults.assistChipColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
                            border = null,
                            shape = CircleShape,
                            modifier = Modifier.testTag("analyze_photo_chip")
                        )
                        AssistChip(
                            onClick = {
                                analyzeMediaPickerLauncher.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)
                                )
                            },
                            label = { Text("Analyze Video", style = MaterialTheme.typography.labelSmall) },
                            leadingIcon = { Icon(Icons.Default.VideoFile, contentDescription = null, modifier = Modifier.size(16.dp)) },
                            colors = AssistChipDefaults.assistChipColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
                            border = null,
                            shape = CircleShape,
                            modifier = Modifier.testTag("analyze_video_chip")
                        )
                        AssistChip(
                            onClick = onOpenImageGeneration,
                            label = { Text("Generate", style = MaterialTheme.typography.labelSmall) },
                            leadingIcon = { Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp)) },
                            colors = AssistChipDefaults.assistChipColors(
                                containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f),
                                labelColor = MaterialTheme.colorScheme.onPrimaryContainer
                            ),
                            border = null,
                            shape = CircleShape,
                            modifier = Modifier.testTag("open_image_gen_chip")
                        )
                    }

                    com.example.ui.components.SmartChipsRow(
                        state = resolvedSmartReplyState,
                        enabled = !isGenerating && !isSending,
                        accentColor = accentColor,
                        onSelectChip = { chip ->
                            if (onSelectSmartChip != null) {
                                onSelectSmartChip(chip)
                            } else if (inputText.text.isBlank() && !isVoiceRecording) {
                                if (!isSending && !isGenerating) {
                                    isSending = true
                                    viewModel?.clearSmartRepliesForActiveTurn()
                                    onSendMessage(chip.promptText)
                                    isSending = false
                                }
                            } else {
                                val combined = "${inputText.text.trimEnd()} ${chip.promptText}".trim()
                                inputText = TextFieldValue(
                                    text = combined,
                                    selection = androidx.compose.ui.text.TextRange(combined.length)
                                )
                            }
                        },
                        onRetry = onRetrySmartChips ?: viewModel?.let { vm ->
                            { vm.retrySmartRepliesForActiveChat(chat.id, isolatedMessages) }
                        },
                        onDismiss = onDismissSmartChips ?: viewModel?.let { vm ->
                            { vm.dismissSmartReplies() }
                        }
                    )
                }

                // Collapsible S-Pen Quick Actions Dock Bar (Samsung Galaxy Note 20 5G / Stylus mode)
                com.example.ui.components.CollapsibleSPenQuickActionsDockBar(
                    enabled = activeDeviceEnvelope.activeParameters.enableSPenQuickActions ||
                        activeDeviceEnvelope.hardwareKey == com.example.profile.HardwareTargetKey.SAMSUNG_SM_N981U,
                    expanded = isSPenDockExpanded,
                    onExpandedChange = { isSPenDockExpanded = it },
                    onStylusDictate = {
                        if (viewModel != null) {
                            viewModel.onUserTappedInChatMicButton()
                        } else {
                            onToggleInChatDictation()
                        }
                    },
                    onClipToNexus = {
                        val clipCandidate = inputText.text.trim()
                            .ifBlank { latestMessage?.content?.trim().orEmpty() }
                            .ifBlank { "S-Pen Clip from ${chat.title}" }
                        com.example.util.ClipboardHelper.copyPlainText(
                            context = context,
                            label = "Gemi S-Pen Clip",
                            text = clipCandidate,
                            toastMessage = "Clipped to Nexus clipboard"
                        )
                    },
                    onStylusBargeIn = {
                        if (viewModel != null) {
                            viewModel.bargeInTtsAndRearmListening("spen_dock_barge_in")
                        } else {
                            onStopSpeaking()
                        }
                    },
                    onInsertQuickStamp = {
                        val stamp = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())
                        val prefix = if (inputText.text.isBlank()) "" else "${inputText.text.trimEnd()} "
                        val updated = "$prefix[S-Pen $stamp] "
                        inputText = TextFieldValue(
                            text = updated,
                            selection = androidx.compose.ui.text.TextRange(updated.length)
                        )
                    },
                    cleanMainScreenModeEnabled = vmCleanMainScreenModeEnabled,
                    isFloatingComposerActive = isInputFloating,
                    clearEdgeRailAndFloatingInput = true,
                    applyImePadding = false,
                    tagPrefix = "chat"
                )

                // 38.dp Compact Mini Audio / TTS Player directly above the chat composer
                CompactMiniAudioPlayerBar(
                    state = miniAudioState,
                    onTogglePlayPause = onToggleMiniAudioPlayPause,
                    onStopAndDismiss = onStopAndDismissMiniAudio,
                    accentColor = accentColor,
                    tagPrefix = "chat"
                )

                if (isInputFloating) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        color = MaterialTheme.colorScheme.surface,
                        tonalElevation = 4.dp
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            FilledTonalButton(
                                onClick = {
                                    isInputFloating = false
                                    isFloatingCollapsedToDot = false
                                },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("bottom_bar_redock_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.VerticalAlignBottom,
                                    contentDescription = "Dock Input Box",
                                    modifier = Modifier.size(15.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "Dock Input Box",
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold)
                                )
                            }
                        }
                    }
                } else if (isCompactLandscape) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .imePadding(),
                        verticalAlignment = Alignment.Bottom
                    ) {
                        ChatBottomInputBar(
                            inputText = inputText,
                            onInputChange = { updated ->
                                if (updated.text != inputText.text) {
                                    viewModel?.onComposerManualInputDuringDictation()
                                }
                                if (updated.text.length > 4000) {
                                    viewModel?.stagePastedText(updated.text)
                                    inputText = TextFieldValue("")
                                } else {
                                    inputText = updated
                                }
                            },
                            onSend = {
                                val rawTyped = inputText.text.trim().ifBlank { draftSpokenText.trim() }
                                val staged = viewModel?.stagedPastedText?.value
                                val messageToSend = if (!staged.isNullOrBlank()) {
                                    if (rawTyped.isNotBlank()) "$rawTyped\n\n```\n$staged\n```" else staged
                                } else {
                                    rawTyped
                                }
                                val hasMedia = attachedImageUri != null ||
                                    stagedAttachment != null ||
                                    (viewModel?.attachedMediaUris?.value?.isNotEmpty() == true)
                                if ((messageToSend.isNotBlank() || hasMedia || isVoiceRecording) && !isSending && !isGenerating) {
                                    isSending = true
                                    inputText = TextFieldValue("")
                                    viewModel?.clearStagedPastedText()
                                    onSendMessage(messageToSend)
                                    isSending = false
                                }
                            },
                            isGenerating = isGenerating,
                            isSending = isSending,
                            customPrompts = customPrompts,
                            showPromptsBar = showPromptsBar,
                            onTogglePromptsBar = { showPromptsBar = !showPromptsBar },
                            onSelectPrompt = { prompt ->
                                val currentText = inputText.text
                                val newText = if (currentText.isBlank()) prompt.promptText else "$currentText\n${prompt.promptText}"
                                inputText = TextFieldValue(
                                    text = newText,
                                    selection = androidx.compose.ui.text.TextRange(newText.length)
                                )
                            },
                            onOpenCreatePrompt = { showCreatePromptDialog = true },
                            onDeletePrompt = onDeleteCustomPrompt,
                            onPickImage = {
                                attachImagePickerLauncher.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)
                                )
                            },
                            onPasteClipboardImage = {
                                tryPasteImageFromClipboard(true)
                            },
                            onTakePhoto = onTakePhoto,
                            onBrowseFiles = onBrowseFiles,
                            attachedImageUri = attachedImageUri,
                            stagedAttachment = stagedAttachment,
                            onClearStagedAttachment = onClearAttachedImage,
                            onPreviewStagedPdf = stagedAttachment?.takeIf {
                                com.example.cache.ChatMemoryBufferManager.isPdfAttachment(it.fileName, it.mimeType, it.uri.toString())
                            }?.let { pdfPayload ->
                                {
                                    onOpenPdfPreview?.invoke(pdfPayload.uri.toString(), pdfPayload.fileName, pdfPayload.bytes)
                                }
                            },
                            isVoiceRecording = isVoiceRecording,
                            isInChatDictationActive = isInChatDictationActive,
                            audioRmsDb = audioRmsDb,
                            viewModel = viewModel,
                            onStartVoiceRecording = {
                                if (viewModel != null) {
                                    viewModel.onUserTappedInChatMicButton()
                                } else {
                                    onToggleInChatDictation()
                                }
                            },
                            onToggleInChatDictation = {
                                if (viewModel != null) {
                                    viewModel.onUserTappedInChatMicButton()
                                } else {
                                    onToggleInChatDictation()
                                }
                            },
                            onSendVoiceRecording = {
                                val textToInclude = inputText.text.trim().ifBlank { draftSpokenText.trim() }
                                if (!isSending) {
                                    isSending = true
                                    inputText = TextFieldValue("")
                                    onSendVoiceRecording(textToInclude)
                                    isSending = false
                                }
                            },
                            onCancelVoiceRecording = {
                                inputText = TextFieldValue("")
                                onCancelVoiceRecording()
                            },
                            networkState = networkState,
                            onRefreshNetwork = onRefreshNetwork,
                            onUndockToFloating = {
                                isInputFloating = true
                                isFloatingCollapsedToDot = false
                            },
                            onTextInputFocusChanged = { focused ->
                                isComposerInputFocused = focused
                                if (focused) {
                                    viewModel?.dismissInChatAcousticWarningBanner()
                                }
                                onTextInputFocusChanged(focused)
                            },
                            hasBufferedSpeech = isDictationScopedToComposer && draftSpokenText.isNotBlank(),
                            isWakeWordListening = isWakeWordListening,
                            isHandsFreeActive = isHandsFreeActive,
                            isSleepMode = isSleepMode,
                            accentColor = accentColor,
                            isStagingAttachment = effectiveIsStagingAttachment,
                            attachmentStagingError = effectiveAttachmentStagingError,
                            onDismissAttachmentStagingError = onDismissAttachmentStagingError,
                            inputFocusRequester = composerFocusRequester,
                            isCompactLandscape = true,
                            applyNavigationBarInsets = false,
                            modifier = Modifier.weight(1f)
                        )

                        com.example.ui.components.CompactBottomStatusDock(
                            networkState = networkState,
                            onRefreshNetwork = onRefreshNetwork,
                            isListening = isActivelyListeningInChat,
                            isHandsFreeActive = isHandsFreeActive,
                            isSleepMode = isSleepMode,
                            lowPowerMode = chatLowPowerMode,
                            audioRmsDb = audioRmsDb,
                            onStartOrToggleVoice = {
                                if (isSleepMode) {
                                    requestHandsFreeRadarToggle(true)
                                } else {
                                    requestHandsFreeRadarToggle(!isHandsFreeActive)
                                }
                            },
                            onBargeInVoice = {
                                if (viewModel != null) {
                                    viewModel.bargeInTtsAndRearmListening("chat_bottom_dock_barge_in")
                                } else {
                                    requestHandsFreeRadarToggle(true)
                                }
                            },
                            onExplicitStopVoice = {
                                if (viewModel != null) {
                                    viewModel.explicitStopHandsFreeVoice("chat_bottom_dock_explicit_stop")
                                } else {
                                    requestHandsFreeRadarToggle(false)
                                }
                            },
                            onOpenVoiceDiagnostics = onOpenVoiceDiagnostics,
                            onSyncNow = onFlushToCloud,
                            testTagPrefix = "chat",
                            fillMaxWidth = false,
                            applyNavigationBarInsets = false
                        )
                    }
                } else {
                    ChatBottomInputBar(
                        inputText = inputText,
                        onInputChange = { updated ->
                            if (updated.text != inputText.text) {
                                viewModel?.onComposerManualInputDuringDictation()
                            }
                            if (updated.text.length > 4000) {
                                viewModel?.stagePastedText(updated.text)
                                inputText = TextFieldValue("")
                            } else {
                                inputText = updated
                            }
                        },
                        onSend = {
                            val rawTyped = inputText.text.trim().ifBlank { draftSpokenText.trim() }
                            val staged = viewModel?.stagedPastedText?.value
                            val messageToSend = if (!staged.isNullOrBlank()) {
                                if (rawTyped.isNotBlank()) "$rawTyped\n\n```\n$staged\n```" else staged
                            } else {
                                rawTyped
                            }
                            val hasMedia = attachedImageUri != null ||
                                stagedAttachment != null ||
                                (viewModel?.attachedMediaUris?.value?.isNotEmpty() == true)
                            if ((messageToSend.isNotBlank() || hasMedia || isVoiceRecording) && !isSending && !isGenerating) {
                                isSending = true
                                inputText = TextFieldValue("")
                                viewModel?.clearStagedPastedText()
                                onSendMessage(messageToSend)
                                isSending = false
                            }
                        },
                        isGenerating = isGenerating,
                        isSending = isSending,
                        customPrompts = customPrompts,
                        showPromptsBar = showPromptsBar,
                        onTogglePromptsBar = { showPromptsBar = !showPromptsBar },
                        onSelectPrompt = { prompt ->
                            val currentText = inputText.text
                            val newText = if (currentText.isBlank()) prompt.promptText else "$currentText\n${prompt.promptText}"
                            inputText = TextFieldValue(
                                text = newText,
                                selection = androidx.compose.ui.text.TextRange(newText.length)
                            )
                        },
                        onOpenCreatePrompt = { showCreatePromptDialog = true },
                        onDeletePrompt = onDeleteCustomPrompt,
                        onPickImage = {
                            attachImagePickerLauncher.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)
                            )
                        },
                        onPasteClipboardImage = {
                            tryPasteImageFromClipboard(true)
                        },
                        onTakePhoto = onTakePhoto,
                        onBrowseFiles = onBrowseFiles,
                        attachedImageUri = attachedImageUri,
                        stagedAttachment = stagedAttachment,
                        onClearStagedAttachment = onClearAttachedImage,
                        onPreviewStagedPdf = stagedAttachment?.takeIf {
                            com.example.cache.ChatMemoryBufferManager.isPdfAttachment(it.fileName, it.mimeType, it.uri.toString())
                        }?.let { pdfPayload ->
                            {
                                onOpenPdfPreview?.invoke(pdfPayload.uri.toString(), pdfPayload.fileName, pdfPayload.bytes)
                            }
                        },
                        isVoiceRecording = isVoiceRecording,
                        isInChatDictationActive = isInChatDictationActive,
                        audioRmsDb = audioRmsDb,
                        viewModel = viewModel,
                        onStartVoiceRecording = {
                            if (viewModel != null) {
                                viewModel.onUserTappedInChatMicButton()
                            } else {
                                onToggleInChatDictation()
                            }
                        },
                        onToggleInChatDictation = {
                            if (viewModel != null) {
                                viewModel.onUserTappedInChatMicButton()
                            } else {
                                onToggleInChatDictation()
                            }
                        },
                        onSendVoiceRecording = {
                            val textToInclude = inputText.text.trim().ifBlank { draftSpokenText.trim() }
                            if (!isSending) {
                                isSending = true
                                inputText = TextFieldValue("")
                                onSendVoiceRecording(textToInclude)
                                isSending = false
                            }
                        },
                        onCancelVoiceRecording = {
                            inputText = TextFieldValue("")
                            onCancelVoiceRecording()
                        },
                        networkState = networkState,
                        onRefreshNetwork = onRefreshNetwork,
                        onUndockToFloating = {
                            isInputFloating = true
                            isFloatingCollapsedToDot = false
                        },
                        onTextInputFocusChanged = { focused ->
                            isComposerInputFocused = focused
                            if (focused) {
                                viewModel?.dismissInChatAcousticWarningBanner()
                            }
                            onTextInputFocusChanged(focused)
                        },
                        hasBufferedSpeech = isDictationScopedToComposer && draftSpokenText.isNotBlank(),
                        isWakeWordListening = isWakeWordListening,
                        isHandsFreeActive = isHandsFreeActive,
                        isSleepMode = isSleepMode,
                        accentColor = accentColor,
                        isStagingAttachment = effectiveIsStagingAttachment,
                        attachmentStagingError = effectiveAttachmentStagingError,
                        onDismissAttachmentStagingError = onDismissAttachmentStagingError,
                        inputFocusRequester = composerFocusRequester,
                        isCompactLandscape = false,
                        applyNavigationBarInsets = false
                    )
                }

                if (!isCompactLandscape || isInputFloating) {
                    com.example.ui.components.CompactBottomStatusDock(
                        networkState = networkState,
                        onRefreshNetwork = onRefreshNetwork,
                        isListening = isActivelyListeningInChat,
                        isHandsFreeActive = isHandsFreeActive,
                        isSleepMode = isSleepMode,
                        lowPowerMode = chatLowPowerMode,
                        audioRmsDb = audioRmsDb,
                        onStartOrToggleVoice = {
                            if (isSleepMode) {
                                requestHandsFreeRadarToggle(true)
                            } else {
                                requestHandsFreeRadarToggle(!isHandsFreeActive)
                            }
                        },
                        onBargeInVoice = {
                            if (viewModel != null) {
                                viewModel.bargeInTtsAndRearmListening("chat_bottom_dock_barge_in")
                            } else {
                                requestHandsFreeRadarToggle(true)
                            }
                        },
                        onExplicitStopVoice = {
                            if (viewModel != null) {
                                viewModel.explicitStopHandsFreeVoice("chat_bottom_dock_explicit_stop")
                            } else {
                                requestHandsFreeRadarToggle(false)
                            }
                        },
                        onOpenVoiceDiagnostics = onOpenVoiceDiagnostics,
                        onSyncNow = onFlushToCloud,
                        testTagPrefix = "chat",
                        applyNavigationBarInsets = true
                    )
                }
            }
        },
        floatingActionButton = {
            if (!isInputFloating && !isCompactLandscape) {
                val isContinuousNeuralMode = isInChatDictationActive &&
                    activeVoiceEngineMode == com.example.voice.VoiceEngineMode.GEMINI_ORION
                com.example.ui.components.ChatVsNeuralVoiceDictationFab(
                    isContinuousNeuralDictationActive = isContinuousNeuralMode,
                    onToggleMode = {
                        if (onToggleNeuralVoiceDictationMode != null) {
                            onToggleNeuralVoiceDictationMode()
                        } else if (viewModel != null) {
                            viewModel.toggleStandardChatVsNeuralVoiceDictationMode()
                        } else {
                            onToggleInChatDictation()
                        }
                    },
                    compactMode = isImeOpen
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
            // Custom / Curated Zero-Leak Procedural Background Layer for Chat Interface
            if (chat.backgroundStyle.startsWith("custom:", ignoreCase = true)) {
                ChatCustomizableBackgroundLayer(
                    backgroundStyle = chat.backgroundStyle,
                    scrimOpacity = themeCustomization.clampedScrimOpacity,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                val effectivePreset = if (
                    chat.backgroundStyle.isNotBlank() &&
                    !chat.backgroundStyle.equals("DEFAULT", ignoreCase = true)
                ) {
                    ChatWallpaperPreset.fromId(chat.backgroundStyle)
                } else {
                    themeCustomization.wallpaperPreset
                }
                ProceduralChatWallpaper(
                    preset = effectivePreset,
                    palette = chatThemeColors.palette,
                    scrimOpacity = themeCustomization.clampedScrimOpacity,
                    modifier = Modifier.fillMaxSize()
                )
            }

            Column(
                modifier = Modifier.fillMaxSize()
            ) {
            if (!isCompactLandscape) {
                com.example.ui.components.CompactAutoHideChatProfileBar(
                    chats = allChats.ifEmpty { listOf(chat) },
                    tagPrefix = "chat",
                    activeChatIdOverride = chat.id,
                    isScrolling = listState.isScrollInProgress,
                    isTyping = (isComposerInputFocused && inputText.text.isNotEmpty()) || isInChatDictationActive || isVoiceRecording,
                    onSelectProfile = { selectedProfile ->
                        if (selectedProfile.id != chat.id) {
                            onSelectChatFromCategoryBar(selectedProfile.id)
                        }
                    }
                )

                com.example.ui.components.TurnBufferGaugeAndFlushBar(
                    metrics = bufferMetrics,
                    onFlushRamBuffer = onFlushRamBuffer,
                    tagPrefix = "chat",
                    onOpenBufferDialog = onOpenBufferBridgeDialog,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                )
            }

            // Ultra-slim 38dp horizontal Radar status strip docked neatly across the top of the chat viewport
            com.example.ui.components.DeskStandAmbientRadarDock(
                visible = !vmCleanMainScreenModeEnabled && (
                    localConfigForErgonomics.screenWidthDp >= 600 ||
                        activeDeviceEnvelope.activeParameters.enableLandscapeTwoPane ||
                        activeDeviceEnvelope.hardwareKey == com.example.profile.HardwareTargetKey.LENOVO_TB336FU
                    ),
                isHandsFreeRadarActive = isHandsFreeActive && !isSleepMode,
                isEngineListening = isActivelyListeningInChat || isWakeWordListening,
                audioRmsDb = audioRmsDb,
                activeAcousticSlot = activeDeviceEnvelope.activeAcousticSlot,
                activeWakePhrase = chat.wakeWord,
                onToggleRadar = {
                    if (isSleepMode) {
                        requestHandsFreeRadarToggle(true)
                    } else {
                        requestHandsFreeRadarToggle(!isHandsFreeActive)
                    }
                },
                onInstantBargeIn = {
                    if (viewModel != null) {
                        viewModel.bargeInTtsAndRearmListening("desk_stand_dock_instant_barge_in")
                    } else {
                        onStopSpeaking()
                        requestHandsFreeRadarToggle(true)
                    }
                }
            )

            ChatImportProgressBanner(
                progressState = importProgressState,
                onCancelImport = onCancelImport,
                onOpenImportedChat = onSelectChatFromCategoryBar
            )

            AnimatedVisibility(visible = world3DState.isSplitPaneVisible) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    com.example.game.world3d.Adventure3DViewportPanel(
                        chatId = chat.id.coerceAtLeast(1L),
                        loreContext = activeAdventureState.settings.loreContext,
                        accentColor = accentColor,
                        isCompactSplitPane = true,
                        onLootClaimedToInventory = { claimedItem ->
                            if (viewModel != null) {
                                viewModel.applyInlineAdventureEvents(
                                    listOf(com.example.game.AdventureInlineEvent.LootDropped(claimedItem, System.currentTimeMillis()))
                                )
                            } else {
                                fallbackAdventureState = fallbackAdventureState.copy(
                                    inventory = listOf(claimedItem) + fallbackAdventureState.inventory
                                )
                            }
                        },
                        onSpatialNarrativeAction = { spatialSummary ->
                            onSendMessage(spatialSummary)
                        }
                    )
                }
            }

            AnimatedVisibility(visible = showWebHistoryBar) {
                Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                    WebSearchAndHistoryBar(
                        historyEntries = webLinkHistory,
                        onSubmitSearchOrUrl = onSubmitWebSearchOrUrl,
                        onOpenHistoryEntry = onOpenWebHistoryEntry,
                        onDeleteHistoryEntry = onDeleteWebHistoryEntry,
                        onClearAllHistory = onClearAllWebHistory,
                        voiceCommandEntries = voiceCommandHistory,
                        onUseVoiceCommandTranscript = { voiceEntry ->
                            inputText = TextFieldValue(
                                text = voiceEntry.recognizedTranscript,
                                selection = androidx.compose.ui.text.TextRange(voiceEntry.recognizedTranscript.length)
                            )
                        },
                        onDeleteVoiceCommandEntry = onDeleteVoiceCommandEntry,
                        onClearAllVoiceCommands = onClearAllVoiceCommands,
                        onClearCorruptedHistory = onClearCorruptedHistory,
                        isHistoryExpandedExternal = showWebHistoryBar,
                        onSetHistoryExpandedExternal = { showWebHistoryBar = it },
                        onTextInputFocusChanged = onTextInputFocusChanged
                    )
                }
            }

            SleepModeVisualBanner(
                isSleepMode = isSleepMode,
                sleepReason = sleepModeReason,
                onWakeUpTap = onExitSleepMode
            )

            if (!isImeOpen) {
                com.example.ui.components.InChatAcousticWarningBanner(
                    bannerState = inChatAcousticBanner,
                    onUndoAutoSwap = {
                        com.example.profile.AcousticProfileVaultManager.undoLastAutoSwap(localCtxForAcousticBanner)
                    },
                    onOpenCalibration = {
                        viewModel?.dismissInChatAcousticWarningBanner()
                            ?: com.example.profile.AcousticProfileVaultManager.dismissInChatBanner()
                        viewModel?.navigateToScreen(com.example.Screen.WakeWordCalibration)
                    },
                    onDismiss = {
                        viewModel?.dismissInChatAcousticWarningBanner()
                            ?: com.example.profile.AcousticProfileVaultManager.dismissInChatBanner()
                    }
                )
            }

            // Collapsible Top Summary & Wake Telemetry Drawer (collapsed by default behind chat_header_summary_toggle_button)
            val resolvedWakeSummary = remember(wakeConversationSummary, triggerBanner, isSummaryCardVisible, chat, isolatedMessages) {
                wakeConversationSummary ?: if (triggerBanner != null || isSummaryCardVisible) {
                    com.example.voice.WakeWordRoutingEngine.buildInstantWakeConversationSummary(
                        chat = chat,
                        messages = isolatedMessages,
                        matchedWakeWord = triggerBanner?.matchedWord ?: chat.wakeWord
                    )
                } else {
                    null
                }
            }
            AnimatedVisibility(
                visible = !isImeOpen && isSummaryCardVisible && isSummaryCardExpanded,
                enter = fadeIn() + slideInVertically { -it / 2 },
                exit = fadeOut() + slideOutVertically { -it / 2 }
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    tonalElevation = 4.dp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("chat_top_summary_drawer")
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 6.dp)
                    ) {
                        val isBannerServiceMicInitialized by com.example.voice.WakeWordVoiceService.isMicrophoneInitialized.collectAsStateWithLifecycle()
                        val showWakeWaveformBanner = (
                            isWakeWordListening ||
                                isVoiceRecording ||
                                isBannerServiceMicInitialized
                            ) && !isSleepMode
                        WakeWordListeningStatusBanner(
                            isListening = showWakeWaveformBanner,
                            audioRmsDb = audioRmsDb,
                            activeWakePhrase = chat.wakeWord.ifBlank { "Hey Gemini" },
                            lastHeardText = lastHeardText.ifBlank { draftSpokenText },
                            totalVoiceCommands = chat.totalVoiceCommands
                        )

                        if (triggerBanner != null) {
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 4.dp),
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.primaryContainer
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(
                                        modifier = Modifier.weight(1f),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Mic,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = "Opened by wake word: \"${triggerBanner.matchedWord}\"",
                                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                                            color = MaterialTheme.colorScheme.onPrimaryContainer
                                        )
                                    }
                                    IconButton(
                                        onClick = onDismissTriggerBanner,
                                        modifier = Modifier
                                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                            .minimumInteractiveComponentSize()
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Close,
                                            contentDescription = "Dismiss",
                                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                            }
                        }

                        if (resolvedWakeSummary != null) {
                            com.example.ui.components.CollapsibleWakeWordSummaryCard(
                                summary = resolvedWakeSummary,
                                isFavorite = isFavoriteChat,
                                externalExpanded = isSummaryCardExpanded,
                                onExpandedChange = { isSummaryCardExpanded = it },
                                onToggleFavorite = onToggleFavoriteChat,
                                onGenerateAiSummary = onGenerateWakeAiSummary,
                                onOpenQuickSwitchDialog = onOpenWakeFavoritesPicker,
                                onDismiss = {
                                    isSummaryCardVisible = false
                                    isSummaryCardExpanded = false
                                    onDismissWakeSummary()
                                    onDismissTriggerBanner()
                                }
                            )
                        }
                    }
                }
            }



            // Pinned Contextual Reminders Bar inside each Chat
            if (!isImeOpen && chatReminders.isNotEmpty()) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.85f),
                    border = androidx.compose.foundation.BorderStroke(
                        width = 1.dp,
                        color = MaterialTheme.colorScheme.tertiary.copy(alpha = 0.45f)
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                        .testTag("chat_pinned_reminders_bar")
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "📌 Pinned Chat Reminders (${chatReminders.size})",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.onTertiaryContainer
                            )
                            Text(
                                text = "Tap ✓ to complete",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onTertiaryContainer.copy(alpha = 0.8f)
                            )
                        }
                        chatReminders.forEach { reminder ->
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.82f),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("chat_reminder_item_${reminder.id}")
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = reminder.taskText,
                                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                        Text(
                                            text = "Due: ${reminder.formattedDueLabel} (${SimpleDateFormat("MMM d, h:mm a", Locale.US).format(Date(reminder.triggerAtEpochMs))})",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        IconButton(
                                            onClick = { onCompleteReminder(reminder.id) },
                                            modifier = Modifier
                                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                                .minimumInteractiveComponentSize()
                                                .testTag("complete_reminder_${reminder.id}")
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Check,
                                                contentDescription = "Complete reminder ${reminder.taskText}",
                                                tint = Color(0xFF10B981),
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                        IconButton(
                                            onClick = { onDeleteReminder(reminder.id) },
                                            modifier = Modifier
                                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                                .minimumInteractiveComponentSize()
                                                .testTag("delete_reminder_${reminder.id}")
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Delete,
                                                contentDescription = "Delete reminder ${reminder.taskText}",
                                                tint = MaterialTheme.colorScheme.error,
                                                modifier = Modifier.size(17.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Automatic Reminder Phrase Detection Confirmation Chip / Banner
            if (!isImeOpen && pendingReminderCandidate != null) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    border = androidx.compose.foundation.BorderStroke(
                        width = 1.5.dp,
                        color = MaterialTheme.colorScheme.primary
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                        .testTag("chat_reminder_candidate_banner")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "⏰ Reminder Detected in Chat",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = "\"${pendingReminderCandidate.taskText}\" • ${pendingReminderCandidate.formattedDueLabel}",
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        FilledTonalButton(
                            onClick = { onConfirmReminderCandidate(pendingReminderCandidate) },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("confirm_chat_reminder_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Check,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = "Set Reminder",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold)
                            )
                        }
                        IconButton(
                            onClick = onDismissReminderCandidate,
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("dismiss_chat_reminder_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Dismiss reminder suggestion",
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }

            // Pinned Custom Chat Greeting Banner
            if (!isImeOpen && chat.greetingMessage.isNotBlank()) {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp)
                        .testTag("chat_greeting_banner"),
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = accentColor.copy(alpha = 0.12f)
                    ),
                    border = androidx.compose.foundation.BorderStroke(
                        width = 1.dp,
                        color = accentColor.copy(alpha = 0.35f)
                    )
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(accentColor.copy(alpha = 0.2f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = getIconForName(chat.iconName),
                                contentDescription = null,
                                tint = accentColor,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "${chat.title} Greeting",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = accentColor
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = chat.greetingMessage,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.testTag("chat_greeting_text")
                            )
                        }
                        IconButton(
                            onClick = { onSpeakText(chat.greetingMessage) },
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("speak_chat_greeting_button")
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                                contentDescription = "Read greeting aloud",
                                tint = accentColor,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        IconButton(
                            onClick = onEditChat,
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("edit_chat_greeting_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Edit,
                                contentDescription = "Edit custom greeting",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }

            if (showCreatePromptDialog) {
                CreatePromptDialog(
                    onDismiss = { showCreatePromptDialog = false },
                    onSave = { pTitle, pText ->
                        onAddCustomPrompt(pTitle, pText)
                        showCreatePromptDialog = false
                        Toast.makeText(context, "Added shortcut \"$pTitle\"", Toast.LENGTH_SHORT).show()
                    }
                )
            }

            if (showThemeCustomizationDialog) {
                ThemePickerBottomSheet(
                    visible = true,
                    initialState = themeCustomization.copy(
                        paletteId = if (chat.colorPaletteId.isNotBlank() && !chat.colorPaletteId.equals("DEFAULT", ignoreCase = true)) {
                            GemiThemePalette.fromId(chat.colorPaletteId).id
                        } else {
                            themeCustomization.paletteId
                        },
                        backgroundId = if (
                            chat.backgroundStyle.isNotBlank() &&
                            !chat.backgroundStyle.equals("DEFAULT", ignoreCase = true) &&
                            !chat.backgroundStyle.startsWith("custom:", ignoreCase = true)
                        ) {
                            ChatWallpaperPreset.fromId(chat.backgroundStyle).id
                        } else {
                            themeCustomization.backgroundId
                        }
                    ),
                    onApply = { nextState ->
                        ThemePreferenceRepository.saveThemeCustomizationAsync(context, nextState)
                        onUpdateChatAppearance(
                            nextState.paletteId,
                            nextState.backgroundId,
                            nextState.palette.primaryHex
                        )
                    },
                    onDismiss = { showThemeCustomizationDialog = false }
                )
            }

            // 20-Minute Save Sentinel In-App Quick Save Snackbar Banner
            AnimatedVisibility(
                visible = !isImeOpen && activeAdventureState.isSaveSentinelAlertVisible,
                enter = fadeIn() + slideInVertically { -it / 2 },
                exit = fadeOut() + slideOutVertically { -it / 2 }
            ) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = Color(0xFF1E293B),
                    border = androidx.compose.foundation.BorderStroke(1.5.dp, Color(0xFFF59E0B)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp)
                        .testTag("adventure_save_sentinel_snackbar")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Save Sentinel: 20+ Mins Unsaved Campaign",
                                style = MaterialTheme.typography.labelLarge.copy(
                                    fontWeight = FontWeight.ExtraBold,
                                    color = Color(0xFFFBBF24)
                                )
                            )
                            Text(
                                text = "Save your Level ${activeAdventureState.level} progress now or say \"save game\".",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xFFE2E8F0)
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        FilledTonalButton(
                            onClick = {
                                if (viewModel != null) {
                                    viewModel.saveAdventureGameManually()
                                } else {
                                    fallbackAdventureState = fallbackAdventureState.copy(
                                        unsavedPlaySeconds = 0L,
                                        lastSavedAt = System.currentTimeMillis(),
                                        isSaveSentinelAlertVisible = false
                                    )
                                }
                            },
                            modifier = Modifier.testTag("adventure_snackbar_quick_save_button")
                        ) {
                            Text("Quick Save", fontWeight = FontWeight.Bold)
                        }
                        IconButton(
                            onClick = {
                                if (viewModel != null) {
                                    viewModel.dismissAdventureSaveSentinelAlert()
                                } else {
                                    fallbackAdventureState = fallbackAdventureState.copy(isSaveSentinelAlertVisible = false)
                                }
                            },
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Dismiss Save Sentinel",
                                tint = Color(0xFF94A3B8),
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }

            // Live Neural TTS Sentiment & Haptic Intensity Banner
            if (!isImeOpen) {
                com.example.ui.components.ChatLiveTtsSentimentBanner()
            }

            // Message List (Minimalist High-Density Full-Width Text Stream for 412dp Galaxy Note 20 5G & Lenovo IdeaTab Gen 2)
            com.example.ui.components.ChatResponseDazzlerViewportBox(
                chatId = chat.id,
                isGenerating = isGenerating,
                streamingText = streamingText,
                latestAssistantMessageId = latestAssistantMessageId,
                isLoadingOlder = isLoadingOlder,
                enabled = isChatResponseDazzlerEnabled && !isSleepMode,
                intensity = chatResponseDazzlerIntensity,
                hapticEnabled = isChatResponseDazzlerHapticEnabled,
                isQuietMode = isQuietModeEnabled,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .testTag("chat_message_window_dazzler_box")
            ) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("chat_messages_lazy_column"),
                contentPadding = PaddingValues(
                    start = 8.dp,
                    end = 8.dp,
                    top = 4.dp,
                    bottom = if (isInputFloating) 96.dp else 28.dp
                ),
                verticalArrangement = Arrangement.spacedBy(0.dp)
            ) {
                if (isCompactLandscape) {
                    item(key = "chat_compact_landscape_scrollable_header") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 4.dp)
                        ) {
                            ChatSecondaryControlsStrip(
                                chat = chat,
                                accentColor = accentColor,
                                isAutoSpeakEnabled = isAutoSpeakEnabled,
                                isSleepMode = isSleepMode,
                                isNexusTabVisible = isNexusTabVisible,
                                pinnedTurnsCount = currentChatPinnedTurns.size,
                                onOpenPinnedTurns = { showPinnedTurnsSheet = true },
                                onOpenInAppBrowser = {
                                    com.example.util.InAppBrowserLauncher.openUrl(
                                        context = context,
                                        rawUrl = "https://www.google.com",
                                        chatTitle = chat.title
                                    )
                                },
                                onOpenDrawer = openChatOptionsDrawer
                            )
                            com.example.ui.components.CompactAutoHideChatProfileBar(
                                chats = allChats.ifEmpty { listOf(chat) },
                                tagPrefix = "chat",
                                activeChatIdOverride = chat.id,
                                isScrolling = listState.isScrollInProgress,
                                isTyping = (isComposerInputFocused && inputText.text.isNotEmpty()) || isInChatDictationActive || isVoiceRecording,
                                onSelectProfile = { selectedProfile ->
                                    if (selectedProfile.id != chat.id) {
                                        onSelectChatFromCategoryBar(selectedProfile.id)
                                    }
                                }
                            )
                            com.example.ui.components.TurnBufferGaugeAndFlushBar(
                                metrics = bufferMetrics,
                                onFlushRamBuffer = onFlushRamBuffer,
                                tagPrefix = "chat",
                                onOpenBufferDialog = onOpenBufferBridgeDialog,
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
                if (hasMoreOlderMessages) {
                    item(key = "load_older_messages_header") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.Center
                        ) {
                            OutlinedButton(
                                onClick = onLoadOlderMessages,
                                enabled = !isLoadingOlder,
                                modifier = Modifier.testTag("load_older_messages_button")
                            ) {
                                if (isLoadingOlder) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("Paging from Disk Cache...")
                                } else {
                                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("Load Older History from Disk Cache")
                                }
                            }
                        }
                    }
                }

                items(
                    items = isolatedMessages,
                    key = { message -> message.id }
                ) { message ->
                    val effectiveMessageCategory = messageCategoryMap[message.id] ?: chatCategory
                    val matchedPinnedTurn = currentChatPinnedTurns.firstOrNull { it.id == message.id }
                    ChatMessageBubble(
                        message = message,
                        messageCategory = effectiveMessageCategory,
                        isJumpHighlighted = pulsingJumpMessageId == message.id,
                        pinnedRecord = matchedPinnedTurn,
                        onTogglePin = { targetMsg ->
                            LocalPinnedTurnsStore.togglePinMessage(context, targetMsg)
                        },
                        onSaveEditedPinNote = { pinId, note ->
                            LocalPinnedTurnsStore.updateEditedText(context, pinId, note)
                        },
                        onInsertPinnedIntoDraft = { snippet ->
                            val clean = snippet.trim()
                            if (clean.isNotEmpty()) {
                                val cur = inputText.text
                                val nextText = if (cur.isBlank()) clean else "${cur.trimEnd()}\n$clean"
                                inputText = TextFieldValue(
                                    text = nextText,
                                    selection = androidx.compose.ui.text.TextRange(nextText.length)
                                )
                                activateComposerInput()
                            }
                        },
                        onReSendPinnedTurn = { prompt ->
                            onSendMessage(prompt)
                        },
                        onUnpinTurn = { pinId ->
                            LocalPinnedTurnsStore.unpinTurn(context, pinId)
                        },
                        onSpeak = {
                            onSpeakText(message.content)
                        },
                        onOpenLink = { url, label ->
                            onOpenChatLink(url, label)
                        },
                        onOpenAdventureTab = { targetTab ->
                            if (viewModel != null) {
                                viewModel.openAdventureDrawer(targetTab)
                            } else {
                                fallbackAdventureState = fallbackAdventureState.copy(
                                    isDrawerOpen = true,
                                    activeDrawerTab = targetTab
                                )
                            }
                            adventureScope.launch { adventureDrawerState.open() }
                        },
                        currentlyPlayingMessageId = currentlyPlayingMessageId,
                        isAudioTrackPlaying = isAudioTrackPlaying,
                        playbackProgress = playbackProgress,
                        playbackSpeed = playbackSpeed,
                        currentPositionMs = currentPositionMs,
                        durationMs = durationMs,
                        isAudioMuted = isAudioMuted,
                        sleepTimerMinutes = sleepTimerMinutes,
                        convertingAudioMessageIds = convertingAudioMessageIds,
                        onReadAloud = onReadAloud,
                        onToggleAudio = onToggleAudio,
                        onSeekAudio = onSeekAudio,
                        onPlaybackSpeedChange = onPlaybackSpeedChange,
                        onToggleAudioMute = onToggleAudioMute,
                        onSkipBackward = onSkipBackward,
                        onSkipForward = onSkipForward,
                        onSetSleepTimer = onSetSleepTimer,
                        recentHistory = recentHistory,
                        onSelectHistoryTrack = onSelectHistoryTrack,
                        equalizerPalette = equalizerPalette,
                        equalizerSensitivity = equalizerSensitivity,
                        onEqualizerSettingsChange = onEqualizerSettingsChange,
                        accentColor = accentColor,
                        onOpenPdfPreview = onOpenPdfPreview
                    )
                }

                // Streaming / active generation in-progress turn indicator
                val activeStreamingDisplayText = streamingText ?: if (isGenerating) "" else null
                if (activeStreamingDisplayText != null) {
                    item(key = "streaming_in_progress_bubble") {
                        GeminiStreamingBubble(
                            text = activeStreamingDisplayText,
                            accentColor = accentColor,
                            onOpenLink = onOpenChatLink,
                            showWatchdogCancelPrompt = effectiveTurnWatchdogPromptVisible,
                            onCancelTurn = onCancelActiveTurn
                        )
                    }
                }

                // Error message banner
                if (errorMessage != null) {
                    item {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Generation Error",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.onErrorContainer
                                    )
                                    Text(
                                        text = errorMessage,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onErrorContainer
                                    )
                                }
                                FilledTonalButton(
                                    onClick = {
                                        viewModel?.reloadLastResponse(chat.id)
                                    },
                                    modifier = Modifier
                                        .padding(start = 8.dp)
                                        .testTag("chat_error_retry_button")
                                ) {
                                    Text("Retry")
                                }
                            }
                        }
                    }
                }
            }
            }
            }

            if (isInputFloating) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                        .imePadding()
                        .onSizeChanged { sz ->
                            floatingContainerWidthPx = sz.width
                            floatingContainerHeightPx = sz.height
                        }
                ) {
                    FloatingMovableChatInput(
                        inputText = inputText,
                        onInputChange = { updated ->
                            if (updated.text != inputText.text) {
                                viewModel?.onComposerManualInputDuringDictation()
                            }
                            if (updated.text.length > 4000) {
                                viewModel?.stagePastedText(updated.text)
                                inputText = TextFieldValue("")
                            } else {
                                inputText = updated
                            }
                        },
                        onSend = {
                            val rawTyped = inputText.text.trim().ifBlank { draftSpokenText.trim() }
                            val staged = viewModel?.stagedPastedText?.value
                            val messageToSend = if (!staged.isNullOrBlank()) {
                                if (rawTyped.isNotBlank()) "$rawTyped\n\n```\n$staged\n```" else staged
                            } else {
                                rawTyped
                            }
                            val hasMedia = attachedImageUri != null ||
                                stagedAttachment != null ||
                                (viewModel?.attachedMediaUris?.value?.isNotEmpty() == true)
                            if ((messageToSend.isNotBlank() || hasMedia || isVoiceRecording) && !isSending && !isGenerating) {
                                isSending = true
                                inputText = TextFieldValue("")
                                viewModel?.clearStagedPastedText()
                                onSendMessage(messageToSend)
                                isSending = false
                            }
                        },
                        onStopDictationFromSilencePrompt = {
                            val preserved = viewModel?.stopDictationFromSilencePrompt().orEmpty()
                            if (preserved.isNotBlank() && inputText.text.isBlank()) {
                                inputText = TextFieldValue(
                                    text = preserved,
                                    selection = androidx.compose.ui.text.TextRange(preserved.length)
                                )
                            }
                        },
                        onSendFromSilencePrompt = {
                            val messageToSend = inputText.text.trim().ifBlank { draftSpokenText.trim() }
                            if (viewModel != null) {
                                inputText = TextFieldValue("")
                                viewModel.sendDictationFromSilencePrompt(messageToSend)
                            } else if (messageToSend.isNotBlank() && !isSending) {
                                isSending = true
                                inputText = TextFieldValue("")
                                onSendMessage(messageToSend)
                                isSending = false
                            }
                        },
                        isGenerating = isGenerating,
                        isSending = isSending,
                        isStagingAttachment = effectiveIsStagingAttachment,
                        attachmentStagingError = effectiveAttachmentStagingError,
                        onDismissAttachmentStagingError = onDismissAttachmentStagingError,
                        isCollapsedToDot = isFloatingCollapsedToDot,
                        onToggleCollapseToDot = { isFloatingCollapsedToDot = !isFloatingCollapsedToDot },
                        onDockToBottomBar = {
                            isInputFloating = false
                            isFloatingCollapsedToDot = false
                        },
                        normalizedAnchorX = floatingAnchorX,
                        normalizedAnchorY = floatingAnchorY,
                        containerWidthPx = floatingContainerWidthPx,
                        containerHeightPx = floatingContainerHeightPx,
                        onAnchorChange = { nextX, nextY ->
                            floatingAnchorX = nextX.coerceIn(0f, 1f)
                            floatingAnchorY = nextY.coerceIn(0f, 1f)
                        },
                        accentColor = accentColor,
                        networkState = networkState,
                        onRefreshNetwork = onRefreshNetwork,
                        stagedAttachment = stagedAttachment,
                        onTakePhoto = onTakePhoto,
                        onBrowseFiles = onBrowseFiles,
                        isInChatDictationActive = isInChatDictationActive,
                        viewModel = viewModel,
                        onStartVoiceRecording = {
                            if (viewModel != null) {
                                viewModel.onUserTappedInChatMicButton()
                            } else {
                                onToggleInChatDictation()
                            }
                        },
                        onToggleInChatDictation = {
                            if (viewModel != null) {
                                viewModel.onUserTappedInChatMicButton()
                            } else {
                                onToggleInChatDictation()
                            }
                        },
                        onTextInputFocusChanged = { focused ->
                            isComposerInputFocused = focused
                            if (focused) {
                                viewModel?.dismissInChatAcousticWarningBanner()
                            }
                            onTextInputFocusChanged(focused)
                        },
                        isWakeWordListening = isWakeWordListening || isHandsFreeActive,
                        isSleepMode = isSleepMode,
                        inputFocusRequester = composerFocusRequester
                    )
                }
            }

            if (world3DState.isFloatingHudVisible) {
                com.example.game.world3d.FloatingAdventureCameraController(
                    worldState = world3DState,
                    accentColor = accentColor,
                    onSelectCameraMode = { adventureMultiplayerCache.updateCameraMode(it) },
                    onSelectFpsCap = { adventureMultiplayerCache.updateFpsCap(it) },
                    onToggleAutoSpline = { adventureMultiplayerCache.setAutoNavigateSplines(it) },
                    onToggleSplitPane = { adventureMultiplayerCache.setSplitPaneVisible(it) },
                    onDismiss = { adventureMultiplayerCache.setFloatingHudVisible(false) }
                )
            }
        }
    }

                // Persistent Right-Edge Collapsible + Vertically Draggable Category Filter Chip Bar inside Chat Interface
                // Placed in full-screen BoxWithConstraints so it shares exact safe bounds & collision resolution with NexusWorkspaceOverlay
                com.example.ui.components.CollapsibleSideCategoryFilterBar(
                    selectedCategory = selectedChatCategoryFilter,
                    onSelectCategory = { selectedChatCategoryFilter = it },
                    isCollapsed = isChatCategoryBarCollapsed,
                    onToggleCollapsed = { isChatCategoryBarCollapsed = !isChatCategoryBarCollapsed },
                    chats = allChats,
                    chatCategoryMap = chatCategoryMap,
                    currentChatId = chat.id,
                    currentChatCategory = chatCategory,
                    isInChatInterface = true,
                    onNavigateToChat = { targetId: Long ->
                        isChatCategoryBarCollapsed = true
                        onSelectChatFromCategoryBar(targetId)
                    },
                    onReassignCurrentChatCategory = { newCategory: String ->
                        selectedChatCategoryFilter = newCategory
                        onReassignChatCategory(newCategory)
                    },
                    testTagPrefix = "chat",
                    renderCollapsedEdgePill = renderCategoryCollapsedEdgePill,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(end = 2.dp)
                )
                }
            }
        }
    }

        ChatOptionsDrawerOverlay(
            isOpen = isChatOptionsDrawerOpen,
            chat = chat,
            accentColor = accentColor,
            isAutoSpeakEnabled = isAutoSpeakEnabled,
            isSleepMode = isSleepMode,
            isPinnedChat = isPinnedChat,
            isFavoriteChat = isFavoriteChat,
            isNexusTabVisible = isNexusTabVisible,
            isChatProfileTabVisible = isChatProfileTabVisible,
            isChatProfileTabPinned = isChatProfileTabPinned,
            onDismiss = closeChatOptionsDrawer,
            onToggleAutoSpeak = onToggleAutoSpeak,
            onOpenBufferBridgeDialog = onOpenBufferBridgeDialog,
            onOpenCouplerDialog = onOpenCouplerDialog,
            onToggleWebHistoryBar = { showWebHistoryBar = !showWebHistoryBar },
            onOpenImportDialog = onOpenImportDialog,
            onToggleNexusTabVisible = {
                AppSettingsManager.setNexusTabVisible(context, !isNexusTabVisible)
            },
            onToggleChatProfileTabVisible = {
                AppSettingsManager.setChatProfileTabVisible(context, !isChatProfileTabVisible)
            },
            onToggleChatProfileTabPinned = {
                AppSettingsManager.setChatProfileTabPinned(context, !isChatProfileTabPinned)
            },
            onOpenControlSheet = onOpenControlSheet,
            onEditChat = onEditChat,
            onTogglePinChat = onTogglePinChat,
            onToggleFavoriteChat = onToggleFavoriteChat,
            onShareLogsAsJson = onShareLogsAsJson,
            onShareLogsAsCsv = onShareLogsAsCsv,
            onEnterSleepMode = onEnterSleepMode,
            onExitSleepMode = onExitSleepMode,
            onOpenThemeCustomization = { showThemeCustomizationDialog = true },
            onClearHistory = onClearHistory,
            onPowerExit = onPowerExit,
            onUpdateChatTheme = onUpdateChatTheme,
            onShareChatAsText = shareChatAsPlainTextAction,
            isCloudSyncFlushing = isCloudSyncFlushing,
            onFlushToCloud = onFlushToCloud,
            onRollbackTuning = {
                com.example.profile.AcousticTuningManager.rollbackTuning(context)
            },
            pinnedTurnsCount = currentChatPinnedTurns.size,
            onOpenPinnedTurns = { showPinnedTurnsSheet = true },
            onExportChatAsZip = { onExportChatAsZip?.invoke() },
            onOpenImportExportHub = {
                if (onOpenImportExportHub != null) {
                    onOpenImportExportHub()
                } else {
                    onOpenImportDialog()
                }
            },
            onOpenLocalPdfSplitter = { onOpenLocalPdfPickerForSplit?.invoke() }
        )

        LaunchedEffect(chat.id, isolatedMessages.size) {
            LocalPinnedTurnsStore.ensureLoadedSynchronously(context)
            LocalPinnedTurnsStore.seedMissingLegacyPinsFromMessages(
                context = context,
                legacyPinnedIds = AppSettingsManager.pinnedMessageIds.value,
                messages = isolatedMessages
            )
        }

        if (showPinnedTurnsSheet) {
            val chatsByIdMap = remember(allChats, chat) {
                (allChats + chat).associateBy { it.id }
            }
            PinnedTurnsSheet(
                isOpen = showPinnedTurnsSheet,
                currentChatId = chat.id,
                chatsById = chatsByIdMap,
                allPins = allPinnedTurns,
                onDismiss = { showPinnedTurnsSheet = false },
                onSaveEditedNote = { pinId, editedText ->
                    LocalPinnedTurnsStore.updateEditedText(context, pinId, editedText)
                    Toast.makeText(context, "Pinned note saved on-device", Toast.LENGTH_SHORT).show()
                },
                onInsertIntoDraft = { snippet ->
                    val clean = snippet.trim()
                    if (clean.isNotEmpty()) {
                        val cur = inputText.text
                        val nextText = if (cur.isBlank()) clean else "${cur.trimEnd()}\n$clean"
                        inputText = TextFieldValue(
                            text = nextText,
                            selection = androidx.compose.ui.text.TextRange(nextText.length)
                        )
                        activateComposerInput()
                    }
                },
                onReSendPin = { prompt ->
                    onSendMessage(prompt)
                },
                onUnpin = { pinId ->
                    LocalPinnedTurnsStore.unpinTurn(context, pinId)
                },
                onJumpToMessage = { targetChatId, targetMsgId ->
                    if (targetChatId == chat.id) {
                        val headerOffset = if (hasMoreOlderMessages) 1 else 0
                        val idx = isolatedMessages.indexOfFirst { it.id == targetMsgId }
                        if (idx >= 0) {
                            pulsingJumpMessageId = targetMsgId
                            shareTxtScope.launch {
                                listState.animateScrollToItem(headerOffset + idx)
                            }
                        }
                    } else if (viewModel != null) {
                        viewModel.openChatAtMessage(targetChatId, targetMsgId)
                    } else {
                        onSelectChatFromCategoryBar(targetChatId)
                    }
                }
            )
        }
    }
}

@Composable
fun ChatMessageBubble(
    message: ChatMessage,
    messageCategory: String? = null,
    onCopy: () -> Unit = {},
    onSpeak: () -> Unit,
    onOpenLink: (String, String?) -> Unit = { _, _ -> },
    onOpenAdventureTab: (com.example.game.AdventureDrawerTab) -> Unit = {},
    currentlyPlayingMessageId: Long? = null,
    isAudioTrackPlaying: Boolean = false,
    playbackProgress: Float = 0f,
    playbackSpeed: Float = 1.0f,
    currentPositionMs: Long = 0L,
    durationMs: Long = 0L,
    isAudioMuted: Boolean = false,
    sleepTimerMinutes: Int? = null,
    convertingAudioMessageIds: Set<Long> = emptySet(),
    onReadAloud: (Long) -> Unit = {},
    onToggleAudio: (Long, String) -> Unit = { _, _ -> },
    onSeekAudio: (Float) -> Unit = {},
    onPlaybackSpeedChange: (Float) -> Unit = {},
    onToggleAudioMute: () -> Unit = {},
    onSkipBackward: (() -> Unit)? = null,
    onSkipForward: (() -> Unit)? = null,
    onSetSleepTimer: ((Int?) -> Unit)? = null,
    recentHistory: List<com.example.ui.components.AudioHistoryItem> = emptyList(),
    onSelectHistoryTrack: ((com.example.ui.components.AudioHistoryItem) -> Unit)? = null,
    equalizerPalette: com.example.ui.components.EqualizerPalette = com.example.ui.components.EqualizerPalette.ACCENT,
    equalizerSensitivity: Float = 1.0f,
    onEqualizerSettingsChange: ((com.example.ui.components.EqualizerPalette, Float) -> Unit)? = null,
    accentColor: Color = Color(0xFF38BDF8),
    isJumpHighlighted: Boolean = false,
    pinnedRecord: PinnedTurnRecord? = null,
    onTogglePin: ((ChatMessage) -> Unit)? = null,
    onSaveEditedPinNote: ((Long, String) -> Unit)? = null,
    onInsertPinnedIntoDraft: ((String) -> Unit)? = null,
    onReSendPinnedTurn: ((String) -> Unit)? = null,
    onUnpinTurn: ((Long) -> Unit)? = null,
    onOpenPdfPreview: ((uriString: String, fileName: String?, fallbackBytes: ByteArray?) -> Unit)? = null
) {


    val isUser = message.sender == "user"
    val resolvedPlainContent = message.content
    val parsedAdventure = remember(resolvedPlainContent) {
        com.example.game.AdventureEngine.parseInlineMarkers(resolvedPlainContent)
    }
    val extractedLinks = remember(resolvedPlainContent) {
        WebLinkHistoryManager.extractLinksFromText(resolvedPlainContent)
    }
    val timeFormatted = remember(message.timestamp) {
        val sdf = SimpleDateFormat("h:mm a", Locale.getDefault())
        sdf.format(Date(message.timestamp))
    }

    val derivedTrackTitle = remember(resolvedPlainContent) {
        val firstLine = resolvedPlainContent.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
        val clean = firstLine.replace(Regex("[#*`_]"), "").trim()
        if (clean.length > 45) {
            clean.take(45) + "…"
        } else if (clean.isNotBlank()) {
            clean
        } else {
            "Audio Message"
        }
    }
    val derivedTrackArtist = remember(message.sender) {
        if (message.sender.equals("user", ignoreCase = true)) {
            "You"
        } else {
            "Gemini Assistant"
        }
    }

    val textSizeMode by AppSettingsManager.chatTextSizeMode.collectAsState()
    val pinnedMessageIds by AppSettingsManager.pinnedMessageIds.collectAsState()
    val isMessagePinned = message.id > 0L && (pinnedRecord?.isPinned == true || message.id in pinnedMessageIds)
    val extendedColors = com.example.ui.theme.LocalGemiExtendedColors.current
    val chatThemeColors = LocalChatThemeColors.current
    val telegramLinkColor = com.example.ui.theme.resolveTelegramLinkColor(
        palette = extendedColors.palette,
        darkTheme = extendedColors.isDark
    )
    val slateAccent = chatThemeColors.userBubbleBorder
    val slateLabelColor = chatThemeColors.secondaryAccent

    if (isUser) {
        val context = LocalContext.current
        val rawTranscribedText = message.sanitizedTextContent
        val hasVisibleAttachment = message.hasVisibleNonAudioAttachment
        val isPdfAttachment = com.example.cache.ChatMemoryBufferManager.isPdfAttachment(
            fileName = message.attachmentName,
            mimeType = message.attachmentMimeType,
            uriString = message.attachmentUri
        )
        val transcribedText = if (isPdfAttachment && hasVisibleAttachment) {
            com.example.cache.ChatMemoryBufferManager.stripAutoPdfBadgePrefix(rawTranscribedText)
        } else {
            rawTranscribedText
        }
        val hasTranscribedText = transcribedText.isNotEmpty()
        if (!hasTranscribedText && !hasVisibleAttachment) {
            return
        }
        val isImageAttachment = !isPdfAttachment && message.attachmentMimeType?.startsWith("image/") == true
        var userMessageCopied by remember(message.id) { mutableStateOf(false) }
        LaunchedEffect(userMessageCopied) {
            if (userMessageCopied) {
                delay(1800)
                userMessageCopied = false
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .gemiLightBorder(
                    surfaceTarget = com.example.haptics.LightBorderSurfaceTarget.CHAT_BUBBLES,
                    cornerRadius = 8.dp
                )
                .background(
                    if (isJumpHighlighted) {
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                    } else {
                        chatThemeColors.userBubbleColor.copy(alpha = 0.34f)
                    }
                )
                .drawBehind {
                    val strokePx = if (isJumpHighlighted) 4.dp.toPx() else 2.5.dp.toPx()
                    drawRect(
                        color = if (isJumpHighlighted) accentColor else slateAccent,
                        topLeft = Offset.Zero,
                        size = Size(width = strokePx, height = size.height)
                    )
                }
                .testTag("user_message_bubble_${message.id}")
        ) {
            SelectionContainer(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 10.dp, end = 4.dp, top = 5.dp, bottom = 5.dp)
                    .testTag("user_message_selection_container_${message.id}")
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    // Compact sender + metadata + copy header row
                    DisableSelection {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .width(3.dp)
                                        .height(11.dp)
                                        .clip(RoundedCornerShape(2.dp))
                                        .background(slateAccent)
                                        .testTag("chat_stream_accent_bar_${message.id}")
                                )
                                Text(
                                    text = stringResource(R.string.chat_sender_user_label),
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontSize = textSizeMode.headerFontSizeSp.sp,
                                        fontWeight = FontWeight.Bold
                                    ),
                                    color = slateLabelColor,
                                    modifier = Modifier.testTag("chat_stream_sender_label_${message.id}")
                                )
                                if (!messageCategory.isNullOrBlank()) {
                                    Surface(
                                        shape = RoundedCornerShape(4.dp),
                                        color = slateAccent.copy(alpha = 0.16f),
                                        modifier = Modifier.testTag("message_category_badge_${message.id}")
                                    ) {
                                        Text(
                                            text = messageCategory,
                                            style = MaterialTheme.typography.labelSmall.copy(
                                                fontSize = 9.sp,
                                                fontWeight = FontWeight.SemiBold
                                            ),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                                        )
                                    }
                                }
                                if (isMessagePinned) {
                                    Surface(
                                        shape = RoundedCornerShape(4.dp),
                                        color = MaterialTheme.colorScheme.primaryContainer,
                                        modifier = Modifier.testTag("pinned_message_badge_${message.id}")
                                    ) {
                                        Text(
                                            text = stringResource(R.string.message_pinned_label),
                                            style = MaterialTheme.typography.labelSmall.copy(
                                                fontSize = 9.sp,
                                                fontWeight = FontWeight.SemiBold
                                            ),
                                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                                        )
                                    }
                                }
                                Text(
                                    text = timeFormatted,
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                    color = chatThemeColors.timestampColor
                                )
                            }

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                if (message.id > 0L) {
                                    IconButton(
                                        onClick = {
                                            if (onTogglePin != null) {
                                                onTogglePin(message)
                                            } else {
                                                LocalPinnedTurnsStore.togglePinMessage(context, message)
                                            }
                                        },
                                        modifier = Modifier
                                            .testTag("pin_message_button_${message.id}")
                                            .minimumInteractiveComponentSize()
                                            .size(48.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.PushPin,
                                            contentDescription = stringResource(
                                                if (isMessagePinned) R.string.message_unpin_desc else R.string.message_pin_desc
                                            ),
                                            tint = if (isMessagePinned) {
                                                MaterialTheme.colorScheme.primary
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f)
                                            },
                                            modifier = Modifier.size(13.dp)
                                        )
                                    }
                                }
                                if (hasTranscribedText && message.audioTrackUri.isNullOrBlank()) {
                                    val isConvertingAudio = message.id in convertingAudioMessageIds
                                    AssistChip(
                                        onClick = {
                                            if (!isConvertingAudio) {
                                                onReadAloud(message.id)
                                            }
                                        },
                                        enabled = !isConvertingAudio,
                                        label = {
                                            Text(
                                                text = stringResource(
                                                    if (isConvertingAudio) {
                                                        R.string.neural_audio_converting_label
                                                    } else {
                                                        R.string.neural_audio_read_aloud_label
                                                    }
                                                ),
                                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp)
                                            )
                                        },
                                        leadingIcon = {
                                            if (isConvertingAudio) {
                                                CircularProgressIndicator(
                                                    modifier = Modifier.size(11.dp),
                                                    strokeWidth = 1.6.dp,
                                                    color = accentColor
                                                )
                                            } else {
                                                Icon(
                                                    imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                                                    contentDescription = stringResource(R.string.neural_audio_convert_desc),
                                                    modifier = Modifier.size(12.dp)
                                                )
                                            }
                                        },
                                        colors = AssistChipDefaults.assistChipColors(
                                            containerColor = accentColor.copy(alpha = 0.12f),
                                            labelColor = accentColor
                                        ),
                                        border = null,
                                        shape = CircleShape,
                                        modifier = Modifier
                                            .height(22.dp)
                                            .testTag("read_aloud_chip_${message.id}")
                                    )
                                }
                                Surface(
                                    shape = RoundedCornerShape(5.dp),
                                    color = if (userMessageCopied) {
                                        MaterialTheme.colorScheme.primaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                                    },
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(5.dp))
                                        .clickable {
                                            val rawText = resolvedPlainContent.ifBlank { transcribedText }
                                            com.example.util.ClipboardHelper.copyPlainText(
                                                context = context,
                                                label = "Chat Message",
                                                text = rawText,
                                                toastMessage = "Copied to clipboard"
                                            )
                                            userMessageCopied = true
                                        }
                                        .testTag("copy_message_button_${message.id}")
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            imageVector = if (userMessageCopied) Icons.Default.Check else Icons.Default.ContentCopy,
                                            contentDescription = "Copy user message to clipboard",
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(11.dp)
                                        )
                                        Spacer(modifier = Modifier.width(3.dp))
                                        Text(
                                            text = if (userMessageCopied) "Copied!" else "Copy",
                                            style = MaterialTheme.typography.labelSmall.copy(
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.SemiBold
                                            ),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (hasVisibleAttachment) {
                        DisableSelection {
                            if (isImageAttachment) {
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 2.dp, bottom = if (hasTranscribedText) 4.dp else 2.dp)
                                        .testTag("message_attachment_image_preview")
                                ) {
                                    Column {
                                        val imageSource = message.attachmentUri ?: message.imageUri
                                        if (!imageSource.isNullOrBlank()) {
                                            SubcomposeAsyncImage(
                                                model = ImageRequest.Builder(context)
                                                    .data(imageSource)
                                                    .crossfade(true)
                                                    .build(),
                                                contentDescription = message.attachmentName ?: "Attached photo",
                                                contentScale = ContentScale.Crop,
                                                loading = {
                                                    Box(
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .height(140.dp)
                                                            .background(MaterialTheme.colorScheme.surfaceVariant),
                                                        contentAlignment = Alignment.Center
                                                    ) {
                                                        CircularProgressIndicator(
                                                            modifier = Modifier.size(22.dp),
                                                            strokeWidth = 2.dp,
                                                            color = accentColor
                                                        )
                                                    }
                                                },
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .height(140.dp)
                                                    .clip(RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp))
                                            )
                                        } else {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .height(84.dp)
                                                    .background(MaterialTheme.colorScheme.surfaceVariant),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Default.CameraAlt,
                                                    contentDescription = "Photo preview",
                                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    modifier = Modifier.size(28.dp)
                                                )
                                            }
                                        }
                                        Row(
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.CameraAlt,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(13.dp)
                                            )
                                            Spacer(modifier = Modifier.width(5.dp))
                                            Text(
                                                text = message.attachmentName ?: "Image",
                                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                                                color = MaterialTheme.colorScheme.onSurface,
                                                maxLines = 1,
                                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                            } else {
                                val canOpenPdfSplitter = isPdfAttachment &&
                                    !message.attachmentUri.isNullOrBlank() &&
                                    onOpenPdfPreview != null
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                                    border = if (canOpenPdfSplitter) {
                                        BorderStroke(1.dp, accentColor.copy(alpha = 0.35f))
                                    } else {
                                        null
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .then(
                                            if (canOpenPdfSplitter) {
                                                Modifier
                                                    .heightIn(min = 48.dp)
                                                    .minimumInteractiveComponentSize()
                                                    .clip(RoundedCornerShape(8.dp))
                                                    .clickable {
                                                        onOpenPdfPreview?.invoke(
                                                            message.attachmentUri!!,
                                                            message.attachmentName,
                                                            null
                                                        )
                                                    }
                                            } else {
                                                Modifier
                                            }
                                        )
                                        .padding(top = 2.dp, bottom = if (hasTranscribedText) 4.dp else 2.dp)
                                        .testTag("message_attachment_file_chip")
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Description,
                                            contentDescription = if (isPdfAttachment) "Attached PDF" else "Attached document",
                                            tint = accentColor,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            if (isPdfAttachment) {
                                                Text(
                                                    text = com.example.cache.ChatMemoryBufferManager.formatAttachedPdfBadge(
                                                        fileName = message.attachmentName,
                                                        sizeBytes = message.attachmentSizeBytes
                                                    ),
                                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                                    color = MaterialTheme.colorScheme.onSurface,
                                                    maxLines = 1,
                                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                                    modifier = Modifier.testTag("message_attachment_pdf_badge")
                                                )
                                            } else {
                                                Text(
                                                    text = message.attachmentName ?: "Document",
                                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                                    color = MaterialTheme.colorScheme.onSurface,
                                                    maxLines = 1,
                                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                                )
                                                message.attachmentSizeBytes?.let { sizeBytes ->
                                                    Text(
                                                        text = formatFileSize(sizeBytes),
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
                                                }
                                            }
                                        }
                                        if (canOpenPdfSplitter) {
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Surface(
                                                shape = RoundedCornerShape(999.dp),
                                                color = MaterialTheme.colorScheme.primaryContainer,
                                                modifier = Modifier.testTag("message_attachment_pdf_split_badge_${message.id}")
                                            ) {
                                                Text(
                                                    text = "Split / Extract",
                                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (hasTranscribedText) {
                        MarkdownMessageContent(
                            content = transcribedText,
                            textColor = MaterialTheme.colorScheme.onSurface,
                            linkColor = telegramLinkColor,
                            messageId = message.id,
                            onOpenLink = onOpenLink,
                            wrapInSelectionContainer = false,
                            textSizeMode = textSizeMode,
                            modifier = Modifier.testTag("user_message_text_${message.id}")
                        )
                    }

                    val userAudioTrackUri = message.audioTrackUri
                    if (!userAudioTrackUri.isNullOrBlank()) {
                        DisableSelection {
                            com.example.ui.components.InlineAudioPlayer(
                                isPlaying = currentlyPlayingMessageId == message.id && isAudioTrackPlaying,
                                progress = if (currentlyPlayingMessageId == message.id) playbackProgress else 0f,
                                playbackSpeed = playbackSpeed,
                                currentPositionMs = if (currentlyPlayingMessageId == message.id) currentPositionMs else 0L,
                                durationMs = if (currentlyPlayingMessageId == message.id) durationMs else 0L,
                                isMuted = isAudioMuted,
                                sleepTimerMinutes = sleepTimerMinutes,
                                trackTitle = derivedTrackTitle,
                                trackArtist = derivedTrackArtist,
                                onTogglePlay = { onToggleAudio(message.id, userAudioTrackUri) },
                                onSeek = onSeekAudio,
                                onSpeedChange = onPlaybackSpeedChange,
                                onToggleMute = onToggleAudioMute,
                                onSkipBackward = onSkipBackward,
                                onSkipForward = onSkipForward,
                                onSetSleepTimer = onSetSleepTimer,
                                recentHistory = recentHistory,
                                onSelectHistoryTrack = onSelectHistoryTrack,
                                equalizerPalette = equalizerPalette,
                                equalizerSensitivity = equalizerSensitivity,
                                onEqualizerSettingsChange = onEqualizerSettingsChange,
                                audioUri = userAudioTrackUri,
                                accentColor = accentColor
                            )
                        }
                    }
                    if (isMessagePinned && message.id > 0L) {
                        DisableSelection {
                            ChatMessagePinnedActionsBar(
                                message = message,
                                pinnedRecord = pinnedRecord,
                                fallbackText = transcribedText,
                                onSaveEditedPinNote = { note ->
                                    if (onSaveEditedPinNote != null) {
                                        onSaveEditedPinNote(message.id, note)
                                    } else {
                                        LocalPinnedTurnsStore.updateEditedText(context, message.id, note)
                                    }
                                },
                                onInsertIntoDraft = { txt -> onInsertPinnedIntoDraft?.invoke(txt) },
                                onReSend = { txt -> onReSendPinnedTurn?.invoke(txt) },
                                onUnpin = {
                                    if (onUnpinTurn != null) {
                                        onUnpinTurn(message.id)
                                    } else {
                                        LocalPinnedTurnsStore.unpinTurn(context, message.id)
                                    }
                                }
                            )
                        }
                    }
                }
            }

            HorizontalDivider(
                thickness = 0.5.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                modifier = Modifier.testTag("chat_stream_divider_${message.id}")
            )
        }
    } else {
        // Minimalist full-width Gemi stream block
        val context = LocalContext.current
        var copied by remember(message.id) { mutableStateOf(false) }
        LaunchedEffect(copied) {
            if (copied) {
                delay(1800)
                copied = false
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .gemiLightBorder(
                    surfaceTarget = com.example.haptics.LightBorderSurfaceTarget.CHAT_BUBBLES,
                    cornerRadius = 8.dp
                )
                .then(
                    if (isJumpHighlighted) {
                        Modifier.background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.42f))
                    } else {
                        Modifier.background(chatThemeColors.assistantBubbleColor.copy(alpha = 0.26f))
                    }
                )
                .drawBehind {
                    val strokePx = if (isJumpHighlighted) 4.dp.toPx() else 2.5.dp.toPx()
                    drawRect(
                        color = accentColor,
                        topLeft = Offset.Zero,
                        size = Size(width = strokePx, height = size.height)
                    )
                }
                .testTag("gemini_message_bubble_${message.id}")
        ) {
            SelectionContainer(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 10.dp, end = 4.dp, top = 6.dp, bottom = 6.dp)
                    .testTag("gemini_message_selection_container_${message.id}")
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    // Compact single-line Gemi sender header + inline audio/copy controls
                    DisableSelection {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                                modifier = Modifier.weight(1f, fill = false)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .width(3.dp)
                                        .height(11.dp)
                                        .clip(RoundedCornerShape(2.dp))
                                        .background(accentColor)
                                        .testTag("chat_stream_accent_bar_${message.id}")
                                )
                                Text(
                                    text = stringResource(R.string.chat_sender_gemi_label),
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontSize = textSizeMode.headerFontSizeSp.sp,
                                        fontWeight = FontWeight.Bold
                                    ),
                                    color = accentColor,
                                    modifier = Modifier.testTag("chat_stream_sender_label_${message.id}")
                                )
                                if (!messageCategory.isNullOrBlank()) {
                                    Surface(
                                        shape = RoundedCornerShape(4.dp),
                                        color = accentColor.copy(alpha = 0.14f),
                                        modifier = Modifier.testTag("message_category_badge_${message.id}")
                                    ) {
                                        Text(
                                            text = messageCategory,
                                            style = MaterialTheme.typography.labelSmall.copy(
                                                fontSize = 9.sp,
                                                fontWeight = FontWeight.SemiBold
                                            ),
                                            color = accentColor,
                                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                                        )
                                    }
                                }
                                if (isMessagePinned) {
                                    Surface(
                                        shape = RoundedCornerShape(4.dp),
                                        color = MaterialTheme.colorScheme.primaryContainer,
                                        modifier = Modifier.testTag("pinned_message_badge_${message.id}")
                                    ) {
                                        Text(
                                            text = stringResource(R.string.message_pinned_label),
                                            style = MaterialTheme.typography.labelSmall.copy(
                                                fontSize = 9.sp,
                                                fontWeight = FontWeight.SemiBold
                                            ),
                                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                                        )
                                    }
                                }
                                if (resolvedPlainContent.isNotBlank()) {
                                    com.example.ui.components.ChatMessageSentimentHapticPill(
                                        messageId = message.id,
                                        content = resolvedPlainContent
                                    )
                                }
                                Text(
                                    text = timeFormatted,
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                    color = chatThemeColors.timestampColor
                                )
                            }

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                if (message.id > 0L) {
                                    IconButton(
                                        onClick = {
                                            if (onTogglePin != null) {
                                                onTogglePin(message)
                                            } else {
                                                LocalPinnedTurnsStore.togglePinMessage(context, message)
                                            }
                                        },
                                        modifier = Modifier
                                            .testTag("pin_message_button_${message.id}")
                                            .minimumInteractiveComponentSize()
                                            .size(48.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.PushPin,
                                            contentDescription = stringResource(
                                                if (isMessagePinned) R.string.message_unpin_desc else R.string.message_pin_desc
                                            ),
                                            tint = if (isMessagePinned) {
                                                MaterialTheme.colorScheme.primary
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f)
                                            },
                                            modifier = Modifier.size(13.dp)
                                        )
                                    }
                                }

                                if (message.audioTrackUri.isNullOrBlank()) {
                                    val isConvertingAudio = message.id in convertingAudioMessageIds
                                    AssistChip(
                                        onClick = {
                                            if (!isConvertingAudio) {
                                                onReadAloud(message.id)
                                            }
                                        },
                                        enabled = !isConvertingAudio,
                                        label = {
                                            Text(
                                                text = stringResource(
                                                    if (isConvertingAudio) {
                                                        R.string.neural_audio_converting_label
                                                    } else {
                                                        R.string.neural_audio_read_aloud_label
                                                    }
                                                ),
                                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp)
                                            )
                                        },
                                        leadingIcon = {
                                            if (isConvertingAudio) {
                                                CircularProgressIndicator(
                                                    modifier = Modifier.size(11.dp),
                                                    strokeWidth = 1.6.dp,
                                                    color = accentColor
                                                )
                                            } else {
                                                Icon(
                                                    imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                                                    contentDescription = stringResource(R.string.neural_audio_convert_desc),
                                                    modifier = Modifier.size(12.dp)
                                                )
                                            }
                                        },
                                        colors = AssistChipDefaults.assistChipColors(
                                            containerColor = accentColor.copy(alpha = 0.10f),
                                            labelColor = accentColor
                                        ),
                                        border = null,
                                        shape = CircleShape,
                                        modifier = Modifier
                                            .height(22.dp)
                                            .testTag("read_aloud_chip_${message.id}")
                                    )
                                }

                                IconButton(
                                    onClick = onSpeak,
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .minimumInteractiveComponentSize()
                                        .testTag("speak_message_button_${message.id}")
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                                        contentDescription = "Read message aloud",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                                        modifier = Modifier.size(16.dp)
                                    )
                                }

                                Surface(
                                    shape = RoundedCornerShape(5.dp),
                                    color = if (copied) {
                                        MaterialTheme.colorScheme.primaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                                    },
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(5.dp))
                                        .clickable {
                                            com.example.util.ClipboardHelper.copyPlainText(
                                                context = context,
                                                label = "Gemini Message",
                                                text = resolvedPlainContent,
                                                toastMessage = "Copied to clipboard"
                                            )
                                            copied = true
                                            onCopy()
                                        }
                                        .testTag("copy_message_button_${message.id}")
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            imageVector = if (copied) Icons.Default.Check else Icons.Default.ContentCopy,
                                            contentDescription = "Copy model response to clipboard",
                                            tint = if (copied) MaterialTheme.colorScheme.onPrimaryContainer else accentColor,
                                            modifier = Modifier.size(11.dp)
                                        )
                                        Spacer(modifier = Modifier.width(3.dp))
                                        Text(
                                            text = if (copied) "Copied!" else "Copy",
                                            style = MaterialTheme.typography.labelSmall.copy(
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.SemiBold
                                            ),
                                            color = if (copied) MaterialTheme.colorScheme.onPrimaryContainer else accentColor
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Assistant Multimodal / Generated Image with Gallery Download Affordance
                    val assistantImageUri = message.imageUri
                    if (!assistantImageUri.isNullOrBlank()) {
                        DisableSelection {
                            var isSavingImage by remember { mutableStateOf(false) }
                            val scope = rememberCoroutineScope()
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .padding(bottom = 4.dp)
                                    .testTag("gemini_message_image_container_${message.id}")
                            ) {
                                SubcomposeAsyncImage(
                                    model = ImageRequest.Builder(context)
                                        .data(assistantImageUri)
                                        .crossfade(true)
                                        .build(),
                                    contentDescription = message.attachmentName ?: "Gemini generated image",
                                    contentScale = ContentScale.Crop,
                                    loading = {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(170.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(22.dp),
                                                strokeWidth = 2.dp,
                                                color = accentColor
                                            )
                                        }
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(185.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .testTag("gemini_message_image_${message.id}")
                                )

                                Box(
                                    modifier = Modifier
                                        .align(Alignment.BottomEnd)
                                        .padding(6.dp)
                                ) {
                                    IconButton(
                                        onClick = {
                                            if (!isSavingImage) {
                                                isSavingImage = true
                                                scope.launch {
                                                    try {
                                                        ImageExportHelper.saveImageToGallery(context, assistantImageUri)
                                                    } finally {
                                                        isSavingImage = false
                                                    }
                                                }
                                            }
                                        },
                                        modifier = Modifier
                                            .size(48.dp)
                                            .clip(CircleShape)
                                            .background(Color.Black.copy(alpha = 0.65f))
                                            .testTag("save_image_to_gallery_button_${message.id}")
                                    ) {
                                        if (isSavingImage) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(18.dp),
                                                strokeWidth = 2.dp,
                                                color = Color.White
                                            )
                                        } else {
                                            Icon(
                                                imageVector = Icons.Default.Download,
                                                contentDescription = "Save image to Pictures/GeminiWake",
                                                tint = Color.White,
                                                modifier = Modifier.size(20.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Full-width Markdown prose, lists, inline styles & fenced code blocks
                    MarkdownMessageContent(
                        content = parsedAdventure.cleanedText,
                        textColor = MaterialTheme.colorScheme.onSurface,
                        linkColor = telegramLinkColor,
                        messageId = message.id,
                        onOpenLink = onOpenLink,
                        wrapInSelectionContainer = false,
                        textSizeMode = textSizeMode
                    )

                    if (parsedAdventure.events.isNotEmpty()) {
                        DisableSelection {
                            com.example.ui.components.AdventureInlineEventBadges(
                                events = parsedAdventure.events,
                                onOpenDrawerToTab = onOpenAdventureTab
                            )
                        }
                    }

                    if (extractedLinks.isNotEmpty()) {
                        DisableSelection {
                            Column(
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 2.dp)
                            ) {
                                extractedLinks.forEachIndexed { linkIdx, link ->
                                    Surface(
                                        shape = RoundedCornerShape(7.dp),
                                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(7.dp))
                                            .clickable { onOpenLink(link.url, link.label) }
                                            .testTag("chat_message_link_chip_${message.id}_$linkIdx")
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Row(
                                                modifier = Modifier.weight(1f),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Default.Public,
                                                    contentDescription = "Web link",
                                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                                    modifier = Modifier.size(14.dp)
                                                )
                                                Spacer(modifier = Modifier.width(6.dp))
                                                Column {
                                                    Text(
                                                        text = link.label,
                                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                                                        maxLines = 1,
                                                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                                    )
                                                    Text(
                                                        text = link.url,
                                                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.78f),
                                                        maxLines = 1,
                                                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                                    )
                                                }
                                            }
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Icon(
                                                imageVector = Icons.Default.OpenInNew,
                                                contentDescription = "Open link in default browser",
                                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                                modifier = Modifier.size(14.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    val assistantAudioTrackUri = message.audioTrackUri
                    if (!assistantAudioTrackUri.isNullOrBlank()) {
                        DisableSelection {
                            com.example.ui.components.InlineAudioPlayer(
                                isPlaying = currentlyPlayingMessageId == message.id && isAudioTrackPlaying,
                                progress = if (currentlyPlayingMessageId == message.id) playbackProgress else 0f,
                                playbackSpeed = playbackSpeed,
                                currentPositionMs = if (currentlyPlayingMessageId == message.id) currentPositionMs else 0L,
                                durationMs = if (currentlyPlayingMessageId == message.id) durationMs else 0L,
                                isMuted = isAudioMuted,
                                sleepTimerMinutes = sleepTimerMinutes,
                                trackTitle = derivedTrackTitle,
                                trackArtist = derivedTrackArtist,
                                onTogglePlay = { onToggleAudio(message.id, assistantAudioTrackUri) },
                                onSeek = onSeekAudio,
                                onSpeedChange = onPlaybackSpeedChange,
                                onToggleMute = onToggleAudioMute,
                                onSkipBackward = onSkipBackward,
                                onSkipForward = onSkipForward,
                                onSetSleepTimer = onSetSleepTimer,
                                recentHistory = recentHistory,
                                onSelectHistoryTrack = onSelectHistoryTrack,
                                equalizerPalette = equalizerPalette,
                                equalizerSensitivity = equalizerSensitivity,
                                onEqualizerSettingsChange = onEqualizerSettingsChange,
                                audioUri = assistantAudioTrackUri,
                                accentColor = accentColor
                            )
                        }
                    }
                    if (isMessagePinned && message.id > 0L) {
                        DisableSelection {
                            ChatMessagePinnedActionsBar(
                                message = message,
                                pinnedRecord = pinnedRecord,
                                fallbackText = resolvedPlainContent,
                                onSaveEditedPinNote = { note ->
                                    if (onSaveEditedPinNote != null) {
                                        onSaveEditedPinNote(message.id, note)
                                    } else {
                                        LocalPinnedTurnsStore.updateEditedText(context, message.id, note)
                                    }
                                },
                                onInsertIntoDraft = { txt -> onInsertPinnedIntoDraft?.invoke(txt) },
                                onReSend = { txt -> onReSendPinnedTurn?.invoke(txt) },
                                onUnpin = {
                                    if (onUnpinTurn != null) {
                                        onUnpinTurn(message.id)
                                    } else {
                                        LocalPinnedTurnsStore.unpinTurn(context, message.id)
                                    }
                                }
                            )
                        }
                    }
                }
            }

            HorizontalDivider(
                thickness = 0.5.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                modifier = Modifier.testTag("chat_stream_divider_${message.id}")
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChatMessagePinnedActionsBar(
    message: ChatMessage,
    pinnedRecord: PinnedTurnRecord?,
    fallbackText: String,
    onSaveEditedPinNote: (String) -> Unit,
    onInsertIntoDraft: (String) -> Unit,
    onReSend: (String) -> Unit,
    onUnpin: () -> Unit
) {
    val activeText = pinnedRecord?.effectiveText?.takeIf { it.isNotBlank() } ?: fallbackText.trim()
    var isEditingNote by remember(message.id) { mutableStateOf(false) }
    var draftNote by remember(message.id, pinnedRecord?.editedText, activeText) {
        mutableStateOf(activeText)
    }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)),
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp)
            .testTag("chat_message_pinned_actions_${message.id}")
    ) {
        Column(
            modifier = Modifier.padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (pinnedRecord?.hasEditedNote == true && !isEditingNote) {
                Text(
                    text = "Pinned Note: ${pinnedRecord.effectiveText}",
                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
            }
            if (isEditingNote) {
                OutlinedTextField(
                    value = draftNote,
                    onValueChange = { draftNote = it },
                    label = { Text("Edit Pinned Note") },
                    minLines = 2,
                    maxLines = 5,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("chat_bubble_pin_edit_input_${message.id}")
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(
                        onClick = {
                            draftNote = activeText
                            isEditingNote = false
                        },
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("chat_bubble_pin_edit_cancel_${message.id}")
                    ) {
                        Text("Cancel")
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    Button(
                        onClick = {
                            onSaveEditedPinNote(draftNote)
                            isEditingNote = false
                        },
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("chat_bubble_pin_edit_save_${message.id}")
                    ) {
                        Text("Save Note")
                    }
                }
            } else {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            draftNote = activeText
                            isEditingNote = true
                        },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("chat_bubble_pin_edit_${message.id}")
                    ) {
                        Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Edit", style = MaterialTheme.typography.labelSmall)
                    }
                    OutlinedButton(
                        onClick = { onInsertIntoDraft(activeText) },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("chat_bubble_pin_insert_${message.id}")
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("+ Insert into Draft", style = MaterialTheme.typography.labelSmall)
                    }
                    Button(
                        onClick = { onReSend(activeText) },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("chat_bubble_pin_resend_${message.id}")
                    ) {
                        Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Re-Send", style = MaterialTheme.typography.labelSmall)
                    }
                    TextButton(
                        onClick = onUnpin,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("chat_bubble_pin_unpin_${message.id}")
                    ) {
                        Text(
                            "Unpin",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun LinkifiedMessageText(
    text: String,
    textColor: Color,
    linkColor: Color,
    onOpenLink: (String, String?) -> Unit
) {
    val textSizeMode by AppSettingsManager.chatTextSizeMode.collectAsState()
    val links = remember(text) { WebLinkHistoryManager.extractAllLinkOccurrencesFromText(text) }
    val compactTextStyle = MaterialTheme.typography.bodyMedium.copy(
        fontSize = textSizeMode.bodyFontSizeSp.sp,
        lineHeight = textSizeMode.bodyLineHeightSp.sp,
        color = textColor
    )
    if (links.isEmpty()) {
        Text(
            text = text,
            style = compactTextStyle
        )
        return
    }

    val annotatedString = remember(text, links, textColor, linkColor) {
        buildAnnotatedString {
            append(text)
            links.forEach { link ->
                val safeStart = link.startIndex.coerceIn(0, text.length)
                val safeEnd = link.endIndex.coerceIn(safeStart, text.length)
                if (safeStart < safeEnd) {
                    val linkStyle = SpanStyle(
                        color = linkColor,
                        fontWeight = FontWeight.SemiBold,
                        textDecoration = TextDecoration.Underline
                    )
                    addStyle(
                        style = linkStyle,
                        start = safeStart,
                        end = safeEnd
                    )
                    addLink(
                        url = LinkAnnotation.Url(
                            url = link.url,
                            styles = TextLinkStyles(style = linkStyle),
                            linkInteractionListener = {
                                onOpenLink(link.url, link.label)
                            }
                        ),
                        start = safeStart,
                        end = safeEnd
                    )
                }
            }
        }
    }

    Text(
        text = annotatedString,
        style = compactTextStyle
    )
}

@Composable
fun GeminiStreamingBubble(
    text: String,
    accentColor: Color = Color(0xFF38BDF8),
    onOpenLink: (String, String?) -> Unit = { _, _ -> },
    showWatchdogCancelPrompt: Boolean = false,
    onCancelTurn: () -> Unit = {}
) {
    val textSizeMode by AppSettingsManager.chatTextSizeMode.collectAsState()
    val extendedColors = com.example.ui.theme.LocalGemiExtendedColors.current
    val telegramLinkColor = com.example.ui.theme.resolveTelegramLinkColor(
        palette = extendedColors.palette,
        darkTheme = extendedColors.isDark
    )
    val infiniteTransition = rememberInfiniteTransition(label = "dots")
    val alpha by infiniteTransition.animateFloat(
        initialValue = 0.25f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(600, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "alpha"
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .drawBehind {
                val strokePx = 2.5.dp.toPx()
                drawRect(
                    color = accentColor.copy(alpha = alpha),
                    topLeft = Offset.Zero,
                    size = Size(width = strokePx, height = size.height)
                )
            }
            .testTag("gemini_streaming_stream_block")
    ) {
        SelectionContainer(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, end = 4.dp, top = 6.dp, bottom = 6.dp)
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                DisableSelection {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(3.dp)
                                    .height(11.dp)
                                    .clip(RoundedCornerShape(2.dp))
                                    .background(accentColor.copy(alpha = alpha))
                            )
                            Text(
                                text = stringResource(R.string.chat_sender_gemi_label),
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontSize = textSizeMode.headerFontSizeSp.sp,
                                    fontWeight = FontWeight.Bold
                                ),
                                color = accentColor
                            )
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(accentColor.copy(alpha = alpha))
                            )
                            Text(
                                text = "Gemini is replying...",
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                color = accentColor.copy(alpha = 0.85f)
                            )
                        }

                        AnimatedVisibility(
                            visible = showWatchdogCancelPrompt,
                            enter = fadeIn() + expandVertically(),
                            exit = fadeOut() + shrinkVertically()
                        ) {
                            Surface(
                                onClick = onCancelTurn,
                                shape = RoundedCornerShape(12.dp),
                                color = Color(0xFF0A0D12),
                                border = BorderStroke(
                                    width = 1.dp,
                                    color = Color(0xFF00E5FF).copy(alpha = 0.72f)
                                ),
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("active_turn_watchdog_cancel_button")
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Stop,
                                        contentDescription = stringResource(R.string.active_turn_watchdog_cancel_cd),
                                        tint = Color(0xFF00E5FF),
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Text(
                                        text = stringResource(R.string.active_turn_watchdog_cancel_label),
                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                        color = Color(0xFF00E5FF),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
                if (text.isNotBlank()) {
                    MarkdownMessageContent(
                        content = text,
                        textColor = MaterialTheme.colorScheme.onSurface,
                        linkColor = telegramLinkColor,
                        onOpenLink = onOpenLink,
                        wrapInSelectionContainer = false,
                        textSizeMode = textSizeMode
                    )
                }
            }
        }

        HorizontalDivider(
            thickness = 0.5.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
        )
    }
}

@Composable
fun ChatBottomInputBar(
    inputText: TextFieldValue,
    onInputChange: (TextFieldValue) -> Unit,
    onSend: () -> Unit,
    isGenerating: Boolean,
    isSending: Boolean = false,
    customPrompts: List<PromptTemplate> = emptyList(),
    showPromptsBar: Boolean = false,
    onTogglePromptsBar: () -> Unit = {},
    onSelectPrompt: (PromptTemplate) -> Unit = {},
    onOpenCreatePrompt: () -> Unit = {},
    onDeletePrompt: (String) -> Unit = {},
    onPickImage: () -> Unit = {},
    onPasteClipboardImage: () -> Unit = {},
    onTakePhoto: () -> Unit = {},
    onBrowseFiles: () -> Unit = {},
    attachedImageUri: Uri? = null,
    stagedAttachment: com.example.ui.AttachmentPayload? = null,
    onClearStagedAttachment: () -> Unit = {},
    onPreviewStagedPdf: (() -> Unit)? = null,
    isVoiceRecording: Boolean = false,
    isInChatDictationActive: Boolean = false,
    audioRmsDb: Float = 0f,
    viewModel: com.example.ui.MainViewModel? = null,
    onStartVoiceRecording: () -> Unit = {},
    onToggleInChatDictation: () -> Unit = {
        if (viewModel != null) {
            viewModel.onUserTappedInChatMicButton()
        } else {
            onStartVoiceRecording()
        }
    },
    onSendVoiceRecording: () -> Unit = {},
    onCancelVoiceRecording: () -> Unit = {},
    networkState: NetworkConnectionState = NetworkConnectionState.ONLINE_WIFI,
    onRefreshNetwork: () -> Unit = {},
    onUndockToFloating: () -> Unit = {},
    onTextInputFocusChanged: (Boolean) -> Unit = {},
    hasBufferedSpeech: Boolean = false,
    isWakeWordListening: Boolean = false,
    isHandsFreeActive: Boolean = false,
    isSleepMode: Boolean = false,
    accentColor: Color? = null,
    isStagingAttachment: Boolean = false,
    attachmentStagingError: String? = null,
    onDismissAttachmentStagingError: () -> Unit = {},
    inputFocusRequester: FocusRequester = remember { FocusRequester() },
    isCompactLandscape: Boolean = false,
    applyNavigationBarInsets: Boolean = true,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val activeAttachedMediaUris = viewModel?.attachedMediaUris?.collectAsState()?.value ?: emptyList()
    val hasStagedPreview = attachedImageUri != null || stagedAttachment != null || activeAttachedMediaUris.isNotEmpty()
    val resolvedAccentColor = accentColor ?: MaterialTheme.colorScheme.primary

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .wrapContentHeight()
            .then(if (applyNavigationBarInsets) Modifier.navigationBarsPadding().imePadding() else Modifier)
            .gemiLightBorder(
                surfaceTarget = com.example.haptics.LightBorderSurfaceTarget.CHAT_COMPOSER,
                cornerRadius = 16.dp
            )
            .testTag("chat_bottom_composer_surface"),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 4.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .wrapContentHeight()
                .padding(horizontal = 10.dp, vertical = if (isCompactLandscape) 4.dp else 8.dp),
            verticalArrangement = Arrangement.spacedBy(if (isCompactLandscape) 4.dp else 6.dp)
        ) {
            if (!isCompactLandscape) {
            // Compact Top Utility Strip: Secondary Quick Actions (Options, Photo Picker, Paste Image, Float Input)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("chat_bottom_utility_strip"),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (applyNavigationBarInsets) {
                    BottomBarNetworkStatusIcon(
                        networkState = networkState,
                        onRefreshNetwork = onRefreshNetwork
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                }
                Row(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = if (showPromptsBar) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.85f)
                        },
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .clickable(enabled = !isSending) { onTogglePromptsBar() }
                            .testTag("toggle_custom_prompts_button")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.Tune,
                                contentDescription = "Quick Prompts",
                                tint = if (showPromptsBar) {
                                    MaterialTheme.colorScheme.onPrimary
                                } else {
                                    MaterialTheme.colorScheme.primary
                                },
                                modifier = Modifier.size(13.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = "Options",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = if (showPromptsBar) {
                                    MaterialTheme.colorScheme.onPrimary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.85f),
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .clickable(enabled = !isSending) { onPickImage() }
                            .testTag("attach_image_picker_button")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.Image,
                                contentDescription = "Attach Image",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(13.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = "Photo",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f),
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .clickable { onPasteClipboardImage() }
                            .testTag("paste_clipboard_image_button")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.ContentPaste,
                                contentDescription = "Paste image from clipboard",
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(13.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = "Paste Image",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f),
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .clickable { onUndockToFloating() }
                            .testTag("toggle_floating_input_button")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.primary)
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                            Icon(
                                imageVector = Icons.Default.OpenWith,
                                contentDescription = "Float Input Box with Anchor Dot",
                                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.size(13.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = "Float Input",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
            }
            }

            // Attachment Staging Progress Indicator
            AnimatedVisibility(
                visible = isStagingAttachment,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically()
            ) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 2.dp)
                        .testTag("staging_attachment_chip"),
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.85f)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp
                        )
                        Text(
                            text = stringResource(R.string.attachment_staging_in_progress),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // Dismissible Attachment Validation / Upload Error Banner
            AnimatedVisibility(
                visible = !attachmentStagingError.isNullOrBlank(),
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically()
            ) {
                if (!attachmentStagingError.isNullOrBlank()) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp, vertical = 2.dp)
                            .testTag("attachment_staging_error_banner"),
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.errorContainer,
                        border = androidx.compose.foundation.BorderStroke(
                            1.dp,
                            MaterialTheme.colorScheme.error.copy(alpha = 0.4f)
                        )
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.Warning,
                                contentDescription = stringResource(R.string.attachment_error_banner_title),
                                tint = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = attachmentStagingError,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(
                                onClick = {
                                    onDismissAttachmentStagingError()
                                    onBrowseFiles()
                                },
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("attachment_error_retry_button")
                            ) {
                                Text(
                                    text = stringResource(R.string.attachment_error_retry_button),
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                            }
                            IconButton(
                                onClick = onDismissAttachmentStagingError,
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("dismiss_attachment_error_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = stringResource(R.string.attachment_error_dismiss_cd),
                                    tint = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }

            // Removable Image Thumbnail Preview Chip with dismiss "✕" icon above text input bar
            AnimatedVisibility(
                visible = hasStagedPreview,
                enter = fadeIn() + slideInVertically(initialOffsetY = { it / 2 }),
                exit = fadeOut() + slideOutVertically(targetOffsetY = { it / 2 })
            ) {
                if (hasStagedPreview) {
                    val isImage = attachedImageUri != null || stagedAttachment?.mimeType?.startsWith("image/") == true
                    val thumbnailBitmap = remember(stagedAttachment?.bytes, attachedImageUri, isImage) {
                        if (stagedAttachment != null && isImage && stagedAttachment.bytes.isNotEmpty()) {
                            try {
                                BitmapFactory.decodeByteArray(stagedAttachment.bytes, 0, stagedAttachment.bytes.size)?.asImageBitmap()
                            } catch (_: Exception) {
                                null
                            }
                        } else if (attachedImageUri != null) {
                            try {
                                context.contentResolver.openInputStream(attachedImageUri)?.use { stream ->
                                    BitmapFactory.decodeStream(stream)?.asImageBitmap()
                                }
                            } catch (_: Exception) {
                                null
                            }
                        } else null
                    }
                    val isStagedPdf = stagedAttachment != null &&
                        com.example.cache.ChatMemoryBufferManager.isPdfAttachment(
                            fileName = stagedAttachment.fileName,
                            mimeType = stagedAttachment.mimeType,
                            uriString = stagedAttachment.uri.toString()
                        )
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp)
                            .then(
                                if (isStagedPdf && onPreviewStagedPdf != null) {
                                    Modifier
                                        .minimumInteractiveComponentSize()
                                        .clip(RoundedCornerShape(12.dp))
                                        .clickable { onPreviewStagedPdf() }
                                } else {
                                    Modifier
                                }
                            )
                            .testTag("staged_attachment_chip"),
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.85f),
                        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.3f))
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                                .testTag("attached_image_preview_chip"),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                modifier = Modifier.weight(1f),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (isImage) {
                                    if (thumbnailBitmap != null) {
                                        Image(
                                            bitmap = thumbnailBitmap,
                                            contentDescription = stagedAttachment?.fileName ?: "Staged image preview",
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier
                                                .size(44.dp)
                                                .clip(RoundedCornerShape(8.dp))
                                                .testTag("staged_attachment_thumbnail")
                                        )
                                    } else {
                                        Box(
                                            modifier = Modifier
                                                .size(44.dp)
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(MaterialTheme.colorScheme.primaryContainer)
                                                .testTag("staged_attachment_thumbnail"),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Image,
                                                contentDescription = "Photo attachment",
                                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                                modifier = Modifier.size(20.dp)
                                            )
                                        }
                                    }
                                } else {
                                    Icon(
                                        imageVector = Icons.Default.Description,
                                        contentDescription = if (isStagedPdf) "PDF attachment" else "Document attachment",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(22.dp)
                                    )
                                }
                                Spacer(modifier = Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = stagedAttachment?.fileName ?: attachedImageUri?.lastPathSegment ?: "Attached Image",
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = if (stagedAttachment != null) {
                                            if (isStagedPdf) {
                                                "${formatFileSize(stagedAttachment.sizeBytes)} • Tap to preview & split"
                                            } else {
                                                formatFileSize(stagedAttachment.sizeBytes)
                                            }
                                        } else {
                                            "Ready to send with message"
                                        },
                                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            if (isStagedPdf && onPreviewStagedPdf != null) {
                                OutlinedButton(
                                    onClick = onPreviewStagedPdf,
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .minimumInteractiveComponentSize()
                                        .padding(end = 4.dp)
                                        .testTag("staged_pdf_preview_split_button")
                                ) {
                                    Text(
                                        text = "Split",
                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold)
                                    )
                                }
                            }
                            IconButton(
                                onClick = onClearStagedAttachment,
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("remove_attachment_button")
                            ) {
                                Text(
                                    text = "✕",
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }

            AnimatedVisibility(visible = showPromptsBar) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f))
                        .padding(vertical = 8.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 2.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "QUICK PROMPTS",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = "Tap to insert into chat",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        item {
                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = MaterialTheme.colorScheme.primaryContainer,
                                modifier = Modifier.testTag("add_custom_prompt_chip"),
                                onClick = onOpenCreatePrompt
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        Icons.Default.Add,
                                        contentDescription = "Add custom prompt",
                                        modifier = Modifier.size(14.dp),
                                        tint = MaterialTheme.colorScheme.onPrimaryContainer
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        "New Shortcut",
                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                        color = MaterialTheme.colorScheme.onPrimaryContainer
                                    )
                                }
                            }
                        }

                        items(customPrompts, key = { it.id }) { prompt ->
                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = MaterialTheme.colorScheme.surface,
                                border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)),
                                modifier = Modifier.testTag("prompt_chip_${prompt.id}"),
                                onClick = { onSelectPrompt(prompt) }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = when (prompt.iconName) {
                                            "Code" -> Icons.Default.Code
                                            "Lightbulb" -> Icons.Default.Lightbulb
                                            else -> Icons.Default.AutoAwesome
                                        },
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(13.dp)
                                    )
                                    Spacer(modifier = Modifier.width(5.dp))
                                    Text(
                                        text = prompt.title,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    if (prompt.isCustom) {
                                        Spacer(modifier = Modifier.width(4.dp))
                                        IconButton(
                                            onClick = { onDeletePrompt(prompt.id) },
                                            modifier = Modifier.size(16.dp)
                                        ) {
                                            Icon(
                                                Icons.Default.Close,
                                                contentDescription = "Delete shortcut",
                                                tint = MaterialTheme.colorScheme.error,
                                                modifier = Modifier.size(12.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Combined Input & Voice Bar
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .wrapContentHeight(),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                // Multimodal Attached Media Thumbnail Carousel (Images & Videos with Play Badge)
                val activeMediaUris = viewModel?.attachedMediaUris?.collectAsState()?.value ?: emptyList()
                if (activeMediaUris.isNotEmpty()) {
                    androidx.compose.foundation.lazy.LazyRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 4.dp)
                            .testTag("attached_media_carousel"),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(horizontal = 2.dp)
                    ) {
                        itemsIndexed(activeMediaUris, key = { _, uri -> uri.toString() }) { idx, uri ->
                            val isVideo = remember(uri) { MediaAttachmentManager.isVideoUri(context, uri) }
                            var videoThumb by remember(uri) { mutableStateOf<android.graphics.Bitmap?>(null) }
                            LaunchedEffect(uri, isVideo) {
                                if (isVideo) {
                                    videoThumb = MediaAttachmentManager.extractVideoThumbnail(context, uri)
                                }
                            }
                            Box(
                                modifier = Modifier
                                    .size(68.dp)
                                    .testTag("media_thumbnail_item_$idx")
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(60.dp)
                                        .align(Alignment.BottomStart)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(MaterialTheme.colorScheme.surfaceVariant),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (isVideo) {
                                        val thumbBitmap = videoThumb
                                        if (thumbBitmap != null) {
                                            Image(
                                                bitmap = thumbBitmap.asImageBitmap(),
                                                contentDescription = "Video attachment preview",
                                                contentScale = ContentScale.Crop,
                                                modifier = Modifier.fillMaxSize()
                                            )
                                        } else {
                                            Icon(
                                                imageVector = Icons.Default.VideoFile,
                                                contentDescription = "Video attachment",
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(24.dp)
                                            )
                                        }
                                        // Centered Video Play Badge
                                        Box(
                                            modifier = Modifier
                                                .size(26.dp)
                                                .clip(CircleShape)
                                                .background(Color.Black.copy(alpha = 0.65f)),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.PlayArrow,
                                                contentDescription = "Play badge",
                                                tint = Color.White,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                    } else {
                                        AsyncImage(
                                            model = ImageRequest.Builder(context)
                                                .data(uri)
                                                .crossfade(true)
                                                .build(),
                                            contentDescription = "Attached thumbnail",
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    }
                                }
                                // S-Pen / Touch Remove button (Top-Right)
                                Box(
                                    modifier = Modifier
                                        .size(22.dp)
                                        .align(Alignment.TopEnd)
                                        .clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.error)
                                        .clickable { viewModel?.removeMediaAttachment(uri) }
                                        .testTag("remove_attachment_$idx"),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = "Remove attachment",
                                        tint = MaterialTheme.colorScheme.onError,
                                        modifier = Modifier.size(12.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                if (isVoiceRecording || isInChatDictationActive) {
                    // COMPACT LIVE RECORDING BANNER (Shown above composer when in-chat dictation is active so composer text field remains visible)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .clip(RoundedCornerShape(24.dp))
                            .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.9f))
                            .padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(
                            onClick = {
                                onInputChange(TextFieldValue(""))
                                if (viewModel != null) {
                                    viewModel.cancelVoiceRecording()
                                } else {
                                    onCancelVoiceRecording()
                                }
                            },
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.errorContainer)
                                .testTag("cancel_voice_button")
                        ) {
                            Icon(
                                Icons.Default.Close,
                                contentDescription = "Cancel voice dictation and discard turn",
                                tint = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.size(18.dp)
                            )
                        }

                        // Compact Waveform
                        VoiceWaveformVisualizer(
                            isListening = true,
                            audioRmsDb = audioRmsDb,
                            modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                            height = 24.dp,
                            barCount = 12
                        )

                        TextButton(
                            onClick = {
                                if (viewModel != null) {
                                    val preserved = viewModel.stopDictationFromSilencePrompt()
                                    if (preserved.isNotBlank() && inputText.text.isBlank()) {
                                        onInputChange(
                                            TextFieldValue(
                                                text = preserved,
                                                selection = androidx.compose.ui.text.TextRange(preserved.length)
                                            )
                                        )
                                    }
                                } else {
                                    onToggleInChatDictation()
                                }
                            },
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("stop_dictation_immediate_button")
                        ) {
                            Text(
                                text = "Stop Mic",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold)
                            )
                        }

                        IconButton(
                            onClick = onSendVoiceRecording,
                            enabled = !isSending,
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary)
                                .testTag("send_voice_button")
                        ) {
                            Icon(
                                Icons.Default.Check,
                                contentDescription = "Send dictated message",
                                tint = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }

                if (!isVoiceRecording || isInChatDictationActive) {
                    val vmSilencePromptActive = viewModel?.isDictationSilencePromptActive?.collectAsState()?.value ?: false
                    val vmSilenceThresholdSec = viewModel?.dictationSilenceThresholdSec?.collectAsState()?.value
                        ?: AppSettingsManager.DEFAULT_DICTATION_SILENCE_THRESHOLD_SEC
                    val coordinatorDictationListening = viewModel?.isSpeechRecognizerListening?.collectAsState()?.value == true &&
                        viewModel.speechRecognitionCoordinator.isInChatDictationMode
                    val effectiveInChatMicActive = isInChatDictationActive || coordinatorDictationListening
                    val showDockedSilencePrompt = effectiveInChatMicActive &&
                        vmSilencePromptActive &&
                        vmSilenceThresholdSec > 0

                    AnimatedVisibility(
                        visible = effectiveInChatMicActive && !isVoiceRecording && !isInChatDictationActive && !showDockedSilencePrompt,
                        enter = fadeIn() + expandVertically(),
                        exit = fadeOut() + shrinkVertically()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            IconButton(
                                onClick = {
                                    onInputChange(TextFieldValue(""))
                                    if (viewModel != null) {
                                        viewModel.cancelVoiceRecording()
                                    } else {
                                        onCancelVoiceRecording()
                                    }
                                },
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.errorContainer)
                                    .testTag("cancel_dictation_immediate_button")
                            ) {
                                Icon(
                                    Icons.Default.Close,
                                    contentDescription = "Cancel dictation and discard turn",
                                    tint = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            TextButton(
                                onClick = {
                                    if (viewModel != null) {
                                        val preserved = viewModel.stopDictationFromSilencePrompt()
                                        if (preserved.isNotBlank() && inputText.text.isBlank()) {
                                            onInputChange(
                                                TextFieldValue(
                                                    text = preserved,
                                                    selection = androidx.compose.ui.text.TextRange(preserved.length)
                                                )
                                            )
                                        }
                                    } else {
                                        onToggleInChatDictation()
                                    }
                                },
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("stop_dictation_coordinator_button")
                            ) {
                                Text(
                                    text = "Stop Mic",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold)
                                )
                            }
                        }
                    }

                    AnimatedVisibility(
                        visible = showDockedSilencePrompt,
                        enter = fadeIn() + expandVertically(),
                        exit = fadeOut() + shrinkVertically()
                    ) {
                        com.example.ui.components.DictationSilencePromptStrip(
                            thresholdSec = vmSilenceThresholdSec,
                            canSendNow = (inputText.text.isNotBlank() || hasBufferedSpeech || hasStagedPreview) && !isGenerating && !isSending,
                            onStopMic = {
                                if (viewModel != null) {
                                    val preserved = viewModel.stopDictationFromSilencePrompt()
                                    if (preserved.isNotBlank() && inputText.text.isBlank()) {
                                        onInputChange(
                                            TextFieldValue(
                                                text = preserved,
                                                selection = androidx.compose.ui.text.TextRange(preserved.length)
                                            )
                                        )
                                    }
                                } else {
                                    onToggleInChatDictation()
                                }
                            },
                            onSendNow = {
                                if (viewModel != null) {
                                    val currentManual = inputText.text
                                    onInputChange(TextFieldValue(""))
                                    viewModel.sendDictationFromSilencePrompt(currentManual)
                                } else {
                                    onSend()
                                }
                            }
                        )
                    }

                    val stagedPastedTextState by (viewModel?.stagedPastedText?.collectAsState()
                        ?: remember { mutableStateOf<String?>(null) })
                    val stagedText = stagedPastedTextState
                    if (!stagedText.isNullOrBlank()) {
                        val charCount = stagedText.length
                        val lineCount = stagedText.lines().size
                        val kChars = String.format(java.util.Locale.US, "%.1fk", charCount / 1000f)
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 4.dp, vertical = 4.dp)
                                .testTag("staged_pasted_text_chip")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Description,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = "Staged Log / Text ($kChars chars, $lineCount lines)",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                Spacer(Modifier.width(6.dp))
                                IconButton(
                                    onClick = { viewModel?.clearStagedPastedText() },
                                    modifier = Modifier
                                        .size(24.dp)
                                        .testTag("clear_staged_text_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = "Clear staged text",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(14.dp)
                                    )
                                }
                            }
                        }
                    }

                    // MAIN BOTTOM COMPOSER ROW: ONLY [ + ], [ weight(1f) "Ask Gemini..." TextField ], [ 48.dp Primary Big Mic ], and [ 48.dp Send ]
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("chat_bottom_main_composer_row"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Box {
                            var showAttachmentMenu by remember { mutableStateOf(false) }
                            IconButton(
                                onClick = { showAttachmentMenu = true },
                                enabled = !isSending,
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.surfaceVariant)
                                    .testTag("attachment_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Add,
                                    contentDescription = "More attachments and options",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                            DropdownMenu(
                                expanded = showAttachmentMenu,
                                onDismissRequest = { showAttachmentMenu = false },
                                modifier = Modifier.gemiLightBorder(
                                    surfaceTarget = com.example.haptics.LightBorderSurfaceTarget.DRAWERS_AND_MENUS,
                                    cornerRadius = 12.dp
                                )
                            ) {
                                DropdownMenuItem(
                                    text = { Text("Quick Prompts") },
                                    leadingIcon = { Icon(Icons.Default.Tune, null) },
                                    onClick = { showAttachmentMenu = false; onTogglePromptsBar() }
                                )
                                DropdownMenuItem(
                                    text = { Text("Pick Photo or Video") },
                                    leadingIcon = { Icon(Icons.Default.Image, null) },
                                    onClick = { showAttachmentMenu = false; onPickImage() }
                                )
                                DropdownMenuItem(
                                    text = { Text("Paste Image from Clipboard") },
                                    leadingIcon = { Icon(Icons.Default.ContentPaste, null) },
                                    onClick = { showAttachmentMenu = false; onPasteClipboardImage() }
                                )
                                DropdownMenuItem(
                                    text = { Text("Take Photo") },
                                    leadingIcon = { Icon(Icons.Default.CameraAlt, null) },
                                    onClick = { showAttachmentMenu = false; onTakePhoto() }
                                )
                                DropdownMenuItem(
                                    text = { Text("Browse Files") },
                                    leadingIcon = { Icon(Icons.Default.Folder, null) },
                                    onClick = { showAttachmentMenu = false; onBrowseFiles() }
                                )
                            }
                        }

                        var wasChatInputFocused by remember { mutableStateOf(false) }

                        ForceImeSendActionScope {
                            OutlinedTextField(
                                value = inputText,
                                onValueChange = onInputChange,
                                enabled = !isSending,
                                placeholder = {
                                    if (showDockedSilencePrompt) {
                                        Text(
                                            text = androidx.compose.ui.res.stringResource(
                                                com.example.R.string.dictation_silence_inline_hint_format,
                                                vmSilenceThresholdSec.coerceAtLeast(1)
                                            ),
                                            color = MaterialTheme.colorScheme.primary,
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    } else {
                                        Text(
                                            text = "Ask Gemini...",
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .widthIn(min = 120.dp)
                                    .heightIn(min = 48.dp, max = if (isCompactLandscape) 84.dp else 160.dp)
                                    .focusRequester(inputFocusRequester)
                                    .then(
                                        com.example.ui.components.rememberOfflineClipboardImagePasteModifier(
                                            viewModel = viewModel,
                                            onFallbackLocalImageStaged = { _ -> onPasteClipboardImage() }
                                        )
                                    )
                                    .handleEnterToSend(
                                        canSend = { !isSending && !isGenerating },
                                        onSend = onSend
                                    )
                                    .onFocusChanged { focusState ->
                                        if (focusState.isFocused != wasChatInputFocused) {
                                            wasChatInputFocused = focusState.isFocused
                                            onTextInputFocusChanged(focusState.isFocused)
                                        }
                                    }
                                    .testTag("chat_input_textfield"),
                                shape = RoundedCornerShape(24.dp),
                                singleLine = false,
                                maxLines = if (isCompactLandscape) 2 else 6,
                                keyboardOptions = KeyboardOptions(
                                    imeAction = ImeAction.Send,
                                    autoCorrectEnabled = false
                                ),
                                keyboardActions = KeyboardActions(
                                    onSend = {
                                        if (!isSending && !isGenerating) {
                                            onSend()
                                        }
                                    }
                                )
                            )
                        }

                        val dockedExtendedColors = com.example.ui.theme.LocalGemiExtendedColors.current
                        val dockedMicPermController = com.example.ui.components.rememberPrimaryMicPermissionController(
                            onGrantedTap = {
                                viewModel?.markManualMicFocusRequested(1800L)
                                runCatching { inputFocusRequester.requestFocus() }
                                if (viewModel != null) {
                                    viewModel.onUserTappedInChatMicButton(inputText.text)
                                } else {
                                    onToggleInChatDictation()
                                }
                            }
                        )
                        var suppressNextDockedMicClickAfterHold by remember { mutableStateOf(false) }

                        IconButton(
                            onClick = {
                                if (suppressNextDockedMicClickAfterHold) {
                                    suppressNextDockedMicClickAfterHold = false
                                    return@IconButton
                                }
                                if (effectiveInChatMicActive) {
                                    if (viewModel != null) {
                                        viewModel.onUserTappedInChatMicButton(inputText.text)
                                    } else {
                                        onToggleInChatDictation()
                                    }
                                } else {
                                    dockedMicPermController.onMicTap()
                                }
                            },
                            enabled = !isGenerating && !isSending,
                            modifier = Modifier
                                .size(48.dp)
                                .minimumInteractiveComponentSize()
                                .pointerInput(
                                    isGenerating,
                                    isSending,
                                    viewModel,
                                    dockedMicPermController.isMicPermissionGranted
                                ) {
                                    if (isGenerating || isSending) return@pointerInput
                                    val canRunHoldDictation = dockedMicPermController.isMicPermissionGranted && viewModel != null
                                    val holdThresholdMs = if (canRunHoldDictation) 480L else 520L
                                    awaitEachGesture {
                                        var downSeen = false
                                        while (!downSeen) {
                                            val ev = awaitPointerEvent(PointerEventPass.Initial)
                                            if (ev.changes.any { it.pressed }) {
                                                downSeen = true
                                            }
                                        }
                                        var releasedEarly = false
                                        val quickUp = withTimeoutOrNull(holdThresholdMs) {
                                            while (true) {
                                                val ev = awaitPointerEvent(PointerEventPass.Initial)
                                                if (ev.changes.none { it.pressed }) {
                                                    releasedEarly = true
                                                    break
                                                }
                                            }
                                        }
                                        if (quickUp == null && !releasedEarly) {
                                            if (canRunHoldDictation) {
                                                viewModel?.onManualMicHoldStarted("chat_bottom_mic_button")
                                                while (true) {
                                                    val ev = awaitPointerEvent(PointerEventPass.Initial)
                                                    if (ev.changes.none { it.pressed }) {
                                                        break
                                                    }
                                                }
                                                suppressNextDockedMicClickAfterHold = true
                                                viewModel?.onManualMicHoldReleased("chat_bottom_mic_button", inputText.text)
                                            } else {
                                                suppressNextDockedMicClickAfterHold = true
                                                dockedMicPermController.onMicLongPress()
                                                while (true) {
                                                    val ev = awaitPointerEvent(PointerEventPass.Initial)
                                                    if (ev.changes.none { it.pressed }) {
                                                        break
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                                .testTag("start_voice_button")
                        ) {
                            val showDockedWakeAmbientGlow = (isWakeWordListening || isHandsFreeActive) &&
                                !isSleepMode &&
                                !effectiveInChatMicActive &&
                                !isGenerating &&
                                !isSending
                            val chatThemeColors = LocalChatThemeColors.current
                            val buttonAccent = if (accentColor == null) chatThemeColors.primaryAccent else resolvedAccentColor
                            val buttonOnAccent = if (accentColor == null || resolvedAccentColor == chatThemeColors.primaryAccent) {
                                chatThemeColors.onPrimaryAccent
                            } else {
                                MaterialTheme.colorScheme.onPrimary
                            }
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(42.dp)
                                    .wakeWordListeningAmbientGlow(
                                        enabled = showDockedWakeAmbientGlow,
                                        accentColor = buttonAccent
                                    )
                                    .clip(CircleShape)
                                    .background(buttonAccent)
                                    .border(
                                        width = if (effectiveInChatMicActive) 2.dp else 1.5.dp,
                                        color = if (effectiveInChatMicActive) {
                                            dockedExtendedColors.wakeWordHighlight
                                        } else {
                                            dockedExtendedColors.micHighlightRing
                                        },
                                        shape = CircleShape
                                    )
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Mic,
                                    contentDescription = if (effectiveInChatMicActive) {
                                        "Stop in-chat voice dictation"
                                    } else if (!dockedMicPermController.isMicPermissionGranted) {
                                        "Grant microphone permission"
                                    } else {
                                        "In-chat voice dictation"
                                    },
                                    tint = buttonOnAccent,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }

                        val chatThemeColorsForSend = LocalChatThemeColors.current
                        val sendButtonAccent = if (accentColor == null) chatThemeColorsForSend.primaryAccent else resolvedAccentColor
                        val sendButtonOnAccent = if (accentColor == null || resolvedAccentColor == chatThemeColorsForSend.primaryAccent) {
                            chatThemeColorsForSend.onPrimaryAccent
                        } else {
                            MaterialTheme.colorScheme.onPrimary
                        }
                        val canSend = (inputText.text.isNotBlank() || !stagedPastedTextState.isNullOrBlank() || hasBufferedSpeech || hasStagedPreview) && !isGenerating && !isSending
                        IconButton(
                            onClick = onSend,
                            enabled = canSend,
                            modifier = Modifier
                                .size(48.dp)
                                .clip(CircleShape)
                                .background(if (canSend) sendButtonAccent else MaterialTheme.colorScheme.surfaceVariant)
                                .testTag("send_message_button")
                        ) {
                            if (isGenerating) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.Send,
                                    contentDescription = "Send message",
                                    tint = if (canSend) sendButtonOnAccent else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun HandsFreeListeningPill(
    isActive: Boolean,
    state: HandsFreeVoiceState,
    dictateTrigger: String,
    sendTrigger: String,
    heartbeatTrigger: String,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier
) {
    val infiniteTransition = rememberInfiniteTransition(label = "handsFreePulse")
    val pulseAlpha by infiniteTransition.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(750, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulseAlpha"
    )

    val (bgColor, borderColor, icon, statusTitle, statusSubtext) = when {
        !isActive -> {
            val bg = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
            val border = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f)
            listOf(bg, border, Icons.Default.MicOff, "Hands-Free Standby", "Tap mic to activate voice triggers")
        }
        state == HandsFreeVoiceState.HEARTBEAT_PING -> {
            val bg = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.75f)
            val border = MaterialTheme.colorScheme.secondary
            listOf(bg, border, Icons.Default.Bolt, "Heartbeat Ping", "Ping intercepted & confirmation returned")
        }
        state == HandsFreeVoiceState.TRANSCRIBING -> {
            val bg = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
            val border = MaterialTheme.colorScheme.primary
            listOf(bg, border, Icons.Default.Mic, "Transcribing Voice", "Say \"$sendTrigger\" to dispatch message")
        }
        else -> { // LISTENING
            val bg = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)
            val border = MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
            listOf(
                bg,
                border,
                Icons.Default.Hearing,
                "Listening",
                "Triggers: \"$dictateTrigger\" to type • \"$sendTrigger\" to send • \"$heartbeatTrigger\" to ping"
            )
        }
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("hands_free_listening_pill"),
        shape = RoundedCornerShape(12.dp),
        color = bgColor as Color,
        border = androidx.compose.foundation.BorderStroke(1.dp, borderColor as Color)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(
                            if (isActive) MaterialTheme.colorScheme.primary.copy(alpha = pulseAlpha)
                            else MaterialTheme.colorScheme.outline
                        )
                )
                Spacer(modifier = Modifier.width(8.dp))
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = statusTitle as String,
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                            color = if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .background(
                                    if (isActive) MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)
                                    else MaterialTheme.colorScheme.surfaceVariant
                                )
                                .padding(horizontal = 4.dp, vertical = 1.dp)
                        ) {
                            Text(
                                text = if (isActive) "ACTIVE" else "OFF",
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp, fontWeight = FontWeight.SemiBold),
                                color = if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                            )
                        }
                    }
                    Text(
                        text = statusSubtext as String,
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                }
            }

            IconButton(
                onClick = onToggle,
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(
                        if (isActive) MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)
                        else MaterialTheme.colorScheme.surfaceVariant
                    )
                    .testTag("toggle_hands_free_button")
            ) {
                Icon(
                    imageVector = icon as androidx.compose.ui.graphics.vector.ImageVector,
                    contentDescription = "Toggle Hands-Free Mode",
                    tint = if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

private fun formatFileSize(bytes: Long): String {
    val kb = bytes / 1024.0
    val mb = kb / 1024.0
    return when {
        mb >= 1.0 -> String.format(Locale.getDefault(), "%.1f MB", mb)
        kb >= 1.0 -> String.format(Locale.getDefault(), "%.1f KB", kb)
        else -> "$bytes B"
    }
}
