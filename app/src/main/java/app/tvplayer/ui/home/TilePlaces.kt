package app.tvplayer.ui.home

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import app.tvplayer.core.home.TilePick
import app.tvplayer.core.home.TilePicks
import app.tvplayer.core.home.TileRow
import app.tvplayer.core.home.TileSpot
import app.tvplayer.ui.components.Carousel
import app.tvplayer.ui.components.LocalAutoFocus
import app.tvplayer.ui.components.LocalHoldFocus
import app.tvplayer.ui.components.Quiet
import app.tvplayer.ui.components.readyRow
import kotlinx.coroutines.delay

/**
 * Where a page of rows of tiles (Home, Recents, My list) had got to, kept while something picked on it is
 * watched or its page is open, so coming back is to that tile. The page is made again each time it's shown;
 * opened afresh (from the menu, say) it starts at its top.
 */
class TilePlaces {
    /** Set as a tile is opened; cleared once the page is back, or when another section is gone to instead. */
    var returning = false

    internal var list = LazyListState()
    private val rows = HashMap<String, LazyListState>()
    private val carousels = HashMap<String, Carousel>()

    /** The tile opened last, and the one with the highlight now (null when it's anywhere else). */
    internal var opened: TilePick? = null
    internal var on: TilePick? = null

    /** The tile that had the highlight, just taken away: the next one is to have it. */
    internal var gone: TilePick? = null

    internal fun row(id: String) = rows.getOrPut(id) { readyRow() }
    internal fun carousel(id: String) = carousels.getOrPut(id) { Carousel() }

    internal fun open(pick: TilePick) {
        opened = pick
        returning = true
    }

    /** What's being held is opened from its quick actions. */
    internal fun openHeld() {
        on?.let { open(it) }
    }

    internal fun startAfresh() {
        list = LazyListState()
        rows.clear()
        carousels.clear()
        opened = null
        on = null
    }
}

/** What tells a tile from the others in its row, whatever else about it changes. */
internal val Tile.identity: String get() = vod?.url ?: channelKey ?: open?.let { "${it.kind}|${it.url}" } ?: title

/** Notes when [pick] has the highlight. */
internal fun Modifier.tileOf(places: TilePlaces, pick: TilePick): Modifier = onFocusChanged {
    val on = places.on
    if (it.hasFocus) {
        places.on = pick
    } else if (on != null && on.row == pick.row && (on.tile == pick.tile || on.tileAt == pick.tileAt)) {
        places.on = null
    }
}

/**
 * Whether the page is being come back to (its places kept as they were) rather than opened afresh. Once for
 * each time it's shown, before its rows are made.
 */
@Composable
internal fun rememberComingBack(places: TilePlaces): Boolean = remember {
    if (!places.returning) places.startAfresh()
    places.on = null
    places.gone = null
    places.returning
}

/**
 * Keeps the highlight in its place on a page of [rows]. Come [back] to, it goes to the tile that was opened,
 * and follows it for a moment (Continue watching puts what was just watched first, a little after). When the
 * tile with the highlight is taken away, it goes to the next one. [itemAt] is which of the page's list a tile
 * is in, and [slides] whether its row scrolls sideways. [top] has the highlight otherwise.
 */
@Composable
internal fun KeepPlace(places: TilePlaces, rows: List<TileRow>, back: Boolean, top: FocusRequester, itemAt: (TileSpot) -> Int, slides: (TileSpot) -> Boolean = { true }) {
    val autoFocus = LocalAutoFocus.current
    val holdFocus = LocalHoldFocus.current
    val rowsNow by rememberUpdatedState(rows)
    val itemNow by rememberUpdatedState(itemAt)
    val slidesNow by rememberUpdatedState(slides)

    /** Whether [spot]'s tile took the highlight. */
    fun focus(spot: TileSpot): Boolean {
        val row = rowsNow.getOrNull(spot.rowAt) ?: return false
        val tile = places.carousel(row.id).tiles[spot.tileAt] ?: return false
        if (runCatching { tile.requestFocus() }.isFailure) return false
        val wanted = row.tiles.getOrNull(spot.tileAt) ?: return false
        val on = places.on ?: return false
        // (Tiles that don't slide keep their places as what's in them moves up: the highlight was there already.)
        if (!slidesNow(spot) && on.row == row.id && on.tileAt == spot.tileAt) places.on = on.copy(tile = wanted)
        return places.on?.tile == wanted
    }

    suspend fun goToTop() {
        if (places.list.firstVisibleItemIndex > 0) {
            holdFocus()
            runCatching { places.list.scrollToItem(0) }
        }
        withFrameNanos { }
        withFrameNanos { }
        runCatching { top.requestFocus() }
    }

    /** The highlight to [pick] (or whatever stands in for it), scrolled to if it's out of sight. */
    suspend fun goTo(pick: TilePick) {
        val spot = TilePicks.landing(rowsNow, pick) ?: return goToTop()
        val row = rowsNow[spot.rowAt]
        val item = itemNow(spot)
        val slides = slidesNow(spot)
        val pageThere = places.list.layoutInfo.visibleItemsInfo.any { it.index == item }
        val rowThere = !slides || places.row(row.id).layoutInfo.visibleItemsInfo.any { it.index == spot.tileAt }
        if (pageThere && rowThere && focus(spot)) return
        // Kept in the page meanwhile, rather than falling to the menu.
        holdFocus()
        if (!pageThere) {
            runCatching { places.list.scrollToItem(item) }
            withFrameNanos { }
        }
        if (slides && !rowThere) runCatching { places.row(row.id).scrollToItem(spot.tileAt) }
        withFrameNanos { }
        withFrameNanos { }
        if (!focus(spot)) goToTop()
    }

    LaunchedEffect(Unit) {
        places.returning = false
        if (!autoFocus()) return@LaunchedEffect
        val pick = places.opened
        if (!back || pick == null) {
            runCatching { top.requestFocus() }
            return@LaunchedEffect
        }
        goTo(pick)
        // (Any key, and it's left where he has put it.)
        val lastKey = Quiet.lastKeyAt
        repeat(FOLLOW_TIMES) {
            delay(100)
            if (Quiet.lastKeyAt != lastKey || places.on?.tile != pick.tile || TilePicks.find(rowsNow, pick) == null) return@LaunchedEffect
            goTo(pick)
        }
    }

    // Worked out as the change is about to be drawn, while the highlight is still on the tile that's going.
    val before = remember { arrayOf(rows) }
    remember(rows) {
        places.on?.takeIf { TilePicks.find(rows, it) == null }?.let { on ->
            // (Where it stood just before: tiles may have come and gone since it took the highlight.)
            val at = TilePicks.find(before[0], on)
            places.gone = if (at == null) on else on.copy(rowAt = at.rowAt, tileAt = at.tileAt)
        }
        before[0] = rows
        true
    }
    // (Started again if the rows change again meanwhile, and done with only once the highlight has landed.)
    LaunchedEffect(rows) {
        val gone = places.gone ?: return@LaunchedEffect
        goTo(gone)
        places.gone = null
    }
}

/** For how many tenths of a second after coming back the tile is followed. */
private const val FOLLOW_TIMES = 20
