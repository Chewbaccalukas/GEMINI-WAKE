package com.example.game

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import java.util.Locale
import kotlinx.coroutines.flow.Flow
import org.json.JSONArray
import org.json.JSONObject

/**
 * Difficulty tiers for Gemini's Infinite Adventure Engine.
 */
enum class DifficultyLevel(
    val displayName: String,
    val badgeColorHex: String,
    val promptDirective: String
) {
    STORY(
        displayName = "Story",
        badgeColorHex = "#10B981",
        promptDirective = "STORY MODE: Emphasize cinematic world-building, forgiving skill checks, rich character dialogue, and frequent rewarding discoveries."
    ),
    BALANCED(
        displayName = "Balanced",
        badgeColorHex = "#38BDF8",
        promptDirective = "BALANCED MODE: Provide tactical decision-making, fair consequences, meaningful resource management, and steady quest progression."
    ),
    HARDCORE(
        displayName = "Hardcore",
        badgeColorHex = "#F43F5E",
        promptDirective = "HARDCORE MODE: Enforce high-stakes tactical peril, scarce supplies, unforgiving traps, and earned victories requiring clever strategy."
    );

    companion object {
        fun fromString(raw: String?): DifficultyLevel {
            if (raw.isNullOrBlank()) return BALANCED
            return entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) } ?: BALANCED
        }
    }
}

/**
 * Active tab inside the right-side swipable [com.example.ui.components.GameDrawerSheet].
 */
enum class AdventureDrawerTab(val title: String) {
    INVENTORY("Inventory"),
    QUESTS("Quests"),
    WORLD_3D("3D World"),
    CHARACTER("Character"),
    LORE("Lore & Controls")
}

/**
 * Filter modes for the Quests list in the Adventure Drawer ('All', 'Active', 'Completed').
 */
enum class QuestFilterMode(val displayName: String) {
    ALL("All"),
    ACTIVE("Active"),
    COMPLETED("Completed");

    companion object {
        fun fromString(raw: String?): QuestFilterMode {
            if (raw.isNullOrBlank()) return ALL
            return entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) } ?: ALL
        }
    }
}

/**
 * Sort orders for the Quests list header dropdown ('Newest', 'Oldest', 'High Priority').
 */
enum class QuestSortOrder(val displayName: String) {
    NEWEST("Newest"),
    OLDEST("Oldest"),
    HIGH_PRIORITY("High Priority");

    companion object {
        fun fromString(raw: String?): QuestSortOrder {
            if (raw.isNullOrBlank()) return NEWEST
            return entries.firstOrNull {
                it.name.equals(raw.trim(), ignoreCase = true) ||
                    it.displayName.equals(raw.trim(), ignoreCase = true)
            } ?: NEWEST
        }
    }
}

/**
 * Priority tiers for quests in the Adventure Engine.
 */
enum class QuestPriority(
    val displayName: String,
    val badgeLabel: String,
    val weight: Int,
    val colorHex: String
) {
    HIGH("High Priority", "HIGH", 3, "#F43F5E"),
    MEDIUM("Medium", "MED", 2, "#38BDF8"),
    LOW("Low", "LOW", 1, "#94A3B8");

    val sortWeight: Int
        get() = weight

    companion object {
        fun fromString(raw: String?): QuestPriority {
            if (raw.isNullOrBlank()) return MEDIUM
            return entries.firstOrNull {
                it.name.equals(raw.trim(), ignoreCase = true) ||
                    it.badgeLabel.equals(raw.trim(), ignoreCase = true) ||
                    it.displayName.equals(raw.trim(), ignoreCase = true)
            } ?: MEDIUM
        }
    }
}

/**
 * Visual rarity tiers for the Inventory Grid glowing border indicator system:
 * - Common: Grey (#94A3B8), static glow
 * - Rare: Blue (#38BDF8), static glow
 * - Epic: Purple (#C084FC), animated pulsing aura
 * - Legendary: Orange (#F59E0B), animated pulsing aura
 */
