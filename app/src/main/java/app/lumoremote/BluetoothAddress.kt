/**
 * Reads the versioned reply from a paired TV. A malformed or future reply is distinct
 * from a confirmed switch-off. Pure validation on any thread, no I/O or persistence.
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
}

internal data class BluetoothOffer(val address: BluetoothAddress?) {
    companion object {
        private val staticRandom = Regex("[C-F][0-9A-F](:[0-9A-F]{2}){5}")

        fun read(item: JSONObject?): BluetoothOffer? {
            if (item == null) return null
            when (item.opt("ENABLED")) {
                false -> return BluetoothOffer(null)
                true -> Unit
                else -> return null
            }
            if (item.opt("VERSION") != 1 || item.opt("ADDRESS_TYPE") != "random") return null
            val address = item.opt("ADDRESS") as? String ?: return null
            if (!staticRandom.matches(address) ||
                address == "C0:00:00:00:00:00" || address == "FF:FF:FF:FF:FF:FF"
            ) return null
            val psm = item.opt("PSM") as? Int ?: return null
            if (psm !in 128..255) return null
            return BluetoothOffer(BluetoothAddress(address, psm))
        }
    }
}
