package app.tvplayer.core.tmdb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ShelvesTest {
    @Test fun aShortListForFilmsAndSeries() {
        for (series in listOf(false, true)) {
            val shelves = Shelves.of(series)
            assertTrue("no more than a dozen rows", shelves.size in 6..12)
            assertEquals("ids are unique", shelves.size, shelves.map { it.id }.toSet().size)
            assertTrue(shelves.first().title.startsWith("Top 10"))
            shelves.filter { it.source == Shelves.Source.TMDB }.forEach { assertTrue(it.id, it.urls.isNotEmpty()) }
            assertTrue(shelves.flatMap { it.urls }.all { it.contains(if (series) "/tv" else "/movie") })
        }
    }

    @Test fun documentariesMixFilmsAndSeries() {
        val shelves = Shelves.documentaries("2026-12-12")
        assertTrue(shelves.size in 5..10)
        assertEquals(shelves.size, shelves.map { it.id }.toSet().size)
        val urls = shelves.flatMap { it.urls }
        assertTrue(urls.all { it.contains("with_genres=99") })
        assertTrue(urls.any { it.contains("/discover/movie") } && urls.any { it.contains("/discover/tv") })
        assertTrue("one sort per address", urls.all { Regex("sort_by=").findAll(it).count() == 1 })
        assertTrue(urls.any { it.contains("first_air_date.gte=2024-01-01") })
    }

    @Test fun chartsDoNotRepeatEachOther() {
        val shelves = Shelves.of(false)
        val found = mapOf(
            "top-week" to (1..15).map { "w$it" },
            "trending-day" to listOf("w1", "w2", "d1", "d1", "w12"),
            "top-month" to listOf("w3", "d1", "m1", "m2"),
            "acclaimed" to listOf("w1", "a1"),
        )
        val filled = Shelves.fill(shelves, found) { it }
        assertEquals((1..10).map { "w$it" }, filled["top-week"])
        assertEquals("trending leaves out the Top 10 and repeats", listOf("d1", "w12"), filled["trending-day"])
        assertEquals(listOf("m1", "m2"), filled["top-month"])
        assertEquals("other rows may share titles", listOf("w1", "a1"), filled["acclaimed"])
        assertEquals(emptyList<String>(), filled["because"])
    }
}
