package com.example.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Enables or disables the global offline Room-backed queueing mechanism (`'Offline Cache'` mode
 * when `true`, `'Online Sync'` mode when `false`) and triggers subtle haptic feedback on mode switch.
 */
fun MainViewModel.setOfflineQuestQueueingEnabled(enabled: Boolean, triggerHaptic: Boolean = true) {
    val previous = offlineQuestQueueingEnabled.value
    com.example.util.AppSettingsManager.setOfflineQuestQueueingEnabled(getApplication(), enabled)
    if (triggerHaptic && previous != enabled) {
        com.example.game.AdventureEngine.playSyncModeSwitchHaptic(
            context = getApplication(),
            isOfflineCacheMode = enabled
        )
    } else if (triggerHaptic) {
        com.example.game.AdventureEngine.playSyncModeSwitchHaptic(
            context = getApplication(),
            isOfflineCacheMode = enabled
        )
    }
    val online = isAdventureNetworkOnline()
    _adventureState.update { current ->
        val nextStatus = when {
            enabled || !online -> com.example.game.AdventureSyncStatus.PENDING_OFFLINE
            current.pendingOfflineSyncCount > 0 -> com.example.game.AdventureSyncStatus.SYNCING
            else -> com.example.game.AdventureSyncStatus.SYNCED
        }
        current.copy(
            isOnline = online,
            offlineQueueingModeEnabled = enabled,
            syncStatus = nextStatus,
            statusBannerMessage = if (enabled) {
                "Switched to Offline Cache mode — quest progress cached in Room for later sync"
            } else {
                "Switched to Online Sync mode — syncing quest progress immediately"
            }
        )
    }
    if (!enabled && online) {
        syncPendingOfflineAdventureQuests()
    } else {
        persistCurrentAdventureStateAsync()
    }
}

fun MainViewModel.toggleOfflineQuestQueueingMode() {
    setOfflineQuestQueueingEnabled(!offlineQuestQueueingEnabled.value, triggerHaptic = true)
}

/**
 * Generates a deterministic procedural [com.example.game.InventoryItem] using a seeded RNG
 * across fantasy and sci-fi item pools with weighted rarity colors.
 */
fun MainViewModel.generateProceduralLoot(seed: Long = System.currentTimeMillis()): com.example.game.InventoryItem {
    return com.example.game.AdventureEngine.generateProceduralLoot(seed)
}

/**
 * Generates procedural loot from [seed] and adds it directly to the active campaign inventory.
 */
fun MainViewModel.rollAndAddProceduralLoot(seed: Long = System.currentTimeMillis()): com.example.game.InventoryItem {
    val loot = generateProceduralLoot(seed)
    _adventureState.update { current ->
        val updatedList = current.inventory.toMutableList()
        val existingIdx = updatedList.indexOfFirst {
            it.id.equals(loot.id, ignoreCase = true) || it.name.equals(loot.name, ignoreCase = true)
        }
        if (existingIdx >= 0) {
            val existing = updatedList[existingIdx]
            updatedList[existingIdx] = existing.copy(quantity = existing.quantity + loot.quantity)
        } else {
            updatedList.add(0, loot)
        }
        current.copy(
            inventory = updatedList,
            statusBannerMessage = "Rolled ${loot.rarityLabel} Loot: ${loot.name} (x${loot.quantity})"
        )
    }
    persistCurrentAdventureStateAsync()
    return loot
}

/**
 * Reads plain text, Markdown (`.md`), JSON, or extracts readable text from attached PDF documents
 * to dynamically inject custom lore into the Gemini Adventure Engine system prompt context.
 */
fun MainViewModel.attachDocumentToAdventure(uri: Uri, mimeType: String? = null) {
    viewModelScope.launch(Dispatchers.IO) {
        try {
            val app = getApplication<Application>()
            val extractedLore = com.example.game.AdventureEngine.extractLoreFromDocument(
                context = app,
                uri = uri,
                mimeType = mimeType
            )
            val fileName = resolveDisplayFileName(app, uri) ?: "lore_document.txt"
            if (extractedLore.isNotBlank()) {
                _adventureState.update { current ->
                    val mergedLore = if (current.settings.loreContext.isBlank()) {
                        "--- [$fileName] ---\n$extractedLore"
                    } else {
                        "${current.settings.loreContext.trim()}\n\n--- [$fileName] ---\n$extractedLore"
                    }.take(16_000)
                    val updatedFiles = (current.attachedLoreFileNames + fileName).distinct()
                    current.copy(
                        isAdventureModeEnabled = true,
                        settings = current.settings.copy(loreContext = mergedLore),
                        attachedLoreFileNames = updatedFiles,
                        statusBannerMessage = "Injected lore from $fileName (${extractedLore.length} chars)"
                    )
                }
                persistCurrentAdventureStateSuspend()
            } else {
                _adventureState.update { current ->
                    current.copy(statusBannerMessage = "Could not extract readable text from $fileName")
                }
            }
        } catch (e: Exception) {
            _adventureState.update { current ->
                current.copy(statusBannerMessage = "Lore import error: ${e.message ?: "unknown"}")
            }
        }
    }
}

