package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import com.example.haptics.HapticLightPreferenceRepository
import com.example.haptics.HapticPatternPreset
import com.example.haptics.LightBorderSurfaceTarget
import com.example.haptics.LightColorChoice
import com.example.ui.components.gemiLightBorder

/**
 * Dedicated Settings sub-window for toggling and customizing general tactile UI elements
 * and configuring non-intrusive [Modifier.gemiLightBorder] illumination across Home,
 * Chat UI, Status Pills, Menus, and Navigation Drawers.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GeneralHapticElementsScreen(
    knownWakeWords: List<String>,
    onBack: () -> Unit
) {
    BackHandler(onBack = onBack)

    val context = LocalContext.current
    val view = LocalView.current
    val config by HapticLightPreferenceRepository.configState.collectAsState()
    val distinctWakeWords = remember(knownWakeWords) {
        (listOf("Hey Gemini", "Okay Gemini", "Gemini Assistant") + knownWakeWords)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinctBy { it.lowercase() }
    }

    LaunchedEffect(context) {
        HapticLightPreferenceRepository.ensureInitialized(context)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = stringResource(R.string.general_haptic_elements_title),
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = stringResource(R.string.general_haptic_elements_subtitle),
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
                            .testTag("general_haptic_elements_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.general_haptic_elements_back_cd)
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
                    .testTag("general_haptic_elements_list"),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // Card 1: General Light Borders Configuration across Home, Chat UI & Menus
                item(key = "light_borders_card") {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .gemiLightBorder(
                                surfaceTarget = LightBorderSurfaceTarget.HOME_CARDS,
                                cornerRadius = 18.dp
                            )
                            .testTag("general_haptic_light_borders_card"),
                        shape = RoundedCornerShape(18.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                        border = BorderStroke(
                            1.dp,
                            config.activeLightColor.color.copy(
                                alpha = if (config.lightBordersMasterEnabled) 0.65f else 0.25f
                            )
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
                                            text = "Light Borders Across Gemi UI",
                                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                                        )
                                        Text(
                                            text = "Zero-layout-shift glowing borders linked to your Haptic & Light color",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                                Switch(
                                    checked = config.lightBordersMasterEnabled,
                                    onCheckedChange = { enabled ->
                                        HapticLightPreferenceRepository.setLightBordersMasterEnabled(context, enabled)
                                        HapticFeedbackManager.triggerGeneralElement(
                                            context = context,
                                            element = GeneralHapticElement.BUTTONS_AND_PILLS,
                                            labelOverride = if (enabled) "Light Borders On" else "Light Borders Off",
                                            view = view
                                        )
                                    },
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .testTag("light_borders_master_switch")
                                )
                            }

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 48.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Pulse Borders During Voice Capture",
                                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold)
                                    )
                                    Text(
                                        text = "Gently animate Light Borders when LISTENING or DICTATING",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Switch(
                                    checked = config.lightBorderPulseOnVoice,
                                    onCheckedChange = { enabled ->
                                        HapticLightPreferenceRepository.setLightBorderPulseOnVoice(context, enabled)
                                    },
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .testTag("light_borders_voice_pulse_switch")
                                )
                            }

                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

                            LightBorderSurfaceTarget.entries.forEach { target ->
                                val targetEnabled = target.id in config.enabledLightBorderTargets
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .defaultMinSize(minHeight = 48.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = target.displayName,
                                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold)
                                        )
                                        Text(
                                            text = target.description,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Switch(
                                        checked = targetEnabled,
                                        enabled = config.lightBordersMasterEnabled,
                                        onCheckedChange = { enabled ->
                                            HapticLightPreferenceRepository.setLightBorderTargetEnabled(
                                                context = context,
                                                targetId = target.id,
                                                enabled = enabled
                                            )
                                        },
                                        modifier = Modifier
                                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                            .testTag("light_border_target_${target.id}")
                                    )
                                }
                            }
                        }
                    }
                }

                // Section Header for Individual General Haptic Elements
                item(key = "general_elements_header") {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Tune,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = "Individual UI & Voice Haptic Elements",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                        )
                    }
                }

                // Cards per GeneralHapticElement
                items(
                    items = GeneralHapticElement.entries,
                    key = { it.id }
                ) { element ->
                    val enabled = config.isGeneralElementEnabled(element)
                    val link = config.generalElementLinks[element.id]
                    val pattern = HapticPatternPreset.fromId(link?.patternId ?: element.defaultPatternId)
                    val color = LightColorChoice.fromId(link?.lightColorId ?: element.defaultLightColorId)
                    val linkedWake = link?.linkedWakeWord.orEmpty()

                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("general_haptic_element_card_${element.id}"),
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                        border = BorderStroke(
                            1.dp,
                            if (enabled) color.color.copy(alpha = 0.45f)
                            else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                        )
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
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
                                    Box(
                                        modifier = Modifier
                                            .size(12.dp)
                                            .clip(CircleShape)
                                            .background(color.color)
                                    )
                                    Column {
                                        Text(
                                            text = element.displayName,
                                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold)
                                        )
                                        Text(
                                            text = element.description,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                                Switch(
                                    checked = enabled,
                                    onCheckedChange = { next ->
                                        HapticLightPreferenceRepository.setGeneralElementEnabled(
                                            context = context,
                                            elementId = element.id,
                                            enabled = next
                                        )
                                    },
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .testTag("general_element_switch_${element.id}")
                                )
                            }

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                HapticPatternPreset.entries.forEach { preset ->
                                    FilterChip(
                                        selected = pattern.id == preset.id,
                                        onClick = {
                                            HapticLightPreferenceRepository.linkGeneralElement(
                                                context = context,
                                                elementId = element.id,
                                                patternId = preset.id,
                                                lightColorId = color.id,
                                                linkedWakeWord = linkedWake
                                            )
                                        },
                                        label = { Text(preset.displayName, style = MaterialTheme.typography.labelSmall) },
                                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                    )
                                }
                            }

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                LightColorChoice.entries.forEach { colorChoice ->
                                    FilterChip(
                                        selected = color.id == colorChoice.id,
                                        onClick = {
                                            HapticLightPreferenceRepository.linkGeneralElement(
                                                context = context,
                                                elementId = element.id,
                                                patternId = pattern.id,
                                                lightColorId = colorChoice.id,
                                                linkedWakeWord = linkedWake
                                            )
                                        },
                                        label = { Text(colorChoice.displayName, style = MaterialTheme.typography.labelSmall) },
                                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                    )
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    modifier = Modifier
                                        .weight(1f)
                                        .horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    distinctWakeWords.forEach { word ->
                                        val isLinked = linkedWake.equals(word, ignoreCase = true)
                                        FilterChip(
                                            selected = isLinked,
                                            onClick = {
                                                HapticLightPreferenceRepository.linkGeneralElement(
                                                    context = context,
                                                    elementId = element.id,
                                                    patternId = pattern.id,
                                                    lightColorId = color.id,
                                                    linkedWakeWord = if (isLinked) "" else word
                                                )
                                            },
                                            label = { Text(word, style = MaterialTheme.typography.labelSmall) },
                                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                        )
                                    }
                                }
                                TextButton(
                                    onClick = {
                                        HapticFeedbackManager.triggerGeneralElement(
                                            context = context,
                                            element = element,
                                            view = view
                                        )
                                    },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("general_element_test_${element.id}")
                                ) {
                                    Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Preview")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
