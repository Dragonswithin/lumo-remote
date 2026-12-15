/**
 * Renders one soundbar’s handset, audio and network controls on the main thread. ViewModels run
 * commands and own temporary readings. Offline and standby states change available controls. No
 * device access or persistence here. Command failures appear on the enclosing screen.
 */
package app.lumoremote

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

@Composable
internal fun SoundbarControls(
    model: DeviceRemoteModel,
    navigate: (String) -> Unit,
    settings: Boolean = false,
) {
    val bar = model.bar
    val reachable = bar != null && !model.barOffline && !model.changingPower
    val enabled = reachable && model.power == DevicePower.ON
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f).padding(end = 10.dp)) {
            if (settings)
                Text(
                    stringResource(R.string.device_soundbar),
                    style = MaterialTheme.typography.titleMedium,
                )
            else
                RemoteMenu(bar?.inputs.orEmpty(), bar?.selected, { model.selectInput(it.id) }, { it.label }) { open ->
                    InputDisplay(
                        bar?.inputLabel,
                        enabled && !bar?.inputs.isNullOrEmpty(),
                        RemoteAction.BAR_INPUTS,
                        open,
                    )
                }
        }
        PowerKey(model, tv = false, settings = settings)
    }
    if (model.barOffline) {
        StatusMessage(stringResource(R.string.bar_disconnected))
        TextButton(onClick = model::refresh) { Text(stringResource(R.string.label_retry)) }
    } else if (model.power == DevicePower.OFF) SettingsNote(stringResource(R.string.bar_standby))
    else if (model.power == DevicePower.UNKNOWN && !model.checkingPower && !model.changingPower)
        SettingsNote(stringResource(R.string.bar_unknown_power))
    else if (!enabled) SettingsNote(stringResource(R.string.bar_checking))
    if (reachable || !settings)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (reachable)
                Text(
                    stringResource(
                        if (bar.controls["mute"]?.value == "On") R.string.muted_volume
                        else R.string.level_reading,
                        bar.controls["volume"]?.value ?: "—",
                    )
                )
            if (!settings) {
                Spacer(Modifier.weight(1f))
                HandsetGuide(tv = false)
            }
        }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for ((label, action, icon) in
            listOf(
                Triple(
                    stringResource(R.string.volume_down_short),
                    "volume-down",
                    R.drawable.remote_quieter,
                ),
                Triple(stringResource(R.string.label_mute), "mute", R.drawable.remote_mute),
                Triple(
                    stringResource(R.string.volume_up_short),
                    "volume-up",
                    R.drawable.remote_louder,
                ),
            )) {
            val muted = bar?.controls?.get("mute")?.value == "On"
            val press = {
                if (action == "mute")
                    model.changeSetting("audio", "mute", if (muted) "Off" else "On")
                else model.key(action)
            }
            val keyEnabled =
                if (action == "mute") enabled && bar?.controls?.get("mute")?.enabled == true
                else reachable && bar?.controls?.get("volume")?.enabled == true
            if (settings)
                SettingsButton(
                    label,
                    press,
                    Modifier.weight(1f),
                    keyEnabled,
                    action == "mute" && muted,
                )
            else
                ConsoleButton(
                    press,
                    Modifier.weight(1f).height(48.dp),
                    keyEnabled,
                    label,
                    fill = if (action == "mute" && muted) litFill else keyFill,
                    hold = RemoteAction.AUDIO,
                ) {
                    RemoteIcon(icon)
                }
        }
    }
    if (bar != null) {
        for ((key, label) in
            listOf(
                "trusurround" to stringResource(R.string.label_surround_sound),
                "truvolume" to stringResource(R.string.label_even_out_loudness),
            )) {
            val entry = bar.controls[key] ?: continue
            val on = entry.value == "On"
            val available = enabled && entry.enabled && entry.value in listOf("On", "Off")
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Row(
                    Modifier.weight(1f).heightIn(min = 48.dp).focusRing().toggleable(
                        on,
                        available,
                        Role.Switch,
                    ) {
                        model.changeSetting("audio", key, if (it) "On" else "Off")
                    },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        stringResource(
                            R.string.label_with_detail,
                            label,
                            entry.value ?: stringResource(R.string.label_unknown),
                        ),
                        Modifier.weight(1f),
                    )
                    Switch(on, null, enabled = available)
                }
                settingHelp("soundbar", "audio", key)?.let { SettingHelpButton(label, it) }
            }
        }
    }
    if (settings) {
        ChoiceButton(
            stringResource(R.string.label_input),
            bar?.inputs.orEmpty(),
            bar?.inputLabel,
            enabled,
            optionLabel = { it.label },
            select = { model.selectInput(it.id) },
        )
        SettingsLink(
            stringResource(R.string.label_soundbar_tuning),
            { navigate("bar-tuning?audio") },
            enabled = enabled,
        )
        SettingsLink(
            stringResource(RemoteAction.BAR_MENU.title),
            { navigate(RemoteAction.BAR_MENU.route + "?audio") },
            enabled = enabled,
        )
    } else {
        RemoteKey(
            stringResource(R.string.label_soundbar_tuning),
            modifier = Modifier.fillMaxWidth(),
            enabled = enabled,
        ) {
            navigate("bar-tuning")
        }
        RemoteKey(
            stringResource(RemoteAction.BAR_MENU.title),
            modifier = Modifier.fillMaxWidth(),
            enabled = enabled,
        ) {
            navigate(RemoteAction.BAR_MENU.route)
        }
    }
    model.sleep.entry?.let { timer ->
        ChoiceButton(
            stringResource(R.string.label_sleep_timer),
            timer.choices,
            timer.value,
            enabled && timer.enabled,
        ) {
            model.changeSetting("system", "sleep_timer", it)
        }
    }
}

@Composable
internal fun SoundbarNetwork(model: MenuSettingsModel, target: String, navigate: (String) -> Unit) {
    model.wifi?.let { state ->
        val active = state.hotspot
        Text(
            stringResource(
                when (active) {
                    true -> R.string.label_setup_wifi_is_on
                    false -> R.string.label_setup_wifi_is_off
                    null -> R.string.label_wifi_unknown
                }
            ),
            style = MaterialTheme.typography.titleMedium,
        )
        SettingsNote(stringResource(R.string.bar_access_point_detail))
        state.connection?.let {
            SettingsNote(listOf(it.link, it.status, it.ssid).filter(String::isNotEmpty).joinToString(" · "))
        }
        if (active != null) {
            val action = stringResource(
                if (active) R.string.label_stop_setup_wifi else R.string.label_start_setup_wifi
            )
            var confirm by remember(target, active) { mutableStateOf(false) }
            SettingsButton(action, { confirm = true }, enabled = !model.busy)
            if (confirm)
                ConfirmAction(
                    stringResource(R.string.confirm_action, action),
                    stringResource(R.string.hotspot_disconnect, target),
                    action,
                    { confirm = false },
                    {
                        confirm = false
                        model.setHotspot(!active)
                    },
                )
        }
    }
    SettingsLink(stringResource(R.string.label_network_details), model::networkDetails)
    SettingsLink(
        stringResource(R.string.label_change_wifi_network),
        { navigate("setup/change") },
        detail = stringResource(R.string.bar_wifi_change, target),
    )
    if (model.status.isNotEmpty())
        SettingsLink(stringResource(R.string.shortcut_devices), { navigate("welcome") })
}
