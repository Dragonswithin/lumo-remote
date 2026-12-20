/**
 * Describes this phone's appearance independently of device selection. Decoding runs in memory
 * on the calling thread. Missing or unknown values use the defaults. Only DeviceStore writes them.
 */
package app.lumoremote

import androidx.annotation.StringRes
import org.json.JSONObject

internal enum class HandsetTheme(val id: String, @get:StringRes val title: Int) {
    LUMO_TV("lumo_tv", R.string.theme_lumo_tv),
    AURORA("aurora", R.string.theme_aurora),
    MOONRISE("moonrise", R.string.theme_moonrise),
    DAYLIGHT("daylight", R.string.theme_daylight),
    // Keep the saved ID when renaming the original green palette.
    EVERGREEN("classic", R.string.theme_evergreen),
}

internal data class RemoteAppearance(
    val theme: HandsetTheme = DEFAULT_THEME,
    val trueBlack: Boolean = false,
) {
    val light get() = theme == HandsetTheme.DAYLIGHT && !trueBlack
    val scenic get() = theme != HandsetTheme.EVERGREEN && !trueBlack

    companion object {
        val DEFAULT_THEME = HandsetTheme.LUMO_TV
        const val THEME = "remote_theme"
        const val BLACK = "true_black"

        fun read(state: JSONObject): RemoteAppearance {
            val choice = state.opt(THEME) as? String
            return RemoteAppearance(
                HandsetTheme.entries.firstOrNull { it.id == choice } ?: DEFAULT_THEME,
                state.opt(BLACK) as? Boolean ?: false,
            )
        }
    }
}
