package com.example.util

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.browser.customtabs.CustomTabColorSchemeParams
import androidx.browser.customtabs.CustomTabsClient
import androidx.browser.customtabs.CustomTabsIntent
import androidx.browser.customtabs.CustomTabsService
import androidx.browser.customtabs.CustomTabsServiceConnection
import androidx.browser.customtabs.CustomTabsSession
import com.example.coupler.ChromeBridgeSocketManager
import com.example.ui.theme.AppColorPalette
import com.example.ui.theme.AppTheme
import com.example.ui.theme.resolveCustomTabsToolbarColorArgb
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class InAppWebViewRequest(
    val url: String,
    val title: String? = null,
    val initialBookmarksOpen: Boolean = false,
    val requestedAtMs: Long = System.currentTimeMillis()
)

enum class InAppBrowserLaunchMode {
    CUSTOM_TABS,
    WEBVIEW_FALLBACK,
    REJECTED
}

/**
 * In-app browser launcher that pre-warms and routes external links through Android Chrome Custom
 * Tabs ([CustomTabsIntent]) matched to the active Cyber-AMOLED / Material 3 palette
 * (`#0B1F16` / `#0A1324`) for instant, jank-free viewing without freezing the main process,
 * falling back automatically to the hardware-accelerated embedded Compose `WebView` modal sheet
 * when no external Custom Tabs provider is installed or embedded inspection is explicitly requested.
 *
 * Strictly preserves background [com.example.voice.WakeWordVoiceService] and
 * [ChromeBridgeSocketManager] operation and never triggers self-intent loops back into `MainActivity`.
 */
object InAppBrowserLauncher {

    private const val TAG = "InAppBrowserLauncher"

    private val _fallbackWebViewRequest = MutableStateFlow<InAppWebViewRequest?>(null)
    val fallbackWebViewRequest: StateFlow<InAppWebViewRequest?> = _fallbackWebViewRequest.asStateFlow()

    @Volatile
    private var customTabsClient: CustomTabsClient? = null

    @Volatile
    private var customTabsSession: CustomTabsSession? = null

    @Volatile
    private var customTabsConnection: CustomTabsServiceConnection? = null

    @Volatile
    private var boundCustomTabsPackage: String? = null

    @Volatile
    private var pendingPrefetchUrl: String? = null

    val isCustomTabsWarmedUp: Boolean
        get() = customTabsClient != null && customTabsSession != null

    /**
     * Binds and pre-warms the preferred Chrome Custom Tabs service so external links open
     * instantaneously without main-process WebView cold-start stalls.
     */
    fun warmUpCustomTabs(context: Context, prefetchUrl: String? = null): Boolean {
        val appCtx = context.applicationContext ?: context
        val normalizedPrefetch = prefetchUrl?.let { normalizeHttpUrlOrNull(it) }
        if (normalizedPrefetch != null) {
            pendingPrefetchUrl = normalizedPrefetch
        }
        customTabsSession?.let { activeSession ->
            if (normalizedPrefetch != null) {
                runCatching { activeSession.mayLaunchUrl(Uri.parse(normalizedPrefetch), null, null) }
            }
            return true
        }
        val pkg = resolveCustomTabsPackage(appCtx) ?: return false
        if (customTabsConnection != null && boundCustomTabsPackage == pkg) {
            return true
        }
        val connection = object : SafeCustomTabsServiceConnection() {
            override fun onSafeConnected(name: ComponentName, client: CustomTabsClient) {
                customTabsClient = client
                runCatching { client.warmup(0L) }
                val session = runCatching { client.newSession(null) }.getOrNull()
                customTabsSession = session
                val queuedUrl = pendingPrefetchUrl
                if (session != null && !queuedUrl.isNullOrBlank()) {
                    runCatching { session.mayLaunchUrl(Uri.parse(queuedUrl), null, null) }
                }
            }

            override fun onSafeDisconnected() {
                customTabsClient = null
                customTabsSession = null
                customTabsConnection = null
                boundCustomTabsPackage = null
            }
        }
        return runCatching {
            val bound = CustomTabsClient.bindCustomTabsService(appCtx, pkg, connection)
            if (bound) {
                customTabsConnection = connection
                boundCustomTabsPackage = pkg
            }
            bound
        }.getOrElse { e ->
            Log.d(TAG, "CustomTabs pre-warm skipped: ${e.message}")
            false
        }
    }

