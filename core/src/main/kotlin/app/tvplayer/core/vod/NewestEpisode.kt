package app.tvplayer.core.vod

/**
 * How far a series' episodes go: its last season's last episode. Looked at to see whether there's a new one;
 * counting them instead was fooled by a provider listing fewer for a while, then all of them again.
 */
data class NewestEpisode(val season: Int, val episode: Int) : Comparable<NewestEpisode> {
    override fun compareTo(other: NewestEpisode) = compareValuesBy(this, other, { it.season }, { it.episode })

    /** Kept as "3.12". */
    fun encode() = "$season.$episode"

    /** What to remember now that a list ending in [listed] has been seen: never a step back. */
    fun after(listed: NewestEpisode) = maxOf(this, listed)

    companion object {
        /** Of (season, number) pairs; null when there are none. */
        fun of(episodes: List<Pair<Int, Int>>): NewestEpisode? = episodes.map { (season, number) -> NewestEpisode(season, number) }.maxOrNull()

        fun decode(text: String?): NewestEpisode? {
            val parts = text?.split('.')?.map { it.toIntOrNull() ?: return null } ?: return null
            return if (parts.size == 2) NewestEpisode(parts[0], parts[1]) else null
        }
    }
}
