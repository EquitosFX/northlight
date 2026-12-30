package app.tvplayer.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.tvplayer.core.backup.PlaylistBackup
import app.tvplayer.data.db.AppDatabase
import app.tvplayer.data.db.ChannelEntity
import app.tvplayer.data.db.PlaylistEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/** A refresh never loses what a playlist already had because its provider couldn't send part of it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RefreshTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    /** The provider's answers by what's asked for: the text sent, or null for "it doesn't answer". */
    private val answers = ConcurrentHashMap<String, () -> String?>()
    private val asked = ConcurrentHashMap<String, Int>()

    private fun answer(action: String, text: String?) {
        answers[action] = { text }
    }

    private val server = Interceptor { chain ->
        val url = chain.request().url
        val what = when {
            url.encodedPath.endsWith("player_api.php") -> url.queryParameter("action") ?: "login"
            else -> url.encodedPath.substringAfterLast('/')
        }
        asked.merge(what, 1, Int::plus)
        val text = answers[what]?.invoke() ?: throw IOException("No answer.")
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .body(text.toResponseBody("text/plain".toMediaType())).build()
    }

    private val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
    private val dir = File(context.cacheDir, "refresh-test").apply { deleteRecursively() }
    private val added = AddedDatesStore(File(dir, "added"))
    private val http = OkHttpClient.Builder().addInterceptor(server).build()
    private val repo = PlaylistRepository(db, http, CoroutineScope(SupervisorJob() + Dispatchers.IO), added, guideDir = File(dir, "guides"))

    private fun streams(range: IntRange, extra: String = "") =
        range.joinToString(",", "[", "]") { """{"stream_id":$it,"name":"Title $it","category_id":"1"$extra}""" }

    private fun series(range: IntRange) = range.joinToString(",", "[", "]") { """{"series_id":$it,"name":"Show $it","category_id":"1"}""" }

    private fun goodProvider() {
        answer("login", """{"user_info":{"auth":1,"status":"Active"}}""")
        for (kind in listOf("live", "vod", "series")) answer("get_${kind}_categories", """[{"category_id":"1","category_name":"All $kind"}]""")
        answer("get_live_streams", streams(1..60))
        answer("get_vod_streams", streams(1001..1200, ""","added":"1700000000""""))
        answer("get_series", series(1..70))
    }

    private fun finished(): ImportState {
        Thread.sleep(100)
        repeat(600) {
            val now = repo.importState.value
            if (now !is ImportState.Working) return now
            Thread.sleep(25)
        }
        throw AssertionError("Still at work: ${repo.importState.value}")
    }

    private fun add(): PlaylistEntity {
        repo.addXtream("Test", "http://tv.invalid", "u", "p")
        assertTrue("${finished()}", finished() is ImportState.Done)
        return db.playlists().getAllBlocking().single()
    }

    private fun refresh(id: Long): ImportState {
        repo.refresh(id)
        return finished()
    }

    private fun rows(id: Long, kind: String): List<ChannelEntity> = db.channels().idsBlocking(kind).sorted()
        .map { db.channels().getBlocking(it)!! }.filter { it.playlistId == id }

    /** Everything kept about a kind but its row numbers, for telling whether it's as it was. */
    private fun names(id: Long, kind: String) = rows(id, kind).map { listOf(it.name, it.url, it.groupName) }

    /** A film the viewer has said is another one keeps its right name through a refresh, until he puts it back. */
    @Test fun aCorrectedFilmStaysCorrected() = kotlinx.coroutines.runBlocking {
        context.getSharedPreferences("title_fixes", 0).edit().clear().commit()
        val fixes = TitleFixes(context, db)
        val mine = PlaylistRepository(db, http, CoroutineScope(SupervisorJob() + Dispatchers.IO), added, guideDir = File(dir, "guides"), fixes = fixes)
        goodProvider()
        val id = add().id
        val stamp = db.playlists().getBlocking(id)!!.refreshedAt!!
        fun named(name: String) = rows(id, "movie").filter { it.name == name }.map { it.remoteId }
        val wrong = kotlinx.coroutines.runBlocking { db.channels().vodByUrls(listOf(rows(id, "movie").first { it.remoteId == 1005L }.url)).single() }
        fixes.set(wrong, "Title 1005 Part Two (2024)")
        assertEquals(listOf(1005L), named("Title 1005 Part Two (2024)"))
        assertTrue("What was read before is out of date", db.playlists().getBlocking(id)!!.refreshedAt!! > stamp)
        assertEquals("Title 1005", fixes.providersName(fixes.now(wrong)))

        mine.refresh(id)
        Thread.sleep(100)
        repeat(600) { if (mine.importState.value is ImportState.Working) Thread.sleep(25) }
        assertEquals(200, rows(id, "movie").size)
        assertEquals(listOf(1005L), named("Title 1005 Part Two (2024)"))
        assertEquals(emptyList<Long>(), named("Title 1005"))

        // Skyfall started again: still known. And put back.
        val later = TitleFixes(context, db)
        assertEquals(fixes.all.value, later.all.value)
        later.set(later.now(wrong), null)
        assertEquals(listOf(1005L), named("Title 1005"))
        assertTrue(later.all.value.isEmpty())
    }

    @Test fun filmsThatWontDownloadStayAsTheyWere() {
        goodProvider()
        val id = add().id
        val before = rows(id, "movie")
        val date = added.dateOf(id, "movie", 1001, "")
        assertEquals(1_700_000_000L, date)

        answer("get_vod_streams", null)
        answer("get_live_streams", streams(1..65))
        val done = refresh(id) as ImportState.Done
        assertEquals("The films are the very same rows", before, rows(id, "movie"))
        assertEquals("The channels are the new ones", 65, rows(id, "live").size)
        assertEquals(200, done.movies)
        assertEquals(200, db.playlists().getBlocking(id)!!.movieCount)
        assertEquals("Their dates stay too", date, added.dateOf(id, "movie", 1001, ""))
        assertTrue(done.guideNote.orEmpty().contains("films"))
        assertEquals("Each list that fails is asked for once more, before anything is saved", 3, asked["get_vod_streams"])

        // The provider is well again: as usual.
        answer("get_vod_streams", streams(1001..1300))
        refresh(id)
        assertEquals(300, rows(id, "movie").size)
        assertEquals(300, rows(id, "movie").map { it.url }.distinct().size)
    }

    @Test fun aListCutShortKeepsTheOldOne() {
        goodProvider()
        val id = add().id
        val before = rows(id, "series")
        answer("get_series", series(1..69).dropLast(20))
        refresh(id)
        assertEquals(before, rows(id, "series"))
        assertEquals(200, rows(id, "movie").size)
    }

    @Test fun oneNoticeFilmDoesNotReplaceThemAll() {
        goodProvider()
        val id = add().id
        val before = rows(id, "movie")
        answer("get_vod_streams", streams(1..1))
        answer("get_series", series(1..75).dropLast(20))
        val shows = rows(id, "series")
        answer("get_live_streams", streams(1..65))
        refresh(id)
        assertEquals(before, rows(id, "movie"))
        assertEquals(shows, rows(id, "series"))
        assertEquals(65, rows(id, "live").size)
        assertEquals(1_700_000_000L, added.dateOf(id, "movie", 1200, ""))
    }

    @Test fun missingCategoriesKeepTheOldList() {
        goodProvider()
        val id = add().id
        answer("get_vod_categories", null)
        answer("get_live_categories", "[]")
        refresh(id)
        assertTrue(rows(id, "movie").all { it.groupName == "All vod" })
        assertTrue(rows(id, "live").all { it.groupName == "All live" })
    }

    @Test fun aProviderThatNeverHadCategoriesStillRefreshes() {
        goodProvider()
        answer("get_vod_categories", null)
        val id = add().id
        assertEquals(200, rows(id, "movie").size)
        answer("get_vod_streams", streams(1..210))
        refresh(id)
        assertEquals(210, rows(id, "movie").size)
    }

    @Test fun anEmptyListIsDoubtedOnceThenBelieved() {
        goodProvider()
        val id = add().id
        answer("get_vod_streams", "[]")
        refresh(id)
        assertEquals("Doubted", 200, rows(id, "movie").size)
        refresh(id)
        assertEquals("Still, a moment later", 200, rows(id, "movie").size)

        // As if the first empty answer was hours ago.
        val marks = File(dir, "guides/guides.properties")
        marks.writeText(marks.readLines().joinToString("\n") { if (it.startsWith("doubted.")) it.substringBefore('=') + "=1000" else it })
        val later = PlaylistRepository(db, http, CoroutineScope(SupervisorJob() + Dispatchers.IO), added, guideDir = File(dir, "guides"))
        later.refresh(id)
        Thread.sleep(300)
        while (later.importState.value is ImportState.Working) Thread.sleep(25)
        assertEquals("A second time, hours on: they've really gone", 0, rows(id, "movie").size)
        assertEquals(60, rows(id, "live").size)
        assertNull(added.dateOf(id, "movie", 1001, ""))
    }

    @Test fun nothingAtAllLeavesEverything() {
        goodProvider()
        val id = add().id
        val before = listOf("live", "movie", "series").map { rows(id, it) }
        val playlist = db.playlists().getBlocking(id)
        for (what in listOf("get_live_streams", "get_vod_streams", "get_series")) answer(what, """{"user_info":{"auth":0}}""")
        assertTrue(refresh(id) is ImportState.Failed)
        for (what in listOf("get_live_streams", "get_vod_streams", "get_series")) answer(what, null)
        assertTrue(refresh(id) is ImportState.Failed)
        assertEquals(before, listOf("live", "movie", "series").map { rows(id, it) })
        assertEquals(playlist, db.playlists().getBlocking(id))
    }

    @Test fun aNewPlaylistWithoutFilmsIsStillAdded() {
        goodProvider()
        answer("get_vod_streams", null)
        answer("get_vod_categories", null)
        val id = add().id
        assertEquals(60, rows(id, "live").size)
        assertEquals(0, rows(id, "movie").size)
    }

    @Test fun aNewPlaylistThatDoesNotWorkIsNotKept() {
        goodProvider()
        answer("get_live_streams", null)
        repo.addXtream("Test", "http://tv.invalid", "u", "p")
        assertTrue(finished() is ImportState.Failed)
        assertTrue(db.playlists().getAllBlocking().isEmpty())
    }

    @Test fun anErrorPageInPlaceOfAnM3uPlaylistChangesNothing() {
        answer("list.m3u", "#EXTM3U\n" + (1..100).joinToString("\n") { "#EXTINF:-1,Channel $it\nhttp://tv.invalid/$it.ts" })
        repo.addM3u("Test", "http://tv.invalid/list.m3u")
        finished()
        val id = db.playlists().getAllBlocking().single().id
        val before = rows(id, "live")
        assertEquals(100, before.size)
        answer("list.m3u", "<html>\n<body>\nForbidden\n<a href=\"http://tv.invalid/\">Home</a>\n</body>\n</html>")
        assertTrue(refresh(id) is ImportState.Failed)
        // One channel saying the account has ended isn't believed either.
        answer("list.m3u", "#EXTM3U\n#EXTINF:-1,Your account has expired\nhttp://tv.invalid/no.ts")
        assertTrue(refresh(id) is ImportState.Failed)
        // Nor days later, when it's Skyfall that asks.
        val marks = File(dir, "guides/guides.properties")
        marks.writeText(marks.readLines().joinToString("\n") { if (it.startsWith("doubted.")) it.substringBefore('=') + "=1000" else it })
        db.playlists().updateBlocking(db.playlists().getBlocking(id)!!.copy(refreshedAt = 1L))
        val later = PlaylistRepository(db, http, CoroutineScope(SupervisorJob() + Dispatchers.IO), added, guideDir = File(dir, "guides"))
        asked.clear()
        runBlocking { later.upkeep(24) }
        assertEquals(1, asked["list.m3u"])
        assertEquals(before, rows(id, "live"))
    }

    @Test fun anEditThatHalfWorksChangesNothing() {
        goodProvider()
        val before = add()
        val films = rows(before.id, "movie")
        answer("get_vod_streams", null)
        repo.edit(before.id, "Renamed", "http://tv.invalid", "u2", "p2")
        assertTrue(finished() is ImportState.Failed)
        assertEquals(before, db.playlists().getBlocking(before.id))
        assertEquals(films, rows(before.id, "movie"))

        goodProvider()
        repo.edit(before.id, "Renamed", "http://tv.invalid", "u2", "p2")
        assertTrue(finished() is ImportState.Done)
        assertEquals("u2", db.playlists().getBlocking(before.id)!!.username)
        assertTrue(rows(before.id, "movie").all { "/u2/p2/" in it.url })
        assertEquals(200, rows(before.id, "movie").size)
    }

    /** Holds the provider's channel list back until it's opened. */
    private fun gate(): java.util.concurrent.CountDownLatch {
        val gate = java.util.concurrent.CountDownLatch(1)
        answers["get_live_streams"] = {
            gate.await(20, java.util.concurrent.TimeUnit.SECONDS)
            streams(1..60)
        }
        return gate
    }

    private val backup = PlaylistBackup("Test", PlaylistEntity.TYPE_XTREAM, "http://tv.invalid", "u", "p", "")

    @Test fun restoringAPlaylistAlreadyHereDoesNotLeaveItStuck() {
        goodProvider()
        val id = add().id
        var ids = emptyList<Long>()
        runBlocking { repo.restore(listOf(backup)) { ids = it } }
        assertEquals(listOf(id), ids)
        assertEquals(ImportState.Idle, finished())
        // And everything works afterwards.
        assertTrue(refresh(id) is ImportState.Done)
    }

    @Test fun whatIsAskedForDuringARefreshWaitsItsTurn() {
        goodProvider()
        val id = add().id
        val gate = gate()
        repo.refresh(id)
        Thread.sleep(200)
        answer("list.m3u", "#EXTM3U\n#EXTINF:-1,One\nhttp://second.invalid/1.ts")
        repo.addM3u("Second", "http://second.invalid/list.m3u")
        // A restore's favourites and lists don't wait for the refresh, and neither does whoever asked.
        var ids = emptyList<Long>()
        runBlocking { repo.restore(listOf(backup, backup.copy(address = "http://third.invalid"))) { ids = it } }
        assertEquals(id, ids[0])
        assertTrue(repo.importState.value is ImportState.Working)
        gate.countDown()
        val done = finished() as ImportState.Done
        assertEquals(60, done.live)
        assertEquals(listOf("Second", "Test", "Test"), db.playlists().getAllBlocking().map { it.name }.sorted())
        assertTrue(db.playlists().getAllBlocking().all { it.refreshedAt != null })
    }

    @Test fun aFailureIsStillSaidWhenMoreWasWaiting() {
        goodProvider()
        val gate = gate()
        repo.addM3u("Broken", "http://broken.invalid/none.m3u")
        repo.addXtream("Test", "http://tv.invalid", "u", "p")
        gate.countDown()
        assertTrue(finished() is ImportState.Failed)
        assertEquals("Test", db.playlists().getAllBlocking().single().name)
    }

    @Test fun aSeriesPageSharesTheEpisodesAlreadyOnTheirWay() {
        goodProvider()
        val id = add().id
        val gate = java.util.concurrent.CountDownLatch(1)
        answers["get_series_info"] = {
            gate.await(20, java.util.concurrent.TimeUnit.SECONDS)
            """{"episodes":{"1":[{"id":"9","episode_num":1,"title":"Pilot"}]}}"""
        }
        val series = runBlocking { db.channels().seriesEntries(id) }
        runBlocking {
            // The highlight rests on it; then OK is pressed, which leaves the screen that was fetching ahead.
            val resting = launch(Dispatchers.IO) { repo.readySeries(series[0]) }
            delay(200)
            resting.cancelAndJoin()
            val page = async(Dispatchers.IO) { repo.seriesDetails(series[0]) }
            delay(100)
            gate.countDown()
            assertEquals("Pilot", page.await().episodes.single().title)
        }
        assertEquals("Asked for once", 1, asked["get_series_info"])
        assertEquals("Pilot", repo.cachedSeriesDetails(series[0])!!.episodes.single().title)

        // A failure isn't kept, and only so many lists are.
        answer("get_series_info", null)
        assertTrue(runBlocking { runCatching { repo.seriesDetails(series[1]) } }.exceptionOrNull() is IOException)
        answer("get_series_info", "{\"episodes\":[]}")
        runBlocking { for (one in series.drop(1)) repo.readySeries(one) }
        assertEquals(70, series.size)
        assertEquals(40, series.count { repo.cachedSeriesDetails(it) != null })
    }

    @Test fun aFirstImportCutOffIsPickedUpAtTheNextOpening() {
        goodProvider()
        val id = db.playlists().insertBlocking(
            PlaylistEntity(name = "Half", type = PlaylistEntity.TYPE_XTREAM, address = "http://tv.invalid", username = "u", password = "p", addedAt = 1L),
        )
        val told = ArrayList<Boolean>()
        // (Even with automatic refreshes off.)
        runBlocking { repo.upkeep(0, onlyGuideGone = true) { told += it } }
        assertEquals(listOf(true), told)
        assertEquals(60, rows(id, "live").size)
        assertEquals(ImportState.Idle, repo.importState.value)
    }

    @Test fun aPlaylistOnItsWayOutIsRestoredAfresh() {
        goodProvider()
        val id = add().id
        repo.removing.value = setOf(id)
        var ids = emptyList<Long>()
        runBlocking { repo.restore(listOf(backup)) { ids = it } }
        assertTrue(finished() is ImportState.Done)
        assertTrue(ids.single() != id)
        assertEquals(60, rows(ids.single(), "live").size)
    }
}
