package app.tvplayer.core.vod

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NewestEpisodeTest {
    @Test fun theLastOfTheLastSeason() {
        val newest = NewestEpisode.of(listOf(1 to 22, 2 to 3, 2 to 1, 0 to 40))!!
        assertEquals(NewestEpisode(2, 3), newest)
        assertEquals(newest, NewestEpisode.decode(newest.encode()))
        assertNull(NewestEpisode.of(emptyList()))
        assertNull(NewestEpisode.decode(null))
        assertNull(NewestEpisode.decode("12"))
        assertNull(NewestEpisode.decode("a.1"))
    }

    @Test fun aShorterListForAWhileIsNoNews() {
        val seen = NewestEpisode(3, 6)
        val short = NewestEpisode(3, 2)
        assertFalse(short > seen)
        // All of them again: still nothing new.
        assertFalse(NewestEpisode(3, 6) > seen.after(short))
        assertTrue(NewestEpisode(3, 7) > seen.after(short))
        assertTrue(NewestEpisode(4, 1) > seen)
    }
}
