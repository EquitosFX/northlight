package app.tvplayer.core.player

import org.junit.Assert.assertTrue
import org.junit.Test

class ProblemsTest {
    @Test fun saysWhyInPlainWords() {
        assertTrue(Problems.explain(Trouble.HTTP, 403).headline.contains("refused"))
        assertTrue(Problems.explain(Trouble.HTTP, 458).headline.contains("Too many devices"))
        assertTrue(Problems.explain(Trouble.HTTP, 404, catchup = true).headline.contains("catch-up"))
        assertTrue(Problems.explain(Trouble.HTTP, 503).headline.contains("server"))
        assertTrue(Problems.explain(Trouble.NETWORK).headline.contains("Couldn't reach"))
        assertTrue(Problems.explain(Trouble.NO_PICTURE, film = true).headline.startsWith("This title"))
        assertTrue(Problems.explain(Trouble.HTTP, null).headline.contains("wouldn't send"))
    }
}
