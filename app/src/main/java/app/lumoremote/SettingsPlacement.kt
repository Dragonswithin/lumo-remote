/**
 * Assigns firmware controls to one screen per selected device. Runs on the menu worker with a
 * supplied reader, never persists values and never sends commands. An optional missing folder
 * leaves the main menu usable. The unfiltered firmware inventory is still available to backups.
 */
package app.lumoremote

internal data class LocatedControl(val folder: String, val entry: MenuEntry)

internal val WifiDevice.menuRoot get() = if (this == WifiDevice.TV) "tv-menu" else "bar-menu"

internal fun WifiDevice.ownsMenu(page: String) = when (this) {
    WifiDevice.TV -> page == menuRoot || page == "audio" || page == "tv-tuning"
    WifiDevice.SOUNDBAR -> page == menuRoot || page == "bar-tuning"
}

private const val NETWORK_INFO = "system/system_information/network_information"
private const val MANUAL_INFO = "network/manual_setup_info"
private val portFolder = Regex("devices/[a-z0-9_]+")
private const val INPUT_NAMES = "devices/name_input"

private fun MenuEntry.groupRename() = kind == ControlKind.TEXT && enabled && !fixed

/** A disabled folder can still contain live controls. Only explore these ordinary user menus. */
internal val MenuEntry.canOpen: Boolean
    get() = kind == ControlKind.MENU && path != null && (
        enabled || path == "audio/equalizer" || path == "closed_captions" ||
            portFolder.matches(path.substringBeforeLast('/')) &&
            path.substringAfterLast('/') in setOf("picture_size", "picture_position")
    )

/** The audio screens start inside the firmware menu tree. Back from a child returns to that screen. */
internal fun parentMenu(route: String): String {
    val home = route.substringBefore('/')
    val parent = route.substringBeforeLast('/')
    return when (parent) {
        "audio/audio", "bar-tuning/audio", "tv-tuning/audio/equalizer" -> home
        else -> parent
    }
}

private fun MenuEntry.onBarRemote() = when (name) {
    "volume", "mute" -> true
    "trusurround", "truvolume" -> switchChoices() != null
    else -> false
}
private val broadcastKeys = setOf(
    "soft_ap_mode", "soft_ap_status", "soft_ap_config", "soft_ap_ssid", "start_soft_ap", "stop_soft_ap"
)

private fun networkField(name: String) = when (name) {
    "gateway" -> "default_gateway"
    "preferred_dns_server" -> "pref_dns_server"
    "alternate_dns_server" -> "alt_dns_server"
    "wlan_mac_address" -> "wireless_mac_address"
    "ssid" -> "current_ssid_name"
    "dhcp" -> "dhcp_mode"
    else -> name
}

private fun networkDetails(
    rows: List<MenuEntry>,
    connection: WifiConnection?,
    optional: (String) -> List<MenuEntry>,
): List<LocatedControl> {
    // The same addresses occur in up to three menus. Keep the first live value for each field.
    val shown = mutableSetOf<String>()
    if (rows.any { it.ip != null }) {
        shown += setOf("ip_address", "subnet_mask", "default_gateway", "dhcp_mode", "pref_dns_server", "alt_dns_server")
    }
    if (!connection?.link.isNullOrBlank()) shown.add("connection_type")
    if (!connection?.status.isNullOrBlank()) shown.add("connection_status")
    if (!connection?.ssid.isNullOrBlank()) shown.add("current_ssid_name")
    val fields = mutableListOf<LocatedControl>()
    fun append(folder: String, entries: List<MenuEntry>) {
        for (entry in entries) {
            if (entry.name in setOf("manual_setup_info", "hidden_network_info", "set_wifi_password")) continue
            if (folder != "network" && entry.kind != ControlKind.INFO && !entry.fixed) continue
            if (shown.add(networkField(entry.name))) fields.add(LocatedControl(folder, entry))
        }
    }
    append("network", rows)
    if (rows.any { it.path == MANUAL_INFO }) append(MANUAL_INFO, optional(MANUAL_INFO))
    append(NETWORK_INFO, optional(NETWORK_INFO))
    return fields
}

