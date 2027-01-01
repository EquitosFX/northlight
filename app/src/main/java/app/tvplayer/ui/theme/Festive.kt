package app.tvplayer.ui.theme

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

/**
 * The Christmas theme's extras, for any screen to ask about: whether they're on (the Christmas theme)
 * and whether they move (not on the less powerful boxes, where they keep still so everything stays smooth).
 */
@Immutable
data class Festive(val on: Boolean = false, val animate: Boolean = false)

val LocalFestive = staticCompositionLocalOf { Festive() }

/** The warm colours of fairy lights and their glow. */
internal val FestiveGold = Color(0xFFFFD27A)
internal val FestiveRed = Color(0xFFFF5470)
internal val FestiveGreen = Color(0xFF5EE39A)
internal val FestiveBlue = Color(0xFF8FC8FF)

/**
 * A soft round glow (white in the middle, fading to nothing), made once and drawn tinted and scaled:
 * far quicker on a TV box than a fresh gradient for every light in every frame.
 */
internal object SoftDot {
    val image: ImageBitmap by lazy {
        val size = 64
        val bitmap = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888)
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            shader = android.graphics.RadialGradient(
                size / 2f, size / 2f, size / 2f,
                intArrayOf(0xFFFFFFFF.toInt(), 0x99FFFFFF.toInt(), 0x00FFFFFF),
                floatArrayOf(0f, 0.35f, 1f),
                android.graphics.Shader.TileMode.CLAMP,
            )
        }
        android.graphics.Canvas(bitmap).drawCircle(size / 2f, size / 2f, size / 2f, paint)
        bitmap.asImageBitmap()
    }
}

/** Draws [SoftDot] centred at [center], [radius] across, tinted [colour]. */
internal fun DrawScope.softDot(center: Offset, radius: Float, colour: Color, alpha: Float) {
    if (radius < 0.5f || alpha <= 0.01f) return
    val r = radius.toInt().coerceAtLeast(1)
    drawImage(
        image = SoftDot.image,
        dstOffset = IntOffset((center.x - r).toInt(), (center.y - r).toInt()),
        dstSize = IntSize(r * 2, r * 2),
        alpha = alpha.coerceIn(0f, 1f),
        colorFilter = ColorFilter.tint(colour, androidx.compose.ui.graphics.BlendMode.SrcIn),
    )
}

/** An endless clock in seconds while [animate], read only while drawing (so nothing else is redrawn). */
@Composable
internal fun rememberFestiveClock(animate: Boolean, label: String): State<Float>? = if (animate) {
    rememberInfiniteTransition(label = label).animateFloat(
        initialValue = 0f,
        targetValue = 3_600f,
        animationSpec = infiniteRepeatable(tween(3_600_000, easing = LinearEasing), RepeatMode.Restart),
        label = "$label-seconds",
    )
} else {
    null
}

/**
 * A string of fairy lights hung across the top (sagging between three pins), each bulb glowing and
 * twinkling in turn, like the lights strung over a seasonal banner.
 */
