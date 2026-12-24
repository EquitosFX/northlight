package app.tvplayer.ui.components

import android.os.SystemClock
import kotlinx.coroutines.delay

/**
 * Whether the viewer is busy: pressing keys (scrolling the guide, moving through posters) or waiting for a
 * channel to start. Background work waits for a quiet moment, so it never competes with them for the
 * box's power; on a Chromecast that's the difference between smooth and stuttering.
 */
object Quiet {
    @Volatile var lastKeyAt = 0L
    @Volatile var channelStarting = false

    /** When a held key last repeated (0 once it's let go): rows and posters are flying past. */
    @Volatile var heldAt = 0L

    fun flyingPast(): Boolean = heldAt > 0 && SystemClock.uptimeMillis() - heldAt < 250

    fun busy(): Boolean = channelStarting || SystemClock.uptimeMillis() - lastKeyAt < QUIET_AFTER_MILLIS

    /** Waits for a quiet moment (at most [maxWaitMillis], so background work still gets done). */
    suspend fun await(maxWaitMillis: Long = 60_000) {
        val until = SystemClock.uptimeMillis() + maxWaitMillis
        while (busy() && SystemClock.uptimeMillis() < until) delay(250)
    }

    private const val QUIET_AFTER_MILLIS = 1_500L
}
