package app.tvplayer.ui.components

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import kotlinx.coroutines.delay

/**
 * Whether the viewer is on the way past in a list where each item opens a page beside it (the side menu, the
 * names in Settings): Up or Down held, or tapped quickly. Those pages aren't made then, only the one stopped
 * at. A single press isn't held up at all.
 */
class QuickMoves {
    private var holding = false
    private var tapping = false
    // (By the remote's own times, so a slow moment on the box doesn't make quick taps look like slow ones.)
    private var lastTapAt = Long.MIN_VALUE / 2

    val passing: Boolean get() = holding || tapping

    /** Every key that reaches the list. */
    fun key(event: KeyEvent) {
        if (event.key != Key.DirectionUp && event.key != Key.DirectionDown) return
        if (event.type == KeyEventType.KeyUp) holding = false
        if (event.type != KeyEventType.KeyDown) return
        holding = event.nativeKeyEvent.repeatCount > 0
        val at = event.nativeKeyEvent.eventTime
        tapping = !holding && at - lastTapAt in 0 until QUICK_MILLIS
        lastTapAt = at
    }

    /** Waits until the item just reached is the one stopped at (start again for each item reached). */
    suspend fun stopped() {
        // (Up to a couple of seconds, in case the letting go was never seen.)
        var waited = 0
        while (holding && waited < 2_000) {
            delay(16)
            waited += 16
        }
        if (tapping) delay(SETTLE_MILLIS)
    }

    private companion object {
        /** Presses closer together than this are on the way somewhere. */
        const val QUICK_MILLIS = 220L

        /** How long after the last of them it counts as stopped. */
        const val SETTLE_MILLIS = 160L
    }
}
