/**
 * Renders the Wi-Fi wizard for new devices and network changes on paired devices, including
 * offline model help with its optional Lumo TV project link, joining setup Wi-Fi, choosing home Wi-Fi, and finishing on home Wi-Fi. Runs on the
 * main thread without I/O. [SetupModel] owns the held setup network, sessions and verification. The
 * wizard holds password drafts only in memory. While [SetupStep.RECONNECT] is visible the screen
 * keeps [SetupModel.checkHomeWifi] running, and stops it when hidden or closed.
 */
package app.lumoremote

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

/** Shows "Step n of m" above the hotspot flow so the user knows how far along they are. */
@Composable
internal fun SetupProgress(step: SetupStep, tvWifi: Boolean) {
    if (!tvWifi && step == SetupStep.PIN) return
    val steps =
        if (tvWifi)
            listOf(SetupStep.TV_HOTSPOT, SetupStep.PIN, SetupStep.NETWORK, SetupStep.RECONNECT)
        else listOf(SetupStep.BAR_HOTSPOT, SetupStep.NETWORK, SetupStep.RECONNECT)
    val index = steps.indexOf(step)
    if (index >= 0) SettingsNote(stringResource(R.string.setup_progress, index + 1, steps.size))
}

/** Supports Android's picker, Wi-Fi settings and a phone already on the TV's setup network. */
@Composable
internal fun SetupJoinDeviceWifi(model: SetupModel, enabled: Boolean, openLumoTv: () -> Unit) {
    val name = model.deviceName
    val tv = model.tvWifi
    var manual by rememberSaveable { mutableStateOf(false) }
    var help by rememberSaveable { mutableStateOf(false) }
    if (tv) {
        Text(stringResource(R.string.tv_already_set_up))
        Text(stringResource(R.string.tv_language_help))
        SettingsNote(stringResource(R.string.tv_setup_prompts))
        SettingsNote(stringResource(R.string.tv_network_chooser))
    } else {
        Text(stringResource(R.string.enable_soundbar_now))
        SettingsNote(stringResource(R.string.bar_network_chooser))
    }
    SettingsNote(stringResource(R.string.network_without_internet))
    if (model.connection.waiting) {
        StatusMessage(stringResource(R.string.waiting_network, name))
        SetupButton(stringResource(R.string.label_stop_waiting), true, model.connection::close)
    } else SetupButton(stringResource(R.string.connect_to_device, name), enabled) {
        model.connectSetupWifi()
    }
    if (tv) {
        SettingsLink(
            stringResource(R.string.label_show_pin_on_tv),
            model::requestSetupPin,
            detail = stringResource(R.string.tv_already_connected),
            enabled = enabled && model.canRequestSetupPin,
        )
    }
    if (model.connection.waiting) return
    if (tv) TvModelHelp(openLumoTv)
    TextButton(onClick = { help = !help }) {
        Text(
            if (help) stringResource(R.string.label_hide_setup_help)
            else stringResource(R.string.missing_setup_device, name)
        )
    }
    if (help) {
        SettingsNote(stringResource(if (tv) R.string.tv_hotspot_help else R.string.bar_hotspot_help))
        SettingsNote(stringResource(R.string.wired_setup_help, name))
    }
    if (!manual) {
        SetupButton(stringResource(R.string.label_manual_wifi), enabled) { manual = true }
        return
    }
    Text(
        if (tv) stringResource(R.string.manual_tv_hotspot_hint)
        else stringResource(R.string.manual_bar_hotspot_hint)
    )
    SetupButton(stringResource(R.string.label_open_wifi_settings), enabled) {
        model.connectSetupWifi(manual = true)
    }
    if (!tv) SetupButton(stringResource(R.string.label_im_on_the_soundbars_wifi), enabled) {
        model.openBar("", true)
    }
}

/** Before Wi-Fi there is no identified TV. Choosing a guide only changes the text on this screen. */
@Composable
private fun TvModelHelp(openLumoTv: () -> Unit) {
    var guide by rememberSaveable { mutableStateOf<TvSetupGuide?>(null) }
    val other = stringResource(R.string.tv_other_model)
    RemoteMenu<TvSetupGuide?>(
        options = TvSetupGuide.entries + null,
        selected = guide,
        choose = { guide = it },
        label = { it?.number ?: other },
    ) { open ->
        TextButton(onClick = open) {
            Text(stringResource(if (guide == null) R.string.tv_help_by_model else R.string.tv_change_guide))
        }
    }
    guide?.let { TvSetupNote(it, openLumoTv) }
}

/**
 * Shows a model's setup note. With [openLumoTv], a TV whose stock firmware turns off Bluetooth
 * pairing also shows that option disabled and a link to the Lumo TV project, opened on request.
 */
