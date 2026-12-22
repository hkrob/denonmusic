package com.denonmusic.app.player

import com.denonmusic.heos.HeosClient
import com.denonmusic.heos.PlayState
import com.denonmusic.heos.resumePlayback
import javax.inject.Inject
import javax.inject.Singleton

/** The SMB bridge queue's own transport - see [com.denonmusic.app.bridge.BridgeQueueController]. */
interface BridgeTransport {
    /** True while the bridge's current item, not a HEOS queue, is what the receiver was last given. */
    val isActive: Boolean

    /** Starts the current item over. */
    fun restart()

    /** The user is stopping it, so the `stop` event about to arrive is not a track that ended. */
    fun stopRequested()

    /** The stop didn't reach the receiver after all. */
    fun stopFailed()

    fun next()

    fun previous()
}

/**
 * Play, pause, stop and skip, for every surface that has the buttons: the screens, the notification
 * and media session, and the LAN control API.
 *
 * One implementation because each has to know two things that are easy to forget: a `play_stream`
 * track has no HEOS queue behind it, so while the SMB bridge is driving the receiver "next" steps
 * this app's own queue; and a stopped player needs more than "play" - see [resumePlayback].
 */
@Singleton
class PlaybackTransport @Inject constructor(private val bridge: BridgeTransport) {

    suspend fun setPlayState(client: HeosClient, pid: String, state: PlayState) {
        when (state) {
            PlayState.Play -> play(client, pid)
            PlayState.Pause -> client.setPlayState(pid, state)
            PlayState.Stop -> {
                bridge.stopRequested()
                try {
                    client.setPlayState(pid, state)
                } catch (e: Exception) {
                    bridge.stopFailed()
                    throw e
                }
            }
        }
    }

    /** Never [resumePlayback] for the bridge: that starts the HEOS queue, which is other music. */
    private suspend fun play(client: HeosClient, pid: String) {
        when {
            !bridge.isActive -> client.resumePlayback(pid)
            client.getPlayState(pid) == PlayState.Stop -> bridge.restart()
            else -> client.setPlayState(pid, PlayState.Play)
        }
    }

    suspend fun next(client: HeosClient, pid: String) {
        if (bridge.isActive) bridge.next() else client.playNext(pid)
    }

    suspend fun previous(client: HeosClient, pid: String) {
        if (bridge.isActive) bridge.previous() else client.playPrevious(pid)
    }
}
