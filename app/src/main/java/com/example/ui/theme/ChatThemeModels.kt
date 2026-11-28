package com.example.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import java.util.Locale
import kotlin.math.pow

/**
 * Curated 4-palette color architecture for the Gemi chat & chrome interface.
 * Persisted via Jetpack DataStore (`ThemePreferenceRepository`) without altering Room schema v29.
 */
@Immutable
enum class GemiThemePalette(
    val id: String,
    val displayName: String,
    val subtitle: String,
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
    val systemBarColor: Color,
    val primaryHex: String
) {
    DEEP_SPACE(
        id = "DEEP_SPACE",
        displayName = "Deep Space",
        subtitle = "AMOLED dark with electric blue",
        canvasColor = Color(0xFF050811),
        surfaceColor = Color(0xFF0B1221),
        surfaceElevatedColor = Color(0xFF131D33),
        primaryAccent = Color(0xFF3B9EFF),
        onPrimaryAccent = Color(0xFF031830),
        secondaryAccent = Color(0xFF60A5FA),
        userBubbleColor = Color(0xFF0F2D52),
        userBubbleBorder = Color(0xFF3B9EFF),
        userBubbleText = Color(0xFFF8FAFC),
        assistantBubbleColor = Color(0xFF0B1221),
        assistantBubbleBorder = Color(0xFF1E3A5F),
        assistantBubbleText = Color(0xFFF1F5F9),
        timestampColor = Color(0xFFCBD5E1),
        statusPillContainer = Color(0xEE0B1221),
        statusPillBorder = Color(0xFF3B9EFF),
        statusPillAccent = Color(0xFF3B9EFF),
        systemBarColor = Color(0xFF050811),
        primaryHex = "#3B9EFF"
    ),
    SOLAR_FLARE(
        id = "SOLAR_FLARE",
        displayName = "Solar Flare",
        subtitle = "Warm charcoal with warm amber",
        canvasColor = Color(0xFF14110F),
        surfaceColor = Color(0xFF1E1916),
        surfaceElevatedColor = Color(0xFF2B231E),
        primaryAccent = Color(0xFFF59E0B),
        onPrimaryAccent = Color(0xFF241600),
        secondaryAccent = Color(0xFFFBBF24),
        userBubbleColor = Color(0xFF3D280C),
        userBubbleBorder = Color(0xFFF59E0B),
        userBubbleText = Color(0xFFFFFBEB),
        assistantBubbleColor = Color(0xFF1E1916),
        assistantBubbleBorder = Color(0xFF574128),
        assistantBubbleText = Color(0xFFFEF3C7),
        timestampColor = Color(0xFFE7D8C5),
        statusPillContainer = Color(0xEE1E1916),
        statusPillBorder = Color(0xFFF59E0B),
        statusPillAccent = Color(0xFFF59E0B),
        systemBarColor = Color(0xFF14110F),
        primaryHex = "#F59E0B"
    ),
    EMERALD_CYBER(
        id = "EMERALD_CYBER",
        displayName = "Emerald Cyber",
        subtitle = "Deep slate with soft mint",
        canvasColor = Color(0xFF091513),
        surfaceColor = Color(0xFF102420),
        surfaceElevatedColor = Color(0xFF17332D),
        primaryAccent = Color(0xFF34D399),
        onPrimaryAccent = Color(0xFF02261B),
        secondaryAccent = Color(0xFF6EE7B7),
        userBubbleColor = Color(0xFF0F3D31),
        userBubbleBorder = Color(0xFF34D399),
        userBubbleText = Color(0xFFECFDF5),
        assistantBubbleColor = Color(0xFF102420),
        assistantBubbleBorder = Color(0xFF1F4E43),
        assistantBubbleText = Color(0xFFD1FAE5),
        timestampColor = Color(0xFFC7E6DC),
        statusPillContainer = Color(0xEE102420),
        statusPillBorder = Color(0xFF34D399),
        statusPillAccent = Color(0xFF34D399),
        systemBarColor = Color(0xFF091513),
        primaryHex = "#34D399"
    ),
    MONOCHROME_MINIMAL(
        id = "MONOCHROME_MINIMAL",
        displayName = "Monochrome Minimal",
        subtitle = "High-contrast slate & crisp silver",
        canvasColor = Color(0xFF0B0F17),
        surfaceColor = Color(0xFF161E2E),
        surfaceElevatedColor = Color(0xFF212C42),
        primaryAccent = Color(0xFFE2E8F0),
        onPrimaryAccent = Color(0xFF0B0F17),
        secondaryAccent = Color(0xFF94A3B8),
        userBubbleColor = Color(0xFF26334D),
        userBubbleBorder = Color(0xFFE2E8F0),
        userBubbleText = Color(0xFFFFFFFF),
        assistantBubbleColor = Color(0xFF161E2E),
        assistantBubbleBorder = Color(0xFF475569),
        assistantBubbleText = Color(0xFFF8FAFC),
        timestampColor = Color(0xFFCBD5E1),
        statusPillContainer = Color(0xEE161E2E),
        statusPillBorder = Color(0xFF94A3B8),
        statusPillAccent = Color(0xFFE2E8F0),
        systemBarColor = Color(0xFF0B0F17),
        primaryHex = "#E2E8F0"
    );

    companion object {
        fun fromId(raw: String?): GemiThemePalette {
            val cleaned = raw?.trim().orEmpty()
            if (cleaned.isEmpty()) return DEEP_SPACE

            entries.firstOrNull {
                it.id.equals(cleaned, ignoreCase = true) ||
                    it.name.equals(cleaned, ignoreCase = true) ||
                    it.displayName.equals(cleaned, ignoreCase = true)
            }?.let { return it }

            // Backward-compatible fallback mapping for legacy palette identifiers
            return when (cleaned.uppercase(Locale.US)) {
                "HUNTER_GREEN_YELLOW_BLUE",
                "EMERALD_FOREST" -> EMERALD_CYBER

                "SUNSET_AMBER",
                "ROSE_QUARTZ" -> SOLAR_FLARE

                "MIDNIGHT_SLATE" -> MONOCHROME_MINIMAL

                "MIDNIGHT_BLUE_TEAL",
                "OCEAN_CYAN",
                "ROYAL_VIOLET" -> DEEP_SPACE

                else -> {
                    val lower = cleaned.lowercase(Locale.US)
                    when {
                        "solar" in lower || "amber" in lower || "flare" in lower || "sunset" in lower -> SOLAR_FLARE
                        "emerald" in lower || "mint" in lower || "cyber" in lower || "hunter" in lower -> EMERALD_CYBER
                        "mono" in lower || "slate" in lower || "silver" in lower || "minimal" in lower -> MONOCHROME_MINIMAL
                        else -> DEEP_SPACE
                    }
                }
            }
        }
    }
}

