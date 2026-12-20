/**
 * Selects a dark-room brightness cap for Lumo's window from the user's dim level. Pure calculations
 * on the caller's thread. Invalid light or brightness values keep the original window policy, and
 * an out-of-range level falls back to the nearest allowed one. No I/O or persistent state.
 */
package app.lumoremote

internal object DarkRoom {
    /** Saved with the app preferences as a whole percentage of full window brightness. */
    const val LEVEL = "auto_dim_level"
    const val DEFAULT_LEVEL = 3
    val LEVELS = 1..30

    // Trigger without a timer, but require more light to leave so a flickering scene stays dim.
    fun detect(lux: Float, wasDark: Boolean): Boolean =
        lux.isFinite() && lux >= 0f && if (wasDark) lux < 25f else lux <= 10f

    // Window brightness is linear, independent of the perceived position of the system slider.
    private fun cap(level: Int) = level.coerceIn(LEVELS) / 100f

    /** Dimming never brightens: a window or system setting already at or below the cap stays. */
    fun brightness(setting: Int, original: Float, level: Int = DEFAULT_LEVEL): Float {
        val cap = cap(level)
        if (original >= 0f) return minOf(original, cap)
        // Android's legacy setting is 1–255. Leave a very low or unknown setting alone.
        if (setting !in 1..255 || (setting - 1) / 254f <= cap) return original
        return cap
    }
}

/** A drag never commits a level. Only a new saved roster can replace the slider and session default. */
internal class DimPreview(private val saved: Int, private val display: (Int, Boolean) -> Unit) {
    private var draft: Int? = null

    fun show(level: Int) {
        if (level !in DarkRoom.LEVELS) return
        draft = level
        display(level, true)
    }

    fun finish(): Int? {
        val chosen = draft ?: return null
        draft = null
        display(saved, false)
        return chosen.takeUnless { it == saved }
    }
}
