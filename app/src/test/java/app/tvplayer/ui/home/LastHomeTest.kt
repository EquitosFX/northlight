package app.tvplayer.ui.home

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class LastHomeTest {
    private val hour = 3_600_000L
    private val evening = 1_766_872_800_000L
    private fun tile(name: String) = Tile(title = name, caption = "", color = 1L, channelKey = "1|$name")

    private fun home() = LastHome(
        day = "2025-12-27", hasTitles = true, progress = emptyList(), history = emptyList(), heroFor = null, hero = null, recent = emptyList(),
        favourites = false, channels = emptyList(), usual = listOf(tile("News")), myList = emptyList(), airing = emptyList(), christmas = emptyList(),
        suggestions = listOf(
            HomeRail("Because you watched Fargo", listOf(tile("a")), id = "because|S|Fargo"),
            HomeRail("Because you watched Fargo", listOf(tile("b")), id = "because|F|Fargo"),
        ),
        at = evening,
    )

    private fun read(text: String, now: Long): LastHome {
        val file = File.createTempFile("last-home", ".json")
        try {
            file.writeText(text)
            return LastHome.read(file, now).also { assertNotNull(it) }!!
        } finally {
            file.delete()
        }
    }

    @Test fun usualChannelsOnlyAroundTheSameTimeOfDay() {
        assertEquals(1, read(home().write(), evening + hour).usual.size)
        assertEquals(1, read(home().write(), evening + 23 * hour).usual.size)
        assertTrue(read(home().write(), evening + 10 * hour).usual.isEmpty())
    }

    @Test fun rowsOfOneTitleKeepTheirIds() {
        assertEquals(listOf("because|S|Fargo", "because|F|Fargo"), read(home().write(), evening).suggestions.map { it.id })
    }

    /** As build 477 wrote it: no time kept, and rows without an id. */
    @Test fun anOlderFileStillLoads() {
        val old = org.json.JSONObject(home().write())
        old.remove("at")
        val rails = old.getJSONArray("suggestions")
        for (i in 0 until rails.length()) rails.getJSONObject(i).remove("id")
        val kept = read(old.toString(), evening + 10 * hour)
        assertEquals(1, kept.usual.size)
        assertEquals("Because you watched Fargo", kept.suggestions.first().id)
    }
}
