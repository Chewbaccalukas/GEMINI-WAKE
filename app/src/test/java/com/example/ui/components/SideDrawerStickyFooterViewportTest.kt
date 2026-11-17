package com.example.ui.components

import android.content.Context
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.test.core.app.ApplicationProvider
import com.example.Screen
import com.example.data.model.ChatSession
import com.example.ui.screens.HomeScreen
import com.example.ui.theme.GeminiWakeTheme
import com.example.util.AppSettingsManager
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import kotlin.math.roundToInt

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class SideDrawerStickyFooterViewportTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        AppSettingsManager.ensureInitialized(context)
        GlobalDrawerController.resetForTesting()
    }

    @After
    fun tearDown() {
        GlobalDrawerController.resetForTesting()
    }

    @Test
    fun galaxyNote20_sideDrawer_pinsGoogleSignInAndExitAppWithinViewport_withOverflowingMenu() {
        assertStickyFooterWithinViewport(
            extraItemCount = 24,
            expectedMaxDrawerWidthDp = 380f,
            signedInEmail = null
        )
    }

    @Test
    @Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
    fun galaxyNote20_homeScreenLeftDrawerOpen_pinsSignedInEmailAndExitAppWithinViewport() {
        assertHomeScreenLeftDrawerOpensWithPinnedFooter(
            signedInEmail = "lionwolfy.note20.workbench@gmail.com",
            expectedMaxDrawerWidthDp = 380f
        )
    }

    @Test
    @Config(sdk = [34], qualifiers = "w1280dp-h800dp-mdpi")
    fun lenovoIdeaTabGen2Landscape_homeScreenLeftDrawerOpen_pinsFooterWithinViewport() {
        assertHomeScreenLeftDrawerOpensWithPinnedFooter(
            signedInEmail = "lionwolfy@gmail.com",
            expectedMaxDrawerWidthDp = 380f
        )
    }

    @Test
    @Config(sdk = [34], qualifiers = "w1280dp-h800dp-mdpi")
    fun lenovoIdeaTabGen2Landscape_sideDrawer_pinsFooterWithAdaptiveWidthCap() {
        assertStickyFooterWithinViewport(
            extraItemCount = 24,
            expectedMaxDrawerWidthDp = 380f,
            signedInEmail = "lionwolfy@gmail.com"
        )
    }

    @Test
    @Config(sdk = [34], qualifiers = "w800dp-h1280dp-xhdpi")
    fun lenovoIdeaTabGen2Portrait_sideDrawer_pinsFooterWithOverflowingMenu() {
        assertStickyFooterWithinViewport(
            extraItemCount = 24,
            expectedMaxDrawerWidthDp = 380f,
            signedInEmail = "lionwolfy@gmail.com"
        )
    }

    @Test
    @Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
    fun galaxyNote20_sideDrawer_respectsSystemNavigationBarInsetsAboveBottomEdge() {
        val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        var quitClicked = false
        var composeHostView: android.view.View? = null
        try {
            val activity = activityController.get()
            WindowCompat.setDecorFitsSystemWindows(activity.window, false)
            activity.setContent {
                composeHostView = androidx.compose.ui.platform.LocalView.current
                GeminiWakeTheme {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("drawer_test_root")
                    ) {
                        MainLeftNavigationSidePanel(
                            isOpen = true,
                            currentScreen = Screen.Home,
                            activeChatId = 42L,
                            onNavigate = {},
                            onQuitExit = { quitClicked = true },
                            onDismiss = {},
                            signedInEmailOverride = "lionwolfy@gmail.com",
                            extraNavContent = {
                                repeat(20) { idx ->
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(52.dp)
                                            .testTag("extra_nav_item_$idx")
                                    ) {
                                        Text("Overflow Route #$idx")
                                    }
                                }
                            }
                        )
                    }
                }
            }

            composeTestRule.waitForIdle()
            val density = activity.resources.displayMetrics.density
            val navBarHeightPx = (48f * density).roundToInt()
            val compatInsets = androidx.core.view.WindowInsetsCompat.Builder()
                .setInsets(
                    androidx.core.view.WindowInsetsCompat.Type.navigationBars(),
                    androidx.core.graphics.Insets.of(0, 0, 0, navBarHeightPx)
                )
                .build()
            val targetView = (composeHostView?.parent as? android.view.View) ?: composeHostView ?: activity.window.decorView
            androidx.core.view.ViewCompat.dispatchApplyWindowInsets(targetView, compatInsets)
            composeHostView?.let { androidx.core.view.ViewCompat.dispatchApplyWindowInsets(it, compatInsets) }
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            composeTestRule.waitForIdle()

            val rootBounds = composeTestRule.onNodeWithTag("drawer_test_root").fetchSemanticsNode().boundsInRoot
            val authBounds = fetchVisibleAuthButtonBounds()
            val exitNode = composeTestRule.onNodeWithTag("side_panel_quit_exit_button")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .assertWidthIsAtLeast(48.dp)
            val exitBounds = exitNode.fetchSemanticsNode().boundsInRoot

            val maxAllowedBottomPx = rootBounds.height - navBarHeightPx + 2f
            assertTrue(
                "Google auth button (${authBounds.bottom}) must clear system nav bar (<= $maxAllowedBottomPx)",
                authBounds.bottom <= maxAllowedBottomPx
            )
            assertTrue(
                "Exit App button (${exitBounds.bottom}) must clear system nav bar (<= $maxAllowedBottomPx)",
                exitBounds.bottom <= maxAllowedBottomPx
            )
            assertTrue(
                "Side-by-side footer buttons must not overlap horizontally (${authBounds.right} <= ${exitBounds.left})",
                authBounds.right <= exitBounds.left + 1f
            )

            exitNode.performClick()
            composeTestRule.waitForIdle()
            assertTrue("Exit App button click must invoke onQuitExit", quitClicked)
        } finally {
            activityController.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun assertHomeScreenLeftDrawerOpensWithPinnedFooter(
        signedInEmail: String?,
        expectedMaxDrawerWidthDp: Float
    ) {
        val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        var powerExitTriggered = false
        try {
            val activity = activityController.get()
            val sampleChats = listOf(
                ChatSession(
                    id = 1L,
                    title = "Note 20 Workbench",
                    wakeWord = "Hey Gemini",
                    isDefaultWakeChat = true
                )
            )
            activity.setContent {
                GeminiWakeTheme {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("home_drawer_test_root")
                    ) {
                        HomeScreen(
                            chats = sampleChats,
                            isListening = false,
                            audioRmsDb = 0f,
                            statusMessage = "Standby",
                            lastHeardText = "",
                            defaultPersistenceEnabled = true,
                            preserveCacheAcrossSessions = true,
                            heartbeatPingOnlyMode = false,
                            isHandsFreeActive = false,
                            dictateTrigger = "Dictate",
                            sendTrigger = "Send",
                            heartbeatTrigger = "Heartbeat",
                            userEmail = signedInEmail,
                            userDisplayName = "Gemi Workbench",
                            onSelectChat = {},
                            onCreateChat = {},
                            onOpenImportDialog = {},
                            onOpenCouplerDialog = {},
                            onEditChat = {},
                            onDeleteChat = {},
                            onSetDefaultWakeChat = {},
                            onToggleListening = {},
                            onOpenWakeSettings = {},
                            onToggleDefaultPersistence = {},
                            onTogglePreserveCacheAcrossSessions = {},
                            onToggleHeartbeatPingOnlyMode = {},
                            onToggleHandsFree = {},
                            onPowerExit = { powerExitTriggered = true }
                        )
                    }
                }
            }

            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("top_bar_left_nav_drawer_button")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .assertWidthIsAtLeast(48.dp)
                .performClick()
            composeTestRule.waitForIdle()

            val density = activity.resources.displayMetrics.density
            val rootHeight = composeTestRule.onNodeWithTag("home_drawer_test_root")
                .fetchSemanticsNode()
                .boundsInRoot
                .height
            val drawerBounds = composeTestRule.onNodeWithTag("main_left_side_panel")
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .boundsInRoot
            assertTrue(
                "Drawer width (${drawerBounds.width / density} dp) must respect adaptive width cap ($expectedMaxDrawerWidthDp dp)",
                (drawerBounds.width / density) <= expectedMaxDrawerWidthDp + 1f
            )

            composeTestRule.onNodeWithTag("side_panel_nav_scroll_container").assertIsDisplayed()
            composeTestRule.onNodeWithTag("side_panel_auth_and_quit_row")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)

            val authBounds = fetchVisibleAuthButtonBounds()
            val exitNode = composeTestRule.onNodeWithTag("side_panel_quit_exit_button")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .assertWidthIsAtLeast(48.dp)
            val exitBounds = exitNode.fetchSemanticsNode().boundsInRoot

            assertTrue(
                "Google Sign-In/Account button bottom (${authBounds.bottom}) must be <= rootHeight ($rootHeight)",
                authBounds.bottom <= rootHeight + 1f
            )
            assertTrue(
                "Power Off / Exit App button bottom (${exitBounds.bottom}) must be <= rootHeight ($rootHeight)",
                exitBounds.bottom <= rootHeight + 1f
            )
            assertTrue(
                "Footer buttons must be >= 48.dp wide & tall",
                authBounds.width >= 48f * density - 1f &&
                    authBounds.height >= 48f * density - 1f &&
                    exitBounds.width >= 48f * density - 1f &&
                    exitBounds.height >= 48f * density - 1f
            )
            assertTrue(
                "Footer buttons must not overlap horizontally (${authBounds.right} <= ${exitBounds.left})",
                authBounds.right <= exitBounds.left + 1f
            )

            exitNode.performClick()
            composeTestRule.waitForIdle()
            assertTrue("Power Off / Exit App click must invoke onPowerExit", powerExitTriggered)
        } finally {
            activityController.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun assertStickyFooterWithinViewport(
        extraItemCount: Int,
        expectedMaxDrawerWidthDp: Float,
        signedInEmail: String?
    ) {
        val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        var quitClicked = false
        try {
            val activity = activityController.get()
            activity.setContent {
                GeminiWakeTheme {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("drawer_test_root")
                    ) {
                        MainLeftNavigationSidePanel(
                            isOpen = true,
                            currentScreen = Screen.Home,
                            activeChatId = 101L,
                            onNavigate = {},
                            onQuitExit = { quitClicked = true },
                            onDismiss = {},
                            signedInEmailOverride = signedInEmail,
                            extraNavContent = {
                                repeat(extraItemCount) { idx ->
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(52.dp)
                                            .testTag("extra_nav_item_$idx")
                                    ) {
                                        Text("Overflow Destination $idx")
                                    }
                                }
                            }
                        )
                    }
                }
            }

            composeTestRule.waitForIdle()

            val density = activity.resources.displayMetrics.density
            val rootBounds = composeTestRule.onNodeWithTag("drawer_test_root").fetchSemanticsNode().boundsInRoot
            val rootHeight = rootBounds.height
            val drawerBounds = composeTestRule.onNodeWithTag("main_left_side_panel")
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .boundsInRoot

            val drawerWidthDp = drawerBounds.width / density
            assertTrue(
                "Drawer width ($drawerWidthDp dp) should stay within adaptive cap ($expectedMaxDrawerWidthDp dp)",
                drawerWidthDp <= expectedMaxDrawerWidthDp + 1f
            )

            composeTestRule.onNodeWithTag("side_panel_nav_scroll_container").assertIsDisplayed()
            composeTestRule.onNodeWithTag("side_panel_sticky_footer").assertIsDisplayed()
            composeTestRule.onNodeWithTag("side_panel_google_auth_card").assertIsDisplayed()
            composeTestRule.onNodeWithTag("side_panel_auth_and_quit_row")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)

            val authBounds = fetchVisibleAuthButtonBounds()
            val exitNode = composeTestRule.onNodeWithTag("side_panel_quit_exit_button")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .assertWidthIsAtLeast(48.dp)
            val exitBounds = exitNode.fetchSemanticsNode().boundsInRoot

            assertTrue(
                "Google Sign-In/Out bottom (${authBounds.bottom}) must be <= rootHeight ($rootHeight)",
                authBounds.bottom <= rootHeight + 1f
            )
            assertTrue(
                "Exit App bottom (${exitBounds.bottom}) must be <= rootHeight ($rootHeight)",
                exitBounds.bottom <= rootHeight + 1f
            )
            assertTrue(
                "Footer buttons must stay within visible top (>= 0)",
                authBounds.top >= 0f && exitBounds.top >= 0f
            )
            assertTrue(
                "Footer buttons must be >= 48.dp wide & tall in layout px",
                authBounds.width >= 48f * density - 1f &&
                    authBounds.height >= 48f * density - 1f &&
                    exitBounds.width >= 48f * density - 1f &&
                    exitBounds.height >= 48f * density - 1f
            )
            assertTrue(
                "Google Sign-In/Out and Exit App must not overlap (${authBounds.right} <= ${exitBounds.left})",
                authBounds.right <= exitBounds.left + 1f
            )

            exitNode.performClick()
            composeTestRule.waitForIdle()
            assertTrue("Exit App button should trigger onQuitExit", quitClicked)
        } finally {
            activityController.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun fetchVisibleAuthButtonBounds(): androidx.compose.ui.geometry.Rect {
        val signInNodes = composeTestRule.onAllNodesWithTag("side_panel_google_sign_in_button").fetchSemanticsNodes()
        return if (signInNodes.isNotEmpty()) {
            composeTestRule.onNodeWithTag("side_panel_google_sign_in_button")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .assertWidthIsAtLeast(48.dp)
                .fetchSemanticsNode()
                .boundsInRoot
        } else {
            composeTestRule.onNodeWithTag("side_panel_google_sign_out_button")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .assertWidthIsAtLeast(48.dp)
                .fetchSemanticsNode()
                .boundsInRoot
        }
    }
}
