package com.denonmusic.app.player

import android.os.SystemClock
import com.denonmusic.app.avr.BitPerfectPolicyController
import com.denonmusic.app.bridge.BridgeQueueController
import com.denonmusic.app.heos.HeosPlaybackStarter
import com.denonmusic.app.lancontrol.LanControlManager
import com.denonmusic.app.notification.NowPlayingNotifier
import com.denonmusic.app.notification.NowPlayingShade
import com.denonmusic.avr.AvrSession
import com.denonmusic.data.settings.SettingsRepository
import com.denonmusic.heos.HeosConnectionState
import com.denonmusic.heos.HeosFrame
import com.denonmusic.heos.HeosSession
import com.denonmusic.heos.PlayState
import com.denonmusic.heos.QueueItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Owns "what is the receiver doing right now" for the whole app: the player id, what is playing,
 * transport state, volume, play mode, the queue and the AVR's signal detail.
 *
 * This lived in [PlayerViewModel] until the notification needed it. A view model dies with the
 * screen, so anything mirroring one goes stale the moment the app is closed - which is exactly when
 * a notification is worth having. Moving the state here, to a singleton that outlives any screen,
 * is what lets the shade keep telling the truth with no UI attached, and it does so without a
 * second poller: there is still exactly one resync loop and one event subscription.
 *
 * It is not always running. [attach]/[detach] count who actually needs live state - a screen, or
 * the notification service - and the loop stops when nobody does, so a backgrounded app with
 * nothing playing is not quietly polling a receiver forever.
 */
