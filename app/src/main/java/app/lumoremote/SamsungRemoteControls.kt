/**
 * Lays out Samsung controls in one or two columns on the UI thread. The shared navigation disc
 * keeps its full hit targets and D-pad directions. This remote has no volume meter, picture mode
 * or sleep timer. The power button can open the wake address form or ask which power action to send.
 * The model sends commands and reports errors. No I/O or persistence.
 */
package app.lumoremote

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

private val sideKey = 48.dp

/** Five playback buttons need more room than the four on the SmartCast remote. */
internal class SamsungPadLayout(width: Dp, layout: HandsetLayout, density: Density) {
    private val room = layout.padHeight?.takeIf {
        with(density) {
            width.roundToPx() - layout.navigationWidth.roundToPx() - layout.columnGap.roundToPx() >=
                sideKey.roundToPx() * 5
        }
    }
    val split = room != null
    // With the system bars visible, a short screen can lose space for the three volume buttons.
    // Put channels under Source in that case and give their row back to the navigation column.
    val channelsUnderSource = layout.channels && room != null && room < sideKey * 3
    private val height =
        if (!channelsUnderSource) room
        else with(density) { (checkNotNull(room).roundToPx() + sideKey.roundToPx() + layout.gap.roundToPx()).toDp() }
    val pad = NavigationPadLayout(if (split) layout.navigationWidth else width, height, density, hasAux = false)
    // Keep the disc's three targets and its rim intact on short screens. Reduce gaps before scrolling.
    val gap =
        if (height == null) layout.gap
        else (layout.gap - (pad.rowHeight - height).coerceAtLeast(0.dp)).coerceAtLeast(0.dp)
}

