package app.tvplayer.ui.theme

import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

/** One fairy light in the distance. */
private class Light(val x: Float, val y: Float, val radius: Float, val drift: Float, val pulse: Float, val phase: Float, val colour: Color)

/** One flake or sparkle. Positions are worked out from the time, so nothing is stored per frame. */
private class Flake(
    val x: Float,
    val y: Float,
    val radius: Float,
    val speed: Float,
    val sway: Float,
    val swayRate: Float,
    val phase: Float,
    val twinkleRate: Float,
    val sparkle: Boolean,
)

/** Everything in the falling snow: near flakes and sparkles, a far layer, and big soft lights behind. */
internal class Snow(count: Int, far: Int) {
    private val flakes = Random(25).let { random ->
        List(count) {
            val sparkle = random.nextFloat() < 0.18f
            Flake(
                x = random.nextFloat(),
                y = random.nextFloat(),
                radius = if (sparkle) 1.2f + random.nextFloat() * 1.4f else 1.0f + random.nextFloat() * 2.4f,
                speed = 0.012f + random.nextFloat() * 0.03f,
                sway = 0.004f + random.nextFloat() * 0.012f,
                swayRate = 0.2f + random.nextFloat() * 0.5f,
                phase = random.nextFloat() * 2f * PI.toFloat(),
                twinkleRate = 0.6f + random.nextFloat() * 1.6f,
                sparkle = sparkle,
            )
        }
    }

    // Fairy-light bokeh: big soft lights far behind, drifting up very slowly and breathing, as through a
    // misted window. And a far layer of tiny flakes, slower and fainter, so the snow has depth.
    private val lights = Random(12).let { random ->
        val colours = listOf(FestiveGold, FestiveRed, FestiveGreen, FestiveGold, FestiveBlue)
        List(11) {
            Light(
                x = random.nextFloat(),
                y = random.nextFloat(),
                radius = 28f + random.nextFloat() * 46f,
                drift = 0.002f + random.nextFloat() * 0.004f,
                pulse = 0.25f + random.nextFloat() * 0.5f,
                phase = random.nextFloat() * 2f * PI.toFloat(),
                colour = colours[it % colours.size],
            )
        }
    }
    private val far = Random(41).let { random ->
        List(far) { Offset(random.nextFloat(), random.nextFloat()) to (0.004f + random.nextFloat() * 0.008f) }
    }

    /** The snow as it is [t] seconds in. */
    fun DrawScope.draw(t: Float) {
        val w = size.width
        val h = size.height
        val scale = density
        for (l in lights) {
            val y = (((l.y - l.drift * t) % 1f) + 1f) % 1f * h
            val x = (l.x + sin(t * 0.05f + l.phase) * 0.02f) * w
            val breathe = 0.5f + 0.5f * sin(t * l.pulse + l.phase)
            softDot(Offset(x, y), l.radius * scale, l.colour, 0.07f + 0.09f * breathe)
        }
        for ((at, speed) in far) {
            val y = ((at.y + speed * t) % 1f) * h
            drawCircle(Color.White.copy(alpha = 0.22f), radius = 0.7f * scale, center = Offset(at.x * w, y))
        }
        for (f in flakes) {
            val y = ((f.y + f.speed * t) % 1f) * (h + 20f) - 10f
            val x = (f.x + sin(t * f.swayRate + f.phase) * f.sway) * w
            val twinkle = 0.55f + 0.45f * sin(t * f.twinkleRate + f.phase)
            if (f.sparkle) {
                val colour = if (f.phase > PI) Color(0xFFFF6B8B) else Color(0xFFFFD27A)
                drawCircle(colour.copy(alpha = 0.25f * twinkle), radius = f.radius * scale * 3f, center = Offset(x, y))
                drawCircle(colour.copy(alpha = 0.9f * twinkle), radius = f.radius * scale, center = Offset(x, y))
            } else {
                drawCircle(Color.White.copy(alpha = 0.35f + 0.4f * twinkle), radius = f.radius * scale, center = Offset(x, y))
            }
        }
    }
}

/** Soft glows, like stage lights through mist: a warm red one from below and a green one from the top. */
internal fun DrawScope.drawGlows() {
    val w = size.width
    val h = size.height
    val red = Offset(w * 0.55f, h * 1.05f)
    val green = Offset(w * 0.3f, h * 0.05f)
    drawCircle(Brush.radialGradient(listOf(Color(0xFFD0102A).copy(alpha = 0.38f), Color.Transparent), center = red, radius = h * 0.9f), radius = h * 0.9f, center = red)
    drawCircle(Brush.radialGradient(listOf(Color(0xFF1F7A4D).copy(alpha = 0.30f), Color.Transparent), center = green, radius = h * 0.8f), radius = h * 0.8f, center = green)
}

/** The Christmas background as it stands on boxes where it keeps still: the glows and the snow, not moving. */
internal fun DrawScope.drawStillSnow() {
    drawGlows()
    with(Snow(count = 70, far = 30)) { draw(0f) }
}

/**
 * The Christmas theme's background: a warm red glow from below and a green one from the top, with
 * snow drifting down and a few red and gold sparkles twinkling. Only drawing work runs each frame;
 * the screens themselves aren't redrawn.
 */
@Composable
fun Snowfall(
    modifier: Modifier = Modifier,
    count: Int = 70,
    /** False on less powerful boxes: the snow stays still, as redrawing the screen every frame slows everything else. */
    animate: Boolean = true,
    /** False where the glows are already painted into the background behind (see paintedFade). */
    glows: Boolean = true,
) {
    val snow = remember(count, animate) { Snow(count, if (animate) 46 else 30) }
    // An endless clock in seconds (it starts again every hour; flakes just carry on from a new place).
    // Read only while drawing, so each frame redraws the snow without rebuilding anything else.
    val seconds: androidx.compose.runtime.State<Float>? = if (animate) {
        rememberInfiniteTransition(label = "snow").animateFloat(
            initialValue = 0f,
            targetValue = 3_600f,
            animationSpec = infiniteRepeatable(tween(3_600_000, easing = LinearEasing), RepeatMode.Restart),
            label = "seconds",
        )
    } else {
        null
    }
    if (glows) Canvas(modifier) { drawGlows() }
    // The snow in a layer of its own, so redrawing it each frame redraws only the snow, not the screen.
    Canvas(modifier.graphicsLayer()) { with(snow) { draw(seconds?.value ?: 0f) } }
}
