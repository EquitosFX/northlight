package app.tvplayer.core.tmdb

import app.tvplayer.core.tmdb.FavouriteGenre.Pick
import app.tvplayer.core.tmdb.FavouriteGenre.Seen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FavouriteGenreTest {
    @Test fun theFavouriteOfTheKindWatchedMost() {
        // Series lead here, though the one genre watched most is a film's.
        val seen = listOf(
            Seen(false, listOf("Thriller"), 100.0),
            Seen(true, listOf("Comedy"), 70.0),
            Seen(true, listOf("Crime", "Drama"), 80.0),
        )
        assertEquals(Pick("Crime", true, 80), FavouriteGenre.of(seen))
        assertEquals(Pick("Thriller", false, 53), FavouriteGenre.of(seen.take(2)))
    }

    @Test fun aGenreTmdbHasNoNumberForIsPassedOver() {
        assertEquals(Pick("Family", false, 10751), FavouriteGenre.of(listOf(Seen(false, listOf("Kids"), 90.0), Seen(false, listOf("Family"), 20.0))))
        assertNull(FavouriteGenre.of(listOf(Seen(false, listOf("Kids"), 90.0))))
        assertNull(FavouriteGenre.of(emptyList()))
    }
}
