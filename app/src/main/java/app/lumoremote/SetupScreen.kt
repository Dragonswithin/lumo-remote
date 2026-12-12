/**
 * Renders first-run setup and device management on the main thread: the paired-device list,
 * choosing a TV or soundbar on the home network, and TV PIN entry, which submits as soon as four
 * digits are typed. The steps that move a device onto home Wi-Fi live in `SetupWifiSteps.kt`. PINs
 * and Wi-Fi passwords live only in the open form. [SetupModel] manages sessions and reports
 * verification failures through its status.
 */
package app.lumoremote

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType

@Composable
internal fun SetupScreen(
    model: SetupModel,
    access: Boolean,
    visible: Boolean,
    ask: () -> Unit,
    wifi: () -> Unit,
    navigate: (String) -> Unit,
    exit: () -> Unit,
) {
    val step = model.step
    val tvWifi = step == SetupStep.TV_HOTSPOT || model.tv?.hotspot == true
    val deviceName = if (tvWifi) "TV" else "soundbar"
    val roster = model.roster
    val enabled = !model.busy && roster != null
    val back = {
        if (step != SetupStep.DEVICES) model.reset(SetupStep.DEVICES)
        else if (roster?.complete == true) navigate("settings") else exit()
    }
    BackHandler(onBack = back)
    val title =
        when (step) {
            SetupStep.DEVICES ->
                if (roster?.devices.isNullOrEmpty()) "Connect your first device"
                else "Paired devices"
            SetupStep.TV,
            SetupStep.PIN -> "Set up a TV"
            else -> "Set up a $deviceName"
        }
    NativeSettingsPage(
        title,
        roster?.devices?.any { it.id == roster.selected && it.kind == "tv" } == true,
        navigate,
        back = back,
        backLabel = if (step == SetupStep.DEVICES) "Settings" else "Devices",
        card = true,
        showBack = step != SetupStep.DEVICES || roster?.complete == true,
        showTabs = roster?.complete == true,
    ) {
        if (!access) {
            Text("Allow Nearby devices so your phone can find devices on your network.")
            SetupButton("Allow nearby devices", true, ask)
        }
        if (model.busy)
            Text(
                when (step) {
                    SetupStep.PIN ->
                        if (tvWifi) "Pairing with the TV…"
                        else "Pairing and checking privacy settings…"
                    SetupStep.BAR_HOTSPOT,
                    SetupStep.TV_HOTSPOT ->
                        "Waiting for the $deviceName to answer on its setup Wi-Fi…"
                    SetupStep.RECONNECT -> "Looking for the $deviceName on home Wi-Fi…"
                    SetupStep.TV -> if (model.found == null) "Searching for TVs…" else "Connecting…"
                    SetupStep.BAR ->
                        if (model.found == null) "Searching for soundbars…" else "Connecting…"
                    else -> "Working…"
                }
            )
        if (model.status.isNotEmpty()) Text(model.status)
        SetupProgress(step, tvWifi)
        key(step) {
            when (step) {
                SetupStep.DEVICES -> {
                    Text(
                        if (roster?.devices.isNullOrEmpty())
                            "Connect your phone to the same home network as your Vizio TV or soundbar. " +
                                "Turn the device on, then choose what to add."
                        else
                            "Swipe left or right on the remote to switch devices. " +
                                "Choose All devices to change power or volume together."
                    )
                    var removing by remember { mutableStateOf<RemoteDevice?>(null) }
                    for (row in roster?.devices.orEmpty()) {
                        HorizontalDivider()
                        Text(row.model)
                        Text((if (row.kind == "tv") "TV" else "Soundbar") + " · " + row.host)
                        row.privacy?.let { readings ->
                            Text(
                                "Privacy at setup · ${readings.values.count { it == "private" }} of " +
                                    "${readings.size} controls verified private."
                            )
                            for ((state, labels) in readings.entries.groupBy { it.value }) {
                                if (state != "private") {
                                    val names = labels.joinToString { it.key }
                                    Text(
                                        if (state == "unavailable")
                                            "Unavailable on this TV: $names."
                                        else "Review $names in Settings → Privacy."
                                    )
                                }
                            }
                        }
                        TextButton(onClick = { removing = row }, enabled = enabled) {
                            Text("Remove")
                        }
                    }
                    removing?.let { row ->
                        AlertDialog(
                            onDismissRequest = { removing = null },
                            title = { Text("Remove remote?") },
                            text = { Text("Remove ${row.model} at ${row.host} from this phone?") },
                            confirmButton = {
                                TextButton(
                                    onClick = {
                                        removing = null
                                        model.remove(row.id)
                                    }
                                ) {
                                    Text("Remove")
                                }
                            },
                            dismissButton = {
                                TextButton(onClick = { removing = null }) { Text("Cancel") }
                            },
                        )
                    }
                    SetupButton("Add a TV", enabled) { model.move(SetupStep.TV) }
                    SetupButton("Add a soundbar", enabled) { model.move(SetupStep.BAR) }
                    val count = roster?.devices?.size ?: 0
                    SetupButton(
                        when (count) {
                            0 -> "Set up later"
                            1 -> "Open remote"
                            else -> "Open remotes"
                        },
                        enabled,
                    ) {
                        model.finish { navigate("remote") }
                    }
                }
                SetupStep.TV,
                SetupStep.BAR -> {
                    val tv = step == SetupStep.TV
                    LaunchedEffect(access) { if (access) model.find() }
                    var address by rememberSaveable { mutableStateOf("") }
                    var showAddress by rememberSaveable { mutableStateOf(false) }
                    val devices = model.found
                    val name = if (tv) "TV" else "soundbar"
                    val paired = roster?.devices.orEmpty().map { it.host }.toSet()
                    if (!devices.isNullOrEmpty()) Text("Tap your $name.")
                    for (device in devices.orEmpty()) SettingsLink(
                        device.name,
                        {
                            if (tv) model.startTv(device.host)
                            else model.openBar(device.host, false)
                        },
                        detail = device.host + if (device.host in paired) " · Already added" else "",
                        enabled = enabled,
                    )
                    if (devices?.isEmpty() == true && access) {
                        Text("No ${name}s found on your network.")
                    }
                    SettingsLink(
                        if (tv) "New TV, or no remote?" else "New soundbar?",
                        { model.move(if (tv) SetupStep.TV_HOTSPOT else SetupStep.BAR_HOTSPOT) },
                        detail = "Lumo connects to the $name’s setup Wi-Fi and puts it on your home Wi-Fi.",
                        enabled = enabled,
                    )
                    SetupButton("Search again", enabled && access, model::find)
                    if (showAddress) {
                        SetupField(
                            if (tv) "TV IP address" else "Soundbar IP address",
                            address,
                            { address = it },
                            enabled,
                            KeyboardType.Decimal,
                        )
                        SetupButton(
                            if (tv) "Show PIN on TV" else "Connect by address",
                            enabled && access && address.isNotBlank(),
                        ) {
                            if (tv) model.startTv(address.trim())
                            else model.openBar(address.trim(), false)
                        }
                    } else {
                        SetupButton("Enter IP address", enabled && access) { showAddress = true }
                    }
                }
                SetupStep.PIN -> {
                    val code = remember(model.tv?.session) { TextFieldState() }
                    val pin = code.text.toString()
                    var showHelp by rememberSaveable { mutableStateOf(false) }
                    // Submit as soon as four digits are in; a wrong PIN clears the field for retry.
                    LaunchedEffect(pin, model.busy) {
                        if (!model.busy && SmartCastProtocol.isValidPin(pin)) {
                            code.clearText()
                            model.saveTv(pin)
                        }
                    }
                    Text("${model.tv?.model} · ${model.tv?.host}")
                    Text(
                        "Enter the four-digit PIN shown on the TV." +
                            if (tvWifi) ""
                            else
                                " For a new TV, setup turns off Viewing Data and Ad Replacement " +
                                    "and turns on Limit Ad Tracking where supported."
                    )
                    SecretField("TV pairing PIN", code, enabled, KeyboardType.NumberPassword)
                    if (!showHelp) {
                        SetupButton("No PIN on the TV?", enabled) { showHelp = true }
                    } else {
                        SettingsNote(
                            if (tvWifi)
                                "If the store demo is playing and your TV has a rear INPUT button, " +
                                    "hold it until the demo exits."
                            else "Keep the TV on and your phone on the same home network."
                        )
                        SettingsNote(
                            "$TV_LANGUAGE_SCREEN_HELP The TV can accept a PIN request while the " +
                                "language screen stays in front, so leave that screen first."
                        )
                        SetupButton("Request a new PIN", enabled, model::retryPin)
                        if (tvWifi)
                            SettingsNote(
                                "If the TV’s setup Wi-Fi disappears, connect the TV to your router with " +
                                    "Ethernet and choose another TV to find it on your home network."
                            )
                    }
                    SetupButton("Choose another TV", enabled) { model.reset(SetupStep.TV) }
                }
                SetupStep.BAR_HOTSPOT,
                SetupStep.TV_HOTSPOT -> SetupJoinDeviceWifi(model, tvWifi, access, enabled, wifi)
                SetupStep.DEVICE_DETAILS -> {
                    val bar = model.bar
                    val link = bar?.connection
                    Text(bar?.name.orEmpty())
                    Text(
                        listOfNotNull(link?.link, link?.ssid?.takeIf(String::isNotEmpty), bar?.host)
                            .joinToString(" · ")
                    )
                    SetupButton("Save soundbar remote", enabled) { model.finishOnHomeWifi() }
                    SetupButton("Move to another Wi-Fi network", enabled, model::scan)
                }
                SetupStep.NETWORK -> SetupChooseHomeWifi(model, deviceName, enabled)
                SetupStep.RECONNECT ->
                    SetupFinishOnHomeWifi(model, deviceName, tvWifi, visible, enabled, wifi)
            }
            if (step in listOf(SetupStep.NETWORK, SetupStep.RECONNECT))
                SetupButton("Start over", enabled) {
                    model.reset(if (tvWifi) SetupStep.TV else SetupStep.BAR)
                }
        }
    }
}

@Composable
internal fun SetupButton(label: String, enabled: Boolean, click: () -> Unit) {
    SettingsButton(label, click, Modifier.fillMaxWidth(), enabled)
}

@Composable
internal fun SetupField(
    label: String,
    value: String,
    change: (String) -> Unit,
    enabled: Boolean,
    type: KeyboardType,
) {
    OutlinedTextField(
        value,
        change,
        Modifier.fillMaxWidth(),
        enabled = enabled,
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = type),
    )
}

@Composable
internal fun SecretField(
    label: String,
    state: TextFieldState,
    enabled: Boolean,
    type: KeyboardType,
) {
    OutlinedSecureTextField(
        state,
        modifier = Modifier.fillMaxWidth(),
        enabled = enabled,
        label = { Text(label) },
        keyboardOptions = KeyboardOptions(keyboardType = type),
        textObfuscationMode = TextObfuscationMode.Hidden,
    )
}
