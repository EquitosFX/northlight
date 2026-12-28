package app.tvplayer.core.live

/** Whether a film, episode or past programme that failed is asked for again, or its next copy tried. */
object FilmRetry {
    /** How often a film that was playing is asked for again when the provider can't be reached, before its next copy. */
    const val PLAYED_TRIES = 6

    /**
     * [tries]: how often it's been asked for again already. [dead]: it isn't there, or isn't a film at all, so
     * asking again won't help. [offline]: the box has no internet, which says nothing about this copy (nor would
     * another be any better), so it's waited for however long it takes. [unreachable]: no answer from the
     * provider at all. [played]: this copy has been playing, so it's a good one.
     */
    fun next(tries: Int, dead: Boolean, offline: Boolean, unreachable: Boolean, played: Boolean): NextStep = when {
        offline -> NextStep.AskAgain(if (tries < Reconnect.MAX_ATTEMPTS) Reconnect.delayMillis(tries + 1) else OFFLINE_MILLIS)
        dead -> NextStep.MoveOn
        tries < (if (unreachable && played) PLAYED_TRIES else Reconnect.MAX_ATTEMPTS) -> NextStep.AskAgain(Reconnect.delayMillis(tries + 1))
        else -> NextStep.MoveOn
    }

    private const val OFFLINE_MILLIS = 8_000L
}
