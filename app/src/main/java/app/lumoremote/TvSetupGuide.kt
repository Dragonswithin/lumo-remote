/**
 * Normalizes TV model numbers and selects setup guidance. Runs in memory, with no device
 * access or persistence. Unrecognized models keep the standard steps. A guide never authorizes
 * a device or enables a control on the assumption that a particular firmware is installed.
 */
package app.lumoremote

import androidx.annotation.StringRes

internal fun normalizedTvModel(number: String): String? {
    if (!safeDeviceText(number)) return null
    return number.trim().uppercase().removePrefix("VIZIO ").trimStart().replace('‐', '-').replace('‑', '-')
}

internal enum class TvSetupGuide(val number: String, val testedFirmware: String, @get:StringRes val note: Int) {
    M60_D1("M60-D1", "11.0.120.1-1", R.string.tv_proximity_custom_firmware);

    companion object {
        fun forModel(number: String): TvSetupGuide? {
            val code = normalizedTvModel(number) ?: return null
            return entries.singleOrNull { it.number == code }
        }
    }
}
