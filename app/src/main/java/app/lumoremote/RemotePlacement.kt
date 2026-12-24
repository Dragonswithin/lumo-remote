/**
 * Describes where this phone shows a remote's controls. Decoding runs in memory on the calling thread.
 * Missing or unknown values keep the normal placement. Only DeviceStore writes the saved choice, and
 * AppPreferences carries it in the settings file.
 */
package app.lumoremote

import org.json.JSONObject

/** [flipped] swaps the left and right sides. [bottom] puts empty space above the remote. */
internal data class RemotePlacement(val flipped: Boolean = false, val bottom: Boolean = false) {
    companion object {
        const val FLIPPED = "flip_controls"
        const val BOTTOM = "align_bottom"

        fun read(state: JSONObject) =
            RemotePlacement(state.opt(FLIPPED) as? Boolean ?: false, state.opt(BOTTOM) as? Boolean ?: false)
    }
}
