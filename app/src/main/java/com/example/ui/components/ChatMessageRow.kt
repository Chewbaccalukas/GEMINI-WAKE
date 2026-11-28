package com.example.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.SubcomposeAsyncImage
import coil.request.ImageRequest
import com.example.R
import com.example.data.model.ChatMessage
import com.example.media.ImageExportHelper
import com.example.util.AppSettingsManager
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Minimalist full-width chat stream block supporting multimodal Coil AsyncImage rendering,
 * MediaStore gallery export, and compact 13.sp typography on the Samsung Galaxy Note 20 5G (412dp).
 */
@Composable
fun ChatMessageRow(
    message: ChatMessage,
    modifier: Modifier = Modifier,
    accentColor: Color = Color(0xFF38BDF8),
    onCopy: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val isUser = message.sender.equals("user", ignoreCase = true)
    val textSizeMode by AppSettingsManager.chatTextSizeMode.collectAsState()
    val pinnedMessageIds by AppSettingsManager.pinnedMessageIds.collectAsState()
    val isPinned = message.id > 0L && message.id in pinnedMessageIds
    var isSavingImage by remember { mutableStateOf(false) }

    val chatThemeColors = com.example.ui.theme.LocalChatThemeColors.current
    val effectiveAssistantAccent = if (accentColor == Color(0xFF38BDF8)) {
        chatThemeColors.primaryAccent
    } else {
        accentColor
    }
    val barColor = if (isUser) chatThemeColors.userBubbleBorder else effectiveAssistantAccent
    val labelColor = if (isUser) chatThemeColors.secondaryAccent else effectiveAssistantAccent

    val formattedTime = remember(message.timestamp) {
        val sdf = SimpleDateFormat("h:mm a", Locale.getDefault())
        sdf.format(Date(message.timestamp))
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .gemiLightBorder(
                surfaceTarget = com.example.haptics.LightBorderSurfaceTarget.CHAT_BUBBLES,
                cornerRadius = 8.dp
            )
            .background(
                if (isUser) {
                    chatThemeColors.userBubbleColor.copy(alpha = 0.38f)
                } else {
                    chatThemeColors.assistantBubbleColor.copy(alpha = 0.30f)
                }
            )
            .drawBehind {
                val strokePx = 2.5.dp.toPx()
                drawRect(
                    color = barColor,
                    topLeft = Offset.Zero,
                    size = Size(width = strokePx, height = size.height)
                )
            }
            .testTag("chat_message_row_${message.id}")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, end = 4.dp, top = 5.dp, bottom = 5.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            // Compact single-line Header: Sender Accent + Label + Timestamp + Copy Button
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .width(3.dp)
                            .height(11.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(barColor)
                    )
                    Text(
                        text = if (isUser) {
                            stringResource(R.string.chat_sender_user_label)
                        } else {
                            stringResource(R.string.chat_sender_gemi_label)
                        },
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = textSizeMode.headerFontSizeSp.sp,
                            fontWeight = FontWeight.Bold
                        ),
                        color = labelColor
                    )
                    Text(
                        text = formattedTime,
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                        color = chatThemeColors.timestampColor
                    )
                    if (!isUser && message.content.isNotBlank()) {
                        ChatMessageSentimentHapticPill(
                            messageId = message.id,
                            content = message.content
                        )
                    }
                    if (isPinned) {
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = MaterialTheme.colorScheme.primaryContainer,
                            modifier = Modifier.testTag("pinned_message_badge_${message.id}")
                        ) {
                            Text(
                                text = stringResource(R.string.message_pinned_label),
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.Bold
                                ),
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                            )
                        }
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (message.id > 0L) {
                        IconButton(
                            onClick = {
                                AppSettingsManager.togglePinnedMessage(context, message.id)
                            },
                            modifier = Modifier
                                .testTag("pin_message_button_${message.id}")
                                .minimumInteractiveComponentSize()
                                .size(48.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.PushPin,
                                contentDescription = if (isPinned) {
                                    stringResource(R.string.message_unpin_desc)
                                } else {
                                    stringResource(R.string.message_pin_desc)
                                },
                                tint = if (isPinned) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f)
                                },
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    }
                    IconButton(
                        onClick = {
                            if (onCopy != null) {
                                onCopy()
                            } else {
                                com.example.util.ClipboardHelper.copyPlainText(
                                    context = context,
                                    label = "Gemini Message",
                                    text = message.content,
                                    toastMessage = "Copied to clipboard"
                                )
                            }
                        },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("copy_message_button_${message.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Default.ContentCopy,
                            contentDescription = "Copy message text",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.80f),
                            modifier = Modifier.size(13.dp)
                        )
                    }
                }
            }

            // Multimodal Coil AsyncImage with Gallery Download affordance
            val imageUri = message.imageUri
            if (!imageUri.isNullOrBlank()) {
                var isHovered by remember { mutableStateOf(false) }
                val parsedUri = remember(imageUri) { android.net.Uri.parse(imageUri) }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .padding(bottom = if (message.content.isNotBlank()) 4.dp else 0.dp)
                        .pointerInput(imageUri) {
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
                        .testTag("chat_message_image_container_${message.id}")
                ) {
                    SPenHoverPreviewCard(
                        imageUri = parsedUri,
                        visible = isHovered,
                        onDismiss = { isHovered = false }
                    )

                    SubcomposeAsyncImage(
                        model = ImageRequest.Builder(context)
                            .data(imageUri)
                            .crossfade(true)
                            .build(),
                        contentDescription = message.attachmentName ?: "Chat image",
                        contentScale = ContentScale.Crop,
                        loading = {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(170.dp)
                                    .background(Color.Black.copy(alpha = 0.08f)),
                                contentAlignment = Alignment.Center
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(22.dp),
                                    strokeWidth = 2.dp,
                                    color = accentColor
                                )
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(185.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .testTag("chat_message_image_${message.id}")
                    )

                    if (!isUser) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(6.dp)
                        ) {
                            IconButton(
                                onClick = {
                                    if (!isSavingImage) {
                                        isSavingImage = true
                                        scope.launch {
                                            try {
                                                ImageExportHelper.saveImageToGallery(context, imageUri)
                                            } finally {
                                                isSavingImage = false
                                            }
                                        }
                                    }
                                },
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .background(Color.Black.copy(alpha = 0.65f))
                                    .testTag("save_image_to_gallery_button_${message.id}")
                            ) {
                                if (isSavingImage) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp,
                                        color = Color.White
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Default.Download,
                                        contentDescription = "Save image to Pictures/GeminiWake",
                                        tint = Color.White,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Full-Width Text Content
            if (message.content.isNotBlank()) {
                MarkdownMessageContent(
                    content = message.content,
                    textColor = MaterialTheme.colorScheme.onSurface,
                    linkColor = accentColor,
                    messageId = message.id,
                    textSizeMode = textSizeMode
                )
            }
        }

        HorizontalDivider(
            thickness = 0.5.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
        )
    }
}