/**
 * Curated zero-leak procedural Canvas wallpaper presets.
 */
@Immutable
enum class ChatWallpaperPreset(
    val id: String,
    val displayName: String,
    val subtitle: String
) {
    CLEAN_DEFAULT(
        id = "CLEAN_DEFAULT",
        displayName = "Clean Default",
        subtitle = "Pure adaptive palette canvas"
    ),
    DEEP_SPACE_NEBULA(
        id = "DEEP_SPACE_NEBULA",
        displayName = "Deep Space Nebula",
        subtitle = "Radial cosmic nebula & subtle starfield"
    ),
    FROSTED_GLASS(
        id = "FROSTED_GLASS",
        displayName = "Frosted Glass",
        subtitle = "Soft diagonal translucent sheen"
    ),
    CARBON_MESH(
        id = "CARBON_MESH",
        displayName = "Carbon Mesh",
        subtitle = "Precision dark geometric weave"
    ),
    TOPOGRAPHIC_LINES(
        id = "TOPOGRAPHIC_LINES",
        displayName = "Topographic Lines",
        subtitle = "Procedural elevation contour curves"
    );

    companion object {
        fun fromId(raw: String?): ChatWallpaperPreset {
            val cleaned = raw?.trim().orEmpty()
            if (cleaned.isEmpty()) return CLEAN_DEFAULT

            entries.firstOrNull {
                it.id.equals(cleaned, ignoreCase = true) ||
                    it.name.equals(cleaned, ignoreCase = true) ||
                    it.displayName.equals(cleaned, ignoreCase = true)
            }?.let { return it }

            return when (cleaned.uppercase(Locale.US)) {
                "DEFAULT" -> CLEAN_DEFAULT
                "NEBULA_GLOW" -> DEEP_SPACE_NEBULA
                "AURORA_MESH" -> FROSTED_GLASS
                "CYBER_GRID" -> CARBON_MESH
                "WARM_DUSK" -> TOPOGRAPHIC_LINES
                else -> CLEAN_DEFAULT
            }
        }
    }
}

