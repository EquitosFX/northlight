package app.tvplayer.core.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FinishedTest {
    private fun min(m: Double) = (m * 60_000).toLong()

    @Test fun filmStoppedAtTheCreditsIsFinished() {
        assertTrue(Finished.isOver(min(115.0), min(120.0)))
        assertFalse(Finished.isOver(min(110.0), min(120.0)))
    }

    @Test fun knownCreditsCount() {
        assertTrue(Finished.isOver(min(111.0), min(120.0), min(110.0)))
        // Nonsense timings (credits a third of the way in) are left alone.
        assertFalse(Finished.isOver(min(50.0), min(120.0), min(40.0)))
    }

    @Test fun shortEpisodesKeepTwoMinutes() {
        assertFalse(Finished.isOver(min(19.5), min(22.0)))
        assertTrue(Finished.isOver(min(20.5), min(22.0)))
    }

    @Test fun unknownLengthIsNeverOver() = assertFalse(Finished.isOver(min(50.0), 0))
}
