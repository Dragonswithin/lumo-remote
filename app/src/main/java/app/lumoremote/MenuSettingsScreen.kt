/**
 * Presents advertised TV and soundbar menus, audio controls, equalizers and network status. The
 * ViewModel reads the selected device on a worker and rereads controls after writes. It stores no
 * preferences. Unsupported settings are omitted and failed reads can be retried.
 */
package app.lumoremote

import android.app.Application
import androidx.activity.compose.BackHandler
import androidx.compose.material3.*
import androidx.compose.runtime.*

internal data class LocatedControl(val folder: String, val entry: MenuEntry)

internal class MenuSettingsModel(app: Application) : ScreenWorkerModel(app) {
    private val backend
        get() = RemoteBackend.get(getApplication())

    var rows by mutableStateOf(emptyList<LocatedControl>())
        private set

    var wifi by mutableStateOf<BarWifi?>(null)
        private set

    var soundbar by mutableStateOf<BarStatus?>(null)
        private set

    var route by mutableStateOf("")
        private set

    var kind by mutableStateOf("")
        private set

    private var target = ""
    private val labels = mutableMapOf<String, String>()
    val title
        get() =
            labels[route]
                ?: when (route.substringBefore('/')) {
                    "tv-menu" -> "TV settings"
                    "bar-menu" -> "Soundbar settings"
                    "tv-tuning",
                    "bar-tuning" -> "Equalizer"
                    "bar-wifi" -> "Soundbar Wi-Fi & network"
                    else -> "Audio"
                }

    fun enter(id: String, device: String, path: String) {
        if (target != id) labels.clear()
        target = id
        kind = device
        enterPage("$id/$path") {
            route = path
            rows = emptyList()
            wifi = null
            soundbar = null
            refresh()
        }
    }

    fun open(control: MenuEntry) {
        val page = route.substringBefore('/') + "/" + control.path
        labels[page] = control.label
        enter(target, kind, page)
    }

    private fun folder() =
        when (route) {
            "audio",
            "bar-tuning" -> "audio"
            "tv-tuning" -> "audio/equalizer"
            else -> route.substringAfter('/', "")
        }

    fun refresh() {
        val id = target
        val device = kind
        val page = route
        val folder = folder()
        if (page == "bar-wifi") {
            work({ Soundbar(backend.device(id, device)).wifiStatus() }) { wifi = it }
            return
        }
        if (page == "audio" && device == "soundbar") return
        if (page == "bar-tuning") {
            work({ Soundbar(backend.device(id, device)).status() }) { soundbar = it }
            return
        }
        work({
            val items =
                backend
                    .browse(id, device, folder)
                    .filter { entry ->
                        when {
                            page == "audio" ->
                                entry.name in
                                    listOf(
                                        "tv_speakers",
                                        "volume",
                                        "mute",
                                        "surround_sound",
                                        "volume_leveling",
                                        "volume_control_display",
                                        "digital_audio_out",
                                        "analog_audio_out",
                                        "balance",
                                        "lip_sync",
                                        "equalizer",
                                    )
                            page == "tv-tuning" ->
                                entry.name == "audio_mode" || entry.kind == ControlKind.RANGE
                            device == "soundbar" && folder.isEmpty() -> entry.name != "input"
                            device == "soundbar" && folder == "system" ->
                                entry.name != "sleep_timer"
                            device == "soundbar" && folder == "cast" ->
                                entry.name !in listOf("soft_ap_status", "soft_ap_mode")
                            device == "soundbar" && folder == "audio" ->
                                entry.name == "bluetooth_pair"
                            device == "tv" && folder.isEmpty() ->
                                entry.name !in listOf("picture", "audio")
                            device == "tv" && folder == "system" -> entry.name != "aspect_ratio"
                            device == "tv" && folder == "timers" ->
                                entry.name !in listOf("sleep_timer", "blank_screen")
                            device == "tv" && folder == "system/reset_and_admin" ->
                                entry.name !in
                                    listOf("smart_interactivity", "advertising", "power_indicator")
                            device == "tv" &&
                                Regex("devices/[^/]+").matches(folder) &&
                                folder != "devices/name_input" ->
                                entry.name !in
                                    listOf(
                                        "picture_size",
                                        "picture_position",
                                        "hdmi_color",
                                        "name_input",
                                    )
                            else -> true
                        }
                    }
                    .map { LocatedControl(folder, it) }
                    .toMutableList()
            if (page == "bar-menu") {
                val at = items.indexOfFirst { it.entry.path == "audio" }
                if (at >= 0) {
                    val moved =
                        runCatching {
                                backend.browse(id, device, "audio").find {
                                    it.name == "bluetooth_pair"
                                }
                            }
                            .getOrNull()
                    items.removeAt(at)
                    if (moved != null) items.add(at, LocatedControl("audio", moved))
                }
            }
            if (page == "tv-menu/system") {
                val from = "system/reset_and_admin"
                runCatching {
                        backend.browse(id, device, from).find { it.name == "power_indicator" }
                    }
                    .getOrNull()
                    ?.let {
                        items.add(
                            items.indexOfFirst { row -> row.entry.name == "power_mode" } + 1,
                            LocatedControl(from, it),
                        )
                    }
            }
            items
        }) {
            rows = it
        }
    }

