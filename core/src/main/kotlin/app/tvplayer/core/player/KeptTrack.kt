package app.tvplayer.core.player

/**
 * An audio or subtitle track as it's remembered for a film, series or channel, to find the same one again in
 * the next episode or on the next visit. Written with its language and name first, as it always was, so what
 * older builds kept (just those two) still reads.
 */
data class KeptTrack(
    val language: String = "",
    val label: String = "",
    /** Its kind ("audio/ac3"), how many channels, and what it's for (described for the blind, a commentary...), for sound. */
    val kind: String = "",
    val channels: Int = 0,
    val roles: Int = 0,
    /** Where it was in the list, or -1 when that's not known. */
    val place: Int = -1,
    /** Only the lines in another language ("forced" subtitles), not every word. */
    val forced: Boolean = false,
    /** Subtitles written as text, rather than pictures of it. */
    val written: Boolean = false,
) {
    fun save(sound: Boolean): String =
        if (sound) listOf(language, label, kind, channels, roles, place).joinToString(SEP)
        else listOf(language, label, if (forced) FORCED else "").joinToString(SEP)

    /** How well [other], a sound track there is now, matches this one: 0 if it isn't it at all. */
    fun soundMatch(other: KeptTrack): Int {
        var close = 0
        if (roles == other.roles) close += 8
        if (channels > 0 && channels == other.channels) close += 4
        if (kind.isNotEmpty() && kind == other.kind) close += 2
        val samePlace = place >= 0 && place == other.place
        if (samePlace) close += 1
        if (language.isEmpty() && label.isEmpty()) {
            // Nothing to call it by: the same sort of sound, or failing that the same place in the list.
            val sameSort = kind.isNotEmpty() && kind == other.kind && channels == other.channels
            return if (sameSort || samePlace) close.coerceAtLeast(1) else 0
        }
        var score = 0
        if (language.isNotEmpty() && language.equals(other.language, ignoreCase = true)) score += 40
        if (label.isNotEmpty() && label == other.label) score += 20
        // (What it's like only settles it between tracks called the same.)
        return if (score == 0) 0 else score + close
    }

    /** The same for subtitles: between equals, written ones (which take the style chosen) over pictures of text. */
    fun subtitleMatch(other: KeptTrack): Int {
        var score = 0
        if (language.isNotEmpty() && language.equals(other.language, ignoreCase = true)) score += 4
        if (label.isNotEmpty() && label == other.label) score += 2
        if (score == 0) return 0
        if (other.written) score += 1
        // The odd line instead of every word, or the other way about.
        if (forced != other.forced) score -= 3
        return score.coerceAtLeast(1)
    }

    companion object {
        /** Between the parts: never found in a name. */
        const val SEP = "\u0001"
        private const val FORCED = "forced"

        fun read(saved: String): KeptTrack {
            val parts = saved.split(SEP)
            return KeptTrack(
                language = parts[0],
                label = parts.getOrNull(1).orEmpty(),
                kind = parts.getOrNull(2)?.takeIf { it != FORCED }.orEmpty(),
                channels = parts.getOrNull(3)?.toIntOrNull() ?: 0,
                roles = parts.getOrNull(4)?.toIntOrNull() ?: 0,
                place = parts.getOrNull(5)?.toIntOrNull() ?: -1,
                forced = parts.getOrNull(2) == FORCED,
            )
        }
    }
}
