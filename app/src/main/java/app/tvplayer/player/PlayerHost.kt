package app.tvplayer.player

import app.tvplayer.ui.components.glass
import app.tvplayer.data.SubtitleLook
import app.tvplayer.core.display.FrameRateMatch
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView
import androidx.compose.foundation.border
import androidx.compose.runtime.mutableIntStateOf
import app.tvplayer.core.intro.IntroSegments
import app.tvplayer.core.intro.IntroDb
import app.tvplayer.data.IntroRepository
import app.tvplayer.data.db.ChannelEntity
import app.tvplayer.data.db.MetadataEntity
import app.tvplayer.data.MetadataRepository
import androidx.media3.ui.SubtitleView
import androidx.media3.ui.CaptionStyleCompat
import app.tvplayer.data.SubtitlesRepository
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import app.tvplayer.core.channels.Quality
import app.tvplayer.core.live.LineupChannel
import app.tvplayer.core.live.Reconnect
import app.tvplayer.data.db.ProgrammeEntity
import app.tvplayer.ui.components.ProgressLine
import app.tvplayer.ui.components.clockTime
import app.tvplayer.ui.components.FocusSurface
import app.tvplayer.ui.components.Label
import app.tvplayer.ui.components.Logo
import app.tvplayer.ui.theme.AppTheme
import app.tvplayer.ui.theme.AppType
import kotlinx.coroutines.delay

enum class PlayerMode { NONE, FULL, MINI }

/**
 * The video, full screen or as the small picture in the bottom-right corner while browsing.
 * The same video surface is kept when switching between the two, so playback carries on.
 */
@OptIn(UnstableApi::class)
@Composable
fun PlayerHost(
    controller: LivePlayerController,
    subtitles: SubtitlesRepository,
    metadata: MetadataRepository,
    intros: IntroRepository,
    mode: PlayerMode,
    onMinimise: () -> Unit,
    onExpand: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    /** Switch to the backup player by itself when the normal one can't play a stream. */
    backupPlayer: Boolean = true,
    /** Draw the video as part of the screen (Settings › Player › Picture), not on its own layer. */
    smoothResizing: Boolean = false,
    /** Switch the TV to a refresh rate that suits the video. */
    matchFrameRate: Boolean = false,
    subtitleLook: SubtitleLook = SubtitleLook(),
) {
    MatchRefreshRate(fps = controller.frameRate, on = matchFrameRate && mode == PlayerMode.FULL, channelKey = controller.current?.key ?: controller.vod?.url)
    // The backup player takes over when the normal player gives up, once per channel or film.
    var backup by remember { mutableStateOf<BackupStream?>(null) }
    var backupFor by remember { mutableStateOf<String?>(null) }
    val triedBackup = remember { HashSet<String>() }
    val playingKey = controller.vod?.url ?: controller.current?.key
    LaunchedEffect(controller.status, playingKey, mode) {
        if (!backupPlayer || mode != PlayerMode.FULL || backup != null) return@LaunchedEffect
        if (controller.status != PlaybackStatus.Failed || playingKey == null || playingKey in triedBackup) return@LaunchedEffect
        // With no internet it could do no better, and it would then be left with it: it's started again when the network's back.
        if (controller.waitForInternet()) {
            while (controller.waitForInternet()) delay(2_000)
            delay(5_000)
        }
        triedBackup += playingKey
        val stream = controller.backupStream() ?: return@LaunchedEffect
        controller.releaseForBackup()
        backupFor = playingKey
        backup = stream
    }
    // Or when asked for from a film's controls, to compare how the two players show it.
    LaunchedEffect(controller.backupWanted, mode) {
        if (controller.backupWanted == 0 || backup != null || mode != PlayerMode.FULL) return@LaunchedEffect
        // Used once: whatever plays next starts in the normal player again.
        controller.backupTaken()
        val stream = controller.backupStream() ?: return@LaunchedEffect
        playingKey?.let { triedBackup += it }
        controller.releaseForBackup()
        backupFor = playingKey
        backup = stream
    }
    // Something else started playing (another episode, film or channel): the backup player steps aside.
    LaunchedEffect(backup) { backupFor = if (backup != null) playingKey else null }
    LaunchedEffect(playingKey) {
        if (backup != null && backupFor != null && playingKey != backupFor) backup = null
        // Once per visit to a channel or film: going back to one later, it may be tried again.
        triedBackup.retainAll { it == playingKey }
    }
    // Playing properly again, so the backup player is there again if it stops later.
    LaunchedEffect(controller.status) { if (controller.status == PlaybackStatus.Playing) triedBackup.clear() }
    // The network came back while the backup player had the stream: opened again from where it was.
    LaunchedEffect(controller.networkToken) {
        val stream = backup
        if (controller.networkToken > 0 && stream != null) {
            backup = (controller.backupStream() ?: stream).copy(opened = stream.opened + 1)
        }
    }
    Box(
        modifier = modifier
            .background(Color.Black)
            // In the sleep timer's last minute, any button keeps watching.
            .onPreviewKeyEvent { event ->
                if (controller.sleepWarning && event.type == KeyEventType.KeyDown) {
                    controller.cancelSleep()
                    true
                } else {
                    false
                }
            },
    ) {
        // A new view when the setting changes: the kind of surface is fixed once a view is made.
        androidx.compose.runtime.key(smoothResizing) { AndroidView(
            factory = { context ->
                val made = android.view.LayoutInflater.from(context)
                    .inflate(if (smoothResizing) app.tvplayer.R.layout.player_view_texture else app.tvplayer.R.layout.player_view_surface, null) as PlayerView
                made.apply {
                    useController = false
                    // Android 14 (the Google TV Streamer) can show the video a frame out of step with the
                    // rest of the screen when it changes size; Media3's fix for that, for the usual layer.
                    if (!smoothResizing) setEnableComposeSurfaceSyncWorkaround(true)
                    setShutterBackgroundColor(android.graphics.Color.BLACK)
                    // Hold the last picture while the next channel starts, instead of flashing black.
                    setKeepContentOnPlayerReset(true)
                    // The TV stays awake while something plays; paused, it may sleep as usual.
                    keepScreenOn = controller.player.isPlaying
                    val awake = object : androidx.media3.common.Player.Listener {
                        override fun onIsPlayingChanged(isPlaying: Boolean) {
                            keepScreenOn = isPlaying
                        }
                    }
                    controller.player.addListener(awake)
                    tag = awake
                    // Focus stays with the Compose screens, never inside the video view.
                    isFocusable = false
                    descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                    player = controller.player
                    // Subtitles are drawn by Skyfall (SubtitleOverlay), in the look chosen in Settings.
                    subtitleView?.visibility = android.view.View.GONE
                }
            },
            // Zoom or stretch, as chosen for what's playing (Picture in the controls); the small picture always shows it whole.
            update = { view ->
                view.resizeMode = when (if (mode == PlayerMode.FULL) controller.pictureFit else PictureFit.WHOLE) {
                    PictureFit.WHOLE -> androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT
                    PictureFit.ZOOM -> androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                    PictureFit.STRETCH -> androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FILL
                }
            },
            onRelease = { view ->
                (view.tag as? androidx.media3.common.Player.Listener)?.let(controller.player::removeListener)
                view.player = null
            },
            modifier = Modifier.fillMaxSize(),
        ) }

        if (mode == PlayerMode.FULL) SubtitleOverlay(cues = controller.cues, look = subtitleLook)
        if (mode == PlayerMode.FULL && controller.vod != null) {
            VodLayer(controller = controller, subtitles = subtitles, metadata = metadata, intros = intros, covered = backup != null, onClose = onClose)
        } else if (mode == PlayerMode.FULL) {
            FullScreenLayer(controller = controller, subtitles = subtitles, covered = backup != null, onMinimise = onMinimise, onClose = onClose)
        } else {
            MiniLayer(onExpand = onExpand)
        }
        // The sound or the subtitles being moved, over the picture as it plays.
        LaunchedEffect(playingKey, mode, backup != null) { controller.stopAdjusting() }
        controller.adjusting?.takeIf { mode == PlayerMode.FULL }?.let { what ->
            val sound = what == Adjusting.SOUND
            SyncBar(
                what = what,
                ms = if (sound) controller.audioDelayMs else controller.subtitleDelayMs,
                most = if (sound) controller.mostSound else controller.mostSubtitles,
                keptFor = if (controller.vod != null) "kept for this film or series" else "kept for this channel",
                onReset = when {
                    sound -> if (controller.soundIsOwn) controller::resetAudioDelay else null
                    controller.subtitleDelayMs != 0 -> ({ controller.changeSubtitleDelay(-controller.subtitleDelayMs) })
                    else -> null
                },
                onMove = { by -> if (sound) controller.changeAudioDelay(by) else controller.changeSubtitleDelay(by) },
                onMediaKey = { event -> mediaKey(event, controller) },
                onDone = { controller.stopAdjusting() },
                modifier = Modifier.align(Alignment.TopCenter),
            )
        }
        if (controller.sleepWarning && mode == PlayerMode.FULL) {
            SleepWarning(modifier = Modifier.align(Alignment.TopEnd).padding(28.dp))
        }
        backup?.takeIf { mode == PlayerMode.FULL }?.let { stream ->
            // (It counts from where its stream starts, which for a past programme is part-way in.)
            val base = remember(stream) { controller.backupBase }
            BackupPlayerLayer(
                firstProblem = controller.problem?.headline,
                subtitleLook = subtitleLook,
                stream = stream,
                onZap = if (stream.live) { delta: Int ->
                    backup = null
                    controller.zap(delta)
                } else {
                    null
                },
                onClose = {
                    backup = null
                    onClose()
                },
                onPlace = { at, length -> if (at > 0) controller.backupAt(base + at, length) },
                onFrameRate = { fps -> controller.backupFrameRate(fps) },
                onPictureShown = { played -> controller.backupShowsPicture(played) },
                // Nor could it: another copy of the film, if there is one.
                onCouldNot = { controller.backupCouldNot().also { moved -> if (moved) backup = null } },
                // At the end of an episode, on to the next, as with the normal player.
                onEnded = {
                    if (controller.hasNextEpisode) {
                        backup = null
                        controller.autoNext()
                    } else {
                        backup = null
                        onClose()
                    }
                },
                // A film or episode can go back to the normal player from where it got to.
                onNormalPlayer = if (stream.live) null else { atMs: Long ->
                    backup = null
                    controller.returnFromBackup(base + atMs)
                },
            )
        }
    }
}

