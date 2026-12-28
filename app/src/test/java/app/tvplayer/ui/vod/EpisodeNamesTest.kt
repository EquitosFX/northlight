package app.tvplayer.ui.vod

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** An episode's own name, taken from what the playlist calls it. */
class EpisodeNamesTest {
    @Test fun theNameAfterTheEpisodeNumber() {
        assertEquals("The Way Things Are Now", ownEpisodeName("From - S01E02 - The Way Things Are Now", "From"))
        assertEquals("The Way Things Are Now", ownEpisodeName("From - S01E02 - The Way Things Are Now", "EN - From (2022) 4K"))
        assertEquals("Cold Case", ownEpisodeName("Episode 1: Cold Case", "Cobalt Street"))
    }

    @Test fun noNameWhenItOnlySaysWhichEpisode() {
        assertNull(ownEpisodeName("Episode 2", "From"))
        assertNull(ownEpisodeName("S01E02", "From"))
        assertNull(ownEpisodeName("From", "From"))
        assertNull(ownEpisodeName(null, "From"))
    }

    /** The last series' pattern is kept: another series' episodes mustn't be read by it. */
    @Test fun oneSeriesAfterAnother() {
        assertEquals("Pilot", ownEpisodeName("Dark S01E01 Pilot", "EN - Dark 4K"))
        assertEquals("Dark Skies", ownEpisodeName("Fargo S01E01 Dark Skies", "EN - Fargo 4K"))
        assertEquals("Pilot", ownEpisodeName("Dark S01E01 Pilot", "EN - Dark 4K"))
    }
}
