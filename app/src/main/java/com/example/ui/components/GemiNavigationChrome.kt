package com.example.ui.components

import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.haptics.HapticConstantKind
import com.example.haptics.HapticFeedbackManager

/**
 * Shared AMOLED Obsidian / Electric Cyan / Signal Emerald design tokens used across
 * secondary navigation chrome and compact adaptive layouts on Samsung Galaxy Note 20 5G
 * (`412x915dp` / `915x412dp`) and Lenovo IdeaTab Gen 2 (`800x1280dp` / `1280x800dp`).
 */
object GemiObsidianChromeTokens {
    val ObsidianSurface: Color = Color(0xFF0A0D12)
    val ElevatedObsidian: Color = Color(0xFF111722)
    val HairlineBorder: Color = Color(0xFF1E293B)
    val ElectricCyan: Color = Color(0xFF00E5FF)
    val SignalEmerald: Color = Color(0xFF10B981)
    val CompactLandscapeTopBarHeight: Dp = 52.dp
    val TabletReadableMaxWidth: Dp = 840.dp
}

/**
 * Returns `true` when the active window is a short phone landscape viewport such as
 * Samsung Galaxy Note 20 5G (`915x412dp`), without misclassifying true tablets like
 * Lenovo IdeaTab Gen 2 (`800x1280dp` / `1280x800dp`).
 */
@Composable
fun isCompactPhoneLandscapeWindow(): Boolean {
    val cfg = LocalConfiguration.current
    return isCompactPhoneLandscape(
        maxWidth = cfg.screenWidthDp.dp,
        maxHeight = cfg.screenHeightDp.dp
    )
}

/**
 * Returns a compact `52.dp` top-bar height on short phone landscape viewports (`915x412dp`)
 * while preserving `>= 48.dp` touch targets, and standard Material 3 height elsewhere.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun rememberAdaptiveTopBarExpandedHeight(): Dp {
    return if (isCompactPhoneLandscapeWindow()) {
        GemiObsidianChromeTokens.CompactLandscapeTopBarHeight
    } else {
        TopAppBarDefaults.TopAppBarExpandedHeight
    }
}

/**
 * Constrains content width cleanly on tablet viewports (Lenovo IdeaTab Gen 2 `800x1280dp` &
 * `1280x800dp`) while remaining full-width on handheld devices (Galaxy Note 20 5G).
 */
fun Modifier.gemiAdaptiveReadableWidth(
    maxWidth: Dp = GemiObsidianChromeTokens.TabletReadableMaxWidth
): Modifier = this
    .widthIn(max = maxWidth)
    .fillMaxWidth()

/**
 * Standardized, accessible (`>= 48.dp`) secondary-screen back arrow button wired to
 * [HapticFeedbackManager.triggerUiGestureTick] for synchronized Note 20 5G LRA tick and
 * Lenovo IdeaTab Gen 2 ERM / Electric Cyan (`#00E5FF`) visual halo feedback.
 */
@Composable
fun GemiSecondaryBackButton(
    onBack: () -> Unit,
    testTag: String,
    contentDescription: String = "Back",
    hapticLabel: String = "Navigate Back",
    tint: Color = MaterialTheme.colorScheme.onSurface,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val view = LocalView.current
    IconButton(
        onClick = {
            HapticFeedbackManager.triggerUiGestureTick(
                context = context,
                constantKind = HapticConstantKind.CLOCK_TICK,
                triggerLabel = hapticLabel,
                view = view
            )
            onBack()
        },
        modifier = modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .minimumInteractiveComponentSize()
            .testTag(testTag)
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
            contentDescription = contentDescription,
            tint = tint
        )
    }
}
