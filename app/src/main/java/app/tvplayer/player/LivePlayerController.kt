package app.tvplayer.player

import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.Dispatchers
import java.util.Locale
import java.io.File
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Format
import androidx.media3.common.C
import android.net.Uri
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import app.tvplayer.core.player.KeptTrack
import app.tvplayer.core.player.PictureRescue
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import app.tvplayer.core.live.CopyFailure
import app.tvplayer.core.live.FilmRetry
import app.tvplayer.core.live.Lineup
import app.tvplayer.core.live.LineupChannel
import app.tvplayer.core.live.NextStep
import app.tvplayer.core.live.Reconnect
import app.tvplayer.core.live.Retry
import app.tvplayer.data.ChannelsRepository
import app.tvplayer.data.SettingsRepository
import app.tvplayer.data.db.ChannelEntity
import app.tvplayer.data.db.ProgrammeEntity
import app.tvplayer.data.db.ProgressEntity
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient

sealed interface PlaybackStatus {
    data object Idle : PlaybackStatus
    data object Loading : PlaybackStatus
    data object Playing : PlaybackStatus
    data class Reconnecting(val attempt: Int) : PlaybackStatus
    data object TryingBackup : PlaybackStatus
    data object Failed : PlaybackStatus
    data object NoChannels : PlaybackStatus
    data object Finished : PlaybackStatus
    data class UpNext(val title: String, val seconds: Int) : PlaybackStatus
    /** Episodes have played on their own for a long while with no remote press: paused, asking before the next. */
    data class StillWatching(val title: String) : PlaybackStatus
    /** Live TV ran for hours with no remote press: stopped (saving the connection), OK starts it again. */
    data class LiveIdle(val channel: String, val hours: Int) : PlaybackStatus
}

/** The group name that stands for the viewer's favourite channels. */
private const val MAX_SUBTITLE_DELAY_MS = 10_000
const val FAVOURITES_GROUP = "\u0000favourites"

/** A film or episode to play. */
/** How the picture fills the screen. */
enum class PictureFit(val label: String, val detail: String) {
    WHOLE("Whole picture", "As made, with black bars if its shape differs from the TV's"),
    ZOOM("Zoom to fill", "Fills the screen; the edges are cut off"),
    STRETCH("Stretch to fill", "Fills the screen; the picture is stretched to fit"),
}

data class VodItem(
    val url: String,
    val title: String,
    val poster: String? = null,
    val userAgent: String? = null,
    val referrer: String? = null,
    /** Start at the beginning even if the viewer got part-way before. */
    val fromStart: Boolean = false,
    /** For a past programme from a channel's catch-up: how to ask the server for it from any point. */
    val catchupPlan: CatchupPlan? = null,
    /** Other versions of the same film (other qualities, languages, providers), tried in turn if this one won't play. */
    val alternatives: List<VodItem> = emptyList(),
    /** Which version this is ("4K · EN"), for saying so when it changes. */
    val versionLabel: String? = null,
    /** An episode's own name, when the playlist gives it. */
    val episodeName: String? = null,
) {
    /** A past programme from a channel's catch-up: not kept in Continue watching. */
    val catchup: Boolean get() = catchupPlan != null
}

/**
 * Everything needed to ask the provider for a past programme from any minute into it. Catch-up
 * streams usually can't be skipped through like a film, so moving within one starts a fresh request
 * from the new time.
 */
data class CatchupPlan(
    val liveUrl: String,
    val type: String?,
    val source: String?,
    val zone: java.time.ZoneId,
    val startMs: Long,
    val endMs: Long,
    /** Settings › Player › Catch-up timing: moves the times asked for, for providers whose clocks are off. */
    val shiftMs: Long = 0,
) {
    val lengthMs: Long get() = endMs - startMs

    fun urlFrom(offsetMs: Long): String = app.tvplayer.core.catchup.Catchup.url(
        liveUrl,
        type,
        source,
        app.tvplayer.core.catchup.CatchupWindow(startMs + offsetMs + shiftMs, endMs + shiftMs, System.currentTimeMillis()),
        zone,
    )
}

/** For the walkthrough, whose film is a silent recording: its missing picture isn't anything wrong. */
@Volatile internal var soundIsEnough = false

/**
 * Plays live channels and keeps them playing.
 *
 * When a stream drops it reconnects up to three times, waiting a little longer each time. If that
 * fails it moves on to the channel's next copy (the provider's other qualities and backups) before
 * giving up; a copy that won't even start gives way sooner ([Retry]). A stream that sits buffering
 * for too long is treated as dropped.
 *
 * Its properties are Compose state, so screens redraw when they change.
 */
