package com.denonmusic.app.lyrics

import com.denonmusic.data.settings.SettingsRepository
import com.denonmusic.plex.PlexApiException
import com.denonmusic.plex.PlexClient
import com.denonmusic.plex.PlexLibraryTrack
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

/** What's playing, as the receiver reports it - all a lyrics lookup has to go on. */
data class LyricsTrack(val title: String, val artist: String, val album: String?)

sealed interface LyricsOutcome {
    data class Found(val lyrics: Lyrics) : LyricsOutcome

    /** LRCLIB knows the track and says it has no words. */
    data object Instrumental : LyricsOutcome

    /** Nothing found. [triedLrclib] tells the UI whether to suggest switching LRCLIB on. */
    data class None(val triedLrclib: Boolean) : LyricsOutcome

    /** Every source that was tried failed outright (unreachable, an HTTP error) rather than missing. */
    data class Failed(val reason: String) : LyricsOutcome
}

/**
 * Finds lyrics for the playing track: Plex first, since nothing leaves the network, then LRCLIB if
 * the user has switched it on and Plex had nothing synced. Never touches the receiver or the audio.
 *
 * Results, "nothing found" included, are kept in a small in-memory cache keyed on the track *and*
 * the settings that decide where to look - the LRCLIB switch and the Plex server and token - so
 * switching LRCLIB on, or setting Plex up, retries a track that was missed before. Not persisted: a Room
 * table would put the search index and browse cache behind a schema migration for little gain.
 */
