package com.example.game

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.media.AudioManager
import android.media.ToneGenerator
import android.net.Uri
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.core.app.NotificationCompat
import androidx.core.content.FileProvider
import com.example.MainActivity
import com.example.R
import java.io.BufferedReader
import java.io.File
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream
import kotlin.random.Random
import org.json.JSONArray
import org.json.JSONObject

/**
 * Inline RPG state update events parsed from Gemini's response markers:
 * `[QUEST_ADD: ...]`, `[QUEST_STEP: ...]`, `[QUEST_COMPLETE: ...]`, and `[LOOT_DROP: ...]`.
 */
sealed class AdventureInlineEvent {
    data class QuestAdded(val quest: AdventureQuest) : AdventureInlineEvent()
    data class QuestStepUpdated(val questIdOrTitle: String, val stepDelta: Int = 1) : AdventureInlineEvent()
    data class QuestCompleted(val questIdOrTitle: String) : AdventureInlineEvent()
    data class LootDropped(val item: InventoryItem, val seed: Long) : AdventureInlineEvent()
    data class CameraSplineTransition(
        val keyframes: List<com.example.game.world3d.CameraSplineKeyframe>,
        val environmentPrompt: String = ""
    ) : AdventureInlineEvent()
    data class WorldDeltaApplied(
        val deltaType: String,
        val biomeSeed: Long,
        val summary: String,
        val rawJson: String
    ) : AdventureInlineEvent()
}

data class ParsedAdventureMessage(
    val cleanedText: String,
    val events: List<AdventureInlineEvent>
)

/**
 * Procedural RNG Loot Generator, Document Lore Context Parser, System Prompt Context Engine,
 * Inline RPG Marker Parser, and Save Sentinel Notification Helper.
 */
object AdventureEngine {

    private data class LootArchetype(
        val baseName: String,
        val category: String,
        val iconName: String,
        val loreTemplate: String
    )

    private val FANTASY_SCIFI_PREFIXES = listOf(
        "Astral",
        "Chrono",
        "Void-Touched",
        "Sol-Forged",
        "Quantum",
        "Obsidian",
        "Aetherial",
        "Cybernetic",
        "Runic",
        "Starlight",
        "Cryo-Core",
        "Valkyrie",
        "Nebula",
        "Eldritch",
        "Hyperion",
        "Arcane"
    )

    private val FANTASY_SCIFI_SUFFIXES = listOf(
        "of the First Dawn",
        "of Singularity",
        "Mk. IV",
        "of the Void Walker",
        "of Resonance",
        "Prime",
        "of the Shattered Spire",
        "of Eternal Echoes",
        "Omega",
        "of the Celestials",
        "of Neural Overdrive",
        "of the Horizon"
    )

    private val LOOT_ARCHETYPES = listOf(
        LootArchetype(
            baseName = "Phaseblade",
            category = "Weapon",
            iconName = "AutoAwesome",
            loreTemplate = "An edge of condensed photons and ancient runes that hums when danger approaches."
        ),
        LootArchetype(
            baseName = "Aegis Matrix",
            category = "Armor",
            iconName = "Shield",
            loreTemplate = "Projects a hexagonal kinetic barrier calibrated against both spellfire and plasma bolts."
        ),
        LootArchetype(
            baseName = "Chrono-Compass",
            category = "Relic",
            iconName = "Explore",
            loreTemplate = "Points toward timeline fractures, concealed vaults, and forgotten leyline conduits."
        ),
        LootArchetype(
            baseName = "Neural Elixir",
            category = "Consumable",
            iconName = "Bolt",
            loreTemplate = "Distilled stardust and bio-nanites that mend wounds and heighten tactical reflexes."
        ),
        LootArchetype(
            baseName = "Graviton Grimoire",
            category = "Tome",
            iconName = "MenuBook",
            loreTemplate = "Contains encrypted star-charts and forbidden incantations written in luminous ink."
        ),
        LootArchetype(
            baseName = "Rift Keycard",
            category = "Key",
            iconName = "VpnKey",
            loreTemplate = "Unlocks sealed quantum bulkheads and ancient sanctum gates across the frontier."
        ),
        LootArchetype(
            baseName = "Warp Beacon",
            category = "Gadget",
            iconName = "Public",
            loreTemplate = "Anchors a localized spatial fold for emergency extraction or orbital supply drops."
        ),
        LootArchetype(
            baseName = "Soulstone Core",
            category = "Artifact",
            iconName = "Diamond",
            loreTemplate = "Pulses with the preserved memories and arcane energy of a fallen civilization."
        )
    )

    /**
     * Generates a deterministic, seeded RPG [InventoryItem] across fantasy and sci-fi pools
     * with weighted dynamic rarity colors (`Common`, `Rare`, `Epic`, `Legendary`).
     */
    fun generateProceduralLoot(seed: Long): InventoryItem {
        val rng = Random(seed)
        val prefix = FANTASY_SCIFI_PREFIXES[rng.nextInt(FANTASY_SCIFI_PREFIXES.size)]
        val archetype = LOOT_ARCHETYPES[rng.nextInt(LOOT_ARCHETYPES.size)]
        val suffix = FANTASY_SCIFI_SUFFIXES[rng.nextInt(FANTASY_SCIFI_SUFFIXES.size)]

        val rarityRoll = rng.nextInt(100)
        val (rarityHex, rarityTierName, quantity) = when {
            rarityRoll < 50 -> Triple(InventoryItem.RARITY_COMMON_HEX, "Common", rng.nextInt(1, 4))
            rarityRoll < 80 -> Triple(InventoryItem.RARITY_RARE_HEX, "Rare", rng.nextInt(1, 3))
            rarityRoll < 95 -> Triple(InventoryItem.RARITY_EPIC_HEX, "Epic", 1)
            else -> Triple(InventoryItem.RARITY_LEGENDARY_HEX, "Legendary", 1)
        }

        val fullName = "$prefix ${archetype.baseName} $suffix"
        val deterministicId = "loot_${kotlin.math.abs(seed)}_${archetype.baseName.lowercase(Locale.US)}"
        val description = "[$rarityTierName ${archetype.category}] ${archetype.loreTemplate} (Seed #$seed)"

        return InventoryItem(
            id = deterministicId,
            name = fullName,
            category = archetype.category,
            iconName = archetype.iconName,
            rarityColorHex = rarityHex,
            description = description,
            quantity = quantity
        )
    }

