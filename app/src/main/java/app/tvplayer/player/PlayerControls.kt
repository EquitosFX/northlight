package app.tvplayer.player

import app.tvplayer.ui.components.glass
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.layout.layout
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.border
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.unit.sp
import androidx.compose.ui.input.key.key
import androidx.compose.ui.focus.focusProperties
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.dp
import androidx.media3.common.C
import app.tvplayer.core.player.Sync
import app.tvplayer.core.subtitles.SubtitleResult
import app.tvplayer.data.SubtitlesRepository
import app.tvplayer.ui.components.FocusSurface
import app.tvplayer.ui.components.Label
import app.tvplayer.ui.theme.AppTheme
import app.tvplayer.ui.theme.AppType
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The icons on the player buttons, drawn rather than taken from a font so they're crisp at any size. */
/** How far the row of buttons reaches past the words above it, at each end. */
private val ButtonRowOverhang = 6.dp

enum class ControlIcon { REWIND, PLAY, PAUSE, FORWARD, LIVE, SUBTITLES, AUDIO, CHANNELS, NEXT, SLEEP, STAR, STAR_FILLED, COPIES, PICTURE, SPEED, RESTART }

private enum class Panel { NONE, SUBTITLES, AUDIO, FIND, STREAMS, PICTURE, SPEED, EPISODES }

