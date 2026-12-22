package com.denonmusic.app.lancontrol

import com.denonmusic.heos.FakeHeosServer
import com.denonmusic.heos.HeosClient
import com.denonmusic.heos.HeosConnection
import com.denonmusic.heos.HeosProtocol
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@Timeout(30)
class BoundedBrowseTest {

    private lateinit var server: FakeHeosServer
    private lateinit var connection: HeosConnection
    private lateinit var client: HeosClient

    @BeforeEach
    fun setUp() {
        server = FakeHeosServer()
        connection = HeosConnection(server.host, server.port, commandTimeoutMillis = 5_000)
        client = HeosClient(connection)
        runBlocking { connection.connect() }
    }

    @AfterEach
    fun tearDown() {
        connection.shutdown()
        server.close()
    }

    private fun serveFolderOf(total: Int) = server.on("browse/browse") { line ->
        val (from, to) = HeosProtocol.parseMessage(line.substringAfter('?')).getValue("range").split(',').map(String::toInt)
        val rows = (from..minOf(to, total - 1)).map { """{"container":"no","type":"song","name":"$it","mid":"$it"}""" }
        listOf(
            """{"heos":{"command":"browse/browse","result":"success","message":"returned=${rows.size}&count=$total""" +
                """&${HeosProtocol.SEQUENCE}=${FakeHeosServer.sequenceArgOf(line)}"},"payload":[${rows.joinToString(",")}]}""",
        )
    }

    @Test
    fun `a folder of a few pages comes back whole`() = runBlocking {
        serveFolderOf(230)

        val listing = client.browseBounded("1024", "folder")

        assertEquals(230, listing.items.size)
        assertFalse(listing.isTruncated)
    }

    @Test
    fun `a huge folder stops at the limit and says so`() = runBlocking {
        serveFolderOf(27_000)

        val listing = client.browseBounded("1024", "folder", maxRows = 500)

        assertEquals(500, listing.items.size)
        assertTrue(listing.isTruncated)
    }

    @Test
    fun `a folder of exactly the limit is not cut short`() = runBlocking {
        serveFolderOf(500)

        assertFalse(client.browseBounded("1024", "folder", maxRows = 500).isTruncated)
    }

    @Test
    fun `a slow receiver is not waited on for every page`() = runBlocking {
        serveFolderOf(400)

        val listing = client.browseBounded("1024", "folder", maxMillis = 0)

        assertTrue(listing.items.size < 400)
        assertTrue(listing.isTruncated)
    }
}
