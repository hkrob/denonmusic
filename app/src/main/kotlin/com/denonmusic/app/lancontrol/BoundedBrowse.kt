package com.denonmusic.app.lancontrol

import com.denonmusic.heos.BrowseItem
import com.denonmusic.heos.HeosClient
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.transformWhile

/** What one `/browse` request answers with. [isTruncated] when the folder holds more than [items]. */
class BoundedListing(val items: List<BrowseItem>, val isPlayableContainer: Boolean, val isTruncated: Boolean)

/**
 * A folder's rows, page after page, up to [maxRows] or [maxMillis], whichever comes first. One page is
 * too little - 50 rows of a longer folder, with nothing to say so - and all of them is too much: a
 * library's "All tracks" runs to tens of thousands of rows, minutes of traffic for one web request.
 */
suspend fun HeosClient.browseBounded(
    sid: String,
    cid: String?,
    maxRows: Int = 500,
    maxMillis: Long = 8_000,
): BoundedListing {
    val items = mutableListOf<BrowseItem>()
    var playable = false
    var truncated = false
    val deadline = System.nanoTime() + maxMillis * 1_000_000
    browseAll(sid, cid).transformWhile<_, Unit> { page ->
        items += page.items
        playable = playable || page.isPlayableContainer
        val stop = items.size >= maxRows || System.nanoTime() >= deadline
        truncated = stop && (page.count == 0 || items.size < page.count)
        !stop
    }.collect()
    return BoundedListing(items, playable, truncated)
}
