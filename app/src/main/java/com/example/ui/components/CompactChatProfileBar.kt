package com.example.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.data.model.ChatSession
import com.example.util.AppSettingsManager
import kotlinx.coroutines.delay

const val CHAT_PROFILE_AUTO_HIDE_IDLE_MS: Long = 4_000L

/**
 * Compact, auto-hiding, and pinnable Chat Profile switcher bar rendered on both Home (`tagPrefix = "home"`)
 * and Chat (`tagPrefix = "chat"`) screens on the Samsung Galaxy Note 20 5G (`SM-N981U`).
 *
 * Behavior:
 * - Respects persistent [AppSettingsManager.chatProfileTabVisible] (`default = true`) and
 *   [AppSettingsManager.chatProfileTabPinned] (`default = false`).
 * - Starts expanded on initial render (so `home_profile_switcher_bar`, `home_profile_chip_${id}`,
 *   and `home_add_profile_button` are immediately accessible on fresh launch).
 * - When unpinned and auto-hide is enabled, automatically collapses into a compact single-pill
 *   active-profile indicator upon:
 *   1. Scrolling the session/message list (`isScrolling == true`),
 *   2. Typing in the search bar or message composer (`isTyping == true`), or
 *   3. `4,000 ms` of inactivity (`autoHideDelayMs`).
 * - Tapping the collapsed pill expands all profile chips with a single tap; tapping Pin locks it open;
 *   tapping Hide tucks the bar away completely (restorable from the top bar or Gemini Control Sheet).
 */
