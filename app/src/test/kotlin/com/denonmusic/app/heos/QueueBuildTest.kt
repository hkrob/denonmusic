package com.denonmusic.app.heos

import com.denonmusic.heos.AddCriteria
import com.denonmusic.heos.FakeHeosServer
import com.denonmusic.heos.HeosClient
import com.denonmusic.heos.HeosConnection
import com.denonmusic.heos.HeosProtocol
import com.denonmusic.heos.QueueTarget
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * [HeosPlaybackStarter.addAll]'s two guards - one build at a time, and a build that outlives its
 * caller - and [PlayFromHere.fromLevel]'s early stop, against the fake receiver.
 */
@Timeout(60)
class QueueBuildTest {

    private lateinit var server: FakeHeosServer
    private lateinit var connection: HeosConnection
    private lateinit var client: HeosClient
    private val queueCount = AtomicInteger(0)

    /** Adds of these mids take this long to answer, to hold a build open. */
    private val slowMids = mutableSetOf<String>()

    @BeforeEach
    fun setUp() {
        server = FakeHeosServer()
        server.on("browse/add_to_queue") { line ->
            val mid = HeosProtocol.parseMessage(line.substringAfter('?'))["mid"]
            if (mid in slowMids) Thread.sleep(SLOW_ADD_MILLIS)
            queueCount.incrementAndGet()
            listOf(success("browse/add_to_queue", line))
        }
        server.on("player/clear_queue") { line ->
            queueCount.set(0)
            listOf(success("player/clear_queue", line))
        }
        server.onSuccess("player/set_play_state")
        server.on("player/get_queue") { line ->
            listOf(
                """{"heos":{"command":"player/get_queue","result":"success","message":"pid=1&range=0,0&returned=1""" +
                    """&count=${queueCount.get()}&${HeosProtocol.SEQUENCE}=${FakeHeosServer.sequenceArgOf(line)}"},"payload":[]}""",
            )
        }
        connection = HeosConnection(server.host, server.port, commandTimeoutMillis = 5_000)
        client = HeosClient(connection)
        runBlocking { connection.connect() }
    }

    @AfterEach
    fun tearDown() {
        connection.shutdown()
        server.close()
    }

    private fun success(command: String, line: String) =
        """{"heos":{"command":"$command","result":"success","message":"${HeosProtocol.SEQUENCE}=${FakeHeosServer.sequenceArgOf(line)}"}}"""

    private fun targets(vararg mids: String) = mids.map { QueueTarget(sid = "1024", cid = "album", mid = it) }

    /** Each command reduced to what the assertions care about. */
    private fun sent(): List<String> = server.received.mapNotNull { line ->
        val path = line.removePrefix("heos://").substringBefore('?')
        val args = HeosProtocol.parseMessage(line.substringAfter('?', ""))
        when (path) {
            "browse/add_to_queue" -> "add ${args["mid"]}"
            "player/clear_queue" -> "clear"
            "player/set_play_state" -> "play"
            "player/get_queue" -> "settle"
            else -> null
        }
    }

    private suspend fun awaitSent(entry: String) = withTimeout(10_000) {
        while (entry !in sent()) delay(20)
    }

    @Test
    fun `a newer replace supersedes the build in flight instead of interleaving with it`() = runBlocking {
        val starter = HeosPlaybackStarter { }
        slowMids += listOf("a1", "a2", "a3")
        val first = async { runCatching { starter.addAll(client, "1", targets("a1", "a2", "a3"), AddCriteria.ReplaceAndPlay) } }
        awaitSent("add a1")

        starter.addAll(client, "1", targets("b1", "b2"), AddCriteria.ReplaceAndPlay)

        assertTrue(first.await().exceptionOrNull() is QueueBuildSupersededException)
        val log = sent()
        val secondClear = log.lastIndexOf("clear")
        assertEquals(listOf("clear", "add b1", "add b2", "play"), log.drop(secondClear).filter { it != "settle" }, "full log: $log")
        assertEquals(1, log.count { it == "play" }, "the superseded build must never play: $log")
        // The old build was let finish taking in its last add - a settle read after it - rather than
        // cut off with the new clear_queue straight behind an add still being ingested.
        val lastOldAdd = log.indexOfLast { it.startsWith("add a") }
        assertTrue("settle" in log.subList(lastOldAdd, secondClear), "no settle between the old add and the new clear: $log")
        assertEquals(listOf("add a1"), log.filter { it.startsWith("add a") }, "the old build stopped at its next checkpoint: $log")
    }

