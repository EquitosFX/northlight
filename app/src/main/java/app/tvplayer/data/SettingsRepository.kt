package app.tvplayer.data

import kotlinx.coroutines.flow.first
import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import app.tvplayer.ui.theme.ThemeId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.settingsStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

/** App-wide settings saved on the device. They survive restarts. */
class SettingsRepository(private val context: Context) {

    private val themeKey = stringPreferencesKey("theme")
    private val lastChannelKey = stringPreferencesKey("last_channel")
    private val tmdbKeyKey = stringPreferencesKey("tmdb_key")
    private val omdbKeyKey = stringPreferencesKey("omdb_key")
    private val timeshiftKey = intPreferencesKey("timeshift_minutes")
    private val catchupOffsetKey = intPreferencesKey("catchup_offset_minutes")
    private val autoRefreshKey = intPreferencesKey("auto_refresh_hours")
    private val backupPlayerKey = androidx.datastore.preferences.core.booleanPreferencesKey("backup_player")
    private val smoothResizingKey = androidx.datastore.preferences.core.booleanPreferencesKey("smooth_resizing")

    private val audioDelayKey = intPreferencesKey("audio_delay_ms")
    private val guideTextKey = intPreferencesKey("guide_text_size")
    private val guideLogosKey = androidx.datastore.preferences.core.booleanPreferencesKey("guide_logos")
    private val guideDetailsKey = androidx.datastore.preferences.core.booleanPreferencesKey("guide_details")
    private val categoriesAzKey = androidx.datastore.preferences.core.booleanPreferencesKey("categories_a_to_z")
    private val matchFrameRateKey = androidx.datastore.preferences.core.booleanPreferencesKey("match_frame_rate")
    private val decodeSurroundKey = androidx.datastore.preferences.core.booleanPreferencesKey("decode_surround")
    private val askStillWatchingKey = androidx.datastore.preferences.core.booleanPreferencesKey("ask_still_watching")
    private val linkProvidersKey = androidx.datastore.preferences.core.booleanPreferencesKey("link_providers")
    private val libraryViewKey = androidx.datastore.preferences.core.booleanPreferencesKey("library_view")
    private val startScreenKey = stringPreferencesKey("start_screen")
    private val subtitleLanguageKey = stringPreferencesKey("subtitle_language")
    private val subtitleLookKey = stringPreferencesKey("subtitle_look")
    private val soundLanguageKey = stringPreferencesKey("sound_language")
    private val subtitlesShownKey = stringPreferencesKey("subtitles_shown")
    private val liveIdleHoursKey = intPreferencesKey("live_idle_hours")
    private val osKeyKey = stringPreferencesKey("opensubtitles_key")
    private val osUserKey = stringPreferencesKey("opensubtitles_user")
    private val osPasswordKey = stringPreferencesKey("opensubtitles_password")

    private val glance = context.getSharedPreferences("at_a_glance", Context.MODE_PRIVATE)

    /** The theme as last chosen, without waiting: the first screen is drawn once, in its own colours. */
    val lastTheme: ThemeId get() = ThemeId.fromKey(glance.getString("theme", null))

    val theme: Flow<ThemeId> = context.settingsStore.data.map { prefs ->
        ThemeId.fromKey(prefs[themeKey]).also { if (glance.getString("theme", null) != it.key) glance.edit().putString("theme", it.key).apply() }
    }

    suspend fun setTheme(id: ThemeId) {
        context.settingsStore.edit { prefs -> prefs[themeKey] = id.key }
    }

    /** The channel watched last, so Live TV opens where the viewer left off. */
    val lastChannel: Flow<String?> = context.settingsStore.data.map { prefs -> prefs[lastChannelKey] }

    /** The viewer's own TMDB key; empty when they haven't added one. */
    val tmdbKey: Flow<String> = context.settingsStore.data.map { prefs -> prefs[tmdbKeyKey].orEmpty() }

