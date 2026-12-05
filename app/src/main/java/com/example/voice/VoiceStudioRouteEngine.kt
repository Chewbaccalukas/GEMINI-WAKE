package com.example.voice

import android.app.Activity
import android.app.KeyguardManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.R
import com.example.navigation.GemiDeepLinkRouter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.UUID

private const val TAG = "VoiceStudioRouteEngine"

enum class VoiceStudioTargetType(val label: String) {
    SAVED_CHAT_THREAD("Chat Thread"),
    PINNED_CHAT_TURN("Pinned Turn"),
    AI_PERSONA_CHAT("AI Persona"),
    HTTPS_WEBLINK("HTTPS Weblink"),
    EXTERNAL_APP("External App")
}

enum class ExternalAppTargetMode(val label: String) {
    COMMON_INTENT("Common Intent"),
    APP_SHORTCUT("App Shortcut"),
    MANUAL_PACKAGE("Package Entry")
}

enum class CommonAppIntentPreset(
    val displayLabel: String,
    val intentAction: String,
    val intentCategory: String? = null,
    val sampleDataUri: String? = null
) {
    BROWSER("Web Browser", Intent.ACTION_VIEW, Intent.CATEGORY_APP_BROWSER, "https://www.google.com"),
    MUSIC_PLAYER("Music & Audio", Intent.ACTION_MAIN, Intent.CATEGORY_APP_MUSIC),
    CALENDAR("Calendar", Intent.ACTION_VIEW, null, "content://com.android.calendar/time/"),
    MAPS("Maps & Navigation", Intent.ACTION_MAIN, Intent.CATEGORY_APP_MAPS),
    NOTES_MAIL("Email & Notes", Intent.ACTION_MAIN, Intent.CATEGORY_APP_EMAIL)
}

data class VoiceStudioThreeWordRoute(
    val id: String = UUID.randomUUID().toString(),
    val rawPhrase: String,
    val normalizedThreeWordPhrase: String,
    val label: String,
    val targetType: VoiceStudioTargetType,
    val targetChatId: Long? = null,
    val targetChatTitle: String = "",
    val targetTurnId: Long? = null,
    val targetTurnSnippet: String = "",
    val personaKey: String = "",
    val personaName: String = "",
    val personaSystemPrompt: String = "",
    val personaVoiceName: String = "Fenrir",
    val personaPitch: Float = 1.00f,
    val personaSpeechRate: Float = 1.00f,
    val httpsWeblink: String = "",
    val appTargetMode: ExternalAppTargetMode = ExternalAppTargetMode.COMMON_INTENT,
    val appCommonIntent: CommonAppIntentPreset = CommonAppIntentPreset.BROWSER,
    val appPackageName: String = "",
    val appShortcutUri: String = "",
    val customDeepLinkSlug: String = "",
    val isEnabled: Boolean = true,
    val createdAtMs: Long = System.currentTimeMillis()
) {
    fun buildDeepLinkUri(): String = when (targetType) {
        VoiceStudioTargetType.SAVED_CHAT_THREAD ->
            GemiDeepLinkRouter.buildChatDeepLinkUri(
                chatId = targetChatId ?: 1L,
                turnId = null,
                gestureSlug = customDeepLinkSlug.ifBlank { id.take(8) }
            )
        VoiceStudioTargetType.PINNED_CHAT_TURN ->
            GemiDeepLinkRouter.buildChatDeepLinkUri(
                chatId = targetChatId ?: 1L,
                turnId = targetTurnId,
                gestureSlug = customDeepLinkSlug.ifBlank { id.take(8) }
            )
        VoiceStudioTargetType.AI_PERSONA_CHAT ->
            GemiDeepLinkRouter.buildPersonaDeepLinkUri(
                personaKey = personaKey.ifBlank { label }
            )
        VoiceStudioTargetType.HTTPS_WEBLINK,
        VoiceStudioTargetType.EXTERNAL_APP ->
            GemiDeepLinkRouter.buildTriggerDeepLinkUri(normalizedThreeWordPhrase)
    }
}

data class AiPersonaWakeProfile(
    val id: String = UUID.randomUUID().toString(),
    val wakePhrase: String,
    val personaKey: String,
    val personaTitle: String,
    val systemInstruction: String,
    val orionVoicePersona: String = "Fenrir",
    val timbrePreset: NeuralVoiceTimbrePreset = NeuralVoiceTimbrePreset.STUDIO_NEUTRAL,
    val pitch: Float = 1.00f,
    val speechRate: Float = 1.00f,
    val isEnabled: Boolean = true
)

