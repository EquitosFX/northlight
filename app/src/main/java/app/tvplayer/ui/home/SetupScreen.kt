package app.tvplayer.ui.home

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.tvplayer.data.BackupRepository
import app.tvplayer.data.BoxCopy
import app.tvplayer.data.ImportState
import app.tvplayer.data.PlaylistRepository
import app.tvplayer.data.SettingsRepository
import app.tvplayer.data.UpdateRepository
import app.tvplayer.ui.components.AppButton
import app.tvplayer.ui.components.ButtonStyle
import app.tvplayer.ui.components.EntryPoint
import app.tvplayer.ui.components.Label
import app.tvplayer.ui.components.LocalAutoFocus
import app.tvplayer.ui.components.LocalHoldFocus
import app.tvplayer.ui.settings.CopyFromBox
import app.tvplayer.ui.settings.rememberPhoneSetup
import app.tvplayer.ui.theme.AppTheme
import app.tvplayer.ui.theme.AppType

/**
 * Home before there's a playlist: the phone's code is up straight away, with typing on the TV and copying
 * from another box one press away, and the playlist's progress while it loads.
 */
@Composable
fun SetupScreen(
    playlists: PlaylistRepository,
    settings: SettingsRepository,
    updates: UpdateRepository,
    backup: BackupRepository,
    boxCopy: BoxCopy,
    /** Typing the details with the remote: Settings › Playlists. */
    onType: () -> Unit,
) {
    val colors = AppTheme.colors
    val phone = rememberPhoneSetup(playlists, settings, updates)
    val state by playlists.importState.collectAsStateWithLifecycle()
    var copying by remember { mutableStateOf(false) }
    val first = remember { FocusRequester() }
    EntryPoint(first)
    val autoFocus = LocalAutoFocus.current
    val holdFocus = LocalHoldFocus.current
    fun stopCopying() {
        // The highlight waits out of sight while the form makes way for the buttons.
        holdFocus()
        copying = false
    }
    LaunchedEffect(copying, state is ImportState.Working) {
        withFrameNanos { }
        if (!copying && autoFocus()) runCatching { first.requestFocus() }
    }
    BackHandler(enabled = copying) { stopCopying() }

    Row(
        modifier = Modifier.fillMaxSize().padding(start = 48.dp, end = 40.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(36.dp),
    ) {
        Column(modifier = Modifier.width(380.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Label(text = "WELCOME", style = AppType.overline, color = colors.accent)
            Label(text = "Welcome to Skyfall", style = AppType.display, maxLines = 2)
            when (val now = state) {
                is ImportState.Working -> {
                    Label(text = "Setting up ${now.playlistName}".trim(), style = AppType.title)
                    Label(
                        text = now.step + "…" + if (now.count > 0) " ${"%,d".format(java.util.Locale.UK, now.count)} items so far" else "",
                        style = AppType.bodyLarge,
                        color = colors.accent,
                        maxLines = 2,
                    )
                    Label(text = "A big playlist can take a minute or two. Home fills in by itself when it's ready.", style = AppType.body, color = colors.textDim, maxLines = 3)
                    // Somewhere for the highlight to be meanwhile.
                    AppButton(text = "Loading your channels…", modifier = Modifier.focusRequester(first)) {}
                }
                else -> if (copying) {
                    CopyFromBox(boxCopy, backup, open = true, onCancel = { stopCopying() })
                } else {
                    if (now is ImportState.Failed) {
                        Label(text = now.message, style = AppType.bodyLarge, color = colors.live, maxLines = 3)
                        Label(text = "Put it right on your phone and send it again, or type it here.", style = AppType.body, color = colors.textDim, maxLines = 2)
                    } else {
                        Label(
                            text = "Point your phone's camera at the code and type your playlist's details there. " +
                                "Your channels, films and series then appear by themselves.",
                            style = AppType.bodyLarge,
                            color = colors.textDim,
                            maxLines = 4,
                        )
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                        AppButton(text = "Type them on this TV", style = ButtonStyle.PRIMARY, modifier = Modifier.focusRequester(first), onClick = onType)
                        AppButton(text = "Copy from another box") { copying = true }
                    }
                }
            }
        }
        val url = phone.address
        if (url != null) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                app.tvplayer.ui.components.QrCode(url, size = 200.dp)
                Label(text = "or type this in the phone's browser", style = AppType.caption, color = colors.textDim)
                Label(text = url.removePrefix("http://"), style = AppType.title)
                Label(text = "Both need the same Wi-Fi", style = AppType.caption, color = colors.textDim)
                phone.saved?.let { Label(text = it, style = AppType.label, color = colors.accent) }
            }
        } else if (phone.started) {
            Box(modifier = Modifier.width(220.dp)) {
                Label(text = "This TV box isn't connected to a network. Connect it in the box's own settings to add a playlist.", style = AppType.body, color = colors.live, maxLines = 5)
            }
        }
    }
}
