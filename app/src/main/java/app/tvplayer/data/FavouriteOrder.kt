package app.tvplayer.data

import android.content.Context
import app.tvplayer.core.live.LineupChannel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The viewer's own order for their favourite channels (Settings › TV guide › Arrange favourites), by
 * channel key. Kept in its own small settings file, so the saved favourites themselves are untouched.
 * With no order saved, favourites keep the playlist's channel order, as before.
 */
object FavouriteOrder {
    private const val FILE = "favourite_order"
    private const val KEY = "order"

    private val state = MutableStateFlow<List<String>>(emptyList())
    val order: StateFlow<List<String>> = state
    @Volatile private var app: Context? = null

    fun init(context: Context) {
        app = context.applicationContext
        state.value = context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(KEY, null)
            ?.split('\n')?.filter { it.isNotBlank() }.orEmpty()
    }

    fun save(keys: List<String>) {
        state.value = keys
        app?.getSharedPreferences(FILE, Context.MODE_PRIVATE)?.edit()?.putString(KEY, keys.joinToString("\n"))?.apply()
    }

    fun reset() = save(emptyList())

    /**
     * [favourites] (in the playlist's order) put in the viewer's order. Ones never arranged (added
     * since) go at the end, in the playlist's order. A channel matches by its key or any of its other
     * providers' keys.
     */
    fun sort(favourites: List<LineupChannel>, keys: List<String> = state.value): List<LineupChannel> {
        if (keys.isEmpty() || favourites.size < 2) return favourites
        val position = HashMap<String, Int>(keys.size * 2)
        keys.forEachIndexed { i, k -> position.putIfAbsent(k, i) }
        fun rank(c: LineupChannel): Int =
            position[c.key] ?: c.aliases.firstNotNullOfOrNull { position[it] } ?: Int.MAX_VALUE
        // Stable: unarranged ones keep the playlist's order among themselves.
        return favourites.sortedBy(::rank)
    }
}
