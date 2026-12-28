package app.tvplayer.core.search

import app.tvplayer.core.vod.VodVersions

/**
 * Picks the best film and series titles for a search without scoring every one that contains it.
 *
 * Scoring a title properly ([SearchText.titleRank]) means tidying its name first, which is slow work. A
 * common word ("the") is in tens of thousands of names, and each was scored to keep 300: seconds on a TV
 * box, in the middle of typing "the wire". Here they're taken shortest name first, which is the order
 * equally good ones are listed in, so once there are enough of a kind no later one of that kind can matter.
 */
object SearchPick {
    /** A country in front of a channel's name ("UK: ", "US| "), as the guide's matching reads it too. */
    private val country = Regex("""^\s*[A-Za-z]{2,3}\s*[:|]\s*""")

    /**
     * Whether [name] begins with the search, in whole words but however they're spaced, once the provider's marks
     * are off: "EN - The Wire (2002)" does with "the wire", and so does "UK: BBC ONE HD" with "bbc one".
     */
    fun begins(name: String, live: Boolean, query: SearchText.Query): Boolean =
        SearchText.beginsWith(VodVersions.title(name), query) || (live && SearchText.beginsWith(name.replaceFirst(country, ""), query))

    /** Marks a provider puts before a title ("EN - ", "4K-FR - ") are no longer than this, condensed. */
    private const val LONGEST_MARK = 14

    /** Marks after it with no year or size in front ("FHD", "MULTI"). */
    private const val SHORT_END = 6

    /**
     * The best [limit] of [places] (each a place in [names], whose name contains the search): best match
     * first, then shorter names, then as stored. [title] is a name tidied of the provider's marks.
     */
    fun titles(places: IntArray, names: Array<String>, title: (Int) -> String, query: SearchText.Query, limit: Int, stillWanted: () -> Unit = {}): List<Int> {
        if (places.isEmpty() || limit <= 0) return emptyList()
        // Shortest first, then as stored: packed into one number each, so sorting is quick.
        val byLength = LongArray(places.size) { i -> (names[places[i]].length.toLong() shl 32) or places[i].toLong() }
        byLength.sort()
        val picked = ArrayList<Long>()
        var leading = 0 // the title itself, or starting with the search's words (6 and 7)
        var whole = 0 // or with them somewhere in it (5 and up)
        for ((n, packed) in byLength.withIndex()) {
            if (n and 0xFF == 0) stillWanted()
            val place = (packed and 0xFFFFFFFFL).toInt()
            val name = names[place]
            val from = name.indexOf(query.condensed)
            val mayLead = from in 0..LONGEST_MARK
            // With nothing after it but a year or a mark or two, it may be the title exactly: always looked at.
            val after = name.length - from - query.condensed.length
            val mayBeIt = mayLead && (after <= SHORT_END || name[from + query.condensed.length].isDigit())
            if (!mayBeIt && (leading >= limit || (!mayLead && whole >= limit))) continue
            val rank = SearchText.titleRank(title(place), name, query)
            if (rank >= 6) leading++
            if (rank >= 5) whole++
            picked += ((7L - rank) shl 56) or n.toLong()
        }
        picked.sort()
        return picked.take(limit).map { (byLength[(it and 0xFFFFFFFFL).toInt()] and 0xFFFFFFFFL).toInt() }
    }
}
