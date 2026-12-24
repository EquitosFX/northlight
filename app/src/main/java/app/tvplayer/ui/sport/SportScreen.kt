package app.tvplayer.ui.sport

import app.tvplayer.ui.components.PageTitle
import app.tvplayer.ui.components.TabChip
import app.tvplayer.ui.components.MeasureOpen
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.tvplayer.core.live.LineupChannel
import app.tvplayer.core.sport.SportKind
import app.tvplayer.data.ChannelsRepository
import app.tvplayer.data.SportEvent
import app.tvplayer.ui.components.EntryPoint
import app.tvplayer.ui.components.FocusSurface
import app.tvplayer.ui.components.Label
import app.tvplayer.ui.components.LocalAutoFocus
import app.tvplayer.ui.components.Logo
import app.tvplayer.ui.components.clockTime
import app.tvplayer.ui.theme.AppTheme
import app.tvplayer.ui.theme.AppType
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Sport: what's on now and coming up in the next few days, found in the TV guide, with the channels
 * showing each event. OK on something live watches it; on something to come, sets a reminder.
 */
@Composable
fun SportScreen(
    channels: ChannelsRepository,
    reminders: Set<String>,
    onWatch: (LineupChannel) -> Unit,
    onRemind: (SportEvent, LineupChannel) -> Unit,
    /** Live scores (ESPN), for matches on now. */
    scores: app.tvplayer.data.ScoresRepository? = null,
    /** Channels the channel check found not working: left off the Sport tab (they stay in the guide). */
    dead: Set<String> = emptySet(),
    /** From an empty Sport tab: off to Settings › Playlists, where a TV guide comes from. */
    onPlaylists: (() -> Unit)? = null,
) {
    val colors = AppTheme.colors
    val found by produceState(initialValue = channels.cachedSport()) { value = channels.sport() }
    val events = remember(found, dead) {
        found?.mapNotNull { event ->
            val working = event.channels.filter { it.key !in dead }
            if (working.isEmpty()) null else event.copy(channels = working)
        }
    }
    val hiddenChannels = remember(found, dead) { found.orEmpty().flatMap { e -> e.channels.map { it.key } }.toSet().count { it in dead } }
    // The live score of each match on now, read every half minute while any is on. Only for programmes on
    // now whose match started while they're on: never a replay or catch-up.
    var live by remember { mutableStateOf<Map<String, app.tvplayer.core.sport.LiveScore>>(emptyMap()) }
    LaunchedEffect(events, scores) {
        val repo = scores ?: return@LaunchedEffect
        val all = events ?: return@LaunchedEffect
        while (true) {
            val time = System.currentTimeMillis()
            val onNow = all.filter { time in it.start until it.stop }
            val kinds = onNow.map { it.kind }.toSet().intersect(app.tvplayer.core.sport.LiveScores.feeds.keys)
            if (kinds.isEmpty()) break
            val found = runCatching { repo.scores(kinds) }.getOrDefault(emptyList())
            live = onNow.mapNotNull { e ->
                app.tvplayer.core.sport.LiveScores.forProgramme(e.title, e.start, e.stop, found)
                    ?.takeIf { it.state != app.tvplayer.core.sport.LiveScore.State.BEFORE }
                    ?.let { e.title + e.start to it }
            }.toMap()
            kotlinx.coroutines.delay(30_000)
        }
    }
    MeasureOpen(name = "Sport", ready = events != null)
    var filter by remember { mutableStateOf<SportKind?>(null) }
    val first = remember { FocusRequester() }
    EntryPoint(first)
    val autoFocus = LocalAutoFocus.current
    LaunchedEffect(events != null) {
        withFrameNanos { }
        if (autoFocus()) runCatching { first.requestFocus() }
    }
    val list = events
    val now = System.currentTimeMillis()
    val kinds = list.orEmpty().map { it.kind }.distinct().sortedBy { it.ordinal }
    val shown = list.orEmpty().filter { filter == null || it.kind == filter }
    val zone = ZoneId.systemDefault()
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    fun section(e: SportEvent): String {
        if (now in e.start until e.stop) return "On now"
        val day = Instant.ofEpochMilli(e.start).atZone(zone).toLocalDate()
        return when (day) {
            today -> "Later today"
            today.plusDays(1) -> "Tomorrow"
            else -> day.format(DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.UK))
        }
    }
    val sections = shown.groupBy(::section)

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 48.dp, end = 24.dp, top = 22.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item { PageTitle("Sport") }
        item {
            Label(
                text = "Live and upcoming sport from your TV guide. OK on something live to watch it, or on something to come to set a reminder." +
                    if (hiddenChannels > 0) {
                        " $hiddenChannels channel${if (hiddenChannels == 1) "" else "s"} the channel check found not working " +
                            "${if (hiddenChannels == 1) "is" else "are"} left out (still in the TV guide)."
                    } else {
                        ""
                    },
                style = AppType.body,
                color = colors.textDim,
                maxLines = 3,
            )
        }
        if (list == null) {
            item { Label(text = "Looking through the guide…", style = AppType.title, color = colors.textDim) }
            return@LazyColumn
        }
        if (list.isEmpty()) {
            item {
                app.tvplayer.ui.components.EmptyState(
                    text = "No sport found in the guide for the next few days. Sport shows up here once your playlists have a TV guide.",
                    action = "Check my playlists",
                    onAction = onPlaylists,
                    actionModifier = Modifier.focusRequester(first),
                )
            }
            return@LazyColumn
        }
        // Filter by sport.
        item {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(vertical = 4.dp, horizontal = 2.dp)) {
                item {
                    TabChip("All sport", filter == null, Modifier.focusRequester(first)) { filter = null }
                }
                items(kinds) { kind ->
                    TabChip(kind.label, filter == kind) { filter = kind }
                }
            }
        }
        sections.forEach { (title, sectionEvents) ->
            item(key = "h$title") {
                Label(text = title, style = AppType.headline, modifier = Modifier.padding(top = 8.dp))
            }
            item(key = "r$title") {
                val rowState = androidx.compose.foundation.lazy.rememberLazyListState()
                val carousel = app.tvplayer.ui.components.rememberCarousel()
                LazyRow(
                    state = rowState,
                    modifier = Modifier.carousel(carousel, rowState),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    contentPadding = PaddingValues(vertical = 6.dp, horizontal = 2.dp),
                ) {
                    itemsIndexed(sectionEvents, key = { _, e -> e.title + e.start }) { index, event ->
                        val reminded = event.channels.any { "${it.key}|${event.start}" in reminders }
                        EventCard(
                            event = event,
                            modifier = Modifier.carouselTile(carousel, index),
                            now = now,
                            reminded = reminded,
                            score = live[event.title + event.start],
                            onClick = {
                                val channel = event.channels.first()
                                if (now >= event.start) onWatch(channel) else onRemind(event, channel)
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EventCard(
    event: SportEvent,
    now: Long,
    reminded: Boolean,
    score: app.tvplayer.core.sport.LiveScore? = null,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val colors = AppTheme.colors
    val onNow = now in event.start until event.stop
    FocusSurface(
        onClick = onClick,
        modifier = modifier.width(300.dp).height(138.dp),
        shape = RoundedCornerShape(12.dp),
        container = colors.card,
        focusScale = 1.04f,
    ) { focused ->
        // A coloured edge for the sport.
        Box(Modifier.align(Alignment.CenterStart).width(5.dp).fillMaxSize().background(kindColour(event.kind)))
        Column(
            modifier = Modifier.fillMaxSize().padding(start = 18.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Label(text = event.kind.label.uppercase(), style = AppType.caption.copy(letterSpacing = 1.sp), color = kindColour(event.kind))
                if (onNow && event.live) Label(text = "LIVE", style = AppType.caption.copy(letterSpacing = 1.sp), color = colors.live)
                if (reminded) Label(text = "REMINDER SET", style = AppType.caption.copy(letterSpacing = 1.sp), color = colors.accent)
            }
            Label(text = event.title, style = AppType.titleLarge, maxLines = 2)
            if (score != null) {
                // The live score between the teams' crests: "[crest] HAR 2–1 KES [crest] · 63'", or "· FT" once it's over.
                val scoreStyle = AppType.title.copy(fontSize = 15.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                val scoreColour = if (score.state == app.tvplayer.core.sport.LiveScore.State.PLAYING) colors.live else colors.text
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    score.home.logo?.let { Logo(url = it, modifier = Modifier.size(20.dp)) }
                    Label(text = score.line, style = scoreStyle, color = scoreColour, maxLines = 1)
                    score.away.logo?.let { Logo(url = it, modifier = Modifier.size(20.dp)) }
                    score.detail?.let { Label(text = "· $it", style = scoreStyle, color = scoreColour, maxLines = 1) }
                }
            } else {
                Label(
                    text = if (onNow) "Until ${clockTime(event.stop)}" else "${clockTime(event.start)}–${clockTime(event.stop)}",
                    style = AppType.label,
                    color = if (onNow) colors.accent else colors.textDim,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                val channel = event.channels.first()
                Logo(url = channel.logo, modifier = Modifier.size(width = 30.dp, height = 20.dp))
                Label(
                    text = channel.name + if (event.channels.size > 1) "  +${event.channels.size - 1} more" else "",
                    style = AppType.label,
                    color = colors.textDim,
                    maxLines = 1,
                )
            }
            if (focused) {
                Label(
                    text = when {
                        onNow -> "OK to watch"
                        reminded -> "OK to cancel the reminder"
                        else -> "OK to set a reminder"
                    },
                    style = AppType.caption,
                    color = colors.accent,
                )
            }
        }
    }
}

private fun kindColour(kind: SportKind): Color = when (kind) {
    SportKind.FOOTBALL -> Color(0xFF3DDC84)
    SportKind.RUGBY -> Color(0xFFE8A33D)
    SportKind.CRICKET -> Color(0xFFF2E3B3)
    SportKind.MOTORSPORT -> Color(0xFFFF5A5F)
    SportKind.GOLF -> Color(0xFF8BD17C)
    SportKind.TENNIS -> Color(0xFFD7F34B)
    SportKind.FIGHTING -> Color(0xFFFF7A45)
    SportKind.DARTS -> Color(0xFFFF4D8D)
    SportKind.SNOOKER -> Color(0xFF2EC4B6)
    SportKind.AMERICAN_FOOTBALL -> Color(0xFFB07CFF)
    SportKind.BASKETBALL -> Color(0xFFFF9F1C)
    SportKind.ICE_HOCKEY -> Color(0xFF9AD1FF)
    SportKind.BASEBALL -> Color(0xFFFFFFFF)
    SportKind.RACING -> Color(0xFFC49A6C)
    SportKind.CYCLING -> Color(0xFFFFD23F)
    SportKind.OTHER -> Color(0xFF00BEEB)
}
