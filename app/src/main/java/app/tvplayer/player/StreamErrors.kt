package app.tvplayer.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo

/**
 * Which errors the player tries again by itself. Left alone it asks again three times whatever went wrong,
 * even for a film or recording the provider has just said isn't there, and the app's own retries multiply
 * that: the next copy waited up to a minute. Everything else (a dropped connection, a busy server, "one
 * connection at a time" answers such as 401, 403, 429 and 5xx) is still tried again as before.
 *
 * Use one per source: `DefaultMediaSourceFactory(...).setLoadErrorHandlingPolicy(StreamErrors.Film())` for a
 * film or episode, [Catchup] for a past programme. Live TV keeps the player's own.
 */
@OptIn(UnstableApi::class)
object StreamErrors {

    /** Films and episodes: one that isn't there isn't asked for again. */
    open class Film : DefaultLoadErrorHandlingPolicy() {
        override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorInfo): Long =
            // (One missing piece of a stream sent in pieces isn't the whole thing missing: those say which track they're from.)
            if (loadErrorInfo.mediaLoadData.trackFormat == null && isMissing(loadErrorInfo.exception)) C.TIME_UNSET
            else super.getRetryDelayMsFor(loadErrorInfo)
    }

    /**
     * Past programmes. As [Film], and one whose size the provider didn't give isn't picked up again by the
     * player after a drop: it would start from the beginning of the request (it takes it for live TV), where
     * the app asks again from the minute reached. The error comes out once what's loaded has played.
     */
    class Catchup : Film() {
        /**
         * Whether the provider said how big this recording is, from [QuickCatchup]'s `onSized`; null until its
         * first bytes arrive. Kept here, for this request alone, so the last programme's answer is never used.
         */
        @Volatile var sized: Boolean? = null

        override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorInfo): Long =
            if (sized == false) C.TIME_UNSET else super.getRetryDelayMsFor(loadErrorInfo)
    }

    /** The provider said it isn't there (404 or 410): the next copy can be tried at once. */
    fun isMissing(error: Throwable): Boolean = generateSequence(error) { it.cause }
        .filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()?.responseCode in MISSING

    /**
     * What arrived isn't video the player knows. Usually the file's own fault, but a provider that's busy
     * can also answer with a page of text (or nothing) as if all were well, so one more try is worthwhile.
     */
    fun isUnreadable(error: PlaybackException): Boolean = error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED

    private val MISSING = setOf(404, 410)
}
