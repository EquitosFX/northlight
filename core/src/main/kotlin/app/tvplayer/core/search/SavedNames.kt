package app.tvplayer.core.search

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File

/**
 * Every name in the playlists, condensed for matching ([SearchText]), with the number and sort of each: kept in
 * a file, so they aren't read from the database and condensed again each time Skyfall opens.
 */
class SavedNames(val ids: LongArray, val kinds: ByteArray, val names: Array<String>, val raw: Array<String>) {

    fun write(file: File, stamp: Long, build: Int) {
        val fresh = File(file.path + ".new")
        DataOutputStream(fresh.outputStream().buffered(1 shl 16)).use { out ->
            out.writeInt(FORMAT)
            out.writeInt(build)
            out.writeLong(stamp)
            out.writeInt(ids.size)
            var from = 0
            while (from < ids.size) {
                val to = minOf(from + AT_A_TIME, ids.size)
                val numbers = java.nio.ByteBuffer.allocate((to - from) * 17)
                for (i in from until to) numbers.putLong(ids[i]).put(kinds[i]).putInt(names[i].length).putInt(raw[i].length)
                out.write(numbers.array())
                out.text(names, from, to)
                out.text(raw, from, to)
                from = to
            }
            out.writeInt(FORMAT)
        }
        if (!fresh.renameTo(file)) fresh.delete()
    }

    companion object {
        private const val FORMAT = 0x534B4E31
        private const val AT_A_TIME = 2_000

        /** What was kept in [file], if it's whole and from the same playlists and the same version of Skyfall. */
        fun read(file: File, stamp: Long, build: Int): SavedNames? = runCatching {
            DataInputStream(file.inputStream().buffered(1 shl 16)).use { from ->
                if (from.readInt() != FORMAT || from.readInt() != build || from.readLong() != stamp) return null
                val count = from.readInt()
                require(count in 0..5_000_000)
                val ids = LongArray(count)
                val kinds = ByteArray(count)
                val names = arrayOfNulls<String>(count)
                val raw = arrayOfNulls<String>(count)
                val nameLengths = IntArray(AT_A_TIME)
                val rawLengths = IntArray(AT_A_TIME)
                var start = 0
                while (start < count) {
                    val many = minOf(AT_A_TIME, count - start)
                    val numbers = java.nio.ByteBuffer.wrap(ByteArray(many * 17).also(from::readFully))
                    for (i in 0 until many) {
                        ids[start + i] = numbers.getLong()
                        kinds[start + i] = numbers.get()
                        nameLengths[i] = numbers.getInt()
                        rawLengths[i] = numbers.getInt()
                    }
                    from.text(names, start, many, nameLengths)
                    from.text(raw, start, many, rawLengths)
                    start += many
                }
                if (from.readInt() != FORMAT) return null
                @Suppress("UNCHECKED_CAST")
                SavedNames(ids, kinds, names as Array<String>, raw as Array<String>)
            }
        }.getOrNull()

        // A run of names is written as one piece of text, and cut up again by their lengths: far quicker than one by one.
        private fun DataOutputStream.text(all: Array<String>, from: Int, to: Int) {
            val joined = StringBuilder()
            for (i in from until to) joined.append(all[i])
            // (As they are, letter for letter: a name can hold half of an emoji, which UTF-8 can't.)
            val plain = joined.all { it.code < 0x100 }
            val bytes = if (plain) {
                joined.toString().toByteArray(Charsets.ISO_8859_1)
            } else {
                java.nio.ByteBuffer.allocate(joined.length * 2).also { it.asCharBuffer().put(joined.toString()) }.array()
            }
            writeBoolean(plain)
            writeInt(bytes.size)
            write(bytes)
        }

        private fun DataInputStream.text(into: Array<String?>, start: Int, many: Int, lengths: IntArray) {
            val plain = readBoolean()
            val bytes = ByteArray(readInt().also { require(it in 0..50_000_000) }).also(::readFully)
            val letters = if (plain) null else CharArray(bytes.size / 2).also { java.nio.ByteBuffer.wrap(bytes).asCharBuffer().get(it) }
            var at = 0
            for (i in 0 until many) {
                into[start + i] = if (letters != null) String(letters, at, lengths[i]) else String(bytes, at, lengths[i], Charsets.ISO_8859_1)
                at += lengths[i]
            }
            require(at == (letters?.size ?: bytes.size))
        }
    }
}
