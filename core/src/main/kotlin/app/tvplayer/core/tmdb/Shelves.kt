package app.tvplayer.core.tmdb

/**
 * The curated rows of the Films and Series library, like the streaming apps' home pages: a short,
 * fixed list (so it's quick to scroll through) of TMDB's charts and a few genres, plus rows Skyfall
 * makes itself (Continue watching, Because you watched, New on Skyfall, In 4K).
 */
object Shelves {
    enum class Look { TOP10, WIDE, POSTER }

    enum class Source {
        /** TMDB's lists, matched to the playlists. */
        TMDB,
        /** Films like the one watched most lately. */
        BECAUSE,
        /** The playlist's own Recently added. */
        RECENT,
        /** Titles marked 4K in the playlists. */
        FOUR_K,
    }

    data class Shelf(
        val id: String,
        val title: String,
        val look: Look,
        val source: Source = Source.TMDB,
        /** TMDB's addresses, a page each, in order. */
        val urls: List<String> = emptyList(),
        /** Titles already shown in these rows are left out of this one, so the charts don't repeat each other. */
        val notIn: List<String> = emptyList(),
        /** How many titles the row holds. */
        val max: Int = if (look == Look.TOP10) 10 else 20,
    )

    private const val BASE = "https://api.themoviedb.org/3"

    private fun pages(n: Int, url: (Int) -> String) = (1..n).map(url)

    private fun trendingWeek(type: String) = pages(4) { TmdbUrls.trending(type, it) }
    private fun trendingDay(type: String) = pages(3) { "$BASE/trending/$type/day?language=en-GB&page=$it" }
    private fun popular(type: String) = pages(4) { "$BASE/$type/popular?language=en-GB&region=GB&page=$it" }
    private fun topRated(type: String) = pages(5) { "$BASE/$type/top_rated?language=en-GB&page=$it" }
    private fun genre(type: String, id: Int) = pages(3) { TmdbUrls.discover(type, id, it) }

    /** The library's rows for films ([series] false) or series, top to bottom. */
    fun of(series: Boolean): List<Shelf> {
        val t = if (series) "tv" else "movie"
        val what = if (series) "series" else "films"
        val genres = if (series) {
            listOf(Triple("crime", "Crime", 80), Triple("comedy", "Comedy", 35), Triple("scifi", "Sci-fi and fantasy", 10765))
        } else {
            listOf(Triple("action", "Action and adventure", 28), Triple("comedy", "Comedy", 35), Triple("thriller", "Thrillers", 53))
        }
        return listOf(
            Shelf("top-week", "Top 10 $what this week", Look.TOP10, urls = trendingWeek(t)),
            Shelf("because", "Because you watched", Look.POSTER, Source.BECAUSE),
            Shelf("recent", "New on Skyfall", Look.POSTER, Source.RECENT),
            Shelf("trending-day", "Trending today", Look.WIDE, urls = trendingDay(t), notIn = listOf("top-week")),
            Shelf("top-month", "Top 10 this month", Look.TOP10, urls = popular(t), notIn = listOf("top-week", "trending-day")),
            Shelf("genre-" + genres[0].first, genres[0].second, Look.POSTER, urls = genre(t, genres[0].third)),
            Shelf("four-k", "In 4K Ultra HD", Look.WIDE, Source.FOUR_K),
            Shelf("genre-" + genres[1].first, genres[1].second, Look.POSTER, urls = genre(t, genres[1].third)),
            Shelf("acclaimed", "Critically acclaimed", Look.POSTER, urls = topRated(t)),
            Shelf("genre-" + genres[2].first, genres[2].second, Look.POSTER, urls = genre(t, genres[2].third)),
        )
    }

    /**
     * Fills each shelf from [found] (shelf id → titles in TMDB's order, matched to the playlists),
     * leaving out titles of the shelves it names in notIn and keeping [Shelf.max]. [key] says which
     * titles are the same (their tidy name).
     */
    fun <T> fill(shelves: List<Shelf>, found: Map<String, List<T>>, key: (T) -> String): Map<String, List<T>> {
        val out = LinkedHashMap<String, List<T>>()
        for (shelf in shelves) {
            val taken = shelf.notIn.flatMap { out[it].orEmpty() }.map(key).toHashSet()
            val seen = HashSet<String>()
            out[shelf.id] = found[shelf.id].orEmpty().filter { val k = key(it); k !in taken && seen.add(k) }.take(shelf.max)
        }
        return out
    }
}
