package com.example.ui.components

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.model.ChatSession
import com.example.util.AppSettingsManager
import com.example.voice.AudioCommandSanitizer
import com.example.voice.AudioStateMediator
import com.example.voice.LocalKeywordSpotterEngine
import kotlin.math.roundToInt

/**
 * Interactive guided setup card helping users configure their first custom wake word
 * and link it to a target chat session.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FirstCustomWakeWordOnboardingCard(
    initialWakePhrase: String,
    availableChats: List<ChatSession>,
    onSaveFirstWakeSetup: (phrase: String, targetChatId: Long?) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val completed by AppSettingsManager.hasCompletedFirstWakeOnboarding.collectAsState()
    if (completed) return

    var phraseDraft by rememberSaveable(initialWakePhrase) {
        mutableStateOf(initialWakePhrase.ifBlank { "Hey Gemi" })
    }
    var selectedChatId by rememberSaveable {
        mutableStateOf(availableChats.firstOrNull()?.id)
    }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("first_custom_wake_onboarding_card"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.42f)
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.tertiary.copy(alpha = 0.55f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.AutoAwesome,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.tertiary
                )
                Column {
                    Text(
                        text = "Quick Setup: Map Your First Wake Word to a Chat",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                    )
                    Text(
                        text = "Choose a spoken wake phrase and optional target chat so Gemi opens it hands-free.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            OutlinedTextField(
                value = phraseDraft,
                onValueChange = { phraseDraft = it },
                label = { Text("Custom Wake Phrase") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("first_wake_onboarding_phrase_input")
            )

            if (availableChats.isNotEmpty()) {
                Text(
                    text = "Route Spoken Keyword To Chat:",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold)
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    availableChats.take(5).forEach { chat ->
                        FilterChip(
                            selected = selectedChatId == chat.id,
                            onClick = { selectedChatId = chat.id },
                            label = { Text(chat.title) },
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("first_wake_chat_chip_${chat.id}")
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = {
                        val clean = phraseDraft.trim().ifBlank { "Hey Gemi" }
                        onSaveFirstWakeSetup(clean, selectedChatId)
                        AppSettingsManager.setHasCompletedFirstWakeOnboarding(context, true)
                        AudioStateMediator.dispatchSyncedWakeWordHaptic(
                            context = context,
                            matchedPhrase = clean,
                            confidenceScore = 0.95f,
                            threshold = 0.75f
                        )
                        Toast.makeText(
                            context,
                            "Wake phrase \"$clean\" mapped and armed!",
                            Toast.LENGTH_SHORT
                        ).show()
                    },
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("complete_first_wake_onboarding_btn")
                ) {
                    Icon(Icons.Default.CheckCircle, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Save & Arm")
                }
                OutlinedButton(
                    onClick = {
                        AppSettingsManager.setHasCompletedFirstWakeOnboarding(context, true)
                    },
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("skip_first_wake_onboarding_btn")
                ) {
                    Text("Dismiss")
                }
            }
        }
    }
}

/**
 * Real-time Wake-Word Confidence Tester card displaying live [LocalKeywordSpotterEngine] confidence
 * telemetry and letting users test spoken/typed phrases with confidence-tiered haptic feedback.
 */
@Composable
fun LiveWakeWordConfidenceTesterCard(
    activeWakePhrase: String,
    currentSensitivityThreshold: Float,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val telemetry by LocalKeywordSpotterEngine.telemetryState.collectAsState()
    var testTranscript by rememberSaveable { mutableStateOf("") }
    var simulatedScore by remember { mutableStateOf<Float?>(null) }

    val displayedConfidence = simulatedScore ?: telemetry.combinedSpotterConfidence
    val effectiveThreshold = currentSensitivityThreshold.coerceIn(0.50f, 0.98f)
    val isConfirmed = displayedConfidence >= effectiveThreshold
    val isPartial = !isConfirmed && displayedConfidence >= (effectiveThreshold - 0.14f).coerceAtLeast(0.35f)

    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("live_wake_word_confidence_tester_card"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer
        ),
        border = BorderStroke(
            1.dp,
            when {
                isConfirmed -> MaterialTheme.colorScheme.primary
                isPartial -> MaterialTheme.colorScheme.tertiary
                else -> MaterialTheme.colorScheme.outlineVariant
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
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Default.RecordVoiceOver,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Column {
                        Text(
                            text = "Live Wake-Word Confidence Tester",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                        )
                        Text(
                            text = "Target: \"$activeWakePhrase\" • Threshold ${(effectiveThreshold * 100f).roundToInt()}%",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = when {
                        isConfirmed -> MaterialTheme.colorScheme.primaryContainer
                        isPartial -> MaterialTheme.colorScheme.tertiaryContainer
                        else -> MaterialTheme.colorScheme.surfaceVariant
                    }
                ) {
                    Text(
                        text = when {
                            isConfirmed -> "MATCH ${(displayedConfidence * 100f).roundToInt()}%"
                            isPartial -> "NEAR ${(displayedConfidence * 100f).roundToInt()}%"
                            else -> "${(displayedConfidence * 100f).roundToInt()}%"
                        },
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        modifier = Modifier
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                            .testTag("live_wake_tester_confidence_badge")
                    )
                }
            }

            LinearProgressIndicator(
                progress = { displayedConfidence.coerceIn(0f, 1f) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(8.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .testTag("live_wake_tester_progress_bar"),
                color = if (isConfirmed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.tertiary,
                trackColor = MaterialTheme.colorScheme.surfaceVariant
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = testTranscript,
                    onValueChange = { testTranscript = it },
                    placeholder = { Text("Try \"$activeWakePhrase\" or near-miss") },
                    singleLine = true,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("live_wake_tester_input")
                )
                FilledTonalButton(
                    onClick = {
                        val candidate = testTranscript.trim().ifBlank { activeWakePhrase }
                        val similarity = AudioCommandSanitizer.computePhraseSimilarity(
                            candidate.lowercase(),
                            activeWakePhrase.lowercase()
                        ).coerceIn(0f, 1f)
                        simulatedScore = similarity
                        AudioStateMediator.dispatchSyncedWakeWordHaptic(
                            context = context,
                            matchedPhrase = candidate,
                            confidenceScore = similarity,
                            threshold = effectiveThreshold
                        )
                    },
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("live_wake_tester_run_btn")
                ) {
                    Icon(Icons.Default.GraphicEq, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Test")
                }
            }
        }
    }
}
