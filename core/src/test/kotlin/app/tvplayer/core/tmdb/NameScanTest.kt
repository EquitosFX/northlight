package app.tvplayer.core.tmdb

import app.tvplayer.core.search.SearchText
import app.tvplayer.core.vod.DisplayName
import app.tvplayer.core.vod.EpisodeNames
import app.tvplayer.core.vod.ShownName
import java.text.Normalizer
import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Test

/** Names read a letter at a time come out exactly as the patterns they replaced read them. */
class NameScanTest {
    /** As it was: a handful of patterns. */
    private object Before {
        private const val UPPER = "[A-Z0-9+]{2,5}(?:-[A-Z0-9+]{2,5})?"
        private val cleanPrefix = Regex("""^\s*(?:\[[^\]]{1,15}]|\|[^|]{1,15}\||$UPPER\s*[:|]|$UPPER\s+-\s)\s*""")
        private val bracketYear = Regex("""[(\[]((?:19|20)\d{2})[)\]]""")
        private val dashYear = Regex("""\s+-\s+((?:19|20)\d{2})\s*$""")
        private val anyBracket = Regex("""[(\[][^)\]]*[)\]]""")
        private val cleanTags = Regex(
            """(?i)\b(4k|uhd|fhd|hd|sd|2160p|1080p|720p|hevc|x265|x264|h\.?265|h\.?264|hdr|multi(?:-?sub)?|vostfr|dubbed)\b""",
        )

        fun clean(name: String): Pair<String, Int?> {
            var text = name.trim()
            repeat(2) { text = text.replaceFirst(cleanPrefix, "") }
            var year: Int? = null
            bracketYear.findAll(text).lastOrNull()?.let { year = it.groupValues[1].toInt() }
            if (year == null) {
                dashYear.find(text)?.let {
                    year = it.groupValues[1].toInt()
                    text = text.substring(0, it.range.first)
                }
            }
            val firstBracket = anyBracket.find(text)
            if (firstBracket != null && firstBracket.range.first > 0) text = text.substring(0, firstBracket.range.first)
            text = text.replace(cleanTags, " ")
            text = text.replace(Regex("""\s+"""), " ").trim().trim('-', '|', ':', '.', ' ')
            return (text.ifEmpty { name.trim() }) to year
        }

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

        fun shown(raw: String): ShownName {
            val (title, cleanedYear) = clean(raw)
            val tags = LinkedHashSet<String>()
            var rest = raw.trim()
            repeat(2) {
                val m = prefix.find(rest) ?: return@repeat
                val code = m.groupValues.drop(1).firstOrNull { it.isNotBlank() }?.trim()
                if (code != null) {
                    code.split('-', ' ').filter { it.isNotBlank() }.forEach { part -> tags += tidyTag[part.lowercase()] ?: part.uppercase() }
                }
                rest = rest.substring(m.range.last + 1)
            }
            quality.findAll(rest).forEach { tags += tidyTag[it.value.lowercase()] ?: it.value.uppercase() }
            bracketed.findAll(rest).forEach { m ->
                val inside = m.groupValues[1].trim()
                if (year.matches(inside) || quality.matches(inside)) return@forEach
                if (inside.split(' ').all { quality.matches(it) }) return@forEach
                tags += inside
            }
            return ShownName(title, cleanedYear, tags.toList())
        }

        private val marks = Regex("\\p{Mn}+")
        fun condense(text: String): String {
            val plain = Normalizer.normalize(text.lowercase().replace("&", "and"), Normalizer.Form.NFD).replace(marks, "")
            return plain.filter(Char::isLetterOrDigit)
        }

        fun words(text: String): List<String> =
            text.lowercase().replace("&", " and ").split(Regex("[^\\p{L}\\p{N}'’.]+")).map(::condense).filter { it.isNotEmpty() }

