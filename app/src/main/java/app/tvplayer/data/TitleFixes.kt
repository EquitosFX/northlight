package app.tvplayer.data

import android.content.Context
import app.tvplayer.core.channels.ChannelVariants
import app.tvplayer.core.vod.TitleFix
import app.tvplayer.core.vod.VodVersions
import app.tvplayer.data.db.AppDatabase
import app.tvplayer.data.db.VodRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Copies the provider lists under the wrong film's name, put right by the viewer ("Wrong film?" on a film's
 * page). Each goes by its right name from then on, in the playlist as it's stored now and every time it's
 * refreshed. Kept in its own small settings file ([TitleFix.key] to the right name).
 */
class TitleFixes(context: Context, private val db: AppDatabase) {
    private val prefs = context.getSharedPreferences("title_fixes", Context.MODE_PRIVATE)
    private val lock = Mutex()

    private val kept = MutableStateFlow(prefs.all.mapNotNull { (key, name) -> (name as? String)?.let { key to it } }.toMap())
    val all: StateFlow<Map<String, String>> = kept

    /** The names that have corrections: looked at first, so a refresh of a large playlist is no slower for them. */
    @Volatile private var names: Set<String> = originals(kept.value)

    /** Told after names in the playlists have changed. */
    @Volatile var onChange: () -> Unit = {}

    /** Part of what the library's saved lists are good for: nothing when there are no corrections. */
    val stamp: String get() = kept.value.let { if (it.isEmpty()) "" else "|" + it.hashCode() }

    /** The right name of a copy the provider calls [name], or null when it hasn't been corrected. */
    fun rightName(kind: String, url: String, name: String): String? =
        if (name !in names) null else kept.value[TitleFix.key(kind, url, name)]

    /** [row] under its right name (it may have been read before that was given). */
    fun now(row: VodRow): VodRow = rightName(row.kind, row.url, row.name)?.let { row.renamed(it) } ?: row

    /** What the provider calls [row], when that's been corrected. */
    fun providersName(row: VodRow): String? {
        val prefix = TitleFix.prefix(row.kind, row.url)
        return kept.value.entries.firstOrNull { it.value == row.name && it.key.startsWith(prefix) }?.key?.removePrefix(prefix)
    }

    /** Gives [row] its right name, or ([name] null) the provider's own back. Returns it as it is now. */
    suspend fun set(row: VodRow, name: String?): VodRow {
        val original = providersName(row) ?: row.name
        val key = TitleFix.key(row.kind, row.url, original)
        change { if (name == null || name == original) it - key else it + (key to name) }
        return row.renamed(name ?: original)
    }

    /** Its name and picture on TMDB, for where it's already part-watched (Continue watching). */
    suspend fun picture(row: VodRow, title: String, poster: String?) = withContext(Dispatchers.IO) {
        db.progress().getAll(listOf(row.url)).forEach { db.progress().save(it.copy(title = title, poster = poster ?: it.poster)) }
    }

    /** Takes in the corrections of another box or a backup, in place of the ones here. */
    suspend fun replaceAll(wanted: Map<String, String>) = change { wanted }

    private suspend fun change(how: (Map<String, String>) -> Map<String, String>) = withContext(Dispatchers.IO) {
        lock.withLock {
            val before = kept.value
            val after = how(before)
            if (after == before) return@withLock
            prefs.edit().clear().apply { after.forEach { (key, name) -> putString(key, name) } }.commit()
            names = originals(after)
            kept.value = after
            for (key in before.keys + after.keys) {
                val original = key.split('|', limit = 3).getOrNull(2) ?: continue
                val from = before[key] ?: original
                val to = after[key] ?: original
                if (from != to) rename(key.substringBefore('|'), key.removeSuffix(original), from, to)
            }
            onChange()
        }
    }

    private suspend fun rename(kind: String, prefix: String, from: String, to: String) {
        val rows = db.channels().vodByKey(kind, ChannelVariants.keyOf(from), from).filter { TitleFix.prefix(it.kind, it.url) == prefix }
        if (rows.isEmpty()) return
        db.channels().rename(rows.map { it.id }, to, ChannelVariants.keyOf(to))
        // The lists already read are out of date, as after a refresh.
        db.playlists().touch(rows.map { it.playlistId }.distinct())
        // Part-watched: Continue watching has the right name (and no longer the other film's picture).
        for (place in db.progress().getAll(rows.map { it.url })) {
            db.progress().save(place.copy(title = VodVersions.title(to), poster = null))
        }
    }

    private fun VodRow.renamed(to: String) = copy(name = to, variantKey = ChannelVariants.keyOf(to))

    private fun originals(of: Map<String, String>): Set<String> = of.keys.mapNotNullTo(HashSet()) { it.split('|', limit = 3).getOrNull(2) }
}
