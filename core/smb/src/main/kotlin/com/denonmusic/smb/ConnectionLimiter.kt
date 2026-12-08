package com.denonmusic.smb

import java.net.InetAddress

/**
 * Caps the connections a thread-per-connection server will serve at once, in total and per remote
 * address.
 *
 * The total alone protects the process but hands the server to whoever fills it first: one host
 * holding every slot locks every other client out. The per-address cap means a single machine can
 * only take its own share, so the receiver, the web UI or a script on another host still gets in.
 */
class ConnectionLimiter(private val maxTotal: Int, private val maxPerAddress: Int) {
    private val perAddress = HashMap<InetAddress, Int>()
    private var total = 0

    @Synchronized
    fun tryAcquire(address: InetAddress): Boolean {
        val mine = perAddress[address] ?: 0
        if (total >= maxTotal || mine >= maxPerAddress) return false
        perAddress[address] = mine + 1
        total++
        return true
    }

    @Synchronized
    fun release(address: InetAddress) {
        val mine = perAddress[address] ?: return
        if (mine <= 1) perAddress.remove(address) else perAddress[address] = mine - 1
        total--
    }
}
