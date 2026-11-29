package com.example.ui.screens

import android.media.AudioManager
import android.media.ToneGenerator
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Vibration
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.haptics.DeviceHapticOffsetProfile
import com.example.haptics.HapticLightConfig
import com.example.haptics.HapticLightPreferenceRepository
import com.example.haptics.HapticManager
import com.example.haptics.SmartAiCalibrationUiState
import com.example.haptics.SmartHapticAiCalibrator
import com.example.profile.HardwareTargetKey
import com.example.voice.AudioStateMediator
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Dedicated Settings screen providing the **Adaptive Haptic Calibration Wizard** (`Screen.AdaptiveHapticCalibration`).
 *
 * Workflow:
 * 1. Plays a 3-pulse test sequence (audio cue + tactile pulse) and records pulse dispatch timestamps,
 *    with an interactive "Tap When Pulse Felt" latency helper.
 * 2. Lets the user directly input latency in milliseconds (`-100..250 ms`) OR invoke the built-in
 *    **Optional Automated AI Smart Calibration** (`SmartHapticAiCalibrator` via Firebase AI Logic `gemini-3.8-flash`)
 *    to automatically fine-tune and calibrate the offset from hardware actuator telemetry and audio route.
 * 3. Persists a device-specific [DeviceHapticOffsetProfile] in Jetpack DataStore and applies it to all
 *    wake-word notifications across `SM-N981U`, `TB336FU`, and general Android devices.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AdaptiveHapticCalibrationScreen(
    onBack: () -> Unit,
    clockMsProvider: () -> Long = {
        val elapsed = runCatching { SystemClock.elapsedRealtime() }.getOrDefault(0L)
        if (elapsed > 0L) elapsed else System.currentTimeMillis()
    }
) {
    BackHandler(onBack = onBack)

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val config by HapticLightPreferenceRepository.configState.collectAsState()

    val swDp = context.resources?.configuration?.smallestScreenWidthDp ?: 412
    val detectedHardwareTarget = remember(swDp) {
        HardwareTargetKey.detectFromBuild(smallestScreenWidthDp = swDp)
    }

    var selectedTarget by rememberSaveable { mutableStateOf(detectedHardwareTarget) }
    val existingProfile = config.resolveDeviceOffsetProfile(selectedTarget.name)
    var latencyInputText by rememberSaveable(selectedTarget.name) {
        mutableStateOf((existingProfile?.latencyOffsetMs ?: config.hapticAudioSyncOffsetMs).toString())
    }
    var calibrationSourceTag by rememberSaveable { mutableStateOf("MANUAL_WIZARD") }
    var aiReasoningNote by rememberSaveable { mutableStateOf(existingProfile?.aiSummary.orEmpty()) }

    var isPlayingPulses by remember { mutableStateOf(false) }
    var activePulseIndex by remember { mutableIntStateOf(0) }
    var lastPulseDispatchedAtMs by remember { mutableLongStateOf(0L) }
    val capturedTapReactionDeltas = remember { mutableStateListOf<Long>() }

    var aiCalibrationState by remember { mutableStateOf<SmartAiCalibrationUiState>(SmartAiCalibrationUiState.Idle) }
    var wizardBannerMessage by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(context) {
        HapticLightPreferenceRepository.ensureInitialized(context)
    }

    val parsedOffsetMs = latencyInputText.trim().toIntOrNull()?.coerceIn(
        HapticLightConfig.MIN_AUDIO_SYNC_OFFSET_MS,
        HapticLightConfig.MAX_AUDIO_SYNC_OFFSET_MS
    ) ?: config.resolveEffectiveWakeOffsetMs(selectedTarget.name)

    val activeAudioRoute = remember(context, activePulseIndex) {
        SmartHapticAiCalibrator.detectActiveAudioRouteTag(context)
    }
    val motorCapability = remember(context) {
        HapticManager.resolveDeviceMotorProfile(context)
    }

    Scaffold(
        modifier = Modifier.testTag("adaptive_haptic_calibration_screen"),
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = stringResource(R.string.adaptive_haptic_cal_title),
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${selectedTarget.displayName} • Route: $activeAudioRoute",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("adaptive_cal_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.adaptive_haptic_cal_back_cd)
                        )
                    }
                },
                actions = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(end = 8.dp)
                    ) {
                        Text(
                            text = "HUD",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Switch(
                            checked = config.diagnosticHudOverlayEnabled,
                            onCheckedChange = { enabled ->
                                HapticLightPreferenceRepository.setDiagnosticHudOverlayEnabled(context, enabled)
                            },
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("adaptive_cal_hud_switch")
                        )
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
                .padding(innerPadding)
                .navigationBarsPadding(),
            contentAlignment = Alignment.TopCenter
        ) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 640.dp)
                    .testTag("adaptive_cal_lazy_column"),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // Card 0: Target Device Hardware Profile Selector
                item(key = "device_target_card") {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("adaptive_cal_device_target_card"),
                        shape = RoundedCornerShape(18.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.28f)
                        ),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.42f))
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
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
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Device Haptic Offset Target",
                                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                                    )
                                    Text(
                                        text = "${motorCapability.displayLabel} • Active Wake Offset: ${config.resolveEffectiveWakeOffsetMs(selectedTarget.name)} ms",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }

                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                HardwareTargetKey.entries.forEach { target ->
                                    FilterChip(
                                        selected = selectedTarget == target,
                                        onClick = {
                                            selectedTarget = target
                                            val saved = config.resolveDeviceOffsetProfile(target.name)
                                            latencyInputText = (saved?.latencyOffsetMs ?: config.hapticAudioSyncOffsetMs).toString()
                                            aiReasoningNote = saved?.aiSummary.orEmpty()
                                        },
                                        label = { Text(target.displayName) },
                                        modifier = Modifier
                                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                            .minimumInteractiveComponentSize()
                                            .testTag("adaptive_cal_device_chip_${target.name}")
                                    )
                                }
                            }
                        }
                    }
                }

                // Step 1: Test Pulses & Interactive Tap Latency Helper
                item(key = "step1_test_pulses_card") {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("adaptive_cal_step1_card"),
                        shape = RoundedCornerShape(18.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                        )
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = "Step 1 · Play Test Pulses & Measure Sync",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                            )
                            Text(
                                text = "Play 3 synchronized audio+vibration test pulses to feel any delay between sound and vibration. Optionally tap \"Tap When Pulse Felt\" right as you feel a pulse to measure latency automatically.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Button(
                                    onClick = {
                                        if (!isPlayingPulses) {
                                            scope.launch {
                                                isPlayingPulses = true
                                                capturedTapReactionDeltas.clear()
                                                try {
                                                    for (pulse in 1..3) {
                                                        activePulseIndex = pulse
                                                        lastPulseDispatchedAtMs = clockMsProvider()
                                                        runCatching {
                                                            val tone = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 75)
                                                            tone.startTone(ToneGenerator.TONE_PROP_BEEP, 45)
                                                        }
                                                        HapticManager.previewCustomWakeWaveform(
                                                            context = context,
                                                            timingsMs = listOf(0L, 42L),
                                                            amplitudes = listOf(0, 235)
                                                        )
                                                        if (pulse < 3) {
                                                            delay(650L)
                                                        }
                                                    }
                                                } finally {
                                                    isPlayingPulses = false
                                                }
                                            }
                                        }
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .minimumInteractiveComponentSize()
                                        .testTag("adaptive_cal_play_pulses_button")
                                ) {
                                    Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = if (isPlayingPulses) "Pulse $activePulseIndex / 3…"
                                        else stringResource(R.string.adaptive_haptic_cal_play_pulses_button)
                                    )
                                }

                                FilledTonalButton(
                                    onClick = {
                                        val now = clockMsProvider()
                                        val rawReactionMs = if (lastPulseDispatchedAtMs > 0L && now >= lastPulseDispatchedAtMs) {
                                            (now - lastPulseDispatchedAtMs).coerceIn(10L, 900L)
                                        } else {
                                            210L
                                        }
                                        capturedTapReactionDeltas.add(rawReactionMs)
                                        // Subtract standard human tactile reaction baseline (~185 ms)
                                        val estimatedLatency = (capturedTapReactionDeltas.average() - 185.0).toInt()
                                            .coerceIn(
                                                HapticLightConfig.MIN_AUDIO_SYNC_OFFSET_MS,
                                                HapticLightConfig.MAX_AUDIO_SYNC_OFFSET_MS
                                            )
                                        latencyInputText = estimatedLatency.toString()
                                        calibrationSourceTag = "TAP_REACTION_WIZARD"
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .minimumInteractiveComponentSize()
                                        .testTag("adaptive_cal_tap_helper_button")
                                ) {
                                    Icon(Icons.Default.Vibration, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(stringResource(R.string.adaptive_haptic_cal_tap_helper_button))
                                }
                            }

                            if (activePulseIndex > 0 || capturedTapReactionDeltas.isNotEmpty()) {
                                Text(
                                    text = buildString {
                                        append("Pulses played: $activePulseIndex/3")
                                        if (capturedTapReactionDeltas.isNotEmpty()) {
                                            append(" • Tap deltas: ${capturedTapReactionDeltas.joinToString(", ")} ms")
                                        }
                                    },
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.testTag("adaptive_cal_pulse_telemetry_text")
                                )
                            }
                        }
                    }
                }

                // Step 2: Millisecond Latency Input + Optional Automated AI Smart Calibration
                item(key = "step2_ms_and_ai_card") {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("adaptive_cal_step2_card"),
                        shape = RoundedCornerShape(18.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                        )
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Text(
                                text = "Step 2 · Latency Input (ms) & Optional AI Smart Calibration",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                            )
                            Text(
                                text = "Enter the perceived audio-to-haptic latency in milliseconds (${HapticLightConfig.MIN_AUDIO_SYNC_OFFSET_MS} to +${HapticLightConfig.MAX_AUDIO_SYNC_OFFSET_MS} ms), or use the built-in Automated AI Smart Calibration.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        val next = (parsedOffsetMs - 5).coerceIn(
                                            HapticLightConfig.MIN_AUDIO_SYNC_OFFSET_MS,
                                            HapticLightConfig.MAX_AUDIO_SYNC_OFFSET_MS
                                        )
                                        latencyInputText = next.toString()
                                        calibrationSourceTag = "MANUAL_WIZARD"
                                    },
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = 56.dp, minHeight = 48.dp)
                                        .minimumInteractiveComponentSize()
                                        .testTag("adaptive_cal_minus_5ms_btn")
                                ) {
                                    Text("-5 ms")
                                }

                                OutlinedTextField(
                                    value = latencyInputText,
                                    onValueChange = { raw ->
                                        val filtered = raw.filterIndexed { idx, ch ->
                                            ch.isDigit() || (idx == 0 && ch == '-')
                                        }.take(5)
                                        latencyInputText = filtered
                                        calibrationSourceTag = "MANUAL_WIZARD"
                                    },
                                    label = { Text(stringResource(R.string.adaptive_haptic_cal_latency_input_label)) },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("adaptive_cal_latency_ms_input")
                                )

                                OutlinedButton(
                                    onClick = {
                                        val next = (parsedOffsetMs + 5).coerceIn(
                                            HapticLightConfig.MIN_AUDIO_SYNC_OFFSET_MS,
                                            HapticLightConfig.MAX_AUDIO_SYNC_OFFSET_MS
                                        )
                                        latencyInputText = next.toString()
                                        calibrationSourceTag = "MANUAL_WIZARD"
                                    },
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = 56.dp, minHeight = 48.dp)
                                        .minimumInteractiveComponentSize()
                                        .testTag("adaptive_cal_plus_5ms_btn")
                                ) {
                                    Text("+5 ms")
                                }
                            }

                            // Built-in Optional Automated AI Smart Calibration Sub-Card
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("adaptive_cal_ai_card"),
                                shape = RoundedCornerShape(14.dp),
                                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.32f),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f))
                            ) {
                                Column(
                                    modifier = Modifier.padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.AutoAwesome,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary
                                        )
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = stringResource(R.string.adaptive_haptic_cal_ai_smart_title),
                                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold)
                                            )
                                            Text(
                                                text = stringResource(R.string.adaptive_haptic_cal_ai_smart_subtitle),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }

                                    Button(
                                        onClick = {
                                            scope.launch {
                                                aiCalibrationState = SmartAiCalibrationUiState.Analyzing
                                                val snapshot = SmartHapticAiCalibrator.buildTelemetrySnapshot(
                                                    context = context,
                                                    hardwareTargetOverride = selectedTarget,
                                                    capturedReactionDeltasMs = capturedTapReactionDeltas.toList()
                                                )
                                                val outcome = SmartHapticAiCalibrator.runSmartCalibration(snapshot)
                                                aiCalibrationState = outcome
                                                if (outcome is SmartAiCalibrationUiState.Success) {
                                                    latencyInputText = outcome.result.recommendedOffsetMs.toString()
                                                    calibrationSourceTag = "AI_SMART_CALIBRATED"
                                                    aiReasoningNote = outcome.result.reasoningSummary
                                                    HapticLightPreferenceRepository.setVibrationIntensity(
                                                        context = context,
                                                        value = outcome.result.recommendedIntensity
                                                    )
                                                }
                                            }
                                        },
                                        enabled = aiCalibrationState !is SmartAiCalibrationUiState.Analyzing,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                            .minimumInteractiveComponentSize()
                                            .testTag("adaptive_cal_ai_smart_button")
                                    ) {
                                        if (aiCalibrationState is SmartAiCalibrationUiState.Analyzing) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(18.dp),
                                                strokeWidth = 2.dp,
                                                color = MaterialTheme.colorScheme.onPrimary
                                            )
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Text("Analyzing Hardware & Audio Route…")
                                        } else {
                                            Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text(stringResource(R.string.adaptive_haptic_cal_ai_smart_button))
                                        }
                                    }

                                    when (val state = aiCalibrationState) {
                                        is SmartAiCalibrationUiState.Success -> {
                                            Text(
                                                text = "AI Recommended: ${state.result.recommendedOffsetMs} ms (${state.result.confidenceLabel}) — ${state.result.reasoningSummary}",
                                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                                color = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.testTag("adaptive_cal_ai_result_text")
                                            )
                                        }
                                        is SmartAiCalibrationUiState.Error -> {
                                            Text(
                                                text = state.message,
                                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                                color = MaterialTheme.colorScheme.error,
                                                modifier = Modifier.testTag("adaptive_cal_ai_error_text")
                                            )
                                        }
                                        else -> Unit
                                    }
                                }
                            }
                        }
                    }
                }

                // Step 3: Verify & Save Device Haptic Offset Profile
                item(key = "step3_save_profile_card") {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("adaptive_cal_step3_card"),
                        shape = RoundedCornerShape(18.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                        ),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f))
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Text(
                                text = "Step 3 · Verify & Save Haptic Offset Profile",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                            )
                            Text(
                                text = "Applies the ${parsedOffsetMs} ms Haptic Offset Profile for ${selectedTarget.displayName} to all wake-word notifications.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )

                            FilledTonalButton(
                                onClick = {
                                    AudioStateMediator.dispatchSyncedWakeWordHaptic(
                                        context = context,
                                        matchedPhrase = "Calibration Wake Test",
                                        confidenceScore = 0.96f,
                                        threshold = 0.75f,
                                        offsetMsOverride = parsedOffsetMs
                                    )
                                    wizardBannerMessage = "Dispatched test wake-word notification with ${parsedOffsetMs} ms offset"
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("adaptive_cal_verify_pulse_button")
                            ) {
                                Icon(Icons.Default.GraphicEq, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("${stringResource(R.string.adaptive_haptic_cal_verify_button)} (${parsedOffsetMs} ms)")
                            }

                            Button(
                                onClick = {
                                    val profile = DeviceHapticOffsetProfile(
                                        profileKey = selectedTarget.name,
                                        deviceDisplayName = selectedTarget.displayName,
                                        hardwareTargetName = selectedTarget.name,
                                        audioRouteTag = activeAudioRoute,
                                        latencyOffsetMs = parsedOffsetMs,
                                        calibrationSource = calibrationSourceTag,
                                        aiSummary = aiReasoningNote
                                    )
                                    val saved = HapticLightPreferenceRepository.saveDeviceHapticOffsetProfile(
                                        context = context,
                                        profile = profile,
                                        applyAsActiveOffset = true
                                    )
                                    wizardBannerMessage = "Saved Haptic Offset Profile (${saved.deviceDisplayName}: ${saved.latencyOffsetMs} ms) & applied to all wake words"
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 52.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("adaptive_cal_save_profile_button")
                            ) {
                                Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = stringResource(R.string.adaptive_haptic_cal_save_button),
                                    fontWeight = FontWeight.Bold
                                )
                            }

                            if (!wizardBannerMessage.isNullOrBlank()) {
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = wizardBannerMessage!!,
                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                                        modifier = Modifier
                                            .padding(10.dp)
                                            .testTag("adaptive_cal_saved_profile_badge")
                                    )
                                }
                            }

                            if (config.deviceHapticOffsetProfiles.isNotEmpty()) {
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                                Text(
                                    text = "Saved Device Haptic Offset Profiles",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold)
                                )
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("adaptive_cal_saved_profiles_card"),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    config.deviceHapticOffsetProfiles.values.forEach { prof ->
                                        Surface(
                                            shape = RoundedCornerShape(10.dp),
                                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .testTag("adaptive_cal_profile_row_${prof.profileKey}")
                                        ) {
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Text(
                                                        text = "${prof.deviceDisplayName} • ${prof.latencyOffsetMs} ms",
                                                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold)
                                                    )
                                                    Text(
                                                        text = "${prof.calibrationSource} • ${prof.audioRouteTag}",
                                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
                                                }
                                                IconButton(
                                                    onClick = {
                                                        HapticLightPreferenceRepository.deleteDeviceHapticOffsetProfile(
                                                            context = context,
                                                            profileKey = prof.profileKey
                                                        )
                                                    },
                                                    modifier = Modifier
                                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                                        .minimumInteractiveComponentSize()
                                                        .testTag("adaptive_cal_delete_profile_${prof.profileKey}")
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Default.Delete,
                                                        contentDescription = "Delete offset profile ${prof.deviceDisplayName}",
                                                        tint = MaterialTheme.colorScheme.error,
                                                        modifier = Modifier.size(18.dp)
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
}
