package app.tvplayer.data.db

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

/**
 * Methods ending in "Blocking" do their work on the calling thread. They are only ever called
 * from background threads during an import, where the parsers hand rows over one at a time.
 */
@Dao
interface PlaylistDao {
    @Query("SELECT * FROM playlists ORDER BY addedAt")
    fun observeAll(): Flow<List<PlaylistEntity>>

    @Query("SELECT * FROM playlists ORDER BY addedAt")
    fun getAllBlocking(): List<PlaylistEntity>

    @Query("SELECT * FROM playlists WHERE id = :id")
    fun getBlocking(id: Long): PlaylistEntity?

    /**
     * Changes whenever a playlist is added, removed, refreshed or has its TV guide downloaded again (the
     * only times the channels change). Reading the few playlists is instant, unlike counting channels.
     */
    @Query(
        "SELECT COUNT(*) AS count, COALESCE(SUM(id * 1000003 + COALESCE(refreshedAt, 0) + COALESCE(guideRefreshedAt, 0) * 7), 0) AS maxId " +
            "FROM playlists",
    )
    fun stampBlocking(): LiveStamp

    @Insert
    fun insertBlocking(playlist: PlaylistEntity): Long

    @Update
    fun updateBlocking(playlist: PlaylistEntity)

    @Query("DELETE FROM playlists WHERE id = :id")
    fun deleteBlocking(id: Long)

    /** Titles in these playlists have changed names: whatever was read from them is out of date, as after a refresh. */
    @Query("UPDATE playlists SET refreshedAt = COALESCE(refreshedAt, 0) + 1 WHERE id IN (:ids)")
    suspend fun touch(ids: List<Long>)
}

/** The few columns the channel list needs, so a large playlist loads quickly. */
data class LiveRow(
    val id: Long,
    val playlistId: Long,
    val baseName: String,
    val variantKey: String,
    val quality: Int,
    val isBackup: Boolean,
    val logo: String?,
    val groupName: String?,
    val number: Int?,
    val epgId: String?,
    val catchupDays: Int?,
    val position: Int,
)

/** Changes whenever live channels are added, removed or re-imported. */
data class LiveStamp(val count: Int, val maxId: Long?)

/** A film or series for the browse screens. */
data class VodRow(
    val id: Long,
    val playlistId: Long,
    val kind: String,
    val name: String,
    val variantKey: String,
    val logo: String?,
    val url: String,
    val remoteId: Long?,
    val userAgent: String?,
    val referrer: String?,
)

/** A film or series by name alone. */
data class VodName(val id: Long, val playlistId: Long, val name: String, val remoteId: Long?)

data class GroupCount(val groupName: String?, val count: Int)

/** One playlist's share of a category, and its first title there (they're stored in the playlist's order). */
data class PlaylistGroup(val playlistId: Long, val groupName: String?, val count: Int, val firstId: Long)

/** A channel, film or series name, for searching. */
data class SearchName(val id: Long, val kind: String, val name: String)

/** A film's or series' name, for the library's index of them. */
data class TitleName(val id: Long, val kind: String, val name: String, val remoteId: Long?)

/** A film or series' id and what its added date is kept under. */
data class AddedKeyRow(val id: Long, val playlistId: Long, val kind: String, val remoteId: Long?, val url: String)

/** An episode an M3U playlist lists by itself, for counting shows. */
data class EpisodeRow(val playlistId: Long, val name: String, val groupName: String?)

/**
 * Every playlist, named. It changes nothing about what's found, but the tables' indexes begin with the
 * playlist: with it, a category (or a title, or a guide channel) is looked up directly, where without it
 * every film and series in every playlist was gone through first. (A category of a big library: 12 times quicker.)
 */
private const val IN_PLAYLISTS = "playlistId IN (SELECT id FROM playlists) AND"

/** As much of a programme as finding sport needs: descriptions are most of a guide's size. */
data class SportRow(
    val id: Long,
    val playlistId: Long,
    val channelGuideId: String,
    val start: Long,
    val stop: Long,
    val title: String,
    val category: String?,
)

data class ProgrammeDescription(val id: Long, val description: String?)

/** One live channel (all its quality copies together), for matching against a guide. */
data class MatchRow(val variantKey: String, val name: String, val guideId: String?)

@Dao
interface ChannelDao {
    @Insert
    fun insertAllBlocking(rows: List<ChannelEntity>)

    @Query("DELETE FROM channels WHERE playlistId = :playlistId")
    fun deleteForPlaylistBlocking(playlistId: Long)

