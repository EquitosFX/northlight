package app.tvplayer.ui.vod

import app.tvplayer.ui.components.ButtonStyle
import app.tvplayer.ui.components.AppButton
import app.tvplayer.ui.components.LocalWatched
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.platform.LocalContext
import app.tvplayer.core.mylist.WatchItem
import app.tvplayer.data.MyListRepository
import app.tvplayer.ui.components.EntryPoint
import app.tvplayer.ui.components.attempt
import app.tvplayer.ui.components.fadeIntoBackground
import app.tvplayer.ui.components.PageBack
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import kotlinx.coroutines.launch
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import app.tvplayer.data.ChannelsRepository
import app.tvplayer.core.tmdb.TmdbPerson
import app.tvplayer.data.MetadataRepository
import app.tvplayer.data.peopleList
import app.tvplayer.ui.person.PeopleRow
import app.tvplayer.data.db.MetadataEntity
import app.tvplayer.data.db.ProgressEntity
import app.tvplayer.data.db.VodRow
import app.tvplayer.player.VodItem
import app.tvplayer.ui.components.FocusSurface
import app.tvplayer.ui.components.Label
import app.tvplayer.ui.components.LocalAutoFocus
import app.tvplayer.ui.theme.AppTheme
import app.tvplayer.ui.theme.AppType
import coil.compose.AsyncImage

