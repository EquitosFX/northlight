package app.tvplayer.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.tvplayer.core.channels.ChannelVariants
import app.tvplayer.data.db.AppDatabase
import app.tvplayer.data.db.ChannelEntity
import app.tvplayer.data.db.PlaylistEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/** Categories worked out beforehand show exactly what they do when they're worked out as they're opened. */
@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [34])
class ReadyCategoriesTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
    private val dir = File(context.cacheDir, "ready-test").apply { deleteRecursively(); mkdirs() }

    @After fun close() = db.close()

    private fun row(playlist: Long, kind: String, name: String, group: String?, position: Int, remote: Long?) = ChannelEntity(
        playlistId = playlist, kind = kind, name = name, baseName = name, variantKey = ChannelVariants.keyOf(name),
        url = "http://tv.invalid/$kind/u/p/$playlist-$position.mkv", remoteId = remote, logo = "http://img.invalid/$position.jpg",
        groupName = group, number = 0, guideId = null, epgId = null, position = position,
    )

    private fun fill() {
        fun playlist(name: String) = db.playlists().insertBlocking(
            PlaylistEntity(name = name, type = PlaylistEntity.TYPE_XTREAM, address = "http://$name.invalid", username = "u", password = "p", addedAt = 1L),
        ).also { id -> db.playlists().updateBlocking(db.playlists().getBlocking(id)!!.copy(refreshedAt = 1_000L)) }
        val one = playlist("one")
        val two = playlist("two")
        val rows = ArrayList<ChannelEntity>()
        // A very long category, with copies in other qualities and languages, some of them far apart.
        for (i in 0 until 8_000) {
            val name = when (i % 5) {
                0 -> "EN - Silver Road $i (2019) [4K]"
                1 -> "Silver Road ${i - 1} (2019) FHD"
                2 -> "FR - Night River $i (2021)"
                3 -> "Night River ${8_000 - i}"
                else -> "Garden Story $i (${1980 + i % 40})"
            }
            rows += row(one, "movie", name, "EN | Everything", i, i.toLong())
        }
        for (i in 0 until 50) rows += row(two, "movie", "Silver Road ${i * 5} (2019) 4K HDR", if (i % 2 == 0) "EN | Everything" else null, i, i.toLong())
        // Series: whole ones, and an M3U playlist's episode by episode.
        for (i in 0 until 40) rows += row(one, "series", "Harbour $i (2020)", "Drama", i, 9_000L + i)
        for (s in 0 until 12) for (e in 1..6) rows += row(two, "series", "Hollow Fen $s S01 E0$e", "Drama", s * 10 + e, null)
        db.channels().insertAllBlocking(rows)
    }

    private fun shape(rows: List<app.tvplayer.data.db.VodRow>, of: ChannelsRepository) = rows.map { row -> row to of.versionsKnown(row).map { it.id } }

    @Test fun theSameTitlesEitherWay() = runBlocking {
        fill()
        val plain = ChannelsRepository(db)
        val ready = ChannelsRepository(db, keptIn = dir, build = 1)
        assertNull("Nothing's ready yet", ready.startOfGroup("movie", "EN | Everything", 60))
        ready.prepareLists()
        for (kind in listOf("movie", "series")) {
            val groups = plain.groups(kind)
            assertEquals(groups, ready.groups(kind))
            for (group in groups) {
                val whole = shape(plain.inGroup(kind, group.groupName), plain)
                val start = ready.startOfGroup(kind, group.groupName, 60)
                assertNotNull(start)
                assertEquals(whole.take(60), shape(start!!, ready))
                assertEquals(whole, shape(ready.inGroup(kind, group.groupName), ready))
                assertEquals(whole.take(24), shape(ready.firstInGroup(kind, group.groupName, 24), ready))
            }
        }

        // Skyfall opened again: read back, not worked out.
        val later = ChannelsRepository(db, keptIn = dir, build = 1)
        assertEquals(plain.inGroup("movie", "EN | Everything").take(60), later.startOfGroup("movie", "EN | Everything", 60))
        assertNull("Another version of Skyfall works them out for itself", ChannelsRepository(db, keptIn = dir, build = 2).startOfGroup("movie", null, 60))

        // A playlist that's changed: what was kept isn't used, and is made again.
        val id = db.playlists().getAllBlocking().first().id
        db.channels().insertAllBlocking(listOf(row(id, "movie", "Brand New Film (2026)", null, 9_999, 1L)))
        // (Other titles, though the playlists say they're as old as ever: not used at the next opening either.)
        assertNull(ChannelsRepository(db, keptIn = dir, build = 1).startOfGroup("movie", null, 60))
        db.playlists().updateBlocking(db.playlists().getBlocking(id)!!.copy(refreshedAt = 2_000L))
        assertNull(later.startOfGroup("movie", null, 60))
        assertTrue(later.inGroup("movie", null).any { it.name.startsWith("Brand New") })
        later.prepareLists()
        assertTrue(later.startOfGroup("movie", null, 60)!!.any { it.name.startsWith("Brand New") })
    }

    @Test fun searchFindsTheSameFromWhatWasKept() = runBlocking {
        fill()
        val first = ChannelsRepository(db, keptIn = dir, build = 1).search("silver road 10").map { it.name }
        assertTrue(File(dir, "names.bin").exists())
        assertTrue(first.isNotEmpty())
        assertEquals(first, ChannelsRepository(db, keptIn = dir, build = 1).search("silver road 10").map { it.name })
    }

    /** How much there is to gain: the figures are printed, not checked, as they depend on the machine. */
    @Test fun howLongALongCategoryTakes() = runBlocking {
        fill()
        fun took(what: String, times: Int = 7, work: suspend () -> Unit) {
            val all = (1..times).map { val from = System.nanoTime(); runBlocking { work() }; (System.nanoTime() - from) / 1000 }.sorted()
            println("READY $what: median ${all[times / 2] / 1000.0} ms (${all.first() / 1000.0} to ${all.last() / 1000.0})")
        }
        fun fresh(kept: Boolean) = if (kept) ChannelsRepository(db, keptIn = dir, build = 1) else ChannelsRepository(db)
        ChannelsRepository(db, keptIn = dir, build = 1).apply { prepareLists(); prepareSearch() }
        repeat(3) { fresh(false).inGroup("movie", "EN | Everything"); fresh(true).inGroup("movie", "EN | Everything") }
        took("8,000 titles, first posters, before") { app.tvplayer.core.vod.VodVersions.giveBack(); fresh(false).inGroup("movie", "EN | Everything") }
        took("8,000 titles, first posters, now") { app.tvplayer.core.vod.VodVersions.giveBack(); fresh(true).startOfGroup("movie", "EN | Everything", 60) }
        took("8,000 titles, all of them, now") { app.tvplayer.core.vod.VodVersions.giveBack(); fresh(true).inGroup("movie", "EN | Everything") }
        took("a row of 24 from it, before") { app.tvplayer.core.vod.VodVersions.giveBack(); fresh(false).firstInGroup("movie", "EN | Everything", 24) }
        took("a row of 24 from it, now") { app.tvplayer.core.vod.VodVersions.giveBack(); fresh(true).firstInGroup("movie", "EN | Everything", 24) }
        took("names for searching, before") { fresh(false).prepareSearch() }
        took("names for searching, now") { fresh(true).prepareSearch() }
    }
}
