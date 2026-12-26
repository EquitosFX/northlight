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
import app.tvplayer.core.guide.XmltvParser
import app.tvplayer.core.playlist.M3uParser
import app.tvplayer.core.xtream.XtreamAccount
import app.tvplayer.core.xtream.XtreamException
import app.tvplayer.core.xtream.XtreamParser
import app.tvplayer.core.xtream.XtreamUrls
import app.tvplayer.data.db.AppDatabase
import app.tvplayer.data.db.ChannelEntity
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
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
 * A refresh is all-or-nothing: if the download fails part-way, the previous channels stay.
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
        maxOf(playlist.guideRefreshedAt ?: 0L, guideMarks.getProperty("checked.${playlist.id}")?.toLongOrNull() ?: 0L)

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
        importInto(id, isNew = true)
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
        importInto(id, isNew = true)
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
            state.value = ImportState.Idle
            return@runJob
        }
        db.playlists().updateBlocking(new)
        try {
            importInto(playlistId, isNew = false)
        } catch (e: Exception) {
            db.playlists().updateBlocking(old)
            throw e
        }
    }

    fun refresh(playlistId: Long) = runJob { importInto(playlistId, isNew = false) }

    /**
     * Adds playlists from a backup (any already here are kept as they are) and loads them one after
     * another. [onDone] gets each backup playlist's id here, in the same order.
     */
    fun restore(backups: List<PlaylistBackup>, onDone: (List<Long>) -> Unit) = runJob {
        val existing = db.playlists().getAllBlocking()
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
        var failed: Exception? = null
        for ((index, id) in ids.withIndex()) {
            if (existing.any { it.id == id && it.refreshedAt != null }) continue
            try {
                importInto(id, isNew = true)
            } catch (e: Exception) {
                failed = failed ?: IOException("${backups[index].name}: ${explain(e)}")
            }
        }
        failed?.let { throw it }
    }

    /**
     * Refreshes playlists not refreshed in the last [maxAgeHours], quietly, one after another.
     * Called when the app starts and every hour while it runs.
     */
    fun refreshStale(maxAgeHours: Int) {
        if (maxAgeHours <= 0 || state.value is ImportState.Working) return
        scope.launch(Dispatchers.IO) {
            val cutoff = System.currentTimeMillis() - maxAgeHours * 3_600_000L
            val stale = db.playlists().getAllBlocking().filter { (it.refreshedAt ?: 0L) < cutoff && it.refreshedAt != null && it.id !in removing.value }
            for (playlist in stale) {
                if (state.value is ImportState.Working) return@launch
                state.value = ImportState.Working(playlist.name, "Refreshing", 0)
                runCatching { quietly { importInto(playlist.id, isNew = false) } }
                state.value = ImportState.Idle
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
            } finally {
                removing.value = removing.value - playlistId
                app.tvplayer.ui.components.Timing.note("Playlist removed", "${android.os.SystemClock.uptimeMillis() - started} ms")
            }
        }
    }

    /** Re-downloads any TV guide not updated in the last 12 hours. Called when the app starts. */
    fun refreshStaleGuides() {
        if (state.value is ImportState.Working) return
        scope.launch(Dispatchers.IO) {
            val cutoff = System.currentTimeMillis() - GUIDE_MAX_AGE
            val stale = db.playlists().getAllBlocking().filter { playlist ->
                playlist.id !in removing.value &&
                    playlist.guideUrls.isNotBlank() &&
                    playlist.refreshedAt != null &&
                    guideCheckedAt(playlist) < cutoff
            }
            for (playlist in stale) {
                if (state.value is ImportState.Working) return@launch
                runCatching { quietly { importGuide(playlist) } }
                // A quiet background refresh: no message unless something is already showing.
                if (state.value is ImportState.Working) state.value = ImportState.Idle
            }
        }
    }

    /** Fetches a series' seasons and episodes from its Xtream Codes server. */
    // A series' episode list, kept for half an hour so going back to a show doesn't ask the server again.
    private val seriesCache = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, SeriesDetails>>()

    /** The episode list fetched last time this session (however long ago), to show while it's checked. */
    fun cachedSeriesDetails(series: VodRow): SeriesDetails? =
        seriesCache["${series.playlistId}|${series.remoteId}|${series.name}"]?.second

    private fun freshSeriesDetails(series: VodRow): SeriesDetails? =
        seriesCache["${series.playlistId}|${series.remoteId}|${series.name}"]
            ?.takeIf { System.currentTimeMillis() - it.first < 30 * 60_000L }?.second

    suspend fun seriesDetails(series: VodRow, fresh: Boolean = false): SeriesDetails {
        if (!fresh) freshSeriesDetails(series)?.let { return it }
        val key = "${series.playlistId}|${series.remoteId}|${series.name}"
        // One at a time for a series: its page, opened while its episodes are already being fetched, waits for those.
        return seriesLocks.getOrPut(key) { kotlinx.coroutines.sync.Mutex() }.withLock {
            (if (fresh) null else freshSeriesDetails(series)) ?: loadSeriesDetails(series).also { seriesCache[key] = System.currentTimeMillis() to it }
        }
    }

    private val seriesLocks = java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.sync.Mutex>()

    /** The highlight has rested on [series]: its episodes fetched, so its page opens with them there. */
    suspend fun readySeries(series: VodRow) {
        // (Only where the provider has them to ask for in one go.)
        if (series.kind != ChannelEntity.KIND_SERIES || series.remoteId == null || cachedSeriesDetails(series) != null) return
        try {
            seriesDetails(series)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            // (The page will ask again, and say if it can't.)
        }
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
    fun acknowledge() {
        if (state.value !is ImportState.Working) state.value = ImportState.Idle
    }

    private fun runJob(block: () -> Unit) {
        if (state.value is ImportState.Working) return // one import at a time
        state.value = ImportState.Working("", "Starting", 0)
        scope.launch(Dispatchers.IO) {
            try {
                block()
            } catch (e: Exception) {
                state.value = ImportState.Failed(explain(e))
            }
        }
    }

    /** Downloads already made for the import in progress (address → file), read instead of the internet. */
    @Volatile private var prefetched: Map<String, java.io.File> = emptyMap()

    /**
     * Downloads everything an import reads, all at once and to files, before the database is touched:
     * an Xtream playlist's six lists (live, films and series, and their categories) together rather than
     * one after another, and nothing held up while the database is being written. Whatever fails to
     * download is simply read from the internet as before (and fails there with its own message).
     */
    private fun prefetch(playlist: PlaylistEntity): Map<String, java.io.File> {
        val dir = guideDir ?: return emptyMap()
        if (!dir.exists() && !dir.mkdirs()) return emptyMap()
        if (dir.usableSpace < 500L * 1024 * 1024) return emptyMap()
        val urls = if (playlist.type == PlaylistEntity.TYPE_XTREAM) {
            val account = XtreamAccount(playlist.address, playlist.username.orEmpty(), playlist.password.orEmpty())
            listOf("get_live_categories", "get_live_streams", "get_vod_categories", "get_vod_streams", "get_series_categories", "get_series")
                .map { XtreamUrls.api(account, it) }
        } else {
            listOf(playlist.address)
        }
        return downloadAll(dir, "import-${playlist.id}", urls)
    }

    /** [urls] downloaded side by side to files in [dir] (address → file); any that failed are left out. */
    private fun downloadAll(dir: java.io.File, prefix: String, urls: List<String>): Map<String, java.io.File> =
        kotlinx.coroutines.runBlocking(Dispatchers.IO) {
            urls.mapIndexed { index, url ->
                async {
                    val file = java.io.File(dir, "$prefix-$index.tmp")
                    runCatching {
                        fetch(url) { input -> file.outputStream().use { input.copyTo(it, 64 * 1024) } }
                        url to file
                    }.getOrElse {
                        file.delete()
                        null
                    }
                }
            }.awaitAll().filterNotNull().toMap()
        }

    private fun importInto(playlistId: Long, isNew: Boolean) {
        val playlist = db.playlists().getBlocking(playlistId) ?: throw IOException("That playlist no longer exists.")
        val began = android.os.SystemClock.uptimeMillis()
        state.value = ImportState.Working(playlist.name, "Downloading", 0)
        prefetched = runCatching { prefetch(playlist) }.getOrDefault(emptyMap())
        val downloaded = android.os.SystemClock.uptimeMillis()
        val imported = try {
            db.runInTransaction(
                Callable {
                    db.channels().deleteForPlaylistBlocking(playlistId)
                    val batch = Batch(playlist)
                    val guideUrls = if (playlist.type == PlaylistEntity.TYPE_XTREAM) {
                        importXtream(playlist, batch)
                    } else {
                        importM3u(playlist, batch)
                    }
                    batch.flush()
                    if (batch.total == 0) throw IOException("Nothing was found at that address.")
                    // When each film and series was added (kept beside the database, saved with it).
                    runCatching { added?.save(playlistId, batch.dates) }
                    val updated = playlist.copy(
                        guideUrls = guideUrls,
                        refreshedAt = System.currentTimeMillis(),
                        liveCount = batch.live,
                        movieCount = batch.movies,
                        seriesCount = batch.series,
                    )
                    db.playlists().updateBlocking(updated)
                    updated to batch
                },
            )
        } catch (e: Exception) {
            // A playlist that never finished its first import is not kept.
            if (isNew) db.playlists().deleteBlocking(playlistId)
            throw e
        } finally {
            prefetched.values.forEach { it.delete() }
            prefetched = emptyMap()
        }
        // For Settings › Updates and diagnostics › Speed.
        val saved = android.os.SystemClock.uptimeMillis()
        app.tvplayer.ui.components.Timing.note(
            "Playlist refresh",
            "${playlist.name}: downloaded in ${"%.1f".format(java.util.Locale.UK, (downloaded - began) / 1000.0)} s, " +
                "read and saved in ${"%.1f".format(java.util.Locale.UK, (saved - downloaded) / 1000.0)} s",
        )

        val (updated, batch) = imported
        var programmes = 0
        var guideNote: String? = null
        if (updated.guideUrls.isBlank()) {
            guideNote = "This playlist doesn't name a TV guide."
        } else {
            try {
                programmes = importGuide(updated)
            } catch (e: Exception) {
                guideNote = "The TV guide didn't load: ${explain(e)}"
            }
        }
        state.value = ImportState.Done(updated.name, batch.live, batch.movies, batch.series, programmes, guideNote)
    }

    /**
     * Downloads every guide the playlist names, links guide channels to the playlist's channels,
     * and stores programmes from a day ago to a week ahead for the channels that matched.
     * Returns the number of programmes stored.
     */
    /**
     * Runs a background refresh at low priority, so the guide, menus and the channel playing get the
     * TV box first and the refresh takes what's left. (Blocking work only: it stays on this thread.)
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

    private fun importGuide(playlist: PlaylistEntity): Int {
        val urls = playlist.guideUrls.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (urls.isEmpty()) return 0
        val began = android.os.SystemClock.uptimeMillis()
        var unchanged = false
        // Downloaded to files first (when there's room), so an unchanged guide can be recognised and
        // left as it is: no reading it again and rewriting every programme, which is the slow part.
        val files = downloadGuides(playlist, urls)
        try {
            val fingerprint = files?.let { guideFingerprint(playlist, it) }
            if (fingerprint != null && playlist.programmeCount > 0 && guideMarks.getProperty("hash.${playlist.id}") == fingerprint) {
                unchanged = true
                guideMarks.setProperty("checked.${playlist.id}", System.currentTimeMillis().toString())
                saveGuideMarks()
                return playlist.programmeCount
            }
            val stored = readGuide(playlist, urls, files?.map { it.first })
            if (fingerprint != null) {
                guideMarks.setProperty("hash.${playlist.id}", fingerprint)
                guideMarks.remove("checked.${playlist.id}")
                saveGuideMarks()
            }
            return stored
        } finally {
            files?.forEach { it.first?.delete() }
            // For Settings › Updates and diagnostics › Speed: everything else is slower while this runs.
            val took = (android.os.SystemClock.uptimeMillis() - began) / 1000
            val at = java.time.LocalTime.now().withNano(0).withSecond(0)
            app.tvplayer.ui.components.Timing.note(
                "TV guide download",
                if (unchanged) "unchanged since last time, checked in ${took} s at $at" else "took ${took} s, finished at $at",
            )
        }
    }

    /**
     * Downloads each of [playlist]'s guides to a file, with its SHA-256; a guide that failed has no file.
     * Null when there isn't room (then the guides are read straight from the internet, as before).
     */
    private fun downloadGuides(playlist: PlaylistEntity, urls: List<String>): List<Pair<java.io.File?, String?>>? {
        val dir = guideDir ?: return null
        if (!dir.exists() && !dir.mkdirs()) return null
        if (dir.usableSpace < 500L * 1024 * 1024) return null
        state.value = ImportState.Working(playlist.name, "TV guide", 0)
        // Several guides are downloaded side by side rather than one after another.
        val result = kotlinx.coroutines.runBlocking(Dispatchers.IO) {
            urls.mapIndexed { index, url ->
                async {
                    val file = java.io.File(dir, "guide-${playlist.id}-$index.tmp")
                    runCatching {
                        val digest = java.security.MessageDigest.getInstance("SHA-256")
                        fetch(url) { input ->
                            java.security.DigestInputStream(input, digest).use { hashed -> file.outputStream().use { hashed.copyTo(it, 64 * 1024) } }
                        }
                        file to digest.digest().joinToString("") { "%02x".format(it) }
                    }
                }
            }.awaitAll()
        }.map { attempt ->
            attempt.getOrElse {
                // One broken guide out of several should not lose the others; a single one failing is an error.
                if (urls.size == 1) throw it
                null to null
            }
        }
        result.forEach { (file, hash) -> if (hash == null) file?.delete() }
        return result.map { (file, hash) -> if (hash == null) null to null else file to hash }
    }

    /** One fingerprint for all of a playlist's guides, and its channels as they were matched to them. */
    private fun guideFingerprint(playlist: PlaylistEntity, files: List<Pair<java.io.File?, String?>>): String? {
        if (files.any { it.second == null }) return null
        return files.joinToString("|") { it.second.orEmpty() } + "|channels:" + (playlist.refreshedAt ?: 0L)
    }

    /** Reads [playlist]'s guides into the database: from [files] where downloaded already, else from the internet. */
    private fun readGuide(playlist: PlaylistEntity, urls: List<String>, files: List<java.io.File?>? = null): Int {
        val channels = db.channels().matchRowsBlocking(playlist.id)
        val now = System.currentTimeMillis()
        // A week of past programmes is kept, for catch-up.
        val keepFrom = now - 7 * DAY
        val keepTo = now + 7 * DAY
        state.value = ImportState.Working(playlist.name, "TV guide", 0)

        val total = db.runInTransaction(
            Callable {
                db.programmes().deleteForPlaylistBlocking(playlist.id)
                val matched = HashMap<String, String>() // variantKey -> guide channel id
                val rows = ArrayList<ProgrammeEntity>(GUIDE_BATCH)
                var stored = 0

                fun flush() {
                    if (rows.isEmpty()) return
                    db.programmes().insertAllBlocking(rows.toList())
                    stored += rows.size
                    rows.clear()
                    state.value = ImportState.Working(playlist.name, "TV guide", stored)
                }

                for ((index, url) in urls.withIndex()) {
                    val guideChannels = ArrayList<GuideChannel>()
                    var wanted: Set<String>? = null
                    val file = files?.getOrNull(index)
                    // Downloaded already but that guide failed: skip it, as reading it would fail again.
                    if (files != null && file == null) continue
                    try {
                        val open: ((InputStream) -> Unit) -> Unit = { read ->
                            if (file != null) file.inputStream().buffered(64 * 1024).use { read(it) } else fetch(url, read)
                        }
                        open { input ->
                            XmltvParser.parse(
                                input,
                                onChannel = { guideChannels.add(it) },
                                onProgramme = { programme ->
                                    // Guides list their channels first, so matching happens once, at the first programme.
                                    val ids = wanted ?: matchNew(channels, guideChannels, matched).also { wanted = it }
                                    if (programme.channelId in ids &&
                                        programme.stopMillis > keepFrom &&
                                        programme.startMillis < keepTo
                                    ) {
                                        rows.add(
                                            ProgrammeEntity(
                                                playlistId = playlist.id,
                                                channelGuideId = programme.channelId,
                                                start = programme.startMillis,
                                                stop = programme.stopMillis,
                                                title = programme.title,
                                                subTitle = programme.subTitle,
                                                description = programme.description,
                                                category = programme.categories.firstOrNull(),
                                                season = programme.season,
                                                episode = programme.episode,
                                            ),
                                        )
                                        if (rows.size >= GUIDE_BATCH) flush()
                                    }
                                },
                            )
                        }
                    } catch (e: Exception) {
                        // One broken guide out of several should not lose the others.
                        if (urls.size == 1) throw e
                    }
                    if (wanted == null) matchNew(channels, guideChannels, matched)
                }
                flush()

                for (channel in channels) {
                    db.channels().setEpgIdBlocking(playlist.id, channel.variantKey, matched[channel.variantKey])
                }
                db.playlists().getBlocking(playlist.id)?.let { current ->
                    db.playlists().updateBlocking(
                        current.copy(guideRefreshedAt = System.currentTimeMillis(), programmeCount = stored),
                    )
                }
                stored
            },
        )
        return total
    }

    /**
     * Matches the channels not matched yet against one guide's channel list, records the matches in
     * [matched], and returns the guide channel ids newly matched (the ones to keep programmes for).
     * A guide with no channel list is matched on the playlist's own guide ids alone.
     */
    private fun matchNew(
        channels: List<MatchRow>,
        guideChannels: List<GuideChannel>,
        matched: MutableMap<String, String>,
    ): Set<String> {
        val pending = channels.filter { it.variantKey !in matched }
        val found = HashSet<String>()
        if (guideChannels.isEmpty()) {
            for (channel in pending) {
                val id = channel.guideId?.takeIf { it.isNotBlank() } ?: continue
                matched[channel.variantKey] = id
                found.add(id)
            }
            return found
        }
        val results = EpgMatcher.match(pending.map { ChannelRef(name = it.name, tvgId = it.guideId) }, guideChannels)
        pending.zip(results).forEach { (channel, match) ->
            if (match != null) {
                matched[channel.variantKey] = match.guideId
                found.add(match.guideId)
            }
        }
        return found
    }

    /** Returns the guide address for the account. */
    private fun importXtream(playlist: PlaylistEntity, batch: Batch): String {
        val account = XtreamAccount(playlist.address, playlist.username.orEmpty(), playlist.password.orEmpty())

        batch.step = "Live channels"
        val liveGroups = categories(account, "get_live_categories")
        fetch(XtreamUrls.api(account, "get_live_streams")) { input ->
            XtreamParser.parseStreams(input) { stream ->
                batch.add(
                    kind = ChannelEntity.KIND_LIVE,
                    name = stream.name,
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

        // Not every provider has films or series; their absence should not fail the whole import.
        batch.step = "Films"
        optional {
            val filmGroups = categories(account, "get_vod_categories")
            fetch(XtreamUrls.api(account, "get_vod_streams")) { input ->
                XtreamParser.parseStreams(input) { film ->
                    batch.add(
                        kind = ChannelEntity.KIND_MOVIE,
                        name = film.name,
                        url = XtreamUrls.movie(account, film.streamId, film.containerExtension),
                        remoteId = film.streamId,
                        logo = film.icon,
                        group = filmGroups[film.categoryId],
                        added = film.added,
                    )
                }
            }
        }

        batch.step = "Series"
        optional {
            val seriesGroups = categories(account, "get_series_categories")
            fetch(XtreamUrls.api(account, "get_series")) { input ->
                XtreamParser.parseSeries(input) { series ->
                    batch.add(
                        kind = ChannelEntity.KIND_SERIES,
                        name = series.name,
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
        batch.step = "Reading playlist"
        var guideUrls = emptyList<String>()
        fetch(playlist.address) { input ->
            M3uParser.parse(input.reader(), onHeader = { header -> guideUrls = header.guideUrls }) { entry ->
                batch.add(
                    kind = entry.kind.name.lowercase(),
                    name = entry.name,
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

    private fun categories(account: XtreamAccount, action: String): Map<String?, String> {
        val names = HashMap<String?, String>()
        optional {
            fetch(XtreamUrls.api(account, action)) { input ->
                XtreamParser.parseCategories(input) { category -> names[category.id] = category.name }
            }
        }
        return names
    }

    private inline fun optional(block: () -> Unit) {
        try {
            block()
        } catch (e: IOException) {
            // skipped
        } catch (e: XtreamException) {
            // skipped
        }
    }

    /** Collects rows and writes them to the database a few hundred at a time. */
    private inner class Batch(private val playlist: PlaylistEntity) {
        private val rows = ArrayList<ChannelEntity>(BATCH_SIZE)
        var step = ""
        var total = 0
        var live = 0
        var movies = 0
        var series = 0
        /** Each film and series' key and the provider's date for it, if any (see [AddedDatesStore]). */
        val dates = ArrayList<Pair<String, Long?>>()

        fun add(
            kind: String,
            name: String,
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
            val isLive = kind == ChannelEntity.KIND_LIVE
            if (!isLive) dates += AddedDatesStore.key(kind, remoteId, url) to added
            val info = if (isLive) ChannelVariants.analyse(name) else null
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
                    epgId = guideId?.takeIf { it.isNotBlank() },
                    catchupDays = catchupDays,
                    catchupType = catchupType,
                    catchupSource = catchupSource,
                    userAgent = userAgent,
                    referrer = referrer,
                    position = total,
                ),
            )
            total++
            when (kind) {
                ChannelEntity.KIND_LIVE -> live++
                ChannelEntity.KIND_MOVIE -> movies++
                ChannelEntity.KIND_SERIES -> series++
            }
            if (rows.size >= BATCH_SIZE) flush()
        }

        fun flush() {
            if (rows.isEmpty()) return
            db.channels().insertAllBlocking(rows.toList())
            rows.clear()
            state.value = ImportState.Working(playlist.name, step, total)
        }
    }

    private fun <T> fetch(url: String, block: (InputStream) -> T): T {
        // Downloaded already for this import: read from the file.
        prefetched[url]?.let { file -> return file.inputStream().buffered(64 * 1024).use { block(it) } }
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
        const val BATCH_SIZE = 500
        /** Rows cleared at a time when removing a playlist. */
        const val REMOVE_BATCH = 20_000
        const val GUIDE_BATCH = 1000
        const val DAY = 86_400_000L
        const val GUIDE_MAX_AGE = 12 * 3_600_000L
        const val USER_AGENT = "Northlight/0.1 (Android TV)"
    }
}
