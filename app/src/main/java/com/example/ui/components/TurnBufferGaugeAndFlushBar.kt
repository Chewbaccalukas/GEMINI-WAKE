package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.cache.BufferMetrics
import com.example.cache.ChatMemoryBufferManager
import com.example.util.AppSettingsManager
import kotlin.math.roundToInt

/**
 * Compact, responsive Turn-Buffer & One-Tap Flush RAM Gauge designed for Samsung Galaxy Note 20 5G
 * (`412x915dp`) and Lenovo Idea Tab Gen 2 (`800x1280dp`).
 *
 * Displays live turn telemetry (`"X / <Ceiling> turns • Floor 50 | High 80"`), a visual watermark
 * fill bar, pinned turn count badge, and an accessible `>= 48.dp` **Flush RAM** button.
 */
@Composable
fun TurnBufferGaugeAndFlushBar(
    metrics: BufferMetrics,
    onFlushRamBuffer: () -> Unit,
    modifier: Modifier = Modifier,
    tagPrefix: String = "chat",
    configuredCeilingOverride: Int? = null,
    onOpenBufferDialog: (() -> Unit)? = null
) {
    val ceiling = (configuredCeilingOverride ?: metrics.maxBufferTurns)
        .coerceIn(ChatMemoryBufferManager.MIN_BUFFER_TURNS, ChatMemoryBufferManager.MAX_BUFFER_TURNS)
    val lowFloor = ChatMemoryBufferManager.resolveLowWatermarkForCeiling(ceiling)
    val highTrigger = ChatMemoryBufferManager.resolveHighWatermarkForCeiling(ceiling)
    val activeTurns = maxOf(metrics.activeTurnCount, metrics.bufferedUserTurnsCount)
    val fillFraction = (activeTurns.toFloat() / ceiling.toFloat()).coerceIn(0f, 1f)

    val statusColor = when {
        activeTurns >= highTrigger -> MaterialTheme.colorScheme.tertiary
        activeTurns >= lowFloor -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.secondary
    }

    val statusText = stringResource(
        R.string.turn_buffer_status_format,
        activeTurns,
        ceiling,
        lowFloor,
        highTrigger
    )
    val flushDesc = stringResource(R.string.turn_buffer_flush_content_desc)

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("${tagPrefix}_turn_buffer_bar"),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.48f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.22f))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .then(
                        if (onOpenBufferDialog != null) {
                            Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable(onClick = onOpenBufferDialog)
                                .padding(vertical = 2.dp)
                        } else {
                            Modifier.padding(vertical = 2.dp)
                        }
                    ),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Memory,
                        contentDescription = null,
                        tint = statusColor,
                        modifier = Modifier.size(15.dp)
                    )
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 11.sp
                        ),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("${tagPrefix}_turn_buffer_status_text")
                    )
                    if (metrics.pinnedTurnsCount > 0) {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.primaryContainer,
                            modifier = Modifier.testTag("${tagPrefix}_turn_buffer_pinned_badge")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.PushPin,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(10.dp)
                                )
                                Text(
                                    text = stringResource(R.string.turn_buffer_pinned_count_badge, metrics.pinnedTurnsCount),
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontSize = 9.sp,
                                        fontWeight = FontWeight.SemiBold
                                    ),
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }

                // Watermark progress bar with Floor (50) and High (80) reference ticks
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(3.dp))
                        .background(MaterialTheme.colorScheme.surface)
                        .testTag("${tagPrefix}_turn_buffer_progress_track")
                ) {
                    if (fillFraction > 0f) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(fillFraction.coerceAtLeast(0.03f))
                                .fillMaxHeight()
                                .background(statusColor)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.width(8.dp))

            FilledTonalButton(
                onClick = onFlushRamBuffer,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                ),
                modifier = Modifier
                    .testTag("${tagPrefix}_flush_ram_buffer_button")
                    .minimumInteractiveComponentSize()
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .semantics { contentDescription = flushDesc }
            ) {
                Icon(
                    imageVector = Icons.Default.DeleteSweep,
                    contentDescription = null,
                    modifier = Modifier.size(15.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = stringResource(R.string.turn_buffer_flush_button),
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                    maxLines = 1
                )
            }
        }
    }
}

/**
 * Shared 15..100 Turn Buffer Ceiling selector with Preset Chips (`15, 50, 80, 100`) and continuous
 * Material 3 Slider, guaranteeing `>= 48.dp` interactive touch targets across phone and tablet.
 */
@Composable
fun BufferCeilingSelectorControls(
    selectedCeiling: Int,
    onSelectCeiling: (Int) -> Unit,
    modifier: Modifier = Modifier,
    tagPrefix: String = "settings"
) {
    val clampedCeiling = selectedCeiling.coerceIn(
        ChatMemoryBufferManager.MIN_BUFFER_TURNS,
        ChatMemoryBufferManager.MAX_BUFFER_TURNS
    )

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            text = stringResource(R.string.settings_ram_ceiling_slider_label, clampedCeiling),
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.testTag("${tagPrefix}_buffer_ceiling_label")
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            AppSettingsManager.PRESET_BUFFER_TURN_LIMITS.forEach { preset ->
                FilterChip(
                    selected = clampedCeiling == preset,
                    onClick = { onSelectCeiling(preset) },
                    label = {
                        Text(
                            text = "$preset",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold)
                        )
                    },
                    modifier = Modifier
                        .testTag("${tagPrefix}_buffer_ceiling_chip_$preset")
                        .minimumInteractiveComponentSize()
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                )
            }
        }

        Slider(
            value = clampedCeiling.toFloat(),
            onValueChange = { raw ->
                val stepped = raw.roundToInt().coerceIn(
                    ChatMemoryBufferManager.MIN_BUFFER_TURNS,
                    ChatMemoryBufferManager.MAX_BUFFER_TURNS
                )
                if (stepped != clampedCeiling) {
                    onSelectCeiling(stepped)
                }
            },
            valueRange = ChatMemoryBufferManager.MIN_BUFFER_TURNS.toFloat()..ChatMemoryBufferManager.MAX_BUFFER_TURNS.toFloat(),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("${tagPrefix}_buffer_ceiling_slider")
                .minimumInteractiveComponentSize()
                .defaultMinSize(minHeight = 48.dp)
                .semantics {
                    contentDescription = "Active Turn Buffer Ceiling Slider ($clampedCeiling turns)"
                }
        )
    }
}
