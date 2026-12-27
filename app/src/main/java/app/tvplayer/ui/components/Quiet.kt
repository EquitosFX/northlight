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

    /** Whether Skyfall is on screen (false while another app is, or the TV is off). */
    @Volatile var showing = true

    /** When Skyfall last came back on screen (0 until it first has). */
    @Volatile var backAt = 0L

    /** Whether something is playing full screen. */
    @Volatile var watching = false

    fun busy(): Boolean {
        val now = SystemClock.uptimeMillis()
        return channelStarting || now - lastKeyAt < QUIET_AFTER_MILLIS || (backAt > 0 && now - backAt < SETTLE_MILLIS)
    }

    /**
     * Waits for a quiet moment (at most [maxWaitMillis], so background work still gets done). While another
     * app is on screen it waits for Skyfall to come back first, however long that is: getting screens ready
     * that nobody is looking at only slows the box for whatever is.
     */
    suspend fun await(maxWaitMillis: Long = 60_000) {
        while (!showing) delay(1_000)
        val until = SystemClock.uptimeMillis() + maxWaitMillis
        while (busy() && SystemClock.uptimeMillis() < until) delay(250)
    }

    /** Waits until nothing is playing full screen (at most [maxWaitMillis]): for the heavy, unhurried jobs. */
    suspend fun awaitNotWatching(maxWaitMillis: Long) {
        val until = SystemClock.uptimeMillis() + maxWaitMillis
        while (watching && SystemClock.uptimeMillis() < until) delay(5_000)
    }

    private const val QUIET_AFTER_MILLIS = 1_500L

    /** After coming back to Skyfall: whatever came due meanwhile doesn't all start under the first presses. */
    private const val SETTLE_MILLIS = 4_000L
}
