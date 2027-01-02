/**
 * Presents discovery, per-TV setup notes, LAN access, PIN entry and a Samsung TV's Allow step on
 * the main thread. It leads to [CodeSetup] where the phone can scan a Lumo TV's code. The host
 * opens the Lumo TV project page only when the user taps the link in a model's setup note.
 * Search results appear above setup Wi-Fi as they arrive, and a new row ignores taps for a moment
 * so it cannot take one meant for the button it pushed down. Only non-secret UI choices survive
 * recreation. Each new PIN defaults to pairing alone. The ViewModel verifies inputs and owns pairing.
 */
package app.lumoremote

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType

@Composable
internal fun SetupScreen(
    model: SetupModel,
    access: Boolean,
    settingsRequired: Boolean,
    visible: Boolean,
    ask: () -> Unit,
    wifi: () -> Unit,
    navigate: (String) -> Unit,
    exit: () -> Unit,
    code: CodeSetupModel,
    openLumoTv: () -> Unit,
) {
    val step = model.step
    val roster = model.roster
    val enabled = !model.busy && roster != null
    val device = model.deviceName
    var cancel by rememberSaveable(step) { mutableStateOf(false) }
    val back: () -> Unit = {
        when {
            step == SetupStep.DEVICES ->
                if (roster?.complete == true) navigate("settings") else exit()
            model.confirmExit -> cancel = true
            model.busy && step != SetupStep.TV_HOTSPOT && step != SetupStep.BAR_HOTSPOT -> Unit
            else -> model.back()
        }
    }
    BackHandler(onBack = back)
    LaunchedEffect(model.destination) { model.destination?.let(navigate) }
    LaunchedEffect(model.connection.openSettings, visible) {
        if (model.connection.openSettings && visible) {
            model.connection.openedSettings()
            wifi()
        }
    }
    if (cancel) {
        val handoff = step == SetupStep.RECONNECT || model.connection.handoff
        ConfirmAction(
            stringResource(R.string.confirm_cancel_setup),
            if (handoff) stringResource(R.string.setup_cancel_after_handoff, device)
            else stringResource(R.string.setup_cancel_before_handoff, device),
            stringResource(R.string.cancel_setup),
            { cancel = false },
            {
                cancel = false
                model.back()
            },
            dismissText = stringResource(R.string.label_keep_setting_up),
        )
    }
    val active = roster?.devices?.find { it.id == roster.selected }
    val title =
        when (step) {
            SetupStep.DEVICES ->
                if (roster?.devices.isNullOrEmpty()) stringResource(R.string.app_name)
                else stringResource(R.string.shortcut_devices)
            SetupStep.CONNECTED ->
                if (active?.kind == "tv") stringResource(R.string.label_tv_connected)
                else stringResource(R.string.label_soundbar_connected)
            SetupStep.NETWORK, SetupStep.RECONNECT ->
                if (model.changingTvWifi) stringResource(R.string.label_change_wifi_network)
                else stringResource(R.string.setup_title, device)
            else -> stringResource(R.string.setup_title, device)
        }
    key(step) {
        NativeSettingsPage(
            title,
            back = if (step != SetupStep.DEVICES || roster?.complete == true) back else null,
            backLabel =
                if (step == SetupStep.DEVICES) stringResource(R.string.label_settings)
                else stringResource(R.string.back),
            card = true,
        ) {
            if (step == SetupStep.DEVICES || step == SetupStep.CONNECTED) {
                StatusMessage(model.status)
                SavedRemotes(model, roster, active, enabled, access)
                return@NativeSettingsPage
            }
            if (!access) {
                NearbyAccess(device, settingsRequired, ask)
                TextButton(onClick = back) { Text(stringResource(R.string.label_back_to_devices)) }
                FeedbackLink()
                return@NativeSettingsPage
            }
            if (model.changingTvWifi && roster != null && active != null)
                SettingsNote(roster.label(active))
            else SetupProgress(step, model.tvWifi)
            if (model.busy && step != SetupStep.RECONNECT)
                StatusMessage(
                    when (step) {
                        SetupStep.PIN ->
                            if (model.pinExpired) stringResource(R.string.label_requesting_a_pin)
                            else stringResource(R.string.label_pairing_with_the_tv)
                        SetupStep.ALLOW -> stringResource(R.string.samsung_waiting)
                        SetupStep.TV_HOTSPOT -> stringResource(R.string.label_requesting_a_pin)
                        SetupStep.BAR_HOTSPOT -> stringResource(R.string.waiting_device, device)
                        SetupStep.NETWORK ->
                            if (model.connection.handoff)
                                stringResource(R.string.label_sending_wifi)
                            else stringResource(R.string.label_looking_for_wifi)
                        else -> stringResource(R.string.connecting_device, device)
                    }
                )
            if (step != SetupStep.RECONNECT) StatusMessage(model.status)
            when (step) {
                SetupStep.TV,
                SetupStep.BAR -> ChooseDevice(model, enabled, visible, openLumoTv)
                SetupStep.PIN -> PinForm(model, enabled)
                SetupStep.ALLOW -> AllowOnTv(model, enabled)
                SetupStep.CODE -> if (LocalContext.current.canScanCode()) CodeSetup(code, model::saved)
                SetupStep.BAR_HOTSPOT,
                SetupStep.TV_HOTSPOT -> SetupJoinDeviceWifi(model, enabled, openLumoTv)
                SetupStep.DEVICE_DETAILS -> {
                    val bar = model.bar
                    val link = bar?.connection
                    Text(bar?.name.orEmpty())
                    Text(
                        listOfNotNull(link?.link, link?.ssid?.takeIf(String::isNotEmpty), bar?.host)
                            .joinToString(" · ")
                    )
                    SetupButton(stringResource(R.string.label_save_soundbar_remote), enabled) {
                        model.finishOnHomeWifi()
                    }
                    SetupButton(stringResource(R.string.label_change_network), enabled, model::scan)
                }
                SetupStep.NETWORK -> SetupChooseHomeWifi(model, enabled)
                SetupStep.RECONNECT -> SetupFinishOnHomeWifi(model, visible, enabled, wifi)
                else -> Unit
            }
            if (!model.busy && (step == SetupStep.TV || step == SetupStep.PIN && model.status.isNotBlank()))
                FeedbackLink()
        }
    }
}

