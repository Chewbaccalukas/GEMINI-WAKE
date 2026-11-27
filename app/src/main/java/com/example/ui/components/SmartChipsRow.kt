package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ai.SmartChipCategory
import com.example.ai.SmartReplyChip
import com.example.ai.SmartReplyUiState

/**
 * Horizontal scrollable row of context-aware 'Smart Chips' rendered directly above [ChatInputBar]
 * and [com.example.ui.screens.ChatBottomInputBar].
 *
 * Tuned for both handheld viewports (Samsung Galaxy Note 20 5G w412dp with S-Pen hover feedback)
 * and wide tablet / split-screen layouts (Lenovo IdeaTab Gen 2), enforcing 48dp minimum touch targets.
 */
@Composable
fun SmartChipsRow(
    state: SmartReplyUiState,
    onSelectChip: (SmartReplyChip) -> Unit,
    onRetry: (() -> Unit)? = null,
    onDismiss: (() -> Unit)? = null,
    enabled: Boolean = true,
    accentColor: Color = MaterialTheme.colorScheme.primary,
    modifier: Modifier = Modifier
) {
    val isVisible = enabled && when (state) {
        is SmartReplyUiState.Idle -> false
        is SmartReplyUiState.Loading -> true
        is SmartReplyUiState.Success -> state.chips.isNotEmpty()
        is SmartReplyUiState.Error -> true
    }

    val rowContentDesc = stringResource(R.string.smart_chips_row_content_desc)

    AnimatedVisibility(
        visible = isVisible,
        enter = fadeIn(animationSpec = tween(180)) + expandVertically(
            animationSpec = spring(stiffness = Spring.StiffnessMediumLow)
        ),
        exit = fadeOut(animationSpec = tween(140)) + shrinkVertically(
            animationSpec = tween(160)
        ),
        modifier = modifier
            .fillMaxWidth()
            .testTag("smart_chips_container")
    ) {
        when (state) {
            is SmartReplyUiState.Idle -> Unit

            is SmartReplyUiState.Loading -> {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 2.dp)
                        .testTag("smart_chips_loading_row"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Surface(
                        shape = RoundedCornerShape(24.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f),
                        border = BorderStroke(1.dp, accentColor.copy(alpha = 0.28f)),
                        modifier = Modifier.testTag("smart_chips_loading_indicator")
                    ) {
                        Row(
                            modifier = Modifier
                                .defaultMinSize(minHeight = 36.dp)
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp,
                                color = accentColor
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.smart_chips_loading_label),
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    if (onDismiss != null) {
                        IconButton(
                            onClick = onDismiss,
                            modifier = Modifier
                                .size(48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("smart_chips_dismiss_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = stringResource(R.string.smart_chips_dismiss_desc),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }

            is SmartReplyUiState.Success -> {
                LazyRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { contentDescription = rowContentDesc }
                        .testTag("smart_chips_lazy_row"),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    itemsIndexed(
                        items = state.chips,
                        key = { index, chip -> "${chip.id}_$index" }
                    ) { index, chip ->
                        SmartReplyChipItem(
                            chip = chip,
                            index = index,
                            enabled = enabled,
                            accentColor = accentColor,
                            onClick = { onSelectChip(chip) }
                        )
                    }

                    if (onDismiss != null) {
                        item(key = "smart_chips_dismiss_item") {
                            IconButton(
                                onClick = onDismiss,
                                modifier = Modifier
                                    .size(48.dp)
                                    .minimumInteractiveComponentSize()
                                    .clip(CircleShape)
                                    .testTag("smart_chips_dismiss_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = stringResource(R.string.smart_chips_dismiss_desc),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                }
            }

            is SmartReplyUiState.Error -> {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 2.dp)
                        .testTag("smart_chips_error_banner"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(24.dp),
                        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.78f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.4f)),
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .minimumInteractiveComponentSize()
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .clip(RoundedCornerShape(24.dp))
                            .let { base ->
                                if (onRetry != null) {
                                    base.clickable(enabled = enabled, onClick = onRetry)
                                } else {
                                    base
                                }
                            }
                            .testTag("smart_chips_retry_button")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = if (onRetry != null) Icons.Default.Refresh else Icons.Default.ErrorOutline,
                                contentDescription = stringResource(R.string.smart_chips_retry_label),
                                tint = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = state.message.ifBlank { stringResource(R.string.smart_chips_error_prefix) },
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    if (onDismiss != null) {
                        IconButton(
                            onClick = onDismiss,
                            modifier = Modifier
                                .size(48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("smart_chips_dismiss_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = stringResource(R.string.smart_chips_dismiss_desc),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SmartReplyChipItem(
    chip: SmartReplyChip,
    index: Int,
    enabled: Boolean,
    accentColor: Color,
    onClick: () -> Unit
) {
    var isHovered by remember { mutableStateOf(false) }
    val sendDesc = stringResource(R.string.smart_chip_send_content_desc, chip.label)
    val shape = RoundedCornerShape(24.dp)

    val containerColor = if (isHovered) {
        accentColor.copy(alpha = 0.22f)
    } else {
        MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.82f)
    }
    val borderColor = if (isHovered) {
        accentColor.copy(alpha = 0.85f)
    } else {
        accentColor.copy(alpha = 0.36f)
    }

    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = shape,
        color = containerColor,
        tonalElevation = if (isHovered) 4.dp else 2.dp,
        border = BorderStroke(if (isHovered) 1.5.dp else 1.dp, borderColor),
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .widthIn(max = 280.dp)
            .pointerInput(chip.id) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        when (event.type) {
                            PointerEventType.Enter,
                            PointerEventType.Move -> isHovered = true
                            PointerEventType.Exit -> isHovered = false
                        }
                    }
                }
            }
            .semantics { contentDescription = sendDesc }
            .testTag("smart_chip_item_$index")
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                imageVector = iconForSmartChipCategory(chip.category),
                contentDescription = null,
                tint = accentColor,
                modifier = Modifier.size(15.dp)
            )
            Text(
                text = chip.label,
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

private fun iconForSmartChipCategory(category: SmartChipCategory): ImageVector {
    return when (category) {
        SmartChipCategory.FOLLOW_UP -> Icons.Default.AutoAwesome
        SmartChipCategory.CLARIFY -> Icons.Default.Lightbulb
        SmartChipCategory.SUMMARIZE -> Icons.Default.Description
        SmartChipCategory.ACTION -> Icons.Default.Bolt
        SmartChipCategory.CODE -> Icons.Default.Code
        SmartChipCategory.CREATIVE -> Icons.Default.Explore
    }
}
