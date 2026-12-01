package com.example.ui.theme

import android.os.Build
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import com.example.util.AppSettingsManager

const val THEME_COLOR_TRANSITION_MS = 260

object InAppBrowserThemeTokens {
    val AmoledObsidianToolbarBg = Color(0xFF0A0D12)
    val ElectricCyanAccent = Color(0xFF00E5FF)
    val ToolbarOnObsidian = Color(0xFFF1F5F9)
    val ToolbarSecondaryText = Color(0xFF94A3B8)
}

/**
 * Extended semantic palette tokens for wake-word phrase highlights, RMS meter peak ticks,
 * Deep Hunter Green / Teal compact pills, and primary microphone button secondary highlight rings.
 */
@Immutable
data class GemiExtendedColors(
    val palette: AppColorPalette,
    val isDark: Boolean,
    val wakeWordHighlight: Color,
    val onWakeWordHighlight: Color,
    val rmsPeakTick: Color,
    val headerAndCompactPill: Color,
    val onHeaderAndCompactPill: Color,
    val micHighlightRing: Color
)

/**
 * Animated semantic tokens driven by [GemiThemePalette] (`Deep Space`, `Solar Flare`,
 * `Emerald Cyber`, `Monochrome Minimal`) for Chat Bubbles, Draggable Status Pills,
 * Accent Buttons, and System Bars.
 */
@Immutable
data class AnimatedChatThemeColors(
    val palette: GemiThemePalette,
    val canvasColor: Color,
    val surfaceColor: Color,
    val surfaceElevatedColor: Color,
    val primaryAccent: Color,
    val onPrimaryAccent: Color,
    val secondaryAccent: Color,
    val userBubbleColor: Color,
    val userBubbleBorder: Color,
    val userBubbleText: Color,
    val assistantBubbleColor: Color,
    val assistantBubbleBorder: Color,
    val assistantBubbleText: Color,
    val timestampColor: Color,
    val statusPillContainer: Color,
    val statusPillBorder: Color,
    val statusPillAccent: Color,
    val systemBarColor: Color
)

val LocalGemiExtendedColors = staticCompositionLocalOf {
    resolveGemiExtendedColors(
        palette = AppColorPalette.HUNTER_GREEN_YELLOW_BLUE,
        darkTheme = true
    )
}

val LocalChatThemeColors = staticCompositionLocalOf {
    val p = GemiThemePalette.DEEP_SPACE
    AnimatedChatThemeColors(
        palette = p,
        canvasColor = p.canvasColor,
        surfaceColor = p.surfaceColor,
        surfaceElevatedColor = p.surfaceElevatedColor,
        primaryAccent = p.primaryAccent,
        onPrimaryAccent = p.onPrimaryAccent,
        secondaryAccent = p.secondaryAccent,
        userBubbleColor = p.userBubbleColor,
        userBubbleBorder = p.userBubbleBorder,
        userBubbleText = p.userBubbleText,
        assistantBubbleColor = p.assistantBubbleColor,
        assistantBubbleBorder = p.assistantBubbleBorder,
        assistantBubbleText = p.assistantBubbleText,
        timestampColor = p.timestampColor,
        statusPillContainer = p.statusPillContainer,
        statusPillBorder = p.statusPillBorder,
        statusPillAccent = p.statusPillAccent,
        systemBarColor = p.systemBarColor
    )
}

val LocalThemeCustomizationState = staticCompositionLocalOf {
    ThemeCustomizationState()
}