internal fun MainViewModel.resolveDisplayFileName(context: android.content.Context, uri: Uri): String? {
    return try {
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val nameIndex = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
            if (nameIndex >= 0 && cursor.moveToFirst()) {
                cursor.getString(nameIndex)
            } else null
        } ?: uri.lastPathSegment
    } catch (_: Exception) {
        uri.lastPathSegment
    }
}

fun MainViewModel.loadAdventureStateForChat(chatId: Long) {
    if (chatId <= 0L) return
    val currentDrawerOpen = if (_adventureState.value.chatId == chatId) _adventureState.value.isDrawerOpen else false
    val currentTab = _adventureState.value.activeDrawerTab
    val currentSearchQuery = _adventureState.value.questSearchQuery
    viewModelScope.launch(Dispatchers.IO) {
        val savedEntity = runCatching { adventureGameDao.getStateForChatSync(chatId) }.getOrNull()
        val presetEntity = if (savedEntity == null) {
            runCatching {
                adventureGameDao.getStateForChatSync(com.example.game.AdventureGameState.GLOBAL_PRESET_CHAT_ID)
            }.getOrNull()
        } else null
        val cachedHistory = runCatching {
            adventureGameDao.getQuestHistoryForChatSync(chatId)
        }.getOrDefault(emptyList())
        val isCurrentlyOnline = isAdventureNetworkOnline()
        val queueModeEnabled = offlineQuestQueueingEnabled.value

        val resolvedState = when {
            savedEntity != null -> savedEntity.toDomainState(
                isDrawerOpen = currentDrawerOpen,
                activeDrawerTab = currentTab,
                unsavedPlaySeconds = 0L,
                isOnline = isCurrentlyOnline,
                offlineQueueingModeEnabled = queueModeEnabled,
                questHistory = cachedHistory
            ).copy(questSearchQuery = currentSearchQuery)
            presetEntity != null -> presetEntity.copy(chatId = chatId).toDomainState(
                isDrawerOpen = currentDrawerOpen,
                activeDrawerTab = currentTab,
                unsavedPlaySeconds = 0L,
                isOnline = isCurrentlyOnline,
                offlineQueueingModeEnabled = queueModeEnabled,
                questHistory = cachedHistory
            ).copy(questSearchQuery = currentSearchQuery)
            else -> com.example.game.AdventureGameState(
                chatId = chatId,
                isDrawerOpen = currentDrawerOpen,
                activeDrawerTab = currentTab,
                questSearchQuery = currentSearchQuery,
                isOnline = isCurrentlyOnline,
                offlineQueueingModeEnabled = queueModeEnabled,
                syncStatus = if (isCurrentlyOnline && !queueModeEnabled) {
                    com.example.game.AdventureSyncStatus.SYNCED
                } else {
                    com.example.game.AdventureSyncStatus.PENDING_OFFLINE
                },
                questHistory = cachedHistory
            )
        }
        _adventureState.value = resolvedState
        ensureDailyChallengeQuest()
        startAdventureSaveSentinelTicker()
        observeAdventureNetworkSyncIfNeeded()
        runCatching {
            syncAdventurePlayerPresenceSuspend(_adventureState.value)
            com.example.game.PlayerPresenceCoordinator.startHeartbeatAndLobbySync(
                context = getApplication()
            ) {
                val snap = _adventureState.value
                val activeId = snap.chatId.takeIf { it > 0L } ?: _currentChatId.value ?: 1L
                val title = allChats.value.firstOrNull { it.id == activeId }?.title
                    ?: currentChat.value?.title
                    ?: "General Gemini"
                snap to title
            }
        }
    }
}

internal fun MainViewModel.setAdventureNetworkOnlineForTest(isOnline: Boolean?) {
    networkOnlineOverrideForTest = isOnline
    if (isOnline != null) {
        onAdventureConnectivityChanged(isOnline)
    }
}

internal fun MainViewModel.isAdventureNetworkOnline(): Boolean {
    return networkOnlineOverrideForTest ?: networkState.value.isConnected
}

internal fun MainViewModel.observeAdventureNetworkSyncIfNeeded() {
    if (adventureNetworkSyncJob?.isActive == true) return
    adventureNetworkSyncJob = viewModelScope.launch {
        networkState.collect { connState ->
            if (networkOnlineOverrideForTest == null) {
                onAdventureConnectivityChanged(connState.isConnected)
            }
        }
    }
}

fun MainViewModel.onAdventureConnectivityChanged(isOnline: Boolean) {
    val previousOnline = _adventureState.value.isOnline
    val queueModeEnabled = offlineQuestQueueingEnabled.value
    _adventureState.update { current ->
        val nextStatus = when {
            !isOnline || queueModeEnabled -> com.example.game.AdventureSyncStatus.PENDING_OFFLINE
            current.pendingOfflineSyncCount > 0 -> com.example.game.AdventureSyncStatus.SYNCING
            else -> com.example.game.AdventureSyncStatus.SYNCED
        }
        current.copy(
            isOnline = isOnline,
            offlineQueueingModeEnabled = queueModeEnabled,
            syncStatus = nextStatus
        )
    }
    if (isOnline && !queueModeEnabled && (!previousOnline || _adventureState.value.pendingOfflineSyncCount > 0)) {
        syncPendingOfflineAdventureQuests()
    }
}

