package app.tvplayer.ui.vod

import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.Modifier
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import app.tvplayer.data.MetadataRepository
import app.tvplayer.data.db.MetadataEntity

/** The YouTube id of a title's trailer, once TMDB has been asked (null while unknown or if none). */
@Composable
internal fun rememberTrailer(metadata: MetadataRepository, info: MetadataEntity?, isSeries: Boolean): String? {
    val trailer by produceState<String?>(initialValue = null, info?.tmdbId) {
        value = info?.tmdbId?.let { metadata.trailer(it, isSeries) }
    }
    return trailer
}

/**
 * Plays a trailer inside Skyfall (set by the app's main screen): the YouTube id, and what to do once it
 * closes (put focus back on the Trailer button). Without it, [openTrailer].
 */
/**
 * Puts focus back on [button] after a trailer. Focus comes back into the page from outside it, which
 * would normally land on the page's first button, so for this one move the page is entered at [button].
 */
internal fun refocus(entry: app.tvplayer.ui.components.EntryFocus, button: androidx.compose.ui.focus.FocusRequester) {
    val before = entry.target
    entry.target = button
    runCatching { button.requestFocus() }
    entry.target = before
}

internal val LocalPlayTrailer = androidx.compose.runtime.staticCompositionLocalOf<((String, () -> Unit) -> Unit)?> { null }

/**
 * Plays a trailer in the YouTube app, for trailers YouTube won't play inside Skyfall. On a TV, the
 * YouTube app is asked for the video by its address (its TV version opens on its home page, not the
 * video, when asked the older way); then the older way; then a browser. Returns false if none is there.
 */
internal fun openTrailer(context: Context, youtubeId: String): Boolean {
    val watch = Uri.parse("https://www.youtube.com/watch?v=$youtubeId")
    val tries = listOf(
        Intent(Intent.ACTION_VIEW, watch).setPackage("com.google.android.youtube.tv"),
        Intent(Intent.ACTION_VIEW, watch).setPackage("com.google.android.youtube"),
        Intent(Intent.ACTION_VIEW, Uri.parse("vnd.youtube:$youtubeId")),
        Intent(Intent.ACTION_VIEW, watch),
    )
    for (intent in tries) {
        try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return true
        } catch (e: ActivityNotFoundException) {
            // Next way.
        } catch (e: SecurityException) {
            // Next way.
        }
    }
    return false
}

/**
 * The ratings on a film or series page, as matching chips: TMDB's, then IMDb, Rotten Tomatoes and
 * Metacritic when an OMDb key is saved.
 */
@Composable
internal fun RatingChips(tmdb: Double?, more: app.tvplayer.core.extras.Ratings?, modifier: Modifier = Modifier) {
    val chips = listOfNotNull(
        tmdb?.let { app.tvplayer.ui.components.tmdbRating(it) },
        more?.imdb?.let { "IMDb $it" },
        more?.rottenTomatoes?.let { "Rotten Tomatoes $it" },
        more?.metacritic?.let { "Metacritic $it" },
    )
    if (chips.isEmpty()) return
    val colors = app.tvplayer.ui.theme.AppTheme.colors
    Row(modifier = modifier, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (chip in chips) {
            app.tvplayer.ui.components.Label(
                text = chip,
                style = app.tvplayer.ui.theme.AppType.chip,
                color = colors.text,
                modifier = Modifier
                    .background(colors.glassStrong, app.tvplayer.ui.components.Pill)
                    .padding(horizontal = 12.dp, vertical = 5.dp),
            )
        }
    }
}
