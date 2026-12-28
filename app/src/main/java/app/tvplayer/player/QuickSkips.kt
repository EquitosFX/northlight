package app.tvplayer.player

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.source.MediaPeriod
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SampleStream
import androidx.media3.exoplayer.source.WrappingMediaSource
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.upstream.Allocator
import androidx.media3.exoplayer.upstream.DefaultAllocator
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException

/*
 * What makes moving about in a film quick: a skip back within the last few seconds plays from memory, a
 * skip lands on a whole picture rather than having the box work through every picture before it, and the
 * provider's hand-over to another server is remembered rather than asked for again at every skip.
 */

/** How much is loaded ahead ([DefaultLoadControl]), and how much of what's just been played is kept behind. */
@OptIn(UnstableApi::class)
class Loads(
    private val memory: DefaultAllocator,
    private val targetBytes: Int,
    minMs: Int,
    private val maxMs: Int,
    startMs: Int,
    restartMs: Int,
    /** Loaded before a film (or a skip in one) plays; null for the same as a channel. */
    private val filmStartMs: Int?,
) : DefaultLoadControl(
    memory, minMs, maxMs, startMs, restartMs, targetBytes, /* prioritizeTimeOverSizeThresholds= */ false,
    (KEEP_MOST_US / 1_000).toInt(), /* retainBackBufferFromKeyframe= */ true,
) {
    /** A film or episode (rather than live TV or catch-up) is what's playing. */
    @Volatile var film = false

    @Volatile private var aheadUs = 0L
    @Volatile private var keptUs = 0L

    /**
     * A film is kept topped up. Left alone, loading stops once there's enough and waits until only the
     * least is left (15 of 50 seconds), so a drop in the Wi-Fi just then had little to ride it out on.
     * The most that's loaded, and the memory for it, are the same as before.
     */
    override fun shouldContinueLoading(parameters: LoadControl.Parameters): Boolean {
        aheadUs = parameters.bufferedDurationUs
        // (Always asked, as it keeps count for itself.)
        val more = super.shouldContinueLoading(parameters)
        return more || (film && parameters.bufferedDurationUs < maxMs * 1_000L && memory.totalBytesAllocated < targetBytes)
    }

    override fun shouldStartPlayback(parameters: LoadControl.Parameters): Boolean {
        val soon = filmStartMs
        if (film && soon != null && !parameters.rebuffering && parameters.bufferedDurationUs >= soon * 1_000L * parameters.playbackSpeed) return true
        return super.shouldStartPlayback(parameters)
    }

    /**
     * How much of what's been played to keep: as much as [KEEP_MOST_US], but never more than a share of
     * the memory there is, so a heavy 4K film keeps its room to load ahead.
     */
    fun keepUs(): Long {
        if (!film) return 0L
        return share(memory.totalBytesAllocated.toLong(), aheadUs + keptUs, targetBytes.toLong()).also { keptUs = it }
    }

    companion object {
        /** The most that's kept behind: enough for a 10-second skip back (or two) to be instant. */
        const val KEEP_MOST_US = 24_000_000L

        /** Of the memory for video, what may be spent on what's already been played. */
        private const val KEEP_SHARE = 0.3

        internal fun share(bytes: Long, spanUs: Long, targetBytes: Long): Long {
            if (bytes <= 0 || spanUs < 1_000_000L) return 4_000_000L
            val bytesPerUs = bytes.toDouble() / spanUs
            return (targetBytes * KEEP_SHARE / bytesPerUs).toLong().coerceIn(0L, KEEP_MOST_US)
        }
    }
}

/**
 * [source], keeping only as much of what's been played as [loads] says there's room for, and landing on a
 * whole picture: carrying on from part-way starts at the one just before, and a skip goes to one close by.
 */
@OptIn(UnstableApi::class)
class KeepsRecent(source: MediaSource, private val loads: Loads) : WrappingMediaSource(source) {
    override fun createPeriod(id: MediaSource.MediaPeriodId, allocator: Allocator, startPositionUs: Long): MediaPeriod =
        RecentPeriod(super.createPeriod(id, allocator, startPositionUs), loads.film, loads::keepUs)

    override fun releasePeriod(mediaPeriod: MediaPeriod) = super.releasePeriod((mediaPeriod as RecentPeriod).inner)
}

@OptIn(UnstableApi::class)
internal class RecentPeriod(val inner: MediaPeriod, private val film: Boolean, private val keepUs: () -> Long) : MediaPeriod by inner, MediaPeriod.Callback {
    private var callback: MediaPeriod.Callback? = null
    private var starting = true

    override fun prepare(callback: MediaPeriod.Callback, positionUs: Long) {
        this.callback = callback
        inner.prepare(this, positionUs)
    }

