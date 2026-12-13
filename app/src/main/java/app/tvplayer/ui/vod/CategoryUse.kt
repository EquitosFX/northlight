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

/**
 * Which label the categories are narrowed to ("EN", "UK", "4K"…), per section, or null for all of them.
 * Recently added, Trending and categories without a label always stay.
 */
object CategoryFilter {
    private const val FILE = "category_filter"

    fun get(context: Context, kind: String): String? =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(kind, null)

    fun set(context: Context, kind: String, label: String?) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().apply {
            if (label == null) remove(kind) else putString(kind, label)
        }.apply()
    }

    fun <T> keep(groups: List<T>, label: String?, name: (T) -> String?): List<T> {
        if (label == null) return groups
        return groups.filter { group ->
            val prefix = app.tvplayer.core.vod.CategoryPrefix.of(name(group))
            prefix == null || prefix == label
        }
    }
}

/** Categories hidden by holding OK on them, per section, until shown again. */
object CategoryHidden {
    private const val FILE = "category_hidden"

    private fun key(group: String?) = group ?: "\u0000"

    fun get(context: Context, kind: String): Set<String?> =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getStringSet(kind, emptySet()).orEmpty()
            .map { if (it == "\u0000") null else it }.toSet()

    fun hide(context: Context, kind: String, group: String?) {
        val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        prefs.edit().putStringSet(kind, prefs.getStringSet(kind, emptySet()).orEmpty() + key(group)).apply()
    }

    fun showAll(context: Context, kind: String) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().remove(kind).apply()
    }
}
