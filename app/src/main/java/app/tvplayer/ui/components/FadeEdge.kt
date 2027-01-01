package app.tvplayer.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.tvplayer.ui.theme.AppTheme
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Fades the bottom of a list into the background, so a row cut off by the bottom of the screen shows
 * there's more below. Only while [more] is true (the list can scroll further).
 *
 * Drawn as the app's own background over the bottom edge, stronger towards the bottom and lined up with
 * the background behind (a gradient across the whole screen). It's painted once into a narrow picture: as
 * fourteen bands, each with that gradient worked out again, it was drawn afresh in every frame the guide or
 * the posters moved, and a gradient is the dearest thing a slow graphics chip is asked for (see [paintedFade]).
 */
@Composable
fun Modifier.fadeBottomEdge(height: Dp = 56.dp, more: () -> Boolean = { true }): Modifier {
    val colors = AppTheme.colors
    return this then FadeEdgeElement(height, listOf(colors.groundTop, colors.groundMid, colors.groundBottom), more)
}

private data class FadeEdgeElement(val height: Dp, val colors: List<Color>, val more: () -> Boolean) : ModifierNodeElement<FadeEdgeNode>() {
    override fun create() = FadeEdgeNode(height, colors, more)

    override fun update(node: FadeEdgeNode) {
        if (node.height != height || node.colors != colors) node.forget()
        node.height = height
        node.colors = colors
        node.more = more
        node.invalidateDraw()
    }
}

private class FadeEdgeNode(var height: Dp, var colors: List<Color>, var more: () -> Boolean) :
    Modifier.Node(), DrawModifierNode, GlobalPositionAwareModifierNode {
    private var origin = Offset.Zero
    private var screen = IntSize.Zero
    private var picture: ImageBitmap? = null
    private var pictureOf: EdgePlace? = null
    private var waiting: Job? = null
    private var waitingFor: EdgePlace? = null

    fun forget() {
        waiting?.cancel()
        waiting = null
        waitingFor = null
        picture = null
        pictureOf = null
    }

    override fun onDetach() = forget()

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        val at = coordinates.positionInRoot()
        val whole = coordinates.findRootCoordinates().size
        if (at == origin && whole == screen) return
        origin = at
        screen = whole
        invalidateDraw()
    }

    override fun ContentDrawScope.draw() {
        drawContent()
        if (!more() || screen == IntSize.Zero) return
        val band = height.toPx().coerceAtMost(size.height)
        val shown = IntSize(size.width.roundToInt(), band.roundToInt())
        if (shown.width <= 0 || shown.height <= 0) return
        val place = EdgePlace(colors, screen, IntOffset(origin.x.roundToInt(), (origin.y + size.height - band).roundToInt()), shown)
        if (pictureOf != place) soon(place)
        // (Sliding with the menu, the picture from where it was does for the moment: the shades hardly differ.)
        val ready = picture?.takeIf { pictureOf?.size == shown }
        if (ready != null) {
            drawImage(ready, topLeft = Offset(0f, (size.height - band).roundToInt().toFloat()))
            return
        }
        // Until the picture's ready: the background's gradient, placed as it is behind the list, in bands.
        val ground = Brush.linearGradient(
            colors,
            start = Offset(-origin.x, -origin.y),
            end = Offset(screen.width - origin.x, screen.height - origin.y),
        )
        val step = band / EDGE_STEPS
        for (i in 0 until EDGE_STEPS) {
            drawRect(
                brush = ground,
                topLeft = Offset(0f, size.height - band + i * step),
                size = Size(size.width, step + 1f),
                alpha = edgeStrength((i + 1f) / EDGE_STEPS),
            )
        }
    }

    private fun soon(place: EdgePlace) {
        if (waitingFor == place) return
        waiting?.cancel()
        waitingFor = place
        waiting = coroutineScope.launch {
            // (While it's sliding, only for where it stops.)
            if (picture != null) delay(SETTLE_MILLIS)
            val made = paintedEdge(place)
            if (made != null) {
                picture = made
                pictureOf = place
                invalidateDraw()
            }
        }
    }
}

/** Where a faded edge is: its [size], and how far its top left corner is from the [screen]'s, which [colors] fade across. */
internal data class EdgePlace(val colors: List<Color>, val screen: IntSize, val at: IntOffset, val size: IntSize)

/** How much of the background covers the list, [down] the fade (0 to 1). */
internal fun edgeStrength(down: Float): Float = down * down * 0.85f

internal const val EDGE_STEPS = 14
private const val SETTLE_MILLIS = 200L
