package com.example.nexus.ui

import com.example.ui.*
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Workspaces
import androidx.compose.material3.Badge
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.Screen
import com.example.data.model.ChatMessage
import com.example.data.model.ChatSession
import com.example.nexus.data.ChatThreadMessageEntity
import com.example.ui.MainViewModel
import com.example.ui.components.categoryAccentColor
import com.example.ui.theme.AppTheme
import com.example.ui.theme.ConflictTextPrimary
import com.example.ui.theme.NexusQuickBarActiveChatBorder
import com.example.ui.theme.NexusQuickBarActiveChatFill
import com.example.ui.theme.NexusQuickBarBorderDark
import com.example.ui.theme.NexusQuickBarBorderLight
import com.example.ui.theme.NexusQuickBarGlassDark
import com.example.ui.theme.NexusQuickBarGlassLight
import com.example.ui.theme.NexusQuickBarInactivePillDark
import com.example.ui.theme.NexusQuickBarInactivePillLight
import com.example.ui.theme.NexusQuickBarSyncThreadBorder
import com.example.ui.theme.NexusQuickBarSyncThreadFill
import com.example.util.AppSettingsManager

/**
 * Unified item model surfaced in the Floating Translucent Nexus Quick-Access Chat Bar,
 * merging recent main [ChatSession] conversations and active Nexus sync threads with
 * per-thread unread counts and filterable snippet metadata.
 */
sealed interface NexusQuickAccessItem {
    val key: String
    val lastActivityMs: Long
    val unreadCount: Int

    data class MainChatItem(
        val chatId: Long,
        val title: String,
        val category: String,
        val isPinned: Boolean,
        val isActive: Boolean,
        override val lastActivityMs: Long,
        override val unreadCount: Int = 0,
        val latestSnippet: String = ""
    ) : NexusQuickAccessItem {
        override val key: String = "chat_$chatId"
    }

    data class SyncThreadItem(
        val threadId: String,
        val channelLabel: String,
        val latestSnippet: String,
        val hasPendingSync: Boolean,
        val isFocused: Boolean,
        override val lastActivityMs: Long,
        override val unreadCount: Int = 0
    ) : NexusQuickAccessItem {
        override val key: String = "thread_$threadId"
    }
}

/**
 * Evaluates whether [item] matches a user-typed pill search query across title, category,
 * channel name, thread ID, and latest snippet text.
 */
fun matchesNexusQuickAccessQuery(
    item: NexusQuickAccessItem,
    rawQuery: String
): Boolean {
    val query = rawQuery.trim()
    if (query.isEmpty()) return true
    return when (item) {
        is NexusQuickAccessItem.MainChatItem -> {
            item.title.contains(query, ignoreCase = true) ||
                item.category.contains(query, ignoreCase = true) ||
                item.latestSnippet.contains(query, ignoreCase = true)
        }
        is NexusQuickAccessItem.SyncThreadItem -> {
            item.channelLabel.contains(query, ignoreCase = true) ||
                item.threadId.contains(query, ignoreCase = true) ||
                item.latestSnippet.contains(query, ignoreCase = true)
        }
    }
}

/**
 * Builds up to [maxItems] unified quick-access items sorted deterministically by most recent
 * activity across non-deleted main [ChatSession] records and grouped [ChatThreadMessageEntity]
 * Nexus sync threads (`#multi-gemini-sync`, `#audio-bridge-feed`, etc.), computing per-thread
 * unread notification counts and applying optional [searchQuery] filtering.
 */
