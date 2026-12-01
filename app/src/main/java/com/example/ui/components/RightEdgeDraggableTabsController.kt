package com.example.ui.components

import androidx.compose.runtime.Immutable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

enum class RightEdgeTabId {
    NEXUS,
    CATEGORIES
}

@Immutable
data class RightEdgeTabVerticalLayout(
    val nexusOffsetYPx: Int,
    val categoriesOffsetYPx: Int,
    val nexusNormalizedY: Float,
    val categoriesNormalizedY: Float
)

/**
 * Explicit compact phone-landscape detector calibrated for handheld devices such as
 * Samsung Galaxy Note 20 5G (`SM-N981U`, `915dp x 412dp` landscape) vs true tablets
 * such as Lenovo IdeaTab Gen 2 (`TB336FU`, `800dp x 1280dp` / `1280dp x 800dp`).
 */
fun isCompactPhoneLandscape(maxWidth: Dp, maxHeight: Dp): Boolean {
    return maxHeight < 500.dp && maxWidth > maxHeight
}

/**
 * True only on genuine medium/expanded multi-pane tablets (`width >= 600dp && height >= 500dp`),
 * preventing Galaxy Note 20 5G landscape (`915x412dp`) from rendering oversized stacked tablet headers.
 */
fun isTrueTabletViewport(maxWidth: Dp, maxHeight: Dp): Boolean {
    return maxWidth >= 600.dp && maxHeight >= 500.dp
}

/**
 * Resolves viewport-clamped, mutually non-overlapping vertical Y-offsets (in pixels) for the
 * right-edge `Nexus` and `Categories` collapsible tabs.
 *
 * Guarantees:
 * 1. Neither tab ever overlaps the Top App Bar (`>= topSafeMarginPx`) or the Bottom Status Dock / Composer
 *    (`<= containerHeightPx - bottomSafeMarginPx - tabHeightPx`).
 * 2. Both tabs maintain at least [minSeparationGapPx] vertical separation when both are visible;
 *    when [activeDraggedTab] moves into the sibling's bounds, it pushes the sibling within safe bounds
 *    and clamps cleanly if the sibling hits the top or bottom safe margin.
 */
object RightEdgeDraggableTabsResolver {

    const val DEFAULT_NEXUS_NORM_Y: Float = 0.22f
    const val DEFAULT_CATEGORIES_NORM_Y: Float = 0.56f

