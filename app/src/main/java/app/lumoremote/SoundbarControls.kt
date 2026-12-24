/**
 * Renders one soundbar’s handset and audio controls on the main thread. ViewModels run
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

@Composable
internal fun SoundbarControls(
    model: DeviceRemoteModel,
    navigate: (String) -> Unit,
) {
    val bar = model.bar
    val reachable = bar != null && !model.barOffline && !model.changingPower
    val enabled = reachable && model.power == DevicePower.ON
    val mute = bar?.controls?.get("mute")
    val muted = mute?.value.equals("On", true)
    val muteOptions = mute?.switchChoices()
    var showInputs by remember(model.target, enabled) { mutableStateOf(false) }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        SidesRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1f)) {
                InputDisplay(
                    bar?.inputLabel,
                    enabled && !bar?.inputs.isNullOrEmpty(),
                    RemoteAction.BAR_INPUTS,
                ) { showInputs = true }
            }
            PowerKey(model, tv = false)
        }
        if (showInputs && enabled)
            HandsetPicker(
                stringResource(R.string.label_soundbar_inputs),
                bar.inputs,
                bar.selected,
                maxWidth,
                false,
                { showInputs = false },
                { model.selectInput(it.id) },
                model::loadInputOptions,
                group = { it.id },
                label = { it.label },
            )
    }
    if (model.enteringStandby) SettingsNote(stringResource(R.string.bar_entering_standby))
    else if (model.barOffline) {
        StatusMessage(stringResource(R.string.bar_disconnected))
        TextButton(onClick = model::refresh) { Text(stringResource(R.string.label_retry)) }
    } else if (model.power == DevicePower.OFF) SettingsNote(stringResource(R.string.bar_standby))
    else if (model.power == DevicePower.UNKNOWN && !model.checkingPower && !model.changingPower)
        SettingsNote(stringResource(R.string.bar_unknown_power))
    else if (!enabled) SettingsNote(stringResource(R.string.bar_checking))
    if (reachable) {
        val volume = model.volumeDisplay
        Text(
            if (muted && volume.change == 0) stringResource(R.string.muted_volume, volume.number ?: "—")
            else volumeText(volume)
        )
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
            val press = {
                if (action == "mute") {
                    if (muteOptions != null)
                        model.changeSetting("audio", "mute", if (muted) muteOptions.first else muteOptions.second)
                } else model.key(action)
            }
            // A read-only level does not disable the volume keys. Some bars also wake on a volume key.
            val keyEnabled = if (action == "mute") enabled && muteOptions != null && mute.enabled
                else reachable && model.power != DevicePower.UNKNOWN
            val active = action == "mute" && muted
            ConsoleButton(
                press,
                Modifier.weight(1f).height(48.dp).shortTapOnly(),
                keyEnabled,
                label,
                fill = if (active) offFill else keyFill,
            ) {
                RemoteIcon(icon, if (active) Color.White else keyInk)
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
            val (offValue, onValue) = entry.switchChoices() ?: continue
            val on = entry.value.equals(onValue, true)
            val available = enabled && entry.enabled
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Row(
                    Modifier.weight(1f).heightIn(min = 48.dp).focusRing().toggleable(
                        on,
                        available,
                        Role.Switch,
                    ) {
                        model.changeSetting("audio", key, if (it) onValue else offValue)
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
    model.sleep.entry?.let { timer ->
        ChoiceButton(
            stringResource(R.string.label_sleep_timer),
            timer.choices,
            timer.value,
            enabled && timer.enabled,
            refresh = { model.openPicker(picture = false) },
        ) {
            model.changeSetting("system", "sleep_timer", it)
        }
    }
}
