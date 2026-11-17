package androidx.compose.material.icons.automirrored.filled

import androidx.compose.material.icons.Icons
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.DefaultFillType
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp
import java.util.concurrent.ConcurrentHashMap

private val extendedIconCache = ConcurrentHashMap<String, ImageVector>()

internal fun cachedExtendedIcon(
    name: String,
    autoMirror: Boolean = false,
    vararg svgPaths: String
): ImageVector = extendedIconCache.getOrPut(name) {
    val builder = ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
        autoMirror = autoMirror
    )
    val fillBrush = SolidColor(Color.Black)
    for (svg in svgPaths) {
        builder.addPath(
            pathData = PathParser().parsePathString(svg).toNodes(),
            pathFillType = DefaultFillType,
            fill = fillBrush,
            fillAlpha = 1f,
            strokeAlpha = 1f
        )
    }
    builder.build()
}

val Icons.AutoMirrored.Filled.OpenInNew: ImageVector
    get() = cachedExtendedIcon("AutoMirrored.Filled.OpenInNew", true, "M 19 19 H 5 V 5 h 7 V 3 H 5 c -1.11 0 -2 0.9 -2 2 v 14 c 0 1.1 0.89 2 2 2 h 14 c 1.1 0 2 -0.9 2 -2 v -7 h -2 v 7 Z M 14 3 v 2 h 3.59 l -9.83 9.83 l 1.41 1.41 L 19 6.41 V 10 h 2 V 3 h -7 Z")

val Icons.AutoMirrored.Filled.Sort: ImageVector
    get() = cachedExtendedIcon("AutoMirrored.Filled.Sort", true, "M 3 18 h 6 v -2 L 3 16 v 2 Z M 3 6 v 2 h 18 L 21 6 L 3 6 Z M 3 13 h 12 v -2 L 3 11 v 2 Z")

val Icons.AutoMirrored.Filled.VolumeOff: ImageVector
    get() = cachedExtendedIcon("AutoMirrored.Filled.VolumeOff", true, "M 16.5 12 c 0 -1.77 -1.02 -3.29 -2.5 -4.03 v 2.21 l 2.45 2.45 c 0.03 -0.2 0.05 -0.41 0.05 -0.63 Z M 19 12 c 0 0.94 -0.2 1.82 -0.54 2.64 l 1.51 1.51 C 20.63 14.91 21 13.5 21 12 c 0 -4.28 -2.99 -7.86 -7 -8.77 v 2.06 c 2.89 0.86 5 3.54 5 6.71 Z M 4.27 3 L 3 4.27 L 7.73 9 L 3 9 v 6 h 4 l 5 5 v -6.73 l 4.25 4.25 c -0.67 0.52 -1.42 0.93 -2.25 1.18 v 2.06 c 1.38 -0.31 2.63 -0.95 3.69 -1.81 L 19.73 21 L 21 19.73 l -9 -9 L 4.27 3 Z M 12 4 L 9.91 6.09 L 12 8.18 L 12 4 Z")

val Icons.AutoMirrored.Filled.VolumeUp: ImageVector
    get() = cachedExtendedIcon("AutoMirrored.Filled.VolumeUp", true, "M 3 9 v 6 h 4 l 5 5 L 12 4 L 7 9 L 3 9 Z M 16.5 12 c 0 -1.77 -1.02 -3.29 -2.5 -4.03 v 8.05 c 1.48 -0.73 2.5 -2.25 2.5 -4.02 Z M 14 3.23 v 2.06 c 2.89 0.86 5 3.54 5 6.71 s -2.11 5.85 -5 6.71 v 2.06 c 4.01 -0.91 7 -4.49 7 -8.77 s -2.99 -7.86 -7 -8.77 Z")

val Icons.AutoMirrored.Filled.Chat: ImageVector
    get() = cachedExtendedIcon("AutoMirrored.Filled.Chat", true, "M 20 2 H 4 c -1.1 0 -1.99 0.9 -1.99 2 L 2 22 l 4 -4 h 14 c 1.1 0 2 -0.9 2 -2 V 4 c 0 -1.1 -0.9 -2 -2 -2 Z M 6 9 h 12 v 2 H 6 V 9 Z m 8 5 H 6 v -2 h 8 v 2 Z m 4 -6 H 6 V 6 h 12 v 2 Z")

val Icons.AutoMirrored.Filled.NoteAdd: ImageVector
    get() = cachedExtendedIcon("AutoMirrored.Filled.NoteAdd", true, "M 14 2 H 6 c -1.1 0 -1.99 0.9 -1.99 2 L 4 20 c 0 1.1 0.89 2 1.99 2 H 18 c 1.1 0 2 -0.9 2 -2 V 8 l -6 -6 Z m 2 14 h -3 v 3 h -2 v -3 H 8 v -2 h 3 v -3 h 2 v 3 h 3 v 2 Z m -3 -7 V 3.5 L 18.5 9 H 13 Z")

