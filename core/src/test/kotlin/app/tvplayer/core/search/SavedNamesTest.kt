package app.tvplayer.core.search

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

class SavedNamesTest {
    @Test fun `kept and read back the same`() {
        val file = File.createTempFile("names", ".bin").apply { deleteOnExit() }
        // Plain names, accents, other alphabets, emoji (and half of one), and none at all.
        val odd = listOf("Amélie", "Дом", "映画", "Film 🎬", "Half \uD83C", "", "Straße")
        val raw = Array(5_003) { if (it % 700 < odd.size) odd[it % 700] else "EN - Film $it (2020)" }
        val names = SavedNames(LongArray(raw.size) { it * 3L - 5 }, ByteArray(raw.size) { (it % 3).toByte() }, Array(raw.size) { SearchText.condense(raw[it]) }, raw)
        names.write(file, 9L, 2)
        val back = SavedNames.read(file, 9L, 2)!!
        assertArrayEquals(names.ids, back.ids)
        assertArrayEquals(names.kinds, back.kinds)
        assertArrayEquals(names.names, back.names)
        assertArrayEquals(names.raw, back.raw)
        assertNull(SavedNames.read(file, 8L, 2))
        assertNull(SavedNames.read(file, 9L, 3))
        file.writeBytes(file.readBytes().copyOf(20_000))
        assertNull(SavedNames.read(file, 9L, 2))
    }
}