/**
 * The player's controls, shown when OK is pressed while watching: a timeline, then play/pause,
 * rewind, fast-forward, back to live, subtitles, audio, and channels or the next episode.
 * They hide themselves after a few seconds without a key press (unless paused or a menu is open).
 */
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
fun PlayerControls(
    controller: LivePlayerController,
    subtitles: SubtitlesRepository,
    /** What's playing, shown large above the buttons: the channel and programme, or the film. */
    info: @Composable () -> Unit,
    onChannels: (() -> Unit)?,
    onHide: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AppTheme.colors
    val live = controller.vod == null
    var position by remember { mutableLongStateOf(0L) }
    // Some way into a film, episode or past programme: it can be started again. (Kept once shown, so the
    // buttons don't move about.)
    var partWay by remember { mutableStateOf(controller.vod != null && controller.mediaPosition() > PART_WAY_MILLIS) }
    var duration by remember { mutableLongStateOf(0L) }
    var playing by remember { mutableStateOf(true) }
    var behind by remember { mutableLongStateOf(0L) }
    var seekable by remember { mutableStateOf(false) }
    var panel by remember { mutableStateOf(Panel.NONE) }
    var touched by remember { mutableIntStateOf(0) }
    // Down from Pause; and each panel's own button, which takes the highlight back when its panel closes.
    val optionsFocus = remember { FocusRequester() }
    val panelButtons = remember { Panel.entries.associateWith { FocusRequester() } }
    var lastPanel by remember { mutableStateOf<Panel?>(null) }
    val playFocus = remember { FocusRequester() }
    val panelFocus = remember { FocusRequester() }
    // When the controls open, focus waits on an invisible spot with Pause shown highlighted: OK pauses
    // (on letting go, so the press that opened the controls can't), arrows move on from Pause, Up goes to the progress bar.
    val restFocus = remember { FocusRequester() }
    val timelineFocus = remember { FocusRequester() }
    var resting by remember { mutableStateOf(true) }
    var okPressed by remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current

    LaunchedEffect(Unit) {
        runCatching { restFocus.requestFocus() }
        while (true) {
            position = controller.mediaPosition()
            if (controller.vod != null && position > PART_WAY_MILLIS) partWay = true
            duration = controller.mediaDuration()
            playing = controller.player.isPlaying
            seekable = controller.mediaSeekable
            behind = controller.behindLiveMillis()
            delay(250)
        }
    }
    // A skip shows as it's pressed, not when the bar next looks.
    LaunchedEffect(controller.controlsToken) {
        position = controller.mediaPosition()
        behind = controller.behindLiveMillis()
    }
    // Hide after a while without a key press, but not while paused or choosing from a menu.
    LaunchedEffect(touched, panel, playing) {
        if (panel != Panel.NONE || !playing) return@LaunchedEffect
        delay(HIDE_MILLIS)
        onHide()
    }
    LaunchedEffect(panel) {
        if (panel != Panel.NONE) {
            lastPanel = if (panel == Panel.FIND) Panel.SUBTITLES else panel
            runCatching { panelFocus.requestFocus() }
        } else if (!resting) {
            val back = lastPanel?.let { panelButtons[it] }
            if (back == null || runCatching { back.requestFocus() }.isFailure) runCatching { playFocus.requestFocus() }
        }
    }
    // Moved while watching: the controls go, and a slim bar at the top takes over.
    fun adjust(what: Adjusting) {
        controller.startAdjusting(what)
        onHide()
    }
    BackHandler {
        if (panel == Panel.FIND) panel = Panel.SUBTITLES else if (panel != Panel.NONE) panel = Panel.NONE else onHide()
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .onPreviewKeyEvent { event ->
                val pressed = event.type == KeyEventType.KeyDown
                if (pressed) touched++
                when {
                    mediaKey(event, controller) -> true
                    // The remote's channel keys change channel from here too.
                    live && (event.key == Key.ChannelUp || event.key == Key.ChannelDown) -> {
                        if (pressed) {
                            onHide()
                            controller.zap(if (event.key == Key.ChannelUp) +1 else -1)
                        }
                        true
                    }
                    else -> false
                }
            },
    ) {
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Transparent, colors.scrim, colors.scrim)))
                .padding(start = 48.dp, end = 48.dp, top = 64.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.Top) {
                Box(modifier = Modifier.weight(1f)) { info() }
                PlayerClock()
            }
            Spacer(Modifier.height(4.dp))
            Timeline(
                live = live,
                seekable = seekable,
                position = position,
                duration = duration,
                most = if (live) duration else controller.mediaEnd(),
                behind = behind,
                startClock = controller.vod?.catchupPlan?.startMs,
                focusRequester = timelineFocus,
                playFocus = playFocus,
                speed = controller.speed,
                onSeek = { controller.seekToMedia(it, settled = true) },
                onPlayPause = { controller.togglePause() },
            )
            // Two rows: playing (rewind, pause, forward) and, one press down, everything else. Each scrolls
            // sideways if it doesn't fit, so nothing is ever off the edge.
            Row(
                modifier = Modifier.controlRow(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ControlButton(ControlIcon.REWIND, "5 min", enabled = seekable || controller.canRewindIntoCatchup) { controller.seekBy(-BIG_STEP_MILLIS) }
                ControlButton(ControlIcon.REWIND, "30 s", enabled = seekable || controller.canRewindIntoCatchup) { controller.seekBy(-STEP_MILLIS) }
                ControlButton(
                    if (playing) ControlIcon.PAUSE else ControlIcon.PLAY,
                    if (playing) "Pause" else "Play",
                    modifier = Modifier
                        .focusRequester(playFocus)
                        // Down is always the first option, not whichever happens to be underneath.
                        .focusProperties { down = optionsFocus },
                    // When the controls open, Pause shows as highlighted: OK presses it.
                    highlighted = resting,
                ) { controller.togglePause() }
                ControlButton(ControlIcon.FORWARD, "30 s", enabled = seekable && (!live || behind > 2_000)) {
                    controller.seekBy(STEP_MILLIS)
                }
                ControlButton(ControlIcon.FORWARD, "5 min", enabled = seekable && (!live || behind > 2_000)) {
                    controller.seekBy(BIG_STEP_MILLIS)
                }
                if (live) {
                    ControlButton(ControlIcon.LIVE, if (behind > 2_000) "Go live" else "Live", enabled = behind > 2_000 || !playing) {
                        controller.goLive()
                    }
                }
                if (!live && controller.hasNextEpisode) {
                    ControlButton(ControlIcon.NEXT, "Next episode") { controller.skipEpisode(+1) }
                }
                // (At the end of the row, so both rows of buttons start level.)
                Box(
                    modifier = Modifier
                        .size(1.dp)
                        .focusRequester(restFocus)
                        .onPreviewKeyEvent { event ->
                            val ok = event.key == Key.DirectionCenter || event.key == Key.Enter || event.key == Key.NumPadEnter
                            // OK pauses when it's let go, not pressed: Pause/Play is highlighted then, and
                            // highlighting it on the press made the release click it too, playing straight away again.
                            // (Only a press that started here: letting go of the OK that opened the controls doesn't count.)
                            if (ok && event.type == KeyEventType.KeyUp && okPressed) {
                                okPressed = false
                                resting = false
                                controller.togglePause()
                                playing = !playing
                                runCatching { playFocus.requestFocus() }
                                return@onPreviewKeyEvent true
                            }
                            if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                            when (event.key) {
                                // Up goes straight to the progress bar, to move along it; the others to Pause.
                                Key.DirectionUp -> {
                                    resting = false
                                    if (!seekable || runCatching { timelineFocus.requestFocus() }.isFailure) {
                                        runCatching { playFocus.requestFocus() }
                                    }
                                    true
                                }
                                // Pause already looks highlighted, so Left and Right move on from it.
                                Key.DirectionLeft, Key.DirectionRight -> {
                                    resting = false
                                    runCatching { playFocus.requestFocus() }
                                    focusManager.moveFocus(if (event.key == Key.DirectionLeft) FocusDirection.Left else FocusDirection.Right)
                                    true
                                }
                                // Down goes to the options, on their first button.
                                Key.DirectionDown -> {
                                    resting = false
                                    if (runCatching { optionsFocus.requestFocus() }.isFailure) runCatching { playFocus.requestFocus() }
                                    true
                                }
                                // OK again pauses (above, when the button is let go).
                                Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                                    // (Not the repeats of the OK that opened the controls, still held.)
                                    if (event.nativeKeyEvent.repeatCount == 0) okPressed = true
                                    true
                                }
                                else -> false
                            }
                        }
                        .focusProperties { canFocus = resting }
                        .focusable(),
                )
            }
            Row(
                modifier = Modifier.controlRow(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // The first one there is takes Down from the row above.
                var firstTaken = false
                fun option(which: Panel? = null): Modifier {
                    val first = !firstTaken
                    firstTaken = true
                    return Modifier
                        .then(if (first) Modifier.focusRequester(optionsFocus) else Modifier)
                        .then(if (which != null) Modifier.focusRequester(panelButtons.getValue(which)) else Modifier)
                        .focusProperties { up = playFocus }
                }
                // A series: every episode, to jump to any (the next one first).
                if (!live && controller.episodes.isNotEmpty()) {
                    ControlButton(ControlIcon.CHANNELS, "Episodes", modifier = option(Panel.EPISODES)) { panel = Panel.EPISODES }
                }
                // What's on now, from its beginning (where the channel has catch-up, or this box has it recorded).
                // The same for a film, episode or past programme that's part-way through.
                if (if (live) controller.restartFrom != null else partWay) {
                    ControlButton(ControlIcon.RESTART, "From the start", modifier = option()) {
                        controller.startAgain()
                        onHide()
                    }
                }
                ControlButton(ControlIcon.SUBTITLES, "Subtitles", modifier = option(Panel.SUBTITLES)) { panel = Panel.SUBTITLES }
                ControlButton(ControlIcon.AUDIO, "Audio", modifier = option(Panel.AUDIO)) { panel = Panel.AUDIO }
                // Zoom or stretch.
                ControlButton(ControlIcon.PICTURE, "Picture", modifier = option(Panel.PICTURE)) { panel = Panel.PICTURE }
                if (!live) {
                    ControlButton(ControlIcon.SPEED, if (controller.speed == 1f) "Speed" else "Speed " + speedLabel(controller.speed), modifier = option(Panel.SPEED)) { panel = Panel.SPEED }
                }
                if (onChannels != null) ControlButton(ControlIcon.CHANNELS, "Channels", modifier = option()) { onChannels() }
                val channel = controller.current
                // The channel's copies (an HD and an FHD stream, say): choose which one plays.
                if (live && channel != null && channel.variantIds.size > 1) {
                    ControlButton(ControlIcon.COPIES, "Stream", modifier = option(Panel.STREAMS)) { panel = Panel.STREAMS }
                }
                // Adds the channel to Favourites (or takes it off).
                if (live && channel != null) {
                    val favourite = channel.key in controller.favourites
                    ControlButton(
                        if (favourite) ControlIcon.STAR_FILLED else ControlIcon.STAR,
                        if (favourite) "In Favourites" else "Add to Favourites",
                        modifier = option(),
                    ) { controller.toggleFavourite(channel) }
                }
                // Each press moves on: off, 30 min, 1 hour, 1½ hours, 2 hours, off.
                ControlButton(ControlIcon.SLEEP, sleepLabel(controller.sleepMinutes), modifier = option().width(108.dp)) {
                    controller.cycleSleep()
                }
                // Plays it in the second player instead, from the same point: to compare, or when this one struggles.
                if (!live && controller.vod?.catchup != true) {
                    ControlButton(ControlIcon.COPIES, "Backup player", modifier = option()) {
                        controller.tryBackupPlayer()
                        onHide()
                    }
                }
            }
            val whyNot = if (live) controller.whyNotFromStart else null
            if (live && (!seekable || whyNot != null)) {
                Label(
                    text = when {
                        // (The more useful thing to know, when there's no "From the start" button.)
                        whyNot != null -> whyNot
                        controller.timeshiftMinutes == 0 -> "Pause and rewind live TV is off. Turn it on in Settings › Player."
                        controller.status != PlaybackStatus.Playing -> "Rewinding is ready once the channel starts playing."
                        else -> "This channel can't be rewound."
                    },
                    style = AppType.caption,
                    color = colors.textFaint,
                )
            }
        }

        if (panel != Panel.NONE) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxHeight()
                    .width(360.dp)
                    // Frosted glass over the picture (solid enough that the buttons behind don't show through the words).
                    .glass(colors.groundBottom, RoundedCornerShape(topStart = 18.dp, bottomStart = 18.dp), solid = 0.95f)
                    .padding(horizontal = 20.dp, vertical = 28.dp)
                    // The highlight stays in here until something's chosen or Back closes it: past the last row it
                    // went to buttons hidden underneath, where OK pressed them unseen.
                    .focusProperties {
                        exit = { direction ->
                            when (direction) {
                                FocusDirection.Left, FocusDirection.Right, FocusDirection.Up, FocusDirection.Down -> FocusRequester.Cancel
                                else -> FocusRequester.Default
                            }
                        }
                    }
                    .focusGroup(),
            ) {
                when (panel) {
                    Panel.SUBTITLES -> Column(
                        modifier = Modifier.verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        SubtitlesPanel(
                            options = remember(controller.controlsToken) { controller.trackOptions(C.TRACK_TYPE_TEXT) },
                            live = live,
                            moved = controller.subtitleDelayMs,
                            focus = panelFocus,
                            onChoose = { controller.selectTrack(C.TRACK_TYPE_TEXT, it); panel = Panel.NONE },
                            onFind = { panel = Panel.FIND },
                            onSync = { adjust(Adjusting.SUBTITLES) },
                        )
                    }
                    // Scrolls: the tracks, lip sync and the volume boost don't all fit at once.
                    Panel.AUDIO -> Column(
                        modifier = Modifier.verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        // With no other audio to choose, the panel opens on its first setting below instead
                        // (otherwise the highlight stayed on the Audio button and nothing here could be reached).
                        val tracks = remember(controller.controlsToken) { controller.trackOptions(C.TRACK_TYPE_AUDIO).isNotEmpty() }
                        val spare = remember { FocusRequester() }
                        TrackPanel(
                            controller = controller,
                            focus = if (tracks) panelFocus else spare,
                            onDone = { panel = Panel.NONE },
                        )
                        AudioSyncRows(controller, focus = if (tracks) null else panelFocus, onSync = { adjust(Adjusting.SOUND) })
                    }
                    Panel.SPEED -> SpeedPanel(controller = controller, focus = panelFocus, onDone = { panel = Panel.NONE })
                    Panel.PICTURE -> PicturePanel(controller = controller, focus = panelFocus, onDone = { panel = Panel.NONE })
                    Panel.EPISODES -> EpisodesPanel(controller = controller, focus = panelFocus, onDone = { panel = Panel.NONE })
                    Panel.STREAMS -> StreamPanel(controller = controller, focus = panelFocus, onDone = { panel = Panel.NONE })
                    Panel.FIND -> FindSubtitles(controller = controller, subtitles = subtitles, focus = panelFocus, onDone = onHide)
                    Panel.NONE -> Unit
                }
            }
        }
    }
}

