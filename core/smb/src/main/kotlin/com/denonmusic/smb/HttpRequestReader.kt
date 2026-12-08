package com.denonmusic.smb

import java.io.BufferedReader
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader

/**
 * Reads the request line and headers of one HTTP request, with a ceiling on how much it will hold
 * and how long it will wait.
 *
 * Both of this app's servers ([SmbBridgeServer] and the app's LAN control server) listen on
 * `0.0.0.0` and read these lines before they know who is asking. `BufferedReader.readLine` has no
 * limit of its own, so anything on the LAN could feed either one a line that never ends and have
 * the phone buffer it until the process ran out of memory.
 *
 * A line longer than [maxLineChars] is read to its end and thrown away rather than abandoned
 * half-way, and [lastLineRejected] records that it happened: the caller can then still read the
 * headers and answer with a proper 400, where closing a socket with unread bytes on it resets the
 * connection and the client never sees the status. [maxTotalChars] bounds that patience - past it
 * the request is not worth an answer.
 *
 * [deadlineMillis] bounds the whole request, which a socket read timeout cannot: that limits each
 * `read()`, so a client sending one byte every few seconds would hold its connection (and its slot
 * under [ConnectionLimiter]) for as long as [maxTotalChars] lasted - weeks. The deadline is checked
 * between reads, so a request can overrun it by at most the socket's own read timeout.
 */
class HttpRequestReader(
    input: InputStream,
    private val maxLineChars: Int = MAX_LINE_CHARS,
    private val maxTotalChars: Int = MAX_TOTAL_CHARS,
    deadlineMillis: Long = REQUEST_DEADLINE_MILLIS,
    private val clockNanos: () -> Long = System::nanoTime,
) {
    private val reader = BufferedReader(InputStreamReader(input, Charsets.US_ASCII))
    private var consumed = 0
    private val deadlineNanos = clockNanos() + deadlineMillis * 1_000_000

    /**
     * True when the line [readLine] last returned can't be trusted as written: it was cut short at
     * [maxLineChars], or it held a carriage return that wasn't part of a CRLF. A bare CR used to be
     * dropped, which glued the text either side of it together - `token=sec\rret` read as
     * `token=secret` - so such a line is now flagged instead of repaired.
     */
    var lastLineRejected: Boolean = false
        private set

    /** The next line without its terminator, or null at end of stream. */
    fun readLine(): String? {
        val line = StringBuilder()
        var rejected = false
        var sawAnything = false
        var afterCr = false
        while (true) {
            val c = reader.read()
            if (clockNanos() - deadlineNanos > 0) throw IOException("HTTP request too slow")
            if (c == -1) {
                lastLineRejected = rejected || afterCr
                return if (sawAnything) line.toString() else null
            }
            sawAnything = true
            if (++consumed > maxTotalChars) throw IOException("HTTP request too large")
            if (c == '\n'.code) {
                lastLineRejected = rejected
                return line.toString()
            }
            if (afterCr) rejected = true
            afterCr = c == '\r'.code
            if (afterCr) continue
            if (line.length < maxLineChars) line.append(c.toChar()) else rejected = true
        }
    }

    /**
     * Header names lower-cased, up to the blank line that ends them. A rejected header line (see
     * [lastLineRejected]) is left out rather than failing the request: neither server reads more
     * than one or two headers, and a browser's oversized `Cookie` is no reason to refuse it.
     */
    fun readHeaders(): Map<String, String> {
        val headers = LinkedHashMap<String, String>()
        while (true) {
            val line = readLine() ?: break
            if (line.isEmpty() && !lastLineRejected) break
            if (lastLineRejected) continue
            val colon = line.indexOf(':')
            if (colon == -1) continue
            headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
        }
        lastLineRejected = false
        return headers
    }

    companion object {
        /** Generous for a request line or header: this app's own longest is an SMB path in a query. */
        const val MAX_LINE_CHARS: Int = 8 * 1024

        const val MAX_TOTAL_CHARS: Int = 256 * 1024

        /** A real client sends its whole request in one packet; this is pure allowance for a slow link. */
        const val REQUEST_DEADLINE_MILLIS: Long = 15_000
    }
}
