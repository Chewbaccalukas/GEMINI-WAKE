package com.example.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.ChatWallpaperPreset
import com.example.ui.theme.GemiThemePalette
import com.example.ui.theme.ThemeContrastUtils
import com.example.ui.theme.ThemeCustomizationState
import kotlin.math.roundToInt

/**
 * Interactive mini chat preview card rendered at the top of [ThemePickerBottomSheet].
 * Updates instantaneously as the user selects palettes, wallpapers, or adjusts the scrim slider.
 */
@Composable
fun LiveChatPreviewCard(
    palette: GemiThemePalette,
    wallpaperPreset: ChatWallpaperPreset,
    scrimOpacity: Float,
    modifier: Modifier = Modifier
) {
    val animatedUserBubble by animateColorAsState(
        targetValue = palette.userBubbleColor,
        animationSpec = tween(260),
        label = "preview_user_bubble"
    )
    val animatedUserBorder by animateColorAsState(
        targetValue = palette.userBubbleBorder,
        animationSpec = tween(260),
        label = "preview_user_border"
    )
    val animatedAssistantBubble by animateColorAsState(
        targetValue = palette.assistantBubbleColor,
        animationSpec = tween(260),
        label = "preview_assistant_bubble"
    )
    val animatedAssistantBorder by animateColorAsState(
        targetValue = palette.assistantBubbleBorder,
        animationSpec = tween(260),
        label = "preview_assistant_border"
    )
    val animatedPrimary by animateColorAsState(
        targetValue = palette.primaryAccent,
        animationSpec = tween(260),
        label = "preview_primary"
    )
    val animatedOnPrimary by animateColorAsState(
        targetValue = palette.onPrimaryAccent,
        animationSpec = tween(260),
        label = "preview_on_primary"
    )
    val animatedPillContainer by animateColorAsState(
        targetValue = palette.statusPillContainer,
        animationSpec = tween(260),
        label = "preview_pill_bg"
    )
    val animatedPillBorder by animateColorAsState(
        targetValue = palette.statusPillBorder,
        animationSpec = tween(260),
        label = "preview_pill_border"
    )

    val scrimmedBg = remember(palette, scrimOpacity) {
        ThemeContrastUtils.effectiveScrimmedBackground(palette, scrimOpacity)
    }
    val aaaRatio = remember(palette, scrimmedBg) {
        ThemeContrastUtils.contrastRatio(palette.assistantBubbleText, scrimmedBg)
    }

    Surface(
        shape = RoundedCornerShape(20.dp),
        border = BorderStroke(1.2.dp, animatedPrimary.copy(alpha = 0.55f)),
        shadowElevation = 6.dp,
        modifier = modifier
            .fillMaxWidth()
            .height(216.dp)
            .testTag("live_chat_preview_card")
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            ProceduralChatWallpaper(
                preset = wallpaperPreset,
                palette = palette,
                scrimOpacity = scrimOpacity,
                modifier = Modifier.fillMaxSize()
            )

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(12.dp),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                // Top Row: Mini Draggable Status Pill + WCAG AAA Contrast Badge
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = animatedPillContainer,
                        border = BorderStroke(1.dp, animatedPillBorder),
                        modifier = Modifier.testTag("preview_mini_status_pill")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(animatedPrimary)
                            )
                            Text(
                                text = "Listening • Online",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold
                                ),
                                color = palette.assistantBubbleText
                            )
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = Color(0xCC0B1221),
                        border = BorderStroke(1.dp, animatedPrimary.copy(alpha = 0.45f)),
                        modifier = Modifier.testTag("preview_contrast_badge")
                    ) {
                        Text(
                            text = if (aaaRatio >= ThemeContrastUtils.WCAG_AAA_NORMAL_TEXT) {
                                "WCAG AAA ${String.format(java.util.Locale.US, "%.1f", aaaRatio)}:1"
                            } else {
                                "Contrast ${String.format(java.util.Locale.US, "%.1f", aaaRatio)}:1"
                            },
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = 9.sp,
                                fontWeight = FontWeight.SemiBold
                            ),
                            color = palette.timestampColor,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }

                // Middle: Sample Outgoing User + Incoming Gemi Bubbles with High-Contrast Timestamps
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        Surface(
                            shape = RoundedCornerShape(14.dp, 14.dp, 4.dp, 14.dp),
                            color = animatedUserBubble.copy(alpha = 0.94f),
                            border = BorderStroke(1.dp, animatedUserBorder.copy(alpha = 0.65f)),
                            modifier = Modifier
                                .semantics(mergeDescendants = true) {}
                                .testTag("preview_user_bubble")
                        ) {
                            Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
                                Text(
                                    text = "Show live ${palette.displayName} theme",
                                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                                    color = palette.userBubbleText,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "10:42 PM",
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp),
                                    color = palette.timestampColor
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Start
                    ) {
                        Surface(
                            shape = RoundedCornerShape(14.dp, 14.dp, 14.dp, 4.dp),
                            color = animatedAssistantBubble.copy(alpha = 0.95f),
                            border = BorderStroke(1.dp, animatedAssistantBorder),
                            modifier = Modifier
                                .semantics(mergeDescendants = true) {}
                                .testTag("preview_assistant_bubble")
                        ) {
                            Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
                                Text(
                                    text = "Gemi • ${wallpaperPreset.displayName}",
                                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = palette.assistantBubbleText,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "10:42 PM • Scrim ${(scrimOpacity * 100).roundToInt()}%",
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp),
                                    color = palette.timestampColor
                                )
                            }
                        }
                    }
                }

                // Bottom Row: Accent CTA Button Preview
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = animatedPrimary,
                        modifier = Modifier.testTag("preview_accent_cta")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.AutoAwesome,
                                contentDescription = null,
                                tint = animatedOnPrimary,
                                modifier = Modifier.size(13.dp)
                            )
                            Text(
                                text = "Ask Gemi",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = animatedOnPrimary
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Responsive Material 3 ModalBottomSheet for customizing Gemi's color palette, procedural
 * background wallpaper, and WCAG AAA scrim opacity with live draft preview.
 *
 * - Centered (`widthIn(max = 600.dp)`) on tablets (Lenovo IdeaTab Gen 2) and edge-to-edge on
 *   compact handhelds (Samsung Galaxy Note 20 5G).
 * - Preserves persisted DataStore preferences until [onApply] is confirmed; [onDismiss] reverts cleanly.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ThemePickerBottomSheet(
    visible: Boolean,
    initialState: ThemeCustomizationState,
    onApply: (ThemeCustomizationState) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (!visible) return

    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var draftState by remember(visible, initialState) {
        mutableStateOf(initialState.normalized())
    }

    val activePalette = draftState.palette
    val activeWallpaper = draftState.wallpaperPreset

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = activePalette.surfaceColor,
        contentColor = activePalette.assistantBubbleText,
        modifier = modifier.testTag("theme_picker_bottom_sheet")
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding(),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 600.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Palette,
                        contentDescription = null,
                        tint = activePalette.primaryAccent,
                        modifier = Modifier.size(22.dp)
                    )
                    Column {
                        Text(
                            text = "Theme & Wallpaper Studio",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = activePalette.assistantBubbleText
                        )
                        Text(
                            text = "Live preview updates before saving",
                            style = MaterialTheme.typography.bodySmall,
                            color = activePalette.timestampColor
                        )
                    }
                }

                LiveChatPreviewCard(
                    palette = activePalette,
                    wallpaperPreset = activeWallpaper,
                    scrimOpacity = draftState.clampedScrimOpacity
                )

                // Palette Selector (4 curated schemes)
                Text(
                    text = "COLOR PALETTE",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                    color = activePalette.primaryAccent
                )
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(horizontal = 2.dp),
                    modifier = Modifier.testTag("theme_palette_selector_row")
                ) {
                    items(GemiThemePalette.entries, key = { it.id }) { palette ->
                        val isSelected = activePalette == palette
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = if (isSelected) {
                                palette.surfaceElevatedColor
                            } else {
                                activePalette.surfaceElevatedColor.copy(alpha = 0.55f)
                            },
                            border = BorderStroke(
                                width = if (isSelected) 2.dp else 1.dp,
                                color = if (isSelected) palette.primaryAccent else activePalette.assistantBubbleBorder
                            ),
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 52.dp)
                                .minimumInteractiveComponentSize()
                                .clip(RoundedCornerShape(14.dp))
                                .clickable {
                                    draftState = draftState.copy(paletteId = palette.id)
                                }
                                .semantics {
                                    role = Role.Button
                                    contentDescription = "Select ${palette.displayName} palette"
                                }
                                .testTag("theme_palette_card_${palette.id}")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(22.dp)
                                        .clip(CircleShape)
                                        .background(palette.canvasColor)
                                        .border(2.dp, palette.primaryAccent, CircleShape),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(9.dp)
                                            .clip(CircleShape)
                                            .background(palette.primaryAccent)
                                    )
                                }
                                Column {
                                    Text(
                                        text = palette.displayName,
                                        style = MaterialTheme.typography.labelLarge.copy(
                                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                                        ),
                                        color = activePalette.assistantBubbleText
                                    )
                                    Text(
                                        text = palette.subtitle,
                                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                        color = activePalette.timestampColor,
                                        maxLines = 1
                                    )
                                }
                                if (isSelected) {
                                    Icon(
                                        imageVector = Icons.Default.Check,
                                        contentDescription = "Selected",
                                        tint = palette.primaryAccent,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                // Wallpaper Selector (5 procedural zero-leak presets)
                Text(
                    text = "PROCEDURAL WALLPAPER",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                    color = activePalette.primaryAccent
                )
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(horizontal = 2.dp),
                    modifier = Modifier.testTag("theme_wallpaper_selector_row")
                ) {
                    items(ChatWallpaperPreset.entries, key = { it.id }) { preset ->
                        val isSelected = activeWallpaper == preset
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = if (isSelected) {
                                activePalette.surfaceElevatedColor
                            } else {
                                activePalette.surfaceElevatedColor.copy(alpha = 0.55f)
                            },
                            border = BorderStroke(
                                width = if (isSelected) 2.dp else 1.dp,
                                color = if (isSelected) activePalette.primaryAccent else activePalette.assistantBubbleBorder
                            ),
                            modifier = Modifier
                                .width(136.dp)
                                .defaultMinSize(minWidth = 48.dp, minHeight = 76.dp)
                                .minimumInteractiveComponentSize()
                                .clip(RoundedCornerShape(14.dp))
                                .clickable {
                                    draftState = draftState.copy(backgroundId = preset.id)
                                }
                                .semantics {
                                    role = Role.Button
                                    contentDescription = "Select ${preset.displayName} wallpaper"
                                }
                                .testTag("theme_wallpaper_card_${preset.id}")
                        ) {
                            Column(
                                modifier = Modifier.padding(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(34.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .border(
                                            1.dp,
                                            activePalette.assistantBubbleBorder,
                                            RoundedCornerShape(8.dp)
                                        )
                                ) {
                                    ProceduralChatWallpaper(
                                        preset = preset,
                                        palette = activePalette,
                                        scrimOpacity = draftState.clampedScrimOpacity,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                }
                                Text(
                                    text = preset.displayName,
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                                    ),
                                    color = activePalette.assistantBubbleText,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }

                // Scrim Opacity Slider (0.25f .. 0.85f)
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "READABILITY SCRIM OPACITY",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = activePalette.primaryAccent
                        )
                        Text(
                            text = "${(draftState.clampedScrimOpacity * 100).roundToInt()}%",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                            color = activePalette.assistantBubbleText,
                            modifier = Modifier.testTag("theme_scrim_percentage_label")
                        )
                    }
                    Slider(
                        value = draftState.clampedScrimOpacity,
                        onValueChange = { nextOpacity ->
                            draftState = draftState.copy(
                                scrimOpacity = nextOpacity.coerceIn(
                                    ThemeCustomizationState.MIN_SCRIM_OPACITY,
                                    ThemeCustomizationState.MAX_SCRIM_OPACITY
                                )
                            )
                        },
                        valueRange = ThemeCustomizationState.MIN_SCRIM_OPACITY..ThemeCustomizationState.MAX_SCRIM_OPACITY,
                        colors = SliderDefaults.colors(
                            thumbColor = activePalette.primaryAccent,
                            activeTrackColor = activePalette.primaryAccent,
                            inactiveTrackColor = activePalette.assistantBubbleBorder
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("theme_scrim_slider")
                    )
                }

                // Action Buttons (>= 48dp touch targets)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        border = BorderStroke(1.dp, activePalette.assistantBubbleBorder),
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("theme_picker_cancel_button")
                    ) {
                        Text(
                            text = "Cancel",
                            color = activePalette.assistantBubbleText,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Button(
                        onClick = {
                            com.example.haptics.HapticFeedbackManager.triggerThemeSwitch(
                                context = context,
                                themeLabel = "${activePalette.displayName} • ${activeWallpaper.displayName}"
                            )
                            onApply(draftState.normalized())
                            onDismiss()
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = activePalette.primaryAccent,
                            contentColor = activePalette.onPrimaryAccent
                        ),
                        modifier = Modifier
                            .weight(1.4f)
                            .defaultMinSize(minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("theme_picker_apply_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Check,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Apply Theme",
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }
}
