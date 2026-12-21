/**
 * Rotates synthetic pairings and network IDs on the JUnit thread. A memory store and opaque objects
 * stand in for files and clients. Assertions check reuse, removal, capacity and allocation races.
 */
package app.lumoremote

import org.junit.Assert.*
import org.junit.Test

class PinnedClientsTest {
    private val pool = PinnedClients<Int, Any>(3)
    private val peer = Endpoint("display", 7345, "pin")
    private fun get(net: Int, target: Endpoint = peer) = pool.get(target, net, ::Any)

    @Test
    fun activeClientsSurviveRotationWhileTheOldestIdleOneIsEvicted() {
        pool.retainPairings(mapOf(peer to "first"))
        pool.retainNetworks((0..100).toList())
        val active = get(0)
        val idle = get(1)
        for (network in 2..100) {
            get(network)
            assertSame(active, get(0, peer.copy(auth = "fixture")))
        }
        assertNotSame(idle, get(1))
        assertSame(active, get(0))
        pool.retainNetworks(listOf(1))
        pool.retainNetworks(listOf(0, 1))
        assertNotSame(active, get(0))
        val next = get(1)
        pool.lost(1)
        pool.retainNetworks(listOf(0, 1))
        assertNotSame(next, get(1))
    }

    @Test
    fun lostNetworkOrNewPairingDuringCreationCannotRepublishAnObsoleteClient() {
        pool.retainPairings(mapOf(peer to "first"))
        pool.retainNetworks(listOf(1))
        val old = pool.get(peer, 1) {
            pool.retainPairings(mapOf(peer to "second"))
            Any()
        }
        assertNotSame(old, get(1))
        pool.lost(1)
        pool.retainNetworks(listOf(1))
        val retired = pool.get(peer, 1) {
            pool.lost(1)
            Any()
        }
        pool.retainNetworks(listOf(1))
        assertNotSame(retired, get(1))
        val active = get(1)
        pool.retainPairings(emptyMap())
        assertNotSame(active, get(1))
        assertNotSame(get(1), get(1))
    }

    @Test
    fun reappearingNetworkIdCannotReviveAnAllocationFromBeforeLoss() {
        pool.retainPairings(mapOf(peer to "first"))
        for (callback in listOf(true, false)) {
            pool.retainNetworks(listOf(1, 2))
            val stable = get(2)
            val retired = pool.get(peer, 1) {
                if (callback) pool.lost(1) else pool.retainNetworks(listOf(2))
                pool.retainNetworks(listOf(1, 2))
                Any()
            }
            assertNotSame(retired, get(1))
            assertSame(stable, get(2))
            pool.lost(1)
        }
    }

    @Test
    fun credentialsAreAbsentFromPoolMembershipAndFirstContactIsNeverPooled() {
        val store = DeviceStore(MemoryFile(), { "phone" }, { null }, {})
        store.update {
            remember(it, "tv", json("host" to peer.host, "pin" to peer.pin, "auth" to "fixture"))
        }
        assertEquals(setOf(peer), store.pooledEndpoints().keys)
        pool.retainPairings(store.pooledEndpoints())
        pool.retainNetworks(listOf(1))
        val active = get(1)
        for (other in listOf(peer.copy(pin = null), peer.copy(pin = "changed"), peer.copy(host = "moved"))) {
            assertNotSame(get(1, other), get(1, other))
        }
        pool.retainPairings(mapOf(peer.copy(host = "moved") to "first"))
        assertNotSame(active, get(1))
    }
}
