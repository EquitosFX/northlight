package app.tvplayer.ui.components

import android.graphics.Bitmap
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import app.tvplayer.ui.theme.drawGlows
import app.tvplayer.ui.theme.drawStillSnow
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the Christmas theme adds to the painted background. */
enum class FadeExtras {
    NONE,

    /** The red and green glows, which never move (the snow falls in front of them). */
    GLOWS,

    /** The glows and the snow too, on boxes where it keeps still. */
    STILL_SNOW,
}

/**
 * The background colour fade (top-left to bottom-right through [colors], or straight down), painted once
 * into a picture and copied to the screen each frame.
 *
 * Working the fade out afresh on every frame cost the Chromecast's graphics chip about 13 ms of the
 * 17 ms it has per frame: the speed test moved down the Films categories at 27 ms a frame with the
 * fade and 14 ms with a plain colour, which took late frames from 40% to 1%. Copying a ready picture
 * costs about the same as a plain colour. It looks the same: same colours, same diagonal, smoothed
 * (dithered) so the fade shows no bands. The picture is painted again only when the screen size or
 * the theme changes, away from the screen's own thread (the fade is drawn the slow way for the moment
 * until it's ready, so nothing waits for it as Skyfall opens).
 *
 * The Christmas theme's glows were two more such fades, each most of the screen: they go in the picture
 * too, and so does its snow on boxes where that keeps still ([extras]).
 */
fun Modifier.paintedFade(colors: List<Color>, vertical: Boolean = false, extras: FadeExtras = FadeExtras.NONE): Modifier =
    this then PaintedFadeElement(colors, vertical, extras)

private data class PaintedFadeElement(val colors: List<Color>, val vertical: Boolean, val extras: FadeExtras) : ModifierNodeElement<PaintedFadeNode>() {
    override fun create() = PaintedFadeNode(this)

    override fun update(node: PaintedFadeNode) = node.show(this)
}

private class PaintedFadeNode(private var what: PaintedFadeElement) : Modifier.Node(), DrawModifierNode {
    private var picture: ImageBitmap? = null
    private var painting: Job? = null
    private var paintingFor = IntSize.Zero

    fun show(new: PaintedFadeElement) {
        if (new == what) return
        what = new
        forget()
        invalidateDraw()
    }

    private fun forget() {
        painting?.cancel()
        painting = null
        picture = null
    }

    override fun ContentDrawScope.draw() {
        val width = size.width.roundToInt()
        val height = size.height.roundToInt()
        if (width > 0 && height > 0) {
            val ready = picture?.takeIf { it.width == width && it.height == height }
            if (ready != null) {
                drawImage(ready)
            } else {
                val show = what
                val end = if (show.vertical) Offset(0f, size.height) else Offset(size.width, size.height)
                drawRect(Brush.linearGradient(show.colors, start = Offset.Zero, end = end))
                extras(show.extras)
                paintSoon(IntSize(width, height), this)
            }
        }
        drawContent()
    }

    override fun onDetach() = forget()

    private fun paintSoon(size: IntSize, density: Density) {
        if (painting?.isActive == true && paintingFor == size) return
        painting?.cancel()
        paintingFor = size
        val show = what
        val scale = Density(density.density, density.fontScale)
        painting = coroutineScope.launch {
            val made = runCatching { withContext(Dispatchers.Default) { paint(show, size, scale) } }.getOrNull() ?: return@launch
            if (show == what) {
                picture = made
                invalidateDraw()
            }
        }
    }

    private fun paint(show: PaintedFadeElement, size: IntSize, density: Density): ImageBitmap {
        val bitmap = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
        val paint = android.graphics.Paint().apply {
            isDither = true
            shader = android.graphics.LinearGradient(
                0f, 0f, if (show.vertical) 0f else size.width.toFloat(), size.height.toFloat(),
                show.colors.map { it.toArgb() }.toIntArray(), null,
                android.graphics.Shader.TileMode.CLAMP,
            )
        }
        android.graphics.Canvas(bitmap).drawRect(0f, 0f, size.width.toFloat(), size.height.toFloat(), paint)
        if (show.extras != FadeExtras.NONE) {
            CanvasDrawScope().draw(density, LayoutDirection.Ltr, Canvas(bitmap.asImageBitmap()), Size(size.width.toFloat(), size.height.toFloat())) { extras(show.extras) }
        }
        return onChip(bitmap).asImageBitmap()
    }

    /** Handed to the graphics chip here and now, so the first frame to use it doesn't have to (and it isn't held in memory twice). */
    private fun onChip(bitmap: Bitmap): Bitmap {
        // (The automatic walkthrough draws without one.)
        if (android.os.Build.FINGERPRINT == "robolectric") return bitmap
        val there = runCatching { bitmap.copy(Bitmap.Config.HARDWARE, false) }.getOrNull()
        if (there == null) {
            bitmap.prepareToDraw()
            return bitmap
        }
        bitmap.recycle()
        return there
    }
}

private fun DrawScope.extras(extras: FadeExtras) = when (extras) {
    FadeExtras.NONE -> Unit
    FadeExtras.GLOWS -> drawGlows()
    FadeExtras.STILL_SNOW -> drawStillSnow()
}

/**
 * The darkening under a tile's words: clear down to [from], then into [color] at the bottom. Drawn from a
 * thin ready strip stretched over the tile, for the same reason as [paintedFade]: a screen of tiles added
 * up to most of a full-screen fade, worked out again on every frame.
 */
fun Modifier.paintedScrim(from: Float, color: Color): Modifier = drawBehind {
    val strip = strips.getOrPut(from to color) { strip(from, color) }
    drawImage(strip, dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()))
}

private val strips = ConcurrentHashMap<Pair<Float, Color>, ImageBitmap>()

private fun strip(from: Float, color: Color): ImageBitmap {
    val rows = 256
    val pixels = IntArray(rows * 2) { i ->
        val down = (i / 2) / (rows - 1f)
        val strength = ((down - from) / (1f - from)).coerceIn(0f, 1f)
        color.copy(alpha = color.alpha * strength).toArgb()
    }
    return Bitmap.createBitmap(pixels, 2, rows, Bitmap.Config.ARGB_8888).asImageBitmap()
}
