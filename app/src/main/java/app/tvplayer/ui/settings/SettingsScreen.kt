package app.tvplayer.ui.settings

import androidx.compose.ui.focus.focusProperties
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.size
import kotlinx.coroutines.launch
import app.tvplayer.ui.components.entersAt
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.ScrollState
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.focus.onFocusChanged
import app.tvplayer.data.ChannelCheckRepository
import app.tvplayer.data.ChannelsRepository
import app.tvplayer.data.BackupRepository
import app.tvplayer.data.SubtitlesRepository
import app.tvplayer.data.UpdateRepository
import app.tvplayer.ui.components.EntryPoint
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import app.tvplayer.data.MetadataRepository
import app.tvplayer.data.PlaylistRepository
import app.tvplayer.data.SettingsRepository
import app.tvplayer.ui.components.FocusSurface
import app.tvplayer.ui.components.Label
import app.tvplayer.ui.components.LocalAutoFocus
import app.tvplayer.ui.theme.AppTheme
import app.tvplayer.ui.theme.AppType
import app.tvplayer.ui.theme.ThemeId

enum class SettingsSection(val label: String) {
    PLAYLISTS("Playlists"),
    GUIDE("TV guide"),
    PLAYER("Player"),
    SUBTITLES("Subtitles"),
    ONLINE("Online services"),
    APPEARANCE("Appearance"),
    BACKUP("Backup and restore"),
    UPDATES("Updates and diagnostics"),
}

