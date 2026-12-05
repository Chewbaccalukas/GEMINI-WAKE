package com.example.navigation

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import java.util.Locale

/**
 * Sanitized destination resolved from a `gemiwake://` (or `obsidianquill://`) deep-link URI.
 */
sealed interface GemiDeepLinkTarget {
    data class OpenChat(
        val chatId: Long,
        val turnId: Long? = null,
        val gestureId: String? = null,
        val autoDictate: Boolean = false
    ) : GemiDeepLinkTarget

    data class OpenPersona(
        val personaKey: String,
        val autoDictate: Boolean = false
    ) : GemiDeepLinkTarget

    data class ReplayVoiceTrigger(
        val normalizedPhrase: String
    ) : GemiDeepLinkTarget

    data class Invalid(
        val reason: String
    ) : GemiDeepLinkTarget
}

object GemiDeepLinkRouter {
    const val SCHEME_GEMIWAKE = "gemiwake"
    const val SCHEME_OBSIDIANQUILL = "obsidianquill"
    const val HOST_CHAT = "chat"
    const val HOST_PERSONA = "persona"
    const val HOST_TRIGGER = "trigger"

    private val SAFE_SLUG_REGEX = Regex("^[a-z0-9_-]{1,48}$")
    private val NON_ALNUM_SPACE_REGEX = Regex("[^a-z0-9\\s]")
    private val MULTI_SPACE_REGEX = Regex("\\s+")

    fun isSupportedDeepLinkScheme(scheme: String?): Boolean {
        val lower = scheme?.trim()?.lowercase(Locale.US) ?: return false
        return lower == SCHEME_GEMIWAKE || lower == SCHEME_OBSIDIANQUILL
    }

    fun sanitizeSlug(raw: String?): String? {
        val cleaned = raw?.trim()
            ?.lowercase(Locale.US)
            ?.replace(Regex("[^a-z0-9_-]+"), "_")
            ?.trim('_')
            .orEmpty()
        return cleaned.takeIf { it.isNotEmpty() && SAFE_SLUG_REGEX.matches(it) }
    }

    fun isValidHttpsWeblink(rawUrl: String?): Boolean {
        val candidate = rawUrl?.trim().orEmpty()
        if (candidate.isBlank()) return false
        val parsed = runCatching { Uri.parse(candidate) }.getOrNull() ?: return false
        val scheme = parsed.scheme?.trim()?.lowercase(Locale.US) ?: return false
        val host = parsed.host?.trim().orEmpty()
        return scheme == "https" && host.isNotEmpty() && host.contains('.') && !host.contains(" ")
    }

    fun normalizeHttpsWeblinkOrNull(rawUrl: String?): String? {
        val candidate = rawUrl?.trim().orEmpty()
        return if (isValidHttpsWeblink(candidate)) candidate else null
    }

    fun buildChatDeepLinkUri(
        chatId: Long,
        turnId: Long? = null,
        gestureSlug: String? = null,
        autoDictate: Boolean = false
    ): String {
        val builder = Uri.Builder()
            .scheme(SCHEME_GEMIWAKE)
            .authority(HOST_CHAT)
            .appendPath(chatId.coerceAtLeast(1L).toString())
        if (turnId != null && turnId > 0L) {
            builder.appendQueryParameter("turnId", turnId.toString())
        }
        sanitizeSlug(gestureSlug)?.let { slug ->
            builder.appendQueryParameter("gesture", slug)
        }
        if (autoDictate) {
            builder.appendQueryParameter("autoDictate", "true")
        }
        return builder.build().toString()
    }

    fun buildPersonaDeepLinkUri(personaKey: String, autoDictate: Boolean = false): String {
        val safeKey = sanitizeSlug(personaKey) ?: "custom_persona"
        val builder = Uri.Builder()
            .scheme(SCHEME_GEMIWAKE)
            .authority(HOST_PERSONA)
            .appendPath(safeKey)
        if (autoDictate) {
            builder.appendQueryParameter("autoDictate", "true")
        }
        return builder.build().toString()
    }

    fun buildTriggerDeepLinkUri(threeWordPhrase: String): String {
        val cleanPhrase = threeWordPhrase.trim()
            .lowercase(Locale.US)
            .replace(NON_ALNUM_SPACE_REGEX, " ")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
        return Uri.Builder()
            .scheme(SCHEME_GEMIWAKE)
            .authority(HOST_TRIGGER)
            .appendQueryParameter("phrase", cleanPhrase)
            .build()
            .toString()
    }

    fun parseAndSanitize(uri: Uri?): GemiDeepLinkTarget? {
        if (uri == null) return null
        if (!isSupportedDeepLinkScheme(uri.scheme)) return null
        val host = uri.host?.trim()?.lowercase(Locale.US) ?: return null
        if (host == "mesh") return null // Handled by existing MeshCommandDispatcher

        val autoDictate = uri.getQueryParameter("autoDictate").equals("true", ignoreCase = true)

        return when (host) {
            HOST_CHAT -> {
                val rawChatSegment = uri.pathSegments?.firstOrNull()?.trim()
                    ?: uri.getQueryParameter("chatId")?.trim()
                val chatId = rawChatSegment?.toLongOrNull()?.takeIf { it > 0L }
                    ?: return GemiDeepLinkTarget.Invalid("Invalid or missing positive chatId in deep link.")

                val rawTurn = uri.getQueryParameter("turnId")?.trim()
                val turnId = if (rawTurn.isNullOrBlank()) {
                    null
                } else {
                    rawTurn.toLongOrNull()?.takeIf { it > 0L }
                        ?: return GemiDeepLinkTarget.Invalid("Invalid turnId in deep link.")
                }

                val gestureSlug = uri.getQueryParameter("gesture")?.let(::sanitizeSlug)
                GemiDeepLinkTarget.OpenChat(
                    chatId = chatId,
                    turnId = turnId,
                    gestureId = gestureSlug,
                    autoDictate = autoDictate
                )
            }

            HOST_PERSONA -> {
                val rawPersona = uri.pathSegments?.firstOrNull()
                    ?: uri.getQueryParameter("key")
                val safeKey = sanitizeSlug(rawPersona)
                    ?: return GemiDeepLinkTarget.Invalid("Malformed personaKey in deep link.")
                GemiDeepLinkTarget.OpenPersona(
                    personaKey = safeKey,
                    autoDictate = autoDictate
                )
            }

            HOST_TRIGGER -> {
                val rawPhrase = uri.getQueryParameter("phrase").orEmpty()
                val normalized = rawPhrase.trim()
                    .lowercase(Locale.US)
                    .replace(NON_ALNUM_SPACE_REGEX, " ")
                    .replace(MULTI_SPACE_REGEX, " ")
                    .trim()
                    .take(80)
                if (normalized.isBlank()) {
                    GemiDeepLinkTarget.Invalid("Missing trigger phrase in deep link.")
                } else {
                    GemiDeepLinkTarget.ReplayVoiceTrigger(normalizedPhrase = normalized)
                }
            }

            else -> null
        }
    }

    fun parseIntent(intent: Intent?): GemiDeepLinkTarget? {
        if (intent == null) return null
        return parseAndSanitize(intent.data)
    }

    fun buildDeepLinkRoutingIntent(context: Context, deepLinkUri: String): Intent {
        return Intent(Intent.ACTION_VIEW, Uri.parse(deepLinkUri)).apply {
            setClassName(context.packageName, "com.example.MainActivity")
            addCategory(Intent.CATEGORY_DEFAULT)
            addCategory(Intent.CATEGORY_BROWSABLE)
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            if (context !is Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
    }
}
