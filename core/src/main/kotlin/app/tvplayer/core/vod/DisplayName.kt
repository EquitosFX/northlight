package app.tvplayer.core.vod

import app.tvplayer.core.tmdb.NameScan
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
    private val quality = Regex(
        """(?i)\b(4k|uhd|fhd|hd|sd|2160p|1080p|720p|hevc|x265|h\.?265|hdr10\+?|hdr|dolby vision|dv|multi(?:-?sub)?|vostfr|dubbed|subbed|3d)\b""",
    )
    /** The marks above, for when one is all there is in the brackets. */
    private val qualityWords = setOf(
        "4k", "uhd", "fhd", "hd", "sd", "2160p", "1080p", "720p", "hevc", "x265", "h265", "h.265", "hdr10", "hdr", "dolby vision", "dv",
        "multi", "multisub", "multi-sub", "vostfr", "dubbed", "subbed", "3d",
    )

    private fun isQuality(text: String) = text.length <= 12 && text.lowercase() in qualityWords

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
            val m = NameScan.mark(rest, anyCase = true) ?: return@repeat
            val code = rest.substring(m.from, m.to).trim()
            if (code.isNotEmpty()) {
                code.split('-', ' ').filter { it.isNotBlank() }.forEach { part ->
                    tags += tidyTag[part.lowercase()] ?: part.uppercase()
                }
            }
            rest = rest.substring(m.end)
        }
        // Quality words and anything else in brackets after the name ("Extended", "Director's Cut").
        if (NameScan.mayHaveQuality(rest)) quality.findAll(rest).forEach { tags += tidyTag[it.value.lowercase()] ?: it.value.uppercase() }
        var i = 0
        while (i < rest.length) {
            if (!NameScan.opens(rest[i])) {
                i++
                continue
            }
            var close = i + 1
            while (close < rest.length && !NameScan.closes(rest[close])) close++
            if (close >= rest.length) break
            if (close - i - 1 !in 1..24) {
                i++
                continue
            }
            val inside = rest.substring(i + 1, close).trim()
            val said = (inside.length == 4 && NameScan.year(inside, 0) != null) || isQuality(inside) || inside.split(' ').all(::isQuality) || TitleCleaner.isPart(inside)
            if (!said) tags += inside
            i = close + 1
        }
        return ShownName(title, cleanedYear, tags.toList())
    }

    /** The tidy names that more than one of [raws] share: those copies show their tags to tell them apart. */
    fun shared(raws: Iterable<String>): Set<String> =
        raws.groupingBy { of(it).title.lowercase() }.eachCount().filterValues { it > 1 }.keys
}
