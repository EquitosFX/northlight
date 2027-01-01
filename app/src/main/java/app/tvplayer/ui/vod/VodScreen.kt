package app.tvplayer.ui.vod

import androidx.compose.runtime.key
import app.tvplayer.ui.components.tmdbRating
import app.tvplayer.ui.components.Names
import app.tvplayer.ui.components.fadeBottomEdge
import app.tvplayer.ui.components.gridStep
import app.tvplayer.ui.components.gridSteps
import app.tvplayer.ui.components.MeasureOpen
import app.tvplayer.ui.components.LocalPosterLookup
import app.tvplayer.ui.components.NewEpisodesBadge
import app.tvplayer.ui.components.WatchedTick
import app.tvplayer.ui.components.LocalWatched
import app.tvplayer.data.MyListRepository
import app.tvplayer.data.WatchedTitles
import app.tvplayer.ui.components.Dest
import app.tvplayer.ui.components.entersAt
import app.tvplayer.ui.components.EntryFocus
import app.tvplayer.ui.components.EntryPoint
import app.tvplayer.ui.components.LocalHoldFocus
import app.tvplayer.ui.components.fadeIntoBackground
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import kotlinx.coroutines.delay
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import app.tvplayer.data.ChannelsRepository
import app.tvplayer.core.tmdb.TmdbPerson
import app.tvplayer.data.MetadataRepository
import app.tvplayer.data.peopleList
import app.tvplayer.ui.person.PeopleRow
import app.tvplayer.data.db.MetadataEntity
import app.tvplayer.data.PlaylistRepository
import app.tvplayer.data.SeriesDetails
import app.tvplayer.data.db.ChannelEntity
import app.tvplayer.data.db.GroupCount
import app.tvplayer.data.db.VodRow
import app.tvplayer.player.VodItem
import app.tvplayer.ui.components.FocusSurface
import app.tvplayer.ui.components.Label
import app.tvplayer.ui.components.attempt
import app.tvplayer.ui.components.LocalAutoFocus
import app.tvplayer.ui.theme.AppTheme
import app.tvplayer.ui.theme.AppType
import coil.compose.AsyncImage

/** Where the viewer was in Films or Series, kept while they watch something so they come back to the same place. */
class VodBrowseState {
    var group by mutableStateOf<String?>(null)
    var groupChosen by mutableStateOf(false)
    var series by mutableStateOf<VodRow?>(null)
    var film by mutableStateOf<VodRow?>(null)
    internal var filmReading by mutableIntStateOf(0)
    var lastIndex by mutableIntStateOf(0)
    var returnToGrid by mutableStateOf(false)
    /** Set when a title was opened from another section (Movie night): Back goes back there. */
    var returnTo by mutableStateOf<Dest?>(null)
    /** Pages opened one from another ("Films like"): Back steps back through them. */
    val trail = androidx.compose.runtime.mutableStateListOf<VodRow>()

    // The library view (rows under a featured title).
    /** The categories view, opened from the library ("All categories", "See all"); Back returns to the library. */
    var showGrid by mutableStateOf(false)
    /** The categories as last shown ("Trending now" among them), so none slips in a moment after opening. */
    internal var groupsShown: List<GroupCount>? = null
    /** Set when leaving the library for a title or the categories view, so the picked tile takes focus again. */
    var returnToLibrary by mutableStateOf(false)
    /** The film or series highlighted in the library. */
    internal var resting by mutableStateOf<VodRow?>(null)
    /** Which tile was picked last ("row/title"). */
    var libraryFocus: String? = null
    internal var libraryHero: HeroPick? = null
    /** The curated rows as last shown, so coming back shows them at once. */
    internal var libraryShelves: Map<String, List<VodRow>>? = null
    internal var libraryMine: List<VodRow> = emptyList()
    internal val libraryCarousels = HashMap<String, app.tvplayer.ui.components.Carousel>()
    val libraryList = androidx.compose.foundation.lazy.LazyListState()
    internal val libraryRows = HashMap<String, androidx.compose.foundation.lazy.LazyListState>()

    /** How far down the posters each is, for the category showing: kept, so Back returns to exactly the same view. */
    private var grid: Pair<String?, LazyGridState>? = null

