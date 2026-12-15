/**
 * Presents advertised TV and soundbar menus, audio controls, equalizers and network status. The
 * ViewModel reads the selected device on a worker and rereads controls after writes. It stores no
 * preferences. Unsupported settings are omitted and failed reads can be retried.
 */
package app.lumoremote

import android.app.Application
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.util.concurrent.atomic.AtomicBoolean

private const val TV_ADMIN_ROUTE = "tv-menu/$TV_ADMIN"
internal const val PRIVACY_RESET_ROUTE = "$TV_ADMIN_ROUTE?privacy"

internal data class LocatedControl(val folder: String, val entry: MenuEntry)

internal class MenuSettingsModel(app: Application) : SettingsEditorModel(app) {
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

    var resetResult by mutableStateOf<String?>(null)
        private set
    var saveBeforeReset by mutableStateOf(true)
    private var resetActive = AtomicBoolean()

    override fun clearDraft() {
        super.clearDraft()
        resetResult = null
        saveBeforeReset = true
        resetActive.set(false)
    }

    private var target = ""
    private var origin by mutableStateOf("")
    private val labels = mutableMapOf<String, String>()
    val title
        get() =
            RemoteAction.titleFor(route)?.let { uiString(it) }
                ?: labels[route]
                ?: when (route) {
                    TV_ADMIN_ROUTE -> uiString(R.string.reset_admin)
                    "bar-menu/network" -> uiString(R.string.label_network_details)
                    "tv-tuning" -> uiString(R.string.label_equalizer)
                    "bar-tuning" -> uiString(R.string.label_soundbar_tuning)
                    "bar-wifi" -> uiString(R.string.label_bar_network)
                    else -> uiString(R.string.label_settings)
                }

    fun enter(id: String, device: String, path: String) {
        if (attached && id == target && origin == path) {
            if (!busy && resetResult == null) refresh()
            return
        }
        origin = path
        show(id, device, path.substringBefore('?'))
    }

    private fun show(id: String, device: String, path: String) {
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
        labels[page] = titleOf(control)
        show(target, kind, page)
    }

    private fun folder() =
        when (route) {
            "audio",
            "bar-tuning" -> "audio"
            "tv-tuning" -> "audio/equalizer"
            else -> route.substringAfter('/', "")
        }

    fun refresh() {
        if (busy || resetResult != null) return
        progress =
            if (checkingWrite) uiString(R.string.label_checking_result)
            else uiString(R.string.label_reading_settings)
        checkingWrite = false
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
                            device == "tv" && folder == TV_ADMIN ->
                                entry.name !in
                                    listOf("smart_interactivity", "advertising", "power_indicator")
                            device == "tv" &&
                                Regex("devices/[^/]+").matches(folder) &&
                                folder != "devices/name_input" ->
                                entry.name !in
                                    listOf("picture_size", "picture_position", "name_input")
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
                runCatching {
                        backend.browse(id, device, TV_ADMIN).find { it.name == "power_indicator" }
                    }
                    .getOrNull()
                    ?.let {
                        items.add(
                            items.indexOfFirst { row -> row.entry.name == "power_mode" } + 1,
                            LocatedControl(TV_ADMIN, it),
                        )
                    }
            }
            items
        }) {
            rows = it.sortedBy { item -> item.entry.typed != null }
        }
    }

    fun set(entry: LocatedControl, value: String) {
        if (!canApply(entry.entry, value)) return
        val id = target
        val device = kind
        writeSetting(
            entry,
            { backend.change(id, device, entry.folder, entry.entry.name, value, null) },
            ::refresh,
        )
    }

    fun act(entry: LocatedControl, confirm: String, name: String) {
        if (entry.entry.kind != ControlKind.ACTION || resetResult != null) return
        val reset = entry.entry.typed != null
        if (!canApply(entry.entry, if (reset) confirm else name)) return
        val id = target
        val device = kind
        val save = device == "tv" && reset && saveBeforeReset
        val active = AtomicBoolean(true).also { resetActive = it }
        progress =
            if (save) uiString(R.string.backup_saving_reset)
            else if (reset) uiString(R.string.label_sending_factory_reset)
            else uiString(R.string.sending_action, titleOf(entry.entry))
        checkingWrite = true
        work({ backend.action(id, device, entry.folder, entry.entry.name, confirm, name, save, active::get) }) {
            accepted ->
            if (reset) {
                resetResult =
                    if (accepted) uiString(R.string.factory_reset_sent)
                    else uiString(R.string.factory_reset_uncertain)
                rows = emptyList()
            } else if (!accepted) {
                status = uiString(R.string.action_disconnected)
            } else refresh()
        }
    }

    fun hotspot() {
        val id = target
        progress = uiString(R.string.label_changing_setup_wifi)
        checkingWrite = true
        val action = if (wifi?.hotspot == "on") "hotspot-off" else "hotspot-on"
        work({ Soundbar(backend.device(id, "soundbar")).hotspot(action) }) {
            wifi = it
            checkingWrite = false
        }
    }

    val backToRemote
        get() = route == origin && route !in listOf("tv-tuning", "bar-wifi", "bar-menu/network")

    val backToPrivacy
        get() = origin == PRIVACY_RESET_ROUTE && route == TV_ADMIN_ROUTE

    fun back(navigate: (String) -> Unit) {
        when {
            backToPrivacy -> navigate("privacy")
            backToRemote -> navigate("remote")
            route == "bar-menu/network" -> navigate("bar-wifi")
            '/' in route -> show(target, kind, route.substringBeforeLast('/'))
            route == "bar-wifi" -> navigate("bar-menu")
            else -> navigate("audio")
        }
    }
}

