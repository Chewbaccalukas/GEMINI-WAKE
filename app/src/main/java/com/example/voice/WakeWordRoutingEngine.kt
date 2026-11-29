package com.example.voice

import android.content.Context
import android.content.Intent
import com.example.data.model.ChatMessage
import com.example.data.model.ChatSession
import com.example.data.model.TriggerType
import com.example.data.model.WakeWord
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

enum class WakeRoutingSource(val displayLabel: String) {
    SPECIFIC_WAKE_WORD("Custom Wake Word Match"),
    CATEGORY_MATCH("Category Match"),
    CONTEXTUAL_AUTO("Smart Contextual Match"),
    FAVORITES_PROMPT("Favorite Chats Selection"),
    FALLBACK_DEFAULT("Fallback Default Chat")
}

/**
 * Contextual suggestion item scored by time-of-day, workday schedule, recent activity,
 * and favorite status (without requiring location permissions).
 */
data class ContextualChatSuggestion(
    val chat: ChatSession,
    val score: Int,
    val isFavorite: Boolean,
    val contextReason: String,
    val contextBadge: String
)

/**
 * Result of evaluating which chat to open (and what suggestions/favorites/categories to surface)
 * when a wake word is detected.
 */
data class WakeRoutingDecision(
    val targetChat: ChatSession,
    val routingSource: WakeRoutingSource,
    val routingReason: String,
    val matchedWakePhrase: String,
    val shouldPromptFavoritesSheet: Boolean,
    val favoriteChats: List<ChatSession>,
    val contextualSuggestions: List<ContextualChatSuggestion>,
    val fallbackChat: ChatSession,
    val matchedCategory: String? = null,
    val categoryChats: List<ChatSession> = emptyList(),
    val matchedActionType: com.example.util.WakeWordActionType = com.example.util.WakeWordActionType.OPEN_CHAT,
    val shouldAutoOpenDirectly: Boolean = false,
    val newChatTitle: String? = null,
    val starterPrompt: String? = null,
    val bypassConfirmationOverlay: Boolean = false
)

/**
 * Result of searching across all chat conversation histories by keyword, including a
 * context snippet and character highlight offsets.
 */
data class ChatHistorySearchSnippet(
    val messageId: Long,
    val chatId: Long,
    val chatTitle: String,
    val chatCategory: String?,
    val sender: String,
    val timestamp: Long,
    val fullContent: String,
    val snippetText: String,
    val matchStartInSnippet: Int,
    val matchEndInSnippet: Int
)

/**
 * Structured summary of the most recent messages in a chat session when opened via wake word.
 */
data class WakeConversationSummary(
    val chatId: Long,
    val chatTitle: String,
    val matchedWakeWord: String,
    val routingSource: WakeRoutingSource,
    val routingReason: String,
    val headline: String,
    val instantRecapBullets: List<String>,
    val keyTopics: List<String>,
    val aiExpandedSummary: String? = null,
    val isGeneratingAiSummary: Boolean = false,
    val recentMessageCount: Int = 0,
    val generatedAtMs: Long = System.currentTimeMillis()
)

/**
 * Multi-tier wake-word routing engine implementing:
 * 1. **Specific Wake Word Match** -> Opens the chat explicitly associated with the spoken wake word.
 * 2. **Category / Folder & Specific Chat in Category Match** -> When a user specifies a category
 *    (e.g., "Work", "Personal", "Projects", "Research") or a specific chat within a category,
 *    opens that chat directly or prompts the user to pick among the chats in that category if multiple exist.
 * 3. **Contextual Suggestion / Auto-Selection & Favorites Prompt** -> Uses time-of-day, workday vs.
 *    weekend schedule, recent activity, and starred favorite chats (no location permission needed).
 * 4. **Fallback Default Chat** -> Ensures a default/general chat always opens if a wake word is
 *    unrecognized or unlinked.
 * 5. **Wake-Word Conversation Summary Generator** -> Builds an instant local recap of the most
 *    recent messages (with optional AI expansion) when a chat opens via wake word.
 * 6. **Global System Intent Flags** -> Guarantees every system Intent that opens or switches a chat
 *    attaches `Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP`.
 */
object WakeWordRoutingEngine {

    /**
     * Canonical flag mask required on all system Intents that open or switch a chat session
     * on Android 14+ / Samsung One UI (`singleTask` MainActivity routing via `onNewIntent()`).
     */
    const val GLOBAL_CHAT_ROUTING_INTENT_FLAGS: Int =
        Intent.FLAG_ACTIVITY_NEW_TASK or
            Intent.FLAG_ACTIVITY_SINGLE_TOP or
            Intent.FLAG_ACTIVITY_CLEAR_TOP

