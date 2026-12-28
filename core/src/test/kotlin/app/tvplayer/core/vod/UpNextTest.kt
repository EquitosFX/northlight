package app.tvplayer.core.vod

import app.tvplayer.core.vod.UpNext.Choice
import app.tvplayer.core.vod.UpNext.Place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UpNextTest {
    private val episodes = List(6) { "e${it + 1}" }

    private fun choose(places: List<Place> = emptyList(), last: String? = null, lastAt: Long = 0, finished: Set<String> = emptySet()) =
        UpNext.choose(episodes, places, last, lastAt) { it in finished }

    @Test fun nothingWatchedYet() {
        assertEquals(Choice(0, false), choose())
        assertNull(UpNext.choose(emptyList(), emptyList(), "e1", 5) { true })
    }

    @Test fun severalInARow() {
        // E1 to E3 seen, E4 part-way.
        assertEquals(Choice(3, true), choose(listOf(Place("e4", 600_000, 400)), "e4", 300, setOf("e1", "e2", "e3")))
        // E4 finished too: E5 waits, not started.
        assertEquals(Choice(4, false), choose(listOf(Place("e5", 0, 500)), "e4", 300, setOf("e1", "e2", "e3", "e4")))
        // From a build that only noted the first one played, and not when.
        assertEquals(Choice(3, true), choose(listOf(Place("e4", 600_000, 400)), "e1", 0, setOf("e1", "e2", "e3")))
    }

    @Test fun skippedPartWay() {
        // E1 left part-way for E2, which has only just started (no place kept yet).
        assertEquals(Choice(1, false), choose(listOf(Place("e1", 600_000, 200)), "e2", 201))
        assertEquals(Choice(1, false), choose(listOf(Place("e1", 600_000, 200)), "e2", 200))
        // And once it has.
        assertEquals(Choice(1, true), choose(listOf(Place("e1", 600_000, 200), Place("e2", 60_000, 300)), "e2", 201))
    }

    @Test fun furtherOnAnotherBox() {
        assertEquals(Choice(5, false), choose(listOf(Place("e6", 0, 900)), "e1", 100, setOf("e1")))
        // An older place from there doesn't take over.
        assertEquals(Choice(3, false), choose(listOf(Place("e1", 60_000, 50)), "e3", 100, setOf("e3")))
    }

    @Test fun theFinale() {
        assertEquals(Choice(0, false), choose(last = "e6", lastAt = 100, finished = episodes.toSet()))
        // Started again after being seen.
        assertEquals(Choice(1, true), choose(listOf(Place("e2", 60_000, 200)), "e2", 190, episodes.toSet()))
    }

    @Test fun aNextEpisodeLeftPartWayEarlierIsResumed() {
        assertEquals(Choice(3, true), choose(listOf(Place("e4", 60_000, 50)), "e3", 100, setOf("e3")))
    }

    @Test fun anEpisodeNoLongerListed() {
        assertEquals(Choice(2, true), choose(listOf(Place("e3", 60_000, 50)), "gone", 100))
        assertEquals(Choice(0, false), choose(last = "gone", lastAt = 100))
    }
}
