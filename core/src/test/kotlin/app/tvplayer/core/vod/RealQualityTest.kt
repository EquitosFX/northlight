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

    @Test fun callsOutAFakeFourK() {
        assertTrue(RealQuality.notAsClaimed(4, 1080))
        assertFalse(RealQuality.notAsClaimed(4, 2160))
        assertFalse(RealQuality.notAsClaimed(4, null))
        assertFalse("an HD claim isn't checked", RealQuality.notAsClaimed(2, 576))
        assertEquals("1080p", RealQuality.label(1080))
    }
}
