package app.tvplayer.player

import android.net.Uri
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.LoadingInfo
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.MediaPeriod
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SampleStream
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.upstream.DefaultAllocator
import androidx.test.core.app.ApplicationProvider
import app.tvplayer.NorthlightApp
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Skips along a film: where they land, what's kept, and what's asked of the provider. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@OptIn(UnstableApi::class)
class QuickSkipsTest {

    /** A provider that hands films over to another server, which may turn a second visit away. */
    private class Provider(val asked: MutableList<String>, var edge: () -> Unit = {}) : DataSource {
        private var at: Uri? = null
        override fun open(dataSpec: DataSpec): Long {
            asked += dataSpec.uri.host.orEmpty()
            if (dataSpec.uri.host == "edge") edge()
            at = Uri.parse("http://edge/film?once=1")
            return 5
        }
        override fun addTransferListener(transferListener: TransferListener) = Unit
        override fun read(buffer: ByteArray, offset: Int, length: Int) = -1
        override fun getUri() = at
        override fun close() = Unit
    }

    private val film = DataSpec(Uri.parse("http://provider/movie/1.mkv"))

    @Test fun afterTheFirstRequestSkipsGoStraightToTheFilmsServer() {
        val asked = ArrayList<String>()
        val straight = StraightThere { Provider(asked) }
        repeat(3) { straight.createDataSource().open(film) }
        assertEquals(listOf("provider", "edge", "edge"), asked)
    }

    @Test fun aServerThatTurnsAwayASecondVisitIsLeftAlone() {
        val asked = ArrayList<String>()
        val straight = StraightThere { Provider(asked) { throw HttpDataSource.InvalidResponseCodeException(403, null, null, emptyMap(), film, ByteArray(0)) } }
        repeat(3) { straight.createDataSource().open(film) }
        assertEquals(listOf("provider", "edge", "provider", "provider"), asked)
    }

    @Test fun aDroppedConnectionIsntTakenForBeingTurnedAway() {
        val asked = ArrayList<String>()
        var down = true
        val straight = StraightThere { Provider(asked) { if (down) throw SocketTimeoutException() } }
        repeat(2) { straight.createDataSource().open(film) }
        down = false
        repeat(2) { straight.createDataSource().open(film) }
        assertEquals(listOf("provider", "edge", "provider", "edge", "edge"), asked)
    }

    @Test fun aFilmIsKeptToppedUpAndLiveTvLeftAsItWas() {
        val memory = DefaultAllocator(true, 1_000)
        val loads = Loads(memory, 10_000, 15_000, 50_000, 1_000, 2_000, filmStartMs = 500)
        val player = PlayerId.UNSET
        loads.onPrepared(player)
        fun loadsAt(seconds: Int) = loads.shouldContinueLoading(
            LoadControl.Parameters(player, Timeline.EMPTY, MediaSource.MediaPeriodId(Any()), 0L, seconds * 1_000_000L, 1f, true, false, C.TIME_UNSET),
        )
        assertTrue(loadsAt(5))
        assertFalse(loadsAt(50))
        assertFalse(loadsAt(30))
        loads.film = true
        assertTrue(loadsAt(30))
        assertFalse(loadsAt(50))
        // Never past the memory it's allowed.
        val held = List(10) { memory.allocate() }
        assertFalse(loadsAt(30))
        held.forEach(memory::release)
        assertTrue(loadsAt(30))
    }

    @Test fun aSkipOvertakenByAnotherDoesntAskAgain() {
        val asked = ArrayList<String>()
        val straight = StraightThere { Provider(asked) { throw InterruptedIOException() } }
        straight.createDataSource().open(film)
        try {
            straight.createDataSource().open(film)
            fail("should have stopped")
        } catch (e: InterruptedIOException) {
            assertEquals(listOf("provider", "edge"), asked)
        }
    }

    @Test fun whatsKeptBehindNeverCrowdsOutWhatsAhead() {
        val shield = 96L * 1024 * 1024
        fun keeps(megabytesASecond: Double, target: Long) = Loads.share((megabytesASecond * 20 * 1e6).toLong(), 20_000_000L, target) / 1e6
        assertEquals(24.0, keeps(1.0, shield), 0.1)
        assertTrue(keeps(1.0, 40L * 1024 * 1024) > 11)
        // A very heavy 4K film: a few seconds at most.
        assertTrue(keeps(10.0, shield) < 4)
    }