/** A row of the controls: a little wider than the words above, with room for the highlighted button to grow. */
@Composable
private fun Modifier.controlRow(): Modifier = this
    .layout { measurable, constraints ->
        val extra = ButtonRowOverhang.roundToPx()
        val wider = if (constraints.hasBoundedWidth) constraints.copy(maxWidth = constraints.maxWidth + 2 * extra) else constraints
        val placeable = measurable.measure(wider)
        layout((placeable.width - 2 * extra).coerceIn(constraints.minWidth, constraints.maxWidth), placeable.height) { placeable.place(-extra, 0) }
    }
    .horizontalScroll(rememberScrollState())
    .padding(horizontal = 6.dp)

/** The time, at the top right of the controls and the channel banner. */
@Composable
fun PlayerClock(modifier: Modifier = Modifier) {
    val now by androidx.compose.runtime.produceState(System.currentTimeMillis()) {
        while (true) {
            delay(5_000)
            value = System.currentTimeMillis()
        }
    }
    Label(text = app.tvplayer.ui.components.clockTime(now), style = AppType.detailTitle, modifier = modifier)
}

/**
 * The progress bar. Up from the buttons highlights it; then Left and Right move a marker along it
 * (hold to go faster: 10 s steps, then 30 s, 2 min and 5 min) and playback jumps there a moment after
 * you stop, or straight away with OK.
 */