enum class RarityTier(
    val displayName: String,
    val shortBadge: String,
    val colorHex: String,
    val secondaryGlowHex: String,
    val hasPulsingAura: Boolean,
    val baseGlowAlpha: Float,
    val peakGlowAlpha: Float,
    val glowSpreadDp: Float,
    val borderWidthDp: Float
) {
    COMMON(
        displayName = "Common",
        shortBadge = "COMMON",
        colorHex = InventoryItem.RARITY_COMMON_HEX,
        secondaryGlowHex = "#CBD5E1",
        hasPulsingAura = false,
        baseGlowAlpha = 0.24f,
        peakGlowAlpha = 0.24f,
        glowSpreadDp = 4f,
        borderWidthDp = 1.5f
    ),
    RARE(
        displayName = "Rare",
        shortBadge = "RARE",
        colorHex = InventoryItem.RARITY_RARE_HEX,
        secondaryGlowHex = "#60A5FA",
        hasPulsingAura = false,
        baseGlowAlpha = 0.38f,
        peakGlowAlpha = 0.38f,
        glowSpreadDp = 6.5f,
        borderWidthDp = 1.8f
    ),
    EPIC(
        displayName = "Epic",
        shortBadge = "EPIC",
        colorHex = InventoryItem.RARITY_EPIC_HEX,
        secondaryGlowHex = "#E879F9",
        hasPulsingAura = true,
        baseGlowAlpha = 0.32f,
        peakGlowAlpha = 0.76f,
        glowSpreadDp = 10f,
        borderWidthDp = 2.2f
    ),
    LEGENDARY(
        displayName = "Legendary",
        shortBadge = "LEGEND",
        colorHex = InventoryItem.RARITY_LEGENDARY_HEX,
        secondaryGlowHex = "#FDE047",
        hasPulsingAura = true,
        baseGlowAlpha = 0.42f,
        peakGlowAlpha = 0.90f,
        glowSpreadDp = 13f,
        borderWidthDp = 2.6f
    );

    val primaryColorHex: String
        get() = colorHex

    companion object {
        fun fromHex(hex: String?): RarityTier {
            return when (hex?.trim()?.uppercase(Locale.US)) {
                InventoryItem.RARITY_LEGENDARY_HEX, "#FB923C", "#F97316", "#FFA500" -> LEGENDARY
                InventoryItem.RARITY_EPIC_HEX, "#A855F7", "#9333EA" -> EPIC
                InventoryItem.RARITY_RARE_HEX, "#3B82F6", "#60A5FA" -> RARE
                else -> COMMON
            }
        }
    }
}

/**
 * Represents an active or completed RPG quest in the Adventure Engine with multi-step progress,
 * priority tier, creation timestamp, and optional Daily Challenge ("Quest of the Day") metadata.
 */
