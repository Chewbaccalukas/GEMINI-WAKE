package com.example.ui.components

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import android.widget.Toast
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Vibration
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import kotlin.math.roundToInt
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.util.AppSettingsManager
import com.example.voice.AudioCommandSanitizer
import com.example.voice.BatterySaverMonitorWorker
import com.example.voice.TextToSpeechManager
import com.example.voice.TtsEngineCatalogState
import com.example.voice.VoiceEngineMode
import com.example.voice.WakeBatterySaverUiState

/**
 * Real-time visual indicator displaying whether the wake-word detection battery-saver mode
 * is currently `ACTIVE` (`< 15%` unplugged or System Battery Saver) or `DISABLED` (`>= 15%` / Charging),
 * complete with a live battery percentage gauge and `15%` threshold marker.
 */
@Composable
fun WakeBatterySaverRealtimeStatusBanner(
    modifier: Modifier = Modifier,
    stateOverride: WakeBatterySaverUiState? = null
) {
    val context = LocalContext.current
    val liveState by BatterySaverMonitorWorker.batterySaverUiState.collectAsStateWithLifecycle()

    DisposableEffect(context) {
        BatterySaverMonitorWorker.registerBackgroundBatteryObserver(context)
        val liveReceiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                val targetCtx = ctx ?: context
                if (intent?.action == Intent.ACTION_BATTERY_CHANGED) {
                    BatterySaverMonitorWorker.evaluateAndApplyBatteryState(targetCtx, intent)
                } else {
                    BatterySaverMonitorWorker.evaluateAndApplyBatteryState(targetCtx, null)
                }
            }
        }
        runCatching {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_BATTERY_CHANGED)
                addAction(Intent.ACTION_POWER_CONNECTED)
                addAction(Intent.ACTION_POWER_DISCONNECTED)
                addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
            }
            ContextCompat.registerReceiver(
                context,
                liveReceiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
        }
        onDispose {
            runCatching { context.unregisterReceiver(liveReceiver) }
        }
    }

    val state = stateOverride ?: liveState
    val isActive = state.isWakeBatterySaverActive
    val accentColor = if (isActive) Color(0xFFF59E0B) else Color(0xFF10B981)

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("settings_wake_battery_saver_indicator_card"),
        shape = RoundedCornerShape(14.dp),
        color = accentColor.copy(alpha = 0.11f),
        border = BorderStroke(1.dp, accentColor.copy(alpha = 0.50f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = if (isActive) Icons.Default.Warning else Icons.Default.Bolt,
                        contentDescription = "Wake-word battery-saver status icon",
                        tint = accentColor,
                        modifier = Modifier.size(20.dp)
                    )
                    Column {
                        Text(
                            text = "Wake-Word Auto Battery-Saver (15% Threshold)",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "Real-time background battery observer pauses wake detection below ${state.thresholdPercent}%",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Spacer(modifier = Modifier.width(8.dp))
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = accentColor.copy(alpha = 0.20f),
                    border = BorderStroke(1.dp, accentColor.copy(alpha = 0.65f))
                ) {
                    Text(
                        text = state.statusShortBadge,
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = accentColor,
                        maxLines = 1,
                        modifier = Modifier
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                            .testTag("settings_wake_battery_saver_status_badge")
                    )
                }
            }

            // Proportional battery bar with 15% conservation threshold tick
            val trackBg = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)
            val markerColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f)
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(8.dp)
                    .semantics {
                        contentDescription = "Battery level ${state.batteryPercent} percent with 15 percent battery saver threshold"
                    }
                    .testTag("settings_wake_battery_saver_progress_bar")
            ) {
                val r = CornerRadius(size.height / 2f, size.height / 2f)
                drawRoundRect(color = trackBg, size = size, cornerRadius = r)
                val fillFraction = (state.batteryPercent / 100f).coerceIn(0f, 1f)
                drawRoundRect(
                    color = accentColor,
                    size = Size(size.width * fillFraction, size.height),
                    cornerRadius = r
                )
                val thresholdX = size.width * (state.thresholdPercent / 100f).coerceIn(0f, 1f)
                drawLine(
                    color = markerColor,
                    start = Offset(thresholdX, 0f),
                    end = Offset(thresholdX, size.height),
                    strokeWidth = 2.dp.toPx()
                )
            }

            Text(
                text = state.detailSummary,
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.testTag("settings_wake_battery_saver_detail_text")
            )
        }
    }
}

