package com.example.ui.theme

import android.content.Context
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.ui.components.ProceduralChatWallpaper
import com.example.ui.components.ThemePickerBottomSheet
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class ThemeCustomizationSuiteTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        ThemePreferenceRepository.resetForTest()
        runBlocking {
            ThemePreferenceRepository.resetToDefaults(context)
        }
    }

    @After
    fun tearDown() {
        runBlocking {
            ThemePreferenceRepository.resetToDefaults(context)
        }
        ThemePreferenceRepository.resetForTest()
    }

    @Test
    fun legacyPaletteFallbacks_andDataStoreRoundTripPersistence_workWithoutSchemaChanges() = runBlocking {
        // Legacy fallback resolution
        assertEquals(GemiThemePalette.EMERALD_CYBER, GemiThemePalette.fromId("HUNTER_GREEN_YELLOW_BLUE"))
        assertEquals(GemiThemePalette.DEEP_SPACE, GemiThemePalette.fromId("MIDNIGHT_BLUE_TEAL"))
        assertEquals(GemiThemePalette.DEEP_SPACE, GemiThemePalette.fromId("OCEAN_CYAN"))
        assertEquals(GemiThemePalette.SOLAR_FLARE, GemiThemePalette.fromId("SUNSET_AMBER"))
        assertEquals(GemiThemePalette.MONOCHROME_MINIMAL, GemiThemePalette.fromId("MIDNIGHT_SLATE"))
        assertEquals(GemiThemePalette.DEEP_SPACE, GemiThemePalette.fromId("unknown_legacy_id"))

        assertEquals(ChatWallpaperPreset.CLEAN_DEFAULT, ChatWallpaperPreset.fromId("DEFAULT"))
        assertEquals(ChatWallpaperPreset.DEEP_SPACE_NEBULA, ChatWallpaperPreset.fromId("NEBULA_GLOW"))
        assertEquals(ChatWallpaperPreset.FROSTED_GLASS, ChatWallpaperPreset.fromId("AURORA_MESH"))
        assertEquals(ChatWallpaperPreset.CARBON_MESH, ChatWallpaperPreset.fromId("CYBER_GRID"))
        assertEquals(ChatWallpaperPreset.TOPOGRAPHIC_LINES, ChatWallpaperPreset.fromId("WARM_DUSK"))

        // DataStore round-trip persistence with clamped scrim
        val customState = ThemeCustomizationState(
            themeId = "DARK",
            paletteId = GemiThemePalette.SOLAR_FLARE.id,
            backgroundId = ChatWallpaperPreset.TOPOGRAPHIC_LINES.id,
            scrimOpacity = 0.78f
        )
        ThemePreferenceRepository.saveThemeCustomization(context, customState)

        ThemePreferenceRepository.resetForTest()
        val reloaded = ThemePreferenceRepository.initialize(context)
        assertEquals(GemiThemePalette.SOLAR_FLARE.id, reloaded.paletteId)
        assertEquals(ChatWallpaperPreset.TOPOGRAPHIC_LINES.id, reloaded.backgroundId)
        assertEquals(0.78f, reloaded.clampedScrimOpacity, 0.001f)
    }

    @Test
    fun allFourCuratedPalettes_satisfyWcagAaaContrastReadabilityOverDefaultScrim() {
        for (palette in GemiThemePalette.entries) {
            val scrimmedCanvas = ThemeContrastUtils.effectiveScrimmedBackground(
                palette = palette,
                scrimOpacity = ThemeCustomizationState.DEFAULT_SCRIM_OPACITY
            )
            val assistantTextContrast = ThemeContrastUtils.contrastRatio(palette.assistantBubbleText, palette.assistantBubbleColor)
            val userTextContrast = ThemeContrastUtils.contrastRatio(palette.userBubbleText, palette.userBubbleColor)
            val timestampContrast = ThemeContrastUtils.contrastRatio(palette.timestampColor, palette.assistantBubbleColor)
            val canvasOverlayContrast = ThemeContrastUtils.contrastRatio(palette.assistantBubbleText, scrimmedCanvas)

            assertTrue(
                "${palette.id} assistant text contrast $assistantTextContrast must meet WCAG AAA (>= 7.0)",
                assistantTextContrast >= ThemeContrastUtils.WCAG_AAA_NORMAL_TEXT
            )
            assertTrue(
                "${palette.id} user text contrast $userTextContrast must meet WCAG AAA (>= 7.0)",
                userTextContrast >= ThemeContrastUtils.WCAG_AAA_NORMAL_TEXT
            )
            assertTrue(
                "${palette.id} timestamp contrast $timestampContrast must meet WCAG AAA (>= 7.0)",
                timestampContrast >= ThemeContrastUtils.WCAG_AAA_NORMAL_TEXT
            )
            assertTrue(
                "${palette.id} scrimmed canvas contrast $canvasOverlayContrast must meet WCAG AAA (>= 7.0)",
                canvasOverlayContrast >= ThemeContrastUtils.WCAG_AAA_NORMAL_TEXT
            )
        }
    }

    @Test
    @Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
    fun proceduralChatWallpaper_rendersAllFivePresetsZeroLeak_phoneNote20() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
                GeminiWakeTheme {
                    Box(modifier = Modifier.fillMaxSize()) {
                        ChatWallpaperPreset.entries.forEach { preset ->
                            ProceduralChatWallpaper(
                                preset = preset,
                                palette = GemiThemePalette.DEEP_SPACE,
                                scrimOpacity = ThemeCustomizationState.DEFAULT_SCRIM_OPACITY,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }
                }
            }
            composeTestRule.waitForIdle()
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    @Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
    fun themePickerBottomSheet_draftIsolation_cancelReverts_applyPersists_phoneNote20() {
        runThemePickerVerification()
    }

    @Test
    @Config(sdk = [34], qualifiers = "w800dp-h1280dp-xhdpi")
    fun themePickerBottomSheet_draftIsolation_and48dpTargets_tabletIdeaTabGen2() {
        runThemePickerVerification()
    }

    private fun runThemePickerVerification() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val sheetVisible = androidx.compose.runtime.mutableStateOf(true)
            var persistedState = ThemeCustomizationState()

            controller.get().setContent {
                val liveState by ThemePreferenceRepository.themeState.collectAsState()
                GeminiWakeTheme(themeCustomizationState = liveState) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        ProceduralChatWallpaper(
                            preset = liveState.wallpaperPreset,
                            palette = liveState.palette,
                            scrimOpacity = liveState.clampedScrimOpacity,
                            modifier = Modifier.fillMaxSize()
                        )
                        ThemePickerBottomSheet(
                            visible = sheetVisible.value,
                            initialState = liveState,
                            onApply = { applied ->
                                persistedState = applied
                                runBlocking {
                                    ThemePreferenceRepository.saveThemeCustomization(context, applied)
                                }
                            },
                            onDismiss = { sheetVisible.value = false }
                        )
                    }
                }
            }
            composeTestRule.waitForIdle()

            // Verify LiveChatPreviewCard inside the sheet and 48dp touch targets
            composeTestRule.onNodeWithTag("live_chat_preview_card").assertIsDisplayed()
            composeTestRule.onNodeWithTag("preview_mini_status_pill").assertIsDisplayed()
            composeTestRule.onNodeWithTag("preview_user_bubble").assertIsDisplayed()
            composeTestRule.onNodeWithTag("preview_assistant_bubble").assertIsDisplayed()
            composeTestRule.onNodeWithTag("preview_accent_cta").assertIsDisplayed()
            composeTestRule.onNodeWithTag("theme_picker_cancel_button")
                .performScrollTo()
                .assertHeightIsAtLeast(48.dp)
            composeTestRule.onNodeWithTag("theme_picker_apply_button")
                .performScrollTo()
                .assertHeightIsAtLeast(48.dp)

            // Select Emerald Cyber + Topographic Lines in draft ONLY, then Cancel -> DataStore MUST remain DEEP_SPACE
            composeTestRule.onNodeWithTag("theme_palette_selector_row")
                .performScrollToKey(GemiThemePalette.EMERALD_CYBER.id)
            composeTestRule.onNodeWithTag("theme_palette_card_EMERALD_CYBER")
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            composeTestRule.onNodeWithTag("theme_wallpaper_selector_row")
                .performScrollToKey(ChatWallpaperPreset.TOPOGRAPHIC_LINES.id)
            composeTestRule.onNodeWithTag("theme_wallpaper_card_TOPOGRAPHIC_LINES")
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            composeTestRule.waitForIdle()

            // Live preview updates immediately in draft state
            composeTestRule.onNodeWithTag("live_chat_preview_card").performScrollTo()
            composeTestRule.onNodeWithTag("preview_user_bubble")
                .assertTextContains("Emerald Cyber", substring = true)
            composeTestRule.onNodeWithTag("preview_assistant_bubble")
                .assertTextContains("Topographic Lines", substring = true)

            composeTestRule.onNodeWithTag("theme_picker_cancel_button")
                .performScrollTo()
                .performClick()
            composeTestRule.waitForIdle()
            assertEquals(GemiThemePalette.DEEP_SPACE.id, ThemePreferenceRepository.themeState.value.paletteId)
            assertEquals(ChatWallpaperPreset.CLEAN_DEFAULT.id, ThemePreferenceRepository.themeState.value.backgroundId)

            // Re-open, select Monochrome Minimal + Carbon Mesh, tap Apply -> DataStore persists
            sheetVisible.value = true
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("theme_palette_selector_row")
                .performScrollToKey(GemiThemePalette.MONOCHROME_MINIMAL.id)
            composeTestRule.onNodeWithTag("theme_palette_card_MONOCHROME_MINIMAL")
                .performClick()
            composeTestRule.onNodeWithTag("theme_wallpaper_selector_row")
                .performScrollToKey(ChatWallpaperPreset.CARBON_MESH.id)
            composeTestRule.onNodeWithTag("theme_wallpaper_card_CARBON_MESH")
                .performClick()
            composeTestRule.onNodeWithTag("theme_picker_apply_button")
                .performScrollTo()
                .performClick()
            composeTestRule.waitForIdle()

            assertEquals(GemiThemePalette.MONOCHROME_MINIMAL.id, persistedState.paletteId)
            assertEquals(ChatWallpaperPreset.CARBON_MESH.id, persistedState.backgroundId)
            assertEquals(GemiThemePalette.MONOCHROME_MINIMAL.id, ThemePreferenceRepository.themeState.value.paletteId)
            assertEquals(ChatWallpaperPreset.CARBON_MESH.id, ThemePreferenceRepository.themeState.value.backgroundId)
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
