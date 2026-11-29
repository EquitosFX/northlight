package app.tvplayer.core.vod

import app.tvplayer.core.tmdb.TitleCleaner

/**
 * A film's or series' name as shown: "EN - Heart of the Beast (2026) [4K]" becomes "Heart of the Beast",
 * with 2026 as its year and "EN · 4K" as its tags. The tags tell apart copies of the same title.
 */
data class ShownName(val title: String, val year: Int?, val tags: List<String>) {
    /** "EN · 4K", or "" when there are none. */
    val tagLine: String get() = tags.joinToString(" · ")
}

object DisplayName {
    private const val CODE = "[A-Za-z0-9+]{2,5}(?:-[A-Za-z0-9+]{2,5})?"
    private val prefix = Regex("""^\s*(?:\[([^\]]{1,15})]|\|([^|]{1,15})\||($CODE)\s*[:|]|($CODE)\s+-\s)\s*""")
    private val quality = Regex(
        """(?i)\b(4k|uhd|fhd|hd|sd|2160p|1080p|720p|hevc|x265|h\.?265|hdr10\+?|hdr|dolby vision|dv|multi(?:-?sub)?|vostfr|dubbed|subbed|3d)\b""",
    )
    private val bracketed = Regex("""[(\[]([^)\]]{1,24})[)\]]""")
    private val year = Regex("""^(?:19|20)\d{2}$""")

    private val tidyTag = mapOf(
        "uhd" to "4K", "2160p" to "4K", "4k" to "4K", "fhd" to "FHD", "1080p" to "FHD", "720p" to "HD", "hd" to "HD",
        "sd" to "SD", "hevc" to "HEVC", "x265" to "HEVC", "h265" to "HEVC", "h.265" to "HEVC", "hdr" to "HDR",
        "hdr10" to "HDR", "hdr10+" to "HDR10+", "dolby vision" to "Dolby Vision", "dv" to "Dolby Vision",
        "multi" to "Multi-sub", "multisub" to "Multi-sub", "multi-sub" to "Multi-sub", "vostfr" to "VOSTFR",
        "dubbed" to "Dubbed", "subbed" to "Subbed", "3d" to "3D",
    )

    fun of(raw: String): ShownName {
        val (title, cleanedYear) = TitleCleaner.clean(raw)
        val tags = LinkedHashSet<String>()
        // Language or country codes in front: "EN - ", "|UK|", "[NF]", "4K-EN:".
        var rest = raw.trim()
        repeat(2) {
            val m = prefix.find(rest) ?: return@repeat
            val code = m.groupValues.drop(1).firstOrNull { it.isNotBlank() }?.trim()
            if (code != null) {
                code.split('-', ' ').filter { it.isNotBlank() }.forEach { part ->
                    tags += tidyTag[part.lowercase()] ?: part.uppercase()
                }
            }
            rest = rest.substring(m.range.last + 1)
        }
        // Quality words and anything else in brackets after the name ("Extended", "Director's Cut").
        quality.findAll(rest).forEach { tags += tidyTag[it.value.lowercase()] ?: it.value.uppercase() }
        bracketed.findAll(rest).forEach { m ->
            val inside = m.groupValues[1].trim()
            if (year.matches(inside) || quality.matches(inside)) return@forEach
            if (inside.split(' ').all { quality.matches(it) }) return@forEach
            tags += inside
        }
        return ShownName(title, cleanedYear, tags.toList())
    }

    /** The tidy names that more than one of [raws] share: those copies show their tags to tell them apart. */
    fun shared(raws: Iterable<String>): Set<String> =
        raws.groupingBy { of(it).title.lowercase() }.eachCount().filterValues { it > 1 }.keys
}
