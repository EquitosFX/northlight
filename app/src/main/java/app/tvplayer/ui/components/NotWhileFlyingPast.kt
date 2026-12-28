package app.tvplayer.ui.components

import android.os.SystemClock
import coil.intercept.Interceptor
import coil.memory.MemoryCache
import coil.request.ImageRequest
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
        if (Quiet.flyingPast() && !inMemory(request)) {
            val from = SystemClock.uptimeMillis()
            PictureStats.waited.incrementAndGet()
            // (Not for ever: at the end of a list, with the key still held, nothing's moving any more.)
            while (Quiet.flyingPast() && SystemClock.uptimeMillis() - from < MOST_MILLIS) delay(40)
            PictureStats.stayed.incrementAndGet()
        }
        return chain.proceed(request)
    }

    /** (Provider posters are remembered under a name of their own: see [PosterCopies].) */
    private fun inMemory(request: ImageRequest): Boolean =
        coil.Coil.imageLoader(request.context).memoryCache?.get(request.memoryCacheKey ?: MemoryCache.Key(request.data.toString())) != null

    private const val MOST_MILLIS = 600L
}