data class AdventureQuest(
    val id: String,
    val title: String,
    val description: String,
    val isCompleted: Boolean = false,
    val xpReward: Int = 100,
    val currentStep: Int = if (isCompleted) 1 else 0,
    val totalSteps: Int = 1,
    val priority: QuestPriority = QuestPriority.MEDIUM,
    val createdAt: Long = System.currentTimeMillis(),
    val isDailyChallenge: Boolean = false,
    val dailyDateKey: String? = null
) {
    val safeTotalSteps: Int
        get() = totalSteps.coerceAtLeast(1)

    val safeCurrentStep: Int
        get() = if (isCompleted) safeTotalSteps else currentStep.coerceIn(0, safeTotalSteps)

    val completionFraction: Float
        get() = if (isCompleted) {
            1f
        } else {
            (safeCurrentStep.toFloat() / safeTotalSteps.toFloat()).coerceIn(0f, 1f)
        }

    val completionPercent: Int
        get() = (completionFraction * 100f).toInt().coerceIn(0, 100)

    /**
     * Evaluates whether this quest matches the user's drawer search query across
     * title, description, priority (`HIGH`, `MEDIUM`, `LOW`, `High Priority`, `MED`),
     * and daily challenge badge (`daily`, `quest of the day`, `dailyDateKey`).
     */
    fun matchesSearchQuery(rawQuery: String): Boolean {
        val query = rawQuery.trim()
        if (query.isEmpty()) return true
        val tokens = query.lowercase(Locale.US)
            .split(Regex("\\s+"))
            .filter { it.isNotBlank() }
        if (tokens.isEmpty()) return true

        val searchableFields = buildString {
            append(title.lowercase(Locale.US)).append(' ')
            append(description.lowercase(Locale.US)).append(' ')
            append(priority.name.lowercase(Locale.US)).append(' ')
            append(priority.displayName.lowercase(Locale.US)).append(' ')
            append(priority.badgeLabel.lowercase(Locale.US)).append(' ')
            if (isDailyChallenge) {
                append("daily challenge quest of the day ")
                if (!dailyDateKey.isNullOrBlank()) {
                    append(dailyDateKey.lowercase(Locale.US)).append(' ')
                }
            }
        }
        return tokens.all { token -> searchableFields.contains(token) }
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("title", title)
        put("description", description)
        put("isCompleted", isCompleted)
        put("xpReward", xpReward)
        put("currentStep", safeCurrentStep)
        put("totalSteps", safeTotalSteps)
        put("priority", priority.name)
        put("createdAt", createdAt)
        put("isDailyChallenge", isDailyChallenge)
        if (!dailyDateKey.isNullOrBlank()) {
            put("dailyDateKey", dailyDateKey)
        }
    }

    companion object {
        fun fromJson(obj: JSONObject): AdventureQuest {
            val title = obj.optString("title", "Uncharted Objective").trim().ifBlank { "Uncharted Objective" }
            val rawId = obj.optString("id", "").trim()
            val id = rawId.ifBlank {
                "quest_" + title.lowercase(Locale.US).replace(Regex("[^a-z0-9]+"), "_").trim('_')
            }
            val completed = obj.optBoolean("isCompleted", false)
            val totalSteps = obj.optInt("totalSteps", 1).coerceAtLeast(1)
            val defaultStep = if (completed) totalSteps else 0
            val currentStep = if (completed) {
                totalSteps
            } else {
                obj.optInt("currentStep", defaultStep).coerceIn(0, totalSteps)
            }
            return AdventureQuest(
                id = id,
                title = title,
                description = obj.optString("description", "Explore the unknown frontier and uncover the truth."),
                isCompleted = completed,
                xpReward = obj.optInt("xpReward", 100).coerceAtLeast(10),
                currentStep = currentStep,
                totalSteps = totalSteps,
                priority = QuestPriority.fromString(obj.optString("priority", QuestPriority.MEDIUM.name)),
                createdAt = obj.optLong("createdAt", System.currentTimeMillis()),
                isDailyChallenge = obj.optBoolean("isDailyChallenge", false),
                dailyDateKey = obj.optString("dailyDateKey", "").takeIf { it.isNotBlank() }
            )
        }
    }
}

/**
 * Connectivity & offline Room synchronization status for the Quest Drawer header badge.
 */
enum class AdventureSyncStatus(val displayLabel: String) {
    SYNCED("Online • Synced"),
    PENDING_OFFLINE("Offline • Queued"),
    SYNCING("Syncing...");

    companion object {
        fun fromString(raw: String?): AdventureSyncStatus {
            if (raw.isNullOrBlank()) return SYNCED
            return entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) } ?: SYNCED
        }
    }
}

/**
 * Room SQLite Entity (`adventure_quest_history`) caching individual quest mutations and history
 * locally so users can view and interact with their quest history offline, queuing mutations
 * with `syncStatus = "PENDING_OFFLINE"` until connectivity returns.
 */