    /** The place in [group]'s posters: where it was left, or the top for a category that wasn't the last one showing. */
    internal fun gridOf(group: String?): LazyGridState =
        grid?.takeIf { it.first == group }?.second ?: LazyGridState(0, 0).also { grid = group to it }

    /** The posters start at the top next time, whichever category they're for. */
    internal fun forgetGrid() {
        grid = null
    }
}

/** A category's posters, and which category that is (they stay on screen until the next one's have been read). */
private class Listed(val group: String?, val rows: List<VodRow>)

private val SideMargin = 48.dp

/**
 * Films or Series: groups down the left, posters on the right. Moving through the groups changes
 * the posters. A film plays straight away; a series opens its episodes.
 */
@Composable
fun VodScreen(
    kind: String,
    state: VodBrowseState,
    channels: ChannelsRepository,
    playlists: PlaylistRepository,
    metadata: MetadataRepository,
    onPlay: (VodItem, List<VodItem>) -> Unit,
    onPerson: (TmdbPerson) -> Unit,
    onReturn: (Dest) -> Unit = {},
    watched: WatchedTitles? = null,
    myList: MyListRepository? = null,
    /** Show the library (featured title and rows) rather than the categories and posters. */
    libraryView: Boolean = false,
    /** Films (or episodes) to carry on with, for the library's first row. */
    resume: List<app.tvplayer.ui.home.Tile> = emptyList(),
    onResume: (app.tvplayer.ui.home.Tile) -> Unit = {},
    /** The library's featured picture drifts slowly (kept still on less powerful boxes). */
    moving: Boolean = false,
    onMyList: () -> Unit = {},
    onRemoveResume: (app.tvplayer.ui.home.Tile) -> Unit = {},
) {
    val colors = AppTheme.colors
    val holdFocus = LocalHoldFocus.current
    val context = androidx.compose.ui.platform.LocalContext.current
    fun leave() {
        val back = state.returnTo ?: return
        state.returnTo = null
        onReturn(back)
    }
    // A title opened from "Films like" / "Series like": the page it came from is kept for Back.
    fun openFrom(current: VodRow, next: VodRow) {
        holdFocus()
        state.trail.add(current)
        state.series = next.takeIf { it.kind == ChannelEntity.KIND_SERIES }
        state.film = next.takeIf { it.kind != ChannelEntity.KIND_SERIES }
    }
    fun backThroughTrail(): Boolean {
        val previous = state.trail.removeLastOrNull() ?: return false
        holdFocus()
        state.series = previous.takeIf { it.kind == ChannelEntity.KIND_SERIES }
        state.film = previous.takeIf { it.kind != ChannelEntity.KIND_SERIES }
        return true
    }
    val series = state.series
    if (series != null) {
        key(series.id) {
        SeriesPane(
            series = series,
            channels = channels,
            playlists = playlists,
            metadata = metadata,
            watched = watched,
            myList = myList,
            onPlay = onPlay,
            onPerson = onPerson,
            onBack = {
                if (!backThroughTrail()) {
                    holdFocus()
                    state.series = null
                    leave()
                }
            },
            onOpenTitle = { openFrom(series, it) },
            onSwitchVersion = { other ->
                holdFocus()
                state.series = other
            },
        )
        }
        return
    }
    // (A tile may have been read before the viewer said it's another film.)
    val film = state.film?.let { channels.fixes?.now(it) ?: it }
    if (film != null) {
        // Which reading of the page this is: read again when one of its copies has turned out to be another film.
        key(film.id, state.filmReading) {
        FilmPane(
            film = film,
            channels = channels,
            metadata = metadata,
            onPlay = onPlay,
            onPerson = onPerson,
            onBack = {
                if (!backThroughTrail()) {
                    holdFocus()
                    state.film = null
                    leave()
                }
            },
            myList = myList,
            onOpenTitle = { openFrom(film, it) },
            onMoved = { page, was, stands ->
                holdFocus()
                // The library's rows as last shown: the tile stands for a copy that's still this film.
                state.libraryShelves = state.libraryShelves?.mapValues { (_, row) -> row.map { if (it.id == was.id) stands else it }.distinctBy { it.id } }
                state.filmReading++
                state.film = page
            },
        )
        }
        return
    }

    // "Trending now" sits under "Recently added" (or first, without dates), when there's a TMDB key.
    val groups by produceState(initialValue = state.groupsShown ?: channels.cachedGroups(kind), kind) {
        val found = channels.groups(kind)
        value = if (found.isEmpty() || !metadata.hasKey()) found else {
            val at = if (found.first().groupName == ChannelsRepository.RECENTLY_ADDED) 1 else 0
            found.take(at) + app.tvplayer.data.db.GroupCount(TRENDING, 0) + found.drop(at)
        }
        state.groupsShown = value
    }
    MeasureOpen(name = if (kind == ChannelEntity.KIND_SERIES) "Series" else "Films", ready = groups != null)
    val list = groups
    val noun = if (kind == ChannelEntity.KIND_MOVIE) "films" else "series"
    if (list == null || list.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Label(
                text = if (list == null) "Loading…" else "No $noun yet. Add a playlist in Settings › Playlists.",
                style = AppType.headline,
                color = colors.textDim,
            )
        }
        return
    }
    if (!state.groupChosen) {
        state.group = list.first().groupName
        state.groupChosen = true
    }
    ReadyRestingSeries(state, playlists)
    // Worked out before a film's page is opened, whose copies are put in order by it.
    LaunchedEffect(Unit) { TallestPicture.find(context) }
    if (libraryView && !state.showGrid) {
        LibraryView(
            kind = kind,
            groups = remember(list) { list.filter { it.groupName != TRENDING } },
            state = state,
            channels = channels,
            metadata = metadata,
            resume = resume,
            onResume = onResume,
            onOpen = { row ->
                if (row.kind == ChannelEntity.KIND_SERIES) state.series = row else state.film = row
            },
            onSeeAll = { group, intoPosters ->
                if (group != null || intoPosters) {
                    state.group = group
                    state.lastIndex = 0
                    state.forgetGrid()
                }
                state.returnToGrid = intoPosters
                state.showGrid = true
            },
            moving = moving,
            watched = watched,
            myList = myList,
            onMyList = onMyList,
            onRemoveResume = onRemoveResume,
        )
        return
    }

    // Narrowing a long list of categories to one of the provider's labels ("EN | …", "UK: …"), when it uses them.
    val labels = remember(list) { app.tvplayer.core.vod.CategoryPrefix.inUse(list.map { it.groupName }) }
    var label by remember(kind) { mutableStateOf(CategoryFilter.get(context, kind)) }
    val activeLabel = label?.takeIf { l -> labels.any { it.first == l } }
    // Categories hidden by holding OK on them.
    var hidden by remember(kind) { mutableStateOf(CategoryHidden.get(context, kind)) }
    var hiding by remember { mutableStateOf<GroupCount?>(null) }
    // The chosen category always stays in the list (it may have been opened from the library).
    val shownGroups = remember(list, activeLabel, state.group, hidden) {
        CategoryFilter.keep(list, activeLabel) { it.groupName }.filter { it.groupName !in hidden }
            .let { kept -> if (kept.any { it.groupName == state.group }) kept else list.filter { it.groupName == state.group } + kept }
    }
    var choosingLabel by remember { mutableStateOf(false) }

    val listed by produceState(initialValue = channels.cachedInGroup(kind, state.group)?.let { Listed(state.group, it) }, kind, state.group) {
        val group = state.group
        if (group == TRENDING) {
            value = null
            value = Listed(group, channels.gatherVersions(metadata.trending(kind)))
            return@produceState
        }
        // Straight from memory when it's been opened before, so nothing flashes.
        val known = channels.cachedInGroup(kind, group)
        if (known != null) {
            value = Listed(group, known)
        } else if (state.lastIndex < FIRST_POSTERS / 2 && channels.opensInTwo(kind, group)) {
            // A long one opened for the first time: the first few screens of posters at once, and the rest a moment behind.
            val started = android.os.SystemClock.uptimeMillis()
            channels.startOfGroup(kind, group, FIRST_POSTERS)?.let {
                value = Listed(group, it)
                app.tvplayer.ui.components.Timing.note("Category opened", "first ${it.size} titles in ${android.os.SystemClock.uptimeMillis() - started} ms")
            }
        }
        value = Listed(group, channels.inGroup(kind, group))
    }
    val items = listed?.rows
    val groupFocus = remember { FocusRequester() }
    val groupEntry = remember { EntryFocus() }
    val gridFocus = remember { FocusRequester() }
    val autoFocus = LocalAutoFocus.current
    // Each category's posters start at the first one. (By the category they belong to, not the one just chosen:
    // the old posters stay where they are until the new ones take their place. With none yet, a spare is used,
    // as an empty list would lose the place Back is about to return to.)
    val noPosters = remember { LazyGridState(0, 0) }
    val gridState = listed?.let { state.gridOf(it.group) } ?: noPosters
    val steps = remember(kind, state.group) { app.tvplayer.ui.components.GridSteps() }
    // The header shows the highlighted poster's details, looked up once the highlight settles.
    // Until a poster is highlighted, the header shows the group's first title.
    // (Read only by what shows it: a step from poster to poster redraws the details, not the whole screen, its
    // categories and all its posters.)
    val highlight = remember(kind, state.group) { Highlight() }
    FindDetails(highlight, items?.firstOrNull(), metadata)

    // On arrival focus the chosen group; coming back from watching, focus the poster that was picked.
    LaunchedEffect(items != null) {
        if (items == null) return@LaunchedEffect
        withFrameNanos { }
        if (autoFocus()) {
            var there = state.returnToGrid && runCatching { gridFocus.requestFocus() }.getOrDefault(false)
            if (state.returnToGrid && !there && state.lastIndex < items.size) {
                // The posters have changed since, and the one picked isn't among those showing: down to it first.
                runCatching { gridState.scrollToItem(state.lastIndex) }
                withFrameNanos { }
                there = runCatching { gridFocus.requestFocus() }.getOrDefault(false)
            }
            if (!there) runCatching { groupFocus.requestFocus() }
        }
        state.returnToGrid = false
    }

    var gridFocused by remember { mutableStateOf(false) }
    BackHandler(enabled = libraryView && state.showGrid && gridFocused) {
        holdFocus()
        state.showGrid = false
        state.returnToLibrary = true
    }
    Box(modifier = Modifier.fillMaxSize().onFocusChanged { gridFocused = it.hasFocus }) {
    HighlightBackdrop(highlight, items?.firstOrNull(), metadata, Modifier.align(Alignment.TopEnd))
    // The Christmas theme's fairy lights along the top, as on every other page.
    val festive = app.tvplayer.ui.theme.LocalFestive.current.on
    if (festive) app.tvplayer.ui.theme.FairyLights(Modifier.align(Alignment.TopCenter).fillMaxWidth().height(34.dp))
    Row(
        modifier = Modifier
            .fillMaxSize()
            .padding(start = SideMargin, end = SideMargin, top = if (festive) 36.dp else 18.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        LazyColumn(
            modifier = Modifier
                .width(180.dp)
                .fillMaxHeight()
                .entersAt(groupEntry),
            contentPadding = PaddingValues(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            // Hidden categories: one line to bring them all back.
            if (hidden.isNotEmpty()) {
                item(key = "hidden") {
                    FocusSurface(
                        onClick = {
                            CategoryHidden.showAll(context, kind)
                            hidden = emptySet()
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 6.dp)
                            .height(36.dp),
                        container = colors.glass,
                        focusedContainer = colors.accent,
                        outlined = false,
                        focusScale = 1.02f,
                    ) { focused ->
                        Label(
                            text = "${hidden.size} hidden · OK to show",
                            style = AppType.label,
                            color = if (focused) colors.onAccent else colors.textDim,
                            modifier = Modifier.align(Alignment.CenterStart).padding(horizontal = 12.dp),
                        )
                    }
                }
            }
            if (labels.isNotEmpty()) {
                item(key = "label-filter") {
                    FocusSurface(
                        onClick = { choosingLabel = true },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 6.dp)
                            .height(36.dp),
                        container = colors.glass,
                        focusedContainer = colors.accent,
                        outlined = false,
                        focusScale = 1.02f,
                    ) { focused ->
                        Row(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Label(
                                text = "Showing: " + (activeLabel ?: "All"),
                                style = AppType.label,
                                color = if (focused) colors.onAccent else colors.text,
                                modifier = Modifier.weight(1f),
                            )
                            Label(text = "▾", style = AppType.label, color = if (focused) colors.onAccent else colors.textDim)
                        }
                    }
                }
            }
            items(shownGroups) { group ->
                val selected = group.groupName == state.group
                if (selected) {
                    EntryPoint(groupFocus)
                    // Left from the posters returns to the chosen group.
                    EntryPoint(groupFocus, groupEntry)
                }
                FocusSurface(
                    onClick = {
                        if (state.group != group.groupName) {
                            state.group = group.groupName
                            state.lastIndex = 0
                        }
                    },
                    onLongClick = if (group.groupName == TRENDING || group.groupName == ChannelsRepository.RECENTLY_ADDED) null else ({ hiding = group }),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(36.dp)
                        .then(if (selected) Modifier.focusRequester(groupFocus) else Modifier),
                    container = if (selected) colors.glassStrong else Color.Transparent,
                    focusedContainer = colors.accent,
                    outlined = false,
                    focusScale = 1.02f,
                ) { focused ->
                    // Moving through the groups shows a group's posters once the highlight pauses on it
                    // (a quarter of a second), so holding Down doesn't build every group's posters on the way.
                    // OK shows them at once.
                    LaunchedEffect(focused) {
                        if (focused && state.group != group.groupName) {
                            delay(CATEGORY_PAUSE_MILLIS)
                            state.group = group.groupName
                            state.lastIndex = 0
                        }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val label = when (group.groupName) {
                            ChannelsRepository.RECENTLY_ADDED -> "Recently added"
                            TRENDING -> "Trending now"
                            null -> "Other"
                            else -> group.groupName
                        }
                        Label(text = label, style = AppType.label, color = if (focused) colors.onAccent else colors.text, modifier = Modifier.weight(1f))
                        if (group.groupName != TRENDING) {
                            Label(text = group.count.toString(), style = AppType.caption, color = if (focused) colors.onAccent else colors.textDim)
                        }
                    }
                }
            }
        }

        val rows = items.orEmpty()
        Column(modifier = Modifier.weight(1f)) {
        HighlightHeader(highlight, items?.firstOrNull(), metadata, addedOn = if (state.group == ChannelsRepository.RECENTLY_ADDED) channels::addedDate else null)
        // Titles in this list more than once (different languages or qualities) show their tags, worked out
        // away from the screen so a big category doesn't hold up scrolling.
        val sharedNames by produceState(initialValue = emptyMap<String, Set<Long>>(), rows) {
            value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                val started = android.os.SystemClock.uptimeMillis()
                Names.sharedCopies(rows).also {
                    app.tvplayer.ui.components.Timing.note("Copy tags", "${rows.size} titles in ${android.os.SystemClock.uptimeMillis() - started} ms")
                }
            }
        }
        // While the highlight is among the categories, the posters keep still beside it: on the less powerful boxes
        // they're then kept as one picture, rather than each drawn again in every frame the categories move.
        // (Not while they're the ones moving: that picture would be made again every time.)
        var inPosters by remember { mutableStateOf(false) }
        val lowPower = !app.tvplayer.ui.theme.LocalFestive.current.animate
        val asOnePicture by produceState(false, inPosters, lowPower) {
            value = false
            if (inPosters || !lowPower) return@produceState
            // (Once the highlighted one has finished shrinking back.)
            delay(ONE_PICTURE_AFTER_MILLIS)
            value = true
        }
        LazyVerticalGrid(
            // Posters stay a readable size: about three across with the side panel open, five with it tucked away.
            columns = GridCells.Adaptive(minSize = 118.dp),
            state = gridState,
            contentPadding = PaddingValues(top = 6.dp, bottom = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .onFocusChanged { inPosters = it.hasFocus }
                .graphicsLayer {
                    compositingStrategy = if (asOnePicture && app.tvplayer.ui.components.GpuProbe.hide != app.tvplayer.ui.components.GpuProbe.Part.ONE_PICTURE) {
                        androidx.compose.ui.graphics.CompositingStrategy.Offscreen
                    } else {
                        androidx.compose.ui.graphics.CompositingStrategy.Auto
                    }
                }
                .gridSteps(steps, gridState)
                // The row cut off at the bottom fades away, so it's clear there's more below.
                .fadeBottomEdge { gridState.canScrollForward },
        ) {
            itemsIndexed(rows, key = { _, row -> row.id }) { index, row ->
                PosterCard(
                    row = row,
                    tags = versionTags(row, channels.versionsKnown(row).size) ?: Names.copyTags(row, sharedNames),
                    modifier = Modifier.gridStep(steps, index).then(if (index == state.lastIndex) Modifier.focusRequester(gridFocus) else Modifier),
                    onFocus = {
                        highlight.row = row
                        state.resting = row
                    },
                    onClick = {
                        holdFocus()
                        state.lastIndex = index
                        state.returnToGrid = true
                        CategoryUse.note(context, kind, state.group)
                        // A series opens its episode list (M3U episodes are gathered under their show).
                        if (row.kind == ChannelEntity.KIND_SERIES) {
                            state.series = row
                        } else {
                            state.film = row
                        }
                    },
                )
            }
        }
        }
    }
    hiding?.let { group ->
        app.tvplayer.ui.components.AppDialog(
            title = group.groupName ?: "Other",
            overline = "CATEGORY",
            buttons = listOf(
                app.tvplayer.ui.components.DialogButton("Hide this category", onClick = {
                    CategoryHidden.hide(context, kind, group.groupName)
                    hidden = CategoryHidden.get(context, kind)
                    hiding = null
                }),
                app.tvplayer.ui.components.DialogButton("Cancel", onClick = { hiding = null }),
            ),
            onDismiss = { hiding = null },
        ) {
            Label(
                text = "It leaves this list and Browse by category. \"Hidden · OK to show\" at the top brings it back.",
                style = AppType.body,
                color = colors.textDim,
                maxLines = 3,
            )
        }
    }
    if (choosingLabel) {
        app.tvplayer.ui.components.AppDialog(
            title = "Which categories",
            overline = "YOUR PROVIDER LABELS ITS CATEGORIES",
            buttons = listOf(app.tvplayer.ui.components.DialogButton("Close", onClick = { choosingLabel = false })),
            onDismiss = { choosingLabel = false },
        ) {
            val first = remember { FocusRequester() }
            app.tvplayer.ui.components.PageColumn(
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .heightIn(max = 340.dp)
                    .verticalScroll(androidx.compose.foundation.rememberScrollState()),
            ) {
                val options = listOf<Pair<String?, String>>(null to "All categories (${list.size})") +
                    labels.map { (l, count) -> l to "$l ($count)" }
                for ((value, text) in options) {
                    app.tvplayer.ui.components.ChoiceChip(
                        label = text,
                        selected = value == activeLabel,
                        modifier = Modifier.fillMaxWidth().then(if (value == activeLabel) Modifier.focusRequester(first) else Modifier),
                    ) {
                        label = value
                        CategoryFilter.set(context, kind, value)
                        choosingLabel = false
                    }
                }
            }
            LaunchedEffect(Unit) {
                withFrameNanos { }
                withFrameNanos { }
                runCatching { first.requestFocus() }
            }
        }
    }
    }
}

