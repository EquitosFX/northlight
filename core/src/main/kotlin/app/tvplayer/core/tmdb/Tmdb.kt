package app.tvplayer.core.tmdb

import kotlinx.serialization.json.contentOrNull
import java.net.URLEncoder
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Turns an IPTV listing name into something TMDB can search for:
 * "EN - The Long Ferry (2021) [4K]" becomes "The Long Ferry" and 2021.
 */
object TitleCleaner {

    private val tags = Regex(
        """(?i)\b(4k|uhd|fhd|hd|sd|2160p|1080p|720p|hevc|x265|x264|h\.?265|h\.?264|hdr|multi(?:-?sub)?|vostfr|dubbed)\b""",
    )

    private const val NUMBER = "(?:[2-9]|1[0-9]|II|III|IV|V|VI{1,3}|IX|X|One|Two|Three|Four|Five)"
    private val partOf = Regex("""(?i)^(?:part|pt\.?|vol\.?|volume|chapter)\s*(?:1|I|$NUMBER)$""")
    private val partAlone = Regex("^(?:[2-9]|II|III|IV)$")
    private val partAfter = Regex("""(?i)[)\]]\s*((?:part|vol\.?|volume|chapter)\s+(?:1|I|$NUMBER))\b""")

    /** The part of a story named in the brackets from [from] on ("Part 2", "II"), or null; [isPart] says what counts. */
    private fun sequel(text: String, from: Int): String? {
        var i = from
        while (i < text.length) {
            if (NameScan.opens(text[i])) {
                var close = i + 1
                while (close < text.length && !NameScan.closes(text[close])) close++
                if (close >= text.length) break
                val inside = text.substring(i + 1, close).trim()
                if (isPart(inside)) return inside
                i = close
            }
            i++
        }
        return if (text.length - from > 6) partAfter.find(text, from)?.groupValues?.get(1) else null
    }

    /** Whether what's in a bracket is which part of a story it is: "Part 2", "Vol. 2", "2", "II". */
    fun isPart(inside: String): Boolean = inside.length in 1..14 && (partAlone.matches(inside) || (inside.length > 3 && partOf.matches(inside)))

    // (See NameScan for why this isn't a handful of patterns.)
    fun clean(name: String): Pair<String, Int?> {
        var text = name.trim()
        repeat(2) { NameScan.mark(text, anyCase = false)?.let { text = text.substring(it.end) } }

        var year = NameScan.bracketYear(text)
        if (year == null) {
            val dash = NameScan.dashYear(text)
            if (dash >= 0) {
                year = NameScan.yearAtEnd(text)
                text = text.substring(0, dash)
            }
        }
        // Everything from the first bracket on is tags or the year.
        val firstBracket = NameScan.firstBracket(text)
        if (firstBracket > 0) {
            // Except which part of a story it is: "Film (Part 2)" isn't another copy of "Film".
            val part = sequel(text, firstBracket)
            text = text.substring(0, firstBracket)
            if (part != null) text = "$text $part"
        }
        if (NameScan.mayHaveQuality(text)) text = text.replace(tags, " ")
        text = NameScan.tidySpaces(text).trim('-', '|', ':', '.', ' ')
        return (text.ifEmpty { name.trim() }) to year
    }
}

/** A search hit. */
data class TmdbResult(
    val id: Long,
    val title: String,
    val year: Int?,
    val popularity: Double,
    /** How many people have rated it on TMDB: the well-known one of several with the same name has far more. */
    val votes: Int = 0,
    val poster: String? = null,
)

/** A person on TMDB. [role] is a character, a job such as "Director", or a field such as "Acting". */
data class TmdbPerson(val id: Long, val name: String, val role: String? = null, val photo: String? = null)

/** One film or show a person worked on. [mediaType] is "movie" or "tv". */
data class TmdbCredit(val title: String, val year: Int?, val mediaType: String, val role: String?)

