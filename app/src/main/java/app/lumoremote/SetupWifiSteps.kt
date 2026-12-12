/**
 * Renders the setup wizard steps that move a TV or soundbar from its setup Wi-Fi onto home Wi-Fi:
 * joining the device's setup Wi-Fi, choosing home Wi-Fi, and finishing on home Wi-Fi. Runs on the
 * main thread and performs no I/O; [SetupModel] owns the held setup network, sessions and
 * verification. Wi-Fi passwords live only in the open form. While [SetupStep.RECONNECT] is visible
 * the screen keeps [SetupModel.checkHomeWifi] running, and stops it when hidden or closed.
 */
package app.lumoremote

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.text.input.KeyboardType

internal const val TV_LANGUAGE_SCREEN_HELP =
    "If the TV is on the language screen and has rear INPUT and VOL + buttons, " +
        "hold both together for about 10 seconds. Release them when the screen changes."

/** Shows "Step n of m" above the hotspot flow so the user knows how far along they are. */
@Composable
internal fun SetupProgress(step: SetupStep, tvWifi: Boolean) {
    val steps =
        if (tvWifi) listOf(SetupStep.TV_HOTSPOT, SetupStep.PIN, SetupStep.NETWORK, SetupStep.RECONNECT)
        else listOf(SetupStep.BAR_HOTSPOT, SetupStep.NETWORK, SetupStep.RECONNECT)
    val index = steps.indexOf(step)
    if (index >= 0) SettingsNote("Step ${index + 1} of ${steps.size}")
}

/** Joins the device's setup Wi-Fi through Android's prompt, with Wi-Fi settings as a fallback. */
@Composable
internal fun SetupJoinDeviceWifi(
    model: SetupModel,
    tvWifi: Boolean,
    access: Boolean,
    enabled: Boolean,
    wifi: () -> Unit,
) {
    val name = if (tvWifi) "TV" else "soundbar"
    var manual by rememberSaveable { mutableStateOf(false) }
    Text(
        if (tvWifi)
            "1. Turn on the TV and wait for its setup screen. No remote is needed.\n" +
                "2. Tap Connect to TV, then choose the network that starts with VIZIO."
        else
            "1. Turn on the soundbar and put it in Wi-Fi setup mode.\n" +
                "2. Tap Connect to soundbar, then choose the network that starts with VIZIO."
    )
    if (model.joiningWifi) Text("Choose the $name’s network in the Android prompt…")
    SetupButton("Connect to $name", enabled && access && !model.joiningWifi, model::connectSetupWifi)
    if (tvWifi) SettingsNote(TV_LANGUAGE_SCREEN_HELP)
    if (!manual) {
        SetupButton("Use Wi-Fi settings instead", enabled) { manual = true }
        return
    }
    Text(
        "Join the $name’s network in Wi-Fi settings. If Android reports no internet, choose to stay " +
            "connected. " +
            if (tvWifi) "Lumo asks the TV for a PIN as soon as the phone joins."
            else "Then return here and tap I’m on the soundbar’s Wi-Fi."
    )
    SetupButton("Open Wi-Fi settings", enabled && (!tvWifi || access)) {
        if (tvWifi) model.chooseTvWifi(wifi) else wifi()
    }
    SetupButton(
        if (tvWifi) "Show PIN on TV" else "I’m on the soundbar’s Wi-Fi",
        enabled && access,
    ) {
        if (tvWifi) model.startHotspotTv() else model.openBar("", true)
    }
}

/** Picks the home network the device should join and sends its password to the device. */
@Composable
internal fun SetupChooseHomeWifi(model: SetupModel, deviceName: String, enabled: Boolean) {
    var ssid by remember { mutableStateOf("") }
    val password = remember { TextFieldState() }
    Text("Choose your home Wi-Fi for the $deviceName.")
    for (name in model.networks) SettingsButton(
        name,
        {
            ssid = name
            password.clearText()
        },
        enabled = enabled,
        active = name == ssid,
    )
    if (model.networks.isEmpty() && !model.busy) Text("No networks found.")
    if (ssid.isNotEmpty()) {
        SecretField("Wi-Fi password", password, enabled, KeyboardType.Password)
        SettingsNote("Leave blank for an open network.")
        SetupButton("Join network", enabled) {
            model.join(ssid, password.text.toString())
            password.clearText()
        }
    }
    SetupButton("Scan again", enabled, model::scan)
}

/**
 * Waits for the phone and the device to meet on home Wi-Fi, then saves the device. Checks run
 * automatically while the screen is visible; the user can also check at once or give an address.
 */
@Composable
internal fun SetupFinishOnHomeWifi(
    model: SetupModel,
    deviceName: String,
    tvWifi: Boolean,
    visible: Boolean,
    enabled: Boolean,
    wifi: () -> Unit,
) {
    var address by rememberSaveable { mutableStateOf("") }
    var showAddress by rememberSaveable { mutableStateOf(false) }
    val home = model.joined
    val typed by rememberUpdatedState(address)
    DisposableEffect(visible) {
        // Automatic checks use an address only once it is complete, so typing never shows an error.
        if (visible) model.checkHomeWifi { typed.trim().takeIf(::isCompleteIpv4).orEmpty() }
        onDispose(model::stopHomeWifiChecks)
    }
    // Only a phone the user moved onto setup Wi-Fi in Android settings must be moved back by hand.
    val switchBack = !model.releasedWifi && (model.tv?.hotspot == true || model.bar?.hotspot == true)
    Text(
        "The $deviceName is joining “$home”. " +
            when {
                switchBack -> "Switch your phone back to “$home” in Wi-Fi settings and return here. "
                model.releasedWifi -> "Your phone is returning to “$home” by itself. "
                else -> ""
            } +
            "Lumo finishes setup as soon as it finds the $deviceName."
    )
    if (tvWifi)
        SettingsNote("If SmartCast is updating and the TV is unavailable, setup continues after the update.")
    if (switchBack) SetupButton("Open Wi-Fi settings", enabled, wifi)
    SetupButton("Check now", enabled) { model.finishOnHomeWifi(address.trim()) }
    if (showAddress)
        SetupField(
            "LAN IP address (optional)",
            address,
            { address = it },
            true, // Stays editable while automatic checks run, or typing would lose focus.
            KeyboardType.Decimal,
        )
    else SetupButton("Enter the $deviceName’s IP address", enabled) { showAddress = true }
}

private fun isCompleteIpv4(text: String) =
    text.split('.').let { parts -> parts.size == 4 && parts.all { it.toIntOrNull() in 0..255 } }
