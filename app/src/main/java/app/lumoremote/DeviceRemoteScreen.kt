/**
 * Draws the selected device or group remote on the main thread. Navigation, gestures and input
 * drafts are transient. The ViewModel dispatches commands, verifies state and reports each failure.
 */
package app.lumoremote

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs

@Composable
internal fun DeviceRemoteScreen(
    roster: DeviceRoster,
    model: DeviceRemoteModel,
    shell: RemoteShellModel,
    navigate: (String) -> Unit,
    phone: (String) -> Unit,
) {
    val selected = roster.devices.find { it.id == roster.selected }
    val all = roster.selected == "all"
    val multiple = roster.devices.size > 1
    val ids = roster.devices.map { it.id } + if (multiple) listOf("all") else emptyList()
    fun cycle(delta: Int) {
        if (multiple && !shell.switching)
            shell.selectDevice(ids[Math.floorMod(ids.indexOf(roster.selected) + delta, ids.size)])
    }
    val swipe =
        Modifier.pointerInput(roster.selected, ids) {
            var dx = 0f
            var dy = 0f
            detectHorizontalDragGestures(
                onDragStart = {
                    dx = 0f
                    dy = 0f
                },
                onDragEnd = {
                    if (abs(dx) >= 52.dp.toPx() && abs(dx) > abs(dy) * 1.5f)
                        cycle(if (dx < 0) 1 else -1)
                },
            ) { event, travel ->
                dx += travel
                dy += event.position.y - event.previousPosition.y
                event.consume()
            }
        }
    val title = selected?.let { "${it.model} Remote" } ?: if (all) "All devices" else "Lumo Remote"
    PageFrame("remote", selected?.kind == "tv", true, navigate) {
        Column(
            Modifier.fillMaxSize()
                .then(swipe)
                .verticalScroll(rememberScrollState())
                .padding(14.dp, 10.dp)
        ) {
            val shape = RoundedCornerShape(28.dp)
            Column(
                Modifier.fillMaxWidth()
                    .clip(shape)
                    .background(Brush.linearGradient(listOf(Color(0xFF343B38), Color(0xFF232926))))
                    .border(
                        1.dp,
                        Brush.verticalGradient(listOf(Color(0xFF59605B), Color(0xFF171D19))),
                        shape,
                    )
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (multiple) {
                    val labels =
                        roster.devices.associate { row ->
                            row.id to
                                ((if (row.kind == "tv") "TV" else "Soundbar") +
                                    " · " +
                                    row.model +
                                    if (
                                        roster.devices.count {
                                            it.kind == row.kind && it.model == row.model
                                        } > 1
                                    )
                                        " · " + row.host
                                    else "")
                        } + ("all" to "All devices")
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        HeaderArrow("Previous remote", -90f, !shell.switching) { cycle(-1) }
                        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                            RemoteMenu(
                                ids,
                                roster.selected,
                                shell::selectDevice,
                                labels::getValue,
                            ) { open ->
                                Text(
                                    title,
                                    Modifier.clickable(
                                            enabled = !shell.switching,
                                            role = Role.Button,
                                            onClick = open,
                                        )
                                        .semantics { heading() }
                                        .padding(4.dp),
                                    color = Color(0xFFC9D3CB),
                                    fontSize = 14.sp,
                                    textAlign = TextAlign.Center,
                                )
                            }
                        }
                        HeaderArrow("Next remote", 90f, !shell.switching) { cycle(1) }
                    }
                } else
                    Text(
                        title,
                        Modifier.fillMaxWidth().semantics { heading() },
                        color = Color(0xFFC9D3CB),
                        fontSize = 14.sp,
                        textAlign = TextAlign.Center,
                    )
                if (shell.message.isNotEmpty()) Text(shell.message)
                if (model.message.isNotEmpty()) Text(model.message)
                when {
                    shell.switching -> Text("Switching remote…")
                    all -> {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            for ((id, label) in
                                listOf(
                                    "power-on" to "Power on all",
                                    "power-off" to "Power off all",
                                )) RemoteKey(
                                label,
                                enabled = !model.groupBusy,
                                modifier = Modifier.weight(1f),
                            ) {
                                model.group(id)
                            }
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceEvenly,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            RemoteKey(
                                "−",
                                description = "Volume down on all devices",
                                enabled = !model.groupBusy,
                            ) {
                                model.group("volume-down")
                            }
                            Text("Volume")
                            RemoteKey(
                                "+",
                                description = "Volume up on all devices",
                                enabled = !model.groupBusy,
                            ) {
                                model.group("volume-up")
                            }
                        }
                        for (device in roster.devices) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            Text(device.model, style = MaterialTheme.typography.titleMedium)
                            Text(device.host, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            model.deliveries
                                .find { it.id == device.id }
                                ?.let { Text(it.error ?: "Received") }
                        }
                        if (roster.devices.map { it.kind }.sorted() == listOf("soundbar", "tv")) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(roster.linkedVolume, shell::link)
                                Text("Maintain TV volume share")
                            }
                            if (roster.linkedVolume)
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    RemoteKey(
                                        "−",
                                        description = "Decrease TV volume share",
                                        enabled = model.speakers == "On" && model.share > 0,
                                    ) {
                                        model.changeShare(model.share - 10)
                                    }
                                    Text("TV volume share · ${model.share}%")
                                    RemoteKey(
                                        "+",
                                        description = "Increase TV volume share",
                                        enabled = model.speakers == "On" && model.share < 100,
                                    ) {
                                        model.changeShare(model.share + 10)
                                    }
                                }
                        }
                    }
                    selected == null ->
                        Button(onClick = { navigate("welcome") }) { Text("Set up a remote") }
                    model.target != selected.id -> Text("Loading remote…")
                    selected.kind == "tv" ->
                        TvRemoteControls(
                            model,
                            roster.devices.soundbarForTv(selected.id) != null,
                            shell.artworkVersion,
                            phone,
                            navigate,
                        )
                    else -> SoundbarControls(model, navigate)
                }
            }
        }
    }
}

