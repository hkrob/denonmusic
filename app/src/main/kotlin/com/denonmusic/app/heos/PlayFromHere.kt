package com.denonmusic.app.heos

import com.denonmusic.heos.BrowseItem
import com.denonmusic.heos.HeosClient
import com.denonmusic.heos.QueueTarget
import kotlinx.coroutines.flow.takeWhile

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

    /** What to queue, and whether [MAX_TRACKS] cut it short of the end of the level. */
    data class Slice(val targets: List<QueueTarget>, val truncated: Boolean)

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
    fun slice(items: List<BrowseItem>, sid: String, cid: String?, startMid: String, indexHint: Int): Slice {
        val start = startIndex(items, startMid, indexHint)
        if (start == -1) return Slice(emptyList(), truncated = false)
        val tracks = items.drop(start).filter { it.isTrack }
        return Slice(
            targets = tracks.take(MAX_TRACKS).map { QueueTarget(sid = sid, cid = it.cid ?: cid.orEmpty(), mid = it.mid) },
            truncated = tracks.size > MAX_TRACKS,
        )
    }

    private fun startIndex(items: List<BrowseItem>, startMid: String, indexHint: Int): Int =
        indexHint.takeIf { items.getOrNull(it)?.let { item -> item.isTrack && item.mid == startMid } == true }
            ?: items.indexOfFirst { it.isTrack && it.mid == startMid }

    /**
     * [slice] over a fresh read of the level, for a caller without a complete listing in hand (the
     * LAN API, or Browse before its own listing has finished). Reads page by page and stops once it
     * has the chosen track and [MAX_TRACKS] more after it - a library-wide flat listing otherwise
     * meant reading every page before anything was queued. One track beyond the cap is enough to
     * know the slice was [Slice.truncated].
     */
    suspend fun fromLevel(client: HeosClient, sid: String, cid: String?, startMid: String, indexHint: Int): Slice {
        val items = mutableListOf<BrowseItem>()
        client.browseAll(sid, cid)
            .takeWhile { page ->
                items += page.items
                !hasEnough(items, startMid, indexHint)
            }
            .collect { }
        return slice(items, sid, cid, startMid, indexHint)
    }

    private fun hasEnough(items: List<BrowseItem>, startMid: String, indexHint: Int): Boolean {
        // The hint is only trusted once the read has reached it - before that, an earlier copy of the
        // same track could be taken for the one picked.
        if (items.size <= indexHint) return false
        val start = startIndex(items, startMid, indexHint)
        return start != -1 && items.drop(start).count { it.isTrack } > MAX_TRACKS
    }
}

/**
 * The confirmation every "play from here" shows: how many tracks went in, and - when the cap cut the
 * rest of the folder or playlist off - that it did, rather than leaving the queue to end early
 * unexplained. Singular and plural both read right.
 */
fun playFromHereMessage(startName: String, queued: Int, truncated: Boolean, skippedUnmatched: Int = 0): String {
    val after = queued - 1
    val rest = when {
        after <= 0 -> ""
        after == 1 -> " and the track after it"
        else -> " and the $after tracks after it"
    }
    val notes = buildList {
        if (truncated) add("stopped at ${PlayFromHere.MAX_TRACKS} tracks; Play All queues the rest")
        if (skippedUnmatched > 0) add("$skippedUnmatched not matched, skipped")
    }
    return "Playing from here: $startName$rest" + if (notes.isEmpty()) "" else " (${notes.joinToString("; ")})"
}
