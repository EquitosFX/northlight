package app.tvplayer.core.subtitles

import java.nio.charset.Charset

/** Reads subtitle files as they were meant. */
object SubtitleFile {

    /**
     * The words in a subtitle file. The player takes every file for UTF-8, so the accents in older ones,
     * saved in the usual way for their language on Windows, came out as question marks.
     */
    fun read(bytes: ByteArray, language: String): String {
        val marked = when {
            bytes.startsWith(0xFF, 0xFE) -> Charsets.UTF_16LE
            bytes.startsWith(0xFE, 0xFF) -> Charsets.UTF_16BE
            else -> null
        }
        if (marked != null) return String(bytes, marked).removePrefix(MARK)
        val text = String(bytes, Charsets.UTF_8).removePrefix(MARK)
        // Older kinds hardly ever make sense as UTF-8. (One damaged letter doesn't make a file older.)
        val bad = text.count { it == UNREADABLE }
        if (bad == 0 || bad < text.count { it > '\u007F' && it != UNREADABLE }) return text
        return String(bytes, usualFor(language))
    }

    /** Whether there's at least one timed line in [text] (rather than an error page, say). */
    fun hasLines(text: String): Boolean = "-->" in text

    /**
     * Whether [text] is the outline of a shape ("m 0 0 l 100 0 100 50"), which the fancier subtitles in
     * some anime draw signs and boxes with, rather than words.
     */
    fun isDrawing(text: CharSequence): Boolean {
        val first = text.indexOfFirst { !it.isWhitespace() }
        if (first < 0 || text[first] != 'm' || text.getOrNull(first + 1)?.isWhitespace() != true) return false
        val parts = text.trim().split(SPACES)
        // A starting place and at least one thing drawn from it.
        return parts.size > 3 && parts[1].isNumber() && parts[2].isNumber() &&
            parts.drop(3).all { it.isNumber() || (it.length == 1 && it[0] in "mnlbspc") }
    }

    private fun String.isNumber() = NUMBER.matches(this)

    private fun usualFor(language: String): Charset = Charset.forName(
        when (language.lowercase().substringBefore('-')) {
            "pl", "ro" -> "windows-1250"
            "el" -> "windows-1253"
            "tr" -> "windows-1254"
            "ar" -> "windows-1256"
            else -> "windows-1252"
        },
    )

    private fun ByteArray.startsWith(a: Int, b: Int) = size >= 2 && this[0] == a.toByte() && this[1] == b.toByte()

    private const val MARK = "\uFEFF"
    private const val UNREADABLE = '\uFFFD'
    private val SPACES = Regex("\\s+")
    private val NUMBER = Regex("-?\\d+(\\.\\d+)?")
}
