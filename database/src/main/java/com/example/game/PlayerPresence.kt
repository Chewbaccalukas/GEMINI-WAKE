package com.example.game

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.google.firebase.firestore.FieldValue

/**
 * Multiplayer Presence & Friend Status data model (`com.example.game.PlayerPresence`) for
 * Gemini's Infinite Adventure Engine.
 *
 * Syncs local RPG progression ([level], [completedQuestCount]) and active conversation context
 * ([currentActiveChatTitle]) with both Room (`player_presence_cache`) and Cloud Firestore
 * (`presence/{uid}`).
 *
 * When [isStealthMode] ("Always Offline") is `true`, [enforceStealthPrivacy] forces
 * `isOnline = false`, `currentActiveChatTitle = "Offline"`, and `sessionStartedEpochMs = 0L`
 * before persisting or broadcasting to Firestore.
 */
@Entity(
    tableName = "player_presence_cache",
    indices = [
        Index(value = ["lastHeartbeatEpochMs"]),
        Index(value = ["isOnline"])
    ]
)
data class PlayerPresence(
    @PrimaryKey
    val odinUid: String,
    val displayName: String = "Adventurer",
    val level: Int = 1,
    val completedQuestCount: Int = 0,
    val currentActiveChatTitle: String = "General Gemini",
    val isOnline: Boolean = true,
    val isStealthMode: Boolean = false,
    val sessionStartedEpochMs: Long = System.currentTimeMillis(),
    val lastHeartbeatEpochMs: Long = System.currentTimeMillis()
) {
    /**
     * Returns a privacy-hardened copy of this [PlayerPresence].
     * When [isStealthMode] is `true`, `isOnline` is forced to `false`,
     * `currentActiveChatTitle` is forced to `"Offline"`, and `sessionStartedEpochMs` is zeroed
     * so live session timers and chat titles are never exposed.
     */
    fun enforceStealthPrivacy(): PlayerPresence {
        return if (isStealthMode) {
            copy(
                level = level.coerceAtLeast(1),
                completedQuestCount = completedQuestCount.coerceAtLeast(0),
                isOnline = false,
                currentActiveChatTitle = OFFLINE_CHAT_TITLE,
                sessionStartedEpochMs = 0L
            )
        } else if (!isOnline) {
            copy(
                level = level.coerceAtLeast(1),
                completedQuestCount = completedQuestCount.coerceAtLeast(0),
                currentActiveChatTitle = OFFLINE_CHAT_TITLE,
                sessionStartedEpochMs = 0L
            )
        } else {
            copy(
                level = level.coerceAtLeast(1),
                completedQuestCount = completedQuestCount.coerceAtLeast(0),
                currentActiveChatTitle = currentActiveChatTitle.trim().ifBlank { "General Gemini" }
            )
        }
    }

    /**
     * Evaluates whether this player is currently online, accounting for [isStealthMode] and
     * the 2-minute ([PRESENCE_OFFLINE_TIMEOUT_MS]) heartbeat timeout window.
     */
    fun isEffectivelyOnline(
        nowEpochMs: Long = System.currentTimeMillis(),
        timeoutMs: Long = PRESENCE_OFFLINE_TIMEOUT_MS
    ): Boolean {
        if (!isOnline || isStealthMode) return false
        if (lastHeartbeatEpochMs <= 0L) return false
        val ageMs = (nowEpochMs - lastHeartbeatEpochMs).coerceAtLeast(0L)
        return ageMs <= timeoutMs
    }

    /**
     * Returns the privacy-safe active chat context string (`"In: <Chat Title>"` when online,
     * or `"In: Offline"` when offline or in Stealth Mode).
     */
    fun formattedChatContext(nowEpochMs: Long = System.currentTimeMillis()): String {
        return if (isEffectivelyOnline(nowEpochMs)) {
            val cleanTitle = currentActiveChatTitle.trim().ifBlank { "General Gemini" }
            "In: $cleanTitle"
        } else {
            "In: $OFFLINE_CHAT_TITLE"
        }
    }

    /**
     * Formats the elapsed session duration (`"Online for Xh Ym"` or `"Online for Xm"`) when
     * effectively online, or `"Offline"` when offline or in Stealth Mode.
     */
    fun formattedElapsedSessionTime(nowEpochMs: Long = System.currentTimeMillis()): String {
        if (!isEffectivelyOnline(nowEpochMs) || sessionStartedEpochMs <= 0L) {
            return if (isStealthMode) "Always Offline (Stealth)" else OFFLINE_CHAT_TITLE
        }
        val elapsedMs = (nowEpochMs - sessionStartedEpochMs).coerceAtLeast(0L)
        val totalMinutes = (elapsedMs / 60_000L).toInt()
        val hours = totalMinutes / 60
        val mins = totalMinutes % 60
        return if (hours > 0) {
            "Online for ${hours}h ${mins}m"
        } else {
            "Online for ${mins.coerceAtLeast(1)}m"
        }
    }

    /**
     * Converts this [PlayerPresence] (with [enforceStealthPrivacy] applied) to a Firestore document map
     * suitable for writing to `presence/{uid}`.
     */
    fun toFirestoreMap(includeCreatedAt: Boolean = false): Map<String, Any> {
        val sanitized = enforceStealthPrivacy()
        return buildMap {
            put("odinUid", sanitized.odinUid)
            put("displayName", sanitized.displayName.trim().ifBlank { "Adventurer" }.take(120))
            put("level", sanitized.level.coerceAtLeast(1))
            put("completedQuestCount", sanitized.completedQuestCount.coerceAtLeast(0))
            put("currentActiveChatTitle", sanitized.currentActiveChatTitle.take(200))
            put("isOnline", sanitized.isOnline)
            put("isStealthMode", sanitized.isStealthMode)
            put("sessionStartedEpochMs", sanitized.sessionStartedEpochMs.coerceAtLeast(0L))
            put("lastHeartbeatEpochMs", sanitized.lastHeartbeatEpochMs.coerceAtLeast(0L))
            if (includeCreatedAt) {
                put("createdAt", FieldValue.serverTimestamp())
            }
            put("updatedAt", FieldValue.serverTimestamp())
        }
    }

    companion object {
        const val COLLECTION_PRESENCE = "presence"
        const val OFFLINE_CHAT_TITLE = "Offline"
        const val HEARTBEAT_INTERVAL_MS = 30_000L // 30 seconds
        const val PRESENCE_OFFLINE_TIMEOUT_MS = 120_000L // 2 minutes

        fun fromFirestoreMap(uid: String, data: Map<String, Any?>): PlayerPresence {
            val resolvedUid = (data["odinUid"] as? String)?.trim()?.ifBlank { uid } ?: uid
            val rawName = (data["displayName"] as? String)?.trim().orEmpty().ifBlank { "Adventurer" }
            val rawLevel = (data["level"] as? Number)?.toInt()?.coerceAtLeast(1) ?: 1
            val rawQuests = (data["completedQuestCount"] as? Number)?.toInt()?.coerceAtLeast(0) ?: 0
            val rawStealth = (data["isStealthMode"] as? Boolean) ?: false
            val rawOnline = if (rawStealth) false else ((data["isOnline"] as? Boolean) ?: false)
            val rawTitle = if (rawStealth || !rawOnline) {
                OFFLINE_CHAT_TITLE
            } else {
                (data["currentActiveChatTitle"] as? String)?.trim().orEmpty().ifBlank { "General Gemini" }
            }
            val rawSessionStart = if (rawStealth || !rawOnline) {
                0L
            } else {
                (data["sessionStartedEpochMs"] as? Number)?.toLong()?.coerceAtLeast(0L) ?: 0L
            }
            val rawHeartbeat = (data["lastHeartbeatEpochMs"] as? Number)?.toLong()?.coerceAtLeast(0L) ?: 0L

            return PlayerPresence(
                odinUid = resolvedUid,
                displayName = rawName,
                level = rawLevel,
                completedQuestCount = rawQuests,
                currentActiveChatTitle = rawTitle,
                isOnline = rawOnline,
                isStealthMode = rawStealth,
                sessionStartedEpochMs = rawSessionStart,
                lastHeartbeatEpochMs = rawHeartbeat
            ).enforceStealthPrivacy()
        }
    }
}