    /** A film with a whole picture every four seconds, noting what's asked of it. */
    private class Film : MediaPeriod {
        var startedAt = -1L
        var letGoBefore = -1L
        override fun getAdjustedSeekPositionUs(positionUs: Long, seekParameters: SeekParameters): Long =
            seekParameters.resolveSeekPositionUs(positionUs, positionUs / 4_000_000 * 4_000_000, positionUs / 4_000_000 * 4_000_000 + 4_000_000)
        override fun selectTracks(selections: Array<ExoTrackSelection?>, mayRetainStreamFlags: BooleanArray, streams: Array<SampleStream?>, streamResetFlags: BooleanArray, positionUs: Long): Long {
            startedAt = positionUs
            return positionUs
        }
        override fun discardBuffer(positionUs: Long, toKeyframe: Boolean) { letGoBefore = positionUs }
        override fun prepare(callback: MediaPeriod.Callback, positionUs: Long) = callback.onPrepared(this)
        override fun maybeThrowPrepareError() = Unit
        override fun getTrackGroups(): TrackGroupArray = TrackGroupArray.EMPTY
        override fun readDiscontinuity() = 0L
        override fun seekToUs(positionUs: Long) = positionUs
        override fun getBufferedPositionUs() = 0L
        override fun getNextLoadPositionUs() = 0L
        override fun continueLoading(loadingInfo: LoadingInfo) = false
        override fun isLoading() = false
        override fun reevaluateBuffer(positionUs: Long) = Unit
    }

    private fun RecentPeriod.start(at: Long) = selectTracks(arrayOf(), booleanArrayOf(), arrayOf(), booleanArrayOf(), at)

    @Test fun carryingOnStartsAtThePictureJustBefore() {
        assertEquals(1_000_000_000L, RecentPeriod(Film(), film = true) { 0L }.start(1_003_500_000L))
        // Live TV and catch-up start exactly where they're told.
        assertEquals(1_003_500_000L, RecentPeriod(Film(), film = false) { 0L }.start(1_003_500_000L))
        // Only when starting: choosing another audio track part-way doesn't move the film.
        val playing = RecentPeriod(Film(), film = true) { 0L }
        playing.start(0L)
        assertEquals(1_003_500_000L, playing.start(1_003_500_000L))
    }

    @Test fun skipsLandOnAPictureCloseByOrExactly() {
        val period = RecentPeriod(Film(), film = true) { 0L }
        // 0.5 s past one: back to it. 1.8 s before one: on to it. In between: exactly there.
        assertEquals(40_000_000L, period.getAdjustedSeekPositionUs(40_500_000L, Landing.SHORT))
        assertEquals(44_000_000L, period.getAdjustedSeekPositionUs(42_200_000L, Landing.SHORT))
        assertEquals(41_300_000L, period.getAdjustedSeekPositionUs(41_300_000L, Landing.SHORT))
        assertEquals(41_300_000L, period.getAdjustedSeekPositionUs(41_300_000L, SeekParameters.EXACT))
        assertEquals(Landing.LONG, Landing.of(-300_000))
        assertEquals(Landing.SHORT, Landing.of(10_000))
    }

    @Test fun theLastSecondsAreKeptOnlyAsLongAsTheresRoom() {
        val film = Film()
        val period = RecentPeriod(film, film = true) { 12_000_000L }
        // At 100 s the player says everything before 76 s can go; there's only room for 12.
        period.discardBuffer(100_000_000L - Loads.KEEP_MOST_US, true)
        assertEquals(88_000_000L, film.letGoBefore)
        // Out of room altogether: everything.
        period.discardBuffer(100_000_000L, false)
        assertEquals(100_000_000L, film.letGoBefore)
    }

    @Test fun aRunOfSkipsCountsUpAtOnceAndMovesTheFilmOnce() {
        val app = ApplicationProvider.getApplicationContext<NorthlightApp>()
        val looper = shadowOf(Looper.getMainLooper())
        val controller = LivePlayerController(app, app.container.http, app.container.channels, app.container.settings, CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate))
        try {
            controller.playVod(VodItem("http://127.0.0.1:9/film.mkv", "Film", fromStart = true))
            val until = System.currentTimeMillis() + 10_000
            while (controller.player.mediaItemCount == 0 && System.currentTimeMillis() < until) {
                looper.idle()
                Thread.sleep(20)
            }
            looper.idleFor(Duration.ofSeconds(1))
            // One press goes at once.
            controller.seekBy(10_000)
            assertEquals(10_000L, controller.player.currentPosition)
            // Held down: the place shown keeps up with it, and the film waits until it's let go.
            repeat(10) {
                looper.idleFor(Duration.ofMillis(50))
                controller.seekBy(10_000)
            }
            assertEquals(110_000L, controller.mediaPosition())
            assertEquals(10_000L, controller.player.currentPosition)
            looper.idleFor(Duration.ofMillis(400))
            assertEquals(110_000L, controller.player.currentPosition)
            assertEquals(110_000L, controller.mediaPosition())
        } finally {
            controller.release()
        }
    }
}