/**
 * The remote's Play, Pause, Rewind and Forward keys (and Next and Previous, in a series), which do the same
 * whatever's on the screen: over the picture, the controls, the channel list, or the menu with the small
 * picture playing. True if it was one of them.
 */
internal fun mediaKey(event: KeyEvent, controller: LivePlayerController): Boolean {
    val pressed = event.type == KeyEventType.KeyDown
    val once = pressed && event.nativeKeyEvent.repeatCount == 0
    val item = controller.vod
    // Catch-up can only be asked for from a whole minute, so its quick skips are a minute.
    val skip = if (item == null) LIVE_SKIP_MILLIS else if (item.catchup) CATCHUP_SKIP_MILLIS else SKIP_MILLIS
    when (event.key) {
        Key.MediaPlayPause -> if (once) controller.togglePause()
        Key.MediaPlay -> if (once) controller.play()
        Key.MediaPause -> if (once) controller.pause()
        Key.MediaRewind -> if (pressed && (item != null || controller.liveSeekable || controller.canRewindIntoCatchup)) controller.seekBy(-skip)
        Key.MediaFastForward -> if (pressed && (item != null || controller.liveSeekable)) controller.seekBy(skip)
        // (Held, they ran through several episodes.)
        Key.MediaNext -> if (item == null) return false else if (once) controller.skipEpisode(+1)
        Key.MediaPrevious -> if (item == null) return false else if (once) controller.skipEpisode(-1)
        else -> return false
    }
    return true
}

