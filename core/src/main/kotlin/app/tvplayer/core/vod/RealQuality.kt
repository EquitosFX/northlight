package app.tvplayer.core.vod

/**
 * What a copy's picture really is, once it has played, against what its name claims: so copies can be
 * tried best picture first whatever their names say, and a "4K" that turns out to be 1080p is called out.
 */
object RealQuality {
    /** The picture height a quality rank (4 = 4K, 3 = FHD, 2 = HD, 1 = SD, 0 = unknown) claims. */
    fun claimedHeight(rank: Int): Int = when (rank) {
        4 -> 2160
        3 -> 1080
        2 -> 720
        1 -> 480
        else -> 0
    }

    /**
     * [items] best picture first: by the height each was seen playing at where known, otherwise by what
     * its name claims; ties keep their order.
     *
     * Before the picture come two things that matter more. Copies go by [group] first, lowest first: an
     * English copy is wanted before any in French, however sharp. Then, within a group, a copy taller than
     * [most] (the tallest picture the box can show) goes after every copy it can show: a 4K film stutters or
     * stays black on a 1080p box, though it's still there to fall back on or choose.
     */
    fun <T> order(items: List<T>, seen: (T) -> Int?, claimedRank: (T) -> Int, most: Int = Int.MAX_VALUE, group: (T) -> Int = { 0 }): List<T> =
        items.withIndex()
            .map { Ranked(it.value, it.index, bucket(seen(it.value) ?: claimedHeight(claimedRank(it.value))), group(it.value)) }
            .sortedWith(
                compareBy<Ranked<T>> { it.group }
                    .thenBy { it.height > most }
                    .thenByDescending { it.height }
                    .thenBy { it.index },
            )
            .map { it.item }

    private class Ranked<T>(val item: T, val index: Int, val height: Int, val group: Int)

    /** Heights grouped as the labels people know (2160, 1080, 720, 480…), so 1072 and 1080 count the same. */
    private fun bucket(height: Int): Int = when {
        height >= 2000 -> 2160
        height >= 1000 -> 1080
        height >= 700 -> 720
        height > 0 -> 480
        else -> 0
    }

    /** True when the name claims more than the picture turned out to be (a "4K" that plays at 1080p). */
    fun notAsClaimed(claimedRank: Int, seenHeight: Int?): Boolean =
        seenHeight != null && seenHeight > 0 && claimedRank >= 3 && bucket(seenHeight) < claimedHeight(claimedRank)

    /** "4K", "1080p", "720p"… for a height seen playing. */
    fun label(height: Int): String = when {
        height >= 2000 -> "4K"
        height >= 1000 -> "1080p"
        height >= 700 -> "720p"
        else -> "${height}p"
    }
}
