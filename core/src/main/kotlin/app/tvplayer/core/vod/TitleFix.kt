package app.tvplayer.core.vod

import app.tvplayer.core.tmdb.TmdbResult
import java.security.MessageDigest

/**
 * A copy of a film the provider lists under another film's name ("Film" that plays "Film 2"), put right by
 * the viewer: the copy goes by the right name instead, so it leaves the one and joins the other.
 */
object TitleFix {
    /**
     * What a correction is kept under: the copy's own file at the provider and the name the provider gave it.
     * No address or sign-in is in it, so it holds when those change, and on another box. If the provider puts
     * the name right, the correction no longer applies.
     */
    fun key(kind: String, url: String, name: String): String = prefix(kind, url) + name

    fun prefix(kind: String, url: String): String {
        val file = url.substringBefore('?').substringAfterLast('/').substringBeforeLast('.')
        // An address like "play.php?id=12" says which file it is in the part after the question mark.
        val query = url.substringAfter('?', "")
        val asked = if (query.isEmpty()) "" else "~" + MessageDigest.getInstance("SHA-256").digest(query.toByteArray()).take(5).joinToString("") { "%02x".format(it) }
        return "$kind|$file$asked|"
    }

    /** [original] under the right [title]: its language and quality marks stay as they were ("Film 2 (2022) [EN] [4K]"). */
    fun named(original: String, title: String, year: Int?): String {
        val clean = title.map { if (it in "()[]|") ' ' else it }.joinToString("").split(' ').filter { it.isNotEmpty() }.joinToString(" ")
        val tags = VodVersions.shown(original).tags.joinToString("") { " [$it]" }
        return clean + (year?.let { " ($it)" } ?: "") + tags
    }

    /** Which film is meant, likeliest first: those whose names start the same (the rest of a series), the best known first. */
    fun likeliest(found: List<TmdbResult>, title: String): List<TmdbResult> {
        fun plain(text: String) = text.lowercase().filter(Char::isLetterOrDigit)
        val wanted = plain(title)
        return found.sortedWith(
            compareByDescending<TmdbResult> { wanted.isNotEmpty() && plain(it.title).startsWith(wanted) }.thenByDescending { it.votes },
        )
    }
}
