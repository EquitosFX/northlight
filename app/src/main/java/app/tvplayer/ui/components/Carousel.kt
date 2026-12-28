package app.tvplayer.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.lazy.LazyListPrefetchStrategy
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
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

    /** Each tile that's there, by its number. */
    internal val tiles = HashMap<Int, FocusRequester>()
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
        // Along the row, the next tile is known by its number. (Left to itself, Compose compares the place of
        // everything on the screen to find what's nearest: 10 ms and more a press on a Chromecast.)
        .onPreviewKeyEvent { event ->
            if (event.type != KeyEventType.KeyDown || (event.key != Key.DirectionLeft && event.key != Key.DirectionRight)) return@onPreviewKeyEvent false
            // At the end of the row there's nowhere to go (see exit, above): no need to search the screen to find that out.
            if (event.key == Key.DirectionRight && carousel.leftAt >= 0 && carousel.leftAt == row.layoutInfo.totalItemsCount - 1) return@onPreviewKeyEvent true
            val to = carousel.leftAt + if (event.key == Key.DirectionRight) 1 else -1
            if (carousel.leftAt < 0 || to < 0 || row.layoutInfo.visibleItemsInfo.none { it.index == to }) return@onPreviewKeyEvent false
            val tile = carousel.tiles[to] ?: return@onPreviewKeyEvent false
            runCatching { tile.requestFocus() }.isSuccess && carousel.leftAt == to
        }
        .focusGroup()
}

/** A tile in a [carousel], [index] along it. */
@Composable
fun Modifier.carouselTile(carousel: Carousel, index: Int, start: Int = 0): Modifier {
    val own = remember { FocusRequester() }
    DisposableEffect(carousel, index) {
        if (carousel.leftAt == index) carousel.left = own
        // (The highlighted tile's number has changed: one came or went before it.)
        else if (carousel.left === own) carousel.leftAt = index
        carousel.tiles[index] = own
        onDispose {
            if (carousel.tiles[index] === own) carousel.tiles.remove(index)
        }
    }
    DisposableEffect(carousel) { onDispose { if (carousel.left === own) carousel.left = null } }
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

/**
 * A row's scroll position, for a row inside a page that scrolls: when the page gets its next row ready ahead
 * of time, all the tiles that will show are made then, a few at a time while nothing's happening, rather
 * than the first two then and the rest in the moment the row comes into view.
 */
@OptIn(ExperimentalFoundationApi::class)
fun readyRow(index: Int = 0, offset: Int = 0): LazyListState = LazyListState(index, offset, LazyListPrefetchStrategy(TILES_ACROSS))

/** [readyRow], remembered (its place too, once it has scrolled out of sight). */
@Composable
fun rememberReadyRow(): LazyListState = rememberSaveable(
    saver = androidx.compose.runtime.saveable.listSaver(
        save = { listOf(it.firstVisibleItemIndex, it.firstVisibleItemScrollOffset) },
        restore = { readyRow(it[0], it[1]) },
    ),
) { readyRow() }

/** About how many tiles show across a TV. */
private const val TILES_ACROSS = 7

/**
 * The same for a grid of posters: the arrows go to the next poster by its number, where it's on screen.
 * Mark the grid with [gridSteps] and its posters with [gridStep].
 */
class GridSteps {
    internal var at = -1
    internal val posters = HashMap<Int, FocusRequester>()
}

fun Modifier.gridSteps(steps: GridSteps, grid: LazyGridState): Modifier = onPreviewKeyEvent { event ->
    if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
    val info = grid.layoutInfo
    val across = info.maxSpan
    val column = info.visibleItemsInfo.firstOrNull { it.index == steps.at }?.column ?: return@onPreviewKeyEvent false
    // (Off an edge, or into a last row that's part full: left to Compose, as before.)
    val to = when (event.key) {
        Key.DirectionDown -> steps.at + across
        Key.DirectionUp -> steps.at - across
        Key.DirectionRight -> if (column < across - 1) steps.at + 1 else -1
        Key.DirectionLeft -> if (column > 0) steps.at - 1 else -1
        else -> -1
    }
    if (to < 0 || info.visibleItemsInfo.none { it.index == to }) return@onPreviewKeyEvent false
    val poster = steps.posters[to] ?: return@onPreviewKeyEvent false
    runCatching { poster.requestFocus() }.isSuccess && steps.at == to
}

@Composable
fun Modifier.gridStep(steps: GridSteps, index: Int): Modifier {
    val own = remember(steps, index) { steps.posters.getOrPut(index) { FocusRequester() } }
    return this.focusRequester(own).onFocusChanged { if (it.hasFocus) steps.at = index }
}
