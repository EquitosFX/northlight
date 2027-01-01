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
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import app.tvplayer.ui.theme.ThemeId
import app.tvplayer.ui.theme.drawGlows
import app.tvplayer.ui.theme.drawStillSnow
import app.tvplayer.ui.theme.snows
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch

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

private data class PaintedFadeElement(val colors: List<Color>, val vertical: Boolean, val extras: FadeExtras) : ModifierNodeElement<PaintedFadeNode>(), Painting {
    override fun create() = PaintedFadeNode(this)

    override fun update(node: PaintedFadeNode) = node.show(this)

    override fun DrawScope.drawAfresh() {
        val end = if (vertical) Offset(0f, size.height) else Offset(size.width, size.height)
        drawRect(Brush.linearGradient(colors, start = Offset.Zero, end = end))
        extras(extras)
    }

    override fun paint(size: IntSize, density: Density): Bitmap {
        val bitmap = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
        val paint = android.graphics.Paint().apply {
            isDither = true
            shader = android.graphics.LinearGradient(
                0f, 0f, if (vertical) 0f else size.width.toFloat(), size.height.toFloat(),
                colors.map { it.toArgb() }.toIntArray(), null,
                android.graphics.Shader.TileMode.CLAMP,
            )
        }
        android.graphics.Canvas(bitmap).drawRect(0f, 0f, size.width.toFloat(), size.height.toFloat(), paint)
        if (extras != FadeExtras.NONE) {
            CanvasDrawScope().draw(density, LayoutDirection.Ltr, Canvas(bitmap.asImageBitmap()), Size(size.width.toFloat(), size.height.toFloat())) { extras(extras) }
        }
        // (Nothing see-through in it, and said so: it's then copied to the screen rather than mixed with what's under it.)
        if (colors.all { it.alpha == 1f }) bitmap.setHasAlpha(false)
        return bitmap
    }
}

/** One see-through fade of a [paintedVeil]: its colours, by how far across (or down) they come. */
data class Fade(val vertical: Boolean, val stops: List<Pair<Float, Color>>)

/**
 * See-through fades over a page's artwork, the first at the bottom, painted once into a single picture for the
 * same reason as [paintedFade]: two of them over the whole screen, worked out again on every frame the page
 * scrolled, took most of the time a Chromecast has for a frame. The picture is half the screen's size each way
 * (2 MB) and stretched over it: a fade this gradual has nothing finer in it to lose, and it's smoothed
 * (dithered) so no bands show. Until it's ready the fades are drawn as they always were.
 */
fun Modifier.paintedVeil(fades: List<Fade>): Modifier = this then PaintedVeilElement(fades)

private data class PaintedVeilElement(val fades: List<Fade>) : ModifierNodeElement<PaintedFadeNode>(), Painting {
    override fun create() = PaintedFadeNode(this)

    override fun update(node: PaintedFadeNode) = node.show(this)

    // (No bigger on a screen drawn in 4K.)
    override fun pictureSize(shown: IntSize): IntSize =
        IntSize((shown.width / 2).coerceIn(1, VEIL_WIDTH), (shown.height / 2).coerceIn(1, VEIL_HEIGHT))

    override fun DrawScope.drawAfresh() {
        for (fade in fades) {
            val stops = fade.stops.toTypedArray()
            drawRect(if (fade.vertical) Brush.verticalGradient(*stops) else Brush.horizontalGradient(*stops))
        }
    }

    override fun paint(size: IntSize, density: Density): Bitmap {
        val bitmap = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bitmap)
        for (fade in fades) {
            val paint = android.graphics.Paint().apply {
                isDither = true
                shader = android.graphics.LinearGradient(
                    0f, 0f, if (fade.vertical) 0f else size.width.toFloat(), if (fade.vertical) size.height.toFloat() else 0f,
                    fade.stops.map { it.second.toArgb() }.toIntArray(), fade.stops.map { it.first }.toFloatArray(),
                    android.graphics.Shader.TileMode.CLAMP,
                )
            }
            canvas.drawRect(0f, 0f, size.width.toFloat(), size.height.toFloat(), paint)
        }
        return bitmap
    }
}

private const val VEIL_WIDTH = 960
private const val VEIL_HEIGHT = 540

/** Something drawn from a picture painted once. */
private interface Painting {
    /** How big its picture is, for the size it's [shown] at. */
    fun pictureSize(shown: IntSize): IntSize = shown

