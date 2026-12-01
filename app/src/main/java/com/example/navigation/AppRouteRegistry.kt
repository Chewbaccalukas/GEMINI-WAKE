package com.example.navigation

import com.example.AppRoutes
import com.example.Screen
import com.example.voice.KeywordAppFunction
import com.example.voice.VoiceScreenDestination

/**
 * Pure, deterministic navigation back-stack model that replaces ad-hoc
 * `previousScreenBefore*` fields with a single deduplicated stack.
 */
data class NavigationBackStackState(
    val entries: List<Screen> = listOf(Screen.Home)
) {
    val current: Screen
        get() = entries.lastOrNull() ?: Screen.Home

    val canPop: Boolean
        get() = entries.size > 1 || current !is Screen.Home

    fun navigateTo(target: Screen): NavigationBackStackState {
        val currentScreen = current
        if (currentScreen == target) return this

        if (target is Screen.Home) {
            return NavigationBackStackState(listOf(Screen.Home))
        }

        // Navigating to a specific Chat while already on Home keeps [Home, Chat(id)].
        // Switching directly between chats keeps a clean [Home, Chat(newId)] root stack
        // unless pushed from History/Bookmarks, avoiding stale chat loops on back press.
        if (target is Screen.Chat && currentScreen is Screen.Chat) {
            val trimmed = entries.dropLastWhile { it is Screen.Chat }
            return NavigationBackStackState(
                if (trimmed.isEmpty()) listOf(Screen.Home, target) else trimmed + target
            )
        }

        val updated = entries.toMutableList()
        val existingIdx = updated.indexOfFirst { it == target }
        if (existingIdx >= 0 && existingIdx == updated.lastIndex - 1) {
            // Re-selecting the immediate parent behaves like a clean step up rather than creating an A -> B -> A loop.
            return NavigationBackStackState(updated.subList(0, existingIdx + 1).toList())
        }
        updated.add(target)
        val bounded = if (updated.size > MAX_STACK_DEPTH) {
            listOf(Screen.Home) + updated.takeLast(MAX_STACK_DEPTH - 1)
        } else {
            updated
        }
        return NavigationBackStackState(bounded)
    }

    fun popBackStack(
        activeChatId: Long? = null,
        fallbackScreen: Screen = Screen.Home
    ): Pair<NavigationBackStackState, Screen> {
        if (entries.size <= 1) {
            val resolvedFallback = if (current is Screen.Home) {
                Screen.Home
            } else {
                fallbackScreen
            }
            return NavigationBackStackState(listOf(resolvedFallback)) to resolvedFallback
        }
        val popped = entries.dropLast(1)
        val destination = popped.lastOrNull()
            ?: activeChatId?.takeIf { it > 0L }?.let { Screen.Chat(it) }
            ?: Screen.Home
        return NavigationBackStackState(popped) to destination
    }

    fun resetToHome(): NavigationBackStackState = NavigationBackStackState(listOf(Screen.Home))

    companion object {
        const val MAX_STACK_DEPTH = 24
    }
}

/**
 * Canonical routing registry unifying [Screen], [AppRoutes], [VoiceScreenDestination],
 * Keyword Dictionary route hints, automatic wake-jump suppression, floating overlay
 * visibility, and adaptive NavigationRail eligibility.
 */
object AppRouteRegistry {

    const val ROUTE_ANALYTICS_DASHBOARD = "analytics_dashboard"
    const val ROUTE_ANALYTICS_DASHBOARD_ALT = "analytics"
    const val ROUTE_SETTINGS_ANALYTICS = "settings/analytics"

    fun allowsAutomaticWakeChatJump(screen: Screen): Boolean = when (screen) {
        is Screen.Home,
        is Screen.Chat -> true
        is Screen.History,
        is Screen.VoiceInteractionHistory,
        is Screen.Settings,
        is Screen.WakeWordSettings,
        is Screen.WakeWordCalibration,
        is Screen.VoiceBookmarksSettings,
        is Screen.NeuralVoicesSettings,
        is Screen.CustomDictationSettings,
        is Screen.WakeWordStudio,
        is Screen.DiagnosticLog,
        is Screen.HiddenSyncDiagnostics,
        is Screen.CloudBackupVault,
        is Screen.TasksWindow,
        is Screen.RedditPostStudio,
        is Screen.RedditWatchedPosts,
        is Screen.HapticManager,
        is Screen.GeneralHapticElements,
        is Screen.AdaptiveHapticCalibration,
        is Screen.AnalyticsDashboard -> false
    }

