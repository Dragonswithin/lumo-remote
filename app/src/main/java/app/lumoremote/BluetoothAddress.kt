/**
 * Where to reach a Lumo TV over Bluetooth, from its own setup code or its versioned reply to a
 * paired phone. A malformed or future reply is distinct from a confirmed switch-off. Pure
 * validation on any thread, no I/O or persistence.
 */
package app.lumoremote

import org.json.JSONObject

internal const val BLUETOOTH_PATH = "/lumo/bluetooth"

internal data class BluetoothAddress(val address: String, val psm: Int) {
    override fun toString() = "BluetoothAddress(redacted)"

    fun item() = json(
        "ENABLED" to true,
        "ADDRESS" to address,
        "ADDRESS_TYPE" to "random",
        "PSM" to psm,
        "VERSION" to 1,
    )

    companion object {
        private val staticRandom = Regex("[C-F][0-9A-F](:[0-9A-F]{2}){5}")

        /** Null unless this is a usable static random address with a dynamic LE channel. */
        fun of(address: String, psm: Int): BluetoothAddress? {
            if (!staticRandom.matches(address) || psm !in 128..255) return null
            if (address == "C0:00:00:00:00:00" || address == "FF:FF:FF:FF:FF:FF") return null
            return BluetoothAddress(address, psm)
        }
    }
}

internal data class BluetoothOffer(val address: BluetoothAddress?) {
    companion object {
        fun read(item: JSONObject?): BluetoothOffer? {
            if (item == null) return null
            when (item.opt("ENABLED")) {
                false -> return BluetoothOffer(null)
                true -> Unit
                else -> return null
            }
            if (item.opt("VERSION") != 1 || item.opt("ADDRESS_TYPE") != "random") return null
            val address = item.opt("ADDRESS") as? String ?: return null
            val psm = item.opt("PSM") as? Int ?: return null
            return BluetoothAddress.of(address, psm)?.let(::BluetoothOffer)
        }
    }
}
