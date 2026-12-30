package app.tvplayer.data

import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.async
import app.tvplayer.core.backup.PlaylistBackup
import app.tvplayer.player.CatchupPlan
import java.time.ZoneOffset
import java.time.ZoneId
import app.tvplayer.player.VodItem
import app.tvplayer.core.live.LineupChannel
import app.tvplayer.core.catchup.CatchupWindow
import app.tvplayer.core.catchup.CatchupException
import app.tvplayer.core.catchup.Catchup
import app.tvplayer.core.vod.EpisodeNames
import app.tvplayer.core.channels.ChannelVariants
import app.tvplayer.core.guide.ChannelRef
import app.tvplayer.core.guide.EpgMatcher
import app.tvplayer.core.guide.GuideChannel
import app.tvplayer.core.guide.GuideSpool
import app.tvplayer.core.guide.XmltvParser
import app.tvplayer.core.playlist.M3uParser
import app.tvplayer.core.playlist.RefreshRules
import app.tvplayer.core.xtream.XtreamAccount
import app.tvplayer.core.xtream.XtreamException
import app.tvplayer.core.xtream.XtreamParser
import app.tvplayer.core.xtream.XtreamUrls
import app.tvplayer.data.db.AppDatabase
import app.tvplayer.data.db.ChannelEntity
import app.tvplayer.data.db.KindCount
import app.tvplayer.data.db.MatchRow
import app.tvplayer.data.db.PlaylistEntity
import app.tvplayer.data.db.ProgrammeEntity
import app.tvplayer.data.db.VodRow
import java.io.IOException
import java.io.InputStream
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.UnknownHostException
import java.util.concurrent.Callable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

data class Episode(
    val season: Int,
    val number: Int,
    val title: String,
    val url: String,
    val plot: String?,
    val durationSecs: Int?,
)

data class SeriesDetails(val plot: String?, val episodes: List<Episode>)

/** Where an import has got to, for the Settings screen to show. */
sealed interface ImportState {
    data object Idle : ImportState
    data class Working(val playlistName: String, val step: String, val count: Int) : ImportState
    data class Done(
        val playlistName: String,
        val live: Int,
        val movies: Int,
        val series: Int,
        val programmes: Int,
        /** Set when the channels came in but the TV guide did not. */
        val guideNote: String? = null,
    ) : ImportState
    data class Failed(val message: String) : ImportState
}

/**
 * Adds, refreshes and removes playlists, and brings in their TV guides.
 *
 * Imports run in the app-wide [scope], so they carry on if the user leaves the Settings screen.
 * Rows go into the database in batches as they are parsed; the full list is never held in memory.
 * Everything is downloaded before the database is touched, and what couldn't be (the films, say) stays as it
 * was: a refresh never loses what a playlist had because its provider hiccuped (see [RefreshRules]).
 * A guide that fails to download never undoes a successful channel import.
 */