private val HunterGreenDarkColorScheme = darkColorScheme(
    primary = HunterDarkPrimary,
    onPrimary = HunterDarkOnPrimary,
    primaryContainer = HunterDarkPrimaryContainer,
    onPrimaryContainer = HunterDarkOnPrimaryContainer,
    secondary = HunterDarkWakeYellow,
    onSecondary = HunterDarkOnWakeYellow,
    secondaryContainer = HunterDarkSecondaryContainer,
    onSecondaryContainer = HunterDarkOnSecondaryContainer,
    tertiary = HunterDarkTertiary,
    onTertiary = Color(0xFF002830),
    tertiaryContainer = HunterDarkTertiaryContainer,
    onTertiaryContainer = HunterDarkOnTertiaryContainer,
    background = HunterDarkBackground,
    onBackground = HunterDarkOnCanvas,
    surface = HunterDarkSurface,
    onSurface = HunterDarkOnCanvas,
    surfaceVariant = HunterDarkSurfaceContainerHigh,
    onSurfaceVariant = HunterDarkOnSurfaceVariant,
    surfaceContainerLowest = Color(0xFF07150F),
    surfaceContainerLow = HunterDarkSurfaceContainerLow,
    surfaceContainer = HunterDarkSurfaceContainer,
    surfaceContainerHigh = HunterDarkSurfaceContainerHigh,
    surfaceContainerHighest = HunterDarkSurfaceContainerHighest,
    outline = HunterDarkOutline,
    outlineVariant = HunterDarkOutlineVariant
)

private val HunterGreenLightColorScheme = lightColorScheme(
    primary = HunterLightPrimary,
    onPrimary = HunterLightOnPrimary,
    primaryContainer = HunterLightPrimaryContainer,
    onPrimaryContainer = HunterLightOnPrimaryContainer,
    secondary = HunterLightHeaderGreen,
    onSecondary = Color.White,
    secondaryContainer = HunterLightSecondaryContainer,
    onSecondaryContainer = HunterLightOnSecondaryContainer,
    tertiary = HunterLightWarmGold,
    onTertiary = HunterLightOnWarmGold,
    tertiaryContainer = HunterLightTertiaryContainer,
    onTertiaryContainer = HunterLightOnTertiaryContainer,
    background = HunterLightBackground,
    onBackground = HunterLightOnCanvas,
    surface = HunterLightSurface,
    onSurface = HunterLightOnCanvas,
    surfaceVariant = HunterLightSurfaceContainer,
    onSurfaceVariant = HunterLightOnSurfaceVariant,
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = HunterLightSurfaceContainerLow,
    surfaceContainer = HunterLightSurfaceContainer,
    surfaceContainerHigh = HunterLightSurfaceContainerHigh,
    surfaceContainerHighest = HunterLightSurfaceContainerHighest,
    outline = HunterLightOutline,
    outlineVariant = HunterLightOutlineVariant
)

private val MidnightTealDarkColorScheme = darkColorScheme(
    primary = MidnightDarkPrimary,
    onPrimary = MidnightDarkOnPrimary,
    primaryContainer = MidnightDarkPrimaryContainer,
    onPrimaryContainer = MidnightDarkOnPrimaryContainer,
    secondary = MidnightDarkSecondary,
    onSecondary = MidnightDarkOnSecondary,
    secondaryContainer = MidnightDarkSecondaryContainer,
    onSecondaryContainer = MidnightDarkOnSecondaryContainer,
    tertiary = MidnightDarkTertiary,
    onTertiary = Color(0xFF00263A),
    tertiaryContainer = MidnightDarkTertiaryContainer,
    onTertiaryContainer = MidnightDarkOnTertiaryContainer,
    background = MidnightDarkBackground,
    onBackground = MidnightDarkOnCanvas,
    surface = MidnightDarkSurface,
    onSurface = MidnightDarkOnCanvas,
    surfaceVariant = MidnightDarkSurfaceContainerHigh,
    onSurfaceVariant = MidnightDarkOnSurfaceVariant,
    surfaceContainerLowest = Color(0xFF060C18),
    surfaceContainerLow = MidnightDarkSurfaceContainerLow,
    surfaceContainer = MidnightDarkSurfaceContainer,
    surfaceContainerHigh = MidnightDarkSurfaceContainerHigh,
    surfaceContainerHighest = MidnightDarkSurfaceContainerHighest,
    outline = MidnightDarkOutline,
    outlineVariant = MidnightDarkOutlineVariant
)