    /** The slow way, until the picture is ready. */
    fun DrawScope.drawAfresh()

    fun paint(size: IntSize, density: Density): Bitmap
}

private class PaintedFadeNode(private var what: Painting) : Modifier.Node(), DrawModifierNode {
    private var picture: ImageBitmap? = null
    private var waiting: Job? = null
    private var waitingFor = IntSize.Zero

    fun show(new: Painting) {
        if (new == what) return
        what = new
        forget()
        invalidateDraw()
    }

    private fun forget() {
        waiting?.cancel()
        waiting = null
        picture = null
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun ContentDrawScope.draw() {
        val shown = IntSize(size.width.roundToInt(), size.height.roundToInt())
        if (shown.width > 0 && shown.height > 0) {
            val wanted = what.pictureSize(shown)
            var ready = picture?.takeIf { it.width == wanted.width && it.height == wanted.height }
            if (ready == null) {
                val painting = Painted.get(what, wanted, Density(density, fontScale))
                ready = if (painting.isCompleted) painting.getCompleted() else null
                if (ready == null) soon(painting, wanted) else picture = ready
            }
            if (ready == null) {
                with(what) { drawAfresh() }
            } else if (wanted == shown) {
                drawImage(ready)
            } else {
                drawImage(ready, dstSize = shown)
            }
        }
        drawContent()
    }

    override fun onDetach() = forget()

    private fun soon(painting: Deferred<ImageBitmap?>, size: IntSize) {
        if (waiting?.isActive == true && waitingFor == size) return
        waiting?.cancel()
        waitingFor = size
        val show = what
        waiting = coroutineScope.launch {
            val made = painting.await() ?: return@launch
            if (show == what) {
                picture = made
                invalidateDraw()
            }
        }
    }
}

/**
 * The pictures [paintedFade] uses, painted away from the screen's own thread and kept: the menu's come back
 * at once after a film, and the ones Skyfall opens with are painted while the rest of it starts ([paintAhead]).
 */
private object Painted {
    /** The background, the menu and its strip of icons; and one more, for boxes whose snow keeps still only in the guide. */
    private const val KEPT = 4
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val kept = LinkedHashMap<Pair<Painting, IntSize>, Deferred<ImageBitmap?>>(8, 0.75f, true)

    /** The last [paintedVeil], in a place of its own so that a page's fades never push out the background. */
    private var veil: Pair<Pair<Painting, IntSize>, Deferred<ImageBitmap?>>? = null

    fun get(what: Painting, size: IntSize, density: Density): Deferred<ImageBitmap?> = synchronized(kept) {
        val key = what to size
        if (what is PaintedVeilElement) {
            veil?.takeIf { it.first == key }?.let { return it.second }
            val painting = painted(what, size, density)
            veil = key to painting
            painting.invokeOnCompletion {
                @OptIn(ExperimentalCoroutinesApi::class)
                if (it != null || painting.getCompleted() == null) synchronized(kept) { if (veil?.second === painting) veil = null }
            }
            return painting
        }
        kept[key]?.let { return it }
        val painting = painted(what, size, density)
        kept[key] = painting
        // (Not kept if it couldn't be painted, so it's tried again another time.)
        painting.invokeOnCompletion {
            @OptIn(ExperimentalCoroutinesApi::class)
            if (it != null || painting.getCompleted() == null) synchronized(kept) { if (kept[key] === painting) kept.remove(key) }
        }
        while (kept.size > KEPT) kept.remove(kept.keys.first())
        painting
    }

    private fun painted(what: Painting, size: IntSize, density: Density): Deferred<ImageBitmap?> =
        scope.async { runCatching { onChip(what.paint(size, density)).asImageBitmap() }.getOrNull() }
}

/** The last few faded edges painted (the guide's, Films' and Series'), by where they are. */
private val edges = object : LinkedHashMap<EdgePlace, ImageBitmap>(8, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<EdgePlace, ImageBitmap>?): Boolean = size > 3
}

