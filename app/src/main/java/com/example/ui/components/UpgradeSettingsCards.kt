package com.example.ui.components

import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Analytics
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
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
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.analytics.CommandHistoryRecord
import com.example.analytics.WakeAndCommandAnalyticsManager
import com.example.haptics.LightBorderSurfaceTarget
import com.example.ui.components.gemiLightBorder
import com.example.ui.auth.GoogleAuthManager
import com.example.util.AdaptiveSamplingMode
import com.example.util.AppSettingsManager
import com.example.util.GemiReportFormat
import com.example.util.ListeningWaveformTheme
import com.example.util.MultiFormatReportExporter
import com.example.voice.HardwareShortcutConfig
import com.example.voice.HardwareShortcutManager
import com.example.voice.HardwareShortcutPreset
import com.example.voice.WakeAndKeywordCloudSyncEngine
import com.example.voice.WakeWordVoiceService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * #2 Entry Gateway Card inside Settings -> General opening the Analytics Dashboard screen.
 */
@Composable
fun AnalyticsDashboardGatewayCard(
    onOpenAnalyticsDashboard: () -> Unit,
    modifier: Modifier = Modifier
) {
    val events by WakeAndCommandAnalyticsManager.events.collectAsStateWithLifecycle()
    val recentCommands by WakeAndCommandAnalyticsManager.recent20Commands.collectAsStateWithLifecycle()
    val totalCount = events.size
    val successPct = if (totalCount > 0) {
        (events.count { it.success } * 100f / totalCount)
    } else {
        0f
    }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .gemiLightBorder(
                surfaceTarget = LightBorderSurfaceTarget.HOME_CARDS,
                cornerRadius = 18.dp
            )
            .testTag("settings_analytics_gateway_card"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.24f)
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.38f))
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
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Analytics,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column {
                        Text(
                            text = "Wake Word & Command Analytics",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                        )
                        Text(
                            text = "Charts, success rates & JSON / MD / TXT / DOC / PDF export",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.primaryContainer
                ) {
                    Text(
                        text = if (totalCount > 0) {
                            "$totalCount • ${String.format(Locale.US, "%.0f%%", successPct)}"
                        } else {
                            "Ready"
                        },
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }

            Text(
                text = "Recent commands logged: ${recentCommands.size}/${WakeAndCommandAnalyticsManager.MAX_COMMAND_HISTORY_ENTRIES}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Button(
                onClick = onOpenAnalyticsDashboard,
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .minimumInteractiveComponentSize()
                    .testTag("settings_open_analytics_dashboard_button")
            ) {
                Icon(Icons.Default.Analytics, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Open Analytics Dashboard",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null, modifier = Modifier.size(16.dp))
            }
        }
    }
}

