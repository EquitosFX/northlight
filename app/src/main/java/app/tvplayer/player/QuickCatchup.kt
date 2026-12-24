package app.tvplayer.player

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.ForwardingExtractorInput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.text.SubtitleParser
import androidx.media3.extractor.ts.TsExtractor
import androidx.media3.extractor.ts.TsUtil
import java.io.EOFException

/**
 * Starts a past programme (catch-up) on the first request to the provider.
 *
 * Left to itself the player opens the recording, jumps to its end to work out how long it is, then
 * opens the start again before showing anything: three requests, each waiting for the provider, where
 * a live channel makes one. Skyfall already knows how long the programme is from the TV guide, so it
 * plays from the first request and only searches the recording when the viewer moves along it.
 */
@OptIn(UnstableApi::class)
class QuickCatchup(
    private val base: ExtractorsFactory,
    /** How much of the programme there is from where this request starts. */
    private val lengthMs: Long,
    /** Told whether the provider said how big the recording is (it can be moved along exactly if so). */
    private val onSized: (Boolean) -> Unit = {},
) : ExtractorsFactory {

    override fun setSubtitleParserFactory(subtitleParserFactory: SubtitleParser.Factory): ExtractorsFactory {
        base.setSubtitleParserFactory(subtitleParserFactory)
        return this
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun experimentalSetTextTrackTranscodingEnabled(textTrackTranscodingEnabled: Boolean): ExtractorsFactory {
        base.experimentalSetTextTrackTranscodingEnabled(textTrackTranscodingEnabled)
        return this
    }

    override fun createExtractors(): Array<Extractor> = quick(base.createExtractors())

    override fun createExtractors(uri: Uri, responseHeaders: MutableMap<String, MutableList<String>>): Array<Extractor> =
        base.createExtractors(uri, responseHeaders).let { all ->
            // A server that can't send part of a recording: left as it is, so skips ask for a new time instead.
            val whole = responseHeaders.entries.any { (name, value) -> name.equals("Accept-Ranges", true) && value.any { it.equals("none", true) } }
            if (whole) quick(all, 0) else quick(all)
        }

    private fun quick(all: Array<Extractor>, length: Long = lengthMs): Array<Extractor> =
        Array(all.size) { i -> all[i].let { if (it is TsExtractor) QuickTsExtractor(it, length * 1_000, onSized) else it } }
}

/** [inner], without its look at the end of the recording first; moving along the recording is done by [Finder]. */
@OptIn(UnstableApi::class)
internal class QuickTsExtractor(
    private val inner: TsExtractor,
    private val lengthUs: Long,
    private val onSized: (Boolean) -> Unit = {},
) : Extractor {
    private var looked = false
    @Volatile private var finder: Finder? = null
    private var hiddenFrom: ExtractorInput? = null
    private var hidden: ExtractorInput? = null
    private var notedAt = 0L

    override fun sniff(input: ExtractorInput): Boolean = inner.sniff(input)

    override fun init(output: ExtractorOutput) = inner.init(
        object : ExtractorOutput {
            override fun track(id: Int, type: Int): TrackOutput = output.track(id, type)
            override fun endTracks() = output.endTracks()
            // (The recording's size wasn't given, or it has no clock in it: it can't be moved along, as before.)
            override fun seekMap(seekMap: SeekMap) = output.seekMap(finder?.map ?: seekMap)
        },
    )

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        if (!looked) {
            looked = true
            look(input)
        }
        val finder = finder
        if (finder != null) {
            if (finder.isSeeking) return finder.look(input, seekPosition)
            // Now and then, where in the recording this moment is: a skip then starts looking from close by.
            if (input.position - notedAt >= NOTE_EVERY_BYTES || input.position < notedAt) {
                notedAt = input.position
                clockNear(input, NOTE_PACKETS, finder.pid)?.let { finder.note(it.first, it.second) }
            }
        }
        return inner.read(withoutLength(input), seekPosition)
    }

    override fun seek(position: Long, timeUs: Long) {
        inner.seek(position, timeUs)
        finder?.find(timeUs, position)
    }

    override fun release() = inner.release()

    override fun getUnderlyingImplementation(): Extractor = inner

    /** Finds the recording's own clock in its first moments. */
    private fun look(input: ExtractorInput) {
        val bytes = input.length
        onSized(bytes != C.LENGTH_UNSET.toLong())
        if (bytes == C.LENGTH_UNSET.toLong() || lengthUs <= 0 || input.position != 0L) return
        val (clock, _, pid) = clockNear(input, FIRST_PACKETS, null) ?: return
        finder = Finder(pid, clock, lengthUs, bytes)
    }

    /** The player isn't told the size, which is what sends it to the end first. */
    private fun withoutLength(input: ExtractorInput): ExtractorInput {
        hidden?.let { if (hiddenFrom === input) return it }
        hiddenFrom = input
        return object : ForwardingExtractorInput(input) {
            override fun getLength(): Long = C.LENGTH_UNSET.toLong()
        }.also { hidden = it }
    }

    companion object {
        /** The clock is sent at least ten times a second, so it's always within the first few packets. */
        const val FIRST_PACKETS = 4_000
        const val NOTE_PACKETS = 600
        const val NOTE_EVERY_BYTES = 1_000_000L
    }
}

