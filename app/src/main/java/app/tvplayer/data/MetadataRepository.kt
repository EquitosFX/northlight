package app.tvplayer.data

import app.tvplayer.core.seasonal.Christmas
import app.tvplayer.core.tmdb.TmdbEpisode
import app.tvplayer.core.tmdb.TmdbCredit
import app.tvplayer.core.movienight.PickFacts
import app.tvplayer.core.movienight.Found
import app.tvplayer.core.movienight.MovieNight
import app.tvplayer.core.tmdb.FavouriteGenre
import app.tvplayer.core.tmdb.LibraryIndex
import app.tvplayer.core.tmdb.TitleCleaner
import app.tvplayer.core.tmdb.TmdbPerson
import app.tvplayer.core.tmdb.TmdbParser
import app.tvplayer.core.tmdb.TmdbUrls
import app.tvplayer.core.vod.VodVersions
import app.tvplayer.data.db.AppDatabase
import app.tvplayer.data.db.ChannelEntity
import app.tvplayer.data.db.MetadataEntity
import app.tvplayer.data.db.VodRow
import app.tvplayer.ui.components.attempt
import java.io.IOException
import java.net.UnknownHostException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Looks films and series up on TMDB with the viewer's own key, and caches the answers.
 * Without a key, or offline, look-ups quietly return nothing and the screens use the playlist's own details.
 */
