package app.tvplayer.ui.settings

import app.tvplayer.ui.components.ChoiceChip
import kotlinx.coroutines.launch
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.foundation.verticalScroll
import app.tvplayer.ui.theme.snows
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import app.tvplayer.ui.components.FocusSurface
import app.tvplayer.ui.components.Label
import app.tvplayer.ui.theme.AppTheme
import app.tvplayer.ui.theme.AppType
import app.tvplayer.ui.theme.ThemeId
import app.tvplayer.ui.theme.paletteFor

/** Settings › Appearance: pick one of the colour themes. The whole app re-colours as soon as one is chosen. */
@Composable
fun AppearancePane(
    themeId: ThemeId,
    onThemeChange: (ThemeId) -> Unit,
    settings: app.tvplayer.data.SettingsRepository? = null,
    /** The colour themes (Settings › Appearance). */
    themes: Boolean = true,
    /** How the TV guide looks (Settings › TV guide). */
    guide: Boolean = true,
) {
    val colors = AppTheme.colors

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 6.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (themes) Label(text = "Theme", style = AppType.body, color = colors.textDim)

        if (themes) Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(15.dp),
        ) {
            ThemeId.entries.forEach { id ->
                ThemeTile(
                    id = id,
                    inUse = id == themeId,
                    onClick = { onThemeChange(id) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
        if (themes && settings != null) StartScreenOptions(settings)
        if (themes && settings != null) LibraryLayoutOptions(settings)
        if (guide && settings != null) GuideLookOptions(settings)
    }
}

/** Settings › Appearance: where Skyfall opens. */
@Composable
private fun StartScreenOptions(settings: app.tvplayer.data.SettingsRepository) {
    val colors = AppTheme.colors
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val start by settings.startScreen.collectAsStateWithLifecycle(initialValue = "home")
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp, bottom = 18.dp)) {
        Label(text = "Start on", style = AppType.titleLarge)
        Label(
            text = "Where Skyfall opens when you start it. Last channel starts playing the channel you watched last.",
            style = AppType.body,
            color = colors.textDim,
            maxLines = 2,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((value, label) in listOf("home" to "Home", "last" to "Last channel", "guide" to "TV guide", "films" to "Films", "series" to "Series")) {
                ChoiceChip(label, start == value) { scope.launch { settings.setStartScreen(value) } }
            }
        }
    }
}

/** Settings › Appearance: whether Films and Series open as a library (rows) or as categories and posters. */
@Composable
private fun LibraryLayoutOptions(settings: app.tvplayer.data.SettingsRepository) {
    val colors = AppTheme.colors
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val library by settings.libraryView.collectAsStateWithLifecycle(initialValue = true)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp, bottom = 24.dp)) {
        Label(text = "Films and Series", style = AppType.titleLarge)
        Label(
            text = "Library: the highlighted title large at the top, with rows to browse (Continue watching, Top 10, " +
                "Trending, then each category). Categories: the list of categories with posters beside it. " +
                "The library's All categories button opens the categories view either way.",
            style = AppType.body,
            color = colors.textDim,
            maxLines = 4,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ChoiceChip("Library", library) { scope.launch { settings.setLibraryView(true) } }
            ChoiceChip("Categories", !library) { scope.launch { settings.setLibraryView(false) } }
        }
    }
}

/** Settings › TV guide: text size, logos, and the programme details at the top. */
@Composable
private fun GuideLookOptions(settings: app.tvplayer.data.SettingsRepository) {
    val colors = AppTheme.colors
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val size by settings.guideTextSize.collectAsStateWithLifecycle(initialValue = 1)
    val logos by settings.guideLogos.collectAsStateWithLifecycle(initialValue = true)
    val details by settings.guideDetails.collectAsStateWithLifecycle(initialValue = true)
    val atoZ by settings.categoriesAtoZ.collectAsStateWithLifecycle(initialValue = false)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 24.dp)) {
        Label(text = "How the guide looks", style = AppType.titleLarge)
        Label(text = "Text size (smaller fits more channels)", style = AppType.body, color = colors.textDim)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((value, name) in listOf(0 to "Smaller", 1 to "Standard", 2 to "Larger")) {
                ChoiceChip(name, size == value) { scope.launch { settings.setGuideTextSize(value) } }
            }
        }
        Label(text = "Channel logos", style = AppType.body, color = colors.textDim)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ChoiceChip("Show", logos) { scope.launch { settings.setGuideLogos(true) } }
            ChoiceChip("Hide", !logos) { scope.launch { settings.setGuideLogos(false) } }
        }
        Label(text = "Programme details at the top (hide them to fit more channels)", style = AppType.body, color = colors.textDim)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ChoiceChip("Show", details) { scope.launch { settings.setGuideDetails(true) } }
            ChoiceChip("Hide", !details) { scope.launch { settings.setGuideDetails(false) } }
        }
        Label(text = "Category order", style = AppType.body, color = colors.textDim)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ChoiceChip("As the playlist has them", !atoZ) { scope.launch { settings.setCategoriesAtoZ(false) } }
            ChoiceChip("A to Z", atoZ) { scope.launch { settings.setCategoriesAtoZ(true) } }
        }
    }
}

@Composable
private fun ThemeTile(id: ThemeId, inUse: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val colors = AppTheme.colors
    val preview = paletteFor(id)

    FocusSurface(
        onClick = onClick,
        modifier = modifier.height(172.dp),
        shape = RoundedCornerShape(12.dp),
        focusScale = 1.02f,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // A miniature of the Home screen drawn in this theme's colours.
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .clip(RoundedCornerShape(8.dp))
                    .background(preview.ground),
            ) {
                if (id.snows) app.tvplayer.ui.theme.Snowfall(Modifier.matchParentSize(), count = 18)
                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 9.dp)
                        .size(width = 90.dp, height = 10.dp)
                        .clip(RoundedCornerShape(5.dp))
                        .background(Color.White.copy(alpha = 0.18f)),
                )
                Column(
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .padding(start = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(width = 87.dp, height = 10.dp)
                            .clip(RoundedCornerShape(3.dp))
                            .background(Color.White),
                    )
                    Box(
                        modifier = Modifier
                            .size(width = 36.dp, height = 13.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(preview.accent),
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Label(text = id.label, style = AppType.title)
                    Label(text = id.description, style = AppType.caption, color = colors.textDim)
                }
                if (inUse) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(5.dp))
                            .background(colors.accent)
                            .padding(horizontal = 7.dp, vertical = 3.dp),
                    ) {
                        Label(text = "In use", style = AppType.caption, color = colors.onAccent)
                    }
                }
            }
        }
    }
}
