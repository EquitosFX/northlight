package app.tvplayer.ui.home

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.heightIn
import app.tvplayer.core.home.TilePick
import app.tvplayer.core.home.TileRow
import app.tvplayer.ui.components.EntryPoint
import app.tvplayer.ui.components.carousel
import app.tvplayer.ui.components.carouselTile
import app.tvplayer.ui.components.paintedScrim
import app.tvplayer.ui.components.fadeIntoBackground
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.tvplayer.ui.components.FocusSurface
import app.tvplayer.ui.components.Label
import app.tvplayer.ui.components.Logo
import app.tvplayer.ui.theme.AppTheme
import app.tvplayer.ui.theme.AppType
import androidx.compose.ui.layout.ContentScale
import coil.compose.AsyncImage

private val SideMargin = 48.dp

/** Scrolls only to bring something hidden into view, and then by as little as possible (with a little room). */
@OptIn(ExperimentalFoundationApi::class)
private val StayPutUnlessHidden = object : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
        val room = containerSize * 0.08f
        val end = offset + size
        return when {
            offset >= 0f && end <= containerSize -> 0f
            size >= containerSize -> offset
            offset < 0f -> offset - room
            else -> end - containerSize + room
        }
    }
}
private val HeroTopRoom = 40.dp

/** Home: a hero for the channel last watched (or a welcome), then rails of the viewer's own content and shortcuts. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun HomeScreen(
    hero: HomeHero,
    rails: List<HomeRail>,
    onChristmas: (() -> Unit)?,
    onTile: (Tile) -> Unit,
    modifier: Modifier = Modifier,
    /** Where it had got to, for coming back to. */
    places: TilePlaces = remember { TilePlaces() },
) {
    val back = rememberComingBack(places)
    val firstFocus = remember { FocusRequester() }
    val belowBanner = remember { FocusRequester() }
    val shown = remember(rails) { rails.filter { it.tiles.isNotEmpty() } }
    // (Above the rows: the banner, and at Christmas the collection's.)
    val above = if (onChristmas != null) 2 else 1
    KeepPlace(places, rows = remember(shown) { shown.map { rail -> TileRow(rail.id, rail.tiles.map { it.identity }) } }, back = back, top = firstFocus, itemAt = { above + it.rowAt })

    // Highlighting something already fully on screen (the hero's Resume, say) doesn't scroll Home:
    // Android TV's usual behaviour of sliding it towards the middle pushed the hero half off the top.
    val usual = LocalBringIntoViewSpec.current
    CompositionLocalProvider(LocalBringIntoViewSpec provides StayPutUnlessHidden) {
    LazyColumn(
        state = places.list,
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 27.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { Hero(hero = hero, primaryFocus = firstFocus) }
        // Down from the banner lands on the first tile of the row under it (not whichever sits under its middle).
        val firstRail = shown.firstOrNull()
        if (onChristmas != null) item(key = "christmas") {
            ChristmasBanner(onClick = onChristmas, down = if (firstRail != null) belowBanner else null)
        }
        shown.forEachIndexed { rowAt, rail ->
            item(key = rail.id) {
                // Along a rail, the usual TV scrolling.
                CompositionLocalProvider(LocalBringIntoViewSpec provides usual) {
                    Rail(
                        title = rail.title,
                        tiles = rail.tiles,
                        onTileClick = onTile,
                        firstFocus = if (onChristmas != null && rail === firstRail) belowBanner else null,
                        places = places,
                        id = rail.id,
                        rowAt = rowAt,
                    )
                }
            }
        }
    }
    }
}

/**
 * Recents: the last few channels watched, as on Home, then films and episodes to carry on with as big
 * picture tiles, three to a row (they're what's mostly picked up again here).
 */