    fun showsFloatingWakeOverlay(screen: Screen): Boolean = when (screen) {
        is Screen.Home,
        is Screen.History,
        is Screen.VoiceInteractionHistory -> true
        is Screen.Chat,
        is Screen.Settings,
        is Screen.WakeWordSettings,
        is Screen.WakeWordCalibration,
        is Screen.VoiceBookmarksSettings,
        is Screen.NeuralVoicesSettings,
        is Screen.CustomDictationSettings,
        is Screen.WakeWordStudio,
        is Screen.DiagnosticLog,
        is Screen.HiddenSyncDiagnostics,
        is Screen.CloudBackupVault,
        is Screen.TasksWindow,
        is Screen.RedditPostStudio,
        is Screen.RedditWatchedPosts,
        is Screen.HapticManager,
        is Screen.GeneralHapticElements,
        is Screen.AdaptiveHapticCalibration,
        is Screen.AnalyticsDashboard -> false
    }

    fun isTopLevelDestinationForRail(screen: Screen): Boolean = when (screen) {
        is Screen.Home,
        is Screen.Chat,
        is Screen.AnalyticsDashboard,
        is Screen.WakeWordSettings,
        is Screen.Settings,
        is Screen.History,
        is Screen.VoiceInteractionHistory -> true
        else -> false
    }

    fun canonicalRouteFor(screen: Screen): String = when (screen) {
        is Screen.Home -> AppRoutes.HOME
        is Screen.History -> AppRoutes.HISTORY
        is Screen.VoiceInteractionHistory -> AppRoutes.VOICE_INTERACTION_HISTORY
        is Screen.Settings -> AppRoutes.SETTINGS
        is Screen.WakeWordSettings -> AppRoutes.WAKE_WORD_SETTINGS
        is Screen.WakeWordCalibration -> AppRoutes.WAKE_WORD_CALIBRATION
        is Screen.VoiceBookmarksSettings -> AppRoutes.VOICE_BOOKMARKS
        is Screen.NeuralVoicesSettings -> AppRoutes.NEURAL_VOICES_SETTINGS
        is Screen.CustomDictationSettings -> AppRoutes.CUSTOM_DICTATION_SETTINGS
        is Screen.WakeWordStudio -> AppRoutes.STUDIO
        is Screen.DiagnosticLog -> AppRoutes.DIAGNOSTICS
        is Screen.HiddenSyncDiagnostics -> AppRoutes.HIDDEN_SYNC_DIAGNOSTICS
        is Screen.CloudBackupVault -> AppRoutes.CLOUD_VAULT
        is Screen.TasksWindow -> AppRoutes.TASKS
        is Screen.RedditPostStudio -> AppRoutes.REDDIT_STUDIO
        is Screen.RedditWatchedPosts -> AppRoutes.REDDIT_WATCHER
        is Screen.HapticManager -> AppRoutes.HAPTIC_MANAGER
        is Screen.GeneralHapticElements -> AppRoutes.GENERAL_HAPTIC_ELEMENTS
        is Screen.AdaptiveHapticCalibration -> AppRoutes.ADAPTIVE_HAPTIC_CALIBRATION
        is Screen.AnalyticsDashboard -> ROUTE_ANALYTICS_DASHBOARD
        is Screen.Chat -> "${AppRoutes.CHAT_PREFIX}${screen.chatId}"
    }

    fun screenForVoiceDestination(
        destination: VoiceScreenDestination,
        activeChatId: Long?
    ): Screen = when (destination) {
        VoiceScreenDestination.HOME -> Screen.Home
        VoiceScreenDestination.CHAT -> {
            val id = activeChatId?.takeIf { it > 0L }
            if (id != null) Screen.Chat(id) else Screen.Home
        }
        VoiceScreenDestination.HISTORY -> Screen.History
        VoiceScreenDestination.SETTINGS -> Screen.Settings
        VoiceScreenDestination.SETTINGS_DIAGNOSTICS -> Screen.Settings
        VoiceScreenDestination.SETTINGS_KEYWORD_DICTIONARY -> Screen.Settings
        VoiceScreenDestination.STUDIO -> Screen.WakeWordStudio
        VoiceScreenDestination.DIAGNOSTICS -> Screen.DiagnosticLog
        VoiceScreenDestination.REDDIT_STUDIO -> Screen.RedditPostStudio
        VoiceScreenDestination.REDDIT_WATCHER -> Screen.RedditWatchedPosts
        VoiceScreenDestination.ANALYTICS_DASHBOARD -> Screen.AnalyticsDashboard
        VoiceScreenDestination.HAPTIC_MANAGER -> Screen.HapticManager
        VoiceScreenDestination.WAKE_WORD_SETTINGS -> Screen.WakeWordSettings
        VoiceScreenDestination.NEURAL_VOICES -> Screen.NeuralVoicesSettings
    }

