package app.tvplayer.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.tvplayer.core.live.LineupChannel
import app.tvplayer.data.ChannelsRepository
import app.tvplayer.data.FavouriteOrder
import app.tvplayer.ui.components.AppButton
import app.tvplayer.ui.components.FocusSurface
import app.tvplayer.ui.components.Label
import app.tvplayer.ui.components.Logo
import app.tvplayer.ui.theme.AppTheme
import app.tvplayer.ui.theme.AppType

/**
 * Settings › TV guide › Arrange favourites: the favourite channels in the order they show in the
 * guide's Favourites, the player's channel list and Home. OK picks a channel up, Up and Down move it,
 * OK puts it down (and saves).
 */
@Composable
fun FavouritesPane(channels: ChannelsRepository) {
    val colors = AppTheme.colors
    val keys by channels.favouriteKeys.collectAsStateWithLifecycle(initialValue = emptySet())
    val saved by FavouriteOrder.order.collectAsStateWithLifecycle()
    val lineup by produceState<app.tvplayer.core.live.Lineup?>(initialValue = null) { value = channels.lineup() }
    // The list being arranged; rebuilt when favourites change (or the order is reset elsewhere).
    var list by remember { mutableStateOf<List<LineupChannel>>(emptyList()) }
    var moving by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(lineup, keys, saved) {
        val all = lineup ?: return@LaunchedEffect
        if (moving == null) list = FavouriteOrder.sort(all.channels.filter { it.key in keys })
    }

    // Back while moving one puts it down where it is.
    androidx.activity.compose.BackHandler(enabled = moving != null) {
        moving = null
        FavouriteOrder.save(list.map { it.key })
    }
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Label(text = "Arrange favourites", style = AppType.titleLarge, modifier = Modifier.padding(top = 14.dp))
        Label(
            text = if (list.isEmpty()) {
                "No favourites yet. Hold OK on a channel's programme in the TV guide to make it a favourite."
            } else {
                "The order your favourites show in the TV guide, the channel list and Home. OK on a channel picks it up, " +
                    "Up and Down move it, OK puts it down."
            },
            style = AppType.body,
            color = colors.textDim,
            maxLines = 3,
        )
        if (list.size > 1) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AppButton("Sort A to Z") { FavouriteOrder.save(list.sortedBy { it.name.lowercase() }.map { it.key }) }
                if (saved.isNotEmpty()) AppButton("Back to channel order") { FavouriteOrder.reset() }
            }
        }
        list.forEachIndexed { index, channel ->
            key(channel.key) {
                val lifted = moving == channel.key
                val bring = remember { BringIntoViewRequester() }
                LaunchedEffect(index, lifted) { if (lifted) runCatching { bring.bringIntoView() } }
                FocusSurface(
                    onClick = {
                        if (lifted) {
                            moving = null
                            FavouriteOrder.save(list.map { it.key })
                        } else {
                            moving = channel.key
                        }
                    },
                    container = if (lifted) colors.accent.copy(alpha = 0.35f) else null,
                    modifier = Modifier
                        .width(520.dp)
                        .height(44.dp)
                        .bringIntoViewRequester(bring)
                        .onPreviewKeyEvent { event ->
                            if (!lifted || event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                            val step = when (event.key) {
                                Key.DirectionUp -> -1
                                Key.DirectionDown -> 1
                                Key.DirectionLeft, Key.DirectionRight -> return@onPreviewKeyEvent true
                                else -> return@onPreviewKeyEvent false
                            }
                            val to = index + step
                            if (to in list.indices) {
                                list = list.toMutableList().also { it.add(to, it.removeAt(index)) }
                            }
                            true
                        },
                ) { focused ->
                    Row(
                        modifier = Modifier.align(Alignment.CenterStart).padding(horizontal = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Label(text = "${index + 1}", style = AppType.label, color = colors.textDim, modifier = Modifier.width(28.dp))
                        Logo(url = channel.logo, modifier = Modifier.size(width = 36.dp, height = 24.dp))
                        Label(text = channel.name, style = AppType.title, maxLines = 1, modifier = Modifier.weight(1f))
                        Label(
                            text = when {
                                lifted -> "▲ ▼ move · OK to put down"
                                focused -> "OK to move"
                                else -> ""
                            },
                            style = AppType.label,
                            color = if (lifted) colors.text else colors.textFaint,
                        )
                    }
                }
            }
        }
    }
}
