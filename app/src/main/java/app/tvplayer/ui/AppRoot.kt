@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package app.tvplayer.ui

import app.tvplayer.ui.vod.episodeQueue
import app.tvplayer.ui.components.paintedFade
import androidx.compose.ui.graphics.CompositingStrategy
import app.tvplayer.data.SubtitleLook
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.key
import app.tvplayer.ui.components.LocalPosterLookup
import app.tvplayer.core.seasonal.Christmas
import app.tvplayer.ui.components.NewEpisodeMarks
import app.tvplayer.ui.components.LocalNewEpisodes
import app.tvplayer.data.NewEpisodes
import app.tvplayer.data.AiringToday
import app.tvplayer.ui.components.WatchedMarks
import app.tvplayer.ui.components.LocalWatched
import androidx.compose.runtime.SideEffect
import app.tvplayer.ui.theme.snows
import app.tvplayer.ui.theme.Snowfall
import app.tvplayer.ui.components.clockTime
import app.tvplayer.data.db.ProgrammeEntity
import app.tvplayer.ui.sport.SportScreen
import app.tvplayer.ui.mylist.MyListScreen
import app.tvplayer.core.mylist.Reminders
import app.tvplayer.core.mylist.Reminder
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import app.tvplayer.ui.movienight.MovieNightState
import app.tvplayer.ui.movienight.MovieNightScreen
import androidx.compose.foundation.layout.width
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import kotlinx.coroutines.delay
import app.tvplayer.data.ChannelsRepository
import androidx.compose.ui.unit.IntOffset
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import app.tvplayer.ui.components.LocalEntryFocus
import app.tvplayer.ui.components.EntryFocus
import androidx.compose.foundation.focusGroup
import app.tvplayer.ui.components.LocalHoldFocus
import androidx.compose.ui.focus.focusProperties
import androidx.compose.foundation.focusable
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import app.tvplayer.ui.components.LocalAutoFocus
import app.tvplayer.ui.components.Sidebar
import app.tvplayer.ui.components.SidebarPeek
import app.tvplayer.ui.components.SidebarPictureHeight
import app.tvplayer.ui.components.SidebarPictureSide
import app.tvplayer.ui.components.SidebarPictureTop
import app.tvplayer.ui.components.SidebarPictureWidth
import app.tvplayer.ui.components.SidebarSections
import app.tvplayer.ui.components.SidebarWidth
import kotlinx.coroutines.launch
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.zIndex
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.tvplayer.AppContainer
import app.tvplayer.R
import app.tvplayer.player.LivePlayerController
import app.tvplayer.player.PlayerHost
import app.tvplayer.player.PlayerMode
import app.tvplayer.player.VodItem
import app.tvplayer.data.db.ChannelEntity
import app.tvplayer.ui.search.SearchScreen
import app.tvplayer.ui.person.PersonScreen
import app.tvplayer.core.tmdb.TmdbPerson
import app.tvplayer.data.db.VodRow
import app.tvplayer.data.db.MetadataEntity
import app.tvplayer.ui.vod.VodBrowseState
import app.tvplayer.ui.vod.VodScreen
import app.tvplayer.ui.components.Dest
import app.tvplayer.ui.components.Label
import app.tvplayer.ui.guide.GuideScreen
import app.tvplayer.core.live.LineupChannel
import app.tvplayer.ui.home.HomeHero
import app.tvplayer.ui.home.HomeRail
import app.tvplayer.ui.home.HomeScreen
import app.tvplayer.ui.home.RecentsScreen
import app.tvplayer.ui.home.Tile
import app.tvplayer.ui.settings.SettingsScreen
import app.tvplayer.ui.theme.AppTheme
import app.tvplayer.ui.theme.AppType
import app.tvplayer.ui.theme.ThemeId

// Stand-in tile colours behind channel logos.
private val tileColors = listOf(0xFF2F7D50, 0xFF3E5C8A, 0xFF8A4B2E, 0xFF5A3B78, 0xFF2E6F78, 0xFF4B5D67)

private fun tileColor(seed: String): Long = tileColors[(seed.hashCode() and 0x7fffffff) % tileColors.size]

/** "Name · S1 E2" at the end of a saved title marks an episode. */
private val EPISODE_SUFFIX = Regex(""" · S\d+ E\d+""")

/** The section a "Start on" setting opens; null for "home" (and when it isn't known), which leaves it as it is. */
private fun startSection(setting: String?): Dest? = when (setting) {
    "guide" -> Dest.GUIDE
    "films" -> Dest.FILMS
    "series" -> Dest.SERIES
    // (Its picture fills the screen; Home is behind it.)
    "last" -> Dest.HOME
    else -> null
}

/** What Films or Series was showing, to put back as it was. */
private class TitleShown(state: VodBrowseState) {
    private val series = state.series
    private val film = state.film
    private val trail = state.trail.toList()
    private val returnTo = state.returnTo

    fun putBack(state: VodBrowseState) {
        state.series = series
        state.film = film
        state.trail.clear()
        state.trail.addAll(trail)
        state.returnTo = returnTo
    }
}

/** An actor's page a title was opened from, and the page that was under it: Back from the title returns there. */
private class PersonLeft(val person: TmdbPerson, val dest: Dest, val films: TitleShown, val series: TitleShown)

/** How many times (20 a second) a page chosen from the menu is tried while it loads. */
private const val ENTER_TRIES = 200

private const val SPLASH_WINDOW_MILLIS = 3_000L

