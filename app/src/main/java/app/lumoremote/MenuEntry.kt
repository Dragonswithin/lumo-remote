/**
 * Describes controls read from a SmartCast menu and the active picture context. These immutable
 * values have no I/O or persistence. Missing optional firmware fields stay absent in the UI.
 */
package app.lumoremote

internal enum class ControlKind {
    MENU,
    TEXT,
    ACTION,
    CHOICE,
    RANGE,
    INFO,
}

internal data class MenuEntry(
    val name: String,
    val label: String,
    val enabled: Boolean,
    val kind: ControlKind,
    val value: String? = null,
    val path: String? = null,
    val choices: List<String> = emptyList(),
    val min: Int? = null,
    val max: Int? = null,
    val step: Int? = null,
    val fixed: Boolean = false,
    val confirm: String? = null,
    val typed: String? = null,
    val named: Int? = null,
)

internal data class PictureContext(val inputName: String?, val mode: String?, val context: String)

internal data class PictureOverview(
    val items: List<MenuEntry>,
    val tools: List<MenuEntry>,
    val presets: List<String>,
    val context: String,
)

internal data class PictureDraft(
    val name: String,
    val base: String,
    val context: String,
    val changes: Map<String, String>,
)
