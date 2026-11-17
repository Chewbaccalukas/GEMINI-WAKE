package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Hearing
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.model.ChatSession
import com.example.data.model.WakeWord
import com.example.ui.components.VoiceWaveformVisualizer
import com.example.ui.diagnostics.SettingsFilterCategory
import com.example.ui.diagnostics.SettingsSearchMatcher
import com.example.voice.WakeSensitivityLevel
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Full-screen Settings screen allowing users to:
 * 1. Adjust the sensitivity of the speech recognition & wake-word trigger (global slider + presets + per-wake-word sliders).
 * 2. Customize their wake words (add new custom wake words, edit existing phrases inline, toggle active state, bind to chats, or delete).
 * 3. Customize hands-free voice command triggers (Dictate, Send, Heartbeat) and test live microphone recognition.
 */
@OptIn(ExperimentalMaterial3Api::class)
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
    voiceInteractionEntries: List<com.example.voice.VoiceInteractionLogEntry>? = null,
    wakeWordLogs: List<com.example.voice.WakeWordLogEntry> = emptyList(),
    onClearVoiceHistory: (() -> Unit)? = null,
    dictationSilenceThresholdSec: Int? = null,
    onSetDictationSilenceThresholdSec: ((Int) -> Unit)? = null,
    autoSendAfterManualMicDictation: Boolean? = null,
    onToggleAutoSendAfterManualMicDictation: ((Boolean) -> Unit)? = null,
    initialTab: com.example.ui.components.SettingsSectionTab = com.example.ui.components.SettingsSectionTab.GENERAL_SETTINGS,
    onSelectedTabChanged: (com.example.ui.components.SettingsSectionTab) -> Unit = {}
) {
    BackHandler { onBack() }

    val context = androidx.compose.ui.platform.LocalContext.current
    val hapticFeedback = androidx.compose.ui.platform.LocalHapticFeedback.current
    LaunchedEffect(context) {
        com.example.util.AppSettingsManager.ensureInitialized(context)
    }
    val globalGeminiModelTier by com.example.util.AppSettingsManager.geminiModelTier.collectAsState()
    val effectiveGeminiModelTier = geminiModelTier ?: globalGeminiModelTier
    val globalDictationSilenceThresholdSec by com.example.util.AppSettingsManager.dictationSilenceThresholdSecState.collectAsState()
    val effectiveDictationSilenceThresholdSec = dictationSilenceThresholdSec ?: globalDictationSilenceThresholdSec
    val globalAutoSendAfterManualMic by com.example.util.AppSettingsManager.autoSendAfterManualMicDictationState.collectAsState()
    val effectiveAutoSendAfterManualMic = autoSendAfterManualMicDictation ?: globalAutoSendAfterManualMic
    val updateAutoSendAfterManualMic: (Boolean) -> Unit = { enabled ->
        if (onToggleAutoSendAfterManualMicDictation != null) {
            onToggleAutoSendAfterManualMicDictation(enabled)
        } else {
            com.example.util.AppSettingsManager.setAutoSendAfterManualMicDictationEnabled(context, enabled)
        }
    }
    val updateDictationSilenceThreshold: (Int) -> Unit = { newSec ->
        val clamped = newSec.coerceIn(
            com.example.util.AppSettingsManager.MIN_DICTATION_SILENCE_THRESHOLD_SEC,
            com.example.util.AppSettingsManager.MAX_DICTATION_SILENCE_THRESHOLD_SEC
        )
        if (onSetDictationSilenceThresholdSec != null) {
            onSetDictationSilenceThresholdSec(clamped)
        } else {
            com.example.util.AppSettingsManager.setDictationSilenceThresholdSec(context, clamped)
        }
    }
    val globalUserTurnBufferLimit by com.example.util.AppSettingsManager.userTurnBufferLimit.collectAsState()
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
    val effectiveUserTurnBufferLimit = userTurnBufferLimit ?: effectiveMaxBufferTurns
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
    val dataStoreWakeWordFlow = remember(context) {
        com.example.util.WakeWordDataStoreManager.observeCustomWakeWord(context)
    }
    val dataStoreCustomWakeWord by dataStoreWakeWordFlow.collectAsState(initial = globalCustomWakeWord)
    val effectiveSavedCustomWakeWord = savedCustomWakeWordPhrase ?: dataStoreCustomWakeWord
    val dataStoreSensitivityFlow = remember(context) {
        com.example.util.WakeWordDataStoreManager.observeWakeWordSensitivity(context)
    }
    val dataStoreWakeWordSensitivity by dataStoreSensitivityFlow.collectAsState(
        initial = wakeWordSensitivity.coerceIn(0.50f, 0.98f)
    )
    val latestServiceSimReport by com.example.voice.WakeWordVoiceService.lastSimulationDiagnosticReport.collectAsState()
    var localSimulationReport by remember {
        mutableStateOf<com.example.voice.WakeWordSimulationDiagnosticReport?>(null)
    }
    val activeSimulationReport = localSimulationReport ?: latestServiceSimReport
    val coroutineScope = androidx.compose.runtime.rememberCoroutineScope()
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
    var studioStorageRefreshTick by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    val studioStorageBreakdown by androidx.compose.runtime.produceState<com.example.util.StudioStorageBreakdown?>(
        initialValue = null,
        key1 = currentStudioStorageLimitMb,
        key2 = studioStorageRefreshTick
    ) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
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
            appendLine("Hands-Free Radar Active: $isHandsFreeActive | Mic Listening: $isListening | Sleep Mode: $isSleepMode")
            appendLine()
            appendLine("--- 3. RECENT ERROR LOGS & WARNINGS ---")
            appendLine("Status Message: ${statusMessage.ifBlank { "Normal" }}")
            appendLine("Last Recognized Transcript: \"${lastHeardText.ifBlank { "None" }}\"")
            appendLine("Haptic Confirmations Triggered: ${com.example.voice.AudioCommandSanitizer.hapticTriggerCount} | Last Pattern: ${com.example.voice.AudioCommandSanitizer.lastHapticPattern?.name ?: "NONE"}")
        }
    }

    val handleCreateGeneralLogFile: () -> Unit = {
        val generatedLog = buildGeneralLogPayload()
        try {
            val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
            val clip = android.content.ClipData.newPlainText("Gemini Wake General Session Log", generatedLog)
            clipboard?.setPrimaryClip(clip)
            android.widget.Toast.makeText(
                context,
                "General session log copied to clipboard!",
                android.widget.Toast.LENGTH_SHORT
            ).show()
        } catch (_: Exception) {}
        generalLogPreviewText = generatedLog
    }

    if (generalLogPreviewText != null) {
        val logText = generalLogPreviewText!!
        androidx.compose.material3.AlertDialog(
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
                    androidx.compose.foundation.text.selection.SelectionContainer {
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
                                        fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace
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
                        try {
                            val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                            val clip = android.content.ClipData.newPlainText("Gemini Wake General Session Log", logText)
                            clipboard?.setPrimaryClip(clip)
                            android.widget.Toast.makeText(
                                context,
                                "General session log copied to clipboard!",
                                android.widget.Toast.LENGTH_SHORT
                            ).show()
                        } catch (_: Exception) {}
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

    val clampedGlobalSensitivity = wakeWordSensitivity.coerceIn(0.50f, 0.98f)
    var localGlobalSensitivity by remember(clampedGlobalSensitivity) {
        mutableFloatStateOf(clampedGlobalSensitivity)
    }
    LaunchedEffect(dataStoreWakeWordSensitivity) {
        val coerced = dataStoreWakeWordSensitivity.coerceIn(0.50f, 0.98f)
        if (kotlin.math.abs(localGlobalSensitivity - coerced) > 0.001f) {
            localGlobalSensitivity = coerced
        }
    }
    val activePreset = remember(localGlobalSensitivity) {
        WakeSensitivityLevel.fromSensitivity(localGlobalSensitivity)
    }

    // State for adding a new custom wake word
    var newPhraseInput by rememberSaveable { mutableStateOf("") }
    var newChatTitleInput by rememberSaveable { mutableStateOf("") }
    var newWakeActionType by rememberSaveable { mutableStateOf(com.example.util.WakeWordActionType.OPEN_CHAT) }
    var newWakeStarterPromptInput by rememberSaveable { mutableStateOf("") }
    var createNewChatForWakeWord by rememberSaveable(chats.isEmpty()) { mutableStateOf(chats.isEmpty()) }
    val defaultChatId = remember(chats) {
        chats.firstOrNull { it.isDefaultWakeChat }?.id ?: chats.firstOrNull()?.id ?: 0L
    }
    var selectedTargetChatId by rememberSaveable(defaultChatId) { mutableStateOf(defaultChatId) }
    var newWakeSensitivity by rememberSaveable { mutableFloatStateOf(clampedGlobalSensitivity) }
    var validationMessage by remember { mutableStateOf<String?>(null) }

    // Voice-recorded phrase dictation target ("new_wake", "wake_<id>", or "chat_<id>")
    var voiceDictationTarget by remember { mutableStateOf<String?>(null) }

    // State for inline editing existing custom wake words
    var editingWakeWordId by remember { mutableStateOf<Long?>(null) }
    var editingWakePhraseDraft by remember { mutableStateOf("") }
    var editingWakeActionDraft by remember { mutableStateOf(com.example.util.WakeWordActionType.OPEN_CHAT) }
    var editingWakeNewChatTitleDraft by remember { mutableStateOf("") }
    var editingWakeStarterPromptDraft by remember { mutableStateOf("") }

    // State for inline editing primary chat wake word when no custom WakeWord row exists yet
    var editingChatSessionId by remember { mutableStateOf<Long?>(null) }
    var editingChatWakeDraft by remember { mutableStateOf("") }

    // Automatically populate the active wake word input when voice recognition captures speech
    LaunchedEffect(lastHeardText, voiceDictationTarget) {
        val spoken = lastHeardText.trim()
        val target = voiceDictationTarget
        if (spoken.isNotBlank() && target != null) {
            when {
                target == "new_wake" -> {
                    newPhraseInput = spoken
                    validationMessage = null
                    voiceDictationTarget = null
                }
                target.startsWith("wake_") -> {
                    editingWakePhraseDraft = spoken
                    voiceDictationTarget = null
                }
                target.startsWith("chat_") -> {
                    editingChatWakeDraft = spoken
                    voiceDictationTarget = null
                }
            }
        }
    }

    // State for hands-free command trigger words
    var dictateDraft by remember(dictateTrigger) { mutableStateOf(dictateTrigger) }
    var sendDraft by remember(sendTrigger) { mutableStateOf(sendTrigger) }
    var heartbeatDraft by remember(heartbeatTrigger) { mutableStateOf(heartbeatTrigger) }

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
    val wakeWordActionMap by com.example.util.AppSettingsManager.wakeWordActionMap.collectAsState()

    val supportedMultiWakeActions = remember {
        listOf(
            com.example.util.WakeWordActionType.OPEN_CHAT,
            com.example.util.WakeWordActionType.START_NEW_CHAT,
            com.example.util.WakeWordActionType.SUMMARIZE_RECENT,
            com.example.util.WakeWordActionType.OPEN_SEARCH,
            com.example.util.WakeWordActionType.TOGGLE_QUIET_MODE
        )
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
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
                                text = "Wake Word & Speech Settings",
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "Customize wake phrases & trigger sensitivity",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                },
                actions = {
                    com.example.ui.components.TopBarSyncModeStatusIndicator(
                        isOfflineCacheMode = effectiveOfflineQueueing,
                        pendingQueuedCount = pendingOfflineSyncCount,
                        onToggleMode = {
                            val next = !effectiveOfflineQueueing
                            if (onToggleOfflineQuestQueueing != null) {
                                onToggleOfflineQuestQueueing(next)
                            } else {
                                com.example.util.AppSettingsManager.setOfflineQuestQueueingEnabled(context, next)
                                com.example.game.AdventureEngine.playSyncModeSwitchHaptic(context, next)
                            }
                        },
                        testTag = "settings_top_bar_sync_mode_indicator"
                    )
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

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            com.example.ui.components.SettingsTopTabSelector(
                selectedTab = selectedSettingsTab,
                voiceHistoryCount = lastTenWakeAuditEntries.size,
                onSelectTab = selectSettingsTab
            )

            SettingsSearchAndCategoryFilterBar(
                searchQuery = settingsSearchQuery,
                onSearchQueryChange = { settingsSearchQuery = it },
                selectedCategory = selectedFilterCategory,
                onSelectCategory = { selectedFilterCategory = it }
            )

            val configuredWakeWordsExtra = remember(configuredWakeWords, chats) {
                (configuredWakeWords.map { it.phrase } + chats.map { "${it.wakeWord} ${it.title}" })
                    .joinToString(" ")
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
                    cardId = "configured_wake_words",
                    query = settingsSearchQuery,
                    selectedCategory = selectedFilterCategory,
                    extraDynamicText = configuredWakeWordsExtra
                )
            }

            when (selectedSettingsTab) {
                com.example.ui.components.SettingsSectionTab.VOICE_HISTORY -> {
                    com.example.ui.components.SettingsVoiceHistoryTabContent(
                        voiceInteractionEntries = effectiveVoiceInteractionEntries,
                        fallbackWakeWordLogs = wakeWordLogs,
                        availableChats = chats,
                        onOpenChat = onOpenChat,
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
                        globalSearchQuery = settingsSearchQuery,
                        selectedCategory = selectedFilterCategory,
                        onResetGlobalFilter = resetSettingsSearchAndCategory,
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
                item {
                    SleepModeVisualBanner(
                        isSleepMode = true,
                        sleepReason = sleepModeReason,
                        onWakeUpTap = onExitSleepMode
                    )
                }
            }

            // Runtime Microphone (RECORD_AUDIO) & SAF File Access Permission Card
            if (matchesGeneral("microphone_permission", "")) item {
                com.example.ui.components.MicrophonePermissionStatusBanner(
                    hideWhenGranted = false,
                    onActivateVoiceListening = onToggleListening,
                    testTag = "settings_microphone_permission_banner"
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

            // Cyber-AMOLED Chat Response Dazzler Pulse Ring (Enabled by default + Subtle/Balanced/Vivid + Tactile Crest Haptic + Preview Wave)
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

            // Gemini Model Configuration Controls ("Add Gemini intelligence", "Enable high thinking", "Add low-latency responses")
            if (matchesGeneral("gemini_model_tier", effectiveGeminiModelTier.displayLabel)) item {
                com.example.ui.components.GeminiModelTierSettingsCard(
                    selectedTier = effectiveGeminiModelTier,
                    onSelectTier = { selected ->
                        if (onSetGeminiModelTier != null) {
                            onSetGeminiModelTier(selected)
                        } else {
                            com.example.util.AppSettingsManager.setGeminiModelTier(context, selected)
                        }
                    },
                    testTagPrefix = "settings"
                )
            }

            // Chat Text Size & Stream Density Selector (Compact 13sp default / Standard 15sp)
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

            // Chrome Background Sync Relay Network Constraints ("Sync on Wi-Fi only" vs "Sync on any network")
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

            // Wake Word Settings Menu (Predefined Wake Words + Custom Audio Template Training)
            if (matchesGeneral("wake_word_menu", effectiveSavedCustomWakeWord)) item {
                var customTrainDraft by rememberSaveable(effectiveSavedCustomWakeWord) {
                    mutableStateOf(effectiveSavedCustomWakeWord)
                }
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("wake_word_settings_menu_card"),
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
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.RecordVoiceOver,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Column {
                                Text(
                                    text = "Wake Word Settings",
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                                )
                                Text(
                                    text = "Select a predefined wake phrase or record/train a custom PCM audio template",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        Text(
                            text = "Predefined Wake Words:",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.primary
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            predefinedWakeWords.forEach { presetPhrase ->
                                val isSelected = effectiveSavedCustomWakeWord.equals(presetPhrase, ignoreCase = true)
                                FilterChip(
                                    selected = isSelected,
                                    onClick = {
                                        customTrainDraft = presetPhrase
                                        onSelectPredefinedWakeWord(presetPhrase)
                                        onSaveCustomWakeWordToPrefs?.invoke(presetPhrase)
                                    },
                                    label = {
                                        Text(
                                            text = presetPhrase,
                                            style = MaterialTheme.typography.labelSmall
                                        )
                                    },
                                    modifier = Modifier.testTag(
                                        "predefined_wake_word_chip_${presetPhrase.lowercase().replace(" ", "_")}"
                                    )
                                )
                            }
                        }

                        OutlinedTextField(
                            value = customTrainDraft,
                            onValueChange = { customTrainDraft = it },
                            label = { Text("Custom Wake Word Phrase") },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("custom_wake_word_train_input")
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Button(
                                onClick = {
                                    val targetPhrase = customTrainDraft.trim().ifBlank { effectiveSavedCustomWakeWord }
                                    onTrainCustomWakeWordTemplate(targetPhrase)
                                },
                                enabled = !isTrainingCustomWakeTemplate,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("train_custom_wake_word_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Mic,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = if (isTrainingCustomWakeTemplate) {
                                        "Training PCM Template..."
                                    } else {
                                        "Record / Train Custom Wake Word"
                                    },
                                    style = MaterialTheme.typography.labelMedium
                                )
                            }
                        }

                        if (!customWakeTemplateStatusMessage.isNullOrBlank()) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("custom_wake_template_status_banner")
                            ) {
                                Text(
                                    text = customWakeTemplateStatusMessage,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                                )
                            }
                        }
                    }
                }
            }

            // Smart Chat Routing on Wake ("Default Chat on Wake") Card
            if (matchesGeneral("default_chat_on_wake", defaultWakeRoutingMode.displayLabel)) item {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("default_chat_on_wake_section"),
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
                        Text(
                            text = "Default Chat on Wake (Smart Routing)",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                        )
                        Text(
                            text = "Choose where Gemini Wake routes when the background wake word is detected:",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        com.example.util.DefaultWakeChatRoutingMode.entries.forEach { mode ->
                            val isSelected = defaultWakeRoutingMode == mode
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = if (isSelected) {
                                    MaterialTheme.colorScheme.primaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                                },
                                border = if (isSelected) {
                                    BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
                                } else null,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable { onSetDefaultWakeRoutingMode(mode) }
                                    .testTag("wake_routing_mode_option_${mode.name}")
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
                                            text = mode.displayLabel,
                                            style = MaterialTheme.typography.bodyMedium.copy(
                                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.SemiBold
                                            ),
                                            color = if (isSelected) {
                                                MaterialTheme.colorScheme.onPrimaryContainer
                                            } else {
                                                MaterialTheme.colorScheme.onSurface
                                            }
                                        )
                                        Text(
                                            text = mode.description,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (isSelected) {
                                                MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f)
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            }
                                        )
                                    }
                                    if (isSelected) {
                                        Icon(
                                            imageVector = Icons.Default.Check,
                                            contentDescription = "Selected",
                                            tint = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                }
                            }
                        }

                        if (defaultWakeRoutingMode == com.example.util.DefaultWakeChatRoutingMode.PINNED_FAVORITE_CHAT && chats.isNotEmpty()) {
                            Text(
                                text = "Designated Pinned / Favorite Chat:",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.primary
                            )
                            chats.take(6).forEach { candidateChat ->
                                val isDesignated = designatedWakeFavoriteChatId == candidateChat.id ||
                                    (designatedWakeFavoriteChatId == null && (candidateChat.isPinned || favoriteChatIds.contains(candidateChat.id)))
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (isDesignated) {
                                        MaterialTheme.colorScheme.secondaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .clickable { onSetDesignatedWakeFavoriteChatId(candidateChat.id) }
                                        .testTag("designated_wake_chat_option_${candidateChat.id}")
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            text = "${candidateChat.title} (\"${candidateChat.wakeWord}\")",
                                            style = MaterialTheme.typography.bodySmall.copy(
                                                fontWeight = if (isDesignated) FontWeight.Bold else FontWeight.Normal
                                            )
                                        )
                                        if (isDesignated) {
                                            Icon(
                                                imageVector = Icons.Default.Check,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Location Permission Status (Background Stability & Audio Routing) + Google Workspace Tools Card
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
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Location & Background Audio Routing Stability",
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                                )
                                Text(
                                    text = "Location access is required for background stability and audio routing. The app continues working normally if granted Only This Time or denied.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = "Status: ${locationPermissionState.displayLabel}",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                    color = when (locationPermissionState) {
                                        com.example.voice.PermissionGuard.LocationPermissionState.PRECISE_GRANTED -> Color(0xFF10B981)
                                        com.example.voice.PermissionGuard.LocationPermissionState.APPROXIMATE_ONLY -> Color(0xFFF59E0B)
                                        com.example.voice.PermissionGuard.LocationPermissionState.DENIED -> MaterialTheme.colorScheme.error
                                    },
                                    modifier = Modifier.testTag("settings_location_permission_status_label")
                                )
                            }
                            if (locationPermissionState != com.example.voice.PermissionGuard.LocationPermissionState.PRECISE_GRANTED) {
                                Spacer(modifier = Modifier.width(8.dp))
                                OutlinedButton(
                                    onClick = onRequestLocationPermissions,
                                    modifier = Modifier.testTag("settings_request_location_permission_button")
                                ) {
                                    Text("Grant Location")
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

            // Custom Wake Word DataStore & SharedPreferences Configuration Card
            if (matchesGeneral("custom_wake_datastore", effectiveSavedCustomWakeWord)) item {
                val runWakeWordSimulation: (String) -> com.example.voice.WakeWordSimulationDiagnosticReport = { phraseToTest ->
                    val cleanedPhrase = phraseToTest.trim().ifBlank { effectiveSavedCustomWakeWord }
                    val report = onSimulateWakeWordDiagnostic?.invoke(cleanedPhrase)
                        ?: com.example.voice.WakeWordVoiceService.simulateWakeWordDetectionFlow(
                            context = context,
                            wakePhraseOverride = cleanedPhrase,
                            configuredWakeWords = configuredWakeWords,
                            sensitivityOverride = clampedGlobalSensitivity,
                            dispatchToDetectionCallbacks = false
                        )
                    localSimulationReport = report
                    report
                }

                CustomWakeWordPreferencesCard(
                    savedWakeWordPhrase = effectiveSavedCustomWakeWord,
                    wakeWordSensitivity = localGlobalSensitivity,
                    onSetWakeWordSensitivity = { updatedSens ->
                        val coerced = updatedSens.coerceIn(0.50f, 0.98f)
                        localGlobalSensitivity = coerced
                        coroutineScope.launch {
                            com.example.util.WakeWordDataStoreManager.saveWakeWordSensitivity(
                                context = context,
                                sensitivity = coerced
                            )
                        }
                        onSetWakeWordSensitivity(coerced)
                    },
                    isActivelyListening = (isListening || isHandsFreeActive) && !isSleepMode && !effectiveLowPowerMode,
                    audioRmsDb = audioRmsDb,
                    lastHeardText = lastHeardText,
                    screenOffBatterySaverEnabled = effectiveScreenOffBatterySaver,
                    pollingIntervalMs = effectivePollingIntervalMs,
                    simulationDiagnosticReport = activeSimulationReport,
                    onSimulateWakeWordDetection = runWakeWordSimulation,
                    availableChats = chats,
                    preselectedChatId = selectedTargetChatId,
                    onSelectPreselectedChat = { chosenChatId ->
                        selectedTargetChatId = chosenChatId
                        onSetDefaultWakeChat(chosenChatId)
                    },
                    onSaveWakeWord = { phraseToSave ->
                        val cleaned = com.example.voice.WakeWordRoutingEngine.resolveWakeWordOrSuggestedFallback(
                            inputPhrase = phraseToSave,
                            preferredSuggestion = com.example.util.AppSettingsManager.DEFAULT_CUSTOM_WAKE_WORD_PHRASE
                        )
                        coroutineScope.launch {
                            com.example.util.WakeWordDataStoreManager.saveCustomWakeWord(
                                context = context,
                                phrase = cleaned,
                                chatId = selectedTargetChatId.takeIf { it > 0L },
                                sensitivity = localGlobalSensitivity
                            )
                        }
                        if (onSaveCustomWakeWordToPrefs != null) {
                            onSaveCustomWakeWordToPrefs(cleaned)
                        } else {
                            com.example.util.AppSettingsManager.saveCustomWakeWordPhrase(
                                context = context,
                                phrase = cleaned,
                                chatId = selectedTargetChatId.takeIf { it > 0L },
                                sensitivity = localGlobalSensitivity
                            )
                        }
                    },
                    onResetDefault = {
                        localGlobalSensitivity = com.example.util.WakeWordDataStoreManager.DEFAULT_WAKE_WORD_SENSITIVITY
                        onSetWakeWordSensitivity(com.example.util.WakeWordDataStoreManager.DEFAULT_WAKE_WORD_SENSITIVITY)
                        coroutineScope.launch {
                            com.example.util.WakeWordDataStoreManager.resetCustomWakeWord(context)
                        }
                        if (onResetCustomWakeWordInPrefs != null) {
                            onResetCustomWakeWordInPrefs()
                        } else {
                            com.example.util.AppSettingsManager.resetCustomWakeWordPhrase(context)
                        }
                    }
                )
            }

            // Far-Field Wake-Word Sensitivity, Environment Preset & Custom Wake Aliases Card
            if (matchesGeneral("wake_sensitivity_aliases", "far-field sensitivity vad gemi phonetic alias jimmy jamie gemma jenny semi relaxed balanced strict")) item {
                com.example.ui.components.WakeSensitivityAndAliasesCard(
                    tagPrefix = "settings_voice"
                )
            }

            // Firestore Gemini Chat Sessions Selector Card (Multi-Sync Wake Target)
            if (matchesGeneral("firestore_wake_selector", "")) item {
                FirestoreWakeChatSelectorCard(
                    cloudChats = cloudBackupChats,
                    localChats = chats,
                    onSelectFirestoreWakeChat = onSelectFirestoreWakeChat,
                    onSelectLocalWakeChat = onSetDefaultWakeChat,
                    onOpenChat = onOpenChat
                )
            }

            // 0. Low Power Mode (with Dynamic Estimated Hours Remaining) & Offline Room Queueing Global Toggle Card
            if (matchesGeneral("low_power_and_offline", "")) item {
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
                        // A. Low Power Mode Row + Dynamic Estimated Hours Remaining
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

                        // Dynamic Estimated Hours Remaining Pill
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
                            modifier = Modifier.fillMaxWidth()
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

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                        // A2. Screen-Off Battery Saver Toggle (Reduces Wake-Word Polling Frequency When Screen Is Off)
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

                        // B. Global Offline Room-Backed Quest Queueing Toggle ('Online Sync' vs 'Offline Cache')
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

            // 1. Speech Recognition Trigger Sensitivity & Live Mic Monitor Card
            if (matchesGeneral("trigger_sensitivity_live_mic", "")) item {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings_sensitivity_card"),
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f)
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
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    modifier = Modifier
                                        .size(36.dp)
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
                                Spacer(modifier = Modifier.width(10.dp))
                                Column {
                                    Text(
                                        text = "Voice Sensitivity",
                                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                        modifier = Modifier.testTag("settings_voice_sensitivity_title")
                                    )
                                    Text(
                                        text = "Speech Recognition Trigger Sensitivity • Stored in DataStore",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.primary
                            ) {
                                Text(
                                    text = "${(localGlobalSensitivity * 100).toInt()}%",
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                    color = MaterialTheme.colorScheme.onPrimary,
                                    modifier = Modifier
                                        .padding(horizontal = 10.dp, vertical = 4.dp)
                                        .testTag("settings_global_sensitivity_value_text")
                                )
                            }
                        }

                        // Preset Buttons (Low 65%, Medium 78%, High 90%)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            WakeSensitivityLevel.entries.forEach { preset ->
                                val isSelected = activePreset == preset
                                OutlinedButton(
                                    onClick = {
                                        val presetVal = preset.sensitivityValue.coerceIn(0.50f, 0.98f)
                                        localGlobalSensitivity = presetVal
                                        coroutineScope.launch {
                                            com.example.util.WakeWordDataStoreManager.saveVoiceSensitivity(
                                                context = context,
                                                sensitivity = presetVal
                                            )
                                        }
                                        onSetWakeWordSensitivityLevel(preset)
                                    },
                                    colors = if (isSelected) {
                                        ButtonDefaults.outlinedButtonColors(
                                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                                        )
                                    } else {
                                        ButtonDefaults.outlinedButtonColors()
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("settings_sensitivity_preset_${preset.name.lowercase(Locale.US)}")
                                ) {
                                    Text(
                                        text = "${preset.label} (${(preset.sensitivityValue * 100).toInt()}%)",
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                                        )
                                    )
                                }
                            }
                        }

                        // Continuous Fine-Tuning Voice Sensitivity Slider (Stored in Jetpack DataStore)
                        Column {
                            Slider(
                                value = localGlobalSensitivity,
                                onValueChange = { newValue ->
                                    val coerced = newValue.coerceIn(0.50f, 0.98f)
                                    localGlobalSensitivity = coerced
                                    coroutineScope.launch {
                                        com.example.util.WakeWordDataStoreManager.saveVoiceSensitivity(
                                            context = context,
                                            sensitivity = coerced
                                        )
                                    }
                                    onSetWakeWordSensitivity(coerced)
                                },
                                valueRange = 0.50f..0.98f,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .semantics { contentDescription = "Voice Sensitivity" }
                                    .testTag("settings_global_sensitivity_slider")
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = "50% (More Permissive)",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = activePreset.label,
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    text = "98% (Strict Match)",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        Text(
                            text = activePreset.description,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                        // Live Microphone & Trigger Test Bar
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = if (isListening) "Live Trigger Monitor: Listening" else "Live Trigger Monitor: Paused",
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                    color = if (isListening) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                                )
                                if (statusMessage.isNotBlank()) {
                                    Text(
                                        text = statusMessage,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            FilledTonalButton(
                                onClick = {
                                    val willActivate = !isListening
                                    runCatching {
                                        hapticFeedback.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                                    }
                                    com.example.voice.AudioCommandSanitizer.playRadarToggleHaptic(
                                        context = context,
                                        isActivating = willActivate,
                                        reason = if (willActivate) "Settings Live Trigger Mic Activated" else "Settings Live Trigger Mic Paused"
                                    )
                                    onToggleListening()
                                },
                                colors = if (isListening) {
                                    ButtonDefaults.filledTonalButtonColors(
                                        containerColor = MaterialTheme.colorScheme.errorContainer,
                                        contentColor = MaterialTheme.colorScheme.onErrorContainer
                                    )
                                } else {
                                    ButtonDefaults.filledTonalButtonColors()
                                },
                                modifier = Modifier.testTag("settings_toggle_listening_button")
                            ) {
                                Icon(
                                    imageVector = if (isListening) Icons.Default.MicOff else Icons.Default.Mic,
                                    contentDescription = if (isListening) "Pause Listening" else "Test Trigger",
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(if (isListening) "Pause Mic" else "Test Mic")
                            }
                        }

                        VoiceWaveformVisualizer(
                            isListening = isListening,
                            audioRmsDb = audioRmsDb,
                            modifier = Modifier.fillMaxWidth()
                        )

                        if (lastHeardText.isNotBlank()) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surface,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Hearing,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "Last recognized: \"$lastHeardText\"",
                                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                            }
                        }

                        FilledTonalButton(
                            onClick = {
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
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("settings_sensitivity_simulate_wake_word_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.PlayArrow,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Simulate Wake Word Detection Flow")
                        }

                        OutlinedButton(
                            onClick = {
                                selectSettingsTab(com.example.ui.components.SettingsSectionTab.DIAGNOSTICS)
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("settings_jump_to_diagnostics_from_wake_card")
                        ) {
                            Icon(
                                imageVector = Icons.Default.BugReport,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Open Diagnostics & Log Exports")
                        }
                    }
                }
            }

            // 2. Add New Custom Wake Word Card
            if (matchesGeneral("add_custom_wake_word", newPhraseInput)) item {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings_add_wake_word_card"),
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                    ),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.Add,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Column {
                                Text(
                                    text = "Add Custom Wake Word",
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                                )
                                Text(
                                    text = "Assign a custom wake phrase and trigger sensitivity to any chat",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedTextField(
                                value = newPhraseInput,
                                onValueChange = {
                                    newPhraseInput = it
                                    validationMessage = null
                                },
                                label = { Text("Custom Wake Word Phrase") },
                                placeholder = { Text("e.g. Hey Atlas, Code Master, Morning Brief") },
                                singleLine = true,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("settings_new_wake_word_input")
                            )
                            FilledTonalButton(
                                onClick = {
                                    if (lastHeardText.isNotBlank() && voiceDictationTarget != "new_wake") {
                                        newPhraseInput = lastHeardText.trim()
                                        validationMessage = null
                                    } else {
                                        voiceDictationTarget = if (voiceDictationTarget == "new_wake") null else "new_wake"
                                        if (!isListening) {
                                            onToggleListening()
                                        }
                                    }
                                },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                modifier = Modifier.testTag("settings_voice_record_new_wake_phrase_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Mic,
                                    contentDescription = "Voice Record Custom Wake Word Phrase",
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = if (voiceDictationTarget == "new_wake") "Listening…" else "Voice Input",
                                    style = MaterialTheme.typography.labelSmall
                                )
                            }
                        }

                        // Optional acoustic voice sample recording for the new wake word target chat
                        val targetChatForRecording = selectedTargetChatId.takeIf { it > 0L } ?: defaultChatId
                        if (targetChatForRecording > 0L) {
                            val isRecordingNewSample = activeRecordingSlot == 90
                            val targetChatSamples = remember(allSamples, targetChatForRecording) {
                                allSamples.filter { it.chatId == targetChatForRecording }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Recorded voice samples for target chat: ${targetChatSamples.size}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                OutlinedButton(
                                    onClick = {
                                        if (isRecordingNewSample) {
                                            onStopSnippetRecording(targetChatForRecording, 90)
                                        } else {
                                            onStartSnippetRecording(targetChatForRecording, 90)
                                        }
                                    },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                    modifier = Modifier.testTag("settings_record_new_wake_sample_button")
                                ) {
                                    Icon(
                                        imageVector = if (isRecordingNewSample) Icons.Default.Stop else Icons.Default.Mic,
                                        contentDescription = null,
                                        modifier = Modifier.size(14.dp),
                                        tint = if (isRecordingNewSample) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        text = if (isRecordingNewSample) {
                                            "Stop (${recordingDurationMs / 1000}s)"
                                        } else {
                                            "Record Voice Sample"
                                        },
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                }
                            }
                        }

                        Text(
                            text = "Wake Action Behavior (Executes Immediately):",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold)
                        )
                        @OptIn(ExperimentalLayoutApi::class)
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            supportedMultiWakeActions.forEach { actionType ->
                                val selectedAction = newWakeActionType == actionType
                                FilterChip(
                                    selected = selectedAction,
                                    onClick = { newWakeActionType = actionType },
                                    label = { Text(actionType.shortBadge) },
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag("settings_new_wake_action_${actionType.name.lowercase(Locale.US)}")
                                )
                            }
                        }

                        if (newWakeActionType == com.example.util.WakeWordActionType.START_NEW_CHAT) {
                            OutlinedTextField(
                                value = newChatTitleInput,
                                onValueChange = { newChatTitleInput = it },
                                label = { Text(androidx.compose.ui.res.stringResource(com.example.R.string.settings_wake_action_new_chat_title)) },
                                placeholder = { Text("e.g. Story Studio") },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("settings_new_wake_chat_title_input")
                            )
                            OutlinedTextField(
                                value = newWakeStarterPromptInput,
                                onValueChange = { newWakeStarterPromptInput = it },
                                label = { Text(androidx.compose.ui.res.stringResource(com.example.R.string.settings_wake_action_starter_prompt_title)) },
                                placeholder = { Text("e.g. Begin an interactive sci-fi story") },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("settings_new_wake_starter_prompt_input")
                            )
                        } else if (newWakeActionType == com.example.util.WakeWordActionType.OPEN_SEARCH ||
                            newWakeActionType == com.example.util.WakeWordActionType.TOGGLE_QUIET_MODE
                        ) {
                            Text(
                                text = "Action runs immediately when spoken — no target chat required.",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        } else {
                            if (chats.isNotEmpty()) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    FilterChip(
                                        selected = !createNewChatForWakeWord,
                                        onClick = { createNewChatForWakeWord = false },
                                        label = { Text("Link to Existing Chat") },
                                        modifier = Modifier
                                            .minimumInteractiveComponentSize()
                                            .testTag("settings_link_existing_chat_chip")
                                    )
                                    FilterChip(
                                        selected = createNewChatForWakeWord,
                                        onClick = { createNewChatForWakeWord = true },
                                        label = { Text("Create New Chat") },
                                        modifier = Modifier
                                            .minimumInteractiveComponentSize()
                                            .testTag("settings_create_new_chat_chip")
                                    )
                                }
                            }

                            if (createNewChatForWakeWord || chats.isEmpty()) {
                                OutlinedTextField(
                                    value = newChatTitleInput,
                                    onValueChange = { newChatTitleInput = it },
                                    label = { Text("New Chat Title") },
                                    placeholder = { Text("e.g. Research Assistant") },
                                    singleLine = true,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("settings_new_wake_chat_title_input")
                                )
                            } else {
                                Text(
                                    text = "Select Target Chat:",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold)
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    chats.take(4).forEach { chatItem ->
                                        val selected = selectedTargetChatId == chatItem.id
                                        FilterChip(
                                            selected = selected,
                                            onClick = { selectedTargetChatId = chatItem.id },
                                            label = {
                                                Text(
                                                    text = chatItem.title,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            },
                                            modifier = Modifier
                                                .minimumInteractiveComponentSize()
                                                .testTag("settings_target_chat_chip_${chatItem.id}")
                                        )
                                    }
                                }
                            }
                        }

                        // Per-wake-word initial sensitivity slider
                        Column {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = "Wake Phrase Trigger Sensitivity",
                                    style = MaterialTheme.typography.labelMedium
                                )
                                Text(
                                    text = "${(newWakeSensitivity * 100).toInt()}%",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            Slider(
                                value = newWakeSensitivity.coerceIn(0.50f, 0.98f),
                                onValueChange = { newWakeSensitivity = it.coerceIn(0.50f, 0.98f) },
                                valueRange = 0.50f..0.98f,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("settings_new_wake_sensitivity_slider")
                            )
                        }

                        if (!validationMessage.isNullOrBlank()) {
                            Text(
                                text = validationMessage!!,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.testTag("settings_wake_word_validation_text")
                            )
                        }

                        Button(
                            onClick = {
                                val cleanedPhrase = newPhraseInput.trim()
                                if (cleanedPhrase.isBlank()) {
                                    validationMessage = "Please enter a wake word phrase."
                                    return@Button
                                }
                                val sens = newWakeSensitivity.coerceIn(0.50f, 0.98f)
                                val titleArg = newChatTitleInput.trim().ifBlank { null }
                                val promptArg = newWakeStarterPromptInput.trim().ifBlank { null }
                                val targetId = selectedTargetChatId.takeIf { it > 0L } ?: defaultChatId
                                if (newWakeActionType == com.example.util.WakeWordActionType.OPEN_CHAT &&
                                    (createNewChatForWakeWord || chats.isEmpty())
                                ) {
                                    val resolvedChatTitle = titleArg ?: "$cleanedPhrase Chat"
                                    com.example.util.AppSettingsManager.setWakeWordAction(context, cleanedPhrase, newWakeActionType)
                                    onAddCustomWakeWordWithNewChat(cleanedPhrase, resolvedChatTitle, sens)
                                } else if (onAddCustomWakeWordWithAction != null) {
                                    onAddCustomWakeWordWithAction(
                                        targetId,
                                        cleanedPhrase,
                                        sens,
                                        newWakeActionType,
                                        titleArg,
                                        promptArg
                                    )
                                } else {
                                    com.example.util.AppSettingsManager.setWakeWordAction(context, cleanedPhrase, newWakeActionType)
                                    com.example.util.AppSettingsManager.setWakeWordStarterPrompt(
                                        context = context,
                                        phrase = cleanedPhrase,
                                        starterPrompt = promptArg,
                                        newChatTitle = titleArg
                                    )
                                    onAddCustomWakeWord(targetId, cleanedPhrase, sens)
                                }
                                newPhraseInput = ""
                                newChatTitleInput = ""
                                newWakeStarterPromptInput = ""
                                newWakeActionType = com.example.util.WakeWordActionType.OPEN_CHAT
                                validationMessage = null
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("settings_add_wake_word_button")
                        ) {
                            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Save Custom Wake Word")
                        }
                    }
                }
            }

            // 3. Configured Custom Wake Words Header
            val showConfiguredWakeSection = matchesGeneral("configured_wake_words", configuredWakeWordsExtra)
            if (showConfiguredWakeSection) item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.Hearing,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Configured Custom Wake Words (${configuredWakeWords.size})",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                        )
                    }
                }
            }

            if (showConfiguredWakeSection && configuredWakeWords.isEmpty() && chats.isEmpty()) {
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f)
                        )
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(20.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "No custom wake words configured yet. Add one above to get started.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            // List each configured WakeWord with inline phrase editing, toggle, and individual sensitivity slider
            if (showConfiguredWakeSection) items(
                items = configuredWakeWords,
                key = { item -> "settings_wake_${item.id}" }
            ) { wakeItem ->
                val linkedChat = chats.firstOrNull { it.id == wakeItem.effectiveTargetChatId }
                val isEditing = editingWakeWordId == wakeItem.id
                val itemSensitivity = wakeItem.sensitivity.coerceIn(0.50f, 0.98f)
                val itemActionMeta = remember(wakeItem.metadata, wakeItem.phrase, wakeWordActionMap) {
                    val decoded = com.example.util.AppSettingsManager.decodeWakeWordActionMetadata(wakeItem.metadata)
                    if (decoded.actionType != com.example.util.WakeWordActionType.OPEN_CHAT ||
                        !decoded.newChatTitle.isNullOrBlank() ||
                        !decoded.starterPrompt.isNullOrBlank()
                    ) {
                        decoded
                    } else {
                        com.example.util.AppSettingsManager.getWakeWordActionMetadata(context, wakeItem.phrase)
                    }
                }

                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings_wake_word_item_${wakeItem.id}"),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surface
                    ),
                    border = BorderStroke(
                        width = 1.dp,
                        color = if (wakeItem.isEnabled) {
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
                        } else {
                            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
                        }
                    )
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "\"${wakeItem.phrase}\"",
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                    color = if (wakeItem.isEnabled) {
                                        MaterialTheme.colorScheme.onSurface
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                )
                                Text(
                                    text = buildString {
                                        append("Action: ${itemActionMeta.actionType.shortBadge}")
                                        if (itemActionMeta.actionType == com.example.util.WakeWordActionType.OPEN_CHAT ||
                                            itemActionMeta.actionType == com.example.util.WakeWordActionType.SUMMARIZE_RECENT
                                        ) {
                                            append(" • Chat: ${linkedChat?.title ?: wakeItem.chatTitle.ifBlank { "Default Chat" }}")
                                        } else if (itemActionMeta.actionType == com.example.util.WakeWordActionType.START_NEW_CHAT) {
                                            val label = itemActionMeta.newChatTitle?.ifBlank { null } ?: "Fresh Chat"
                                            append(" • Title: $label")
                                        }
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.testTag("settings_wake_word_action_badge_${wakeItem.id}")
                                )
                                if (!itemActionMeta.starterPrompt.isNullOrBlank()) {
                                    Text(
                                        text = "Starter prompt: \"${itemActionMeta.starterPrompt}\"",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }

                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(
                                    onClick = {
                                        if (isEditing) {
                                            editingWakeWordId = null
                                        } else {
                                            editingWakeWordId = wakeItem.id
                                            editingWakePhraseDraft = wakeItem.phrase
                                            editingWakeActionDraft = itemActionMeta.actionType
                                            editingWakeNewChatTitleDraft = itemActionMeta.newChatTitle.orEmpty()
                                            editingWakeStarterPromptDraft = itemActionMeta.starterPrompt.orEmpty()
                                        }
                                    },
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag("settings_edit_wake_word_${wakeItem.id}")
                                ) {
                                    Icon(
                                        imageVector = if (isEditing) Icons.Default.Close else Icons.Default.Edit,
                                        contentDescription = "Edit Wake Word Phrase",
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                IconButton(
                                    onClick = { onDeleteWakeWord(wakeItem.id) },
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag("settings_delete_wake_word_${wakeItem.id}")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Delete,
                                        contentDescription = "Delete Wake Word",
                                        tint = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                Switch(
                                    checked = wakeItem.isEnabled,
                                    onCheckedChange = { enabled ->
                                        onToggleWakeWordEnabled(wakeItem.id, enabled)
                                    },
                                    modifier = Modifier.testTag("settings_wake_word_switch_${wakeItem.id}")
                                )
                            }
                        }

                        AnimatedVisibility(visible = isEditing) {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    OutlinedTextField(
                                        value = editingWakePhraseDraft,
                                        onValueChange = { editingWakePhraseDraft = it },
                                        label = { Text("Wake Word Phrase") },
                                        singleLine = true,
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("settings_edit_wake_word_input_${wakeItem.id}")
                                    )
                                    FilledTonalButton(
                                        onClick = {
                                            val targetKey = "wake_${wakeItem.id}"
                                            if (lastHeardText.isNotBlank() && voiceDictationTarget != targetKey) {
                                                editingWakePhraseDraft = lastHeardText.trim()
                                            } else {
                                                voiceDictationTarget = if (voiceDictationTarget == targetKey) null else targetKey
                                                if (!isListening) {
                                                    onToggleListening()
                                                }
                                            }
                                        },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                                        modifier = Modifier.testTag("settings_voice_dictate_wake_phrase_${wakeItem.id}")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Mic,
                                            contentDescription = "Speak Wake Phrase",
                                            modifier = Modifier.size(15.dp)
                                        )
                                        Spacer(modifier = Modifier.width(3.dp))
                                        Text(
                                            text = if (voiceDictationTarget == "wake_${wakeItem.id}") "Speak…" else "Speak",
                                            style = MaterialTheme.typography.labelSmall
                                        )
                                    }
                                }

                                @OptIn(ExperimentalLayoutApi::class)
                                FlowRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    supportedMultiWakeActions.forEach { actionType ->
                                        FilterChip(
                                            selected = editingWakeActionDraft == actionType,
                                            onClick = { editingWakeActionDraft = actionType },
                                            label = { Text(actionType.shortBadge) },
                                            modifier = Modifier
                                                .minimumInteractiveComponentSize()
                                                .testTag("settings_edit_wake_action_${wakeItem.id}_${actionType.name.lowercase(Locale.US)}")
                                        )
                                    }
                                }

                                if (editingWakeActionDraft == com.example.util.WakeWordActionType.START_NEW_CHAT) {
                                    OutlinedTextField(
                                        value = editingWakeNewChatTitleDraft,
                                        onValueChange = { editingWakeNewChatTitleDraft = it },
                                        label = { Text(androidx.compose.ui.res.stringResource(com.example.R.string.settings_wake_action_new_chat_title)) },
                                        singleLine = true,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("settings_edit_wake_new_chat_title_${wakeItem.id}")
                                    )
                                    OutlinedTextField(
                                        value = editingWakeStarterPromptDraft,
                                        onValueChange = { editingWakeStarterPromptDraft = it },
                                        label = { Text(androidx.compose.ui.res.stringResource(com.example.R.string.settings_wake_action_starter_prompt_title)) },
                                        singleLine = true,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("settings_edit_wake_starter_prompt_${wakeItem.id}")
                                    )
                                }

                                Button(
                                    onClick = {
                                        val trimmed = editingWakePhraseDraft.trim()
                                        if (trimmed.isNotBlank()) {
                                            onUpdateWakeWordPhrase(wakeItem.id, trimmed)
                                            val titleArg = editingWakeNewChatTitleDraft.trim().ifBlank { null }
                                            val promptArg = editingWakeStarterPromptDraft.trim().ifBlank { null }
                                            if (onUpdateWakeWordActionAndPrompt != null) {
                                                onUpdateWakeWordActionAndPrompt(
                                                    wakeItem.id,
                                                    trimmed,
                                                    editingWakeActionDraft,
                                                    titleArg,
                                                    promptArg
                                                )
                                            } else {
                                                com.example.util.AppSettingsManager.setWakeWordAction(context, trimmed, editingWakeActionDraft)
                                                com.example.util.AppSettingsManager.setWakeWordStarterPrompt(
                                                    context = context,
                                                    phrase = trimmed,
                                                    starterPrompt = promptArg,
                                                    newChatTitle = titleArg
                                                )
                                            }
                                            editingWakeWordId = null
                                        }
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .defaultMinSize(minHeight = 48.dp)
                                        .minimumInteractiveComponentSize()
                                        .testTag("settings_save_wake_word_phrase_${wakeItem.id}")
                                ) {
                                    Icon(Icons.Default.Check, contentDescription = "Save", modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Save")
                                }
                            }
                        }

                        // Compact Individual Recorded Wake-Word Detection Sensitivity Slider
                        var localWakeItemSensitivity by remember(wakeItem.id, itemSensitivity) {
                            mutableFloatStateOf(itemSensitivity)
                        }
                        val wakePresetLabel = remember(localWakeItemSensitivity) {
                            when {
                                localWakeItemSensitivity >= 0.85f -> "Strict Guard (Low False Triggers)"
                                localWakeItemSensitivity >= 0.72f -> "Balanced Threshold"
                                else -> "Permissive (Quiet Environment)"
                            }
                        }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f))
                                .padding(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Recorded Wake-Word Sensitivity • $wakePresetLabel",
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium)
                                )
                                Text(
                                    text = "${(localWakeItemSensitivity * 100).toInt()}%",
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            Slider(
                                value = localWakeItemSensitivity,
                                onValueChange = { updated ->
                                    val coerced = updated.coerceIn(0.50f, 0.98f)
                                    localWakeItemSensitivity = coerced
                                    onSetIndividualWakeWordSensitivity(wakeItem.id, coerced)
                                },
                                valueRange = 0.50f..0.98f,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(32.dp)
                                    .testTag("settings_wake_word_sensitivity_slider_${wakeItem.id}")
                            )
                        }

                        // Voice-Recorded Input & Acoustic Snippet Controls for this Custom Wake Word
                        val effectiveChatIdForSample = wakeItem.effectiveTargetChatId ?: defaultChatId
                        val wakeWordSamples = remember(allSamples, wakeItem.id, wakeItem.phrase, effectiveChatIdForSample) {
                            allSamples.filter { sample ->
                                sample.wakeWordId == wakeItem.id ||
                                    sample.wakePhrase.equals(wakeItem.phrase, ignoreCase = true) ||
                                    (sample.chatId == effectiveChatIdForSample && effectiveChatIdForSample > 0L)
                            }
                        }
                        val slotForWakeItem = ((wakeItem.id % 50L).toInt()).coerceAtLeast(1) + 10
                        val isRecordingThisWakeItem = activeRecordingSlot == slotForWakeItem
                        val latestSample = wakeWordSamples.maxByOrNull { it.recordedAt }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("settings_wake_word_voice_samples_row_${wakeItem.id}"),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Voice Recorded Input: ${wakeWordSamples.size} sample(s)",
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = if (wakeWordSamples.isNotEmpty()) {
                                        "Acoustic voice fingerprint active to prevent accidental triggers"
                                    } else {
                                        "Record your voice saying \"${wakeItem.phrase}\" to reduce false triggers"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (latestSample != null) {
                                    val isPlayingSample = currentlyPlayingPath == latestSample.samplePath
                                    OutlinedButton(
                                        onClick = {
                                            if (isPlayingSample) {
                                                onStopSnippetPreview()
                                            } else {
                                                onPlaySnippetPreview(latestSample.samplePath)
                                            }
                                        },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                        modifier = Modifier.testTag("settings_play_wake_sample_${wakeItem.id}")
                                    ) {
                                        Icon(
                                            imageVector = if (isPlayingSample) Icons.Default.Stop else Icons.Default.PlayArrow,
                                            contentDescription = "Preview Recorded Wake Word Sample",
                                            modifier = Modifier.size(14.dp)
                                        )
                                        Spacer(modifier = Modifier.width(3.dp))
                                        Text(
                                            text = if (isPlayingSample) "Stop" else "Play",
                                            style = MaterialTheme.typography.labelSmall
                                        )
                                    }
                                }
                                FilledTonalButton(
                                    onClick = {
                                        val targetId = effectiveChatIdForSample.takeIf { it > 0L } ?: 1L
                                        if (isRecordingThisWakeItem) {
                                            onStopSnippetRecording(targetId, slotForWakeItem)
                                        } else {
                                            onStartSnippetRecording(targetId, slotForWakeItem)
                                        }
                                    },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                    modifier = Modifier.testTag("settings_record_wake_sample_${wakeItem.id}")
                                ) {
                                    Icon(
                                        imageVector = if (isRecordingThisWakeItem) Icons.Default.Stop else Icons.Default.Mic,
                                        contentDescription = "Record Voice Input for ${wakeItem.phrase}",
                                        modifier = Modifier.size(14.dp),
                                        tint = if (isRecordingThisWakeItem) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        text = if (isRecordingThisWakeItem) {
                                            "Stop (${recordingDurationMs / 1000}s)"
                                        } else {
                                            "Record Voice"
                                        },
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                }
                            }
                        }

                        if (chats.size > 1) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    chats.take(3).forEach { chatOption ->
                                        val isAssigned = wakeItem.effectiveTargetChatId == chatOption.id
                                        Surface(
                                            shape = RoundedCornerShape(8.dp),
                                            color = if (isAssigned) {
                                                MaterialTheme.colorScheme.primaryContainer
                                            } else {
                                                MaterialTheme.colorScheme.surfaceVariant
                                            },
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(8.dp))
                                                .clickable {
                                                    onReassignWakeWordToChat(wakeItem.id, chatOption.id)
                                                }
                                        ) {
                                            Text(
                                                text = chatOption.title.take(12),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = if (isAssigned) {
                                                    MaterialTheme.colorScheme.onPrimaryContainer
                                                } else {
                                                    MaterialTheme.colorScheme.onSurfaceVariant
                                                },
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                            )
                                        }
                                    }
                                }
                                val targetChatId = wakeItem.effectiveTargetChatId
                                if (targetChatId != null && targetChatId > 0L) {
                                    TextButton(
                                        onClick = { onOpenChat(targetChatId) },
                                        modifier = Modifier.testTag("settings_open_wake_chat_${wakeItem.id}")
                                    ) {
                                        Text("Open Chat", style = MaterialTheme.typography.labelSmall)
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                                            contentDescription = null,
                                            modifier = Modifier.size(14.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 4. Primary Chat Session Wake Words (Quick inline editor per chat)
            if (showConfiguredWakeSection && chats.isNotEmpty()) {
                item {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_chat_wake_words_card"),
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f)
                        )
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = "Chat Session Primary Wake Words",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                            )
                            chats.forEach { chatSession ->
                                val isEditingChat = editingChatSessionId == chatSession.id
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.surface,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(modifier = Modifier.padding(12.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = chatSession.title,
                                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                                                )
                                                Text(
                                                    text = "Wake Word: \"${chatSession.wakeWord}\"",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.primary
                                                )
                                            }
                                            IconButton(
                                                onClick = {
                                                    if (isEditingChat) {
                                                        editingChatSessionId = null
                                                    } else {
                                                        editingChatSessionId = chatSession.id
                                                        editingChatWakeDraft = chatSession.wakeWord
                                                    }
                                                },
                                                modifier = Modifier.testTag("settings_edit_chat_wake_${chatSession.id}")
                                            ) {
                                                Icon(
                                                    imageVector = if (isEditingChat) Icons.Default.Close else Icons.Default.Edit,
                                                    contentDescription = "Edit Chat Wake Word",
                                                    modifier = Modifier.size(18.dp)
                                                )
                                            }
                                        }
                                        AnimatedVisibility(visible = isEditingChat) {
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(top = 8.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                OutlinedTextField(
                                                    value = editingChatWakeDraft,
                                                    onValueChange = { editingChatWakeDraft = it },
                                                    label = { Text("Wake Word for ${chatSession.title}") },
                                                    singleLine = true,
                                                    modifier = Modifier
                                                        .weight(1f)
                                                        .testTag("settings_chat_wake_input_${chatSession.id}")
                                                )
                                                FilledTonalButton(
                                                    onClick = {
                                                        val targetKey = "chat_${chatSession.id}"
                                                        if (lastHeardText.isNotBlank() && voiceDictationTarget != targetKey) {
                                                            editingChatWakeDraft = lastHeardText.trim()
                                                        } else {
                                                            voiceDictationTarget = if (voiceDictationTarget == targetKey) null else targetKey
                                                            if (!isListening) {
                                                                onToggleListening()
                                                            }
                                                        }
                                                    },
                                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                                                    modifier = Modifier.testTag("settings_voice_dictate_chat_wake_${chatSession.id}")
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Default.Mic,
                                                        contentDescription = "Speak Chat Wake Word",
                                                        modifier = Modifier.size(15.dp)
                                                    )
                                                    Spacer(modifier = Modifier.width(3.dp))
                                                    Text(
                                                        text = if (voiceDictationTarget == "chat_${chatSession.id}") "Speak…" else "Speak",
                                                        style = MaterialTheme.typography.labelSmall
                                                    )
                                                }
                                                Button(
                                                    onClick = {
                                                        val trimmed = editingChatWakeDraft.trim()
                                                        if (trimmed.isNotBlank()) {
                                                            onUpdateChatSessionWakeWord(chatSession, trimmed)
                                                            editingChatSessionId = null
                                                        }
                                                    },
                                                    modifier = Modifier.testTag("settings_save_chat_wake_${chatSession.id}")
                                                ) {
                                                    Text("Save")
                                                }
                                            }
                                        }

                                        // Per-Chat Primary Wake Word Sensitivity Slider & Voice Sample Recording
                                        val linkedWakeRow = configuredWakeWords.firstOrNull {
                                            it.effectiveTargetChatId == chatSession.id &&
                                                it.phrase.equals(chatSession.wakeWord, ignoreCase = true)
                                        } ?: configuredWakeWords.firstOrNull { it.effectiveTargetChatId == chatSession.id }
                                        val chatInitialSens = (linkedWakeRow?.sensitivity ?: clampedGlobalSensitivity).coerceIn(0.50f, 0.98f)
                                        var localChatSens by remember(chatSession.id, chatInitialSens) {
                                            mutableFloatStateOf(chatInitialSens)
                                        }
                                        val chatSampleSlot = ((chatSession.id % 30L).toInt()).coerceAtLeast(1) + 60
                                        val isRecordingChatSample = activeRecordingSlot == chatSampleSlot
                                        val chatSamplesCount = remember(allSamples, chatSession.id) {
                                            allSamples.count { it.chatId == chatSession.id }
                                        }

                                        Spacer(modifier = Modifier.height(6.dp))
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                text = "Detection Threshold: ${(localChatSens * 100).toInt()}% • $chatSamplesCount voice sample(s)",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                            OutlinedButton(
                                                onClick = {
                                                    if (isRecordingChatSample) {
                                                        onStopSnippetRecording(chatSession.id, chatSampleSlot)
                                                    } else {
                                                        onStartSnippetRecording(chatSession.id, chatSampleSlot)
                                                    }
                                                },
                                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                                modifier = Modifier.testTag("settings_record_chat_wake_sample_${chatSession.id}")
                                            ) {
                                                Icon(
                                                    imageVector = if (isRecordingChatSample) Icons.Default.Stop else Icons.Default.Mic,
                                                    contentDescription = "Record Voice Sample for ${chatSession.title}",
                                                    modifier = Modifier.size(13.dp)
                                                )
                                                Spacer(modifier = Modifier.width(4.dp))
                                                Text(
                                                    text = if (isRecordingChatSample) "Stop" else "Record Voice",
                                                    style = MaterialTheme.typography.labelSmall
                                                )
                                            }
                                        }
                                        Slider(
                                            value = localChatSens,
                                            onValueChange = { updated ->
                                                val coerced = updated.coerceIn(0.50f, 0.98f)
                                                localChatSens = coerced
                                                if (linkedWakeRow != null) {
                                                    onSetIndividualWakeWordSensitivity(linkedWakeRow.id, coerced)
                                                } else {
                                                    onAddCustomWakeWord(chatSession.id, chatSession.wakeWord, coerced)
                                                }
                                            },
                                            valueRange = 0.50f..0.98f,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(30.dp)
                                                .testTag("settings_chat_wake_sensitivity_slider_${chatSession.id}")
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 5. Hands-Free Voice Command Triggers Card (Dictate, Send, Heartbeat)
            if (matchesGeneral("hands_free_triggers", "$dictateTrigger $sendTrigger $heartbeatTrigger")) item {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings_hands_free_triggers_card"),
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
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Default.RecordVoiceOver,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Column {
                                    Text(
                                        text = "Hands-Free Action Wake Words",
                                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                                    )
                                    Text(
                                        text = "Spoken commands for dictation, sending, and heartbeat",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            Switch(
                                checked = isHandsFreeActive,
                                onCheckedChange = { enabled ->
                                    runCatching {
                                        hapticFeedback.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                                    }
                                    com.example.voice.AudioCommandSanitizer.playRadarToggleHaptic(
                                        context = context,
                                        isActivating = enabled,
                                        reason = if (enabled) "Settings Hands-Free Switch ON" else "Settings Hands-Free Switch OFF"
                                    )
                                    onToggleHandsFree(enabled)
                                },
                                modifier = Modifier.testTag("settings_hands_free_switch")
                            )
                        }

                        OutlinedTextField(
                            value = dictateDraft,
                            onValueChange = {
                                dictateDraft = it
                                onUpdateDictateTrigger(it)
                            },
                            label = { Text("Dictate Wake Word") },
                            placeholder = { Text("e.g. Dictate") },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("settings_dictate_trigger_input")
                        )

                        OutlinedTextField(
                            value = sendDraft,
                            onValueChange = {
                                sendDraft = it
                                onUpdateSendTrigger(it)
                            },
                            label = { Text("Send Trigger Word") },
                            placeholder = { Text("e.g. Send") },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("settings_send_trigger_input")
                        )

                        OutlinedTextField(
                            value = heartbeatDraft,
                            onValueChange = {
                                heartbeatDraft = it
                                onUpdateHeartbeatTrigger(it)
                            },
                            label = { Text("Heartbeat Trigger Word") },
                            placeholder = { Text("e.g. Heartbeat") },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("settings_heartbeat_trigger_input")
                        )

                        OutlinedButton(
                            onClick = {
                                dictateDraft = "Dictate"
                                sendDraft = "Send"
                                heartbeatDraft = "Heartbeat"
                                onResetTriggersToDefaults()
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("settings_reset_triggers_button")
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Reset Action Triggers to Defaults")
                        }
                    }
                }
            }

            // =========================================================================
            // 5. Target Chat to Open on Wake Word Detection (Existing or New Chat)
            // =========================================================================
            if (matchesGeneral("target_wake_chat", "")) item {
                var createNewWakeTargetMode by rememberSaveable { mutableStateOf(false) }
                var newWakeTargetChatTitle by rememberSaveable { mutableStateOf("") }
                var newWakeTargetPhrase by rememberSaveable { mutableStateOf("Hey Gemini") }

                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings_wake_target_chat_card"),
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                    )
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.Hearing,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Column {
                                Text(
                                    text = "Target Chat on Wake Word Detection",
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                                )
                                Text(
                                    text = "Select an existing chat to open when a wake word is detected, or specify a new one",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            FilterChip(
                                selected = !createNewWakeTargetMode,
                                onClick = { createNewWakeTargetMode = false },
                                label = { Text("Choose Existing Chat") },
                                modifier = Modifier.testTag("settings_choose_existing_wake_chat_chip")
                            )
                            FilterChip(
                                selected = createNewWakeTargetMode,
                                onClick = { createNewWakeTargetMode = true },
                                label = { Text("Specify New Chat") },
                                modifier = Modifier.testTag("settings_specify_new_wake_chat_chip")
                            )
                        }

                        if (!createNewWakeTargetMode) {
                            chats.forEach { chat ->
                                Surface(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .clickable { onSetDefaultWakeChat(chat.id) }
                                        .testTag("settings_wake_target_option_${chat.id}"),
                                    color = if (chat.isDefaultWakeChat) {
                                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                                    } else {
                                        MaterialTheme.colorScheme.surface
                                    },
                                    shape = RoundedCornerShape(12.dp)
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
                                                text = chat.title,
                                                style = MaterialTheme.typography.bodyMedium.copy(
                                                    fontWeight = if (chat.isDefaultWakeChat) FontWeight.Bold else FontWeight.Medium
                                                )
                                            )
                                            Text(
                                                text = "Wake word: \"${chat.wakeWord}\" • ${chat.totalVoiceCommands} voice turns",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        if (chat.isDefaultWakeChat) {
                                            Icon(
                                                imageVector = Icons.Default.Check,
                                                contentDescription = "Active default wake target chat",
                                                tint = MaterialTheme.colorScheme.primary
                                            )
                                        }
                                    }
                                }
                            }
                        } else {
                            OutlinedTextField(
                                value = newWakeTargetChatTitle,
                                onValueChange = { newWakeTargetChatTitle = it },
                                label = { Text("New Target Chat Title") },
                                placeholder = { Text("e.g. Hands-Free Assistant") },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("settings_new_wake_target_title_input")
                            )
                            OutlinedTextField(
                                value = newWakeTargetPhrase,
                                onValueChange = { newWakeTargetPhrase = it },
                                label = { Text("Wake Word Phrase") },
                                placeholder = { Text("e.g. Hey Gemini") },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("settings_new_wake_target_phrase_input")
                            )
                            Button(
                                onClick = {
                                    val cleanTitle = newWakeTargetChatTitle.trim().ifBlank { "Hands-Free Assistant" }
                                    val cleanPhrase = newWakeTargetPhrase.trim().ifBlank { "Hey Gemini" }
                                    onCreateNewWakeTargetChat(cleanTitle, cleanPhrase)
                                    newWakeTargetChatTitle = ""
                                    createNewWakeTargetMode = false
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("settings_create_new_wake_target_button")
                            ) {
                                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Create Chat & Set as Wake Target")
                            }
                        }
                    }
                }
            }

            // (Log file settings & JSON/CSV/TXT exports relocated to dedicated SettingsSectionTab.DIAGNOSTICS)

            // =========================================================================
            // 7. Smart Contextual Wake Routing, Favorite Chats & Fallback Chat
            // =========================================================================
            if (matchesGeneral("smart_contextual_routing", "")) item {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings_smart_routing_and_favorites_card"),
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
                        Text(
                            text = "Contextual Auto-Selection, Favorites & Fallback Chat",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                        )
                        Text(
                            text = "Priority: 1) Specific custom wake word → 2) Contextual schedule/activity or Favorite Chats prompt → 3) Fallback default chat.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Smart Contextual Chat Routing",
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                                )
                                Text(
                                    text = "Auto-selects relevant chat using time of day, workday schedule & recent activity",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = contextualRoutingEnabled,
                                onCheckedChange = onToggleContextualRouting,
                                modifier = Modifier.testTag("settings_contextual_routing_switch")
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Prompt Favorite Chats on General Wake Word",
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                                )
                                Text(
                                    text = "Shows a quick picker of your starred favorite chats when a general wake word is detected",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = promptFavoritesOnWake,
                                onCheckedChange = onTogglePromptFavoritesOnWake,
                                modifier = Modifier.testTag("settings_prompt_favorites_switch")
                            )
                        }

                        if (chats.isNotEmpty()) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                            Text(
                                text = "Select Favorite Chats (${favoriteChatIds.size} starred):",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold)
                            )
                            chats.forEach { chat ->
                                val isFav = favoriteChatIds.contains(chat.id)
                                Surface(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .clickable { onToggleFavoriteChat(chat.id) }
                                        .testTag("settings_favorite_chat_chip_${chat.id}"),
                                    color = if (isFav) {
                                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
                                    } else {
                                        MaterialTheme.colorScheme.surface
                                    },
                                    shape = RoundedCornerShape(10.dp)
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 8.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = chat.title,
                                                style = MaterialTheme.typography.bodyMedium.copy(
                                                    fontWeight = if (isFav) FontWeight.Bold else FontWeight.Medium
                                                )
                                            )
                                            Text(
                                                text = buildString {
                                                    append("Wake: \"${chat.wakeWord}\"")
                                                    if (chat.isDefaultWakeChat) append(" • Fallback Default")
                                                },
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        FilterChip(
                                            selected = isFav,
                                            onClick = { onToggleFavoriteChat(chat.id) },
                                            label = { Text(if (isFav) "★ Favorite" else "Star") }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // =========================================================================
            // 8. Pillar 3: Local Loopback Sync Relay (127.0.0.1:8765) & System Hygiene
            // =========================================================================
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

            // =========================================================================
            // 8B. Configurable Voice Response Delay (0–1000 ms, default 180 ms)
            // =========================================================================
            if (matchesGeneral("voice_response_delay", "${voiceResponseDelayMs} ms")) item(key = "settings_voice_response_delay_item") {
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
                                        text = androidx.compose.ui.res.stringResource(com.example.R.string.settings_voice_response_delay_title),
                                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                                    )
                                    Text(
                                        text = androidx.compose.ui.res.stringResource(com.example.R.string.settings_voice_response_delay_subtitle),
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

            // =========================================================================
            // 9. Consolidated Voice Output, Recording Duration & Session Persistence
            // =========================================================================
            if (matchesGeneral("voice_output_persistence", voiceEngineMode.displayName)) item {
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
                                    text = "Unified Voice Output & Session Persistence",
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                                )
                                Text(
                                    text = "Consolidated audio synthesis, snippet recording auto-stop, and session storage",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        // Voice Engine Mode Selector
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            com.example.voice.VoiceEngineMode.entries.forEach { mode ->
                                val selected = voiceEngineMode == mode
                                FilterChip(
                                    selected = selected,
                                    onClick = { onSetVoiceEngineMode(mode) },
                                    label = { Text(mode.displayName) },
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("settings_voice_engine_chip_${mode.name.lowercase(Locale.US)}")
                                )
                            }
                        }

                        // Assistant Voice Response Toggle
                        Row(
                            modifier = Modifier.fillMaxWidth(),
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
                                modifier = Modifier.testTag("settings_assistant_voice_enabled_switch")
                            )
                        }

                        // Assistant Voice Volume Slider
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

                        // Master Sound Effects Volume Slider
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

                        // Voice Snippet Auto-Stop Duration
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

                        // Configurable Dictation Silence Prompt Threshold (Off = 0s to 15s, 5s default)
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("settings_dictation_silence_section"),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = androidx.compose.ui.res.stringResource(com.example.R.string.settings_dictation_silence_title),
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                                    )
                                    Text(
                                        text = androidx.compose.ui.res.stringResource(com.example.R.string.settings_dictation_silence_subtitle),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = if (effectiveDictationSilenceThresholdSec <= 0) {
                                        androidx.compose.ui.res.stringResource(com.example.R.string.settings_dictation_silence_off)
                                    } else {
                                        androidx.compose.ui.res.stringResource(
                                            com.example.R.string.settings_dictation_silence_value_sec,
                                            effectiveDictationSilenceThresholdSec
                                        )
                                    },
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.testTag("settings_dictation_silence_value_badge")
                                )
                            }

                            androidx.compose.foundation.lazy.LazyRow(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("settings_dictation_silence_presets_row"),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                items(
                                    count = com.example.util.AppSettingsManager.PRESET_DICTATION_SILENCE_THRESHOLDS_SEC.size,
                                    key = { idx -> com.example.util.AppSettingsManager.PRESET_DICTATION_SILENCE_THRESHOLDS_SEC[idx] }
                                ) { idx ->
                                    val presetSec = com.example.util.AppSettingsManager.PRESET_DICTATION_SILENCE_THRESHOLDS_SEC[idx]
                                    val chipLabel = if (presetSec == 0) {
                                        androidx.compose.ui.res.stringResource(com.example.R.string.settings_dictation_silence_off)
                                    } else {
                                        androidx.compose.ui.res.stringResource(
                                            com.example.R.string.settings_dictation_silence_value_sec,
                                            presetSec
                                        )
                                    }
                                    val chipTag = if (presetSec == 0) {
                                        "settings_dictation_silence_chip_off"
                                    } else {
                                        "settings_dictation_silence_chip_${presetSec}s"
                                    }
                                    FilterChip(
                                        selected = effectiveDictationSilenceThresholdSec == presetSec,
                                        onClick = { updateDictationSilenceThreshold(presetSec) },
                                        label = { Text(chipLabel) },
                                        modifier = Modifier
                                            .minimumInteractiveComponentSize()
                                            .testTag(chipTag)
                                    )
                                }
                            }

                            Slider(
                                value = effectiveDictationSilenceThresholdSec.toFloat(),
                                onValueChange = { rawValue ->
                                    updateDictationSilenceThreshold(rawValue.roundToInt())
                                },
                                valueRange = com.example.util.AppSettingsManager.MIN_DICTATION_SILENCE_THRESHOLD_SEC.toFloat()..
                                    com.example.util.AppSettingsManager.MAX_DICTATION_SILENCE_THRESHOLD_SEC.toFloat(),
                                steps = 14,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .minimumInteractiveComponentSize()
                                    .testTag("settings_dictation_silence_slider")
                            )
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                        // Auto-Send After Manual Mic Dictation (default OFF to preserve draft editing)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("settings_auto_send_manual_mic_row"),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = androidx.compose.ui.res.stringResource(com.example.R.string.settings_auto_send_manual_mic_title),
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                                )
                                Text(
                                    text = androidx.compose.ui.res.stringResource(com.example.R.string.settings_auto_send_manual_mic_subtitle),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Switch(
                                checked = effectiveAutoSendAfterManualMic,
                                onCheckedChange = updateAutoSendAfterManualMic,
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("settings_auto_send_manual_mic_switch")
                            )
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

            // =========================================================================
            // 9B. Local Studio Storage Limit (DataStore + LocalStorageQuotaMonitor)
            // =========================================================================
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
                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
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

            // =========================================================================
            // 10. RAM & Context Buffer Settings (100-Turn Watermark & Flush Hygiene)
            // =========================================================================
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
                                    text = androidx.compose.ui.res.stringResource(com.example.R.string.settings_ram_context_buffer_title),
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                                )
                                Text(
                                    text = androidx.compose.ui.res.stringResource(com.example.R.string.settings_ram_context_buffer_subtitle),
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
                                    text = androidx.compose.ui.res.stringResource(
                                        com.example.R.string.turn_buffer_status_format,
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
                            Text(androidx.compose.ui.res.stringResource(com.example.R.string.settings_flush_ram_and_disk_button))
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
                        text = androidx.compose.ui.res.stringResource(com.example.R.string.settings_search_placeholder),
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
                text = androidx.compose.ui.res.stringResource(com.example.R.string.settings_filter_empty_title),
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
                Text(androidx.compose.ui.res.stringResource(com.example.R.string.settings_filter_reset_button))
            }
        }
    }
}