fun buildNexusQuickAccessItems(
    chats: List<ChatSession>,
    chatCategoryMap: Map<Long, String> = emptyMap(),
    recentThreadMessages: List<ChatThreadMessageEntity>,
    activeChatId: Long?,
    isOnChatScreen: Boolean,
    focusedSyncThreadId: String? = null,
    isNexusSyncSheetOpen: Boolean = false,
    maxItems: Int = 8,
    recentMessages: List<ChatMessage> = emptyList(),
    chatLastReadMap: Map<Long, Long> = emptyMap(),
    syncThreadLastReadMap: Map<String, Long> = emptyMap(),
    searchQuery: String = ""
): List<NexusQuickAccessItem> {
    if (maxItems <= 0) return emptyList()

    val messagesByChatId = recentMessages
        .asSequence()
        .filter { !it.isDeleted && it.hasPersistableContent }
        .groupBy { it.chatId }

    val chatItems = chats
        .asSequence()
        .filter { !it.isDeleted }
        .map { chat ->
            val resolvedCategory = chatCategoryMap[chat.id]?.trim()?.takeIf { it.isNotBlank() }
                ?: chat.category.trim().ifBlank { "General" }
            val isChatActive = isOnChatScreen && activeChatId == chat.id
            val chatTurns = messagesByChatId[chat.id].orEmpty()
            val latestMsg = chatTurns.maxByOrNull { it.timestamp }
            val lastReadMs = chatLastReadMap[chat.id] ?: 0L
            val computedUnread = if (isChatActive) {
                0
            } else {
                chatTurns.count { it.timestamp > lastReadMs }
            }
            val snippet = latestMsg?.sanitizedTextContent
                ?.takeIf { it.isNotBlank() }
                ?: latestMsg?.attachmentName.orEmpty()
            val latestActivity = maxOf(
                chat.lastUpdatedAt,
                chat.createdAt,
                latestMsg?.timestamp ?: 0L
            )
            NexusQuickAccessItem.MainChatItem(
                chatId = chat.id,
                title = chat.title.trim().ifBlank { "Untitled Chat" },
                category = resolvedCategory,
                isPinned = chat.isPinned,
                isActive = isChatActive,
                lastActivityMs = latestActivity,
                unreadCount = computedUnread,
                latestSnippet = snippet
            )
        }
        .toList()

    val syncThreadItems = recentThreadMessages
        .groupBy { msg ->
            msg.threadId.trim().ifBlank {
                msg.channel.trim().removePrefix("#").ifBlank { "multi_gemini_sync" }
            }
        }
        .mapNotNull { (threadId, turns) ->
            val latest = turns.maxByOrNull { it.timestampMs } ?: return@mapNotNull null
            val rawChannel = latest.channel.trim().ifBlank { "#$threadId" }
            val channelLabel = if (rawChannel.startsWith("#")) rawChannel else "#$rawChannel"
            val isThreadFocused = isNexusSyncSheetOpen && focusedSyncThreadId == threadId
            val lastReadMs = syncThreadLastReadMap[threadId] ?: 0L
            val computedUnread = if (isThreadFocused) {
                0
            } else {
                turns.count { it.timestampMs > lastReadMs }
            }
            NexusQuickAccessItem.SyncThreadItem(
                threadId = threadId,
                channelLabel = channelLabel,
                latestSnippet = latest.content.trim(),
                hasPendingSync = turns.any { !it.syncStatus.equals("SYNCED", ignoreCase = true) },
                isFocused = isThreadFocused,
                lastActivityMs = latest.timestampMs,
                unreadCount = computedUnread
            )
        }

    val cleanQuery = searchQuery.trim()
    return (chatItems + syncThreadItems)
        .asSequence()
        .filter { item -> matchesNexusQuickAccessQuery(item, cleanQuery) }
        .sortedWith(
            compareByDescending<NexusQuickAccessItem> { it.lastActivityMs }
                .thenByDescending { item ->
                    when (item) {
                        is NexusQuickAccessItem.MainChatItem -> item.isActive || item.isPinned
                        is NexusQuickAccessItem.SyncThreadItem -> item.isFocused || item.hasPendingSync
                    }
                }
                .thenBy { it.key }
        )
        .take(maxItems)
        .toList()
}

/**
 * Top-level persistent host for the Floating Translucent Nexus Quick-Access Bar on the
 * Samsung Galaxy Note 20 5G (`SM-N981U`).
 *
 * Appears on [Screen.Home] and [Screen.Chat], floats cleanly above bottom status/composer bars,
 * keeps pill search accessible above the software keyboard when pill search is active, and tucks
 * automatically when typing in the chat composer or when an expanded Nexus bottom swipe-sheet is open.
 */
