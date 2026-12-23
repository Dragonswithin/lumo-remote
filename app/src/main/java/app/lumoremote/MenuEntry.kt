/**
 * Describes controls read from a SmartCast menu and the active picture context. These immutable
 * values have no I/O or persistence. Missing optional firmware fields stay absent in the UI.
 */
package app.lumoremote

internal enum class ControlKind {
    MENU,
    TEXT,
    ACTION,
    IP,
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
    @param:androidx.annotation.StringRes val confirm: Int? = null,
    val typed: String? = null,
    val named: Int? = null,
    val allowEmpty: Boolean = false,
    @param:androidx.annotation.StringRes val valueLabel: Int? = null,
    val ip: IpSettings? = null,
    /** Why Lumo itself locks this row. The TV would accept a change. */
    @param:androidx.annotation.StringRes val lock: Int? = null,
) {
    val titleResource
        get() =
            when (name) {
                "vizio_tv_remote" -> R.string.vizio_tv_remote
                "vizio_privacy_policy" -> R.string.tv_policy
                "eq" -> R.string.label_equalizer
                "ip_address" -> R.string.ip_address_label
                "mac_address" -> R.string.mac_address_label
                "network" -> R.string.label_network
                "eco_power" -> R.string.label_eco_power
                "reset_and_admin" -> R.string.reset_admin
                "reset_defaults",
                TV_FACTORY_RESET -> R.string.reset_device
                else -> if (label.isBlank()) R.string.mobile_unnamed else null
            }
}

internal data class PictureContext(val inputName: String?, val mode: String?, val context: String)

internal data class PictureOverview(
    val items: List<MenuEntry>,
    val tools: List<MenuEntry>,
    val presets: List<String>,
    val selection: PictureContext,
)

internal data class PictureDraft(
    val name: String,
    val base: String,
    val context: String,
    val changes: Map<String, String>,
)
