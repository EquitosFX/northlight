package app.tvplayer.ui.vod

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import app.tvplayer.ui.components.carousel
import app.tvplayer.ui.components.carouselTile
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.tvplayer.data.MetadataRepository
import app.tvplayer.data.db.ChannelEntity
import app.tvplayer.data.db.VodRow
import app.tvplayer.ui.components.Label
import app.tvplayer.ui.components.attempt
import app.tvplayer.ui.theme.AppType

/**
 * "Films like …" / "Series like …": TMDB's suggestions for this title that are in the playlists, as a
 * row of posters along the bottom of its page. Nothing shows without a TMDB key or matches.
 */
@Composable
internal fun LikeThisRow(
    row: VodRow,
    title: String,
    metadata: MetadataRepository,
    onOpen: (VodRow) -> Unit,
    modifier: Modifier = Modifier,
    startPadding: Int = 0,
) {
    val like by produceState(initialValue = emptyList<VodRow>(), row.id) {
        value = attempt { metadata.like(row) }.getOrDefault(emptyList())
    }
    if (like.isEmpty()) return
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Label(
            text = (if (row.kind == ChannelEntity.KIND_SERIES) "Series like " else "Films like ") + title,
            style = AppType.title,
            modifier = Modifier.padding(start = startPadding.dp),
        )
        val rowState = androidx.compose.foundation.lazy.rememberLazyListState()
        val carousel = app.tvplayer.ui.components.rememberCarousel()
        LazyRow(
            state = rowState,
            modifier = Modifier.carousel(carousel, rowState),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            contentPadding = PaddingValues(start = startPadding.dp, end = 48.dp, top = 4.dp, bottom = 8.dp),
        ) {
            itemsIndexed(like, key = { _, it -> it.id }) { index, other ->
                PosterCard(row = other, onClick = { onOpen(other) }, modifier = Modifier.width(150.dp).carouselTile(carousel, index))
            }
        }
    }
}
