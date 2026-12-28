package app.tvplayer.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When the picture is placed afresh after lip sync is changed. */
class SoundMovesTest {
    private val moves = SoundMoves()
    private var now = 0L
    private fun look(told: Long, playing: Boolean = true, speed: Float = 1f): Boolean {
        now += 10_000
        return moves.moved(told, now, playing, speed)
    }

    @Test fun nothingHappensWhileTheSoundStaysPut() {
        moves.settle(40_000)
        repeat(50) { assertFalse(look(40_000)) }
    }

    @Test fun laterIsOnceAndAtOnce() {
        assertTrue(look(10_000))
        repeat(5) { assertFalse(look(10_000)) }
        assertTrue(look(20_000))
    }

    @Test fun earlierGoesOnUntilTheSoundHasCaughtUp() {
        assertTrue(look(-20_000))
        assertTrue(look(-20_000))
        assertTrue(look(-20_000))
        assertFalse(look(-20_000))
        // Another press before then adds to it.
        assertTrue(look(-30_000))
        assertTrue(look(-50_000))
        assertTrue(look(-50_000))
        assertTrue(look(-50_000))
        assertFalse(look(-50_000))
    }

    @Test fun pausedItWaitsForThePlayingToGoOn() {
        assertTrue(look(-10_000, playing = false))
        repeat(20) { assertTrue(look(-10_000, playing = false)) }
        assertTrue(look(-10_000))
        assertFalse(look(-10_000))
    }

    @Test fun startingAfreshNothingMoves() {
        assertTrue(look(-200_000))
        moves.settle(100_000)
        assertFalse(look(100_000))
    }
}
