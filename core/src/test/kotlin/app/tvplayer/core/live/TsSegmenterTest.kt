package app.tvplayer.core.live

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TsSegmenterTest {

    /** Keeps slices in memory. */
    private class MemoryStore : SegmentStore {
        val files = LinkedHashMap<Long, ByteArrayOutputStream>()
        var playlist = ""
        var writes = 0
        override fun open(sequence: Long): OutputStream = ByteArrayOutputStream().also { files[sequence] = it }
        override fun delete(sequence: Long) { files.remove(sequence) }
        override fun writePlaylist(text: String) { playlist = text; writes++ }
    }

    private val videoPid = 0x101
    private val audioPid = 0x102

    private fun packet(pid: Int, unitStart: Boolean = false, randomAccess: Boolean = false, pcr: Long = -1, payload: ByteArray = ByteArray(0)): ByteArray {
        val p = ByteArray(188) { 0xFF.toByte() }
        p[0] = 0x47
        p[1] = (((if (unitStart) 0x40 else 0) or (pid shr 8)) and 0xFF).toByte()
        p[2] = (pid and 0xFF).toByte()
        val adaptation = randomAccess || pcr >= 0
        var at = 4
        if (adaptation) {
            p[3] = 0x30
            val afLength = if (pcr >= 0) 7 else 1
            p[4] = afLength.toByte()
            p[5] = ((if (randomAccess) 0x40 else 0) or (if (pcr >= 0) 0x10 else 0)).toByte()
            if (pcr >= 0) {
                val base = pcr / 300; val ext = pcr % 300
                p[6] = (base shr 25).toByte(); p[7] = (base shr 17).toByte(); p[8] = (base shr 9).toByte(); p[9] = (base shr 1).toByte()
                p[10] = (((base and 1) shl 7) or 0x7E or (ext shr 8)).toByte(); p[11] = ext.toByte()
            }
            at = 5 + afLength
        } else {
            p[3] = 0x10
        }
        System.arraycopy(payload, 0, p, at, minOf(payload.size, 188 - at))
        return p
    }

    private fun pat() = packet(0, unitStart = true, payload = byteArrayOf(0, 0x00, 0xB0.toByte(), 13, 0, 1, 0xC1.toByte(), 0, 0, 0, 1, 0xE1.toByte(), 0x00, 0, 0, 0, 0))
    private fun pmt() = packet(0x100, unitStart = true, payload = byteArrayOf(
        0, 0x02, 0xB0.toByte(), 23, 0, 1, 0xC1.toByte(), 0, 0, 0xE1.toByte(), 0x01, 0xF0.toByte(), 0x00,
        0x0F, 0xE1.toByte(), 0x02, 0xF0.toByte(), 0x00, // AAC audio first
        0x1B, 0xE1.toByte(), 0x01, 0xF0.toByte(), 0x00, // H.264 video
        0, 0, 0, 0,
    ))

    /** [seconds] of a 25 fps stream with a keyframe every [gop] frames, starting at clock [startPcr]. */
    private fun stream(seconds: Int, gop: Int = 25, startPcr: Long = 0): ByteArray {
        val out = ByteArrayOutputStream()
        for (frame in 0 until seconds * 25) {
            if (frame % 10 == 0) { out.write(pat()); out.write(pmt()) }
            val pcr = startPcr + frame * 27_000_000L / 25
            out.write(packet(videoPid, unitStart = true, randomAccess = frame % gop == 0, pcr = pcr))
            out.write(packet(videoPid))
            // Audio frames are all marked as random access; slices must not be cut on them.
            out.write(packet(audioPid, unitStart = true, randomAccess = true))
        }
        return out.toByteArray()
    }

    private fun durations(playlist: String) = Regex("#EXTINF:([0-9.]+),").findAll(playlist).map { it.groupValues[1].toDouble() }.toList()

    @Test
    fun cutsOnVideoKeyframesAndTimesFromTheStreamClock() {
        val store = MemoryStore()
        val seg = TsSegmenter(store, windowSeconds = 600.0, maxBytes = Long.MAX_VALUE, minSeconds = 2.0, maxSeconds = 5.0, targetSeconds = 5, clock = { 0L })
        val data = stream(20)
        // Arrives in awkward chunk sizes, as it would over the network.
        var i = 0; var n = 1
        while (i < data.size) { val len = minOf((n * 997) % 4096 + 1, data.size - i); seg.feed(data, i, len); i += len; n++ }
        seg.finish()
        val d = durations(store.playlist)
        // First slice is cut at the first keyframe after 0.6 s (1 s), then every 2 s (keyframes each second).
        assertEquals(1.0, d.first(), 0.05)
        d.drop(1).dropLast(1).forEach { assertEquals(2.0, it, 0.05) }
        assertEquals(19.96, d.sum(), 0.1)
        // Every slice begins with the programme tables and then a video keyframe.
        store.files.values.forEach { file ->
            val b = file.toByteArray()
            assertEquals(0, b.size % 188)
            assertEquals(0, ((b[1].toInt() and 0x1F) shl 8) or (b[2].toInt() and 0xFF)) // PAT first
        }
        assertTrue(store.playlist.startsWith("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:5\n#EXT-X-MEDIA-SEQUENCE:0\n"))
        assertFalse(store.playlist.contains("ENDLIST"))
    }

    @Test
    fun forcesACutWhenKeyframesAreRare() {
        val store = MemoryStore()
        val seg = TsSegmenter(store, windowSeconds = 600.0, maxBytes = Long.MAX_VALUE, minSeconds = 2.0, maxSeconds = 5.0, clock = { 0L })
        seg.feed(stream(30, gop = 25 * 12))
        seg.finish()
        val d = durations(store.playlist)
        assertTrue(d.all { it <= 5.1 })
        assertTrue(d.size >= 6)
    }

    @Test
    fun keepsOnlyTheWindowAndDeletesOldSlices() {
        val store = MemoryStore()
        val seg = TsSegmenter(store, windowSeconds = 10.0, maxBytes = Long.MAX_VALUE, minSeconds = 2.0, maxSeconds = 5.0, clock = { 0L })
        seg.feed(stream(40))
        seg.finish()
        assertTrue(seg.recordedSeconds <= 10.0 + 0.01)
        val first = Regex("#EXT-X-MEDIA-SEQUENCE:(\\d+)").find(store.playlist)!!.groupValues[1].toLong()
        assertTrue(first > 0)
        assertEquals(store.files.keys.min(), first)
        assertEquals(durations(store.playlist).size, store.files.size)
    }

    @Test
    fun appDefaultsMakeShortSlicesAndAShortTarget() {
        val store = MemoryStore()
        val seg = TsSegmenter(store, windowSeconds = 600.0, maxBytes = Long.MAX_VALUE, clock = { 0L })
        seg.feed(stream(12, gop = 12))
        seg.finish()
        assertEquals(2, seg.targetDuration)
        assertTrue(store.playlist.contains("#EXT-X-TARGETDURATION:2\n"))
        assertTrue(durations(store.playlist).all { it < 1.6 })
    }

    @Test
    fun farApartKeyframesStillStartEverySlice() {
        // Keyframes every 3 seconds, as many channels send: slices follow the keyframes rather than
        // being cut mid-picture, so playback can start on any of them.
        val store = MemoryStore()
        val seg = TsSegmenter(store, windowSeconds = 600.0, maxBytes = Long.MAX_VALUE, clock = { 0L })
        seg.feed(stream(20, gop = 75))
        seg.finish()
        val d = durations(store.playlist)
        d.dropLast(1).forEach { assertEquals(3.0, it, 0.05) }
    }

    /** The start of an H.264 frame: its header, then (for a whole picture) the stream's settings. */
    private fun frame(whole: Boolean) = byteArrayOf(0, 0, 1, 0xE0.toByte(), 0, 0, 0x80.toByte(), 0x80.toByte(), 5, 0x21, 0, 1, 0, 1, 0, 0, 0, 1, 9, 0xF0.toByte()) +
        if (whole) byteArrayOf(0, 0, 0, 1, 0x67, 1, 2, 3, 0, 0, 0, 1, 0x68, 1, 0, 0, 1, 0x65, 9) else byteArrayOf(0, 0, 1, 0x41, 9)

    @Test
    fun findsWholePicturesInStreamsThatDontMarkThem() {
        val store = MemoryStore()
        val seg = TsSegmenter(store, windowSeconds = 600.0, maxBytes = Long.MAX_VALUE, clock = { 0L })
        for (n in 0 until 20 * 25) {
            if (n % 10 == 0) { seg.feed(pat()); seg.feed(pmt()) }
            seg.feed(packet(videoPid, unitStart = true, pcr = n * 27_000_000L / 25, payload = frame(whole = n % 50 == 0)))
            seg.feed(packet(videoPid))
        }
        seg.finish()
        // Cut where the pictures are (every two seconds), not every four wherever that falls.
        durations(store.playlist).dropLast(1).forEach { assertEquals(2.0, it, 0.05) }
        assertTrue(store.playlist.contains("#EXT-X-INDEPENDENT-SEGMENTS\n"))
    }

    @Test
    fun saysSlicesCanBeStartedAtOnlyWhenTheyCan() {
        val rare = MemoryStore()
        TsSegmenter(rare, windowSeconds = 600.0, maxBytes = Long.MAX_VALUE, clock = { 0L }).also { it.feed(stream(30, gop = 25 * 12)); it.finish() }
        assertFalse(rare.playlist.contains("INDEPENDENT"))
        val usual = MemoryStore()
        TsSegmenter(usual, windowSeconds = 600.0, maxBytes = Long.MAX_VALUE, clock = { 0L }).also { it.feed(stream(12)); it.finish() }
        assertTrue(usual.playlist.contains("#EXT-X-INDEPENDENT-SEGMENTS\n"))
    }

    @Test
    fun capsTheSpaceUsed() {
        val store = MemoryStore()
        val seg = TsSegmenter(store, windowSeconds = 1e9, maxBytes = 200_000, clock = { 0L })
        seg.feed(stream(60))
        seg.finish()
        assertTrue(store.files.values.sumOf { it.size().toLong() } <= 200_000 + 60_000)
    }

    @Test
    fun marksAClockJumpWithinTheStreamAsAFreshStart() {
        // The provider restarts its encoder mid-stream: same connection, but the clock starts again.
        val store = MemoryStore()
        val seg = TsSegmenter(store, windowSeconds = 600.0, maxBytes = Long.MAX_VALUE, minSeconds = 2.0, maxSeconds = 5.0, clock = { 0L })
        seg.feed(stream(6, startPcr = 500_000_000_000L))
        seg.feed(stream(6, startPcr = 1_000_000L))
        seg.finish()
        assertEquals(1, seg.clockJumps)
        assertEquals(1, Regex("#EXT-X-DISCONTINUITY\n").findAll(store.playlist).count())
        assertTrue(durations(store.playlist).all { it < 5.1 })
        // A smooth stream has no jumps.
        val calm = TsSegmenter(MemoryStore(), windowSeconds = 600.0, maxBytes = Long.MAX_VALUE, clock = { 0L })
        calm.feed(stream(12))
        assertEquals(0, calm.clockJumps)
    }

    @Test
    fun marksReconnectsAsDiscontinuities() {
        val store = MemoryStore()
        val seg = TsSegmenter(store, windowSeconds = 600.0, maxBytes = Long.MAX_VALUE, minSeconds = 2.0, maxSeconds = 5.0, clock = { 0L })
        seg.feed(stream(6))
        seg.discontinuity()
        seg.feed(stream(6, startPcr = 999_000_000_000L))
        seg.finish()
        assertEquals(1, Regex("#EXT-X-DISCONTINUITY\n").findAll(store.playlist).count())
        assertTrue(durations(store.playlist).all { it < 5.1 })
    }

    @Test
    fun findsItsPlaceAgainAfterDamage() {
        val store = MemoryStore()
        val seg = TsSegmenter(store, windowSeconds = 600.0, maxBytes = Long.MAX_VALUE, minSeconds = 2.0, maxSeconds = 5.0, clock = { 0L })
        val good = stream(6)
        val damaged = ByteArray(good.size + 77)
        System.arraycopy(good, 0, damaged, 0, 188 * 50)
        for (k in 0 until 77) damaged[188 * 50 + k] = (k * 7).toByte()
        System.arraycopy(good, 188 * 50, damaged, 188 * 50 + 77, good.size - 188 * 50)
        seg.feed(damaged)
        seg.finish()
        store.files.values.forEach { file ->
            val b = file.toByteArray()
            for (p in b.indices step 188) assertEquals(0x47.toByte(), b[p])
        }
        assertEquals(5.96, durations(store.playlist).sum(), 0.1)
    }

    @Test
    fun timesByTheWallClockWhenTheStreamHasNoClock() {
        val store = MemoryStore()
        var now = 0L
        val seg = TsSegmenter(store, windowSeconds = 600.0, maxBytes = Long.MAX_VALUE, clock = { now })
        for (second in 0 until 10) {
            for (f in 0 until 25) {
                seg.feed(packet(videoPid, unitStart = true, randomAccess = f == 0))
                now += 40
            }
        }
        seg.finish()
        val d = durations(store.playlist)
        assertTrue(d.isNotEmpty())
        assertEquals(10.0, d.sum(), 0.2)
    }

    /** A box with no room left: writing fails after [room] bytes, closing too, and what's still open is counted. */
    private class FullStore(private val room: Int) : SegmentStore {
        var open = 0
        private var used = 0
        override fun open(sequence: Long): OutputStream {
            open++
            val full = object : OutputStream() {
                override fun write(b: Int) { if (++used > room) throw IOException("No space left on device") }
                override fun close() { open-- }
            }
            return java.io.BufferedOutputStream(full, 1024)
        }
        override fun delete(sequence: Long) = Unit
        override fun writePlaylist(text: String) = Unit
    }

    @Test
    fun aFullBoxLeavesNoFileOpen() {
        val store = FullStore(room = 20_000)
        val segmenter = TsSegmenter(store, windowSeconds = 60.0, maxBytes = Long.MAX_VALUE)
        val data = stream(4)
        assertTrue(runCatching { segmenter.feed(data) }.exceptionOrNull() is IOException)
        segmenter.abandon()
        assertEquals(0, store.open)
        // And nothing more to go wrong: it's all been let go of.
        segmenter.discontinuity()
        segmenter.abandon()
        assertEquals(0, store.open)
    }

    @Test
    fun aSliceThatCantBeFinishedIsLetGoOf() {
        val store = FullStore(room = 0)
        val segmenter = TsSegmenter(store, windowSeconds = 60.0, maxBytes = Long.MAX_VALUE)
        // Less than is held before writing, so it only goes wrong when the slice is closed.
        segmenter.feed(pat() + pmt() + packet(videoPid, unitStart = true, randomAccess = true, pcr = 0))
        assertTrue(runCatching { segmenter.discontinuity() }.exceptionOrNull() is IOException)
        assertEquals(0, store.open)
    }

    @Test
    fun countsWhatWasEverRecordedAndWhatIsKept() {
        val store = MemoryStore()
        val segmenter = TsSegmenter(store, windowSeconds = 5.0, maxBytes = Long.MAX_VALUE)
        segmenter.feed(stream(20))
        segmenter.finish()
        assertEquals(20.0, segmenter.everSeconds, 0.3)
        assertTrue(segmenter.recordedSeconds <= 5.0)
        assertEquals(store.files.values.sumOf { it.size().toLong() }, segmenter.keptBytes)
    }
}
