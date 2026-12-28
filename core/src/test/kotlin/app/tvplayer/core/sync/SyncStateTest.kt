package app.tvplayer.core.sync

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Whole exchanges between boxes held in memory, sealed and opened as they are on the network. */
class SyncStateTest {
    private val lock = SyncLock("AB3K9Q")
    private val sky = SyncNames.tag("xtream", "http://one.example/", "me")
    private val other = SyncNames.tag("xtream", "http://two.example", "me")

    private interface Box {
        fun send(): JsonObject
        fun take(theirs: JsonObject): JsonObject
    }

    /** As SyncRepository does it: what's here, and what was last agreed. */
    private open inner class NewBox(val name: String, tags: Map<Long, String>) : Box {
        var names = SyncNames(tags)
        var settled: Set<String>? = null
        val favourites = LinkedHashSet<String>()
        val places = HashMap<String, Pair<Long, String>>()
        val habits = HashMap<String, String>()
        var agreed = SyncState()
        var now = 1_000L

        fun refresh() {
            val mine = names.owned(settled)
            agreed = agreed.copy(
                favourites = SyncMerge.stamp(agreed.favourites, favourites.mapNotNull(names::portable).associateWith { "" }, now) { it.substringBefore('|') in mine },
                progress = SyncMerge.stamp(agreed.progress, places.mapValues { it.value.second }, now, stampOf = { url, _ -> places.getValue(url).first }),
            )
        }

        private fun SyncMerge.stamp(a: Map<String, SyncEntry>, b: Map<String, String>, now: Long, owns: (String) -> Boolean) =
            stamp(a, b, now, stampOf = { _, _ -> now }, owns = owns)

        override fun send(): JsonObject {
            refresh()
            return agreed.toJson(name, habits, names)
        }

        override fun take(theirs: JsonObject): JsonObject {
            refresh()
            agreed = agreed.merge(SyncState.from(theirs))
            habits += SyncState.habits(theirs, names)
            for ((key, entry) in agreed.favourites) names.local(key)?.let { if (entry.present) favourites += it else favourites -= it }
            settled = names.settled
            for ((url, entry) in agreed.progress) if (entry.present) places[url] = entry.at to entry.value else places -= url
            return agreed.toJson(name, habits, names)
        }
    }

    /** What build 477 sends and reads: habits by its own playlist numbers, under "habits". */
    private inner class OldBox(name: String, tags: Map<Long, String>) : NewBox(name, tags) {
        private fun old(json: JsonObject) = buildJsonObject {
            for ((k, v) in json) if (k != "habits2") put(k, v)
            put("habits", buildJsonObject { habits.forEach { (k, v) -> put(k, v) } })
        }

        override fun send() = old(super.send())
        override fun take(theirs: JsonObject): JsonObject {
            (theirs["habits"] as? JsonObject)?.forEach { (k, v) -> (v as? JsonPrimitive)?.content?.let { habits[k] = it } }
            return old(super.take(JsonObject(theirs - "habits2")))
        }
    }

    private fun wire(json: JsonObject): JsonObject =
        SyncMerge.parse(String(lock.open(lock.seal(json.toString().toByteArray()))!!, Charsets.UTF_8))

    private fun exchange(from: Box, to: Box) {
        from.take(wire(to.take(wire(from.send()))))
    }

    @Test
    fun habitsLandOnTheSameChannelWhateverThePlaylistsNumber() {
        val shield = NewBox("Shield", mapOf(1L to sky, 2L to other))
        val bedroom = NewBox("Bedroom", mapOf(1L to other, 7L to sky))
        shield.habits["1|bbc one"] = "5"
        bedroom.habits["1|film4"] = "3"
        exchange(shield, bedroom)
        assertEquals(mapOf("7|bbc one" to "5", "1|film4" to "3"), bedroom.habits)
        assertEquals(mapOf("1|bbc one" to "5", "2|film4" to "3"), shield.habits)
    }

    @Test
    fun habitsForAPlaylistOnlyOneBoxHasStayThere() {
        val shield = NewBox("Shield", mapOf(1L to sky))
        val bedroom = NewBox("Bedroom", mapOf(1L to other))
        shield.habits["1|bbc one"] = "5"
        // Left from a playlist since removed: not sent at all.
        shield.habits["9|gone"] = "5"
        assertEquals(setOf("$sky|bbc one"), shield.send().getValue("habits2").jsonObject.keys)
        exchange(shield, bedroom)
        assertTrue(bedroom.habits.isEmpty())
    }

