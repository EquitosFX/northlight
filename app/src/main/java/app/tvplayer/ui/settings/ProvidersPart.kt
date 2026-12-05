package app.tvplayer.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.tvplayer.data.PlaylistRepository
import app.tvplayer.data.SettingsRepository
import app.tvplayer.ui.components.ChoiceChip
import app.tvplayer.ui.components.Label
import app.tvplayer.ui.theme.AppTheme
import app.tvplayer.ui.theme.AppType
import kotlinx.coroutines.launch

/**
 * With more than one playlist: whether the same live channel from different providers shows as one
 * channel (with every provider's copies, the usual) or separately.
 */
@Composable
fun ProvidersPart(settings: SettingsRepository, playlists: PlaylistRepository) {
    val colors = AppTheme.colors
    val scope = rememberCoroutineScope()
    val all by playlists.playlists.collectAsStateWithLifecycle(initialValue = emptyList())
    val linked by settings.linkProviders.collectAsStateWithLifecycle(initialValue = true)
    if (all.size < 2) return
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
        Label(text = "Channels from more than one provider", style = AppType.titleLarge)
        Label(
            text = "Joined: a channel both providers have (BBC One, say) shows once, with every provider's copies under " +
                "Stream in the controls; if one provider's stream fails, the other's is tried. Separate: each provider's " +
                "channels are listed on their own. Films, series and search always show everything together.",
            style = AppType.body,
            color = colors.textDim,
            maxLines = 5,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ChoiceChip(label = "Joined", selected = linked) { scope.launch { settings.setLinkProviders(true) } }
            ChoiceChip(label = "Separate", selected = !linked) { scope.launch { settings.setLinkProviders(false) } }
        }
    }
}