class PlaylistRepository(
    private val db: AppDatabase,
    private val http: OkHttpClient,
    private val scope: CoroutineScope,
    /** When films and series were added, for "Recently added". */
    private val added: AddedDatesStore? = null,
    /** Where downloaded guides wait to be read, and what each guide was last time (to skip unchanged ones). */
    private val guideDir: java.io.File? = null,
    /** Where each provider's time zone is kept, so catch-up needn't ask for it before starting. */
    private val zonesFile: java.io.File? = null,
    /** Films the viewer has said the provider names wrongly. */
    private val fixes: TitleFixes? = null,
) {
    /** Each playlist's guide fingerprint last stored, and when its guide was last checked. */
    private val guideMarks = java.util.Properties()
    private val guideMarksFile get() = guideDir?.let { java.io.File(it, "guides.properties") }

    init {
        runCatching { guideMarksFile?.takeIf { it.exists() }?.inputStream()?.use(guideMarks::load) }
    }

    private fun saveGuideMarks() = synchronized(guideMarks) {
        runCatching {
            guideDir?.mkdirs()
            guideMarksFile?.outputStream()?.use { guideMarks.store(it, null) }
        }
    }

    /** When [playlist]'s guide was last downloaded or found unchanged. */
    private fun guideCheckedAt(playlist: PlaylistEntity): Long =
        maxOf(playlist.guideRefreshedAt ?: 0L, mark("checked.${playlist.id}") ?: 0L)

    private fun mark(key: String): Long? = guideMarks.getProperty(key)?.toLongOrNull()

    private fun setMark(key: String, value: Long?) {
        if (value == null) guideMarks.remove(key) else guideMarks.setProperty(key, value.toString())
    }

    /** Playlists being removed: gone from the list straight away while their rows are cleared out. */
    val removing = kotlinx.coroutines.flow.MutableStateFlow<Set<Long>>(emptySet())

    val playlists: Flow<List<PlaylistEntity>> =
        kotlinx.coroutines.flow.combine(db.playlists().observeAll(), removing) { all, gone -> all.filter { it.id !in gone } }

    /** Every playlist, read now (call off the main thread). */
    fun allBlocking(): List<PlaylistEntity> = db.playlists().getAllBlocking()

    /** A handful of live channels for the Home screen. */
    val firstLiveChannels: Flow<List<ChannelEntity>> = db.channels().observeFirstLive(60)

    private val state = MutableStateFlow<ImportState>(ImportState.Idle)
    val importState: StateFlow<ImportState> = state.asStateFlow()

    fun addXtream(name: String, server: String, username: String, password: String) = runJob {
        val account = XtreamAccount(server, username.trim(), password.trim())
        val label = name.trim().ifEmpty { hostOf(account.baseUrl) }
        state.value = ImportState.Working(label, "Signing in", 0)

        val auth = XtreamParser.parseAuth(fetchText(XtreamUrls.api(account)))
        if (!auth.authorised) throw XtreamException("The server rejected that username or password.")

        val id = db.playlists().insertBlocking(
            PlaylistEntity(
                name = label,
                type = PlaylistEntity.TYPE_XTREAM,
                address = account.baseUrl,
                username = account.username,
                password = account.password,
                guideUrls = XtreamUrls.guide(account),
                addedAt = System.currentTimeMillis(),
                accountStatus = auth.status,
                expiresAt = auth.expiresAtSeconds?.times(1000),
            ),
        )
        importNew(id)
    }

    fun addM3u(name: String, link: String) = runJob {
        val address = link.trim()
        val label = name.trim().ifEmpty { hostOf(address) }
        state.value = ImportState.Working(label, "Downloading", 0)

        val id = db.playlists().insertBlocking(
            PlaylistEntity(
                name = label,
                type = PlaylistEntity.TYPE_M3U,
                address = address,
                addedAt = System.currentTimeMillis(),
            ),
        )
        importNew(id)
    }

    /**
     * Changes a playlist's details (a new address or password from the provider) and loads it again, keeping
     * its favourites, history and places. If the new details don't work, the old ones stay.
     */
    fun edit(playlistId: Long, name: String, address: String, username: String, password: String) = runJob {
        val old = db.playlists().getBlocking(playlistId) ?: throw IOException("That playlist no longer exists.")
        val label = name.trim().ifEmpty { old.name }
        state.value = ImportState.Working(label, "Checking", 0)
        val new = if (old.type == PlaylistEntity.TYPE_XTREAM) {
            val account = XtreamAccount(address, username.trim(), password.trim())
            val auth = XtreamParser.parseAuth(fetchText(XtreamUrls.api(account)))
            if (!auth.authorised) throw XtreamException("The server rejected that username or password.")
            old.copy(
                name = label, address = account.baseUrl, username = account.username, password = account.password,
                guideUrls = XtreamUrls.guide(account), accountStatus = auth.status, expiresAt = auth.expiresAtSeconds?.times(1000),
            )
        } else {
            old.copy(name = label, address = address.trim())
        }
        // Only its name changed: nothing to download.
        if (new.address == old.address && new.username == old.username && new.password == old.password) {
            db.playlists().updateBlocking(old.copy(name = label))
            return@runJob ImportState.Idle
        }
        // (The new details are saved with what they bring in, so if they don't work the old ones never left.)
        // The same provider's lists: any that won't load are a hiccup, and the edit fails as a whole. Another
        // provider's: what it hasn't got is left out, as for a new playlist (the old one's titles can't play).
        val result = importInto(new, if (hostOf(new.address) == hostOf(old.address)) Missing.FAIL else Missing.LEAVE_OUT)
        // (Episodes fetched before have the old details in their addresses.)
        seriesCache.evictAll()
        result
    }

    fun refresh(playlistId: Long) = runJob {
        importInto(db.playlists().getBlocking(playlistId) ?: throw IOException("That playlist no longer exists."), Missing.KEEP)
    }

    /**
     * Adds playlists from a backup (any already here are kept as they are) and loads them one after
     * another. [onDone] gets each backup playlist's id here, in the same order; this returns once it has run
     * (straight away, even while another playlist is being loaded), with the new ones still loading.
     */
    suspend fun restore(backups: List<PlaylistBackup>, onDone: (List<Long>) -> Unit) {
        // In the app-wide scope: leaving the screen that asked mustn't leave a backup half restored.
        val adding = scope.async(Dispatchers.IO, start = CoroutineStart.LAZY) {
            // (One on its way out isn't here any more: it's added afresh.)
            val existing = db.playlists().getAllBlocking().filter { it.id !in removing.value }
            val ids = backups.map { backup ->
                existing.firstOrNull { it.address == backup.address && it.username == backup.username }?.id
                    ?: db.playlists().insertBlocking(
                        PlaylistEntity(
                            name = backup.name,
                            type = backup.type,
                            address = backup.address,
                            username = backup.username,
                            password = backup.password,
                            guideUrls = backup.guideUrls,
                            addedAt = System.currentTimeMillis(),
                        ),
                    )
            }
            onDone(ids)
            ids
        }
        runJob {
            var last: ImportState = ImportState.Idle
            var failed: Exception? = null
            for ((index, id) in kotlinx.coroutines.runBlocking { adding.await() }.withIndex()) {
                // Here and loaded already (or taken away again meanwhile).
                val playlist = db.playlists().getBlocking(id) ?: continue
                if (playlist.refreshedAt != null) continue
                try {
                    last = importNew(id)
                } catch (e: Exception) {
                    failed = failed ?: IOException("${backups[index].name}: ${explain(e)}")
                }
            }
            failed?.let { throw it }
            last
        }
        adding.await()
    }

    /** What [upkeep] would do for a playlist now. */
    private enum class Due { RELOAD, GUIDE }

    /** When each playlist's own reload was last tried: one that fails isn't tried again at every turn. */
    private val reloadTried = java.util.concurrent.ConcurrentHashMap<Long, Long>()

    private fun due(playlist: PlaylistEntity, maxAgeHours: Int): Due? {
        if (playlist.id in removing.value) return null
        val now = System.currentTimeMillis()
        // Never loaded: being added now (it's looked at again once that's done), or Skyfall was closed half-way.
        val refreshed = playlist.refreshedAt ?: return if (now - (reloadTried[playlist.id] ?: 0L) > TRY_AGAIN) Due.RELOAD else null
        val partly = mark("partly.${playlist.id}")
        val old = now - refreshed > maxAgeHours * 3_600_000L || (partly != null && now - partly > PARTLY_AGAIN)
        if (maxAgeHours > 0 && old && now - (reloadTried[playlist.id] ?: 0L) > TRY_AGAIN) return Due.RELOAD
        if (playlist.guideUrls.isBlank()) return null
        val failures = mark("failures.${playlist.id}") ?: 0L
        val guideDue = if (failures == 0L) {
            now - guideCheckedAt(playlist) > GUIDE_MAX_AGE
        } else {
            // The last try failed: again within the hour, but not for ever.
            now - (mark("tried.${playlist.id}") ?: 0L) > if (failures <= 3) TRY_AGAIN else GUIDE_MAX_AGE
        }
        return if (guideDue) Due.GUIDE else null
    }

    /**
     * Brings playlists and guides up to date, quietly, one after another and each once: a playlist older than
     * [maxAgeHours] is loaded again, which brings its guide (0: never); otherwise its guide is, if that's over
     * 12 hours old. [ready] is waited for before each, and told whether that playlist's guide has nothing left
     * to show, which is worth doing it sooner for. With [onlyGuideGone], those are the only ones done.
     */
    suspend fun upkeep(maxAgeHours: Int, onlyGuideGone: Boolean = false, ready: suspend (guideGone: Boolean) -> Unit = {}) = withContext(Dispatchers.IO) {
        for (id in db.playlists().getAllBlocking().filter { due(it, maxAgeHours) != null }.map { it.id }) {
            val looked = db.playlists().getBlocking(id) ?: continue
            // (One that never had a guide has none to run out. One never loaded has nothing at all to show.)
            val gone = looked.refreshedAt == null ||
                (looked.guideUrls.isNotBlank() && looked.programmeCount > 0 && db.refresh().nextProgrammeBlocking(id, System.currentTimeMillis()) == null)
            if (onlyGuideGone && !gone) continue
            ready(gone)
            turn.withLock {
                // Looked at afresh: it may have been a while, or been done meanwhile.
                val playlist = db.playlists().getBlocking(id) ?: return@withLock
                val due = due(playlist, maxAgeHours) ?: return@withLock
                state.value = ImportState.Working(playlist.name, "Refreshing", 0)
                try {
                    quietly {
                        if (due == Due.RELOAD) {
                            reloadTried[id] = System.currentTimeMillis()
                            importInto(playlist, Missing.KEEP, quiet = true)
                        } else {
                            importGuide(playlist, quiet = true)
                        }
                    }
                } catch (e: Exception) {
                    // (Everything's as it was, and it's tried again next time.) Its guide may well be there all the same.
                    val still = if (due == Due.RELOAD) db.playlists().getBlocking(id) else null
                    if (still != null && due(still, maxAgeHours) == Due.GUIDE) runCatching { quietly { importGuide(still, quiet = true) } }
                } finally {
                    settled()
                }
            }
        }
    }

    /**
     * Removes a playlist. It leaves the list at once; its TV guide and channels are then cleared a batch
     * at a time (one huge delete could hold the database for most of a minute, stalling everything
     * else), and the playlist itself last.
     */
    fun remove(playlistId: Long) {
        removing.value = removing.value + playlistId
        scope.launch(Dispatchers.IO) {
            val started = android.os.SystemClock.uptimeMillis()
            try {
                while (db.programmes().deleteBatchBlocking(playlistId, REMOVE_BATCH) > 0) Unit
                while (db.channels().deleteBatchBlocking(playlistId, REMOVE_BATCH) > 0) Unit
                db.playlists().deleteBlocking(playlistId)
                added?.remove(playlistId)
                guideMarks.keys.removeAll { it.toString().split('.').getOrNull(1) == playlistId.toString() }
                saveGuideMarks()
            } finally {
                removing.value = removing.value - playlistId
                app.tvplayer.ui.components.Timing.note("Playlist removed", "${android.os.SystemClock.uptimeMillis() - started} ms")
            }
        }
    }

    /**
     * The episode lists of the series last looked at, and when each was fetched: kept for half an hour, so
     * going back to a show doesn't ask the server again. (Only so many: one is fetched for each series the
     * highlight rests on, and a long one is a lot to hold.)
     */
    private val seriesCache = android.util.LruCache<String, Pair<Long, SeriesDetails>>(SERIES_KEPT)

    /** Episode lists being fetched now, by the same key. */
    private val seriesComing = HashMap<String, Deferred<SeriesDetails>>()

    private fun seriesKey(series: VodRow) = "${series.playlistId}|${series.remoteId}|${series.name}"

    /** The episode list fetched last time this session (however long ago), to show while it's checked. */
    fun cachedSeriesDetails(series: VodRow): SeriesDetails? = seriesCache.get(seriesKey(series))?.second

    /** A series' seasons and episodes, from its Xtream Codes server, or as fetched in the last half hour. */
    suspend fun seriesDetails(series: VodRow): SeriesDetails {
        seriesCache.get(seriesKey(series))?.takeIf { System.currentTimeMillis() - it.first < 30 * 60_000L }?.let { return it.second }
        return seriesAsked(series).await()
    }

    /**
     * The fetch of [series]' episodes: the one already on its way, or a new one. It belongs to nobody in
     * particular, so a page opened while its episodes are being fetched ahead gets those very ones, rather than
     * their being thrown away with the screen that asked and asked for again.
     */
    private fun seriesAsked(series: VodRow): Deferred<SeriesDetails> = synchronized(seriesComing) {
        val key = seriesKey(series)
        seriesComing[key] ?: scope.async(Dispatchers.IO) {
            try {
                loadSeriesDetails(series).also { seriesCache.put(key, System.currentTimeMillis() to it) }
            } finally {
                synchronized(seriesComing) { seriesComing.remove(key) }
            }
        }.also { seriesComing[key] = it }
    }

    /** The last fetch ahead: the next waits for it, so moving along a row doesn't pile them up. */
    @Volatile private var fetchingAhead: Deferred<SeriesDetails>? = null

    /** The highlight has rested on [series]: its episodes fetched, so its page opens with them there. */
    suspend fun readySeries(series: VodRow) {
        // (Only where the provider has them to ask for in one go.)
        if (series.kind != ChannelEntity.KIND_SERIES || series.remoteId == null) return
        fetchingAhead?.join()
        if (cachedSeriesDetails(series) != null) return
        // (If it fails, the page will ask again, and say if it can't.)
        seriesAsked(series).also { fetchingAhead = it }.join()
    }

    private suspend fun loadSeriesDetails(series: VodRow): SeriesDetails = withContext(Dispatchers.IO) {
        val playlist = db.playlists().getBlocking(series.playlistId) ?: throw IOException("That playlist no longer exists.")
        val seriesId = series.remoteId
        if (playlist.type != PlaylistEntity.TYPE_XTREAM || seriesId == null) {
            // M3U playlists list each episode as its own entry: gather the ones belonging to this show.
            val key = EpisodeNames.showKey(series.name)
            val episodes = db.channels().seriesEntries(series.playlistId).mapNotNull { row ->
                val name = EpisodeNames.parse(row.name) ?: return@mapNotNull null
                if (EpisodeNames.showKey(name.show) != key) return@mapNotNull null
                Episode(name.season, name.episode, name.title ?: "Episode ${name.episode}", row.url, null, null)
            }.distinctBy { it.season to it.number }.sortedWith(compareBy({ it.season }, { it.number }))
            // A series entry that isn't an episode is played as it is.
            return@withContext SeriesDetails(null, episodes.ifEmpty { listOf(Episode(1, 1, series.name, series.url, null, null)) })
        }
        val account = XtreamAccount(playlist.address, playlist.username.orEmpty(), playlist.password.orEmpty())
        val info = XtreamParser.parseSeriesInfo(fetchText(XtreamUrls.api(account, "get_series_info") + "&series_id=$seriesId"))
        SeriesDetails(
            plot = info.plot,
            episodes = info.episodes.map {
                Episode(it.season, it.number, it.title, XtreamUrls.episode(account, it.id, it.extension), it.plot, it.durationSecs)
            },
        )
    }

    /** Each playlist's server time zone, kept between runs (not its address or sign-in). */
    private val serverZones by lazy {
        java.util.Properties().apply { runCatching { zonesFile?.takeIf { it.exists() }?.inputStream()?.use(::load) } }
    }
    /** Playlists whose time zone has been asked for since Skyfall opened. */
    private val zonesAsked = java.util.Collections.synchronizedSet(HashSet<String>())

    private fun zoneKey(playlist: PlaylistEntity) = "${playlist.id}.${playlist.address.hashCode()}"

    private fun keepZone(playlist: PlaylistEntity, name: String?): ZoneId? {
        val zone = name?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: return null
        zonesAsked += zoneKey(playlist)
        synchronized(serverZones) {
            if (serverZones.setProperty(zoneKey(playlist), zone.id) != zone.id) {
                runCatching { zonesFile?.outputStream()?.use { serverZones.store(it, null) } }
            }
        }
        return zone
    }

    private fun askZone(playlist: PlaylistEntity): ZoneId? {
        val account = XtreamAccount(playlist.address, playlist.username.orEmpty(), playlist.password.orEmpty())
        return keepZone(playlist, runCatching { XtreamParser.parseAuth(fetchText(XtreamUrls.api(account))).serverTimezone }.getOrNull())
    }

    /** The kept time zone at once (checked again quietly, once a run); only asked for first if there's none yet. */
    private fun serverZone(playlist: PlaylistEntity): ZoneId {
        val kept = synchronized(serverZones) { serverZones.getProperty(zoneKey(playlist)) }?.let { runCatching { ZoneId.of(it) }.getOrNull() }
        if (kept != null) {
            if (zonesAsked.add(zoneKey(playlist))) {
                scope.launch(Dispatchers.IO) {
                    kotlinx.coroutines.delay(10_000)
                    askZone(playlist)
                }
            }
            return kept
        }
        // (No answer isn't kept: it's asked for again next time, rather than every programme starting at the wrong time.)
        return askZone(playlist) ?: ZoneOffset.UTC
    }

    /**
     * The film-like item for watching [programme] again on [channel] (catch-up). Xtream Codes servers
     * want the start in their own local time, so the server's time zone is asked for once per playlist.
     */
    suspend fun catchupItem(
        channel: LineupChannel,
        programme: ProgrammeEntity,
        shiftMinutes: Int = 0,
        /** The copy of the channel playing now, tried first (it's the one known to work). */
        preferId: Long? = null,
    ): VodItem = withContext(Dispatchers.IO) {
        // Every copy of the channel that offers catch-up (other qualities, other providers), best first,
        // the one playing now ahead of the rest: if one won't play the programme, the next is tried.
        val ids = channel.variantIds.sortedBy { if (it == preferId) 0 else 1 }
        val rows = ids.mapNotNull { id -> db.channels().getBlocking(id)?.takeIf { (it.catchupDays ?: 0) > 0 } }
        if (rows.isEmpty()) throw IOException("This channel doesn't offer catch-up.")
        val items = rows.mapNotNull { row -> runCatching { catchupFor(channel, programme, shiftMinutes, row) }.getOrNull() }
        val first = items.firstOrNull() ?: catchupFor(channel, programme, shiftMinutes, rows.first())
        first.copy(alternatives = items.drop(1))
    }

    private suspend fun catchupFor(channel: LineupChannel, programme: ProgrammeEntity, shiftMinutes: Int, row: ChannelEntity): VodItem {
        val playlist = db.playlists().getBlocking(row.playlistId) ?: throw IOException("That playlist no longer exists.")
        val type = row.catchupType ?: if (playlist.type == PlaylistEntity.TYPE_XTREAM) "xc" else null
        val zone = if (type == "xc" && playlist.type == PlaylistEntity.TYPE_XTREAM) {
            serverZone(playlist)
        } else {
            ZoneOffset.UTC
        }
        val shift = shiftMinutes * 60_000L
        val plan = CatchupPlan(row.url, type, row.catchupSource, zone, programme.start, programme.stop, shift)
        val url = try {
            plan.urlFrom(0)
        } catch (e: CatchupException) {
            throw IOException(e.message)
        }
        return VodItem(
            url = url,
            title = "${channel.name} · ${programme.title}",
            poster = channel.logo,
            userAgent = row.userAgent,
            referrer = row.referrer,
            fromStart = true,
            catchupPlan = plan,
            versionLabel = listOfNotNull(
                app.tvplayer.core.channels.Quality.entries.firstOrNull { it.rank == row.quality }?.label?.takeIf { it.isNotEmpty() },
                app.tvplayer.ui.components.Names.providers[row.playlistId].takeIf { channel.providers > 1 },
            ).joinToString(" · ").ifEmpty { "another copy" },
        )
    }

    /** A plain-English reason for a failed download, for showing on screen. */
    fun explainError(e: Exception): String = explain(e)

    /** An Xtream Codes account as the provider reports it: when it ends, and how many streams it allows. */
    data class Subscription(
        val endsAt: Long?,
        val status: String?,
        val maxConnections: Int?,
        val activeConnections: Int?,
        val trial: Boolean,
    )

    private val subscriptions = HashMap<Long, Pair<Long, Subscription>>()

    /** What the provider says about [playlist]'s account (Xtream Codes only), asked at most every few minutes. */
    suspend fun subscription(playlist: PlaylistEntity, maxAgeMillis: Long = 5 * 60_000L): Subscription? = withContext(Dispatchers.IO) {
        if (playlist.type != PlaylistEntity.TYPE_XTREAM) return@withContext null
        val cached = synchronized(subscriptions) { subscriptions[playlist.id] }
        if (cached != null && System.currentTimeMillis() - cached.first < maxAgeMillis) return@withContext cached.second
        val account = XtreamAccount(playlist.address, playlist.username.orEmpty(), playlist.password.orEmpty())
        val auth = runCatching { XtreamParser.parseAuth(fetchText(XtreamUrls.api(account))) }.getOrNull()
            ?: return@withContext cached?.second
        keepZone(playlist, auth.serverTimezone)
        val found = Subscription(
            endsAt = auth.expiresAtSeconds?.takeIf { it > 0 }?.times(1000),
            status = auth.status,
            maxConnections = auth.maxConnections,
            activeConnections = auth.activeConnections,
            trial = auth.isTrial,
        )
        synchronized(subscriptions) { subscriptions[playlist.id] = System.currentTimeMillis() to found }
        found
    }

    /** Clears a finished or failed message once the user has moved on. */
    fun acknowledge() = synchronized(jobs) {
        if (state.value !is ImportState.Working) state.value = ImportState.Idle
    }

    /** One import at a time, whoever asked for it; the rest wait their turn. */
    private val turn = Mutex()

    /** Guards the end of one job and the beginning of another, so [state] always tells of whichever is at work. */
    private val jobs = Any()

    /** Jobs he's asked for that are waiting or at work. */
    private var asked = 0

    /** A job that failed while others were waiting: said once they've all finished. */
    private var alsoFailed: ImportState.Failed? = null

    /**
     * Does [block], which returns what to show when it's finished. If something else is importing (a refresh of
     * Skyfall's own, say) it waits for that rather than being dropped: details typed with a remote are never lost.
     */
    private fun runJob(block: () -> ImportState) {
        synchronized(jobs) {
            asked++
            if (state.value !is ImportState.Working) state.value = ImportState.Working("", "Starting", 0)
        }
        scope.launch(Dispatchers.IO) {
            turn.withLock {
                state.value = ImportState.Working("", "Starting", 0)
                val result = try {
                    block()
                } catch (e: Exception) {
                    ImportState.Failed(explain(e))
                }
                synchronized(jobs) {
                    asked--
                    if (asked > 0) {
                        // (Still at work, as far as any screen is concerned.)
                        if (result is ImportState.Failed) alsoFailed = result
                    } else {
                        state.value = if (result is ImportState.Failed) result else alsoFailed ?: result
                        alsoFailed = null
                    }
                }
            }
        }
    }

    /** A refresh of Skyfall's own has finished, which is never announced: back to nothing, unless there's a job waiting. */
    private fun settled() = synchronized(jobs) {
        if (asked == 0) state.value = ImportState.Idle
    }

    /** A list downloaded to a file (with its SHA-256), read from there rather than the internet. */
    private class Downloaded(val file: java.io.File, val hash: String)

    /**
     * What was downloaded for the import in progress, by address: the file, or why it couldn't be had (it's
     * been tried twice by then, and isn't asked for again while the database waits). Empty when there isn't
     * room for files: the lists are then read straight from the internet.
     */
    @Volatile private var prefetched: Map<String, Result<Downloaded>> = emptyMap()

    /**
     * Downloads everything an import reads, all at once and to files, before the database is touched:
     * an Xtream playlist's six lists (live, films and series, and their categories) together rather than
     * one after another, and nothing held up while the database is being written.
     */
    private fun prefetch(playlist: PlaylistEntity, quiet: Boolean): Map<String, Result<Downloaded>> {
        val dir = roomyDir() ?: return emptyMap()
        val urls = if (playlist.type == PlaylistEntity.TYPE_XTREAM) {
            val account = XtreamAccount(playlist.address, playlist.username.orEmpty(), playlist.password.orEmpty())
            listOf("get_live_categories", "get_live_streams", "get_vod_categories", "get_vod_streams", "get_series_categories", "get_series")
                .map { XtreamUrls.api(account, it) }
        } else {
            listOf(playlist.address)
        }
        return urls.zip(downloadAll(dir, "import-${playlist.id}", urls, quiet)).toMap()
    }

    /** Where downloads go, or null when there isn't room for them. */
    private fun roomyDir(): java.io.File? {
        val dir = guideDir ?: return null
        if (!dir.exists() && !dir.mkdirs()) return null
        return dir.takeIf { it.usableSpace >= ROOM_FOR_DOWNLOADS }
    }

    /**
     * Each of [urls] downloaded to a file in [dir], side by side; one that fails is asked for once more, after
     * the rest. [quiet]ly, fewer at a time and at low priority, so the picture and the menus get the box and the
     * Wi-Fi first.
     */
    private fun downloadAll(dir: java.io.File, prefix: String, urls: List<String>, quiet: Boolean): List<Result<Downloaded>> =
        kotlinx.coroutines.runBlocking(Dispatchers.IO) {
            val lanes = Semaphore(if (quiet) QUIET_LANES else LANES)
            fun get(index: Int): Result<Downloaded> {
                val file = java.io.File(dir, "$prefix-$index.tmp")
                return if (quiet) quietly { download(urls[index], file) } else download(urls[index], file)
            }
            urls.indices.map { index ->
                async { lanes.withPermit { get(index) } }
            }.awaitAll().mapIndexed { index, first ->
                if (first.isSuccess || first.exceptionOrNull() is NoRoom) return@mapIndexed first
                // (By itself this time, after a breath: a provider that refuses several at once may well allow one.)
                kotlinx.coroutines.delay(RETRY_DOWNLOAD_MILLIS)
                get(index)
            }
        }

    private fun download(url: String, file: java.io.File): Result<Downloaded> = runCatching {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        fetch(url) { input ->
            java.security.DigestInputStream(input, digest).use { hashed -> file.outputStream().use { hashed.copyTo(it, 64 * 1024) } }
        }
        Downloaded(file, digest.hex())
    }.recoverCatching { e ->
        file.delete()
        val full = generateSequence(e) { it.cause }.any { it is android.system.ErrnoException && it.errno == android.system.OsConstants.ENOSPC }
        throw if (full) NoRoom() else e
    }

    /** There wasn't room for the file, which says nothing about the provider: it's read from the internet instead. */
    private class NoRoom : IOException("There's no room left on this box.")

    /** What to do when an import can't get all of a playlist's lists. */
    private enum class Missing {
        /** A new playlist: not every provider has films or series, so it's added without them. */
        LEAVE_OUT,
        /** A refresh: the ones it already had stay. */
        KEEP,
        /** The import fails, and everything stays as it was. */
        FAIL,
    }

    /** A playlist's first import; if it doesn't work, the playlist isn't kept. */
    private fun importNew(playlistId: Long): ImportState {
        val playlist = db.playlists().getBlocking(playlistId) ?: throw IOException("That playlist no longer exists.")
        return importInto(playlist, Missing.LEAVE_OUT, onFailed = { db.playlists().deleteBlocking(playlistId) })
    }

    /** Loads [playlist] into the database, replacing what's there for it, and then its TV guide. Returns what to say about it. */
    private fun importInto(playlist: PlaylistEntity, missing: Missing, quiet: Boolean = false, onFailed: () -> Unit = {}): ImportState {
        val playlistId = playlist.id
        val began = android.os.SystemClock.uptimeMillis()
        state.value = ImportState.Working(playlist.name, "Downloading", 0)
        var downloaded = began
        val batch = Batch(playlist, missing, quiet)
        val updated = try {
            prefetched = prefetch(playlist, quiet)
            downloaded = android.os.SystemClock.uptimeMillis()
            var saved: PlaylistEntity? = null
            while (saved == null) {
                saved = try {
                    db.runInTransaction(Callable { store(playlist, batch) })
                } catch (e: KeepOld) {
                    // Undone, and again without the list that turned out to be no good (a kind is only ever
                    // given up once, so this ends).
                    null
                }
            }
            saved
        } catch (e: Exception) {
            onFailed()
            throw e
        } finally {
            prefetched.values.forEach { it.getOrNull()?.file?.delete() }
            prefetched = emptyMap()
            // Its answers noted either way: a list found empty is doubted once, not for ever.
            saveGuideMarks()
        }
        // For Settings › Updates and diagnostics › Speed.
        val saved = android.os.SystemClock.uptimeMillis()
        app.tvplayer.ui.components.Timing.note(
            "Playlist refresh",
            "${playlist.name}: downloaded in ${"%.1f".format(java.util.Locale.UK, (downloaded - began) / 1000.0)} s, " +
                "read and saved in ${"%.1f".format(java.util.Locale.UK, (saved - downloaded) / 1000.0)} s",
        )

        var programmes = 0
        val notes = ArrayList<String>()
        if (batch.kept.isNotEmpty()) {
            val what = batch.kept.map { NAMES.getValue(it) }.joinToString(" and ")
            notes += "The provider didn't send its $what this time, so the ones from before were kept."
        }
        if (updated.guideUrls.isBlank()) {
            notes += "This playlist doesn't name a TV guide."
        } else {
            try {
                programmes = importGuide(updated, quiet)
            } catch (e: Exception) {
                notes += "The TV guide didn't load: ${explain(e)}"
            }
        }
        return ImportState.Done(
            updated.name, updated.liveCount, updated.movieCount, updated.seriesCount, programmes,
            notes.joinToString(" ").ifEmpty { null },
        )
    }

    /** One go at an import, inside a transaction: [playlist]'s rows replaced with what's read, and the playlist with them. */
    private fun store(playlist: PlaylistEntity, batch: Batch): PlaylistEntity {
        batch.begin()
        val guideUrls = if (playlist.type == PlaylistEntity.TYPE_XTREAM) {
            importXtream(playlist, batch)
        } else {
            importM3u(playlist, batch)
        }
        batch.settle()
        // When each film and series was added (kept beside the database, saved with it).
        val dates = batch.dates()
        runCatching { added?.save(playlist.id, dates) }
        val updated = playlist.copy(
            // (An answer with no channels to speak of has nothing to say about their guide either.)
            guideUrls = if (ChannelEntity.KIND_LIVE in batch.kept) playlist.guideUrls.ifBlank { guideUrls } else guideUrls,
            refreshedAt = System.currentTimeMillis(),
            liveCount = batch.count(ChannelEntity.KIND_LIVE),
            movieCount = batch.count(ChannelEntity.KIND_MOVIE),
            seriesCount = batch.count(ChannelEntity.KIND_SERIES),
        )
        db.playlists().updateBlocking(updated)
        return updated
    }

    /** Thrown to undo an import so far: some of a kind's old rows are gone, and now it's to keep them. */
    private class KeepOld : RuntimeException()

    /**
     * Runs part of a background refresh at low priority, so the guide, menus and the channel playing get the
     * TV box first and the refresh takes what's left. (Blocking work only: it stays on this thread, and
     * downloads, on theirs, are each run this way too.)
     */
    private inline fun <T> quietly(block: () -> T): T {
        val tid = android.os.Process.myTid()
        val before = runCatching { android.os.Process.getThreadPriority(tid) }.getOrDefault(android.os.Process.THREAD_PRIORITY_DEFAULT)
        runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND) }
        try {
            return block()
        } finally {
            runCatching { android.os.Process.setThreadPriority(before) }
        }
    }

    /**
     * Downloads every guide the playlist names, links guide channels to the playlist's channels,
     * and stores programmes from a week ago to a week ahead for the channels that matched.
     * Returns the number of programmes stored. If none of its guides can be read, everything stays as it was.
     */
    private fun importGuide(playlist: PlaylistEntity, quiet: Boolean): Int {
        val urls = playlist.guideUrls.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (urls.isEmpty()) return 0
        val began = android.os.SystemClock.uptimeMillis()
        val id = playlist.id
        var unchanged = false
        // Downloaded to files first (when there's room), so an unchanged guide can be recognised and
        // left as it is: no reading it again and rewriting every programme, which is the slow part.
        state.value = ImportState.Working(playlist.name, "TV guide", 0)
        val files = roomyDir()?.let { downloadAll(it, "guide-$id", urls, quiet) }
        try {
            val now = System.currentTimeMillis()
            val fingerprint = files?.let { guideFingerprint(playlist, it) }
            // (Stored again now and then even so: only a week ahead is kept of a guide that may say more. And
            // whenever he asks for a refresh himself: something may be wrong that it would put right.)
            if (quiet && fingerprint != null && playlist.programmeCount > 0 && guideMarks.getProperty("hash.$id") == fingerprint &&
                now - (mark("stored.$id") ?: 0L) in 0..GUIDE_KEPT_UNCHANGED
            ) {
                unchanged = true
                setMark("checked.$id", now)
                setMark("failures.$id", null)
                return playlist.programmeCount
            }
            val (stored, problem) = try {
                readGuide(playlist, urls, files)
            } catch (e: Exception) {
                guideFailed(id)
                throw e
            }
            if (problem != null) {
                guideFailed(id)
                if (urls.size == 1) throw problem
                return stored
            }
            fingerprint?.let { guideMarks.setProperty("hash.$id", it) }
            setMark("stored.$id", now)
            setMark("checked.$id", null)
            setMark("failures.$id", null)
            return stored
        } finally {
            saveGuideMarks()
            files?.forEach { it.getOrNull()?.file?.delete() }
            // For Settings › Updates and diagnostics › Speed: everything else is slower while this runs.
            val took = (android.os.SystemClock.uptimeMillis() - began) / 1000
            val at = java.time.LocalTime.now().withNano(0).withSecond(0)
            app.tvplayer.ui.components.Timing.note(
                "TV guide download",
                if (unchanged) "unchanged since last time, checked in ${took} s at $at" else "took ${took} s, finished at $at",
            )
        }
    }

    /** Notes that a guide couldn't be had (all of it, or one of several), so it's tried again before long. */
    private fun guideFailed(playlistId: Long) {
        setMark("failures.$playlistId", (mark("failures.$playlistId") ?: 0L) + 1)
        setMark("tried.$playlistId", System.currentTimeMillis())
    }

    /**
     * One fingerprint for all of a playlist's guides, and for its channels as they're matched to them (not for
     * when the playlist was last refreshed: that changes every day, and the channels mostly don't).
     */
    private fun guideFingerprint(playlist: PlaylistEntity, files: List<Result<Downloaded>>): String? {
        if (files.any { it.isFailure }) return null
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        db.channels().matchRowsBlocking(playlist.id).map { "${it.variantKey}\t${it.name}\t${it.guideId}\n" }.sorted().forEach { digest.update(it.toByteArray()) }
        db.refresh().guideMatchesBlocking(playlist.id).map { "${it.variantKey}\t${it.guideId}\n" }.distinct().sorted().forEach { digest.update(it.toByteArray()) }
        return files.joinToString("|") { it.getOrThrow().hash } + "|channels:" + digest.hex()
    }

    private fun java.security.MessageDigest.hex(): String = digest().joinToString("") { "%02x".format(it) }

    /** How many programmes were stored, and what went wrong if any of the guides couldn't be read to its end. */
    private data class GuideRead(val stored: Int, val problem: Exception?)

    /**
     * Reads [playlist]'s guides (from [files] where there was room to download them, else from the internet)
     * into the database. First they're read right through, the programmes to keep put aside in a file; then
     * each channel's old programmes are swapped for its new ones, a few channels at a time, so favourites and
     * places in films are saved in between. A guide that can't be read to its end changes nothing for the
     * channels that still have something to show; if that's the only one, it's an error.
     */
    private fun readGuide(playlist: PlaylistEntity, urls: List<String>, files: List<Result<Downloaded>>?): GuideRead {
        val id = playlist.id
        val channels = db.channels().matchRowsBlocking(id)
        val now = System.currentTimeMillis()
        // A week of past programmes is kept, for catch-up.
        val keepFrom = now - 7 * DAY
        val keepTo = now + 7 * DAY
        val hadBefore = db.refresh().programmeCountBlocking(id) > 0

        val dir = guideDir?.takeIf { it.isDirectory || it.mkdirs() }
        val aside = dir?.let { java.io.File(it, "guide-$id-rows.tmp") } ?: java.io.File.createTempFile("guide", ".tmp")
        GuideSpool(aside).use { spool ->
            val matched = HashMap<String, String>() // variantKey -> guide channel id
            val chosen = LinkedHashMap<String, GuideSpool.Section>() // guide channel id -> whose programmes for it are used
            val broken = ArrayList<Pair<Map<String, String>, GuideSpool.Section>>()
            var problem: Exception? = null

            for ((index, url) in urls.withIndex()) {
                val section = spool.section()
                val guideChannels = ArrayList<GuideChannel>()
                var found: Map<String, String>? = null
                var wanted = emptySet<String>()
                var listed = 0
                val read: (InputStream) -> Unit = { input ->
                    XmltvParser.parse(
                        input,
                        onChannel = { guideChannels.add(it) },
                        onProgramme = { programme ->
                            // Guides list their channels first, so matching happens once, at the first programme.
                            if (found == null) found = matchNew(channels, guideChannels, matched).also { wanted = it.values.toHashSet() }
                            listed++
                            if (programme.channelId in wanted && programme.stopMillis > keepFrom && programme.startMillis < keepTo) section.add(programme)
                        },
                    )
                }
                try {
                    val ready = files?.get(index)?.takeIf { it.exceptionOrNull() !is NoRoom }
                    if (ready != null) ready.getOrThrow().file.inputStream().buffered(64 * 1024).use(read) else fetch(url, read)
                    // (An empty guide where there was one before is a provider caught half-way through making it.)
                    if (listed == 0 && hadBefore) throw IOException("The guide was empty.")
                } catch (e: Exception) {
                    // One broken guide out of several should not lose the others.
                    problem = problem ?: e
                    found?.let { broken += it to section }
                    continue
                }
                matched += found ?: matchNew(channels, guideChannels, matched)
                // (Two guides with the same channel: the first one's programmes, not both on top of each other.)
                for (channel in section.channels) chosen.putIfAbsent(channel, section)
                state.value = ImportState.Working(playlist.name, "TV guide", 0)
            }

            val before = db.refresh().guideMatchesBlocking(id).groupBy({ it.variantKey }, { it.epgId })
            // What a broken guide did have is still used for channels with nothing (more) to show.
            if (broken.isNotEmpty()) {
                val showing = db.refresh().guideChannelsAfterBlocking(id, now).toHashSet()
                for ((matches, section) in broken) for ((channel, guideId) in matches) {
                    if (channel in matched || guideId in showing || before[channel].orEmpty().any { it in showing }) continue
                    if (guideId !in section.channels) continue
                    matched[channel] = guideId
                    chosen.putIfAbsent(guideId, section)
                }
            }
            if (chosen.isEmpty()) {
                problem?.let { throw it }
                if (hadBefore) throw IOException("It has nothing for this playlist's channels.")
            }

            // (Half stored, if Skyfall is closed on the way, isn't the guide its fingerprint says it was.)
            guideMarks.remove("hash.$id")
            saveGuideMarks()
            var stored = 0
            for (some in chosen.keys.chunked(GUIDE_CHANNELS)) {
                if (id in removing.value) throw IOException("That playlist no longer exists.")
                val rows = some.flatMap { channel -> chosen.getValue(channel).read(channel) }.map { it.toEntity(id) }
                db.runInTransaction(
                    Runnable {
                        db.refresh().deleteProgrammesBlocking(id, some)
                        rows.chunked(GUIDE_BATCH).forEach(db.programmes()::insertAllBlocking)
                    },
                )
                stored += rows.size
                state.value = ImportState.Working(playlist.name, "TV guide", stored)
            }

            // Only the channels whose match is different. With a guide missing, one it alone had stays as it was.
            val changed = channels.map { it.variantKey }.filter { key ->
                (key in matched || problem == null) && before[key].orEmpty().any { it != matched[key] }
            }
            for (some in changed.chunked(MATCH_BATCH)) {
                db.runInTransaction(Runnable { some.forEach { db.channels().setEpgIdBlocking(id, it, matched[it]) } })
            }

            // Then what no channel uses any more; or, with a guide missing, only what's long over.
            for (some in db.refresh().guideChannelsBlocking(id).filter { it !in chosen }.chunked(GUIDE_CHANNELS)) {
                db.runInTransaction(
                    Runnable {
                        if (problem == null) db.refresh().deleteProgrammesBlocking(id, some) else db.refresh().deletePastBlocking(id, some, keepFrom)
                    },
                )
            }
            db.runInTransaction(
                Runnable {
                    db.playlists().getBlocking(id)?.let { current ->
                        db.playlists().updateBlocking(
                            current.copy(guideRefreshedAt = System.currentTimeMillis(), programmeCount = db.refresh().programmeCountBlocking(id)),
                        )
                    }
                },
            )
            return GuideRead(stored, problem)
        }
    }

    private fun app.tvplayer.core.guide.GuideProgramme.toEntity(playlistId: Long) = ProgrammeEntity(
        playlistId = playlistId,
        channelGuideId = channelId,
        start = startMillis,
        stop = stopMillis,
        title = title,
        subTitle = subTitle,
        description = description,
        category = categories.firstOrNull(),
        season = season,
        episode = episode,
    )

    /**
     * Matches the channels not matched yet (those not in [matched]) against one guide's channel list.
     * Returns the guide channel newly found for each.
     * A guide with no channel list is matched on the playlist's own guide ids alone.
     */
    private fun matchNew(
        channels: List<MatchRow>,
        guideChannels: List<GuideChannel>,
        matched: Map<String, String>,
    ): Map<String, String> {
        val pending = channels.filter { it.variantKey !in matched }
        val found = HashMap<String, String>()
        if (guideChannels.isEmpty()) {
            for (channel in pending) {
                val id = channel.guideId?.takeIf { it.isNotBlank() } ?: continue
                found[channel.variantKey] = id
            }
            return found
        }
        val results = EpgMatcher.match(pending.map { ChannelRef(name = it.name, tvgId = it.guideId) }, guideChannels)
        pending.zip(results).forEach { (channel, match) ->
            if (match != null) found[channel.variantKey] = match.guideId
        }
        return found
    }

    /** Returns the guide address for the account. */
    private fun importXtream(playlist: PlaylistEntity, batch: Batch): String {
        val account = XtreamAccount(playlist.address, playlist.username.orEmpty(), playlist.password.orEmpty())

        batch.read(ChannelEntity.KIND_LIVE, "Live channels") {
            val liveGroups = categories(account, "get_live_categories", batch)
            fetch(XtreamUrls.api(account, "get_live_streams")) { input ->
                XtreamParser.parseStreams(input) { stream ->
                    batch.add(
                        kind = ChannelEntity.KIND_LIVE,
                        listedAs = stream.name,
                        url = XtreamUrls.live(account, stream.streamId),
                        remoteId = stream.streamId,
                        logo = stream.icon,
                        group = liveGroups[stream.categoryId],
                        number = stream.number,
                        guideId = stream.guideChannelId,
                        catchupDays = stream.catchupDays,
                        catchupType = if (stream.catchupDays != null) "xc" else null,
                    )
                }
            }
        }

        batch.read(ChannelEntity.KIND_MOVIE, "Films") {
            val filmGroups = categories(account, "get_vod_categories", batch)
            fetch(XtreamUrls.api(account, "get_vod_streams")) { input ->
                XtreamParser.parseStreams(input) { film ->
                    batch.add(
                        kind = ChannelEntity.KIND_MOVIE,
                        listedAs = film.name,
                        url = XtreamUrls.movie(account, film.streamId, film.containerExtension),
                        remoteId = film.streamId,
                        logo = film.icon,
                        group = filmGroups[film.categoryId],
                        added = film.added,
                    )
                }
            }
        }

        batch.read(ChannelEntity.KIND_SERIES, "Series") {
            val seriesGroups = categories(account, "get_series_categories", batch)
            fetch(XtreamUrls.api(account, "get_series")) { input ->
                XtreamParser.parseSeries(input) { series ->
                    batch.add(
                        kind = ChannelEntity.KIND_SERIES,
                        listedAs = series.name,
                        url = XtreamUrls.series(account, series.seriesId),
                        remoteId = series.seriesId,
                        logo = series.cover,
                        group = seriesGroups[series.categoryId],
                        added = series.added,
                    )
                }
            }
        }
        return XtreamUrls.guide(account)
    }

    /** Returns the guide addresses named at the top of the playlist, one per line. */
    private fun importM3u(playlist: PlaylistEntity, batch: Batch): String {
        var guideUrls = emptyList<String>()
        fetch(playlist.address) { input ->
            M3uParser.parse(input.reader(), onHeader = { header -> guideUrls = header.guideUrls }) { entry ->
                batch.add(
                    kind = entry.kind.name.lowercase(),
                    listedAs = entry.name,
                    url = entry.url,
                    logo = entry.logo,
                    group = entry.group,
                    number = entry.channelNumber,
                    guideId = entry.tvgId,
                    catchupDays = entry.catchupDays,
                    catchupType = entry.catchupType,
                    catchupSource = entry.catchupSource,
                    userAgent = entry.userAgent,
                    referrer = entry.referrer,
                )
            }
        }
        return guideUrls.joinToString("\n")
    }

    /** The names of a kind's categories. Without them (some providers haven't any) titles come in without one. */
    private fun categories(account: XtreamAccount, action: String, batch: Batch): Map<String?, String> {
        val names = HashMap<String?, String>()
        batch.readCategories {
            fetch(XtreamUrls.api(account, action)) { input ->
                XtreamParser.parseCategories(input) { category -> names[category.id] = category.name }
            }
            names.size
        }
        return names
    }

    /**
     * Collects rows and writes them to the database a few hundred at a time. A kind's rows from before (live,
     * films or series) go as its first new one comes, so a list that couldn't be downloaded never touches them.
     * If one turns out to be no good only later (cut short, or all but empty), [KeepOld] undoes the lot and it's
     * all stored again without that kind: rare, and nothing extra to do or store when all is well.
     */
    private inner class Batch(private val playlist: PlaylistEntity, private val missing: Missing, private val quiet: Boolean) {
        private val rows = ArrayList<ChannelEntity>(BATCH_SIZE)
        private var step = "Reading playlist"
        private var total = 0
        private val counts = HashMap<String, Int>()
        /** Each film and series' key and the provider's date for it, if any (see [AddedDatesStore]). */
        private val dates = HashMap<String, ArrayList<Pair<String, Long?>>>()

        /** What the playlist had of each kind before. */
        private var before = emptyMap<String, KindCount>()
        /**
         * The guide channel each channel was matched to, by its name and own guide id. Channels still the same
         * keep it, so the guide doesn't go blank between a refresh and its guide being read, or if it can't be.
         */
        private val matches = HashMap<Pair<String, String?>, String?>()

        private var reading = ChannelEntity.KIND_LIVE
        private val problems = LinkedHashMap<String, Exception>()
        /** Kinds whose rows from before have gone. */
        private val cleared = HashSet<String>()

        /** The kinds left as they were, as their new list couldn't be had or can't be right. */
        val kept = LinkedHashSet<String>()

        /** At the start, and again after a [KeepOld] (when the database is back as it was before). */
        fun begin() {
            rows.clear()
            counts.clear()
            dates.clear()
            cleared.clear()
            matches.clear()
            total = 0
            before = db.refresh().kindCountsBlocking(playlist.id).associateBy { it.kind }
            // (With no guide stored there's nothing to keep.)
            if (missing != Missing.LEAVE_OUT && playlist.guideRefreshedAt != null && playlist.programmeCount > 0) {
                db.refresh().guideMatchesBlocking(playlist.id).forEach { matches[it.variantKey to it.guideId] = it.epgId }
            }
        }

        fun count(kind: String): Int = counts[kind] ?: 0

        private fun had(kind: String): Int = before[kind]?.count ?: 0

        /**
         * Reads one kind's list with [block]. If that fails, the ones from before are kept, or there were
         * none (not every provider has films or series, which shouldn't fail the whole import); a playlist
         * whose channels can't be read and that has none is an error.
         */
        fun read(kind: String, step: String, block: () -> Unit) {
            if (kind in kept) return
            this.step = step
            reading = kind
            try {
                block()
            } catch (e: IOException) {
                missed(kind, e)
            } catch (e: XtreamException) {
                missed(kind, e)
            }
        }

        private fun missed(kind: String, e: Exception) {
            val keeping = missing == Missing.KEEP && had(kind) > 0
            if (kind == ChannelEntity.KIND_LIVE && !keeping) throw e
            if (missing == Missing.FAIL && had(kind) > 0) throw e
            problems[kind] = e
            if (keeping) keep(kind)
        }

        private fun keep(kind: String) {
            kept += kind
            if (kind in cleared) throw KeepOld()
        }

        /** Whether an answer with next to nothing in it is to be left out this time, rather than believed. */
        private fun doubted(kind: String): Boolean {
            if (missing != Missing.KEEP) return false
            val key = "doubted.${playlist.id}.$kind"
            val now = System.currentTimeMillis()
            val first = mark(key)
            if (first == null) setMark(key, now)
            return RefreshRules.stillDoubted(first, now)
        }

        /** The same for a kind's categories, whose number [block] returns: without them every title would lose its own. */
        fun readCategories(block: () -> Int) {
            val categorised = missing != Missing.LEAVE_OUT && (before[reading]?.categorised ?: 0) > 0
            val found = try {
                block()
            } catch (e: IOException) {
                if (categorised) throw e else return
            } catch (e: XtreamException) {
                if (categorised) throw e else return
            }
            if (categorised && found == 0 && doubted(reading)) throw IOException("The server sent no categories.")
        }

        /** All read: does it look right? Then what's left of the old goes. */
        fun settle() {
            flush()
            // Nothing new at all to show for it: a failed refresh, not a finished one.
            if (total == 0) {
                throw problems.values.firstOrNull() ?: IOException(
                    if (kept.isEmpty()) "Nothing was found at that address." else "The provider's list came back almost empty, so nothing was changed.",
                )
            }
            val collapsed = KINDS.filter { it !in kept && RefreshRules.nextToNothing(had(it), count(it)) }
            // All of it at once is a subscription that's ended, or a provider in trouble: never believed on
            // Skyfall's own account, however often it's said, only when he asks for the refresh himself.
            val everything = KINDS.all { had(it) == 0 || it in kept || it in collapsed }
            val doubtful = collapsed.filter { doubted(it) || (quiet && everything) }
            kept += doubtful
            if (doubtful.any { it in cleared }) throw KeepOld()
            for (kind in KINDS) {
                if (kind in kept) {
                    counts[kind] = had(kind)
                    // Their dates stay with them.
                    if (kind != ChannelEntity.KIND_LIVE) {
                        dates[kind] = db.refresh().addedKeysBlocking(playlist.id, kind)
                            .mapTo(ArrayList<Pair<String, Long?>>()) { AddedDatesStore.key(kind, it.remoteId, it.url) to null }
                    }
                } else {
                    clear(kind)
                    setMark("doubted.${playlist.id}.$kind", null)
                }
            }
            matches.clear()
            // Asked for again sooner than usual.
            setMark("partly.${playlist.id}", if (kept.isEmpty()) null else System.currentTimeMillis())
        }

        private fun clear(kind: String) {
            if (cleared.add(kind) && had(kind) > 0) db.refresh().deleteKindBlocking(playlist.id, kind)
        }

        /** The films' and series' dates, given up here: they're a lot to hold through the guide. */
        fun dates(): List<Pair<String, Long?>> = dates.values.flatten().also { dates.clear() }

        fun add(
            kind: String,
            listedAs: String,
            url: String,
            remoteId: Long? = null,
            logo: String? = null,
            group: String? = null,
            number: Int? = null,
            guideId: String? = null,
            catchupDays: Int? = null,
            catchupType: String? = null,
            catchupSource: String? = null,
            userAgent: String? = null,
            referrer: String? = null,
            added: Long? = null,
        ) {
            if (kind in kept) return
            clear(kind)
            val isLive = kind == ChannelEntity.KIND_LIVE
            val name = if (isLive) listedAs else fixes?.rightName(kind, url, listedAs) ?: listedAs
            if (!isLive) dates.getOrPut(kind) { ArrayList() } += AddedDatesStore.key(kind, remoteId, url) to added
            val info = if (isLive) ChannelVariants.analyse(name) else null
            val match = info?.key to guideId
            rows.add(
                ChannelEntity(
                    playlistId = playlist.id,
                    kind = kind,
                    name = name,
                    baseName = info?.baseName ?: name,
                    variantKey = info?.key ?: ChannelVariants.keyOf(name),
                    quality = info?.quality?.rank ?: 0,
                    isBackup = info?.isBackup ?: false,
                    url = url,
                    remoteId = remoteId,
                    logo = logo,
                    groupName = group,
                    number = number,
                    guideId = guideId,
                    // Until a guide is imported, trust the playlist's own guide id.
                    epgId = if (isLive && match in matches) matches[match] else guideId?.takeIf { it.isNotBlank() },
                    catchupDays = catchupDays,
                    catchupType = catchupType,
                    catchupSource = catchupSource,
                    userAgent = userAgent,
                    referrer = referrer,
                    position = total,
                ),
            )
            total++
            counts[kind] = count(kind) + 1
            if (rows.size >= BATCH_SIZE) flush()
        }

        private fun flush() {
            if (rows.isEmpty()) return
            db.channels().insertAllBlocking(rows.toList())
            rows.clear()
            state.value = ImportState.Working(playlist.name, step, total)
        }
    }

    private fun <T> fetch(url: String, block: (InputStream) -> T): T {
        // Downloaded already for this import: read from the file (or known not to be there to download).
        prefetched[url]?.takeIf { it.exceptionOrNull() !is NoRoom }?.let { ready -> return ready.getOrThrow().file.inputStream().buffered(64 * 1024).use { block(it) } }
        val request = Request.Builder().url(url).header("User-Agent", USER_AGENT).build()
        return http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("The server answered with error ${response.code}.")
            val body = response.body ?: throw IOException("The server sent nothing back.")
            block(body.byteStream())
        }
    }

    private fun fetchText(url: String): String = fetch(url) { input -> input.readBytes().toString(Charsets.UTF_8) }

    private fun explain(e: Exception): String = when (e) {
        is XtreamException -> e.message ?: "The server did not answer as expected."
        is UnknownHostException -> "Couldn't find that server. Check the address and the internet connection."
        is SocketTimeoutException -> "The server took too long to answer."
        is ConnectException -> "Couldn't connect to that server."
        is IllegalArgumentException -> "That address doesn't look right."
        is org.xml.sax.SAXException -> "The guide file couldn't be read."
        is IOException -> e.message ?: "The download failed."
        else -> "Something went wrong: ${e.message ?: e.javaClass.simpleName}"
    }

    private fun hostOf(address: String): String =
        try {
            URI(address).host ?: address
        } catch (e: Exception) {
            address
        }

    private companion object {
        const val DAY = 86_400_000L
        const val SERIES_KEPT = 40
        const val BATCH_SIZE = 500
        val KINDS = listOf(ChannelEntity.KIND_LIVE, ChannelEntity.KIND_MOVIE, ChannelEntity.KIND_SERIES)
        val NAMES = mapOf(ChannelEntity.KIND_LIVE to "channels", ChannelEntity.KIND_MOVIE to "films", ChannelEntity.KIND_SERIES to "series")
        /** Lists and guides are downloaded to files when there's at least this much room. */
        const val ROOM_FOR_DOWNLOADS = 200L * 1024 * 1024
        /** How many are downloaded side by side (an Xtream playlist has six). */
        const val LANES = 6
        /** The same for a refresh of Skyfall's own. */
        const val QUIET_LANES = 2
        const val RETRY_DOWNLOAD_MILLIS = 1_500L
        /** Rows cleared at a time when removing a playlist. */
        const val REMOVE_BATCH = 20_000
        const val GUIDE_BATCH = 1000
        /** Guide channels whose programmes are swapped in one go: about a tenth of a second's hold on the database. */
        const val GUIDE_CHANNELS = 20
        /** Channels matched to their guide channel in one go. */
        const val MATCH_BATCH = 500
        /** How long an unchanged guide is left as it is before being stored again. */
        const val GUIDE_KEPT_UNCHANGED = 2 * DAY
        const val GUIDE_MAX_AGE = 12 * 3_600_000L
        /** What failed is tried again at the next hourly look. */
        const val TRY_AGAIN = 50 * 60_000L
        /** A refresh that didn't get everything is done again after this long, rather than a day later. */
        const val PARTLY_AGAIN = 4 * 3_600_000L
        const val USER_AGENT = "Northlight/0.1 (Android TV)"
    }
}
