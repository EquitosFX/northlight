package app.tvplayer.core.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupKeepingTest {
    @Test fun aRunOfPressesAllCount() {
        var target: Long? = null
        // The player's own clock hasn't moved in the meantime.
        repeat(5) { target = GatheredSkips.press(target, at = 60_000, by = 10_000, length = 3_600_000) }
        assertEquals(110_000L, target)
        assertEquals(100_000L, GatheredSkips.press(target, at = 60_000, by = -10_000, length = 3_600_000))
    }

    @Test fun skipsStayInsideTheFilm() {
        assertEquals(0L, GatheredSkips.press(null, at = 4_000, by = -10_000, length = 100_000))
        assertEquals(99_000L, GatheredSkips.press(null, at = 95_000, by = 10_000, length = 100_000))
        // Length not known yet: only the start is a limit.
        assertEquals(105_000L, GatheredSkips.press(null, at = 95_000, by = 10_000, length = 0))
    }

    @Test fun arrivingIsNearEnough() {
        assertTrue(GatheredSkips.arrived(110_000, 108_500))
        assertFalse(GatheredSkips.arrived(110_000, 100_300))
    }

    @Test fun aDroppedChannelIsTriedThreeTimes() {
        val again = Reopenings()
        assertFalse(again.trying)
        assertEquals(listOf<Long?>(1_000, 2_000, 4_000, null), List(4) { again.next() })
        assertTrue(again.trying)
        again.startAgain()
        assertFalse(again.trying)
        assertEquals(1_000L as Long?, again.next())
        assertNull(Reopenings(5).also { it.next() }.next())
    }
}