private val MidnightTealLightColorScheme = lightColorScheme(
    primary = MidnightLightPrimary,
    onPrimary = MidnightLightOnPrimary,
    primaryContainer = MidnightLightPrimaryContainer,
    onPrimaryContainer = MidnightLightOnPrimaryContainer,
    secondary = MidnightLightSecondary,
    onSecondary = MidnightLightOnSecondary,
    secondaryContainer = MidnightLightSecondaryContainer,
    onSecondaryContainer = MidnightLightOnSecondaryContainer,
    tertiary = MidnightLightTertiary,
    onTertiary = Color.White,
    tertiaryContainer = MidnightLightTertiaryContainer,
    onTertiaryContainer = MidnightLightOnTertiaryContainer,
    background = MidnightLightBackground,
    onBackground = MidnightLightOnCanvas,
    surface = MidnightLightSurface,
    onSurface = MidnightLightOnCanvas,
    surfaceVariant = MidnightLightSurfaceContainer,
    onSurfaceVariant = MidnightLightOnSurfaceVariant,
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = MidnightLightSurfaceContainerLow,
    surfaceContainer = MidnightLightSurfaceContainer,
    surfaceContainerHigh = MidnightLightSurfaceContainerHigh,
    surfaceContainerHighest = MidnightLightSurfaceContainerHighest,
    outline = MidnightLightOutline,
    outlineVariant = MidnightLightOutlineVariant
)

fun resolveGemiColorScheme(
    palette: AppColorPalette,
    darkTheme: Boolean
): ColorScheme {
    return when (palette) {
        AppColorPalette.HUNTER_GREEN_YELLOW_BLUE -> {
            if (darkTheme) HunterGreenDarkColorScheme else HunterGreenLightColorScheme
        }
        AppColorPalette.MIDNIGHT_BLUE_TEAL -> {
            if (darkTheme) MidnightTealDarkColorScheme else MidnightTealLightColorScheme
        }
    }
}

fun resolveGemiExtendedColors(
    palette: AppColorPalette,
    darkTheme: Boolean
): GemiExtendedColors {
    return when (palette) {
        AppColorPalette.HUNTER_GREEN_YELLOW_BLUE -> {
            if (darkTheme) {
                GemiExtendedColors(
                    palette = palette,
                    isDark = true,
                    wakeWordHighlight = HunterDarkWakeYellow,
                    onWakeWordHighlight = HunterDarkOnWakeYellow,
                    rmsPeakTick = HunterDarkWakeYellow,
                    headerAndCompactPill = HunterDarkSurfaceContainerHigh,
                    onHeaderAndCompactPill = HunterDarkOnCanvas,
                    micHighlightRing = HunterDarkWakeYellow
                )
            } else {
                GemiExtendedColors(
                    palette = palette,
                    isDark = false,
                    wakeWordHighlight = HunterLightWarmGold,
                    onWakeWordHighlight = HunterLightOnWarmGold,
                    rmsPeakTick = HunterLightWarmGold,
                    headerAndCompactPill = HunterLightHeaderGreen,
                    onHeaderAndCompactPill = Color.White,
                    micHighlightRing = HunterLightWarmGold
                )
            }
        }
        AppColorPalette.MIDNIGHT_BLUE_TEAL -> {
            if (darkTheme) {
                GemiExtendedColors(
                    palette = palette,
                    isDark = true,
                    wakeWordHighlight = MidnightDarkPrimary,
                    onWakeWordHighlight = MidnightDarkOnPrimary,
                    rmsPeakTick = MidnightDarkPrimary,
                    headerAndCompactPill = MidnightDarkSurfaceContainerHigh,
                    onHeaderAndCompactPill = MidnightDarkOnCanvas,
                    micHighlightRing = MidnightDarkSecondary
                )
            } else {
                GemiExtendedColors(
                    palette = palette,
                    isDark = false,
                    wakeWordHighlight = MidnightLightSecondary,
                    onWakeWordHighlight = MidnightLightOnSecondary,
                    rmsPeakTick = MidnightLightSecondary,
                    headerAndCompactPill = MidnightLightPrimary,
                    onHeaderAndCompactPill = Color.White,
                    micHighlightRing = MidnightLightSecondary
                )
            }
        }
    }
}