    /** The viewer's OMDb key, for IMDb, Rotten Tomatoes and Metacritic ratings ("" when none). */
    val omdbKey: Flow<String> = context.settingsStore.data.map { prefs -> prefs[omdbKeyKey].orEmpty() }

    suspend fun setOmdbKey(key: String) {
        context.settingsStore.edit { prefs -> prefs[omdbKeyKey] = key.trim() }
    }

    suspend fun setTmdbKey(key: String) {
        context.settingsStore.edit { prefs -> prefs[tmdbKeyKey] = key.trim() }
    }

    suspend fun setLastChannel(key: String) {
        context.settingsStore.edit { prefs -> prefs[lastChannelKey] = key }
    }

    /** How many minutes of live TV are kept so it can be paused and rewound; 0 turns it off. */
    val timeshiftMinutes: Flow<Int> = context.settingsStore.data.map { prefs -> prefs[timeshiftKey] ?: DEFAULT_TIMESHIFT_MINUTES }

    suspend fun setTimeshiftMinutes(minutes: Int) {
        context.settingsStore.edit { prefs -> prefs[timeshiftKey] = minutes }
    }

    /** Whether the backup player takes over when the normal one can't play a stream. */
    val backupPlayer: Flow<Boolean> = context.settingsStore.data.map { prefs -> prefs[backupPlayerKey] ?: true }

    /**
     * Draw the video as part of the screen (true) rather than on its own layer (false, the usual): no
     * black flashes when the picture changes size or moves, but no HDR, and more work for the box.
     */
    val smoothResizing: Flow<Boolean> = context.settingsStore.data.map { prefs -> prefs[smoothResizingKey] ?: false }

    suspend fun setSmoothResizing(on: Boolean) {
        context.settingsStore.edit { prefs -> prefs[smoothResizingKey] = on }
    }

    suspend fun setBackupPlayer(on: Boolean) {
        context.settingsStore.edit { prefs -> prefs[backupPlayerKey] = on }
    }

    /** How often playlists are refreshed by themselves, in hours (0: never). */
    val autoRefreshHours: Flow<Int> = context.settingsStore.data.map { prefs -> prefs[autoRefreshKey] ?: 24 }

    suspend fun setAutoRefreshHours(hours: Int) {
        context.settingsStore.edit { prefs -> prefs[autoRefreshKey] = hours }
    }

    /** Whether the TV switches to a refresh rate that suits the video (50 Hz for UK channels). */
    val matchFrameRate: Flow<Boolean> = context.settingsStore.data.map { prefs -> prefs[matchFrameRateKey] ?: false }

    /** Surround sound (Dolby and the like) decoded by this box rather than sent to the TV or soundbar as it is. */
    /** Before playing another episode on its own after 90 minutes without a remote press, ask first. */
    val askStillWatching: Flow<Boolean> = context.settingsStore.data.map { prefs -> prefs[askStillWatchingKey] ?: true }

    suspend fun setAskStillWatching(on: Boolean) {
        context.settingsStore.edit { prefs -> prefs[askStillWatchingKey] = on }
    }

    /** The language films, series and channels play their sound in, where they offer it ("" = as the stream sets). */
    val soundLanguage: Flow<String> = context.settingsStore.data.map { prefs -> prefs[soundLanguageKey].orEmpty() }

    suspend fun setSoundLanguage(code: String) {
        context.settingsStore.edit { prefs -> prefs[soundLanguageKey] = code }
    }

    /** Subtitles turned on by themselves in this language where there are some ("" = off unless chosen). */
    val subtitlesShown: Flow<String> = context.settingsStore.data.map { prefs -> prefs[subtitlesShownKey].orEmpty() }

    suspend fun setSubtitlesShown(code: String) {
        context.settingsStore.edit { prefs -> prefs[subtitlesShownKey] = code }
    }

