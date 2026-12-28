package app.tvplayer.player

import android.net.Uri
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.nativeKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.tvplayer.core.player.GatheredSkips
import app.tvplayer.core.player.Reopenings
import app.tvplayer.ui.components.Label
import app.tvplayer.ui.theme.AppTheme
import app.tvplayer.ui.theme.AppType
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.interfaces.IMedia
import org.videolan.libvlc.util.VLCVideoLayout

/** A stream for the backup player: its address and headers, and where to start in it. */
data class BackupStream(
    val url: String,
    val title: String,
    val userAgent: String?,
    val referrer: String?,
    val live: Boolean,
    val startMs: Long = 0,
    /** The viewer's lip-sync setting, in milliseconds. */
    val audioDelayMs: Int = 0,
    /** Subtitles moved against the picture, in milliseconds (positive: later). */
    val subtitleDelayMs: Int = 0,
    /** Counts the times it's been opened again (after the network dropped). */
    val opened: Int = 0,
    /** A past programme: like the normal player, its quick skips are a minute. */
    val catchup: Boolean = false,
    /** Subtitle files downloaded for this film or episode, the latest first. */
    val subtitles: List<java.io.File> = emptyList(),
    /** Show the first of [subtitles] (rather than the film's own, or none). */
    val showDownloaded: Boolean = true,
    /** The language wanted ("en"), and the name of the track chosen for this title before, if one was. */
    val audioLanguage: String? = null,
    val audioName: String? = null,
    val subtitleLanguage: String? = null,
    val subtitleName: String? = null,
    /** Subtitles were turned off for this title. */
    val subtitlesOff: Boolean = false,
    /** Whole, zoomed or stretched, as chosen for this title. */
    val fit: PictureFit = PictureFit.WHOLE,
)

/**
 * VLC draws subtitles itself (Skyfall's own subtitles can't be shown over it). Its defaults are a narrow
 * typeface on a heavy outline; these follow the chosen look instead: the standard typeface, its colour
 * and size, and a soft shadow (Netflix style), a box or an outline.
 */
internal fun vlcSubtitleOptions(look: app.tvplayer.data.SubtitleLook): List<String> {
    val colour = when (look.colour) {
        "yellow" -> 0xFFE650
        "grey" -> 0xD9D9D9
        else -> 0xFFFFFF
    }
    // VLC's relative size: a smaller number is bigger text (16 is its normal).
    val relative = (16f * 100f / look.size.coerceIn(50, 200)).toInt().coerceIn(8, 30)
    val options = mutableListOf(
        "--freetype-font=sans-serif",
        "--freetype-color=$colour",
        "--freetype-rel-fontsize=$relative",
    )
    when (look.style) {
        "box" -> options += listOf("--freetype-background-opacity=${(look.boxOpacity * 255 / 100).coerceIn(0, 255)}", "--freetype-outline-thickness=0")
        "netflix", "shadow" -> options += listOf("--freetype-outline-thickness=2", "--freetype-outline-opacity=140", "--freetype-shadow-opacity=200", "--freetype-shadow-distance=0.05")
        "outline" -> options += listOf("--freetype-outline-thickness=4")
        else -> options += listOf("--freetype-outline-thickness=0", "--freetype-shadow-opacity=0")
    }
    return options
}

/**
 * One opening of VLC: its engine, its player and the view it draws in. Used from the screen's thread only.
 * Everything asked of the player goes through [ask], which does nothing once it's been let go of.
 */
private class BackupEngine(private val vlc: LibVLC, private val player: MediaPlayer, val layout: VLCVideoLayout?) {
    private var media: Media? = null
    private var hold: BackupHold.Hold? = null
    var gone = false
        private set

    fun <T> ask(what: (MediaPlayer) -> T): T? = if (gone) null else runCatching { what(player) }.getOrNull()

    /** Plays on after a pause (not before anything's been opened, which it does by itself). */
    fun carryOn() {
        if (media != null) ask { it.play() }
    }

    /** Pictures a second, if the stream says. */
    fun frameRate(): Float? = ask { it.currentVideoTrack }
        ?.takeIf { it.frameRateNum > 0 && it.frameRateDen > 0 }
        ?.let { it.frameRateNum.toFloat() / it.frameRateDen }
        ?.takeIf { it in 10f..121f }

    /** How many pictures it has shown, or null before anything's open. */
    fun picturesShown(): Int? = if (gone) null else runCatching { media?.stats?.displayedPictures }.getOrNull()

