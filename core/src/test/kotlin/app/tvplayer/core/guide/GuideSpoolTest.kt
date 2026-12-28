package app.tvplayer.core.guide

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GuideSpoolTest {
    private val file = File.createTempFile("spool", ".tmp")

    private fun programme(channel: String, hour: Int, title: String = "$channel at $hour") =
        GuideProgramme(channel, hour * 3_600_000L, (hour + 1) * 3_600_000L, title)

    @Test fun everythingComesBackAsItWas() {
        val full = GuideProgramme("one", 5, 10, "Café £5 — 日本", "Part 2", "x".repeat(100_000), listOf("Drama", "Crime"), season = 0, episode = 7)
        GuideSpool(file).use { spool ->
            val section = spool.section()
            section.add(full)
            section.add(GuideProgramme("one", 10, 20, ""))
            // (Only the first category is kept: it's all that's ever stored.)
            assertEquals(listOf(full.copy(categories = listOf("Drama")), GuideProgramme("one", 10, 20, "")), section.read("one"))
        }
        assertFalse("The file goes when it's done with", file.exists())
    }

    @Test fun aGuideListedHourByHourIsReadBackByChannel() {
        GuideSpool(file).use { spool ->
            val section = spool.section()
            for (hour in 0 until 300) for (channel in 1..40) section.add(programme("c$channel", hour))
            assertEquals((1..40).map { "c$it" }.toSet(), section.channels)
            for (channel in 1..40) assertEquals((0 until 300).map { "c$channel at $it" }, section.read("c$channel").map { it.title })
        }
    }

    @Test fun longStretchesAreReadInFull() {
        GuideSpool(file).use { spool ->
            val section = spool.section()
            for (hour in 0 until 5_000) section.add(programme("one", hour).copy(description = "d".repeat(1_000)))
            assertEquals(5_000, section.read("one").size)
        }
    }

    @Test fun aProgrammeListedTwiceComesBackOnceAndInOrder() {
        GuideSpool(file).use { spool ->
            val section = spool.section()
            for (hour in listOf(3, 1, 2, 1, 3)) section.add(programme("one", hour))
            section.add(programme("one", 2, "Something else"))
            assertEquals(listOf("one at 1", "one at 2", "Something else", "one at 3"), section.read("one").map { it.title })
        }
    }

    @Test fun twoGuidesWithTheSameChannelStayApart() {
        GuideSpool(file).use { spool ->
            val first = spool.section().apply { add(programme("bbc1", 1, "From the first")) }
            val second = spool.section().apply { add(programme("bbc1", 1, "From the second")) }
            assertEquals("From the first", first.read("bbc1").single().title)
            assertEquals("From the second", second.read("bbc1").single().title)
            assertTrue(second.read("nowhere").isEmpty())
        }
    }
}
