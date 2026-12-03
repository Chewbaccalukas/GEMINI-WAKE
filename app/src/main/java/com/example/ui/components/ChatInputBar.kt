package com.example.ui.components

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.example.R
import com.example.ai.SmartReplyChip
import com.example.ai.SmartReplyEngine
import com.example.ai.SmartReplyUiState
import com.example.data.model.ChatMessage
import com.example.media.MediaAttachmentManager
import com.example.ui.theme.LocalGemiExtendedColors
import androidx.compose.ui.text.TextRange

/**
 * Multimodal chat input bar featuring a horizontal scrollable row of context-aware Smart Chips above
 * the composer, a zero-permission Android Photo Picker for up to 3 visual media items,
 * a removable thumbnail carousel with video play badges, and S-Pen / touch-optimized controls
 * designed for the Samsung Galaxy Note 20 5G and Lenovo IdeaTab Gen 2.
 */
@Composable
fun ChatInputBar(
    inputText: TextFieldValue,
    onInputChange: (TextFieldValue) -> Unit,
    onSend: () -> Unit,
    attachedMediaUris: List<Uri>,
    onAddMedia: (List<Uri>) -> Unit,
    onRemoveMedia: (Uri) -> Unit,
    isGenerating: Boolean,
    isSending: Boolean,
    isInChatDictationActive: Boolean = false,
    onToggleInChatDictation: () -> Unit = {},
    isManualHoldActive: Boolean = false,
    onManualHoldStart: (() -> Unit)? = null,
    onManualHoldRelease: (() -> Unit)? = null,
    isSilencePromptActive: Boolean = false,
    silenceThresholdSec: Int = 5,
    onStopDictationFromSilencePrompt: () -> Unit = onToggleInChatDictation,
    onSendFromSilencePrompt: () -> Unit = onSend,
    smartReplyState: SmartReplyUiState = SmartReplyUiState.Idle,
    recentMessages: List<ChatMessage> = emptyList(),
    smartReplyEngine: SmartReplyEngine? = null,
    onSelectSmartChip: ((SmartReplyChip) -> Unit)? = null,
    onRetrySmartChips: (() -> Unit)? = null,
    onDismissSmartChips: (() -> Unit)? = null,
    accentColor: Color = MaterialTheme.colorScheme.primary,
    inputFocusRequester: FocusRequester = remember { FocusRequester() },
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var localEngineState by remember { mutableStateOf<SmartReplyUiState>(SmartReplyUiState.Idle) }
    var dismissedLocalFingerprint by remember { mutableStateOf<String?>(null) }
    var localRefreshNonce by remember { mutableStateOf(0) }

    LaunchedEffect(recentMessages, smartReplyEngine, isGenerating, localRefreshNonce) {
        val engine = smartReplyEngine ?: return@LaunchedEffect
        if (isGenerating || recentMessages.isEmpty()) {
            localEngineState = SmartReplyUiState.Idle
            return@LaunchedEffect
        }
        val window = SmartReplyEngine.extractRecentConversationWindow(recentMessages)
        if (window.isEmpty()) {
            localEngineState = SmartReplyUiState.Idle
            return@LaunchedEffect
        }
        val chatId = window.last().chatId
        val fingerprint = SmartReplyEngine.computeContextFingerprint(chatId, window)
        if (localRefreshNonce == 0 && fingerprint == dismissedLocalFingerprint) {
            localEngineState = SmartReplyUiState.Idle
            return@LaunchedEffect
        }
        val cached = if (localRefreshNonce == 0) engine.getCachedChips(fingerprint) else null
        if (!cached.isNullOrEmpty()) {
            localEngineState = SmartReplyUiState.Success(cached, fingerprint)
            return@LaunchedEffect
        }
        localEngineState = SmartReplyUiState.Loading(fingerprint)
        localEngineState = engine.generateSmartReplies(
            chatId = chatId,
            messages = window,
            forceRefresh = localRefreshNonce > 0
        )
    }

    val effectiveSmartReplyState = if (smartReplyState !is SmartReplyUiState.Idle) {
        smartReplyState
    } else {
        localEngineState
    }

    // Zero-permission Android Photo & Video Picker (up to 3 items)
    val mediaPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 3)
    ) { uris ->
        if (uris.isNotEmpty()) {
            onAddMedia(uris)
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .wrapContentHeight()
    ) {
        SmartChipsRow(
            state = effectiveSmartReplyState,
            enabled = !isGenerating && !isSending,
            accentColor = accentColor,
            onSelectChip = { chip ->
                if (onSelectSmartChip != null) {
                    onSelectSmartChip(chip)
                } else if (inputText.text.isBlank()) {
                    onInputChange(
                        TextFieldValue(
                            text = chip.promptText,
                            selection = TextRange(chip.promptText.length)
                        )
                    )
                    onSend()
                } else {
                    val combined = "${inputText.text.trimEnd()} ${chip.promptText}"
                    onInputChange(
                        TextFieldValue(
                            text = combined,
                            selection = TextRange(combined.length)
                        )
                    )
                }
            },
            onRetry = onRetrySmartChips ?: if (smartReplyEngine != null) {
                {
                    dismissedLocalFingerprint = null
                    localRefreshNonce++
                }
            } else {
                null
            },
            onDismiss = onDismissSmartChips ?: if (smartReplyEngine != null) {
                {
                    val fp = when (val s = effectiveSmartReplyState) {
                        is SmartReplyUiState.Success -> s.contextFingerprint
                        is SmartReplyUiState.Loading -> s.contextFingerprint
                        is SmartReplyUiState.Error -> s.contextFingerprint
                        is SmartReplyUiState.Idle -> null
                    }
                    dismissedLocalFingerprint = fp
                    localEngineState = SmartReplyUiState.Idle
                }
            } else {
                null
            },
            modifier = Modifier.padding(bottom = 4.dp)
        )

        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .wrapContentHeight()
                .navigationBarsPadding()
                .imePadding()
                .gemiLightBorder(
                    surfaceTarget = com.example.haptics.LightBorderSurfaceTarget.CHAT_COMPOSER,
                    cornerRadius = 16.dp
                )
                .testTag("chat_input_bar_surface"),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 3.dp,
            shadowElevation = 4.dp
        ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .wrapContentHeight()
                .padding(horizontal = 10.dp, vertical = 8.dp)
        ) {
            // Removable media thumbnail carousel
            AnimatedVisibility(
                visible = attachedMediaUris.isNotEmpty(),
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically()
            ) {
                LazyRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp)
                        .testTag("attached_media_carousel"),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(horizontal = 2.dp)
                ) {
                    itemsIndexed(attachedMediaUris, key = { _, uri -> uri.toString() }) { index, uri ->
                        val isVideo = remember(uri) { MediaAttachmentManager.isVideoUri(context, uri) }
                        var videoThumbnail by remember(uri) { mutableStateOf<android.graphics.Bitmap?>(null) }

                        LaunchedEffect(uri, isVideo) {
                            if (isVideo) {
                                videoThumbnail = MediaAttachmentManager.extractVideoThumbnail(context, uri)
                            }
                        }

                        var isHovered by remember { mutableStateOf(false) }

                        Box(
                            modifier = Modifier
                                .size(72.dp)
                                .pointerInput(uri) {
                                    awaitPointerEventScope {
                                        while (true) {
                                            val event = awaitPointerEvent()
                                            when (event.type) {
                                                PointerEventType.Enter,
                                                PointerEventType.Move -> {
                                                    isHovered = true
                                                }
                                                PointerEventType.Exit -> {
                                                    isHovered = false
                                                }
                                            }
                                        }
                                    }
                                }
                                .testTag("media_thumbnail_item_$index")
                        ) {
                            // S-Pen Floating Tooltip Preview Card
                            SPenHoverPreviewCard(
                                imageUri = uri,
                                visible = isHovered && !isVideo,
                                onDismiss = { isHovered = false }
                            )

                            // Thumbnail Preview
                            Box(
                                modifier = Modifier
                                    .size(64.dp)
                                    .align(Alignment.BottomStart)
                                    .clip(RoundedCornerShape(12.dp))
                                    .border(1.5.dp, accentColor.copy(alpha = 0.5f), RoundedCornerShape(12.dp))
                                    .background(MaterialTheme.colorScheme.surfaceVariant),
                                contentAlignment = Alignment.Center
                            ) {
                                if (isVideo) {
                                    if (videoThumbnail != null) {
                                        Image(
                                            bitmap = videoThumbnail!!.asImageBitmap(),
                                            contentDescription = "Video attachment preview",
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxWidth().height(64.dp)
                                        )
                                    } else {
                                        Icon(
                                            imageVector = Icons.Default.Videocam,
                                            contentDescription = "Video attachment",
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(28.dp)
                                        )
                                    }
                                    // Centered Video Play Badge (Confirmed by user decision)
                                    Box(
                                        modifier = Modifier
                                            .size(28.dp)
                                            .clip(CircleShape)
                                            .background(Color.Black.copy(alpha = 0.65f)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.PlayArrow,
                                            contentDescription = "Play badge",
                                            tint = Color.White,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                } else {
                                    AsyncImage(
                                        model = ImageRequest.Builder(context)
                                            .data(uri)
                                            .crossfade(true)
                                            .build(),
                                        contentDescription = "Attached image thumbnail",
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxWidth().height(64.dp)
                                    )
                                }
                            }

                            // S-Pen / Touch friendly Remove Button (Top-Right >= 48dp hit target)
                            Box(
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .align(Alignment.TopEnd)
                                    .clickable { onRemoveMedia(uri) }
                                    .testTag("remove_attachment_$index"),
                                contentAlignment = Alignment.TopEnd
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(24.dp)
                                        .clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.error),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = "Remove attachment",
                                        tint = MaterialTheme.colorScheme.onError,
                                        modifier = Modifier.size(14.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            val showSilencePrompt = isInChatDictationActive && isSilencePromptActive && silenceThresholdSec > 0
            AnimatedVisibility(
                visible = showSilencePrompt,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically()
            ) {
                DictationSilencePromptStrip(
                    thresholdSec = silenceThresholdSec,
                    canSendNow = (inputText.text.isNotBlank() || attachedMediaUris.isNotEmpty()) && !isGenerating && !isSending,
                    onStopMic = onStopDictationFromSilencePrompt,
                    onSendNow = onSendFromSilencePrompt,
                    accentColor = accentColor,
                    modifier = Modifier.padding(bottom = 6.dp)
                )
            }

            // Input Row: ONLY [ + Tray Button ], [ weight(1f).widthIn(min = 120.dp) TextField ], [ Primary Mic ], and [ Send ]
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("chat_input_bar_main_row"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                // + Tray Button (>= 48dp touch target, Zero-permission Android Photo & Video Picker)
                Box {
                    var showPlusTrayMenu by remember { mutableStateOf(false) }
                    IconButton(
                        onClick = { showPlusTrayMenu = true },
                        enabled = !isSending && attachedMediaUris.size < 3,
                        modifier = Modifier
                            .size(48.dp)
                            .minimumInteractiveComponentSize()
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .testTag("media_attachment_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Add,
                            contentDescription = "Open attachment tray (up to 3 photos or videos)",
                            tint = if (attachedMediaUris.size < 3) accentColor else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f),
                            modifier = Modifier.size(22.dp)
                        )
                    }
                    DropdownMenu(
                        expanded = showPlusTrayMenu,
                        onDismissRequest = { showPlusTrayMenu = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text("Photos & Videos (up to 3)") },
                            leadingIcon = { Icon(Icons.Default.Image, contentDescription = null) },
                            onClick = {
                                showPlusTrayMenu = false
                                mediaPickerLauncher.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)
                                )
                            },
                            modifier = Modifier.testTag("plus_tray_pick_visual_media_item")
                        )
                        DropdownMenuItem(
                            text = { Text("Attach Photo Only") },
                            leadingIcon = { Icon(Icons.Default.Videocam, contentDescription = null) },
                            onClick = {
                                showPlusTrayMenu = false
                                mediaPickerLauncher.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                )
                            },
                            modifier = Modifier.testTag("plus_tray_pick_image_only_item")
                        )
                    }
                }

                // Text Input Field
                ForceImeSendActionScope {
                    OutlinedTextField(
                        value = inputText,
                        onValueChange = onInputChange,
                        enabled = !isSending,
                        placeholder = {
                            if (showSilencePrompt) {
                                Text(
                                    text = stringResource(
                                        R.string.dictation_silence_inline_hint_format,
                                        silenceThresholdSec.coerceAtLeast(1)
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
                            .defaultMinSize(minHeight = 48.dp)
                            .focusRequester(inputFocusRequester)
                            .then(
                                rememberOfflineClipboardImagePasteModifier(
                                    viewModel = null,
                                    onFallbackLocalImageStaged = { localUri -> onAddMedia(listOf(localUri)) }
                                )
                            )
                            .handleEnterToSend(
                                canSend = { !isSending && !isGenerating },
                                onSend = onSend
                            )
                            .testTag("chat_input_text_field"),
                        shape = RoundedCornerShape(24.dp),
                        singleLine = false,
                        maxLines = 4,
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

                // Microphone Dictation Button (primary color + secondary highlight ring; direct RECORD_AUDIO permission request when ungranted, press-and-hold dictation or long-press permissions sheet)
                val extendedColors = LocalGemiExtendedColors.current
                val micPermController = rememberPrimaryMicPermissionController(
                    onGrantedTap = onToggleInChatDictation
                )
                var suppressNextMicClickAfterHold by remember { mutableStateOf(false) }
                IconButton(
                    onClick = {
                        if (suppressNextMicClickAfterHold) {
                            suppressNextMicClickAfterHold = false
                            return@IconButton
                        }
                        if (isInChatDictationActive || isManualHoldActive) {
                            onToggleInChatDictation()
                        } else {
                            micPermController.onMicTap()
                        }
                    },
                    enabled = !isGenerating && !isSending,
                    modifier = Modifier
                        .size(48.dp)
                        .minimumInteractiveComponentSize()
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary)
                        .border(
                            width = if (isInChatDictationActive || isManualHoldActive) 2.5.dp else 2.dp,
                            color = if (isInChatDictationActive || isManualHoldActive) {
                                extendedColors.wakeWordHighlight
                            } else {
                                extendedColors.micHighlightRing
                            },
                            shape = CircleShape
                        )
                        .pointerInput(
                            isGenerating,
                            isSending,
                            onManualHoldStart,
                            onManualHoldRelease,
                            micPermController.isMicPermissionGranted
                        ) {
                            if (isGenerating || isSending) {
                                return@pointerInput
                            }
                            val canRunHoldDictation = micPermController.isMicPermissionGranted &&
                                (onManualHoldStart != null || onManualHoldRelease != null)
                            val holdThresholdMs = if (canRunHoldDictation) 240L else 420L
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
                                        onManualHoldStart?.invoke()
                                        while (true) {
                                            val ev = awaitPointerEvent(PointerEventPass.Initial)
                                            if (ev.changes.none { it.pressed }) {
                                                break
                                            }
                                        }
                                        suppressNextMicClickAfterHold = true
                                        onManualHoldRelease?.invoke()
                                    } else {
                                        suppressNextMicClickAfterHold = true
                                        micPermController.onMicLongPress()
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
                        .testTag("chat_input_mic_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Mic,
                        contentDescription = if (isInChatDictationActive) {
                            "Stop microphone dictation"
                        } else if (!micPermController.isMicPermissionGranted) {
                            "Grant microphone permission"
                        } else {
                            "Start microphone dictation"
                        },
                        tint = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(22.dp)
                    )
                }

                // Send Button (>= 48dp touch target)
                val chatThemeColors = com.example.ui.theme.LocalChatThemeColors.current
                val effectiveSendTint = if (accentColor == chatThemeColors.primaryAccent) {
                    chatThemeColors.onPrimaryAccent
                } else {
                    MaterialTheme.colorScheme.onPrimary
                }
                val canSend = (inputText.text.isNotBlank() || attachedMediaUris.isNotEmpty()) && !isGenerating && !isSending
                IconButton(
                    onClick = onSend,
                    enabled = canSend,
                    modifier = Modifier
                        .size(48.dp)
                        .minimumInteractiveComponentSize()
                        .clip(CircleShape)
                        .background(if (canSend) accentColor else MaterialTheme.colorScheme.surfaceVariant)
                        .testTag("send_message_button")
                ) {
                    if (isGenerating || isSending) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Send,
                            contentDescription = "Send message",
                            tint = if (canSend) effectiveSendTint else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f),
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
            }
        }
        }
    }
}

/**
 * Reusable inline dictation silence prompt strip displaying a subtle keep-listening status hint
 * alongside >= 48dp quick actions ("Stop Mic" and "Send") for Samsung Galaxy Note 20 5G & tablets.
 */
@Composable
fun DictationSilencePromptStrip(
    thresholdSec: Int,
    canSendNow: Boolean,
    onStopMic: () -> Unit,
    onSendNow: () -> Unit,
    accentColor: Color = MaterialTheme.colorScheme.primary,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("dictation_silence_prompt_strip"),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.72f),
        border = BorderStroke(1.dp, accentColor.copy(alpha = 0.38f))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Mic,
                contentDescription = null,
                tint = accentColor,
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = stringResource(
                    R.string.dictation_silence_inline_hint_format,
                    thresholdSec.coerceAtLeast(1)
                ),
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .testTag("dictation_silence_inline_hint")
            )
            OutlinedButton(
                onClick = onStopMic,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.55f)),
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("dictation_silence_stop_button")
            ) {
                Icon(
                    imageVector = Icons.Default.Stop,
                    contentDescription = stringResource(R.string.dictation_silence_action_stop_mic),
                    modifier = Modifier.size(15.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = stringResource(R.string.dictation_silence_action_stop_mic),
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold)
                )
            }
            Button(
                onClick = onSendNow,
                enabled = canSendNow,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                colors = ButtonDefaults.buttonColors(containerColor = accentColor),
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("dictation_silence_send_button")
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.Send,
                    contentDescription = stringResource(R.string.dictation_silence_action_send),
                    modifier = Modifier.size(15.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = stringResource(R.string.dictation_silence_action_send),
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold)
                )
            }
        }
    }
}
