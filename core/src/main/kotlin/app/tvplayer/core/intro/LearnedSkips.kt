package app.tvplayer.core.intro

/**
 * What Skyfall learns from the viewer's own skipping, for series no database knows: skipping forward
 * early in an episode (pressing Right through the titles) marks that stretch as the intro for the
 * series' other episodes; choosing the next episode before the end marks how long its credits run.
 */
object LearnedSkips {
    /** An intro skipped by hand counts if it starts in the first few minutes and is a sensible length. */
    const val INTRO_STARTS_BEFORE_MS = 6 * 60_000L
    const val INTRO_SHORTEST_MS = 15_000L
    const val INTRO_LONGEST_MS = 3 * 60_000L
    /** "Next episode" chosen with this much left counts as skipping the credits. */
    const val CREDITS_SHORTEST_MS = 15_000L
    const val CREDITS_LONGEST_MS = 6 * 60_000L

    /** A hand-skipped stretch worth remembering as the intro, or null. */
    fun introFrom(fromMs: Long, toMs: Long): Segment? {
        val length = toMs - fromMs
        if (fromMs < 0 || fromMs > INTRO_STARTS_BEFORE_MS) return null
        if (length < INTRO_SHORTEST_MS || length > INTRO_LONGEST_MS) return null
        // Up to the first few seconds counts as "from the start".
        return Segment(if (fromMs < 5_000) null else fromMs, toMs)
    }

    /** How long the credits run, from next episode being chosen with [remainingMs] left; null if not credits. */
    fun creditsFrom(remainingMs: Long, durationMs: Long): Long? {
        if (durationMs < 10 * 60_000L) return null
        return remainingMs.takeIf { it in CREDITS_SHORTEST_MS..CREDITS_LONGEST_MS }
    }

    /** The usual of the last few (the middle one), so one odd skip doesn't decide it. */
    fun usual(values: List<Long>): Long? = values.sorted().getOrNull(values.size / 2)

    fun encode(segment: Segment): String = "${segment.startMs ?: ""}-${segment.endMs ?: ""}"

    fun decode(text: String): Segment? {
        val parts = text.split('-')
        if (parts.size != 2) return null
        val start = parts[0].toLongOrNull()
        val end = parts[1].toLongOrNull() ?: return null
        return Segment(start, end)
    }
}
