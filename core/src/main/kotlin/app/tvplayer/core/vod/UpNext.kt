package app.tvplayer.core.vod

/** Which episode the big button on a series' page plays. */
object UpNext {
    /** How far an episode got (0: not started, only waiting as the next one), and when that was. */
    data class Place(val url: String, val positionMs: Long, val updatedAt: Long)

    /** The episode at [index] in the list; [resume] when it's part-watched. */
    data class Choice(val index: Int, val resume: Boolean)

    /**
     * The episode he's up to. Whichever was watched later decides it: the episode last played here ([last], at
     * [lastAt]; 0 if that's not known), or the newest of the [places] kept, which can be from another box.
     * After an episode watched to the end it's the one that follows, or the first after the finale.
     *
     * [episodes] are the series' addresses in order. Null when there are none.
     */
    fun choose(episodes: List<String>, places: List<Place>, last: String?, lastAt: Long, finished: (String) -> Boolean): Choice? {
        if (episodes.isEmpty()) return null
        val placeOf = places.associateBy { it.url }
        fun at(index: Int) = Choice(index, resume = (placeOf[episodes[index]]?.positionMs ?: 0) > 0)
        val played = last?.let(episodes::indexOf)?.takeIf { it >= 0 }
        val newest = places.filter { it.url in episodes }.maxByOrNull { it.updatedAt }
        if (newest != null && (played == null || newest.updatedAt > lastAt)) return at(episodes.indexOf(newest.url))
        if (played == null) return at(0)
        // (Watched to the end. One started again since has a place, and is carried on with.)
        val over = episodes[played] !in placeOf && finished(episodes[played])
        return at(if (!over) played else if (played + 1 < episodes.size) played + 1 else 0)
    }
}