@Composable
private fun HeaderArrow(description: String, rotation: Float, enabled: Boolean, click: () -> Unit) {
    Box(
        Modifier.size(48.dp, 32.dp)
            .clickable(enabled = enabled, role = Role.Button, onClick = click)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        RemoteIcon(R.drawable.remote_chevron, Color(0xFFADBAB1), 18.dp, rotation)
    }
}

@Composable
internal fun PowerKey(model: DeviceRemoteModel, device: String) {
    val label =
        when (model.power) {
            DevicePower.ON -> "Turn off"
            DevicePower.OFF -> "Turn on"
            DevicePower.UNKNOWN -> if (device == "TV") "Try power on" else "Check power"
        }
    val tint =
        when (model.power) {
            DevicePower.ON -> litInk
            DevicePower.OFF -> Color(0xFFFFA398)
            DevicePower.UNKNOWN -> Color(0xFFADBAB1)
        }
    RoundKey("$device power · $label", !model.changingPower, model::togglePower, 44.dp) {
        RemoteIcon(R.drawable.remote_power, tint)
    }
}

@Composable
internal fun SoundbarControls(
    model: DeviceRemoteModel,
    navigate: (String) -> Unit,
    settings: Boolean = false,
) {
    val bar = model.bar
    val enabled = bar != null && !model.barOffline
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f).padding(end = 10.dp)) {
            if (settings) Text("Soundbar", style = MaterialTheme.typography.titleMedium)
            else
                RemoteMenu(bar?.inputs.orEmpty(), bar?.input, model::selectInput) { open ->
                    InputDisplay(bar?.input, enabled && !bar?.inputs.isNullOrEmpty(), open)
                }
        }
        PowerKey(model, "Soundbar")
    }
    if (model.barOffline) {
        Text("Soundbar offline. Its controls return when it answers again.")
        TextButton(onClick = model::refresh) { Text("Retry") }
    }
    if (bar != null)
        Text(
            "Volume " +
                (bar.controls["volume"]?.value ?: "—") +
                if (bar.controls["mute"]?.value == "On") " · muted" else ""
        )
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for ((label, action, icon) in
            listOf(
                Triple("Vol −", "volume-down", R.drawable.remote_quieter),
                Triple("Mute", "mute", R.drawable.remote_mute),
                Triple("Vol +", "volume-up", R.drawable.remote_louder),
            )) {
            val muted = bar?.controls?.get("mute")?.value == "On"
            val press = {
                if (action == "mute")
                    model.changeSetting("audio", "mute", if (muted) "Off" else "On")
                else model.key(action)
            }
            if (settings)
                SettingsButton(
                    label,
                    press,
                    Modifier.weight(1f),
                    enabled,
                    action == "mute" && muted,
                )
            else
                ConsoleButton(
                    press,
                    Modifier.weight(1f).height(48.dp),
                    enabled,
                    label,
                    fill = if (action == "mute" && muted) litFill else keyFill,
                ) {
                    RemoteIcon(icon)
                }
        }
    }
    if (bar != null) {
        Row {
            for ((key, label) in
                listOf("trusurround" to "TruSurround", "truvolume" to "TruVolume")) {
                val entry = bar.controls[key] ?: continue
                val on = entry.value == "On"
                FilterChip(
                    selected = on,
                    enabled = enabled && entry.enabled,
                    onClick = { model.changeSetting("audio", key, if (on) "Off" else "On") },
                    label = { Text(label) },
                )
            }
        }
    }
    if (settings) {
        ChoiceButton(
            "Input",
            bar?.inputs.orEmpty(),
            bar?.input,
            enabled,
            select = model::selectInput,
        )
        SettingsLink("Soundbar tuning", { navigate("bar-tuning") })
    } else
        RemoteKey("Soundbar tuning", modifier = Modifier.fillMaxWidth()) { navigate("bar-tuning") }
    model.sleep?.let { timer ->
        ChoiceButton("Sleep timer", timer.choices, timer.value, enabled && timer.enabled) {
            model.changeSetting("system", "sleep_timer", it)
        }
    }
}
