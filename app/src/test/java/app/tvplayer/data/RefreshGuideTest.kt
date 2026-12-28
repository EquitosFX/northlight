package app.tvplayer.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.tvplayer.data.db.AppDatabase
import app.tvplayer.data.db.ProgrammeEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap

/** A TV guide that can't be read, or only partly, never blanks the listings there were. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RefreshGuideTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val answers = ConcurrentHashMap<String, String>()
    private val asked = ConcurrentHashMap<String, Int>()
    private val server = Interceptor { chain ->
        val what = chain.request().url.encodedPath.substringAfterLast('/')
        asked.merge(what, 1, Int::plus)
        val text = answers[what] ?: throw IOException("No answer.")
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .body(text.toResponseBody("text/plain".toMediaType())).build()
    }
    private val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
    private val dir = File(context.cacheDir, "refresh-guide-test").apply { deleteRecursively() }
    private val http = OkHttpClient.Builder().addInterceptor(server).build()
    private val repo = PlaylistRepository(db, http, CoroutineScope(SupervisorJob() + Dispatchers.IO), guideDir = dir)

    private val hour = 3_600_000L
    private val start = System.currentTimeMillis() / hour * hour
    private val format = SimpleDateFormat("yyyyMMddHHmmss Z", Locale.UK).apply { timeZone = TimeZone.getTimeZone("UTC") }

    private fun programme(channel: String, at: Int, title: String) =
        """<programme start="${format.format(Date(start + at * hour))}" stop="${format.format(Date(start + (at + 1) * hour))}" channel="$channel"><title>$title</title></programme>"""

    private fun guide(channels: Map<String, String>, programmes: List<String>, end: String = "</tv>") =
        """<?xml version="1.0"?><tv>""" + channels.entries.joinToString("") { (id, name) -> """<channel id="$id"><display-name>$name</display-name></channel>""" } +
            programmes.joinToString("\n") + end

    /** [guides] named by a playlist of [channels]: each its name and the guide id the provider gives it. */
    private fun playlist(guides: Int, vararg channels: Pair<String, String>) {
        answers["list.m3u"] = "#EXTM3U url-tvg=\"" + (1..guides).joinToString(",") { "http://tv.invalid/guide$it.xml" } + "\"\n" +
            channels.joinToString("\n") { (name, id) -> "#EXTINF:-1 tvg-id=\"$id\",$name\nhttp://tv.invalid/${name.replace(' ', '-')}.ts" }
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

    private fun add(): Long {
        repo.addM3u("Test", "http://tv.invalid/list.m3u")
        assertTrue("${finished()}", finished() is ImportState.Done)
        return db.playlists().getAllBlocking().single().id
    }

    private fun refresh(id: Long): ImportState.Done {
        repo.refresh(id)
        return finished() as ImportState.Done
    }

    private fun listed(id: Long, channel: String): List<ProgrammeEntity> = runBlocking { db.programmes().inRange(id, channel, start - 1000 * hour, start + 1000 * hour) }
    private fun titles(id: Long, channel: String) = listed(id, channel).map { it.title }
    private fun match(name: String): String? = db.channels().liveRowsBlocking(0, Long.MAX_VALUE).first { it.baseName == name }.epgId

    @Test fun aGuideThatFailsKeepsTheListingsAndTheMatches() {
        // Matched by its name: its own guide id is nowhere in the guide.
        playlist(1, "North One" to "wrong", "South Two" to "two")
        answers["guide1.xml"] = guide(mapOf("n1.tv" to "North One", "two" to "South Two"), listOf(programme("n1.tv", 2, "News"), programme("two", 2, "Film")))
        val id = add()
        assertEquals("n1.tv", match("North One"))
        val before = listed(id, "n1.tv") + listed(id, "two")

        for (broken in listOf(null, "<html>Forbidden", guide(emptyMap(), emptyList()), guide(mapOf("n1.tv" to "North One"), listOf(programme("n1.tv", 2, "Half")), end = "<progr"))) {
            if (broken == null) answers.remove("guide1.xml") else answers["guide1.xml"] = broken
            assertTrue(refresh(id).guideNote.orEmpty().startsWith("The TV guide didn't load"))
            assertEquals("n1.tv", match("North One"))
            assertEquals(before, listed(id, "n1.tv") + listed(id, "two"))
        }
        assertTrue(dir.listFiles().orEmpty().none { it.name.endsWith(".tmp") })
    }

    @Test fun anUnchangedGuideIsLeftAloneByARefreshAndANewChannelReadsItAgain() {
        playlist(1, "North One" to "wrong", "Nowhere" to "none")
        answers["guide1.xml"] = guide(mapOf("n1.tv" to "North One", "two" to "South Two"), listOf(programme("n1.tv", 2, "News"), programme("two", 2, "Film")))
        val id = add()
        assertNull(match("Nowhere"))
        val stamp = db.programmes().stampBlocking()
        db.playlists().updateBlocking(db.playlists().getBlocking(id)!!.copy(refreshedAt = 1L))
        asked.clear()
        runBlocking { repo.upkeep(24) }
        assertEquals("The playlist was loaded again", 1, asked["list.m3u"])
        assertEquals("Nothing stored again", stamp, db.programmes().stampBlocking())
        assertEquals("n1.tv", match("North One"))
        assertNull("Known not to be in the guide", match("Nowhere"))

        playlist(1, "North One" to "wrong", "Nowhere" to "none", "South Two" to "x")
        assertEquals(2, refresh(id).programmes)
        assertEquals("two", match("South Two"))
        assertEquals(listOf("Film"), titles(id, "two"))
    }

    @Test fun oneBrokenGuideOfSeveralDoesNotBlankItsChannels() {
        playlist(2, "North One" to "one", "South Two" to "two")
        answers["guide1.xml"] = guide(mapOf("one" to "North One"), listOf(programme("one", 2, "Old one")))
        answers["guide2.xml"] = guide(mapOf("two" to "South Two"), listOf(programme("two", 2, "Old two")))
        val id = add()
        answers.remove("guide1.xml")
        answers["guide2.xml"] = guide(mapOf("two" to "South Two"), listOf(programme("two", 2, "New two")))
        refresh(id)
        assertEquals(listOf("Old one"), titles(id, "one"))
        assertEquals(listOf("New two"), titles(id, "two"))
        assertEquals("one", match("North One"))
        // Cut short, it still does for a channel with nothing at all to show.
        playlist(2, "North One" to "one", "South Two" to "two", "West Three" to "three")
        answers["guide1.xml"] = guide(mapOf("one" to "North One", "three" to "West Three"), listOf(programme("one", 2, "Newer"), programme("three", 2, "First")), end = "")
        refresh(id)
        assertEquals(listOf("Old one"), titles(id, "one"))
        assertEquals(listOf("First"), titles(id, "three"))
        // And back to normal once it's whole again.
        answers["guide1.xml"] = guide(mapOf("one" to "North One"), listOf(programme("one", 2, "Newest")))
        refresh(id)
        assertEquals(listOf("Newest"), titles(id, "one"))
        assertEquals("No channel uses it any more", emptyList<String>(), titles(id, "three"))
    }

    @Test fun guidesByTheHourWithRepeatsAndSharedChannelsAreStoredOnce() {
        // The second guide has North One's channel too, wanted there by another of the playlist's channels.
        playlist(2, "North One" to "one", "North One Extra" to "x", "South Two" to "two")
        val names = mapOf("one" to "North One", "two" to "South Two")
        answers["guide1.xml"] = guide(names, (0 until 50).flatMap { listOf(programme("one", it, "One $it"), programme("two", it, "Two $it"), programme("one", it, "One $it")) })
        answers["guide2.xml"] = guide(mapOf("one" to "North One Extra"), listOf(programme("one", 0, "Someone else's")))
        val id = add()
        assertEquals((0 until 50).map { "One $it" }, titles(id, "one"))
        assertEquals((0 until 50).map { "Two $it" }, titles(id, "two"))
        assertEquals("one", match("North One Extra"))
        assertEquals(100, db.playlists().getBlocking(id)!!.programmeCount)
    }

    @Test fun manyChannelsAreStoredAFewAtATime() {
        playlist(1, *(1..90).map { "Channel $it" to "c$it" }.toTypedArray())
        answers["guide1.xml"] = guide((1..90).associate { "c$it" to "Channel $it" }, (1..90).flatMap { c -> (0 until 24).map { programme("c$c", it, "$c at $it") } })
        val id = add()
        assertEquals(90 * 24, db.playlists().getBlocking(id)!!.programmeCount)
        for (c in 1..90) assertEquals((0 until 24).map { "$c at $it" }, titles(id, "c$c"))
    }

    @Test fun upkeepDoesEachPlaylistOnceAndWaitsToBeLetIn() {
        playlist(1, "North One" to "one")
        answers["guide1.xml"] = guide(mapOf("one" to "North One"), listOf(programme("one", 2, "News")))
        val id = add()
        runBlocking { repo.upkeep(24) { throw AssertionError("Nothing is due") } }

        // Both the playlist and its guide are due: the reload brings the guide, which isn't then done again.
        val old = System.currentTimeMillis() - 30 * hour
        db.playlists().updateBlocking(db.playlists().getBlocking(id)!!.copy(refreshedAt = old, guideRefreshedAt = old))
        asked.clear()
        runBlocking { repo.upkeep(24, onlyGuideGone = true) }
        assertTrue("Its guide still has something to show, so it waits for the unhurried look", asked.isEmpty())
        val told = ArrayList<Boolean>()
        runBlocking {
            repo.upkeep(24) { told += it }
            repo.upkeep(24) { told += it }
        }
        assertEquals(listOf(false), told)
        assertEquals(mapOf("list.m3u" to 1, "guide1.xml" to 1), asked.toMap())
        assertEquals(ImportState.Idle, repo.importState.value)

        // Run out, with reloads turned off: just the guide.
        db.programmes().deleteForPlaylistBlocking(id)
        db.playlists().updateBlocking(db.playlists().getBlocking(id)!!.copy(refreshedAt = old, guideRefreshedAt = old))
        File(dir, "guides.properties").delete()
        asked.clear()
        val fresh = PlaylistRepository(db, http, CoroutineScope(SupervisorJob() + Dispatchers.IO), guideDir = dir)
        runBlocking { fresh.upkeep(0, onlyGuideGone = true) { told += it } }
        assertEquals(listOf(false, true), told)
        assertEquals(mapOf("guide1.xml" to 1), asked.toMap())
        assertEquals(listOf("News"), titles(id, "one"))
    }

    @Test fun aReloadThatFailsIsNotTriedAtEveryTurn() {
        playlist(1, "North One" to "one")
        answers["guide1.xml"] = guide(mapOf("one" to "North One"), listOf(programme("one", 2, "News")))
        val id = add()
        db.playlists().updateBlocking(db.playlists().getBlocking(id)!!.copy(refreshedAt = 1L))
        answers.remove("list.m3u")
        asked.clear()
        runBlocking { repeat(3) { repo.upkeep(24) } }
        assertEquals("Once, and its one more try", 2, asked["list.m3u"])
        assertEquals(listOf("News"), titles(id, "one"))
    }

    @Test fun theGuideIsStillFetchedWhenThePlaylistItselfWontLoad() {
        playlist(1, "North One" to "one")
        answers["guide1.xml"] = guide(mapOf("one" to "North One"), listOf(programme("one", 2, "News")))
        val id = add()
        db.playlists().updateBlocking(db.playlists().getBlocking(id)!!.copy(refreshedAt = 1L, guideRefreshedAt = 1L))
        answers.remove("list.m3u")
        answers["guide1.xml"] = guide(mapOf("one" to "North One"), listOf(programme("one", 2, "Newer")))
        runBlocking { repo.upkeep(24) }
        assertEquals(listOf("Newer"), titles(id, "one"))
    }

    @Test fun aPlaylistWithoutAGuideIsNeverHurried() {
        answers["list.m3u"] = "#EXTM3U\n#EXTINF:-1,One\nhttp://tv.invalid/1.ts"
        val id = add()
        db.playlists().updateBlocking(db.playlists().getBlocking(id)!!.copy(refreshedAt = 1L))
        asked.clear()
        runBlocking { repo.upkeep(24, onlyGuideGone = true) }
        assertTrue(asked.isEmpty())
        val told = ArrayList<Boolean>()
        runBlocking { repo.upkeep(24) { told += it } }
        assertEquals(listOf(false), told)
    }
}
