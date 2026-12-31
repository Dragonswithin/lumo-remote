/**
 * Reads one foreground report on a worker for a selected Lumo Hub input. The TV confirms an app
 * after its first frame. Older builds, covers and inconsistent replies keep the input label.
 * Connection and pairing failures propagate. No persistence or shortcut catalog lookup.
 * The touchpad names its second button after the desktop's report.
 */
package app.lumoremote

import org.json.JSONObject

internal const val HUB_INPUT = "lumohub"
private const val DESKTOP = "web.desktop"

private val localId = Regex("app\\.[a-z0-9]{1,22}")
private val webId = Regex("web\\.[a-z][a-z0-9-]{0,31}")

/** Only these Hub programs have a shortcut. Home, the private browser and the desktop are display-only. */
internal fun lumoProgram(id: String): AppPayload? =
    when {
        id == "lumoplayer" || localId.matches(id) -> AppPayload(3, id, null)
        id != "web.screen" && id != DESKTOP && webId.matches(id) -> AppPayload(4, id, null)
        else -> null
    }

/** The desktop is in front with nothing of the TV over it. The touchpad's second button is a right click there. */
internal val TvState.showsDesktop get() = foregroundApp == "4/$DESKTOP"

internal fun List<TvInput>.selectedHub(): TvInput? =
    singleOrNull { it.selected }?.takeIf { it.id == HUB_INPUT && it.enabledOnRemote }

internal fun Device.hubState(inputs: List<TvInput>): TvState? {
    val source = inputs.selectedHub() ?: return null
    val item =
        try {
            get("/app/current").optJSONObject("ITEM")
        } catch (e: RemoteException) {
            if (!e.notOffered && e.result != "NOT_SUPPORTED") throw e
            null
        }
    val app = item?.takeIf { it.opt("TYPE") == "T_APP_V1" }?.optJSONObject("VALUE")
    val id = app?.opt("APP_ID") as? String ?: ""
    val namespace = app?.opt("NAME_SPACE")
    // A Lumo report never contains a URL. Only the stable app ID is public.
    val program = lumoProgram(id)?.takeIf { it.namespace == namespace }
    val name =
        when {
            app == null || app.opt("MESSAGE") !== JSONObject.NULL -> null
            namespace == 3 && id == HUB_INPUT -> source.label
            // The TV sends this name too. A fixed one keeps text from the TV off the screen.
            namespace == 4 && id == DESKTOP -> "Desktop"
            program == null -> null
            id == "lumoplayer" -> "Lumo Player"
            program.namespace == 3 -> "${source.label} · ${id.substringAfter('.')}"
            program.namespace == 4 -> "Web · ${id.substringAfter('.')}"
            else -> null
        }
    return TvState(
        inputs,
        app = null,
        appName = name ?: source.label,
        playbackProfileId = null,
        foregroundApp = name?.let { "$namespace/$id" },
    )
}