    /** Hours of live TV without a remote press before it stops and asks; 0 = never. */
    val liveIdleHours: Flow<Int> = context.settingsStore.data.map { prefs -> prefs[liveIdleHoursKey] ?: DEFAULT_LIVE_IDLE_HOURS }

    suspend fun setLiveIdleHours(hours: Int) {
        context.settingsStore.edit { prefs -> prefs[liveIdleHoursKey] = hours }
    }

    val decodeSurround: Flow<Boolean> = context.settingsStore.data.map { prefs -> prefs[decodeSurroundKey] ?: false }

    suspend fun setDecodeSurround(on: Boolean) {
        context.settingsStore.edit { prefs -> prefs[decodeSurroundKey] = on }
    }

    /** The same live channel from different playlists joined into one (on unless turned off). */
    val linkProviders: Flow<Boolean> = context.settingsStore.data.map { prefs -> prefs[linkProvidersKey] ?: true }

    suspend fun setLinkProviders(on: Boolean) {
        context.settingsStore.edit { prefs -> prefs[linkProvidersKey] = on }
    }

    /** Films and Series open as a library (featured title and rows) unless the categories view is chosen. */
    val libraryView: Flow<Boolean> = context.settingsStore.data.map { prefs -> prefs[libraryViewKey] ?: true }

    /** Where Skyfall opens: "home" (the usual), "last" (the last channel, playing), "guide", "films" or "series". */
    val startScreen: Flow<String> = context.settingsStore.data.map { prefs ->
        (prefs[startScreenKey] ?: "home").also { if (it != lastStart) glance.edit().putString("start_screen", it).apply() }
    }

    /** [startScreen] as last known, without waiting: Skyfall opens there straight away, not on Home first. */
    val lastStart: String get() = glance.getString("start_screen", null) ?: "home"

    suspend fun setStartScreen(screen: String) {
        context.settingsStore.edit { prefs -> prefs[startScreenKey] = screen }
        glance.edit().putString("start_screen", screen).apply()
    }

    suspend fun setLibraryView(on: Boolean) {
        context.settingsStore.edit { prefs -> prefs[libraryViewKey] = on }
    }

    suspend fun setMatchFrameRate(on: Boolean) {
        context.settingsStore.edit { prefs -> prefs[matchFrameRateKey] = on }
    }

    /** TV guide text and row size: 0 smaller (more channels), 1 standard, 2 larger. */
    val guideTextSize: Flow<Int> = context.settingsStore.data.map { prefs -> prefs[guideTextKey] ?: 1 }

    suspend fun setGuideTextSize(size: Int) {
        context.settingsStore.edit { prefs -> prefs[guideTextKey] = size.coerceIn(0, 2) }
    }

    /** Whether the TV guide shows channel logos. */
    val guideLogos: Flow<Boolean> = context.settingsStore.data.map { prefs -> prefs[guideLogosKey] ?: true }

    suspend fun setGuideLogos(on: Boolean) {
        context.settingsStore.edit { prefs -> prefs[guideLogosKey] = on }
    }

    /** Whether the TV guide shows the highlighted programme's details at the top (off fits more channels). */
    val guideDetails: Flow<Boolean> = context.settingsStore.data.map { prefs -> prefs[guideDetailsKey] ?: true }

    /** The TV guide's categories A to Z (rather than in the playlist's order). */
    val categoriesAtoZ: Flow<Boolean> = context.settingsStore.data.map { prefs -> prefs[categoriesAzKey] ?: false }

    suspend fun setCategoriesAtoZ(on: Boolean) {
        context.settingsStore.edit { prefs -> prefs[categoriesAzKey] = on }
    }

    suspend fun setGuideDetails(on: Boolean) {
        context.settingsStore.edit { prefs -> prefs[guideDetailsKey] = on }
    }

    /** Sound moved against the picture, in milliseconds: positive is later. */
    val audioDelayMs: Flow<Int> = context.settingsStore.data.map { prefs -> prefs[audioDelayKey] ?: 0 }