    /**
     * Extracts readable lore text from plain text, Markdown (`.md`), JSON, or PDF documents
     * so it can be dynamically injected into [GameSettings.loreContext].
     */
    fun extractLoreFromDocument(context: Context, uri: Uri, mimeType: String?): String {
        val resolvedMime = (mimeType ?: context.contentResolver.getType(uri) ?: "text/plain").lowercase(Locale.US)
        val rawBytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return ""
        if (rawBytes.isEmpty()) return ""

        val isPdf = resolvedMime.contains("pdf") ||
            (rawBytes.size >= 4 &&
                rawBytes[0] == '%'.code.toByte() &&
                rawBytes[1] == 'P'.code.toByte() &&
                rawBytes[2] == 'D'.code.toByte() &&
                rawBytes[3] == 'F'.code.toByte())

        val extracted = if (isPdf) {
            extractReadableTextFromPdfBytes(rawBytes)
        } else {
            BufferedReader(InputStreamReader(rawBytes.inputStream(), StandardCharsets.UTF_8)).use { reader ->
                reader.readText()
            }
        }

        return extracted
            .replace("\r\n", "\n")
            .replace(Regex("[\\x00-\\x08\\x0B\\x0C\\x0E-\\x1F]"), " ")
            .replace(Regex("[ \\t]{2,}"), " ")
            .replace(Regex("\\n{3,}"), "\n\n")
            .trim()
            .take(12_000)
    }

    /**
     * Extracts text literals (`(...)`) and decompressed FlateDecode streams from PDF bytes
     * without requiring external native PDF libraries.
     */
    internal fun extractReadableTextFromPdfBytes(pdfBytes: ByteArray): String {
        val rawAscii = String(pdfBytes, StandardCharsets.ISO_8859_1)
        val collectedChunks = mutableListOf<String>()

        // 1. Extract uncompressed PDF text literal blocks (...) inside BT ... ET sections
        extractPdfParenthesizedLiterals(rawAscii, collectedChunks)

        // 2. Also scan compressed stream ... endstream blocks using zlib Inflater
        val streamMarker = "stream"
        val endStreamMarker = "endstream"
        var searchIdx = 0
        while (searchIdx < rawAscii.length) {
            val start = rawAscii.indexOf(streamMarker, searchIdx)
            if (start == -1) break
            var dataStart = start + streamMarker.length
            if (dataStart < rawAscii.length && rawAscii[dataStart] == '\r') dataStart++
            if (dataStart < rawAscii.length && rawAscii[dataStart] == '\n') dataStart++
            val end = rawAscii.indexOf(endStreamMarker, dataStart)
            if (end == -1) break

            val length = (end - dataStart).coerceAtMost(256 * 1024)
            if (length > 8) {
                runCatching {
                    val slice = pdfBytes.copyOfRange(dataStart, dataStart + length)
                    val decompressed = inflateZlibBytes(slice)
                    if (decompressed.isNotEmpty()) {
                        val decompressedText = String(decompressed, StandardCharsets.ISO_8859_1)
                        extractPdfParenthesizedLiterals(decompressedText, collectedChunks)
                    }
                }
            }
            searchIdx = end + endStreamMarker.length
        }

        if (collectedChunks.isNotEmpty()) {
            return collectedChunks.joinToString(" ").replace(Regex("\\s+"), " ").trim()
        }

        // Fallback: extract printable ASCII words of length >= 4
        return Regex("[A-Za-z0-9.,;:'\"?!\\-()\\[\\]\\s]{12,}")
            .findAll(rawAscii)
            .map { it.value.trim() }
            .filter { candidate ->
                !candidate.startsWith("%PDF") &&
                    !candidate.contains("/Type") &&
                    !candidate.contains("/Filter") &&
                    !candidate.contains("endobj")
            }
            .joinToString("\n")
            .take(8_000)
    }

    private fun extractPdfParenthesizedLiterals(source: String, out: MutableList<String>) {
        val literalRegex = Regex("\\(([^()\\\\]*(?:\\\\.[^()\\\\]*)*)\\)")
        for (match in literalRegex.findAll(source)) {
            val unescaped = match.groupValues[1]
                .replace("\\n", "\n")
                .replace("\\r", " ")
                .replace("\\t", " ")
                .replace("\\(", "(")
                .replace("\\)", ")")
                .replace("\\\\", "\\")
                .trim()
            if (unescaped.length >= 2 && unescaped.any { it.isLetter() }) {
                out.add(unescaped)
            }
        }
    }

    private fun inflateZlibBytes(compressed: ByteArray): ByteArray {
        return try {
            InflaterInputStream(compressed.inputStream(), Inflater(false)).use { it.readBytes() }
        } catch (_: Exception) {
            try {
                InflaterInputStream(compressed.inputStream(), Inflater(true)).use { it.readBytes() }
            } catch (_: Exception) {
                byteArrayOf()
            }
        }
    }