    @Test
    fun aBoxOnAnOldBuildSwapsEverythingButHabits() {
        for (oldFirst in listOf(true, false)) {
            val new = NewBox("Shield", mapOf(1L to sky))
            val old = OldBox("Bedroom", mapOf(4L to sky, 1L to other))
            new.habits["1|bbc one"] = "5"
            old.habits["1|film4"] = "3"
            new.favourites += "1|bbc one"
            old.favourites += "4|itv1"
            old.places["film"] = 500L to "half way"
            if (oldFirst) exchange(old, new) else exchange(new, old)
            assertEquals(setOf("1|bbc one", "1|itv1"), new.favourites)
            assertEquals(setOf("4|bbc one", "4|itv1"), old.favourites)
            assertEquals("half way", new.places.getValue("film").second)
            assertEquals(mapOf("1|bbc one" to "5"), new.habits)
            assertEquals(mapOf("1|film4" to "3"), old.habits)
        }
    }

    @Test
    fun theNewestPlaceAndARemovalReachTheOtherBox() {
        val shield = NewBox("Shield", mapOf(1L to sky))
        val bedroom = NewBox("Bedroom", mapOf(2L to sky))
        shield.favourites += "1|bbc one"
        shield.places["film"] = 500L to "early"
        exchange(shield, bedroom)
        bedroom.places["film"] = 900L to "late"
        bedroom.favourites -= "2|bbc one"
        bedroom.now = 2_000
        exchange(shield, bedroom)
        assertEquals("late", shield.places.getValue("film").second)
        assertTrue(shield.favourites.isEmpty())
        // Nothing changed since: the same again, so nothing to write.
        val before = shield.agreed
        exchange(bedroom, shield)
        assertEquals(before, shield.agreed)
    }

    @Test
    fun aPlaylistAddedAfterSyncingStartedGetsItsFavouritesInsteadOfWipingThem() {
        val shield = NewBox("Shield", mapOf(1L to sky))
        shield.favourites += "1|bbc one"
        val bedroom = NewBox("Bedroom", emptyMap())
        exchange(bedroom, shield)
        bedroom.names = SyncNames(mapOf(1L to sky))
        bedroom.now = 2_000
        exchange(bedroom, shield)
        assertEquals(setOf("1|bbc one"), shield.favourites)
        assertEquals(setOf("1|bbc one"), bedroom.favourites)
        // Removed and added again between two syncs: the same.
        bedroom.names = SyncNames(mapOf(2L to sky))
        bedroom.favourites.clear()
        bedroom.now = 3_000
        exchange(shield, bedroom)
        assertEquals(setOf("2|bbc one"), bedroom.favourites)
        // Taken off there after that: off everywhere.
        bedroom.favourites.clear()
        bedroom.now = 4_000
        exchange(shield, bedroom)
        assertTrue(shield.favourites.isEmpty())
    }

    @Test
    fun sectionsMissingOrNotAsExpectedAreIgnored() {
        val names = SyncNames(mapOf(1L to sky))
        val odd = SyncMerge.parse("""{"box":"x","fav":[1],"prog":"no","habits2":{"$sky|a":{"b":1},"$sky|c":null,"$sky|d":"2"},"later":{}}""")
        assertEquals(SyncState(), SyncState.from(odd))
        assertEquals(mapOf("1|d" to "2"), SyncState.habits(odd, names))
        assertTrue(SyncState.habits(SyncMerge.parse("""{"habits":{"1|a":"2"}}"""), names).isEmpty())
        assertEquals("x", odd.getValue("box").jsonPrimitive.content)
    }

    /** Boxes on different builds must name a playlist alike, so how the tag is made can't change. */
    @Test
    fun aPlaylistsTagIsTheSameHoweverItsAddressWasTyped() {
        assertEquals(SyncNames.tag("xtream", "http://one.example", "me"), SyncNames.tag("xtream", " HTTP://One.Example/ ", " me "))
        assertFalse(sky == SyncNames.tag("xtream", "http://one.example", "you"))
        assertEquals(TAG, SyncNames.tag("xtream", "http://one.example", "me"))
    }

    private companion object {
        const val TAG = "fc3a6d23aa"
    }
}