/** The app shell: themed background, side panel, the open section, and the video when something is playing. */
@Composable
fun AppRoot(
    themeId: ThemeId,
    onThemeChange: (ThemeId) -> Unit,
    container: AppContainer,
    /** The section the app opens on. Always Home in the app; the screenshot test opens others. */
    startAt: Dest = Dest.HOME,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val controller = remember {
        // The player is only ever driven from the main thread.
        val mainScope = kotlinx.coroutines.CoroutineScope(scope.coroutineContext + Dispatchers.Main.immediate)
        LivePlayerController(context.applicationContext, container.http, container.channels, container.settings, mainScope).also { player ->
            // (However it was chosen: from its page, or by Up next and Next episode in the player.)
            player.onStarted = { item -> container.watched.record(item.title, item.url) }
            player.onFinished = { item -> container.watched.finished(item.url) }
            // Paused or stopped: the viewer's other boxes can pick it up from there.
            player.onPlaceLeft = { item, at -> container.sync.placeLeft(item.url, at) }
            player.onWatchTime = { item, millis -> container.watched.addWatchTime(item.title, millis) }
        }
    }
    DisposableEffect(controller) { onDispose { controller.release() } }
    // Home as it was last time, to show at once while the real thing is read.
    val last = remember { container.lastHome() }
    // The first screen drawn. With Home remembered, reading the playlists and channels waits until then:
    // starting them any sooner only made the box slower to draw it.
    val opened = remember { kotlinx.coroutines.CompletableDeferred<Unit>().also { if (last == null) it.complete(Unit) } }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        withFrameNanos { }
        opened.complete(Unit)
    }
    val firstView = androidx.compose.ui.platform.LocalView.current
    DisposableEffect(Unit) {
        app.tvplayer.ui.components.Timing.firstScreen(firstView)
        onDispose { }
    }
    // The player and the box's decoders are made ready once the first screens are up, so the first channel
    // doesn't wait for them (and nor did the first screen).
    LaunchedEffect(controller) {
        delay(1_200)
        app.tvplayer.ui.components.Quiet.await(8_000)
        controller.warm()
    }

    // How many times Skyfall has been come back to (from another app, the Home button, or the TV being off):
    // what's checked "each time Skyfall opens" is checked then too.
    var returns by remember { mutableIntStateOf(0) }

    // Let go of the stream when the app goes into the background, and pick it up again on return.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, controller) {
        var left = false
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> {
                    left = true
                    app.tvplayer.ui.components.Quiet.showing = false
                    controller.onStop()
                }
                Lifecycle.Event.ON_START -> {
                    app.tvplayer.ui.components.Quiet.showing = true
                    if (left) {
                        left = false
                        app.tvplayer.ui.components.Quiet.backAt = android.os.SystemClock.uptimeMillis()
                        returns++
                    }
                    controller.onStart()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Documentaries' rows are worked out in the background once the box is quiet (and looked at again now
    // and then, say after a playlist reload), so the section is full the moment it's opened.
    LaunchedEffect(Unit) {
        delay(6_000)
        while (true) {
            app.tvplayer.ui.components.Quiet.await()
            app.tvplayer.ui.vod.warmDocumentaries(container.channels, container.metadata)
            // The Holiday Collection too, while it's in season.
            if (Christmas.inSeason(java.time.LocalDate.now())) {
                app.tvplayer.ui.vod.warmDocumentaries(container.channels, container.metadata, app.tvplayer.core.tmdb.Shelves.CHRISTMAS)
            }
            delay(15 * 60_000L)
        }
    }

    // A tile held on Home or Recents, whose quick actions are showing.
    var heldTile by remember { mutableStateOf<Tile?>(null) }

    // The Christmas splash: only when Skyfall has just opened in the Christmas theme, once.
    var christmasSplash by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(themeId) {
        if (christmasSplash != null) return@LaunchedEffect
        val justOpened = android.os.SystemClock.uptimeMillis() - app.tvplayer.ui.components.Timing.activityCreatedAt < SPLASH_WINDOW_MILLIS
        if (themeId.snows && justOpened) {
            christmasSplash = true
            return@LaunchedEffect
        }
        delay(SPLASH_WINDOW_MILLIS)
        if (christmasSplash == null) christmasSplash = false
    }

    // Sync with the viewer's other boxes (Settings › Backup) while Skyfall is on screen.
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            // (Once the first screen is up: it opens a port and reads the database.)
            opened.await()
            delay(2_000)
            container.sync.run()
        }
    }

    // A trailer playing inside Skyfall (full screen, over everything), and what to do when it closes.
    var trailerId by remember { mutableStateOf<String?>(null) }
    var afterTrailer by remember { mutableStateOf<(() -> Unit)?>(null) }
    // Where the TV guide was, and what it has read, kept while Skyfall is open.
    val guideMemory = remember { app.tvplayer.ui.guide.GuideMemory() }
    // Where Settings › Appearance › Start on opens Skyfall (null: Home, or nothing to do because Skyfall is
    // already open and only its screen was made again). Android clearing Skyfall from memory keeps what the
    // screen had saved, so that alone can't say whether this is a fresh start: the container can.
    var startHandled by rememberSaveable { mutableStateOf(false) }
    val startNow = remember { startAt == Dest.HOME && !(startHandled && container.startHandled) }
    // As last known, without waiting for the setting: the first screen drawn is the right one.
    val startKnown = remember { if (startNow) container.settings.lastStart else null }
    var dest by rememberSaveable { mutableStateOf(startAt) }
    remember {
        startSection(startKnown)?.let { dest = it }
        true
    }
    var mode by remember { mutableStateOf(PlayerMode.NONE) }
    var backHeld by remember { mutableStateOf(false) }

    var voiceToken by remember { mutableIntStateOf(0) }
    // The search in progress, kept while one of its results is open.
    val searchMemory = remember { app.tvplayer.ui.search.SearchMemory() }
    // Search starts blank each time it's opened. Only coming back from a film or series opened from its
    // results keeps the search as it was (with that result highlighted).
    val lastDest = remember { arrayOfNulls<Dest>(1) }
    if (lastDest[0] != dest) {
        val backFromResult = (lastDest[0] == Dest.FILMS || lastDest[0] == Dest.SERIES) && searchMemory.opened != null
        if (dest == Dest.SEARCH && !backFromResult) {
            searchMemory.query = ""
            searchMemory.opened = null
        } else if (dest != Dest.SEARCH && dest != Dest.FILMS && dest != Dest.SERIES) {
            searchMemory.opened = null
        }
        lastDest[0] = dest
    }
    // The guide's category, kept while Skyfall is open.

    // The catch-up programme being got ready. Its address can take a minute to come the first time, so it's
    // given up on if something else is chosen meanwhile: it used to open over whatever that was.
    val catchupComing = remember { arrayOfNulls<kotlinx.coroutines.Job>(1) }
    fun giveUpCatchup() {
        catchupComing[0]?.cancel()
        catchupComing[0] = null
    }

    fun play(channelId: Long?, list: String? = null) {
        giveUpCatchup()
        controller.open(channelId, list = list)
        mode = PlayerMode.FULL
    }

    fun playKey(key: String, list: String? = null) {
        giveUpCatchup()
        controller.open(null, key, list)
        mode = PlayerMode.FULL
    }

    // A short message shown at the bottom of the screen, such as why catch-up didn't start.
    var notice by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(notice) {
        val shown = notice ?: return@LaunchedEffect
        // Long enough to read: about a fifth of a second a word, at least 4 seconds and at most 12.
        delay((2_500L + shown.split(' ').size * 220L).coerceIn(4_000L, 12_000L))
        notice = null
    }

    // Guides, playlists, warm-up, update and subscription checks, all in the background.
    BackgroundWork(container = container, guideMemory = guideMemory, returns = returns, onNotice = { notice = it })

    // Reminders: set from the guide and Sport, listed in My list, popping up as the programme starts.
    val reminders by container.myList.reminders.collectAsStateWithLifecycle()
    val reminderIds = remember(reminders) { reminders.map { it.id }.toSet() }
    val deadChannels by container.channelCheck.dead.collectAsStateWithLifecycle()
    val backupPlayerOn by container.settings.backupPlayer.collectAsStateWithLifecycle(initialValue = true)
    val smoothResizingOn by container.settings.smoothResizing.collectAsStateWithLifecycle(initialValue = false)
    val matchFrameRateOn by container.settings.matchFrameRate.collectAsStateWithLifecycle(initialValue = false)
    val subtitleLook by container.settings.subtitleLook.collectAsStateWithLifecycle(initialValue = SubtitleLook())
    fun setReminder(reminder: Reminder) {
        val set = container.myList.toggleReminder(reminder)
        notice = if (set) {
            "Reminder set: ${reminder.title}, ${clockTime(reminder.start)} on ${reminder.channelName}"
        } else {
            "Reminder cancelled: ${reminder.title}"
        }
    }
    fun toggleReminder(channel: LineupChannel, programme: ProgrammeEntity) = setReminder(
        Reminder(channel.key, channel.name, channel.logo, programme.title, programme.start, programme.stop, programme.description),
    )
    var dueReminder by remember { mutableStateOf<Reminder?>(null) }
    val announced = remember { HashSet<String>() }
    LaunchedEffect(Unit) {
        while (true) {
            if (dueReminder == null) {
                val due = Reminders.due(container.myList.reminders.value, System.currentTimeMillis()).firstOrNull { it.id !in announced }
                if (due != null) {
                    announced += due.id
                    dueReminder = due
                }
            }
            delay(10_000)
        }
    }

    /** The series an episode belongs to: from the series page it was played from, else by its show's name. */
    suspend fun seriesOf(item: VodItem): app.tvplayer.data.db.VodRow? {
        if (item.catchup || !EPISODE_SUFFIX.containsMatchIn(item.title)) return null
        container.seriesLinks.seriesFor(item.url)?.let { id -> container.channels.vodRow(id) }?.let { return it }
        return container.channels.findTitle("series", item.title.substringBefore(" · ").trim(), "")
    }

    fun playVod(item: VodItem, episodes: List<VodItem> = listOf(item), startAt: Long? = null) {
        giveUpCatchup()
        controller.playVod(item, episodes, startAt)
        mode = PlayerMode.FULL
        // An episode started on its own (Continue watching, Recents, the Shield's home screen): find
        // the rest of its series while it plays, so Next episode and Up next carry on into it.
        if (episodes.size <= 1 && EPISODE_SUFFIX.containsMatchIn(item.title) && !item.catchup) {
            scope.launch {
                runCatching {
                    val series = seriesOf(item) ?: return@runCatching
                    val all = episodeQueue(series, container.playlists.seriesDetails(series).episodes)
                    if (all.any { it.url == item.url }) controller.carryOnWith(all)
                }
            }
        }
    }

    // Catch-up carries on: the channel being watched from catch-up, and what follows each programme.
    var catchupChannel by remember { mutableStateOf<app.tvplayer.core.live.LineupChannel?>(null) }

    /** A programme already shown (or on now) from its beginning, from the channel's catch-up. */
    fun openCatchup(channel: LineupChannel, programme: ProgrammeEntity) {
        giveUpCatchup()
        controller.catchupAsked()
        catchupComing[0] = scope.launch {
            try {
                val shift = container.settings.catchupOffsetMinutes.first()
                // The copy of the channel playing now goes first: it's the one known to work.
                val playing = controller.playingRow?.id?.takeIf { controller.current?.key == channel.key }
                val item = container.playlists.catchupItem(channel, programme, shift, preferId = playing)
                // The player must be driven from the main thread.
                withContext(Dispatchers.Main) {
                    catchupComing[0] = null
                    catchupChannel = channel
                    playVod(item)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                notice = container.playlists.explainError(e)
            }
        }
    }

    // Kept here so Films and Series reopen where the viewer left them after watching something.
    val filmsState = remember { VodBrowseState() }
    val seriesState = remember { VodBrowseState() }
    val documentariesState = remember { VodBrowseState() }
    val holidayState = remember { VodBrowseState() }
    LaunchedEffect(controller) {
        controller.catchupNext = next@{ finished ->
            val plan = finished.catchupPlan ?: return@next
            val channel = catchupChannel ?: throw IllegalStateException("no channel")
            val now = System.currentTimeMillis()
            val following = container.channels.programmes(channel, plan.endMs - 60_000, plan.endMs + 6 * 3_600_000L)
                .filter { it.start >= plan.endMs - 60_000 && it.start > plan.startMs }
                .minByOrNull { it.start }
            withContext(Dispatchers.Main) {
                if (following == null || following.stop > now) {
                    // Caught up with what's on now: back to the channel, live.
                    notice = "Caught up: back to ${channel.name} live."
                    catchupChannel = null
                    play(channel.variantIds.first(), controller.group)
                } else {
                    val shift = container.settings.catchupOffsetMinutes.first()
                    val item = container.playlists.catchupItem(channel, following, shift, preferId = controller.playingRow?.id)
                    notice = "Carrying on with ${following.title}."
                    playVod(item)
                }
            }
        }
    }
    // The Films and Series libraries' rows, read in a quiet moment before either is first opened.
    LaunchedEffect(Unit) {
        delay(2_500)
        app.tvplayer.ui.components.Quiet.await()
        app.tvplayer.ui.vod.readyLibrary(ChannelEntity.KIND_MOVIE, filmsState, container.channels, container.metadata)
        app.tvplayer.ui.components.Quiet.await()
        app.tvplayer.ui.vod.readyLibrary(ChannelEntity.KIND_SERIES, seriesState, container.channels, container.metadata)
    }
    // Rewinding live TV further back than this box has kept carries on into the channel's catch-up.
    // Skips made by hand teach Skip intro and Up next for series no database knows.
    LaunchedEffect(controller) {
        controller.onManualSkip = { item, from, to -> container.intros.learnSkip(item, from, to) }
        controller.onEarlyNext = { item, left, length -> container.intros.learnCredits(item, left, length) }
    }
    LaunchedEffect(controller) {
        controller.rewindIntoCatchup = into@{ channel, at ->
            val programme = container.channels.programmes(channel, at - 6 * 3_600_000L, at + 60_000)
                .lastOrNull { it.start <= at && it.stop > at }
            if (programme == null) {
                withContext(Dispatchers.Main) { notice = "There's no catch-up for that time on ${channel.name}." }
                return@into false
            }
            val item = try {
                val shift = container.settings.catchupOffsetMinutes.first()
                container.playlists.catchupItem(channel, programme, shift, preferId = controller.playingRow?.id)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { notice = container.playlists.explainError(e) }
                return@into false
            }
            withContext(Dispatchers.Main) {
                catchupChannel = channel
                notice = if (at - programme.start < 5_000) "From the start: ${programme.title}." else "Rewound into catch-up: ${programme.title}."
                playVod(item, startAt = at - programme.start)
            }
            true
        }
    }
    // My list opened from a library's button: Back returns there (rather than to the menu).
    var myListFrom by remember { mutableStateOf<Dest?>(null) }
    // Films and Series as a library (rows under a featured title) unless the categories view is chosen.
    val libraryChosen by container.settings.libraryView.collectAsStateWithLifecycle(initialValue = null)
    // The speed test looks at the library even when the categories view is chosen.
    var speedLibrary by remember { mutableStateOf(false) }
    val movieNightState = remember { MovieNightState() }

    // A person's page sits over whatever section opened it; Back returns there.
    var person by remember { mutableStateOf<TmdbPerson?>(null) }
    // The actors' pages gone through to the title that's open, newest last.
    val peopleLeft = remember { ArrayList<PersonLeft>() }

    // Where Home, Recents and My list had got to, for coming back to after something opened from them.
    val homePlaces = remember { app.tvplayer.ui.home.TilePlaces() }
    val recentsPlaces = remember { app.tvplayer.ui.home.TilePlaces() }
    val myListPlaces = remember { app.tvplayer.ui.home.TilePlaces() }

    // An invisible spot in the content that holds focus while one view replaces another.
    val holder = remember { FocusRequester() }
    var holding by remember { mutableStateOf(false) }
    fun holdFocus() {
        holding = true
        runCatching { holder.requestFocus() }
    }

    /**
     * Leaving for another section, whichever way: any page over this one goes, and so do the notes of where
     * Back would have gone.
     */
    fun leavePages() {
        giveUpCatchup()
        person = null
        peopleLeft.clear()
        myListFrom = null
        for (places in listOf(homePlaces, recentsPlaces, myListPlaces)) places.returning = false
        // A film or series page opened from somewhere else (Search, Recents, My list…) isn't where Films or
        // Series should open when chosen from the menu: they open on their own lists again, and Back from
        // there no longer jumps to that other screen.
        for (state in listOf(filmsState, seriesState)) {
            if (state.returnTo != null) {
                state.returnTo = null
                state.trail.clear()
                state.series = null
                state.film = null
            }
        }
    }

    /** Switches section from a button on a screen, keeping focus in the content while the screen changes. */
    fun goTo(section: Dest) {
        holdFocus()
        leavePages()
        dest = section
    }

    fun openTitle(row: VodRow) {
        giveUpCatchup()
        holdFocus()
        person = null
        filmsState.returnTo = null
        seriesState.returnTo = null
        filmsState.trail.clear()
        seriesState.trail.clear()
        when {
            row.kind == ChannelEntity.KIND_SERIES -> {
                // An M3U episode opens its show's episode list.
                seriesState.series = ChannelsRepository.asShow(row)
                dest = Dest.SERIES
            }
            else -> {
                filmsState.film = row
                dest = Dest.FILMS
            }
        }
    }

    /** A title from an actor's page: Back from it returns to the actor, then to what was under that. */
    fun openFromPerson(row: VodRow) {
        val from = person ?: return openTitle(row)
        val under = dest
        val left = PersonLeft(from, under, TitleShown(filmsState), TitleShown(seriesState))
        openTitle(row)
        peopleLeft += left
        // (Any section will do: it has the title's page ask to go back, rather than show its own section.)
        filmsState.returnTo = under
        seriesState.returnTo = under
    }

    /** Back from a title opened somewhere other than its own section: to the actor it was opened from, or to [section]. */
    fun returnTo(section: Dest) {
        val left = peopleLeft.removeLastOrNull()
        if (left == null) {
            goTo(section)
            // On the tile it was opened from.
            when (section) {
                Dest.HOME -> homePlaces.returning = true
                Dest.RECENTS -> recentsPlaces.returning = true
                Dest.MY_LIST -> myListPlaces.returning = true
                else -> Unit
            }
            return
        }
        holdFocus()
        left.films.putBack(filmsState)
        left.series.putBack(seriesState)
        // (Search keeps what was typed: this isn't it being opened afresh.)
        lastDest[0] = left.dest
        dest = left.dest
        person = left.person
    }

    val progress by container.channels.continueWatching.collectAsStateWithLifecycle(initialValue = last?.progress.orEmpty())
    val continueWatching = remember(progress) {
        progress.map { saved ->
            val minutesLeft = ((saved.durationMs - saved.positionMs) / 60_000).coerceAtLeast(1)
            Tile(
                title = app.tvplayer.ui.components.Names.withEpisode(saved.title),
                caption = when {
                    saved.durationMs > 0 -> "$minutesLeft min left"
                    // Left by the episode before it, finished.
                    saved.positionMs == 0L -> "Next episode"
                    else -> "Carry on watching"
                },
                color = tileColor(saved.url),
                progress = if (saved.durationMs > 0) (saved.positionMs.toFloat() / saved.durationMs).coerceIn(0f, 1f) else null,
                logo = saved.poster,
                vod = VodItem(saved.url, saved.title, saved.poster, saved.userAgent, saved.referrer),
            )
        }
    }

    // The side panel is open while the menu or the live picture has focus, and tucks away while browsing content.
    var menuFocused by remember { mutableStateOf(false) }
    // Whether focus is somewhere in the open screen.
    var contentFocused by remember { mutableStateOf(false) }
    var pictureFocused by remember { mutableStateOf(false) }
    var startupPending by remember { mutableStateOf(true) }
    val onMenuSide = menuFocused || pictureFocused
    val sidebarOpen = onMenuSide || startupPending
    val menuFocus = remember { SidebarSections.associateWith { FocusRequester() } }
    val contentFocus = remember { FocusRequester() }
    // Skyfall checks GitHub for a newer build once a day; a dot on Settings says one is ready.
    val updateReady by container.updates.available.collectAsStateWithLifecycle()
    // A newer build found: offered once each time Skyfall opens, until it's installed.
    var updateOffered by remember { mutableStateOf<Int?>(null) }
    var settingsInside by remember { mutableStateOf(false) }
    var settingsStart by remember { mutableStateOf<app.tvplayer.ui.settings.SettingsSection?>(null) }
    val entryFocus = remember { EntryFocus() }
    val autoFocusAllowed = remember { { !(menuFocused || pictureFocused || startupPending) } }
    val onMenuNow = remember { { menuFocused || pictureFocused } }

    // OK or Right on a menu item whose page is still loading: gone into once there's something there to go to,
    // unless something else is pressed first. (The press was lost, and had to be made again.)
    var enterAsked by remember { mutableIntStateOf(0) }
    val enterWanted = remember { booleanArrayOf(false) }
    LaunchedEffect(enterAsked) {
        if (!enterWanted[0]) return@LaunchedEffect
        val into = dest
        // (The page just chosen is in place after this, rather than the one before it.)
        withFrameNanos { }
        withFrameNanos { }
        var tries = 0
        while (tries++ < ENTER_TRIES && enterWanted[0] && dest == into && mode != PlayerMode.FULL && !contentFocused) {
            runCatching { contentFocus.requestFocus() }
            delay(50)
        }
        enterWanted[0] = false
    }

    fun focusMenu() {
        enterWanted[0] = false
        scope.launch {
            withFrameNanos { }
            runCatching { menuFocus.getValue(if (dest in SidebarSections) dest else Dest.HOME).requestFocus() }
        }
    }

    // How long Skyfall took to open, from the system starting it to its first screen drawn.
    LaunchedEffect(Unit) {
        withFrameNanos { }
        // From the process starting, unless it was started earlier for something else (an update being
        // installed, a reminder): then from the screen being opened.
        val process = android.os.Process.getStartUptimeMillis()
        val opened = app.tvplayer.ui.components.Timing.activityCreatedAt
        val from = if (opened > 0 && opened - process > 3_000) opened else process
        app.tvplayer.ui.components.Timing.record("Start-up", android.os.SystemClock.uptimeMillis() - from)
    }
    // The app opens with the menu focused on Home, or where Settings › Appearance › Start on says:
    // the TV guide, Films or Series, or the last channel playing. (Only when Skyfall starts, not each
    // time the screen is rebuilt.)
    LaunchedEffect(Unit) {
        withFrameNanos { }
        if (startNow) {
            startHandled = true
            container.startHandled = true
            val start = runCatching { container.settings.startScreen.first() }.getOrDefault("home")
            // (Already open there, unless the setting wasn't known, or has changed.)
            if (start != startKnown) (startSection(start) ?: Dest.HOME.takeIf { startKnown != null })?.let { dest = it }
            if (start == "last") container.settings.lastChannel.first()?.let { key -> playKey(key) }
        }
        val opening = if (dest in SidebarSections) dest else Dest.HOME
        // Back on the main thread (reading the settings may have finished on another): only it can move focus.
        withContext(Dispatchers.Main) {
            runCatching { menuFocus.getValue(opening).requestFocus() }
            // Whether or not the menu took focus, start-up is over: the panel follows focus from here on.
            withFrameNanos { }
            startupPending = false
        }
    }
    LaunchedEffect(menuFocused) { if (menuFocused) startupPending = false }
    // Leaving full-screen live TV puts the picture in the side panel and focus on the menu.
    LaunchedEffect(mode) {
        // Focus can't be on the menu or picture while they're not on screen.
        if (mode == PlayerMode.FULL) menuFocused = false
        if (mode != PlayerMode.MINI) pictureFocused = false
        if (mode == PlayerMode.MINI) {
            if (controller.vod == null && controller.current != null) {
                // Back from live TV: straight into the TV guide, on the channel playing and what's on now.
                // (The guide puts focus there itself once it has read its channels; the menu if it can't.)
                person = null
                guideMemory.loaded = false
                dest = Dest.GUIDE
                // However long the guide takes to read its channels (a big playlist on a slow box), then
                // a moment more for it to put focus on the channel.
                var frames = 0
                var afterLoaded = 0
                while (frames++ < 1_200 && afterLoaded <= 90) {
                    withFrameNanos { }
                    if (contentFocused || menuFocused) return@LaunchedEffect
                    if (guideMemory.loaded) afterLoaded++
                }
            }
            focusMenu()
        }
    }

    // From the menu, Back goes Home, then stops playback, then leaves the app.
    BackHandler(enabled = onMenuSide && dest != Dest.HOME) {
        leavePages()
        dest = Dest.HOME
        // The menu's highlight follows to Home.
        runCatching { menuFocus.getValue(Dest.HOME).requestFocus() }
    }
    BackHandler(enabled = onMenuSide && dest == Dest.HOME && mode == PlayerMode.MINI) {
        controller.close()
        mode = PlayerMode.NONE
    }
    // From the content, Back returns to the menu.
    BackHandler(enabled = !onMenuSide && mode != PlayerMode.FULL) { focusMenu() }
    BackHandler(enabled = person != null && !onMenuSide && mode != PlayerMode.FULL) {
        holdFocus()
        person = null
    }

    // Home and Recents are built from the viewer's own playlists, history and favourites.
    val playlistList by remember {
        kotlinx.coroutines.flow.flow<List<app.tvplayer.data.db.PlaylistEntity>?> {
            opened.await()
            emitAll(container.playlists.playlists)
        }
    }.collectAsStateWithLifecycle(initialValue = null)
    // Playlist names, for telling apart copies of a title from different providers.
    LaunchedEffect(playlistList) { playlistList?.let { list -> app.tvplayer.ui.components.Names.providers = list.associate { it.id to it.name } } }
    // The same channel from different providers: joined (the usual) or kept separate (Settings › Playlists).
    val linkProvidersOn by container.settings.linkProviders.collectAsStateWithLifecycle(initialValue = true)
    LaunchedEffect(linkProvidersOn) { container.channels.setLinkProviders(linkProvidersOn) }
    val history by container.channels.recentChannels.collectAsStateWithLifecycle(initialValue = last?.history.orEmpty())
    // (Null until they've been read, so the channels row isn't worked out without them first.)
    val favouriteKeysRead by container.channels.favouriteKeys.collectAsStateWithLifecycle(initialValue = null as Set<String>?)
    val favouriteKeys = favouriteKeysRead.orEmpty()

    // What's on now, on Home and Recents, looked at again each minute while either is showing (it used to
    // stay as it was when the channel was last changed, hours out of date on a box left on).
    var homeMinute by remember { mutableStateOf(System.currentTimeMillis() / 60_000L) }
    val captionsShowing = mode != PlayerMode.FULL && (dest == Dest.HOME || dest == Dest.RECENTS)
    // (Looked at at once on coming back too: the wait below stands still while the box sleeps.)
    LaunchedEffect(captionsShowing, returns) {
        while (captionsShowing) {
            homeMinute = System.currentTimeMillis() / 60_000L
            delay(60_000L - System.currentTimeMillis() % 60_000L + 500L)
        }
    }

    val recentTiles by produceState(initialValue = last?.recent.orEmpty(), history, homeMinute) {
        val onNow = runCatching { container.channels.nowOnAll(history.map { it.playlistId to it.guideId }) }.getOrDefault(emptyMap())
        value = history.map { entry ->
            val now = entry.guideId?.let { onNow[entry.playlistId to it] }
            Tile(
                title = entry.name,
                caption = now?.title ?: "Channel ${entry.number}",
                until = now?.stop,
                color = tileColor(entry.key),
                channelKey = entry.key,
                logo = entry.logo,
            )
        }
    }

    // Favourites, or the first channels when there are none yet, with what's on each.
    val favouriteOrder by app.tvplayer.data.FavouriteOrder.order.collectAsStateWithLifecycle()
    // (Set once they've been worked out from the playlists as they are, not only remembered.)
    val channelsRead = remember { booleanArrayOf(false) }
    val channelTiles by produceState(initialValue = (last?.favourites ?: false) to last?.channels.orEmpty(), favouriteKeysRead, playlistList, linkProvidersOn, favouriteOrder, homeMinute) {
        if (playlistList == null || favouriteKeysRead == null) return@produceState
        val started = android.os.SystemClock.uptimeMillis()
        val lineup = container.channels.lineup()
        val favourites = app.tvplayer.data.FavouriteOrder.sort(favouriteKeys.mapNotNull { lineup.findByKey(it) }.distinctBy { it.key }, favouriteOrder)
        val shown = favourites.ifEmpty { lineup.channels.take(30) }
        // Asked for in one go, not a channel at a time.
        val onNow = runCatching { container.channels.nowOnAll(shown.map { it.playlistId to it.guideId }) }.getOrDefault(emptyMap())
        fun tileFor(channel: LineupChannel): Tile {
            val programme = channel.guideId?.let { onNow[channel.playlistId to it] }
            return Tile(
                title = channel.name,
                caption = programme?.title ?: channel.group ?: "Live",
                until = programme?.stop,
                color = tileColor(channel.key),
                channelKey = channel.key,
                logo = channel.logo,
            )
        }
        val list = if (favourites.isNotEmpty()) app.tvplayer.player.FAVOURITES_GROUP else null
        value = favourites.isNotEmpty() to shown.map { tileFor(it).copy(list = list) }
        channelsRead[0] = true
        app.tvplayer.ui.components.Timing.note("Home: channel row", "${shown.size} channels in ${android.os.SystemClock.uptimeMillis() - started} ms")
    }

    // Channels usually watched around this time of the week (learnt as channels are watched), with
    // what's on each now. Looked at again every quarter of an hour and whenever something new is learnt.
    val habitsChanged by app.tvplayer.data.ViewingHabits.changed.collectAsStateWithLifecycle()
    var habitClock by remember { mutableStateOf(System.currentTimeMillis() / (15 * 60_000L)) }
    LaunchedEffect(returns) {
        while (true) {
            habitClock = System.currentTimeMillis() / (15 * 60_000L)
            delay(60_000)
        }
    }
    val usualTiles by produceState(initialValue = last?.usual.orEmpty(), habitsChanged, habitClock, playlistList, linkProvidersOn) {
        if (playlistList == null) return@produceState
        val keys = app.tvplayer.data.ViewingHabits.around()
        if (keys.isEmpty()) {
            value = emptyList()
            return@produceState
        }
        val lineup = container.channels.lineup()
        val now = System.currentTimeMillis()
        value = keys.mapNotNull { lineup.findByKey(it) }.distinctBy { it.key }.take(8).map { channel ->
            val programme = container.channels.nowAndNext(channel).firstOrNull { it.start <= now }
            Tile(
                title = channel.name,
                caption = programme?.title ?: channel.group ?: "Live",
                until = programme?.stop,
                color = tileColor(channel.key),
                channelKey = channel.key,
                logo = channel.logo,
            )
        }
    }

    fun openTile(tile: Tile) {
        val vod = tile.vod
        val key = tile.channelKey
        val id = tile.channelId
        val row = tile.open
        when {
            row != null -> {
                // Back from it returns to Home, not to the Films or Series library.
                val from = dest
                openTitle(row)
                (if (row.kind == ChannelEntity.KIND_SERIES) seriesState else filmsState).returnTo = from
            }
            vod != null -> playVod(vod)
            key != null -> playKey(key, tile.list)
            id != null -> play(id)
        }
    }

    /** Recents: an episode opens its series page (where Resume carries on with it), not just the one episode. */
    fun openRecent(tile: Tile) {
        val item = tile.vod
        if (item == null || !EPISODE_SUFFIX.containsMatchIn(item.title)) {
            openTile(tile)
            return
        }
        scope.launch {
            val series = runCatching { seriesOf(item) }.getOrNull()
            if (series == null) {
                openTile(tile)
            } else {
                openTitle(series)
                seriesState.returnTo = Dest.RECENTS
            }
        }
    }

    val lists = playlistList
    // Nothing here yet (or the very first playlist is still coming in): Home is the set-up page.
    // (Only whether one is loading: the state itself carries a running count that changes every few hundred
    // titles, and reading it here worked this whole screen out again each time.)
    val importing by remember {
        container.playlists.importState.map { it is app.tvplayer.data.ImportState.Working }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = container.playlists.importState.value is app.tvplayer.data.ImportState.Working)
    val settingUp = lists != null &&
        (lists.isEmpty() || (importing && lists.all { it.liveCount + it.movieCount + it.seriesCount == 0 }))
    // Its first button has the highlight from the start, not the menu. When the channels are in, Home's does.
    val wasSettingUp = remember { booleanArrayOf(false) }
    LaunchedEffect(settingUp, startupPending) {
        if (startupPending || dest != Dest.HOME || mode == PlayerMode.FULL) return@LaunchedEffect
        if (settingUp || wasSettingUp[0]) {
            wasSettingUp[0] = settingUp
            repeat(3) { withFrameNanos { } }
            if (settingUp && !menuFocused && contentFocused) return@LaunchedEffect
            runCatching { contentFocus.requestFocus() }
        }
    }
    val lastWatched = history.firstOrNull()

    // The heaviest background work waits until nothing is being watched.
    LaunchedEffect(mode) { app.tvplayer.ui.components.Quiet.watching = mode == PlayerMode.FULL }
    // Background work also holds off while a channel is starting.
    LaunchedEffect(controller) {
        androidx.compose.runtime.snapshotFlow { controller.status }.collect { status ->
            app.tvplayer.ui.components.Quiet.channelStarting =
                status == app.tvplayer.player.PlaybackStatus.Loading ||
                    status == app.tvplayer.player.PlaybackStatus.TryingBackup ||
                    status is app.tvplayer.player.PlaybackStatus.Reconnecting
        }
    }

    // The speed test (Settings › Updates and diagnostics): Skyfall drives itself along a fixed route
    // and notes how long each step took and how smoothly it moved.
    val speedTest = remember { SpeedTest(context) }
    val speedScope = rememberCoroutineScope()
    val rootView = androidx.compose.ui.platform.LocalView.current
    // How smoothly each screen moves while keys are pressed, for the speed test.
    val screenWatches = remember { mutableMapOf<Dest, app.tvplayer.ui.components.FrameWatch>() }
    val screenWatch = screenWatches.getOrPut(dest) { app.tvplayer.ui.components.FrameWatch("${dest.label} moving") }
    app.tvplayer.ui.components.WatchFrames(screenWatch)
    fun runSpeedTest() {
        if (speedTest.running) return
        speedScope.launch {
            speedTest.begin()
            val ms: (Long?) -> String = { t -> t?.let { "$it ms" } ?: "didn't finish within 20 seconds" }
            try {
                speedTest.found(SpeedTest.box(rootView))
                speedTest.found("Skyfall build ${runCatching { @Suppress("DEPRECATION") context.packageManager.getPackageInfo(context.packageName, 0).versionCode }.getOrDefault(0)}, ${themeId.label} theme")
                app.tvplayer.ui.components.Timing.startSteps?.let { speedTest.found("Starting up took $it") }
                speedTest.doing("Getting ready")
                controller.close()
                mode = PlayerMode.NONE
                goTo(Dest.HOME)
                delay(2_500)

                // The TV guide: opening, holding Down and Up through the channels, then along the programmes.
                speedTest.doing("TV guide: opening")
                var since = android.os.SystemClock.uptimeMillis()
                goTo(Dest.GUIDE)
                speedTest.found("TV guide opened: " + ms(SpeedTest.waitForTiming("TV guide", since)))
                delay(1_500)
                SpeedTest.press(rootView, android.view.KeyEvent.KEYCODE_DPAD_RIGHT)
                delay(1_500)
                speedTest.doing("TV guide: holding Down, then Up")
                SpeedTest.reset(guideMemory.frames)
                SpeedTest.press(rootView, android.view.KeyEvent.KEYCODE_DPAD_DOWN, holdMillis = 3_000)
                delay(600)
                SpeedTest.press(rootView, android.view.KeyEvent.KEYCODE_DPAD_UP, holdMillis = 3_000)
                delay(600)
                speedTest.found("TV guide, holding Down and Up: " + SpeedTest.smoothness(guideMemory.frames))
                speedTest.doing("TV guide: moving along the programmes")
                SpeedTest.reset(guideMemory.frames)
                repeat(6) { SpeedTest.press(rootView, android.view.KeyEvent.KEYCODE_DPAD_RIGHT); delay(250) }
                repeat(6) { SpeedTest.press(rootView, android.view.KeyEvent.KEYCODE_DPAD_LEFT); delay(250) }
                delay(600)
                speedTest.found("TV guide, moving along: " + SpeedTest.smoothness(guideMemory.frames))

                // Films and Series: opening, then moving through them (in the categories view; the
                // library is looked at afterwards).
                val gridBefore = filmsState.showGrid to seriesState.showGrid
                filmsState.showGrid = true
                seriesState.showGrid = true
                for ((section, name) in listOf(Dest.FILMS to "Films", Dest.SERIES to "Series")) {
                    speedTest.doing("$name: opening")
                    since = android.os.SystemClock.uptimeMillis()
                    goTo(section)
                    speedTest.found("$name opened: " + ms(SpeedTest.waitForTiming(name, since)))
                    delay(1_500)
                    // It opens on the categories: down through them, then into the posters and down through those.
                    val watch = screenWatches.getOrPut(section) { app.tvplayer.ui.components.FrameWatch("${section.label} moving") }
                    speedTest.doing("$name: down the categories")
                    SpeedTest.reset(watch)
                    SpeedTest.press(rootView, android.view.KeyEvent.KEYCODE_DPAD_DOWN, holdMillis = 2_000)
                    delay(800)
                    speedTest.found("$name, down the categories: " + SpeedTest.smoothness(watch))
                    // In Films, the same again with one part of the screen left out at a time, to find
                    // which part costs the graphics chip the most (each for a couple of seconds).
                    if (section == Dest.FILMS) {
                        val compare = mutableListOf("as normal: " + SpeedTest.lateAndChip(watch))
                        var up = true
                        for (part in app.tvplayer.ui.components.GpuProbe.Part.entries) {
                            speedTest.doing("Films: categories ${part.label}")
                            app.tvplayer.ui.components.GpuProbe.hide = part
                            delay(600)
                            SpeedTest.reset(watch)
                            SpeedTest.press(rootView, if (up) android.view.KeyEvent.KEYCODE_DPAD_UP else android.view.KeyEvent.KEYCODE_DPAD_DOWN, holdMillis = 2_000)
                            up = !up
                            delay(800)
                            compare += part.label + ": " + SpeedTest.lateAndChip(watch)
                            app.tvplayer.ui.components.GpuProbe.hide = null
                        }
                        delay(600)
                        // (And as normal once more: whether it was only slower for being first.)
                        SpeedTest.reset(watch)
                        SpeedTest.press(rootView, if (up) android.view.KeyEvent.KEYCODE_DPAD_UP else android.view.KeyEvent.KEYCODE_DPAD_DOWN, holdMillis = 2_000)
                        delay(800)
                        compare += "as normal again: " + SpeedTest.lateAndChip(watch)
                        speedTest.found("Films categories compared: " + compare.joinToString("; "))
                    }
                    speedTest.doing("$name: down the posters")
                    SpeedTest.press(rootView, android.view.KeyEvent.KEYCODE_DPAD_RIGHT)
                    delay(1_200)
                    SpeedTest.reset(watch)
                    app.tvplayer.ui.components.PictureStats.reset()
                    SpeedTest.press(rootView, android.view.KeyEvent.KEYCODE_DPAD_DOWN, holdMillis = 2_000)
                    repeat(4) { SpeedTest.press(rootView, android.view.KeyEvent.KEYCODE_DPAD_RIGHT); delay(250) }
                    delay(600)
                    speedTest.found("$name, down the posters: " + SpeedTest.smoothness(watch))
                    // Whether the pictures themselves are heavy: how many loaded and how long each took to unpack.
                    speedTest.found("$name posters: " + app.tvplayer.ui.components.PictureStats.summary())
                }

                // The Films library: down through its rows and along one, then the same with the featured
                // picture kept still, to see what its slow drift costs.
                run {
                    speedTest.doing("Films library: opening")
                    filmsState.showGrid = false
                    speedLibrary = true
                    goTo(Dest.FILMS)
                    delay(2_500)
                    val watch = screenWatches.getOrPut(Dest.FILMS) { app.tvplayer.ui.components.FrameWatch("${Dest.FILMS.label} moving") }
                    speedTest.doing("Films library: down the rows")
                    SpeedTest.reset(watch)
                    app.tvplayer.ui.components.PictureStats.reset()
                    repeat(5) { SpeedTest.press(rootView, android.view.KeyEvent.KEYCODE_DPAD_DOWN); delay(450) }
                    delay(600)
                    val down = SpeedTest.smoothness(watch)
                    speedTest.found("Films library, down the rows: $down")
                    speedTest.doing("Films library: along a row")
                    SpeedTest.reset(watch)
                    SpeedTest.press(rootView, android.view.KeyEvent.KEYCODE_DPAD_RIGHT, holdMillis = 2_000)
                    delay(600)
                    speedTest.found("Films library, along a row: " + SpeedTest.smoothness(watch))
                    speedTest.found("Films library pictures: " + app.tvplayer.ui.components.PictureStats.summary())
                    // Sitting still on a title, with the picture drifting and then kept still.
                    val compare = mutableListOf<String>()
                    for (still in listOf(false, true)) {
                        app.tvplayer.ui.vod.LibraryLook.forceStill = still
                        delay(1_200)
                        SpeedTest.reset(watch)
                        // Nothing is pressed while resting, so keep the watch counting frames.
                        repeat(10) { watch.poke(); delay(250) }
                        compare += (if (still) "picture still: " else if (container.lowPower) "as normal (kept still on this box): " else "picture drifting: ") + SpeedTest.lateAndChip(watch)
                    }
                    app.tvplayer.ui.vod.LibraryLook.forceStill = false
                    speedTest.found("Films library, resting on a title: " + compare.joinToString("; "))
                    speedLibrary = false
                    filmsState.libraryFocus = null
                    filmsState.libraryList.requestScrollToItem(0)
                }
                filmsState.showGrid = gridBefore.first
                seriesState.showGrid = gridBefore.second

                // The guide once more: first in the test, it may share the box with whatever Skyfall does after opening.
                speedTest.doing("TV guide: once more")
                goTo(Dest.GUIDE)
                delay(2_500)
                SpeedTest.press(rootView, android.view.KeyEvent.KEYCODE_DPAD_RIGHT)
                delay(1_500)
                SpeedTest.reset(guideMemory.frames)
                SpeedTest.press(rootView, android.view.KeyEvent.KEYCODE_DPAD_DOWN, holdMillis = 3_000)
                delay(600)
                SpeedTest.press(rootView, android.view.KeyEvent.KEYCODE_DPAD_UP, holdMillis = 3_000)
                delay(600)
                speedTest.found("TV guide once more, holding Down and Up: " + SpeedTest.smoothness(guideMemory.frames))
                SpeedTest.reset(guideMemory.frames)
                repeat(6) { SpeedTest.press(rootView, android.view.KeyEvent.KEYCODE_DPAD_RIGHT); delay(250) }
                repeat(6) { SpeedTest.press(rootView, android.view.KeyEvent.KEYCODE_DPAD_LEFT); delay(250) }
                delay(600)
                speedTest.found("TV guide once more, moving along: " + SpeedTest.smoothness(guideMemory.frames))

                // Three channels watched recently (most likely to be working): how long each takes to show a picture.
                val picks = history.take(3).map { it.key to it.name }.ifEmpty {
                    container.channels.lineup().channels.take(3).map { it.key to it.name }
                }
                val starts = mutableListOf<Long>()
                picks.forEachIndexed { index, (key, name) ->
                    speedTest.doing("Channel ${index + 1} of ${picks.size}: $name")
                    since = android.os.SystemClock.uptimeMillis()
                    playKey(key)
                    val took = SpeedTest.waitForTiming("Channel start", since)
                    took?.let { starts += it }
                    // How much of that was the provider answering (connection and any hand-over).
                    val answered = app.tvplayer.ui.components.Timing.stamps["Channel start: connected"]
                        ?.takeIf { it >= since }?.let { app.tvplayer.ui.components.Timing.latest["Channel start: connected"] }
                    // And how long the recording behind it took to gather its first couple of seconds.
                    val recorded = app.tvplayer.ui.components.Timing.stamps["Channel start: recording ready"]
                        ?.takeIf { it >= since }?.let { app.tvplayer.ui.components.Timing.latest["Channel start: recording ready"] }
                    val parts = listOfNotNull(
                        answered?.let { "provider answered in $it ms" },
                        recorded?.let { "recording ready in $it ms" },
                        // When it never showed a picture, what the screen said instead.
                        if (took == null) "screen showed: " + when (val s = controller.status) {
                            is app.tvplayer.player.PlaybackStatus.Reconnecting -> "reconnecting (try ${s.attempt})"
                            else -> s.toString().substringBefore('(').lowercase()
                        } + (controller.problem?.let { " - ${it.headline}" } ?: "") else null,
                    )
                    speedTest.found("$name started: " + ms(took) + parts.takeIf { it.isNotEmpty() }?.joinToString(", ", " (", ")").orEmpty())
                    // And where the provider's answer time went.
                    app.tvplayer.player.CallSteps.latest?.takeIf { it.first >= since }?.let { speedTest.found("$name, provider's answer: ${it.second}") }
                    if (took != null) controller.startSteps?.takeIf { it.isNotEmpty() }?.let { speedTest.found("$name, step by step: $it") }
                    delay(3_000)
                }
                if (starts.isNotEmpty()) speedTest.found("Channels, on average: ${starts.average().toLong()} ms")

                // A programme that finished in the last few hours, from catch-up: starting it, then skipping along it.
                val finished = container.channels.lineup().let { all -> picks.mapNotNull { all.findByKey(it.first) } + all.channels }
                    .asSequence().filter { (it.catchupDays ?: 0) > 0 && it.guideId != null }.distinctBy { it.key }.take(8).toList()
                    .firstNotNullOfOrNull { channel ->
                        val now = System.currentTimeMillis()
                        container.channels.programmes(channel, now - 6 * 3_600_000L, now)
                            .lastOrNull { it.stop < now - 15 * 60_000L && it.stop - it.start >= 20 * 60_000L }?.let { channel to it }
                    }
                if (finished == null) {
                    speedTest.found("Catch-up: no channel with a finished programme to try")
                } else {
                    val (channel, programme) = finished
                    speedTest.doing("Catch-up: ${channel.name}")
                    since = android.os.SystemClock.uptimeMillis()
                    openCatchup(channel, programme)
                    val started = SpeedTest.waitForTiming("Catch-up start", since, 30_000)
                    speedTest.found("Catch-up on ${channel.name} started: " + ms(started) + controller.catchupSteps?.takeIf { started != null }?.let { " ($it)" }.orEmpty())
                    if (started != null) {
                        delay(4_000)
                        speedTest.doing("Catch-up: skipping on 5 minutes")
                        since = android.os.SystemClock.uptimeMillis()
                        controller.seekToMedia(controller.mediaPosition() + 5 * 60_000L)
                        val skipped = SpeedTest.waitForTiming("Catch-up skip", since, 30_000)
                        speedTest.found("Catch-up, 5 minutes on: " + ms(skipped) + controller.catchupSteps?.takeIf { skipped != null }?.let { " ($it)" }.orEmpty())
                        delay(2_000)
                    }
                }
                controller.close()
                mode = PlayerMode.NONE
                speedTest.end()
            } catch (e: kotlinx.coroutines.CancellationException) {
                app.tvplayer.ui.components.GpuProbe.hide = null
                speedTest.end("Skyfall was closed")
                throw e
            } catch (e: Exception) {
                app.tvplayer.ui.components.GpuProbe.hide = null
                speedTest.end(e.message ?: "something went wrong")
            }
            settingsStart = app.tvplayer.ui.settings.SettingsSection.UPDATES
            goTo(Dest.SETTINGS)
        }
    }
    // A film or episode in progress leads Home, with its TMDB artwork when a key is set.
    val firstProgress = progress.firstOrNull()
    val heroInfo by produceState<MetadataEntity?>(initialValue = last?.hero?.takeIf { last.heroFor == firstProgress?.url }, firstProgress?.url) {
        val saved = firstProgress
        if (saved == null) {
            value = null
            return@produceState
        }
        val name = saved.title.substringBefore(" · ")
        val kind = if (EPISODE_SUFFIX.containsMatchIn(saved.title)) ChannelEntity.KIND_SERIES else ChannelEntity.KIND_MOVIE
        container.metadata.peekPlayed(name, kind)?.let { value = it }
        val found = container.metadata.lookupPlayed(name, kind)
        // (Offline, what Home remembers of it stays.)
        if (found != null || last?.heroFor != saved.url) value = found
    }
    // (Made again only when something it shows changes, not each time the highlight goes to or from the menu.)
    val hero = remember(lists, firstProgress, heroInfo, lastWatched, recentTiles.firstOrNull()?.caption, continueWatching.firstOrNull()?.caption) { when {
        // (Only for the moment before the playlists are read, with nothing remembered.)
        lists == null && firstProgress == null && lastWatched == null -> HomeHero("SKYFALL", "Loading…", null, null, null, "TV guide", onPrimary = { goTo(Dest.GUIDE) })
        firstProgress != null -> HomeHero(
            overline = "CARRY ON WATCHING",
            title = app.tvplayer.ui.components.Names.withEpisode(firstProgress.title),
            tagline = heroInfo?.overview,
            meta = listOfNotNull(
                heroInfo?.year?.toString(),
                heroInfo?.rating?.let { app.tvplayer.ui.components.tmdbRating(it) },
                continueWatching.firstOrNull()?.caption,
            ).joinToString(" · "),
            logo = null,
            backdrop = heroInfo?.backdrop,
            primaryLabel = "Resume",
            onPrimary = {
                playVod(VodItem(firstProgress.url, firstProgress.title, firstProgress.poster, firstProgress.userAgent, firstProgress.referrer))
            },
            // Names the channel it will open: the last one watched.
            secondaryLabel = lastWatched?.let { "Live: ${it.name}" } ?: "Live TV",
            onSecondary = { lastWatched?.let { playKey(it.key) } ?: play(null) },
        )
        lastWatched != null -> HomeHero(
            overline = "LIVE TV",
            title = lastWatched.name,
            tagline = recentTiles.firstOrNull()?.caption?.takeIf { !it.startsWith("Channel ") },
            meta = "Channel ${lastWatched.number}",
            logo = lastWatched.logo,
            primaryLabel = "Watch",
            onPrimary = { playKey(lastWatched.key) },
            secondaryLabel = "TV guide",
            onSecondary = { goTo(Dest.GUIDE) },
        )
        else -> HomeHero(
            overline = "LIVE TV",
            title = "Your channels are ready",
            tagline = "${lists.orEmpty().sumOf { it.liveCount }} live channels, ${lists.orEmpty().sumOf { it.movieCount }} films and " +
                "${lists.orEmpty().sumOf { it.seriesCount }} series.",
            meta = null,
            logo = null,
            primaryLabel = "Watch live TV",
            onPrimary = { play(null) },
            secondaryLabel = "TV guide",
            onSecondary = { goTo(Dest.GUIDE) },
        )
    } }
    val (hasFavourites, shownChannels) = channelTiles
    // "Because you watched…": TMDB's suggestions for recent films and series, from the viewer's own playlists.
    val watchedTitles by container.watched.recent.collectAsStateWithLifecycle()
    val suggestions by produceState(initialValue = last?.suggestions.orEmpty(), watchedTitles.take(6), playlistList) {
        if (playlistList == null) return@produceState
        val started = android.os.SystemClock.uptimeMillis()
        fun rails(found: List<Pair<app.tvplayer.data.WatchedTitle, List<app.tvplayer.data.db.VodRow>>>) = found.map { (watchedTitle, rows) ->
            HomeRail(
                "Because you watched ${app.tvplayer.ui.components.Names.title(watchedTitle.name)}",
                rows.map { row ->
                    Tile(
                        title = app.tvplayer.ui.components.Names.title(row.name),
                        caption = if (row.kind == ChannelEntity.KIND_SERIES) "Series" else "Film",
                        color = tileColor(row.url),
                        logo = row.logo,
                        open = row,
                    )
                },
                id = "because|${if (watchedTitle.isSeries) "S" else "F"}|${watchedTitle.name}",
            )
        }
        // Last time's rows at once (if Home has none yet), then fresh ones when they're ready.
        if (value.isEmpty()) value = rails(container.metadata.savedRecommendations())
        val shownAt = android.os.SystemClock.uptimeMillis()
        // Fresh rows are worked out in a quiet moment: reading the whole library is heavy work that
        // mustn't compete with the remote (or a channel starting) on a TV box.
        // (With nothing to show yet, they're worked out straight away.)
        if (value.isNotEmpty()) {
            delay(5_000)
            app.tvplayer.ui.components.Quiet.await()
        }
        // The titles watched most lately lead (time spent watching, fading over a fortnight), not just the last opened.
        val ranked = container.watched.ranked()
        // (Films watched to the end aren't suggested again, nor by one row what another already has.)
        val finished = container.watched.finishedUrls.value
        val suggested = container.metadata.recommendations(ranked, finished = finished)
        val fresh = rails(suggested)
        // And the genre watched most, weighted the same way: "More crime for you".
        val genre = app.tvplayer.ui.components.attempt {
            container.metadata.genrePicks(ranked, finished, shown = suggested.flatMap { it.second }) { container.watched.weight(it) }
        }.getOrNull()
        val genreRail = genre?.let { (name, rows) ->
            HomeRail(
                "More ${name.lowercase()} for you",
                rows.map { row ->
                    Tile(
                        title = app.tvplayer.ui.components.Names.title(row.name),
                        caption = if (row.kind == ChannelEntity.KIND_SERIES) "Series" else "Film",
                        color = tileColor(row.url),
                        logo = row.logo,
                        open = row,
                    )
                },
            )
        }
        value = fresh + listOfNotNull(genreRail)
        app.tvplayer.ui.components.Timing.note(
            "Home: suggestions",
            "${value.size} rows; last time's shown in ${shownAt - started} ms, fresh in ${android.os.SystemClock.uptimeMillis() - started} ms" +
                (container.metadata.lastSuggestionSteps?.let { " ($it)" } ?: ""),
        )
    }
    // November to Twelfth Night: a row of the Christmas films and series in the playlists.
    val christmasRail by produceState(initialValue = if (Christmas.inSeason(java.time.LocalDate.now())) last?.christmas.orEmpty() else emptyList(), playlistList) {
        if (playlistList == null || !Christmas.inSeason(java.time.LocalDate.now())) return@produceState
        // In a quiet moment: it reads the whole library, which mustn't slow the first button presses.
        // (But not for long: a row that turns up late moves the ones below it.)
        // (Last time's row is there already: looked at again well after opening.)
        if (value.isNotEmpty()) {
            delay(8_000)
            app.tvplayer.ui.components.Quiet.await()
        } else {
            kotlinx.coroutines.withTimeoutOrNull(2_000) { app.tvplayer.ui.components.Quiet.await() }
        }
        value = runCatching { container.metadata.christmas() }.getOrDefault(emptyList()).map { row ->
            Tile(
                title = app.tvplayer.ui.components.Names.title(row.name),
                caption = if (row.kind == ChannelEntity.KIND_SERIES) "Series" else "Film",
                color = tileColor(row.url),
                logo = row.logo,
                open = row,
            )
        }
    }
    val posterLookup: suspend (VodRow) -> String? = remember {
        { row -> container.metadata.lookup(ChannelsRepository.asShow(row).name, row.kind)?.poster }
    }
    // Ticks on films and episodes watched to the end.
    val finishedUrls by container.watched.finishedUrls.collectAsStateWithLifecycle()
    val watchedMarks = remember(finishedUrls) {
        WatchedMarks(finishedUrls) { url, on ->
            container.watched.mark(url, on)
            // Marked as watched: it leaves Continue watching too.
            if (on) scope.launch { runCatching { container.channels.clearProgress(url) } }
        }
    }

    // New episodes of series in My list: checked every few hours, flagged until the series is opened.
    val newEpisodes by container.newEpisodes.flagged.collectAsStateWithLifecycle()
    val newEpisodeMarks = remember(newEpisodes) { NewEpisodeMarks(newEpisodes) { key -> container.newEpisodes.seen(key) } }
    LaunchedEffect(Unit) {
        while (true) {
            delay(120_000)
            val found = app.tvplayer.ui.components.attempt { container.newEpisodes.check(container.myList.watchlist.value) }.getOrDefault(emptyList())
            if (found.isNotEmpty()) {
                notice = if (found.size == 1) "New episodes of ${found.first()} · see My list" else "New episodes of ${found.size} series in My list"
            }
            // (Each series is still only asked about every few hours, going by when it last was.)
            delay(NewEpisodes.LOOK_EVERY_MILLIS)
        }
    }

    // My list on Home: the saved films and series, found in the playlists.
    val watchlist by container.myList.watchlist.collectAsStateWithLifecycle()
    val savedRail by produceState(initialValue = last?.myList.orEmpty(), watchlist, playlistList, newEpisodes) {
        if (playlistList == null) return@produceState
        // (Looked for in one go, not a title at a time.)
        value = watchlist.zip(container.channels.findTitles(watchlist)).mapNotNull { (item, found) ->
            val row = found ?: return@mapNotNull null
            Tile(
                title = app.tvplayer.ui.components.Names.title(item.name),
                caption = if (item.kind == "series") "Series" else "Film",
                badge = if (item.key in newEpisodes) "New episodes" else null,
                color = tileColor(item.url),
                logo = item.poster ?: row.logo,
                open = row,
            )
        }
    }
    // Series in My list with a new episode out today ("Tonight 21:00 · S3 E2"), checked every few hours.
    var airingRefresh by remember { mutableStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(AiringToday.KEEP_MILLIS)
            airingRefresh++
        }
    }
    val airingRail by produceState(initialValue = last?.takeIf { it.day == java.time.LocalDate.now().toString() }?.airing.orEmpty(), watchlist, playlistList, airingRefresh) {
        if (playlistList == null) return@produceState
        delay(3_000)
        val airing = runCatching { container.airingToday.today(watchlist) }.getOrDefault(emptyList())
        value = airing.zip(container.channels.findTitles(airing.map { it.item })).mapNotNull { (soon, found) ->
            val row = found ?: return@mapNotNull null
            Tile(
                title = app.tvplayer.ui.components.Names.title(soon.item.name),
                caption = airingCaption(soon.episode),
                color = tileColor(soon.item.url),
                logo = soon.item.poster ?: row.logo,
                open = row,
            )
        }
    }
    /** Home as it is now, for [app.tvplayer.ui.home.LastHome]; null before it's been read (or with no playlists). */
    fun homeNow(): app.tvplayer.ui.home.LastHome? {
        val listed = playlistList?.takeIf { it.isNotEmpty() } ?: return null
        // (No channels is an answer too, once they've been read: kept as it was, Home would open on channels
        // from a playlist that has been removed.)
        if (favouriteKeysRead == null || !channelsRead[0]) return null
        if (channelTiles.second.isEmpty() && listed.all { it.liveCount + it.movieCount + it.seriesCount == 0 }) return null
        return app.tvplayer.ui.home.LastHome(
            day = java.time.LocalDate.now().toString(),
            hasTitles = listed.any { it.movieCount + it.seriesCount > 0 },
            progress = progress,
            history = history,
            heroFor = progress.firstOrNull()?.url,
            hero = heroInfo,
            recent = recentTiles,
            favourites = channelTiles.first,
            channels = channelTiles.second.take(30),
            usual = usualTiles,
            myList = savedRail.take(30),
            airing = airingRail,
            christmas = christmasRail,
            suggestions = suggestions,
        )
    }
    // Kept for the next time Skyfall opens: once it has settled, then now and again (and on leaving, below).
    LaunchedEffect(Unit) {
        delay(12_000)
        while (true) {
            app.tvplayer.ui.components.Quiet.await()
            homeNow()?.let { container.keepHome(it) }
            delay(10 * 60_000L)
        }
    }
    // Keep the Shield's home screen rows in step with Continue watching and recent channels.
    // (Not while something fills the screen: every minute of a film used to rewrite both rows. They're
    // brought up to date on leaving the player, and on leaving Skyfall altogether.)
    LaunchedEffect(progress, history, mode == PlayerMode.FULL) {
        if (mode == PlayerMode.FULL) return@LaunchedEffect
        delay(2_000)
        // (Dozens of calls to the TV's own home screen: not under the first presses after opening.)
        app.tvplayer.ui.components.Quiet.await()
        container.homeRows.update(progress, history)
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                val home = homeNow()
                val none = playlistList?.isEmpty() == true
                container.scope.launch {
                    // A moment for the place just reached to be saved.
                    delay(1_000)
                    runCatching { container.homeRows.update(container.channels.continueWatching.first(), container.channels.recentChannels.first()) }
                    if (home != null || none) container.keepHome(home)
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    // The network coming back after dropping: whatever stopped playing picks itself up again.
    DisposableEffect(controller) {
        val manager = context.getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
        val callback = object : android.net.ConnectivityManager.NetworkCallback() {
            @Volatile var lost = false
            override fun onLost(network: android.net.Network) { lost = true }
            override fun onAvailable(network: android.net.Network) {
                if (!lost) return
                lost = false
                scope.launch(Dispatchers.Main) {
                    // A moment for the address and name lookups to work again.
                    delay(1_500)
                    controller.networkBack()
                }
            }
        }
        runCatching { manager?.registerDefaultNetworkCallback(callback) }
        onDispose { runCatching { manager?.unregisterNetworkCallback(callback) } }
    }
    // Open what was picked on the Shield's home screen.
    val link by container.openLink.collectAsStateWithLifecycle()
    LaunchedEffect(link) {
        val uri = link ?: return@LaunchedEffect
        container.openLink.value = null
        when (uri.host) {
            "channel" -> uri.lastPathSegment?.let { playKey(it) }
            "resume" -> {
                val url = uri.lastPathSegment?.let { container.homeRows.addressFor(it) } ?: return@LaunchedEffect
                val saved = container.channels.progressFor(url)
                playVod(VodItem(url, saved?.title ?: "", saved?.poster, saved?.userAgent, saved?.referrer))
            }
        }
    }
    // (One list, made again only when a row changes: Home isn't built again each time the menu opens or closes.)
    val homeRails = remember(continueWatching, savedRail, usualTiles, airingRail, christmasRail, suggestions, recentTiles, channelTiles) { (listOf(
        HomeRail("Continue watching", continueWatching),
        HomeRail("My list", savedRail),
        HomeRail("Usually on around now", usualTiles),
        HomeRail("On TV today", airingRail),
        HomeRail("Christmas films and series", christmasRail),
    ) + suggestions + listOf(
        HomeRail("Recent channels", recentTiles),
        HomeRail(if (hasFavourites) "Favourites" else "Channels", shownChannels),
    // (Two rows of one id would close Skyfall.)
    )).distinctBy { it.id } }
    val openTileNow by androidx.compose.runtime.rememberUpdatedState<(Tile) -> Unit>(::openTile)
    val onHomeTile = remember { { tile: Tile -> openTileNow(tile) } }
    val christmasShown = Christmas.inSeason(java.time.LocalDate.now()) && (lists?.any { it.movieCount + it.seriesCount > 0 } ?: (last?.hasTitles == true))
    val onChristmas = remember(christmasShown) { if (christmasShown) ({ goTo(Dest.CHRISTMAS) }) else null }
    val filmsToResume = remember(continueWatching) { continueWatching.filter { !EPISODE_SUFFIX.containsMatchIn(it.vod?.title ?: it.title) } }
    val episodesToResume = remember(continueWatching) { continueWatching.filter { EPISODE_SUFFIX.containsMatchIn(it.vod?.title ?: it.title) } }

    // The Christmas snow falls, except on the less powerful boxes and (but for a Shield) behind the guide.
    val snowFalls = !container.lowPower && (dest != Dest.GUIDE || container.shield)
    Box(
        modifier = Modifier
            .fillMaxSize()
            .then(
                if (app.tvplayer.ui.components.GpuProbe.hide == app.tvplayer.ui.components.GpuProbe.Part.BACKGROUND) {
                    Modifier.background(AppTheme.colors.groundMid)
                } else {
                    // The colour fade, painted once and reused (far lighter on the graphics chip).
                    // (With the Christmas theme's glows in it, and its snow too where that keeps still.)
                    Modifier.paintedFade(
                        listOf(AppTheme.colors.groundTop, AppTheme.colors.groundMid, AppTheme.colors.groundBottom),
                        extras = app.tvplayer.ui.components.fadeExtras(themeId, snowFalls),
                    )
                },
            )
            .onPreviewKeyEvent { event ->
                app.tvplayer.ui.components.Quiet.heldAt =
                    if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount >= 2) android.os.SystemClock.uptimeMillis() else 0L
                if (event.type == KeyEventType.KeyDown) {
                    app.tvplayer.ui.components.KeyTrace.reachedScreen()
                    // (Any other key: he's not waiting to go into the page any more.)
                    enterWanted[0] = false
                    screenWatch.poke()
                    // Background work holds off while keys are pressed.
                    app.tvplayer.ui.components.Quiet.lastKeyAt = android.os.SystemClock.uptimeMillis()
                    // Browsing the guide: the provider's servers made ready for whichever channel is chosen.
                    // Browsing anywhere outside a playing channel: the provider's servers kept warm for the
                    // next channel (at most every 40 seconds, and only a tiny request).
                    if (dest == Dest.GUIDE || mode != PlayerMode.FULL) app.tvplayer.player.ConnectAhead.soon(container.http)
                }
                // The remote's search or voice key opens Search and starts listening.
                if ((event.key == Key.Search || event.key == Key.VoiceAssist) && mode != PlayerMode.FULL) {
                    if (event.type == KeyEventType.KeyDown) {
                        leavePages()
                        dest = Dest.SEARCH
                        voiceToken++
                    }
                    return@onPreviewKeyEvent true
                }
                // Holding Back while the small picture shows returns it to full screen.
                // The remote's Play, Pause, Rewind and Forward keys, for the small picture.
                if (mode == PlayerMode.MINI && app.tvplayer.player.mediaKey(event, controller)) return@onPreviewKeyEvent true
                if (event.key != Key.Back) return@onPreviewKeyEvent false
                // Back while a catch-up programme is still being got ready: he's changed his mind.
                if (event.type == KeyEventType.KeyDown) giveUpCatchup()
                when {
                    backHeld -> {
                        // Swallow the rest of the held press so it isn't also treated as a normal Back.
                        if (event.type == KeyEventType.KeyUp) backHeld = false
                        true
                    }
                    mode == PlayerMode.MINI &&
                        event.type == KeyEventType.KeyDown &&
                        event.nativeKeyEvent.repeatCount > 0 -> {
                        backHeld = true
                        mode = PlayerMode.FULL
                        true
                    }
                    else -> false
                }
            },
    ) {
        // While the speed test runs: what it's doing, and to leave the remote alone.
        if (speedTest.running) {
            Box(Modifier.fillMaxSize().zIndex(10f), contentAlignment = Alignment.TopCenter) {
                Label(
                    text = "Speed test: ${speedTest.step}  ·  please leave the remote for about two minutes",
                    style = AppType.title,
                    modifier = Modifier
                        .padding(top = 18.dp)
                        .clip(RoundedCornerShape(app.tvplayer.ui.components.Dimens.cardCorner))
                        .background(AppTheme.colors.scrim)
                        .padding(horizontal = 18.dp, vertical = 10.dp),
                )
            }
        }
        // The Christmas theme's snow, behind everything (and paused while a video fills the screen).
        // The snow keeps still in the guide (mostly hidden behind the grid there), leaving the box's
        // full power for moving through the listings.
        if (themeId.snows && snowFalls && mode != PlayerMode.FULL) Snowfall(Modifier.fillMaxSize(), glows = false)
        // The side panel slides in and out. Only the drawing moves during the slide: the screens are
        // laid out once at their new width, so nothing has to be measured again on every frame.
        // During the Movie Night Quiz the menu steps right off the screen, so the quiz has it all.
        val sidebarHidden = !sidebarOpen && dest == Dest.MOVIE_NIGHT && movieNightState.inQuiz && mode != PlayerMode.MINI
        val panelTarget = when {
            sidebarOpen -> 0.dp
            sidebarHidden -> -SidebarWidth
            else -> -(SidebarWidth - SidebarPeek)
        }
        val panelSlide = animateDpAsState(
            targetValue = panelTarget,
            // (Quick off the mark, settling gently: it answers the press at once.)
            animationSpec = tween(durationMillis = 190, easing = LinearOutSlowInEasing),
            label = "sidebar",
        )
        if (mode != PlayerMode.FULL) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(start = SidebarWidth + panelTarget)
                    .offset { IntOffset((panelSlide.value - panelTarget).roundToPx(), 0) }
                    // Moving in from the menu lands on the screen's starting point, if it has named one.
                    .focusProperties { enter = { entryFocus.usableTarget() } }
                    .focusRequester(contentFocus)
                    .onFocusChanged { contentFocused = it.hasFocus }
                    .focusGroup(),
            ) {
                Box(
                    modifier = Modifier
                        .size(1.dp)
                        .focusProperties { canFocus = holding }
                        .focusRequester(holder)
                        .onFocusChanged { if (!it.isFocused) holding = false }
                        .focusable(),
                )
                CompositionLocalProvider(
                    app.tvplayer.ui.home.LocalTileHold provides { tile -> heldTile = tile },
                    LocalWatched provides watchedMarks,
                    app.tvplayer.ui.vod.LocalMyList provides container.myList,
                    LocalPosterLookup provides posterLookup,
                    LocalNewEpisodes provides newEpisodeMarks,
                    LocalAutoFocus provides autoFocusAllowed,
                    app.tvplayer.ui.components.LocalOnMenu provides onMenuNow,
                    LocalHoldFocus provides { holdFocus() },
                    LocalEntryFocus provides entryFocus,
                    app.tvplayer.ui.vod.LocalPlayTrailer provides { id, closed -> afterTrailer = closed; trailerId = id },
                ) {
                // Each screen fades in as it opens, so it never flashes up half-drawn while its contents load.
                val shownPerson = person
                val firstShown = remember { booleanArrayOf(false) }
                key(dest, shownPerson) {
                // (Not the first of all: it's there the moment Skyfall opens.)
                val appear = remember { Animatable(if (firstShown[0]) 0f else 1f) }
                LaunchedEffect(Unit) { firstShown[0] = true; appear.animateTo(1f, tween(durationMillis = 110, easing = LinearOutSlowInEasing)) }
                Box(modifier = Modifier.fillMaxSize().graphicsLayer { alpha = appear.value; compositingStrategy = CompositingStrategy.ModulateAlpha }) {
                if (shownPerson != null) {
                    TopInset { PersonScreen(person = shownPerson, metadata = container.metadata, onOpen = { row -> openFromPerson(row) }) }
                } else when (dest) {
                    Dest.HOME -> if (settingUp) app.tvplayer.ui.home.SetupScreen(
                        playlists = container.playlists,
                        settings = container.settings,
                        updates = container.updates,
                        backup = container.backup,
                        boxCopy = container.boxCopy,
                        onType = {
                            settingsStart = app.tvplayer.ui.settings.SettingsSection.PLAYLISTS
                            settingsInside = true
                            goTo(Dest.SETTINGS)
                        },
                    ) else HomeScreen(
                        hero = hero,
                        rails = homeRails,
                        // In season, a big banner for the Christmas collection under the hero. (The old
                        // Live TV / TV guide / Films / Series / Search buttons were the menu's items again.)
                        onChristmas = onChristmas,
                        onTile = onHomeTile,
                        places = homePlaces,
                    )
                    Dest.RECENTS -> TopInset {
                        // The big carry-on tiles use the film's or show's wide picture where TMDB has one.
                        val wide by produceState(initialValue = emptyMap<String, String>(), progress) {
                            value = progress.mapNotNull { saved ->
                                val isEpisode = EPISODE_SUFFIX.containsMatchIn(saved.title)
                                val info = runCatching {
                                    container.metadata.lookupPlayed(
                                        saved.title.substringBefore(" · "),
                                        if (isEpisode) ChannelEntity.KIND_SERIES else ChannelEntity.KIND_MOVIE,
                                    )
                                }.getOrNull()
                                info?.backdrop?.let { saved.url to it }
                            }.toMap()
                        }
                        RecentsScreen(
                            channels = recentTiles,
                            resume = continueWatching.map { tile -> tile.vod?.url?.let(wide::get)?.let { tile.copy(logo = it) } ?: tile },
                            onTile = { tile -> openRecent(tile) },
                            places = recentsPlaces,
                        )
                    }
                    Dest.FILMS -> if (libraryChosen != null) VodScreen(
                        libraryView = libraryChosen == true || speedLibrary,
                        resume = filmsToResume,
                        onResume = { tile -> openTile(tile) },
                        moving = !container.lowPower,
                        onMyList = {
                            goTo(Dest.MY_LIST)
                            myListFrom = Dest.FILMS
                        },
                        onRemoveResume = { tile -> tile.vod?.url?.let { url -> scope.launch { container.channels.clearProgress(url) } } },
                        kind = ChannelEntity.KIND_MOVIE,
                        state = filmsState,
                        channels = container.channels,
                        playlists = container.playlists,
                        metadata = container.metadata,
                        onPlay = { item, episodes -> playVod(item, episodes) },
                        onPerson = { chosen ->
                            holdFocus()
                            person = chosen
                        },
                        onReturn = { back -> returnTo(back) },
                        watched = container.watched,
                        myList = container.myList,
                    )
                    Dest.SERIES -> if (libraryChosen != null) VodScreen(
                        libraryView = libraryChosen == true || speedLibrary,
                        resume = episodesToResume,
                        onResume = { tile -> openTile(tile) },
                        moving = !container.lowPower,
                        onMyList = {
                            goTo(Dest.MY_LIST)
                            myListFrom = Dest.SERIES
                        },
                        onRemoveResume = { tile -> tile.vod?.url?.let { url -> scope.launch { container.channels.clearProgress(url) } } },
                        kind = ChannelEntity.KIND_SERIES,
                        state = seriesState,
                        channels = container.channels,
                        playlists = container.playlists,
                        metadata = container.metadata,
                        onPlay = { item, episodes ->
                            // Noted, so the episode can find its series again from Continue watching or Recents.
                            seriesState.series?.let { series -> if (episodes.size > 1) container.seriesLinks.note(series.id, episodes.map { it.url }) }
                            playVod(item, episodes)
                        },
                        onPerson = { chosen ->
                            holdFocus()
                            person = chosen
                        },
                        onReturn = { back -> returnTo(back) },
                        watched = container.watched,
                        myList = container.myList,
                    )
                    // Documentaries: films and series together, in the library's rows.
                    Dest.DOCUMENTARIES -> app.tvplayer.ui.vod.LibraryView(
                        kind = app.tvplayer.core.tmdb.Shelves.DOCUMENTARIES,
                        groups = emptyList(),
                        state = documentariesState,
                        channels = container.channels,
                        metadata = container.metadata,
                        resume = emptyList(),
                        onResume = {},
                        onOpen = { row ->
                            openTitle(row)
                            filmsState.returnTo = Dest.DOCUMENTARIES
                            seriesState.returnTo = Dest.DOCUMENTARIES
                        },
                        onSeeAll = { _, _ -> },
                        moving = !container.lowPower,
                        watched = container.watched,
                        myList = container.myList,
                        onMyList = {
                            goTo(Dest.MY_LIST)
                            myListFrom = Dest.DOCUMENTARIES
                        },
                    )
                    // The Holiday Collection: Christmas films and series together, in the library's rows.
                    Dest.CHRISTMAS -> {
                        BackHandler(enabled = !onMenuSide) { goTo(Dest.HOME) }
                        app.tvplayer.ui.vod.LibraryView(
                            kind = app.tvplayer.core.tmdb.Shelves.CHRISTMAS,
                            groups = emptyList(),
                            state = holidayState,
                            channels = container.channels,
                            metadata = container.metadata,
                            resume = emptyList(),
                            onResume = {},
                            onOpen = { row ->
                                openTitle(row)
                                filmsState.returnTo = Dest.CHRISTMAS
                                seriesState.returnTo = Dest.CHRISTMAS
                            },
                            onSeeAll = { _, _ -> },
                            moving = !container.lowPower,
                            watched = container.watched,
                            myList = container.myList,
                            onMyList = {
                                goTo(Dest.MY_LIST)
                                myListFrom = Dest.CHRISTMAS
                            },
                        )
                    }
                    Dest.MY_LIST -> TopInset {
                        BackHandler(enabled = myListFrom != null && !onMenuSide) {
                            val back = myListFrom ?: return@BackHandler
                            goTo(back)
                        }
                        MyListScreen(
                            myList = container.myList,
                            onOpenTitle = { item ->
                                scope.launch {
                                    val row = container.channels.findTitle(item.kind, item.name, item.url)
                                    if (row == null) {
                                        notice = "${item.name} isn't in your playlists any more."
                                    } else {
                                        openTitle(row)
                                        filmsState.returnTo = Dest.MY_LIST
                                        seriesState.returnTo = Dest.MY_LIST
                                    }
                                }
                            },
                            onWatchChannel = { key -> playKey(key) },
                            onBrowse = { goTo(Dest.FILMS) },
                            places = myListPlaces,
                        )
                    }
                    Dest.SPORT -> TopInset {
                        SportScreen(
                            scores = container.scores,
                            dead = deadChannels,
                            channels = container.channels,
                            reminders = reminderIds,
                            onWatch = { channel -> play(channel.variantIds.first(), channel.group) },
                            onRemind = { event, channel ->
                                setReminder(Reminder(channel.key, channel.name, channel.logo, event.title, event.start, event.stop, event.description))
                            },
                            onPlaylists = {
                                settingsStart = app.tvplayer.ui.settings.SettingsSection.PLAYLISTS
                                goTo(Dest.SETTINGS)
                            },
                        )
                    }
                    Dest.MOVIE_NIGHT -> TopInset {
                        MovieNightScreen(
                            state = movieNightState,
                            metadata = container.metadata,
                            watched = container.watched,
                            onHome = { goTo(Dest.HOME) },
                            onOpen = { row ->
                                holdFocus()
                                if (row.kind == ChannelEntity.KIND_SERIES) {
                                    seriesState.series = ChannelsRepository.asShow(row)
                                    seriesState.returnTo = Dest.MOVIE_NIGHT
                                    dest = Dest.SERIES
                                } else {
                                    filmsState.film = row
                                    filmsState.returnTo = Dest.MOVIE_NIGHT
                                    dest = Dest.FILMS
                                }
                            },
                        )
                    }
                    Dest.SEARCH -> TopInset { SearchScreen(
                        channels = container.channels,
                        metadata = container.metadata,
                        voiceToken = voiceToken,
                        memory = searchMemory,
                        reminders = reminderIds,
                        onProgramme = { found ->
                            val now = System.currentTimeMillis()
                            when {
                                now in found.programme.start until found.programme.stop -> playKey(found.channel.key)
                                found.programme.stop <= now -> openCatchup(found.channel, found.programme)
                                else -> toggleReminder(found.channel, found.programme)
                            }
                        },
                        onPerson = { chosen ->
                            holdFocus()
                            person = chosen
                        },
                        onOpen = { row ->
                            holdFocus()
                            when {
                                row.kind == ChannelEntity.KIND_LIVE -> play(row.id)
                                // Back from the series or film page returns to the search, not its category.
                                row.kind == ChannelEntity.KIND_SERIES -> {
                                    seriesState.series = ChannelsRepository.asShow(row)
                                    seriesState.returnTo = Dest.SEARCH
                                    dest = Dest.SERIES
                                }
                                row.kind == ChannelEntity.KIND_MOVIE -> {
                                    filmsState.film = row
                                    filmsState.returnTo = Dest.SEARCH
                                    dest = Dest.FILMS
                                }
                                else -> playVod(VodItem(row.url, row.name, row.logo, row.userAgent, row.referrer))
                            }
                        },
                    ) }
                    Dest.GUIDE -> TopInset {
                        GuideScreen(
                            channels = container.channels,
                            // Up and Down while watching stay in the category it was chosen from.
                            onPlay = { channel -> play(channel.variantIds.first(), guideMemory.group) },
                            reminders = reminderIds,
                            onRemind = { channel, programme -> toggleReminder(channel, programme) },
                            notWorking = deadChannels,
                            // Opens on the channel playing in the small picture, in the category last used.
                            watching = controller.current?.key?.takeIf { controller.vod == null && mode != PlayerMode.NONE },
                            memory = guideMemory,
                            settings = container.settings,
                            metadata = container.metadata,
                            onCatchup = { channel, programme -> openCatchup(channel, programme) },
                        )
                    }
                    Dest.SETTINGS -> TopInset {
                        SettingsScreen(
                            startSection = settingsStart.also { settingsStart = null },
                            startInside = remember { settingsInside.also { settingsInside = false } },
                            themeId = themeId,
                            onThemeChange = onThemeChange,
                            playlists = container.playlists,
                            settings = container.settings,
                            metadata = container.metadata,
                            updates = container.updates,
                            subtitles = container.subtitles,
                            backup = container.backup,
                            boxCopy = container.boxCopy,
                            sync = container.sync,
                            channels = container.channels,
                            check = container.channelCheck,
                            onWatch = { play(null) },
                            onGuide = { goTo(Dest.GUIDE) },
                            speedTest = speedTest,
                            onRunSpeedTest = { runSpeedTest() },
                        )
                    }
                }
                }
                }
                }
            }
            Sidebar(
                // The Holiday Collection opens from Home, so Home stays marked in the menu.
                selected = if (dest == Dest.CHRISTMAS) Dest.HOME else dest,
                onSelect = { chosen ->
                    if (dest != chosen) {
                        leavePages()
                        dest = chosen
                    }
                },
                onEnter = { runCatching { contentFocus.requestFocus() } },
                onWantIn = {
                    enterWanted[0] = true
                    enterAsked++
                },
                appName = stringResource(R.string.app_name),
                badged = if (updateReady != null) setOf(Dest.SETTINGS) else emptySet(),
                showingPicture = mode == PlayerMode.MINI,
                itemFocus = menuFocus,
                lastChannel = lastWatched?.name,
                inScreen = { contentFocused },
                returns = returns,
                modifier = Modifier
                    .offset { IntOffset(panelSlide.value.roundToPx(), 0) }
                    .onFocusChanged { menuFocused = it.hasFocus },
            )
            // Closed, the menu is a slim strip of its icons, in the margin the screens already leave.
            // (Drawn over the edge of the panel, which stays at the side of the screen.)
            if (!sidebarHidden) {
                app.tvplayer.ui.components.SidebarStrip(
                    selected = if (dest == Dest.CHRISTMAS) Dest.HOME else dest,
                    badged = if (updateReady != null) setOf(Dest.SETTINGS) else emptySet(),
                    shown = { (-panelSlide.value / (SidebarWidth - SidebarPeek)).coerceIn(0f, 1f).let { closed -> ((closed - 0.6f) / 0.4f).coerceIn(0f, 1f) } },
                )
            }
        }

        // If Skyfall closed unexpectedly last time, say why, so it can be reported and fixed.
        var crash by remember { mutableStateOf(app.tvplayer.CrashLog.read(context)) }
        dueReminder?.let { reminder ->
            ReminderPopup(
                reminder = reminder,
                onWatch = {
                    dueReminder = null
                    playKey(reminder.channelKey)
                },
                onDismiss = { dueReminder = null },
            )
        }

        // A newer build: offered once, after any reminder or crash report, and not over full-screen TV.
        updateReady?.let { update ->
            if (updateOffered != update.build && dueReminder == null && crash == null && mode != PlayerMode.FULL) {
                UpdatePopup(
                    build = update.build,
                    onUpdate = {
                        updateOffered = update.build
                        settingsStart = app.tvplayer.ui.settings.SettingsSection.UPDATES
                        leavePages()
                        dest = Dest.SETTINGS
                        container.updates.downloadAndInstall()
                    },
                    onLater = { updateOffered = update.build },
                )
            }
        }

        crash?.let { text ->
            CrashReport(text = text, onDismiss = {
                app.tvplayer.CrashLog.clear(context)
                crash = null
            })
        }

        SideEffect {
            controller.onSleep = {
                giveUpCatchup()
                controller.close()
                mode = PlayerMode.NONE
            }
        }
        if (mode != PlayerMode.NONE) {
            val colors = AppTheme.colors
            // (Ticks on episodes already watched, in the player's episode list.)
            CompositionLocalProvider(LocalWatched provides watchedMarks) {
            PlayerHost(
                controller = controller,
                subtitles = container.subtitles,
                metadata = container.metadata,
                intros = container.intros,
                backupPlayer = backupPlayerOn,
                smoothResizing = smoothResizingOn,
                matchFrameRate = matchFrameRateOn,
                subtitleLook = subtitleLook,
                mode = mode,
                onMinimise = { mode = PlayerMode.MINI },
                onExpand = { mode = PlayerMode.FULL },
                onClose = {
                    giveUpCatchup()
                    controller.close()
                    mode = PlayerMode.NONE
                },
                modifier = if (mode == PlayerMode.FULL) {
                    Modifier.fillMaxSize()
                } else {
                    // Sits in the picture space of the side panel and slides with it.
                    Modifier
                        // Slides with the panel, so it stays in its place in the menu.
                        .offset { IntOffset((panelSlide.value + SidebarPictureSide).roundToPx(), SidebarPictureTop.roundToPx()) }
                        .size(width = SidebarPictureWidth, height = SidebarPictureHeight)
                        .border(width = 1.dp, color = colors.glassBorder)
                        .onFocusChanged { pictureFocused = it.hasFocus }
                },
            )
            }
        }
        // (After the player, so it shows over what's playing: it used to be drawn behind it and never seen.
        // At the top there, clear of the banner and the controls.)
        notice?.let { text ->
            val watching = mode == PlayerMode.FULL
            Box(
                modifier = Modifier
                    .align(if (watching) Alignment.TopCenter else Alignment.BottomCenter)
                    .padding(top = if (watching) 28.dp else 0.dp, bottom = if (watching) 0.dp else 28.dp)
                    .clip(RoundedCornerShape(app.tvplayer.ui.components.Dimens.cardCorner))
                    .background(AppTheme.colors.scrim)
                    .padding(horizontal = 18.dp, vertical = 10.dp),
            ) {
                Label(text = text, style = AppType.body)
            }
        }
        // A trailer, over everything; the channel behind goes quiet while it plays.
        trailerId?.let { id ->
            DisposableEffect(id) {
                val before = controller.player.volume
                controller.player.volume = 0f
                onDispose { controller.player.volume = before }
            }
            app.tvplayer.ui.vod.TrailerPlayer(
                youtubeId = id,
                onClose = { trailerId = null },
            )
        }
        // Once it has gone, focus back on the Trailer button (a frame later, so nothing else takes it).
        LaunchedEffect(trailerId) {
            if (trailerId == null) {
                val closed = afterTrailer ?: return@LaunchedEffect
                afterTrailer = null
                withFrameNanos { }
                withFrameNanos { }
                closed()
            }
        }
        // Holding OK on a tile on Home or Recents: its quick actions.
        heldTile?.let { tile ->
            TileActions(
                tile = tile,
                favourite = tile.channelKey?.let { it in favouriteKeys } == true,
                onFavourite = { key -> scope.launch { container.channels.toggleFavourite(key) } },
                onForget = { key -> scope.launch { container.channels.forgetWatched(key) } },
                onRemoveResume = { url -> scope.launch { container.channels.clearProgress(url) } },
                onStartOver = { item ->
                    if (dest == Dest.HOME) homePlaces.openHeld() else if (dest == Dest.RECENTS) recentsPlaces.openHeld()
                    playVod(item.copy(fromStart = true))
                },
                onDismiss = { heldTile = null },
            )
        }
        // Opening in the Christmas theme: the snowy logo for a moment, over everything (it takes no keys).
        if (christmasSplash == true && mode != PlayerMode.FULL) ChristmasSplashLayer { christmasSplash = false }
    }
}