@Entity(tableName = "adventure_quest_history")
data class AdventureQuestHistoryEntity(
    @PrimaryKey(autoGenerate = true)
    val historyId: Long = 0L,
    val chatId: Long,
    val questId: String,
    val title: String,
    val description: String,
    val priority: String = QuestPriority.MEDIUM.name,
    val isCompleted: Boolean = false,
    val currentStep: Int = 0,
    val totalSteps: Int = 1,
    val xpReward: Int = 100,
    val isDailyChallenge: Boolean = false,
    val actionType: String = "UPDATED",
    val syncStatus: String = AdventureSyncStatus.SYNCED.name,
    val updatedAt: Long = System.currentTimeMillis()
)

/**
 * Represents a procedural or story item stored in the player's 3-column RPG inventory grid.
 */
data class InventoryItem(
    val id: String,
    val name: String,
    val category: String,
    val iconName: String,
    val rarityColorHex: String,
    val description: String,
    val quantity: Int = 1
) {
    val rarityTier: RarityTier
        get() = RarityTier.fromHex(rarityColorHex)

    val rarityLabel: String
        get() = rarityTier.displayName

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("category", category)
        put("iconName", iconName)
        put("rarityColorHex", rarityColorHex)
        put("description", description)
        put("quantity", quantity)
    }

    companion object {
        const val RARITY_COMMON_HEX = "#94A3B8"
        const val RARITY_RARE_HEX = "#38BDF8"
        const val RARITY_EPIC_HEX = "#C084FC"
        const val RARITY_LEGENDARY_HEX = "#F59E0B"

        fun fromJson(obj: JSONObject): InventoryItem {
            val name = obj.optString("name", "Mysterious Relic").trim().ifBlank { "Mysterious Relic" }
            val rawId = obj.optString("id", "").trim()
            val id = rawId.ifBlank {
                "item_" + name.lowercase(Locale.US).replace(Regex("[^a-z0-9]+"), "_").trim('_')
            }
            return InventoryItem(
                id = id,
                name = name,
                category = obj.optString("category", "Artifact").ifBlank { "Artifact" },
                iconName = obj.optString("iconName", "AutoAwesome").ifBlank { "AutoAwesome" },
                rarityColorHex = obj.optString("rarityColorHex", RARITY_COMMON_HEX).ifBlank { RARITY_COMMON_HEX },
                description = obj.optString("description", "An artifact recovered from the shifting realms."),
                quantity = obj.optInt("quantity", 1).coerceAtLeast(1)
            )
        }
    }
}

/**
 * Configurable campaign settings for the Adventure Engine.
 */
data class GameSettings(
    val difficulty: DifficultyLevel = DifficultyLevel.BALANCED,
    val autoSaveOnQuest: Boolean = true,
    val notificationsEnabled: Boolean = true,
    val loreContext: String = "",
    val questFilter: QuestFilterMode = QuestFilterMode.ALL,
    val questSortOrder: QuestSortOrder = QuestSortOrder.NEWEST
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("difficulty", difficulty.name)
        put("autoSaveOnQuest", autoSaveOnQuest)
        put("notificationsEnabled", notificationsEnabled)
        put("loreContext", loreContext)
        put("questFilter", questFilter.name)
        put("questSortOrder", questSortOrder.name)
    }

    companion object {
        fun fromJson(obj: JSONObject?): GameSettings {
            if (obj == null) return GameSettings()
            return GameSettings(
                difficulty = DifficultyLevel.fromString(obj.optString("difficulty", DifficultyLevel.BALANCED.name)),
                autoSaveOnQuest = obj.optBoolean("autoSaveOnQuest", true),
                notificationsEnabled = obj.optBoolean("notificationsEnabled", true),
                loreContext = obj.optString("loreContext", ""),
                questFilter = QuestFilterMode.fromString(obj.optString("questFilter", QuestFilterMode.ALL.name)),
                questSortOrder = QuestSortOrder.fromString(obj.optString("questSortOrder", QuestSortOrder.NEWEST.name))
            )
        }
    }
}

/**
 * Complete reactive UI + persistence state for Gemini's Infinite Adventure Engine.
 */
