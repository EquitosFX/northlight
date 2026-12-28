package app.tvplayer.ui.home

import app.tvplayer.data.db.VodRow
import app.tvplayer.player.VodItem

/** The large panel at the top of Home. */
data class HomeHero(
    val overline: String,
    val title: String,
    val tagline: String?,
    val meta: String?,
    val logo: String?,
    val primaryLabel: String,
    val backdrop: String? = null,
    val onPrimary: () -> Unit,
    val secondaryLabel: String? = null,
    val onSecondary: () -> Unit = {},
)

/** One tile on a Home or Recents rail. Selecting it plays whichever of [vod], [channelKey] or [channelId] is set. */
data class Tile(
    val title: String,
    val caption: String,
    val color: Long,
    val badge: String? = null,
    val progress: Float? = null,
    val channelId: Long? = null,
    /** A live channel by its stable key ("playlistId|variantKey"). */
    val channelKey: String? = null,
    val logo: String? = null,
    val vod: VodItem? = null,
    /** A film or series to open (rather than play), such as a suggestion. */
    val open: VodRow? = null,
    /** For a channel: the category it was picked from, which Up and Down then stay in. */
    val list: String? = null,
    /** For a channel: when the programme in [caption] ends, after which the caption is out of date. */
    val until: Long? = null,
)

/** A titled row of tiles. [id] tells rows apart where two could have the same title (a film and a series of one name). */
data class HomeRail(val title: String, val tiles: List<Tile>, val id: String = title)
