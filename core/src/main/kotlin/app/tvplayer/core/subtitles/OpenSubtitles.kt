package app.tvplayer.core.subtitles

import java.net.URLEncoder
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** One subtitle file OpenSubtitles offers for a film or episode. */
data class SubtitleResult(
    val fileId: Long,
    val language: String,
    val release: String,
    val downloads: Int,
    val hearingImpaired: Boolean,
    /** Pictures a second of the copy it was made for; 0 if not said. */
    val frameRate: Float = 0f,
    /** From someone OpenSubtitles vouches for. */
    val trusted: Boolean = false,
    /** Translated by a computer rather than a person. */
    val machineTranslated: Boolean = false,
    /** Only covers the lines in another language, a handful for the whole film. */
    val foreignPartsOnly: Boolean = false,
    /** The film or series it's for, by OpenSubtitles' account; empty if not said. */
    val about: String = "",
)

/** What's known of the copy playing, to put the subtitles likeliest to suit it first. */
data class SubtitleFit(
    /** Pictures a second; null if not known. */
    val frameRate: Float? = null,
    /** The names the copy goes by, which may say where it's from or which cut it is ("Extended", "BluRay"). */
    val names: String = "",
    /** The title searched for by name, which can bring up others like it; null if looked up exactly. */
    val title: String? = null,
)

class SubtitlesException(message: String) : Exception(message)

/** What to look for: a film by TMDB id, an episode by its series' TMDB id, or by name. */
data class SubtitleQuery(
    val tmdbId: Long? = null,
    val seriesTmdbId: Long? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val title: String? = null,
    val year: Int? = null,
)

/** Builds requests for, and reads replies from, the OpenSubtitles.com REST API. */
object OpenSubtitles {
    const val BASE = "https://api.opensubtitles.com/api/v1"
    const val USER_AGENT = "Skyfall v1.0"

    /** Languages offered in Settings, as OpenSubtitles codes with their names. */
    val LANGUAGES = listOf(
        "en" to "English", "fr" to "French", "de" to "German", "es" to "Spanish", "it" to "Italian",
        "pt-PT" to "Portuguese", "nl" to "Dutch", "pl" to "Polish", "ro" to "Romanian", "tr" to "Turkish",
        "ar" to "Arabic", "el" to "Greek",
    )

    private val json = Json { ignoreUnknownKeys = true }

    fun searchUrl(query: SubtitleQuery, language: String): String {
        val params = LinkedHashMap<String, String>()
        when {
            query.seriesTmdbId != null && query.season != null && query.episode != null -> {
                params["episode_number"] = query.episode.toString()
                params["parent_tmdb_id"] = query.seriesTmdbId.toString()
                params["season_number"] = query.season.toString()
            }
            query.tmdbId != null -> params["tmdb_id"] = query.tmdbId.toString()
            !query.title.isNullOrBlank() -> {
                params["query"] = query.title.trim().lowercase()
                if (query.season != null && query.episode != null) {
                    params["season_number"] = query.season.toString()
                    params["episode_number"] = query.episode.toString()
                } else if (query.year != null) {
                    params["year"] = query.year.toString()
                }
            }
            else -> throw SubtitlesException("Not enough is known about this title to search for subtitles.")
        }
        params["languages"] = language.lowercase()
        params["foreign_parts_only"] = "exclude"
        if ("query" !in params) {
            // Only the first page is read, so it should be the most used ones. (By name, its own order
            // is best: the nearest names first.)
            params["order_by"] = "download_count"
            params["order_direction"] = "desc"
        }
        // OpenSubtitles asks for parameters in alphabetical order (it serves them from a cache).
        return BASE + "/subtitles?" + params.toSortedMap().entries.joinToString("&") { (k, v) ->
            "$k=" + URLEncoder.encode(v, "UTF-8").replace("+", "%20")
        }
    }

    /** [query] by its title instead, for when looking it up exactly finds nothing (it may be known as something else there); null if that's no different. */
    fun byName(query: SubtitleQuery): SubtitleQuery? =
        if (query.title.isNullOrBlank() || (query.tmdbId == null && query.seriesTmdbId == null)) null
        else query.copy(tmdbId = null, seriesTmdbId = null)

    fun loginBody(username: String, password: String): String =
        buildJsonObject { put("username", username); put("password", password) }.toString()

    fun downloadBody(fileId: Long): String = buildJsonObject { put("file_id", fileId); put("sub_format", "srt") }.toString()

    private fun obj(text: String): JsonObject = try {
        json.parseToJsonElement(text) as? JsonObject
    } catch (e: SerializationException) {
        null
    } ?: throw SubtitlesException("OpenSubtitles sent a reply the app couldn't read.")

