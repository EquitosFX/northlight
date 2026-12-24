package app.tvplayer.ui.settings

import androidx.compose.foundation.layout.fillMaxWidth
import app.tvplayer.ui.components.ChoiceChip
import app.tvplayer.ui.components.ButtonStyle
import app.tvplayer.ui.components.AppButton
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.TextStyle
import androidx.compose.foundation.text.BasicText
import androidx.compose.ui.graphics.Brush
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.graphics.Color
import app.tvplayer.data.SubtitleLook
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.tvplayer.core.subtitles.OpenSubtitles
import app.tvplayer.data.OpenSubtitlesAccount
import app.tvplayer.data.SettingsRepository
import app.tvplayer.data.SubtitlesRepository
import app.tvplayer.ui.components.FocusSurface
import app.tvplayer.ui.components.Label
import app.tvplayer.ui.components.TvTextField
import app.tvplayer.ui.theme.AppTheme
import app.tvplayer.ui.theme.AppType
import kotlinx.coroutines.launch

/** The parts of the player's settings, each shown in its own Settings section. */
/** The pages of Settings › Player. */
internal enum class PlayerGroup(val label: String) { LIVE("Live TV"), PICTURE("Picture"), SOUND("Sound"), PLAYBACK("Playback") }

enum class PlayerPart { PLAYER, CATCHUP, SUBTITLES, SUBTITLE_KEY }