@Composable
internal fun NearbyAccess(device: String, settingsRequired: Boolean, ask: () -> Unit) {
    Text(stringResource(R.string.nearby_access_explanation, device))
    if (settingsRequired) SettingsNote(stringResource(R.string.open_settings_explanation))
    SetupButton(
        if (settingsRequired) stringResource(R.string.label_open_app_settings)
        else stringResource(R.string.label_allow_nearby_devices),
        true,
        ask,
    )
}

@Composable
private fun SetupWifiLink(model: SetupModel, enabled: Boolean) {
    val tv = model.step == SetupStep.TV
    SettingsLink(
        stringResource(R.string.device_hotspot, model.deviceName),
        { model.move(if (tv) SetupStep.TV_HOTSPOT else SetupStep.BAR_HOTSPOT) },
        detail = stringResource(if (tv) R.string.tv_hotspot_detail else R.string.bar_hotspot_detail),
        enabled = enabled,
    )
}

/** A row that just appeared may sit where another button was when the finger came down. */
private const val NEW_ROW_MS = 500L

@Composable
private fun SearchStatus(model: SetupModel, tv: Boolean) {
    if (model.searching) {
        StatusMessage(stringResource(if (tv) R.string.searching_tvs else R.string.searching_soundbars))
        LinearProgressIndicator(Modifier.fillMaxWidth())
    } else if (model.searched)
        StatusMessage(
            stringResource(
                when {
                    !model.found.isNullOrEmpty() -> R.string.search_finished
                    tv -> R.string.no_tvs
                    else -> R.string.no_soundbars
                }
            )
        )
}

@Composable
private fun ChooseDevice(model: SetupModel, enabled: Boolean, visible: Boolean, openLumoTv: () -> Unit) {
    val tv = model.step == SetupStep.TV
    DisposableEffect(visible, tv) {
        if (visible && !model.searched && !model.searching) model.find()
        onDispose(model::stopSearch)
    }
    SearchStatus(model, tv)
    if (tv) SettingsNote(stringResource(R.string.tv_pairing_id))
    for (found in model.found.orEmpty()) key(found.host, found.maker) {
        val shownAt = remember { SystemClock.uptimeMillis() }
        fun tap(action: () -> Unit) {
            if (SystemClock.uptimeMillis() - shownAt >= NEW_ROW_MS) action()
        }
        if (found.pairedId != null) {
            SettingsLink(
                found.name,
                { tap { model.finish(found.pairedId) } },
                detail = stringResource(R.string.saved_address, found.host),
                enabled = enabled,
            )
            TextButton(onClick = { tap { model.connectAddress(found.host, found) } }, enabled = enabled) {
                Text(stringResource(R.string.label_pair_again))
            }
        } else {
            SettingsLink(
                found.name,
                { tap { model.connectAddress(found.host, found) } },
                detail =
                    if (tv && found.maker == DeviceMaker.VIZIO)
                        stringResource(
                            R.string.label_with_detail,
                            found.host,
                            stringResource(R.string.label_show_pin_on_tv),
                        )
                    else found.host,
                enabled = enabled,
            )
            if (tv) found.guide?.let { TvSetupNote(it, openLumoTv) }
        }
    }
    if (!model.searching)
        SetupButton(stringResource(R.string.label_search_again), enabled, model::find)
    if (tv && LocalContext.current.canScanCode())
        SettingsLink(
            stringResource(R.string.code_scan),
            { model.move(SetupStep.CODE) },
            detail = stringResource(R.string.code_scan_detail),
            enabled = enabled,
        )
    SetupWifiLink(model, enabled)
    ManualAddress(model, enabled, stringResource(R.string.label_connect_by_address))
}

