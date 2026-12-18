/**
 * Maps the selected TV's live menus to optional remote buttons and guide entries. Pure in-memory
 * checks, no I/O or storage. A missing or locked option hides its key. A pending screen restore
 * remains available even when the TV cannot report its timers with the display blanked.
 */
package app.lumoremote

internal data class TvHandsetFeatures(
    val picture: Boolean,
    val sleep: Boolean,
    val screen: Boolean,
) {
    companion object {
        fun from(mode: MenuEntry?, timer: MenuEntry?, blank: MenuEntry?, screenOff: Boolean) =
            TvHandsetFeatures(
                picture = mode.offers("picture_mode"),
                sleep = timer.offers("sleep_timer"),
                screen = screenOff || blank?.name == "blank_screen" && blank.kind == ControlKind.ACTION &&
                    blank.enabled && !blank.fixed,
            )

        private fun MenuEntry?.offers(key: String) =
            this != null && name == key && kind == ControlKind.CHOICE && enabled && !fixed &&
                !value.isNullOrBlank() && choices.any { !it.equals(value, true) }
    }
}
