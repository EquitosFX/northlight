package app.tvplayer.core.sync

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * One thing kept in step between the viewer's boxes (a favourite, a My list title, a film part-watched):
 * whether it's there, when that last changed, and what it holds.
 */
data class SyncEntry(val present: Boolean, val at: Long, val value: String = "")

/**
 * Keeping favourites, My list and Continue watching the same on every box. Each box remembers, for
 * every item, whether it's there and when that last changed; boxes swap these and the newest change
 * wins, so taking something off one box takes it off the others too (instead of it coming back).
 */
object SyncMerge {
    /**
     * Notes this box's own changes since it last looked: items new or changed since [previous] are
     * stamped [now] (or the time [stampOf] gives), items gone are marked removed at [now].
     */
    fun stamp(
        previous: Map<String, SyncEntry>,
        current: Map<String, String>,
        now: Long,
        stampOf: (String, String) -> Long = { _, _ -> now },
        /** Items this box can hold (a favourite from a playlist it doesn't have is left as the others say). */
        owns: (String) -> Boolean = { true },
    ): Map<String, SyncEntry> {
        val out = HashMap<String, SyncEntry>(previous.size + current.size)
        for ((key, entry) in previous) {
            if (!owns(key) && key !in current) {
                out[key] = entry
                continue
            }
            val value = current[key]
            out[key] = when {
                value == null -> if (entry.present) SyncEntry(false, now) else entry
                !entry.present || entry.value != value -> SyncEntry(true, maxOf(stampOf(key, value), entry.at + 1), value)
                else -> entry
            }
        }
        for ((key, value) in current) if (key !in previous) out[key] = SyncEntry(true, stampOf(key, value), value)
        return out
    }

    /** The newest of each item across two boxes (taking something off beats keeping it, at the same moment). */
    fun merge(a: Map<String, SyncEntry>, b: Map<String, SyncEntry>): Map<String, SyncEntry> {
        val out = HashMap(a)
        for ((key, theirs) in b) {
            val mine = out[key]
            if (mine == null || theirs.at > mine.at || (theirs.at == mine.at && !theirs.present && mine.present)) out[key] = theirs
        }
        return out
    }

    /** Removals older than [before] are forgotten, so the lists don't grow for ever. */
    fun prune(state: Map<String, SyncEntry>, before: Long): Map<String, SyncEntry> = state.filterValues { it.present || it.at >= before }

    fun encode(state: Map<String, SyncEntry>): JsonObject = buildJsonObject {
        for ((key, e) in state) {
            put(key, buildJsonObject {
                put("p", e.present)
                put("t", e.at)
                if (e.value.isNotEmpty()) put("v", e.value)
            })
        }
    }

    fun decode(json: JsonObject?): Map<String, SyncEntry> = json?.mapNotNull { (key, element) ->
        val o = element as? JsonObject ?: return@mapNotNull null
        val present = (o["p"] as? JsonPrimitive)?.booleanOrNull ?: return@mapNotNull null
        val at = (o["t"] as? JsonPrimitive)?.longOrNull ?: return@mapNotNull null
        key to SyncEntry(present, at, (o["v"] as? JsonPrimitive)?.content.orEmpty())
    }?.toMap().orEmpty()

    fun parse(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject
}

/**
 * Locks what boxes send each other with the sync code the viewer typed on each (AES-GCM), so nothing
 * else on the network can read it or pretend to be one of their boxes.
 */
class SyncLock(code: String) {
    private val key = SecretKeySpec(
        MessageDigest.getInstance("SHA-256").digest(("skyfall-sync|" + normalise(code)).toByteArray()),
        "AES",
    )

    /** A short tag naming the group of boxes sharing this code (safe to show on the network). */
    val group: String = MessageDigest.getInstance("SHA-256").digest(("skyfall-group|" + normalise(code)).toByteArray())
        .take(6).joinToString("") { "%02x".format(it) }

    fun seal(plain: ByteArray): ByteArray {
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        return iv + cipher.doFinal(plain)
    }

    /** The plain bytes, or null when they weren't sealed with this code (or were tampered with). */
    fun open(sealed: ByteArray): ByteArray? {
        if (sealed.size < 28) return null
        return runCatching {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, sealed, 0, 12))
            cipher.doFinal(sealed, 12, sealed.size - 12)
        }.getOrNull()
    }

    companion object {
        private const val ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"

        /** A new code to type on the other boxes: six letters and numbers, none easily mistaken for another. */
        fun newCode(random: SecureRandom = SecureRandom()): String = buildString { repeat(6) { append(ALPHABET[random.nextInt(ALPHABET.length)]) } }

        /** As typed: spaces and dashes dropped, small letters made capitals. */
        fun normalise(code: String): String = code.uppercase().filter { it.isLetterOrDigit() }
    }
}
