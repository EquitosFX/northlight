package app.tvplayer.ui.components

import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import kotlin.math.roundToInt

/**
 * The background colour fade (top-left to bottom-right through [colors]), painted once into a
 * picture and copied to the screen each frame.
 *
 * Working the fade out afresh on every frame cost the Chromecast's graphics chip about 13 ms of the
 * 17 ms it has per frame: the speed test moved down the Films categories at 27 ms a frame with the
 * fade and 14 ms with a plain colour, which took late frames from 40% to 1%. Copying a ready picture
 * costs about the same as a plain colour. It looks the same: same colours, same diagonal, smoothed
 * (dithered) so the fade shows no bands. The picture is painted again only when the screen size or
 * the theme changes.
 */
fun Modifier.paintedFade(colors: List<Color>): Modifier = this then PaintedFadeElement(colors)

private data class PaintedFadeElement(val colors: List<Color>) : ModifierNodeElement<PaintedFadeNode>() {
    override fun create() = PaintedFadeNode(colors)

    override fun update(node: PaintedFadeNode) {
        if (node.colors != colors) {
            node.colors = colors
            node.picture = null
            node.invalidateDraw()
        }
    }
}

private class PaintedFadeNode(var colors: List<Color>) : Modifier.Node(), DrawModifierNode {
    var picture: ImageBitmap? = null

    override fun ContentDrawScope.draw() {
        val width = size.width.roundToInt()
        val height = size.height.roundToInt()
        if (width > 0 && height > 0) {
            val ready = picture?.takeIf { it.width == width && it.height == height }
                ?: paint(width, height).also { picture = it }
            drawImage(ready)
        }
        drawContent()
    }

    override fun onDetach() {
        picture = null
    }

    private fun paint(width: Int, height: Int): ImageBitmap {
        val bitmap = android.graphics.Bitmap.createBitmap(width, height, android.graphics.Bitmap.Config.ARGB_8888)
        val paint = android.graphics.Paint().apply {
            isDither = true
            shader = android.graphics.LinearGradient(
                0f, 0f, width.toFloat(), height.toFloat(),
                colors.map { it.toArgb() }.toIntArray(), null,
                android.graphics.Shader.TileMode.CLAMP,
            )
        }
        android.graphics.Canvas(bitmap).drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
        bitmap.prepareToDraw()
        return bitmap.asImageBitmap()
    }
}
