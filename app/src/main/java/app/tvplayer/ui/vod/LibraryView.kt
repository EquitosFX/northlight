package app.tvplayer.ui.vod

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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
import kotlinx.coroutines.launch
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.tvplayer.data.ChannelsRepository
import app.tvplayer.data.MetadataRepository
import app.tvplayer.data.db.ChannelEntity
import app.tvplayer.data.db.GroupCount
import app.tvplayer.data.db.MetadataEntity
import app.tvplayer.data.db.VodRow
import app.tvplayer.ui.components.carousel
import app.tvplayer.ui.components.carouselTile
import app.tvplayer.ui.components.EntryPoint
import app.tvplayer.ui.components.FocusSurface
import app.tvplayer.ui.components.GpuProbe
import app.tvplayer.ui.components.Label
import app.tvplayer.ui.components.LocalAutoFocus
import app.tvplayer.ui.components.LocalHoldFocus
import app.tvplayer.ui.components.LocalWatched
import app.tvplayer.ui.components.Names
import app.tvplayer.ui.components.Quiet
import app.tvplayer.ui.components.attempt
import app.tvplayer.ui.components.WatchedTick
import app.tvplayer.ui.components.fadeIntoBackground
import app.tvplayer.ui.components.paintedScrim
import app.tvplayer.ui.components.tmdbRating
import app.tvplayer.ui.home.Tile
import app.tvplayer.ui.theme.AppTheme
import app.tvplayer.ui.theme.AppType
import coil.compose.AsyncImage
import kotlinx.coroutines.delay

/** For the speed test: keeps the featured picture still, to compare with it drifting. */
object LibraryLook {
    @Volatile var forceStill = false
}

/** What the big picture at the top is showing: the title highlighted below, or the first one. */
internal data class HeroPick(
    val name: String,
    val kind: String,
    val poster: String?,
    /** A line of its own, such as "S2 E4 · 12 min left". */
    val note: String? = null,
    /** The row it's in ("No. 3 · Top 10 films this week"), shown above it. */
    val from: String? = null,
    /** How far through it is, when part-watched. */
    val progress: Float? = null,
)

private fun VodRow.pick(from: String?) = HeroPick(name, kind, logo, from = from)

private val EpisodeSuffix = Regex(""" · S\d+ E\d+""")

private fun Tile.pick(): HeroPick {
    val episode = EpisodeSuffix.containsMatchIn(vod?.title ?: title)
    val name = (vod?.title ?: title).substringBefore(" · ").trim()
    return HeroPick(name, if (episode) ChannelEntity.KIND_SERIES else ChannelEntity.KIND_MOVIE, logo, caption, "Continue watching", progress)
}

private val SideMargin = 48.dp

/** Where the rows start, under the featured title. */
private val RowsTop = 246.dp

/** How many titles a category's row shows before "See all". */
private const val ROW_MAX = 24

/** How long the library's rows are kept before they're worked out again. */
private const val SHELVES_FRESH_MS = 12 * 3_600_000L

