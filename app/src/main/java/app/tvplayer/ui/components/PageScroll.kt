package app.tvplayer.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp

/**
 * How a scrolling page (a film's or series' page, a settings page) follows the highlight: it moves only
 * when the highlighted control would be off screen, and then far enough to show a little of what's
 * around it, so the page's title and the words above the first button come back into view when moving
 * up. (The TV's own way pulls whatever has focus towards the middle, which scrolled pages past their
 * titles, out of reach because the titles can't be highlighted.)
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PageScroll(content: @Composable () -> Unit) {
    val density = LocalDensity.current
    val spec = remember(density) {
        val most = with(density) { 160.dp.toPx() }
        object : BringIntoViewSpec {
            override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
                val context = minOf(most, containerSize * 0.3f)
                val end = offset + size
                return when {
                    offset >= 0f && end <= containerSize -> 0f
                    offset < 0f -> offset - context
                    // Below: show it and a little beyond, but never push its top out of view.
                    else -> minOf(end - containerSize + context, offset)
                }
            }
        }
    }
    CompositionLocalProvider(LocalBringIntoViewSpec provides spec, content = content)
}

/**
 * A scrolling page's column (give it [androidx.compose.foundation.verticalScroll] in [modifier]) that
 * follows the highlight as [PageScroll] does. Rows inside it keep the TV's usual way of scrolling.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PageColumn(
    modifier: androidx.compose.ui.Modifier = androidx.compose.ui.Modifier,
    verticalArrangement: androidx.compose.foundation.layout.Arrangement.Vertical = androidx.compose.foundation.layout.Arrangement.Top,
    horizontalAlignment: androidx.compose.ui.Alignment.Horizontal = androidx.compose.ui.Alignment.Start,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
    val usual = LocalBringIntoViewSpec.current
    PageScroll {
        androidx.compose.foundation.layout.Column(modifier, verticalArrangement, horizontalAlignment) {
            CompositionLocalProvider(LocalBringIntoViewSpec provides usual) { content() }
        }
    }
}
