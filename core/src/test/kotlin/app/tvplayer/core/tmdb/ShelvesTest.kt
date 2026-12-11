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
