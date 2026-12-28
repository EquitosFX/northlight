package app.tvplayer.core.player

import app.tvplayer.core.player.PictureRescue.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PictureRescueTest {
    private fun next(profile: Int? = null, plain: Boolean = false, backup: Boolean = true, fourK: Boolean = true, box4K: Boolean = true, copies: Int = 0) =
        PictureRescue.next(profile, plain, backup, fourK, box4K, copies)

    @Test fun dolbyVisionIsTriedAsOrdinaryHdrFirst() {
        assertEquals(Step.PLAIN_DOLBY, next(profile = 7))
        assertEquals(Step.PLAIN_DOLBY, next(profile = 8, copies = 2))
        assertEquals(Step.BACKUP_PLAYER, next(profile = 7, plain = true))
        // Profile 5 has no ordinary picture in it.
        assertEquals(Step.BACKUP_PLAYER, next(profile = 5))
    }

    /** The backup player shows profile 5 in green and purple, so any other copy is better. */
    @Test fun profileFiveGoesToAnotherCopyWhenThereIsOne() {
        assertEquals(Step.OTHER_COPY, next(profile = 5, copies = 1))
        assertEquals(Step.OTHER_COPY, next(profile = 5, copies = 1, backup = false))
        assertEquals(Step.BACKUP_PLAYER, next(profile = 5, copies = 0))
        assertEquals(Step.BACKUP_PLAYER, next(profile = 8, plain = true, copies = 1))
    }

    @Test fun theBackupPlayerComesBeforeALesserCopy() {
        assertEquals(Step.BACKUP_PLAYER, next(copies = 3))
        assertEquals(Step.OTHER_COPY, next(backup = false, copies = 3))
        assertEquals(Step.OTHER_COPY, next(backup = false))
    }

    @Test fun aBoxThatCannotShow4KGoesToAnotherCopy() {
        assertEquals(Step.OTHER_COPY, next(box4K = false, copies = 1))
        assertEquals(Step.BACKUP_PLAYER, next(box4K = false, copies = 0))
        assertEquals(Step.BACKUP_PLAYER, next(box4K = false, fourK = false, copies = 1))
    }

    @Test fun profilesAreRead() {
        assertEquals(7 as Int?, PictureRescue.dolbyProfile("video/dolby-vision", "dvhe.07.06"))
        assertEquals(8 as Int?, PictureRescue.dolbyProfile("video/dolby-vision", "hev1.08.06"))
        assertEquals(5 as Int?, PictureRescue.dolbyProfile("video/dolby-vision", "dvh1.05.09"))
        assertNull(PictureRescue.dolbyProfile("video/hevc", "hvc1.2.4.L153"))
        assertNull(PictureRescue.dolbyProfile("video/dolby-vision", null))
    }

    /** The bug that left films black: nudged every four seconds, eight seconds of darkness was never reached. */
    @Test fun interruptionsDoNotStartTheCountAgain() {
        val dark = DarkTime(8_000)
        var givenUpAt: Int? = null
        for (halfSecond in 1..40) {
            // Every fourth second it's nudged, and loads for a moment.
            if (dark.passed(500, playing = halfSecond % 8 != 0)) {
                givenUpAt = halfSecond
                break
            }
        }
        assertTrue("given up on after ${givenUpAt ?: "never"} half seconds", givenUpAt != null && givenUpAt <= 20)
    }
}
