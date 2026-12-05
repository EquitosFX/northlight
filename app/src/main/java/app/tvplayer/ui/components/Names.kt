package app.tvplayer.ui.components

import app.tvplayer.core.vod.DisplayName
import app.tvplayer.core.vod.ShownName

/**
 * Film and series names as shown everywhere: "EN - Heart of the Beast (2026)" becomes "Heart of the Beast",
 * with "EN" kept as a tag for telling copies apart. Remembered, so a poster grid doesn't work them out
 * again on every frame.
 */
object Names {
    private val cache = object : LinkedHashMap<String, ShownName>(512, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ShownName>?) = size > 20_000
    }

    fun shown(raw: String): ShownName = synchronized(cache) { cache.getOrPut(raw) { DisplayName.of(raw) } }

    fun title(raw: String): String = shown(raw).title

    /** "EN - Dune (2021) · S1 E2" → "Dune · S1 E2": tidies the name before an episode or note. */
    fun withEpisode(raw: String): String {
        val split = raw.indexOf(" · ")
        return if (split < 0) title(raw) else title(raw.substring(0, split)) + raw.substring(split)
    }

    /** The tidy names that appear more than once in [raws]: those show their tags to tell them apart. */
    fun shared(raws: List<String>): Set<String> =
        raws.groupingBy { title(it).lowercase() }.eachCount().filterValues { it > 1 }.keys

    /** Each playlist's name by its id, for telling apart copies from different providers. */
    @Volatile var providers: Map<Long, String> = emptyMap()

    /** Titles in [rows] more than once → the playlists those copies come from. */
    fun sharedCopies(rows: List<app.tvplayer.data.db.VodRow>): Map<String, Set<Long>> =
        rows.groupBy { title(it.name).lowercase() }.filterValues { it.size > 1 }.mapValues { (_, copies) -> copies.map { it.playlistId }.toSet() }

    /**
     * What tells a copy apart from the others with the same name: its language and quality tags ("EN · 4K"),
     * and which provider it's from when the copies come from more than one ("EN · 4K · Provider B").
     */
    fun copyTags(row: app.tvplayer.data.db.VodRow, shared: Map<String, Set<Long>>): String? {
        val name = shown(row.name)
        val from = shared[name.title.lowercase()] ?: return null
        val provider = if (from.size > 1) providers[row.playlistId] else null
        return listOfNotNull(name.tagLine.takeIf { it.isNotEmpty() }, provider).joinToString(" · ").ifEmpty { null }
    }

    /** The tags to show under a name, when other copies share it ("EN · 4K"). */
    fun tagsIfShared(raw: String, shared: Set<String>): String? {
        val name = shown(raw)
        return name.tagLine.takeIf { it.isNotEmpty() && name.title.lowercase() in shared }
    }
}

/** TMDB's score, written the same everywhere. */
fun tmdbRating(rating: Double): String = "TMDB %.1f".format(rating)
