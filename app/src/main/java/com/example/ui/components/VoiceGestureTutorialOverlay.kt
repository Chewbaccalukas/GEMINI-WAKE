package com.example.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Hearing
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.haptics.HapticFeedbackManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private data class VoiceGestureTutorialStep(
    val title: String,
    val badge: String,
    val icon: ImageVector,
    val summary: String,
    val gestures: List<Pair<String, String>>,
    val demoLabel: String,
    val demoFeedback: String
)

/**
 * Multi-step interactive Voice Gestures overlay shown automatically on first launch
 * and replayable any time from Settings. Responsively constrained for both Samsung Galaxy Note 20 5G
 * (`412dp`) and Lenovo IdeaTab Gen 2 tablets (`>= 600dp`).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VoiceGestureTutorialOverlay(
    onDismiss: () -> Unit,
    onComplete: () -> Unit,
    modifier: Modifier = Modifier
) {
    BackHandler { onDismiss() }

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var stepIndex by rememberSaveable { mutableIntStateOf(0) }
    var demoRmsDb by remember { mutableFloatStateOf(3.8f) }
    var demoFeedbackText by remember { mutableStateOf<String?>(null) }

    val steps = remember {
        listOf(
            VoiceGestureTutorialStep(
                title = "Hands-Free Wake Words",
                badge = "Step 1 of 4 • Wake Detection",
                icon = Icons.Default.Hearing,
                summary = "Start a conversation or switch focus from anywhere without touching the screen.",
                gestures = listOf(
                    "\"Hey Gemi\"" to "Wakes the assistant and opens your active chat",
                    "\"Hey Nebula\" / Custom" to "Routes straight to a bound conversation thread"
                ),
                demoLabel = "Try Wake Pulse",
                demoFeedback = "Wake pulse simulated — waveform & tactile feedback respond live!"
            ),
            VoiceGestureTutorialStep(
                title = "Voice Shortcuts & Auto-Dictate",
                badge = "Step 2 of 4 • Chat Shortcuts",
                icon = Icons.Default.RecordVoiceOver,
                summary = "Assign custom voice shortcuts to specific chat threads in Settings → Diagnostics → Voice Gestures.",
                gestures = listOf(
                    "\"Hey Gemi, [Your Shortcut]\"" to "Jumps to the linked chat and opens live dictation right away",
                    "Follow-up query" to "Speak immediately or pause cleanly to review your draft"
                ),
                demoLabel = "Simulate Chat Shortcut",
                demoFeedback = "Chat shortcut simulated — switches thread and focuses voice input!"
            ),
            VoiceGestureTutorialStep(
                title = "Live In-Chat Voice Controls",
                badge = "Step 3 of 4 • Gestures",
                icon = Icons.Default.Mic,
                summary = "Control message dictation, submission, and privacy hands-free while chatting.",
                gestures = listOf(
                    "\"Dictate\" / \"Send\"" to "Capture and dispatch voice messages without tapping",
                    "Wave over sensor" to "Quick proximity wave mutes listening or interrupts speech"
                ),
                demoLabel = "Test Tactile Feedback",
                demoFeedback = "Haptic pulse triggered for voice command confirmation!"
            ),
            VoiceGestureTutorialStep(
                title = "Offline Mode & Battery Saver",
                badge = "Step 4 of 4 • Smart Control",
                icon = Icons.Default.WifiOff,
                summary = "Keep local keyword detection active even offline, and protect battery life automatically.",
                gestures = listOf(
                    "Offline Processing" to "Local keyword spotting continues even without Gemini network access",
                    "Battery Threshold" to "Throttles background sync automatically below your configured %"
                ),
                demoLabel = "Test Waveform Theme",
                demoFeedback = "You can replay this guide anytime from Settings → Voice Gestures Tutorial."
            )
        )
    }

    val safeStepIndex = stepIndex.coerceIn(0, steps.lastIndex)
    val currentStep = steps[safeStepIndex]
    val isLastStep = safeStepIndex == steps.lastIndex

    LaunchedEffect(safeStepIndex) {
        demoFeedbackText = null
        demoRmsDb = 4.2f
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.68f))
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(horizontal = 16.dp, vertical = 16.dp)
            .testTag("voice_gesture_tutorial_overlay"),
        contentAlignment = Alignment.Center
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 560.dp),
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow
            ),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
            elevation = CardDefaults.cardElevation(defaultElevation = 8.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.primaryContainer
                    ) {
                        Text(
                            text = currentStep.badge,
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("tutorial_close_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = stringResource(R.string.voice_tutorial_skip_button)
                        )
                    }
                }

                AnimatedContent(
                    targetState = currentStep,
                    transitionSpec = { fadeIn() togetherWith fadeOut() },
                    label = "voice_gesture_tutorial_step"
                ) { step ->
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = step.icon,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(26.dp)
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = step.title,
                                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = step.summary,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        // Interactive live waveform + Try Demo action
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    VoiceWaveformVisualizer(
                                        isListening = true,
                                        audioRmsDb = demoRmsDb,
                                        barCount = 16,
                                        height = 36.dp,
                                        modifier = Modifier.weight(1f)
                                    )
                                    FilledTonalButton(
                                        onClick = {
                                            HapticFeedbackManager.dispatchDualLayer(
                                                context = context,
                                                pattern = com.example.haptics.HapticPatternPreset.SOFT_BREATH,
                                                lightColor = com.example.haptics.LightColorChoice.EMERALD_GLOW,
                                                constantKind = com.example.haptics.HapticConstantKind.CONFIRM,
                                                triggerLabel = "VoiceTutorialDemo",
                                                isPreview = true
                                            )
                                            demoFeedbackText = step.demoFeedback
                                            scope.launch {
                                                demoRmsDb = 9.5f
                                                delay(380L)
                                                demoRmsDb = 6.9f
                                                delay(320L)
                                                demoRmsDb = 4.2f
                                            }
                                        },
                                        modifier = Modifier
                                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                            .minimumInteractiveComponentSize()
                                            .testTag("tutorial_try_demo_button")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.PlayArrow,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text(step.demoLabel)
                                    }
                                }
                                if (!demoFeedbackText.isNullOrBlank()) {
                                    Text(
                                        text = demoFeedbackText!!,
                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.testTag("tutorial_demo_feedback_text")
                                    )
                                }
                            }
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            step.gestures.forEach { (phrase, desc) ->
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainer,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.GraphicEq,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = phrase,
                                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                                color = MaterialTheme.colorScheme.onSurface
                                            )
                                            Text(
                                                text = desc,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // Progress Dots
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    steps.indices.forEach { idx ->
                        val active = idx == safeStepIndex
                        Box(
                            modifier = Modifier
                                .padding(horizontal = 4.dp)
                                .height(8.dp)
                                .width(if (active) 24.dp else 8.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .background(
                                    if (active) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.outlineVariant
                                )
                        )
                    }
                }

                // Navigation Footer (>= 48.dp interactive targets)
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("tutorial_skip_button")
                    ) {
                        Text(stringResource(R.string.voice_tutorial_skip_button))
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (safeStepIndex > 0) {
                            OutlinedButton(
                                onClick = { stepIndex = (safeStepIndex - 1).coerceAtLeast(0) },
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("tutorial_back_button")
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Back")
                            }
                        }

                        Button(
                            onClick = {
                                if (isLastStep) {
                                    onComplete()
                                } else {
                                    stepIndex = (safeStepIndex + 1).coerceAtMost(steps.lastIndex)
                                }
                            },
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("tutorial_next_button")
                        ) {
                            if (isLastStep) {
                                Icon(
                                    imageVector = Icons.Default.CheckCircle,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.voice_tutorial_finish_button))
                            } else {
                                Text(stringResource(R.string.voice_tutorial_next_button))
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
            }
        }
    }
}