@Composable
private fun Timeline(
    live: Boolean,
    seekable: Boolean,
    position: Long,
    duration: Long,
    /** How far along it can be moved to: less than [duration] for a past programme that's still on. */
    most: Long,
    behind: Long,
    /** For catch-up: the programme's start, so the marker can show the time of day. */
    startClock: Long?,
    focusRequester: FocusRequester,
    /** Pause: where Down goes, not whichever button is under the middle of the bar. */
    playFocus: FocusRequester,
    /** How fast it's playing, for when it will end. */
    speed: Float = 1f,
    onSeek: (Long) -> Unit,
    /** OK, with no jump waiting to be made. */
    onPlayPause: () -> Unit,
) {
    val colors = AppTheme.colors
    if (live && !seekable) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LiveChip(on = true)
        }
        return
    }
    var focused by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<Long?>(null) }
    val jumped = remember { booleanArrayOf(false) }
    // Jump once the marker has stayed put for a moment, so holding Left/Right doesn't restart the stream at every step.
    LaunchedEffect(pending) {
        val target = pending ?: return@LaunchedEffect
        delay(SCRUB_SETTLE_MILLIS)
        // (Already gone there with OK: not a second jump to the same place.)
        if (!jumped[0]) onSeek(target)
        delay(1_500)
        pending = null
    }
    val shown = pending ?: position
    val fraction = if (duration > 0) (shown.toFloat() / duration).coerceIn(0f, 1f) else 0f
    val playedFraction = if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .height(22.dp)
            .focusRequester(focusRequester)
            .focusProperties { down = playFocus }
            .onFocusChanged { focused = it.isFocused }
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown || duration <= 0) return@onPreviewKeyEvent false
                val repeat = event.nativeKeyEvent.repeatCount
                val step = when {
                    repeat < 3 -> 10_000L
                    repeat < 12 -> 30_000L
                    repeat < 30 -> 120_000L
                    else -> 300_000L
                }.coerceAtLeast(if (startClock != null) 60_000L else 0L) // catch-up servers work in whole minutes
                when (event.key) {
                    Key.DirectionLeft -> {
                        jumped[0] = false
                        pending = ((pending ?: position) - step).coerceIn(0, duration)
                        true
                    }
                    Key.DirectionRight -> {
                        jumped[0] = false
                        pending = ((pending ?: position) + step).coerceIn(0, most.coerceIn(0, duration))
                        true
                    }
                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                        val target = pending
                        if (target == null) {
                            if (repeat == 0) onPlayPause()
                        } else if (!jumped[0]) {
                            jumped[0] = true
                            onSeek(target)
                        }
                        true
                    }
                    else -> false
                }
            }
            .focusable(),
        contentAlignment = Alignment.CenterStart,
    ) {
        val barHeight = if (focused) 8.dp else 5.dp
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(barHeight)
                .clip(RoundedCornerShape(4.dp))
                .background(Color.White.copy(alpha = 0.22f)),
        ) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(playedFraction).background(colors.accent))
        }
        if (focused || pending != null) {
            val knob = 18.dp
            Box(
                modifier = Modifier
                    .offset(x = (maxWidth - knob) * fraction)
                    .size(knob)
                    .clip(androidx.compose.foundation.shape.CircleShape)
                    .background(if (pending != null) colors.text else colors.accent)
                    .border(2.dp, colors.accent, androidx.compose.foundation.shape.CircleShape),
            )
        }
    }
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        val target = pending
        if (target != null) {
            val clockText = startClock?.let { "  (${app.tvplayer.ui.components.clockTime(it + target)})" }.orEmpty()
            Label(text = "Jump to ${clock(target)}$clockText  ·  OK to go now", style = AppType.label, color = colors.accent)
            return@Row
        }
        if (focused) {
            Label(text = "Left/Right to move along  ·  hold to go faster", style = AppType.label, color = colors.accent)
            Spacer(Modifier.weight(1f))
        }
        if (live) {
            LiveChip(on = behind <= 2_000)
            Spacer(Modifier.width(10.dp))
            Label(
                text = if (behind > 2_000) "${clock(behind)} behind live" else "Watching live",
                style = AppType.label,
                color = colors.textDim,
            )
            Spacer(Modifier.weight(1f))
            Label(text = "Rewind up to ${clock(duration)}", style = AppType.label, color = colors.textFaint)
        } else {
            Label(text = "${clock(position)} / ${if (duration > 0) clock(duration) else "--:--"}", style = AppType.label, color = colors.textDim)
            // When it will finish, from now: it moves on while paused.
            if (duration > 0 && duration > position) {
                val now by androidx.compose.runtime.produceState(System.currentTimeMillis()) {
                    while (true) {
                        kotlinx.coroutines.delay(10_000)
                        value = System.currentTimeMillis()
                    }
                }
                Spacer(Modifier.weight(1f))
                Label(
                    text = "Ends ${app.tvplayer.ui.components.clockTime(now + ((duration - position) / speed).toLong())}",
                    style = AppType.label,
                    color = colors.textDim,
                )
            }
        }
    }
}

@Composable
private fun LiveChip(on: Boolean) {
    val colors = AppTheme.colors
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(4.dp))
            .background(if (on) colors.live else colors.glassStrong)
            .padding(horizontal = 8.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(Modifier.size(6.dp).clip(CircleShape).background(Color.White))
        Label(text = "LIVE", style = AppType.overline, color = Color.White)
    }
}

@Composable
private fun ControlButton(
    icon: ControlIcon,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    /** Shown as highlighted without having focus: what OK will press. */
    highlighted: Boolean = false,
    /** Just the icon (the words are said underneath while it's highlighted). */
    compact: Boolean = false,
    onClick: () -> Unit,
) {
    val colors = AppTheme.colors
    FocusSurface(
        onClick = { if (enabled) onClick() },
        modifier = modifier.height(40.dp),
        shape = app.tvplayer.ui.components.Pill,
        container = if (highlighted) colors.accent else colors.glass,
        focusedContainer = colors.accent,
        outlined = false,
    ) { focused ->
        val tint = when {
            focused || highlighted -> colors.onAccent
            enabled -> colors.text
            else -> colors.textFaint.copy(alpha = 0.45f)
        }
        Row(
            modifier = Modifier.padding(horizontal = 10.dp).align(Alignment.Center),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            IconGlyph(icon, tint, Modifier.size(18.dp))
            if (!compact) Label(text = label, style = AppType.label, color = tint)
        }
    }
}

@Composable
fun IconGlyph(icon: ControlIcon, tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) { drawIcon(icon, tint) }
}

