package app.tvplayer.core.vod

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CategoryPrefixTest {
    @Test fun findsTheLabelsProvidersUse() {
        assertEquals("EN", CategoryPrefix.of("EN | Action"))
        assertEquals("UK", CategoryPrefix.of("UK: Drama"))
        assertEquals("DE", CategoryPrefix.of("[DE] Komödie"))
        assertEquals("FR", CategoryPrefix.of("|FR| Films"))
        assertEquals("4K", CategoryPrefix.of("4K - Movies"))
        assertEquals("AR", CategoryPrefix.of("AR| أفلام"))
    }

    @Test fun leavesOrdinaryNamesAlone() {
        assertNull(CategoryPrefix.of("Action"))
        assertNull(CategoryPrefix.of("New releases"))
        assertNull(CategoryPrefix.of("Sci-Fi"))
        assertNull(CategoryPrefix.of("TOP - Movies"))
        assertNull(CategoryPrefix.of("Spider-Man collection"))
        assertNull(CategoryPrefix.of(null))
    }

    @Test fun onlyOffersAChoiceWhenThereIsOne() {
        assertTrue(CategoryPrefix.inUse(listOf("EN | A", "EN | B", "Drama")).isEmpty())
        assertEquals(
            listOf("EN" to 3, "FR" to 2),
            CategoryPrefix.inUse(listOf("EN | A", "EN | B", "EN | C", "FR | A", "FR | B", "DE | A", null)),
        )
    }
}