/**
 * Immutable persisted Theme Customization state stored asynchronously in Jetpack DataStore.
 */
@Immutable
data class ThemeCustomizationState(
    val themeId: String = DEFAULT_THEME_ID,
    val paletteId: String = GemiThemePalette.DEEP_SPACE.id,
    val backgroundId: String = ChatWallpaperPreset.CLEAN_DEFAULT.id,
    val scrimOpacity: Float = DEFAULT_SCRIM_OPACITY
) {
    val palette: GemiThemePalette
        get() = GemiThemePalette.fromId(paletteId)

    val wallpaperPreset: ChatWallpaperPreset
        get() = ChatWallpaperPreset.fromId(backgroundId)

    val clampedScrimOpacity: Float
        get() = scrimOpacity.coerceIn(MIN_SCRIM_OPACITY, MAX_SCRIM_OPACITY)

    val appTheme: AppTheme
        get() = runCatching { AppTheme.valueOf(themeId.uppercase(Locale.US)) }.getOrDefault(AppTheme.DARK)

    fun normalized(): ThemeCustomizationState {
        val resolvedTheme = runCatching { AppTheme.valueOf(themeId.uppercase(Locale.US)).name }
            .getOrDefault(DEFAULT_THEME_ID)
        return copy(
            themeId = resolvedTheme,
            paletteId = GemiThemePalette.fromId(paletteId).id,
            backgroundId = ChatWallpaperPreset.fromId(backgroundId).id,
            scrimOpacity = scrimOpacity.coerceIn(MIN_SCRIM_OPACITY, MAX_SCRIM_OPACITY)
        )
    }

    companion object {
        const val DEFAULT_THEME_ID = "DARK"
        const val DEFAULT_SCRIM_OPACITY = 0.62f
        const val MIN_SCRIM_OPACITY = 0.25f
        const val MAX_SCRIM_OPACITY = 0.85f
    }
}

/**
 * WCAG 2.1 contrast helper verifying strict AAA readability (>= 7.0:1) over scrim-dimmed canvases.
 */
object ThemeContrastUtils {
    const val WCAG_AA_NORMAL_TEXT = 4.5
    const val WCAG_AAA_NORMAL_TEXT = 7.0

    fun relativeLuminance(color: Color): Double {
        fun linearize(channel: Float): Double {
            val c = channel.toDouble().coerceIn(0.0, 1.0)
            return if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        }
        val r = linearize(color.red)
        val g = linearize(color.green)
        val b = linearize(color.blue)
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    fun compositeOver(foreground: Color, background: Color): Color {
        val alpha = foreground.alpha.coerceIn(0f, 1f)
        val invAlpha = 1f - alpha
        return Color(
            red = foreground.red * alpha + background.red * invAlpha,
            green = foreground.green * alpha + background.green * invAlpha,
            blue = foreground.blue * alpha + background.blue * invAlpha,
            alpha = 1f
        )
    }

    fun contrastRatio(foreground: Color, background: Color): Double {
        val fgResolved = if (foreground.alpha < 1f) compositeOver(foreground, background) else foreground
        val l1 = relativeLuminance(fgResolved)
        val l2 = relativeLuminance(background)
        val lighter = maxOf(l1, l2)
        val darker = minOf(l1, l2)
        return (lighter + 0.05) / (darker + 0.05)
    }

    fun effectiveScrimmedBackground(
        palette: GemiThemePalette,
        scrimOpacity: Float
    ): Color {
        val scrim = Color(0xFF04070D).copy(
            alpha = scrimOpacity.coerceIn(
                ThemeCustomizationState.MIN_SCRIM_OPACITY,
                ThemeCustomizationState.MAX_SCRIM_OPACITY
            )
        )
        return compositeOver(scrim, palette.canvasColor)
    }
}
