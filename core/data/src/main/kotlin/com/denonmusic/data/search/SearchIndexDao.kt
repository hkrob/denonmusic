package com.denonmusic.data.search

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction

@Dao
interface SearchIndexDao {

    /**
     * [needle] is matched pre-lowercased against [SearchIndexEntity.nameLower], and against
     * artist/album as the receiver sent them; `LIKE` ignores ASCII case by itself.
     *
     * [needle] is a pattern: pass anything a person typed through [likeLiteral] first.
     */
    @Query(
        "SELECT * FROM search_index WHERE " +
            "nameLower LIKE '%' || :needle || '%' ESCAPE '\\' " +
            "OR (artist IS NOT NULL AND artist LIKE '%' || :needle || '%' ESCAPE '\\') " +
            "OR (album IS NOT NULL AND album LIKE '%' || :needle || '%' ESCAPE '\\') " +
            "ORDER BY name COLLATE NOCASE LIMIT :limit",
    )
    suspend fun search(needle: String, limit: Int = 200): List<SearchIndexEntity>

    /** Finds [text] as written: `%` and `_` are characters in a title ("100%"), not wildcards. */
    suspend fun searchText(text: String, limit: Int = 200): List<SearchIndexEntity> = search(likeLiteral(text), limit)

    /**
     * Exact (case-insensitive) match for resolving one already-known track - used to map a Plex
     * playlist item (artist/album/title from Plex's own API) onto this app's queueable HEOS target;
     * see the app's `PlaylistRepository`. [artist]/[album] are optional: a track Plex didn't report
     * either for still matches on title alone, at the cost of being more likely to match the wrong
     * row when two different tracks share an exact title - there is no duration column here to break
     * that tie with (nothing has needed one before this; see [SearchIndexEntity]).
     */
    @Query(
        "SELECT * FROM search_index WHERE isTrack = 1 AND nameLower = :nameLower " +
            "AND (:artist IS NULL OR artist = :artist COLLATE NOCASE) " +
            "AND (:album IS NULL OR album = :album COLLATE NOCASE)",
    )
    suspend fun findTrack(nameLower: String, artist: String?, album: String?): List<SearchIndexEntity>

    @Query("SELECT COUNT(*) FROM search_index")
    suspend fun count(): Int

    @Query("SELECT MAX(indexedAt) FROM search_index")
    suspend fun lastIndexedAt(): Long?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(rows: List<SearchIndexEntity>)

    @Query("DELETE FROM search_index")
    suspend fun clear()

    /**
     * Swaps the whole index in one transaction, so a reader never sees a half-replaced table - the
     * old rows stay searchable right up until the new ones are all in.
     */
    @Transaction
    suspend fun replaceAll(rows: List<SearchIndexEntity>) {
        clear()
        insertAll(rows)
    }
}

/** Escapes `LIKE`'s wildcards, for a query with `ESCAPE '\'`. */
internal fun likeLiteral(text: String): String = text.replace(Regex("""[\\%_]""")) { "\\" + it.value }
