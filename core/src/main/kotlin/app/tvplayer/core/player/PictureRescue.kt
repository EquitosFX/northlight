package app.tvplayer.core.player

/**
 * What to do about a film or episode whose sound plays but whose picture doesn't (a black screen),
 * each step tried once before the next.
 */
object PictureRescue {
    enum class Step {
        /** Play its Dolby Vision as ordinary HDR: most of it carries a normal HDR picture too. */
        PLAIN_DOLBY,

        /** Hand it to the second player (VLC's engine). */
        BACKUP_PLAYER,

        /** Another copy of the same title, or if there's none, say what's wrong. */
        OTHER_COPY,
    }

    fun next(
        dolbyProfile: Int?,
        /** Whether that kind of Dolby Vision is being played as ordinary HDR already. */
        alreadyPlain: Boolean,
        backupReady: Boolean,
        fourK: Boolean,
        /** Whether this box's video chip can show 4K at all (a Chromecast HD can't, in any player). */
        boxShowsFourK: Boolean,
        otherCopies: Int,
    ): Step = when {
        dolbyProfile in WITH_ORDINARY_PICTURE && !alreadyPlain -> Step.PLAIN_DOLBY
        fourK && !boxShowsFourK && otherCopies > 0 -> Step.OTHER_COPY
        oddColoursInBackup(dolbyProfile) && otherCopies > 0 -> Step.OTHER_COPY
        backupReady -> Step.BACKUP_PLAYER
        else -> Step.OTHER_COPY
    }

    /**
     * Dolby Vision the backup player shows in the wrong colours (green and purple): there's no ordinary
     * picture in profile 5, and VLC doesn't know how to turn it into one. A picture showing isn't a success.
     */
    fun oddColoursInBackup(dolbyProfile: Int?): Boolean = dolbyProfile == 5

    /** The profile from a format's codec name: 7 for "dvhe.07.06", 8 for "hev1.08.06". Null if it isn't Dolby Vision. */
    fun dolbyProfile(mime: String?, codecs: String?): Int? =
        if (mime != "video/dolby-vision") null else PROFILE.find(codecs.orEmpty())?.groupValues?.get(1)?.toIntOrNull()

    /** Kinds of Dolby Vision whose main picture is ordinary HDR10 (or HLG). Profile 5's isn't: its colours come out wrong. */
    val WITH_ORDINARY_PICTURE = setOf(4, 7, 8)

    private val PROFILE = Regex("^[a-z0-9]{4}\\.(\\d{1,2})")
}

/**
 * Counts how long something has played with sound but no picture. Interruptions (a skip, a pause to
 * load) don't start the count again: they used to, so a film whose stuck picture was being nudged
 * every few seconds sat black for ever.
 */
class DarkTime(private val limitMillis: Long) {
    var played = 0L
        private set

    /** Another [millis] went by; true once it's been dark too long. */
    fun passed(millis: Long, playing: Boolean, limit: Long = limitMillis): Boolean {
        if (playing) played += millis
        return played >= limit
    }
}