/**
 * Flushes any queued offline quest changes (`syncStatus = 'PENDING_OFFLINE'`) from the local
 * Room cache (`adventure_game_states` and `adventure_quest_history`) and marks them `'SYNCED'`
 * when device connectivity returns.
 */
fun MainViewModel.syncPendingOfflineAdventureQuests() {
    viewModelScope.launch(Dispatchers.IO) {
        runCatching {
            val pendingStates = adventureGameDao.getPendingOfflineStatesSync()
            val pendingHistory = adventureGameDao.getPendingOfflineQuestHistorySync()
            val affectedChatIds = (
                pendingStates.map { it.chatId } +
                    pendingHistory.map { it.chatId } +
                    listOfNotNull(_adventureState.value.chatId.takeIf { it > 0L })
                ).distinct()

            for (cid in affectedChatIds) {
                if (cid > 0L) {
                    adventureGameDao.markQuestHistorySyncedForChat(cid)
                    adventureGameDao.markStateSynced(cid)
                    syncChatToCloudIfSignedIn(cid)
                }
            }
            adventureGameDao.markAllQuestHistorySynced()

            val activeChatId = _adventureState.value.chatId.takeIf { it > 0L } ?: _currentChatId.value ?: 1L
            val refreshedHistory = adventureGameDao.getQuestHistoryForChatSync(activeChatId)
            val syncedCount = pendingHistory.size.coerceAtLeast(_adventureState.value.pendingOfflineSyncCount)
            _adventureState.update { current ->
                current.copy(
                    isOnline = isAdventureNetworkOnline(),
                    syncStatus = if (isAdventureNetworkOnline()) {
                        com.example.game.AdventureSyncStatus.SYNCED
                    } else {
                        com.example.game.AdventureSyncStatus.PENDING_OFFLINE
                    },
                    pendingOfflineSyncCount = 0,
                    questHistory = refreshedHistory,
                    statusBannerMessage = if (syncedCount > 0) {
                        "Synced $syncedCount queued offline quest update${if (syncedCount == 1) "" else "s"}"
                    } else {
                        current.statusBannerMessage
                    }
                )
            }
            persistCurrentAdventureStateSuspend()
        }
    }
}

internal fun MainViewModel.recordQuestHistoryMutationAsync(
    quest: com.example.game.AdventureQuest,
    actionType: String
) {
    val online = isAdventureNetworkOnline()
    val queueModeEnabled = offlineQuestQueueingEnabled.value
    val shouldQueueInRoom = !online || queueModeEnabled
    val targetChatId = _adventureState.value.chatId.takeIf { it > 0L } ?: _currentChatId.value ?: 1L
    val syncTag = if (!shouldQueueInRoom) {
        com.example.game.AdventureSyncStatus.SYNCED.name
    } else {
        com.example.game.AdventureSyncStatus.PENDING_OFFLINE.name
    }
    val entry = com.example.game.AdventureQuestHistoryEntity(
        chatId = targetChatId,
        questId = quest.id,
        title = quest.title,
        description = quest.description,
        priority = quest.priority.name,
        isCompleted = quest.isCompleted,
        currentStep = quest.safeCurrentStep,
        totalSteps = quest.safeTotalSteps,
        xpReward = quest.xpReward,
        isDailyChallenge = quest.isDailyChallenge,
        actionType = actionType,
        syncStatus = syncTag,
        updatedAt = System.currentTimeMillis()
    )
    _adventureState.update { current ->
        val nextPending = if (!shouldQueueInRoom) current.pendingOfflineSyncCount else current.pendingOfflineSyncCount + 1
        current.copy(
            chatId = targetChatId,
            isOnline = online,
            offlineQueueingModeEnabled = queueModeEnabled,
            syncStatus = if (!shouldQueueInRoom && nextPending == 0) {
                com.example.game.AdventureSyncStatus.SYNCED
            } else {
                com.example.game.AdventureSyncStatus.PENDING_OFFLINE
            },
            pendingOfflineSyncCount = nextPending,
            questHistory = (listOf(entry) + current.questHistory).take(100)
        )
    }
    viewModelScope.launch(Dispatchers.IO) {
        runCatching {
            adventureGameDao.insertQuestHistory(entry)
            persistCurrentAdventureStateSuspend()
            if (!shouldQueueInRoom && targetChatId > 0L) {
                syncChatToCloudIfSignedIn(targetChatId)
            }
        }
    }
}

internal fun MainViewModel.startAdventureSaveSentinelTicker() {
    if (adventureSaveSentinelJob?.isActive == true) return
    adventureSaveSentinelJob = viewModelScope.launch {
        while (isActive) {
            kotlinx.coroutines.delay(1_000L)
            val current = _adventureState.value
            if (current.chatId > 0L && (current.isAdventureModeEnabled || current.isDrawerOpen)) {
                incrementAdventurePlaySeconds(1L)
            }
        }
    }
}

internal fun MainViewModel.advanceAdventurePlayTimerSecondsForTest(seconds: Long) {
    incrementAdventurePlaySeconds(seconds)
}