@Composable
private fun FullScreenLayer(
    controller: LivePlayerController,
    subtitles: SubtitlesRepository,
    /** The backup player is over it, and has the keys. */
    covered: Boolean,
    onMinimise: () -> Unit,
    onClose: () -> Unit,
) {
    var listOpen by remember { mutableStateOf(false) }
    var controlsOpen by remember { mutableStateOf(false) }
    val surfaceFocus = remember { FocusRequester() }
    // Up and Down show what's on other channels while this one keeps playing; OK switches.
    var browsing by remember { mutableStateOf<LineupChannel?>(null) }
    var browseToken by remember { mutableIntStateOf(0) }
    LaunchedEffect(browsing?.key, browseToken) {
        if (browsing == null) return@LaunchedEffect
        delay(BROWSE_MILLIS)
        browsing = null
    }
    fun browse(delta: Int) {
        browsing = controller.neighbour(browsing, delta)?.takeIf { it.key != controller.current?.key || browsing != null }
        browseToken++
    }

    // A short note at the top right (a favourite added, back to the last channel).
    var notice by remember { mutableStateOf<String?>(null) }
    var noticeToken by remember { mutableIntStateOf(0) }
    LaunchedEffect(noticeToken) {
        if (notice == null) return@LaunchedEffect
        delay(NOTICE_MILLIS)
        notice = null
    }
    fun say(text: String) {
        notice = text
        noticeToken++
    }
    // Right shows the banner; Right again while it's up jumps back to the last channel.
    // (Starts long ago, so the first Right only ever shows the banner.)
    val lastRight = remember { longArrayOf(Long.MIN_VALUE / 2) }
    // Holding OK (rather than pressing it) makes the channel a favourite, or not.
    val okHeld = remember { booleanArrayOf(false) }
    val okDown = remember { booleanArrayOf(false) }

    // Back from full screen shrinks the picture; with nothing playing it just closes.
    BackHandler { if (controller.current == null) onClose() else onMinimise() }
    BackHandler(enabled = browsing != null) { browsing = null }

    // (While the sound or subtitles are being moved, the bar at the top has the keys.)
    val adjusting = controller.adjusting != null
    LaunchedEffect(listOpen, controlsOpen, adjusting, covered) {
        if (!listOpen && !controlsOpen && !adjusting && !covered) runCatching { surfaceFocus.requestFocus() }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .focusRequester(surfaceFocus)
            .onKeyEvent { event ->
                // While the channel list or the controls are open, they handle the keys.
                if (listOpen || controlsOpen || adjusting) return@onKeyEvent false
                val ok = event.key == Key.DirectionCenter || event.key == Key.Enter || event.key == Key.NumPadEnter
                // OK, when not choosing a channel from the banner: acted on when let go, so holding it can
                // mean something else (favourite).
                if (ok && browsing == null) {
                    val native = event.nativeKeyEvent
                    when (event.type) {
                        KeyEventType.KeyDown -> if (native.repeatCount == 0) {
                            okDown[0] = true
                            okHeld[0] = false
                        } else if (okDown[0] && !okHeld[0]) {
                            okHeld[0] = true
                            controller.current?.let { channel ->
                                val was = channel.key in controller.favourites
                                controller.toggleFavourite(channel)
                                say(if (was) "Removed ${channel.name} from favourites" else "★ ${channel.name} added to favourites")
                            }
                        }
                        KeyEventType.KeyUp -> if (okDown[0]) {
                            okDown[0] = false
                            if (!okHeld[0]) {
                                if (controller.status == PlaybackStatus.Failed || controller.status is PlaybackStatus.LiveIdle) controller.retry() else controlsOpen = true
                            }
                            okHeld[0] = false
                        }
                    }
                    return@onKeyEvent true
                }
                if (mediaKey(event, controller)) return@onKeyEvent true
                if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                val browsed = browsing
                if (browsed != null) {
                    when (event.key) {
                        Key.DirectionUp -> browse(+1)
                        Key.DirectionDown -> browse(-1)
                        Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                            browsing = null
                            if (browsed.key != controller.current?.key) controller.tune(browsed)
                        }
                        Key.DirectionLeft, Key.DirectionRight -> browsing = null
                        else -> return@onKeyEvent false
                    }
                    return@onKeyEvent true
                }
                when (event.key) {
                    Key.DirectionUp -> {
                        browse(+1)
                        true
                    }
                    Key.DirectionDown -> {
                        browse(-1)
                        true
                    }
                    // The remote's channel buttons (where it has them) still switch straight away.
                    Key.ChannelUp -> {
                        controller.zap(+1)
                        true
                    }
                    Key.ChannelDown -> {
                        controller.zap(-1)
                        true
                    }
                    // (OK, opening the player controls, is handled above, when it's let go.)
                    // Left opens the channel list.
                    Key.DirectionLeft -> {
                        if (!controller.lineup.isEmpty) listOpen = true
                        true
                    }
                    // (Two presses, not one held: a recording skipped to its end by holding Right comes here.)
                    Key.DirectionRight -> if (event.nativeKeyEvent.repeatCount > 0) true else {
                        val now = android.os.SystemClock.uptimeMillis()
                        val before = controller.previousChannel
                        if (now - lastRight[0] < AGAIN_MILLIS && before != null && controller.backToPrevious()) {
                            say("Back to ${before.name}")
                            lastRight[0] = Long.MIN_VALUE / 2
                        } else {
                            lastRight[0] = now
                            controller.showBanner()
                        }
                        true
                    }
                    Key.Info -> {
                        controller.showBanner()
                        true
                    }
                    // The remote's Last (or Recall) key, where it has one.
                    Key.LastChannel -> {
                        val before = controller.previousChannel
                        if (before != null && controller.backToPrevious()) say("Back to ${before.name}")
                        true
                    }
                    // The remote's Guide key, where it has one: the guide, as Back does.
                    Key.Guide -> {
                        if (event.nativeKeyEvent.repeatCount == 0) onMinimise()
                        true
                    }
                    else -> false
                }
            }
            .focusProperties { canFocus = !listOpen && !controlsOpen && !adjusting }
            .focusable(),
    ) {
        val browsed = browsing
        if (browsed != null) {
            BrowseBanner(controller = controller, channel = browsed, modifier = Modifier.align(Alignment.BottomCenter))
        } else if (!controlsOpen && !adjusting) {
            InfoBanner(controller = controller, modifier = Modifier.align(Alignment.BottomCenter))
        }
        StatusMessage(status = controller.status, problem = controller.problem, film = controller.vod != null, modifier = Modifier.align(Alignment.Center))
        notice?.let { text ->
            Label(
                text = text,
                style = AppType.label,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 28.dp, end = 32.dp)
                    .glass(AppTheme.colors.card, RoundedCornerShape(50))
                    .padding(horizontal = 14.dp, vertical = 6.dp),
            )
        }

        val channel = controller.current
        if (controlsOpen && channel != null) {
            PlayerControls(
                controller = controller,
                subtitles = subtitles,
                info = { LiveInfo(controller) },
                onChannels = if (controller.lineup.isEmpty) null else ({ controlsOpen = false; listOpen = true }),
                onHide = { controlsOpen = false },
            )
        }

        if (listOpen) {
            ChannelListOverlay(
                controller = controller,
                onDismiss = { listOpen = false },
                onPick = { channel ->
                    if (channel.key != controller.current?.key) controller.tune(channel)
                    listOpen = false
                },
                modifier = Modifier.align(Alignment.CenterEnd),
            )
        }
    }
}

