package app.tvplayer.core.subtitles

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenSubtitlesTest {

    @Test
    fun searchesFilmsByTmdbIdAndEpisodesByTheirSeries() {
        assertEquals(
            "https://api.opensubtitles.com/api/v1/subtitles?foreign_parts_only=exclude&languages=en&order_by=download_count&order_direction=desc&tmdb_id=27205",
            OpenSubtitles.searchUrl(SubtitleQuery(tmdbId = 27205), "en"),
        )
        assertEquals(
            "https://api.opensubtitles.com/api/v1/subtitles?episode_number=3&foreign_parts_only=exclude&languages=pt-pt&order_by=download_count&order_direction=desc&parent_tmdb_id=1399&season_number=1",
            OpenSubtitles.searchUrl(SubtitleQuery(tmdbId = 5, seriesTmdbId = 1399, season = 1, episode = 3), "pt-PT"),
        )
    }

    @Test
    fun fallsBackToTheTitle() {
        assertEquals(
            "https://api.opensubtitles.com/api/v1/subtitles?foreign_parts_only=exclude&languages=en&query=the%20long%20thaw&year=2021",
            OpenSubtitles.searchUrl(SubtitleQuery(title = "The Long Thaw", year = 2021), "en"),
        )
        assertEquals(
            "https://api.opensubtitles.com/api/v1/subtitles?episode_number=3&foreign_parts_only=exclude&languages=en&query=cobalt%20street&season_number=1",
            OpenSubtitles.searchUrl(SubtitleQuery(title = "Cobalt Street", season = 1, episode = 3), "en"),
        )
    }

    @Test
    fun readsResultsMostDownloadedFirstWithHearingImpairedLast() {
        val reply = """{"total_count":3,"data":[
            {"id":"1","attributes":{"language":"en","release":"Film.2021.WEB","download_count":50,"hearing_impaired":false,"files":[{"file_id":11,"file_name":"a.srt"}]}},
            {"id":"2","attributes":{"language":"en","release":"","download_count":900,"hearing_impaired":true,"files":[{"file_id":22,"file_name":"b.srt"}]}},
            {"id":"3","attributes":{"language":"en","release":"Film.2021.BluRay","download_count":300,"hearing_impaired":false,"files":[{"file_id":33,"file_name":"c.srt"}]}},
            {"id":"4","attributes":{"language":"en","files":[]}}]}"""
        val results = OpenSubtitles.parseSearch(reply)
        assertEquals(listOf(33L, 11L, 22L), results.map { it.fileId })
        assertEquals("b.srt", results.last().release)
    }

    private fun reply(vararg attributes: String) = attributes.withIndex().joinToString(",", """{"data":[""", "]}") { (i, a) ->
        """{"attributes":{"files":[{"file_id":${i + 1}}],$a}}"""
    }

    private fun order(reply: String, fit: SubtitleFit) = OpenSubtitles.parseSearch(reply, fit).map { it.fileId.toInt() }

    @Test
    fun putsTheOnesMadeForThisCopyFirst() {
        val speeds = reply(
            """"fps":25,"download_count":9000""", """"download_count":50""", """"fps":"23.976","download_count":10""",
            """"fps":23.976,"ai_translated":true,"download_count":99""", """"fps":29.97,"download_count":5""",
        )
        // At the film's own speed, then a computer's, then not said, then at another speed.
        assertEquals(listOf(3, 5, 4, 2, 1), order(speeds, SubtitleFit(frameRate = 24f)))
        assertEquals(listOf(1, 2, 3, 5, 4), order(speeds, SubtitleFit(frameRate = 50f)))
        // Not known: the speed makes no odds.
        assertEquals(listOf(1, 2, 3, 5, 4), order(speeds, SubtitleFit()))

        val versions = reply(
            """"release":"Film.2021.EXTENDED.BluRay","download_count":900""", """"release":"Film.2021.WEB-DL","download_count":20""",
            """"release":"Film 2021","download_count":500""", """"release":"Film.2021.1080p.WEBRip","from_trusted":true,"download_count":1""",
        )
        assertEquals(listOf(4, 2, 3, 1), order(versions, SubtitleFit(names = "Film (2021) WEB")))
        assertEquals(1, order(versions, SubtitleFit(names = "Film Extended · 4K")).first())
        assertEquals(listOf(4, 3, 2, 1), order(versions, SubtitleFit()))
    }

    @Test
    fun leavesOutFilesWithOnlyTheForeignLines() {
        assertEquals(listOf(2), order(reply(""""foreign_parts_only":true""", """"foreign_parts_only":false"""), SubtitleFit()))
    }

    @Test
    fun searchesOnceMoreByName() {
        val film = SubtitleQuery(tmdbId = 5, title = "Up", year = 2009)
        assertEquals(SubtitleQuery(title = "Up", year = 2009), OpenSubtitles.byName(film))
        assertEquals(SubtitleQuery(season = 1, episode = 3, title = "Show"), OpenSubtitles.byName(SubtitleQuery(seriesTmdbId = 9, season = 1, episode = 3, title = "Show")))
        assertEquals(null, OpenSubtitles.byName(SubtitleQuery(title = "Up")))
        assertEquals(null, OpenSubtitles.byName(SubtitleQuery(tmdbId = 5)))
        // The film itself comes before others with its name in theirs, and an episode goes by its series.
        val found = reply(
            """"download_count":900,"feature_details":{"title":"Up in the Air"}""", """"download_count":3,"feature_details":{"title":"Up"}""",
            """"download_count":2,"feature_details":{"title":"Pilot","parent_title":"UP!"}""",
        )
        assertEquals(listOf(2, 3, 1), order(found, SubtitleFit(title = "Up")))
    }

    @Test
    fun readsTokensLinksAndExplainsErrors() {
        assertEquals("abc", OpenSubtitles.parseToken("""{"user":{},"token":"abc","status":200}"""))
        assertEquals("https://dl.opensubtitles.org/x.srt", OpenSubtitles.parseDownloadLink("""{"link":"https://dl.opensubtitles.org/x.srt","remaining":4}"""))
        try {
            OpenSubtitles.parseDownloadLink("""{"message":"You have downloaded your allowed 5 subtitles"}""")
            throw AssertionError("expected failure")
        } catch (e: SubtitlesException) {
            assertTrue(e.message!!.contains("allowed 5"))
        }
        assertTrue(OpenSubtitles.explain(429).contains("limit"))
        assertEquals("""{"file_id":42,"sub_format":"srt"}""", OpenSubtitles.downloadBody(42))
    }

    @Test
    fun findsSeasonAndEpisodeInTitles() {
        assertEquals(1 to 3, OpenSubtitles.seasonEpisode("Cobalt Street · S1 E3"))
        assertEquals(2 to 10, OpenSubtitles.seasonEpisode("Show S02E10 Title"))
        assertEquals(null, OpenSubtitles.seasonEpisode("Just a film"))
    }
}
