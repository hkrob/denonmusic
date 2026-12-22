package com.denonmusic.heos

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.random.Random

sealed interface HeosConnectionState {
    data object Disconnected : HeosConnectionState
    data object Connecting : HeosConnectionState
    data class Connected(val host: String) : HeosConnectionState
    data class Failed(val host: String, val reason: String) : HeosConnectionState
}

/**
 * Owns the two sockets a HEOS session needs (spec section on concurrent connections): one
 * registered for change events, one for request/response commands. Keeping them apart means a burst
 * of `player_now_playing_progress` events can never delay a queue command's reply.
 *
 * Reconnects both with exponential backoff and jitter, and heartbeats the command socket every 25s
 * per the spec's keepalive guidance.
 */
class HeosSession(
    /** The HEOS CLI port. Only ever overridden by a test pointing this at a fake receiver. */
    private val port: Int = HeosConnection.DEFAULT_PORT,
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** The two sockets of one connected session, published and withdrawn as one. */
    private class Live(val events: HeosConnection, val commands: HeosConnection) {
        val client = HeosClient(commands)

        fun shutdown() {
            runCatching { events.shutdown() }
            runCatching { commands.shutdown() }
        }
    }

    private val lock = Any()

    @Volatile private var live: Live? = null
    private var sessionJob: Job? = null
    private var requestedHost: String? = null

    /**
     * Which [start] is the current one. A replaced run can't be waited for - a blocking connect
     * ignores cancellation for up to its whole timeout - so it goes on for a while, and without this
     * its last words ("failed", no client) landed on top of the session that had replaced it.
     */
    private var generation = 0

    private val _state = MutableStateFlow<HeosConnectionState>(HeosConnectionState.Disconnected)
    val state: StateFlow<HeosConnectionState> = _state.asStateFlow()

    /** Null until a command connection exists; commands throw naturally if used before that. */
    val heosClient: HeosClient? get() = live?.client

    val events: SharedFlow<HeosFrame>? get() = live?.events?.events

    @Volatile
    private var _lastKnownPid: String? = null

    /**
     * The pid the last [resolvePid] saw, for callers that need "do we have a player at all" without
     * spending a round trip - a UI gate, say. Never use it to address a command: see [resolvePid].
     */
    val lastKnownPid: String? get() = _lastKnownPid

    /**
     * Asks the receiver which player to address, every time, and deliberately does not fall back to
     * [lastKnownPid] on failure.
     *
     * Caching this once is a trap the app has already fallen into twice. Confirmed live against a
     * real AVR-X4500H: its `player/get_players` can start answering with an empty list - independent
     * of any one client's session, and while the receiver's own audio, the official HEOS app, and
     * even this app's own `get_music_sources`/`heart_beat` keep working - typically staying that way
     * until the unit is power-cycled. A pid cached at first bootstrap and never re-checked leaves
     * every command aimed at a pid that no longer answers to anything, with no error to show for it.
     *
     * One `get_players` round trip is cheap next to the command that follows it, and returning null
     * when the registry is empty lets each caller surface the gap rather than silently no-op. This
     * lives on the session, the one object every control surface already injects, so there is nowhere
     * left for a per-surface cache to grow back.
     */
    suspend fun resolvePid(): String? {
        val client = heosClient ?: return null
        val pid = runCatching { client.getPlayers() }.getOrNull()?.firstOrNull()?.pid
        _lastKnownPid = pid
        return pid
    }

    /**
     * Connects to [host] and keeps reconnecting. A no-op while already connected or connecting there,
     * which is what lets every screen that needs a session ask for one; while waiting out a backoff it
     * tries again at once.
     */
    fun start(host: String) = synchronized(lock) {
        val current = _state.value
        val underWay = current is HeosConnectionState.Connected || current is HeosConnectionState.Connecting
        if (underWay && requestedHost == host && sessionJob?.isActive == true) return@synchronized
        endCurrent()
        requestedHost = host
        val mine = generation
        // Before the job runs, so that nobody sees the old host's state in between.
        _state.value = HeosConnectionState.Connecting
        sessionJob = scope.launch { runSession(host, mine) }
    }

    fun stop() = synchronized(lock) {
        endCurrent()
        _state.value = HeosConnectionState.Disconnected
    }

    /** Call with [lock] held. */
    private fun endCurrent() {
        generation++
        sessionJob?.cancel()
        sessionJob = null
        requestedHost = null
        live?.shutdown()
        live = null
        _lastKnownPid = null
    }

    /** Runs [block] only if [mine] is still the session anyone wants; false if it was replaced. */
    private fun ifCurrent(mine: Int, block: () -> Unit): Boolean = synchronized(lock) {
        (mine == generation).also { if (it) block() }
    }

    private suspend fun runSession(host: String, mine: Int) {
        var attempt = 0
        while (currentCoroutineContext().isActive) {
            ifCurrent(mine) { _state.value = HeosConnectionState.Connecting }
            val session = Live(HeosConnection(host, port), HeosConnection(host, port))
            val reason = try {
                session.events.connect()
                session.commands.connect()
                session.events.command("system", "register_for_change_events", listOf("enable" to "on"))

                val published = ifCurrent(mine) {
                    live = session
                    _state.value = HeosConnectionState.Connected(host)
                }
                if (!published) return
                attempt = 0
                heartbeatUntilLost(session)
                "connection lost"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e.message ?: e.toString()
            } finally {
                // Whether or not it was ever published: a second connect() failing used to abandon
                // the first socket with nothing left pointing at it. shutdown, not close: each
                // connection owns a CoroutineScope that close() leaves running.
                session.shutdown()
                ifCurrent(mine) {
                    live = null
                    _lastKnownPid = null
                }
            }
            // Said before the backoff, not after: start(host) returns early on Connected, so a state
            // still claiming that for the length of the delay refused to reconnect.
            ifCurrent(mine) { _state.value = HeosConnectionState.Failed(host, reason) }

            attempt++
            val backoffMs = (BASE_BACKOFF_MS * (1 shl attempt.coerceAtMost(5)))
                .coerceAtMost(MAX_BACKOFF_MS)
            delay(backoffMs + Random.nextLong(JITTER_MS))
        }
    }

    /**
     * Returns once either socket is gone - at once if it was closed, or at the next failed heartbeat
     * if it died without saying so.
     *
     * Watches both sockets, not just the command one - "Now Playing loses sync" was traced to the
     * event connection silently dying (a router NAT timeout, a WiFi blip that only clips one of the
     * two sockets) while the command one stayed up. `player_state_changed`/`_progress` events then
     * just stop arriving forever with no error anywhere - the UI freezes on whatever it last knew,
     * while the receiver itself keeps moving.
     *
     * `heart_beat` doubles as a liveness probe here: sending it and awaiting the reply on the *event*
     * connection too forces a real round trip on that exact socket, so a dead one surfaces as a
     * timeout/IOException instead of staying invisible.
     */
    private suspend fun heartbeatUntilLost(session: Live) {
        while (true) {
            val lost = withTimeoutOrNull(HEARTBEAT_INTERVAL_MS) {
                merge(session.commands.disconnects, session.events.disconnects).first()
                true
            }
            if (lost == true) return
            try {
                session.commands.command("system", "heart_beat")
                session.events.command("system", "heart_beat")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return
            }
        }
    }

    companion object {
        private const val HEARTBEAT_INTERVAL_MS = 25_000L
        private const val BASE_BACKOFF_MS = 500L
        private const val MAX_BACKOFF_MS = 30_000L
        private const val JITTER_MS = 500L
    }
}
