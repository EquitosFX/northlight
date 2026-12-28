package app.tvplayer.core.search

import java.text.Normalizer

/**
 * Matches search text against names the way people type and speak them: spaces, hyphens and other
 * punctuation don't matter ("spiderman" finds "Spider-Man", "ghost busters" finds "Ghostbusters"),
 * nor do capitals or accents ("amelie" finds "Amélie"), and "&" is "and".
 */
object SearchText {
    private val marks = Regex("\\p{Mn}+")

    /** Lower case, without accents, "&" as "and", and only letters and digits. */
    fun condense(text: String): String {
        condenseSimple(text)?.let { return it }
        val plain = Normalizer.normalize(text.lowercase().replace("&", "and"), Normalizer.Form.NFD).replace(marks, "")
        val out = StringBuilder(plain.length)
        for (ch in plain) if (ch.isLetterOrDigit()) out.append(ch)
        return out.toString()
    }

    /** [condense] for names in plain letters, which most are, in one pass (a playlist holds a hundred thousand). */
    private fun condenseSimple(text: String): String? {
        val out = StringBuilder(text.length + 4)
        for (c in text) when {
            c in 'a'..'z' || c in '0'..'9' -> out.append(c)
            c in 'A'..'Z' -> out.append(c + 32)
            c == '&' -> out.append("and")
            c.code >= 128 -> return null
        }
        return out.toString()
    }

    private val between = Regex("[^\\p{L}\\p{N}'’.]+")

    /** The separate words of [text], each condensed. */
    fun words(text: String): List<String> {
        if (text.any { it.code >= 128 }) {
            return text.lowercase().replace("&", " and ").split(between).map(::condense).filter { it.isNotEmpty() }
        }
        val found = ArrayList<String>()
        val word = StringBuilder()
        fun end() {
            if (word.isNotEmpty()) found += word.toString()
            word.setLength(0)
        }
        for (c in text) when {
            c in 'a'..'z' || c in '0'..'9' -> word.append(c)
            c in 'A'..'Z' -> word.append(c + 32)
            c == '\'' || c == '.' -> Unit
            c == '&' -> {
                end()
                found += "and"
            }
            else -> end()
        }
        end()
        return found
    }

    /** What's being searched for, worked out once. */
    class Query(text: String) {
        val condensed = condense(text)
        val words = words(text)
        val usable: Boolean get() = condensed.length >= 2
    }

    /**
     * How well a film's or series' tidy title (without the provider's marks) matches, so the title
     * itself comes before titles that merely contain the word ("From" before "Escape from L.A." and
     * "Fromage"): 7 if it is the search exactly, 6 if it starts with the search's words, 5 if it has
     * them as whole words somewhere, 4 if it starts with the search part-way into a word; otherwise the
     * same as [rank] on the full name (3, 2, 1 or 0).
     */
    fun titleRank(title: String, condensedName: String, query: Query): Int {
        if (query.condensed.isEmpty()) return 0
        val condensedTitle = condense(title)
        if (condensedTitle == query.condensed) return 7
        val titleWords = words(title)
        val wanted = query.words
        if (wanted.isNotEmpty() && titleWords.size >= wanted.size) {
            if (titleWords.subList(0, wanted.size) == wanted) return 6
            for (start in 1..titleWords.size - wanted.size) {
                if (titleWords.subList(start, start + wanted.size) == wanted) return 5
            }
        }
        if (condensedTitle.startsWith(query.condensed)) return 4
        return rank(condensedName, query)
    }

    /** Whether [title] begins with the search, ending where a word does: "Spider-Man 2" does with "spiderman", "Fromage" not with "from". */
    fun beginsWith(title: String, query: Query): Boolean {
        val wanted = query.condensed
        if (wanted.isEmpty()) return false
        var at = 0
        for (word in words(title)) {
            if (!wanted.startsWith(word, at)) return false
            at += word.length
            if (at == wanted.length) return true
        }
        return false
    }

    /**
     * How well a name (already [condense]d) matches: 3 if it starts with the search, 2 if it contains it
     * anywhere, 1 if it contains every word of the search in some order, 0 if not at all.
     */
    fun rank(condensedName: String, query: Query): Int = when {
        query.condensed.isEmpty() -> 0
        condensedName.startsWith(query.condensed) -> 3
        condensedName.contains(query.condensed) -> 2
        query.words.size > 1 && query.words.all { condensedName.contains(it) } -> 1
        else -> 0
    }
}