internal fun MainViewModel.incrementAdventurePlaySeconds(deltaSeconds: Long) {
    if (deltaSeconds <= 0L) return
    var shouldNotify = false
    var snapshotForNotification: com.example.game.AdventureGameState? = null
    _adventureState.update { current ->
        val nextSeconds = current.unsavedPlaySeconds + deltaSeconds
        val crossedThreshold =
            nextSeconds >= com.example.game.AdventureGameState.SAVE_SENTINEL_THRESHOLD_SECONDS &&
                !current.isSaveSentinelAlertVisible
        val updated = current.copy(
            unsavedPlaySeconds = nextSeconds,
            isSaveSentinelAlertVisible = current.isSaveSentinelAlertVisible ||
                nextSeconds >= com.example.game.AdventureGameState.SAVE_SENTINEL_THRESHOLD_SECONDS
        )
        if (crossedThreshold) {
            shouldNotify = true
            snapshotForNotification = updated
        }
        updated
    }
    if (shouldNotify && snapshotForNotification != null) {
        com.example.game.AdventureEngine.postSaveSentinelNotification(
            context = getApplication(),
            state = snapshotForNotification!!
        )
    }
}

fun MainViewModel.openAdventureDrawer(tab: com.example.game.AdventureDrawerTab = _adventureState.value.activeDrawerTab) {
    val online = isAdventureNetworkOnline()
    val queueModeEnabled = offlineQuestQueueingEnabled.value
    _adventureState.update { current ->
        val effectiveChatId = current.chatId.takeIf { it > 0L } ?: _currentChatId.value ?: 1L
        current.copy(
            chatId = effectiveChatId,
            isDrawerOpen = true,
            activeDrawerTab = tab,
            isOnline = online,
            offlineQueueingModeEnabled = queueModeEnabled,
            syncStatus = if (online && !queueModeEnabled && current.pendingOfflineSyncCount == 0) {
                com.example.game.AdventureSyncStatus.SYNCED
            } else {
                com.example.game.AdventureSyncStatus.PENDING_OFFLINE
            }
        )
    }
    ensureDailyChallengeQuest()
    startAdventureSaveSentinelTicker()
    observeAdventureNetworkSyncIfNeeded()
}

fun MainViewModel.closeAdventureDrawer() {
    _adventureState.update { current ->
        current.copy(isDrawerOpen = false)
    }
}

fun MainViewModel.selectAdventureDrawerTab(tab: com.example.game.AdventureDrawerTab) {
    _adventureState.update { current ->
        current.copy(activeDrawerTab = tab)
    }
}

fun MainViewModel.setAdventureModeEnabled(enabled: Boolean) {
    _adventureState.update { current ->
        current.copy(
            isAdventureModeEnabled = enabled,
            statusBannerMessage = if (enabled) {
                "Adventure Mode ON — Game Master context active"
            } else {
                "Adventure Mode paused"
            }
        )
    }
    persistCurrentAdventureStateAsync()
    if (enabled) {
        ensureDailyChallengeQuest()
        startAdventureSaveSentinelTicker()
        observeAdventureNetworkSyncIfNeeded()
    }
}

fun MainViewModel.setAdventureDifficulty(difficulty: com.example.game.DifficultyLevel) {
    _adventureState.update { current ->
        current.copy(
            settings = current.settings.copy(difficulty = difficulty),
            statusBannerMessage = "Difficulty set to ${difficulty.displayName}"
        )
    }
    persistCurrentAdventureStateAsync()
}

fun MainViewModel.setAdventureQuestFilter(filter: com.example.game.QuestFilterMode) {
    _adventureState.update { current ->
        current.copy(
            settings = current.settings.copy(questFilter = filter)
        )
    }
    persistCurrentAdventureStateAsync()
}

fun MainViewModel.setAdventureQuestSearchQuery(query: String) {
    _adventureState.update { current ->
        current.copy(questSearchQuery = query)
    }
}

fun MainViewModel.setAdventureQuestSortOrder(sortOrder: com.example.game.QuestSortOrder) {
    _adventureState.update { current ->
        current.copy(
            settings = current.settings.copy(questSortOrder = sortOrder),
            statusBannerMessage = "Sorted quests by ${sortOrder.displayName}"
        )
    }
    persistCurrentAdventureStateAsync()
}

fun MainViewModel.setAdventureAutoSaveOnQuest(enabled: Boolean) {
    _adventureState.update { current ->
        current.copy(
            settings = current.settings.copy(autoSaveOnQuest = enabled)
        )
    }
    persistCurrentAdventureStateAsync()
}

fun MainViewModel.setAdventureNotificationsEnabled(enabled: Boolean) {
    _adventureState.update { current ->
        current.copy(
            settings = current.settings.copy(notificationsEnabled = enabled)
        )
    }
    persistCurrentAdventureStateAsync()
}

fun MainViewModel.updateAdventureLoreContext(loreContext: String) {
    _adventureState.update { current ->
        current.copy(
            settings = current.settings.copy(loreContext = loreContext)
        )
    }
    persistCurrentAdventureStateAsync()
}

fun MainViewModel.updateAdventureCharacterProfile(name: String, characterClass: String) {
    _adventureState.update { current ->
        current.copy(
            characterName = name.ifBlank { "Aether Vanguard" },
            characterClass = characterClass.ifBlank { "Chrono-Wayfarer" }
        )
    }
    persistCurrentAdventureStateAsync()
}