@Composable
fun RecentsScreen(channels: List<Tile>, resume: List<Tile>, onTile: (Tile) -> Unit, places: TilePlaces = remember { TilePlaces() }) {
    val colors = AppTheme.colors
    val back = rememberComingBack(places)
    if (channels.isEmpty() && resume.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Label(text = "Nothing watched yet. Channels and films you watch will appear here.", style = AppType.headline, color = colors.textDim)
        }
        return
    }
    val recent = remember(channels) { channels.take(RECENT_CHANNELS) }
    val rows = remember(recent, resume) { listOf(TileRow(CHANNELS_ROW, recent.map { it.identity }), TileRow(RESUME_ROW, resume.map { it.identity })) }
    // The first tile of all: where it starts, and where Right from the menu goes.
    val first = places.carousel(if (recent.isNotEmpty()) CHANNELS_ROW else RESUME_ROW).first
    KeepPlace(
        places, rows = rows, back = back, top = first,
        // (The tiles to carry on with come several to a line, under their heading.)
        itemAt = { spot -> if (spot.rowAt == 0) 0 else (if (recent.isNotEmpty()) 2 else 1) + spot.tileAt / RESUME_PER_ROW },
        slides = { it.rowAt == 0 },
    )
    LazyColumn(
        state = places.list,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 8.dp, bottom = 27.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (channels.isNotEmpty()) {
            item(key = "channels") {
                EntryPoint(first)
                Rail(title = "Recent channels", tiles = recent, onTileClick = onTile, places = places, id = CHANNELS_ROW, rowAt = 0)
            }
        }
        if (resume.isNotEmpty()) {
            item(key = "resume-title") {
                Label(
                    text = "Continue watching",
                    style = AppType.label,
                    color = colors.textDim,
                    modifier = Modifier.padding(start = SideMargin),
                )
            }
            val lines = resume.chunked(RESUME_PER_ROW)
            items(lines.size, key = { "resume-$it" }) { r ->
                if (r == 0 && recent.isEmpty()) EntryPoint(first)
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = SideMargin),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    lines[r].forEachIndexed { along, tile ->
                        val pick = TilePick(RESUME_ROW, tile.identity, rowAt = 1, tileAt = r * RESUME_PER_ROW + along)
                        ResumeCard(
                            tile = tile,
                            onClick = {
                                places.open(pick)
                                onTile(tile)
                            },
                            modifier = Modifier.weight(1f).tileOf(places, pick).carouselTile(places.carousel(RESUME_ROW), pick.tileAt),
                        )
                    }
                    // A short last row keeps the tiles the same size as the rows above.
                    repeat(RESUME_PER_ROW - lines[r].size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

/** A film or episode to carry on with: its picture, name, time left and how far through. */
@Composable
private fun ResumeCard(tile: Tile, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val colors = AppTheme.colors
    val art = Color(tile.color)
    val hold = LocalTileHold.current
    FocusSurface(
        onClick = onClick,
        // Holding OK: start over, or take it off Continue watching.
        onLongClick = hold?.let { { it(tile) } },
        modifier = modifier.aspectRatio(16f / 9f),
        shape = RoundedCornerShape(10.dp),
        container = art,
        focusedContainer = art,
        outlined = false,
        focusScale = 1.04f,
    ) {
        if (tile.logo != null) {
            AsyncImage(
                model = tile.logo,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                alignment = Alignment.TopCenter,
                modifier = Modifier.fillMaxSize(),
            )
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .paintedScrim(0.4f, colors.scrim),
        )
        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Label(text = tile.title, style = AppType.title, maxLines = 1)
            Label(text = tile.caption, style = AppType.label, color = colors.textDim, maxLines = 1)
        }
        if (tile.progress != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .height(4.dp)
                    .background(Color.White.copy(alpha = 0.18f)),
            ) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(tile.progress).background(colors.accent))
            }
        }
    }
}

/** How many channels Recents shows, and how many films and episodes to a row. */
private const val RECENT_CHANNELS = 8
private const val RESUME_PER_ROW = 3
private const val CHANNELS_ROW = "channels"
private const val RESUME_ROW = "resume"

