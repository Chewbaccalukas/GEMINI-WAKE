package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Hearing
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Tune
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.example.R
import com.example.data.firebase.FirestoreChatDoc
import com.example.data.model.ChatSession
import com.example.data.model.WakeWord
import com.example.data.model.WakeWordSample
import com.example.ui.components.GemiSecondaryBackButton
import com.example.ui.components.MicrophonePermissionStatusBanner
import com.example.ui.components.MicrophoneWakeWordListeningIndicator
import com.example.ui.components.TopBarClockTrackerDrawerButton
import com.example.ui.components.VoiceWaveformVisualizer
import com.example.ui.components.WakeSensitivityAndAliasesCard
import com.example.ui.components.WakeWordGlowingStatusWidget
import com.example.ui.components.WakeWordScreenPulseAnimation
import com.example.ui.components.rememberAdaptiveTopBarExpandedHeight
import com.example.util.AppSettingsManager
import com.example.util.ChatPriorityLevel
import com.example.util.ContextLocationProfile
import com.example.util.ContextTriggerType
import com.example.util.DefaultWakeChatRoutingMode
import com.example.util.WakeWordActionType
import com.example.util.WakeWordDataStoreManager
import com.example.voice.AudioCommandSanitizer
import com.example.voice.LocalKeywordSpotterEngine
import com.example.voice.WakeSensitivityLevel
import com.example.voice.WakeWordRoutingEngine
import com.example.voice.WakeWordSimulationDiagnosticReport
import com.example.voice.WakeWordVoiceService
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Dedicated Material 3 screen (`Screen.WakeWordSettings`, route `"settings/wake_word"`)
 * consolidating all custom wake-word configuration, voice sensitivity calibration,
 * wake-to-chat routing, hands-free command triggers, and live microphone testing.
 *
 * Adaptive across handhelds (`Samsung Galaxy Note 20 5G`, `412x915dp`) and tablets
 * (`Lenovo IdeaTab Gen 2`, `800x1280dp` via centered `widthIn(max = 760.dp)`).
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun WakeWordSettingsScreen(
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
    onAddCustomWakeWordWithAction: ((chatId: Long, phrase: String, sensitivity: Float, actionType: WakeWordActionType, newChatTitle: String?, starterPrompt: String?) -> Unit)? = null,
    onAddCustomWakeWordWithNewChat: (phrase: String, newChatTitle: String, sensitivity: Float) -> Unit = { _, _, _ -> },
    onUpdateWakeWordPhrase: (id: Long, newPhrase: String) -> Unit = { _, _ -> },
    onUpdateWakeWordActionAndPrompt: ((wakeWordId: Long, phrase: String, actionType: WakeWordActionType, newChatTitle: String?, starterPrompt: String?) -> Unit)? = null,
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
    onOpenDiagnostics: () -> Unit = {},
    onOpenChat: (Long) -> Unit = {},
    onSetDefaultWakeChat: (Long) -> Unit = {},
    onCreateNewWakeTargetChat: (title: String, wakePhrase: String) -> Unit = { _, _ -> },
    favoriteChatIds: Set<Long> = emptySet(),
    onToggleFavoriteChat: (Long) -> Unit = {},
    contextualRoutingEnabled: Boolean = true,
    onToggleContextualRouting: (Boolean) -> Unit = {},
    promptFavoritesOnWake: Boolean = false,
    onTogglePromptFavoritesOnWake: (Boolean) -> Unit = {},
    allSamples: List<WakeWordSample> = emptyList(),
    activeRecordingSlot: Int? = null,
    recordingDurationMs: Long = 0L,
    currentlyPlayingPath: String? = null,
    onStartSnippetRecording: (chatId: Long, slotIndex: Int) -> Unit = { _, _ -> },
    onStopSnippetRecording: (chatId: Long, slotIndex: Int) -> Unit = { _, _ -> },
    onPlaySnippetPreview: (String) -> Unit = {},
    onStopSnippetPreview: () -> Unit = {},
    lowPowerModeEnabled: Boolean? = null,
    offlineQuestQueueingEnabled: Boolean? = null,
    onToggleOfflineQuestQueueing: ((Boolean) -> Unit)? = null,
    pendingOfflineSyncCount: Int = 0,
    savedCustomWakeWordPhrase: String? = null,
    onSaveCustomWakeWordToPrefs: ((String) -> Unit)? = null,
    onResetCustomWakeWordInPrefs: (() -> Unit)? = null,
    onSimulateWakeWordDiagnostic: ((String) -> WakeWordSimulationDiagnosticReport)? = null,
    screenOffBatterySaverEnabled: Boolean? = null,
    activeWakeWordPollingIntervalMs: Long? = null,
    cloudBackupChats: List<FirestoreChatDoc> = emptyList(),
    onSelectFirestoreWakeChat: (FirestoreChatDoc) -> Unit = {},
    predefinedWakeWords: List<String> = LocalKeywordSpotterEngine.PREDEFINED_WAKE_WORDS,
    onSelectPredefinedWakeWord: (String) -> Unit = {},
    isTrainingCustomWakeTemplate: Boolean = false,
    customWakeTemplateStatusMessage: String? = null,
    onTrainCustomWakeWordTemplate: (String) -> Unit = {},
    defaultWakeRoutingMode: DefaultWakeChatRoutingMode = DefaultWakeChatRoutingMode.LAST_ACTIVE_CHAT,
    onSetDefaultWakeRoutingMode: (DefaultWakeChatRoutingMode) -> Unit = {},
    designatedWakeFavoriteChatId: Long? = null,
    onSetDesignatedWakeFavoriteChatId: (Long?) -> Unit = {},
    onOpenWakeWordCalibration: () -> Unit = {},
    voiceActivityState: com.example.voice.VoiceActivityIndicatorState? = null,
    onToggleActivityListening: (() -> Unit)? = null,
    onCancelPendingActivityConfirmation: () -> Unit = {},
    onOpenKeywordDictionary: () -> Unit = {},
    onOpenVoiceBookmarks: () -> Unit = {},
    onSaveCustomWakeWordAssociation: ((phrase: String, targetChatId: Long?) -> Unit)? = null,
    wakeSensitivityConfig: com.example.voice.WakeSensitivityConfig? = null,
    onToggleAiAutoSensitivity: ((Boolean) -> Unit)? = null,
    onSensitivitySliderChanged: ((Float) -> Unit)? = null,
    onResetAiSensitivityBias: (() -> Unit)? = null,
    onRunAiSensitivityCalibrationNow: (() -> Unit)? = null,
    onLaunchPersonaChat: (com.example.voice.AiPersonaWakeProfile) -> Unit = {}
) {
    BackHandler { onBack() }

    val context = LocalContext.current
    val hapticFeedback = LocalHapticFeedback.current
    val coroutineScope = rememberCoroutineScope()

    LaunchedEffect(context) {
        AppSettingsManager.ensureInitialized(context)
    }

    val globalLowPowerMode by AppSettingsManager.lowPowerModeEnabled.collectAsState()
    val effectiveLowPowerMode = lowPowerModeEnabled ?: globalLowPowerMode
    val globalOfflineQueueing by AppSettingsManager.offlineQuestQueueingEnabled.collectAsState()
    val effectiveOfflineQueueing = offlineQuestQueueingEnabled ?: globalOfflineQueueing

    val globalScreenOffBatterySaver by AppSettingsManager.screenOffBatterySaverEnabled.collectAsState()
    val dataStoreScreenOffBatterySaverFlow = remember(context) {
        WakeWordDataStoreManager.observeScreenOffBatterySaver(context)
    }
    val dataStoreScreenOffBatterySaver by dataStoreScreenOffBatterySaverFlow.collectAsState(
        initial = globalScreenOffBatterySaver
    )
    val wakeWizardFlow = remember(context) {
        WakeWordDataStoreManager.observeSensitivityWizardState(context)
    }
    val wakeWizardPersisted by wakeWizardFlow.collectAsState(
        initial = WakeWordDataStoreManager.sensitivityWizardPersistedState.value
    )
    val effectiveScreenOffBatterySaver =
        screenOffBatterySaverEnabled ?: (globalScreenOffBatterySaver || dataStoreScreenOffBatterySaver)

    val globalActivePollingIntervalMs by WakeWordVoiceService.activeWakeWordPollingIntervalMs.collectAsState()
    val isDeviceScreenInteractive by WakeWordVoiceService.isDeviceScreenInteractive.collectAsState()
    val effectivePollingIntervalMs = activeWakeWordPollingIntervalMs
        ?: WakeWordVoiceService.resolveEffectivePollingIntervalMs(
            batterySaverEnabled = effectiveScreenOffBatterySaver,
            isScreenInteractive = isDeviceScreenInteractive
        ).takeIf { it > 0L }
        ?: globalActivePollingIntervalMs

    val globalCustomWakeWord by AppSettingsManager.customWakeWordPhrase.collectAsState()
    val dataStoreWakeConfigFlow = remember(context) {
        WakeWordDataStoreManager.observeCustomWakeWordConfig(context)
    }
    val dataStoreWakeConfig by dataStoreWakeConfigFlow.collectAsState(
        initial = WakeWordDataStoreManager.customWakeWordConfigState.value
    )
    val dataStoreCustomWakeWord = dataStoreWakeConfig.phrase
    val effectiveSavedCustomWakeWord = savedCustomWakeWordPhrase ?: dataStoreCustomWakeWord
    val globalTargetChatId by AppSettingsManager.customWakeWordTargetChatId.collectAsState()
    val persistedTargetChatId = dataStoreWakeConfig.targetChatId ?: globalTargetChatId

    val dataStoreSensitivityFlow = remember(context) {
        WakeWordDataStoreManager.observeWakeWordSensitivity(context)
    }
    val dataStoreWakeWordSensitivity by dataStoreSensitivityFlow.collectAsState(
        initial = wakeWordSensitivity.coerceIn(0.50f, 0.98f)
    )
    val dataStoreSensitivityConfigFlow = remember(context) {
        WakeWordDataStoreManager.observeWakeSensitivityConfig(context)
    }
    val observedSensitivityConfig by dataStoreSensitivityConfigFlow.collectAsState(
        initial = WakeWordDataStoreManager.wakeSensitivityConfigState.value
    )
    val effectiveSensitivityConfig = wakeSensitivityConfig ?: observedSensitivityConfig
    val acousticVaultState by com.example.profile.AcousticProfileVaultManager.activeVault.collectAsState()
    val isDeveloperAcousticSlot =
        acousticVaultState.activeSlot == com.example.profile.AcousticProfileSlot.DEVELOPER
    val effectiveResolvedSensitivity =
        effectiveSensitivityConfig.resolveEffectiveThreshold(isDeveloperAcousticSlot)

    val clampedGlobalSensitivity = effectiveResolvedSensitivity.coerceIn(0.50f, 0.98f)
    var localGlobalSensitivity by remember(clampedGlobalSensitivity) {
        mutableFloatStateOf(clampedGlobalSensitivity)
    }
    LaunchedEffect(effectiveResolvedSensitivity, dataStoreWakeWordSensitivity) {
        val coerced = effectiveResolvedSensitivity.coerceIn(0.50f, 0.98f)
        if (abs(localGlobalSensitivity - coerced) > 0.001f) {
            localGlobalSensitivity = coerced
        }
    }
    val activePreset = remember(localGlobalSensitivity) {
        WakeSensitivityLevel.fromSensitivity(localGlobalSensitivity)
    }

    val latestServiceSimReport by WakeWordVoiceService.lastSimulationDiagnosticReport.collectAsState()
    var localSimulationReport by remember {
        mutableStateOf<WakeWordSimulationDiagnosticReport?>(null)
    }
    val activeSimulationReport = localSimulationReport ?: latestServiceSimReport

    val applyGlobalSensitivityUpdate: (Float) -> Unit = { updated ->
        val coerced = updated.coerceIn(0.50f, 0.98f)
        localGlobalSensitivity = coerced
        coroutineScope.launch {
            WakeWordDataStoreManager.saveVoiceSensitivity(
                context = context,
                sensitivity = coerced
            )
        }
        LocalKeywordSpotterEngine.syncConfiguration(
            customWakePhrase = effectiveSavedCustomWakeWord,
            sensitivityThreshold = coerced
        )
        onSetWakeWordSensitivity(coerced)
    }

    val runWakeWordSimulation: (String) -> WakeWordSimulationDiagnosticReport = { phraseToTest ->
        val cleanedPhrase = phraseToTest.trim().ifBlank { effectiveSavedCustomWakeWord }
        val report = onSimulateWakeWordDiagnostic?.invoke(cleanedPhrase)
            ?: WakeWordVoiceService.simulateWakeWordDetectionFlow(
                context = context,
                wakePhraseOverride = cleanedPhrase,
                configuredWakeWords = configuredWakeWords,
                sensitivityOverride = localGlobalSensitivity,
                dispatchToDetectionCallbacks = false
            )
        localSimulationReport = report
        report
    }

    // Search filter within dedicated Wake Word & Sensitivity screen
    var wakeSearchQuery by rememberSaveable { mutableStateOf("") }
    val configuredExtra = remember(configuredWakeWords, chats) {
        (configuredWakeWords.map { it.phrase } + chats.map { "${it.wakeWord} ${it.title}" })
            .joinToString(" ")
    }
    val matchesWakeFilter: (String) -> Boolean = { sectionKeywords ->
        val q = wakeSearchQuery.trim().lowercase(Locale.US)
        q.isEmpty() || q.split(Regex("\\s+")).all { token ->
            sectionKeywords.lowercase(Locale.US).contains(token)
        }
    }

    // State for adding & inline-editing custom wake words
    var newPhraseInput by rememberSaveable { mutableStateOf("") }
    var newChatTitleInput by rememberSaveable { mutableStateOf("") }
    var newWakeActionType by rememberSaveable { mutableStateOf(WakeWordActionType.OPEN_CHAT) }
    var newWakeStarterPromptInput by rememberSaveable { mutableStateOf("") }
    var createNewChatForWakeWord by rememberSaveable(chats.isEmpty()) { mutableStateOf(chats.isEmpty()) }
    val defaultChatId = remember(chats, persistedTargetChatId) {
        persistedTargetChatId?.takeIf { id -> id > 0L && chats.any { it.id == id } }
            ?: chats.firstOrNull { it.isDefaultWakeChat }?.id
            ?: chats.firstOrNull()?.id
            ?: 0L
    }
    var selectedTargetChatId by rememberSaveable(defaultChatId) { mutableStateOf(defaultChatId) }
    var newWakeSensitivity by rememberSaveable { mutableFloatStateOf(clampedGlobalSensitivity) }
    var validationMessage by remember { mutableStateOf<String?>(null) }

    var voiceDictationTarget by remember { mutableStateOf<String?>(null) }
    var editingWakeWordId by remember { mutableStateOf<Long?>(null) }
    var editingWakePhraseDraft by remember { mutableStateOf("") }
    var editingWakeActionDraft by remember { mutableStateOf(WakeWordActionType.OPEN_CHAT) }
    var editingWakeNewChatTitleDraft by remember { mutableStateOf("") }
    var editingWakeStarterPromptDraft by remember { mutableStateOf("") }
    var editingChatSessionId by remember { mutableStateOf<Long?>(null) }
    var editingChatWakeDraft by remember { mutableStateOf("") }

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

    var dictateDraft by remember(dictateTrigger) { mutableStateOf(dictateTrigger) }
    var sendDraft by remember(sendTrigger) { mutableStateOf(sendTrigger) }
    var heartbeatDraft by remember(heartbeatTrigger) { mutableStateOf(heartbeatTrigger) }

    val wakeWordActionMap by AppSettingsManager.wakeWordActionMap.collectAsState()
    val supportedMultiWakeActions = remember {
        listOf(
            WakeWordActionType.OPEN_CHAT,
            WakeWordActionType.START_NEW_CHAT,
            WakeWordActionType.SUMMARIZE_RECENT,
            WakeWordActionType.OPEN_SEARCH,
            WakeWordActionType.TOGGLE_QUIET_MODE
        )
    }

    val spotterTelemetry by WakeWordVoiceService.keywordSpotterTelemetry.collectAsState()
    val displayConfidence = if (activeSimulationReport != null && spotterTelemetry.combinedSpotterConfidence <= 0f) {
        activeSimulationReport.phraseSimilarityScore
    } else {
        spotterTelemetry.combinedSpotterConfidence
    }
    val isAboveThresholdNow = displayConfidence >= localGlobalSensitivity
    val meterColor = if (isAboveThresholdNow) Color(0xFF10B981) else Color(0xFF38BDF8)

    Scaffold(
        modifier = Modifier.testTag("wake_word_settings_screen"),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                expandedHeight = rememberAdaptiveTopBarExpandedHeight(),
                navigationIcon = {
                    GemiSecondaryBackButton(
                        onBack = onBack,
                        testTag = "wake_word_settings_back_button",
                        contentDescription = "Back",
                        hapticLabel = "Wake Word Settings Back"
                    )
                },
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.RecordVoiceOver,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column {
                            Text(
                                text = stringResource(R.string.wake_word_settings_screen_title),
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = stringResource(R.string.wake_word_settings_screen_subtitle),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                },
                actions = {
                    TopBarClockTrackerDrawerButton()
                    IconButton(
                        onClick = onOpenDiagnostics,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("wake_settings_open_diagnostics_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.BugReport,
                            contentDescription = "Open Diagnostics",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                    TextButton(
                        onClick = onOpenWakeWordStudio,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("wake_settings_open_studio_button")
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
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 760.dp)
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    tonalElevation = 2.dp,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    OutlinedTextField(
                        value = wakeSearchQuery,
                        onValueChange = { wakeSearchQuery = it },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Default.Search,
                                contentDescription = "Filter wake word & sensitivity settings"
                            )
                        },
                        trailingIcon = {
                            if (wakeSearchQuery.isNotEmpty()) {
                                IconButton(
                                    onClick = { wakeSearchQuery = "" },
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .minimumInteractiveComponentSize()
                                        .testTag("wake_settings_search_clear_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Clear,
                                        contentDescription = "Clear filter"
                                    )
                                }
                            }
                        },
                        placeholder = {
                            Text(
                                text = "Filter wake words, sensitivity, routing, or triggers…",
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp)
                            .testTag("wake_settings_search_input")
                    )
                }

                LazyColumn(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .testTag("wake_word_settings_lazy_column"),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    if (isSleepMode) {
                        item(key = "wake_settings_sleep_banner") {
                            SleepModeVisualBanner(
                                isSleepMode = true,
                                sleepReason = sleepModeReason,
                                onWakeUpTap = onExitSleepMode
                            )
                        }
                    }

                    item(key = "wake_settings_mic_permission") {
                        MicrophonePermissionStatusBanner(
                            hideWhenGranted = false,
                            onActivateVoiceListening = onToggleListening,
                            testTag = "wake_settings_microphone_permission_banner"
                        )
                    }

                    if (matchesWakeFilter("keyword dictionary spoken navigation chat id functions search log catalog export")) {
                        item(key = "wake_settings_keyword_dictionary_link") {
                            val dictRules by AppSettingsManager.keywordDictionaryRules.collectAsState()
                            val activeRuleCount = dictRules.count { it.isEnabled }
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("wake_settings_open_keyword_dictionary_card"),
                                shape = RoundedCornerShape(16.dp),
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.28f)
                                ),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.4f))
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(14.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = stringResource(R.string.keyword_dict_card_title),
                                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                                        )
                                        Text(
                                            text = "$activeRuleCount active keyword rules • Spoken Chat ID & function routing + 6-format log exports",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(8.dp))
                                    FilledTonalButton(
                                        onClick = onOpenKeywordDictionary,
                                        modifier = Modifier
                                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                            .minimumInteractiveComponentSize()
                                            .testTag("wake_settings_open_keyword_dictionary_button")
                                    ) {
                                        Text("Keywords")
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (matchesWakeFilter("voice bookmarks custom triggers pinned message turn jump scroll")) {
                        item(key = "wake_settings_voice_bookmarks_link") {
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("wake_settings_open_voice_bookmarks_card"),
                                shape = RoundedCornerShape(16.dp),
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.28f)
                                ),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.tertiary.copy(alpha = 0.4f))
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(14.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = stringResource(R.string.voice_bookmarks_screen_title),
                                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                                        )
                                        Text(
                                            text = stringResource(R.string.voice_bookmarks_gateway_subtitle),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(8.dp))
                                    FilledTonalButton(
                                        onClick = onOpenVoiceBookmarks,
                                        modifier = Modifier
                                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                            .minimumInteractiveComponentSize()
                                            .testTag("wake_settings_open_voice_bookmarks_button")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Bookmark,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("Bookmarks")
                                    }
                                }
                            }
                        }
                    }

                    if (matchesWakeFilter("acoustic profile vault general auto quiet noisy developer silent auto swap rms threshold gauge diagnostics near miss")) {
                        item(key = "wake_settings_unified_acoustic_vault_panel") {
                            val activePhrasesForDiag = remember(configuredWakeWords, chats, effectiveSavedCustomWakeWord) {
                                buildList {
                                    add("Gemi")
                                    if (effectiveSavedCustomWakeWord.isNotBlank()) add(effectiveSavedCustomWakeWord)
                                    configuredWakeWords.filter { it.isEnabled }.forEach { add(it.phrase) }
                                    chats.mapNotNull { it.wakeWord.takeIf { w -> w.isNotBlank() } }.forEach { add(it) }
                                }.distinct()
                            }
                            com.example.ui.components.UnifiedAcousticCalibrationPanel(
                                configuredWakePhrases = activePhrasesForDiag,
                                isVoicePipelineBusy = { isListening }
                            )
                        }
                    }

                    // =========================================================================
                    // 0. Unconfigured AI Sensitivity Calibration Wizard Card
                    // =========================================================================
                    if (wakeWizardPersisted.shouldShowUnconfiguredCard) {
                        item(key = "wake_settings_sensitivity_wizard_item") {
                            com.example.ui.components.SensitivityCalibrationWizardCard(
                                tagPrefix = "wake_settings",
                                onStartWizard = {
                                    com.example.voice.SensitivityCalibrationWizardEngine.openWizard(context)
                                },
                                onDismissCard = {
                                    coroutineScope.launch {
                                        WakeWordDataStoreManager.dismissSensitivityWizard(context)
                                    }
                                }
                            )
                        }
                    }

                    // =========================================================================
                    // 1. Unified Voice Sensitivity & Live Mic Calibration Card (Single Source)
                    // =========================================================================
                    if (matchesWakeFilter("voice sensitivity threshold slider preset low medium high permissive balanced strict live mic test waveform simulate spotter confidence")) {
                        item(key = "wake_settings_sensitivity_card") {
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
                                                    text = "Unified Wake-Word & Speech Trigger Threshold • Stored in Jetpack DataStore",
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
                                                text = "${(localGlobalSensitivity * 100f).roundToInt()}%",
                                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                                color = MaterialTheme.colorScheme.onPrimary,
                                                modifier = Modifier
                                                    .padding(horizontal = 10.dp, vertical = 4.dp)
                                                    .testTag("settings_global_sensitivity_value_text")
                                            )
                                        }
                                    }

                                    com.example.ui.components.AiVoiceSensitivityControlSection(
                                        tagPrefix = "wake",
                                        sliderTestTag = "settings_global_sensitivity_slider",
                                        presetTagPrefix = "settings_sensitivity_preset_",
                                        config = effectiveSensitivityConfig,
                                        activeAcousticSlot = acousticVaultState.activeSlot,
                                        onToggleAiAuto = { enabled ->
                                            if (onToggleAiAutoSensitivity != null) {
                                                onToggleAiAutoSensitivity(enabled)
                                            } else {
                                                coroutineScope.launch {
                                                    val updated = WakeWordDataStoreManager.setAiAutoSensitivityEnabled(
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
                                                    val updated = WakeWordDataStoreManager.applySensitivitySliderChange(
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
                                            val presetVal = preset.sensitivityValue.coerceIn(0.50f, 0.98f)
                                            localGlobalSensitivity = presetVal
                                            if (onSensitivitySliderChanged != null) {
                                                onSensitivitySliderChanged(presetVal)
                                            } else {
                                                coroutineScope.launch {
                                                    val updated = WakeWordDataStoreManager.applySensitivitySliderChange(
                                                        context = context,
                                                        sliderValue = presetVal,
                                                        isDeveloperSlotActive = isDeveloperAcousticSlot
                                                    )
                                                    val eff = updated.resolveEffectiveThreshold(isDeveloperAcousticSlot)
                                                    localGlobalSensitivity = eff
                                                    onSetWakeWordSensitivity(eff)
                                                }
                                            }
                                            onSetWakeWordSensitivityLevel(preset)
                                        },
                                        onResetBias = {
                                            if (onResetAiSensitivityBias != null) {
                                                onResetAiSensitivityBias()
                                            } else {
                                                coroutineScope.launch {
                                                    val updated = WakeWordDataStoreManager.resetAiSensitivityBias(context)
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
                                                    val updated = WakeWordDataStoreManager.runAiSensitivityCalibrationNow(context)
                                                    val eff = updated.resolveEffectiveThreshold(isDeveloperAcousticSlot)
                                                    localGlobalSensitivity = eff
                                                    onSetWakeWordSensitivity(eff)
                                                }
                                            }
                                        }
                                    )

                                    // Unified Single-Engine Conversational FSM, VAD & Hardware AEC/NS Monitor
                                    val voiceSessionState by com.example.voice.AudioStateMediator.voiceSessionState.collectAsState()
                                    val hwEffects by com.example.voice.AudioStateMediator.hardwareEffectsStatus.collectAsState()
                                    val focusHeld by com.example.voice.AudioStateMediator.hasPassiveOrActiveAudioFocus.collectAsState()
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                                        border = BorderStroke(1.dp, meterColor.copy(alpha = 0.45f)),
                                        modifier = Modifier
                                            .fillMaxWidth()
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
                                                    text = "FSM: ${voiceSessionState.name} • Confidence ${(displayConfidence * 100).toInt()}%",
                                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                                    color = meterColor,
                                                    modifier = Modifier.testTag("settings_keyword_spotter_confidence_value_text")
                                                )
                                                Text(
                                                    text = "FOCUS ${if (focusHeld) "HELD" else "IDLE"}",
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
                                                text = "VAD Endpoint: ${com.example.voice.AudioStateMediator.CONVERSATIONAL_VAD_SILENCE_MS}ms • TTS Loop Debounce: ${com.example.voice.AudioStateMediator.CONVERSATIONAL_POST_TTS_REARM_DEBOUNCE_MS}ms • AEC: ${if (hwEffects.aecActive) "ON" else if (hwEffects.aecAvailable) "READY" else "N/A"} • NS: ${if (hwEffects.nsActive) "ON" else if (hwEffects.nsAvailable) "READY" else "N/A"}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }

                                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                                    // Single-Engine Conversational Mic Control
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = "Conversational Pipeline: ${voiceSessionState.displayLabel}",
                                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                                color = if (voiceSessionState != com.example.voice.VoiceSessionState.IDLE) {
                                                    MaterialTheme.colorScheme.primary
                                                } else {
                                                    MaterialTheme.colorScheme.onSurface
                                                }
                                            )
                                            if (statusMessage.isNotBlank()) {
                                                Text(
                                                    text = statusMessage,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                        }
                                        val wakeExtendedColors = com.example.ui.theme.LocalGemiExtendedColors.current
                                        FilledTonalButton(
                                            onClick = {
                                                val willActivate = !isListening
                                                runCatching {
                                                    hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
                                                }
                                                AudioCommandSanitizer.playRadarToggleHaptic(
                                                    context = context,
                                                    isActivating = willActivate,
                                                    reason = if (willActivate) "Wake Settings Live Mic Activated" else "Wake Settings Live Mic Paused"
                                                )
                                                onToggleListening()
                                            },
                                            shape = RoundedCornerShape(999.dp),
                                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp),
                                            colors = if (isListening) {
                                                ButtonDefaults.filledTonalButtonColors(
                                                    containerColor = MaterialTheme.colorScheme.errorContainer,
                                                    contentColor = MaterialTheme.colorScheme.onErrorContainer
                                                )
                                            } else {
                                                ButtonDefaults.filledTonalButtonColors(
                                                    containerColor = MaterialTheme.colorScheme.primary,
                                                    contentColor = MaterialTheme.colorScheme.onPrimary
                                                )
                                            },
                                            border = BorderStroke(
                                                width = 1.5.dp,
                                                color = if (isListening) MaterialTheme.colorScheme.error else wakeExtendedColors.micHighlightRing
                                            ),
                                            modifier = Modifier
                                                .height(48.dp)
                                                .minimumInteractiveComponentSize()
                                                .testTag("settings_toggle_listening_button")
                                        ) {
                                            Icon(
                                                imageVector = if (isListening) Icons.Default.MicOff else Icons.Default.Mic,
                                                contentDescription = if (isListening) "Pause Listening" else "Test Trigger",
                                                modifier = Modifier.size(16.dp)
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text(
                                                text = if (isListening) "Pause Mic" else "Test Mic",
                                                style = MaterialTheme.typography.labelLarge,
                                                maxLines = 1,
                                                softWrap = false
                                            )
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
                                        onClick = { runWakeWordSimulation(effectiveSavedCustomWakeWord) },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .defaultMinSize(minHeight = 48.dp)
                                            .minimumInteractiveComponentSize()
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

                                    if (activeSimulationReport != null) {
                                        WakeWordSimulationDiagnosticResultBanner(
                                            report = activeSimulationReport
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Dedicated Wake Word Calibration Tool Gateway Card
                    if (matchesWakeFilter("wake word calibration calibrate ambient room noise interference snr confidence score threshold offset")) {
                        item(key = "wake_settings_calibration_gateway_card") {
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("wake_settings_calibration_gateway_card"),
                                shape = RoundedCornerShape(18.dp),
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.35f)
                                ),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.45f))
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
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.GraphicEq,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.secondary
                                        )
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = stringResource(R.string.wake_calibration_gateway_title),
                                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                                            )
                                            Text(
                                                text = stringResource(R.string.wake_calibration_gateway_subtitle),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                    FilledTonalButton(
                                        onClick = onOpenWakeWordCalibration,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .defaultMinSize(minHeight = 48.dp)
                                            .minimumInteractiveComponentSize()
                                            .testTag("wake_settings_open_calibration_button")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Tune,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(stringResource(R.string.wake_calibration_open_button))
                                    }
                                }
                            }
                        }
                    }

                    // Far-Field VAD Environment Preset & Custom Wake Aliases Card
                    if (matchesWakeFilter("far-field wake sensitivity vad preset relaxed balanced strict gemi jimmy jamie gemma jenny semi phonetic alias")) {
                        item(key = "wake_settings_far_field_aliases_card") {
                            WakeSensitivityAndAliasesCard(
                                tagPrefix = "settings_voice"
                            )
                        }
                    }

                    // =========================================================================
                    // 2. Primary Custom Wake Word (DataStore) & PCM Audio Template Training
                    // =========================================================================
                    if (matchesWakeFilter("custom wake word datastore phrase suggestions quiet mode category context rules $effectiveSavedCustomWakeWord")) {
                        item(key = "wake_settings_custom_wake_prefs_card") {
                            CustomWakeWordPreferencesCard(
                                savedWakeWordPhrase = effectiveSavedCustomWakeWord,
                                wakeWordSensitivity = localGlobalSensitivity,
                                onSetWakeWordSensitivity = applyGlobalSensitivityUpdate,
                                includeInlineSensitivitySection = false,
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
                                    val previousPhrase = effectiveSavedCustomWakeWord
                                    val cleaned = WakeWordRoutingEngine.resolveWakeWordOrSuggestedFallback(
                                        inputPhrase = phraseToSave,
                                        preferredSuggestion = AppSettingsManager.DEFAULT_CUSTOM_WAKE_WORD_PHRASE
                                    )
                                    val targetChatObj = chats.firstOrNull { it.id == selectedTargetChatId }
                                    val resolvedChatId = selectedTargetChatId.takeIf { it > 0L }
                                    coroutineScope.launch {
                                        WakeWordDataStoreManager.saveCustomWakeWord(
                                            context = context,
                                            phrase = cleaned,
                                            chatId = resolvedChatId,
                                            sensitivity = localGlobalSensitivity,
                                            chatTitle = targetChatObj?.title
                                        )
                                    }
                                    if (onSaveCustomWakeWordAssociation != null) {
                                        onSaveCustomWakeWordAssociation(cleaned, resolvedChatId)
                                    } else if (onSaveCustomWakeWordToPrefs != null) {
                                        onSaveCustomWakeWordToPrefs(cleaned)
                                    } else {
                                        AppSettingsManager.saveCustomWakeWordPhrase(
                                            context = context,
                                            phrase = cleaned,
                                            chatId = resolvedChatId,
                                            sensitivity = localGlobalSensitivity,
                                            chatTitle = targetChatObj?.title
                                        )
                                    }
                                    com.example.voice.WakeWordTrainerCoordinator.openTrainerIfPhraseChanged(
                                        context = context,
                                        previousPhrase = previousPhrase,
                                        candidatePhrase = cleaned,
                                        chatId = resolvedChatId,
                                        chatTitle = targetChatObj?.title,
                                        previousSensitivity = localGlobalSensitivity,
                                        entrySource = "settings_custom_wake_card"
                                    )
                                },
                                onResetDefault = {
                                    applyGlobalSensitivityUpdate(WakeWordDataStoreManager.DEFAULT_WAKE_WORD_SENSITIVITY)
                                    coroutineScope.launch {
                                        WakeWordDataStoreManager.resetCustomWakeWord(context)
                                    }
                                    if (onResetCustomWakeWordInPrefs != null) {
                                        onResetCustomWakeWordInPrefs()
                                    } else {
                                        AppSettingsManager.resetCustomWakeWordPhrase(context)
                                    }
                                }
                            )
                        }
                    }

                    if (matchesWakeFilter("predefined wake words pcm audio template train record $effectiveSavedCustomWakeWord")) {
                        item(key = "wake_settings_pcm_template_card") {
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
                                            imageVector = Icons.Default.GraphicEq,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary
                                        )
                                        Column {
                                            Text(
                                                text = "Predefined Phrases & Custom PCM Template Training",
                                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                                            )
                                            Text(
                                                text = "Select a built-in wake phrase or record/train a custom PCM audio template",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }

                                    FlowRow(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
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
                                                modifier = Modifier
                                                    .minimumInteractiveComponentSize()
                                                    .testTag("predefined_wake_word_chip_${presetPhrase.lowercase(Locale.US).replace(" ", "_")}")
                                            )
                                        }
                                    }

                                    OutlinedTextField(
                                        value = customTrainDraft,
                                        onValueChange = { customTrainDraft = it },
                                        label = { Text("Custom Wake Word Template Phrase") },
                                        singleLine = true,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("custom_wake_word_train_input")
                                    )

                                    Button(
                                        onClick = {
                                            val targetPhrase = customTrainDraft.trim().ifBlank { effectiveSavedCustomWakeWord }
                                            if (com.example.voice.WakePhraseValidationEngine.isValidSpeechPhrase(targetPhrase)) {
                                                val targetChatObj = chats.firstOrNull { it.id == selectedTargetChatId }
                                                com.example.voice.WakeWordTrainerCoordinator.openTrainer(
                                                    context = context,
                                                    phrase = targetPhrase,
                                                    chatId = selectedTargetChatId.takeIf { it > 0L },
                                                    chatTitle = targetChatObj?.title,
                                                    previousSensitivity = localGlobalSensitivity,
                                                    entrySource = "settings_template_card"
                                                )
                                            }
                                            onTrainCustomWakeWordTemplate(targetPhrase)
                                        },
                                        enabled = !isTrainingCustomWakeTemplate,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .defaultMinSize(minHeight = 48.dp)
                                            .minimumInteractiveComponentSize()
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
                    }

                    // =========================================================================
                    // 3. Multi-Wake Phrases, Actions, Per-Phrase Sensitivity & Voice Samples
                    // =========================================================================
                    if (matchesWakeFilter("add custom wake word phrase action starter prompt $newPhraseInput")) {
                        item(key = "wake_settings_add_wake_word_card") {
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
                                                text = "Add Custom Multi-Wake Phrase",
                                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                                            )
                                            Text(
                                                text = "Bind a dedicated wake phrase, action, and per-phrase sensitivity to any chat",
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
                                            modifier = Modifier
                                                .defaultMinSize(minHeight = 48.dp)
                                                .minimumInteractiveComponentSize()
                                                .testTag("settings_voice_record_new_wake_phrase_button")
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
                                                modifier = Modifier
                                                    .defaultMinSize(minHeight = 48.dp)
                                                    .minimumInteractiveComponentSize()
                                                    .testTag("settings_record_new_wake_sample_button")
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

                                    if (newWakeActionType == WakeWordActionType.START_NEW_CHAT) {
                                        OutlinedTextField(
                                            value = newChatTitleInput,
                                            onValueChange = { newChatTitleInput = it },
                                            label = { Text(stringResource(R.string.settings_wake_action_new_chat_title)) },
                                            placeholder = { Text("e.g. Story Studio") },
                                            singleLine = true,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .testTag("settings_new_wake_chat_title_input")
                                        )
                                        OutlinedTextField(
                                            value = newWakeStarterPromptInput,
                                            onValueChange = { newWakeStarterPromptInput = it },
                                            label = { Text(stringResource(R.string.settings_wake_action_starter_prompt_title)) },
                                            placeholder = { Text("e.g. Begin an interactive sci-fi story") },
                                            singleLine = true,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .testTag("settings_new_wake_starter_prompt_input")
                                        )
                                    } else if (newWakeActionType == WakeWordActionType.OPEN_SEARCH ||
                                        newWakeActionType == WakeWordActionType.TOGGLE_QUIET_MODE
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
                                            FlowRow(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                verticalArrangement = Arrangement.spacedBy(4.dp)
                                            ) {
                                                chats.take(6).forEach { chatItem ->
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
                                                .minimumInteractiveComponentSize()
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
                                            val existingPhrases = configuredWakeWords.map { it.phrase } +
                                                chats.filter { !it.isDeleted }.map { it.wakeWord }
                                            val validation = com.example.voice.WakePhraseValidationEngine.validatePhraseChange(
                                                previousPhrase = null,
                                                candidatePhrase = newPhraseInput,
                                                existingPhrases = existingPhrases
                                            )
                                            if (!validation.isAccepted) {
                                                validationMessage = validation.userMessage
                                                return@Button
                                            }
                                            val cleanedPhrase = validation.sanitizedPhrase
                                            val sens = newWakeSensitivity.coerceIn(0.50f, 0.98f)
                                            val titleArg = newChatTitleInput.trim().ifBlank { null }
                                            val promptArg = newWakeStarterPromptInput.trim().ifBlank { null }
                                            val targetId = selectedTargetChatId.takeIf { it > 0L } ?: defaultChatId
                                            var trainerChatId: Long? = targetId.takeIf { it > 0L }
                                            var trainerChatTitle: String? = chats.firstOrNull { it.id == targetId }?.title
                                            if (newWakeActionType == WakeWordActionType.OPEN_CHAT &&
                                                (createNewChatForWakeWord || chats.isEmpty())
                                            ) {
                                                val resolvedChatTitle = titleArg ?: "$cleanedPhrase Chat"
                                                trainerChatId = null
                                                trainerChatTitle = resolvedChatTitle
                                                AppSettingsManager.setWakeWordAction(context, cleanedPhrase, newWakeActionType)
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
                                                AppSettingsManager.setWakeWordAction(context, cleanedPhrase, newWakeActionType)
                                                AppSettingsManager.setWakeWordStarterPrompt(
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
                                            newWakeActionType = WakeWordActionType.OPEN_CHAT
                                            validationMessage = null
                                            if (validation.shouldLaunchTrainer) {
                                                com.example.voice.WakeWordTrainerCoordinator.openTrainer(
                                                    context = context,
                                                    phrase = cleanedPhrase,
                                                    chatId = trainerChatId,
                                                    chatTitle = trainerChatTitle,
                                                    previousSensitivity = sens,
                                                    entrySource = "settings_add_wake_word"
                                                )
                                            }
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
                    }

                    val showConfiguredSection = matchesWakeFilter("configured custom wake words samples chat wake word $configuredExtra")

                    if (showConfiguredSection) {
                        item(key = "wake_settings_configured_header") {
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

                        if (configuredWakeWords.isEmpty() && chats.isEmpty()) {
                            item(key = "wake_settings_configured_empty") {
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

                        items(
                            items = configuredWakeWords,
                            key = { item -> "wake_settings_item_${item.id}" }
                        ) { wakeItem ->
                            val linkedChat = chats.firstOrNull { it.id == wakeItem.effectiveTargetChatId }
                            val isEditing = editingWakeWordId == wakeItem.id
                            val itemSensitivity = wakeItem.sensitivity.coerceIn(0.50f, 0.98f)
                            val itemActionMeta = remember(wakeItem.metadata, wakeItem.phrase, wakeWordActionMap) {
                                val decoded = AppSettingsManager.decodeWakeWordActionMetadata(wakeItem.metadata)
                                if (decoded.actionType != WakeWordActionType.OPEN_CHAT ||
                                    !decoded.newChatTitle.isNullOrBlank() ||
                                    !decoded.starterPrompt.isNullOrBlank()
                                ) {
                                    decoded
                                } else {
                                    AppSettingsManager.getWakeWordActionMetadata(context, wakeItem.phrase)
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
                                                    if (itemActionMeta.actionType == WakeWordActionType.OPEN_CHAT ||
                                                        itemActionMeta.actionType == WakeWordActionType.SUMMARIZE_RECENT
                                                    ) {
                                                        append(" • Chat: ${linkedChat?.title ?: wakeItem.chatTitle.ifBlank { "Default Chat" }}")
                                                    } else if (itemActionMeta.actionType == WakeWordActionType.START_NEW_CHAT) {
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
                                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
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
                                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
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
                                                modifier = Modifier
                                                    .minimumInteractiveComponentSize()
                                                    .testTag("settings_wake_word_switch_${wakeItem.id}")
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
                                                    modifier = Modifier
                                                        .defaultMinSize(minHeight = 48.dp)
                                                        .minimumInteractiveComponentSize()
                                                        .testTag("settings_voice_dictate_wake_phrase_${wakeItem.id}")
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

                                            if (editingWakeActionDraft == WakeWordActionType.START_NEW_CHAT) {
                                                OutlinedTextField(
                                                    value = editingWakeNewChatTitleDraft,
                                                    onValueChange = { editingWakeNewChatTitleDraft = it },
                                                    label = { Text(stringResource(R.string.settings_wake_action_new_chat_title)) },
                                                    singleLine = true,
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .testTag("settings_edit_wake_new_chat_title_${wakeItem.id}")
                                                )
                                                OutlinedTextField(
                                                    value = editingWakeStarterPromptDraft,
                                                    onValueChange = { editingWakeStarterPromptDraft = it },
                                                    label = { Text(stringResource(R.string.settings_wake_action_starter_prompt_title)) },
                                                    singleLine = true,
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .testTag("settings_edit_wake_starter_prompt_${wakeItem.id}")
                                                )
                                            }

                                            var editValidationError by remember(wakeItem.id) {
                                                mutableStateOf<String?>(null)
                                            }
                                            if (!editValidationError.isNullOrBlank()) {
                                                Text(
                                                    text = editValidationError.orEmpty(),
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.error,
                                                    modifier = Modifier.testTag("settings_edit_wake_validation_error_${wakeItem.id}")
                                                )
                                            }

                                            Button(
                                                onClick = {
                                                    val existingPhrases = configuredWakeWords
                                                        .filter { it.id != wakeItem.id }
                                                        .map { it.phrase }
                                                    val validation = com.example.voice.WakePhraseValidationEngine.validatePhraseChange(
                                                        previousPhrase = wakeItem.phrase,
                                                        candidatePhrase = editingWakePhraseDraft,
                                                        existingPhrases = existingPhrases
                                                    )
                                                    if (!validation.isAccepted) {
                                                        editValidationError = validation.userMessage
                                                        return@Button
                                                    }
                                                    editValidationError = null
                                                    val trimmed = validation.sanitizedPhrase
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
                                                        AppSettingsManager.setWakeWordAction(context, trimmed, editingWakeActionDraft)
                                                        AppSettingsManager.setWakeWordStarterPrompt(
                                                            context = context,
                                                            phrase = trimmed,
                                                            starterPrompt = promptArg,
                                                            newChatTitle = titleArg
                                                        )
                                                    }
                                                    if (validation.shouldLaunchTrainer) {
                                                        com.example.voice.WakeWordTrainerCoordinator.openTrainer(
                                                            context = context,
                                                            phrase = trimmed,
                                                            wakeWordId = wakeItem.id,
                                                            chatId = wakeItem.effectiveTargetChatId,
                                                            chatTitle = linkedChat?.title ?: wakeItem.chatTitle.takeIf { it.isNotBlank() },
                                                            previousSensitivity = wakeItem.sensitivity,
                                                            entrySource = "settings_edit_wake_word"
                                                        )
                                                    }
                                                    editingWakeWordId = null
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
                                                text = "Per-Phrase Sensitivity • $wakePresetLabel",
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
                                                .minimumInteractiveComponentSize()
                                                .testTag("settings_wake_word_sensitivity_slider_${wakeItem.id}")
                                        )
                                    }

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
                                                    modifier = Modifier
                                                        .defaultMinSize(minHeight = 48.dp)
                                                        .minimumInteractiveComponentSize()
                                                        .testTag("settings_play_wake_sample_${wakeItem.id}")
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
                                                modifier = Modifier
                                                    .defaultMinSize(minHeight = 48.dp)
                                                    .minimumInteractiveComponentSize()
                                                    .testTag("settings_record_wake_sample_${wakeItem.id}")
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
                                                    FilterChip(
                                                        selected = isAssigned,
                                                        onClick = { onReassignWakeWordToChat(wakeItem.id, chatOption.id) },
                                                        label = {
                                                            Text(
                                                                text = chatOption.title.take(12),
                                                                style = MaterialTheme.typography.labelSmall
                                                            )
                                                        },
                                                        modifier = Modifier.minimumInteractiveComponentSize()
                                                    )
                                                }
                                            }
                                            val targetChatId = wakeItem.effectiveTargetChatId
                                            if (targetChatId != null && targetChatId > 0L) {
                                                TextButton(
                                                    onClick = { onOpenChat(targetChatId) },
                                                    modifier = Modifier
                                                        .defaultMinSize(minHeight = 48.dp)
                                                        .minimumInteractiveComponentSize()
                                                        .testTag("settings_open_wake_chat_${wakeItem.id}")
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

                        if (chats.isNotEmpty()) {
                            item(key = "wake_settings_chat_wake_words_card") {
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
                                                            modifier = Modifier
                                                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                                                .minimumInteractiveComponentSize()
                                                                .testTag("settings_edit_chat_wake_${chatSession.id}")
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
                                                                modifier = Modifier
                                                                    .defaultMinSize(minHeight = 48.dp)
                                                                    .minimumInteractiveComponentSize()
                                                                    .testTag("settings_voice_dictate_chat_wake_${chatSession.id}")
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
                                                                modifier = Modifier
                                                                    .defaultMinSize(minHeight = 48.dp)
                                                                    .minimumInteractiveComponentSize()
                                                                    .testTag("settings_save_chat_wake_${chatSession.id}")
                                                            ) {
                                                                Text("Save")
                                                            }
                                                        }
                                                    }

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
                                                            modifier = Modifier
                                                                .defaultMinSize(minHeight = 48.dp)
                                                                .minimumInteractiveComponentSize()
                                                                .testTag("settings_record_chat_wake_sample_${chatSession.id}")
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
                                                            .minimumInteractiveComponentSize()
                                                            .testTag("settings_chat_wake_sensitivity_slider_${chatSession.id}")
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // =========================================================================
                    // 4. Consolidated Wake-Word Chat Routing, Favorites & Cloud Sync Selector
                    // =========================================================================
                    if (matchesWakeFilter("default chat on wake smart routing target chat favorite contextual firestore ${defaultWakeRoutingMode.displayLabel}")) {
                        item(key = "wake_settings_routing_card") {
                            var createNewWakeTargetMode by rememberSaveable { mutableStateOf(false) }
                            var newWakeTargetChatTitle by rememberSaveable { mutableStateOf("") }
                            var newWakeTargetPhrase by rememberSaveable { mutableStateOf("Hey Gemini") }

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
                                    verticalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    Text(
                                        text = "Wake-Word Chat Routing & Target Selection",
                                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                                    )
                                    Text(
                                        text = "Configure where Gemi routes when a wake word is detected (Smart Routing, Default Target Chat, Contextual Rules & Favorites):",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )

                                    DefaultWakeChatRoutingMode.entries.forEach { mode ->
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
                                                .defaultMinSize(minHeight = 48.dp)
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

                                    if (defaultWakeRoutingMode == DefaultWakeChatRoutingMode.PINNED_FAVORITE_CHAT && chats.isNotEmpty()) {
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
                                                    .defaultMinSize(minHeight = 48.dp)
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

                                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                                    // Consolidated Fallback / Default Wake Target Chat Selection & New Chat Creation
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        FilterChip(
                                            selected = !createNewWakeTargetMode,
                                            onClick = { createNewWakeTargetMode = false },
                                            label = { Text("Default Target Chat") },
                                            modifier = Modifier
                                                .minimumInteractiveComponentSize()
                                                .testTag("settings_choose_existing_wake_chat_chip")
                                        )
                                        FilterChip(
                                            selected = createNewWakeTargetMode,
                                            onClick = { createNewWakeTargetMode = true },
                                            label = { Text("Create New Target Chat") },
                                            modifier = Modifier
                                                .minimumInteractiveComponentSize()
                                                .testTag("settings_specify_new_wake_chat_chip")
                                        )
                                    }

                                    if (!createNewWakeTargetMode) {
                                        chats.forEach { chat ->
                                            val isFav = favoriteChatIds.contains(chat.id)
                                            Surface(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .defaultMinSize(minHeight = 48.dp)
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
                                                            text = buildString {
                                                                append("Wake: \"${chat.wakeWord}\" • ${chat.totalVoiceCommands} voice turns")
                                                                if (chat.isDefaultWakeChat) append(" • Active Default")
                                                            },
                                                            style = MaterialTheme.typography.labelSmall,
                                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                                        )
                                                    }
                                                    FilterChip(
                                                        selected = isFav,
                                                        onClick = { onToggleFavoriteChat(chat.id) },
                                                        label = { Text(if (isFav) "★ Favorite" else "Star") },
                                                        modifier = Modifier
                                                            .minimumInteractiveComponentSize()
                                                            .testTag("settings_favorite_chat_chip_${chat.id}")
                                                    )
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
                                                .defaultMinSize(minHeight = 48.dp)
                                                .minimumInteractiveComponentSize()
                                                .testTag("settings_create_new_wake_target_button")
                                        ) {
                                            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text("Create Chat & Set as Wake Target")
                                        }
                                    }

                                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                                    // Contextual Auto-Selection & Favorites Prompt Toggles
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
                                            modifier = Modifier
                                                .minimumInteractiveComponentSize()
                                                .testTag("settings_contextual_routing_switch")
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
                                                text = "Shows a quick picker of your ${favoriteChatIds.size} starred favorite chat(s) when a general wake word is detected",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        Switch(
                                            checked = promptFavoritesOnWake,
                                            onCheckedChange = onTogglePromptFavoritesOnWake,
                                            modifier = Modifier
                                                .minimumInteractiveComponentSize()
                                                .testTag("settings_prompt_favorites_switch")
                                        )
                                    }
                                }
                            }
                        }

                        item(key = "wake_settings_firestore_selector_card") {
                            FirestoreWakeChatSelectorCard(
                                cloudChats = cloudBackupChats,
                                localChats = chats,
                                onSelectFirestoreWakeChat = onSelectFirestoreWakeChat,
                                onSelectLocalWakeChat = onSetDefaultWakeChat,
                                onOpenChat = onOpenChat
                            )
                        }
                    }

                    // =========================================================================
                    // 5. Hands-Free Mode & Voice Command Triggers (Dictate, Send, Heartbeat)
                    // =========================================================================
                    if (matchesWakeFilter("hands free command triggers dictate send heartbeat $dictateTrigger $sendTrigger $heartbeatTrigger")) {
                        item(key = "wake_settings_hands_free_triggers_card") {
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
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier.weight(1f)
                                        ) {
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
                                                    hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
                                                }
                                                AudioCommandSanitizer.playRadarToggleHaptic(
                                                    context = context,
                                                    isActivating = enabled,
                                                    reason = if (enabled) "Wake Settings Hands-Free Switch ON" else "Wake Settings Hands-Free Switch OFF"
                                                )
                                                onToggleHandsFree(enabled)
                                            },
                                            modifier = Modifier
                                                .minimumInteractiveComponentSize()
                                                .testTag("settings_hands_free_switch")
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
                                            .defaultMinSize(minHeight = 48.dp)
                                            .minimumInteractiveComponentSize()
                                            .testTag("settings_reset_triggers_button")
                                    ) {
                                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Reset Action Triggers to Defaults")
                                    }
                                }
                            }
                        }
                    }

                    // =========================================================================
                    // 6. v75 Custom Wake Word -> AI Persona Chats & Background Wake-to-App Launch
                    // =========================================================================
                    if (matchesWakeFilter("persona wake external app launch intent neural voice voice studio")) {
                        item(key = "wake_settings_ai_persona_external_app_card") {
                            com.example.ui.components.AiPersonaAndExternalAppWakeCard(
                                onLaunchPersonaChat = onLaunchPersonaChat
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Compose card allowing users to define, preview presets, and save/update their custom wake word
 * in Jetpack DataStore (`WakeWordDataStoreManager`) and SharedPreferences (`gemini_wake_settings`),
 * alongside live wake-listening status indicators.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CustomWakeWordPreferencesCard(
    savedWakeWordPhrase: String,
    onSaveWakeWord: (String) -> Unit,
    onResetDefault: () -> Unit,
    wakeWordSensitivity: Float = WakeWordDataStoreManager.DEFAULT_WAKE_WORD_SENSITIVITY,
    onSetWakeWordSensitivity: (Float) -> Unit = {},
    includeInlineSensitivitySection: Boolean = false,
    isActivelyListening: Boolean = false,
    audioRmsDb: Float = 0f,
    lastHeardText: String = "",
    screenOffBatterySaverEnabled: Boolean = false,
    pollingIntervalMs: Long = 60L,
    simulationDiagnosticReport: WakeWordSimulationDiagnosticReport? = null,
    onSimulateWakeWordDetection: ((String) -> WakeWordSimulationDiagnosticReport)? = null,
    availableChats: List<ChatSession> = emptyList(),
    preselectedChatId: Long? = null,
    onSelectPreselectedChat: (Long) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    var draftPhrase by rememberSaveable(savedWakeWordPhrase) { mutableStateOf(savedWakeWordPhrase) }
    var lastSelectedCommonSuggestion by rememberSaveable {
        mutableStateOf(WakeWordRoutingEngine.COMMON_WAKE_WORD_SUGGESTIONS.first())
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
        mutableStateOf<WakeWordSimulationDiagnosticReport?>(null)
    }
    val effectiveSimReport = internalSimReport ?: simulationDiagnosticReport
    val quickSuggestions = remember { WakeWordRoutingEngine.COMMON_WAKE_WORD_SUGGESTIONS }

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
                    val badgeColors = com.example.ui.theme.LocalGemiExtendedColors.current
                    Text(
                        text = "Active: \"$savedWakeWordPhrase\"",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = if (badgeColors.isDark) badgeColors.wakeWordHighlight else badgeColors.headerAndCompactPill,
                        modifier = Modifier
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                            .testTag("settings_saved_custom_wake_word_badge")
                    )
                }
            }

            WakeWordScreenPulseAnimation(
                isActivelyListening = isActivelyListening,
                activeWakePhrase = savedWakeWordPhrase,
                audioRmsDb = if (effectiveSimReport != null && audioRmsDb <= 0f) effectiveSimReport.computedRmsDb else audioRmsDb,
                pollingIntervalMs = pollingIntervalMs,
                testTag = "settings_wake_word_screen_pulse_animation",
                modifier = Modifier.fillMaxWidth()
            )

            WakeWordGlowingStatusWidget(
                isActivelyListening = isActivelyListening,
                activeWakePhrase = savedWakeWordPhrase,
                screenOffBatterySaverEnabled = screenOffBatterySaverEnabled,
                pollingIntervalMs = pollingIntervalMs,
                hideWhenInactive = false,
                testTag = "settings_wake_word_glowing_status_widget",
                modifier = Modifier.fillMaxWidth()
            )

            MicrophoneWakeWordListeningIndicator(
                isMicrophoneActiveAndListening = isActivelyListening,
                activeWakePhrase = savedWakeWordPhrase,
                audioRmsDb = if (effectiveSimReport != null && audioRmsDb <= 0f) effectiveSimReport.computedRmsDb else audioRmsDb,
                lastHeardText = lastHeardText.ifBlank { effectiveSimReport?.simulatedTranscript.orEmpty() },
                hideWhenInactive = false,
                testTag = "settings_microphone_wake_word_listening_indicator",
                modifier = Modifier.fillMaxWidth()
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
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("settings_clear_custom_wake_word_prefs_input")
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

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "Common Wake Word Suggestions (tap to apply, or leave input blank to auto-use):",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FlowRow(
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
                                LocalKeywordSpotterEngine.syncConfiguration(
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
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("settings_custom_wake_word_chip_$slug")
                        )
                    }
                }
            }

            val chatPriorityMap by AppSettingsManager.chatPriorityMap.collectAsState()
            val activeLocProfile by AppSettingsManager.activeLocationProfile.collectAsState()
            var hasCoarseLocation by remember {
                mutableStateOf(
                    ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.ACCESS_COARSE_LOCATION
                    ) == PackageManager.PERMISSION_GRANTED
                )
            }
            val coarseLocationLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.RequestPermission()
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
                    ?: ChatPriorityLevel.NORMAL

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
                        var showFullHistoryPicker by rememberSaveable { mutableStateOf(false) }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Pre-Selected Chat on Wake-Word Detection: ${activePreselectedChat.title}",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(
                                onClick = { showFullHistoryPicker = true },
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("settings_browse_all_wake_chats_button")
                            ) {
                                Text(
                                    text = stringResource(R.string.wake_assoc_browse_all_chats, availableChats.size),
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold)
                                )
                            }
                        }
                        FlowRow(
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
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag("settings_preselected_chat_chip_${chatItem.id}")
                                )
                            }
                        }
                        if (showFullHistoryPicker) {
                            com.example.ui.components.ConversationHistoryPickerDialog(
                                chats = availableChats,
                                selectedChatId = activePreselectedChat.id,
                                onSelectChat = { chosen ->
                                    onSelectPreselectedChat(chosen.id)
                                    showFullHistoryPicker = false
                                },
                                onDismiss = { showFullHistoryPicker = false }
                            )
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

                        Text(
                            text = "Priority Level for \"${activePreselectedChat.title}\": ${currentChatPriority.displayLabel}",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        FlowRow(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("settings_chat_priority_level_row"),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            ChatPriorityLevel.entries.forEach { prio ->
                                FilterChip(
                                    selected = currentChatPriority == prio,
                                    onClick = {
                                        AppSettingsManager.setChatPriorityLevel(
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
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag("settings_chat_priority_chip_${prio.name.lowercase(Locale.US)}")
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
                                        coarseLocationLauncher.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
                                    },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .minimumInteractiveComponentSize()
                                        .testTag("settings_grant_coarse_location_button")
                                ) {
                                    Text("Enable Coarse GPS", style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                        FlowRow(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("settings_location_profile_row"),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            ContextLocationProfile.entries.forEach { locProfile ->
                                FilterChip(
                                    selected = activeLocProfile == locProfile,
                                    onClick = {
                                        AppSettingsManager.setActiveLocationProfile(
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
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag("settings_location_profile_chip_${locProfile.name.lowercase(Locale.US)}")
                                )
                            }
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

                        val quietModeEnabled by AppSettingsManager.quietModeEnabled.collectAsState()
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
                                    AppSettingsManager.setQuietModeEnabled(context, enabled)
                                    WakeWordVoiceService.setQuietMode(enabled, context)
                                },
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("settings_quiet_mode_switch")
                            )
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

                        val wakeWordActionMap by AppSettingsManager.wakeWordActionMap.collectAsState()
                        val effectivePhraseKey = draftPhrase.trim().ifBlank { savedWakeWordPhrase }.lowercase(Locale.US)
                        val selectedWakeAction = wakeWordActionMap[effectivePhraseKey] ?: WakeWordActionType.OPEN_CHAT
                        Text(
                            text = "Action When \"${draftPhrase.ifBlank { savedWakeWordPhrase }}\" Is Spoken:",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        FlowRow(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("settings_wake_word_action_row"),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            WakeWordActionType.entries.forEach { actionType ->
                                FilterChip(
                                    selected = selectedWakeAction == actionType,
                                    onClick = {
                                        AppSettingsManager.setWakeWordAction(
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
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag("settings_wake_action_chip_${actionType.name.lowercase(Locale.US)}")
                                )
                            }
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

                        val categoryWakeMap by AppSettingsManager.categoryWakeWordMap.collectAsState()
                        Text(
                            text = "Category Wake Words (Opens Highest-Priority Chat in Category):",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        FlowRow(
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
                                        AppSettingsManager.setCategoryWakeWord(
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
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag("settings_category_wake_chip_${categoryName.lowercase(Locale.US)}")
                                )
                            }
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

                        val contextRules by AppSettingsManager.contextTriggerRules.collectAsState()
                        Text(
                            text = "Context-to-Chat Trigger Rules (Tap to bind active target chat):",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        FlowRow(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("settings_context_trigger_rules_row"),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            ContextTriggerType.entries.forEach { triggerType ->
                                val existingRule = contextRules[triggerType]
                                val boundChatTitle = existingRule?.let { rule ->
                                    availableChats.firstOrNull { it.id == rule.targetChatId }?.title
                                }
                                FilterChip(
                                    selected = existingRule != null,
                                    onClick = {
                                        val targetId = activePreselectedChat.id
                                        if (existingRule != null && existingRule.targetChatId == targetId) {
                                            AppSettingsManager.removeContextTriggerRule(
                                                context = context,
                                                contextType = triggerType
                                            )
                                        } else if (targetId > 0L) {
                                            AppSettingsManager.setContextTriggerRule(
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
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag("settings_context_rule_chip_${triggerType.name.lowercase(Locale.US)}")
                                )
                            }
                        }
                    }
                }
            }

            if (includeInlineSensitivitySection) {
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
                                    WakeWordDataStoreManager.saveVoiceSensitivity(
                                        context = context,
                                        sensitivity = coerced
                                    )
                                }
                                LocalKeywordSpotterEngine.syncConfiguration(
                                    customWakePhrase = draftPhrase.ifBlank { savedWakeWordPhrase },
                                    sensitivityThreshold = coerced
                                )
                                onSetWakeWordSensitivity(coerced)
                            },
                            valueRange = 0.50f..0.98f,
                            modifier = Modifier
                                .fillMaxWidth()
                                .minimumInteractiveComponentSize()
                                .semantics { contentDescription = "Voice Sensitivity" }
                                .testTag("settings_datastore_wake_word_sensitivity_slider")
                        )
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
                            WakeWordRoutingEngine.resolveWakeWordOrSuggestedFallback(
                                inputPhrase = trimmed,
                                preferredSuggestion = lastSelectedCommonSuggestion
                            )
                        } else {
                            trimmed
                        }
                        if (!com.example.voice.WakePhraseValidationEngine.isValidSpeechPhrase(resolvedToSave)) {
                            validationError = "Please enter a spoken wake word with at least 2 letters or numbers."
                        } else {
                            val normalizedToSave = com.example.voice.WakePhraseValidationEngine.cleanDisplayPhrase(resolvedToSave)
                            validationError = null
                            draftPhrase = normalizedToSave
                            onSaveWakeWord(normalizedToSave)
                            confirmationMessage = if (trimmed.isBlank()) {
                                "No custom phrase entered — applied suggested wake word \"$resolvedToSave\""
                            } else {
                                "Saved \"$resolvedToSave\" to Jetpack DataStore & SharedPreferences"
                            }
                            try {
                                Toast.makeText(
                                    context,
                                    "Saved custom wake word: \"$resolvedToSave\"",
                                    Toast.LENGTH_SHORT
                                ).show()
                            } catch (_: Exception) {}
                        }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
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
                        draftPhrase = AppSettingsManager.DEFAULT_CUSTOM_WAKE_WORD_PHRASE
                        onResetDefault()
                        confirmationMessage =
                            "Reset to default \"${AppSettingsManager.DEFAULT_CUSTOM_WAKE_WORD_PHRASE}\" in DataStore & SharedPreferences"
                    },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("settings_reset_custom_wake_word_prefs_button")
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
                            ?: WakeWordVoiceService.simulateWakeWordDetectionFlow(
                                context = context,
                                wakePhraseOverride = targetPhrase,
                                dispatchToDetectionCallbacks = false
                            )
                        internalSimReport = report
                        try {
                            Toast.makeText(
                                context,
                                "Simulated wake word \"${report.matchedPhrase}\" — Diagnostic Passed!",
                                Toast.LENGTH_SHORT
                            ).show()
                        } catch (_: Exception) {}
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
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
 * Displays structured diagnostic verification results from [WakeWordSimulationDiagnosticReport]
 * after simulating the wake word detection flow.
 */
@Composable
fun WakeWordSimulationDiagnosticResultBanner(
    report: WakeWordSimulationDiagnosticReport,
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
