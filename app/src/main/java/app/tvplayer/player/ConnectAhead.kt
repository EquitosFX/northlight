package app.tvplayer.player

import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.HttpUrl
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

    /** Where each provider address last handed a stream over to ("provider.tv" → "http://edge3.provider.tv:8080"). */
    private val handsOver = ConcurrentHashMap<String, String>()
    private val warmedAt = ConcurrentHashMap<String, Long>()
    private val addresses = ConcurrentHashMap<String, Pair<Long, List<InetAddress>>>()

    /** The address of the last stream started, warmed again while browsing. */
    @Volatile private var lastUrl: String? = null

    /**
     * Kept between runs (just the provider's server address and where it hands over to, never the
     * rest of the stream address), so the first channel after opening Skyfall is warmed too. Measured:
     * the first channel waited 1–2 s for the provider while later ones waited 0.3–0.6 s.
     */
    @Volatile private var saved: android.content.SharedPreferences? = null

    /** Picks up what was kept last time; called once when Skyfall starts. */
    fun load(context: android.content.Context) {
        val prefs = context.getSharedPreferences("connect_ahead", android.content.Context.MODE_PRIVATE)
        saved = prefs
        if (lastUrl == null) lastUrl = prefs.getString(KEY_SERVER, null)
        prefs.getString(KEY_HAND_OVERS, null)?.lines()?.forEach { line ->
            val (from, to) = line.split('\t').takeIf { it.size == 2 } ?: return@forEach
            handsOver.putIfAbsent(from, to)
        }
    }

    private fun keep(url: String) {
        val prefs = saved ?: return
        val server = url.toHttpUrlOrNull()?.newBuilder()?.encodedPath("/")?.query(null)?.username("")?.password("")?.build()?.toString() ?: return
        prefs.edit()
            .putString(KEY_SERVER, server)
            .putString(KEY_HAND_OVERS, handsOver.entries.take(20).joinToString("\n") { it.key + "\t" + it.value })
            .apply()
    }

    /** Looks addresses up once and keeps them for ten minutes (the box would otherwise ask again each time). */
    val dns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            addresses[hostname]?.let { (at, found) -> if (SystemClock.uptimeMillis() - at < ADDRESS_MILLIS) return found }
            val found = Dns.SYSTEM.lookup(hostname)
            addresses[hostname] = SystemClock.uptimeMillis() to found
            return found
        }
    }

    /** A server at [address] couldn't be connected to: looked up afresh next time, as the provider may have moved. */
    fun forget(address: InetAddress) {
        addresses.entries.removeIf { address in it.value.second }
    }

    /** The network has gone and come back: addresses are looked up afresh, and connections left from before let go of. */
    suspend fun networkChanged(client: OkHttpClient) {
        addresses.clear()
        warmedAt.clear()
        // (Closing one can wait on the network, so not on the screen's own thread.)
        withContext(Dispatchers.IO) { runCatching { client.connectionPool.evictAll() } }
    }

    /** Notes where a provider hands streams over to, from its redirects. */
    val noteHandOvers = Interceptor { chain ->
        val response = chain.proceed(chain.request())
        if (response.isRedirect) {
            response.header("Location")?.let { chain.request().url.resolve(it) }?.let { to ->
                val from = chain.request().url.host
                // (With its port: the other server is often on another one, and a connection to the wrong one is no use.)
                if (to.host != from) handsOver[from] = "${to.scheme}://${to.host}:${to.port}"
            }
        }
        response
    }

    /** A stream at [url] has started: remembered, and its servers warmed again a little later for the next channel. */
    fun started(url: String, client: OkHttpClient) {
        lastUrl = url
        // It took the connection left waiting: one is opened again, however lately that one was.
        url.toHttpUrlOrNull()?.let { serversOf(it) }?.forEach { warmedAt.remove("${it.host}:${it.port}") }
        scope.launch {
            keep(url)
            kotlinx.coroutines.delay(4_000)
            warm(url, client)
        }
    }

    /** About to choose a channel (browsing the guide or the channel banner): the last provider's servers warmed. */
    fun soon(client: OkHttpClient) {
        lastUrl?.let { warm(it, client) }
    }

    /** The app's web client, for warming from screens that only know an address. */
    @Volatile private var clientOf: (() -> OkHttpClient)? = null

    fun use(client: () -> OkHttpClient) {
        clientOf = client
    }

    /** A film or episode about to be played (its page is open): its servers warmed. */
    fun ready(url: String) {
        val client = clientOf ?: return
        scope.launch { runCatching { warm(url, client()) } }
    }

    /** The front page of the server a stream is asked for from, and of the one it's handed over to. */
    private fun serversOf(parsed: HttpUrl): List<HttpUrl> {
        val own = parsed.newBuilder().encodedPath("/").query(null).username("").password("").build()
        // (Kept by an earlier build as just a name: taken to be on the same port.)
        val other = handsOver[parsed.host]?.let { to -> if ("://" in to) to.toHttpUrlOrNull() else runCatching { own.newBuilder().host(to).build() }.getOrNull() }
        return listOfNotNull(own, other).distinct()
    }

    /** Warms the servers behind [url]: address looked up, and a connection opened and left waiting. */
    fun warm(url: String, client: OkHttpClient) {
        val parsed = url.toHttpUrlOrNull() ?: return
        for (root in serversOf(parsed)) {
            val host = "${root.host}:${root.port}"
            val now = SystemClock.uptimeMillis()
            val last = warmedAt[host] ?: 0L
            if (now - last < REWARM_MILLIS) continue
            warmedAt[host] = now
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
                }.onFailure {
                    // Nothing was left waiting: tried again before long, but not at every press while browsing.
                    warmedAt.replace(host, now, now - REWARM_MILLIS + 5_000)
                }
            }
        }
    }

    private const val ADDRESS_MILLIS = 10 * 60_000L
    private const val KEY_SERVER = "server"
    private const val KEY_HAND_OVERS = "hand_overs"

    /** A connection left waiting is closed by most servers within a minute or so; it's opened again after this. */
    private const val REWARM_MILLIS = 40_000L
}
