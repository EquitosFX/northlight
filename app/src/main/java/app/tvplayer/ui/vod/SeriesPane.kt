package app.tvplayer.ui.vod

import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import app.tvplayer.ui.components.ButtonStyle
import app.tvplayer.ui.components.AppButton
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.focus.focusProperties
import app.tvplayer.ui.components.LocalNewEpisodes
import app.tvplayer.ui.components.WatchedTick
import app.tvplayer.ui.components.LocalWatched
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.platform.LocalContext
import app.tvplayer.core.mylist.WatchItem
import app.tvplayer.data.MyListRepository
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import app.tvplayer.ui.components.carousel
import app.tvplayer.ui.components.carouselTile
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import kotlinx.coroutines.launch
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.tvplayer.core.tmdb.TmdbEpisode
import app.tvplayer.core.tmdb.TmdbPerson
import app.tvplayer.data.ChannelsRepository
import app.tvplayer.data.Episode
import app.tvplayer.data.MetadataRepository
import app.tvplayer.data.PlaylistRepository
import app.tvplayer.data.SeriesDetails
import app.tvplayer.data.WatchedTitles
import app.tvplayer.data.db.ChannelEntity
import app.tvplayer.data.db.MetadataEntity
import app.tvplayer.data.db.ProgressEntity
import app.tvplayer.data.db.VodRow
import app.tvplayer.data.peopleList
import app.tvplayer.player.VodItem
import app.tvplayer.ui.components.EntryPoint
import app.tvplayer.ui.components.Fade
import app.tvplayer.ui.components.paintedVeil
import app.tvplayer.ui.components.FocusSurface
import app.tvplayer.ui.components.Label
import app.tvplayer.ui.components.LocalAutoFocus
import app.tvplayer.ui.components.LocalHoldFocus
import app.tvplayer.ui.person.PeopleRow
import app.tvplayer.ui.theme.AppTheme
import app.tvplayer.ui.theme.AppType
import coil.compose.AsyncImage

/** What the big button on a series page does. */
private data class NextUp(val episode: Episode, val resume: Boolean, val fraction: Float)

/**
 * A series page in the style of the big streaming apps: the show's artwork filling the screen, its
 * title logo, a Resume (or Play) button for the right episode, the season picker, a description of
 * the episode in view, and the season's episodes as picture cards along the bottom.
 */
