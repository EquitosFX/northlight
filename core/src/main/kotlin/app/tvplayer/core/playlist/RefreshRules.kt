package app.tvplayer.core.playlist

/**
 * When a refresh should leave what a playlist already had alone. Providers hiccup: a list that can't be
 * downloaded, or comes back all but empty where there were thousands before, says nothing about what they
 * really have, and must never empty Films, Series or the channels.
 */
object RefreshRules {

    /** A second near-empty answer, at least this long after the first, is believed: the provider really has dropped them. */
    const val BELIEVED_AFTER_MILLIS = 3 * 3_600_000L

    /** Whether [found] is next to nothing against the [before] there were (under one in fifty; one "account expired" channel, say). */
    fun nextToNothing(before: Int, found: Int): Boolean = before > 0 && found * 50L < before

    /**
     * Whether a doubtful answer (see [nextToNothing]) should be left out this time. [firstDoubtedAt] is when
     * the last doubtful answer in an unbroken run of them began, or null if the last answer was a good one.
     */
    fun stillDoubted(firstDoubtedAt: Long?, now: Long): Boolean =
        firstDoubtedAt == null || now - firstDoubtedAt < BELIEVED_AFTER_MILLIS
}
