package app.tvplayer.ui.components

import android.os.SystemClock
import coil.EventListener
import coil.decode.DataSource
import coil.decode.DecodeResult
import coil.decode.Decoder
import coil.fetch.FetchResult
import coil.fetch.Fetcher
import coil.fetch.SourceResult
import coil.request.ImageRequest
import coil.request.Options
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Counts the pictures Skyfall loads (posters, logos) and how long each took to unpack, for the speed
 * test: whether scrolling stutters because of the pictures themselves (big files from the provider)
 * rather than anything on screen.
 */
object PictureStats : EventListener {
    val unpacked = AtomicInteger()
    val downloaded = AtomicInteger()
    val unpackMillis = AtomicLong()
    val longest = AtomicLong()

    /** Posters whose own picture was missing or broken, so TMDB's was looked up instead. */
    val lookedUp = AtomicInteger()

    /** Pictures hosted by TMDB, and how many of those were fetched at a smaller size (see SmallerPictures). */
    val fromTmdb = AtomicInteger()
    val madeSmaller = AtomicInteger()

    /** Provider pictures shown from Skyfall's own small copy (see PosterCopies). */
    val fromCopies = AtomicInteger()

    /** Pictures held back while tiles flew past, and how many of those were still there to show afterwards. */
    val waited = AtomicInteger()
    val stayed = AtomicInteger()

    private val started: MutableMap<ImageRequest, Long> = Collections.synchronizedMap(IdentityHashMap())

    fun reset() {
        unpacked.set(0)
        downloaded.set(0)
        unpackMillis.set(0)
        longest.set(0)
        lookedUp.set(0)
        fromTmdb.set(0)
        madeSmaller.set(0)
        fromCopies.set(0)
        waited.set(0)
        stayed.set(0)
    }

    /** "18 pictures (12 downloaded), 41 ms each to unpack on average, longest 160 ms; 3 looked up on TMDB". */
    fun summary(): String {
        val count = unpacked.get()
        if (count == 0) return "no new pictures" + lookups()
        return "$count pictures (${downloaded.get()} downloaded), ${unpackMillis.get() / count} ms each to unpack on average, " +
            "longest ${longest.get()} ms" + lookups()
    }

    private fun lookups(): String =
        lookedUp.get().takeIf { it > 0 }?.let { "; $it looked up on TMDB" }.orEmpty() +
            (if (fromTmdb.get() > 0) "; ${fromTmdb.get()} TMDB pictures, ${madeSmaller.get()} fetched smaller" else "; none hosted by TMDB") +
            (fromCopies.get().takeIf { it > 0 }?.let { "; $it from small copies" } ?: "") +
            ((waited.get() - stayed.get()).takeIf { it > 0 }?.let { "; $it flew past and weren't fetched" } ?: "")

    override fun fetchEnd(request: ImageRequest, fetcher: Fetcher, options: Options, result: FetchResult?) {
        if ((result as? SourceResult)?.dataSource == DataSource.NETWORK) downloaded.incrementAndGet()
    }

    override fun decodeStart(request: ImageRequest, decoder: Decoder, options: Options) {
        started[request] = SystemClock.uptimeMillis()
    }

    override fun decodeEnd(request: ImageRequest, decoder: Decoder, options: Options, result: DecodeResult?) {
        val from = started.remove(request) ?: return
        val took = SystemClock.uptimeMillis() - from
        unpacked.incrementAndGet()
        unpackMillis.addAndGet(took)
        longest.accumulateAndGet(took) { a, b -> maxOf(a, b) }
    }
}