data class WakeToExternalAppRule(
    val id: String = UUID.randomUUID().toString(),
    val wakePhrase: String,
    val displayLabel: String,
    val appTargetMode: ExternalAppTargetMode = ExternalAppTargetMode.COMMON_INTENT,
    val commonIntent: CommonAppIntentPreset = CommonAppIntentPreset.MUSIC_PLAYER,
    val packageName: String = "",
    val shortcutUri: String = "",
    val isEnabled: Boolean = true
)

enum class ThreeWordValidationError {
    EMPTY,
    NOT_THREE_WORDS,
    RESERVED_SYSTEM_COMMAND,
    DUPLICATE_THREE_WORD_GESTURE,
    COLLIDES_WITH_WAKE_WORD
}

data class ThreeWordValidationResult(
    val isValid: Boolean,
    val normalizedPhrase: String,
    val wordCount: Int,
    val error: ThreeWordValidationError? = null,
    val message: String? = null
)

data class ThreeWordMatchResult(
    val route: VoiceStudioThreeWordRoute,
    val confidence: Float,
    val hadWakePrefix: Boolean
)

sealed interface TriggerDispatchOutcome {
    data class LaunchedDirectly(val description: String) : TriggerDispatchOutcome
    data class PostedNotificationFallback(val description: String) : TriggerDispatchOutcome
    data class RoutedInternal(val description: String) : TriggerDispatchOutcome
    data class BlockedOrInvalid(val reason: String) : TriggerDispatchOutcome
}

object ThreeWordGestureValidator {
    private val NON_ALNUM_SPACE = Regex("[^a-z0-9\\s]")
    private val MULTI_SPACE = Regex("\\s+")

    val BUILTIN_COMMAND_PHRASES: Set<String> = setOf(
        "clear dashboard",
        "switch to offline ai",
        "switch to online ai",
        "toggle ai mode",
        "open home screen",
        "open settings screen",
        "open voice studio",
        "go to history"
    )

    fun normalize(raw: String): String = raw
        .trim()
        .lowercase(Locale.US)
        .replace(NON_ALNUM_SPACE, " ")
        .replace(MULTI_SPACE, " ")
        .trim()

    fun wordTokens(raw: String): List<String> =
        normalize(raw).split(' ').filter { it.isNotBlank() }

    fun validate(
        rawPhrase: String,
        existingRoutes: List<VoiceStudioThreeWordRoute> = emptyList(),
        editingRouteId: String? = null,
        activeWakeWords: Collection<String> = emptyList()
    ): ThreeWordValidationResult {
        val normalized = normalize(rawPhrase)
        val tokens = if (normalized.isBlank()) emptyList() else normalized.split(' ')
        if (tokens.isEmpty()) {
            return ThreeWordValidationResult(
                isValid = false,
                normalizedPhrase = "",
                wordCount = 0,
                error = ThreeWordValidationError.EMPTY,
                message = "Speak or type a custom 3-word gesture."
            )
        }
        if (tokens.size != 3) {
            return ThreeWordValidationResult(
                isValid = false,
                normalizedPhrase = normalized,
                wordCount = tokens.size,
                error = ThreeWordValidationError.NOT_THREE_WORDS,
                message = "Must be exactly 3 words (currently ${tokens.size}). Example: \"open deploy notes\"."
            )
        }
        if (normalized in BUILTIN_COMMAND_PHRASES || tokens.all { it in TriggerPhraseValidator.RESERVED_TOKENS }) {
            return ThreeWordValidationResult(
                isValid = false,
                normalizedPhrase = normalized,
                wordCount = 3,
                error = ThreeWordValidationError.RESERVED_SYSTEM_COMMAND,
                message = "\"$normalized\" conflicts with a built-in system voice command."
            )
        }
        val duplicate = existingRoutes.firstOrNull { route ->
            route.id != editingRouteId && normalize(route.normalizedThreeWordPhrase) == normalized
        }
        if (duplicate != null) {
            return ThreeWordValidationResult(
                isValid = false,
                normalizedPhrase = normalized,
                wordCount = 3,
                error = ThreeWordValidationError.DUPLICATE_THREE_WORD_GESTURE,
                message = "Already bound to \"${duplicate.label}\"."
            )
        }
        val wakeCollision = activeWakeWords.firstOrNull { wake ->
            normalize(wake) == normalized
        }
        if (wakeCollision != null) {
            return ThreeWordValidationResult(
                isValid = false,
                normalizedPhrase = normalized,
                wordCount = 3,
                error = ThreeWordValidationError.COLLIDES_WITH_WAKE_WORD,
                message = "Collides with active wake word \"$wakeCollision\"."
            )
        }
        return ThreeWordValidationResult(
            isValid = true,
            normalizedPhrase = normalized,
            wordCount = 3
        )
    }
}

