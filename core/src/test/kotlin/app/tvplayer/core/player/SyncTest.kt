package app.tvplayer.core.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SyncTest {
    @Test
    fun aPressIsSmallAndHoldingGoesFaster() {
        assertEquals(10, Sync.step(Sync.SOUND_STEP_MS, 0))
        assertEquals(50, Sync.step(Sync.SUBTITLE_STEP_MS, 5))
        assertEquals(100, Sync.step(Sync.SUBTITLE_STEP_MS, 15))
        assertEquals(250, Sync.step(Sync.SUBTITLE_STEP_MS, 60))
    }

    @Test
    fun saysHowFarItsMoved() {
        assertEquals("In step with the picture", Sync.sound(0))
        assertEquals("30 ms later", Sync.sound(30))
        assertEquals("120 ms earlier", Sync.sound(-120))
        assertEquals("As they come", Sync.subtitles(0))
        assertEquals("0.05 seconds later", Sync.subtitles(50))
        assertEquals("1.25 seconds earlier", Sync.subtitles(-1_250))
        assertEquals("10.00 seconds later", Sync.subtitles(10_000))
    }

    @Test
    fun remembersWhatWasShownWhen() {
        val shown = Moments<String>(keep = 3)
        assertNull(shown.latest)
        shown.add(100, "one")
        shown.add(200, "")
        shown.add(300, "two")
        assertNull(shown.at(99))
        assertEquals("one", shown.at(199))
        assertEquals("", shown.at(250))
        assertEquals("two", shown.at(900))
        // Shown again after going back: the same moment, not another.
        shown.add(200, "")
        assertEquals("one", shown.at(150))
        shown.add(400, "three")
        assertNull(shown.at(150))
        assertEquals(400L, shown.latest)
        shown.clear()
        assertNull(shown.at(500))
    }
}
