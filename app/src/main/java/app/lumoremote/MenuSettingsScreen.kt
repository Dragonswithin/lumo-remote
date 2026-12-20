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

private const val TV_ADMIN_ROUTE = "tv-menu/$TV_ADMIN"

internal class MenuSettingsModel(app: Application) : SettingsEditorModel(app) {
    private val backend
        get() = RemoteBackend.get(getApplication())

    var rows by mutableStateOf(emptyList<LocatedControl>())
        private set

    var wifi by mutableStateOf<SetupWifiStatus?>(null)
        private set
    var broadcastCheck by mutableStateOf<AccessPointCheck?>(null)
        private set
    var castSetup by mutableStateOf<TvCastSetup?>(null)
        private set
    private var reviewed by mutableStateOf<GoogleOptIn?>(null)

    var route by mutableStateOf("")
        private set

    var kind by mutableStateOf("")
        private set

    var resetResult by mutableStateOf<String?>(null)
        private set
    var saveBeforeReset by mutableStateOf(true)
    val ipEditor = IpEditor()
    var notice by mutableStateOf("")
        private set

    override fun clearDraft() {
        super.clearDraft()
        resetResult = null
        saveBeforeReset = true
        ipEditor.close()
        notice = ""
        broadcastCheck = null
        castSetup = null
        reviewed = null
    }

    private var target = ""
    private var origin by mutableStateOf("")
    private val labels = mutableMapOf<String, String>()
    private val deviceType get() = WifiDevice.entries.single { it.kind == kind }
    private val menuRoot get() = deviceType.menuRoot
    val title
        get() =
            RemoteAction.titleFor(route)?.let { uiString(it) }
                ?: labels[route]
                ?: when (route) {
                    TV_ADMIN_ROUTE -> uiString(R.string.reset_admin)
                    "tv-menu/network", "bar-menu/network" -> uiString(R.string.label_network_details)
                    "tv-tuning" -> uiString(R.string.label_equalizer)
                    "bar-tuning" -> uiString(R.string.label_soundbar_tuning)
                    "wifi" -> uiString(if (kind == "tv") R.string.label_tv_network else R.string.label_bar_network)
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
        if (target != id) {
            labels.clear()
            wifi = null
        }
        target = id
        kind = device
        enterPage("$id/$path") {
            route = path
            rows = emptyList()
            if (path != "$menuRoot/network" && !path.startsWith("$menuRoot/network/")) wifi = null
            refresh()
        }
    }

    fun open(control: MenuEntry) {
        val page = route.substringBefore('/') + "/" + control.path
        if (page == "$menuRoot/network") {
            show(target, kind, "wifi")
            return
        }
        labels[page] = titleOf(control)
        show(target, kind, page)
    }

    fun networkDetails() {
        if (route == "wifi") show(target, kind, "$menuRoot/network")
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
        notice = ""
        progress =
            if (checkingWrite) uiString(R.string.label_checking_result)
            else uiString(R.string.label_reading_settings)
        checkingWrite = false
        val id = target
        val device = kind
        val page = route
        val folder = folder()
        if (page == "wifi") {
            val type = deviceType
            wifi = null
            work({ backend.setupWifi(id, type) }, receive = ::showWifi)
            return
        }
        val type = deviceType
        val connection = wifi?.connection
        castSetup = null
        work({
            val cast = if (page == TV_CAST_MENU && type == WifiDevice.TV) backend.castMenu(id) else null
            val entries = menuEntries(type, page, folder, connection) { path ->
                if (path == "cast" && cast != null) cast.first else backend.browse(id, device, path)
            }
            entries to cast?.second
        }) { (entries, cast) ->
            rows = entries
            castSetup = cast
            if (reviewed != cast?.offer) reviewed = null
        }
    }

    fun set(entry: LocatedControl, value: String) {
        if (!canApply(entry.entry, value)) return
        val id = target
        val device = kind
        val active = operationActive()
        writeSetting(
            entry,
            { backend.settings.change(id, device, entry.folder, entry.entry.name, value, null, active) },
            ::refresh,
        )
    }