/**
 * Play-compliant Android 14+ & One UI safe external app/weblink launcher and notification fallback.
 * Never requests QUERY_ALL_PACKAGES; relies on Common Intents, App Shortcuts, and explicit Package Entry.
 */
object SafeTriggerIntentDispatcher {
    private const val BAL_CHANNEL_ID = "gemi_wake_app_launcher_channel"
    private const val BAL_NOTIFICATION_BASE_ID = 75_400

    fun buildExternalAppIntent(
        context: Context,
        mode: ExternalAppTargetMode,
        commonPreset: CommonAppIntentPreset = CommonAppIntentPreset.BROWSER,
        packageName: String = "",
        shortcutUri: String = ""
    ): Intent? {
        val intent = when (mode) {
            ExternalAppTargetMode.COMMON_INTENT -> {
                Intent(commonPreset.intentAction).apply {
                    if (!commonPreset.intentCategory.isNullOrBlank()) {
                        addCategory(commonPreset.intentCategory)
                    }
                    if (!commonPreset.sampleDataUri.isNullOrBlank()) {
                        data = Uri.parse(commonPreset.sampleDataUri)
                    }
                }
            }
            ExternalAppTargetMode.APP_SHORTCUT -> {
                val cleanUri = shortcutUri.trim()
                if (cleanUri.isBlank()) return null
                runCatching {
                    Intent.parseUri(cleanUri, Intent.URI_INTENT_SCHEME)
                }.getOrElse {
                    val uri = Uri.parse(cleanUri)
                    Intent(Intent.ACTION_VIEW, uri)
                }
            }
            ExternalAppTargetMode.MANUAL_PACKAGE -> {
                val pkg = packageName.trim()
                if (pkg.isBlank() || pkg.contains(' ')) return null
                context.packageManager.getLaunchIntentForPackage(pkg)
                    ?: Intent(Intent.ACTION_MAIN).apply {
                        addCategory(Intent.CATEGORY_LAUNCHER)
                        setPackage(pkg)
                    }
            }
        }
        if (context !is Activity) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return intent
    }

    fun isIntentResolvable(context: Context, intent: Intent): Boolean {
        return runCatching {
            val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.resolveActivity(
                    intent,
                    PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong())
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
            }
            resolved != null
        }.getOrDefault(false)
    }

    fun launchHttpsWeblink(
        context: Context,
        rawUrl: String,
        label: String = "Open Link",
        allowNotificationFallback: Boolean = true
    ): TriggerDispatchOutcome {
        val safeUrl = GemiDeepLinkRouter.normalizeHttpsWeblinkOrNull(rawUrl)
            ?: return TriggerDispatchOutcome.BlockedOrInvalid("Blocked unsafe URL (strictly requires https://).")
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(safeUrl)).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
            if (context !is Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        return launchExternalIntentSafely(
            context = context,
            intent = intent,
            displayTitle = "Open $label",
            displayBody = safeUrl,
            allowNotificationFallback = allowNotificationFallback
        )
    }

    fun launchExternalIntentSafely(
        context: Context,
        intent: Intent,
        displayTitle: String,
        displayBody: String,
        allowNotificationFallback: Boolean = true
    ): TriggerDispatchOutcome {
        if (!isIntentResolvable(context, intent)) {
            return TriggerDispatchOutcome.BlockedOrInvalid("No compatible app installed for \"$displayTitle\".")
        }
        val canDirectLaunch = isDirectActivityLaunchEligible(context)
        if (canDirectLaunch) {
            val started = runCatching {
                context.startActivity(intent)
                true
            }.getOrDefault(false)
            if (started) {
                return TriggerDispatchOutcome.LaunchedDirectly(displayTitle)
            }
        }

        if (!allowNotificationFallback) {
            return TriggerDispatchOutcome.BlockedOrInvalid("Background activity launch blocked on locked/background screen.")
        }
        postHeadsUpLaunchNotification(context, intent, displayTitle, displayBody)
        return TriggerDispatchOutcome.PostedNotificationFallback(displayTitle)
    }

    fun isDirectActivityLaunchEligible(context: Context): Boolean {
        if (context is Activity) return true
        val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        if (km?.isKeyguardLocked == true) return false
        return WakeWordVoiceService.isMainActivityInForeground ||
            WakeWordVoiceService.canAttemptBackgroundActivityLaunch()
    }

    fun postHeadsUpLaunchNotification(
        context: Context,
        targetIntent: Intent,
        title: String,
        body: String
    ) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                BAL_CHANNEL_ID,
                "Voice App & Link Triggers",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Tap to open apps or links triggered while the screen was locked or backgrounded."
            }
            nm.createNotificationChannel(ch)
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val pendingIntent = PendingIntent.getActivity(
            context,
            (title.hashCode() and 0x7FFF),
            targetIntent,
            flags
        )
        val notification = NotificationCompat.Builder(context, BAL_CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(body)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()
        runCatching {
            nm.notify(BAL_NOTIFICATION_BASE_ID + (title.hashCode() and 0xFF), notification)
        }.onFailure { err ->
            Log.w(TAG, "Notification fallback failed (permission/test env): ${err.message}")
        }
    }
}

