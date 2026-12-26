package app.tvplayer.core.live

/** One playlist row, as the player needs it. [name] is the name with quality markers already removed. */
data class LineupRow(
    val id: Long,
    val playlistId: Long,
    val name: String,
    val variantKey: String,
    val quality: Int,
    val isBackup: Boolean,
    val logo: String? = null,
    val group: String? = null,
    val number: Int? = null,
    /** The TV guide's id for this channel, when it has been matched to one. */
    val guideId: String? = null,
    /** Days of past programmes the provider keeps for this channel (catch-up); null or 0 for none. */
    val catchupDays: Int? = null,
)

/** A channel as the viewer sees it: one entry however many quality copies the provider lists. */
data class LineupChannel(
    /** Stable across playlist refreshes (row ids are not), so it is what "last channel" remembers. */
    val key: String,
    val name: String,
    val logo: String?,
    val group: String?,
    val number: Int,
    /** Row ids of every copy, best first, backups last. Playback falls through them in order. */
    val variantIds: List<Long>,
    val playlistId: Long = 0,
    val guideId: String? = null,
    val catchupDays: Int? = null,
    /** The keys this channel also has in other playlists, when providers are linked ("2|bbcone"). */
    val aliases: List<String> = emptyList(),
    /** How many playlists this channel's copies come from (more than one when providers are linked). */
    val providers: Int = 1,
)

/** The live channels across all playlists, in the order the providers list them. */
class Lineup private constructor(val channels: List<LineupChannel>) {

    val isEmpty: Boolean get() = channels.isEmpty()

    /** Group names in the order they first appear. */
    val groups: List<String> = channels.mapNotNull { it.group }.distinct()

    private val byGroup: Map<String, List<LineupChannel>> =
        channels.filter { it.group != null }.groupBy { it.group!! }

    /** The channels in [group], or every channel when [group] is null. */
    fun inGroup(group: String?): List<LineupChannel> = if (group == null) channels else byGroup[group].orEmpty()

    // Looked up in an index, made the first time: favourites, recent channels and every channel started ask
    // for channels one at a time, and each used to go through the whole list.
    private val byRow: Map<Long, LineupChannel> by lazy {
        HashMap<Long, LineupChannel>(channels.size * 2).also { map -> channels.forEach { c -> c.variantIds.forEach { map.putIfAbsent(it, c) } } }
    }
    private val byKey: Map<String, LineupChannel> by lazy {
        HashMap<String, LineupChannel>(channels.size * 2).also { map ->
            channels.forEach { map.putIfAbsent(it.key, it) }
            channels.forEach { c -> c.aliases.forEach { map.putIfAbsent(it, c) } }
        }
    }

    fun findById(rowId: Long): LineupChannel? = byRow[rowId]

    fun findByKey(key: String): LineupChannel? = byKey[key]

    /** Every key → the channel's own key (the same, or the linked channel it's now part of). */
    val canonical: Map<String, String> by lazy {
        HashMap<String, String>().also { map -> channels.forEach { c -> c.aliases.forEach { map[it] = c.key } } }
    }

    companion object {
        val EMPTY = Lineup(emptyList())

        /**
         * [rows] must already be in display order. Copies are merged within a playlist; with [linkProviders],
         * the same channel from different playlists is merged too (one channel, the copies from every
         * provider, best quality first), keeping the first playlist's key, number and category.
         */
        fun build(rows: List<LineupRow>, linkProviders: Boolean = false): Lineup {
            val merged = LinkedHashMap<String, MutableList<LineupRow>>()
            for (row in rows) {
                merged.getOrPut(if (linkProviders) row.variantKey else "${row.playlistId}|${row.variantKey}") { ArrayList(2) }.add(row)
            }
            var position = 0
            val channels = merged.map { (_, members) ->
                position++
                val first = members.first()
                val key = "${first.playlistId}|${first.variantKey}"
                val ordered = members.sortedWith(
                    compareBy<LineupRow> { it.isBackup }.thenByDescending { it.quality },
                )
                LineupChannel(
                    key = key,
                    aliases = members.map { "${it.playlistId}|${it.variantKey}" }.distinct().filter { it != key },
                    providers = members.map { it.playlistId }.distinct().size,
                    name = first.name,
                    logo = members.firstNotNullOfOrNull { it.logo?.takeIf { logo -> logo.isNotBlank() } },
                    group = first.group,
                    number = members.firstNotNullOfOrNull { it.number } ?: position,
                    variantIds = ordered.map { it.id },
                    playlistId = first.playlistId,
                    guideId = members.firstNotNullOfOrNull { it.guideId },
                    catchupDays = members.mapNotNull { it.catchupDays }.maxOrNull(),
                )
            }
            return Lineup(channels)
        }

        /** Moves [delta] places from [index] in a list of [size], wrapping at both ends. Returns -1 for an empty list. */
        fun step(size: Int, index: Int, delta: Int): Int = if (size <= 0) -1 else Math.floorMod(index + delta, size)
    }
}

/** How long to wait before each reconnect attempt when a stream drops. */
object Reconnect {
    const val MAX_ATTEMPTS = 3

    /** 1, 2 then 4 seconds; never more than 8. */
    fun delayMillis(attempt: Int): Long = (1000L shl (attempt - 1).coerceIn(0, 3)).coerceAtMost(8000L)
}