/** Settings: a list of sections on the left, the chosen section on the right. */
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
fun SettingsScreen(
    /** The section to open on (Updates, when an update was chosen from the offer on opening). */
    startSection: SettingsSection? = null,
    /** Straight into the section's first button, rather than its name in the list. */
    startInside: Boolean = false,
    themeId: ThemeId,
    onThemeChange: (ThemeId) -> Unit,
    playlists: PlaylistRepository,
    settings: SettingsRepository,
    metadata: MetadataRepository,
    updates: UpdateRepository,
    subtitles: SubtitlesRepository,
    backup: BackupRepository? = null,
    /** Setting this box up from another one. */
    boxCopy: app.tvplayer.data.BoxCopy? = null,
    /** Keeping favourites, My list and Continue watching the same on the viewer's other boxes. */
    sync: app.tvplayer.data.SyncRepository? = null,
    channels: ChannelsRepository? = null,
    check: ChannelCheckRepository? = null,
    /** After adding a playlist: start live TV, or open the guide. */
    onWatch: (() -> Unit)? = null,
    onGuide: (() -> Unit)? = null,
    /** The speed test in Updates and diagnostics. */
    speedTest: app.tvplayer.ui.SpeedTest? = null,
    onRunSpeedTest: (() -> Unit)? = null,
) {
    val colors = AppTheme.colors
    var section by rememberSaveable { mutableStateOf(startSection ?: SettingsSection.PLAYLISTS) }
    // The name highlighted. Its page follows at once, or once it's stopped at when the names are being
    // passed quickly (as the side menu does).
    var named by remember { mutableStateOf(section) }
    val moves = remember { app.tvplayer.ui.components.QuickMoves() }
    LaunchedEffect(named) {
        if (named == section) return@LaunchedEffect
        moves.stopped()
        section = named
    }
    val firstFocus = remember { FocusRequester() }
    EntryPoint(firstFocus)
    val autoFocus = LocalAutoFocus.current
    val insideFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        if (startInside) androidx.compose.runtime.withFrameNanos { }
        if (startInside && runCatching { insideFocus.requestFocus() }.isSuccess) return@LaunchedEffect
        if (autoFocus()) runCatching { firstFocus.requestFocus() }
    }

    Row(
        modifier = Modifier
            .fillMaxSize()
            .padding(start = 48.dp, end = 48.dp, top = 8.dp, bottom = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        // Left from a section always comes back to that section's name, not whichever name is level with
        // the button (which would open another section).
        val sectionEntry = remember { app.tvplayer.ui.components.EntryFocus() }
        app.tvplayer.ui.components.EntryPoint(firstFocus, sectionEntry)
        val enterScope = androidx.compose.runtime.rememberCoroutineScope()
        Column(
            modifier = Modifier.width(214.dp).entersAt(sectionEntry).onPreviewKeyEvent { event ->
                moves.key(event)
                // Right before the name's page has been put up: that first, then into it.
                if (event.type != KeyEventType.KeyDown || event.key != Key.DirectionRight || named == section) return@onPreviewKeyEvent false
                section = named
                enterScope.launch {
                    androidx.compose.runtime.withFrameNanos { }
                    androidx.compose.runtime.withFrameNanos { }
                    runCatching { insideFocus.requestFocus() }
                }
                true
            },
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Label(
                text = "Settings",
                style = AppType.pageTitle,
                modifier = Modifier.padding(start = 12.dp, bottom = 8.dp),
            )
            SettingsSection.entries.forEach { item ->
                val current = item == named
                FocusSurface(
                    onClick = {
                        named = item
                        section = item
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(36.dp)
                        // Like the side menu: moving onto a section shows it straight away.
                        .onFocusChanged {
                            if (it.isFocused) {
                                named = item
                                if (!moves.passing) section = item
                            }
                        }
                        .then(if (current) Modifier.focusRequester(firstFocus) else Modifier),
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(app.tvplayer.ui.components.Dimens.cardCorner),
                    container = if (current) colors.glassStrong else Color.Transparent,
                    focusedContainer = colors.accent,
                    outlined = false,
                    focusScale = 1.02f,
                ) { focused ->
                    Label(
                        text = item.label,
                        style = AppType.title,
                        color = if (focused) colors.onAccent else colors.text,
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .padding(horizontal = 12.dp),
                    )
                }
            }
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight(),
        ) {
            // Each section scrolls as one page, with its name at the top. Right from the section names
            // always lands on the page's first control (not whichever is level with the name), by way of
            // an invisible spot at the top that passes focus straight on.
            val pageTop = remember { FocusRequester() }
            val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
            val pageScope = androidx.compose.runtime.rememberCoroutineScope()
            app.tvplayer.ui.components.PageColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .focusProperties { enter = { pageTop } }
                    .focusGroup()
                    // (Each section from its top, however far down the one before was scrolled.)
                    .verticalScroll(remember(section) { ScrollState(0) }),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(1.dp)
                        .focusRequester(pageTop)
                        .focusRequester(insideFocus)
                        .onFocusChanged { state ->
                            if (state.isFocused) pageScope.launch { focusManager.moveFocus(androidx.compose.ui.focus.FocusDirection.Next) }
                        }
                        .focusable(),
                )
                Label(text = section.label, style = AppType.headline, modifier = Modifier.padding(start = 6.dp))
                when (section) {
                    SettingsSection.PLAYLISTS -> {
                        PlaylistsPane(repo = playlists, onWatch = onWatch, onGuide = onGuide, settings = settings, updates = updates)
                        ProvidersPart(settings = settings, playlists = playlists)
                        if (channels != null && check != null) {
                            MaintenancePane(settings, channels, check, playlists, refresh = true, channelCheck = false, speed = false)
                        }
                    }
                    SettingsSection.GUIDE -> {
                        AppearancePane(themeId = themeId, onThemeChange = onThemeChange, settings = settings, themes = false, guide = true)
                        PlayerPane(settings = settings, subtitles = subtitles, parts = setOf(PlayerPart.CATCHUP))
                        if (channels != null) FavouritesPane(channels)
                        if (channels != null && check != null) {
                            MaintenancePane(settings, channels, check, playlists, refresh = false, channelCheck = true, speed = false)
                        }
                    }
                    SettingsSection.PLAYER -> PlayerPane(settings = settings, subtitles = subtitles, parts = setOf(PlayerPart.PLAYER))
                    SettingsSection.SUBTITLES -> PlayerPane(settings = settings, subtitles = subtitles, parts = setOf(PlayerPart.SUBTITLES))
                    SettingsSection.ONLINE -> {
                        // Long keys are no fun with a remote: the phone's page takes them all.
                        var keysByPhone by remember { mutableStateOf(false) }
                        val keysButton = remember { FocusRequester() }
                        var keysClosed by remember { mutableStateOf(0) }
                        val holdFocus = app.tvplayer.ui.components.LocalHoldFocus.current
                        LaunchedEffect(keysClosed) {
                            if (keysClosed == 0) return@LaunchedEffect
                            androidx.compose.runtime.withFrameNanos { }
                            runCatching { keysButton.requestFocus() }
                        }
                        if (keysByPhone) {
                            PhoneAdd(phone = rememberPhoneSetup(playlists, settings, updates), onCancel = { holdFocus(); keysByPhone = false; keysClosed++ }, title = "Type the keys on your phone")
                        } else {
                            app.tvplayer.ui.components.AppButton(
                                text = "Type these on your phone",
                                modifier = Modifier.padding(horizontal = 6.dp).focusRequester(keysButton),
                            ) { keysByPhone = true }
                        }
                        TmdbPane(settings = settings, metadata = metadata)
                        PlayerPane(settings = settings, subtitles = subtitles, parts = setOf(PlayerPart.SUBTITLE_KEY))
                    }
                    SettingsSection.APPEARANCE -> AppearancePane(themeId = themeId, onThemeChange = onThemeChange, settings = settings, themes = true, guide = false)
                    SettingsSection.BACKUP -> {
                        sync?.let { SyncPane(it) }
                        backup?.let { BackupPane(it, boxCopy, syncCode = { sync?.code?.value }) }
                    }
                    SettingsSection.UPDATES -> {
                        UpdatesPane(updates = updates)
                        if (speedTest != null && onRunSpeedTest != null) SpeedTestPart(speedTest, onRunSpeedTest)
                        if (channels != null && check != null) {
                            MaintenancePane(settings, channels, check, playlists, refresh = false, channelCheck = false, speed = true)
                        }
                    }
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

/** Settings › Updates and diagnostics › Speed test: run it, and the last two results side by side. */
@Composable
private fun SpeedTestPart(test: app.tvplayer.ui.SpeedTest, onRun: () -> Unit) {
    val colors = AppTheme.colors
    Column(modifier = Modifier.padding(horizontal = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Label(text = "Speed test", style = AppType.titleLarge, modifier = Modifier.padding(top = 14.dp))
        Label(
            text = "Skyfall drives itself through the TV guide, Films, Series and three of your recent channels " +
                "(a minute or two) and notes how long each took and how smoothly it moved. Run it before and after an " +
                "update to compare. Leave the remote alone while it runs.",
            style = AppType.body,
            color = colors.textDim,
            maxLines = 4,
        )
        app.tvplayer.ui.components.AppButton(
            text = if (test.running) "Running…" else "Run speed test",
            style = app.tvplayer.ui.components.ButtonStyle.PRIMARY,
            onClick = { if (!test.running) onRun() },
        )
        Row(horizontalArrangement = Arrangement.spacedBy(24.dp), modifier = Modifier.padding(top = 4.dp)) {
            test.latest?.let { ResultColumn("Latest", it, Modifier.weight(1f)) }
            test.previous?.let { ResultColumn("Before that", it, Modifier.weight(1f)) }
        }
    }
}

@Composable
private fun ResultColumn(heading: String, text: String, modifier: Modifier) {
    val colors = AppTheme.colors
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Label(text = heading, style = AppType.label, color = colors.accent)
        // Each line can take the highlight, so Down walks through the results and the page scrolls
        // with it (the results are longer than the screen).
        text.lines().forEachIndexed { index, line ->
            app.tvplayer.ui.components.FocusSurface(
                onClick = {},
                modifier = Modifier.fillMaxWidth(),
                shape = androidx.compose.foundation.shape.RoundedCornerShape(6.dp),
                container = androidx.compose.ui.graphics.Color.Transparent,
                outlined = false,
                focusScale = 1f,
            ) {
                Label(
                    text = line,
                    style = if (index == 0) AppType.label else AppType.caption,
                    color = if (index == 0) colors.textDim else colors.text,
                    maxLines = 12,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
        }
    }
}
