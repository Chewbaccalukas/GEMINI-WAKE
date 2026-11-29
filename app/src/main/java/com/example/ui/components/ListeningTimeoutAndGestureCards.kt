package com.example.ui.components

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorManager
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
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.haptics.LightBorderSurfaceTarget
import com.example.util.AppSettingsManager
import kotlin.math.roundToInt

/**
 * Settings card configuring 'Listening Timeout' (5-60 seconds) defining how long Gemi stays in
 * an active listening state after wake-word detection before reverting to idle mode.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ListeningTimeoutSettingsCard(
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    LaunchedEffect(context) {
        AppSettingsManager.ensureInitialized(context)
    }
    val timeoutSec by AppSettingsManager.postWakeListeningTimeoutSecState.collectAsStateWithLifecycle()

    Card(
        modifier = modifier
            .fillMaxWidth()
            .gemiLightBorder(
                surfaceTarget = LightBorderSurfaceTarget.HOME_CARDS,
                cornerRadius = 18.dp
            )
            .testTag("settings_listening_timeout_card"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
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
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Default.Timer,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Column {
                        Text(
                            text = "Listening Timeout",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                        )
                        Text(
                            text = "Duration to stay in active listening mode after wake-word detection before reverting to idle.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Spacer(modifier = Modifier.width(8.dp))
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier
                        .semantics(mergeDescendants = true) {}
                        .testTag("settings_listening_timeout_value_badge")
                ) {
                    Text(
                        text = "${timeoutSec}s",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("settings_listening_timeout_slider_touch_target"),
                contentAlignment = Alignment.Center
            ) {
                Slider(
                    value = timeoutSec.toFloat(),
                    onValueChange = { rawValue ->
                        AppSettingsManager.setPostWakeListeningTimeoutSec(
                            context = context,
                            seconds = rawValue.roundToInt()
                        )
                    },
                    valueRange = AppSettingsManager.MIN_POST_WAKE_LISTENING_TIMEOUT_SEC.toFloat()..
                        AppSettingsManager.MAX_POST_WAKE_LISTENING_TIMEOUT_SEC.toFloat(),
                    steps = (AppSettingsManager.MAX_POST_WAKE_LISTENING_TIMEOUT_SEC -
                        AppSettingsManager.MIN_POST_WAKE_LISTENING_TIMEOUT_SEC) - 1,
                    modifier = Modifier
                        .fillMaxWidth()
                        .minimumInteractiveComponentSize()
                        .semantics {
                            contentDescription = "Listening Timeout slider in seconds"
                            stateDescription = "$timeoutSec seconds"
                        }
                        .testTag("settings_listening_timeout_slider")
                )
            }

            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val isWide = maxWidth >= 560.dp
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(5, 15, 30, 45, 60).forEach { presetSec ->
                        val selected = timeoutSec == presetSec
                        FilterChip(
                            selected = selected,
                            onClick = {
                                AppSettingsManager.setPostWakeListeningTimeoutSec(context, presetSec)
                            },
                            leadingIcon = if (selected) {
                                {
                                    Icon(
                                        imageVector = Icons.Default.CheckCircle,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            } else null,
                            label = {
                                Text(
                                    text = if (isWide) "$presetSec sec" else "${presetSec}s",
                                    style = MaterialTheme.typography.labelMedium
                                )
                            },
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("settings_listening_timeout_chip_${presetSec}s")
                        )
                    }
                    OutlinedButton(
                        onClick = {
                            AppSettingsManager.setPostWakeListeningTimeoutSec(
                                context,
                                AppSettingsManager.DEFAULT_POST_WAKE_LISTENING_TIMEOUT_SEC
                            )
                        },
                        enabled = timeoutSec != AppSettingsManager.DEFAULT_POST_WAKE_LISTENING_TIMEOUT_SEC,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("settings_listening_timeout_reset_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Default (${AppSettingsManager.DEFAULT_POST_WAKE_LISTENING_TIMEOUT_SEC}s)")
                    }
                }
            }
        }
    }
}

/**
 * Settings card exposing the 'Gesture Control' toggle that lets users mute the assistant immediately
 * by covering the proximity sensor with their hand.
 */
@Composable
fun GestureControlSettingsCard(
    modifier: Modifier = Modifier,
    onGestureControlToggled: ((Boolean) -> Unit)? = null
) {
    val context = LocalContext.current
    LaunchedEffect(context) {
        AppSettingsManager.ensureInitialized(context)
    }
    val gestureControlEnabled by AppSettingsManager.proximityGestureMuteEnabledState.collectAsStateWithLifecycle()
    val hasProximitySensor = remember(context) {
        runCatching {
            val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
            sensorManager?.getDefaultSensor(Sensor.TYPE_PROXIMITY) != null
        }.getOrDefault(false)
    }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .gemiLightBorder(
                surfaceTarget = LightBorderSurfaceTarget.HOME_CARDS,
                cornerRadius = 18.dp
            )
            .testTag("settings_gesture_control_card"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
        ),
        border = BorderStroke(
            width = 1.dp,
            color = if (gestureControlEnabled) {
                MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
            } else {
                MaterialTheme.colorScheme.outlineVariant
            }
        )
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
                        imageVector = if (gestureControlEnabled) {
                            Icons.AutoMirrored.Filled.VolumeOff
                        } else {
                            Icons.AutoMirrored.Filled.VolumeUp
                        },
                        contentDescription = null,
                        tint = if (gestureControlEnabled) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                    Column {
                        Text(
                            text = "Gesture Control",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                        )
                        Text(
                            text = "Mute the assistant immediately by placing your hand over the proximity sensor.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Spacer(modifier = Modifier.width(8.dp))
                Switch(
                    checked = gestureControlEnabled,
                    onCheckedChange = { enabled ->
                        AppSettingsManager.setProximityGestureMuteEnabled(context, enabled)
                        onGestureControlToggled?.invoke(enabled)
                    },
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .semantics {
                            contentDescription = "Gesture Control proximity mute toggle"
                            stateDescription = if (gestureControlEnabled) "Enabled" else "Disabled"
                        }
                        .testTag("settings_gesture_control_switch")
                )
            }

            Surface(
                shape = RoundedCornerShape(12.dp),
                color = if (gestureControlEnabled) {
                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                } else {
                    MaterialTheme.colorScheme.surface
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("settings_gesture_control_status_chip")
            ) {
                Text(
                    text = when {
                        !hasProximitySensor && gestureControlEnabled ->
                            "Enabled — waiting for hardware proximity sensor (none detected on this device)"
                        gestureControlEnabled ->
                            "Active — cover the top proximity sensor with your hand to mute Gemini immediately"
                        hasProximitySensor ->
                            "Proximity sensor detected — toggle on to enable instant hand-over mute"
                        else ->
                            "Standby — no hardware proximity sensor reported on this device"
                    },
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                    color = if (gestureControlEnabled) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                )
            }
        }
    }
}