    suspend fun setAudioDelayMs(ms: Int) {
        context.settingsStore.edit { prefs -> prefs[audioDelayKey] = ms.coerceIn(-MAX_AUDIO_DELAY_MS, MAX_AUDIO_DELAY_MS) }
    }

    /**
     * Minutes added to a programme's times when asking the provider for catch-up. Some providers' clocks
     * are off by an hour or more, which plays the programme before (or after) the one chosen.
     */
    val catchupOffsetMinutes: Flow<Int> = context.settingsStore.data.map { prefs -> prefs[catchupOffsetKey] ?: 0 }

    suspend fun setCatchupOffsetMinutes(minutes: Int) {
        context.settingsStore.edit { prefs -> prefs[catchupOffsetKey] = minutes.coerceIn(-MAX_CATCHUP_OFFSET, MAX_CATCHUP_OFFSET) }
    }

    /**
     * Every setting as text ("s:" text, "i:" whole number, "l:" long number, "b:" yes/no), for backups.
     * The last channel watched is left out, as it belongs to this device's playlists.
     */
    suspend fun exportAll(): Map<String, String> = context.settingsStore.data.first().asMap().mapNotNull { (key, value) ->
        if (key.name == "last_channel") return@mapNotNull null
        val text = when (value) {
            is String -> "s:$value"
            is Int -> "i:$value"
            is Long -> "l:$value"
            is Boolean -> "b:$value"
            else -> return@mapNotNull null
        }
        key.name to text
    }.toMap()

    /** Restores settings from [exportAll]'s form. Unknown or malformed entries are skipped. */
    suspend fun importAll(values: Map<String, String>) {
        context.settingsStore.edit { prefs ->
            values.forEach { (name, text) ->
                val value = text.drop(2)
                when (text.take(2)) {
                    "s:" -> prefs[androidx.datastore.preferences.core.stringPreferencesKey(name)] = value
                    "i:" -> value.toIntOrNull()?.let { prefs[intPreferencesKey(name)] = it }
                    "l:" -> value.toLongOrNull()?.let { prefs[androidx.datastore.preferences.core.longPreferencesKey(name)] = it }
                    "b:" -> prefs[androidx.datastore.preferences.core.booleanPreferencesKey(name)] = value == "true"
                }
            }
        }
    }

    /** The language subtitles are searched for in, as an OpenSubtitles code. */
    /** How subtitles look: the box behind them (or a Netflix-style shadow), size, typeface and colour. */
    val subtitleLook: Flow<SubtitleLook> = context.settingsStore.data.map { prefs -> SubtitleLook.decode(prefs[subtitleLookKey]) }

    suspend fun setSubtitleLook(look: SubtitleLook) {
        context.settingsStore.edit { prefs -> prefs[subtitleLookKey] = look.encode() }
    }

    val subtitleLanguage: Flow<String> = context.settingsStore.data.map { prefs -> prefs[subtitleLanguageKey] ?: "en" }

    suspend fun setSubtitleLanguage(code: String) {
        context.settingsStore.edit { prefs -> prefs[subtitleLanguageKey] = code }
    }

    /** The viewer's OpenSubtitles API key, and optional account (which raises the daily download limit). */
    val openSubtitles: Flow<OpenSubtitlesAccount> = context.settingsStore.data.map { prefs ->
        OpenSubtitlesAccount(prefs[osKeyKey].orEmpty(), prefs[osUserKey].orEmpty(), prefs[osPasswordKey].orEmpty())
    }

    suspend fun setOpenSubtitles(account: OpenSubtitlesAccount) {
        context.settingsStore.edit { prefs ->
            prefs[osKeyKey] = account.apiKey.trim()
            prefs[osUserKey] = account.username.trim()
            prefs[osPasswordKey] = account.password
        }
    }

