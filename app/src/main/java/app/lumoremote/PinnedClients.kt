/**
 * Reuses a bounded set of TLS clients for saved peers on live networks. Workers update in-memory
 * membership and Android callbacks retire lost networks. No auth tokens are retained. Allocation
 * runs outside the lock, failures propagate, and eviction never closes a request in flight.
 * Each uninterrupted network lifetime has its own identity, even if Android reuses a network ID.
 */
package app.lumoremote

internal class PinnedClients<N : Any, C : Any>(private val capacity: Int = 32) {
    private data class Key<N>(val endpoint: Endpoint, val network: N)

    private val entries = LinkedHashMap<Key<N>, C>(16, 0.75f, true)
    private var paired = emptyMap<Endpoint, String>()
    private val networks = mutableMapOf<N, Any>()

    @Synchronized
    fun retainPairings(current: Map<Endpoint, String>) {
        entries.keys.removeAll { paired[it.endpoint] != current[it.endpoint] }
        paired = current
    }

    @Synchronized
    fun retainNetworks(active: Collection<N>) {
        networks.keys.retainAll(active.toSet())
        for (network in active) networks.getOrPut(network) { Any() }
        entries.keys.removeAll { it.network !in networks }
    }

    @Synchronized
    fun lost(network: N) {
        networks.remove(network)
        entries.keys.removeAll { it.network == network }
    }

    fun get(device: Endpoint, network: N, create: () -> C): C {
        // First contact and unsaved setup sessions never seed the shared pool.
        if (device.pin == null) return create()
        val key = Key(device.copy(auth = null), network)
        val membership = synchronized(this) {
            entries[key]?.let { return it }
            val epoch = paired[key.endpoint] ?: return@synchronized null
            networks[network]?.let { epoch to it }
        } ?: return create()
        val client = create()
        synchronized(this) {
            if (membership.first != paired[key.endpoint] || membership.second !== networks[network]) return client
            entries[key]?.let { return it }
            entries[key] = client
            if (entries.size > capacity) entries.remove(entries.keys.first())
            return client
        }
    }
}
