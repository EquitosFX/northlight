package app.tvplayer.player

import android.os.SystemClock
import okhttp3.Call
import okhttp3.Connection
import okhttp3.EventListener
import okhttp3.Protocol
import okhttp3.Request
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.Collections
import java.util.WeakHashMap

/**
 * Where the time goes while the provider answers a request: looking up its address, connecting
 * to its servers (new connections, not ones left waiting), the provider working out its answer,
 * and how many times it handed the request over to another server. Used by the speed test to see
 * why the first channel of a session is slower to start than the rest.
 */
object CallSteps : EventListener.Factory {
    class Steps {
        @Volatile var addressMillis = 0L
        @Volatile var connectMillis = 0L
        @Volatile var newConnections = 0
        @Volatile var answerMillis = 0L
        @Volatile var requests = 0

        /** "address 120 ms, connecting 300 ms (2 new connections), provider 1500 ms, handed over once". */
        fun describe(): String = listOf(
            "address $addressMillis ms",
            if (newConnections == 0) "connection already open" else "connecting $connectMillis ms ($newConnections new)",
            "provider working $answerMillis ms",
            when (val over = requests - 1) {
                0 -> "no hand-over"
                1 -> "handed over once"
                else -> "handed over $over times"
            },
        ).joinToString(", ")
    }

    private val steps = Collections.synchronizedMap(WeakHashMap<Call, Steps>())

    fun of(call: Call): Steps? = steps[call]

    override fun create(call: Call): EventListener {
        val found = Steps()
        steps[call] = found
        return object : EventListener() {
            private var addressAt = 0L
            private var connectAt = 0L
            private var sentAt = 0L

            /** Servers this request couldn't connect to. */
            private val unreachable = ArrayList<InetAddress>()

            override fun dnsStart(call: Call, domainName: String) {
                addressAt = SystemClock.uptimeMillis()
            }

            override fun dnsEnd(call: Call, domainName: String, inetAddressList: List<InetAddress>) {
                found.addressMillis += SystemClock.uptimeMillis() - addressAt
            }

            override fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) {
                connectAt = SystemClock.uptimeMillis()
            }

            override fun connectEnd(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy, protocol: Protocol?) {
                found.connectMillis += SystemClock.uptimeMillis() - connectAt
                found.newConnections++
                unreachable.clear()
            }

            override fun connectFailed(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy, protocol: Protocol?, ioe: java.io.IOException) {
                found.connectMillis += SystemClock.uptimeMillis() - connectAt
                inetSocketAddress.address?.let(unreachable::add)
            }

            // Only once every address was tried and none answered (not when a box without IPv6, say, always
            // fails on the first), and not when it was stopped by hand.
            override fun callFailed(call: Call, ioe: java.io.IOException) {
                if (!call.isCanceled()) unreachable.forEach(ConnectAhead::forget)
            }

            override fun connectionAcquired(call: Call, connection: Connection) {
                found.requests++
            }

            override fun requestHeadersEnd(call: Call, request: Request) {
                sentAt = SystemClock.uptimeMillis()
            }

            override fun responseHeadersStart(call: Call) {
                if (sentAt > 0) found.answerMillis += SystemClock.uptimeMillis() - sentAt
                sentAt = 0
            }
        }
    }

    /** The steps of the latest channel start, and when they were noted (for the speed test). */
    @Volatile var latest: Pair<Long, String>? = null
}
