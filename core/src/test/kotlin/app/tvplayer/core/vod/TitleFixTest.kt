package app.tvplayer.core.vod

import app.tvplayer.core.tmdb.TitleCleaner
import app.tvplayer.core.tmdb.TmdbResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TitleFixTest {
    @Test fun `a corrected copy leaves the first film and joins the second`() {
        val names = listOf("EN - Copper Sky (2022) [4K]", "Copper Sky (2022) FHD", "Copper Sky 2 (2025)")
        val fixed = TitleFix.named(names[0], "Copper Sky 2", 2025)
        val gathered = VodVersions.gather(listOf(fixed) + names.drop(1)) { it }
        assertEquals(2, gathered.size)
        assertEquals(listOf(fixed, "Copper Sky 2 (2025)"), gathered[0].second)
        assertEquals("Copper Sky 2", VodVersions.title(fixed))
        assertEquals(2025, VodVersions.shown(fixed).year)
        assertEquals(4, VodVersions.quality(fixed))
        assertEquals(2, VodVersions.english(fixed))
    }

    @Test fun `languages and awkward titles survive`() {
        assertEquals(0, VodVersions.english(TitleFix.named("FR - Film", "Film 2", 2020)))
        assertEquals("Film: The Return", VodVersions.title(TitleFix.named("|EN| Film UHD", "Film: The Return (Extended)", null).replace(" Extended", "")))
        assertEquals("Film 2", VodVersions.title(TitleFix.named("Film", "Film 2", null)))
    }

    @Test fun `kept without the address or sign-in`() {
        val a = TitleFix.key("movie", "http://one.example:80/movie/user/secret/123.mkv", "Film")
        assertEquals(a, TitleFix.key("movie", "https://two.example/movie/other/word/123.mkv", "Film"))
        assertFalse(a.contains("secret"))
        val b = TitleFix.key("movie", "http://one.example/play.php?user=me&id=1", "Film")
        assertFalse(b.contains("me&"))
        assertNotEquals(b, TitleFix.key("movie", "http://one.example/play.php?user=me&id=2", "Film"))
    }

    @Test fun `sequels are offered before better known films`() {
        val found = listOf(
            TmdbResult(1, "Something Copper", 1999, 1.0, 90_000),
            TmdbResult(2, "Copper Sky", 2022, 1.0, 500),
            TmdbResult(3, "Copper Sky 2", 2025, 1.0, 900),
        )
        assertEquals(listOf(3L, 2L, 1L), TitleFix.likeliest(found, "Copper Sky").map { it.id })
    }

    @Test fun `a part in brackets is part of the name`() {
        assertEquals("Film Part 2" to 2020, TitleCleaner.clean("EN - Film (Part 2) (2020) [4K]"))
        assertEquals("Film Part II" to 2020, TitleCleaner.clean("Film (2020) [Part II]"))
        assertEquals("Film 2" to null, TitleCleaner.clean("Film (2) FHD"))
        assertEquals("Film Vol. 2" to 2017, TitleCleaner.clean("Film (2017) Vol. 2"))
        assertEquals("Film Chapter Two" to null, TitleCleaner.clean("Film (Chapter Two)"))
        // Everything else in brackets still isn't.
        assertEquals("Film" to 2020, TitleCleaner.clean("Film (2020) (Extended) [EN] [1080p]"))
        assertEquals("Film" to null, TitleCleaner.clean("Film [4K] [HDR]"))
        assertEquals("Film" to null, TitleCleaner.clean("Film (3D)"))
        assertTrue(TitleCleaner.clean("Film (US)").first == "Film")
        assertNotEquals(VodVersions.key("Film (2020)"), VodVersions.key("Film (Part 2) (2020)"))
        assertEquals(emptyList<String>(), VodVersions.shown("Film (Part 2) (2020)").tags)
    }
}
