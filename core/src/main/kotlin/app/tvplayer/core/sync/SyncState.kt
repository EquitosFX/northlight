package app.tvplayer.core.sync

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import java.security.MessageDigest

/**
 * Names for channels that mean the same on every box. A channel's key here starts with this box's own
 * number for its playlist ("3|bbc one"); between boxes the playlist goes by a tag made from its address
 * and user instead ("a1b2c3d4e5|bbc one").
 */
class SyncNames(
    /** This box's playlists: number to [tag]. */
    val tags: Map<Long, String>,
) {
    private val ids = tags.entries.associate { (id, tag) -> tag to id }

    /** The name other boxes know [key] by, or null when its playlist isn't on this box. */
    fun portable(key: String): String? {
        val id = key.substringBefore('|').toLongOrNull() ?: return null
        return (tags[id] ?: return null) + "|" + key.substringAfter('|')
    }

    /** This box's key for another box's [name], or null when that playlist isn't on this box. */
    fun local(name: String): String? = ids[name.substringBefore('|')]?.let { "$it|" + name.substringAfter('|') }

    /** Which playlists are here, to remember once the other boxes' favourites on them have been put in place. */
    val settled: Set<String> = tags.mapTo(HashSet()) { (id, tag) -> "$id|$tag" }

    /**
     * The tags of playlists here whose missing favourites were taken off here. On a playlist added since
     * [before] (null: not known, so all count) they are only not here yet: counting those as taken off
     * would take them off every box.
     */
    fun owned(before: Set<String>?): Set<String> =
        tags.entries.filter { (id, tag) -> before == null || "$id|$tag" in before }.mapTo(HashSet()) { it.value }

    companion object {
        fun tag(type: String, address: String, username: String?): String {
            val text = listOf(type, address.trim().trimEnd('/').lowercase(), username.orEmpty().trim()).joinToString("|")
            return MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).take(5).joinToString("") { "%02x".format(it) }
        }
    }
}

/** What the boxes keep in step, and how it's written down to send. Sections a box doesn't know are ignored. */
data class SyncState(
    val favourites: Map<String, SyncEntry> = emptyMap(),
    val order: Map<String, SyncEntry> = emptyMap(),
    val list: Map<String, SyncEntry> = emptyMap(),
    val progress: Map<String, SyncEntry> = emptyMap(),
    /** Copies the viewer has said are another film ([app.tvplayer.core.vod.TitleFix]). */
    val fixes: Map<String, SyncEntry> = emptyMap(),
) {
    fun merge(theirs: SyncState) = SyncState(
        favourites = SyncMerge.merge(favourites, theirs.favourites),
        order = SyncMerge.merge(order, theirs.order),
        list = SyncMerge.merge(list, theirs.list),
        progress = SyncMerge.merge(progress, theirs.progress),
        fixes = SyncMerge.merge(fixes, theirs.fixes),
    )

    /** To send: with the sender's name and its viewing [habits] (by this box's own channel keys). */
    fun toJson(box: String, habits: Map<String, String>, names: SyncNames): JsonObject = buildJsonObject {
        put("box", box)
        put("fav", SyncMerge.encode(favourites))
        put("order", SyncMerge.encode(order))
        put("list", SyncMerge.encode(list))
        put("prog", SyncMerge.encode(progress))
        put("fix", SyncMerge.encode(fixes))
        // "habits", which older builds send and look for, went by the sender's own playlist numbers, so its
        // marks could land on another provider's channel. It's neither sent nor read any more: a box still
        // on an older build finds no habits to take in, and swaps everything else as before.
        put(HABITS, buildJsonObject { for ((key, marks) in habits) names.portable(key)?.let { put(it, marks) } })
    }

    companion object {
        private const val HABITS = "habits2"

        fun from(json: JsonObject) = SyncState(
            favourites = SyncMerge.decode(json["fav"] as? JsonObject),
            order = SyncMerge.decode(json["order"] as? JsonObject),
            list = SyncMerge.decode(json["list"] as? JsonObject),
            progress = SyncMerge.decode(json["prog"] as? JsonObject),
            fixes = SyncMerge.decode(json["fix"] as? JsonObject),
        )

        /** Another box's viewing habits by this box's channel keys, without channels it hasn't got. */
        fun habits(json: JsonObject, names: SyncNames): Map<String, String> =
            (json[HABITS] as? JsonObject)?.mapNotNull { (name, marks) ->
                val key = names.local(name) ?: return@mapNotNull null
                (marks as? JsonPrimitive)?.contentOrNull?.let { key to it }
            }?.toMap().orEmpty()
    }
}
