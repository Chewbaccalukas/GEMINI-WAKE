package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.profile.InChatAcousticWarningBannerState
import com.example.profile.TimedWakeCueCardState
import com.example.profile.TimedWakeCueQuickAction
import kotlin.math.roundToInt

/**
 * Lightweight, non-blocking In-Chat Acoustic Warning Banner:
 * - [InChatAcousticWarningBannerState.AutoSwapNotice]: Auto-dismisses in 4s with one-tap Undo.
 * - [InChatAcousticWarningBannerState.LowConfidenceWarning]: Pinned warning with Calibrate & Dismiss.
 */
@Composable
fun InChatAcousticWarningBanner(
    bannerState: InChatAcousticWarningBannerState?,
    onUndoAutoSwap: () -> Unit,
    onOpenCalibration: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    AnimatedVisibility(
        visible = bannerState != null,
        enter = fadeIn(tween(180)) + slideInVertically { -it / 2 },
        exit = fadeOut(tween(180)) + slideOutVertically { -it / 2 },
        modifier = modifier
    ) {
        val banner = bannerState ?: return@AnimatedVisibility
        val isPinnedWarning = banner is InChatAcousticWarningBannerState.LowConfidenceWarning

        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp)
                .testTag(
                    if (isPinnedWarning) {
                        "in_chat_acoustic_low_confidence_banner"
                    } else {
                        "in_chat_acoustic_autoswap_banner"
                    }
                ),
            shape = RoundedCornerShape(14.dp),
            color = if (isPinnedWarning) {
                MaterialTheme.colorScheme.tertiaryContainer
            } else {
                MaterialTheme.colorScheme.secondaryContainer
            },
            tonalElevation = 4.dp,
            border = BorderStroke(
                width = 1.dp,
                color = if (isPinnedWarning) {
                    MaterialTheme.colorScheme.tertiary.copy(alpha = 0.5f)
                } else {
                    MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
                }
            )
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = if (isPinnedWarning) Icons.Default.Warning else Icons.Default.GraphicEq,
                    contentDescription = null,
                    tint = if (isPinnedWarning) {
                        MaterialTheme.colorScheme.onTertiaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSecondaryContainer
                    },
                    modifier = Modifier.size(18.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = banner.message,
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                        color = if (isPinnedWarning) {
                            MaterialTheme.colorScheme.onTertiaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSecondaryContainer
                        },
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (banner is InChatAcousticWarningBannerState.LowConfidenceWarning) {
                        val confPct = (banner.currentConfidence * 100f).roundToInt()
                        Text(
                            text = "Pinned • ${banner.targetSlot.displayName} confidence $confPct% (<75% required)",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onTertiaryContainer.copy(alpha = 0.85f)
                        )
                    }
                }
                when (banner) {
                    is InChatAcousticWarningBannerState.AutoSwapNotice -> {
                        TextButton(
                            onClick = onUndoAutoSwap,
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("in_chat_acoustic_banner_undo_button")
                        ) {
                            Text(stringResource(R.string.in_chat_acoustic_undo_button))
                        }
                    }

                    is InChatAcousticWarningBannerState.LowConfidenceWarning -> {
                        FilledTonalButton(
                            onClick = onOpenCalibration,
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("in_chat_acoustic_banner_calibrate_button")
                        ) {
                            Text(stringResource(R.string.in_chat_acoustic_calibrate_button))
                        }
                    }
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("in_chat_acoustic_banner_dismiss_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = stringResource(R.string.in_chat_acoustic_dismiss_button),
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
    }
}

/**
 * Adaptive 3.5-Second Timed Wake-Up Cue Card:
 * - Compact handheld (`maxWidth < 600.dp`, Samsung Galaxy Note 20 5G `412 × 915 dp`):
 *   Bottom ergonomic thumb-zone placement (`Alignment.BottomCenter`).
 * - Tablet / Expanded (`maxWidth >= 600.dp`, Lenovo IdeaTab Gen 2 `800 × 1280 dp`):
 *   Top-anchored centered floating card (`Alignment.TopCenter`, `max = 540.dp`).
 * - Immediately collapses on live speech onset or partial transcript via
 *   `AcousticProfileVaultManager.onImmediateSpeechBargeInDetected(...)`.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TimedWakeUpCueCardHost(
    cueState: TimedWakeCueCardState?,
    onSelectQuickAction: (TimedWakeCueQuickAction) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (cueState == null) return

    val progress = remember(cueState.eventId) { Animatable(1f) }
    LaunchedEffect(cueState.eventId, cueState.durationMs) {
        progress.snapTo(1f)
        progress.animateTo(
            targetValue = 0f,
            animationSpec = tween(
                durationMillis = cueState.durationMs.toInt().coerceAtLeast(300),
                easing = LinearEasing
            )
        )
    }

    BoxWithConstraints(
        modifier = modifier.fillMaxSize()
    ) {
        val isExpandedTablet = maxWidth >= 600.dp
        val alignment = if (isExpandedTablet) Alignment.TopCenter else Alignment.BottomCenter
        val postureTag = if (isExpandedTablet) {
            "timed_wake_cue_card_expanded_top"
        } else {
            "timed_wake_cue_card_compact_bottom"
        }

        val cardModifier = if (isExpandedTablet) {
            Modifier
                .align(alignment)
                .widthIn(max = 540.dp)
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(top = 56.dp, start = 16.dp, end = 16.dp)
                .testTag(postureTag)
        } else {
            Modifier
                .align(alignment)
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(start = 12.dp, end = 12.dp, bottom = 76.dp)
                .testTag(postureTag)
        }

        Card(
            modifier = cardModifier,
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.96f)
            ),
            elevation = CardDefaults.cardElevation(defaultElevation = 10.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f))
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp)
                    .testTag("timed_wake_up_cue_card"),
                verticalArrangement = Arrangement.spacedBy(8.dp)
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
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Column {
                            Text(
                                text = stringResource(R.string.timed_wake_cue_listening_title),
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "\"${cueState.matchedWakePhrase}\" → ${cueState.targetChatTitle} • " +
                                    stringResource(R.string.timed_wake_cue_barge_in_sub),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.testTag("timed_wake_cue_active_mode_pill")
                    ) {
                        Text(
                            text = if (cueState.isSensitivityRescueActive) {
                                "${cueState.activeSlot.shortBadge}•RESCUE"
                            } else {
                                cueState.activeSlot.shortBadge
                            },
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }

                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("timed_wake_cue_dismiss_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = stringResource(R.string.timed_wake_cue_dismiss_cd),
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                LinearProgressIndicator(
                    progress = { progress.value },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .testTag("timed_wake_cue_countdown_bar"),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceVariant
                )

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    cueState.quickActions.forEach { action ->
                        AssistChip(
                            onClick = { onSelectQuickAction(action) },
                            leadingIcon = {
                                Icon(
                                    imageVector = when (action.id) {
                                        "search" -> Icons.Default.Search
                                        "translate" -> Icons.Default.Language
                                        else -> Icons.Default.AutoAwesome
                                    },
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                            },
                            label = { Text(action.label) },
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("timed_wake_cue_action_${action.id}")
                        )
                    }
                }
            }
        }
    }
}