data class AdventureGameState(
    val chatId: Long = 0L,
    val isAdventureModeEnabled: Boolean = false,
    val quests: List<AdventureQuest> = defaultStarterQuests(),
    val inventory: List<InventoryItem> = defaultStarterInventory(),
    val settings: GameSettings = GameSettings(),
    val characterName: String = "Aether Vanguard",
    val characterClass: String = "Chrono-Wayfarer",
    val characterPortraitUri: String? = null,
    val attachedLoreFileNames: List<String> = emptyList(),
    val totalXp: Int = 150,
    val isDrawerOpen: Boolean = false,
    val activeDrawerTab: AdventureDrawerTab = AdventureDrawerTab.INVENTORY,
    val unsavedPlaySeconds: Long = 0L,
    val lastSavedAt: Long = 0L,
    val isSaveSentinelAlertVisible: Boolean = false,
    val statusBannerMessage: String? = null,
    val questSearchQuery: String = "",
    val isOnline: Boolean = true,
    val offlineQueueingModeEnabled: Boolean = false,
    val syncStatus: AdventureSyncStatus = AdventureSyncStatus.SYNCED,
    val pendingOfflineSyncCount: Int = 0,
    val questHistory: List<AdventureQuestHistoryEntity> = emptyList(),
    val isStealthMode: Boolean = false,
    val localPresence: PlayerPresence? = null,
    val partyPresences: List<PlayerPresence> = emptyList()
) {
    val level: Int
        get() = (1 + (totalXp / XP_PER_LEVEL)).coerceAtLeast(1)

    val xpIntoCurrentLevel: Int
        get() = totalXp.coerceAtLeast(0) % XP_PER_LEVEL

    val levelProgressFraction: Float
        get() = (xpIntoCurrentLevel.toFloat() / XP_PER_LEVEL.toFloat()).coerceIn(0f, 1f)

    val completedQuestCount: Int
        get() = quests.count { it.isCompleted }

    val activeQuestCount: Int
        get() = quests.count { !it.isCompleted }

    val questFilter: QuestFilterMode
        get() = settings.questFilter

    val questSortOrder: QuestSortOrder
        get() = settings.questSortOrder

    val dailyChallengeQuest: AdventureQuest?
        get() = quests.firstOrNull { it.isDailyChallenge }

    val isEffectiveOfflineState: Boolean
        get() = !isOnline || offlineQueueingModeEnabled || syncStatus == AdventureSyncStatus.PENDING_OFFLINE || pendingOfflineSyncCount > 0

    val topBarSyncModeLabel: String
        get() = if (offlineQueueingModeEnabled || !isOnline) "Offline Cache" else "Online Sync"

    /**
     * Human-readable connectivity & sync status badge label for the Quest Drawer header.
     */
    val connectivityBadgeLabel: String
        get() = when {
            !isOnline || offlineQueueingModeEnabled -> {
                if (pendingOfflineSyncCount > 0) {
                    "Offline • Queued ($pendingOfflineSyncCount)"
                } else {
                    "Offline • Queued"
                }
            }
            syncStatus == AdventureSyncStatus.SYNCING -> "Online • Syncing..."
            pendingOfflineSyncCount > 0 -> "Online • Syncing ($pendingOfflineSyncCount)"
            else -> "Online • Synced"
        }

    val filteredQuests: List<AdventureQuest>
        get() {
            val byFilter = when (settings.questFilter) {
                QuestFilterMode.ALL -> quests
                QuestFilterMode.ACTIVE -> quests.filter { !it.isCompleted }
                QuestFilterMode.COMPLETED -> quests.filter { it.isCompleted }
            }.filter { quest ->
                quest.matchesSearchQuery(questSearchQuery)
            }
            return when (settings.questSortOrder) {
                QuestSortOrder.NEWEST -> byFilter.sortedByDescending { it.createdAt }
                QuestSortOrder.OLDEST -> byFilter.sortedBy { it.createdAt }
                QuestSortOrder.HIGH_PRIORITY -> byFilter.sortedWith(
                    compareByDescending<AdventureQuest> { it.priority.weight }
                        .thenByDescending { it.isDailyChallenge }
                        .thenByDescending { it.createdAt }
                )
            }
        }

    val questCompletionProgressFraction: Float
        get() = if (quests.isEmpty()) 0f else (completedQuestCount.toFloat() / quests.size.toFloat()).coerceIn(0f, 1f)

    fun toEntity(targetChatId: Long = chatId): AdventureGameEntity {
        val questsArray = JSONArray().apply {
            quests.forEach { put(it.toJson()) }
        }
        val inventoryArray = JSONArray().apply {
            inventory.forEach { put(it.toJson()) }
        }
        val loreFilesArray = JSONArray().apply {
            attachedLoreFileNames.forEach { put(it) }
        }
        return AdventureGameEntity(
            chatId = targetChatId,
            isAdventureModeEnabled = isAdventureModeEnabled,
            questsJson = questsArray.toString(),
            inventoryJson = inventoryArray.toString(),
            settingsJson = settings.toJson().toString(),
            characterName = characterName,
            characterClass = characterClass,
            characterPortraitUri = characterPortraitUri,
            attachedLoreFilesJson = loreFilesArray.toString(),
            totalXp = totalXp,
            lastSavedAt = if (lastSavedAt > 0L) lastSavedAt else System.currentTimeMillis(),
            syncStatus = syncStatus.name,
            pendingOfflineMutations = pendingOfflineSyncCount.coerceAtLeast(0)
        )
    }

    companion object {
        const val XP_PER_LEVEL = 500
        const val GLOBAL_PRESET_CHAT_ID = -1L
        const val SAVE_SENTINEL_THRESHOLD_SECONDS = 20L * 60L // 20 minutes

        fun defaultStarterQuests(): List<AdventureQuest> = listOf(
            AdventureQuest(
                id = "quest_astral_beacon",
                title = "Awaken the Astral Beacon",
                description = "Locate the dormant relay spire in the Shattered Archive and restore its three resonance pylons.",
                isCompleted = false,
                xpReward = 250,
                currentStep = 1,
                totalSteps = 3,
                priority = QuestPriority.HIGH,
                createdAt = 1_700_000_300_000L
            ),
            AdventureQuest(
                id = "quest_cipher_codex",
                title = "Decipher the Obsidian Codex",
                description = "Use an ancient key or attach a lore scroll to translate the Vault's two encrypted sigil tablets.",
                isCompleted = false,
                xpReward = 300,
                currentStep = 0,
                totalSteps = 2,
                priority = QuestPriority.MEDIUM,
                createdAt = 1_700_000_200_000L
            ),
            AdventureQuest(
                id = "quest_first_horizon",
                title = "Cross the First Horizon",
                description = "Survive the opening encounter and establish your camp at the Nexus Crossroads.",
                isCompleted = true,
                xpReward = 150,
                currentStep = 1,
                totalSteps = 1,
                priority = QuestPriority.LOW,
                createdAt = 1_700_000_100_000L
            )
        )

        fun defaultStarterInventory(): List<InventoryItem> = listOf(
            InventoryItem(
                id = "item_chrono_compass",
                name = "Chrono-Astrolabe",
                category = "Relic",
                iconName = "Explore",
                rarityColorHex = InventoryItem.RARITY_EPIC_HEX,
                description = "A brass-and-iridium astrolabe whose rings spin toward timeline anomalies and hidden rifts.",
                quantity = 1
            ),
            InventoryItem(
                id = "item_aether_vial",
                name = "Luminous Aether Tonic",
                category = "Consumable",
                iconName = "Bolt",
                rarityColorHex = InventoryItem.RARITY_RARE_HEX,
                description = "Restores vitality and sharpens neural focus during perilous encounters.",
                quantity = 3
            ),
            InventoryItem(
                id = "item_plasma_blade",
                name = "Sol-Forged Arcblade",
                category = "Weapon",
                iconName = "AutoAwesome",
                rarityColorHex = InventoryItem.RARITY_LEGENDARY_HEX,
                description = "Hums with concentrated starfire capable of cleaving both enchanted armor and synth-alloy bulkheads.",
                quantity = 1
            ),
            InventoryItem(
                id = "item_wayfarer_cloak",
                name = "Drifter's Phase Cloak",
                category = "Armor",
                iconName = "Shield",
                rarityColorHex = InventoryItem.RARITY_COMMON_HEX,
                description = "Woven from adaptive stealth fibers that dampen footsteps and deflect desert embers.",
                quantity = 1
            )
        )
    }
}