@OptIn(UnstableApi::class)
class LivePlayerController(
    private val context: Context,
    private val http: OkHttpClient,
    private val channels: ChannelsRepository,
    private val settings: SettingsRepository,
    private val scope: CoroutineScope,
) {
    var lineup by mutableStateOf(Lineup.EMPTY)
        private set

    /** The group the channel list and channel up/down are limited to; null means every channel. */
    var group by mutableStateOf<String?>(null)
        private set

    var current by mutableStateOf<LineupChannel?>(null)
        private set

    /** The copy of [current] being played. */
    var playingRow by mutableStateOf<ChannelEntity?>(null)
        private set

    var status by mutableStateOf<PlaybackStatus>(PlaybackStatus.Idle)
        private set

    /** Why it wouldn't play, in plain words, once [status] is Failed. */
    var problem by mutableStateOf<app.tvplayer.core.player.Explanation?>(null)
        private set

    /** What the player last saw go wrong (an HTTP error, no network, a format it can't read). */
    private var lastTrouble = app.tvplayer.core.player.Trouble.UNKNOWN
    private var lastHttp: Int? = null

    /** Gives up, saying why: [trouble], or what the player last saw go wrong. */
    private fun fail(trouble: app.tvplayer.core.player.Trouble? = null, picture: String? = null) {
        val why = trouble ?: lastTrouble
        val item = vod
        // A film with other versions, or a past programme from a channel with other copies: the next
        // is tried from the same point before giving up.
        val next = item?.alternatives?.firstOrNull()
        if (item != null && next != null) {
            val at = mediaPosition().coerceAtLeast(0)
            backupEnded()
            app.tvplayer.ui.components.Timing.note("Film version", "${item.versionLabel ?: "First version"} wouldn't play; trying ${next.versionLabel ?: "another version"}")
            versionNotice = (if (item.catchupPlan != null) "That copy of the channel wouldn't play it, so trying " else "That version wouldn't play, so trying ") +
                (next.versionLabel?.takeIf { it.isNotEmpty() } ?: "another version")
            val replacement = next.copy(alternatives = item.alternatives.drop(1))
            queue = queue.map { if (it.url == item.url) replacement else it }
            vod = replacement
            quietRetries = 0
            shortEnds = 0
            // (Still only after the rest: if no copy has it, what he's seen is all there is.)
            askedForRest = askedForRest && !begun
            clearTrouble()
            status = PlaybackStatus.Loading
            startVod(replacement, at)
            return
        }
        giveUp(why, picture)
    }

    /** Says what's wrong; the backup player takes over from here if it hasn't been tried. */
    private fun giveUp(why: app.tvplayer.core.player.Trouble, picture: String?) {
        val item = vod
        // (A stall still being waited out would turn this back into "Reconnecting".)
        cancelRecovery()
        if (made.isInitialized()) {
            // (The last channel may still be playing out what it had: it's this one that's failed.)
            if (handingOver) player.stop()
            decodersAsUsual()
        }
        handingOver = false
        problem = app.tvplayer.core.player.Problems.explain(
            trouble = why,
            http = lastHttp.takeIf { why == app.tvplayer.core.player.Trouble.HTTP },
            catchup = item?.catchupPlan != null,
            film = item != null && item.catchupPlan == null,
            picture = picture,
        )
        status = PlaybackStatus.Failed
    }

    /** Forgets the last problem: something new is starting. */
    private fun clearTrouble() {
        problem = null
        lastTrouble = app.tvplayer.core.player.Trouble.UNKNOWN
        lastHttp = null
    }

    /** Notes what kind of error the player hit, so a failure can say why. */
    private fun noteTrouble(error: PlaybackException) {
        val causes = generateSequence<Throwable>(error) { it.cause }.toList()
        val http = causes.filterIsInstance<androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException>().firstOrNull()?.responseCode
        lastHttp = http
        lastTrouble = when {
            http != null -> app.tvplayer.core.player.Trouble.HTTP
            causes.any { it is java.net.UnknownHostException } -> app.tvplayer.core.player.Trouble.NETWORK
            error.errorCode in 2000..2999 -> app.tvplayer.core.player.Trouble.NETWORK
            error.errorCode in 3000..4999 -> app.tvplayer.core.player.Trouble.FORMAT
            else -> app.tvplayer.core.player.Trouble.UNKNOWN
        }
    }

    /** For example "1080p · 50fps · 5.1", once the stream has started. */
    var streamInfo by mutableStateOf<String?>(null)

    /** The decoder showing the picture, and how many frames it has dropped since this started. */
    @Volatile private var videoDecoder: String? = null
    @Volatile private var framesDropped = 0

    /** Whether the sound playing goes to the TV or soundbar undecoded (passthrough). */
    @Volatile private var soundPassedThrough = false
        private set

    /** What's on the current channel now and next, when the TV guide knows. */
    var nowNext by mutableStateOf<List<ProgrammeEntity>>(emptyList())
        private set

    /** The film or episode playing, or null when watching live TV. */
    var vod by mutableStateOf<VodItem?>(null)
        private set

    /** Goes up by one whenever the film controls should appear. */
    var controlsToken by mutableIntStateOf(0)
        private set

    /** Goes up by one whenever the info banner should appear. */
    var bannerToken by mutableIntStateOf(0)
        private set

    /** The pause-and-rewind setting in force for the channel playing (minutes; 0 is off). */
    var timeshiftMinutes by mutableIntStateOf(30)
        private set

    /** True while live TV is playing from the pause-and-rewind recording. */
    var timeshiftActive by mutableStateOf(false)
        private set

    /** Keys of the viewer's favourite channels. */
    var favourites by mutableStateOf<Set<String>>(emptySet())
        private set

    val visibleChannels: List<LineupChannel>
        get() = if (group == FAVOURITES_GROUP) {
            app.tvplayer.data.FavouriteOrder.sort(lineup.channels.filter { it.key in favourites })
        } else {
            lineup.inGroup(group)
        }

    private var variantIndex = 0
    private var attempt = 0
    private var stopped = false

    /**
     * A channel has been asked for and the player hasn't been given it yet: whatever the player says
     * meanwhile is about the last one, running out of what it had left.
     */
    private var handingOver = false

    /** The player has a recording (this box's own files), not a connection to the provider. */
    private var playingRecording = false

    /** The copy playing has got as far as playing (read by the player's loading threads too). */
    @Volatile private var begun = false

    /** What's playing was paused by the viewer: started again by itself, it stays paused. */
    private var wantsPause = false

    /** An address to play directly rather than record, for now: it couldn't be recorded, or showed no picture that way. */
    @Volatile private var directNow: String? = null

    /** [directNow] is to find out whether it shows a picture that way, to remember it. */
    private var directTrial = false

    /** This channel's copies that wouldn't start, noted once another one has shown a picture. */
    private val wouldNotStart = HashMap<String, CopyFailure>()
    private val failedCopies = FailedCopies(context)
    private val recorderHttp by lazy { TimeshiftSession.clientFrom(http) }
    private var loadJob: Job? = null
    private var recentJob: Job? = null
    private var tuneJob: Job? = null
    private var retryJob: Job? = null
    private var stallJob: Job? = null
    private var guideJob: Job? = null
    private var progressJob: Job? = null
    /** Where what's been chosen is to start, until the player has it; null while that's still being looked up. */
    private var openAt: Long? = null

    /** The film, episode or past programme the player (or the backup player) really has: its place is that one's. */
    private var loadedUrl: String? = null
    private var queue: List<VodItem> = emptyList()

    /**
     * What follows a catch-up programme that's finished: set by the app to play the channel's next
     * programme from catch-up, or the channel live once catch-up has caught up with now.
     */
    var catchupNext: (suspend (VodItem) -> Unit)? = null
    private var upNextJob: Job? = null
    private var timeshift: TimeshiftSession? = null
    // Recordings left behind by a previous run are cleared away in the background.
    private val timeshiftRoot = File(context.cacheDir, "timeshift").also { root ->
        scope.launch(Dispatchers.IO) { TimeshiftSession.clearAll(root) }
    }

    /** A subtitle file downloaded for a film or episode. */
    private data class AddedSubtitle(val file: File, val language: String, val name: String) {
        /** Marks its track, so it can be told from the film's own. */
        val id: String get() = "added-" + file.nameWithoutExtension
    }

    /** Subtitle files added to the film playing (from OpenSubtitles), the latest first. */
    private var addedSubtitles: List<AddedSubtitle> = emptyList()

    /** The one just downloaded: shown as soon as its track turns up, whatever was chosen before. */
    private var justAdded: String? = null

    /** The files downloaded for this film or episode before, if the box still has them. */
    private fun subtitlesKept(item: VodItem): List<AddedSubtitle> =
        titlePrefs.getString(ADDED + item.url, null)?.lines().orEmpty().mapNotNull { line ->
            val (path, language, name) = line.split(SEP).takeIf { it.size == 3 } ?: return@mapNotNull null
            AddedSubtitle(File(path), language, name).takeIf { it.file.length() > 0 }
        }

    private fun subtitleSources(): List<MediaItem.SubtitleConfiguration> = addedSubtitles.map { added ->
        MediaItem.SubtitleConfiguration.Builder(Uri.fromFile(added.file))
            .setMimeType(MimeTypes.APPLICATION_SUBRIP)
            .setLanguage(added.language)
            .setLabel(added.name)
            .setId(added.id)
            .build()
    }

    // Lets players start on any frame in a TS stream, which makes channel changes noticeably quicker.
    private val extractors = DefaultExtractorsFactory().setTsExtractorFlags(TS_FLAGS)

    /** What this box can show, and which Dolby Vision to play as ordinary HDR. */
    private val boxPicture = BoxPicture(context)
    private val plainDolby = PlainDolby(extractors, boxPicture::playsPlain)

    /** Films the normal player couldn't show and the backup player could: straight to it next time. */
    private val backupFirst = BackupFirst(context)
    @Volatile private var backupAllowed = true

    private val audioDelay = AudioDelay()

    /** The video's frame rate, once known, so the TV can switch to a refresh rate that suits it. */
    var frameRate by mutableStateOf<Float?>(null)
        private set
    private val frameProbe = FrameProbe { fps ->
        frameRate = fps
        updateStreamInfo()
    }

    /** The subtitles to show now (drawn by [SubtitleOverlay]). */
    var cues by mutableStateOf<List<androidx.media3.common.text.Cue>>(emptyList())
        private set

    // What the subtitles have been, for when they're moved later: back to what was there, until they catch up.
    private val cuesShown = app.tvplayer.core.player.Moments<List<androidx.media3.common.text.Cue>>()
    private var cuesLatest: List<androidx.media3.common.text.Cue> = emptyList()
    private var cuesBack: Job? = null

    /** The time in the film the subtitles are at, in microseconds. */
    private fun subtitleClock(): Long = player.currentPosition * 1_000 - audioDelay.subtitleMicros

    private fun forgetCues() {
        cuesBack?.cancel()
        cuesBack = null
        cuesShown.clear()
    }

    private fun subtitlesMovedLater() {
        if (cuesBack?.isActive == true) return
        cuesBack = scope.launch {
            while (true) {
                val latest = cuesShown.latest ?: break
                val clock = subtitleClock()
                if (clock >= latest) break
                cues = cuesShown.at(clock).orEmpty()
                delay(40)
            }
            cues = cuesLatest
        }
    }

    /** The sound or subtitles being moved while watching, at the top of the screen ([SyncBar]); null when not. */
    var adjusting by mutableStateOf<Adjusting?>(null)
        private set

    fun startAdjusting(what: Adjusting) {
        adjusting = what
        // (It can only be judged with the film going.)
        wantsPause = false
        if (!player.playWhenReady) player.play()
    }

    fun stopAdjusting() {
        adjusting = null
    }

    private fun newStream() {
        forgetCues()
        cuesLatest = emptyList()
        cues = emptyList()
        frameRate = null
        framesDropped = 0
        frameProbe.reset()
        applyTitleSound()
    }

    // ---- Choices kept for each channel, film or series ----

    /** Lip sync, volume boost and the audio and subtitle tracks chosen, for each channel, film and series (on this box). */
    private val titlePrefs = context.getSharedPreferences("per_title", Context.MODE_PRIVATE)

    /**
     * What's playing, for keeping choices against: the channel, the film, or the series (so every episode
     * shares them). Catch-up goes with its channel's name.
     */
    private fun titleKey(): String? {
        val item = vod
        if (item != null) return keyOf(item)
        return current?.key?.let { "c|$it" }
    }

    private fun keyOf(item: VodItem) = "v|" + item.title.substringBefore(" · ").trim().lowercase()

    /** Whether lip sync and the boost are set for what's playing (rather than the everyday setting). */
    var soundIsOwn by mutableStateOf(false)
        private set

    private var globalAudioDelay = 0
    private val tracksApplied = HashSet<Int>()

    private fun applyTitleSound() {
        val key = titleKey()
        val own = key?.let { titlePrefs.getInt(DELAY + it, Int.MIN_VALUE) }?.takeIf { it != Int.MIN_VALUE }
        soundIsOwn = own != null
        val delay = own ?: globalAudioDelay
        audioDelayMs = delay
        audioDelay.micros = delay * 1_000L
        boostDb = key?.let { titlePrefs.getInt(BOOST + it, 0) } ?: 0
        audioDelay.decodeForBoost = boostDb > 0
        subtitleDelayMs = key?.let { titlePrefs.getInt(SUBS_DELAY + it, 0) } ?: 0
        audioDelay.subtitleMicros = subtitleDelayMs * 1_000L
        pictureFit = key?.let { titlePrefs.getString(FIT + it, null) }?.let { saved -> PictureFit.entries.firstOrNull { it.name == saved } } ?: PictureFit.WHOLE
        applyBoost()
        tracksApplied.clear()
        // A different film, series or channel starts from the usual track choices: subtitles turned off
        // (or a downloaded subtitle language) for one title mustn't carry over to the next. Its own
        // remembered choices are put back as soon as its tracks are known (applyRememberedTracks).
        if (key != tracksFor) {
            tracksFor = key
            // The everyday language choices (Settings › Player): sound in that language where the stream has
            // it, and subtitles turned on by themselves where there are some in the chosen language.
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .clearOverrides()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
                .setPreferredAudioLanguage(soundLanguage.ifEmpty { null })
                .setPreferredTextLanguage(subtitlesShown.ifEmpty { null })
                .build()
            // Speed belongs to the film or series it was set for: a new one starts at normal speed.
            if (player.playbackParameters.speed != 1f) player.setPlaybackSpeed(1f)
            speed = 1f
            audioDelay.decodeForSpeed = false
        }
    }

    @Volatile private var soundLanguage = ""
    @Volatile private var subtitlesShown = ""
    @Volatile private var liveIdleHours = SettingsRepository.DEFAULT_LIVE_IDLE_HOURS

    /** How fast a film or episode plays (1 = normal). Live TV always plays at normal speed. */
    var speed by mutableStateOf(1f)
        private set

    fun chooseSpeed(value: Float) {
        if (vod == null) return
        speed = value
        // Surround sound sent to the soundbar undecoded only plays at normal speed: this box decodes it instead,
        // so the film picks up from the same point. (Left so until the next title, as the boost is.)
        if (value != 1f && !audioDelay.decodeForSpeed) {
            audioDelay.decodeForSpeed = true
            if (soundPassedThrough) startOver()
        }
        player.setPlaybackSpeed(value)
        controlsToken++
    }

    /** The title the player's track choices were last set for. */
    private var tracksFor: String? = null

    /** Sound moved against the picture, in milliseconds (positive: later), for lip sync. */
    var audioDelayMs by mutableIntStateOf(0)
        private set

    fun changeAudioDelay(byMs: Int) {
        setAudioDelay(audioDelayMs + byMs)
    }

    /** Lip sync for what's playing, kept for it from now on. */
    fun setAudioDelay(ms: Int) {
        val value = ms.coerceIn(-SettingsRepository.MAX_AUDIO_DELAY_MS, SettingsRepository.MAX_AUDIO_DELAY_MS)
        audioDelayMs = value
        audioDelay.micros = value * 1_000L
        val key = titleKey()
        if (key != null) {
            titlePrefs.edit().putInt(DELAY + key, value).apply()
            soundIsOwn = true
        } else {
            scope.launch { settings.setAudioDelayMs(value) }
        }
    }

    /** Back to the everyday lip sync (Settings › Player) for what's playing. */
    fun resetAudioDelay() {
        titleKey()?.let { titlePrefs.edit().remove(DELAY + it).apply() }
        soundIsOwn = false
        audioDelayMs = globalAudioDelay
        audioDelay.micros = globalAudioDelay * 1_000L
    }

    /** How far the sound and the subtitles can be moved. */
    val mostSound: Int get() = SettingsRepository.MAX_AUDIO_DELAY_MS
    val mostSubtitles: Int get() = MAX_SUBTITLE_DELAY_MS

    /** Subtitles moved against the picture, in milliseconds (positive: later); kept for this film, series or channel. */
    var subtitleDelayMs by mutableIntStateOf(0)
        private set

    fun changeSubtitleDelay(byMs: Int) {
        val before = subtitleDelayMs
        subtitleDelayMs = (subtitleDelayMs + byMs).coerceIn(-MAX_SUBTITLE_DELAY_MS, MAX_SUBTITLE_DELAY_MS)
        audioDelay.subtitleMicros = subtitleDelayMs * 1_000L
        if (subtitleDelayMs > before) subtitlesMovedLater()
        titleKey()?.let { key ->
            if (subtitleDelayMs == 0) titlePrefs.edit().remove(SUBS_DELAY + key).apply() else titlePrefs.edit().putInt(SUBS_DELAY + key, subtitleDelayMs).apply()
        }
    }

    /** Extra loudness for a quiet channel or film, in decibels (0 is off); kept for it from now on. */
    var boostDb by mutableIntStateOf(0)
        private set
    private var enhancer: android.media.audiofx.LoudnessEnhancer? = null

    fun setBoost(db: Int) {
        boostDb = db.coerceIn(0, MAX_BOOST_DB)
        titleKey()?.let { key ->
            if (boostDb == 0) titlePrefs.edit().remove(BOOST + key).apply() else titlePrefs.edit().putInt(BOOST + key, boostDb).apply()
        }
        applyBoost()
        updateStreamInfo()
        // Surround sound sent to the soundbar undecoded can't be made louder by this box: for a boost,
        // this box decodes it instead, so the stream picks up from the same point decoded here.
        val wantDecode = boostDb > 0
        if (wantDecode != audioDelay.decodeForBoost) {
            audioDelay.decodeForBoost = wantDecode
            if (wantDecode && soundPassedThrough) startOver()
        }
    }

    /** How the picture fills the screen, kept for each film, series and channel (Picture in the controls). */
    var pictureFit by mutableStateOf(PictureFit.WHOLE)
        private set

    fun choosePictureFit(fit: PictureFit) {
        pictureFit = fit
        titleKey()?.let { key ->
            if (fit == PictureFit.WHOLE) titlePrefs.edit().remove(FIT + key).apply() else titlePrefs.edit().putString(FIT + key, fit.name).apply()
        }
        controlsToken++
    }

    /** Turns the boost on the player's sound up or off. (Sound sent straight to an amplifier as Dolby or DTS isn't changed.) */
    private fun applyBoost() {
        runCatching {
            val session = player.audioSessionId
            if (boostDb <= 0 || session == C.AUDIO_SESSION_ID_UNSET) {
                enhancer?.enabled = false
                return
            }
            val effect = enhancer ?: android.media.audiofx.LoudnessEnhancer(session).also { enhancer = it }
            effect.setTargetGain(boostDb * 100)
            effect.enabled = true
        }
    }

    private fun releaseBoost() {
        runCatching { enhancer?.release() }
        enhancer = null
    }

    /** Keeps the audio or subtitle track chosen for what's playing, to choose it again next time. */
    private fun rememberTrack(type: Int, option: TrackOption?) {
        val key = titleKey() ?: return
        val name = if (type == C.TRACK_TYPE_AUDIO) AUDIO else SUBS
        val format = option?.group?.getTrackFormat(option.index)
        val value = if (option == null || format == null) OFF else describe(format, place(player.currentTracks.groups.filter { it.type == type }, option.group, option.index))
            .save(sound = type == C.TRACK_TYPE_AUDIO)
        titlePrefs.edit().putString(name + key, value).apply()
    }

    /** Which of a kind's tracks this is, counting along them all. */
    private fun place(groups: List<Tracks.Group>, group: Tracks.Group?, index: Int): Int =
        groups.indexOf(group).let { at -> if (at < 0) -1 else groups.take(at).sumOf { it.length } + index }

    private fun describe(format: Format, place: Int) = KeptTrack(
        language = format.language.orEmpty(),
        label = format.label.orEmpty(),
        kind = format.sampleMimeType.orEmpty(),
        channels = format.channelCount.coerceAtLeast(0),
        roles = format.roleFlags,
        place = place,
        forced = format.isForced(),
        written = format.sampleMimeType !in PICTURE_SUBTITLES,
    )

    /** Only the lines in another language, which a film can carry beside the full subtitles. */
    private fun Format.isForced() = selectionFlags and C.SELECTION_FLAG_FORCED != 0 || label?.contains("forced", ignoreCase = true) == true

    /** The written subtitles to use instead of a selected picture track in the same language, if any. */
    private fun preferWritten(groups: List<Tracks.Group>): Pair<Tracks.Group, Int>? {
        var selected: Format? = null
        for (group in groups) for (i in 0 until group.length) if (group.isTrackSelected(i)) selected = group.getTrackFormat(i)
        val picked = selected ?: return null
        if (picked.sampleMimeType !in PICTURE_SUBTITLES) return null
        for (group in groups) for (i in 0 until group.length) {
            val format = group.getTrackFormat(i)
            if (group.isTrackSupported(i) && format.sampleMimeType !in PICTURE_SUBTITLES && format.language == picked.language && format.isForced() == picked.isForced()) return group to i
        }
        return null
    }

    /** (The player puts a number in front of the marks it's given.) */
    private fun Format.isAdded(mark: String) = id == mark || id?.endsWith(":$mark") == true

    /** Chooses the audio and subtitles kept for what's playing, as each kind of track turns up. */
    private fun applyRememberedTracks(tracks: Tracks) {
        val key = titleKey() ?: return
        val params = player.trackSelectionParameters.buildUpon()
        var changed = false
        for ((type, name) in listOf(C.TRACK_TYPE_AUDIO to AUDIO, C.TRACK_TYPE_TEXT to SUBS)) {
            if (type in tracksApplied) continue
            val groups = tracks.groups.filter { it.type == type }
            if (groups.isEmpty()) continue
            tracksApplied += type
            val added = justAdded?.takeIf { type == C.TRACK_TYPE_TEXT }
            if (added != null) {
                val group = groups.firstOrNull { (0 until it.length).any { i -> it.getTrackFormat(i).isAdded(added) } }
                if (group != null) {
                    params.setTrackTypeDisabled(type, false).setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, 0))
                    changed = true
                    continue
                }
            }
            val saved = titlePrefs.getString(name + key, null)
            if (saved == null) {
                // Chosen by the stream or the language setting: written subtitles (which take the style
                // setting) rather than pictures of text in the same language, where both are offered.
                if (type == C.TRACK_TYPE_TEXT) preferWritten(groups)?.let { (group, index) ->
                    params.setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, index))
                    changed = true
                }
                continue
            }
            if (saved == OFF) {
                if (type == C.TRACK_TYPE_TEXT) {
                    params.setTrackTypeDisabled(type, true)
                    changed = true
                }
                continue
            }
            val kept = KeptTrack.read(saved)
            var best: Pair<Tracks.Group, Int>? = null
            var bestScore = 0
            for (group in groups) {
                for (i in 0 until group.length) {
                    if (!group.isTrackSupported(i)) continue
                    val track = describe(group.getTrackFormat(i), place(groups, group, i))
                    val score = if (type == C.TRACK_TYPE_AUDIO) kept.soundMatch(track) else kept.subtitleMatch(track)
                    if (score > bestScore) {
                        bestScore = score
                        best = group to i
                    }
                }
            }
            val (group, index) = best ?: continue
            if (group.isTrackSelected(index)) continue
            params.setTrackTypeDisabled(type, false).setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, index))
            changed = true
        }
        if (changed) player.trackSelectionParameters = params.build()
    }

    /** Minutes the sleep timer was set for; 0 when it's off. */
    var sleepMinutes by mutableIntStateOf(0)
        private set

    /** When the sleep timer will stop playback, or null. */
    var sleepAt by mutableStateOf<Long?>(null)
        private set

    /** True in the last minute before the sleep timer stops playback. */
    var sleepWarning by mutableStateOf(false)
        private set

    /** Called when the sleep timer runs out, to close the player. */
    var onSleep: (() -> Unit)? = null
    private var sleepJob: Job? = null

    /** Off, 30 min, 1 hour, 1½ hours, 2 hours, then off again. */
    fun cycleSleep() {
        val options = SLEEP_OPTIONS
        val next = options[(options.indexOf(sleepMinutes).coerceAtLeast(0) + 1) % options.size]
        setSleep(next)
    }

    fun cancelSleep() = setSleep(0)

    private fun setSleep(minutes: Int) {
        sleepJob?.cancel()
        sleepWarning = false
        sleepMinutes = minutes
        if (minutes == 0) {
            sleepAt = null
            return
        }
        sleepUntil(System.currentTimeMillis() + minutes * 60_000L)
    }

    private fun sleepUntil(at: Long) {
        sleepAt = at
        sleepJob?.cancel()
        sleepWarning = false
        sleepJob = scope.launch {
            delay((at - System.currentTimeMillis() - 60_000L).coerceAtLeast(0))
            sleepWarning = true
            delay((at - System.currentTimeMillis()).coerceAtLeast(0))
            sleepWarning = false
            sleepMinutes = 0
            sleepAt = null
            onSleep?.invoke()
        }
    }

    /** How much is loaded ahead, and kept behind for skips back. */
    private val loads = bufferFor(context)

    /**
     * Made the first time it's needed, or in a quiet moment once Skyfall has opened ([warm]): making it
     * while the first screen was being drawn held that screen up.
     */
    private val made = lazy(LazyThreadSafetyMode.NONE) { makePlayer() }
    val player: ExoPlayer by made

    /** The player and the box's decoders got ready, so the first channel or film starts as quickly as the rest. */
    fun warm() {
        scope.launch(Dispatchers.IO) {
            runCatching {
                // Asking the box what it can decode is slow the first time on a TV box; the answers are kept.
                for (type in listOf(MimeTypes.VIDEO_H264, MimeTypes.VIDEO_H265, MimeTypes.VIDEO_MPEG2, MimeTypes.AUDIO_AAC, MimeTypes.AUDIO_MPEG_L2, MimeTypes.AUDIO_AC3, MimeTypes.AUDIO_E_AC3)) {
                    androidx.media3.exoplayer.mediacodec.MediaCodecUtil.warmDecoderInfoCache(type, false, false)
                }
                androidx.media3.decoder.ffmpeg.FfmpegLibrary.isAvailable()
                boxPicture.showsFourK
                offline()
                filmHttp()
            }
        }
        if (!stopped) player
    }

    private fun makePlayer(): ExoPlayer = ExoPlayer.Builder(context)
        .setRenderersFactory(DelayedAudioRenderersFactory(context, audioDelay).setEnableDecoderFallback(true))
        // Starts playing after a second of video (half a second for a film) rather than two and a half.
        .setLoadControl(loads)
        // Plays as a film/TV app: pauses for the voice assistant and other apps' sound, then carries on.
        .setAudioAttributes(
            androidx.media3.common.AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                .build(),
            true,
        )
        // Keeps Wi-Fi at full power while playing (some boxes save power on Wi-Fi, which drops streams).
        .setWakeMode(C.WAKE_MODE_NETWORK)
        .build()
        .also { exo ->
            scope.launch { settings.decodeSurround.collect { audioDelay.decodeSurround = it } }
            scope.launch { settings.backupPlayer.collect { backupAllowed = it } }
            scope.launch { settings.askStillWatching.collect { askStillWatching = it } }
            scope.launch { settings.liveIdleHours.collect { liveIdleHours = it } }
            // Follows the setting, whether it's changed here or in Settings › Player.
            scope.launch {
                settings.audioDelayMs.collect { saved ->
                    globalAudioDelay = saved
                    if (!soundIsOwn) {
                        audioDelayMs = saved
                        audioDelay.micros = saved * 1_000L
                    }
                }
            }
            exo.playWhenReady = true
            exo.addListener(Listener())
            // Notes whether the sound goes to the TV or soundbar undecoded (passthrough), for the info line.
            exo.addAnalyticsListener(object : androidx.media3.exoplayer.analytics.AnalyticsListener {
                override fun onAudioTrackInitialized(
                    eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                    audioTrackConfig: androidx.media3.exoplayer.audio.AudioSink.AudioTrackConfig,
                ) {
                    markStart("sound ready")
                    soundPassedThrough = audioTrackConfig.encoding != C.ENCODING_PCM_16BIT &&
                        audioTrackConfig.encoding != C.ENCODING_PCM_FLOAT &&
                        audioTrackConfig.encoding != C.ENCODING_PCM_24BIT &&
                        audioTrackConfig.encoding != C.ENCODING_PCM_32BIT &&
                        audioTrackConfig.encoding != C.ENCODING_PCM_8BIT
                    updateStreamInfo()
                }

                // Which decoder shows the picture, and frames it couldn't keep up with: for the info line.
                override fun onVideoDecoderInitialized(
                    eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                    decoderName: String,
                    initializedTimestampMs: Long,
                    initializationDurationMs: Long,
                ) {
                    videoDecoder = decoderName
                    markStart("picture decoder ready (took $initializationDurationMs ms)")
                    updateStreamInfo()
                }

                override fun onDroppedVideoFrames(
                    eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                    droppedFrames: Int,
                    elapsedMs: Long,
                ) {
                    framesDropped += droppedFrames
                    updateStreamInfo()
                }
            })
            exo.setVideoFrameMetadataListener(frameProbe)
        }

    init {
        scope.launch { channels.favouriteKeys.collect { favourites = it } }
        // (Not left until the player is made: the first thing played would start before they were known.)
        scope.launch {
            settings.soundLanguage.collect {
                // (Told again whenever any setting is saved: only a new choice matters.)
                if (it != soundLanguage) {
                    soundLanguage = it
                    languagesChanged()
                }
            }
        }
        scope.launch {
            settings.subtitlesShown.collect {
                // (Told again whenever any setting is saved: only a new choice matters.)
                if (it != subtitlesShown) {
                    subtitlesShown = it
                    languagesChanged()
                }
            }
        }
    }

    /** The languages chosen in Settings, for what's already playing too. (A track chosen by hand stays.) */
    private fun languagesChanged() {
        if (tracksFor == null || !made.isInitialized()) return
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setPreferredAudioLanguage(soundLanguage.ifEmpty { null })
            .setPreferredTextLanguage(subtitlesShown.ifEmpty { null })
            .build()
    }

    fun toggleFavourite(channel: LineupChannel) {
        scope.launch { channels.toggleFavourite(channel.key) }
    }

    /** Loads the channel list and plays [channelId], or else the last channel watched, or else the first. */
    /** [list] is the category it was chosen from (null for every channel): Up and Down stay in it. */
    fun open(channelId: Long?, key: String? = null, list: String? = null) {
        clearTrouble()
        giveUpRewind()
        leaveVod()
        loadJob?.cancel()
        cancelRecovery()
        status = PlaybackStatus.Loading
        // The channel list is nearly always known already: the channel is asked for the moment it's chosen,
        // rather than once the list has been checked and the screens have changed over (a quarter of a second
        // and more on a Chromecast). A list reloaded since is caught when the channel is looked up.
        val known = channels.knownLineup()?.takeIf { !it.isEmpty }
        val at = known?.let { all -> channelId?.let(all::findById) ?: key?.let(all::findByKey) }
        if (known != null && at != null) {
            lineup = known
            group = list
            if (list != null && visibleChannels.none { it.key == at.key }) group = null
            tune(at)
            return
        }
        loadJob = scope.launch {
            val built = channels.lineup()
            lineup = built
            if (built.isEmpty) {
                player.stop()
                current = null
                playingRow = null
                status = PlaybackStatus.NoChannels
                return@launch
            }
            val lastKey = if (channelId == null && key == null) settings.lastChannel.first() else null
            val start = channelId?.let { built.findById(it) }
                ?: key?.let { built.findByKey(it) }
                ?: lastKey?.let { built.findByKey(it) }
                ?: built.channels.first()
            // Kept only if the channel really is in it.
            group = list
            if (list != null && visibleChannels.none { it.key == start.key }) group = null
            tune(start)
        }
    }

    /** The channel watched before this one, for jumping straight back (Right twice, or the remote's Last key). */
    var previousChannel by mutableStateOf<LineupChannel?>(null)
        private set

    /** Back to the channel watched before this one (and this one becomes the one to come back to). */
    fun backToPrevious(): Boolean {
        val remembered = previousChannel ?: return false
        if (remembered.key == current?.key) return false
        // The playlist may have been reloaded since (new address) or the channel removed with its playlist.
        val before = lineup.channels.firstOrNull { it.key == remembered.key }
            ?: run { previousChannel = null; return false }
        tune(before)
        return true
    }

    fun tune(channel: LineupChannel) = tune(channel, after = 0L)

    /** [after]: how long to rest on it before asking the provider for it (channels being run through). */
    private fun tune(channel: LineupChannel, after: Long) {
        // (Not each one passed on the way: back goes to the one that was being watched.)
        if (after == 0L) current?.takeIf { it.key != channel.key }?.let { previousChannel = it }
        clearTrouble()
        giveUpRewind()
        leaveVod()
        backupEnded()
        cancelRecovery()
        // For Settings › Updates and diagnostics › Speed: from choosing a channel to its picture showing.
        tunedAt = android.os.SystemClock.uptimeMillis()
        startMarks.clear()
        current = channel
        variantIndex = 0
        offlineSince = 0L
        // A copy chosen to play first (in the controls' Stream list) goes to the front once its name is read.
        preferPending = true
        attempt = 0
        wantsPause = false
        startAfresh()
        streamInfo = null
        bannerToken++
        scope.launch {
            settings.setLastChannel(channel.key)
        }
        // Into Recent channels once it's been watched for a moment, not every channel passed on the way.
        recentJob?.cancel()
        recentJob = scope.launch {
            delay(RECENT_AFTER_MILLIS)
            if (current?.key == channel.key && vod == null) channels.recordWatched(channel)
        }
        followGuide(channel)
        playVariant(PlaybackStatus.Loading, after)
    }

    /** Forgets what was found out about the copies while trying them. */
    private fun startAfresh() {
        directNow = null
        directTrial = false
        wouldNotStart.clear()
    }

    /** Lets go of a channel that's being started. */
    private fun stopTuning() {
        tuneJob?.cancel()
        handingOver = false
    }

    /** Plays a film or episode, carrying on from where the viewer left it if they got part-way. */
    fun playVod(chosen: VodItem, episodes: List<VodItem> = listOf(chosen), startAt: Long? = null) {
        val item = copyThatWorked(chosen)
        clearTrouble()
        versionNotice = null
        backupWanted = 0
        // (A past programme's own job is what plays it, so only for anything else.)
        if (!item.catchup) giveUpRewind()
        leaveVod()
        backupEnded()
        // (Timed from the press, unless this one started by itself.)
        if (item.catchup) {
            val since = android.os.SystemClock.uptimeMillis() - catchupTimedFrom
            if (since > 20_000 || catchupTimedAs != CATCHUP_START) timeCatchup(CATCHUP_START)
        } else {
            catchupTimedFrom = 0L
        }
        catchupOffset = 0
        catchupExact = null
        stopTimeshift()
        addedSubtitles = subtitlesKept(item)
        justAdded = null
        queue = if (item === chosen) episodes else episodes.map { if (it.url == chosen.url) item else it }
        loadJob?.cancel()
        stopTuning()
        playingRecording = false
        wantsPause = false
        guideJob?.cancel()
        cancelRecovery()
        current = null
        playingRow = null
        nowNext = emptyList()
        streamInfo = null
        vod = item
        // (After leaving the last one, whose place was saved just then: this is the later of the two.)
        if (!item.catchup) onStarted?.invoke(item)
        attempt = 0
        frozenRounds = 0
        backupStartAt = null
        backupTriedFor = null
        savedPlace = null
        playedUrl = null
        offlineSince = 0L
        offlineTries = 0
        decoderFailedFor = null
        quietRetries = 0
        shortEnds = 0
        askedForRest = false
        backupAsked = false
        status = PlaybackStatus.Loading
        controlsToken++
        openAt = if (startAt != null) startAt.coerceAtLeast(0) else if (item.fromStart) 0L else null
        openVod(item)
    }

    /** The past programme just chosen can come from more than one copy of its channel. */
    private var severalCopies = false

    /**
     * A past programme, from the copy of its channel that last showed one first: not every copy a provider
     * lists has recordings, and one without used to be asked every time before the one that has.
     */
    private fun copyThatWorked(item: VodItem): VodItem {
        severalCopies = item.catchup && item.alternatives.isNotEmpty()
        if (!severalCopies) return item
        val worked = titlePrefs.getString(COPY + keyOf(item), null) ?: return item
        val all = listOf(item.copy(alternatives = emptyList())) + item.alternatives
        val at = all.indexOfFirst { copy -> copy.catchupPlan?.let { directKey(it.liveUrl) } == worked }
        return if (at <= 0) item else all[at].copy(alternatives = all.filterIndexed { i, _ -> i != at })
    }

    /** This copy has shown a past programme: kept (by a code, never the address) for next time. */
    private fun noteCopyWorks() {
        val item = vod?.takeIf { severalCopies } ?: return
        val code = item.catchupPlan?.let { directKey(it.liveUrl) } ?: return
        if (titlePrefs.getString(COPY + keyOf(item), null) != code) titlePrefs.edit().putString(COPY + keyOf(item), code).apply()
    }

    /** Opens [item] where it was chosen to start, or else where it was left. */
    private fun openVod(item: VodItem) {
        tuneJob?.cancel()
        tuneJob = scope.launch {
            val left = if (openAt != null) null else channels.progressFor(item.url)?.takeIf {
                !item.catchup && it.positionMs > MIN_RESUME_MILLIS && !app.tvplayer.core.player.Finished.isOver(it.positionMs, it.durationMs)
            }?.positionMs
            // (Looked at again: it can have been moved along while that was found out.)
            startVod(item, openAt ?: left ?: 0L)
        }
    }

    /**
     * The rest of the series, found after an episode started on its own (resumed from Continue
     * watching or Recents): Next episode and Up next then work as if it had been played from the
     * series page.
     */
    fun carryOnWith(episodes: List<VodItem>) {
        val playing = vod ?: return
        if (queue.size > 1 || episodes.none { it.url == playing.url }) return
        queue = episodes
    }

    /** Asks for the backup player to take over what's playing (a button in a film's controls). */
    var backupWanted by mutableStateOf(0)
        private set

    fun tryBackupPlayer() {
        backupAsked = true
        backupWanted++
    }

    /** The request was taken up (or what it was for has gone): the next film or channel uses the normal player. */
    fun backupTaken() {
        backupWanted = 0
    }

    /** Where the backup player should start, when it's used before the normal player has opened the film. */
    private var backupStartAt: Long? = null
    private var backupTriedFor: String? = null
    private var normalHadNoPicture = false

    /** The film being shown as ordinary HDR because its Dolby Vision (this kind) was black. */
    private var plainFor: Pair<String, Int>? = null

    /** The backup player will show this film's colours wrong: a last resort, not one to remember. */
    private var oddColours = false

    /** The viewer chose the backup player, rather than it stepping in. */
    private var backupAsked = false

    /** The backup player has a picture showing for what's playing: remembered, so it's used first next time. */
    fun backupShowsPicture(playedMillis: Long) {
        val item = vod ?: return
        if (item.catchup || oddColours || backupFirst.has(item.url)) return
        // (Stepping in because the connection was bad says nothing about the film.)
        if (!normalHadNoPicture && !(backupAsked && playedMillis >= BACKUP_CHOSEN_MILLIS)) return
        backupFirst.remember(item.url)
        app.tvplayer.ui.components.Timing.note("Film picture", "${item.title}: shown by the backup player, which will be used first next time")
    }

    /** The backup player couldn't show it either: on to another copy if there is one (true). */
    fun backupCouldNot(): Boolean {
        val item = vod ?: return false
        // (With no internet that says nothing about the film. It's opened again when the network's back.)
        if (unplugged()) return false
        backupFirst.forget(item.url)
        if (item.alternatives.isEmpty()) return false
        fail(app.tvplayer.core.player.Trouble.NO_PICTURE)
        return true
    }

    /** Back from the backup player to the normal one, at [atMs] into the film or episode. */
    fun returnFromBackup(atMs: Long) {
        val item = vod ?: return
        clearTrouble()
        status = PlaybackStatus.Loading
        backupEnded()
        // (The viewer's choice: this one isn't sent straight to the backup player again.)
        backupFirst.forget(item.url)
        normalHadNoPicture = false
        backupAsked = false
        cancelRecovery()
        startVod(item, atMs.coerceAtLeast(0))
    }

    /** Said in the film's banner when it moved on to another version because the first wouldn't play. */
    var versionNotice by mutableStateOf<String?>(null)
        private set

    /** The next episode is coming up: its server made ready. */
    fun readyNext() {
        val next = queue.getOrNull(queue.indexOfFirst { it.url == vod?.url } + 1) ?: return
        ConnectAhead.warm(next.url, http)
    }

    /** Whether there's another episode after this one. */
    val hasNextEpisode: Boolean
        get() = queue.indexOfFirst { it.url == vod?.url }.let { it >= 0 && it + 1 < queue.size }

    /** Moves to the next (+1) or previous (-1) episode, when playing from a series. */
    /** The next episode's title, when there is one after the one playing. */
    val nextEpisodeTitle: String?
        get() = queue.indexOfFirst { it.url == vod?.url }.takeIf { it >= 0 }?.let { queue.getOrNull(it + 1)?.title }

    /** Jumps to [millis] in the film or episode (used by Skip intro). */
    fun seekTo(millis: Long) {
        if (vod == null) return
        if (!opened) return openAtInstead(millis)
        val duration = player.duration
        forgetSkip()
        // (Exactly there: an intro's end is an exact place.)
        player.setSeekParameters(androidx.media3.exoplayer.SeekParameters.EXACT)
        player.seekTo(if (duration > 0) millis.coerceIn(0, duration - 1_000) else millis.coerceAtLeast(0))
    }

    /** Whether the player has the film or episode chosen, and not still the last thing. */
    private val opened: Boolean get() = loadedUrl == vod?.url

    /** Moved along before it has even opened: that's where it opens. */
    private fun openAtInstead(millis: Long) {
        openAt = millis.coerceAtLeast(0)
        controlsToken++
    }

    @Volatile private var askStillWatching = true

    /** When Skyfall last came on screen: opening it counts as someone being there, like a key press. */
    @Volatile private var awakeSince = android.os.SystemClock.uptimeMillis()

    /** How long since anyone pressed the remote in Skyfall (or opened it). */
    private fun idleMillis(): Long =
        android.os.SystemClock.uptimeMillis() - maxOf(app.tvplayer.ui.components.Quiet.lastKeyAt, awakeSince)

    /**
     * Plays the next episode on its own (after Up next's countdown), unless nobody has pressed the remote
     * for 90 minutes: then it stops and asks "Are you still watching?", so a series doesn't play on all
     * night to an empty room (or someone asleep), using up the connection.
     */
    fun autoNext() {
        val index = queue.indexOfFirst { it.url == vod?.url }
        val target = queue.getOrNull(index + 1) ?: return
        if (askStillWatching && idleMillis() > STILL_WATCHING_MS) {
            wantsPause = true
            player.pause()
            status = PlaybackStatus.StillWatching(target.title)
        } else {
            playVod(target, queue)
        }
    }

    /** The series' episodes in order (empty for a film), for the player's episode list. */
    val episodes: List<VodItem> get() = if (queue.size > 1) queue else emptyList()

    /** Plays [item], one of [episodes]. */
    fun playEpisode(item: VodItem) {
        if (queue.any { it.url == item.url }) playVod(item, queue)
    }

    fun skipEpisode(delta: Int) {
        if (delta > 0) vod?.let { item ->
            val duration = mediaDuration()
            if (duration > 0) onEarlyNext?.invoke(item, duration - mediaPosition(), duration)
        }
        val index = queue.indexOfFirst { it.url == vod?.url }
        val target = queue.getOrNull(index + delta) ?: return
        playVod(target, queue)
    }

    /** What was chosen hasn't reached the player yet, which still has the last thing. */
    private val coming: Boolean get() = handingOver || (vod != null && loadedUrl != vod?.url)

    /** Whether it's paused (what was just chosen, not the last thing still on the screen). */
    val paused: Boolean get() = if (coming) wantsPause else !player.playWhenReady

    fun togglePause() {
        // By what it's meant to be doing, not whether a picture is moving this instant, so a press
        // while it's loading still pauses.
        if (status is PlaybackStatus.LiveIdle) {
            retry()
            return
        }
        val pause = !paused
        wantsPause = pause
        if (pause) player.pause() else if (!coming) player.play()
        if (pause && vod != null) placeLeft()
        // Carrying on with this one after being asked whether anyone's still watching.
        if (status is PlaybackStatus.StillWatching) status = PlaybackStatus.Playing
        controlsToken++
    }

    /** The remote's Play key: only ever plays. */
    fun play() {
        if (paused || status is PlaybackStatus.LiveIdle) togglePause()
    }

    /** The remote's Pause key: only ever pauses. */
    fun pause() {
        if (!paused && status !is PlaybackStatus.LiveIdle) togglePause()
    }

    /** Whether live TV can be rewound and fast-forwarded right now. */
    val liveSeekable: Boolean
        get() = vod == null && (timeshiftActive || (player.isCurrentMediaItemSeekable && player.duration > 60_000))

    /** What the backup player should open for what's playing (or failed to play). */
    suspend fun backupStream(): BackupStream? {
        vod?.let { item ->
            val at = mediaPosition()
            // Catch-up is asked for from a whole minute, and the backup player counts from there.
            val base = at - at % MINUTE
            val past = item.catchupPlan?.let { plan -> runCatching { plan.urlFrom(base) }.getOrNull() }
            backupBase = if (past != null) base else 0L
            return withChoices(
                BackupStream(
                    past ?: item.url, item.title, item.userAgent, item.referrer, live = false, startMs = if (item.catchup) 0 else at,
                    audioDelayMs = audioDelayMs, subtitleDelayMs = subtitleDelayMs, catchup = item.catchup,
                ),
            )
        }
        val channel = current ?: return null
        // (The copy that was being tried: the first in the list may be one this box can't show.)
        val row = playingRow ?: channels.row(channel.variantIds.first()) ?: return null
        return withChoices(BackupStream(row.url, "${channel.number}  ${channel.name}", row.userAgent, row.referrer, live = true, audioDelayMs = audioDelayMs, subtitleDelayMs = subtitleDelayMs))
    }

    /** Where the stream last given out by [backupStream] starts, measured from a past programme's start (0 for anything else). */
    var backupBase = 0L
        private set

    /** The sound, subtitles and picture size chosen for what's playing, for the backup player to follow. */
    private fun withChoices(stream: BackupStream): BackupStream {
        val key = titleKey()
        val sound = key?.let { titlePrefs.getString(AUDIO + it, null) }?.takeIf { it != OFF }?.split(SEP)
        val words = key?.let { titlePrefs.getString(SUBS + it, null) }
        val chosen = words?.takeIf { it != OFF }?.split(SEP)
        val name = chosen?.getOrNull(1)?.ifEmpty { null }
        val language = chosen?.first()?.ifEmpty { null }
        val file = if (chosen == null || stream.live) null else addedSubtitles.firstOrNull { it.name == name } ?: addedSubtitles.firstOrNull { it.language == language }
        return stream.copy(
            subtitles = listOfNotNull(file?.file),
            audioLanguage = sound?.first()?.ifEmpty { null } ?: soundLanguage.ifEmpty { null },
            audioName = sound?.getOrNull(1)?.ifEmpty { null },
            subtitleLanguage = language ?: subtitlesShown.ifEmpty { null },
            subtitleName = name,
            subtitlesOff = words == OFF,
            fit = pictureFit,
        )
    }

    /** The backup player has what's playing: this one keeps out of its way (coming back to Skyfall used to start both). */
    private var backupActive = false
    private var backupPosition = -1L
    private var backupLength = 0L

    /** Where the backup player has got to in the film, episode or past programme, so its place is kept like any other. */
    fun backupAt(positionMs: Long, lengthMs: Long) {
        if (!backupActive) return
        if (positionMs > 0) backupPosition = positionMs
        if (lengthMs > 0) backupLength = lengthMs
    }

    private fun backupEnded() {
        backupActive = false
        backupPosition = -1L
        backupLength = 0L
        backupStartAt = null
    }

    /** The film's frame rate, from the backup player when it has the picture, so the TV can match it. */
    fun backupFrameRate(fps: Float) {
        if (backupActive) frameRate = fps
    }

    /** Changes when the network has come back, so the backup player reopens its stream. */
    var networkToken by mutableIntStateOf(0)
        private set

    /** The network has come back after dropping: anything that stopped because of it starts again by itself. */
    fun networkBack() {
        if (stopped) return
        scope.launch {
            ConnectAhead.networkChanged(http)
            if (stopped) return@launch
            if (backupActive) {
                networkToken++
                return@launch
            }
            // A channel being recorded picks up where it left off: nothing kept so far is lost.
            if (timeshiftActive && timeshift?.hurry() == true) return@launch
            when (status) {
                PlaybackStatus.Failed, PlaybackStatus.Loading, PlaybackStatus.TryingBackup, is PlaybackStatus.Reconnecting -> {
                    app.tvplayer.ui.components.Timing.note("Network", "came back; started again")
                    startOver()
                }
                else -> Unit
            }
        }
    }

    /** When this film's or episode's credits start, if it's known (set by the player's screen). */
    var creditsAt: Long? = null

    /** Lets go of the stream (most providers allow one connection) while the backup player has it. */
    fun releaseForBackup() {
        // (Its place until the backup player says where it's got to: that's kept, if it was already going.)
        if (vod != null) backupStartAt = mediaPosition()
        backupActive = true
        backupPosition = -1L
        backupTriedFor = vod?.url
        loadedUrl = vod?.url
        // (It plays from the start, whatever this one was doing.)
        wantsPause = false
        stopTuning()
        // Nothing here starts up again behind it: a stall being waited out, a try to come, a skip.
        cancelRecovery()
        pictureJob?.cancel()
        catchupJob?.cancel()
        pendingCatchup = null
        forgetSkip()
        stopTimeshift()
        decodersAsUsual()
        player.stop()
    }

    /** Called when a film or episode has been watched to the end. */
    var onFinished: ((VodItem) -> Unit)? = null

    /** A film or episode has started, however it was chosen (Up next and Next episode too). */
    var onStarted: ((VodItem) -> Unit)? = null

    /** For catch-up: where the stream being played starts, measured from the programme's start. */
    private var catchupOffset = 0L
    /** For catch-up: the exact point to move to once a fresh request has loaded, if the stream allows. */
    private var catchupExact: Long? = null

    /** How far into the film, episode or past programme playback is. */
    fun mediaPosition(): Long = when {
        // (The player still has the last thing, whose place it isn't.)
        vod != null && loadedUrl != vod?.url -> openAt ?: 0L
        vod != null && backupActive -> backupPosition.takeIf { it > 0 } ?: backupStartAt ?: 0L
        else -> pendingCatchup ?: pendingSkip ?: ((if (vod?.catchupPlan != null) catchupOffset else 0L) + player.currentPosition.coerceAtLeast(0))
    }

    /** The film's, episode's or past programme's length (0 while unknown). */
    fun mediaDuration(): Long = vod?.catchupPlan?.lengthMs ?: player.duration.coerceAtLeast(0)

    /** Whether the timeline can be moved along. */
    val mediaSeekable: Boolean
        get() = when {
            vod?.catchupPlan != null -> true
            vod != null -> player.isCurrentMediaItemSeekable
            else -> liveSeekable
        }

    /** Where a run of skips along a film or past programme has got to, before it's been moved there. */
    private var pendingSkip: Long? = null
    private var skipRunJob: Job? = null
    private var lastSkipAt = 0L

    private fun forgetSkip() {
        skipRunJob?.cancel()
        pendingSkip = null
    }

    /**
     * Moves the player to [t]. One press goes at once. Presses close behind each other, or a held button (20
     * a second), count up straight away on the screen and the film is moved once, when they stop: each one
     * used to make the player drop everything and ask the provider afresh, only for the next to do it again.
     */
    private fun moveTo(t: Long) {
        val now = android.os.SystemClock.uptimeMillis()
        val running = now - lastSkipAt < SKIP_RUN_MILLIS
        lastSkipAt = now
        skipRunJob?.cancel()
        // (A past programme's stream starts part-way into it.)
        fun jump() {
            pendingSkip = null
            val to = if (vod?.catchup == true) (t - catchupOffset).coerceAtLeast(0) else t
            jumpTo(to, to - player.currentPosition)
        }
        if (!running) return jump()
        pendingSkip = t
        skipRunJob = scope.launch {
            delay(SKIP_REST_MILLIS)
            jump()
            // (The run may have gone past what's loaded: the film's server is made ready for the next.)
            vod?.let { ConnectAhead.warm(it.url, http) }
        }
    }

    private fun jumpTo(t: Long, distance: Long) {
        player.setSeekParameters(Landing.of(distance))
        player.seekTo(t)
    }

    /** Moves to [target] milliseconds into what's playing (live TV: into the recorded part). [settled]: chosen, with no more presses to come. */
    fun seekToMedia(target: Long, settled: Boolean = false) {
        controlsToken++
        val plan = vod?.catchupPlan
        if (plan == null) {
            if (vod != null && !opened) return openAtInstead(target)
            val duration = player.duration
            var t = target.coerceAtLeast(0)
            if (duration > 0) t = t.coerceAtMost(if (vod == null) duration else duration - 1_000)
            if (settled) {
                forgetSkip()
                jumpTo(t, t - player.currentPosition)
            } else {
                moveTo(t)
            }
            return
        }
        val here = mediaPosition()
        val forward = target > here
        // As far as now in something that's still on: the channel itself. (What hasn't been shown yet can't be asked for.)
        if (forward && plan.endMs > System.currentTimeMillis() && target >= shownSoFar(plan) - MINUTE) return skipPastEnd(shownSoFar(plan))
        val t = target.coerceIn(0, (plan.lengthMs - 5_000).coerceAtLeast(0))
        timeCatchup(CATCHUP_SKIP)
        val loaded = player.duration
        // Within the part already being streamed, and the stream allows it: a normal seek.
        // (A run of presses is one move, as in a film. A stopped player has nothing to move along in.)
        if (pendingCatchup == null && player.playbackState != Player.STATE_IDLE && player.isCurrentMediaItemSeekable && loaded > 0 &&
            t >= catchupOffset && t < catchupOffset + loaded
        ) {
            if (settled) {
                forgetSkip()
                jumpTo(t - catchupOffset, t - catchupOffset - player.currentPosition)
            } else {
                moveTo(t)
            }
            return
        }
        // Otherwise ask the server again from the new time. It works in whole minutes, so moving
        // forward rounds up and moving back rounds down: a skip never goes the wrong way.
        // Several presses in a row (5 min, 5 min, 5 min) make one request, once they stop.
        val from = (if (forward) ceilMinute(t) else t - t % MINUTE).coerceIn(0, (plan.lengthMs - MINUTE).coerceAtLeast(0))
        // In its last minute there's no later one to ask for: that's the end of it.
        if (forward && from <= here) return skipPastEnd(plan.lengthMs)
        forgetSkip()
        pendingCatchup = from
        catchupJob?.cancel()
        // Let go of the old stream first: most providers allow one connection at a time, and a second one
        // opened before the first has closed is refused (which showed as Reconnecting). It's let go of on the
        // first press, so the time it takes to close is the same time as waiting for any more presses.
        cancelRecovery()
        if (player.playbackState != Player.STATE_IDLE) {
            // (The decoders are kept for the new request: the same picture and sound, a few minutes on.)
            player.setForegroundMode(true)
            decodersKept = true
            player.stop()
        }
        status = PlaybackStatus.Loading
        catchupJob = scope.launch {
            delay(if (settled) CATCHUP_GAP_MILLIS else CATCHUP_SETTLE_MILLIS)
            // (Skipped straight after the backup player: its connection may still be closing.)
            BackupHold.awaitFree()
            pendingCatchup = null
            quietRetries = 0
            askedForRest = false
            restartCatchup(from, exact = null)
        }
    }

    /**
     * Skipped forward to the end of a past programme, or to now in one that's still on: on to what follows, as
     * at its end. Only once the presses stop: a held button would carry on into whatever that is.
     */
    private fun skipPastEnd(end: Long) {
        catchupJob?.cancel()
        pendingCatchup = null
        forgetSkip()
        pendingSkip = end
        lastSkipAt = android.os.SystemClock.uptimeMillis()
        skipRunJob = scope.launch {
            delay(CATCHUP_SETTLE_MILLIS)
            pendingSkip = null
            val item = vod ?: return@launch
            cancelRecovery()
            finished(item)
        }
    }

    /** The rest of a past programme has been asked for, after what the provider sent first ran out. */
    private var askedForRest = false

    /** The decoders were kept through a catch-up skip; from when it's playing again they're let go of as usual. */
    private var decodersKept = false

    private fun decodersAsUsual() {
        if (!decodersKept) return
        decodersKept = false
        player.setForegroundMode(false)
    }

    /** For catch-up: where a skip is going while its request is being made. */
    private var pendingCatchup: Long? = null
    private var catchupJob: Job? = null
    /** When the last catch-up request was made, and how many quiet retries it's had. */
    private var catchupAskedAt = 0L
    private var quietRetries = 0

    /** For the speed test and Speed report: when catch-up was asked for (or a skip in it), and what it took. */
    private var catchupTimedFrom = 0L
    private var catchupTimedAs = CATCHUP_START
    private val catchupCalls = java.util.concurrent.CopyOnWriteArrayList<okhttp3.Call>()
    @Volatile private var catchupSized: Boolean? = null

    /** What the latest catch-up start or skip took: "1 request to the provider; first answer: …". */
    var catchupSteps: String? = null
        private set

    /** The viewer has asked for a past programme: timed from now until its picture shows. */
    fun catchupAsked() {
        // (A rewind still being got ready would open over it.)
        giveUpRewind()
        timeCatchup(CATCHUP_START)
    }

    private fun timeCatchup(name: String) {
        catchupTimedFrom = android.os.SystemClock.uptimeMillis()
        catchupTimedAs = name
        catchupCalls.clear()
    }

    private fun noteCatchupPicture() {
        if (catchupTimedFrom == 0L) return
        val took = android.os.SystemClock.uptimeMillis() - catchupTimedFrom
        catchupTimedFrom = 0L
        val calls = catchupCalls.toList()
        catchupSteps = listOfNotNull(
            "${calls.size} ${if (calls.size == 1) "request" else "requests"} to the provider",
            catchupSized?.let { if (it) "recording's size given" else "recording's size not given" },
            calls.firstOrNull()?.let(CallSteps::of)?.let { "first answer: ${it.describe()}" },
        ).joinToString("; ")
        app.tvplayer.ui.components.Timing.record(catchupTimedAs, took)
    }

    /** A catch-up stream that starts on its first request ([QuickCatchup]). */
    private fun catchupSource(url: String, item: VodItem, plan: CatchupPlan, from: Long): MediaSource {
        // (Not known yet for this one, whatever the last one's answer was.)
        catchupSized = null
        // What there is of it so far, if it's still on.
        val length = minOf(plan.endMs, System.currentTimeMillis()) - plan.startMs - from
        return sourceFor(url, item.userAgent, item.referrer, subtitleSources(), catchupLength = length)
    }

    private fun ceilMinute(t: Long) = ((t + MINUTE - 1) / MINUTE) * MINUTE

    private fun restartCatchup(from: Long, exact: Long?) {
        val item = vod ?: return
        val plan = item.catchupPlan ?: return
        val url = try {
            plan.urlFrom(from)
        } catch (e: Exception) {
            fail(app.tvplayer.core.player.Trouble.NO_CATCHUP)
            return
        }
        catchupOffset = from
        loadedUrl = item.url
        // Catch-up plays from the whole minute: moving on to the exact second means a second
        // connection, which many providers refuse.
        catchupExact = null
        catchupAskedAt = System.currentTimeMillis()
        begun = false
        status = PlaybackStatus.Loading
        player.setMediaSource(catchupSource(url, item, plan, from))
        player.prepare()
        player.playWhenReady = !wantsPause
        watchForStall()
    }

    /**
     * Set by the app: plays [LineupChannel]'s catch-up from a moment (wall-clock milliseconds), so
     * rewinding live TV carries on back into the provider's catch-up. False when there's none for then.
     */
    var rewindIntoCatchup: (suspend (LineupChannel, Long) -> Boolean)? = null
    private var rewindJob: Job? = null

    /** A past programme being got ready is given up on: something else was chosen, or he's left. */
    private fun giveUpRewind() {
        rewindJob?.cancel()
        carryOnJob?.cancel()
    }

    /** What follows a finished past programme, being got ready. */
    private var carryOnJob: Job? = null

    /** When what's on this channel started, if it can be watched from there (from this box's recording, or catch-up). */
    val restartFrom: Long?
        get() {
            if (vod != null) return null
            val now = System.currentTimeMillis()
            val on = nowNext.firstOrNull { it.start <= now && it.stop > now } ?: return null
            return on.start.takeIf { canRewindIntoCatchup || recordedSince(it, now) }
        }

    private fun recordedSince(start: Long, now: Long): Boolean =
        liveSeekable && player.duration - LIVE_OFFSET_MILLIS >= now - start

    /** Why what's on can't be watched from its beginning, for saying so (null when it can). */
    val whyNotFromStart: String?
        get() {
            if (vod != null || current == null || restartFrom != null) return null
            val now = System.currentTimeMillis()
            return if (nowNext.none { it.start <= now && it.stop > now }) {
                "The TV guide doesn't say what's on this channel, so it can't be played from the start."
            } else {
                "Your provider doesn't keep recordings of this channel, so it can't be played from the start."
            }
        }

    /** A film, episode or past programme from its beginning again. */
    fun startAgain() {
        if (vod == null) return restartProgramme()
        wantsPause = false
        seekToMedia(0, settled = true)
        player.play()
    }

    /** The programme on now, from its beginning. */
    fun restartProgramme() {
        val start = restartFrom ?: return
        val now = System.currentTimeMillis()
        controlsToken++
        wantsPause = false
        if (recordedSince(start, now)) {
            player.seekTo((player.duration - LIVE_OFFSET_MILLIS - (now - start)).coerceAtLeast(0))
            player.play()
            return
        }
        val channel = current ?: return
        val into = rewindIntoCatchup ?: return
        if (rewindJob?.isActive == true) return
        catchupAsked()
        // (A moment in, so it's this programme and not the end of the last.)
        rewindJob = scope.launch { app.tvplayer.ui.components.attempt { into(channel, start + 1_000) } }
    }

    /** Whether rewinding the live channel can carry on back into its catch-up. */
    val canRewindIntoCatchup: Boolean
        get() = vod == null && (current?.catchupDays ?: 0) > 0 && rewindIntoCatchup != null

    /** Set by the app: the viewer skipped forward by hand (from, to) in this film or episode, to learn the intro from. */
    var onManualSkip: ((VodItem, Long, Long) -> Unit)? = null
    /** Set by the app: the viewer chose the next episode with this much left (and the episode's length), to learn the credits from. */
    var onEarlyNext: ((VodItem, Long, Long) -> Unit)? = null
    private var skipFrom = -1L
    private var skipTo = -1L
    private var skipJob: Job? = null

    /** A run of presses forward (with any back to correct an overshoot), counted as one skip once they stop. */
    private fun noteManualSkip(from: Long, millis: Long) {
        val item = vod ?: return
        if (skipFrom < 0) {
            if (millis <= 0) return
            skipFrom = from
        }
        skipTo = from + millis
        skipJob?.cancel()
        skipJob = scope.launch {
            delay(SKIP_SETTLE_MILLIS)
            if (skipTo > skipFrom && vod?.url == item.url) onManualSkip?.invoke(item, skipFrom, skipTo)
            skipFrom = -1L
        }
    }

    fun seekBy(millis: Long) {
        if (vod != null) {
            val from = mediaPosition()
            noteManualSkip(from, millis)
            seekToMedia(from + millis)
            return
        }
        val channel = current
        val into = rewindIntoCatchup
        // Rewinding further back than this box has kept (or on a channel it isn't keeping): into catch-up.
        if (millis < 0 && channel != null && into != null && (channel.catchupDays ?: 0) > 0 &&
            (!liveSeekable || (pendingSkip ?: player.currentPosition) + millis < 0)
        ) {
            // (Worked out before the run of presses is forgotten: it's further back than the player has been moved yet.)
            val at = System.currentTimeMillis() - LIVE_OFFSET_MILLIS - behindLiveMillis() + millis
            forgetSkip()
            if (rewindJob?.isActive == true) return
            controlsToken++
            catchupAsked()
            rewindJob = scope.launch {
                val worked = app.tvplayer.ui.components.attempt { into(channel, at) }.getOrDefault(false)
                if (!worked && liveSeekable && current?.key == channel.key) player.seekTo(0)
            }
            return
        }
        val duration = player.duration
        var target = ((pendingSkip ?: player.currentPosition) + millis).coerceAtLeast(0)
        // Live TV can't go past the live point.
        if (duration > 0) target = target.coerceAtMost(duration)
        moveTo(target)
        controlsToken++
    }

    /** How far behind live the picture is, in milliseconds (0 when watching live). */
    fun behindLiveMillis(): Long {
        if (vod != null || !liveSeekable) return 0
        val duration = player.duration
        if (duration <= 0) return 0
        return (duration - (pendingSkip ?: player.currentPosition) - LIVE_OFFSET_MILLIS).coerceAtLeast(0)
    }

    /** Jumps back to live after pausing or rewinding. */
    fun goLive() {
        forgetSkip()
        wantsPause = false
        player.seekToDefaultPosition()
        player.play()
        controlsToken++
    }

    /** A choice in the subtitle or audio menu. */
    data class TrackOption(
        val label: String,
        val selected: Boolean,
        internal val group: Tracks.Group?,
        internal val index: Int,
        /** Downloaded from OpenSubtitles (what language, say), rather than part of the film. */
        val downloaded: String? = null,
    )

    fun trackOptions(type: Int): List<TrackOption> {
        val options = ArrayList<TrackOption>()
        player.currentTracks.groups.filter { it.type == type }.forEach { group ->
            for (i in 0 until group.length) {
                if (!group.isTrackSupported(i)) continue
                val format = group.getTrackFormat(i)
                val added = if (type == C.TRACK_TYPE_TEXT) addedSubtitles.firstOrNull { format.isAdded(it.id) } else null
                options += if (added != null) {
                    TrackOption(added.name, group.isTrackSelected(i), group, i, downloaded = Locale.forLanguageTag(added.language).getDisplayLanguage(Locale.UK).ifBlank { added.language })
                } else {
                    TrackOption(trackLabel(format, type, options.size + 1), group.isTrackSelected(i), group, i)
                }
            }
        }
        // Downloaded ones first, the latest at the top.
        return options.sortedBy { option ->
            option.group?.getTrackFormat(option.index)?.let { format -> addedSubtitles.indexOfFirst { format.isAdded(it.id) } }?.takeIf { it >= 0 } ?: Int.MAX_VALUE
        }
    }

    /** Shows the chosen subtitle or audio track; for subtitles, null turns them off. */
    fun selectTrack(type: Int, option: TrackOption?) {
        if (type == C.TRACK_TYPE_TEXT) justAdded = null
        val params = player.trackSelectionParameters.buildUpon()
        val group = option?.group
        if (group == null) {
            params.setTrackTypeDisabled(type, true)
        } else {
            params.setTrackTypeDisabled(type, false)
                .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, option.index))
        }
        player.trackSelectionParameters = params.build()
        rememberTrack(type, option)
        controlsToken++
    }

    /**
     * Adds a downloaded subtitle file to the film playing and shows it, whatever was showing before (or turned
     * off). [name] is the file's, as it was in the list it was chosen from. Kept with the film from now on.
     */
    fun addSubtitles(file: File, language: String, name: String) {
        val item = vod ?: return
        val added = AddedSubtitle(file, language, name.replace(SEP, " ").replace('\n', ' ').trim().ifEmpty { "Downloaded subtitles" })
        addedSubtitles = (listOf(added) + addedSubtitles.filter { it.id != added.id }).take(MAX_ADDED)
        justAdded = added.id
        titleKey()?.let { key ->
            titlePrefs.edit()
                .putString(ADDED + item.url, addedSubtitles.joinToString("\n") { listOf(it.file.path, it.language, it.name).joinToString(SEP) })
                .putString(SUBS + key, added.language + SEP + added.name)
                // Moved to suit the ones before; a new file starts as it comes.
                .remove(SUBS_DELAY + key)
                .apply()
        }
        val position = mediaPosition()
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .setPreferredTextLanguage(language)
            .build()
        startVod(item, position)
        controlsToken++
    }

    private fun trackLabel(format: Format, type: Int, number: Int): String {
        val language = format.language?.takeIf { it.isNotBlank() && it != C.LANGUAGE_UNDETERMINED }
            ?.let { Locale.forLanguageTag(it).getDisplayLanguage(Locale.UK).ifBlank { it } }
        val name = format.label?.takeIf { it.isNotBlank() }
        val kind = when {
            type == C.TRACK_TYPE_TEXT && format.sampleMimeType == MimeTypes.APPLICATION_CEA608 -> "Closed captions"
            type == C.TRACK_TYPE_TEXT && format.sampleMimeType == MimeTypes.APPLICATION_DVBSUBS -> "Subtitles (picture)"
            // Pictures of text from the disc or broadcast: the subtitle style setting can't restyle these.
            type == C.TRACK_TYPE_TEXT && format.sampleMimeType in PICTURE_SUBTITLES -> "Picture (original style)"
            type == C.TRACK_TYPE_AUDIO && format.channelCount >= 6 -> "Surround"
            else -> null
        }
        return listOfNotNull(name ?: language, kind).distinct().joinToString(" · ").ifEmpty {
            if (type == C.TRACK_TYPE_AUDIO) "Audio $number" else "Subtitles $number"
        }
    }


    fun showControls() {
        // About to rewind, or go back to the start: the provider's catch-up server made ready. For a film, its
        // own server, so a skip past what's loaded doesn't wait for a connection.
        if (canRewindIntoCatchup) ConnectAhead.soon(http)
        vod?.let { ConnectAhead.warm(it.url, http) }
        controlsToken++
    }

    private fun startVod(item: VodItem, from: Long) {
        openAt = from
        boxPicture.film = item.url
        oddColours = false
        newStream()
        pictureJob?.cancel()
        firstFrameSeen = false
        catchupJob?.cancel()
        pendingCatchup = null
        forgetSkip()
        if (stopped) return
        if (BackupHold.busy) {
            // The backup player is still letting go of the account's one connection: a moment, at most.
            loadedUrl = null
            backupWait?.cancel()
            backupWait = scope.launch {
                BackupHold.awaitFree()
                if (vod?.url == item.url && !stopped && !backupActive) load(item, from)
            }
            return
        }
        load(item, from)
    }

    private var backupWait: Job? = null

    /** Hands [item] to the player. */
    private fun load(item: VodItem, from: Long) {
        begun = false
        normalHadNoPicture = false
        if (item.catchupPlan == null && backupAllowed && backupTriedFor != item.url && backupFirst.has(item.url)) {
            // The normal player couldn't show this one last time.
            normalHadNoPicture = true
            backupStartAt = from
            player.stop()
            // (From here on the place kept is the backup player's, not this one's nought.)
            backupActive = true
            backupPosition = -1L
            loadedUrl = item.url
            keepPlace()
            backupWanted++
            return
        }
        loads.film = item.catchupPlan == null
        if (item.catchupPlan != null) {
            // Catch-up restarts are requests from a new time, not seeks.
            if (from > 0) restartCatchup(from - from % MINUTE, exact = from) else {
                catchupOffset = 0
                catchupExact = null
                loadedUrl = item.url
                catchupAskedAt = System.currentTimeMillis()
                player.setMediaSource(catchupSource(item.url, item, item.catchupPlan, 0))
                player.prepare()
                player.playWhenReady = !wantsPause
                watchForStall()
            }
            return
        }
        loadedUrl = item.url
        // Straight to where it was left, starting on the whole picture just before it (see [KeepsRecent]).
        player.setMediaSource(sourceFor(item.url, item.userAgent, item.referrer, subtitleSources()), from.coerceAtLeast(0))
        player.prepare()
        player.playWhenReady = !wantsPause
        watchForStall()
        keepPlace()
    }

    /** Saves the place in a film or episode every so often while it plays. */
    private fun keepPlace() {
        progressJob?.cancel()
        progressJob = scope.launch {
            while (true) {
                delay(PROGRESS_SAVE_MILLIS)
                saveVodProgress()
            }
        }
    }

    /**
     * A finished episode leaves the next one in Continue watching, ready to start from the beginning (as
     * the streaming apps do), so the series doesn't drop off the list between episodes.
     */
    private suspend fun leaveNextEpisode(item: VodItem) {
        val next = queue.getOrNull(queue.indexOfFirst { it.url == item.url } + 1) ?: return
        if (next.catchup || channels.progressFor(next.url) != null) return
        channels.saveProgress(
            ProgressEntity(
                url = next.url,
                title = next.title,
                poster = next.poster ?: item.poster,
                userAgent = next.userAgent,
                referrer = next.referrer,
                positionMs = 0,
                durationMs = 0,
                updatedAt = System.currentTimeMillis(),
            ),
        )
    }

    /** Called with time actually watched of a film or episode (for suggestions). */
    var onWatchTime: ((VodItem, Long) -> Unit)? = null

    /** A film or episode was paused or stopped, and where. */
    var onPlaceLeft: ((VodItem, Long) -> Unit)? = null

    /** The place last saved, so a paused film doesn't keep claiming to be the newest one watched. */
    private var savedPlace: Pair<String, Long>? = null
    private var timedUrl: String? = null
    private var timedAt = -1L

    private fun saveVodProgress() {
        val item = vod ?: return
        if (item.catchup) return
        if (loadedUrl != item.url) {
            // Not opened yet, so the player still has the last thing's place. If it was moved along
            // meanwhile (the intro skipped, say), where to is kept all the same.
            openAt?.takeIf { it >= MIN_RESUME_MILLIS }?.let { at ->
                scope.launch {
                    val was = channels.knownPlace(item.url)
                    if (was?.positionMs == at) return@launch
                    channels.saveProgress(
                        ProgressEntity(
                            url = item.url,
                            title = item.title,
                            poster = item.poster,
                            userAgent = item.userAgent,
                            referrer = item.referrer,
                            positionMs = at,
                            durationMs = was?.durationMs ?: 0L,
                            updatedAt = System.currentTimeMillis(),
                        ),
                    )
                }
            }
            return
        }
        // (From the backup player, while it's the one playing.)
        if (backupActive && backupPosition < 0) return
        val position = if (backupActive) backupPosition else player.currentPosition
        val known = if (backupActive) backupLength else player.duration.coerceAtLeast(0)
        val credits = creditsAt
        // Time watched since the last save: forward play only (not a jump ahead or back).
        if (timedUrl == item.url && timedAt >= 0) {
            val watched = position - timedAt
            if (watched in 1..WATCH_STEP_MAX_MILLIS) onWatchTime?.invoke(item, watched)
        }
        timedUrl = item.url
        timedAt = position
        if (position < MIN_RESUME_MILLIS) return
        if (savedPlace == item.url to position) return
        savedPlace = item.url to position
        scope.launch {
            // Left before it had loaded: its length stays what it was before ([ChannelsRepository.saveProgress]).
            // (Nothing's waited for first: the page being gone back to asks for the place straight away.)
            val duration = if (known > 0) known else channels.knownPlace(item.url)?.durationMs ?: 0L
            if (app.tvplayer.core.player.Finished.isOver(position, duration, credits)) {
                channels.clearProgress(item.url)
                leaveNextEpisode(item)
                onFinished?.invoke(item)
            } else {
                channels.saveProgress(
                    ProgressEntity(
                        url = item.url,
                        title = item.title,
                        poster = item.poster,
                        userAgent = item.userAgent,
                        referrer = item.referrer,
                        positionMs = position,
                        durationMs = duration,
                        updatedAt = System.currentTimeMillis(),
                    ),
                )
            }
        }
    }

    /** Saves the place as a film or episode is paused or stopped, and says so. */
    private fun placeLeft() {
        val item = vod ?: return
        saveVodProgress()
        if (item.catchup || loadedUrl != item.url) return
        val position = if (backupActive) backupPosition else player.currentPosition
        if (position >= MIN_RESUME_MILLIS) onPlaceLeft?.invoke(item, position)
    }

    /** Saves where a film got to before something else plays. */
    private fun leaveVod() {
        upNextJob?.cancel()
        catchupJob?.cancel()
        pendingCatchup = null
        forgetSkip()
        if (vod == null) return
        placeLeft()
        progressJob?.cancel()
        creditsAt = null
        vod = null
        loadedUrl = null
    }

    /** [dead]: it isn't there, or isn't something that can be played. */
    private fun recoverVod(dead: Boolean) {
        val item = vod ?: return
        // (The rest was there and has been playing: a drop now is an ordinary one.)
        if (begun && mediaPosition() - catchupOffset >= MINUTE) askedForRest = false
        val offline = waitForInternet()
        // A catch-up request that fails straight away is usually the provider not having let go of the
        // last connection yet: try again quietly ("Tuning", not "Reconnecting").
        val plan = item.catchupPlan
        if (plan != null && !dead && !offline && System.currentTimeMillis() - catchupAskedAt < QUIET_RETRY_WINDOW_MILLIS && quietRetries < 2) {
            quietRetries++
            val from = catchupOffset
            status = PlaybackStatus.Loading
            retryJob = scope.launch {
                player.stop()
                delay(1_200L * quietRetries)
                restartCatchup(from, exact = null)
            }
            return
        }
        // With no answer from anywhere, there's nothing wrong with this copy: it's kept, not swapped for another.
        val unreachable = lastTrouble == app.tvplayer.core.player.Trouble.NETWORK && lastHttp == null
        when (val step = FilmRetry.next(if (offline) offlineTries else attempt, dead, offline, unreachable, played = playedUrl == item.url)) {
            is NextStep.AskAgain -> {
                if (offline) offlineTries++ else {
                    offlineTries = 0
                    attempt++
                }
                status = PlaybackStatus.Reconnecting((if (offline) offlineTries else attempt).coerceAtMost(Reconnect.MAX_ATTEMPTS))
                val position = mediaPosition()
                retryJob = scope.launch {
                    delay(step.afterMillis)
                    player.stop()
                    startVod(item, position)
                }
            }
            NextStep.MoveOn -> {
                player.stop()
                // The rest of a past programme couldn't be had: what he's seen is all there is.
                if (askedForRest && !begun && item.alternatives.isEmpty()) finished(item) else fail()
            }
        }
    }

    /** The film, episode or past programme that has got as far as playing. */
    private var playedUrl: String? = null

    /** Whether Android has found this box's internet to work (some home networks stop it finding out: its word isn't taken then). */
    @Volatile private var saysOnline = false

    private var offlineSince = 0L

    /** Tries made with no internet: they aren't held against the copy once it's back. */
    private var offlineTries = 0

    /** Not connected to any network at all. (When it is again, Android says so.) */
    private fun unplugged(): Boolean = runCatching {
        (context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager)?.let { it.activeNetwork == null } == true
    }.getOrDefault(false)

    /**
     * [offline], unless the provider has just answered, which proves otherwise, or it's gone on so long that
     * Android may simply be wrong (a router or VPN that blocks its test): then things take their usual course.
     */
    fun waitForInternet(): Boolean {
        if (lastHttp != null || lastTrouble == app.tvplayer.core.player.Trouble.FORMAT || !offline()) {
            offlineSince = 0L
            return false
        }
        val now = android.os.SystemClock.uptimeMillis()
        if (offlineSince == 0L) offlineSince = now
        return now - offlineSince < if (unplugged()) UNPLUGGED_WAIT_MILLIS else NO_INTERNET_WAIT_MILLIS
    }

    /** Whether the box has no internet just now, as opposed to a provider that isn't answering. */
    private fun offline(): Boolean {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        return runCatching {
            val network = manager.activeNetwork ?: return true
            val working = manager.getNetworkCapabilities(network)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
            if (working) saysOnline = true
            saysOnline && !working
        }.getOrDefault(false)
    }

    /** How much of a past programme there is by now: all of it, unless it's still on. */
    private fun shownSoFar(plan: CatchupPlan): Long = minOf(plan.lengthMs, System.currentTimeMillis() - plan.startMs)

    /** How far along what's playing can be moved to. */
    fun mediaEnd(): Long = vod?.catchupPlan?.let(::shownSoFar) ?: mediaDuration()

    /** How many times running a past programme has ended within a minute of being asked for. */
    private var shortEnds = 0

    /**
     * A past programme that has run out well before its end. Of one that's still on, a provider may send only
     * what there was when it was asked: there's more by now. Or it closed the stream early. True when it's
     * been seen to, false when that really is all there is.
     */
    private fun cutShort(item: VodItem): Boolean {
        val plan = item.catchupPlan ?: return false
        val at = mediaPosition()
        if (shownSoFar(plan) - at <= REST_WORTH_MILLIS) return false
        // (Always at least a minute further on than the last time, so this comes to an end.)
        if (at - catchupOffset >= MINUTE) {
            shortEnds = 0
            quietRetries = 0
            askedForRest = true
            restartCatchup(at - at % MINUTE, exact = null)
            return true
        }
        // The rest was hardly anything: that's all of it.
        if (askedForRest) return false
        shortEnds++
        if (shortEnds > SHORT_ENDS) {
            if (item.alternatives.isEmpty()) return false
            player.stop()
            fail()
        } else {
            recover()
        }
        return true
    }

    /** A film, episode or past programme has come to its end: nothing to resume, and on to what follows. */
    private fun finished(item: VodItem) {
        progressJob?.cancel()
        stallJob?.cancel()
        scope.launch {
            channels.clearProgress(item.url)
            leaveNextEpisode(item)
        }
        val next = queue.getOrNull(queue.indexOfFirst { it.url == item.url } + 1)
        val carryOn = catchupNext
        if (next == null && item.catchup && carryOn != null) {
            // A catch-up programme that's finished: on to the next one, or back to live.
            status = PlaybackStatus.Loading
            carryOnJob?.cancel()
            carryOnJob = scope.launch {
                app.tvplayer.ui.components.attempt { carryOn(item) }.onFailure {
                    // (Skipped past the end, it's still going.)
                    player.stop()
                    status = PlaybackStatus.Finished
                }
            }
        } else if (next == null) {
            status = PlaybackStatus.Finished
        } else {
            readyNext()
            upNextJob?.cancel()
            upNextJob = scope.launch {
                for (seconds in UP_NEXT_SECONDS downTo 1) {
                    status = PlaybackStatus.UpNext(next.title, seconds)
                    delay(1_000)
                }
                autoNext()
            }
        }
    }

    /** What's on now on several channels, for the channel list, by playlist and guide id. */
    suspend fun nowOnAll(list: List<LineupChannel>): Map<Pair<Long, String>, ProgrammeEntity> =
        app.tvplayer.ui.components.attempt { channels.nowOnAll(list.map { it.playlistId to it.guideId }) }.getOrDefault(emptyMap())

    /** Keeps [nowNext] up to date for as long as [channel] is playing. */
    private fun followGuide(channel: LineupChannel) {
        guideJob?.cancel()
        nowNext = emptyList()
        if (channel.guideId == null) return
        guideJob = scope.launch {
            while (true) {
                nowNext = channels.nowAndNext(channel)
                delay(GUIDE_REFRESH_MILLIS)
            }
        }
    }

    /** Channel up (+1) or down (-1) within the chosen group, wrapping round at the ends. */
    /** The channel [delta] places from [from] (or the one playing) in the channel list, for browsing without switching. */
    fun neighbour(from: LineupChannel?, delta: Int): LineupChannel? {
        // Looking at the next channel: the provider's servers made ready, so choosing it starts sooner.
        ConnectAhead.soon(http)
        val list = zapList()
        if (list.isEmpty()) return null
        val index = list.indexOfFirst { it.key == (from ?: current)?.key }
        return if (index < 0) list.first() else list[Lineup.step(list.size, index, delta)]
    }

    /** What's on [channel] now and next, for the browse banner. */
    suspend fun nowAndNextFor(channel: LineupChannel): List<ProgrammeEntity> =
        if (channel.guideId == null) emptyList() else runCatching { channels.nowAndNext(channel) }.getOrDefault(emptyList())

    /** What Up and Down go through: the chosen category, or every channel when what's playing isn't in it (or it's the only one). */
    private fun zapList(): List<LineupChannel> {
        val list = visibleChannels
        return if (group != null && (list.size < 2 || list.none { it.key == current?.key })) lineup.channels else list
    }

    /** The category Up and Down are staying in, by name, or null for every channel. */
    val zapGroupName: String?
        get() = group?.takeIf { zapList() !== lineup.channels }?.let { if (it == FAVOURITES_GROUP) "Favourites" else it }

    fun zap(delta: Int) {
        val list = zapList()
        if (list.isEmpty()) return
        val index = list.indexOfFirst { it.key == current?.key }
        // One press goes at once. A held button runs through the channels, and only the one it stops on is asked for.
        val now = android.os.SystemClock.uptimeMillis()
        val running = now - lastZapAt < SKIP_RUN_MILLIS
        lastZapAt = now
        tune(if (index < 0) list.first() else list[Lineup.step(list.size, index, delta)], after = if (running) SKIP_REST_MILLIS else 0L)
    }

    private var lastZapAt = 0L

    fun chooseGroup(name: String?) {
        group = name
    }

    fun showBanner() {
        bannerToken++
    }

    /** The viewer wants it tried again: the current channel from its best copy, or a film from where it was. */
    fun retry() {
        wantsPause = false
        startOver()
    }

    /** The same, but by itself: something paused stays paused. */
    private fun startOver() {
        clearTrouble()
        offlineSince = 0L
        offlineTries = 0
        vod?.let { item ->
            cancelRecovery()
            attempt = 0
            status = PlaybackStatus.Loading
            if (loadedUrl == item.url) startVod(item, mediaPosition()) else openVod(item)
            return
        }
        if (current == null) return
        cancelRecovery()
        variantIndex = 0
        attempt = 0
        startAfresh()
        playVariant(PlaybackStatus.Loading)
    }

    /** The app went into the background: let go of the stream. */
    fun onStop() {
        if (vod != null) {
            placeLeft()
            // (Left before it had even been opened: opened then as it was going to be.)
            if (loadedUrl == vod?.url) openAt = mediaPosition()
            progressJob?.cancel()
        }
        stopped = true
        idleJob?.cancel()
        habitJob?.cancel()
        cancelRecovery()
        giveUpRewind()
        stopTuning()
        // Nothing starts playing while the app is away: the next episode's countdown, a catch-up skip
        // waiting to be made, or the black-screen check.
        upNextJob?.cancel()
        catchupJob?.cancel()
        pendingCatchup = null
        forgetSkip()
        pictureJob?.cancel()
        stopTimeshift()
        if (!made.isInitialized()) return
        decodersAsUsual()
        player.stop()
    }

    /** The app came back: pick the stream up again at the live point. */
    fun onStart() {
        awakeSince = android.os.SystemClock.uptimeMillis()
        // The sleep timer doesn't count while the box itself is asleep. Its time has gone by: that was last
        // night's. Otherwise it's set again for what's left.
        sleepAt?.let { at -> if (at <= System.currentTimeMillis()) cancelSleep() else sleepUntil(at) }
        if (!stopped) return
        stopped = false
        // The backup player carries on by itself.
        if (backupActive) {
            if (vod != null) keepPlace()
            return
        }
        val item = vod
        if (item != null) {
            attempt = 0
            decoderFailedFor = null
            status = PlaybackStatus.Loading
            // (Left paused, it's still paused on coming back, at the same place.)
            openVod(item)
        } else if (current != null) {
            attempt = 0
            // (At the live point, playing: what was recorded before went with the app.)
            wantsPause = false
            playVariant(PlaybackStatus.Loading)
        }
    }

    /** Stops playing and forgets the channel. */
    fun close() {
        // A sleep timer belongs to the watching it was set for: stopping clears it, so it can't switch
        // off something started later.
        cancelSleep()
        giveUpRewind()
        leaveVod()
        backupEnded()
        loadJob?.cancel()
        stopTuning()
        guideJob?.cancel()
        nowNext = emptyList()
        idleJob?.cancel()
        habitJob?.cancel()
        cancelRecovery()
        stopTimeshift()
        if (made.isInitialized()) {
            decodersAsUsual()
            player.stop()
            player.clearMediaItems()
        }
        current = null
        playingRow = null
        streamInfo = null
        status = PlaybackStatus.Idle
    }

    fun release() {
        close()
        releaseBoost()
        if (made.isInitialized()) player.release()
    }

    /**
     * Channels whose streams only show a picture when played directly, not recorded: found out by waiting
     * seven seconds at a black screen, so kept (by a code, never the address) for a fortnight.
     */
    private val directPrefs = context.getSharedPreferences("direct_only", Context.MODE_PRIVATE)
    private fun directKey(url: String) = url.hashCode().toString(16) + url.length.toString(16)
    private fun isDirectOnly(url: String): Boolean =
        System.currentTimeMillis() - directPrefs.getLong(directKey(url), 0L) < DIRECT_KEEP_MILLIS
    private fun rememberDirect(url: String) = directPrefs.edit().putLong(directKey(url), System.currentTimeMillis()).apply()
    private var firstFrameSeen = false
    private var tunedAt = 0L

    /** For the speed test: what happened when while the latest channel started ("stream read at 700 ms; …"). */
    var startSteps: String? = null
        private set
    private val startMarks = ArrayList<String>()

    private fun markStart(what: String) {
        if (tunedAt > 0 && vod == null && startMarks.size < 12) startMarks += "$what at ${android.os.SystemClock.uptimeMillis() - tunedAt} ms"
    }
    private var pictureJob: Job? = null

    /** A channel's copies as they'll be tried, and the recording of the first one (already asking the provider for it). */
    private class Readied(val copies: List<ChannelEntity?>, val minutes: Int, val session: TimeshiftSession?, val askedAt: Long)

    /** The copies in the order they're tried. */
    private fun inPlayingOrder(channel: LineupChannel, rows: List<ChannelEntity?>): List<ChannelEntity?> {
        if (rows.size < 2) return rows
        // No copy chosen by hand: best picture first, by what each was seen playing at (where it has
        // played before), not just what its name says.
        // (One that wouldn't start a little while ago goes last, whatever its picture.)
        val wanted = streamChoices.getString(PICK + channel.key, null)
            ?: return app.tvplayer.core.vod.RealQuality.order(rows, { app.tvplayer.data.SeenQuality.heightOf(context, it?.url) }, { it?.quality ?: 0 }, most = tallestFor(rows))
                .sortedBy { row -> row != null && failedCopies.has(row.url) }
        // The chosen copy first.
        val at = namesOf(rows).indexOf(wanted)
        return if (at > 0) listOf(rows[at]) + rows.filterIndexed { i, _ -> i != at } else rows
    }

    /**
     * The tallest picture worth trying first: a 4K copy goes after the ones a 1080p box can show. (What the
     * box can show is slow to find out the first time, so it's only asked where there's a 4K copy.)
     */
    private fun tallestFor(rows: List<ChannelEntity?>): Int {
        val fourK = rows.any { row ->
            row != null && (app.tvplayer.data.SeenQuality.heightOf(context, row.url) ?: app.tvplayer.core.vod.RealQuality.claimedHeight(row.quality)) > 1200
        }
        return if (!fourK || boxPicture.showsFourK) Int.MAX_VALUE else 1080
    }

    /** Whether the channel has a copy after the one being tried. */
    private val anotherCopy: Boolean get() = variantIndex + 1 < (current?.variantIds?.size ?: 0)

    /** On to the channel's next copy; false when there isn't one. */
    private fun nextCopy(): Boolean {
        if (!anotherCopy) return false
        variantIndex++
        attempt = 0
        playVariant(PlaybackStatus.TryingBackup)
        return true
    }

    /** Whether [row] can be recorded as it's watched, going by its address. */
    private fun recordable(row: ChannelEntity): Boolean =
        !isDirectOnly(row.url) && row.url != directNow && !isHls(row.url) && row.url.toHttpUrlOrNull() != null

    private fun playVariant(showing: PlaybackStatus, after: Long = 0L) {
        val channel = current ?: return
        if (variantIndex !in channel.variantIds.indices) {
            fail(app.tvplayer.core.player.Trouble.GONE)
            return
        }
        // A copy chosen to play first, or the best one, goes to the front the first time round.
        val choosing = preferPending && variantIndex == 0
        preferPending = false
        tuneJob?.cancel()
        // (Nor anything still to come for the last one: a try, or a stall being waited out, would ask the
        // provider a second time while this one is starting.)
        cancelRecovery()
        pictureJob?.cancel()
        firstFrameSeen = false
        begun = false
        handingOver = true
        // The player itself may have the connection (a channel played directly, or a film): it lets go of it
        // first, as many providers refuse a second one. A recorded channel plays on from what's in memory.
        // (The decoders are kept, as for a catch-up skip, so this costs the new channel nothing.)
        if (made.isInitialized() && !playingRecording && player.playbackState != Player.STATE_IDLE) {
            player.setForegroundMode(true)
            decodersKept = true
            player.stop()
        }
        stopTimeshift()
        status = showing
        val index = variantIndex
        tuneJob = scope.launch {
            if (after > 0) delay(after)
            // The recording started for this, until it's taken up (or let go of, if something else is chosen first).
            var session: TimeshiftSession? = null
            try {
                // (Only after the backup player, whose connection may still be closing.)
                BackupHold.awaitFree()
                // Everything up to asking the provider happens away from the screen's own thread, which is busy
                // changing over to the picture just now: the provider is asked within a few thousandths of a second.
                val ready = withContext(Dispatchers.IO) {
                    val rows = channels.rows(channel.variantIds).let { if (choosing) inPlayingOrder(channel, it) else it }
                    val minutes = settings.timeshiftMinutes.first()
                    val row = rows.getOrNull(index)
                    ensureActive()
                    val asked = android.os.SystemClock.uptimeMillis()
                    if (row != null && !stopped && minutes > 0 && recordable(row)) session = recordingOf(row, minutes, index + 1 < rows.size)
                    Readied(rows, minutes, session, asked)
                }
                var row = ready.copies.getOrNull(index)
                if (row != null) {
                    val ordered = ready.copies.mapNotNull { it?.id }
                    if (choosing && ordered.size == channel.variantIds.size && ordered != channel.variantIds) current = channel.copy(variantIds = ordered)
                    playingCopy = namesOf(ready.copies).getOrNull(index)
                } else {
                    // The playlist was refreshed underneath us (the daily refresh renumbers everything):
                    // find the same channel in the new list and carry on with it.
                    val fresh = channels.lineup()
                    val again = fresh.findByKey(channel.key)
                    if (again != null && !fresh.isEmpty) {
                        lineup = fresh
                        current = again
                        variantIndex = variantIndex.coerceAtMost(again.variantIds.size - 1)
                        val rows = channels.rows(again.variantIds)
                        row = rows.getOrNull(variantIndex)
                        playingCopy = namesOf(rows).getOrNull(variantIndex)
                    }
                }
                if (row == null) {
                    // The playlist was removed, or the channel is no longer in it.
                    fail(app.tvplayer.core.player.Trouble.GONE)
                    return@launch
                }
                playingRow = row
                if (stopped) return@launch
                timeshiftMinutes = ready.minutes
                markStart("asked for (${ready.askedAt - tunedAt} ms after the press); screen ready")
                if (session == null && ready.minutes > 0 && ready.copies.getOrNull(index) == null && recordable(row)) {
                    session = recordingOf(row, ready.minutes, anotherCopy)
                }
                val outcome = session?.let { waitFor(it, ready.askedAt, anotherCopy) } ?: Start.DIRECTLY
                ensureActive()
                if (stopped) return@launch
                if (outcome == Start.NEXT_COPY) {
                    session?.let { if (!it.offline) wouldNotStart[row.url] = it.failure ?: CopyFailure.SILENT }
                    nextCopy()
                    return@launch
                }
                val recording = session?.takeIf { outcome == Start.RECORDING }
                if (recording != null) session = null
                loads.film = false
                // (The last channel's troubles go with it.)
                cancelRecovery()
                handingOver = false
                playingRecording = recording != null
                if (recording != null) {
                    player.setMediaSource(timeshiftSource(recording))
                } else {
                    session?.stop()
                    session = null
                    player.setMediaSource(sourceFor(row.url, row.userAgent, row.referrer))
                }
                ConnectAhead.started(row.url, http)
                markStart("handed to the player")
                player.prepare()
                player.playWhenReady = !wantsPause
                watchForStall()
            } finally {
                session?.stop()
            }
        }
        // (After the provider has been asked: the first time, this makes the player.)
        newStream()
    }

    /**
     * Starts recording [row] so it can be paused and rewound (asking the provider for it straight away);
     * null when the box is too full to.
     */
    private fun recordingOf(row: ChannelEntity, minutes: Int, another: Boolean): TimeshiftSession? {
        val room = TimeshiftSession.roomIn(timeshiftRoot) ?: run {
            app.tvplayer.ui.components.Timing.note("Pause and rewind", "off for this channel: the box is nearly full")
            return null
        }
        return TimeshiftSession(
            http = recorderHttp,
            url = row.url,
            userAgent = row.userAgent ?: USER_AGENT,
            referrer = row.referrer,
            root = timeshiftRoot,
            windowSeconds = minutes * 60.0,
            maxBytes = room,
            scope = scope,
            anotherCopy = another,
            canWait = { withContext(Dispatchers.Main) { timeshiftActive && (!player.playWhenReady || behindLiveMillis() > BEHIND_MILLIS) } },
            onFailed = { session -> scope.launch(Dispatchers.Main) { if (timeshift === session) onTimeshiftFailed(session) } },
        )
    }

    /** How a copy's recording got on: play it, play the copy directly instead, or leave this copy for the next. */
    private enum class Start { RECORDING, DIRECTLY, NEXT_COPY }

    /** Waits for [session]'s first slices. [another]: there's a copy to go to if the provider sends nothing of this one. */
    private suspend fun waitFor(session: TimeshiftSession, asked: Long, another: Boolean): Start {
        timeshift = session
        suspend fun ready(within: Long) = withTimeoutOrNull(within) { runCatching { session.ready.await() }.isSuccess }
        // (Still being asked for, with nothing sent yet: a slow provider is let finish answering rather than
        // cut off and asked again. The session itself gives up on one that never answers.)
        val started = ready(TIMESHIFT_START_MILLIS) ?: (if (another && !session.gotBytes) ready(SLOW_START_MILLIS) else null) ?: false
        if (started && tunedAt > 0) {
            app.tvplayer.ui.components.Timing.record("Channel start: recording ready", android.os.SystemClock.uptimeMillis() - asked)
        }
        if (!started || timeshift !== session) {
            session.stop()
            if (timeshift === session) timeshift = null
            // Something came, but it couldn't be recorded: it may still play as it is.
            val directly = !another || session.gotBytes || session.cannotWrite || session.failure == CopyFailure.BAD_ADDRESS
            return if (directly) Start.DIRECTLY else Start.NEXT_COPY
        }
        timeshiftActive = true
        return Start.RECORDING
    }

    private fun stopTimeshift() {
        timeshift?.stop()
        timeshift = null
        timeshiftActive = false
    }

    /** The recording lost the stream for good: try the channel's next copy, or give up. */
    private fun onTimeshiftFailed(session: TimeshiftSession) {
        if (current == null || !timeshiftActive) return
        markStart("the provider stopped sending it")
        cancelRecovery()
        stopTimeshift()
        if (session.cannotWrite) {
            // Nothing wrong with the channel: it carries on without being recorded.
            app.tvplayer.ui.components.Timing.note("Pause and rewind", "stopped for this channel: the recording couldn't be written")
            directNow = playingRow?.url
            directTrial = false
            playVariant(PlaybackStatus.Loading)
            return
        }
        // (So a failure says why.)
        val code = session.code
        if (code != null) {
            lastHttp = code
            lastTrouble = app.tvplayer.core.player.Trouble.HTTP
        } else if (session.unreachable) {
            lastHttp = null
            lastTrouble = app.tvplayer.core.player.Trouble.NETWORK
        }
        if (!nextCopy()) {
            player.stop()
            fail()
        }
    }

    /**
     * The player has come to the end of a recording whose stream has stopped coming in. Starting the
     * player again wouldn't help (it only has this box's files, and played its last seconds over): the
     * recorder is hurried along, and the picture carries on from where it was once there's more. If the
     * recorder can't get the stream back, [onTimeshiftFailed] takes over.
     */
    private fun waitForRecording(session: TimeshiftSession) {
        session.hurry()
        player.stop()
        val everThen = session.everSeconds
        // How far he was from the end of what's kept.
        val fromEnd = (player.duration - player.currentPosition).takeIf { player.duration > 0 }?.coerceAtLeast(0) ?: LIVE_OFFSET_MILLIS
        // Well back in the recording, there's plenty to be going on with: it's only started again.
        val plenty = fromEnd > LIVE_OFFSET_MILLIS + 2_000 && attempt < Reconnect.MAX_ATTEMPTS
        retryJob = scope.launch {
            if (plenty) {
                attempt++
                status = PlaybackStatus.Reconnecting(attempt)
                delay(RECORDING_CHECK_MILLIS)
            }
            var comingIn = 0L
            // (Coming in for this long with nothing to show for it: left to the usual tries below.)
            while (!plenty && !(session.flowing && session.freshSeconds >= TimeshiftSession.READY_SECONDS) && comingIn < COMING_IN_MILLIS) {
                status = PlaybackStatus.Reconnecting(session.failures.coerceIn(1, Reconnect.MAX_ATTEMPTS))
                delay(RECORDING_CHECK_MILLIS)
                if (session.ended) {
                    // (Its own call to say so may have come before this was being played.)
                    onTimeshiftFailed(session)
                    return@launch
                }
                if (session.flowing) comingIn += RECORDING_CHECK_MILLIS
            }
            // Where he was, counted back from the end as it is now: older parts may have been deleted since.
            val end = (session.recordedSeconds * 1_000).toLong()
            val at = end - ((session.everSeconds - everThen) * 1_000).toLong() - fromEnd
            player.setMediaSource(timeshiftSource(session), at.coerceIn(0, (end - 2_000).coerceAtLeast(0)))
            player.prepare()
            player.playWhenReady = !wantsPause
            watchForStall()
        }
    }

    private fun timeshiftSource(session: TimeshiftSession): MediaSource {
        val item = MediaItem.Builder()
            .setUri(Uri.fromFile(session.playlist))
            .setMimeType(MimeTypes.APPLICATION_M3U8)
            .setLiveConfiguration(
                MediaItem.LiveConfiguration.Builder()
                    .setTargetOffsetMs(LIVE_OFFSET_MILLIS)
                    .setMinOffsetMs(4_000)
                    // Only the gentlest speed changes (too small to hear) to settle a few seconds behind live.
                    .setMinPlaybackSpeed(0.97f)
                    .setMaxPlaybackSpeed(1.03f)
                    .build(),
            )
            .build()
        // (Read the way a channel played directly is: starting at any whole picture, whether or not the
        // provider marks it as a place to start.)
        return KeepsRecent(
            androidx.media3.exoplayer.hls.HlsMediaSource.Factory(DefaultDataSource.Factory(context))
                .setExtractorFactory(androidx.media3.exoplayer.hls.DefaultHlsExtractorFactory(TS_FLAGS, true))
                .createMediaSource(item),
            loads,
        )
    }

    private fun isHls(url: String) = url.substringBefore('?').endsWith(".m3u8", ignoreCase = true)

    // ---- Choosing between a channel's copies ----

    /** Which copy of each channel plays first, and the picture size each copy has been seen at (on this box only). */
    private val streamChoices = context.getSharedPreferences("stream_choices", Context.MODE_PRIVATE)
    private var preferPending = false
    private var playingCopy: String? = null
    /** Changes when a copy is chosen, so the Stream list reads itself again. */
    var copiesToken by mutableIntStateOf(0)
        private set

    /** One copy of the channel playing, as the Stream list shows it. */
    data class StreamCopy(
        val index: Int,
        val name: String,
        val seenHeight: Int?,
        val playing: Boolean,
        val chosen: Boolean,
        /** "FHD", "4K"…, from the playlist's name for it. */
        val quality: String? = null,
        /** Whose copy it is, when the channel's copies come from more than one provider. */
        val provider: String? = null,
    )

    /** The copies' names, made distinct where a playlist repeats one ("Name", "Name (2)"). */
    private suspend fun copyNames(channel: LineupChannel): List<String> = namesOf(channels.rows(channel.variantIds))

    private fun namesOf(rows: List<ChannelEntity?>): List<String> {
        val seen = HashMap<String, Int>()
        return rows.map { row ->
            val name = row?.name.orEmpty()
            val n = (seen[name] ?: 0) + 1
            seen[name] = n
            if (n == 1) name else "$name ($n)"
        }
    }

    /** The playing channel's copies, in the order they're tried. */
    suspend fun copies(): List<StreamCopy> {
        val channel = current ?: return emptyList()
        if (channel.variantIds.size < 2) return emptyList()
        val rows = channels.rows(channel.variantIds)
        val names = namesOf(rows)
        val chosen = streamChoices.getString(PICK + channel.key, null)
        return names.mapIndexed { i, name ->
            val row = rows.getOrNull(i)
            StreamCopy(
                index = i,
                name = name,
                seenHeight = streamChoices.getInt(SEEN + channel.key + "|" + name, 0).takeIf { it > 0 },
                playing = i == variantIndex && playingRow != null,
                chosen = name == chosen,
                quality = row?.quality?.let { q -> app.tvplayer.core.channels.Quality.entries.firstOrNull { it.rank == q }?.label?.takeIf { it.isNotEmpty() } },
                provider = if (channel.providers > 1) row?.playlistId?.let { app.tvplayer.ui.components.Names.providers[it] } else null,
            )
        }
    }

    /** Plays copy [index] now and keeps it as the one this channel starts with; null goes back to the usual order. */
    fun chooseCopy(index: Int?) {
        val channel = current ?: return
        scope.launch {
            val names = copyNames(channel)
            if (index == null) {
                streamChoices.edit().remove(PICK + channel.key).apply()
            } else {
                names.getOrNull(index)?.let { streamChoices.edit().putString(PICK + channel.key, it).apply() }
            }
            copiesToken++
            val now = current
            if (index != null && index != variantIndex && now?.key == channel.key && index < now.variantIds.size) {
                // The chosen copy first, then the others in their usual order if it ever stops.
                val ids = now.variantIds
                current = now.copy(variantIds = listOf(ids[index]) + ids.filterIndexed { i, _ -> i != index })
                cancelRecovery()
                variantIndex = 0
                attempt = 0
                wantsPause = false
                startAfresh()
                playVariant(PlaybackStatus.Loading)
            }
        }
    }


    /** [how]: what the player saw go wrong (only live TV asks); [dead]: a film or recording that asking again won't help. */
    private fun recover(how: CopyFailure = CopyFailure.DROPPED, dead: Boolean = false) {
        if (stopped || backupActive) return
        if (vod != null) {
            cancelRecovery()
            recoverVod(dead)
            return
        }
        if (current == null) return
        cancelRecovery()
        val session = timeshift?.takeIf { timeshiftActive }
        if (session != null && !session.flowing) {
            if (session.ended) onTimeshiftFailed(session) else waitForRecording(session)
            return
        }
        val row = playingRow
        val failure = when {
            row != null && row.url.toHttpUrlOrNull() == null -> CopyFailure.BAD_ADDRESS
            // (Once it's been playing, however it stopped it's given the usual three goes.)
            begun -> CopyFailure.DROPPED
            else -> how
        }
        when (val step = Retry.next(failure, attempt + 1, started = begun, another = anotherCopy)) {
            is NextStep.AskAgain -> {
                attempt++
                status = PlaybackStatus.Reconnecting(attempt)
                retryJob = scope.launch {
                    delay(step.afterMillis)
                    player.stop()
                    player.prepare()
                    player.playWhenReady = !wantsPause
                    watchForStall()
                }
            }
            NextStep.MoveOn -> {
                val offline = lastTrouble == app.tvplayer.core.player.Trouble.NETWORK
                if (!begun && !playingRecording && row != null && (failure == CopyFailure.GONE || failure == CopyFailure.BUSY || failure == CopyFailure.SILENT && !offline)) {
                    wouldNotStart[row.url] = failure
                }
                if (nextCopy()) return
                player.stop()
                // A picture that was showing and stopped, unless the player saw a reason.
                fail(if (lastTrouble == app.tvplayer.core.player.Trouble.UNKNOWN && firstFrameSeen) app.tvplayer.core.player.Trouble.STOPPED else null)
            }
        }
    }

    /**
     * A live channel that says it's playing but shows no picture (a black screen): first try it
     * without the pause/rewind recorder, then its other copies, then give up (and the backup player
     * takes over). Radio-style channels with no video at all are left alone.
     */
    private fun watchForPicture() {
        // (Loading again part-way doesn't start the wait again.)
        if (pictureJob?.isActive == true) return
        pictureJob = scope.launch {
            delay(NO_PICTURE_MILLIS)
            if (firstFrameSeen || vod != null || stopped) return@launch
            val videoTracks = player.currentTracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }
            if (player.currentTracks.groups.isNotEmpty() && videoTracks.isEmpty()) return@launch
            if (current == null) return@launch
            markStart("no picture")
            val row = playingRow
            when {
                timeshiftActive && row != null -> {
                    // (Remembered only if it does show a picture that way: it may just have been a bad start.)
                    directNow = row.url
                    directTrial = true
                    playVariant(PlaybackStatus.Loading)
                }
                nextCopy() -> Unit
                else -> {
                    player.stop()
                    fail(app.tvplayer.core.player.Trouble.NO_PICTURE)
                }
            }
        }
    }

    /**
     * A film or episode whose sound plays but whose picture never appears (a black screen): usually
     * a picture format this box can't decode, such as some 4K Dolby Vision. After eight seconds of
     * playing it stops and says which format it is, rather than leave the sound going over black.
     * Loading again part-way (a skip, or a nudge to free a stuck picture) doesn't start the count again.
     */
    private fun watchForFilmPicture() {
        if (pictureJob?.isActive == true) return
        pictureJob = scope.launch {
            val dark = app.tvplayer.core.player.DarkTime(FILM_NO_PICTURE_MILLIS)
            while (true) {
                delay(500)
                if (firstFrameSeen || vod == null || stopped || soundIsEnough) return@launch
                val video = player.currentTracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }
                // A picture this box says it can't decode won't turn up however long it's given.
                val hopeless = player.currentTracks.groups.isNotEmpty() && video.none { it.isSupported(true) }
                if (dark.passed(500, player.isPlaying, if (hopeless) FILM_HOPELESS_MILLIS else FILM_NO_PICTURE_MILLIS)) break
            }
            noFilmPicture(NOTHING_SHOWN)
        }
    }

    /** A film's or episode's picture isn't there (or won't keep moving): the next way of showing it is tried. */
    private fun noFilmPicture(why: String) {
        val item = vod ?: return
        val format = player.currentTracks.groups.firstOrNull { it.type == C.TRACK_TYPE_VIDEO }?.mediaTrackGroup?.getFormat(0)
        // Catch-up of a radio channel has no picture to show.
        if (format == null && item.catchup) return
        val name = format?.let(::pictureName) ?: "a format this player doesn't know"
        val profile = PictureRescue.dolbyProfile(format?.sampleMimeType, format?.codecs)
        val step = PictureRescue.next(
            dolbyProfile = profile,
            alreadyPlain = boxPicture.playsPlain(profile),
            backupReady = backupAllowed && !item.catchup && backupTriedFor != item.url,
            fourK = format != null && (format.width >= 3000 || format.height >= 2000),
            boxShowsFourK = boxPicture.showsFourK,
            otherCopies = item.alternatives.size,
        )
        app.tvplayer.ui.components.Timing.note(
            "Film picture",
            "${item.title}: $name, $why with ${videoDecoder ?: "no decoder"}; next: " + when (step) {
                PictureRescue.Step.PLAIN_DOLBY -> "as ordinary HDR"
                PictureRescue.Step.BACKUP_PLAYER -> "backup player"
                PictureRescue.Step.OTHER_COPY -> if (item.alternatives.isEmpty()) "nothing left to try" else "another copy"
            },
        )
        val at = mediaPosition()
        player.stop()
        // (A decoder that was only busy says nothing about the film, the box, or which copy is good: none of it's kept.)
        val busy = why == DECODER_BUSY
        if (busy) severalCopies = false
        when (step) {
            PictureRescue.Step.PLAIN_DOLBY -> {
                val kind = profile ?: return
                boxPicture.usePlain(kind, keep = !busy)
                // (One that only kept stopping may just be damaged: it says nothing about the box.)
                if (why == NOTHING_SHOWN) plainFor = item.url to kind
                status = PlaybackStatus.Loading
                // (Stopping cancels this check; the restart begins a new one.)
                scope.launch { if (vod?.url == item.url) startVod(item, at) }
            }
            PictureRescue.Step.BACKUP_PLAYER -> {
                normalHadNoPicture = !busy
                oddColours = PictureRescue.oddColoursInBackup(profile)
                giveUp(app.tvplayer.core.player.Trouble.NO_PICTURE, name)
            }
            PictureRescue.Step.OTHER_COPY -> fail(app.tvplayer.core.player.Trouble.NO_PICTURE, picture = name)
        }
    }

    /** Times a film's picture has stopped and been started again without moving on properly. */
    private var frozenRounds = 0

    /** For the Speed report: how the film that's playing is being shown, to look back at if it went wrong. */
    private fun noteFilmPicture() {
        val item = vod?.takeIf { !it.catchup } ?: return
        if (filmNoteFor == item.url) return
        filmNoteFor = item.url
        scope.launch {
            delay(12_000)
            if (vod?.url != item.url) return@launch
            val format = player.videoFormat ?: return@launch
            val counters = player.videoDecoderCounters
            counters?.ensureUpdated()
            app.tvplayer.ui.components.Timing.note(
                "Film picture",
                "${item.title}: ${pictureName(format)} with ${videoDecoder ?: "no decoder"}, " +
                    "${counters?.renderedOutputBufferCount ?: 0} frames shown, ${counters?.droppedBufferCount ?: 0} dropped in the first 12 seconds",
            )
        }
    }
    private var filmNoteFor: String? = null

    private fun pictureName(format: Format): String = app.tvplayer.core.player.PictureName.of(
        format.sampleMimeType, format.codecs, format.width, format.height,
        hdr10 = format.colorInfo?.colorTransfer == C.COLOR_TRANSFER_ST2084,
    )

    private fun watchForStall() {
        stallJob?.cancel()
        // How long a stopped picture waits before Skyfall tries again, then the channel's next copy
        // (Settings › Player › Picture stops).
        val wait = StallWait.saved(context).millis
        stallJob = scope.launch {
            if (vod != null) return@launch waitForFilm(wait)
            if (timeshiftActive && !begun && anotherCopy) {
                // What's been recorded so far is on this box, so it's read in a moment: nothing the player can make out in
                // all this time means it's no good. With another copy to go to, there's no sense in sitting it out.
                delay(UNREADABLE_MILLIS)
                if (timeshiftActive && !begun && !firstFrameSeen && anotherCopy && player.playWhenReady && player.currentTracks.isEmpty) {
                    markStart("nothing to be made out, so the next copy")
                    nextCopy()
                    return@launch
                }
                delay((wait - UNREADABLE_MILLIS).coerceAtLeast(0))
            } else {
                delay(wait)
            }
            // Paused before it had loaded: there's nobody waiting for it yet.
            while (!player.playWhenReady) delay(1_000)
            val state = player.playbackState
            if (state == Player.STATE_BUFFERING || state == Player.STATE_IDLE) recover(CopyFailure.SILENT)
        }
    }

    /**
     * A film, episode or past programme that's loading. One that's still coming in, if slowly, is given longer:
     * throwing away what had come and asking again only put it back to nothing.
     */
    private suspend fun waitForFilm(wait: Long) {
        fun come() = maxOf(player.bufferedPosition, 0L) to (loads.allocator.totalBytesAllocated)
        var before = come()
        var waited = minOf(wait, FIRST_LOOK_MILLIS)
        var lookedAt = 0L
        var dark = 0L
        delay(waited)
        while (true) {
            val state = player.playbackState
            if (state != Player.STATE_BUFFERING && state != Player.STATE_IDLE) return
            // (Paused, there's nobody waiting for it.)
            if (player.playWhenReady) {
                // Plenty has come and none of it shows: it's the decoder that's stuck, not the connection.
                if (state == Player.STATE_BUFFERING && pictureWaiting()) dark += TICK_MILLIS
                if (dark >= FILM_STUCK_MILLIS) {
                    val item = vod ?: return
                    return if (decoderFailedFor == item.url) noFilmPicture(DECODER_BUSY) else onceMore(item)
                }
                if (waited - lookedAt >= wait) {
                    lookedAt = waited
                    val now = come()
                    val coming = state == Player.STATE_BUFFERING && (now.first > before.first || now.second > before.second)
                    before = now
                    if (!coming || waited >= SLOW_FILM_MILLIS) return recover(CopyFailure.SILENT)
                }
                waited += TICK_MILLIS
            }
            delay(TICK_MILLIS)
        }
    }

    /** Whether a film has a picture this box should be able to show, and some of it loaded, but none has been seen. */
    private fun pictureWaiting(): Boolean = !firstFrameSeen && player.bufferedPosition - player.currentPosition >= 3_000 &&
        player.currentTracks.groups.any { it.type == C.TRACK_TYPE_VIDEO && it.isSelected && it.isSupported }

    /** The film whose decoder has failed once: it's given one more go. */
    private var decoderFailedFor: String? = null

    /**
     * The box's decoder gave up on a film's picture: asking the provider for it again won't help, so the next
     * way of showing it is tried. But first, once, it's simply started again: the decoder may only have been busy.
     */
    private fun decoderGaveUp(error: PlaybackException): Boolean {
        val item = vod ?: return false
        if (error.errorCode !in DECODER_ERRORS || error !is androidx.media3.exoplayer.ExoPlaybackException) return false
        if (!MimeTypes.isVideo(error.rendererFormat?.sampleMimeType) || player.currentTracks.groups.none { it.type == C.TRACK_TYPE_VIDEO }) return false
        if (decoderFailedFor != item.url) {
            onceMore(item)
            return true
        }
        cancelRecovery()
        noFilmPicture(if (error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED) DECODER_BUSY else "the decoder failed")
        return true
    }

    /** Opens a film again after a moment: another app, a trailer or the last film may only just be letting go of the decoder. */
    private fun onceMore(item: VodItem) {
        decoderFailedFor = item.url
        val at = mediaPosition()
        cancelRecovery()
        pictureJob?.cancel()
        player.stop()
        status = PlaybackStatus.Loading
        retryJob = scope.launch {
            delay(DECODER_WAIT_MILLIS)
            startVod(item, at)
        }
    }

    private var idleJob: Job? = null
    private var habitJob: Job? = null

    /** Every 10 minutes a channel plays, a mark for it at this time of the week (Home's "Usually on around now"). */
    private fun learnHabits() {
        if (habitJob?.isActive == true) return
        habitJob = scope.launch {
            while (true) {
                delay(HABIT_MILLIS)
                if (vod != null) return@launch
                val key = current?.key ?: return@launch
                if (player.isPlaying) app.tvplayer.data.ViewingHabits.record(key)
            }
        }
    }

    /**
     * On live TV, checks every minute whether anyone has pressed the remote in the last few hours
     * (Settings › Player › Still watching?). If not, the channel stops, so a box left on with the TV
     * switched off doesn't stream all night, and OK starts it again.
     */
    private fun watchForIdle() {
        if (idleJob?.isActive == true) return
        idleJob = scope.launch {
            while (true) {
                delay(IDLE_CHECK_MILLIS)
                val hours = liveIdleHours
                val channel = current
                if (vod != null || channel == null) return@launch
                if (hours <= 0 || !player.playWhenReady) continue
                if (idleMillis() > hours * 3_600_000L) {
                    stopForIdle(channel.name, hours)
                    return@launch
                }
            }
        }
    }

    private fun stopForIdle(name: String, hours: Int) {
        cancelRecovery()
        stopTuning()
        pictureJob?.cancel()
        stopTimeshift()
        player.stop()
        status = PlaybackStatus.LiveIdle(name, hours)
    }

    private fun cancelRecovery() {
        retryJob?.cancel()
        backupWait?.cancel()
        stallJob?.cancel()
        freezeJob?.cancel()
    }

    private var freezeJob: Job? = null

    /**
     * Watches for a picture that has stopped moving while it should be playing (the player says it's
     * playing, but no new frames come). It's moved on a fraction of a second, which resets the
     * decoders, as pressing Go live did by hand; if that doesn't free it twice running, the channel is
     * started again. Each time is noted in the speed notes.
     */
    private fun watchForFreeze() {
        if (freezeJob?.isActive == true) return
        freezeJob = scope.launch {
            var lastFrames = -1
            var stuckSeconds = 0
            var steady = 0
            var nudges = 0
            while (isActive) {
                delay(1_000)
                val counters = player.videoDecoderCounters
                // (Not while the voice assistant has the sound: the player waits for it, and nothing's stuck.)
                val shouldMove = player.isPlaying &&
                    status == PlaybackStatus.Playing && player.videoFormat != null &&
                    // Before there's been a picture at all, [watchForPicture] and [watchForFilmPicture] decide.
                    // (Nudging it then kept starting their wait again, and a film sat black for ever.)
                    firstFrameSeen
                if (counters == null || !shouldMove) {
                    lastFrames = -1
                    stuckSeconds = 0
                    continue
                }
                counters.ensureUpdated()
                val frames = counters.renderedOutputBufferCount + counters.skippedOutputBufferCount + counters.droppedBufferCount
                if (frames == lastFrames) stuckSeconds++ else {
                    stuckSeconds = 0
                    // (Properly: more than the odd frame a second, which is a box that can't keep up.)
                    if (frames - lastFrames > 10) steady++ else steady = 0
                    if (steady >= 10) {
                        nudges = 0
                        frozenRounds = 0
                    }
                }
                lastFrames = frames
                if (stuckSeconds < FREEZE_SECONDS) continue
                stuckSeconds = 0
                lastFrames = -1
                nudges++
                val how: String
                if (nudges <= 2 && player.isCurrentMediaItemSeekable) {
                    if (vod != null || behindLiveMillis() > 3_000) {
                        player.seekTo(player.currentPosition + 200)
                        how = "moved on"
                    } else {
                        player.seekToDefaultPosition()
                        how = "back to live"
                    }
                } else {
                    nudges = 0
                    if (vod != null && ++frozenRounds >= 2) {
                        // It isn't coming back this way: another way of showing it.
                        frozenRounds = 0
                        how = "tried another way"
                        noFilmPicture("the picture kept stopping")
                    } else {
                        how = "started again"
                        startOver()
                    }
                }
                app.tvplayer.ui.components.Timing.note(
                    "Picture froze",
                    "${app.tvplayer.ui.components.clockTime(System.currentTimeMillis())} · fixed automatically ($how)",
                )
            }
        }
    }

    /**
     * For films: a connection that goes silent is given up on in seconds rather than a minute, so the player
     * carries on from the same byte over a new one while what it has loaded still plays. (Never sooner than a
     * stopped picture is, in Settings, so a provider that's slow to answer is waited for as before.)
     */
    private fun filmHttp(): OkHttpClient {
        val seconds = maxOf(FILM_SILENCE_SECONDS, StallWait.saved(context).seconds)
        filmClient?.let { (of, client) -> if (of == seconds) return client }
        val unit = java.util.concurrent.TimeUnit.SECONDS
        return http.newBuilder().readTimeout(seconds.toLong(), unit).connectTimeout(8, unit).build().also { filmClient = seconds to it }
    }
    @Volatile private var filmClient: Pair<Int, OkHttpClient>? = null

    private fun sourceFor(
        url: String,
        userAgent: String?,
        referrer: String?,
        subtitles: List<MediaItem.SubtitleConfiguration> = emptyList(),
        /** For catch-up: how much of the programme there is, so it needn't be looked up before playing. */
        catchupLength: Long? = null,
    ): MediaSource {
        val calls: okhttp3.Call.Factory = when {
            catchupLength != null -> okhttp3.Call.Factory { request -> http.newCall(request).also(catchupCalls::add) }
            vod != null -> filmHttp()
            else -> http
        }
        val data = OkHttpDataSource.Factory(calls).setUserAgent(userAgent ?: USER_AGENT)
        referrer?.let { data.setDefaultRequestProperties(mapOf("Referer" to it)) }

        val item = MediaItem.Builder().setUri(url).setSubtitleConfigurations(subtitles)
        if (isHls(url)) {
            item.setMimeType(MimeTypes.APPLICATION_M3U8)
        }
        // Subtitle files added from OpenSubtitles are local files; everything else comes over the network.
        // (A live channel played directly is one long request: there's nothing to go straight back to.)
        val straight = if (vod == null) data else StraightThere(data)
        val factory = if (subtitles.isEmpty()) straight else DefaultDataSource.Factory(context, straight)
        val past = if (catchupLength != null) StreamErrors.Catchup() else null
        val opened = if (catchupLength == null) plainDolby else QuickCatchup(extractors, catchupLength) { sized ->
            past?.sized = sized
            catchupSized = sized
        }
        val sources = DefaultMediaSourceFactory(factory, opened)
        // A live copy that won't start is asked for again (or not) by [recover], not by the player quietly first.
        if (vod == null && (anotherCopy || url.toHttpUrlOrNull() == null)) sources.setLoadErrorHandlingPolicy(NoQuietRetries { !begun })
        // A film or recording that isn't there isn't quietly asked for again and again.
        if (vod != null) sources.setLoadErrorHandlingPolicy(past ?: StreamErrors.Film())
        return KeepsRecent(sources.createMediaSource(item.build()), loads)
    }

    private fun updateStreamInfo() {
        // (Still the last channel's picture: not to be put down to the new one.)
        if (handingOver && vod == null) return
        val parts = ArrayList<String>()
        player.videoFormat?.let { video ->
            if (video.height > 0) {
                parts.add(resolutionLabel(video.height))
                // Remembered against the copy, so the Stream list can say what each copy turned out to be.
                val channel = current
                val copy = playingCopy
                if (channel != null && copy != null && channel.variantIds.size > 1) {
                    streamChoices.edit().putInt(SEEN + channel.key + "|" + copy, video.height).apply()
                }
                // And against the address, so films' versions and channels' copies can be tried best
                // picture first next time, whatever their names claim.
                (vod?.url ?: playingRow?.url)?.let { app.tvplayer.data.SeenQuality.record(context, it, video.height) }
            }
            val fps = video.frameRate.takeIf { it > 0f } ?: frameRate
            if (fps != null) parts.add("${fps.roundToInt()}fps")
            // HDR, so it's clear when the TV is switching into it.
            when {
                video.sampleMimeType == androidx.media3.common.MimeTypes.VIDEO_DOLBY_VISION -> parts.add("Dolby Vision")
                video.colorInfo?.colorTransfer == C.COLOR_TRANSFER_ST2084 -> parts.add("HDR10")
                video.colorInfo?.colorTransfer == C.COLOR_TRANSFER_HLG -> parts.add("HLG")
            }
        }
        player.audioFormat?.let { audio ->
            audioName(audio.sampleMimeType)?.let(parts::add)
            when {
                audio.channelCount >= 8 -> parts.add("7.1")
                audio.channelCount >= 6 -> parts.add("5.1")
                audio.channelCount == 2 -> parts.add("Stereo")
                audio.channelCount == 1 -> parts.add("Mono")
            }
        }
        // A picture the box can't show at all: say which format, rather than leave a black screen unexplained.
        val videoGroups = player.currentTracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }
        if (videoGroups.isNotEmpty() && videoGroups.none { it.isSupported }) {
            parts.add("No picture: ${pictureName(videoGroups.first().mediaTrackGroup.getFormat(0))} isn't supported on this device")
        }
        // A picture decoded in software (the box's video chip can't): the usual cause of jerky playback.
        val video = player.videoFormat
        if (video != null && videoDecoder?.let(app.tvplayer.core.player.PictureName::isSoftware) == true) {
            parts.add("${pictureName(video)} decoded in software, which can be jerky on this box")
        }
        if (framesDropped >= DROPPED_TO_SHOW) parts.add("$framesDropped frames dropped")
        if (boostDb > 0) parts.add("Volume boost +$boostDb dB")
        // Surround sound sent to the TV or soundbar to decode itself (passthrough), rather than by this box.
        if (soundPassedThrough && player.audioFormat != null) parts.add("sent to your TV or soundbar undecoded")
        // Sound the box can't play at all: say so, rather than leave the viewer wondering.
        val audioGroups = player.currentTracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
        if (audioGroups.isNotEmpty() && audioGroups.none { it.isSupported }) {
            val mime = audioGroups.first().mediaTrackGroup.getFormat(0).sampleMimeType
            parts.add("No sound: ${audioName(mime) ?: "this sound format"} isn't supported on this device")
        }
        streamInfo = parts.joinToString(" · ").ifEmpty { null }
    }

    private fun audioName(mime: String?): String? = when (mime) {
        androidx.media3.common.MimeTypes.AUDIO_AC3 -> "Dolby Digital"
        androidx.media3.common.MimeTypes.AUDIO_E_AC3, androidx.media3.common.MimeTypes.AUDIO_E_AC3_JOC -> "Dolby Digital Plus"
        androidx.media3.common.MimeTypes.AUDIO_AAC -> "AAC"
        androidx.media3.common.MimeTypes.AUDIO_MPEG_L2 -> "MP2"
        androidx.media3.common.MimeTypes.AUDIO_MPEG -> "MP3"
        androidx.media3.common.MimeTypes.AUDIO_DTS, androidx.media3.common.MimeTypes.AUDIO_DTS_HD -> "DTS"
        androidx.media3.common.MimeTypes.AUDIO_AC4 -> "AC-4"
        else -> null
    }

    private fun resolutionLabel(height: Int): String = when {
        height >= 2000 -> "4K"
        height >= 1000 -> "1080p"
        height >= 700 -> "720p"
        else -> "${height}p"
    }

    /** The channel's picture is showing: what that says about its copies is kept for next time. */
    private fun copyShown() {
        val url = playingRow?.url ?: return
        if (directTrial && url == directNow) {
            directTrial = false
            rememberDirect(url)
        }
        failedCopies.forget(url)
        // (Only now: had none of them played, it would have been the network, or the provider.)
        failedCopies.remember(wouldNotStart - url)
        wouldNotStart.clear()
    }

    private inner class Listener : Player.Listener {
        /** Word of the last thing played, while what's been chosen is being fetched. */
        private val old: Boolean get() = coming

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (old) return
            when (playbackState) {
                Player.STATE_READY -> {
                    stallJob?.cancel()
                    decodersAsUsual()
                    watchForFreeze()
                    begun = true
                    attempt = 0
                    quietRetries = 0
                    status = PlaybackStatus.Playing
                    vod?.let { item ->
                        playedUrl = item.url
                        offlineSince = 0L
                        offlineTries = 0
                        // (What went wrong before is over: it isn't why it stops next time.)
                        lastTrouble = app.tvplayer.core.player.Trouble.UNKNOWN
                        lastHttp = null
                    }
                    updateStreamInfo()
                    markStart("enough loaded")
                    if (vod == null && !firstFrameSeen) watchForPicture()
                    if (vod == null) watchForIdle() else idleJob?.cancel()
                    if (vod == null) learnHabits()
                    if (vod != null && !firstFrameSeen) watchForFilmPicture()
                    // A catch-up request from a whole minute: move to the exact point if the stream lets us.
                    catchupExact?.let { exact ->
                        catchupExact = null
                        if (player.isCurrentMediaItemSeekable) player.seekTo(exact - catchupOffset)
                    }
                }
                Player.STATE_BUFFERING -> if (status == PlaybackStatus.Playing) watchForStall()
                Player.STATE_ENDED -> {
                    val item = vod
                    if (item != null) {
                        if (!cutShort(item)) finished(item)
                    } else {
                        // A live stream should never end; the server has dropped it.
                        recover()
                    }
                }
                else -> Unit
            }
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            // Another app took the sound for good: starting again by itself mustn't take it back.
            if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS) wantsPause = true
        }

        override fun onPlayerError(error: PlaybackException) {
            if (old) return
            if (vod == null && error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
                // Paused or rewound past the oldest part kept: carry on from the oldest part still there.
                if (timeshiftActive) player.seekTo(5_000) else player.seekToDefaultPosition()
                player.prepare()
                return
            }
            noteTrouble(error)
            if (decoderGaveUp(error)) return
            // Not there at all; or not video, twice running (a busy provider can answer with a page of text once).
            // Part-way through something that was playing, it's asked for again first.
            val dead = vod != null && !begun &&
                (StreamErrors.isMissing(error) || StreamErrors.isUnreadable(error) && (attempt > 0 || quietRetries > 1))
            recover(Retry.kindOf(lastHttp), dead)
        }

        override fun onTracksChanged(tracks: Tracks) {
            if (!tracks.isEmpty) markStart("stream read")
            updateStreamInfo()
            applyRememberedTracks(tracks)
        }

        override fun onAudioSessionIdChanged(audioSessionId: Int) {
            releaseBoost()
            applyBoost()
        }

        override fun onCues(cueGroup: androidx.media3.common.text.CueGroup) {
            cuesLatest = cueGroup.cues
            // (Only where the player's times and the film's own are the same, which they aren't for live TV.)
            if (vod != null && subtitleClock() - cueGroup.presentationTimeUs in -1_000_000L..60_000_000L) cuesShown.add(cueGroup.presentationTimeUs, cueGroup.cues)
            if (cuesBack?.isActive != true) cues = cueGroup.cues
        }

        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
            if (reason != Player.DISCONTINUITY_REASON_INTERNAL) forgetCues()
        }

        override fun onRenderedFirstFrame() {
            if (old) return
            if (vod == null) copyShown()
            if (tunedAt > 0 && vod == null) {
                startSteps = startMarks.joinToString("; ")
                app.tvplayer.ui.components.Timing.record("Channel start", android.os.SystemClock.uptimeMillis() - tunedAt)
            }
            tunedAt = 0L
            if (vod?.catchup == true) {
                noteCatchupPicture()
                noteCopyWorks()
            }
            firstFrameSeen = true
            pictureJob?.cancel()
            plainFor?.let { (url, kind) -> if (vod?.url == url) boxPicture.plainShowed(kind) }
            plainFor = null
            noteFilmPicture()
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            updateStreamInfo()
        }
    }

    private companion object {
        const val TS_FLAGS = DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS

        /** How long a channel that only shows a picture when played directly is remembered as one. */
        const val DIRECT_KEEP_MILLIS = 14 * 86_400_000L

        /** Presses closer together than this are one skip; it's made once they've stopped for [SKIP_REST_MILLIS]. */
        const val SKIP_RUN_MILLIS = 450L
        const val SKIP_REST_MILLIS = 260L

        /** Seconds without a new frame, while playing, before the picture counts as frozen. */
        const val FREEZE_SECONDS = 4

        const val DELAY = "delay|"
        const val ADDED = "added|"

        /** Subtitle files kept with each film or episode. */
        const val MAX_ADDED = 5
        const val BOOST = "boost|"
        const val SUBS_DELAY = "subsdelay|"
        const val FIT = "fit|"

        /** Longer than this between progress saves counts as a jump, not watching. */
        const val WATCH_STEP_MAX_MILLIS = 5 * 60_000L
        const val AUDIO = "audio|"
        const val COPY = "copy|"
        const val SUBS = "subs|"
        const val OFF = "off"
        const val SEP = KeptTrack.SEP
        const val MAX_BOOST_DB = 12
        const val PICK = "pick|"
        const val SEEN = "seen|"
        const val NO_PICTURE_MILLIS = 7_000L

        /** How long a channel's recording can be with the player, and none of it made out, before its next copy is tried. */
        const val UNREADABLE_MILLIS = 4_000L
        const val NOTHING_SHOWN = "nothing shown"

        /** Seconds of a film playing with sound but no picture before it's stopped and explained. */
        const val FILM_NO_PICTURE_MILLIS = 8_000L

        /** The longest a film that's still coming in is waited for before it's asked for again. */
        const val SLOW_FILM_MILLIS = 45_000L
        const val FILM_SILENCE_SECONDS = 12

        /** How long a film's picture can be loaded without any of it showing, and how soon and often that's looked at. */
        const val FILM_STUCK_MILLIS = 6_000L

        /** How long before a decoder that failed is tried again, and what's said when it may only have been busy. */
        const val DECODER_WAIT_MILLIS = 1_500L
        const val DECODER_BUSY = "the decoder couldn't be had"
        const val FIRST_LOOK_MILLIS = 4_000L
        const val TICK_MILLIS = 500L

        /** (Not a decoder taken by another app: that one comes back.) */
        val DECODER_ERRORS = setOf(
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
        )

        /** The same for a picture the box says it can't decode: just long enough to be sure. */
        const val FILM_HOPELESS_MILLIS = 1_000L

        /** Watched this long in the backup player, when chosen from the controls, it's used first next time. */
        const val BACKUP_CHOSEN_MILLIS = 60_000L

        /** Dropped frames worth mentioning in the info line (a handful at the start is normal). */
        const val DROPPED_TO_SHOW = 25
        const val CATCHUP_START = "Catch-up start"
        const val CATCHUP_SKIP = "Catch-up skip"
        const val CATCHUP_SETTLE_MILLIS = 500L
        const val CATCHUP_GAP_MILLIS = 350L
        const val QUIET_RETRY_WINDOW_MILLIS = 8_000L
        val SLEEP_OPTIONS = listOf(0, 30, 60, 90, 120)
        const val GUIDE_REFRESH_MILLIS = 60_000L
        /** How long a channel plays before it counts as watched, for Recent channels. */
        const val RECENT_AFTER_MILLIS = 15_000L
        const val PROGRESS_SAVE_MILLIS = 10_000L
        const val MIN_RESUME_MILLIS = 30_000L
        const val UP_NEXT_SECONDS = 10

        /** How long without a remote press before asking "Are you still watching?" (as Netflix does). */
        const val STILL_WATCHING_MS = 90 * 60_000L
        const val IDLE_CHECK_MILLIS = 60_000L
        private val PICTURE_SUBTITLES = setOf(MimeTypes.APPLICATION_PGS, MimeTypes.APPLICATION_VOBSUB, MimeTypes.APPLICATION_DVBSUBS)
        const val HABIT_MILLIS = 10 * 60_000L
        const val SKIP_SETTLE_MILLIS = 5_000L
        const val USER_AGENT = "Northlight/0.1 (Android TV)"
        const val TIMESHIFT_START_MILLIS = 8_000L

        /** How much longer a provider that hasn't answered yet has, when there's another copy to go to after it. */
        const val SLOW_START_MILLIS = 12_000L

        /** Further behind live than this, there's time to wait for a stream that has stopped. */
        const val BEHIND_MILLIS = 20_000L
        const val RECORDING_CHECK_MILLIS = 250L

        /** A past programme that stops with more than this still to come hasn't really finished. */
        const val REST_WORTH_MILLIS = 90_000L
        const val SHORT_ENDS = 2

        /** How long "no internet" is believed: with no network at all, and with one that Android says leads nowhere. */
        const val UNPLUGGED_WAIT_MILLIS = 10 * 60_000L
        const val NO_INTERNET_WAIT_MILLIS = 2 * 60_000L
        const val COMING_IN_MILLIS = 10_000L

        /** How far behind the newest recorded slice "live" plays, so it never runs dry. */
        const val LIVE_OFFSET_MILLIS = 6_000L
    }
}

