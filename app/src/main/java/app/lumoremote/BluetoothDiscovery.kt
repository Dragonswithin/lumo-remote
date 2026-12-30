/**
 * Learns whether one pairing can use Bluetooth. Worker-only reads on the ordinary LAN path,
 * with no radio access, writes or persistent cache. Stock TVs get no Bluetooth request.
 * A missing Bluetooth endpoint is remembered only until Settings closes. A new opening can
 * see updated TV software without the phone restarting or the user pairing again.
 */
package app.lumoremote

import java.util.concurrent.ConcurrentHashMap

internal class BluetoothDiscovery {
    private val lumo = ConcurrentHashMap<Pair<String, String>, Boolean>()

    /** Each opening belongs to one TV. Late replies can only change their own opening. */
    class Opening {
        @Volatile var status: BluetoothStatus? = null
    }

    fun check(pair: BluetoothPairing, network: DeviceTransport, opening: Opening): BluetoothState {
        val id = pair.tv.id
        val tv = pair.tv.connect(network)
        if (!lumo.computeIfAbsent(id to pair.epoch) { tv.reportsLumoTv() })
            return BluetoothState(id, false, false, BluetoothStatus.UNSUPPORTED)
        val status = synchronized(opening) {
            if (opening.status == BluetoothStatus.UNSUPPORTED) return@synchronized BluetoothStatus.UNSUPPORTED
            val offer = try {
                BluetoothOffer.read(tv.get(BLUETOOTH_PATH).optJSONObject("ITEM"))
            } catch (error: RemoteException) {
                if (!error.notOffered) throw error
                null
            }
            when {
                offer == null -> BluetoothStatus.UNSUPPORTED
                offer.address == null -> BluetoothStatus.TV_OFF
                else -> BluetoothStatus.READY
            }.also { opening.status = it }
        }
        return BluetoothState(id, true, false, status)
    }
}