/** Return actual firmware paths for moved controls so edits still go to their original endpoint. */
internal fun menuEntries(
    type: WifiDevice,
    page: String,
    folder: String,
    connection: WifiConnection? = null,
    read: (String) -> List<MenuEntry>,
): List<LocatedControl> {
    fun optional(path: String) = runCatching { read(path) }.getOrDefault(emptyList())
    val rows = read(folder)
    if (folder == "network") return networkDetails(rows, connection, ::optional)
    val tv = type == WifiDevice.TV
    fun editableName(path: String, key: String) = optional(path).any {
        it.name == key && it.kind == ControlKind.TEXT && it.enabled && !it.fixed
    }
    val input = tv && portFolder.matches(folder) && folder != INPUT_NAMES
    val groupedNames = input && rows.any { it.name == "name_input" } &&
        optional("devices").any { it.enabled && it.path == INPUT_NAMES } &&
        optional(INPUT_NAMES).any {
            it.groupRename() && it.name == folder.substringAfter('/')
        }
    val test = if (folder == "network/test_connection")
        rows.filter { it.name == "test_connection" || it.name == "retest" }
            .maxByOrNull { (if (it.enabled) 2 else 0) + (if (it.name == "test_connection") 1 else 0) }
    else null
    val result = mutableListOf<LocatedControl>()
    for (entry in rows.distinctBy { it.name }) {
        val name = entry.name
        val visible = when {
            folder == "cast" -> name !in broadcastKeys && (!tv || name !in setOf("tos_accepted", GOOGLE_PRIVACY) &&
                (name != "device_name" || !editableName("system", "cast_name")))
            folder == "system" && name == "cast_name" && tv -> entry.enabled && entry.kind == ControlKind.TEXT ||
                !editableName("cast", "device_name")
            folder.startsWith("system/system_information/") && name == "cast_name" ->
                !(tv && editableName("system", "cast_name") || editableName("cast", "device_name"))
            folder == "system/system_information" -> name != "network_information"
            test != null && (name == "test_connection" || name == "retest") -> entry == test
            !tv && folder.isEmpty() -> name != "input" && name != "audio"
            !tv && folder == "input" -> entry.kind == ControlKind.TEXT
            !tv && folder == "system" -> name != "sleep_timer"
            !tv && folder == "audio" -> page == "bar-tuning" && !entry.onBarRemote() && name != "bluetooth_pair"
            !tv -> true
            folder.isEmpty() -> name !in setOf("picture", "audio", "devices")
            folder == "audio" -> page == "audio" && name != "mute" && name != "volume"
            folder == "audio/equalizer" -> page == "tv-tuning"
            folder == "devices" && entry.path == INPUT_NAMES -> entry.enabled && optional(INPUT_NAMES).any {
                it.groupRename()
            }
            folder == INPUT_NAMES -> entry.groupRename()
            folder == "devices" -> name != "current_input" && name != "current_inputs"
            input -> name !in setOf("picture_size", "picture_position", "hdmi_color") &&
                !(groupedNames && name == "name_input")
            folder == "system" -> name != "aspect_ratio"
            folder == "timers" -> name != "sleep_timer" && name != "blank_screen"
            folder == TV_ADMIN -> name !in setOf("smart_interactivity", "advertising", "power_indicator")
            else -> true
        }
        if (visible) {
            // The Network link opens Lumo's status page. Only live capabilities enable its actions.
            val status = folder.isEmpty() && entry.path == "network"
            result.add(LocatedControl(folder, if (status) entry.copy(enabled = true) else entry))
        }
    }
    if (page == type.menuRoot && rows.any { it.name == "cast" } && rows.none { it.name == "network" }) {
        // Some devices advertise the setup broadcast under Cast without a Network menu.
        result.add(LocatedControl("", MenuEntry("network", "", true, ControlKind.MENU, path = "network")))
    }
    if (page == "bar-menu" && rows.any { it.name == "audio" } && rows.none { it.name == "bluetooth_pair" }) {
        optional("audio").find { it.name == "bluetooth_pair" }?.let {
            result.add(0, LocatedControl("audio", it))
        }
    }
    if (page == "tv-menu/system" && rows.none { it.name == "power_indicator" }) {
        optional(TV_ADMIN).find { it.name == "power_indicator" }?.let {
            result.add(result.indexOfFirst { row -> row.entry.name == "power_mode" } + 1, LocatedControl(TV_ADMIN, it))
        }
    }
    return result.sortedBy { it.entry.typed != null }
}