private const val MINUTE = 60_000L

/** While [starting], the player reports a request that failed straight away rather than making it again itself. */
@OptIn(UnstableApi::class)
private class NoQuietRetries(private val starting: () -> Boolean) : androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy() {
    override fun getRetryDelayMsFor(loadErrorInfo: androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo): Long =
        if (starting() && loadErrorInfo.exception is androidx.media3.datasource.HttpDataSource.HttpDataSourceException) C.TIME_UNSET
        else super.getRetryDelayMsFor(loadErrorInfo)
}

/**
 * How much of a stream is loaded ahead (Settings › Player › Buffer). More rides out a weak connection
 * but takes longer to start; read when Skyfall opens.
 */
private fun bufferFor(context: Context): Loads {
    // How much video is held in memory at most, by the box: leaner on boxes with little memory, so a 4K
    // channel doesn't squeeze everything else (about 13 seconds of 4K, or a minute of HD, on a Chromecast).
    val bytes = if (BoxMemory.isSmall(context)) 40 * 1024 * 1024 else 96 * 1024 * 1024
    val memory = androidx.media3.exoplayer.upstream.DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE)
    return when (BufferSize.saved(context)) {
        BufferSize.LARGER -> Loads(memory, bytes, 30_000, 90_000, 2_000, 4_000, filmStartMs = null)
        BufferSize.LARGEST -> Loads(memory, bytes, 50_000, 150_000, 3_000, 6_000, filmStartMs = null)
        // Starts playing after one second of video (half for a film, or a skip in one, whose server sends it
        // faster than it plays) rather than the default two and a half.
        BufferSize.STANDARD -> Loads(memory, bytes, 15_000, 50_000, 1_000, 2_000, filmStartMs = 500)
    }
}

