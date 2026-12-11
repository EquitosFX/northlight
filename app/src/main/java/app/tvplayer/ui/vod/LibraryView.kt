package app.tvplayer.ui.vod

import androidx.compose.animation.Crossfade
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
import app.tvplayer.ui.components.EntryPoint
import app.tvplayer.ui.components.FocusSurface
import app.tvplayer.ui.components.GpuProbe
import app.tvplayer.ui.components.Label
import app.tvplayer.ui.components.LocalAutoFocus
import app.tvplayer.ui.components.LocalHoldFocus
import app.tvplayer.ui.components.LocalWatched
import app.tvplayer.ui.components.Names
import app.tvplayer.ui.components.WatchedTick
import app.tvplayer.ui.components.fadeIntoBackground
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
)

private fun VodRow.pick() = HeroPick(name, kind, logo)

private val EpisodeSuffix = Regex(""" · S\d+ E\d+""")

private fun Tile.pick(): HeroPick {
    val episode = EpisodeSuffix.containsMatchIn(vod?.title ?: title)
    val name = (vod?.title ?: title).substringBefore(" · ").trim()
    return HeroPick(name, if (episode) ChannelEntity.KIND_SERIES else ChannelEntity.KIND_MOVIE, logo, caption)
}

private val SideMargin = 48.dp

/** Where the rows start, under the featured title. */
private val RowsTop = 246.dp

/** How many titles a category's row shows before "See all". */
private const val ROW_MAX = 24

