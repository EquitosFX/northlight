package app.tvplayer.core.vod

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RealQualityTest {
    private data class Copy(val name: String, val rank: Int, val seen: Int?)

    @Test fun whatPlayedBeatsWhatTheNameSays() {
        val fake4k = Copy("4K", 4, 1080)
        val realFhd = Copy("FHD", 3, null)
        val sneaky = Copy("HD", 2, 2160)
        val ordered = RealQuality.order(listOf(fake4k, realFhd, sneaky), { it.seen }, { it.rank })
        assertEquals(listOf("HD", "4K", "FHD"), ordered.map { it.name })
    }

    @Test fun tiesKeepTheirOrder() {
        val a = Copy("a", 3, 1072)
        val b = Copy("b", 3, 1080)
        assertEquals(listOf("a", "b"), RealQuality.order(listOf(a, b), { it.seen }, { it.rank }).map { it.name })
    }

    /** As the film page asks: English (or unmarked) before other languages, within what the box can show. */
    private fun filmPage(most: Int, vararg names: String, seen: Map<String, Int> = emptyMap()): List<String> =
        RealQuality.order(
            VodVersions.best(names.toList()) { it },
            { seen[it] },
            { VodVersions.quality(it) },
            most = most,
            group = { if (VodVersions.english(it) == 0) 1 else 0 },
        )

    @Test fun englishComesBeforeASharperForeignCopy() {
        assertEquals(listOf("EN - Dune FHD", "FR - Dune 4K"), filmPage(Int.MAX_VALUE, "FR - Dune 4K", "EN - Dune FHD"))
        assertEquals(listOf("Dune", "DE - Dune FHD"), filmPage(Int.MAX_VALUE, "DE - Dune FHD", "Dune"))
        // Even once the foreign one has been seen playing in 4K.
        assertEquals("EN - Dune FHD", filmPage(Int.MAX_VALUE, "FR - Dune", "EN - Dune FHD", seen = mapOf("FR - Dune" to 2160)).first())
    }

    @Test fun theBestEnglishCopyStillLeads() {
        assertEquals(
            listOf("EN - Dune 4K", "EN - Dune FHD", "Dune SD", "FR - Dune 4K"),
            filmPage(Int.MAX_VALUE, "Dune SD", "FR - Dune 4K", "EN - Dune FHD", "EN - Dune 4K"),
        )
    }

    @Test fun copiesTooTallForTheBoxGoLastButStay() {
        assertEquals(
            listOf("EN - Dune FHD", "Dune SD", "EN - Dune 4K"),
            filmPage(1080, "EN - Dune 4K", "Dune SD", "EN - Dune FHD"),
        )
        // Only within a language: English still comes first, even when its only copy is in 4K.
        assertEquals(
            listOf("EN - Dune 4K", "FR - Dune FHD", "FR - Dune 4K"),
            filmPage(1080, "FR - Dune 4K", "FR - Dune FHD", "EN - Dune 4K"),
        )
        // Called 4K, but it played at 1080p: the box can show it.
        assertEquals("EN - Dune 4K", filmPage(1080, "EN - Dune 4K", "EN - Dune HD", seen = mapOf("EN - Dune 4K" to 1080)).first())
        // The only copy is still there.
        assertEquals(listOf("EN - Dune 4K"), filmPage(1080, "EN - Dune 4K"))
    }

    @Test fun callsOutAFakeFourK() {
        assertTrue(RealQuality.notAsClaimed(4, 1080))
        assertFalse(RealQuality.notAsClaimed(4, 2160))
        assertFalse(RealQuality.notAsClaimed(4, null))
        assertFalse("an HD claim isn't checked", RealQuality.notAsClaimed(2, 576))
        assertEquals("1080p", RealQuality.label(1080))
    }
}