    /** Removes up to [limit] of a playlist's rows; how many went. */
    @Query("DELETE FROM channels WHERE id IN (SELECT id FROM channels WHERE playlistId = :playlistId LIMIT :limit)")
    fun deleteBatchBlocking(playlistId: Long, limit: Int): Int

    /** The numbers of every row of [kind], in no order: answered from the index alone. */
    @Query("SELECT id FROM channels WHERE $IN_PLAYLISTS kind = :kind")
    fun idsBlocking(kind: String): List<Long>

    /** The live channels numbered from [first] to [last]. */
    @Query(
        "SELECT id, playlistId, baseName, variantKey, quality, isBackup, logo, groupName, number, epgId, catchupDays, position " +
            "FROM channels WHERE id BETWEEN :first AND :last AND kind = 'live' ORDER BY id",
    )
    fun liveRowsBlocking(first: Long, last: Long): List<LiveRow>

    @Query("SELECT * FROM channels WHERE id = :id")
    fun getBlocking(id: Long): ChannelEntity?

    /** A channel's copies, in one read. */
    @Query("SELECT * FROM channels WHERE id IN (:ids)")
    fun getAllBlocking(ids: List<Long>): List<ChannelEntity>

    @Query("SELECT COUNT(*) AS count, MAX(id) AS maxId FROM channels WHERE kind = 'live'")
    fun liveStampBlocking(): LiveStamp

    @Query(
        "SELECT variantKey, MIN(baseName) AS name, MAX(guideId) AS guideId FROM channels " +
            "WHERE playlistId = :playlistId AND kind = 'live' GROUP BY variantKey",
    )
    fun matchRowsBlocking(playlistId: Long): List<MatchRow>

    /** Each playlist's categories, answered from the index alone (no title is read). */
    @Query(
        "SELECT playlistId, groupName, COUNT(*) AS count, MIN(id) AS firstId FROM channels " +
            "WHERE $IN_PLAYLISTS kind = :kind GROUP BY playlistId, groupName",
    )
    suspend fun groupsByPlaylist(kind: String): List<PlaylistGroup>

    @Query(
        "SELECT id, playlistId, kind, name, variantKey, logo, url, remoteId, userAgent, referrer FROM channels " +
            "WHERE $IN_PLAYLISTS kind = :kind AND groupName IS :group ORDER BY playlistId, position",
    )
    suspend fun inGroup(kind: String, group: String?): List<VodRow>

    /**
     * Just enough of every film or series to look up when it was added: the provider's id, or the address
     * where there's no id. In the order they were stored (the playlist's), which needs no sorting, by the page.
     */
    @Query(
        "SELECT id, playlistId, kind, remoteId, CASE WHEN remoteId IS NULL THEN url ELSE '' END AS url FROM channels " +
            "WHERE id > :after AND kind = :kind ORDER BY id LIMIT :limit",
    )
    suspend fun addedKeys(kind: String, after: Long, limit: Int): List<AddedKeyRow>

    /** The names in a category, in order: all that's needed to work out what it shows. */
    @Query("SELECT id, playlistId, name, remoteId FROM channels WHERE $IN_PLAYLISTS kind = :kind AND groupName IS :group ORDER BY playlistId, position")
    suspend fun namesInGroup(kind: String, group: String?): List<VodName>

    @Query("SELECT id, playlistId, kind, name, variantKey, logo, url, remoteId, userAgent, referrer FROM channels WHERE id IN (:ids)")
    suspend fun vodRows(ids: List<Long>): List<VodRow>

    /** Films or series whose names say 4K (or UHD, 2160p), newest stored first: the library's "In 4K" row. */
    @Query(
        "SELECT id, playlistId, kind, name, variantKey, logo, url, remoteId, userAgent, referrer FROM channels " +
            "WHERE kind = :kind AND (name LIKE '%4K%' OR name LIKE '%UHD%' OR name LIKE '%2160%') ORDER BY id DESC LIMIT 600",
    )
    suspend fun fourK(kind: String): List<VodRow>

    /**
     * The names of entries numbered from [first] to [last] that are listed episode by episode (M3U), which need
     * gathering into shows to be counted; Xtream series are whole.
     */
    @Query("SELECT playlistId, name, groupName FROM channels WHERE id BETWEEN :first AND :last AND kind = :kind AND remoteId IS NULL")
    fun episodeNamesBlocking(kind: String, first: Long, last: Long): List<EpisodeRow>