    companion object {
        const val DEFAULT_TIMESHIFT_MINUTES = 30
        const val MAX_CATCHUP_OFFSET = 12 * 60
        const val MAX_AUDIO_DELAY_MS = 1_000
        const val DEFAULT_LIVE_IDLE_HOURS = 4

        /** Languages offered for sound and subtitles: code to name. */
        val LANGUAGES = listOf(
            "en" to "English", "es" to "Spanish", "fr" to "French", "de" to "German", "it" to "Italian",
            "pt" to "Portuguese", "pl" to "Polish", "nl" to "Dutch", "tr" to "Turkish", "ar" to "Arabic",
            "hi" to "Hindi", "ur" to "Urdu",
        )
    }
}

/** How subtitles look on screen. */
data class SubtitleLook(
    /**
     * "netflix": a soft shadow and the faintest outline, no box (as Netflix); "box": on a dark box;
     * "shadow": a firmer drop shadow; "outline": a dark outline; "plain": nothing behind the text.
     */
    val style: String = "box",
    /** Percent of the standard size. */
    val size: Int = 100,
    /** One of [FONTS]' keys. */
    val font: String = "roboto_medium",
    /** "white", "yellow" or "grey". */
    val colour: String = "white",
    /** How strong the shadow or outline is: 1 soft, 2 normal, 3 strong. */
    val edge: Int = 2,
    /** How dark the box is, in percent (box style only). */
    val boxOpacity: Int = 60,
    /** How far up from the bottom: 0 low, 1 normal, 2 higher, 3 highest. */
    val lift: Int = 1,
) {
    fun encode() = "v2;style=$style;size=$size;font=$font;colour=$colour;edge=$edge;box=$boxOpacity;lift=$lift"

    companion object {
        /** Closest to Netflix: Inter (much like Netflix Sans), white, a soft shadow, no box. */
        val NETFLIX = SubtitleLook(style = "netflix", size = 100, font = "inter", colour = "white", edge = 2, lift = 1)

        /** The typefaces on offer: key to the name shown. */
        val FONTS = listOf(
            "inter" to "Inter (Netflix-like)",
            "inter_semibold" to "Inter Semibold",
            "roboto_medium" to "Roboto",
            "roboto_bold" to "Roboto Bold",
            "open_sans" to "Open Sans",
            "source_sans" to "Source Sans",
            "lato" to "Lato Bold",
            "condensed" to "Condensed",
            "figtree" to "Figtree",
            "serif" to "Serif",
            "mono" to "Typewriter",
            "casual" to "Casual",
        )

        fun decode(text: String?): SubtitleLook {
            if (text == null) return SubtitleLook()
            if (text.startsWith("v2;")) {
                val values = text.removePrefix("v2;").split(';').mapNotNull { part ->
                    part.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] }
                }.toMap()
                val base = SubtitleLook()
                return SubtitleLook(
                    style = values["style"] ?: base.style,
                    size = values["size"]?.toIntOrNull()?.coerceIn(60, 200) ?: base.size,
                    font = values["font"]?.takeIf { key -> FONTS.any { it.first == key } } ?: base.font,
                    colour = values["colour"] ?: base.colour,
                    edge = values["edge"]?.toIntOrNull()?.coerceIn(1, 3) ?: base.edge,
                    boxOpacity = values["box"]?.toIntOrNull()?.coerceIn(20, 100) ?: base.boxOpacity,
                    lift = values["lift"]?.toIntOrNull()?.coerceIn(0, 3) ?: base.lift,
                )
            }
            // The first version: style|size|font|colour.
            val parts = text.split('|')
            if (parts.size != 4) return SubtitleLook()
            return SubtitleLook(
                style = parts[0],
                size = parts[1].toIntOrNull()?.coerceIn(60, 200) ?: 100,
                font = when (parts[2]) {
                    "bold" -> "roboto_bold"
                    "serif" -> "serif"
                    else -> "roboto_medium"
                },
                colour = parts[3],
            )
        }
    }
}

data class OpenSubtitlesAccount(val apiKey: String, val username: String, val password: String)