/**
 * #1 Customizable Hardware Keyboard Shortcut & Background Media/Assist Trigger Card.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HardwareShortcutsSettingsCard(
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    LaunchedEffect(context) {
        HardwareShortcutManager.ensureInitialized(context)
    }
    val config by HardwareShortcutManager.config.collectAsStateWithLifecycle()
    val lastTriggered by HardwareShortcutManager.lastTriggeredLabel.collectAsStateWithLifecycle()
    var isCapturingCombo by remember { mutableStateOf(false) }
    val captureFocusRequester = remember { FocusRequester() }

    LaunchedEffect(isCapturingCombo) {
        if (isCapturingCombo) {
            runCatching { captureFocusRequester.requestFocus() }
        }
    }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .gemiLightBorder(
                surfaceTarget = LightBorderSurfaceTarget.HOME_CARDS,
                cornerRadius = 18.dp
            )
            .testTag("settings_hardware_shortcuts_card"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.28f))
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
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.Bolt,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column {
                        Text(
                            text = "Hardware Keyboard & Quick Capture",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                        )
                        Text(
                            text = "Active combo: ${config.formattedComboLabel()} • DeX, Note 20 5G & IdeaTab keyboard",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Switch(
                    checked = config.enabled,
                    onCheckedChange = { enabled ->
                        HardwareShortcutManager.updateConfig(context, config.copy(enabled = enabled))
                        WakeWordVoiceService.syncMediaSessionFromPreferences(context)
                    },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("hardware_shortcut_enabled_switch")
                )
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                HardwareShortcutPreset.entries.forEach { preset ->
                    val isSelected = config.keyCode == preset.keyCode &&
                        config.requireCtrl == preset.requireCtrl &&
                        config.requireAlt == preset.requireAlt &&
                        config.requireShift == preset.requireShift &&
                        config.requireMeta == preset.requireMeta
                    FilterChip(
                        selected = isSelected,
                        onClick = {
                            isCapturingCombo = false
                            HardwareShortcutManager.applyPreset(context, preset)
                        },
                        label = {
                            Text(
                                text = preset.displayLabel,
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold)
                            )
                        },
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("hardware_shortcut_preset_${preset.name.lowercase(Locale.US)}")
                    )
                }
            }

            Surface(
                shape = RoundedCornerShape(12.dp),
                color = if (isCapturingCombo) {
                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                } else {
                    MaterialTheme.colorScheme.surface
                },
                border = BorderStroke(
                    width = if (isCapturingCombo) 1.5.dp else 1.dp,
                    color = if (isCapturingCombo) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.outlineVariant
                    }
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(captureFocusRequester)
                    .focusable()
                    .onPreviewKeyEvent { composeKeyEvent ->
                        if (!isCapturingCombo) return@onPreviewKeyEvent false
                        val nativeEvent = composeKeyEvent.nativeKeyEvent
                        if (composeKeyEvent.type == KeyEventType.KeyDown &&
                            nativeEvent.action == KeyEvent.ACTION_DOWN &&
                            !HardwareShortcutConfig.isModifierOnlyKey(nativeEvent.keyCode)
                        ) {
                            HardwareShortcutManager.updateConfig(
                                context,
                                config.copy(
                                    enabled = true,
                                    keyCode = nativeEvent.keyCode,
                                    requireCtrl = nativeEvent.isCtrlPressed,
                                    requireAlt = nativeEvent.isAltPressed,
                                    requireShift = nativeEvent.isShiftPressed,
                                    requireMeta = nativeEvent.isMetaPressed
                                )
                            )
                            isCapturingCombo = false
                            true
                        } else {
                            false
                        }
                    }
                    .testTag("hardware_shortcut_capture_box")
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
                            text = if (isCapturingCombo) {
                                "Press any key combo now..."
                            } else {
                                "Current In-App Shortcut: ${config.formattedComboLabel()}"
                            },
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold
                            ),
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.testTag("hardware_shortcut_combo_label")
                        )
                        if (!lastTriggered.isNullOrBlank()) {
                            Text(
                                text = "Last triggered: $lastTriggered",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    FilledTonalButton(
                        onClick = { isCapturingCombo = !isCapturingCombo },
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("hardware_shortcut_capture_button")
                    ) {
                        Text(if (isCapturingCombo) "Cancel" else "Capture Key")
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Background Media / Headset Button Trigger",
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                    )
                    Text(
                        text = "Play-compliant MediaSession listener triggers voice capture even when backgrounded",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = config.mediaButtonBackgroundEnabled,
                    onCheckedChange = { enabled ->
                        HardwareShortcutManager.updateConfig(
                            context,
                            config.copy(mediaButtonBackgroundEnabled = enabled)
                        )
                        WakeWordVoiceService.syncMediaSessionFromPreferences(context)
                    },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("hardware_shortcut_media_switch")
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "System Assist / Voice Key Launch (Search+A / Assistant Key)",
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                    )
                    Text(
                        text = "Responds to Android ACTION_ASSIST & hardware Voice Command keys safely",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = config.assistIntentEnabled,
                    onCheckedChange = { enabled ->
                        HardwareShortcutManager.updateConfig(
                            context,
                            config.copy(assistIntentEnabled = enabled)
                        )
                    },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("hardware_shortcut_assist_switch")
                )
            }
        }
    }
}

/**
 * #7 Listening Waveform Selection UI inside Settings allowing users to choose a visual style
 * (e.g., Pulse, Signal Line, Aurora, Harmonic Bars, Spectrum Dots, Tactical Sonar) for the
 * voice-activation indicator across the app.
 */
