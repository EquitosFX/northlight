package app.tvplayer.core.search

import app.tvplayer.core.vod.VodVersions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchPickTest {
    private val raw: List<String> = java.util.Random(11).let { random ->
        val words = listOf("The", "Wire", "Night", "of", "and", "From", "Dune", "Return", "Last", "House", "Road", "Theory", "Other", "A", "Story", "Man", "Fromage", "Andes")
        val marks = listOf("", "", "EN - ", "FR - ", "4K-EN - ", "UK | ")
        val ends = listOf("", " (2019)", " (2021) [4K]", " 1999", " FHD")
        List(20_000) { marks[random.nextInt(marks.size)] + List(1 + random.nextInt(5)) { words[random.nextInt(words.size)] }.joinToString(" ") + ends[random.nextInt(ends.size)] }
    }
    private val names = Array(raw.size) { SearchText.condense(raw[it]) }

    /** Every title scored, as it used to be. */
    private fun all(text: String, limit: Int): List<Int> {
        val query = SearchText.Query(text)
        return names.indices.filter { SearchText.rank(names[it], query) > 0 }
            .sortedWith(compareByDescending<Int> { SearchText.titleRank(VodVersions.title(raw[it]), names[it], query) }.thenBy { names[it].length }.thenBy { it })
            .take(limit)
    }

    @Test
    fun picksTheSameTitlesInTheSameOrder() {
        for (text in listOf("the", "of", "and", "from", "dune", "the wire", "man of", "wire", "a", "last house on", "house the")) {
            val query = SearchText.Query(text)
            if (!query.usable) continue
            var scored = 0
            val places = names.indices.filter { SearchText.rank(names[it], query) > 0 }.toIntArray()
            val picked = SearchPick.titles(places, names, { scored++; VodVersions.title(raw[it]) }, query, 300)
            assertEquals(text, all(text, 300).map { raw[it] }, picked.map { raw[it] })
            println("\"$text\": ${places.size} contain it, $scored looked at closely")
        }
    }

    @Test
    fun aCommonWordLooksCloselyAtOnlyAFew() {
        val query = SearchText.Query("the")
        val places = names.indices.filter { SearchText.rank(names[it], query) > 0 }.toIntArray()
        var scored = 0
        val picked = SearchPick.titles(places, names, { scored++; VodVersions.title(raw[it]) }, query, 50)
        assertEquals(all("the", 50).map { raw[it] }, picked.map { raw[it] })
        assertTrue("$scored of ${places.size}", scored < places.size / 4)
    }
}