/**
 * Films or Series as a library, like the big streaming apps: the highlighted title large at the top
 * (its artwork across the screen, its title logo, its details), and a short list of curated rows to
 * move through underneath: Continue watching, Top 10 this week, Because you watched, New on Skyfall,
 * Trending today, Top 10 this month, a few genres, In 4K and Critically acclaimed (see
 * [app.tvplayer.core.tmdb.Shelves]), then the playlist's categories as tiles. "All categories" opens
 * the categories-and-posters view.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun LibraryView(
    kind: String,
    groups: List<GroupCount>,
    state: VodBrowseState,
    channels: ChannelsRepository,
    metadata: MetadataRepository,
    resume: List<Tile>,
    onResume: (Tile) -> Unit,
    onOpen: (VodRow) -> Unit,
    /** Opens the categories view at a category (null: at the one chosen before). */
    onSeeAll: (group: String?, intoPosters: Boolean) -> Unit,
    /** The featured picture drifts slowly (kept still on less powerful boxes). */
    moving: Boolean,
    watched: app.tvplayer.data.WatchedTitles? = null,
    myList: app.tvplayer.data.MyListRepository? = null,
    /** Opens My list (the button at the top right). */
    onMyList: () -> Unit = {},
    /** Takes a film or episode off Continue watching (holding OK on it). */
    onRemoveResume: (Tile) -> Unit = {},
) {
    val colors = AppTheme.colors
    val holdFocus = LocalHoldFocus.current
    val autoFocus = LocalAutoFocus.current
    val series = kind == ChannelEntity.KIND_SERIES

    // Documentaries: films and series together, from TMDB and the playlists' documentary categories.
    // The Holiday Collection is gathered the same way (films and series together), from TMDB's Christmas titles.
    val holiday = kind == app.tvplayer.core.tmdb.Shelves.CHRISTMAS
    val documentaries = app.tvplayer.core.tmdb.Shelves.mixed(kind)
    val shelfList = remember(series, kind) {
        val today = java.time.LocalDate.now().toString()
        when {
            holiday -> app.tvplayer.core.tmdb.Shelves.christmas(today)
            documentaries -> app.tvplayer.core.tmdb.Shelves.documentaries(today)
            else -> app.tvplayer.core.tmdb.Shelves.of(series)
        }
    }
    // "Because you watched": the film (or series) watched most lately.
    val becauseOf = remember(kind) {
        if (documentaries) null else runCatching { watched?.ranked()?.firstOrNull { it.isSeries == series } }.getOrNull()
    }
    val hasKey by produceState<Boolean?>(initialValue = null) { value = metadata.hasKey() }
    // Working the rows out now (with none to show yet, that's what the page says, not "nothing here").
    var refreshing by remember { mutableStateOf(false) }
    val shelves by produceState<Map<String, List<VodRow>>?>(initialValue = state.libraryShelves, kind) {
        val saved = metadata.savedShelves(kind)
        suspend fun gathered(found: Map<String, List<VodRow>>) =
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { found.mapValues { channels.gatherVersions(it.value) } }
        if (saved != null) value = gathered(saved.second).also { state.libraryShelves = it }
        if (saved == null || System.currentTimeMillis() - saved.first > SHELVES_FRESH_MS) {
            refreshing = true
            // Last time's rows are showing: work the new ones out once the box is quiet. With nothing
            // worth showing (none saved, or they're out of date after a playlist reload), straight away.
            if (saved != null && saved.first != 0L && saved.second.values.any { it.isNotEmpty() }) app.tvplayer.ui.components.Quiet.await()
            // Only its name and kind are needed to find what TMDB suggests for it.
            val because = becauseOf?.let { VodRow(0, 0, kind, it.name, "", null, "", null, null, null) }
            val recent = if (holiday) {
                runCatching { metadata.christmasInPlaylists() }.getOrDefault(emptyList())
            } else if (documentaries) {
                runCatching { documentaryCategories(channels) }.getOrDefault(emptyList())
            } else if (groups.any { it.groupName == ChannelsRepository.RECENTLY_ADDED }) {
                runCatching { channels.inGroup(kind, ChannelsRepository.RECENTLY_ADDED).take(20) }.getOrDefault(emptyList())
            } else emptyList()
            val fresh = runCatching { metadata.shelves(kind, because, recent) }.getOrNull()
            if (fresh != null) value = gathered(fresh).also { state.libraryShelves = it }
            refreshing = false
        }
    }

    // My list: the films (or series) saved to watch, newest first, found again in the playlists.
    val savedFlow = remember(myList) {
        myList?.watchlist ?: kotlinx.coroutines.flow.MutableStateFlow(emptyList<app.tvplayer.core.mylist.WatchItem>())
    }
    val saved by savedFlow.collectAsState()
    val mine by produceState<List<VodRow>>(initialValue = state.libraryMine, saved, kind) {
        val wanted = saved.filter { (it.kind == "series") == series }.sortedByDescending { it.addedAt }.take(30)
        // (If they can't be read just now, the row stays as it was.)
        attempt { channels.findTitles(wanted).filterNotNull() }.getOrNull()?.let {
            value = it
            state.libraryMine = it
        }
    }

    fun shelfTitle(shelf: app.tvplayer.core.tmdb.Shelves.Shelf): String =
        if (shelf.source == app.tvplayer.core.tmdb.Shelves.Source.BECAUSE) {
            "Because you watched " + (becauseOf?.name?.let { Names.title(it) }?.replaceFirstChar { it.uppercase() } ?: "")
        } else shelf.title

    // The rows, in order: Continue watching, the curated rows that have titles, then the categories as tiles.
    // (Kept until something in them changes: a new list each time would have every row looked at again.)
    val filled = remember(shelfList, shelves) { shelfList.filter { !shelves?.get(it.id).isNullOrEmpty() } }
    val resuming = resume.isNotEmpty()
    val rowKeys = remember(filled, resuming, hasKey, documentaries, groups) { buildList {
        if (resuming) add("resume")
        filled.forEach { add("s:" + it.id) }
        // Without TMDB (no key), a few of the playlist's own categories fill in.
        if (hasKey == false && !documentaries) groups.filter { it.groupName != ChannelsRepository.RECENTLY_ADDED }.take(6).forEach { add("g:" + (it.groupName ?: "")) }
        if (groups.size > 1) add("categories")
    } }
    val firstContent = rowKeys.firstOrNull()
    // Holding OK on a Continue watching tile asks whether to take it off the row.
    var removing by remember { mutableStateOf<Tile?>(null) }
    var removed by remember { mutableStateOf(0) }
    // Holding OK on a wide tile: My list and watched.
    var actionsFor by remember { mutableStateOf<VodRow?>(null) }
    // Browse by category leads with the categories used most lately, then the rest in the playlist's order.
    val context = androidx.compose.ui.platform.LocalContext.current
    val browseOrder = remember(groups, kind) {
        val scores = runCatching { CategoryUse.scores(context, kind) }.getOrDefault(emptyMap())
        val label = CategoryFilter.get(context, kind)?.takeIf { l -> app.tvplayer.core.vod.CategoryPrefix.inUse(groups.map { it.groupName }).any { it.first == l } }
        val hiddenOnes = runCatching { CategoryHidden.get(context, kind) }.getOrDefault(emptySet())
        CategoryFilter.keep(groups, label) { it.groupName }.filter { it.groupName !in hiddenOnes }.withIndex().sortedWith(compareByDescending<IndexedValue<GroupCount>> { scores[it.value.groupName] ?: 0.0 }.thenBy { it.index }).map { it.value }
    }

    // The title highlighted is only read by [Featured]: each step along a row redraws that, not the whole library.
    val highlighted = remember(kind) { mutableStateOf(state.libraryHero) }
    val firstPick = resume.firstOrNull()?.pick()
        ?: filled.firstOrNull()?.let { shelf -> shelves?.get(shelf.id)?.firstOrNull()?.pick(shelfTitle(shelf)) }
    // The title art for what's on screen is fetched ahead, a little at a time while the remote is quiet, so
    // highlighting a film shows its artwork straight away rather than its name first and then the artwork.
    val logoContext = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(kind, filled.size, resume.size) {
        delay(1_500)
        val ahead = (resume.map { it.pick() } + filled.flatMap { shelf -> shelves?.get(shelf.id).orEmpty().take(LOGOS_AHEAD_PER_ROW).map { it.pick(null) } })
            .distinctBy { it.name to it.kind }
            .take(LOGOS_AHEAD)
        for (pick in ahead) {
            app.tvplayer.ui.components.Quiet.await()
            val found = attempt { metadata.lookup(pick.name, pick.kind) }.getOrNull() ?: continue
            val id = found.tmdbId ?: continue
            val url = attempt { metadata.titleLogo(id, pick.kind == ChannelEntity.KIND_SERIES) }.getOrNull() ?: continue
            coil.Coil.imageLoader(logoContext).enqueue(coil.request.ImageRequest.Builder(logoContext).data(url).build())
        }
    }
    fun highlight(pick: HeroPick) {
        highlighted.value = pick
        state.libraryHero = pick
    }

    val firstFocus = remember { FocusRequester() }
    val listState = state.libraryList
    // Coming back (from a title's page, a film that was playing, or the categories view): the tile that
    // was picked takes focus again; if it has moved off screen, the first row does. Arriving afresh,
    // the library starts at the top with the first row's first title.
    val returning = remember { state.returnToLibrary }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        withFrameNanos { }
        withFrameNanos { }
        if (returning && !state.returnToLibrary) return@LaunchedEffect
        if (!returning && !autoFocus()) return@LaunchedEffect
        state.returnToLibrary = false
        runCatching { listState.scrollToItem(0) }
        firstContent?.let { runCatching { state.rowState(it).scrollToItem(0) } }
        withFrameNanos { }
        runCatching { firstFocus.requestFocus() }
    }

    // The row the highlight is on, whether it's among the rows at all, and when it came in.
    val focusedRow = remember { arrayOfNulls<String>(1) }
    val inRows = remember { booleanArrayOf(false) }
    val cameInAt = remember { longArrayOf(0L) }
    // Rows are found a moment after the page opens, and a list keeps its place when something's added above
    // it: the better rows were left out of sight above the categories. The page goes back to its top instead,
    // taking the highlight with it, unless the viewer has started moving about in it.
    LaunchedEffect(firstContent) {
        if (firstContent == null || returning) return@LaunchedEffect
        if (inRows[0] && app.tvplayer.ui.components.Quiet.lastKeyAt > cameInAt[0]) return@LaunchedEffect
        runCatching { listState.scrollToItem(0) }
        withFrameNanos { }
        withFrameNanos { }
        if (inRows[0] && focusedRow[0] != firstContent) runCatching { firstFocus.requestFocus() }
    }

    // After taking a tile off Continue watching, focus goes back to the start of the first row.
    LaunchedEffect(removed) {
        if (removed == 0) return@LaunchedEffect
        delay(300)
        runCatching { state.rowState(firstContent ?: return@LaunchedEffect).scrollToItem(0) }
        withFrameNanos { }
        runCatching { firstFocus.requestFocus() }
    }

    fun openRow(row: VodRow, focusKey: String) {
        holdFocus()
        state.libraryFocus = focusKey
        state.returnToLibrary = true
        onOpen(row)
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Featured(
            highlighted = highlighted,
            otherwise = firstPick,
            section = if (holiday) "Holiday collection" else if (documentaries) "Documentary" else if (series) "Series" else "Film",
            metadata = metadata,
            moving = moving,
            sliding = { listState.isScrollInProgress },
        )

        // My list and All categories, at the top right, so the rows start straight away underneath.
        // Down from them goes to the start of the first row (not whichever tile happens to be below).
        val scope = androidx.compose.runtime.rememberCoroutineScope()
        Row(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = 28.dp, end = SideMargin)
                .onPreviewKeyEvent { event ->
                    if (event.key != Key.DirectionDown || firstContent == null) return@onPreviewKeyEvent false
                    if (event.type == KeyEventType.KeyDown) scope.launch {
                        runCatching { listState.scrollToItem(0) }
                        runCatching { state.rowState(firstContent).scrollToItem(0) }
                        withFrameNanos { }
                        runCatching { firstFocus.requestFocus() }
                    }
                    true
                },
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            app.tvplayer.ui.components.AppButton(
                text = if (mine.isNotEmpty()) "My list (${mine.size})" else "My list",
                modifier = Modifier.restoreFocus(state, "bar/mylist", null, "bar", 0),
                onClick = {
                    holdFocus()
                    state.libraryFocus = "bar/mylist"
                    state.returnToLibrary = true
                    onMyList()
                },
            )
            if (!documentaries) app.tvplayer.ui.components.AppButton(
                text = "All categories",
                modifier = Modifier.restoreFocus(state, "bar/all", null, "bar", 1),
                onClick = {
                    holdFocus()
                    state.libraryFocus = "bar/all"
                    onSeeAll(null, false)
                },
            )
        }

        // The rows. Moving down brings the row with focus up under the featured title, as the streaming apps do.
        val density = LocalDensity.current
        val usual = LocalBringIntoViewSpec.current
        // Nothing to show yet: say where the rows come from, rather than an empty page.
        if (rowKeys.isEmpty() && shelves != null && hasKey != null) {
            Label(
                text = if (refreshing && hasKey == true) {
                    if (holiday) "Finding Christmas films and series in your playlists…"
                    else if (documentaries) "Finding documentaries in your playlists…" else "Finding titles in your playlists…"
                } else if (hasKey == false) {
                    "Nothing here yet. These rows come from TMDB: add a TMDB key in Settings › Online services."
                } else {
                    "Nothing here yet: none of TMDB's lists matched titles in your playlists."
                },
                style = AppType.body,
                color = colors.textDim,
                maxLines = 3,
                modifier = Modifier.padding(start = SideMargin, top = RowsTop + 20.dp).width(520.dp),
            )
        }

        // The rows don't scroll themselves to keep a focused tile in view (moving along a row asked them
        // to, which made them bob); instead the row that takes focus is brought to the top, whole, its
        // name included, and only when focus moves to another row.
        val rowsSpec = remember(density) {
            object : BringIntoViewSpec {
                override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float = 0f
            }
        }
        CompositionLocalProvider(LocalBringIntoViewSpec provides rowsSpec) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = RowsTop)
                    .onFocusChanged { focus ->
                        if (focus.hasFocus && !inRows[0]) cameInAt[0] = android.os.SystemClock.uptimeMillis()
                        inRows[0] = focus.hasFocus
                    },
                contentPadding = PaddingValues(bottom = 280.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                for ((rowIndex, rowKey) in rowKeys.withIndex()) {
                    item(key = rowKey) {
                        Box(
                            modifier = Modifier.onFocusChanged { focus ->
                                if (focus.hasFocus && focusedRow[0] != rowKey) {
                                    focusedRow[0] = rowKey
                                    scope.launch { runCatching { listState.animateScrollToItem(rowIndex) } }
                                } else if (!focus.hasFocus && focusedRow[0] == rowKey) {
                                    focusedRow[0] = null
                                }
                            },
                        ) {
                        CompositionLocalProvider(LocalBringIntoViewSpec provides usual) {
                            val entry = if (rowKey == firstContent) firstFocus else null
                            when {
                                rowKey == "resume" -> TitleRow(title = "Continue watching", key = rowKey, state = state) {
                                    itemsIndexed(resume, key = { _, tile -> tile.vod?.url ?: tile.title }) { index, tile ->
                                        val focusKey = "resume/" + (tile.vod?.url ?: tile.title)
                                        WideTile(
                                            title = tile.title,
                                            caption = tile.caption,
                                            name = tile.pick().name,
                                            kind = tile.pick().kind,
                                            fallback = tile.logo,
                                            progress = tile.progress,
                                            metadata = metadata,
                                            modifier = Modifier.restoreFocus(state, focusKey, entry?.takeIf { index == 0 }, rowKey, index),
                                            onFocus = { highlight(tile.pick()) },
                                            onClick = {
                                                holdFocus()
                                                state.libraryFocus = focusKey
                                                state.returnToLibrary = true
                                                onResume(tile)
                                            },
                                            onLongClick = { removing = tile },
                                        )
                                    }
                                }
                                rowKey.startsWith("s:") -> {
                                    val shelf = shelfList.first { "s:" + it.id == rowKey }
                                    val title = shelfTitle(shelf)
                                    val rows = shelves?.get(shelf.id).orEmpty()
                                    TitleRow(title = title, key = rowKey, state = state) {
                                        itemsIndexed(rows, key = { _, row -> row.id }) { index, row ->
                                            val focusKey = "$rowKey/${row.id}"
                                            val first = entry?.takeIf { index == 0 }
                                            when (shelf.look) {
                                                app.tvplayer.core.tmdb.Shelves.Look.TOP10 -> Top10Tile(
                                                    rank = index + 1,
                                                    row = row,
                                                    modifier = Modifier.restoreFocus(state, focusKey, first, rowKey, index),
                                                    onFocus = { state.resting = row; highlight(row.pick("No. ${index + 1} · $title")) },
                                                    onClick = { openRow(row, focusKey) },
                                                )
                                                app.tvplayer.core.tmdb.Shelves.Look.WIDE -> WideTile(
                                                    title = Names.title(row.name),
                                                    caption = Names.shown(row.name).tagLine.ifEmpty { null },
                                                    name = row.name,
                                                    kind = row.kind,
                                                    fallback = row.logo,
                                                    progress = null,
                                                    metadata = metadata,
                                                    modifier = Modifier.restoreFocus(state, focusKey, first, rowKey, index),
                                                    onFocus = { state.resting = row; highlight(row.pick(title)) },
                                                    onClick = { openRow(row, focusKey) },
                                                    onLongClick = { actionsFor = row },
                                                )
                                                app.tvplayer.core.tmdb.Shelves.Look.POSTER -> LibraryPoster(
                                                    row = row,
                                                    modifier = Modifier.restoreFocus(state, focusKey, first, rowKey, index),
                                                    onFocus = { state.resting = row; highlight(row.pick(title)) },
                                                    onClick = { openRow(row, focusKey) },
                                                )
                                            }
                                        }
                                        // New on Skyfall ends with everything recently added, in the categories view.
                                        if (shelf.source == app.tvplayer.core.tmdb.Shelves.Source.RECENT && !documentaries) {
                                            item(key = "see-all") {
                                                val focusKey = "$rowKey/see-all"
                                                SeeAllTile(
                                                    count = groups.firstOrNull { it.groupName == ChannelsRepository.RECENTLY_ADDED }?.count ?: 0,
                                                    modifier = Modifier.restoreFocus(state, focusKey, null, rowKey, rows.size),
                                                    onClick = {
                                                        holdFocus()
                                                        state.libraryFocus = focusKey
                                                        onSeeAll(ChannelsRepository.RECENTLY_ADDED, true)
                                                    },
                                                )
                                            }
                                        }
                                    }
                                }
                                rowKey == "categories" -> TitleRow(title = "Browse by category", key = rowKey, state = state) {
                                    itemsIndexed(browseOrder, key = { _, g -> g.groupName ?: "" }) { index, group ->
                                        val focusKey = "categories/" + (group.groupName ?: "")
                                        CategoryTile(
                                            name = categoryLabel(group.groupName),
                                            count = group.count,
                                            modifier = Modifier.restoreFocus(state, focusKey, entry?.takeIf { index == 0 }, rowKey, index),
                                            onClick = {
                                                holdFocus()
                                                state.libraryFocus = focusKey
                                                CategoryUse.note(context, kind, group.groupName)
                                                onSeeAll(group.groupName, true)
                                            },
                                        )
                                    }
                                }
                                else -> {
                                    val group = groups.first { "g:" + (it.groupName ?: "") == rowKey }
                                    CategoryRow(
                                        group = group,
                                        kind = kind,
                                        rowKey = rowKey,
                                        state = state,
                                        channels = channels,
                                        entry = entry,
                                        onFocus = { highlight(it.pick(categoryLabel(group.groupName))) },
                                        onOpen = { row, focusKey -> openRow(row, focusKey) },
                                        onSeeAll = { focusKey ->
                                            holdFocus()
                                            state.libraryFocus = focusKey
                                            onSeeAll(group.groupName, true)
                                        },
                                    )
                                }
                            }
                        }
                        }
                    }
                }
            }
        }
    }

    actionsFor?.let { row -> TitleActionsDialog(row) { actionsFor = null } }

    removing?.let { tile ->
        app.tvplayer.ui.components.AppDialog(
            title = tile.title,
            overline = "CONTINUE WATCHING",
            buttons = listOf(
                app.tvplayer.ui.components.DialogButton("Remove from Continue watching", onClick = {
                    removing = null
                    onRemoveResume(tile)
                    removed++
                }),
                app.tvplayer.ui.components.DialogButton("Cancel", onClick = { removing = null }),
            ),
            onDismiss = { removing = null },
        ) {
            Label(
                text = "It comes off this row (and Home's); where you'd got to is forgotten.",
                style = AppType.body,
                color = colors.textDim,
                maxLines = 3,
            )
        }
    }
}

