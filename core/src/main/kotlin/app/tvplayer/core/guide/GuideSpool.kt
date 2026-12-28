package app.tvplayer.core.guide

import java.io.BufferedOutputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/**
 * A guide's programmes, put aside in a file as they're read and then taken back a channel at a time. So the
 * database needn't be held while hundreds of megabytes of guide are read, nothing is replaced until a guide
 * has proved readable to its end, and it doesn't matter whether the guide lists its programmes channel by
 * channel or hour by hour. Only where each channel's programmes are is held in memory.
 */
class GuideSpool(private val file: File) : Closeable {
    private val out = BufferedOutputStream(file.outputStream(), 64 * 1024)
    private var written = 0L
    private var broken = false
    private var input: RandomAccessFile? = null

    /** One guide's programmes. (Every guide is put aside before any is read back.) */
    inner class Section {
        private val runs = HashMap<String, Runs>()

        /** The guide channels it has programmes for. */
        val channels: Set<String> get() = runs.keys

        fun add(programme: GuideProgramme) {
            // (A write that failed part-way leaves everything after it out of place.)
            if (broken) throw IOException("There's no room left to store the TV guide.")
            val record = record(programme)
            if (record.size > MAX_RUN) return
            try {
                out.write(record)
            } catch (e: IOException) {
                broken = true
                throw e
            }
            runs.getOrPut(programme.channelId) { Runs() }.add(written, record.size)
            written += record.size
        }

        /** One channel's programmes in order of time, each once however often the guide lists it. */
        fun read(channel: String): List<GuideProgramme> {
            val runs = runs[channel] ?: return emptyList()
            val from = input ?: RandomAccessFile(file, "r").also {
                out.flush()
                input = it
            }
            val found = ArrayList<GuideProgramme>()
            for (i in 0 until runs.size) {
                val bytes = ByteArray(runs.length(i))
                from.seek(runs.offset(i))
                from.readFully(bytes)
                val data = DataInputStream(ByteArrayInputStream(bytes))
                while (data.available() > 0) found += programme(channel, data)
            }
            return found.sortedBy { it.startMillis }.distinctBy { Triple(it.startMillis, it.stopMillis, it.title) }
        }
    }

    fun section() = Section()

    /** Closes the file and removes it. */
    override fun close() {
        runCatching { out.close() }
        runCatching { input?.close() }
        file.delete()
    }

    /** Where a channel's programmes are: each a stretch of the file, packed as its offset and length. */
    private class Runs {
        private var packed = LongArray(4)
        var size = 0
            private set

        fun offset(i: Int): Long = packed[i] ushr LENGTH_BITS
        fun length(i: Int): Int = (packed[i] and MAX_RUN).toInt()

        fun add(offset: Long, length: Int) {
            // Straight after the last one: the same stretch, made longer.
            if (size > 0) {
                val last = length(size - 1)
                if (offset(size - 1) + last == offset && last + length <= MAX_RUN) {
                    packed[size - 1] += length.toLong()
                    return
                }
            }
            if (size == packed.size) packed = packed.copyOf(size * 2)
            packed[size++] = (offset shl LENGTH_BITS) or length.toLong()
        }
    }

    private companion object {
        const val LENGTH_BITS = 20
        /** The longest stretch read in one go: a megabyte. */
        const val MAX_RUN = (1L shl LENGTH_BITS) - 1

        fun record(p: GuideProgramme): ByteArray {
            val bytes = ByteArrayOutputStream(256)
            val data = DataOutputStream(bytes)
            data.writeLong(p.startMillis)
            data.writeLong(p.stopMillis)
            data.writeInt(p.season ?: NONE)
            data.writeInt(p.episode ?: NONE)
            for (text in listOf(p.title, p.subTitle, p.description, p.categories.firstOrNull())) {
                val encoded = text?.toByteArray(Charsets.UTF_8)
                data.writeInt(encoded?.size ?: -1)
                if (encoded != null) data.write(encoded)
            }
            return bytes.toByteArray()
        }

        fun programme(channel: String, data: DataInputStream): GuideProgramme {
            val start = data.readLong()
            val stop = data.readLong()
            val season = data.readInt().takeIf { it != NONE }
            val episode = data.readInt().takeIf { it != NONE }
            fun text(): String? {
                val length = data.readInt()
                return if (length < 0) null else ByteArray(length).also(data::readFully).toString(Charsets.UTF_8)
            }
            return GuideProgramme(
                channelId = channel, startMillis = start, stopMillis = stop, title = text().orEmpty(),
                subTitle = text(), description = text(), categories = listOfNotNull(text()), season = season, episode = episode,
            )
        }

        const val NONE = Int.MIN_VALUE
    }
}
