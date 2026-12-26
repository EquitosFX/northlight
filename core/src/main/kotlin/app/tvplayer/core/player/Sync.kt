package app.tvplayer.core.player

import java.util.TreeMap

/** Moving sound or subtitles against the picture: how far each press goes, and how the result is said. */
object Sync {
    /** One press moves the sound this far: finer than anyone can see, so it can be made exact. */
    const val SOUND_STEP_MS = 10

    /** One press moves the subtitles this far: about one frame of a film. */
    const val SUBTITLE_STEP_MS = 50

    /** How far one press goes, or one repeat of a held button ([repeat] counts them): faster the longer it's held. */
    fun step(base: Int, repeat: Int): Int = when {
        repeat < 10 -> base
        repeat < 30 -> base * 2
        else -> base * 5
    }

    /** "30 ms later", "in step". */
    fun sound(ms: Int): String = when {
        ms == 0 -> "In step with the picture"
        ms > 0 -> "$ms ms later"
        else -> "${-ms} ms earlier"
    }

    /** "1.25 seconds later". */
    fun subtitles(ms: Int): String {
        if (ms == 0) return "As they come"
        val hundredths = kotlin.math.abs(ms) / 10
        val seconds = "${hundredths / 100}.${(hundredths % 100).toString().padStart(2, '0')}"
        return "$seconds seconds " + if (ms > 0) "later" else "earlier"
    }
}

/**
 * What was shown when, for the last little while. Subtitles moved later have to go back to what was there a
 * moment ago (or to nothing), and the player only ever looks forward: this remembers it for them.
 */
class Moments<T>(private val keep: Int = 80) {
    private val shown = TreeMap<Long, T>()

    /** The latest moment anything changed, or null if nothing's been shown. */
    val latest: Long? get() = shown.lastEntry()?.key

    fun add(at: Long, what: T) {
        shown[at] = what
        while (shown.size > keep) shown.pollFirstEntry()
    }

    /** What was showing at [time]; null if that's before anything remembered. */
    fun at(time: Long): T? = shown.floorEntry(time)?.value

    fun clear() = shown.clear()
}