/**
 * Reusable section in Voice & TTS settings to toggle tactile haptic confirmation
 * when the wake word is detected or when switching between TTS neural engines / voices.
 */
@Composable
fun VoiceAndTtsHapticFeedbackSection(
    modifier: Modifier = Modifier,
    onOpenHapticManager: (() -> Unit)? = null
) {
    val context = LocalContext.current
    LaunchedEffect(context) {
        AppSettingsManager.ensureInitialized(context)
    }
    val wakeHapticEnabled by AppSettingsManager.wakeWordDetectedHapticEnabled.collectAsStateWithLifecycle()
    val ttsSwitchHapticEnabled by AppSettingsManager.ttsEngineSwitchHapticEnabled.collectAsStateWithLifecycle()
    val ttsSentimentHapticEnabled by AppSettingsManager.ttsSentimentHapticEnabled.collectAsStateWithLifecycle()
    val ttsSentimentHapticScale by AppSettingsManager.ttsSentimentHapticScale.collectAsStateWithLifecycle()
    val assistantSpeakingHapticEnabled by AppSettingsManager.assistantSpeakingHapticEnabled.collectAsStateWithLifecycle()

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("voice_tts_haptic_feedback_section"),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.70f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Vibration,
                    contentDescription = "Voice and TTS Haptic Confirmation",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
                Column {
                    Text(
                        text = "Voice & TTS Haptic Confirmation",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "Tactile feedback when wake words match or neural TTS engines switch",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("wake_word_haptic_feedback_row"),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Wake-Word Detection Haptics",
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "Double-pulse confirmation vibration when your wake word is recognized",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Switch(
                    checked = wakeHapticEnabled,
                    onCheckedChange = { enabled ->
                        AppSettingsManager.setWakeWordDetectedHapticEnabled(context, enabled)
                        if (enabled) {
                            AudioCommandSanitizer.playWakeWordHaptic(context, "Preview")
                        }
                    },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("wake_word_haptic_feedback_switch")
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("tts_engine_switch_haptic_row"),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Neural TTS Engine Switch Haptics",
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "Crisp tactile tick when switching between Orion and System Neural TTS engines or voices",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Switch(
                    checked = ttsSwitchHapticEnabled,
                    onCheckedChange = { enabled ->
                        AppSettingsManager.setTtsEngineSwitchHapticEnabled(context, enabled)
                        if (enabled) {
                            AudioCommandSanitizer.playTtsEngineSwitchHaptic(context, "Haptics Enabled")
                        }
                    },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("tts_engine_switch_haptic_switch")
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("tts_sentiment_haptic_row"),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Neural TTS Sentiment Haptics",
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "Vary TTS haptic waveform patterns and intensity based on the sentiment score of incoming chat messages",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Switch(
                    checked = ttsSentimentHapticEnabled,
                    onCheckedChange = { enabled ->
                        AppSettingsManager.setTtsSentimentHapticEnabled(context, enabled)
                        if (enabled) {
                            com.example.voice.MessageSentimentHapticEngine.triggerNeuralTtsSentimentHaptic(
                                context = context,
                                text = "Excellent! Sentiment haptics enabled!",
                                engineSource = "Neural TTS Preview"
                            )
                        } else {
                            com.example.voice.MessageSentimentHapticEngine.markNeuralTtsPlaybackIdle()
                        }
                    },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("tts_sentiment_haptic_switch")
                )
            }

            if (ttsSentimentHapticEnabled) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Sentiment Haptic Intensity Scale",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "${(ttsSentimentHapticScale * 100).toInt()}%",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Slider(
                        value = ttsSentimentHapticScale,
                        onValueChange = { scale ->
                            AppSettingsManager.setTtsSentimentHapticScale(context, scale)
                        },
                        valueRange = 0.25f..1.50f,
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("tts_sentiment_haptic_intensity_slider")
                    )
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("assistant_speaking_haptic_row"),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Haptic Feedback While Assistant Speaks",
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "Emit subtle tactile pulses during TTS & Orion voice playback",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Switch(
                    checked = assistantSpeakingHapticEnabled,
                    onCheckedChange = { enabled ->
                        AppSettingsManager.setAssistantSpeakingHapticEnabled(context, enabled)
                        if (enabled) {
                            com.example.haptics.HapticFeedbackManager.dispatchDualLayer(
                                context = context,
                                pattern = com.example.haptics.HapticPatternPreset.SOFT_BREATH,
                                lightColor = com.example.haptics.LightColorChoice.EMERALD_GLOW,
                                constantKind = com.example.haptics.HapticConstantKind.TOGGLE_ON,
                                triggerLabel = "SpeakingHapticTogglePreview",
                                isPreview = true
                            )
                        }
                    },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("assistant_speaking_haptic_switch")
                )
            }

            if (onOpenHapticManager != null) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                FilledTonalButton(
                    onClick = onOpenHapticManager,
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("voice_section_open_haptic_manager_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Vibration,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Open Haptic & Light Manager",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)
                    )
                }
            }
        }
    }
}