/**
 * The title highlighted in the rows (or [otherwise], until one has been), large at the top of the library: its
 * artwork across the page, its title art, details and description. On its own so that moving along a row
 * redraws this and not the rows too.
 */
@Composable
private fun BoxScope.Featured(
    highlighted: androidx.compose.runtime.State<HeroPick?>,
    otherwise: HeroPick?,
    /** What it's called when it isn't in one of the rows ("Film", "Series"). */
    section: String,
    metadata: MetadataRepository,
    moving: Boolean,
    /** The rows underneath are on their way up or down. */
    sliding: () -> Boolean,
) {
    val colors = AppTheme.colors
    val shown = highlighted.value ?: otherwise
    val info by produceState(initialValue = shown?.let { metadata.peek(it.name, it.kind) }, shown) {
        val pick = shown ?: return@produceState
        val known = metadata.peek(pick.name, pick.kind)
        value = known
        // (Known already: shown at once, with nothing to ask for. Otherwise once the highlight has rested.)
        if (known != null) return@produceState
        if (highlighted.value != null) delay(250)
        value = attempt { metadata.lookup(pick.name, pick.kind) }.getOrNull()
    }
    val logo by produceState(initialValue = metadata.peekLogo(info?.tmdbId, shown?.kind == ChannelEntity.KIND_SERIES), info?.tmdbId) {
        val id = info?.tmdbId
        value = metadata.peekLogo(id, shown?.kind == ChannelEntity.KIND_SERIES)
        if (id != null) value = attempt { metadata.titleLogo(id, shown?.kind == ChannelEntity.KIND_SERIES) }.getOrNull()
    }
    // IMDb and Rotten Tomatoes scores (with an OMDb key), once the highlight has rested on a title.
    val scores by produceState<app.tvplayer.core.extras.Ratings?>(initialValue = null, info?.tmdbId) {
        val known = info ?: return@produceState
        delay(700)
        value = attempt { metadata.ratings(known, shown?.kind == ChannelEntity.KIND_SERIES) }.getOrNull()
    }

    // The featured artwork, across the top right, melting into the page on the left and below.
    val wanted = info?.backdrop?.takeIf { GpuProbe.hide != GpuProbe.Part.BACKDROP }
    // While a key is held, titles go by faster than one picture can melt into the next, so each one passed
    // stayed for its turn and they were all fetched on letting go. The picture waits for where it stops.
    val backdrop by produceState(initialValue = wanted, wanted) {
        while (Quiet.flyingPast()) delay(40)
        // (And on the less powerful boxes, for the rows to stop: melting one picture into another while every row
        // slides was more than they can draw in time, and both stuttered.)
        if (!moving) {
            withFrameNanos { }
            while (sliding()) withFrameNanos { }
        }
        value = wanted
    }
    Box(
        modifier = Modifier
            .align(Alignment.TopEnd)
            .fillMaxWidth(0.80f)
            .height(340.dp),
    ) {
        // Each picture's edges are faded once, in a layer of its own, and only how strongly it shows changes as one
        // melts into the next. (Fading the two together meant doing it all again for every frame of it.)
        MeltingPictures(backdrop) { picture, strength ->
            Box(Modifier.fillMaxSize().fadeIntoBackground(solidFrom = 0.42f, solidUntil = 0.42f, strength = strength)) {
                DriftingPicture(picture, moving = moving && !LibraryLook.forceStill)
            }
        }
        // The Christmas theme: soft snow falling close in front of the featured picture.
        if (app.tvplayer.ui.theme.LocalFestive.current.on) app.tvplayer.ui.theme.HeroSnow(Modifier.matchParentSize(), fade = 0.42f to 0.42f)
    }
    // …and fairy lights strung across the top of the page.
    if (app.tvplayer.ui.theme.LocalFestive.current.on) {
        app.tvplayer.ui.theme.FairyLights(Modifier.align(Alignment.TopCenter).fillMaxWidth().height(34.dp))
    }

    // The featured title's logo (or name), details and description.
    Column(
        modifier = Modifier
            .padding(start = SideMargin, top = 34.dp)
            .width(450.dp)
            .height(RowsTop - 40.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        val pick = shown ?: return@Column
        Label(
            text = (pick.from ?: section).uppercase(),
            style = AppType.overline,
            color = colors.accent,
        )
        TitleArt(logo = logo, title = info?.title ?: Names.shown(pick.name).title)
        val shownName = Names.shown(pick.name)
        val meta = listOfNotNull(
            (info?.year ?: shownName.year)?.toString(),
            info?.runtimeMinutes?.let { "${it / 60}h ${it % 60}m".removePrefix("0h ") },
            info?.runtimeMinutes?.takeIf { it > 0 && pick.kind != ChannelEntity.KIND_SERIES }?.let {
                // (From where it was left, when part-watched.)
                val left = (it * (1f - (pick.progress ?: 0f))).toLong().coerceAtLeast(1)
                "Ends at " + app.tvplayer.ui.components.clockTime(System.currentTimeMillis() + left * 60_000L)
            },
            info?.seasons?.let { if (it == 1) "1 season" else "$it seasons" },
            scores?.imdb?.let { "IMDb $it" } ?: info?.rating?.let(::tmdbRating),
            scores?.rottenTomatoes?.let { "Rotten Tomatoes $it" },
            info?.genres?.takeIf { it.isNotEmpty() },
        ).joinToString("  ·  ")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            shownName.tagLine.takeIf { it.isNotEmpty() }?.let { QualityBadge(it) }
            if (meta.isNotEmpty()) Label(text = meta, style = AppType.label, color = colors.textDim)
        }
        pick.note?.let { Label(text = it, style = AppType.label, color = colors.accent) }
        info?.overview?.let { Label(text = it, style = AppType.body, color = colors.textDim, maxLines = 3) }
    }
}