@Singleton
class PlayerStateTracker @Inject constructor(
    private val session: HeosSession,
    private val avrSession: AvrSession,
    private val settings: SettingsRepository,
    private val bridgeQueueController: BridgeQueueController,
    private val lanControlManager: LanControlManager,
    private val bitPerfectPolicyController: BitPerfectPolicyController,
    private val notifier: NowPlayingNotifier,
    private val shade: NowPlayingShade,
    private val playbackStarter: HeosPlaybackStarter,
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _state = MutableStateFlow(PlayerUiState())
    val state: StateFlow<PlayerUiState> = _state.asStateFlow()

    private var sessionJob: Job? = null
    private var bridgeJob: Job? = null
    private var eventsJob: Job? = null
    private var resyncJob: Job? = null
    private var lastPlayState: PlayState? = null
    private var clearJob: Job? = null
    private var connectedHost: String? = null

    /** The connection's event flow [eventsJob] listens to; a new connection has its own. */
    private var subscribedTo: Any? = null

    // One of each at a time, with everything asked for meanwhile folded into one more. The receiver
    // sends an event per volume step and per track queued; answering each with its own round of
    // queries, in turn, left the screen working through a backlog.
    private val stateRefresh = Refresher { refreshAll(it) }
    private val technicalRefresh = Refresher { refreshTechnicalInfo() }
    private val queueRefresh = Refresher(QUEUE_REFRESH_DELAY_MS) { refreshQueue(it) }

    /** The level last asked for by the user, still to be sent. Latest wins. */
    private val volumeRequests = Channel<Int>(Channel.CONFLATED)
    private var volumeSetAt = 0L

    /** See [editQueue]. Main thread only, like everything that touches them. */
    private var queueEditsRunning = 0
    private var queueEdits = 0

    /** Runs [action] for the current player, at most once at a time - see the fields above. */
    private inner class Refresher(delayMillis: Long = 0, action: suspend (pid: String) -> Unit) {
        private val requests = Channel<Unit>(Channel.CONFLATED)

        init {
            scope.launch {
                for (request in requests) {
                    delay(delayMillis)
                    val pid = _state.value.pid ?: continue
                    action(pid)
                }
            }
        }

        fun request() {
            requests.trySend(Unit)
        }
    }

    /** How many of "a screen" and "the notification" currently need live state. */
    private var users = 0

    /** True while a screen is one of them: the shade may then follow the UI rather than playback. */
    private var uiAttached = false

    init {
        scope.launch {
            _state.collect { publishToShade(it) }
        }
        scope.launch {
            for (level in volumeRequests) sendVolume(level)
        }
        scope.launch {
            // While a build runs only the first page is read - see refreshQueue - so read the rest after.
            // Not at once: a single add is accepted long before the receiver has taken it in, and
            // reading the queue meanwhile is what makes it slow to answer.
            playbackStarter.isChangingQueue.collectLatest { changing ->
                if (changing) return@collectLatest
                delay(QUEUE_INGEST_MS)
                queueRefresh.request()
            }
        }
    }

    /**
     * [fromUi] distinguishes a screen from the notification service, because the two want different
     * things from the shade: with a screen attached it can show a paused track (the user is looking
     * at the app and may come back to it), while with only the service left the notification is
     * only justified while something is actually playing - see [publishToShade].
     */
    @Synchronized
    fun attach(fromUi: Boolean) {
        if (fromUi) uiAttached = true
        users++
        if (users == 1) start()
    }

    @Synchronized
    fun detach(fromUi: Boolean) {
        if (fromUi) uiAttached = false
        users = (users - 1).coerceAtLeast(0)
        if (users == 0) stop()
        // A screen going away can make an idle notification unjustified, so re-evaluate now rather
        // than waiting for the next state change, which may never come.
        publishToShade(_state.value)
    }

    private fun start() {
        // Idempotent, and load-bearing for more than the LAN API: this is what connects
        // HeosSession and AvrSession from the saved host. Every other caller of `start` on those is
        // a screen, so without this the notification would have no receiver to talk to once the UI
        // is gone - the shade would show whatever was last true and never move again.
        lanControlManager.ensureStarted()
        sessionJob = scope.launch {
            session.state.collectLatest { state ->
                if (state is HeosConnectionState.Connected) {
                    clearJob?.cancel()
                    if (connectedHost != state.host) clearPlayer()
                    connectedHost = state.host
                    bootstrap()
                } else {
                    eventsJob?.cancel()
                    resyncJob?.cancel()
                    clearAfterGrace()
                }
            }
        }
        bridgeJob = scope.launch {
            bridgeQueueController.state.collectLatest { bridgeState ->
                _state.update { it.copy(bridgeQueue = bridgeState) }
            }
        }
    }

    /**
     * A dropped socket is usually back within a second or two. Blanking everything at once emptied
     * the screen and ended the notification, which a backgrounded app may not be allowed to start
     * again, so what was last known stays up until the receiver has been gone for a while.
     */
    private fun clearAfterGrace() {
        if (clearJob?.isActive == true) return
        clearJob = scope.launch {
            delay(DISCONNECT_GRACE_MS)
            clearPlayer()
        }
    }

    /** Forgets the receiver's state, but not the bridge's queue or a message still to be shown. */
    private fun clearPlayer() {
        lastPlayState = null
        _state.update { PlayerUiState(bridgeQueue = it.bridgeQueue, message = it.message) }
    }

    private fun stop() {
        sessionJob?.cancel()
        bridgeJob?.cancel()
        eventsJob?.cancel()
        resyncJob?.cancel()
        clearJob?.cancel()
        sessionJob = null
        bridgeJob = null
    }

    /**
     * The notification exists while there is a track and the receiver is playing or paused.
     *
     * Paused has to count. Dropping the notification on pause would make it a one-way door: with
     * the app closed, the control that paused the music would be the last one the user ever got,
     * and resuming would mean going and finding the app. Stopped is the state that ends it, which
     * is also what the notification's own Stop button and its dismissal do.
     *
     * While a screen is attached the shade is up before the play state is known too, so it is there
     * to hand the moment the user leaves the app, rather than appearing a beat later.
     */
    private fun publishToShade(state: PlayerUiState) {
        notifier.publish(state)
        val live = state.playState == PlayState.Play || state.playState == PlayState.Pause
        shade.setShowing(!notifier.snapshot.value.isEmpty && (live || (uiAttached && state.playState == null)))
    }

    /** For the optimistic updates [PlayerViewModel]'s own actions make ahead of the next refresh. */
    fun update(transform: (PlayerUiState) -> PlayerUiState) = _state.update(transform)

    private suspend fun bootstrap() {
        // The AVR and HEOS ports live on the same box, so the same host serves both. Started here
        // too (not only from AvrViewModel) so the bit-perfect policy applies even if the user has
        // never opened the AVR tab.
        runCatching { settings.settings.first() }.getOrNull()?.avrHost?.let { avrSession.start(it) }
        startPeriodicResync()
    }

    /**
     * A poll-based safety net on top of [subscribeEvents]'s event-driven updates - independent of
     * [HeosSession]'s own now-heartbeated event socket, since even a healthy connection can miss the
     * odd event, and a third party (the receiver's own remote, another HEOS app) changing state
     * doesn't necessarily fire an event this app happens to be listening for. Never lets the UI drift
     * further than this interval from ground truth, whatever the cause.
     *
     * Also the only place [resolvePlayerAndRefresh] runs from, so re-resolving the player id is on
     * the same clock as everything else - see its own doc for why that can't be a one-shot lookup.
     */
    private fun startPeriodicResync() {
        resyncJob?.cancel()
        resyncJob = scope.launch {
            while (isActive) {
                resolvePlayerAndRefresh()
                delay(
                    when {
                        _state.value.noHeosPlayerFound -> NO_PLAYER_RETRY_INTERVAL_MS
                        // Nobody is looking at a screen: the notification still has to stay
                        // truthful, but it does not need the responsiveness a visible UI does.
                        !uiAttached -> BACKGROUND_RESYNC_INTERVAL_MS
                        else -> RESYNC_INTERVAL_MS
                    },
                )
            }
        }
    }

    /**
     * Re-resolves the active HEOS player on every tick via [HeosSession.resolvePid], which never
     * caches - see its doc for the receiver behaviour that makes a latched pid a trap.
     *
     * Polling here both recovers automatically once the receiver's registry comes back and surfaces
     * the gap to the user in the meantime via [PlayerUiState.noHeosPlayerFound], instead of a
     * generic-looking "nothing playing".
     */
    private suspend fun resolvePlayerAndRefresh() {
        val playerPid = session.resolvePid()
        if (playerPid == null) {
            // No answer because the connection went is not the receiver saying it has no player.
            if (session.state.value !is HeosConnectionState.Connected) return
            if (!_state.value.noHeosPlayerFound) {
                eventsJob?.cancel()
                _state.update {
                    it.copy(
                        noHeosPlayerFound = true,
                        pid = null,
                        nowPlaying = null,
                        playState = null,
                        queue = emptyList(),
                    )
                }
            }
            return
        }
        _state.update { it.copy(pid = playerPid, noHeosPlayerFound = false) }
        // Not only when the player changed: a reconnect brings a new event socket for the same one.
        if (eventsJob?.isActive != true || subscribedTo !== session.events) subscribeEvents()
        stateRefresh.request()
        queueRefresh.request()
    }

    /**
     * Asks for everything a HEOS event can have changed. A question that goes unanswered leaves what
     * was known in place: one lost reply used to blank the title and end the notification, and made
     * the next good answer look like playback starting, which switched the sound mode.
     */
    private suspend fun refreshAll(pid: String) {
        val client = session.heosClient ?: return
        val nowPlaying = runCatching { client.getNowPlaying(pid) }
        val playState = runCatching { client.getPlayState(pid) }
        val volume = runCatching { client.getVolume(pid) }
        val muted = runCatching { client.getMute(pid) }
        val playMode = runCatching { client.getPlayMode(pid) }
        currentCoroutineContext().ensureActive()
        _state.update {
            // The player can have changed or gone while these were being asked about it.
            if (it.pid != pid) return@update it
            it.copy(
                nowPlaying = nowPlaying.getOrElse { _ -> it.nowPlaying },
                playState = playState.getOrElse { _ -> it.playState },
                volume = if (volumeInUse()) it.volume else volume.getOrNull() ?: it.volume,
                muted = muted.getOrNull() ?: it.muted,
                repeat = playMode.fold({ mode -> mode.repeat }, { _ -> it.repeat }),
                shuffle = playMode.fold({ mode -> mode.shuffle }, { _ -> it.shuffle }),
            )
        }
        playState.onSuccess {
            if (it == PlayState.Play && lastPlayState != PlayState.Play) applyBitPerfectPolicyOnPlaybackStart()
            lastPlayState = it
        }
        technicalRefresh.request()
    }

    /**
     * Sets the volume, showing it at once. A held key or a dragged slider asks far faster than the
     * receiver answers, so only the newest level is sent once the previous one has been answered.
     */
    fun setVolume(level: Int) {
        val target = level.coerceIn(0, 100)
        if (target == _state.value.volume) return
        volumeSetAt = SystemClock.elapsedRealtime()
        _state.update { it.copy(volume = target) }
        volumeRequests.trySend(target)
    }

    private suspend fun sendVolume(level: Int) {
        val client = session.heosClient ?: return
        val pid = _state.value.pid ?: return
        val sent = runCatching { client.setVolume(pid, level) }
        currentCoroutineContext().ensureActive()
        sent.onFailure {
            volumeSetAt = 0
            stateRefresh.request()
        }
    }

    /** True just after [setVolume]: the receiver is still reporting the steps on the way there. */
    private fun volumeInUse() = volumeSetAt != 0L && SystemClock.elapsedRealtime() - volumeSetAt < VOLUME_SETTLE_MS

    /**
     * Reads the signal the AVR is actually receiving right now. On its own [Refresher], because the
     * telnet port is the slow one and nothing HEOS reports should wait for it.
     */
    private suspend fun refreshTechnicalInfo() {
        val client = avrSession.avrClient ?: return
        val info = TechnicalInfo(
            signalType = runCatching { client.signalType() }.getOrNull(),
            sampleRateKhz = runCatching { client.sampleRateKhz() }.getOrNull(),
            activeOutputChannels = runCatching { client.outputChannels() }.getOrDefault(emptyList()).size,
        )
        currentCoroutineContext().ensureActive()
        _state.update { it.copy(technicalInfo = info) }
    }

    /**
     * The plan's bit-perfect policy applies "on queue-start": the moment playback transitions into
     * [PlayState.Play], not on every progress tick. `lastPlayState` in [refreshAll] is what turns a
     * level (current state) into that edge (state that just changed).
     */
    private suspend fun applyBitPerfectPolicyOnPlaybackStart() {
        bitPerfectPolicyController.applyStored(avrSession.avrClient)
    }

    /**
     * The HEOS CLI has no seek command of its own (confirmed live - see docs/local-setup.md), so this
     * goes through the receiver's UPnP `AVTransport` service instead - see
     * [com.denonmusic.avr.AvTransportClient].
     *
     * Lives here rather than on [PlayerViewModel] alone so [NowPlayingService]'s media-session
     * callback can reuse it: lock-screen and Bluetooth scrubbing call this the same way the in-app
     * slider does, through the one state owner both have a reference to.
     *
     * Updates the displayed position immediately rather than waiting for confirmation, for the same
     * reason [PlayerViewModel.adjustVolume] does: HEOS's own `player_now_playing_progress` push event
     * that would otherwise correct it only arrives on its own several-second cadence, not right after
     * the seek, so the slider would sit wherever it was dropped for that whole window otherwise.
     */
    suspend fun seekTo(positionMillis: Long) {
        val transport = avrSession.avTransportClient ?: return
        val duration = _state.value.progress.durationMillis
        if (duration <= 0) return
        val clamped = positionMillis.coerceIn(0, duration)
        _state.update { it.copy(progress = it.progress.copy(positionMillis = clamped)) }
        runCatching { transport.seek(clamped) }
    }

    /**
     * Runs [action], which changes the queue on the receiver, showing [preview] of its result until
     * the queue is next read. Queue ids are positions, so a read that overlapped the change must not
     * be shown: it would put the old ids back, and the next row removed would be the wrong one.
     */
    suspend fun editQueue(preview: (List<QueueItem>) -> List<QueueItem>, action: suspend () -> Unit) {
        queueEditsRunning++
        queueEdits++
        _state.update { it.copy(queue = preview(it.queue)) }
        try {
            action()
        } finally {
            queueEditsRunning--
            queueEdits++
            queueRefresh.request()
        }
    }

    /**
     * The whole queue, except while this app is still adding to it: a long read among those adds is
     * the kind of overlap that makes the receiver take twenty seconds over every later `get_queue`,
     * so until the build is done the first page has to do. A failed read keeps the old rows.
     */
    private suspend fun refreshQueue(pid: String) {
        val client = session.heosClient ?: return
        if (queueEditsRunning > 0) return // editQueue asks again when it is done
        val editsBefore = queueEdits
        val items = runCatching {
            if (playbackStarter.isChangingQueue.value) client.getQueue(pid) else client.getWholeQueue(pid)
        }
        currentCoroutineContext().ensureActive()
        if (queueEdits != editsBefore) return queueRefresh.request()
        items.onSuccess { rows -> _state.update { if (it.pid == pid) it.copy(queue = rows) else it } }
    }

    private fun subscribeEvents() {
        eventsJob?.cancel()
        val events = session.events ?: return
        subscribedTo = events
        eventsJob = scope.launch {
            events.collect(::onEvent)
        }
    }

    /** Applies what the event itself says at once, then asks for whatever it leaves unsaid. */
    private fun onEvent(frame: HeosFrame) {
        val attributes = frame.attributes
        when (frame.eventName) {
            "player_now_playing_changed", "repeat_mode_changed", "shuffle_mode_changed" -> stateRefresh.request()
            "player_state_changed" -> {
                PlayState.fromWire(attributes["state"])?.let { state -> _state.update { it.copy(playState = state) } }
                stateRefresh.request()
            }
            "player_volume_changed" -> _state.update {
                it.copy(
                    volume = attributes["level"]?.toIntOrNull()?.takeUnless { volumeInUse() } ?: it.volume,
                    muted = attributes["mute"]?.let { mute -> mute == "on" } ?: it.muted,
                )
            }
            "player_now_playing_progress" -> {
                val position = attributes["cur_pos"]?.toLongOrNull() ?: 0L
                val duration = attributes["duration"]?.toLongOrNull() ?: 0L
                _state.update { it.copy(progress = Progress(position, duration)) }
            }
            "player_queue_changed" -> queueRefresh.request()
        }
    }

    private companion object {
        const val RESYNC_INTERVAL_MS = 15_000L

        /** Tighter than [RESYNC_INTERVAL_MS] while no player is found, so recovery (e.g. a power cycle) shows up promptly. */
        const val NO_PLAYER_RETRY_INTERVAL_MS = 5_000L

        /** Only the notification is watching: still truthful, but a quarter of the chatter. */
        const val BACKGROUND_RESYNC_INTERVAL_MS = 60_000L

        const val DISCONNECT_GRACE_MS = 10_000L

        /** Long enough for the volume events of our own last change to have come and gone. */
        const val VOLUME_SETTLE_MS = 1_500L

        /** Gathers a run of `player_queue_changed` into one read. */
        const val QUEUE_REFRESH_DELAY_MS = 400L

        /** The longest single add measured took 1.3 s to be taken in - see QueueWriter. */
        const val QUEUE_INGEST_MS = 1_500L
    }
}
