package app.tvplayer.player

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * Who has the provider's connection, when it's the backup player. Many accounts allow one at a time, and
 * VLC can take a while to let go of its own (it waits for its reading to finish), so that's done away from
 * the screen's thread and whatever plays next waits here for it, though never for long.
 *
 * (Nothing of VLC's is named here: the normal player can use this without VLC being loaded.)
 */
object BackupHold {
    const val MOST_MILLIS = 1_500L

    private val held = CopyOnWriteArrayList<Hold>()

    /** The backup player is about to open a stream. */
    fun take(): Hold = Hold().also { held += it }

    /** Whether there's anything worth waiting for. */
    val busy: Boolean get() = held.any { it.left(MOST_MILLIS) > 0 }

    /** Waits until the backup player's connections are closed, or [most] after it was told to close them. */
    suspend fun awaitFree(most: Long = MOST_MILLIS) {
        val until = now() + most
        for (hold in held) {
            val left = minOf(hold.left(most), until - now())
            if (left > 0) withTimeoutOrNull(left) { hold.done.await() }
        }
    }

    private fun now() = System.nanoTime() / 1_000_000

    class Hold internal constructor() {
        internal val done = CompletableDeferred<Unit>()
        @Volatile private var lettingGoAt: Long? = null

        /** How much longer it's worth waiting for: one that's been stuck a while isn't waited for again. */
        internal fun left(most: Long): Long = (lettingGoAt ?: now()) + most - now()

        /** Does [steps] in order on a thread of their own; one that fails doesn't stop the rest. */
        fun letGo(steps: List<() -> Unit>) {
            lettingGoAt = now()
            thread(name = "backup-player-close", isDaemon = true) {
                steps.forEach { step -> runCatching { step() } }
                held -= this
                done.complete(Unit)
            }
        }
    }
}
