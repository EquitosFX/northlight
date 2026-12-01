package app.tvplayer.player

import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Gets the way to your provider ready before a channel is chosen, so starting it skips the slow first
 * steps: the server's address is looked up ahead (and kept for ten minutes), and a connection to it,
 * and to the server it hands streams over to, is opened and left waiting. Nothing is played or
 * downloaded, so it doesn't count as a stream on the account.
 */
object ConnectAhead {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Where each provider address last handed a stream over to ("provider.tv" → "edge3.provider.tv"). */
    private val handsOver = ConcurrentHashMap<String, String>()
    private val warmedAt = ConcurrentHashMap<String, Long>()
    private val addresses = ConcurrentHashMap<String, Pair<Long, List<InetAddress>>>()

    /** The address of the last stream started, warmed again while browsing. */
    @Volatile private var lastUrl: String? = null

    /** Looks addresses up once and keeps them for ten minutes (the box would otherwise ask again each time). */
    val dns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            addresses[hostname]?.let { (at, found) -> if (SystemClock.uptimeMillis() - at < ADDRESS_MILLIS) return found }
            val found = Dns.SYSTEM.lookup(hostname)
            addresses[hostname] = SystemClock.uptimeMillis() to found
            return found
        }
    }

    /** Notes where a provider hands streams over to, from its redirects. */
    val noteHandOvers = Interceptor { chain ->
        val response = chain.proceed(chain.request())
        if (response.isRedirect) {
            response.header("Location")?.let { chain.request().url.resolve(it) }?.host?.let { to ->
                val from = chain.request().url.host
                if (to != from) handsOver[from] = to
            }
        }
        response
    }

    /** A stream at [url] has started: remembered, and its servers warmed again a little later for the next channel. */
    fun started(url: String, client: OkHttpClient) {
        lastUrl = url
        scope.launch {
            kotlinx.coroutines.delay(4_000)
            warm(url, client)
        }
    }

    /** About to choose a channel (browsing the guide or the channel banner): the last provider's servers warmed. */
    fun soon(client: OkHttpClient) {
        lastUrl?.let { warm(it, client) }
    }

    /** Warms the servers behind [url]: address looked up, and a connection opened and left waiting. */
    fun warm(url: String, client: OkHttpClient) {
        val parsed = url.toHttpUrlOrNull() ?: return
        val hosts = listOfNotNull(parsed.host, handsOver[parsed.host]).distinct()
        for (host in hosts) {
            val now = SystemClock.uptimeMillis()
            val last = warmedAt[host] ?: 0L
            if (now - last < REWARM_MILLIS) continue
            warmedAt[host] = now
            val root = parsed.newBuilder().host(host).encodedPath("/").query(null).build()
            scope.launch {
                runCatching {
                    // A HEAD of the server's front page: tiny, and leaves the connection open for the stream.
                    client.newBuilder()
                        .followRedirects(false)
                        .callTimeout(4, TimeUnit.SECONDS)
                        .build()
                        .newCall(Request.Builder().url(root).head().build())
                        .execute()
                        .close()
                }
            }
        }
    }

    private const val ADDRESS_MILLIS = 10 * 60_000L

    /** A connection left waiting is closed by most servers within a minute or so; it's opened again after this. */
    private const val REWARM_MILLIS = 40_000L
}
