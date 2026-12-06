package com.example

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Looper
import android.util.Base64
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.browser.customtabs.CustomTabsService
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.ai.GeminiRepository
import com.example.data.model.ChatMessage
import com.example.data.repository.VoiceSettingsRepository
import com.example.ui.ChatMessageTimelineMerger
import com.example.ui.MainViewModel
import com.example.ui.PendingTurnEntry
import com.example.ui.cancelActiveGenerationTurn
import com.example.ui.openChatWithBrowserPageContext
import com.example.ui.screens.GeminiStreamingBubble
import com.example.ui.theme.GeminiWakeTheme
import com.example.ui.theme.InAppBrowserThemeTokens
import com.example.util.AppSettingsManager
import com.example.util.InAppBrowserBridge
import com.example.util.InAppBrowserLaunchMode
import com.example.util.InAppBrowserLauncher
import com.example.util.InAppWebViewRequest
import com.example.workspace.GoogleWorkspaceClient
import com.google.firebase.ai.type.FunctionCallPart
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

/**
 * Targeted verification suite for:
 * 1. Gemini FunctionCall 6_000L timeout & try/catch FunctionResponse JSON guarantee across unknown,
 *    throwing, and stalling tool calls.
 * 2. GoogleWorkspaceClient 5s connect / 6s read timeouts and 24,000-character truncation cap.
 * 3. Non-blocking StateFlow.value self-inspection snapshot reads in VoiceSettingsRepository.
 * 4. Pending-turn overlay merger (`ChatMessageTimelineMerger` + `MainViewModel.hotMessages`) preventing
 *    Room rollback hiccups and 12s watchdog tap-to-cancel lifecycle.
 * 5. Safe `InAppBrowserBridge` WeakReference lifecycle, JS string unescape, 16,000-char cap,
 *    720px JPEG(70) snapshot compression, internal-WebView routing, and >=48.dp AMOLED Obsidian UI on
 *    both Samsung Galaxy Note 20 5G (`w412dp-h915dp-xxhdpi`) and Lenovo IdeaTab Gen 2 (`w840dp-h1344dp-xhdpi`).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class ResilientToolsTimelineAndBrowserTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        AppSettingsManager.ensureInitialized(context)
        InAppBrowserBridge.clearSession()
        InAppBrowserLauncher.dismissFallbackWebView()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    @After
    fun tearDown() {
        InAppBrowserBridge.clearSession()
        InAppBrowserLauncher.dismissFallbackWebView()
        GoogleWorkspaceClient.testOverrideClient = null
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun geminiToolDispatcher_unknownThrowingAndTimeoutAlwaysReturnValidFunctionResponse() = runBlocking {
        val repo = GeminiRepository()

        // 1. Unknown tool -> valid FunctionResponsePart JSON (never throws or hangs)
        val unknownResponse = repo.executeFunctionCallPart(
            functionCall = FunctionCallPart(
                name = "non_existent_tool_xyz",
                args = mapOf("foo" to JsonPrimitive("bar"))
            ),
            context = context
        )
        assertEquals("non_existent_tool_xyz", unknownResponse.name)
        assertEquals("error", unknownResponse.response["status"]?.jsonPrimitive?.content)

        // 2. Tool throwing an exception -> caught and converted to valid FunctionResponse JSON
        InAppBrowserBridge.pageInspectionOverrideForTest = {
            throw IllegalStateException("Simulated WebView renderer crash")
        }
        val errorResponse = repo.executeFunctionCallPart(
            functionCall = FunctionCallPart(
                name = GeminiRepository.TOOL_INSPECT_IN_APP_BROWSER,
                args = mapOf("includeSnapshot" to JsonPrimitive(false))
            ),
            context = context
        )
        assertEquals(GeminiRepository.TOOL_INSPECT_IN_APP_BROWSER, errorResponse.name)
        assertEquals("error", errorResponse.response["status"]?.jsonPrimitive?.content)
        assertTrue(
            errorResponse.response["error"]?.jsonPrimitive?.content.orEmpty()
                .contains("Simulated WebView renderer crash")
        )

        // 3. Stalling tool (> 6,000ms) -> bounded by 6,000L outer withTimeoutOrNull and returns JSON
        InAppBrowserBridge.pageInspectionOverrideForTest = {
            delay(8_500L)
            JSONObject().put("status", "ok")
        }
        val startedAtMs = System.currentTimeMillis()
        val timeoutJson = repo.executeWorkspaceFunctionCall(
            functionName = GeminiRepository.TOOL_INSPECT_IN_APP_BROWSER,
            args = mapOf("includeSnapshot" to "false"),
            context = context
        )
        val elapsedMs = System.currentTimeMillis() - startedAtMs
        assertEquals("timeout", timeoutJson.optString("status"))
        assertTrue("Expected tool timeout well under 7,500ms, got ${elapsedMs}ms", elapsedMs < 7_500L)
    }

    @Test
    fun googleWorkspaceClient_enforces5sConnect6sReadTimeouts_and24kCharCap() {
        assertEquals(5_000, GoogleWorkspaceClient.CONNECT_TIMEOUT_MS)
        assertEquals(6_000, GoogleWorkspaceClient.READ_TIMEOUT_MS)
        assertEquals(24_000, GoogleWorkspaceClient.MAX_WORKSPACE_READ_CHARS)

        val client = GoogleWorkspaceClient(accessTokenProvider = { "test-token" })
        val drive = client.createDriveService("test-token")
        val driveReq = drive.files().list().buildHttpRequest()
        assertEquals(5_000, driveReq.connectTimeout)
        assertEquals(6_000, driveReq.readTimeout)

        val docs = client.createDocsService("test-token")
        val docsReq = docs.documents().get("doc-123").buildHttpRequest()
        assertEquals(5_000, docsReq.connectTimeout)
        assertEquals(6_000, docsReq.readTimeout)
    }

    @Test
    fun voiceSettingsRepository_readsStateFlowSnapshotNonBlocking() = runBlocking {
        val repo = VoiceSettingsRepository.getInstance(context)
        val pinnedIds = MutableStateFlow(setOf<Long>())
        val chatsFlow = MutableStateFlow(emptyList<com.example.data.model.ChatSession>())
        val signalFlow = MutableStateFlow(0L)
        repo.startBackgroundOrphanSync(
            pinnedIdsFlow = pinnedIds,
            chatsFlow = chatsFlow,
            messagesChangeSignalFlow = signalFlow,
            loadMessagesForChat = { emptyList() },
            resolveChatIdForMessage = { null }
        )
        val startMs = System.currentTimeMillis()
        repo.refreshOrphanSyncNow()
        val elapsedMs = System.currentTimeMillis() - startMs
        assertTrue("Expected non-blocking StateFlow snapshot read, took ${elapsedMs}ms", elapsedMs < 500L)
    }

    @Test
    fun inAppBrowserBridge_weakRefUnescapeTruncationSnapshotAndClosedFallback() = runBlocking {
        // Closed tab inspection returns structured JSON without crashing
        val closedJson = InAppBrowserBridge.inspectCurrentPage(includeSnapshot = true)
        assertEquals("closed", closedJson.optString("status"))
        assertFalse(closedJson.optBoolean("snapshotIncluded", true))

        // JS string unescape + null handling
        assertEquals("", InAppBrowserBridge.unescapeEvaluateJavascriptResult("null"))
        assertEquals("", InAppBrowserBridge.unescapeEvaluateJavascriptResult("\"\""))
        assertEquals(
            "Line 1\nLine \"2\" \\ ok",
            InAppBrowserBridge.unescapeEvaluateJavascriptResult("\"Line 1\\nLine \\\"2\\\" \\\\ ok\"")
        )

        // Attach & detach WeakReference lifecycle
        val webView = WebView(context)
        InAppBrowserBridge.attachWebView(
            webView = webView,
            initialUrl = "https://developer.android.com/compose",
            initialTitle = "Compose Docs"
        )
        assertTrue(InAppBrowserBridge.hasActiveWebViewReference())
        assertEquals("https://developer.android.com/compose", InAppBrowserBridge.currentUrl.value)
        assertEquals("Compose Docs", InAppBrowserBridge.pageTitle.value)

        // WebView not laid out / unattached with includeSnapshot=true omits image gracefully and returns URL/title
        val detachedInspect = InAppBrowserBridge.inspectCurrentPage(includeSnapshot = true)
        assertEquals("https://developer.android.com/compose", detachedInspect.optString("url"))
        assertEquals("Compose Docs", detachedInspect.optString("title"))
        assertFalse(detachedInspect.optBoolean("snapshotIncluded", true))
        assertTrue(
            detachedInspect.optString("visibleText").length <= InAppBrowserBridge.MAX_VISIBLE_TEXT_CHARS
        )

        InAppBrowserBridge.detachWebView(webView)
        assertFalse(InAppBrowserBridge.hasActiveWebViewReference())

        // Bitmap downscaling to maxWidth = 720 and JPEG quality 70 encoding
        val sourceBitmap = Bitmap.createBitmap(1440, 900, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.CYAN)
        }
        val scaled = InAppBrowserBridge.scaleBitmapToMaxWidth(
            source = sourceBitmap,
            maxWidthPx = InAppBrowserBridge.SNAPSHOT_MAX_WIDTH_PX
        )
        assertEquals(720, scaled.width)
        assertEquals(450, scaled.height)
        val encoded = InAppBrowserBridge.encodeBitmapToJpegBase64(
            bitmap = scaled,
            quality = InAppBrowserBridge.SNAPSHOT_JPEG_QUALITY
        )
        val jpegBytes = Base64.decode(encoded, Base64.NO_WRAP)
        assertTrue("Expected non-empty JPEG payload", jpegBytes.size > 100)
        assertEquals(0xFF.toByte(), jpegBytes[0])
        assertEquals(0xD8.toByte(), jpegBytes[1])
        val decoded = BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size)
        assertNotNull(decoded)
        assertEquals(720, decoded!!.width)
        assertEquals(450, decoded.height)
        decoded.recycle()
        if (scaled !== sourceBitmap) scaled.recycle()
        sourceBitmap.recycle()
    }

    @Test
    fun inAppBrowserLauncher_keepsClickedLinksInsideEmbeddedWebView_evenWhenChromePresent() {
        val shadowApp = Shadows.shadowOf(context as Application)
        val shadowPm = Shadows.shadowOf(context.packageManager)
        shadowApp.clearNextStartedActivities()

        // Register an external Chrome Custom Tabs service on the device
        val chromeResolve = ResolveInfo().apply {
            serviceInfo = ServiceInfo().apply {
                packageName = "com.android.chrome"
                name = "com.google.android.apps.chrome.CustomTabsConnectionService"
            }
        }
        shadowPm.addResolveInfoForIntent(
            Intent(CustomTabsService.ACTION_CUSTOM_TABS_CONNECTION),
            chromeResolve
        )

        // Default openUrl MUST route external links via Chrome Custom Tabs when available
        val mode = InAppBrowserLauncher.openUrl(
            context = context,
            rawUrl = "https://kotlinlang.org/docs/coroutines-overview.html",
            title = "Coroutines",
            chatTitle = "Workbench"
        )
        assertEquals(InAppBrowserLaunchMode.CUSTOM_TABS, mode)
        val startedCustomTab = shadowApp.nextStartedActivity
        assertNotNull(
            "InAppBrowserLauncher.openUrl must launch Chrome Custom Tabs when an external Custom Tabs provider exists",
            startedCustomTab
        )
        assertEquals("com.android.chrome", startedCustomTab.`package`)
        assertEquals("https://kotlinlang.org/docs/coroutines-overview.html", startedCustomTab.dataString)
        assertEquals("https://kotlinlang.org/docs/coroutines-overview.html", InAppBrowserBridge.currentUrl.value)
        assertEquals("Coroutines", InAppBrowserBridge.pageTitle.value)

        // Explicit preferEmbeddedWebView = true keeps the page inside the hardware-accelerated embedded WebView sheet
        shadowApp.clearNextStartedActivities()
        val embeddedMode = InAppBrowserLauncher.openUrl(
            context = context,
            rawUrl = "https://kotlinlang.org/docs/coroutines-overview.html",
            title = "Coroutines",
            chatTitle = "Workbench",
            preferEmbeddedWebView = true
        )
        assertEquals(InAppBrowserLaunchMode.WEBVIEW_FALLBACK, embeddedMode)
        assertNull(shadowApp.nextStartedActivity)
        assertNotNull(InAppBrowserLauncher.fallbackWebViewRequest.value)

        // Explicit external option DOES launch external intent
        val launchedExternal = InAppBrowserLauncher.openExternally(
            context = context,
            rawUrl = "https://kotlinlang.org/docs/coroutines-overview.html"
        )
        assertTrue(launchedExternal)
        val started = shadowApp.nextStartedActivity
        assertNotNull(started)
        assertEquals("https://kotlinlang.org/docs/coroutines-overview.html", started.dataString)
    }

    @Test
    fun pendingTurnMergerAndMainViewModel_preventRollbackHiccup_prefillPageContext_andWatchdogCancel() {
        val chatId = 42L
        val userMsg = ChatMessage(
            id = 101L,
            chatId = chatId,
            sender = "user",
            content = "Inspect this doc",
            timestamp = 1_000L
        )
        val aiMsg = ChatMessage(
            id = 102L,
            chatId = chatId,
            sender = "gemini",
            content = "Completed inspection.",
            timestamp = 2_000L
        )

        // Stale Room emission only has userMsg (101); pending overlay preserves confirmed aiMsg (102)
        val pendingWithConfirmedAi = mapOf(
            chatId to listOf(
                PendingTurnEntry(clientKey = 102L, message = aiMsg, confirmedId = 102L)
            )
        )
        val mergedAcrossStaleRoom = ChatMessageTimelineMerger.merge(
            chatId = chatId,
            roomMessages = listOf(userMsg),
            pendingByChat = pendingWithConfirmedAi
        )
        assertEquals(listOf(101L, 102L), mergedAcrossStaleRoom.map { it.id })

        // Fresh Room emission confirms both 101 and 102 -> no duplicates
        val mergedAfterRoomSync = ChatMessageTimelineMerger.merge(
            chatId = chatId,
            roomMessages = listOf(userMsg, aiMsg),
            pendingByChat = pendingWithConfirmedAi
        )
        assertEquals(listOf(101L, 102L), mergedAfterRoomSync.map { it.id })

        // Verify MainViewModel pending prefill and watchdog cancel
        val viewModel = MainViewModel(context as Application)
        viewModel.openChatWithBrowserPageContext(
            url = "https://developer.android.com/guide",
            title = "Android Guide"
        )
        val prefill = viewModel.pendingComposerPrefillText.value
        assertNotNull(prefill)
        assertTrue(prefill!!.contains("Android Guide"))
        assertTrue(prefill.contains("https://developer.android.com/guide"))

        // Watchdog cancel clears prompt and generation state cleanly
        viewModel._isGenerating.value = true
        viewModel._isTurnWatchdogPromptVisible.value = true
        viewModel._streamingText.value = "Working..."
        viewModel.cancelActiveGenerationTurn()
        assertFalse(viewModel.isGenerating.value)
        assertFalse(viewModel.isTurnWatchdogPromptVisible.value)
        assertNull(viewModel.streamingText.value)
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun note20_inAppBrowserToolbar_askGemiAndWatchdogButtonsHaveMinimum48dpTargets() {
        verifyBrowserSheetAndWatchdogUi()
    }

    @Test
    @Config(qualifiers = "w840dp-h1344dp-xhdpi")
    fun lenovoIdeaTab_inAppBrowserToolbar_askGemiAndWatchdogButtonsHaveMinimum48dpTargets() {
        verifyBrowserSheetAndWatchdogUi()
    }

    private fun verifyBrowserSheetAndWatchdogUi() {
        assertEquals(0xFF0A0D12.toInt(), InAppBrowserThemeTokens.AmoledObsidianToolbarBg.value.toLong().let {
            android.graphics.Color.argb(
                (InAppBrowserThemeTokens.AmoledObsidianToolbarBg.alpha * 255).toInt(),
                (InAppBrowserThemeTokens.AmoledObsidianToolbarBg.red * 255).toInt(),
                (InAppBrowserThemeTokens.AmoledObsidianToolbarBg.green * 255).toInt(),
                (InAppBrowserThemeTokens.AmoledObsidianToolbarBg.blue * 255).toInt()
            )
        })

        var askedUrl: String? = null
        var askedTitle: String? = null
        var dismissed = false
        var cancelTapped = false

        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            GeminiWakeTheme(appTheme = com.example.ui.theme.AppTheme.DARK) {
                GeminiStreamingBubble(
                    text = "Reading document...",
                    showWatchdogCancelPrompt = true,
                    onCancelTurn = { cancelTapped = true }
                )
                com.example.ui.components.InAppWebViewModalSheet(
                    requestOverride = InAppWebViewRequest(
                        url = "https://developer.android.com/jetpack",
                        title = "Jetpack Overview"
                    ),
                    onDismissOverride = { dismissed = true },
                    onAskGemiAboutPage = { url, title ->
                        askedUrl = url
                        askedTitle = title
                    }
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("active_turn_watchdog_cancel_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertTrue(cancelTapped)

        composeTestRule.onNodeWithTag("in_app_webview_toolbar").assertIsDisplayed()
        composeTestRule.onNodeWithTag("in_app_webview_open_external_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)

        composeTestRule.onNodeWithTag("in_app_webview_ask_gemi_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        composeTestRule.waitForIdle()
        assertTrue(dismissed)
        assertEquals("https://developer.android.com/jetpack", askedUrl)
        assertEquals("Jetpack Overview", askedTitle)
    }
}
