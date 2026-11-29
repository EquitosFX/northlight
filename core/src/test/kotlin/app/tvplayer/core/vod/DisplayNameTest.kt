package app.tvplayer.core.vod

import org.junit.Assert.assertEquals
import org.junit.Test

class DisplayNameTest {
    @Test fun tidiesProviderNames() {
        val shown = DisplayName.of("EN - Heart of the Beast (2026)")
        assertEquals("Heart of the Beast", shown.title)
        assertEquals(2026, shown.year)
        assertEquals(listOf("EN"), shown.tags)

        val fourK = DisplayName.of("|UK| Gladiator II (2024) [4K HDR]")
        assertEquals("Gladiator II", fourK.title)
        assertEquals("UK · 4K · HDR", fourK.tagLine)

        assertEquals(listOf("Extended"), DisplayName.of("The Hobbit (Extended) (2012)").tags)
        assertEquals("Plain Title", DisplayName.of("Plain Title").title)
        assertEquals(emptyList<String>(), DisplayName.of("Plain Title").tags)
    }

    @Test fun findsCopiesOfTheSameTitle() {
        val shared = DisplayName.shared(listOf("EN - Dune (2021)", "4K - Dune (2021)", "Arrival (2016)"))
        assertEquals(setOf("dune"), shared)
    }
}
