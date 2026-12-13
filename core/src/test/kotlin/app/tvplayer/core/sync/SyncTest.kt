package app.tvplayer.core.sync

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncTest {
    @Test
    fun newItemsAreStampedAndRemovalsMarked() {
        val first = SyncMerge.stamp(emptyMap(), mapOf("a" to "1", "b" to "1"), now = 100)
        assertEquals(SyncEntry(true, 100, "1"), first["a"])
        val second = SyncMerge.stamp(first, mapOf("a" to "2"), now = 200)
        assertEquals(SyncEntry(true, 200, "2"), second["a"])
        assertEquals(SyncEntry(false, 200), second["b"])
        // Nothing changed: nothing restamped.
        assertEquals(second, SyncMerge.stamp(second, mapOf("a" to "2"), now = 300))
    }

    @Test
    fun aRemovalOnOneBoxWinsOverAnOlderAdd() {
        val shield = mapOf("bbc" to SyncEntry(true, 100, ""))
        val google = mapOf("bbc" to SyncEntry(false, 200))
        assertFalse(SyncMerge.merge(shield, google).getValue("bbc").present)
        assertFalse(SyncMerge.merge(google, shield).getValue("bbc").present)
        // Added again later on the Shield: back on.
        val again = mapOf("bbc" to SyncEntry(true, 300, ""))
        assertTrue(SyncMerge.merge(google, again).getValue("bbc").present)
    }

    @Test
    fun itemsThisBoxCantHoldAreLeftAlone() {
        val state = mapOf("other|bbc" to SyncEntry(true, 100, ""))
        val after = SyncMerge.stamp(state, emptyMap(), now = 200, owns = { !it.startsWith("other|") })
        assertEquals(state, after)
    }

    @Test
    fun encodesAndDecodes() {
        val state = mapOf("a" to SyncEntry(true, 5, "x|y"), "b" to SyncEntry(false, 7))
        assertEquals(state, SyncMerge.decode(SyncMerge.parse(SyncMerge.encode(state).toString())))
    }

    @Test
    fun oldRemovalsAreForgotten() {
        val state = mapOf("a" to SyncEntry(false, 5), "b" to SyncEntry(false, 50), "c" to SyncEntry(true, 1, "v"))
        assertEquals(setOf("b", "c"), SyncMerge.prune(state, before = 10).keys)
    }

    @Test
    fun onlyTheSameCodeOpensWhatWasSealed() {
        val lock = SyncLock("ab3-k9q")
        val sealed = lock.seal("hello".toByteArray())
        assertArrayEquals("hello".toByteArray(), SyncLock("AB3K9Q").open(sealed))
        assertNull(SyncLock("AB3K9R").open(sealed))
        assertEquals(SyncLock("ab3k9q").group, lock.group)
        assertEquals(6, SyncLock.newCode().length)
    }
}
