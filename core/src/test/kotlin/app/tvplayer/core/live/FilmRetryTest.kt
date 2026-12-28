package app.tvplayer.core.live

import org.junit.Assert.assertEquals
import org.junit.Test

class FilmRetryTest {
    /** The waits before each try, until it moves on (or [most] of them). */
    private fun waits(dead: Boolean = false, offline: Boolean = false, unreachable: Boolean = false, played: Boolean = false, most: Int = 20): List<Long> {
        val waits = ArrayList<Long>()
        while (waits.size < most) {
            val step = FilmRetry.next(waits.size, dead, offline, unreachable, played) as? NextStep.AskAgain ?: break
            waits += step.afterMillis
        }
        return waits
    }

    @Test fun aCopyThatIsntThereGivesWayAtOnce() {
        assertEquals(emptyList<Long>(), waits(dead = true))
        assertEquals(emptyList<Long>(), waits(dead = true, played = true))
    }

    @Test fun anyOtherFailureHasThreeMoreGoes() {
        assertEquals(listOf(1_000L, 2_000L, 4_000L), waits())
        // It never played, and the provider can't be reached: a dead server, as far as anyone can tell.
        assertEquals(listOf(1_000L, 2_000L, 4_000L), waits(unreachable = true))
    }

    @Test fun aFilmThatWasPlayingIsGivenLongerWhenTheProviderCantBeReached() {
        assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L, 8_000L, 8_000L), waits(unreachable = true, played = true))
    }

    @Test fun withNoInternetNoCopyIsUsedUp() {
        assertEquals(listOf(1_000L, 2_000L, 4_000L) + List(17) { 8_000L }, waits(offline = true))
        assertEquals(20, waits(offline = true, dead = true).size)
    }
}