/** What the details screens show. Image fields are full addresses. */
data class TmdbDetails(
    val id: Long,
    val title: String,
    val year: Int?,
    val overview: String?,
    val poster: String?,
    val backdrop: String?,
    val rating: Double?,
    val runtimeMinutes: Int?,
    val genres: List<String>,
    val cast: List<TmdbPerson>,
    /** Directors for a film; creators for a show. */
    val directors: List<TmdbPerson>,
    val seasons: Int?,
)

object TmdbUrls {
    private const val BASE = "https://api.themoviedb.org/3"
    private fun enc(value: String) = URLEncoder.encode(value, "UTF-8")

    /** [type] is "movie" or "tv". */
    fun search(type: String, title: String, year: Int?): String {
        val yearParam = when {
            year == null -> ""
            type == "tv" -> "&first_air_date_year=$year"
            else -> "&year=$year"
        }
        return "$BASE/search/$type?query=${enc(title)}$yearParam&language=en-GB&include_adult=false"
    }

    fun details(type: String, id: Long): String = "$BASE/$type/$id?append_to_response=credits&language=en-GB"

    fun searchPerson(name: String): String = "$BASE/search/person?query=${enc(name)}&language=en-GB&include_adult=false"

    fun personCredits(id: Long): String = "$BASE/person/$id/combined_credits?language=en-GB"

    /** Titles TMDB suggests for people who liked this one; [type] is "movie" or "tv". */
    fun recommendations(type: String, id: Long): String = "$BASE/$type/$id/recommendations?language=en-GB&page=1"

    /** What's trending this week: films or series ([type] "movie" or "tv"). */
    fun trending(type: String, page: Int = 1): String = "$BASE/trending/$type/week?language=en-GB&page=$page"

    /** Popular, well-liked films or series ([type] "movie" or "tv") in one genre. */
    fun discover(type: String, genreId: Int, page: Int = 1): String =
        "$BASE/discover/$type?language=en-GB&sort_by=popularity.desc&vote_count.gte=150&with_genres=$genreId&page=$page"

    /** TMDB's genre numbers by name, for films and for series (the two lists differ a little). */
    fun genreId(name: String, series: Boolean): Int? = (if (series) TV_GENRES else MOVIE_GENRES)[name.trim().lowercase()]

    private val MOVIE_GENRES = mapOf(
        "action" to 28, "adventure" to 12, "animation" to 16, "comedy" to 35, "crime" to 80, "documentary" to 99,
        "drama" to 18, "family" to 10751, "fantasy" to 14, "history" to 36, "horror" to 27, "music" to 10402,
        "mystery" to 9648, "romance" to 10749, "science fiction" to 878, "tv movie" to 10770, "thriller" to 53,
        "war" to 10752, "western" to 37,
    )
    private val TV_GENRES = mapOf(
        "action & adventure" to 10759, "animation" to 16, "comedy" to 35, "crime" to 80, "documentary" to 99,
        "drama" to 18, "family" to 10751, "kids" to 10762, "mystery" to 9648, "news" to 10763, "reality" to 10764,
        "sci-fi & fantasy" to 10765, "soap" to 10766, "talk" to 10767, "war & politics" to 10768, "western" to 37,
        // Film genre names that turn up on series too.
        "action" to 10759, "adventure" to 10759, "science fiction" to 10765, "fantasy" to 10765, "war" to 10768,
    )

    /** A series' or film's artwork, including its title logo. */
    fun images(type: String, id: Long): String = "$BASE/$type/$id/images?include_image_language=en,null"

    /** Trailers and clips for a film or series. */
    fun videos(type: String, id: Long): String = "$BASE/$type/$id/videos?language=en-GB&include_video_language=en,null"

    /** One season of a series: its episodes with titles, descriptions and stills. */
    fun season(id: Long, season: Int): String = "$BASE/tv/$id/season/$season?language=en-GB"

    /** Cheap call used to check a key works. */
    fun check(): String = "$BASE/configuration?language=en-GB"

    fun image(path: String?, size: String): String? = path?.takeIf { it.isNotBlank() }?.let { "https://image.tmdb.org/t/p/$size$it" }