@Composable
internal fun SeriesPane(
    series: VodRow,
    channels: ChannelsRepository,
    playlists: PlaylistRepository,
    metadata: MetadataRepository,
    watched: WatchedTitles?,
    onPlay: (VodItem, List<VodItem>) -> Unit,
    onPerson: (TmdbPerson) -> Unit,
    onBack: () -> Unit,
    myList: MyListRepository? = null,
    /** Opens one of the "Series like" titles. */
    onOpenTitle: (VodRow) -> Unit = {},
    /** Switches to another version of this series (another quality, language or provider). */
    onSwitchVersion: (VodRow) -> Unit = {},
) {
    val colors = AppTheme.colors
    val context = LocalContext.current
    var details by remember(series.id) { mutableStateOf(playlists.cachedSeriesDetails(series)) }
    // Other versions of this series (qualities, languages, providers), best first.
    val versions by produceState(initialValue = channels.versionsKnown(series).ifEmpty { listOf(series) }, series.id) {
        value = runCatching { channels.versionsOf(series) }.getOrDefault(listOf(series)).ifEmpty { listOf(series) }
    }
    var choosingVersion by remember(series.id) { mutableStateOf(false) }
    var problem by remember(series.id) { mutableStateOf<String?>(null) }
    // Shown straight away if looked up before, so the page doesn't flash while it's checked.
    var matching by remember(series.id) { mutableStateOf(false) }
    var rematch by remember(series.id) { mutableStateOf(0) }
    val info by produceState(initialValue = metadata.peek(series.name, ChannelEntity.KIND_SERIES), series.id, rematch) {
        value = metadata.lookup(series.name, ChannelEntity.KIND_SERIES)
    }
    // IMDb, Rotten Tomatoes and Metacritic, when an OMDb key is saved.
    val ratings by produceState<app.tvplayer.core.extras.Ratings?>(initialValue = null, info?.tmdbId) { value = metadata.ratings(info, isSeries = true) }
    val logo by produceState(initialValue = metadata.peekLogo(info?.tmdbId, isSeries = true), info?.tmdbId) {
        value = info?.tmdbId?.let { metadata.titleLogo(it, isSeries = true) }
    }
    val trailer = rememberTrailer(metadata, info, isSeries = true)
    val watchKey = "series|${series.name.trim().lowercase()}"
    val watchlist by (myList?.watchlist ?: kotlinx.coroutines.flow.MutableStateFlow(emptyList())).collectAsStateWithLifecycle()
    val saved = watchlist.any { it.key == watchKey }
    val newEpisodeMarks = LocalNewEpisodes.current
    LaunchedEffect(watchKey) { newEpisodeMarks.seen(watchKey) }
    LaunchedEffect(series.id) {
        try {
            details = playlists.seriesDetails(series)
        } catch (e: Exception) {
            // The list from last time stays if the server doesn't answer now.
            if (details == null) problem = playlists.explainError(e)
        }
    }
    val episodes = details?.episodes.orEmpty()
    app.tvplayer.ui.components.MeasureOpen(name = "Series page", ready = episodes.isNotEmpty())
    val progress by produceState(initialValue = episodes.mapNotNull { channels.knownPlace(it.url) }, episodes) {
        value = if (episodes.isEmpty()) emptyList() else channels.progressFor(episodes.map { it.url })
    }

    // Resume the episode part-watched most recently; after a finished one, play the next.
    val nextUp: NextUp? = remember(episodes, progress) {
        if (episodes.isEmpty()) return@remember null
        val byUrl = progress.associateBy { it.url }
        fun fraction(p: ProgressEntity?) = if (p == null || p.durationMs <= 0) 0f else (p.positionMs.toFloat() / p.durationMs).coerceIn(0f, 1f)
        val last = watched?.lastEpisode(series.name)?.let { url -> episodes.indexOfFirst { it.url == url } }?.takeIf { it >= 0 }
        val recent = progress.maxByOrNull { it.updatedAt }?.let { p -> episodes.indexOfFirst { it.url == p.url } }?.takeIf { it >= 0 }
        when {
            last != null && byUrl[episodes[last].url] != null -> NextUp(episodes[last], true, fraction(byUrl[episodes[last].url]))
            // Watched to the end: the next one (or back to the start after the last).
            last != null && watched?.isFinished(episodes[last].url) == true ->
                episodes.getOrNull(last + 1)?.let { NextUp(it, false, 0f) } ?: NextUp(episodes.first(), false, 0f)
            // Only just started: that episode again.
            last != null -> NextUp(episodes[last], false, 0f)
            recent != null -> NextUp(episodes[recent], true, fraction(byUrl[episodes[recent].url]))
            else -> NextUp(episodes.first(), false, 0f)
        }
    }

    // Its server made ready while the page is read, so Play starts sooner.
    LaunchedEffect(nextUp?.episode?.url) { nextUp?.let { app.tvplayer.player.ConnectAhead.ready(it.episode.url) } }

    val seasons = remember(episodes) { episodes.map { it.season }.distinct().sorted() }
    // Every season's episodes, one row under another (Down moves from one season to the next).
    val bySeason = remember(episodes) { episodes.groupBy { it.season } }
    // TMDB's episode details, fetched by each season's row as it appears.
    // (Made once and kept by series and season, rather than made anew for each series: a new one written to
    // by a season's fetch before the screen had caught up crashed the page now and then.)
    val tmdbCache = remember { androidx.compose.runtime.mutableStateMapOf<Pair<Long, Int>, Map<Int, TmdbEpisode>>() }
    val seriesKey = series.id
    // Another TMDB title chosen: its episode names and pictures, not the old one's.
    var seasonsFor by remember(series.id) { mutableStateOf<Long?>(null) }
    LaunchedEffect(info?.tmdbId) {
        if (seasonsFor != null && seasonsFor != info?.tmdbId) tmdbCache.keys.removeAll { it.first == seriesKey }
        seasonsFor = info?.tmdbId
    }
    // The episode the description talks about: the one highlighted below, else the one the button plays.
    var highlighted by remember(series.id) { mutableStateOf<Episode?>(null) }
    val described = highlighted ?: nextUp?.episode
    // The season in view: the highlighted episode's (the picker above says which).
    val shownSeason = described?.season?.takeIf { it in seasons } ?: seasons.firstOrNull() ?: 1
    val seasonEpisodes = bySeason[shownSeason].orEmpty()
    // Where each season's row takes focus: the episode up next if it's in that season, else its first.
    val seasonFocus = remember(series.id) { HashMap<Int, FocusRequester>() }
    fun seasonRequester(number: Int) = seasonFocus.getOrPut(number) { FocusRequester() }
    var pickedSeason by remember(series.id) { mutableStateOf<Int?>(null) }

    // Every episode in order, so playback carries on into the next one, across seasons.
    val queue = remember(episodes) { episodeQueue(series, episodes) }
    fun play(episode: Episode, fromStart: Boolean = false) {
        val item = queue.firstOrNull { it.url == episode.url } ?: return
        onPlay(if (fromStart) item.copy(fromStart = true) else item, queue)
    }

    val primary = remember { FocusRequester() }
    val episodeRowFocus = remember { FocusRequester() }
    var seasonsOpen by remember(series.id) { mutableStateOf(false) }
    val currentSeasonFocus = remember { FocusRequester() }
    val seasonPicker = remember { FocusRequester() }
    // Closing the season list removes the highlighted button, so focus is parked and put back on the picker.
    val holdFocus = LocalHoldFocus.current
    var backToPicker by remember { mutableStateOf(false) }
    fun closeSeasons() {
        holdFocus()
        seasonsOpen = false
        backToPicker = true
    }
    EntryPoint(primary)
    val autoFocus = LocalAutoFocus.current
    LaunchedEffect(nextUp != null) {
        withFrameNanos { }
        if (autoFocus()) runCatching { primary.requestFocus() }
    }
    LaunchedEffect(seasonsOpen) {
        withFrameNanos { }
        if (seasonsOpen) {
            runCatching { currentSeasonFocus.requestFocus() }
        } else if (pickedSeason != null) {
            // A season chosen from the list: straight to its episodes (the page scrolls to them).
            val number = pickedSeason
            pickedSeason = null
            backToPicker = false
            if (number != null && runCatching { seasonRequester(number).requestFocus() }.isFailure) runCatching { seasonPicker.requestFocus() }
        } else if (backToPicker) {
            backToPicker = false
            runCatching { seasonPicker.requestFocus() }
        }
    }
    BackHandler {
        if (seasonsOpen) closeSeasons() else onBack()
    }

    // The page scrolls down to the seasons; back up to the buttons, it returns to the top so the
    // show's name shows again (it can't be highlighted, so moving up wouldn't otherwise reach it).
    val pageScroll = rememberScrollState()
    val pageScope = androidx.compose.runtime.rememberCoroutineScope()
    Box(modifier = Modifier.fillMaxSize().background(colors.groundBottom)) {
        // The show's artwork across the screen, fading into the page on the left and at the bottom.
        val backdrop = info?.backdrop
        if (backdrop != null) {
            AsyncImage(
                model = backdrop,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                alignment = Alignment.TopCenter,
                modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f).align(Alignment.TopEnd),
            )
        }
        Box(
            Modifier
                .fillMaxSize()
                .paintedVeil(
                    listOf(
                        Fade(
                            vertical = false,
                            listOf(
                                0f to colors.groundBottom.copy(alpha = 0.92f),
                                0.38f to colors.groundBottom.copy(alpha = 0.55f),
                                0.7f to Color.Transparent,
                            ),
                        ),
                        Fade(
                            vertical = true,
                            listOf(
                                0f to colors.groundBottom.copy(alpha = 0.35f),
                                0.22f to Color.Transparent,
                                0.55f to colors.groundBottom.copy(alpha = 0.55f),
                                0.85f to colors.groundBottom,
                            ),
                        ),
                    ),
                ),
        )
        // The Christmas theme's fairy lights along the top, as on every page.
        if (app.tvplayer.ui.theme.LocalFestive.current.on) {
            app.tvplayer.ui.theme.FairyLights(Modifier.align(Alignment.TopCenter).fillMaxWidth().height(34.dp))
        }

        app.tvplayer.ui.components.PageColumn(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(pageScroll),
        ) {
            // ── The hero: logo at the top, buttons and description at the bottom ──
            Box(modifier = Modifier.fillMaxWidth().height(440.dp)) {
                val shownName = app.tvplayer.ui.components.Names.shown(series.name)
                val title = info?.title ?: shownName.title
                Box(modifier = Modifier.padding(start = 48.dp, top = 26.dp)) {
                    val logoUrl = logo
                    if (logoUrl != null) {
                        AsyncImage(
                            model = logoUrl,
                            contentDescription = title,
                            contentScale = ContentScale.Fit,
                            alignment = Alignment.CenterStart,
                            modifier = Modifier.widthIn(max = 360.dp).heightIn(max = 100.dp),
                        )
                    } else {
                        Label(text = title, style = AppType.display, maxLines = 2, modifier = Modifier.width(520.dp))
                    }
                }
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .padding(start = 48.dp, end = 40.dp, bottom = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    // The episode in view: which one, what it's about, the ratings and details.
                    val tmdb = described?.let { tmdbCache[seriesKey to it.season]?.get(it.number) }
                    if (described != null) Badge("SEASON ${described.season} · EPISODE ${described.number}")
                    // The playlist's own episode name first (it's the episode that plays); TMDB's where it has none.
                    val episodeTitle = described?.let { ownEpisodeName(it.title, series.name) } ?: tmdb?.name
                    val text = listOfNotNull(
                        described?.let { "S${it.season} E${it.number}" + (episodeTitle?.let { t -> " · $t" } ?: "") },
                        tmdb?.overview ?: described?.plot ?: details?.plot ?: info?.overview,
                    ).joinToString("  ")
                    if (text.isNotEmpty()) {
                        Label(text = text, style = AppType.bodyLarge, maxLines = 3, modifier = Modifier.widthIn(max = 640.dp))
                    }
                    val cast = info?.peopleList()?.filter { !it.first }?.map { it.second.name }?.take(4).orEmpty()
                    val meta = listOfNotNull(
                        shownName.tagLine.takeIf { it.isNotEmpty() },
                        (info?.year ?: shownName.year)?.toString(),
                        "${seasonEpisodes.size} episodes".takeIf { seasonEpisodes.isNotEmpty() },
                        info?.genres?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }?.take(3)?.joinToString(", ")?.takeIf { it.isNotEmpty() },
                        cast.takeIf { it.isNotEmpty() }?.let { "Cast: " + it.joinToString(", ") },
                    ).joinToString(" · ")
                    if (meta.isNotEmpty()) Label(text = meta, style = AppType.label, color = colors.accent, maxLines = 1)
                    RatingChips(tmdb = info?.rating, more = ratings)
                    if (problem != null) Label(text = problem.orEmpty(), style = AppType.body, color = colors.accent, maxLines = 2)

                    // The same text buttons as a film's page.
                    val up = nextUp
                    val label = when {
                        up == null -> if (problem != null) "Can't load episodes" else "Loading episodes…"
                        up.resume -> "Resume S${up.episode.season} E${up.episode.number}"
                        else -> "Play S${up.episode.season} E${up.episode.number}"
                    }
                    // Down from any button goes to the episode in view, not whichever card happens to be below it.
                    val toEpisodes = Modifier.onPreviewKeyEvent { event ->
                        event.key == androidx.compose.ui.input.key.Key.DirectionDown &&
                            event.type == androidx.compose.ui.input.key.KeyEventType.KeyDown &&
                            runCatching { episodeRowFocus.requestFocus() }.isSuccess
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(app.tvplayer.ui.components.Dimens.gap),
                        verticalAlignment = Alignment.Top,
                        // Too many buttons for the width slide along instead of being squashed (the last
                        // one was squeezed to a dot).
                        modifier = Modifier
                            .offset(x = (-6).dp)
                            .horizontalScroll(androidx.compose.foundation.rememberScrollState())
                            // Room for the highlighted button to grow without its edges being cut off.
                            .padding(horizontal = 6.dp)
                            .onFocusChanged {
                                if (it.hasFocus && pageScroll.value > 0) pageScope.launch { pageScroll.animateScrollTo(0) }
                            },
                    ) {
                        // The seasons always first, on the left, so it's clear how many there are.
                        if (seasons.isNotEmpty()) {
                            AppButton(
                                text = (if (shownSeason == 0) "Specials" else "Season $shownSeason") + " ▾" +
                                    (if (seasons.size > 1) "  (${seasons.size})" else ""),
                                modifier = toEpisodes.focusRequester(seasonPicker),
                            ) {
                                if (seasonsOpen) closeSeasons() else seasonsOpen = true
                            }
                        }
                        Column(modifier = Modifier.width(androidx.compose.foundation.layout.IntrinsicSize.Max), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            AppButton(
                                text = label,
                                style = ButtonStyle.PRIMARY,
                                modifier = toEpisodes.focusRequester(primary),
                            ) { up?.let { play(it.episode) } }
                            // How far through the episode to resume.
                            if (up != null && up.resume && up.fraction > 0f) {
                                Box(
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp)
                                        .height(4.dp)
                                        .clip(RoundedCornerShape(2.dp))
                                        .background(Color.White.copy(alpha = 0.25f)),
                                ) {
                                    Box(Modifier.fillMaxHeight().fillMaxWidth(up.fraction).background(colors.accent))
                                }
                            }
                        }
                        if (up != null && up.resume) {
                            AppButton(text = "Start over", modifier = toEpisodes) { play(up.episode, fromStart = true) }
                        }
                        if (myList != null) {
                            AppButton(text = if (saved) "✓ In My list" else "+ My list", modifier = toEpisodes) {
                                myList.toggleWatch(WatchItem("series", series.name, info?.poster ?: series.logo, series.url, System.currentTimeMillis()))
                            }
                        }
                        if (trailer != null) {
                            val playTrailer = LocalPlayTrailer.current
                            val trailerButton = remember { FocusRequester() }
                            val entry = app.tvplayer.ui.components.LocalEntryFocus.current
                            AppButton(text = "Trailer", modifier = toEpisodes.focusRequester(trailerButton)) {
                                playTrailer?.invoke(trailer) { refocus(entry, trailerButton) } ?: openTrailer(context, trailer)
                            }
                        }
                        AppButton(text = "Episodes", modifier = toEpisodes) { runCatching { episodeRowFocus.requestFocus() } }
                        if (versions.size > 1) {
                            AppButton(text = "Version: " + versionLabel(series, versions) + " ▾", modifier = toEpisodes) { choosingVersion = true }
                        }
                        // Ticks the episode in view (the one highlighted below, else the one Play plays) as watched, or untick it.
                        described?.let { episode ->
                            val marks = LocalWatched.current
                            val seen = episode.url in marks
                            AppButton(
                                text = if (seen) "✓ Watched S${episode.season} E${episode.number}" else "Mark S${episode.season} E${episode.number} watched",
                                modifier = toEpisodes,
                            ) { marks.mark(episode.url, !seen) }
                        }
                        AppButton(text = "Wrong info?", modifier = toEpisodes) { matching = true }
                    }
                }
            }

            // ── Every season's episodes, as rows of picture cards: Down goes on to the next season ──
            for (number in seasons) {
                val rowEpisodes = bySeason[number].orEmpty()
                LaunchedEffect(seriesKey, info?.tmdbId, number) {
                    val id = info?.tmdbId ?: return@LaunchedEffect
                    if ((seriesKey to number) !in tmdbCache) {
                        val got = metadata.season(id, number)
                        // A season far longer or shorter than the playlist's is another show's: not used.
                        val mine = rowEpisodes.size
                        val differs = mine >= 3 && got.isNotEmpty() && kotlin.math.abs(got.size - mine) > maxOf(3, mine / 2)
                        tmdbCache[seriesKey to number] = if (differs) emptyMap() else got.associateBy { it.number }
                    }
                }
                val seasonTmdb = tmdbCache[seriesKey to number].orEmpty()
                Label(
                    text = (if (number == 0) "Specials" else "Season $number") + " · ${rowEpisodes.size} episodes",
                    style = AppType.title,
                    modifier = Modifier.padding(start = 48.dp, top = 6.dp, bottom = 6.dp),
                )
                val rowState = rememberLazyListState()
                val nextIndex = rowEpisodes.indexOfFirst { it.url == nextUp?.episode?.url }
                LaunchedEffect(nextIndex) { if (nextIndex > 0) rowState.scrollToItem(nextIndex) }
                val start = nextIndex.coerceAtLeast(0)
                val carousel = app.tvplayer.ui.components.rememberCarousel()
                LazyRow(
                    state = rowState,
                    // (Down into a season goes to the episode to watch next, or its first.)
                    modifier = Modifier.carousel(carousel, rowState, start),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    contentPadding = PaddingValues(start = 48.dp, end = 48.dp, top = 4.dp, bottom = 8.dp),
                ) {
                    itemsIndexed(rowEpisodes, key = { _, episode -> episode.url }) { index, episode ->
                        val saved = progress.firstOrNull { it.url == episode.url }
                        val isNext = episode.url == nextUp?.episode?.url
                        val entry = if (nextIndex >= 0) index == nextIndex else index == 0
                        EpisodeCard(
                            episode = episode,
                            tmdb = seasonTmdb[episode.number],
                            seriesName = series.name,
                            fallbackImage = info?.backdrop ?: series.logo,
                            fraction = saved?.let { if (it.durationMs > 0) it.positionMs.toFloat() / it.durationMs else 0f } ?: 0f,
                            onFocus = { highlighted = episode },
                            onClick = { play(episode) },
                            modifier = Modifier
                                .then(if (isNext || (nextUp == null && number == seasons.first() && index == 0)) Modifier.focusRequester(episodeRowFocus) else Modifier)
                                .then(if (entry) Modifier.focusRequester(seasonRequester(number)) else Modifier)
                                .carouselTile(carousel, index, start),
                        )
                    }
                }
            }

            // ── Cast and crew ──
            info?.let { details ->
                val people = details.peopleList()
                if (people.isNotEmpty()) {
                    Label(text = "Cast and crew", style = AppType.title, modifier = Modifier.padding(start = 48.dp, top = 10.dp))
                    PeopleRow(people = people, onPerson = onPerson, modifier = Modifier.fillMaxWidth().padding(start = 46.dp))
                }
            }
            // Series like this one, from the playlists.
            LikeThisRow(
                row = series,
                title = info?.title ?: app.tvplayer.ui.components.Names.title(series.name),
                metadata = metadata,
                onOpen = onOpenTitle,
                modifier = Modifier.padding(top = 10.dp),
                startPadding = 48,
            )
            Spacer(Modifier.height(40.dp))
        }

        if (matching) {
            TitleMatchPicker(
                name = series.name,
                kind = ChannelEntity.KIND_SERIES,
                current = info?.tmdbId,
                metadata = metadata,
                onChosen = {
                    matching = false
                    rematch++
                },
                onDismiss = { matching = false },
            )
        }
        if (choosingVersion) {
            VersionPicker(
                versions = versions,
                chosen = series,
                onChoose = { version ->
                    choosingVersion = false
                    if (version.id != series.id) onSwitchVersion(version)
                },
                onDismiss = { choosingVersion = false },
            )
        }
        // The seasons, as a list over the left of the page that scrolls however many there are.
        // (Opening it no longer pushes the page about, so the title stays where it is.)
        if (seasonsOpen) {
            SeasonList(
                seasons = seasons,
                shown = shownSeason,
                currentFocus = currentSeasonFocus,
                onPick = { number ->
                    pickedSeason = number
                    highlighted = bySeason[number]?.firstOrNull()
                    closeSeasons()
                },
                modifier = Modifier.align(Alignment.CenterStart),
            )
        }
    }
}