private const val PACKET = TsExtractor.TS_PACKET_SIZE

/** The recording's clock at or just after [input]'s place, looking without moving on: its value, the place, and which part carries it. */
@OptIn(UnstableApi::class)
private fun clockNear(input: ExtractorInput, packets: Int, pid: Int?): Triple<Long, Long, Int>? {
    try {
        input.resetPeekPosition()
        val start = ByteArray(PACKET * 5)
        input.peekFully(start, 0, start.size)
        // Packets start with the same byte: found where five in a row line up.
        val shift = (0 until PACKET).firstOrNull { at -> (0 until 5).all { start[at + it * PACKET] == TsExtractor.TS_SYNC_BYTE.toByte() } } ?: return null
        input.resetPeekPosition()
        input.advancePeekPosition(shift)
        val packet = ParsableByteArray(PACKET)
        for (i in 0 until packets) {
            input.peekFully(packet.data, 0, PACKET)
            val from = ((packet.data[1].toInt() and 0x1F) shl 8) or (packet.data[2].toInt() and 0xFF)
            if (pid != null && from != pid) continue
            val clock = TsUtil.readPcrFromPacket(packet, 0, from)
            if (clock != C.TIME_UNSET) return Triple(clock, input.position + shift + i.toLong() * PACKET, from)
        }
        return null
    } catch (e: EOFException) {
        return null
    } finally {
        input.resetPeekPosition()
    }
}

/**
 * Finds a moment in the recording by its own clock, closing in from what's known already. Each look
 * somewhere new is another request to the provider, so it makes as few as it can: it starts from the
 * nearest places already seen, and stops once it's [NEAR_US] or less before the moment (the player
 * runs through what's left without showing it, so it still starts exactly where asked).
 */
@OptIn(UnstableApi::class)
internal class Finder(val pid: Int, private val firstClock: Long, private val lengthUs: Long, private val bytes: Long) {

    /** Places seen so far: time into the recording (µs) to place in it (bytes). */
    private val seen = java.util.TreeMap<Long, Long>().apply { put(0L, 0L) }
    /** How near the end to look for a moment at the very end (less for a short recording). */
    private val endBytes = minOf(1_000_000L, bytes / 50)
    private var target = -1L
    private var goingTo = -1L
    private var looks = 0

    val isSeeking: Boolean get() = target >= 0

    val map: SeekMap = object : SeekMap {
        override fun isSeekable() = true
        override fun getDurationUs() = lengthUs
        // The very first request goes where the search will start, so none is wasted.
        override fun getSeekPoints(timeUs: Long) = SeekMap.SeekPoints(SeekPoint(timeUs, guess(timeUs, 0)))
    }

