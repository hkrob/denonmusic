package com.denonmusic.plex

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** One Plex playlist, as returned by `GET /playlists`. */
data class PlexPlaylist(val ratingKey: String, val title: String, val itemCount: Int)

/**
 * One track inside a playlist, as returned by `GET /playlists/{ratingKey}/items`, in playlist
 * order - Plex's own order, which [PlexClient] does not re-sort.
 */
data class PlexPlaylistItem(
    val ratingKey: String,
    val title: String,
    val artist: String?,
    val album: String?,
    val durationMs: Long?,
)

/**
 * One track found by [PlexClient.findLibraryTracks] - the reverse direction from
 * [PlexPlaylistItem]: starting from a HEOS-side track (name/artist/album) and looking for its Plex
 * `ratingKey`, to add it to a playlist. See the app's `PlaylistRepository` for how this is matched.
 */
data class PlexLibraryTrack(
    val ratingKey: String,
    val title: String,
    val artist: String?,
    val album: String?,
    /**
     * The track's own artist when it differs from [artist] - Plex puts the *album* artist in
     * `grandparentTitle` ("Various Artists" on a compilation) and the performer in `originalTitle`.
     * Confirmed live (2026-11-29): "Missing You" on Atlantic Jaxx Recordings is
     * Various Artists / Ronnie Richards.
     */
    val trackArtist: String? = null,
    val durationMs: Long? = null,
)

/**
 * One lyrics stream attached to a library track (`streamType` 4). [timed] is Plex's own flag: an
 * `lrc` stream carries line timestamps, a `txt` one is plain lines. Both kinds were seen on the
 * same server (2026-11-29), from LyricFind and from files next to the music.
 */
data class PlexLyricStream(val key: String, val codec: String?, val timed: Boolean, val provider: String?)

// --- Wire shapes -------------------------------------------------------------------------------
// Plex's JSON (`Accept: application/json`) wraps every response in one `MediaContainer`, whose
// `Metadata` array holds whatever was asked for - playlists, a playlist's items, or matching
// library tracks - shaped identically enough to share one DTO. `ignoreUnknownKeys` on the decoder
// (see PlexClient) stays on even though the read side (listPlaylists/playlistItems/
// findLibraryTracks) has now been verified field-by-field against a real authenticated server
// (2026-10-10/11, see docs/local-setup.md) - Plex's schema is still undocumented outside its
// community wiki, and this only ever modelled the fields this app actually reads, not the whole
// shape Plex sends.

@Serializable
internal data class PlexResponse(
    @SerialName("MediaContainer") val mediaContainer: PlexMediaContainer = PlexMediaContainer(),
)

@Serializable
internal data class PlexMediaContainer(
    @SerialName("Metadata") val metadata: List<PlexMetadataDto> = emptyList(),
)

@Serializable
internal data class PlexMetadataDto(
    val ratingKey: String? = null,
    val title: String? = null,
    val parentTitle: String? = null,
    val grandparentTitle: String? = null,
    /** A track's own artist when it differs from the album artist - see [PlexLibraryTrack.trackArtist]. */
    val originalTitle: String? = null,
    val duration: Long? = null,
    /** Item count, present on a playlist's own row, absent on a track row. */
    val leafCount: Int? = null,
    /** Only on `GET /library/metadata/{ratingKey}`: the files behind a track, and their streams. */
    @SerialName("Media") val media: List<PlexMediaDto> = emptyList(),
)

@Serializable
internal data class PlexMediaDto(@SerialName("Part") val parts: List<PlexPartDto> = emptyList())

@Serializable
internal data class PlexPartDto(@SerialName("Stream") val streams: List<PlexStreamDto> = emptyList())

/**
 * `timed` arrives as the string `"1"` on a timed stream and is absent otherwise (seen live), so it
 * is read as a string rather than trusting it to be a JSON boolean.
 */
@Serializable
internal data class PlexStreamDto(
    val streamType: Int? = null,
    val key: String? = null,
    val codec: String? = null,
    val timed: String? = null,
    val provider: String? = null,
)

/** `GET /identity` - unauthenticated even without a token (confirmed live), but [PlexClient]
 * always sends one anyway for consistency with every other call. */
@Serializable
internal data class PlexIdentityResponse(
    @SerialName("MediaContainer") val mediaContainer: PlexIdentityContainer = PlexIdentityContainer(),
)

@Serializable
internal data class PlexIdentityContainer(val machineIdentifier: String? = null)

/** `GET /library/sections` - every library on the server, music included. */
@Serializable
internal data class PlexSectionsResponse(
    @SerialName("MediaContainer") val mediaContainer: PlexSectionsContainer = PlexSectionsContainer(),
)

@Serializable
internal data class PlexSectionsContainer(
    @SerialName("Directory") val directory: List<PlexSectionDto> = emptyList(),
)

@Serializable
internal data class PlexSectionDto(val key: String? = null, val type: String? = null)

/**
 * `PUT /playlists/{id}/items` - unlike every other call here, the useful fields
 * (`leafCountAdded`/`leafCountRequested`) sit directly on `MediaContainer`, not inside a
 * `Metadata` row, confirmed live (2026-10-11): adding 2 known-good ratingKeys to a 3-rd-party test
 * playlist returned `leafCountAdded=2, leafCountRequested=2`.
 */
@Serializable
internal data class PlexAddItemsResponse(
    @SerialName("MediaContainer") val mediaContainer: PlexAddItemsContainer = PlexAddItemsContainer(),
)

@Serializable
internal data class PlexAddItemsContainer(val leafCountAdded: Int? = null, val leafCountRequested: Int? = null)
