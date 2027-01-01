/**
 * Orders source-changing actions per paired SmartCast TV on workers. Each explicit choice invalidates older
 * wake and restart callbacks before I/O. An obsolete request cannot choose another TV. Only the
 * paired identity and ticket are held in memory, and a missing or changed remote stops the request.
 */
package app.lumoremote

internal class TvChoices(private val store: DeviceStore) {
    private class Slot {
        @Volatile var latest: Any? = null
    }

    private val slots = mutableMapOf<String, Slot>()

    internal class Choice(
        val tv: PairedDevice,
        val epoch: String,
        private val lock: Any,
        private val valid: () -> Boolean,
    ) {
        fun current() = valid()

        // Serialize only source writes. A slow status check or launch confirmation never holds up Home.
        fun device(network: DeviceTransport) = tv.connect { peer, method, path, body ->
            if (method == "PUT") synchronized(lock) {
                requireInput(current()) { Guidance(R.string.issue_remote_changed) }
                network.exchange(peer, method, path, body)
            } else network.exchange(peer, method, path, body)
        }
    }

    fun begin(id: String, expected: PairedDevice? = null): Choice = synchronized(store) {
        val state = store.snapshot()
        val record = requireInputValue(state.rows("devices").singleOrNull {
            it.string("id") == id && it.smartCastTv()
        }) { Guidance(R.string.issue_remote_removed) }
        val tv = PairedDevice.read(record)
        requireInput(expected == null || tv == expected) { Guidance(R.string.issue_remote_changed) }
        slots.keys.retainAll(state.rows("devices").map { it.string("id") }.toSet())
        val slot = slots.getOrPut(id) { Slot() }
        val ticket = Any()
        slot.latest = ticket
        val epoch = record.string(BACKUP_PAIR)
        Choice(tv, epoch, slot) {
            store.samePairing(tv, epoch) && slot.latest === ticket
        }
    }
}
