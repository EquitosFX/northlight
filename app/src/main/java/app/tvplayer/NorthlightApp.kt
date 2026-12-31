package app.tvplayer

import kotlinx.coroutines.asCoroutineDispatcher
import app.tvplayer.data.NewEpisodes
import app.tvplayer.data.AiringToday
import app.tvplayer.data.LogoLibrary
import app.tvplayer.data.AddedDatesStore
import app.tvplayer.data.HomeScreenRows
import app.tvplayer.data.ChannelCheckRepository
import app.tvplayer.data.BackupRepository
import app.tvplayer.data.MyListRepository
import app.tvplayer.data.WatchedTitles
import app.tvplayer.data.IntroRepository
import app.tvplayer.data.SubtitlesRepository
import app.tvplayer.data.UpdateRepository
import android.app.Application
import android.content.Context
import androidx.room.Room
import app.tvplayer.data.ChannelsRepository
import app.tvplayer.data.MetadataRepository
import app.tvplayer.data.PlaylistRepository
import app.tvplayer.data.SettingsRepository
import app.tvplayer.data.db.AppDatabase
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.SupervisorJob
import okhttp3.Interceptor
import okhttp3.OkHttpClient

class NorthlightApp : Application(), coil.ImageLoaderFactory {

    lateinit var container: AppContainer
        private set

    /**
     * Posters, logos and artwork. Many IPTV servers mark their pictures "don't keep", which made every
     * poster download again each time a screen opened; they're kept on disk regardless now (a picture
     * at the same address rarely changes), so screens fill in straight away.
     */
    override fun newImageLoader(): coil.ImageLoader =
        coil.ImageLoader.Builder(this)
            .respectCacheHeaders(false)
            // How many pictures load and how long they take to unpack, for the speed test.
            .eventListenerFactory { app.tvplayer.ui.components.PictureStats.Watch() }
            // Fetched with a client of their own, which gives up sooner on a server that doesn't answer.
            .okHttpClient { app.tvplayer.ui.components.FailedPictures.client() }
            .components {
                // First, so it sees what became of each picture in the end.
                add(app.tvplayer.ui.components.FailedPictures)
                // TMDB pictures are fetched at the size they're shown, not full size.
                add(app.tvplayer.ui.components.SmallerPictures)
                // Provider-hosted pictures: a small ready copy kept after the first showing.
                add(app.tvplayer.ui.components.PosterCopies)
                // Last, so it knows exactly which picture would be fetched.
                add(app.tvplayer.ui.components.NotWhileFlyingPast)
            }
            // Pictures are unpacked two at a time, at low priority, so they never take the processor
            // away from moving the screen (before, up to four at once at normal priority).
            .bitmapFactoryMaxParallelism(2)
            .decoderDispatcher(
                java.util.concurrent.Executors.newFixedThreadPool(2) { work ->
                    Thread({
                        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
                        work.run()
                    }, "picture-unpack")
                }.asCoroutineDispatcher(),
            )
            // A smaller picture memory on boxes with little memory (the Chromecast), so it isn't squeezed.
            .memoryCache { coil.memory.MemoryCache.Builder(this).maxSizePercent(if (app.tvplayer.player.BoxMemory.isSmall(this)) 0.15 else 0.25).build() }
            .diskCache {
                coil.disk.DiskCache.Builder()
                    .directory(cacheDir.resolve("image_cache"))
                    .maxSizePercent(0.03)
                    .build()
            }
            .build()

