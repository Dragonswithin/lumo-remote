/**
 * Reads and changes what a TV with Lumo TV has instead of SmartCast's privacy settings: the choices
 * for Google's Cast receiver, which the TV starts only while its owner accepts Google's terms.
 * Workers call it. Nothing is saved here. A TV is taken for Lumo TV only if it says so, and a choice
 * counts only after the TV confirms it. The menus keep every other change under `cast` blocked.
 */
package app.lumoremote

import org.json.JSONObject

internal const val GOOGLE_TERMS_URL = "https://policies.google.com/terms"
internal const val TV_INFORMATION = "system/system_information/tv_information"
internal const val TV_SOFTWARE = "software"
internal const val LUMO_TV = "Lumo TV"
private const val CAST_CHOICES = "/menu_native/dynamic/tv_settings/cast"

/** The names are Lumo TV's own. SmartCast's `tos_accepted` also covers its apps, so it stays apart. */
internal enum class CastChoice(val setting: String) {
    TERMS("google_terms"),

    /** The receiver has one setting for usage statistics and crash reports, so Lumo TV has one, too. */
    REPORTS("google_reports"),
}

/** The choices that the TV has. Without the receiver there are none. */
internal data class LumoTvPrivacy(val choices: Map<CastChoice, Boolean>) {
    val accepted
        get() = choices[CastChoice.TERMS]

    val reports
        get() = choices[CastChoice.REPORTS]
}

private fun JSONObject.choice(choice: CastChoice): Boolean? = when {
    string("CNAME") != choice.setting || string("TYPE") != "T_LIST_V1" -> null
    else -> when (opt("VALUE")) {
        "On" -> true
        "Off" -> false
        else -> null
    }
}

private fun Device.castChoice(choice: CastChoice): JSONObject? =
    get("$CAST_CHOICES/${choice.setting}").items().singleOrNull()?.takeIf { it.choice(choice) != null }

/** Only Lumo TV names itself. SmartCast has no such entry, and one that fails to answer keeps its own page. */
private fun Menus.isLumoTv() =
    runCatching { liveItems(TV_INFORMATION)[TV_SOFTWARE]?.opt("VALUE") == LUMO_TV }.getOrDefault(false)

/** Null for every other TV. If Lumo TV doesn't list its choices this fails, so silence never means "none". */
internal fun Device.lumoTvPrivacy(): LumoTvPrivacy? {
    val menus = Menus(this, "tv")
    if (!menus.isLumoTv()) return null
    val rows = menus.liveItems("cast")
    val choices = CastChoice.entries.mapNotNull { choice ->
        rows[choice.setting]?.choice(choice)?.let { choice to it }
    }
    return LumoTvPrivacy(choices.toMap())
}

/** Send one choice of the owner and check it. The screen asks for consent before it accepts terms. */
internal fun Device.choose(choice: CastChoice, on: Boolean) {
    requirePower()
    val current = castChoice(choice)
    requireInput(current != null && writable(current)) { Guidance(R.string.issue_setting_disabled) }
    if (current.choice(choice) == on) return
    modify("$CAST_CHOICES/${choice.setting}", current, if (on) "On" else "Off")
    checkDevice(castChoice(choice)?.choice(choice) == on) { Guidance(R.string.issue_readback_failed) }
}
