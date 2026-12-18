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

    /** The Holiday Collection's kind (Christmas films and series together, in season). */
    const val CHRISTMAS = "christmas"

    private const val CHRISTMAS_KEYWORD = 207317

    /** A page of TMDB's Christmas films or series, with [extra] narrowing it (a genre, a time). */
    private fun xmas(t: String, page: Int, sort: String = "popularity.desc", votes: Int = 20, extra: String = "") =
        "$BASE/discover/$t?language=en-GB&with_keywords=$CHRISTMAS_KEYWORD&include_adult=false&sort_by=$sort&vote_count.gte=$votes&page=$page$extra"

    /** Kinds whose rows mix films and series (each address says which it asks for). */
    fun mixed(kind: String): Boolean = kind == DOCUMENTARIES || kind == CHRISTMAS

    /**
     * The Holiday Collection's rows: TMDB's Christmas films and series matched to the playlists, as the
     * streaming apps gather theirs each December, plus the playlists' own Christmas titles. [today] is
     * "2026-12-18", for the newest ones.
     */
    fun christmas(today: String): List<Shelf> {
        val year = today.take(4).toIntOrNull() ?: 2026
        fun dateKey(t: String) = if (t == "movie") "primary_release_date" else "first_air_date"
        return listOf(
            Shelf("top", "Top 10 Christmas films and series", Look.TOP10, urls = both(3) { t, n -> xmas(t, n) }),
            Shelf("recent", "Christmas in your playlists", Look.POSTER, Source.RECENT),
            Shelf("family", "Family Christmas", Look.WIDE, urls = both(2) { t, n -> xmas(t, n, extra = "&with_genres=10751") }, notIn = listOf("top")),
            Shelf(
                "new", "New this Christmas", Look.POSTER,
                urls = both(2) { t, n -> xmas(t, n, votes = 5, extra = "&${dateKey(t)}.gte=${year - 1}-01-01") },
            ),
            Shelf("comedy", "Festive comedies", Look.POSTER, urls = (1..3).map { xmas("movie", it, extra = "&with_genres=35") }, notIn = listOf("top")),
            Shelf("animated", "Animated Christmas", Look.POSTER, urls = both(2) { t, n -> xmas(t, n, extra = "&with_genres=16") }),
            Shelf("romance", "Christmas romance", Look.POSTER, urls = (1..2).map { xmas("movie", it, extra = "&with_genres=10749") }),
            Shelf("tv", "Christmas TV", Look.WIDE, urls = (1..3).map { xmas("tv", it) }, notIn = listOf("top")),
            Shelf(
                "classics", "Christmas classics", Look.POSTER,
                urls = (1..3).map { xmas("movie", it, sort = "vote_count.desc", votes = 300, extra = "&primary_release_date.lte=2005-12-31") },
            ),
        )
    }

    /** The Documentaries section's kind (films and series together). */
    const val DOCUMENTARIES = "documentaries"

    private const val DOCUMENTARY = 99

    /** A page of TMDB's documentary films or series ([t] "movie" or "tv"), sorted by [sort], with at least [votes] votes. */
    private fun docs(t: String, page: Int, sort: String = "popularity.desc", votes: Int = 40, extra: String = "") =
        "$BASE/discover/$t?language=en-GB&with_genres=$DOCUMENTARY&sort_by=$sort&vote_count.gte=$votes&page=$page$extra"

    /** Films and series together, a page of each in turn. */
    private fun both(pages: Int, page: (t: String, n: Int) -> String) = (1..pages).flatMap { n -> listOf("movie", "tv").map { page(it, n) } }

    /**
     * The Documentaries section's rows: TMDB's documentary films and series together, matched to the
     * playlists, plus the playlists' own documentary categories. [today] is "2026-12-12", for the rows
     * that look at recent ones.
     */
    fun documentaries(today: String): List<Shelf> {
        val year = today.take(4).toIntOrNull() ?: 2026
        fun dateKey(t: String) = if (t == "movie") "primary_release_date" else "first_air_date"
        return listOf(
            Shelf("top-week", "Top 10 documentaries right now", Look.TOP10, urls = both(3) { t, n -> docs(t, n) }),
            Shelf("recent", "Documentaries in your playlists", Look.POSTER, Source.RECENT),
            Shelf(
                "trending-day", "Trending documentaries", Look.WIDE,
                urls = both(3) { t, n -> docs(t, n, votes = 10, extra = "&${dateKey(t)}.gte=${year - 2}-01-01") },
                notIn = listOf("top-week"),
            ),
            Shelf(
                "new", "New documentaries", Look.POSTER,
                urls = both(2) { t, n -> docs(t, n, sort = "${dateKey(t)}.desc", votes = 5, extra = "&${dateKey(t)}.lte=$today") },
            ),
            Shelf("series", "Documentary series", Look.POSTER, urls = (1..3).map { docs("tv", it) }, notIn = listOf("top-week")),
            Shelf("films", "Documentary films", Look.POSTER, urls = (1..3).map { docs("movie", it) }, notIn = listOf("top-week")),
            Shelf("acclaimed", "Award-winning and acclaimed", Look.POSTER, urls = both(3) { t, n -> docs(t, n, sort = "vote_average.desc", votes = 300) }),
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
