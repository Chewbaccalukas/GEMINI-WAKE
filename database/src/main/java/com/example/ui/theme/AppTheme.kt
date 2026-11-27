package com.example.ui.theme

import java.util.Locale

enum class AppTheme(val displayName: String) {
    LIGHT("Light"),
    DARK("Dark"),
    SYSTEM("System")
}

/**
 * User-selectable Material 3 color palettes for Gemi Wake up.
 * Persisted in [com.example.util.AppSettingsManager] without modifying Room schema v29.
 */
enum class AppColorPalette(
    val displayTitle: String,
    val subtitle: String,
    val shortBadge: String
) {
    HUNTER_GREEN_YELLOW_BLUE(
        displayTitle = "Hunter Green, Yellow & Blue",
        subtitle = "Default • Deep Hunter Green canvas, Electric/Royal Blue controls & Warm Sunlit Gold peaks",
        shortBadge = "DEFAULT"
    ),
    MIDNIGHT_BLUE_TEAL(
        displayTitle = "Midnight Blue & Teal",
        subtitle = "Alternate • Deep Midnight Blue / Soft Light Yellow canvas & Electric/Deep Teal controls",
        shortBadge = "ALTERNATE"
    );

    companion object {
        fun fromName(raw: String?): AppColorPalette {
            val cleaned = raw?.trim().orEmpty()
            if (cleaned.isEmpty()) return HUNTER_GREEN_YELLOW_BLUE
            return entries.firstOrNull {
                it.name.equals(cleaned, ignoreCase = true) ||
                    it.displayTitle.equals(cleaned, ignoreCase = true)
            } ?: when {
                cleaned.lowercase(Locale.US).contains("midnight") ||
                    cleaned.lowercase(Locale.US).contains("teal") -> MIDNIGHT_BLUE_TEAL
                else -> HUNTER_GREEN_YELLOW_BLUE
            }
        }
    }
}