fun MainViewModel.updateAdventureCharacterPortrait(uri: Uri) {
    _adventureState.update { current ->
        current.copy(
            characterPortraitUri = uri.toString(),
            statusBannerMessage = "Updated character portrait"
        )
    }
    persistCurrentAdventureStateAsync()
}

/**
 * Generates or ensures today's unique "Quest of the Day" daily challenge exists in the quest list,
 * tailored to the user's recent chat titles, categories, message snippets, and voice command history.
 */
fun MainViewModel.ensureDailyChallengeQuest(
    dateKeyOverride: String? = null,
    interactionHistoryOverride: List<String>? = null
): com.example.game.AdventureQuest {
    val todayKey = dateKeyOverride ?: java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
        .format(java.util.Date())
    val existingToday = _adventureState.value.quests.firstOrNull {
        it.isDailyChallenge && it.dailyDateKey == todayKey
    }
    if (existingToday != null && interactionHistoryOverride == null) {
        return existingToday
    }

    val interactionHistory = interactionHistoryOverride ?: buildList {
        currentChat.value?.title?.takeIf { it.isNotBlank() }?.let { add(it) }
        allChats.value.take(4).forEach { chat ->
            if (chat.title.isNotBlank()) add(chat.title)
        }
        chatCategoryMap.value.values.take(3).forEach { cat ->
            if (cat.isNotBlank()) add(cat)
        }
        rawCurrentMessages.value.takeLast(3).forEach { msg ->
            val snippet = msg.content.trim().take(36)
            if (snippet.isNotBlank()) add(snippet)
        }
        webLinkHistoryManager.voiceCommandEntries.value.take(3).forEach { vc ->
            if (vc.recognizedTranscript.isNotBlank()) add(vc.recognizedTranscript)
        }
    }

    val dailyQuest = com.example.game.AdventureEngine.generateDailyChallengeQuest(
        dateKey = todayKey,
        interactionHistory = interactionHistory
    )
    _adventureState.update { current ->
        val filteredOutOldDaily = current.quests.filterNot { it.isDailyChallenge && it.dailyDateKey == todayKey }
        current.copy(
            quests = listOf(dailyQuest) + filteredOutOldDaily,
            statusBannerMessage = "Daily Challenge Ready: ${dailyQuest.title}"
        )
    }
    com.example.game.AdventureEngine.playQuestAddedFeedback(getApplication())
    recordQuestHistoryMutationAsync(dailyQuest, "DAILY_GENERATED")
    return dailyQuest
}

/**
 * Advances a multi-step quest by [stepDelta] (default `+1`). When `currentStep` reaches `totalSteps`,
 * automatically marks the quest `Completed`, awards XP (plus guaranteed Rare+ loot if it is the
 * Daily Challenge), and triggers the celebratory chime + haptic feedback.
 */
fun MainViewModel.incrementAdventureQuestStep(questId: String, stepDelta: Int = 1) {
    if (stepDelta <= 0) return
    var newlyCompleted = false
    var completedDailyChallenge = false
    var mutatedQuest: com.example.game.AdventureQuest? = null
    _adventureState.update { current ->
        var xpDelta = 0
        var stepBanner: String? = current.statusBannerMessage
        val updatedQuests = current.quests.map { q ->
            if (q.id == questId && !q.isCompleted) {
                val nextStep = (q.safeCurrentStep + stepDelta).coerceAtMost(q.safeTotalSteps)
                val completedNow = nextStep >= q.safeTotalSteps
                if (completedNow) {
                    newlyCompleted = true
                    if (q.isDailyChallenge) completedDailyChallenge = true
                    xpDelta += q.xpReward
                    stepBanner = "Quest Completed: ${q.title} (+${q.xpReward} XP)!"
                } else {
                    stepBanner = "Progress Updated: ${q.title} (Step $nextStep/${q.safeTotalSteps} • ${((nextStep.toFloat() / q.safeTotalSteps) * 100).toInt()}%)"
                }
                q.copy(
                    currentStep = nextStep,
                    isCompleted = completedNow
                ).also { mutatedQuest = it }
            } else {
                q
            }
        }
        val updatedInventory = if (completedDailyChallenge) {
            val bonusLoot = com.example.game.AdventureEngine.generateGuaranteedRarePlusLoot(System.currentTimeMillis())
            stepBanner = "Daily Challenge Complete! +$xpDelta XP & ${bonusLoot.rarityLabel} ${bonusLoot.name}!"
            listOf(bonusLoot) + current.inventory
        } else {
            current.inventory
        }
        current.copy(
            quests = updatedQuests,
            inventory = updatedInventory,
            totalXp = (current.totalXp + xpDelta).coerceAtLeast(0),
            statusBannerMessage = stepBanner
        )
    }
    mutatedQuest?.let { q ->
        recordQuestHistoryMutationAsync(
            quest = q,
            actionType = if (newlyCompleted) "COMPLETED" else "STEP_UPDATED"
        )
    }
    if (newlyCompleted) {
        com.example.game.AdventureEngine.playQuestCompletedFeedback(getApplication())
        if (_adventureState.value.settings.autoSaveOnQuest) {
            saveAdventureGameManually(isAutoSave = true)
        } else if (mutatedQuest == null) {
            persistCurrentAdventureStateAsync()
        }
    } else if (mutatedQuest == null) {
        persistCurrentAdventureStateAsync()
    }
}

