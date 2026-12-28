package app.tvplayer.data

import android.content.Context
import app.tvplayer.core.subtitles.OpenSubtitles
import app.tvplayer.core.subtitles.SubtitleFit
import app.tvplayer.core.subtitles.SubtitleQuery
import app.tvplayer.core.subtitles.SubtitleResult
import app.tvplayer.core.subtitles.SubtitleFile
import app.tvplayer.core.subtitles.SubtitlesException
import app.tvplayer.core.tmdb.TitleCleaner
import app.tvplayer.data.db.ChannelEntity
import app.tvplayer.player.VodItem
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Finds and downloads subtitles for films and episodes from OpenSubtitles.com, using the viewer's
 * own API key (and account, if they added one).
 */
class SubtitlesRepository(
    private val context: Context,
    private val http: OkHttpClient,
    private val settings: SettingsRepository,
    private val metadata: MetadataRepository,
) {
    /** (Not in the cache, which Android empties when it's short of room: subtitles vanished from films that had them.) */
    private val dir by lazy { File(context.filesDir, "subtitles") }

    /** Where they were kept before; films that had some still find them there. */
    private val oldDir by lazy { File(context.cacheDir, "subtitles") }
    private var token: String? = null
    private var tokenFor: String? = null

    suspend fun language(): String = settings.subtitleLanguage.first()

    /** Subtitles for [item], the likeliest to suit it first: [frameRate] is the picture's, if it's known. */
    suspend fun search(item: VodItem, frameRate: Float? = null): List<SubtitleResult> = withContext(Dispatchers.IO) {
        val account = account()
        val query = queryFor(item)
        val language = language()
        val fit = SubtitleFit(frameRate, names = item.title + " " + item.versionLabel.orEmpty())
        fun find(query: SubtitleQuery): List<SubtitleResult> {
            val byName = query.tmdbId == null && query.seriesTmdbId == null
            val text = call(account, Request.Builder().url(OpenSubtitles.searchUrl(query, language)).get())
            return OpenSubtitles.parseSearch(text, if (byName) fit.copy(title = query.title) else fit)
        }
        find(query).ifEmpty { OpenSubtitles.byName(query)?.let(::find).orEmpty() }
    }

    /** The file for [result]: the one here already, or else downloaded (each download counts towards the day's allowance). */
    suspend fun download(result: SubtitleResult): File = withContext(Dispatchers.IO) {
        val name = "${result.fileId}.srt"
        val file = File(dir, name)
        if (file.length() > 0) return@withContext file
        val before = runCatching { SubtitleFile.read(File(oldDir, name).readBytes(), result.language) }.getOrNull()?.takeIf(SubtitleFile::hasLines)
        val text = before ?: SubtitleFile.read(fetch(result), result.language)
        if (!SubtitleFile.hasLines(text)) throw SubtitlesException("The subtitle file was empty.")
        // Written in full under another name first: as it's kept and used again, half a file must never pass for one.
        dir.mkdirs()
        val part = File(dir, "$name.part")
        part.writeText(text)
        if (!part.renameTo(file)) throw SubtitlesException("The subtitle file couldn't be saved.")
        runCatching { clearOld() }
        file
    }

    private suspend fun fetch(result: SubtitleResult): ByteArray {
        val body = OpenSubtitles.downloadBody(result.fileId).toRequestBody(JSON)
        val link = OpenSubtitles.parseDownloadLink(call(account(), Request.Builder().url("${OpenSubtitles.BASE}/download").post(body)))
        return http.newCall(Request.Builder().url(link).header("User-Agent", OpenSubtitles.USER_AGENT).build()).execute().use { response ->
            if (!response.isSuccessful) throw SubtitlesException("The subtitle file couldn't be downloaded (${response.code}).")
            response.body?.bytes() ?: ByteArray(0)
        }
    }

    /** Lets go of files from months ago that no film or episode has any more. */
    private fun clearOld() {
        val before = System.currentTimeMillis() - KEEP_MILLIS
        val old = dir.listFiles().orEmpty().filter { it.lastModified() < before }
        if (old.isEmpty()) return
        // (Each title's downloaded files are listed among the choices kept for it, by LivePlayerController.)
        val used = context.getSharedPreferences("per_title", Context.MODE_PRIVATE).all.values.filterIsInstance<String>()
        old.filter { file -> used.none { file.name in it } }.forEach { it.delete() }
    }

    private suspend fun account(): OpenSubtitlesAccount {
        val account = settings.openSubtitles.first()
        if (account.apiKey.isBlank()) {
            throw SubtitlesException("Add your free OpenSubtitles API key in Settings › Online services to search for subtitles.")
        }
        return account
    }

    private suspend fun queryFor(item: VodItem): SubtitleQuery {
        val episode = OpenSubtitles.seasonEpisode(item.title)
        return if (episode != null) {
            val series = item.title.substringBefore(" · ").trim()
            val info = metadata.lookup(series, ChannelEntity.KIND_SERIES)
            SubtitleQuery(seriesTmdbId = info?.tmdbId, season = episode.first, episode = episode.second, title = TitleCleaner.clean(series).first)
        } else {
            val info = metadata.lookup(item.title, ChannelEntity.KIND_MOVIE)
            val (title, year) = TitleCleaner.clean(item.title)
            SubtitleQuery(tmdbId = info?.tmdbId, title = title, year = info?.year ?: year)
        }
    }

    /** Sends a request with the API key (and sign-in, if any), signing in again once if it has expired. */
    private fun call(account: OpenSubtitlesAccount, builder: Request.Builder, retried: Boolean = false): String {
        val auth = signIn(account)
        val request = builder
            .header("Api-Key", account.apiKey)
            .header("User-Agent", OpenSubtitles.USER_AGENT)
            .header("Accept", "application/json")
            .apply { if (auth != null) header("Authorization", "Bearer $auth") }
            .build()
        try {
            http.newCall(request).execute().use { response ->
                val text = response.body?.string().orEmpty()
                if (response.code == 401 && auth != null && !retried) {
                    token = null
                    return call(account, builder, retried = true)
                }
                if (!response.isSuccessful) {
                    // The download endpoint explains limits in its message; prefer that when it's there.
                    val message = runCatching { OpenSubtitles.parseDownloadLink(text) }.exceptionOrNull()?.message
                    throw SubtitlesException(
                        if (response.code == 406 && message != null) message else OpenSubtitles.explain(response.code),
                    )
                }
                return text
            }
        } catch (e: IOException) {
            throw SubtitlesException("Couldn't reach OpenSubtitles. Check the connection and try again.")
        }
    }

    private fun signIn(account: OpenSubtitlesAccount): String? {
        if (account.username.isBlank() || account.password.isBlank()) return null
        val who = account.username + "\u0000" + account.apiKey
        if (token != null && tokenFor == who) return token
        val request = Request.Builder()
            .url("${OpenSubtitles.BASE}/login")
            .header("Api-Key", account.apiKey)
            .header("User-Agent", OpenSubtitles.USER_AGENT)
            .header("Accept", "application/json")
            .post(OpenSubtitles.loginBody(account.username, account.password).toRequestBody(JSON))
            .build()
        val text = try {
            http.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw SubtitlesException(
                        if (response.code == 401) "OpenSubtitles didn't accept that username and password." else OpenSubtitles.explain(response.code),
                    )
                }
                response.body?.string().orEmpty()
            }
        } catch (e: IOException) {
            throw SubtitlesException("Couldn't reach OpenSubtitles. Check the connection and try again.")
        }
        token = OpenSubtitles.parseToken(text)
        tokenFor = who
        return token
    }

    /** Checks the key (and account) by signing in or making a small search. Returns a message to show. */
    suspend fun check(): String = withContext(Dispatchers.IO) {
        try {
            val account = account()
            token = null
            if (signIn(account) != null) return@withContext "Signed in to OpenSubtitles."
            call(account, Request.Builder().url(OpenSubtitles.searchUrl(SubtitleQuery(tmdbId = 27205), "en")).get())
            "The OpenSubtitles key works."
        } catch (e: SubtitlesException) {
            e.message.orEmpty()
        }
    }

    private companion object {
        val JSON = "application/json".toMediaType()

        /** How long a file is kept once no title has it: 90 days. */
        const val KEEP_MILLIS = 90L * 24 * 60 * 60 * 1_000
    }
}