/** Controls for a film or episode: OK pauses, Left and Right skip 10 seconds, Back stops and saves the place. */
@Composable
private fun VodLayer(
    controller: LivePlayerController,
    subtitles: SubtitlesRepository,
    metadata: MetadataRepository,
    intros: IntroRepository,
    /** The backup player is over it, and has the keys. */
    covered: Boolean,
    onClose: () -> Unit,
) {
    val colors = AppTheme.colors
    val item = controller.vod ?: return
    val focus = remember { FocusRequester() }
    var visible by remember { mutableStateOf(true) }
    var controlsOpen by remember { mutableStateOf(false) }
    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0L) }
    var playing by remember { mutableStateOf(true) }

    BackHandler { onClose() }
    // The controls are up, or the bar for moving the sound or subtitles: that has the keys, and the rest keeps clear.
    val busy = controlsOpen || controller.adjusting != null
    // (And taken back when the backup player goes, which had them.)
    LaunchedEffect(busy, covered) { if (!busy && !covered) runCatching { focus.requestFocus() } }

    // Skip intro / recap and an early Up next, from TheIntroDB's timings.
    // Asked again once the length is known (SkipDB matches timings to the file's length).
    val known = duration > 0
    val segments by produceState(IntroSegments(), item.url, known) { value = intros.segments(item, duration) }
    val offered = IntroDb.offer(segments, position, duration)
    // Back closes the offer for as long as that intro (or recap) lasts. Going back to it another time offers it again.
    var skipClosed by remember(item.url) { mutableStateOf<String?>(null) }
    LaunchedEffect(offered?.label, item.url) { if (offered?.label != skipClosed) skipClosed = null }
    val skip = offered?.takeIf { !busy && it.label != skipClosed }
    val nextTitle = controller.nextEpisodeTitle
    var upNextDismissed by remember(item.url) { mutableStateOf(false) }
    // Without TheIntroDB's credits time, Up next shows for an episode's last half minute.
    val creditsKnown = IntroDb.creditsStart(segments, duration)
    // Stopping at the credits counts as having finished it.
    LaunchedEffect(creditsKnown, item.url) { controller.creditsAt = creditsKnown }
    val creditsAt = creditsKnown
        ?: duration.takeIf { it > MIN_EPISODE_FOR_UP_NEXT_MILLIS }?.let { it - LATE_UP_NEXT_MILLIS }
    val upNext = !busy && !upNextDismissed && nextTitle != null && creditsAt != null &&
        position >= creditsAt && controller.status == PlaybackStatus.Playing &&
        // Paused in the credits: no countdown into the next episode until it plays again.
        playing
    var upNextSeconds by remember { mutableIntStateOf(UP_NEXT_SECONDS) }
    LaunchedEffect(upNext) {
        if (!upNext) return@LaunchedEffect
        // Its server made ready, so it starts as the countdown ends.
        controller.readyNext()
        for (seconds in UP_NEXT_SECONDS downTo 1) {
            upNextSeconds = seconds
            delay(1_000)
        }
        controller.autoNext()
    }
    // Back while Skip intro shows closes just that: OK then opens the controls, and Back again stops as usual.
    BackHandler(enabled = skip != null && !upNext && !covered && controller.status != PlaybackStatus.Failed) { skipClosed = skip?.label }
    // Back while Up next shows keeps watching the credits.
    BackHandler(enabled = upNext) { upNextDismissed = true }
    LaunchedEffect(controller.controlsToken) {
        // A skip shows on the bar as it's pressed, not when the bar next looks (up to half a second later).
        position = controller.mediaPosition()
        duration = controller.mediaDuration()
        visible = true
        delay(BANNER_MILLIS)
        visible = false
    }
    // How smoothly the picture is actually shown: frames shown each second, against the TV's
    // refresh rate, and frames the box dropped or skipped (for the banner's picture line).
    var pictureLine by remember(item.url) { mutableStateOf<String?>(null) }
    val view = androidx.compose.ui.platform.LocalView.current
    LaunchedEffect(Unit) {
        var lastRendered = -1
        var lastAt = 0L
        while (true) {
            position = controller.mediaPosition()
            duration = controller.mediaDuration()
            playing = controller.player.isPlaying
            val counters = controller.player.videoDecoderCounters
            val now = android.os.SystemClock.uptimeMillis()
            if (counters != null && playing) {
                counters.ensureUpdated()
                val rendered = counters.renderedOutputBufferCount
                if (lastRendered in 0..rendered && now - lastAt >= 2_000) {
                    val shown = (rendered - lastRendered) * 1000f / (now - lastAt)
                    val hz = view.display?.refreshRate
                    pictureLine = listOfNotNull(
                        "Showing ${"%.1f".format(java.util.Locale.UK, shown)} frames a second",
                        hz?.let { "TV at ${"%.2f".format(java.util.Locale.UK, it).removeSuffix("0").removeSuffix("0").removeSuffix(".")} Hz" },
                        "${counters.droppedBufferCount} dropped, ${counters.skippedOutputBufferCount} skipped",
                    ).joinToString(" · ")
                }
                if (lastRendered < 0 || now - lastAt >= 2_000 || rendered < lastRendered) {
                    lastRendered = rendered
                    lastAt = now
                }
            } else {
                lastRendered = -1
            }
            delay(500)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .focusRequester(focus)
            .onKeyEvent { event ->
                if (busy) return@onKeyEvent false
                if (mediaKey(event, controller)) return@onKeyEvent true
                if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                when (event.key) {
                    // OK opens the controls (pause, skip, subtitles, audio, next episode).
                    // (Once a press: held, it could skip an intro, open the controls and pause, one after the other.)
                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> if (event.nativeKeyEvent.repeatCount > 0) true else {
                        when {
                            controller.status == PlaybackStatus.Failed -> controller.retry()
                            controller.status is PlaybackStatus.UpNext || controller.status is PlaybackStatus.StillWatching || upNext -> controller.skipEpisode(+1)
                            skip != null -> controller.seekTo(skip.toMs)
                            else -> controlsOpen = true
                        }
                        true
                    }
                    // Catch-up can only be asked for from a whole minute, so its quick skips are a minute.
                    Key.DirectionLeft -> {
                        controller.seekBy(if (item.catchup) -CATCHUP_SKIP_MILLIS else -SKIP_MILLIS)
                        true
                    }
                    Key.DirectionRight -> {
                        controller.seekBy(if (item.catchup) CATCHUP_SKIP_MILLIS else SKIP_MILLIS)
                        true
                    }
                    Key.DirectionUp, Key.DirectionDown, Key.Info -> {
                        if (event.key == Key.DirectionUp && controller.status is PlaybackStatus.StillWatching) {
                            // Carry on with this one: to its very end, rather than straight on to the next again.
                            upNextDismissed = true
                            controller.togglePause()
                        } else {
                            controlsOpen = true
                        }
                        true
                    }
                    else -> false
                }
            }
            .focusProperties { canFocus = !busy }
            .focusable(),
    ) {
        StatusMessage(status = controller.status, problem = controller.problem, film = controller.vod != null, modifier = Modifier.align(Alignment.Center))
        if (skip != null && !upNext) {
            SkipPill(
                label = skip.label,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 48.dp, bottom = 110.dp),
            )
        }
        if (upNext && nextTitle != null) {
            UpNextCard(
                title = nextTitle,
                seconds = upNextSeconds,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 48.dp, bottom = 110.dp),
            )
        }
        if (controlsOpen) {
            val details by produceState<MetadataEntity?>(null, item.url) {
                if (item.catchup) return@produceState
                val episode = app.tvplayer.core.subtitles.OpenSubtitles.seasonEpisode(item.title)
                value = if (episode != null) {
                    metadata.lookup(item.title.substringBefore(" · "), ChannelEntity.KIND_SERIES)
                } else {
                    metadata.lookupPlayed(item.title, ChannelEntity.KIND_MOVIE)
                }
            }
            PlayerControls(
                controller = controller,
                subtitles = subtitles,
                info = { VodInfo(app.tvplayer.ui.components.Names.withEpisode(item.title), details) },
                onChannels = null,
                onHide = { controlsOpen = false },
            )
        }
        AnimatedVisibility(
            visible = !busy && (visible || !playing),
            enter = fadeIn(androidx.compose.animation.core.tween(QUICK_FADE_MILLIS)),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, colors.scrim)))
                    .padding(start = 48.dp, end = 48.dp, top = 48.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Label(text = app.tvplayer.ui.components.Names.withEpisode(item.title), style = AppType.headline)
                // What's playing: picture size and frame rate, HDR, sound, and any trouble decoding it.
                controller.versionNotice?.let { notice -> Label(text = notice, style = AppType.label, color = colors.accent, maxLines = 2) }
                controller.streamInfo?.let { info -> Label(text = info, style = AppType.label, color = colors.textDim, maxLines = 3) }
                pictureLine?.let { line -> Label(text = line, style = AppType.label, color = colors.textDim, maxLines = 1) }
                val fraction = if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(Color.White.copy(alpha = 0.25f)),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(fraction)
                            .background(colors.accent),
                    )
                }
                Row(modifier = Modifier.fillMaxWidth()) {
                    Label(
                        text = "${playTime(position)} / ${if (duration > 0) playTime(duration) else "--:--"}" +
                            // When it'll finish at this rate (films and episodes; catch-up has its programme times).
                            (if (duration > position && !item.catchup) "  ·  Ends at ${app.tvplayer.ui.components.clockTime(System.currentTimeMillis() + ((duration - position) / controller.speed).toLong())}" else "") +
                            (if (controller.speed != 1f) "  ·  " + speedLabel(controller.speed) else ""),
                        style = AppType.label,
                        color = colors.textDim,
                    )
                    Box(modifier = Modifier.weight(1f))
                    Label(
                        text = if (skip != null && !upNext) "OK to ${skip.label.replaceFirstChar { it.lowercase() }} · Back to close" else (if (position > 10_000 && controller.episodes.isEmpty()) "OK then ▼: from the start · " else "") + if (playing) "OK for controls · Left/Right skip ${if (item.catchup) "1 min" else "10 s"} · Back to stop" else "Paused · OK for controls",
                        style = AppType.label,
                        color = colors.textDim,
                    )
                }
            }
        }
    }
}

