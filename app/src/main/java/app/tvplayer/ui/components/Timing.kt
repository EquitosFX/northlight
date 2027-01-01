package app.tvplayer.ui.components

import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

/**
 * How long screens take to open, measured on this box: from the screen starting to build until its
 * content is drawn. Shown in Settings › TV guide › Check channels, and written to the system log (tag
 * "SkyfallTiming") for the automatic speed check.
 */
object Timing {
    /** The most recent time for each screen this session, in milliseconds, with the first time too. */
    val latest = mutableStateMapOf<String, Long>()

    /** When the main screen was created (uptime), for the start-up time. */
    @Volatile var activityCreatedAt = 0L
    val first = mutableStateMapOf<String, Long>()

    // The steps of starting up (uptime): Skyfall's own code first running, that done, and its first screen built.
    @Volatile var codeAt = 0L
    @Volatile var codeDoneAt = 0L
    @Volatile var builtAt = 0L

    /** "1240 ms: 180 ms to Skyfall's first code, 60 ms getting ready, …", once it has opened. */
    @Volatile var startSteps: String? = null

    /** The first screen has just been built, in [view]: noted once it's on the TV. */
    fun firstScreen(view: android.view.View) {
        if (builtAt != 0L) return
        builtAt = SystemClock.uptimeMillis()
        if (android.os.Build.VERSION.SDK_INT < 29) return
        val process = android.os.Process.getStartUptimeMillis()
        runCatching {
            view.viewTreeObserver.registerFrameCommitCallback {
                val shown = SystemClock.uptimeMillis()
                // (Started earlier for something else, a reminder say: counted from the screen being opened.)
                val early = activityCreatedAt - process > 3_000
                val from = if (early) activityCreatedAt else process
                val steps = "${shown - from} ms: " + (if (early) "" else "${codeAt - process} before Skyfall's own code, ${codeDoneAt - codeAt} getting ready, ${activityCreatedAt - codeDoneAt} to its screen, ") +
                    "${builtAt - activityCreatedAt} building it, ${shown - builtAt} drawing it"
                startSteps = steps
                note("Starting up", steps)
            }
        }
    }

    /** When each was last timed (uptime), so the speed test can wait for a fresh time. */
    val stamps = java.util.concurrent.ConcurrentHashMap<String, Long>()

    fun record(name: String, millis: Long) {
        Log.i("SkyfallTiming", "$name $millis ms")
        stamps[name] = SystemClock.uptimeMillis()
        if (name !in first) first[name] = millis
        latest[name] = millis
    }

    /** Other findings for the Speed report, as a line of text each (how smoothly the guide moves, and so on). */
    val notes = mutableStateMapOf<String, String>()

    fun note(name: String, text: String) {
        Log.i("SkyfallTiming", "$name: $text")
        notes[name] = text
    }
}

/**
 * Times the frames drawn while something is being moved (a key pressed in the last half second), and
 * notes how many came late: a late frame is a moment the screen visibly stuck.
 */
class FrameWatch(private val name: String) {
    internal val poked = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
    @Volatile internal var lastPoke = 0L
    internal var frames = 0L
    internal var late = 0L
    internal var worst = 0L

    /** Something moved: watch the frames for the next half second. */
    fun poke() {
        lastPoke = SystemClock.uptimeMillis()
        pokes++
        poked.trySend(Unit)
    }

    /** How many times it's been poked, so the watching stops a set number of frames after the last one. */
    @Volatile internal var pokes = 0L

    // Where the time went in frames that missed the screen's refresh, from Android's own frame
    // measurements (nanoseconds, added up): waiting for Skyfall to be free, Skyfall's own work (keys,
    // animation, laying out, drawing), handing the frame to the graphics chip, and the chip itself.
    internal var slow = 0L
    internal var waitNs = 0L
    internal var appNs = 0L
    internal var handNs = 0L
    internal var syncNs = 0L
    internal var commandNs = 0L
    internal var chipNs = 0L
    internal var chipKnown = false

    // Every frame, not just slow ones: how long the graphics chip (or, on boxes that don't report it,
    // the handing over) took on average, to compare the speed test's with-and-without runs.
    internal var allFrames = 0L
    internal var allChipNs = 0L