@Composable
private fun Hero(hero: HomeHero, primaryFocus: FocusRequester) {
    EntryPoint(primaryFocus)
    val colors = AppTheme.colors
    // The hero grows to fit a long title instead of spilling off the top of the screen.
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 270.dp),
    ) {
        val backdrop = hero.backdrop
        // The artwork fills the hero, however tall the text makes it.
        Box(Modifier.matchParentSize()) {
            if (backdrop != null) {
                // Full-bleed artwork to the right, fading into the background behind the text and at the bottom.
                AsyncImage(
                    model = backdrop,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .fillMaxHeight()
                        .fillMaxWidth(0.78f)
                        .fadeIntoBackground(solidFrom = 0.5f, solidUntil = 0.55f),
                )
            } else {
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .fillMaxHeight()
                        .fillMaxWidth(0.55f)
                        .background(Brush.horizontalGradient(listOf(Color.Transparent, colors.glassStrong))),
                )
            }
            if (hero.logo != null && backdrop == null) {
                Logo(
                    url = hero.logo,
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .padding(end = 96.dp)
                        .size(width = 220.dp, height = 130.dp),
                )
            }
        }

        // The Christmas theme: soft snow falling close in front of the picture, fairy lights along the top.
        val festive = app.tvplayer.ui.theme.LocalFestive.current
        if (festive.on) {
            app.tvplayer.ui.theme.HeroSnow(Modifier.matchParentSize())
            app.tvplayer.ui.theme.FairyLights(Modifier.align(Alignment.TopCenter).fillMaxWidth().height(36.dp))
            app.tvplayer.ui.theme.christmasCountdown(java.time.LocalDate.now())?.let { countdown ->
                Label(
                    text = "❄  $countdown",
                    style = AppType.titleLarge.copy(fontSize = 17.sp, lineHeight = 21.sp),
                    color = colors.onAccent,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 42.dp, end = 32.dp)
                        .background(colors.accent, androidx.compose.foundation.shape.RoundedCornerShape(50))
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                )
            }
        }

        // Always at least this much room above the first line, so it's clear of the top of the TV
        // (many TVs crop the edges a little); short text sits in the middle as before.
        Box(
            modifier = Modifier
                .heightIn(min = 270.dp)
                .padding(top = HeroTopRoom, bottom = 6.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
        Column(
            modifier = Modifier
                .padding(start = SideMargin)
                .width(430.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Label(text = hero.overline, style = AppType.overline, color = colors.accent)
            Label(text = hero.title, style = AppType.display, maxLines = 2)
            hero.tagline?.let { Label(text = it, style = AppType.body, color = colors.textDim, maxLines = 2) }
            hero.meta?.let { Label(text = it, style = AppType.label, color = colors.textFaint) }

            Row(
                modifier = Modifier.padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                app.tvplayer.ui.components.AppButton(
                    text = hero.primaryLabel,
                    style = app.tvplayer.ui.components.ButtonStyle.PRIMARY,
                    modifier = Modifier.focusRequester(primaryFocus),
                    onClick = hero.onPrimary,
                )
                val secondary = hero.secondaryLabel
                if (secondary != null) app.tvplayer.ui.components.AppButton(text = secondary, onClick = hero.onSecondary)
            }
        }
        }
    }
}

@Composable
private fun Rail(title: String, tiles: List<Tile>, onTileClick: (Tile) -> Unit, firstFocus: FocusRequester? = null, places: TilePlaces, id: String, rowAt: Int) {
    val row = places.row(id)
    val carousel = places.carousel(id)
    // (Each tile's key worked out once for the row, not by going through the row for every tile.)
    val keys = remember(tiles) {
        val names = tiles.groupingBy { it.title }.eachCount()
        tiles.mapIndexed { index, tile -> if (names[tile.title] == 1) "t:${tile.title}" else "i:$index" }
    }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Label(
            text = title,
            style = AppType.label,
            color = AppTheme.colors.textDim,
            modifier = Modifier.padding(start = SideMargin),
        )
        LazyRow(
            state = row,
            modifier = Modifier.carousel(carousel, row),
            // The vertical padding leaves room for the focused card to scale up without being clipped.
            contentPadding = PaddingValues(horizontal = SideMargin, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Keyed, so a rail that gains or loses a tile keeps the rest as they are rather than rebuilding them.
            itemsIndexed(tiles, key = { index, _ -> keys[index] }) { index, tile ->
                val pick = TilePick(id, tile.identity, rowAt, index)
                TileCard(
                    tile = tile,
                    onClick = {
                        places.open(pick)
                        onTileClick(tile)
                    },
                    modifier = Modifier.tileOf(places, pick).carouselTile(carousel, index).then(if (index == 0 && firstFocus != null) Modifier.focusRequester(firstFocus) else Modifier),
                )
            }
        }
    }
}

/**
 * Holding OK on a tile on Home or Recents: what to do with it (favourite a channel, take it off Recent
 * channels, take a film off Continue watching), without opening it first. Null where nothing's offered.
 */
val LocalTileHold = androidx.compose.runtime.staticCompositionLocalOf<((Tile) -> Unit)?> { null }

