package app.tvplayer.core.live

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RetryTest {
    /** Every wait before the copy is given up on. */
    private fun waits(failure: CopyFailure, started: Boolean = false, another: Boolean = true): List<Long> =
        (1..20).map { Retry.next(failure, it, started, another) }.takeWhile { it is NextStep.AskAgain }.map { (it as NextStep.AskAgain).afterMillis }

    @Test
    fun readsTheAnswer() {
        assertEquals(CopyFailure.GONE, Retry.kindOf(404))
        assertEquals(CopyFailure.GONE, Retry.kindOf(410))
        for (busy in listOf(401, 403, 429, 456, 458, 500, 503, 509)) assertEquals(CopyFailure.BUSY, Retry.kindOf(busy))
        assertEquals(CopyFailure.DROPPED, Retry.kindOf(null))
        assertEquals(CopyFailure.SILENT, Retry.kindOf(null, silent = true))
    }

    @Test
    fun aCopyThatWontStartGivesWayQuickly() {
        assertEquals(listOf(500L), waits(CopyFailure.GONE))
        assertEquals(listOf(700L, 1_500L), waits(CopyFailure.BUSY))
        assertEquals(listOf(700L), waits(CopyFailure.DROPPED))
        assertEquals(emptyList<Long>(), waits(CopyFailure.SILENT))
    }

    @Test
    fun theLastCopyIsAsPatientAsEver() {
        for (failure in CopyFailure.entries - CopyFailure.BAD_ADDRESS) {
            assertEquals(listOf(1_000L, 2_000L, 4_000L), waits(failure, another = false))
            assertEquals(listOf(1_000L, 2_000L, 4_000L), waits(failure, started = true, another = false))
        }
    }

    @Test
    fun aChannelBeingWatchedMovesOnAsSoonAsBefore() {
        assertEquals(listOf(1_000L, 2_000L, 4_000L), waits(CopyFailure.DROPPED, started = true))
        assertEquals(listOf(1_000L, 2_000L, 4_000L), waits(CopyFailure.GONE, started = true))
        assertEquals(listOf(1_000L), waits(CopyFailure.SILENT, started = true))
    }

    @Test
    fun pausedOrRewoundItKeepsTrying() {
        val waits = (1..500).map { (Retry.next(CopyFailure.GONE, it, started = true, another = true, canWait = true) as NextStep.AskAgain).afterMillis }
        assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L), waits.take(4))
        // At least five minutes of the quicker tries, then never more than one a minute.
        assertTrue(waits.takeWhile { it < 60_000 }.sum() >= 300_000)
        assertEquals(60_000L, waits.last())
    }

    @Test
    fun anAddressThatCantBeAskedForIsNotAskedForAgain() {
        assertEquals(NextStep.MoveOn, Retry.next(CopyFailure.BAD_ADDRESS, 1, started = false, another = false))
        assertEquals(NextStep.MoveOn, Retry.next(CopyFailure.BAD_ADDRESS, 1, started = true, another = true, canWait = true))
    }

    @Test
    fun leavesTheBoxSomeRoom() {
        val mb = 1024L * 1024
        assertNull(RecordingRoom.bytesFor(0))
        assertNull(RecordingRoom.bytesFor(250 * mb))
        assertNull(RecordingRoom.bytesFor(399 * mb))
        assertEquals(100 * mb, RecordingRoom.bytesFor(400 * mb))
        assertEquals(500 * mb, RecordingRoom.bytesFor(1_000 * mb))
        assertEquals(8 * 1024 * mb, RecordingRoom.bytesFor(100_000 * mb))
    }
}
