package com.denonmusic.app.queue

import com.denonmusic.app.player.withoutQid
import com.denonmusic.heos.QueueItem
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

/** What lets two rows be swiped away in quick succession without the second taking the wrong track. */
class QueueRowsTest {

    private fun item(qid: Int, mid: String) =
        QueueItem(qid = qid, mid = mid, song = mid, album = "", artist = "", imageUrl = null)

    @Test
    fun `later rows move up a place when one is removed`() {
        val queue = listOf(item(1, "a"), item(2, "b"), item(3, "c"))

        assertEquals(listOf(1 to "a", 2 to "c"), queue.withoutQid(2).map { it.qid to it.mid })
    }

    @Test
    fun `a row keeps its key when one above it goes`() {
        val queue = listOf(item(1, "a"), item(2, "b"), item(3, "c"))

        assertEquals(listOf("b#1", "c#1"), rowKeys(queue.withoutQid(1)) { it.mid })
    }

    @Test
    fun `a track queued twice has two keys`() {
        assertEquals(listOf("a#1", "b#1", "a#2"), rowKeys(listOf("a", "b", "a")) { it })
    }
}