private fun DrawScope.drawIcon(icon: ControlIcon, tint: Color) {
    val w = size.width
    val h = size.height
    fun triangle(left: Float, right: Float, pointsRight: Boolean) = Path().apply {
        if (pointsRight) {
            moveTo(left, h * 0.15f); lineTo(right, h * 0.5f); lineTo(left, h * 0.85f)
        } else {
            moveTo(right, h * 0.15f); lineTo(left, h * 0.5f); lineTo(right, h * 0.85f)
        }
        close()
    }
    when (icon) {
        ControlIcon.PLAY -> drawPath(triangle(w * 0.22f, w * 0.85f, true), tint)
        ControlIcon.PAUSE -> {
            drawRoundRect(tint, Offset(w * 0.2f, h * 0.15f), Size(w * 0.2f, h * 0.7f), androidx.compose.ui.geometry.CornerRadius(2f))
            drawRoundRect(tint, Offset(w * 0.6f, h * 0.15f), Size(w * 0.2f, h * 0.7f), androidx.compose.ui.geometry.CornerRadius(2f))
        }
        ControlIcon.REWIND -> {
            drawPath(triangle(w * 0.05f, w * 0.5f, false), tint)
            drawPath(triangle(w * 0.5f, w * 0.95f, false), tint)
        }
        ControlIcon.FORWARD -> {
            drawPath(triangle(w * 0.05f, w * 0.5f, true), tint)
            drawPath(triangle(w * 0.5f, w * 0.95f, true), tint)
        }
        ControlIcon.NEXT -> {
            drawPath(triangle(w * 0.12f, w * 0.72f, true), tint)
            drawRect(tint, Offset(w * 0.74f, h * 0.15f), Size(w * 0.14f, h * 0.7f))
        }
        ControlIcon.RESTART -> {
            drawRect(tint, Offset(w * 0.1f, h * 0.15f), Size(w * 0.12f, h * 0.7f))
            drawPath(triangle(w * 0.28f, w * 0.88f, false), tint)
        }
        ControlIcon.SPEED -> {
            // A dial with its needle.
            drawArc(tint, startAngle = 150f, sweepAngle = 240f, useCenter = false, topLeft = Offset(w * 0.1f, h * 0.16f), size = Size(w * 0.8f, h * 0.8f), style = Stroke(width = w * 0.09f, cap = StrokeCap.Round))
            drawLine(tint, Offset(w * 0.5f, h * 0.58f), Offset(w * 0.7f, h * 0.36f), strokeWidth = w * 0.1f, cap = StrokeCap.Round)
        }
        ControlIcon.LIVE -> {
            drawCircle(tint, radius = w * 0.16f, center = Offset(w / 2, h / 2))
            drawCircle(tint, radius = w * 0.36f, center = Offset(w / 2, h / 2), style = Stroke(width = w * 0.09f))
        }
        ControlIcon.SUBTITLES -> {
            drawRoundRect(tint, Offset(w * 0.06f, h * 0.18f), Size(w * 0.88f, h * 0.64f), androidx.compose.ui.geometry.CornerRadius(w * 0.12f), style = Stroke(width = w * 0.09f))
            drawLine(tint, Offset(w * 0.22f, h * 0.45f), Offset(w * 0.5f, h * 0.45f), strokeWidth = w * 0.09f, cap = StrokeCap.Round)
            drawLine(tint, Offset(w * 0.6f, h * 0.45f), Offset(w * 0.78f, h * 0.45f), strokeWidth = w * 0.09f, cap = StrokeCap.Round)
            drawLine(tint, Offset(w * 0.22f, h * 0.62f), Offset(w * 0.36f, h * 0.62f), strokeWidth = w * 0.09f, cap = StrokeCap.Round)
            drawLine(tint, Offset(w * 0.46f, h * 0.62f), Offset(w * 0.78f, h * 0.62f), strokeWidth = w * 0.09f, cap = StrokeCap.Round)
        }
        ControlIcon.AUDIO -> {
            val body = Path().apply {
                moveTo(w * 0.1f, h * 0.38f); lineTo(w * 0.3f, h * 0.38f); lineTo(w * 0.55f, h * 0.15f)
                lineTo(w * 0.55f, h * 0.85f); lineTo(w * 0.3f, h * 0.62f); lineTo(w * 0.1f, h * 0.62f); close()
            }
            drawPath(body, tint)
            drawArc(tint, -45f, 90f, false, Offset(w * 0.45f, h * 0.28f), Size(w * 0.36f, h * 0.44f), style = Stroke(width = w * 0.08f, cap = StrokeCap.Round))
        }
        ControlIcon.SLEEP -> {
            // A crescent moon: a circle with a bite taken out of it.
            val moon = Path().apply {
                addOval(androidx.compose.ui.geometry.Rect(Offset(w * 0.46f, h * 0.5f), w * 0.38f))
            }
            val bite = Path().apply {
                addOval(androidx.compose.ui.geometry.Rect(Offset(w * 0.68f, h * 0.36f), w * 0.3f))
            }
            drawPath(Path.combine(androidx.compose.ui.graphics.PathOperation.Difference, moon, bite), tint)
        }
        ControlIcon.PICTURE -> {
            // A screen with arrows out to its corners: zoom or stretch.
            val stroke = androidx.compose.ui.graphics.drawscope.Stroke(width = w * 0.09f)
            drawRoundRect(tint, Offset(w * 0.06f, h * 0.18f), androidx.compose.ui.geometry.Size(w * 0.88f, h * 0.64f), androidx.compose.ui.geometry.CornerRadius(w * 0.06f), style = stroke)
            val line = w * 0.08f
            drawLine(tint, Offset(w * 0.24f, h * 0.36f), Offset(w * 0.38f, h * 0.46f), line)
            drawLine(tint, Offset(w * 0.24f, h * 0.36f), Offset(w * 0.24f, h * 0.48f), line)
            drawLine(tint, Offset(w * 0.24f, h * 0.36f), Offset(w * 0.36f, h * 0.36f), line)
            drawLine(tint, Offset(w * 0.76f, h * 0.64f), Offset(w * 0.62f, h * 0.54f), line)
            drawLine(tint, Offset(w * 0.76f, h * 0.64f), Offset(w * 0.76f, h * 0.52f), line)
            drawLine(tint, Offset(w * 0.76f, h * 0.64f), Offset(w * 0.64f, h * 0.64f), line)
        }
        ControlIcon.COPIES -> {
            // Two screens, one behind the other.
            val stroke = androidx.compose.ui.graphics.drawscope.Stroke(width = w * 0.09f)
            drawRoundRect(tint, Offset(w * 0.3f, h * 0.12f), androidx.compose.ui.geometry.Size(w * 0.64f, h * 0.48f), androidx.compose.ui.geometry.CornerRadius(w * 0.06f), style = stroke)
            drawRoundRect(tint, Offset(w * 0.06f, h * 0.36f), androidx.compose.ui.geometry.Size(w * 0.64f, h * 0.48f), androidx.compose.ui.geometry.CornerRadius(w * 0.06f))
        }
        ControlIcon.STAR, ControlIcon.STAR_FILLED -> {
            val star = Path().apply {
                for (k in 0 until 10) {
                    val r = if (k % 2 == 0) w * 0.48f else w * 0.2f
                    val a = Math.toRadians(-90.0 + k * 36.0)
                    val x = w * 0.5f + r * kotlin.math.cos(a).toFloat()
                    val y = h * 0.53f + r * kotlin.math.sin(a).toFloat()
                    if (k == 0) moveTo(x, y) else lineTo(x, y)
                }
                close()
            }
            if (icon == ControlIcon.STAR_FILLED) {
                drawPath(star, tint)
            } else {
                drawPath(star, tint, style = androidx.compose.ui.graphics.drawscope.Stroke(width = w * 0.09f, join = androidx.compose.ui.graphics.StrokeJoin.Round))
            }
        }
        ControlIcon.CHANNELS -> {
            for (k in 0..2) {
                val y = h * (0.25f + k * 0.25f)
                drawCircle(tint, radius = w * 0.06f, center = Offset(w * 0.14f, y))
                drawLine(tint, Offset(w * 0.3f, y), Offset(w * 0.9f, y), strokeWidth = w * 0.09f, cap = StrokeCap.Round)
            }
        }
    }
}