@Composable
fun CompactAutoHideChatProfileBar(
    chats: List<ChatSession>,
    tagPrefix: String,
    onSelectProfile: (ChatSession) -> Unit,
    modifier: Modifier = Modifier,
    activeChatIdOverride: Long? = null,
    isScrolling: Boolean = false,
    isTyping: Boolean = false,
    onCreateProfile: (() -> Unit)? = null,
    autoHideDelayMs: Long = CHAT_PROFILE_AUTO_HIDE_IDLE_MS
) {
    if (chats.isEmpty()) return

    val context = LocalContext.current
    val isVisible by AppSettingsManager.chatProfileTabVisible.collectAsState()
    val isPinned by AppSettingsManager.chatProfileTabPinned.collectAsState()
    val isAutoHideEnabled by AppSettingsManager.chatProfileAutoHideEnabled.collectAsState()

    if (!isVisible) return

    var isExpanded by remember { mutableStateOf(true) }
    var interactionNonce by remember { mutableIntStateOf(0) }

    // Force expanded whenever pinned
    LaunchedEffect(isPinned) {
        if (isPinned) {
            isExpanded = true
        }
    }

    // Immediate collapse on scroll or typing when unpinned
    LaunchedEffect(isScrolling, isTyping, isPinned, isAutoHideEnabled) {
        if (!isPinned && isAutoHideEnabled && (isScrolling || isTyping)) {
            isExpanded = false
        }
    }

    // 4-second inactivity auto-collapse timer when expanded & unpinned
    LaunchedEffect(isExpanded, isPinned, isAutoHideEnabled, interactionNonce, autoHideDelayMs) {
        if (isExpanded && !isPinned && isAutoHideEnabled && autoHideDelayMs > 0L) {
            delay(autoHideDelayMs)
            if (!isPinned && isAutoHideEnabled) {
                isExpanded = false
            }
        }
    }

    val activeProfile = remember(chats, activeChatIdOverride) {
        chats.firstOrNull { activeChatIdOverride != null && it.id == activeChatIdOverride }
            ?: chats.firstOrNull { it.isDefaultWakeChat }
            ?: chats.first()
    }

    val barTestTag = "${tagPrefix}_profile_switcher_bar"
    val pinDesc = if (isPinned) {
        stringResource(R.string.profile_bar_unpin_desc)
    } else {
        stringResource(R.string.profile_bar_pin_desc)
    }
    val hideDesc = stringResource(R.string.profile_bar_hide_desc)
    val expandDesc = stringResource(R.string.profile_bar_expand_desc)

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        modifier = modifier
            .fillMaxWidth()
            .testTag(barTestTag)
    ) {
        val effectivelyExpanded = isPinned || (isExpanded && !(isAutoHideEnabled && (isScrolling || isTyping)))
        AnimatedContent(
            targetState = effectivelyExpanded,
            transitionSpec = { fadeIn(tween(160)) togetherWith fadeOut(tween(160)) },
            label = "${tagPrefix}_profile_bar_expand_anim"
        ) { expanded ->
            if (expanded) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 8.dp, end = 4.dp, top = 1.dp, bottom = 1.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    LazyRow(
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 2.dp, vertical = 1.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        items(
                            items = chats,
                            key = { "${tagPrefix}_profile_chip_${it.id}" }
                        ) { profileChat ->
                            val isSelected = if (activeChatIdOverride != null) {
                                profileChat.id == activeChatIdOverride
                            } else {
                                profileChat.isDefaultWakeChat
                            }
                            FilterChip(
                                selected = isSelected,
                                onClick = {
                                    interactionNonce++
                                    onSelectProfile(profileChat)
                                },
                                label = {
                                    Text(
                                        text = "${profileChat.title} · \"${profileChat.wakeWord}\"",
                                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = if (isSelected) Icons.Default.Star else Icons.Default.Mic,
                                        contentDescription = null,
                                        modifier = Modifier.size(13.dp)
                                    )
                                },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.85f)
                                ),
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("${tagPrefix}_profile_chip_${profileChat.id}")
                            )
                        }

                        if (onCreateProfile != null) {
                            item(key = "${tagPrefix}_profile_switcher_add_new") {
                                TextButton(
                                    onClick = {
                                        interactionNonce++
                                        onCreateProfile()
                                    },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag("${tagPrefix}_add_profile_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Add,
                                        contentDescription = "Create New Chat Profile",
                                        modifier = Modifier.size(13.dp)
                                    )
                                    Spacer(modifier = Modifier.width(3.dp))
                                    Text(
                                        text = "New Profile",
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    )
                                }
                            }
                        }
                    }

                    IconButton(
                        onClick = {
                            val nextPinned = !isPinned
                            AppSettingsManager.setChatProfileTabPinned(context, nextPinned)
                            if (nextPinned) {
                                isExpanded = true
                            }
                            interactionNonce++
                        },
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .size(48.dp)
                            .testTag("${tagPrefix}_profile_pin_button")
                    ) {
                        Icon(
                            imageVector = if (isPinned) Icons.Default.PushPin else Icons.Outlined.PushPin,
                            contentDescription = pinDesc,
                            tint = if (isPinned) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp)
                        )
                    }

                    IconButton(
                        onClick = {
                            AppSettingsManager.setChatProfileTabVisible(context, false)
                        },
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .size(48.dp)
                            .testTag("${tagPrefix}_profile_hide_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.VisibilityOff,
                            contentDescription = hideDesc,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            } else {
                // Slim collapsed active-profile chip — single tap expands all profile chips
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 1.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .clip(RoundedCornerShape(999.dp))
                            .semantics {
                                contentDescription = expandDesc
                                role = Role.Button
                            }
                            .clickable(onClickLabel = expandDesc) {
                                isExpanded = true
                                interactionNonce++
                            }
                            .testTag("${tagPrefix}_profile_collapsed_chip")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Star,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(12.dp)
                            )
                            Text(
                                text = "${activeProfile.title} · \"${activeProfile.wakeWord}\"",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold
                                ),
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Icon(
                                imageVector = Icons.Default.ExpandMore,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            onClick = {
                                AppSettingsManager.setChatProfileTabPinned(context, true)
                                isExpanded = true
                                interactionNonce++
                            },
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .size(48.dp)
                                .testTag("${tagPrefix}_profile_pin_button")
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.PushPin,
                                contentDescription = pinDesc,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(15.dp)
                            )
                        }
                        IconButton(
                            onClick = {
                                AppSettingsManager.setChatProfileTabVisible(context, false)
                            },
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .size(48.dp)
                                .testTag("${tagPrefix}_profile_hide_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.VisibilityOff,
                                contentDescription = hideDesc,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(15.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}
