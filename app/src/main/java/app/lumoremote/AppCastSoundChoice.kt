/**
 * Decides when Cast an app offers sound. Pure, nonblocking and safe on any thread. The picker
 * stores the choice, never a grant. An unknown choice or a revoked permission means picture only.
 */
package app.lumoremote

internal enum class AppCastSoundChoice {
    ASK, ENABLED, DISABLED, DENIED;

    // Even with Android permission, each share must start with Lumo's sound notice.
    val offerSound get() = this == ASK || this == ENABLED

    fun reviewed(granted: Boolean) = if (this == ENABLED && !granted) DENIED else this

    // Only an explicit request from Settings can reach this branch after a denial.
    fun needsSettings(granted: Boolean, canAskAgain: Boolean) = this == DENIED && !granted && !canAskAgain

    companion object {
        fun read(value: String?) = if (value == null) ASK else entries.find { it.name == value } ?: DISABLED
    }
}
