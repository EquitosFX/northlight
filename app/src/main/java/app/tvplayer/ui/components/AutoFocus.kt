package app.tvplayer.ui.components

import androidx.compose.foundation.focusGroup
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * Whether a screen may move focus into itself when it opens. False while the viewer is moving
 * through the side menu, so previewing a section doesn't pull focus away from the menu.
 * It is a function so it is read at the moment the screen asks, not when it was drawn.
 */
val LocalAutoFocus = staticCompositionLocalOf<() -> Boolean> { { true } }

/**
 * Keeps focus inside the content while one view replaces another (a poster opening its film page,
 * Back from a film page). Without it, focus would fall onto the side menu when the focused item
 * disappears. Call it just before changing what's shown; the new view then takes focus as normal.
 */
val LocalHoldFocus = staticCompositionLocalOf<() -> Unit> { {} }

/** Where focus lands when the viewer moves from the side menu into the open screen. */
class EntryFocus {
    var target: FocusRequester? = null

    /**
     * The target if it's on screen, otherwise the default. A starting point that has scrolled out of
     * view (a category far down a long list) has nothing to land on, and handing it to the focus
     * system would crash the app.
     */
    fun usableTarget(): FocusRequester {
        val t = target ?: return FocusRequester.Default
        // captureFocus() only succeeds on the focused item, so on anything else it changes nothing;
        // but it throws when the requester isn't attached to anything on screen.
        val attached = runCatching { if (t.captureFocus()) t.freeFocus() }.isSuccess
        return if (attached) t else FocusRequester.Default
    }
}

val LocalEntryFocus = staticCompositionLocalOf { EntryFocus() }

/**
 * Marks [requester] as the open screen's starting point: Right or OK from the side menu lands here,
 * rather than on whatever happens to be nearest. Call it next to the `focusRequester` it names, so
 * it is withdrawn when that item leaves the screen.
 */
@Composable
fun EntryPoint(requester: FocusRequester) {
    val entry = LocalEntryFocus.current
    DisposableEffect(entry, requester) {
        entry.target = requester
        onDispose { if (entry.target === requester) entry.target = null }
    }
}

/** Marks [requester] as where focus lands when it moves into the group that uses [into] (see [entersAt]). */
@Composable
fun EntryPoint(requester: FocusRequester, into: EntryFocus) {
    DisposableEffect(into, requester) {
        into.target = requester
        onDispose { if (into.target === requester) into.target = null }
    }
}

/**
 * Makes this a group that focus enters at [entry]'s item (when it's on screen) rather than at whatever
 * is physically nearest: the side menu lands on the open section, a category list on the chosen category.
 */
@OptIn(ExperimentalComposeUiApi::class)
fun Modifier.entersAt(entry: EntryFocus, unless: (androidx.compose.ui.focus.FocusDirection) -> Boolean = { false }): Modifier =
    focusProperties { enter = { direction -> if (unless(direction)) FocusRequester.Cancel else entry.usableTarget() } }.focusGroup()

internal fun androidx.compose.ui.focus.FocusDirection.isUpOrDown(): Boolean =
    this == androidx.compose.ui.focus.FocusDirection.Up || this == androidx.compose.ui.focus.FocusDirection.Down
