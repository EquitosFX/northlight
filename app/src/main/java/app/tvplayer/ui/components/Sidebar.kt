package app.tvplayer.ui.components

import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.Key
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.Row
import app.tvplayer.R
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import app.tvplayer.ui.theme.AppTheme
import app.tvplayer.ui.theme.AppType
import kotlinx.coroutines.delay

/** Width of the side panel when open, and how much of it stays showing when tucked away. */
val SidebarWidth = 248.dp
val SidebarPeek = 18.dp

/** Where the live picture sits inside the side panel. */
val SidebarPictureTop = 62.dp
val SidebarPictureSide = 20.dp
val SidebarPictureWidth = 208.dp
val SidebarPictureHeight = 117.dp

/** The sections in the side menu, top to bottom. */
val SidebarSections = listOf(
    Dest.HOME, Dest.GUIDE, Dest.RECENTS, Dest.FILMS, Dest.SERIES, Dest.DOCUMENTARIES, Dest.SPORT, Dest.SEARCH, Dest.MY_LIST, Dest.MOVIE_NIGHT, Dest.SETTINGS,
)

/**
 * The side panel: the time, the live picture (drawn over [SidebarPictureTop] by the player when something
 * is playing), and the menu. Moving through the menu shows each section straight away; OK or Right
 * moves into it. [itemFocus] lets the app put focus back on a menu item.
 */