@Singleton
class LyricsRepository @Inject constructor(
    private val settings: SettingsRepository,
    private val lrclib: LrclibClient,
) {
    private val cacheLock = Mutex()
    private data class CacheKey(val track: LyricsTrack, val lrclibOn: Boolean, val plexUrl: String?, val plexTokenHash: Int)

    private val cache = object : LinkedHashMap<CacheKey, LyricsOutcome>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<CacheKey, LyricsOutcome>) = size > CACHE_SIZE
    }
    private var plexSectionKey: Pair<String, String>? = null

    /**
     * [durationMillis] is asked for only if LRCLIB is reached, and may wait for the receiver to
     * report the new track's length - see `LyricsViewModel` for why the current value can't be
     * trusted straight after a track change. Plex's own figure for a matched track wins over it.
     */
    suspend fun lookup(track: LyricsTrack, durationMillis: suspend () -> Long?): LyricsOutcome {
        val current = settings.settings.first()
        val lrclibOn = current.lrclibEnabled
        val key = CacheKey(track, lrclibOn, current.plexBaseUrl, current.plexToken.hashCode())
        cacheLock.withLock { cache[key] }?.let { return it }

        val failures = mutableListOf<String>()
        val plexClient = current.plexBaseUrl?.takeIf { it.isNotBlank() }?.let { url ->
            current.plexToken?.takeIf { it.isNotBlank() }?.let { PlexClient(url, it) }
        }
        val plex = plexClient?.let { client ->
            try {
                fromPlex(client, current.plexBaseUrl!!, track)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failures += "Plex: ${e.message ?: e.javaClass.simpleName}"
                null
            }
        }

        var lrclibRecord: LrclibRecord? = null
        var durationKnown = true
        if (lrclibOn && plex?.lyrics?.isSynced != true) {
            val seconds = (plex?.durationMillis ?: durationMillis())?.takeIf { it > 0 }?.let { (it + 500) / 1000 }
            durationKnown = seconds != null
            try {
                lrclibRecord = fromLrclib(track, seconds)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failures += "LRCLIB: ${e.message ?: e.javaClass.simpleName}"
            }
        }

        val outcome = choose(plex?.lyrics, lrclibRecord, triedLrclib = lrclibOn)
            .let { if (it is LyricsOutcome.None && failures.isNotEmpty()) LyricsOutcome.Failed(failures.joinToString("; ")) else it }
        // A failure, or a miss that only happened because the length wasn't known yet, is worth
        // retrying next time rather than remembering.
        if (outcome !is LyricsOutcome.Failed && (outcome !is LyricsOutcome.None || durationKnown)) {
            cacheLock.withLock { cache[key] = outcome }
        }
        return outcome
    }

    /** Clears every cached result - for the panel's retry, after Plex settings change. */
    suspend fun clear() = cacheLock.withLock { cache.clear() }

    private class PlexResult(val lyrics: Lyrics?, val durationMillis: Long?)

    private suspend fun fromPlex(client: PlexClient, baseUrl: String, track: LyricsTrack): PlexResult? {
        val section = plexSectionKey?.takeIf { it.first == baseUrl }?.second
            ?: client.musicSectionKey().also { plexSectionKey = baseUrl to it }
        val candidates = rankPlexCandidates(client.findLibraryTracks(section, track.title), track)
        if (candidates.isEmpty()) return null
        var best: Lyrics? = null
        // Duplicates of a track are common here (three copies of one album, five of another), and
        // any copy's lyrics will do - but only some copies have any, so a few are tried.
        for (candidate in candidates.take(MAX_PLEX_CANDIDATES)) {
            val streams = client.lyricStreams(candidate.ratingKey).sortedByDescending { it.timed }
            for (stream in streams) {
                // Plex can go on listing a lyrics stream it no longer serves: one LyricFind stream
                // read fine and then answered 404 an hour later (2026-11-29). Skip it, try the next.
                val text = try {
                    client.lyricText(stream)
                } catch (e: PlexApiException) {
                    if (e.statusCode == HTTP_NOT_FOUND) continue else throw e
                }
                val parsed = LrcParser.parse(text, LyricsSource.Plex) ?: continue
                if (parsed.isSynced) return PlexResult(parsed, candidates.first().durationMs)
                if (best == null) best = parsed
            }
        }
        return PlexResult(best, candidates.first().durationMs)
    }

    private suspend fun fromLrclib(track: LyricsTrack, durationSeconds: Long?): LrclibRecord? {
        if (durationSeconds != null) {
            lrclib.get(track.artist, track.title, track.album, durationSeconds)?.let { return it }
        }
        // Without a length nothing from search can be trusted (see pickSearchResult), so don't send it.
        if (durationSeconds == null) return null
        return LrclibClient.pickSearchResult(lrclib.search(track.artist, track.title), track.title, durationSeconds)
    }

    companion object {
        private const val CACHE_SIZE = 64
        private const val MAX_PLEX_CANDIDATES = 3
        private const val HTTP_NOT_FOUND = 404

        /**
         * Plex tracks that are [track]: same title, and the artist matches either the album artist
         * or (for a compilation) the track's own. Unlike the playlist matcher, several matches are
         * fine - any copy's lyrics will do - so they are ordered rather than refused: the same album
         * first, then those whose length is closest to the first such copy.
         */
        fun rankPlexCandidates(candidates: List<PlexLibraryTrack>, track: LyricsTrack): List<PlexLibraryTrack> {
            val matching = candidates.filter { candidate ->
                candidate.title.equals(track.title, ignoreCase = true) &&
                    (
                        candidate.artist.equals(track.artist, ignoreCase = true) ||
                            candidate.trackArtist.equals(track.artist, ignoreCase = true)
                        )
            }
            val sameAlbum = matching.filter { track.album != null && it.album.equals(track.album, ignoreCase = true) }
            val reference = sameAlbum.firstOrNull()?.durationMs
            return matching.sortedWith(
                compareByDescending<PlexLibraryTrack> { it in sameAlbum }
                    .thenBy { if (reference == null || it.durationMs == null) 0L else abs(it.durationMs!! - reference) },
            )
        }

        /** Synced from either source beats Plex's plain text, which beats LRCLIB's plain text. */
        fun choose(plex: Lyrics?, lrclib: LrclibRecord?, triedLrclib: Boolean): LyricsOutcome {
            if (plex?.isSynced == true) return LyricsOutcome.Found(plex)
            lrclib?.syncedLyrics?.let { LrcParser.parse(it, LyricsSource.Lrclib) }?.takeIf { it.isSynced }
                ?.let { return LyricsOutcome.Found(it) }
            if (plex != null) return LyricsOutcome.Found(plex)
            lrclib?.plainLyrics?.let { LrcParser.parse(it, LyricsSource.Lrclib) }?.let { return LyricsOutcome.Found(it) }
            if (lrclib?.instrumental == true) return LyricsOutcome.Instrumental
            return LyricsOutcome.None(triedLrclib)
        }
    }
}