    fun resolveVerticalOffsetsPx(
        containerHeightPx: Int,
        nexusTabHeightPx: Int,
        categoriesTabHeightPx: Int,
        nexusNormY: Float,
        categoriesNormY: Float,
        topSafeMarginPx: Int,
        bottomSafeMarginPx: Int,
        minSeparationGapPx: Int,
        isNexusVisible: Boolean = true,
        isCategoriesVisible: Boolean = true,
        activeDraggedTab: RightEdgeTabId? = null
    ): RightEdgeTabVerticalLayout {
        val safeContainerH = containerHeightPx.coerceAtLeast(160)
        val safeTop = topSafeMarginPx.coerceAtLeast(0)
        val safeBottom = bottomSafeMarginPx.coerceAtLeast(0)
        val safeGap = minSeparationGapPx.coerceAtLeast(4)

        val safeNexusH = nexusTabHeightPx.coerceAtLeast(48)
        val safeCategoriesH = categoriesTabHeightPx.coerceAtLeast(48)

        val nexusMaxY = (safeContainerH - safeBottom - safeNexusH).coerceAtLeast(safeTop)
        val catMaxY = (safeContainerH - safeBottom - safeCategoriesH).coerceAtLeast(safeTop)

        val cleanNexusNorm = if (nexusNormY.isFinite()) nexusNormY.coerceIn(0f, 1f) else DEFAULT_NEXUS_NORM_Y
        val cleanCatNorm = if (categoriesNormY.isFinite()) categoriesNormY.coerceIn(0f, 1f) else DEFAULT_CATEGORIES_NORM_Y

        var nexusY = (safeTop + ((nexusMaxY - safeTop) * cleanNexusNorm)).roundToInt().coerceIn(safeTop, nexusMaxY)
        var catY = (safeTop + ((catMaxY - safeTop) * cleanCatNorm)).roundToInt().coerceIn(safeTop, catMaxY)

        if (isNexusVisible && isCategoriesVisible) {
            val overlaps = { ny: Int, cy: Int ->
                val nBottom = ny + safeNexusH + safeGap
                val cBottom = cy + safeCategoriesH + safeGap
                ny < cBottom && cy < nBottom
            }

            if (overlaps(nexusY, catY)) {
                when (activeDraggedTab) {
                    RightEdgeTabId.NEXUS -> {
                        val nexusCenter = nexusY + safeNexusH / 2
                        val catCenter = catY + safeCategoriesH / 2
                        if (nexusCenter <= catCenter) {
                            // Push Categories down first; if Categories bottoms out, clamp Nexus above it
                            val pushedCatY = (nexusY + safeNexusH + safeGap).coerceIn(safeTop, catMaxY)
                            catY = pushedCatY
                            if (overlaps(nexusY, catY)) {
                                val aboveCat = catY - safeGap - safeNexusH
                                nexusY = if (aboveCat >= safeTop) {
                                    aboveCat
                                } else {
                                    (catY + safeCategoriesH + safeGap).coerceIn(safeTop, nexusMaxY)
                                }
                            }
                        } else {
                            // Push Categories up first; if Categories tops out, clamp Nexus below it
                            val pushedCatY = (nexusY - safeGap - safeCategoriesH).coerceIn(safeTop, catMaxY)
                            catY = pushedCatY
                            if (overlaps(nexusY, catY)) {
                                val belowCat = catY + safeCategoriesH + safeGap
                                nexusY = if (belowCat <= nexusMaxY) {
                                    belowCat
                                } else {
                                    (catY - safeGap - safeNexusH).coerceIn(safeTop, nexusMaxY)
                                }
                            }
                        }
                    }

                    RightEdgeTabId.CATEGORIES -> {
                        val nexusCenter = nexusY + safeNexusH / 2
                        val catCenter = catY + safeCategoriesH / 2
                        if (catCenter >= nexusCenter) {
                            // Push Nexus up first; if Nexus tops out, clamp Categories below it
                            val pushedNexusY = (catY - safeGap - safeNexusH).coerceIn(safeTop, nexusMaxY)
                            nexusY = pushedNexusY
                            if (overlaps(nexusY, catY)) {
                                val belowNexus = nexusY + safeNexusH + safeGap
                                catY = if (belowNexus <= catMaxY) {
                                    belowNexus
                                } else {
                                    (nexusY - safeGap - safeCategoriesH).coerceIn(safeTop, catMaxY)
                                }
                            }
                        } else {
                            // Push Nexus down first; if Nexus bottoms out, clamp Categories above it
                            val pushedNexusY = (catY + safeCategoriesH + safeGap).coerceIn(safeTop, nexusMaxY)
                            nexusY = pushedNexusY
                            if (overlaps(nexusY, catY)) {
                                val aboveNexus = nexusY - safeGap - safeCategoriesH
                                catY = if (aboveNexus >= safeTop) {
                                    aboveNexus
                                } else {
                                    (nexusY + safeNexusH + safeGap).coerceIn(safeTop, catMaxY)
                                }
                            }
                        }
                    }

                    null -> {
                        // Passive layout resolution: keep Nexus above Categories when default/close, otherwise preserve order
                        if (nexusY <= catY) {
                            val placedCat = nexusY + safeNexusH + safeGap
                            if (placedCat <= catMaxY) {
                                catY = placedCat
                            } else {
                                catY = catMaxY
                                nexusY = (catY - safeGap - safeNexusH).coerceIn(safeTop, nexusMaxY)
                            }
                        } else {
                            val placedNexus = catY + safeCategoriesH + safeGap
                            if (placedNexus <= nexusMaxY) {
                                nexusY = placedNexus
                            } else {
                                nexusY = nexusMaxY
                                catY = (nexusY - safeGap - safeCategoriesH).coerceIn(safeTop, catMaxY)
                            }
                        }
                    }
                }
            }
        }

        val resolvedNexusNorm = if (nexusMaxY > safeTop) {
            ((nexusY - safeTop).toFloat() / (nexusMaxY - safeTop).toFloat()).coerceIn(0f, 1f)
        } else {
            DEFAULT_NEXUS_NORM_Y
        }
        val resolvedCatNorm = if (catMaxY > safeTop) {
            ((catY - safeTop).toFloat() / (catMaxY - safeTop).toFloat()).coerceIn(0f, 1f)
        } else {
            DEFAULT_CATEGORIES_NORM_Y
        }

        return RightEdgeTabVerticalLayout(
            nexusOffsetYPx = nexusY,
            categoriesOffsetYPx = catY,
            nexusNormalizedY = resolvedNexusNorm,
            categoriesNormalizedY = resolvedCatNorm
        )
    }

    fun pixelYToNormalized(
        pixelY: Float,
        containerHeightPx: Int,
        tabHeightPx: Int,
        topSafeMarginPx: Int,
        bottomSafeMarginPx: Int
    ): Float {
        val safeTop = topSafeMarginPx.coerceAtLeast(0)
        val maxY = (containerHeightPx.coerceAtLeast(160) - bottomSafeMarginPx.coerceAtLeast(0) - tabHeightPx.coerceAtLeast(48))
            .coerceAtLeast(safeTop)
        if (maxY <= safeTop) return 0.5f
        return ((pixelY - safeTop) / (maxY - safeTop).toFloat()).coerceIn(0f, 1f)
    }
}
