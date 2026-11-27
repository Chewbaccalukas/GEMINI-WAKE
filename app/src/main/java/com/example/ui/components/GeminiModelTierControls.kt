package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.util.AppSettingsManager
import com.example.util.GeminiModelTier
import com.example.util.GeminiProcessingMode

private fun iconForModelTier(tier: GeminiModelTier): ImageVector {
    return when (tier) {
        GeminiModelTier.STANDARD -> Icons.Default.AutoAwesome
        GeminiModelTier.HIGH_THINKING -> Icons.Default.Psychology
        GeminiModelTier.LOW_LATENCY -> Icons.Default.Bolt
    }
}

private fun iconForProcessingMode(mode: GeminiProcessingMode): ImageVector {
    return when (mode) {
        GeminiProcessingMode.ONLINE -> Icons.Default.CloudDone
        GeminiProcessingMode.OFFLINE -> Icons.Default.Memory
    }
}

/**
 * Tactile mutually-exclusive segmented toggle for switching rapidly between:
 * - [GeminiProcessingMode.ONLINE] (Cloud Gemini models, live grounding, Workspace & Orion speech)
 * - [GeminiProcessingMode.OFFLINE] (Strict zero-network on-device local processing)
 *
 * Ensures minimum 48.dp touch targets for full accessibility on Galaxy Note 20 5G & IdeaTab Gen 2.
 */
