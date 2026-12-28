package app.tvplayer.player

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Which errors in films and past programmes are worth asking the provider again for. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@OptIn(UnstableApi::class)
class StreamErrorsTest {
    private val address = DataSpec(Uri.parse("http://provider/movie/1.mkv"))

    private fun http(code: Int) = HttpDataSource.InvalidResponseCodeException(code, null, null, emptyMap(), address, ByteArray(0))

    private fun LoadErrorHandlingPolicy.after(error: IOException, count: Int = 1, piece: Format? = null): Long = getRetryDelayMsFor(
        LoadErrorInfo(
            LoadEventInfo(1L, address, 0L),
            MediaLoadData(C.DATA_TYPE_MEDIA, C.TRACK_TYPE_UNKNOWN, piece, C.SELECTION_REASON_UNKNOWN, null, 0L, 0L),
            error,
            count,
        ),
    )

    @Test fun whatIsntThereIsntAskedForAgain() {
        for (policy in listOf(StreamErrors.Film(), StreamErrors.Catchup())) {
            for (code in listOf(404, 410)) assertEquals(C.TIME_UNSET, policy.after(http(code)))
            // These can mean the account's one connection hasn't been let go of yet.
            for (code in listOf(401, 403, 429, 500, 503)) assertEquals(1_000L, policy.after(http(code), count = 2))
            assertEquals(2_000L, policy.after(IOException("dropped"), count = 3))
        }
    }

    @Test fun oneMissingPieceIsTriedAgain() {
        assertEquals(0L, StreamErrors.Film().after(http(404), piece = Format.Builder().build()))
    }

    @Test fun aRecordingWithNoSizeIsLeftToTheAppAfterADrop() {
        val policy = StreamErrors.Catchup()
        // Before anything has arrived there's no place to lose.
        assertEquals(0L, policy.after(IOException("dropped")))
        policy.sized = true
        assertEquals(0L, policy.after(IOException("dropped")))
        policy.sized = false
        assertEquals(C.TIME_UNSET, policy.after(IOException("dropped")))
    }

    @Test fun knowsWhatThePlayersErrorsMean() {
        assertTrue(StreamErrors.isMissing(PlaybackException("x", http(404), PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS)))
        assertFalse(StreamErrors.isMissing(PlaybackException("x", http(403), PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS)))
        assertFalse(StreamErrors.isMissing(IOException("dropped")))
        assertTrue(StreamErrors.isUnreadable(PlaybackException("x", null, PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED)))
        assertFalse(StreamErrors.isUnreadable(PlaybackException("x", null, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)))
    }
}