fun MainViewModel.toggleAdventureQuestCompleted(questId: String) {
    var newlyCompleted = false
    var completedDailyChallenge = false
    var mutatedQuest: com.example.game.AdventureQuest? = null
    _adventureState.update { current ->
        var xpDelta = 0
        val updatedQuests = current.quests.map { q ->
            if (q.id == questId) {
                val nextCompleted = !q.isCompleted
                if (nextCompleted) {
                    newlyCompleted = true
                    if (q.isDailyChallenge) completedDailyChallenge = true
                    xpDelta += q.xpReward
                } else {
                    xpDelta -= q.xpReward
                }
                q.copy(
                    isCompleted = nextCompleted,
                    currentStep = if (nextCompleted) q.safeTotalSteps else 0
                ).also { mutatedQuest = it }
            } else {
                q
            }
        }
        var bannerMsg = if (newlyCompleted) {
            "Quest Completed! Auto-saved campaign progress."
        } else {
            "Quest marked active."
        }
        val updatedInventory = if (completedDailyChallenge) {
            val bonusLoot = com.example.game.AdventureEngine.generateGuaranteedRarePlusLoot(System.currentTimeMillis())
            bannerMsg = "Daily Challenge Complete! Earned Bonus XP + ${bonusLoot.rarityLabel} ${bonusLoot.name}!"
            listOf(bonusLoot) + current.inventory
        } else {
            current.inventory
        }
        current.copy(
            quests = updatedQuests,
            inventory = updatedInventory,
            totalXp = (current.totalXp + xpDelta).coerceAtLeast(0),
            statusBannerMessage = bannerMsg
        )
    }
    mutatedQuest?.let { q ->
        recordQuestHistoryMutationAsync(
            quest = q,
            actionType = if (newlyCompleted) "COMPLETED" else "REACTIVATED"
        )
    }
    if (newlyCompleted) {
        com.example.game.AdventureEngine.playQuestCompletedFeedback(getApplication())
    }
    if (newlyCompleted && _adventureState.value.settings.autoSaveOnQuest) {
        saveAdventureGameManually(isAutoSave = true)
    } else if (mutatedQuest == null) {
        persistCurrentAdventureStateAsync()
    }
}

fun MainViewModel.addCustomAdventureQuest(
    title: String,
    description: String,
    xpReward: Int = 200,
    totalSteps: Int = 1,
    priority: com.example.game.QuestPriority = com.example.game.QuestPriority.MEDIUM
) {
    if (title.isBlank()) return
    val now = System.currentTimeMillis()
    val newQuest = com.example.game.AdventureQuest(
        id = "quest_$now",
        title = title.trim(),
        description = description.trim().ifBlank { "Fulfill this campaign objective." },
        isCompleted = false,
        xpReward = xpReward.coerceAtLeast(25),
        currentStep = 0,
        totalSteps = totalSteps.coerceAtLeast(1),
        priority = priority,
        createdAt = now
    )
    _adventureState.update { current ->
        current.copy(
            quests = listOf(newQuest) + current.quests,
            statusBannerMessage = "Added Quest: ${newQuest.title}"
        )
    }
    com.example.game.AdventureEngine.playQuestAddedFeedback(getApplication())
    recordQuestHistoryMutationAsync(newQuest, "ADDED")
}

fun MainViewModel.shareAdventureQuestProgressImage(
    context: android.content.Context = getApplication()
): java.io.File? {
    val exportedFile = com.example.game.AdventureEngine.shareQuestProgressSummaryImage(
        context = context,
        state = _adventureState.value
    )
    _adventureState.update { current ->
        current.copy(
            statusBannerMessage = if (exportedFile != null) {
                "Exported Active Quest Summary Image (${exportedFile.name})"
            } else {
                "Unable to export quest summary image"
            }
        )
    }
    return exportedFile
}

fun MainViewModel.useOrInspectAdventureItem(item: com.example.game.InventoryItem) {
    val isConsumable = item.category.equals("Consumable", ignoreCase = true)
    _adventureState.update { current ->
        val updatedInventory = if (isConsumable) {
            current.inventory.mapNotNull { existing ->
                if (existing.id == item.id) {
                    if (existing.quantity > 1) existing.copy(quantity = existing.quantity - 1) else null
                } else existing
            }
        } else {
            current.inventory
        }
        current.copy(
            isAdventureModeEnabled = true,
            isDrawerOpen = false,
            inventory = updatedInventory,
            statusBannerMessage = if (isConsumable) {
                "Used ${item.name}"
            } else {
                "Inspecting ${item.name} in chat..."
            }
        )
    }
    persistCurrentAdventureStateAsync()
    val actionPrompt = if (isConsumable) {
        "[Adventure Action] I use my ${item.name} (${item.description}). How does this affect my current situation?"
    } else {
        "[Adventure Action] I inspect and equip my ${item.name} (${item.description}). What hidden details or tactical options does it reveal?"
    }
    sendMessage(text = actionPrompt, triggeredByWakeWord = false)
}

