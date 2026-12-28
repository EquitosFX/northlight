package app.tvplayer.ui.components

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import androidx.test.core.app.ApplicationProvider
import app.tvplayer.data.ViewingHabits
import coil.Coil
import coil.decode.DataSource
import coil.intercept.Interceptor
import coil.memory.MemoryCache
import coil.network.HttpException
import coil.request.CachePolicy
import coil.request.ErrorResult
import coil.request.ImageRequest
import coil.request.ImageResult
import coil.request.SuccessResult
import coil.size.Size
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What Skyfall asks its picture loader for: the names pictures are remembered under, and the ones not worth asking for. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PictureLoadingTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    /** Stands in for the rest of the loader: notes what's asked of it and answers with [answer]. */
    private class Rest(
        override val request: ImageRequest,
        val asked: MutableList<ImageRequest> = ArrayList(),
        val answer: (ImageRequest) -> ImageResult,
    ) : Interceptor.Chain {
        override val size = Size(200, 300)
        override fun withRequest(request: ImageRequest): Interceptor.Chain = Rest(request, asked, answer)
        override fun withSize(size: Size): Interceptor.Chain = this
        override suspend fun proceed(request: ImageRequest): ImageResult {
            asked += request
            return answer(request)
        }
    }

    private fun picture(url: String) = ImageRequest.Builder(context).data(url).build()

    private fun shown(request: ImageRequest) =
        SuccessResult(BitmapDrawable(context.resources, Bitmap.createBitmap(200, 300, Bitmap.Config.ARGB_8888)), request, DataSource.DISK)

    private fun fails(url: String, error: Throwable): Rest = Rest(picture(url)) { ErrorResult(null, it, error) }

    private fun notFound(url: String): HttpException {
        val answer = Response.Builder().request(Request.Builder().url(url).build()).protocol(Protocol.HTTP_1_1).code(404).message("Not found").build()
        return HttpException(answer.newBuilder().networkResponse(answer).build())
    }

    @Test fun aPosterHasOneNameInMemoryWithItsSize() = runBlocking {
        val url = "http://posters.invalid/one.jpg"
        val key = MemoryCache.Key("$url@200x300")
        val rest = Rest(picture(url)) { shown(it) }
        PosterCopies.intercept(rest)
        assertEquals(listOf(key), rest.asked.map { it.memoryCacheKey })
        assertEquals(listOf<Any>(url), rest.asked.map { it.data })
    }

    @Test fun aCopySavedBeforeIsStillFoundAndSharesTheName() = runBlocking {
        val url = "http://posters.invalid/two.jpg"
        val name = MessageDigest.getInstance("SHA-1").digest("$url@200x300".toByteArray()).joinToString("") { "%02x".format(it) } + ".jpg"
        val copy = java.io.File(context.cacheDir, "poster-copies").apply { mkdirs() }.resolve(name).apply { writeText("x") }
        PosterCopies.init(context.cacheDir)
        val rest = Rest(picture(url)) { shown(it) }
        PosterCopies.intercept(rest)
        assertEquals(listOf<Any>(copy), rest.asked.map { it.data })
        assertEquals(MemoryCache.Key("$url@200x300"), rest.asked.single().memoryCacheKey)
        // In memory: asked for by its name, without going to the copy.
        Coil.imageLoader(context).memoryCache!![MemoryCache.Key("$url@200x300")] = MemoryCache.Value(Bitmap.createBitmap(200, 300, Bitmap.Config.ARGB_8888))
        PosterCopies.intercept(rest)
        assertEquals(url, rest.asked.last().data)
    }

    @Test fun aMissingPictureIsOnlyLookedForHereNextTime() = runBlocking {
        val url = "http://missing.invalid/one.jpg"
        val rest = fails(url, notFound(url))
        FailedPictures.intercept(rest)
        assertEquals(CachePolicy.ENABLED, rest.asked.last().networkCachePolicy)
        FailedPictures.intercept(rest)
        assertEquals(CachePolicy.DISABLED, rest.asked.last().networkCachePolicy)
        // One that's here after all is shown.
        val here = Rest(picture(url)) { shown(it) }
        assertTrue(FailedPictures.intercept(here) is SuccessResult)
    }

    @Test fun aServerThatDoesntAnswerIsLeftAlone() = runBlocking {
        repeat(3) { FailedPictures.intercept(fails("http://silent.invalid/$it.jpg", IOException("timeout"))) }
        val rest = fails("http://silent.invalid/other.jpg", IOException("timeout"))
        FailedPictures.intercept(rest)
        assertEquals(CachePolicy.DISABLED, rest.asked.single().networkCachePolicy)
    }

    @Test fun tmdbOutOfReachIsntWaitedForTwice() = runBlocking {
        val url = "https://image.tmdb.org/t/p/original/a.jpg"
        val away = fails(url, IOException("timeout"))
        SmallerPictures.intercept(away)
        assertEquals(1, away.asked.size)
        val missing = fails(url, notFound(url))
        SmallerPictures.intercept(missing)
        assertEquals(url, missing.asked.last().data)
        assertEquals(2, missing.asked.size)
    }

    @Test fun habitsAreReadWhenFirstWanted() {
        val marks = IntArray(7 * 24) { 5 }.joinToString(",")
        context.getSharedPreferences("viewing_habits", Context.MODE_PRIVATE).edit().putString("one", marks).commit()
        ViewingHabits.init(context)
        // A mark made before they've been read adds to them rather than starting again.
        ViewingHabits.record("one")
        assertEquals(7 * 24 * 5 + 1, ViewingHabits.export().getValue("one").split(',').sumOf { it.toInt() })
        assertEquals(listOf("one"), ViewingHabits.around())
    }
}