/**
 * Resolves a Material 3 [ColorScheme] from one of the 4 curated [GemiThemePalette] schemes.
 */
fun resolveChatPaletteColorScheme(
    palette: GemiThemePalette,
    darkTheme: Boolean
): ColorScheme {
    if (!darkTheme) {
        return when (palette) {
            GemiThemePalette.DEEP_SPACE -> MidnightTealLightColorScheme.copy(
                primary = Color(0xFF1565C0),
                onPrimary = Color.White,
                primaryContainer = Color(0xFFD8ECFF),
                onPrimaryContainer = Color(0xFF041E3A)
            )
            GemiThemePalette.SOLAR_FLARE -> MidnightTealLightColorScheme.copy(
                primary = Color(0xFFB45309),
                onPrimary = Color.White,
                primaryContainer = Color(0xFFFEF3C7),
                onPrimaryContainer = Color(0xFF451A03)
            )
            GemiThemePalette.EMERALD_CYBER -> HunterGreenLightColorScheme
            GemiThemePalette.MONOCHROME_MINIMAL -> lightColorScheme(
                primary = Color(0xFF0F172A),
                onPrimary = Color.White,
                primaryContainer = Color(0xFFE2E8F0),
                onPrimaryContainer = Color(0xFF0F172A),
                background = Color(0xFFF8FAFC),
                surface = Color(0xFFFFFFFF),
                onBackground = Color(0xFF0F172A),
                onSurface = Color(0xFF0F172A)
            )
        }
    }

    return darkColorScheme(
        primary = palette.primaryAccent,
        onPrimary = palette.onPrimaryAccent,
        primaryContainer = palette.userBubbleColor,
        onPrimaryContainer = palette.userBubbleText,
        secondary = palette.secondaryAccent,
        onSecondary = palette.onPrimaryAccent,
        secondaryContainer = palette.surfaceElevatedColor,
        onSecondaryContainer = palette.assistantBubbleText,
        tertiary = palette.secondaryAccent,
        onTertiary = palette.onPrimaryAccent,
        tertiaryContainer = palette.surfaceElevatedColor,
        onTertiaryContainer = palette.assistantBubbleText,
        background = palette.canvasColor,
        onBackground = palette.assistantBubbleText,
        surface = palette.surfaceColor,
        onSurface = palette.assistantBubbleText,
        surfaceVariant = palette.surfaceElevatedColor,
        onSurfaceVariant = palette.timestampColor,
        surfaceContainerLowest = palette.canvasColor,
        surfaceContainerLow = palette.surfaceColor,
        surfaceContainer = palette.surfaceColor,
        surfaceContainerHigh = palette.surfaceElevatedColor,
        surfaceContainerHighest = palette.surfaceElevatedColor,
        outline = palette.assistantBubbleBorder,
        outlineVariant = palette.assistantBubbleBorder.copy(alpha = 0.65f)
    )
}

