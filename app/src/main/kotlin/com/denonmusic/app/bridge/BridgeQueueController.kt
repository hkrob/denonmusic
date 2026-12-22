package com.denonmusic.app.bridge

import com.denonmusic.app.player.BridgeTransport
import com.denonmusic.heos.HeosConnectionState
import com.denonmusic.heos.HeosSession
import com.denonmusic.heos.PlayState
import com.denonmusic.heos.RepeatMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The phase-6 bridge's own queue: `play_stream` starts exactly one stream with no real queue behind
 * it, so "play a folder" and "next track" have to be reimplemented client-side. [BridgeQueueLogic]
 * holds the pure sequencing rules; this class is the thin layer of side effects around it - starting
 * a stream via [SmbBridgeService] and [HeosSession], and listening for the receiver's own
 * `player_state_changed` -> `stop` event to advance automatically when a track finishes.
 *
 * A HEOS "stop" can also mean "nothing was ever queued here" or "the user paused the primary HEOS
 * queue" - [advance] guards against treating either as this queue's own track ending by checking
 * there's actually a current bridge item first.
 */
@Singleton
class BridgeQueueController @Inject constructor(
    private val heosSession: HeosSession,
    private val smbBridgeService: SmbBridgeService,
) : BridgeTransport {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow(BridgeQueueState())
    val state: StateFlow<BridgeQueueState> = _state.asStateFlow()

    private var eventsJob: Job? = null
    private var playJob: Job? = null

    /**
     * Set right after issuing `play_stream` for the current track. Starting a *new* stream while an
     * old one is still technically "playing" makes the receiver emit its own transitional
     * `player_state_changed` -> `stop` for the outgoing stream a moment later - confirmed against the
     * real AVR-X4500H, where that stray `stop` reached [subscribeEvents] and was misread as "the
     * track that was just started already finished", skipping straight to track 2 the instant track 1
     * began. A track legitimately playing to completion takes far longer than this window, so `stop`
     * events inside it are the receiver's own transition noise, not a real end-of-track.
     */
    @Volatile private var currentTrackStartedAtMs: Long = 0L

    /** See [stopRequested]. Without it, Stop on a bridge queue skipped to its next track instead. */
    @Volatile private var stoppedByUser = false

    /** Counts [playCurrent] calls, to tell whether another item was started in the meantime. */
    private val playsStarted = AtomicInteger()

    init {
        scope.launch {
            heosSession.state.collectLatest { connectionState ->
                if (connectionState is HeosConnectionState.Connected) subscribeEvents()
            }
        }
    }

    fun replaceQueueAndPlay(items: List<BridgeQueueItem>, startIndex: Int = 0) {
        _state.update { BridgeQueueLogic.replaceQueue(it, items, startIndex) }
        playCurrent()
    }

    /** Appends without disturbing playback; starts playing if the queue was empty. */
    fun addToQueue(items: List<BridgeQueueItem>) {
        val before = _state.getAndUpdate { BridgeQueueLogic.addToEnd(it, items) }
        if (before.currentIndex == -1 && _state.value.currentIndex == 0) playCurrent()
    }

    override val isActive: Boolean get() = _state.value.currentItem != null

    override fun stopRequested() {
        stoppedByUser = isActive
    }

    override fun stopFailed() {
        stoppedByUser = false
    }

    override fun restart() = playCurrent()

    fun playAt(index: Int) {
        if (index !in _state.value.items.indices) return
        _state.update { it.copy(currentIndex = index, currentFormatInfo = null, currentArtwork = null) }
        playCurrent()
    }

    override fun next() = stepAndPlay { BridgeQueueLogic.next(it) }

    override fun previous() = stepAndPlay { BridgeQueueLogic.previous(it) }

    fun removeAt(index: Int) {
        _state.update { BridgeQueueLogic.removeAt(it, index) }
    }

    fun setRepeat(mode: RepeatMode) {
        _state.update { BridgeQueueLogic.setRepeat(it, mode) }
    }

    fun toggleShuffle() {
        _state.update { BridgeQueueLogic.toggleShuffle(it) }
    }

    fun clear() {
        playJob?.cancel()
        _state.value = BridgeQueueState()
    }

    private fun stepAndPlay(compute: (BridgeQueueState) -> BridgeQueueState?) {
        val result = compute(_state.value) ?: return
        _state.value = result.copy(currentFormatInfo = null, currentArtwork = null)
        playCurrent()
    }

    /**
     * Only steps a queue that actually has something current - see the class doc.
     *
     * Unlike the user-facing [next] (a manual "skip" press should just do nothing at the end of a
     * non-repeating queue and leave the last track showing), a natural end-of-queue here has to
     * relinquish control back to real HEOS state entirely. Otherwise [BridgeQueueState.currentItem]
     * - and so [PlayerUiState.isBridgeModeActive] - stays pinned to the last bridge track forever,
     * even once the receiver has moved on to whatever it does next (its own persistent queue, most
     * often), leaving Now Playing stuck showing a track that finished minutes ago.
     */
    private fun advance() {
        if (_state.value.items.isEmpty() || _state.value.currentIndex == -1) return
        // Computed once and reused (not delegated to the public next()), since BridgeQueueLogic.next
        // draws from Math.random() under shuffle - calling it a second time to re-derive the same
        // step could legitimately pick a different track, or land on null where the first call didn't.
        val result = BridgeQueueLogic.next(_state.value)
        if (result == null) {
            clear()
        } else {
            _state.value = result.copy(currentFormatInfo = null, currentArtwork = null)
            playCurrent()
        }
    }

    private fun subscribeEvents() {
        eventsJob?.cancel()
        val events = heosSession.events ?: return
        eventsJob = scope.launch {
            events.collect { frame ->
                val isRealStop = frame.eventName == "player_state_changed" &&
                    frame.attributes["state"] == "stop" &&
                    System.currentTimeMillis() - currentTrackStartedAtMs >= STOP_TRANSITION_GUARD_MS
                if (!isRealStop || stoppedByUser) return@collect
                val ended = playsStarted.get()
                // Stop or a skip can be pressed while that is being asked, and has then dealt with it.
                if (isStillStopped() && !stoppedByUser && playsStarted.get() == ended) advance()
            }
        }
    }

    /**
     * Something else starting on the receiver - a HEOS queue, from this app or another - stops the
     * stream too. Asking a moment later tells that from a track that ended, which leaves it stopped;
     * no answer counts as ended, so that a queue isn't cut short by one lost reply.
     */
    private suspend fun isStillStopped(): Boolean {
        delay(STOP_CONFIRM_DELAY_MS)
        val pid = heosSession.lastKnownPid ?: return true
        val state = runCatching { heosSession.heosClient?.getPlayState(pid) }.getOrNull()
        currentCoroutineContext().ensureActive()
        return state == null || state == PlayState.Stop
    }

    private fun playCurrent() {
        stoppedByUser = false
        playsStarted.incrementAndGet()
        playJob?.cancel()
        val item = _state.value.currentItem ?: return
        // Cleared up front so a retry that fails the same way is still a change anyone watching sees.
        _state.update { it.copy(error = null) }
        playJob = scope.launch {
            val playerId = heosSession.resolvePid() ?: return@launch fail(item, "No HEOS player found")
            // Every way this can fail leaves the receiver silent, so each one is reported rather than
            // swallowed: the queue has already moved to this item, and without a message the user
            // just sees a track that never starts.
            val url = try {
                smbBridgeService.urlFor(item.path)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return@launch fail(item, e.message ?: "Bridge failed")
            }
            currentTrackStartedAtMs = System.currentTimeMillis()
            val played = runCatching { heosSession.heosClient?.playStream(playerId, url) ?: error("Not connected to HEOS") }
            played.exceptionOrNull()?.let { e ->
                // runCatching also catches this job being cancelled for the next track, which is no failure.
                ensureActive()
                return@launch fail(item, e.message ?: "Couldn't start the stream")
            }

            val formatInfo = runCatching { smbBridgeService.formatInfoFor(item.path) }.getOrNull()
            val artwork = runCatching { smbBridgeService.artworkFor(item.path) }.getOrNull()
            _state.update {
                // A fast next()/previous() may have moved on while this lookup was in flight.
                if (it.currentItem == item) it.copy(currentFormatInfo = formatInfo, currentArtwork = artwork) else it
            }
        }
    }

    private fun fail(item: BridgeQueueItem, reason: String) {
        _state.update { if (it.currentItem == item) it.copy(error = "Can't play ${item.displayName}: $reason") else it }
    }

    private companion object {
        const val STOP_TRANSITION_GUARD_MS = 4_000L
        const val STOP_CONFIRM_DELAY_MS = 300L
    }
}