/** Every season, with the one showing highlighted; Back closes it. */
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
private fun SeasonList(
    seasons: List<Int>,
    shown: Int,
    currentFocus: FocusRequester,
    onPick: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AppTheme.colors
    val at = seasons.indexOf(shown).coerceAtLeast(0)
    val listState = androidx.compose.foundation.lazy.rememberLazyListState(initialFirstVisibleItemIndex = (at - 3).coerceAtLeast(0))
    Column(
        modifier = modifier
            .fillMaxHeight()
            .width(330.dp)
            .background(colors.groundBottom)
            .padding(start = 48.dp, end = 32.dp, top = 30.dp)
            // Focus stays in the list until a season is chosen or Back closes it.
            .focusProperties { exit = { FocusRequester.Cancel } }
            .focusGroup(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Label(text = "Seasons", style = AppType.headline)
        androidx.compose.foundation.lazy.LazyColumn(
            state = listState,
            verticalArrangement = Arrangement.spacedBy(6.dp),
            contentPadding = PaddingValues(top = 4.dp, bottom = 30.dp, start = 4.dp, end = 4.dp),
        ) {
            items(seasons.size, key = { seasons[it] }) { i ->
                val number = seasons[i]
                WideButton(
                    text = if (number == 0) "Specials" else "Season $number",
                    selected = number == shown,
                    modifier = if (number == shown) Modifier.focusRequester(currentFocus) else Modifier,
                ) { onPick(number) }
            }
        }
    }
}

@Composable
private fun EpisodeCard(
    episode: Episode,
    tmdb: TmdbEpisode?,
    seriesName: String? = null,
    fallbackImage: String?,
    fraction: Float,
    onFocus: () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AppTheme.colors
    val watched = episode.url in LocalWatched.current
    // Highlighting an episode brings the whole card into view, its name and details under the picture too,
    // not just the picture (which left the details below the bottom of the screen).
    val wholeCard = remember { androidx.compose.foundation.relocation.BringIntoViewRequester() }
    Column(
        modifier = Modifier
            .width(220.dp)
            .bringIntoViewRequester(wholeCard),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        FocusSurface(
            onClick = onClick,
            modifier = modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f),
            shape = RoundedCornerShape(8.dp),
            container = colors.card,
            outlined = false,
        ) { focused ->
            LaunchedEffect(focused) {
                if (focused) {
                    onFocus()
                    // After the picture's own scroll into view has had its frame.
                    withFrameNanos { }
                    runCatching { wholeCard.bringIntoView() }
                }
            }
            val image = tmdb?.still ?: fallbackImage
            if (image != null) {
                AsyncImage(model = image, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
            if (tmdb?.still == null) {
                // No still for this episode: the show's artwork, darkened, with the episode number on it.
                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f)))
                Label(text = "E${episode.number}", style = AppType.display.copy(fontSize = 30.sp), modifier = Modifier.align(Alignment.Center))
            }
            if (focused) {
                Box(
                    Modifier
                        .align(Alignment.Center)
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.55f)),
                ) { PlayGlyph(Color.White, Modifier.align(Alignment.Center).size(16.dp)) }
            }
            if (watched) WatchedTick(Modifier.align(Alignment.TopEnd))
            if (fraction > 0f && !watched) {
                Box(
                    Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .height(4.dp)
                        .background(Color.White.copy(alpha = 0.3f)),
                ) { Box(Modifier.fillMaxHeight().fillMaxWidth(fraction.coerceIn(0f, 1f)).background(colors.accent)) }
            }
        }
        val name = ownEpisodeName(episode.title, seriesName) ?: tmdb?.name ?: episode.title
        Label(text = "${episode.number}. $name", style = AppType.title, maxLines = 1)
        // How long the file that plays actually runs, where the playlist says; TMDB's figure otherwise.
        val minutes = episode.durationSecs?.takeIf { it > 0 }?.let { it / 60 } ?: tmdb?.runtimeMinutes
        val meta = listOfNotNull(minutes?.let { "$it min" }, tmdb?.airDate?.take(4)).joinToString(" · ")
        if (meta.isNotEmpty()) Label(text = meta, style = AppType.caption, color = colors.textDim)
        (tmdb?.overview ?: episode.plot)?.let { Label(text = it, style = AppType.caption, color = colors.textDim, maxLines = 2) }
    }
}

