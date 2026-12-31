package app.tvplayer.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.tvplayer.ui.theme.AppTheme
import app.tvplayer.ui.theme.AppType

/*
 * Skyfall's design system: every button, choice, tab and pop-up is one of these, so they all look and
 * behave the same.
 *
 * The one highlight: whatever the remote is on fills with the theme colour, gets a white ring and grows
 * slightly. Chosen: a lighter fill (and a tick on settings choices). Main action: always in the theme
 * colour.
 */

/** Sizes shared by every screen. */
object Dimens {
    /** Buttons. */
    val control = 38.dp

    /** Choice chips and tabs. */
    val chip = 34.dp

    /** The big buttons of the Movie Night Quiz. */
    val big = 52.dp

    /** Gaps between buttons in a row. */
    val gap = 10.dp

    /** Cards, tiles and list rows. */
    val cardCorner = 10.dp

    /** Pop-ups and panels. */
    val panelCorner = 16.dp

    /** Left and right margin of a screen's content. */
    val screenSide = 48.dp
}

/** Buttons, chips and tabs are pill shaped. */
val Pill = RoundedCornerShape(50)

enum class ButtonStyle {
    /** The main action on a screen or pop-up ("Play", "Update now"): always in the theme colour. */
    PRIMARY,

    /** Everything else. */
    SECONDARY,

    /** Small actions that shouldn't be chosen by accident ("Remove", "Quit quiz"): no fill until highlighted. */
    QUIET,
}

/** A button with words. */
@Composable
fun AppButton(
    text: String,
    modifier: Modifier = Modifier,
    style: ButtonStyle = ButtonStyle.SECONDARY,
    height: Dp = Dimens.control,
    onClick: () -> Unit,
) {
    val colors = AppTheme.colors
    FocusSurface(
        onClick = onClick,
        modifier = modifier.height(height),
        shape = Pill,
        container = when (style) {
            // Only a tint until it's highlighted, so the solid colour always means "this one's highlighted"
            // (a solid main button looked highlighted beside the one that really was).
            ButtonStyle.PRIMARY -> colors.accent.copy(alpha = 0.28f)
            ButtonStyle.SECONDARY -> colors.glass
            ButtonStyle.QUIET -> Color.Transparent
        },
        focusedContainer = colors.accent,
        outlined = style == ButtonStyle.SECONDARY,
    ) { focused ->
        Label(
            text = text,
            style = AppType.button,
            color = when {
                focused -> colors.onAccent
                style == ButtonStyle.QUIET -> colors.textDim
                else -> colors.text
            },
            modifier = Modifier.align(Alignment.Center).padding(horizontal = if (height >= Dimens.big) 26.dp else 20.dp),
        )
    }
}

/** One choice of a setting ("Every day", "Smooth resizing"). Chosen: lighter, with a tick. */
@Composable
fun ChoiceChip(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val colors = AppTheme.colors
    FocusSurface(
        onClick = onClick,
        modifier = modifier.height(Dimens.chip),
        shape = Pill,
        container = if (selected) colors.glassStrong else colors.glass,
        focusedContainer = colors.accent,
        outlined = selected,
    ) { focused ->
        Row(
            modifier = Modifier.align(Alignment.Center).padding(horizontal = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val ink = when {
                focused -> colors.onAccent
                selected -> colors.text
                else -> colors.textDim
            }
            if (selected) Label(text = "✓", style = AppType.chip, color = ink)
            Label(text = label, style = AppType.chip, color = ink)
        }
    }
}

/** A tab that filters what's shown ("All sport", "Football", "Today"). Chosen: lighter. */
@Composable
fun TabChip(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val colors = AppTheme.colors
    FocusSurface(
        onClick = onClick,
        modifier = modifier.height(Dimens.chip),
        shape = Pill,
        container = if (selected) colors.glassStrong else Color.Transparent,
        focusedContainer = colors.accent,
        outlined = false,
    ) { focused ->
        Label(
            text = label,
            style = AppType.chip,
            color = when {
                focused -> colors.onAccent
                selected -> colors.text
                else -> colors.textDim
            },
            modifier = Modifier.align(Alignment.Center).padding(horizontal = 14.dp),
        )
    }
}

/** The big heading at the top of a screen. */
@Composable
fun PageTitle(text: String, modifier: Modifier = Modifier) {
    Label(text = text, style = AppType.pageTitle, modifier = modifier)
}

/** A button on a pop-up. */
data class DialogButton(val text: String, val primary: Boolean = false, val onClick: () -> Unit)

/**
 * Every pop-up: a small overline, a heading, its own content, then its buttons in a row. The first
 * button is highlighted when it opens.
 */
@Composable
fun AppDialog(
    title: String,
    buttons: List<DialogButton>,
    onDismiss: () -> Unit,
    overline: String? = null,
    width: Dp = 560.dp,
    /** What's highlighted when it opens, if not the first button. */
    start: FocusRequester? = null,
    content: @Composable ColumnScope.() -> Unit = {},
) {
    val colors = AppTheme.colors
    val first = remember { FocusRequester() }
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .width(width)
                // Frosted glass, mostly solid: it sits over busy screens and must stay readable.
                .glass(colors.groundMid, RoundedCornerShape(Dimens.panelCorner), solid = 0.9f)
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            overline?.let { Label(text = it, style = AppType.label, color = colors.accent) }
            Label(text = title, style = AppType.headline, maxLines = 2)
            content()
            Row(modifier = Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(Dimens.gap)) {
                buttons.forEachIndexed { index, button ->
                    AppButton(
                        text = button.text,
                        style = if (button.primary) ButtonStyle.PRIMARY else ButtonStyle.SECONDARY,
                        modifier = if (index == 0) Modifier.focusRequester(first) else Modifier,
                        onClick = button.onClick,
                    )
                }
            }
        }
        LaunchedEffect(Unit) {
            withFrameNanos { }
            val begun = start != null && runCatching { start.requestFocus() }.getOrDefault(false)
            if (!begun) runCatching { first.requestFocus() }
        }
    }
}

/** What an empty screen or list says, and a button that does something about it. */
@Composable
fun EmptyState(
    text: String,
    modifier: Modifier = Modifier,
    action: String? = null,
    actionModifier: Modifier = Modifier,
    onAction: (() -> Unit)? = null,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(Dimens.gap)) {
        Label(text = text, style = AppType.body, color = AppTheme.colors.textDim, maxLines = 3)
        if (action != null && onAction != null) AppButton(text = action, modifier = actionModifier, onClick = onAction)
    }
}