@Composable
fun rememberAnimatedChatThemeColors(palette: GemiThemePalette): AnimatedChatThemeColors {
    val spec = tween<Color>(durationMillis = THEME_COLOR_TRANSITION_MS)
    val canvasColor by animateColorAsState(palette.canvasColor, spec, label = "chat_canvas")
    val surfaceColor by animateColorAsState(palette.surfaceColor, spec, label = "chat_surface")
    val surfaceElevatedColor by animateColorAsState(palette.surfaceElevatedColor, spec, label = "chat_elevated")
    val primaryAccent by animateColorAsState(palette.primaryAccent, spec, label = "chat_primary")
    val onPrimaryAccent by animateColorAsState(palette.onPrimaryAccent, spec, label = "chat_on_primary")
    val secondaryAccent by animateColorAsState(palette.secondaryAccent, spec, label = "chat_secondary")
    val userBubbleColor by animateColorAsState(palette.userBubbleColor, spec, label = "chat_user_bubble")
    val userBubbleBorder by animateColorAsState(palette.userBubbleBorder, spec, label = "chat_user_border")
    val userBubbleText by animateColorAsState(palette.userBubbleText, spec, label = "chat_user_text")
    val assistantBubbleColor by animateColorAsState(palette.assistantBubbleColor, spec, label = "chat_asst_bubble")
    val assistantBubbleBorder by animateColorAsState(palette.assistantBubbleBorder, spec, label = "chat_asst_border")
    val assistantBubbleText by animateColorAsState(palette.assistantBubbleText, spec, label = "chat_asst_text")
    val timestampColor by animateColorAsState(palette.timestampColor, spec, label = "chat_timestamp")
    val statusPillContainer by animateColorAsState(palette.statusPillContainer, spec, label = "chat_pill_bg")
    val statusPillBorder by animateColorAsState(palette.statusPillBorder, spec, label = "chat_pill_border")
    val statusPillAccent by animateColorAsState(palette.statusPillAccent, spec, label = "chat_pill_accent")
    val systemBarColor by animateColorAsState(palette.systemBarColor, spec, label = "chat_sysbar")

    return AnimatedChatThemeColors(
        palette = palette,
        canvasColor = canvasColor,
        surfaceColor = surfaceColor,
        surfaceElevatedColor = surfaceElevatedColor,
        primaryAccent = primaryAccent,
        onPrimaryAccent = onPrimaryAccent,
        secondaryAccent = secondaryAccent,
        userBubbleColor = userBubbleColor,
        userBubbleBorder = userBubbleBorder,
        userBubbleText = userBubbleText,
        assistantBubbleColor = assistantBubbleColor,
        assistantBubbleBorder = assistantBubbleBorder,
        assistantBubbleText = assistantBubbleText,
        timestampColor = timestampColor,
        statusPillContainer = statusPillContainer,
        statusPillBorder = statusPillBorder,
        statusPillAccent = statusPillAccent,
        systemBarColor = systemBarColor
    )
}

@Composable
private fun rememberAnimatedMaterialColorScheme(target: ColorScheme): ColorScheme {
    val spec = tween<Color>(durationMillis = THEME_COLOR_TRANSITION_MS)
    val primary by animateColorAsState(target.primary, spec, label = "m3_primary")
    val onPrimary by animateColorAsState(target.onPrimary, spec, label = "m3_onPrimary")
    val primaryContainer by animateColorAsState(target.primaryContainer, spec, label = "m3_primaryContainer")
    val onPrimaryContainer by animateColorAsState(target.onPrimaryContainer, spec, label = "m3_onPrimaryContainer")
    val secondary by animateColorAsState(target.secondary, spec, label = "m3_secondary")
    val onSecondary by animateColorAsState(target.onSecondary, spec, label = "m3_onSecondary")
    val secondaryContainer by animateColorAsState(target.secondaryContainer, spec, label = "m3_secondaryContainer")
    val onSecondaryContainer by animateColorAsState(target.onSecondaryContainer, spec, label = "m3_onSecondaryContainer")
    val background by animateColorAsState(target.background, spec, label = "m3_background")
    val onBackground by animateColorAsState(target.onBackground, spec, label = "m3_onBackground")
    val surface by animateColorAsState(target.surface, spec, label = "m3_surface")
    val onSurface by animateColorAsState(target.onSurface, spec, label = "m3_onSurface")
    val surfaceVariant by animateColorAsState(target.surfaceVariant, spec, label = "m3_surfaceVariant")
    val onSurfaceVariant by animateColorAsState(target.onSurfaceVariant, spec, label = "m3_onSurfaceVariant")
    val surfaceContainer by animateColorAsState(target.surfaceContainer, spec, label = "m3_surfaceContainer")
    val surfaceContainerHigh by animateColorAsState(target.surfaceContainerHigh, spec, label = "m3_surfaceContainerHigh")
    val outline by animateColorAsState(target.outline, spec, label = "m3_outline")

    return target.copy(
        primary = primary,
        onPrimary = onPrimary,
        primaryContainer = primaryContainer,
        onPrimaryContainer = onPrimaryContainer,
        secondary = secondary,
        onSecondary = onSecondary,
        secondaryContainer = secondaryContainer,
        onSecondaryContainer = onSecondaryContainer,
        background = background,
        onBackground = onBackground,
        surface = surface,
        onSurface = onSurface,
        surfaceVariant = surfaceVariant,
        onSurfaceVariant = onSurfaceVariant,
        surfaceContainer = surfaceContainer,
        surfaceContainerHigh = surfaceContainerHigh,
        outline = outline
    )
}