    fun set(entry: LocatedControl, value: String) {
        val id = target
        val device = kind
        work({ backend.change(id, device, entry.folder, entry.entry.name, value, null) }) {
            refresh()
        }
    }

    fun act(entry: LocatedControl, confirm: String, name: String) {
        val id = target
        val device = kind
        work({ backend.action(id, device, entry.folder, entry.entry.name, confirm, name) }) {
            refresh()
            if (!it) status = "The device dropped the connection."
        }
    }

    fun hotspot() {
        val id = target
        val action = if (wifi?.hotspot == "on") "hotspot-off" else "hotspot-on"
        work({ Soundbar(backend.device(id, "soundbar")).hotspot(action) }) { wifi = it }
    }

    fun back(navigate: (String) -> Unit) {
        when {
            '/' in route -> enter(target, kind, route.substringBeforeLast('/'))
            route == "bar-wifi" -> navigate("bar-menu")
            route == "bar-tuning" -> navigate("remote")
            route == "tv-tuning" -> navigate("audio")
            else -> navigate("settings")
        }
    }
}

@Composable
internal fun MenuSettingsScreen(
    model: MenuSettingsModel,
    remote: DeviceRemoteModel,
    navigate: (String) -> Unit,
) {
    BackHandler { model.back(navigate) }
    NativeSettingsPage(model.title, model.kind == "tv", navigate, back = { model.back(navigate) }) {
        if (model.busy) Text("Reading settings…")
        if (model.status.isNotEmpty()) Text(model.status)
        if (model.route == "audio" && model.kind == "soundbar") {
            PowerKey(remote, "Soundbar")
            SoundbarControls(remote, navigate)
        }
        if (model.route == "audio" && model.kind == "tv") {
            val level = model.rows.find { it.entry.name == "volume" }?.entry?.value
            val muted = model.rows.any { it.entry.name == "mute" && it.entry.value == "On" }
            if (level != null) Text("Vol $level" + if (muted) " · muted" else "")
            androidx.compose.foundation.layout.Row {
                for ((key, label) in
                    listOf("down" to "Vol −", "mute" to "Mute", "up" to "Vol +")) TextButton(
                    onClick = { remote.volume(key) { model.refresh() } }
                ) {
                    Text(label)
                }
            }
        }
        model.soundbar?.let { bar ->
            for (name in listOf("eq", "bass", "treble", "subwoofer")) {
                val entry = bar.controls[name] ?: continue
                val item = LocatedControl("audio", entry)
                SettingControl(
                    "soundbar",
                    "audio",
                    entry,
                    !model.busy,
                    { model.set(item, it) },
                    { _, _ -> },
                    {},
                )
            }
        }
        if (model.route == "bar-wifi") {
            model.wifi?.let { state ->
                Text(
                    listOf(state.connection.link, state.connection.status, state.connection.ssid)
                        .filter(String::isNotEmpty)
                        .joinToString(" · ")
                )
                OutlinedButton(
                    onClick = model::hotspot,
                    enabled = !model.busy && state.hotspot != "unknown",
                ) {
                    Text("Setup hotspot · " + state.hotspot)
                }
            }
            OutlinedButton(onClick = { navigate("bar-menu/network") }) { Text("Network details") }
            OutlinedButton(onClick = { navigate("setup") }) { Text("Change Wi-Fi network") }
        }
        val off =
            model.route == "audio" &&
                model.rows.any { it.entry.name == "tv_speakers" && it.entry.value == "Off" }
        if (off)
            Text(
                "Surround, leveling, balance and the equalizer shape the TV speakers, which are Off."
            )
        for (item in model.rows) {
            val entry = item.entry
            if (model.route == "audio" && entry.name in listOf("mute", "volume")) continue
            val enabled =
                !model.busy &&
                    (!off ||
                        entry.name !in
                            listOf("surround_sound", "volume_leveling", "balance", "equalizer"))
            SettingControl(
                model.kind,
                item.folder,
                entry,
                enabled,
                { model.set(item, it) },
                { confirm, name -> model.act(item, confirm, name) },
                {
                    when {
                        model.route == "audio" && entry.name == "equalizer" -> navigate("tv-tuning")
                        model.route == "bar-menu" && entry.name == "network" -> navigate("bar-wifi")
                        else -> model.open(entry)
                    }
                },
            )
        }
        OutlinedButton(onClick = model::refresh, enabled = !model.busy) { Text("Refresh") }
    }
}
