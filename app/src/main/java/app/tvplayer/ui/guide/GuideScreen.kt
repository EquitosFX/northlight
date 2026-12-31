package app.tvplayer.ui.guide

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.ui.semantics.text
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.clickable
import androidx.compose.ui.layout.layout
import androidx.compose.ui.draw.drawBehind
import app.tvplayer.ui.components.fadeBottomEdge
import app.tvplayer.ui.components.MeasureOpen
import app.tvplayer.ui.components.attempt
import androidx.compose.ui.text.drawText
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.drawWithContent
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import androidx.compose.ui.platform.testTag
import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.layout.Layout
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.focus.focusProperties
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.runtime.mutableFloatStateOf
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.derivedStateOf
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.LazyListState
import kotlinx.coroutines.delay
import app.tvplayer.ui.components.LocalHoldFocus
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import app.tvplayer.core.catchup.Catchup
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.focus.onFocusChanged
import app.tvplayer.ui.components.entersAt
import app.tvplayer.ui.components.EntryFocus
import app.tvplayer.ui.components.EntryPoint
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.tvplayer.core.live.Lineup
import app.tvplayer.core.live.LineupChannel
import app.tvplayer.data.ChannelsRepository
import app.tvplayer.data.db.ProgrammeEntity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.tvplayer.ui.components.FocusSurface
import app.tvplayer.ui.components.Label
import app.tvplayer.ui.components.Logo
import app.tvplayer.ui.components.clockTime
import app.tvplayer.ui.components.LocalAutoFocus
import app.tvplayer.ui.theme.AppTheme
import app.tvplayer.ui.theme.AppType

private const val MINUTE = 60_000L
private const val HALF_HOUR = 30 * MINUTE
private const val HOUR = 60 * MINUTE

/** How much time the grid shows at once. */
private const val WINDOW = 2 * HOUR

private val ChannelColumn = 214.dp
private val RowHeight = 46.dp
private const val DAY = 24 * HOUR

/** A little larger than the app's standard sizes, so the guide reads easily from the sofa. */
private val GuideChannelText = AppType.title.copy(fontSize = 15.sp)
private val GuideCellText = AppType.body.copy(fontSize = 15.sp, fontWeight = FontWeight.Medium)

/** The guide's sizes (Settings › TV guide). */
private data class GuideLook(
    val rowHeight: androidx.compose.ui.unit.Dp,
    val channelText: androidx.compose.ui.text.TextStyle,
    val cellText: androidx.compose.ui.text.TextStyle,
    val logos: Boolean,
    val details: Boolean,
) {
    companion object {
        fun of(size: Int, logos: Boolean, details: Boolean) = when (size) {
            0 -> GuideLook(38.dp, GuideChannelText.copy(fontSize = 13.sp), GuideCellText.copy(fontSize = 13.sp), logos, details)
            2 -> GuideLook(58.dp, GuideChannelText.copy(fontSize = 18.sp), GuideCellText.copy(fontSize = 18.sp), logos, details)
            else -> GuideLook(RowHeight, GuideChannelText, GuideCellText, logos, details)
        }
    }
}
private val GuideTitleText = AppType.detailTitle
private val GuideMetaText = AppType.metaLarge
private val GuideBodyText = AppType.bodyLarge
private val SideMargin = 14.dp
private val ListingsEndMargin = 40.dp
private const val FAVOURITES = "\u0000favourites"

/** The guide's category, kept while Skyfall is open (the guide itself is rebuilt each time it's shown). */
class GuideMemory {
    var group: String? = null
    /** Whether the guide has read its channels (and so can put focus on one). */
    var loaded by mutableStateOf(false)
    /** Programmes already read, kept while Skyfall is open (until the TV guide is downloaded again). */
    internal val programmes = ProgrammeCache()
    /** The favourites and the guide's sizes as last seen, so it opens as it was rather than settling into it. */
    internal var favourites: Set<String> = emptySet()
    internal var textSize = 1
    internal var logos = true
    internal var details = true
    internal var aToZ = false

    /** How smoothly the guide moves, for Settings › Updates and diagnostics › Speed. */
    internal val frames = app.tvplayer.ui.components.FrameWatch("TV guide moving")

    /**
     * Reads the channel list and the first screenful of the last-used category's programmes in the
     * background, so the guide opens straight away the first time too.
     */
    suspend fun warmUp(channels: ChannelsRepository) {
        val loaded = channels.lineup()
        programmes.checkStamp(channels.programmeStamp())
        val favs = attempt { channels.favouriteKeys.first() }.getOrDefault(emptySet())
        favourites = favs
        val start = group?.takeIf { it == FAVOURITES || it in loaded.groups }
        val now = System.currentTimeMillis()
        programmes.prefetch(channels, channelsIn(loaded, start, favs).take(PREFETCH_ROWS), originFor(now - now % HALF_HOUR))
    }
}

/** The programme the viewer is on, for the header. A null programme means the channel has no guide data. */
private data class Focused(
    val channel: LineupChannel,
    val programme: ProgrammeEntity?,
    /** Its programmes are still being read, so nothing is said about them yet. */
    val waiting: Boolean = false,
)

/** Whether what's on now can be watched from its beginning: the channel keeps catch-up. */
private fun canRestart(on: Focused): Boolean {
    val programme = on.programme ?: return false
    return (on.channel.catchupDays ?: 0) > 0 && System.currentTimeMillis() in programme.start until programme.stop
}

/** Up or Down in the grid: the row to move to, and the time whose programme to land on there. */
private data class Jump(val row: Int, val time: Long)

/** Up or Down to [row]: the [count] rows beyond it are read before they're reached. */
private class Ahead(val row: Int, val down: Boolean, val count: Int)

/**
 * The TV guide: an information header for the focused programme, then channels down the side and
 * programmes laid across by time. Moving past either edge slides the grid an hour.
 * Selecting a programme that is on now, or a channel with no guide data, plays that channel.
 */