@Composable
internal fun ManualAddress(
    model: SetupModel,
    enabled: Boolean,
    action: String,
    onEdit: () -> Unit = {},
) {
    var address by rememberSaveable { mutableStateOf("") }
    var editing by rememberSaveable { mutableStateOf(false) }
    if (!editing) {
        TextButton(
            onClick = {
                editing = true
                onEdit()
            },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(stringResource(R.string.label_enter_ip_address))
        }
        return
    }
    val focus = LocalFocusManager.current
    val submit = {
        if (enabled) {
            model.connectAddress(address)
            if (model.addressError.isEmpty()) focus.clearFocus()
        }
    }
    OutlinedTextField(
        address,
        {
            address = it
            model.clearAddressError()
        },
        Modifier.fillMaxWidth(),
        label = {
            Text(
                if (model.isTv) stringResource(R.string.label_tv_ip_address)
                else stringResource(R.string.label_soundbar_ip_address)
            )
        },
        singleLine = true,
        keyboardOptions =
            KeyboardOptions(keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { submit() }),
        isError = model.addressError.isNotBlank(),
        supportingText =
            if (model.addressError.isBlank()) null
            else {
                { StatusMessage(model.addressError) }
            },
    )
    SetupButton(action, enabled && address.isNotBlank(), submit)
}

/** A Samsung TV has no PIN. Its owner answers a prompt on the TV with the TV's own remote. */
@Composable
private fun AllowOnTv(model: SetupModel, enabled: Boolean) {
    Text(stringResource(R.string.samsung_allow_prompt, model.tv?.model.orEmpty()))
    SettingsNote(stringResource(R.string.samsung_allow_help))
    if (!model.busy) SetupButton(stringResource(R.string.try_again), enabled, model::retryAllow)
}

@Composable
private fun PinForm(model: SetupModel, enabled: Boolean) {
    val code = remember(model.tv?.session) { TextFieldState() }
    val offerDefaults = model.tv?.offerDefaults == true
    val adjust = model.adjustSettings
    val pin = code.text.toString()
    val focus = remember { FocusRequester() }
    val expired = model.pinExpired
    val accepted = model.accepted
    LaunchedEffect(pin, enabled, expired, accepted) {
        if (expired || accepted) code.clearText()
        else if (enabled && pin.length == 4) {
            code.clearText()
            model.saveTv(pin)
        }
    }
    LaunchedEffect(model.tv?.session, enabled, accepted) {
        // Keep the choice visible before the keyboard takes up the screen on a new pairing.
        if (!offerDefaults && enabled && !expired && !accepted) focus.requestFocus()
    }
    Text(
        stringResource(
            R.string.label_with_detail,
            model.tv?.model.orEmpty(),
            model.tv?.host.orEmpty(),
        )
    )
    if (accepted && !expired) {
        SettingsNote(stringResource(R.string.pin_accepted_retry))
        SetupButton(stringResource(R.string.retry_pairing_save), enabled) { model.saveTv("") }
        return
    }
    if (offerDefaults && !expired) {
        val pairOnly = stringResource(R.string.setup_pair_only)
        val change = stringResource(R.string.setup_pair_adjust)
        SettingsChoices(listOf(pairOnly, change), if (adjust) change else pairOnly, enabled) {
            model.chooseAdjustment(it == change)
        }
        SettingsNote(stringResource(if (adjust) R.string.tv_private_setup_detail else R.string.tv_pair_only_detail))
    }
    if (!model.busy) {
        if (!expired) Text(stringResource(R.string.pin_prompt))
        else if (model.status.isBlank()) StatusMessage(stringResource(R.string.pin_expired))
    }
    OutlinedSecureTextField(
        code,
        modifier = Modifier.fillMaxWidth().maskCredential(code).focusRequester(focus),
        enabled = enabled && !expired,
        label = { Text(stringResource(R.string.label_tv_pairing_pin)) },
        inputTransformation =
            InputTransformation {
                if (length > 4 || asCharSequence().any { it !in '0'..'9' }) revertAllChanges()
            },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
        textObfuscationMode = TextObfuscationMode.Hidden,
    )
    SetupButton(stringResource(R.string.label_request_new_pin), enabled, model::retryPin)
    var help by rememberSaveable { mutableStateOf(false) }
    TextButton(onClick = { help = !help }) {
        Text(
            if (help) stringResource(R.string.label_hide_pin_help)
            else stringResource(R.string.label_no_pin_on_the_tv)
        )
    }
    model.tv?.guide?.let { TvSetupNote(it) }
    if (help) {
        if (model.tvWifi) SettingsNote(stringResource(R.string.tv_already_set_up))
        SettingsNote(stringResource(R.string.tv_language_help))
        SettingsNote(stringResource(R.string.store_demo_help))
        SettingsNote(stringResource(R.string.tv_pin_retry))
        if (model.tvWifi) SettingsNote(stringResource(R.string.hotspot_expired))
    }
}

@Composable
internal fun SetupButton(label: String, enabled: Boolean, click: () -> Unit) {
    SettingsButton(label, click, Modifier.fillMaxWidth(), enabled)
}
