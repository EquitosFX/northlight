package app.tvplayer.core.vod

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File

/**
 * Every category of films and series, worked out once after a playlist changes rather than each time one is
 * opened: which titles it shows, in order, and the other copies of each. Only the titles' numbers are held (a
 * hundred thousand of them take under half a megabyte), and they're kept in a small file, so they're there as
 * Skyfall opens too. The titles themselves are then read a screenful at a time.
 */
class ReadyLists(
    /** Which state of the playlists they were worked out for. */
    val stamp: Long,
    private val kinds: Map<String, List<Category>>,
) {
    class Category(
        val name: String?,
        /** How many titles its label says. */
        val count: Int,
        /** The titles shown, in order. */
        val shown: IntArray,
        /** For each title with several copies: how many, then their numbers, best (the one shown) first. */
        val copies: IntArray,
    ) {
        /** The copies of the titles in [wanted] that have several. */
        fun copiesOf(wanted: Set<Int>): Map<Int, IntArray> {
            val found = HashMap<Int, IntArray>()
            var at = 0
            while (at < copies.size) {
                val many = copies[at]
                val first = copies[at + 1]
                if (first in wanted) found[first] = copies.copyOfRange(at + 1, at + 1 + many)
                at += many + 1
            }
            return found
        }

        companion object {
            /** From titles' [shown] numbers and the [copies] of those with several; null if a number's too long to keep. */
            fun of(name: String?, count: Int, shown: List<Long>, copies: Collection<List<Long>>): Category? {
                if (shown.any { it !in FITS } || copies.any { all -> all.any { it !in FITS } }) return null
                val flat = IntArray(copies.sumOf { it.size + 1 })
                var at = 0
                for (all in copies) {
                    flat[at++] = all.size
                    all.forEach { flat[at++] = it.toInt() }
                }
                return Category(name, count, IntArray(shown.size) { shown[it].toInt() }, flat)
            }

            private val FITS = Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong()
        }
    }

    private val byName = kinds.mapValues { (_, list) -> list.associateBy { it.name } }

    /** The same, marked as worked out for another state of the playlists. */
    fun at(stamp: Long) = ReadyLists(stamp, kinds)

    /** The categories of [kind], in order. */
    fun categories(kind: String): List<Category>? = kinds[kind]

    fun category(kind: String, name: String?): Category? = byName[kind]?.get(name)

    /** Kept in [file] for next time ([build]: the version of Skyfall that worked them out). */
    fun write(file: File, build: Int) {
        val fresh = File(file.path + ".new")
        DataOutputStream(fresh.outputStream().buffered(1 shl 16)).use { out ->
            out.writeInt(FORMAT)
            out.writeInt(build)
            out.writeLong(stamp)
            out.writeInt(kinds.size)
            for ((kind, categories) in kinds) {
                out.writeUTF(kind)
                out.writeInt(categories.size)
                for (category in categories) {
                    out.writeBoolean(category.name != null)
                    if (category.name != null) out.writeUTF(category.name)
                    out.writeInt(category.count)
                    out.numbers(category.shown)
                    out.numbers(category.copies)
                }
            }
            out.writeInt(FORMAT)
        }
        if (!fresh.renameTo(file)) fresh.delete()
    }

    companion object {
        private const val FORMAT = 0x534B4C31

        /** What was kept in [file], if it's whole and from the same playlists and the same version of Skyfall. */
        fun read(file: File, stamp: Long, build: Int): ReadyLists? = runCatching {
            DataInputStream(file.inputStream().buffered(1 shl 16)).use { from ->
                if (from.readInt() != FORMAT || from.readInt() != build || from.readLong() != stamp) return null
                val kinds = LinkedHashMap<String, List<Category>>()
                repeat(from.readInt()) {
                    val kind = from.readUTF()
                    kinds[kind] = List(from.readInt()) {
                        val name = if (from.readBoolean()) from.readUTF() else null
                        Category(name, from.readInt(), from.numbers(), from.numbers())
                    }
                }
                if (from.readInt() != FORMAT) null else ReadyLists(stamp, kinds)
            }
        }.getOrNull()

        private fun DataOutputStream.numbers(all: IntArray) {
            writeInt(all.size)
            val bytes = java.nio.ByteBuffer.allocate(all.size * 4)
            bytes.asIntBuffer().put(all)
            write(bytes.array())
        }

        private fun DataInputStream.numbers(): IntArray {
            val bytes = ByteArray(Math.multiplyExact(readInt().also { require(it in 0..50_000_000) }, 4))
            readFully(bytes)
            return IntArray(bytes.size / 4).also { java.nio.ByteBuffer.wrap(bytes).asIntBuffer().get(it) }
        }
    }
}
