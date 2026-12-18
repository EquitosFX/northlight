package app.tvplayer.core.intro

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LearnedSkipsTest {
    @Test
    fun skippingTheTitlesEarlyIsLearntAsTheIntro() {
        assertEquals(Segment(62_000, 152_000), LearnedSkips.introFrom(62_000, 152_000))
        assertEquals(Segment(null, 40_000), LearnedSkips.introFrom(2_000, 40_000))
        // Too late, too short or too long: not an intro.
        assertNull(LearnedSkips.introFrom(20 * 60_000, 20 * 60_000 + 60_000))
        assertNull(LearnedSkips.introFrom(60_000, 65_000))
        assertNull(LearnedSkips.introFrom(60_000, 10 * 60_000))
    }

    @Test
    fun nextEpisodeBeforeTheEndIsLearntAsTheCredits() {
        assertEquals(90_000L, LearnedSkips.creditsFrom(90_000, 50 * 60_000))
        assertNull(LearnedSkips.creditsFrom(20 * 60_000, 50 * 60_000))
        assertEquals(60_000L, LearnedSkips.usual(listOf(90_000, 60_000, 55_000)))
        assertEquals(Segment(null, 40_000), LearnedSkips.decode(LearnedSkips.encode(Segment(null, 40_000))))
    }

    @Test
    fun otherDatabasesAnswersAreRead() {
        val skipDb = IntroDb.parse("""{"segments":{"intro":{"start_ms":61000,"end_ms":91000},"recap":null,"outro":{"start_ms":2760000,"end_ms":2820000}}}""")
        assertEquals(listOf(Segment(61_000, 91_000)), skipDb.intro)
        assertEquals(listOf(Segment(2_760_000, 2_820_000)), skipDb.credits)
        val legacy = IntroDb.parse("""{"start": 2.5, "end": 58.0}""")
        assertEquals(listOf(Segment(2_500, 58_000)), legacy.intro)
        val merged = IntroDb.merge(listOf(IntroSegments(recap = listOf(Segment(null, 30_000))), skipDb))
        assertEquals(listOf(Segment(null, 30_000)), merged.recap)
        assertEquals(listOf(Segment(61_000, 91_000)), merged.intro)
    }
}
