package app.tvplayer.ui.vod

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import app.tvplayer.core.tmdb.TmdbResult
import app.tvplayer.core.vod.TitleFix
import app.tvplayer.core.vod.VodVersions
import app.tvplayer.data.MetadataRepository
import app.tvplayer.data.TitleFixes
import app.tvplayer.data.db.VodRow
import app.tvplayer.ui.components.AppDialog
import app.tvplayer.ui.components.ChoiceChip
import app.tvplayer.ui.components.DialogButton
import app.tvplayer.ui.components.Label
import app.tvplayer.ui.components.TvTextField
import app.tvplayer.ui.components.attempt
import app.tvplayer.ui.theme.AppTheme
import app.tvplayer.ui.theme.AppType
import kotlinx.coroutines.launch

private enum class WrongStep { ASK, COPY, FILM, DONE }

/**
 * "Wrong film?" on a film's page. Shows the provider's own name for what plays (so it's plain whose mistake it
 * is), and says which film it really is: that copy then leaves this film and joins the right one, for good.
 */
@Composable
internal fun WrongFilmDialog(
    title: String,
    /** The TMDB title shown now, if it's known. */
    current: Long?,
    versions: List<VodRow>,
    chosen: VodRow,
    fixes: TitleFixes,
    metadata: MetadataRepository,
    /** The film's right; its picture or description isn't. */
    onWrongDetails: () -> Unit,
    /** A copy has been given another name: [VodRow] as it was and as it is, and whether to open it. */
    onMoved: (VodRow, VodRow, Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = AppTheme.colors
    val scope = rememberCoroutineScope()
    val first = remember { FocusRequester() }
    var step by remember { mutableStateOf(WrongStep.ASK) }
    var copy by remember { mutableStateOf(chosen) }
    var typing by remember { mutableStateOf("") }
    var asked by remember { mutableStateOf("") }
    var moved by remember { mutableStateOf<VodRow?>(null) }
    var saving by remember { mutableStateOf(false) }
    fun providers(row: VodRow) = fixes.providersName(row) ?: row.name
    val options by produceState<List<TmdbResult>?>(initialValue = null, step == WrongStep.FILM, asked) {
        value = null
        if (step != WrongStep.FILM) return@produceState
        val name = asked.ifBlank { copy.name }
        value = TitleFix.likeliest(metadata.candidates(name, copy.kind, 20), VodVersions.title(name)).filter { it.id != current }.take(5)
    }
    // Focus starts on the first choice of each step, once it's there.
    val ready = step != WrongStep.FILM || options != null
    LaunchedEffect(step, ready, asked) {
        if (!ready || step == WrongStep.DONE) return@LaunchedEffect
        withFrameNanos { }
        withFrameNanos { }
        runCatching { first.requestFocus() }
    }

    fun move(name: String?, tmdbId: Long? = null) {
        if (saving) return
        saving = true
        scope.launch {
            val now = attempt { fixes.set(copy, name) }.getOrNull()
            if (now != null) attempt {
                val found = if (tmdbId != null) metadata.choose(now.name, now.kind, tmdbId) else metadata.lookup(now.name, now.kind)
                val foundTitle = found?.title
                if (found != null && foundTitle != null) {
                    metadata.playedAs(foundTitle, found)
                    fixes.picture(now, foundTitle, found.poster)
                }
            }
            saving = false
            if (now == null) return@launch
            moved = now
            step = WrongStep.DONE
        }
    }

    val done = moved
    if (step == WrongStep.DONE && done != null) {
        val shown = VodVersions.shown(done.name)
        val called = shown.title + (shown.year?.let { " ($it)" } ?: "")
        val left = versions.any { it.id != done.id }
        // (Leaving this pop-up any way at all has the page read again: a copy has gone from it.)
        AppDialog(
            title = "Now listed as $called",
            overline = "PUT RIGHT",
            buttons = listOfNotNull(
                DialogButton("Open $called".take(40), primary = true) { onMoved(copy, done, true) },
                if (left) DialogButton("Stay on this film") { onMoved(copy, done, false) } else null,
            ),
            onDismiss = { onMoved(copy, done, !left) },
        ) {
            Label(
                text = "It stays that way when your playlist refreshes, and on your other boxes if you sync them. \"Wrong film?\" on its page puts it back.",
                style = AppType.body, color = colors.textDim, maxLines = 3,
            )
        }
        return
    }

    androidx.compose.runtime.key(step) {
        AppDialog(
            title = when (step) {
                WrongStep.COPY -> "Which copy is wrong?"
                WrongStep.FILM -> "Which film is it really?"
                else -> "What's wrong with $title?"
            },
            overline = when (step) {
                WrongStep.COPY -> "YOUR PROVIDER'S NAME FOR EACH"
                WrongStep.FILM -> "IT'LL BE LISTED UNDER THE FILM YOU CHOOSE"
                else -> "WRONG FILM?"
            },
            buttons = listOf(
                if (step == WrongStep.ASK) DialogButton("Close", onClick = onDismiss)
                else DialogButton("Back") { step = if (step == WrongStep.FILM && versions.size > 1) WrongStep.COPY else WrongStep.ASK },
            ),
            onDismiss = {
                when {
                    step == WrongStep.ASK -> onDismiss()
                    step == WrongStep.FILM && versions.size > 1 -> step = WrongStep.COPY
                    else -> step = WrongStep.ASK
                }
            },
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                when (step) {
                    WrongStep.ASK -> {
                        val corrected = fixes.providersName(chosen)
                        Label(text = "Your provider calls this copy:", style = AppType.caption, color = colors.textDim)
                        Label(text = providers(chosen), style = AppType.body, maxLines = 2)
                        Label(
                            text = if (corrected != null) "You've said it's really ${VodVersions.title(chosen.name)}."
                            else "If that's the wrong name for what plays, the mistake is your provider's. You can put it right here.",
                            style = AppType.caption, color = colors.textDim, maxLines = 2,
                        )
                        ChoiceChip("It plays a different film", selected = false, modifier = Modifier.fillMaxWidth().focusRequester(first)) {
                            step = if (versions.size > 1) WrongStep.COPY else WrongStep.FILM
                        }
                        ChoiceChip("The picture or description is wrong", selected = false, modifier = Modifier.fillMaxWidth(), onClick = onWrongDetails)
                        if (corrected != null) {
                            ChoiceChip("Go back to your provider's name", selected = false, modifier = Modifier.fillMaxWidth()) {
                                copy = chosen
                                move(null)
                            }
                        }
                    }
                    WrongStep.COPY -> versions.take(8).forEachIndexed { index, version ->
                        ChoiceChip(
                            label = providers(version) + if (version.id == chosen.id) "  ·  plays now" else "",
                            selected = version.id == chosen.id,
                            modifier = Modifier.fillMaxWidth().then(
                                if (version.id == chosen.id || (index == 0 && versions.take(8).none { it.id == chosen.id })) Modifier.focusRequester(first) else Modifier,
                            ),
                        ) {
                            copy = version
                            step = WrongStep.FILM
                        }
                    }
                    else -> {
                        val list = options
                        when {
                            list == null -> Label(text = "Looking on TMDB…", style = AppType.body)
                            list.isEmpty() -> Label(
                                text = "TMDB has no other film by that name (or there's no TMDB key). Type the film's name below.",
                                style = AppType.body, color = colors.textDim, maxLines = 2,
                            )
                            else -> list.forEachIndexed { index, option ->
                                ChoiceChip(
                                    label = option.title + (option.year?.let { " ($it)" } ?: ""),
                                    selected = false,
                                    modifier = Modifier.fillMaxWidth().then(if (index == 0) Modifier.focusRequester(first) else Modifier),
                                ) { move(TitleFix.named(providers(copy), option.title, option.year), option.id) }
                            }
                        }
                        if (list != null && asked.isNotBlank()) {
                            val typed = VodVersions.shown(asked)
                            ChoiceChip(
                                label = "Just call it \"${asked.trim()}\"",
                                selected = false,
                                modifier = Modifier.fillMaxWidth().then(if (list.isEmpty()) Modifier.focusRequester(first) else Modifier),
                            ) { move(TitleFix.named(providers(copy), typed.title, typed.year)) }
                        }
                        TvTextField(
                            value = typing,
                            onValueChange = { typing = it },
                            label = "Not there? Type its name",
                            placeholder = "Film's name",
                            modifier = if (list != null && list.isEmpty() && asked.isBlank()) Modifier.focusRequester(first) else Modifier,
                            onDone = { asked = typing.trim() },
                        )
                    }
                }
            }
        }
    }
}