@Composable
fun NexusQuickAccessBarHost(
    mainViewModel: MainViewModel,
    nexusViewModel: NexusWorkspaceViewModel,
    currentScreen: Screen,
    effectiveTheme: AppTheme,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val density = LocalDensity.current

    val isQuickBarVisible by AppSettingsManager.nexusQuickBarVisible.collectAsStateWithLifecycle()
    val isCollapsed by AppSettingsManager.nexusQuickBarCollapsed.collectAsStateWithLifecycle()
    val chatLastReadMap by AppSettingsManager.chatLastReadMap.collectAsStateWithLifecycle()
    val syncThreadLastReadMap by AppSettingsManager.syncThreadLastReadMap.collectAsStateWithLifecycle()

    val chats by mainViewModel.allChats.collectAsStateWithLifecycle()
    val allMessages by mainViewModel.allMessages.collectAsStateWithLifecycle()
    val currentChatId by mainViewModel.currentChatId.collectAsStateWithLifecycle()
    val chatCategoryMap by AppSettingsManager.chatCategoryMap.collectAsStateWithLifecycle()
    val defaultPersistence by mainViewModel.defaultPersistenceEnabled.collectAsStateWithLifecycle()

    val recentThreadMessages by nexusViewModel.recentThreadMessages.collectAsStateWithLifecycle()
    val focusedSyncThreadId by nexusViewModel.focusedSyncThreadId.collectAsStateWithLifecycle()
    val pendingSyncCount by nexusViewModel.pendingSyncCount.collectAsStateWithLifecycle()
    val nexusPosture by nexusViewModel.posture.collectAsStateWithLifecycle()
    val isNexusTabVisible by nexusViewModel.isTabVisible.collectAsStateWithLifecycle()
    val selectedNexusTab by nexusViewModel.selectedTab.collectAsStateWithLifecycle()

    var isSearchExpanded by rememberSaveable { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }

    val isEligibleScreen = currentScreen is Screen.Home || currentScreen is Screen.Chat
    val isImeOpen = WindowInsets.ime.getBottom(density) > 0
    val isNexusBottomSheetExpanded = isNexusTabVisible && (
        nexusPosture == NexusOverlayPosture.SWIPE_SHEET_COLLAPSED ||
            nexusPosture == NexusOverlayPosture.SWIPE_SHEET_HALF ||
            nexusPosture == NexusOverlayPosture.SWIPE_SHEET_FULL
        )
    val isNexusFloatingOpen = isNexusTabVisible && nexusPosture == NexusOverlayPosture.FLOATING_WINDOW
    val isNexusSyncSheetOpen = isNexusTabVisible &&
        nexusPosture != NexusOverlayPosture.MINIMIZED_PILL &&
        selectedNexusTab == NexusWorkspaceTab.SYNC_DIAGNOSTICS

    // Auto-mark currently open main chat as read when viewing it
    val activeViewingChatId = (currentScreen as? Screen.Chat)?.chatId ?: currentChatId?.takeIf { currentScreen is Screen.Chat }
    LaunchedEffect(currentScreen, activeViewingChatId, allMessages) {
        if (currentScreen is Screen.Chat && activeViewingChatId != null && activeViewingChatId > 0L) {
            val latestTs = allMessages
                .asSequence()
                .filter { it.chatId == activeViewingChatId && !it.isDeleted }
                .maxOfOrNull { it.timestamp } ?: 0L
            AppSettingsManager.markChatRead(
                context = context,
                chatId = activeViewingChatId,
                timestampMs = maxOf(System.currentTimeMillis(), latestTs)
            )
        }
    }

    // Auto-mark currently focused Nexus sync thread as read when viewing it
    LaunchedEffect(isNexusSyncSheetOpen, focusedSyncThreadId, recentThreadMessages) {
        val activeThread = focusedSyncThreadId?.trim()
        if (isNexusSyncSheetOpen && !activeThread.isNullOrBlank()) {
            val latestSyncTs = recentThreadMessages
                .asSequence()
                .filter { msg ->
                    val resolved = msg.threadId.trim().ifBlank {
                        msg.channel.trim().removePrefix("#").ifBlank { "multi_gemini_sync" }
                    }
                    resolved == activeThread
                }
                .maxOfOrNull { it.timestampMs } ?: 0L
            AppSettingsManager.markSyncThreadRead(
                context = context,
                threadId = activeThread,
                timestampMs = maxOf(System.currentTimeMillis(), latestSyncTs)
            )
        }
    }

    // Keep bar visible above IME when the user is actively typing inside the pill search strip;
    // otherwise auto-hide when IME opens for standard chat composition.
    val shouldDisplayBar = isQuickBarVisible &&
        isEligibleScreen &&
        (!isImeOpen || isSearchExpanded) &&
        !isNexusBottomSheetExpanded

    val systemDark = isSystemInDarkTheme()
    val isDarkGlass = when (effectiveTheme) {
        AppTheme.LIGHT -> false
        AppTheme.DARK -> true
        AppTheme.SYSTEM -> systemDark
    }

    val quickItems = remember(
        chats,
        chatCategoryMap,
        recentThreadMessages,
        allMessages,
        chatLastReadMap,
        syncThreadLastReadMap,
        currentChatId,
        currentScreen,
        focusedSyncThreadId,
        isNexusSyncSheetOpen,
        searchQuery
    ) {
        buildNexusQuickAccessItems(
            chats = chats,
            chatCategoryMap = chatCategoryMap,
            recentThreadMessages = recentThreadMessages,
            activeChatId = activeViewingChatId ?: currentChatId,
            isOnChatScreen = currentScreen is Screen.Chat,
            focusedSyncThreadId = focusedSyncThreadId,
            isNexusSyncSheetOpen = isNexusSyncSheetOpen,
            maxItems = 8,
            recentMessages = allMessages,
            chatLastReadMap = chatLastReadMap,
            syncThreadLastReadMap = syncThreadLastReadMap,
            searchQuery = searchQuery
        )
    }

    val endClearance = if (currentScreen is Screen.Home && !isCollapsed && !isSearchExpanded) 84.dp else 12.dp

    androidx.compose.foundation.layout.BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .then(if (isSearchExpanded && isImeOpen) Modifier.imePadding() else Modifier),
        contentAlignment = if (isCollapsed) Alignment.BottomStart else Alignment.BottomCenter
    ) {
        val isCompactLandscape = com.example.ui.components.isCompactPhoneLandscape(maxWidth, maxHeight)
        val bottomClearance = when {
            isSearchExpanded && isImeOpen -> 8.dp
            currentScreen is Screen.Chat -> 148.dp
            else -> 60.dp
        }
        AnimatedVisibility(
            visible = shouldDisplayBar && (!isCompactLandscape || isSearchExpanded),
            enter = fadeIn(tween(180)) + slideInVertically(tween(200)) { it / 2 },
            exit = fadeOut(tween(150)) + slideOutVertically(tween(180)) { it / 2 },
            modifier = Modifier.padding(
                start = 12.dp,
                end = endClearance,
                bottom = bottomClearance
            )
        ) {
            NexusQuickAccessBottomBar(
                items = quickItems,
                isCollapsed = isCollapsed,
                pendingSyncCount = pendingSyncCount,
                isNexusActive = isNexusFloatingOpen || isNexusBottomSheetExpanded,
                isDarkTheme = isDarkGlass,
                onSelectMainChat = { targetChatId ->
                    val latestTs = allMessages
                        .asSequence()
                        .filter { it.chatId == targetChatId && !it.isDeleted }
                        .maxOfOrNull { it.timestamp } ?: 0L
                    AppSettingsManager.markChatRead(
                        context = context,
                        chatId = targetChatId,
                        timestampMs = maxOf(System.currentTimeMillis(), latestTs)
                    )
                    mainViewModel.openChat(targetChatId)
                },
                onSelectSyncThread = { targetThreadId ->
                    val latestSyncTs = recentThreadMessages
                        .asSequence()
                        .filter { msg ->
                            val resolved = msg.threadId.trim().ifBlank {
                                msg.channel.trim().removePrefix("#").ifBlank { "multi_gemini_sync" }
                            }
                            resolved == targetThreadId
                        }
                        .maxOfOrNull { it.timestampMs } ?: 0L
                    AppSettingsManager.markSyncThreadRead(
                        context = context,
                        threadId = targetThreadId,
                        timestampMs = maxOf(System.currentTimeMillis(), latestSyncTs)
                    )
                    nexusViewModel.openSyncThreadFromQuickBar(targetThreadId)
                },
                onToggleNexusWorkspace = {
                    nexusViewModel.toggleQuickWorkspaceSheet()
                },
                onToggleCollapsed = {
                    if (!isCollapsed) {
                        isSearchExpanded = false
                        searchQuery = ""
                    }
                    AppSettingsManager.toggleNexusQuickBarCollapsed(context)
                },
                onCreateFirstChat = {
                    val freshChat = ChatSession(
                        title = "Nexus Quick Chat",
                        wakeWord = "Hey Gemini",
                        isDefaultWakeChat = chats.none { !it.isDeleted },
                        isPersistent = defaultPersistence,
                        category = "Projects"
                    )
                    mainViewModel.saveChat(freshChat) { createdId ->
                        AppSettingsManager.markChatRead(context, createdId, System.currentTimeMillis())
                        mainViewModel.openChat(createdId)
                    }
                },
                isSearchExpanded = isSearchExpanded,
                onToggleSearchExpanded = {
                    val next = !isSearchExpanded
                    isSearchExpanded = next
                    if (!next) {
                        searchQuery = ""
                    }
                },
                searchQuery = searchQuery,
                onSearchQueryChange = { searchQuery = it }
            )
        }
    }
}

