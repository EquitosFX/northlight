package app.tvplayer.ui

import app.tvplayer.ui.components.KeyTrace
import android.content.Context
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.tvplayer.ui.components.FrameWatch
import app.tvplayer.ui.components.Timing
import kotlinx.coroutines.delay

/**
 * The speed test in Settings › Updates and diagnostics: Skyfall drives itself along a fixed route (the TV
 * guide, Films, Series and three channels) and writes down how long each step took and how smoothly
 * it moved, so one box can be compared before and after a change. The last two results are kept.
 */
class SpeedTest(context: Context) {
    private val prefs = context.getSharedPreferences("speed_test", Context.MODE_PRIVATE)

    var running by mutableStateOf(false)
        private set

    /** What it's doing now ("TV guide: moving down the channels"). */
    var step by mutableStateOf("")
        private set

    /** The latest result, then the one before it: a line per finding, the first line saying when. */
    var latest by mutableStateOf(prefs.getString("latest", null))
        private set
    var previous by mutableStateOf(prefs.getString("previous", null))
        private set

    private val lines = mutableListOf<String>()

    fun begin() {
        KeyTrace.active = true
        running = true
        lines.clear()
        lines += "Run " + java.text.SimpleDateFormat("EEE d MMM HH:mm", java.util.Locale.UK).format(java.util.Date())
    }

    fun doing(what: String) {
        step = what
    }

    fun found(line: String) {
        lines += line
        Timing.note("Speed test", line)
    }

    fun end(stopped: String? = null) {
        if (stopped != null) lines += "Stopped: $stopped"
        val text = lines.joinToString("\n")
        prefs.edit().putString("previous", latest).putString("latest", text).apply()
        previous = latest
        latest = text
        running = false
        KeyTrace.active = false
        step = ""
    }

    companion object {
        /** Presses a remote key on Skyfall's own screen, held for [holdMillis] (repeats every 50 ms, as a remote sends). */
        suspend fun press(view: View, code: Int, holdMillis: Long = 0) {
            val down = SystemClock.uptimeMillis()
            fun send(event: KeyEvent) {
                val timed = event.action == KeyEvent.ACTION_DOWN
                if (timed) KeyTrace.begin()
                view.dispatchKeyEvent(event)
                if (timed) KeyTrace.end()
            }
            send(KeyEvent(down, down, KeyEvent.ACTION_DOWN, code, 0))
            var repeat = 1
            while (SystemClock.uptimeMillis() - down < holdMillis) {
                delay(50)
                val now = SystemClock.uptimeMillis()
                send(KeyEvent(down, now, KeyEvent.ACTION_DOWN, code, repeat++))
            }
            val up = SystemClock.uptimeMillis()
            send(KeyEvent(down, up, KeyEvent.ACTION_UP, code, 0))
        }

        /** Waits until [name] has been timed since [since] (uptime); its time in ms, or null after [timeoutMillis]. */
        suspend fun waitForTiming(name: String, since: Long, timeoutMillis: Long = 20_000): Long? {
            val until = SystemClock.uptimeMillis() + timeoutMillis
            while (SystemClock.uptimeMillis() < until) {
                val at = Timing.stamps[name]
                if (at != null && at >= since) return Timing.latest[name]
                delay(100)
            }
            return null
        }

        /** Starts counting [watch]'s frames afresh. */
        fun reset(watch: FrameWatch) {
            watch.frames = 0
            watch.late = 0
            watch.worst = 0
            watch.clearSplit()
            KeyTrace.reset()
        }

        /** "3% of frames late, worst 48 ms" for what [watch] has counted since [reset]. */
        fun smoothness(watch: FrameWatch): String =
            if (watch.frames < 10) "too few frames to judge" else "${watch.late * 100 / watch.frames}% of frames late, worst ${watch.worst} ms" +
                (watch.split()?.let { "; $it" } ?: "") + (KeyTrace.summary()?.let { "; $it" } ?: "")

        /** "12% late, graphics chip 14 ms a frame": for comparing the same movement with parts left out. */
        fun lateAndChip(watch: FrameWatch): String =
            if (watch.frames < 10) "too few frames" else "${watch.late * 100 / watch.frames}% late" + (watch.chipPerFrame()?.let { ", $it" } ?: "")

        /** "Box: Chromecast HD, Android 14, 1920 x 1080 at 60 Hz, 2 GB": what the results were measured on. */
        fun box(view: View): String {
            val display = view.display
            val metrics = android.util.DisplayMetrics().also { display?.getRealMetrics(it) }
            val manager = view.context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
            val memory = android.app.ActivityManager.MemoryInfo().also(manager::getMemoryInfo)
            val gb = "%.1f".format(java.util.Locale.UK, memory.totalMem / 1_073_741_824.0)
            return "Box: ${android.os.Build.MODEL}, Android ${android.os.Build.VERSION.RELEASE}, " +
                "${metrics.widthPixels} x ${metrics.heightPixels} at ${display?.refreshRate?.toInt() ?: "?"} Hz, $gb GB"
        }
    }
}
