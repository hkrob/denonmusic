package com.denonmusic.app.heos

import com.denonmusic.heos.BrowseItem
import com.denonmusic.heos.QueueTarget
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PlayFromHereTest {

    private fun track(mid: String, cid: String? = null) = BrowseItem(
        name = "Track $mid",
        imageUrl = null,
        mediaType = "song",
        cid = cid,
        mid = mid,
        isContainer = false,
        isPlayable = true,
        artist = null,
        album = null,
        sid = null,
    )

    private fun folder(cid: String) = BrowseItem(
        name = "Folder $cid",
        imageUrl = null,
        mediaType = "container",
        cid = cid,
        mid = null,
        isContainer = true,
        isPlayable = false,
        artist = null,
        album = null,
        sid = null,
    )

    private fun mids(targets: List<QueueTarget>) = targets.map { it.mid }

    @Test
    fun `starts at the chosen track and keeps every track after it, in order`() {
        val items = listOf(track("1"), track("2"), track("3"), track("4"))

        val targets = PlayFromHere.targets(items, sid = "1024", cid = "album", startMid = "2", indexHint = 1)

        assertEquals(listOf("2", "3", "4"), mids(targets))
        assertTrue(targets.all { it.sid == "1024" && it.cid == "album" })
    }

    @Test
    fun `the last track alone is a single target`() {
        val items = listOf(track("1"), track("2"))

        assertEquals(listOf("2"), mids(PlayFromHere.targets(items, "1024", "album", "2", 1)))
    }

    @Test
    fun `folders after the chosen track are left out rather than queued`() {
        val items = listOf(track("1"), track("2"), folder("bonus"), track("3"))

        assertEquals(listOf("2", "3"), mids(PlayFromHere.targets(items, "1024", "album", "2", 1)))
    }

    @Test
    fun `the hinted row wins when the same track is in the folder twice`() {
        val items = listOf(track("a"), track("x"), track("b"), track("x"), track("c"))

        assertEquals(listOf("x", "c"), mids(PlayFromHere.targets(items, "1024", "album", "x", 3)))
    }

    @Test
    fun `a stale hint falls back to wherever the track is now`() {
        // The folder gained a track above it between being shown and being re-read.
        val items = listOf(track("new"), track("1"), track("2"), track("3"))

        assertEquals(listOf("2", "3"), mids(PlayFromHere.targets(items, "1024", "album", "2", 1)))
    }

    @Test
    fun `a track that has gone from the folder gives nothing to queue`() {
        assertEquals(emptyList(), PlayFromHere.targets(listOf(track("1")), "1024", "album", "gone", 0))
    }

    @Test
    fun `a track's own cid is kept, and the level's fills in when it has none`() {
        val items = listOf(track("1", cid = "own"), track("2"))

        val targets = PlayFromHere.targets(items, "1024", "level", "1", 0)

        assertEquals(listOf("own", "level"), targets.map { it.cid })
    }

    @Test
    fun `a source root with no cid sends an empty one, as a single-track queue does`() {
        val targets = PlayFromHere.targets(listOf(track("1")), "1024", cid = null, startMid = "1", indexHint = 0)

        assertEquals("", targets.single().cid)
    }

    @Test
    fun `a huge flat listing is capped rather than queued for minutes before anything plays`() {
        val items = (1..500).map { track(it.toString()) }

        val targets = PlayFromHere.targets(items, "1024", "all", "1", 0)

        assertEquals(PlayFromHere.MAX_TRACKS, targets.size)
        assertEquals("1", targets.first().mid)
    }
}