private fun playTime(millis: Long): String {
    val totalSeconds = millis / 1000
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) "%d:%02d:%02d".format(hours, minutes, seconds) else "%d:%02d".format(minutes, seconds)
}

@Composable
private fun MiniLayer(onExpand: () -> Unit) {
    val colors = AppTheme.colors
    FocusSurface(
        onClick = onExpand,
        modifier = Modifier.fillMaxSize(),
        shape = RoundedCornerShape(0.dp),
        container = Color.Transparent,
        focusedContainer = Color.White.copy(alpha = 0.06f),
        focusScale = 1f,
    ) { focused ->
        Box(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Transparent, colors.scrim)))
                .padding(horizontal = 9.dp, vertical = 6.dp),
        ) {
            Label(
                text = if (focused) "OK for full screen" else "Hold Back for full screen",
                style = AppType.caption,
                color = colors.textDim,
            )
        }
    }
}

@Composable
private fun InfoBanner(controller: LivePlayerController, modifier: Modifier = Modifier) {
    val colors = AppTheme.colors
    val channel = controller.current ?: return
    var visible by remember { mutableStateOf(false) }

    LaunchedEffect(controller.bannerToken) {
        visible = true
        delay(BANNER_MILLIS)
        visible = false
    }

    val row = controller.playingRow
    val quality = row?.let { r -> Quality.entries.firstOrNull { it.rank == r.quality }?.label?.takeIf { it.isNotEmpty() } }
    val onBackup = row != null && row.id != channel.variantIds.firstOrNull()
    val details = listOfNotNull(
        channel.group,
        quality,
        controller.streamInfo,
        if (onBackup) "Backup copy" else null,
    ).joinToString(" · ")

    AnimatedVisibility(visible = visible, enter = fadeIn(androidx.compose.animation.core.tween(QUICK_FADE_MILLIS)), exit = fadeOut(), modifier = modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Transparent, colors.scrim)))
                .padding(start = 48.dp, end = 48.dp, top = 48.dp, bottom = 28.dp),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Logo(url = channel.logo, modifier = Modifier.size(56.dp))
                Column(verticalArrangement = Arrangement.spacedBy(3.dp), modifier = Modifier.weight(1f)) {
                    Label(text = "${channel.number}  ${channel.name}", style = AppType.headline)
                    NowNextLines(controller.nowNext)
                    if (details.isNotEmpty()) {
                        Label(text = details, style = AppType.caption, color = colors.textDim)
                    }
                    // The quickest ways about, said once the banner's up.
                    val back = controller.previousChannel?.takeIf { it.key != channel.key }
                    Label(
                        text = listOfNotNull(
                            if (controller.restartFrom != null) "OK then ▼: watch from the start" else null,
                            back?.let { "▶ again: back to ${it.name}" },
                            if (channel.key in controller.favourites) "★ Favourite · hold OK to remove" else "Hold OK: favourite",
                        ).joinToString("  ·  "),
                        style = AppType.caption,
                        color = colors.textFaint,
                    )
                }
                // The time now.
                PlayerClock(Modifier.align(Alignment.Top))
            }
        }
    }
}

