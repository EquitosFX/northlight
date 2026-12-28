package app.tvplayer.player

import android.os.SystemClock
import app.tvplayer.core.live.CopyFailure
import app.tvplayer.core.live.NextStep
import app.tvplayer.core.live.Reconnect
import app.tvplayer.core.live.RecordingRoom
import app.tvplayer.core.live.Retry
import app.tvplayer.core.live.SegmentStore
import app.tvplayer.core.live.TsSegmenter
import java.io.BufferedOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request

/** Keeps the recording's slices and playlist as files in [dir]. */
private class FileSegmentStore(private val dir: File, private val onPlaylist: () -> Unit) : SegmentStore {
    override fun open(sequence: Long): OutputStream =
        BufferedOutputStream(File(dir, segmentName(sequence)).outputStream(), 64 * 1024)

    override fun delete(sequence: Long) {
        File(dir, segmentName(sequence)).delete()
    }

    override fun writePlaylist(text: String) {
        // Written to the side then swapped in, so the player never reads half a playlist.
        val temp = File(dir, "index.tmp")
        temp.writeText(text)
        temp.renameTo(File(dir, PLAYLIST))
        onPlaylist()
    }

    companion object {
        const val PLAYLIST = "index.m3u8"
    }
}

/**
 * Records the live channel being watched into a rolling set of files, which the player plays as a
 * local live stream. That's what lets live TV be paused, rewound and fast-forwarded, then caught up.
 * Only one connection to the provider is used, so it works with single-connection accounts.
 */
