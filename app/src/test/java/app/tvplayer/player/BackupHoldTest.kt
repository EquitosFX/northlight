package app.tvplayer.player

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch

/** Letting go of the backup player: off the screen's thread, and waited for, but not for ever. */
class BackupHoldTest {
    private fun millis(block: suspend () -> Unit): Long {
        val from = System.nanoTime()
        runBlocking { block() }
        return (System.nanoTime() - from) / 1_000_000
    }

    @Test fun theNextStreamWaitsForTheLast() {
        val done = java.util.Collections.synchronizedList(mutableListOf<String>())
        val hold = BackupHold.take()
        assertTrue(BackupHold.busy)
        hold.letGo(listOf({ Thread.sleep(150) }, { error("one step failing") }, { done += "last step" }))
        runBlocking { BackupHold.awaitFree() }
        assertEquals(listOf("last step"), done)
        assertFalse(BackupHold.busy)
    }

    @Test fun aStuckOneIsNotWaitedForTwice() {
        val stuck = CountDownLatch(1)
        BackupHold.take().letGo(listOf({ stuck.await() }))
        assertTrue(millis { BackupHold.awaitFree(300) } in 200..1_200)
        assertTrue(millis { BackupHold.awaitFree(300) } < 200)
        stuck.countDown()
    }
}
