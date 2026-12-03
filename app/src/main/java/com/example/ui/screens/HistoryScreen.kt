package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.data.model.ChatMessage
import com.example.data.model.ChatSession
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.components.PinnedTurnsSheet
import com.example.ui.components.WakeWordSessionBarChartCard
import com.example.ui.components.WeeklyActivityHeatmapCard
import com.example.ui.components.computeWeeklyActivityHeatmap
import com.example.ui.components.getIconForName
import com.example.util.LocalPinnedTurnsStore
import com.example.util.PinnedTurnRecord
import com.example.util.VoiceCommandHistoryEntry
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val MAX_HISTORY_RENDER_ITEMS = 150

enum class HistoryViewTab {
    CONVERSATIONS,
    MESSAGES
}

@Suppress("USELESS_ELVIS")
private fun safeText(value: String?, fallback: String = ""): String {
    return try {
        (value ?: fallback).trim().ifBlank { fallback }
    } catch (_: Throwable) {
        fallback
    }
}

private fun parseSafeAccentColor(hex: String?): Color {
    if (hex.isNullOrBlank()) return Color(0xFF38BDF8)
    return try {
        Color(android.graphics.Color.parseColor(hex.trim()))
    } catch (_: Throwable) {
        Color(0xFF38BDF8)
    }
}

private fun formatSafeHistoryTime(timestamp: Long?): String {
    return try {
        val raw = timestamp ?: 0L
        val safeTs = if (raw > 0L) raw else System.currentTimeMillis()
        val sdf = SimpleDateFormat("MMM d, h:mm a", Locale.getDefault())
        sdf.format(Date(safeTs))
    } catch (_: Throwable) {
        "Just now"
    }
}

fun buildHighlightedSnippet(
    text: String,
    query: String,
    highlightBackground: Color,
    highlightContentColor: Color
): AnnotatedString {
    val cleanQuery = query.trim()
    if (cleanQuery.isBlank() || text.isBlank()) {
        return AnnotatedString(text)
    }
    return buildAnnotatedString {
        append(text)
        var startIndex = 0
        while (startIndex < text.length) {
            val matchIndex = text.indexOf(cleanQuery, startIndex = startIndex, ignoreCase = true)
            if (matchIndex < 0) break
            val endIndex = (matchIndex + cleanQuery.length).coerceAtMost(text.length)
            addStyle(
                style = SpanStyle(
                    background = highlightBackground,
                    color = highlightContentColor,
                    fontWeight = FontWeight.Bold
                ),
                start = matchIndex,
                end = endIndex
            )
            startIndex = endIndex.coerceAtLeast(matchIndex + 1)
        }
    }
}

private data class HistoryConversationSummary(
    val chat: ChatSession,
    val category: String,
    val messageCount: Int,
    val matchedMessageCount: Int,
    val latestTimestamp: Long,
    val previewText: String
)

private sealed interface SafeHistoryState {
    data class Ready(
        val conversations: List<HistoryConversationSummary>,
        val messages: List<ChatMessage>,
        val voiceCommands: List<VoiceCommandHistoryEntry>,
        val chatMap: Map<Long, ChatSession>,
        val allVisibleMessages: List<ChatMessage>
    ) : SafeHistoryState

    data class Unavailable(val reason: String = "History unavailable") : SafeHistoryState
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistoryScreen(
    messages: List<ChatMessage>?,
    chats: List<ChatSession>?,
    onBack: () -> Unit,
    onDeleteMessage: (Long) -> Unit,
    onNavigateToChat: (Long) -> Unit,
    onClearCorruptedHistory: () -> Unit = {},
    onShareLogsAsJson: () -> Unit = {},
    onShareLogsAsCsv: () -> Unit = {},
    onOpenBackupExportDialog: (() -> Unit)? = null,
    sessionStatisticsState: com.example.ui.SessionStatisticsUiState? = null,
    onSelectStatisticsDateRange: ((com.example.ui.components.StatisticsDateRange) -> Unit)? = null,
    voiceCommands: List<VoiceCommandHistoryEntry>? = emptyList(),
    onDeleteVoiceCommand: (String) -> Unit = {},
    onOpenVoiceInteractionHistory: (() -> Unit)? = null,
    hasHistoryError: Boolean = false,
    onJumpToMessage: (Long, Long) -> Unit = { chatId, _ -> onNavigateToChat(chatId) },
    onSearchMessages: (suspend (String, String) -> List<ChatMessage>)? = null,
    chatCategoryMap: Map<Long, String> = emptyMap(),
    availableCategories: List<String> = listOf("Work", "Personal", "Projects", "Research"),
    onInsertPinnedTextIntoDraft: ((chatId: Long, text: String) -> Unit)? = null,
    onReSendPinnedText: ((chatId: Long, text: String) -> Unit)? = null,
    onOpenImportExportHub: (() -> Unit)? = null
) {
    BackHandler { onBack() }

    val context = LocalContext.current
    val allPinnedTurns by LocalPinnedTurnsStore.pinnedTurns.collectAsStateWithLifecycle()
    val pinnedByMessageId = remember(allPinnedTurns) {
        allPinnedTurns.filter { it.isPinned }.associateBy { it.id }
    }
    var showPinnedTurnsSheet by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        LocalPinnedTurnsStore.ensureLoadedSynchronously(context)
    }

