package app.tvplayer.core.tmdb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TmdbTest {

    @Test
    fun cleansTypicalIptvNames() {
        assertEquals("The Long Ferry" to 2021, TitleCleaner.clean("EN - The Long Ferry (2021) [4K]"))
        assertEquals("Low Tide" to 2019, TitleCleaner.clean("UK: Low Tide (2019)"))
        assertEquals("Signal Fires" to null, TitleCleaner.clean("|NF| Signal Fires 4K"))
        assertEquals("Storm Glass" to null, TitleCleaner.clean("4K-EN - Storm Glass HEVC"))
        assertEquals("Salt and Signal" to 2020, TitleCleaner.clean("[EN] Salt and Signal [2020] [MULTI-SUB]"))
    }

    @Test
    fun leavesNumbersAndHyphensThatBelongToTheTitle() {
        assertEquals("Blade Runner 2049" to 2017, TitleCleaner.clean("Blade Runner 2049 (2017)"))
        assertEquals("WALL-E" to null, TitleCleaner.clean("WALL-E"))
        assertEquals("M3GAN 2.0" to 2025, TitleCleaner.clean("M3GAN 2.0 - 2025"))
        assertEquals("Se7en" to null, TitleCleaner.clean("Se7en"))
    }

    @Test
    fun findsGenresForSuggestions() {
        assertEquals(80, TmdbUrls.genreId("Crime", series = false))
        assertEquals(10765, TmdbUrls.genreId("Sci-Fi & Fantasy", series = true))
        assertEquals(10765, TmdbUrls.genreId("Science Fiction", series = true))
        assertNull(TmdbUrls.genreId("Coming of age", series = false))
        assertTrue(TmdbUrls.discover("movie", 80, 2).contains("/discover/movie?") && TmdbUrls.discover("movie", 80, 2).contains("with_genres=80&page=2"))
    }

    @Test
    fun picksSmallerTmdbPicturesThatStillFillTheSpace() {
        val original = "https://image.tmdb.org/t/p/original/abc.jpg"
        // A poster card about 260 x 390 pixels: w342 is the smallest that fills it.
        assertEquals("https://image.tmdb.org/t/p/w342/abc.jpg", TmdbUrls.smaller(original, 260, 390))
        assertEquals("https://image.tmdb.org/t/p/w342/abc.jpg", TmdbUrls.smaller("https://image.tmdb.org/t/p/w600_and_h900_bestv2/abc.jpg", 260, 390))
        // A wide backdrop space 1380 x 500: needs 1380 wide, bigger than w1280, so left alone.
        assertNull(TmdbUrls.smaller(original, 1380, 500))
        // A wide space 600 x 250 needs a 16:9 picture at least 600 across: w780.
        assertEquals("http://image.tmdb.org/t/p/w780/x.jpg", TmdbUrls.smaller("http://image.tmdb.org/t/p/w1280/x.jpg", 600, 250))
        // Already small enough, not TMDB, unknown size, or no size known: unchanged.
        assertNull(TmdbUrls.smaller("https://image.tmdb.org/t/p/w342/abc.jpg", 260, 390))
        assertNull(TmdbUrls.smaller("https://image.tmdb.org/t/p/w185/abc.jpg", 260, 390))
        assertNull(TmdbUrls.smaller("http://provider.example/images/abc.jpg", 260, 390))
        assertNull(TmdbUrls.smaller("https://image.tmdb.org/t/p/h632/abc.jpg", 260, 390))
        assertNull(TmdbUrls.smaller(original, 0, 390))
    }

    @Test
    fun buildsAddressesAndHandlesBothKindsOfKey() {
        assertEquals(
            "https://api.themoviedb.org/3/search/movie?query=Low+Tide&year=2019&language=en-GB&include_adult=false",
            TmdbUrls.search("movie", "Low Tide", 2019),
        )
        assertTrue(TmdbUrls.search("tv", "X", 2020).contains("first_air_date_year=2020"))
        assertTrue(TmdbUrls.usesBearer("eyJhbGciOiJIUzI1NiJ9.abc"))
        assertEquals("https://x/y?a=1&api_key=abc123", TmdbUrls.withKey("https://x/y?a=1", " abc123 "))
        assertEquals("https://x/y?a=1", TmdbUrls.withKey("https://x/y?a=1", "eyJtoken"))
        assertNull(TmdbUrls.image(null, "w342"))
        assertEquals("https://image.tmdb.org/t/p/w342/a.jpg", TmdbUrls.image("/a.jpg", "w342"))
    }

    @Test
    fun readsSearchResultsForFilmsAndShows() {
        val films = TmdbParser.parseSearch(
            """{"results":[{"id":11,"title":"Low Tide","release_date":"2019-10-04","popularity":5.1},
                           {"id":12,"title":"Low Tide","release_date":"","popularity":9.0},{"title":"no id"}]}""",
        )
        assertEquals(listOf(11L, 12L), films.map { it.id })
        assertEquals(2019, films[0].year)
        assertNull(films[1].year)
        val shows = TmdbParser.parseSearch("""{"results":[{"id":5,"name":"The Paper Round","first_air_date":"2022-01-01"}]}""")
        assertEquals("The Paper Round", shows.single().title)
    }

    @Test
    fun picksTheExactTitleAndYear() {
        val results = listOf(
            TmdbResult(1, "Low Tide Rising", 2019, 50.0),
            TmdbResult(2, "Low Tide", 2001, 10.0),
            TmdbResult(3, "Low Tide", 2019, 1.0),
        )
        assertEquals(3L, TmdbParser.pickBest(results, "Low Tide", 2019)?.id)
        assertEquals(2L, TmdbParser.pickBest(results, "Low Tide", null)?.id)
        assertEquals(1L, TmdbParser.pickBest(results, "Something Else", null)?.id)
        assertNull(TmdbParser.pickBest(emptyList(), "x", null))
    }

    @Test
    fun ofSeveralWithTheSameNameTheWellKnownOneWins() {
        val results = listOf(
            TmdbResult(10, "From", 2014, 1.2, votes = 3),
            TmdbResult(20, "From", 2022, 80.0, votes = 1500),
            TmdbResult(30, "From Scratch", 2022, 40.0, votes = 400),
        )
        assertEquals(20L, TmdbParser.pickBest(results, "From", null)?.id)
        // The year in the playlist still decides.
        assertEquals(10L, TmdbParser.pickBest(results, "From", 2014)?.id)
    }

    @Test
    fun readsFilmAndShowDetails() {
        val film = TmdbParser.parseDetails(
            """
            {"id":11,"title":"Low Tide","release_date":"2019-10-04","overview":"A summer on the shore.",
             "poster_path":"/p.jpg","backdrop_path":"/b.jpg","vote_average":6.8,"runtime":86,
             "genres":[{"id":1,"name":"Drama"},{"id":2,"name":"Thriller"}],
             "credits":{"cast":[{"id":1,"name":"A","character":"Mara","profile_path":"/a.jpg"},{"id":2,"name":"B"},{"id":3,"name":"C"},
                                {"id":4,"name":"D"},{"id":5,"name":"E"},{"id":6,"name":"F"},{"id":7,"name":"G"},{"id":8,"name":"H"},{"id":9,"name":"I"}],
                        "crew":[{"id":20,"name":"Dee Rector","job":"Director"},{"id":21,"name":"Pro Ducer","job":"Producer"}]}}
            """.trimIndent(),
        )
        assertEquals(86, film.runtimeMinutes)
        assertEquals(listOf("Drama", "Thriller"), film.genres)
        assertEquals(8, film.cast.size)
        assertEquals(TmdbPerson(1, "A", "Mara", "https://image.tmdb.org/t/p/w185/a.jpg"), film.cast[0])
        assertEquals(listOf(TmdbPerson(20, "Dee Rector", "Director")), film.directors)
        assertEquals("https://image.tmdb.org/t/p/w1280/b.jpg", film.backdrop)
        assertEquals(6.8, film.rating)

        val show = TmdbParser.parseDetails(
            """{"id":5,"name":"The Paper Round","episode_run_time":[45],"number_of_seasons":3,"vote_average":0,
                "created_by":[{"id":30,"name":"Cree Ator"}]}""",
        )
        assertEquals(listOf(TmdbPerson(30, "Cree Ator", "Creator")), show.directors)
        assertEquals(45, show.runtimeMinutes)
        assertEquals(3, show.seasons)
        assertNull(show.rating)
    }

    @Test
    fun readsPeopleSearchAndCredits() {
        val people = TmdbParser.parsePeopleSearch(
            """{"results":[{"id":31,"name":"Tom Hardy","known_for_department":"Acting","profile_path":"/t.jpg"},{"name":"no id"}]}""",
        )
        assertEquals(listOf(TmdbPerson(31, "Tom Hardy", "Acting", "https://image.tmdb.org/t/p/w185/t.jpg")), people)

        val credits = TmdbParser.parseCredits(
            """
            {"cast":[{"media_type":"movie","title":"Low Tide","release_date":"2019-10-04","character":"Red"},
                     {"media_type":"tv","name":"The Paper Round","first_air_date":"2022-01-01","character":"Ed"},
                     {"media_type":"movie","title":"Low Tide","release_date":"2019-10-04","character":"Again"}],
             "crew":[{"media_type":"movie","title":"Storm Glass","release_date":"2024-02-02","job":"Director"},
                     {"media_type":"person","name":"skip"}]}
            """.trimIndent(),
        )
        assertEquals(listOf("Storm Glass", "The Paper Round", "Low Tide"), credits.map { it.title })
        assertEquals("Director", credits[0].role)
        assertEquals("tv", credits[1].mediaType)
    }

    @Test
    fun matchesCreditsToTheLibraryDespiteUntidyNames() {
        data class Item(val name: String, val series: Boolean = false)
        val library = listOf(
            Item("EN - Low Tide (2019) [4K]"),
            Item("Low Tide (1975)"),
            Item("|NF| The Paper Round", series = true),
            Item("The Paper Round (2022)"),
            Item("Storm Glass"),
            Item("Unrelated Film (2010)"),
        )
        val index = index(library.map { it.name to it.series })
        val found = index.find(
            listOf(
                TmdbCredit("Storm Glass", 2024, "movie", "Director"),
                TmdbCredit("The Paper Round", 2022, "tv", "Ed"),
                TmdbCredit("Low Tide", 2019, "movie", "Red"),
                TmdbCredit("Not In Library", 2020, "movie", null),
            ),
        )
        assertEquals(
            listOf(Item("Storm Glass"), Item("|NF| The Paper Round", series = true), Item("EN - Low Tide (2019) [4K]")),
            found.map { library[it.toInt()] },
        )
        assertEquals(6, index.size)
    }

    /** The first copy of each. */
    private fun LibraryIndex.find(credits: List<TmdbCredit>) = credits.mapNotNull { matches(it).firstOrNull() }.distinct()

    @Test
    fun everyCopyOfATitleIsFound() {
        val dune = TmdbCredit("Harbour", 2021, "movie", null)
        val copies = index(listOf("FR - Harbour (2021)" to false, "Harbour (2021) SD" to false, "Harbour" to true, "EN - Harbour (2021) [4K]" to false, "Harbour 4K" to false))
        assertEquals(listOf(0L, 1L, 3L, 4L), copies.matches(dune))
        // With a remake about, a copy that doesn't say its year could be either.
        val remakes = index(listOf("Harbour" to false, "Harbour (1975)" to false, "Harbour (2021)" to false))
        assertEquals(listOf(2L), remakes.matches(dune))
        assertEquals(listOf(1L), remakes.matches(dune.copy(year = 1974)))
        assertEquals(listOf(0L), remakes.matches(dune.copy(year = 1999)))
        // Films a year apart: the right one, wherever it's listed.
        assertEquals(listOf(1L), index(listOf("Harbour (2020)" to false, "Harbour (2021)" to false)).matches(dune))
        assertTrue(copies.matches(dune.copy(title = "Low Tide")).isEmpty())
        assertEquals(16, index(List(100) { "Harbour" to false }).matches(dune).size)
    }

    private fun index(titles: List<Pair<String, Boolean>>) =
        LibraryIndex.Builder().also { b -> titles.forEachIndexed { i, (name, series) -> b.add(i.toLong(), name, series) } }.build()

    @Test
    fun theFirstOfSeveralCopiesIsFound() {
        // (More than the builder starts with room for, and copies in the order they were added.)
        val names = List(3_000) { "Title ${it % 1_000} (${2000 + it / 1_000 * 5})" }
        val index = index(names.map { it to false })
        assertEquals(listOf(7L), index.find(listOf(TmdbCredit("title 7", null, "movie", null))).map { it }.let { found -> if (found.isEmpty()) index.find(listOf(TmdbCredit("Title 7", 2000, "movie", null))) else found })
        assertEquals(listOf(1_007L), index.find(listOf(TmdbCredit("Title 7", 2005, "movie", null))))
        assertEquals(listOf(2_999L, 0L), index.find(listOf(TmdbCredit("Title 999", 2011, "movie", null), TmdbCredit("TITLE 0", 1999, "movie", null), TmdbCredit("Title 999", 2009, "movie", null))))
        assertTrue(index.find(listOf(TmdbCredit("Title 7", 2005, "tv", null))).isEmpty())
    }

    @Test
    fun theIndexIsReadBackAsItWasWritten() {
        val index = index(listOf("Low Tide (1975)" to false, "A Christmas Carol (1984)" to false, "Low Tide" to true, "Selfish" to false, "Elf (2003)" to false))
        assertEquals(listOf(1L, 4L), index.festive.toList())
        val bytes = index.write("5|99")
        assertNull(LibraryIndex.read(bytes, "5|98"))
        assertNull(LibraryIndex.read(bytes.copyOf(bytes.size - 1), "5|99"))
        val again = LibraryIndex.read(bytes, "5|99")!!
        assertEquals(5, again.size)
        assertEquals(listOf(1L, 4L), again.festive.toList())
        assertEquals(listOf(2L, 0L), again.find(listOf(TmdbCredit("Low Tide", 1990, "tv", null), TmdbCredit("Low Tide", 1975, "movie", null))))
    }

    @Test
    fun keepsRemakesApartByYear() {
        val index = index(listOf("Low Tide (1975)" to false))
        assertTrue(index.find(listOf(TmdbCredit("Low Tide", 2019, "movie", null))).isEmpty())
        assertEquals(listOf(0L), index.find(listOf(TmdbCredit("Low Tide", 1976, "movie", null))))
    }

    @Test
    fun readsRecommendationsAsCredits() {
        val text = """{"page":1,"results":[
            {"id":1,"title":"Low Tide","release_date":"2019-05-01","media_type":"movie"},
            {"id":2,"name":"Harbour Lights","first_air_date":"2021-01-04"},
            {"id":3}
        ]}"""
        val found = TmdbParser.parseRecommendations(text, "tv")
        assertEquals(2, found.size)
        assertEquals(TmdbCredit("Low Tide", 2019, "movie", null), found[0])
        assertEquals(TmdbCredit("Harbour Lights", 2021, "tv", null), found[1])
    }

    @Test
    fun readsTheTitleLogoPreferringEnglish() {
        val text = """{"logos":[{"iso_639_1":"de","file_path":"/de.png"},{"iso_639_1":"en","file_path":"/en.svg"},
            {"iso_639_1":"en","file_path":"/en.png"}]}"""
        assertEquals("https://image.tmdb.org/t/p/w500/en.png", TmdbParser.parseLogo(text))
        assertEquals(null, TmdbParser.parseLogo("""{"logos":[]}"""))
    }

    @Test
    fun readsASeason() {
        val text = """{"episodes":[{"episode_number":1,"name":"A Shadow of the Past","overview":"It begins.",
            "still_path":"/s1.jpg","runtime":66,"air_date":"2022-09-01","vote_average":7.1},{"name":"no number"}]}"""
        val episodes = TmdbParser.parseSeason(text)
        assertEquals(1, episodes.size)
        assertEquals(
            TmdbEpisode(1, "A Shadow of the Past", "It begins.", "https://image.tmdb.org/t/p/w300/s1.jpg", 66, "2022-09-01", 7.1),
            episodes[0],
        )
    }

    @Test
    fun picksTheOfficialTrailer() {
        val text = """{"results":[{"site":"YouTube","key":"teaser1","type":"Teaser","official":true},
            {"site":"Vimeo","key":"v1","type":"Trailer","official":true},
            {"site":"YouTube","key":"fan","type":"Trailer","official":false},
            {"site":"YouTube","key":"real","type":"Trailer","official":true},
            {"site":"YouTube","key":"bts","type":"Behind the Scenes","official":true}]}"""
        assertEquals("real", TmdbParser.parseTrailer(text))
        assertEquals(null, TmdbParser.parseTrailer("""{"results":[{"site":"YouTube","key":"b","type":"Featurette"}]}"""))
    }
}