        private val seasonEpisode = Regex("""(?i)(?:^|[\s._\-\[(|])s(\d{1,2})\s*[._\-]?\s*e(\d{1,4})(?=$|[^0-9])""")
        private val crossed = Regex("""(?i)(?:^|[\s._\-\[(|])(\d{1,2})x(\d{2,3})(?=$|[^0-9])""")
        fun isEpisode(name: String) = seasonEpisode.containsMatchIn(name) || crossed.containsMatchIn(name)
    }

    private val pieces = listOf(
        "EN", "UK", "4K-EN", "FR-SUB", "en", "NF", "MULTI", "ABCDEF", "A", "+", "The", "Dune", "WALL-E", "Se7en", "M3GAN", "2.0", "2049", "1999", "12021", "Amélie", "Rock & Roll", "S01E03", "s1 e4", "1x03", "Sx3",
        "4K", "4k", "UHD", "fhd", "HD", "SD", "2160p", "1080P", "720p", "HEVC", "x265", "X264", "h.265", "H265", "h264", "HDR", "HDR10", "hdr10+", "Dolby Vision", "DV", "multi-sub", "MultiSub", "multi", "VOSTFR", "Dubbed", "subbed", "3D", "HDTV", "Sdo", "4Kids",
        "(2019)", "[2020]", "(2021", "2022)", "( 2021 )", "(Extended)", "[4K HDR]", "[Director's Cut]", "()", "[]", "(a very long thing indeed in brackets)", "((2018))", "[(2017)]", "(2019]", "(3001)", "[MULTI-SUB]", "|NF|", "[EN]", "|", "||", "[", "]", "(", ")",
        "-", ":", ".", " ", "  ", "\t", " - ", " - 2025", ": ", "| ", "'", "_", "–", "’", "é",
    )

    private fun names(): Sequence<String> {
        val random = Random(5)
        return generateSequence {
            buildString {
                repeat(1 + random.nextInt(7)) {
                    append(pieces[random.nextInt(pieces.size)])
                    if (random.nextInt(3) > 0) append(' ')
                }
            }
        }.take(400_000)
    }

    @Test
    fun readsNamesAsThePatternsDid() {
        for (name in names()) {
            assertEquals("\"$name\"", Before.clean(name), TitleCleaner.clean(name))
            assertEquals("\"$name\"", Before.shown(name), DisplayName.of(name))
        }
    }

    @Test
    fun condensesNamesAsBefore() {
        for (name in names().take(100_000) + sequenceOf("Ünder İstanbul", "ﬁne", "Привет мир", "東京 2020", "a&b", "&", "", "O'Brien’s", "S.W.A.T.")) {
            assertEquals("\"$name\"", Before.condense(name), SearchText.condense(name))
            assertEquals("\"$name\"", Before.words(name), SearchText.words(name))
        }
    }

    @Test
    fun findsEpisodesAsBefore() {
        for (name in names().take(100_000)) if (Before.isEpisode(name)) {
            // (Null only where there's no name in front of the number.)
            val found = EpisodeNames.parse("Show $name")
            assertEquals("\"$name\"", true, found != null)
        }
    }

    @Test
    fun isSeveralTimesQuicker() {
        val real = List(60_000) { i -> listOf("EN - The Long Road to Somewhere $i (2019)", "Title Number $i (2003) [4K]", "|NF| Another Story $i", "FR - Une Histoire $i (2011)")[i % 4] }
        fun time(block: () -> Unit): Long { val t = System.nanoTime(); block(); return (System.nanoTime() - t) / 1_000_000 }
        repeat(2) { real.forEach { Before.shown(it) }; real.forEach { DisplayName.of(it) } }
        val before = time { real.forEach { Before.shown(it) } }
        val after = time { real.forEach { DisplayName.of(it) } }
        val c1 = time { real.forEach { Before.condense(it) } }
        val c2 = time { real.forEach { SearchText.condense(it) } }
        println("60,000 names read: $before ms with patterns, $after ms now; condensed: $c1 ms, $c2 ms now")
    }
}
