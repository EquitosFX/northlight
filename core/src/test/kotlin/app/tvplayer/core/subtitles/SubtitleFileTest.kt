package app.tvplayer.core.subtitles

import java.nio.charset.Charset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleFileTest {
    private fun saved(text: String, how: String) = text.toByteArray(Charset.forName(how))

    @Test
    fun keepsAccentsHoweverTheFileWasSaved() {
        assertEquals("Ça va, Zoë?", SubtitleFile.read(saved("Ça va, Zoë?", "UTF-8"), "fr"))
        assertEquals("Ça va, Zoë?", SubtitleFile.read(saved("\uFEFFÇa va, Zoë?", "UTF-8"), "fr"))
        assertEquals("Ça va, Zoë…", SubtitleFile.read(saved("Ça va, Zoë…", "windows-1252"), "fr"))
        assertEquals("Zażółć gęślą", SubtitleFile.read(saved("Zażółć gęślą", "windows-1250"), "pl"))
        assertEquals("Καλημέρα σας", SubtitleFile.read(saved("Καλημέρα σας", "windows-1253"), "el"))
        assertEquals("Şimdi değil", SubtitleFile.read(saved("Şimdi değil", "windows-1254"), "tr"))
        assertEquals("مرحبا بك", SubtitleFile.read(saved("مرحبا بك", "windows-1256"), "ar"))
        assertEquals("Olá", SubtitleFile.read(saved("\uFEFFOlá", "UTF-16LE"), "pt-PT"))
        assertEquals("", SubtitleFile.read(ByteArray(0), "en"))
    }

    @Test
    fun oneDamagedLetterDoesntSpoilTheRest() {
        val text = SubtitleFile.read(saved("été déjà ", "UTF-8") + 0xE9.toByte(), "fr")
        assertTrue(text, text.startsWith("été déjà "))
    }

    @Test
    fun knowsShapesFromWords() {
        assertTrue(SubtitleFile.isDrawing("m 0 0 l 100 0 100 50.5 -3 50"))
        assertTrue(SubtitleFile.isDrawing(" m 0 0\nb 1 1 2 2 3 3 c "))
        assertTrue(SubtitleFile.isDrawing("m 0 0 l" + " 12 34".repeat(20_000)))
        for (words in listOf("", "m", "m 5 6", "my 2 1 l", "m 1 2 3 go", "Mum 0 0 l 1 1", "me and you")) assertFalse(words, SubtitleFile.isDrawing(words))
    }
}
