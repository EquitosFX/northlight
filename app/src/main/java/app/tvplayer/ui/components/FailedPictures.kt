package app.tvplayer.ui.components

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.SystemClock
import app.tvplayer.core.pictures.PictureFailures
import coil.annotation.ExperimentalCoilApi
import coil.decode.DataSource
import coil.intercept.Interceptor
import coil.network.HttpException
import coil.request.CachePolicy
import coil.request.ErrorResult
import coil.request.ImageRequest
import coil.request.ImageResult
import coil.request.SuccessResult
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Dispatcher
import okhttp3.OkHttpClient

/**
 * Pictures that can't be had. First in the picture loader's list, so it sees what became of each:
 *
 * - One that's missing, or on a server that has stopped answering, isn't asked for again for a while
 *   ([PictureFailures]), so TMDB's is looked up at once instead of after another 10 seconds' wait. It's still
 *   looked for in memory and on disk: a picture Skyfall already has is always shown.
 * - An error page a provider sent in place of a picture isn't kept as that picture for good.
 * - One that failed because the network was away is fetched once the network is back.
 */
object FailedPictures : Interceptor {
    private val failures = PictureFailures(SystemClock::elapsedRealtime)

    /** Whether there's a network. (Taken as there until [watch] has looked.) */
    private val online = MutableStateFlow(true)
    /** When the network last came back (long ago, to begin with). */
    @Volatile private var backAt = -JUST_BACK_MILLIS - 1
    private var watching = false

    /** Follows the network coming and going, for as long as Skyfall runs. */
    @Synchronized
    fun watch(context: Context) {
        if (watching) return
        watching = true
        val manager = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        runCatching {
            online.value = manager.activeNetwork != null
            manager.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    // (Said once on starting to listen too, when it had never been away.)
                    if (!online.value) backAt = SystemClock.elapsedRealtime()
                    failures.networkBack()
                    online.value = true
                }

                override fun onLost(network: Network) {
                    online.value = false
                }
            })
        }.onFailure {
            // Can't tell: pictures are then fetched, or not, as if there always were one.
            online.value = true
            Timing.note("Pictures", "can't follow the network: ${it.javaClass.simpleName}")
        }
    }

    /**
     * What pictures are fetched with: a connection of their own, so they never queue with streams, that gives up
     * sooner on a server that doesn't answer. A screenful already waiting its turn for one is let go with it.
     */
    fun client(): OkHttpClient = OkHttpClient.Builder()
        .addInterceptor { chain ->
            if (failures.serverDown(chain.request().url.toString())) throw ServerDown()
            chain.proceed(chain.request())
        }
        .dispatcher(Dispatcher().apply { maxRequestsPerHost = 8 })
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    private class ServerDown : IOException("This picture's server isn't answering")

    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val url = chain.request.data as? String
        if (url == null || !url.startsWith("http")) return chain.proceed(chain.request)
        val known = failures.knownBad(url)
        val result = load(chain, url, known)
        if (result !is ErrorResult || known || !networkAway(chain.request.context, result.throwable)) return result
        withTimeoutOrNull(MOST_WAIT_MILLIS) { online.first { it } } ?: return result
        // A moment for addresses and name lookups to work again.
        delay(SETTLE_MILLIS)
        return load(chain, url, failures.knownBad(url))
    }

    private suspend fun load(chain: Interceptor.Chain, url: String, known: Boolean): ImageResult {
        if (known) {
            // From memory or disk or not at all.
            return chain.proceed(chain.request.newBuilder().networkCachePolicy(CachePolicy.DISABLED).build())
        }
        val result = chain.proceed(chain.request)
        when (result) {
            is SuccessResult -> if (result.dataSource == DataSource.NETWORK) failures.answered(addressOf(result.request, url))
            is ErrorResult -> note(result, url)
        }
        return result
    }

    private suspend fun note(result: ErrorResult, url: String) {
        val error = result.throwable
        when {
            error is HttpException -> if (error.fromServer()) {
                failures.answered(addressOf(result.request, url))
                if (error.response.code == 404 || error.response.code == 410) failures.missing(url)
            }
            error is ServerDown -> Unit
            error is IOException ->
                // (Nothing is held against a server while the network is away or only just back.)
                if (online.value && SystemClock.elapsedRealtime() - backAt > JUST_BACK_MILLIS) failures.noAnswer(addressOf(result.request, url))
            isUnreadable(error) -> {
                failures.unreadable(url)
                throwAway(result)
            }
        }
    }

    /** Whether what came couldn't be read as a picture (Coil says so with this kind of error). */
    fun isUnreadable(error: Throwable): Boolean = error is IllegalStateException

    /** Takes what was kept on disk for a picture that couldn't be read off it again, so it isn't read for ever after. */
    @OptIn(ExperimentalCoilApi::class)
    suspend fun throwAway(result: ErrorResult) {
        val address = result.request.data as? String ?: return
        val request = result.request
        withContext(Dispatchers.IO) { coil.Coil.imageLoader(request.context).diskCache?.remove(request.diskCacheKey ?: address) }
    }

    /** The address really asked for in the end (a smaller copy's, say). */
    private fun addressOf(request: ImageRequest, url: String): String = request.data as? String ?: url

    /** Whether [error] is for want of a network. */
    private suspend fun networkAway(context: Context, error: Throwable): Boolean {
        if (error !is IOException && error !is HttpException) return false
        withContext(Dispatchers.IO) { watch(context) }
        // (Told there's no network, the loader doesn't ask at all, which comes back as an answer from nobody.)
        return if (error is HttpException) !error.fromServer() else !online.value
    }

    private fun HttpException.fromServer() = response.networkResponse != null

    private const val MOST_WAIT_MILLIS = 60_000L
    private const val SETTLE_MILLIS = 1_500L
    private const val JUST_BACK_MILLIS = 10_000L
}