@Composable
fun FairyLights(modifier: Modifier = Modifier, animate: Boolean = LocalFestive.current.animate) {
    val clock = rememberFestiveClock(animate, "lights")
    val colours = remember { listOf(FestiveGold, FestiveRed, FestiveGreen, FestiveBlue) }
    androidx.compose.foundation.layout.Spacer(modifier.graphicsLayer().drawWithCache {
        val w = size.width
        val dip = 22.dp.toPx()
        val top = 4.dp.toPx()
        val spans = 3
        // The wire and where its bulbs hang never move: worked out once, not for every frame.
        val wire = Path()
        val bulbs = ArrayList<Offset>()
        for (s in 0 until spans) {
            val x0 = w * s / spans
            val x1 = w * (s + 1) / spans
            val sag = dip * (if (s % 2 == 0) 1f else 0.8f)
            if (s == 0) wire.moveTo(x0, top)
            wire.quadraticTo((x0 + x1) / 2f, top + sag * 2f, x1, top)
            // Bulbs along the curve (a quadratic sags to half its control height in the middle).
            val count = 9
            for (i in 1 until count) {
                val u = i / count.toFloat()
                val x = x0 + (x1 - x0) * u
                val y = top + sag * 2f * 2f * u * (1 - u)
                bulbs += Offset(x, y)
            }
        }
        val line = Stroke(width = 1.6.dp.toPx())
        val bulb = 3.2.dp.toPx()
        fun DrawScope.lights() {
            val t = clock?.value ?: 0f
            drawPath(wire, Color(0xFF0B1A10).copy(alpha = 0.85f), style = line)
            bulbs.forEachIndexed { i, at ->
                val colour = colours[i % colours.size]
                // Each bulb brightens and dims on its own beat; still, they all glow evenly.
                val twinkle = if (clock == null) 0.85f else 0.55f + 0.45f * sin(t * (1.1f + (i % 5) * 0.23f) + i * 1.7f)
                softDot(at.copy(y = at.y + bulb), bulb * 5.5f, colour, 0.45f * twinkle)
                drawRoundRect(colour.copy(alpha = 0.6f + 0.4f * twinkle), topLeft = Offset(at.x - bulb * 0.6f, at.y), size = Size(bulb * 1.2f, bulb * 2f), cornerRadius = CornerRadius(bulb, bulb))
            }
        }
        // Keeping still (the less powerful boxes), they're one picture, rather than fifty things drawn again in every
        // frame that touches the top of the screen. A little deeper than their place, as the lowest glows spill over.
        val still = if (clock != null || w < 1f || size.height < 1f) null else StillLights.picture(
            androidx.compose.ui.unit.IntSize(kotlin.math.ceil(w).toInt(), kotlin.math.ceil(top + dip + bulb * 7f).toInt()), density,
        ) { lights() }
        onDrawBehind { if (still != null) drawImage(still) else lights() }
    })
}

/** The strings of lights last painted for boxes that keep them still: pages of different widths have their own. */
private object StillLights {
    private val kept = LinkedHashMap<Pair<androidx.compose.ui.unit.IntSize, Float>, ImageBitmap>()

    fun picture(size: androidx.compose.ui.unit.IntSize, density: Float, lights: DrawScope.() -> Unit): ImageBitmap = kept.getOrPut(size to density) {
        if (kept.size >= 4) kept.remove(kept.keys.first())
        val bitmap = android.graphics.Bitmap.createBitmap(size.width, size.height, android.graphics.Bitmap.Config.ARGB_8888)
        androidx.compose.ui.graphics.drawscope.CanvasDrawScope().draw(
            androidx.compose.ui.unit.Density(density), androidx.compose.ui.unit.LayoutDirection.Ltr,
            androidx.compose.ui.graphics.Canvas(bitmap.asImageBitmap()), Size(size.width.toFloat(), size.height.toFloat()), lights,
        )
        app.tvplayer.ui.components.onChip(bitmap).asImageBitmap()
    }
}

/** One big soft flake drifting past close to the camera. */
private class NearFlake(val x: Float, val y: Float, val radius: Float, val speed: Float, val sway: Float, val phase: Float)

/**
 * Large, soft flakes falling in front of a featured picture (out of focus, as if close to the camera),
 * with a few sparkles: the depth that makes a seasonal banner feel alive. Still on less powerful boxes.
 */
