package app.tvplayer.player

import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import app.tvplayer.NorthlightApp
import app.tvplayer.data.db.ProgressEntity
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Where a film was left, and whether it was paused, through everything that starts it again by itself. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@OptIn(UnstableApi::class)
class FilmPlaceTest {
    private val app = ApplicationProvider.getApplicationContext<NorthlightApp>()
    private val looper = shadowOf(Looper.getMainLooper())
    // (Nothing answers there: the film never loads.)
    private val film = VodItem("http://127.0.0.1:9/film.mkv", "Film")

    private fun saved() = runBlocking(Dispatchers.IO) { app.container.database.progress().all().firstOrNull { it.url == film.url } }

    private fun until(what: String, done: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!done()) {
            assertTrue("Waited too long for $what", System.currentTimeMillis() < end)
            looper.idle()
            Thread.sleep(20)
        }
    }

    private fun play(use: (LivePlayerController) -> Unit) {
        runBlocking(Dispatchers.IO) {
            app.container.database.progress().save(ProgressEntity(film.url, film.title, null, null, null, positionMs = 600_000, durationMs = 5_400_000, updatedAt = 1))
        }
        val controller = LivePlayerController(app, app.container.http, app.container.channels, app.container.settings, CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate))
        try {
            controller.playVod(film)
            until("the film to be opened") { controller.player.mediaItemCount > 0 }
            use(controller)
        } finally {
            controller.release()
        }
    }

    @Test fun aFilmLeftBeforeItLoadsKeepsItsLength() = play { controller ->
        assertEquals(600_000L, controller.mediaPosition())
        controller.close()
        until("its place to be saved") { saved()!!.updatedAt > 1 }
        assertEquals(600_000L, saved()!!.positionMs)
        assertEquals(5_400_000L, saved()!!.durationMs)
    }

    @Test fun pausedStaysPausedThroughBeingStartedAgain() = play { controller ->
        controller.togglePause()
        assertTrue(controller.paused)
        controller.networkBack()
        looper.idleFor(Duration.ofSeconds(1))
        assertTrue(controller.paused)
        // Home and back.
        controller.onStop()
        controller.onStart()
        looper.idleFor(Duration.ofSeconds(1))
        assertTrue(controller.paused)
        assertEquals(600_000L, controller.mediaPosition())
        // The Play key plays, however often it's pressed; so does trying again.
        controller.play()
        controller.play()
        assertFalse(controller.paused)
    }

    @Test fun theBackupPlayersPlaceIsKept() = play { controller ->
        val stream = runBlocking { controller.backupStream() }!!
        assertEquals(600_000L, stream.startMs)
        controller.releaseForBackup()
        // Before it's said anything, and after: where it is, not where this one stopped.
        assertEquals(600_000L, runBlocking { controller.backupStream() }!!.startMs)
        controller.backupAt(900_000, 5_400_000)
        assertEquals(900_000L, runBlocking { controller.backupStream() }!!.startMs)
        // Nothing starts up again behind it.
        looper.idleFor(Duration.ofSeconds(60))
        assertEquals(androidx.media3.common.Player.STATE_IDLE, controller.player.playbackState)
    }
}
