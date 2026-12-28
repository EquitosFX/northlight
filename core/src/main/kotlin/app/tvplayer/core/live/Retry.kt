package app.tvplayer.core.live

/** How one of a channel's copies went wrong, as far as trying again is concerned. */
enum class CopyFailure {
    /** A plain no ("404 not found"): asking again won't help, but some providers say so wrongly for a moment. */
    GONE,

    /** An answer that can mean "one connection at a time": the last one may not have been let go of yet. */
    BUSY,

    /** The provider was reached for (or was sending) and nothing came. */
    SILENT,

    /** The connection was refused, dropped or ended. */
    DROPPED,

    /** An address this player can't ask for at all. */
    BAD_ADDRESS,
}

/** What to do about it. */
sealed interface NextStep {
    data class AskAgain(val afterMillis: Long) : NextStep

    /** This copy is done with: the channel's next one, or the end of the road when there isn't one. */
    data object MoveOn : NextStep
}

/** Whether a live channel's copy is asked for again, or its next copy tried, when it fails. */
object Retry {
    /** What the provider's answer ([http], null when there wasn't one) says about it. */
    fun kindOf(http: Int?, silent: Boolean = false): CopyFailure = when (http) {
        null -> if (silent) CopyFailure.SILENT else CopyFailure.DROPPED
        401, 403, 429, in 450..459, in 500..599 -> CopyFailure.BUSY
        else -> CopyFailure.GONE
    }

    /**
     * [failures]: how many times running this copy has failed, this one included. [started]: it has been
     * playing. [another]: the channel has a copy that hasn't been tried. [canWait]: paused, or watching the
     * part already recorded, so nothing is missed by waiting for this copy to come back.
     */
    fun next(failure: CopyFailure, failures: Int, started: Boolean, another: Boolean, canWait: Boolean = false): NextStep = when {
        failure == CopyFailure.BAD_ADDRESS -> NextStep.MoveOn
        canWait -> NextStep.AskAgain(patientMillis(failures))
        // A channel that won't start goes to its next copy in a second or two...
        another && !started -> {
            val waits = when (failure) {
                CopyFailure.GONE -> listOf(500L)
                CopyFailure.BUSY -> listOf(700L, 1_500L)
                CopyFailure.DROPPED -> listOf(700L)
                // (It's had its time already.)
                else -> emptyList()
            }
            waits.getOrNull(failures - 1)?.let { NextStep.AskAgain(it) } ?: NextStep.MoveOn
        }
        // ...and one that was playing isn't waited for twice over when nothing comes back.
        another && failure == CopyFailure.SILENT && failures >= 2 -> NextStep.MoveOn
        failures <= Reconnect.MAX_ATTEMPTS -> NextStep.AskAgain(Reconnect.delayMillis(failures))
        else -> NextStep.MoveOn
    }

    /** The usual waits, then every 8 seconds for about five minutes, then once a minute. */
    private fun patientMillis(failures: Int): Long = when {
        failures <= Reconnect.MAX_ATTEMPTS -> Reconnect.delayMillis(failures)
        failures <= PATIENT_TRIES -> 8_000L
        else -> 60_000L
    }

    private const val PATIENT_TRIES = 40
}

/** How much of the box's free space live TV's recording may take. */
object RecordingRoom {
    private const val MB = 1024L * 1024

    /** At most half of what's [free], 8 GB, and what leaves the box 300 MB; null when that's too little to be worth recording. */
    fun bytesFor(free: Long): Long? = minOf(free / 2, 8 * 1024 * MB, free - 300 * MB).takeIf { it >= 100 * MB }
}