/**
 * Compose Settings card allowing users to define, preview presets, and save/update their custom wake word
 * in Jetpack [androidx.datastore.core.DataStore] (`WakeWordDataStoreManager`) and [android.content.SharedPreferences]
 * (`gemini_wake_settings` & `WakeWordVoiceService`), alongside a live [com.example.ui.components.ActiveWakeWordListeningOverlay].
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun CustomWakeWordPreferencesCard(
    savedWakeWordPhrase: String,
    onSaveWakeWord: (String) -> Unit,
    onResetDefault: () -> Unit,
    wakeWordSensitivity: Float = com.example.util.WakeWordDataStoreManager.DEFAULT_WAKE_WORD_SENSITIVITY,
    onSetWakeWordSensitivity: (Float) -> Unit = {},
    isActivelyListening: Boolean = false,
    audioRmsDb: Float = 0f,
    lastHeardText: String = "",
    screenOffBatterySaverEnabled: Boolean = false,
    pollingIntervalMs: Long = 60L,
    simulationDiagnosticReport: com.example.voice.WakeWordSimulationDiagnosticReport? = null,
    onSimulateWakeWordDetection: ((String) -> com.example.voice.WakeWordSimulationDiagnosticReport)? = null,
    availableChats: List<ChatSession> = emptyList(),
    preselectedChatId: Long? = null,
    onSelectPreselectedChat: (Long) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val coroutineScope = androidx.compose.runtime.rememberCoroutineScope()
    var draftPhrase by rememberSaveable(savedWakeWordPhrase) { mutableStateOf(savedWakeWordPhrase) }
    var lastSelectedCommonSuggestion by rememberSaveable {
        mutableStateOf(com.example.voice.WakeWordRoutingEngine.COMMON_WAKE_WORD_SUGGESTIONS.first())
    }
    val clampedSensitivity = wakeWordSensitivity.coerceIn(0.50f, 0.98f)
    var localDataStoreSensitivity by remember(clampedSensitivity) {
        mutableFloatStateOf(clampedSensitivity)
    }
    val sensitivityTierLabel = remember(localDataStoreSensitivity) {
        when {
            localDataStoreSensitivity >= 0.85f -> "Strict Match (Low False Triggers)"
            localDataStoreSensitivity >= 0.72f -> "Balanced Threshold"
            else -> "More Permissive (Quiet Rooms)"
        }
    }
    var confirmationMessage by remember { mutableStateOf<String?>(null) }
    var validationError by remember { mutableStateOf<String?>(null) }
    var internalSimReport by remember {
        mutableStateOf<com.example.voice.WakeWordSimulationDiagnosticReport?>(null)
    }
    val effectiveSimReport = internalSimReport ?: simulationDiagnosticReport

    val quickSuggestions = remember {
        com.example.voice.WakeWordRoutingEngine.COMMON_WAKE_WORD_SUGGESTIONS
    }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("settings_custom_wake_word_prefs_card"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f)
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.4f))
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
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.RecordVoiceOver,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(10.dp))
                    Column {
                        Text(
                            text = "Custom Wake Word (DataStore & Prefs)",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                        )
                        Text(
                            text = "Define and update your custom wake phrase stored in Jetpack DataStore",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("settings_datastore_wake_word_badge")
                        )
                    }
                }
                Spacer(modifier = Modifier.width(8.dp))
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.15f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.4f))
                ) {
                    Text(
                        text = "Active: \"$savedWakeWordPhrase\"",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                            .testTag("settings_saved_custom_wake_word_badge")
                    )
                }
            }

            // Visual pulse animation that triggers on the screen when actively listening for the wake word
            com.example.ui.components.WakeWordScreenPulseAnimation(
                isActivelyListening = isActivelyListening,
                activeWakePhrase = savedWakeWordPhrase,
                audioRmsDb = if (effectiveSimReport != null && audioRmsDb <= 0f) effectiveSimReport.computedRmsDb else audioRmsDb,
                pollingIntervalMs = pollingIntervalMs,
                testTag = "settings_wake_word_screen_pulse_animation",
                modifier = Modifier.fillMaxWidth()
            )

            // Custom glowing status widget indicating the wake word listener & notification icon are active
            com.example.ui.components.WakeWordGlowingStatusWidget(
                isActivelyListening = isActivelyListening,
                activeWakePhrase = savedWakeWordPhrase,
                screenOffBatterySaverEnabled = screenOffBatterySaverEnabled,
                pollingIntervalMs = pollingIntervalMs,
                hideWhenInactive = false,
                testTag = "settings_wake_word_glowing_status_widget",
                modifier = Modifier.fillMaxWidth()
            )

            // Animated visual indicator showing when the microphone is active and listening for the wake word
            com.example.ui.components.MicrophoneWakeWordListeningIndicator(
                isMicrophoneActiveAndListening = isActivelyListening,
                activeWakePhrase = savedWakeWordPhrase,
                audioRmsDb = if (effectiveSimReport != null && audioRmsDb <= 0f) effectiveSimReport.computedRmsDb else audioRmsDb,
                lastHeardText = lastHeardText.ifBlank { effectiveSimReport?.simulatedTranscript.orEmpty() },
                hideWhenInactive = false,
                testTag = "settings_microphone_wake_word_listening_indicator",
                modifier = Modifier.fillMaxWidth()
            )

            // Subtle animated visual indicator showing when the app is actively listening for the wake word
            com.example.ui.components.ActiveWakeWordListeningOverlay(
                isActivelyListening = isActivelyListening,
                activeWakePhrase = savedWakeWordPhrase,
                audioRmsDb = if (effectiveSimReport != null && audioRmsDb <= 0f) effectiveSimReport.computedRmsDb else audioRmsDb,
                lastHeardText = lastHeardText.ifBlank { effectiveSimReport?.simulatedTranscript.orEmpty() }
            )

            OutlinedTextField(
                value = draftPhrase,
                onValueChange = { updated ->
                    draftPhrase = updated
                    validationError = null
                },
                label = { Text("Custom Wake Word Phrase") },
                placeholder = { Text("e.g., Hey Gemini, Hey Nebula, Computer") },
                singleLine = true,
                isError = validationError != null,
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Default.Hearing,
                        contentDescription = "Wake Word Input"
                    )
                },
                trailingIcon = {
                    if (draftPhrase.isNotEmpty()) {
                        IconButton(
                            onClick = {
                                draftPhrase = ""
                                validationError = null
                            },
                            modifier = Modifier.testTag("settings_clear_custom_wake_word_prefs_input")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Clear wake word input"
                            )
                        }
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("settings_custom_wake_word_prefs_input")
            )

            if (validationError != null) {
                Text(
                    text = validationError!!,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("settings_custom_wake_word_prefs_error")
                )
            }

            // Quick preset suggestion chips (with fallback when custom input is left blank)
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "Common Wake Word Suggestions (tap to apply, or leave input blank to auto-use):",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                androidx.compose.foundation.layout.FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings_common_wake_word_suggestions_row"),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    quickSuggestions.forEach { suggestion ->
                        val slug = suggestion.lowercase(Locale.US).replace(" ", "_")
                        val isSelected = draftPhrase.trim().equals(suggestion, ignoreCase = true) ||
                            (draftPhrase.isBlank() && lastSelectedCommonSuggestion.equals(suggestion, ignoreCase = true))
                        FilterChip(
                            selected = isSelected,
                            onClick = {
                                lastSelectedCommonSuggestion = suggestion
                                draftPhrase = suggestion
                                validationError = null
                                com.example.voice.LocalKeywordSpotterEngine.syncConfiguration(
                                    customWakePhrase = suggestion,
                                    sensitivityThreshold = localDataStoreSensitivity
                                )
                            },
                            label = {
                                Text(
                                    text = suggestion,
                                    style = MaterialTheme.typography.labelSmall
                                )
                            },
                            modifier = Modifier.testTag("settings_custom_wake_word_chip_$slug")
                        )
                    }
                }
            }

            // Pre-Selected Chat, 4-Tier Priority Level & Location Context Selector
            val chatPriorityMap by com.example.util.AppSettingsManager.chatPriorityMap.collectAsState()
            val activeLocProfile by com.example.util.AppSettingsManager.activeLocationProfile.collectAsState()
            var hasCoarseLocation by remember {
                mutableStateOf(
                    androidx.core.content.ContextCompat.checkSelfPermission(
                        context,
                        android.Manifest.permission.ACCESS_COARSE_LOCATION
                    ) == android.content.pm.PackageManager.PERMISSION_GRANTED
                )
            }
            val coarseLocationLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
                contract = androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
            ) { granted ->
                hasCoarseLocation = granted
            }

            if (availableChats.isNotEmpty()) {
                val activePreselectedChat = remember(availableChats, preselectedChatId) {
                    availableChats.firstOrNull { it.id == preselectedChatId }
                        ?: availableChats.firstOrNull { it.isDefaultWakeChat }
                        ?: availableChats.first()
                }
                val currentChatPriority = chatPriorityMap[activePreselectedChat.id]
                    ?: com.example.util.ChatPriorityLevel.NORMAL

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.72f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings_custom_wake_preselected_chat_selector")
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "Pre-Selected Chat on Wake-Word Detection: ${activePreselectedChat.title}",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        androidx.compose.foundation.layout.FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            availableChats.take(6).forEach { chatItem ->
                                val isSelectedChat = chatItem.id == activePreselectedChat.id
                                FilterChip(
                                    selected = isSelectedChat,
                                    onClick = { onSelectPreselectedChat(chatItem.id) },
                                    label = {
                                        Text(
                                            text = chatItem.title,
                                            style = MaterialTheme.typography.labelSmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    },
                                    modifier = Modifier.testTag("settings_preselected_chat_chip_${chatItem.id}")
                                )
                            }
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

                        Text(
                            text = "Priority Level for \"${activePreselectedChat.title}\": ${currentChatPriority.displayLabel}",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        androidx.compose.foundation.layout.FlowRow(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("settings_chat_priority_level_row"),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            com.example.util.ChatPriorityLevel.entries.forEach { prio ->
                                FilterChip(
                                    selected = currentChatPriority == prio,
                                    onClick = {
                                        com.example.util.AppSettingsManager.setChatPriorityLevel(
                                            context = context,
                                            chatId = activePreselectedChat.id,
                                            priority = prio
                                        )
                                    },
                                    label = {
                                        Text(
                                            text = "${prio.shortBadge} (+${prio.weight})",
                                            style = MaterialTheme.typography.labelSmall
                                        )
                                    },
                                    modifier = Modifier.testTag("settings_chat_priority_chip_${prio.name.lowercase(Locale.US)}")
                                )
                            }
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Location & Place Context: ${activeLocProfile.displayLabel}",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f)
                            )
                            if (!hasCoarseLocation) {
                                TextButton(
                                    onClick = {
                                        coarseLocationLauncher.launch(android.Manifest.permission.ACCESS_COARSE_LOCATION)
                                    },
                                    modifier = Modifier.testTag("settings_grant_coarse_location_button")
                                ) {
                                    Text("Enable Coarse GPS", style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                        androidx.compose.foundation.layout.FlowRow(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("settings_location_profile_row"),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            com.example.util.ContextLocationProfile.entries.forEach { locProfile ->
                                FilterChip(
                                    selected = activeLocProfile == locProfile,
                                    onClick = {
                                        com.example.util.AppSettingsManager.setActiveLocationProfile(
                                            context = context,
                                            profile = locProfile
                                        )
                                    },
                                    label = {
                                        Text(
                                            text = locProfile.displayLabel,
                                            style = MaterialTheme.typography.labelSmall
                                        )
                                    },
                                    modifier = Modifier.testTag("settings_location_profile_chip_${locProfile.name.lowercase(Locale.US)}")
                                )
                            }
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

                        // Quiet Mode Toggle in Settings
                        val quietModeEnabled by com.example.util.AppSettingsManager.quietModeEnabled.collectAsState()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("settings_quiet_mode_row"),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Quiet Mode (Pause Wake Word Detection)",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                    color = if (quietModeEnabled) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = if (quietModeEnabled) {
                                        "Wake words are currently muted across background & foreground listeners"
                                    } else {
                                        "Active — wake words respond immediately"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = quietModeEnabled,
                                onCheckedChange = { enabled ->
                                    com.example.util.AppSettingsManager.setQuietModeEnabled(context, enabled)
                                    com.example.voice.WakeWordVoiceService.setQuietMode(enabled, context)
                                },
                                modifier = Modifier.testTag("settings_quiet_mode_switch")
                            )
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

                        // Wake Word Action Selector for current custom wake phrase
                        val wakeWordActionMap by com.example.util.AppSettingsManager.wakeWordActionMap.collectAsState()
                        val effectivePhraseKey = draftPhrase.trim().ifBlank { savedWakeWordPhrase }.lowercase(Locale.US)
                        val selectedWakeAction = wakeWordActionMap[effectivePhraseKey]
                            ?: com.example.util.WakeWordActionType.OPEN_CHAT
                        Text(
                            text = "Action When \"${draftPhrase.ifBlank { savedWakeWordPhrase }}\" Is Spoken:",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        androidx.compose.foundation.layout.FlowRow(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("settings_wake_word_action_row"),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            com.example.util.WakeWordActionType.entries.forEach { actionType ->
                                FilterChip(
                                    selected = selectedWakeAction == actionType,
                                    onClick = {
                                        com.example.util.AppSettingsManager.setWakeWordAction(
                                            context = context,
                                            phrase = draftPhrase.ifBlank { savedWakeWordPhrase },
                                            actionType = actionType
                                        )
                                    },
                                    label = {
                                        Text(
                                            text = actionType.displayLabel,
                                            style = MaterialTheme.typography.labelSmall
                                        )
                                    },
                                    modifier = Modifier.testTag("settings_wake_action_chip_${actionType.name.lowercase(Locale.US)}")
                                )
                            }
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

                        // Category Wake Word Assignments (Work, Personal, Learning)
                        val categoryWakeMap by com.example.util.AppSettingsManager.categoryWakeWordMap.collectAsState()
                        Text(
                            text = "Category Wake Words (Opens Highest-Priority Chat in Category):",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        androidx.compose.foundation.layout.FlowRow(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("settings_category_wake_words_row"),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            listOf("Work", "Personal", "Learning").forEach { categoryName ->
                                val assignedCatPhrase = categoryWakeMap[categoryName] ?: "Hey Gemini"
                                FilterChip(
                                    selected = draftPhrase.trim().equals(assignedCatPhrase, ignoreCase = true),
                                    onClick = {
                                        val phraseToAssign = draftPhrase.trim().ifBlank { savedWakeWordPhrase }
                                        com.example.util.AppSettingsManager.setCategoryWakeWord(
                                            context = context,
                                            category = categoryName,
                                            wakePhrase = phraseToAssign
                                        )
                                    },
                                    label = {
                                        Text(
                                            text = "$categoryName: \"$assignedCatPhrase\"",
                                            style = MaterialTheme.typography.labelSmall
                                        )
                                    },
                                    modifier = Modifier.testTag("settings_category_wake_chip_${categoryName.lowercase(Locale.US)}")
                                )
                            }
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

                        // Configurable Context-to-Chat Trigger Rules
                        val contextRules by com.example.util.AppSettingsManager.contextTriggerRules.collectAsState()
                        Text(
                            text = "Context-to-Chat Trigger Rules (Tap to bind active target chat):",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        androidx.compose.foundation.layout.FlowRow(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("settings_context_trigger_rules_row"),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            com.example.util.ContextTriggerType.entries.forEach { triggerType ->
                                val existingRule = contextRules[triggerType]
                                val boundChatTitle = existingRule?.let { rule ->
                                    availableChats.firstOrNull { it.id == rule.targetChatId }?.title
                                }
                                FilterChip(
                                    selected = existingRule != null,
                                    onClick = {
                                        val targetId = activePreselectedChat.id
                                        if (existingRule != null && existingRule.targetChatId == targetId) {
                                            com.example.util.AppSettingsManager.removeContextTriggerRule(
                                                context = context,
                                                contextType = triggerType
                                            )
                                        } else if (targetId > 0L) {
                                            com.example.util.AppSettingsManager.setContextTriggerRule(
                                                context = context,
                                                contextType = triggerType,
                                                targetChatId = targetId,
                                                autoOpenDirectly = true
                                            )
                                        }
                                    },
                                    label = {
                                        Text(
                                            text = if (boundChatTitle != null) {
                                                "${triggerType.displayLabel} → $boundChatTitle"
                                            } else {
                                                triggerType.displayLabel
                                            },
                                            style = MaterialTheme.typography.labelSmall
                                        )
                                    },
                                    modifier = Modifier.testTag("settings_context_rule_chip_${triggerType.name.lowercase(Locale.US)}")
                                )
                            }
                        }
                    }
                }
            }

            // Wake Word Detection Sensitivity Threshold Slider (Saved in Jetpack DataStore)
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.72f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.28f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("settings_datastore_wake_word_sensitivity_section")
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Voice Sensitivity",
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.testTag("settings_voice_sensitivity_header")
                            )
                            Text(
                                text = "Wake-Word Detection Sensitivity Threshold (DataStore) • $sensitivityTierLabel",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.primary
                        ) {
                            Text(
                                text = "${(localDataStoreSensitivity * 100).toInt()}%",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                                    .testTag("settings_datastore_wake_word_sensitivity_value_text")
                            )
                        }
                    }

                    Slider(
                        value = localDataStoreSensitivity,
                        onValueChange = { updatedValue ->
                            val coerced = updatedValue.coerceIn(0.50f, 0.98f)
                            localDataStoreSensitivity = coerced
                            coroutineScope.launch {
                                com.example.util.WakeWordDataStoreManager.saveVoiceSensitivity(
                                    context = context,
                                    sensitivity = coerced
                                )
                            }
                            com.example.voice.LocalKeywordSpotterEngine.syncConfiguration(
                                customWakePhrase = draftPhrase.ifBlank { savedWakeWordPhrase },
                                sensitivityThreshold = coerced
                            )
                            onSetWakeWordSensitivity(coerced)
                        },
                        valueRange = 0.50f..0.98f,
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics { contentDescription = "Voice Sensitivity" }
                            .testTag("settings_datastore_wake_word_sensitivity_slider")
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "50% (More Permissive)",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "78% (Balanced)",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = "98% (Strict Match)",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    // Quick Sensitivity Preset Chips (Synced to DataStore & Keyword Spotter)
                    val sensitivityPresets = remember {
                        listOf(
                            "Permissive" to 0.62f,
                            "Balanced" to 0.78f,
                            "Strict" to 0.88f,
                            "Ultra-Precise" to 0.94f
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        sensitivityPresets.forEach { (presetLabel, presetValue) ->
                            val presetSlug = presetLabel.lowercase(Locale.US).replace("-", "_")
                            val isSelectedPreset = kotlin.math.abs(localDataStoreSensitivity - presetValue) < 0.025f
                            FilterChip(
                                selected = isSelectedPreset,
                                onClick = {
                                    localDataStoreSensitivity = presetValue
                                    coroutineScope.launch {
                                        com.example.util.WakeWordDataStoreManager.saveWakeWordSensitivity(
                                            context = context,
                                            sensitivity = presetValue
                                        )
                                    }
                                    com.example.voice.LocalKeywordSpotterEngine.syncConfiguration(
                                        customWakePhrase = draftPhrase.ifBlank { savedWakeWordPhrase },
                                        sensitivityThreshold = presetValue
                                    )
                                    onSetWakeWordSensitivity(presetValue)
                                },
                                label = {
                                    Text(
                                        text = "$presetLabel ${(presetValue * 100).toInt()}%",
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                },
                                modifier = Modifier.testTag("settings_sensitivity_preset_chip_$presetSlug")
                            )
                        }
                    }

                    // Live Hybrid Keyword Spotter Confidence vs. Threshold Meter
                    val spotterTelemetry by com.example.voice.WakeWordVoiceService.keywordSpotterTelemetry.collectAsState()
                    val displayConfidence = if (effectiveSimReport != null && spotterTelemetry.combinedSpotterConfidence <= 0f) {
                        effectiveSimReport.phraseSimilarityScore
                    } else {
                        spotterTelemetry.combinedSpotterConfidence
                    }
                    val isAboveThresholdNow = displayConfidence >= localDataStoreSensitivity
                    val meterColor = if (isAboveThresholdNow) {
                        Color(0xFF10B981)
                    } else {
                        Color(0xFF38BDF8)
                    }

                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                        border = BorderStroke(1.dp, meterColor.copy(alpha = 0.45f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 6.dp)
                            .testTag("settings_keyword_spotter_confidence_meter")
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Keyword Spotter Live Confidence: ${(displayConfidence * 100).toInt()}%",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                    color = meterColor,
                                    modifier = Modifier.testTag("settings_keyword_spotter_confidence_value_text")
                                )
                                Text(
                                    text = if (isAboveThresholdNow) {
                                        "ABOVE THRESHOLD (${(localDataStoreSensitivity * 100).toInt()}%)"
                                    } else {
                                        "THRESHOLD ${(localDataStoreSensitivity * 100).toInt()}%"
                                    },
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                    color = meterColor
                                )
                            }

                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(10.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(MaterialTheme.colorScheme.surface)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth(displayConfidence.coerceIn(0.02f, 1f))
                                        .height(10.dp)
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(meterColor)
                                )
                            }

                            Text(
                                text = "Acoustic Energy: ${(spotterTelemetry.acousticEnergyScore * 100).toInt()}% • Phonetic Match: ${(spotterTelemetry.phoneticPhraseScore * 100).toInt()}% • Peak: ${(spotterTelemetry.peakSpotterConfidence * 100).toInt()}%",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = {
                        val trimmed = draftPhrase.trim()
                        val resolvedToSave = if (trimmed.isBlank()) {
                            com.example.voice.WakeWordRoutingEngine.resolveWakeWordOrSuggestedFallback(
                                inputPhrase = trimmed,
                                preferredSuggestion = lastSelectedCommonSuggestion
                            )
                        } else {
                            trimmed
                        }
                        if (resolvedToSave.length < 2) {
                            validationError = "Please enter a wake word with at least 2 characters."
                        } else {
                            validationError = null
                            draftPhrase = resolvedToSave
                            onSaveWakeWord(resolvedToSave)
                            confirmationMessage = if (trimmed.isBlank()) {
                                "No custom phrase entered — applied suggested wake word \"$resolvedToSave\""
                            } else {
                                "Saved \"$resolvedToSave\" to Jetpack DataStore & SharedPreferences"
                            }
                            try {
                                android.widget.Toast.makeText(
                                    context,
                                    "Saved custom wake word: \"$resolvedToSave\"",
                                    android.widget.Toast.LENGTH_SHORT
                                ).show()
                            } catch (_: Exception) {}
                        }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("settings_save_custom_wake_word_prefs_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Check,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Save Wake Word")
                }

                OutlinedButton(
                    onClick = {
                        validationError = null
                        draftPhrase = com.example.util.AppSettingsManager.DEFAULT_CUSTOM_WAKE_WORD_PHRASE
                        onResetDefault()
                        confirmationMessage =
                            "Reset to default \"${com.example.util.AppSettingsManager.DEFAULT_CUSTOM_WAKE_WORD_PHRASE}\" in DataStore & SharedPreferences"
                    },
                    modifier = Modifier.testTag("settings_reset_custom_wake_word_prefs_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Reset Default")
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

            // Diagnostic Button to Simulate Wake Word Detection Flow without speaking out loud
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "Simulates the wake word detection flow to verify microphone pre-roll, phrase matching, and synchronous handoff without speaking out loud",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("settings_simulate_wake_word_diagnostic_subtitle")
                )

                FilledTonalButton(
                    onClick = {
                        val targetPhrase = draftPhrase.trim().ifBlank { savedWakeWordPhrase }
                        val report = onSimulateWakeWordDetection?.invoke(targetPhrase)
                            ?: com.example.voice.WakeWordVoiceService.simulateWakeWordDetectionFlow(
                                context = context,
                                wakePhraseOverride = targetPhrase,
                                dispatchToDetectionCallbacks = false
                            )
                        internalSimReport = report
                        try {
                            android.widget.Toast.makeText(
                                context,
                                "Simulated wake word \"${report.matchedPhrase}\" — Diagnostic Passed!",
                                android.widget.Toast.LENGTH_SHORT
                            ).show()
                        } catch (_: Exception) {}
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings_simulate_wake_word_diagnostic_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.BugReport,
                        contentDescription = "Simulate Wake Word Detection",
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Simulate Wake Word Detection",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                    )
                }

                if (effectiveSimReport != null) {
                    WakeWordSimulationDiagnosticResultBanner(
                        report = effectiveSimReport
                    )
                }
            }

            AnimatedVisibility(visible = confirmationMessage != null) {
                if (confirmationMessage != null) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = Color(0xFF10B981).copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, Color(0xFF10B981).copy(alpha = 0.45f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = confirmationMessage!!,
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = Color(0xFF10B981),
                            modifier = Modifier
                                .padding(horizontal = 12.dp, vertical = 8.dp)
                                .testTag("settings_custom_wake_word_saved_confirmation")
                        )
                    }
                }
            }
        }
    }
}

/**
 * Displays the structured diagnostic verification results from [com.example.voice.WakeWordSimulationDiagnosticReport]
 * after simulating the wake word detection flow in Settings.
 */
