package app.tvplayer.core.player

/**
 * Quick skips in the backup player, gathered into one jump. VLC's clock doesn't move until a jump is
 * done, so pressing again counted from the old place and most of a run was lost.
 */
object GatheredSkips {
    /** Where another press goes: on from [target], where the run has got to, or from [at] if it's the first. */
    fun press(target: Long?, at: Long, by: Long, length: Long): Long {
        val to = ((target ?: at) + by).coerceAtLeast(0)
        // (A length of nought is one that isn't known yet.)
        return if (length > END_MILLIS) to.coerceAtMost(length - END_MILLIS) else to
    }

    /** Whether the player has got to where the run was going. */
    fun arrived(target: Long, at: Long): Boolean = at in target - NEAR_MILLIS..target + NEAR_MILLIS

    private const val END_MILLIS = 1_000L
    private const val NEAR_MILLIS = 3_000L
}

/** How often a live channel that keeps dropping is opened again before saying it won't play. */
class Reopenings(private vararg val waits: Long = longArrayOf(1_000, 2_000, 4_000)) {
    private var used = 0

    /** Whether it's in the middle of being opened again. */
    val trying: Boolean get() = used > 0

    /** How long to wait before the next try, or null when there have been enough. */
    fun next(): Long? = waits.getOrNull(used)?.also { used++ }

    /** It has played steadily, or the viewer asked for it: the count starts again. */
    fun startAgain() {
        used = 0
    }
}
