package app.tvplayer.core.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TilePickTest {
    private val rows = listOf(TileRow("resume", listOf("a", "b", "c")), TileRow("mine", listOf("d")), TileRow("live", listOf("e", "f")))

    @Test fun followsTheTileWhenItsRowIsReordered() {
        val after = listOf(TileRow("new", listOf("x")), TileRow("resume", listOf("c", "a", "b")))
        assertEquals(TileSpot(1, 0), TilePicks.landing(after, TilePick("resume", "c", 0, 2)))
    }

    @Test fun aRemovedTileGivesWayToTheNextThenTheLast() {
        assertEquals(TileSpot(0, 1), TilePicks.landing(rows, TilePick("resume", "gone", 0, 1)))
        assertEquals(TileSpot(0, 2), TilePicks.landing(rows, TilePick("resume", "gone", 0, 3)))
        assertNull(TilePicks.find(rows, TilePick("resume", "gone", 0, 1)))
    }

    @Test fun aRowThatHasGoneGivesWayToTheOneInItsPlace() {
        val after = listOf(rows[0], rows[2])
        assertEquals(TileSpot(1, 0), TilePicks.landing(after, TilePick("mine", "d", 1, 0)))
        assertEquals(TileSpot(1, 0), TilePicks.landing(after, TilePick("last", "z", 5, 3)))
    }

    @Test fun nothingLeftIsNowhere() {
        assertNull(TilePicks.landing(emptyList(), TilePick("mine", "d", 1, 0)))
        assertNull(TilePicks.landing(listOf(TileRow("mine", emptyList())), TilePick("mine", "d", 0, 0)))
    }
}
