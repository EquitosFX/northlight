package app.tvplayer.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** A film or series the viewer has played, for suggesting more like it. */
data class WatchedTitle(val name: String, val isSeries: Boolean)

/**
 * The films and series played recently, newest first, kept on the device. Episodes are stored
 * under their show's name, so a binge counts once.
 */
class WatchedTitles(context: Context) {
    private val prefs = context.getSharedPreferences("watched_titles", Context.MODE_PRIVATE)
    private val state = MutableStateFlow(read())

    val recent: StateFlow<List<WatchedTitle>> = state.asStateFlow()

    /** Records a play, given the title as the player shows it ("Low Tide" or "Harbour Lights · S1 E3 · Cold Case"). */
    fun record(playerTitle: String, url: String? = null) {
        val isSeries = EPISODE.containsMatchIn(playerTitle)
        val name = if (isSeries) playerTitle.substringBefore(" · ").trim() else playerTitle.trim()
        if (name.isEmpty()) return
        // The episode last played, so the series page can offer to resume it or play the next one.
        if (isSeries && url != null) {
            prefs.edit().putString(LAST_EPISODE + name.lowercase(), url).putLong(LAST_EPISODE_AT + name.lowercase(), System.currentTimeMillis()).apply()
        }
        val entry = WatchedTitle(name, isSeries)
        val list = (listOf(entry) + state.value.filterNot { it.name.equals(name, ignoreCase = true) && it.isSeries == isSeries })
            .take(MAX)
        if (list == state.value) return
        state.value = list
        prefs.edit().putString(KEY, list.joinToString("\n") { (if (it.isSeries) "S" else "F") + "\t" + it.name.replace('\n', ' ') }).apply()
    }

    /** What's been watched to the end, the longest ago first. (Kept as a set until now, which forgot the order: those come first, as they are.) */
    private var finishedOrder: List<String> = prefs.getString(FINISHED_ORDER, null)?.lines()?.filter { it.isNotEmpty() }
        ?: prefs.getStringSet(FINISHED, emptySet()).orEmpty().toList()

    private val finishedState = MutableStateFlow(finishedOrder.toSet())

    /** Films and episodes watched to the end (or marked as watched), by address: for the ticks on posters. */
    val finishedUrls: StateFlow<Set<String>> = finishedState.asStateFlow()

    /** Notes that the film or episode at [url] was watched to the end. */
    fun finished(url: String) = mark(url, true)

    /** Ticks a film or episode as watched, or takes the tick off. */
    @Synchronized
    fun mark(url: String, watched: Boolean) {
        val others = finishedOrder - url
        // (Past the most that are kept, the ones watched longest ago go.)
        finishedOrder = if (watched) others.takeLast(MAX_FINISHED - 1) + url else others
        finishedState.value = finishedOrder.toSet()
        prefs.edit().putString(FINISHED_ORDER, finishedOrder.joinToString("\n")).remove(FINISHED).apply()
    }

    fun isFinished(url: String): Boolean = url in finishedState.value

    /**
     * Adds time actually spent watching a film or series (from the player, as it plays), so suggestions
     * lean towards what's really watched, not just what was opened.
     */
    fun addWatchTime(playerTitle: String, millis: Long) {
        if (millis <= 0) return
        val isSeries = EPISODE.containsMatchIn(playerTitle)
        val name = (if (isSeries) playerTitle.substringBefore(" · ") else playerTitle).trim()
        if (name.isEmpty()) return
        val key = timeKey(name, isSeries)
        prefs.edit().putLong(key, prefs.getLong(key, 0) + millis).putLong(LAST_AT + key, System.currentTimeMillis()).apply()
    }

    /** Minutes watched of [title], and when it was last watched (0 if never timed). */
    fun watchTime(title: WatchedTitle): Pair<Long, Long> {
        val key = timeKey(title.name, title.isSeries)
        return prefs.getLong(key, 0) / 60_000 to prefs.getLong(LAST_AT + key, 0)
    }

    /**
     * The watched titles, best first for suggestions: by time spent watching, fading over a fortnight, so a
     * series binged this week leads over a film abandoned after ten minutes. Titles from before watch time
     * was kept count as a short watch at their place in the recent list.
     */
    fun ranked(): List<WatchedTitle> {
        val now = System.currentTimeMillis()
        return state.value.withIndex().map { (index, title) -> title to weight(title, now, daysIfNeverTimed = index * 2.0) }
            .sortedByDescending { it.second }.map { it.first }
    }

    /**
     * How much [title] counts for suggestions: the minutes spent watching it, halving every fortnight since. One
     * never timed (from before watch time was kept) counts as ten; one closed again within the minute, as next to
     * nothing.
     */
    fun weight(title: WatchedTitle, now: Long = System.currentTimeMillis(), daysIfNeverTimed: Double = 14.0): Double {
        val key = timeKey(title.name, title.isSeries)
        val at = prefs.getLong(LAST_AT + key, 0)
        if (at <= 0) return 10.0 * Math.pow(0.5, daysIfNeverTimed / 14.0)
        return prefs.getLong(key, 0) / 60_000.0 * Math.pow(0.5, (now - at) / 86_400_000.0 / 14.0)
    }

    private fun timeKey(name: String, isSeries: Boolean) = TIME + (if (isSeries) "S|" else "F|") + name.trim().lowercase()

    /** The address of the episode of [show] played last, if any. */
    fun lastEpisode(show: String): String? = prefs.getString(LAST_EPISODE + show.trim().lowercase(), null)

    /** When that was (0 if it was before Skyfall noted the time). */
    fun lastEpisodeAt(show: String): Long = prefs.getLong(LAST_EPISODE_AT + show.trim().lowercase(), 0)

    private fun read(): List<WatchedTitle> =
        prefs.getString(KEY, null).orEmpty().lines().mapNotNull { line ->
            val parts = line.split('\t', limit = 2)
            if (parts.size != 2 || parts[1].isBlank()) null else WatchedTitle(parts[1], parts[0] == "S")
        }

    private companion object {
        const val KEY = "titles"
        const val LAST_EPISODE = "last_episode|"
        const val LAST_EPISODE_AT = "last_at|"
        const val TIME = "time|"
        const val LAST_AT = "at|"
        const val FINISHED = "finished"
        const val FINISHED_ORDER = "finished_order"
        const val MAX_FINISHED = 2_000
        const val MAX = 30
        val EPISODE = Regex(""" · S\d+ ?E\d+""")
    }
}