    var searchQuery by rememberSaveable { mutableStateOf("") }
    var selectedTab by rememberSaveable { mutableStateOf(HistoryViewTab.CONVERSATIONS) }
    var senderFilter by rememberSaveable { mutableStateOf("ALL") }
    var selectedCategoryFilter by rememberSaveable { mutableStateOf("ALL") }
    var dbSearchResults by remember { mutableStateOf<List<ChatMessage>?>(null) }
    var isSearchingDb by remember { mutableStateOf(false) }
    var selectedDetailChatId by rememberSaveable { mutableStateOf<Long?>(null) }

    LaunchedEffect(searchQuery, senderFilter, onSearchMessages) {
        val cleanQuery = safeText(searchQuery)
        if (onSearchMessages != null && cleanQuery.isNotBlank()) {
            isSearchingDb = true
            delay(140L)
            dbSearchResults = runCatching {
                onSearchMessages(cleanQuery, senderFilter)
            }.getOrNull()
            isSearchingDb = false
        } else {
            dbSearchResults = null
            isSearchingDb = false
        }
    }

    val safeState: SafeHistoryState = remember(
        messages,
        chats,
        voiceCommands,
        searchQuery,
        senderFilter,
        selectedCategoryFilter,
        dbSearchResults,
        chatCategoryMap,
        hasHistoryError
    ) {
        if (hasHistoryError || messages == null) {
            SafeHistoryState.Unavailable("History unavailable")
        } else {
            try {
                val query = safeText(searchQuery)
                val safeChatList = (chats ?: emptyList()).filterNotNull()
                val safeChatMap = safeChatList.associateBy { it.id }

                val allValidMessages = messages
                    .asSequence()
                    .filterNotNull()
                    .filter { msg ->
                        val content = safeText(msg.content)
                        val hasValidText = content.isNotBlank() && !ChatMessage.isLegacyAudioPlaceholder(content)
                        val hasNonAudioAttachment = !safeText(msg.attachmentName).isBlank() && !msg.isAudioPlaceholderAttachment
                        hasValidText || hasNonAudioAttachment
                    }
                    .toList()

                val rawMessageSource = if (query.isNotBlank() && dbSearchResults != null) {
                    dbSearchResults!!
                } else {
                    allValidMessages
                }

                val filteredMessages = rawMessageSource
                    .asSequence()
                    .filterNotNull()
                    .filter { msg ->
                        val content = safeText(msg.content)
                        val hasValidText = content.isNotBlank() && !ChatMessage.isLegacyAudioPlaceholder(content)
                        val hasNonAudioAttachment = !safeText(msg.attachmentName).isBlank() && !msg.isAudioPlaceholderAttachment
                        if (!hasValidText && !hasNonAudioAttachment) {
                            return@filter false
                        }
                        val matchesSender = when (senderFilter) {
                            "user" -> safeText(msg.sender, "user").equals("user", ignoreCase = true)
                            "model" -> !safeText(msg.sender, "user").equals("user", ignoreCase = true)
                            else -> true
                        }
                        if (!matchesSender) return@filter false

                        val cat = chatCategoryMap[msg.chatId] ?: "General"
                        if (selectedCategoryFilter != "ALL" && !cat.equals(selectedCategoryFilter, ignoreCase = true)) {
                            return@filter false
                        }

                        if (query.isBlank() || dbSearchResults != null) {
                            true
                        } else {
                            content.contains(query, ignoreCase = true) ||
                                safeText(msg.attachmentName).contains(query, ignoreCase = true) ||
                                safeText(safeChatMap[msg.chatId]?.title).contains(query, ignoreCase = true)
                        }
                    }
                    .sortedByDescending { it.timestamp }
                    .take(MAX_HISTORY_RENDER_ITEMS)
                    .toList()

                val messagesByChatId = allValidMessages.groupBy { it.chatId }
                val filteredMatchesByChatId = filteredMessages.groupBy { it.chatId }

                val conversations = safeChatList
                    .mapNotNull { chat ->
                        val category = chatCategoryMap[chat.id] ?: "General"
                        if (selectedCategoryFilter != "ALL" && !category.equals(selectedCategoryFilter, ignoreCase = true)) {
                            return@mapNotNull null
                        }
                        val chatMessages = messagesByChatId[chat.id].orEmpty()
                        val matchedForChat = filteredMatchesByChatId[chat.id].orEmpty()
                        val titleOrWakeMatches = query.isBlank() ||
                            safeText(chat.title).contains(query, ignoreCase = true) ||
                            safeText(chat.wakeWord).contains(query, ignoreCase = true) ||
                            category.contains(query, ignoreCase = true)

                        if (query.isNotBlank() && !titleOrWakeMatches && matchedForChat.isEmpty()) {
                            return@mapNotNull null
                        }

                        val latestMsg = (if (query.isNotBlank() && matchedForChat.isNotEmpty()) matchedForChat else chatMessages)
                            .maxByOrNull { it.timestamp }
                        val latestTs = maxOf(chat.lastUpdatedAt, latestMsg?.timestamp ?: 0L)
                        val preview = latestMsg?.sanitizedTextContent?.ifBlank {
                            latestMsg.attachmentName?.let { "Attached: $it" }.orEmpty()
                        } ?: "Wake trigger: \"${chat.wakeWord}\""

                        HistoryConversationSummary(
                            chat = chat,
                            category = category,
                            messageCount = chatMessages.size,
                            matchedMessageCount = if (query.isBlank()) 0 else matchedForChat.size,
                            latestTimestamp = latestTs,
                            previewText = preview
                        )
                    }
                    .sortedByDescending { it.latestTimestamp }

                val boundedVoiceCommands = (voiceCommands ?: emptyList())
                    .asSequence()
                    .filterNotNull()
                    .filter { cmd ->
                        val transcript = safeText(cmd.recognizedTranscript)
                        val trigger = safeText(cmd.triggerPhrase)
                        val hasValidTranscript = transcript.isNotBlank() && !ChatMessage.isLegacyAudioPlaceholder(transcript)
                        val hasValidTrigger = trigger.isNotBlank() && !ChatMessage.isLegacyAudioPlaceholder(trigger)
                        if (!hasValidTranscript && !hasValidTrigger) {
                            false
                        } else if (query.isBlank()) {
                            true
                        } else {
                            transcript.contains(query, ignoreCase = true) ||
                                trigger.contains(query, ignoreCase = true) ||
                                safeText(cmd.chatTitle).contains(query, ignoreCase = true)
                        }
                    }
                    .take(MAX_HISTORY_RENDER_ITEMS)
                    .toList()

                SafeHistoryState.Ready(
                    conversations = conversations,
                    messages = filteredMessages,
                    voiceCommands = boundedVoiceCommands,
                    chatMap = safeChatMap,
                    allVisibleMessages = allValidMessages
                )
            } catch (_: Throwable) {
                SafeHistoryState.Unavailable("History unavailable")
            }
        }
    }

