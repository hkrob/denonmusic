package com.denonmusic.heos

import kotlinx.coroutines.runBlocking
import java.io.IOException
import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class HeosConnectionTest {

    /** Accepts one client and hands each command's SEQUENCE to [answer]; null hangs up. */
    private fun withReceiver(answer: (Int, String) -> List<String>?, block: suspend (HeosConnection) -> Unit) {
        ServerSocket(0).use { server ->
            thread(isDaemon = true) {
                runCatching {
                    server.accept().use { socket ->
                        val reader = socket.getInputStream().bufferedReader()
                        var count = 0
                        while (true) {
                            val line = reader.readLine() ?: break
                            val sequence = Regex("SEQUENCE=(\\d+)").find(line)!!.groupValues[1]
                            val replies = answer(++count, sequence) ?: break
                            replies.forEach { socket.getOutputStream().write((it + "\r\n").toByteArray()) }
                            socket.getOutputStream().flush()
                        }
                    }
                }
            }
            val connection = HeosConnection("127.0.0.1", server.localPort, commandTimeoutMillis = 300)
            try {
                runBlocking {
                    connection.connect()
                    block(connection)
                }
            } finally {
                connection.shutdown()
            }
        }
    }

    private fun reply(sequence: String, marker: String) =
        """{"heos": {"command": "browse/browse", "result": "success", "message": "cid=$marker&SEQUENCE=$sequence"}}"""

    @Test
    fun `a silent receiver is an IOException, not a cancellation`() = withReceiver({ _, _ -> emptyList() }) {
        assertFailsWith<HeosTimeoutException> { it.command("browse", "browse") }
    }

    @Test
    fun `a late answer never reaches the next caller of the same command`() {
        var first = ""
        withReceiver({ count, sequence ->
            if (count == 1) {
                first = sequence
                emptyList()
            } else {
                listOf(reply(first, "old"), reply(sequence, "new"))
            }
        }) {
            assertFailsWith<HeosTimeoutException> { it.command("browse", "browse") }
            assertEquals("new", it.command("browse", "browse").attributes["cid"])
        }
    }

    @Test
    fun `the receiver hanging up fails the command and closes our side`() = withReceiver({ _, _ -> null }) {
        val error = assertFailsWith<IOException> { it.command("browse", "browse") }
        assertFalse(error is HeosTimeoutException)
        assertFalse(it.isConnected)
    }
}
