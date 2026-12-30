/**
 * Learns whether one pairing can use Bluetooth. Worker-only reads on the ordinary LAN path,
 * with no radio access, writes or persistent cache. Stock TVs get no Bluetooth request.
 * An older Lumo TV receives at most one unsupported endpoint read per pairing and process.
 */
package app.lumoremote

import java.util.concurrent.ConcurrentHashMap

internal class BluetoothDiscovery {
    private enum class Support { STOCK, MISSING, AVAILABLE }

    private val support = ConcurrentHashMap<Pair<String, String>, Support>()

    fun check(pair: BluetoothPairing, network: DeviceTransport): BluetoothState {
        val id = pair.tv.id
        val key = id to pair.epoch
        // Reopening a settings page must not send the missing request again, even if two
        // workers opened the same TV during a rotation.
        var status = BluetoothStatus.UNSUPPORTED
        val device = support.compute(key) { _, previous ->
            if (previous == Support.STOCK || previous == Support.MISSING) return@compute previous
            val tv = pair.tv.connect(network)
            if (previous == null && !tv.reportsLumoTv()) return@compute Support.STOCK
            val offer = try {
                BluetoothOffer.read(tv.get(BLUETOOTH_PATH).optJSONObject("ITEM"))
            } catch (error: RemoteException) {
                if (!error.notOffered) throw error
                null
            }
            if (offer == null) return@compute Support.MISSING
            status = if (offer.address == null) BluetoothStatus.TV_OFF else BluetoothStatus.READY
            Support.AVAILABLE
        }
        return BluetoothState(id, device != Support.STOCK, false, status)
    }
}
