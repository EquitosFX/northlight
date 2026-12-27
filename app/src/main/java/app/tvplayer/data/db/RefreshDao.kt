package app.tvplayer.data.db

import androidx.room.Dao
import androidx.room.Query

/**
 * What refreshing a playlist or its TV guide needs beyond adding and removing rows. Queries only: the
 * tables are as they always were. "Blocking" methods are called from background threads during an import.
 */
@Dao
interface RefreshDao {
    /** Removes one kind (live, film or series) of a playlist's rows, leaving the others as they are. */
    @Query("DELETE FROM channels WHERE playlistId = :playlistId AND kind = :kind")
    fun deleteKindBlocking(playlistId: Long, kind: String)

    /** The guide channel each live channel is matched to now, so a refresh can carry the matches over. */
    @Query(
        "SELECT variantKey, MAX(guideId) AS guideId, MAX(epgId) AS epgId FROM channels " +
            "WHERE playlistId = :playlistId AND kind = 'live' AND epgId IS NOT NULL GROUP BY variantKey",
    )
    fun guideMatchesBlocking(playlistId: Long): List<GuideMatch>

    /** Removes some guide channels' programmes, as their new ones are about to be stored. */
    @Query("DELETE FROM programmes WHERE playlistId = :playlistId AND channelGuideId IN (:guideIds)")
    fun deleteProgrammesBlocking(playlistId: Long, guideIds: List<String>)

    /** The guide channels a playlist has programmes for (answered from the index alone). */
    @Query("SELECT DISTINCT channelGuideId FROM programmes WHERE playlistId = :playlistId")
    fun guideChannelsBlocking(playlistId: Long): List<String>

    @Query("SELECT COUNT(*) FROM programmes WHERE playlistId = :playlistId")
    fun programmeCountBlocking(playlistId: Long): Int
}

data class GuideMatch(val variantKey: String, val guideId: String?, val epgId: String?)