@Composable
internal fun MenuSettingsScreen(
    model: MenuSettingsModel,
    remote: DeviceRemoteModel,
    target: String,
    navigate: (String) -> Unit,
) {
    BackHandler { model.back(navigate) }
    NativeSettingsPage(
        model.title,
        back = { model.back(navigate) },
        backLabel =
            stringResource(
                when {
                    model.backToPrivacy -> R.string.label_tv_privacy
                    model.backToRemote -> R.string.label_remote
                    else -> R.string.back
                }
            ),
        card = true,
    ) {
        SettingsNote(target)
        if (model.busy) StatusMessage(model.progress)
        model.resetResult?.let { result ->
            StatusMessage(result)
            SettingsNote(stringResource(R.string.reset_pair_again))
            SettingsLink(stringResource(R.string.shortcut_devices), { navigate("welcome") })
            return@NativeSettingsPage
        }
        StatusMessage(model.status)
        if (model.route == "tv-menu/network") TvWifiLink(navigate, !model.busy)
        if (model.route == "audio" && model.kind == "soundbar") {
            SoundbarControls(remote, navigate, settings = true)
        }
        if (model.route == "audio" && model.kind == "tv") {
            SettingsLink(
                stringResource(R.string.label_volume_controls),
                { navigate("volume/audio") },
                detail = stringResource(R.string.volume_controls_hint),
            )
            val speakers = model.rows.find { it.entry.name == "tv_speakers" }
            val tuning = model.rows.find { it.entry.name == "equalizer" }
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.label_tv_speakers),
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                )
                if (speakers != null)
                    settingHelp("tv", "audio", "tv_speakers")?.let {
                        SettingHelpButton(stringResource(R.string.label_tv_speakers), it)
                    }
                if (tuning != null)
                    SettingsButton(
                        stringResource(R.string.open_tuning),
                        { navigate("tv-tuning") },
                        enabled =
                            !model.busy && tuning.entry.enabled && speakers?.entry?.value != "Off",
                    )
            }
            StatusMessage(remote.message)
            val reading = remote.audio
            if (reading?.level != null)
                SettingsNote(
                    stringResource(
                        if (reading.muted) R.string.muted_volume else R.string.level_reading,
                        reading.level,
                    )
                )
            if (speakers != null) {
                val entry = speakers.entry
                if (entry.choices.isNotEmpty())
                    SettingsChoices(
                        entry.choices,
                        entry.value,
                        !model.busy && entry.enabled && !entry.fixed,
                    ) {
                        model.set(speakers, it)
                    }
                else SettingsNote(entry.value ?: stringResource(R.string.label_unavailable))
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for ((key, label) in
                    listOf(
                        "down" to stringResource(R.string.volume_down_short),
                        "mute" to stringResource(R.string.label_mute),
                        "up" to stringResource(R.string.volume_up_short),
                    )) SettingsButton(
                    label,
                    { remote.volume(key) },
                    Modifier.weight(1f),
                    active = key == "mute" && reading?.muted == true,
                )
            }
        }
        model.soundbar?.let { bar ->
            val tuning = listOf("eq", "bass", "treble", "subwoofer")
            if (tuning.none { it in bar.controls })
                SettingsNote(stringResource(R.string.bar_tuning_empty))
            for (name in tuning) {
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
                    model.editor,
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
                val active = state.hotspot == "on"
                SettingsNote(
                    when (state.hotspot) {
                        "on" -> stringResource(R.string.label_setup_wifi_is_on)
                        "off" -> stringResource(R.string.label_setup_wifi_is_off)
                        else -> stringResource(R.string.label_wifi_unknown)
                    }
                )
                val action =
                    if (active) stringResource(R.string.label_stop_setup_wifi)
                    else stringResource(R.string.label_start_setup_wifi)
                var confirm by remember { mutableStateOf(false) }
                SettingsButton(
                    action,
                    { confirm = true },
                    enabled = !model.busy && state.hotspot != "unknown",
                )
                if (confirm)
                    ConfirmAction(
                        stringResource(R.string.confirm_action, action),
                        stringResource(R.string.hotspot_disconnect, target),
                        action,
                        { confirm = false },
                        {
                            confirm = false
                            model.hotspot()
                        },
                    )
            }
            SettingsLink(
                stringResource(R.string.label_network_details),
                { navigate("bar-menu/network") },
            )
            SettingsLink(
                stringResource(R.string.label_change_wifi_network),
                { navigate("setup/change") },
                detail = stringResource(R.string.bar_wifi_change, target),
            )
            if (model.status.isNotEmpty())
                SettingsLink(stringResource(R.string.shortcut_devices), { navigate("welcome") })
        }
        val off =
            model.route == "audio" &&
                model.rows.any { it.entry.name == "tv_speakers" && it.entry.value == "Off" }
        if (off) SettingsNote(stringResource(R.string.tv_speakers_disabled))
        if (
            model.route == "tv-menu/$MOBILE_DEVICES" &&
                model.rows.isEmpty() &&
                !model.busy &&
                model.status.isEmpty()
        )
            SettingsNote(stringResource(R.string.paired_devices_empty))
        if (
            model.rows.isEmpty() &&
                !model.busy &&
                model.status.isEmpty() &&
                model.route !in listOf("audio", "bar-tuning", "bar-wifi", "tv-menu/$MOBILE_DEVICES", "tv-menu/network")
        ) {
            SettingsNote(stringResource(R.string.no_menu_options))
        }
        for (item in model.rows) {
            val entry = item.entry
            if (
                model.route == "audio" &&
                    entry.name in listOf("mute", "volume", "tv_speakers", "equalizer")
            )
                continue
            val enabled =
                !model.busy &&
                    (!off ||
                        entry.name !in
                            listOf("surround_sound", "volume_leveling", "balance", "equalizer"))
            if (model.kind == "tv" && entry.typed != null) {
                PreferenceSwitch(
                    stringResource(R.string.backup_before_reset),
                    stringResource(R.string.backup_reset_detail),
                    model.saveBeforeReset,
                    enabled,
                ) { model.saveBeforeReset = it }
            }
            SettingControl(
                model.kind,
                item.folder,
                entry,
                enabled,
                { model.set(item, it) },
                { confirm, name -> model.act(item, confirm, name) },
                {
                    when {
                        model.route == "bar-menu" && entry.name == "network" -> navigate("bar-wifi")
                        else -> model.open(entry)
                    }
                },
                model.editor,
                target,
            )
        }
        SettingsButton(
            if (model.status.isEmpty()) stringResource(R.string.label_refresh)
            else if (model.checkingWrite) stringResource(R.string.label_check_result)
            else stringResource(R.string.label_reload),
            if (model.route == "audio" && model.kind == "soundbar") remote::refresh
            else model::refresh,
            enabled = !model.busy,
        )
    }
}