    val categoryOptions = remember(availableCategories, chatCategoryMap) {
        (listOf("ALL") + (availableCategories + chatCategoryMap.values).distinct().filter { it.isNotBlank() })
            .distinct()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                expandedHeight = com.example.ui.components.rememberAdaptiveTopBarExpandedHeight(),
                navigationIcon = {
                    com.example.ui.components.GemiSecondaryBackButton(
                        onBack = onBack,
                        testTag = "history_back_button",
                        contentDescription = "Back",
                        hapticLabel = "History Back"
                    )
                },
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.History, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Conversation History",
                            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                },
                actions = {
                    if (onOpenVoiceInteractionHistory != null) {
                        TextButton(
                            onClick = onOpenVoiceInteractionHistory,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("open_voice_interaction_history_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Mic,
                                contentDescription = "Voice Interaction History",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = "Voice Log",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold)
                            )
                        }
                    }
                    TextButton(
                        onClick = { showPinnedTurnsSheet = true },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("history_pinned_turns_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.PushPin,
                            contentDescription = "Open Pinned Turns",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "Pins (${pinnedByMessageId.size})",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold)
                        )
                    }
                    TextButton(
                        onClick = {
                            when {
                                onOpenImportExportHub != null -> onOpenImportExportHub()
                                onOpenBackupExportDialog != null -> onOpenBackupExportDialog()
                                else -> onShareLogsAsJson()
                            }
                        },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("export_share_logs_json_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Share,
                            contentDescription = "Export JSON or CSV Backup",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "Export",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold)
                        )
                    }
                    TextButton(
                        onClick = onClearCorruptedHistory,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("clear_corrupted_history_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.CleaningServices,
                            contentDescription = "Clear Corrupted History",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "Repair",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold)
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background)
            )
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = onShareLogsAsCsv,
                containerColor = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.testTag("history_fab_share_csv_statistics")
            ) {
                Icon(
                    imageVector = Icons.Default.Share,
                    contentDescription = "Share Session Statistics CSV via FileProvider"
                )
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            // Search Bar
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
            ) {
                TextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("Search topics, code identifiers, or messages…") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(
                                onClick = { searchQuery = "" },
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("history_search_clear_button")
                            ) {
                                Icon(Icons.Default.Close, contentDescription = "Clear Search")
                            }
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("history_search_field"),
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = Color.Transparent,
                        unfocusedContainerColor = Color.Transparent,
                        disabledContainerColor = Color.Transparent,
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent
                    ),
                    singleLine = true
                )
            }

            if (isSearchingDb) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                )
            }

            // Primary Tabs: Conversations vs Messages
            PrimaryTabRow(
                selectedTabIndex = selectedTab.ordinal,
                modifier = Modifier.fillMaxWidth()
            ) {
                Tab(
                    selected = selectedTab == HistoryViewTab.CONVERSATIONS,
                    onClick = { selectedTab = HistoryViewTab.CONVERSATIONS },
                    text = { Text(stringResource(R.string.history_tab_conversations)) },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("history_tab_conversations")
                )
                Tab(
                    selected = selectedTab == HistoryViewTab.MESSAGES,
                    onClick = { selectedTab = HistoryViewTab.MESSAGES },
                    text = { Text(stringResource(R.string.history_tab_messages)) },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("history_tab_messages")
                )
            }

            // Category & Sender Filter Row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (selectedTab == HistoryViewTab.MESSAGES || searchQuery.isNotBlank()) {
                    listOf(
                        "ALL" to "All Senders",
                        "user" to "You",
                        "model" to "Gemini"
                    ).forEach { (key, label) ->
                        FilterChip(
                            selected = senderFilter == key,
                            onClick = { senderFilter = key },
                            label = { Text(label) },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("history_sender_filter_${key.lowercase(Locale.US)}")
                        )
                    }
                }
                categoryOptions.forEach { category ->
                    val label = if (category == "ALL") "All Topics" else category
                    FilterChip(
                        selected = selectedCategoryFilter.equals(category, ignoreCase = true),
                        onClick = { selectedCategoryFilter = category },
                        label = { Text(label) },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("history_category_filter_${category.lowercase(Locale.US)}")
                    )
                }
            }

            when (val current = safeState) {
                is SafeHistoryState.Unavailable -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(
                                imageVector = Icons.Default.ErrorOutline,
                                contentDescription = "History unavailable",
                                modifier = Modifier.size(56.dp),
                                tint = MaterialTheme.colorScheme.error
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            Text(
                                text = current.reason,
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.testTag("history_unavailable_text")
                            )
                        }
                    }
                }

                is SafeHistoryState.Ready -> {
                    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                        val isTabletExpanded = maxWidth >= 720.dp
                        val activeDetailSummary = remember(selectedDetailChatId, current.conversations) {
                            current.conversations.firstOrNull { it.chat.id == selectedDetailChatId }
                                ?: current.conversations.firstOrNull()
                        }

                        if (isTabletExpanded) {
                            Row(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .testTag("history_tablet_split_layout")
                            ) {
                                Box(modifier = Modifier.weight(0.46f).fillMaxHeight()) {
                                    HistoryMainFeedColumn(
                                        current = current,
                                        selectedTab = selectedTab,
                                        searchQuery = searchQuery,
                                        sessionStatisticsState = sessionStatisticsState,
                                        onSelectStatisticsDateRange = onSelectStatisticsDateRange,
                                        onOpenBackupExportDialog = onOpenBackupExportDialog,
                                        onShareLogsAsCsv = onShareLogsAsCsv,
                                        onDeleteVoiceCommand = onDeleteVoiceCommand,
                                        onDeleteMessage = onDeleteMessage,
                                        onSelectConversation = { chatId ->
                                            selectedDetailChatId = chatId
                                        },
                                        onJumpToMessage = onJumpToMessage,
                                        selectedDetailChatId = activeDetailSummary?.chat?.id,
                                        includeAnalyticsCards = false,
                                        pinnedByMessageId = pinnedByMessageId,
                                        onTogglePinMessage = { msg ->
                                            LocalPinnedTurnsStore.togglePinMessage(context, msg)
                                        },
                                        onSaveEditedPinNote = { pinId, note ->
                                            LocalPinnedTurnsStore.updateEditedText(context, pinId, note)
                                        },
                                        onInsertPinnedIntoDraft = { chatId, text ->
                                            if (onInsertPinnedTextIntoDraft != null) {
                                                onInsertPinnedTextIntoDraft(chatId, text)
                                            } else {
                                                onNavigateToChat(chatId)
                                            }
                                        },
                                        onReSendPinnedTurn = { chatId, text ->
                                            if (onReSendPinnedText != null) {
                                                onReSendPinnedText(chatId, text)
                                            } else {
                                                onNavigateToChat(chatId)
                                            }
                                        }
                                    )
                                }

                                HorizontalDivider(
                                    modifier = Modifier
                                        .width(1.dp)
                                        .fillMaxHeight(),
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
                                )

                                Box(
                                    modifier = Modifier
                                        .weight(0.54f)
                                        .fillMaxHeight()
                                        .padding(16.dp)
                                        .testTag("history_tablet_detail_pane")
                                ) {
                                    HistoryTabletDetailPane(
                                        summary = activeDetailSummary,
                                        allMessages = current.allVisibleMessages,
                                        searchQuery = searchQuery,
                                        sessionStatisticsState = sessionStatisticsState,
                                        onSelectStatisticsDateRange = onSelectStatisticsDateRange,
                                        onOpenBackupExportDialog = onOpenBackupExportDialog,
                                        onShareLogsAsCsv = onShareLogsAsCsv,
                                        onOpenChat = onNavigateToChat,
                                        onJumpToMessage = onJumpToMessage
                                    )
                                }
                            }
                        } else {
                            HistoryMainFeedColumn(
                                current = current,
                                selectedTab = selectedTab,
                                searchQuery = searchQuery,
                                sessionStatisticsState = sessionStatisticsState,
                                onSelectStatisticsDateRange = onSelectStatisticsDateRange,
                                onOpenBackupExportDialog = onOpenBackupExportDialog,
                                onShareLogsAsCsv = onShareLogsAsCsv,
                                onDeleteVoiceCommand = onDeleteVoiceCommand,
                                onDeleteMessage = onDeleteMessage,
                                onSelectConversation = { chatId ->
                                    onNavigateToChat(chatId)
                                },
                                onJumpToMessage = onJumpToMessage,
                                selectedDetailChatId = null,
                                includeAnalyticsCards = true,
                                pinnedByMessageId = pinnedByMessageId,
                                onTogglePinMessage = { msg ->
                                    LocalPinnedTurnsStore.togglePinMessage(context, msg)
                                },
                                onSaveEditedPinNote = { pinId, note ->
                                    LocalPinnedTurnsStore.updateEditedText(context, pinId, note)
                                },
                                onInsertPinnedIntoDraft = { chatId, text ->
                                    if (onInsertPinnedTextIntoDraft != null) {
                                        onInsertPinnedTextIntoDraft(chatId, text)
                                    } else {
                                        onNavigateToChat(chatId)
                                    }
                                },
                                onReSendPinnedTurn = { chatId, text ->
                                    if (onReSendPinnedText != null) {
                                        onReSendPinnedText(chatId, text)
                                    } else {
                                        onNavigateToChat(chatId)
                                    }
                                }
                            )
                        }
                    }
                }
            }
        }
    }

    if (showPinnedTurnsSheet) {
        val chatsMap = remember(chats) { (chats ?: emptyList()).filterNotNull().associateBy { it.id } }
        val activePins = remember(allPinnedTurns) { allPinnedTurns.filter { it.isPinned } }
        val targetChatIdForSheet = selectedDetailChatId
            ?: activePins.firstOrNull()?.chatId
            ?: chatsMap.keys.firstOrNull()
            ?: 0L
        PinnedTurnsSheet(
            isOpen = showPinnedTurnsSheet,
            currentChatId = targetChatIdForSheet,
            chatsById = chatsMap,
            allPins = activePins,
            onDismiss = { showPinnedTurnsSheet = false },
            onSaveEditedNote = { pinId, edited ->
                LocalPinnedTurnsStore.updateEditedText(context, pinId, edited)
            },
            onInsertIntoDraft = { snippet ->
                val pin = activePins.firstOrNull { it.effectiveText == snippet }
                    ?: activePins.firstOrNull()
                val targetChatId = pin?.chatId ?: targetChatIdForSheet
                if (targetChatId > 0L) {
                    if (onInsertPinnedTextIntoDraft != null) {
                        onInsertPinnedTextIntoDraft(targetChatId, snippet)
                    } else {
                        onNavigateToChat(targetChatId)
                    }
                }
            },
            onReSendPin = { snippet ->
                val pin = activePins.firstOrNull { it.effectiveText == snippet }
                    ?: activePins.firstOrNull()
                val targetChatId = pin?.chatId ?: targetChatIdForSheet
                if (targetChatId > 0L) {
                    if (onReSendPinnedText != null) {
                        onReSendPinnedText(targetChatId, snippet)
                    } else {
                        onNavigateToChat(targetChatId)
                    }
                }
            },
            onUnpin = { pinId -> LocalPinnedTurnsStore.unpinTurn(context, pinId) },
            onJumpToMessage = onJumpToMessage
        )
    }
}