@Composable
private fun WideButton(
    text: String,
    modifier: Modifier = Modifier,
    chevron: Boolean = false,
    selected: Boolean = false,
    onClick: () -> Unit,
) {
    val colors = AppTheme.colors
    FocusSurface(
        onClick = onClick,
        modifier = modifier.fillMaxWidth().height(38.dp),
        container = if (selected) colors.glassStrong else colors.card,
        focusedContainer = colors.accent,
        outlined = false,
        focusScale = 1.03f,
    ) { focused ->
        val ink = if (focused) colors.onAccent else colors.text
        Label(
            text = text,
            style = AppType.title,
            color = ink,
            modifier = Modifier.align(if (chevron) Alignment.CenterStart else Alignment.Center).padding(horizontal = 16.dp),
        )
        if (chevron) ChevronGlyph(ink, Modifier.align(Alignment.CenterEnd).padding(end = 14.dp).size(12.dp))
    }
}

@Composable
private fun Badge(text: String) {
    val colors = AppTheme.colors
    Label(
        text = text,
        style = AppType.caption.copy(fontSize = 11.sp, letterSpacing = 0.8.sp),
        color = colors.text,
        modifier = Modifier
            .border(1.dp, colors.text.copy(alpha = 0.7f), RoundedCornerShape(4.dp))
            .background(Color.Black.copy(alpha = 0.35f), RoundedCornerShape(4.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp),
    )
}

@Composable
private fun PlayGlyph(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val path = Path().apply {
            moveTo(size.width * 0.15f, 0f)
            lineTo(size.width, size.height / 2)
            lineTo(size.width * 0.15f, size.height)
            close()
        }
        drawPath(path, tint)
    }
}