@Composable
fun WaveformThemeSettingsCard(
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    LaunchedEffect(context) {
        AppSettingsManager.ensureInitialized(context)
    }
    val selectedTheme by AppSettingsManager.listeningWaveformThemeState.collectAsStateWithLifecycle()
    val coroutineScope = rememberCoroutineScope()
    var previewRmsDb by remember { mutableFloatStateOf(4.6f) }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .gemiLightBorder(
                surfaceTarget = LightBorderSurfaceTarget.HOME_CARDS,
                cornerRadius = 18.dp
            )
            .testTag("settings_waveform_theme_card"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.30f))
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
                    Icon(
                        imageVector = Icons.Default.GraphicEq,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column {
                        Text(
                            text = "Listening Waveform",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                        )
                        Text(
                            text = "Visual style for the voice-activation indicator • Active: ${selectedTheme.displayLabel}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("settings_waveform_active_style_label")
                        )
                    }
                }
            }

            // Live interactive preview of the active voice-activation indicator style
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("settings_waveform_live_preview_box")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    VoiceWaveformVisualizer(
                        isListening = true,
                        audioRmsDb = previewRmsDb,
                        barCount = 18,
                        height = 34.dp,
                        themeOverride = selectedTheme,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("settings_waveform_live_preview_canvas")
                    )
                    FilledTonalButton(
                        onClick = {
                            coroutineScope.launch {
                                previewRmsDb = 9.4f
                                delay(450L)
                                previewRmsDb = 6.8f
                                delay(350L)
                                previewRmsDb = 4.6f
                            }
                        },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("settings_waveform_test_pulse_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Test Pulse", maxLines = 1)
                    }
                }
            }

            val renderOptionCard: @Composable (ListeningWaveformTheme, Modifier) -> Unit = { theme, cardMod ->
                val isSelected = selectedTheme == theme
                Surface(
                    onClick = {
                        AppSettingsManager.setListeningWaveformTheme(context, theme)
                    },
                    shape = RoundedCornerShape(14.dp),
                    color = if (isSelected) {
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.48f)
                    } else {
                        MaterialTheme.colorScheme.surface
                    },
                    border = BorderStroke(
                        width = if (isSelected) 1.6.dp else 1.dp,
                        color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
                    ),
                    modifier = cardMod
                        .defaultMinSize(minHeight = 56.dp)
                        .minimumInteractiveComponentSize()
                        .semantics(mergeDescendants = true) {
                            selected = isSelected
                            contentDescription = "${theme.displayLabel} listening waveform style, ${
                                if (isSelected) "selected" else "not selected"
                            }"
                        }
                        .testTag("waveform_theme_option_${theme.name.lowercase(Locale.US)}")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        VoiceWaveformVisualizer(
                            isListening = true,
                            audioRmsDb = if (isSelected) previewRmsDb.coerceAtLeast(6.2f) else 4.0f,
                            barCount = 12,
                            height = 28.dp,
                            themeOverride = theme,
                            modifier = Modifier.width(68.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = theme.displayLabel,
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (isSelected) {
                                    Icon(
                                        imageVector = Icons.Default.CheckCircle,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                            Text(
                                text = theme.description,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        RadioButton(
                            selected = isSelected,
                            onClick = null
                        )
                    }
                }
            }

            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val useTwoColumns = maxWidth >= 560.dp
                if (useTwoColumns) {
                    val rows = ListeningWaveformTheme.entries.chunked(2)
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        rows.forEach { pair ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                pair.forEach { theme ->
                                    renderOptionCard(theme, Modifier.weight(1f))
                                }
                                if (pair.size == 1) {
                                    Spacer(modifier = Modifier.weight(1f))
                                }
                            }
                        }
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        ListeningWaveformTheme.entries.forEach { theme ->
                            renderOptionCard(theme, Modifier.fillMaxWidth())
                        }
                    }
                }
            }
        }
    }
}

/**
 * #6 Adaptive Background Audio Buffer Sampling Card displaying live PCM frame stride & polling interval.
 */
