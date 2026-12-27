package app.tvplayer.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import app.tvplayer.AppContainer
import app.tvplayer.data.db.ChannelEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/**
 * Everything Skyfall does in the background while it's open: bringing guides and playlists up to date,
 * getting screens ready, looking for missing logos, checking for a newer build, and warning when a
 * subscription is about to end. [onNotice] shows a message at the bottom of the screen.
 */
@Composable
internal fun BackgroundWork(container: AppContainer, guideMemory: app.tvplayer.ui.guide.GuideMemory, returns: Int, onNotice: (String) -> Unit) {
    val context = LocalContext.current
    // Bring TV guides up to date in the background, a few seconds after opening so the first
    // screens have the box to themselves while they appear.
    LaunchedEffect(Unit) {
        delay(6_000)
        app.tvplayer.ui.components.Quiet.await()
        container.playlists.refreshStaleGuides()
    }
    // Your provider's servers warmed as Skyfall opens (address looked up, a connection left waiting),
    // so the first channel starts as quickly as the rest. Tiny, and plays nothing.
    LaunchedEffect(Unit) {
        delay(1_500)
        app.tvplayer.player.ConnectAhead.soon(container.http)
    }
    // Get Series, Films and Sport ready in the background shortly after opening, and again as soon as
    // a playlist or TV guide has been downloaded again (the channel list is rebuilt then, which takes a
    // second or more on a TV box), so they open straight away rather than loading when first chosen.
    LaunchedEffect(Unit) {
        delay(3_000)
        while (true) {
            val warmed = runCatching { container.channels.changeStamp() }.getOrNull()
            val warmedLogos = container.channels.logoVersion
            // Each step waits for a quiet moment: never while keys are being pressed or a channel is starting.
            runCatching {
                // The TV guide first: its channel list and first screenful of programmes.
                app.tvplayer.ui.components.Quiet.await()
                guideMemory.warmUp(container.channels)
                app.tvplayer.ui.components.Quiet.await()
                container.channels.groups(ChannelEntity.KIND_SERIES)
                container.channels.groups(ChannelEntity.KIND_MOVIE)
                // Recently added, where Films and Series open.
                app.tvplayer.ui.components.Quiet.await()
                container.channels.inGroup(ChannelEntity.KIND_MOVIE, app.tvplayer.data.ChannelsRepository.RECENTLY_ADDED)
                app.tvplayer.ui.components.Quiet.await()
                container.channels.inGroup(ChannelEntity.KIND_SERIES, app.tvplayer.data.ChannelsRepository.RECENTLY_ADDED)
                app.tvplayer.ui.components.Quiet.await()
                container.channels.sport()
                // Every name, ready for searching.
                app.tvplayer.ui.components.Quiet.await()
                container.channels.prepareSearch()
            }
            // Logos for channels without one, looked up last so nothing waits for them.
            app.tvplayer.ui.components.Quiet.await()
            runCatching { container.channels.findMissingLogos() }
            // How much memory Skyfall uses, and how much the box has left (shown in Settings' speed notes).
            runCatching {
                val manager = context.getSystemService(android.content.Context.ACTIVITY_SERVICE) as android.app.ActivityManager
                val box = android.app.ActivityManager.MemoryInfo().also(manager::getMemoryInfo)
                val ours = withContext(Dispatchers.Default) { android.os.Debug.getPss() / 1024 }
                app.tvplayer.ui.components.Timing.note(
                    "Memory",
                    "Skyfall $ours MB · box ${box.totalMem / 1_048_576} MB, ${box.availMem / 1_048_576} MB free" +
                        if (box.lowMemory) " (low)" else "",
                )
            }
            // Checked every 15 seconds (an instant look at the playlists); at least every 10 minutes.
            val since = android.os.SystemClock.uptimeMillis()
            while (android.os.SystemClock.uptimeMillis() - since < 10 * 60_000L) {
                delay(15_000)
                if (runCatching { container.channels.changeStamp() }.getOrNull() != warmed) break
                if (container.channels.logoVersion != warmedLogos) break
            }
        }
    }
    // Playlists refresh by themselves as often as Settings › Playlists says (checked hourly).
    LaunchedEffect(Unit) {
        while (true) {
            delay(90_000)
            app.tvplayer.ui.components.Quiet.await()
            container.playlists.refreshStale(container.settings.autoRefreshHours.first())
            delay(3_600_000)
        }
    }

    // Check for a newer build each time Skyfall opens (a few seconds in, once it's settled).
    LaunchedEffect(Unit) {
        delay(4_000)
        container.updates.checkOnOpening()
    }
    // An Xtream account ending within a week: said once a day (Settings › Playlists always shows the date).
    val reminderContext = context
    LaunchedEffect(Unit) {
        delay(20_000)
        val prefs = reminderContext.getSharedPreferences("subscription_reminder", android.content.Context.MODE_PRIVATE)
        while (true) {
            val today = java.time.LocalDate.now().toString()
            if (prefs.getString("day", null) != today) {
                val ending = runCatching { container.playlists.playlists.first() }.getOrDefault(emptyList()).mapNotNull { playlist ->
                    val sub = runCatching { container.playlists.subscription(playlist, maxAgeMillis = 0) }.getOrNull()
                    val ends = sub?.endsAt ?: return@mapNotNull null
                    if (ends - System.currentTimeMillis() < app.tvplayer.ui.settings.SUBSCRIPTION_WARN_MILLIS) playlist to sub else null
                }
                if (ending.isNotEmpty()) {
                    val (playlist, sub) = ending.first()
                    onNotice("${playlist.name}: " + app.tvplayer.ui.settings.subscriptionText(sub).substringBefore(" · ") + ". Details in Settings › Playlists.")
                    prefs.edit().putString("day", today).apply()
                }
            }
            delay(6 * 60 * 60 * 1000L)
        }
    }

}
