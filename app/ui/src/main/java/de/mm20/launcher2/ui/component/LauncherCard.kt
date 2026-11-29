package de.mm20.launcher2.ui.component

import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import de.mm20.launcher2.ui.locals.LocalDarkTheme
import de.mm20.launcher2.ui.starship.LocalWallpaperHazeState
import de.mm20.launcher2.ui.theme.transparency.transparency
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.hazeBlur

@Composable
fun LauncherCard(
    modifier: Modifier = Modifier,
    elevation: Dp = 2.dp,
    backgroundOpacity: Float = MaterialTheme.transparency.surface,
    shape: Shape = MaterialTheme.shapes.medium,
    color: Color = MaterialTheme.colorScheme.surface.copy(
        alpha = backgroundOpacity.coerceIn(
            0f,
            1f
        )
    ),
    content: @Composable () -> Unit = {}
) {
    val isDark = LocalDarkTheme.current
    // Top-lit specular frosted glass hairline border (Omarchnix / macOS cut-glass feel)
    val glassBorder = if (backgroundOpacity in 0.05f..0.99f) {
        BorderStroke(
            width = 1.dp,
            brush = if (isDark) {
                Brush.verticalGradient(
                    colorStops = arrayOf(
                        0.0f to Color.White.copy(alpha = 0.22f),
                        0.35f to Color.White.copy(alpha = 0.09f),
                        1.0f to Color.White.copy(alpha = 0.04f),
                    )
                )
            } else {
                Brush.verticalGradient(
                    colorStops = arrayOf(
                        0.0f to Color.White.copy(alpha = 0.72f),
                        0.35f to Color(0xFF111318).copy(alpha = 0.08f),
                        1.0f to Color(0xFF111318).copy(alpha = 0.14f),
                    )
                )
            },
        )
    } else {
        null
    }
    val wallHaze = LocalWallpaperHazeState.current
    val useWallHaze = wallHaze != null && backgroundOpacity in 0.05f..0.95f
    Surface(
        modifier = if (useWallHaze) {
            modifier
                .clip(shape)
                .hazeBlur(
                    input = HazeInput.Backdrop(wallHaze!!),
                    style = dev.chrisbanes.haze.blur.HazeBlurStyle {
                        backgroundColor(color)
                        blurRadius(20.dp)
                        colorEffects(listOf(dev.chrisbanes.haze.blur.HazeColorEffect.tint(color)))
                    },
                )
        } else {
            modifier
        },
        shape = shape,
        content = content,
        contentColor = MaterialTheme.colorScheme.onSurface,
        color = if (useWallHaze) Color.Transparent else color,
        border = glassBorder,
        shadowElevation = if (backgroundOpacity == 1f) elevation else 0.dp,
        tonalElevation = if (backgroundOpacity == 1f) elevation else 0.dp,
    )
}