/**
 * Films or Series as a library, like the big streaming apps: the highlighted title large at the top
 * (its artwork across the screen, its title logo, its details), and rows to move through underneath:
 * Continue watching, Top 10 this week, Trending now, then every category. "All categories" (and "See
 * all" at the end of each row) opens the categories-and-posters view.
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
) {
    val colors = AppTheme.colors
    val holdFocus = LocalHoldFocus.current
    val autoFocus = LocalAutoFocus.current
    val series = kind == ChannelEntity.KIND_SERIES

    val trending by produceState<List<VodRow>?>(initialValue = null, kind) {
        value = runCatching { if (metadata.hasKey()) channels.gatherVersions(metadata.trending(kind)) else emptyList() }.getOrDefault(emptyList())
    }
    val firstGroup = groups.firstOrNull()?.groupName
    val firstGroupRows by produceState(initialValue = channels.cachedInGroup(kind, firstGroup), kind, firstGroup) {
        value = channels.inGroup(kind, firstGroup)
    }

    // The rows, in order. Top 10 and Trending wait for TMDB; Continue watching is the viewer's own.
    val top = trending.orEmpty()
    val rowKeys = buildList {
        add("bar")
        if (resume.isNotEmpty()) add("resume")
        if (top.size >= 3) add("top10")
        if (top.size > 10) add("trending")
        groups.forEach { add("g:" + (it.groupName ?: "")) }
    }
    val firstContent = rowKeys.getOrNull(1)

    var highlighted by remember(kind) { mutableStateOf(state.libraryHero) }
    val shown = highlighted
        ?: resume.firstOrNull()?.pick()
        ?: top.firstOrNull()?.pick()
        ?: firstGroupRows?.firstOrNull()?.pick()
    val info by produceState(initialValue = shown?.let { metadata.peek(it.name, it.kind) }, shown) {
        val pick = shown ?: return@produceState
        value = metadata.peek(pick.name, pick.kind)
        if (highlighted != null) delay(350)
        value = runCatching { metadata.lookup(pick.name, pick.kind) }.getOrNull()
    }
    val logo by produceState(initialValue = metadata.peekLogo(info?.tmdbId), info?.tmdbId) {
        val id = info?.tmdbId
        value = metadata.peekLogo(id)
        if (id != null) value = runCatching { metadata.titleLogo(id, shown?.kind == ChannelEntity.KIND_SERIES) }.getOrNull()
    }

    fun highlight(pick: HeroPick) {
        highlighted = pick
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

    Box(modifier = Modifier.fillMaxSize()) {
        // The featured artwork, across the top right, melting into the page on the left and below.
        val backdrop = info?.backdrop?.takeIf { GpuProbe.hide != GpuProbe.Part.BACKDROP }
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .fillMaxWidth(0.80f)
                .height(340.dp)
                .fadeIntoBackground(solidFrom = 0.42f, solidUntil = 0.42f),
        ) {
            Crossfade(targetState = backdrop, animationSpec = tween(450), label = "backdrop") { picture ->
                if (picture != null) DriftingPicture(picture, moving = moving && !LibraryLook.forceStill)
            }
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
                text = when {
                    resume.any { it.pick() == pick } -> "CONTINUE WATCHING"
                    top.take(10).any { it.name == pick.name } -> "TOP 10 THIS WEEK · NO. ${top.take(10).indexOfFirst { it.name == pick.name } + 1}"
                    else -> if (series) "SERIES" else "FILM"
                },
                style = AppType.overline,
                color = colors.accent,
            )
            TitleArt(logo = logo, title = info?.title ?: Names.shown(pick.name).title)
            val shownName = Names.shown(pick.name)
            val meta = listOfNotNull(
                (info?.year ?: shownName.year)?.toString(),
                info?.runtimeMinutes?.let { "${it / 60}h ${it % 60}m".removePrefix("0h ") },
                info?.seasons?.let { if (it == 1) "1 season" else "$it seasons" },
                info?.rating?.let(::tmdbRating),
                info?.genres?.takeIf { it.isNotEmpty() },
            ).joinToString("  ·  ")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                shownName.tagLine.takeIf { it.isNotEmpty() }?.let { QualityBadge(it) }
                if (meta.isNotEmpty()) Label(text = meta, style = AppType.label, color = colors.textDim)
            }
            pick.note?.let { Label(text = it, style = AppType.label, color = colors.accent) }
            info?.overview?.let { Label(text = it, style = AppType.body, color = colors.textDim, maxLines = 3) }
        }

        // The rows. Moving down brings the row with focus up under the featured title, as the streaming apps do.
        val density = LocalDensity.current
        val usual = LocalBringIntoViewSpec.current
        val rowsSpec = remember(density) {
            val room = with(density) { 34.dp.toPx() }
            object : BringIntoViewSpec {
                override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float = offset - room
            }
        }
        CompositionLocalProvider(LocalBringIntoViewSpec provides rowsSpec) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = RowsTop),
                contentPadding = PaddingValues(bottom = 280.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                for (rowKey in rowKeys) {
                    item(key = rowKey) {
                        CompositionLocalProvider(LocalBringIntoViewSpec provides usual) {
                            val entry = if (rowKey == firstContent) firstFocus else null
                            when {
                                rowKey == "bar" -> Row(
                                    modifier = Modifier.padding(start = SideMargin, top = 4.dp, bottom = 2.dp),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    val focusKey = "bar/all"
                                    app.tvplayer.ui.components.AppButton(
                                        text = "All categories",
                                        modifier = Modifier.restoreFocus(state, focusKey, entry),
                                        onClick = {
                                            holdFocus()
                                            state.libraryFocus = focusKey
                                            onSeeAll(null, false)
                                        },
                                    )
                                }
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
                                            modifier = Modifier.restoreFocus(state, focusKey, entry?.takeIf { index == 0 }),
                                            onFocus = { highlight(tile.pick()) },
                                            onClick = {
                                                holdFocus()
                                                state.libraryFocus = focusKey
                                                state.returnToLibrary = true
                                                onResume(tile)
                                            },
                                        )
                                    }
                                }
                                rowKey == "top10" -> TitleRow(title = "Top 10 this week", key = rowKey, state = state) {
                                    itemsIndexed(top.take(10), key = { _, row -> row.id }) { index, row ->
                                        val focusKey = "top10/${row.id}"
                                        Top10Tile(
                                            rank = index + 1,
                                            row = row,
                                            modifier = Modifier.restoreFocus(state, focusKey, entry?.takeIf { index == 0 }),
                                            onFocus = { highlight(row.pick()) },
                                            onClick = {
                                                holdFocus()
                                                state.libraryFocus = focusKey
                                                state.returnToLibrary = true
                                                onOpen(row)
                                            },
                                        )
                                    }
                                }
                                rowKey == "trending" -> TitleRow(title = "Trending now", key = rowKey, state = state) {
                                    itemsIndexed(top.drop(10).take(20), key = { _, row -> row.id }) { index, row ->
                                        val focusKey = "trending/${row.id}"
                                        WideTile(
                                            title = Names.title(row.name),
                                            caption = Names.shown(row.name).tagLine.ifEmpty { null },
                                            name = row.name,
                                            kind = row.kind,
                                            fallback = row.logo,
                                            progress = null,
                                            metadata = metadata,
                                            modifier = Modifier.restoreFocus(state, focusKey, entry?.takeIf { index == 0 }),
                                            onFocus = { highlight(row.pick()) },
                                            onClick = {
                                                holdFocus()
                                                state.libraryFocus = focusKey
                                                state.returnToLibrary = true
                                                onOpen(row)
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
                                        onFocus = { highlight(it.pick()) },
                                        onOpen = { row, focusKey ->
                                            holdFocus()
                                            state.libraryFocus = focusKey
                                            state.returnToLibrary = true
                                            onOpen(row)
                                        },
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

/**
 * The tile that was picked last takes focus again when the library comes back; [entry] marks the
 * first row's first tile, where focus starts (and lands from the side menu).
 */