@Composable
private fun SleepWarning(modifier: Modifier = Modifier) {
    val colors = AppTheme.colors
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(colors.scrim)
            .border(1.dp, colors.accent, RoundedCornerShape(10.dp))
            .padding(horizontal = 22.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Label(text = "Sleep timer: stopping in a minute", style = AppType.title, color = colors.accent)
        Label(text = "Press any button to keep watching", style = AppType.body, color = colors.textDim)
    }
}

/**
 * Asks the TV for a refresh rate that suits the video (50 Hz for 25 or 50 fps channels, 24 Hz for
 * films), as long as the player is open, and back to normal when it closes. The TV may go blank for
 * a moment as it switches.
 */
@Composable
private fun MatchRefreshRate(fps: Float?, on: Boolean, channelKey: String?) {
    val view = LocalView.current
    val window = remember(view) { view.context.findActivity()?.window }
    // The channel the TV was last switched for. A channel that drops and comes back can measure a
    // different rate for a moment while it restarts; switching the TV for that (and back) blanks the
    // screen twice. So for the same channel, a different rate must hold for 10 seconds first.
    val switchedFor = remember { arrayOfNulls<String>(1) }
    LaunchedEffect(fps, on, channelKey) {
        // Turned off while the TV was switched: back to its usual rate straight away.
        if (!on && window != null && window.attributes.preferredDisplayModeId != 0) {
            window.attributes = window.attributes.also { it.preferredDisplayModeId = 0 }
            switchedFor[0] = null
        }
        if (!on || fps == null || window == null) return@LaunchedEffect
        val display = view.display ?: return@LaunchedEffect
        val current = display.mode
        val modes = display.supportedModes.filter {
            it.physicalWidth == current.physicalWidth && it.physicalHeight == current.physicalHeight
        }
        val index = FrameRateMatch.pick(modes.map { it.refreshRate }, current.refreshRate, fps) ?: return@LaunchedEffect
        val wanted = modes[index].modeId
        val already = window.attributes.preferredDisplayModeId
        if (already == wanted) {
            switchedFor[0] = channelKey
            return@LaunchedEffect
        }
        if (already != 0 && channelKey != null && switchedFor[0] == channelKey) {
            kotlinx.coroutines.delay(10_000)
        }
        window.attributes = window.attributes.also { it.preferredDisplayModeId = wanted }
        switchedFor[0] = channelKey
    }
    DisposableEffect(window) {
        onDispose {
            window?.let { w -> if (w.attributes.preferredDisplayModeId != 0) w.attributes = w.attributes.also { it.preferredDisplayModeId = 0 } }
        }
    }
}

private tailrec fun android.content.Context.findActivity(): android.app.Activity? = when (this) {
    is android.app.Activity -> this
    is android.content.ContextWrapper -> baseContext.findActivity()
    else -> null
}

/** Another channel's now and next, shown while the current one keeps playing. */
@Composable
private fun BrowseBanner(controller: LivePlayerController, channel: LineupChannel, modifier: Modifier = Modifier) {
    val colors = AppTheme.colors
    val programmes by produceState(emptyList<ProgrammeEntity>(), channel.key) { value = controller.nowAndNextFor(channel) }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Color.Transparent, colors.scrim)))
            .padding(start = 48.dp, end = 48.dp, top = 48.dp, bottom = 28.dp),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Logo(url = channel.logo, modifier = Modifier.size(56.dp))
            Column(verticalArrangement = Arrangement.spacedBy(3.dp), modifier = Modifier.weight(1f)) {
                Label(text = "${channel.number}  ${channel.name}", style = AppType.headline)
                if (programmes.isEmpty()) {
                    Label(text = "No guide information", style = AppType.body, color = colors.textDim)
                } else {
                    NowNextLines(programmes)
                }
            }
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Label(text = "OK to watch", style = AppType.title, color = colors.accent)
                Label(text = "Up / Down for more · Back to stay", style = AppType.caption, color = colors.textDim)
                // Which channels these are, when it's not all of them (chosen from Favourites or a category).
                controller.zapGroupName?.let { Label(text = "In $it", style = AppType.caption, color = colors.textDim) }
            }
        }
    }
}

@Composable
private fun NowNextLines(programmes: List<ProgrammeEntity>) {
    val colors = AppTheme.colors
    val now = System.currentTimeMillis()
    val current = programmes.firstOrNull { it.start <= now }
    val next = programmes.firstOrNull { it.start > now }
    if (current != null) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Label(
                text = "${clockTime(current.start)}–${clockTime(current.stop)}",
                style = AppType.label,
                color = colors.accent,
            )
            Label(text = current.title, style = AppType.title, modifier = Modifier.width(420.dp))
        }
        ProgressLine(start = current.start, stop = current.stop, modifier = Modifier.width(300.dp))
    }
    if (next != null) {
        Label(text = "Next  ${clockTime(next.start)}  ${next.title}", style = AppType.body, color = colors.textDim)
    }
}

