/**
 * Selects a dark-room brightness cap for Lumo's window. Pure calculations on the caller's thread.
 * Invalid light or brightness values keep the original window policy. No I/O or persistent state.
 */
package app.lumoremote

internal object DarkRoom {
    // Trigger without a timer, but require more light to leave so a flickering scene stays dim.
    fun detect(lux: Float, wasDark: Boolean): Boolean =
        lux.isFinite() && lux >= 0f && if (wasDark) lux < 25f else lux <= 10f

    // Window brightness is linear, independent of the perceived position of the system slider.
    private const val CAP = 0.03f

    fun brightness(setting: Int, original: Float): Float {
        if (original >= 0f) return minOf(original, CAP)
        // Android's legacy setting is 1–255. Leave a very low or unknown setting alone.
        if (setting !in 1..255 || (setting - 1) / 254f <= CAP) return original
        return CAP
    }
}
