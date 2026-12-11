package app.tvplayer.core.vod

/**
 * The label many providers put before their category names for the language or country, or the kind of
 * list ("EN | Action", "UK: Drama", "[DE] Komödie", "|FR| Films", "4K - Movies"), so the categories
 * view can show just one of them instead of a list hundreds long.
 */
object CategoryPrefix {
    private val leading = Regex("""^\s*[\[(|]?\s*([A-Z]{2,4}|[A-Z]{2}[-/][A-Z]{2}|\d[Kk])\s*[\])|]?\s*[|:\-–]\s*\S""")
    private val bracketed = Regex("""^\s*[\[(|]\s*([A-Z]{2,4}|\d[Kk])\s*[\])|]\s*\S""")

    /** Written in capitals, as providers do (so "Sci-Fi" isn't taken for one). Words that start ordinary category names, not labels ("TOP: …" is a label; "NEW - …" is too short to tell). */
    private val notLabels = setOf("THE", "AND", "FOR", "ALL", "NEW", "BEST", "TOP")

    /** "EN" for "EN | Action"; null when the name doesn't start with such a label. */
    fun of(name: String?): String? {
        if (name == null) return null
        val found = (leading.find(name) ?: bracketed.find(name))?.groupValues?.get(1)?.uppercase() ?: return null
        return found.takeIf { it !in notLabels }
    }

    /**
     * The labels worth filtering by in [names] (each on at least two categories), most categories first,
     * with how many each has. Empty unless at least two labels are in use.
     */
    fun inUse(names: List<String?>): List<Pair<String, Int>> {
        val counts = names.mapNotNull(::of).groupingBy { it }.eachCount().filter { it.value >= 2 }
        if (counts.size < 2) return emptyList()
        return counts.entries.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key }).map { it.key to it.value }
    }
}
