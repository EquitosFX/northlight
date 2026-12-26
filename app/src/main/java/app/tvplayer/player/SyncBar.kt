package app.tvplayer.player

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.dp
import app.tvplayer.core.player.Sync
import app.tvplayer.ui.components.FocusSurface
import app.tvplayer.ui.components.Label
import app.tvplayer.ui.components.glass
import app.tvplayer.ui.theme.AppTheme
import app.tvplayer.ui.theme.AppType

/** What's being moved against the picture while it plays (see [SyncBar]). */
enum class Adjusting { SOUND, SUBTITLES }

/**
 * Moves the sound or the subtitles against the picture while watching it: a slim bar at the top of the screen,
 * out of the way of the picture and the subtitles, with everything else put away. Left and Right move it a
 * tiny step a press (held, it goes faster) and it's heard or seen straight away. OK or Back when it's right.
 */
@Composable
internal fun SyncBar(
    what: Adjusting,
    /** How far it's moved now, and how far it can go either way, in milliseconds (positive: later). */
    ms: Int,
    most: Int,
    /** "Kept for this film or series". */
    keptFor: String,
    /** Null when there's nothing to put back. */
    onReset: (() -> Unit)?,
    onMove: (Int) -> Unit,
    onPlayPause: () -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AppTheme.colors
    val slider = remember { FocusRequester() }
    val buttons = remember { FocusRequester() }
    val sound = what == Adjusting.SOUND
    val base = if (sound) Sync.SOUND_STEP_MS else Sync.SUBTITLE_STEP_MS
    var focused by remember { mutableStateOf(false) }
    // OK finishes when it's let go, and only a press that began here: the one that opened this doesn't count.
    val okDown = remember { booleanArrayOf(false) }

    BackHandler { onDone() }
    LaunchedEffect(what) { runCatching { slider.requestFocus() } }

    Column(
        modifier = modifier
            .padding(top = 22.dp)
            .width(600.dp)
            .glass(colors.groundBottom, RoundedCornerShape(16.dp), solid = 0.8f)
            .onPreviewKeyEvent { event ->
                when (event.key) {
                    Key.MediaPlayPause, Key.MediaPlay, Key.MediaPause -> {
                        if (event.type == KeyEventType.KeyDown) onPlayPause()
                        true
                    }
                    else -> false
                }
            }
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Label(text = if (sound) "Audio sync" else "Subtitle sync", style = AppType.title, modifier = Modifier.weight(1f))
            Label(
                text = if (sound) Sync.sound(ms) else Sync.subtitles(ms),
                style = AppType.title,
                color = if (ms == 0) colors.textDim else colors.accent,
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Label(text = "◀ Earlier", style = AppType.label, color = if (focused) colors.text else colors.textFaint)
            BoxWithConstraints(
                modifier = Modifier
                    .weight(1f)
                    .height(24.dp)
                    .focusRequester(slider)
                    .onFocusChanged { focused = it.isFocused }
                    .onKeyEvent { event ->
                        val down = event.type == KeyEventType.KeyDown
                        when (event.key) {
                            Key.DirectionLeft, Key.DirectionRight -> {
                                if (down) onMove(Sync.step(base, event.nativeKeyEvent.repeatCount) * if (event.key == Key.DirectionLeft) -1 else 1)
                                true
                            }
                            Key.DirectionDown -> {
                                if (down) runCatching { buttons.requestFocus() }
                                true
                            }
                            Key.DirectionUp -> true
                            Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                                if (down) {
                                    if (event.nativeKeyEvent.repeatCount == 0) okDown[0] = true
                                } else if (okDown[0]) {
                                    okDown[0] = false
                                    onDone()
                                }
                                true
                            }
                            else -> false
                        }
                    }
                    .focusable(),
                contentAlignment = Alignment.CenterStart,
            ) {
                val middle = maxWidth / 2
                val at = middle * (ms.toFloat() / most).coerceIn(-1f, 1f)
                Box(Modifier.fillMaxWidth().height(if (focused) 6.dp else 4.dp).clip(RoundedCornerShape(3.dp)).background(Color.White.copy(alpha = 0.22f)))
                // From the middle (not moved) to where it is now.
                Box(
                    Modifier
                        .offset(x = if (at.value < 0) middle + at else middle)
                        .width(if (at.value < 0) -at else at)
                        .height(if (focused) 6.dp else 4.dp)
                        .background(colors.accent),
                )
                Box(Modifier.offset(x = middle - 1.dp).size(width = 2.dp, height = 16.dp).background(colors.textDim))
                val knob = 18.dp
                Box(
                    Modifier
                        .offset(x = (middle + at - knob / 2).coerceIn(0.dp, maxWidth - knob))
                        .size(knob)
                        .clip(CircleShape)
                        .background(if (focused) colors.text else colors.textFaint)
                        .border(2.dp, colors.accent, CircleShape),
                )
            }
            Label(text = "Later ▶", style = AppType.label, color = if (focused) colors.text else colors.textFaint)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Label(
                text = "${if (sound) "${Sync.SOUND_STEP_MS} ms" else "0.05 s"} a press · hold to go faster · $keptFor",
                style = AppType.caption,
                color = colors.textDim,
                maxLines = 1,
                modifier = Modifier.weight(1f),
            )
            @Composable
            fun button(text: String, first: Boolean, onClick: () -> Unit) = FocusSurface(
                onClick = onClick,
                modifier = Modifier
                    .height(30.dp)
                    .then(if (first) Modifier.focusRequester(buttons) else Modifier)
                    .focusProperties { up = slider },
                shape = RoundedCornerShape(50),
                focusedContainer = colors.accent,
            ) { on ->
                Label(text = text, style = AppType.label, color = if (on) colors.onAccent else colors.text, modifier = Modifier.align(Alignment.Center).padding(horizontal = 14.dp))
            }
            button("Done", first = true, onClick = onDone)
            if (onReset != null) button("Back to normal", first = false) {
                onReset()
                // (The button goes away with nothing left to put back.)
                runCatching { slider.requestFocus() }
            }
        }
    }
}