@Composable
private fun ChristmasSplashLayer(onDone: () -> Unit) = app.tvplayer.ui.theme.ChristmasSplash(onDone)

/** Space above screens without full-bleed artwork. Home, Films and Series run their artwork to the top edge. */
@Composable
private fun TopInset(content: @Composable () -> Unit) {
    // In the Christmas theme every page has the fairy lights along its top, as Home and the films and
    // series pages do, with room made under them so they never sit over the page's own heading.
    val festive = app.tvplayer.ui.theme.LocalFestive.current.on
    Box(modifier = Modifier.fillMaxSize()) {
        Box(modifier = Modifier.fillMaxSize().padding(top = if (festive) 34.dp else 14.dp)) { content() }
        if (festive) {
            app.tvplayer.ui.theme.FairyLights(Modifier.align(Alignment.TopCenter).fillMaxWidth().height(34.dp))
        }
    }
}

/**
 * Holding OK on a Home or Recents tile: for a channel, favourite it or take it off Recent channels; for a
 * film or episode part-watched, start it over or take it off Continue watching; for a suggested title, My
 * list and watched (as holding OK on a poster). One press each, without opening anything first.
 */
@Composable
private fun TileActions(
    tile: Tile,
    favourite: Boolean,
    onFavourite: (String) -> Unit,
    onForget: (String) -> Unit,
    onRemoveResume: (String) -> Unit,
    onStartOver: (VodItem) -> Unit,
    onDismiss: () -> Unit,
) {
    val open = tile.open
    if (open != null) {
        app.tvplayer.ui.vod.TitleActionsDialog(row = open, onDismiss = onDismiss)
        return
    }
    val buttons = buildList {
        tile.channelKey?.let { key ->
            add(app.tvplayer.ui.components.DialogButton(if (favourite) "Remove from favourites" else "★ Add to favourites") { onFavourite(key); onDismiss() })
            add(app.tvplayer.ui.components.DialogButton("Remove from Recent channels") { onForget(key); onDismiss() })
        }
        tile.vod?.let { item ->
            add(app.tvplayer.ui.components.DialogButton("Start over") { onDismiss(); onStartOver(item) })
            add(app.tvplayer.ui.components.DialogButton("Remove from Continue watching") { onRemoveResume(item.url); onDismiss() })
        }
        add(app.tvplayer.ui.components.DialogButton("Cancel", onClick = onDismiss))
    }
    if (buttons.size == 1) {
        LaunchedEffect(Unit) { onDismiss() }
        return
    }
    app.tvplayer.ui.components.AppDialog(title = tile.title, overline = "QUICK ACTIONS", buttons = buttons, onDismiss = onDismiss)
}
