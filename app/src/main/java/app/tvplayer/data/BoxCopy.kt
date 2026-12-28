package app.tvplayer.data

import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Setting up a new box from one that's already set up. The old box, with Settings › Backup and restore
 * open, offers its backup at an address that ends in a six-letter code (or its sync code); the new one looks
 * for it on the home network and asks with the code, so nobody types a playlist's details again.
 */
class BoxCopy(private val http: OkHttpClient) {
    class NotFound(message: String) : Exception(message)

    /** The other box's backup, or [NotFound] saying what to check. */
    suspend fun fetch(typed: String): String = withContext(Dispatchers.IO) {
        val code = clean(typed) ?: throw NotFound("The code is six letters and numbers, at the end of the address on the other box.")
        val boxes = around()
        if (boxes.isEmpty()) {
            throw NotFound("No other box found. On the one that's set up, open Settings › Backup and restore and leave it there. Both need the same Wi-Fi.")
        }
        for (host in boxes) {
            val text = runCatching {
                http.newCall(Request.Builder().url("http://$host:$PORT/$code/skyfall-backup.json").build()).execute().use { answer ->
                    if (answer.isSuccessful) answer.body?.string() else null
                }
            }.getOrNull()
            if (text != null) return@withContext text
        }
        throw NotFound("Found another box, but that isn't its code. Use the one beside \"This box's code\" on its screen, further down the page.")
    }

    /** Every address on this network with a box offering its backup. */
    private suspend fun around(): List<String> = coroutineScope {
        val mine = NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .firstOrNull { it.isSiteLocalAddress }?.hostAddress ?: return@coroutineScope emptyList()
        val start = mine.substringBeforeLast('.')
        val few = Semaphore(48)
        (1..254).map { "$start.$it" }.filter { it != mine }.map { host ->
            async(Dispatchers.IO) {
                few.withPermit {
                    host.takeIf { runCatching { Socket().use { s -> s.connect(InetSocketAddress(host, PORT), 700) } }.isSuccess }
                }
            }
        }.awaitAll().filterNotNull()
    }

    companion object {
        /** Where a box offers its backup ([BackupServer]). */
        const val PORT = 8686

        /** A code as typed ("ABC 123"), or null when it can't be one. */
        fun clean(typed: String): String? =
            typed.lowercase().filter { it.isLetterOrDigit() }.takeIf { it.length == 6 }
    }
}