    private fun JsonObject.str(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.flag(key: String) = str(key).let { it == "true" || it == "1" }

    /** The subtitles in a reply, the likeliest to suit [fit] first. */
    fun parseSearch(text: String, fit: SubtitleFit = SubtitleFit()): List<SubtitleResult> {
        val data = obj(text)["data"] as? JsonArray ?: return emptyList()
        val found = data.filterIsInstance<JsonObject>().mapNotNull { item ->
            val a = item["attributes"] as? JsonObject ?: return@mapNotNull null
            val file = (a["files"] as? JsonArray)?.filterIsInstance<JsonObject>()?.firstOrNull() ?: return@mapNotNull null
            val id = (file["file_id"] as? JsonPrimitive)?.longOrNull ?: return@mapNotNull null
            val about = a["feature_details"] as? JsonObject
            SubtitleResult(
                fileId = id,
                language = a.str("language").orEmpty(),
                release = a.str("release")?.takeIf { it.isNotBlank() } ?: file.str("file_name").orEmpty(),
                downloads = (a["download_count"] as? JsonPrimitive)?.intOrNull ?: 0,
                hearingImpaired = a.flag("hearing_impaired"),
                frameRate = (a["fps"] as? JsonPrimitive)?.floatOrNull ?: 0f,
                trusted = a.flag("from_trusted"),
                machineTranslated = a.flag("ai_translated") || a.flag("machine_translated"),
                foreignPartsOnly = a.flag("foreign_parts_only"),
                // (For an episode, the series' name.)
                about = about?.str("parent_title")?.takeIf { it.isNotBlank() } ?: about?.str("title").orEmpty(),
            )
        }
        val title = fit.title?.let(::plain).orEmpty()
        val version = Version.of(fit.names)
        return found.filterNot { it.foreignPartsOnly }.sortedWith(
            compareBy<SubtitleResult> { if (title.isEmpty() || it.about.isEmpty() || plain(it.about) == title) 0 else 1 }
                // Made for another speed it drifts further out all the way through, which moving it can't put right.
                .thenBy { speedFit(fit.frameRate, it.frameRate) }
                .thenBy { it.machineTranslated }
                .thenBy { it.hearingImpaired }
                .thenByDescending { version.shared(Version.of(it.release)) }
                .thenByDescending { it.trusted }
                .thenByDescending { it.downloads },
        )
    }

    private fun plain(title: String) = title.lowercase().filter { it.isLetterOrDigit() }

    /**
     * 0 if subtitles made for [theirs] pictures a second keep time with a film at [ours], 1 if either isn't
     * known, 2 if they don't. Twice as many pictures (25 and 50), or 24 shown as 30 (American TV), take the
     * same time; 24 and 25 don't, being the same pictures shown faster.
     */
    internal fun speedFit(ours: Float?, theirs: Float): Int {
        if (ours == null || ours <= 0f || theirs <= 0f) return 1
        val ratio = maxOf(ours, theirs) / minOf(ours, theirs)
        return if (listOf(1f, 2f, 1.25f, 2.5f).any { kotlin.math.abs(ratio / it - 1f) < 0.0025f }) 0 else 2
    }

    /** Where a copy comes from and which cut it is, as far as its name says. */
    private class Version(val source: String?, val cuts: Set<String>) {
        /** Higher the more alike: another source, or another cut, counts against. */
        fun shared(other: Version): Int {
            val from = if (source == null || other.source == null) 0 else if (source == other.source) 1 else -1
            return from + (cuts intersect other.cuts).size - (cuts subtract other.cuts).size - (other.cuts subtract cuts).size
        }

        companion object {
            private fun word(pattern: String) = Regex("(?<![a-z0-9])(?:$pattern)(?![a-z0-9])", RegexOption.IGNORE_CASE)
            private val SOURCES = listOf(
                "disc" to word("blu-?ray|bd-?rip|br-?rip|bd-?remux|remux"),
                "web" to word("web|web[ .-]?(?:dl|rip)"),
                "tv" to word("hdtv|pdtv|dsr|tv-?rip"),
                "dvd" to word("dvd|dvd-?rip|dvd-?scr"),
                "cinema" to word("cam|hd-?cam|hd-?ts|telesync"),
            )
            private val CUTS = listOf(
                "extended" to word("extended"), "unrated" to word("unrated"), "uncut" to word("uncut"),
                "theatrical" to word("theatrical"), "imax" to word("imax"),
                "director" to word("director'?s[ ._-]cut"), "final" to word("final[ ._-]cut"),
            )

            fun of(name: String) = Version(
                SOURCES.firstOrNull { it.second.containsMatchIn(name) }?.first,
                CUTS.filter { it.second.containsMatchIn(name) }.map { it.first }.toSet(),
            )
        }
    }

    fun parseToken(text: String): String =
        obj(text).str("token")?.takeIf { it.isNotBlank() } ?: throw SubtitlesException("OpenSubtitles didn't accept that username and password.")

    fun parseDownloadLink(text: String): String {
        val o = obj(text)
        return o.str("link")?.takeIf { it.startsWith("https://") }
            ?: throw SubtitlesException(o.str("message") ?: "OpenSubtitles didn't give a download link.")
    }

    /** A friendly explanation for an OpenSubtitles error code. */
    fun explain(code: Int): String = when (code) {
        401 -> "OpenSubtitles didn't accept the API key or sign-in. Check them in Settings › Online services."
        403 -> "OpenSubtitles refused the request. Check the API key in Settings › Online services."
        406, 429 -> "You've reached today's OpenSubtitles download limit. Signing in to a free account raises it."
        in 500..599 -> "OpenSubtitles is having problems. Try again later."
        else -> "OpenSubtitles replied with an error ($code)."
    }

    /** Season and episode from titles like "Show · S1 E3" or "Show S01E03". */
    fun seasonEpisode(title: String): Pair<Int, Int>? {
        val m = Regex("""[Ss](\d{1,2})\s*[Ee](\d{1,3})""").find(title) ?: return null
        return m.groupValues[1].toInt() to m.groupValues[2].toInt()
    }
}
