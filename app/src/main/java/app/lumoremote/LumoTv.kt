/**
 * Recognizes a paired TV that runs Lumo TV in place of SmartCast. Both systems answer the same requests
 * and report the same model, but only Lumo TV names itself among the TV's information. Workers call it
 * and nothing is saved, because the same TV can go back to its first system.
 */
package app.lumoremote

internal const val TV_INFORMATION = "system/system_information/tv_information"
internal const val TV_SOFTWARE = "software"
internal const val LUMO_TV = "Lumo TV"

/** SmartCast has no such entry. A TV that fails to answer is not taken for Lumo TV. */
internal fun Device.isLumoTv() = runCatching { reportsLumoTv() }.getOrDefault(false)

/** A cache must distinguish an ordinary SmartCast reply from a network failure. */
internal fun Device.reportsLumoTv() =
    Menus(this, "tv").liveItems(TV_INFORMATION)[TV_SOFTWARE]?.opt("VALUE") == LUMO_TV
