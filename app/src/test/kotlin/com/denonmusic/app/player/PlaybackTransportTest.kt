package com.denonmusic.app.player

import com.denonmusic.heos.FakeHeosServer
import com.denonmusic.heos.HeosClient
import com.denonmusic.heos.HeosConnection
import com.denonmusic.heos.PlayState
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import kotlin.test.assertEquals
import kotlin.test.assertFails

/** Which of the two queues, the receiver's or the bridge's, each button acts on. */
@Timeout(30)
class PlaybackTransportTest {

    private class FakeBridge(override val isActive: Boolean) : BridgeTransport {
        val calls = mutableListOf<String>()

        override fun restart() = record("restart")

        override fun stopRequested() = record("stopRequested")

        override fun stopFailed() = record("stopFailed")

        override fun next() = record("next")

        override fun previous() = record("previous")

        private fun record(call: String) {
            calls += call
        }
    }

    private lateinit var server: FakeHeosServer
    private lateinit var connection: HeosConnection
    private lateinit var client: HeosClient

    @BeforeEach
    fun setUp() {
        server = FakeHeosServer()
        server.onSuccess("player/set_play_state")
        server.onSuccess("player/play_next")
        server.onSuccess("player/play_queue")
        server.onSuccess("player/get_now_playing_media", payload = "{}")
        server.onSuccess("player/get_queue", payload = """[{"qid":"1","mid":"m","song":"Old queue"}]""")
        connection = HeosConnection(server.host, server.port, commandTimeoutMillis = 5_000)
        client = HeosClient(connection)
        runBlocking { connection.connect() }
    }

    @AfterEach
    fun tearDown() {
        connection.shutdown()
        server.close()
    }

    private fun playerIs(state: String) = server.onSuccess("player/get_play_state", message = "pid=1&state=$state")

    private fun changes() = server.received
        .map { it.removePrefix("heos://player/").substringBefore('?') }
        .filterNot { it.startsWith("get_") }

    @Test
    fun `play on a stopped bridge track restarts it, not the HEOS queue`() = runBlocking {
        playerIs("stop")
        val bridge = FakeBridge(isActive = true)

        PlaybackTransport(bridge).setPlayState(client, "1", PlayState.Play)

        assertEquals(listOf("restart"), bridge.calls)
        assertEquals(emptyList(), changes())
    }

    @Test
    fun `play on a paused bridge track resumes it where it was`() = runBlocking {
        playerIs("pause")
        val bridge = FakeBridge(isActive = true)

        PlaybackTransport(bridge).setPlayState(client, "1", PlayState.Play)

        assertEquals(emptyList(), bridge.calls)
        assertEquals(listOf("set_play_state"), changes())
    }

    @Test
    fun `play on a stopped HEOS queue starts it`() = runBlocking {
        playerIs("stop")

        PlaybackTransport(FakeBridge(isActive = false)).setPlayState(client, "1", PlayState.Play)

        assertEquals(listOf("play_queue"), changes())
    }

    @Test
    fun `a stop that fails is taken back`() = runBlocking {
        val bridge = FakeBridge(isActive = true)
        connection.shutdown()

        assertFails { PlaybackTransport(bridge).setPlayState(client, "1", PlayState.Stop) }

        assertEquals(listOf("stopRequested", "stopFailed"), bridge.calls)
    }

    @Test
    fun `next steps the queue that is playing`() = runBlocking {
        val bridge = FakeBridge(isActive = true)

        PlaybackTransport(bridge).next(client, "1")
        assertEquals(listOf("next") to emptyList(), bridge.calls to changes())

        PlaybackTransport(FakeBridge(isActive = false)).next(client, "1")
        assertEquals(listOf("play_next"), changes())
    }
}
