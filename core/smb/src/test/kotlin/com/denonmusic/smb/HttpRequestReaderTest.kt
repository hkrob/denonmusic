package com.denonmusic.smb

import org.junit.jupiter.api.Test
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HttpRequestReaderTest {

    private fun reader(text: String, maxLineChars: Int = 16, maxTotalChars: Int = 64) =
        HttpRequestReader(text.byteInputStream(Charsets.US_ASCII), maxLineChars, maxTotalChars)

    private fun readerAt(text: String, clock: () -> Long) =
        HttpRequestReader(text.byteInputStream(Charsets.US_ASCII), 64, 256, deadlineMillis = 1_000, clockNanos = clock)

    @Test
    fun `reads CRLF and bare LF lines, then null at end of stream`() {
        val r = reader("GET / HTTP/1.1\r\nHost: x\n")

        assertEquals("GET / HTTP/1.1", r.readLine())
        assertEquals("Host: x", r.readLine())
        assertNull(r.readLine())
        assertFalse(r.lastLineRejected)
    }

    @Test
    fun `a final line with no terminator is still returned`() {
        val r = reader("abc")

        assertEquals("abc", r.readLine())
        assertNull(r.readLine())
    }

    @Test
    fun `an over-long line is consumed to its end, cut short, and flagged`() {
        val r = reader("a".repeat(40) + "\r\nnext\r\n")

        assertEquals("a".repeat(16), r.readLine())
        assertTrue(r.lastLineRejected)
        // The rest of the long line was discarded, not left to be misread as the next one.
        assertEquals("next", r.readLine())
        assertFalse(r.lastLineRejected)
    }

    @Test
    fun `a line of exactly the limit is not an overflow`() {
        val r = reader("a".repeat(16) + "\r\n")

        assertEquals("a".repeat(16), r.readLine())
        assertFalse(r.lastLineRejected)
    }

    @Test
    fun `a request past the total limit is abandoned`() {
        val r = reader("a".repeat(200))

        assertFailsWith<IOException> { r.readLine() }
    }

    @Test
    fun `headers are lower-cased, trimmed, and stop at the blank line`() {
        val r = reader("Range:  bytes=0-1 \r\nnonsense\r\nX-A: b\r\n\r\nbody", maxLineChars = 64, maxTotalChars = 256)

        assertEquals(mapOf("range" to "bytes=0-1", "x-a" to "b"), r.readHeaders())
        assertEquals("body", r.readLine())
    }

    @Test
    fun `a bare CR flags the line instead of gluing its two halves together`() {
        val r = reader("token=sec\rret\r\nnext\r\n")

        r.readLine()
        assertTrue(r.lastLineRejected)
        assertEquals("next", r.readLine())
        assertFalse(r.lastLineRejected)
    }

    @Test
    fun `a CR at end of stream is flagged too`() {
        val r = reader("abc\r")

        assertEquals("abc", r.readLine())
        assertTrue(r.lastLineRejected)
    }

    @Test
    fun `rejected header lines are dropped, not fatal, and the blank line still ends the headers`() {
        val text = "Cookie: " + "c".repeat(100) + "\r\nX-B: a\rb\r\nRange: bytes=0-1\r\n\r\nbody"
        val r = reader(text, maxLineChars = 32, maxTotalChars = 512)

        assertEquals(mapOf("range" to "bytes=0-1"), r.readHeaders())
        assertFalse(r.lastLineRejected)
        assertEquals("body", r.readLine())
    }

    @Test
    fun `a request that trickles in past the overall deadline is abandoned`() {
        var now = 0L
        // Each read takes 300ms of "time": well inside any per-read timeout, but four of them
        // outlast the one-second deadline for the request as a whole.
        val r = readerAt("GET / HTTP/1.1\r\n") { now.also { now += 300_000_000 } }

        assertFailsWith<IOException> { r.readLine() }
    }

    @Test
    fun `a request that arrives within the deadline is read normally`() {
        val r = readerAt("GET / HTTP/1.1\r\n") { 0L }

        assertEquals("GET / HTTP/1.1", r.readLine())
    }
}