@Composable
internal fun TvSetupNote(guide: TvSetupGuide, openLumoTv: (() -> Unit)? = null) {
    if (openLumoTv != null) SetupButton(stringResource(R.string.label_bluetooth_pairing), false) {}
    SettingsNote(stringResource(guide.note, guide.number, guide.testedFirmware))
    if (openLumoTv != null)
        TextButton(onClick = openLumoTv) { Text(stringResource(R.string.label_lumo_tv_project)) }
}

@Composable
internal fun SetupChooseHomeWifi(model: SetupModel, enabled: Boolean) {
    val current = model.homeNetwork
    if (model.changingTvWifi) SettingsNote(stringResource(R.string.tv_wifi_change))
    Text(stringResource(R.string.select_home_network, model.deviceName))
    Column(Modifier.fillMaxWidth().selectableGroup()) {
        for (network in model.networks) {
            val checked = current == network
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(
                    checked,
                    enabled,
                    Role.RadioButton,
                ) {
                    model.selectNetwork(network)
                },
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = checked, onClick = null, enabled = enabled)
                Column {
                    Text(network.name)
                    SettingsNote(
                        when (network.security) {
                            WifiSecurity.SECURED -> stringResource(R.string.label_password_required)
                            WifiSecurity.OPEN -> stringResource(R.string.label_open_network)
                            WifiSecurity.UNKNOWN -> stringResource(R.string.label_security_unknown)
                            WifiSecurity.CONFLICT -> stringResource(R.string.duplicate_wifi_warning)
                        }
                    )
                }
            }
        }
    }
    if (model.networks.isEmpty() && !model.busy && model.status.isEmpty())
        Text(stringResource(R.string.label_no_networks_found))
    if (current != null && current.security != WifiSecurity.CONFLICT)
        key(current) {
            val password = model.wifiPassword
            val focus = remember { FocusRequester() }
            if (current.security != WifiSecurity.OPEN) {
                Text(stringResource(R.string.password_for_network, current.name))
                OutlinedSecureTextField(
                    password,
                    modifier =
                        Modifier.fillMaxWidth().maskCredential(password).focusRequester(focus),
                    enabled = enabled,
                    label = { Text(stringResource(R.string.label_wifi_password)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    textObfuscationMode = TextObfuscationMode.Hidden,
                )
                if (current.security == WifiSecurity.UNKNOWN)
                    SettingsNote(stringResource(R.string.open_network_help))
                if (model.passwordRetry) {
                    StatusMessage(stringResource(R.string.password_retry))
                    LaunchedEffect(enabled) { if (enabled) focus.requestFocus() }
                }
            }
            var confirm by remember(current) { mutableStateOf(false) }
            SetupButton(
                stringResource(R.string.label_join_network),
                enabled && (current.security != WifiSecurity.SECURED || password.text.isNotEmpty()),
            ) {
                if (model.changingTvWifi) confirm = true else model.join()
            }
            if (confirm)
                ConfirmAction(
                    stringResource(R.string.confirm_tv_network, current.name),
                    stringResource(R.string.tv_wifi_disconnect),
                    stringResource(R.string.label_join_network),
                    { confirm = false },
                    {
                        confirm = false
                        model.join()
                    },
                )
        }
    SetupButton(stringResource(R.string.label_scan_again), enabled, model::scan)
    if (model.status.isNotEmpty() && !model.changingTvWifi)
        TextButton(onClick = model::back, enabled = enabled) {
            Text(stringResource(R.string.wifi_reconnect, model.deviceName))
        }
}

@Composable
internal fun SetupFinishOnHomeWifi(
    model: SetupModel,
    visible: Boolean,
    enabled: Boolean,
    wifi: () -> Unit,
) {
    val device = model.deviceName
    val switchBack =
        !model.releasedWifi && (model.tv?.hotspot == true || model.bar?.hotspot == true)
    var manual by rememberSaveable { mutableStateOf(false) }
    DisposableEffect(visible, manual) {
        if (visible && !manual) model.checkHomeWifi()
        onDispose(model::stopHomeWifiChecks)
    }
    Text(stringResource(R.string.joining_network, device, model.joined))
    if (switchBack || model.changingTvWifi) {
        SettingsNote(
            if (model.changingTvWifi) stringResource(R.string.tv_wifi_switch_phone, model.joined)
            else stringResource(R.string.return_home_network)
        )
        SetupButton(stringResource(R.string.label_open_wifi_settings), true, wifi)
    } else if (model.releasedWifi) SettingsNote(stringResource(R.string.automatic_return))
    if (model.homeStopped) StatusMessage(stringResource(R.string.reconnect_expired, device))
    else if (!manual) SettingsNote(stringResource(R.string.reconnect_timer))
    if (model.tvWifi) SettingsNote(stringResource(R.string.reconnect_tv_help))
    SetupButton(stringResource(R.string.label_check_again), enabled) { model.finishOnHomeWifi() }
    ManualAddress(model, enabled, stringResource(R.string.label_check_address)) { manual = true }
    if (manual || model.homeStopped) StatusMessage(model.status)
    if (enabled && !manual && model.status.isNotEmpty()) SettingsNote(model.status)
}
