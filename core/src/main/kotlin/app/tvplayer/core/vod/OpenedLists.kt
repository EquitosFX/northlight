package app.tvplayer.core.vod

/**
 * The lists the sections open with, kept in memory so they're there at once when come back to. Lists of titles
 * are kept until together they hold more than [most]: then the ones not looked at for longest are let go (never
 * the newest, however long it is). They used to be kept for good, and a large library browsed for an evening
 * filled a Chromecast's memory.
 *
 * When a playlist changes ([at] with a new stamp) everything is read again, but a little of what was there is
 * still shown until it has been: what's always kept, short lists, and the long one looked at last.
 */
class OpenedLists<V : Any>(private val most: Int) {
    /** [titles] is how many the list holds, or null for one that's always kept. */
    private class Entry<V>(val value: V, val titles: Int?)

    private val lists = LinkedHashMap<String, Entry<V>>(64, 0.75f, true)
    private val old = HashMap<String, Entry<V>>()
    private var stamp = Long.MIN_VALUE
    private var held = 0

    /** The long list looked at last: most likely the one on screen. */
    private var last: String? = null

    /** Says which state of the playlists ([now]) lists are wanted for: ones from any other are out of date. */
    @Synchronized
    fun at(now: Long) {
        if (now == stamp) return
        stamp = now
        if (last in lists) old.entries.removeAll { it.value.isLong }
        for ((key, entry) in lists) if (!entry.isLong || key == last) old[key] = entry
        lists.clear()
        held = 0
    }

    /** Whether lists read when the playlists were at [then] are still good. */
    @Synchronized
    fun isAt(then: Long): Boolean = then == stamp

    /** The list under [key], if it's up to date. */
    @Synchronized
    fun fresh(key: String): V? = lists[key]?.also { looked(key, it) }?.value

    /** The same, or the one from before the playlists changed while there's no other. */
    @Synchronized
    fun known(key: String): V? = (lists[key] ?: old[key])?.also { looked(key, it) }?.value

    /** Keeps a list read when the playlists were at [then] (not if they've changed since). */
    @Synchronized
    fun put(then: Long, key: String, value: V, titles: Int?) {
        if (then != stamp) return
        lists.remove(key)?.let { held -= it.titles ?: 0 }
        // (One that's always kept may still be on screen as it was: its versions are looked up here.)
        if (titles != null) old.remove(key)
        val entry = Entry(value, titles)
        lists[key] = entry
        held += titles ?: 0
        looked(key, entry)
        val oldest = lists.entries.iterator()
        while (held > most && oldest.hasNext()) {
            val (name, one) = oldest.next()
            if (one.titles == null || name == key) continue
            held -= one.titles
            oldest.remove()
        }
    }

    /** Every list held, to look something up in (quickly: others wait meanwhile). */
    @Synchronized
    fun forEach(action: (V) -> Unit) {
        lists.values.forEach { action(it.value) }
        old.values.forEach { action(it.value) }
    }

    /** Lets go of all but what's always kept and the long list looked at last, which may be on screen. */
    @Synchronized
    fun giveBack() {
        old.clear()
        lists.entries.removeAll { (key, entry) -> entry.titles != null && key != last }
        held = lists.values.sumOf { it.titles ?: 0 }
    }

    private fun looked(key: String, entry: Entry<V>) {
        if (entry.isLong) last = key
    }

    private val Entry<V>.isLong: Boolean get() = titles != null && titles > SHORT

    private companion object {
        const val SHORT = 30
    }
}
