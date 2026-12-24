package app.tvplayer.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.ts.TsExtractor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Catch-up starts on its first request to the provider (the player left to itself makes three), and
 * still lands exactly where the viewer skips to. Counted on a real minute-long recording.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@OptIn(UnstableApi::class)
class QuickCatchupTest {
    private val recording = javaClass.getResourceAsStream("/catchup.ts")!!.use { it.readBytes() }

    /** Reads the recording as the player does, counting how often it has to be opened. */
    private inner class Viewing(private val extractor: Extractor, private val sized: Boolean = true) {
        var requests = 0
        var map: SeekMap? = null
        var first = Long.MAX_VALUE
        private var last = -1L

        init {
            extractor.init(
                object : ExtractorOutput {
                    override fun track(id: Int, type: Int) = object : TrackOutput {
                        override fun format(format: Format) = Unit
                        override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int) =
                            input.read(ByteArray(length), 0, length)
                        override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) = data.skipBytes(length)
                        override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
                            if (type != C.TRACK_TYPE_VIDEO) return
                            first = minOf(first, timeUs)
                            last = maxOf(last, timeUs)
                        }
                    }
                    override fun endTracks() = Unit
                    override fun seekMap(seekMap: SeekMap) { map = seekMap }
                },
            )
        }

        /** Opens the recording at [from] and plays a second of it, moving to [toUs] if given; how many requests it took. */
        fun play(from: Long = 0, toUs: Long? = null): Int {
            requests = 0
            first = Long.MAX_VALUE
            last = -1
            var place = from
            var seek = toUs
            while (requests < 50) {
                requests++
                var at = place.toInt()
                val reader = DataReader { target, offset, length ->
                    if (at >= recording.size) C.RESULT_END_OF_INPUT
                    else minOf(length, recording.size - at).also { recording.copyInto(target, offset, at, at + it); at += it }
                }
                val input = DefaultExtractorInput(reader, place, if (sized) recording.size.toLong() else C.LENGTH_UNSET.toLong())
                seek?.let { extractor.seek(place, it) }
                seek = null
                val next = PositionHolder()
                var result = Extractor.RESULT_CONTINUE
                while (result == Extractor.RESULT_CONTINUE) {
                    result = extractor.read(input, next)
                    if (map != null && last >= (toUs ?: 0) + 1_000_000) return requests
                }
                if (result == Extractor.RESULT_END_OF_INPUT) return requests
                place = next.position
            }
            return requests
        }

        fun skipTo(seconds: Int): Int {
            val timeUs = seconds * 1_000_000L
            return play(map!!.getSeekPoints(timeUs).first.position, timeUs)
        }
    }

    private fun quick(lengthMs: Long = 60_000) = QuickTsExtractor(TsExtractor(), lengthMs * 1_000)

    @Test fun startsOnTheFirstRequest() {
        val before = Viewing(TsExtractor()).play()
        assertTrue("the player left to itself asks more than once ($before)", before > 1)
        val viewing = Viewing(quick())
        assertEquals("requests before the picture", 1, viewing.play())
        assertTrue("starts at the beginning", viewing.first < 500_000)
        assertTrue("can still be moved along", viewing.map!!.isSeekable)
    }

    @Test fun skipsLandWhereAsked() {
        // The guide's length is often a little off the recording's: longer and shorter are tried too.
        for (length in listOf(60_000L, 75_000L, 50_000L)) {
            val viewing = Viewing(quick(length))
            viewing.play()
            for (seconds in listOf(30, 45, 12, 0, 40, 20)) {
                val asked = viewing.skipTo(seconds)
                val from = viewing.first / 1_000_000.0
                assertTrue("to $seconds s of ${length / 1000}: starts from $from", from <= seconds + 0.5 && from >= seconds - 6)
                assertTrue("to $seconds s took $asked requests", asked <= 5)
            }
        }
    }

    @Test fun noSizeGivenPlaysAsBefore() {
        val viewing = Viewing(quick(), sized = false)
        assertEquals(1, viewing.play())
        assertFalse("a skip asks the provider for a new time instead", viewing.map!!.isSeekable)
    }

    @Test fun clockStartingAgainIsFollowed() {
        val nearEnd = (1L shl 33) - 90_000
        assertEquals(2_000_000L, Finder.sinceUs(nearEnd, 90_000))
        assertEquals(-1_000_000L, Finder.sinceUs(180_000, 90_000))
    }
}
