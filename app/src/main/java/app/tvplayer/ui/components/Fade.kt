package app.tvplayer.ui.components

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.IntSize
import kotlin.math.roundToInt

/**
 * Fades artwork out to nothing on its left and bottom edges, so it melts into whatever is behind it
 * rather than ending in a visible line. [solidFrom] is how far across it becomes fully visible,
 * [solidUntil] how far down it stays fully visible.
 */
fun Modifier.fadeIntoBackground(
    solidFrom: Float = 0.45f,
    solidUntil: Float = 0.5f,
    /** How strongly all of it shows. Changing it doesn't draw the picture or its edges again. */
    strength: (() -> Float)? = null,
): Modifier =
    graphicsLayer {
        compositingStrategy = CompositingStrategy.Offscreen
        if (strength != null) alpha = strength()
    }
        .drawWithContent {
            drawContent()
            // From ready strips, stretched, rather than two fades worked out again on every frame the picture
            // changes (it crosses to the next one while the row below is still sliding).
            val whole = IntSize(size.width.roundToInt(), size.height.roundToInt())
            drawImage(fadeStrip(vertical = false, solidFrom), dstSize = whole, blendMode = BlendMode.DstIn)
            drawImage(fadeStrip(vertical = true, solidUntil), dstSize = whole, blendMode = BlendMode.DstIn)
        }