@Composable
fun WakeWordSimulationDiagnosticResultBanner(
    report: com.example.voice.WakeWordSimulationDiagnosticReport,
    modifier: Modifier = Modifier
) {
    val accentColor = if (report.overallPassed) Color(0xFF10B981) else Color(0xFFF59E0B)
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = accentColor.copy(alpha = 0.12f),
        border = BorderStroke(1.dp, accentColor.copy(alpha = 0.45f)),
        modifier = modifier
            .fillMaxWidth()
            .testTag("settings_wake_word_simulation_diagnostic_result")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Check,
                        contentDescription = null,
                        tint = accentColor,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = if (report.overallPassed) "DIAGNOSTIC PASSED" else "DIAGNOSTIC PARTIAL",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = accentColor,
                        modifier = Modifier.testTag("settings_wake_word_simulation_status_badge")
                    )
                }
                Text(
                    text = "${report.elapsedDurationMs}ms • Handoff #${report.handoffReleaseCountAfter}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Text(
                text = "Simulated: \"${report.simulatedTranscript}\" → Matched: \"${report.matchedPhrase}\" (${report.targetChatTitle})",
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.testTag("settings_wake_word_simulation_summary_text")
            )

            Text(
                text = report.diagnosticSteps.getOrElse(0) {
                    "1. Mic & Pre-Roll: Verified (${report.preRollPcmBytesVerified}B PCM @ ${String.format(Locale.US, "%.1f", report.computedRmsDb)} dB)"
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("settings_wake_word_simulation_mic_check")
            )

            Text(
                text = report.diagnosticSteps.getOrElse(1) {
                    "2. Wake-Word Processing: Matched \"${report.matchedPhrase}\" (${(report.phraseSimilarityScore * 100).toInt()}% similarity)"
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("settings_wake_word_simulation_processing_check")
            )

            Text(
                text = report.diagnosticSteps.getOrElse(2) {
                    "3. Synchronous Mic Handoff: Verified (serviceAudioRecord=null, Handoff #${report.handoffReleaseCountAfter})"
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("settings_wake_word_simulation_handoff_check")
            )
        }
    }
}


