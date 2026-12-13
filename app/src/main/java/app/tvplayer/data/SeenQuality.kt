package app.tvplayer.data

import android.content.Context

/**
 * The picture height each film, episode or channel copy was last seen playing at, by its address: so
 * the best copy is tried first whatever its name claims. Kept in its own small settings file.
 */
object SeenQuality {
    private const val FILE = "seen_quality"
    private const val MAX = 5_000

    fun record(context: Context, url: String, height: Int) {
        if (height <= 0) return
        val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        if (prefs.getInt(url, 0) == height) return
        val editor = prefs.edit()
        // Kept to a sensible size: when full, start again (it's relearnt as things play).
        if (prefs.all.size > MAX) editor.clear()
        editor.putInt(url, height).apply()
    }

    fun heightOf(context: Context, url: String?): Int? =
        url?.let { context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getInt(it, 0).takeIf { h -> h > 0 } }

    /** The app, for labels worked out away from a screen; set when Skyfall starts. */
    @Volatile var app: Context? = null

    fun heightOf(url: String?): Int? = app?.let { heightOf(it, url) }
}
