package app.tvplayer.core.tmdb

/** The genre to suggest more of, from what's been watched. */
object FavouriteGenre {
    /** One film or series watched: its genres as TMDB names them, and how much it counts for (minutes, say). */
    data class Seen(val isSeries: Boolean, val genres: List<String>, val weight: Double)

    data class Pick(val name: String, val isSeries: Boolean, val tmdbId: Int)

    /**
     * Whichever of films and series is watched more, and the favourite genre among those alone: the films'
     * favourite isn't always one TMDB has for series, nor the other way round. One it has no number for is
     * passed over for the next. Null when there's nothing to go by.
     */
    fun of(seen: List<Seen>): Pick? {
        val (series, films) = seen.partition { it.isSeries }
        val isSeries = series.sumOf { it.weight } > films.sumOf { it.weight }
        val scores = LinkedHashMap<String, Double>()
        for (title in if (isSeries) series else films) {
            for (genre in title.genres) scores[genre] = (scores[genre] ?: 0.0) + title.weight
        }
        return scores.entries.sortedByDescending { it.value }.firstNotNullOfOrNull { (name, _) ->
            TmdbUrls.genreId(name, isSeries)?.let { Pick(name, isSeries, it) }
        }
    }
}