/** Words that mark a playlist category as documentaries, in the languages providers commonly use. */
private val DocumentaryWords = Regex("documentar|docu|doku|docs\\b|documentaire|documental", RegexOption.IGNORE_CASE)

/**
 * The playlists' own documentary categories, films and series together: a few of each category's titles
 * in turn, so one big category doesn't crowd out the rest.
 */
/**
 * Works out the Documentaries rows in the background (shortly after Skyfall opens) when the saved ones
 * are missing or out of date, so the section is filled the moment it's opened.
 */
internal suspend fun warmDocumentaries(
    channels: ChannelsRepository,
    metadata: MetadataRepository,
    kind: String = app.tvplayer.core.tmdb.Shelves.DOCUMENTARIES,
) {
    if (!metadata.hasKey()) return
    val saved = metadata.savedShelves(kind)
    if (saved != null && saved.first != 0L && System.currentTimeMillis() - saved.first <= SHELVES_FRESH_MS) return
    val recent = if (kind == app.tvplayer.core.tmdb.Shelves.CHRISTMAS) {
        runCatching { metadata.christmasInPlaylists() }.getOrDefault(emptyList())
    } else {
        runCatching { documentaryCategories(channels) }.getOrDefault(emptyList())
    }
    runCatching { metadata.shelves(kind, null, recent) }
}