fun MainViewModel.applyInlineAdventureEvents(events: List<com.example.game.AdventureInlineEvent>) {
    if (events.isEmpty()) return
    var questCompleted = false
    val hadQuestAdded = events.any { it is com.example.game.AdventureInlineEvent.QuestAdded }
    _adventureState.update { current ->
        val (updated, completedAny) = com.example.game.AdventureEngine.applyInlineEventsToState(current, events)
        questCompleted = completedAny
        updated
    }
    events.forEach { ev ->
        when (ev) {
            is com.example.game.AdventureInlineEvent.QuestAdded -> {
                recordQuestHistoryMutationAsync(ev.quest, "ADDED")
            }
            is com.example.game.AdventureInlineEvent.QuestStepUpdated -> {
                val matched = _adventureState.value.quests.firstOrNull {
                    it.id.equals(ev.questIdOrTitle, ignoreCase = true) ||
                        it.title.contains(ev.questIdOrTitle, ignoreCase = true)
                }
                if (matched != null) {
                    recordQuestHistoryMutationAsync(
                        quest = matched,
                        actionType = if (matched.isCompleted) "COMPLETED" else "STEP_UPDATED"
                    )
                }
            }
            is com.example.game.AdventureInlineEvent.QuestCompleted -> {
                val matched = _adventureState.value.quests.firstOrNull {
                    it.id.equals(ev.questIdOrTitle, ignoreCase = true) ||
                        it.title.contains(ev.questIdOrTitle, ignoreCase = true)
                }
                if (matched != null) {
                    recordQuestHistoryMutationAsync(matched, "COMPLETED")
                }
            }
            is com.example.game.AdventureInlineEvent.CameraSplineTransition -> {
                runCatching {
                    val appCtx = getApplication<Application>()
                    com.example.game.world3d.AdventureMultiplayerCache.getInstance(appCtx)
                        .applySplineKeyframes(ev.keyframes)
                    com.example.game.world3d.AdventureVideoStreamBridge.getInstance(appCtx)
                        .onInlineEventsResolved(
                            chatId = _adventureState.value.chatId.coerceAtLeast(1L),
                            events = listOf(ev),
                            biomeSummary = ev.environmentPrompt
                        )
                }
            }
            is com.example.game.AdventureInlineEvent.WorldDeltaApplied -> {
                runCatching {
                    val appCtx = getApplication<Application>()
                    com.example.game.world3d.AdventureVideoStreamBridge.getInstance(appCtx)
                        .onInlineEventsResolved(
                            chatId = _adventureState.value.chatId.coerceAtLeast(1L),
                            events = listOf(ev),
                            biomeSummary = ev.summary
                        )
                }
            }
            else -> {}
        }
    }
    if (questCompleted) {
        com.example.game.AdventureEngine.playQuestCompletedFeedback(getApplication())
    } else if (hadQuestAdded) {
        com.example.game.AdventureEngine.playQuestAddedFeedback(getApplication())
    }
    if (questCompleted && _adventureState.value.settings.autoSaveOnQuest) {
        saveAdventureGameManually(isAutoSave = true)
    } else {
        persistCurrentAdventureStateAsync()
    }
}

fun MainViewModel.saveAdventureGameManually(isAutoSave: Boolean = false) {
    val now = System.currentTimeMillis()
    val online = isAdventureNetworkOnline()
    val queueModeEnabled = offlineQuestQueueingEnabled.value
    val shouldQueueInRoom = !online || queueModeEnabled
    val targetChatId = (_adventureState.value.chatId.takeIf { it > 0L } ?: _currentChatId.value ?: 1L)
    _adventureState.update { current ->
        val nextPending = if (!shouldQueueInRoom) 0 else current.pendingOfflineSyncCount.coerceAtLeast(1)
        current.copy(
            chatId = targetChatId,
            unsavedPlaySeconds = 0L,
            lastSavedAt = now,
            isSaveSentinelAlertVisible = false,
            isOnline = online,
            offlineQueueingModeEnabled = queueModeEnabled,
            syncStatus = if (!shouldQueueInRoom) {
                com.example.game.AdventureSyncStatus.SYNCED
            } else {
                com.example.game.AdventureSyncStatus.PENDING_OFFLINE
            },
            pendingOfflineSyncCount = nextPending,
            statusBannerMessage = if (isAutoSave) {
                if (!shouldQueueInRoom) "Auto-saved campaign on quest completion" else "Cached quest completion offline (queued for sync)"
            } else {
                if (!shouldQueueInRoom) "Campaign saved locally & synced" else "Campaign cached offline & queued for sync"
            }
        )
    }
    viewModelScope.launch(Dispatchers.IO) {
        persistCurrentAdventureStateSuspend()
        if (!shouldQueueInRoom && targetChatId > 0L) {
            adventureGameDao.markQuestHistorySyncedForChat(targetChatId)
            adventureGameDao.markStateSynced(targetChatId)
            syncChatToCloudIfSignedIn(targetChatId)
        }
    }
}