    /**
     * Dynamically prefixes outgoing Gemini system instructions during active Adventure Mode
     * with the structured Game Master context engine.
     */
    fun buildGameMasterSystemPrompt(
        baseSystemInstruction: String,
        state: AdventureGameState
    ): String {
        if (!state.isAdventureModeEnabled) return baseSystemInstruction

        val activeQuestsSummary = state.quests
            .filter { !it.isCompleted }
            .joinToString("; ") { "${it.title} (id=${it.id}, XP=${it.xpReward}): ${it.description}" }
            .ifBlank { "None active — introduce a compelling new quest hook!" }

        val completedQuestsSummary = state.quests
            .filter { it.isCompleted }
            .joinToString(", ") { it.title }
            .ifBlank { "None yet" }

        val inventorySummary = state.inventory
            .joinToString(", ") { "${it.name} x${it.quantity} [${it.rarityLabel} ${it.category}]" }
            .ifBlank { "Empty pack" }

        val customLoreBlock = if (state.settings.loreContext.isNotBlank()) {
            """
            [WORLD LORE & ATTACHED DOCUMENT CONTEXT]
            ${state.settings.loreContext.trim()}
            """.trimIndent()
        } else {
            "[WORLD LORE & ATTACHED DOCUMENT CONTEXT]\nDynamic Sci-Fi & Arcane Frontier Universe."
        }

        return """
            $baseSystemInstruction

            === GEMINI'S INFINITE ADVENTURE ENGINE (GAME MASTER DIRECTIVE) ===
            You are the interactive Game Master running an open-ended, non-linear RPG campaign.
            - Character: ${state.characterName} (${state.characterClass}) • Level ${state.level} (${state.totalXp} XP)
            - Difficulty: ${state.settings.difficulty.displayName} — ${state.settings.difficulty.promptDirective}
            - Active Quests: $activeQuestsSummary
            - Completed Quests: $completedQuestsSummary
            - Current Inventory: $inventorySummary
            $customLoreBlock

            [INLINE RPG STATE UPDATE MARKERS — MANDATORY FORMAT]
            Whenever narrative events introduce a new quest, advance a multi-step quest, complete an active quest, or award loot, emit one or more inline markers at the end of your response using these exact tags:
            1. Add a new quest (supports multi-step goals & priority HIGH/MEDIUM/LOW):
               [QUEST_ADD: {"id":"quest_unique_id","title":"Quest Title","description":"Objective details","xpReward":250,"totalSteps":3,"priority":"HIGH"}]
            2. Advance a multi-step quest objective:
               [QUEST_STEP: {"id":"quest_unique_id","stepDelta":1}]
            3. Mark an active quest completed:
               [QUEST_COMPLETE: {"id":"quest_unique_id","title":"Quest Title"}]
            4. Award a procedural loot drop (provide any integer seed):
               [LOOT_DROP: {"seed":749201}]
            5. Animate the 3D viewport camera along a spline & stream an environment skybox transition:
               [CAMERA_SPLINE: {"prompt":"Bioluminescent obsidian cavern","keyframes":[{"t":0.0,"posX":0.0,"posY":7.0,"posZ":14.0,"lookX":0.0,"lookY":1.5,"lookZ":0.0},{"t":1.0,"posX":2.5,"posY":3.2,"posZ":4.0,"lookX":0.0,"lookY":1.8,"lookZ":-4.0}]}]
            6. Mutate 3D terrain biome or place procedural structures/hazards:
               [WORLD_DELTA: {"deltaType":"BIOME_SHIFT","seed":902104,"summary":"Crystalline rift bridge","archetype":"BRIDGE"}]

            Keep story progression non-linear, vivid, and responsive to player choices, spatial 3D terrain edits, inventory items used, and voice commands. Always conclude each turn with 2–3 distinct tactical or roleplay choices while allowing freeform actions.
        """.trimIndent()
    }

    private val MARKER_OPEN_REGEX = Regex(
        pattern = "\\[(QUEST_ADD|QUEST_STEP|QUEST_PROGRESS|QUEST_COMPLETE|LOOT_DROP|CAMERA_SPLINE|WORLD_DELTA)\\s*:",
        options = setOf(RegexOption.IGNORE_CASE)
    )

    /**
     * Parses inline RPG markers (`[QUEST_ADD: ...]`, `[QUEST_STEP: ...]`, `[QUEST_COMPLETE: ...]`, `[LOOT_DROP: ...]`,
     * `[CAMERA_SPLINE: ...]`, `[WORLD_DELTA: ...]`)
     * from a Gemini message using a quote-and-bracket-balanced scanner, returning both the cleaned prose text
     * and the structured list of [AdventureInlineEvent] items even when JSON payloads contain nested `[...]` arrays.
     */
    fun parseInlineMarkers(rawContent: String): ParsedAdventureMessage {
        if (!rawContent.contains("[QUEST_ADD", ignoreCase = true) &&
            !rawContent.contains("[QUEST_STEP", ignoreCase = true) &&
            !rawContent.contains("[QUEST_PROGRESS", ignoreCase = true) &&
            !rawContent.contains("[QUEST_COMPLETE", ignoreCase = true) &&
            !rawContent.contains("[LOOT_DROP", ignoreCase = true) &&
            !rawContent.contains("[CAMERA_SPLINE", ignoreCase = true) &&
            !rawContent.contains("[WORLD_DELTA", ignoreCase = true)
        ) {
            return ParsedAdventureMessage(cleanedText = rawContent, events = emptyList())
        }

        val events = mutableListOf<AdventureInlineEvent>()
        val cleanedBuilder = StringBuilder(rawContent.length)
        var cursor = 0

        while (cursor < rawContent.length) {
            val openMatch = MARKER_OPEN_REGEX.find(rawContent, cursor)
            if (openMatch == null) {
                cleanedBuilder.append(rawContent, cursor, rawContent.length)
                break
            }

            cleanedBuilder.append(rawContent, cursor, openMatch.range.first)
            val tag = openMatch.groupValues[1].uppercase(Locale.US).trim()
            val payloadStart = openMatch.range.last + 1

            var scanIdx = payloadStart
            var bracketDepth = 1
            var inQuotes = false
            var escaped = false
            while (scanIdx < rawContent.length && bracketDepth > 0) {
                val ch = rawContent[scanIdx]
                if (inQuotes) {
                    if (escaped) {
                        escaped = false
                    } else if (ch == '\\') {
                        escaped = true
                    } else if (ch == '"') {
                        inQuotes = false
                    }
                } else {
                    when (ch) {
                        '"' -> inQuotes = true
                        '[' -> bracketDepth++
                        ']' -> bracketDepth--
                    }
                }
                scanIdx++
            }

            if (bracketDepth == 0) {
                val payload = rawContent.substring(payloadStart, scanIdx - 1).trim()
                parseSingleMarkerPayload(tag, payload)?.let { events.add(it) }
                cursor = scanIdx
            } else {
                // Unbalanced bracket fallback: preserve literal text
                cleanedBuilder.append(rawContent, openMatch.range.first, payloadStart)
                cursor = payloadStart
            }
        }

        val cleaned = cleanedBuilder.toString()
            .replace(Regex("\\n{3,}"), "\n\n")
            .trim()

        return ParsedAdventureMessage(
            cleanedText = cleaned.ifBlank { rawContent },
            events = events
        )
    }

