package app.tvplayer.core.pictures

/**
 * Which pictures aren't worth asking for again just yet: addresses that turned out to be missing or not a
 * picture at all, and servers that have stopped answering. Kept in memory only, and never for long, so
 * whatever is put right comes back by itself. [now] is a clock in milliseconds that only goes forward.
 */
class PictureFailures(private val now: () -> Long) {
    private class Server(var failures: Int, var downUntil: Long)

    /** Address to when it may be asked for again; the ones not needed for longest go first. */
    private val addresses = object : LinkedHashMap<String, Long>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>) = size > MAX_ADDRESSES
    }
    private val servers = HashMap<String, Server>()

    /** The server said it has no such picture. */
    @Synchronized
    fun missing(url: String) {
        addresses[url] = now() + MISSING_MILLIS
    }

    /** Something came, but not a picture (an error page, say): a busy provider soon has the real one again. */
    @Synchronized
    fun unreadable(url: String) {
        addresses[url] = now() + UNREADABLE_MILLIS
    }

    /** The server of [url] couldn't be reached, or never finished answering. */
    @Synchronized
    fun noAnswer(url: String) {
        val server = servers.getOrPut(serverOf(url) ?: return) { Server(0, 0) }
        // (More that were already on their way when it was given up on say nothing new.)
        if (server.downUntil > now()) return
        server.failures++
        if (server.failures >= FAILURES) {
            server.downUntil = now() + DOWN_MILLIS
            // Tried again after that: one more failure is then enough.
            server.failures = FAILURES - 1
        }
    }

    /** The server of [url] answered, whatever it said. */
    @Synchronized
    fun answered(url: String) {
        if (servers.isNotEmpty()) servers.remove(serverOf(url) ?: return)
    }

    /** The network has come back: servers that weren't answering may well have been fine all along. */
    @Synchronized
    fun networkBack() = servers.clear()

    /** Whether asking for [url] now would only be waiting to fail. */
    @Synchronized
    fun knownBad(url: String): Boolean {
        val until = addresses[url]
        if (until != null) {
            if (until > now()) return true
            addresses.remove(url)
        }
        return serverDown(url)
    }

    @Synchronized
    fun serverDown(url: String): Boolean {
        if (servers.isEmpty()) return false
        return (servers[serverOf(url) ?: return false]?.downUntil ?: 0) > now()
    }

    companion object {
        private const val MAX_ADDRESSES = 2_000
        private const val FAILURES = 3
        private const val DOWN_MILLIS = 2 * 60_000L
        private const val MISSING_MILLIS = 60 * 60_000L
        private const val UNREADABLE_MILLIS = 10 * 60_000L

        /** "http://name:8080" of an address, however it's written; null if it isn't a web address. */
        internal fun serverOf(url: String): String? {
            val scheme = url.substringBefore("://", "").lowercase()
            val usual = when (scheme) {
                "http" -> ":80"
                "https" -> ":443"
                else -> return null
            }
            val start = scheme.length + 3
            val end = url.indexOfAny(charArrayOf('/', '?', '#', '\\'), start).let { if (it < 0) url.length else it }
            // (Without any name and password written before the server's own.)
            val name = url.substring(start, end).substringAfterLast('@').lowercase().removeSuffix(usual)
            return if (name.isEmpty()) null else "$scheme://$name"
        }
    }
}
