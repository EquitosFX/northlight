package app.tvplayer.ui.components

import android.os.SystemClock
import coil.intercept.Interceptor
import coil.memory.MemoryCache
import coil.request.ImageResult
import kotlinx.coroutines.delay

/**
 * Holding Down through hundreds of posters asked for every one of them as it went by, though most had gone
 * before they could show (the speed test on a Chromecast: 149 asked for, 25 ever unpacked). A picture that
 * isn't ready to show at once now waits until its tile has stopped moving; one that's gone by then is never
 * asked for, leaving the box and the connection free for the ones the viewer lands on.
 */
object NotWhileFlyingPast : Interceptor {
    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val request = chain.request
        if (Quiet.flyingPast() && request.context.let(coil.Coil::imageLoader).memoryCache?.get(MemoryCache.Key(request.data.toString())) == null) {
            val from = SystemClock.uptimeMillis()
            PictureStats.waited.incrementAndGet()
            // (Not for ever: at the end of a list, with the key still held, nothing's moving any more.)
            while (Quiet.flyingPast() && SystemClock.uptimeMillis() - from < MOST_MILLIS) delay(40)
            PictureStats.stayed.incrementAndGet()
        }
        return chain.proceed(request)
    }

    private const val MOST_MILLIS = 600L
}