@Composable
internal fun SamsungRemoteControls(model: SamsungRemoteModel, layout: HandsetLayout, needsWakeSetup: Boolean) {
    val enabled = model.controlsEnabled
    val hold = { name: String -> WhileHeld(R.string.samsung_hold) { model.hold(name, it) } }
    val navigate = LocalRemoteNavigation.current
    val setupWake: (() -> Unit)? =
        if (needsWakeSetup) {
            {
                model.choosePower(null)
                navigate(RemoteAction.POWER.route)
            }
        } else null

    if (model.choosingPower) {
        val cancel = { model.choosePower(null) }
        AlertDialog(
            onDismissRequest = cancel,
            title = { Text(stringResource(R.string.samsung_choose_power)) },
            text = {
                Text(stringResource(R.string.samsung_power_unknown), Modifier.verticalScroll(rememberScrollState()))
            },
            confirmButton = {
                TextButton(onClick = setupWake ?: { model.choosePower(DevicePower.ON) }) {
                    val label = if (needsWakeSetup) R.string.samsung_setup_wake else R.string.label_try_power_on
                    Text(stringResource(label))
                }
                TextButton(onClick = { model.choosePower(DevicePower.OFF) }) {
                    Text(stringResource(R.string.label_turn_off))
                }
            },
            dismissButton = { TextButton(onClick = cancel) { Text(stringResource(R.string.label_cancel)) } },
        )
    }

    @Composable
    fun IconKey(label: Int, icon: Int, name: String) {
        RoundKey(stringResource(label), enabled, { model.key(name) }, sideKey, hold = hold(name)) {
            RemoteIcon(icon)
        }
    }

    @Composable
    fun SourceKeys() {
        SidesRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val controls =
                listOf(
                    "source" to R.string.samsung_source,
                    "tools" to R.string.samsung_tools,
                    "guide" to R.string.samsung_guide,
                )
            for ((name, label) in controls) {
                RemoteKey(stringResource(label), Modifier.weight(1f), enabled = enabled, hold = hold(name)) {
                    model.key(name)
                }
            }
            PowerKey(model.power, model.changingPower, checking = false, tv = true, model::togglePower, setupWake)
        }
    }

    @Composable
    fun Channels() {
        ChannelControls(model.target, model.message, enabled, dash = false, press = model::key, hold = hold)
    }

    @Composable
    fun Navigation(controls: SamsungPadLayout) {
        val pad = controls.pad
        SidesRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val menu = listOf("menu" to R.string.key_menu, "exit" to R.string.key_exit, "info" to R.string.key_info)
            for ((key, label) in menu) {
                RemoteKey(
                    stringResource(label),
                    Modifier.weight(1f),
                    enabled = enabled,
                    hold = hold(key),
                    largeLabel = true,
                ) {
                    model.key(key)
                }
            }
        }
        // Flipping the handset swaps the side columns. Left and right stay physical.
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            @Composable
            fun Volume() {
                IconKey(R.string.label_volume_up, R.drawable.remote_louder, "volume-up")
                IconKey(R.string.label_mute, R.drawable.remote_mute, "mute")
                IconKey(R.string.label_volume_down, R.drawable.remote_quieter, "volume-down")
            }

            @Composable
            fun ReturnKeys() {
                IconKey(R.string.label_back_on_tv, R.drawable.remote_back, "back")
                IconKey(R.string.label_tv_home, R.drawable.remote_home, "home")
            }

            if (pad.narrow) {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    DirectionDisc(pad.diameter, enabled, model::key, hold)
                    SidesRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        Volume()
                        ReturnKeys()
                    }
                }
            } else {
                SidesRow(
                    Modifier.fillMaxWidth().height(pad.rowHeight),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.fillMaxHeight(), verticalArrangement = Arrangement.SpaceBetween) { Volume() }
                    DirectionDisc(pad.diameter, enabled, model::key, hold)
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { ReturnKeys() }
                }
            }
        }
        if (layout.channels && !controls.channelsUnderSource) Channels()
    }

    @Composable
    fun PlaybackAndApps() {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            IconKey(R.string.label_rewind, R.drawable.remote_rewind, "seek-back")
            IconKey(R.string.label_play, R.drawable.remote_play, "play")
            IconKey(R.string.label_pause, R.drawable.remote_pause, "pause")
            IconKey(R.string.label_stop, R.drawable.remote_stop, "stop")
            IconKey(R.string.label_fast_forward, R.drawable.remote_forward, "seek-forward")
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        KeyboardRow(model.keyboard, enabled)
        SamsungPins(model, enabled)
    }

    val spacing = Arrangement.spacedBy(layout.gap)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val controls = SamsungPadLayout(maxWidth, layout, LocalDensity.current)
        if (controls.split) {
            SidesRow(horizontalArrangement = Arrangement.spacedBy(layout.columnGap)) {
                Column(Modifier.weight(1f), verticalArrangement = spacing) {
                    SourceKeys()
                    if (controls.channelsUnderSource) Channels()
                    PlaybackAndApps()
                }
                Column(
                    Modifier.width(layout.navigationWidth),
                    verticalArrangement = Arrangement.spacedBy(controls.gap),
                ) {
                    Navigation(controls)
                }
            }
        } else {
            Column(verticalArrangement = spacing) {
                SourceKeys()
                Navigation(controls)
                PlaybackAndApps()
            }
        }
    }
}

@Composable
private fun SamsungPins(model: SamsungRemoteModel, enabled: Boolean) {
    val columns = if (LocalDensity.current.fontScale > 1.3f) 1 else 2
    for (apps in model.pins.chunked(columns)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (app in apps) {
                val opening = model.launching == app.id
                val label = if (opening) stringResource(R.string.opening_app, app.name) else app.name
                RemoteKey(
                    label,
                    Modifier.weight(1f),
                    if (opening) label else stringResource(R.string.launch_on_tv, app.name),
                    enabled = enabled && model.launching == null,
                ) { model.open(app) }
            }
            if (apps.size < columns) Spacer(Modifier.weight(1f))
        }
    }
}
