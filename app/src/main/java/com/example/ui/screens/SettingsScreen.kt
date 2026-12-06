package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Vibration
import com.example.ui.components.gemiLightBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.data.model.ChatSession
import com.example.data.model.WakeWord
import com.example.ui.diagnostics.SettingsFilterCategory
import com.example.ui.diagnostics.SettingsSearchMatcher
import com.example.voice.WakeSensitivityLevel
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Full-screen App & Audio Settings screen (`Screen.Settings`) housing general application,
 * model tier, notification, sync relay, voice output, storage quota, memory buffer,
 * Voice History, and Diagnostics tabs, with a dedicated gateway card linking to
 * [WakeWordSettingsScreen] (`Screen.WakeWordSettings`) where all wake word, sensitivity,
 * routing, command trigger, and mic calibration controls are consolidated.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    chats: List<ChatSession>,
    configuredWakeWords: List<WakeWord>,
    wakeWordSensitivity: Float,
    isListening: Boolean,
    isHandsFreeActive: Boolean,
    isSleepMode: Boolean = false,
    sleepModeReason: String = "",
    audioRmsDb: Float = 0f,
    statusMessage: String = "",
    lastHeardText: String = "",
    dictateTrigger: String = "Dictate",
    sendTrigger: String = "Send",
    heartbeatTrigger: String = "Heartbeat",
    onBack: () -> Unit,
    onSetWakeWordSensitivity: (Float) -> Unit,
    onSetWakeWordSensitivityLevel: (WakeSensitivityLevel) -> Unit = { level ->
        onSetWakeWordSensitivity(level.sensitivityValue)
    },
    onToggleListening: () -> Unit = {},
    onToggleHandsFree: (Boolean) -> Unit = {},
    onExitSleepMode: () -> Unit = {},
    onAddCustomWakeWord: (chatId: Long, phrase: String, sensitivity: Float) -> Unit = { _, _, _ -> },
    onAddCustomWakeWordWithAction: ((chatId: Long, phrase: String, sensitivity: Float, actionType: com.example.util.WakeWordActionType, newChatTitle: String?, starterPrompt: String?) -> Unit)? = null,
    onAddCustomWakeWordWithNewChat: (phrase: String, newChatTitle: String, sensitivity: Float) -> Unit = { _, _, _ -> },
    onUpdateWakeWordPhrase: (id: Long, newPhrase: String) -> Unit = { _, _ -> },
    onUpdateWakeWordActionAndPrompt: ((wakeWordId: Long, phrase: String, actionType: com.example.util.WakeWordActionType, newChatTitle: String?, starterPrompt: String?) -> Unit)? = null,
    onToggleWakeWordEnabled: (id: Long, enabled: Boolean) -> Unit = { _, _ -> },
    onDeleteWakeWord: (id: Long) -> Unit = {},
    onSetIndividualWakeWordSensitivity: (id: Long, sensitivity: Float) -> Unit = { _, _ -> },
    onReassignWakeWordToChat: (wakeWordId: Long, targetChatId: Long) -> Unit = { _, _ -> },
    onUpdateChatSessionWakeWord: (ChatSession, String) -> Unit = { _, _ -> },
    onUpdateDictateTrigger: (String) -> Unit = {},
    onUpdateSendTrigger: (String) -> Unit = {},
    onUpdateHeartbeatTrigger: (String) -> Unit = {},
    onResetTriggersToDefaults: () -> Unit = {},
    onOpenWakeWordStudio: () -> Unit = {},
    onOpenWakeWordSettings: () -> Unit = {},
    onOpenVoiceBookmarks: () -> Unit = {},
    voiceBookmarkCount: Int? = null,
    onOpenNeuralVoicesSettings: () -> Unit = {},
    onOpenCustomDictationSettings: () -> Unit = {},
    onOpenHapticManager: () -> Unit = {},
    onOpenAdaptiveHapticCalibration: () -> Unit = {},
    onOpenAnalyticsDashboard: () -> Unit = {},
    onTriggerCloudSyncNow: () -> Unit = {},
    onRetriggerVoiceCommand: (com.example.analytics.CommandHistoryRecord) -> Unit = {},
    onOpenDiagnosticLog: () -> Unit = {},
    onOpenChat: (Long) -> Unit = {},
    onSetDefaultWakeChat: (Long) -> Unit = {},
    onCreateNewWakeTargetChat: (title: String, wakePhrase: String) -> Unit = { _, _ -> },
    sessionStatisticsState: com.example.ui.SessionStatisticsUiState? = null,
    onSaveBackupToDevice: (com.example.util.BackupExportFormat) -> Unit = {},
    onShareBackupFile: (com.example.util.BackupExportFormat) -> Unit = {},
    relayServerState: com.example.bridge.RelayServerState? = null,
    onToggleRelayServer: (Boolean) -> Unit = {},
    onRotateRelaySessionToken: () -> Unit = {},
    onCopyRelaySessionToken: (String) -> Unit = {},
    onForceResetAndClearHygiene: () -> Unit = {},
    lastHygieneResetMessage: String? = null,
    favoriteChatIds: Set<Long> = emptySet(),
    onToggleFavoriteChat: (Long) -> Unit = {},
    contextualRoutingEnabled: Boolean = true,
    onToggleContextualRouting: (Boolean) -> Unit = {},
    promptFavoritesOnWake: Boolean = false,
    onTogglePromptFavoritesOnWake: (Boolean) -> Unit = {},
    allSamples: List<com.example.data.model.WakeWordSample> = emptyList(),
    activeRecordingSlot: Int? = null,
    recordingDurationMs: Long = 0L,
    currentlyPlayingPath: String? = null,
    onStartSnippetRecording: (chatId: Long, slotIndex: Int) -> Unit = { _, _ -> },
    onStopSnippetRecording: (chatId: Long, slotIndex: Int) -> Unit = { _, _ -> },
    onPlaySnippetPreview: (String) -> Unit = {},
    onStopSnippetPreview: () -> Unit = {},
    onDeleteSampleById: (chatId: Long, sampleId: Long, filePath: String) -> Unit = { _, _, _ -> },
    voiceEngineMode: com.example.voice.VoiceEngineMode = com.example.voice.VoiceEngineMode.GEMINI_ORION,
    onSetVoiceEngineMode: (com.example.voice.VoiceEngineMode) -> Unit = {},
    masterVolume: Float = 1.0f,
    onSetMasterVolume: (Float) -> Unit = {},
    assistantVoiceEnabled: Boolean = true,
    onToggleAssistantVoice: (Boolean) -> Unit = {},
    assistantVoiceVolume: Float = 1.0f,
    onSetAssistantVoiceVolume: (Float) -> Unit = {},
    autoStopLimitSec: Int = 3,
    onSetAutoStopLimit: (Int) -> Unit = {},
    defaultPersistenceEnabled: Boolean = true,
    onToggleDefaultPersistence: (Boolean) -> Unit = {},
    preserveCacheAcrossSessions: Boolean = true,
    onTogglePreserveCacheAcrossSessions: (Boolean) -> Unit = {},
    bufferMetrics: com.example.cache.BufferMetrics = com.example.cache.BufferMetrics(),
    userTurnBufferLimit: Int? = null,
    onSetUserTurnBufferLimit: ((Int) -> Unit)? = null,
    maxBufferTurns: Int? = null,
    onSetMaxBufferTurns: ((Int) -> Unit)? = null,
    onClearActiveInMemoryBuffer: () -> Unit = {},
    onFlushRamAndDiskBuffer: () -> Unit = onClearActiveInMemoryBuffer,
    onPurgeStagedDiskCache: () -> Unit = onForceResetAndClearHygiene,
    onCreateGeneralLogFile: (() -> String)? = null,
    lowPowerModeEnabled: Boolean? = null,
    onToggleLowPowerMode: ((Boolean) -> Unit)? = null,
    batteryDrainEstimate: com.example.util.BatteryDrainEstimate? = null,
    offlineQuestQueueingEnabled: Boolean? = null,
    onToggleOfflineQuestQueueing: ((Boolean) -> Unit)? = null,
    pendingOfflineSyncCount: Int = 0,
    savedCustomWakeWordPhrase: String? = null,
    onSaveCustomWakeWordToPrefs: ((String) -> Unit)? = null,
    onResetCustomWakeWordInPrefs: (() -> Unit)? = null,
    onSimulateWakeWordDiagnostic: ((String) -> com.example.voice.WakeWordSimulationDiagnosticReport)? = null,
    screenOffBatterySaverEnabled: Boolean? = null,
    onToggleScreenOffBatterySaver: ((Boolean) -> Unit)? = null,
    activeWakeWordPollingIntervalMs: Long? = null,
    cloudBackupChats: List<com.example.data.firebase.FirestoreChatDoc> = emptyList(),
    onSelectFirestoreWakeChat: (com.example.data.firebase.FirestoreChatDoc) -> Unit = {},
    predefinedWakeWords: List<String> = com.example.voice.LocalKeywordSpotterEngine.PREDEFINED_WAKE_WORDS,
    onSelectPredefinedWakeWord: (String) -> Unit = {},
    isTrainingCustomWakeTemplate: Boolean = false,
    customWakeTemplateStatusMessage: String? = null,
    onTrainCustomWakeWordTemplate: (String) -> Unit = {},
    defaultWakeRoutingMode: com.example.util.DefaultWakeChatRoutingMode = com.example.util.DefaultWakeChatRoutingMode.LAST_ACTIVE_CHAT,
    onSetDefaultWakeRoutingMode: (com.example.util.DefaultWakeChatRoutingMode) -> Unit = {},
    designatedWakeFavoriteChatId: Long? = null,
    onSetDesignatedWakeFavoriteChatId: (Long?) -> Unit = {},
    locationPermissionState: com.example.voice.PermissionGuard.LocationPermissionState = com.example.voice.PermissionGuard.LocationPermissionState.DENIED,
    onRequestLocationPermissions: () -> Unit = {},
    isWorkspaceConnected: Boolean = false,
    onConnectGoogleWorkspace: () -> Unit = {},
    geminiModelTier: com.example.util.GeminiModelTier? = null,
    onSetGeminiModelTier: ((com.example.util.GeminiModelTier) -> Unit)? = null,
    geminiProcessingMode: com.example.util.GeminiProcessingMode? = null,
    onSetGeminiProcessingMode: ((com.example.util.GeminiProcessingMode) -> Unit)? = null,
    voiceInteractionEntries: List<com.example.voice.VoiceInteractionLogEntry>? = null,
    wakeWordLogs: List<com.example.voice.WakeWordLogEntry> = emptyList(),
    onClearVoiceHistory: (() -> Unit)? = null,
    dictationSilenceThresholdSec: Int? = null,
    onSetDictationSilenceThresholdSec: ((Int) -> Unit)? = null,
    autoSendAfterManualMicDictation: Boolean? = null,
    onToggleAutoSendAfterManualMicDictation: ((Boolean) -> Unit)? = null,
    initialTab: com.example.ui.components.SettingsSectionTab = com.example.ui.components.SettingsSectionTab.GENERAL_SETTINGS,
    onSelectedTabChanged: (com.example.ui.components.SettingsSectionTab) -> Unit = {},
    appTheme: com.example.ui.theme.AppTheme? = null,
    onSetAppTheme: ((com.example.ui.theme.AppTheme) -> Unit)? = null,
    colorPalette: com.example.ui.theme.AppColorPalette? = null,
    onSetColorPalette: ((com.example.ui.theme.AppColorPalette) -> Unit)? = null,
    voiceActivityState: com.example.voice.VoiceActivityIndicatorState? = null,
    onToggleActivityListening: (() -> Unit)? = null,
    onCancelPendingActivityConfirmation: () -> Unit = {},
    keywordDictionaryRules: List<com.example.voice.KeywordDictionaryRule>? = null,
    keywordDictionaryLogs: List<com.example.voice.KeywordDictionaryLogEntry>? = null,
    keywordDictionaryStats: com.example.util.KeywordDictionaryStatsSnapshot? = null,
    onUpsertKeywordRule: ((com.example.voice.KeywordDictionaryRule) -> Unit)? = null,
    onDeleteKeywordRule: ((String) -> Unit)? = null,
    onToggleKeywordRuleEnabled: ((String, Boolean) -> Unit)? = null,
    onInstallKeywordPresets: (() -> Unit)? = null,
    onEvaluateKeywordDryRun: ((String) -> com.example.voice.KeywordDictionaryEvaluationResult)? = null,
    onClearKeywordLogs: (() -> Unit)? = null,
    onSaveCustomWakeWordAssociation: ((phrase: String, targetChatId: Long?) -> Unit)? = null,
    notifyActiveChatReplies: Boolean? = null,
    onToggleNotifyActiveChatReplies: ((Boolean) -> Unit)? = null,
    permissionsResetCount: Int = 0,
    onResetPermissions: (() -> Unit)? = null,
    onRetriggerWakeEvent: ((com.example.voice.VoiceInteractionLogEntry) -> Unit)? = null,
    onReplayVoiceGestureTutorial: (() -> Unit)? = null,
    wakeSensitivityConfig: com.example.voice.WakeSensitivityConfig? = null,
    onToggleAiAutoSensitivity: ((Boolean) -> Unit)? = null,
    onSensitivitySliderChanged: ((Float) -> Unit)? = null,
    onResetAiSensitivityBias: (() -> Unit)? = null,
    onRunAiSensitivityCalibrationNow: (() -> Unit)? = null,
    onFactoryResetSettings: (suspend () -> Unit)? = null,
    onAfterFactoryResetSettings: () -> Unit = {}
) {
    BackHandler { onBack() }

    val context = LocalContext.current
    LaunchedEffect(context) {
        com.example.util.AppSettingsManager.ensureInitialized(context)
        com.example.haptics.HapticLightPreferenceRepository.ensureInitialized(context)
        com.example.voice.CustomDictationManager.ensureLoaded(context)
        com.example.util.KeywordDictionaryLogManager.ensureInitialized(context)
    }
    val globalGeminiModelTier by com.example.util.AppSettingsManager.geminiModelTier.collectAsState()
    val effectiveGeminiModelTier = geminiModelTier ?: globalGeminiModelTier
    val globalGeminiProcessingMode by com.example.util.AppSettingsManager.geminiProcessingMode.collectAsState()
    val effectiveGeminiProcessingMode = geminiProcessingMode ?: globalGeminiProcessingMode
    val globalMaxBufferTurns by com.example.util.AppSettingsManager.maxBufferTurnsState.collectAsState()
    val dataStoreMaxBufferTurnsFlow = remember(context) {
        com.example.util.AppSettingsManager.observeMaxBufferTurns(context)
    }
    val dataStoreMaxBufferTurns by dataStoreMaxBufferTurnsFlow.collectAsState(initial = globalMaxBufferTurns)
    val effectiveMaxBufferTurns = (
        maxBufferTurns
            ?: userTurnBufferLimit?.takeIf { it >= com.example.cache.ChatMemoryBufferManager.MIN_BUFFER_TURNS }
            ?: dataStoreMaxBufferTurns.takeIf { it > 0 }
            ?: bufferMetrics.maxBufferTurns.takeIf { it > 0 }
            ?: globalMaxBufferTurns
        ).coerceIn(
        com.example.cache.ChatMemoryBufferManager.MIN_BUFFER_TURNS,
        com.example.cache.ChatMemoryBufferManager.MAX_BUFFER_TURNS
    )
    val effectiveLowWatermark = com.example.cache.ChatMemoryBufferManager.resolveLowWatermarkForCeiling(effectiveMaxBufferTurns)
    val effectiveHighWatermark = com.example.cache.ChatMemoryBufferManager.resolveHighWatermarkForCeiling(effectiveMaxBufferTurns)
    val globalLowPowerMode by com.example.util.AppSettingsManager.lowPowerModeEnabled.collectAsState()
    val effectiveLowPowerMode = lowPowerModeEnabled ?: globalLowPowerMode
    val globalOfflineQueueing by com.example.util.AppSettingsManager.offlineQuestQueueingEnabled.collectAsState()
    val effectiveOfflineQueueing = offlineQuestQueueingEnabled ?: globalOfflineQueueing
    val globalScreenOffBatterySaver by com.example.util.AppSettingsManager.screenOffBatterySaverEnabled.collectAsState()
    val dataStoreScreenOffBatterySaverFlow = remember(context) {
        com.example.util.WakeWordDataStoreManager.observeScreenOffBatterySaver(context)
    }
    val dataStoreScreenOffBatterySaver by dataStoreScreenOffBatterySaverFlow.collectAsState(
        initial = globalScreenOffBatterySaver
    )
    val effectiveScreenOffBatterySaver = screenOffBatterySaverEnabled ?: (globalScreenOffBatterySaver || dataStoreScreenOffBatterySaver)
    val globalActivePollingIntervalMs by com.example.voice.WakeWordVoiceService.activeWakeWordPollingIntervalMs.collectAsState()
    val isDeviceScreenInteractive by com.example.voice.WakeWordVoiceService.isDeviceScreenInteractive.collectAsState()
    val effectivePollingIntervalMs = activeWakeWordPollingIntervalMs
        ?: com.example.voice.WakeWordVoiceService.resolveEffectivePollingIntervalMs(
            batterySaverEnabled = effectiveScreenOffBatterySaver,
            isScreenInteractive = isDeviceScreenInteractive
        ).takeIf { it > 0L }
        ?: globalActivePollingIntervalMs
    val globalCustomWakeWord by com.example.util.AppSettingsManager.customWakeWordPhrase.collectAsState()
    val dataStoreWakeConfigFlow = remember(context) {
        com.example.util.WakeWordDataStoreManager.observeCustomWakeWordConfig(context)
    }
    val dataStoreWakeConfig by dataStoreWakeConfigFlow.collectAsState(
        initial = com.example.util.WakeWordDataStoreManager.customWakeWordConfigState.value
    )
    val dataStoreCustomWakeWord = dataStoreWakeConfig.phrase
    val effectiveSavedCustomWakeWord = savedCustomWakeWordPhrase ?: dataStoreCustomWakeWord
    val globalTargetChatId by com.example.util.AppSettingsManager.customWakeWordTargetChatId.collectAsState()
    val effectiveSavedWakeTargetChatId = dataStoreWakeConfig.targetChatId ?: globalTargetChatId
    val dataStoreSensitivityFlow = remember(context) {
        com.example.util.WakeWordDataStoreManager.observeWakeWordSensitivity(context)
    }
    val dataStoreWakeWordSensitivity by dataStoreSensitivityFlow.collectAsState(
        initial = wakeWordSensitivity.coerceIn(0.50f, 0.98f)
    )
    val dataStoreSensitivityConfigFlow = remember(context) {
        com.example.util.WakeWordDataStoreManager.observeWakeSensitivityConfig(context)
    }
    val observedSensitivityConfig by dataStoreSensitivityConfigFlow.collectAsState(
        initial = com.example.util.WakeWordDataStoreManager.wakeSensitivityConfigState.value
    )
    val effectiveSensitivityConfig = wakeSensitivityConfig ?: observedSensitivityConfig
    val acousticVaultState by com.example.profile.AcousticProfileVaultManager.activeVault.collectAsState()
    val isDeveloperAcousticSlot =
        acousticVaultState.activeSlot == com.example.profile.AcousticProfileSlot.DEVELOPER
    val effectiveResolvedSensitivity =
        effectiveSensitivityConfig.resolveEffectiveThreshold(isDeveloperAcousticSlot)
    val latestServiceSimReport by com.example.voice.WakeWordVoiceService.lastSimulationDiagnosticReport.collectAsState()
    var localSimulationReport by remember {
        mutableStateOf<com.example.voice.WakeWordSimulationDiagnosticReport?>(null)
    }
    val activeSimulationReport = localSimulationReport ?: latestServiceSimReport
    val coroutineScope = rememberCoroutineScope()
    val sensitivityWizardFlow = remember(context) {
        com.example.util.WakeWordDataStoreManager.observeSensitivityWizardState(context)
    }
    val sensitivityWizardPersisted by sensitivityWizardFlow.collectAsState(
        initial = com.example.util.WakeWordDataStoreManager.sensitivityWizardPersistedState.value
    )
    val localStudioStorageLimitFlow = remember(context) {
        com.example.util.AppSettingsManager.observeLocalStudioStorageLimitMb(context)
    }
    val currentStudioStorageLimitMb by localStudioStorageLimitFlow.collectAsStateWithLifecycle(
        initialValue = com.example.util.AppSettingsManager.getLocalStudioStorageLimitMb(context)
    )
    val studioWifiOnlyOffloadFlow = remember(context) {
        com.example.util.AppSettingsManager.observeStudioDriveUploadWifiOnly(context)
    }
    val studioWifiOnlyOffload by studioWifiOnlyOffloadFlow.collectAsStateWithLifecycle(
        initialValue = com.example.util.AppSettingsManager.isStudioDriveUploadWifiOnly(context)
    )
    var studioStorageRefreshTick by remember { mutableIntStateOf(0) }
    val studioStorageBreakdown by produceState<com.example.util.StudioStorageBreakdown?>(
        initialValue = null,
        key1 = currentStudioStorageLimitMb,
        key2 = studioStorageRefreshTick
    ) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                com.example.util.LocalStorageQuotaMonitor(
                    context = context,
                    limitMb = currentStudioStorageLimitMb
                ).getUsageBreakdown()
            }.getOrNull()
        }
    }
    val resolvedBatteryEstimate = remember(effectiveLowPowerMode, batteryDrainEstimate) {
        batteryDrainEstimate ?: runCatching {
            com.example.util.AppSettingsManager.calculateEstimatedBatteryRemaining(
                context = context,
                lowPowerModeEnabled = effectiveLowPowerMode
            )
        }.getOrElse {
            com.example.util.BatteryDrainEstimate(
                batteryPercent = 100,
                remainingChargeMah = 4500f,
                currentDrainMa = 180f,
                activeWakeDrainMa = 180f,
                lowPowerDrainMa = 120f,
                estimatedHoursRemaining = 24f,
                bonusHoursSaved = 6f,
                lowPowerModeEnabled = effectiveLowPowerMode,
                formattedLabel = "~24.0h remaining"
            )
        }
    }
    var generalLogPreviewText by remember { mutableStateOf<String?>(null) }

    val buildGeneralLogPayload: () -> String = {
        onCreateGeneralLogFile?.invoke()?.takeIf { it.isNotBlank() } ?: buildString {
            val nowFormatted = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
                .format(java.util.Date(System.currentTimeMillis()))
            val audioPermGranted = androidx.core.content.ContextCompat.checkSelfPermission(
                context,
                android.Manifest.permission.RECORD_AUDIO
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
            val cameraPermGranted = androidx.core.content.ContextCompat.checkSelfPermission(
                context,
                android.Manifest.permission.CAMERA
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
            appendLine("=== GEMINI WAKE GENERAL SESSION DIAGNOSTIC LOG FILE ===")
            appendLine("Log Generated: $nowFormatted")
            appendLine("Active Chats: ${chats.size} | Configured Wake Words: ${configuredWakeWords.size}")
            appendLine("Voice Engine: ${voiceEngineMode.displayName} | Sensitivity: ${(wakeWordSensitivity * 100).toInt()}%")
            appendLine("Memory Buffer: Hot RAM=${bufferMetrics.hotMemoryCount}/${bufferMetrics.hotBufferSizeLimit} | Total Disk=${bufferMetrics.totalDiskCount}")
            appendLine()
            appendLine("--- 1. NETWORK & CONNECTIVITY STATE ---")
            appendLine("Local Sync Relay: ${relayServerState?.bindHost ?: "127.0.0.1"}:${relayServerState?.port ?: 8765} | Running=${relayServerState?.isRunning == true}")
            appendLine("Relay Status: ${relayServerState?.statusText ?: "Standby"}")
            appendLine()
            appendLine("--- 2. PERMISSION & AUDIO FOCUS STATES ---")
            appendLine("RECORD_AUDIO Permission: ${if (audioPermGranted) "GRANTED" else "DENIED"}")
            appendLine("CAMERA Permission: ${if (cameraPermGranted) "GRANTED" else "DENIED"}")
            val effectiveRadarActive = isHandsFreeActive && !isSleepMode && isListening
            appendLine("Hands-Free Radar Active: $effectiveRadarActive (Toggle=$isHandsFreeActive) | Mic Listening: $isListening | Sleep Mode: $isSleepMode")
            appendLine()
            appendLine("--- 3. RECENT ERROR LOGS & WARNINGS ---")
            appendLine("Status Message: ${statusMessage.ifBlank { "Normal" }}")
            appendLine("Last Recognized Transcript: \"${lastHeardText.ifBlank { "None" }}\"")
            appendLine("Haptic Confirmations Triggered: ${com.example.voice.AudioCommandSanitizer.hapticTriggerCount} | Last Pattern: ${com.example.voice.AudioCommandSanitizer.lastHapticPattern?.name ?: "NONE"}")
        }
    }

    val handleCreateGeneralLogFile: () -> Unit = {
        val generatedLog = buildGeneralLogPayload()
        com.example.util.ClipboardHelper.copyPlainText(
            context = context,
            label = "Gemini Wake General Session Log",
            text = generatedLog,
            toastMessage = "General session log copied to clipboard!"
        )
        generalLogPreviewText = generatedLog
    }

    val logText = generalLogPreviewText
    if (logText != null) {
        AlertDialog(
            onDismissRequest = { generalLogPreviewText = null },
            modifier = Modifier.testTag("settings_general_log_preview_dialog"),
            title = {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "General Session Diagnostic Log",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )
                    Text(
                        text = "Copied to clipboard • Network, permissions & session error telemetry",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            },
            text = {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings_general_log_copy_box")
                ) {
                    SelectionContainer {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 300.dp)
                                .padding(12.dp)
                        ) {
                            item {
                                Text(
                                    text = logText,
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontFamily = FontFamily.Monospace
                                    ),
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        com.example.util.ClipboardHelper.copyPlainText(
                            context = context,
                            label = "Gemini Wake General Session Log",
                            text = logText,
                            toastMessage = "General session log copied to clipboard!"
                        )
                    },
                    modifier = Modifier.testTag("settings_general_log_copy_button")
                ) {
                    Text("Copy to Clipboard")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { generalLogPreviewText = null },
                    modifier = Modifier.testTag("settings_general_log_close_button")
                ) {
                    Text("Close")
                }
            }
        )
    }

    val clampedGlobalSensitivity = effectiveResolvedSensitivity.coerceIn(0.50f, 0.98f)
    var localGlobalSensitivity by remember(clampedGlobalSensitivity) {
        mutableFloatStateOf(clampedGlobalSensitivity)
    }
    LaunchedEffect(effectiveResolvedSensitivity, dataStoreWakeWordSensitivity) {
        val coerced = effectiveResolvedSensitivity.coerceIn(0.50f, 0.98f)
        if (kotlin.math.abs(localGlobalSensitivity - coerced) > 0.001f) {
            localGlobalSensitivity = coerced
        }
    }

    var selectedSettingsTab by rememberSaveable {
        mutableStateOf(initialTab)
    }
    var lastSyncedInitialTab by remember { mutableStateOf(initialTab) }
    LaunchedEffect(initialTab) {
        if (initialTab != lastSyncedInitialTab) {
            lastSyncedInitialTab = initialTab
            selectedSettingsTab = initialTab
        }
    }
    val selectSettingsTab: (com.example.ui.components.SettingsSectionTab) -> Unit = { nextTab ->
        selectedSettingsTab = nextTab
        onSelectedTabChanged(nextTab)
    }

    var settingsSearchQuery by rememberSaveable { mutableStateOf("") }
    var selectedFilterCategory by rememberSaveable { mutableStateOf(SettingsFilterCategory.ALL) }
    val resetSettingsSearchAndCategory: () -> Unit = {
        settingsSearchQuery = ""
        selectedFilterCategory = SettingsFilterCategory.ALL
    }
    val drawerActions = com.example.ui.components.LocalGlobalDrawerActions.current
    val currentNotificationMode by com.example.util.AppSettingsManager.notificationDeliveryMode.collectAsState()
    val currentDazzlerEnabled by com.example.util.AppSettingsManager.chatResponseDazzlerEnabled.collectAsState()
    val currentDazzlerIntensity by com.example.util.AppSettingsManager.chatResponseDazzlerIntensity.collectAsState()
    val currentDazzlerHapticEnabled by com.example.util.AppSettingsManager.chatResponseDazzlerHapticEnabled.collectAsState()
    val voiceResponseDelayMs by com.example.util.AppSettingsManager.voiceResponseDelayMs.collectAsState()
    val quietModeEnabled by com.example.util.AppSettingsManager.quietModeEnabled.collectAsState()
    val persistedColorPalette by com.example.util.AppSettingsManager.appColorPalette.collectAsState()
    val persistedGlobalTheme by com.example.util.AppSettingsManager.globalAppTheme.collectAsState()
    val effectiveColorPalette = colorPalette ?: persistedColorPalette
    val effectiveAppTheme = appTheme ?: persistedGlobalTheme
    val extendedColors = com.example.ui.theme.LocalGemiExtendedColors.current

    val view = androidx.compose.ui.platform.LocalView.current

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(
                        onClick = {
                            com.example.haptics.HapticFeedbackManager.triggerUiGestureTick(
                                context = context,
                                constantKind = com.example.haptics.HapticConstantKind.CLOCK_TICK,
                                triggerLabel = "Settings Back Navigation",
                                view = view
                            )
                            onBack()
                        },
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("settings_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back"
                        )
                    }
                },
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.Settings,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column {
                            Text(
                                text = stringResource(R.string.settings_general_title),
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = stringResource(R.string.settings_general_subtitle),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                },
                actions = {
                    com.example.ui.components.TopBarClockTrackerDrawerButton()
                    IconButton(
                        onClick = {
                            if (selectedSettingsTab != com.example.ui.components.SettingsSectionTab.DIAGNOSTICS) {
                                selectSettingsTab(com.example.ui.components.SettingsSectionTab.DIAGNOSTICS)
                            } else {
                                onOpenDiagnosticLog()
                            }
                        },
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("settings_open_diagnostics_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.BugReport,
                            contentDescription = "Open Diagnostics & Log Settings",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                    TextButton(
                        onClick = onOpenWakeWordStudio,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("settings_open_studio_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.GraphicEq,
                            contentDescription = "Open Voice Studio",
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Voice Studio", style = MaterialTheme.typography.labelMedium)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                )
            )
        }
    ) { innerPadding ->
        val globalVoiceInteractionEntries by com.example.voice.WakeWordRoutingEngine.voiceInteractionHistory.collectAsState()
        val effectiveVoiceInteractionEntries = voiceInteractionEntries ?: globalVoiceInteractionEntries
        val lastTenWakeAuditEntries = remember(effectiveVoiceInteractionEntries, wakeWordLogs, chats) {
            runCatching {
                com.example.voice.WakeWordRoutingEngine.getLastTenWakeWordAuditLogs(
                    interactionEntries = effectiveVoiceInteractionEntries,
                    fallbackWakeWordLogs = wakeWordLogs,
                    availableChats = chats
                )
            }.getOrDefault(emptyList())
        }

        androidx.compose.foundation.layout.BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            val isCompactLandscape = com.example.ui.components.isCompactPhoneLandscape(maxWidth, maxHeight)
            val renderSearchInGeneralScroll = isCompactLandscape &&
                selectedSettingsTab == com.example.ui.components.SettingsSectionTab.GENERAL_SETTINGS

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 760.dp)
            ) {
                com.example.ui.components.SettingsTopTabSelector(
                    selectedTab = selectedSettingsTab,
                    voiceHistoryCount = lastTenWakeAuditEntries.size,
                    onSelectTab = selectSettingsTab
                )

                if (!renderSearchInGeneralScroll) {
                    SettingsSearchAndCategoryFilterBar(
                        searchQuery = settingsSearchQuery,
                        onSearchQueryChange = { settingsSearchQuery = it },
                        selectedCategory = selectedFilterCategory,
                        onSelectCategory = { selectedFilterCategory = it }
                    )
                }

                val configuredWakeWordsExtra = remember(
                    configuredWakeWords,
                    chats,
                    effectiveSavedCustomWakeWord,
                    dictateTrigger,
                    sendTrigger,
                    heartbeatTrigger
                ) {
                    (
                        listOf(effectiveSavedCustomWakeWord, dictateTrigger, sendTrigger, heartbeatTrigger) +
                            configuredWakeWords.map { it.phrase } +
                            chats.map { "${it.wakeWord} ${it.title}" }
                        ).joinToString(" ")
                }
                val matchesGeneral: (String, String) -> Boolean = { cardId, extra ->
                    SettingsSearchMatcher.matchesCard(
                        cardId = cardId,
                        query = settingsSearchQuery,
                        selectedCategory = selectedFilterCategory,
                        extraDynamicText = extra
                    )
                }
                val anyGeneralCardVisible = remember(
                    settingsSearchQuery,
                    selectedFilterCategory,
                    isSleepMode,
                    configuredWakeWordsExtra,
                    currentNotificationMode,
                    effectiveSavedCustomWakeWord
                ) {
                    SettingsSearchMatcher.matchesAnyGeneralCard(
                        query = settingsSearchQuery,
                        selectedCategory = selectedFilterCategory,
                        hasSleepBanner = isSleepMode
                    ) || SettingsSearchMatcher.matchesCard(
                        cardId = "wake_word_gateway",
                        query = settingsSearchQuery,
                        selectedCategory = selectedFilterCategory,
                        extraDynamicText = configuredWakeWordsExtra
                    )
                }

                when (selectedSettingsTab) {
                    com.example.ui.components.SettingsSectionTab.DEVICE_PROFILE -> {
                        com.example.ui.components.DeviceProfileSettingsTabContent(
                            isVoicePipelineBusy = { isHandsFreeActive && !isSleepMode },
                            onRequestInteractiveSignInRefresh = {
                                coroutineScope.launch {
                                    runCatching { com.example.ui.auth.GoogleAuthManager.onGoogleSignInClicked(context) }
                                    com.example.profile.HardwareProfileOptimizerAndSyncManager.runInstallOrLoginSyncCheckup(
                                        context = context,
                                        forceIdTokenRefresh = true
                                    )
                                }
                            },
                            modifier = Modifier.weight(1f)
                        )
                    }

                    com.example.ui.components.SettingsSectionTab.VOICE_HISTORY -> {
                        com.example.ui.components.SettingsVoiceHistoryTabContent(
                            voiceInteractionEntries = effectiveVoiceInteractionEntries,
                            fallbackWakeWordLogs = wakeWordLogs,
                            availableChats = chats,
                            onOpenChat = onOpenChat,
                            onRetriggerWakeEvent = onRetriggerWakeEvent,
                            onClearVoiceHistory = {
                                if (onClearVoiceHistory != null) {
                                    onClearVoiceHistory()
                                } else {
                                    com.example.voice.WakeWordRoutingEngine.clearVoiceInteractionHistory(context)
                                }
                            },
                            configuredWakeWords = configuredWakeWords,
                            wakeWordSensitivity = localGlobalSensitivity,
                            isHandsFreeActive = isHandsFreeActive,
                            isSleepMode = isSleepMode,
                            globalSearchQuery = settingsSearchQuery,
                            selectedCategory = selectedFilterCategory,
                            onResetGlobalFilter = resetSettingsSearchAndCategory,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    com.example.ui.components.SettingsSectionTab.DIAGNOSTICS -> {
                        com.example.ui.components.SettingsDiagnosticsTabContent(
                            sessionStatisticsState = sessionStatisticsState,
                            onOpenDiagnosticLog = onOpenDiagnosticLog,
                            onCreateGeneralLogFile = handleCreateGeneralLogFile,
                            onBuildGeneralLogText = buildGeneralLogPayload,
                            onSaveBackupToDevice = onSaveBackupToDevice,
                            onShareBackupFile = onShareBackupFile,
                            onOpenVoiceHistoryTab = {
                                selectSettingsTab(com.example.ui.components.SettingsSectionTab.VOICE_HISTORY)
                            },
                            onRetriggerVoiceCommand = onRetriggerVoiceCommand,
                            onSimulateWakeWordFlow = {
                                val report = onSimulateWakeWordDiagnostic?.invoke(effectiveSavedCustomWakeWord)
                                    ?: com.example.voice.WakeWordVoiceService.simulateWakeWordDetectionFlow(
                                        context = context,
                                        wakePhraseOverride = effectiveSavedCustomWakeWord,
                                        configuredWakeWords = configuredWakeWords,
                                        sensitivityOverride = clampedGlobalSensitivity,
                                        dispatchToDetectionCallbacks = false
                                    )
                                localSimulationReport = report
                            },
                            activeSimulationReport = activeSimulationReport,
                            availableChats = chats,
                            onFactoryResetSettings = onFactoryResetSettings,
                            onAfterFactoryResetSettings = onAfterFactoryResetSettings,
                            globalSearchQuery = settingsSearchQuery,
                            selectedCategory = selectedFilterCategory,
                            onResetGlobalFilter = resetSettingsSearchAndCategory,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    com.example.ui.components.SettingsSectionTab.KEYWORD_DICTIONARY -> {
                        val fallbackRules by com.example.util.AppSettingsManager.keywordDictionaryRules.collectAsState()
                        val fallbackLogs by com.example.util.KeywordDictionaryLogManager.logEntries.collectAsState()
                        val fallbackStats by com.example.util.KeywordDictionaryLogManager.statsSnapshot.collectAsState()
                        val effectiveRules = keywordDictionaryRules ?: fallbackRules
                        val effectiveLogs = keywordDictionaryLogs ?: fallbackLogs
                        val effectiveStats = keywordDictionaryStats ?: fallbackStats
                        com.example.ui.components.SettingsKeywordDictionaryTabContent(
                            rules = effectiveRules,
                            availableChats = chats,
                            logEntries = effectiveLogs,
                            statsSnapshot = effectiveStats,
                            onUpsertRule = { rule ->
                                if (onUpsertKeywordRule != null) {
                                    onUpsertKeywordRule(rule)
                                } else {
                                    com.example.util.AppSettingsManager.upsertKeywordDictionaryRule(context, rule)
                                }
                            },
                            onDeleteRule = { id ->
                                if (onDeleteKeywordRule != null) {
                                    onDeleteKeywordRule(id)
                                } else {
                                    com.example.util.AppSettingsManager.deleteKeywordDictionaryRule(context, id)
                                }
                            },
                            onToggleRuleEnabled = { id, enabled ->
                                if (onToggleKeywordRuleEnabled != null) {
                                    onToggleKeywordRuleEnabled(id, enabled)
                                } else {
                                    com.example.util.AppSettingsManager.toggleKeywordDictionaryRuleEnabled(context, id, enabled)
                                }
                            },
                            onInstallPresets = {
                                if (onInstallKeywordPresets != null) {
                                    onInstallKeywordPresets()
                                } else {
                                    com.example.util.AppSettingsManager.installDefaultKeywordDictionaryPresets(context)
                                }
                            },
                            onEvaluateDryRun = { spoken ->
                                if (onEvaluateKeywordDryRun != null) {
                                    onEvaluateKeywordDryRun(spoken)
                                } else {
                                    val res = com.example.voice.KeywordDictionaryEngine.evaluateSpokenInput(
                                        spokenTranscript = spoken,
                                        rules = effectiveRules,
                                        availableChatIds = chats.map { it.id }.toSet().takeIf { it.isNotEmpty() }
                                    )
                                    com.example.util.KeywordDictionaryLogManager.recordEvaluation(context, res.logEntry)
                                    res
                                }
                            },
                            onClearLogs = {
                                if (onClearKeywordLogs != null) {
                                    onClearKeywordLogs()
                                } else {
                                    com.example.util.KeywordDictionaryLogManager.clearLogs(context)
                                }
                            },
                            onOpenWakeWordSettings = onOpenWakeWordSettings,
                            onOpenChat = onOpenChat,
                            onOpenVoiceBookmarks = onOpenVoiceBookmarks,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    com.example.ui.components.SettingsSectionTab.GENERAL_SETTINGS -> LazyColumn(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .testTag("settings_lazy_column"),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        if (renderSearchInGeneralScroll) {
                            item(key = "general_settings_landscape_search_header") {
                                SettingsSearchAndCategoryFilterBar(
                                    searchQuery = settingsSearchQuery,
                                    onSearchQueryChange = { settingsSearchQuery = it },
                                    selectedCategory = selectedFilterCategory,
                                    onSelectCategory = { selectedFilterCategory = it }
                                )
                            }
                        }
                        if (!anyGeneralCardVisible) {
                            item(key = "general_settings_search_empty_state") {
                                SettingsSearchEmptyResetCard(
                                    searchQuery = settingsSearchQuery,
                                    selectedCategory = selectedFilterCategory,
                                    onReset = resetSettingsSearchAndCategory
                                )
                            }
                        }

                        if (isSleepMode && matchesGeneral("sleep_banner", sleepModeReason)) {
                            item(key = "settings_sleep_banner_item") {
                                SleepModeVisualBanner(
                                    isSleepMode = true,
                                    sleepReason = sleepModeReason,
                                    onWakeUpTap = onExitSleepMode
                                )
                            }
                        }

                        if (sensitivityWizardPersisted.shouldShowUnconfiguredCard) {
                            item(key = "settings_sensitivity_wizard_item") {
                                com.example.ui.components.SensitivityCalibrationWizardCard(
                                    tagPrefix = "settings",
                                    onStartWizard = {
                                        com.example.voice.SensitivityCalibrationWizardEngine.openWizard(context)
                                    },
                                    onDismissCard = {
                                        coroutineScope.launch {
                                            com.example.util.WakeWordDataStoreManager.dismissSensitivityWizard(context)
                                        }
                                    }
                                )
                            }
                        }

                        // Dual Selectable Material 3 Color Palettes & Appearance Mode Card
                        if (matchesGeneral("theme_color_palette", "${effectiveColorPalette.displayTitle} ${effectiveAppTheme.displayName}")) {
                            item(key = "settings_color_palette_item") {
                                ColorPaletteAndAppearanceSettingsCard(
                                    selectedPalette = effectiveColorPalette,
                                    selectedTheme = effectiveAppTheme,
                                    onSelectPalette = { chosenPalette ->
                                        com.example.util.AppSettingsManager.setAppColorPalette(context, chosenPalette)
                                        com.example.haptics.HapticFeedbackManager.triggerThemeSwitch(
                                            context = context,
                                            themeLabel = chosenPalette.displayTitle
                                        )
                                        onSetColorPalette?.invoke(chosenPalette)
                                    },
                                    onSelectTheme = { chosenTheme ->
                                        com.example.util.AppSettingsManager.setGlobalAppTheme(context, chosenTheme)
                                        com.example.haptics.HapticFeedbackManager.triggerThemeSwitch(
                                            context = context,
                                            themeLabel = chosenTheme.displayName
                                        )
                                        onSetAppTheme?.invoke(chosenTheme)
                                    }
                                )
                            }
                        }

                        // Dedicated Haptic & Light Feedback Manager Gateway Card + Persistent HUD Toggle + Rhythm Lab + Adaptive Calibration
                        if (matchesGeneral("haptic_manager_gateway", "haptic rhythm lab adaptive calibration hud overlay offset latency")) {
                            item(key = "settings_haptic_manager_gateway_item") {
                                val hapticConfig by com.example.haptics.HapticLightPreferenceRepository.configState.collectAsState()
                                Card(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .gemiLightBorder(
                                            surfaceTarget = com.example.haptics.LightBorderSurfaceTarget.HOME_CARDS,
                                            cornerRadius = 18.dp
                                        )
                                        .testTag("settings_haptic_manager_gateway_card"),
                                    shape = RoundedCornerShape(18.dp),
                                    colors = CardDefaults.cardColors(
                                        containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.28f)
                                    ),
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.42f))
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(16.dp),
                                        verticalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                modifier = Modifier.weight(1f)
                                            ) {
                                                Box(
                                                    modifier = Modifier
                                                        .size(40.dp)
                                                        .clip(CircleShape)
                                                        .background(hapticConfig.activeLightColor.color.copy(alpha = 0.18f)),
                                                    contentAlignment = Alignment.Center
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Default.Vibration,
                                                        contentDescription = null,
                                                        tint = hapticConfig.activeLightColor.color,
                                                        modifier = Modifier.size(22.dp)
                                                    )
                                                }
                                                Spacer(modifier = Modifier.width(12.dp))
                                                Column {
                                                    Text(
                                                        text = stringResource(R.string.settings_haptic_manager_gateway_title),
                                                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                                                    )
                                                    Text(
                                                        text = stringResource(R.string.settings_haptic_manager_gateway_subtitle),
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
                                                }
                                            }
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Surface(
                                                shape = RoundedCornerShape(999.dp),
                                                color = hapticConfig.activeLightColor.color.copy(alpha = 0.20f),
                                                border = BorderStroke(1.dp, hapticConfig.activeLightColor.color.copy(alpha = 0.7f))
                                            ) {
                                                Text(
                                                    text = if (hapticConfig.vividModeEnabled) "Vivid" else hapticConfig.activePattern.displayName,
                                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                                    color = MaterialTheme.colorScheme.onSurface,
                                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                                )
                                            }
                                        }

                                        // Master Haptic Feedback Vibration On/Off Toggle
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .defaultMinSize(minHeight = 48.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = stringResource(R.string.settings_haptic_vibration_toggle_title),
                                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                                                )
                                                Text(
                                                    text = stringResource(R.string.settings_haptic_vibration_toggle_subtitle),
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                            Switch(
                                                checked = hapticConfig.vibrationEnabled,
                                                onCheckedChange = { enabled ->
                                                    com.example.haptics.HapticLightPreferenceRepository.setVibrationEnabled(
                                                        context,
                                                        enabled
                                                    )
                                                    if (enabled) {
                                                        com.example.haptics.HapticFeedbackManager.triggerUiGestureTick(
                                                            context = context,
                                                            constantKind = com.example.haptics.HapticConstantKind.TOGGLE_ON,
                                                            triggerLabel = "Settings Haptic Vibration Enabled"
                                                        )
                                                    }
                                                },
                                                modifier = Modifier
                                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                                    .minimumInteractiveComponentSize()
                                                    .testTag("settings_haptic_vibration_switch")
                                            )
                                        }

                                        // Quick Persistent Haptic & Audio Confidence HUD Toggle
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .defaultMinSize(minHeight = 48.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = stringResource(R.string.haptic_hud_toggle_title),
                                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                                                )
                                                Text(
                                                    text = stringResource(R.string.haptic_hud_toggle_subtitle),
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                            Switch(
                                                checked = hapticConfig.diagnosticHudOverlayEnabled,
                                                onCheckedChange = { enabled ->
                                                    com.example.haptics.HapticLightPreferenceRepository.setDiagnosticHudOverlayEnabled(
                                                        context,
                                                        enabled
                                                    )
                                                },
                                                modifier = Modifier
                                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                                    .minimumInteractiveComponentSize()
                                                    .testTag("settings_persistent_haptic_hud_switch")
                                            )
                                        }

                                        Button(
                                            onClick = onOpenHapticManager,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .defaultMinSize(minHeight = 48.dp)
                                                .minimumInteractiveComponentSize()
                                                .testTag("settings_open_haptic_manager_button")
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Vibration,
                                                contentDescription = null,
                                                modifier = Modifier.size(18.dp)
                                            )
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Text(
                                                text = stringResource(R.string.settings_haptic_manager_gateway_button),
                                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Icon(
                                                imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                                                contentDescription = null,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }

                                        FilledTonalButton(
                                            onClick = onOpenAdaptiveHapticCalibration,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .defaultMinSize(minHeight = 48.dp)
                                                .minimumInteractiveComponentSize()
                                                .testTag("settings_open_adaptive_haptic_cal_button")
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.AutoAwesome,
                                                contentDescription = null,
                                                modifier = Modifier.size(18.dp)
                                            )
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Text(
                                                text = stringResource(R.string.adaptive_haptic_cal_open_button),
                                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Icon(
                                                imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                                                contentDescription = null,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                    }
                                }
                            }

                            item(key = "settings_haptic_rhythm_lab_item") {
                                com.example.ui.components.HapticRhythmLabCard()
                            }
                        }

                        // Dedicated Wake Word & Voice Sensitivity Gateway Card (Replaces all duplicate wake/sensitivity/routing/trigger cards)
                        if (matchesGeneral("wake_word_gateway", configuredWakeWordsExtra)) {
                            item(key = "settings_wake_word_gateway_item") {
                                val activePresetLabel = WakeSensitivityLevel.fromSensitivity(localGlobalSensitivity).label
                                val radarStatusLabel = when {
                                    quietModeEnabled -> "Quiet Mode"
                                    isSleepMode -> "Sleep Standby"
                                    effectiveLowPowerMode -> "Low Power"
                                    isHandsFreeActive -> "Hands-Free Active"
                                    else -> "Manual Mic Only"
                                }
                                Card(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("settings_open_wake_word_settings_card"),
                                    shape = RoundedCornerShape(18.dp),
                                    colors = CardDefaults.cardColors(
                                        containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f)
                                    ),
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.42f))
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(16.dp),
                                        verticalArrangement = Arrangement.spacedBy(12.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                modifier = Modifier.weight(1f)
                                            ) {
                                                Box(
                                                    modifier = Modifier
                                                        .size(40.dp)
                                                        .clip(CircleShape)
                                                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)),
                                                    contentAlignment = Alignment.Center
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Default.RecordVoiceOver,
                                                        contentDescription = null,
                                                        tint = MaterialTheme.colorScheme.primary,
                                                        modifier = Modifier.size(22.dp)
                                                    )
                                                }
                                                Spacer(modifier = Modifier.width(12.dp))
                                                Column {
                                                    Text(
                                                        text = stringResource(R.string.settings_wake_gateway_title),
                                                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                                                    )
                                                    Text(
                                                        text = stringResource(R.string.settings_wake_gateway_subtitle),
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
                                                }
                                            }
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Surface(
                                                shape = RoundedCornerShape(999.dp),
                                                color = MaterialTheme.colorScheme.primary
                                            ) {
                                                Text(
                                                    text = "${(localGlobalSensitivity * 100).toInt()}%",
                                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                                    color = MaterialTheme.colorScheme.onPrimary,
                                                    modifier = Modifier
                                                        .padding(horizontal = 10.dp, vertical = 4.dp)
                                                        .testTag("settings_wake_gateway_sensitivity_badge")
                                                )
                                            }
                                        }

                                        Surface(
                                            shape = RoundedCornerShape(12.dp),
                                            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                val linkedTargetTitle = remember(chats, effectiveSavedWakeTargetChatId, dataStoreWakeConfig.targetChatTitle) {
                                                    chats.firstOrNull { it.id == effectiveSavedWakeTargetChatId }?.title
                                                        ?: dataStoreWakeConfig.targetChatTitle
                                                        ?: chats.firstOrNull { it.isDefaultWakeChat }?.title
                                                }
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Text(
                                                        text = buildString {
                                                            append("Primary Wake Phrase: \"$effectiveSavedCustomWakeWord\"")
                                                            if (!linkedTargetTitle.isNullOrBlank()) {
                                                                append(" → $linkedTargetTitle")
                                                            }
                                                        },
                                                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                                                        color = if (extendedColors.isDark) extendedColors.wakeWordHighlight else extendedColors.headerAndCompactPill,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                    Text(
                                                        text = "${configuredWakeWords.size} custom wake phrases • $activePresetLabel • $radarStatusLabel",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                }
                                            }
                                        }

                                        Button(
                                            onClick = onOpenWakeWordSettings,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .defaultMinSize(minHeight = 48.dp)
                                                .minimumInteractiveComponentSize()
                                                .testTag("settings_open_wake_word_settings_button")
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Tune,
                                                contentDescription = null,
                                                modifier = Modifier.size(18.dp)
                                            )
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Text(
                                                text = stringResource(R.string.settings_wake_gateway_button),
                                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Icon(
                                                imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                                                contentDescription = null,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }

                                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                                        com.example.ui.components.AiVoiceSensitivityControlSection(
                                            tagPrefix = "general",
                                            sliderTestTag = "settings_unified_wake_sensitivity_slider",
                                            config = effectiveSensitivityConfig,
                                            activeAcousticSlot = acousticVaultState.activeSlot,
                                            onToggleAiAuto = { enabled ->
                                                if (onToggleAiAutoSensitivity != null) {
                                                    onToggleAiAutoSensitivity(enabled)
                                                } else {
                                                    coroutineScope.launch {
                                                        val updated = com.example.util.WakeWordDataStoreManager.setAiAutoSensitivityEnabled(
                                                            context = context,
                                                            enabled = enabled,
                                                            runCalibrationNow = enabled
                                                        )
                                                        val eff = updated.resolveEffectiveThreshold(isDeveloperAcousticSlot)
                                                        localGlobalSensitivity = eff
                                                        onSetWakeWordSensitivity(eff)
                                                    }
                                                }
                                            },
                                            onSliderValueChange = { sliderValue ->
                                                val previewEff = when {
                                                    isDeveloperAcousticSlot -> sliderValue.coerceIn(0.50f, 0.98f)
                                                    effectiveSensitivityConfig.aiAutoEnabled ->
                                                        (effectiveSensitivityConfig.lastWorkingCalibratedThreshold +
                                                            sliderValue.coerceIn(-0.15f, 0.15f)).coerceIn(0.50f, 0.98f)
                                                    else -> sliderValue.coerceIn(0.50f, 0.98f)
                                                }
                                                localGlobalSensitivity = previewEff
                                                if (onSensitivitySliderChanged != null) {
                                                    onSensitivitySliderChanged(sliderValue)
                                                } else {
                                                    coroutineScope.launch {
                                                        val updated = com.example.util.WakeWordDataStoreManager.applySensitivitySliderChange(
                                                            context = context,
                                                            sliderValue = sliderValue,
                                                            isDeveloperSlotActive = isDeveloperAcousticSlot
                                                        )
                                                        val eff = updated.resolveEffectiveThreshold(isDeveloperAcousticSlot)
                                                        localGlobalSensitivity = eff
                                                        onSetWakeWordSensitivity(eff)
                                                    }
                                                }
                                            },
                                            onSelectPreset = { preset ->
                                                val clamped = preset.sensitivityValue.coerceIn(0.50f, 0.98f)
                                                localGlobalSensitivity = clamped
                                                if (onSensitivitySliderChanged != null) {
                                                    onSensitivitySliderChanged(clamped)
                                                } else {
                                                    coroutineScope.launch {
                                                        val updated = com.example.util.WakeWordDataStoreManager.applySensitivitySliderChange(
                                                            context = context,
                                                            sliderValue = clamped,
                                                            isDeveloperSlotActive = isDeveloperAcousticSlot
                                                        )
                                                        val eff = updated.resolveEffectiveThreshold(isDeveloperAcousticSlot)
                                                        localGlobalSensitivity = eff
                                                        onSetWakeWordSensitivity(eff)
                                                    }
                                                }
                                            },
                                            onResetBias = {
                                                if (onResetAiSensitivityBias != null) {
                                                    onResetAiSensitivityBias()
                                                } else {
                                                    coroutineScope.launch {
                                                        val updated = com.example.util.WakeWordDataStoreManager.resetAiSensitivityBias(context)
                                                        val eff = updated.resolveEffectiveThreshold(isDeveloperAcousticSlot)
                                                        localGlobalSensitivity = eff
                                                        onSetWakeWordSensitivity(eff)
                                                    }
                                                }
                                            },
                                            onTuneWithAiNow = {
                                                if (onRunAiSensitivityCalibrationNow != null) {
                                                    onRunAiSensitivityCalibrationNow()
                                                } else {
                                                    coroutineScope.launch {
                                                        val updated = com.example.util.WakeWordDataStoreManager.runAiSensitivityCalibrationNow(context)
                                                        val eff = updated.resolveEffectiveThreshold(isDeveloperAcousticSlot)
                                                        localGlobalSensitivity = eff
                                                        onSetWakeWordSensitivity(eff)
                                                    }
                                                }
                                            }
                                        )
                                    }
                                }
                            }
                        }

                        if (matchesGeneral("wake_word_gateway", "onboarding live tester confidence")) {
                            item(key = "settings_first_wake_onboarding_item") {
                                com.example.ui.components.FirstCustomWakeWordOnboardingCard(
                                    initialWakePhrase = effectiveSavedCustomWakeWord,
                                    availableChats = chats,
                                    onSaveFirstWakeSetup = { phrase, targetChatId ->
                                        coroutineScope.launch {
                                            val chosenTitle = chats.firstOrNull { it.id == targetChatId }?.title
                                            com.example.util.WakeWordDataStoreManager.saveCustomWakeWord(
                                                context = context,
                                                phrase = phrase,
                                                chatId = targetChatId,
                                                chatTitle = chosenTitle
                                            )
                                        }
                                        onSaveCustomWakeWordToPrefs?.invoke(phrase)
                                    }
                                )
                            }
                            item(key = "settings_live_wake_tester_item") {
                                com.example.ui.components.LiveWakeWordConfidenceTesterCard(
                                    activeWakePhrase = effectiveSavedCustomWakeWord,
                                    currentSensitivityThreshold = localGlobalSensitivity
                                )
                            }
                        }

                        if (matchesGeneral("haptic_manager_gateway", "wake word detected system error rhythm pad latency calibration intensity profile")) {
                            item(key = "settings_unified_haptic_studio_item") {
                                com.example.ui.components.HapticCalibrationAndRhythmPadCard(
                                    includeIntensitySlider = true
                                )
                            }
                        }

                        if (matchesGeneral("analytics_gateway", "")) {
                            item(key = "settings_analytics_gateway_item") {
                                com.example.ui.components.AnalyticsDashboardGatewayCard(
                                    onOpenAnalyticsDashboard = onOpenAnalyticsDashboard
                                )
                            }
                        }

                        if (matchesGeneral("wake_word_association", configuredWakeWordsExtra)) {
                            item(key = "settings_custom_wake_association_item") {
                                com.example.ui.components.CustomWakeWordConversationCard(
                                    chats = chats,
                                    savedWakeWordPhrase = effectiveSavedCustomWakeWord,
                                    savedTargetChatId = effectiveSavedWakeTargetChatId,
                                    wakeWordSensitivity = localGlobalSensitivity,
                                    onSaveAssociation = { phraseToSave, targetChatId ->
                                        if (onSaveCustomWakeWordAssociation != null) {
                                            onSaveCustomWakeWordAssociation(phraseToSave, targetChatId)
                                        } else {
                                            if (targetChatId != null && targetChatId > 0L) {
                                                onSetDefaultWakeChat(targetChatId)
                                            }
                                            onSaveCustomWakeWordToPrefs?.invoke(phraseToSave)
                                        }
                                    },
                                    onResetAssociation = {
                                        onResetCustomWakeWordInPrefs?.invoke()
                                    }
                                )
                            }
                        }

                        // Dedicated Spoken Keyword Dictionary & Log Catalog Gateway Card
                        if (matchesGeneral("keyword_dictionary_gateway", "")) {
                            item(key = "settings_keyword_dictionary_gateway_item") {
                                val dictRules by com.example.util.AppSettingsManager.keywordDictionaryRules.collectAsState()
                                val effectiveDictRules = keywordDictionaryRules ?: dictRules
                                val enabledRuleCount = effectiveDictRules.count { it.isEnabled }
                                Card(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("settings_keyword_dictionary_gateway_card"),
                                    shape = RoundedCornerShape(18.dp),
                                    colors = CardDefaults.cardColors(
                                        containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.28f)
                                    ),
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.42f))
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(16.dp),
                                        verticalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = stringResource(R.string.keyword_dict_card_title),
                                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                                                )
                                                Text(
                                                    text = stringResource(R.string.keyword_dict_card_subtitle),
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Surface(
                                                shape = RoundedCornerShape(999.dp),
                                                color = MaterialTheme.colorScheme.secondaryContainer
                                            ) {
                                                Text(
                                                    text = "$enabledRuleCount active",
                                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                                )
                                            }
                                        }
                                        Button(
                                            onClick = {
                                                selectSettingsTab(com.example.ui.components.SettingsSectionTab.KEYWORD_DICTIONARY)
                                            },
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .defaultMinSize(minHeight = 48.dp)
                                                .minimumInteractiveComponentSize()
                                                .testTag("settings_open_keyword_dictionary_button")
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Search,
                                                contentDescription = null,
                                                modifier = Modifier.size(18.dp)
                                            )
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Text(
                                                text = "Manage Keyword Dictionary & Export Logs",
                                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        if (matchesGeneral("wake_keyword_cloud_sync", "")) {
                            item(key = "settings_wake_keyword_cloud_sync_item") {
                                com.example.ui.components.WakeAndKeywordCloudSyncCard(
                                    onTriggerSyncNow = onTriggerCloudSyncNow
                                )
                            }
                        }

                        // Dedicated Voice Bookmarks & Custom Triggers Gateway Card
                        if (matchesGeneral("voice_bookmarks_gateway", "")) {
                            item(key = "settings_voice_bookmarks_gateway_item") {
                                val fallbackBookmarkTriggers by remember(context) {
                                    com.example.data.repository.VoiceSettingsRepository.getInstance(context).triggers
                                }.collectAsState()
                                val effectiveBookmarkCount = voiceBookmarkCount ?: fallbackBookmarkTriggers.count { it.isEnabled && !it.isOrphaned }
                                Card(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("settings_voice_bookmarks_gateway_card"),
                                    shape = RoundedCornerShape(18.dp),
                                    colors = CardDefaults.cardColors(
                                        containerColor = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.28f)
                                    ),
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.tertiary.copy(alpha = 0.42f))
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(16.dp),
                                        verticalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = stringResource(R.string.voice_bookmarks_screen_title),
                                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                                                )
                                                Text(
                                                    text = stringResource(R.string.voice_bookmarks_gateway_subtitle),
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Surface(
                                                shape = RoundedCornerShape(999.dp),
                                                color = MaterialTheme.colorScheme.tertiaryContainer
                                            ) {
                                                Text(
                                                    text = "$effectiveBookmarkCount active",
                                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                                )
                                            }
                                        }
                                        Button(
                                            onClick = onOpenVoiceBookmarks,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .defaultMinSize(minHeight = 48.dp)
                                                .minimumInteractiveComponentSize()
                                                .testTag("settings_open_voice_bookmarks_button")
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Bookmark,
                                                contentDescription = null,
                                                modifier = Modifier.size(18.dp)
                                            )
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Text(
                                                text = stringResource(R.string.voice_bookmarks_gateway_button),
                                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Icon(
                                                imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                                                contentDescription = null,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        // Runtime Microphone (RECORD_AUDIO) & SAF File Access Permission Card
                        if (matchesGeneral("microphone_permission", "")) item(key = "settings_mic_permission_item") {
                            com.example.ui.components.MicrophonePermissionStatusBanner(
                                hideWhenGranted = false,
                                onActivateVoiceListening = onToggleListening,
                                testTag = "settings_microphone_permission_banner"
                            )
                        }

                        // Android 13+ POST_NOTIFICATIONS Permission & Reply Alert Delivery Card
                        if (matchesGeneral("permissions_and_notifications", "")) item(key = "settings_permissions_notifications_item") {
                            val fallbackNotifyReplies by remember {
                                mutableStateOf(
                                    context.getSharedPreferences("app_settings", android.content.Context.MODE_PRIVATE)
                                        .getBoolean("notify_active_chat_replies", true)
                                )
                            }
                            var localNotifyReplies by remember(notifyActiveChatReplies) {
                                mutableStateOf(notifyActiveChatReplies ?: fallbackNotifyReplies)
                            }
                            var localResetCount by remember(permissionsResetCount) {
                                mutableStateOf(permissionsResetCount)
                            }
                            com.example.ui.components.PermissionsAndNotificationSettingsCard(
                                notifyActiveChatReplies = notifyActiveChatReplies ?: localNotifyReplies,
                                onToggleNotifyActiveChatReplies = { enabled ->
                                    localNotifyReplies = enabled
                                    if (onToggleNotifyActiveChatReplies != null) {
                                        onToggleNotifyActiveChatReplies(enabled)
                                    } else {
                                        context.getSharedPreferences("app_settings", android.content.Context.MODE_PRIVATE)
                                            .edit()
                                            .putBoolean("notify_active_chat_replies", enabled)
                                            .apply()
                                    }
                                },
                                permissionsResetCount = localResetCount,
                                onResetPermissions = {
                                    if (onResetPermissions != null) {
                                        onResetPermissions()
                                    } else {
                                        com.example.util.AppSettingsManager.resetRecordAudioPermissionRequested(context)
                                        localResetCount += 1
                                    }
                                },
                                onRequestRequiredPermissions = onRequestLocationPermissions
                            )
                        }

                        // Optional Hardware Vault Security Card (Google Login relocated to Left Main Side Panel)
                        if (matchesGeneral("hardware_vault", "")) item {
                            com.example.nexus.ui.GemiHardwareVaultSettingsCard(
                                onOpenAccountSidePanel = drawerActions.openLeftNavDrawer
                            )
                        }

                        // Notification Delivery Mode (Audible / Vibration / Silent) & Critical Screen Edge Dazzle
                        if (matchesGeneral("notification_dazzle", currentNotificationMode.displayLabel)) item {
                            com.example.ui.components.NotificationModeAndDazzleSettingsCard(
                                selectedMode = currentNotificationMode,
                                onSelectMode = { mode ->
                                    com.example.util.AppSettingsManager.setNotificationDeliveryMode(context, mode)
                                },
                                onTriggerTestDazzle = {
                                    com.example.util.AppSettingsManager.triggerCriticalScreenDazzle(
                                        context = context,
                                        title = "Critical Alert Preview",
                                        subtitle = "Active across ${currentNotificationMode.displayLabel} mode • Tap pill to dismiss",
                                        categoryLabel = "SETTINGS_TEST"
                                    )
                                }
                            )
                        }

                        // Cyber-AMOLED Chat Response Dazzler Pulse Ring
                        if (matchesGeneral("chat_response_dazzler", "${currentDazzlerIntensity.displayLabel} ${if (currentDazzlerEnabled) "enabled" else "disabled"}")) item(key = "settings_chat_response_dazzler_item") {
                            com.example.ui.components.ChatResponseDazzlerSettingsCard(
                                enabled = currentDazzlerEnabled,
                                selectedIntensity = currentDazzlerIntensity,
                                onToggleEnabled = { enabled ->
                                    com.example.util.AppSettingsManager.setChatResponseDazzlerEnabled(context, enabled)
                                },
                                onSelectIntensity = { intensity ->
                                    com.example.util.AppSettingsManager.setChatResponseDazzlerIntensity(context, intensity)
                                },
                                hapticEnabled = currentDazzlerHapticEnabled,
                                onToggleHapticEnabled = { hapticOn ->
                                    com.example.util.AppSettingsManager.setChatResponseDazzlerHapticEnabled(context, hapticOn)
                                }
                            )
                        }

                        // Gemini Model Configuration Controls
                        if (matchesGeneral("gemini_model_tier", "${effectiveGeminiModelTier.displayLabel} ${effectiveGeminiProcessingMode.displayLabel}")) item {
                            com.example.ui.components.GeminiModelTierSettingsCard(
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
                                },
                                testTagPrefix = "settings"
                            )
                        }

                        // Dedicated Offline Processing Toggle (keeps local keyword spotter running even without Gemini network)
                        if (matchesGeneral("offline_keyword_processing", effectiveGeminiProcessingMode.displayLabel)) item(key = "settings_offline_processing_item") {
                            val isOfflineProcessingActive = effectiveGeminiProcessingMode == com.example.util.GeminiProcessingMode.OFFLINE
                            val isLocalSpotterRunningOffline = com.example.voice.WakeWordVoiceService.isOfflineLocalKeywordDetectionActive(context)
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("settings_offline_processing_card"),
                                shape = RoundedCornerShape(18.dp),
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                                ),
                                border = BorderStroke(
                                    width = 1.dp,
                                    color = if (isOfflineProcessingActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
                                )
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = stringResource(R.string.settings_offline_processing_title),
                                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                                            )
                                            Text(
                                                text = stringResource(R.string.settings_offline_processing_subtitle),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        Spacer(modifier = Modifier.width(12.dp))
                                        Switch(
                                            checked = isOfflineProcessingActive,
                                            onCheckedChange = { enabled ->
                                                val nextMode = if (enabled) {
                                                    com.example.util.GeminiProcessingMode.OFFLINE
                                                } else {
                                                    com.example.util.GeminiProcessingMode.ONLINE
                                                }
                                                if (onSetGeminiProcessingMode != null) {
                                                    onSetGeminiProcessingMode(nextMode)
                                                } else {
                                                    com.example.util.AppSettingsManager.setGeminiProcessingMode(context, nextMode)
                                                }
                                            },
                                            modifier = Modifier
                                                .minimumInteractiveComponentSize()
                                                .testTag("settings_offline_processing_switch")
                                        )
                                    }
                                    Surface(
                                        shape = RoundedCornerShape(999.dp),
                                        color = if (isOfflineProcessingActive || isLocalSpotterRunningOffline) {
                                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
                                        } else {
                                            MaterialTheme.colorScheme.surfaceVariant
                                        }
                                    ) {
                                        Text(
                                            text = if (isOfflineProcessingActive) {
                                                "Offline local keyword detection enabled"
                                            } else {
                                                "Online Gemini active • Local wake fallback standby"
                                            },
                                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                                            modifier = Modifier
                                                .padding(horizontal = 10.dp, vertical = 4.dp)
                                                .testTag("settings_offline_processing_status_badge")
                                        )
                                    }
                                }
                            }
                        }

                        // Chat Text Size & Stream Density Selector
                        if (matchesGeneral("chat_text_size", "")) item {
                            val chatTextSizeMode by com.example.util.AppSettingsManager.chatTextSizeMode.collectAsState()
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("settings_chat_text_size_card"),
                                shape = RoundedCornerShape(18.dp),
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                                ),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f))
                            ) {
                                com.example.ui.components.ChatTextSizeSelectorRow(
                                    selectedMode = chatTextSizeMode,
                                    onSelectMode = { mode ->
                                        com.example.util.AppSettingsManager.setChatTextSizeMode(context, mode)
                                    },
                                    testTagPrefix = "settings",
                                    modifier = Modifier.padding(16.dp)
                                )
                            }
                        }

                        // Chrome Background Sync Relay Network Constraints
                        if (matchesGeneral("chrome_sync_network", "")) item {
                            val activeSyncNetworkMode by com.example.bridge.ChromeSyncWorker.syncNetworkMode.collectAsState()
                            val isWifiOnlySync by com.example.bridge.ChromeSyncWorker.isWifiOnlySyncEnabled.collectAsState()
                            val totalSyncedRelayMessages by com.example.bridge.ChromeSyncWorker.totalSyncedMessagesCount.collectAsState()

                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("settings_chrome_sync_network_card"),
                                shape = RoundedCornerShape(18.dp),
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                                ),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f))
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Settings,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary
                                            )
                                            Column {
                                                Text(
                                                    text = "Chrome Background Sync Relay",
                                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                                                )
                                                Text(
                                                    text = activeSyncNetworkMode.description,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                        }

                                        Switch(
                                            checked = isWifiOnlySync,
                                            onCheckedChange = { wifiOnly ->
                                                com.example.util.AppSettingsManager.setChromeSyncWifiOnly(context, wifiOnly)
                                            },
                                            modifier = Modifier
                                                .testTag("settings_chrome_sync_wifi_only_switch")
                                        )
                                    }

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        FilterChip(
                                            selected = activeSyncNetworkMode == com.example.bridge.ChromeSyncNetworkMode.WIFI_ONLY,
                                            onClick = {
                                                com.example.util.AppSettingsManager.setChromeSyncNetworkMode(
                                                    context,
                                                    com.example.bridge.ChromeSyncNetworkMode.WIFI_ONLY
                                                )
                                            },
                                            label = {
                                                Text(
                                                    text = com.example.bridge.ChromeSyncNetworkMode.WIFI_ONLY.displayLabel,
                                                    style = MaterialTheme.typography.labelMedium
                                                )
                                            },
                                            modifier = Modifier
                                                .weight(1f)
                                                .testTag("settings_chrome_sync_wifi_only_chip")
                                        )

                                        FilterChip(
                                            selected = activeSyncNetworkMode == com.example.bridge.ChromeSyncNetworkMode.ANY_NETWORK,
                                            onClick = {
                                                com.example.util.AppSettingsManager.setChromeSyncNetworkMode(
                                                    context,
                                                    com.example.bridge.ChromeSyncNetworkMode.ANY_NETWORK
                                                )
                                            },
                                            label = {
                                                Text(
                                                    text = com.example.bridge.ChromeSyncNetworkMode.ANY_NETWORK.displayLabel,
                                                    style = MaterialTheme.typography.labelMedium
                                                )
                                            },
                                            modifier = Modifier
                                                .weight(1f)
                                                .testTag("settings_chrome_sync_any_network_chip")
                                        )
                                    }

                                    Text(
                                        text = "Active WorkManager Constraint: NetworkType.${activeSyncNetworkMode.workManagerNetworkType.name} • Evicted SQLite Messages Synced: $totalSyncedRelayMessages",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                        }

                        // Location Permission Status + Google Workspace Tools Card
                        if (matchesGeneral("location_and_workspace", locationPermissionState.displayLabel)) item {
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("settings_location_and_workspace_card"),
                                shape = RoundedCornerShape(18.dp),
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                                ),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    val coarseLocationLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
                                        contract = androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
                                    ) { granted ->
                                        android.widget.Toast.makeText(
                                            context,
                                            if (granted) "Approximate location context enabled." else "Approximate location remains optional.",
                                            android.widget.Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = "Optional Approximate Location Context",
                                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                                            )
                                            Text(
                                                text = "Optional coarse location context for environment-aware audio profiles. Core wake-word listening and audio routing work normally when not granted.",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                            Spacer(modifier = Modifier.height(4.dp))
                                            Text(
                                                text = "Status: ${locationPermissionState.displayLabel}",
                                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                                color = when (locationPermissionState) {
                                                    com.example.voice.PermissionGuard.LocationPermissionState.PRECISE_GRANTED -> Color(0xFF10B981)
                                                    com.example.voice.PermissionGuard.LocationPermissionState.APPROXIMATE_ONLY -> Color(0xFF10B981)
                                                    com.example.voice.PermissionGuard.LocationPermissionState.DENIED -> MaterialTheme.colorScheme.onSurfaceVariant
                                                },
                                                modifier = Modifier.testTag("settings_location_permission_status_label")
                                            )
                                        }
                                        if (locationPermissionState == com.example.voice.PermissionGuard.LocationPermissionState.DENIED) {
                                            Spacer(modifier = Modifier.width(8.dp))
                                            OutlinedButton(
                                                onClick = {
                                                    coarseLocationLauncher.launch(android.Manifest.permission.ACCESS_COARSE_LOCATION)
                                                },
                                                modifier = Modifier
                                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                                    .minimumInteractiveComponentSize()
                                                    .testTag("settings_request_location_permission_button")
                                            ) {
                                                Text("Grant Coarse")
                                            }
                                        }
                                    }

                                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = "Google Workspace Tools (Drive & Docs)",
                                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                                            )
                                            Text(
                                                text = "Enables Gemini Function Calling (search_google_drive & read_google_doc) with read-only OAuth access.",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                            Spacer(modifier = Modifier.height(4.dp))
                                            Text(
                                                text = if (isWorkspaceConnected) {
                                                    "Connected • Drive & Docs Read-Only Active"
                                                } else {
                                                    "Not Authorized Yet"
                                                },
                                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                                color = if (isWorkspaceConnected) Color(0xFF10B981) else MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.testTag("settings_workspace_status_label")
                                            )
                                        }
                                        Spacer(modifier = Modifier.width(8.dp))
                                        FilledTonalButton(
                                            onClick = onConnectGoogleWorkspace,
                                            modifier = Modifier.testTag("settings_connect_google_workspace_button")
                                        ) {
                                            Text(if (isWorkspaceConnected) "Reconnect" else "Authorize Drive & Docs")
                                        }
                                    }
                                }
                            }
                        }

                        // Low Power Mode & Offline Room Queueing Global Toggle Card
                        if (matchesGeneral("low_power_and_offline", "")) item(key = "settings_low_power_item") {
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("settings_low_power_and_offline_sync_card"),
                                shape = RoundedCornerShape(18.dp),
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.28f)
                                ),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f))
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = "Low Power Mode",
                                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                                            )
                                            Text(
                                                text = "Disables the constant background wake-word listener while keeping the UI microphone button functional to extend battery life on older devices",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        Spacer(modifier = Modifier.width(12.dp))
                                        Switch(
                                            checked = effectiveLowPowerMode,
                                            onCheckedChange = { enabled ->
                                                if (onToggleLowPowerMode != null) {
                                                    onToggleLowPowerMode(enabled)
                                                } else {
                                                    com.example.util.AppSettingsManager.setLowPowerModeEnabled(context, enabled)
                                                }
                                            },
                                            modifier = Modifier.testTag("settings_low_power_mode_switch")
                                        )
                                    }

                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = if (effectiveLowPowerMode) {
                                            Color(0xFF10B981).copy(alpha = 0.14f)
                                        } else {
                                            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                                        },
                                        border = BorderStroke(
                                            1.dp,
                                            if (effectiveLowPowerMode) Color(0xFF10B981).copy(alpha = 0.5f)
                                            else MaterialTheme.colorScheme.outlineVariant
                                        ),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("settings_estimated_battery_pill")
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 12.dp, vertical = 8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Text(
                                                text = resolvedBatteryEstimate.formattedLabel,
                                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                                color = if (effectiveLowPowerMode) Color(0xFF10B981) else MaterialTheme.colorScheme.onSurface,
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .testTag("settings_estimated_hours_remaining_label")
                                            )
                                            Text(
                                                text = if (effectiveLowPowerMode) "Wake Listener Off" else "Wake Listener Active",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = if (effectiveLowPowerMode) Color(0xFF10B981) else MaterialTheme.colorScheme.primary
                                            )
                                        }
                                    }

                                    com.example.ui.components.WakeBatterySaverRealtimeStatusBanner()

                                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                                Text(
                                                    text = "Screen-Off Battery Saver (Reduced Polling)",
                                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                                                )
                                                Surface(
                                                    shape = RoundedCornerShape(999.dp),
                                                    color = if (effectiveScreenOffBatterySaver) {
                                                        Color(0xFF10B981).copy(alpha = 0.18f)
                                                    } else {
                                                        MaterialTheme.colorScheme.surfaceVariant
                                                    }
                                                ) {
                                                    Text(
                                                        text = if (effectiveScreenOffBatterySaver) {
                                                            "450ms Screen-Off / ${effectivePollingIntervalMs}ms Active"
                                                        } else {
                                                            "60ms Full Polling"
                                                        },
                                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                                        color = if (effectiveScreenOffBatterySaver) {
                                                            Color(0xFF10B981)
                                                        } else {
                                                            MaterialTheme.colorScheme.onSurfaceVariant
                                                        },
                                                        modifier = Modifier
                                                            .padding(horizontal = 8.dp, vertical = 2.dp)
                                                            .testTag("settings_screen_off_polling_interval_label")
                                                    )
                                                }
                                            }
                                            Text(
                                                text = "Reduces wake word detection polling frequency from 60ms to 450ms when the screen is off to conserve battery while keeping hands-free detection active",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        Spacer(modifier = Modifier.width(12.dp))
                                        Switch(
                                            checked = effectiveScreenOffBatterySaver,
                                            onCheckedChange = { enabled ->
                                                coroutineScope.launch {
                                                    com.example.util.WakeWordDataStoreManager.saveScreenOffBatterySaver(
                                                        context = context,
                                                        enabled = enabled
                                                    )
                                                }
                                                if (onToggleScreenOffBatterySaver != null) {
                                                    onToggleScreenOffBatterySaver(enabled)
                                                } else {
                                                    com.example.util.AppSettingsManager.setScreenOffBatterySaverEnabled(
                                                        context = context,
                                                        enabled = enabled
                                                    )
                                                }
                                            },
                                            modifier = Modifier.testTag("settings_screen_off_battery_saver_switch")
                                        )
                                    }

                                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                                Text(
                                                    text = "Offline Quest Room Queueing",
                                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                                                )
                                                Surface(
                                                    shape = RoundedCornerShape(999.dp),
                                                    color = if (effectiveOfflineQueueing) Color(0xFFF59E0B).copy(alpha = 0.18f)
                                                    else Color(0xFF10B981).copy(alpha = 0.18f)
                                                ) {
                                                    Text(
                                                        text = if (effectiveOfflineQueueing) "Offline Cache" else "Online Sync",
                                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                                        color = if (effectiveOfflineQueueing) Color(0xFFF59E0B) else Color(0xFF10B981),
                                                        modifier = Modifier
                                                            .padding(horizontal = 8.dp, vertical = 2.dp)
                                                            .testTag("settings_sync_mode_status_pill")
                                                    )
                                                }
                                            }
                                            Text(
                                                text = if (effectiveOfflineQueueing) {
                                                    "Offline Cache mode active: quest progress is cached in Room for later synchronization"
                                                } else {
                                                    "Online Sync mode active: quest progress is synced immediately when connected"
                                                },
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        Spacer(modifier = Modifier.width(12.dp))
                                        Switch(
                                            checked = effectiveOfflineQueueing,
                                            onCheckedChange = { enabled ->
                                                if (onToggleOfflineQuestQueueing != null) {
                                                    onToggleOfflineQuestQueueing(enabled)
                                                } else {
                                                    com.example.util.AppSettingsManager.setOfflineQuestQueueingEnabled(context, enabled)
                                                    com.example.game.AdventureEngine.playSyncModeSwitchHaptic(context, enabled)
                                                }
                                            },
                                            modifier = Modifier.testTag("settings_offline_quest_queue_switch")
                                        )
                                    }
                                }
                            }
                        }

                        if (matchesGeneral("adaptive_sampling", "")) {
                            item(key = "settings_adaptive_sampling_item") {
                                com.example.ui.components.AdaptiveSamplingSettingsCard()
                            }
                        }

                        if (matchesGeneral("adaptive_sync_controls", "")) {
                            item(key = "settings_adaptive_sync_item") {
                                com.example.ui.components.AdaptiveSyncSettingsCard()
                            }
                        }

                        if (matchesGeneral("background_charging_flush", "")) {
                            item(key = "settings_background_charging_flush_item") {
                                com.example.ui.components.BackgroundChargingFlushSettingsCard()
                            }
                        }

                        if (matchesGeneral("workbench_five_pillar_hub", "")) {
                            item(key = "settings_workbench_five_pillar_item") {
                                com.example.ui.workbench.WorkbenchFivePillarSettingsCard(
                                    onOpenSpotlight = { rag ->
                                        com.example.ui.workbench.WorkbenchOverlayController.setCommandPaletteRagDefault(rag)
                                        com.example.stylus.StylusAndCommandPaletteEngine.openCommandPalette()
                                    },
                                    onOpenInkCanvas = {
                                        com.example.stylus.StylusAndCommandPaletteEngine.openInkCanvas()
                                    },
                                    onToggleDualPane = {
                                        com.example.stylus.StylusAndCommandPaletteEngine.toggleIdeaTabDualPane(context)
                                    }
                                )
                            }
                        }

                        // User-Configurable Battery Observer Threshold for Background Sync Throttling (10% - 50%)
                        if (matchesGeneral("background_sync_battery_throttle", "")) item(key = "settings_background_sync_battery_throttle_item") {
                            val batteryUiState by com.example.voice.BatterySaverMonitorWorker.batterySaverUiState.collectAsStateWithLifecycle()
                            LaunchedEffect(context) {
                                com.example.voice.BatterySaverMonitorWorker.refreshBatterySaverStatus(context)
                            }
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("settings_battery_sync_throttle_card"),
                                shape = RoundedCornerShape(18.dp),
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                                ),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f))
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = stringResource(R.string.settings_battery_sync_throttle_title),
                                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                                            )
                                            Text(
                                                text = stringResource(R.string.settings_battery_sync_throttle_subtitle),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        Spacer(modifier = Modifier.width(12.dp))
                                        Switch(
                                            checked = batteryUiState.backgroundSyncThrottleEnabled,
                                            onCheckedChange = { enabled ->
                                                com.example.voice.BatterySaverMonitorWorker.setBackgroundSyncThrottleSettings(
                                                    context = context,
                                                    enabled = enabled,
                                                    thresholdPercent = batteryUiState.syncBatteryThresholdPercent
                                                )
                                            },
                                            modifier = Modifier
                                                .minimumInteractiveComponentSize()
                                                .testTag("settings_battery_sync_throttle_switch")
                                        )
                                    }

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "Throttle Threshold: ${batteryUiState.syncBatteryThresholdPercent}%",
                                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                            modifier = Modifier.testTag("settings_battery_sync_threshold_label")
                                        )
                                        Text(
                                            text = "Battery ${batteryUiState.batteryPercent}% • ${batteryUiState.syncThrottleTier.displayLabel}",
                                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                            color = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.testTag("settings_battery_sync_tier_badge")
                                        )
                                    }

                                    Slider(
                                        value = batteryUiState.syncBatteryThresholdPercent.toFloat().coerceIn(10f, 50f),
                                        onValueChange = { rawPct ->
                                            val snappedPct = ((rawPct / 5f).roundToInt() * 5).coerceIn(10, 50)
                                            com.example.voice.BatterySaverMonitorWorker.setBackgroundSyncThrottleSettings(
                                                context = context,
                                                enabled = batteryUiState.backgroundSyncThrottleEnabled,
                                                thresholdPercent = snappedPct
                                            )
                                        },
                                        enabled = batteryUiState.backgroundSyncThrottleEnabled,
                                        valueRange = 10f..50f,
                                        steps = 7,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .minimumInteractiveComponentSize()
                                            .testTag("settings_battery_sync_threshold_slider")
                                    )
                                }
                            }
                        }

                        // Live Packet Verification Flow (Chrome WebSocket Bridge <-> Cloud Firestore)
                        if (matchesGeneral("bridge_firestore_packet_flow", "")) item {
                            com.example.ui.components.AnimatedBridgeFirestorePacketFlowCard(
                                relayServerState = relayServerState,
                                isOfflineLocalOnlyMode = effectiveOfflineQueueing
                            )
                        }

                        // Local Loopback Sync Relay (127.0.0.1:8765) & System Hygiene
                        if (matchesGeneral("loopback_relay_hygiene", "")) item {
                            val activeToken = relayServerState?.sessionToken?.ifBlank { "Generating..." } ?: "Generating..."
                            val bindEndpoint = "${relayServerState?.bindHost ?: "127.0.0.1"}:${relayServerState?.port ?: 8765}"
                            val isRelayRunning = relayServerState?.isRunning == true

                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("settings_local_sync_relay_card"),
                                shape = RoundedCornerShape(18.dp),
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                                ),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.3f))
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = "Local Sync Relay ($bindEndpoint)",
                                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                                            )
                                            Text(
                                                text = relayServerState?.statusText ?: "Loopback HTTP/SSE Relay (127.0.0.1:8765)",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = if (isRelayRunning) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        Switch(
                                            checked = isRelayRunning,
                                            onCheckedChange = onToggleRelayServer,
                                            modifier = Modifier.testTag("settings_relay_server_switch")
                                        )
                                    }

                                    Surface(
                                        shape = RoundedCornerShape(12.dp),
                                        color = MaterialTheme.colorScheme.surface,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Column(
                                            modifier = Modifier.padding(12.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Text(
                                                text = "Ephemeral Session Token (X-Session-Token / ?token=)",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                            Text(
                                                text = activeToken,
                                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                                                color = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.testTag("settings_relay_session_token_text")
                                            )
                                            Text(
                                                text = "Deduplicated Turns: ${relayServerState?.deduplicatedTurnCount ?: 0} • Connected Clients: ${relayServerState?.connectedClientsCount ?: 0}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        FilledTonalButton(
                                            onClick = { onCopyRelaySessionToken(activeToken) },
                                            modifier = Modifier
                                                .weight(1f)
                                                .testTag("settings_copy_relay_token_button")
                                        ) {
                                            Text("Copy Session Token")
                                        }
                                        OutlinedButton(
                                            onClick = onRotateRelaySessionToken,
                                            modifier = Modifier
                                                .weight(1f)
                                                .testTag("settings_rotate_relay_token_button")
                                        ) {
                                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Text("Rotate Token")
                                        }
                                    }

                                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                                    Text(
                                        text = "System Hygiene (forceResetAndClear)",
                                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                                    )
                                    Text(
                                        text = "Stops the relay socket, clears the audio & hot memory buffers, and flushes ephemeral cache files without wiping Room database tables.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )

                                    if (!lastHygieneResetMessage.isNullOrBlank()) {
                                        Text(
                                            text = lastHygieneResetMessage,
                                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                            color = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.testTag("settings_hygiene_reset_status_text")
                                        )
                                    }

                                    OutlinedButton(
                                        onClick = onForceResetAndClearHygiene,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("settings_force_reset_and_clear_button")
                                    ) {
                                        Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Force Reset Relay, Audio Buffer & Ephemeral Cache")
                                    }
                                }
                            }
                        }

                        // Configurable Voice Response Delay (0–1000 ms, default 180 ms)
                        if (matchesGeneral("voice_response_delay", "$voiceResponseDelayMs ms")) item(key = "settings_voice_response_delay_item") {
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("settings_voice_response_delay_card"),
                                shape = RoundedCornerShape(18.dp),
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                                ),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f))
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Tune,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary
                                            )
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Column {
                                                Text(
                                                    text = stringResource(R.string.settings_voice_response_delay_title),
                                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                                                )
                                                Text(
                                                    text = stringResource(R.string.settings_voice_response_delay_subtitle),
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                        }
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Surface(
                                            shape = RoundedCornerShape(999.dp),
                                            color = MaterialTheme.colorScheme.primaryContainer
                                        ) {
                                            Text(
                                                text = "$voiceResponseDelayMs ms",
                                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                                modifier = Modifier
                                                    .padding(horizontal = 10.dp, vertical = 4.dp)
                                                    .testTag("settings_voice_response_delay_value_badge")
                                            )
                                        }
                                    }

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        listOf(0L, 180L, 400L, 800L).forEach { presetMs ->
                                            FilterChip(
                                                selected = voiceResponseDelayMs == presetMs,
                                                onClick = {
                                                    com.example.util.AppSettingsManager.setVoiceResponseDelayMs(context, presetMs)
                                                },
                                                label = { Text("${presetMs}ms") },
                                                modifier = Modifier
                                                    .minimumInteractiveComponentSize()
                                                    .testTag("settings_voice_response_delay_chip_${presetMs}ms")
                                            )
                                        }
                                    }

                                    Slider(
                                        value = voiceResponseDelayMs.toFloat().coerceIn(0f, 1000f),
                                        onValueChange = { raw ->
                                            val snapped = ((raw / 10f).roundToInt() * 10L).coerceIn(
                                                com.example.util.AppSettingsManager.MIN_VOICE_RESPONSE_DELAY_MS,
                                                com.example.util.AppSettingsManager.MAX_VOICE_RESPONSE_DELAY_MS
                                            )
                                            com.example.util.AppSettingsManager.setVoiceResponseDelayMs(context, snapped)
                                        },
                                        valueRange = 0f..1000f,
                                        steps = 99,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .minimumInteractiveComponentSize()
                                            .testTag("settings_voice_response_delay_slider")
                                    )
                                }
                            }
                        }

                        // Dedicated Neural Voices & TTS Voice Packs Gateway Card
                        if (matchesGeneral("neural_voices_gateway", "")) item(key = "settings_neural_voices_gateway_item") {
                            val ttsCatalog by com.example.voice.TextToSpeechManager.sharedCatalogState.collectAsState()
                            val downloadedPacks by com.example.util.AppSettingsManager.downloadedTtsVoicePacks.collectAsState()
                            val speechRate by com.example.util.AppSettingsManager.ttsSpeechRate.collectAsState()
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("settings_open_neural_voices_card"),
                                shape = RoundedCornerShape(18.dp),
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f)
                                ),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.42f))
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(40.dp)
                                                    .clip(CircleShape)
                                                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Icon(
                                                    imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                                                    contentDescription = null,
                                                    tint = MaterialTheme.colorScheme.primary,
                                                    modifier = Modifier.size(22.dp)
                                                )
                                            }
                                            Spacer(modifier = Modifier.width(12.dp))
                                            Column {
                                                Text(
                                                    text = stringResource(R.string.settings_neural_voices_gateway_title),
                                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                                                )
                                                Text(
                                                    text = stringResource(R.string.settings_neural_voices_gateway_subtitle),
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                        }
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Surface(
                                            shape = RoundedCornerShape(999.dp),
                                            color = MaterialTheme.colorScheme.primary
                                        ) {
                                            Text(
                                                text = ttsCatalog.statusBadgeLabel,
                                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                                color = MaterialTheme.colorScheme.onPrimary,
                                                modifier = Modifier
                                                    .padding(horizontal = 10.dp, vertical = 4.dp)
                                                    .testTag("settings_neural_voices_gateway_badge")
                                            )
                                        }
                                    }

                                    Text(
                                        text = "${ttsCatalog.activeEngineLabel} • ${ttsCatalog.voices.size} engine voices • ${downloadedPacks.size} local packs • ${String.format(Locale.US, "%.2fx", speechRate)} rate",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )

                                    Button(
                                        onClick = onOpenNeuralVoicesSettings,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .defaultMinSize(minHeight = 48.dp)
                                            .minimumInteractiveComponentSize()
                                            .testTag("settings_open_neural_voices_button")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.RecordVoiceOver,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = stringResource(R.string.settings_neural_voices_gateway_button),
                                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                            }
                        }

                        // Gemini Nano Offline STT & TTS Language Packs Section
                        if (matchesGeneral("gemini_nano_offline_language_packs", "")) {
                            item(key = "settings_gemini_nano_language_packs_item") {
                                com.example.ui.components.GeminiNanoOfflineLanguagePacksCard()
                            }
                        }

                        // Dedicated Custom Dictation & Encrypted Audio Pattern Training Gateway Card
                        if (matchesGeneral("custom_dictation_gateway", "")) item(key = "settings_custom_dictation_gateway_item") {
                            val dictationVaultStats by com.example.voice.CustomDictationManager.storageStats.collectAsState()
                            val dictationSilenceSec by com.example.util.AppSettingsManager.dictationSilenceThresholdSecState.collectAsState()
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("settings_open_custom_dictation_card"),
                                shape = RoundedCornerShape(18.dp),
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.28f)
                                ),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.42f))
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(40.dp)
                                                    .clip(CircleShape)
                                                    .background(MaterialTheme.colorScheme.secondary.copy(alpha = 0.16f)),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Default.GraphicEq,
                                                    contentDescription = null,
                                                    tint = MaterialTheme.colorScheme.secondary,
                                                    modifier = Modifier.size(22.dp)
                                                )
                                            }
                                            Spacer(modifier = Modifier.width(12.dp))
                                            Column {
                                                Text(
                                                    text = stringResource(R.string.settings_custom_dictation_gateway_title),
                                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                                                )
                                                Text(
                                                    text = stringResource(R.string.settings_custom_dictation_gateway_subtitle),
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                        }
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Surface(
                                            shape = RoundedCornerShape(999.dp),
                                            color = MaterialTheme.colorScheme.secondary
                                        ) {
                                            Text(
                                                text = if (dictationVaultStats.trainedWords > 0) {
                                                    "${dictationVaultStats.trainedWords} TRAINED"
                                                } else {
                                                    "AES-256"
                                                },
                                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                                color = MaterialTheme.colorScheme.onSecondary,
                                                modifier = Modifier
                                                    .padding(horizontal = 10.dp, vertical = 4.dp)
                                                    .testTag("settings_custom_dictation_gateway_badge")
                                            )
                                        }
                                    }

                                    Text(
                                        text = "${dictationVaultStats.totalWords} custom words • ${dictationVaultStats.totalEncryptedPatterns} encrypted patterns • Silence ${if (dictationSilenceSec <= 0) "Off" else "${dictationSilenceSec}s"}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )

                                    Button(
                                        onClick = onOpenCustomDictationSettings,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .defaultMinSize(minHeight = 48.dp)
                                            .minimumInteractiveComponentSize()
                                            .testTag("settings_open_custom_dictation_button")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Mic,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = stringResource(R.string.settings_custom_dictation_gateway_button),
                                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                            }
                        }

                        // Unified Voice & TTS Card: Neural Engine Picker, Cloud Voice Packs, Voice Preview, Built-In Mic Lock & Haptics
                        if (matchesGeneral("voice_output_persistence", "${voiceEngineMode.displayName} Voice Feedback Pitch")) item(key = "settings_voice_output_item") {
                            val preferBuiltInMic by com.example.util.AppSettingsManager.preferBuiltInMic.collectAsState()
                            val selectedOrionPersona by com.example.util.AppSettingsManager.selectedOrionVoicePersona.collectAsState()
                            val localVoiceEngineState = androidx.compose.runtime.remember(voiceEngineMode) {
                                androidx.compose.runtime.mutableStateOf(voiceEngineMode)
                            }
                            val effectiveVoiceEngineMode = localVoiceEngineState.value
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("settings_consolidated_voice_and_persistence_card"),
                                shape = RoundedCornerShape(18.dp),
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                                )
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Column {
                                            Text(
                                                text = "Voice & TTS",
                                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                                            )
                                            Text(
                                                text = "Preferred neural voice engine, cloud TTS voice packs, direct voice preview, built-in mic lock & haptics",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }

                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .defaultMinSize(minHeight = 48.dp)
                                            .testTag("settings_prefer_built_in_mic_row"),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = "Prefer Built-In Microphone",
                                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                                            )
                                            Text(
                                                text = "Keep wake-word and dictation capture locked on the device's built-in mic instead of Bluetooth SCO / PAN audio swaps",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Switch(
                                            checked = preferBuiltInMic,
                                            onCheckedChange = { enabled ->
                                                com.example.util.AppSettingsManager.setPreferBuiltInMicEnabled(context, enabled)
                                                if (enabled) {
                                                    com.example.voice.AudioRouteMonitor.lockAudioManagerToBuiltInMicIfPreferred(context, preferBuiltInMic = true)
                                                }
                                            },
                                            modifier = Modifier
                                                .testTag("settings_prefer_built_in_mic_switch")
                                                .minimumInteractiveComponentSize()
                                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        )
                                    }

                                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                                    val persistedOfflineVoiceMode by com.example.util.AppSettingsManager.offlineVoiceSynthesisModeEnabled.collectAsState()
                                    val isOfflineSynthesisChecked = when (effectiveVoiceEngineMode) {
                                        com.example.voice.VoiceEngineMode.SYSTEM_TTS -> true
                                        com.example.voice.VoiceEngineMode.GEMINI_ORION -> false
                                        com.example.voice.VoiceEngineMode.MUTED -> persistedOfflineVoiceMode
                                    }

                                    com.example.ui.components.OfflineVoiceSynthesisModeCard(
                                        isOfflineModeSelected = isOfflineSynthesisChecked,
                                        onToggleOfflineMode = { offlineSelected ->
                                            val targetMode = if (offlineSelected) {
                                                com.example.voice.VoiceEngineMode.SYSTEM_TTS
                                            } else {
                                                com.example.voice.VoiceEngineMode.GEMINI_ORION
                                            }
                                            localVoiceEngineState.value = targetMode
                                            com.example.util.AppSettingsManager.setOfflineVoiceSynthesisModeEnabled(
                                                context = context,
                                                enabled = offlineSelected
                                            )
                                            if (offlineSelected) {
                                                com.example.voice.OfflineVoicePreCacheWorker.enqueuePreCacheOnBootOrStart(
                                                    context = context
                                                )
                                            }
                                            com.example.voice.AudioCommandSanitizer.playTtsEngineSwitchHaptic(
                                                context = context,
                                                engineLabel = if (offlineSelected) "Pre-Cached Offline" else "Online Neural"
                                            )
                                            onSetVoiceEngineMode(targetMode)
                                        }
                                    )

                                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                                    Text(
                                        text = "Preferred Neural Voice Engine",
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                                    )

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        com.example.voice.VoiceEngineMode.entries.forEach { mode ->
                                            val selected = effectiveVoiceEngineMode == mode
                                            FilterChip(
                                                selected = selected,
                                                onClick = {
                                                    if (effectiveVoiceEngineMode != mode) {
                                                        localVoiceEngineState.value = mode
                                                        com.example.voice.AudioCommandSanitizer.playTtsEngineSwitchHaptic(
                                                            context = context,
                                                            engineLabel = mode.displayName
                                                        )
                                                    }
                                                    if (mode != com.example.voice.VoiceEngineMode.MUTED) {
                                                        val isOffline = mode == com.example.voice.VoiceEngineMode.SYSTEM_TTS
                                                        com.example.util.AppSettingsManager.setOfflineVoiceSynthesisModeEnabled(
                                                            context = context,
                                                            enabled = isOffline
                                                        )
                                                        if (isOffline) {
                                                            com.example.voice.OfflineVoicePreCacheWorker.enqueuePreCacheOnBootOrStart(
                                                                context = context
                                                            )
                                                        }
                                                    }
                                                    onSetVoiceEngineMode(mode)
                                                },
                                                label = { Text(mode.displayName) },
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .defaultMinSize(minHeight = 48.dp)
                                                    .minimumInteractiveComponentSize()
                                                    .testTag("settings_voice_engine_chip_${mode.name.lowercase(Locale.US)}")
                                            )
                                        }
                                    }

                                    if (effectiveVoiceEngineMode == com.example.voice.VoiceEngineMode.GEMINI_ORION) {
                                        val orionPersonas = listOf("Fenrir", "Charon", "Aoede", "Puck", "Kore")
                                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Text(
                                                text = "Orion Neural Persona",
                                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                orionPersonas.forEach { persona ->
                                                    val isSelectedPersona = selectedOrionPersona.equals(persona, ignoreCase = true)
                                                    FilterChip(
                                                        selected = isSelectedPersona,
                                                        onClick = {
                                                            if (!isSelectedPersona) {
                                                                com.example.util.AppSettingsManager.setSelectedOrionVoicePersona(context, persona)
                                                                com.example.voice.AudioCommandSanitizer.playTtsEngineSwitchHaptic(
                                                                    context = context,
                                                                    engineLabel = "Orion $persona"
                                                                )
                                                            }
                                                        },
                                                        label = { Text(persona, style = MaterialTheme.typography.labelSmall) },
                                                        modifier = Modifier
                                                            .weight(1f)
                                                            .defaultMinSize(minHeight = 48.dp)
                                                            .minimumInteractiveComponentSize()
                                                            .testTag("settings_orion_persona_chip_${persona.lowercase(Locale.US)}")
                                                    )
                                                }
                                            }
                                        }
                                    }

                                    OutlinedButton(
                                        onClick = {
                                            val previewPhrase = when (effectiveVoiceEngineMode) {
                                                com.example.voice.VoiceEngineMode.GEMINI_ORION ->
                                                    "Hello from Gemi! Previewing Orion $selectedOrionPersona neural voice output."
                                                com.example.voice.VoiceEngineMode.SYSTEM_TTS ->
                                                    "Hello from Gemi! Previewing Android Neural Text to Speech voice output."
                                                com.example.voice.VoiceEngineMode.MUTED ->
                                                    "Voice output is currently muted."
                                            }
                                            if (effectiveVoiceEngineMode == com.example.voice.VoiceEngineMode.MUTED) {
                                                android.widget.Toast.makeText(
                                                    context,
                                                    previewPhrase,
                                                    android.widget.Toast.LENGTH_SHORT
                                                ).show()
                                            } else {
                                                val spoken = com.example.voice.TextToSpeechManager.speakTestPreviewOnActiveInstance(
                                                    previewPhrase
                                                )
                                                if (!spoken) {
                                                    android.widget.Toast.makeText(
                                                        context,
                                                        "Voice preview queued: ${effectiveVoiceEngineMode.displayName}",
                                                        android.widget.Toast.LENGTH_SHORT
                                                    ).show()
                                                }
                                            }
                                        },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .defaultMinSize(minHeight = 48.dp)
                                            .minimumInteractiveComponentSize()
                                            .testTag("settings_unified_voice_preview_button")
                                    ) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                                            contentDescription = "Preview preferred neural voice output",
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = if (effectiveVoiceEngineMode == com.example.voice.VoiceEngineMode.GEMINI_ORION) {
                                                "Preview Voice Output (Orion · $selectedOrionPersona)"
                                            } else {
                                                "Preview Voice Output (${effectiveVoiceEngineMode.displayName})"
                                            }
                                        )
                                    }

                                    com.example.ui.components.LocalNeuralTtsEngineAndVoicePickerSection(
                                        onOpenNeuralVoicesSettings = onOpenNeuralVoicesSettings
                                    )

                                    com.example.ui.components.VoiceAndTtsHapticFeedbackSection(
                                        onOpenHapticManager = onOpenHapticManager
                                    )

                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .defaultMinSize(minHeight = 48.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = "Assistant Voice Responses",
                                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                                            )
                                            Text(
                                                text = "Enable automatic spoken audio output for assistant message replies",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        Switch(
                                            checked = assistantVoiceEnabled,
                                            onCheckedChange = onToggleAssistantVoice,
                                            modifier = Modifier
                                                .minimumInteractiveComponentSize()
                                                .testTag("settings_assistant_voice_enabled_switch")
                                        )
                                    }

                                    val settingsVoicePitch by com.example.util.AppSettingsManager.ttsSpeechPitch.collectAsStateWithLifecycle()
                                    val settingsPitchDescriptor = when {
                                        settingsVoicePitch <= 0.88f -> "Deep"
                                        settingsVoicePitch >= 1.15f -> "Bright"
                                        else -> "Natural"
                                    }
                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                text = "Voice Feedback Pitch (0.5x – 2.0x)",
                                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                                color = if (assistantVoiceEnabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                                            )
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                Text(
                                                    text = String.format(Locale.US, "%.2fx (%s)", settingsVoicePitch, settingsPitchDescriptor),
                                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                                    color = if (assistantVoiceEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.primary.copy(alpha = 0.38f)
                                                )
                                                TextButton(
                                                    onClick = {
                                                        com.example.voice.TextToSpeechManager.setSpeechPitchOnActiveInstance(
                                                            context = context,
                                                            pitch = com.example.util.AppSettingsManager.DEFAULT_TTS_SPEECH_PITCH
                                                        )
                                                    },
                                                    enabled = assistantVoiceEnabled && kotlin.math.abs(settingsVoicePitch - com.example.util.AppSettingsManager.DEFAULT_TTS_SPEECH_PITCH) > 0.01f,
                                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                                    modifier = Modifier
                                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                                        .minimumInteractiveComponentSize()
                                                        .testTag("settings_voice_pitch_reset_button")
                                                ) {
                                                    Text("Reset", style = MaterialTheme.typography.labelSmall)
                                                }
                                            }
                                        }
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .heightIn(min = 48.dp)
                                                .testTag("settings_voice_pitch_slider_touch_target"),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Slider(
                                                value = settingsVoicePitch,
                                                onValueChange = { nextPitch ->
                                                    val snapped = (nextPitch * 20f).roundToInt() / 20f
                                                    val clamped = snapped.coerceIn(
                                                        com.example.util.AppSettingsManager.MIN_TTS_SPEECH_PITCH,
                                                        com.example.util.AppSettingsManager.MAX_TTS_SPEECH_PITCH
                                                    )
                                                    com.example.voice.TextToSpeechManager.setSpeechPitchOnActiveInstance(context, clamped)
                                                },
                                                enabled = assistantVoiceEnabled,
                                                valueRange = com.example.util.AppSettingsManager.MIN_TTS_SPEECH_PITCH..com.example.util.AppSettingsManager.MAX_TTS_SPEECH_PITCH,
                                                steps = 29,
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .minimumInteractiveComponentSize()
                                                    .semantics {
                                                        contentDescription = "Voice Feedback Pitch slider for Gemini responses"
                                                    }
                                                    .testTag("settings_voice_pitch_slider")
                                            )
                                        }
                                        FlowRow(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalArrangement = Arrangement.spacedBy(4.dp)
                                        ) {
                                            listOf(
                                                "Deep 0.85x" to 0.85f,
                                                "Natural 1.00x" to 1.00f,
                                                "Bright 1.20x" to 1.20f
                                            ).forEach { (presetLabel, presetPitch) ->
                                                val selectedPreset = kotlin.math.abs(settingsVoicePitch - presetPitch) < 0.03f
                                                FilterChip(
                                                    selected = selectedPreset,
                                                    onClick = {
                                                        com.example.voice.TextToSpeechManager.setSpeechPitchOnActiveInstance(context, presetPitch)
                                                    },
                                                    enabled = assistantVoiceEnabled,
                                                    label = { Text(presetLabel, style = MaterialTheme.typography.labelSmall) },
                                                    modifier = Modifier
                                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                                        .minimumInteractiveComponentSize()
                                                        .testTag("settings_voice_pitch_preset_${presetLabel.substringBefore(' ').lowercase(Locale.US)}")
                                                )
                                            }
                                            FilledTonalButton(
                                                onClick = {
                                                    val spokePreview = com.example.voice.TextToSpeechManager.speakTestPreviewOnActiveInstance(
                                                        "Gemi voice pitch preview at ${String.format(Locale.US, "%.2f", settingsVoicePitch)} times."
                                                    )
                                                    if (!spokePreview) {
                                                        android.widget.Toast.makeText(
                                                            context,
                                                            "Voice Feedback Pitch set to ${String.format(Locale.US, "%.2fx", settingsVoicePitch)} for Gemini responses",
                                                            android.widget.Toast.LENGTH_SHORT
                                                        ).show()
                                                    }
                                                },
                                                enabled = assistantVoiceEnabled,
                                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                                modifier = Modifier
                                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                                    .minimumInteractiveComponentSize()
                                                    .testTag("settings_voice_pitch_preview_button")
                                            ) {
                                                Text("Preview", style = MaterialTheme.typography.labelSmall)
                                            }
                                        }
                                    }

                                    Column {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Text(
                                                text = "Assistant Voice Volume",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = if (assistantVoiceEnabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                                            )
                                            Text(
                                                text = "${(assistantVoiceVolume * 100).toInt()}%",
                                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                                color = if (assistantVoiceEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.primary.copy(alpha = 0.38f)
                                            )
                                        }
                                        Slider(
                                            value = assistantVoiceVolume,
                                            onValueChange = { v ->
                                                onSetAssistantVoiceVolume(v.coerceIn(0f, 1f))
                                            },
                                            enabled = assistantVoiceEnabled,
                                            valueRange = 0f..1f,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(32.dp)
                                                .testTag("settings_assistant_voice_volume_slider")
                                        )
                                    }

                                    Column {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Text(
                                                text = "App Sound Effects Volume",
                                                style = MaterialTheme.typography.labelSmall
                                            )
                                            Text(
                                                text = "${(masterVolume * 100).toInt()}%",
                                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                                color = MaterialTheme.colorScheme.primary
                                            )
                                        }
                                        Slider(
                                            value = masterVolume,
                                            onValueChange = { v ->
                                                onSetMasterVolume(v.coerceIn(0f, 1f))
                                            },
                                            valueRange = 0f..1f,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(32.dp)
                                                .testTag("settings_master_volume_slider")
                                        )
                                    }

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "Wake Snippet Recording Limit",
                                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium)
                                        )
                                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            listOf(2, 3, 5).forEach { sec ->
                                                FilterChip(
                                                    selected = autoStopLimitSec == sec,
                                                    onClick = { onSetAutoStopLimit(sec) },
                                                    label = { Text("${sec}s") },
                                                    modifier = Modifier.testTag("settings_auto_stop_${sec}s_chip")
                                                )
                                            }
                                        }
                                    }

                                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = "Persist New Chats by Default",
                                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                                            )
                                            Text(
                                                text = "Automatically save new chat sessions & category mappings to Room & Cloud",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        Switch(
                                            checked = defaultPersistenceEnabled,
                                            onCheckedChange = onToggleDefaultPersistence,
                                            modifier = Modifier.testTag("settings_default_persistence_switch")
                                        )
                                    }

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = "Preserve Disk Cache Across Sessions",
                                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                                            )
                                            Text(
                                                text = "Retain paged message history on disk when switching categories or chats",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        Switch(
                                            checked = preserveCacheAcrossSessions,
                                            onCheckedChange = onTogglePreserveCacheAcrossSessions,
                                            modifier = Modifier.testTag("settings_preserve_cache_switch")
                                        )
                                    }
                                }
                            }
                        }

                        if (matchesGeneral("hardware_shortcuts", "")) {
                            item(key = "settings_hardware_shortcuts_item") {
                                com.example.ui.components.HardwareShortcutsSettingsCard()
                            }
                        }

                        if (matchesGeneral("waveform_theme", "")) {
                            item(key = "settings_waveform_theme_item") {
                                com.example.ui.components.WaveformThemeSettingsCard()
                            }
                        }

                        if (matchesGeneral("listening_timeout", "")) {
                            item(key = "settings_listening_timeout_item") {
                                com.example.ui.components.ListeningTimeoutSettingsCard()
                            }
                        }

                        if (matchesGeneral("gesture_control", "")) {
                            item(key = "settings_gesture_control_item") {
                                com.example.ui.components.GestureControlSettingsCard()
                            }
                        }

                        if (matchesGeneral("voice_gesture_tutorial_replay", "")) {
                            item(key = "settings_voice_gesture_tutorial_replay_item") {
                                Card(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("settings_voice_tutorial_replay_card"),
                                    shape = RoundedCornerShape(18.dp),
                                    colors = CardDefaults.cardColors(
                                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                                    ),
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f))
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(16.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = stringResource(R.string.settings_replay_voice_tutorial_title),
                                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                                            )
                                            Text(
                                                text = stringResource(R.string.settings_replay_voice_tutorial_subtitle),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        Spacer(modifier = Modifier.width(12.dp))
                                        FilledTonalButton(
                                            onClick = {
                                                com.example.util.AppSettingsManager.setVoiceGestureTutorialCompleted(context, false)
                                                onReplayVoiceGestureTutorial?.invoke()
                                            },
                                            modifier = Modifier
                                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                                .minimumInteractiveComponentSize()
                                                .testTag("settings_replay_voice_tutorial_button")
                                        ) {
                                            Text(stringResource(R.string.settings_replay_voice_tutorial_button))
                                        }
                                    }
                                }
                            }
                        }

                        // Local Studio Storage Limit (DataStore + LocalStorageQuotaMonitor)
                        if (matchesGeneral("studio_storage_limit", "$currentStudioStorageLimitMb MB")) item {
                            com.example.ui.components.StorageLimitSettingsCard(
                                currentLimitMb = currentStudioStorageLimitMb,
                                onLimitChanged = { updatedLimitMb ->
                                    coroutineScope.launch {
                                        com.example.util.AppSettingsManager.setLocalStudioStorageLimitMb(
                                            context = context,
                                            limitMb = updatedLimitMb
                                        )
                                        studioStorageRefreshTick++
                                    }
                                },
                                usageBreakdown = studioStorageBreakdown,
                                wifiOnlyOffload = studioWifiOnlyOffload,
                                onWifiOnlyOffloadChanged = { wifiOnly ->
                                    coroutineScope.launch {
                                        com.example.util.AppSettingsManager.setStudioDriveUploadWifiOnly(
                                            context = context,
                                            wifiOnly = wifiOnly
                                        )
                                    }
                                },
                                onSyncAndPruneNow = {
                                    coroutineScope.launch {
                                        withContext(Dispatchers.IO) {
                                            runCatching {
                                                val monitor = com.example.util.LocalStorageQuotaMonitor(
                                                    context = context,
                                                    limitMb = currentStudioStorageLimitMb
                                                )
                                                val pruner = com.example.util.StudioStoragePruner(
                                                    context = context,
                                                    quotaMonitor = monitor
                                                )
                                                pruner.prune(triggerSource = "MANUAL_SYNC_AND_PRUNE")
                                            }
                                            com.example.util.StudioDriveOffloadWorker.enqueue(
                                                context = context,
                                                wifiOnly = studioWifiOnlyOffload
                                            )
                                        }
                                        studioStorageRefreshTick++
                                    }
                                },
                                onOpenDiagnosticsTab = {
                                    selectSettingsTab(com.example.ui.components.SettingsSectionTab.DIAGNOSTICS)
                                }
                            )
                        }

                        // RAM & Context Buffer Settings (100-Turn Watermark & Flush Hygiene)
                        if (matchesGeneral("two_tier_memory_buffer", "")) item {
                            val liveBufferedTurns = maxOf(bufferMetrics.activeTurnCount, bufferMetrics.bufferedUserTurnsCount)
                            val liveBufferedChars = maxOf(bufferMetrics.activeBufferCharsCount, bufferMetrics.bufferedUserCharsCount)
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("settings_memory_buffer_card"),
                                shape = RoundedCornerShape(18.dp),
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                                ),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.3f))
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(
                                            imageVector = Icons.Default.Tune,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Column {
                                            Text(
                                                text = stringResource(R.string.settings_ram_context_buffer_title),
                                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                                            )
                                            Text(
                                                text = stringResource(R.string.settings_ram_context_buffer_subtitle),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }

                                    Surface(
                                        shape = RoundedCornerShape(12.dp),
                                        color = MaterialTheme.colorScheme.surface,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Column(
                                            modifier = Modifier.padding(12.dp),
                                            verticalArrangement = Arrangement.spacedBy(4.dp)
                                        ) {
                                            Text(
                                                text = "Hot Window Limit: ${bufferMetrics.hotBufferSizeLimit} messages • Active Resident Count: ${bufferMetrics.hotMemoryCount} messages",
                                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                                                color = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.testTag("settings_buffer_telemetry_text")
                                            )
                                            Text(
                                                text = stringResource(
                                                    R.string.turn_buffer_status_format,
                                                    liveBufferedTurns,
                                                    effectiveMaxBufferTurns,
                                                    effectiveLowWatermark,
                                                    effectiveHighWatermark
                                                ),
                                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                                                color = MaterialTheme.colorScheme.onSurface,
                                                modifier = Modifier.testTag("settings_ram_context_buffer_telemetry_text")
                                            )
                                            Text(
                                                text = "Total Persisted Messages: ${bufferMetrics.totalDiskCount} • Incoming AI Turns: ${bufferMetrics.incomingDiskCount} • Outgoing User Turns: ${bufferMetrics.bufferedUserTurnsCount}/$effectiveMaxBufferTurns • Pinned Turns: ${bufferMetrics.pinnedTurnsCount}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                            Text(
                                                text = "Rolling User Turn Buffer: $liveBufferedTurns / $effectiveMaxBufferTurns turns • Floor $effectiveLowWatermark | High $effectiveHighWatermark ($liveBufferedChars / ${bufferMetrics.maxUserBufferChars} chars)",
                                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                                color = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.testTag("settings_rolling_user_buffer_text")
                                            )
                                        }
                                    }

                                    com.example.ui.components.BufferCeilingSelectorControls(
                                        selectedCeiling = effectiveMaxBufferTurns,
                                        onSelectCeiling = { chosenCeiling ->
                                            com.example.util.AppSettingsManager.setMaxBufferTurns(context, chosenCeiling)
                                            onSetMaxBufferTurns?.invoke(chosenCeiling)
                                            onSetUserTurnBufferLimit?.invoke(chosenCeiling)
                                        },
                                        tagPrefix = "settings"
                                    )

                                    FilledTonalButton(
                                        onClick = onFlushRamAndDiskBuffer,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .defaultMinSize(minHeight = 48.dp)
                                            .testTag("settings_flush_ram_buffer_button")
                                    ) {
                                        Icon(Icons.Default.DeleteSweep, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(stringResource(R.string.settings_flush_ram_and_disk_button))
                                    }

                                    FilledTonalButton(
                                        onClick = onClearActiveInMemoryBuffer,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .defaultMinSize(minHeight = 48.dp)
                                            .testTag("settings_clear_active_ram_window_button")
                                    ) {
                                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Clear Active RAM Window (Clear Active In-Memory Buffer)")
                                    }

                                    OutlinedButton(
                                        onClick = onPurgeStagedDiskCache,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .defaultMinSize(minHeight = 48.dp)
                                            .testTag("settings_purge_ephemeral_disk_cache_button")
                                    ) {
                                        Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Purge Ephemeral Disk Cache (Purge Staged Disk Cache)")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsSearchAndCategoryFilterBar(
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    selectedCategory: SettingsFilterCategory,
    onSelectCategory: (SettingsFilterCategory) -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 2.dp,
        modifier = modifier
            .fillMaxWidth()
            .testTag("settings_search_and_filter_bar")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = onSearchQueryChange,
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Default.Search,
                        contentDescription = "Search settings"
                    )
                },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(
                            onClick = { onSearchQueryChange("") },
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("settings_search_clear_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Clear,
                                contentDescription = "Clear Settings Search"
                            )
                        }
                    }
                },
                placeholder = {
                    Text(
                        text = stringResource(R.string.settings_search_placeholder),
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("settings_search_input")
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .testTag("settings_category_chips_row"),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                SettingsFilterCategory.entries.forEach { category ->
                    val selected = selectedCategory == category
                    FilterChip(
                        selected = selected,
                        onClick = { onSelectCategory(category) },
                        label = {
                            Text(
                                text = category.displayLabel,
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                                )
                            )
                        },
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag(category.chipTestTag)
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingsSearchEmptyResetCard(
    searchQuery: String,
    selectedCategory: SettingsFilterCategory,
    onReset: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("settings_search_empty_state"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Search,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(32.dp)
            )
            Text(
                text = stringResource(R.string.settings_filter_empty_title),
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
            )
            Text(
                text = buildString {
                    append("Category: ${selectedCategory.displayLabel}")
                    if (searchQuery.isNotBlank()) append(" • Query: \"$searchQuery\"")
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            FilledTonalButton(
                onClick = onReset,
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .minimumInteractiveComponentSize()
                    .testTag("settings_search_reset_button")
            ) {
                Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(stringResource(R.string.settings_filter_reset_button))
            }
        }
    }
}

@Composable
private fun ColorPaletteAndAppearanceSettingsCard(
    selectedPalette: com.example.ui.theme.AppColorPalette,
    selectedTheme: com.example.ui.theme.AppTheme,
    onSelectPalette: (com.example.ui.theme.AppColorPalette) -> Unit,
    onSelectTheme: (com.example.ui.theme.AppTheme) -> Unit
) {
    val extendedColors = com.example.ui.theme.LocalGemiExtendedColors.current
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("settings_color_palette_card"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.42f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Tune,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column {
                        Text(
                            text = stringResource(R.string.settings_color_palette_title),
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = stringResource(R.string.settings_color_palette_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // Palette Option 1: Hunter Green, Yellow & Blue (Default)
            PaletteOptionSelectionCard(
                palette = com.example.ui.theme.AppColorPalette.HUNTER_GREEN_YELLOW_BLUE,
                title = stringResource(R.string.settings_palette_hunter_title),
                subtitle = stringResource(R.string.settings_palette_hunter_subtitle),
                isSelected = selectedPalette == com.example.ui.theme.AppColorPalette.HUNTER_GREEN_YELLOW_BLUE,
                swatchColors = listOf(
                    com.example.ui.theme.HunterDarkBackground,
                    com.example.ui.theme.HunterDarkPrimary,
                    com.example.ui.theme.HunterDarkWakeYellow,
                    com.example.ui.theme.HunterLightHeaderGreen
                ),
                onClick = {
                    onSelectPalette(com.example.ui.theme.AppColorPalette.HUNTER_GREEN_YELLOW_BLUE)
                },
                testTag = "settings_palette_card_hunter"
            )

            // Palette Option 2: Midnight Blue & Teal (Alternate)
            PaletteOptionSelectionCard(
                palette = com.example.ui.theme.AppColorPalette.MIDNIGHT_BLUE_TEAL,
                title = stringResource(R.string.settings_palette_midnight_title),
                subtitle = stringResource(R.string.settings_palette_midnight_subtitle),
                isSelected = selectedPalette == com.example.ui.theme.AppColorPalette.MIDNIGHT_BLUE_TEAL,
                swatchColors = listOf(
                    com.example.ui.theme.MidnightDarkBackground,
                    com.example.ui.theme.MidnightDarkPrimary,
                    com.example.ui.theme.MidnightLightBackground,
                    com.example.ui.theme.MidnightLightPrimary
                ),
                onClick = {
                    onSelectPalette(com.example.ui.theme.AppColorPalette.MIDNIGHT_BLUE_TEAL)
                },
                testTag = "settings_palette_card_midnight"
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

            Text(
                text = stringResource(R.string.settings_appearance_mode_label),
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = if (extendedColors.isDark) extendedColors.wakeWordHighlight else extendedColors.headerAndCompactPill
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilterChip(
                    selected = selectedTheme == com.example.ui.theme.AppTheme.SYSTEM,
                    onClick = { onSelectTheme(com.example.ui.theme.AppTheme.SYSTEM) },
                    label = {
                        Text(
                            text = stringResource(R.string.settings_theme_mode_system),
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1
                        )
                    },
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("settings_theme_chip_system")
                )
                FilterChip(
                    selected = selectedTheme == com.example.ui.theme.AppTheme.DARK,
                    onClick = { onSelectTheme(com.example.ui.theme.AppTheme.DARK) },
                    label = {
                        Text(
                            text = stringResource(R.string.settings_theme_mode_dark),
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    modifier = Modifier
                        .weight(1.15f)
                        .defaultMinSize(minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("settings_theme_chip_dark")
                )
                FilterChip(
                    selected = selectedTheme == com.example.ui.theme.AppTheme.LIGHT,
                    onClick = { onSelectTheme(com.example.ui.theme.AppTheme.LIGHT) },
                    label = {
                        Text(
                            text = stringResource(R.string.settings_theme_mode_light),
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1
                        )
                    },
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("settings_theme_chip_light")
                )
            }

            val studioContext = LocalContext.current
            val studioThemeState by com.example.ui.theme.ThemePreferenceRepository.themeState.collectAsState()
            var showThemeStudioSheet by remember { mutableStateOf(false) }

            FilledTonalButton(
                onClick = { showThemeStudioSheet = true },
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .minimumInteractiveComponentSize()
                    .testTag("settings_open_theme_studio_button")
            ) {
                Icon(
                    imageVector = Icons.Default.Palette,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Theme & Wallpaper Studio (${studioThemeState.palette.displayName})",
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (showThemeStudioSheet) {
                com.example.ui.components.ThemePickerBottomSheet(
                    visible = true,
                    initialState = studioThemeState,
                    onApply = { nextState ->
                        com.example.ui.theme.ThemePreferenceRepository.saveThemeCustomizationAsync(
                            studioContext,
                            nextState
                        )
                    },
                    onDismiss = { showThemeStudioSheet = false }
                )
            }
        }
    }
}

@Composable
private fun PaletteOptionSelectionCard(
    palette: com.example.ui.theme.AppColorPalette,
    title: String,
    subtitle: String,
    isSelected: Boolean,
    swatchColors: List<Color>,
    onClick: () -> Unit,
    testTag: String
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = if (isSelected) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.55f)
        },
        border = BorderStroke(
            width = if (isSelected) 2.dp else 1.dp,
            color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline.copy(alpha = 0.55f)
        ),
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 56.dp)
            .minimumInteractiveComponentSize()
            .testTag(testTag)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = if (isSelected) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.surface
                        }
                    ) {
                        Text(
                            text = if (isSelected) "ACTIVE" else palette.shortBadge,
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = if (isSelected) {
                                MaterialTheme.colorScheme.onPrimary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                        )
                    }
                }
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Spacer(modifier = Modifier.width(10.dp))

            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                swatchColors.forEach { swatch ->
                    Box(
                        modifier = Modifier
                            .size(18.dp)
                            .clip(CircleShape)
                            .background(swatch)
                    )
                }
            }
        }
    }
}

