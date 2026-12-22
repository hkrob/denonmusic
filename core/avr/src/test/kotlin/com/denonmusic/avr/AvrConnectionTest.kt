package com.denonmusic.avr

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

@Timeout(30)
class AvrConnectionTest {

    private val server = FakeAvrServer()
    private val connection = AvrConnection(server.host, server.port)

    @AfterEach
    fun tearDown() {
        connection.shutdown()
        server.close()
    }

    @Test
    fun `a query nobody answers is an IOException, not a cancellation`() = runBlocking<Unit> {
        connection.connect()
        assertFailsWith<AvrTimeoutException> { connection.query("PW?", "PW", timeoutMillis = 100) }
    }

    @Test
    fun `a disconnect before anyone listens is still reported`() = runBlocking {
        connection.connect()
        // One round trip first, so that the server has certainly accepted before it hangs up.
        server.onLines("PW?", "PWON")
        connection.query("PW?", "PW")
        server.close()
        withTimeout(5_000) { while (connection.isConnected) kotlinx.coroutines.delay(10) }

        withTimeout(1_000) { connection.disconnects.first() }
        assertFalse(connection.isConnected)
    }
}
