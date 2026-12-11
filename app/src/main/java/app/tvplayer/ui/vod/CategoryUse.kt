package app.tvplayer.ui.vod

import android.content.Context

/**
 * Which playlist categories are used most (a title opened from one, or its tile picked), fading over a
 * month, so "Browse by category" in the library leads with the ones the viewer actually goes to rather
 * than the playlist's long list in its own order. Kept in its own small settings file.
 */
object CategoryUse {
    private const val FILE = "category_use"
    private const val HALF_LIFE_DAYS = 30.0

    private fun key(kind: String, group: String?) = kind + "|" + (group ?: "\u0000")

    fun note(context: Context, kind: String, group: String?) {
        if (group == ChannelsRepositoryNames.TRENDING) return
        val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        val k = key(kind, group)
        val now = System.currentTimeMillis()
        prefs.edit()
            .putFloat(k, score(prefs.getFloat(k, 0f).toDouble(), prefs.getLong("$k@", now), now).toFloat() + 1f)
            .putLong("$k@", now)
            .apply()
    }

    /** Each used category's score now (higher is used more, and more lately). */
    fun scores(context: Context, kind: String): Map<String?, Double> {
        val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val prefix = "$kind|"
        return prefs.all.keys.filter { it.startsWith(prefix) && !it.endsWith("@") }.associate { k ->
            val group = k.removePrefix(prefix).takeIf { it != "\u0000" }
            group to score(prefs.getFloat(k, 0f).toDouble(), prefs.getLong("$k@", now), now)
        }
    }

    private fun score(value: Double, at: Long, now: Long) = value * Math.pow(0.5, (now - at) / 86_400_000.0 / HALF_LIFE_DAYS)
}

/** The library's own category names, kept here so [CategoryUse] doesn't count the Trending list. */
internal object ChannelsRepositoryNames {
    val TRENDING = app.tvplayer.ui.vod.TRENDING
}
