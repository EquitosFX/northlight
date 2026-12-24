package app.tvplayer.ui.settings

import app.tvplayer.ui.components.ButtonStyle
import app.tvplayer.ui.components.AppButton
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.tvplayer.data.ImportState
import app.tvplayer.data.PlaylistRepository
import app.tvplayer.data.db.PlaylistEntity
import app.tvplayer.ui.components.FocusSurface
import app.tvplayer.ui.components.Label
import app.tvplayer.ui.components.TvTextField
import app.tvplayer.ui.components.clockTime
import app.tvplayer.ui.theme.AppTheme
import app.tvplayer.ui.theme.AppType
import java.net.URI
import java.text.NumberFormat

private enum class AddMode { XTREAM, M3U }

/** A playlist's details as typed: kept until they've worked, so a wrong letter never means typing it all again. */
private data class Draft(
    val mode: AddMode,
    val name: String = "",
    val address: String = "",
    val username: String = "",
    val password: String = "",
    /** The playlist being changed, or null for a new one. */
    val editing: Long? = null,
)

private fun count(value: Int): String = NumberFormat.getIntegerInstance().format(value)

/** Settings › Playlists: the sources already added, and the forms for adding another. */
@Composable
fun PlaylistsPane(
    repo: PlaylistRepository,
    /** Once a playlist is ready: straight to watching, rather than leaving the viewer in Settings. */
    onWatch: (() -> Unit)? = null,
    onGuide: (() -> Unit)? = null,
    /** For keys sent from the phone's page. */
    settings: app.tvplayer.data.SettingsRepository? = null,
    updates: app.tvplayer.data.UpdateRepository? = null,
) {
    val colors = AppTheme.colors
    val playlists by repo.playlists.collectAsStateWithLifecycle(initialValue = emptyList())
    val importState by repo.importState.collectAsStateWithLifecycle()
    var byPhone by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf<Draft?>(null) }
    var sent by remember { mutableStateOf<Draft?>(null) }
    // Closing a form or the phone's page: the highlight goes to the buttons it was opened from.
    val holdFocus = app.tvplayer.ui.components.LocalHoldFocus.current
    val addFocus = remember { FocusRequester() }
    var closed by remember { mutableStateOf(0) }
    LaunchedEffect(closed) {
        if (closed == 0) return@LaunchedEffect
        androidx.compose.runtime.withFrameNanos { }
        runCatching { addFocus.requestFocus() }
    }
    fun closing() {
        holdFocus()
        closed++
    }
    var failure by remember { mutableStateOf<String?>(null) }
    // Didn't work: the form comes back as it was typed, saying why.
    LaunchedEffect(importState) {
        when (val now = importState) {
            is ImportState.Failed -> sent?.let { draft ->
                failure = now.message
                adding = draft
                sent = null
            }
            is ImportState.Done -> {
                sent = null
                if (byPhone) closing()
                byPhone = false
            }
            else -> Unit
        }
    }

    if (byPhone) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            PhoneAdd(phone = rememberPhoneSetup(repo, settings, updates), onCancel = { closing(); byPhone = false })
            StatusLine(importState, null, null)
        }
        return
    }

    val draft = adding
    if (draft != null) {
        val mode = draft.mode
        AddForm(
            draft = draft,
            failure = failure,
            onCancel = {
                closing()
                adding = null
                failure = null
            },
            onSubmit = { name, address, username, password ->
                sent = draft.copy(name = name, address = address, username = username, password = password)
                failure = null
                closing()
                if (draft.editing != null) {
                    repo.edit(draft.editing, name, address, username, password)
                } else if (mode == AddMode.XTREAM) {
                    repo.addXtream(name, address, username, password)
                } else {
                    repo.addM3u(name, address)
                }
                adding = null
            },
        )
        return
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 6.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        StatusLine(importState, onWatch, onGuide)

        if (playlists.isEmpty()) {
            Label(
                text = "No playlists yet. Add one to bring in your channels.",
                style = AppType.body,
                color = colors.textDim,
            )
        }
        val busy = importState is ImportState.Working
        playlists.forEach { playlist ->
            // The account's end date and streams in use, asked of the provider when the pane opens.
            val subscription by androidx.compose.runtime.produceState<PlaylistRepository.Subscription?>(null, playlist.id) {
                value = repo.subscription(playlist)
            }
            PlaylistRow(
                playlist = playlist,
                subscription = subscription,
                busy = busy,
                onRefresh = { repo.refresh(playlist.id) },
                onEdit = {
                    repo.acknowledge()
                    adding = Draft(
                        mode = if (playlist.type == PlaylistEntity.TYPE_XTREAM) AddMode.XTREAM else AddMode.M3U,
                        name = playlist.name, address = playlist.address,
                        username = playlist.username.orEmpty(), password = playlist.password.orEmpty(),
                        editing = playlist.id,
                    )
                },
                onRemove = { repo.remove(playlist.id) },
            )
        }

        Row(
            modifier = Modifier.padding(top = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            AppButton(text = "Add Xtream Codes account", modifier = Modifier.focusRequester(addFocus)) {
                repo.acknowledge()
                adding = Draft(AddMode.XTREAM)
            }
            AppButton(text = "Add M3U link") {
                repo.acknowledge()
                adding = Draft(AddMode.M3U)
            }
            AppButton(text = "Add from your phone") {
                repo.acknowledge()
                byPhone = true
            }
        }
    }
}

