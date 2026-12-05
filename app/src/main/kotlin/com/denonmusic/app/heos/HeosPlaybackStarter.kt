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

    suspend fun addToQueue(
        client: HeosClient,
        pid: String,
        sid: String,
        cid: String,
        mid: String?,
        criteria: AddCriteria,
    ) = starting { client.addToQueue(pid = pid, sid = sid, cid = cid, mid = mid, criteria = criteria) }

    // Every multi-part queue build, from any screen or the LAN API, runs here: in a scope of the
    // app's own rather than the caller's, and one at a time.
    private val buildScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val buildLock = Mutex()
    private val inFlightLock = Any()
    private var inFlight: Pair<Job, CompletableDeferred<Unit>>? = null

    /**
     * Queues a whole resolved subtree - see [addAllToQueue] in `:core:heos` for the sequencing, which
     * lives there so the headless server inherits it rather than restating it.
     *
     * The bridge queue is cleared once at the end rather than per part - clearing per part would just
     * re-clear an already-empty queue on every iteration after the first.
     *
     * A paced build can take a minute or more, so two things are guarded here:
     *
     * - **One build at a time.** Two interleaved builds - a second "play from here", or Play All
     *   alongside one, from the app or the LAN API - mixed their tracks into one out-of-order queue,
     *   the second's `clear_queue` landing in the middle of the first's adds. A new [AddCriteria.ReplaceAndPlay]
     *   cancels the build in flight (its caller gets [QueueBuildSupersededException]) and starts once
     *   that one has stopped; anything else waits its turn.
     * - **It outlives the caller.** A replace clears the queue first and plays only after the last
     *   add, so cancelling it part way - the screen that started it going away - left a cleared,
     *   half-filled queue and silence. Cancelling the caller now only stops it waiting; the build
     *   itself runs on. Commands carry sequence numbers (`HeosConnection`), so a superseded build's
     *   late reply can't be taken for the next build's.
     */
    suspend fun addAll(
        client: HeosClient,
        pid: String,
        targets: List<QueueTarget>,
        criteria: AddCriteria,
        onQueued: (completed: Int) -> Unit = {},
    ) {
        val done = CompletableDeferred<Unit>()
        synchronized(inFlightLock) {
            if (criteria == AddCriteria.ReplaceAndPlay) {
                inFlight?.let { (job, superseded) ->
                    superseded.completeExceptionally(QueueBuildSupersededException())
                    job.cancel()
                }
            }
            val job = buildScope.launch {
                buildLock.withLock {
                    try {
                        starting { client.addAllToQueue(pid, targets, criteria, onQueued) }
                        done.complete(Unit)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        done.completeExceptionally(e)
                    }
                }
            }
            inFlight = job to done
            // Whichever way the job ends - including cancelled while still waiting for the lock, or
            // before it ever ran - the caller must not be left waiting.
            job.invokeOnCompletion {
                done.completeExceptionally(QueueBuildSupersededException())
                synchronized(inFlightLock) { if (inFlight?.first === job) inFlight = null }
            }
        }
        done.await()
    }

    suspend fun playQueueItem(client: HeosClient, pid: String, qid: Int) =
        starting { client.playQueueItem(pid, qid) }
}