/** Reads last time's rows for Films or Series in a quiet moment, so the first opening shows them at once. */
internal suspend fun readyLibrary(kind: String, state: VodBrowseState, channels: ChannelsRepository, metadata: MetadataRepository) {
    if (state.libraryShelves != null) return
    val saved = runCatching { metadata.savedShelves(kind) }.getOrNull() ?: return
    val rows = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { saved.second.mapValues { channels.gatherVersions(it.value) } }
    if (state.libraryShelves == null) state.libraryShelves = rows
}

private suspend fun documentaryCategories(channels: ChannelsRepository): List<VodRow> {
    val lists = listOf(ChannelEntity.KIND_MOVIE, ChannelEntity.KIND_SERIES).flatMap { kind ->
        channels.groups(kind).filter { it.groupName?.let(DocumentaryWords::containsMatchIn) == true }.map { group ->
            channels.firstInGroup(kind, group.groupName, 10)
        }
    }
    val out = ArrayList<VodRow>()
    for (i in 0 until 10) lists.forEach { list -> list.getOrNull(i)?.let(out::add) }
    return out.distinctBy { it.id }.take(30)
}

private fun categoryLabel(group: String?): String = when (group) {
    ChannelsRepository.RECENTLY_ADDED -> "Recently added"
    TRENDING -> "Trending now"
    null -> "Other"
    else -> group
}

