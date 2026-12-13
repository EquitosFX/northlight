package app.tvplayer.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.tvplayer.data.SyncRepository
import app.tvplayer.ui.components.AppButton
import app.tvplayer.ui.components.ButtonStyle
import app.tvplayer.ui.components.Label
import app.tvplayer.ui.components.TvTextField
import app.tvplayer.ui.theme.AppTheme
import app.tvplayer.ui.theme.AppType
import kotlinx.coroutines.delay

/**
 * Settings › Backup and restore › Sync with your other boxes: the same favourites, My list and Continue
 * watching on every box in the house. One box starts it and shows a code; the others join with it.
 */
@Composable
fun SyncPane(sync: SyncRepository) {
    val colors = AppTheme.colors
    val code by sync.code.collectAsStateWithLifecycle()
    val peers by sync.peers.collectAsStateWithLifecycle()
    val status by sync.status.collectAsStateWithLifecycle()
    var joining by remember { mutableStateOf(false) }
    var typed by remember { mutableStateOf("") }
    var problem by remember { mutableStateOf<String?>(null) }
    // A button pressed here swaps what's shown: focus goes to the first thing in the new view, not off the page.
    val firstFocus = remember { FocusRequester() }
    var refocus by remember { mutableIntStateOf(0) }
    LaunchedEffect(refocus) {
        if (refocus == 0) return@LaunchedEffect
        withFrameNanos { }
        runCatching { firstFocus.requestFocus() }
    }
    // For "synced 2 min ago".
    var clock by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(15_000)
            clock = System.currentTimeMillis()
        }
    }

    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Label(text = "Sync with your other boxes", style = AppType.titleLarge)
        Label(
            text = "Keeps favourites (and their order), My list, Continue watching and what you usually watch the same on every " +
                "box in the house, as long as they're on the same Wi-Fi with Skyfall open. Playlists, sign-ins and settings stay on each box.",
            style = AppType.body,
            color = colors.textDim,
            maxLines = 3,
        )
        val current = code
        if (current == null) {
            if (!joining) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    AppButton("Start syncing on this box", style = ButtonStyle.PRIMARY, modifier = Modifier.focusRequester(firstFocus)) {
                        sync.startNew()
                        refocus++
                    }
                    AppButton("Join with a code") {
                        joining = true
                        problem = null
                        refocus++
                    }
                }
            } else {
                Label(text = "Type the code shown on your other box (Settings › Backup and restore).", style = AppType.body, color = colors.textDim)
                TvTextField(
                    value = typed,
                    onValueChange = { typed = it.take(12) },
                    label = "Sync code",
                    placeholder = "Press OK to type",
                    modifier = Modifier.width(300.dp).focusRequester(firstFocus),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    AppButton("Join", style = ButtonStyle.PRIMARY) {
                        if (sync.join(typed)) {
                            joining = false
                            typed = ""
                            refocus++
                        } else {
                            problem = "That doesn't look like a sync code: it's six letters and numbers."
                        }
                    }
                    AppButton("Cancel") {
                        joining = false
                        refocus++
                    }
                }
                problem?.let { Label(text = it, style = AppType.body, color = colors.live) }
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Label(text = "Sync code", style = AppType.title, color = colors.textDim)
                Label(
                    text = current.chunked(3).joinToString(" "),
                    style = AppType.headline.copy(fontSize = 30.sp, letterSpacing = 4.sp),
                    color = colors.accent,
                )
            }
            Label(
                text = "On each of your other boxes: Settings › Backup and restore › Join with a code, and type this.",
                style = AppType.body,
                color = colors.textDim,
                maxLines = 2,
            )
            if (peers.isEmpty()) {
                Label(text = status ?: "Looking for your other boxes…", style = AppType.body, color = colors.textFaint, maxLines = 2)
            } else {
                for (peer in peers) {
                    val ago = peer.lastSynced?.let { at ->
                        val minutes = ((clock - at) / 60_000).coerceAtLeast(0)
                        if (minutes < 1) "synced just now" else "synced $minutes min ago"
                    } ?: "found, not synced yet"
                    Label(text = "✓  ${peer.name} · $ago", style = AppType.title)
                }
                status?.let { Label(text = it, style = AppType.body, color = colors.textFaint, maxLines = 2) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                AppButton("Sync now", modifier = Modifier.focusRequester(firstFocus)) { sync.nudge() }
                AppButton("Stop syncing on this box") {
                    sync.stop()
                    refocus++
                }
            }
        }
    }
}
