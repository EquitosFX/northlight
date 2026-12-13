package app.tvplayer.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp

/**
 * A frosted-glass panel over the picture: the theme's colour, see-through enough to show what's behind,
 * with a soft light across the top and a fine bright edge, like the glass panels of the newer TV apps.
 * (A real blur of the video behind isn't possible on these boxes, so the tint does the work; it costs
 * no more to draw than the solid panels it replaces.) [solid] is how opaque the tint is.
 */
fun Modifier.glass(tint: Color, shape: Shape = RectangleShape, solid: Float = 0.74f, edge: Boolean = true): Modifier = this
    .clip(shape)
    .background(Brush.verticalGradient(listOf(tint.copy(alpha = (solid + 0.08f).coerceAtMost(1f)), tint.copy(alpha = solid))), shape)
    .background(Brush.verticalGradient(0f to Color.White.copy(alpha = 0.09f), 0.4f to Color.Transparent), shape)
    .then(
        if (edge) Modifier.border(1.dp, Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.24f), Color.White.copy(alpha = 0.05f))), shape) else Modifier,
    )