@Composable
fun GeminiProcessingModeQuickToggle(
    selectedMode: GeminiProcessingMode,
    onSelectMode: (GeminiProcessingMode) -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    testTagPrefix: String = "settings"
) {
    val onlineCd = stringResource(R.string.gemini_processing_mode_switch_online_cd)
    val offlineCd = stringResource(R.string.gemini_processing_mode_switch_offline_cd)

    Surface(
        shape = RoundedCornerShape(999.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        border = BorderStroke(
            width = 1.dp,
            color = if (selectedMode == GeminiProcessingMode.OFFLINE) {
                MaterialTheme.colorScheme.tertiary.copy(alpha = 0.55f)
            } else {
                MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
            }
        ),
        modifier = modifier.testTag("${testTagPrefix}_processing_mode_toggle")
    ) {
        Row(
            modifier = Modifier.padding(3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            GeminiProcessingMode.entries.forEach { mode ->
                val isSelected = mode == selectedMode
                val segmentBg = when {
                    isSelected && mode == GeminiProcessingMode.OFFLINE -> MaterialTheme.colorScheme.tertiaryContainer
                    isSelected -> MaterialTheme.colorScheme.primaryContainer
                    else -> MaterialTheme.colorScheme.surfaceContainerHighest
                }
                val segmentFg = when {
                    isSelected && mode == GeminiProcessingMode.OFFLINE -> MaterialTheme.colorScheme.onTertiaryContainer
                    isSelected -> MaterialTheme.colorScheme.onPrimaryContainer
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                }
                val tagSuffix = if (mode == GeminiProcessingMode.ONLINE) "online" else "offline"
                val accessibilityDesc = if (mode == GeminiProcessingMode.ONLINE) onlineCd else offlineCd

                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = segmentBg,
                    modifier = Modifier
                        .then(if (compact) Modifier else Modifier.weight(1f))
                        .defaultMinSize(minWidth = if (compact) 74.dp else 112.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .clip(RoundedCornerShape(999.dp))
                        .clickable(role = Role.RadioButton) { onSelectMode(mode) }
                        .semantics(mergeDescendants = true) {
                            selected = isSelected
                            contentDescription = accessibilityDesc
                        }
                        .testTag("${testTagPrefix}_processing_mode_${tagSuffix}_button")
                ) {
                    Row(
                        modifier = Modifier.padding(
                            horizontal = if (compact) 10.dp else 14.dp,
                            vertical = 8.dp
                        ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Icon(
                            imageVector = iconForProcessingMode(mode),
                            contentDescription = null,
                            tint = segmentFg,
                            modifier = Modifier.size(if (compact) 15.dp else 18.dp)
                        )
                        Spacer(modifier = Modifier.width(5.dp))
                        Text(
                            text = if (compact) mode.shortLabel else "${mode.shortLabel} (${mode.statusBadge})",
                            style = (if (compact) {
                                MaterialTheme.typography.labelMedium
                            } else {
                                MaterialTheme.typography.labelLarge
                            }).copy(
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                            ),
                            color = segmentFg,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

/**
 * Full-width Settings card containing a quick-access Online/Offline processing mode toggle plus
 * a mutually exclusive Drop-Down Menu and quick-select chips for selecting between:
 * - "Gemini 3.8 Flash" ([GeminiModelTier.STANDARD] -> `gemini-3.8-flash`)
 * - "Gemini 4 Argon" ([GeminiModelTier.HIGH_THINKING] -> `gemini-4-argon`)
 * - "Gemini 3.5 Flash-Lite" ([GeminiModelTier.LOW_LATENCY] -> `gemini-3.5-flash-lite`)
 */
@Composable
fun GeminiModelTierSettingsCard(
    selectedTier: GeminiModelTier,
    onSelectTier: (GeminiModelTier) -> Unit,
    modifier: Modifier = Modifier,
    testTagPrefix: String = "settings",
    selectedProcessingMode: GeminiProcessingMode? = null,
    onSelectProcessingMode: ((GeminiProcessingMode) -> Unit)? = null
) {
    val context = LocalContext.current
    val globalProcessingMode by AppSettingsManager.geminiProcessingMode.collectAsState()
    val effectiveProcessingMode = selectedProcessingMode ?: globalProcessingMode
    val handleSelectProcessingMode: (GeminiProcessingMode) -> Unit = { mode ->
        if (onSelectProcessingMode != null) {
            onSelectProcessingMode(mode)
        } else {
            AppSettingsManager.setGeminiProcessingMode(context, mode)
        }
    }

    var dropdownExpanded by remember { mutableStateOf(false) }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("${testTagPrefix}_gemini_model_tier_card"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ),
        border = BorderStroke(
            1.dp,
            if (effectiveProcessingMode == GeminiProcessingMode.OFFLINE) {
                MaterialTheme.colorScheme.tertiary.copy(alpha = 0.45f)
            } else {
                MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
            }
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
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = iconForModelTier(selectedTier),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Column {
                        Text(
                            text = "Gemini Model Configuration",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                        )
                        Text(
                            text = "Mutually exclusive processing mode, intelligence & latency tier",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = if (effectiveProcessingMode == GeminiProcessingMode.OFFLINE) {
                        MaterialTheme.colorScheme.tertiaryContainer
                    } else {
                        MaterialTheme.colorScheme.primaryContainer
                    },
                    modifier = Modifier.testTag("${testTagPrefix}_active_gemini_model_badge")
                ) {
                    Text(
                        text = if (effectiveProcessingMode == GeminiProcessingMode.OFFLINE) {
                            "offline • ${selectedTier.shortBadge}"
                        } else {
                            selectedTier.modelName
                        },
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = if (effectiveProcessingMode == GeminiProcessingMode.OFFLINE) {
                            MaterialTheme.colorScheme.onTertiaryContainer
                        } else {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        },
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }

            // Quick-Access Online / Offline Processing Mode Toggle
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.gemini_processing_mode_title),
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = effectiveProcessingMode.displayLabel,
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = if (effectiveProcessingMode == GeminiProcessingMode.OFFLINE) {
                            MaterialTheme.colorScheme.tertiary
                        } else {
                            MaterialTheme.colorScheme.primary
                        },
                        modifier = Modifier.testTag("${testTagPrefix}_processing_mode_status_label")
                    )
                }

                GeminiProcessingModeQuickToggle(
                    selectedMode = effectiveProcessingMode,
                    onSelectMode = handleSelectProcessingMode,
                    compact = false,
                    testTagPrefix = testTagPrefix,
                    modifier = Modifier.fillMaxWidth()
                )

                Text(
                    text = if (effectiveProcessingMode == GeminiProcessingMode.OFFLINE) {
                        stringResource(R.string.gemini_processing_mode_offline_desc)
                    } else {
                        stringResource(R.string.gemini_processing_mode_online_desc)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

            // Mutually Exclusive Drop-Down Menu Selector
            Box(modifier = Modifier.fillMaxWidth()) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .clickable { dropdownExpanded = !dropdownExpanded }
                        .testTag("${testTagPrefix}_model_tier_dropdown_button")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = iconForModelTier(selectedTier),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp)
                            )
                            Column {
                                Text(
                                    text = selectedTier.displayLabel,
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "${selectedTier.shortBadge} • Active model: ${selectedTier.modelName}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Icon(
                            imageVector = Icons.Default.KeyboardArrowDown,
                            contentDescription = "Select Gemini Model Tier",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.rotate(if (dropdownExpanded) 180f else 0f)
                        )
                    }
                }

                DropdownMenu(
                    expanded = dropdownExpanded,
                    onDismissRequest = { dropdownExpanded = false },
                    modifier = Modifier
                        .fillMaxWidth(0.92f)
                        .testTag("${testTagPrefix}_model_tier_dropdown_menu")
                ) {
                    GeminiModelTier.entries.forEach { tier ->
                        val isSelected = tier == selectedTier
                        DropdownMenuItem(
                            text = {
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text(
                                            text = tier.displayLabel,
                                            style = MaterialTheme.typography.bodyMedium.copy(
                                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.SemiBold
                                            )
                                        )
                                        Surface(
                                            shape = RoundedCornerShape(6.dp),
                                            color = MaterialTheme.colorScheme.secondaryContainer
                                        ) {
                                            Text(
                                                text = tier.modelName,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                            )
                                        }
                                    }
                                    Text(
                                        text = tier.description,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = iconForModelTier(tier),
                                    contentDescription = null,
                                    tint = if (isSelected) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                )
                            },
                            trailingIcon = {
                                if (isSelected) {
                                    Icon(
                                        imageVector = Icons.Default.Check,
                                        contentDescription = "Selected",
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                }
                            },
                            onClick = {
                                dropdownExpanded = false
                                onSelectTier(tier)
                            },
                            modifier = Modifier.testTag("${testTagPrefix}_model_tier_dropdown_item_${tier.name}")
                        )
                    }
                }
            }

            // Mutually Exclusive Quick-Select Chips
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                GeminiModelTier.entries.forEach { tier ->
                    val isSelected = tier == selectedTier
                    FilterChip(
                        selected = isSelected,
                        onClick = { onSelectTier(tier) },
                        label = {
                            Text(
                                text = tier.shortBadge,
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = iconForModelTier(tier),
                                contentDescription = null,
                                modifier = Modifier.size(14.dp)
                            )
                        },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("${testTagPrefix}_model_tier_chip_${tier.name}")
                    )
                }
            }
        }
    }
}

/**
 * Adaptive top header bar for the Home Screen providing:
 * 1. Quick-access **Online / Offline** Gemini model processing mode segmented toggle
 * 2. Mutually-exclusive Gemini model tier selector ("Gemini 3.8 Flash", "Gemini 4 Argon", "Gemini 3.5 Flash-Lite")
 *
 * Scales effortlessly from compact handhelds (Galaxy Note 20 5G, 412dp) to wide tablets (Lenovo IdeaTab Gen 2).
 */
@Composable
fun HomeGeminiModelTierDropdownBar(
    selectedTier: GeminiModelTier,
    onSelectTier: (GeminiModelTier) -> Unit,
    modifier: Modifier = Modifier,
    selectedProcessingMode: GeminiProcessingMode? = null,
    onSelectProcessingMode: ((GeminiProcessingMode) -> Unit)? = null
) {
    val context = LocalContext.current
    val globalProcessingMode by AppSettingsManager.geminiProcessingMode.collectAsState()
    val effectiveProcessingMode = selectedProcessingMode ?: globalProcessingMode
    val handleSelectProcessingMode: (GeminiProcessingMode) -> Unit = { mode ->
        if (onSelectProcessingMode != null) {
            onSelectProcessingMode(mode)
        } else {
            AppSettingsManager.setGeminiProcessingMode(context, mode)
        }
    }

    var expanded by remember { mutableStateOf(false) }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        modifier = modifier
            .fillMaxWidth()
            .testTag("home_gemini_model_tier_bar")
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val isWideLayout = maxWidth >= 560.dp

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                GeminiProcessingModeQuickToggle(
                    selectedMode = effectiveProcessingMode,
                    onSelectMode = handleSelectProcessingMode,
                    compact = true,
                    testTagPrefix = "home"
                )

                Spacer(modifier = Modifier.weight(1f))

                Box(modifier = Modifier.weight(if (isWideLayout) 0.55f else 1f, fill = false)) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.75f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)),
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .clip(RoundedCornerShape(999.dp))
                            .clickable { expanded = !expanded }
                            .testTag("home_model_tier_dropdown_button")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = iconForModelTier(selectedTier),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = if (isWideLayout) {
                                    "${selectedTier.displayLabel} (${selectedTier.modelName})"
                                } else {
                                    selectedTier.shortBadge
                                },
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Icon(
                                imageVector = Icons.Default.KeyboardArrowDown,
                                contentDescription = "Change Gemini Model Tier",
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier
                                    .size(16.dp)
                                    .rotate(if (expanded) 180f else 0f)
                            )
                        }
                    }

                    DropdownMenu(
                        expanded = expanded,
                        onDismissRequest = { expanded = false },
                        modifier = Modifier.testTag("home_model_tier_dropdown_menu")
                    ) {
                        GeminiModelTier.entries.forEach { tier ->
                            val isSelected = tier == selectedTier
                            DropdownMenuItem(
                                text = {
                                    Column {
                                        Text(
                                            text = tier.displayLabel,
                                            style = MaterialTheme.typography.bodySmall.copy(
                                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                                            )
                                        )
                                        Text(
                                            text = "${tier.shortBadge} • ${tier.modelName}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = iconForModelTier(tier),
                                        contentDescription = null,
                                        tint = if (isSelected) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                        modifier = Modifier.size(18.dp)
                                    )
                                },
                                trailingIcon = {
                                    if (isSelected) {
                                        Icon(
                                            imageVector = Icons.Default.Check,
                                            contentDescription = "Selected",
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                },
                                onClick = {
                                    expanded = false
                                    onSelectTier(tier)
                                },
                                modifier = Modifier.testTag("home_model_tier_dropdown_item_${tier.name}")
                            )
                        }
                    }
                }
            }
        }
    }
}
