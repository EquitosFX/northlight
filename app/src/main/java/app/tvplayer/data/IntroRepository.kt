package app.tvplayer.data

import android.content.Context
import app.tvplayer.core.intro.IntroDb
import app.tvplayer.core.intro.IntroSegments
import app.tvplayer.core.intro.LearnedSkips
import app.tvplayer.core.intro.Segment
import app.tvplayer.core.subtitles.OpenSubtitles
import app.tvplayer.core.vod.VodVersions
import app.tvplayer.data.db.ChannelEntity
import app.tvplayer.player.VodItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Intro, recap and credits timings for Skip intro, Skip recap and an early Up next. Three community
 * databases are asked together: TheIntroDB (by TMDB id), SkipDB and IntroDB (by IMDb id); for each part,
 * the first that knows it is used. For series none of them know, what the viewer skipped by hand in
 * earlier episodes fills in (see [LearnedSkips]). The databases need the title's TMDB id, so a TMDB key.
 */
class IntroRepository(
    private val http: OkHttpClient,
    private val metadata: MetadataRepository,
    context: Context? = null,
) {
    private val cache = HashMap<String, IntroSegments>()
    private val learnt = context?.getSharedPreferences("learnt_skips", Context.MODE_PRIVATE)
    private val quick = http.newBuilder().connectTimeout(5, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS).build()

    /** Which databases answered last time (for Settings › Speed and checks). */
    @Volatile var lastSources: String? = null
        private set

    suspend fun segments(item: VodItem, durationMs: Long = 0): IntroSegments = withContext(Dispatchers.IO) {
        if (item.catchup) return@withContext IntroSegments()
        val found = cache[item.url] ?: fetch(item, durationMs).also { if (!it.isEmpty) cache[item.url] = it }
        withLearnt(item, found)
    }

    private suspend fun fetch(item: VodItem, durationMs: Long): IntroSegments {
        val episode = OpenSubtitles.seasonEpisode(item.title)
        val series = episode != null
        val info = if (series) {
            metadata.lookup(item.title.substringBefore(" · "), ChannelEntity.KIND_SERIES)
        } else {
            metadata.lookup(item.title, ChannelEntity.KIND_MOVIE)
        }
        val tmdbId = info?.tmdbId ?: return IntroSegments()
        return coroutineScope {
            val theIntroDb = async { ask(IntroDb.url(tmdbId, episode?.first, episode?.second)) }
            val imdb = runCatching { metadata.imdbId(tmdbId, series) }.getOrNull()
            val skipDb = async {
                imdb?.let { ask(IntroDb.skipDbUrl(it, episode?.first, episode?.second, (durationMs / 1000).takeIf { d -> d > 0 })) }
            }
            val introDbApp = async {
                if (imdb != null && episode != null) ask(IntroDb.introDbAppUrl(imdb, episode.first, episode.second)) else null
            }
            val answers = listOf("TheIntroDB" to theIntroDb.await(), "SkipDB" to skipDb.await(), "IntroDB" to introDbApp.await())
            lastSources = answers.filter { it.second?.isEmpty == false }.joinToString(", ") { it.first }.ifEmpty { "none" }
            IntroDb.merge(answers.mapNotNull { it.second })
        }
    }

    private fun ask(url: String): IntroSegments? = try {
        val request = Request.Builder().url(url).header("Accept", "application/json").build()
        quick.newCall(request).execute().use { response ->
            if (!response.isSuccessful) null else IntroDb.parse(response.body?.string().orEmpty())
        }
    } catch (e: Exception) {
        null
    }

    // ---- Learnt from the viewer ----

    /** The series an episode belongs to, for what's learnt ("from"), or null for a film. */
    private fun seriesKey(item: VodItem): String? {
        if (OpenSubtitles.seasonEpisode(item.title) == null) return null
        return VodVersions.key(item.title.substringBefore(" · ")).takeIf { it.isNotEmpty() }
    }

    private fun withLearnt(item: VodItem, found: IntroSegments): IntroSegments {
        val key = seriesKey(item) ?: return found
        val prefs = learnt ?: return found
        val intro = if (found.intro.isEmpty()) prefs.getString("intro.$key", null)?.let(LearnedSkips::decode) else null
        val credits = if (found.credits.isEmpty()) {
            LearnedSkips.usual(prefs.getString("credits.$key", null)?.split(',')?.mapNotNull { it.toLongOrNull() }.orEmpty())
        } else null
        if (intro == null && credits == null) return found
        return found.copy(
            intro = intro?.let(::listOf) ?: found.intro,
            // Learnt as a length from the end; turned into a start once the episode's length is known.
            creditsLengthMs = credits ?: found.creditsLengthMs,
        )
    }

    /** The viewer skipped forward by hand from [fromMs] to [toMs]: remembered as the series' intro if it looks like one. */
    fun learnSkip(item: VodItem, fromMs: Long, toMs: Long) {
        val key = seriesKey(item) ?: return
        val segment = LearnedSkips.introFrom(fromMs, toMs) ?: return
        learnt?.edit()?.putString("intro.$key", LearnedSkips.encode(segment))?.apply()
    }

    /** The viewer chose the next episode with [remainingMs] left: remembered as how long the series' credits run. */
    fun learnCredits(item: VodItem, remainingMs: Long, durationMs: Long) {
        val key = seriesKey(item) ?: return
        val length = LearnedSkips.creditsFrom(remainingMs, durationMs) ?: return
        val prefs = learnt ?: return
        val kept = prefs.getString("credits.$key", null)?.split(',')?.mapNotNull { it.toLongOrNull() }.orEmpty()
        prefs.edit().putString("credits.$key", (kept + length).takeLast(5).joinToString(",")).apply()
    }
}