    /** "graphics chip 14 ms a frame" (or "handing over 9 ms a frame" where the chip isn't reported). */
    fun chipPerFrame(): String? = synchronized(this) {
        if (allFrames == 0L) return null
        (if (chipKnown) "graphics chip " else "handing over ") + "${allChipNs / allFrames / 1_000_000} ms a frame"
    }

    /** "slow frames spent 3 ms waiting, 14 ms on Skyfall's work, 6 ms handing over, 11 ms in the graphics chip". */
    fun split(): String? = synchronized(this) {
        if (slow == 0L) return null
        fun ms(ns: Long) = "${ns / slow / 1_000_000} ms"
        "slow frames spent ${ms(waitNs)} waiting, ${ms(appNs)} on Skyfall's work, ${ms(handNs)} handing over " +
            "(${ms(syncNs)} getting ready, ${ms(commandNs)} giving orders, ${ms(handNs - syncNs - commandNs)} waiting for the screen)" +
            if (chipKnown) ", ${ms(chipNs)} in the graphics chip" else ""
    }

    internal fun clearSplit() = synchronized(this) {
        slow = 0; waitNs = 0; appNs = 0; handNs = 0; syncNs = 0; commandNs = 0; chipNs = 0; allFrames = 0; allChipNs = 0
    }

    internal fun report() {
        if (frames < 30) return
        Timing.note(name, "${late * 100 / frames}% of frames late, worst ${worst} ms (${frames} frames)")
    }
}

/** Watches the frames for [watch] while this is on screen. */
@Composable
fun WatchFrames(watch: FrameWatch) {
    val view = androidx.compose.ui.platform.LocalView.current
    LaunchedEffect(watch) {
        while (true) {
            watch.poked.receive()
            // A frame is late when it takes half as long again as the screen's refresh (50 or 60 times a second).
            val hz = (view.display?.refreshRate ?: 60f).coerceIn(20f, 144f)
            val lateAfter = (1000f / hz * 1.5f).toLong()
            val window = view.context.findWindow()
            val splitter = FrameSplitter(watch, (1_000_000_000f / hz).toLong())
            runCatching { window?.addOnFrameMetricsAvailableListener(splitter, FrameSplitter.handler) }
            try {
            var previous = withFrameNanos { it }
            var seen = watch.pokes
            var framesSince = 0
            // Half a second after the last key, counted in frames too (about 40 at 60 a second), so the
            // watching always ends even where the clock stands still (the automatic walkthrough).
            while (SystemClock.uptimeMillis() - watch.lastPoke < 500 && framesSince < 40) {
                if (watch.pokes != seen) {
                    seen = watch.pokes
                    framesSince = 0
                }
                framesSince++
                val time = withFrameNanos { it }
                val millis = (time - previous) / 1_000_000
                previous = time
                watch.frames++
                if (millis > lateAfter) watch.late++
                if (millis > watch.worst) watch.worst = millis
            }
            } finally {
                runCatching { window?.removeOnFrameMetricsAvailableListener(splitter) }
            }
            watch.report()
        }
    }
}

/** Records how long [name] took to show its content, once [ready] is true (once per time the screen opens). */
@Composable
fun MeasureOpen(name: String, ready: Boolean) {
    val start = remember { SystemClock.uptimeMillis() }
    val done = remember { booleanArrayOf(false) }
    LaunchedEffect(ready) {
        if (!ready || done[0]) return@LaunchedEffect
        // Once the frame with the content has been drawn.
        withFrameNanos { }
        done[0] = true
        Timing.record(name, SystemClock.uptimeMillis() - start)
    }
}

private fun android.content.Context.findWindow(): android.view.Window? {
    var context: android.content.Context? = this
    while (context is android.content.ContextWrapper) {
        if (context is android.app.Activity) return context.window
        context = context.baseContext
    }
    return null
}