@Composable
private fun StatusLine(state: ImportState, onWatch: (() -> Unit)?, onGuide: (() -> Unit)?) {
    val colors = AppTheme.colors
    when (state) {
        ImportState.Idle -> Unit
        is ImportState.Working -> {
            val name = if (state.playlistName.isEmpty()) "" else "${state.playlistName}: "
            Label(
                text = "$name${state.step}… ${count(state.count)} items so far",
                style = AppType.body,
                color = colors.accent,
            )
        }
        is ImportState.Done -> {
            Label(
                text = "${state.playlistName} is ready: ${count(state.live)} live channels, " +
                    "${count(state.movies)} films, ${count(state.series)} series, " +
                    "${count(state.programmes)} programmes in the TV guide",
                style = AppType.body,
                color = colors.accent,
                maxLines = 2,
            )
            val note = state.guideNote
            if (note != null) Label(text = note, style = AppType.body, color = colors.textDim, maxLines = 2)
            // The next step, right there.
            if (onWatch != null || onGuide != null) {
                androidx.compose.foundation.layout.Row(
                    horizontalArrangement = Arrangement.spacedBy(app.tvplayer.ui.components.Dimens.gap),
                    modifier = Modifier.padding(top = 4.dp),
                ) {
                    if (state.live > 0) onWatch?.let { AppButton(text = "Watch live TV", style = ButtonStyle.PRIMARY, onClick = it) }
                    if (state.live > 0) onGuide?.let { AppButton(text = "Open the TV guide", onClick = it) }
                }
            }
        }
        is ImportState.Failed -> Label(text = state.message, style = AppType.body, color = colors.live, maxLines = 3)
    }
}

@Composable
private fun PlaylistRow(
    playlist: PlaylistEntity,
    subscription: PlaylistRepository.Subscription? = null,
    busy: Boolean,
    onRefresh: () -> Unit,
    onEdit: () -> Unit,
    onRemove: () -> Unit,
) {
    val colors = AppTheme.colors
    val shape = RoundedCornerShape(10.dp)
    var confirming by remember(playlist.id) { mutableStateOf(false) }

    val kind = if (playlist.type == PlaylistEntity.TYPE_XTREAM) "Xtream Codes" else "M3U link"
    val host = try {
        URI(playlist.address).host ?: playlist.address
    } catch (e: Exception) {
        playlist.address
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.glass)
            .border(width = 1.dp, color = colors.glassBorder, shape = shape)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Label(text = playlist.name, style = AppType.title)
            Label(text = "$kind · $host", style = AppType.caption, color = colors.textDim)
            Label(
                text = "${count(playlist.liveCount)} live · ${count(playlist.movieCount)} films · " +
                    "${count(playlist.seriesCount)} series",
                style = AppType.caption,
                color = colors.textDim,
            )
            val guideUpdated = playlist.guideRefreshedAt
            Label(
                text = if (guideUpdated == null) {
                    "TV guide: not loaded"
                } else {
                    "TV guide: ${count(playlist.programmeCount)} programmes · updated " +
                        listOfNotNull(app.tvplayer.ui.guide.relativeDay(guideUpdated), clockTime(guideUpdated)).joinToString(" ")
                },
                style = AppType.caption,
                color = colors.textDim,
            )
            if (subscription != null) {
                val text = subscriptionText(subscription)
                val soon = subscription.endsAt?.let { it - System.currentTimeMillis() < SUBSCRIPTION_WARN_MILLIS } == true
                Label(text = text, style = AppType.caption, color = if (soon) colors.accent else colors.textDim, maxLines = 2)
            }
        }
        if (!busy) {
            AppButton(text = "Refresh", onClick = onRefresh)
            AppButton(text = "Edit", onClick = onEdit)
            // Moving off it (or leaving it a while) puts it back: it never waits, armed, for a later press.
            LaunchedEffect(confirming) {
                if (confirming) {
                    kotlinx.coroutines.delay(8_000)
                    confirming = false
                }
            }
            AppButton(
                text = if (confirming) "Confirm remove" else "Remove",
                modifier = Modifier.onFocusChanged { if (!it.hasFocus) confirming = false },
            ) {
                if (confirming) onRemove() else confirming = true
            }
        }
    }
}

