package app.tvplayer.core.vod

import org.junit.Assert.assertEquals
import org.junit.Test

class VodVersionsTest {
    @Test
    fun gathersCopiesAndPutsEnglishBestQualityFirst() {
        val names = listOf(
            "Dune (2021) SD",
            "FR - Dune (2021) [4K]",
            "Arrival (2016)",
            "EN - Dune (2021) [FHD]",
            "EN - Dune (2021) [4K]",
            "Dune (1984)",
            "Dune",
        )
        val gathered = VodVersions.gather(names) { it }
        assertEquals(listOf("EN - Dune (2021) [4K]", "Arrival (2016)", "Dune (1984)", "Dune"), gathered.map { it.first })
        // English 4K, then English FHD, then the unmarked SD, then French; "Dune" with no year can't tell which, so stands alone.
        val dune = gathered.first().second
        assertEquals(listOf("EN - Dune (2021) [4K]", "EN - Dune (2021) [FHD]", "Dune (2021) SD", "FR - Dune (2021) [4K]"), dune)
    }

    @Test
    fun copiesWithoutAYearJoinTheOnlyYear() {
        val gathered = VodVersions.gather(listOf("Arrival (2016) FHD", "EN - Arrival 4K")) { it }
        assertEquals(1, gathered.size)
        assertEquals("EN - Arrival 4K", gathered.first().first)
    }

    @Test
    fun readsQualityAndLanguage() {
        assertEquals(4, VodVersions.quality("EN - Dune [UHD]"))
        assertEquals(3, VodVersions.quality("Dune 1080p"))
        assertEquals(1, VodVersions.quality("Dune SD"))
        assertEquals(2, VodVersions.english("EN - Dune"))
        assertEquals(1, VodVersions.english("Dune"))
        assertEquals(0, VodVersions.english("DE - Dune"))
        assertEquals("EN · 4K", VodVersions.label("EN - Dune [4K]"))
    }
}