@Composable
fun GuideScreen(
    channels: ChannelsRepository,
    onPlay: (LineupChannel) -> Unit,
    /** Plays a past programme again, on a channel whose provider keeps catch-up. */
    onCatchup: (LineupChannel, ProgrammeEntity) -> Unit,
    /** Ids ("channelKey|start") of programmes with a reminder set. */
    reminders: Set<String> = emptySet(),
    /** Sets or cancels a reminder for a programme still to come. */
    onRemind: (LineupChannel, ProgrammeEntity) -> Unit = { _, _ -> },
    /** Channels that failed the last channel check (Settings › TV guide › Check channels). */
    notWorking: Set<String> = emptySet(),
    /** The live channel playing (in the small picture) when the guide opens: it opens on that channel. */
    watching: String? = null,
    /** The category last used, kept while Skyfall is open so the guide comes back to it. */
    memory: GuideMemory = remember { GuideMemory() },
    /** For the guide's sizes (Settings › TV guide). */
    settings: app.tvplayer.data.SettingsRepository? = null,
    /** For the highlighted programme's picture in the details at the top (with a TMDB key). */
    metadata: app.tvplayer.data.MetadataRepository? = null,
) {
    val colors = AppTheme.colors
    // The time now, moved on as the guide stays open (in quiet moments), so what's on now, the days and
    // "back to now" are never those of when it was opened.
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val liveStart = now - now % HALF_HOUR
    // Sizes from Settings › TV guide.
    val textSize by (settings?.guideTextSize ?: kotlinx.coroutines.flow.flowOf(1)).collectAsStateWithLifecycle(initialValue = memory.textSize)
    val showLogos by (settings?.guideLogos ?: kotlinx.coroutines.flow.flowOf(true)).collectAsStateWithLifecycle(initialValue = memory.logos)
    val categoriesAtoZ by (settings?.categoriesAtoZ ?: kotlinx.coroutines.flow.flowOf(false)).collectAsStateWithLifecycle(initialValue = memory.aToZ)
    val showDetails by (settings?.guideDetails ?: kotlinx.coroutines.flow.flowOf(true)).collectAsStateWithLifecycle(initialValue = memory.details)
    SideEffect {
        memory.textSize = textSize
        memory.logos = showLogos
        memory.aToZ = categoriesAtoZ
        memory.details = showDetails
    }
    val look = remember(textSize, showLogos, showDetails) { GuideLook.of(textSize, showLogos, showDetails) }
    // Programmes already read (this visit, an earlier one, or in the background), so a row that comes
    // back (or a category changed to) shows them straight away instead of drawing empty and filling in.
    val programmeCache = memory.programmes
    // The category list on the left: Favourites, All channels, then the playlist's groups.
    // Everything the first screenful needs is usually in memory already (read in the background, or from
    // last time): then the guide is drawn at once, complete, and checked for anything newer afterwards.
    val ready = remember {
        channels.knownLineup()?.takeIf { !it.isEmpty }?.let { known ->
            val opening = openingOf(known, memory, watching, memory.favourites)
            opening.takeIf { opening.firstRows.all { programmeCache.get(it, originFor(liveStart)) != null } }
        }
    }
    var group by remember { mutableStateOf(ready?.group) }
    var pendingGroup by remember { mutableStateOf(ready?.group) }
    // Opening while a channel plays: straight to its listings, on that channel.
    var startInListings by remember { mutableStateOf(ready?.onWatched ?: false) }
    // Goes up when a newer TV guide turns out to have been downloaded: the rows read their programmes again.
    var newerGuide by remember { mutableIntStateOf(0) }
    val lineup by produceState<Lineup?>(initialValue = ready?.lineup) {
        if (ready != null) {
            memory.group = ready.group
            val now = channels.lineup()
            if (programmeCache.checkStamp(channels.programmeStamp())) newerGuide++
            // (The same list, unless a playlist has been reloaded since.)
            if (ready.group != null && ready.group != FAVOURITES && ready.group !in now.groups) {
                group = null
                pendingGroup = null
                memory.group = null
            }
            value = now
            return@produceState
        }
        val began = android.os.SystemClock.uptimeMillis()
        val loaded = channels.lineup()
        // A TV guide downloaded since the programmes were read: read them afresh.
        programmeCache.checkStamp(channels.programmeStamp())
        val read = android.os.SystemClock.uptimeMillis()
        val favs = attempt { channels.favouriteKeys.first() }.getOrDefault(emptySet())
        memory.favourites = favs
        val opening = openingOf(loaded, memory, watching, favs)
        group = opening.group
        pendingGroup = opening.group
        memory.group = opening.group
        startInListings = opening.onWatched
        // The first screenful's programmes are read before the guide shows, so it opens complete.
        programmeCache.prefetch(channels, opening.firstRows, originFor(liveStart))
        val done = android.os.SystemClock.uptimeMillis()
        app.tvplayer.ui.components.Timing.record("TV guide: channel list", read - began)
        app.tvplayer.ui.components.Timing.record("TV guide: programmes", done - read)
        value = loaded
    }
    // The guide goes back as far as the longest catch-up any channel has.
    val earliest = remember(lineup) {
        val days = lineup?.channels?.maxOfOrNull { it.catchupDays ?: 0 } ?: 0
        val from = now - days * DAY
        from - from % HALF_HOUR
    }
    val windowState = remember { mutableLongStateOf(liveStart) }
    var windowStart by windowState
    // The time now, for the line through the listings: kept up to date while the guide is open.
    val clock = remember { mutableLongStateOf(System.currentTimeMillis()) }
    var followNow by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(15_000)
            clock.longValue = System.currentTimeMillis()
            // Each minute, but never in the middle of someone moving about.
            val quietFor = android.os.SystemClock.uptimeMillis() - app.tvplayer.ui.components.Quiet.lastKeyAt
            if (clock.longValue - now >= 60_000 && quietFor > 5_000) {
                // The listings follow into the next half hour if they were showing now and nobody has
                // touched the remote for a while (someone choosing something keeps their place).
                val follow = windowState.longValue == now - now % HALF_HOUR && quietFor > 60_000
                now = clock.longValue
                if (follow) followNow++
            }
        }
    }
    // Read lazily by the rows, so moving the window doesn't rebuild them.
    val window: () -> Long = remember { { windowState.longValue } }
    // Read only by the header (and when sliding the grid), so moving around the grid doesn't redraw every row.
    val focusedState = remember { mutableStateOf<Focused?>(null) }
    val firstFocus = remember { FocusRequester() }
    val entryFocus = remember { FocusRequester() }
    var placedFocus by remember { mutableStateOf(false) }
    var openAfterSwitch by remember { mutableIntStateOf(0) }
    // OK on a category the listings haven't changed to yet: change now (no pause) and go in.
    var openRequested by remember { mutableStateOf(false) }
    val favourites by channels.favouriteKeys.collectAsStateWithLifecycle(initialValue = memory.favourites)
    SideEffect { memory.favourites = favourites }
    LaunchedEffect(pendingGroup, openRequested) {
        val target = pendingGroup
        if (target != group) {
            val loaded = lineup ?: return@LaunchedEffect
            // The new category's first screenful of programmes is read while the highlight rests,
            // and the listings change in one go once it's ready: the old ones stay until then.
            coroutineScope {
                val ready = async {
                    programmeCache.prefetch(channels, channelsIn(loaded, target, favourites).take(PREFETCH_ROWS), originFor(windowState.longValue))
                }
                if (!openRequested) delay(CATEGORY_SETTLE_MILLIS)
                ready.await()
            }
            group = target
            memory.group = target
        }
        if (openRequested) {
            openRequested = false
            openAfterSwitch++
        }
    }

    val current = lineup
    MeasureOpen(name = "TV guide", ready = current != null)
    LaunchedEffect(current != null) { memory.loaded = current != null }
    if (current == null || current.isEmpty) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Label(
                text = if (current == null) "Loading the guide…" else "No live channels yet. Add a playlist in Settings › Playlists.",
                style = AppType.headline,
                color = colors.textDim,
            )
        }
        return
    }

    val holdFocus = LocalHoldFocus.current

    // Moving along by an hour slides the grid smoothly. The programmes for several hours either side
    // are already laid out, so only the drawing moves: nothing is rebuilt or loaded.
    val slideMillis = remember { floatArrayOf(0f) }
    val slideTick = remember { mutableFloatStateOf(0f) }
    val slideScope = rememberCoroutineScope()
    var slideJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    fun moveWindow(target: Long) {
        val delta = windowStart - target
        if (delta == 0L) return
        slideJob?.cancel()
        if (kotlin.math.abs(delta) <= WINDOW) {
            val from = slideMillis[0] + delta
            slideMillis[0] = from
            slideTick.floatValue = from
            slideJob = slideScope.launch {
                androidx.compose.animation.core.animate(from, 0f, animationSpec = tween<Float>(SLIDE_MILLIS, easing = FastOutSlowInEasing)) { value, _ ->
                    slideMillis[0] = value
                    slideTick.floatValue = value
                }
            }
        } else {
            slideMillis[0] = 0f
            slideTick.floatValue = 0f
        }
        windowStart = target
    }
    // Read only while drawing, so the slide doesn't rebuild anything.
    val slide: () -> Float = remember { { slideTick.floatValue } }
    // The hours the rows have laid out: moves on only every few hours of moving along.
    val origin = originFor(windowStart)

    // The highlighted programme stays where it is (it's always still in view after an hour's move).
    fun shift(by: Long) {
        val target = (windowStart + by).coerceIn(earliest, liveStart + 7 * 24 * HOUR - WINDOW)
        if (target == windowStart) return
        moveWindow(target)
    }
    val latestShift by androidx.compose.runtime.rememberUpdatedState<(Long) -> Unit>(::shift)
    val onShift: (Long) -> Unit = remember { { by -> latestShift(by) } }

    // Once a category is chosen the categories step aside and the listings fill the screen.
    // Back (from the top channel) brings them back with the chosen one highlighted; Back again goes to the side menu.
    var listings by remember { mutableStateOf(startInListings) }
    var backToCategories by remember { mutableStateOf(false) }
    val categoryFocus = remember { FocusRequester() }
    // Kept here, so the category list is still scrolled to the chosen category when it comes back.
    val categoryList = rememberLazyListState()
    LaunchedEffect(backToCategories) {
        if (!backToCategories) return@LaunchedEffect
        withFrameNanos { }
        runCatching { categoryFocus.requestFocus() }
        backToCategories = false
    }

    // Favourites taken off while looking at Favourites stay in the list until the category changes,
    // so the row being looked at doesn't vanish from under the highlight.
    val favouritesSeen = remember(group) { HashSet<String>() }
    val rows = remember(current, group, favourites) {
        if (group == FAVOURITES) {
            app.tvplayer.data.FavouriteOrder.sort(current.channels.filter { it.key in favourites || it.key in favouritesSeen })
                .also { shown -> shown.forEach { favouritesSeen += it.key } }
        } else {
            channelsIn(current, group, favourites)
        }
    }
    // Where Right or OK from the categories lands: the playing channel if it's in this category, else the top one.
    val entryIndex = remember(rows, watching) { rows.indexOfFirst { it.key == watching }.coerceAtLeast(0) }
    // Holding Up or Down (or pressing very fast) moves at a pace the TV box can keep up with,
    // instead of piling up moves until it freezes.
    val lastMove = remember { longArrayOf(0L) }
    // Up and Down keep to one moment in time: what's on now (or, after moving along a row, the start
    // of the programme moved to), so a short programme never pulls the highlight later and later.
    val anchor = remember { longArrayOf(0L) }
    val focusedRow = remember { intArrayOf(-1) }
    val movingVertically = remember { booleanArrayOf(false) }
    val jumpState = remember { mutableStateOf<Jump?>(null) }
    // How to put the highlight straight onto each channel's row (by its key), for those drawn.
    val landers = remember { HashMap<String, (Long) -> Boolean>() }
    // Focus parked while Back takes the grid back to now; the listings stay open meanwhile.
    var holdingForJump by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        // Watched from here rather than read by the screen itself, so a move up or down doesn't run the
        // whole guide again. (Both together: a move that starts and lands between two looks still ends the holding.)
        snapshotFlow { jumpState.value to holdingForJump }.collectLatest { (pending, _) ->
            if (pending == null) {
                holdingForJump = false
                return@collectLatest
            }
            // A move that can't land (that row has nothing to land on) is let go of, and focus never
            // stays parked: it goes to the first channel.
            delay(JUMP_GIVE_UP_MILLIS)
            if (jumpState.value === pending) {
                jumpState.value = null
                if (holdingForJump) runCatching { entryFocus.requestFocus() }
            }
        }
    }
    val rowsList = remember(group) { LazyListState(firstVisibleItemIndex = (entryIndex - 2).coerceAtLeast(0)) }
    val gridScope = rememberCoroutineScope()
    val latestEntry by androidx.compose.runtime.rememberUpdatedState(entryIndex)
    val latestList by androidx.compose.runtime.rememberUpdatedState(rowsList)
    // Into the listings (OK or Right on a category, or opening on what's playing): the entry channel
    // is scrolled into view if needed, then highlighted on what's on now.
    LaunchedEffect(openAfterSwitch) {
        if (openAfterSwitch == 0) return@LaunchedEffect
        withFrameNanos { }
        val list = latestList
        val target = latestEntry
        if (list.layoutInfo.visibleItemsInfo.none { it.index == target }) {
            runCatching { list.scrollToItem((target - 2).coerceAtLeast(0)) }
        }
        // Up to a second for its programmes to load.
        repeat(60) {
            if (runCatching { entryFocus.requestFocus() }.isSuccess) {
                listings = true
                return@LaunchedEffect
            }
            withFrameNanos { }
        }
    }
    // Opened straight onto the playing channel (from a shortcut rather than the menu): focus goes there.
    val autoFocusGuide = LocalAutoFocus.current
    LaunchedEffect(Unit) { if (listings && autoFocusGuide()) openAfterSwitch++ }
    // The rows Up and Down are heading for are read before they're reached, so they show filled in and
    // can take the highlight at once. Only the latest move counts: held presses don't pile up.
    val ahead = remember { Channel<Ahead>(Channel.CONFLATED) }
    val latestRows by androidx.compose.runtime.rememberUpdatedState(rows)
    LaunchedEffect(Unit) {
        for (move in ahead) {
            val all = latestRows
            val next = if (move.down) move.row + 1..move.row + move.count else move.row - 1 downTo move.row - move.count
            programmeCache.prefetch(channels, next.mapNotNull { all.getOrNull(it) }, originFor(windowState.longValue))
        }
    }
    // Once the highlight has rested: the hours either side and the days either side, for the channels
    // showing, so moving along or changing day finds them ready too.
    LaunchedEffect(earliest, liveStart) {
        snapshotFlow { focusedState.value to originFor(windowState.longValue) }.collectLatest { (on, from) ->
            if (on == null) return@collectLatest
            delay(REST_MILLIS)
            val all = latestRows
            val showing = latestList.layoutInfo.visibleItemsInfo.mapNotNull { all.getOrNull(it.index) }
            for (other in listOf(from + CHUNK, from - CHUNK, from + DAY, from - DAY)) {
                // (Not where the guide can't go.)
                if (other + SPAN <= earliest || other >= liveStart + 7 * DAY) continue
                programmeCache.prefetch(channels, showing, other)
            }
        }
    }
    val favouriteScope = rememberCoroutineScope()
    // What OK was held on, whose choices are showing.
    var heldOn by remember { mutableStateOf<Focused?>(null) }

    // Back, down the list: straight to the top channel, at the same time. Back on the top channel
    // brings the categories back.
    BackHandler(enabled = listings) {
        val row = jumpState.value?.row ?: focusedRow[0]
        if (row > 0 && rows.isNotEmpty()) {
            holdingForJump = true
            holdFocus()
            movingVertically[0] = true
            jumpState.value = Jump(0, anchor[0].takeIf { it > 0 } ?: System.currentTimeMillis())
            gridScope.launch { rowsList.scrollToItem(0) }
        } else {
            listings = false
            backToCategories = true
        }
    }

    // Back, after moving to another time or day: back to now, on the same channel's programme on now.
    BackHandler(enabled = listings && windowStart != liveStart && focusedRow[0] >= 0) {
        val row = focusedRow[0]
        val nowAgain = System.currentTimeMillis()
        holdingForJump = true
        holdFocus()
        anchor[0] = nowAgain
        movingVertically[0] = true
        jumpState.value = Jump(row, nowAgain)
        moveWindow(liveStart)
    }

    // Holding Left or Right on a programme jumps a whole day, to the same time (and the same channel).
    // The listings dip for a moment and the day's name shows in the middle, so the jump is easy to follow.
    var dayShown by remember { mutableStateOf<Long?>(null) }
    var dayShownTick by remember { mutableIntStateOf(0) }
    val dayDip = remember { Animatable(1f) }
    fun jumpDay(direction: Int) {
        val row = focusedRow[0]
        if (row < 0) return
        val target = (windowStart + direction * DAY).coerceIn(earliest, liveStart + 7 * 24 * HOUR - WINDOW)
        if (target == windowStart) return
        val time = (anchor[0].takeIf { it > 0 } ?: System.currentTimeMillis()) + (target - windowStart)
        anchor[0] = time
        holdingForJump = true
        holdFocus()
        movingVertically[0] = true
        jumpState.value = Jump(row, time)
        moveWindow(target)
        dayShown = time
        dayShownTick++
        gridScope.launch {
            dayDip.snapTo(0.35f)
            dayDip.animateTo(1f, tween(DAY_DIP_MILLIS, easing = FastOutSlowInEasing))
        }
    }
    val latestJumpDay by androidx.compose.runtime.rememberUpdatedState<(Int) -> Unit>(::jumpDay)
    val onDayJump: (Int) -> Unit = remember { { direction -> latestJumpDay(direction) } }
    LaunchedEffect(dayShownTick) {
        if (dayShown == null) return@LaunchedEffect
        delay(DAY_TOAST_MILLIS)
        dayShown = null
    }

    // The listings are always laid out at their full width; with the categories showing they're just
    // drawn further right. Showing or hiding the categories slides the two along together, so
    // nothing is measured or laid out again (that was the jolt going in and out of the listings).
    val categoriesShown = remember { Animatable(if (listings) 0f else 1f) }
    LaunchedEffect(listings) {
        categoriesShown.animateTo(if (listings) 0f else 1f, tween(PANEL_MILLIS, easing = FastOutSlowInEasing))
    }
    val keepCategories by remember { derivedStateOf { !listings || categoriesShown.value > 0f } }
    val categoryWidth = 150.dp
    val hadFocus = remember { booleanArrayOf(false) }
    var gridFocused by remember { mutableStateOf(false) }
    // Left open into the next half hour: the listings move on to now, and the highlight with them.
    LaunchedEffect(followNow) {
        if (followNow == 0 || windowStart == liveStart) return@LaunchedEffect
        val row = focusedRow[0]
        if (listings && row >= 0 && gridFocused) {
            holdingForJump = true
            holdFocus()
            anchor[0] = now
            movingVertically[0] = true
            jumpState.value = Jump(row, now)
        }
        moveWindow(liveStart)
    }
    // In the listings, moving in from the side menu lands on the entry channel's programme on now.
    if (listings) EntryPoint(entryFocus)
    app.tvplayer.ui.components.WatchFrames(memory.frames)
    Box(
        modifier = Modifier
            .fillMaxSize()
            // Every key pressed in the guide: the frames drawn as it moves are timed (Speed report).
            .onPreviewKeyEvent {
                if (it.type == KeyEventType.KeyDown) memory.frames.poke()
                false
            }
            .padding(start = 34.dp)
            // Once anything in the guide has focus, it never jumps to the first programme by itself.
            // Leaving the guide altogether (to the side menu) brings the categories back for next time.
            .onFocusChanged {
                if (it.hasFocus) {
                    placedFocus = true
                    hadFocus[0] = true
                } else if (hadFocus[0] && !holdingForJump) {
                    hadFocus[0] = false
                    listings = false
                }
            }
            .focusGroup(),
    ) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer { translationX = categoriesShown.value * categoryWidth.toPx() }
            .onFocusChanged {
                gridFocused = it.hasFocus
                if (it.hasFocus) listings = true
            },
    ) {
        if (look.details) {
            Header(focusedState = focusedState, minute = now, reminders = reminders, favourites = favourites, metadata = metadata, modifier = Modifier.padding(horizontal = SideMargin))
        }
        DayBar(
            earliest = earliest,
            now = now,
            windowStart = windowStart,
            onDay = { dayStart ->
                // Same time of day on the chosen day (now, for today), within what the guide holds.
                val zone = java.time.ZoneId.systemDefault()
                val timeOfDay = java.time.Instant.ofEpochMilli(liveStart).atZone(zone).toLocalTime()
                val target = if (sameDay(dayStart, now)) {
                    liveStart
                } else {
                    java.time.Instant.ofEpochMilli(dayStart).atZone(zone).toLocalDate().atTime(timeOfDay).atZone(zone).toInstant().toEpochMilli()
                }
                moveWindow(target.coerceIn(earliest, liveStart + 7 * 24 * HOUR - WINDOW))
            },
        )
        TimeRuler(windowStart = windowStart, origin = origin, now = now, window = window, slide = slide, clock = { clock.longValue })
        if (rows.isEmpty()) {
            Label(
                text = if (group == FAVOURITES) "No favourites yet. Hold OK on a channel's programme in the guide, or press OK while watching and choose Add to Favourites." else "No channels in this group.",
                style = AppType.body,
                color = colors.textDim,
                maxLines = 2,
                modifier = Modifier.padding(horizontal = SideMargin, vertical = 12.dp),
            )
        }
        heldOn?.let { on ->
            val programme = on.programme
            val favourite = on.channel.key in favourites
            app.tvplayer.ui.components.AppDialog(
                title = programme?.title ?: on.channel.name,
                overline = "ON NOW · ${on.channel.name}",
                width = 700.dp,
                buttons = listOfNotNull(
                    programme?.let { app.tvplayer.ui.components.DialogButton("Watch from the start") { heldOn = null; onCatchup(on.channel, it) } },
                    app.tvplayer.ui.components.DialogButton("Watch live") { heldOn = null; onPlay(on.channel) },
                    app.tvplayer.ui.components.DialogButton(if (favourite) "Remove from favourites" else "★ Add to favourites") {
                        heldOn = null
                        favouriteScope.launch { channels.toggleFavourite(on.channel.key) }
                    },
                    app.tvplayer.ui.components.DialogButton("Cancel") { heldOn = null },
                ),
                onDismiss = { heldOn = null },
            )
        }
        val nowLineColor = colors.accent
        LazyColumn(
            contentPadding = PaddingValues(start = SideMargin, end = ListingsEndMargin, top = 4.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier
                .weight(1f)
                // Dips for a moment as a held Left or Right jumps a day.
                .graphicsLayer { alpha = dayDip.value }
                // The row cut off at the bottom fades away, so it's clear there are more channels below.
                .fadeBottomEdge(height = 40.dp) {
                    // Not over the highlighted channel: it's always shown at full strength.
                    val last = rowsList.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
                    rowsList.canScrollForward && (focusedState.value == null || !gridFocused || focusedRow[0] < last)
                }
                // A line down through every channel at the time now, so it's easy to see how far into each
                // programme it is. Drawn over the listings (and only redrawn as the grid slides or the minute changes).
                .drawWithContent {
                    drawContent()
                    val left = (SideMargin + ChannelColumn + 4.dp).toPx()
                    val right = size.width - ListingsEndMargin.toPx()
                    val shown = window() + slide()
                    val x = left + (clock.longValue - shown) * (right - left) / WINDOW
                    if (x in left..right) {
                        // Down to the last channel shown (not on into the empty space below a short list).
                        val info = rowsList.layoutInfo
                        val last = info.visibleItemsInfo.lastOrNull()
                        val bottom = if (last == null) 0f else (last.offset + last.size - info.viewportStartOffset).toFloat().coerceAtMost(size.height)
                        if (bottom > 0f) drawLine(nowLineColor, Offset(x, 0f), Offset(x, bottom), strokeWidth = 2.dp.toPx())
                    }
                }
                .onPreviewKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    if (event.key != Key.DirectionUp && event.key != Key.DirectionDown) return@onPreviewKeyEvent false
                    val native = event.nativeKeyEvent
                    // When the remote sent it, so a busy moment doesn't swallow repeats.
                    val time = native.eventTime
                    // Held down: every repeat the remote sends moves on (about 20 channels a second), and
                    // after a second and a half of holding, two channels at a time, then three. Each move
                    // carries on from where the last one is heading, so nothing waits for focus to land.
                    if (native.repeatCount > 0 && time - lastMove[0] < HELD_MOVE_MILLIS) return@onPreviewKeyEvent true
                    val pending = jumpState.value
                    if (pending != null && time - lastMove[0] > JUMP_TIMEOUT_MILLIS) jumpState.value = null
                    lastMove[0] = time
                    val heldFor = if (native.repeatCount > 0) native.eventTime - native.downTime else 0L
                    // (In a long list, faster still the longer it's held: thousands of channels in a few seconds.)
                    val step = when {
                        heldFor > 6_000 && rows.size > 1_500 -> 24
                        heldFor > 4_500 && rows.size > 400 -> 8
                        heldFor > 3_000 -> 3
                        heldFor > 1_500 -> 2
                        else -> 1
                    }
                    val from = jumpState.value?.row ?: focusedRow[0]
                    // Off the top: the day bar above, as usual.
                    if (from < 0) return@onPreviewKeyEvent false
                    val down = event.key == Key.DirectionDown
                    val to = (from + if (down) step else -step).coerceIn(0, rows.lastIndex)
                    if (to == from) return@onPreviewKeyEvent from != 0 || down
                    ahead.trySend(Ahead(to, down, if (native.repeatCount > 0) HELD_AHEAD_ROWS else PREFETCH_ROWS))
                    movingVertically[0] = true
                    val jump = Jump(to, jumpState.value?.time ?: anchor[0])
                    val key = rows[to].key
                    val visible = rowsList.layoutInfo.visibleItemsInfo
                    // On screen with its programmes there: the highlight moves now, in the next picture drawn.
                    // (Landing on a row brings it fully into view.)
                    if (visible.any { it.index == to && it.key == key } && landers[key]?.invoke(jump.time) == true) {
                        jumpState.value = null
                        return@onPreviewKeyEvent true
                    }
                    // Otherwise the row lands it itself, once it can.
                    jumpState.value = jump
                    // A row off screen is scrolled in first (to the bottom going down, the top going up).
                    if (visible.none { it.index == to }) {
                        val shown = visible.size.coerceAtLeast(2)
                        gridScope.launch {
                            // (Unless another press has overtaken this one.)
                            if (jumpState.value != jump) return@launch
                            rowsList.scrollToItem(if (down) (to - shown + 2).coerceAtLeast(0) else to)
                            if (jumpState.value == jump && landers[key]?.invoke(jump.time) == true) jumpState.value = null
                        }
                    }
                    true
                },
            state = rowsList,
        ) {
            itemsIndexed(rows, key = { _, channel -> channel.key }) { index, channel ->
                GuideRow(
                    look = look,
                    channel = channel,
                    channels = channels,
                    window = window,
                    slide = slide,
                    origin = origin,
                    now = now,
                    earliest = earliest,
                    entry = if (index == entryIndex) entryFocus else null,
                    onFocus = { programme, waiting ->
                        focusedState.value = Focused(channel, programme, waiting)
                        focusedRow[0] = index
                        // Moving along a row (not up or down) sets the moment Up and Down keep to.
                        if (!movingVertically[0]) {
                            val now2 = System.currentTimeMillis()
                            val windowStart = window()
                            anchor[0] = when {
                                programme == null -> maxOf(windowStart, minOf(now2, windowStart + WINDOW - MINUTE))
                                now2 in programme.start until programme.stop -> now2
                                else -> maxOf(programme.start, windowStart)
                            }
                        }
                        movingVertically[0] = false
                    },
                    jumpState = jumpState,
                    landers = landers,
                    index = index,
                    onShift = onShift,
                    onDayJump = onDayJump,
                    onPlay = { onPlay(channel) },
                    onCatchup = { programme -> onCatchup(channel, programme) },
                    reminders = reminders,
                    onRemind = { programme -> onRemind(channel, programme) },
                    notWorking = channel.key in notWorking,
                    cache = programmeCache,
                    newerGuide = newerGuide,
                    favourite = channel.key in favourites,
                    // Holding OK favourites the channel; on something that can be watched from its beginning,
                    // it offers that first.
                    onFavourite = {
                        val on = focusedState.value
                        if (on != null && canRestart(on)) heldOn = on else favouriteScope.launch { channels.toggleFavourite(channel.key) }
                    },
                    holdOpens = { focusedState.value?.let(::canRestart) == true },
                )
            }
        }
    }
    // Drawn over the listings' left edge, sliding off to the left as they slide in. While sliding
    // away they can't be highlighted, so Left from the listings still goes to the side menu.
    // The day a held Left or Right has jumped to, in the middle of the listings.
    androidx.compose.animation.AnimatedVisibility(
        visible = dayShown != null,
        enter = androidx.compose.animation.fadeIn(tween(120)) + androidx.compose.animation.scaleIn(tween(160), initialScale = 0.92f),
        exit = androidx.compose.animation.fadeOut(tween(260)),
        modifier = Modifier.align(Alignment.Center),
    ) {
        val at = remember(dayShownTick) { dayShown ?: System.currentTimeMillis() }
        Column(
            modifier = Modifier
                .clip(RoundedCornerShape(18.dp))
                .background(colors.scrim)
                .padding(horizontal = 30.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Label(text = "◀  " + (relativeDay(at, now) ?: "Today") + "  ▶", style = AppType.headline)
            Label(text = dayLabel(at) + " · from " + clockTime(at - at % HALF_HOUR), style = AppType.label, color = colors.textDim)
            Label(text = "Keep holding to go further · Back for now", style = AppType.caption, color = colors.textFaint)
        }
    }
    if (keepCategories) {
        Categories(
            groups = if (categoriesAtoZ) remember(current.groups) { current.groups.sortedBy { it.lowercase() } } else current.groups,
            selected = group,
            // Moving quickly through the categories doesn't build every one's listings on the way:
            // the channels change once the highlight has paused on a category.
            onSelect = { pendingGroup = it },
            // OK on a category moves into its listings (focus first, so it never falls out of the guide).
            onOpen = {
                if (pendingGroup != group) {
                    openRequested = true
                } else {
                    openAfterSwitch++
                }
            },
            currentFocus = categoryFocus,
            listState = categoryList,
            interactive = !listings,
            modifier = Modifier
                .width(categoryWidth)
                .fillMaxHeight()
                .graphicsLayer {
                    val shown = categoriesShown.value
                    translationX = -(1f - shown) * categoryWidth.toPx()
                    alpha = shown
                },
        )
    }
    }
}

