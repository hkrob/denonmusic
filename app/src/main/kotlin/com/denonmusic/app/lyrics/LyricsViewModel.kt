package com.denonmusic.app.lyrics

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.denonmusic.app.player.PlayerStateTracker
import com.denonmusic.app.player.PlayerUiState
import com.denonmusic.data.settings.SettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

sealed interface LyricsStatus {
    data object Hidden : LyricsStatus
    data object NothingPlaying : LyricsStatus
    data object Loading : LyricsStatus
    data class Ready(val outcome: LyricsOutcome) : LyricsStatus
}

data class LyricsUiState(val visible: Boolean = false, val status: LyricsStatus = LyricsStatus.Hidden)

/**
 * Now Playing's lyrics panel. Looks lyrics up only while the panel is open - so LRCLIB, when on, is
 * only told about tracks the user actually asked to see words for - and re-looks them up whenever
 * the track, the panel or the LRCLIB setting changes, cancelling a lookup the change made stale.
 */
@HiltViewModel
class LyricsViewModel @Inject constructor(
    private val tracker: PlayerStateTracker,
    private val repository: LyricsRepository,
    settings: SettingsRepository,
) : ViewModel() {

    private val visible = MutableStateFlow(false)
    private val retries = MutableStateFlow(0)
    private val _uiState = MutableStateFlow(LyricsUiState())
    val uiState: StateFlow<LyricsUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            combine(
                visible,
                tracker.state.map { it.lyricsTrack() }.distinctUntilChanged(),
                settings.settings.map { it.lrclibEnabled }.distinctUntilChanged(),
                retries,
            ) { isVisible, track, _, _ -> isVisible to track }
                .collectLatest { (isVisible, track) ->
                    when {
                        !isVisible -> _uiState.update { it.copy(visible = false, status = LyricsStatus.Hidden) }
                        track == null -> _uiState.update { it.copy(visible = true, status = LyricsStatus.NothingPlaying) }
                        else -> {
                            _uiState.update { it.copy(visible = true, status = LyricsStatus.Loading) }
                            val outcome = repository.lookup(track, ::awaitFreshDuration)
                            _uiState.update { it.copy(status = LyricsStatus.Ready(outcome)) }
                        }
                    }
                }
        }
    }

    fun toggle() = visible.update { !it }

    fun retry() {
        viewModelScope.launch {
            repository.clear()
            retries.update { it + 1 }
        }
    }

    /**
     * The new track's length. Not the tracker's current value: progress events don't say which
     * track they belong to, so straight after a change it can still hold the previous track's
     * length. Skipping the value already there and taking the next report with a real duration
     * costs about a second; a paused player sends none, so this gives up after [DURATION_WAIT_MILLIS].
     */
    private suspend fun awaitFreshDuration(): Long? = withTimeoutOrNull(DURATION_WAIT_MILLIS) {
        @OptIn(ExperimentalCoroutinesApi::class)
        tracker.state.map { it.progress }.distinctUntilChanged().drop(1).first { it.durationMillis > 0 }.durationMillis
    }

    private companion object {
        const val DURATION_WAIT_MILLIS = 4_000L
    }
}

/**
 * The playing track as a lookup key, or null when there's nothing to look up: nothing playing, a
 * station rather than a song, or the SMB bridge, whose display name is a file name, not a title.
 */
internal fun PlayerUiState.lyricsTrack(): LyricsTrack? {
    if (isBridgeModeActive) return null
    val np = nowPlaying ?: return null
    if (np.type != null && np.type != "song") return null
    val title = np.song.trim().takeIf { it.isNotEmpty() } ?: return null
    val artist = np.artist.trim().takeIf { it.isNotEmpty() } ?: return null
    return LyricsTrack(title = title, artist = artist, album = np.album.trim().takeIf { it.isNotEmpty() })
}
