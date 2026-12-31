package app.tvplayer.ui.vod

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import kotlinx.coroutines.launch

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
        start = first,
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
}

/**
 * "Wrong details?" on a film's or series' page: the TMDB titles it could be (several share a name), to
 * pick the right one. Its pictures, description, episode names and runtimes come from that one after.
 */
@Composable
internal fun TitleMatchPicker(
    name: String,
    kind: String,
    current: Long?,
    metadata: app.tvplayer.data.MetadataRepository,
    onChosen: (app.tvplayer.data.db.MetadataEntity?) -> Unit,
    onDismiss: () -> Unit,
) {
    val first = remember { FocusRequester() }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val options by androidx.compose.runtime.produceState<List<app.tvplayer.core.tmdb.TmdbResult>?>(initialValue = null, name) {
        value = metadata.candidates(name, kind)
    }
    AppDialog(
        title = "Which is it?",
        overline = "WRONG DETAILS? CHOOSE THE RIGHT TITLE",
        buttons = listOf(DialogButton("Close", onClick = onDismiss)),
        onDismiss = onDismiss,
        start = first,
    ) {
        // (In the pop-up itself: it's put together after the page behind it, and so are its choices.)
        LaunchedEffect(options) {
            if (options.isNullOrEmpty()) return@LaunchedEffect
            withFrameNanos { }
            withFrameNanos { }
            runCatching { first.requestFocus() }
        }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val list = options
            when {
                list == null -> app.tvplayer.ui.components.Label(text = "Looking on TMDB…", style = app.tvplayer.ui.theme.AppType.body)
                list.isEmpty() -> app.tvplayer.ui.components.Label(text = "TMDB has nothing by that name (or there's no TMDB key).", style = app.tvplayer.ui.theme.AppType.body)
                else -> list.forEachIndexed { index, option ->
                    val label = option.title + (option.year?.let { " ($it)" } ?: "") +
                        (if (option.votes > 0) "  ·  rated by ${option.votes}" else "") +
                        (if (option.id == current) "  ·  shown now" else "")
                    ChoiceChip(
                        label = label,
                        selected = option.id == current,
                        modifier = Modifier.fillMaxWidth().then(if (index == 0) Modifier.focusRequester(first) else Modifier),
                    ) {
                        scope.launch { onChosen(metadata.choose(name, kind, option.id)) }
                    }
                }
            }
        }
    }
}