    /**
     * The same TMDB picture at the smallest size that still fills a [width] x [height] pixel space,
     * or null when [url] isn't a TMDB picture or is already that small. Playlists often point at
     * TMDB's full-size originals (thousands of pixels across) for a poster shown a few hundred
     * pixels wide; the smaller copy looks the same on screen but downloads and unpacks far faster.
     */
    fun smaller(url: String, width: Int, height: Int): String? {
        if (width <= 0 || height <= 0) return null
        val marker = "image.tmdb.org/t/p/"
        val at = url.indexOf(marker)
        if (at < 0) return null
        val start = at + marker.length
        val end = url.indexOf('/', start)
        if (end < 0) return null
        val size = url.substring(start, end)
        val current = if (size == "original") Int.MAX_VALUE else SIZE_WIDTH.find(size)?.groupValues?.get(1)?.toIntOrNull() ?: return null
        // Pictures are cropped to fill their space, so a tall space needs a poster (2:3) wide enough for
        // its height, and a wide space a backdrop (16:9) wide enough for its height.
        val needed = maxOf(width, if (height > width) (height * 2 + 2) / 3 else (height * 16 + 8) / 9)
        val pick = WIDTHS.firstOrNull { it >= needed } ?: return null
        if (pick >= current) return null
        return url.substring(0, start) + "w$pick" + url.substring(end)
    }

    private val SIZE_WIDTH = Regex("^w(\\d+)")
    private val WIDTHS = intArrayOf(92, 154, 185, 342, 500, 780, 1280)

    /** TMDB issues two kinds of credential; the long read-access token goes in a header, the short key in the address. */
    fun usesBearer(key: String): Boolean = key.trim().startsWith("eyJ")

    fun withKey(url: String, key: String): String = if (usesBearer(key)) url else "$url&api_key=${enc(key.trim())}"
}

object TmdbParser {
    private val json = Json { ignoreUnknownKeys = true }

    fun parseSearch(text: String): List<TmdbResult> {
        val results = root(text)["results"] as? JsonArray ?: return emptyList()
        return results.mapNotNull { element ->
            val item = element as? JsonObject ?: return@mapNotNull null
            val id = item.num("id")?.toLong() ?: return@mapNotNull null
            TmdbResult(
                id = id,
                title = item.str("title") ?: item.str("name") ?: return@mapNotNull null,
                year = yearOf(item.str("release_date") ?: item.str("first_air_date")),
                popularity = item.num("popularity") ?: 0.0,
                votes = item.num("vote_count")?.toInt() ?: 0,
                poster = TmdbUrls.image(item.str("poster_path"), "w185"),
            )
        }
    }

    /**
     * Prefers an exact title match, then a matching year. Between equals (several series simply called
     * "From"), the one far more people know (rated by many more on TMDB), then the more popular, then
     * TMDB's own order.
     */
    fun pickBest(results: List<TmdbResult>, title: String, year: Int?): TmdbResult? {
        if (results.isEmpty()) return null
        val wanted = normalise(title)
        return results.withIndex().maxWithOrNull(
            compareBy<IndexedValue<TmdbResult>> { (_, r) ->
                (if (normalise(r.title) == wanted) 2 else 0) + (if (year != null && r.year == year) 2 else 0)
            }.thenBy { (_, r) -> votesBand(r.votes) }
                .thenBy { (_, r) -> r.popularity }
                .thenByDescending { it.index },
        )?.value
    }

    /** Rated by none, a few, dozens, hundreds, thousands…: small differences don't overrule TMDB's order. */
    private fun votesBand(votes: Int): Int = if (votes <= 0) 0 else (kotlin.math.log10(votes.toDouble()) + 1).toInt()