/** How long a stopped (buffering) picture waits before Skyfall steps in, offered in Settings › Player. */
enum class StallWait(val seconds: Int) {
    SIX(6),
    TEN(10),
    FIFTEEN(15),
    TWENTY(20);

    val millis: Long get() = seconds * 1_000L

    companion object {
        private const val PREFS = "player_stall"

        /** 15 seconds unless chosen otherwise (as before this was a setting). */
        fun saved(context: Context): StallWait =
            entries.firstOrNull { it.seconds == context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt("seconds", 15) } ?: FIFTEEN

        fun save(context: Context, wait: StallWait) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt("seconds", wait.seconds).apply()
        }
    }
}

/** The buffer sizes offered in Settings › Player. */
enum class BufferSize(val label: String, val detail: String) {
    STANDARD("Standard", "Starts quickest"),
    LARGER("Larger", "For a slower connection"),
    LARGEST("Largest", "For a weak connection; channels take a little longer to start");

    companion object {
        private const val PREFS = "player_buffer"

        fun saved(context: Context): BufferSize =
            entries.getOrNull(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt("size", 0)) ?: STANDARD

        fun save(context: Context, size: BufferSize) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt("size", size.ordinal).apply()
        }
    }
}

/** How much memory this box has, for sizing buffers and caches to suit it. */
object BoxMemory {
    @Volatile private var small: Boolean? = null

    /** A box with under 2.5 GB (a Chromecast with Google TV HD, say), or one Android calls low on memory. */
    fun isSmall(context: Context): Boolean = small ?: run {
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        val memory = android.app.ActivityManager.MemoryInfo().also(manager::getMemoryInfo)
        (manager.isLowRamDevice || memory.totalMem < 2_500L * 1024 * 1024).also { small = it }
    }
}