@Composable
fun HeroSnow(
    modifier: Modifier = Modifier,
    animate: Boolean = LocalFestive.current.animate,
    count: Int = 16,
    /** How far across, and down from where, the picture it falls in front of fades away (see fadeIntoBackground): the flakes do too. */
    fade: Pair<Float, Float>? = null,
) {
    val flakes = remember(count) {
        val random = Random(7)
        List(count) {
            NearFlake(
                x = random.nextFloat(),
                y = random.nextFloat(),
                radius = 4f + random.nextFloat() * 9f,
                speed = 0.03f + random.nextFloat() * 0.05f,
                sway = 0.01f + random.nextFloat() * 0.02f,
                phase = random.nextFloat() * 2f * PI.toFloat(),
            )
        }
    }
    val clock = rememberFestiveClock(animate, "hero-snow")
    Canvas(modifier.graphicsLayer()) {
        val t = clock?.value ?: 0f
        val w = size.width
        val h = size.height
        for (f in flakes) {
            val y = ((f.y + f.speed * t) % 1f) * (h + 40f) - 20f
            val x = (f.x + sin(t * 0.35f + f.phase) * f.sway) * w
            // The nearest are the most out of focus: bigger, fainter.
            val r = f.radius * density
            val there = if (fade == null) 1f else {
                (x / w / fade.first).coerceIn(0f, 1f) * ((1f - y / h) / (1f - fade.second)).coerceIn(0f, 1f)
            }
            softDot(Offset(x, y), r * 2.2f, Color.White, (0.18f + 0.22f * (1f - f.radius / 13f)) * there)
        }
    }
}

/**
 * A highlighted tile in the Christmas theme: a warm glow around it (gold, breathing slowly) and a
 * dusting of snow along its top edge. Drawn only for tiles (not small buttons), only while highlighted.
 */
internal fun Modifier.festiveGlow(focused: Boolean, glow: State<Float>?, corner: Float): Modifier = drawBehind {
    if (!focused || size.height < 72.dp.toPx()) return@drawBehind
    val step = 2.5.dp.toPx()
    val breathe = glow?.value?.let { 0.75f + 0.25f * sin(it * 1.6f) } ?: 0.9f
    // Rings spreading outwards, fainter each time: a glow without a blur.
    for (i in 1..4) {
        val spread = step * i
        drawRoundRect(
            color = (if (i % 2 == 0) FestiveRed else FestiveGold).copy(alpha = (0.32f - i * 0.065f) * breathe),
            topLeft = Offset(-spread, -spread),
            size = Size(size.width + spread * 2, size.height + spread * 2),
            cornerRadius = CornerRadius(corner + spread, corner + spread),
            style = Stroke(width = step * 1.2f),
        )
    }
}

/** The snow on one tile: how much has settled, and its shape (made only once it's first highlighted). */
internal class TileSnow {
    val shown = Animatable(0f)
    private var cap: Path? = null
    private var capFor = Size.Zero

    suspend fun settle(on: Boolean, animate: Boolean) {
        shown.animateTo(if (on) 1f else 0f, tween(if (animate) 260 else 0))
    }

    fun DrawScope.draw() {
        val alpha = shown.value
        if (alpha <= 0.01f || size.height < 72.dp.toPx()) return
        val ready = cap?.takeIf { capFor == size } ?: capShape(size.width, 5.dp.toPx()).also {
            cap = it
            capFor = size
        }
        drawCap(ready, 5.dp.toPx(), alpha)
    }
}

/** Snow settled along a tile's top edge as it's highlighted, drawn over its picture. */
internal fun Modifier.snowOn(snow: TileSnow): Modifier = drawWithContent {
    drawContent()
    with(snow) { draw() }
}

/** Soft white drifts along an edge [w] wide, with a drip or two. */
private fun capShape(w: Float, bump: Float): Path {
    val random = Random(w.toInt())
    return Path().apply {
        moveTo(0f, 0f)
        lineTo(w, 0f)
        var x = w
        lineTo(w, bump * 0.9f)
        while (x > 0f) {
            val width = bump * (1.4f + random.nextFloat() * 1.6f)
            val depth = bump * (0.6f + random.nextFloat() * 0.8f)
            val next = (x - width).coerceAtLeast(0f)
            quadraticTo((x + next) / 2f, depth * 1.6f, next, bump * 0.7f)
            // Now and then, a drip.
            if (random.nextFloat() < 0.18f && next > bump) {
                val dx = next + width * 0.3f
                lineTo(dx + bump * 0.3f, bump * 0.8f)
                quadraticTo(dx, bump * 2.6f, dx - bump * 0.3f, bump * 0.8f)
            }
            x = next
        }
        close()
    }
}