/**
 * Central repository & matching engine for:
 * - Custom 3-Word Voice Gestures (confidence >= 0.70f or wake prefix, 1,500ms cooldown)
 * - AI Persona Wake Rules
 * - Wake-to-External-App Rules
 */
object VoiceStudioRouteEngine {
    const val MIN_ASR_CONFIDENCE_FLOOR = 0.70f
    const val POST_TRIGGER_COOLDOWN_MS = 1_500L

    private const val PREFS_NAME = "gemi_voice_studio_routes_v75"
    private const val KEY_THREE_WORD_ROUTES = "three_word_routes_json"
    private const val KEY_PERSONA_WAKE_RULES = "persona_wake_rules_json"
    private const val KEY_EXTERNAL_APP_RULES = "external_app_wake_rules_json"

    private val _threeWordRoutes = MutableStateFlow<List<VoiceStudioThreeWordRoute>>(emptyList())
    val threeWordRoutes: StateFlow<List<VoiceStudioThreeWordRoute>> = _threeWordRoutes.asStateFlow()

    private val _personaWakeRules = MutableStateFlow<List<AiPersonaWakeProfile>>(defaultPersonaRules())
    val personaWakeRules: StateFlow<List<AiPersonaWakeProfile>> = _personaWakeRules.asStateFlow()

    private val _externalAppWakeRules = MutableStateFlow<List<WakeToExternalAppRule>>(emptyList())
    val externalAppWakeRules: StateFlow<List<WakeToExternalAppRule>> = _externalAppWakeRules.asStateFlow()

    private val _lastTriggeredBanner = MutableStateFlow<String?>(null)
    val lastTriggeredBanner: StateFlow<String?> = _lastTriggeredBanner.asStateFlow()

    @Volatile
    private var lastTriggerElapsedMs: Long = -10_000L

    @Volatile
    var elapsedClockMs: () -> Long = { SystemClock.elapsedRealtime() }

    fun init(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.getString(KEY_THREE_WORD_ROUTES, null)?.let { raw ->
            _threeWordRoutes.value = decodeThreeWordRoutesJson(raw)
        }
        prefs.getString(KEY_PERSONA_WAKE_RULES, null)?.let { raw ->
            val decoded = decodePersonaRulesJson(raw)
            if (decoded.isNotEmpty()) {
                _personaWakeRules.value = decoded
            }
        }
        prefs.getString(KEY_EXTERNAL_APP_RULES, null)?.let { raw ->
            _externalAppWakeRules.value = decodeExternalAppRulesJson(raw)
        }
    }

