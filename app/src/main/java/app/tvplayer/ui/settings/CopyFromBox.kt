package app.tvplayer.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import app.tvplayer.data.BackupRepository
import app.tvplayer.data.BoxCopy
import app.tvplayer.ui.components.AppButton
import app.tvplayer.ui.components.ButtonStyle
import app.tvplayer.ui.components.Label
import app.tvplayer.ui.components.TvTextField
import app.tvplayer.ui.theme.AppTheme
import app.tvplayer.ui.theme.AppType
import kotlinx.coroutines.launch

/** Copies everything from a box that's already set up: a button, then its code to type. */
@Composable
fun CopyFromBox(copy: BoxCopy, backup: BackupRepository, modifier: Modifier = Modifier, open: Boolean = false, onCancel: (() -> Unit)? = null) {
    val colors = AppTheme.colors
    val scope = rememberCoroutineScope()
    var asking by remember { mutableStateOf(open) }
    var typed by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var said by remember { mutableStateOf<String?>(null) }
    var wrong by remember { mutableStateOf(false) }
    val field = remember { FocusRequester() }
    val button = remember { FocusRequester() }
    val holdFocus = app.tvplayer.ui.components.LocalHoldFocus.current
    var asked by remember { mutableStateOf(false) }
    fun close() {
        holdFocus()
        asking = false
    }
    LaunchedEffect(asking) {
        withFrameNanos { }
        if (asking) {
            asked = true
            runCatching { field.requestFocus() }
        } else if (asked) {
            runCatching { button.requestFocus() }
        }
    }
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!asking) {
            AppButton("Copy from another box", modifier = Modifier.focusRequester(button)) {
                said = null
                asking = true
            }
        } else {
            Label(text = "Copy from another box", style = AppType.title)
            Label(
                text = "On the box that's set up, open Settings › Backup and restore and leave it there. Then type its code here.",
                style = AppType.body,
                color = colors.textDim,
                maxLines = 3,
            )
            TvTextField(
                value = typed,
                onValueChange = { typed = it.take(8) },
                label = "Its code",
                placeholder = "Press OK to type",
                modifier = Modifier.width(300.dp).focusRequester(field),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                AppButton(if (busy) "Looking…" else "Copy", style = ButtonStyle.PRIMARY) {
                    if (busy) return@AppButton
                    busy = true
                    wrong = false
                    said = "Looking for your other box…"
                    scope.launch {
                        try {
                            said = backup.restore(copy.fetch(typed))
                            if (onCancel == null) close()
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            wrong = true
                            said = e.message ?: "That didn't work."
                        } finally {
                            busy = false
                        }
                    }
                }
                AppButton("Cancel") { if (onCancel != null) onCancel() else close() }
            }
        }
        said?.let { Label(text = it, style = AppType.body, color = if (wrong) colors.live else colors.accent, maxLines = 3) }
    }
}
