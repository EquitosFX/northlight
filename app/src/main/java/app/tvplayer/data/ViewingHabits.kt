package app.tvplayer.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.time.Instant
import java.time.ZoneId

/**
 * Which live channels are watched at which times of the week, learnt as they're watched (a mark for
 * every 10 minutes on a channel, against the hour and day). Home uses it for "Usually on around now".
 * Kept on this box in its own small settings file; it never leaves the box except to the viewer's own
 * other boxes (Settings › Sync).
 */
object ViewingHabits {
    private const val FILE = "viewing_habits"
    private const val HOURS = 7 * 24
    private const val MAX_CHANNELS = 300

    private val counts = HashMap<String, IntArray>()
    private val changes = MutableStateFlow(0)
    /** Bumps whenever something is learnt, so Home can look again. */
    val changed: StateFlow<Int> = changes
    @Volatile private var app: Context? = null
    private var loaded = false

    /** Nothing is read yet: hundreds of channels take a slow box a while, and the first screen can do without. */
    @Synchronized
    fun init(context: Context) {
        app = context.applicationContext
        counts.clear()
        loaded = false
    }

    /** Reads what's been learnt, if that hasn't been done. Everything here does so first; sooner is better. */
    @Synchronized
    fun ensureLoaded() {
        if (loaded) return
        val context = app ?: return
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).all.forEach { (key, value) ->
            decode(value as? String)?.let { counts[key] = it }
        }
        loaded = true
    }

    private fun decode(text: String?): IntArray? {
        val parts = text?.split(',') ?: return null
        if (parts.size != HOURS) return null
        return IntArray(HOURS) { parts[it].toIntOrNull() ?: 0 }
    }

    private fun slot(at: Long, zone: ZoneId = ZoneId.systemDefault()): Int {
        val time = Instant.ofEpochMilli(at).atZone(zone)
        return (time.dayOfWeek.value - 1) * 24 + time.hour
    }

    /** A mark for [channelKey] at [at] (call every 10 minutes it's watched). */
    @Synchronized
    fun record(channelKey: String, at: Long = System.currentTimeMillis()) {
        ensureLoaded()
        val row = counts.getOrPut(channelKey) { IntArray(HOURS) }
        row[slot(at)]++
        // Kept to the channels watched most.
        if (counts.size > MAX_CHANNELS) {
            counts.minByOrNull { it.value.sum() }?.key?.takeIf { it != channelKey }?.let { counts.remove(it) }
        }
        app?.getSharedPreferences(FILE, Context.MODE_PRIVATE)?.edit()?.apply {
            putString(channelKey, row.joinToString(","))
            if (counts.size >= MAX_CHANNELS) {
                // Drops any written for channels no longer kept.
                app?.getSharedPreferences(FILE, Context.MODE_PRIVATE)?.all?.keys?.filter { it !in counts }?.forEach { remove(it) }
            }
        }?.apply()
        changes.value++
    }

    /**
     * The channels usually watched around [at], best first: the same hour on the same day counts most,
     * then the same hour on other days, then the hours either side. Only channels watched at this sort of
     * time more than once are offered.
     */
    @Synchronized
    fun around(at: Long = System.currentTimeMillis(), limit: Int = 8): List<String> {
        ensureLoaded()
        return scores(counts, slot(at)).take(limit)
    }

    internal fun scores(table: Map<String, IntArray>, now: Int): List<String> {
        val hour = now % 24
        val day = now / 24
        return table.mapNotNull { (key, row) ->
            var score = 0.0
            for (d in 0 until 7) {
                for (offset in -1..1) {
                    val h = hour + offset
                    // Hours either side wrap into the neighbouring day.
                    val index = Math.floorMod(d * 24 + h, HOURS)
                    val weight = (if (d == day) 3.0 else 1.0) * (if (offset == 0) 1.0 else 0.4)
                    score += row[index] * weight
                }
            }
            if (score >= 4.0) key to score else null
        }.sortedByDescending { it.second }.map { it.first }
    }

    /** Everything learnt, for copying to the viewer's other boxes: channel key to 168 hourly marks. */
    @Synchronized
    fun export(): Map<String, String> {
        ensureLoaded()
        return counts.mapValues { it.value.joinToString(",") }
    }

    /** Takes in another box's marks: each hour keeps the larger count, so nothing is counted twice. */
    @Synchronized
    fun merge(other: Map<String, String>) {
        ensureLoaded()
        var any = false
        val editor = app?.getSharedPreferences(FILE, Context.MODE_PRIVATE)?.edit()
        for ((key, text) in other) {
            val theirs = decode(text) ?: continue
            val mine = counts.getOrPut(key) { IntArray(HOURS) }
            var changed = false
            for (i in 0 until HOURS) if (theirs[i] > mine[i]) {
                mine[i] = theirs[i]
                changed = true
            }
            if (changed) {
                editor?.putString(key, mine.joinToString(","))
                any = true
            }
        }
        editor?.apply()
        if (any) changes.value++
    }
}