/**
 * Reusable Local & Cloud Neural TTS Engine & Voice Pack Downloader / Picker section (`>= 48.dp` touch targets).
 * Automatically refreshes `tts.voices` on `Lifecycle.Event.ON_RESUME`, displays the Engine Status Pill
 * (`Ready` vs. `Voice Data Missing`), launches `ACTION_INSTALL_TTS_DATA` (with fallback to `TTS_SETTINGS`),
 * marks `KEY_FEATURE_NOT_INSTALLED` voices as `Download Required` so uninstalled voices are never silently
 * assigned, lists Cloud Neural TTS Voice Packs for one-tap cloud download & system engine binding,
 * and provides a `>= 48.dp` **Test Voice** preview button (`"Voice check ready."`).
 */
@Composable
fun LocalNeuralTtsEngineAndVoicePickerSection(
    modifier: Modifier = Modifier,
    catalogOverride: TtsEngineCatalogState? = null,
    onInstallVoiceDataOverride: (() -> Unit)? = null,
    onTestVoiceOverride: ((String) -> Unit)? = null,
    onOpenNeuralVoicesSettings: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val sharedCatalog by TextToSpeechManager.sharedCatalogState.collectAsStateWithLifecycle()
    val persistedEngine by AppSettingsManager.selectedTtsEngine.collectAsStateWithLifecycle()
    val persistedVoiceName by AppSettingsManager.selectedTtsVoiceName.collectAsStateWithLifecycle()

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                TextToSpeechManager.refreshActiveCatalog()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    val catalog = catalogOverride ?: sharedCatalog
    val activeEnginePkg = catalog.activeEnginePackage.ifBlank { persistedEngine }
    val activeEngineLabel = TextToSpeechManager.formatEngineLabel(activeEnginePkg, catalog.activeEngineLabel)
    val effectiveSelectedVoice = catalog.selectedVoiceName.ifBlank { persistedVoiceName }
    val isMissingData = catalog.isVoiceDataMissing
    val statusColor = if (isMissingData) MaterialTheme.colorScheme.error else Color(0xFF10B981)

    val triggerPreviewPhrase: (String) -> Unit = { phrase ->
        if (onTestVoiceOverride != null) {
            onTestVoiceOverride(phrase)
        } else {
            val started = TextToSpeechManager.speakTestPreviewOnActiveInstance(phrase)
            if (!started) {
                Toast.makeText(context, phrase, Toast.LENGTH_SHORT).show()
            }
        }
    }

    val triggerInstallFlow: () -> Unit = {
        if (onInstallVoiceDataOverride != null) {
            onInstallVoiceDataOverride()
        } else {
            TextToSpeechManager.launchInstallVoiceData(context)
        }
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("local_neural_tts_picker_card"),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.70f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Header + Engine Status Pill
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Neural TTS Voices & Cloud Voice Packs",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "Bound Engine: $activeEngineLabel",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = statusColor.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, statusColor.copy(alpha = 0.55f)),
                    modifier = Modifier.testTag("tts_engine_status_pill")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Icon(
                            imageVector = if (isMissingData) Icons.Default.Warning else Icons.Default.CheckCircle,
                            contentDescription = null,
                            tint = statusColor,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = "$activeEngineLabel • ${catalog.statusBadgeLabel}",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = statusColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            // TTS Engine Selector Chips (>= 48dp touch targets)
            if (catalog.availableEngines.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    catalog.availableEngines.take(3).forEach { engineOption ->
                        val selected = activeEnginePkg == engineOption.packageName
                        FilterChip(
                            selected = selected,
                            onClick = {
                                TextToSpeechManager.selectEngineOnActiveInstance(context, engineOption.packageName)
                            },
                            label = {
                                Text(
                                    text = engineOption.label,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("tts_engine_chip_${engineOption.packageName}")
                        )
                    }
                }
            }

            // Download / Install Voice Data + Test Voice Action Row (>= 48dp touch targets)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = { triggerInstallFlow() },
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .minimumInteractiveComponentSize()
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("tts_install_voice_data_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Download,
                        contentDescription = "Download or install TTS voice data",
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Install Voice Data",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Button(
                    onClick = {
                        triggerPreviewPhrase(TextToSpeechManager.DEFAULT_VOICE_CHECK_PHRASE)
                    },
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("tts_test_voice_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.PlayArrow,
                        contentDescription = "Test selected neural TTS voice",
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Test Voice",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        maxLines = 1
                    )
                }
            }

            // Installed System Neural Voice Picker List (>= 48dp rows; marks KEY_FEATURE_NOT_INSTALLED as Download Required)
            if (catalog.voices.isEmpty()) {
                Text(
                    text = if (isMissingData) {
                        "Local neural voice data is not yet installed. Tap Install Voice Data above or download a Cloud Neural Voice Pack below."
                    } else {
                        "System default neural voice active. Select or download additional neural voice packs below to bind them to $activeEngineLabel."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("tts_empty_voices_hint")
                )
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("tts_neural_voice_picker_list"),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    catalog.voices.take(8).forEach { voiceOption ->
                        val isSelected = voiceOption.isInstalled && effectiveSelectedVoice == voiceOption.name
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .minimumInteractiveComponentSize()
                                .defaultMinSize(minHeight = 48.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable {
                                    if (!voiceOption.isInstalled) {
                                        triggerInstallFlow()
                                    } else {
                                        TextToSpeechManager.selectVoiceOnActiveInstance(context, voiceOption.name)
                                    }
                                }
                                .testTag("tts_voice_row_${voiceOption.name}"),
                            shape = RoundedCornerShape(10.dp),
                            color = if (isSelected) {
                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                            },
                            border = BorderStroke(
                                width = if (isSelected) 1.5.dp else 0.75.dp,
                                color = if (isSelected) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                                }
                            )
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    modifier = Modifier.weight(1f),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    RadioButton(
                                        selected = isSelected,
                                        enabled = voiceOption.isInstalled,
                                        onClick = null
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = voiceOption.displayLabel,
                                            style = MaterialTheme.typography.bodySmall.copy(
                                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                                            ),
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = voiceOption.name,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.width(6.dp))
                                if (!voiceOption.isInstalled) {
                                    Surface(
                                        shape = RoundedCornerShape(6.dp),
                                        color = MaterialTheme.colorScheme.errorContainer,
                                        modifier = Modifier.testTag("tts_voice_download_required_badge_${voiceOption.name}")
                                    ) {
                                        Text(
                                            text = "Download Required",
                                            style = MaterialTheme.typography.labelSmall.copy(
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.Bold
                                            ),
                                            color = MaterialTheme.colorScheme.onErrorContainer,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                                        )
                                    }
                                } else {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        if (voiceOption.isNeuralOrHighQuality) {
                                            Surface(
                                                shape = RoundedCornerShape(6.dp),
                                                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                                            ) {
                                                Text(
                                                    text = "Installed",
                                                    style = MaterialTheme.typography.labelSmall.copy(
                                                        fontSize = 10.sp,
                                                        fontWeight = FontWeight.SemiBold
                                                    ),
                                                    color = MaterialTheme.colorScheme.primary,
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                                                )
                                            }
                                        }
                                        IconButton(
                                            onClick = {
                                                TextToSpeechManager.selectVoiceOnActiveInstance(context, voiceOption.name)
                                                triggerPreviewPhrase(TextToSpeechManager.DEFAULT_VOICE_CHECK_PHRASE)
                                            },
                                            modifier = Modifier
                                                .size(48.dp)
                                                .minimumInteractiveComponentSize()
                                                .testTag("tts_preview_voice_button_${voiceOption.name}")
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.PlayArrow,
                                                contentDescription = "Preview neural voice ${voiceOption.displayLabel}",
                                                tint = MaterialTheme.colorScheme.primary,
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

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

            // Cloud Neural TTS Voice Packs Downloader & Engine Binder Section
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("tts_cloud_voice_packs_section"),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.CloudDownload,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "Downloadable Cloud Neural Voice Packs",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }

                TextToSpeechManager.RECOMMENDED_CLOUD_NEURAL_VOICE_PACKS.forEach { pack ->
                    val installedMatch = catalog.voices.firstOrNull {
                        it.isInstalled && it.name.equals(pack.voiceId, ignoreCase = true)
                    }
                    val isBoundSelected = installedMatch != null &&
                        effectiveSelectedVoice.equals(pack.voiceId, ignoreCase = true)

                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("tts_cloud_pack_row_${pack.voiceId}"),
                        shape = RoundedCornerShape(10.dp),
                        color = if (isBoundSelected) {
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.28f)
                        },
                        border = BorderStroke(
                            width = if (isBoundSelected) 1.25.dp else 0.75.dp,
                            color = if (isBoundSelected) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                            }
                        )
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
                                    text = pack.title,
                                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${pack.localeLabel} • ${pack.architectureLabel}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            OutlinedButton(
                                onClick = {
                                    if (installedMatch != null) {
                                        TextToSpeechManager.selectVoiceOnActiveInstance(context, installedMatch.name)
                                        triggerPreviewPhrase(pack.samplePhrase)
                                    } else if (onInstallVoiceDataOverride != null) {
                                        TextToSpeechManager.selectEngineOnActiveInstance(
                                            context,
                                            activeEnginePkg.ifBlank { TextToSpeechManager.GOOGLE_TTS_PACKAGE }
                                        )
                                        onInstallVoiceDataOverride()
                                    } else {
                                        TextToSpeechManager.downloadOrBindCloudVoicePack(
                                            context = context,
                                            voiceId = pack.voiceId,
                                            preferredEnginePackage = activeEnginePkg
                                        )
                                    }
                                },
                                shape = RoundedCornerShape(10.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .testTag("tts_cloud_pack_action_${pack.voiceId}")
                            ) {
                                Icon(
                                    imageVector = if (installedMatch != null) Icons.Default.CheckCircle else Icons.Default.CloudDownload,
                                    contentDescription = if (installedMatch != null) {
                                        "Select and preview ${pack.title}"
                                    } else {
                                        "Download ${pack.title} from cloud"
                                    },
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(5.dp))
                                Text(
                                    text = when {
                                        isBoundSelected -> "Active"
                                        installedMatch != null -> "Use Voice"
                                        else -> "Download"
                                    },
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold)
                                )
                            }
                        }
                    }
                }
            }

            if (onOpenNeuralVoicesSettings != null) {
                Button(
                    onClick = onOpenNeuralVoicesSettings,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .minimumInteractiveComponentSize()
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("voice_card_open_neural_voices_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.RecordVoiceOver,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Manage Neural Voices & Download Voice Packs",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold)
                    )
                }
            }
        }
    }
}