/**
 * A series the highlight has rested on: its episodes fetched, so its page opens with them there. (On its own,
 * so that a step along a row runs this again and not the whole screen.)
 */
@Composable
private fun ReadyRestingSeries(state: VodBrowseState, playlists: PlaylistRepository) {
    LaunchedEffect(state.resting?.id) {
        val row = state.resting ?: return@LaunchedEffect
        delay(REST_MILLIS)
        playlists.readySeries(row)
    }
}

/** "Added today", "Added yesterday", "Added 3 days ago", then "Added 12 Nov". */
private fun addedText(seconds: Long): String {
    val zone = java.time.ZoneId.systemDefault()
    val day = java.time.Instant.ofEpochSecond(seconds).atZone(zone).toLocalDate()
    val today = java.time.LocalDate.now(zone)
    val days = java.time.temporal.ChronoUnit.DAYS.between(day, today)
    return when {
        days <= 0L -> "Added today"
        days == 1L -> "Added yesterday"
        days < 7L -> "Added $days days ago"
        day.year == today.year -> "Added " + day.format(java.time.format.DateTimeFormatter.ofPattern("d MMM", java.util.Locale.UK))
        else -> "Added " + day.format(java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy", java.util.Locale.UK))
    }
}

/** The poster highlighted in the categories view, and the details found for it. */
@androidx.compose.runtime.Stable
private class Highlight {
    /** Null until one has been: the category's first title stands in. */
    var row by mutableStateOf<VodRow?>(null)

    /** Details that had to be looked up, and the title they're for. */
    var found by mutableStateOf<Pair<Long, MetadataEntity?>?>(null)

    /** The title an arrow was let go of on, after holding it past others. */
    var stoppedOn by mutableStateOf<Long?>(null)

    /** Whether [row] is only being gone past. (In this order: what's drawn after a single press doesn't wait on the rest.) */
    fun passing(row: VodRow?): Boolean = app.tvplayer.ui.components.Quiet.flyingPast() && row != null && row.id != stoppedOn
}

/** What's known about [row]: at once if it's been looked up before. */
@Composable
private fun Highlight.details(row: VodRow?, metadata: MetadataRepository): MetadataEntity? {
    if (row == null) return null
    val known = remember(row.id) { metadata.peek(row.name, row.kind) }
    return found?.takeIf { it.first == row.id }?.second ?: known
}

/** Looks the highlighted title up once the highlight has rested on it, so passing by asks for nothing. */
@Composable
private fun FindDetails(highlight: Highlight, first: VodRow?, metadata: MetadataRepository) {
    val row = highlight.row ?: first
    LaunchedEffect(highlight, row?.id) {
        if (row == null) return@LaunchedEffect
        while (app.tvplayer.ui.components.Quiet.flyingPast()) delay(40)
        highlight.stoppedOn = row.id
        if (metadata.peek(row.name, row.kind) != null) return@LaunchedEffect
        if (highlight.row != null) delay(250)
        highlight.found = row.id to metadata.lookup(row.name, row.kind)
    }
}

/** The highlighted title's artwork, melting into the background behind the details. */
@Composable
private fun HighlightBackdrop(highlight: Highlight, first: VodRow?, metadata: MetadataRepository, modifier: Modifier = Modifier) {
    val row = highlight.row ?: first
    val picture = highlight.details(row, metadata)?.backdrop
    // (An arrow held: the picture stays until it's let go, rather than one after another being begun and dropped.)
    val shown = remember(highlight) { arrayOfNulls<String>(1) }
    if (!highlight.passing(row)) shown[0] = picture
    val backdrop = shown[0]?.takeIf { app.tvplayer.ui.components.GpuProbe.hide != app.tvplayer.ui.components.GpuProbe.Part.BACKDROP } ?: return
    Box(
        modifier = modifier
            .fillMaxWidth(0.72f)
            .height(250.dp)
            .fadeIntoBackground(solidFrom = 0.45f, solidUntil = 0.4f),
    ) {
        AsyncImage(model = backdrop, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
    }
}

/** The highlighted title's details, above the posters. [addedOn] says when it was added, where that's shown. */
@Composable
private fun HighlightHeader(highlight: Highlight, first: VodRow?, metadata: MetadataRepository, addedOn: ((VodRow) -> Long?)? = null) {
    val row = highlight.row ?: first
    val info = highlight.details(row, metadata)
    // While an arrow's held only the names go by: nobody can read a story in a twentieth of a second, and laying
    // each one out is most of the work.
    val passing = highlight.passing(row)
    HeaderText(row = row, info = info, addedOn = if (passing || row == null) null else addedOn?.invoke(row), story = !passing)
}

@Composable
private fun HeaderText(row: VodRow?, info: MetadataEntity?, addedOn: Long?, story: Boolean) {
    val colors = AppTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth(0.62f)
            .height(132.dp)
            .padding(top = 6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (row == null) return@Column
        val shownName = Names.shown(row.name)
        Label(text = info?.title ?: shownName.title, style = AppType.headline, maxLines = 1)
        val meta = listOfNotNull(
            shownName.tagLine.takeIf { it.isNotEmpty() },
            addedOn?.let(::addedText),
            (info?.year ?: shownName.year)?.toString(),
            info?.runtimeMinutes?.let { "${it / 60}h ${it % 60}m".removePrefix("0h ") },
            info?.rating?.let(::tmdbRating),
            info?.seasons?.let { if (it == 1) "1 season" else "$it seasons" },
            info?.genres?.takeIf { it.isNotEmpty() },
        ).joinToString(" · ")
        if (meta.isNotEmpty()) Label(text = meta, style = AppType.label, color = colors.accent)
        if (story) info?.overview?.let { Label(text = it, style = AppType.body, color = colors.textDim, maxLines = 3) }
    }
}

@Composable
internal fun PosterCard(
    row: VodRow,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onFocus: () -> Unit = {},
    /** Episodes have been added since the viewer last opened this series. */
    newEpisodes: Boolean = false,
    /** "EN · 4K", shown when other copies of this title are in the same list. */
    tags: String? = null,
) {
    val colors = AppTheme.colors
    val watched = LocalWatched.current
    // Holding OK: My list and watched, without opening the page.
    var actions by remember { mutableStateOf(false) }
    if (actions) TitleActionsDialog(row) { actions = false }
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val covered = remember { app.tvplayer.ui.components.Covered() }
        FocusSurface(
            onClick = onClick,
            covered = covered,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(2f / 3f),
            shape = RoundedCornerShape(8.dp),
            outlined = false,
            onLongClick = { actions = true },
            onFocused = onFocus,
        ) {
            PosterArt(row, covered)
            if (row.kind == ChannelEntity.KIND_MOVIE && row.url in watched) WatchedTick(Modifier.align(Alignment.TopEnd))
            if (newEpisodes) NewEpisodesBadge(Modifier.align(Alignment.TopStart))
        }
        Label(text = Names.title(row.name), style = AppType.caption, color = colors.textDim)
        tags?.let { Label(text = it, style = AppType.caption, color = colors.accent) }
    }
}

/** A poster's picture: the playlist's own, or TMDB's if that's missing or won't load, over the title. */
@Composable
internal fun PosterArt(row: VodRow, covered: app.tvplayer.ui.components.Covered) {
    val colors = AppTheme.colors
    var ownFailed by remember(row.logo) { mutableStateOf(row.logo.isNullOrBlank()) }
    // The title goes underneath, so it shows if the poster is missing, slow to come or fails to load. (Most come
    // straight away and cover it, so it's only laid out for those that haven't: that was as much work as the rest
    // of the tile.)
    val came = remember(row.id) { BooleanArray(1) }
    var waited by remember(row.id) { mutableStateOf(false) }
    if (!ownFailed && !waited) LaunchedEffect(row.id) {
        delay(TITLE_AFTER_MILLIS)
        if (!came[0]) waited = true
    }
    if (ownFailed || waited) Label(
        text = Names.title(row.name),
        style = AppType.label,
        color = colors.textDim,
        maxLines = 4,
        modifier = Modifier.padding(8.dp),
    )
    // (Only the few whose own picture is missing go looking for another: it's work for every poster otherwise.)
    val picture = if (ownFailed) posterFromTmdb(row) else row.logo
    if (!picture.isNullOrBlank() && app.tvplayer.ui.components.GpuProbe.hide != app.tvplayer.ui.components.GpuProbe.Part.POSTER_PICTURES) {
        app.tvplayer.ui.components.TilePicture(
            model = picture,
            covered = covered,
            name = if (ownFailed || waited) null else Names.title(row.name),
            onSuccess = { came[0] = true },
            onError = { if (!ownFailed) ownFailed = true },
        )
    }
}

@Composable
private fun posterFromTmdb(row: VodRow): String? {
    val lookup = LocalPosterLookup.current
    val found by produceState<String?>(initialValue = null, row.id) {
        app.tvplayer.ui.components.PictureStats.lookedUp.incrementAndGet()
        value = attempt { lookup(row) }.getOrNull()
    }
    return found
}

/** How long after the highlight leaves the posters they're kept as one picture. */
private const val ONE_PICTURE_AFTER_MILLIS = 500L

/** How long a poster's picture has to come before its title is put in its place. */
private const val TITLE_AFTER_MILLIS = 200L

/** How long the highlight rests on a category before its posters are shown. */
private const val CATEGORY_PAUSE_MILLIS = 180L

/** How many posters a category opened for the first time starts with, while the rest are read. */
private const val FIRST_POSTERS = 60

/** How long it rests on a series before its episodes are fetched ahead. */
private const val REST_MILLIS = 900L

/** The "Trending now" category in Films and Series (a name no playlist will use). */
internal const val TRENDING = "\u0001trending"

/**
 * What's under a poster to say which version it is: its quality and language ("4K · EN"), and how many
 * versions there are when there's more than one ("4K · EN · 3 versions"). Null when there's nothing to say.
 */
internal fun versionTags(row: VodRow, versions: Int): String? =
    listOfNotNull(
        // From the names already read for the screen (reading one is slow work for every poster as it scrolls).
        Names.shown(row.name).tagLine.takeIf { it.isNotEmpty() },
        "$versions versions".takeIf { versions > 1 },
    ).joinToString(" · ").ifEmpty { null }
