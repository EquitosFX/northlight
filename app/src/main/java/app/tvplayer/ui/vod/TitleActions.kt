package app.tvplayer.ui.vod

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import app.tvplayer.core.mylist.WatchItem
import app.tvplayer.data.MyListRepository
import app.tvplayer.data.db.ChannelEntity
import app.tvplayer.data.db.VodRow
import app.tvplayer.ui.components.AppDialog
import app.tvplayer.ui.components.DialogButton
import app.tvplayer.ui.components.Label
import app.tvplayer.ui.components.LocalWatched
import app.tvplayer.ui.components.Names
import app.tvplayer.ui.theme.AppTheme
import app.tvplayer.ui.theme.AppType

/** My list, for the quick actions on a film or series (holding OK on its poster). */
val LocalMyList = compositionLocalOf<MyListRepository?> { null }

/**
 * Holding OK on a film's or series' poster: add it to My list (or take it off) and, for a film, mark it
 * watched or not, without opening its page.
 */
@Composable
fun TitleActionsDialog(row: VodRow, onDismiss: () -> Unit) {
    val colors = AppTheme.colors
    val myList = LocalMyList.current
    val watched = LocalWatched.current
    val series = row.kind == ChannelEntity.KIND_SERIES
    val item = WatchItem(if (series) "series" else "movie", row.name, row.logo, row.url, System.currentTimeMillis())
    val list = myList?.watchlist?.collectAsState()?.value.orEmpty()
    val onList = list.any { it.key == item.key }
    val seen = !series && row.url in watched
    AppDialog(
        title = Names.title(row.name),
        overline = if (series) "SERIES" else "FILM",
        buttons = listOfNotNull(
            myList?.let {
                DialogButton(if (onList) "Remove from My list" else "Add to My list", onClick = {
                    it.toggleWatch(item)
                    onDismiss()
                })
            },
            if (series) null else DialogButton(if (seen) "Mark as not watched" else "Mark as watched", onClick = {
                watched.mark(row.url, !seen)
                onDismiss()
            }),
            DialogButton("Cancel", onClick = onDismiss),
        ),
        onDismiss = onDismiss,
    ) {
        Label(
            text = Names.shown(row.name).tagLine.ifEmpty { if (series) "A series" else "A film" },
            style = AppType.body,
            color = colors.textDim,
        )
    }
}