    /**
     * Hints the warmed Chrome Custom Tabs session to prerender/prefetch [rawUrl] in the background.
     */
    fun prefetchUrl(context: Context, rawUrl: String): Boolean {
        val normalized = normalizeHttpUrlOrNull(rawUrl) ?: return false
        val session = customTabsSession
        if (session != null) {
            return runCatching { session.mayLaunchUrl(Uri.parse(normalized), null, null) }.getOrDefault(false)
        }
        return warmUpCustomTabs(context, prefetchUrl = normalized)
    }

    /**
     * Unbinds any active Chrome Custom Tabs service connection cleanly on Activity stop/teardown.
     */
    fun unbindCustomTabsService(context: Context) {
        val appCtx = context.applicationContext ?: context
        val conn = customTabsConnection
        customTabsConnection = null
        boundCustomTabsPackage = null
        customTabsClient = null
        customTabsSession = null
        if (conn != null) {
            runCatching { appCtx.unbindService(conn) }
        }
    }

    fun normalizeHttpUrlOrNull(rawUrl: String): String? {
        val trimmed = rawUrl.trim()
        if (trimmed.isBlank()) return null
        val candidate = if (
            trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            trimmed
        } else if (WebLinkHistoryManager.isDirectUrlOrDomain(trimmed)) {
            WebLinkHistoryManager.normalizeDirectUrl(trimmed)
        } else {
            return null
        }
        val parsed = runCatching { Uri.parse(candidate) }.getOrNull() ?: return null
        val scheme = parsed.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        if (parsed.host.isNullOrBlank()) return null
        return candidate
    }

    /**
     * Resolves a valid external Custom Tabs service provider package on Android 11-16 (`SM-N981U` /
     * Lenovo IdeaTab Gen 2), explicitly excluding this application package to prevent self-intent loops.
     */
    fun resolveCustomTabsPackage(context: Context): String? {
        val pm = context.packageManager
        val selfPkg = context.packageName
        val serviceIntent = Intent(CustomTabsService.ACTION_CUSTOM_TABS_CONNECTION)
        val services = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentServices(serviceIntent, PackageManager.ResolveInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentServices(serviceIntent, 0)
        }
        val candidatePackages = services
            .mapNotNull { it.serviceInfo?.packageName }
            .filter { it.isNotBlank() && it != selfPkg }
            .distinct()

        if (candidatePackages.isNotEmpty()) {
            val preferredOrder = listOf(
                "com.android.chrome",
                "com.chrome.beta",
                "com.chrome.dev",
                "com.sec.android.app.sbrowser",
                "org.mozilla.firefox",
                "com.microsoft.emmx"
            )
            val preferred = preferredOrder.firstOrNull { candidatePackages.contains(it) }
            if (preferred != null) return preferred
            return candidatePackages.first()
        }

        val fallback = runCatching {
            CustomTabsClient.getPackageName(context, null)
        }.getOrNull()
        return fallback?.takeIf { it.isNotBlank() && it != selfPkg }
    }

    fun resolveEffectiveDarkTheme(context: Context): Boolean {
        return when (AppSettingsManager.getGlobalAppTheme(context)) {
            AppTheme.DARK -> true
            AppTheme.LIGHT -> false
            AppTheme.SYSTEM -> {
                val nightModeFlags = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
                nightModeFlags == Configuration.UI_MODE_NIGHT_YES
            }
        }
    }

    fun buildCustomTabsIntent(
        context: Context,
        palette: AppColorPalette = AppSettingsManager.appColorPalette.value,
        darkTheme: Boolean = resolveEffectiveDarkTheme(context)
    ): CustomTabsIntent {
        val toolbarColor = resolveCustomTabsToolbarColorArgb(palette = palette, darkTheme = darkTheme)
        val colorSchemeParams = CustomTabColorSchemeParams.Builder()
            .setToolbarColor(toolbarColor)
            .setNavigationBarColor(toolbarColor)
            .setSecondaryToolbarColor(toolbarColor)
            .build()

        val builder = customTabsSession?.let { CustomTabsIntent.Builder(it) } ?: CustomTabsIntent.Builder()
        return builder
            .setDefaultColorSchemeParams(colorSchemeParams)
            .setColorScheme(
                if (darkTheme) CustomTabsIntent.COLOR_SCHEME_DARK else CustomTabsIntent.COLOR_SCHEME_LIGHT
            )
            .setShowTitle(true)
            .setUrlBarHidingEnabled(true)
            .setShareState(CustomTabsIntent.SHARE_STATE_ON)
            .setStartAnimations(context, android.R.anim.slide_in_left, android.R.anim.slide_out_right)
            .setExitAnimations(context, android.R.anim.slide_in_left, android.R.anim.slide_out_right)
            .build()
    }