    fun parseDetails(text: String): TmdbDetails {
        val item = root(text)
        val id = item.num("id")?.toLong() ?: throw SerializationException("No id")
        val credits = item["credits"] as? JsonObject
        val cast = (credits?.get("cast") as? JsonArray)
            ?.mapNotNull { person(it, "character") }
            ?.take(8)
            .orEmpty()
        val directors = ((credits?.get("crew") as? JsonArray)
            ?.filter { (it as? JsonObject)?.str("job") == "Director" }
            ?.mapNotNull { person(it, "job") }
            .orEmpty() + (item["created_by"] as? JsonArray)?.mapNotNull { person(it, null)?.copy(role = "Creator") }.orEmpty())
            .distinctBy { it.id }
        val runtime = item.num("runtime")?.toInt()
            ?: (item["episode_run_time"] as? JsonArray)?.firstOrNull()?.let { (it as? JsonPrimitive)?.content?.toIntOrNull() }
        return TmdbDetails(
            id = id,
            title = item.str("title") ?: item.str("name") ?: "",
            year = yearOf(item.str("release_date") ?: item.str("first_air_date")),
            overview = item.str("overview"),
            poster = TmdbUrls.image(item.str("poster_path"), "w342"),
            backdrop = TmdbUrls.image(item.str("backdrop_path"), "w1280"),
            rating = item.num("vote_average")?.takeIf { it > 0 },
            runtimeMinutes = runtime?.takeIf { it > 0 },
            genres = (item["genres"] as? JsonArray)?.mapNotNull { (it as? JsonObject)?.str("name") }.orEmpty(),
            cast = cast,
            directors = directors,
            seasons = item.num("number_of_seasons")?.toInt(),
        )
    }

