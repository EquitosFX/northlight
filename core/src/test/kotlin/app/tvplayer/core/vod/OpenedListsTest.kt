package app.tvplayer.core.vod

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OpenedListsTest {
    private val lists = OpenedLists<String>(1_000).apply { at(1) }

    private fun OpenedLists<String>.all() = buildSet { this@all.forEach { add(it) } }

    @Test
    fun theOnesNotLookedAtForLongestAreLetGo() {
        lists.put(1, "a", "A", 400)
        lists.put(1, "b", "B", 400)
        lists.fresh("a")
        lists.put(1, "c", "C", 400)
        assertEquals("A", lists.fresh("a"))
        assertNull(lists.fresh("b"))
        assertEquals("C", lists.fresh("c"))
    }

    @Test
    fun theNewestStaysHoweverLongAndSoDoesWhatIsAlwaysKept() {
        lists.put(1, "groups", "G", null)
        lists.put(1, "a", "A", 400)
        lists.put(1, "huge", "H", 50_000)
        assertEquals(setOf("G", "H"), lists.all())
        lists.put(1, "b", "B", 400)
        assertEquals(setOf("G", "B"), lists.all())
    }

    @Test
    fun theSameListPutAgainIsCountedOnce() {
        repeat(10) { lists.put(1, "a", "A$it", 400) }
        lists.put(1, "b", "B", 400)
        assertEquals(setOf("A9", "B"), lists.all())
    }

    @Test
    fun afterARefreshOnlyALittleOfTheOldIsShownUntilTheNewIsThere() {
        lists.put(1, "groups", "G", null)
        lists.put(1, "short", "S", 24)
        lists.put(1, "a", "A", 400)
        lists.put(1, "b", "B", 400)
        lists.at(2)
        assertNull(lists.fresh("b"))
        assertNull(lists.known("a"))
        assertEquals("B", lists.known("b"))
        assertEquals(setOf("G", "S", "B"), lists.all())
        lists.put(2, "b", "B2", 400)
        assertEquals(setOf("G", "S", "B2"), lists.all())
        // Another refresh straight after, before anything else is opened.
        lists.at(3)
        assertEquals("B2", lists.known("b"))
        lists.at(4)
        assertEquals(setOf("G", "S", "B2"), lists.all())
    }

    @Test
    fun aListReadBeforeARefreshIsNotKeptAfterIt() {
        lists.at(2)
        lists.put(1, "a", "A", 400)
        assertNull(lists.known("a"))
    }

    @Test
    fun givingBackKeepsWhatMayBeOnScreen() {
        lists.put(1, "groups", "G", null)
        lists.put(1, "a", "A", 400)
        lists.put(1, "b", "B", 400)
        lists.at(2)
        lists.put(2, "groups", "G2", null)
        lists.put(2, "c", "C", 400)
        lists.put(2, "d", "D", 400)
        lists.giveBack()
        assertEquals(setOf("G2", "D"), lists.all())
        lists.put(2, "e", "E", 600)
        assertEquals(setOf("G2", "D", "E"), lists.all())
    }
}
