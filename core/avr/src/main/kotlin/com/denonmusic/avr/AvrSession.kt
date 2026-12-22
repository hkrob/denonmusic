package com.denonmusic.avr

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
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.random.Random

sealed interface AvrConnectionState {
    data object Disconnected : AvrConnectionState
    data object Connecting : AvrConnectionState
    data class Connected(val host: String) : AvrConnectionState
    data class Failed(val host: String, val reason: String) : AvrConnectionState
}

/**
 * Owns the single telnet socket to the AVR control port and reconnects it with backoff, the same
 * shape as [com.denonmusic.heos.HeosSession] but for one socket instead of two - this protocol
 * has no separate event registration handshake, so there's nothing to split.
 */
class AvrSession(
    /** The telnet control port. Only ever overridden by a test pointing this at a fake receiver. */
    private val port: Int = AvrConnection.DEFAULT_PORT,
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private class Live(val connection: AvrConnection) {
        val client = AvrClient(connection)
    }

    private val lock = Any()

    @Volatile private var live: Live? = null

    @Volatile private var transportClient: AvTransportClient? = null
    private var sessionJob: Job? = null
    private var requestedHost: String? = null

    /** Which [start] is the current one - see the same field in `HeosSession` for why it exists. */
    private var generation = 0

    private val _state = MutableStateFlow<AvrConnectionState>(AvrConnectionState.Disconnected)
    val state: StateFlow<AvrConnectionState> = _state.asStateFlow()

    val avrClient: AvrClient? get() = live?.client
    val events: SharedFlow<String>? get() = live?.connection?.events

    /**
     * Talks to the receiver's UPnP `AVTransport` service (port 60006) rather than the telnet port
     * [AvrConnection] owns, so it doesn't need that socket to be connected - just the host. Kept here
     * anyway rather than resolved fresh per call, since [AvrSession] is already the one place that
     * tracks which host this receiver is currently at.
     */
    val avTransportClient: AvTransportClient? get() = transportClient

    /** Same contract as `HeosSession.start`: a no-op while already connected or connecting to [host]. */
    fun start(host: String) = synchronized(lock) {
        val current = _state.value
        val underWay = current is AvrConnectionState.Connected || current is AvrConnectionState.Connecting
        if (underWay && requestedHost == host && sessionJob?.isActive == true) return@synchronized
        endCurrent()
        requestedHost = host
        transportClient = AvTransportClient(host)
        val mine = generation
        _state.value = AvrConnectionState.Connecting
        sessionJob = scope.launch { runSession(host, mine) }
    }

    fun stop() = synchronized(lock) {
        endCurrent()
        transportClient = null
        _state.value = AvrConnectionState.Disconnected
    }

    /** Call with [lock] held. */
    private fun endCurrent() {
        generation++
        sessionJob?.cancel()
        sessionJob = null
        requestedHost = null
        live?.connection?.shutdown()
        live = null
    }

    /** Runs [block] only if [mine] is still the session anyone wants; false if it was replaced. */
    private fun ifCurrent(mine: Int, block: () -> Unit): Boolean = synchronized(lock) {
        (mine == generation).also { if (it) block() }
    }

    private suspend fun runSession(host: String, mine: Int) {
        var attempt = 0
        while (currentCoroutineContext().isActive) {
            ifCurrent(mine) { _state.value = AvrConnectionState.Connecting }
            val session = Live(AvrConnection(host, port))
            val reason = try {
                session.connection.connect()
                val published = ifCurrent(mine) {
                    live = session
                    _state.value = AvrConnectionState.Connected(host)
                }
                if (!published) return
                attempt = 0

                // Suspends until the reader loop ends (socket closed or an IOException), then falls
                // through to the reconnect-with-backoff below.
                session.connection.disconnects.first()?.message ?: "disconnected"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e.message ?: e.toString()
            } finally {
                // shutdown, not close: AvrConnection owns a CoroutineScope that close() leaves
                // running, so a reconnect loop on a flaky network leaked one per attempt.
                runCatching { session.connection.shutdown() }
                ifCurrent(mine) { live = null }
            }
            ifCurrent(mine) { _state.value = AvrConnectionState.Failed(host, reason) }

            attempt++
            val backoffMs = (BASE_BACKOFF_MS * (1 shl attempt.coerceAtMost(5))).coerceAtMost(MAX_BACKOFF_MS)
            delay(backoffMs + Random.nextLong(JITTER_MS))
        }
    }

    companion object {
        private const val BASE_BACKOFF_MS = 500L
        private const val MAX_BACKOFF_MS = 30_000L
        private const val JITTER_MS = 500L
    }
}