/** A playlist category as a tile, in "Browse by category": its name and how many titles it has. */
@Composable
private fun CategoryTile(name: String, count: Int, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val colors = AppTheme.colors
    FocusSurface(
        onClick = onClick,
        modifier = modifier
            .width(176.dp)
            .height(76.dp),
        shape = RoundedCornerShape(10.dp),
        focusScale = 1.06f,
    ) { focused ->
        Column(
            modifier = Modifier.align(Alignment.CenterStart).padding(horizontal = 14.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Label(text = name, style = AppType.title, maxLines = 2, color = if (focused) colors.text else colors.text)
            if (count > 0) Label(text = "$count titles", style = AppType.caption, color = colors.textFaint)
        }
    }
}

/**
 * The tile that was picked last takes focus again when the library comes back; [entry] marks the
 * first row's first tile, where focus starts (and lands from the side menu).
 */
@Composable
private fun Modifier.restoreFocus(state: VodBrowseState, focusKey: String, entry: FocusRequester?, rowKey: String, index: Int): Modifier {
    val requester = remember { FocusRequester() }
    if (entry != null) EntryPoint(entry)
    // (Only the tile that was picked has anything to do here; the rest skip the work.)
    val picked = remember(focusKey) {
        androidx.compose.runtime.snapshots.Snapshot.withoutReadObservation { state.returnToLibrary && state.libraryFocus == focusKey }
    }
    if (picked) LaunchedEffect(focusKey) {
        if (state.returnToLibrary && state.libraryFocus == focusKey) {
            withFrameNanos { }
            if (runCatching { requester.requestFocus() }.isSuccess) state.returnToLibrary = false
        }
    }
    return this
        .carouselTile(state.carousel(rowKey), index)
        .focusRequester(requester).let { if (entry != null) it.focusRequester(entry) else it }
}

/** A row's name and its tiles, side by side. Each row remembers how far along it was. */
@Composable
private fun TitleRow(
    title: String,
    key: String,
    state: VodBrowseState,
    count: String? = null,
    content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit,
) {
    val colors = AppTheme.colors
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(modifier = Modifier.padding(start = SideMargin), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Label(text = title, style = AppType.titleLarge)
            count?.let { Label(text = it, style = AppType.label, color = colors.textFaint, modifier = Modifier.padding(top = 3.dp)) }
        }
        LazyRow(
            state = state.rowState(key),
            modifier = Modifier.carousel(state.carousel(key), state.rowState(key)),
            // Room above and below for the focused tile to grow without being cut off.
            contentPadding = PaddingValues(horizontal = SideMargin, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            content = content,
        )
    }
}

/** One of the playlist's categories: its first titles as posters, then "See all". */
@Composable
private fun CategoryRow(
    group: GroupCount,
    kind: String,
    rowKey: String,
    state: VodBrowseState,
    channels: ChannelsRepository,
    entry: FocusRequester?,
    onFocus: (VodRow) -> Unit,
    onOpen: (VodRow, String) -> Unit,
    onSeeAll: (String) -> Unit,
) {
    val rows by produceState(initialValue = channels.cachedFirstInGroup(kind, group.groupName, ROW_MAX), kind, group.groupName) {
        value = channels.firstInGroup(kind, group.groupName, ROW_MAX)
    }
    val label = categoryLabel(group.groupName)
    val list = rows.orEmpty()
    TitleRow(title = label, key = rowKey, state = state, count = group.count.takeIf { it > 0 }?.toString()) {
        itemsIndexed(list, key = { _, row -> row.id }) { index, row ->
            val focusKey = "$rowKey/${row.id}"
            LibraryPoster(
                row = row,
                modifier = Modifier.restoreFocus(state, focusKey, entry?.takeIf { index == 0 }, rowKey, index),
                onFocus = { onFocus(row) },
                onClick = { onOpen(row, focusKey) },
            )
        }
        if (list.isNotEmpty()) {
            item(key = "see-all") {
                val focusKey = "$rowKey/see-all"
                SeeAllTile(count = group.count, modifier = Modifier.restoreFocus(state, focusKey, null, rowKey, list.size), onClick = { onSeeAll(focusKey) })
            }
        }
    }
}

private val PosterWidth = 112.dp

/** A poster, with its quality in the corner and a tick once a film's been watched. */
@Composable
private fun LibraryPoster(row: VodRow, onClick: () -> Unit, onFocus: () -> Unit, modifier: Modifier = Modifier) {
    val watched = LocalWatched.current
    // Holding OK: My list and watched, without opening the page.
    var actions by remember { mutableStateOf(false) }
    if (actions) TitleActionsDialog(row) { actions = false }
    val covered = remember { app.tvplayer.ui.components.Covered() }
    FocusSurface(
        onClick = onClick,
        covered = covered,
        onLongClick = { actions = true },
        modifier = modifier
            .width(PosterWidth)
            .aspectRatio(2f / 3f),
        shape = RoundedCornerShape(10.dp),
        outlined = false,
        focusScale = 1.08f,
        onFocused = onFocus,
    ) {
        PosterArt(row, covered)
        Names.shown(row.name).tagLine.takeIf { it.isNotEmpty() }?.let {
            QualityBadge(it, Modifier.align(Alignment.BottomStart).padding(6.dp))
        }
        if (row.kind == ChannelEntity.KIND_MOVIE && row.url in watched) WatchedTick(Modifier.align(Alignment.TopEnd))
    }
}

/** A "Top 10" entry: its big outlined number, with the poster tucked against it. */
@Composable
private fun Top10Tile(rank: Int, row: VodRow, onClick: () -> Unit, onFocus: () -> Unit, modifier: Modifier = Modifier) {
    val colors = AppTheme.colors
    // "10" is two digits: a wider space, slightly smaller and closer set, so both show beside the poster.
    val twoDigits = rank >= 10
    Box(modifier = Modifier.width(if (twoDigits) 236.dp else 172.dp).height(PosterWidth * 1.5f)) {
        val number = androidx.compose.ui.text.TextStyle(
            fontSize = if (twoDigits) 118.sp else 132.sp,
            lineHeight = 132.sp,
            letterSpacing = if (twoDigits) (-10).sp else 0.sp,
            fontWeight = androidx.compose.ui.text.font.FontWeight.Black,
        )
        // Filled with the page colour and outlined, so it reads against any artwork behind.
        BasicText(
            text = rank.toString(),
            style = number.copy(color = colors.groundBottom),
            modifier = Modifier.align(Alignment.BottomStart).offset(y = 22.dp),
        )
        BasicText(
            text = rank.toString(),
            style = number.copy(color = colors.text.copy(alpha = 0.7f), drawStyle = Stroke(width = 5f)),
            modifier = Modifier.align(Alignment.BottomStart).offset(y = 22.dp),
        )
        LibraryPoster(row = row, onClick = onClick, onFocus = onFocus, modifier = modifier.align(Alignment.BottomEnd))
    }
}

/** A wide picture tile (Continue watching, Trending now): the title's artwork, name, and how far through. */
@Composable
private fun WideTile(
    title: String,
    caption: String?,
    name: String,
    kind: String,
    fallback: String?,
    progress: Float?,
    metadata: MetadataRepository,
    onClick: () -> Unit,
    onFocus: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
) {
    val colors = AppTheme.colors
    val wide by produceState(initialValue = metadata.peek(name, kind)?.backdrop, name, kind) {
        value = attempt { metadata.lookup(name, kind)?.backdrop }.getOrNull()
    }
    val covered = remember { app.tvplayer.ui.components.Covered() }
    FocusSurface(
        onClick = onClick,
        covered = covered,
        modifier = modifier
            .width(212.dp)
            .aspectRatio(16f / 9f),
        shape = RoundedCornerShape(10.dp),
        outlined = false,
        focusScale = 1.07f,
        onLongClick = onLongClick,
        onFocused = onFocus,
    ) {
        val picture = wide ?: fallback
        if (picture != null && GpuProbe.hide != GpuProbe.Part.POSTER_PICTURES) {
            app.tvplayer.ui.components.TilePicture(
                model = picture,
                covered = covered,
                alignment = if (wide != null) Alignment.Center else Alignment.TopCenter,
            )
        }
        Box(Modifier.fillMaxSize().paintedScrim(0.45f, colors.scrim))
        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .padding(start = 10.dp, end = 10.dp, bottom = if (progress != null) 10.dp else 8.dp),
        ) {
            Label(text = title, style = AppType.label, maxLines = 1)
            caption?.let { Label(text = it, style = AppType.caption, color = colors.textDim, maxLines = 1) }
        }
        if (progress != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .height(3.dp)
                    .background(Color.White.copy(alpha = 0.2f)),
            ) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(progress).background(colors.accent))
            }
        }
    }
}

