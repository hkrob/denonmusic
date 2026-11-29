package com.denonmusic.app.lyrics

import com.denonmusic.app.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

/** One LRCLIB record, as `/api/get` and `/api/search` return it. [duration] is in seconds. */
@Serializable
data class LrclibRecord(
    val trackName: String? = null,
    val artistName: String? = null,
    val albumName: String? = null,
    val duration: Double? = null,
    val instrumental: Boolean = false,
    val plainLyrics: String? = null,
    val syncedLyrics: String? = null,
)

/**
 * lrclib.net: a free, open lyrics database - no account, no key. Only ever called when the user has
 * switched it on in Settings, since each call sends the playing track's artist, title and album to
 * an outside service. Measured against a random 30 tracks of this library (2026-11-29): a record for
 * 27 of them (a few of those only "instrumental"), 17 with synced lyrics; Plex had 7.
 *
 * `HttpURLConnection` for the same reason as `PlexClient`: `java.net.http` needs API 34.
 */
@Singleton
class LrclibClient @Inject constructor() {

    /**
     * The exact-match lookup: LRCLIB's `get` wants artist, title, album and duration, and matches the
     * duration within a couple of seconds. Null when it has no such record.
     */
    suspend fun get(artist: String, title: String, album: String?, durationSeconds: Long): LrclibRecord? {
        val query = buildList {
            add("artist_name" to artist)
            add("track_name" to title)
            album?.takeIf { it.isNotBlank() }?.let { add("album_name" to it) }
            add("duration" to durationSeconds.toString())
        }
        return request("/api/get", query)?.let { json.decodeFromString<LrclibRecord>(it) }
    }

    /** The fuzzy fallback - see [pickSearchResult] for how little of it is trusted. */
    suspend fun search(artist: String, title: String): List<LrclibRecord> =
        request("/api/search", listOf("artist_name" to artist, "track_name" to title))
            ?.let { json.decodeFromString<List<LrclibRecord>>(it) }
            .orEmpty()

    private suspend fun request(path: String, query: List<Pair<String, String>>): String? = withContext(Dispatchers.IO) {
        val encoded = query.joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, "UTF-8")}" }
        val connection = URL("$BASE_URL$path?$encoded").openConnection() as HttpURLConnection
        connection.connectTimeout = CONNECT_TIMEOUT_MS
        connection.readTimeout = READ_TIMEOUT_MS
        // LRCLIB asks clients to name themselves. App name and version only - nothing about the user.
        connection.setRequestProperty("User-Agent", "DenonMusic/${BuildConfig.VERSION_NAME}")
        connection.setRequestProperty("Accept", "application/json")
        try {
            when (val status = connection.responseCode) {
                in 200..299 -> connection.inputStream.bufferedReader().use { it.readText() }
                404 -> null
                else -> throw LrclibException("LRCLIB returned HTTP $status")
            }
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        private const val BASE_URL = "https://lrclib.net"
        private const val CONNECT_TIMEOUT_MS = 10_000
        private const val READ_TIMEOUT_MS = 15_000

        /** How far a search result's length may be from the playing track's and still count. */
        const val SEARCH_DURATION_TOLERANCE_SECONDS = 3.0

        private val json = Json { ignoreUnknownKeys = true }

        /**
         * Search is fuzzy - in the coverage test it offered a different "Missing You" for a
         * compilation track - so a result only counts if its title is the same (ignoring case) and
         * its length is within [SEARCH_DURATION_TOLERANCE_SECONDS]. With no known length, nothing
         * from search is trusted at all.
         */
        fun pickSearchResult(results: List<LrclibRecord>, title: String, durationSeconds: Long?): LrclibRecord? {
            if (durationSeconds == null || durationSeconds <= 0) return null
            return results
                .filter { it.trackName.equals(title, ignoreCase = true) }
                .filter { it.duration != null && abs(it.duration - durationSeconds) <= SEARCH_DURATION_TOLERANCE_SECONDS }
                .sortedByDescending { it.syncedLyrics != null }
                .firstOrNull()
        }
    }
}

class LrclibException(message: String) : RuntimeException(message)