    override fun onCreate() {
        app.tvplayer.ui.components.Timing.codeAt = android.os.SystemClock.uptimeMillis()
        super.onCreate()
        // Small saved settings the first screen reads, all started on at once rather than each waited for in turn.
        for (name in FIRST_READ) getSharedPreferences(name, MODE_PRIVATE)
        CrashLog.install(this)
        app.tvplayer.data.SeenQuality.app = this
        app.tvplayer.data.FavouriteOrder.init(this)
        app.tvplayer.data.ViewingHabits.init(this)
        CrashLog.noteExitReason(this)
        container = AppContainer(this)
        app.tvplayer.player.ConnectAhead.load(this)
        app.tvplayer.player.ConnectAhead.use { container.http }
        app.tvplayer.ui.components.PosterCopies.init(cacheDir)
        // Done alongside the first screen being built, rather than when it asks: the database opened, and the
        // picture loader made.
        container.scope.launch(Dispatchers.IO) {
            runCatching { container.database.openHelper.readableDatabase }
            runCatching { coil.Coil.imageLoader(this@NorthlightApp) }
            app.tvplayer.ui.components.FailedPictures.watch(this@NorthlightApp)
        }
        // What the first screen asks for as it's built, made before it does; and what's been learnt of the viewer's habits.
        container.scope.launch(Dispatchers.IO) {
            container.http
            container.myList
            container.watched
            container.channelCheck
            container.updates
            app.tvplayer.data.ViewingHabits.ensureLoaded()
        }
        // The lettering in its four weights: the first screen's words are measured with it all at once.
        container.scope.launch { runCatching { app.tvplayer.ui.theme.AppType.ready(this@NorthlightApp) } }
        app.tvplayer.ui.components.Timing.codeDoneAt = android.os.SystemClock.uptimeMillis()
    }

    /**
     * The box is short of memory and Skyfall is well in the background. (Not merely hidden, which comes at a
     * lower level: a quick trip to another app and back costs nothing.)
     */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND && ::container.isInitialized) container.giveBack()
    }
}

private val FIRST_READ = listOf(
    "at_a_glance", "crash_log", "connect_ahead", "watched_titles", "my_list", "new_episodes", "updates", "per_title", "direct_only", "stream_choices", "backup_first", "box_picture",
    "favourite_order", "viewing_habits", "channel_check", "speed_test", "sync",
)

/** The app's long-lived objects, created once and shared. */
class AppContainer(context: Context) {

    private val appContext = context.applicationContext