    /**
     * The YouTube id of the best trailer: an official trailer first, then any trailer, then a teaser.
     * Null if there's none on YouTube.
     */
    fun parseTrailer(text: String): String? {
        val videos = (root(text)["results"] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
            .filter { it.str("site").equals("YouTube", ignoreCase = true) && it.str("key") != null }
        val rank = { v: JsonObject ->
            val type = v.str("type")
            val official = (v["official"] as? JsonPrimitive)?.contentOrNull == "true"
            when {
                type == "Trailer" && official -> 0
                type == "Trailer" -> 1
                type == "Teaser" -> 2
                else -> 3
            }
        }
        return videos.filter { rank(it) < 3 }.minByOrNull(rank)?.str("key")
    }

    /** The title logo (the show's name as artwork), English first, or null if TMDB has none. */
    fun parseLogo(text: String): String? {
        val logos = (root(text)["logos"] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
        val best = logos.firstOrNull { it.str("iso_639_1") == "en" && it.str("file_path")?.endsWith(".png") == true }
            ?: logos.firstOrNull { it.str("iso_639_1") == "en" }
            ?: logos.firstOrNull { it.str("iso_639_1") == null }
        return TmdbUrls.image(best?.str("file_path"), "w500")
    }

    fun parseSeason(text: String): List<TmdbEpisode> =
        (root(text)["episodes"] as? JsonArray)?.mapNotNull { element ->
            val item = element as? JsonObject ?: return@mapNotNull null
            TmdbEpisode(
                number = item.num("episode_number")?.toInt() ?: return@mapNotNull null,
                name = item.str("name"),
                overview = item.str("overview"),
                still = TmdbUrls.image(item.str("still_path"), "w300"),
                runtimeMinutes = item.num("runtime")?.toInt()?.takeIf { it > 0 },
                airDate = item.str("air_date"),
                rating = item.num("vote_average")?.takeIf { it > 0 },
            )
        }.orEmpty()

    /** Reads a recommendations answer as credits, so they can be matched to the library like a person's work. */
    fun parseRecommendations(text: String, type: String): List<TmdbCredit> =
        (root(text)["results"] as? JsonArray)?.mapNotNull { element ->
            val item = element as? JsonObject ?: return@mapNotNull null
            TmdbCredit(
                title = item.str("title") ?: item.str("name") ?: return@mapNotNull null,
                year = yearOf(item.str("release_date") ?: item.str("first_air_date")),
                mediaType = item.str("media_type")?.takeIf { it == "movie" || it == "tv" } ?: type,
                role = null,
            )
        }.orEmpty()

    /** Reads the answer to a person search; [TmdbPerson.role] is what they're known for, e.g. "Acting". */
    fun parsePeopleSearch(text: String): List<TmdbPerson> =
        (root(text)["results"] as? JsonArray)?.mapNotNull { person(it, "known_for_department") }.orEmpty()

    /** Reads `combined_credits`: everything acted in, then everything worked on behind the camera, newest first. */
    fun parseCredits(text: String): List<TmdbCredit> {
        val root = root(text)
        fun read(key: String, roleKey: String): List<TmdbCredit> =
            (root[key] as? JsonArray)?.mapNotNull { element ->
                val item = element as? JsonObject ?: return@mapNotNull null
                val type = item.str("media_type") ?: return@mapNotNull null
                if (type != "movie" && type != "tv") return@mapNotNull null
                TmdbCredit(
                    title = item.str("title") ?: item.str("name") ?: return@mapNotNull null,
                    year = yearOf(item.str("release_date") ?: item.str("first_air_date")),
                    mediaType = type,
                    role = item.str(roleKey),
                )
            }.orEmpty()
        return (read("cast", "character") + read("crew", "job"))
            .distinctBy { Triple(it.mediaType, it.title.lowercase(), it.year) }
            .sortedByDescending { it.year ?: 0 }
    }

    private fun person(element: kotlinx.serialization.json.JsonElement, roleKey: String?): TmdbPerson? {
        val item = element as? JsonObject ?: return null
        val id = item.num("id")?.toLong() ?: return null
        return TmdbPerson(
            id = id,
            name = item.str("name") ?: return null,
            role = roleKey?.let { item.str(it) },
            photo = TmdbUrls.image(item.str("profile_path"), "w185"),
        )
    }

    private fun root(text: String): JsonObject = try {
        json.parseToJsonElement(text) as? JsonObject
    } catch (e: SerializationException) {
        null
    } ?: throw SerializationException("Not a TMDB answer")

    private fun normalise(text: String) = text.lowercase().filter { it.isLetterOrDigit() }

    private fun yearOf(date: String?): Int? = date?.take(4)?.toIntOrNull()

    private fun JsonObject.str(key: String): String? {
        val value = this[key] as? JsonPrimitive ?: return null
        if (value is JsonNull) return null
        return value.content.trim().takeIf { it.isNotEmpty() }
    }

    private fun JsonObject.num(key: String): Double? = str(key)?.toDoubleOrNull()
}

/**
 * Finds a person's films and shows among the playlist's own, whose names are untidy
 * ("EN - Low Tide (2019) [4K]"). Names are cleaned and compared letter-for-letter; when both sides
 * have a year they must be within a year of each other, which keeps remakes apart.
 *
 * It holds a number for each title (its place in the database) and a fingerprint of its name, not the title
 * itself: with a big playlist, holding every title took 50 MB, a quarter of all a small TV box lets an app have.
 */
class LibraryIndex private constructor(
    private val keys: LongArray,
    private val ids: LongArray,
    private val years: ShortArray,
    /** Numbers of the titles whose names say Christmas, in the playlists' order. */
    val festive: LongArray,
) {

    val size: Int get() = ids.size

    /**
     * Numbers of every copy of the title [credit] names (its other qualities and languages, a series listed
     * episode by episode), in the playlists' order, [MOST_COPIES] at most; empty when there's none.
     *
     * Copies with the credit's own year come first in line; else those a year either side; else those with no
     * year. Ones with no year join those with one only when no other film of the name has a different year.
     */
    fun matches(credit: TmdbCredit): List<Long> {
        val key = key(credit.mediaType, credit.title)
        var from = keys.binarySearch(key)
        if (from < 0) return emptyList()
        while (from > 0 && keys[from - 1] == key) from--
        var end = from
        while (end < keys.size && keys[end] == key) end++
        fun known(year: Int) = (from until end).any { years[it].toInt() == year }
        // The year they go by: the credit's, a neighbouring one, or (the credit not saying) the first listed's.
        val year = if (credit.year != null) {
            intArrayOf(credit.year, credit.year - 1, credit.year + 1).firstOrNull(::known) ?: 0
        } else {
            years[from].toInt()
        }
        val alone = (from until end).all { years[it].toInt() == 0 || years[it].toInt() == year }
        return (from until end).asSequence()
            .filter { years[it].toInt() == year || (alone && years[it].toInt() == 0) }
            .take(MOST_COPIES).map { ids[it] }.toList()
    }

    /** Written down for the next time Skyfall opens ([stamp] says which playlists it's of), rather than every name read again. */
    fun write(stamp: String): ByteArray {
        val name = stamp.toByteArray()
        val buffer = java.nio.ByteBuffer.allocate(16 + name.size + size * 18 + festive.size * 8)
        buffer.putInt(FORMAT).putInt(name.size).put(name).putInt(size).putInt(festive.size)
        keys.forEach(buffer::putLong)
        ids.forEach(buffer::putLong)
        years.forEach(buffer::putShort)
        festive.forEach(buffer::putLong)
        return buffer.array()
    }

    /** Takes the titles one at a time, so they needn't all be in memory at once. */
    class Builder {
        private var keys = LongArray(1024)
        private var ids = LongArray(1024)
        private var years = ShortArray(1024)
        private var count = 0
        private val festive = ArrayList<Long>()

        fun add(id: Long, name: String, series: Boolean) {
            if (app.tvplayer.core.seasonal.Christmas.looksFestive(name)) festive += id
            if (count == ids.size) {
                keys = keys.copyOf(count * 2)
                ids = ids.copyOf(count * 2)
                years = years.copyOf(count * 2)
            }
            val (title, year) = TitleCleaner.clean(name)
            keys[count] = key(if (series) "tv" else "movie", title)
            ids[count] = id
            years[count] = (year ?: 0).toShort()
            count++
        }

        /** (Titles with the same name stay in the order they were added.) */
        fun build(): LibraryIndex {
            val order = (0 until count).sortedWith { a, b -> keys[a].compareTo(keys[b]) }
            return LibraryIndex(LongArray(count) { keys[order[it]] }, LongArray(count) { ids[order[it]] }, ShortArray(count) { years[order[it]] }, festive.toLongArray())
        }
    }

    companion object {
        // (2: "Film (Part 2)" is a film of its own.)
        private const val FORMAT = 2

        private const val MOST_COPIES = 16

        /** What [write] wrote, or null if it's of other playlists or can't be read. */
        fun read(bytes: ByteArray, stamp: String): LibraryIndex? = runCatching {
            val buffer = java.nio.ByteBuffer.wrap(bytes)
            if (buffer.getInt() != FORMAT) return null
            val name = ByteArray(buffer.getInt()).also(buffer::get)
            if (String(name) != stamp) return null
            val size = buffer.getInt()
            val festive = buffer.getInt()
            if (buffer.remaining() != size * 18 + festive * 8) return null
            LibraryIndex(LongArray(size) { buffer.getLong() }, LongArray(size) { buffer.getLong() }, ShortArray(size) { buffer.getShort() }, LongArray(festive) { buffer.getLong() })
        }.getOrNull()

        /** A 64-bit fingerprint (FNV-1a) of the kind and the name's letters and digits, whatever their case. */
        private fun key(type: String, title: String): Long {
            var hash = -0x340d631b7bdddcdbL
            fun take(c: Char) {
                hash = (hash xor c.code.toLong()) * 0x100000001b3L
            }
            type.forEach(::take)
            take('|')
            for (c in title.lowercase()) if (c.isLetterOrDigit()) take(c)
            return hash
        }
    }
}

/** One episode as TMDB describes it. */
data class TmdbEpisode(
    val number: Int,
    val name: String?,
    val overview: String?,
    val still: String?,
    val runtimeMinutes: Int?,
    val airDate: String?,
    val rating: Double?,
)
