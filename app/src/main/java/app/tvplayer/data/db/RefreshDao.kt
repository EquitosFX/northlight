package app.tvplayer.data.db

import androidx.room.Dao
import androidx.room.Query

/**
 * What refreshing a playlist or its TV guide needs beyond adding and removing rows. Queries only: the
 * tables are as they always were. "Blocking" methods are called from background threads during an import.
 */
@Dao
interface RefreshDao {
    /** How many of each kind (live, film or series) a playlist has, and how many of those have a category (from the index alone). */
    @Query("SELECT kind, COUNT(*) AS count, COUNT(groupName) AS categorised FROM channels WHERE playlistId = :playlistId GROUP BY kind")
    fun kindCountsBlocking(playlistId: Long): List<KindCount>

    /** The last row stored; an import's own rows all come after it (row numbers are never reused). */
    @Query("SELECT COALESCE(MAX(id), 0) FROM channels")
    fun newestIdBlocking(): Long

    /** Removes one kind of a playlist's rows from before an import, once its new ones are in. */
    @Query("DELETE FROM channels WHERE playlistId = :playlistId AND kind = :kind AND id <= :lastOldId")
    fun deleteOldBlocking(playlistId: Long, kind: String, lastOldId: Long)

    /** Removes what an import has stored of one kind, leaving the rows from before as they are. */
    @Query("DELETE FROM channels WHERE playlistId = :playlistId AND kind = :kind AND id > :lastOldId")
    fun deleteNewBlocking(playlistId: Long, kind: String, lastOldId: Long)

    /** What the added date of each of a playlist's films or series is kept under. */
    @Query(
        "SELECT id, playlistId, kind, remoteId, CASE WHEN remoteId IS NULL THEN url ELSE '' END AS url FROM channels " +
            "WHERE playlistId = :playlistId AND kind = :kind",
    )
    fun addedKeysBlocking(playlistId: Long, kind: String): List<AddedKeyRow>

    /**
     * The guide channel each live channel is matched to now (null where none was found), by the channel's key
     * and the playlist's own guide id for it, so a refresh can carry the matches over.
     */
    @Query("SELECT DISTINCT variantKey, guideId, epgId FROM channels WHERE playlistId = :playlistId AND kind = 'live'")
    fun guideMatchesBlocking(playlistId: Long): List<GuideMatch>

    /** Removes some guide channels' programmes, as their new ones are about to be stored. */
    @Query("DELETE FROM programmes WHERE playlistId = :playlistId AND channelGuideId IN (:guideIds)")
    fun deleteProgrammesBlocking(playlistId: Long, guideIds: List<String>)

    /** Removes some guide channels' programmes that ended before [before]. */
    @Query("DELETE FROM programmes WHERE playlistId = :playlistId AND channelGuideId IN (:guideIds) AND stop <= :before")
    fun deletePastBlocking(playlistId: Long, guideIds: List<String>, before: Long)

    /** The guide channels with something still to come at [time] (from the index alone). */
    @Query("SELECT DISTINCT channelGuideId FROM programmes WHERE playlistId = :playlistId AND start > :time")
    fun guideChannelsAfterBlocking(playlistId: Long, time: Long): List<String>

    /** When some programme starts after [time], or null when a playlist's guide has run out (or was never there). */
    @Query("SELECT start FROM programmes WHERE playlistId = :playlistId AND start > :time LIMIT 1")
    fun nextProgrammeBlocking(playlistId: Long, time: Long): Long?

    /** The guide channels a playlist has programmes for (answered from the index alone). */
    @Query("SELECT DISTINCT channelGuideId FROM programmes WHERE playlistId = :playlistId")
    fun guideChannelsBlocking(playlistId: Long): List<String>

    @Query("SELECT COUNT(*) FROM programmes WHERE playlistId = :playlistId")
    fun programmeCountBlocking(playlistId: Long): Int
}

data class GuideMatch(val variantKey: String, val guideId: String?, val epgId: String?)

data class KindCount(val kind: String, val count: Int, val categorised: Int)