    fun open(make: (LibVLC) -> Media) {
        if (gone) return
        hold = BackupHold.take()
        val opened = make(vlc)
        media = opened
        player.media = opened
        player.play()
    }

    private var chosen = false

    /** The sound and subtitles chosen for this title, once its tracks are known (the first time it plays). */
    fun choose(stream: BackupStream) {
        if (chosen) return
        chosen = true
        stream.audioName?.let { name -> trackNamed(IMedia.Track.Type.Audio, name)?.let { id -> ask { it.setAudioTrack(id) } } }
        val file = stream.subtitles.firstOrNull().takeIf { stream.showDownloaded }
        when {
            stream.subtitlesOff -> ask { it.setSpuTrack(-1) }
            file != null -> ask { it.addSlave(IMedia.Slave.Type.Subtitle, Uri.fromFile(file), true) }
            else -> stream.subtitleName?.let { name -> trackNamed(IMedia.Track.Type.Text, name)?.let { id -> ask { it.setSpuTrack(id) } } }
        }
    }

    private fun trackNamed(type: Int, name: String): Int? = runCatching {
        val opened = media ?: return null
        if (name.isBlank()) return null
        (0 until opened.trackCount).mapNotNull { opened.getTrack(it) }.firstOrNull { it.type == type && it.description == name }?.id
    }.getOrNull()

    /**
     * Lets go of everything. Stopping waits for VLC's reading and decoding to finish, which on a dead
     * connection takes seconds, so only the view is dealt with here and the rest is done on another thread.
     */
    fun letGo() {
        if (gone) return
        gone = true
        layout?.keepScreenOn = false
        runCatching { player.setEventListener(null) }
        runCatching { player.detachViews() }
        val opened = media
        media = null
        (hold ?: BackupHold.take()).letGo(listOf({ player.stop() }, { opened?.release() }, { player.release() }, { vlc.release() }))
    }
}

/**
 * The backup player: VLC's engine, used when the normal player can't play a stream. It copes with
 * streams that are slightly out of spec, unusual codecs and odd server behaviour. OK pauses, Left and
 * Right skip 10 seconds (films), Up and Down change channel (live), Back closes it.
 */
