package app.tvplayer.core.tmdb

/**
 * Reads providers' film and series names a letter at a time.
 *
 * These were pattern matches (Regex), eight or so to a name. That's nothing for one name, but Skyfall reads
 * every name in the playlists after opening (a hundred thousand, often), and patterns are slow on Android: it
 * kept a small TV box's processor busy for most of a minute, just when its first buttons were being pressed.
 * NameScanTest holds these to the patterns they replaced.
 */
internal object NameScan {
    fun isSpace(c: Char): Boolean = c == ' ' || c in '\t'..'\r' || (c.code > 127 && Character.isSpaceChar(c))

    private fun isCode(c: Char, anyCase: Boolean) = c in 'A'..'Z' || c in '0'..'9' || c == '+' || (anyCase && c in 'a'..'z')

    private fun skipSpaces(text: String, from: Int): Int {
        var i = from
        while (i < text.length && isSpace(text[i])) i++
        return i
    }

    /** Where a language or service mark in front was found: the mark itself, and where the rest of the name starts. */
    class Mark(val from: Int, val to: Int, val end: Int)

    /** "EN - ", "4K-FR:", "UK |", "[NF]" or "|NF|" in front of a name (with spaces round it), or null. */
    fun mark(text: String, anyCase: Boolean): Mark? {
        val p = skipSpaces(text, 0)
        if (p >= text.length) return null
        val first = text[p]
        if (first == '[' || first == '|') {
            val close = text.indexOf(if (first == '[') ']' else '|', p + 1)
            return if (close - p - 1 in 1..15) Mark(p + 1, close, skipSpaces(text, close + 1)) else null
        }
        var q = p
        while (q < text.length && q - p <= 5 && isCode(text[q], anyCase)) q++
        if (q - p !in 2..5) return null
        if (q < text.length && text[q] == '-') {
            val second = q + 1
            var r = second
            while (r < text.length && r - second <= 5 && isCode(text[r], anyCase)) r++
            if (r - second !in 2..5) return null
            q = r
        }
        val after = skipSpaces(text, q)
        if (after >= text.length) return null
        if (text[after] == ':' || text[after] == '|') return Mark(p, q, skipSpaces(text, after + 1))
        if (after > q && text[after] == '-' && after + 1 < text.length && isSpace(text[after + 1])) return Mark(p, q, skipSpaces(text, after + 1))
        return null
    }

    /** The four digits at [at] if they're a year from 1900 to 2099, or null. */
    fun year(text: String, at: Int): Int? {
        if (at < 0 || at + 4 > text.length) return null
        val a = text[at]
        val b = text[at + 1]
        if (!((a == '1' && b == '9') || (a == '2' && b == '0'))) return null
        val c = text[at + 2]
        val d = text[at + 3]
        if (c !in '0'..'9' || d !in '0'..'9') return null
        return (a - '0') * 1000 + (b - '0') * 100 + (c - '0') * 10 + (d - '0')
    }

    fun opens(c: Char) = c == '(' || c == '['
    fun closes(c: Char) = c == ')' || c == ']'

    /** The last year in brackets, or null. */
    fun bracketYear(text: String): Int? {
        for (i in text.length - 6 downTo 0) {
            if (opens(text[i]) && closes(text[i + 5])) year(text, i + 1)?.let { return it }
        }
        return null
    }

    /** Where " - 2025" at the end of [text] starts, or -1. */
    fun dashYear(text: String): Int {
        var end = text.length
        while (end > 0 && isSpace(text[end - 1])) end--
        val at = end - 4
        if (year(text, at) == null) return -1
        var i = at
        while (i > 0 && isSpace(text[i - 1])) i--
        if (i == at || i == 0 || text[i - 1] != '-') return -1
        val dash = i - 1
        i = dash
        while (i > 0 && isSpace(text[i - 1])) i--
        return if (i == dash) -1 else i
    }

    /** The year [dashYear] found. */
    fun yearAtEnd(text: String): Int? {
        var end = text.length
        while (end > 0 && isSpace(text[end - 1])) end--
        return year(text, end - 4)
    }

    /** Where the first bracket that is closed again opens, or -1. */
    fun firstBracket(text: String): Int {
        val open = text.indexOfFirst(::opens)
        if (open < 0) return -1
        for (i in open + 1 until text.length) if (closes(text[i])) return open
        return -1
    }

    private val qualityStarts = arrayOf(
        "4k", "uhd", "fhd", "hd", "hevc", "h265", "h.265", "h264", "h.264", "sd", "subbed", "2160p", "1080p", "720p", "x26", "multi", "vostfr", "dubbed", "dolby", "dv", "3d",
    )

    /** False when no word in [text] starts like a quality mark ("4K", "FHD", "HEVC"): then there's no need to look closely. */
    fun mayHaveQuality(text: String): Boolean {
        var before = ' '
        for (i in text.indices) {
            val c = text[i]
            // (Only plain letters rule it out here; the pattern itself decides the rest.)
            if (!(before in 'a'..'z' || before in 'A'..'Z' || before in '0'..'9' || before == '_')) {
                when (c) {
                    '4', '2', '1', '7', '3', 'u', 'U', 'f', 'F', 'h', 'H', 's', 'S', 'x', 'X', 'm', 'M', 'v', 'V', 'd', 'D' ->
                        if (qualityStarts.any { text.regionMatches(i, it, 0, it.length, ignoreCase = true) }) return true
                }
            }
            before = c
        }
        return false
    }

    /** Each run of spaces made one, and none at the ends. */
    fun tidySpaces(text: String): String {
        var fine = true
        for (i in text.indices) {
            val c = text[i]
            if (isSpace(c) && (c != ' ' || i == 0 || i == text.length - 1 || isSpace(text[i - 1]))) {
                fine = false
                break
            }
        }
        if (fine) return text
        val out = StringBuilder(text.length)
        for (c in text) {
            if (!isSpace(c)) out.append(c) else if (out.isNotEmpty() && out[out.length - 1] != ' ') out.append(' ')
        }
        if (out.isNotEmpty() && out[out.length - 1] == ' ') out.setLength(out.length - 1)
        return out.toString()
    }
}