class TimeshiftSession(
    /** (See [clientFrom]: it doesn't wait a whole minute for a provider that has stopped sending.) */
    private val http: OkHttpClient,
    private val url: String,
    private val userAgent: String,
    private val referrer: String?,
    root: File,
    windowSeconds: Double,
    /** The most it may keep (see [roomIn]). */
    maxBytes: Long,
    private val scope: CoroutineScope,
    /** The channel has another copy to go to if this one won't start or stops. */
    private val anotherCopy: Boolean,
    /** Whether the viewer has paused or is well behind live, so there's time to wait for the stream to come back. */
    private val canWait: suspend () -> Boolean,
    /** Called when the stream can't be reached any more, after reconnecting has been tried, or can't be written down. */
    private val onFailed: (TimeshiftSession) -> Unit,
) {
    val dir: File = File(root, "s${System.nanoTime()}").apply { mkdirs() }
    val playlist: File = File(dir, FileSegmentStore.PLAYLIST)

    /** Completes once a few seconds are recorded, so playback starts with room to spare and never runs dry. */
    val ready = CompletableDeferred<Unit>()

    private val segmenter: TsSegmenter = TsSegmenter(
        FileSegmentStore(dir) { if (!ready.isCompleted && segmenter.recordedSeconds >= READY_SECONDS) ready.complete(Unit) },
        windowSeconds = windowSeconds,
        maxBytes = maxBytes,
    )

    /** The provider has sent something of the stream. */
    @Volatile var gotBytes = false
        private set

    /** The recording is over: the stream was given up on, or couldn't be written down ([cannotWrite]). */
    @Volatile var ended = false
        private set
    @Volatile var cannotWrite = false
        private set

    /** How it last went wrong, with the provider's answer if it gave one, and whether it couldn't be reached at all. */
    @Volatile var failure: CopyFailure? = null
        private set
    @Volatile var code: Int? = null
        private set
    @Volatile var unreachable = false
        private set

    /** The box couldn't even find the provider's address: more likely its own network than this copy. */
    @Volatile var offline = false
        private set

    /** How many times running the stream has been lost. */
    @Volatile var failures = 0
        private set

    val recordedSeconds: Double get() = segmenter.recordedSeconds
    val everSeconds: Double get() = segmenter.everSeconds

    /** Seconds recorded since the stream was last picked up again. */
    val freshSeconds: Double get() = segmenter.everSeconds - everAtResume

    /** Whether the stream is coming in. */
    val flowing: Boolean get() = reading && SystemClock.uptimeMillis() - lastBytesAt < FLOWING_MILLIS

    @Volatile private var everAtResume = 0.0
    @Volatile private var lastBytesAt = 0L
    @Volatile private var reading = false
    @Volatile private var call: Call? = null
    @Volatile private var stopped = false
    private val wake = Channel<Unit>(Channel.CONFLATED)

    // (Last: it starts at once, and uses all of the above.)
    private val job: Job = scope.launch(Dispatchers.IO) {
        try {
            record()
        } finally {
            segmenter.abandon()
        }
    }

    /** A write that failed, told apart from the provider's connection failing. */
    private class CannotWrite(cause: IOException) : Exception(cause)

    private suspend fun CoroutineScope.record() {
        val buffer = ByteArray(64 * 1024)
        // Trying for longer than usual, because the viewer wasn't at the live point.
        var patient = false
        while (isActive && !stopped) {
            var received = 0L
            code = null
            unreachable = false
            offline = false
            failure = CopyFailure.DROPPED
            try {
                val request = Request.Builder().url(url).header("User-Agent", userAgent).apply {
                    referrer?.let { header("Referer", it) }
                }.build()
                val next = http.newCall(request)
                call = next
                // (Stopped just as this was made: [stop] had only the last one to cancel.)
                if (stopped) break
                val asked = SystemClock.uptimeMillis()
                next.execute().use { response ->
                    if (!response.isSuccessful) {
                        code = response.code
                        throw IOException("HTTP ${response.code}")
                    }
                    // How long the provider took to answer (address, connection and any hand-over to another server).
                    if (failures == 0 && !ready.isCompleted) {
                        app.tvplayer.ui.components.Timing.record("Channel start: connected", SystemClock.uptimeMillis() - asked)
                        CallSteps.of(next)?.let { CallSteps.latest = SystemClock.uptimeMillis() to it.describe() }
                    }
                    val body = response.body ?: throw IOException("Empty stream")
                    val input = body.byteStream()
                    while (isActive && !stopped) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        lastBytesAt = SystemClock.uptimeMillis()
                        if (received == 0L) {
                            gotBytes = true
                            reading = true
                            // Under way: a stream that goes quiet now has stopped, and is picked up again sooner.
                            body.source().timeout().timeout(SILENT_SECONDS, TimeUnit.SECONDS)
                        }
                        try {
                            segmenter.feed(buffer, 0, n)
                        } catch (e: IOException) {
                            throw CannotWrite(e)
                        }
                        received += n
                        if (received > 1_000_000) failures = 0
                    }
                }
            } catch (e: IOException) {
                // Falls through to reconnect below.
                offline = e is UnknownHostException
                unreachable = offline || e is SocketTimeoutException || e is ConnectException || e is NoRouteToHostException
                failure = Retry.kindOf(code, silent = e is SocketTimeoutException)
            } catch (e: IllegalArgumentException) {
                // An address, or a name for this player, that can't be sent at all.
                failure = CopyFailure.BAD_ADDRESS
            } catch (e: CannotWrite) {
                cannotWrite = true
            } finally {
                reading = false
            }
            if (stopped || !isActive) break
            // The stream ended or dropped: reconnect, and tell the player the next slice is a fresh start.
            if (!cannotWrite) {
                try {
                    segmenter.discontinuity()
                } catch (e: IOException) {
                    cannotWrite = true
                }
            }
            if (cannotWrite) {
                giveUp()
                break
            }
            everAtResume = segmenter.everSeconds
            failures++
            val waiting = ready.isCompleted && canWait()
            // Come to the end of the recording while it was being waited for: the usual tries from here, not none.
            if (!waiting && patient) failures = 1
            val step = Retry.next(failure ?: CopyFailure.DROPPED, failures, started = ready.isCompleted, another = anotherCopy, canWait = waiting)
            if (step !is NextStep.AskAgain) {
                giveUp()
                break
            }
            patient = waiting && failures > Reconnect.MAX_ATTEMPTS
            if (patient) {
                // (Cut short by [hurry]: the network is back, or the viewer has come to the end of the recording.)
                wake.tryReceive()
                withTimeoutOrNull(step.afterMillis) { wake.receive() }
            } else {
                delay(step.afterMillis)
            }
        }
    }

    private fun giveUp() {
        ended = true
        if (!ready.isCompleted) ready.completeExceptionally(IOException("Stream unavailable"))
        onFailed(this)
    }

    /**
     * The viewer is waiting for the stream (or the network has just come back): a connection that has gone
     * quiet is dropped and asked for again now. One that's coming in, or being asked for already, is left
     * alone. False when the recording is over and won't come back.
     */
    fun hurry(): Boolean {
        if (ended || stopped) return false
        if (reading && !flowing) call?.cancel()
        wake.trySend(Unit)
        return true
    }

    fun stop() {
        if (stopped) return
        stopped = true
        call?.cancel()
        job.cancel()
        if (!ready.isCompleted) ready.cancel()
        // Up to half an hour of recording (hundreds of files) is deleted in the background once the
        // recorder has finished writing, so changing channel never waits for it.
        val bytes = segmenter.keptBytes
        beingDeleted.addAndGet(bytes)
        scope.launch(Dispatchers.IO) {
            job.join()
            dir.deleteRecursively()
        }.invokeOnCompletion { beingDeleted.addAndGet(-bytes) }
    }

    companion object {
        /** Seconds recorded before playback starts. */
        const val READY_SECONDS = 2.0

        /** How long the provider has to begin sending (some are slow to), and how long it may go quiet once it has. */
        private const val FIRST_BYTE_SECONDS = 13L
        private const val SILENT_SECONDS = 9L
        private const val CONNECT_SECONDS = 6L

        /** A stream that has sent something this recently is still coming in. */
        private const val FLOWING_MILLIS = 3_000L

        /** Recordings let go of but still being deleted: room the next one will have. */
        private val beingDeleted = AtomicLong()

        /** [http] as the recorder uses it (sharing its connections, so one made ready ahead is still used). */
        fun clientFrom(http: OkHttpClient): OkHttpClient = http.newBuilder()
            .connectTimeout(CONNECT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(FIRST_BYTE_SECONDS, TimeUnit.SECONDS)
            .build()

        /** How much a recording in [root] may keep; null when the box is too full to record at all. */
        fun roomIn(root: File): Long? {
            root.mkdirs()
            return RecordingRoom.bytesFor(root.usableSpace + beingDeleted.get())
        }

        /** Clears recordings left behind by a previous run. */
        fun clearAll(root: File) {
            root.listFiles()?.forEach { it.deleteRecursively() }
        }
    }
}