/** At the end of a category's row: everything in it, in the categories view. */
@Composable
private fun SeeAllTile(count: Int, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val colors = AppTheme.colors
    FocusSurface(
        onClick = onClick,
        modifier = modifier
            .width(PosterWidth)
            .aspectRatio(2f / 3f),
        shape = RoundedCornerShape(10.dp),
        focusScale = 1.08f,
    ) { focused ->
        Column(
            modifier = Modifier.align(Alignment.Center).padding(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Label(text = "See all", style = AppType.title, color = if (focused) colors.text else colors.textDim)
            if (count > 0) Label(text = "$count titles", style = AppType.caption, color = colors.textFaint)
        }
    }
}

/** A title's quality and language ("4K · EN") on a small dark tag. */
@Composable
private fun QualityBadge(text: String, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(4.dp))
            .background(Color.Black.copy(alpha = 0.62f))
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        Label(text = text, style = AppType.caption, color = Color.White)
    }
}

/** The title's logo artwork from TMDB, or its name in large type when there's none. */
@Composable
private fun TitleArt(logo: String?, title: String) {
    // Always the same space, artwork or name, so the details under it never jump as the artwork arrives;
    // the name shows until the artwork has actually loaded, then the artwork fades in over it.
    var failed by remember(logo) { mutableStateOf(false) }
    var loaded by remember(logo) { mutableStateOf(false) }
    Box(modifier = Modifier.size(width = 430.dp, height = 86.dp), contentAlignment = Alignment.CenterStart) {
        if (logo == null || failed || !loaded) {
            Label(text = title, style = AppType.display.copy(fontSize = 38.sp, lineHeight = 42.sp), maxLines = 2)
        }
        if (logo != null && !failed) {
            AsyncImage(
                model = coil.request.ImageRequest.Builder(androidx.compose.ui.platform.LocalContext.current)
                    .data(logo)
                    .crossfade(200)
                    .build(),
                contentDescription = title,
                contentScale = ContentScale.Fit,
                alignment = Alignment.CenterStart,
                onSuccess = { loaded = true },
                onError = { failed = true },
                modifier = Modifier.size(width = 330.dp, height = 82.dp),
            )
        }
    }
}