@Composable
private fun StatusMessage(
    status: PlaybackStatus,
    modifier: Modifier = Modifier,
    /** Why it stopped, when it has. */
    problem: app.tvplayer.core.player.Explanation? = null,
    /** A film, episode or catch-up rather than a live channel. */
    film: Boolean = false,
) {
    val colors = AppTheme.colors
    // "Tuning" only appears if a channel is slow to start, so quick channel changes don't flicker.
    var showLoading by remember { mutableStateOf(false) }
    LaunchedEffect(status) {
        showLoading = false
        if (status == PlaybackStatus.Loading) {
            delay(LOADING_DELAY_MILLIS)
            showLoading = true
        }
    }

    val text = when (status) {
        PlaybackStatus.Loading -> if (!showLoading) null else if (film) "Loading…" else "Tuning…"
        is PlaybackStatus.Reconnecting -> "Reconnecting… (${status.attempt} of ${Reconnect.MAX_ATTEMPTS})"
        PlaybackStatus.TryingBackup -> "Trying another copy of this channel…"
        PlaybackStatus.Failed -> "This channel isn't playing right now.\nOK to try again · Up or Down to find another channel"
        PlaybackStatus.NoChannels -> "No live channels yet.\nAdd a playlist in Settings › Playlists."
        PlaybackStatus.Finished -> "Finished · Back to return"
        is PlaybackStatus.UpNext -> "Next: ${status.title} in ${status.seconds} s\nOK to play now · Back to stop"
        is PlaybackStatus.StillWatching -> "Are you still watching?\nOK to play ${status.title} · Up to carry on with this one · Back to stop"
        is PlaybackStatus.LiveIdle -> "Still watching ${status.channel}?\nStopped after ${status.hours} hours without a press of the remote, to save your connection. OK to carry on"
        PlaybackStatus.Idle, PlaybackStatus.Playing -> null
    } ?: return

    if (status == PlaybackStatus.Failed) {
        // Why, in plain words, and what to do: never just a black screen.
        val why = problem ?: app.tvplayer.core.player.Problems.explain(app.tvplayer.core.player.Trouble.UNKNOWN, film = film)
        Column(
            modifier = modifier
                .widthIn(max = 620.dp)
                .glass(colors.groundBottom, RoundedCornerShape(app.tvplayer.ui.components.Dimens.panelCorner), solid = 0.86f)
                .padding(horizontal = 24.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Label(text = why.headline, style = AppType.headline, maxLines = 2)
            Label(text = why.detail, style = AppType.body, color = colors.textDim, maxLines = 3)
            Label(
                text = if (film) "OK to try again  ·  Back to return" else "OK to try again  ·  Up or Down for another channel",
                style = AppType.label,
                color = colors.accent,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        return
    }
    Box(
        modifier = modifier
            .glass(colors.groundBottom, RoundedCornerShape(app.tvplayer.ui.components.Dimens.cardCorner), solid = 0.8f)
            .padding(horizontal = 20.dp, vertical = 14.dp),
    ) {
        Label(text = text, style = AppType.body, maxLines = 3)
    }
}

@Composable
private fun ChannelListOverlay(
    controller: LivePlayerController,
    onDismiss: () -> Unit,
    onPick: (LineupChannel) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AppTheme.colors
    var showGroups by remember { mutableStateOf(false) }
    val listed = controller.visibleChannels
    // Favourites taken off while looking at Favourites stay in the list (without their star) until another
    // group is chosen or it's closed, so the highlight keeps its place and a slip can be put right.
    val favouritesSeen = remember(controller.group, showGroups) { HashSet<String>() }
    val lineup = controller.lineup
    val channels = remember(listed, favouritesSeen, lineup) {
        if (controller.group == FAVOURITES_GROUP) {
            favouritesSeen += listed.map { it.key }
            if (listed.size == favouritesSeen.size) listed
            else app.tvplayer.data.FavouriteOrder.sort(lineup.channels.filter { it.key in favouritesSeen })
        } else {
            listed
        }
    }
    val currentKey = controller.current?.key
    val startIndex = remember(channels) { channels.indexOfFirst { it.key == currentKey }.coerceAtLeast(0) }
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = (startIndex - 3).coerceAtLeast(0))
    val itemFocus = remember { FocusRequester() }

    // What's on now: read for the rows showing and a few either side, all at once, and again each minute.
    var onNow by remember { mutableStateOf(emptyMap<Pair<Long, String>, ProgrammeEntity>()) }
    var minute by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(ON_NOW_MILLIS)
            minute++
        }
    }
    LaunchedEffect(channels, minute) {
        val read = HashSet<Pair<Long, String>>()
        fun unread(from: Int, to: Int) = channels.subList(from.coerceIn(0, channels.size), to.coerceIn(0, channels.size))
            .filter { channel -> channel.guideId?.let { (channel.playlistId to it) !in read } == true }
        snapshotFlow { listState.firstVisibleItemIndex to listState.layoutInfo.visibleItemsInfo.size }.collect { (first, shown) ->
            // (Before it's been laid out, about a screenful.)
            val last = first + if (shown > 0) shown else 12
            if (unread(first - 3, last + 3).isEmpty()) return@collect
            val wanted = unread(first - 12, last + 12)
            val found = controller.nowOnAll(wanted)
            val ids = wanted.mapTo(HashSet()) { it.playlistId to it.guideId!! }
            read += ids
            // (One that has finished with nothing after it goes too.)
            onNow = onNow - ids + found
        }
    }

    BackHandler { if (showGroups) showGroups = false else onDismiss() }

    // Put focus on the channel that is playing (or the first in a newly chosen group).
    // (Not each time the list itself changes: he may be part-way down it.)
    LaunchedEffect(controller.group, showGroups, channels.isEmpty()) {
        if (!showGroups && channels.isNotEmpty()) {
            listState.scrollToItem((startIndex - 3).coerceAtLeast(0))
            withFrameNanos { }
            runCatching { itemFocus.requestFocus() }
        }
    }

    Row(
        modifier = modifier
            .fillMaxHeight()
            .onPreviewKeyEvent { event -> mediaKey(event, controller) }
            .background(Brush.horizontalGradient(listOf(Color.Transparent, colors.scrim, colors.scrim)))
            .padding(start = 60.dp, end = 32.dp, top = 24.dp, bottom = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (showGroups) {
            GroupList(
                groups = controller.lineup.groups,
                selected = controller.group,
                onPick = { name ->
                    controller.chooseGroup(name)
                    // An empty group (no favourites yet) keeps the group list open so focus has somewhere to go.
                    if (controller.visibleChannels.isNotEmpty()) showGroups = false
                },
            )
        }

        Column(
            modifier = Modifier
                .width(330.dp)
                .fillMaxHeight(),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Label(text = groupLabel(controller.group), style = AppType.headline)
            Label(
                text = "${listed.size} channels · Left for groups · Right to add or remove a favourite",
                style = AppType.caption,
                color = colors.textDim,
            )
            if (channels.isEmpty() && controller.group == FAVOURITES_GROUP) {
                Label(
                    text = "No favourites yet. Press Right on a channel to add it.",
                    style = AppType.body,
                    color = colors.textDim,
                    maxLines = 2,
                )
            }

            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
                modifier = Modifier
                    .weight(1f)
                    .onPreviewKeyEvent { event ->
                        val opensGroups = !showGroups &&
                            event.type == KeyEventType.KeyDown &&
                            event.key == Key.DirectionLeft
                        if (opensGroups) showGroups = true
                        opensGroups
                    },
            ) {
                itemsIndexed(channels, key = { _, channel -> channel.key }) { index, channel ->
                    ChannelRow(
                        channel = channel,
                        playing = channel.key == currentKey,
                        favourite = channel.key in controller.favourites,
                        onNow = channel.guideId?.let { onNow[channel.playlistId to it] },
                        onClick = { onPick(channel) },
                        modifier = Modifier
                            .onPreviewKeyEvent { event ->
                                val toggles = event.type == KeyEventType.KeyDown && event.key == Key.DirectionRight
                                if (toggles) controller.toggleFavourite(channel)
                                toggles
                            }
                            .then(if (index == startIndex) Modifier.focusRequester(itemFocus) else Modifier),
                    )
                }
            }
        }
    }
}

