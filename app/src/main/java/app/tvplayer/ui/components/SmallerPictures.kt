package app.tvplayer.ui.components

import app.tvplayer.core.tmdb.TmdbUrls
import coil.intercept.Interceptor
import coil.request.ErrorResult
import coil.request.ImageResult
import coil.size.Dimension
import java.io.IOException

/**
 * Fetches TMDB pictures at the size they're shown rather than full size. Film posters in playlists
 * often point at TMDB originals (2,000+ pixels across) for a card a few hundred pixels wide; the
 * speed test showed those took nearly three times as long to unpack as series posters, which made
 * scrolling down the Films posters stutter. The smaller copy looks the same on screen. If the
 * smaller copy is missing or broken, the original address is used as before; not if TMDB couldn't be reached,
 * as it's the same server and would only be waited for twice.
 */
object SmallerPictures : Interceptor {
    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val request = chain.request
        val url = request.data as? String ?: return chain.proceed(request)
        if (!url.contains("image.tmdb.org")) return chain.proceed(request)
        PictureStats.fromTmdb.incrementAndGet()
        val width = (chain.size.width as? Dimension.Pixels)?.px ?: return chain.proceed(request)
        val height = (chain.size.height as? Dimension.Pixels)?.px ?: return chain.proceed(request)
        val smaller = TmdbUrls.smaller(url, width, height) ?: return chain.proceed(request)
        PictureStats.madeSmaller.incrementAndGet()
        val result = chain.proceed(request.newBuilder().data(smaller).build())
        if (result !is ErrorResult || result.throwable is IOException) return result
        if (FailedPictures.isUnreadable(result.throwable)) FailedPictures.throwAway(result)
        return chain.proceed(request)
    }
}
