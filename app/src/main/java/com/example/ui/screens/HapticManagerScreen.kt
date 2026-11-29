package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Vibration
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.haptics.GeneralHapticElement
import com.example.haptics.HapticFeedbackManager
import com.example.haptics.HapticLightConfig
import com.example.haptics.HapticLightPreferenceRepository
import com.example.haptics.HapticPatternPreset
import com.example.haptics.LightBorderSurfaceTarget
import com.example.haptics.LightColorChoice
import com.example.haptics.WakeWordPatternSet
import com.example.ui.components.gemiLightBorder
import com.example.voice.VoiceActivityState
import kotlin.math.roundToInt

/**
 * Dedicated Settings window for configuring Gemi's dual-layer Tactile Haptics & Light Feedback,
 * Vivid auto-cycling mode, real-time Wake-Word pattern syncing, individual color-to-pattern-and-wake links,
 * and navigation into the General Haptic Elements & Light Borders window.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HapticManagerScreen(
    knownWakeWords: List<String>,
    onOpenGeneralElements: () -> Unit,
    onBack: () -> Unit,
    onOpenAdaptiveCalibration: () -> Unit = {}
) {
    BackHandler(onBack = onBack)

    val context = LocalContext.current
    val view = LocalView.current
    val config by HapticLightPreferenceRepository.configState.collectAsState()
    val livePulse by HapticFeedbackManager.activeLightPulse.collectAsState()
    val distinctWakeWords = remember(knownWakeWords) {
        (listOf("Hey Gemini", "Okay Gemini", "Gemini Assistant") + knownWakeWords)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinctBy { it.lowercase() }
    }

    LaunchedEffect(context, distinctWakeWords) {
        HapticLightPreferenceRepository.ensureInitialized(context)
        HapticLightPreferenceRepository.syncWakeWordsSnapshot(context, distinctWakeWords)
    }

    var editingWakeWord by remember { mutableStateOf<String?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = stringResource(R.string.haptic_manager_title),
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = stringResource(R.string.haptic_manager_subtitle),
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
                            .testTag("haptic_manager_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.haptic_manager_back_cd)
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
                    .widthIn(max = 600.dp)
                    .testTag("haptic_manager_scroll_list"),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // 1. Real-Time Light + Vibration Live Preview Card
                item(key = "live_preview_card") {
                    LiveHapticLightPreviewCard(
                        config = config,
                        livePulseColor = if (config.lightEnabled) config.activeLightColor.color else MaterialTheme.colorScheme.outline,
                        lastTriggerLabel = livePulse.triggerLabel,
                        lastConstantUsed = livePulse.constantUsed,
                        onTriggerListening = {
                            HapticFeedbackManager.onVoiceActivityTransition(
                                context = context,
                                oldState = VoiceActivityState.IDLE,
                                newState = VoiceActivityState.LISTENING,
                                view = view
                            )
                        },
                        onTriggerDictating = {
                            HapticFeedbackManager.onVoiceActivityTransition(
                                context = context,
                                oldState = VoiceActivityState.LISTENING,
                                newState = VoiceActivityState.DICTATING,
                                view = view
                            )
                        },
                        onTriggerProcessing = {
                            HapticFeedbackManager.onVoiceActivityTransition(
                                context = context,
                                oldState = VoiceActivityState.DICTATING,
                                newState = VoiceActivityState.PROCESSING,
                                view = view
                            )
                        },
                        onTriggerThemeSwitch = {
                            HapticFeedbackManager.triggerThemeSwitch(
                                context = context,
                                view = view,
                                themeLabel = "Preview"
                            )
                        },
                        onTriggerPreviewNow = {
                            HapticFeedbackManager.triggerLivePreview(
                                context = context,
                                triggerLabel = "Custom Preview (${config.activePattern.displayName})",
                                view = view
                            )
                        }
                    )
                }

                // 1b. Unified Calibration, Event Toggles, Latency Sync & Custom Rhythm Pad
                item(key = "haptic_calibration_rhythm_pad_item") {
                    com.example.ui.components.HapticCalibrationAndRhythmPadCard(
                        includeIntensitySlider = false
                    )
                }

                // 1c. Haptic Rhythm Lab (Tap Interval Recorder + Primary Wake Selector)
                item(key = "haptic_rhythm_lab_item") {
                    com.example.ui.components.HapticRhythmLabCard()
                }

                // 1d. Adaptive Haptic Calibration Wizard Gateway
                item(key = "adaptive_haptic_calibration_gateway_item") {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("haptic_manager_adaptive_cal_gateway_card"),
                        shape = RoundedCornerShape(18.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f)
                        ),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f))
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.adaptive_haptic_cal_title),
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                            )
                            Text(
                                text = stringResource(R.string.adaptive_haptic_cal_subtitle),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Button(
                                onClick = onOpenAdaptiveCalibration,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("haptic_manager_open_adaptive_cal_button")
                            ) {
                                Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = stringResource(R.string.adaptive_haptic_cal_open_button),
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }

                // 1e. Real-Time Haptic Waveform, State-Machine Duration & HUD Toggle
                item(key = "haptic_waveform_timeline_item") {
                    com.example.ui.components.HapticWaveformAndTimelineCard()
                }

                // 2. General Haptic Elements & Light Borders Window Card
                item(key = "general_elements_gateway_card") {
                    val activeElementsCount = config.enabledGeneralElements.size
                    val activeBordersCount = if (config.lightBordersMasterEnabled) {
                        config.enabledLightBorderTargets.size
                    } else 0
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .gemiLightBorder(
                                surfaceTarget = LightBorderSurfaceTarget.HOME_CARDS,
                                cornerRadius = 18.dp
                            )
                            .testTag("haptic_general_elements_card"),
                        shape = RoundedCornerShape(18.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.28f)
                        ),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.4f))
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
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
                                            imageVector = Icons.Default.Tune,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.secondary
                                        )
                                    }
                                    Column {
                                        Text(
                                            text = stringResource(R.string.haptic_general_elements_card_title),
                                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                                        )
                                        Text(
                                            text = "$activeElementsCount/${GeneralHapticElement.entries.size} haptic elements • $activeBordersCount/${LightBorderSurfaceTarget.entries.size} light borders active",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                            Text(
                                text = stringResource(R.string.haptic_general_elements_card_subtitle),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Button(
                                onClick = {
                                    HapticFeedbackManager.triggerGeneralElement(
                                        context = context,
                                        element = GeneralHapticElement.BUTTONS_AND_PILLS,
                                        labelOverride = "Open General Haptic Elements",
                                        view = view
                                    )
                                    onOpenGeneralElements()
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("haptic_open_general_elements_button")
                            ) {
                                Text(
                                    text = stringResource(R.string.haptic_general_elements_open_button),
                                    fontWeight = FontWeight.Bold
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

                // 3. Vivid Mode Card (Random Auto-Cycling)
                item(key = "vivid_mode_card") {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("haptic_vivid_mode_card"),
                        shape = RoundedCornerShape(18.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainer
                        ),
                        border = BorderStroke(
                            width = if (config.vividModeEnabled) 1.5.dp else 1.dp,
                            color = if (config.vividModeEnabled) config.activeLightColor.color.copy(alpha = 0.85f)
                            else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                        )
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 48.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.AutoAwesome,
                                        contentDescription = null,
                                        tint = config.activeLightColor.color
                                    )
                                    Column {
                                        Text(
                                            text = stringResource(R.string.haptic_vivid_mode_title),
                                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                                        )
                                        Text(
                                            text = stringResource(R.string.haptic_vivid_mode_subtitle),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                                Switch(
                                    checked = config.vividModeEnabled,
                                    onCheckedChange = { enabled ->
                                        HapticLightPreferenceRepository.setVividModeEnabled(context, enabled)
                                        HapticFeedbackManager.triggerLivePreview(
                                            context = context,
                                            triggerLabel = if (enabled) "Vivid Mode Activated" else "Vivid Mode Off",
                                            view = view
                                        )
                                    },
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .minimumInteractiveComponentSize()
                                        .testTag("haptic_vivid_mode_switch")
                                )
                            }
                            AnimatedVisibility(
                                visible = config.vividModeEnabled,
                                enter = fadeIn(tween(240)) + expandVertically(),
                                exit = fadeOut(tween(240)) + shrinkVertically()
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(14.dp)
                                                .clip(CircleShape)
                                                .background(config.activeLightColor.color)
                                        )
                                        Text(
                                            text = "Active: ${config.activeLightColor.displayName} • ${config.activePattern.displayName}",
                                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                            modifier = Modifier.testTag("haptic_vivid_active_label")
                                        )
                                    }
                                    FilledTonalButton(
                                        onClick = {
                                            HapticFeedbackManager.triggerLivePreview(
                                                context = context,
                                                triggerLabel = "Vivid Cycle Preview",
                                                view = view
                                            )
                                        },
                                        modifier = Modifier
                                            .defaultMinSize(minHeight = 48.dp)
                                            .testTag("haptic_vivid_cycle_now_button")
                                    ) {
                                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("Cycle")
                                    }
                                }
                            }
                        }
                    }
                }

                // 4. Independent Vibration Controls & Fading Intensity Slider
                item(key = "vibration_controls_card") {
                    VibrationControlsCard(
                        config = config,
                        onToggleVibration = { enabled ->
                            HapticLightPreferenceRepository.setVibrationEnabled(context, enabled)
                        },
                        onSelectPattern = { pattern ->
                            HapticLightPreferenceRepository.selectPattern(context, pattern.id)
                            HapticFeedbackManager.triggerLivePreview(
                                context = context,
                                patternId = pattern.id,
                                triggerLabel = "Pattern: ${pattern.displayName}",
                                view = view
                            )
                        },
                        onToggleIntensityEnabled = { enabled ->
                            HapticLightPreferenceRepository.setVibrationIntensityEnabled(context, enabled)
                        },
                        onIntensityChanged = { value ->
                            HapticLightPreferenceRepository.setVibrationIntensity(context, value)
                        },
                        onIntensityChangeFinished = {
                            HapticFeedbackManager.triggerLivePreview(
                                context = context,
                                triggerLabel = "Intensity ${(config.vibrationIntensity * 100).roundToInt()}%",
                                view = view
                            )
                        }
                    )
                }

                // 5. Independent Light Controls, Fading Brightness Slider & Individual Color Linker
                item(key = "light_controls_card") {
                    LightControlsAndColorLinkerCard(
                        config = config,
                        knownWakeWords = distinctWakeWords,
                        onToggleLight = { enabled ->
                            HapticLightPreferenceRepository.setLightEnabled(context, enabled)
                        },
                        onToggleBrightnessEnabled = { enabled ->
                            HapticLightPreferenceRepository.setLightBrightnessEnabled(context, enabled)
                        },
                        onBrightnessChanged = { value ->
                            HapticLightPreferenceRepository.setLightBrightness(context, value)
                        },
                        onSelectColor = { color ->
                            HapticLightPreferenceRepository.selectLightColor(context, color.id)
                            HapticFeedbackManager.triggerLivePreview(
                                context = context,
                                lightColorId = color.id,
                                triggerLabel = "Color: ${color.displayName}",
                                view = view
                            )
                        },
                        onLinkColorToPatternAndWakeWord = { colorId, patternId, wakeWord ->
                            HapticLightPreferenceRepository.linkColorToPatternAndWakeWord(
                                context = context,
                                lightColorId = colorId,
                                patternId = patternId,
                                linkedWakeWord = wakeWord
                            )
                            HapticFeedbackManager.triggerLivePreview(
                                context = context,
                                patternId = patternId,
                                lightColorId = colorId,
                                triggerLabel = "Linked $wakeWord",
                                view = view
                            )
                        }
                    )
                }

                // 6. Predefined Wake Word Pattern Set Chooser & Real-Time Auto-Sync Card
                item(key = "wake_word_pattern_sync_card") {
                    WakeWordPatternSetSyncCard(
                        config = config,
                        knownWakeWords = distinctWakeWords,
                        editingWakeWord = editingWakeWord,
                        onEditWakeWord = { word ->
                            editingWakeWord = if (editingWakeWord == word) null else word
                        },
                        onSelectPatternSet = { patternSet ->
                            HapticLightPreferenceRepository.selectWakeWordPatternSet(
                                context = context,
                                setId = patternSet.id,
                                knownWakeWords = distinctWakeWords
                            )
                            HapticFeedbackManager.triggerLivePreview(
                                context = context,
                                patternId = patternSet.defaultPatternId,
                                lightColorId = patternSet.defaultLightColorId,
                                triggerLabel = "Set: ${patternSet.displayName}",
                                view = view
                            )
                        },
                        onToggleAutoSync = { enabled ->
                            HapticLightPreferenceRepository.setAutoSyncWakeWords(
                                context = context,
                                enabled = enabled,
                                knownWakeWords = distinctWakeWords
                            )
                        },
                        onSavePerWordOverride = { word, patternId, colorId ->
                            HapticLightPreferenceRepository.upsertWakeWordOverride(
                                context = context,
                                wakeWord = word,
                                patternId = patternId,
                                lightColorId = colorId,
                                isCustomOverride = true
                            )
                            HapticFeedbackManager.triggerWakeWordFeedback(
                                context = context,
                                wakePhrase = word,
                                view = view
                            )
                        },
                        onClearPerWordOverride = { word ->
                            HapticLightPreferenceRepository.clearWakeWordOverride(context, word)
                        },
                        onTestWakeWord = { word ->
                            HapticFeedbackManager.triggerWakeWordFeedback(
                                context = context,
                                wakePhrase = word,
                                view = view
                            )
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun LiveHapticLightPreviewCard(
    config: HapticLightConfig,
    livePulseColor: Color,
    lastTriggerLabel: String,
    lastConstantUsed: String,
    onTriggerListening: () -> Unit,
    onTriggerDictating: () -> Unit,
    onTriggerProcessing: () -> Unit,
    onTriggerThemeSwitch: () -> Unit,
    onTriggerPreviewNow: () -> Unit
) {
    val animatedPreviewColor by animateColorAsState(
        targetValue = livePulseColor,
        animationSpec = tween(durationMillis = 260),
        label = "haptic_preview_aura_color"
    )
    val animatedGlowAlpha by animateFloatAsState(
        targetValue = if (config.lightEnabled) (0.24f + 0.56f * config.effectiveLightBrightness) else 0.08f,
        animationSpec = tween(durationMillis = 240, easing = FastOutSlowInEasing),
        label = "haptic_preview_brightness_alpha"
    )

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .gemiLightBorder(
                surfaceTarget = LightBorderSurfaceTarget.HOME_CARDS,
                cornerRadius = 20.dp,
                accentOverride = animatedPreviewColor
            )
            .testTag("haptic_live_preview_card"),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
        ),
        border = BorderStroke(1.5.dp, animatedPreviewColor.copy(alpha = animatedGlowAlpha))
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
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
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(animatedPreviewColor.copy(alpha = (animatedGlowAlpha * 0.45f).coerceIn(0.08f, 0.45f)))
                            .border(2.dp, animatedPreviewColor.copy(alpha = animatedGlowAlpha), CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.GraphicEq,
                            contentDescription = "Live Haptic and Light Aura",
                            tint = animatedPreviewColor
                        )
                    }
                    Column {
                        Text(
                            text = "Real-Time Light & Tactile Preview",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                        )
                        Text(
                            text = "$lastTriggerLabel • $lastConstantUsed",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("haptic_preview_status_text")
                        )
                    }
                }
                Button(
                    onClick = onTriggerPreviewNow,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("haptic_preview_trigger_button")
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Test")
                }
            }

            // Dynamic waveform preview bars scaling with pattern & intensity
            val pattern = config.activePattern
            val intensity = if (config.vibrationEnabled) config.effectiveVibrationIntensity else 0.1f
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(26.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.65f))
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                pattern.scaledAmplitudes(intensity).forEachIndexed { index, amp ->
                    val fraction = if (amp <= 0) 0.18f else (amp / 255f).coerceIn(0.22f, 1.0f)
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height((18 * fraction).dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(
                                if (index % 2 == 1) animatedPreviewColor.copy(alpha = animatedGlowAlpha)
                                else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                            )
                    )
                }
            }

            // Voice & Theme real-time trigger test row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                listOf(
                    "Listening" to onTriggerListening,
                    "Dictating" to onTriggerDictating,
                    "Processing" to onTriggerProcessing,
                    "Theme Switch" to onTriggerThemeSwitch
                ).forEach { (label, action) ->
                    FilledTonalButton(
                        onClick = action,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("haptic_preview_chip_${label.lowercase().replace(' ', '_')}")
                    ) {
                        Text(label, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }
}

@Composable
private fun VibrationControlsCard(
    config: HapticLightConfig,
    onToggleVibration: (Boolean) -> Unit,
    onSelectPattern: (HapticPatternPreset) -> Unit,
    onToggleIntensityEnabled: (Boolean) -> Unit,
    onIntensityChanged: (Float) -> Unit,
    onIntensityChangeFinished: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("haptic_vibration_controls_card"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.Vibration, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Column {
                        Text(
                            text = "Vibration Patterns & Intensity",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                        )
                        Text(
                            text = "Dual-layer HapticFeedbackConstants + scaled waveforms",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Switch(
                    checked = config.vibrationEnabled,
                    onCheckedChange = onToggleVibration,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("haptic_master_vibration_switch")
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                HapticPatternPreset.entries.forEach { preset ->
                    val selected = config.selectedPatternId == preset.id
                    FilterChip(
                        selected = selected,
                        onClick = { onSelectPattern(preset) },
                        label = { Text(preset.displayName) },
                        leadingIcon = if (selected) {
                            { Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                        } else null,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("haptic_pattern_chip_${preset.id}")
                    )
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Custom Vibration Intensity Slider",
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                    )
                    Text(
                        text = if (config.vibrationIntensityEnabled) {
                            "Scaled to ${(config.vibrationIntensity * 100).roundToInt()}%"
                        } else {
                            "Off • Using balanced baseline (${(HapticLightConfig.BASELINE_INTENSITY * 100).roundToInt()}%)"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = config.vibrationIntensityEnabled,
                    onCheckedChange = onToggleIntensityEnabled,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("haptic_intensity_toggle_switch")
                )
            }

            AnimatedVisibility(
                visible = config.vibrationIntensityEnabled,
                enter = fadeIn(tween(260)) + expandVertically(tween(260)),
                exit = fadeOut(tween(260)) + shrinkVertically(tween(260))
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Intensity Scale",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "${(config.vibrationIntensity * 100).roundToInt()}%",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Slider(
                        value = config.vibrationIntensity,
                        onValueChange = onIntensityChanged,
                        onValueChangeFinished = onIntensityChangeFinished,
                        valueRange = HapticLightConfig.MIN_SLIDER_VALUE..HapticLightConfig.MAX_SLIDER_VALUE,
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("haptic_intensity_slider")
                    )
                }
            }
        }
    }
}

@Composable
private fun LightControlsAndColorLinkerCard(
    config: HapticLightConfig,
    knownWakeWords: List<String>,
    onToggleLight: (Boolean) -> Unit,
    onToggleBrightnessEnabled: (Boolean) -> Unit,
    onBrightnessChanged: (Float) -> Unit,
    onSelectColor: (LightColorChoice) -> Unit,
    onLinkColorToPatternAndWakeWord: (String, String, String) -> Unit
) {
    val selectedColor = LightColorChoice.fromId(config.selectedLightColorId)
    val currentColorLink = config.colorLinks[selectedColor.id]
    var draftWakeInput by remember(selectedColor.id, currentColorLink?.linkedWakeWord) {
        mutableStateOf(currentColorLink?.linkedWakeWord.orEmpty())
    }
    var draftPatternId by remember(selectedColor.id, currentColorLink?.patternId) {
        mutableStateOf(currentColorLink?.patternId ?: config.selectedPatternId)
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("haptic_light_controls_card"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.Lightbulb, contentDescription = null, tint = selectedColor.color)
                    Column {
                        Text(
                            text = "Light Effects, Colors & Brightness",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                        )
                        Text(
                            text = "Customize glow color and link each color to a pattern & wake word",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Switch(
                    checked = config.lightEnabled,
                    onCheckedChange = onToggleLight,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("haptic_master_light_switch")
                )
            }

            // Color swatch selector
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                LightColorChoice.entries.forEach { choice ->
                    val isSelected = config.selectedLightColorId == choice.id
                    Surface(
                        onClick = { onSelectColor(choice) },
                        shape = RoundedCornerShape(14.dp),
                        color = if (isSelected) choice.color.copy(alpha = 0.22f)
                        else MaterialTheme.colorScheme.surface,
                        border = BorderStroke(
                            width = if (isSelected) 2.dp else 1.dp,
                            color = if (isSelected) choice.color else MaterialTheme.colorScheme.outlineVariant
                        ),
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("haptic_light_color_swatch_${choice.id}")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(16.dp)
                                    .clip(CircleShape)
                                    .background(choice.color)
                            )
                            Text(
                                text = choice.displayName,
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                                )
                            )
                        }
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Custom Light Brightness Slider",
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                    )
                    Text(
                        text = if (config.lightBrightnessEnabled) {
                            "Brightness ${(config.lightBrightness * 100).roundToInt()}%"
                        } else {
                            "Off • Using standard baseline (${(HapticLightConfig.BASELINE_BRIGHTNESS * 100).roundToInt()}%)"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = config.lightBrightnessEnabled,
                    onCheckedChange = onToggleBrightnessEnabled,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("haptic_brightness_toggle_switch")
                )
            }

            AnimatedVisibility(
                visible = config.lightBrightnessEnabled,
                enter = fadeIn(tween(260)) + expandVertically(tween(260)),
                exit = fadeOut(tween(260)) + shrinkVertically(tween(260))
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Lightbulb,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp),
                                tint = selectedColor.color
                            )
                            Text(
                                text = "Glow & Border Brightness",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Text(
                            text = "${(config.lightBrightness * 100).roundToInt()}%",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = selectedColor.color
                        )
                    }
                    Slider(
                        value = config.lightBrightness,
                        onValueChange = onBrightnessChanged,
                        valueRange = HapticLightConfig.MIN_SLIDER_VALUE..HapticLightConfig.MAX_SLIDER_VALUE,
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("haptic_brightness_slider")
                    )
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

            // Individual Light Color -> Vibration Pattern + Wake Word Linker
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.72f),
                border = BorderStroke(1.dp, selectedColor.color.copy(alpha = 0.45f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("haptic_color_linker_section")
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Tune,
                            contentDescription = null,
                            tint = selectedColor.color,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "Link ${selectedColor.displayName} Individually",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                        )
                    }
                    Text(
                        text = "Pair this color directly with a vibration pattern and a wake word trigger.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        HapticPatternPreset.entries.forEach { pat ->
                            FilterChip(
                                selected = draftPatternId == pat.id,
                                onClick = { draftPatternId = pat.id },
                                label = { Text(pat.displayName, style = MaterialTheme.typography.labelSmall) },
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("color_link_pattern_chip_${pat.id}")
                            )
                        }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        knownWakeWords.forEach { word ->
                            FilterChip(
                                selected = draftWakeInput.equals(word, ignoreCase = true),
                                onClick = { draftWakeInput = word },
                                label = { Text(word, style = MaterialTheme.typography.labelSmall) },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            )
                        }
                    }
                    OutlinedTextField(
                        value = draftWakeInput,
                        onValueChange = { draftWakeInput = it },
                        singleLine = true,
                        label = { Text("Linked Wake Word (optional)") },
                        placeholder = { Text("e.g., Hey Gemini") },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("color_link_wake_word_input")
                    )
                    FilledTonalButton(
                        onClick = {
                            onLinkColorToPatternAndWakeWord(
                                selectedColor.id,
                                draftPatternId,
                                draftWakeInput
                            )
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("save_color_pattern_wake_link_button")
                    ) {
                        Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Save Color → Pattern & Wake Link")
                    }
                }
            }
        }
    }
}

@Composable
private fun WakeWordPatternSetSyncCard(
    config: HapticLightConfig,
    knownWakeWords: List<String>,
    editingWakeWord: String?,
    onEditWakeWord: (String) -> Unit,
    onSelectPatternSet: (WakeWordPatternSet) -> Unit,
    onToggleAutoSync: (Boolean) -> Unit,
    onSavePerWordOverride: (String, String, String) -> Unit,
    onClearPerWordOverride: (String) -> Unit,
    onTestWakeWord: (String) -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("haptic_wake_word_sync_card"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Column {
                    Text(
                        text = stringResource(R.string.haptic_wake_set_chooser_title),
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                    )
                    Text(
                        text = stringResource(R.string.haptic_wake_set_chooser_subtitle),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Predefined Wake-Word Pattern Set Chooser
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                WakeWordPatternSet.entries.forEach { set ->
                    val isSelected = config.wakeWordPatternSetId == set.id
                    val setColor = LightColorChoice.fromId(set.defaultLightColorId).color
                    Surface(
                        onClick = { onSelectPatternSet(set) },
                        shape = RoundedCornerShape(14.dp),
                        color = if (isSelected) setColor.copy(alpha = 0.14f)
                        else MaterialTheme.colorScheme.surface.copy(alpha = 0.72f),
                        border = BorderStroke(
                            width = if (isSelected) 1.8.dp else 1.dp,
                            color = if (isSelected) setColor else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("wake_pattern_set_card_${set.id}")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = set.displayName,
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold)
                                )
                                Text(
                                    text = set.description,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (isSelected) {
                                Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = "Selected set",
                                    tint = setColor
                                )
                            }
                        }
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Real-Time Wake Word Auto-Sync",
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                    )
                    Text(
                        text = "Automatically sync matching wake words while keeping custom per-word overrides",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = config.autoSyncWakeWords,
                    onCheckedChange = onToggleAutoSync,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("haptic_auto_sync_wake_words_switch")
                )
            }

            // Per-wake-word synced & custom override cards
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                knownWakeWords.forEach { wakeWord ->
                    val key = wakeWord.lowercase()
                    val overrideEntry = config.wakeWordOverrides[key]
                    val isCustom = overrideEntry?.isCustomOverride == true
                    val (resolvedPattern, resolvedColor) = config.resolveForWakeWord(wakeWord)
                    val isExpanded = editingWakeWord == wakeWord

                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.8f),
                        border = BorderStroke(
                            1.dp,
                            if (isCustom) resolvedColor.color.copy(alpha = 0.85f)
                            else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("wake_word_sync_item_${key.replace(' ', '_')}")
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(12.dp)
                                            .clip(CircleShape)
                                            .background(resolvedColor.color)
                                    )
                                    Column {
                                        Text(
                                            text = "\"$wakeWord\"",
                                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold)
                                        )
                                        Text(
                                            text = "${resolvedPattern.displayName} • ${resolvedColor.displayName} • ${if (isCustom) "Custom Override" else "Auto-Synced"}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    TextButton(
                                        onClick = { onTestWakeWord(wakeWord) },
                                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                    ) {
                                        Text("Test")
                                    }
                                    TextButton(
                                        onClick = { onEditWakeWord(wakeWord) },
                                        modifier = Modifier
                                            .defaultMinSize(minHeight = 48.dp)
                                            .testTag("wake_word_override_toggle_${key.replace(' ', '_')}")
                                    ) {
                                        Text(if (isExpanded) "Done" else "Override")
                                    }
                                }
                            }

                            AnimatedVisibility(visible = isExpanded) {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .horizontalScroll(rememberScrollState()),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        HapticPatternPreset.entries.forEach { p ->
                                            FilterChip(
                                                selected = resolvedPattern.id == p.id,
                                                onClick = {
                                                    onSavePerWordOverride(wakeWord, p.id, resolvedColor.id)
                                                },
                                                label = { Text(p.displayName, style = MaterialTheme.typography.labelSmall) },
                                                modifier = Modifier
                                                    .defaultMinSize(minHeight = 48.dp)
                                                    .testTag("override_pattern_${key.replace(' ', '_')}_${p.id}")
                                            )
                                        }
                                    }
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .horizontalScroll(rememberScrollState()),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        LightColorChoice.entries.forEach { c ->
                                            FilterChip(
                                                selected = resolvedColor.id == c.id,
                                                onClick = {
                                                    onSavePerWordOverride(wakeWord, resolvedPattern.id, c.id)
                                                },
                                                label = { Text(c.displayName, style = MaterialTheme.typography.labelSmall) },
                                                modifier = Modifier
                                                    .defaultMinSize(minHeight = 48.dp)
                                                    .testTag("override_color_${key.replace(' ', '_')}_${c.id}")
                                            )
                                        }
                                    }
                                    if (isCustom) {
                                        OutlinedButton(
                                            onClick = { onClearPerWordOverride(wakeWord) },
                                            modifier = Modifier
                                                .defaultMinSize(minHeight = 48.dp)
                                                .testTag("clear_override_${key.replace(' ', '_')}")
                                        ) {
                                            Text("Revert to Set Auto-Sync")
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
