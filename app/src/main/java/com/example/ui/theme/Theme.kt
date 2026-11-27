package com.example.ui.theme

import android.os.Build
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

val LocalGemiExtendedColors = staticCompositionLocalOf {
    resolveGemiExtendedColors(
        palette = AppColorPalette.HUNTER_GREEN_YELLOW_BLUE,
        darkTheme = true
    )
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
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    val persistedPalette by AppSettingsManager.appColorPalette.collectAsState()
    val effectivePalette = colorPalette ?: persistedPalette

    val darkTheme = when (appTheme) {
        AppTheme.LIGHT -> false
        AppTheme.DARK -> true
        AppTheme.SYSTEM -> isSystemInDarkTheme()
    }

    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        else -> resolveGemiColorScheme(
            palette = effectivePalette,
            darkTheme = darkTheme
        )
    }

    val extendedColors = resolveGemiExtendedColors(
        palette = effectivePalette,
        darkTheme = darkTheme
    )

    CompositionLocalProvider(LocalGemiExtendedColors provides extendedColors) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = Typography,
            content = content
        )
    }
}
