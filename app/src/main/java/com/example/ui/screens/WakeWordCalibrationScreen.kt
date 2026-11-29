package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.example.R
import com.example.data.model.WakeWord
import com.example.ui.components.CalibrationBaselineCard
import com.example.ui.components.CalibrationClipSlotCard
import com.example.ui.components.CalibrationSummaryCard
import com.example.ui.components.VoiceWaveformVisualizer
import com.example.util.AppSettingsManager
import com.example.util.WakeWordDataStoreManager
import com.example.voice.AmbientNoiseProfile
import com.example.voice.AudioRecorder
import com.example.voice.CalibrationRecommendation
import com.example.voice.ClipCalibrationResult
import com.example.voice.LocalKeywordSpotterEngine
import com.example.voice.SnippetAudioPlayer
import com.example.voice.WakeWordCalibrationEngine
import com.example.voice.WakeWordManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

private enum class CalibrationCaptureAction {
    BASELINE,
    CLIP
}

/**
 * Dedicated Material 3 screen (`Screen.WakeWordCalibration`, route `"settings/wake_word_calibration"`)
 * implementing a 2-step Wake Word Calibration workflow:
 * 1. Measure 3-second quiet ambient baseline to quantify the room noise floor and detect interference.
 * 2. Record 3 short clips saying any configured wake word or custom phrase, score each clip's
 *    confidence & SNR, calculate overall confidence & noise interference verdict, and provide
 *    one-tap Apply for recommended sensitivity threshold, ambient VAD offset, and environment preset.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun WakeWordCalibrationScreen(
    configuredWakeWords: List<WakeWord>,
    currentSensitivity: Float,
    savedCustomWakeWordPhrase: String = AppSettingsManager.DEFAULT_CUSTOM_WAKE_WORD_PHRASE,
    onBack: () -> Unit,
    onBeforeStartHardwareMic: () -> Unit = {},
    onAfterStopHardwareMic: () -> Unit = {},
    onApplyCalibration: (CalibrationRecommendation) -> Unit = {},
    initialBaselineForTest: AmbientNoiseProfile? = null,
    initialClipsForTest: List<ClipCalibrationResult> = emptyList(),
    initialClipPcmBuffersForTest: List<ByteArray> = emptyList()
) {
    BackHandler { onBack() }

    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val currentAmbientOffsetDb by AppSettingsManager.ambientNoiseFloorOffsetDbState.collectAsState()

    val phraseChips = remember(configuredWakeWords, savedCustomWakeWordPhrase) {
        buildList {
            if (savedCustomWakeWordPhrase.isNotBlank()) add(savedCustomWakeWordPhrase.trim())
            configuredWakeWords.filter { it.isEnabled }.forEach { ww ->
                if (ww.phrase.isNotBlank()) add(ww.phrase.trim())
            }
            LocalKeywordSpotterEngine.PREDEFINED_WAKE_WORDS.forEach { preset ->
                if (preset.isNotBlank()) add(preset.trim())
            }
        }.distinctBy { it.lowercase() }
    }

    var selectedPhrase by rememberSaveable {
        mutableStateOf(
            phraseChips.firstOrNull() ?: savedCustomWakeWordPhrase.ifBlank { "Hey Gemini" }
        )
    }
    var customPhraseInput by rememberSaveable { mutableStateOf("") }
    val effectivePhrase = customPhraseInput.trim().ifBlank { selectedPhrase }.ifBlank { "Hey Gemini" }

    val audioRecorder = remember(context) { AudioRecorder(context) }
    val snippetPlayer = remember(coroutineScope) { SnippetAudioPlayer(coroutineScope) }
    val currentlyPlayingPath by snippetPlayer.currentPlayingPath.collectAsState()

    var ambientBaseline by remember { mutableStateOf<AmbientNoiseProfile?>(initialBaselineForTest) }
    val clipResults = remember {
        mutableStateListOf<ClipCalibrationResult?>().apply {
            repeat(WakeWordCalibrationEngine.REQUIRED_CLIP_COUNT) { idx ->
                add(initialClipsForTest.getOrNull(idx))
            }
        }
    }
    val clipPcmBuffers = remember {
        mutableStateListOf<ByteArray?>().apply {
            repeat(WakeWordCalibrationEngine.REQUIRED_CLIP_COUNT) { idx ->
                add(initialClipPcmBuffersForTest.getOrNull(idx))
            }
        }
    }

    var isCapturingBaseline by remember { mutableStateOf(false) }
    var activeClipSlot by remember { mutableStateOf<Int?>(null) }
    var captureProgress by remember { mutableFloatStateOf(0f) }
    var liveRmsDb by remember { mutableFloatStateOf(0f) }
    var activeScratchFile by remember { mutableStateOf<File?>(null) }
    var statusBannerText by remember { mutableStateOf<String?>(null) }
    var appliedRecommendation by remember { mutableStateOf(false) }

    var pendingActionAfterPermission by remember { mutableStateOf<Pair<CalibrationCaptureAction, Int?>?>(null) }

    fun cleanupClipFiles() {
        clipResults.forEach { res ->
            if (res != null && res.wavFilePath.isNotBlank()) {
                runCatching { File(res.wavFilePath).delete() }
            }
        }
        runCatching { activeScratchFile?.delete() }
        activeScratchFile = null
    }

    DisposableEffect(Unit) {
        onDispose {
            runCatching { audioRecorder.cancel() }
            runCatching { snippetPlayer.stop() }
            cleanupClipFiles()
        }
    }

    fun resetClipsForPhraseChange() {
        snippetPlayer.stop()
        for (i in 0 until WakeWordCalibrationEngine.REQUIRED_CLIP_COUNT) {
            clipResults[i]?.wavFilePath?.takeIf { it.isNotBlank() }?.let { path ->
                runCatching { File(path).delete() }
            }
            clipResults[i] = null
            clipPcmBuffers[i] = null
        }
        appliedRecommendation = false
    }

    fun finishBaselineCapture() {
        val scratch = activeScratchFile
        isCapturingBaseline = false
        captureProgress = 0f
        val stopResult = audioRecorder.stop()
        val captured = audioRecorder.lastRecordedPcmBytes.let { mem ->
            if (mem.isNotEmpty()) mem else stopResult.getOrNull()?.let { f ->
                runCatching { f.readBytes() }.getOrDefault(ByteArray(0))
            } ?: ByteArray(0)
        }
        runCatching { scratch?.delete() }
        activeScratchFile = null
        onAfterStopHardwareMic()

        if (captured.size < 3200) {
            statusBannerText = "Room noise sample was too short. Hold quiet for 3 seconds."
            return
        }
        val profile = WakeWordCalibrationEngine.analyzeAmbientBaseline(captured)
        ambientBaseline = profile
        appliedRecommendation = false
        statusBannerText = "Baseline measured (${profile.classification.displayLabel}). Now record 3 clips of \"$effectivePhrase\"."
    }

    fun finishClipCapture(slotIndex: Int) {
        val scratch = activeScratchFile
        val baseline = ambientBaseline
        activeClipSlot = null
        captureProgress = 0f
        val stopResult = audioRecorder.stop()
        val capturedPcm = audioRecorder.lastRecordedPcmBytes.let { mem ->
            if (mem.isNotEmpty()) mem else stopResult.getOrNull()?.let { f ->
                runCatching { f.readBytes() }.getOrDefault(ByteArray(0))
            } ?: ByteArray(0)
        }
        runCatching { scratch?.delete() }
        activeScratchFile = null
        onAfterStopHardwareMic()

        if (baseline == null) {
            statusBannerText = "Measure room noise baseline first."
            return
        }
        if (capturedPcm.size < 3200) {
            statusBannerText = "Clip ${slotIndex + 1} was too short. Say \"$effectivePhrase\" clearly."
            return
        }

        // Write clean WAV preview file in cacheDir
        clipResults[slotIndex]?.wavFilePath?.takeIf { it.isNotBlank() }?.let { oldPath ->
            runCatching { File(oldPath).delete() }
        }
        val wavFile = File(context.cacheDir, "calib_clip_${slotIndex}_${System.currentTimeMillis()}.wav")
        runCatching {
            val wavBytes = WakeWordManager.buildWavFromPcmBytes(
                WakeWordManager.extractPcmFromWavOrRaw(capturedPcm),
                WakeWordCalibrationEngine.DEFAULT_SAMPLE_RATE_HZ
            )
            wavFile.writeBytes(wavBytes)
        }

        val result = WakeWordCalibrationEngine.analyzeWakeWordClip(
            slotIndex = slotIndex,
            phrase = effectivePhrase,
            pcmBytes = capturedPcm,
            baseline = baseline,
            wavFilePath = wavFile.absolutePath
        )
        clipResults[slotIndex] = result
        clipPcmBuffers[slotIndex] = WakeWordManager.extractPcmFromWavOrRaw(capturedPcm)
        appliedRecommendation = false
        statusBannerText = "Clip ${slotIndex + 1} scored ${(result.clipConfidence * 100f).toInt()}% (${result.statusLabel})."
    }

    fun startCaptureInternal(action: CalibrationCaptureAction, slotIndex: Int?) {
        if (isCapturingBaseline) {
            finishBaselineCapture()
            return
        }
        val currentSlot = activeClipSlot
        if (currentSlot != null) {
            finishClipCapture(currentSlot)
            return
        }
        snippetPlayer.stop()
        onBeforeStartHardwareMic()
        val scratchFile = File(context.cacheDir, "calib_scratch_${System.currentTimeMillis()}.wav")
        val started = audioRecorder.start(scratchFile)
        if (started.isSuccess) {
            activeScratchFile = scratchFile
            captureProgress = 0f
            liveRmsDb = 0f
            if (action == CalibrationCaptureAction.BASELINE) {
                isCapturingBaseline = true
                statusBannerText = "Measuring quiet ambient room noise for 3 seconds…"
            } else if (slotIndex != null) {
                activeClipSlot = slotIndex
                statusBannerText = "Listening for Clip ${slotIndex + 1}: say \"$effectivePhrase\"…"
            }
        } else {
            runCatching { scratchFile.delete() }
            onAfterStopHardwareMic()
            statusBannerText = started.exceptionOrNull()?.message
                ?: "Unable to access device microphone."
        }
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        val pending = pendingActionAfterPermission
        pendingActionAfterPermission = null
        if (granted && pending != null) {
            startCaptureInternal(pending.first, pending.second)
        } else if (!granted) {
            statusBannerText = "Microphone permission is required for Wake Word Calibration."
        }
    }

    fun requestMicAndCapture(action: CalibrationCaptureAction, slotIndex: Int? = null) {
        if (isCapturingBaseline || activeClipSlot != null) {
            startCaptureInternal(action, slotIndex)
            return
        }
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            startCaptureInternal(action, slotIndex)
        } else {
            pendingActionAfterPermission = action to slotIndex
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    // Live polling loop for 3s baseline auto-finish & clip 3s cap + live RMS visualizer
    LaunchedEffect(isCapturingBaseline, activeClipSlot) {
        val capturingBaseline = isCapturingBaseline
        val slot = activeClipSlot
        if (capturingBaseline || slot != null) {
            val startedAt = System.currentTimeMillis()
            val targetDurationMs = if (capturingBaseline) {
                WakeWordCalibrationEngine.BASELINE_TARGET_DURATION_MS
            } else {
                WakeWordCalibrationEngine.CLIP_MAX_DURATION_MS
            }
            while ((capturingBaseline && isCapturingBaseline) || (slot != null && activeClipSlot == slot)) {
                val elapsed = System.currentTimeMillis() - startedAt
                captureProgress = (elapsed.toFloat() / targetDurationMs.toFloat()).coerceIn(0f, 1f)
                liveRmsDb = audioRecorder.lastChunkRmsDb
                if (elapsed >= targetDurationMs) {
                    if (capturingBaseline) finishBaselineCapture() else if (slot != null) finishClipCapture(slot)
                    break
                }
                delay(60L)
            }
        }
    }

    val recordedClips = clipResults.filterNotNull()
    val recommendation: CalibrationRecommendation? = remember(
        effectivePhrase,
        ambientBaseline,
        recordedClips.size,
        recordedClips,
        appliedRecommendation
    ) {
        val base = ambientBaseline ?: return@remember null
        if (recordedClips.isEmpty()) return@remember null
        val buffers = clipPcmBuffers.filterNotNull()
        WakeWordCalibrationEngine.computeRecommendation(
            phrase = effectivePhrase,
            baseline = base,
            clips = recordedClips,
            clipPcmBuffers = buffers,
            applied = appliedRecommendation
        )
    }

    Scaffold(
        modifier = Modifier.testTag("wake_word_calibration_screen"),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("calibration_back_button")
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
                            imageVector = Icons.Default.RecordVoiceOver,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column {
                            Text(
                                text = stringResource(R.string.wake_calibration_title),
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = stringResource(R.string.wake_calibration_subtitle),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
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
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 760.dp)
                    .navigationBarsPadding()
                    .testTag("wake_word_calibration_lazy_column"),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                if (!statusBannerText.isNullOrBlank()) {
                    item(key = "calibration_status_banner") {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("calibration_status_banner")
                        ) {
                            Text(
                                text = statusBannerText.orEmpty(),
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.padding(12.dp)
                            )
                        }
                    }
                }

                item(key = "calibration_live_confidence_tester") {
                    com.example.ui.components.LiveWakeWordConfidenceTesterCard(
                        activeWakePhrase = effectivePhrase,
                        currentSensitivityThreshold = currentSensitivity
                    )
                }

                // Phrase Selector & Custom Phrase Input
                item(key = "calibration_phrase_selector") {
                    Card(
                        shape = RoundedCornerShape(18.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                        ),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("calibration_phrase_card")
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = "Wake Word Phrase to Calibrate",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                phraseChips.forEachIndexed { idx, phrase ->
                                    val isChipSelected = customPhraseInput.isBlank() &&
                                        selectedPhrase.equals(phrase, ignoreCase = true)
                                    FilterChip(
                                        selected = isChipSelected,
                                        onClick = {
                                            customPhraseInput = ""
                                            if (!selectedPhrase.equals(phrase, ignoreCase = true)) {
                                                selectedPhrase = phrase
                                                resetClipsForPhraseChange()
                                            }
                                        },
                                        label = { Text(phrase) },
                                        modifier = Modifier
                                            .defaultMinSize(minHeight = 48.dp)
                                            .minimumInteractiveComponentSize()
                                            .testTag("calibration_phrase_chip_$idx")
                                    )
                                }
                            }
                            OutlinedTextField(
                                value = customPhraseInput,
                                onValueChange = { next ->
                                    if (customPhraseInput != next) {
                                        customPhraseInput = next
                                        resetClipsForPhraseChange()
                                    }
                                },
                                label = { Text("Or enter a custom phrase") },
                                placeholder = { Text("e.g., Hey Assistant") },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("calibration_custom_phrase_input")
                            )
                        }
                    }
                }

                // Step 1: Ambient Baseline
                item(key = "calibration_step1_baseline") {
                    CalibrationBaselineCard(
                        baseline = ambientBaseline,
                        isCapturingBaseline = isCapturingBaseline,
                        captureProgress = captureProgress,
                        liveRmsDb = liveRmsDb,
                        isAnyRecordingActive = isCapturingBaseline || activeClipSlot != null,
                        onMeasureBaseline = { requestMicAndCapture(CalibrationCaptureAction.BASELINE) }
                    )
                }

                // Step 2: 3 Wake-Word Clips
                item(key = "calibration_step2_clips") {
                    Card(
                        shape = RoundedCornerShape(18.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                        ),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("calibration_step2_clips_card")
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
                                Text(
                                    text = stringResource(R.string.wake_calibration_step2_title),
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                                )
                            }
                            Text(
                                text = stringResource(R.string.wake_calibration_step2_desc),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )

                            if (activeClipSlot != null) {
                                VoiceWaveformVisualizer(
                                    isListening = true,
                                    audioRmsDb = liveRmsDb,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }

                            for (slot in 0 until WakeWordCalibrationEngine.REQUIRED_CLIP_COUNT) {
                                val res = clipResults[slot]
                                val isRec = activeClipSlot == slot
                                val isPlaying = res != null && res.wavFilePath.isNotBlank() &&
                                    currentlyPlayingPath == res.wavFilePath
                                CalibrationClipSlotCard(
                                    slotIndex = slot,
                                    phrase = effectivePhrase,
                                    result = res,
                                    isRecordingThisSlot = isRec,
                                    isPlayingThisSlot = isPlaying,
                                    baselineMeasured = ambientBaseline != null,
                                    isAnyOtherRecordingActive = isCapturingBaseline || (activeClipSlot != null && !isRec),
                                    onRecordOrStop = { requestMicAndCapture(CalibrationCaptureAction.CLIP, slot) },
                                    onTogglePlayback = {
                                        val path = res?.wavFilePath.orEmpty()
                                        if (path.isNotBlank()) {
                                            if (isPlaying) snippetPlayer.stop() else snippetPlayer.play(File(path))
                                        }
                                    }
                                )
                            }
                        }
                    }
                }

                // Step 3 Summary & One-Tap Apply Recommendation
                if (recommendation != null) {
                    item(key = "calibration_summary_recommendation") {
                        CalibrationSummaryCard(
                            recommendation = recommendation,
                            currentSensitivity = currentSensitivity,
                            currentAmbientOffsetDb = currentAmbientOffsetDb,
                            isApplied = appliedRecommendation,
                            onApplyRecommendation = {
                                coroutineScope.launch {
                                    WakeWordDataStoreManager.saveVoiceSensitivity(
                                        context = context,
                                        sensitivity = recommendation.recommendedSensitivity
                                    )
                                }
                                AppSettingsManager.setAmbientNoiseFloorOffsetDb(
                                    context = context,
                                    offsetDb = recommendation.recommendedAmbientOffsetDb
                                )
                                AppSettingsManager.setManualVadOffsetEnabled(
                                    context = context,
                                    enabled = recommendation.recommendedAmbientOffsetDb > 0f
                                )
                                AppSettingsManager.setWakeWordEnvironmentPreset(
                                    context = context,
                                    preset = recommendation.recommendedEnvironmentPreset
                                )
                                if (recommendation.bestTemplateBytes.isNotEmpty()) {
                                    LocalKeywordSpotterEngine.registerCustomWakeWordTemplate(
                                        wakePhrase = recommendation.phrase,
                                        pcmBytes = recommendation.bestTemplateBytes
                                    )
                                }
                                LocalKeywordSpotterEngine.syncConfiguration(
                                    customWakePhrase = recommendation.phrase,
                                    sensitivityThreshold = recommendation.recommendedSensitivity
                                )
                                onApplyCalibration(recommendation.copy(applied = true))
                                appliedRecommendation = true
                                statusBannerText = "Applied ${(recommendation.recommendedSensitivity * 100).toInt()}% threshold & +${recommendation.recommendedAmbientOffsetDb.toInt()} dB offset."
                                Toast.makeText(
                                    context,
                                    "Wake word calibration applied for \"${recommendation.phrase}\"",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        )
                    }
                }
            }
        }
    }
}
