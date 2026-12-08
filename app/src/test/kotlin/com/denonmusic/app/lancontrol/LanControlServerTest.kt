package com.denonmusic.app.lancontrol

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.ServerSocket
import java.net.Socket
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@Timeout(10)
class LanControlServerTest {

    private var server: LanControlServer? = null

    @AfterEach
    fun tearDown() {
        server?.close()
    }

    private fun startServer(
        token: String? = "secret",
        handle: (LanControlRequest) -> LanControlResponse = { LanControlResponse.ok("""{"ok":true}""") },
    ): LanControlServer {
        val s = LanControlServer(authToken = { token }, handle = handle)
        // Port 0: an ephemeral port for the test, unlike the real fixed LAN_CONTROL_PORT - avoids
        // fighting other tests/processes for one specific port.
        assertTrue(s.start(freePort()))
        server = s
        return s
    }

    private fun freePort(): Int = ServerSocket(0).use { it.localPort }

    private fun request(
        port: Int,
        method: String,
        path: String,
        tokenHeader: String? = "secret",
        extraHeader: String? = null,
    ): HttpResponse {
        Socket("127.0.0.1", port).use { socket ->
            val out = socket.getOutputStream()
            val requestText = buildString {
                append("$method $path HTTP/1.1\r\n")
                append("Host: 127.0.0.1\r\n")
                tokenHeader?.let { append("X-Lan-Control-Token: $it\r\n") }
                extraHeader?.let { append("$it\r\n") }
                append("\r\n")
            }
            out.write(requestText.toByteArray(Charsets.US_ASCII))
            out.flush()

            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
            val statusLine = reader.readLine() ?: ""
            val status = statusLine.split(' ').getOrNull(1)?.toIntOrNull() ?: -1
            val headers = LinkedHashMap<String, String>()
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon != -1) headers[line.substring(0, colon).lowercase()] = line.substring(colon + 1).trim()
            }
            val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
            val bodyChars = CharArray(contentLength)
            var readTotal = 0
            while (readTotal < contentLength) {
                val n = reader.read(bodyChars, readTotal, contentLength - readTotal)
                if (n == -1) break
                readTotal += n
            }
            return HttpResponse(status, headers, String(bodyChars, 0, readTotal))
        }
    }

    private data class HttpResponse(val status: Int, val headers: Map<String, String>, val body: String)

    @Test
    fun `a request with the correct token header reaches the handler`() {
        val s = startServer(handle = { LanControlResponse.ok("""{"hello":"world"}""") })

        val response = request(s.port, "GET", "/status")

        assertEquals(200, response.status)
        assertEquals("""{"hello":"world"}""", response.body)
        assertEquals("application/json; charset=utf-8", response.headers["content-type"])
    }

    @Test
    fun `a missing token is rejected with 401 before the handler ever runs`() {
        var handlerCalled = false
        val s = startServer(handle = { handlerCalled = true; LanControlResponse.ok("{}") })

        val response = request(s.port, "GET", "/status", tokenHeader = null)

        assertEquals(401, response.status)
        assertTrue(!handlerCalled)
    }

    @Test
    fun `a wrong token is rejected with 401`() {
        val s = startServer(token = "secret")

        val response = request(s.port, "GET", "/status", tokenHeader = "wrong")

        assertEquals(401, response.status)
    }

    @Test
    fun `no configured token rejects every request, even with one presented`() {
        val s = startServer(token = null)

        val response = request(s.port, "GET", "/status")

        assertEquals(401, response.status)
    }

    @Test
    fun `an unknown path reaches the handler, which can 404 it`() {
        val s = startServer(handle = { LanControlResponse.notFound() })

        val response = request(s.port, "GET", "/nonexistent")

        assertEquals(404, response.status)
    }

    @Test
    fun `query parameters are parsed and decoded for the handler`() {
        var seen: Map<String, String>? = null
        val s = startServer(handle = { req -> seen = req.query; LanControlResponse.ok("{}") })

        request(s.port, "POST", "/volume?level=42&note=a%20b")

        assertEquals(mapOf("level" to "42", "note" to "a b"), seen)
    }

    @Test
    fun `token can also be presented as a query parameter`() {
        val s = startServer(token = "secret")

        val response = request(s.port, "GET", "/status?token=secret", tokenHeader = null)

        assertEquals(200, response.status)
    }

    @Test
    fun `a handler exception becomes a 500 rather than killing the connection`() {
        val s = startServer(handle = { throw IllegalStateException("boom") })

        val response = request(s.port, "GET", "/status")

        assertEquals(500, response.status)
        assertTrue(response.body.contains("boom"))
    }

    @Test
    fun `a malformed percent escape is a 400, not an uncaught exception on the client thread`() {
        // URLDecoder throws IllegalArgumentException on "%zz". Uncaught on a plain thread that is
        // only a stack trace under a JVM test, but on Android it takes the whole process down - and
        // the query string is parsed before the token is checked, so no token was needed to do it.
        val uncaught = java.util.concurrent.atomic.AtomicReference<Throwable?>()
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> uncaught.set(e) }
        try {
            val s = startServer()

            val response = request(s.port, "GET", "/status?x=%zz", tokenHeader = null)

            assertEquals(400, response.status)
            assertEquals(null, uncaught.get())
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(previous)
        }
    }

    @Test
    fun `a control character in a query value is rejected before the handler runs`() {
        // Both receiver protocols are line-based: a CR smuggled into `mnemonic` or `cid` would end
        // the intended command and start a second one of the caller's choosing.
        var handlerCalled = false
        val s = startServer(handle = { handlerCalled = true; LanControlResponse.ok("{}") })

        val response = request(s.port, "POST", "/input?mnemonic=NET%0DMV98")

        assertEquals(400, response.status)
        assertTrue(!handlerCalled)
    }

    @Test
    fun `a client that connects and says nothing is dropped instead of holding a thread forever`() {
        val s = LanControlServer(authToken = { "secret" }, handle = { LanControlResponse.ok("{}") }, readTimeoutMillis = 200)
        assertTrue(s.start(freePort()))
        server = s

        Socket("127.0.0.1", s.port).use { socket ->
            socket.soTimeout = 5_000
            // No request sent. The server closing its end shows up here as end-of-stream.
            assertEquals(-1, socket.getInputStream().read())
        }
    }

    @Test
    fun `an oversized request line is refused rather than buffered without limit`() {
        val s = startServer()

        val response = request(s.port, "GET", "/status?pad=" + "a".repeat(64 * 1024))

        assertEquals(400, response.status)
    }

    @Test
    fun `a bare CR in the request line is a 400, not two halves glued into a valid token`() {
        var handlerCalled = false
        val s = startServer(handle = { handlerCalled = true; LanControlResponse.ok("{}") })

        val response = request(s.port, "GET", "/status?token=sec\rret", tokenHeader = null)

        assertEquals(400, response.status)
        assertTrue(!handlerCalled)
    }

    @Test
    fun `an oversized header does not stop the web UI loading`() {
        val s = startServer()

        val response = request(s.port, "GET", "/", tokenHeader = null, extraHeader = "Cookie: " + "c".repeat(16 * 1024))

        assertEquals(200, response.status)
    }

    @Test
    fun `one host cannot hold more than its share of connections`() {
        val s = startServer()
        val held = List(8) { Socket("127.0.0.1", s.port) }
        try {
            Socket("127.0.0.1", s.port).use { socket ->
                socket.soTimeout = 5_000
                // Turned away at accept: closed with nothing written.
                assertEquals(-1, socket.getInputStream().read())
            }
        } finally {
            held.forEach { it.close() }
        }
    }

    @Test
    fun `GET slash serves the web UI without a token and never reaches the handler`() {
        var handlerCalled = false
        val s = startServer(handle = { handlerCalled = true; LanControlResponse.ok("{}") })

        val response = request(s.port, "GET", "/", tokenHeader = null)

        assertEquals(200, response.status)
        assertEquals("text/html; charset=utf-8", response.headers["content-type"])
        assertTrue(response.body.contains("<html"))
        assertTrue(!handlerCalled)
    }

    @Test
    fun `server reports its bound port and running state`() {
        val s = startServer()

        assertTrue(s.isRunning)
        assertTrue(s.port > 0)
    }

    @Test
    fun `close stops the server`() {
        val s = startServer()
        s.close()

        assertTrue(!s.isRunning)
    }

    @Test
    fun `constant time equals compares equal and unequal strings correctly`() {
        assertTrue(constantTimeEquals("secret", "secret"))
        assertTrue(!constantTimeEquals("secret", "secre1"))
        assertTrue(!constantTimeEquals("secret", "secrets"))
        assertTrue(!constantTimeEquals("", "x"))
        assertTrue(constantTimeEquals("", ""))
    }

    @Test
    fun `json string escapes control characters and quotes`() {
        assertEquals("\"hello\"", jsonString("hello"))
        assertEquals("null", jsonString(null))
        assertEquals("\"a\\\"b\"", jsonString("a\"b"))
        assertEquals("\"a\\\\b\"", jsonString("a\\b"))
    }
}
