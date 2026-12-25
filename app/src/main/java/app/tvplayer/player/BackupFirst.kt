package app.tvplayer.player

import android.content.Context

/**
 * Films and episodes the backup player showed when the normal player couldn't: they go straight to it
 * next time, rather than sitting black first. Kept on this box, as a short code rather than the address.
 */
class BackupFirst(context: Context) {
    private val saved = context.getSharedPreferences("backup_first", Context.MODE_PRIVATE)

    private fun code(url: String): String =
        java.security.MessageDigest.getInstance("SHA-1").digest(url.toByteArray()).take(10).joinToString("") { "%02x".format(it) }

    fun has(url: String): Boolean = saved.contains(code(url))

    fun remember(url: String) {
        val edit = saved.edit().putLong(code(url), System.currentTimeMillis())
        // Kept to a sensible number: the oldest go first.
        val all = saved.all
        if (all.size >= MOST) all.entries.sortedBy { it.value as? Long ?: 0L }.take(all.size - MOST + 1).forEach { edit.remove(it.key) }
        edit.apply()
    }

    fun forget(url: String) = saved.edit().remove(code(url)).apply()

    private companion object {
        const val MOST = 500
    }
}
