package com.denonmusic.app.player

import com.denonmusic.app.bridge.BridgeQueueController
import com.denonmusic.heos.HeosClient
import com.denonmusic.heos.PlayState
import com.denonmusic.heos.resumePlayback
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Play, pause, stop and skip, for every surface that has the buttons: the screens, the notification
 * and media session, and the LAN control API.
 *
 * One implementation because each has to know two things that are easy to forget: a `play_stream`
 * track has no HEOS queue behind it, so while the SMB bridge is driving the receiver "next" steps
 * this app's own queue; and a stopped player needs more than "play" - see [resumePlayback].
 */
@Singleton
class PlaybackTransport @Inject constructor(private val bridge: BridgeQueueController) {

    private val bridgeActive: Boolean get() = bridge.state.value.currentItem != null

    suspend fun setPlayState(client: HeosClient, pid: String, state: PlayState) {
        when (state) {
            PlayState.Play -> if (!bridge.restartIfStopped()) client.resumePlayback(pid)
            PlayState.Pause -> client.setPlayState(pid, state)
            PlayState.Stop -> {
                bridge.stopRequested()
                client.setPlayState(pid, state)
            }
        }
    }

    suspend fun next(client: HeosClient, pid: String) {
        if (bridgeActive) bridge.next() else client.playNext(pid)
    }

    suspend fun previous(client: HeosClient, pid: String) {
        if (bridgeActive) bridge.previous() else client.playPrevious(pid)
    }
}
