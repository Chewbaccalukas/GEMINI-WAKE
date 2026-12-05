package com.example.ui.screens

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.R
import com.example.ui.components.DownloadableNeuralVoicePackCard
import com.example.ui.components.NeuralVoiceFilterMode
import com.example.ui.components.SystemNeuralVoiceItemCard
import com.example.util.AppSettingsManager
import com.example.voice.CloudNeuralVoicePackDescriptor
import com.example.voice.NeuralVoicePackManager
import com.example.voice.TextToSpeechManager
import com.example.voice.TtsEngineCatalogState
import com.example.voice.TtsVoiceOptionUi
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.voice.VoicePackCloudSyncManager
import com.example.voice.VoicePackDownloadState
import com.example.voice.VoicePackInstallPhase
import com.example.voice.VoicePackSyncUiState
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/**
 * Dedicated Material 3 Settings screen (`Screen.NeuralVoicesSettings`, route `"settings/neural_voices"`)
 * listing available neural voices from the Android [TextToSpeechManager], tuning speech rate & pitch,
 * previewing live utterances, and allowing the user to download additional neural voice packs locally
 * or via the Android system TTS engine installer (`ACTION_INSTALL_TTS_DATA`).
 *
 * Adaptive across handhelds (`Samsung Galaxy Note 20 5G`, `412×915dp` single-column stream) and
 * wide tablets (`Lenovo IdeaTab Gen 2`, `1280×800dp` canonical 2-pane studio + catalog layout).
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun NeuralVoicesSettingsScreen(
    onBack: () -> Unit,
    isTtsSpeaking: Boolean = false,
    onInstallSystemVoiceDataOverride: ((String) -> Unit)? = null,
    onPreviewPhraseOverride: ((String) -> Unit)? = null
) {
    BackHandler { onBack() }

    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val coroutineScope = rememberCoroutineScope()

    LaunchedEffect(context) {
        AppSettingsManager.ensureInitialized(context)
        TextToSpeechManager.refreshActiveCatalog()
        NeuralVoicePackManager.syncPersistedPacks(context)
        com.example.voice.UnifiedNeuralVoiceConversionEngine.init(context)
    }

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                TextToSpeechManager.refreshActiveCatalog()
                NeuralVoicePackManager.syncPersistedPacks(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val catalogState by TextToSpeechManager.sharedCatalogState.collectAsState()
    val persistedEngine by AppSettingsManager.selectedTtsEngine.collectAsState()
    val persistedVoiceName by AppSettingsManager.selectedTtsVoiceName.collectAsState()
    val speechRate by AppSettingsManager.ttsSpeechRate.collectAsState()
    val speechPitch by AppSettingsManager.ttsSpeechPitch.collectAsState()
    val packStates by NeuralVoicePackManager.packStates.collectAsState()
    val voicePackSyncState by VoicePackCloudSyncManager.syncUiState.collectAsStateWithLifecycle()

    var searchQuery by rememberSaveable { mutableStateOf("") }
    var selectedFilter by rememberSaveable { mutableStateOf(NeuralVoiceFilterMode.ALL) }
    var samplePhrase by rememberSaveable {
        mutableStateOf("Hello from Gemi! Neural voice synthesis is calibrated and ready.")
    }
    var statusBannerText by rememberSaveable { mutableStateOf<String?>(null) }

    val activeEnginePkg = catalogState.activeEnginePackage.ifBlank { persistedEngine }
    val effectiveSelectedVoice = catalogState.selectedVoiceName.ifBlank { persistedVoiceName }

    val filteredVoices by remember(catalogState.voices, searchQuery, selectedFilter) {
        derivedStateOf {
            val cleanQuery = searchQuery.trim().lowercase(Locale.US)
            catalogState.voices.filter { voice ->
                val modeMatch = when (selectedFilter) {
                    NeuralVoiceFilterMode.ALL -> true
                    NeuralVoiceFilterMode.INSTALLED -> voice.isInstalled
                    NeuralVoiceFilterMode.DOWNLOADABLE -> !voice.isInstalled
                    NeuralVoiceFilterMode.NEURAL_HQ -> voice.isNeuralOrHighQuality
                    NeuralVoiceFilterMode.LOCAL_OFFLINE -> !voice.isNetworkRequired
                    NeuralVoiceFilterMode.CLOUD_STREAM -> voice.isNetworkRequired
                }
                if (!modeMatch) return@filter false
                if (cleanQuery.isEmpty()) return@filter true
                val haystack = "${voice.displayLabel} ${voice.name} ${voice.localeTag}".lowercase(Locale.US)
                cleanQuery.split(Regex("\\s+")).all { haystack.contains(it) }
            }
        }
    }

    val filteredPacks by remember(packStates, catalogState.voices, searchQuery, selectedFilter) {
        derivedStateOf {
            val cleanQuery = searchQuery.trim().lowercase(Locale.US)
            TextToSpeechManager.RECOMMENDED_CLOUD_NEURAL_VOICE_PACKS.filter { pack ->
                val state = packStates[pack.voiceId]
                val isDownloaded = state?.phase == VoicePackInstallPhase.DOWNLOADED ||
                    catalogState.voices.any { it.isInstalled && it.name.equals(pack.voiceId, ignoreCase = true) }
                val isLocalPack = pack.voiceId.contains("local", ignoreCase = true) || pack.supportsOfflineSynthesis
                val modeMatch = when (selectedFilter) {
                    NeuralVoiceFilterMode.ALL -> true
                    NeuralVoiceFilterMode.INSTALLED -> isDownloaded
                    NeuralVoiceFilterMode.DOWNLOADABLE -> !isDownloaded
                    NeuralVoiceFilterMode.NEURAL_HQ -> true
                    NeuralVoiceFilterMode.LOCAL_OFFLINE -> isLocalPack
                    NeuralVoiceFilterMode.CLOUD_STREAM -> pack.voiceId.contains("network", ignoreCase = true)
                }
                if (!modeMatch) return@filter false
                if (cleanQuery.isEmpty()) return@filter true
                val haystack = "${pack.title} ${pack.voiceId} ${pack.localeLabel} ${pack.architectureLabel} ${pack.genderOrPersona}".lowercase(Locale.US)
                cleanQuery.split(Regex("\\s+")).all { haystack.contains(it) }
            }
        }
    }

    val triggerPreview: (String) -> Unit = { phrase ->
        val clean = phrase.ifBlank { TextToSpeechManager.DEFAULT_VOICE_CHECK_PHRASE }
        if (onPreviewPhraseOverride != null) {
            onPreviewPhraseOverride(clean)
        } else {
            val spoken = TextToSpeechManager.speakTestPreviewOnActiveInstance(clean)
            if (!spoken) {
                statusBannerText = "Preview queued: \"$clean\""
            }
        }
    }

    val triggerSystemVoiceInstaller: (String) -> Unit = { preferredPkg ->
        val pkg = preferredPkg.ifBlank { TextToSpeechManager.GOOGLE_TTS_PACKAGE }
        if (onInstallSystemVoiceDataOverride != null) {
            TextToSpeechManager.selectEngineOnActiveInstance(context, pkg)
            onInstallSystemVoiceDataOverride(pkg)
        } else {
            NeuralVoicePackManager.launchSystemTtsVoicePackInstaller(context, pkg)
        }
        statusBannerText = "Opened Android TTS Voice Data Installer (${TextToSpeechManager.formatEngineLabel(pkg)})."
    }

    val onSelectSystemVoice: (TtsVoiceOptionUi) -> Unit = { voice ->
        if (!voice.isInstalled) {
            triggerSystemVoiceInstaller(activeEnginePkg)
        } else {
            val applied = TextToSpeechManager.selectVoiceOnActiveInstance(context, voice.name)
            if (applied) {
                statusBannerText = "Selected neural voice: ${voice.displayLabel}"
            } else {
                statusBannerText = "Voice pack not yet ready on engine — launching TTS Data Installer."
                triggerSystemVoiceInstaller(activeEnginePkg)
            }
        }
    }

    val onDownloadPack: (CloudNeuralVoicePackDescriptor) -> Unit = { pack ->
        coroutineScope.launch {
            val result = NeuralVoicePackManager.downloadAdditionalVoicePack(context, pack)
            if (result.phase == VoicePackInstallPhase.DOWNLOADED) {
                NeuralVoicePackManager.activateVoicePack(context, pack)
                statusBannerText = "Downloaded & activated ${pack.title}."
            } else {
                statusBannerText = result.errorMessage ?: "Could not stage voice pack."
            }
        }
    }

    val onActivatePack: (CloudNeuralVoicePackDescriptor) -> Unit = { pack ->
        val ok = NeuralVoicePackManager.activateVoicePack(context, pack)
        if (ok) {
            statusBannerText = "Active voice pack set to ${pack.title}."
            triggerPreview(pack.samplePhrase)
        } else {
            triggerSystemVoiceInstaller(activeEnginePkg)
        }
    }

    val onRemovePack: (CloudNeuralVoicePackDescriptor) -> Unit = { pack ->
        coroutineScope.launch {
            NeuralVoicePackManager.removeDownloadedVoicePack(context, pack.voiceId)
            statusBannerText = "Removed cached voice pack: ${pack.title}"
        }
    }

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .testTag("neural_voices_settings_screen"),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                expandedHeight = com.example.ui.components.rememberAdaptiveTopBarExpandedHeight(),
                navigationIcon = {
                    com.example.ui.components.GemiSecondaryBackButton(
                        onBack = onBack,
                        testTag = "neural_voices_back_button",
                        contentDescription = stringResource(R.string.neural_voices_back_desc),
                        hapticLabel = "Neural Voices Back"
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
                                text = stringResource(R.string.neural_voices_screen_title),
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = stringResource(R.string.neural_voices_screen_subtitle),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                },
                actions = {
                    val statusColor = if (catalogState.isVoiceDataMissing) {
                        MaterialTheme.colorScheme.error
                    } else {
                        Color(0xFF10B981)
                    }
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = statusColor.copy(alpha = 0.16f),
                        modifier = Modifier.testTag("neural_voices_status_badge")
                    ) {
                        Text(
                            text = catalogState.statusBadgeLabel,
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = statusColor,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                    IconButton(
                        onClick = {
                            TextToSpeechManager.refreshActiveCatalog()
                            NeuralVoicePackManager.syncPersistedPacks(context)
                            Toast.makeText(context, "Refreshed neural TTS voice catalog", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("neural_voices_refresh_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = stringResource(R.string.neural_voices_refresh_desc),
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                )
            )
        }
    ) { innerPadding ->
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            val isExpandedTablet = maxWidth >= 840.dp

            if (isExpandedTablet) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .navigationBarsPadding()
                        .padding(horizontal = 20.dp, vertical = 12.dp)
                        .testTag("neural_voices_two_pane_layout"),
                    horizontalArrangement = Arrangement.spacedBy(20.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .weight(0.42f)
                            .fillMaxHeight()
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        EngineAndProsodyStudioCard(
                            catalogState = catalogState,
                            activeEnginePkg = activeEnginePkg,
                            speechRate = speechRate,
                            speechPitch = speechPitch,
                            samplePhrase = samplePhrase,
                            isTtsSpeaking = isTtsSpeaking,
                            statusBannerText = statusBannerText,
                            onSelectEngine = { pkg ->
                                TextToSpeechManager.selectEngineOnActiveInstance(context, pkg)
                            },
                            onSpeechRateChange = { rate ->
                                TextToSpeechManager.setSpeechRateOnActiveInstance(context, rate)
                            },
                            onSpeechPitchChange = { pitch ->
                                TextToSpeechManager.setSpeechPitchOnActiveInstance(context, pitch)
                            },
                            onResetProsody = {
                                TextToSpeechManager.setSpeechRateOnActiveInstance(context, 1.00f)
                                TextToSpeechManager.setSpeechPitchOnActiveInstance(context, 1.00f)
                            },
                            onSamplePhraseChange = { samplePhrase = it },
                            onPreviewSample = { triggerPreview(samplePhrase) },
                            onStopPreview = { TextToSpeechManager.stopPreviewOnActiveInstance() },
                            onLaunchSystemInstaller = { triggerSystemVoiceInstaller(activeEnginePkg) }
                        )

                        CloudVoicePackSyncBanner(
                            syncState = voicePackSyncState,
                            onPullMissingPacks = {
                                coroutineScope.launch {
                                    val count = VoicePackCloudSyncManager.pullMissingSyncedPacks(context)
                                    statusBannerText = if (count > 0) {
                                        "Downloaded $count synced voice pack${if (count == 1) "" else "s"}."
                                    } else {
                                        "All synced voice packs are already on this device."
                                    }
                                }
                            }
                        )

                        com.example.voice.ScalableNeuralVoiceConversionCard(
                            samplePhrase = samplePhrase,
                            onAuditionConversion = {
                                coroutineScope.launch {
                                    val outcome = com.example.voice.UnifiedNeuralVoiceConversionEngine.synthesizeWithProfile(
                                        context = context,
                                        text = samplePhrase
                                    )
                                    statusBannerText = "Auditioned via ${outcome.diagnosticDetail}"
                                }
                            }
                        )

                        VoiceSearchAndFilterCard(
                            searchQuery = searchQuery,
                            onSearchQueryChange = { searchQuery = it },
                            selectedFilter = selectedFilter,
                            onSelectFilter = { selectedFilter = it }
                        )
                    }

                    LazyColumn(
                        modifier = Modifier
                            .weight(0.58f)
                            .fillMaxHeight()
                            .testTag("neural_voices_lazy_column"),
                        contentPadding = PaddingValues(bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        neuralVoicesCatalogItems(
                            filteredVoices = filteredVoices,
                            effectiveSelectedVoice = effectiveSelectedVoice,
                            filteredPacks = filteredPacks,
                            packStates = packStates,
                            allSystemVoices = catalogState.voices,
                            syncAvailablePackIds = voicePackSyncState.syncAvailablePackIds,
                            onSelectSystemVoice = onSelectSystemVoice,
                            onPreviewVoice = { voice -> triggerPreview(samplePhrase.ifBlank { voice.displayLabel }) },
                            onInstallMissingData = { triggerSystemVoiceInstaller(activeEnginePkg) },
                            onDownloadPack = onDownloadPack,
                            onActivatePack = onActivatePack,
                            onPreviewPack = { pack -> triggerPreview(pack.samplePhrase) },
                            onLaunchSystemInstaller = { triggerSystemVoiceInstaller(activeEnginePkg) },
                            onRemovePack = onRemovePack
                        )
                    }
                }
            } else {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.TopCenter
                ) {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .widthIn(max = 760.dp)
                            .navigationBarsPadding()
                            .testTag("neural_voices_lazy_column"),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        item(key = "neural_voices_studio_card") {
                            EngineAndProsodyStudioCard(
                                catalogState = catalogState,
                                activeEnginePkg = activeEnginePkg,
                                speechRate = speechRate,
                                speechPitch = speechPitch,
                                samplePhrase = samplePhrase,
                                isTtsSpeaking = isTtsSpeaking,
                                statusBannerText = statusBannerText,
                                onSelectEngine = { pkg ->
                                    TextToSpeechManager.selectEngineOnActiveInstance(context, pkg)
                                },
                                onSpeechRateChange = { rate ->
                                    TextToSpeechManager.setSpeechRateOnActiveInstance(context, rate)
                                },
                                onSpeechPitchChange = { pitch ->
                                    TextToSpeechManager.setSpeechPitchOnActiveInstance(context, pitch)
                                },
                                onResetProsody = {
                                    TextToSpeechManager.setSpeechRateOnActiveInstance(context, 1.00f)
                                    TextToSpeechManager.setSpeechPitchOnActiveInstance(context, 1.00f)
                                },
                                onSamplePhraseChange = { samplePhrase = it },
                                onPreviewSample = { triggerPreview(samplePhrase) },
                                onStopPreview = { TextToSpeechManager.stopPreviewOnActiveInstance() },
                                onLaunchSystemInstaller = { triggerSystemVoiceInstaller(activeEnginePkg) }
                            )
                        }

                        item(key = "neural_voices_cloud_sync_banner") {
                            CloudVoicePackSyncBanner(
                                syncState = voicePackSyncState,
                                onPullMissingPacks = {
                                    coroutineScope.launch {
                                        val count = VoicePackCloudSyncManager.pullMissingSyncedPacks(context)
                                        statusBannerText = if (count > 0) {
                                            "Downloaded $count synced voice pack${if (count == 1) "" else "s"}."
                                        } else {
                                            "All synced voice packs are already on this device."
                                        }
                                    }
                                }
                            )
                        }

                        item(key = "neural_voices_conversion_studio_card") {
                            com.example.voice.ScalableNeuralVoiceConversionCard(
                                samplePhrase = samplePhrase,
                                onAuditionConversion = {
                                    coroutineScope.launch {
                                        val outcome = com.example.voice.UnifiedNeuralVoiceConversionEngine.synthesizeWithProfile(
                                            context = context,
                                            text = samplePhrase
                                        )
                                        statusBannerText = "Auditioned via ${outcome.diagnosticDetail}"
                                    }
                                }
                            )
                        }

                        item(key = "neural_voices_search_filter_card") {
                            VoiceSearchAndFilterCard(
                                searchQuery = searchQuery,
                                onSearchQueryChange = { searchQuery = it },
                                selectedFilter = selectedFilter,
                                onSelectFilter = { selectedFilter = it }
                            )
                        }

                        neuralVoicesCatalogItems(
                            filteredVoices = filteredVoices,
                            effectiveSelectedVoice = effectiveSelectedVoice,
                            filteredPacks = filteredPacks,
                            packStates = packStates,
                            allSystemVoices = catalogState.voices,
                            syncAvailablePackIds = voicePackSyncState.syncAvailablePackIds,
                            onSelectSystemVoice = onSelectSystemVoice,
                            onPreviewVoice = { voice -> triggerPreview(samplePhrase.ifBlank { voice.displayLabel }) },
                            onInstallMissingData = { triggerSystemVoiceInstaller(activeEnginePkg) },
                            onDownloadPack = onDownloadPack,
                            onActivatePack = onActivatePack,
                            onPreviewPack = { pack -> triggerPreview(pack.samplePhrase) },
                            onLaunchSystemInstaller = { triggerSystemVoiceInstaller(activeEnginePkg) },
                            onRemovePack = onRemovePack
                        )
                    }
                }
            }
        }
    }
}

private fun LazyListScope.neuralVoicesCatalogItems(
    filteredVoices: List<TtsVoiceOptionUi>,
    effectiveSelectedVoice: String,
    filteredPacks: List<CloudNeuralVoicePackDescriptor>,
    packStates: Map<String, VoicePackDownloadState>,
    allSystemVoices: List<TtsVoiceOptionUi>,
    syncAvailablePackIds: Set<String>,
    onSelectSystemVoice: (TtsVoiceOptionUi) -> Unit,
    onPreviewVoice: (TtsVoiceOptionUi) -> Unit,
    onInstallMissingData: (TtsVoiceOptionUi) -> Unit,
    onDownloadPack: (CloudNeuralVoicePackDescriptor) -> Unit,
    onActivatePack: (CloudNeuralVoicePackDescriptor) -> Unit,
    onPreviewPack: (CloudNeuralVoicePackDescriptor) -> Unit,
    onLaunchSystemInstaller: (CloudNeuralVoicePackDescriptor) -> Unit,
    onRemovePack: (CloudNeuralVoicePackDescriptor) -> Unit
) {
    item(key = "engine_voices_section_header") {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = stringResource(R.string.neural_voices_available_header, filteredVoices.size),
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onBackground
            )
            Text(
                text = stringResource(R.string.neural_voices_available_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    if (filteredVoices.isEmpty()) {
        item(key = "engine_voices_empty_card") {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("neural_voices_empty_engine_card"),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                ),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = stringResource(R.string.neural_voices_empty_engine_title),
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                    )
                    Text(
                        text = stringResource(R.string.neural_voices_empty_engine_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    } else {
        items(
            items = filteredVoices,
            key = { voice -> "sys_voice_${voice.name}" }
        ) { voice ->
            SystemNeuralVoiceItemCard(
                voice = voice,
                isSelected = effectiveSelectedVoice == voice.name,
                onSelectVoice = onSelectSystemVoice,
                onPreviewVoice = onPreviewVoice,
                onInstallMissingData = onInstallMissingData
            )
        }
    }

    item(key = "voice_packs_section_header") {
        Spacer(modifier = Modifier.height(4.dp))
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = stringResource(R.string.neural_voices_packs_header, filteredPacks.size),
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onBackground
            )
            Text(
                text = stringResource(R.string.neural_voices_packs_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    items(
        items = filteredPacks,
        key = { pack -> "dl_pack_${pack.voiceId}" }
    ) { pack ->
        val dlState = packStates[pack.voiceId] ?: VoicePackDownloadState(voiceId = pack.voiceId)
        val systemInstalled = allSystemVoices.any {
            it.isInstalled && it.name.equals(pack.voiceId, ignoreCase = true)
        }
        val isActive = effectiveSelectedVoice.equals(pack.voiceId, ignoreCase = true)
        val isSyncAvailable = syncAvailablePackIds.any { it.equals(pack.voiceId, ignoreCase = true) }
        DownloadableNeuralVoicePackCard(
            pack = pack,
            downloadState = dlState,
            isSystemInstalled = systemInstalled,
            isActiveSelected = isActive,
            isSyncAvailable = isSyncAvailable,
            onDownloadPack = onDownloadPack,
            onActivatePack = onActivatePack,
            onPreviewPack = onPreviewPack,
            onLaunchSystemInstaller = onLaunchSystemInstaller,
            onRemovePack = onRemovePack
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EngineAndProsodyStudioCard(
    catalogState: TtsEngineCatalogState,
    activeEnginePkg: String,
    speechRate: Float,
    speechPitch: Float,
    samplePhrase: String,
    isTtsSpeaking: Boolean,
    statusBannerText: String?,
    onSelectEngine: (String) -> Unit,
    onSpeechRateChange: (Float) -> Unit,
    onSpeechPitchChange: (Float) -> Unit,
    onResetProsody: () -> Unit,
    onSamplePhraseChange: (String) -> Unit,
    onPreviewSample: () -> Unit,
    onStopPreview: () -> Unit,
    onLaunchSystemInstaller: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("neural_voices_engine_studio_card"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.38f))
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
                        text = stringResource(R.string.neural_voices_engine_section_title),
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                    )
                    Text(
                        text = stringResource(R.string.neural_voices_engine_section_subtitle),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                catalogState.availableEngines.forEach { engineOpt ->
                    val selected = engineOpt.packageName.equals(activeEnginePkg, ignoreCase = true)
                    FilterChip(
                        selected = selected,
                        onClick = { onSelectEngine(engineOpt.packageName) },
                        label = {
                            Text(
                                text = engineOpt.label,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("neural_voices_engine_chip_${engineOpt.packageName}")
                    )
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

            // Speech Rate & Pitch Sliders
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(
                        R.string.neural_voices_speech_rate_label,
                        String.format(Locale.US, "%.2f", speechRate)
                    ),
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold)
                )
                TextButton(
                    onClick = onResetProsody,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("neural_voices_reset_prosody_button")
                ) {
                    Text(stringResource(R.string.neural_voices_reset_prosody_button))
                }
            }

            Slider(
                value = speechRate,
                onValueChange = { raw ->
                    val snapped = (raw * 20f).roundToInt() / 20f
                    onSpeechRateChange(snapped)
                },
                valueRange = AppSettingsManager.MIN_TTS_SPEECH_RATE..AppSettingsManager.MAX_TTS_SPEECH_RATE,
                modifier = Modifier
                    .fillMaxWidth()
                    .minimumInteractiveComponentSize()
                    .testTag("neural_voices_speech_rate_slider")
            )

            val pitchDescriptor = when {
                speechPitch <= 0.88f -> "Deep"
                speechPitch >= 1.15f -> "Bright"
                else -> "Natural"
            }
            Text(
                text = "${
                    stringResource(
                        R.string.neural_voices_speech_pitch_label,
                        String.format(Locale.US, "%.2f", speechPitch)
                    )
                } ($pitchDescriptor)",
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold)
            )

            Slider(
                value = speechPitch,
                onValueChange = { raw ->
                    val snapped = (raw * 20f).roundToInt() / 20f
                    onSpeechPitchChange(snapped)
                },
                valueRange = AppSettingsManager.MIN_TTS_SPEECH_PITCH..AppSettingsManager.MAX_TTS_SPEECH_PITCH,
                modifier = Modifier
                    .fillMaxWidth()
                    .minimumInteractiveComponentSize()
                    .testTag("neural_voices_speech_pitch_slider")
            )

            OutlinedTextField(
                value = samplePhrase,
                onValueChange = onSamplePhraseChange,
                label = { Text(stringResource(R.string.neural_voices_sample_phrase_label)) },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("neural_voices_sample_phrase_input")
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = {
                        if (isTtsSpeaking) onStopPreview() else onPreviewSample()
                    },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .weight(1f)
                        .minimumInteractiveComponentSize()
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("neural_voices_preview_active_button")
                ) {
                    Icon(
                        imageVector = if (isTtsSpeaking) Icons.Default.Stop else Icons.AutoMirrored.Filled.VolumeUp,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (isTtsSpeaking) {
                            stringResource(R.string.neural_voices_stop_preview_button)
                        } else {
                            stringResource(R.string.neural_voices_preview_active_button)
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                OutlinedButton(
                    onClick = onLaunchSystemInstaller,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .weight(1f)
                        .minimumInteractiveComponentSize()
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("neural_voices_launch_system_installer_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Download,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.neural_voices_install_system_data_button),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            if (!statusBannerText.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("neural_voices_feedback_banner")
                ) {
                    Text(
                        text = statusBannerText,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun VoiceSearchAndFilterCard(
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    selectedFilter: NeuralVoiceFilterMode,
    onSelectFilter: (NeuralVoiceFilterMode) -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        OutlinedTextField(
            value = searchQuery,
            onValueChange = onSearchQueryChange,
            placeholder = { Text(stringResource(R.string.neural_voices_search_placeholder)) },
            leadingIcon = {
                Icon(imageVector = Icons.Default.Search, contentDescription = null)
            },
            trailingIcon = {
                if (searchQuery.isNotEmpty()) {
                    IconButton(
                        onClick = { onSearchQueryChange("") },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("neural_voices_search_clear_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Clear,
                            contentDescription = stringResource(R.string.neural_voices_search_clear_desc)
                        )
                    }
                }
            },
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("neural_voices_search_input")
        )

        LazyRow(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("neural_voices_filter_chips_row"),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(
                items = NeuralVoiceFilterMode.entries,
                key = { it.name }
            ) { mode ->
                FilterChip(
                    selected = selectedFilter == mode,
                    onClick = { onSelectFilter(mode) },
                    label = { Text(stringResource(mode.labelResId)) },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag(mode.chipTag)
                )
            }
        }
    }
}

@Composable
private fun CloudVoicePackSyncBanner(
    syncState: VoicePackSyncUiState,
    onPullMissingPacks: () -> Unit
) {
    if (!syncState.isSignedIn && !syncState.hasSyncAvailable) return
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("neural_voices_cloud_sync_banner"),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ),
        border = BorderStroke(
            width = 1.dp,
            color = if (syncState.hasSyncAvailable) Color(0xFF0EA5E9).copy(alpha = 0.55f)
            else MaterialTheme.colorScheme.primary.copy(alpha = 0.3f)
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.voice_pack_sync_card_title),
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                    )
                    Text(
                        text = syncState.lastSyncStatus,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (syncState.hasSyncAvailable) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = Color(0xFF0EA5E9).copy(alpha = 0.16f),
                        modifier = Modifier.testTag("neural_voices_sync_available_pill")
                    ) {
                        Text(
                            text = "${stringResource(R.string.voice_pack_sync_badge)} (${syncState.syncAvailablePackIds.size})",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = Color(0xFF0284C7),
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
            }
            if (syncState.hasSyncAvailable) {
                Button(
                    onClick = onPullMissingPacks,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .minimumInteractiveComponentSize()
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("neural_voices_pull_synced_packs_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Download,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.voice_pack_sync_pull_missing))
                }
            }
        }
    }
}