/** Favourites, All channels and the playlist's groups. Moving through them changes the channels shown. */
@Composable
private fun Categories(
    groups: List<String>,
    selected: String?,
    onSelect: (String?) -> Unit,
    onOpen: () -> Unit,
    currentFocus: FocusRequester,
    listState: LazyListState,
    interactive: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val colors = AppTheme.colors
    val entries = remember(groups) { listOf<String?>(FAVOURITES, null) + groups }
    // Coming back to the categories lands on the chosen one.
    val entry = remember { EntryFocus() }
    val autoFocus = LocalAutoFocus.current
    LaunchedEffect(Unit) {
        // Make sure the chosen category is on screen, so there's something to land on.
        val index = entries.indexOf(selected).coerceAtLeast(0)
        withFrameNanos { }
        if (listState.layoutInfo.visibleItemsInfo.none { it.index == index }) {
            listState.scrollToItem((index - 3).coerceAtLeast(0))
            withFrameNanos { }
        }
        if (autoFocus()) runCatching { currentFocus.requestFocus() }
    }
    Column(modifier = modifier.padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Label(text = "TV guide", style = AppType.headline, modifier = Modifier.padding(start = 10.dp, bottom = 6.dp))
        LazyColumn(
            state = listState,
            verticalArrangement = Arrangement.spacedBy(2.dp),
            contentPadding = PaddingValues(bottom = 24.dp),
            modifier = Modifier.weight(1f).entersAt(entry),
        ) {
            items(entries.size) { index ->
                val name = entries[index]
                val current = name == selected
                if (current) {
                    EntryPoint(currentFocus, entry)
                    // The guide opens here: moving in from the menu, or arriving from a button, lands on the chosen category.
                    EntryPoint(currentFocus)
                }
                FocusSurface(
                    onClick = {
                        onSelect(name)
                        onOpen()
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(38.dp)
                        .focusProperties { canFocus = interactive }
                        // Right goes into the category's listings, just as OK does: onto the channel and what's on now.
                        .onPreviewKeyEvent { event ->
                            if (interactive && event.type == KeyEventType.KeyDown && event.key == Key.DirectionRight) {
                                onSelect(name)
                                onOpen()
                                true
                            } else {
                                false
                            }
                        }
                        .then(if (current) Modifier.focusRequester(currentFocus) else Modifier),
                    shape = RoundedCornerShape(3.dp),
                    container = if (current) colors.glass else Color.Transparent,
                    focusedContainer = colors.glassStrong,
                    outlined = false,
                    focusScale = 1f,
                ) { focused ->
                    LaunchedEffect(focused) { if (focused) onSelect(name) }
                    Label(
                        text = when (name) {
                            null -> "All channels"
                            FAVOURITES -> "Favourites"
                            else -> name
                        },
                        style = if (focused || current) GuideChannelText.copy(fontSize = 16.sp) else AppType.body.copy(fontSize = 16.sp),
                        color = if (focused || current) colors.text else colors.textDim,
                        modifier = Modifier.align(Alignment.CenterStart).padding(horizontal = 10.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun Header(
    focusedState: androidx.compose.runtime.State<Focused?>,
    /** The guide's time, moved on every minute or so: the details are worked out again with it. */
    minute: Long,
    reminders: Set<String>,
    favourites: Set<String>,
    metadata: app.tvplayer.data.MetadataRepository? = null,
    modifier: Modifier = Modifier,
) {
    val colors = AppTheme.colors
    val focused = focusedState.value
    // A picture of the highlighted programme (from TMDB, when a key is set), found once the highlight
    // has rested on it for a moment, so moving quickly through the guide doesn't look up every one.
    val pictureFor = focused?.programme?.takeIf { metadata != null }
    val picture by produceState<String?>(initialValue = null, pictureFor?.title) {
        value = null
        val p = pictureFor ?: return@produceState
        delay(PICTURE_SETTLE_MILLIS)
        val kind = if (p.season != null || p.episode != null || p.category?.contains("film", ignoreCase = true) != true) {
            app.tvplayer.data.db.ChannelEntity.KIND_SERIES
        } else {
            app.tvplayer.data.db.ChannelEntity.KIND_MOVIE
        }
        value = attempt { metadata?.lookup(p.title, kind)?.backdrop?.replace("/w1280/", "/w300/") }.getOrNull()
    }
    Row(modifier = modifier.fillMaxWidth().height(124.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
    Column(
        modifier = Modifier
            .weight(1f)
            .fillMaxHeight()
            .padding(top = 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (focused == null) return@Column
        val channel = focused.channel
        val programme = focused.programme
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Logo(url = channel.logo, modifier = Modifier.size(width = 38.dp, height = 26.dp))
            Label(text = "${channel.number} · ${channel.name}", style = AppType.title, color = colors.textDim)
            Label(
                text = (when {
                    // (Holding OK offers its choices there, the favourite among them.)
                    canRestart(focused) -> if (channel.key in favourites) "★ Favourite · hold OK for more" else "Hold OK for more"
                    channel.key in favourites -> "★ Favourite · hold OK to remove"
                    else -> "Hold OK to make it a favourite"
                }) +
                    "  ·  Hold ◀ ▶ to change day",
                style = AppType.label,
                color = if (channel.key in favourites) colors.accent else colors.textFaint,
                maxLines = 1,
            )
        }
        if (focused.waiting) return@Column
        if (programme == null) {
            Label(text = "No programme information", style = GuideTitleText)
            Label(text = "Press OK to watch this channel.", style = GuideBodyText, color = colors.textDim)
            return@Column
        }
        Label(text = programme.title, style = GuideTitleText, maxLines = 1)
        val episode = if (programme.season != null && programme.episode != null) {
            "S${programme.season} E${programme.episode}"
        } else {
            null
        }
        val meta = listOfNotNull(
            // A programme not on today says which day it is: Yesterday, Tomorrow, or the date.
            relativeDay(programme.start)?.let { "$it " }.orEmpty() + "${clockTime(programme.start)}–${clockTime(programme.stop)}",
            "${(programme.stop - programme.start) / MINUTE} min",
            episode,
            programme.subTitle,
            programme.category,
        ).joinToString(" · ")
        // (To the second: the guide's own time waits for a quiet moment to move on.)
        val now = maxOf(minute, System.currentTimeMillis())
        val hint = when {
            now in programme.start until programme.stop -> if ((channel.catchupDays ?: 0) > 0) "On now · OK to watch · hold OK to watch from the start" else "On now · OK to watch"
            programme.stop <= now && Catchup.available(channel.catchupDays, programme.start, programme.stop, now) ->
                "Catch-up · OK to watch from the start"
            programme.stop <= now -> "Catch-up isn't available on this channel"
            "${channel.key}|${programme.start}" in reminders -> "Reminder set · OK to cancel"
            else -> "OK to set a reminder"
        }
        Label(text = listOfNotNull(meta, hint).joinToString("  ·  "), style = GuideMetaText, color = colors.accent, maxLines = 1)
        // How far into it, for what's on now.
        if (now in programme.start until programme.stop) {
            val done = (now - programme.start).toFloat() / (programme.stop - programme.start).coerceAtLeast(1)
            Box(Modifier.width(260.dp).height(3.dp).clip(RoundedCornerShape(2.dp)).background(colors.glassStrong)) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(done.coerceIn(0f, 1f)).background(colors.accent))
            }
        }
        val description = programme.description
        if (description != null) {
            Label(text = description, style = GuideBodyText, color = colors.textDim, maxLines = 2)
        }
    }
    val shown = picture
    if (shown != null) {
        coil.compose.AsyncImage(
            model = shown,
            contentDescription = null,
            contentScale = androidx.compose.ui.layout.ContentScale.Crop,
            modifier = Modifier
                .padding(vertical = 6.dp)
                .fillMaxHeight()
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(10.dp)),
        )
    }
    }
}

@Composable
private fun TimeRuler(windowStart: Long, origin: Long, now: Long, window: () -> Long, slide: () -> Float, clock: () -> Long) {
    val colors = AppTheme.colors
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    val pillStyle = AppType.label.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, color = colors.onAccent)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(22.dp)
            // The same margins as the listings, so the times and the line for now sit over the programmes.
            .padding(start = SideMargin, end = ListingsEndMargin),
    ) {
        Box(modifier = Modifier.width(ChannelColumn + 4.dp)) {
            Label(
                text = if (sameDay(windowStart, now)) "Today" else dayLabel(windowStart),
                style = AppType.label,
                color = colors.textDim,
                modifier = Modifier.align(Alignment.CenterStart),
            )
        }
        // The times for the hours either side too, laid out once and slid along with the grid.
        val times = remember(origin) { (0 until (SPAN / HALF_HOUR).toInt()).map { origin + it * HALF_HOUR } }
        val spans = remember(origin) { times.map { it to it + HALF_HOUR } }
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .clipToBounds()
                // "NOW 20:31" over the time now, at the top of the line down through the listings.
                .drawWithContent {
                    drawContent()
                    val at = clock()
                    val x = (at - (window() + slide())) * size.width / WINDOW
                    if (x < 0f || x > size.width) return@drawWithContent
                    val text = measurer.measure("NOW " + clockTime(at), pillStyle)
                    val padX = 8.dp.toPx()
                    val w = text.size.width + padX * 2
                    val h = size.height
                    val pillLeft = (x - w / 2).coerceIn(0f, (size.width - w).coerceAtLeast(0f))
                    drawRoundRect(colors.accent, Offset(pillLeft, 0f), androidx.compose.ui.geometry.Size(w, h), androidx.compose.ui.geometry.CornerRadius(h / 2))
                    drawText(text, topLeft = Offset(pillLeft + padX, (h - text.size.height) / 2))
                },
        ) {
            ProgrammeStrip(spans = spans, origin = origin, window = window, slide = slide) {
                for (at in times) {
                    Box(Modifier.fillMaxSize()) {
                        // Where a new day starts, its date instead of 00:00.
                        val midnight = isMidnight(at)
                        Label(
                            text = if (midnight) dayLabel(at) else clockTime(at),
                            style = if (midnight) AppType.label.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Bold) else AppType.label,
                            color = if (midnight) colors.text else colors.textDim,
                            modifier = Modifier.align(Alignment.CenterStart),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun GuideRow(
    look: GuideLook = GuideLook.of(1, logos = true, details = true),
    channel: LineupChannel,
    channels: ChannelsRepository,
    /** Where the grid is (read only when needed, so moving it doesn't rebuild the row). */
    window: () -> Long,
    /** The slide in progress, in milliseconds still to go. */
    slide: () -> Float,
    /** The time the row's programmes are laid out from; changes only every few hours of moving. */
    origin: Long,
    now: Long,
    earliest: Long,
    entry: FocusRequester?,
    /** The programme highlighted (null for none), and whether that's only because they're still being read. */
    onFocus: (ProgrammeEntity?, Boolean) -> Unit,
    onShift: (Long) -> Unit,
    onDayJump: ((Int) -> Unit)? = null,
    onPlay: () -> Unit,
    onCatchup: (ProgrammeEntity) -> Unit,
    reminders: Set<String>,
    onRemind: (ProgrammeEntity) -> Unit,
    notWorking: Boolean = false,
    jumpState: androidx.compose.runtime.MutableState<Jump?>? = null,
    landers: MutableMap<String, (Long) -> Boolean>? = null,
    index: Int = -1,
    cache: ProgrammeCache? = null,
    /** Changes when a newer TV guide has been found: the programmes are read again. */
    newerGuide: Int = 0,
    favourite: Boolean = false,
    onFavourite: (() -> Unit)? = null,
    holdOpens: () -> Boolean = { false },
) {
    val colors = AppTheme.colors
    // Only the row being moved to notices the move.
    val jumpTime by remember(jumpState, index) { derivedStateOf { jumpState?.value?.takeIf { it.row == index }?.time } }
    val jumpWanted: (Long) -> Boolean = { time -> jumpState?.value == Jump(index, time) }
    val onJumped: () -> Unit = { if (jumpState?.value?.row == index) jumpState.value = null }
    // Several hours either side of what's in view, loaded once and laid out once: moving along the
    // grid just slides them, with nothing rebuilt or loaded until a few hours further on.
    // Already read (the category's first screenful is read before it's shown): there from the first frame.
    // Looked for again as the guide moves on, so hours or a day read ahead show in the same frame.
    val known = remember(channel.key, origin, newerGuide) { cache?.get(channel, origin) }
    var loaded by remember { mutableStateOf(known) }
    var loadedOrigin by remember { mutableLongStateOf(if (known != null) origin else Long.MIN_VALUE) }
    LaunchedEffect(channel.key, origin, newerGuide) {
        loaded = cache?.load(channels, channel, origin) ?: channels.programmes(channel, origin, origin + SPAN)
        loadedOrigin = origin
    }
    // (Until the new hours are read, the last ones stay: neighbouring hours overlap.)
    val programmes = if (loadedOrigin == origin) loaded else known ?: loaded

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(look.rowHeight)
            // Lets the walkthrough check no row is ever shown waiting for its programmes after a change.
            .then(if (programmes == null) Modifier.testTag("guide-row-waiting") else Modifier),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            modifier = Modifier
                .width(ChannelColumn)
                .fillMaxHeight()
                // Drawn as a rounded shape rather than clipped: no extra drawing layer per row.
                .background(colors.glass, RoundedCornerShape(8.dp))
                .padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Label(
                text = channel.number.toString(),
                style = AppType.label,
                color = colors.textDim,
                modifier = Modifier.width(32.dp),
            )
            if (look.logos) Logo(url = channel.logo, modifier = Modifier.size(width = 38.dp, height = 28.dp))
            if (favourite) Label(text = "★", style = look.channelText, color = colors.accent)
            Label(text = channel.name, style = look.channelText)
            // Didn't respond in the last channel check.
            if (notWorking) Box(Modifier.size(7.dp).clip(androidx.compose.foundation.shape.CircleShape).background(colors.live))
        }

        ProgrammeRow(
            look = look,
            channel = channel,
            list = remember(programmes, origin) { programmes?.filter { it.stop > origin && it.start < origin + SPAN } },
            origin = origin,
            window = window,
            slide = slide,
            now = now,
            earliest = earliest,
            reminders = reminders,
            entry = entry,
            jumpTime = jumpTime,
            ready = loadedOrigin == origin || known != null,
            jumpWanted = jumpWanted,
            onJumped = onJumped,
            landers = landers,
            onFocus = onFocus,
            onShift = onShift,
            onDayJump = onDayJump,
            onPlay = onPlay,
            onCatchup = onCatchup,
            onRemind = onRemind,
            onFavourite = onFavourite,
            holdOpens = holdOpens,
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight(),
        )
    }
}

/**
 * A channel's programmes, drawn as one picture rather than built from a box per programme (the way
 * TiviMate does it): moving along the guide or down the channels only redraws, with nothing to build.
 * The row is one thing for the remote to land on; Left and Right move the highlight between its
 * programmes (and slide the guide at the edges), OK acts on the highlighted one, and holding OK
 * makes the channel a favourite. It looks exactly like the boxes it replaces: the same fills, the
 * theme-colour highlight with a white ring, replay and reminder marks, and names kept in view at the
 * left edge.
 */
@Composable
private fun ProgrammeRow(
    look: GuideLook,
    channel: LineupChannel,
    /** The programmes laid out from [origin]; null while they load. */
    list: List<ProgrammeEntity>?,
    origin: Long,
    window: () -> Long,
    slide: () -> Float,
    now: Long,
    earliest: Long,
    reminders: Set<String>,
    entry: FocusRequester?,
    /** Moved to from the row above or below: highlight what's on at this time. */
    jumpTime: Long?,
    /** The programmes shown are the ones for [origin] (not the last place's, still loading). */
    ready: Boolean,
    /** Whether that move is still waiting to land (it may have landed already, or gone on elsewhere). */
    jumpWanted: (Long) -> Boolean,
    onJumped: () -> Unit,
    /** Where the row offers a way to put the highlight straight onto it, by its channel's key. */
    landers: MutableMap<String, (Long) -> Boolean>?,
    onFocus: (ProgrammeEntity?, Boolean) -> Unit,
    onShift: (Long) -> Unit,
    onDayJump: ((Int) -> Unit)? = null,
    onPlay: () -> Unit,
    onCatchup: (ProgrammeEntity) -> Unit,
    onRemind: (ProgrammeEntity) -> Unit,
    onFavourite: (() -> Unit)?,
    /** Whether holding OK here opens a choice (acted on when it's let go) rather than doing something at once. */
    holdOpens: () -> Boolean = { false },
    modifier: Modifier = Modifier,
) {
    val colors = AppTheme.colors
    val requester = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }
    var selectedId by remember(channel.key) { mutableStateOf<Long?>(null) }
    // A hold that's been acted on: letting go mustn't also count as a press.
    val held = remember { booleanArrayOf(false) }
    // When a held Left or Right last jumped a day.
    val lastDayJump = remember { longArrayOf(0L) }
    val measurer = androidx.compose.ui.text.rememberTextMeasurer(cacheSize = 48)
    val latestList by androidx.compose.runtime.rememberUpdatedState(list)
    val latestOnFocus by androidx.compose.runtime.rememberUpdatedState(onFocus)
    // Another day, whose programmes aren't read yet: that's not the same as having none.
    val waiting = !ready && list != null && list.isEmpty()
    val latestWaiting by androidx.compose.runtime.rememberUpdatedState(waiting)
    val empty = list != null && list.isEmpty() && !waiting

    fun inView(p: ProgrammeEntity): Boolean {
        val w = window()
        return p.stop > w && p.start < w + WINDOW
    }
    fun selected(): ProgrammeEntity? = latestList?.firstOrNull { it.id == selectedId }
    fun select(p: ProgrammeEntity?) {
        selectedId = p?.id
        if (focused) latestOnFocus(p, false)
    }
    // Highlighted without a time to keep to: what's on now, or the first programme in view.
    fun arrive() {
        val current = selected()
        if (current == null || !inView(current)) {
            val all = latestList.orEmpty()
            selectedId = (all.firstOrNull { now in it.start until it.stop && inView(it) } ?: all.firstOrNull(::inView) ?: all.firstOrNull())?.id
        }
        latestOnFocus(selected(), latestWaiting)
    }
    // What's on at [time] among the programmes in view (or the nearest after it).
    fun at(time: Long): ProgrammeEntity? {
        val all = latestList.orEmpty()
        val shown = all.filter(::inView)
        return shown.firstOrNull { time >= it.start && time < it.stop } ?: shown.firstOrNull { it.stop > time } ?: shown.lastOrNull() ?: all.lastOrNull()
    }
    fun act() {
        if (empty) return onPlay()
        val p = selected() ?: return
        // The time this moment: the guide's own waits for a quiet moment to move on, and could still
        // have something that's just started down as to come. (What it still shows as on now plays too.)
        val shownAt = now
        val now = System.currentTimeMillis()
        when {
            now in p.start until p.stop || shownAt in p.start until p.stop -> onPlay()
            Catchup.available(channel.catchupDays, p.start, p.stop, now) -> onCatchup(p)
            p.start > now -> onRemind(p)
        }
    }

    // Up or Down landing here: the programme at the moment being kept to. Whether the highlight is now
    // here; not until the programmes are the ones for where the guide is (it may have just moved on).
    // Everything is read as it is at the time, as this is called long after the row was built.
    val readyFor by androidx.compose.runtime.rememberUpdatedState(if (ready) origin else Long.MIN_VALUE)
    fun land(time: Long): Boolean {
        if (latestList == null || readyFor != originFor(window())) return false
        selectedId = at(time)?.id
        // Already here (moved in time on the same channel): the details at the top follow.
        if (focused) latestOnFocus(selected(), false)
        runCatching { requester.requestFocus() }
        return focused
    }
    if (landers != null) {
        DisposableEffect(landers, channel.key) {
            val mine: (Long) -> Boolean = { time -> land(time) }
            landers[channel.key] = mine
            onDispose { if (landers[channel.key] === mine) landers.remove(channel.key) }
        }
    }
    // A move that couldn't land as the button was pressed (the row was off screen or still being read,
    // or Back or a day's jump, with focus parked meanwhile) lands from here.
    if (jumpTime != null && list != null && ready) {
        LaunchedEffect(jumpTime) {
            repeat(LANDING_TRIES) {
                if (!jumpWanted(jumpTime)) return@LaunchedEffect
                if (land(jumpTime)) {
                    onJumped()
                    return@LaunchedEffect
                }
                withFrameNanos { }
            }
            // (Never landed: it's let go of after a moment, and focus goes to the first channel if it was parked.)
        }
    }

    // Highlighted while its programmes were being read: now they're here, one of them is.
    val waited = remember(channel.key) { booleanArrayOf(false) }
    if (waiting) {
        SideEffect { waited[0] = true }
    } else if (waited[0]) {
        LaunchedEffect(Unit) {
            waited[0] = false
            if (focused && selected() == null) arrive()
        }
    }

    val pad = 8.dp
    val markSize = 13.dp
    val title = when {
        empty -> "No programme information"
        else -> list?.firstOrNull { it.id == selectedId }?.title.orEmpty()
    }
    Box(modifier = modifier.clipToBounds()) {
        // Every programme name in the row, for the walkthrough's checks (not part of the highlight).
        if (list != null) {
            Box(
                Modifier
                    .matchParentSize()
                    .semantics {
                        text = androidx.compose.ui.text.AnnotatedString(
                            if (empty) "No programme information" else list.joinToString("  ·  ") { it.title },
                        )
                    },
            )
        }
        Box(
            modifier = Modifier
                .matchParentSize()
                .focusRequester(requester)
                .then(if (entry != null) Modifier.focusRequester(entry) else Modifier)
                // Nothing to land on until the programmes are there.
                .focusProperties { canFocus = list != null }
                .onFocusChanged { state ->
                    if (state.isFocused == focused) return@onFocusChanged
                    focused = state.isFocused
                    if (state.isFocused) {
                        app.tvplayer.ui.components.KeyTrace.focusMoved()
                        arrive()
                    }
                }
                .onPreviewKeyEvent { event ->
                    val ok = event.key == Key.DirectionCenter || event.key == Key.Enter || event.key == Key.NumPadEnter
                    if (ok) {
                        when (event.type) {
                            KeyEventType.KeyDown -> {
                                if (event.nativeKeyEvent.repeatCount == 0) {
                                    held[0] = false
                                } else if (!held[0] && onFavourite != null) {
                                    held[0] = true
                                    // (A pop-up waits until OK is let go, or letting go would choose from it.)
                                    if (!holdOpens()) onFavourite()
                                }
                            }
                            KeyEventType.KeyUp -> if (held[0]) {
                                held[0] = false
                                if (holdOpens()) onFavourite?.invoke()
                            } else act()
                        }
                        return@onPreviewKeyEvent true
                    }
                    if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    // Held Left or Right: a day at a time (the first repeat, then every so often while held).
                    val sideways = event.key == Key.DirectionLeft || event.key == Key.DirectionRight
                    val native = event.nativeKeyEvent
                    if (sideways && onDayJump != null && native.repeatCount > 0) {
                        if (native.repeatCount == 1 || native.eventTime - lastDayJump[0] >= DAY_REPEAT_MILLIS) {
                            lastDayJump[0] = native.eventTime
                            onDayJump(if (event.key == Key.DirectionRight) 1 else -1)
                        }
                        return@onPreviewKeyEvent true
                    }
                    val w = window()
                    val all = latestList.orEmpty()
                    val current = selected()
                    when (event.key) {
                        Key.DirectionRight -> {
                            when {
                                current == null || current.stop >= w + WINDOW -> onShift(HOUR)
                                else -> {
                                    val next = all.firstOrNull { it.start >= current.stop }
                                    if (next != null && next.start < w + WINDOW) select(next) else onShift(HOUR)
                                }
                            }
                            true
                        }
                        Key.DirectionLeft -> {
                            when {
                                (current == null || current.start <= w) && w > earliest -> {
                                    onShift(-HOUR)
                                    true
                                }
                                current == null -> false
                                else -> {
                                    val previous = all.lastOrNull { it.stop <= current.start }
                                    if (previous != null && previous.stop > w) {
                                        select(previous)
                                        true
                                    } else {
                                        // The first programme with nowhere earlier to go: on to the side menu.
                                        false
                                    }
                                }
                            }
                        }
                        else -> false
                    }
                }
                .focusable()
                .semantics { text = androidx.compose.ui.text.AnnotatedString(title) }
                .drawBehind {
                    val shown = list ?: return@drawBehind
                    val visibleFrom = window() + slide()
                    val perMilli = size.width / WINDOW
                    val gap = 3.dp.toPx()
                    val corner = androidx.compose.ui.geometry.CornerRadius(6.dp.toPx())
                    val padPx = pad.toPx()
                    val markPx = markSize.toPx()
                    val ring = 2.dp.toPx()
                    fun cell(left: Float, right: Float, name: String, past: Boolean, live: Boolean, catchup: Boolean, reminder: Boolean, highlighted: Boolean, textFrom: Float) {
                        val fill = when {
                            highlighted -> colors.accent
                            live -> colors.glassStrong
                            else -> colors.glass
                        }
                        val width = right - left
                        if (width <= 0f) return
                        drawRoundRect(fill, topLeft = Offset(left, 0f), size = androidx.compose.ui.geometry.Size(width, size.height), cornerRadius = corner)
                        if (highlighted) {
                            drawRoundRect(
                                colors.focusRing,
                                topLeft = Offset(left + ring / 2, ring / 2),
                                size = androidx.compose.ui.geometry.Size(width - ring, size.height - ring),
                                cornerRadius = corner,
                                style = androidx.compose.ui.graphics.drawscope.Stroke(ring),
                            )
                        }
                        val tint = when {
                            highlighted -> colors.onAccent
                            past && !catchup -> colors.textFaint
                            else -> colors.text
                        }
                        val markTint = if (highlighted) colors.onAccent else colors.accent
                        var x = textFrom + padPx
                        val end = right - padPx
                        if (end - x < 30.dp.toPx() - 2 * padPx) return
                        val markTop = (size.height - markPx) / 2
                        if (catchup && end - x > markPx) {
                            drawReplayMark(markTint, Offset(x, markTop), markPx)
                            x += markPx + 6.dp.toPx()
                        }
                        if (reminder && end - x > markPx) {
                            drawBellMark(markTint, Offset(x, markTop), markPx)
                            x += markPx + 6.dp.toPx()
                        }
                        val room = (end - x).toInt()
                        if (room <= 4 || name.isEmpty()) return
                        val style = look.cellText.copy(color = tint)
                        // The whole name first: that's the same whatever room there is, so it's laid out once
                        // and kept. Only a name that doesn't fit is laid out for the room; while the guide
                        // slides that changes every frame, so then it goes in steps.
                        val whole = measurer.measure(
                            text = name,
                            style = style,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            maxLines = 1,
                            softWrap = false,
                        )
                        val text = if (whole.size.width <= room) whole else measurer.measure(
                            text = name,
                            style = style,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            maxLines = 1,
                            softWrap = false,
                            constraints = androidx.compose.ui.unit.Constraints(maxWidth = if (slide() != 0f && room > 16) room - room % 16 else room),
                        )
                        drawText(text, topLeft = Offset(x, (size.height - text.size.height) / 2))
                    }
                    if (shown.isEmpty()) {
                        cell(0f, size.width, if (waiting) "" else "No programme information", past = false, live = false, catchup = false, reminder = false, highlighted = focused, textFrom = 0f)
                        return@drawBehind
                    }
                    for (p in shown) {
                        val from = maxOf(p.start, origin)
                        val to = minOf(p.stop, origin + SPAN)
                        val left = (from - visibleFrom) * perMilli
                        val right = (to - visibleFrom) * perMilli - gap
                        if (right <= 0f || left >= size.width) continue
                        val live = now in p.start until p.stop
                        val catchup = !live && Catchup.available(channel.catchupDays, p.start, p.stop, now)
                        // The name stays in view at the left edge for a programme that started earlier.
                        val hidden = (visibleFrom - from).coerceIn(0f, (to - from - 20 * MINUTE).coerceAtLeast(0L).toFloat())
                        cell(
                            left = left,
                            right = right,
                            name = p.title,
                            past = p.stop <= now,
                            live = live,
                            catchup = catchup,
                            reminder = "${channel.key}|${p.start}" in reminders,
                            highlighted = focused && p.id == selectedId,
                            textFrom = left + hidden * perMilli,
                        )
                    }
                },
        )
    }
}

/** The replay mark (a circling arrow), drawn into a guide row. */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawReplayMark(tint: Color, at: Offset, side: Float) {
    val stroke = side * 0.16f
    drawArc(
        color = tint,
        startAngle = -60f,
        sweepAngle = 290f,
        useCenter = false,
        topLeft = Offset(at.x + stroke, at.y + stroke),
        size = androidx.compose.ui.geometry.Size(side - 2 * stroke, side - 2 * stroke),
        style = androidx.compose.ui.graphics.drawscope.Stroke(width = stroke),
    )
    val head = androidx.compose.ui.graphics.Path().apply {
        moveTo(at.x + side * 0.62f, at.y)
        lineTo(at.x + side * 0.98f, at.y + side * 0.12f)
        lineTo(at.x + side * 0.72f, at.y + side * 0.4f)
        close()
    }
    drawPath(head, tint)
}

/** The reminder bell, drawn into a guide row. */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawBellMark(tint: Color, at: Offset, side: Float) {
    val w = side
    val h = side
    val bell = androidx.compose.ui.graphics.Path().apply {
        moveTo(at.x + w * 0.5f, at.y + h * 0.08f)
        cubicTo(at.x + w * 0.82f, at.y + h * 0.08f, at.x + w * 0.82f, at.y + h * 0.45f, at.x + w * 0.84f, at.y + h * 0.62f)
        lineTo(at.x + w * 0.96f, at.y + h * 0.78f)
        lineTo(at.x + w * 0.04f, at.y + h * 0.78f)
        lineTo(at.x + w * 0.16f, at.y + h * 0.62f)
        cubicTo(at.x + w * 0.18f, at.y + h * 0.45f, at.x + w * 0.18f, at.y + h * 0.08f, at.x + w * 0.5f, at.y + h * 0.08f)
        close()
    }
    drawPath(bell, tint)
    drawCircle(tint, radius = w * 0.11f, center = Offset(at.x + w * 0.5f, at.y + h * 0.88f))
}

/** How wide a millisecond is, shared with the cells so their names can stay in view. */
private val LocalPxPerMilli = androidx.compose.runtime.compositionLocalOf { floatArrayOf(0f) }

/**
 * Lays programmes out by time from [origin] (positions depend only on the time and the width, so
 * they're worked out once), then draws the strip slid along to the current window: moving the guide
 * only moves the drawing.
 */
@Composable
private fun ProgrammeStrip(
    spans: List<Pair<Long, Long>>,
    origin: Long,
    window: () -> Long,
    slide: () -> Float,
    content: @Composable () -> Unit,
) {
    val pxPerMilli = remember { floatArrayOf(0f) }
    androidx.compose.runtime.CompositionLocalProvider(LocalPxPerMilli provides pxPerMilli) {
        // The strip is slid along by a drawing layer set up as it's placed, with the scale it has just
        // been measured at. (Read from a value kept between passes, it could be read before the strip
        // was measured, when a row was reused for another category: the programmes then showed hours
        // early, all marked as catch-up, with their names pushed along.)
        Layout(
            content = { StripCells(spans = spans, origin = origin, pxPerMilli = pxPerMilli, content = content) },
            modifier = Modifier.fillMaxSize(),
        ) { measurables, constraints ->
            val strip = measurables.first().measure(constraints)
            val perMilli = constraints.maxWidth.toFloat() / WINDOW
            layout(strip.width, strip.height) {
                strip.placeWithLayer(0, 0) { translationX = -((window() - origin) + slide()) * perMilli }
            }
        }
    }
}

/** The programmes (or times) laid out by time from [origin], unslid. */
@Composable
private fun StripCells(
    spans: List<Pair<Long, Long>>,
    origin: Long,
    pxPerMilli: FloatArray,
    content: @Composable () -> Unit,
) {
    run {
        Layout(
            content = content,
            modifier = Modifier.fillMaxSize(),
        ) { measurables, constraints ->
            val width = constraints.maxWidth
            val height = constraints.maxHeight
            val perMilli = width.toFloat() / WINDOW
            pxPerMilli[0] = perMilli
            val gap = 3.dp.roundToPx()
            val placeables = measurables.mapIndexed { i, measurable ->
                val (from, to) = spans.getOrElse(i) { origin to origin }
                val cellWidth = ((to - from) * perMilli).toInt() - gap
                measurable.measure(androidx.compose.ui.unit.Constraints.fixed(cellWidth.coerceAtLeast(4), height))
            }
            layout(width, height) {
                placeables.forEachIndexed { i, placeable ->
                    val (from, _) = spans.getOrElse(i) { origin to origin }
                    placeable.place(((from - origin) * perMilli).toInt(), 0)
                }
            }
        }
    }
}

/** Puts focus on the first row's current programme once, when the guide opens. */
@Composable
private fun FocusOnce(requester: FocusRequester, onPlaced: () -> Unit) {
    val autoFocus = LocalAutoFocus.current
    LaunchedEffect(requester) {
        withFrameNanos { }
        if (autoFocus() && runCatching { requester.requestFocus() }.isSuccess) onPlaced()
    }
}

private fun position(offsetMillis: Long, width: Dp): Dp = width * (offsetMillis.toFloat() / WINDOW)

private fun sameDay(a: Long, b: Long): Boolean {
    val zone = java.time.ZoneId.systemDefault()
    return java.time.Instant.ofEpochMilli(a).atZone(zone).toLocalDate() == java.time.Instant.ofEpochMilli(b).atZone(zone).toLocalDate()
}

/** A small circular arrow: "watch again". */
@Composable
private fun ReplayMark(tint: Color, modifier: Modifier = Modifier) {
    androidx.compose.foundation.Canvas(modifier) {
        val stroke = size.width * 0.16f
        drawArc(
            color = tint,
            startAngle = -60f,
            sweepAngle = 290f,
            useCenter = false,
            topLeft = androidx.compose.ui.geometry.Offset(stroke, stroke),
            size = androidx.compose.ui.geometry.Size(size.width - 2 * stroke, size.height - 2 * stroke),
            style = androidx.compose.ui.graphics.drawscope.Stroke(width = stroke),
        )
        val head = androidx.compose.ui.graphics.Path().apply {
            moveTo(size.width * 0.62f, 0f)
            lineTo(size.width * 0.98f, size.height * 0.12f)
            lineTo(size.width * 0.72f, size.height * 0.4f)
            close()
        }
        drawPath(head, tint)
    }
}

/** Whether [millis] is midnight where the box is. */
internal fun isMidnight(millis: Long): Boolean {
    val time = java.time.Instant.ofEpochMilli(millis).atZone(java.time.ZoneId.systemDefault())
    return time.hour == 0 && time.minute == 0
}

/** "Yesterday", "Tomorrow" or the date for a programme not on today; null for today. */
internal fun relativeDay(millis: Long, now: Long = System.currentTimeMillis()): String? {
    val zone = java.time.ZoneId.systemDefault()
    val day = java.time.Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()
    val today = java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    return when (java.time.temporal.ChronoUnit.DAYS.between(today, day)) {
        0L -> null
        1L -> "Tomorrow"
        -1L -> "Yesterday"
        else -> dayLabel(millis)
    }
}

private fun dayLabel(millis: Long): String =
    java.time.Instant.ofEpochMilli(millis)
        .atZone(java.time.ZoneId.systemDefault())
        .format(java.time.format.DateTimeFormatter.ofPattern("EEE d MMM"))

/** A small bell: a reminder is set. */
@Composable
private fun BellMark(tint: Color, modifier: Modifier = Modifier) {
    androidx.compose.foundation.Canvas(modifier) {
        val w = size.width
        val h = size.height
        val bell = androidx.compose.ui.graphics.Path().apply {
            moveTo(w * 0.5f, h * 0.08f)
            cubicTo(w * 0.82f, h * 0.08f, w * 0.82f, h * 0.45f, w * 0.84f, h * 0.62f)
            lineTo(w * 0.96f, h * 0.78f)
            lineTo(w * 0.04f, h * 0.78f)
            lineTo(w * 0.16f, h * 0.62f)
            cubicTo(w * 0.18f, h * 0.45f, w * 0.18f, h * 0.08f, w * 0.5f, h * 0.08f)
            close()
        }
        drawPath(bell, tint)
        drawCircle(tint, radius = w * 0.11f, center = androidx.compose.ui.geometry.Offset(w * 0.5f, h * 0.88f))
    }
}

/**
 * The days the guide covers, from the earliest catch-up day to a week ahead: OK on one jumps there.
 * Up from the top channel reaches it.
 */
@Composable
private fun DayBar(earliest: Long, now: Long, windowStart: Long, onDay: (Long) -> Unit) {
    val colors = AppTheme.colors
    val zone = java.time.ZoneId.systemDefault()
    val today = java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val first = java.time.Instant.ofEpochMilli(earliest).atZone(zone).toLocalDate()
    val days = remember(first, today) { generateSequence(first) { it.plusDays(1) }.takeWhile { !it.isAfter(today.plusDays(6)) }.toList() }
    val shown = java.time.Instant.ofEpochMilli(windowStart).atZone(zone).toLocalDate()
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    LaunchedEffect(days.size) {
        val index = days.indexOf(today)
        if (index > 2) listState.scrollToItem(index - 2)
    }
    // Coming up from the listings lands on the day being shown, not the nearest chip.
    val entry = remember { EntryFocus() }
    val shownFocus = remember { FocusRequester() }
    androidx.compose.foundation.lazy.LazyRow(
        state = listState,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        contentPadding = PaddingValues(horizontal = SideMargin),
        modifier = Modifier
            .entersAt(entry)
            .fillMaxWidth()
            .height(34.dp)
            .padding(vertical = 3.dp),
    ) {
        items(days.size) { i ->
            val day = days[i]
            val label = when (day) {
                today -> "Today"
                today.minusDays(1) -> "Yesterday"
                today.plusDays(1) -> "Tomorrow"
                else -> day.format(java.time.format.DateTimeFormatter.ofPattern("EEE d", java.util.Locale.UK))
            }
            val selected = day == shown
            if (selected) EntryPoint(shownFocus, entry)
            FocusSurface(
                onClick = { onDay(day.atStartOfDay(zone).toInstant().toEpochMilli()) },
                modifier = Modifier.fillMaxHeight().then(if (selected) Modifier.focusRequester(shownFocus) else Modifier),
                shape = app.tvplayer.ui.components.Pill,
                container = if (selected) colors.glassStrong else Color.Transparent,
                focusedContainer = colors.accent,
                outlined = false,
            ) { focused ->
                Label(
                    text = label,
                    style = AppType.chip,
                    color = when {
                        focused -> colors.onAccent
                        selected -> colors.text
                        else -> colors.textDim
                    },
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(horizontal = 12.dp),
                )
            }
        }
    }
}

/** The hours a row lays out at once: from two hours before a four-hour block to four after it. */
private const val CHUNK = 4 * 3_600_000L
private const val SPAN = 10 * 3_600_000L

private fun originFor(windowStart: Long): Long = windowStart - Math.floorMod(windowStart, CHUNK) - 2 * 3_600_000L

/** How long the highlight rests on a category before its channels are shown. */
private const val CATEGORY_SETTLE_MILLIS = 130L

/** How many rows' programmes are read before a category is shown: a screenful and a little more. */
private const val PREFETCH_ROWS = 12

/** How many rows are read ahead with Up or Down held, when they go by up to three at a time. */
private const val HELD_AHEAD_ROWS = 24

/** How long the highlight rests before the hours and days either side are read. */
private const val REST_MILLIS = 300L

/** How long the categories take to slide away or back. */
private const val PANEL_MILLIS = 170

/** Where the guide opens: its category, whether on the channel playing, and the first rows that show. */
private class Opening(val lineup: Lineup, val group: String?, val onWatched: Boolean, val firstRows: List<LineupChannel>)

private fun openingOf(lineup: Lineup, memory: GuideMemory, watching: String?, favourites: Set<String>): Opening {
    val watched = watching?.let { lineup.findByKey(it) }
    // The category last used (if it's still there), unless what's playing isn't in it: then the
    // playing channel's own category.
    var start = memory.group?.takeIf { it == FAVOURITES || it in lineup.groups }
    if (watched != null && channelsIn(lineup, start, favourites).none { it.key == watched.key }) {
        start = watched.group?.takeIf { it in lineup.groups }
    }
    val rows = channelsIn(lineup, start, favourites)
    val at = watched?.let { w -> rows.indexOfFirst { it.key == w.key } }?.coerceAtLeast(0) ?: 0
    return Opening(lineup, start, watched != null, rows.drop((at - 2).coerceAtLeast(0)).take(PREFETCH_ROWS))
}

private fun channelsIn(lineup: Lineup, group: String?, favourites: Set<String>): List<LineupChannel> = when (group) {
    null -> lineup.channels
    FAVOURITES -> app.tvplayer.data.FavouriteOrder.sort(lineup.channels.filter { it.key in favourites })
    else -> lineup.inGroup(group)
}

/** Programmes read during one visit to the guide, by channel guide and laid-out hours (the most recent few hundred). */
internal class ProgrammeCache {
    private val map = object : LinkedHashMap<String, List<ProgrammeEntity>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<ProgrammeEntity>>?) = size > 600
    }
    private var stamp = Long.MIN_VALUE

    /** Forgets everything read once the TV guide has been downloaded again ([now] changes when it is). */
    fun checkStamp(now: Long): Boolean {
        synchronized(map) {
            if (now == stamp) return false
            map.clear()
            stamp = now
            return true
        }
    }

    private fun key(channel: LineupChannel, origin: Long) = "${channel.playlistId}|${channel.guideId}|$origin"

    fun get(channel: LineupChannel, origin: Long): List<ProgrammeEntity>? =
        if (channel.guideId == null) emptyList() else synchronized(map) { map[key(channel, origin)] }

    suspend fun load(channels: ChannelsRepository, channel: LineupChannel, origin: Long): List<ProgrammeEntity> =
        get(channel, origin) ?: run {
            val asOf = synchronized(map) { stamp }
            channels.programmes(channel, origin, origin + SPAN).also { found ->
                // (Not if a newer TV guide was noticed meanwhile: these are the old one's.)
                synchronized(map) { if (stamp == asOf) map[key(channel, origin)] = found }
            }
        }

    /** Reads the programmes for [rows] together; already-read ones cost nothing. */
    suspend fun prefetch(channels: ChannelsRepository, rows: List<LineupChannel>, origin: Long) {
        val unread = rows.filter { get(it, origin) == null }
        if (unread.isEmpty()) return
        attempt {
            // Off the screen's thread, which would otherwise be called on after every row.
            withContext(Dispatchers.IO) { unread.map { async { load(channels, it, origin) } }.awaitAll() }
        }
    }
}

/** How long the grid takes to slide along an hour. */
private const val SLIDE_MILLIS = 220

/** The quickest the guide moves between channels with the button held down (a remote repeats about every 50 ms). */
private const val HELD_MOVE_MILLIS = 40L

/** How many frames a row tries to take the highlight for, once it has its programmes. */
private const val LANDING_TRIES = 5

/** How long a move up or down (or Back to now) is given to land before it's abandoned. */
private const val JUMP_GIVE_UP_MILLIS = 1_500L

/** How long a move up or down may take to land before the next press starts afresh from the highlighted channel. */
private const val JUMP_TIMEOUT_MILLIS = 600L

/** How long the highlight rests on a programme before its picture is looked up. */
private const val PICTURE_SETTLE_MILLIS = 450L

/** While Left or Right is held in the guide, how often it jumps another day. */
private const val DAY_REPEAT_MILLIS = 650L
private const val DAY_DIP_MILLIS = 280
private const val DAY_TOAST_MILLIS = 1_400L

/**
 * Draws its content shifted along by the slide in progress. (A function of its own, not an inline
 * Box, so the early returns inside the row don't upset Compose's bookkeeping and rebuild every cell.)
 */
@Composable
private fun SlideLayer(slide: () -> Float, widthPx: Float, content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().graphicsLayer { translationX = -(slide() / WINDOW) * widthPx }) { content() }
}
