package app.tvplayer.core.pictures

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PictureFailuresTest {
    private var clock = 1_000L
    private val failures = PictureFailures { clock }
    private val minute = 60_000L

    @Test fun aMissingPictureIsLeftForAnHour() {
        failures.missing("http://a.invalid/1.jpg")
        assertTrue(failures.knownBad("http://a.invalid/1.jpg"))
        assertFalse(failures.knownBad("http://a.invalid/2.jpg"))
        clock += 59 * minute
        assertTrue(failures.knownBad("http://a.invalid/1.jpg"))
        clock += 2 * minute
        assertFalse(failures.knownBad("http://a.invalid/1.jpg"))
    }

    @Test fun anErrorPageIsAskedForAgainSooner() {
        failures.unreadable("http://a.invalid/1.jpg")
        assertTrue(failures.knownBad("http://a.invalid/1.jpg"))
        clock += 11 * minute
        assertFalse(failures.knownBad("http://a.invalid/1.jpg"))
    }

    @Test fun aServerIsGivenUpOnAfterThreeInARow() {
        failures.noAnswer("http://a.invalid/1.jpg")
        failures.noAnswer("http://a.invalid/2.jpg")
        assertFalse(failures.knownBad("http://a.invalid/9.jpg"))
        failures.noAnswer("http://a.invalid/3.jpg")
        assertTrue(failures.knownBad("http://a.invalid/9.jpg"))
        assertFalse(failures.knownBad("http://b.invalid/9.jpg"))
    }

    @Test fun anyAnswerStartsTheCountAgain() {
        repeat(2) { failures.noAnswer("http://a.invalid/1.jpg") }
        failures.answered("http://a.invalid/2.jpg")
        repeat(2) { failures.noAnswer("http://a.invalid/1.jpg") }
        assertFalse(failures.serverDown("http://a.invalid/1.jpg"))
    }

    @Test fun aServerIsTriedAgainAfterTwoMinutesAndOneMoreFailureIsEnough() {
        // A screenful failing together counts once, not as a longer wait.
        repeat(8) { failures.noAnswer("http://a.invalid/$it.jpg") }
        clock += 2 * minute + 1
        assertFalse(failures.serverDown("http://a.invalid/1.jpg"))
        failures.noAnswer("http://a.invalid/1.jpg")
        assertTrue(failures.serverDown("http://a.invalid/1.jpg"))
        clock += 2 * minute + 1
        failures.answered("http://a.invalid/1.jpg")
        failures.noAnswer("http://a.invalid/1.jpg")
        assertFalse(failures.serverDown("http://a.invalid/1.jpg"))
    }

    @Test fun theNetworkComingBackClearsServersButNotMissingPictures() {
        repeat(3) { failures.noAnswer("http://a.invalid/1.jpg") }
        failures.missing("http://b.invalid/1.jpg")
        failures.networkBack()
        assertFalse(failures.knownBad("http://a.invalid/1.jpg"))
        assertTrue(failures.knownBad("http://b.invalid/1.jpg"))
    }

    @Test fun onlySoManyAddressesAreKept() {
        for (i in 0..2_000) failures.missing("http://a.invalid/$i.jpg")
        assertFalse(failures.knownBad("http://a.invalid/0.jpg"))
        assertTrue(failures.knownBad("http://a.invalid/2000.jpg"))
    }

    @Test fun oneServerHoweverItIsWritten() {
        assertEquals("http://a.invalid", PictureFailures.serverOf("HTTP://user:pass@A.invalid:80/x@y.jpg"))
        assertEquals("http://a.invalid:8080", PictureFailures.serverOf("http://a.invalid:8080?p=1"))
        assertEquals("https://a.invalid", PictureFailures.serverOf("https://a.invalid:443"))
        assertNull(PictureFailures.serverOf("/images/1.jpg"))
        assertNull(PictureFailures.serverOf("file:///a/1.jpg"))
        assertNull(PictureFailures.serverOf("http:///1.jpg"))
    }
}