private fun DrawScope.drawCap(cap: Path, bump: Float, alpha: Float) {
    // A faint shadow under the snow, then the snow.
    translate(top = bump * 0.35f) { drawPath(cap, Color.Black.copy(alpha = 0.18f * alpha)) }
    drawPath(cap, Color(0xFFF7FBFF).copy(alpha = 0.92f * alpha))
}

/** Settled snow on anything (the menu's picture), always shown. */
fun Modifier.settledSnow(): Modifier = drawWithCache {
    val bump = 5.dp.toPx()
    val cap = capShape(size.width, bump)
    onDrawWithContent {
        drawContent()
        drawCap(cap, bump, 1f)
    }
}

/** The same, as a modifier to add. */
val SettledSnowModifier: Modifier = Modifier.settledSnow()

/**
 * Opening Skyfall in the Christmas theme: the logo with snow settled on it, under falling snow and
 * fairy lights, for a moment before the app shows through. Nothing on it takes the remote, so it never
 * gets in the way; it fades by itself.
 */
@Composable
fun ChristmasSplash(onDone: () -> Unit) {
    val colors = AppTheme.colors
    val fade = remember { androidx.compose.animation.core.Animatable(1f) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(SPLASH_HOLD_MILLIS)
        fade.animateTo(0f, tween(SPLASH_FADE_MILLIS))
        onDone()
    }
    androidx.compose.foundation.layout.Box(
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer { alpha = fade.value }
            .background(colors.ground),
        contentAlignment = androidx.compose.ui.Alignment.Center,
    ) {
        Snowfall(Modifier.fillMaxSize(), animate = LocalFestive.current.animate)
        FairyLights(Modifier.align(androidx.compose.ui.Alignment.TopCenter).fillMaxWidth().height(44.dp))
        androidx.compose.foundation.layout.Column(
            horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally,
            verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(14.dp),
        ) {
            androidx.compose.foundation.Image(
                painter = androidx.compose.ui.res.painterResource(app.tvplayer.R.drawable.ic_skyfall_s),
                contentDescription = null,
                modifier = Modifier.size(width = 60.dp, height = 100.dp).settledSnow(),
            )
            androidx.compose.foundation.Image(
                painter = androidx.compose.ui.res.painterResource(app.tvplayer.R.drawable.ic_skyfall_wordmark),
                contentDescription = null,
                modifier = Modifier.size(width = 190.dp, height = 29.dp),
            )
            app.tvplayer.ui.components.Label(text = "Merry Christmas", style = AppType.headline, color = colors.accent)
        }
    }
}

// (A moment, not a wait: Home is ready behind it.)
private const val SPLASH_HOLD_MILLIS = 750L
private const val SPLASH_FADE_MILLIS = 350

/** The countdown on Home in the Christmas theme: "6 sleeps till Christmas", then the season's greetings. */
fun christmasCountdown(today: java.time.LocalDate): String? {
    if (today.monthValue == 12) {
        val left = 25 - today.dayOfMonth
        return when {
            left > 1 -> "$left sleeps till Christmas"
            left == 1 -> "1 sleep till Christmas"
            left == 0 -> "Merry Christmas!"
            today.dayOfMonth == 31 -> "Happy New Year's Eve"
            else -> "Happy holidays"
        }
    }
    if (today.monthValue == 1 && today.dayOfMonth == 1) return "Happy New Year!"
    if (today.monthValue == 11) return "${java.time.temporal.ChronoUnit.DAYS.between(today, today.withMonth(12).withDayOfMonth(25))} sleeps till Christmas"
    return null
}
