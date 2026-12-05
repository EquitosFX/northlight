package app.tvplayer.data

import android.content.Context

/**
 * Which series each episode played from a series page belongs to (episode address → series id),
 * kept on the device. Lets an episode resumed from Continue watching or Recents find its series
 * again, so playback carries on into the next episode and Recents can open the series page.
 */
class SeriesLinks(context: Context) {
    private val prefs = context.getSharedPreferences("episode_series", Context.MODE_PRIVATE)

    fun note(seriesId: Long, episodeUrls: List<String>) {
        if (episodeUrls.isEmpty()) return
        val edit = prefs.edit()
        // Kept small: a long-running series is noted once per play, and very old links are dropped.
        if (prefs.all.size > MAX) edit.clear()
        episodeUrls.forEach { edit.putLong(it, seriesId) }
        edit.apply()
    }

    fun seriesFor(episodeUrl: String): Long? = prefs.getLong(episodeUrl, -1L).takeIf { it >= 0 }

    private companion object {
        const val MAX = 20_000
    }
}