@Composable
private fun Modifier.restoreFocus(state: VodBrowseState, focusKey: String, entry: FocusRequester?): Modifier {
    val requester = remember { FocusRequester() }
    if (entry != null) EntryPoint(entry)
    LaunchedEffect(focusKey) {
        if (state.returnToLibrary && state.libraryFocus == focusKey) {
            withFrameNanos { }
            if (runCatching { requester.requestFocus() }.isSuccess) state.returnToLibrary = false
        }
    }
    return this.focusRequester(requester).let { if (entry != null) it.focusRequester(entry) else it }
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
    val rows by produceState(initialValue = channels.cachedInGroup(kind, group.groupName)?.take(ROW_MAX), kind, group.groupName) {
        value = channels.inGroup(kind, group.groupName).take(ROW_MAX)
    }
    val label = when (group.groupName) {
        ChannelsRepository.RECENTLY_ADDED -> "Recently added"
        null -> "Other"
        else -> group.groupName
    }
    val list = rows.orEmpty()
    TitleRow(title = label, key = rowKey, state = state, count = group.count.takeIf { it > 0 }?.toString()) {
        itemsIndexed(list, key = { _, row -> row.id }) { index, row ->
            val focusKey = "$rowKey/${row.id}"
            LibraryPoster(
                row = row,
                modifier = Modifier.restoreFocus(state, focusKey, entry?.takeIf { index == 0 }),
                onFocus = { onFocus(row) },
                onClick = { onOpen(row, focusKey) },
            )
        }
        if (list.isNotEmpty()) {
            item(key = "see-all") {
                val focusKey = "$rowKey/see-all"
                SeeAllTile(count = group.count, modifier = Modifier.restoreFocus(state, focusKey, null), onClick = { onSeeAll(focusKey) })
            }
        }
    }
}

private val PosterWidth = 112.dp

/** A poster, with its quality in the corner and a tick once a film's been watched. */
@Composable
private fun LibraryPoster(row: VodRow, onClick: () -> Unit, onFocus: () -> Unit, modifier: Modifier = Modifier) {
    val watched = LocalWatched.current
    FocusSurface(
        onClick = onClick,
        modifier = modifier
            .width(PosterWidth)
            .aspectRatio(2f / 3f),
        shape = RoundedCornerShape(10.dp),
        outlined = false,
        focusScale = 1.08f,
    ) { focused ->
        LaunchedEffect(focused) { if (focused) onFocus() }
        PosterArt(row)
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
    Box(modifier = Modifier.width(if (rank == 10) 196.dp else 172.dp).height(PosterWidth * 1.5f)) {
        val number = androidx.compose.ui.text.TextStyle(
            fontSize = 132.sp,
            lineHeight = 132.sp,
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
) {
    val colors = AppTheme.colors
    val wide by produceState(initialValue = metadata.peek(name, kind)?.backdrop, name, kind) {
        value = runCatching { metadata.lookup(name, kind)?.backdrop }.getOrNull()
    }
    FocusSurface(
        onClick = onClick,
        modifier = modifier
            .width(212.dp)
            .aspectRatio(16f / 9f),
        shape = RoundedCornerShape(10.dp),
        outlined = false,
        focusScale = 1.07f,
    ) { focused ->
        LaunchedEffect(focused) { if (focused) onFocus() }
        val picture = wide ?: fallback
        if (picture != null && GpuProbe.hide != GpuProbe.Part.POSTER_PICTURES) {
            AsyncImage(
                model = picture,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                alignment = if (wide != null) Alignment.Center else Alignment.TopCenter,
                modifier = Modifier.fillMaxSize(),
            )
        }
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.45f to Color.Transparent, 1f to colors.scrim)))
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
    var failed by remember(logo) { mutableStateOf(false) }
    if (logo != null && !failed) {
        AsyncImage(
            model = logo,
            contentDescription = title,
            contentScale = ContentScale.Fit,
            alignment = Alignment.CenterStart,
            onError = { failed = true },
            modifier = Modifier.size(width = 330.dp, height = 82.dp),
        )
    } else {
        Label(text = title, style = AppType.display.copy(fontSize = 38.sp, lineHeight = 42.sp), maxLines = 2)
    }
}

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

/** A row's own scroll position, kept so the library comes back exactly as it was left. */
internal fun VodBrowseState.rowState(key: String): LazyListState = libraryRows.getOrPut(key) { LazyListState() }