    /**
     * Attaches the mandatory global chat-routing Intent flags
     * (`Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP`)
     * to [intent] and strips legacy conflicting reorder flags so One UI routes cleanly into
     * `MainActivity.onNewIntent()`.
     */
    fun applyGlobalChatRoutingFlags(intent: Intent): Intent {
        intent.flags = intent.flags and Intent.FLAG_ACTIVITY_REORDER_TO_FRONT.inv()
        intent.addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                Intent.FLAG_ACTIVITY_CLEAR_TOP
        )
        return intent
    }

    /**
     * Builds a system [Intent] targeting [com.example.MainActivity] to open or switch a chat,
     * strictly attaching `Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP`.
     */
    fun buildChatRoutingIntent(
        context: Context,
        targetChatId: Long? = null,
        matchedPhrase: String? = null,
        initialQuery: String? = null,
        action: String? = null,
        autoStartListening: Boolean = initialQuery.isNullOrBlank()
    ): Intent {
        val intent = Intent(context, com.example.MainActivity::class.java)
        applyGlobalChatRoutingFlags(intent)
        if (!action.isNullOrBlank()) {
            intent.action = action
        }
        if (targetChatId != null && targetChatId > 0L) {
            intent.putExtra(WakeWordVoiceService.EXTRA_WAKE_TARGET_CHAT_ID, targetChatId)
        }
        if (!matchedPhrase.isNullOrBlank()) {
            intent.putExtra(WakeWordVoiceService.EXTRA_WAKE_MATCHED_PHRASE, matchedPhrase)
        }
        if (!initialQuery.isNullOrBlank()) {
            intent.putExtra(WakeWordVoiceService.EXTRA_WAKE_INITIAL_QUERY, initialQuery)
        }
        intent.putExtra(WakeWordVoiceService.EXTRA_WAKE_AUTO_START_LISTENING, autoStartListening)
        return intent
    }

    /**
     * Permission-gate utility in [WakeWordRoutingEngine] that verifies `RECORD_AUDIO` and
     * `POST_NOTIFICATIONS` (API 33+) permissions before initiating service startup or intent routing.
     */
    fun verifyServiceAndRoutingPermissions(context: Context): PermissionCheckResult {
        return PermissionGuard.checkPermissions(context)
    }

    /**
     * Wraps a service startup or intent routing operation in [PermissionGuard].
     * If `RECORD_AUDIO` or `POST_NOTIFICATIONS` is missing, prevents execution and triggers the
     * in-app permission request dialog callback.
     */
    fun guardServiceStartupOrIntentRouting(
        context: Context,
        reason: String = "wake_word_routing",
        onMissingPermissions: ((List<String>) -> Unit)? = null,
        action: () -> Unit
    ): Boolean {
        return PermissionGuard.guardIntentRouting(
            context = context,
            reason = reason,
            onMissingPermissions = onMissingPermissions,
            action = action
        )
    }

    /**
     * Evaluates whether system battery savers or battery optimizations are restricting
     * background wake-word listening via [PermissionGuard].
     */
    fun verifyBatteryOptimizationStatus(context: Context): BatteryOptimizationStatus {
        return PermissionGuard.checkBatteryOptimization(context)
    }

    /**
     * Returns `true` when [com.example.MainActivity] is already in the foreground or has window focus,
     * requiring wake-word routing to execute 100% in-memory (`_currentScreen.value = Screen.ChatDetail(targetChatId)`)
     * without ever firing an OS `Intent` or `PendingIntent.send()`.
     */
    fun shouldSuppressWakeWordIntentInForeground(): Boolean {
        return WakeWordVoiceService.isMainActivityInForeground || WakeWordVoiceService.isWindowFocusedGlobal
    }

    /**
     * Builds a chat-routing [Intent] only if `RECORD_AUDIO` and `POST_NOTIFICATIONS` permissions
     * are granted and the app is not already foregrounded; otherwise prevents external Intent routing,
     * records a `PERMISSION_BLOCKED` entry in the Voice Interaction History log if permissions are missing,
     * and invokes [onMissingPermissions] + global dialog callback.
     */
    fun buildChatRoutingIntentIfPermitted(
        context: Context,
        targetChatId: Long? = null,
        matchedPhrase: String? = null,
        initialQuery: String? = null,
        action: String? = null,
        onMissingPermissions: ((List<String>) -> Unit)? = null
    ): Intent? {
        var builtIntent: Intent? = null
        val permitted = guardServiceStartupOrIntentRouting(
            context = context,
            reason = "build_chat_routing_intent",
            onMissingPermissions = onMissingPermissions
        ) {
            if (!shouldSuppressWakeWordIntentInForeground()) {
                builtIntent = buildChatRoutingIntent(
                    context = context,
                    targetChatId = targetChatId,
                    matchedPhrase = matchedPhrase,
                    initialQuery = initialQuery,
                    action = action
                )
            }
        }
        if (!permitted) {
            val missing = PermissionGuard.getMissingPermissions(context)
            recordVoiceInteraction(
                context = context,
                detectedWakePhrase = matchedPhrase?.takeIf { it.isNotBlank() } ?: "Hey Gemini",
                rawTranscript = listOfNotNull(matchedPhrase, initialQuery).joinToString(" ").trim().ifBlank { "Hey Gemini" },
                followUpQuery = initialQuery,
                confidenceScore = 0.0f,
                acousticRmsDb = 0.0f,
                routingOutcome = VoiceRoutingOutcome.PERMISSION_BLOCKED,
                targetChatId = targetChatId,
                targetChatTitle = null,
                routingDetail = "Blocked by PermissionGuard: missing ${missing.joinToString()}"
            )
        }
        return if (permitted) builtIntent else null
    }

    /**
     * Curated common wake word suggestions surfaced as quick-pick preset chips
     * and used as automatic fallback when the user does not provide a custom phrase.
     */
    val COMMON_WAKE_WORD_SUGGESTIONS: List<String> = listOf(
        "Hey Gemini",
        "OK Gemini",
        "Gemini Assistant",
        "Hey Nebula",
        "Wake Gemini",
        "Hey Nova",
        "Computer",
        "Hey Atlas"
    )

    /**
     * Resolves a user-entered custom wake word string or automatically falls back
     * to [preferredSuggestion] (or the primary common suggestion `"Hey Gemini"`) when blank.
     */
    fun resolveWakeWordOrSuggestedFallback(
        inputPhrase: String?,
        preferredSuggestion: String? = null
    ): String {
        val cleaned = inputPhrase?.trim().orEmpty()
        if (cleaned.isNotBlank()) return cleaned
        val fallbackCandidate = preferredSuggestion?.trim().orEmpty()
        return if (fallbackCandidate.isNotBlank()) {
            fallbackCandidate
        } else {
            COMMON_WAKE_WORD_SUGGESTIONS.first()
        }
    }

    /**
     * Returns a concise human-readable label describing the active time-of-day context
     * used to rank wake-word chat suggestions.
     */
    fun getCurrentTimeContextLabel(nowMillis: Long = System.currentTimeMillis()): String {
        val calendar = Calendar.getInstance().apply { timeInMillis = nowMillis }
        val hourOfDay = calendar.get(Calendar.HOUR_OF_DAY)
        val dayOfWeek = calendar.get(Calendar.DAY_OF_WEEK)
        val isWorkday = dayOfWeek in Calendar.MONDAY..Calendar.FRIDAY
        return when {
            isWorkday && hourOfDay in 9..17 -> "Business Hours • Work Context"
            hourOfDay >= 18 || hourOfDay < 5 -> "Evening • Family & Personal Context"
            hourOfDay in 5..11 -> "Morning Routine Context"
            !isWorkday -> "Weekend • Family & Creative Context"
            else -> "Smart Contextual Suggestions"
        }
    }

    val GENERIC_WAKE_PHRASES: Set<String> = setOf(
        "hey gemini",
        "gemini",
        "ok gemini",
        "hi gemini",
        "gemi",
        "hey gemi",
        "ok gemi",
        "jimmy",
        "jamie",
        "gemma",
        "jenny",
        "semi",
        "wake up",
        "hey assistant"
    )

    private val WORKDAY_KEYWORDS = listOf(
        "work", "work chat", "business", "client", "code", "project", "dev", "engineering",
        "meeting", "sprint", "task", "bug", "architecture", "sql", "kotlin", "review", "office", "study"
    )

    private val MORNING_KEYWORDS = listOf(
        "morning", "brief", "daily", "plan", "schedule", "todo", "news", "agenda", "standup"
    )

    private val EVENING_CREATIVE_KEYWORDS = listOf(
        "family", "family chat", "home", "evening", "dinner", "kids", "parents", "personal",
        "creative", "idea", "brainstorm", "story", "journal", "design", "music", "spark", "hobby"
    )

    private val LEARNING_KEYWORDS = listOf(
        "learning", "learn", "study", "course", "class", "lecture", "research", "math", "science",
        "language", "tutor", "exam", "flashcard", "reading", "book"
    )

    /**
     * Parses spoken chat-switching or chat-opening commands such as:
     * - `"Hey Gemini, switch to Family Chat"`
     * - `"Hey Gemini, open my work chat"`
     * - `"switch to Learning"`
     * - `"open Family Chat"`
     * - `"go to Work Chat"`
     *
     * Matches against active chat titles, assigned categories (`Work`, `Personal`, `Learning`, `Family`),
     * and custom wake words, prioritizing higher [com.example.util.ChatPriorityLevel] when multiple chats
     * share a category.
     */
    fun parseSpokenChatSwitchOrOpenCommand(
        rawTranscript: String,
        chats: List<ChatSession>,
        customWakeWords: Collection<String> = emptyList(),
        chatCategoryMap: Map<Long, String> = emptyMap(),
        chatPriorityMap: Map<Long, com.example.util.ChatPriorityLevel> = emptyMap()
    ): ChatSession? {
        val activeChats = chats.filter { !it.isDeleted }
        if (activeChats.isEmpty() || rawTranscript.isBlank()) return null

        val actionVerbs = setOf("open", "switch", "launch", "select", "go")
        val wakePrefixes = (customWakeWords.map { it.trim() } + GENERIC_WAKE_PHRASES + COMMON_WAKE_WORD_SUGGESTIONS)
            .map { it.lowercase(Locale.ROOT).trim() }
            .filter { it.isNotBlank() && it !in actionVerbs }
            .distinct()
            .sortedByDescending { it.length }

        var stripped = rawTranscript.trim()
        for (prefix in wakePrefixes) {
            val regex = Regex("(?i)^[,\\s.!?-]*(?:(?:hey|ok|okay|hi)\\s+)?${Regex.escape(prefix)}\\b[,:\\s.!?;-]*")
            if (regex.containsMatchIn(stripped)) {
                stripped = stripped.replaceFirst(regex, "").trim()
                break
            }
        }
        val candidateText = stripped.ifBlank { rawTranscript.trim() }.lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

        val switchRegex = Regex(
            "^(?:please\\s+)?(?:switch\\s+to|open(?:\\s+up)?|go\\s+to|launch|jump\\s+to|select)\\s+(?:my\\s+|the\\s+)?(.+?)(?:\\s+chat|\\s+session|\\s+thread|\\s+conversation)?$"
        )
        val match = switchRegex.find(candidateText) ?: return null
        val targetQuery = match.groupValues[1].trim()
            .removeSuffix(" chat")
            .removeSuffix(" session")
            .removeSuffix(" thread")
            .trim()
        if (targetQuery.isBlank() || targetQuery in setOf(
                "home",
                "settings",
                "settings diagnostics",
                "log settings",
                "log exports",
                "export logs",
                "storage logs",
                "storage log",
                "studio storage log",
                "history",
                "studio",
                "diagnostics"
            )
        ) {
            return null
        }

        // 1. Exact or substring match against chat title (with or without "chat" suffix)
        val sortedByPriority = activeChats.sortedWith(
            compareByDescending<ChatSession> { (chatPriorityMap[it.id] ?: com.example.util.ChatPriorityLevel.NORMAL).weight }
                .thenByDescending { it.isPinned }
                .thenByDescending { it.lastUpdatedAt }
        )

        sortedByPriority.firstOrNull { chat ->
            val cleanTitle = chat.title.lowercase(Locale.ROOT).trim()
            val titleWithoutChat = cleanTitle.removeSuffix(" chat").trim()
            cleanTitle == targetQuery ||
                titleWithoutChat == targetQuery ||
                cleanTitle == "$targetQuery chat"
        }?.let { return it }

        sortedByPriority.firstOrNull { chat ->
            val cleanTitle = chat.title.lowercase(Locale.ROOT).trim()
            cleanTitle.contains(targetQuery) || targetQuery.contains(cleanTitle.removeSuffix(" chat").trim())
        }?.let { return it }

        // 2. Match against assigned chat category (e.g., "open my work chat" -> category "Work")
        val categoryMatches = sortedByPriority.filter { chat ->
            val cat = chatCategoryMap[chat.id]?.lowercase(Locale.ROOT)?.trim().orEmpty()
            cat.isNotBlank() && (cat == targetQuery || targetQuery.contains(cat))
        }
        if (categoryMatches.isNotEmpty()) {
            return categoryMatches.first()
        }

        // 3. Fuzzy similarity fallback against chat title or wakeWord
        val bestFuzzy = sortedByPriority
            .map { chat ->
                val simTitle = AudioCommandSanitizer.computePhraseSimilarity(targetQuery, chat.title)
                val simShort = AudioCommandSanitizer.computePhraseSimilarity(
                    targetQuery,
                    chat.title.lowercase(Locale.ROOT).removeSuffix(" chat").trim()
                )
                chat to maxOf(simTitle, simShort)
            }
            .maxByOrNull { it.second }
        if (bestFuzzy != null && bestFuzzy.second >= 0.68f) {
            return bestFuzzy.first
        }

        return null
    }

    /**
     * Structured result produced by [parseAndNavigateChatIntentFromWake] after detecting a wake word
     * and parsing the user's spoken post-wake chat intent (custom chat voice shortcut, explicit
     * chat-switch command, or fallback contextual chat target).
     */
    data class ParsedVoiceChatIntent(
        val targetChat: ChatSession?,
        val matchedShortcut: VoiceGestureShortcut? = null,
        val matchedWakePhrase: String,
        val remainingQuery: String? = null,
        val startImmediateDictation: Boolean = false,
        val routingReason: String,
        val intentDispatched: Boolean = false
    )

    /**
     * Evaluates a post-wake transcript from Android's voice recognition API ([android.speech.SpeechRecognizer])
     * to resolve any custom chat shortcut ([VoiceGestureActionType.OPEN_CHAT_AND_DICTATE]), spoken chat
     * switch intent (`"open Work Chat"`), or configured wake-word target, and programmatically navigates
     * to that chat session (in-foreground via [onForegroundNavigate] or from background via [buildChatRoutingIntent]).
     */
    fun parseAndNavigateChatIntentFromWake(
        context: Context,
        rawTranscript: String,
        matchedWakePhrase: String = "Hey Gemini",
        chats: List<ChatSession>,
        shortcuts: List<VoiceGestureShortcut> = VoiceGestureManager.shortcuts.value,
        customWakeWords: Collection<String> = emptyList(),
        chatCategoryMap: Map<Long, String> = emptyMap(),
        chatPriorityMap: Map<Long, com.example.util.ChatPriorityLevel> = emptyMap(),
        configuredWakeWords: List<WakeWord> = emptyList(),
        dispatchNavigation: Boolean = true,
        isAppForegrounded: Boolean = WakeWordVoiceService.isMainActivityInForeground || WakeWordVoiceService.isWindowFocusedGlobal,
        onForegroundNavigate: ((ChatSession, String?, Boolean) -> Unit)? = null
    ): ParsedVoiceChatIntent {
        val activeChats = chats.filter { !it.isDeleted }
        if (activeChats.isEmpty()) {
            return ParsedVoiceChatIntent(
                targetChat = null,
                matchedWakePhrase = matchedWakePhrase,
                routingReason = "No active chats available for voice intent routing"
            )
        }

        val wakeCandidates = (customWakeWords + GENERIC_WAKE_PHRASES + listOf(matchedWakePhrase))
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinctBy { it.lowercase(Locale.ROOT) }

        val strippedAfterWake = AudioCommandSanitizer.stripWakeWordTrigger(
            rawText = rawTranscript,
            customWakeWords = wakeCandidates
        ).trim().ifBlank { rawTranscript.trim() }

        val normalizedPostWake = strippedAfterWake.lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

        // 1. Custom Voice Shortcuts bound to specific chat threads (OPEN_CHAT_AND_DICTATE)
        val matchedChatShortcut = if (VoiceGestureManager.isMasterEnabled.value) {
            shortcuts
                .filter {
                    it.isEnabled &&
                        it.actionType == VoiceGestureActionType.OPEN_CHAT_AND_DICTATE &&
                        it.triggerPhrase.isNotBlank()
                }
                .sortedByDescending { it.triggerPhrase.trim().length }
                .firstOrNull { sc ->
                    val triggerNorm = sc.triggerPhrase.lowercase(Locale.ROOT)
                        .replace(Regex("[^a-z0-9\\s]"), " ")
                        .replace(Regex("\\s+"), " ")
                        .trim()
                    triggerNorm.isNotBlank() && (
                        normalizedPostWake == triggerNorm ||
                            normalizedPostWake.startsWith("$triggerNorm ") ||
                            normalizedPostWake.contains(triggerNorm)
                        )
                }
        } else {
            null
        }

        if (matchedChatShortcut != null) {
            val resolvedChat = matchedChatShortcut.targetChatId?.let { targetId ->
                activeChats.firstOrNull { it.id == targetId }
            } ?: matchedChatShortcut.targetChatTitle?.let { targetTitle ->
                activeChats.firstOrNull { it.title.equals(targetTitle.trim(), ignoreCase = true) }
            } ?: resolveFallbackChat(activeChats, chatPriorityMap)

            val trailingAfterShortcut = normalizedPostWake
                .removePrefix(
                    matchedChatShortcut.triggerPhrase.lowercase(Locale.ROOT)
                        .replace(Regex("[^a-z0-9\\s]"), " ")
                        .replace(Regex("\\s+"), " ")
                        .trim()
                )
                .trim()
                .takeIf { it.isNotBlank() }

            val startDictation = trailingAfterShortcut == null
            var dispatched = false
            if (dispatchNavigation) {
                if (isAppForegrounded && onForegroundNavigate != null) {
                    onForegroundNavigate(resolvedChat, trailingAfterShortcut, startDictation)
                    dispatched = true
                } else {
                    val navIntent = buildChatRoutingIntent(
                        context = context,
                        targetChatId = resolvedChat.id,
                        matchedPhrase = matchedWakePhrase,
                        initialQuery = trailingAfterShortcut,
                        autoStartListening = startDictation
                    )
                    dispatched = runCatching {
                        context.startActivity(navIntent)
                        true
                    }.getOrDefault(false)
                }
            }
            return ParsedVoiceChatIntent(
                targetChat = resolvedChat,
                matchedShortcut = matchedChatShortcut,
                matchedWakePhrase = matchedWakePhrase,
                remainingQuery = trailingAfterShortcut,
                startImmediateDictation = startDictation,
                routingReason = "Custom voice shortcut \"${matchedChatShortcut.triggerPhrase}\" -> ${resolvedChat.title}",
                intentDispatched = dispatched
            )
        }

        // 2. Spoken chat-switch / open-chat command ("Hey Gemini, switch to Work Chat")
        val explicitChatSwitchTarget = parseSpokenChatSwitchOrOpenCommand(
            rawTranscript = strippedAfterWake,
            chats = activeChats,
            customWakeWords = wakeCandidates,
            chatCategoryMap = chatCategoryMap,
            chatPriorityMap = chatPriorityMap
        )
        if (explicitChatSwitchTarget != null) {
            var dispatched = false
            if (dispatchNavigation) {
                if (isAppForegrounded && onForegroundNavigate != null) {
                    onForegroundNavigate(explicitChatSwitchTarget, null, true)
                    dispatched = true
                } else {
                    val navIntent = buildChatRoutingIntent(
                        context = context,
                        targetChatId = explicitChatSwitchTarget.id,
                        matchedPhrase = matchedWakePhrase,
                        initialQuery = null,
                        autoStartListening = true
                    )
                    dispatched = runCatching {
                        context.startActivity(navIntent)
                        true
                    }.getOrDefault(false)
                }
            }
            return ParsedVoiceChatIntent(
                targetChat = explicitChatSwitchTarget,
                matchedWakePhrase = matchedWakePhrase,
                remainingQuery = null,
                startImmediateDictation = true,
                routingReason = "Spoken chat intent -> ${explicitChatSwitchTarget.title}",
                intentDispatched = dispatched
            )
        }

        // 3. Fallback to general wake routing engine
        val decision = resolveTargetChatForWakeWord(
            spokenWakePhrase = matchedWakePhrase,
            chats = activeChats,
            configuredWakeWords = configuredWakeWords,
            chatCategoryMap = chatCategoryMap,
            chatPriorityMap = chatPriorityMap,
            spokenContextOrTranscript = strippedAfterWake
        )
        val fallbackTarget = decision?.targetChat ?: resolveFallbackChat(activeChats, chatPriorityMap)
        val remainingQuery = strippedAfterWake
            .takeIf { it.isNotBlank() && !it.equals(matchedWakePhrase, ignoreCase = true) }
        val startDictation = remainingQuery == null
        var dispatched = false
        if (dispatchNavigation) {
            if (isAppForegrounded && onForegroundNavigate != null) {
                onForegroundNavigate(fallbackTarget, remainingQuery, startDictation)
                dispatched = true
            } else {
                val navIntent = buildChatRoutingIntent(
                    context = context,
                    targetChatId = fallbackTarget.id,
                    matchedPhrase = matchedWakePhrase,
                    initialQuery = remainingQuery,
                    autoStartListening = startDictation
                )
                dispatched = runCatching {
                    context.startActivity(navIntent)
                    true
                }.getOrDefault(false)
            }
        }
        return ParsedVoiceChatIntent(
            targetChat = fallbackTarget,
            matchedWakePhrase = matchedWakePhrase,
            remainingQuery = remainingQuery,
            startImmediateDictation = startDictation,
            routingReason = decision?.routingReason ?: "Fallback default chat",
            intentDispatched = dispatched
        )
    }

    /**
     * Resolves the best target chat and contextual suggestions when [spokenWakePhrase] is detected.
     *
     * Priority order:
     * 1. Spoken chat-switching / chat-opening command (e.g., `"Hey Gemini, open my work chat"` or `"switch to Family Chat"`).
     * 2. Specific wake word linked to a chat (supports multiple custom wake words per chat).
     * 3. Category / Folder match (or specific chat within a category; weighted by 4-tier priority).
     * 4. Context-aware + Priority-weighted auto-selection (Location, Time of Day, Recent Activity, 4-tier Priority).
     * 5. Fallback default chat.
     */
    fun resolveTargetChatForWakeWord(
        spokenWakePhrase: String,
        chats: List<ChatSession>,
        configuredWakeWords: List<WakeWord>,
        favoriteChatIds: Set<Long> = emptySet(),
        chatCategoryMap: Map<Long, String> = emptyMap(),
        chatTagsMap: Map<Long, Set<String>> = emptyMap(),
        chatPriorityMap: Map<Long, com.example.util.ChatPriorityLevel> = emptyMap(),
        locationProfile: com.example.util.ContextLocationProfile = com.example.util.ContextLocationProfile.AUTO_DETECT,
        contextTriggerRules: Map<com.example.util.ContextTriggerType, com.example.util.ContextChatTriggerRule> = emptyMap(),
        categoryWakeWordMap: Map<String, String> = emptyMap(),
        wakeWordActionMap: Map<String, com.example.util.WakeWordActionType> = emptyMap(),
        spokenContextOrTranscript: String = "",
        contextualRoutingEnabled: Boolean = true,
        promptFavoritesOnGeneralWake: Boolean = false,
        nowMillis: Long = System.currentTimeMillis()
    ): WakeRoutingDecision? {
        val activeChats = chats.filter { !it.isDeleted }
        if (activeChats.isEmpty()) return null

        val fallbackChat = resolveFallbackChat(activeChats, chatPriorityMap)
        val favoriteChats = activeChats.filter { favoriteChatIds.contains(it.id) }
        val suggestions = rankContextualChatSuggestions(
            chats = activeChats,
            favoriteChatIds = favoriteChatIds,
            chatCategoryMap = chatCategoryMap,
            chatPriorityMap = chatPriorityMap,
            locationProfile = locationProfile,
            nowMillis = nowMillis
        )

        val normalizedSpoken = spokenWakePhrase.trim().lowercase(Locale.ROOT)
        val cleanSpokenLookup = normalizedSpoken
            .replace(Regex("[^a-z0-9\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        val combinedSpoken = "$normalizedSpoken ${spokenContextOrTranscript.trim().lowercase(Locale.ROOT)}".trim()
        val isGenericPhrase = normalizedSpoken.isBlank() || normalizedSpoken in GENERIC_WAKE_PHRASES || cleanSpokenLookup in GENERIC_WAKE_PHRASES

        val matchedConfigured = if (cleanSpokenLookup.isNotBlank()) {
            configuredWakeWords
                .filter {
                    it.isEnabled &&
                        !it.isDeleted &&
                        it.triggerType == TriggerType.CHAT
                }
                .sortedByDescending { it.phrase.trim().length }
                .firstOrNull { candidate ->
                    val rawCandidate = candidate.phrase.trim()
                    val cleanCandidate = rawCandidate.lowercase(Locale.ROOT)
                        .replace(Regex("[^a-z0-9\\s]"), " ")
                        .replace(Regex("\\s+"), " ")
                        .trim()
                    rawCandidate.equals(spokenWakePhrase.trim(), ignoreCase = true) ||
                        (cleanCandidate.isNotBlank() && cleanCandidate == cleanSpokenLookup)
                }
        } else {
            null
        }
        val decodedMeta = com.example.util.AppSettingsManager.decodeWakeWordActionMetadata(matchedConfigured?.metadata)
        val matchedConfiguredKey = matchedConfigured?.phrase?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val mappedAction = wakeWordActionMap[normalizedSpoken]
            ?: wakeWordActionMap[cleanSpokenLookup]
            ?: wakeWordActionMap[matchedConfiguredKey]
        val resolvedActionType = when {
            decodedMeta.actionType != com.example.util.WakeWordActionType.OPEN_CHAT -> decodedMeta.actionType
            mappedAction != null -> mappedAction
            else -> com.example.util.WakeWordActionType.OPEN_CHAT
        }
        val resolvedNewChatTitle = decodedMeta.newChatTitle
        val resolvedStarterPrompt = decodedMeta.starterPrompt

        // 0. Check for explicit spoken "open my <X> chat" / "switch to <X>" command in phrase or transcript
        val spokenSwitchTarget = if (matchedConfigured != null && resolvedActionType != com.example.util.WakeWordActionType.OPEN_CHAT) {
            null
        } else {
            parseSpokenChatSwitchOrOpenCommand(
                rawTranscript = if (spokenContextOrTranscript.isNotBlank()) {
                    "$spokenWakePhrase $spokenContextOrTranscript"
                } else {
                    spokenWakePhrase
                },
                chats = activeChats,
                customWakeWords = configuredWakeWords.map { it.phrase } + categoryWakeWordMap.values,
                chatCategoryMap = chatCategoryMap,
                chatPriorityMap = chatPriorityMap
            )
        }
        if (spokenSwitchTarget != null) {
            return WakeRoutingDecision(
                targetChat = spokenSwitchTarget,
                routingSource = WakeRoutingSource.SPECIFIC_WAKE_WORD,
                routingReason = "Voice switch/open command → ${spokenSwitchTarget.title}",
                matchedWakePhrase = spokenWakePhrase.trim().ifBlank { "Hey Gemini" },
                shouldPromptFavoritesSheet = false,
                favoriteChats = favoriteChats,
                contextualSuggestions = suggestions,
                fallbackChat = fallbackChat,
                matchedActionType = resolvedActionType,
                shouldAutoOpenDirectly = true,
                newChatTitle = resolvedNewChatTitle,
                starterPrompt = resolvedStarterPrompt,
                bypassConfirmationOverlay = true
            )
        }

        // 1. Check for a specific custom wake word or linked action match first (longest compound phrase prioritized)
        if (normalizedSpoken.isNotBlank()) {
            val linkedFromConfigured = matchedConfigured?.effectiveTargetChatId?.let { targetId ->
                activeChats.firstOrNull { it.id == targetId }
            } ?: matchedConfigured?.chatTitle?.takeIf { it.isNotBlank() }?.let { title ->
                activeChats.firstOrNull { it.title.equals(title, ignoreCase = true) }
            }

            val linkedFromChatEntity = activeChats.firstOrNull { chat ->
                val cleanChatWake = chat.wakeWord.trim().lowercase(Locale.ROOT)
                    .replace(Regex("[^a-z0-9\\s]"), " ")
                    .replace(Regex("\\s+"), " ")
                    .trim()
                chat.wakeWord.trim().equals(spokenWakePhrase.trim(), ignoreCase = true) ||
                    (cleanChatWake.isNotBlank() && cleanChatWake == cleanSpokenLookup)
            }

            val isNonOpenAction = resolvedActionType != com.example.util.WakeWordActionType.OPEN_CHAT
            val specificChat = linkedFromConfigured ?: linkedFromChatEntity
            if (specificChat != null && (!isGenericPhrase || isNonOpenAction || !contextualRoutingEnabled)) {
                return WakeRoutingDecision(
                    targetChat = specificChat,
                    routingSource = WakeRoutingSource.SPECIFIC_WAKE_WORD,
                    routingReason = if (isNonOpenAction) {
                        "Action \"${resolvedActionType.displayLabel}\" via \"${matchedConfigured?.phrase ?: spokenWakePhrase.trim()}\""
                    } else {
                        "Matched wake word \"${matchedConfigured?.phrase ?: spokenWakePhrase.trim()}\" → ${specificChat.title}"
                    },
                    matchedWakePhrase = matchedConfigured?.phrase?.trim() ?: spokenWakePhrase.trim(),
                    shouldPromptFavoritesSheet = false,
                    favoriteChats = favoriteChats,
                    contextualSuggestions = suggestions,
                    fallbackChat = fallbackChat,
                    matchedActionType = resolvedActionType,
                    shouldAutoOpenDirectly = true,
                    newChatTitle = resolvedNewChatTitle,
                    starterPrompt = resolvedStarterPrompt,
                    bypassConfirmationOverlay = true
                )
            }

            // 1b. Check if the spoken wake word is assigned to a Chat Category (e.g. "Study Mode" for Learning)
            val matchedCategoryEntry = categoryWakeWordMap.entries.firstOrNull { (_, catPhrase) ->
                catPhrase.trim().equals(spokenWakePhrase.trim(), ignoreCase = true)
            }
            if (matchedCategoryEntry != null) {
                val categoryName = matchedCategoryEntry.key
                val chatsInCat = activeChats.filter { chat ->
                    chatCategoryMap[chat.id]?.equals(categoryName, ignoreCase = true) == true
                }.sortedWith(
                    compareByDescending<ChatSession> { (chatPriorityMap[it.id] ?: com.example.util.ChatPriorityLevel.NORMAL).weight }
                        .thenByDescending { it.isPinned }
                        .thenByDescending { it.lastUpdatedAt }
                )
                if (chatsInCat.isNotEmpty()) {
                    val chosenCatChat = chatsInCat.first()
                    return WakeRoutingDecision(
                        targetChat = chosenCatChat,
                        routingSource = WakeRoutingSource.CATEGORY_MATCH,
                        routingReason = "Category wake word \"${spokenWakePhrase.trim()}\" ($categoryName) → ${chosenCatChat.title}",
                        matchedWakePhrase = spokenWakePhrase.trim(),
                        shouldPromptFavoritesSheet = chatsInCat.size > 1,
                        favoriteChats = favoriteChats,
                        contextualSuggestions = suggestions,
                        fallbackChat = fallbackChat,
                        matchedCategory = categoryName,
                        categoryChats = chatsInCat,
                        matchedActionType = resolvedActionType,
                        shouldAutoOpenDirectly = true,
                        newChatTitle = resolvedNewChatTitle,
                        starterPrompt = resolvedStarterPrompt,
                        bypassConfirmationOverlay = true
                    )
                }
            }

            // 1c. Global non-OPEN_CHAT action phrase without a specific chat or category binding
            if (isNonOpenAction) {
                return WakeRoutingDecision(
                    targetChat = fallbackChat,
                    routingSource = WakeRoutingSource.SPECIFIC_WAKE_WORD,
                    routingReason = "Action \"${resolvedActionType.displayLabel}\" via \"${matchedConfigured?.phrase ?: spokenWakePhrase.trim()}\"",
                    matchedWakePhrase = matchedConfigured?.phrase?.trim() ?: spokenWakePhrase.trim(),
                    shouldPromptFavoritesSheet = false,
                    favoriteChats = favoriteChats,
                    contextualSuggestions = suggestions,
                    fallbackChat = fallbackChat,
                    matchedActionType = resolvedActionType,
                    shouldAutoOpenDirectly = true,
                    newChatTitle = resolvedNewChatTitle,
                    starterPrompt = resolvedStarterPrompt,
                    bypassConfirmationOverlay = true
                )
            }
        }

        // 2. Check for Category / Folder or Tag specification in spoken phrase or trailing utterance
        if (combinedSpoken.isNotBlank() && chatCategoryMap.isNotEmpty()) {
            val distinctCategories = chatCategoryMap.values.map { it.trim() }.filter { it.isNotBlank() }.distinct()
            val matchedCategoryName = distinctCategories.firstOrNull { cat ->
                val catLower = cat.lowercase(Locale.ROOT)
                Regex("\\b${Regex.escape(catLower)}\\b").containsMatchIn(combinedSpoken)
            }
            if (matchedCategoryName != null) {
                val chatsInCategory = activeChats.filter { chat ->
                    chatCategoryMap[chat.id]?.equals(matchedCategoryName, ignoreCase = true) == true
                }
                if (chatsInCategory.isNotEmpty()) {
                    // Check if the user also named a specific chat inside that category
                    val namedChatInCat = chatsInCategory.firstOrNull { chat ->
                        combinedSpoken.contains(chat.title.trim().lowercase(Locale.ROOT)) ||
                            combinedSpoken.contains(chat.wakeWord.trim().lowercase(Locale.ROOT))
                    }
                    val chosenTarget = namedChatInCat
                        ?: suggestions.firstOrNull { s -> chatsInCategory.any { it.id == s.chat.id } }?.chat
                        ?: chatsInCategory.first()
                    val promptDisambiguation = namedChatInCat == null && chatsInCategory.size > 1

                    return WakeRoutingDecision(
                        targetChat = chosenTarget,
                        routingSource = WakeRoutingSource.CATEGORY_MATCH,
                        routingReason = if (namedChatInCat != null) {
                            "Category \"$matchedCategoryName\" → ${namedChatInCat.title}"
                        } else if (chatsInCategory.size > 1) {
                            "Category \"$matchedCategoryName\" (${chatsInCategory.size} chats) • Choose or continue in ${chosenTarget.title}"
                        } else {
                            "Category \"$matchedCategoryName\" → ${chosenTarget.title}"
                        },
                        matchedWakePhrase = spokenWakePhrase.ifBlank { matchedCategoryName },
                        shouldPromptFavoritesSheet = promptDisambiguation,
                        favoriteChats = favoriteChats,
                        contextualSuggestions = suggestions,
                        fallbackChat = fallbackChat,
                        matchedCategory = matchedCategoryName,
                        categoryChats = chatsInCategory
                    )
                }
            }
        }

        // 3. If user enabled Favorites prompt and has favorite chats, prompt or route to top favorite
        if (promptFavoritesOnGeneralWake && favoriteChats.isNotEmpty()) {
            val primaryFav = suggestions.firstOrNull { it.isFavorite }?.chat ?: favoriteChats.first()
            return WakeRoutingDecision(
                targetChat = primaryFav,
                routingSource = WakeRoutingSource.FAVORITES_PROMPT,
                routingReason = "Choose from your ${favoriteChats.size} favorite chat(s) or contextual suggestions",
                matchedWakePhrase = spokenWakePhrase.ifBlank { "Hey Gemini" },
                shouldPromptFavoritesSheet = true,
                favoriteChats = favoriteChats,
                contextualSuggestions = suggestions,
                fallbackChat = fallbackChat
            )
        }

        // 4. Check user-configured Context-to-Chat Trigger Rules first, then Contextual Auto-Selection
        if (contextualRoutingEnabled) {
            val configuredContextMatch = com.example.util.AppSettingsManager.resolveConfiguredContextTriggerMatch(
                chats = activeChats,
                rules = contextTriggerRules,
                locationProfile = locationProfile,
                nowMillis = nowMillis
            )
            if (configuredContextMatch != null) {
                val (rule, ruleChat) = configuredContextMatch
                return WakeRoutingDecision(
                    targetChat = ruleChat,
                    routingSource = WakeRoutingSource.CONTEXTUAL_AUTO,
                    routingReason = "Context Rule (${rule.contextType.shortBadge}) → ${ruleChat.title}",
                    matchedWakePhrase = spokenWakePhrase.ifBlank { ruleChat.wakeWord },
                    shouldPromptFavoritesSheet = false,
                    favoriteChats = favoriteChats,
                    contextualSuggestions = suggestions,
                    fallbackChat = fallbackChat,
                    matchedActionType = resolvedActionType,
                    shouldAutoOpenDirectly = rule.autoOpenDirectly
                )
            }

            if (suggestions.isNotEmpty()) {
                val topSuggestion = suggestions.first()
                if (topSuggestion.score > 20) {
                    return WakeRoutingDecision(
                        targetChat = topSuggestion.chat,
                        routingSource = WakeRoutingSource.CONTEXTUAL_AUTO,
                        routingReason = "${topSuggestion.contextBadge}: ${topSuggestion.contextReason}",
                        matchedWakePhrase = spokenWakePhrase.ifBlank { topSuggestion.chat.wakeWord },
                        shouldPromptFavoritesSheet = false,
                        favoriteChats = favoriteChats,
                        contextualSuggestions = suggestions,
                        fallbackChat = fallbackChat,
                        matchedActionType = resolvedActionType
                    )
                }
            }
        }

        // 5. Fallback Default Chat
        return WakeRoutingDecision(
            targetChat = fallbackChat,
            routingSource = WakeRoutingSource.FALLBACK_DEFAULT,
            routingReason = "Fallback chat opened (unrecognized or general wake trigger)",
            matchedWakePhrase = spokenWakePhrase.ifBlank { fallbackChat.wakeWord },
            shouldPromptFavoritesSheet = false,
            favoriteChats = favoriteChats,
            contextualSuggestions = suggestions,
            fallbackChat = fallbackChat
        )
    }

    /**
     * Resolves the designated fallback chat (`isDefaultWakeChat == true`, highest priority chat, or first available chat),
     * or returns `null` if no active chats exist in the database.
     */
    fun resolveFallbackChatOrNull(
        chats: List<ChatSession>?,
        chatPriorityMap: Map<Long, com.example.util.ChatPriorityLevel> = emptyMap()
    ): ChatSession? {
        val active = chats.orEmpty().filter { !it.isDeleted && it.id > 0L }
        if (active.isEmpty()) return null
        val highestPriority = active
            .filter { (chatPriorityMap[it.id]?.weight ?: 0) >= com.example.util.ChatPriorityLevel.HIGH.weight }
            .maxByOrNull { chatPriorityMap[it.id]?.weight ?: 0 }
        return active.firstOrNull { it.isDefaultWakeChat }
            ?: highestPriority
            ?: active.firstOrNull()
    }

    /**
     * Resolves the designated fallback chat (`isDefaultWakeChat == true`, highest priority chat, or first available chat).
     * When the chat list is empty (e.g. clean install), returns a non-persisted sentinel (`id = 0L`, `title = "No Chats Found"`)
     * so callers never attempt an invalid navigation or foreign-key Room insertion against a non-existent `id = 1L`.
     */
    fun resolveFallbackChat(
        chats: List<ChatSession>?,
        chatPriorityMap: Map<Long, com.example.util.ChatPriorityLevel> = emptyMap()
    ): ChatSession {
        return resolveFallbackChatOrNull(chats, chatPriorityMap)
            ?: chats.orEmpty().firstOrNull { !it.isDeleted }
            ?: ChatSession(
                id = 0L,
                title = "No Chats Found",
                wakeWord = "Hey Gemini",
                isDefaultWakeChat = true
            )
    }

    /**
     * Ranks all active chats by contextual relevance using:
     * - 4-Tier Per-Chat Priority Level (`Critical +40`, `High +25`, `Normal +10`, `Low +0`)
     * - Location / Place Profile (`WORK`, `HOME`, `LEARNING`, `ON_THE_GO`)
     * - Time of Day (Morning 5–11, Business Hours / Workday Focus Mon–Fri 9–17, Evening/Family/Creative 18–23)
     * - Workday vs. Weekend schedule & assigned category (`Work`, `Personal`, `Learning`, `Family`, `Projects`)
     * - Pinned status (`chat.isPinned`) & Starred Favorite status (`favoriteChatIds`)
     * - Recent conversation activity (`lastUpdatedAt` within 2 hours or 24 hours)
     */
    fun rankContextualChatSuggestions(
        chats: List<ChatSession>,
        favoriteChatIds: Set<Long> = emptySet(),
        chatCategoryMap: Map<Long, String> = emptyMap(),
        chatPriorityMap: Map<Long, com.example.util.ChatPriorityLevel> = emptyMap(),
        locationProfile: com.example.util.ContextLocationProfile = com.example.util.ContextLocationProfile.AUTO_DETECT,
        nowMillis: Long = System.currentTimeMillis()
    ): List<ContextualChatSuggestion> {
        val activeChats = chats.filter { !it.isDeleted }
        if (activeChats.isEmpty()) return emptyList()

        val calendar = Calendar.getInstance().apply { timeInMillis = nowMillis }
        val hourOfDay = calendar.get(Calendar.HOUR_OF_DAY)
        val dayOfWeek = calendar.get(Calendar.DAY_OF_WEEK)
        val isWorkday = dayOfWeek in Calendar.MONDAY..Calendar.FRIDAY
        val isWorkHours = isWorkday && hourOfDay in 9..17
        val isMorning = hourOfDay in 5..11
        val isEvening = hourOfDay >= 18 || hourOfDay < 5

        val mostRecentChatId = activeChats.maxByOrNull { it.lastUpdatedAt }?.id

        return activeChats.map { chat ->
            val assignedCategory = chatCategoryMap[chat.id].orEmpty().trim()
            val priorityLevel = chatPriorityMap[chat.id] ?: com.example.util.ChatPriorityLevel.NORMAL
            val searchable = "${chat.title} ${chat.wakeWord} ${chat.systemInstruction} $assignedCategory".lowercase(Locale.ROOT)
            val isFav = favoriteChatIds.contains(chat.id)
            var score = 0
            val reasons = mutableListOf<String>()
            var badge = "Suggested"

            // 1. 4-Tier Per-Chat Priority Level weighting
            if (priorityLevel != com.example.util.ChatPriorityLevel.LOW) {
                score += priorityLevel.weight
                if (priorityLevel == com.example.util.ChatPriorityLevel.CRITICAL ||
                    priorityLevel == com.example.util.ChatPriorityLevel.HIGH
                ) {
                    badge = priorityLevel.displayLabel
                    reasons.add(priorityLevel.displayLabel)
                }
            }

            // 2. Location / Place Profile Context match
            val isWorkCategory = assignedCategory.equals("Work", ignoreCase = true) ||
                assignedCategory.equals("Projects", ignoreCase = true)
            val isLearningCategory = assignedCategory.equals("Learning", ignoreCase = true) ||
                assignedCategory.equals("Research", ignoreCase = true)
            val isFamilyOrPersonalCategory = assignedCategory.equals("Family", ignoreCase = true) ||
                assignedCategory.equals("Personal", ignoreCase = true)

            when (locationProfile) {
                com.example.util.ContextLocationProfile.WORK -> {
                    if (isWorkCategory || WORKDAY_KEYWORDS.any { searchable.contains(it) }) {
                        score += 36
                        badge = "At Work • Work Chat"
                        reasons.add("Matches Work location context")
                    }
                }
                com.example.util.ContextLocationProfile.HOME -> {
                    if (isFamilyOrPersonalCategory || EVENING_CREATIVE_KEYWORDS.any { searchable.contains(it) }) {
                        score += 36
                        badge = "At Home • Family & Personal"
                        reasons.add("Matches Home location context")
                    }
                }
                com.example.util.ContextLocationProfile.LEARNING -> {
                    if (isLearningCategory || LEARNING_KEYWORDS.any { searchable.contains(it) } || chat.iconName.equals("Book", ignoreCase = true)) {
                        score += 36
                        badge = "Campus • Learning"
                        reasons.add("Matches Learning location context")
                    }
                }
                else -> Unit
            }

            // 3. Business Hours / Workday Focus match (e.g. "Work Chat", "Work Projects", "Code Mode")
            if (isWorkHours && (WORKDAY_KEYWORDS.any { searchable.contains(it) } || isWorkCategory || chat.iconName.equals("Code", ignoreCase = true))) {
                score += 48
                badge = "Business Hours • Work"
                reasons.add("Relevant for business hours")
            }

            // 4. Learning / Study category match
            if (isLearningCategory || LEARNING_KEYWORDS.any { searchable.contains(it) } || chat.iconName.equals("Book", ignoreCase = true)) {
                score += 22
                if (badge == "Suggested") badge = "Learning & Study"
                reasons.add("Learning category")
            }

            // 5. Morning Briefing match
            if (isMorning && MORNING_KEYWORDS.any { searchable.contains(it) }) {
                score += 40
                if (badge == "Suggested") badge = "Morning Routine"
                reasons.add("Matches morning schedule")
            }

            // 6. Evening / Family / Personal / Weekend match (e.g. "Family Chat", "Evening", "Creative")
            if ((isEvening || !isWorkday) && (EVENING_CREATIVE_KEYWORDS.any { searchable.contains(it) } || isFamilyOrPersonalCategory || chat.iconName.equals("Lightbulb", ignoreCase = true))) {
                score += 46
                val isFamilyMatch = searchable.contains("family") || searchable.contains("home") || searchable.contains("dinner") || assignedCategory.equals("Family", ignoreCase = true)
                badge = when {
                    isFamilyMatch && isEvening -> "Evening • Family Chat"
                    isFamilyMatch -> "Family & Home"
                    !isWorkday -> "Weekend Creative"
                    else -> "Evening Focus"
                }
                reasons.add(
                    if (isFamilyMatch) "Relevant for evening & family time"
                    else if (!isWorkday) "Great for weekend brainstorming"
                    else "Matches evening hours"
                )
            }

            // 7. Pinned chat boost
            if (chat.isPinned) {
                score += 28
                if (badge == "Suggested") badge = "Pinned Chat"
                reasons.add("Pinned session")
            }

            // 8. Recent conversation activity
            val ageMinutes = ((nowMillis - chat.lastUpdatedAt).coerceAtLeast(0L)) / 60_000L
            when {
                chat.id == mostRecentChatId && ageMinutes <= 120L -> {
                    score += 30
                    if (badge == "Suggested") badge = "Recent Activity"
                    reasons.add("Active ${ageMinutes.coerceAtLeast(1)}m ago")
                }
                ageMinutes <= 24L * 60L -> {
                    score += 15
                    reasons.add("Used today")
                }
            }

            // 9. Favorite boost
            if (isFav) {
                score += 25
                if (badge == "Suggested") badge = "Favorite"
                reasons.add("Starred favorite")
            }

            // 10. Voice command usage boost
            if (chat.totalVoiceCommands > 0) {
                score += (chat.totalVoiceCommands * 3).coerceAtMost(15)
            }

            // 11. Default wake chat baseline
            if (chat.isDefaultWakeChat) {
                score += 12
                if (reasons.isEmpty()) {
                    badge = "Pre-Selected Default"
                    reasons.add("Default wake-word chat")
                }
            }

            val reasonSummary = if (reasons.isNotEmpty()) {
                reasons.distinct().joinToString(" • ")
            } else {
                "General conversation"
            }

            ContextualChatSuggestion(
                chat = chat,
                score = score,
                isFavorite = isFav,
                contextReason = reasonSummary,
                contextBadge = badge
            )
        }.sortedWith(
            compareByDescending<ContextualChatSuggestion> { it.score }
                .thenByDescending { (chatPriorityMap[it.chat.id] ?: com.example.util.ChatPriorityLevel.NORMAL).weight }
                .thenByDescending { it.chat.isPinned }
                .thenByDescending { it.isFavorite }
                .thenByDescending { it.chat.lastUpdatedAt }
        )
    }

    /**
     * Generates an instant local summary of the most recent messages in [chat] when opened
     * via a wake word so the user can immediately grasp the conversation context without scrolling.
     */
    fun buildInstantWakeConversationSummary(
        chat: ChatSession,
        messages: List<ChatMessage>,
        matchedWakeWord: String = chat.wakeWord,
        routingSource: WakeRoutingSource = WakeRoutingSource.SPECIFIC_WAKE_WORD,
        routingReason: String = "Opened via wake word \"$matchedWakeWord\""
    ): WakeConversationSummary {
        val validMessages = messages
            .filter { !it.isDeleted && it.hasPersistableContent }
            .sortedWith(compareBy<ChatMessage> { it.timestamp }.thenBy { it.id })

        val recentSlice = validMessages.takeLast(6)
        val timeFormat = SimpleDateFormat("h:mm a", Locale.getDefault())

        val bullets = if (recentSlice.isEmpty()) {
            listOf(
                "No prior messages in ${chat.title} yet.",
                "Speak your prompt or tap the microphone to start this session."
            )
        } else {
            val lastUserMsg = recentSlice.lastOrNull { it.sender.equals("user", ignoreCase = true) }
            val lastGeminiMsg = recentSlice.lastOrNull { !it.sender.equals("user", ignoreCase = true) }
            val earliestInSlice = recentSlice.first()

            buildList {
                if (lastUserMsg != null) {
                    val snippet = lastUserMsg.content.replace("\n", " ").trim().take(110)
                    val ellipsis = if (lastUserMsg.content.length > 110) "…" else ""
                    add("Last You (${timeFormat.format(Date(lastUserMsg.timestamp))}): \"$snippet$ellipsis\"")
                }
                if (lastGeminiMsg != null) {
                    val snippet = lastGeminiMsg.content.replace("\n", " ").trim().take(130)
                    val ellipsis = if (lastGeminiMsg.content.length > 130) "…" else ""
                    add("Last Gemini (${timeFormat.format(Date(lastGeminiMsg.timestamp))}): \"$snippet$ellipsis\"")
                }
                if (recentSlice.size > 2) {
                    val wakeCount = recentSlice.count { it.triggeredByWakeWord }
                    add("Recent context: ${recentSlice.size} recent turns (${wakeCount} voice-triggered) since ${timeFormat.format(Date(earliestInSlice.timestamp))}.")
                }
            }
        }

        val topics = extractKeyTopics(recentSlice, chat.title)
        val headline = if (validMessages.isEmpty()) {
            "Fresh conversation • Ready for \"${matchedWakeWord.ifBlank { chat.wakeWord }}\""
        } else {
            "Recap of last ${recentSlice.size} of ${validMessages.size} message(s) in ${chat.title}"
        }

        return WakeConversationSummary(
            chatId = chat.id,
            chatTitle = chat.title,
            matchedWakeWord = matchedWakeWord.ifBlank { chat.wakeWord },
            routingSource = routingSource,
            routingReason = routingReason,
            headline = headline,
            instantRecapBullets = bullets,
            keyTopics = topics,
            recentMessageCount = validMessages.size
        )
    }

    private fun extractKeyTopics(messages: List<ChatMessage>, fallbackTitle: String): List<String> {
        val stopWords = setOf(
            "the", "and", "for", "that", "this", "with", "from", "have", "your", "what",
            "when", "where", "which", "would", "could", "should", "about", "into", "just",
            "like", "some", "more", "than", "then", "them", "they", "were", "been", "will",
            "hello", "gemini", "please", "help", "can", "you", "are", "how", "make", "tell"
        )
        val counts = mutableMapOf<String, Int>()
        messages.forEach { msg ->
            msg.content
                .lowercase(Locale.ROOT)
                .split("[^a-z0-9]+".toRegex())
                .filter { it.length in 4..18 && it !in stopWords }
                .forEach { word ->
                    counts[word] = (counts[word] ?: 0) + 1
                }
        }
        val topWords = counts.entries
            .sortedByDescending { it.value }
            .take(4)
            .map { entry -> entry.key.replaceFirstChar { it.titlecase(Locale.ROOT) } }

        return if (topWords.isNotEmpty()) topWords else listOf(fallbackTitle)
    }

    /**
     * Searches across all non-deleted chat messages for [rawQuery] using case-insensitive keyword
     * matching and returns matching [ChatHistorySearchSnippet] items with context snippets and
     * character highlight ranges.
     */
    fun searchAcrossChatHistories(
        rawQuery: String,
        chats: List<ChatSession>,
        messages: List<ChatMessage>,
        chatCategoryMap: Map<Long, String> = emptyMap(),
        maxResults: Int = 40
    ): List<ChatHistorySearchSnippet> {
        val query = rawQuery.trim()
        if (query.isBlank()) return emptyList()

        val chatById = chats.filter { !it.isDeleted }.associateBy { it.id }
        val lowerQuery = query.lowercase(Locale.ROOT)

        return messages
            .asSequence()
            .filter { !it.isDeleted && it.hasPersistableContent && chatById.containsKey(it.chatId) }
            .mapNotNull { msg ->
                val cleanContent = msg.content.replace('\n', ' ').trim()
                val matchIndex = cleanContent.lowercase(Locale.ROOT).indexOf(lowerQuery)
                if (matchIndex < 0) return@mapNotNull null

                val parentChat = chatById[msg.chatId] ?: return@mapNotNull null
                val radius = 52
                val windowStart = (matchIndex - radius).coerceAtLeast(0)
                val windowEnd = (matchIndex + query.length + radius).coerceAtMost(cleanContent.length)
                val prefixEllipsis = if (windowStart > 0) "…" else ""
                val suffixEllipsis = if (windowEnd < cleanContent.length) "…" else ""
                val snippetBody = cleanContent.substring(windowStart, windowEnd)
                val snippetText = "$prefixEllipsis$snippetBody$suffixEllipsis"
                val highlightStart = prefixEllipsis.length + (matchIndex - windowStart)
                val highlightEnd = (highlightStart + query.length).coerceAtMost(snippetText.length)

                ChatHistorySearchSnippet(
                    messageId = msg.id,
                    chatId = msg.chatId,
                    chatTitle = parentChat.title,
                    chatCategory = chatCategoryMap[msg.chatId],
                    sender = msg.sender,
                    timestamp = msg.timestamp,
                    fullContent = msg.content,
                    snippetText = snippetText,
                    matchStartInSnippet = highlightStart,
                    matchEndInSnippet = highlightEnd
                )
            }
            .sortedByDescending { it.timestamp }
            .take(maxResults)
            .toList()
    }

    private const val VOICE_INTERACTION_PREFS_NAME = "voice_interaction_history_prefs"
    private const val KEY_VOICE_INTERACTION_HISTORY_JSON = "voice_interaction_history_v1"
    private const val MAX_VOICE_INTERACTION_LOG_ENTRIES = 200

    private val _voiceInteractionHistory =
        kotlinx.coroutines.flow.MutableStateFlow<List<VoiceInteractionLogEntry>>(emptyList())

    /**
     * Reactive stream of recent wake-word detections and corresponding chat routing actions
     * for the Voice Interaction History debugging screen.
     */
    val voiceInteractionHistory: kotlinx.coroutines.flow.StateFlow<List<VoiceInteractionLogEntry>> =
        _voiceInteractionHistory

    /**
     * Loads persisted [VoiceInteractionLogEntry] records from SharedPreferences into [voiceInteractionHistory].
     */
    fun loadVoiceInteractionHistory(context: Context): List<VoiceInteractionLogEntry> {
        return try {
            val prefs = context.applicationContext.getSharedPreferences(
                VOICE_INTERACTION_PREFS_NAME,
                Context.MODE_PRIVATE
            )
            val rawJson = prefs.getString(KEY_VOICE_INTERACTION_HISTORY_JSON, null)
            if (rawJson.isNullOrBlank()) {
                _voiceInteractionHistory.value
            } else {
                val arr = org.json.JSONArray(rawJson)
                val parsed = buildList {
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        val outcomeName = obj.optString("routingOutcome", VoiceRoutingOutcome.ROUTED_TO_CHAT.name)
                        val outcome = VoiceRoutingOutcome.entries.firstOrNull { it.name == outcomeName }
                            ?: VoiceRoutingOutcome.ROUTED_TO_CHAT
                        val rawChatId = obj.optLong("targetChatId", -1L)
                        add(
                            VoiceInteractionLogEntry(
                                id = obj.optString("id", java.util.UUID.randomUUID().toString()),
                                timestampEpochMs = obj.optLong("timestampEpochMs", System.currentTimeMillis()),
                                detectedWakePhrase = obj.optString("detectedWakePhrase", "Hey Gemini"),
                                rawTranscript = obj.optString("rawTranscript", "Hey Gemini"),
                                followUpQuery = obj.optString("followUpQuery", "").takeIf { it.isNotBlank() },
                                confidenceScore = obj.optDouble("confidenceScore", 0.85).toFloat(),
                                acousticRmsDb = obj.optDouble("acousticRmsDb", 42.0).toFloat(),
                                routingOutcome = outcome,
                                targetChatId = rawChatId.takeIf { it > 0L },
                                targetChatTitle = obj.optString("targetChatTitle", "").takeIf { it.isNotBlank() },
                                routingDetail = obj.optString("routingDetail", outcome.displayLabel),
                                batteryRestrictedAtDetection = obj.optBoolean("batteryRestrictedAtDetection", false)
                            )
                        )
                    }
                }
                if (parsed.isNotEmpty() || _voiceInteractionHistory.value.isEmpty()) {
                    _voiceInteractionHistory.value = parsed
                }
                _voiceInteractionHistory.value
            }
        } catch (_: Throwable) {
            _voiceInteractionHistory.value
        }
    }

    /**
     * Records a wake-word detection and its corresponding chat routing action into
     * [voiceInteractionHistory] and persists the log for debugging.
     */
    fun recordVoiceInteraction(
        context: Context? = null,
        detectedWakePhrase: String,
        rawTranscript: String = detectedWakePhrase,
        followUpQuery: String? = null,
        confidenceScore: Float = 0.88f,
        acousticRmsDb: Float = 45.0f,
        routingOutcome: VoiceRoutingOutcome,
        targetChatId: Long? = null,
        targetChatTitle: String? = null,
        routingDetail: String = routingOutcome.displayLabel,
        timestampEpochMs: Long = System.currentTimeMillis()
    ): VoiceInteractionLogEntry {
        val batteryRestricted = if (context != null) {
            try {
                PermissionGuard.checkBatteryOptimization(context).isRestricted
            } catch (_: Throwable) {
                false
            }
        } else {
            PermissionGuard.lastBatteryOptimizationStatus.value?.isRestricted == true
        }

        val entry = VoiceInteractionLogEntry(
            id = java.util.UUID.randomUUID().toString(),
            timestampEpochMs = timestampEpochMs,
            detectedWakePhrase = detectedWakePhrase.trim().ifBlank { "Hey Gemini" },
            rawTranscript = rawTranscript.trim().ifBlank { detectedWakePhrase.trim().ifBlank { "Hey Gemini" } },
            followUpQuery = followUpQuery?.trim()?.takeIf { it.isNotBlank() },
            confidenceScore = confidenceScore.coerceIn(0f, 1f),
            acousticRmsDb = acousticRmsDb,
            routingOutcome = routingOutcome,
            targetChatId = targetChatId?.takeIf { it > 0L },
            targetChatTitle = targetChatTitle?.trim()?.takeIf { it.isNotBlank() },
            routingDetail = routingDetail.trim().ifBlank { routingOutcome.displayLabel },
            batteryRestrictedAtDetection = batteryRestricted
        )

        val updated = (listOf(entry) + _voiceInteractionHistory.value)
            .take(MAX_VOICE_INTERACTION_LOG_ENTRIES)
        _voiceInteractionHistory.value = updated

        if (context != null) {
            persistVoiceInteractionHistory(context, updated)
        }
        return entry
    }

    /**
     * Clears all recorded [VoiceInteractionLogEntry] items from memory and SharedPreferences.
     */
    fun clearVoiceInteractionHistory(context: Context? = null) {
        _voiceInteractionHistory.value = emptyList()
        if (context != null) {
            try {
                context.applicationContext
                    .getSharedPreferences(VOICE_INTERACTION_PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .remove(KEY_VOICE_INTERACTION_HISTORY_JSON)
                    .apply()
            } catch (_: Throwable) {}
        }
    }

    /**
     * Formats the Voice Interaction History log into a human-readable, copyable debug report.
     */
    fun formatVoiceInteractionLogForClipboard(entries: List<VoiceInteractionLogEntry>): String {
        if (entries.isEmpty()) {
            return "=== VOICE INTERACTION HISTORY LOG ===\n(No wake-word detections recorded yet)"
        }
        val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
        return buildString {
            appendLine("=== VOICE INTERACTION HISTORY LOG (${entries.size} entries) ===")
            entries.forEachIndexed { index, entry ->
                val ts = sdf.format(Date(entry.timestampEpochMs))
                val confPct = (entry.confidenceScore * 100).toInt()
                val rmsStr = String.format(Locale.US, "%.1f dB", entry.acousticRmsDb)
                val chatLabel = if (entry.targetChatId != null) {
                    "${entry.targetChatTitle ?: "Chat"} (ID=${entry.targetChatId})"
                } else {
                    "None"
                }
                appendLine(
                    "#${index + 1} [$ts] Wake=\"${entry.detectedWakePhrase}\" | Outcome=${entry.routingOutcome.name} (${entry.routingOutcome.displayLabel}) | Confidence=$confPct% ($rmsStr) | Target=$chatLabel | BatteryRestricted=${entry.batteryRestrictedAtDetection}"
                )
                if (!entry.followUpQuery.isNullOrBlank()) {
                    appendLine("   FollowUp: \"${entry.followUpQuery}\"")
                }
                appendLine("   Detail: ${entry.routingDetail}")
            }
        }.trimEnd()
    }

    const val SETTINGS_VOICE_HISTORY_MAX_ITEMS = 10

    /**
     * Returns the last [SETTINGS_VOICE_HISTORY_MAX_ITEMS] (10) detected wake-word triggers
     * and their subsequent intent/routing actions for the Settings 'Voice History' tab.
     * Seamlessly backfills from [fallbackWakeWordLogs] (excluding `[SR-Trace]` diagnostic lines)
     * if any legacy wake-word detections are not yet represented in [interactionEntries].
     */
    fun getLastTenWakeWordAuditLogs(
        interactionEntries: List<VoiceInteractionLogEntry> = _voiceInteractionHistory.value,
        fallbackWakeWordLogs: List<WakeWordLogEntry> = emptyList(),
        availableChats: List<ChatSession> = emptyList()
    ): List<VoiceInteractionLogEntry> {
        val synthesizedFallback = fallbackWakeWordLogs
            .filter { !it.wakeWord.startsWith("[SR-Trace]") && it.wakeWord.isNotBlank() }
            .mapNotNull { log ->
                val alreadyInPrimary = interactionEntries.any { primary ->
                    primary.detectedWakePhrase.equals(log.wakeWord, ignoreCase = true) &&
                        kotlin.math.abs(primary.timestampEpochMs - log.timestamp) <= 2_500L
                }
                if (alreadyInPrimary) {
                    null
                } else {
                    val matchedChat = availableChats.firstOrNull {
                        it.title.equals(log.chatTitle, ignoreCase = true) ||
                            it.wakeWord.equals(log.wakeWord, ignoreCase = true)
                    }
                    VoiceInteractionLogEntry(
                        id = "wake_log_${log.timestamp}_${log.wakeWord.hashCode()}",
                        timestampEpochMs = log.timestamp,
                        detectedWakePhrase = log.wakeWord,
                        rawTranscript = log.wakeWord,
                        followUpQuery = null,
                        confidenceScore = 0.88f,
                        acousticRmsDb = log.rmsDb,
                        routingOutcome = VoiceRoutingOutcome.ROUTED_TO_CHAT,
                        targetChatId = matchedChat?.id,
                        targetChatTitle = log.chatTitle.ifBlank { matchedChat?.title ?: "Gemini" },
                        routingDetail = "Wake-word trigger routed intent to chat \"${log.chatTitle.ifBlank { "Gemini" }}\"",
                        batteryRestrictedAtDetection = false
                    )
                }
            }

        return (interactionEntries + synthesizedFallback)
            .sortedByDescending { it.timestampEpochMs }
            .take(SETTINGS_VOICE_HISTORY_MAX_ITEMS)
    }

    /**
     * Formats a single [VoiceInteractionLogEntry] audit card for copying to the clipboard.
     */
    fun formatSingleVoiceInteractionForClipboard(
        entry: VoiceInteractionLogEntry,
        rank: Int = 1
    ): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
        val ts = sdf.format(Date(entry.timestampEpochMs))
        val confPct = (entry.confidenceScore * 100).toInt()
        val rmsStr = String.format(Locale.US, "%.1f dB", entry.acousticRmsDb)
        val chatLabel = if (entry.targetChatId != null) {
            "${entry.targetChatTitle ?: "Chat"} (ID=${entry.targetChatId})"
        } else {
            entry.targetChatTitle ?: "None"
        }
        return buildString {
            appendLine("[#$rank • $ts] Wake Trigger: \"${entry.detectedWakePhrase}\"")
            appendLine("Intent Action : ${entry.routingOutcome.displayLabel} (${entry.routingOutcome.name})")
            appendLine("Target Chat   : $chatLabel")
            appendLine("Audio Metrics : Confidence $confPct% • Acoustic Level $rmsStr")
            if (!entry.followUpQuery.isNullOrBlank()) {
                appendLine("Spoken Prompt : \"${entry.followUpQuery}\"")
            }
            append("Audit Detail  : ${entry.routingDetail}")
        }
    }

    /**
     * Builds a suggested `.txt` filename for exporting the last 10 wake-word trigger audit logs.
     */
    fun buildSuggestedLastTenAuditFileName(nowEpochMs: Long = System.currentTimeMillis()): String {
        val sdf = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
        return "wake_word_audit_last10_${sdf.format(Date(nowEpochMs))}.txt"
    }

    /**
     * Formats an epoch timestamp across common human-readable date and time patterns so users can
     * search Voice History by typing partial dates or times (e.g. "10:30", "Nov 12", "2026-11-12", "2:15 PM").
     */
    fun formatTimestampSearchTokens(timestampEpochMs: Long): String {
        val date = Date(timestampEpochMs)
        val patterns = listOf(
            "MMM d, HH:mm:ss",
            "MMM dd, HH:mm:ss",
            "yyyy-MM-dd HH:mm:ss",
            "MM/dd/yyyy HH:mm",
            "h:mm a",
            "h:mm:ss a",
            "EEEE MMM d yyyy"
        )
        return patterns.joinToString(" | ") { pattern ->
            SimpleDateFormat(pattern, Locale.US).format(date)
        }
    }

    /**
     * Filters wake-word audit log entries by keyword (wake phrase, spoken follow-up prompt,
     * transcript, target chat title, intent outcome/detail) OR formatted timestamp string,
     * combined with a [VoiceHistoryQuickTimeFilter] chip (`All`, `Today`, `Last 1h`, `Last 24h`).
     */
    fun filterWakeWordAuditLogsByKeywordOrTimestamp(
        entries: List<VoiceInteractionLogEntry>,
        searchQuery: String = "",
        timeFilter: VoiceHistoryQuickTimeFilter = VoiceHistoryQuickTimeFilter.ALL,
        nowEpochMs: Long = System.currentTimeMillis()
    ): List<VoiceInteractionLogEntry> {
        val cleanQuery = searchQuery.trim()
        val minTimestampMs: Long? = when (timeFilter) {
            VoiceHistoryQuickTimeFilter.ALL -> null
            VoiceHistoryQuickTimeFilter.TODAY -> {
                Calendar.getInstance().apply {
                    timeInMillis = nowEpochMs
                    set(Calendar.HOUR_OF_DAY, 0)
                    set(Calendar.MINUTE, 0)
                    set(Calendar.SECOND, 0)
                    set(Calendar.MILLISECOND, 0)
                }.timeInMillis
            }
            VoiceHistoryQuickTimeFilter.LAST_1H -> nowEpochMs - 60L * 60L * 1000L
            VoiceHistoryQuickTimeFilter.LAST_24H -> nowEpochMs - 24L * 60L * 60L * 1000L
        }

        return entries.filter { entry ->
            val matchesTimeChip = minTimestampMs == null || entry.timestampEpochMs >= minTimestampMs
            val matchesKeywordOrTimestamp = if (cleanQuery.isBlank()) {
                true
            } else {
                val formattedTsTokens = formatTimestampSearchTokens(entry.timestampEpochMs)
                entry.detectedWakePhrase.contains(cleanQuery, ignoreCase = true) ||
                    entry.rawTranscript.contains(cleanQuery, ignoreCase = true) ||
                    (entry.followUpQuery?.contains(cleanQuery, ignoreCase = true) == true) ||
                    (entry.targetChatTitle?.contains(cleanQuery, ignoreCase = true) == true) ||
                    entry.routingDetail.contains(cleanQuery, ignoreCase = true) ||
                    entry.routingOutcome.displayLabel.contains(cleanQuery, ignoreCase = true) ||
                    formattedTsTokens.contains(cleanQuery, ignoreCase = true) ||
                    entry.timestampEpochMs.toString().contains(cleanQuery)
            }
            matchesTimeChip && matchesKeywordOrTimestamp
        }
    }

    /**
     * Generates a complete plain-text (`.txt`) external audit report containing:
     * 1. Device & Wake Configuration Header (Device model/manufacturer, Android SDK, permissions,
     *    battery optimization status, Hands-Free Radar state, wake sensitivity, active wake phrases)
     * 2. The wake-word triggers and their subsequent intent actions (either all last 10 or the
     *    currently filtered subset when [filteredEntriesOverride] / [activeSearchQuery] / [activeTimeFilter] is active).
     */
    fun buildLastTenWakeWordAuditTextReport(
        context: Context? = null,
        interactionEntries: List<VoiceInteractionLogEntry> = _voiceInteractionHistory.value,
        fallbackWakeWordLogs: List<WakeWordLogEntry> = emptyList(),
        availableChats: List<ChatSession> = emptyList(),
        configuredWakeWords: List<WakeWord> = emptyList(),
        wakeWordSensitivity: Float = 0.78f,
        isHandsFreeActive: Boolean = false,
        isSleepMode: Boolean = false,
        filteredEntriesOverride: List<VoiceInteractionLogEntry>? = null,
        activeSearchQuery: String = "",
        activeTimeFilter: VoiceHistoryQuickTimeFilter = VoiceHistoryQuickTimeFilter.ALL,
        exportedAtEpochMs: Long = System.currentTimeMillis()
    ): String {
        val baseLastTen = getLastTenWakeWordAuditLogs(
            interactionEntries = interactionEntries,
            fallbackWakeWordLogs = fallbackWakeWordLogs,
            availableChats = availableChats
        )
        val lastTen = filteredEntriesOverride ?: if (activeSearchQuery.isNotBlank() || activeTimeFilter != VoiceHistoryQuickTimeFilter.ALL) {
            filterWakeWordAuditLogsByKeywordOrTimestamp(
                entries = baseLastTen,
                searchQuery = activeSearchQuery,
                timeFilter = activeTimeFilter,
                nowEpochMs = exportedAtEpochMs
            )
        } else {
            baseLastTen
        }
        val tsFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
        val deviceManufacturer = android.os.Build.MANUFACTURER?.takeIf { it.isNotBlank() } ?: "Samsung"
        val deviceModel = android.os.Build.MODEL?.takeIf { it.isNotBlank() } ?: "Galaxy Note 20 5G"
        val sdkInt = android.os.Build.VERSION.SDK_INT
        val releaseVer = android.os.Build.VERSION.RELEASE ?: "Android"

        val recordAudioGranted = if (context != null) {
            androidx.core.content.ContextCompat.checkSelfPermission(
                context,
                android.Manifest.permission.RECORD_AUDIO
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        val batteryStatusLabel = if (context != null) {
            try {
                val status = PermissionGuard.checkBatteryOptimization(context)
                if (status.isRestricted) "RESTRICTED (Background throttling risk)" else "UNRESTRICTED (Optimal)"
            } catch (_: Throwable) {
                "UNKNOWN"
            }
        } else {
            "UNRESTRICTED (Optimal)"
        }

        val activeWakePhraseList = (
            configuredWakeWords.filter { it.isEnabled }.map { it.phrase.trim() } +
                availableChats.map { it.wakeWord.trim() }
            )
            .filter { it.isNotBlank() }
            .distinct()
            .ifEmpty { listOf("Hey Gemini") }

        val routedCount = lastTen.count {
            it.routingOutcome == VoiceRoutingOutcome.ROUTED_TO_CHAT ||
                it.routingOutcome == VoiceRoutingOutcome.FALLBACK_CHAT
        }
        val blockedCount = lastTen.count {
            it.routingOutcome == VoiceRoutingOutcome.EMPTY_STATE_BLOCKED ||
                it.routingOutcome == VoiceRoutingOutcome.PERMISSION_BLOCKED
        }
        val avgConfidencePct = if (lastTen.isNotEmpty()) {
            (lastTen.map { it.confidenceScore }.average() * 100.0).toInt()
        } else {
            0
        }

        return buildString {
            appendLine("======================================================================")
            appendLine("         WAKE-WORD & INTENT AUDIT REPORT (LAST 10 TRIGGERS)           ")
            appendLine("======================================================================")
            appendLine("Exported At          : ${tsFormat.format(Date(exportedAtEpochMs))}")
            appendLine("Device Hardware      : $deviceManufacturer $deviceModel (Android $releaseVer / API $sdkInt)")
            appendLine("Microphone Perm      : ${if (recordAudioGranted) "GRANTED" else "DENIED"}")
            appendLine("Battery Optimization : $batteryStatusLabel")
            appendLine("----------------------------------------------------------------------")
            appendLine("                   WAKE & AUDIO CONFIGURATION HEADER                  ")
            appendLine("----------------------------------------------------------------------")
            appendLine("Hands-Free Radar     : ${if (isHandsFreeActive && !isSleepMode) "ACTIVE (Listening)" else if (isSleepMode) "SLEEP MODE" else "STANDBY (Disabled)"}")
            appendLine("Wake Sensitivity     : ${(wakeWordSensitivity.coerceIn(0.50f, 0.98f) * 100).toInt()}%")
            appendLine("Active Chat Sessions : ${availableChats.size}")
            appendLine("Configured Wake Words: ${activeWakePhraseList.joinToString(", ") { "\"$it\"" }}")
            if (activeSearchQuery.isNotBlank() || activeTimeFilter != VoiceHistoryQuickTimeFilter.ALL) {
                appendLine("Active Filter        : Query=\"${activeSearchQuery.trim().ifBlank { "(Any)" }}\" | TimeWindow=${activeTimeFilter.displayLabel}")
            }
            appendLine("Audit Window Summary : Showing ${lastTen.size} of ${SETTINGS_VOICE_HISTORY_MAX_ITEMS} max triggers | Routed=$routedCount | Blocked=$blockedCount | AvgConfidence=$avgConfidencePct%")
            appendLine("======================================================================")
            if (lastTen.isEmpty()) {
                appendLine("(No wake-word trigger events recorded yet)")
            } else {
                lastTen.forEachIndexed { index, entry ->
                    val ts = tsFormat.format(Date(entry.timestampEpochMs))
                    val confPct = (entry.confidenceScore * 100).toInt()
                    val rmsStr = String.format(Locale.US, "%.1f dB", entry.acousticRmsDb)
                    val chatLabel = if (entry.targetChatId != null) {
                        "${entry.targetChatTitle ?: "Chat"} (ID=${entry.targetChatId})"
                    } else {
                        entry.targetChatTitle ?: "None"
                    }
                    appendLine(
                        "#${index + 1} [$ts] Wake=\"${entry.detectedWakePhrase}\" | Intent=${entry.routingOutcome.displayLabel} (${entry.routingOutcome.name})"
                    )
                    appendLine("   Target Chat        : $chatLabel")
                    appendLine("   Audio Telemetry    : Confidence=$confPct% | Acoustic RMS=$rmsStr | BatteryRestricted=${entry.batteryRestrictedAtDetection}")
                    appendLine("   Raw Transcript     : \"${entry.rawTranscript}\"")
                    if (!entry.followUpQuery.isNullOrBlank()) {
                        appendLine("   Spoken Follow-Up   : \"${entry.followUpQuery}\"")
                    }
                    appendLine("   Subsequent Action  : ${entry.routingDetail}")
                    appendLine("----------------------------------------------------------------------")
                }
            }
        }.trimEnd()
    }

    /**
     * Writes [reportText] to a temporary `.txt` file in `cacheDir/exported_voice_logs/` and launches
     * the Android System Share Sheet (`Intent.ACTION_SEND`) with a [androidx.core.content.FileProvider]
     * stream attachment and plain-text body fallback.
     */
    fun shareLastTenWakeWordAuditAsTxtFile(
        context: Context,
        reportText: String,
        fileName: String = buildSuggestedLastTenAuditFileName()
    ): java.io.File {
        val file = exportVoiceInteractionLogToFile(
            context = context,
            reportText = reportText,
            fileName = fileName
        )
        try {
            val contentUri = runCatching {
                androidx.core.content.FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    file
                )
            }.getOrNull()

            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "Wake-Word & Intent Audit Report ($fileName)")
                putExtra(Intent.EXTRA_TEXT, reportText)
                if (contentUri != null) {
                    putExtra(Intent.EXTRA_STREAM, contentUri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            }
            val chooserIntent = Intent.createChooser(sendIntent, "Export Wake-Word Audit Log (.txt)").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(chooserIntent)
        } catch (_: Throwable) {
        }
        return file
    }

    /**
     * Resolves inclusive `[startEpochMs, endEpochMs]` bounds for the given [datePreset].
     */
    fun resolveDateRangeBounds(
        datePreset: VoiceInteractionDateRangePreset,
        customStartEpochMs: Long? = null,
        customEndEpochMs: Long? = null,
        nowEpochMs: Long = System.currentTimeMillis()
    ): Pair<Long?, Long?> {
        return when (datePreset) {
            VoiceInteractionDateRangePreset.ALL_TIME -> null to null
            VoiceInteractionDateRangePreset.TODAY -> {
                val cal = Calendar.getInstance().apply {
                    timeInMillis = nowEpochMs
                    set(Calendar.HOUR_OF_DAY, 0)
                    set(Calendar.MINUTE, 0)
                    set(Calendar.SECOND, 0)
                    set(Calendar.MILLISECOND, 0)
                }
                cal.timeInMillis to nowEpochMs
            }
            VoiceInteractionDateRangePreset.LAST_24_HOURS ->
                (nowEpochMs - 24L * 60L * 60L * 1000L) to nowEpochMs
            VoiceInteractionDateRangePreset.LAST_7_DAYS ->
                (nowEpochMs - 7L * 24L * 60L * 60L * 1000L) to nowEpochMs
            VoiceInteractionDateRangePreset.LAST_30_DAYS ->
                (nowEpochMs - 30L * 24L * 60L * 60L * 1000L) to nowEpochMs
            VoiceInteractionDateRangePreset.CUSTOM -> {
                val normalizedStart = customStartEpochMs?.let { rawStart ->
                    Calendar.getInstance().apply {
                        timeInMillis = rawStart
                        set(Calendar.HOUR_OF_DAY, 0)
                        set(Calendar.MINUTE, 0)
                        set(Calendar.SECOND, 0)
                        set(Calendar.MILLISECOND, 0)
                    }.timeInMillis
                }
                val normalizedEnd = customEndEpochMs?.let { rawEnd ->
                    Calendar.getInstance().apply {
                        timeInMillis = rawEnd
                        set(Calendar.HOUR_OF_DAY, 23)
                        set(Calendar.MINUTE, 59)
                        set(Calendar.SECOND, 59)
                        set(Calendar.MILLISECOND, 999)
                    }.timeInMillis
                }
                normalizedStart to normalizedEnd
            }
        }
    }

    /**
     * Filters [entries] by [statusFilter] (`All`, `Success`, `Failure`, `Simulation`),
     * [datePreset] (or custom `[customStartEpochMs, customEndEpochMs]`), and [searchQuery]
     * (matching keyword or formatted timestamp).
     */
    fun filterVoiceInteractionHistory(
        entries: List<VoiceInteractionLogEntry>,
        statusFilter: VoiceInteractionStatusFilter = VoiceInteractionStatusFilter.ALL,
        datePreset: VoiceInteractionDateRangePreset = VoiceInteractionDateRangePreset.ALL_TIME,
        customStartEpochMs: Long? = null,
        customEndEpochMs: Long? = null,
        searchQuery: String = "",
        nowEpochMs: Long = System.currentTimeMillis()
    ): List<VoiceInteractionLogEntry> {
        val (minEpochMs, maxEpochMs) = resolveDateRangeBounds(
            datePreset = datePreset,
            customStartEpochMs = customStartEpochMs,
            customEndEpochMs = customEndEpochMs,
            nowEpochMs = nowEpochMs
        )
        val cleanQuery = searchQuery.trim()

        return entries.filter { entry ->
            val matchesStatus = statusFilter.matches(entry.routingOutcome)
            val matchesStart = minEpochMs == null || entry.timestampEpochMs >= minEpochMs
            val matchesEnd = maxEpochMs == null || entry.timestampEpochMs <= maxEpochMs
            val matchesQuery = if (cleanQuery.isBlank()) {
                true
            } else {
                val formattedTsTokens = formatTimestampSearchTokens(entry.timestampEpochMs)
                entry.detectedWakePhrase.contains(cleanQuery, ignoreCase = true) ||
                    entry.rawTranscript.contains(cleanQuery, ignoreCase = true) ||
                    (entry.followUpQuery?.contains(cleanQuery, ignoreCase = true) == true) ||
                    (entry.targetChatTitle?.contains(cleanQuery, ignoreCase = true) == true) ||
                    entry.routingDetail.contains(cleanQuery, ignoreCase = true) ||
                    entry.routingOutcome.displayLabel.contains(cleanQuery, ignoreCase = true) ||
                    formattedTsTokens.contains(cleanQuery, ignoreCase = true) ||
                    entry.timestampEpochMs.toString().contains(cleanQuery)
            }
            matchesStatus && matchesStart && matchesEnd && matchesQuery
        }
    }

    /**
     * Builds a suggested `.txt` filename for exporting Voice Interaction History logs.
     */
    fun buildSuggestedVoiceLogFileName(nowEpochMs: Long = System.currentTimeMillis()): String {
        val sdf = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
        return "voice_interaction_logs_${sdf.format(Date(nowEpochMs))}.txt"
    }

    /**
     * Generates a complete, structured plain-text (`.txt`) report for saving to a file or sharing.
     */
    fun buildVoiceInteractionLogTextReport(
        entries: List<VoiceInteractionLogEntry>,
        statusFilter: VoiceInteractionStatusFilter = VoiceInteractionStatusFilter.ALL,
        datePreset: VoiceInteractionDateRangePreset = VoiceInteractionDateRangePreset.ALL_TIME,
        customStartEpochMs: Long? = null,
        customEndEpochMs: Long? = null,
        searchQuery: String = "",
        exportedAtEpochMs: Long = System.currentTimeMillis()
    ): String {
        val filtered = filterVoiceInteractionHistory(
            entries = entries,
            statusFilter = statusFilter,
            datePreset = datePreset,
            customStartEpochMs = customStartEpochMs,
            customEndEpochMs = customEndEpochMs,
            searchQuery = searchQuery,
            nowEpochMs = exportedAtEpochMs
        )
        val tsFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
        val dateOnlyFormat = SimpleDateFormat("yyyy-MM-dd", Locale.US)

        val dateRangeLabel = if (datePreset == VoiceInteractionDateRangePreset.CUSTOM) {
            val startStr = customStartEpochMs?.let { dateOnlyFormat.format(Date(it)) } ?: "Any"
            val endStr = customEndEpochMs?.let { dateOnlyFormat.format(Date(it)) } ?: "Any"
            "Custom ($startStr to $endStr)"
        } else {
            datePreset.displayLabel
        }

        val successCount = filtered.count { VoiceInteractionStatusFilter.SUCCESS.matches(it.routingOutcome) }
        val failureCount = filtered.count { VoiceInteractionStatusFilter.FAILURE.matches(it.routingOutcome) }
        val simulationCount = filtered.count { VoiceInteractionStatusFilter.SIMULATION.matches(it.routingOutcome) }
        val avgConfPct = if (filtered.isNotEmpty()) {
            (filtered.map { it.confidenceScore }.average() * 100.0).toInt()
        } else {
            0
        }

        return buildString {
            appendLine("======================================================================")
            appendLine("                 VOICE INTERACTION HISTORY LOG (.TXT)                 ")
            appendLine("======================================================================")
            appendLine("Exported At    : ${tsFormat.format(Date(exportedAtEpochMs))}")
            appendLine("Status Filter  : ${statusFilter.displayLabel}")
            appendLine("Date Range     : $dateRangeLabel")
            appendLine("Search Filter  : ${searchQuery.trim().ifBlank { "(None)" }}")
            appendLine("----------------------------------------------------------------------")
            appendLine(
                "Summary        : Total=${filtered.size} (of ${entries.size}) | Success=$successCount | Failure=$failureCount | Simulation=$simulationCount | AvgConfidence=$avgConfPct%"
            )
            appendLine("======================================================================")
            if (filtered.isEmpty()) {
                appendLine("(No wake-word interaction entries match the selected filter criteria)")
            } else {
                filtered.forEachIndexed { index, entry ->
                    val ts = tsFormat.format(Date(entry.timestampEpochMs))
                    val statusCategory = when {
                        VoiceInteractionStatusFilter.SUCCESS.matches(entry.routingOutcome) -> "SUCCESS"
                        VoiceInteractionStatusFilter.FAILURE.matches(entry.routingOutcome) -> "FAILURE"
                        else -> "SIMULATION"
                    }
                    val confPct = (entry.confidenceScore * 100).toInt()
                    val rmsStr = String.format(Locale.US, "%.1f dB", entry.acousticRmsDb)
                    val chatLabel = if (entry.targetChatId != null) {
                        "${entry.targetChatTitle ?: "Chat"} (ID=${entry.targetChatId})"
                    } else {
                        "None"
                    }
                    appendLine(
                        "#${index + 1} [$ts] [$statusCategory / ${entry.routingOutcome.name}] Wake=\"${entry.detectedWakePhrase}\" | Confidence=$confPct% ($rmsStr) | Target=$chatLabel | BatteryRestricted=${entry.batteryRestrictedAtDetection}"
                    )
                    appendLine("   Transcript : \"${entry.rawTranscript}\"")
                    if (!entry.followUpQuery.isNullOrBlank()) {
                        appendLine("   FollowUp   : \"${entry.followUpQuery}\"")
                    }
                    appendLine("   Detail     : ${entry.routingDetail}")
                    appendLine("----------------------------------------------------------------------")
                }
            }
        }.trimEnd()
    }

    /**
     * Writes [reportText] to a user-selected document [android.net.Uri] via Android's
     * Storage Access Framework (`CreateDocument("text/plain")`).
     */
    fun writeVoiceInteractionLogToUri(
        context: Context,
        uri: android.net.Uri,
        reportText: String
    ): Boolean {
        return try {
            context.contentResolver.openOutputStream(uri)?.use { out ->
                out.write(reportText.toByteArray(Charsets.UTF_8))
                out.flush()
            } != null
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Saves [reportText] to a `.txt` file in the app's cache export directory for sharing or testing.
     */
    fun exportVoiceInteractionLogToFile(
        context: Context,
        reportText: String,
        fileName: String = buildSuggestedVoiceLogFileName()
    ): java.io.File {
        val exportDir = java.io.File(context.cacheDir, "exported_voice_logs").apply { mkdirs() }
        val outFile = java.io.File(exportDir, fileName)
        outFile.writeText(reportText, Charsets.UTF_8)
        return outFile
    }

    /**
     * Creates a standard Android Share [Intent] (`Intent.ACTION_SEND`, `"text/plain"`) for sharing
     * the formatted Voice Interaction History `.txt` log.
     */
    fun createShareVoiceInteractionLogIntent(
        context: Context,
        reportText: String
    ): Intent {
        return Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Voice Interaction History Log (.txt)")
            putExtra(Intent.EXTRA_TEXT, reportText)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    /**
     * Evaluates a spoken transcript against custom programmable tracker wake triggers,
     * spoken tracking/scheduling commands, and active Voice + Tap confirmation prompts.
     */
    suspend fun evaluateSpokenTrackerOrScheduleUtterance(
        context: Context,
        rawTranscript: String
    ): Boolean {
        return com.example.tracker.ProgrammableTrackerManager
            .evaluateSpokenUtteranceForConfirmationOrTracking(context, rawTranscript)
    }

    /**
     * Parses a spoken transcript against [definitions] (including custom wake triggers) to produce
     * an interactive [com.example.tracker.VoiceTrackerConfirmationState] proposal before committing.
     */
    fun matchCustomTrackerOrScheduleWakeCommand(
        rawTranscript: String,
        definitions: List<com.example.tracker.TrackerDefinitionEntity>
    ): com.example.tracker.VoiceTrackerConfirmationState? {
        return com.example.tracker.ProgrammableTrackerManager
            .parseSpokenTrackerOrScheduleProposal(rawTranscript, definitions)
    }

    private fun persistVoiceInteractionHistory(
        context: Context,
        entries: List<VoiceInteractionLogEntry>
    ) {
        try {
            val arr = org.json.JSONArray()
            entries.take(MAX_VOICE_INTERACTION_LOG_ENTRIES).forEach { item ->
                val obj = org.json.JSONObject().apply {
                    put("id", item.id)
                    put("timestampEpochMs", item.timestampEpochMs)
                    put("detectedWakePhrase", item.detectedWakePhrase)
                    put("rawTranscript", item.rawTranscript)
                    put("followUpQuery", item.followUpQuery ?: "")
                    put("confidenceScore", item.confidenceScore.toDouble())
                    put("acousticRmsDb", item.acousticRmsDb.toDouble())
                    put("routingOutcome", item.routingOutcome.name)
                    put("targetChatId", item.targetChatId ?: -1L)
                    put("targetChatTitle", item.targetChatTitle ?: "")
                    put("routingDetail", item.routingDetail)
                    put("batteryRestrictedAtDetection", item.batteryRestrictedAtDetection)
                }
                arr.put(obj)
            }
            context.applicationContext
                .getSharedPreferences(VOICE_INTERACTION_PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_VOICE_INTERACTION_HISTORY_JSON, arr.toString())
                .apply()
        } catch (_: Throwable) {}
    }
}

/**
 * Quick time-window filter chips for the Settings Voice History search bar.
 */
enum class VoiceHistoryQuickTimeFilter(val displayLabel: String) {
    ALL("All"),
    TODAY("Today"),
    LAST_1H("Last 1h"),
    LAST_24H("Last 24h")
}

/**
 * Outcome classification for a wake-word detection and its corresponding chat routing action.
 */
enum class VoiceRoutingOutcome(val displayLabel: String) {
    ROUTED_TO_CHAT("Routed to Chat"),
    FALLBACK_CHAT("Fallback Chat"),
    EMPTY_STATE_BLOCKED("No Chats Found (Blocked)"),
    PERMISSION_BLOCKED("Permission Blocked"),
    IN_MEMORY_SIMULATION("Diagnostic Simulation")
}

/**
 * Status filter criteria for the Voice Interaction History screen (`All`, `Success`, `Failure`, `Simulation`).
 */
enum class VoiceInteractionStatusFilter(val displayLabel: String) {
    ALL("All"),
    SUCCESS("Success"),
    FAILURE("Failure"),
    SIMULATION("Simulation");

    fun matches(outcome: VoiceRoutingOutcome): Boolean {
        return when (this) {
            ALL -> true
            SUCCESS ->
                outcome == VoiceRoutingOutcome.ROUTED_TO_CHAT ||
                    outcome == VoiceRoutingOutcome.FALLBACK_CHAT
            FAILURE ->
                outcome == VoiceRoutingOutcome.EMPTY_STATE_BLOCKED ||
                    outcome == VoiceRoutingOutcome.PERMISSION_BLOCKED
            SIMULATION ->
                outcome == VoiceRoutingOutcome.IN_MEMORY_SIMULATION
        }
    }
}

/**
 * Date Range filter presets (plus custom start/end date range) for the Voice Interaction History screen.
 */
enum class VoiceInteractionDateRangePreset(val displayLabel: String) {
    ALL_TIME("All Time"),
    TODAY("Today"),
    LAST_24_HOURS("Last 24h"),
    LAST_7_DAYS("Last 7 Days"),
    LAST_30_DAYS("Last 30 Days"),
    CUSTOM("Custom Range")
}

/**
 * Structured log entry representing a wake-word detection and its corresponding chat routing
 * decision, confidence telemetry, and target chat metadata for the Voice Interaction History screen.
 */
data class VoiceInteractionLogEntry(
    val id: String = java.util.UUID.randomUUID().toString(),
    val timestampEpochMs: Long = System.currentTimeMillis(),
    val detectedWakePhrase: String,
    val rawTranscript: String,
    val followUpQuery: String? = null,
    val confidenceScore: Float = 0.88f,
    val acousticRmsDb: Float = 45.0f,
    val routingOutcome: VoiceRoutingOutcome = VoiceRoutingOutcome.ROUTED_TO_CHAT,
    val targetChatId: Long? = null,
    val targetChatTitle: String? = null,
    val routingDetail: String = routingOutcome.displayLabel,
    val batteryRestrictedAtDetection: Boolean = false
)


