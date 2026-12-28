package app.tvplayer.core.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KeptTrackTest {
    private val ac3 = "audio/ac3"
    private val aac = "audio/mp4a-latm"

    private fun sound(saved: KeptTrack, vararg there: KeptTrack): Int =
        there.indices.filter { saved.soundMatch(there[it]) > 0 }.maxByOrNull { saved.soundMatch(there[it]) } ?: -1

    private fun words(saved: KeptTrack, vararg there: KeptTrack): Int =
        there.indices.filter { saved.subtitleMatch(there[it]) > 0 }.maxByOrNull { saved.subtitleMatch(there[it]) } ?: -1

    private fun kept(track: KeptTrack, sound: Boolean) = KeptTrack.read(track.save(sound))

    @Test fun surroundIsFoundAgainAmongTracksCalledTheSame() {
        val stereo = KeptTrack("en", "", aac, 2, place = 0)
        val surround = KeptTrack("en", "", ac3, 6, place = 1)
        assertEquals(1, sound(kept(surround, true), stereo, surround))
        assertEquals(0, sound(kept(stereo, true), stereo, surround))
        // The next episode has them the other way round.
        assertEquals(0, sound(kept(surround, true), surround.copy(place = 0), stereo.copy(place = 1)))
    }

    @Test fun languageAndNameStillComeFirst() {
        val french = KeptTrack("fr", "", ac3, 6, place = 1)
        val english = KeptTrack("en", "", aac, 2, place = 0)
        assertEquals(0, sound(KeptTrack("en", "", ac3, 6, place = 1), english, french))
        assertEquals(-1, sound(KeptTrack("de", "", ac3, 6, place = 1), english, french))
    }

    @Test fun aTrackWithNoNameAtAllIsFoundByWhatItsLike() {
        val first = KeptTrack(kind = aac, channels = 2, place = 0)
        val second = KeptTrack(kind = ac3, channels = 6, place = 1)
        assertEquals(1, sound(kept(second, true), first, second))
        assertEquals(1, sound(kept(second, true), first, second.copy(kind = "audio/eac3")))
    }

    @Test fun whatOlderBuildsKeptStillReads() {
        val old = KeptTrack.read("en" + KeptTrack.SEP + "Director")
        assertEquals("en", old.language)
        assertEquals("Director", old.label)
        assertEquals(1, sound(old, KeptTrack("en", "", aac, 2, place = 0), KeptTrack("en", "Director", aac, 2, place = 1)))
        // Nothing kept but two blanks: nothing chosen, as before.
        assertEquals(-1, sound(KeptTrack.read(KeptTrack.SEP), KeptTrack("", "", aac, 2, place = 0)))
        assertEquals(1, words(KeptTrack.read("en" + KeptTrack.SEP), KeptTrack("en", forced = true, written = true), KeptTrack("en")))
    }

    @Test fun fullSubtitlesAreNotSwappedForTheOddLine() {
        val full = KeptTrack("en")
        val forced = KeptTrack("en", "Forced", forced = true, written = true)
        assertEquals(0, words(kept(full, false), full, forced))
        assertEquals(1, words(kept(forced, false), full, forced))
        // Both full: the written ones.
        assertEquals(1, words(kept(full, false), full, full.copy(written = true)))
        assertTrue(kept(forced, false).forced)
    }
}
