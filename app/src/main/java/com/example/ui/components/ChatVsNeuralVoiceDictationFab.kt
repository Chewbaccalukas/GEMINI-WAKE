package com.example.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.haptics.GeneralHapticElement
import com.example.haptics.HapticFeedbackManager

/**
 * Accessible Floating Action Button (FAB) allowing quick switching between **Standard Chat Mode**
 * and **Continuous 'Neural Voice' Dictation Mode** with dual-layer haptic feedback.
 *
 * Meets Material 3 & TalkBack accessibility standards (`>= 48.dp` touch target, dynamic
 * `contentDescription` + `stateDescription`, and M3 ripple feedback).
 */
@Composable
fun ChatVsNeuralVoiceDictationFab(
    isContinuousNeuralDictationActive: Boolean,
    onToggleMode: () -> Unit,
    modifier: Modifier = Modifier,
    compactMode: Boolean = false,
    testTag: String = "chat_neural_voice_dictation_fab"
) {
    val context = LocalContext.current
    val hapticFeedback = LocalHapticFeedback.current
    val view = LocalView.current

    val containerColor by animateColorAsState(
        targetValue = if (isContinuousNeuralDictationActive) {
            MaterialTheme.colorScheme.tertiaryContainer
        } else {
            MaterialTheme.colorScheme.primaryContainer
        },
        animationSpec = tween(durationMillis = 220),
        label = "neural_voice_fab_container"
    )
    val contentColor by animateColorAsState(
        targetValue = if (isContinuousNeuralDictationActive) {
            MaterialTheme.colorScheme.onTertiaryContainer
        } else {
            MaterialTheme.colorScheme.onPrimaryContainer
        },
        animationSpec = tween(durationMillis = 220),
        label = "neural_voice_fab_content"
    )

    val switchToContinuousCd = stringResource(R.string.fab_switch_to_neural_dictation_cd)
    val switchToStandardCd = stringResource(R.string.fab_switch_to_standard_chat_cd)
    val activeStateDesc = if (isContinuousNeuralDictationActive) {
        "Continuous Neural Voice dictation mode active"
    } else {
        "Standard chat mode active"
    }
    val actionDescription = if (isContinuousNeuralDictationActive) {
        switchToStandardCd
    } else {
        switchToContinuousCd
    }

    val buttonLabel = if (isContinuousNeuralDictationActive) {
        stringResource(R.string.fab_mode_continuous_dictation_label)
    } else {
        stringResource(R.string.fab_mode_standard_chat_label)
    }

    ExtendedFloatingActionButton(
        onClick = {
            hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
            HapticFeedbackManager.triggerGeneralElement(
                context = context,
                element = if (isContinuousNeuralDictationActive) {
                    GeneralHapticElement.VOICE_LISTENING
                } else {
                    GeneralHapticElement.VOICE_DICTATING
                },
                labelOverride = if (isContinuousNeuralDictationActive) {
                    "Switch to Standard Chat Mode"
                } else {
                    "Switch to Continuous Neural Voice Dictation"
                },
                view = view
            )
            onToggleMode()
        },
        expanded = !compactMode,
        icon = {
            Icon(
                imageVector = if (isContinuousNeuralDictationActive) {
                    Icons.AutoMirrored.Filled.Chat
                } else {
                    Icons.Default.GraphicEq
                },
                contentDescription = null,
                modifier = Modifier.size(22.dp)
            )
        },
        text = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = buttonLabel,
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                )
            }
        },
        shape = RoundedCornerShape(16.dp),
        containerColor = containerColor,
        contentColor = contentColor,
        elevation = FloatingActionButtonDefaults.elevation(defaultElevation = 4.dp),
        modifier = modifier
            .defaultMinSize(minWidth = 56.dp, minHeight = 56.dp)
            .minimumInteractiveComponentSize()
            .semantics {
                contentDescription = actionDescription
                stateDescription = activeStateDesc
            }
            .testTag(testTag)
    )
}