    fun upsertThreeWordRoute(
        context: Context,
        candidate: VoiceStudioThreeWordRoute,
        activeWakeWords: Collection<String> = emptyList()
    ): Result<VoiceStudioThreeWordRoute> {
        val validation = ThreeWordGestureValidator.validate(
            rawPhrase = candidate.rawPhrase,
            existingRoutes = _threeWordRoutes.value,
            editingRouteId = candidate.id,
            activeWakeWords = activeWakeWords
        )
        if (!validation.isValid) {
            return Result.failure(IllegalArgumentException(validation.message ?: "Invalid 3-word gesture"))
        }
        if (candidate.targetType == VoiceStudioTargetType.HTTPS_WEBLINK &&
            !GemiDeepLinkRouter.isValidHttpsWeblink(candidate.httpsWeblink)
        ) {
            return Result.failure(IllegalArgumentException("Weblink must start with https:// and include a valid domain."))
        }
        val normalizedCandidate = candidate.copy(
            rawPhrase = candidate.rawPhrase.trim(),
            normalizedThreeWordPhrase = validation.normalizedPhrase,
            personaKey = if (candidate.targetType == VoiceStudioTargetType.AI_PERSONA_CHAT) {
                GemiDeepLinkRouter.sanitizeSlug(candidate.personaKey.ifBlank { candidate.personaName.ifBlank { candidate.label } })
                    ?: "custom_persona"
            } else candidate.personaKey,
            personaPitch = NeuralVoiceBounds.clampPitch(candidate.personaPitch),
            personaSpeechRate = NeuralVoiceBounds.clampSpeechRate(candidate.personaSpeechRate),
            httpsWeblink = candidate.httpsWeblink.trim(),
            appPackageName = candidate.appPackageName.trim(),
            customDeepLinkSlug = GemiDeepLinkRouter.sanitizeSlug(candidate.customDeepLinkSlug).orEmpty()
        )
        val updated = _threeWordRoutes.value.filterNot { it.id == normalizedCandidate.id } + normalizedCandidate
        _threeWordRoutes.value = updated
        persistThreeWordRoutes(context, updated)
        return Result.success(normalizedCandidate)
    }

    fun toggleThreeWordRouteEnabled(context: Context, id: String, enabled: Boolean) {
        val updated = _threeWordRoutes.value.map { if (it.id == id) it.copy(isEnabled = enabled) else it }
        _threeWordRoutes.value = updated
        persistThreeWordRoutes(context, updated)
    }

    fun deleteThreeWordRoute(context: Context, id: String) {
        val updated = _threeWordRoutes.value.filterNot { it.id == id }
        _threeWordRoutes.value = updated
        persistThreeWordRoutes(context, updated)
    }

    fun upsertPersonaWakeRule(context: Context, profile: AiPersonaWakeProfile): Result<AiPersonaWakeProfile> {
        val cleanWake = ThreeWordGestureValidator.normalize(profile.wakePhrase)
        if (cleanWake.isBlank() || profile.personaTitle.isBlank()) {
            return Result.failure(IllegalArgumentException("Wake phrase and Persona title cannot be blank."))
        }
        val safeKey = GemiDeepLinkRouter.sanitizeSlug(profile.personaKey.ifBlank { profile.personaTitle })
            ?: return Result.failure(IllegalArgumentException("Invalid persona key slug."))
        val sanitized = profile.copy(
            wakePhrase = profile.wakePhrase.trim(),
            personaKey = safeKey,
            personaTitle = profile.personaTitle.trim().take(60),
            systemInstruction = profile.systemInstruction.trim().take(2000),
            pitch = NeuralVoiceBounds.clampPitch(profile.pitch),
            speechRate = NeuralVoiceBounds.clampSpeechRate(profile.speechRate)
        )
        val updated = _personaWakeRules.value.filterNot { it.id == sanitized.id } + sanitized
        _personaWakeRules.value = updated
        persistPersonaRules(context, updated)
        return Result.success(sanitized)
    }

    fun deletePersonaWakeRule(context: Context, id: String) {
        val updated = _personaWakeRules.value.filterNot { it.id == id }
        _personaWakeRules.value = updated
        persistPersonaRules(context, updated)
    }

    fun upsertExternalAppRule(context: Context, rule: WakeToExternalAppRule): Result<WakeToExternalAppRule> {
        val cleanWake = ThreeWordGestureValidator.normalize(rule.wakePhrase)
        if (cleanWake.isBlank()) {
            return Result.failure(IllegalArgumentException("Wake phrase cannot be blank."))
        }
        if (rule.appTargetMode == ExternalAppTargetMode.MANUAL_PACKAGE && rule.packageName.isBlank()) {
            return Result.failure(IllegalArgumentException("Enter an Android package name."))
        }
        val cleaned = rule.copy(
            wakePhrase = rule.wakePhrase.trim(),
            displayLabel = rule.displayLabel.trim().ifBlank {
                if (rule.appTargetMode == ExternalAppTargetMode.MANUAL_PACKAGE) rule.packageName else rule.commonIntent.displayLabel
            },
            packageName = rule.packageName.trim(),
            shortcutUri = rule.shortcutUri.trim()
        )
        val updated = _externalAppWakeRules.value.filterNot { it.id == cleaned.id } + cleaned
        _externalAppWakeRules.value = updated
        persistExternalAppRules(context, updated)
        return Result.success(cleaned)
    }