    /** Names containing the search text: live channels first, then films, then series; shorter names first. */
    @Query(
        "SELECT id, playlistId, kind, name, variantKey, logo, url, remoteId, userAgent, referrer FROM channels " +
            "WHERE name LIKE :pattern ESCAPE '\\' " +
            "ORDER BY CASE kind WHEN 'live' THEN 0 WHEN 'movie' THEN 1 ELSE 2 END, LENGTH(name) LIMIT 300",
    )
    suspend fun search(pattern: String): List<VodRow>

    /**
     * Every name, for searching in memory (see ChannelsRepository.search), in the order they were stored. By the
     * page: Android gives a long answer 2 MB at a time, and starts it from the beginning again for each.
     */
    @Query("SELECT id, kind, name FROM channels WHERE id > :after ORDER BY id LIMIT :limit")
    fun searchNamesBlocking(after: Long, limit: Int): List<SearchName>

    @Query("SELECT id, kind, name, remoteId FROM channels WHERE id > :after AND kind IN ('movie', 'series') ORDER BY id LIMIT :limit")
    suspend fun titleNames(after: Long, limit: Int): List<TitleName>

    /** Films or series by their stream addresses, to find saved titles again (reading through every title, once). */
    @Query(
        "SELECT id, playlistId, kind, name, variantKey, logo, url, remoteId, userAgent, referrer FROM channels " +
            "WHERE url IN (:urls) ORDER BY id",
    )
    suspend fun vodByUrls(urls: List<String>): List<VodRow>

    /** A film or series by name, through the name's key ([app.tvplayer.core.channels.ChannelVariants.keyOf]), which finds it at once. */
    @Query(
        "SELECT id, playlistId, kind, name, variantKey, logo, url, remoteId, userAgent, referrer FROM channels " +
            "WHERE $IN_PLAYLISTS variantKey = :key AND kind = :kind AND name = :name",
    )
    suspend fun vodByKey(kind: String, key: String, name: String): List<VodRow>

    /** Another name for copies of a film ([app.tvplayer.data.TitleFixes]). */
    @Query("UPDATE channels SET name = :name, baseName = :name, variantKey = :key WHERE id IN (:ids)")
    suspend fun rename(ids: List<Long>, name: String, key: String)

    /** Every series entry in a playlist; M3U playlists list one per episode. */
    @Query(
        "SELECT id, playlistId, kind, name, variantKey, logo, url, remoteId, userAgent, referrer FROM channels " +
            "WHERE kind = 'series' AND playlistId = :playlistId ORDER BY position",
    )
    suspend fun seriesEntries(playlistId: Long): List<VodRow>

    @Query("SELECT COUNT(*) FROM channels WHERE kind IN ('movie', 'series')")
    suspend fun vodCount(): Int

    /** Changes whenever a playlist is loaded again (its titles are put back with new numbers). */
    @Query("SELECT COALESCE(MAX(id), 0) FROM channels")
    suspend fun newestId(): Long

    @Query("UPDATE channels SET epgId = :epgId WHERE playlistId = :playlistId AND variantKey = :variantKey")
    fun setEpgIdBlocking(playlistId: Long, variantKey: String, epgId: String?)

    @Query("SELECT * FROM channels WHERE kind = 'live' ORDER BY playlistId, position LIMIT :limit")
    fun observeFirstLive(limit: Int): Flow<List<ChannelEntity>>
}

@Dao
interface ProgrammeDao {
    @Insert
    fun insertAllBlocking(rows: List<ProgrammeEntity>)

    @Query("DELETE FROM programmes WHERE playlistId = :playlistId")
    fun deleteForPlaylistBlocking(playlistId: Long)

    /** Removes up to [limit] of a playlist's programmes; how many went. */
    @Query("DELETE FROM programmes WHERE id IN (SELECT id FROM programmes WHERE playlistId = :playlistId LIMIT :limit)")
    fun deleteBatchBlocking(playlistId: Long, limit: Int): Int

    /** Changes whenever a TV guide is downloaded again (ids are never reused). */
    @Query("SELECT COALESCE(MAX(id), 0) FROM programmes")
    fun stampBlocking(): Long

    /** Programmes on one guide channel that overlap the time from [from] to [to]. */
    @Query(
        "SELECT * FROM programmes WHERE playlistId = :playlistId AND channelGuideId = :guideId " +
            "AND stop > :from AND start < :to ORDER BY start",
    )
    suspend fun inRange(playlistId: Long, guideId: String, from: Long, to: Long): List<ProgrammeEntity>