/**
 * Resolves the Telegram-style clickable link color (#3B9EFF Electric Blue in Hunter Green Dark,
 * #2CE5C6 Electric Teal in Midnight Dark, with accessible high-contrast Light variants).
 */
fun resolveTelegramLinkColor(
    palette: AppColorPalette,
    darkTheme: Boolean
): Color {
    return when (palette) {
        AppColorPalette.HUNTER_GREEN_YELLOW_BLUE -> {
            if (darkTheme) HunterDarkPrimary else HunterLightPrimary
        }
        AppColorPalette.MIDNIGHT_BLUE_TEAL -> {
            if (darkTheme) MidnightDarkPrimary else MidnightLightPrimary
        }
    }
}

/**
 * Resolves the Chrome Custom Tabs toolbar background color ARGB integer to match the active
 * Cyber-AMOLED (#0B1F16 / #0A1324) or Light (#F4F9F5 / #FDF9E7) Material 3 palette.
 */
fun resolveCustomTabsToolbarColorArgb(
    palette: AppColorPalette,
    darkTheme: Boolean
): Int {
    return when (palette) {
        AppColorPalette.HUNTER_GREEN_YELLOW_BLUE -> {
            if (darkTheme) 0xFF0B1F16.toInt() else 0xFFF4F9F5.toInt()
        }
        AppColorPalette.MIDNIGHT_BLUE_TEAL -> {
            if (darkTheme) 0xFF0A1324.toInt() else 0xFFFDF9E7.toInt()
        }
    }
}

@Composable
fun GeminiWakeTheme(
    appTheme: AppTheme = AppTheme.SYSTEM,
    colorPalette: AppColorPalette? = null,
    themeCustomizationState: ThemeCustomizationState? = null,
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    val persistedPalette by AppSettingsManager.appColorPalette.collectAsState()
    val persistedCustomization by ThemePreferenceRepository.themeState.collectAsState()
    val effectiveCustomization = themeCustomizationState ?: persistedCustomization
    val effectivePalette = colorPalette ?: persistedPalette

    val darkTheme = when (appTheme) {
        AppTheme.LIGHT -> false
        AppTheme.DARK -> true
        AppTheme.SYSTEM -> isSystemInDarkTheme()
    }

    val baseColorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        colorPalette != null -> resolveGemiColorScheme(
            palette = effectivePalette,
            darkTheme = darkTheme
        )
        themeCustomizationState != null -> resolveChatPaletteColorScheme(
            palette = effectiveCustomization.palette,
            darkTheme = darkTheme
        )
        else -> resolveGemiColorScheme(
            palette = effectivePalette,
            darkTheme = darkTheme
        )
    }

    val animatedColorScheme = rememberAnimatedMaterialColorScheme(baseColorScheme)
    val animatedChatColors = rememberAnimatedChatThemeColors(effectiveCustomization.palette)
    val extendedColors = resolveGemiExtendedColors(
        palette = effectivePalette,
        darkTheme = darkTheme
    )

    CompositionLocalProvider(
        LocalGemiExtendedColors provides extendedColors,
        LocalChatThemeColors provides animatedChatColors,
        LocalThemeCustomizationState provides effectiveCustomization
    ) {
        MaterialTheme(
            colorScheme = animatedColorScheme,
            typography = Typography,
            content = content
        )
    }
}