@Composable
private fun AddForm(
    draft: Draft,
    /** Why these details didn't work last time. */
    failure: String?,
    onCancel: () -> Unit,
    onSubmit: (name: String, address: String, username: String, password: String) -> Unit,
) {
    val colors = AppTheme.colors
    val mode = draft.mode
    var name by rememberSaveable { mutableStateOf(draft.name) }
    var address by rememberSaveable { mutableStateOf(draft.address) }
    var username by rememberSaveable { mutableStateOf(draft.username) }
    var password by rememberSaveable { mutableStateOf(draft.password) }
    var problem by remember { mutableStateOf(failure) }

    val firstFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { firstFocus.requestFocus() } }
    BackHandler { onCancel() }

    val isXtream = mode == AddMode.XTREAM
    val fieldWidth = Modifier.width(430.dp)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 6.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Label(text = if (draft.editing != null) "Change ${draft.name}" else if (isXtream) "Add Xtream Codes account" else "Add M3U link", style = AppType.titleLarge)

        TvTextField(
            value = address,
            onValueChange = { address = it },
            label = if (isXtream) "Server address" else "Playlist link",
            placeholder = if (isXtream) "http://example.com:8080" else "http://example.com/playlist.m3u",
            keyboardType = KeyboardType.Uri,
            modifier = fieldWidth.focusRequester(firstFocus),
        )
        if (isXtream) {
            TvTextField(
                value = username,
                onValueChange = { username = it },
                label = "Username",
                modifier = fieldWidth,
            )
            TvTextField(
                value = password,
                onValueChange = { password = it },
                label = "Password",
                isPassword = true,
                keyboardType = KeyboardType.Password,
                modifier = fieldWidth,
            )
        }
        TvTextField(
            value = name,
            onValueChange = { name = it },
            label = "Name (optional)",
            placeholder = "Shown in your playlist list",
            modifier = fieldWidth,
        )

        val message = problem
        if (message != null) {
            Label(text = message, style = AppType.body, color = colors.live, maxLines = 3)
        }

        Row(
            modifier = Modifier.padding(top = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            AppButton(text = if (draft.editing != null) "Save" else "Connect", style = ButtonStyle.PRIMARY) {
                problem = when {
                    address.isBlank() -> if (isXtream) "Enter the server address." else "Enter the playlist link."
                    isXtream && (username.isBlank() || password.isBlank()) -> "Enter the username and password."
                    else -> null
                }
                if (problem == null) onSubmit(name, address, username, password)
            }
            AppButton(text = "Cancel", onClick = onCancel)
        }
    }
}

/** How soon before an account ends Skyfall starts to say so. */
const val SUBSCRIPTION_WARN_MILLIS = 7L * 24 * 60 * 60 * 1000

/** "Subscription ends Tue 3 Mar 2027 (in 105 days) · 1 of 2 streams in use". */
fun subscriptionText(subscription: PlaylistRepository.Subscription): String {
    val parts = ArrayList<String>()
    val ends = subscription.endsAt
    parts += when {
        ends == null -> "Subscription: no end date given"
        else -> {
            val date = java.time.Instant.ofEpochMilli(ends).atZone(java.time.ZoneId.systemDefault())
                .format(java.time.format.DateTimeFormatter.ofPattern("EEE d MMM yyyy", java.util.Locale.UK))
            val days = Math.floorDiv(ends - System.currentTimeMillis(), 24L * 60 * 60 * 1000)
            when {
                days < 0 -> "Subscription ended $date"
                days == 0L -> "Subscription ends today ($date)"
                days == 1L -> "Subscription ends tomorrow ($date)"
                else -> "Subscription ends $date (in $days days)"
            }
        }
    }
    if (subscription.trial) parts += "trial"
    val max = subscription.maxConnections
    if (max != null && max > 0) {
        parts += "${subscription.activeConnections ?: 0} of $max ${if (max == 1) "stream" else "streams"} in use"
    }
    subscription.status?.takeIf { !it.equals("Active", ignoreCase = true) }?.let { parts += it }
    return parts.joinToString(" · ")
}
