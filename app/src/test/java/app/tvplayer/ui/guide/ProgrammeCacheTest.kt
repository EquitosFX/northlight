package app.tvplayer.ui.guide

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.tvplayer.core.live.LineupChannel
import app.tvplayer.data.ChannelsRepository
import app.tvplayer.data.db.AppDatabase
import app.tvplayer.data.db.PlaylistEntity
import app.tvplayer.data.db.ProgrammeEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Rows read ahead are there when the guide reaches them; "none" is remembered, and isn't "not read yet". */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ProgrammeCacheTest {
    private val hour = 3_600_000L
    private val origin = 1_800_000_000_000L

    private fun channel(guideId: String?) =
        LineupChannel(key = "1|$guideId", name = "One", logo = null, group = null, number = 1, variantIds = listOf(1L), playlistId = 1L, guideId = guideId)

    @Test fun rowsReadAheadAreThere() = runBlocking<Unit> {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java).allowMainThreadQueries().build()
        db.playlists().insertBlocking(PlaylistEntity(id = 1L, name = "Test", type = PlaylistEntity.TYPE_M3U, address = "http://list.invalid/list.m3u", addedAt = 0L))
        db.programmes().insertAllBlocking(
            listOf(ProgrammeEntity(playlistId = 1L, channelGuideId = "one", start = origin + hour, stop = origin + 2 * hour, title = "News")),
        )
        val channels = ChannelsRepository(db)
        val cache = ProgrammeCache()
        val some = channel("one")
        val none = channel("two")
        assertNull(cache.get(some, origin))
        cache.prefetch(channels, listOf(some, none), origin)
        assertEquals(listOf("News"), cache.get(some, origin)?.map { it.title })
        // Read, and nothing on: an empty list. Another day, not read: null.
        assertEquals(emptyList<ProgrammeEntity>(), cache.get(none, origin))
        assertNull(cache.get(none, origin + 24 * hour))
        // No guide at all needs no reading.
        assertEquals(emptyList<ProgrammeEntity>(), cache.get(channel(null), origin))
        // A newer TV guide: everything is read again.
        cache.checkStamp(channels.programmeStamp())
        assertNull(cache.get(some, origin))
        db.close()
    }
}