    fun applyIp() {
        if (busy || route != "$menuRoot/network") return
        val edit = ipEditor.submission() ?: return
        if (rows.singleOrNull { it.entry.ip != null }?.entry?.ip != edit.original) {
            ipEditor.close()
            status = uiString(R.string.ip_settings_changed)
            return
        }
        val id = target
        val type = deviceType
        ipEditor.close()
        progress = uiString(R.string.applying_ip_settings)
        notice = ""
        work({ backend.changeIp(id, type, edit.original, edit.value) }) { confirmed ->
            if (confirmed) {
                refresh()
                notice = uiString(R.string.ip_confirmed)
            } else {
                rows = emptyList()
                status = uiString(R.string.ip_unconfirmed)
            }
        }
    }

    fun act(entry: LocatedControl, confirm: String, name: String) {
        if (entry.entry.kind != ControlKind.ACTION || resetResult != null) return
        val reset = entry.entry.typed != null
        if (!canApply(entry.entry, if (reset) confirm else name)) return
        val id = target
        val device = kind
        val save = reset && saveBeforeReset
        val active = operationActive()
        progress =
            if (save) uiString(R.string.backup_saving_reset)
            else if (reset) uiString(R.string.label_sending_factory_reset)
            else uiString(R.string.sending_action, titleOf(entry.entry))
        checkingWrite = true
        var dispatched = false
        work(
            {
                backend.settings.action(
                    id, device, entry.folder, entry.entry.name, confirm, name, save,
                    dispatch = { dispatched = true }, active = active,
                )
            },
            detached = { result ->
                if (reset && dispatched) {
                    val message = if (result.getOrNull() == true) R.string.factory_reset_sent
                        else R.string.factory_reset_uncertain
                    android.widget.Toast.makeText(getApplication(), message, android.widget.Toast.LENGTH_LONG).show()
                }
            },
        ) { accepted ->
            if (reset) {
                resetResult =
                    if (accepted) uiString(R.string.factory_reset_sent)
                    else uiString(R.string.factory_reset_uncertain)
                rows = emptyList()
            } else if (!accepted) {
                status = uiString(R.string.action_disconnected)
            } else {
                refresh()
                if (entry.folder == "network/test_connection") notice = uiString(R.string.test_requested)
            }
        }
    }

    private fun offerFor(tv: RemoteDevice) = castSetup?.offer?.takeIf {
        !busy && route == TV_CAST_MENU && kind == "tv" && it.tvId == target && it.matches(tv)
    }

    fun reviewPolicy(tv: RemoteDevice, launch: () -> Boolean) {
        if (busy || route != TV_CAST_MENU || target != tv.id || tv.kind != "tv") return
        reviewed = if (launch()) offerFor(tv) else null
    }

    fun canConfirm(tv: RemoteDevice) = reviewed != null && reviewed == offerFor(tv)

    fun cancelOptIn() {
        reviewed = null
    }

    fun optIn(tv: RemoteDevice, acknowledged: Boolean) {
        if (!acknowledged || !canConfirm(tv)) return
        val offer = reviewed ?: return
        reviewed = null
        val active = operationActive()
        notice = ""
        castSetup = null
        progress = uiString(R.string.cast_choice_sending)
        checkingWrite = true
        work({ backend.optInToGoogle(offer, active) }) {
            checkingWrite = false
            castSetup = TvCastSetup(TvTerms.ACCEPTED, true)
            notice = uiString(R.string.cast_choice_confirmed)
        }
    }

    fun checkCastReceiver() {
        if (busy || route != TV_CAST_MENU || kind != "tv" || castSetup == null) return
        val id = target
        val active = operationActive()
        notice = ""
        progress = uiString(R.string.cast_checking_receiver)
        work({ backend.checkCastReceiver(id, active) }) { mirroring ->
            notice = uiString(if (mirroring) R.string.cast_receiver_busy else R.string.cast_receiver_ready)
        }
    }

    private fun showWifi(state: SetupWifiStatus) {
        wifi = state
        broadcastCheck = broadcastCheck?.read(state.hotspot)
    }

    fun watchBroadcast(): AccessPointWatch {
        val id = target
        val type = deviceType
        return AccessPointWatch(
            current = { wifi?.takeIf { target == id && route == "wifi" && !busy } },
            checking = { broadcastCheck?.checking == true },
            read = { previous -> backend.checkBroadcast(id, type, previous) },
            update = ::showWifi,
        )
    }

