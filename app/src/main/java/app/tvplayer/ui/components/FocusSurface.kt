package app.tvplayer.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import app.tvplayer.ui.theme.festiveGlow
import app.tvplayer.ui.theme.snowOn
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import app.tvplayer.ui.theme.AppTheme

/**
 * The one focusable building block for the remote.
 * Focus is shown three ways at once (lighter fill, white ring, slight scale-up) so it never relies on colour alone.
 */
@Composable
fun FocusSurface(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(9.dp),
    container: Color? = null,
    focusedContainer: Color? = null,
    outlined: Boolean = true,
    focusScale: Float = 1.04f,
    /** Holding OK (instead of pressing it) does this, when given. */
    onLongClick: (() -> Unit)? = null,
    /** Called as it takes the highlight, at once. */
    onFocused: (() -> Unit)? = null,
    /** Says when its picture hides all of it, and its colour needn't be painted underneath. */
    covered: Covered? = null,
    content: @Composable BoxScope.(focused: Boolean) -> Unit,
) {
    val held = remember { booleanArrayOf(false) }
    val colors = AppTheme.colors
    var focused by remember { mutableStateOf(false) }
    // The growing (and, at Christmas, the snow gathering) is started by the highlight coming or going. A
    // screen has dozens of these at rest, and one or two moving: at rest they have nothing to run.
    val scope = rememberCoroutineScope()
    // (Made the first time it's highlighted: most tiles that go by never are.)
    var scale by remember { mutableStateOf<Animatable<Float, androidx.compose.animation.core.AnimationVector1D>?>(null) }

    // The Christmas theme: a highlighted tile glows warm gold and red and gathers a little snow on top.
    val festive = app.tvplayer.ui.theme.LocalFestive.current
    val glowClock = if (festive.on && focused) app.tvplayer.ui.theme.rememberFestiveClock(festive.animate, "tile-glow") else null
    val snow = remember(festive.on) { if (festive.on) app.tvplayer.ui.theme.TileSnow() else null }
    // (Its glow is drawn between the growing and the rounded corners, so the corners then need a layer of their own.
    // Only then: a second layer for every tile at rest was work for the graphics chip in every frame.)
    val glowing = festive.on && focused
    val glowCorner = with(androidx.compose.ui.platform.LocalDensity.current) { 9.dp.toPx() }

    val corners = shape
    val fill = if (focused) focusedContainer ?: colors.glassStrong else container ?: colors.glass
    val ringWidth = if (focused) 2.dp else 1.dp
    val ringColor = when {
        focused -> colors.focusRing
        outlined -> colors.glassBorder
        else -> Color.Transparent
    }

    Box(
        modifier = modifier
            .graphicsLayer {
                val grown = scale?.value ?: 1f
                scaleX = grown
                scaleY = grown
                // Growing and the rounded corners in one layer, not one each: there are dozens of tiles on a
                // screen. (At Christmas the glow is drawn between the two, outside the corners.)
                if (!glowing) {
                    this.shape = corners
                    clip = true
                }
            }
            .then(if (glowing) Modifier.festiveGlow(focused, glowClock, glowCorner) else Modifier)
            .onFocusChanged { state ->
                val now = state.isFocused
                if (now == focused) return@onFocusChanged
                focused = now
                if (now) KeyTrace.focusMoved()
                val target = if (now && GpuProbe.hide != GpuProbe.Part.GROW) focusScale else 1f
                if (target != (scale?.targetValue ?: 1f)) {
                    val growing = scale ?: Animatable(1f).also { scale = it }
                    scope.launch { growing.animateTo(target) }
                }
                if (snow != null) scope.launch { snow.settle(now, festive.animate) }
                if (now) onFocused?.invoke()
            }
            .then(
                if (onLongClick == null) Modifier else Modifier.onPreviewKeyEvent { event ->
                    val ok = event.key == Key.DirectionCenter || event.key == Key.Enter || event.key == Key.NumPadEnter
                    if (!ok) return@onPreviewKeyEvent false
                    when (event.type) {
                        // Held: the remote repeats the key; the first repeat counts as holding.
                        KeyEventType.KeyDown -> if (event.nativeKeyEvent.repeatCount == 0) held[0] = false else held[0] = true
                        // Acted on only once OK is let go: anything it opens (a pop-up asking to confirm)
                        // then waits for a fresh press, rather than the letting go choosing for you.
                        KeyEventType.KeyUp -> if (held[0]) {
                            held[0] = false
                            onLongClick()
                        } else {
                            onClick()
                        }
                    }
                    true
                },
            )
            .then(if (glowing) Modifier.clip(shape) else Modifier)
            .then(if (covered == null) Modifier.background(fill) else Modifier.drawBehind { if (!covered.whole) drawRect(fill) })
            .border(width = ringWidth, color = ringColor, shape = shape)
            .then(if (snow != null) Modifier.snowOn(snow) else Modifier)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        content(focused)
    }
}
