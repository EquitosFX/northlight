package app.tvplayer.player

import android.content.Context
import app.tvplayer.core.live.CopyFailure

/**
 * Copies of channels that wouldn't start while another copy of the same channel did: they're tried last
 * for a while, rather than holding the channel up every time. Kept on this box, by a code rather than the address.
 */
class FailedCopies(context: Context) {
    private val saved = context.getSharedPreferences("failed_copies", Context.MODE_PRIVATE)

    private fun code(url: String) = url.hashCode().toString(16) + url.length.toString(16)

    fun has(url: String): Boolean {
        val left = saved.getLong(code(url), 0L) - System.currentTimeMillis()
        // (Never longer than it could have been kept for, if the box's clock has been put back.)
        return left in 1..GONE_MILLIS
    }

    fun remember(failed: Map<String, CopyFailure>) {
        if (failed.isEmpty()) return
        val now = System.currentTimeMillis()
        val edit = saved.edit()
        saved.all.forEach { (key, until) -> if ((until as? Long ?: 0L) < now) edit.remove(key) }
        // One the provider doesn't have is left alone for longer than one that was only busy or slow to answer.
        failed.forEach { (url, how) -> edit.putLong(code(url), now + if (how == CopyFailure.GONE) GONE_MILLIS else BUSY_MILLIS) }
        edit.apply()
    }

    /** It plays after all. */
    fun forget(url: String) {
        if (saved.contains(code(url))) saved.edit().remove(code(url)).apply()
    }

    private companion object {
        const val GONE_MILLIS = 6 * 3_600_000L
        const val BUSY_MILLIS = 30 * 60_000L
    }
}
