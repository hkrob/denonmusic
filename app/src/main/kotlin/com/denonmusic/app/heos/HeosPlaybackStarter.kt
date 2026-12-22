package com.denonmusic.app.heos

import com.denonmusic.heos.AddCriteria
import com.denonmusic.heos.HeosClient
import com.denonmusic.heos.QueueTarget
import com.denonmusic.heos.addAllToQueue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The one thing [HeosPlaybackStarter] needs from the bridge queue, narrowed to a single method so a
 * one-line fake can stand in for it in tests without dragging in real sockets or an SMB service.
 */
fun interface BridgeQueueClearer {
    fun clear()
}

/** Thrown to a caller of [HeosPlaybackStarter.addAll] whose queue build a newer replace took over. */
class QueueBuildSupersededException : RuntimeException("Replaced by a newer queue request")

/**
 * What to tell the user when a queue action failed. Null when there is nothing to say: a newer
 * request took over, and reports for itself.
 */
fun queueFailureMessage(e: Throwable): String? =
    if (e is QueueBuildSupersededException) null else e.message ?: "Queue action failed"

/**
 * Owns every "hand control of Now Playing back to real HEOS" action, so the rule that goes with them
 * can't be forgotten at a new call site.
 *
 * That rule: starting real HEOS playback must clear the bridge queue. The bridge's `play_stream`
 * tracks have no real HEOS queue behind them, so `BridgeQueueState.currentItem` is what
 * `PlayerUiState.isBridgeModeActive` reads to decide whether the app's own transport controls and
 * Now Playing follow the bridge or the receiver. Leave it set after the user has explicitly started
 * a real queue item and the UI keeps showing the finished bridge track while the receiver plays
 * something else.
 *
 * It was previously spelled out by hand at five call sites across the two control surfaces - and
 * missing from a sixth, `PlayerViewModel.playQueueItem`, the direct analogue of the LAN API's
 * `/queue/play`, which did have it. Baking it into the wrapper means the seventh call site gets it
 * for free.
 *
 * [starting] clears only after [action] returns normally: a failed `addToQueue` never started real
 * playback, so relinquishing bridge ownership there would leave nothing driving Now Playing at all.
 */
@Singleton
class HeosPlaybackStarter @Inject constructor(private val bridgeQueue: BridgeQueueClearer) {

    /** Runs [action], then relinquishes bridge-mode ownership. Propagates whatever [action] throws. */
    suspend fun <T> starting(action: suspend () -> T): T {
        val result = action()
        bridgeQueue.clear()
        return result
    }

    /**
     * One queued piece of work: a single add, a multi-part build, or a jump within the queue. A
     * running one is never cancelled - see [serialized] - only flagged, and it stops itself at the
     * next point where the receiver has finished taking in what it was sent.
     */
    private class Work(val done: CompletableDeferred<Any?>) {
        lateinit var job: Job

        @Volatile var superseded = false
    }

    // Every command that changes the queue runs here: in a scope of the app's own rather than the
    // caller's, and one at a time.
    private val workScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val workLock = Mutex()
    private val stateLock = Any()
    private var running: Work? = null
    private val waiting = mutableListOf<Work>()

    private val _isChangingQueue = MutableStateFlow(false)

    /** True while queue changes are being sent - the receiver is best asked for little meanwhile. */
    val isChangingQueue: StateFlow<Boolean> = _isChangingQueue.asStateFlow()

    /**
     * Runs [action] once every earlier queue change has finished, and keeps it running if the caller
     * goes away. Paced multi-part builds take a minute or more, which is what made both of these
     * matter:
     *
     * - **One at a time.** Two interleaved builds - a second "play from here", or Play All alongside
     *   one, from the app or the LAN API - mixed into one out-of-order queue, the second's
     *   `clear_queue` landing among the first's adds; a single "play now" mid-build was buried under
     *   the build's later adds and its final play. A command arriving while the receiver is still
     *   taking in an add is also what wedges `get_queue` (see the heos-avr-protocol notes).
     * - **Outliving the caller.** A replace clears the queue first and plays only after the last
     *   add, so cancelling it part way - its screen going away - left a cleared, half-filled queue
     *   and silence. Cancelling the caller now only stops it waiting.
     *
     * When [supersedes] (a replace, or "play now"), work still waiting is dropped and the running
     * work is *flagged*, not cancelled: it stops at its next [checkpoint] - for a build, right after
     * an add has settled - so the new work's first command never lands mid-ingest. Callers whose work
     * was dropped or stopped get [QueueBuildSupersededException].
     */
    private suspend fun serialized(supersedes: Boolean, action: suspend (checkpoint: () -> Unit) -> Any?): Any? {
        val work = Work(CompletableDeferred())
        synchronized(stateLock) {
            if (supersedes) {
                running?.superseded = true
                waiting.forEach { it.job.cancel() }
                waiting.clear()
            }
            waiting += work
            work.job = workScope.launch {
                workLock.withLock {
                    synchronized(stateLock) {
                        waiting.remove(work)
                        running = work
                        _isChangingQueue.value = true
                    }
                    try {
                        val checkpoint = { if (work.superseded) throw QueueBuildSupersededException() }
                        work.done.complete(action(checkpoint))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        work.done.completeExceptionally(e)
                    } finally {
                        synchronized(stateLock) {
                            if (running === work) {
                                running = null
                                _isChangingQueue.value = false
                            }
                        }
                    }
                }
            }
            // However the job ends - including dropped while still waiting, or before it ever ran -
            // the caller must not be left waiting. A no-op once done is already complete.
            work.job.invokeOnCompletion { work.done.completeExceptionally(QueueBuildSupersededException()) }
        }
        return work.done.await()
    }

    suspend fun addToQueue(
        client: HeosClient,
        pid: String,
        sid: String,
        cid: String,
        mid: String?,
        criteria: AddCriteria,
    ) {
        val supersedes = criteria == AddCriteria.PlayNow || criteria == AddCriteria.ReplaceAndPlay
        serialized(supersedes) {
            starting { client.addToQueue(pid = pid, sid = sid, cid = cid, mid = mid, criteria = criteria) }
        }
    }

    /**
     * Queues a whole resolved subtree - see [addAllToQueue] in `:core:heos` for the sequencing, which
     * lives there so the headless server inherits it rather than restating it - one build at a time,
     * see [serialized].
     *
     * The superseded check rides on [addAllToQueue]'s `onQueued`, which it calls only after each
     * part has settled on the receiver, so a stopped build never leaves an add half taken in, and
     * never sends its final play.
     *
     * The bridge queue is cleared once at the end rather than per part - clearing per part would just
     * re-clear an already-empty queue on every iteration after the first.
     */
    suspend fun addAll(
        client: HeosClient,
        pid: String,
        targets: List<QueueTarget>,
        criteria: AddCriteria,
        onQueued: (completed: Int) -> Unit = {},
    ) {
        serialized(supersedes = criteria == AddCriteria.ReplaceAndPlay) { checkpoint ->
            starting {
                client.addAllToQueue(pid, targets, criteria) { completed ->
                    checkpoint()
                    onQueued(completed)
                }
            }
        }
    }

    /** Waits its turn like the rest but doesn't stop a build: the queue it jumps within is the build's. */
    suspend fun playQueueItem(client: HeosClient, pid: String, qid: Int) {
        serialized(supersedes = false) { starting { client.playQueueItem(pid, qid) } }
    }
}