@Composable
fun AdaptiveSamplingSettingsCard(
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    LaunchedEffect(context) {
        AppSettingsManager.ensureInitialized(context)
    }
    val selectedMode by AppSettingsManager.adaptiveSamplingModeState.collectAsStateWithLifecycle()
    val sensitivityThreshold by AppSettingsManager.adaptiveBackgroundSensitivityThresholdState.collectAsStateWithLifecycle()
    val smartBatterySaverEnabled by AppSettingsManager.smartBatterySaverEnabledState.collectAsStateWithLifecycle()
    val aggressiveSamplingEnabled by AppSettingsManager.aggressiveBackgroundSamplingEnabledState.collectAsStateWithLifecycle()
    val adaptivePaused by AppSettingsManager.adaptiveBackgroundSamplingPausedState.collectAsStateWithLifecycle()
    val softThresholdEnabled by AppSettingsManager.softPowerThresholdNotificationEnabledState.collectAsStateWithLifecycle()
    val softThresholdPct by AppSettingsManager.softPowerNotificationThresholdPctState.collectAsStateWithLifecycle()
    val batteryUiState by com.example.voice.BatterySaverMonitorWorker.batterySaverUiState.collectAsStateWithLifecycle()
    val liveStride by WakeWordVoiceService.activePcmAnalysisStride.collectAsStateWithLifecycle()
    val livePollingMs by WakeWordVoiceService.activeWakeWordPollingIntervalMs.collectAsStateWithLifecycle()
    val isAppInBackground by WakeWordVoiceService.isAppInBackground.collectAsStateWithLifecycle()
    val isScreenInteractive by WakeWordVoiceService.isDeviceScreenInteractive.collectAsStateWithLifecycle()
    val postureSummary = when {
        adaptivePaused && isAppInBackground -> "Background Paused"
        batteryUiState.isSmartBatterySaverThrottled -> "Smart Saver (<20%)"
        aggressiveSamplingEnabled && isAppInBackground -> "Aggressive Background"
        !isScreenInteractive -> "Screen-Off Saver"
        isAppInBackground -> "Background Throttled"
        else -> "Foreground Real-Time"
    }
    val effectiveRmsGate = WakeWordVoiceService.resolveEffectiveSpeechEnergyBoostThresholdRms(sensitivityThreshold)
    val sensitivityTradeoffLabel = when {
        sensitivityThreshold < 0.45f -> "Battery-First"
        sensitivityThreshold <= 0.72f -> "Balanced"
        else -> "High Responsiveness"
    }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .gemiLightBorder(
                surfaceTarget = LightBorderSurfaceTarget.HOME_CARDS,
                cornerRadius = 18.dp
            )
            .testTag("settings_adaptive_sampling_card"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.35f))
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
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.Tune,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.secondary
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column {
                        Text(
                            text = "Adaptive Background Wake Sampling",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                        )
                        Text(
                            text = "Posture: $postureSummary • Auto-boosts to 1/1 on voice energy",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("adaptive_sampling_posture_text")
                        )
                    }
                }
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer
                ) {
                    Text(
                        text = if (liveStride == Int.MAX_VALUE) "PAUSED • ${livePollingMs}ms" else "1/$liveStride • ${livePollingMs}ms",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold
                        ),
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                            .testTag("adaptive_sampling_telemetry_badge")
                    )
                }
            }

            AdaptiveSamplingMode.entries.forEach { mode ->
                val isSelected = selectedMode == mode
                Surface(
                    onClick = {
                        AppSettingsManager.setAdaptiveSamplingMode(context, mode)
                    },
                    shape = RoundedCornerShape(12.dp),
                    color = if (isSelected) {
                        MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.50f)
                    } else {
                        MaterialTheme.colorScheme.surface
                    },
                    border = BorderStroke(
                        width = if (isSelected) 1.5.dp else 1.dp,
                        color = if (isSelected) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.outlineVariant
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 52.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("adaptive_sampling_mode_${mode.name.lowercase(Locale.US)}")
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = mode.displayLabel,
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold)
                            )
                            Text(
                                text = "BG 1/${mode.backgroundStride} (${mode.backgroundPollingMs}ms)",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.secondary
                            )
                        }
                        Text(
                            text = mode.description,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

            // #2 Manual Adaptive Background Sensitivity Threshold Slider
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Background Sensitivity Threshold",
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = "${String.format(Locale.US, "%.2f", sensitivityThreshold)} ($sensitivityTradeoffLabel)",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold
                            ),
                            color = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.testTag("adaptive_sampling_sensitivity_value")
                        )
                    }
                    Text(
                        text = "Controls battery vs. wake responsiveness • Boosts at ${effectiveRmsGate.toInt()} RMS",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("adaptive_sampling_sensitivity_slider"),
                        contentAlignment = Alignment.Center
                    ) {
                        Slider(
                            value = sensitivityThreshold,
                            onValueChange = { updated ->
                                AppSettingsManager.setAdaptiveBackgroundSensitivityThreshold(context, updated)
                            },
                            valueRange = AppSettingsManager.MIN_ADAPTIVE_BACKGROUND_SENSITIVITY_THRESHOLD..AppSettingsManager.MAX_ADAPTIVE_BACKGROUND_SENSITIVITY_THRESHOLD,
                            modifier = Modifier
                                .fillMaxWidth()
                                .minimumInteractiveComponentSize()
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Max Battery (0.25)",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "Instant Wake (0.95)",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // #5 Smart Battery Saver (<20% extra throttling + UI Toast)
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = "Smart Battery Saver (<20%)",
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                        )
                        Text(
                            text = if (batteryUiState.isSmartBatterySaverThrottled) {
                                "Active at ${batteryUiState.batteryPercent}% — background sampling throttled to 1/8 @ 750ms"
                            } else {
                                "Further throttles background wake sampling below ${AppSettingsManager.SMART_BATTERY_SAVER_THRESHOLD_PCT}% battery (Battery: ${batteryUiState.batteryPercent}%)"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Switch(
                        checked = smartBatterySaverEnabled,
                        onCheckedChange = { enabled ->
                            AppSettingsManager.setSmartBatterySaverEnabled(context, enabled)
                            val updatedState = com.example.voice.BatterySaverMonitorWorker.evaluateAndApplyBatteryState(context)
                            val toastText = when {
                                enabled && updatedState.isSmartBatterySaverThrottled ->
                                    "Smart Battery Saver active (${updatedState.batteryPercent}% < 20%): background sampling throttled"
                                enabled ->
                                    "Smart Battery Saver enabled (auto-throttles below 20%)"
                                else ->
                                    "Smart Battery Saver disabled"
                            }
                            Toast.makeText(context, toastText, Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("adaptive_sampling_smart_battery_saver_switch")
                    )
                }
            }

            // #1B Soft Battery Threshold Notification Toggle & Limit
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Soft Power Consumption Notice",
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                            )
                            Text(
                                text = "Sends a silent soft notification when wake sampling exceeds ${String.format(Locale.US, "%.1f%%", softThresholdPct)} drain",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Switch(
                            checked = softThresholdEnabled,
                            onCheckedChange = { enabled ->
                                AppSettingsManager.setSoftPowerThresholdNotificationEnabled(context, enabled)
                                Toast.makeText(
                                    context,
                                    if (enabled) "Soft power alerts enabled (${String.format(Locale.US, "%.1f%%", softThresholdPct)})" else "Soft power alerts muted",
                                    Toast.LENGTH_SHORT
                                ).show()
                            },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("adaptive_sampling_soft_threshold_switch")
                        )
                    }
                    if (softThresholdEnabled) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("adaptive_sampling_soft_threshold_slider"),
                            contentAlignment = Alignment.Center
                        ) {
                            Slider(
                                value = softThresholdPct,
                                onValueChange = { pct ->
                                    AppSettingsManager.setSoftPowerNotificationThresholdPct(context, pct)
                                },
                                valueRange = AppSettingsManager.MIN_SOFT_POWER_NOTIFICATION_THRESHOLD_PCT..AppSettingsManager.MAX_SOFT_POWER_NOTIFICATION_THRESHOLD_PCT,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .minimumInteractiveComponentSize()
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * #8 Firestore Cloud Sync Card for Custom Wake Words and Keyword Dictionary Rules
 * using automatic timestamp merge on sign-in and edit.
 */
@Composable
fun WakeAndKeywordCloudSyncCard(
    onTriggerSyncNow: () -> Unit,
    modifier: Modifier = Modifier
) {
    val authState by GoogleAuthManager.authUiState.collectAsStateWithLifecycle()
    val syncStatus by WakeAndKeywordCloudSyncEngine.syncStatus.collectAsStateWithLifecycle()
    val isSignedIn = authState.currentUser != null
    val timeFormatter = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .gemiLightBorder(
                surfaceTarget = LightBorderSurfaceTarget.HOME_CARDS,
                cornerRadius = 18.dp
            )
            .testTag("settings_wake_keyword_cloud_sync_card"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.32f))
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
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = if (isSignedIn) Icons.Default.CloudDone else Icons.Default.CloudSync,
                        contentDescription = null,
                        tint = if (isSignedIn) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column {
                        Text(
                            text = "Wake Words & Keyword Dictionary Cloud Sync",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                        )
                        Text(
                            text = if (isSignedIn) {
                                "Signed in as ${authState.currentUser?.email ?: "Google User"} • Auto timestamp merge active"
                            } else {
                                "Sign in with Google in Side Panel to auto-sync across devices"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Text(
                        text = syncStatus.lastSyncSummary,
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = if (syncStatus.lastError != null) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.primary
                        },
                        modifier = Modifier.testTag("wake_keyword_sync_summary_text")
                    )
                    val stamp = if (syncStatus.lastSyncedAtMs > 0L) {
                        "Last merged: ${timeFormatter.format(Date(syncStatus.lastSyncedAtMs))} • "
                    } else {
                        ""
                    }
                    Text(
                        text = "${stamp}Wake words: ${syncStatus.syncedWakeWordCount} • Keyword rules: ${syncStatus.syncedKeywordRuleCount}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (!syncStatus.lastError.isNullOrBlank()) {
                        Text(
                            text = "Sync note: ${syncStatus.lastError}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }

            OutlinedButton(
                onClick = onTriggerSyncNow,
                enabled = !syncStatus.isSyncing,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .minimumInteractiveComponentSize()
                    .testTag("wake_keyword_sync_now_button")
            ) {
                Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (syncStatus.isSyncing) "Syncing Firestore..." else "Sync Wake Words & Dictionary Now",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)
                )
            }
        }
    }
}

/**
 * #5 Diagnostics Command History Card showing the last 20 voice commands executed,
 * with one-tap Re-trigger, Clear, and Copy/Share/Save-As in JSON, MD, TXT, DOC, and PDF.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DiagnosticsCommandHistory20Card(
    onRetriggerCommand: (CommandHistoryRecord) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    LaunchedEffect(context) {
        WakeAndCommandAnalyticsManager.ensureInitialized(context)
    }

    val recentCommands by WakeAndCommandAnalyticsManager.recent20Commands.collectAsStateWithLifecycle()
    var selectedFormatName by rememberSaveable { mutableStateOf(GemiReportFormat.JSON.name) }
    var lastRetriggerStatus by remember { mutableStateOf<String?>(null) }
    val selectedFormat = remember(selectedFormatName) {
        GemiReportFormat.entries.firstOrNull { it.name == selectedFormatName } ?: GemiReportFormat.JSON
    }
    val reportDoc = remember(recentCommands) {
        WakeAndCommandAnalyticsManager.buildCommandHistoryReportDocument(recentCommands)
    }
    val timeFormatter = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }

    val saveAsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument(selectedFormat.mimeType)
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val res = withContext(Dispatchers.IO) {
                    MultiFormatReportExporter.writeReportToUri(
                        context = context,
                        targetUri = uri,
                        format = selectedFormat,
                        document = reportDoc
                    )
                }
                MultiFormatReportExporter.showSaveResultToast(context, res)
            }
        }
    }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .gemiLightBorder(
                surfaceTarget = LightBorderSurfaceTarget.HOME_CARDS,
                cornerRadius = 18.dp
            )
            .testTag("diagnostics_command_history_20_card"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.30f))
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
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.History,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column {
                        Text(
                            text = "Command History (Last 20)",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                        )
                        Text(
                            text = "Re-trigger recent voice commands or export debug logs",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.primaryContainer
                ) {
                    Text(
                        text = "${recentCommands.size}/${WakeAndCommandAnalyticsManager.MAX_COMMAND_HISTORY_ENTRIES}",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold
                        ),
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                            .testTag("diagnostics_command_history_count_badge")
                    )
                }
            }

            // Format selector chips (.json, .md, .txt, .doc, .pdf)
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                GemiReportFormat.entries.forEach { fmt ->
                    FilterChip(
                        selected = selectedFormat == fmt,
                        onClick = { selectedFormatName = fmt.name },
                        label = { Text(".${fmt.extension}") },
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("cmd_history_format_${fmt.extension}")
                    )
                }
            }

            // Export Toolbar: Copy, Share, Save As, Clear
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilledTonalButton(
                    onClick = {
                        MultiFormatReportExporter.copyReportToClipboard(
                            context = context,
                            format = selectedFormat,
                            document = reportDoc
                        )
                    },
                    modifier = Modifier
                        .defaultMinSize(minWidth = 88.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("cmd_history_copy_button")
                ) {
                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Copy")
                }

                FilledTonalButton(
                    onClick = {
                        scope.launch {
                            val res = withContext(Dispatchers.IO) {
                                MultiFormatReportExporter.shareReportFile(
                                    context = context,
                                    fileNamePrefix = "gemi_command_history",
                                    format = selectedFormat,
                                    document = reportDoc,
                                    subject = "Gemi Last 20 Voice Commands (${selectedFormat.displayLabel})"
                                )
                            }
                            if (res.isFailure) {
                                Toast.makeText(
                                    context,
                                    "Share failed: ${res.exceptionOrNull()?.localizedMessage ?: "error"}",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    },
                    modifier = Modifier
                        .defaultMinSize(minWidth = 88.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("cmd_history_share_button")
                ) {
                    Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Share")
                }

                FilledTonalButton(
                    onClick = {
                        val suggested = MultiFormatReportExporter.buildSuggestedFileName(
                            prefix = "gemi_command_history",
                            format = selectedFormat
                        )
                        saveAsLauncher.launch(suggested)
                    },
                    modifier = Modifier
                        .defaultMinSize(minWidth = 100.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("cmd_history_save_as_button")
                ) {
                    Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Save .${selectedFormat.extension}")
                }

                OutlinedButton(
                    onClick = {
                        WakeAndCommandAnalyticsManager.clearRecentCommandHistory(context)
                        Toast.makeText(context, "Command history cleared", Toast.LENGTH_SHORT).show()
                    },
                    enabled = recentCommands.isNotEmpty(),
                    modifier = Modifier
                        .defaultMinSize(minWidth = 88.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("cmd_history_clear_button")
                ) {
                    Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Clear")
                }
            }

            if (!lastRetriggerStatus.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("cmd_history_retrigger_status_banner")
                ) {
                    Text(
                        text = lastRetriggerStatus ?: "",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            }

            if (recentCommands.isEmpty()) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("cmd_history_empty_state")
                ) {
                    Text(
                        text = "No voice commands recorded yet. Speak a wake command or route action to populate the 20-entry log.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            } else {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp)
                ) {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(8.dp)
                            .testTag("cmd_history_20_list"),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(
                            items = recentCommands,
                            key = { it.id }
                        ) { record ->
                            val statusColor = if (record.success) Color(0xFF10B981) else MaterialTheme.colorScheme.error
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                border = BorderStroke(1.dp, statusColor.copy(alpha = 0.25f)),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("cmd_history_row_${record.id}")
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = record.commandText,
                                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = buildString {
                                                append(record.actionSummary)
                                                if (record.routeOrTarget.isNotBlank()) {
                                                    append(" • ${record.routeOrTarget}")
                                                }
                                                append(" • ${timeFormatter.format(Date(record.timestampMs))}")
                                            },
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(8.dp))
                                    IconButton(
                                        onClick = {
                                            lastRetriggerStatus = "Re-triggered: ${record.commandText}"
                                            Toast.makeText(
                                                context,
                                                "Re-triggering \"${record.commandText}\"",
                                                Toast.LENGTH_SHORT
                                            ).show()
                                            onRetriggerCommand(record)
                                        },
                                        modifier = Modifier
                                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                            .minimumInteractiveComponentSize()
                                            .testTag("cmd_history_retrigger_${record.id}")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.PlayArrow,
                                            contentDescription = "Re-trigger ${record.commandText}",
                                            tint = MaterialTheme.colorScheme.primary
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

