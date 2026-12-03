package com.example.ui.components

import com.example.ui.*
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.ui.input.pointer.PointerEventPass
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.OpenWith
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.AttachmentPayload
import com.example.ui.theme.LocalGemiExtendedColors
import com.example.util.AppSettingsManager
import com.example.util.NetworkConnectionState
import kotlin.math.roundToInt

/**
 * Floating movable user chat text box with an interactive Anchor Dot.
 * - Dragging the Anchor Dot moves the floating box anywhere in the chat window.
 * - Tapping the Anchor Dot toggles between collapsed dot view and expanded floating input view.
 * - Tapping the Dock button returns the input box to the standard bottom bar.
 */
@Composable
fun FloatingMovableChatInput(
    inputText: TextFieldValue,
    onInputChange: (TextFieldValue) -> Unit,
    onSend: () -> Unit,
    isGenerating: Boolean,
    isSending: Boolean,
    isCollapsedToDot: Boolean,
    onToggleCollapseToDot: () -> Unit,
    onDockToBottomBar: () -> Unit,
    offsetX: Float = 0f,
    offsetY: Float = 0f,
    onDragDelta: (Float, Float) -> Unit = { _, _ -> },
    normalizedAnchorX: Float? = null,
    normalizedAnchorY: Float? = null,
    containerWidthPx: Int = 0,
    containerHeightPx: Int = 0,
    onAnchorChange: ((Float, Float) -> Unit)? = null,
    accentColor: Color,
    networkState: NetworkConnectionState,
    onRefreshNetwork: () -> Unit = {},
    stagedAttachment: AttachmentPayload? = null,
    onTakePhoto: () -> Unit = {},
    onBrowseFiles: () -> Unit = {},
    isInChatDictationActive: Boolean = false,
    isManualHoldActive: Boolean? = null,
    onManualHoldStart: (() -> Unit)? = null,
    onManualHoldRelease: (() -> Unit)? = null,
    viewModel: com.example.ui.MainViewModel? = null,
    isSilencePromptActive: Boolean? = null,
    silenceThresholdSec: Int? = null,
    onStopDictationFromSilencePrompt: (() -> Unit)? = null,
    onSendFromSilencePrompt: (() -> Unit)? = null,
    onStartVoiceRecording: () -> Unit = {},
    onToggleInChatDictation: () -> Unit = onStartVoiceRecording,
    onTextInputFocusChanged: (Boolean) -> Unit = {},
    isWakeWordListening: Boolean? = null,
    isSleepMode: Boolean? = null,
    isStagingAttachment: Boolean = false,
    attachmentStagingError: String? = null,
    onDismissAttachmentStagingError: () -> Unit = { viewModel?.clearAttachmentStagingError() },
    inputFocusRequester: FocusRequester = remember { FocusRequester() },
    modifier: Modifier = Modifier
) {
    var childWidthPx by remember { mutableIntStateOf(0) }
    var childHeightPx by remember { mutableIntStateOf(0) }

    val maxSpanX = (containerWidthPx - childWidthPx).coerceAtLeast(0)
    val maxSpanY = (containerHeightPx - childHeightPx).coerceAtLeast(0)
    val useNormalizedAnchor = normalizedAnchorX != null &&
        normalizedAnchorY != null &&
        containerWidthPx > 0 &&
        containerHeightPx > 0
    val resolvedOffsetXPx = if (useNormalizedAnchor) {
        (normalizedAnchorX!!.coerceIn(0f, 1f) * maxSpanX).roundToInt().coerceIn(0, maxSpanX)
    } else {
        offsetX.roundToInt()
    }
    val resolvedOffsetYPx = if (useNormalizedAnchor) {
        (normalizedAnchorY!!.coerceIn(0f, 1f) * maxSpanY).roundToInt().coerceIn(0, maxSpanY)
    } else {
        offsetY.roundToInt()
    }

    val latestNormX by rememberUpdatedState(normalizedAnchorX ?: 0f)
    val latestNormY by rememberUpdatedState(normalizedAnchorY ?: 0f)
    val latestContainerW by rememberUpdatedState(containerWidthPx)
    val latestContainerH by rememberUpdatedState(containerHeightPx)
    val latestMaxSpanX by rememberUpdatedState(maxSpanX)
    val latestMaxSpanY by rememberUpdatedState(maxSpanY)
    val latestOnAnchorChange by rememberUpdatedState(onAnchorChange)
    val latestOnDragDelta by rememberUpdatedState(onDragDelta)

    Box(
        modifier = modifier
            .then(if (useNormalizedAnchor) Modifier else Modifier.navigationBarsPadding().imePadding())
            .offset { IntOffset(resolvedOffsetXPx, resolvedOffsetYPx) }
            .onSizeChanged { sz ->
                childWidthPx = sz.width
                childHeightPx = sz.height
            }
            .testTag("floating_movable_chat_container")
    ) {
        if (isCollapsedToDot) {
            // Compact Anchor Dot Only Mode
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .gemiLightBorder(
                        surfaceTarget = com.example.haptics.LightBorderSurfaceTarget.CHAT_COMPOSER,
                        isCircle = true
                    )
                    .clip(CircleShape)
                    .background(
                        Brush.radialGradient(
                            colors = listOf(
                                accentColor,
                                MaterialTheme.colorScheme.primary
                            )
                        )
                    )
                    .border(2.dp, Color.White.copy(alpha = 0.85f), CircleShape)
                    .pointerInput(Unit) {
                        var dragNormX = 0f
                        var dragNormY = 0f
                        detectDragGestures(
                            onDragStart = {
                                dragNormX = latestNormX.coerceIn(0f, 1f)
                                dragNormY = latestNormY.coerceIn(0f, 1f)
                            },
                            onDrag = { change, dragAmount ->
                                change.consume()
                                val anchorCb = latestOnAnchorChange
                                if (anchorCb != null && latestContainerW > 0 && latestContainerH > 0) {
                                    if (latestMaxSpanX > 0) {
                                        dragNormX = (dragNormX + dragAmount.x / latestMaxSpanX.toFloat()).coerceIn(0f, 1f)
                                    }
                                    if (latestMaxSpanY > 0) {
                                        dragNormY = (dragNormY + dragAmount.y / latestMaxSpanY.toFloat()).coerceIn(0f, 1f)
                                    }
                                    anchorCb(dragNormX, dragNormY)
                                } else {
                                    latestOnDragDelta(dragAmount.x, dragAmount.y)
                                }
                            }
                        )
                    }
                    .clickable { onToggleCollapseToDot() }
                    .testTag("floating_input_anchor_dot"),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(16.dp)
                        .clip(CircleShape)
                        .background(Color.White)
                )
            }
        } else {
            // Expanded Movable Floating Chat Box with Anchor Dot Header
            Surface(
                modifier = Modifier
                    .widthIn(min = 260.dp, max = 380.dp)
                    .fillMaxWidth(0.92f)
                    .gemiLightBorder(
                        surfaceTarget = com.example.haptics.LightBorderSurfaceTarget.CHAT_COMPOSER,
                        cornerRadius = 22.dp
                    )
                    .testTag("floating_chat_input_card"),
                shape = RoundedCornerShape(22.dp),
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
                tonalElevation = 10.dp,
                shadowElevation = 12.dp,
                border = BorderStroke(1.5.dp, accentColor.copy(alpha = 0.6f))
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    // Top Control Strip: Anchor Dot (Drag to move / Tap to collapse) + Network + Dock
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .pointerInput(Unit) {
                                    var dragNormX = 0f
                                    var dragNormY = 0f
                                    detectDragGestures(
                                        onDragStart = {
                                            dragNormX = latestNormX.coerceIn(0f, 1f)
                                            dragNormY = latestNormY.coerceIn(0f, 1f)
                                        },
                                        onDrag = { change, dragAmount ->
                                            change.consume()
                                            val anchorCb = latestOnAnchorChange
                                            if (anchorCb != null && latestContainerW > 0 && latestContainerH > 0) {
                                                if (latestMaxSpanX > 0) {
                                                    dragNormX = (dragNormX + dragAmount.x / latestMaxSpanX.toFloat()).coerceIn(0f, 1f)
                                                }
                                                if (latestMaxSpanY > 0) {
                                                    dragNormY = (dragNormY + dragAmount.y / latestMaxSpanY.toFloat()).coerceIn(0f, 1f)
                                                }
                                                anchorCb(dragNormX, dragNormY)
                                            } else {
                                                latestOnDragDelta(dragAmount.x, dragAmount.y)
                                            }
                                        }
                                    )
                                }
                        ) {
                            // Interactive Anchor Dot (>= 48dp hit box, 28dp visual dot)
                            Box(
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .clickable { onToggleCollapseToDot() }
                                    .testTag("floating_input_anchor_dot"),
                                contentAlignment = Alignment.Center
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(28.dp)
                                        .clip(CircleShape)
                                        .background(accentColor.copy(alpha = 0.22f))
                                        .border(2.dp, accentColor, CircleShape),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(10.dp)
                                            .clip(CircleShape)
                                            .background(accentColor)
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.width(4.dp))
                            Icon(
                                imageVector = Icons.Default.OpenWith,
                                contentDescription = "Drag anchor dot to move",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = "Drag dot • Tap to collapse",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        Row(verticalAlignment = Alignment.CenterVertically) {
                            BottomBarNetworkStatusIcon(
                                networkState = networkState,
                                onRefreshNetwork = onRefreshNetwork
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            IconButton(
                                onClick = onDockToBottomBar,
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("dock_floating_input_button")
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(28.dp)
                                        .clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.surfaceVariant),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.KeyboardArrowDown,
                                        contentDescription = "Dock to bottom bar",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }

                    val vmFloatingSilencePromptActive = viewModel?.isDictationSilencePromptActive?.collectAsState()?.value ?: false
                    val vmFloatingSilenceThresholdSec = viewModel?.dictationSilenceThresholdSec?.collectAsState()?.value
                        ?: AppSettingsManager.DEFAULT_DICTATION_SILENCE_THRESHOLD_SEC
                    val vmManualHoldActive = viewModel?.isManualHoldActive?.collectAsState()?.value ?: false
                    val coordinatorFloatingListening = viewModel?.isSpeechRecognizerListening?.collectAsState()?.value == true &&
                        viewModel.speechRecognitionCoordinator.isInChatDictationMode
                    val effectiveFloatingMicActive = isInChatDictationActive || coordinatorFloatingListening
                    val effectiveManualHoldActive = isManualHoldActive ?: vmManualHoldActive
                    val effectiveSilencePromptActive = isSilencePromptActive ?: vmFloatingSilencePromptActive
                    val effectiveSilenceThresholdSec = silenceThresholdSec ?: vmFloatingSilenceThresholdSec
                    val vmHandsFreeActive = viewModel?.isHandsFreeActive?.collectAsState()?.value ?: false
                    val vmSleepMode = viewModel?.isSleepMode?.collectAsState()?.value ?: false
                    val effectiveWakeListening = isWakeWordListening ?: vmHandsFreeActive
                    val effectiveSleep = isSleepMode ?: vmSleepMode
                    val showFloatingWakeAmbientGlow = effectiveWakeListening &&
                        !effectiveSleep &&
                        !effectiveFloatingMicActive &&
                        !isGenerating &&
                        !isSending
                    val showFloatingSilencePrompt = effectiveFloatingMicActive &&
                        effectiveSilencePromptActive &&
                        effectiveSilenceThresholdSec > 0

                    AnimatedVisibility(
                        visible = effectiveManualHoldActive && effectiveFloatingMicActive,
                        enter = fadeIn() + expandVertically(),
                        exit = fadeOut() + shrinkVertically()
                    ) {
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("floating_manual_hold_badge"),
                            shape = RoundedCornerShape(12.dp),
                            color = accentColor.copy(alpha = 0.14f),
                            border = BorderStroke(1.dp, accentColor.copy(alpha = 0.42f))
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Mic,
                                    contentDescription = null,
                                    tint = accentColor,
                                    modifier = Modifier.size(14.dp)
                                )
                                Text(
                                    text = stringResource(R.string.manual_hold_active_badge),
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }

                    AnimatedVisibility(
                        visible = effectiveFloatingMicActive && !showFloatingSilencePrompt,
                        enter = fadeIn() + expandVertically(),
                        exit = fadeOut() + shrinkVertically()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("floating_active_dictation_controls_row"),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            IconButton(
                                onClick = {
                                    onInputChange(TextFieldValue(""))
                                    viewModel?.cancelVoiceRecording()
                                },
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.errorContainer)
                                    .testTag("floating_cancel_voice_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "Cancel dictation and discard turn",
                                    tint = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            TextButton(
                                onClick = {
                                    if (onStopDictationFromSilencePrompt != null) {
                                        onStopDictationFromSilencePrompt()
                                    } else if (viewModel != null) {
                                        val preserved = viewModel.stopDictationFromSilencePrompt()
                                        if (preserved.isNotBlank() && inputText.text.isBlank()) {
                                            onInputChange(
                                                TextFieldValue(
                                                    text = preserved,
                                                    selection = androidx.compose.ui.text.TextRange(preserved.length)
                                                )
                                            )
                                        }
                                    } else {
                                        onToggleInChatDictation()
                                    }
                                },
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("floating_stop_mic_immediate_button")
                            ) {
                                Text(
                                    text = "Stop Mic",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold)
                                )
                            }
                        }
                    }

                    val stagedPastedTextState by (viewModel?.stagedPastedText?.collectAsState()
                        ?: remember { mutableStateOf<String?>(null) })

                    AnimatedVisibility(
                        visible = showFloatingSilencePrompt,
                        enter = fadeIn() + expandVertically(),
                        exit = fadeOut() + shrinkVertically()
                    ) {
                        DictationSilencePromptStrip(
                            thresholdSec = effectiveSilenceThresholdSec,
                            canSendNow = (inputText.text.isNotBlank() || stagedAttachment != null || !stagedPastedTextState.isNullOrBlank()) && !isGenerating && !isSending,
                            onStopMic = {
                                if (onStopDictationFromSilencePrompt != null) {
                                    onStopDictationFromSilencePrompt()
                                } else if (viewModel != null) {
                                    viewModel.stopDictationFromSilencePrompt()
                                } else {
                                    onToggleInChatDictation()
                                }
                            },
                            onSendNow = {
                                if (onSendFromSilencePrompt != null) {
                                    onSendFromSilencePrompt()
                                } else if (viewModel != null) {
                                    viewModel.sendDictationFromSilencePrompt(inputText.text)
                                } else {
                                    onSend()
                                }
                            },
                            accentColor = accentColor
                        )
                    }

                    if (!stagedPastedTextState.isNullOrBlank()) {
                        val stagedText = stagedPastedTextState!!
                        val charCount = stagedText.length
                        val lineCount = stagedText.lines().size
                        val kChars = String.format(java.util.Locale.US, "%.1fk", charCount / 1000f)
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 4.dp, vertical = 4.dp)
                                .testTag("floating_staged_pasted_text_chip")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Description,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = "Staged Log / Text ($kChars chars, $lineCount lines)",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                Spacer(Modifier.width(6.dp))
                                IconButton(
                                    onClick = { viewModel?.clearStagedPastedText() },
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .minimumInteractiveComponentSize()
                                        .testTag("floating_clear_staged_text_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = "Clear staged text",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(14.dp)
                                    )
                                }
                            }
                        }
                    }

                    val vmStaging = viewModel?.isStagingAttachment?.collectAsState()?.value ?: false
                    val vmStagingErr = viewModel?.attachmentStagingError?.collectAsState()?.value
                    val effectiveFloatingStaging = isStagingAttachment || vmStaging
                    val effectiveFloatingStagingError = attachmentStagingError ?: vmStagingErr

                    AnimatedVisibility(
                        visible = effectiveFloatingStaging,
                        enter = fadeIn() + expandVertically(),
                        exit = fadeOut() + shrinkVertically()
                    ) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("floating_staging_attachment_chip")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp
                                )
                                Text(
                                    text = stringResource(R.string.attachment_staging_in_progress),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    AnimatedVisibility(
                        visible = !effectiveFloatingStagingError.isNullOrBlank(),
                        enter = fadeIn() + expandVertically(),
                        exit = fadeOut() + shrinkVertically()
                    ) {
                        if (!effectiveFloatingStagingError.isNullOrBlank()) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.errorContainer,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("floating_attachment_staging_error_banner")
                            ) {
                                Row(
                                    modifier = Modifier.padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = effectiveFloatingStagingError,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onErrorContainer,
                                        modifier = Modifier.weight(1f)
                                    )
                                    IconButton(
                                        onClick = onDismissAttachmentStagingError,
                                        modifier = Modifier
                                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                            .minimumInteractiveComponentSize()
                                            .testTag("floating_dismiss_attachment_error_button")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Close,
                                            contentDescription = stringResource(R.string.attachment_error_dismiss_cd),
                                            tint = MaterialTheme.colorScheme.onErrorContainer,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Input Controls Row
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box {
                            var showAttachMenu by remember { mutableStateOf(false) }
                            IconButton(
                                onClick = { showAttachMenu = true },
                                enabled = !isSending,
                                modifier = Modifier
                                    .size(48.dp)
                                    .minimumInteractiveComponentSize()
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.surfaceVariant)
                                    .testTag("floating_attachment_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Add,
                                    contentDescription = "Attach file",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            DropdownMenu(
                                expanded = showAttachMenu,
                                onDismissRequest = { showAttachMenu = false }
                            ) {
                                DropdownMenuItem(
                                    text = { Text("Take Photo") },
                                    leadingIcon = { Icon(Icons.Default.CameraAlt, null) },
                                    onClick = {
                                        showAttachMenu = false
                                        onTakePhoto()
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Browse Files") },
                                    leadingIcon = { Icon(Icons.Default.Folder, null) },
                                    onClick = {
                                        showAttachMenu = false
                                        onBrowseFiles()
                                    }
                                )
                            }
                        }

                        Spacer(modifier = Modifier.width(6.dp))

                        var wasFloatingInputFocused by remember { mutableStateOf(false) }

                        ForceImeSendActionScope {
                            OutlinedTextField(
                                value = inputText,
                                onValueChange = { updated ->
                                    if (updated.text != inputText.text) {
                                        viewModel?.onComposerManualInputDuringDictation()
                                    }
                                    onInputChange(updated)
                                },
                                enabled = !isSending,
                                placeholder = {
                                    if (showFloatingSilencePrompt) {
                                        Text(
                                            text = stringResource(
                                                R.string.dictation_silence_inline_hint_format,
                                                effectiveSilenceThresholdSec.coerceAtLeast(1)
                                            ),
                                            color = accentColor,
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    } else {
                                        Text(
                                            text = "Ask Gemini...",
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .widthIn(min = 120.dp)
                                    .heightIn(min = 48.dp, max = 160.dp)
                                    .focusRequester(inputFocusRequester)
                                    .then(
                                        rememberOfflineClipboardImagePasteModifier(
                                            viewModel = viewModel
                                        )
                                    )
                                    .handleEnterToSend(
                                        canSend = { !isSending && !isGenerating },
                                        onSend = onSend
                                    )
                                    .onFocusChanged { focusState ->
                                        if (focusState.isFocused != wasFloatingInputFocused) {
                                            wasFloatingInputFocused = focusState.isFocused
                                            onTextInputFocusChanged(focusState.isFocused)
                                        }
                                    }
                                    .testTag("floating_chat_input_textfield"),
                                shape = RoundedCornerShape(20.dp),
                                singleLine = false,
                                maxLines = 6,
                                keyboardOptions = KeyboardOptions(
                                    imeAction = ImeAction.Send,
                                    autoCorrectEnabled = false
                                ),
                                keyboardActions = KeyboardActions(
                                    onSend = {
                                        if (!isSending && !isGenerating) {
                                            onSend()
                                        }
                                    }
                                )
                            )
                        }

                        Spacer(modifier = Modifier.width(6.dp))

                        val extendedColors = LocalGemiExtendedColors.current
                        val floatingMicPermController = rememberPrimaryMicPermissionController(
                            onGrantedTap = {
                                if (viewModel != null) {
                                    viewModel.onFloatingMicTapped(inputText.text)
                                } else {
                                    onToggleInChatDictation()
                                }
                            }
                        )
                        var suppressNextFloatingClickAfterHold by remember { mutableStateOf(false) }

                        IconButton(
                            onClick = {
                                if (suppressNextFloatingClickAfterHold) {
                                    suppressNextFloatingClickAfterHold = false
                                    return@IconButton
                                }
                                if (effectiveFloatingMicActive) {
                                    if (viewModel != null) {
                                        viewModel.onFloatingMicTapped(inputText.text)
                                    } else {
                                        onToggleInChatDictation()
                                    }
                                } else {
                                    floatingMicPermController.onMicTap()
                                }
                            },
                            enabled = !isGenerating && !isSending,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .pointerInput(
                                    isGenerating,
                                    isSending,
                                    viewModel,
                                    onManualHoldStart,
                                    onManualHoldRelease,
                                    floatingMicPermController.isMicPermissionGranted
                                ) {
                                    if (isGenerating || isSending) return@pointerInput
                                    val canRunHoldDictation = floatingMicPermController.isMicPermissionGranted &&
                                        (viewModel != null || onManualHoldStart != null || onManualHoldRelease != null)
                                    val holdThresholdMs = if (canRunHoldDictation) 480L else 520L
                                    awaitEachGesture {
                                        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                                        var releasedEarly = false
                                        val quickUp = withTimeoutOrNull(holdThresholdMs) {
                                            while (true) {
                                                val ev = awaitPointerEvent(PointerEventPass.Initial)
                                                if (ev.changes.none { it.pressed }) {
                                                    releasedEarly = true
                                                    break
                                                }
                                            }
                                        }
                                        if (quickUp == null && !releasedEarly) {
                                            if (canRunHoldDictation) {
                                                if (onManualHoldStart != null) {
                                                    onManualHoldStart()
                                                } else {
                                                    viewModel?.onManualMicHoldStarted("floating_voice_button")
                                                }
                                                while (true) {
                                                    val ev = awaitPointerEvent(PointerEventPass.Initial)
                                                    if (ev.changes.none { it.pressed }) {
                                                        break
                                                    }
                                                }
                                                suppressNextFloatingClickAfterHold = true
                                                if (onManualHoldRelease != null) {
                                                    onManualHoldRelease()
                                                } else {
                                                    viewModel?.onManualMicHoldReleased("floating_voice_button", inputText.text)
                                                }
                                            } else {
                                                suppressNextFloatingClickAfterHold = true
                                                floatingMicPermController.onMicLongPress()
                                                while (true) {
                                                    val ev = awaitPointerEvent(PointerEventPass.Initial)
                                                    if (ev.changes.none { it.pressed }) {
                                                        break
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                                .testTag("floating_voice_button")
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(38.dp)
                                    .wakeWordListeningAmbientGlow(
                                        enabled = showFloatingWakeAmbientGlow,
                                        accentColor = accentColor
                                    )
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.primary)
                                    .border(
                                        width = if (effectiveFloatingMicActive) 2.dp else 1.5.dp,
                                        color = if (effectiveFloatingMicActive) {
                                            extendedColors.wakeWordHighlight
                                        } else {
                                            extendedColors.micHighlightRing
                                        },
                                        shape = CircleShape
                                    )
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Mic,
                                    contentDescription = if (effectiveFloatingMicActive) {
                                        "Stop in-chat voice dictation"
                                    } else if (!floatingMicPermController.isMicPermissionGranted) {
                                        "Grant microphone permission"
                                    } else {
                                        "In-chat voice dictation"
                                    },
                                    tint = MaterialTheme.colorScheme.onPrimary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }

                        Spacer(modifier = Modifier.width(6.dp))

                        val hasFloatingMediaUris = viewModel?.attachedMediaUris?.collectAsState()?.value?.isNotEmpty() == true
                        val hasFloatingAttachedUri = viewModel?.attachedImageUri?.collectAsState()?.value != null
                        val canSend = (inputText.text.isNotBlank() || stagedAttachment != null || !stagedPastedTextState.isNullOrBlank() || hasFloatingMediaUris || hasFloatingAttachedUri) && !isGenerating && !isSending
                        IconButton(
                            onClick = onSend,
                            enabled = canSend,
                            modifier = Modifier
                                .size(48.dp)
                                .minimumInteractiveComponentSize()
                                .clip(CircleShape)
                                .background(
                                    if (canSend) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.surfaceVariant
                                )
                                .testTag("floating_send_message_button")
                        ) {
                            if (isGenerating) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.Send,
                                    contentDescription = "Send message",
                                    tint = if (canSend) MaterialTheme.colorScheme.onPrimary
                                    else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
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