    override fun onPrepared(mediaPeriod: MediaPeriod) {
        callback?.onPrepared(this)
    }

    override fun onContinueLoadingRequested(source: MediaPeriod) {
        callback?.onContinueLoadingRequested(this)
    }

    // The film's layout is known by now, and nothing of it has been asked for yet: it can start on a whole
    // picture, rather than the box working through every picture from there to the exact place, unseen.
    override fun selectTracks(
        selections: Array<ExoTrackSelection?>,
        mayRetainStreamFlags: BooleanArray,
        streams: Array<SampleStream?>,
        streamResetFlags: BooleanArray,
        positionUs: Long,
    ): Long {
        val at = if (film && starting && positionUs > 0) {
            inner.getAdjustedSeekPositionUs(positionUs, SeekParameters.PREVIOUS_SYNC).takeIf { positionUs - it in 0..RESUME_BACK_US } ?: positionUs
        } else positionUs
        starting = false
        return inner.selectTracks(selections, mayRetainStreamFlags, streams, streamResetFlags, at)
    }

    /** The nearest whole picture within [seekParameters]' reach; with none there, exactly [positionUs] (the player's own way goes to the edge of the reach). */
    override fun getAdjustedSeekPositionUs(positionUs: Long, seekParameters: SeekParameters): Long {
        if (seekParameters.toleranceBeforeUs == 0L && seekParameters.toleranceAfterUs == 0L) return positionUs
        val reach = positionUs - seekParameters.toleranceBeforeUs..positionUs + seekParameters.toleranceAfterUs
        return listOf(SeekParameters.PREVIOUS_SYNC, SeekParameters.NEXT_SYNC)
            .map { inner.getAdjustedSeekPositionUs(positionUs, it) }
            .filter { it in reach }
            .minByOrNull { kotlin.math.abs(it - positionUs) } ?: positionUs
    }

    override fun discardBuffer(positionUs: Long, toKeyframe: Boolean) {
        // (Not to a keyframe: the player is out of room and wants everything behind let go.)
        if (!toKeyframe) return inner.discardBuffer(positionUs, false)
        // The player asks for everything before KEEP_MOST_US ago to go; often it's more than that.
        val keep = keepUs()
        inner.discardBuffer(positionUs + Loads.KEEP_MOST_US - keep, keep > 0)
    }

    private companion object {
        /** Carrying on starts at most this much earlier than where it was left. */
        const val RESUME_BACK_US = 12_000_000L
    }
}

/**
 * Goes straight to the server a provider handed a film over to. Most answer a film's address with "it's
 * over there" (a redirect), and the player asked again from the start for every skip, waiting for the same
 * answer each time. If the other server won't take it (a one-time address), the film's own address is used
 * as before, from then on. If it only couldn't be reached, that's so just this once.
 */
@OptIn(UnstableApi::class)
class StraightThere(private val base: DataSource.Factory) : DataSource.Factory {
    @Volatile private var from: Uri? = null
    @Volatile private var to: Uri? = null
    @Volatile private var refused = false

    override fun createDataSource(): DataSource = Source(base.createDataSource())

    private inner class Source(private val inner: DataSource) : DataSource {
        override fun open(dataSpec: DataSpec): Long {
            val direct = to?.takeIf { !refused && dataSpec.uri == from }
            if (direct != null) {
                try {
                    return inner.open(dataSpec.withUri(direct))
                } catch (e: IOException) {
                    runCatching { inner.close() }
                    // (Stopped because of another skip: nothing to try again.)
                    if (generateSequence<Throwable>(e) { it.cause }.any { it is InterruptedIOException && it !is SocketTimeoutException }) throw e
                    if (e is HttpDataSource.InvalidResponseCodeException) refused = true
                }
            }
            val length = inner.open(dataSpec)
            val answeredBy = inner.uri
            if (!refused && answeredBy != null && answeredBy != dataSpec.uri) {
                to = answeredBy
                from = dataSpec.uri
            }
            return length
        }

        override fun addTransferListener(transferListener: TransferListener) = inner.addTransferListener(transferListener)
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = inner.read(buffer, offset, length)
        override fun getUri(): Uri? = inner.uri
        override fun getResponseHeaders(): Map<String, List<String>> = inner.responseHeaders
        override fun close() = inner.close()
    }
}

/** Where skips land: on a whole picture close by, if there is one, which shows at once. */
@OptIn(UnstableApi::class)
object Landing {
    /** 10 or 30 seconds: within a second or two of it. */
    val SHORT = SeekParameters(1_000_000L, 2_500_000L)

    /** A minute or more, or a place along the timeline. */
    val LONG = SeekParameters(3_000_000L, 4_000_000L)

    fun of(distanceMs: Long): SeekParameters = if (kotlin.math.abs(distanceMs) >= 45_000L) LONG else SHORT
}