@Composable
private fun TrackPanel(controller: LivePlayerController, focus: FocusRequester, onDone: () -> Unit) {
    val options = remember(controller.controlsToken) { controller.trackOptions(C.TRACK_TYPE_AUDIO) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Label(text = "Audio", style = AppType.headline, modifier = Modifier.padding(bottom = 8.dp))
        options.forEachIndexed { index, option ->
            PanelRow(text = option.label, selected = option.selected, modifier = if (index == 0) Modifier.focusRequester(focus) else Modifier) {
                controller.selectTrack(C.TRACK_TYPE_AUDIO, option)
                onDone()
            }
        }
        if (options.isEmpty()) {
            Label(
                text = if (controller.vod != null) "No other sound to choose here." else "No other audio on this channel.",
                style = AppType.body,
                color = AppTheme.colors.textDim,
            )
        }
    }
}

/**
 * Subtitles: off, any downloaded (by the name they had in the list, the latest first), finding more and moving
 * them, and then the film's own, which can be dozens of languages: nothing else is left at the bottom, under them.
 */
@Composable
internal fun SubtitlesPanel(
    options: List<LivePlayerController.TrackOption>,
    live: Boolean,
    /** How far they're moved against the picture, in milliseconds. */
    moved: Int,
    focus: FocusRequester,
    onChoose: (LivePlayerController.TrackOption?) -> Unit,
    onFind: () -> Unit,
    onSync: () -> Unit,
) {
    val colors = AppTheme.colors
    val (downloaded, own) = options.partition { it.downloaded != null }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Label(text = "Subtitles", style = AppType.headline, modifier = Modifier.padding(bottom = 8.dp))
        PanelRow(text = "Off", selected = options.none { it.selected }, modifier = Modifier.focusRequester(focus)) { onChoose(null) }
        for (option in downloaded) {
            PanelRow(text = option.label, selected = option.selected, below = "OpenSubtitles · ${option.downloaded}") { onChoose(option) }
        }
        if (options.isNotEmpty()) {
            PanelRow(text = "Adjust sync while watching…", selected = false, below = if (moved == 0) null else Sync.subtitles(moved), onClick = onSync)
        }
        if (!live) PanelRow(text = "Find on OpenSubtitles…", selected = false, onClick = onFind)
        if (own.isNotEmpty()) {
            Label(
                text = if (live) "On this channel" else "In this film or episode",
                style = AppType.caption,
                color = colors.textFaint,
                modifier = Modifier.padding(top = 6.dp),
            )
            for (option in own) PanelRow(text = option.label, selected = option.selected) { onChoose(option) }
        }
        if (options.isEmpty()) {
            Label(
                text = if (live) "This channel isn't sending any subtitles." else "This film has no subtitles of its own.",
                style = AppType.body,
                color = colors.textDim,
                maxLines = 2,
            )
        }
    }
}

/**
 * The channel's copies (the same channel listed more than once by the playlist, usually in different
 * qualities): which one is playing, the picture size each has been seen at, and which plays first.
 * Choosing one plays it now and keeps it as the one this channel starts with.
 */
@Composable
private fun StreamPanel(controller: LivePlayerController, focus: FocusRequester, onDone: () -> Unit) {
    val colors = AppTheme.colors
    val copies by androidx.compose.runtime.produceState<List<LivePlayerController.StreamCopy>?>(null, controller.current?.key, controller.copiesToken) {
        value = controller.copies()
    }
    // The list is read a moment after the panel opens: focus goes to it once it's there.
    val loaded = copies != null
    LaunchedEffect(loaded) {
        if (loaded) {
            withFrameNanos { }
            runCatching { focus.requestFocus() }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Label(text = "Stream", style = AppType.headline, modifier = Modifier.padding(bottom = 2.dp))
        Label(
            text = (if ((controller.current?.providers ?: 1) > 1) "This channel comes from more than one of your providers. " else "Your playlist lists this channel more than once. ") +
                "Choose the copy to play first; it's remembered for this channel, and the others are still tried if it stops.",
            style = AppType.caption,
            color = colors.textDim,
            maxLines = 4,
            modifier = Modifier.padding(bottom = 6.dp),
        )
        val list = copies.orEmpty()
        val anyChosen = list.any { it.chosen }
        if (copies != null) PanelRow(text = "Automatic (best quality first)", selected = !anyChosen, modifier = Modifier.focusRequester(focus)) {
            controller.chooseCopy(null)
            onDone()
        }
        for (copy in list) {
            val detail = listOfNotNull(
                // Its quality and whose it is first, so copies are easy to tell apart.
                copy.quality,
                copy.provider,
                when {
                    copy.playing -> listOfNotNull("Playing now", copy.seenHeight?.let { "${it}p" }).joinToString(" · ")
                    // Its name says 4K (or FHD) but it played at less.
                    copy.seenHeight != null && copy.quality != null &&
                        app.tvplayer.core.vod.RealQuality.notAsClaimed(qualityRank(copy.quality), copy.seenHeight) ->
                        "Not really ${copy.quality}: ${app.tvplayer.core.vod.RealQuality.label(copy.seenHeight)} when last played"
                    copy.seenHeight != null -> "${copy.seenHeight}p when last played"
                    else -> "Not played yet"
                },
                if (copy.chosen) "Plays first" else null,
            ).joinToString(" · ")
            FocusSurface(
                onClick = {
                    controller.chooseCopy(copy.index)
                    onDone()
                },
                modifier = Modifier.fillMaxWidth().height(54.dp),
                shape = RoundedCornerShape(6.dp),
                container = if (copy.chosen) colors.glassStrong else Color.Transparent,
                outlined = false,
                focusScale = 1.01f,
            ) { focused ->
                Column(
                    modifier = Modifier.align(Alignment.CenterStart).padding(horizontal = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Label(text = copy.name, style = AppType.body, color = if (focused) colors.text else colors.textDim, maxLines = 1)
                    Label(text = detail, style = AppType.caption, color = if (copy.playing) colors.accent else colors.textFaint, maxLines = 1)
                }
            }
        }
    }
}

/** Lip sync (moved while watching: see [SyncBar]) and the volume boost. */
@Composable
private fun AudioSyncRows(controller: LivePlayerController, focus: FocusRequester? = null, onSync: () -> Unit) {
    val colors = AppTheme.colors
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Label(text = "Sound in sync", style = AppType.title)
        PanelRow(
            text = "Adjust sync while watching…",
            selected = false,
            below = if (controller.audioDelayMs == 0) null else Sync.sound(controller.audioDelayMs),
            modifier = if (focus != null) Modifier.focusRequester(focus) else Modifier,
            onClick = onSync,
        )

        // Louder, for a quiet channel or film (often 5.1 films, whose voices sit quietly in the centre).
        Label(text = "Volume boost", style = AppType.title, modifier = Modifier.padding(top = 8.dp))
        for ((db, name) in listOf(0 to "Off", 4 to "A little louder", 8 to "Louder", 12 to "Loudest")) {
            PanelRow(text = name, selected = controller.boostDb == db) { controller.setBoost(db) }
        }
        Label(
            text = (if (controller.vod != null) "Kept for this film or series only" else "Kept for this channel only") +
                ": everything else plays at its usual volume. With a boost, this box decodes surround sound itself, so it can be made louder.",
            style = AppType.caption,
            color = colors.textFaint,
            maxLines = 3,
        )
    }
}

/** Playback speed for films and episodes. */
@Composable
private fun SpeedPanel(controller: LivePlayerController, focus: FocusRequester, onDone: () -> Unit) {
    val colors = AppTheme.colors
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Label(text = "Speed", style = AppType.headline, modifier = Modifier.padding(bottom = 2.dp))
        for (value in SPEEDS) {
            PanelRow(
                text = speedLabel(value),
                selected = controller.speed == value,
                modifier = if (value == controller.speed) Modifier.focusRequester(focus) else Modifier,
            ) {
                controller.chooseSpeed(value)
                onDone()
            }
        }
        Label(text = "Kept for this film or series until you watch something else.", style = AppType.caption, color = colors.textFaint, maxLines = 2)
    }
}

