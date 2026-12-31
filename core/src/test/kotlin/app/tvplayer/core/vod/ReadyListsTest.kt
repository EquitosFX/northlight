package app.tvplayer.core.vod

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ReadyListsTest {
    private val file = File.createTempFile("ready", ".bin").apply { deleteOnExit() }

    private val lists = ReadyLists(
        42L,
        linkedMapOf(
            "movie" to listOf(
                ReadyLists.Category.of("EN | Drama", 3, listOf(5L, 9L, 12L), listOf(listOf(9L, 7L, 8L), listOf(12L, 11L)))!!,
                ReadyLists.Category.of(null, 0, emptyList(), emptyList())!!,
            ),
            "series" to emptyList(),
        ),
    )

    @Test fun `kept and read back the same`() {
        lists.write(file, 7)
        val back = ReadyLists.read(file, 42L, 7)!!
        assertEquals(listOf("EN | Drama", null), back.categories("movie")!!.map { it.name })
        val drama = back.category("movie", "EN | Drama")!!
        assertEquals(3, drama.count)
        assertArrayEquals(intArrayOf(5, 9, 12), drama.shown)
        assertEquals(mapOf(12 to listOf(12, 11)), drama.copiesOf(setOf(5, 12)).mapValues { it.value.toList() })
        assertEquals(0, back.category("movie", null)!!.shown.size)
        assertTrue(back.categories("series")!!.isEmpty())
        assertNull(back.category("movie", "Other"))
    }

    @Test fun `not used for other playlists, another version or a damaged file`() {
        lists.write(file, 7)
        assertNull(ReadyLists.read(file, 43L, 7))
        assertNull(ReadyLists.read(file, 42L, 8))
        file.writeBytes(file.readBytes().dropLast(6).toByteArray())
        assertNull(ReadyLists.read(file, 42L, 7))
        assertNull(ReadyLists.read(File("/nowhere/at/all"), 42L, 7))
    }

    @Test fun `numbers too long to keep`() {
        assertNull(ReadyLists.Category.of("A", 1, listOf(3_000_000_000L), emptyList()))
    }
}
