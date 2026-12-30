/**
 * Interprets the live destination of a relative volume key on the paired Bluetooth TV.
 * Only a missing endpoint allows the older TV's speaker check. No network work beyond the
 * worker-supplied reads, no stored level, and no assumption that a nearby bar is playing.
 */
package app.lumoremote

import org.json.JSONObject

internal const val BLUETOOTH_VOLUME_PATH = "/lumo/volume"

internal enum class BluetoothVolume {
    TV, SOUNDBAR, NONE, CHECKING;

    val adjustable get() = this == TV || this == SOUNDBAR

    companion object {
        fun read(get: (String) -> JSONObject, saved: () -> VolumeRoute): BluetoothVolume {
            val item = try {
                get(BLUETOOTH_VOLUME_PATH).optJSONObject("ITEM")
            } catch (failure: RemoteException) {
                if (failure.result != "URI_NOT_FOUND") return NONE
                // An older TV can confirm its own speakers. Off and Auto say nothing
                // reliable about an optical output or whether an HDMI bar is active.
                if (saved().output == VolumeOutput.SOUNDBAR) return NONE
                val speakers = try {
                    get(TV_AUDIO + "tv_speakers").optJSONArray("ITEMS")?.optJSONObject(0)?.opt("VALUE")
                } catch (_: RemoteException) {
                    null
                }
                return if (speakers == "On") TV else NONE
            }
            if (item?.opt("VERSION") != 1) return NONE
            return when (item.opt("TARGET")) {
                "TV" -> TV
                "SOUNDBAR" -> SOUNDBAR
                else -> NONE
            }
        }
    }
}
