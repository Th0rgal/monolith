package de.mm20.launcher2.ui.component

import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import de.mm20.launcher2.ui.locals.LocalDarkTheme
import de.mm20.launcher2.ui.theme.transparency.transparency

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
    val glassBorder = if (backgroundOpacity in 0.05f..0.99f) {
        BorderStroke(
            width = 1.dp,
            color = if (isDark) Color.White.copy(alpha = 0.11f) else Color(0xFF111318).copy(alpha = 0.09f),
        )
    } else {
        null
    }
    Surface(
        modifier = modifier,
        shape = shape,
        content = content,
        contentColor = MaterialTheme.colorScheme.onSurface,
        color = color,
        border = glassBorder,
        shadowElevation = if (backgroundOpacity == 1f) elevation else 0.dp,
        tonalElevation = if (backgroundOpacity == 1f) elevation else 0.dp,
    )
}