    private fun parseSingleMarkerPayload(tag: String, payload: String): AdventureInlineEvent? {
        return try {
            when (tag) {
                "QUEST_ADD" -> {
                    if (payload.startsWith("{")) {
                        val json = JSONObject(payload)
                        AdventureInlineEvent.QuestAdded(AdventureQuest.fromJson(json))
                    } else {
                        val parts = payload.split("|").map { it.trim() }
                        val title = parts.getOrNull(0)?.trim('"', '\'').orEmpty().ifBlank { "New Frontier Quest" }
                        val desc = parts.getOrNull(1)?.trim('"', '\'').orEmpty()
                            .ifBlank { "Fulfill the objective revealed by the Game Master." }
                        val xp = parts.getOrNull(2)?.filter { it.isDigit() }?.toIntOrNull() ?: 200
                        val steps = parts.getOrNull(3)?.filter { it.isDigit() }?.toIntOrNull()?.coerceAtLeast(1) ?: 1
                        val id = "quest_" + title.lowercase(Locale.US).replace(Regex("[^a-z0-9]+"), "_").trim('_')
                        AdventureInlineEvent.QuestAdded(
                            AdventureQuest(
                                id = id,
                                title = title,
                                description = desc,
                                isCompleted = false,
                                xpReward = xp.coerceAtLeast(25),
                                currentStep = 0,
                                totalSteps = steps
                            )
                        )
                    }
                }
                "QUEST_STEP", "QUEST_PROGRESS" -> {
                    if (payload.startsWith("{")) {
                        val json = JSONObject(payload)
                        val idOrTitle = json.optString("id").ifBlank { json.optString("title") }
                        val delta = json.optInt("stepDelta", json.optInt("delta", 1)).coerceAtLeast(1)
                        if (idOrTitle.isNotBlank()) {
                            AdventureInlineEvent.QuestStepUpdated(idOrTitle, delta)
                        } else null
                    } else {
                        val parts = payload.split("|").map { it.trim() }
                        val idOrTitle = parts.getOrNull(0)?.trim('"', '\'').orEmpty()
                        val delta = parts.getOrNull(1)?.filter { it.isDigit() }?.toIntOrNull()?.coerceAtLeast(1) ?: 1
                        if (idOrTitle.isNotBlank()) {
                            AdventureInlineEvent.QuestStepUpdated(idOrTitle, delta)
                        } else null
                    }
                }
                "QUEST_COMPLETE" -> {
                    val identifier = if (payload.startsWith("{")) {
                        val json = JSONObject(payload)
                        json.optString("id").ifBlank { json.optString("title") }
                    } else {
                        payload.trim('"', '\'', ' ')
                    }
                    if (identifier.isNotBlank()) {
                        AdventureInlineEvent.QuestCompleted(identifier)
                    } else null
                }
                "LOOT_DROP" -> {
                    val seed = if (payload.startsWith("{")) {
                        val json = JSONObject(payload)
                        if (json.has("seed")) {
                            json.optLong("seed", System.currentTimeMillis())
                        } else {
                            payload.hashCode().toLong()
                        }
                    } else {
                        payload.filter { it.isDigit() || it == '-' }.toLongOrNull()
                            ?: payload.hashCode().toLong()
                    }
                    val item = if (payload.startsWith("{") && JSONObject(payload).has("name")) {
                        val json = JSONObject(payload)
                        if (json.has("rarityColorHex")) {
                            InventoryItem.fromJson(json)
                        } else {
                            val generated = generateProceduralLoot(seed)
                            generated.copy(
                                name = json.optString("name", generated.name),
                                description = json.optString("description", generated.description)
                            )
                        }
                    } else {
                        generateProceduralLoot(seed)
                    }
                    AdventureInlineEvent.LootDropped(item = item, seed = seed)
                }
                "CAMERA_SPLINE" -> {
                    if (payload.startsWith("{")) {
                        val json = JSONObject(payload)
                        val kfs = com.example.game.world3d.CameraSplineKeyframe.parseListFromJsonArray(
                            json.optJSONArray("keyframes")
                        )
                        val envPrompt = json.optString("prompt", "")
                        if (kfs.isNotEmpty()) {
                            AdventureInlineEvent.CameraSplineTransition(kfs, envPrompt)
                        } else null
                    } else null
                }
                "WORLD_DELTA" -> {
                    if (payload.startsWith("{")) {
                        val json = JSONObject(payload)
                        AdventureInlineEvent.WorldDeltaApplied(
                            deltaType = json.optString("deltaType", "BIOME_SHIFT"),
                            biomeSeed = json.optLong("seed", 20260520L),
                            summary = json.optString("summary", "3D Terrain Updated"),
                            rawJson = json.toString()
                        )
                    } else null
                }
                else -> null
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Generates a procedural loot item guaranteed to roll at **Rare (`#38BDF8`), Epic (`#C084FC`), or Legendary (`#F59E0B`)**
     * rarity tier — used as the bonus reward for completing the Daily Challenge ("Quest of the Day").
     */
    fun generateGuaranteedRarePlusLoot(seed: Long): InventoryItem {
        val rng = Random(seed)
        val prefix = FANTASY_SCIFI_PREFIXES[rng.nextInt(FANTASY_SCIFI_PREFIXES.size)]
        val archetype = LOOT_ARCHETYPES[rng.nextInt(LOOT_ARCHETYPES.size)]
        val suffix = FANTASY_SCIFI_SUFFIXES[rng.nextInt(FANTASY_SCIFI_SUFFIXES.size)]

        val roll = rng.nextInt(100)
        val rarityHex = when {
            roll < 20 -> InventoryItem.RARITY_LEGENDARY_HEX // 20% Legendary
            roll < 55 -> InventoryItem.RARITY_EPIC_HEX // 35% Epic
            else -> InventoryItem.RARITY_RARE_HEX // 45% Rare
        }
        val rarityName = RarityTier.fromHex(rarityHex).displayName
        val fullName = "$prefix ${archetype.baseName} $suffix"
        val deterministicId = "item_daily_${seed.toULong().toString(16)}"
        return InventoryItem(
            id = deterministicId,
            name = fullName,
            category = archetype.category,
            iconName = archetype.iconName,
            rarityColorHex = rarityHex,
            description = "[$rarityName Daily Challenge Reward] ${archetype.loreTemplate}",
            quantity = 1
        )
    }

    /**
     * Generates one unique "Quest of the Day" daily challenge for the given [dateKey] (`yyyy-MM-dd`)
     * tailored to the user's recent chat/voice [interactionHistory].
     */
    fun generateDailyChallengeQuest(
        dateKey: String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date()),
        interactionHistory: List<String> = emptyList()
    ): AdventureQuest {
        val cleanedHistory = interactionHistory
            .map { it.trim() }
            .filter { it.length >= 3 }
        val primaryTopic = cleanedHistory.firstOrNull()
            ?.replace(Regex("[^A-Za-z0-9\\s-]"), "")
            ?.trim()
            ?.take(28)
            ?.takeIf { it.isNotBlank() }
            ?: "Astral Nexus"

        val seed = (dateKey.hashCode().toLong() shl 16) xor cleanedHistory.joinToString("|").hashCode().toLong()
        val rng = Random(seed)
        val templates = listOf(
            Triple(
                "Quest of the Day: Echoes of $primaryTopic",
                "Complete 3 tactical exchanges or lore discoveries inspired by your recent \"$primaryTopic\" activity to unlock a guaranteed Rare+ Relic.",
                3
            ),
            Triple(
                "Quest of the Day: Vanguard of $primaryTopic",
                "Investigate 2 anomalous signals tied to \"$primaryTopic\" and report your findings to the Game Master for bonus XP and Rare+ loot.",
                2
            ),
            Triple(
                "Quest of the Day: The $primaryTopic Convergence",
                "Synthesize insights from \"$primaryTopic\" across 3 campaign steps to stabilize the Chrono-Spire and claim a Rare+ cache.",
                3
            )
        )
        val chosen = templates[rng.nextInt(templates.size)]
        val bonusXp = 350 + (rng.nextInt(4) * 50)
        return AdventureQuest(
            id = "daily_quest_$dateKey",
            title = chosen.first,
            description = chosen.second,
            isCompleted = false,
            xpReward = bonusXp,
            currentStep = 0,
            totalSteps = chosen.third,
            priority = QuestPriority.HIGH,
            createdAt = System.currentTimeMillis() + 60_000L,
            isDailyChallenge = true,
            dailyDateKey = dateKey
        )
    }

    /**
     * Applies a list of [AdventureInlineEvent] items to the given [AdventureGameState],
     * returning the updated state and whether any quest was newly marked completed (for auto-save).
     * Completing a Daily Challenge quest automatically awards bonus XP + guaranteed Rare+ loot.
     */
    fun applyInlineEventsToState(
        current: AdventureGameState,
        events: List<AdventureInlineEvent>
    ): Pair<AdventureGameState, Boolean> {
        if (events.isEmpty()) return current to false

        var quests = current.quests.toMutableList()
        var inventory = current.inventory.toMutableList()
        var xp = current.totalXp
        var questCompleted = false
        var dailyChallengeCompleted = false
        var lastBanner: String? = current.statusBannerMessage

        for (event in events) {
            when (event) {
                is AdventureInlineEvent.QuestAdded -> {
                    val exists = quests.any {
                        it.id.equals(event.quest.id, ignoreCase = true) ||
                            it.title.equals(event.quest.title, ignoreCase = true)
                    }
                    if (!exists) {
                        quests.add(0, event.quest)
                        lastBanner = "New Quest Added: ${event.quest.title} (+${event.quest.xpReward} XP)"
                    }
                }
                is AdventureInlineEvent.QuestStepUpdated -> {
                    val target = event.questIdOrTitle.trim()
                    quests = quests.map { q ->
                        val matches = !q.isCompleted && (
                            q.id.equals(target, ignoreCase = true) ||
                                q.title.equals(target, ignoreCase = true) ||
                                q.title.contains(target, ignoreCase = true) ||
                                target.contains(q.title, ignoreCase = true)
                            )
                        if (matches) {
                            val nextStep = (q.safeCurrentStep + event.stepDelta).coerceAtMost(q.safeTotalSteps)
                            val nowCompleted = nextStep >= q.safeTotalSteps
                            if (nowCompleted) {
                                questCompleted = true
                                if (q.isDailyChallenge) dailyChallengeCompleted = true
                                xp += q.xpReward
                                lastBanner = "Quest Completed: ${q.title} (+${q.xpReward} XP)!"
                            } else {
                                lastBanner = "Quest Progress: ${q.title} (Step $nextStep/${q.safeTotalSteps})"
                            }
                            q.copy(currentStep = nextStep, isCompleted = nowCompleted)
                        } else {
                            q
                        }
                    }.toMutableList()
                }
                is AdventureInlineEvent.QuestCompleted -> {
                    val target = event.questIdOrTitle.trim()
                    var matchedAny = false
                    quests = quests.map { q ->
                        val matches = !q.isCompleted && (
                            q.id.equals(target, ignoreCase = true) ||
                                q.title.equals(target, ignoreCase = true) ||
                                q.title.contains(target, ignoreCase = true) ||
                                target.contains(q.title, ignoreCase = true)
                            )
                        if (matches) {
                            matchedAny = true
                            questCompleted = true
                            if (q.isDailyChallenge) dailyChallengeCompleted = true
                            xp += q.xpReward
                            lastBanner = "Quest Completed: ${q.title} (+${q.xpReward} XP)!"
                            q.copy(isCompleted = true, currentStep = q.safeTotalSteps)
                        } else {
                            q
                        }
                    }.toMutableList()
                    if (!matchedAny && target.isNotBlank()) {
                        val bonusQuest = AdventureQuest(
                            id = "quest_${UUID.randomUUID().toString().take(8)}",
                            title = target,
                            description = "Completed during live campaign encounter.",
                            isCompleted = true,
                            xpReward = 200,
                            currentStep = 1,
                            totalSteps = 1
                        )
                        quests.add(0, bonusQuest)
                        xp += bonusQuest.xpReward
                        questCompleted = true
                        lastBanner = "Quest Completed: ${bonusQuest.title} (+${bonusQuest.xpReward} XP)!"
                    }
                }
                is AdventureInlineEvent.LootDropped -> {
                    val existingIndex = inventory.indexOfFirst {
                        it.id.equals(event.item.id, ignoreCase = true) ||
                            it.name.equals(event.item.name, ignoreCase = true)
                    }
                    if (existingIndex >= 0) {
                        val existing = inventory[existingIndex]
                        inventory[existingIndex] = existing.copy(quantity = existing.quantity + event.item.quantity)
                    } else {
                        inventory.add(0, event.item)
                    }
                    lastBanner = "Loot Acquired: ${event.item.name} (${event.item.rarityLabel})"
                }
                is AdventureInlineEvent.CameraSplineTransition -> {
                    lastBanner = if (event.environmentPrompt.isNotBlank()) {
                        "3D Camera Auto-Navigation: ${event.environmentPrompt}"
                    } else {
                        "3D Camera Spline Active (${event.keyframes.size} waypoints)"
                    }
                }
                is AdventureInlineEvent.WorldDeltaApplied -> {
                    lastBanner = "3D World Updated: ${event.summary}"
                }
            }
        }

        if (dailyChallengeCompleted) {
            val dailyLoot = generateGuaranteedRarePlusLoot(System.currentTimeMillis())
            inventory.add(0, dailyLoot)
            lastBanner = "Daily Challenge Complete! Earned Bonus XP + ${dailyLoot.rarityLabel} ${dailyLoot.name}!"
        }

        val updated = current.copy(
            quests = quests,
            inventory = inventory,
            totalXp = xp,
            statusBannerMessage = lastBanner
        )
        return updated to questCompleted
    }

    @Volatile
    var questAddedFeedbackCount: Int = 0
        private set

    @Volatile
    var questCompletedFeedbackCount: Int = 0
        private set

    @Volatile
    var syncModeSwitchHapticCount: Int = 0
        private set

    @Volatile
    var lastSyncModeSwitchedToOfflineCache: Boolean? = null
        private set

    /**
     * Plays a subtle, crisp haptic vibration pulse when the app switches between
     * 'Online Sync' (single crisp 30ms pulse) and 'Offline Cache' (gentle double-tap pulse) modes.
     */
    fun playSyncModeSwitchHaptic(context: Context, isOfflineCacheMode: Boolean) {
        syncModeSwitchHapticCount++
        lastSyncModeSwitchedToOfflineCache = isOfflineCacheMode
        if (isOfflineCacheMode) {
            triggerHapticPulse(
                context = context,
                timings = longArrayOf(0L, 25L, 45L, 35L),
                amplitudes = intArrayOf(0, 125, 0, 165)
            )
        } else {
            triggerHapticPulse(
                context = context,
                timings = longArrayOf(0L, 30L),
                amplitudes = intArrayOf(0, 150)
            )
        }
    }

    /**
     * Plays a subtle ascending chime + crisp single-pulse haptic vibration when a new quest is added.
     * Uses `STREAM_NOTIFICATION` without requesting AudioFocus so active microphone listening is never disrupted.
     */
    fun playQuestAddedFeedback(context: Context) {
        questAddedFeedbackCount++
        triggerHapticPulse(context, timings = longArrayOf(0L, 35L), amplitudes = intArrayOf(0, 140))
        com.example.voice.AudioStateMediator.dispatchSystemCue(
            context = null,
            category = "ADVENTURE_QUEST_ADDED",
            summary = "New Adventure quest added",
            hapticPattern = null,
            emitVisualBanner = false
        ) {
            playNonBlockingTone(ToneGenerator.TONE_PROP_BEEP, durationMs = 70)
        }
    }

    /**
     * Plays a celebratory two-tone chime + double-pulse haptic fanfare when a quest status changes to Completed.
     * Uses `STREAM_NOTIFICATION` without requesting AudioFocus when IDLE, and suppresses audible
     * chimes strictly via [com.example.voice.AudioStateMediator] when VoiceActivityState != IDLE.
     */
    fun playQuestCompletedFeedback(context: Context) {
        questCompletedFeedbackCount++
        triggerHapticPulse(context, timings = longArrayOf(0L, 45L, 55L, 75L), amplitudes = intArrayOf(0, 180, 0, 230))
        com.example.voice.AudioStateMediator.dispatchSystemCue(
            context = null,
            category = "ADVENTURE_QUEST_COMPLETED",
            summary = "Adventure quest completed",
            hapticPattern = null,
            emitVisualBanner = false
        ) {
            playNonBlockingTone(ToneGenerator.TONE_PROP_ACK, durationMs = 130)
        }
    }

    private fun triggerHapticPulse(context: Context, timings: LongArray, amplitudes: IntArray) {
        try {
            val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                vm?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            if (vibrator != null && vibrator.hasVibrator()) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    vibrator.vibrate(VibrationEffect.createWaveform(timings, amplitudes, -1))
                } else {
                    @Suppress("DEPRECATION")
                    vibrator.vibrate(timings.sum().coerceAtLeast(35L))
                }
            }
        } catch (_: Throwable) {
            // Safe no-op in headless/unit test environments
        }
    }