/** Adds up Android's measurements of each frame that missed the refresh, into [watch]. */
private class FrameSplitter(private val watch: FrameWatch, private val budgetNs: Long) : android.view.Window.OnFrameMetricsAvailableListener {
    override fun onFrameMetricsAvailable(window: android.view.Window, metrics: android.view.FrameMetrics, dropped: Int) {
        if (metrics.getMetric(android.view.FrameMetrics.FIRST_DRAW_FRAME) == 1L) return
        fun m(id: Int) = metrics.getMetric(id)
        val gpu = if (android.os.Build.VERSION.SDK_INT >= 31) m(android.view.FrameMetrics.GPU_DURATION) else -1L
        synchronized(watch) {
            watch.allFrames++
            watch.allChipNs += if (gpu >= 0) gpu else m(android.view.FrameMetrics.SYNC_DURATION) +
                m(android.view.FrameMetrics.COMMAND_ISSUE_DURATION) + m(android.view.FrameMetrics.SWAP_BUFFERS_DURATION)
            if (gpu >= 0) watch.chipKnown = true
        }
        if (metrics.getMetric(android.view.FrameMetrics.TOTAL_DURATION) <= budgetNs) return
        val app = m(android.view.FrameMetrics.INPUT_HANDLING_DURATION) + m(android.view.FrameMetrics.ANIMATION_DURATION) +
            m(android.view.FrameMetrics.LAYOUT_MEASURE_DURATION) + m(android.view.FrameMetrics.DRAW_DURATION)
        val hand = m(android.view.FrameMetrics.SYNC_DURATION) + m(android.view.FrameMetrics.COMMAND_ISSUE_DURATION) +
            m(android.view.FrameMetrics.SWAP_BUFFERS_DURATION)
        val chip = if (android.os.Build.VERSION.SDK_INT >= 31) m(android.view.FrameMetrics.GPU_DURATION) else -1L
        synchronized(watch) {
            watch.slow++
            watch.waitNs += m(android.view.FrameMetrics.UNKNOWN_DELAY_DURATION)
            watch.appNs += app
            watch.handNs += hand
            watch.syncNs += m(android.view.FrameMetrics.SYNC_DURATION)
            watch.commandNs += m(android.view.FrameMetrics.COMMAND_ISSUE_DURATION)
            if (chip >= 0) {
                watch.chipNs += chip
                watch.chipKnown = true
            }
        }
    }

    companion object {
        /** Android delivers the measurements on this thread, away from the screen's own. */
        val handler: android.os.Handler by lazy {
            android.os.Handler(android.os.HandlerThread("frame-split").apply { start() }.looper)
        }
    }
}

/**
 * While the speed test presses keys: how long Skyfall takes to handle each one, split into finding
 * where the highlight goes next and everything that happens once it has moved. (The speed test
 * presses keys from outside a frame, so this time shows up as "waiting" in the frame split.)
 */
object KeyTrace {
    @Volatile var active = false
    private var started = 0L
    private var rootAt = 0L
    private var focusAt = 0L
    private var count = 0
    private var total = 0L
    private var longest = 0L
    private var moves = 0
    private var finding = 0L
    private var after = 0L

    fun reset() {
        count = 0; total = 0; longest = 0; moves = 0; finding = 0; after = 0
    }

    fun begin() {
        if (!active) return
        started = System.nanoTime()
        rootAt = 0
        focusAt = 0
    }

    /** The key reached Skyfall's own screen. */
    fun reachedScreen() {
        if (active && started != 0L && rootAt == 0L) rootAt = System.nanoTime()
    }

    /** The highlight landed on something new. */
    fun focusMoved() {
        if (active && started != 0L && focusAt == 0L) focusAt = System.nanoTime()
    }

    fun end() {
        if (!active || started == 0L) return
        val now = System.nanoTime()
        val took = now - started
        count++
        total += took
        if (took > longest) longest = took
        if (rootAt != 0L && focusAt >= rootAt) {
            moves++
            finding += focusAt - rootAt
            after += now - focusAt
        }
        started = 0
    }

    /** "each key took 18 ms to handle (longest 40 ms): 12 ms finding the next item, 5 ms once it moved". */
    fun summary(): String? {
        if (count == 0) return null
        val each = "each key took ${total / count / 1_000_000} ms to handle (longest ${longest / 1_000_000} ms)"
        return if (moves == 0) each else "$each: ${finding / moves / 1_000_000} ms finding the next item, ${after / moves / 1_000_000} ms once it moved"
    }
}

/**
 * For the speed test only: one part of the Films screen left out for a few seconds, to measure how
 * much of the graphics chip's work each part costs. Null the rest of the time (everything shown).
 */
object GpuProbe {
    enum class Part(val label: String) {
        BACKDROP("without the backdrop picture"),
        POSTER_PICTURES("without poster pictures"),
        BACKGROUND("with a plain background"),
        GROW("without the highlight growing"),
        ONE_PICTURE("posters drawn one by one"),
    }

    var hide by androidx.compose.runtime.mutableStateOf<Part?>(null)
}