/**
 * Room SQLite Entity backing [AdventureGameState] for 100% offline persistence.
 * `chatId > 0L` stores per-chat campaign state; `chatId == -1L` stores the Global Preset template.
 */
@Entity(tableName = "adventure_game_states")
data class AdventureGameEntity(
    @PrimaryKey
    val chatId: Long,
    val isAdventureModeEnabled: Boolean = false,
    val questsJson: String = "[]",
    val inventoryJson: String = "[]",
    val settingsJson: String = "{}",
    val characterName: String = "Aether Vanguard",
    val characterClass: String = "Chrono-Wayfarer",
    val characterPortraitUri: String? = null,
    val attachedLoreFilesJson: String = "[]",
    val totalXp: Int = 150,
    val lastSavedAt: Long = System.currentTimeMillis(),
    val syncStatus: String = AdventureSyncStatus.SYNCED.name,
    val pendingOfflineMutations: Int = 0
) {
    fun toDomainState(
        isDrawerOpen: Boolean = false,
        activeDrawerTab: AdventureDrawerTab = AdventureDrawerTab.INVENTORY,
        unsavedPlaySeconds: Long = 0L,
        isOnline: Boolean = true,
        offlineQueueingModeEnabled: Boolean = false,
        questHistory: List<AdventureQuestHistoryEntity> = emptyList()
    ): AdventureGameState {
        val parsedQuests = runCatching {
            val arr = JSONArray(questsJson)
            buildList {
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { add(AdventureQuest.fromJson(it)) }
                }
            }
        }.getOrDefault(emptyList()).ifEmpty { AdventureGameState.defaultStarterQuests() }

        val parsedInventory = runCatching {
            val arr = JSONArray(inventoryJson)
            buildList {
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { add(InventoryItem.fromJson(it)) }
                }
            }
        }.getOrDefault(emptyList()).ifEmpty { AdventureGameState.defaultStarterInventory() }

        val parsedSettings = runCatching {
            GameSettings.fromJson(JSONObject(settingsJson))
        }.getOrDefault(GameSettings())

        val parsedLoreFiles = runCatching {
            val arr = JSONArray(attachedLoreFilesJson)
            buildList {
                for (i in 0 until arr.length()) {
                    val name = arr.optString(i, "").trim()
                    if (name.isNotEmpty()) add(name)
                }
            }
        }.getOrDefault(emptyList())

        val resolvedSyncStatus = AdventureSyncStatus.fromString(syncStatus)
        val pendingFromHistory = questHistory.count {
            it.syncStatus.equals(AdventureSyncStatus.PENDING_OFFLINE.name, ignoreCase = true)
        }
        val effectivePendingCount = maxOf(pendingOfflineMutations.coerceAtLeast(0), pendingFromHistory)

        return AdventureGameState(
            chatId = chatId,
            isAdventureModeEnabled = isAdventureModeEnabled,
            quests = parsedQuests,
            inventory = parsedInventory,
            settings = parsedSettings,
            characterName = characterName.ifBlank { "Aether Vanguard" },
            characterClass = characterClass.ifBlank { "Chrono-Wayfarer" },
            characterPortraitUri = characterPortraitUri,
            attachedLoreFileNames = parsedLoreFiles,
            totalXp = totalXp.coerceAtLeast(0),
            isDrawerOpen = isDrawerOpen,
            activeDrawerTab = activeDrawerTab,
            unsavedPlaySeconds = unsavedPlaySeconds,
            lastSavedAt = lastSavedAt,
            isOnline = isOnline,
            offlineQueueingModeEnabled = offlineQueueingModeEnabled,
            syncStatus = if (effectivePendingCount > 0 && (!isOnline || offlineQueueingModeEnabled)) {
                AdventureSyncStatus.PENDING_OFFLINE
            } else {
                resolvedSyncStatus
            },
            pendingOfflineSyncCount = effectivePendingCount,
            questHistory = questHistory
        )
    }
}