    private fun playNonBlockingTone(toneType: Int, durationMs: Int) {
        if (com.example.voice.AudioStateMediator.shouldSuppressAudibleFeedback()) return
        try {
            val toneGen = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 45)
            toneGen.startTone(toneType, durationMs)
        } catch (_: Throwable) {
            // Safe no-op in headless/unit test environments
        }
    }

    /**
     * Renders the user's current active quest progress, Hero level/XP, and Quest of the Day
     * into a high-resolution `1080x1350` RPG summary card [Bitmap].
     */
    fun renderQuestProgressSummaryBitmap(state: AdventureGameState): Bitmap {
        val width = 1080
        val height = 1350
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        // 1. Deep Obsidian Slate Gradient Background
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f,
                0f,
                width.toFloat(),
                height.toFloat(),
                intArrayOf(0xFF0F172A.toInt(), 0xFF1E293B.toInt(), 0xFF0F172A.toInt()),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)

        // 2. Outer Neon Card Frame
        val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 6f
            color = 0xFF38BDF8.toInt()
        }
        canvas.drawRoundRect(RectF(36f, 36f, width - 36f, height - 36f), 42f, 42f, framePaint)

        // 3. Header Title & Hero Summary
        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFF8FAFC.toInt()
            textSize = 46f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val subtitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF38BDF8.toInt()
            textSize = 30f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFCBD5E1.toInt()
            textSize = 26f
        }
        val captionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF94A3B8.toInt()
            textSize = 24f
        }

        canvas.drawText("INFINITE ADVENTURE ENGINE", 84f, 120f, subtitlePaint)
        canvas.drawText("${state.characterName} • ${state.characterClass}", 84f, 180f, titlePaint)
        canvas.drawText(
            "Level ${state.level} (${state.totalXp} XP)  |  Difficulty: ${state.settings.difficulty.displayName}  |  ${state.completedQuestCount}/${state.quests.size} Quests Completed",
            84f,
            230f,
            bodyPaint
        )

        // 4. Overall Campaign Progress Bar
        val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF0F172A.toInt()
            style = Paint.Style.FILL
        }
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF10B981.toInt()
            style = Paint.Style.FILL
        }
        val barRect = RectF(84f, 260f, width - 84f, 290f)
        canvas.drawRoundRect(barRect, 15f, 15f, trackPaint)
        val fillWidth = (barRect.width() * state.questCompletionProgressFraction).coerceAtLeast(18f)
        canvas.drawRoundRect(
            RectF(barRect.left, barRect.top, barRect.left + fillWidth, barRect.bottom),
            15f,
            15f,
            fillPaint
        )

        // 5. Active Quests & Multi-Step Progress List
        var yCursor = 360f
        canvas.drawText("ACTIVE CAMPAIGN QUESTS (${state.activeQuestCount})", 84f, yCursor, subtitlePaint)
        yCursor += 30f

        val questsToRender = state.quests.filter { !it.isCompleted }.ifEmpty { state.quests }.take(5)
        val cardFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF1E293B.toInt()
            style = Paint.Style.FILL
        }
        val cardBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF334155.toInt()
            style = Paint.Style.STROKE
            strokeWidth = 3f
        }

        for (quest in questsToRender) {
            if (yCursor + 170f > height - 90f) break
            val cardRect = RectF(84f, yCursor, width - 84f, yCursor + 150f)
            canvas.drawRoundRect(cardRect, 24f, 24f, cardFillPaint)
            cardBorderPaint.color = try {
                android.graphics.Color.parseColor(quest.priority.colorHex)
            } catch (_: Throwable) {
                0xFF38BDF8.toInt()
            }
            canvas.drawRoundRect(cardRect, 24f, 24f, cardBorderPaint)

            val qTitle = if (quest.title.length > 42) quest.title.take(39) + "..." else quest.title
            canvas.drawText(
                "[${quest.priority.badgeLabel}] $qTitle",
                114f,
                yCursor + 52f,
                titlePaint.apply { textSize = 32f }
            )
            val stepStatus =
                "Step ${quest.safeCurrentStep}/${quest.safeTotalSteps} (${quest.completionPercent}%) • +${quest.xpReward} XP"
            canvas.drawText(stepStatus, 114f, yCursor + 94f, captionPaint)

            // Quest Multi-Step Linear Progress Bar
            val qBarRect = RectF(114f, yCursor + 112f, width - 114f, yCursor + 130f)
            canvas.drawRoundRect(qBarRect, 9f, 9f, trackPaint)
            val qFillW = (qBarRect.width() * quest.completionFraction).coerceAtLeast(12f)
            fillPaint.color = if (quest.isCompleted) 0xFF10B981.toInt() else 0xFF38BDF8.toInt()
            canvas.drawRoundRect(
                RectF(qBarRect.left, qBarRect.top, qBarRect.left + qFillW, qBarRect.bottom),
                9f,
                9f,
                fillPaint
            )

            yCursor += 172f
        }

        // 6. Footer Timestamp
        val dateStr = SimpleDateFormat("MMM d, yyyy • h:mm a", Locale.US).format(Date())
        canvas.drawText("Exported from Gemini's Infinite Adventure Engine • $dateStr", 84f, height - 64f, captionPaint)
        return bitmap
    }

    /**
     * Exports the current active quest progress summary as a PNG file in `cacheDir/exports/`
     * and launches the Android system share sheet (`Intent.ACTION_SEND`) via [FileProvider].
     */
    fun shareQuestProgressSummaryImage(context: Context, state: AdventureGameState): File? {
        return try {
            val bitmap = renderQuestProgressSummaryBitmap(state)
            val exportDir = File(context.cacheDir, "exports").apply { mkdirs() }
            val imageFile = File(exportDir, "adventure_quest_summary_${state.chatId.coerceAtLeast(1L)}.png")
            FileOutputStream(imageFile).use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                out.flush()
            }
            try {
                val authority = "${context.packageName}.fileprovider"
                val contentUri = FileProvider.getUriForFile(context, authority, imageFile)
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "image/png"
                    putExtra(Intent.EXTRA_STREAM, contentUri)
                    putExtra(
                        Intent.EXTRA_TEXT,
                        "${state.characterName} (Lvl ${state.level}) — ${state.completedQuestCount}/${state.quests.size} Quests Completed in Gemini's Infinite Adventure Engine!"
                    )
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                val chooser = Intent.createChooser(shareIntent, "Share Active Quest Progress").apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(chooser)
            } catch (_: Throwable) {
                // In Robolectric/headless unit tests without FileProvider activity chooser, file creation still succeeds
            }
            imageFile
        } catch (_: Throwable) {
            null
        }
    }

    private const val SAVE_SENTINEL_CHANNEL_ID = "adventure_save_sentinel_channel"
    private const val SAVE_SENTINEL_SILENT_CHANNEL_ID = "adventure_save_sentinel_visual_channel"
    private const val SAVE_SENTINEL_NOTIFICATION_ID = 42020

    /**
     * Posts a local Android status bar notification when active gameplay exceeds 20 minutes without a save.
     */
    fun postSaveSentinelNotification(context: Context, state: AdventureGameState) {
        if (!state.settings.notificationsEnabled) return
        try {
            val notificationManager =
                context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val audioGated = com.example.voice.AudioStateMediator.shouldSuppressAudibleFeedback()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                if (notificationManager.getNotificationChannel(SAVE_SENTINEL_CHANNEL_ID) == null) {
                    val channel = NotificationChannel(
                        SAVE_SENTINEL_CHANNEL_ID,
                        "Adventure Save Sentinel",
                        NotificationManager.IMPORTANCE_DEFAULT
                    ).apply {
                        description = "Reminders to save your Infinite Adventure Engine progress"
                    }
                    notificationManager.createNotificationChannel(channel)
                }
                if (notificationManager.getNotificationChannel(SAVE_SENTINEL_SILENT_CHANNEL_ID) == null) {
                    val silentChannel = NotificationChannel(
                        SAVE_SENTINEL_SILENT_CHANNEL_ID,
                        "Adventure Save Sentinel (Visual)",
                        NotificationManager.IMPORTANCE_LOW
                    ).apply {
                        description = "Visual-only save sentinel alerts while microphone is active"
                        setSound(null, null)
                        enableVibration(false)
                    }
                    notificationManager.createNotificationChannel(silentChannel)
                }
            }

            val launchIntent = Intent(context, MainActivity::class.java).apply {
                com.example.voice.WakeWordRoutingEngine.applyGlobalChatRoutingFlags(this)
            }
            val pendingIntent = PendingIntent.getActivity(
                context,
                SAVE_SENTINEL_NOTIFICATION_ID,
                launchIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val minutesPlayed = (state.unsavedPlaySeconds / 60L).coerceAtLeast(20L)
            val titleText = "Unsaved Adventure Progress (${minutesPlayed}m)"
            val targetChannel = if (audioGated) SAVE_SENTINEL_SILENT_CHANNEL_ID else SAVE_SENTINEL_CHANNEL_ID
            val builder = NotificationCompat.Builder(context, targetChannel)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(titleText)
                .setContentText(
                    "Level ${state.level} ${state.characterName} has ${state.unsavedPlaySeconds / 60}m of unsaved campaign progress. Tap or say \"save game\"."
                )
                .setAutoCancel(true)
                .setContentIntent(pendingIntent)

            if (audioGated) {
                builder.setPriority(NotificationCompat.PRIORITY_LOW)
                    .setSound(null)
                    .setVibrate(longArrayOf(0L))
                    .setSilent(true)
                com.example.voice.AudioStateMediator.dispatchSystemCue(
                    context = context,
                    category = "ADVENTURE_SAVE_SENTINEL",
                    summary = titleText,
                    hapticPattern = com.example.voice.HapticPatternType.VOICE_COMMAND_TRIGGERED,
                    emitVisualBanner = false,
                    audibleAction = {}
                )
            } else {
                builder.setPriority(NotificationCompat.PRIORITY_DEFAULT)
            }

            notificationManager.notify(SAVE_SENTINEL_NOTIFICATION_ID, builder.build())
        } catch (_: Throwable) {
            // Ignore notification errors in headless/test environments
        }
    }
}