/**
 * Stateless, testable Frosted Obsidian Glass Quick-Access Bottom Bar composable with:
 * - Color-coded unread count badges per main chat category / Nexus sync thread.
 * - Small persistent bar search icon that expands a docked glass search strip right above the pills
 *   to filter displayed recent chat pills in real time.
 */
@Composable
fun NexusQuickAccessBottomBar(
    items: List<NexusQuickAccessItem>,
    isCollapsed: Boolean,
    pendingSyncCount: Int,
    isNexusActive: Boolean,
    isDarkTheme: Boolean = true,
    onSelectMainChat: (Long) -> Unit,
    onSelectSyncThread: (String) -> Unit,
    onToggleNexusWorkspace: () -> Unit,
    onToggleCollapsed: () -> Unit,
    onCreateFirstChat: () -> Unit,
    modifier: Modifier = Modifier,
    isSearchExpanded: Boolean? = null,
    onToggleSearchExpanded: (() -> Unit)? = null,
    searchQuery: String? = null,
    onSearchQueryChange: ((String) -> Unit)? = null
) {
    val glassContainerColor = if (isDarkTheme) NexusQuickBarGlassDark else NexusQuickBarGlassLight
    val glassBorderColor = if (isDarkTheme) NexusQuickBarBorderDark else NexusQuickBarBorderLight
    val primaryContentColor = if (isDarkTheme) ConflictTextPrimary else MaterialTheme.colorScheme.onSurface

    var internalSearchExpanded by rememberSaveable { mutableStateOf(false) }
    var internalSearchQuery by rememberSaveable { mutableStateOf("") }

    val effectiveSearchExpanded = isSearchExpanded ?: internalSearchExpanded
    val effectiveSearchQuery = searchQuery ?: internalSearchQuery

    val handleToggleSearch: () -> Unit = {
        if (onToggleSearchExpanded != null) {
            onToggleSearchExpanded()
        } else {
            val next = !internalSearchExpanded
            internalSearchExpanded = next
            if (!next) {
                internalSearchQuery = ""
                onSearchQueryChange?.invoke("")
            }
        }
    }

    val handleQueryChange: (String) -> Unit = { updated ->
        if (onSearchQueryChange != null) {
            onSearchQueryChange(updated)
        } else {
            internalSearchQuery = updated
        }
    }

    val filteredItems = remember(items, effectiveSearchQuery) {
        if (effectiveSearchQuery.isBlank()) {
            items
        } else {
            items.filter { matchesNexusQuickAccessQuery(it, effectiveSearchQuery) }
        }
    }

    val totalUnreadCount = remember(items) {
        items.sumOf { it.unreadCount.coerceAtLeast(0) }
    }

    AnimatedContent(
        targetState = isCollapsed,
        transitionSpec = { fadeIn(tween(160)) togetherWith fadeOut(tween(140)) },
        label = "nexus_quick_bar_collapse_transition",
        modifier = modifier
    ) { collapsed ->
        if (collapsed) {
            val expandDesc = stringResource(R.string.nexus_quick_bar_expand_desc)
            Surface(
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .minimumInteractiveComponentSize()
                    .clip(RoundedCornerShape(24.dp))
                    .semantics {
                        contentDescription = expandDesc
                        role = Role.Button
                    }
                    .clickable(onClickLabel = expandDesc, onClick = onToggleCollapsed)
                    .testTag("nexus_quick_bar_expand_pill"),
                shape = RoundedCornerShape(24.dp),
                color = glassContainerColor,
                border = BorderStroke(1.dp, glassBorderColor),
                shadowElevation = 8.dp,
                tonalElevation = 6.dp
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Workspaces,
                        contentDescription = null,
                        tint = NexusQuickBarActiveChatBorder,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = stringResource(R.string.nexus_quick_bar_collapsed_label),
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        ),
                        color = primaryContentColor,
                        maxLines = 1
                    )
                    if (totalUnreadCount > 0) {
                        UnreadCountPillBadge(
                            count = totalUnreadCount,
                            badgeColor = NexusQuickBarActiveChatBorder,
                            testTag = "nexus_quick_bar_collapsed_unread_badge"
                        )
                    } else if (items.isNotEmpty()) {
                        Badge(
                            containerColor = NexusQuickBarActiveChatFill,
                            contentColor = primaryContentColor
                        ) {
                            Text(
                                text = items.size.toString(),
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    Icon(
                        imageVector = Icons.Default.ExpandLess,
                        contentDescription = null,
                        tint = primaryContentColor.copy(alpha = 0.8f),
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        } else {
            val toggleWorkspaceDesc = stringResource(R.string.nexus_quick_bar_toggle_workspace_desc)
            val collapseDesc = stringResource(R.string.nexus_quick_bar_collapse_desc)
            val searchToggleDesc = stringResource(R.string.nexus_quick_bar_search_toggle_desc)
            val searchPlaceholder = stringResource(R.string.nexus_quick_bar_search_placeholder)
            val searchClearDesc = stringResource(R.string.nexus_quick_bar_search_clear_desc)
            val focusRequester = remember { FocusRequester() }
            val focusManager = LocalFocusManager.current

            LaunchedEffect(effectiveSearchExpanded) {
                if (effectiveSearchExpanded) {
                    runCatching { focusRequester.requestFocus() }
                }
            }

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                // Docked Frosted-Glass Pill Search Strip right above the persistent bar
                AnimatedVisibility(
                    visible = effectiveSearchExpanded,
                    enter = fadeIn(tween(150)) + expandVertically(tween(170)),
                    exit = fadeOut(tween(130)) + shrinkVertically(tween(150))
                ) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("nexus_quick_bar_search_strip"),
                        shape = RoundedCornerShape(20.dp),
                        color = glassContainerColor,
                        border = BorderStroke(1.dp, NexusQuickBarActiveChatBorder.copy(alpha = 0.72f)),
                        shadowElevation = 8.dp,
                        tonalElevation = 6.dp
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 14.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Search,
                                contentDescription = null,
                                tint = NexusQuickBarActiveChatBorder,
                                modifier = Modifier.size(16.dp)
                            )
                            Box(
                                modifier = Modifier.weight(1f),
                                contentAlignment = Alignment.CenterStart
                            ) {
                                if (effectiveSearchQuery.isEmpty()) {
                                    Text(
                                        text = searchPlaceholder,
                                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                                        color = primaryContentColor.copy(alpha = 0.55f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                BasicTextField(
                                    value = effectiveSearchQuery,
                                    onValueChange = handleQueryChange,
                                    singleLine = true,
                                    textStyle = TextStyle(
                                        color = primaryContentColor,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium
                                    ),
                                    cursorBrush = SolidColor(NexusQuickBarActiveChatBorder),
                                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                    keyboardActions = KeyboardActions(
                                        onSearch = { focusManager.clearFocus() }
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .focusRequester(focusRequester)
                                        .testTag("nexus_quick_bar_search_input")
                                )
                            }
                            if (effectiveSearchQuery.isNotBlank()) {
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = NexusQuickBarActiveChatFill
                                ) {
                                    Text(
                                        text = filteredItems.size.toString(),
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold
                                        ),
                                        color = NexusQuickBarActiveChatBorder,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                            }
                            IconButton(
                                onClick = {
                                    if (effectiveSearchQuery.isNotEmpty()) {
                                        handleQueryChange("")
                                    } else {
                                        focusManager.clearFocus()
                                        handleToggleSearch()
                                    }
                                },
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("nexus_quick_bar_search_clear_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = searchClearDesc,
                                    tint = primaryContentColor.copy(alpha = 0.82f),
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                }

                // Main Persistent Frosted Glass Pill Bar
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 52.dp)
                        .testTag("nexus_quick_bar_container"),
                    shape = RoundedCornerShape(24.dp),
                    color = glassContainerColor,
                    border = BorderStroke(1.dp, glassBorderColor),
                    shadowElevation = 8.dp,
                    tonalElevation = 6.dp
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        // Leading Nexus Workspace Quick Toggle (>= 48.dp touch target)
                        IconButton(
                            onClick = onToggleNexusWorkspace,
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("nexus_quick_bar_workspace_toggle")
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Box(
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(CircleShape)
                                        .background(
                                            if (isNexusActive) {
                                                NexusQuickBarSyncThreadFill
                                            } else {
                                                NexusQuickBarActiveChatFill
                                            }
                                        ),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Workspaces,
                                        contentDescription = toggleWorkspaceDesc,
                                        tint = if (isNexusActive) {
                                            NexusQuickBarSyncThreadBorder
                                        } else {
                                            NexusQuickBarActiveChatBorder
                                        },
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                if (pendingSyncCount > 0) {
                                    Badge(
                                        containerColor = NexusQuickBarSyncThreadBorder,
                                        modifier = Modifier.align(Alignment.TopEnd)
                                    ) {
                                        Text(
                                            text = pendingSyncCount.coerceAtMost(99).toString(),
                                            fontSize = 9.sp,
                                            color = Color.White
                                        )
                                    }
                                }
                            }
                        }

                        // Center Horizontally Scrollable Recent Chats & Sync Threads Strip
                        LazyRow(
                            modifier = Modifier
                                .weight(1f)
                                .testTag("nexus_quick_bar_list"),
                            contentPadding = PaddingValues(horizontal = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (items.isEmpty() && effectiveSearchQuery.isBlank()) {
                                item(key = "empty_new_chat_action") {
                                    val newChatLabel = stringResource(R.string.nexus_quick_bar_empty_new_chat)
                                    QuickAccessActionChip(
                                        label = newChatLabel,
                                        isDarkTheme = isDarkTheme,
                                        primaryContentColor = primaryContentColor,
                                        onClick = onCreateFirstChat,
                                        modifier = Modifier.testTag("nexus_quick_bar_empty_new_chat")
                                    )
                                }
                            } else if (filteredItems.isEmpty()) {
                                item(key = "search_no_matches_indicator") {
                                    Text(
                                        text = stringResource(R.string.nexus_quick_bar_search_no_matches),
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Medium
                                        ),
                                        color = primaryContentColor.copy(alpha = 0.72f),
                                        maxLines = 1,
                                        modifier = Modifier
                                            .padding(horizontal = 8.dp, vertical = 6.dp)
                                            .testTag("nexus_quick_bar_search_empty")
                                    )
                                }
                            } else {
                                items(items = filteredItems, key = { it.key }) { item ->
                                    when (item) {
                                        is NexusQuickAccessItem.MainChatItem -> {
                                            MainChatQuickPill(
                                                item = item,
                                                isDarkTheme = isDarkTheme,
                                                primaryContentColor = primaryContentColor,
                                                onClick = { onSelectMainChat(item.chatId) }
                                            )
                                        }

                                        is NexusQuickAccessItem.SyncThreadItem -> {
                                            SyncThreadQuickPill(
                                                item = item,
                                                isDarkTheme = isDarkTheme,
                                                primaryContentColor = primaryContentColor,
                                                onClick = { onSelectSyncThread(item.threadId) }
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        // Compact Search Toggle Icon inside Persistent Bar (>= 48.dp touch target)
                        IconButton(
                            onClick = handleToggleSearch,
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("nexus_quick_bar_search_toggle")
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(30.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (effectiveSearchExpanded || effectiveSearchQuery.isNotBlank()) {
                                            NexusQuickBarActiveChatFill
                                        } else {
                                            Color.Transparent
                                        }
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Search,
                                    contentDescription = searchToggleDesc,
                                    tint = if (effectiveSearchExpanded || effectiveSearchQuery.isNotBlank()) {
                                        NexusQuickBarActiveChatBorder
                                    } else {
                                        primaryContentColor.copy(alpha = 0.82f)
                                    },
                                    modifier = Modifier.size(17.dp)
                                )
                            }
                        }

                        // Trailing Collapse-to-Capsule Button (>= 48.dp touch target)
                        IconButton(
                            onClick = onToggleCollapsed,
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("nexus_quick_bar_collapse_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.ExpandMore,
                                contentDescription = collapseDesc,
                                tint = primaryContentColor.copy(alpha = 0.82f),
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * High-contrast color-coded unread message count capsule rendered on chat and sync pills.
 */
@Composable
private fun UnreadCountPillBadge(
    count: Int,
    badgeColor: Color,
    testTag: String,
    modifier: Modifier = Modifier
) {
    if (count <= 0) return
    val formattedCount = if (count > 99) "99+" else count.toString()
    val luminance = (0.299f * badgeColor.red) + (0.587f * badgeColor.green) + (0.114f * badgeColor.blue)
    val labelColor = if (luminance > 0.56f) Color(0xFF06101A) else Color.White
    val unreadDesc = stringResource(R.string.nexus_quick_bar_unread_badge_desc, count)

    Text(
        text = formattedCount,
        style = MaterialTheme.typography.labelSmall.copy(
            fontSize = 10.sp,
            lineHeight = 11.sp,
            fontWeight = FontWeight.ExtraBold
        ),
        color = labelColor,
        maxLines = 1,
        modifier = modifier
            .clip(CircleShape)
            .background(badgeColor)
            .semantics { contentDescription = unreadDesc }
            .testTag(testTag)
            .padding(horizontal = 5.5.dp, vertical = 1.5.dp)
    )
}

@Composable
private fun MainChatQuickPill(
    item: NexusQuickAccessItem.MainChatItem,
    isDarkTheme: Boolean,
    primaryContentColor: Color,
    onClick: () -> Unit
) {
    val accentDotColor = categoryAccentColor(item.category)
    val inactiveFill = if (isDarkTheme) NexusQuickBarInactivePillDark else NexusQuickBarInactivePillLight
    val containerColor = if (item.isActive) NexusQuickBarActiveChatFill else inactiveFill
    val borderColor = when {
        item.isActive -> NexusQuickBarActiveChatBorder
        item.unreadCount > 0 -> accentDotColor.copy(alpha = 0.78f)
        else -> primaryContentColor.copy(alpha = 0.16f)
    }

    Box(
        modifier = Modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(18.dp))
            .semantics {
                contentDescription = if (item.unreadCount > 0) {
                    "${item.title}, ${item.unreadCount} unread"
                } else {
                    item.title
                }
                role = Role.Button
            }
            .clickable(onClickLabel = item.title, onClick = onClick)
            .testTag("nexus_quick_bar_chat_${item.chatId}"),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = containerColor,
            border = BorderStroke(if (item.isActive || item.unreadCount > 0) 1.25.dp else 1.dp, borderColor)
        ) {
            Row(
                modifier = Modifier
                    .widthIn(max = 162.dp)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(if (item.isActive) NexusQuickBarActiveChatBorder else accentDotColor)
                )
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontSize = 12.sp,
                        fontWeight = if (item.isActive || item.unreadCount > 0) FontWeight.Bold else FontWeight.Medium
                    ),
                    color = primaryContentColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (item.isPinned) {
                    Icon(
                        imageVector = Icons.Default.PushPin,
                        contentDescription = null,
                        tint = accentDotColor,
                        modifier = Modifier.size(11.dp)
                    )
                }
                if (item.unreadCount > 0 && !item.isActive) {
                    UnreadCountPillBadge(
                        count = item.unreadCount,
                        badgeColor = accentDotColor,
                        testTag = "nexus_quick_bar_unread_badge_chat_${item.chatId}"
                    )
                }
            }
        }
    }
}

@Composable
private fun SyncThreadQuickPill(
    item: NexusQuickAccessItem.SyncThreadItem,
    isDarkTheme: Boolean,
    primaryContentColor: Color,
    onClick: () -> Unit
) {
    val inactiveFill = if (isDarkTheme) NexusQuickBarInactivePillDark else NexusQuickBarInactivePillLight
    val containerColor = if (item.isFocused) {
        NexusQuickBarSyncThreadFill
    } else {
        NexusQuickBarSyncThreadFill.copy(alpha = 0.14f).let {
            if (isDarkTheme) it else inactiveFill
        }
    }
    val borderColor = if (item.isFocused || item.hasPendingSync || item.unreadCount > 0) {
        NexusQuickBarSyncThreadBorder
    } else {
        NexusQuickBarSyncThreadBorder.copy(alpha = 0.55f)
    }
    val displayText = stringResource(R.string.nexus_quick_bar_sync_thread_prefix, item.channelLabel)

    Box(
        modifier = Modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(18.dp))
            .semantics {
                contentDescription = if (item.unreadCount > 0) {
                    "$displayText, ${item.unreadCount} unread"
                } else {
                    displayText
                }
                role = Role.Button
            }
            .clickable(onClickLabel = displayText, onClick = onClick)
            .testTag("nexus_quick_bar_thread_${item.threadId}"),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = containerColor,
            border = BorderStroke(if (item.isFocused || item.unreadCount > 0) 1.25.dp else 1.dp, borderColor)
        ) {
            Row(
                modifier = Modifier
                    .widthIn(max = 172.dp)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Sync,
                    contentDescription = null,
                    tint = NexusQuickBarSyncThreadBorder,
                    modifier = Modifier.size(13.dp)
                )
                Text(
                    text = item.channelLabel,
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontSize = 12.sp,
                        fontWeight = if (item.isFocused || item.unreadCount > 0) FontWeight.Bold else FontWeight.SemiBold
                    ),
                    color = primaryContentColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (item.unreadCount > 0 && !item.isFocused) {
                    UnreadCountPillBadge(
                        count = item.unreadCount,
                        badgeColor = NexusQuickBarSyncThreadBorder,
                        testTag = "nexus_quick_bar_unread_badge_thread_${item.threadId}"
                    )
                } else if (item.hasPendingSync) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(NexusQuickBarSyncThreadBorder)
                    )
                }
            }
        }
    }
}

@Composable
private fun QuickAccessActionChip(
    label: String,
    isDarkTheme: Boolean,
    primaryContentColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val fill = if (isDarkTheme) NexusQuickBarInactivePillDark else NexusQuickBarInactivePillLight
    Box(
        modifier = modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(18.dp))
            .semantics {
                contentDescription = label
                role = Role.Button
            }
            .clickable(onClickLabel = label, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = fill,
            border = BorderStroke(1.dp, NexusQuickBarActiveChatBorder.copy(alpha = 0.65f))
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Add,
                    contentDescription = null,
                    tint = NexusQuickBarActiveChatBorder,
                    modifier = Modifier.size(14.dp)
                )
                Spacer(modifier = Modifier.width(1.dp))
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    ),
                    color = primaryContentColor,
                    maxLines = 1
                )
            }
        }
    }
}