@Composable
private fun ChannelRow(
    channel: LineupChannel,
    playing: Boolean,
    favourite: Boolean,
    onNow: ProgrammeEntity?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AppTheme.colors
    FocusSurface(
        onClick = onClick,
        modifier = modifier
            .fillMaxWidth()
            .height(48.dp),
        container = if (playing) colors.glassStrong else Color.Transparent,
        outlined = false,
        focusScale = 1.02f,
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Label(
                text = channel.number.toString(),
                style = AppType.label,
                color = colors.textDim,
                modifier = Modifier.width(38.dp),
            )
            Logo(url = channel.logo, modifier = Modifier.size(32.dp))
            Column(modifier = Modifier.weight(1f)) {
                Label(text = if (favourite) "★ ${channel.name}" else channel.name, style = AppType.title)
                val group = channel.group
                when {
                    onNow != null -> Label(
                        text = onNow.title,
                        style = AppType.caption,
                        color = if (playing) colors.accent else colors.textDim,
                    )
                    playing -> Label(text = "Playing now", style = AppType.caption, color = colors.accent)
                    group != null -> Label(text = group, style = AppType.caption, color = colors.textDim)
                }
            }
        }
    }
}

@Composable
private fun GroupList(groups: List<String>, selected: String?, onPick: (String?) -> Unit) {
    val colors = AppTheme.colors
    val entries = remember(groups) { listOf<String?>(null, FAVOURITES_GROUP) + groups }
    val startIndex = remember(entries, selected) { entries.indexOf(selected).coerceAtLeast(0) }
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = (startIndex - 3).coerceAtLeast(0))
    val itemFocus = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { itemFocus.requestFocus() }
    }

    Column(
        modifier = Modifier
            .width(230.dp)
            .fillMaxHeight(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Label(text = "Groups", style = AppType.headline)
        Label(text = "${groups.size + 1} groups", style = AppType.caption, color = colors.textDim)
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
            modifier = Modifier.weight(1f),
        ) {
            itemsIndexed(entries) { index, name ->
                val isSelected = name == selected
                FocusSurface(
                    onClick = { onPick(name) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(40.dp)
                        .then(if (index == startIndex) Modifier.focusRequester(itemFocus) else Modifier),
                    container = if (isSelected) colors.glassStrong else Color.Transparent,
                    outlined = false,
                    focusScale = 1.02f,
                ) {
                    Label(
                        text = groupLabel(name),
                        style = AppType.title,
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .padding(horizontal = 12.dp),
                    )
                }
            }
        }
    }
}

private fun groupLabel(name: String?): String = when (name) {
    null -> "All channels"
    FAVOURITES_GROUP -> "Favourites"
    else -> name
}

private const val BANNER_MILLIS = 5_000L

/** A banner called up with the remote: soft, but there at once. */
private const val QUICK_FADE_MILLIS = 110

/** How long the browse banner stays up after the last press. */
private const val BROWSE_MILLIS = 8_000L
/** How long a note at the top right stays. */
private const val NOTICE_MILLIS = 3_000L
/** A second Right within this long of the first jumps back to the last channel. */
private const val AGAIN_MILLIS = 4_000L
private const val LOADING_DELAY_MILLIS = 600L
/** How often the channel list looks again at what's on. */
private const val ON_NOW_MILLIS = 60_000L
private const val SKIP_MILLIS = 10_000L
private const val CATCHUP_SKIP_MILLIS = 60_000L
private const val LIVE_SKIP_MILLIS = 30_000L

private const val UP_NEXT_SECONDS = 10

/** Without credits timings, Up next shows this long before the end of an episode... */
private const val LATE_UP_NEXT_MILLIS = 30_000L

/** ...of at least this length (short clips don't get it). */
private const val MIN_EPISODE_FOR_UP_NEXT_MILLIS = 5 * 60_000L

/** "Skip intro · OK · Back to close": shown while an intro or recap plays; OK jumps past it, Back takes it away. */
@Composable
private fun SkipPill(label: String, modifier: Modifier = Modifier) {
    val colors = AppTheme.colors
    Row(
        modifier = modifier
            .glass(colors.groundBottom, RoundedCornerShape(app.tvplayer.ui.components.Dimens.cardCorner), solid = 0.8f, edge = false)
            .border(2.dp, colors.accent, RoundedCornerShape(app.tvplayer.ui.components.Dimens.cardCorner))
            .padding(horizontal = 20.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Label(text = label, style = AppType.title)
        Label(text = "OK", style = AppType.label, color = colors.accent)
        Label(text = "Back to close", style = AppType.label, color = colors.textDim)
    }
}

/** The next episode, counting down over the credits. OK plays it now; Back keeps watching. */
@Composable
private fun UpNextCard(title: String, seconds: Int, modifier: Modifier = Modifier) {
    val colors = AppTheme.colors
    Column(
        modifier = modifier
            .width(380.dp)
            .glass(colors.groundBottom, RoundedCornerShape(app.tvplayer.ui.components.Dimens.cardCorner), solid = 0.8f, edge = false)
            .border(2.dp, colors.accent, RoundedCornerShape(app.tvplayer.ui.components.Dimens.cardCorner))
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Label(text = "UP NEXT", style = AppType.caption, color = colors.accent)
        Label(text = title, style = AppType.title, maxLines = 2)
        Label(text = "Plays in $seconds s  ·  OK to play now  ·  Back to keep watching", style = AppType.label, color = colors.textDim)
    }
}
