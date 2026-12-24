package app.tvplayer.ui.components

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import kotlinx.coroutines.launch

/**
 * Where the highlight goes in a row of tiles. Down into a row starts at its first tile, however far
 * along the row above it was (left alone, it goes to whichever tile happens to be underneath). Up goes
 * back to the tile that was left. Mark the row with [carousel] and its tiles with [carouselTile].
 */
class Carousel(internal var leftAt: Int = -1) {
    internal val first = FocusRequester()
    internal var left: FocusRequester? = null
}

/** Remembered while the page is open, even once the row has scrolled out of sight. */
@Composable
fun rememberCarousel(): Carousel = rememberSaveable(saver = Saver({ it.leftAt }, { Carousel(it) })) { Carousel() }

/** Whether [this] is on a tile that's on screen (asking for the highlight otherwise crashes). captureFocus() changes nothing on an unfocused one. */
private fun FocusRequester.onScreen(): Boolean = runCatching { if (captureFocus()) freeFocus() }.isSuccess

/** The row itself. [start] is the tile it starts at: the first, or a season's next episode. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun Modifier.carousel(carousel: Carousel, row: LazyListState, start: Int = 0): Modifier {
    val scope = rememberCoroutineScope()
    return this
        .focusProperties {
            enter = { direction ->
                when (direction) {
                    FocusDirection.Down -> {
                        val atStart = if (start == 0) {
                            row.firstVisibleItemIndex == 0 && row.firstVisibleItemScrollOffset == 0
                        } else {
                            row.layoutInfo.visibleItemsInfo.any { it.index == start }
                        }
                        if ((atStart || row.layoutInfo.totalItemsCount == 0) && carousel.first.onScreen()) {
                            carousel.first
                        } else if (row.layoutInfo.totalItemsCount <= start) {
                            FocusRequester.Default
                        } else {
                            // It was left part-way along: back to its start first, then in (a frame later).
                            scope.launch {
                                runCatching { row.scrollToItem(start) }
                                withFrameNanos { }
                                runCatching { carousel.first.requestFocus() }
                            }
                            FocusRequester.Cancel
                        }
                    }
                    FocusDirection.Up -> carousel.left?.takeIf { it.onScreen() } ?: FocusRequester.Default
                    else -> FocusRequester.Default
                }
            }
            // Right at the end of a row stays there, rather than going to whatever is up and to the right.
            exit = { direction -> if (direction == FocusDirection.Right) FocusRequester.Cancel else FocusRequester.Default }
        }
        .focusGroup()
}

/** A tile in a [carousel], [index] along it. */
@Composable
fun Modifier.carouselTile(carousel: Carousel, index: Int, start: Int = 0): Modifier {
    val own = remember { FocusRequester() }
    DisposableEffect(carousel, index) {
        if (carousel.leftAt == index) carousel.left = own
        onDispose { if (carousel.left === own) carousel.left = null }
    }
    return this
        .focusRequester(own)
        .then(if (index == start) Modifier.focusRequester(carousel.first) else Modifier)
        .onFocusChanged {
            if (it.hasFocus) {
                carousel.leftAt = index
                carousel.left = own
            }
        }
}