    fun setHotspot(enabled: Boolean) {
        val current = wifi?.hotspot ?: return
        if (busy || broadcastCheck?.checking == true || route != "wifi" || wifi?.canChange != true ||
            current == enabled
        ) return
        val id = target
        val type = deviceType
        progress = uiString(R.string.label_changing_setup_wifi)
        broadcastCheck = null
        checkingWrite = true
        wifi = null
        work({ backend.setupWifi(id, type, enabled) }) {
            broadcastCheck = AccessPointCheck(enabled)
            showWifi(it)
            checkingWrite = false
        }
    }

    val backToRemote
        get() = route == origin && route != "tv-tuning"

    fun back(navigate: (String) -> Unit) {
        when {
            backToRemote -> navigate("remote")
            route == "wifi" -> show(target, kind, menuRoot)
            route == "$menuRoot/network" -> show(target, kind, "wifi")
            '/' in route -> show(target, kind, parentMenu(route))
            else -> navigate("audio")
        }
    }
}

@Composable
internal fun MenuSettingsScreen(
    model: MenuSettingsModel,
    target: String,
    navigate: (String) -> Unit,
    device: RemoteDevice,
    updateTerms: (DeviceRoster) -> Unit,
    openPolicy: () -> Boolean,
) {
    BackHandler { model.back(navigate) }
    NativeSettingsPage(
        model.title,
        back = { model.back(navigate) },
        backLabel = stringResource(if (model.backToRemote) R.string.label_remote else R.string.back),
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
        StatusMessage(model.notice)
        if (model.route == RemoteAction.BAR_INPUTS.route && model.rows.isNotEmpty())
            SettingsNote(stringResource(R.string.bar_input_hint))
        if (model.route == "audio" && model.kind == "tv") {
            val speakers = model.rows.find { it.entry.name == "tv_speakers" }
            val tuning = model.rows.find { it.entry.name == "equalizer" && it.entry.canOpen }
            if (speakers != null || tuning != null) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                ) {
                    if (speakers != null) {
                        val label = stringResource(R.string.label_tv_speakers)
                        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                        settingHelp("tv", "audio", "tv_speakers")?.let { SettingHelpButton(label, it) }
                    }
                    if (tuning != null)
                        SettingsButton(
                            stringResource(R.string.open_tuning),
                            { navigate("tv-tuning") },
                            enabled = !model.busy,
                        )
                }
            }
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
                entry.availabilityHint()?.let { SettingsNote(stringResource(it)) }
            }
            if (tuning != null && !tuning.entry.enabled)
                SettingsNote(stringResource(R.string.tuning_available_note))
        }
        if (model.route == "bar-tuning" && model.rows.isEmpty() && !model.busy && model.status.isEmpty())
            SettingsNote(stringResource(R.string.bar_tuning_empty))
        if (model.route == "wifi") NetworkSettings(model, target, navigate)
        if (model.route == TV_CAST_MENU && device.kind == "tv") {
            TvCastSettings(model, device, updateTerms, openPolicy)
        }
        val off =
            model.route == "audio" &&
                model.rows.any { it.entry.name == "tv_speakers" && it.entry.value.equals("Off", true) }
        if (off) SettingsNote(stringResource(R.string.tv_speakers_off_note))
        if (
            model.route == "tv-menu/$MOBILE_DEVICES" &&
                model.rows.isEmpty() &&
                !model.busy &&
                model.status.isEmpty()
        )
            SettingsNote(stringResource(R.string.paired_devices_empty))
        if (
            model.rows.isEmpty() &&
                model.castSetup == null &&
                !model.busy &&
                model.status.isEmpty() &&
                model.route !in listOf("bar-tuning", "wifi", "tv-menu/$MOBILE_DEVICES")
        ) {
            SettingsNote(stringResource(R.string.no_menu_options))
        }
        for (item in model.rows) {
            val entry = item.entry
            if (model.route == "audio" && entry.name in listOf("tv_speakers", "equalizer")) continue
            if (entry.ip != null) {
                IpSettingsControl(model, entry.ip, target)
                continue
            }
            val enabled = !model.busy
            if (entry.typed != null) {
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
                { model.open(entry) },
                model.editor,
                target,
            )
        }
        SettingsButton(
            if (model.status.isEmpty()) stringResource(R.string.label_refresh)
            else if (model.checkingWrite) stringResource(R.string.label_check_result)
            else stringResource(R.string.label_reload),
            model::refresh,
            enabled = !model.busy,
        )
    }
}
