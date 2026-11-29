package com.denonmusic.app.heos

import com.denonmusic.heos.BrowseItem
import com.denonmusic.heos.HeosClient
import com.denonmusic.heos.QueueTarget

/**
 * "Play from here": the chosen track and every track after it at the same level, as the queue
 * targets [HeosPlaybackStarter.addAll] takes. Shared by Browse and the LAN control API, so the two
 * agree on which tracks "after it" means.
 *
 * Each track is its own single-track add, and those are what `addAllToQueue` has to pace one by one
 * (see its `awaitQueueSettled`) - and playback starts only once the last of them has landed. Queueing
 * the whole folder in one add and jumping to the chosen track's qid would be faster, but it leaves
 * the earlier tracks in the queue, and both the browse-order-to-qid mapping and a `play_queue` sent
 * that soon after an add are unmeasured against the receiver.
 */
object PlayFromHere {

    /**
     * A ceiling on how many tracks one play-from-here queues. Pacing cost about 2 s per track before
     * anything played - 20 tracks from a Plex DLNA album took 40 s on the real receiver, 2026-11-29 -
     * so this keeps the silent wait under two minutes even on a library-wide flat listing. The rest
     * is a "play all" away.
     */
    const val MAX_TRACKS = 50

    /**
     * Slices [items] - one complete browse level - from the track whose mid is [startMid].
     *
     * [indexHint] is where the caller saw that track. It is preferred when the row there still has
     * [startMid], so a folder holding the same track twice starts from the copy that was picked;
     * otherwise the first track with [startMid] is used, which covers a listing that shifted between
     * being shown and being re-read. Empty if [startMid] is no longer at this level at all.
     *
     * `cid` falls back to the level's own exactly as `BrowseViewModel.queue` does for a single track.
     */
    fun targets(items: List<BrowseItem>, sid: String, cid: String?, startMid: String, indexHint: Int): List<QueueTarget> {
        val start = indexHint.takeIf { items.getOrNull(it)?.let { item -> item.isTrack && item.mid == startMid } == true }
            ?: items.indexOfFirst { it.isTrack && it.mid == startMid }
        if (start == -1) return emptyList()
        return items.drop(start)
            .filter { it.isTrack }
            .take(MAX_TRACKS)
            .map { QueueTarget(sid = sid, cid = it.cid ?: cid.orEmpty(), mid = it.mid) }
    }

    /**
     * [targets] over a fresh, complete read of the level. Not the listing on screen: Browse paints a
     * level page by page as it arrives (and from cache first), so a long-press before the last page
     * lands would silently drop every track after it.
     */
    suspend fun fromLevel(client: HeosClient, sid: String, cid: String?, startMid: String, indexHint: Int): List<QueueTarget> {
        val items = mutableListOf<BrowseItem>()
        client.browseAll(sid, cid).collect { page -> items += page.items }
        return targets(items, sid, cid, startMid, indexHint)
    }
}