    fun deleteExternalAppRule(context: Context, id: String) {
        val updated = _externalAppWakeRules.value.filterNot { it.id == id }
        _externalAppWakeRules.value = updated
        persistExternalAppRules(context, updated)
    }

    /**
     * Evaluates a transcript for any enabled custom 3-word gesture route, enforcing:
     * 1. Confidence >= 0.70f (when confidenceScore >= 0f is provided and no explicit wake prefix is present)
     * 2. 1,500ms post-trigger cooldown so duplicate ASR finals never double-fire.
     */
    fun matchThreeWordRoute(
        rawTranscript: String,
        confidenceScore: Float? = null,
        knownWakePrefixes: Collection<String> = emptyList(),
        consumeCooldown: Boolean = true
    ): ThreeWordMatchResult? {
        val normalized = ThreeWordGestureValidator.normalize(rawTranscript)
        if (normalized.isBlank()) return null

        val now = elapsedClockMs()
        if (lastTriggerElapsedMs >= 0L && (now - lastTriggerElapsedMs) < POST_TRIGGER_COOLDOWN_MS) {
            return null
        }

        val normalizedPrefixes = (knownWakePrefixes + WakeWordRoutingEngine.GENERIC_WAKE_PHRASES)
            .map { ThreeWordGestureValidator.normalize(it) }
            .filter { it.isNotBlank() }
            .distinct()
            .sortedByDescending { it.length }

        var stripped = normalized
        var hadWakePrefix = false
        for (prefix in normalizedPrefixes) {
            if (stripped == prefix) continue
            if (stripped.startsWith("$prefix ")) {
                stripped = stripped.removePrefix(prefix).trim()
                hadWakePrefix = true
                break
            }
        }

        if (confidenceScore != null && confidenceScore >= 0f && confidenceScore < MIN_ASR_CONFIDENCE_FLOOR && !hadWakePrefix) {
            return null
        }

        val matched = _threeWordRoutes.value
            .filter { it.isEnabled && it.normalizedThreeWordPhrase.isNotBlank() }
            .firstOrNull { route ->
                val target = route.normalizedThreeWordPhrase
                stripped == target ||
                    normalized == target ||
                    stripped.startsWith("$target ") ||
                    stripped.endsWith(" $target")
            } ?: return null

        if (consumeCooldown) {
            lastTriggerElapsedMs = now
            _lastTriggeredBanner.value = "3-Word Trigger: \"${matched.normalizedThreeWordPhrase}\" -> ${matched.label}"
        }
        return ThreeWordMatchResult(
            route = matched,
            confidence = confidenceScore ?: 1.0f,
            hadWakePrefix = hadWakePrefix
        )
    }

    fun matchPersonaWakePhrase(rawPhrase: String): AiPersonaWakeProfile? {
        val norm = ThreeWordGestureValidator.normalize(rawPhrase)
        if (norm.isBlank()) return null
        return _personaWakeRules.value.firstOrNull {
            it.isEnabled && ThreeWordGestureValidator.normalize(it.wakePhrase) == norm
        }
    }

    fun matchExternalAppWakePhrase(rawPhrase: String): WakeToExternalAppRule? {
        val norm = ThreeWordGestureValidator.normalize(rawPhrase)
        if (norm.isBlank()) return null
        return _externalAppWakeRules.value.firstOrNull { rule ->
            if (!rule.isEnabled) return@firstOrNull false
            val target = ThreeWordGestureValidator.normalize(rule.wakePhrase)
            target.isNotBlank() && (norm == target || norm.startsWith("$target ") || norm.endsWith(" $target"))
        }
    }

    fun findPersonaByKey(personaKey: String): AiPersonaWakeProfile? {
        val slug = GemiDeepLinkRouter.sanitizeSlug(personaKey) ?: return null
        return _personaWakeRules.value.firstOrNull { it.personaKey.equals(slug, ignoreCase = true) }
    }

    fun resetCooldownAndStateForTest() {
        lastTriggerElapsedMs = -10_000L
        _lastTriggeredBanner.value = null
        _threeWordRoutes.value = emptyList()
        _personaWakeRules.value = defaultPersonaRules()
        _externalAppWakeRules.value = emptyList()
    }

