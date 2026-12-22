package com.denonmusic.heos

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.net.InetAddress
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

@Timeout(30)
class HeosSessionTest {

    private val servers = mutableListOf<FakeHeosServer>()
    private var session: HeosSession? = null

    @AfterEach
    fun tearDown() {
        session?.stop()
        servers.forEach { it.close() }
    }

    private fun receiver(address: String = "127.0.0.1", port: Int = 0) =
        FakeHeosServer(InetAddress.getByName(address), port).also { servers += it }

    private fun FakeHeosServer.answering() = apply { onSuccess("system/register_for_change_events") }

    private fun await(what: String, millis: Long = 10_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + millis
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { "timed out waiting for $what" }
            Thread.sleep(10)
        }
    }

    @Test
    fun `changing host while still connecting is not undone by the old attempt`() {
        val wanted = receiver().answering()
        val silent = receiver("127.0.0.2", wanted.port)
        val session = HeosSession(wanted.port).also { session = it }

        session.start("127.0.0.2")
        await("the first attempt") { silent.received.isNotEmpty() }
        session.start("127.0.0.1")
        await("the second host") { session.state.value == HeosConnectionState.Connected("127.0.0.1") }

        Thread.sleep(300)
        assertEquals<Any>(HeosConnectionState.Connected("127.0.0.1"), session.state.value)
        assertNotNull(session.heosClient)
    }

    @Test
    fun `asking twice for the same host opens one session`() {
        val receiver = receiver().answering()
        val session = HeosSession(receiver.port).also { session = it }

        repeat(3) { session.start("127.0.0.1") }
        await("the session") { session.heosClient != null }
        Thread.sleep(200)

        assertEquals(1, receiver.received.size)
    }

    @Test
    fun `a receiver that hangs up is noticed at once, not at the next heartbeat`() {
        val receiver = receiver().answering()
        val session = HeosSession(receiver.port).also { session = it }
        session.start("127.0.0.1")
        await("the session") { session.heosClient != null }

        receiver.close()

        await("the loss", millis = 3_000) { session.heosClient == null }
    }

    @Test
    fun `stopping while connecting ends disconnected`() {
        val receiver = receiver()
        val session = HeosSession(receiver.port).also { session = it }
        session.start("127.0.0.1")
        await("the attempt") { receiver.received.isNotEmpty() }

        session.stop()
        Thread.sleep(300)

        assertEquals<Any>(HeosConnectionState.Disconnected, session.state.value)
        assertNull(session.heosClient)
    }
}