    @Test
    fun `an append waits for the build in flight rather than landing inside it`() = runBlocking {
        val starter = HeosPlaybackStarter { }
        slowMids += listOf("a1", "a2")
        val first = async { starter.addAll(client, "1", targets("a1", "a2"), AddCriteria.ReplaceAndPlay) }
        awaitSent("add a1")

        starter.addAll(client, "1", targets("c1", "c2"), AddCriteria.AddToEnd)
        first.await()

        assertEquals(listOf("clear", "add a1", "add a2", "play", "add c1", "add c2"), sent().filter { it != "settle" })
    }

    @Test
    fun `cancelling the caller does not stop the build half way`() = runBlocking {
        val starter = HeosPlaybackStarter { }
        slowMids += listOf("a1")
        val caller = launch { starter.addAll(client, "1", targets("a1", "a2", "a3"), AddCriteria.ReplaceAndPlay) }
        awaitSent("add a1")

        caller.cancel()
        awaitSent("play")

        assertEquals(listOf("clear", "add a1", "add a2", "add a3", "play"), sent().filter { it != "settle" })
    }

    @Test
    fun `a newer replace drops work still waiting, not just the newest`() = runBlocking {
        val starter = HeosPlaybackStarter { }
        slowMids += listOf("a1", "a2")
        val first = async { runCatching { starter.addAll(client, "1", targets("a1", "a2"), AddCriteria.ReplaceAndPlay) } }
        awaitSent("add a1")
        val append = async { runCatching { starter.addAll(client, "1", targets("c1"), AddCriteria.AddToEnd) } }
        delay(100)

        starter.addAll(client, "1", targets("b1", "b2"), AddCriteria.ReplaceAndPlay)

        assertTrue(first.await().exceptionOrNull() is QueueBuildSupersededException)
        assertTrue(append.await().exceptionOrNull() is QueueBuildSupersededException)
        assertFalse("add c1" in sent(), "the dropped append must never reach the receiver: ${sent()}")
    }

    @Test
    fun `play now during a build stops the build instead of being buried under it`() = runBlocking {
        val starter = HeosPlaybackStarter { }
        slowMids += listOf("a1", "a2", "a3")
        val build = async { runCatching { starter.addAll(client, "1", targets("a1", "a2", "a3"), AddCriteria.ReplaceAndPlay) } }
        awaitSent("add a1")

        starter.addToQueue(client, "1", sid = "1024", cid = "album", mid = "now", criteria = AddCriteria.PlayNow)

        assertTrue(build.await().exceptionOrNull() is QueueBuildSupersededException)
        val log = sent().filter { it != "settle" }
        assertEquals("add now", log.last(), "nothing from the build may follow the play-now add: $log")
        assertFalse("play" in log, "the stopped build must not send its final play: $log")
    }

    @Test
    fun `play from here stops reading a long folder once it has enough`() = runBlocking {
        val total = 500
        val browses = AtomicInteger(0)
        server.on("browse/browse") { line ->
            browses.incrementAndGet()
            val args = HeosProtocol.parseMessage(line.substringAfter('?'))
            val (from, to) = args.getValue("range").split(",").map { it.toInt() }
            val rows = (from..minOf(to, total - 1)).joinToString(",") {
                """{"container":"no","mid":"m$it","type":"song","playable":"yes","name":"Track $it"}"""
            }
            listOf(
                """{"heos":{"command":"browse/browse","result":"success","message":"sid=1024&cid=all""" +
                    """&returned=${minOf(to, total - 1) - from + 1}&count=$total&${HeosProtocol.SEQUENCE}=""" +
                    """${FakeHeosServer.sequenceArgOf(line)}"},"payload":[$rows]}""",
            )
        }

        val slice = PlayFromHere.fromLevel(client, "1024", "all", startMid = "m5", indexHint = 5)

        assertEquals(PlayFromHere.MAX_TRACKS, slice.targets.size)
        assertEquals("m5", slice.targets.first().mid)
        assertTrue(slice.truncated)
        assertEquals(2, browses.get(), "two 50-row pages hold track 5 and 50 more; the other eight weren't needed")
    }

    @Test
    fun `a short folder is read to the end and not reported as cut off`() = runBlocking {
        server.on("browse/browse") { line ->
            val rows = (0 until 12).joinToString(",") { """{"container":"no","mid":"m$it","type":"song","playable":"yes","name":"T$it"}""" }
            listOf(
                """{"heos":{"command":"browse/browse","result":"success","message":"sid=1024&cid=album&returned=12&count=12""" +
                    """&${HeosProtocol.SEQUENCE}=${FakeHeosServer.sequenceArgOf(line)}"},"payload":[$rows]}""",
            )
        }

        val slice = PlayFromHere.fromLevel(client, "1024", "album", startMid = "m3", indexHint = 3)

        assertEquals((3 until 12).map { "m$it" }, slice.targets.map { it.mid })
        assertFalse(slice.truncated)
    }

    private companion object {
        const val SLOW_ADD_MILLIS = 600L
    }
}