/** Settings › Player, Subtitles, TV guide (catch-up timing) and Online services (the OpenSubtitles key). */
@Composable
fun PlayerPane(
    settings: SettingsRepository,
    subtitles: SubtitlesRepository,
    /** Which parts to show: Settings puts them in different sections. */
    parts: Set<PlayerPart> = PlayerPart.entries.toSet(),
) {
    val colors = AppTheme.colors
    val scope = rememberCoroutineScope()
    val minutes by settings.timeshiftMinutes.collectAsStateWithLifecycle(initialValue = SettingsRepository.DEFAULT_TIMESHIFT_MINUTES)
    val language by settings.subtitleLanguage.collectAsStateWithLifecycle(initialValue = "en")
    val offset by settings.catchupOffsetMinutes.collectAsStateWithLifecycle(initialValue = 0)
    val backupPlayer by settings.backupPlayer.collectAsStateWithLifecycle(initialValue = true)
    val smoothResizing by settings.smoothResizing.collectAsStateWithLifecycle(initialValue = false)
    val audioDelay by settings.audioDelayMs.collectAsStateWithLifecycle(initialValue = 0)
    val matchFrameRate by settings.matchFrameRate.collectAsStateWithLifecycle(initialValue = false)
    val decodeSurround by settings.decodeSurround.collectAsStateWithLifecycle(initialValue = false)
    val askStillWatching by settings.askStillWatching.collectAsStateWithLifecycle(initialValue = true)
    val soundLanguage by settings.soundLanguage.collectAsStateWithLifecycle(initialValue = "")
    val subtitlesShown by settings.subtitlesShown.collectAsStateWithLifecycle(initialValue = "")
    val liveIdleHours by settings.liveIdleHours.collectAsStateWithLifecycle(initialValue = SettingsRepository.DEFAULT_LIVE_IDLE_HOURS)
    val look by settings.subtitleLook.collectAsStateWithLifecycle(initialValue = SubtitleLook())
    fun setLook(change: SubtitleLook) {
        scope.launch { settings.setSubtitleLook(change) }
    }
    val saved by settings.openSubtitles.collectAsStateWithLifecycle(initialValue = OpenSubtitlesAccount("", "", ""))
    var key by remember(saved) { mutableStateOf(saved.apiKey) }
    var user by remember(saved) { mutableStateOf(saved.username) }
    var password by remember(saved) { mutableStateOf(saved.password) }
    var status by remember { mutableStateOf<String?>(null) }
    var shownGroup by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(PlayerGroup.LIVE) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 6.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (PlayerPart.PLAYER in parts) {
            val context = androidx.compose.ui.platform.LocalContext.current
            // Four short pages rather than one very long one; moving along the names shows each.
            androidx.compose.foundation.layout.Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (group in PlayerGroup.entries) {
                    ChoiceChip(
                        label = group.label,
                        selected = shownGroup == group,
                        modifier = Modifier.onFocusChanged { if (it.hasFocus) shownGroup = group },
                    ) { shownGroup = group }
                }
            }
            if (shownGroup == PlayerGroup.LIVE) {
            Label(text = "Pause and rewind live TV", style = AppType.titleLarge)
            Label(
                text = "Keeps the channel you're watching on this TV box's storage, so you can pause, rewind and catch up to live. " +
                    "It uses at most half the free space, and is cleared when you change channel.",
                style = AppType.body,
                color = colors.textDim,
                maxLines = 3,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(0 to "Off", 15 to "15 min", 30 to "30 min", 60 to "1 hour", 120 to "2 hours").forEach { (value, label) ->
                    ChoiceChip(label = label, selected = minutes == value) { scope.launch { settings.setTimeshiftMinutes(value) } }
                }
            }

            Label(text = "Still watching? (live TV)", style = AppType.titleLarge, modifier = Modifier.padding(top = 14.dp))
            Label(
                text = "When a channel has been on for hours without a press of the remote, stop it and ask, so a box left on " +
                    "with the TV switched off doesn't stream all night. OK carries on.",
                style = AppType.body,
                color = colors.textDim,
                maxLines = 3,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(2 to "After 2 hours", 4 to "After 4 hours", 6 to "After 6 hours", 0 to "Never").forEach { (hours, label) ->
                    ChoiceChip(label = label, selected = liveIdleHours == hours) { scope.launch { settings.setLiveIdleHours(hours) } }
                }
            }
            }
            if (shownGroup == PlayerGroup.PICTURE) {
            Label(text = "Picture", style = AppType.titleLarge, modifier = Modifier.padding(top = 14.dp))
            Label(
                text = "If the screen flashes black when the picture shrinks, grows or slides (often with 4K channels), " +
                    "try Smooth resizing. It draws the video as part of the screen: no flashes, but no HDR, and more work for the box.",
                style = AppType.body,
                color = colors.textDim,
                maxLines = 3,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ChoiceChip(label = "Standard", selected = !smoothResizing) { scope.launch { settings.setSmoothResizing(false) } }
                ChoiceChip(label = "Smooth resizing", selected = smoothResizing) { scope.launch { settings.setSmoothResizing(true) } }
            }

            Label(text = "Match frame rate", style = AppType.titleLarge, modifier = Modifier.padding(top = 14.dp))
            Label(
                text = "Switches the TV to 50 Hz for UK channels (and 24 Hz for films) while watching, for smooth movement. " +
                    "Most noticeable on Google TV, which runs at 60 Hz. The screen may go dark for a second as it switches.",
                style = AppType.body,
                color = colors.textDim,
                maxLines = 3,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ChoiceChip(label = "On", selected = matchFrameRate) { scope.launch { settings.setMatchFrameRate(true) } }
                ChoiceChip(label = "Off", selected = !matchFrameRate) { scope.launch { settings.setMatchFrameRate(false) } }
            }
            }
            if (shownGroup == PlayerGroup.SOUND) {
            Label(text = "Surround sound", style = AppType.titleLarge, modifier = Modifier.padding(top = 14.dp))
            Label(
                text = "Dolby and DTS sound is normally sent to your TV or soundbar to decode. Some soundbars pop or crackle " +
                    "while paused that way; letting this box decode it stops that, but a soundbar on the TV's ARC port then " +
                    "usually gets stereo rather than surround. Applies from the next thing you play.",
                style = AppType.body,
                color = colors.textDim,
                maxLines = 4,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ChoiceChip(label = "TV or soundbar decodes it", selected = !decodeSurround) { scope.launch { settings.setDecodeSurround(false) } }
                ChoiceChip(label = "This box decodes it", selected = decodeSurround) { scope.launch { settings.setDecodeSurround(true) } }
            }

            Label(text = "Sound language", style = AppType.titleLarge, modifier = Modifier.padding(top = 14.dp))
            Label(
                text = "Where a film, episode or channel has its sound in more than one language, play it in this one. " +
                    "A language you pick in the player (OK › Audio) for one title still wins for that title.",
                style = AppType.body,
                color = colors.textDim,
                maxLines = 3,
            )
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item { ChoiceChip(label = "As the stream sets", selected = soundLanguage.isEmpty()) { scope.launch { settings.setSoundLanguage("") } } }
                items(SettingsRepository.LANGUAGES) { (code, name) ->
                    ChoiceChip(label = name, selected = soundLanguage == code) { scope.launch { settings.setSoundLanguage(code) } }
                }
            }

            Label(text = "Sound in sync", style = AppType.titleLarge, modifier = Modifier.padding(top = 14.dp))
            Label(
                text = "If voices don't match lips (common with soundbars and some TVs), move the sound. " +
                    "This is the usual setting; in the player (OK › Audio) it can be set for one channel or film.",
                style = AppType.body,
                color = colors.textDim,
                maxLines = 2,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                AppButton("Earlier") { scope.launch { settings.setAudioDelayMs(audioDelay - 50) } }
                androidx.compose.foundation.layout.Box(modifier = Modifier.width(150.dp), contentAlignment = Alignment.Center) {
                    Label(
                        text = when {
                            audioDelay == 0 -> "In step"
                            audioDelay > 0 -> "$audioDelay ms later"
                            else -> "${-audioDelay} ms earlier"
                        },
                        style = AppType.title,
                        color = if (audioDelay == 0) colors.text else colors.accent,
                    )
                }
                AppButton("Later") { scope.launch { settings.setAudioDelayMs(audioDelay + 50) } }
                if (audioDelay != 0) AppButton("Reset") { scope.launch { settings.setAudioDelayMs(0) } }
            }
            }
            if (shownGroup == PlayerGroup.PLAYBACK) {
            Label(text = "Backup player", style = AppType.titleLarge, modifier = Modifier.padding(top = 14.dp))
            Label(
                text = "When a channel or film won't play, Skyfall tries it again with a second player (VLC's engine), " +
                    "which copes with more unusual streams.",
                style = AppType.body,
                color = colors.textDim,
                maxLines = 2,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ChoiceChip(label = "Use when needed", selected = backupPlayer) { scope.launch { settings.setBackupPlayer(true) } }
                ChoiceChip(label = "Off", selected = !backupPlayer) { scope.launch { settings.setBackupPlayer(false) } }
            }

            Label(text = "Buffer", style = AppType.titleLarge, modifier = Modifier.padding(top = 14.dp))
            var buffer by remember { mutableStateOf(app.tvplayer.player.BufferSize.saved(context)) }
            val bufferChanged = remember { mutableStateOf(false) }
            Label(
                text = "How much of a channel or film is loaded ahead. More rides out a slow or patchy connection, " +
                    "but channels take longer to start. " + buffer.detail + "." +
                    if (bufferChanged.value) " Takes effect the next time Skyfall opens." else "",
                style = AppType.body,
                color = colors.textDim,
                maxLines = 3,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (size in app.tvplayer.player.BufferSize.entries) {
                    ChoiceChip(label = size.label, selected = buffer == size) {
                        app.tvplayer.player.BufferSize.save(context, size)
                        buffer = size
                        bufferChanged.value = true
                    }
                }
            }

            Label(text = "When the picture stops", style = AppType.titleLarge, modifier = Modifier.padding(top = 14.dp))
            var stall by remember { mutableStateOf(app.tvplayer.player.StallWait.saved(context)) }
            Label(
                text = "How long a stopped picture waits before Skyfall reconnects, then tries the channel's other copies. " +
                    "Shorter gets going again sooner; longer rides out short breaks in the stream.",
                style = AppType.body,
                color = colors.textDim,
                maxLines = 2,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (wait in app.tvplayer.player.StallWait.entries) {
                    ChoiceChip(label = "${wait.seconds} seconds", selected = stall == wait) {
                        app.tvplayer.player.StallWait.save(context, wait)
                        stall = wait
                    }
                }
            }

            Label(text = "Still watching? (series)", style = AppType.titleLarge, modifier = Modifier.padding(top = 14.dp))
            Label(
                text = "When episodes have played one after another for 90 minutes without a press of the remote, pause and " +
                    "ask before playing the next, so a series doesn't run all night if you've dozed off.",
                style = AppType.body,
                color = colors.textDim,
                maxLines = 3,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ChoiceChip(label = "Ask me", selected = askStillWatching) { scope.launch { settings.setAskStillWatching(true) } }
                ChoiceChip(label = "Keep playing", selected = !askStillWatching) { scope.launch { settings.setAskStillWatching(false) } }
            }
            }
        }

        if (PlayerPart.CATCHUP in parts) {
            Label(text = "Catch-up timing", style = AppType.titleLarge, modifier = Modifier.padding(top = 14.dp))
            Label(
                text = "If catch-up from the TV guide starts on the wrong programme, your provider's clock is out. " +
                    "Starts on the programme before? Move it later (+). The one after? Move it earlier (−).",
                style = AppType.body,
                color = colors.textDim,
                maxLines = 3,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                AppButton("− 30 min") { scope.launch { settings.setCatchupOffsetMinutes(offset - 30) } }
                androidx.compose.foundation.layout.Box(modifier = Modifier.width(150.dp), contentAlignment = Alignment.Center) {
                    Label(text = offsetText(offset), style = AppType.title, color = if (offset == 0) colors.text else colors.accent)
                }
                AppButton("+ 30 min") { scope.launch { settings.setCatchupOffsetMinutes(offset + 30) } }
                if (offset != 0) AppButton("Reset") { scope.launch { settings.setCatchupOffsetMinutes(0) } }
            }
        }

        if (PlayerPart.SUBTITLES in parts) {
            Label(text = "Subtitles on by themselves", style = AppType.titleLarge)
            Label(
                text = "Turn subtitles on automatically whenever there are some in this language. Turning them off in the " +
                    "player (OK › Subtitles) is remembered for that film, series or channel.",
                style = AppType.body,
                color = colors.textDim,
                maxLines = 3,
            )
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item { ChoiceChip(label = "Off", selected = subtitlesShown.isEmpty()) { scope.launch { settings.setSubtitlesShown("") } } }
                items(SettingsRepository.LANGUAGES) { (code, name) ->
                    ChoiceChip(label = name, selected = subtitlesShown == code) { scope.launch { settings.setSubtitlesShown(code) } }
                }
            }

            Label(text = "How subtitles look", style = AppType.titleLarge, modifier = Modifier.padding(top = 14.dp))
            Label(
                text = "Live channels show the subtitles they send. For films and series, Skyfall can also find subtitles on " +
                    "OpenSubtitles once its key is added in Settings › Online services. Choose how they look here.",
                style = AppType.body,
                color = colors.textDim,
                maxLines = 4,
            )
            SubtitlePreview(look)
            Label(text = "Style", style = AppType.caption, color = colors.textDim)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item { ChoiceChip(label = "Netflix style", selected = look == SubtitleLook.NETFLIX) { setLook(SubtitleLook.NETFLIX) } }
                items(listOf("netflix" to "Soft shadow", "box" to "Dark box", "shadow" to "Drop shadow", "outline" to "Outline", "plain" to "Plain")) { (key, label) ->
                    ChoiceChip(label = label, selected = look.style == key && look != SubtitleLook.NETFLIX) { setLook(look.copy(style = key)) }
                }
            }
            Label(text = "Font", style = AppType.caption, color = colors.textDim)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(SubtitleLook.FONTS) { (key, label) ->
                    ChoiceChip(label = label, selected = look.font == key) { setLook(look.copy(font = key)) }
                }
            }
            Label(text = "Size and colour", style = AppType.caption, color = colors.textDim)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(listOf(75 to "Small", 90 to "Medium-small", 100 to "Medium", 115 to "Medium-large", 130 to "Large", 150 to "Extra large")) { (size, label) ->
                    ChoiceChip(label = label, selected = look.size == size) { setLook(look.copy(size = size)) }
                }
                items(listOf("white" to "White", "grey" to "Soft white", "yellow" to "Yellow")) { (key, label) ->
                    ChoiceChip(label = label, selected = look.colour == key) { setLook(look.copy(colour = key)) }
                }
            }
            Label(text = "Shadow or outline strength, box darkness and height on screen", style = AppType.caption, color = colors.textDim)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(listOf(1 to "Soft edge", 2 to "Normal edge", 3 to "Strong edge")) { (edge, label) ->
                    ChoiceChip(label = label, selected = look.edge == edge) { setLook(look.copy(edge = edge)) }
                }
                items(listOf(40 to "Light box", 60 to "Box", 80 to "Dark box", 100 to "Solid box")) { (opacity, label) ->
                    ChoiceChip(label = label, selected = look.style == "box" && look.boxOpacity == opacity) { setLook(look.copy(style = "box", boxOpacity = opacity)) }
                }
                items(listOf(0 to "Low", 1 to "Normal height", 2 to "Higher", 3 to "Highest")) { (lift, label) ->
                    ChoiceChip(label = label, selected = look.lift == lift) { setLook(look.copy(lift = lift)) }
                }
            }
            Label(text = "Language", style = AppType.caption, color = colors.textDim)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(OpenSubtitles.LANGUAGES) { (code, name) ->
                    ChoiceChip(label = name, selected = language == code) { scope.launch { settings.setSubtitleLanguage(code) } }
                }
            }
        }

        if (PlayerPart.SUBTITLE_KEY in parts) {
            Label(text = "OpenSubtitles", style = AppType.titleLarge, modifier = Modifier.padding(top = 14.dp))
            Label(
                text = "Subtitles for films and series. Get a free API key at opensubtitles.com › Profile › API consumers. " +
                    "Signing in with a free account raises the daily download limit.",
                style = AppType.body,
                color = colors.textDim,
                maxLines = 3,
            )
            TvTextField(
                value = key,
                onValueChange = { key = it },
                label = "OpenSubtitles API key",
                placeholder = "Press OK to type or paste",
                modifier = Modifier.width(460.dp),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TvTextField(
                    value = user,
                    onValueChange = { user = it },
                    label = "Username (optional)",
                    modifier = Modifier.width(224.dp),
                )
                TvTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = "Password (optional)",
                    isPassword = true,
                    modifier = Modifier.width(224.dp),
                )
            }
            status?.let { Label(text = it, style = AppType.body, color = colors.accent, maxLines = 2) }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(bottom = 24.dp)) {
                AppButton("Save and check", style = ButtonStyle.PRIMARY) {
                    status = "Checking…"
                    scope.launch {
                        settings.setOpenSubtitles(OpenSubtitlesAccount(key, user, password))
                        status = if (key.isBlank()) "Saved. Subtitles from OpenSubtitles are off until a key is added." else subtitles.check()
                    }
                }
                if (saved.apiKey.isNotEmpty()) {
                    AppButton("Remove") {
                        scope.launch {
                            settings.setOpenSubtitles(OpenSubtitlesAccount("", "", ""))
                            status = "Removed."
                        }
                    }
                }
            }
        }

    }
}

/** "No change", "1 h 30 min later", "30 min earlier". */
private fun offsetText(minutes: Int): String {
    if (minutes == 0) return "No change"
    val m = kotlin.math.abs(minutes)
    val text = listOfNotNull((m / 60).takeIf { it > 0 }?.let { "$it h" }, (m % 60).takeIf { it > 0 }?.let { "$it min" }).joinToString(" ")
    return if (minutes > 0) "$text later" else "$text earlier"
}

/** A sample subtitle in the chosen look, drawn exactly as in the player, over a stand-in picture. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun SubtitlePreview(look: SubtitleLook) {
    val sample = remember {
        listOf(androidx.media3.common.text.Cue.Builder().setText("I'll be home before the snow comes in.\nKeep the fire going.").build())
    }
    Box(
        modifier = Modifier
            .width(448.dp)
            .height(252.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(Brush.verticalGradient(listOf(Color(0xFF8BA3BF), Color(0xFF4A5A73), Color(0xFF1E2533)))),
    ) {
        app.tvplayer.player.SubtitleOverlay(cues = sample, look = look)
    }
}