/** The picture of a list's faded bottom edge (see [fadeBottomEdge]), painted away from the screen's own thread. */
internal suspend fun paintedEdge(place: EdgePlace): ImageBitmap? {
    synchronized(edges) { edges[place] }?.let { return it }
    return kotlinx.coroutines.withContext(Dispatchers.Default) {
        runCatching {
            val (w, h) = place.size.width.toFloat() to place.size.height.toFloat()
            val bitmap = Bitmap.createBitmap(place.size.width, place.size.height, Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(bitmap)
            val x = -place.at.x.toFloat()
            val y = -place.at.y.toFloat()
            canvas.drawRect(0f, 0f, w, h, android.graphics.Paint().apply {
                isDither = true
                shader = android.graphics.LinearGradient(
                    x, y, x + place.screen.width, y + place.screen.height,
                    place.colors.map { it.toArgb() }.toIntArray(), null, android.graphics.Shader.TileMode.CLAMP,
                )
            })
            // Then only as strong as it should be, from nothing at the top.
            val stops = FloatArray(EDGE_STEPS + 1) { it / EDGE_STEPS.toFloat() }
            canvas.drawRect(0f, 0f, w, h, android.graphics.Paint().apply {
                xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_IN)
                shader = android.graphics.LinearGradient(
                    0f, 0f, 0f, h,
                    stops.map { (edgeStrength(it) * 255).roundToInt() shl 24 }.toIntArray(), stops, android.graphics.Shader.TileMode.CLAMP,
                )
            })
            onChip(bitmap).asImageBitmap().also { synchronized(edges) { edges[place] = it } }
        }.getOrNull()
    }
}

/** Handed to the graphics chip here and now, so the first frame to use it doesn't have to (and it isn't held in memory twice). */
internal fun onChip(bitmap: Bitmap): Bitmap {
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

/** What's painted into the background in [theme]: the snow only where it doesn't fall. */
fun fadeExtras(theme: ThemeId, snowFalls: Boolean): FadeExtras = when {
    !theme.snows -> FadeExtras.NONE
    snowFalls -> FadeExtras.GLOWS
    else -> FadeExtras.STILL_SNOW
}

/** Starts painting a fade [size] big, for a screen about to be shown for the first time. */
fun paintAhead(colors: List<Color>, vertical: Boolean, extras: FadeExtras, size: IntSize, density: Density) {
    Painted.get(PaintedFadeElement(colors, vertical, extras), size, density)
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
    // (Only where there's something to it: the clear part above was painted over the picture all the same.)
    val clear = (from * (strip.height - 1)).toInt().coerceIn(0, strip.height - 1)
    val whole = IntSize(size.width.roundToInt(), size.height.roundToInt())
    val top = (whole.height * clear / strip.height.toFloat()).roundToInt()
    if (whole.width <= 0 || whole.height <= top) return@drawBehind
    drawImage(
        strip,
        srcOffset = IntOffset(0, clear), srcSize = IntSize(strip.width, strip.height - clear),
        dstOffset = IntOffset(0, top), dstSize = IntSize(whole.width, whole.height - top),
    )
}

private val strips = ConcurrentHashMap<Pair<Float, Color>, ImageBitmap>()

/** A strip for [fadeIntoBackground]: nothing but strength, fully there from (or until) [solid], lying down or (if [vertical]) standing up. */
internal fun fadeStrip(vertical: Boolean, solid: Float): ImageBitmap = fadeStrips.getOrPut(vertical to solid) {
    val steps = 256
    val strengths = IntArray(steps) { i ->
        val at = i / (steps - 1f)
        // Across: from nothing up to solid. Down: solid, then away to nothing.
        val strength = if (vertical) (1f - at) / (1f - solid).coerceAtLeast(0.001f) else at / solid.coerceAtLeast(0.001f)
        (strength.coerceIn(0f, 1f) * 255f).roundToInt() shl 24
    }
    // (Two thick, as one is stretched the other way.)
    val pixels = IntArray(steps * 2) { i -> strengths[if (vertical) i / 2 else i % steps] }
    Bitmap.createBitmap(pixels, if (vertical) 2 else steps, if (vertical) steps else 2, Bitmap.Config.ARGB_8888).asImageBitmap()
}

private val fadeStrips = ConcurrentHashMap<Pair<Boolean, Float>, ImageBitmap>()

private fun strip(from: Float, color: Color): ImageBitmap {
    val rows = 256
    val pixels = IntArray(rows * 2) { i ->
        val down = (i / 2) / (rows - 1f)
        val strength = ((down - from) / (1f - from)).coerceIn(0f, 1f)
        color.copy(alpha = color.alpha * strength).toArgb()
    }
    return Bitmap.createBitmap(pixels, 2, rows, Bitmap.Config.ARGB_8888).asImageBitmap()
}