@Composable
fun BackupPlayerLayer(
    stream: BackupStream,
    /** Why the normal player gave up, said again if the backup player can't play it either. */
    firstProblem: String? = null,
    onZap: ((Int) -> Unit)?,
    onClose: () -> Unit,
    /** Where it's got to and how long it is, every so often, so the place is kept. */
    onPlace: (Long, Long) -> Unit = { _, _ -> },
    /** A film or episode reached its end. */
    onEnded: () -> Unit = onClose,
    /** Back to the normal player from this point (films and episodes). */
    onNormalPlayer: ((Long) -> Unit)? = null,
    /** There's a picture, after this many milliseconds of playing (told once there is one, and again after a minute). */
    onPictureShown: (Long) -> Unit = {},
    /** It can't show it either. True if something else is being tried instead. */
    onCouldNot: () -> Boolean = { false },
    /** The film's own frame rate, once there's a picture, so the TV can match it. */
    onFrameRate: (Float) -> Unit = {},
    /** The subtitle look chosen in Settings, followed as far as VLC's own subtitles allow. */
    subtitleLook: app.tvplayer.data.SubtitleLook = app.tvplayer.data.SubtitleLook(),
) {
    val colors = AppTheme.colors
    val context = LocalContext.current
    var problem by remember(stream) { mutableStateOf<String?>(null) }
    var state by remember { mutableStateOf("Opening with the backup player…") }
    var playing by remember { mutableStateOf(false) }
    // Where it is, which is also where it starts whenever it has to be opened again.
    var position by remember(stream) { mutableLongStateOf(if (stream.live) 0L else stream.startMs) }
    var length by remember(stream) { mutableLongStateOf(0L) }
    // Paused by the viewer: it stays so when it's opened again (after Home, or the network dropping).
    var paused by remember(stream.title) { mutableStateOf(false) }
    var bannerToken by remember { mutableIntStateOf(0) }
    var bannerVisible by remember { mutableStateOf(true) }
    val focus = remember { FocusRequester() }

    // Sound but no picture from the box's video chip: the same again, decoded by the processor instead.
    var software by remember(stream) { mutableStateOf(false) }
    // Goes up each time the same stream is opened afresh.
    var round by remember(stream) { mutableIntStateOf(0) }
    // It has come to an end or failed: nothing's open until it's opened afresh.
    var over by remember(stream) { mutableStateOf(false) }
    var hasPlayed by remember(stream) { mutableStateOf(false) }
    val reopenings = remember(stream) { Reopenings() }
    // Where a run of skips has got to, until the player is there itself.
    var skipTo by remember(stream) { mutableStateOf<Long?>(null) }
    val scope = rememberCoroutineScope()
    // Catch-up can only be asked for from a whole minute, so its quick skips are a minute (as in the normal player).
    val skipMillis = if (stream.catchup) 60_000L else 10_000L
    val skipJob = remember { arrayOfNulls<Job>(1) }
    val reopenJob = remember { arrayOfNulls<Job>(1) }
    val current = androidx.compose.runtime.rememberUpdatedState(onCouldNot)
    val shown = androidx.compose.runtime.rememberUpdatedState(onPictureShown)
    val rate = androidx.compose.runtime.rememberUpdatedState(onFrameRate)

    fun couldNot() {
        if (!current.value()) problem = "The backup player couldn't play it either." + (firstProblem?.let { " $it." } ?: " It may be off air.")
    }

    // VLC's engine, player and view live as long as this layer, or until it's opened another way.
    val engine = remember(stream, software, round) {
        runCatching {
            // (Its counts of pictures shown are kept on: they say whether there's anything on screen.)
            val basic = arrayListOf("--network-caching=2000", "--http-reconnect")
            // If this box's VLC won't take the subtitle options, it still opens without them.
            val vlc = runCatching { LibVLC(context, ArrayList(basic + vlcSubtitleOptions(subtitleLook))) }.getOrElse { LibVLC(context, basic) }
            BackupEngine(vlc, MediaPlayer(vlc), runCatching { VLCVideoLayout(context) }.getOrNull())
        }.onFailure { problem = "The backup player isn't available on this device." }.getOrNull()
    }

    /** Opens the same stream again from where it was. */
    fun openAgain() {
        reopenJob[0]?.cancel()
        problem = null
        over = false
        round++
    }

    /** A live channel's stream stopped: opened again after a moment, a few times over, before saying so. */
    fun dropped() {
        val wait = reopenings.next() ?: return couldNot()
        state = "Opening with the backup player…"
        bannerToken++
        reopenJob[0]?.cancel()
        reopenJob[0] = scope.launch {
            delay(wait)
            openAgain()
        }
    }

    /**
     * Left and Right, gathered into one jump made once they stop: each press used to ask the provider
     * afresh, and most were lost because VLC's clock doesn't move until it's there.
     */
    fun skip(by: Long) {
        if (stream.live || engine == null || engine.ask { it.isSeekable } != true) return
        skipTo = GatheredSkips.press(skipTo, position, by, length)
        skipJob[0]?.cancel()
        skipJob[0] = scope.launch {
            delay(SKIP_GATHER_MILLIS)
            val to = skipTo ?: return@launch
            engine.ask { it.time = to }
            // (Landing well short, on a whole picture: its place isn't held on the screen for ever.)
            var waited = 0L
            while (waited < SKIP_SETTLE_MILLIS && !GatheredSkips.arrived(to, position)) {
                delay(100)
                waited += 100
            }
            // Paused, the clock says nothing until it plays again.
            if (paused) position = to
            skipTo = null
        }
    }

    val layout = engine?.layout

    DisposableEffect(engine) {
        if (engine == null) return@DisposableEffect onDispose { }
        // (With a layer of its own for subtitles, VLC should draw straight to the screen: quicker, and HDR
        // kept. Off until it has been tried on the boxes.)
        val subtitleLayer = context.getSharedPreferences("backup_player", android.content.Context.MODE_PRIVATE).getBoolean("subtitle_layer", false)
        if (layout != null) engine.ask { it.attachViews(layout, null, subtitleLayer, false) }
        when (stream.fit) {
            PictureFit.WHOLE -> Unit
            PictureFit.ZOOM -> engine.ask { it.setVideoScale(MediaPlayer.ScaleType.SURFACE_FIT_SCREEN) }
            PictureFit.STRETCH -> engine.ask { it.setVideoScale(MediaPlayer.ScaleType.SURFACE_FILL) }
        }
        val listener = MediaPlayer.EventListener { event ->
            when (event.type) {
                MediaPlayer.Event.Playing -> {
                    if (stream.audioDelayMs != 0) engine.ask { it.setAudioDelay(stream.audioDelayMs * 1_000L) }
                    if (stream.subtitleDelayMs != 0) engine.ask { it.setSpuDelay(stream.subtitleDelayMs * 1_000L) }
                    engine.choose(stream)
                    layout?.keepScreenOn = true
                    playing = true
                    hasPlayed = true
                    // Opened again after being left paused: its picture turns up, and it waits there.
                    if (paused) engine.ask { it.pause() }
                    state = if (software) "Playing with the backup player (by the box's processor, which can be jerky in 4K)" else "Playing with the backup player"
                }
                // Paused, the TV may sleep as usual (no picture left burning in).
                MediaPlayer.Event.Paused, MediaPlayer.Event.Stopped -> {
                    layout?.keepScreenOn = false
                    playing = false
                }
                MediaPlayer.Event.Buffering -> if (event.buffering < 100f) state = "Buffering… ${event.buffering.toInt()}%"
                // (Opened part-way in, it can say nought before it has got there.)
                MediaPlayer.Event.TimeChanged -> if (event.timeChanged > 0) position = event.timeChanged
                // Subtitles turned off for this title: VLC may choose some by itself as each turns up.
                MediaPlayer.Event.ESAdded -> if (stream.subtitlesOff && event.esChangedType == IMedia.Track.Type.Text) {
                    engine.ask { it.setSpuTrack(-1) }
                }
                MediaPlayer.Event.LengthChanged -> length = event.lengthChanged
                MediaPlayer.Event.EncounteredError -> {
                    over = true
                    playing = false
                    if (stream.live && (hasPlayed || reopenings.trying)) dropped() else couldNot()
                }
                MediaPlayer.Event.EndReached -> {
                    over = true
                    playing = false
                    when {
                        // (A stream that can't be paused is ended instead: OK opens it again.)
                        paused -> Unit
                        // The server closed it: its last picture used to stay there for ever.
                        stream.live -> dropped()
                        else -> {
                            if (length > 0) onPlace(length, length)
                            onEnded()
                        }
                    }
                }
            }
        }
        engine.ask { it.setEventListener(listener) }
        onDispose {
            skipJob[0]?.cancel()
            skipTo?.let { position = it }
            skipTo = null
            reopenJob[0]?.cancel()
            playing = false
            engine.letGo()
        }
    }

    // Opened once the last stream has been let go of (many providers allow one connection).
    LaunchedEffect(engine) {
        if (engine == null) return@LaunchedEffect
        BackupHold.awaitFree()
        runCatching {
            engine.open { vlc ->
                Media(vlc, Uri.parse(stream.url)).apply {
                    stream.userAgent?.let { addOption(":http-user-agent=$it") }
                    stream.referrer?.let { addOption(":http-referrer=$it") }
                    // (Opened a second time, it carries on from where the first got to.)
                    if (position > 0 && !stream.live) addOption(":start-time=${position / 1000}")
                    language(stream.audioLanguage)?.let { addOption(":audio-language=$it") }
                    if (!stream.subtitlesOff) language(stream.subtitleLanguage)?.let { addOption(":sub-language=$it") }
                    // (Said here as well, or turning the video chip on puts it back to 1.5 seconds.)
                    addOption(":network-caching=2000")
                    setHWDecoderEnabled(!software, false)
                }
            }
        }.onFailure {
            over = true
            couldNot()
        }
    }

    // Whether there's anything to see: sound alone for ten seconds means this way can't show it.
    LaunchedEffect(engine) {
        var played = 0L
        var seen = false
        while (true) {
            delay(500)
            if (!playing) continue
            played += 500
            if (played >= STEADY_MILLIS) reopenings.startAgain()
            if (engine == null) return@LaunchedEffect
            if (!seen) {
                val pictures = engine.picturesShown() ?: continue
                if (pictures > 0) {
                    seen = true
                    notePicture(stream, software)
                    shown.value(played)
                    engine.frameRate()?.let { rate.value(it) }
                } else if (played >= NO_PICTURE_MILLIS && (engine.ask { it.videoTracksCount } ?: 0) > 0) {
                    if (!software) {
                        state = "No picture yet: trying another way…"
                        bannerToken++
                        playing = false
                        software = true
                    } else if (!current.value()) {
                        problem = "Neither player can show this picture on this box" + (firstProblem?.let { " ($it)" } ?: "") + ". Another copy of it, in HD, should play."
                    }
                    return@LaunchedEffect
                }
            } else if (played >= CHOSEN_MILLIS) {
                shown.value(played)
                return@LaunchedEffect
            }
        }
    }

    LaunchedEffect(stream) {
        while (true) {
            delay(2_000)
            if (!stream.live && playing) onPlace(position, length)
        }
    }

    // Leaving Skyfall lets go of the stream, the decoder and VLC's memory, as the normal player does; coming
    // back opens it again at the same place (live TV: at now), paused if it was paused. Nothing is redrawn
    // while Skyfall is away, so letting go is done here and not by the effects above.
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(engine, lifecycle) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_STOP -> if (engine != null) {
                    skipTo?.let { position = it }
                    skipTo = null
                    skipJob[0]?.cancel()
                    reopenJob[0]?.cancel()
                    if (!stream.live && playing) onPlace(position, length)
                    playing = false
                    engine.letGo()
                }
                androidx.lifecycle.Lifecycle.Event.ON_START -> if (engine?.gone == true) {
                    reopenings.startAgain()
                    openAgain()
                }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(bannerToken) {
        bannerVisible = true
        delay(5_000)
        if (problem == null) bannerVisible = false
    }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    BackHandler { onClose() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .focusRequester(focus)
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                if (engine == null) return@onPreviewKeyEvent false
                bannerToken++
                when (event.key) {
                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter, Key.MediaPlayPause, Key.MediaPlay, Key.MediaPause -> {
                        // Once a press: held, it used to pause and play over and over.
                        if (event.nativeKeyEvent.repeatCount == 0) {
                            paused = playing && !paused
                            when {
                                !over -> if (paused) engine.ask { it.pause() } else engine.carryOn()
                                // (Already being opened again, it's left to it.)
                                reopenJob[0]?.isActive != true -> {
                                    reopenings.startAgain()
                                    openAgain()
                                }
                            }
                        }
                        true
                    }
                    Key.DirectionLeft, Key.MediaRewind -> {
                        skip(-skipMillis)
                        true
                    }
                    Key.DirectionRight, Key.MediaFastForward -> {
                        skip(skipMillis)
                        true
                    }
                    // The same way round as the main player: Up is the next channel.
                    Key.DirectionUp, Key.ChannelUp -> {
                        onZap?.invoke(1)
                        onZap != null
                    }
                    Key.DirectionDown, Key.ChannelDown -> {
                        if (onNormalPlayer != null && !stream.live) {
                            onNormalPlayer(skipTo ?: engine.ask { it.time }?.takeIf { it > 0 } ?: position)
                            return@onPreviewKeyEvent true
                        }
                        onZap?.invoke(-1)
                        onZap != null
                    }
                    else -> false
                }
            }
            .focusable(),
    ) {
        if (layout != null) androidx.compose.runtime.key(layout) {
            AndroidView(
                factory = {
                    layout.apply {
                        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                        isFocusable = false
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (bannerVisible || problem != null) {
            Column(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.6f))
                    .padding(horizontal = 48.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Label(text = stream.title, style = AppType.headline, maxLines = 1)
                Label(text = problem ?: state, style = AppType.title, color = if (problem != null) colors.accent else colors.textDim, maxLines = 3)
                val times = if (!stream.live && length > 0) "  ·  ${clockText(skipTo ?: position)} / ${clockText(length)}" else ""
                Label(
                    text = (if (stream.live) "Up/Down change channel" else if (stream.catchup) "Left/Right skip 1 min" else "Left/Right skip 10 s") +
                        (if (onNormalPlayer != null && !stream.live) "  ·  Down: back to the normal player" else "") +
                        "  ·  OK ${if (playing) "pauses" else "plays"}  ·  Back to close$times",
                    style = AppType.label,
                    color = colors.textFaint,
                )
            }
        }
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(24.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(Color.Black.copy(alpha = 0.55f))
                .padding(horizontal = 10.dp, vertical = 5.dp),
        ) { Label(text = "BACKUP PLAYER", style = AppType.caption, color = colors.accent) }
    }
}

/** The plain language code VLC knows: "en" for "en-GB", null for none. */
private fun language(tag: String?): String? = tag?.takeWhile { it.isLetter() }?.lowercase()?.takeIf { it.length in 2..3 && it != "und" }

/** Which way the backup player ended up showing something, for the Speed report. */
private fun notePicture(stream: BackupStream, software: Boolean) = app.tvplayer.ui.components.Timing.note(
    "Backup player",
    "${stream.title}: showing a picture" + if (software) ", decoded by the processor" else ", decoded by the video chip",
)

private const val NO_PICTURE_MILLIS = 10_000L
private const val CHOSEN_MILLIS = 60_000L

/** Presses this close together are one skip, and how long its place is shown while VLC gets there. */
private const val SKIP_GATHER_MILLIS = 260L
private const val SKIP_SETTLE_MILLIS = 2_000L

/** A live channel that has played this long is trusted again: its drops are counted from nought. */
private const val STEADY_MILLIS = 30_000L

private fun clockText(millis: Long): String {
    val s = millis / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}
