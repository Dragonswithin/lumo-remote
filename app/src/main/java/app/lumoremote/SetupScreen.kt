/**
 * Renders first-run setup and device management on the main thread. PINs and Wi-Fi passwords live
 * only in the open form. The ViewModel manages sessions and displays verification failures.
 */
package app.lumoremote

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType

@Composable
internal fun SetupScreen(
    model: SetupModel,
    access: Boolean,
    ask: () -> Unit,
    wifi: () -> Unit,
    navigate: (String) -> Unit,
    exit: () -> Unit,
) {
    val step = model.step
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
            else -> "Set up a soundbar"
        }
    NativeSettingsPage(
        title,
        roster?.devices?.any { it.id == roster.selected && it.kind == "tv" } == true,
        navigate,
        back = back,
        showBack = step != SetupStep.DEVICES || roster?.complete == true,
        showTabs = roster?.complete == true,
    ) {
        if (!access) {
            Text("Allow Nearby devices so your phone can find devices on your network.")
            Button(onClick = ask) { Text("Allow nearby devices") }
        }
        if (model.busy)
            Text(
                when (step) {
                    SetupStep.PIN -> "Pairing and checking privacy settings…"
                    SetupStep.TV,
                    SetupStep.FIND_BAR -> "Connecting…"
                    else -> "Working…"
                }
            )
        if (model.status.isNotEmpty()) Text(model.status)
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
                    SetupButton("Add a TV", enabled) { model.find(true) }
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
                SetupStep.FIND_BAR -> {
                    val tv = step == SetupStep.TV
                    var address by remember { mutableStateOf("") }
                    Text(
                        if (tv)
                            "In the TV’s network setup, select your home Wi-Fi or connect by Ethernet. " +
                                "Keep your phone on home Wi-Fi."
                        else
                            "Power on the soundbar and connect it to your router by Ethernet or Wi-Fi."
                    )
                    for (device in model.found) SetupButton(
                        "${device.name} · ${device.host}",
                        enabled,
                    ) {
                        address = device.host
                    }
                    if (model.found.isEmpty() && enabled) Text("None found · enter its IP below")
                    SetupField(
                        if (tv) "TV IP address" else "Soundbar IP address",
                        address,
                        { address = it },
                        enabled,
                        KeyboardType.Decimal,
                    )
                    SetupButton(
                        if (tv) "Show PIN on TV" else "Connect by address",
                        enabled && address.isNotBlank(),
                    ) {
                        if (tv) model.startTv(address.trim())
                        else model.openBar(address.trim(), false)
                    }
                    SetupButton("Search again", enabled) { model.find(tv) }
                }
                SetupStep.PIN -> {
                    val code = remember { TextFieldState() }
                    Text("${model.tv?.model} · ${model.tv?.host}")
                    Text(
                        "Enter the four digits shown on this TV. " +
                            "For a new TV, setup turns off Viewing Data and Ad Replacement " +
                            "and turns on Limit Ad Tracking where supported."
                    )
                    SecretField("TV pairing PIN", code, enabled, KeyboardType.NumberPassword)
                    SetupButton(
                        "Save TV remote",
                        enabled && SmartCastProtocol.isValidPin(code.text.toString()),
                    ) {
                        model.saveTv(code.text.toString())
                        code.clearText()
                    }
                    SetupButton("Choose another TV", enabled) { model.reset(SetupStep.TV) }
                }
                SetupStep.BAR -> {
                    Text("Keep your phone on home Wi-Fi.")
                    SetupButton("On my home network", enabled) { model.find(false) }
                    SetupButton("New soundbar hotspot", enabled) { model.move(SetupStep.HOTSPOT) }
                }
                SetupStep.HOTSPOT -> {
                    Text(
                        "Put the soundbar in Wi-Fi setup mode. " +
                            "In Android Wi-Fi settings, join its open network and stay connected " +
                            "if Android reports no internet. Then return here."
                    )
                    SetupButton("Open Wi-Fi settings", enabled, wifi)
                    SetupButton("Connect to soundbar", enabled) { model.openBar("", true) }
                }
                SetupStep.BAR_DETAILS -> {
                    val verified = model.verified
                    val bar = model.bar
                    val link = verified?.connection ?: bar?.connection
                    Text(verified?.name ?: bar?.name.orEmpty())
                    Text(
                        listOfNotNull(
                                link?.link ?: "Setup hotspot",
                                link?.ssid?.takeIf(String::isNotEmpty),
                                verified?.host ?: bar?.host,
                            )
                            .joinToString(" · ")
                    )
                    if (bar?.hotspot == false || verified != null)
                        SetupButton("Save soundbar remote", enabled, model::saveBar)
                    if (verified == null) SetupButton("Join home Wi-Fi", enabled, model::scan)
                }
                SetupStep.NETWORK -> {
                    var ssid by remember { mutableStateOf("") }
                    val password = remember { TextFieldState() }
                    Text("Network visible to the soundbar")
                    for (name in model.networks) SetupButton(name, enabled) {
                        ssid = name
                        password.clearText()
                    }
                    Text(
                        ssid.ifEmpty {
                            if (model.networks.isEmpty()) "No networks found"
                            else "Choose your network"
                        }
                    )
                    SecretField("Wi-Fi password", password, enabled, KeyboardType.Password)
                    Text("Leave blank for an open network.")
                    SetupButton("Join network", enabled && ssid.isNotEmpty()) {
                        model.join(ssid, password.text.toString())
                        password.clearText()
                    }
                    SetupButton("Scan again", enabled, model::scan)
                }
                SetupStep.RECONNECT -> {
                    var address by remember { mutableStateOf("") }
                    Text(
                        "Allow a moment for the soundbar to join “${model.joined}”, " +
                            "reconnect your phone to your home Wi-Fi, then check its connection."
                    )
                    SetupField(
                        "LAN IP address (optional)",
                        address,
                        { address = it },
                        enabled,
                        KeyboardType.Decimal,
                    )
                    SetupButton("Open Wi-Fi settings", enabled, wifi)
                    SetupButton("Check connection", enabled) { model.verify(address.trim()) }
                }
            }
            if (
                step in
                    listOf(
                        SetupStep.HOTSPOT,
                        SetupStep.FIND_BAR,
                        SetupStep.BAR_DETAILS,
                        SetupStep.NETWORK,
                        SetupStep.RECONNECT,
                    )
            )
                SetupButton("Start over", enabled) { model.reset(SetupStep.BAR) }
        }
    }
}

@Composable
private fun SetupButton(label: String, enabled: Boolean, click: () -> Unit) {
    Button(onClick = click, enabled = enabled, modifier = Modifier.fillMaxWidth()) { Text(label) }
}

@Composable
private fun SetupField(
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
private fun SecretField(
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
