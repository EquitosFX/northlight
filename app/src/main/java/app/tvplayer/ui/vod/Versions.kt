package app.tvplayer.ui.vod

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import app.tvplayer.core.vod.VodVersions
import app.tvplayer.data.db.VodRow
import app.tvplayer.ui.components.AppDialog
import app.tvplayer.ui.components.ChoiceChip
import app.tvplayer.ui.components.DialogButton
import app.tvplayer.ui.components.Names

/** "4K · EN", "Standard" when nothing's marked; with the provider when [versions] come from more than one. */
internal fun versionLabel(row: VodRow, versions: List<VodRow>): String {
    val claimed = VodVersions.label(row.name).ifEmpty { "Standard" }
    // A version whose name claims more than it turned out to be when played ("4K", really 1080p).
    val seen = app.tvplayer.data.SeenQuality.heightOf(row.url)
    val label = if (app.tvplayer.core.vod.RealQuality.notAsClaimed(VodVersions.quality(row.name), seen)) {
        "$claimed (really ${app.tvplayer.core.vod.RealQuality.label(seen ?: 0)})"
    } else {
        claimed
    }
    val provider = if (versions.map { it.playlistId }.distinct().size > 1) Names.providers[row.playlistId] else null
    return listOfNotNull(label, provider).joinToString(" · ")
}

/** Every version of a title to choose from, best first; the one chosen is ticked. */
@Composable
internal fun VersionPicker(versions: List<VodRow>, chosen: VodRow, onChoose: (VodRow) -> Unit, onDismiss: () -> Unit) {
    val first = remember { FocusRequester() }
    AppDialog(
        title = "Versions",
        overline = "CHOOSE WHICH TO PLAY",
        buttons = listOf(DialogButton("Close", onClick = onDismiss)),
        onDismiss = onDismiss,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            versions.forEachIndexed { index, version ->
                ChoiceChip(
                    label = versionLabel(version, versions) + if (index == 0) "  (plays first)" else "",
                    selected = version.id == chosen.id,
                    modifier = Modifier.fillMaxWidth().then(if (version.id == chosen.id) Modifier.focusRequester(first) else Modifier),
                ) { onChoose(version) }
            }
        }
    }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        withFrameNanos { }
        runCatching { first.requestFocus() }
    }
}
