package app.tvplayer.data

import android.content.Context
import android.os.SystemClock
import app.tvplayer.core.mylist.WatchItem
import app.tvplayer.core.vod.NewestEpisode
import app.tvplayer.ui.components.Quiet
import app.tvplayer.ui.components.attempt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Notices when series in My list gain episodes. Each check looks at how far a series' episodes
 * go and compares that with last time; one that goes further is flagged until its page is opened.
 */
class NewEpisodes(
    context: Context,
    private val channels: ChannelsRepository,
    private val playlists: PlaylistRepository,
) {
    private val prefs = context.getSharedPreferences("new_episodes", Context.MODE_PRIVATE)
    private val state = MutableStateFlow(prefs.getStringSet(FLAGGED, emptySet()).orEmpty().toSet())

    /** My list keys ("series|name") of series with episodes the viewer hasn't seen listed yet. */
    val flagged: StateFlow<Set<String>> = state.asStateFlow()

    /**
     * Checks the series in [watchlist] that haven't been for four hours (kept between openings); returns the
     * names of those that have gained episodes. Each waits for a quiet moment, with nothing being watched.
     */
    suspend fun check(watchlist: List<WatchItem>): List<String> {
        val found = ArrayList<String>()
        // (Not for ever: a box left on one channel still hears of them.)
        val until = SystemClock.uptimeMillis() + WAIT_AT_MOST_MILLIS
        for (item in watchlist) {
            if (item.kind != "series" || checkedLately(item.key)) continue
            Quiet.awaitNotWatching((until - SystemClock.uptimeMillis()).coerceAtLeast(0))
            Quiet.await()
            val looked = attempt { channels.findTitle(item.kind, item.name, item.url) }
            if (looked.isFailure) continue
            val row = looked.getOrNull()
            if (row == null) {
                // (Not in the playlists: finding that out goes through every title, so not again for a while either.)
                prefs.edit().putLong(CHECKED_AT + item.key, System.currentTimeMillis()).apply()
                continue
            }
            val episodes = (attempt { playlists.seriesDetails(row) }.getOrNull() ?: continue).episodes
            val newest = NewestEpisode.of(episodes.map { it.season to it.number })
            if (newest == null) {
                // The provider answered, but lists no episodes: looked at again in four hours like the rest.
                prefs.edit().putLong(CHECKED_AT + item.key, System.currentTimeMillis()).apply()
                continue
            }
            val before = NewestEpisode.decode(prefs.getString(NEWEST + item.key, null))
            // (Up to now only how many there were was kept: that's gone by this once.)
            val count = prefs.getInt(COUNT + item.key, -1)
            // The first look at a series is only a starting point.
            val more = if (before != null) newest > before else count in 0 until episodes.size
            prefs.edit()
                .putString(NEWEST + item.key, (before?.after(newest) ?: newest).encode())
                .putLong(CHECKED_AT + item.key, System.currentTimeMillis())
                .remove(COUNT + item.key)
                .apply()
            if (more && item.key !in state.value) {
                found += item.name
                flag(item.key, true)
            }
        }
        return found
    }

    private fun checkedLately(key: String): Boolean =
        System.currentTimeMillis() - prefs.getLong(CHECKED_AT + key, 0) in 0 until CHECK_EVERY_MILLIS

    /** The series' page has been opened, so its new episodes have been seen. */
    fun seen(key: String) {
        if (key in state.value) flag(key, false)
    }

    private fun flag(key: String, on: Boolean) {
        val set = if (on) state.value + key else state.value - key
        state.value = set
        prefs.edit().putStringSet(FLAGGED, set).apply()
    }

    companion object {
        private const val FLAGGED = "flagged"
        private const val COUNT = "count|"
        private const val NEWEST = "newest|"
        private const val CHECKED_AT = "checked_at|"
        private const val WAIT_AT_MOST_MILLIS = 3 * 3_600_000L
        const val CHECK_EVERY_MILLIS = 4 * 3_600_000L

        /** How often to ask [check] whether any series is due. (Nearly always none is, which costs nothing.) */
        const val LOOK_EVERY_MILLIS = 30 * 60_000L
    }
}