/**
 * Room DAO for offline persistence of [AdventureGameState] per chat session, global preset,
 * and offline quest history mutation log (`adventure_quest_history`).
 */
@Dao
interface AdventureGameDao {
    @Query("SELECT * FROM adventure_game_states WHERE chatId = :chatId LIMIT 1")
    fun observeStateForChat(chatId: Long): Flow<AdventureGameEntity?>

    @Query("SELECT * FROM adventure_game_states WHERE chatId = :chatId LIMIT 1")
    suspend fun getStateForChatSync(chatId: Long): AdventureGameEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertState(entity: AdventureGameEntity)

    @Query("DELETE FROM adventure_game_states WHERE chatId = :chatId")
    suspend fun deleteStateForChat(chatId: Long)

    @Query("SELECT * FROM adventure_game_states ORDER BY lastSavedAt DESC")
    suspend fun getAllSavedStatesSync(): List<AdventureGameEntity>

    @Query("SELECT * FROM adventure_game_states WHERE syncStatus = 'PENDING_OFFLINE' OR pendingOfflineMutations > 0")
    suspend fun getPendingOfflineStatesSync(): List<AdventureGameEntity>

    @Query("UPDATE adventure_game_states SET syncStatus = 'SYNCED', pendingOfflineMutations = 0 WHERE chatId = :chatId")
    suspend fun markStateSynced(chatId: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertQuestHistory(entry: AdventureQuestHistoryEntity): Long

    @Query("SELECT * FROM adventure_quest_history WHERE chatId = :chatId ORDER BY updatedAt DESC LIMIT 100")
    fun observeQuestHistoryForChat(chatId: Long): Flow<List<AdventureQuestHistoryEntity>>

    @Query("SELECT * FROM adventure_quest_history WHERE chatId = :chatId ORDER BY updatedAt DESC LIMIT 100")
    suspend fun getQuestHistoryForChatSync(chatId: Long): List<AdventureQuestHistoryEntity>

    @Query("SELECT * FROM adventure_quest_history WHERE syncStatus = 'PENDING_OFFLINE' ORDER BY updatedAt ASC")
    suspend fun getPendingOfflineQuestHistorySync(): List<AdventureQuestHistoryEntity>

    @Query("UPDATE adventure_quest_history SET syncStatus = 'SYNCED' WHERE chatId = :chatId AND syncStatus = 'PENDING_OFFLINE'")
    suspend fun markQuestHistorySyncedForChat(chatId: Long)

    @Query("UPDATE adventure_quest_history SET syncStatus = 'SYNCED' WHERE syncStatus = 'PENDING_OFFLINE'")
    suspend fun markAllQuestHistorySynced()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPlayerPresence(presence: PlayerPresence)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAllPlayerPresence(presences: List<PlayerPresence>)

    @Query("SELECT * FROM player_presence_cache WHERE odinUid = :odinUid LIMIT 1")
    suspend fun getPlayerPresenceByUidSync(odinUid: String): PlayerPresence?

    @Query("SELECT * FROM player_presence_cache ORDER BY isOnline DESC, lastHeartbeatEpochMs DESC")
    suspend fun getAllPlayerPresenceSync(): List<PlayerPresence>

    @Query("SELECT * FROM player_presence_cache ORDER BY isOnline DESC, lastHeartbeatEpochMs DESC")
    fun observeAllPlayerPresence(): Flow<List<PlayerPresence>>
}