private val SPEEDS = listOf(0.75f, 1f, 1.25f, 1.5f, 2f)

internal fun speedLabel(value: Float): String = if (value == 1f) "Normal" else
    (if (value % 1f == 0f) value.toInt().toString() else value.toString().trimEnd('0')) + "×"

/**
 * The series' episodes, to play any of them without leaving the player: the next one first (so OK on
 * Episodes then OK plays it, as Next episode did), then every episode, the one playing ticked.
 */
@Composable
private fun EpisodesPanel(controller: LivePlayerController, focus: FocusRequester, onDone: () -> Unit) {
    val colors = AppTheme.colors
    val all = controller.episodes
    val watched = app.tvplayer.ui.components.LocalWatched.current
    val playing = all.indexOfFirst { it.url == controller.vod?.url }
    val next = all.getOrNull(playing + 1)
    val listState = androidx.compose.foundation.lazy.rememberLazyListState(initialFirstVisibleItemIndex = (playing - 2).coerceAtLeast(0))
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Label(text = "Episodes", style = AppType.title)
        if (next != null) {
            PanelRow(text = "Next: " + episodeLine(next), selected = false, modifier = Modifier.focusRequester(focus)) {
                controller.playEpisode(next)
                onDone()
            }
        }
        androidx.compose.foundation.lazy.LazyColumn(state = listState, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            items(all.size) { index ->
                val item = all[index]
                PanelRow(
                    text = episodeLine(item),
                    selected = index == playing,
                    // Watched to the end before.
                    trailing = if (index != playing && item.url in watched) "Watched" else null,
                    modifier = if (next == null && index == playing) Modifier.focusRequester(focus) else Modifier,
                ) {
                    if (index != playing) controller.playEpisode(item)
                    onDone()
                }
            }
        }
        if (all.isEmpty()) Label(text = "No other episodes.", style = AppType.caption, color = colors.textFaint)
    }
}

/** "S1 E2 · The Informant", or just "S1 E2" when the playlist doesn't name it. */
private fun episodeLine(item: VodItem): String =
    listOfNotNull(item.title.substringAfter(" · ", item.title), item.episodeName).joinToString(" · ")

/** Zoom or stretch the picture, kept for what's playing. */
@Composable
private fun PicturePanel(controller: LivePlayerController, focus: FocusRequester, onDone: () -> Unit) {
    val colors = AppTheme.colors
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Label(text = "Picture", style = AppType.headline, modifier = Modifier.padding(bottom = 2.dp))
        PictureFit.entries.forEachIndexed { index, fit ->
            Column {
                PanelRow(
                    text = fit.label,
                    selected = controller.pictureFit == fit,
                    modifier = if (controller.pictureFit == fit) Modifier.focusRequester(focus) else Modifier,
                ) {
                    controller.choosePictureFit(fit)
                    onDone()
                }
                Label(text = fit.detail, style = AppType.caption, color = colors.textFaint, modifier = Modifier.padding(start = 14.dp))
            }
        }
        Label(
            text = if (controller.vod != null) "Kept for this film or series." else "Kept for this channel.",
            style = AppType.caption,
            color = colors.textFaint,
        )
    }
}

private fun sleepLabel(minutes: Int) = when (minutes) {
    0 -> "Sleep"
    60 -> "Sleep 1h"
    90 -> "Sleep 1½h"
    120 -> "Sleep 2h"
    else -> "Sleep ${minutes}m"
}

