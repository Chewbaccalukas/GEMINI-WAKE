package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.example.R
import com.example.util.AppSettingsManager
import com.example.voice.AudioRecorder
import com.example.voice.CustomDictationAdaptResult
import com.example.voice.CustomDictationManager
import com.example.voice.CustomDictationStorageStats
import com.example.voice.CustomDictationWord
import com.example.voice.SnippetAudioPlayer
import com.example.voice.TrainedDictationPattern
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class DictationCaptureTarget {
    TRAINING_SAMPLE,
    RECOGNITION_TEST
}

/**
 * Dedicated Material 3 Settings screen (`Screen.CustomDictationSettings`, route `"settings/custom_dictation"`)
 * allowing users to add custom dictation words/phrases, record voice training samples with live RMS
 * visualization, encrypt & store raw audio patterns locally using AES-256-GCM (`AndroidKeyStore`),
 * train & calibrate acoustic pattern centroids, audition decrypted samples in RAM, test live recognition,
 * and configure modern dictation behavior controls.
 *
 * Adaptive across handhelds (`Samsung Galaxy Note 20 5G`, `412x915dp` single-column stream) and
 * wide tablets (`Lenovo IdeaTab Gen 2`, `1280x800dp` 2-pane studio).
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun CustomDictationSettingsScreen(
    onBack: () -> Unit,
    onBeforeStartHardwareMic: () -> Unit = {},
    onAfterStopHardwareMic: () -> Unit = {},
    dictationSilenceThresholdSec: Int? = null,
    onSetDictationSilenceThresholdSec: ((Int) -> Unit)? = null,
    autoSendAfterManualMicDictation: Boolean? = null,
    onToggleAutoSendAfterManualMicDictation: ((Boolean) -> Unit)? = null
) {
    BackHandler { onBack() }

    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()

    val words by CustomDictationManager.words.collectAsState()
    val storageStats by CustomDictationManager.storageStats.collectAsState()
    val globalSilenceSec by AppSettingsManager.dictationSilenceThresholdSecState.collectAsState()
    val globalAutoSend by AppSettingsManager.autoSendAfterManualMicDictationState.collectAsState()
    val autoApplyCustomWords by AppSettingsManager.customDictationPatternAdaptationState.collectAsState()

    val effectiveSilenceSec = dictationSilenceThresholdSec ?: globalSilenceSec
    val effectiveAutoSend = autoSendAfterManualMicDictation ?: globalAutoSend

    val audioRecorder = remember(context) { AudioRecorder(context) }
    val snippetPlayer = remember(coroutineScope) { SnippetAudioPlayer(coroutineScope) }
    val currentlyPlayingPath by snippetPlayer.currentPlayingPath.collectAsState()

    var newWordInput by rememberSaveable { mutableStateOf("") }
    var newAliasesInput by rememberSaveable { mutableStateOf("") }
    var selectedWordId by rememberSaveable { mutableStateOf<String?>(null) }

    var isCapturingAudio by remember { mutableStateOf(false) }
    var captureTarget by remember { mutableStateOf(DictationCaptureTarget.TRAINING_SAMPLE) }
    var captureElapsedMs by remember { mutableLongStateOf(0L) }
    var currentLiveRmsDb by remember { mutableFloatStateOf(0f) }
    val waveformBars = remember { mutableStateListOf<Float>().apply { repeat(28) { add(0.08f) } } }
    var activeScratchFile by remember { mutableStateOf<File?>(null) }
    var pendingCaptureTargetAfterPermission by remember { mutableStateOf<DictationCaptureTarget?>(null) }

    var trainingBannerText by rememberSaveable { mutableStateOf<String?>(null) }
    var testTranscriptInput by rememberSaveable { mutableStateOf("") }
    var testAdaptResult by remember { mutableStateOf<CustomDictationAdaptResult?>(null) }
    var showWipeConfirmDialog by remember { mutableStateOf(false) }

    LaunchedEffect(context) {
        AppSettingsManager.ensureInitialized(context)
        val loaded = CustomDictationManager.ensureLoaded(context)
        if (selectedWordId == null && loaded.isNotEmpty()) {
            selectedWordId = loaded.first().id
        }
    }

    LaunchedEffect(words) {
        if (words.isEmpty()) {
            selectedWordId = null
        } else if (selectedWordId == null || words.none { it.id == selectedWordId }) {
            selectedWordId = words.first().id
        }
    }

    val selectedWord: CustomDictationWord? = remember(words, selectedWordId) {
        words.firstOrNull { it.id == selectedWordId } ?: words.firstOrNull()
    }

    fun finishCaptureSession() {
        val targetWord = selectedWord
        val scratch = activeScratchFile
        val mode = captureTarget
        isCapturingAudio = false
        val stopResult = audioRecorder.stop()
        val capturedPcm = audioRecorder.lastRecordedPcmBytes.let { mem ->
            if (mem.isNotEmpty()) mem else stopResult.getOrNull()?.let { f ->
                runCatching { f.readBytes() }.getOrDefault(ByteArray(0))
            } ?: ByteArray(0)
        }
        // Immediately shred any transient scratch WAV/PCM file so zero unencrypted audio remains on disk
        runCatching { scratch?.delete() }
        activeScratchFile = null
        onAfterStopHardwareMic()

        if (capturedPcm.size < CustomDictationManager.MIN_PCM_BYTES) {
            trainingBannerText = "Captured audio was too short (${capturedPcm.size} bytes). Speak clearly for ~1s."
            return
        }

        if (mode == DictationCaptureTarget.TRAINING_SAMPLE) {
            if (targetWord == null) {
                trainingBannerText = "Select or add a custom word before saving a pattern."
                return
            }
            CustomDictationManager.recordEncryptedPattern(context, targetWord.id, capturedPcm)
                .onSuccess { pat ->
                    trainingBannerText = "Encrypted pattern saved for \"${targetWord.wordOrPhrase}\" " +
                        "(${pat.durationMs}ms, ${pat.encryptedSizeBytes}B AES-256-GCM)"
                }
                .onFailure { err ->
                    trainingBannerText = err.message ?: "Unable to encrypt voice pattern"
                }
        } else {
            val acoustic = CustomDictationManager.recognizeAudioPcm(context, capturedPcm)
            val adaptRes = CustomDictationManager.adaptDictationTranscript(
                context = context,
                rawTranscript = testTranscriptInput,
                audioPcmOpt = capturedPcm,
                incrementHitCounts = false
            )
            testAdaptResult = adaptRes
            trainingBannerText = if (acoustic != null) {
                "Acoustic match: \"${acoustic.wordOrPhrase}\" (${(acoustic.score * 100f).roundToInt()}% confidence)"
            } else {
                "No trained encrypted pattern crossed its confidence threshold for this utterance."
            }
        }
    }

    fun beginCaptureWithPermission(mode: DictationCaptureTarget) {
        if (isCapturingAudio) {
            finishCaptureSession()
            return
        }
        if (mode == DictationCaptureTarget.TRAINING_SAMPLE && selectedWord == null) {
            trainingBannerText = "Add or select a custom word first before recording a sample."
            return
        }
        onBeforeStartHardwareMic()
        val scratchFile = File(context.cacheDir, "cdw_scratch_${System.currentTimeMillis()}.wav")
        val startResult = audioRecorder.start(scratchFile)
        if (startResult.isSuccess) {
            activeScratchFile = scratchFile
            captureTarget = mode
            captureElapsedMs = 0L
            isCapturingAudio = true
            trainingBannerText = if (mode == DictationCaptureTarget.TRAINING_SAMPLE) {
                "Recording 16kHz voice sample for \"${selectedWord?.wordOrPhrase}\" — tap Stop when done"
            } else {
                "Listening to test utterance against encrypted local patterns…"
            }
        } else {
            runCatching { scratchFile.delete() }
            onAfterStopHardwareMic()
            trainingBannerText = startResult.exceptionOrNull()?.message
                ?: "Unable to start microphone recorder."
        }
    }

    val recordPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        val pendingMode = pendingCaptureTargetAfterPermission
        pendingCaptureTargetAfterPermission = null
        if (granted && pendingMode != null) {
            beginCaptureWithPermission(pendingMode)
        } else if (!granted) {
            trainingBannerText = "Microphone permission is required to record custom dictation audio patterns."
        }
    }

    fun requestMicAndStartCapture(mode: DictationCaptureTarget) {
        if (isCapturingAudio) {
            finishCaptureSession()
            return
        }
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            beginCaptureWithPermission(mode)
        } else {
            pendingCaptureTargetAfterPermission = mode
            recordPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    LaunchedEffect(isCapturingAudio) {
        if (isCapturingAudio) {
            val startedAt = System.currentTimeMillis()
            while (isCapturingAudio) {
                val elapsed = System.currentTimeMillis() - startedAt
                captureElapsedMs = elapsed
                val peakAmp = audioRecorder.getMaxAmplitude()
                val rmsDb = audioRecorder.lastChunkRmsDb
                currentLiveRmsDb = rmsDb
                val normalized = maxOf(
                    (rmsDb / 85f).coerceIn(0.06f, 1f),
                    (peakAmp.toFloat() / 22000f).coerceIn(0.06f, 1f)
                )
                if (waveformBars.isNotEmpty()) {
                    waveformBars.removeAt(0)
                    waveformBars.add(normalized)
                }
                if (elapsed >= 4000L) {
                    finishCaptureSession()
                    break
                }
                delay(55)
            }
        } else {
            captureElapsedMs = 0L
            currentLiveRmsDb = 0f
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            if (isCapturingAudio) {
                runCatching { audioRecorder.cancel() }
                onAfterStopHardwareMic()
            }
            runCatching { activeScratchFile?.delete() }
            snippetPlayer.release()
        }
    }

    val updateSilenceThreshold: (Int) -> Unit = { newSec ->
        val clamped = newSec.coerceIn(
            AppSettingsManager.MIN_DICTATION_SILENCE_THRESHOLD_SEC,
            AppSettingsManager.MAX_DICTATION_SILENCE_THRESHOLD_SEC
        )
        if (onSetDictationSilenceThresholdSec != null) {
            onSetDictationSilenceThresholdSec(clamped)
        } else {
            AppSettingsManager.setDictationSilenceThresholdSec(context, clamped)
        }
    }

    val updateAutoSend: (Boolean) -> Unit = { enabled ->
        if (onToggleAutoSendAfterManualMicDictation != null) {
            onToggleAutoSendAfterManualMicDictation(enabled)
        } else {
            AppSettingsManager.setAutoSendAfterManualMicDictationEnabled(context, enabled)
        }
    }

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .testTag("custom_dictation_settings_screen"),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = stringResource(R.string.custom_dictation_screen_title),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
                        )
                        Text(
                            text = stringResource(R.string.custom_dictation_screen_subtitle),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("custom_dictation_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.custom_dictation_back_desc)
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        }
    ) { innerPadding ->
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .navigationBarsPadding()
        ) {
            val isWideTablet = maxWidth >= 840.dp

            if (isWideTablet) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(20.dp)
                ) {
                    LazyColumn(
                        modifier = Modifier
                            .weight(0.46f)
                            .fillMaxHeight()
                            .testTag("custom_dictation_left_pane_list"),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                        contentPadding = PaddingValues(bottom = 24.dp)
                    ) {
                        item(key = "vault_status") {
                            EncryptedVaultSummaryCard(
                                stats = storageStats,
                                onRequestWipe = { showWipeConfirmDialog = true }
                            )
                        }
                        item(key = "add_word") {
                            AddCustomDictationWordCard(
                                wordInput = newWordInput,
                                onWordInputChanged = { newWordInput = it },
                                aliasesInput = newAliasesInput,
                                onAliasesInputChanged = { newAliasesInput = it },
                                onSuggestionClicked = { word, aliases ->
                                    newWordInput = word
                                    newAliasesInput = aliases
                                },
                                onAddWord = {
                                    CustomDictationManager.addOrUpdateWord(
                                        context = context,
                                        wordOrPhrase = newWordInput,
                                        aliasesCsvOrList = newAliasesInput
                                    ).onSuccess { saved ->
                                        selectedWordId = saved.id
                                        newWordInput = ""
                                        newAliasesInput = ""
                                        trainingBannerText = "Added \"${saved.wordOrPhrase}\" to encrypted custom dictionary."
                                    }.onFailure { err ->
                                        trainingBannerText = err.message
                                    }
                                }
                            )
                        }
                        item(key = "dictation_behavior") {
                            DictationBehaviorSettingsCard(
                                silenceThresholdSec = effectiveSilenceSec,
                                onSilenceThresholdChanged = updateSilenceThreshold,
                                autoSendAfterManualMic = effectiveAutoSend,
                                onAutoSendChanged = updateAutoSend,
                                autoApplyCustomWords = autoApplyCustomWords,
                                onAutoApplyCustomWordsChanged = { enabled ->
                                    AppSettingsManager.setCustomDictationPatternAdaptationEnabled(context, enabled)
                                }
                            )
                        }
                    }

                    LazyColumn(
                        modifier = Modifier
                            .weight(0.54f)
                            .fillMaxHeight()
                            .testTag("custom_dictation_right_pane_list"),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                        contentPadding = PaddingValues(bottom = 24.dp)
                    ) {
                        item(key = "trainer_studio") {
                            VoicePatternTrainerStudioCard(
                                words = words,
                                selectedWord = selectedWord,
                                onSelectWord = { selectedWordId = it.id },
                                onDeleteWord = { word ->
                                    if (CustomDictationManager.deleteWord(context, word.id)) {
                                        trainingBannerText = "Removed \"${word.wordOrPhrase}\" and shredded encrypted patterns."
                                    }
                                },
                                onToggleWordEnabled = { word, enabled ->
                                    CustomDictationManager.updateWordSettings(
                                        context = context,
                                        wordId = word.id,
                                        isEnabled = enabled
                                    )
                                },
                                onThresholdChanged = { word, threshold ->
                                    CustomDictationManager.updateWordSettings(
                                        context = context,
                                        wordId = word.id,
                                        confidenceThreshold = threshold
                                    )
                                },
                                isCapturingAudio = isCapturingAudio,
                                captureTarget = captureTarget,
                                captureElapsedMs = captureElapsedMs,
                                liveRmsDb = currentLiveRmsDb,
                                waveformBars = waveformBars,
                                currentlyPlayingPath = currentlyPlayingPath,
                                trainingBannerText = trainingBannerText,
                                onToggleRecordSample = {
                                    requestMicAndStartCapture(DictationCaptureTarget.TRAINING_SAMPLE)
                                },
                                onTrainModel = { word ->
                                    CustomDictationManager.trainWordModel(context, word.id)
                                        .onSuccess { trained ->
                                            val pct = (trained.trainingConsistencyScore * 100f).roundToInt()
                                            trainingBannerText = "Model trained for \"${trained.wordOrPhrase}\" " +
                                                "(${trained.patterns.size} encrypted patterns • $pct% consistency)"
                                        }
                                        .onFailure { err ->
                                            trainingBannerText = err.message ?: "Training failed"
                                        }
                                },
                                onPlayPattern = { pattern ->
                                    if (currentlyPlayingPath == pattern.sampleId) {
                                        snippetPlayer.stop()
                                    } else {
                                        CustomDictationManager.decryptPatternPcmInMemory(context, pattern)
                                            .onSuccess { pcm ->
                                                snippetPlayer.playPcmOrWavBytes(
                                                    bytes = pcm,
                                                    sampleRate = CustomDictationManager.SAMPLE_RATE_HZ,
                                                    label = pattern.sampleId
                                                )
                                            }
                                            .onFailure { err ->
                                                Toast.makeText(
                                                    context,
                                                    err.message ?: "Decrypt failed",
                                                    Toast.LENGTH_SHORT
                                                ).show()
                                            }
                                    }
                                },
                                onDeletePattern = { word, pattern ->
                                    if (CustomDictationManager.deletePattern(context, word.id, pattern.sampleId)) {
                                        trainingBannerText = "Deleted encrypted pattern ${pattern.sampleId}"
                                    }
                                }
                            )
                        }
                        item(key = "live_test") {
                            LiveRecognitionTesterCard(
                                testTranscriptInput = testTranscriptInput,
                                onTestTranscriptInputChanged = { testTranscriptInput = it },
                                testAdaptResult = testAdaptResult,
                                isCapturingTestAudio = isCapturingAudio && captureTarget == DictationCaptureTarget.RECOGNITION_TEST,
                                onRunTextTest = {
                                    testAdaptResult = CustomDictationManager.adaptDictationTranscript(
                                        context = context,
                                        rawTranscript = testTranscriptInput,
                                        audioPcmOpt = null,
                                        incrementHitCounts = false
                                    )
                                },
                                onToggleRecordTest = {
                                    requestMicAndStartCapture(DictationCaptureTarget.RECOGNITION_TEST)
                                }
                            )
                        }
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
                            .widthIn(max = 640.dp)
                            .testTag("custom_dictation_lazy_column"),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        item(key = "vault_status") {
                            EncryptedVaultSummaryCard(
                                stats = storageStats,
                                onRequestWipe = { showWipeConfirmDialog = true }
                            )
                        }
                        item(key = "add_word") {
                            AddCustomDictationWordCard(
                                wordInput = newWordInput,
                                onWordInputChanged = { newWordInput = it },
                                aliasesInput = newAliasesInput,
                                onAliasesInputChanged = { newAliasesInput = it },
                                onSuggestionClicked = { word, aliases ->
                                    newWordInput = word
                                    newAliasesInput = aliases
                                },
                                onAddWord = {
                                    CustomDictationManager.addOrUpdateWord(
                                        context = context,
                                        wordOrPhrase = newWordInput,
                                        aliasesCsvOrList = newAliasesInput
                                    ).onSuccess { saved ->
                                        selectedWordId = saved.id
                                        newWordInput = ""
                                        newAliasesInput = ""
                                        trainingBannerText = "Added \"${saved.wordOrPhrase}\" to encrypted custom dictionary."
                                    }.onFailure { err ->
                                        trainingBannerText = err.message
                                    }
                                }
                            )
                        }
                        item(key = "trainer_studio") {
                            VoicePatternTrainerStudioCard(
                                words = words,
                                selectedWord = selectedWord,
                                onSelectWord = { selectedWordId = it.id },
                                onDeleteWord = { word ->
                                    if (CustomDictationManager.deleteWord(context, word.id)) {
                                        trainingBannerText = "Removed \"${word.wordOrPhrase}\" and shredded encrypted patterns."
                                    }
                                },
                                onToggleWordEnabled = { word, enabled ->
                                    CustomDictationManager.updateWordSettings(
                                        context = context,
                                        wordId = word.id,
                                        isEnabled = enabled
                                    )
                                },
                                onThresholdChanged = { word, threshold ->
                                    CustomDictationManager.updateWordSettings(
                                        context = context,
                                        wordId = word.id,
                                        confidenceThreshold = threshold
                                    )
                                },
                                isCapturingAudio = isCapturingAudio,
                                captureTarget = captureTarget,
                                captureElapsedMs = captureElapsedMs,
                                liveRmsDb = currentLiveRmsDb,
                                waveformBars = waveformBars,
                                currentlyPlayingPath = currentlyPlayingPath,
                                trainingBannerText = trainingBannerText,
                                onToggleRecordSample = {
                                    requestMicAndStartCapture(DictationCaptureTarget.TRAINING_SAMPLE)
                                },
                                onTrainModel = { word ->
                                    CustomDictationManager.trainWordModel(context, word.id)
                                        .onSuccess { trained ->
                                            val pct = (trained.trainingConsistencyScore * 100f).roundToInt()
                                            trainingBannerText = "Model trained for \"${trained.wordOrPhrase}\" " +
                                                "(${trained.patterns.size} encrypted patterns • $pct% consistency)"
                                        }
                                        .onFailure { err ->
                                            trainingBannerText = err.message ?: "Training failed"
                                        }
                                },
                                onPlayPattern = { pattern ->
                                    if (currentlyPlayingPath == pattern.sampleId) {
                                        snippetPlayer.stop()
                                    } else {
                                        CustomDictationManager.decryptPatternPcmInMemory(context, pattern)
                                            .onSuccess { pcm ->
                                                snippetPlayer.playPcmOrWavBytes(
                                                    bytes = pcm,
                                                    sampleRate = CustomDictationManager.SAMPLE_RATE_HZ,
                                                    label = pattern.sampleId
                                                )
                                            }
                                            .onFailure { err ->
                                                Toast.makeText(
                                                    context,
                                                    err.message ?: "Decrypt failed",
                                                    Toast.LENGTH_SHORT
                                                ).show()
                                            }
                                    }
                                },
                                onDeletePattern = { word, pattern ->
                                    if (CustomDictationManager.deletePattern(context, word.id, pattern.sampleId)) {
                                        trainingBannerText = "Deleted encrypted pattern ${pattern.sampleId}"
                                    }
                                }
                            )
                        }
                        item(key = "live_test") {
                            LiveRecognitionTesterCard(
                                testTranscriptInput = testTranscriptInput,
                                onTestTranscriptInputChanged = { testTranscriptInput = it },
                                testAdaptResult = testAdaptResult,
                                isCapturingTestAudio = isCapturingAudio && captureTarget == DictationCaptureTarget.RECOGNITION_TEST,
                                onRunTextTest = {
                                    testAdaptResult = CustomDictationManager.adaptDictationTranscript(
                                        context = context,
                                        rawTranscript = testTranscriptInput,
                                        audioPcmOpt = null,
                                        incrementHitCounts = false
                                    )
                                },
                                onToggleRecordTest = {
                                    requestMicAndStartCapture(DictationCaptureTarget.RECOGNITION_TEST)
                                }
                            )
                        }
                        item(key = "dictation_behavior") {
                            DictationBehaviorSettingsCard(
                                silenceThresholdSec = effectiveSilenceSec,
                                onSilenceThresholdChanged = updateSilenceThreshold,
                                autoSendAfterManualMic = effectiveAutoSend,
                                onAutoSendChanged = updateAutoSend,
                                autoApplyCustomWords = autoApplyCustomWords,
                                onAutoApplyCustomWordsChanged = { enabled ->
                                    AppSettingsManager.setCustomDictationPatternAdaptationEnabled(context, enabled)
                                }
                            )
                        }
                    }
                }
            }
        }
    }

    if (showWipeConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showWipeConfirmDialog = false },
            title = { Text("Wipe Encrypted Dictation Vault?") },
            text = {
                Text(
                    "This permanently deletes all custom dictation words and AES-256-GCM encrypted " +
                        "audio patterns stored locally on this device."
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showWipeConfirmDialog = false
                        snippetPlayer.stop()
                        CustomDictationManager.wipeAllEncryptedPatterns(context)
                        trainingBannerText = "Encrypted dictation vault wiped clean."
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.testTag("custom_dictation_confirm_wipe_button")
                ) {
                    Text("Wipe Vault")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showWipeConfirmDialog = false },
                    modifier = Modifier.testTag("custom_dictation_cancel_wipe_button")
                ) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun EncryptedVaultSummaryCard(
    stats: CustomDictationStorageStats,
    onRequestWipe: () -> Unit
) {
    val totalKb = (stats.totalEncryptedBytes / 1024f)
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("custom_dictation_vault_card"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.30f)
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.40f))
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
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Lock,
                            contentDescription = "Encrypted Vault",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column {
                        Text(
                            text = "Encrypted Local Audio Vault",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                        )
                        Text(
                            text = if (stats.keyStoreBacked) {
                                "${stats.cipherAlgorithm} • AndroidKeyStore Hardware-Backed"
                            } else {
                                "${stats.cipherAlgorithm} • App-Private Keystore Vault"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.primary
                ) {
                    Text(
                        text = String.format(Locale.US, "%.1f KB", totalKb),
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                            .testTag("custom_dictation_vault_size_badge")
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                VaultStatPill(
                    label = "Words",
                    value = "${stats.totalWords}",
                    modifier = Modifier.weight(1f)
                )
                VaultStatPill(
                    label = "Trained",
                    value = "${stats.trainedWords}",
                    modifier = Modifier.weight(1f)
                )
                VaultStatPill(
                    label = "Patterns",
                    value = "${stats.totalEncryptedPatterns}",
                    modifier = Modifier.weight(1f)
                )
            }

            if (stats.totalWords > 0 || stats.totalEncryptedPatterns > 0) {
                OutlinedButton(
                    onClick = onRequestWipe,
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("custom_dictation_wipe_button"),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = MaterialTheme.colorScheme.error
                    )
                ) {
                    Icon(
                        imageVector = Icons.Default.Delete,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.custom_dictation_wipe_vault_button))
                }
            }
        }
    }
}

@Composable
private fun VaultStatPill(
    label: String,
    value: String,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.72f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
    ) {
        Column(
            modifier = Modifier.padding(vertical = 8.dp, horizontal = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = value,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.primary
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AddCustomDictationWordCard(
    wordInput: String,
    onWordInputChanged: (String) -> Unit,
    aliasesInput: String,
    onAliasesInputChanged: (String) -> Unit,
    onSuggestionClicked: (String, String) -> Unit,
    onAddWord: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("custom_dictation_add_word_card"),
        shape = RoundedCornerShape(18.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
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
                        text = "Add Custom Dictation Word",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )
                    Text(
                        text = "Register unique names, technical jargon, or shorthand phrases to train.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            OutlinedTextField(
                value = wordInput,
                onValueChange = onWordInputChanged,
                label = { Text("Word or Phrase") },
                placeholder = { Text("e.g. Tellinor, S-Pen Telemetry, Kubernetes") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("custom_dictation_word_input")
            )

            OutlinedTextField(
                value = aliasesInput,
                onValueChange = onAliasesInputChanged,
                label = { Text("Spoken / Misheard Aliases (comma-separated)") },
                placeholder = { Text("e.g. tell in or, tele nor") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("custom_dictation_aliases_input")
            )

            Text(
                text = "Quick Templates",
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                CustomDictationManager.QUICK_SUGGESTION_WORDS.forEach { (term, aliases) ->
                    SuggestionChip(
                        onClick = { onSuggestionClicked(term, aliases) },
                        label = { Text(term) },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("custom_dictation_suggestion_${term.lowercase(Locale.US).replace(Regex("[^a-z0-9]"), "_")}")
                    )
                }
            }

            Button(
                onClick = onAddWord,
                enabled = wordInput.trim().isNotEmpty(),
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .minimumInteractiveComponentSize()
                    .testTag("custom_dictation_add_word_button")
            ) {
                Icon(
                    imageVector = Icons.Default.Add,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("Add to Training Dictionary")
            }
        }
    }
}

@Composable
private fun VoicePatternTrainerStudioCard(
    words: List<CustomDictationWord>,
    selectedWord: CustomDictationWord?,
    onSelectWord: (CustomDictationWord) -> Unit,
    onDeleteWord: (CustomDictationWord) -> Unit,
    onToggleWordEnabled: (CustomDictationWord, Boolean) -> Unit,
    onThresholdChanged: (CustomDictationWord, Float) -> Unit,
    isCapturingAudio: Boolean,
    captureTarget: DictationCaptureTarget,
    captureElapsedMs: Long,
    liveRmsDb: Float,
    waveformBars: List<Float>,
    currentlyPlayingPath: String?,
    trainingBannerText: String?,
    onToggleRecordSample: () -> Unit,
    onTrainModel: (CustomDictationWord) -> Unit,
    onPlayPattern: (TrainedDictationPattern) -> Unit,
    onDeletePattern: (CustomDictationWord, TrainedDictationPattern) -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("custom_dictation_trainer_card"),
        shape = RoundedCornerShape(18.dp)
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
                        imageVector = Icons.Default.Psychology,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column {
                        Text(
                            text = "Voice Pattern Recorder & Trainer",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                        )
                        Text(
                            text = "Record 1–5 vocal takes per word; patterns encrypt directly to disk.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            if (!trainingBannerText.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("custom_dictation_training_status_banner")
                ) {
                    Text(
                        text = trainingBannerText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                    )
                }
            }

            if (words.isEmpty()) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("custom_dictation_empty_words_state")
                ) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.GraphicEq,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(30.dp)
                        )
                        Text(
                            text = "No Custom Words Registered Yet",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                        )
                        Text(
                            text = "Add a word or pick a quick template above to start recording encrypted audio patterns.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("custom_dictation_words_selector_row")
                ) {
                    items(
                        count = words.size,
                        key = { idx -> words[idx].id }
                    ) { idx ->
                        val word = words[idx]
                        val isSelected = word.id == selectedWord?.id
                        FilterChip(
                            selected = isSelected,
                            onClick = { onSelectWord(word) },
                            leadingIcon = if (word.isTrained) {
                                {
                                    Icon(
                                        imageVector = Icons.Default.CheckCircle,
                                        contentDescription = "Trained",
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            } else {
                                null
                            },
                            label = {
                                Text("${word.wordOrPhrase} (${word.patterns.size}/${CustomDictationManager.RECOMMENDED_SAMPLES_FOR_TRAINING})")
                            },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("custom_dictation_word_chip_${word.id}")
                        )
                    }
                }

                selectedWord?.let { activeWord ->
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = activeWord.wordOrPhrase,
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                            )
                            val aliasSummary = if (activeWord.phoneticAliases.isEmpty()) {
                                "No aliases • ${activeWord.recognitionHitCount} dictation hits"
                            } else {
                                "Aliases: ${activeWord.phoneticAliases.joinToString(", ")} • ${activeWord.recognitionHitCount} hits"
                            }
                            Text(
                                text = aliasSummary,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Switch(
                                checked = activeWord.isEnabled,
                                onCheckedChange = { onToggleWordEnabled(activeWord, it) },
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("custom_dictation_word_enabled_switch")
                            )
                            IconButton(
                                onClick = { onDeleteWord(activeWord) },
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("custom_dictation_delete_word_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Delete,
                                    contentDescription = "Delete custom word ${activeWord.wordOrPhrase}",
                                    tint = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                    }

                    // Training Progress Indicator
                    val progress = (activeWord.patterns.size.toFloat() /
                        CustomDictationManager.RECOMMENDED_SAMPLES_FOR_TRAINING.toFloat()).coerceIn(0f, 1f)
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = if (activeWord.isTrained) {
                                    "Pattern Trained (${(activeWord.trainingConsistencyScore * 100f).roundToInt()}% consistency)"
                                } else {
                                    "Training Samples: ${activeWord.patterns.size}/${CustomDictationManager.RECOMMENDED_SAMPLES_FOR_TRAINING}"
                                },
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = if (activeWord.isTrained) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "${activeWord.patterns.size}/${CustomDictationManager.MAX_SAMPLES_PER_WORD} max",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        LinearProgressIndicator(
                            progress = { progress },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(999.dp))
                        )
                    }

                    // Live Waveform Visualizer
                    val primaryBarColor = MaterialTheme.colorScheme.primary
                    val inactiveBarColor = MaterialTheme.colorScheme.outlineVariant
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = if (isCapturingAudio && captureTarget == DictationCaptureTarget.TRAINING_SAMPLE) {
                                        String.format(Locale.US, "Capturing 16kHz PCM • %.1fs / 4.0s", captureElapsedMs / 1000f)
                                    } else {
                                        "Ready to capture acoustic pattern"
                                    },
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold)
                                )
                                Text(
                                    text = String.format(Locale.US, "%.0f dB", liveRmsDb),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            Canvas(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(44.dp)
                            ) {
                                val count = waveformBars.size.coerceAtLeast(1)
                                val slotWidth = size.width / count.toFloat()
                                val barWidth = (slotWidth * 0.62f).coerceAtLeast(3f)
                                waveformBars.forEachIndexed { idx, amp ->
                                    val barHeight = (size.height * amp.coerceIn(0.08f, 1f)).coerceAtLeast(4f)
                                    val x = idx * slotWidth + (slotWidth - barWidth) / 2f
                                    val y = (size.height - barHeight) / 2f
                                    drawRoundRect(
                                        color = if (isCapturingAudio) primaryBarColor else inactiveBarColor,
                                        topLeft = Offset(x, y),
                                        size = Size(barWidth, barHeight),
                                        cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f)
                                    )
                                }
                            }
                        }
                    }

                    // Record & Train Action Row
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        val isRecordingThis = isCapturingAudio && captureTarget == DictationCaptureTarget.TRAINING_SAMPLE
                        Button(
                            onClick = onToggleRecordSample,
                            colors = if (isRecordingThis) {
                                ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                            } else {
                                ButtonDefaults.buttonColors()
                            },
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("custom_dictation_record_button")
                        ) {
                            Icon(
                                imageVector = if (isRecordingThis) Icons.Default.Stop else Icons.Default.Mic,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = if (isRecordingThis) {
                                    stringResource(R.string.custom_dictation_record_stop)
                                } else {
                                    stringResource(R.string.custom_dictation_record_start)
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        OutlinedButton(
                            onClick = { onTrainModel(activeWord) },
                            enabled = activeWord.patterns.isNotEmpty() && !isCapturingAudio,
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("custom_dictation_train_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.CheckCircle,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.custom_dictation_train_button),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    // Sensitivity Threshold Slider for this word
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "Pattern Match Threshold",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold)
                            )
                            Text(
                                text = "${(activeWord.confidenceThreshold * 100f).roundToInt()}%",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        Slider(
                            value = activeWord.confidenceThreshold,
                            onValueChange = { onThresholdChanged(activeWord, it) },
                            valueRange = CustomDictationManager.MIN_CONFIDENCE_THRESHOLD..CustomDictationManager.MAX_CONFIDENCE_THRESHOLD,
                            modifier = Modifier
                                .fillMaxWidth()
                                .minimumInteractiveComponentSize()
                                .testTag("custom_dictation_threshold_slider")
                        )
                    }

                    // Stored Encrypted Patterns List
                    if (activeWord.patterns.isNotEmpty()) {
                        Text(
                            text = "Encrypted Pattern Takes (${activeWord.patterns.size})",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold)
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            activeWord.patterns.forEachIndexed { index, pattern ->
                                val isPlayingThis = currentlyPlayingPath == pattern.sampleId
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("custom_dictation_pattern_row_${pattern.sampleId}")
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
                                                text = "Take #${index + 1} • ${pattern.durationMs}ms",
                                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold)
                                            )
                                            Text(
                                                text = String.format(
                                                    Locale.US,
                                                    "AES-256-GCM • %d B • Peak %.1f dB",
                                                    pattern.encryptedSizeBytes,
                                                    pattern.peakRmsDb
                                                ),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            IconButton(
                                                onClick = { onPlayPattern(pattern) },
                                                modifier = Modifier
                                                    .minimumInteractiveComponentSize()
                                                    .testTag("custom_dictation_play_pattern_${pattern.sampleId}")
                                            ) {
                                                Icon(
                                                    imageVector = if (isPlayingThis) Icons.Default.Stop else Icons.Default.PlayArrow,
                                                    contentDescription = if (isPlayingThis) "Stop playback" else "Play encrypted pattern take ${index + 1}",
                                                    tint = MaterialTheme.colorScheme.primary
                                                )
                                            }
                                            IconButton(
                                                onClick = { onDeletePattern(activeWord, pattern) },
                                                modifier = Modifier
                                                    .minimumInteractiveComponentSize()
                                                    .testTag("custom_dictation_delete_pattern_${pattern.sampleId}")
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Default.Delete,
                                                    contentDescription = "Delete encrypted pattern take ${index + 1}",
                                                    tint = MaterialTheme.colorScheme.error
                                                )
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
    }
}

@Composable
private fun LiveRecognitionTesterCard(
    testTranscriptInput: String,
    onTestTranscriptInputChanged: (String) -> Unit,
    testAdaptResult: CustomDictationAdaptResult?,
    isCapturingTestAudio: Boolean,
    onRunTextTest: () -> Unit,
    onToggleRecordTest: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("custom_dictation_live_test_card"),
        shape = RoundedCornerShape(18.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.GraphicEq,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Spacer(modifier = Modifier.width(8.dp))
                Column {
                    Text(
                        text = "Verify & Test Recognition",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )
                    Text(
                        text = "Speak a test utterance or enter a rough transcript to verify custom word matching.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            OutlinedTextField(
                value = testTranscriptInput,
                onValueChange = onTestTranscriptInputChanged,
                label = { Text("Sample Rough Dictation Transcript") },
                placeholder = { Text("e.g. open tell in or workbench notes") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("custom_dictation_test_input")
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = onRunTextTest,
                    enabled = testTranscriptInput.isNotBlank(),
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("custom_dictation_test_text_button")
                ) {
                    Text("Test Transcript Match")
                }

                Button(
                    onClick = onToggleRecordTest,
                    colors = if (isCapturingTestAudio) {
                        ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                    } else {
                        ButtonDefaults.buttonColors()
                    },
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("custom_dictation_test_recognition_button")
                ) {
                    Icon(
                        imageVector = if (isCapturingTestAudio) Icons.Default.Stop else Icons.Default.Mic,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(if (isCapturingTestAudio) "Stop Test" else "Speak & Match")
                }
            }

            if (testAdaptResult != null) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("custom_dictation_test_result_banner")
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "Recognized Output: ${testAdaptResult.adaptedTranscript.ifBlank { "(Acoustic Only)" }}",
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold)
                        )
                        val matchedSummary = if (testAdaptResult.matchedWords.isNotEmpty()) {
                            "Matched trained words: ${testAdaptResult.matchedWords.joinToString(", ")}"
                        } else {
                            "No trained custom words matched."
                        }
                        Text(
                            text = matchedSummary,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DictationBehaviorSettingsCard(
    silenceThresholdSec: Int,
    onSilenceThresholdChanged: (Int) -> Unit,
    autoSendAfterManualMic: Boolean,
    onAutoSendChanged: (Boolean) -> Unit,
    autoApplyCustomWords: Boolean,
    onAutoApplyCustomWordsChanged: (Boolean) -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("custom_dictation_behavior_card"),
        shape = RoundedCornerShape(18.dp)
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
                        text = "Dictation Pipeline & Recognition Behavior",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )
                    Text(
                        text = "Controls how active dictation adapts vocabulary, pauses, and dispatches drafts.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("custom_dictation_auto_apply_row"),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.custom_dictation_auto_apply_title),
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                    )
                    Text(
                        text = stringResource(R.string.custom_dictation_auto_apply_subtitle),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Switch(
                    checked = autoApplyCustomWords,
                    onCheckedChange = onAutoApplyCustomWordsChanged,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("custom_dictation_auto_apply_switch")
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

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
                            text = stringResource(R.string.settings_dictation_silence_title),
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                        )
                        Text(
                            text = stringResource(R.string.settings_dictation_silence_subtitle),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (silenceThresholdSec <= 0) {
                            stringResource(R.string.settings_dictation_silence_off)
                        } else {
                            stringResource(
                                R.string.settings_dictation_silence_value_sec,
                                silenceThresholdSec
                            )
                        },
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.testTag("settings_dictation_silence_value_badge")
                    )
                }

                LazyRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings_dictation_silence_presets_row"),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(
                        count = AppSettingsManager.PRESET_DICTATION_SILENCE_THRESHOLDS_SEC.size,
                        key = { idx -> AppSettingsManager.PRESET_DICTATION_SILENCE_THRESHOLDS_SEC[idx] }
                    ) { idx ->
                        val presetSec = AppSettingsManager.PRESET_DICTATION_SILENCE_THRESHOLDS_SEC[idx]
                        val chipLabel = if (presetSec == 0) {
                            stringResource(R.string.settings_dictation_silence_off)
                        } else {
                            stringResource(
                                R.string.settings_dictation_silence_value_sec,
                                presetSec
                            )
                        }
                        val chipTag = if (presetSec == 0) {
                            "settings_dictation_silence_chip_off"
                        } else {
                            "settings_dictation_silence_chip_${presetSec}s"
                        }
                        FilterChip(
                            selected = silenceThresholdSec == presetSec,
                            onClick = { onSilenceThresholdChanged(presetSec) },
                            label = { Text(chipLabel) },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag(chipTag)
                        )
                    }
                }

                Slider(
                    value = silenceThresholdSec.toFloat(),
                    onValueChange = { rawValue -> onSilenceThresholdChanged(rawValue.roundToInt()) },
                    valueRange = AppSettingsManager.MIN_DICTATION_SILENCE_THRESHOLD_SEC.toFloat()..
                        AppSettingsManager.MAX_DICTATION_SILENCE_THRESHOLD_SEC.toFloat(),
                    steps = 14,
                    modifier = Modifier
                        .fillMaxWidth()
                        .minimumInteractiveComponentSize()
                        .testTag("settings_dictation_silence_slider")
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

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
                        text = stringResource(R.string.settings_auto_send_manual_mic_title),
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                    )
                    Text(
                        text = stringResource(R.string.settings_auto_send_manual_mic_subtitle),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Switch(
                    checked = autoSendAfterManualMic,
                    onCheckedChange = onAutoSendChanged,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("settings_auto_send_manual_mic_switch")
                )
            }
        }
    }
}