private const val LOGOS_AHEAD_PER_ROW = 8
private const val LOGOS_AHEAD = 60

/**
 * The featured artwork. On boxes with the power for it, it drifts and grows very slowly (as on the
 * Apple TV app), a full cycle about every 50 seconds; on others it stays still.
 */
@Composable
private fun BoxScope.DriftingPicture(picture: String, moving: Boolean) {
    val drift = if (moving) {
        rememberInfiniteTransition(label = "drift").animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(25_000, easing = LinearEasing), RepeatMode.Reverse),
            label = "drift",
        )
    } else null
    AsyncImage(
        model = picture,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        alignment = Alignment.TopCenter,
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
                val t = drift?.value ?: 0f
                val grow = 1f + 0.07f * t
                scaleX = grow
                scaleY = grow
                translationX = -size.width * 0.025f * t
            },
    )
}

/** One of the pictures [MeltingPictures] is showing, and how strongly. */
private class Melting(val picture: String, val strength: androidx.compose.animation.core.Animatable<Float, androidx.compose.animation.core.AnimationVector1D>)

/** Shows [picture], melting from the one before. [content] is given each picture on screen and how strongly to show it. */
@Composable
private fun MeltingPictures(picture: String?, content: @Composable (picture: String, strength: () -> Float) -> Unit) {
    // (The first is there from the start.)
    val on = remember {
        androidx.compose.runtime.mutableStateListOf<Melting>().apply { if (picture != null) add(Melting(picture, androidx.compose.animation.core.Animatable(1f))) }
    }
    LaunchedEffect(picture) {
        if (picture != null && on.none { it.picture == picture }) on += Melting(picture, androidx.compose.animation.core.Animatable(0f))
        kotlinx.coroutines.coroutineScope {
            for (one in on.toList()) launch { one.strength.animateTo(if (one.picture == picture) 1f else 0f, tween(MELT_MILLIS)) }
        }
        on.removeAll { it.picture != picture }
    }
    for (one in on) androidx.compose.runtime.key(one.picture) { content(one.picture) { one.strength.value } }
}

private const val MELT_MILLIS = 280

/** A row's own scroll position, kept so the library comes back exactly as it was left. */
internal fun VodBrowseState.carousel(key: String): app.tvplayer.ui.components.Carousel = libraryCarousels.getOrPut(key) { app.tvplayer.ui.components.Carousel() }

internal fun VodBrowseState.rowState(key: String): LazyListState = libraryRows.getOrPut(key) { app.tvplayer.ui.components.readyRow() }