@Composable
private fun TileCard(tile: Tile, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val colors = AppTheme.colors
    val art = Color(tile.color)
    val hold = LocalTileHold.current

    FocusSurface(
        onClick = onClick,
        onLongClick = hold?.let { { it(tile) } },
        modifier = modifier.size(width = 163.dp, height = 92.dp),
        shape = RoundedCornerShape(9.dp),
        container = art,
        focusedContainer = art,
        outlined = false,
    ) {
        if ((tile.vod != null || tile.open != null) && tile.logo != null) {
            // Films and episodes (to carry on with, or suggested) fill the card with their artwork.
            AsyncImage(
                model = tile.logo,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                alignment = Alignment.TopCenter,
                modifier = Modifier.fillMaxSize(),
            )
        } else if (tile.logo != null) {
            Logo(
                url = tile.logo,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 10.dp)
                    .size(width = 72.dp, height = 40.dp),
            )
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .paintedScrim(0.35f, colors.scrim),
        )
        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .padding(start = 9.dp, end = 9.dp, bottom = 9.dp),
        ) {
            if (tile.badge != null) {
                Label(text = tile.badge, style = AppType.caption, color = colors.accent)
            }
            Label(text = tile.title, style = AppType.label)
            Label(text = tile.caption, style = AppType.caption, color = colors.textDim)
        }
        if (tile.progress != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth(tile.progress)
                    .height(3.dp)
                    .background(colors.accent),
            )
        }
    }
}

/**
 * The Christmas collection, as a big festive banner under the hero: deep red into pine green, fairy
 * lights along the top and snow drifting across (still on the Google boxes, moving on the Shield).
 */
@Composable
private fun ChristmasBanner(onClick: () -> Unit, down: FocusRequester?) {
    val animate = app.tvplayer.ui.theme.LocalFestive.current.animate
    val gold = androidx.compose.ui.graphics.Color(0xFFFFD27A)
    val white = androidx.compose.ui.graphics.Color.White
    val red = androidx.compose.ui.graphics.Color(0xFFB3142B)
    FocusSurface(
        onClick = onClick,
        modifier = Modifier
            .padding(horizontal = SideMargin, vertical = 6.dp)
            .fillMaxWidth()
            .height(138.dp)
            .then(if (down != null) Modifier.focusProperties { this.down = down } else Modifier),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(18.dp),
        container = androidx.compose.ui.graphics.Color(0xFF6E0C1A),
        focusedContainer = red,
        focusScale = 1.03f,
    ) { focused ->
        Box(
            modifier = Modifier
                .matchParentSize()
                .background(
                    androidx.compose.ui.graphics.Brush.linearGradient(
                        listOf(
                            if (focused) red else androidx.compose.ui.graphics.Color(0xFF8E0E1F),
                            androidx.compose.ui.graphics.Color(0xFF5A0A14),
                            androidx.compose.ui.graphics.Color(0xFF0F4D2E),
                        ),
                    ),
                ),
        )
        app.tvplayer.ui.theme.HeroSnow(Modifier.matchParentSize(), animate = animate, count = 14)
        app.tvplayer.ui.theme.FairyLights(Modifier.align(Alignment.TopCenter).fillMaxWidth().height(30.dp), animate = animate)
        Row(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .fillMaxWidth()
                .padding(start = 30.dp, end = 30.dp, top = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(22.dp),
        ) {
            Label(text = "❄", style = AppType.display.copy(fontSize = 56.sp, lineHeight = 60.sp), color = white)
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Label(text = "THE CHRISTMAS COLLECTION", style = AppType.overline, color = gold)
                Label(text = "Festive films and series", style = AppType.detailTitle, color = white)
                app.tvplayer.ui.theme.christmasCountdown(java.time.LocalDate.now())?.let {
                    Label(text = it, style = AppType.bodyLarge, color = white.copy(alpha = 0.85f))
                }
            }
            Label(
                text = "Open  ›",
                style = AppType.titleLarge,
                color = if (focused) red else white,
                modifier = Modifier
                    .background(
                        if (focused) white else white.copy(alpha = 0.16f),
                        androidx.compose.foundation.shape.RoundedCornerShape(50),
                    )
                    .padding(horizontal = 20.dp, vertical = 10.dp),
            )
        }
    }
}
