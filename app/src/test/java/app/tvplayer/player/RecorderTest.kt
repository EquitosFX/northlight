package app.tvplayer.player

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.tvplayer.core.live.CopyFailure
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.Collections
import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Live TV's recorder against a pretend provider on this computer: refusals, and a stream that goes quiet. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RecorderTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val server = ServerSocket(0, 10, InetAddress.getLoopbackAddress())
    private val open = Collections.synchronizedList(ArrayList<java.net.Socket>())
    private val asked = Collections.synchronizedList(ArrayList<Long>())
    private val address = "http://127.0.0.1:${server.localPort}/live/1.ts"

    /** Answers every request with [head] and [body], and then says nothing more, leaving it open. */
    private fun answer(head: String, body: ByteArray = ByteArray(0)) = thread(isDaemon = true) {
        runCatching {
            while (true) {
                val socket = server.accept()
                // (Held on to: one nobody has any more is closed by the clean-up, and that's not going quiet.)
                open += socket
                val lines = socket.getInputStream().bufferedReader()
                while (!lines.readLine().isNullOrEmpty()) Unit
                asked += System.nanoTime() / 1_000_000
                socket.getOutputStream().apply { write("HTTP/1.1 $head\r\n\r\n".toByteArray()); write(body); flush() }
            }
        }
    }

    private fun record(another: Boolean, address: String = this.address) = TimeshiftSession(
        http = TimeshiftSession.clientFrom(OkHttpClient()), url = address, userAgent = "test", referrer = null,
        root = File(context.cacheDir, "recorder-test"), windowSeconds = 60.0, maxBytes = 100_000_000, scope = scope,
        anotherCopy = another, canWait = { false }, onFailed = {},
    )

    /** [seconds] of a stream's clock and pictures, 25 a second. */
    private fun stream(seconds: Int): ByteArray = (0 until seconds * 25).map { frame ->
        ByteArray(188) { -1 }.also { p ->
            val base = frame * 3_600L
            p[0] = 0x47; p[1] = 0x41; p[2] = 1; p[3] = 0x30; p[4] = 7
            p[5] = if (frame % 25 == 0) 0x50 else 0x10
            p[6] = (base shr 25).toByte(); p[7] = (base shr 17).toByte(); p[8] = (base shr 9).toByte(); p[9] = (base shr 1).toByte()
            p[10] = (((base and 1) shl 7) or 0x7E).toByte(); p[11] = 0
        }
    }.reduce(ByteArray::plus)

    @After fun close() {
        server.close()
        open.forEach { runCatching { it.close() } }
        scope.cancel()
    }

    @Test fun aCopyThatIsntThereGivesWayAtOnce() = runBlocking {
        answer("404 Not Found\r\nContent-Length: 0\r\nConnection: close")
        val session = record(another = true)
        assertTrue(withTimeout(20_000) { runCatching { session.ready.await() } }.isFailure)
        assertEquals(2, asked.size)
        assertEquals(404, session.code)
        assertEquals(CopyFailure.GONE, session.failure)
        assertFalse(session.gotBytes)
        session.stop()
    }

    @Test fun aStreamThatGoesQuietIsAskedForAgain() = runBlocking {
        answer("200 OK\r\nContent-Type: video/mp2t", stream(5))
        val session = record(another = true)
        withTimeout(20_000) { session.ready.await() }
        // (It was a minute before: the web client's own patience.)
        withTimeout(30_000) { while (asked.size < 2) delay(50) }
        // (Nine seconds, and what a busy computer adds.)
        val gap = asked[1] - asked[0]
        assertTrue("asked again after $gap ms", gap in 7_000L..22_000L)
        assertFalse(session.ended)
        session.stop()
    }

    @Test fun anOddAddressIsAnAnswerNotACrash() = runBlocking {
        val session = record(another = false, address = "rtmp://127.0.0.1/live")
        assertTrue(withTimeout(20_000) { runCatching { session.ready.await() } }.isFailure)
        assertEquals(CopyFailure.BAD_ADDRESS, session.failure)
        assertNull(session.code)
        session.stop()
    }

    @Test fun copiesThatWouldntStartAreRememberedForAWhile() {
        val copies = FailedCopies(context)
        copies.remember(mapOf("http://a/1" to CopyFailure.GONE, "http://a/2" to CopyFailure.SILENT))
        assertTrue(copies.has("http://a/1"))
        assertTrue(copies.has("http://a/2"))
        assertFalse(copies.has("http://a/3"))
        copies.forget("http://a/1")
        assertFalse(copies.has("http://a/1"))
    }
}
