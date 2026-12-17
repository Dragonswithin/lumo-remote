/**
 * Routes a website or Cast tap from Apps or a remote pin on the main thread. The shell receives a
 * validated browser URL, the app picker action or a Cast shortcut ID. No I/O or persistence. A
 * damaged local link never falls through to a SmartCast launch.
 */
package app.lumoremote

internal class WebsiteActions(private val browser: (String) -> Unit, private val cast: (String) -> Unit) {
    fun open(buttons: ShortcutList, id: String): Boolean {
        if (id == CAST_APP_ID) {
            cast(id)
            return true
        }
        val row = buttons.custom.firstOrNull { it.id == id } ?: return false
        when (row.opens) {
            "phone" -> buttons.phoneUrl(id)?.let(browser)
            "cast" -> if (row.canCast) cast(id)
            else -> return false
        }
        return true
    }
}
