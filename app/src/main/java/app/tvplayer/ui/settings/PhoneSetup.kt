package app.tvplayer.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import app.tvplayer.data.ImportState
import app.tvplayer.data.PhoneLinkServer
import app.tvplayer.data.PlaylistRepository
import app.tvplayer.data.SettingsRepository
import app.tvplayer.data.UpdateRepository
import app.tvplayer.ui.components.AppButton
import app.tvplayer.ui.components.Label
import app.tvplayer.ui.theme.AppTheme
import app.tvplayer.ui.theme.AppType
import kotlinx.coroutines.flow.first

/** The phone's set-up page while it's being offered: where it is, and what it has saved. */
class PhoneSetup {
    var address by mutableStateOf<String?>(null)
    var started by mutableStateOf(false)
    var saved by mutableStateOf<String?>(null)
}

/** An import's progress in words, marked for the phone's page ("busy", "ok" or "bad"). */
internal fun importProgress(state: ImportState): String = when (state) {
    ImportState.Idle -> ""
    is ImportState.Working -> "busy|${state.step}…" + if (state.count > 0) " ${state.count} items so far" else ""
    is ImportState.Done -> "ok|${state.playlistName} is ready on the TV: ${state.live} channels, ${state.movies} films and ${state.series} series."
    is ImportState.Failed -> "bad|${state.message}"
}

/** Runs the phone's set-up page for as long as this is on screen. */
@Composable
fun rememberPhoneSetup(playlists: PlaylistRepository, settings: SettingsRepository?, updates: UpdateRepository?): PhoneSetup {
    val scope = rememberCoroutineScope()
    val phone = remember { PhoneSetup() }
    DisposableEffect(Unit) {
        val server = PhoneLinkServer(
            scope,
            onAdd = { xtream, name, server, username, password ->
                if (xtream) playlists.addXtream(name, server, username, password) else playlists.addM3u(name, server)
            },
            onKeys = settings?.let { { keys -> saveKeys(keys, it, updates).also { said -> phone.saved = said } } },
            progress = { importProgress(playlists.importState.value) },
        )
        phone.address = server.start()
        phone.started = true
        onDispose { server.stop() }
    }
    return phone
}

private suspend fun saveKeys(keys: Map<String, String>, settings: SettingsRepository, updates: UpdateRepository?): String {
    val done = ArrayList<String>()
    keys["tmdb"]?.let { settings.setTmdbKey(it); done += "TMDB" }
    keys["omdb"]?.let { settings.setOmdbKey(it); done += "OMDb" }
    if (listOf("oskey", "osuser", "ospass").any { it in keys }) {
        val now = settings.openSubtitles.first()
        settings.setOpenSubtitles(
            now.copy(apiKey = keys["oskey"] ?: now.apiKey, username = keys["osuser"] ?: now.username, password = keys["ospass"] ?: now.password),
        )
        done += "OpenSubtitles"
    }
    if (updates != null) keys["github"]?.let { updates.token = it; done += "GitHub" }
    return "Saved on the TV: " + done.joinToString(", ") + "."
}

/** Setting up from a phone: a QR code to scan, and its address to type as a fallback. */
@Composable
fun PhoneAdd(phone: PhoneSetup, onCancel: () -> Unit, title: String = "Add from your phone") {
    val colors = AppTheme.colors
    val done = remember { androidx.compose.ui.focus.FocusRequester() }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        androidx.compose.runtime.withFrameNanos { }
        runCatching { done.requestFocus() }
    }
    androidx.activity.compose.BackHandler(onBack = onCancel)
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Label(text = title, style = AppType.titleLarge)
        val url = phone.address
        if (url == null) {
            if (phone.started) Label(text = "This TV box isn't on a network, so this isn't available.", style = AppType.body, color = colors.textDim)
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                app.tvplayer.ui.components.QrCode(url)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.width(420.dp)) {
                    Label(
                        text = "Point your phone's camera at the code and type there: your playlist's details, and the keys for " +
                            "pictures, ratings and subtitles. Your phone must be on the same Wi-Fi as this TV box.",
                        style = AppType.body,
                        color = colors.textDim,
                        maxLines = 4,
                    )
                    Label(text = "Or type this address into the phone's browser:", style = AppType.body, color = colors.textDim)
                    Label(text = url, style = AppType.title, color = colors.text, maxLines = 2)
                    phone.saved?.let { Label(text = it, style = AppType.body, color = colors.accent, maxLines = 2) }
                }
            }
        }
        AppButton(text = "Done", modifier = Modifier.focusRequester(done), onClick = onCancel)
    }
}
