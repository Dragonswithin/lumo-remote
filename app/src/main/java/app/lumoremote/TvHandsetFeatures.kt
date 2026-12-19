/**
 * Maps the selected TV's live menus to optional remote buttons and guide entries. Pure in-memory
 * checks, no I/O or storage. A missing or locked option hides its key once its menu has answered.
 * Until then the key is shown disabled, so the remote layout does not shift when the reply arrives.
 * A pending screen restore remains available even when the TV cannot report its timers with the
 * display blanked.
 */
package app.lumoremote

internal data class TvHandsetFeatures(
    val picture: Boolean,
    val sleep: Boolean,
    val screen: Boolean,
    private val pendingPicture: Boolean = false,
    private val pendingSleep: Boolean = false,
    private val pendingScreen: Boolean = false,
) {
    /** Draw the key, enabled only when the matching usable flag is true. */
    val showPicture get() = picture || pendingPicture
    val showSleep get() = sleep || pendingSleep
    val showScreen get() = screen || pendingScreen

    companion object {
        fun from(
            mode: MenuEntry?,
            timer: MenuEntry?,
            blank: MenuEntry?,
            screenOff: Boolean,
            modeAnswered: Boolean = true,
            timerAnswered: Boolean = true,
            blankAnswered: Boolean = true,
        ): TvHandsetFeatures {
            val picture = mode.offers("picture_mode")
            val sleep = timer.offers("sleep_timer")
            val screen = screenOff || blank?.name == "blank_screen" && blank.kind == ControlKind.ACTION &&
                blank.enabled && !blank.fixed
            return TvHandsetFeatures(
                picture,
                sleep,
                screen,
                pendingPicture = !picture && !modeAnswered,
                pendingSleep = !sleep && !timerAnswered,
                pendingScreen = !screen && !blankAnswered,
            )
        }

        private fun MenuEntry?.offers(key: String) =
            this != null && name == key && kind == ControlKind.CHOICE && enabled && !fixed &&
                !value.isNullOrBlank() && choices.any { !it.equals(value, true) }
    }
}