@Composable
private fun HistoryMainFeedColumn(
    current: SafeHistoryState.Ready,
    selectedTab: HistoryViewTab,
    searchQuery: String,
    sessionStatisticsState: com.example.ui.SessionStatisticsUiState?,
    onSelectStatisticsDateRange: ((com.example.ui.components.StatisticsDateRange) -> Unit)?,
    onOpenBackupExportDialog: (() -> Unit)?,
    onShareLogsAsCsv: () -> Unit,
    onDeleteVoiceCommand: (String) -> Unit,
    onDeleteMessage: (Long) -> Unit,
    onSelectConversation: (Long) -> Unit,
    onJumpToMessage: (Long, Long) -> Unit,
    selectedDetailChatId: Long?,
    includeAnalyticsCards: Boolean,
    pinnedByMessageId: Map<Long, PinnedTurnRecord>,
    onTogglePinMessage: (ChatMessage) -> Unit,
    onSaveEditedPinNote: (Long, String) -> Unit,
    onInsertPinnedIntoDraft: (Long, String) -> Unit,
    onReSendPinnedTurn: (Long, String) -> Unit
) {
    LazyColumn(
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .fillMaxSize()
            .testTag("history_lazy_column")
    ) {
        if (includeAnalyticsCards) {
            item(key = "history_wake_session_bar_chart") {
                WakeWordSessionBarChartCard(
                    chats = current.chatMap.values.toList(),
                    messages = current.messages,
                    voiceCommands = current.voiceCommands,
                    statisticsState = sessionStatisticsState,
                    onSelectDateRange = onSelectStatisticsDateRange,
                    onOpenExportDialog = onOpenBackupExportDialog,
                    onQuickShareCsv = onShareLogsAsCsv
                )
            }

            item(key = "history_weekly_activity_heatmap") {
                val heatmapCells = remember(sessionStatisticsState, current) {
                    sessionStatisticsState?.weeklyHeatmapCells?.takeIf { it.isNotEmpty() }
                        ?: computeWeeklyActivityHeatmap(
                            chats = current.chatMap.values.toList(),
                            messages = current.messages,
                            voiceCommands = current.voiceCommands
                        )
                }
                val peakLabel = sessionStatisticsState?.peakHeatmapSlotLabel ?: "Peak Activity Slot"
                WeeklyActivityHeatmapCard(
                    heatmapCells = heatmapCells,
                    peakSlotSummary = peakLabel,
                    onShareCsvClick = onShareLogsAsCsv
                )
            }
        }

        if (selectedTab == HistoryViewTab.CONVERSATIONS) {
            if (current.conversations.isEmpty() && current.voiceCommands.isEmpty()) {
                item(key = "history_empty_state") {
                    HistoryEmptyStateCard(searchQuery = searchQuery)
                }
            } else {
                items(
                    items = current.conversations,
                    key = { summary -> "conv_${summary.chat.id}" }
                ) { summary ->
                    HistoryConversationCard(
                        summary = summary,
                        searchQuery = searchQuery,
                        isSelected = selectedDetailChatId == summary.chat.id,
                        onClick = { onSelectConversation(summary.chat.id) }
                    )
                }

                if (current.voiceCommands.isNotEmpty()) {
                    itemsIndexed(
                        items = current.voiceCommands,
                        key = { index, cmd -> "voice_cmd_${safeText(cmd.id, index.toString())}_$index" }
                    ) { _, cmd ->
                        VoiceCommandHistoryCard(
                            entry = cmd,
                            onDelete = { onDeleteVoiceCommand(safeText(cmd.id)) }
                        )
                    }
                }
            }
        } else {
            if (current.messages.isEmpty() && current.voiceCommands.isEmpty()) {
                item(key = "history_empty_state") {
                    HistoryEmptyStateCard(searchQuery = searchQuery)
                }
            } else {
                if (current.voiceCommands.isNotEmpty()) {
                    itemsIndexed(
                        items = current.voiceCommands,
                        key = { index, cmd -> "voice_cmd_${safeText(cmd.id, index.toString())}_$index" }
                    ) { _, cmd ->
                        VoiceCommandHistoryCard(
                            entry = cmd,
                            onDelete = { onDeleteVoiceCommand(safeText(cmd.id)) }
                        )
                    }
                }

                itemsIndexed(
                    items = current.messages,
                    key = { index, item -> "msg_${item.id}_${item.chatId}_$index" }
                ) { _, message ->
                    val chat = current.chatMap[message.chatId]
                    val pinnedRecord = pinnedByMessageId[message.id]
                    HistoryMessageItem(
                        message = message,
                        chat = chat,
                        searchQuery = searchQuery,
                        pinnedRecord = pinnedRecord,
                        onTogglePin = { onTogglePinMessage(message) },
                        onSaveEditedPinNote = { note -> onSaveEditedPinNote(message.id, note) },
                        onInsertIntoDraft = { txt -> onInsertPinnedIntoDraft(message.chatId, txt) },
                        onReSend = { txt -> onReSendPinnedTurn(message.chatId, txt) },
                        onDelete = { onDeleteMessage(message.id) },
                        onClick = { onJumpToMessage(message.chatId, message.id) }
                    )
                }
            }
        }
    }
}

