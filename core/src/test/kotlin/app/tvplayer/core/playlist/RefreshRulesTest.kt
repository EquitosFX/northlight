package app.tvplayer.core.playlist

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RefreshRulesTest {
    @Test fun anEmptyAnswerIsNextToNothingOnlyWhereThereWasSomething() {
        assertTrue(RefreshRules.nextToNothing(before = 80_000, found = 0))
        assertTrue(RefreshRules.nextToNothing(before = 1, found = 0))
        assertFalse(RefreshRules.nextToNothing(before = 0, found = 0))
    }

    @Test fun oneNoticeChannelIsNextToNothingButASmallerListIsNot() {
        assertTrue(RefreshRules.nextToNothing(before = 20_000, found = 1))
        assertFalse(RefreshRules.nextToNothing(before = 20_000, found = 5_000))
        assertFalse(RefreshRules.nextToNothing(before = 10, found = 1))
        assertFalse(RefreshRules.nextToNothing(before = 5, found = 50_000_000))
    }

    @Test fun aSecondDoubtfulAnswerIsBelievedHoursLaterNotMinutes() {
        val first = 1_000_000_000L
        assertTrue(RefreshRules.stillDoubted(null, first))
        assertTrue(RefreshRules.stillDoubted(first, first + 60_000))
        assertFalse(RefreshRules.stillDoubted(first, first + RefreshRules.BELIEVED_AFTER_MILLIS))
    }
}
