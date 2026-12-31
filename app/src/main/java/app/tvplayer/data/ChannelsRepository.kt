package app.tvplayer.data

import app.tvplayer.core.search.SavedNames
import app.tvplayer.core.vod.OpenedLists
import app.tvplayer.core.vod.ReadyLists
import app.tvplayer.core.vod.VodVersions
import app.tvplayer.core.search.SearchPick
import app.tvplayer.core.search.SearchText
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.distinctUntilChanged
import app.tvplayer.core.sport.SportKind
import app.tvplayer.core.sport.SportFinder
import app.tvplayer.core.vod.EpisodeNames
import app.tvplayer.core.live.Lineup
import app.tvplayer.core.live.LineupChannel
import app.tvplayer.core.live.LineupRow
import app.tvplayer.core.mylist.WatchItem
import app.tvplayer.data.db.AppDatabase
import app.tvplayer.ui.components.attempt
import app.tvplayer.data.db.ChannelEntity
import app.tvplayer.data.db.FavouriteEntity
import app.tvplayer.data.db.GroupCount
import app.tvplayer.data.db.HistoryEntity
import app.tvplayer.data.db.LiveRow
import app.tvplayer.data.db.LiveStamp
import app.tvplayer.data.db.ProgressEntity
import app.tvplayer.data.db.SportRow
import app.tvplayer.data.db.VodRow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import app.tvplayer.data.db.ProgrammeEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Read-only access to the live channels and their TV guide, for the player and the guide screen. */
class ChannelsRepository(
    private val db: AppDatabase,
    private val added: AddedDatesStore? = null,
    /** Logos for channels the playlist gives none. */
    private val logoLibrary: LogoLibrary? = null,
    /** How many titles, over all the categories opened, are kept in memory (fewer on a box with little of it). */
    titlesKept: Int = 15_000,
    /** Films the viewer has said the provider names wrongly. */
    val fixes: TitleFixes? = null,
    /** Where what's been worked out from the playlists is kept for next time (none: nothing is). */
    private val keptIn: java.io.File? = null,
    /** This version of Skyfall: another may work things out differently. */
    private val build: Int = 0,
) {

    @Volatile private var cached: Pair<LiveStamp, Lineup>? = null

    /**
     * The same channel from different playlists shown as one, with every provider's copies (Settings ›
     * Playlists; on unless turned off). If one provider's stream fails, the other's is tried.
     */
    @Volatile var linkProviders: Boolean = true
        private set

    /** Keys of channels joined into another (their other providers' keys) → the joined channel's key. */
    private val aliasState = kotlinx.coroutines.flow.MutableStateFlow<Map<String, String>>(emptyMap())

    fun setLinkProviders(on: Boolean) {
        if (on == linkProviders) return
        linkProviders = on
        cached = null
        if (!on) aliasState.value = emptyMap()
    }

    /** Goes up each time logos are found for channels that had none (the channel list is rebuilt then). */
    @Volatile var logoVersion: Int = 0
        private set

    /** Looks up logos for channels without one; rebuilds the channel list if any were found. */
    suspend fun findMissingLogos() = withContext(Dispatchers.IO) {
        val library = logoLibrary ?: return@withContext
        // Only when the playlists have changed since last time, or the library is due its weekly download.
        val stamp = db.playlists().stampBlocking()
        if (stamp == logosCheckedFor && !library.isStale()) return@withContext
        val started = System.nanoTime()
        val missing = liveRows().filter { it.logo.isNullOrBlank() }.map { it.baseName to it.epgId }.distinct()
        val found = library.update(missing)
        logosCheckedFor = stamp
        app.tvplayer.ui.components.Timing.note(
            "Logo check",
            "${missing.size} channels without a logo, checked in ${(System.nanoTime() - started) / 1_000_000} ms",
        )
        if (found) {
            cached = null
            logoVersion++
        }
    }

    @Volatile private var logosCheckedFor: LiveStamp? = null

    /** Every live channel across all playlists, quality copies merged. Built once and reused until the channels change. */
    /**
     * Live and upcoming sport from the TV guide over the next [days]: programmes in a sport genre,
     * matches ("A v B"), and live events on sports channels. The same event on several channels is
     * listed once with all of them.
     */
    suspend fun sport(now: Long = System.currentTimeMillis(), days: Int = 3): List<SportEvent> = withContext(Dispatchers.IO) {
        checkStamp()
        cachedSport()?.let { return@withContext it }
        val guide = db.programmes().stampBlocking()
        val (stamp, events) = unbroken(::currentStamp) { findSport(now, days) }
        // (Not kept if a TV guide was being saved meanwhile: some of it may have been missed.)
        if (db.programmes().stampBlocking() == guide) sportFound = SportFound(stamp, now, events)
        events
    }

    private class SportFound(val stamp: Long, val at: Long, val events: List<SportEvent>)

    @Volatile private var sportFound: SportFound? = null

    /** A programme that is sport, and which. */
    private class SportShowing(val programme: SportRow, val kind: SportKind, val showing: List<LineupChannel>)

    private suspend fun findSport(now: Long, days: Int): List<SportEvent> {
        val channels = lineup().channels.filter { it.guideId != null }
        val byGuide = channels.groupBy { it.playlistId to it.guideId!! }
        val sportsGuides = channels.filter { SportFinder.isSportsChannel(it.name, it.group) }.mapTo(LinkedHashSet()) { it.playlistId to it.guideId!! }
        val sportsGuideIds = sportsGuides.map { it.second }.distinct()
        val until = now + days * 24 * HOUR
        // The guide is gone through a page at a time and only the sport in it kept: a big one has tens of
        // thousands of programmes that might be. (It used to stop at the first 6,000, by when they start, so
        // with many sports channels the later days, or all but the next few hours, went missing.)
        val seen = HashSet<Long>()
        val found = ArrayList<SportShowing>()
        fun take(p: SportRow, into: MutableList<SportShowing>) {
            if (p.id in seen) return
            val guide = p.playlistId to p.channelGuideId
            val showing = byGuide[guide] ?: return
            into += SportShowing(p, SportFinder.classify(p.title, p.category, guide in sportsGuides) ?: return, showing)
            seen += p.id
        }
        var after = 0L
        while (true) {
            val page = db.programmes().sportCandidates(now, until, after, PROGRAMMES_AT_A_TIME)
            page.forEach { take(it, found) }
            if (page.size < PROGRAMMES_AT_A_TIME) break
            after = page.last().id
        }
        for (batch in sportsGuideIds.chunked(400)) {
            val onSports = ArrayList<SportShowing>()
            batch.chunked(GUIDE_CHANNELS_AT_A_TIME).forEach { ids -> db.programmes().onChannels(ids, now, until).forEach { take(it, onSports) } }
            found += onSports.sortedWith(compareBy({ it.programme.playlistId }, { it.programme.channelGuideId }))
        }
        val events = LinkedHashMap<Pair<String, Long>, SportEvent>()
        val describedBy = HashMap<Pair<String, Long>, Long>()
        for (sport in found.sortedBy { it.programme.start }) {
            val p = sport.programme
            val title = SportFinder.cleanTitle(p.title)
            val key = title.lowercase() to p.start
            val existing = events[key]
            events[key] = if (existing == null) {
                describedBy[key] = p.id
                SportEvent(sport.kind, title, p.start, p.stop, SportFinder.isLive(p.title), null, sport.showing)
            } else {
                existing.copy(channels = (existing.channels + sport.showing).distinctBy { it.key }, live = existing.live || SportFinder.isLive(p.title))
            }
        }
        // What's said about each, read only for those.
        val said = HashMap<Long, String?>()
        describedBy.values.chunked(500).forEach { ids -> db.programmes().descriptions(ids).forEach { said[it.id] = it.description } }
        return events.map { (key, event) -> event.copy(description = said[describedBy[key]]) }
    }

    /** A film or series by its row id, if it's still in the playlists. */
    suspend fun vodRow(id: Long): VodRow? = withContext(Dispatchers.IO) {
        db.channels().vodRows(listOf(id)).firstOrNull()?.let { if (it.kind == ChannelEntity.KIND_SERIES) asShow(it) else it }
    }

    /** A saved film or series, found again by its name or else its address; series open as their show. */
    suspend fun findTitle(kind: String, name: String, url: String): VodRow? =
        findTitles(listOf(WatchItem(kind = kind, name = name, poster = null, url = url, addedAt = 0))).first()

    /** Several of them at once, in the order asked for (null for one that isn't in the playlists any more). */
    suspend fun findTitles(items: List<WatchItem>): List<VodRow?> = withContext(Dispatchers.IO) {
        if (items.isEmpty()) emptyList() else unbroken(::currentStamp) { findTitlesOnce(items) }.second
    }

    private suspend fun findTitlesOnce(items: List<WatchItem>): List<VodRow?> = withContext(Dispatchers.IO) {
        val stamp = currentStamp()
        val known = byAddress?.takeIf { it.stamp == stamp } ?: ByAddress(stamp).also { byAddress = it }
        val found = arrayOfNulls<VodRow>(items.size)
        // By name first, which is found at once. Only a title that's been renamed (or an episode, which goes by
        // its show's name here) is looked for by its address, through the whole library: all of them in one go,
        // and only once until a playlist changes.
        val left = ArrayList<Int>()
        for ((i, item) in items.withIndex()) {
            val stored = if (item.kind == "series") ChannelEntity.KIND_SERIES else ChannelEntity.KIND_MOVIE
            val named = db.channels().vodByKey(stored, app.tvplayer.core.channels.ChannelVariants.keyOf(item.name), item.name)
            found[i] = named.firstOrNull { it.url == item.url } ?: named.firstOrNull()
            if (found[i] == null && item.url.isNotEmpty()) left += i
        }
        if (left.isNotEmpty()) {
            val at = HashMap<String, Long>()
            left.forEach { i -> known.ids[items[i].url]?.let { at[items[i].url] = it } }
            val unknown = left.map { items[it].url }.filter { it !in at }.distinct()
            if (unknown.isNotEmpty()) {
                // (Of several with one address, the first stored.)
                for (some in unknown.chunked(500)) db.channels().vodByUrls(some).forEach { at.putIfAbsent(it.url, it.id) }
                unknown.forEach { at.putIfAbsent(it, NOWHERE) }
                // Not remembered if a playlist changed meanwhile.
                if (currentStamp() == stamp) known.ids.putAll(at)
            }
            val rows = at.values.filter { it != NOWHERE }.chunked(500).flatMap { db.channels().vodRows(it) }.associateBy { it.url }
            left.forEach { found[it] = rows[items[it].url] }
        }
        found.map { row -> row?.let { if (it.kind == ChannelEntity.KIND_SERIES) asShow(it) else it } }
    }

    /** Where saved titles' addresses were found, until a playlist changes ([NOWHERE] for those that weren't). */
    private class ByAddress(val stamp: Long) {
        val ids = java.util.concurrent.ConcurrentHashMap<String, Long>()
    }

    @Volatile private var byAddress: ByAddress? = null

    /** Changes whenever a playlist or TV guide has been downloaded again (an instant check). */
    suspend fun changeStamp(): app.tvplayer.data.db.LiveStamp = withContext(Dispatchers.IO) { db.playlists().stampBlocking() }

    suspend fun lineup(): Lineup = withContext(Dispatchers.IO) {
        cached?.let { (seen, lineup) -> if (seen == db.playlists().stampBlocking()) return@withContext lineup }
        val (stamp, rows) = unbroken(db.playlists()::stampBlocking) { liveRows() }
        val built = Lineup.build(
            rows.map {
                LineupRow(
                    id = it.id,
                    playlistId = it.playlistId,
                    name = it.baseName,
                    variantKey = it.variantKey,
                    quality = it.quality,
                    isBackup = it.isBackup,
                    logo = it.logo?.takeIf { logo -> logo.isNotBlank() } ?: logoLibrary?.logoFor(it.baseName, it.epgId),
                    group = it.groupName,
                    number = it.number,
                    guideId = it.epgId,
                    catchupDays = it.catchupDays,
                )
            },
            linkProviders = linkProviders,
        )
        aliasState.value = built.canonical
        cached = stamp to built
        built
    }

    /** Channels watched recently, newest first. */
    val recentChannels: Flow<List<HistoryEntity>> = db.history().observeRecent()

    suspend fun recordWatched(channel: LineupChannel) {
        db.history().save(
            HistoryEntity(
                key = channel.key,
                name = channel.name,
                logo = channel.logo,
                number = channel.number,
                playlistId = channel.playlistId,
                guideId = channel.guideId,
                watchedAt = System.currentTimeMillis(),
            ),
        )
    }

    /** What's on now on a channel known only by its playlist and guide id. */
    suspend fun nowOn(playlistId: Long, guideId: String?): ProgrammeEntity? {
        if (guideId == null) return null
        val now = System.currentTimeMillis()
        return db.programmes().inRange(playlistId, guideId, now, now + 1).firstOrNull()
    }

    /** A programme found by its name, and the channel it's on (with how many other channels show it at the same time). */
    data class FoundProgramme(val channel: LineupChannel, val programme: ProgrammeEntity, val alsoOn: Int = 0)

    /**
     * Programmes in the TV guide with [text]'s words in their title: on now first, then coming up, then ones
     * already shown that catch-up can still play.
     */
    suspend fun searchProgrammes(text: String, limit: Int = 60): List<FoundProgramme> = withContext(Dispatchers.IO) {
        val words = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return@withContext emptyList()
        val pattern = "%" + words.joinToString("%") { it.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") } + "%"
        val now = System.currentTimeMillis()
        val from = now - 7 * 24 * HOUR
        val until = now + 8 * 24 * HOUR
        // On now and coming up first, then the latest of those over: a common word ("news") has more showings
        // than are read, and it was last week's that used to be.
        val found = db.programmes().titled(pattern, from, until, now, endedBy = Long.MAX_VALUE)
        if (found.isEmpty()) return@withContext emptyList()
        val byGuide = lineup().channels.filter { it.guideId != null }.groupBy { it.playlistId to it.guideId!! }
        val shown = showings(found, byGuide, now)
        // So many to come that few already shown were read, if any, yet once channels showing the same are put
        // together there's room for some.
        val all = if (found.size == TITLED_MOST && found.first().stop > now && shown.size < limit) {
            showings(found + db.programmes().titled(pattern, from, until, now, endedBy = now), byGuide, now)
        } else {
            shown
        }
        val (over, rest) = all.partition { it.programme.stop <= now }
        val (on, later) = rest.partition { it.programme.start <= now }
        (on + later.sortedBy { it.programme.start } + over.sortedByDescending { it.programme.start }).take(limit)
    }

    /** [found] on the channels showing them, leaving out those over that catch-up can't play. */
    private fun showings(found: List<ProgrammeEntity>, byGuide: Map<Pair<Long, String>, List<LineupChannel>>, now: Long): List<FoundProgramme> =
        found.flatMap { p -> byGuide[p.playlistId to p.channelGuideId].orEmpty().map { it to p } }
            .filter { (channel, p) -> p.stop > now || app.tvplayer.core.catchup.Catchup.available(channel.catchupDays, p.start, p.stop, now) }
            // The same showing on several channels (HD and +0 copies, other regions) is one result.
            .groupBy { (_, p) -> p.title.lowercase() to p.start }
            .map { (_, same) -> FoundProgramme(same.first().first, same.first().second, same.distinctBy { it.first.key }.size - 1) }

    /** What's on now on several channels (each by its playlist and guide id), asked for in one go. */
    suspend fun nowOnAll(channels: List<Pair<Long, String?>>): Map<Pair<Long, String>, ProgrammeEntity> = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val found = HashMap<Pair<Long, String>, ProgrammeEntity>()
        for ((playlist, wanted) in channels.filter { it.second != null }.groupBy({ it.first }, { it.second!! })) {
            for (ids in wanted.distinct().chunked(400)) {
                db.programmes().onNow(playlist, ids, now).forEach { found[playlist to it.channelGuideId] = it }
            }
        }
        found
    }

    suspend fun row(id: Long): ChannelEntity? = withContext(Dispatchers.IO) { db.channels().getBlocking(id) }

    /** Several of them in one read, in the order of [ids] (one that's gone is null). */
    suspend fun rows(ids: List<Long>): List<ChannelEntity?> = withContext(Dispatchers.IO) {
        val found = db.channels().getAllBlocking(ids).associateBy { it.id }
        ids.map { found[it] }
    }

    /** The channel list as last read, at once and without checking it's still up to date; null before the first reading. */
    fun knownLineup(): Lineup? = cached?.second

    /** Changes whenever a TV guide is downloaded again. */
    suspend fun programmeStamp(): Long = withContext(Dispatchers.IO) { runCatching { db.programmes().stampBlocking() }.getOrDefault(0L) }

    /** Programmes on [channel] that overlap the time from [from] to [to]; empty when it has no guide. */
    suspend fun programmes(channel: LineupChannel, from: Long, to: Long): List<ProgrammeEntity> {
        val guideId = channel.guideId ?: return emptyList()
        return db.programmes().inRange(channel.playlistId, guideId, from, to)
    }

    /** What is on [channel] now and next, if the guide knows. */
    suspend fun nowAndNext(channel: LineupChannel): List<ProgrammeEntity> {
        val now = System.currentTimeMillis()
        return programmes(channel, now, now + 12 * HOUR).take(2)
    }

    // Films' and series' categories and the titles in those opened are kept in memory until a playlist
    // changes, so the sections open straight away when you come back to them. After a change, a little of what
    // was there before is still shown while the new is worked out.
    private val lists = OpenedLists<Any>(titlesKept)

    /** The titles of a list as shown, and the versions of those with several ([versionsKnown]). */
    private class TitleList(val rows: List<VodRow>, val versions: Map<Long, List<VodRow>>, val order: Long)

    /** Changes whenever a playlist is added, removed or refreshed. */
    private fun currentStamp(): Long {
        val playlists = db.playlists().getAllBlocking()
        return (playlists.sumOf { (it.refreshedAt ?: 0L) % 1_000_000_007L } * 31 + playlists.size) * 1_000_003L +
            playlists.sumOf { it.id }
    }

    /**
     * The same for what's kept in a file, with the newest title's number too: a file outlives a database put back
     * or begun again, whose playlists can look just as old.
     */
    private suspend fun keptStamp(stamp: Long): Long = stamp * 31 + (db.channels().newestId() ?: 0L)

    private fun checkStamp(): Long = currentStamp().also(lists::at)

    /**
     * What [read] finds, and the [stamp] it's good for. Something read in several goes can have a refresh land
     * between them, and be half old and half new: it's read again then. (If that keeps happening, the stamp
     * given is an old one, and whoever asks next has it read again.)
     */
    private suspend fun <S, T> unbroken(stamp: () -> S, read: suspend () -> T): Pair<S, T> {
        var before = stamp()
        var found = read()
        repeat(2) {
            val after = stamp()
            if (after == before) return before to found
            before = after
            found = read()
        }
        return before to found
    }

    /** What [groups] returned last time, for showing at once while it's checked. */
    @Suppress("UNCHECKED_CAST")
    fun cachedGroups(kind: String): List<GroupCount>? = lists.known("g|$kind") as? List<GroupCount>

    fun cachedInGroup(kind: String, group: String?): List<VodRow>? = (lists.known("i|$kind|$group") as? TitleList)?.rows

    /** The first [count] of a category, if they or the whole of it have been read before: as they are now, or else were. */
    fun cachedFirstInGroup(kind: String, group: String?, count: Int): List<VodRow>? {
        val whole = "i|$kind|$group"
        val start = "f|$kind|$group|$count"
        val list = lists.fresh(whole) ?: lists.fresh(start) ?: lists.known(whole) ?: lists.known(start)
        return (list as? TitleList)?.rows?.take(count)
    }

    @Suppress("UNCHECKED_CAST")
    suspend fun groups(kind: String): List<GroupCount> = withContext(Dispatchers.IO) {
        checkStamp()
        (lists.fresh("g|$kind") as? List<GroupCount>)?.let { return@withContext it }
        val (stamp, found) = unbroken(::currentStamp) {
            readyLists()?.categories(kind)?.map { GroupCount(it.name, it.count) } ?: readGroups(kind)
        }
        lists.put(stamp, "g|$kind", found, titles = null)
        found
    }

    private suspend fun readGroups(kind: String): List<GroupCount> {
        val groups = joined(db.channels().groupsByPlaylist(kind))
        val result = if (kind != ChannelEntity.KIND_SERIES) {
            groups
        } else {
            // Count shows, not the separate episodes an M3U playlist lists. Only those episodes' names are
            // read (Xtream series are already one entry per show, and the database counts them).
            val episodes = HashMap<String?, Int>()
            val shows = HashMap<String?, HashSet<String>>()
            inRuns(kind) { first, last ->
                for (episode in db.channels().episodeNamesBlocking(kind, first, last)) {
                    episodes[episode.groupName] = (episodes[episode.groupName] ?: 0) + 1
                    // (As [showsIn] tells them apart.)
                    val show = EpisodeNames.parse(episode.name)?.show ?: episode.name
                    shows.getOrPut(episode.groupName) { HashSet() } += "${episode.playlistId}|${EpisodeNames.showKey(show)}"
                }
            }
            groups.map { group ->
                val listed = episodes[group.groupName] ?: return@map group
                group.copy(count = group.count - listed + shows.getValue(group.groupName).size)
            }
        }
        // "Recently added" first, when there are dates to go by.
        return if (result.isNotEmpty() && hasDates()) {
            listOf(GroupCount(RECENTLY_ADDED, result.sumOf { it.count }.coerceAtMost(RECENT_LIMIT))) + result
        } else {
            result
        }
    }

    /**
     * Every row of [kind], a couple of thousand at a time: [read] is given the first and last number of each
     * run. (Android gives a long answer 2 MB at a time, and works it out from the beginning again for each.) The
     * numbers come from an index alone, so films aren't gone through to find the channels between them.
     */
    private inline fun inRuns(kind: String, read: (first: Long, last: Long) -> Unit) {
        val ids = db.channels().idsBlocking(kind).toLongArray()
        ids.sort()
        for (from in ids.indices step ROWS_AT_A_TIME) read(ids[from], ids[minOf(from + ROWS_AT_A_TIME, ids.size) - 1])
    }

    /** Every live channel's row, in the playlists' order. */
    private fun liveRows(): List<LiveRow> {
        val rows = ArrayList<LiveRow>()
        inRuns(ChannelEntity.KIND_LIVE) { first, last -> rows += db.channels().liveRowsBlocking(first, last) }
        rows.sortWith(compareBy({ it.playlistId }, { it.position }))
        return rows
    }

    /** The categories across every playlist, in the playlists' order; one several playlists have is counted once. */
    private fun joined(parts: List<app.tvplayer.data.db.PlaylistGroup>): List<GroupCount> {
        val all = LinkedHashMap<String?, Int>()
        for (part in parts.sortedWith(compareBy({ it.playlistId }, { it.firstId }))) all[part.groupName] = (all[part.groupName] ?: 0) + part.count
        return all.map { (name, count) -> GroupCount(name, count) }
    }

    private fun hasDates(): Boolean {
        val store = added ?: return false
        return db.playlists().getAllBlocking().any { store.has(it.id) }
    }

    /** When [row] was added, in seconds since 1970, if known. */
    fun addedDate(row: VodRow): Long? = added?.dateOf(row)

    /** The newest films or series, newest first. */
    private suspend fun recentlyAdded(kind: String): List<VodRow> {
        val store = added ?: return emptyList()
        // Only ids and keys are read for every title (a hundred thousand full rows would take seconds
        // on a TV box); each date is looked up once and sorted as plain numbers, newest first.
        var titles = LongArray(KEYS_AT_A_TIME)
        var dates = LongArray(KEYS_AT_A_TIME)
        var count = 0
        var after = 0L
        while (true) {
            val page = db.channels().addedKeys(kind, after, KEYS_AT_A_TIME)
            if (count + page.size > titles.size) {
                titles = titles.copyOf(titles.size * 2)
                dates = dates.copyOf(dates.size * 2)
            }
            for (key in page) {
                titles[count] = key.id
                dates[count++] = store.dateOf(key.playlistId, key.kind, key.remoteId, key.url) ?: 0L
            }
            if (page.size < KEYS_AT_A_TIME) break
            after = page.last().id
        }
        dates = dates.copyOf(count)
        val order = LongArray(count)
        sortNewestFirst(order, dates)
        // Then the full rows of the newest, a batch at a time. M3U episodes are gathered under their
        // show (dated by its newest episode, which comes first), so a batch may give fewer shows.
        val result = ArrayList<VodRow>(RECENT_LIMIT)
        val seenShows = HashSet<String>()
        var next = 0
        while (result.size < RECENT_LIMIT && next < order.size) {
            val ids = (next until minOf(next + RECENT_BATCH, order.size)).map { titles[order[it].toInt()] }
            next += ids.size
            val byId = db.channels().vodRows(ids).associateBy { it.id }
            for (id in ids) {
                val row = byId[id] ?: continue
                if (row.kind == ChannelEntity.KIND_SERIES && row.remoteId == null) {
                    val show = asShow(row)
                    if (!seenShows.add("${row.playlistId}|${EpisodeNames.showKey(show.name)}")) continue
                    result += show
                } else {
                    result += row
                }
                if (result.size >= RECENT_LIMIT) break
            }
        }
        return result
    }

    /** Fills [order] with the positions in [dates], newest first; equal dates stay in their order. */
    private fun sortNewestFirst(order: LongArray, dates: LongArray) {
        // Packed into one number each (date in the top bits, position below), so a plain sort does it.
        val n = order.size
        val packed = LongArray(n) { i -> ((dates[i].coerceIn(0L, 0x7FFFFFFFL)) shl 31) or ((0x7FFFFFFFL - i).coerceAtLeast(0L)) }
        packed.sort()
        for (i in 0 until n) order[i] = 0x7FFFFFFFL - (packed[n - 1 - i] and 0x7FFFFFFFL)
    }

    suspend fun inGroup(kind: String, group: String?): List<VodRow> = withContext(Dispatchers.IO) {
        checkStamp()
        val key = "i|$kind|$group"
        (lists.fresh(key) as? TitleList)?.let { return@withContext it.rows }
        val started = android.os.SystemClock.uptimeMillis()
        val (stamp, list) = unbroken(::currentStamp) { fromReady(kind, group) ?: gathered(readGroup(kind, group)) }
        app.tvplayer.ui.components.Timing.note("Category read", "${list.rows.size} titles in ${android.os.SystemClock.uptimeMillis() - started} ms")
        // (Recently added is short, and where the sections open: it's always kept.)
        lists.put(stamp, key, list, titles = if (group == RECENTLY_ADDED) null else list.rows.size + list.versions.values.sumOf { it.size })
        list.rows
    }

    private suspend fun readGroup(kind: String, group: String?): List<VodRow> = when {
        group == RECENTLY_ADDED -> recentlyAdded(kind)
        kind == ChannelEntity.KIND_SERIES -> showsIn(db.channels().inGroup(kind, group))
        else -> db.channels().inGroup(kind, group)
    }

    /** [readGroup] by name alone: neither pictures nor addresses, which are most of what's read. */
    private suspend fun namesIn(kind: String, group: String?): List<VodRow> {
        if (group == RECENTLY_ADDED) return recentlyAdded(kind)
        val rows = db.channels().namesInGroup(kind, group).map { VodRow(it.id, it.playlistId, kind, it.name, "", null, "", it.remoteId, null, null) }
        return if (kind == ChannelEntity.KIND_SERIES) showsIn(rows) else rows
    }

    // ---- Categories worked out beforehand ----

    @Volatile private var ready: ReadyLists? = null

    /** The state of the playlists there's known to be nothing kept for (yet). */
    @Volatile private var noneReadyFor: Long? = null
    private val readyLock = Mutex()
    private val readyFile = keptIn?.let { java.io.File(it, "ready-lists.bin") }

    /** The categories as worked out for the playlists as they are now, if they have been. */
    private suspend fun readyLists(): ReadyLists? {
        val stamp = currentStamp()
        ready?.let { if (it.stamp == stamp) return it }
        val file = readyFile ?: return null
        if (noneReadyFor == stamp) return null
        return readyLock.withLock {
            ready?.let { if (it.stamp == stamp) return@withLock it }
            if (noneReadyFor == stamp) return@withLock null
            val kept = ReadyLists.read(file, keptStamp(stamp), build)?.at(stamp)
            if (kept == null) noneReadyFor = stamp else ready = kept
            kept
        }
    }

    /**
     * Works out every category of films and series, once after the playlists change, so each opens at once
     * however long it is. A category at a time: [pause] is waited for before each.
     */
    suspend fun prepareLists(pause: suspend () -> Unit = {}) = withContext(Dispatchers.IO) {
        if (readyFile == null || readyLists() != null) return@withContext
        val stamp = currentStamp()
        val started = android.os.SystemClock.uptimeMillis()
        var busy = 0L
        var gone = 0
        val kinds = LinkedHashMap<String, List<ReadyLists.Category>>()
        for (kind in listOf(ChannelEntity.KIND_MOVIE, ChannelEntity.KIND_SERIES)) {
            kinds[kind] = readGroups(kind).map { group ->
                pause()
                val from = android.os.SystemClock.uptimeMillis()
                val list = gathered(namesIn(kind, group.groupName), remember = false)
                // (Changed meanwhile: begun again for the new, by whoever asks next.)
                if (currentStamp() != stamp) return@withContext
                busy += android.os.SystemClock.uptimeMillis() - from
                // (Everything's read through once: the database lets go of what it kept of it as it goes.)
                gone += list.rows.size
                if (gone > ROWS_AT_A_TIME) {
                    gone = 0
                    android.database.sqlite.SQLiteDatabase.releaseMemory()
                }
                ReadyLists.Category.of(group.groupName, group.count, list.rows.map { it.id }, list.versions.values.map { all -> all.map { it.id } })
                    ?: return@withContext
            }
        }
        val made = ReadyLists(stamp, kinds)
        ready = made
        attempt { made.at(keptStamp(stamp)).write(readyFile, build) }
        android.database.sqlite.SQLiteDatabase.releaseMemory()
        app.tvplayer.ui.components.Timing.note(
            "Categories made ready", "${kinds.values.sumOf { it.size }} in $busy ms of work, over ${(android.os.SystemClock.uptimeMillis() - started) / 1000} s",
        )
    }

    /** Whether a category is long enough to be worth starting with its first titles, the rest a moment behind. */
    suspend fun opensInTwo(kind: String, group: String?): Boolean = withContext(Dispatchers.IO) { (readyLists()?.category(kind, group)?.shown?.size ?: 0) > PICKED_OUT }

    /** A category's titles ([most]: only the first so many) as worked out beforehand; null if they haven't been. */
    private suspend fun fromReady(kind: String, group: String?, most: Int = Int.MAX_VALUE): TitleList? {
        val category = readyLists()?.category(kind, group) ?: return null
        val shown = if (most < category.shown.size) category.shown.copyOf(most) else category.shown
        val copies = category.copiesOf(shown.toHashSet())
        // A long list is read as it's stored, which is quicker than picking out each title.
        val rows = if (shown.size > PICKED_OUT && group != RECENTLY_ADDED) {
            db.channels().inGroup(kind, group)
        } else {
            (shown.toList() + copies.values.flatMap { it.asList() }).distinct().chunked(500).flatMap { ids -> db.channels().vodRows(ids.map { it.toLong() }) }
        }
        val byId = HashMap<Int, VodRow>(rows.size * 2)
        for (row in rows) byId[row.id.toInt()] = if (kind == ChannelEntity.KIND_SERIES) asShow(row) else row
        // (Any that's gone means the playlists have just changed: worked out afresh instead.)
        val titles = shown.map { byId[it] ?: return null }
        val versions = HashMap<Long, List<VodRow>>(copies.size * 2)
        for ((id, all) in copies) versions[id.toLong()] = all.map { byId[it] ?: return null }
        return TitleList(titles, versions, gatherings.incrementAndGet())
    }

    /** The first [count] titles of a category, if they're ready to be read by themselves (null if not). */
    suspend fun startOfGroup(kind: String, group: String?, count: Int): List<VodRow>? = withContext(Dispatchers.IO) {
        checkStamp()
        val key = "f|$kind|$group|$count"
        (lists.fresh(key) as? TitleList)?.let { return@withContext it.rows }
        val (stamp, list) = unbroken(::currentStamp) { fromReady(kind, group, count) }
        if (list != null) lists.put(stamp, key, list, titles = list.rows.size)
        list?.rows
    }

    /**
     * The first [count] titles of a category, for a row of them, without reading and keeping the whole of it.
     * Copies are gathered from the start of the category only, so a better copy much further down isn't found.
     */
    suspend fun firstInGroup(kind: String, group: String?, count: Int): List<VodRow> = withContext(Dispatchers.IO) {
        checkStamp()
        if (group == RECENTLY_ADDED) return@withContext inGroup(kind, group).take(count)
        (lists.fresh("i|$kind|$group") as? TitleList)?.let { return@withContext it.rows.take(count) }
        val key = "f|$kind|$group|$count"
        (lists.fresh(key) as? TitleList)?.let { return@withContext it.rows }
        startOfGroup(kind, group, count)?.let { return@withContext it }
        // Read whole, as a title stands where its best copy is, and that can be anywhere in the category; only
        // the row itself is kept.
        val (stamp, rows) = unbroken(::currentStamp) { db.channels().inGroup(kind, group) }
        val whole = gathered(if (kind == ChannelEntity.KIND_SERIES) showsIn(rows) else rows)
        val first = whole.rows.take(count)
        val ids = first.mapTo(HashSet()) { it.id }
        lists.put(stamp, key, TitleList(first, whole.versions.filterKeys { it in ids }, whole.order), titles = first.size)
        first
    }

    /** The versions of titles shown outside a category (search, the library's rows), by the id of the one shown. */
    private class Versions(val rows: List<VodRow>, val order: Long)

    private val versions = object : LinkedHashMap<Long, Versions>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Versions>?) = size > VERSIONS_KEPT
    }
    private val gatherings = java.util.concurrent.atomic.AtomicLong()

    /**
     * Films or series with copies of the same title in other qualities or languages shown once, as the
     * best version (English, best quality); the others are kept for its page ([versionsOf]).
     */
    fun gatherVersions(rows: List<VodRow>): List<VodRow> {
        val list = gathered(rows)
        synchronized(versions) { list.versions.forEach { (id, all) -> versions[id] = Versions(all, list.order) } }
        return list.rows
    }

    init {
        // A copy has moved from one film to another: no list read before then is right.
        fixes?.onChange = {
            synchronized(versions) { versions.clear() }
            checkStamp()
        }
    }

    private fun gathered(rows: List<VodRow>, remember: Boolean = true): TitleList {
        val started = android.os.SystemClock.uptimeMillis()
        // Films with films and series with series; live channels are left as they are.
        val shown = HashSet<Long>()
        val several = HashMap<Long, List<VodRow>>()
        for (kind in listOf(ChannelEntity.KIND_MOVIE, ChannelEntity.KIND_SERIES)) {
            VodVersions.gather(rows.filter { it.kind == kind }, remember) { it.name }.forEach { (best, all) ->
                if (all.size > 1) several[best.id] = all
                shown += best.id
            }
        }
        val titles = rows.filter { it.kind == ChannelEntity.KIND_LIVE || it.id in shown }
        app.tvplayer.ui.components.Timing.note("Versions gathered", "${rows.size} titles in ${android.os.SystemClock.uptimeMillis() - started} ms")
        return TitleList(titles, several, gatherings.incrementAndGet())
    }

    /** The versions known for [row] from a list it was shown in, the latest (empty when it has no others). */
    fun versionsKnown(row: VodRow): List<VodRow> {
        var latest = synchronized(versions) { versions[row.id] }
        lists.forEach { list ->
            if (list is TitleList && list.order > (latest?.order ?: 0L)) {
                list.versions[row.id]?.let { latest = Versions(it, list.order) }
            }
        }
        return latest?.rows.orEmpty()
    }

    /**
     * Every version of [row]'s title in the playlists, best first (English, best quality), [row] among
     * them: from the list it was shown in, else found by its name.
     */
    suspend fun versionsOf(row: VodRow): List<VodRow> = withContext(Dispatchers.IO) {
        versionsKnown(row).takeIf { it.isNotEmpty() }?.let { return@withContext it }
        val name = VodVersions.shown(row.name)
        val key = VodVersions.key(row.name)
        val found = runCatching { search(name.title, gather = false) }.getOrDefault(emptyList())
            .filter { it.kind == row.kind && VodVersions.key(it.name) == key }
        val same = found.filter { other ->
            val otherYear = VodVersions.shown(other.name).year
            name.year == null || otherYear == null || otherYear == name.year
        }
        // A row from before a playlist was refreshed (a suggestion kept since, say) has an old number: it's the
        // same copy as one of these, not another one.
        val all = VodVersions.best((same.filter { it.id == row.id || !sameCopy(it, row) } + row).distinctBy { it.id }) { it.name }
        if (all.size > 1) {
            val order = gatherings.incrementAndGet()
            synchronized(versions) { all.forEach { versions[it.id] = Versions(all, order) } }
        }
        all
    }

    /** Whether two rows are one playlist's same film or series, stored at different times. */
    private fun sameCopy(a: VodRow, b: VodRow): Boolean = a.playlistId == b.playlistId && when {
        a.kind != ChannelEntity.KIND_SERIES -> a.url == b.url
        a.remoteId != null || b.remoteId != null -> a.remoteId == b.remoteId
        // Listed episode by episode: one show each ([showsIn]), whichever episode stands for it.
        else -> EpisodeNames.showKey(a.name) == EpisodeNames.showKey(b.name)
    }

    /** Sport found last time, if it's less than 15 minutes old. */
    fun cachedSport(): List<SportEvent>? {
        // (Not from before a playlist changed: the channels in it have new numbers.)
        val found = sportFound?.takeIf { lists.isAt(it.stamp) } ?: return null
        val now = System.currentTimeMillis()
        // Drop events that have finished since.
        return if (now - found.at < SPORT_FRESH_MILLIS) found.events.filter { it.stop > now } else null
    }

    companion object {
        /** The "Recently added" category in Films and Series (a name no playlist will use). */
        const val RECENTLY_ADDED = "\u0001recently-added"

        /** How many titles "Recently added" shows. */
        const val RECENT_LIMIT = 200

        /** How many matches are read before quality copies and episodes are gathered up. */
        private const val SEARCH_LIMIT = 300
        private const val RECENT_BATCH = 400

        /** Up to this many titles are picked out by number; for more, the whole category is read. */
        private const val PICKED_OUT = 400
        private const val NOWHERE = -1L
        private const val NAMES_AT_A_TIME = 4_000
        private const val KEYS_AT_A_TIME = 4_000
        private const val ROWS_AT_A_TIME = 2_000
        private const val PROGRAMMES_AT_A_TIME = 2_000

        /** Three days of this many guide channels come to a couple of thousand programmes. */
        private const val GUIDE_CHANNELS_AT_A_TIME = 25

        /** How many titles' versions are remembered from outside the categories, and when memory is short. */
        private const val VERSIONS_KEPT = 2_000
        private const val VERSIONS_KEPT_SHORT = 300

        /** As many as [app.tvplayer.data.db.ProgrammeDao.titled] gives. */
        private const val TITLED_MOST = 500
        private const val HOUR = 3_600_000L
        private const val SPORT_FRESH_MILLIS = 15 * 60_000L

        /**
         * One entry per show. M3U playlists list each episode separately ("Hollow Fen S01 E03"); those are
         * gathered under the show's name, and opening it lists the episodes. Xtream series are already whole.
         */
        fun showsIn(rows: List<VodRow>): List<VodRow> {
            val seen = HashSet<String>()
            return rows.mapNotNull { row ->
                val show = asShow(row)
                val key = "${row.playlistId}|${EpisodeNames.showKey(show.name)}"
                if (row.kind == ChannelEntity.KIND_SERIES && row.remoteId == null && !seen.add(key)) null else show
            }
        }

        /** An M3U episode entry renamed as its show; anything else unchanged. */
        fun asShow(row: VodRow): VodRow {
            if (row.kind != ChannelEntity.KIND_SERIES || row.remoteId != null) return row
            val episode = EpisodeNames.parse(row.name) ?: return row
            return row.copy(name = episode.show)
        }
    }

    /** Films and episodes started but not finished, most recent first. */
    /**
     * Saved positions, for Carry on watching. A film saves its place every few seconds while it
     * plays; Home only needs to hear about it when the minutes left change, not every save.
     */
    val continueWatching: Flow<List<ProgressEntity>> = db.progress().observeRecent()
        .onEach { list -> recentPlaces = list.associateBy { it.url } }
        .distinctUntilChanged { old, new ->
            old.size == new.size && old.zip(new).all { (a, b) ->
                a.url == b.url && a.positionMs / 60_000 == b.positionMs / 60_000 && a.durationMs == b.durationMs
            }
        }

    @Volatile private var recentPlaces: Map<String, ProgressEntity> = emptyMap()

    /**
     * Places being saved (or cleared: no [place]) that the database hasn't taken yet. It takes one save at a
     * time, and a playlist or guide being stored can keep the rest waiting: a film stopped and opened again
     * meanwhile carries on from here, not from where it was before.
     */
    private class Saving(val place: ProgressEntity?)

    private val saving = java.util.concurrent.ConcurrentHashMap<String, Saving>()

    /** Where a film or episode watched lately was left, without waiting (null: not lately, or not at all). */
    fun knownPlace(url: String): ProgressEntity? {
        val now = saving[url]
        return if (now != null) now.place else recentPlaces[url]
    }

    suspend fun progressFor(url: String): ProgressEntity? {
        val now = saving[url]
        return if (now != null) now.place else db.progress().get(url)
    }

    /** Saved positions for any of [urls] (a series' episodes). */
    suspend fun progressFor(urls: List<String>): List<ProgressEntity> {
        // (Looked at before the database: one that gets there in between is then still found.)
        val now = urls.distinct().mapNotNull { url -> saving[url]?.let { url to it } }.toMap()
        val saved = urls.chunked(500).flatMap { db.progress().getAll(it) }
        return if (now.isEmpty()) saved else saved.filter { it.url !in now } + now.values.mapNotNull { it.place }
    }

    /** (A place saved without a length, as what's playing hadn't loaded, keeps the length known before.) */
    suspend fun saveProgress(progress: ProgressEntity) = store(progress.url, progress) {
        val length = if (progress.durationMs > 0) progress.durationMs else db.progress().get(progress.url)?.durationMs ?: 0L
        db.progress().save(progress.copy(durationMs = length))
    }

    suspend fun clearProgress(url: String) = store(url, null) { db.progress().delete(url) }

    private suspend fun store(url: String, place: ProgressEntity?, write: suspend () -> Unit) {
        val mine = Saving(place)
        saving[url] = mine
        try {
            // Seen through even if the screen that asked has gone, however long the database is busy.
            withContext(NonCancellable) { write() }
        } finally {
            // (Unless a later place is waiting by now.)
            saving.remove(url, mine)
        }
    }

    /** Takes a channel off Recent channels (it comes back next time it's watched). */
    suspend fun forgetWatched(key: String) = db.history().remove(key)

    /**
     * Lets go of what can be read again, as Skyfall is in the background and the box is short of memory:
     * Android then has less reason to close it. (The channel list and Home's own rows are kept, and so is what
     * the screen left open may be showing: the category looked at last, and the latest titles' versions.)
     */
    fun giveBack() {
        searchIndex = null
        lists.giveBack()
        synchronized(versions) {
            val oldest = versions.entries.iterator()
            while (versions.size > VERSIONS_KEPT_SHORT && oldest.hasNext()) {
                oldest.next()
                oldest.remove()
            }
        }
        VodVersions.giveBack()
    }

    /**
     * Every name, condensed for matching (see [SearchText]), kept until a playlist changes. (A TV guide
     * downloaded again changes no names, so it isn't made again for that.)
     */
    @Volatile private var searchIndex: Pair<Long, SavedNames>? = null
    private val searchIndexing = Mutex()

    private suspend fun searchIndex(): SavedNames {
        val stamp = currentStamp()
        searchIndex?.let { (at, index) -> if (at == stamp) return index }
        // One at a time: whoever else asks waits for the one being made, rather than starting another.
        return searchIndexing.withLock {
            val now = currentStamp()
            searchIndex?.let { (at, index) -> if (at == now) return index }
            // Out of date (its numbers are gone), and as large as the new one: let go before that's made.
            searchIndex = null
            // Finished even if the search that asked has been typed over: the next letter's needs it just the
            // same, and would only start again.
            withContext(NonCancellable) {
                val file = keptIn?.let { java.io.File(it, "names.bin") }
                val started = android.os.SystemClock.uptimeMillis()
                val kept = file?.let { SavedNames.read(it, keptStamp(now), build) }?.let { now to it }
                val found = kept ?: unbroken(::currentStamp) { readNames() }
                searchIndex = found
                app.tvplayer.ui.components.Timing.note(
                    "Names for searching", "${found.second.ids.size} ${if (kept != null) "read back" else "made"} in ${android.os.SystemClock.uptimeMillis() - started} ms",
                )
                if (kept == null && file != null) attempt { found.second.write(file, keptStamp(found.first), build) }
                found.second
            }
        }
    }

    /** Read a few thousand at a time, in the order they were stored, straight into the index's lists. */
    private fun readNames(): SavedNames {
        var ids = LongArray(NAMES_AT_A_TIME)
        var kinds = ByteArray(NAMES_AT_A_TIME)
        val names = ArrayList<String>()
        val raw = ArrayList<String>()
        var after = 0L
        while (true) {
            val page = db.channels().searchNamesBlocking(after, NAMES_AT_A_TIME)
            if (raw.size + page.size > ids.size) {
                ids = ids.copyOf(ids.size * 2)
                kinds = kinds.copyOf(kinds.size * 2)
            }
            for (row in page) {
                ids[raw.size] = row.id
                // Live channels first, then films, then series, as results are listed.
                kinds[raw.size] = when (row.kind) { ChannelEntity.KIND_LIVE -> 0; ChannelEntity.KIND_MOVIE -> 1; else -> 2 }
                names += SearchText.condense(row.name)
                raw += row.name
            }
            if (page.size < NAMES_AT_A_TIME) break
            after = page.last().id
        }
        return SavedNames(ids.copyOf(raw.size), kinds.copyOf(raw.size), names.toTypedArray(), raw.toTypedArray())
    }

    /** Gets the names ready for searching in the background, so the first search is quick. */
    suspend fun prepareSearch() = withContext(Dispatchers.IO) { runCatching { searchIndex() }; Unit }

    /**
     * Channels, films and series matching [text], however it's spaced or punctuated ("spiderman" finds
     * "Spider-Man"; see [SearchText]). Live channels first, then films, then series; within each, names
     * starting with the search first, then shorter names. Quality copies of a channel appear once.
     */
    suspend fun search(text: String, gather: Boolean = true): List<VodRow> = withContext(Dispatchers.IO) {
        val query = SearchText.Query(text)
        if (!query.usable) return@withContext emptyList()
        val index = searchIndex()
        val live = ArrayList<Long>()
        val titles = IntArray(index.ids.size)
        var titleCount = 0
        for (i in index.ids.indices) {
            // Another letter typed: this search isn't wanted any more.
            if (i and 0xFFF == 0) coroutineContext.ensureActive()
            val rank = SearchText.rank(index.names[i], query)
            if (rank == 0) continue
            // Channels, packed for sorting: how well it matched, then length, then where it was stored.
            if (index.kinds[i].toInt() == 0) live += ((7L - rank) shl 56) or (index.names[i].length.toLong().coerceAtMost(0xFFFF) shl 40) or i.toLong()
            else titles[titleCount++] = i
        }
        live.sort()
        // Films and series by their tidy title, so "From" itself comes before every title with "from" in it,
        // whether it's a film or a series.
        val context = coroutineContext
        val best = SearchPick.titles(titles.copyOf(titleCount), index.names, { VodVersions.title(index.raw[it]) }, query, SEARCH_LIMIT) { context.ensureActive() }
        // The best of the channels and the best of the titles (many channels matching can't crowd titles out).
        val chosen = live.take(SEARCH_LIMIT).map { index.ids[(it and 0xFFFFFFFFFFL).toInt()] } + best.map { index.ids[it] }
        val rows = chosen.chunked(500).flatMap { db.channels().vodRows(it) }.associateBy { it.id }
        chosen.mapNotNull { rows[it] }
            .distinctBy {
                when {
                    it.kind != ChannelEntity.KIND_LIVE -> it.id.toString()
                    // Joined across providers: the same channel once, whichever provider it's from.
                    linkProviders -> it.variantKey
                    else -> "${it.playlistId}|${it.variantKey}"
                }
            }
            // M3U episodes of one show appear once, as the show.
            .let { showsIn(it) }
            // Copies of the same film or series in other qualities appear once, as the best version.
            .let { if (gather) gatherVersions(it) else it }
            // Up to 100 of each, so lots of matching channels never push the films and series off the end.
            .let { all -> all.filter { it.kind == ChannelEntity.KIND_LIVE }.take(100) + all.filter { it.kind != ChannelEntity.KIND_LIVE }.take(100) }
    }

    /**
     * Of the ways voice search heard something (most likely first), the one that finds the most in the
     * playlists: "the wire" over "the why are", say. If none finds anything, the most likely.
     */
    suspend fun bestHeard(heard: List<String>): String? {
        val choices = heard.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (choices.size <= 1) return choices.firstOrNull()
        // The first that some name begins with, the provider's marks aside, else the first with anything at all.
        var anything: String? = null
        for (choice in choices) {
            val results = search(choice)
            if (results.isEmpty()) continue
            val query = SearchText.Query(choice)
            if (results.any { SearchPick.begins(it.name, live = it.kind == ChannelEntity.KIND_LIVE, query) }) return choice
            if (anything == null) anything = choice
        }
        return anything ?: choices.first()
    }

    /** Favourites, by channel key; one saved under another provider's copy counts for the joined channel. */
    val favouriteKeys: Flow<Set<String>> = kotlinx.coroutines.flow.combine(db.favourites().observeKeys(), aliasState) { keys, alias ->
        keys.flatMap { listOfNotNull(it, alias[it]) }.toSet()
    }

    suspend fun toggleFavourite(key: String) {
        // The channel's key and any other provider's key now joined into it.
        val keys = listOf(key) + aliasState.value.filterValues { it == key }.keys
        if (keys.any { db.favourites().count(it) > 0 }) {
            keys.forEach { db.favourites().remove(it) }
        } else {
            db.favourites().add(FavouriteEntity(key, System.currentTimeMillis()))
        }
    }

}

/** One sporting event in the guide, with every channel showing it. */
data class SportEvent(
    val kind: SportKind,
    val title: String,
    val start: Long,
    val stop: Long,
    /** Marked live in the guide (rather than a replay or highlights). */
    val live: Boolean,
    val description: String?,
    val channels: List<LineupChannel>,
)