@Composable
private fun ChevronGlyph(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val stroke = w * 0.16f
        drawLine(tint, Offset(w * 0.1f, h * 0.3f), Offset(w * 0.5f, h * 0.72f), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(tint, Offset(w * 0.5f, h * 0.72f), Offset(w * 0.9f, h * 0.3f), strokeWidth = stroke, cap = StrokeCap.Round)
    }
}


/** Every episode of [series] in order, as the player plays them (so it can carry on into the next). */
fun episodeQueue(series: app.tvplayer.data.db.VodRow, episodes: List<app.tvplayer.data.Episode>): List<VodItem> =
    episodes.map { episode ->
        VodItem(
            url = episode.url,
            title = "${series.name} · S${episode.season} E${episode.number}",
            poster = series.logo,
            userAgent = series.userAgent,
            referrer = series.referrer,
            episodeName = ownEpisodeName(episode.title, series.name),
        )
    }

/**
 * An episode's own name from the playlist ("From - S01E02 - The Way Things Are Now" → "The Way Things
 * Are Now"), or null when it only says which episode it is ("Episode 2", "S01E02", the series' name).
 */
internal fun ownEpisodeName(title: String?, seriesName: String?): String? {
    var t = title?.trim().orEmpty()
    if (t.isEmpty()) return null
    if (seriesName != null && seriesName.isNotBlank()) {
        t = t.replace(seriesName.trim(), "", ignoreCase = true)
        val tidy = app.tvplayer.core.vod.VodVersions.title(seriesName).trim()
        if (tidy.length > 1) t = t.replace(Regex("(?i)^\\s*" + Regex.escape(tidy) + "(?=\\W|$)"), "")
    }
    t = t.replace(Regex("(?i)\\bS\\d{1,2}\\s*E\\d{1,3}\\b|\\b\\d{1,2}x\\d{1,3}\\b"), " ")
        .replace(Regex("(?i)^[\\s\\-–:|.]*(?:(?:episode|ep)\\s*\\d{1,3}|\\d{1,3})(?=[\\s\\-–:|.]|$)"), "")
        // What's left between the parts taken out ("From -  - The Way…").
        .replace(Regex("^[\\s\\-–:|.]+"), "")
        .trim(' ', '-', '–', ':', '|', '.')
    return t.takeIf { it.any(Char::isLetter) && !Regex("(?i)^(episode|ep)\\s*\\d+$").matches(it) }
}
