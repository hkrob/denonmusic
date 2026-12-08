package com.denonmusic.smb

import org.junit.jupiter.api.Test
import java.net.InetAddress
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ConnectionLimiterTest {

    private val a = InetAddress.getByName("10.0.0.1")
    private val b = InetAddress.getByName("10.0.0.2")
    private val c = InetAddress.getByName("10.0.0.3")

    @Test
    fun `one host filling its share does not lock out another`() {
        val limiter = ConnectionLimiter(maxTotal = 4, maxPerAddress = 2)

        assertTrue(limiter.tryAcquire(a))
        assertTrue(limiter.tryAcquire(a))
        assertFalse(limiter.tryAcquire(a))
        assertTrue(limiter.tryAcquire(b))
    }

    @Test
    fun `the total cap holds across hosts`() {
        val limiter = ConnectionLimiter(maxTotal = 2, maxPerAddress = 2)

        assertTrue(limiter.tryAcquire(a))
        assertTrue(limiter.tryAcquire(b))
        assertFalse(limiter.tryAcquire(c))
    }

    @Test
    fun `releasing frees the slot for the same host and for the total`() {
        val limiter = ConnectionLimiter(maxTotal = 1, maxPerAddress = 1)

        assertTrue(limiter.tryAcquire(a))
        limiter.release(a)
        assertTrue(limiter.tryAcquire(b))
        limiter.release(b)
        assertTrue(limiter.tryAcquire(a))
    }
}
