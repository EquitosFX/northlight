package app.tvplayer.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf

/** Whether the highlight is in the side menu (or on the small picture above it) rather than in the open screen. */
val LocalOnMenu = staticCompositionLocalOf<() -> Boolean> { { false } }

/**
 * Back for a page inside a section, such as a film's: only while the highlight is in the page. On the menu,
 * Back is the menu's own (it goes Home), whatever page happens to be showing beside it.
 * (A piece of its own, so the highlight going to the menu and back works out only this again, not the page.)
 */
@Composable
fun PageBack(enabled: Boolean = true, onBack: () -> Unit) {
    val onMenu = LocalOnMenu.current
    BackHandler(enabled = enabled && !onMenu(), onBack = onBack)
}
