package app.tvplayer.core.player

/** What went wrong when something wouldn't play, in the player's own terms. */
enum class Trouble {
    /** The provider answered with an HTTP error ([Problems.explain]'s http code says which). */
    HTTP,

    /** Couldn't reach the provider at all (no internet, the server didn't answer). */
    NETWORK,

    /** The stream came in but this box couldn't read or decode it. */
    FORMAT,

    /** Connected, but no picture ever arrived. */
    NO_PICTURE,

    /** The picture stopped and reconnecting didn't bring it back. */
    STOPPED,

    /** The channel or title isn't in the playlist any more. */
    GONE,

    /** Catch-up can't be asked for this programme. */
    NO_CATCHUP,

    /** Nothing more specific is known. */
    UNKNOWN,
}

/** A problem, in plain words: a headline, why, and what to do. */
data class Explanation(val headline: String, val detail: String)

/** Turns what the player saw into words for the viewer, so a failed channel never just sits black. */
object Problems {
    /** Status codes providers use when an account has too many devices watching at once. */
    private val tooManyCodes = setOf(429, 456, 458, 509)

    fun explain(trouble: Trouble, http: Int? = null, catchup: Boolean = false, film: Boolean = false, picture: String? = null): Explanation {
        // A film or episode whose sound plays but whose picture this box can't decode.
        if (trouble == Trouble.NO_PICTURE && film && picture != null) {
            return Explanation(
                "The sound played, but this box can't show the picture",
                "It's in $picture, which this box can't decode. Choose another copy if there is one, " +
                    "or Settings › Player › Backup player can try it with a second player.",
            )
        }
        val what = when {
            catchup -> "This programme"
            film -> "This title"
            else -> "This channel"
        }
        return when (trouble) {
            Trouble.HTTP -> when (http) {
                401, 403 -> Explanation(
                    "$what was refused by your provider (error $http)",
                    if (catchup) "Your provider doesn't allow catch-up for it, or it's too long ago."
                    else "Your subscription may have ended, or your account may not include it. " +
                        "Settings › Playlists shows the subscription date.",
                )
                404, 410 -> Explanation(
                    if (catchup) "This programme isn't in your provider's catch-up (error $http)"
                    else "Your provider no longer has ${what.lowercase()} (error $http)",
                    if (catchup) "It may be too long ago, or this channel doesn't keep recordings."
                    else "It may have moved. Refreshing your playlist in Settings › Playlists often fixes this.",
                )
                in tooManyCodes -> Explanation(
                    "Too many devices are watching on this account (error $http)",
                    "Stop watching on another TV, phone or tablet, then try again.",
                )
                in 500..599 -> Explanation(
                    "Your provider's server has a problem (error $http)",
                    "It's on their side and usually clears within a few minutes.",
                )
                else -> Explanation(
                    "Your provider wouldn't send ${what.lowercase()}" + (http?.let { " (error $it)" } ?: ""),
                    "Try again in a moment, or try another channel.",
                )
            }
            Trouble.NETWORK -> Explanation(
                "Couldn't reach your provider",
                "Check this box's internet connection. If other apps work, your provider's server may be down.",
            )
            Trouble.FORMAT -> Explanation(
                "$what is in a format this box can't play",
                "Settings › Player › Backup player can try it with a second player.",
            )
            Trouble.NO_PICTURE -> Explanation(
                "$what connected but sent no picture",
                if (catchup) "The recording may be empty. Try starting it a little later in the programme."
                else "It may be off air right now, or showing only on certain hours.",
            )
            Trouble.STOPPED -> Explanation(
                "The picture stopped and didn't come back",
                "Your connection or the provider dropped it. Try again, or choose another copy under Stream in the controls.",
            )
            Trouble.GONE -> Explanation(
                "$what isn't in your playlist any more",
                "Your provider may have removed it when the playlist last refreshed.",
            )
            Trouble.NO_CATCHUP -> Explanation(
                "Catch-up isn't available for this programme",
                "Your provider doesn't offer catch-up for it on this channel.",
            )
            Trouble.UNKNOWN -> Explanation(
                "$what isn't playing right now",
                "Try again in a moment, or try another channel.",
            )
        }
    }
}