/**
 * Unified 'Voice & TTS' Card allowing users to select their preferred neural voice engine
 * (Gemini Orion 24kHz PCM vs. System Android Neural TTS vs. Muted), download/bind neural TTS
 * voice packs from the cloud, preview voice output directly from Settings, and configure
 * Wake-Word & Neural Engine Switch haptic feedback.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VoiceOutputSettingsCard(
    voiceEngineMode: VoiceEngineMode,
    isOrionVoicePlaying: Boolean,
    selectedVoice: String = "Fenrir",
    masterVolume: Float = 1.0f,
    assistantVoiceEnabled: Boolean = true,
    assistantVoiceVolume: Float = 1.0f,
    onSelectVoiceEngineMode: (VoiceEngineMode) -> Unit,
    onSelectVoice: (String) -> Unit = {},
    onPlayOrionTestSample: () -> Unit,
    onSetMasterVolume: (Float) -> Unit = {},
    onSetAssistantVoiceVolume: (Float) -> Unit = {},
    onToggleAssistantVoice: (Boolean) -> Unit = {},
    onOpenNeuralVoicesSettings: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current

    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("voice_output_settings_card"),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
        ),
        border = BorderStroke(
            1.dp,
            MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Header Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.RecordVoiceOver,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(24.dp)
                    )
                }

                Spacer(modifier = Modifier.width(12.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Voice & TTS",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "Unified neural voice engine selector, cloud TTS voice packs, live voice preview & haptics.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Switch(
                    checked = assistantVoiceEnabled,
                    onCheckedChange = onToggleAssistantVoice,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("assistant_voice_toggle")
                )
            }

            HorizontalDivider(
                modifier = Modifier.padding(vertical = 4.dp),
                thickness = 0.5.dp,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.12f)
            )

            // Engine Options (triggers tactile confirmation on switch)
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                VoiceEngineOptionItem(
                    title = "Gemini Neural Voice (Orion)",
                    badge = "DEFAULT",
                    subtitle = "Ultra low-latency 24kHz neural voice streamed in real time via Gemini Audio modality",
                    icon = Icons.Default.GraphicEq,
                    isSelected = voiceEngineMode == VoiceEngineMode.GEMINI_ORION,
                    testTag = "voice_engine_orion",
                    onClick = {
                        if (voiceEngineMode != VoiceEngineMode.GEMINI_ORION) {
                            AudioCommandSanitizer.playTtsEngineSwitchHaptic(context, "Gemini Neural Voice (Orion)")
                        }
                        onSelectVoiceEngineMode(VoiceEngineMode.GEMINI_ORION)
                    }
                )

                VoiceEngineOptionItem(
                    title = "System Android Neural TTS",
                    badge = "LOCAL & CLOUD",
                    subtitle = "Google Speech Services / System neural Text-To-Speech engine & downloadable voice packs",
                    icon = Icons.AutoMirrored.Filled.VolumeUp,
                    isSelected = voiceEngineMode == VoiceEngineMode.SYSTEM_TTS,
                    testTag = "voice_engine_tts",
                    onClick = {
                        if (voiceEngineMode != VoiceEngineMode.SYSTEM_TTS) {
                            AudioCommandSanitizer.playTtsEngineSwitchHaptic(context, "System Android Neural TTS")
                        }
                        onSelectVoiceEngineMode(VoiceEngineMode.SYSTEM_TTS)
                    }
                )

                VoiceEngineOptionItem(
                    title = "Muted",
                    badge = null,
                    subtitle = "Text-only generation; suppresses automatic spoken audio response",
                    icon = Icons.AutoMirrored.Filled.VolumeOff,
                    isSelected = voiceEngineMode == VoiceEngineMode.MUTED,
                    testTag = "voice_engine_muted",
                    onClick = {
                        if (voiceEngineMode != VoiceEngineMode.MUTED) {
                            AudioCommandSanitizer.playTtsEngineSwitchHaptic(context, "Muted")
                        }
                        onSelectVoiceEngineMode(VoiceEngineMode.MUTED)
                    }
                )
            }

            // Voice Selection Chips (for Gemini Orion Neural Voice)
            if (voiceEngineMode == VoiceEngineMode.GEMINI_ORION) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "Orion Voice Persona",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        val voices = listOf("Fenrir", "Charon", "Aoede", "Puck", "Kore")
                        voices.forEach { voice ->
                            val isSelected = selectedVoice == voice
                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .minimumInteractiveComponentSize()
                                    .defaultMinSize(minHeight = 48.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable {
                                        if (!isSelected) {
                                            AudioCommandSanitizer.playTtsEngineSwitchHaptic(context, "Orion $voice")
                                        }
                                        AppSettingsManager.setSelectedOrionVoicePersona(context, voice)
                                        onSelectVoice(voice)
                                    }
                                    .testTag("voice_chip_$voice"),
                                shape = RoundedCornerShape(8.dp),
                                color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface,
                                border = BorderStroke(1.dp, if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline.copy(alpha = 0.3f))
                            ) {
                                Box(
                                    modifier = Modifier.padding(vertical = 8.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = voice,
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                                        ),
                                        color = if (isSelected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Direct Voice Output Preview Button & Barge-In Indicator
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                val infiniteTransition = rememberInfiniteTransition(label = "pulse")
                val pulseScale by infiniteTransition.animateFloat(
                    initialValue = 1f,
                    targetValue = 1.15f,
                    animationSpec = infiniteRepeatable(
                        animation = tween(450),
                        repeatMode = RepeatMode.Reverse
                    ),
                    label = "pulseScale"
                )

                Button(
                    onClick = {
                        when (voiceEngineMode) {
                            VoiceEngineMode.GEMINI_ORION -> onPlayOrionTestSample()
                            VoiceEngineMode.SYSTEM_TTS -> {
                                TextToSpeechManager.speakTestPreviewOnActiveInstance(
                                    TextToSpeechManager.DEFAULT_VOICE_CHECK_PHRASE
                                )
                            }
                            VoiceEngineMode.MUTED -> {
                                android.widget.Toast.makeText(
                                    context,
                                    "Voice output is currently muted",
                                    android.widget.Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    },
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                    colors = if (isOrionVoicePlaying) {
                        ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    } else {
                        ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary
                        )
                    },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("test_voice_sample_button")
                ) {
                    Icon(
                        imageVector = if (isOrionVoicePlaying) Icons.Default.Stop else Icons.Default.PlayArrow,
                        contentDescription = "Preview selected neural voice output",
                        modifier = Modifier
                            .size(18.dp)
                            .then(if (isOrionVoicePlaying) Modifier.scale(pulseScale) else Modifier)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = when {
                            isOrionVoicePlaying -> "Playing $selectedVoice..."
                            voiceEngineMode == VoiceEngineMode.SYSTEM_TTS -> "Preview System Neural Voice"
                            else -> "Preview Voice ($selectedVoice)"
                        },
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold)
                    )
                }

                if (isOrionVoicePlaying) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(start = 8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "24kHz PCM Active",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }

            // Unified Local & Cloud Neural TTS Engine & Voice Pack Downloader / Picker
            LocalNeuralTtsEngineAndVoicePickerSection(
                onOpenNeuralVoicesSettings = onOpenNeuralVoicesSettings
            )

            // Tactile Haptic Feedback Section for Wake-Word Detection & TTS Engine Switching
            VoiceAndTtsHapticFeedbackSection()

            // Synthesized Voice Feedback Pitch Slider (#2)
            val voiceCardPitch by com.example.util.AppSettingsManager.ttsSpeechPitch.collectAsStateWithLifecycle()
            val voiceCardPitchDescriptor = when {
                voiceCardPitch <= 0.88f -> "Deep"
                voiceCardPitch >= 1.15f -> "Bright"
                else -> "Natural"
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Voice Feedback Pitch (0.5x – 2.0x)",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = if (assistantVoiceEnabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = String.format(java.util.Locale.US, "%.2fx (%s)", voiceCardPitch, voiceCardPitchDescriptor),
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = if (assistantVoiceEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.primary.copy(alpha = 0.38f)
                        )
                        androidx.compose.material3.TextButton(
                            onClick = {
                                com.example.voice.TextToSpeechManager.setSpeechPitchOnActiveInstance(
                                    context = context,
                                    pitch = com.example.util.AppSettingsManager.DEFAULT_TTS_SPEECH_PITCH
                                )
                            },
                            enabled = assistantVoiceEnabled && kotlin.math.abs(voiceCardPitch - com.example.util.AppSettingsManager.DEFAULT_TTS_SPEECH_PITCH) > 0.01f,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("voice_card_pitch_reset_button")
                        ) {
                            Text("Reset", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("voice_card_pitch_slider_touch_target"),
                    contentAlignment = Alignment.Center
                ) {
                    Slider(
                        value = voiceCardPitch,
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
                            .testTag("voice_card_pitch_slider"),
                        colors = SliderDefaults.colors(
                            thumbColor = MaterialTheme.colorScheme.primary,
                            activeTrackColor = MaterialTheme.colorScheme.primary,
                            inactiveTrackColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.24f)
                        )
                    )
                }
                androidx.compose.foundation.layout.FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(
                        "Deep 0.85x" to 0.85f,
                        "Natural 1.00x" to 1.00f,
                        "Bright 1.20x" to 1.20f
                    ).forEach { (presetLabel, presetPitch) ->
                        val isPresetSelected = kotlin.math.abs(voiceCardPitch - presetPitch) < 0.03f
                        androidx.compose.material3.FilterChip(
                            selected = isPresetSelected,
                            onClick = {
                                com.example.voice.TextToSpeechManager.setSpeechPitchOnActiveInstance(context, presetPitch)
                            },
                            enabled = assistantVoiceEnabled,
                            label = { Text(presetLabel, style = MaterialTheme.typography.labelSmall) },
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("voice_card_pitch_preset_${presetLabel.substringBefore(' ').lowercase(java.util.Locale.US)}")
                        )
                    }
                }
            }

            // Assistant Voice Volume Slider
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Assistant Voice Volume",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = if (assistantVoiceEnabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                    )
                    Text(
                        text = "${(assistantVoiceVolume * 100).toInt()}%",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (assistantVoiceEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.primary.copy(alpha = 0.38f)
                    )
                }
                Slider(
                    value = assistantVoiceVolume,
                    onValueChange = onSetAssistantVoiceVolume,
                    enabled = assistantVoiceEnabled,
                    valueRange = 0f..1f,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("assistant_voice_volume_slider"),
                    colors = SliderDefaults.colors(
                        thumbColor = MaterialTheme.colorScheme.primary,
                        activeTrackColor = MaterialTheme.colorScheme.primary,
                        inactiveTrackColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.24f)
                    )
                )
            }

            // Volume Boost (+3 dB) Toggle persisted in DataStore for noisy environments and wired to AudioStateMediator
            val ttsVolumeBoostEnabled by AppSettingsManager.ttsVolumeBoostEnabled.collectAsStateWithLifecycle()
            val effectiveMediatorTtsVolume by com.example.voice.AudioStateMediator.effectiveTtsOutputVolume.collectAsStateWithLifecycle()
            val mediatorTtsGainMb by com.example.voice.AudioStateMediator.ttsOutputGainMillibels.collectAsStateWithLifecycle()
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = if (ttsVolumeBoostEnabled) {
                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
                } else {
                    MaterialTheme.colorScheme.surface.copy(alpha = 0.55f)
                },
                border = BorderStroke(
                    width = 1.dp,
                    color = if (ttsVolumeBoostEnabled) {
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.50f)
                    } else {
                        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                    }
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("voice_card_volume_boost_container")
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
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = androidx.compose.ui.res.stringResource(com.example.R.string.settings_volume_boost_title),
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = androidx.compose.ui.res.stringResource(com.example.R.string.settings_volume_boost_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = if (ttsVolumeBoostEnabled) {
                                "AudioStateMediator Output: +${mediatorTtsGainMb / 100} dB Boost (${String.format(java.util.Locale.US, "%.2fx", effectiveMediatorTtsVolume)})"
                            } else {
                                "AudioStateMediator Output: Normal (${String.format(java.util.Locale.US, "%.2fx", effectiveMediatorTtsVolume)})"
                            },
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                            color = if (ttsVolumeBoostEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("voice_card_volume_boost_mediator_status")
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Switch(
                        checked = ttsVolumeBoostEnabled,
                        onCheckedChange = { boosted ->
                            AppSettingsManager.setTtsVolumeBoostEnabled(context, boosted)
                            com.example.voice.AudioStateMediator.setTtsVolumeBoostEnabled(boosted)
                        },
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .semantics {
                                contentDescription = "Toggle Volume Boost (+3 dB) for neural TTS output"
                            }
                            .testTag("voice_card_volume_boost_switch")
                    )
                }
            }

            // Master App Volume Slider
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 2.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "App Sound Effects Volume",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "${(masterVolume * 100).toInt()}%",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                Slider(
                    value = masterVolume,
                    onValueChange = onSetMasterVolume,
                    valueRange = 0f..1f,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("master_volume_slider"),
                    colors = SliderDefaults.colors(
                        thumbColor = MaterialTheme.colorScheme.primary,
                        activeTrackColor = MaterialTheme.colorScheme.primary,
                        inactiveTrackColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.24f)
                    )
                )
            }

            // Feature notes
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.65f)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.Info,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Hands-Free Barge-In enabled: saying any wake word immediately halts audio playback.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun VoiceEngineOptionItem(
    title: String,
    badge: String?,
    subtitle: String,
    icon: ImageVector,
    isSelected: Boolean,
    testTag: String,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .minimumInteractiveComponentSize()
            .defaultMinSize(minHeight = 48.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .testTag(testTag),
        shape = RoundedCornerShape(12.dp),
        color = if (isSelected) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
        } else {
            MaterialTheme.colorScheme.surface.copy(alpha = 0.55f)
        },
        border = if (isSelected) {
            BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
        } else {
            BorderStroke(0.5.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.2f))
        }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            RadioButton(
                selected = isSelected,
                onClick = onClick,
                colors = RadioButtonDefaults.colors(
                    selectedColor = MaterialTheme.colorScheme.primary
                )
            )

            Spacer(modifier = Modifier.width(8.dp))

            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp)
            )

            Spacer(modifier = Modifier.width(10.dp))

            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall.copy(
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                        ),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    if (badge != null) {
                        Spacer(modifier = Modifier.width(6.dp))
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.15f))
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = badge,
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp, fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