@Composable
fun Sidebar(
    selected: Dest,
    onSelect: (Dest) -> Unit,
    onEnter: () -> Unit,
    /** OK or Right was pressed on an item: into its page as soon as there's something there to go to. */
    onWantIn: () -> Unit,
    appName: String,
    showingPicture: Boolean,
    /** Menu items that show a dot, such as Settings when an update is ready. */
    badged: Set<Dest> = emptySet(),
    itemFocus: Map<Dest, FocusRequester>,
    modifier: Modifier = Modifier,
    /** The last channel watched, named in the picture spot when nothing is playing. */
    lastChannel: String? = null,
    /** Whether the highlight is in the open screen: only Left goes from there to the menu, never Up or Down. */
    inScreen: () -> Boolean = { false },
    /** How many times Skyfall has been come back to: the time shown is brought up to date at once then. */
    returns: Int = 0,
) {
    val colors = AppTheme.colors
    Box(
        modifier = modifier
            .width(SidebarWidth)
            .fillMaxHeight()
            .paintedFade(listOf(colors.groundTop, colors.groundMid), vertical = true),
    ) {
        // (Tucked away, the strip of icons drawn over this edge says where you are: see [SidebarStrip].)
        // A faint edge line where the panel meets the content.
        Box(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .width(1.dp)
                .fillMaxHeight()
                .background(colors.glassBorder),
        )
        Column(
            modifier = Modifier
                .fillMaxHeight()
                // (Eleven sections, the clock and the picture must all fit a 540-high screen: the menu
                // items are sized so they do, with a little to spare.)
                .padding(start = SidebarPictureSide, end = SidebarPictureSide, top = 18.dp, bottom = 12.dp),
        ) {
            Label(text = rememberClock(returns), style = AppType.clock, modifier = Modifier.align(Alignment.CenterHorizontally))
            Spacer(Modifier.height(SidebarPictureTop - 18.dp - 24.dp))
            Box(
                modifier = Modifier
                    .size(SidebarPictureWidth, SidebarPictureHeight)
                    .clip(RoundedCornerShape(3.dp))
                    .background(Color.Black.copy(alpha = 0.25f))
                    // The Christmas theme: snow settled along its top.
                    .then(if (app.tvplayer.ui.theme.LocalFestive.current.on) Modifier.then(app.tvplayer.ui.theme.SettledSnowModifier) else Modifier),
                contentAlignment = Alignment.Center,
            ) {
                if (!showingPicture) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Image(
                            painter = painterResource(R.drawable.ic_skyfall_s),
                            contentDescription = appName,
                            modifier = Modifier.size(width = 26.dp, height = 44.dp),
                        )
                        Image(
                            painter = painterResource(R.drawable.ic_skyfall_wordmark),
                            contentDescription = null,
                            modifier = Modifier.size(width = 72.dp, height = 11.dp),
                        )
                        Label(
                            text = lastChannel?.let { "Last watched: $it" } ?: "Live TV shows here",
                            style = AppType.caption,
                            color = colors.textDim,
                            modifier = Modifier.padding(horizontal = 8.dp),
                        )
                    }
                }
            }
            Spacer(Modifier.weight(1f))
            // Coming back to the menu from a screen lands on the open section, not the nearest item.
            val menuEntry = remember { EntryFocus() }
            // When Up or Down was last pressed in the menu: only that changes the section. (A time, not a
            // flag cleared by the first item reached: holding the button moves several items before each
            // one notices it has focus, and the last one used to think focus had arrived by itself and
            // jumped back a place when the button was let go.)
            val lastKeyMove = remember { longArrayOf(Long.MIN_VALUE / 2) }
            val holding = remember { booleanArrayOf(false) }
            val focusedItem = remember { arrayOfNulls<Dest>(1) }
            // The item with the highlight this very moment (the one above is told a frame later).
            val highlighted = remember { arrayOfNulls<Dest>(1) }
            // Held down, the sections aren't each opened on the way past: only where it stops.
            var pending by remember { mutableStateOf<Dest?>(null) }
            LaunchedEffect(pending) {
                val dest = pending ?: return@LaunchedEffect
                // (Up to a couple of seconds, in case the letting go was never seen.)
                var waited = 0
                while (holding[0] && waited < 2_000) {
                    delay(16)
                    waited += 16
                }
                onSelect(dest)
                pending = null
            }
            // An item whose page isn't the one showing yet (it's being passed quickly): shown now, then gone into.
            fun openAndEnter(dest: Dest) {
                pending = null
                onSelect(dest)
                onWantIn()
            }
            Column(
                modifier = Modifier
                    .entersAt(menuEntry, unless = { it.isUpOrDown() && inScreen() })
                    .onPreviewKeyEvent { event ->
                        val upDown = event.key == Key.DirectionUp || event.key == Key.DirectionDown
                        if (upDown && event.type == KeyEventType.KeyUp) holding[0] = false
                        if (event.type == KeyEventType.KeyDown && event.key == Key.Back) pending = null
                        if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionRight) {
                            val on = highlighted[0]
                            if (on != null && on != selected && android.os.SystemClock.uptimeMillis() - lastKeyMove[0] < KEY_MOVE_MILLIS) {
                                openAndEnter(on)
                                return@onPreviewKeyEvent true
                            }
                            // (Compose moves the highlight in as ever; this is for when there's nothing there yet.)
                            onWantIn()
                        }
                        if (event.type == KeyEventType.KeyDown && upDown) {
                            lastKeyMove[0] = android.os.SystemClock.uptimeMillis()
                            holding[0] = event.nativeKeyEvent.repeatCount > 0
                            // The list wraps round: Up from the top to Settings, Down from Settings to the top
                            // (unless the picture is above, which Up from the top goes to).
                            val wrapTo = when {
                                event.key == Key.DirectionUp && focusedItem[0] == SidebarSections.first() && !showingPicture -> SidebarSections.last()
                                event.key == Key.DirectionDown && focusedItem[0] == SidebarSections.last() -> SidebarSections.first()
                                else -> null
                            }
                            if (wrapTo != null) {
                                runCatching { itemFocus.getValue(wrapTo).requestFocus() }
                                return@onPreviewKeyEvent true
                            }
                        }
                        false
                    },
                verticalArrangement = Arrangement.spacedBy(1.dp),
            ) {
                for (dest in SidebarSections) {
                    if (dest == selected) EntryPoint(itemFocus.getValue(dest), menuEntry)
                    MenuItem(
                        dest = dest,
                        current = dest == selected,
                        badged = dest in badged,
                        focusRequester = itemFocus.getValue(dest),
                        onFocus = {
                            focusedItem[0] = dest
                            when {
                                // Moving up and down the menu shows each section.
                                android.os.SystemClock.uptimeMillis() - lastKeyMove[0] < KEY_MOVE_MILLIS -> {
                                    if (holding[0]) pending = dest else onSelect(dest)
                                }
                                pending != null -> Unit
                                dest == selected -> Unit
                                // Focus landed here by itself (say, a button that was pressed disappeared):
                                // stay on the open section rather than switching.
                                else -> runCatching { itemFocus[selected]?.requestFocus() }
                            }
                        },
                        onHighlighted = { highlighted[0] = dest },
                        onClick = {
                            if (dest != selected) {
                                openAndEnter(dest)
                            } else {
                                pending = null
                                onEnter()
                                onWantIn()
                            }
                        },
                    )
                }
            }
        }
    }
}