/** A film's page: backdrop, details from TMDB when available, and Play or Resume. */
@Composable
internal fun FilmPane(
    film: VodRow,
    channels: ChannelsRepository,
    metadata: MetadataRepository,
    onPlay: (VodItem, List<VodItem>) -> Unit,
    onPerson: (TmdbPerson) -> Unit,
    onBack: () -> Unit,
    myList: MyListRepository? = null,
    /** Opens one of the "Films like" titles. */
    onOpenTitle: (VodRow) -> Unit = {},
    /** A copy was really another film: the page to show now, the copy as it was, and what stands in its place in lists. */
    onMoved: (VodRow, VodRow, VodRow) -> Unit = { _, _, _ -> },
) {
    val colors = AppTheme.colors
    val context = LocalContext.current
    var matching by remember(film.id) { mutableStateOf(false) }
    var wrong by remember(film.id) { mutableStateOf(false) }
    var rematched by remember(film.id) { mutableStateOf<MetadataEntity?>(null) }
    // (Looked up as its poster was highlighted, usually: there from the first moment.)
    val looked by produceState<MetadataEntity?>(initialValue = metadata.peek(film.name, film.kind), film.id) { value = metadata.lookup(film.name, film.kind) }
    // Chosen by the viewer (Wrong details?) over what was looked up.
    val info = rematched ?: looked
    val trailer = rememberTrailer(metadata, info, isSeries = false)
    val watchKey = "movie|${film.name.trim().lowercase()}"
    val watchlist by (myList?.watchlist ?: kotlinx.coroutines.flow.MutableStateFlow(emptyList())).collectAsStateWithLifecycle()
    val saved = watchlist.any { it.key == watchKey }
    // Every version of this film (qualities, languages, providers), best first: English (or with no language
    // marked) before other languages, then the best picture: what each version was seen playing at, where it has
    // played, before what its name says. On a box that can't show 4K, those copies go last in their language.
    fun bestFirst(list: List<VodRow>, tallest: Int) = app.tvplayer.core.vod.RealQuality.order(
        list,
        { app.tvplayer.data.SeenQuality.heightOf(context, it.url) },
        { app.tvplayer.core.vod.VodVersions.quality(it.name) },
        most = tallest,
        group = { if (app.tvplayer.core.vod.VodVersions.english(it.name) == 0) 1 else 0 },
    )
    val versions by produceState(initialValue = bestFirst(channels.versionsKnown(film).ifEmpty { listOf(film) }, TallestPicture.known), film.id) {
        val tallest = TallestPicture.find(context)
        value = bestFirst(attempt { channels.versionsOf(film) }.getOrDefault(listOf(film)).ifEmpty { listOf(film) }, tallest)
    }
    // Part-watched in any version: the latest, which is also the version Resume plays.
    val progress by produceState<ProgressEntity?>(initialValue = versions.mapNotNull { channels.knownPlace(it.url) }.maxByOrNull { it.updatedAt }, versions) {
        value = versions.mapNotNull { channels.progressFor(it.url) }.maxByOrNull { it.updatedAt }
    }
    val versionPrefs = remember { context.getSharedPreferences("film_versions", android.content.Context.MODE_PRIVATE) }
    val versionKey = remember(film.id) { app.tvplayer.core.vod.VodVersions.key(film.name) }
    var picked by remember(film.id) { mutableStateOf(versionPrefs.getString(versionKey, null)) }
    var choosingVersion by remember(film.id) { mutableStateOf(false) }
    // The version that plays: the one chosen here (remembered), else the one part-watched, else the best.
    val chosen = versions.firstOrNull { it.url == picked } ?: versions.firstOrNull { it.url == progress?.url } ?: versions.first()
    // Its server made ready while the page is read, so Play starts sooner.
    LaunchedEffect(chosen.url) { app.tvplayer.player.ConnectAhead.ready(chosen.url) }
    val firstButton = remember { FocusRequester() }
    EntryPoint(firstButton)
    val autoFocus = LocalAutoFocus.current

    PageBack { onBack() }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        if (autoFocus()) runCatching { firstButton.requestFocus() }
    }

    val details = info
    // IMDb, Rotten Tomatoes and Metacritic, when an OMDb key is saved.
    val ratings by produceState<app.tvplayer.core.extras.Ratings?>(initialValue = null, info?.tmdbId) { value = metadata.ratings(info, isSeries = false) }
    val shownName = app.tvplayer.ui.components.Names.shown(film.name)
    val title = details?.title ?: shownName.title
    fun itemFor(version: VodRow) = VodItem(
        version.url, title, details?.poster ?: film.logo, version.userAgent, version.referrer,
        versionLabel = versionLabel(version, versions),
    )
    // If the chosen version won't play, the others are tried in turn, best first.
    val item = itemFor(chosen).copy(alternatives = versions.filter { it.id != chosen.id }.map(::itemFor))
    fun play(which: VodItem) {
        // The player and Continue watching know it only by its title: these are its details, not a remake's.
        details?.let { metadata.playedAs(title, it) }
        onPlay(which, listOf(which))
    }
    val resumeMinutes = progress?.takeIf { it.url == chosen.url }?.positionMs?.takeIf { it > 30_000 }?.let { it / 60_000 }

    Box(modifier = Modifier.fillMaxSize()) {
        val backdrop = details?.backdrop
        if (backdrop != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .fillMaxWidth(0.68f)
                    .fillMaxHeight()
                    .fadeIntoBackground(solidFrom = 0.4f, solidUntil = 0.55f),
            ) {
                AsyncImage(
                    model = backdrop,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        // The Christmas theme's fairy lights along the top, as on every page.
        if (app.tvplayer.ui.theme.LocalFestive.current.on) {
            app.tvplayer.ui.theme.FairyLights(Modifier.align(Alignment.TopCenter).fillMaxWidth().height(34.dp))
        }

        // The page scrolls, so "Films like" can sit below the cast. Back up to the buttons, it returns to
        // the top so the title shows again.
        val pageScroll = androidx.compose.foundation.rememberScrollState()
        val pageScope = androidx.compose.runtime.rememberCoroutineScope()
        app.tvplayer.ui.components.PageColumn(
            modifier = Modifier
                .align(Alignment.TopStart)
                .fillMaxSize()
                .verticalScroll(pageScroll)
                .padding(start = 48.dp, top = 56.dp, bottom = 40.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Label(text = title, style = AppType.display, maxLines = 2, modifier = Modifier.width(470.dp))
            val meta = listOfNotNull(
                shownName.tagLine.takeIf { it.isNotEmpty() },
                (details?.year ?: shownName.year)?.toString(),
                details?.runtimeMinutes?.let { "${it / 60}h ${it % 60}m".removePrefix("0h ") },
                // When it would finish if started now (or resumed), as the Apple TV app shows.
                details?.runtimeMinutes?.takeIf { it > 0 }?.let { minutes ->
                    val left = (minutes - (resumeMinutes ?: 0)).coerceAtLeast(1)
                    "Ends at " + app.tvplayer.ui.components.clockTime(System.currentTimeMillis() + left * 60_000L)
                },
                details?.genres?.takeIf { it.isNotEmpty() },
            ).joinToString(" · ")
            if (meta.isNotEmpty()) Label(text = meta, style = AppType.label, color = colors.accent)
            RatingChips(tmdb = details?.rating, more = ratings)
            details?.overview?.let {
                Label(text = it, style = AppType.body, color = colors.textDim, maxLines = 5, modifier = Modifier.width(470.dp))
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(app.tvplayer.ui.components.Dimens.gap),
                modifier = Modifier
                    .padding(top = 10.dp)
                    // Too many buttons for the width slide along instead of being squashed.
                    .offset(x = (-6).dp)
                            .horizontalScroll(androidx.compose.foundation.rememberScrollState())
                            // Room for the highlighted button to grow without its edges being cut off.
                            .padding(horizontal = 6.dp)
                    .onFocusChanged { if (it.hasFocus && pageScroll.value > 0) pageScope.launch { pageScroll.animateScrollTo(0) } },
            ) {
                AppButton(
                    text = if (resumeMinutes != null) "Resume from $resumeMinutes min" else "Play",
                    style = ButtonStyle.PRIMARY,
                    modifier = Modifier.focusRequester(firstButton),
                ) { play(item) }
                if (resumeMinutes != null) {
                    AppButton(text = "Start over") { play(item.copy(fromStart = true)) }
                }
                if (myList != null) {
                    AppButton(text = if (saved) "✓ In My list" else "+ My list") {
                        myList.toggleWatch(WatchItem("movie", film.name, info?.poster ?: film.logo, film.url, System.currentTimeMillis()))
                    }
                }
                if (trailer != null) {
                    val playTrailer = LocalPlayTrailer.current
                    val trailerButton = remember { FocusRequester() }
                    val entry = app.tvplayer.ui.components.LocalEntryFocus.current
                    AppButton(text = "Trailer", modifier = Modifier.focusRequester(trailerButton)) {
                        playTrailer?.invoke(trailer) { refocus(entry, trailerButton) } ?: openTrailer(context, trailer)
                    }
                }
                // Other qualities or languages of this film: which plays, and a list to choose another.
                if (versions.size > 1) {
                    AppButton(text = "Version: " + versionLabel(chosen, versions) + " ▾") { choosingVersion = true }
                }
                val watched = LocalWatched.current
                val seen = film.url in watched
                AppButton(text = if (seen) "✓ Watched" else "Mark as watched") { watched.mark(film.url, !seen) }
                AppButton(text = "Wrong film?") { wrong = true }
            }
            // Down from the buttons reaches the director and cast; selecting one shows their other titles.
            // The row runs to the screen edge and scrolls, so no name is cut short.
            details?.let { PeopleRow(people = it.peopleList(), onPerson = onPerson, modifier = Modifier.fillMaxWidth()) }
            // Further down: films like this one, from the playlists.
            LikeThisRow(row = film, title = title, metadata = metadata, onOpen = onOpenTitle, modifier = Modifier.padding(top = 12.dp))
        }
    }
    val fixes = channels.fixes
    if (wrong && fixes != null) {
        WrongFilmDialog(
            title = title,
            current = info?.tmdbId,
            versions = versions,
            chosen = chosen,
            fixes = fixes,
            metadata = metadata,
            onWrongDetails = { wrong = false; matching = true },
            onMoved = { was, now, open ->
                wrong = false
                val left = versions.firstOrNull { it.id != was.id }
                onMoved(if (open || left == null) now else left, was, left ?: now)
            },
            onDismiss = { wrong = false },
        )
    }
    if (matching) {
        TitleMatchPicker(
            name = film.name,
            kind = film.kind,
            current = info?.tmdbId,
            metadata = metadata,
            onChosen = { found ->
                if (found != null) rematched = found
                matching = false
            },
            onDismiss = { matching = false },
        )
    }
    if (choosingVersion) {
        VersionPicker(
            versions = versions,
            chosen = chosen,
            onChoose = { version ->
                picked = version.url
                // Remembered for this film; choosing the best again goes back to automatic.
                if (version.id == versions.first().id) versionPrefs.edit().remove(versionKey).apply() else versionPrefs.edit().putString(versionKey, version.url).apply()
                choosingVersion = false
            },
            onDismiss = { choosingVersion = false },
        )
    }
}