    /** Notes that the clock said [clock] at [position]. */
    fun note(clock: Long, position: Long) {
        val timeUs = sinceUs(firstClock, clock)
        synchronized(seen) {
            // (A recording whose clock jumps about can't be trusted: only places that agree are kept.)
            val before = seen.floorEntry(timeUs)
            val after = seen.higherEntry(timeUs)
            if (timeUs <= 0 || (before != null && before.value >= position) || (after != null && after.value <= position)) return
            seen[timeUs] = position
            if (seen.size > MOST_SEEN) seen.pollLastEntry()
        }
    }

    fun find(timeUs: Long, from: Long) {
        target = timeUs
        goingTo = from
        looks = 0
    }

    /** Looks where the recording has been opened: carries on from there if it's right, or says where to open it next. */
    fun look(input: ExtractorInput, seekPosition: PositionHolder): Int {
        if (goingTo <= 0) return arrive(input, 0, seekPosition)
        val at = input.position
        val found = clockNear(input, SEARCH_PACKETS, pid) ?: return arrive(input, nearestBefore(target), seekPosition)
        val (clock, place) = found
        val time = sinceUs(firstClock, clock)
        note(clock, place)
        looks++
        if (time <= target) {
            // Close enough, as near the end as there is, or as close as is worth more waiting for.
            if (time + NEAR_US >= target || place >= bytes - endBytes * 2 || looks >= MOST_LOOKS) return arrive(input, place, seekPosition)
        } else if (looks >= MOST_LOOKS) {
            return arrive(input, nearestBefore(target), seekPosition)
        }
        val next = guess(target, looks)
        // Nothing closer to try.
        if (next == at) return arrive(input, if (time <= target) place else nearestBefore(target), seekPosition)
        return arrive(input, next, seekPosition, done = false)
    }

    private fun nearestBefore(timeUs: Long): Long = synchronized(seen) { seen.floorEntry(timeUs)?.value ?: 0L }

    private fun arrive(input: ExtractorInput, place: Long, seekPosition: PositionHolder, done: Boolean = true): Int {
        if (done) target = -1L else goingTo = place
        val ahead = place - input.position
        if (ahead in 0..SKIP_BYTES) {
            // Near enough to read on to, without another request.
            input.skipFully(ahead.toInt())
            return Extractor.RESULT_CONTINUE
        }
        seekPosition.position = place
        return Extractor.RESULT_SEEK
    }

    /** Where [timeUs] is likely to be, a little early so it's before the moment, by the nearest places seen. */
    private fun guess(timeUs: Long, looks: Int): Long = synchronized(seen) {
        if (timeUs <= NEAR_US) return 0L
        val before = seen.floorEntry(timeUs) ?: return 0L
        val after = seen.higherEntry(timeUs)
        // A place either side that keeps not helping (the picture's size changing a lot in between): halve it instead.
        if (after != null && looks >= 3 && looks % 2 == 1) return (before.value + after.value) / 2
        val perUs = when {
            after != null -> (after.value - before.value).toDouble() / (after.key - before.key)
            // Only an earlier place: at the rate so far, once there's enough to go by.
            before.key > 60_000_000L -> before.value.toDouble() / before.key
            else -> bytes.toDouble() / lengthUs
        }
        val aim = (timeUs - NEAR_US / 2 - before.key).coerceAtLeast(0)
        return (before.value + (aim * perUs).toLong()).coerceAtMost((bytes - endBytes).coerceAtLeast(before.value)).coerceAtMost(after?.value ?: Long.MAX_VALUE)
    }

    companion object {
        /** Close enough before the moment asked for. */
        const val NEAR_US = 3_000_000L
        const val SEARCH_PACKETS = 4_000
        const val MOST_SEEN = 5_000
        const val MOST_LOOKS = 9
        const val SKIP_BYTES = 256L * 1024

        /** Microseconds from one clock value to a later one (the clock runs at 90,000 a second and starts again after 26 hours). */
        fun sinceUs(first: Long, clock: Long): Long {
            val round = 1L shl 33
            val gap = Math.floorMod(clock - first, round)
            return (if (gap > round / 2) gap - round else gap) * 100 / 9
        }
    }
}