/** How wide the closed menu's strip of icons is. It sits in the margin the screens already leave. */
val SidebarStripWidth = 46.dp

/**
 * The menu when it's closed: each section's icon, the open one lit, level with its place in the menu.
 * Only for seeing (Left opens the menu itself). [shown] is how far closed the menu is, 0 to 1.
 */
@Composable
fun SidebarStrip(selected: Dest, badged: Set<Dest>, shown: () -> Float, modifier: Modifier = Modifier) {
    val colors = AppTheme.colors
    Box(
        modifier = modifier
            .width(SidebarStripWidth)
            .fillMaxHeight()
            .graphicsLayer { alpha = shown() }
            .paintedFade(listOf(colors.groundTop, colors.groundMid), vertical = true),
    ) {
        Box(Modifier.align(Alignment.CenterEnd).width(1.dp).fillMaxHeight().background(colors.glassBorder))
        Column(
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            for (dest in SidebarSections) {
                val here = dest == selected
                Box(
                    modifier = Modifier
                        .size(width = 34.dp, height = 29.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (here) colors.glassStrong else Color.Transparent),
                    contentAlignment = Alignment.Center,
                ) {
                    MenuIcon(dest, tint = if (here) colors.accent else colors.textDim, modifier = Modifier.size(18.dp))
                    if (dest in badged) Box(Modifier.align(Alignment.TopEnd).padding(4.dp).size(6.dp).clip(CircleShape).background(colors.accent))
                }
            }
        }
    }
}

@Composable
private fun MenuItem(
    dest: Dest,
    current: Boolean,
    badged: Boolean,
    focusRequester: FocusRequester,
    onFocus: () -> Unit,
    /** Called as it takes the highlight, at once ([onFocus] is once it's drawn so). */
    onHighlighted: () -> Unit,
    onClick: () -> Unit,
) {
    val colors = AppTheme.colors
    FocusSurface(
        onClick = onClick,
        onFocused = onHighlighted,
        modifier = Modifier
            .fillMaxWidth()
            .height(29.dp)
            .focusRequester(focusRequester),
        shape = RoundedCornerShape(3.dp),
        container = Color.Transparent,
        focusedContainer = colors.glassStrong,
        outlined = false,
        focusScale = 1f,
    ) { focused ->
        LaunchedEffect(focused) { if (focused) onFocus() }
        if (focused) {
            // A lit edge above and below the highlighted item.
            val glow = Brush.horizontalGradient(listOf(Color.Transparent, colors.text, Color.Transparent))
            Box(Modifier.align(Alignment.TopCenter).fillMaxWidth().height(1.dp).background(glow))
            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(1.dp).background(glow))
        }
        Row(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .padding(start = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(11.dp),
        ) {
            MenuIcon(dest, tint = if (focused || current) colors.text else colors.textDim, modifier = Modifier.size(17.dp))
            Label(
                text = dest.label,
                style = if (focused || current) AppType.menuSelected else AppType.menu,
                color = if (focused || current) colors.text else colors.textDim,
            )
            if (badged) Box(Modifier.size(8.dp).clip(CircleShape).background(colors.accent))
        }
    }
}

@Composable
private fun rememberClock(returns: Int): String {
    // The same way of writing the time as the guide and everywhere else ("21:30").
    fun now() = clockTime(System.currentTimeMillis())
    var text by remember { mutableStateOf(now()) }
    LaunchedEffect(returns) {
        while (true) {
            text = now()
            delay(10_000)
        }
    }
    return text
}

/** How soon after Up or Down an item gaining focus counts as moved to with the remote. */
private const val KEY_MOVE_MILLIS = 700L