fun MainViewModel.saveAdventureGlobalPreset() {
    val now = System.currentTimeMillis()
    _adventureState.update { current ->
        current.copy(
            lastSavedAt = now,
            statusBannerMessage = "Saved current campaign as Global Preset"
        )
    }
    viewModelScope.launch(Dispatchers.IO) {
        runCatching {
            val presetEntity = _adventureState.value.toEntity(
                targetChatId = com.example.game.AdventureGameState.GLOBAL_PRESET_CHAT_ID
            )
            adventureGameDao.upsertState(presetEntity)
        }
    }
}

fun MainViewModel.loadAdventureGlobalPreset() {
    val activeChatId = _adventureState.value.chatId.takeIf { it > 0L } ?: _currentChatId.value ?: 1L
    viewModelScope.launch(Dispatchers.IO) {
        val preset = runCatching {
            adventureGameDao.getStateForChatSync(com.example.game.AdventureGameState.GLOBAL_PRESET_CHAT_ID)
        }.getOrNull()
        if (preset != null) {
            val cachedHistory = runCatching {
                adventureGameDao.getQuestHistoryForChatSync(activeChatId)
            }.getOrDefault(emptyList())
            val restored = preset.copy(chatId = activeChatId).toDomainState(
                isDrawerOpen = _adventureState.value.isDrawerOpen,
                activeDrawerTab = _adventureState.value.activeDrawerTab,
                unsavedPlaySeconds = 0L,
                isOnline = isAdventureNetworkOnline(),
                questHistory = cachedHistory
            ).copy(statusBannerMessage = "Loaded Global Campaign Preset")
            _adventureState.value = restored
            persistCurrentAdventureStateSuspend()
        } else {
            _adventureState.update { current ->
                current.copy(statusBannerMessage = "No Global Preset saved yet — tap Save Preset first")
            }
        }
    }
}

fun MainViewModel.dismissAdventureSaveSentinelAlert() {
    _adventureState.update { current ->
        current.copy(isSaveSentinelAlertVisible = false)
    }
}

fun MainViewModel.dismissAdventureStatusBanner() {
    _adventureState.update { current ->
        current.copy(statusBannerMessage = null)
    }
}

internal fun MainViewModel.persistCurrentAdventureStateAsync() {
    viewModelScope.launch(Dispatchers.IO) {
        persistCurrentAdventureStateSuspend()
    }
}

internal suspend fun MainViewModel.persistCurrentAdventureStateSuspend() {
    runCatching {
        val snapshot = _adventureState.value
        val targetChatId = snapshot.chatId.takeIf { it > 0L } ?: _currentChatId.value ?: 1L
        adventureGameDao.upsertState(snapshot.toEntity(targetChatId = targetChatId))
        syncAdventurePlayerPresenceSuspend(snapshot)
    }
}

/**
 * Synchronizes the local player's RPG progression (`level`, `completedQuestCount`), active chat
 * context (`currentActiveChatTitle`), and `isStealthMode` with Room (`player_presence_cache`)
 * and Firestore (`presence/{uid}`).
 */
suspend fun MainViewModel.syncAdventurePlayerPresenceSuspend(
    state: com.example.game.AdventureGameState = _adventureState.value,
    overrideStealthMode: Boolean? = null,
    nowEpochMs: Long = System.currentTimeMillis()
): com.example.game.PlayerPresence {
    val activeChatId = state.chatId.takeIf { it > 0L } ?: _currentChatId.value ?: 1L
    val activeChatTitle = allChats.value.firstOrNull { it.id == activeChatId }?.title
        ?: currentChat.value?.title
        ?: "General Gemini"
    val stealth = overrideStealthMode
        ?: com.example.util.AppSettingsManager.isStealthModeEnabled(getApplication())

    val syncedPresence = com.example.game.PlayerPresenceCoordinator.syncLocalPresence(
        context = getApplication(),
        adventureState = state.copy(isStealthMode = stealth),
        activeChatTitle = activeChatTitle,
        isAppInForeground = true,
        overrideStealthMode = stealth,
        nowEpochMs = nowEpochMs
    )
    val party = com.example.game.PlayerPresenceCoordinator.partyPresenceList.value
    _adventureState.update { current ->
        current.copy(
            isStealthMode = stealth,
            localPresence = syncedPresence,
            partyPresences = party
        )
    }
    return syncedPresence
}

fun MainViewModel.setAdventureStealthMode(enabled: Boolean): Boolean {
    val updated = com.example.util.AppSettingsManager.setStealthModeEnabled(getApplication(), enabled)
    _adventureState.update { current ->
        val nextPresence = current.localPresence?.copy(isStealthMode = updated)?.enforceStealthPrivacy()
        current.copy(
            isStealthMode = updated,
            localPresence = nextPresence,
            statusBannerMessage = if (updated) {
                "Stealth Mode ON — Appearing Offline in Party Presence"
            } else {
                "Stealth Mode OFF — Live Party Presence Resumed"
            }
        )
    }
    viewModelScope.launch(Dispatchers.IO) {
        syncAdventurePlayerPresenceSuspend(overrideStealthMode = updated)
    }
    return updated
}

fun MainViewModel.toggleAdventureStealthMode(): Boolean {
    val current = com.example.util.AppSettingsManager.isStealthModeEnabled(getApplication())
    return setAdventureStealthMode(!current)
}