@Composable
private fun HistoryEmptyStateCard(searchQuery: String) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 48.dp)
            .testTag("history_empty_state_box"),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
                Icons.Default.History,
                contentDescription = null,
                modifier = Modifier.size(64.dp),
                tint = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)
            )
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = if (searchQuery.isBlank()) "No history recorded yet" else "No matches found for \"$searchQuery\"",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun HistoryConversationCard(
    summary: HistoryConversationSummary,
    searchQuery: String,
    isSelected: Boolean,
    onClick: () -> Unit
) {
    val accentColor = remember(summary.chat.themeColorHex) {
        parseSafeAccentColor(summary.chat.themeColorHex)
    }
    val timeFormatted = remember(summary.latestTimestamp) {
        formatSafeHistoryTime(summary.latestTimestamp)
    }
    val highlightBg = MaterialTheme.colorScheme.tertiaryContainer
    val highlightFg = MaterialTheme.colorScheme.onTertiaryContainer
    val highlightedTitle = remember(summary.chat.title, searchQuery, highlightBg, highlightFg) {
        buildHighlightedSnippet(summary.chat.title, searchQuery, highlightBg, highlightFg)
    }
    val highlightedPreview = remember(summary.previewText, searchQuery, highlightBg, highlightFg) {
        buildHighlightedSnippet(summary.previewText, searchQuery, highlightBg, highlightFg)
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .clickable { onClick() }
            .testTag("history_conversation_item_${summary.chat.id}"),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (isSelected) {
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
            } else {
                MaterialTheme.colorScheme.surface
            }
        ),
        border = BorderStroke(
            width = if (isSelected) 1.5.dp else 1.dp,
            color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline.copy(alpha = 0.14f)
        )
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(accentColor.copy(alpha = 0.18f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = getIconForName(safeText(summary.chat.iconName, "Sparkles")),
                            contentDescription = null,
                            tint = accentColor,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(10.dp))
                    Column {
                        Text(
                            text = highlightedTitle,
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${summary.category} • \"${summary.chat.wakeWord}\" • ${summary.messageCount} turns",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Spacer(modifier = Modifier.width(8.dp))
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = timeFormatted,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (summary.matchedMessageCount > 0) {
                        Text(
                            text = "${summary.matchedMessageCount} match(es)",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.tertiary
                        )
                    }
                }
            }
            Text(
                text = highlightedPreview,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun HistoryTabletDetailPane(
    summary: HistoryConversationSummary?,
    allMessages: List<ChatMessage>,
    searchQuery: String,
    sessionStatisticsState: com.example.ui.SessionStatisticsUiState?,
    onSelectStatisticsDateRange: ((com.example.ui.components.StatisticsDateRange) -> Unit)?,
    onOpenBackupExportDialog: (() -> Unit)?,
    onShareLogsAsCsv: () -> Unit,
    onOpenChat: (Long) -> Unit,
    onJumpToMessage: (Long, Long) -> Unit
) {
    val highlightBg = MaterialTheme.colorScheme.tertiaryContainer
    val highlightFg = MaterialTheme.colorScheme.onTertiaryContainer

    if (summary == null) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                WakeWordSessionBarChartCard(
                    chats = emptyList(),
                    messages = allMessages,
                    voiceCommands = emptyList(),
                    statisticsState = sessionStatisticsState,
                    onSelectDateRange = onSelectStatisticsDateRange,
                    onOpenExportDialog = onOpenBackupExportDialog,
                    onQuickShareCsv = onShareLogsAsCsv
                )
            }
        }
        return
    }

    val chatMessages = remember(allMessages, summary.chat.id, searchQuery) {
        allMessages
            .filter { it.chatId == summary.chat.id }
            .sortedBy { it.timestamp }
    }

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Card(
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = summary.chat.title,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )
                    Text(
                        text = "${summary.category} • Wake: \"${summary.chat.wakeWord}\" • ${chatMessages.size} message(s)",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Button(
                    onClick = { onOpenChat(summary.chat.id) },
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("history_tablet_open_chat_button")
                ) {
                    Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Open Chat")
                }
            }
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(
                items = chatMessages,
                key = { msg -> "tablet_detail_${msg.id}" }
            ) { msg ->
                val isUser = safeText(msg.sender, "user").equals("user", ignoreCase = true)
                val body = msg.sanitizedTextContent.ifBlank {
                    msg.attachmentName?.let { "Attached: $it" }.orEmpty()
                }
                val highlighted = remember(body, searchQuery, highlightBg, highlightFg) {
                    buildHighlightedSnippet(body, searchQuery, highlightBg, highlightFg)
                }
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (isUser) {
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .clickable { onJumpToMessage(summary.chat.id, msg.id) }
                        .testTag("history_tablet_message_${msg.id}")
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = if (isUser) "You" else "Gemini",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = formatSafeHistoryTime(msg.timestamp),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Text(
                            text = highlighted,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun VoiceCommandHistoryCard(
    entry: VoiceCommandHistoryEntry,
    onDelete: () -> Unit
) {
    val safeTranscript = remember(entry) {
        val rawTranscript = safeText(entry.recognizedTranscript)
        val cleanTranscript = if (!ChatMessage.isLegacyAudioPlaceholder(rawTranscript)) rawTranscript else ""
        val rawTrigger = safeText(entry.triggerPhrase)
        val cleanTrigger = if (!ChatMessage.isLegacyAudioPlaceholder(rawTrigger)) rawTrigger else ""
        cleanTranscript.ifBlank { cleanTrigger }
    }
    if (safeTranscript.isBlank()) {
        return
    }
    val safeTrigger = remember(entry) {
        val rawTrigger = safeText(entry.triggerPhrase)
        if (!ChatMessage.isLegacyAudioPlaceholder(rawTrigger)) rawTrigger else "Voice Trigger"
    }
    val safeChatTitle = remember(entry) {
        safeText(entry.chatTitle, "Hands-Free Command")
    }
    val timeFormatted = remember(entry) {
        formatSafeHistoryTime(entry.timestamp)
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("voice_command_history_item_${safeText(entry.id)}"),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f)
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.2f))
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.Mic,
                        contentDescription = "Spoken command",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "$safeChatTitle • \"$safeTrigger\"",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = timeFormatted,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    IconButton(
                        onClick = onDelete,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("delete_voice_command_${safeText(entry.id)}")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Delete,
                            contentDescription = "Delete voice command",
                            tint = MaterialTheme.colorScheme.error.copy(alpha = 0.6f),
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = safeTranscript,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.testTag("voice_command_transcript_text_${safeText(entry.id)}")
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HistoryMessageItem(
    message: ChatMessage,
    chat: ChatSession?,
    searchQuery: String = "",
    pinnedRecord: PinnedTurnRecord? = null,
    onTogglePin: (() -> Unit)? = null,
    onSaveEditedPinNote: ((String) -> Unit)? = null,
    onInsertIntoDraft: ((String) -> Unit)? = null,
    onReSend: ((String) -> Unit)? = null,
    onDelete: () -> Unit,
    onClick: () -> Unit
) {
    val timeFormatted = remember(message.timestamp) {
        formatSafeHistoryTime(message.timestamp)
    }

    val accentColor = remember(chat?.themeColorHex) {
        if (chat != null) parseSafeAccentColor(chat.themeColorHex)
        else Color.Gray
    }

    val safeContent = remember(message.content, message.attachmentName) {
        val raw = message.sanitizedTextContent
        if (raw.isNotBlank()) {
            raw
        } else {
            val att = safeText(message.attachmentName)
            if (att.isNotBlank() && !message.isAudioPlaceholderAttachment) "Attached: $att" else ""
        }
    }

    if (safeContent.isBlank()) {
        return
    }

    val isPinned = pinnedRecord?.isPinned == true
    val activePinText = pinnedRecord?.effectiveText?.takeIf { it.isNotBlank() } ?: safeContent
    var isEditingPinNote by remember(message.id) { mutableStateOf(false) }
    var draftPinNote by remember(message.id, pinnedRecord?.editedText, activePinText) {
        mutableStateOf(activePinText)
    }

    val safeSender = remember(message.sender) {
        safeText(message.sender, "user")
    }
    val highlightBg = MaterialTheme.colorScheme.tertiaryContainer
    val highlightFg = MaterialTheme.colorScheme.onTertiaryContainer
    val highlightedContent = remember(safeContent, searchQuery, highlightBg, highlightFg) {
        buildHighlightedSnippet(safeContent, searchQuery, highlightBg, highlightFg)
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .clickable { onClick() }
            .testTag("history_item_${message.id}"),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(
            width = if (isPinned) 1.5.dp else 1.dp,
            color = if (isPinned) MaterialTheme.colorScheme.primary.copy(alpha = 0.55f) else MaterialTheme.colorScheme.outline.copy(alpha = 0.1f)
        )
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(accentColor.copy(alpha = 0.2f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = getIconForName(safeText(chat?.iconName, "Sparkles")),
                            contentDescription = null,
                            tint = accentColor,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = safeText(chat?.title, "Deleted Chat"),
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = accentColor
                    )
                    if (isPinned) {
                        Spacer(modifier = Modifier.width(6.dp))
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.primaryContainer
                        ) {
                            Text(
                                text = "Pinned",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
                Text(
                    text = timeFormatted,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            Row(verticalAlignment = Alignment.Top) {
                Box(
                    modifier = Modifier
                        .size(24.dp)
                        .clip(CircleShape)
                        .background(
                            if (safeSender == "user") MaterialTheme.colorScheme.primaryContainer
                            else MaterialTheme.colorScheme.secondaryContainer
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (safeSender == "user") "U" else "G",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = if (safeSender == "user") MaterialTheme.colorScheme.onPrimaryContainer
                        else MaterialTheme.colorScheme.onSecondaryContainer
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    if (safeContent.isNotBlank()) {
                        Text(
                            text = highlightedContent,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 4,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("history_item_text_${message.id}")
                        )
                    }
                    if (pinnedRecord?.hasEditedNote == true) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Pinned Note: ${pinnedRecord.effectiveText}",
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    if (message.triggeredByWakeWord && safeContent.isNotBlank()) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Default.Mic,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(10.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                "Hands-Free Trigger",
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
                if (onTogglePin != null && message.id > 0L) {
                    IconButton(
                        onClick = onTogglePin,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("history_pin_message_button_${message.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Default.PushPin,
                            contentDescription = if (isPinned) "Unpin turn" else "Pin turn",
                            tint = if (isPinned) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
                IconButton(
                    onClick = onDelete,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("delete_history_item_${message.id}")
                ) {
                    Icon(
                        Icons.Default.Delete,
                        contentDescription = "Delete from history",
                        tint = MaterialTheme.colorScheme.error.copy(alpha = 0.6f),
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            if (isPinned && message.id > 0L) {
                Spacer(modifier = Modifier.height(8.dp))
                if (isEditingPinNote) {
                    OutlinedTextField(
                        value = draftPinNote,
                        onValueChange = { draftPinNote = it },
                        label = { Text("Edit Pinned Note") },
                        minLines = 2,
                        maxLines = 4,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("history_pin_edit_input_${message.id}")
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        TextButton(
                            onClick = {
                                draftPinNote = activePinText
                                isEditingPinNote = false
                            },
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                        ) {
                            Text("Cancel")
                        }
                        Spacer(modifier = Modifier.width(6.dp))
                        Button(
                            onClick = {
                                onSaveEditedPinNote?.invoke(draftPinNote)
                                isEditingPinNote = false
                            },
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("history_pin_edit_save_${message.id}")
                        ) {
                            Text("Save Note")
                        }
                    }
                } else {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                draftPinNote = activePinText
                                isEditingPinNote = true
                            },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("history_pin_edit_button_${message.id}")
                        ) {
                            Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(14.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Edit", style = MaterialTheme.typography.labelSmall)
                        }
                        if (onInsertIntoDraft != null) {
                            OutlinedButton(
                                onClick = { onInsertIntoDraft(activePinText) },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("history_pin_insert_button_${message.id}")
                            ) {
                                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(14.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("+ Insert into Draft", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                        if (onReSend != null) {
                            Button(
                                onClick = { onReSend(activePinText) },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("history_pin_resend_button_${message.id}")
                            ) {
                                Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null, modifier = Modifier.size(14.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Re-Send", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                        if (onTogglePin != null) {
                            TextButton(
                                onClick = onTogglePin,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("history_pin_unpin_button_${message.id}")
                            ) {
                                Text(
                                    "Unpin",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