    fun resolveRouteToScreen(
        rawRoute: String?,
        activeChatId: Long? = null
    ): Screen? {
        val clean = rawRoute?.trim()?.lowercase() ?: return null
        if (clean.isEmpty()) return null
        return when {
            clean == AppRoutes.HOME -> Screen.Home
            clean == AppRoutes.HISTORY -> Screen.History
            clean == AppRoutes.VOICE_INTERACTION_HISTORY -> Screen.VoiceInteractionHistory
            clean == AppRoutes.SETTINGS -> Screen.Settings
            clean == AppRoutes.SETTINGS_DIAGNOSTICS -> Screen.Settings
            clean == AppRoutes.SETTINGS_VOICE_HISTORY -> Screen.Settings
            clean == AppRoutes.SETTINGS_KEYWORD_DICTIONARY || clean == AppRoutes.SETTINGS_KEYWORD_DICTIONARY_ALT -> Screen.Settings
            clean == AppRoutes.WAKE_WORD_SETTINGS || clean == AppRoutes.WAKE_WORD_SETTINGS_ALT -> Screen.WakeWordSettings
            clean == AppRoutes.WAKE_WORD_CALIBRATION || clean == AppRoutes.WAKE_WORD_CALIBRATION_ALT -> Screen.WakeWordCalibration
            clean == AppRoutes.VOICE_BOOKMARKS || clean == AppRoutes.VOICE_BOOKMARKS_ALT -> Screen.VoiceBookmarksSettings
            clean == AppRoutes.NEURAL_VOICES_SETTINGS || clean == AppRoutes.NEURAL_VOICES_SETTINGS_ALT -> Screen.NeuralVoicesSettings
            clean == AppRoutes.CUSTOM_DICTATION_SETTINGS || clean == AppRoutes.CUSTOM_DICTATION_SETTINGS_ALT -> Screen.CustomDictationSettings
            clean == AppRoutes.STUDIO -> Screen.WakeWordStudio
            clean == AppRoutes.DIAGNOSTICS -> Screen.DiagnosticLog
            clean == AppRoutes.HIDDEN_SYNC_DIAGNOSTICS -> Screen.HiddenSyncDiagnostics
            clean == AppRoutes.CLOUD_VAULT -> Screen.CloudBackupVault
            clean == AppRoutes.TASKS -> Screen.TasksWindow
            clean == AppRoutes.REDDIT_STUDIO -> Screen.RedditPostStudio
            clean == AppRoutes.REDDIT_WATCHER -> Screen.RedditWatchedPosts
            clean == AppRoutes.HAPTIC_MANAGER || clean == AppRoutes.HAPTIC_MANAGER_ALT -> Screen.HapticManager
            clean == AppRoutes.GENERAL_HAPTIC_ELEMENTS -> Screen.GeneralHapticElements
            clean == AppRoutes.ADAPTIVE_HAPTIC_CALIBRATION || clean == AppRoutes.ADAPTIVE_HAPTIC_CALIBRATION_ALT ->
                Screen.AdaptiveHapticCalibration
            clean == ROUTE_ANALYTICS_DASHBOARD || clean == ROUTE_ANALYTICS_DASHBOARD_ALT || clean == ROUTE_SETTINGS_ANALYTICS ->
                Screen.AnalyticsDashboard
            clean == AppRoutes.CHAT -> {
                val id = activeChatId?.takeIf { it > 0L }
                if (id != null) Screen.Chat(id) else null
            }
            clean.startsWith(AppRoutes.CHAT_PREFIX) -> {
                val chatId = clean.removePrefix(AppRoutes.CHAT_PREFIX).toLongOrNull()
                if (chatId != null && chatId > 0L) Screen.Chat(chatId) else null
            }
            clean == KeywordAppFunction.OPEN_HISTORY.routeHint -> Screen.History
            clean == KeywordAppFunction.OPEN_SETTINGS.routeHint -> Screen.Settings
            clean == KeywordAppFunction.OPEN_WAKE_SETTINGS.routeHint -> Screen.WakeWordSettings
            clean == KeywordAppFunction.OPEN_VOICE_DIAGNOSTICS.routeHint -> Screen.Settings
            clean == KeywordAppFunction.OPEN_TASKS.routeHint -> Screen.TasksWindow
            clean == KeywordAppFunction.OPEN_ANALYTICS.routeHint -> Screen.AnalyticsDashboard
            else -> null
        }
    }
}