    /**
     * Work started here carries on when the user moves between screens. A job that fails in a way it didn't
     * expect is noted (see [CrashLog]) and stops there, rather than closing Skyfall.
     */
    val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default +
            kotlinx.coroutines.CoroutineExceptionHandler { _, error -> CrashLog.noteBackground(appContext, error) },
    )

    val settings = SettingsRepository(appContext)

    /**
     * Whether Skyfall has opened where Settings › Appearance › Start on says. Kept here, not with the screen:
     * the screen's own notes come back after Android has cleared Skyfall from memory, but opening it then is
     * a fresh start.
     */
    @Volatile var startHandled = false

    /** Home as it was last time ([app.tvplayer.ui.home.LastHome]), being read from the moment Skyfall starts. */
    private val lastHomeFile = java.io.File(appContext.noBackupFilesDir, "last-home.json")
    @Volatile private var lastHomeReadAt = 0L
    @Volatile private var lastHomeRead = readLastHome()
    @Volatile private var lastHomeShown = false

    private fun readLastHome(): kotlinx.coroutines.Deferred<app.tvplayer.ui.home.LastHome?> {
        lastHomeReadAt = android.os.SystemClock.elapsedRealtime()
        return scope.async(Dispatchers.IO) { app.tvplayer.ui.home.LastHome.read(lastHomeFile) }
    }

    /**
     * Skyfall's screen is opening. If that's not for the first time since it was started (closed with Back, say,
     * and opened again the next day), Home is read as it was left, not as it was before that.
     */
    fun opening() {
        if (lastHomeShown || android.os.SystemClock.elapsedRealtime() - lastHomeReadAt > 30_000) lastHomeRead = readLastHome()
        lastHomeShown = true
    }

    /**
     * The background fades of the theme last used, painted while the first screen is being built (see
     * [app.tvplayer.ui.components.paintedFade]), so it's drawn with them from its first frame.
     */
    fun paintAhead(screen: android.util.DisplayMetrics) {
        val theme = settings.lastTheme
        val colors = app.tvplayer.ui.theme.paletteFor(theme)
        val density = androidx.compose.ui.unit.Density(appContext)
        val height = screen.heightPixels
        app.tvplayer.ui.components.paintAhead(
            listOf(colors.groundTop, colors.groundMid, colors.groundBottom), vertical = false, extras = app.tvplayer.ui.components.fadeExtras(theme, snowFalls = !lowPower),
            size = androidx.compose.ui.unit.IntSize(screen.widthPixels, height), density = density,
        )
        val menu = listOf(colors.groundTop, colors.groundMid)
        val none = app.tvplayer.ui.components.FadeExtras.NONE
        val width = with(density) { app.tvplayer.ui.components.SidebarWidth.roundToPx() }
        app.tvplayer.ui.components.paintAhead(menu, vertical = true, extras = none, size = androidx.compose.ui.unit.IntSize(width, height), density = density)
        val strip = with(density) { app.tvplayer.ui.components.SidebarStripWidth.roundToPx() }
        app.tvplayer.ui.components.paintAhead(menu, vertical = true, extras = none, size = androidx.compose.ui.unit.IntSize(strip, height), density = density)
    }

    /** Null if there isn't one, or it isn't ready within a moment (Home then fills in as it's read). */
    fun lastHome(): app.tvplayer.ui.home.LastHome? = runCatching {
        kotlinx.coroutines.runBlocking { kotlinx.coroutines.withTimeoutOrNull(250) { lastHomeRead.await() } }
    }.getOrNull()

    @Volatile private var lastHomeKept: String? = null

    /** Keeps Home as it is now for the next start; null forgets it (there are no playlists any more). */
    suspend fun keepHome(home: app.tvplayer.ui.home.LastHome?) = kotlinx.coroutines.withContext(Dispatchers.IO) {
        runCatching {
            if (home == null) {
                lastHomeFile.delete()
                lastHomeKept = null
                return@runCatching
            }
            val text = home.write()
            if (text == lastHomeKept) return@runCatching
            val part = java.io.File(lastHomeFile.path + ".part")
            part.writeText(text)
            if (part.renameTo(lastHomeFile)) lastHomeKept = text
        }
        Unit
    }

    val database: AppDatabase by lazy {
        Room.databaseBuilder(appContext, AppDatabase::class.java, "northlight.db")
            // While the app is in early development a changed table layout simply rebuilds the database.
            .fallbackToDestructiveMigration()
            // Screens keep reading while a playlist or guide is being saved (some boxes otherwise make them wait).
            .setJournalMode(androidx.room.RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
            .build()
    }

    /** Only for the screenshot test, which answers web requests itself. Always null in the app. */
    @Volatile var testResponder: Interceptor? = null

    val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .addInterceptor { chain -> testResponder?.intercept(chain) ?: chain.proceed(chain.request()) }
            // Addresses kept for ten minutes, and where providers hand streams over to noted, so
            // channels can be connected to ahead of time (ConnectAhead).
            .dns(app.tvplayer.player.ConnectAhead.dns)
            .addNetworkInterceptor(app.tvplayer.player.ConnectAhead.noteHandOvers)
            // Connections left waiting are kept a little longer than usual, ready for the next channel.
            .connectionPool(okhttp3.ConnectionPool(8, 2, TimeUnit.MINUTES))
            // Where the time goes while a provider answers (for the speed test).
            .eventListenerFactory(app.tvplayer.player.CallSteps)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()
    }

    /** When films and series were added, for "Recently added". */
    val addedDates: AddedDatesStore by lazy { AddedDatesStore(java.io.File(appContext.filesDir, "added")) }
    /** Films the viewer has said the provider names wrongly ("Wrong film?"). */
    val titleFixes: app.tvplayer.data.TitleFixes by lazy { app.tvplayer.data.TitleFixes(appContext, database) }

    val playlists: PlaylistRepository by lazy {
        PlaylistRepository(database, http, scope, addedDates, guideDir = java.io.File(appContext.cacheDir, "guides"), zonesFile = java.io.File(appContext.filesDir, "server-zones.properties"), fixes = titleFixes)
    }

    /** Logos for channels without one (iptv-org). */
    val logoLibrary: LogoLibrary by lazy { LogoLibrary(http, appContext.filesDir) }

    private val channelsMade = lazy {
        // (Fewer of the lists that have been opened are kept in memory on a box with little of it.)
        ChannelsRepository(database, addedDates, logoLibrary, titlesKept = if (app.tvplayer.player.BoxMemory.isSmall(appContext)) 15_000 else 40_000, fixes = titleFixes,
            keptIn = appContext.cacheDir, build = runCatching {
                @Suppress("DEPRECATION")
                appContext.packageManager.getPackageInfo(appContext.packageName, 0).versionCode
            }.getOrDefault(0),
        )
    }
    val channels: ChannelsRepository by channelsMade

    /** Lets go of what can be read again (never making the channels only to do so). */
    fun giveBack() {
        if (channelsMade.isInitialized()) scope.launch { channels.giveBack() }
    }

    val metadata: MetadataRepository by lazy {
        MetadataRepository(database, http, settings, extrasFile = java.io.File(appContext.filesDir, "title-extras.properties"), fixes = titleFixes)
    }

    val updates: UpdateRepository by lazy { UpdateRepository(appContext, http, scope) }

    val subtitles: SubtitlesRepository by lazy { SubtitlesRepository(appContext, http, settings, metadata) }

    val intros: IntroRepository by lazy { IntroRepository(http, metadata, appContext) }

    val watched: WatchedTitles by lazy { WatchedTitles(appContext) }
    val seriesLinks: app.tvplayer.data.SeriesLinks by lazy { app.tvplayer.data.SeriesLinks(appContext) }

    val myList: MyListRepository by lazy { MyListRepository(appContext) }

    val newEpisodes: NewEpisodes by lazy { NewEpisodes(appContext, channels, playlists) }

    /** When series in My list have episodes out today (TVmaze). */
    val airingToday: AiringToday by lazy { AiringToday(appContext, http, metadata) }

    val backup: BackupRepository by lazy { BackupRepository(appContext, database, settings, myList, playlists, titleFixes) }

    /** Sets this box up from another one on the same network. */
    val boxCopy: app.tvplayer.data.BoxCopy by lazy { app.tvplayer.data.BoxCopy(http) }

    val sync: app.tvplayer.data.SyncRepository by lazy { app.tvplayer.data.SyncRepository(appContext, database, myList, channels, titleFixes, http, scope) }

    val channelCheck: ChannelCheckRepository by lazy { ChannelCheckRepository(appContext, database, http, scope) }
    /** Live scores for Sport (ESPN's free feeds). */
    val scores: app.tvplayer.data.ScoresRepository by lazy { app.tvplayer.data.ScoresRepository(http) }

    val homeRows: HomeScreenRows by lazy { HomeScreenRows(appContext) }

    /**
     * A less powerful TV box (such as Chromecast with Google TV, with 2 GB of memory): moving
     * decorations are kept still so the menus and guide stay quick.
     */
    val lowPower: Boolean by lazy {
        val manager = appContext.getSystemService(android.content.Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        val memory = android.app.ActivityManager.MemoryInfo().also(manager::getMemoryInfo)
        // By model, not memory alone: a Shield has 2-3 GB but plenty of power.
        val model = android.os.Build.MODEL.orEmpty()
        manager.isLowRamDevice ||
            model.contains("Chromecast", ignoreCase = true) ||
            memory.totalMem < 1_600L * 1024 * 1024
    }

    /**
     * An NVIDIA Shield: enough graphics power for the snow to keep falling behind the TV guide too.
     * (Other boxes, the Google TV Streamer included, keep it still there so the guide stays smooth.)
     */
    val shield: Boolean by lazy {
        android.os.Build.MANUFACTURER.equals("NVIDIA", ignoreCase = true) ||
            android.os.Build.MODEL.orEmpty().contains("SHIELD", ignoreCase = true)
    }

    /** A link from the Shield's home screen waiting to be opened ("skyfall://resume/…", "skyfall://channel/…"). */
    val openLink = kotlinx.coroutines.flow.MutableStateFlow<android.net.Uri?>(null)
}
