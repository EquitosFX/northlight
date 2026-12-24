package app.tvplayer.core.player

/**
 * Whether a film or episode has been watched to the end. Its credits' start counts when it's known;
 * otherwise the last twentieth of it (at least 2 minutes, at most 8), as people stop at the credits,
 * not at the last second.
 */
object Finished {
    private const val MINUTE = 60_000L

    fun from(durationMs: Long, creditsAtMs: Long? = null): Long {
        val usual = durationMs - (durationMs / 20).coerceIn(2 * MINUTE, 8 * MINUTE)
        // Credits timed far too early are a mistake in the timings, not the end of the film.
        val credits = creditsAtMs?.takeIf { it > durationMs * 7 / 10 && it < durationMs } ?: return usual
        return minOf(usual, credits)
    }

    fun isOver(positionMs: Long, durationMs: Long, creditsAtMs: Long? = null): Boolean =
        durationMs > 0 && positionMs > from(durationMs, creditsAtMs)
}
