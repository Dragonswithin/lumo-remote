/**
 * Maps setup steps to available actions, Back and process-recovery destinations. Runs on the main
 * thread. No device access, persistence or credentials. Unknown saved steps return to Devices.
 */
package app.lumoremote

internal const val CHANGE_TV_WIFI = "tv-setup/change"
/** Opens Add a TV, for a TV that no longer knows this phone. */
internal const val PAIR_TV = "setup/tv"

internal enum class SetupStep {
    DEVICES,
    TV,
    PIN,
    /** A Samsung TV shows its Allow prompt and Lumo waits for the owner's answer. */
    ALLOW,
    /** Scan Code: first pairing over Bluetooth with a Lumo TV. Its own model runs it. */
    CODE,
    BAR,
    TV_HOTSPOT,
    BAR_HOTSPOT,
    DEVICE_DETAILS,
    NETWORK,
    RECONNECT,
    CONNECTED,
}

/** An existing Wi-Fi connection can be used while watching Settings, never during a picker request. */
internal fun SetupStep.canRequestSetupPin(busy: Boolean, automaticWifi: Boolean): Boolean =
    this == SetupStep.TV_HOTSPOT && !busy && !automaticWifi

internal fun SetupStep.previous(tvHotspot: Boolean, barHotspot: Boolean): SetupStep =
    when (this) {
        SetupStep.TV_HOTSPOT,
        SetupStep.CODE,
        SetupStep.ALLOW -> SetupStep.TV
        SetupStep.DEVICE_DETAILS,
        SetupStep.BAR_HOTSPOT -> SetupStep.BAR
        SetupStep.PIN -> if (tvHotspot) SetupStep.TV_HOTSPOT else SetupStep.TV
        SetupStep.NETWORK ->
            when {
                tvHotspot -> SetupStep.TV_HOTSPOT
                barHotspot -> SetupStep.BAR_HOTSPOT
                else -> SetupStep.DEVICE_DETAILS
            }
        SetupStep.RECONNECT -> if (tvHotspot) SetupStep.TV else SetupStep.BAR
        else -> SetupStep.DEVICES
    }

/** Only route metadata is saved. A dead process cannot reuse a PIN, Wi-Fi request or session. */
internal fun SetupStep.resumeStep(tvHotspot: Boolean, barHotspot: Boolean): SetupStep =
    when (this) {
        SetupStep.PIN,
        SetupStep.ALLOW,
        SetupStep.CODE,
        SetupStep.RECONNECT -> previous(tvHotspot, barHotspot)
        SetupStep.DEVICE_DETAILS,
        SetupStep.NETWORK ->
            if (tvHotspot) SetupStep.TV_HOTSPOT
            else if (barHotspot) SetupStep.BAR_HOTSPOT else SetupStep.BAR
        else -> this
    }
