package app.tvplayer.ui.home

import app.tvplayer.data.db.HistoryEntity
import app.tvplayer.data.db.MetadataEntity
import app.tvplayer.data.db.ProgressEntity
import app.tvplayer.data.db.VodRow
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * Home as it was last time: shown the moment Skyfall opens, while the real thing is read from the database
 * and the channel list (a second or more on a small TV box, with rows appearing one after another), which
 * then quietly takes its place. Kept in the app's own private storage, like the database it comes from.
 */
class LastHome(
    /** The day it was kept, for the rows that are about today. */
    val day: String,
    /** There are films or series in the playlists. */
    val hasTitles: Boolean,
    val progress: List<ProgressEntity>,
    val history: List<HistoryEntity>,
    /** The film or episode leading Home (its address), and its details. */
    val heroFor: String?,
    val hero: MetadataEntity?,
    val recent: List<Tile>,
    /** The channels row is the viewer's favourites. */
    val favourites: Boolean,
    val channels: List<Tile>,
    val usual: List<Tile>,
    val myList: List<Tile>,
    val airing: List<Tile>,
    val christmas: List<Tile>,
    val suggestions: List<HomeRail>,
    /** When it was kept (to the half hour), for the row about this time of day. */
    val at: Long = System.currentTimeMillis().let { it - it % (30 * 60_000L) },
) {
    fun write(): String = JSONObject().apply {
        put("v", VERSION)
        put("day", day)
        put("at", at)
        put("hasTitles", hasTitles)
        put("progress", list(progress) { p ->
            JSONObject().put("url", p.url).put("title", p.title).putOpt("poster", p.poster).putOpt("ua", p.userAgent).putOpt("ref", p.referrer)
                .put("pos", p.positionMs).put("len", p.durationMs).put("at", p.updatedAt)
        })
        put("history", list(history) { h ->
            JSONObject().put("key", h.key).put("name", h.name).putOpt("logo", h.logo).put("number", h.number)
                .put("playlist", h.playlistId).putOpt("guide", h.guideId).put("at", h.watchedAt)
        })
        putOpt("heroFor", heroFor)
        hero?.let { m ->
            put("hero", JSONObject().put("key", m.cacheKey).put("at", m.fetchedAt).putOpt("tmdb", m.tmdbId).putOpt("title", m.title).putOpt("year", m.year)
                .putOpt("overview", m.overview).putOpt("poster", m.poster).putOpt("backdrop", m.backdrop).putOpt("rating", m.rating)
                .putOpt("minutes", m.runtimeMinutes).put("genres", m.genres).put("people", m.people).putOpt("seasons", m.seasons))
        }
        put("recent", list(recent, ::tile))
        put("favourites", favourites)
        put("channels", list(channels, ::tile))
        put("usual", list(usual, ::tile))
        put("myList", list(myList, ::tile))
        put("airing", list(airing, ::tile))
        put("christmas", list(christmas, ::tile))
        put("suggestions", list(suggestions) { rail -> JSONObject().put("title", rail.title).put("id", rail.id).put("tiles", list(rail.tiles, ::tile)) })
    }.toString()

    companion object {
        private const val VERSION = 1

        /** Null when there's nothing kept, or it can't be read (it's only a head start: Home fills in as before). */
        fun read(file: File, now: Long = System.currentTimeMillis()): LastHome? = runCatching {
            if (!file.exists()) return null
            val o = JSONObject(file.readText())
            if (o.optInt("v") != VERSION) return null
            fun tiles(name: String) = o.getJSONArray(name).all { tile(it, now) }
            LastHome(
                day = o.getString("day"),
                hasTitles = o.getBoolean("hasTitles"),
                progress = o.getJSONArray("progress").all { p ->
                    ProgressEntity(p.getString("url"), p.getString("title"), p.text("poster"), p.text("ua"), p.text("ref"), p.getLong("pos"), p.getLong("len"), p.getLong("at"))
                },
                history = o.getJSONArray("history").all { h ->
                    HistoryEntity(h.getString("key"), h.getString("name"), h.text("logo"), h.getInt("number"), h.getLong("playlist"), h.text("guide"), h.getLong("at"))
                },
                heroFor = o.text("heroFor"),
                hero = o.optJSONObject("hero")?.let { m ->
                    MetadataEntity(
                        cacheKey = m.getString("key"), found = true, fetchedAt = m.getLong("at"), tmdbId = m.number("tmdb"), title = m.text("title"),
                        year = m.number("year")?.toInt(), overview = m.text("overview"), poster = m.text("poster"), backdrop = m.text("backdrop"),
                        rating = if (m.has("rating")) m.getDouble("rating") else null, runtimeMinutes = m.number("minutes")?.toInt(),
                        genres = m.optString("genres"), people = m.optString("people"), seasons = m.number("seasons")?.toInt(),
                    )
                },
                recent = tiles("recent"),
                favourites = o.getBoolean("favourites"),
                channels = tiles("channels"),
                // "Usually on around now" is about the time of day: last night's isn't shown the next morning.
                usual = if (sameTimeOfDay(o.number("at"), now)) tiles("usual") else emptyList(),
                myList = tiles("myList"),
                airing = tiles("airing"),
                christmas = tiles("christmas"),
                at = o.number("at") ?: 0L,
                suggestions = o.getJSONArray("suggestions").all { r ->
                    val title = r.getString("title")
                    // (Kept by a build before rows had an id: the title was it.)
                    HomeRail(title, r.getJSONArray("tiles").all { tile(it, now) }, id = r.text("id") ?: title)
                },
            )
        }.getOrNull()

        /** Whether [then] was within two hours of the time of day it is [now] (or isn't known, in a file kept by an older build). */
        internal fun sameTimeOfDay(then: Long?, now: Long): Boolean {
            if (then == null) return true
            val day = 24 * 3_600_000L
            val apart = Math.floorMod(now - then, day)
            return minOf(apart, day - apart) <= 2 * 3_600_000L
        }

        private fun tile(t: Tile): JSONObject = JSONObject().put("title", t.title).put("caption", t.caption).put("color", t.color).putOpt("badge", t.badge)
            .putOpt("key", t.channelKey).putOpt("logo", t.logo).putOpt("list", t.list).putOpt("until", t.until)
            .putOpt("open", t.open?.let { r ->
                JSONObject().put("id", r.id).put("playlist", r.playlistId).put("kind", r.kind).put("name", r.name).put("variant", r.variantKey)
                    .putOpt("logo", r.logo).put("url", r.url).putOpt("remote", r.remoteId).putOpt("ua", r.userAgent).putOpt("ref", r.referrer)
            })

        private fun tile(o: JSONObject, now: Long): Tile {
            val until = o.number("until")
            return Tile(
                title = o.getString("title"),
                // What was on then may not be now: left blank until it's known, rather than wrong.
                caption = if (until != null && until <= now) "" else o.getString("caption"),
                color = o.getLong("color"),
                badge = o.text("badge"),
                channelKey = o.text("key"),
                logo = o.text("logo"),
                list = o.text("list"),
                until = until,
                open = o.optJSONObject("open")?.let { r ->
                    VodRow(
                        id = r.getLong("id"), playlistId = r.getLong("playlist"), kind = r.getString("kind"), name = r.getString("name"), variantKey = r.getString("variant"),
                        logo = r.text("logo"), url = r.getString("url"), remoteId = r.number("remote"), userAgent = r.text("ua"), referrer = r.text("ref"),
                    )
                },
            )
        }

        private fun <T> list(items: List<T>, write: (T) -> JSONObject) = JSONArray().also { all -> items.forEach { all.put(write(it)) } }
        private fun <T> JSONArray.all(read: (JSONObject) -> T): List<T> = List(length()) { read(getJSONObject(it)) }
        private fun JSONObject.text(name: String): String? = if (isNull(name)) null else getString(name)
        private fun JSONObject.number(name: String): Long? = if (isNull(name)) null else getLong(name)
    }
}
