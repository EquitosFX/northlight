package app.tvplayer.ui.mylist

import app.tvplayer.ui.components.Dimens
import app.tvplayer.ui.components.ButtonStyle
import app.tvplayer.ui.components.AppButton
import app.tvplayer.ui.components.PageTitle
import app.tvplayer.ui.components.LocalNewEpisodes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import app.tvplayer.ui.components.carousel
import app.tvplayer.ui.components.carouselTile
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.tvplayer.core.home.TilePick
import app.tvplayer.core.home.TileRow
import app.tvplayer.core.mylist.Reminder
import app.tvplayer.core.mylist.WatchItem
import app.tvplayer.data.MyListRepository
import app.tvplayer.data.db.VodRow
import app.tvplayer.ui.components.EntryPoint
import app.tvplayer.ui.components.FocusSurface
import app.tvplayer.ui.components.Label
import app.tvplayer.ui.components.Logo
import app.tvplayer.ui.components.clockTime
import app.tvplayer.ui.theme.AppTheme
import app.tvplayer.ui.home.KeepPlace
import app.tvplayer.ui.home.TilePlaces
import app.tvplayer.ui.home.rememberComingBack
import app.tvplayer.ui.home.tileOf
import app.tvplayer.ui.theme.AppType
import app.tvplayer.ui.vod.PosterCard
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private const val SAVED_ROW = "saved"
private const val REMINDERS_ROW = "reminders"

/** My list: films and series saved for later, and the programmes with reminders set. */
@Composable
fun MyListScreen(
    myList: MyListRepository,
    onOpenTitle: (WatchItem) -> Unit,
    onWatchChannel: (String) -> Unit,
    /** From an empty list: off to Films to find something. */
    onBrowse: (() -> Unit)? = null,
    /** Where it had got to, for coming back to. */
    places: TilePlaces = remember { TilePlaces() },
) {
    val colors = AppTheme.colors
    val watchlist by myList.watchlist.collectAsStateWithLifecycle()
    val newEpisodes = LocalNewEpisodes.current.keys
    val reminders by myList.reminders.collectAsStateWithLifecycle()
    val back = rememberComingBack(places)
    val first = remember { FocusRequester() }
    EntryPoint(first)
    val now = System.currentTimeMillis()
    val upcoming = reminders.filter { it.stop > now }
    KeepPlace(
        places,
        rows = remember(watchlist, upcoming) { listOf(TileRow(SAVED_ROW, watchlist.map { it.key }), TileRow(REMINDERS_ROW, upcoming.map { it.id })) },
        back = back,
        top = first,
        // (Counting the headings: the saved titles are the page's third item, the reminders follow the fourth.)
        itemAt = { if (it.rowAt == 0) 2 else 4 + it.tileAt },
        slides = { it.rowAt == 0 },
    )

    LazyColumn(
        state = places.list,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 48.dp, end = 32.dp, top = 22.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            PageTitle("My list")
        }
        item {
            Label(text = "Saved films and series", style = AppType.headline, modifier = Modifier.padding(top = 6.dp))
        }
        item {
            if (watchlist.isEmpty()) {
                app.tvplayer.ui.components.EmptyState(
                    text = "Nothing saved yet. On a film or series page, choose “+ My list”.",
                    action = "Browse films",
                    onAction = onBrowse,
                    actionModifier = Modifier.then(if (upcoming.isEmpty()) Modifier.focusRequester(first) else Modifier),
                )
            } else {
                val rowState = places.row(SAVED_ROW)
                val carousel = places.carousel(SAVED_ROW)
                LazyRow(state = rowState, modifier = Modifier.carousel(carousel, rowState), horizontalArrangement = Arrangement.spacedBy(14.dp), contentPadding = PaddingValues(vertical = 6.dp, horizontal = 2.dp)) {
                    itemsIndexed(watchlist, key = { _, w -> w.key }) { index, item ->
                        val pick = TilePick(SAVED_ROW, item.key, rowAt = 0, tileAt = index)
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            PosterCard(
                                row = VodRow(0, 0, item.kind, item.name, "", item.poster, item.url, null, null, null),
                                onClick = {
                                    places.open(pick)
                                    onOpenTitle(item)
                                },
                                modifier = Modifier.width(118.dp).tileOf(places, pick).carouselTile(carousel, index).then(if (index == 0) Modifier.focusRequester(first) else Modifier),
                                newEpisodes = item.key in newEpisodes,
                            )
                            Label(text = if (item.kind == "series") "Series" else "Film", style = AppType.caption, color = colors.textFaint)
                        }
                    }
                }
            }
        }
        item {
            Label(text = "Reminders", style = AppType.headline, modifier = Modifier.padding(top = 14.dp))
        }
        if (upcoming.isEmpty()) {
            item {
                Label(
                    text = "No reminders. In the TV guide or Sport, OK on a programme still to come sets one.",
                    style = AppType.body,
                    color = colors.textDim,
                )
            }
        }
        itemsIndexed(upcoming, key = { _, r -> r.id }) { index, reminder ->
            ReminderRow(
                place = Modifier.tileOf(places, TilePick(REMINDERS_ROW, reminder.id, rowAt = 1, tileAt = index)).carouselTile(places.carousel(REMINDERS_ROW), index),
                reminder = reminder,
                now = now,
                modifier = if (watchlist.isEmpty() && reminder == upcoming.first()) Modifier.focusRequester(first) else Modifier,
                onWatch = { onWatchChannel(reminder.channelKey) },
                onRemove = { myList.removeReminder(reminder.id) },
            )
        }
    }
}

@Composable
private fun ReminderRow(reminder: Reminder, now: Long, place: Modifier, modifier: Modifier, onWatch: () -> Unit, onRemove: () -> Unit) {
    val colors = AppTheme.colors
    val onNow = now in reminder.start until reminder.stop
    Row(modifier = place, horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        FocusSurface(
            onClick = { if (onNow) onWatch() },
            modifier = modifier.width(620.dp).height(62.dp),
            shape = RoundedCornerShape(Dimens.cardCorner),
            focusScale = 1.02f,
        ) { focused ->
            Row(
                modifier = Modifier.align(Alignment.CenterStart).padding(horizontal = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.width(110.dp)) {
                    Label(text = dayText(reminder.start, now), style = AppType.label, color = if (onNow) colors.accent else colors.textDim)
                    Label(text = "${clockTime(reminder.start)}–${clockTime(reminder.stop)}", style = AppType.title)
                }
                Logo(url = reminder.channelLogo, modifier = Modifier.size(width = 44.dp, height = 30.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Label(text = reminder.title, style = AppType.titleLarge, maxLines = 1)
                    Label(
                        text = reminder.channelName + if (onNow && focused) "  ·  On now · OK to watch" else "",
                        style = AppType.label,
                        color = if (onNow) colors.accent else colors.textDim,
                        maxLines = 1,
                    )
                }
            }
        }
        AppButton(text = "Remove", style = ButtonStyle.QUIET, onClick = onRemove)
    }
}

private fun dayText(at: Long, now: Long): String {
    val zone = ZoneId.systemDefault()
    val day = Instant.ofEpochMilli(at).atZone(zone).toLocalDate()
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    return when (day) {
        today -> if (now >= at) "On now" else "Today"
        today.plusDays(1) -> "Tomorrow"
        else -> day.format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.UK))
    }
}