    private fun defaultPersonaRules(): List<AiPersonaWakeProfile> = listOf(
        AiPersonaWakeProfile(
            id = "persona_code_architect",
            wakePhrase = "hey code architect",
            personaKey = "code_architect",
            personaTitle = "Code Architect",
            systemInstruction = "Act as an expert Android Kotlin & Jetpack Compose systems architect. Keep answers concise, production-grade, and verifiable.",
            orionVoicePersona = "Charon",
            timbrePreset = NeuralVoiceTimbrePreset.CRISP_ANALYST,
            pitch = 0.96f,
            speechRate = 1.08f
        ),
        AiPersonaWakeProfile(
            id = "persona_field_brief",
            wakePhrase = "hey field brief",
            personaKey = "field_brief",
            personaTitle = "Field Brief",
            systemInstruction = "Provide ultra-scannable voice-first executive briefings tailored for hands-free mobile and tablet review.",
            orionVoicePersona = "Aoede",
            timbrePreset = NeuralVoiceTimbrePreset.WARM_NARRATOR,
            pitch = 1.02f,
            speechRate = 1.00f
        )
    )

    private fun persistThreeWordRoutes(context: Context, list: List<VoiceStudioThreeWordRoute>) {
        val arr = JSONArray()
        list.forEach { r ->
            arr.put(
                JSONObject().apply {
                    put("id", r.id)
                    put("rawPhrase", r.rawPhrase)
                    put("normalizedThreeWordPhrase", r.normalizedThreeWordPhrase)
                    put("label", r.label)
                    put("targetType", r.targetType.name)
                    if (r.targetChatId != null) put("targetChatId", r.targetChatId)
                    put("targetChatTitle", r.targetChatTitle)
                    if (r.targetTurnId != null) put("targetTurnId", r.targetTurnId)
                    put("targetTurnSnippet", r.targetTurnSnippet)
                    put("personaKey", r.personaKey)
                    put("personaName", r.personaName)
                    put("personaSystemPrompt", r.personaSystemPrompt)
                    put("personaVoiceName", r.personaVoiceName)
                    put("personaPitch", r.personaPitch.toDouble())
                    put("personaSpeechRate", r.personaSpeechRate.toDouble())
                    put("httpsWeblink", r.httpsWeblink)
                    put("appTargetMode", r.appTargetMode.name)
                    put("appCommonIntent", r.appCommonIntent.name)
                    put("appPackageName", r.appPackageName)
                    put("appShortcutUri", r.appShortcutUri)
                    put("customDeepLinkSlug", r.customDeepLinkSlug)
                    put("isEnabled", r.isEnabled)
                    put("createdAtMs", r.createdAtMs)
                }
            )
        }
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_THREE_WORD_ROUTES, arr.toString()).apply()
    }

    private fun decodeThreeWordRoutesJson(raw: String): List<VoiceStudioThreeWordRoute> = runCatching {
        val arr = JSONArray(raw)
        buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val targetType = VoiceStudioTargetType.entries.firstOrNull {
                    it.name == o.optString("targetType")
                } ?: VoiceStudioTargetType.SAVED_CHAT_THREAD
                val appMode = ExternalAppTargetMode.entries.firstOrNull {
                    it.name == o.optString("appTargetMode")
                } ?: ExternalAppTargetMode.COMMON_INTENT
                val commonPreset = CommonAppIntentPreset.entries.firstOrNull {
                    it.name == o.optString("appCommonIntent")
                } ?: CommonAppIntentPreset.BROWSER
                add(
                    VoiceStudioThreeWordRoute(
                        id = o.optString("id", UUID.randomUUID().toString()),
                        rawPhrase = o.optString("rawPhrase"),
                        normalizedThreeWordPhrase = o.optString("normalizedThreeWordPhrase"),
                        label = o.optString("label"),
                        targetType = targetType,
                        targetChatId = if (o.has("targetChatId")) o.optLong("targetChatId") else null,
                        targetChatTitle = o.optString("targetChatTitle"),
                        targetTurnId = if (o.has("targetTurnId")) o.optLong("targetTurnId") else null,
                        targetTurnSnippet = o.optString("targetTurnSnippet"),
                        personaKey = o.optString("personaKey"),
                        personaName = o.optString("personaName"),
                        personaSystemPrompt = o.optString("personaSystemPrompt"),
                        personaVoiceName = o.optString("personaVoiceName", "Fenrir"),
                        personaPitch = o.optDouble("personaPitch", 1.0).toFloat(),
                        personaSpeechRate = o.optDouble("personaSpeechRate", 1.0).toFloat(),
                        httpsWeblink = o.optString("httpsWeblink"),
                        appTargetMode = appMode,
                        appCommonIntent = commonPreset,
                        appPackageName = o.optString("appPackageName"),
                        appShortcutUri = o.optString("appShortcutUri"),
                        customDeepLinkSlug = o.optString("customDeepLinkSlug"),
                        isEnabled = o.optBoolean("isEnabled", true),
                        createdAtMs = o.optLong("createdAtMs", System.currentTimeMillis())
                    )
                )
            }
        }
    }.getOrDefault(emptyList())

    private fun persistPersonaRules(context: Context, list: List<AiPersonaWakeProfile>) {
        val arr = JSONArray()
        list.forEach { p ->
            arr.put(
                JSONObject().apply {
                    put("id", p.id)
                    put("wakePhrase", p.wakePhrase)
                    put("personaKey", p.personaKey)
                    put("personaTitle", p.personaTitle)
                    put("systemInstruction", p.systemInstruction)
                    put("orionVoicePersona", p.orionVoicePersona)
                    put("timbrePreset", p.timbrePreset.name)
                    put("pitch", p.pitch.toDouble())
                    put("speechRate", p.speechRate.toDouble())
                    put("isEnabled", p.isEnabled)
                }
            )
        }
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_PERSONA_WAKE_RULES, arr.toString()).apply()
    }

    private fun decodePersonaRulesJson(raw: String): List<AiPersonaWakeProfile> = runCatching {
        val arr = JSONArray(raw)
        buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val preset = NeuralVoiceTimbrePreset.entries.firstOrNull {
                    it.name == o.optString("timbrePreset")
                } ?: NeuralVoiceTimbrePreset.STUDIO_NEUTRAL
                add(
                    AiPersonaWakeProfile(
                        id = o.optString("id", UUID.randomUUID().toString()),
                        wakePhrase = o.optString("wakePhrase"),
                        personaKey = o.optString("personaKey"),
                        personaTitle = o.optString("personaTitle"),
                        systemInstruction = o.optString("systemInstruction"),
                        orionVoicePersona = o.optString("orionVoicePersona", "Fenrir"),
                        timbrePreset = preset,
                        pitch = o.optDouble("pitch", 1.0).toFloat(),
                        speechRate = o.optDouble("speechRate", 1.0).toFloat(),
                        isEnabled = o.optBoolean("isEnabled", true)
                    )
                )
            }
        }
    }.getOrDefault(emptyList())

    private fun persistExternalAppRules(context: Context, list: List<WakeToExternalAppRule>) {
        val arr = JSONArray()
        list.forEach { r ->
            arr.put(
                JSONObject().apply {
                    put("id", r.id)
                    put("wakePhrase", r.wakePhrase)
                    put("displayLabel", r.displayLabel)
                    put("appTargetMode", r.appTargetMode.name)
                    put("commonIntent", r.commonIntent.name)
                    put("packageName", r.packageName)
                    put("shortcutUri", r.shortcutUri)
                    put("isEnabled", r.isEnabled)
                }
            )
        }
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_EXTERNAL_APP_RULES, arr.toString()).apply()
    }

    private fun decodeExternalAppRulesJson(raw: String): List<WakeToExternalAppRule> = runCatching {
        val arr = JSONArray(raw)
        buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val mode = ExternalAppTargetMode.entries.firstOrNull {
                    it.name == o.optString("appTargetMode")
                } ?: ExternalAppTargetMode.COMMON_INTENT
                val common = CommonAppIntentPreset.entries.firstOrNull {
                    it.name == o.optString("commonIntent")
                } ?: CommonAppIntentPreset.MUSIC_PLAYER
                add(
                    WakeToExternalAppRule(
                        id = o.optString("id", UUID.randomUUID().toString()),
                        wakePhrase = o.optString("wakePhrase"),
                        displayLabel = o.optString("displayLabel"),
                        appTargetMode = mode,
                        commonIntent = common,
                        packageName = o.optString("packageName"),
                        shortcutUri = o.optString("shortcutUri"),
                        isEnabled = o.optBoolean("isEnabled", true)
                    )
                )
            }
        }
    }.getOrDefault(emptyList())
}