class MetadataRepository(
    private val db: AppDatabase,
    private val http: OkHttpClient,
    private val settings: SettingsRepository,
    /** Where IMDb ids and OMDb ratings are kept between runs. */
    private val extrasFile: java.io.File? = null,
    private val fixes: TitleFixes? = null,
) {
    /** "imdb.movie.123" → "tt…"; "ratings.tt…" → "time|imdb|rt|mc". */
    // (Read when it's first wanted, always away from the screen's own thread: it grows to thousands of lines,
    // and used to be read while Skyfall's first screen was being built.)
    private val extras by lazy {
        java.util.Properties().also { props ->
            runCatching { extrasFile?.takeIf { it.exists() }?.inputStream()?.buffered()?.use(props::load) }
        }
    }

    /** Many small additions close together are written to the file once. */
    @Volatile private var saveQueued = false
    private val saver by lazy {
        java.util.concurrent.Executors.newSingleThreadScheduledExecutor { work -> Thread(work, "extras-saver").apply { isDaemon = true } }
    }
    private fun saveExtrasSoon() {
        if (saveQueued) return
        saveQueued = true
        saver.schedule({
            saveQueued = false
            saveExtras()
        }, 5, java.util.concurrent.TimeUnit.SECONDS)
    }

    private fun saveExtras() = synchronized(extras) {
        runCatching { extrasFile?.outputStream()?.use { extras.store(it, null) } }
    }

    /** The IMDb id of a TMDB film or series ("tt…"), kept once found. Needs a TMDB key. */
    suspend fun imdbId(tmdbId: Long, isSeries: Boolean): String? = withContext(Dispatchers.IO) {
        val name = "imdb.${if (isSeries) "tv" else "movie"}.$tmdbId"
        extras.getProperty(name)?.let { return@withContext it.ifEmpty { null } }
        val key = settings.tmdbKey.first().trim()
        if (key.isEmpty()) return@withContext null
        val url = "https://api.themoviedb.org/3/${if (isSeries) "tv" else "movie"}/$tmdbId/external_ids?language=en-GB"
        val found = runCatching { app.tvplayer.core.extras.Omdb.imdbIdFromTmdb(get(url, key)) }.getOrElse { return@withContext null }
        extras.setProperty(name, found.orEmpty())
        saveExtras()
        found
    }

    /**
     * IMDb, Rotten Tomatoes and Metacritic ratings from OMDb, beside TMDB's own. Needs an OMDb key (and a
     * TMDB key, to find the IMDb id). Kept for a week.
     */
    suspend fun ratings(info: MetadataEntity?, isSeries: Boolean): app.tvplayer.core.extras.Ratings? = withContext(Dispatchers.IO) {
        val tmdbId = info?.tmdbId ?: return@withContext null
        val omdb = settings.omdbKey.first().trim()
        if (omdb.isEmpty()) return@withContext null
        val imdb = imdbId(tmdbId, isSeries) ?: return@withContext null
        extras.getProperty("ratings.$imdb")?.let { kept ->
            val at = kept.substringBefore("|").toLongOrNull() ?: 0L
            if (System.currentTimeMillis() - at < WEEK_MILLIS) {
                return@withContext app.tvplayer.core.extras.Ratings.decode(kept.substringAfter("|")).takeIf { !it.isEmpty }
            }
        }
        val text = runCatching {
            http.newCall(Request.Builder().url(app.tvplayer.core.extras.Omdb.url(imdb, omdb)).build()).execute().use { it.body?.string() }
        }.getOrNull() ?: return@withContext null
        // (Turned down for now, say at its daily limit, isn't "no ratings": that's asked again next time.)
        val found = app.tvplayer.core.extras.Omdb.parse(text)
            ?: if (app.tvplayer.core.extras.Omdb.notKnown(text)) app.tvplayer.core.extras.Ratings(null, null, null) else return@withContext null
        extras.setProperty("ratings.$imdb", "${System.currentTimeMillis()}|${found.encode()}")
        saveExtras()
        found.takeIf { !it.isEmpty }
    }

    /** Null if an OMDb key works, else why not. */
    suspend fun checkOmdbKey(key: String): String? = withContext(Dispatchers.IO) {
        try {
            val text = http.newCall(Request.Builder().url(app.tvplayer.core.extras.Omdb.url(app.tvplayer.core.extras.Omdb.TEST_ID, key)).build())
                .execute().use { it.body?.string().orEmpty() }
            app.tvplayer.core.extras.Omdb.error(text) ?: if (app.tvplayer.core.extras.Omdb.parse(text) != null) null else "OMDb didn't answer as expected."
        } catch (e: UnknownHostException) {
            "Couldn't reach OMDb. Check the internet connection."
        } catch (e: Exception) {
            e.message ?: "The check failed."
        }
    }

    private class KeyRejected : IOException("TMDB didn't accept that key.")

    /** The playlist's films and series, indexed by cleaned title, and which playlists it's of; made again when they change. */
    @Volatile private var index: Pair<String, LibraryIndex>? = null

    // Details looked up this session, for showing straight away when a screen opens again.
    private val recent = android.util.LruCache<String, MetadataEntity>(600)

    /** The details found last time for this title, without waiting; null if not looked up yet. */
    fun peek(name: String, kind: String): MetadataEntity? = recent.get("$kind|$name")

    suspend fun lookup(name: String, kind: String): MetadataEntity? =
        // (Looked up already since Skyfall opened: nothing to wait for. Choosing another title clears it.)
        recent.get("$kind|$name")?.takeIf { hasKey() }
            ?: lookupStored(name, kind)?.also { recent.put("$kind|$name", it) }

    /**
     * Details found but not in the database yet, by where they're kept. (A playlist or guide being refreshed
     * holds up every other save until it's done: the screen has its answer meanwhile, and this holds it.)
     */
    private val unsaved = java.util.concurrent.ConcurrentHashMap<String, MetadataEntity>()
    private val saving = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private suspend fun kept(cacheKey: String): MetadataEntity? = unsaved[cacheKey] ?: db.metadata().get(cacheKey)

    /** Saves [entry] without anyone waiting for it. */
    private fun keep(entry: MetadataEntity) {
        unsaved[entry.cacheKey] = entry
        saving.launch {
            // (The newest for this title, should there have been another since.)
            val latest = unsaved[entry.cacheKey] ?: return@launch
            try {
                db.metadata().save(latest)
            } catch (e: Exception) {
                // (Not saved, say with the box full: looked up again another time.)
            }
            unsaved.remove(entry.cacheKey, latest)
        }
    }

    /**
     * A film is being played from its page, where these are its details. The player and Continue watching know
     * it only by [title], without its year: kept under that too, so Home and the suggestions have the film that
     * was watched, not the best known of the same name. (Apart from a title looked up by name, so a copy in the
     * playlists that doesn't say its year keeps its own details.)
     */
    fun playedAs(title: String, info: MetadataEntity) {
        if (!info.found) return
        val key = playedKey(title)
        if (recent.get(key)?.tmdbId == info.tmdbId) return
        val entry = info.copy(cacheKey = key)
        recent.put(key, entry)
        // (Suggestions for the other film of this name aren't for this one.)
        suggested.remove(WatchedTitle(title.trim(), isSeries = false))
        keep(entry)
    }

    private fun playedKey(title: String) = "played|" + title.trim().lowercase()

    /** [peek] for a title as the player and Continue watching have it. */
    fun peekPlayed(title: String, kind: String): MetadataEntity? =
        (if (kind == ChannelEntity.KIND_MOVIE) recent.get(playedKey(title)) else null) ?: peek(title, kind)

    /** [lookup] for a title as the player and Continue watching have it: a film's details as they were on its page. */
    suspend fun lookupPlayed(title: String, kind: String): MetadataEntity? =
        (if (kind == ChannelEntity.KIND_MOVIE && hasKey()) played(title) else null) ?: lookup(title, kind)

    private suspend fun played(title: String): MetadataEntity? {
        val key = playedKey(title)
        return recent.get(key) ?: withContext(Dispatchers.IO) { attempt { kept(key) }.getOrNull() }?.also { recent.put(key, it) }
    }

    private suspend fun lookupStored(name: String, kind: String): MetadataEntity? = withContext(Dispatchers.IO) {
        val key = settings.tmdbKey.first().trim()
        if (key.isEmpty()) return@withContext null
        val type = if (kind == ChannelEntity.KIND_SERIES) "tv" else "movie"
        val (title, year) = TitleCleaner.clean(name)
        val cacheKey = cacheKeyOf(type, title, year)
        val now = System.currentTimeMillis()
        // The viewer's own choice of which title this is (Wrong details? on its page).
        val chosen = synchronized(extras) { extras.getProperty("choice.$cacheKey") }?.toLongOrNull()

        val cached = kept(cacheKey)
        if (cached != null && (cached.found || cached.fetchedAt > now - RETRY_MISS_MILLIS) && (chosen == null || cached.tmdbId == chosen)) {
            return@withContext cached.takeIf { it.found }
        }
        try {
            val bestId = chosen ?: run {
                var best = TmdbParser.pickBest(TmdbParser.parseSearch(get(TmdbUrls.search(type, title, year), key)), title, year)
                // Playlists sometimes have the wrong year; try once more without it.
                if (best == null && year != null) {
                    best = TmdbParser.pickBest(TmdbParser.parseSearch(get(TmdbUrls.search(type, title, null), key)), title, null)
                }
                best?.id
            }
            val entry = if (bestId == null) {
                MetadataEntity(cacheKey = cacheKey, found = false, fetchedAt = now)
            } else {
                val details = TmdbParser.parseDetails(get(TmdbUrls.details(type, bestId), key))
                MetadataEntity(
                    cacheKey = cacheKey,
                    found = true,
                    fetchedAt = now,
                    tmdbId = details.id,
                    title = details.title,
                    year = details.year,
                    overview = details.overview,
                    poster = details.poster,
                    backdrop = details.backdrop,
                    rating = details.rating,
                    runtimeMinutes = details.runtimeMinutes,
                    genres = details.genres.joinToString(", "),
                    people = (details.directors.map { "D" to it } + details.cast.map { "C" to it })
                        .joinToString("\n") { (kind, p) ->
                            listOf(kind, p.id.toString(), p.name, p.role.orEmpty(), p.photo.orEmpty())
                                .joinToString("\t") { it.replace('\t', ' ').replace('\n', ' ') }
                        },
                    seasons = details.seasons,
                )
            }
            keep(entry)
            entry.takeIf { it.found }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Where a title's details are kept. Titles without a year are looked up again once with this
     * build's better matching (several series share a name like "From"; the first TMDB listed was used).
     */
    private fun cacheKeyOf(type: String, title: String, year: Int?): String = metadataCacheKey(type, title, year)

    /** The titles on TMDB this could be, for choosing the right one when the details are wrong. */
    suspend fun candidates(name: String, kind: String, most: Int = 8): List<app.tvplayer.core.tmdb.TmdbResult> = withContext(Dispatchers.IO) {
        val key = settings.tmdbKey.first().trim()
        if (key.isEmpty()) return@withContext emptyList()
        val type = if (kind == ChannelEntity.KIND_SERIES) "tv" else "movie"
        val (title, _) = TitleCleaner.clean(name)
        runCatching { TmdbParser.parseSearch(get(TmdbUrls.search(type, title, null), key)) }.getOrDefault(emptyList())
            .sortedByDescending { it.votes }.take(most)
    }

    /** The viewer says which TMDB title this is: its details (pictures, episode names, runtimes) from that one from now on. */
    suspend fun choose(name: String, kind: String, tmdbId: Long): MetadataEntity? {
        val type = if (kind == ChannelEntity.KIND_SERIES) "tv" else "movie"
        val (title, year) = TitleCleaner.clean(name)
        synchronized(extras) { extras.setProperty("choice.${cacheKeyOf(type, title, year)}", tmdbId.toString()) }
        saveExtras()
        val before = recent.remove("$kind|$name")
        val found = lookup(name, kind)
        // Played already under the wrong details: Home has the right ones from now on too.
        val playedTitle = before?.title?.takeIf { kind == ChannelEntity.KIND_MOVIE }
        if (found != null && playedTitle != null && played(playedTitle)?.tmdbId == before?.tmdbId) playedAs(playedTitle, found)
        return found
    }

    suspend fun hasKey(): Boolean = settings.tmdbKey.first().isNotBlank()

    /** People whose names match [text]; empty without a key or when offline. */
    suspend fun searchPeople(text: String): List<TmdbPerson> = withContext(Dispatchers.IO) {
        val key = settings.tmdbKey.first().trim()
        if (key.isEmpty()) return@withContext emptyList()
        try {
            TmdbParser.parsePeopleSearch(get(TmdbUrls.searchPerson(text), key)).take(6)
        } catch (e: Exception) {
            emptyList()
        }
    }

    /** Everything [personId] worked on that is in the viewer's playlists, newest first. Null when it can't be checked. */
    suspend fun personInLibrary(personId: Long): List<VodRow>? = withContext(Dispatchers.IO) {
        val key = settings.tmdbKey.first().trim()
        if (key.isEmpty()) return@withContext null
        try {
            val credits = TmdbParser.parseCredits(get(TmdbUrls.personCredits(personId), key))
            libraryIndex().rows(credits)
        } catch (e: Exception) {
            null
        }
    }

    // Kept between openings too (in the extras file), a title with no artwork included, so it's asked for
    // once. By films and series apart: TMDB numbers them separately, and the same number is two titles.
    private val logos = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val seasons = java.util.concurrent.ConcurrentHashMap<Pair<Long, Int>, List<TmdbEpisode>>()

    /** The series' name as artwork (its title logo), or null. Needs a TMDB key. */
    /** The title logo found earlier, without waiting. */
    fun peekLogo(tmdbId: Long?, isSeries: Boolean): String? = tmdbId?.let { knownLogo(logoKey(it, isSeries)) }?.ifEmpty { null }

    private fun logoKey(tmdbId: Long, isSeries: Boolean) = (if (isSeries) "logo.tv." else "logo.film.") + tmdbId

    /** The logo's address, "" when TMDB has none (asked again after a month), or null when not asked yet. */
    private fun knownLogo(name: String): String? {
        logos[name]?.let { return it }
        val kept = synchronized(extras) { extras.getProperty(name) } ?: return null
        val url = kept.substringAfter('|')
        val at = kept.substringBefore('|').toLongOrNull() ?: 0L
        if (url.isEmpty() && System.currentTimeMillis() - at > 30 * 86_400_000L) return null
        logos[name] = url
        return url
    }

    suspend fun titleLogo(tmdbId: Long, isSeries: Boolean): String? = withContext(Dispatchers.IO) {
        val name = logoKey(tmdbId, isSeries)
        knownLogo(name)?.let { return@withContext it.ifEmpty { null } }
        val key = settings.tmdbKey.first().trim()
        if (key.isEmpty()) return@withContext null
        // (Not answered, say with no network: nothing is remembered, so it's asked again next time.)
        val logo = runCatching { TmdbParser.parseLogo(get(TmdbUrls.images(if (isSeries) "tv" else "movie", tmdbId), key)) }
            .getOrElse { return@withContext null }
        logos[name] = logo.orEmpty()
        synchronized(extras) { extras.setProperty(name, "${System.currentTimeMillis()}|${logo.orEmpty()}") }
        saveExtrasSoon()
        logo
    }

    /** Trailers asked for since Skyfall opened ("" for a title with none). */
    private val trailers = java.util.concurrent.ConcurrentHashMap<Pair<Long, Boolean>, String>()

    /** For the walkthrough: a trailer as if TMDB had given it. */
    @androidx.annotation.VisibleForTesting
    fun knowTrailer(tmdbId: Long, isSeries: Boolean, youtubeId: String) {
        trailers[tmdbId to isSeries] = youtubeId
    }

    /** The YouTube id of a film's or series' trailer, or null. Needs a TMDB key. */
    suspend fun trailer(tmdbId: Long, isSeries: Boolean): String? = withContext(Dispatchers.IO) {
        trailers[tmdbId to isSeries]?.let { return@withContext it.ifEmpty { null } }
        val key = settings.tmdbKey.first().trim()
        if (key.isEmpty()) return@withContext null
        // (Not answered: nothing is remembered, so it's asked again next time.)
        val found = runCatching { TmdbParser.parseTrailer(get(TmdbUrls.videos(if (isSeries) "tv" else "movie", tmdbId), key)) }
            .getOrElse { return@withContext null }
        trailers[tmdbId to isSeries] = found.orEmpty()
        found
    }

    /** TMDB's episodes for one season (titles, descriptions, stills), or empty. Needs a TMDB key. */
    suspend fun season(tmdbId: Long, season: Int): List<TmdbEpisode> = withContext(Dispatchers.IO) {
        seasons[tmdbId to season]?.let { return@withContext it }
        val key = settings.tmdbKey.first().trim()
        if (key.isEmpty()) return@withContext emptyList()
        val found = runCatching { TmdbParser.parseSeason(get(TmdbUrls.season(tmdbId, season), key)) }.getOrNull() ?: return@withContext emptyList()
        seasons[tmdbId to season] = found
        found
    }

    /** Titles found, and which playlists they're of: loaded again, a playlist gives every title a new number. */
    private class Of<T>(val playlists: String, val found: T)

    /** Suggestions already worked out this session, by watched title: each with all its copies, best first. */
    private val suggested = java.util.concurrent.ConcurrentHashMap<WatchedTitle, Of<List<List<VodRow>>>>()

    /** The last suggestion rows, kept between runs so Home shows them at once while fresh ones are found. */
    private val savedSuggestions: java.io.File? = extrasFile?.parentFile?.resolve("home-suggestions.txt")

    /** Where the time went the last time suggestions were worked out (for Settings › Speed). */
    @Volatile var lastSuggestionSteps: String? = null
        private set

    /** The suggestion rows from last time (titles still in the playlists), straight away. */
    suspend fun savedRecommendations(): List<Pair<WatchedTitle, List<VodRow>>> = withContext(Dispatchers.IO) {
        val file = savedSuggestions?.takeIf { it.exists() } ?: return@withContext emptyList()
        runCatching {
            file.readLines().mapNotNull { line ->
                val parts = line.split('\t')
                if (parts.size < 3) return@mapNotNull null
                val ids = parts[2].split(',').mapNotNull { it.toLongOrNull() }
                val byId = db.channels().vodRows(ids).associateBy { it.id }
                val rows = ids.mapNotNull { byId[it] }.map { ChannelsRepository.asShow(it) }
                if (rows.isEmpty()) null else WatchedTitle(parts[1], parts[0] == "S") to rows
            }
        }.getOrDefault(emptyList())
    }

    private fun saveRecommendations(rails: List<Pair<WatchedTitle, List<VodRow>>>) {
        val file = savedSuggestions ?: return
        runCatching {
            file.writeText(rails.joinToString("\n") { (title, rows) ->
                (if (title.isSeries) "S" else "F") + "\t" + title.name.replace('\t', ' ').replace('\n', ' ') + "\t" + rows.joinToString(",") { it.id.toString() }
            })
        }
    }

    /**
     * Films and series in the viewer's playlists that TMDB recommends for the ones they've watched,
     * one list per watched title (most recent first). Titles already watched are left out. Empty without a key.
     */
    private val likeThis = java.util.concurrent.ConcurrentHashMap<String, Of<List<VodRow>>>()
    /** By kind: when it was asked, and what was found. */
    private val trendingCache = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, Of<List<VodRow>>>>()

    /**
     * "Trending now" in Films or Series: what TMDB says is trending this week, from the playlists, in
     * TMDB's order. Kept for six hours. Empty without a TMDB key.
     */
    suspend fun trending(kind: String): List<VodRow> = withContext(Dispatchers.IO) {
        val playlists = libraryStamp()
        trendingCache[kind]?.let { (at, kept) ->
            if (kept.playlists == playlists && System.currentTimeMillis() - at < 6 * 3_600_000L) return@withContext kept.found
        }
        val key = settings.tmdbKey.first().trim()
        if (key.isEmpty()) return@withContext emptyList()
        val series = kind == ChannelEntity.KIND_SERIES
        val type = if (series) "tv" else "movie"
        val index = libraryIndex()
        val pages = (1..4).mapNotNull { page ->
            attempt { index.rows(TmdbParser.parseRecommendations(get(TmdbUrls.trending(type, page), key), type)) }.getOrNull()
        }
        // (TMDB couldn't be reached: nothing is remembered, so it's asked again next time.)
        if (pages.isEmpty()) return@withContext emptyList()
        val found = pages.flatten()
            .map { ChannelsRepository.asShow(it) }
            .filter { (it.kind == ChannelEntity.KIND_SERIES) == series }
        trendingCache[kind] = System.currentTimeMillis() to Of(playlists, found)
        found
    }

    /**
     * Films (or series) like [row] that are in the playlists: TMDB's suggestions for it, best match first.
     * Empty without a TMDB key or when TMDB doesn't know it.
     */
    suspend fun like(row: VodRow): List<VodRow> = likeOrNull(row).orEmpty()

    /** [like], or null when TMDB couldn't be asked (which isn't remembered). */
    private suspend fun likeOrNull(row: VodRow): List<VodRow>? = withContext(Dispatchers.IO) {
        val cacheKey = row.kind + "|" + row.name
        val playlists = libraryStamp()
        likeThis[cacheKey]?.let { if (it.playlists == playlists) return@withContext it.found }
        val key = settings.tmdbKey.first().trim()
        if (key.isEmpty()) return@withContext emptyList()
        val series = row.kind == ChannelEntity.KIND_SERIES
        val id = lookup(row.name, row.kind)?.tmdbId ?: return@withContext emptyList()
        val type = if (series) "tv" else "movie"
        val own = TitleCleaner.clean(row.name).first.lowercase().filter(Char::isLetterOrDigit)
        val found = attempt {
            libraryIndex().rows(TmdbParser.parseRecommendations(get(TmdbUrls.recommendations(type, id), key), type))
        }.getOrElse { return@withContext null }
            .map { ChannelsRepository.asShow(it) }
            .filter { (it.kind == ChannelEntity.KIND_SERIES) == series }
            .filterNot { TitleCleaner.clean(it.name).first.lowercase().filter(Char::isLetterOrDigit) == own }
            .distinctBy { it.kind + it.name }
            .take(20)
        likeThis[cacheKey] = Of(playlists, found)
        found
    }

    /**
     * The genre watched most (weighted by [weight], e.g. minutes watched) among [watched] titles, and
     * popular titles in it from the playlists that haven't been watched: "More crime for you".
     */
    suspend fun genrePicks(
        watched: List<WatchedTitle>,
        /** Addresses of films watched to the end, left out in any copy. */
        finished: Set<String> = emptySet(),
        /** Titles Home's other rows suggest already, so this one brings different ones. */
        shown: List<VodRow> = emptyList(),
        weight: (WatchedTitle) -> Double,
    ): Pair<String, List<VodRow>>? = withContext(Dispatchers.IO) {
        val key = settings.tmdbKey.first().trim()
        if (key.isEmpty() || watched.isEmpty()) return@withContext null
        val genre = FavouriteGenre.of(
            watched.take(12).mapNotNull { title ->
                val info = lookupPlayed(title.name, if (title.isSeries) ChannelEntity.KIND_SERIES else ChannelEntity.KIND_MOVIE) ?: return@mapNotNull null
                FavouriteGenre.Seen(title.isSeries, info.genres.split(",").map { it.trim() }.filter { it.isNotEmpty() }, weight(title))
            },
        ) ?: return@withContext null
        val type = if (genre.isSeries) "tv" else "movie"
        val seen = watched.map { seenKey(it.name, it.isSeries) }.toSet()
        val elsewhere = shown.map { it.kind + VodVersions.key(it.name) }.toSet()
        val index = libraryIndex()
        val found = LinkedHashMap<String, VodRow>()
        for (page in 1..GENRE_PAGES) {
            val copies = attempt { index.copies(TmdbParser.parseRecommendations(get(TmdbUrls.discover(type, genre.tmdbId, page), key), type)) }.getOrDefault(emptyList())
            unwatched(copies, seen, finished).filterNot { it.kind + VodVersions.key(it.name) in elsewhere }.forEach { found.putIfAbsent(it.kind + it.name, it) }
            if (found.size >= 20) break
        }
        if (found.size < 3) null else genre.name to found.values.take(20)
    }

    /** How a title is known among those watched, whichever copy it is. */
    private fun seenKey(name: String, series: Boolean) =
        (if (series) "S" else "F") + TitleCleaner.clean(name).first.lowercase().filter(Char::isLetterOrDigit)

    /**
     * The best copy of each title in [copies] that hasn't been watched: not among those played lately
     * ([seen], as [seenKey]), nor a film with any copy of it [finished]. (A series is made of episodes: one
     * watched isn't the whole series.)
     */
    private fun unwatched(copies: List<List<VodRow>>, seen: Set<String>, finished: Set<String>): List<VodRow> =
        copies.mapNotNull { of ->
            val row = of.firstOrNull()?.let { ChannelsRepository.asShow(it) } ?: return@mapNotNull null
            val series = row.kind == ChannelEntity.KIND_SERIES
            row.takeIf { seenKey(row.name, series) !in seen && (series || of.none { it.url in finished }) }
        }

    suspend fun recommendations(
        watched: List<WatchedTitle>,
        titles: Int = 3,
        /** Addresses of films watched to the end, left out in any copy. */
        finished: Set<String> = emptySet(),
    ): List<Pair<WatchedTitle, List<VodRow>>> =
        withContext(Dispatchers.IO) {
            val key = settings.tmdbKey.first().trim()
            if (key.isEmpty() || watched.isEmpty()) return@withContext emptyList()
            val seen = watched.map { seenKey(it.name, it.isSeries) }.toSet()
            val started = android.os.SystemClock.uptimeMillis()
            val playlists = libraryStamp()
            val index = libraryIndex()
            val indexed = android.os.SystemClock.uptimeMillis()
            // Every watched title looked up at once, rather than one after another.
            val found = kotlinx.coroutines.coroutineScope {
                watched.take(titles * 2).map { title ->
                    async {
                        suggested[title]?.takeIf { it.playlists == playlists }?.found ?: run {
                            val info = lookupPlayed(title.name, if (title.isSeries) ChannelEntity.KIND_SERIES else ChannelEntity.KIND_MOVIE)
                            val id = info?.tmdbId ?: return@async null
                            val type = if (title.isSeries) "tv" else "movie"
                            try {
                                index.copies(TmdbParser.parseRecommendations(get(TmdbUrls.recommendations(type, id), key), type))
                            } catch (e: Exception) {
                                return@async null
                            }.also { suggested[title] = Of(playlists, it) }
                        }
                    }
                }.awaitAll()
            }
            // (Nothing answered, say with no network: last time's rows stay, and stay saved.)
            if (found.all { it == null }) return@withContext savedRecommendations()
            val shown = HashSet<Long>()
            val rails = watched.take(titles * 2).zip(found).mapNotNull { (title, copies) ->
                copies ?: return@mapNotNull null
                // Each suggestion appears once across the lists; M3U episodes collapse to their show.
                val fresh = unwatched(copies, seen, finished)
                    .distinctBy { it.kind + it.name }
                    .filter { shown.add(it.id) }
                if (fresh.isEmpty()) null else title to fresh.take(20)
            }.take(titles)
            val done = android.os.SystemClock.uptimeMillis()
            lastSuggestionSteps = "library ${indexed - started} ms, TMDB ${done - indexed} ms"
            saveRecommendations(rails)
            rails
        }

    /**
     * Movie Night: searches TMDB for titles that fit [answers], keeps the ones in the viewer's
     * playlists, and returns up to [count] with their details and what sets each apart. Looser
     * searches are tried when too few are found. Null without a TMDB key.
     */
    suspend fun movieNight(
        answers: Map<String, String>,
        watched: List<WatchedTitle>,
        count: Int = 6,
        /** Titles (by id) already offered, for "Show me others". */
        exclude: Set<Long> = emptySet(),
        /** Addresses of films watched to the end, left out in any copy. */
        finished: Set<String> = emptySet(),
    ): List<MoviePick>? =
        withContext(Dispatchers.IO) {
            val key = settings.tmdbKey.first().trim()
            if (key.isEmpty()) return@withContext null
            val index = libraryIndex()
            val seen = watched.map { seenKey(it.name, it.isSeries) }.toSet()
            val base = MovieNight.criteria(answers)
            val chosen = LinkedHashMap<Long, Pair<VodRow, Found>>()
            for (criteria in MovieNight.relaxations(base)) {
                val types = listOfNotNull("movie".takeIf { criteria.films }, "tv".takeIf { criteria.series })
                val found = ArrayList<Pair<VodRow, Found>>()
                for (type in types) {
                    for (page in 1..MOVIE_NIGHT_PAGES) {
                        val results = try {
                            MovieNight.parseDiscover(get(MovieNight.discoverUrl(type, criteria, page), key), type)
                        } catch (e: KeyRejected) {
                            throw e
                        } catch (e: Exception) {
                            emptyList()
                        }
                        if (results.isEmpty()) break
                        val copies = index.copies(results.map { TmdbCredit(it.title, it.year, type, null) })
                        results.forEachIndexed { order, item ->
                            val show = unwatched(listOf(copies[order]), seen, finished).firstOrNull() ?: return@forEachIndexed
                            if (show.id in exclude) return@forEachIndexed
                            found += show to item
                        }
                        if (found.size >= count * 3) break
                    }
                }
                // Liked genres first; otherwise TMDB's own order. With "Either", films and series take turns.
                val ranked = found.distinctBy { it.first.kind + it.first.name.lowercase() }
                    .sortedByDescending { MovieNight.bonus(it.second, criteria) }
                val films = ranked.filter { it.second.type == "movie" }
                val series = ranked.filter { it.second.type == "tv" }
                val mixed = if (films.isNotEmpty() && series.isNotEmpty()) {
                    (0 until maxOf(films.size, series.size)).flatMap { listOfNotNull(films.getOrNull(it), series.getOrNull(it)) }
                } else {
                    ranked
                }
                for (pair in mixed) {
                    if (chosen.size >= count) break
                    chosen.putIfAbsent(pair.first.id, pair)
                }
                if (chosen.size >= count) break
            }
            // Full details (running time, seasons) for the shortlist.
            val picks = chosen.values.map { (row, item) ->
                val details = runCatching { TmdbParser.parseDetails(get(TmdbUrls.details(item.type, item.id), key)) }.getOrNull()
                MoviePick(
                    row = row,
                    title = details?.title ?: item.title,
                    isSeries = item.type == "tv",
                    year = details?.year ?: item.year,
                    rating = details?.rating ?: item.rating,
                    runtimeMinutes = details?.runtimeMinutes,
                    seasons = details?.seasons,
                    genres = details?.genres?.takeIf { it.isNotEmpty() } ?: MovieNight.genreNames(item.type, item.genreIds),
                    overview = details?.overview ?: item.overview,
                    poster = details?.poster ?: item.poster ?: row.logo,
                    backdrop = details?.backdrop,
                    popularity = item.popularity,
                )
            }
            val notes = MovieNight.differences(
                picks.map { PickFacts(it.title, it.isSeries, it.year, it.rating, it.runtimeMinutes, it.seasons, it.popularity, it.genres) },
            )
            picks.mapIndexed { i, pick -> pick.copy(differences = notes[i]) }
        }

    private var christmasFound: Pair<String, List<VodRow>>? = null

    /**
     * Christmas films and series in the viewer's playlists, for the seasonal row on Home: TMDB's most
     * popular Christmas titles (with a key), then any whose name says Christmas. Worked out once a day.
     */
    suspend fun christmas(count: Int = 24): List<VodRow> = withContext(Dispatchers.IO) {
        val stamp = java.time.LocalDate.now().toString() + "|" + libraryStamp()
        christmasFound?.let { (day, rows) -> if (day == stamp) return@withContext rows }
        val index = libraryIndex()
        val found = LinkedHashMap<String, VodRow>()
        fun add(row: VodRow) {
            val show = ChannelsRepository.asShow(row)
            if (found.size < count) found.putIfAbsent(show.kind + "|" + show.name.lowercase(), show)
        }
        val key = settings.tmdbKey.first().trim()
        var answered = key.isEmpty()
        if (key.isNotEmpty()) {
            // Films and series in turn, a page at a time, most popular first.
            for (page in 1..CHRISTMAS_PAGES) {
                var any = false
                for (type in listOf("movie", "tv")) {
                    val results = try {
                        MovieNight.parseDiscover(get(Christmas.discoverUrl(type, page), key), type).also { answered = true }
                    } catch (e: Exception) {
                        emptyList()
                    }
                    any = any || results.isNotEmpty()
                    index.rows(results.map { TmdbCredit(it.title, it.year, type, null) }).forEach(::add)
                }
                if (!any || found.size >= count) break
            }
        }
        if (found.size < count) {
            index.festiveRows().forEach(::add)
        }
        // (With TMDB out of reach, only these for now: asked again next time.)
        found.values.toList().also { if (answered) christmasFound = stamp to it }
    }

    /** The playlists' own titles whose names say Christmas ("Elf", "A Christmas Carol"), for the Holiday Collection. */
    suspend fun christmasInPlaylists(count: Int = 30): List<VodRow> = withContext(Dispatchers.IO) {
        libraryIndex().festiveRows().asSequence()
            .distinctBy { it.kind + "|" + VodVersions.key(it.name) }
            .take(count)
            .toList()
    }

    private val shelvesFound = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, Map<String, List<VodRow>>>>()
    /** The playlists' newest title number when each kind's rows were found, so a playlist reload is noticed. */
    private val shelvesFoundAt = java.util.concurrent.ConcurrentHashMap<String, Long>()
    /** When each kind's rows were last worked out in this run. */
    private val shelvesWorkedOutAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    private fun shelvesFile(kind: String): java.io.File? = extrasFile?.parentFile?.resolve("shelves-$kind.txt")

    /**
     * The library's rows from last time (titles still in the playlists) and when they were worked out,
     * straight away: kept in memory, and on disk for the next start.
     */
    suspend fun savedShelves(kind: String): Pair<Long, Map<String, List<VodRow>>>? = withContext(Dispatchers.IO) {
        // A playlist loaded again since (its titles are stored afresh under new numbers): look them up again.
        val newest = db.channels().newestId()
        shelvesFound[kind]?.let { if (shelvesFoundAt[kind] == newest) return@withContext it }
        val file = shelvesFile(kind)?.takeIf { it.exists() } ?: return@withContext null
        runCatching {
            val lines = file.readLines()
            val at = lines.first().toLong()
            val wanted = lines.drop(1).mapNotNull { line ->
                val parts = line.split('\t')
                if (parts.size < 2) null else parts[0] to parts[1].split(',').mapNotNull { it.toLongOrNull() }
            }
            val byId = db.channels().vodRows(wanted.flatMap { it.second }.distinct()).associateBy { it.id }
            val map = wanted.associate { (id, ids) -> id to ids.mapNotNull { byId[it] }.map { ChannelsRepository.asShow(it) } }
            // Most of the saved titles gone (the playlist was loaded again since): what's left is shown, but
            // marked as old so the rows are worked out again straight away instead of staying empty for hours.
            val savedCount = wanted.sumOf { it.second.size }
            // (Nothing found at all last time, say while a playlist was loading, counts as old too.)
            val stale = savedCount == 0 || byId.size < savedCount * 8 / 10
            shelvesFoundAt[kind] = newest
            // (However lately they were worked out, that was for the playlist as it was.)
            if (stale) shelvesWorkedOutAt.remove(kind)
            ((if (stale) 0L else at) to map).also { shelvesFound[kind] = it }
        }.getOrNull()
    }

    /** How the library's rows were last worked out, for Settings › Speed. */
    @Volatile var lastShelfSteps: String? = null
        private set

    /**
     * Works out the library's rows (see [app.tvplayer.core.tmdb.Shelves]) for films or series: TMDB's charts
     * and genres matched to the playlists, films like [because], the playlist's [recent] additions and
     * its 4K titles. TMDB's rows are empty without a key; if TMDB can't be reached, last time's are kept.
     */
    suspend fun shelves(kind: String, because: VodRow?, recent: List<VodRow>): Map<String, List<VodRow>> = withContext(Dispatchers.IO) {
        // One at a time per kind: the background warm-up and the page opening can ask together.
        shelfLocks.getOrPut(kind) { kotlinx.coroutines.sync.Mutex() }.withLock {
            val newest = db.channels().newestId()
            shelvesFound[kind]?.takeIf { System.currentTimeMillis() - (shelvesWorkedOutAt[kind] ?: 0L) < JUST_WORKED_OUT_MS && shelvesFoundAt[kind] == newest }
                ?.let { return@withContext it.second }
            workOutShelves(kind, because, recent)
        }
    }

    private val shelfLocks = java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.sync.Mutex>()

    private suspend fun workOutShelves(kind: String, because: VodRow?, recent: List<VodRow>): Map<String, List<VodRow>> {
        val started = android.os.SystemClock.uptimeMillis()
        val series = kind == ChannelEntity.KIND_SERIES
        // Documentaries: films and series together, each address saying which it asks for.
        // Documentaries and the Holiday Collection mix films and series (each address says which it asks for).
        val documentaries = app.tvplayer.core.tmdb.Shelves.mixed(kind)
        val type = if (series) "tv" else "movie"
        val shelves = if (kind == app.tvplayer.core.tmdb.Shelves.CHRISTMAS) {
            app.tvplayer.core.tmdb.Shelves.christmas(java.time.LocalDate.now().toString())
        } else if (documentaries) {
            app.tvplayer.core.tmdb.Shelves.documentaries(java.time.LocalDate.now().toString())
        } else {
            app.tvplayer.core.tmdb.Shelves.of(series)
        }
        val key = settings.tmdbKey.first().trim()
        val index = libraryIndex()
        val found = java.util.concurrent.ConcurrentHashMap<String, List<VodRow>>()
        val gate = kotlinx.coroutines.sync.Semaphore(4)
        val failures = java.util.concurrent.atomic.AtomicInteger()
        /** Rows TMDB gave no answer at all for. */
        val unanswered = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        val becauseUnanswered = java.util.concurrent.atomic.AtomicBoolean()
        kotlinx.coroutines.coroutineScope {
            shelves.map { shelf ->
                async {
                    found[shelf.id] = when (shelf.source) {
                        app.tvplayer.core.tmdb.Shelves.Source.TMDB -> if (key.isEmpty()) emptyList() else shelf.urls.map { url ->
                            async {
                                gate.withPermit {
                                    val asks = if (url.contains("/tv")) "tv" else if (documentaries) "movie" else type
                                    attempt { index.rows(TmdbParser.parseRecommendations(get(url, key), asks)) }
                                        .onFailure { failures.incrementAndGet() }.getOrNull()
                                }
                            }
                        }.awaitAll().also { pages -> if (pages.all { it == null }) unanswered += shelf.id }.filterNotNull().flatten()
                        app.tvplayer.core.tmdb.Shelves.Source.BECAUSE -> because?.let { title ->
                            attempt { likeOrNull(title) }.getOrNull().also { if (it == null) becauseUnanswered.set(true) }
                        }.orEmpty()
                        app.tvplayer.core.tmdb.Shelves.Source.RECENT -> recent
                        app.tvplayer.core.tmdb.Shelves.Source.FOUR_K -> if (documentaries) emptyList() else
                            db.channels().fourK(kind).filter { VodVersions.quality(it.name) == 4 }
                    }.map { ChannelsRepository.asShow(it) }.filter { documentaries || (it.kind == ChannelEntity.KIND_SERIES) == series }
                }
            }.awaitAll()
        }
        // A row TMDB couldn't be reached for keeps last time's titles rather than losing them.
        if (unanswered.isNotEmpty()) {
            val previous = savedShelves(kind)?.second.orEmpty()
            for (id in unanswered) found[id] = previous[id].orEmpty()
        }
        val filled = app.tvplayer.core.tmdb.Shelves.fill(shelves, found) { VodVersions.key(it.name) }
        shelvesWorkedOutAt[kind] = System.currentTimeMillis()
        // (And the rows are dated so that they're worked out again in an hour, not kept for their usual twelve.)
        val now = System.currentTimeMillis() - if (unanswered.isEmpty() && !becauseUnanswered.get()) 0L else SHELVES_RETRY_EARLIER_MS
        shelvesFound[kind] = now to filled
        shelvesFoundAt[kind] = db.channels().newestId()
        runCatching {
            shelvesFile(kind)?.writeText(now.toString() + "\n" + filled.entries.joinToString("\n") { (id, rows) -> id + "\t" + rows.joinToString(",") { it.id.toString() } })
        }
        lastShelfSteps = "${filled.values.count { it.isNotEmpty() }} rows, ${filled.values.sumOf { it.size }} titles in " +
            "${android.os.SystemClock.uptimeMillis() - started} ms" + if (failures.get() > 0) " (${failures.get()} TMDB pages failed)" else ""
        app.tvplayer.ui.components.Timing.note("Library rows ($kind)", lastShelfSteps!!)
        return filled
    }

    /** One build of the library index at a time: Home's rows, Trending and "Films like" all ask for it at once. */
    private val indexLock = kotlinx.coroutines.sync.Mutex()

    /** Changes whenever the films and series do. */
    private suspend fun libraryStamp(): String = "${db.channels().vodCount()}|${db.channels().newestId()}" + fixes?.stamp.orEmpty()

    private suspend fun libraryIndex(): LibraryIndex = indexLock.withLock {
        val stamp = libraryStamp()
        index?.let { (of, it) -> if (of == stamp) return@withLock it }
        val started = android.os.SystemClock.uptimeMillis()
        withContext(Dispatchers.IO) {
            val file = extrasFile?.parentFile?.resolve("library-index.bin")
            val kept = file?.takeIf { it.exists() }?.let { runCatching { LibraryIndex.read(it.readBytes(), stamp) }.getOrNull() }
            (kept ?: indexed().also { made ->
                runCatching {
                    val part = java.io.File(file!!.path + ".part")
                    part.writeBytes(made.write(stamp))
                    part.renameTo(file)
                }
            }).also {
                index = stamp to it
                app.tvplayer.ui.components.Timing.note(
                    "Library index",
                    "${it.size} titles ${if (kept != null) "read back" else "looked through"} in ${android.os.SystemClock.uptimeMillis() - started} ms",
                )
            }
        }
    }

    /** Every film and series in the playlists looked through, a few thousand at a time (never all in memory at once). */
    private suspend fun indexed(): LibraryIndex {
        val builder = LibraryIndex.Builder()
        var after = 0L
        while (true) {
            val page = db.channels().titleNames(after, TITLES_AT_A_TIME)
            for (title in page) {
                val series = title.kind == ChannelEntity.KIND_SERIES
                // M3U episodes ("Harbour Lights S01E03") are indexed under their show's name.
                val show = if (series && title.remoteId == null) app.tvplayer.core.vod.EpisodeNames.parse(title.name)?.show else null
                builder.add(title.id, show ?: title.name, series)
            }
            if (page.size < TITLES_AT_A_TIME) return builder.build()
            after = page.last().id
        }
    }

    /** The playlists' copies of each of [credits], best first (English at the best quality); empty for one they haven't got. */
    private suspend fun LibraryIndex.copies(credits: List<TmdbCredit>): List<List<VodRow>> {
        val ids = credits.map { matches(it) }
        val rows = titles(ids.flatten().distinct()).associateBy { it.id }
        return ids.map { copies -> VodVersions.best(copies.mapNotNull(rows::get)) { it.name } }
    }

    /** The playlists' own films and series matching [credits], in their order, each once and as its best copy. */
    private suspend fun LibraryIndex.rows(credits: List<TmdbCredit>): List<VodRow> =
        copies(credits).mapNotNull { it.firstOrNull() }.distinctBy { it.id }

    /** The playlists' titles whose names say Christmas, as shows and films, each as its best copy. */
    private suspend fun LibraryIndex.festiveRows(): List<VodRow> {
        val rows = titles(festive.take(FESTIVE_LOOKED_AT)).map { ChannelsRepository.asShow(it) }
        val best = rows.groupBy { it.kind }.values.flatMap { of -> VodVersions.gather(of) { it.name }.map { (first, _) -> first.id } }.toSet()
        return rows.filter { it.id in best }
    }

    /** Titles by number, in the order asked for. */
    private suspend fun titles(ids: List<Long>): List<VodRow> {
        val rows = ids.chunked(500).flatMap { db.channels().vodRows(it) }.associateBy { it.id }
        return ids.mapNotNull(rows::get)
    }

    /** Returns null when [key] works, otherwise a reason it doesn't. */
    suspend fun checkKey(key: String): String? = withContext(Dispatchers.IO) {
        if (key.isBlank()) return@withContext "Enter a key first."
        try {
            get(TmdbUrls.check(), key)
            null
        } catch (e: KeyRejected) {
            e.message
        } catch (e: UnknownHostException) {
            "Couldn't reach TMDB. Check the internet connection."
        } catch (e: Exception) {
            e.message ?: "The check failed."
        }
    }

    private fun get(url: String, key: String): String {
        val request = Request.Builder()
            .url(TmdbUrls.withKey(url, key))
            .header("Accept", "application/json")
            .apply { if (TmdbUrls.usesBearer(key)) header("Authorization", "Bearer ${key.trim()}") }
            .build()
        return http.newCall(request).execute().use { response ->
            if (response.code == 401) throw KeyRejected()
            if (!response.isSuccessful) throw IOException("TMDB answered with error ${response.code}.")
            response.body?.string() ?: throw IOException("TMDB sent nothing back.")
        }
    }

    private companion object {
        const val WEEK_MILLIS = 7 * 86_400_000L
        /** Rows worked out this recently are handed straight to a second asker. */
        const val JUST_WORKED_OUT_MS = 60_000L

        /** The library's rows are worked out again after twelve hours; this much sooner when TMDB couldn't be reached. */
        const val SHELVES_RETRY_EARLIER_MS = 11 * 3_600_000L

        /** A title TMDB didn't know is tried again after a week. */
        const val RETRY_MISS_MILLIS = 7 * 86_400_000L

        /** Pages of a genre's titles checked for Home's "More ... for you", at most. */
        const val GENRE_PAGES = 3

        const val TITLES_AT_A_TIME = 4_000

        /** Of the titles whose names say Christmas, how many are looked at to fill a row. */
        const val FESTIVE_LOOKED_AT = 2_000

        /** Pages of TMDB results (20 a page) checked against the playlists per search. */
        const val MOVIE_NIGHT_PAGES = 6

        /** Pages of TMDB's Christmas titles checked for the seasonal row. */
        const val CHRISTMAS_PAGES = 5
    }
}

/** One title on the Movie Night shortlist. */
data class MoviePick(
    val row: VodRow,
    val title: String,
    val isSeries: Boolean,
    val year: Int?,
    val rating: Double?,
    val runtimeMinutes: Int?,
    val seasons: Int?,
    val genres: List<String>,
    val overview: String?,
    val poster: String?,
    val backdrop: String?,
    val popularity: Double,
    val differences: List<String> = emptyList(),
)

/** Directors (and creators) first, then cast, as stored with a TMDB look-up. */
fun MetadataEntity.peopleList(): List<Pair<Boolean, TmdbPerson>> =
    people.lines().mapNotNull { line ->
        val parts = line.split('\t')
        if (parts.size < 3) return@mapNotNull null
        val id = parts[1].toLongOrNull() ?: return@mapNotNull null
        (parts[0] == "D") to TmdbPerson(
            id = id,
            name = parts[2],
            role = parts.getOrNull(3)?.takeIf { it.isNotBlank() },
            photo = parts.getOrNull(4)?.takeIf { it.isNotBlank() },
        )
    }

/** Where a title's details are kept ("tv"/"movie", its cleaned title, its year if known). */
internal fun metadataCacheKey(type: String, title: String, year: Int?): String =
    if (year == null) "$type|${title.lowercase()}||2" else "$type|${title.lowercase()}|$year"