    /**
     * Records [rawUrl] in link history if [recordHistoryAndBridge] is `true`, stages it in
     * [ChromeBridgeSocketManager], and opens it via pre-warmed Android Chrome Custom Tabs
     * ([CustomTabsIntent]) when a non-self Custom Tabs provider is available and
     * [preferEmbeddedWebView] / [initialBookmarksOpen] is `false`.
     *
     * Automatically falls back to the hardware-accelerated embedded Compose `WebView` modal sheet
     * when no Custom Tabs provider is installed or embedded page inspection is explicitly requested.
     */
    fun openUrl(
        context: Context,
        rawUrl: String,
        title: String? = null,
        chatTitle: String? = null,
        recordHistoryAndBridge: Boolean = false,
        initialBookmarksOpen: Boolean = false,
        preferEmbeddedWebView: Boolean = false
    ): InAppBrowserLaunchMode {
        val normalizedUrl = normalizeHttpUrlOrNull(rawUrl) ?: return InAppBrowserLaunchMode.REJECTED

        if (recordHistoryAndBridge) {
            runCatching {
                WebLinkHistoryManager(context).recordChatLink(
                    rawUrl = normalizedUrl,
                    label = title,
                    chatTitle = chatTitle
                )
            }
        }
        runCatching {
            ChromeBridgeSocketManager.stageUrlPayload(context, normalizedUrl)
        }

        val resolvedTitle = title?.takeIf { it.isNotBlank() } ?: WebLinkHistoryManager.extractDomain(normalizedUrl)
        InAppBrowserBridge.updatePageMetadata(url = normalizedUrl, title = resolvedTitle)

        if (!preferEmbeddedWebView && !initialBookmarksOpen) {
            val customTabsPkg = resolveCustomTabsPackage(context)
            if (!customTabsPkg.isNullOrBlank()) {
                val launchedCustomTabs = runCatching {
                    val customTabsIntent = buildCustomTabsIntent(context)
                    customTabsIntent.intent.setPackage(customTabsPkg)
                    if (context !is Activity) {
                        customTabsIntent.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    customTabsIntent.launchUrl(context, Uri.parse(normalizedUrl))
                    true
                }.getOrDefault(false)
                if (launchedCustomTabs) {
                    return InAppBrowserLaunchMode.CUSTOM_TABS
                }
            }
        }

        _fallbackWebViewRequest.value = InAppWebViewRequest(
            url = normalizedUrl,
            title = resolvedTitle,
            initialBookmarksOpen = initialBookmarksOpen
        )
        return InAppBrowserLaunchMode.WEBVIEW_FALLBACK
    }

    /**
     * Explicitly opens [rawUrl] in an external browser / Custom Tabs browser when the user taps
     * "Open in external browser" inside the embedded WebView toolbar.
     */
    fun openExternally(context: Context, rawUrl: String): Boolean {
        val normalizedUrl = normalizeHttpUrlOrNull(rawUrl) ?: return false
        val customTabsPkg = resolveCustomTabsPackage(context)
        if (!customTabsPkg.isNullOrBlank()) {
            val launchedCustomTab = runCatching {
                val customTabsIntent = buildCustomTabsIntent(context)
                customTabsIntent.intent.setPackage(customTabsPkg)
                if (context !is Activity) {
                    customTabsIntent.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                customTabsIntent.launchUrl(context, Uri.parse(normalizedUrl))
                true
            }.getOrDefault(false)
            if (launchedCustomTab) return true
        }
        return runCatching {
            val viewIntent = Intent(Intent.ACTION_VIEW, Uri.parse(normalizedUrl)).apply {
                if (context !is Activity) {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            context.startActivity(viewIntent)
            true
        }.getOrDefault(false)
    }

    fun dismissFallbackWebView() {
        _fallbackWebViewRequest.value = null
        InAppBrowserBridge.detachWebView(null)
    }
}