    /**
     * Programmes whose title matches [pattern] in a time range: those on at [now] or to come, soonest first, then
     * those over, latest first. Only ones that ended by [endedBy].
     */
    @Query(
        "SELECT * FROM programmes WHERE stop > :from AND start < :to AND stop <= :endedBy AND title LIKE :pattern ESCAPE '\\' " +
            "ORDER BY stop <= :now, CASE WHEN stop > :now THEN start ELSE -start END, id LIMIT 500",
    )
    suspend fun titled(pattern: String, from: Long, to: Long, now: Long, endedBy: Long): List<ProgrammeEntity>

    /** What's on at [now] on several of a playlist's guide channels, in one go. */
    @Query("SELECT * FROM programmes WHERE playlistId = :playlistId AND channelGuideId IN (:guideIds) AND stop > :now AND start <= :now")
    suspend fun onNow(playlistId: Long, guideIds: List<String>, now: Long): List<ProgrammeEntity>

    /** Programmes that may be sport: a sport genre, two sides ("v"), or marked live. By the page, in the order stored. */
    @Query(
        "SELECT id, playlistId, channelGuideId, start, stop, title, category FROM programmes " +
            "WHERE id > :after AND stop > :from AND start < :to AND (category LIKE '%sport%' " +
            "OR title LIKE '% v %' OR title LIKE '% vs %' OR title LIKE 'live %' OR title LIKE 'live:%' OR title LIKE '%: live %') " +
            "ORDER BY id LIMIT :limit",
    )
    suspend fun sportCandidates(from: Long, to: Long, after: Long, limit: Int): List<SportRow>

    /** Everything on some guide channels (a few at a time) in a time range. */
    @Query(
        "SELECT id, playlistId, channelGuideId, start, stop, title, category FROM programmes " +
            "WHERE $IN_PLAYLISTS channelGuideId IN (:guideIds) AND stop > :from AND start < :to",
    )
    suspend fun onChannels(guideIds: List<String>, from: Long, to: Long): List<SportRow>

    @Query("SELECT id, description FROM programmes WHERE id IN (:ids)")
    suspend fun descriptions(ids: List<Long>): List<ProgrammeDescription>
}

@Dao
interface ProgressDao {
    @Query("SELECT * FROM progress ORDER BY updatedAt DESC LIMIT 20")
    fun observeRecent(): Flow<List<ProgressEntity>>

    @Query("SELECT * FROM progress WHERE url IN (:urls)")
    suspend fun getAll(urls: List<String>): List<ProgressEntity>

    @Query("SELECT * FROM progress WHERE url = :url")
    suspend fun get(url: String): ProgressEntity?

    @Query("SELECT * FROM progress")
    suspend fun all(): List<ProgressEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun save(progress: ProgressEntity)

    @Query("DELETE FROM progress WHERE url = :url")
    suspend fun delete(url: String)
}

@Dao
interface FavouriteDao {
    @Query("SELECT key FROM favourites ORDER BY addedAt")
    fun observeKeys(): Flow<List<String>>

    @Query("SELECT key FROM favourites ORDER BY addedAt")
    suspend fun allKeys(): List<String>

    @Query("SELECT COUNT(*) FROM favourites WHERE key = :key")
    suspend fun count(key: String): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun add(favourite: FavouriteEntity)

    @Query("DELETE FROM favourites WHERE key = :key")
    suspend fun remove(key: String)
}

@Dao
interface MetadataDao {
    @Query("SELECT * FROM metadata WHERE cacheKey = :key")
    suspend fun get(key: String): MetadataEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun save(entry: MetadataEntity)
}

@Dao
interface HistoryDao {
    @Query("DELETE FROM history WHERE `key` = :key")
    suspend fun remove(key: String)

    @Query("SELECT * FROM history ORDER BY watchedAt DESC LIMIT 20")
    fun observeRecent(): Flow<List<HistoryEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun save(entry: HistoryEntity)
}

@Database(
    entities = [
        PlaylistEntity::class,
        ChannelEntity::class,
        ProgrammeEntity::class,
        ProgressEntity::class,
        FavouriteEntity::class,
        MetadataEntity::class,
        HistoryEntity::class,
    ],
    version = 7,
    exportSchema = false,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun playlists(): PlaylistDao
    abstract fun channels(): ChannelDao
    abstract fun programmes(): ProgrammeDao
    abstract fun progress(): ProgressDao
    abstract fun favourites(): FavouriteDao
    abstract fun metadata(): MetadataDao
    abstract fun history(): HistoryDao
    abstract fun refresh(): RefreshDao
}