@Composable
private fun PanelRow(
    text: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    trailing: String? = null,
    /** A second, smaller line; the first may then run to two (file names are long, and differ at the end). */
    below: String? = null,
    onClick: () -> Unit,
) {
    val colors = AppTheme.colors
    FocusSurface(
        onClick = onClick,
        modifier = modifier.fillMaxWidth().then(if (below == null) Modifier.height(40.dp) else Modifier.heightIn(min = 52.dp)),
        shape = RoundedCornerShape(app.tvplayer.ui.components.Dimens.cardCorner),
        container = if (selected) colors.glassStrong else Color.Transparent,
        focusedContainer = colors.accent,
        outlined = false,
        focusScale = 1.01f,
    ) { focused ->
        Row(
            modifier = Modifier.align(Alignment.CenterStart).padding(horizontal = 12.dp, vertical = if (below == null) 0.dp else 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val ink = if (focused) colors.onAccent else colors.text
            Label(text = if (selected) "✓" else "", style = AppType.title, color = ink, modifier = Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Label(text = text, style = AppType.title, color = ink, maxLines = if (below == null) 1 else 2)
                below?.let { Label(text = it, style = AppType.caption, color = if (focused) colors.onAccent else colors.textDim, maxLines = 1) }
            }
            trailing?.let { Label(text = it, style = AppType.caption, color = if (focused) colors.onAccent else colors.textFaint) }
        }
    }
}

@Composable
private fun FindSubtitles(controller: LivePlayerController, subtitles: SubtitlesRepository, focus: FocusRequester, onDone: () -> Unit) {
    val colors = AppTheme.colors
    val item = controller.vod ?: return
    val scope = rememberCoroutineScope()
    var results by remember { mutableStateOf<List<SubtitleResult>?>(null) }
    var message by remember { mutableStateOf<String?>("Searching OpenSubtitles…") }
    var busy by remember { mutableStateOf(false) }

    LaunchedEffect(item.url) {
        try {
            val found = subtitles.search(item, controller.frameRate)
            results = found
            message = if (found.isEmpty()) "OpenSubtitles has nothing for this in your language." else null
        } catch (e: Exception) {
            message = e.message ?: "The search didn't work."
        }
    }
    LaunchedEffect(results) {
        if (results.isNullOrEmpty()) return@LaunchedEffect
        withFrameNanos { }
        runCatching { focus.requestFocus() }
    }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Label(text = "OpenSubtitles", style = AppType.headline, modifier = Modifier.padding(bottom = 4.dp))
        val list = results.orEmpty()
        message?.let {
            // (With nothing to choose yet, the keys wait here rather than going to the buttons underneath.)
            val waiting = if (list.isEmpty()) Modifier.focusRequester(focus).focusable() else Modifier
            Label(text = it, style = AppType.body, color = colors.accent, maxLines = 3, modifier = waiting)
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            itemsIndexed(list) { index, result ->
                FocusSurface(
                    onClick = {
                        if (busy) return@FocusSurface
                        busy = true
                        message = "Downloading…"
                        // (The player may only be spoken to from the screen's own thread, wherever the download ended.)
                        scope.launch(kotlinx.coroutines.Dispatchers.Main) {
                            try {
                                val file = subtitles.download(result)
                                controller.addSubtitles(file, result.language.ifBlank { subtitles.language() }, result.release)
                                onDone()
                            } catch (e: Exception) {
                                println("PROBE " + e.stackTraceToString().take(3000))
                                message = e.message ?: "The download didn't work."
                            } finally {
                                busy = false
                            }
                        }
                    },
                    modifier = (if (index == 0) Modifier.focusRequester(focus) else Modifier).fillMaxWidth().heightIn(min = 52.dp),
                    shape = RoundedCornerShape(6.dp),
                    container = Color.Transparent,
                    outlined = false,
                    focusScale = 1.01f,
                ) {
                    // (Two lines: the names are long, and it's the end that tells them apart.)
                    Column(modifier = Modifier.align(Alignment.CenterStart).padding(horizontal = 12.dp, vertical = 7.dp)) {
                        Label(text = result.release.ifBlank { "Subtitles" }, style = AppType.title, maxLines = 2)
                        Label(
                            text = listOfNotNull(
                                Locale.forLanguageTag(result.language).getDisplayLanguage(Locale.UK).ifBlank { result.language },
                                "${result.downloads} downloads",
                                if (result.hearingImpaired) "Hearing impaired" else null,
                            ).joinToString(" · "),
                            style = AppType.caption,
                            color = colors.textDim,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

private fun clock(millis: Long): String {
    val total = millis / 1000
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

/** Far enough in that starting again is worth offering. */
private const val PART_WAY_MILLIS = 10_000L

private const val STEP_MILLIS = 30_000L
private const val BIG_STEP_MILLIS = 300_000L
private const val SCRUB_SETTLE_MILLIS = 500L
private const val HIDE_MILLIS = 8_000L

/** Live TV details for the controls: logo, number and name, the programme on, its times, what's next. */
@Composable
fun LiveInfo(controller: LivePlayerController) {
    val colors = AppTheme.colors
    val channel = controller.current ?: return
    val now = controller.nowNext.firstOrNull()
    val next = controller.nowNext.getOrNull(1)
    val clockNow = System.currentTimeMillis()
    Row(horizontalArrangement = Arrangement.spacedBy(18.dp), verticalAlignment = Alignment.Top) {
        app.tvplayer.ui.components.Logo(url = channel.logo, modifier = Modifier.size(width = 84.dp, height = 60.dp))
        Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.weight(1f)) {
            Label(text = "${channel.number}  ${channel.name}", style = InfoName, maxLines = 1)
            if (now != null) {
                Label(text = now.title, style = InfoTitle, maxLines = 1)
                val left = ((now.stop - clockNow) / 60_000).coerceAtLeast(0)
                Label(
                    text = listOfNotNull(
                        "${app.tvplayer.ui.components.clockTime(now.start)}–${app.tvplayer.ui.components.clockTime(now.stop)}",
                        if (clockNow in now.start until now.stop) "$left min left" else null,
                        now.category,
                    ).joinToString("  ·  "),
                    style = InfoMeta,
                    color = colors.accent,
                )
                now.description?.let { Label(text = it, style = InfoBody, color = colors.textDim, maxLines = 2) }
            } else {
                Label(text = "No programme information", style = InfoBody, color = colors.textDim)
            }
            if (next != null) {
                Label(
                    text = "Next  ${app.tvplayer.ui.components.clockTime(next.start)}  ${next.title}",
                    style = InfoMeta,
                    color = colors.textDim,
                    maxLines = 1,
                )
            }
        }
    }
}

/** Film or episode details for the controls: title, year, rating, length and plot. */
@Composable
fun VodInfo(title: String, details: app.tvplayer.data.db.MetadataEntity?) {
    val colors = AppTheme.colors
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Label(text = title, style = InfoName, maxLines = 1)
        val meta = listOfNotNull(
            details?.year?.toString(),
            details?.rating?.let { "★ %.1f".format(it) },
            details?.runtimeMinutes?.let { "${it / 60}h ${it % 60}m" },
            details?.genres,
        ).joinToString("  ·  ")
        if (meta.isNotEmpty()) Label(text = meta, style = InfoMeta, color = colors.accent, maxLines = 1)
        details?.overview?.let { Label(text = it, style = InfoBody, color = colors.textDim, maxLines = 3) }
    }
}

private val InfoName = AppType.detailTitle
private val InfoTitle = AppType.title.copy(fontSize = 20.sp, lineHeight = 24.sp)
private val InfoMeta = AppType.metaLarge
private val InfoBody = AppType.bodyLarge

/** A quality label ("4K", "FHD") back to its rank. */
private fun qualityRank(label: String): Int =
    app.tvplayer.core.channels.Quality.entries.firstOrNull { it.label == label }?.rank ?: 0
