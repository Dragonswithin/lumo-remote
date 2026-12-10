/**
 * Draws the selected device or group remote on the main thread. Navigation, gestures and input
 * drafts are transient. The ViewModel dispatches commands, verifies state and reports each failure.
 */
package app.lumoremote

import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong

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
    NativeSettingsPage(
        selected?.let { "${it.model} Remote" }
            ?: if (all) "All devices" else "Lumo Remote",
        selected?.kind == "tv",
        navigate,
        showBack = false,
        modifier = swipe,
    ) {
        if (multiple) {
            val names =
                roster.devices.map { row ->
                    (if (row.kind == "tv") "TV" else "Soundbar") +
                        " · " +
                        row.model +
                        if (
                            roster.devices.count { it.kind == row.kind && it.model == row.model } >
                                1
                        )
                            " · " + row.host
                        else ""
                } + "All devices"
            Row(verticalAlignment = Alignment.CenterVertically) {
                RemoteKey("‹", "Previous remote", !shell.switching) { cycle(-1) }
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    ChoiceButton(
                        "Remote",
                        names,
                        names.getOrNull(ids.indexOf(roster.selected)),
                        !shell.switching,
                    ) {
                        shell.selectDevice(ids[names.indexOf(it)])
                    }
                }
                RemoteKey("›", "Next remote", !shell.switching) { cycle(1) }
            }
        }
        if (shell.message.isNotEmpty()) Text(shell.message)
        if (model.message.isNotEmpty()) Text(model.message)
        when {
            shell.switching -> Text("Switching remote…")
            all -> {
                Row {
                    for ((id, label) in
                        listOf(
                            "power-on" to "Power on all",
                            "power-off" to "Power off all",
                        )) RemoteKey(label, enabled = !model.groupBusy) { model.group(id) }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    RemoteKey("−", "Volume down on all devices", !model.groupBusy) {
                        model.group("volume-down")
                    }
                    Text("Volume")
                    RemoteKey("+", "Volume up on all devices", !model.groupBusy) {
                        model.group("volume-up")
                    }
                }
                for (device in roster.devices) {
                    Text(device.model)
                    Text(device.host)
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
                                "Decrease TV volume share",
                                model.speakers == "On" && model.share > 0,
                            ) {
                                model.changeShare(model.share - 10)
                            }
                            Text("TV volume share · ${model.share}%")
                            RemoteKey(
                                "+",
                                "Increase TV volume share",
                                model.speakers == "On" && model.share < 100,
                            ) {
                                model.changeShare(model.share + 10)
                            }
                        }
                }
            }
            selected == null ->
                Button(onClick = { navigate("welcome") }) { Text("Set up a remote") }
            selected.kind == "tv" -> TvRemoteControls(model, shell.artworkVersion, phone, navigate)
            else -> {
                Text(selected.model, style = MaterialTheme.typography.titleLarge)
                PowerKey(model, "Soundbar")
                SoundbarControls(model, navigate)
            }
        }
    }
}

@Composable
private fun RemoteKey(
    label: String,
    description: String = label,
    enabled: Boolean = true,
    click: () -> Unit,
) {
    FilledTonalButton(
        onClick = click,
        enabled = enabled,
        modifier = Modifier.semantics { contentDescription = description },
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 7.dp),
    ) {
        Text(label)
    }
}

@Composable
internal fun PowerKey(model: DeviceRemoteModel, device: String) {
    val label =
        when (model.power) {
            "on" -> "Turn off"
            "off" -> "Turn on"
            else -> "Check power"
        }
    RemoteKey(label, "$device power · $label", !model.changingPower, model::togglePower)
}

@Composable
internal fun SoundbarControls(model: DeviceRemoteModel, navigate: (String) -> Unit) {
    val bar = model.bar
    val enabled = bar != null && !model.barOffline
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
        RemoteKey("Vol −", enabled = enabled) { model.key("volume-down") }
        RemoteKey("Mute", enabled = enabled) {
            model.changeSetting(
                "audio",
                "mute",
                if (bar?.controls?.get("mute")?.value == "On") "Off" else "On",
            )
        }
        RemoteKey("Vol +", enabled = enabled) { model.key("volume-up") }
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
        ChoiceButton("Input", bar.inputs, bar.input, enabled, select = model::selectInput)
    }
    OutlinedButton(onClick = { navigate("bar-tuning") }) { Text("Soundbar tuning") }
    model.sleep?.let { timer ->
        ChoiceButton("Sleep timer", timer.choices, timer.value, enabled && timer.enabled) {
            model.changeSetting("system", "sleep_timer", it)
        }
    }
}

@Composable
private fun TvRemoteControls(
    model: DeviceRemoteModel,
    artworkVersion: Double?,
    phone: (String) -> Unit,
    navigate: (String) -> Unit,
) {
    val enabled = model.power != "off"
    val state = model.tv
    val input = state?.inputs?.find { it.id == state.selected }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            ChoiceButton(
                "Current input",
                state?.inputs.orEmpty(),
                if (input?.id == "cast") state?.appName else input?.label,
                enabled,
                optionLabel = { choice ->
                    if (state?.inputs.orEmpty().count { it.label == choice.label } > 1)
                        "${choice.label} (${choice.id})"
                    else choice.label
                },
            ) {
                model.selectInput(it.id)
            }
        }
        PowerKey(model, "TV")
    }
    val pins = model.buttons.pins
    if (pins.isEmpty())
        TextButton(onClick = { navigate("apps") }, enabled = enabled) {
            Text("Pin apps on the Apps tab")
        }
    for (row in pins.chunked(3)) Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for (pin in row) FilterChip(
            selected = state?.app == pin.app,
            enabled = enabled,
            onClick = { model.openApp(pin.app, phone) },
            label = { Text(pin.label, maxLines = 2) },
            leadingIcon = {
                AppIcon(
                    pin.app,
                    model.buttons.custom.find { it.id == pin.app }?.url ?: artworkVersion,
                )
            },
        )
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (key in listOf("menu", "exit", "info")) RemoteKey(
            key.replaceFirstChar(Char::uppercase),
            enabled = enabled,
        ) {
            model.key(key)
        }
    }
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            RemoteKey("+", "Volume up") { model.volume("up") }
            RemoteKey("Mute") { model.volume("mute") }
            RemoteKey("−", "Volume down") { model.volume("down") }
            model.audio.find { it.name == "volume" }?.value?.let { Text(it.toString()) }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            RemoteKey("▲", "Up", enabled) { model.key("up") }
            Row {
                RemoteKey("◀", "Left", enabled) { model.key("left") }
                RemoteKey("OK", enabled = enabled) { model.key("ok") }
                RemoteKey("▶", "Right", enabled) { model.key("right") }
            }
            RemoteKey("▼", "Down", enabled) { model.key("down") }
        }
        Column {
            RemoteKey("Back", enabled = enabled) { model.key("back") }
            RemoteKey("Home", enabled = enabled) { model.key("home") }
        }
    }
    model.mode?.let { mode ->
        ChoiceButton(
            "Picture mode",
            mode.choices,
            mode.value,
            enabled && mode.enabled,
            select = model::selectMode,
        )
    }
    Row {
        model.sleep?.let { item ->
            ChoiceButton("Sleep timer", item.choices, item.value, enabled && item.enabled) {
                model.changeSetting("timers", "sleep_timer", it)
            }
        }
        RemoteKey(
            if (model.blank) "Screen on" else "Screen off",
            enabled = enabled,
            click = model::screen,
        )
    }
    var focused by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            model.text,
            model::edit,
            Modifier.weight(1f)
                .onFocusChanged {
                    if (focused && !it.isFocused) model.finishTyping()
                    focused = it.isFocused
                }
                .onPreviewKeyEvent {
                    if (
                        it.key == Key.Backspace &&
                            it.type == KeyEventType.KeyDown &&
                            model.text.isEmpty()
                    ) {
                        model.erase()
                        true
                    } else false
                },
            enabled = enabled,
            singleLine = true,
            label = { Text("Keyboard") },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        )
        RemoteKey("⌫", "Backspace on the TV", enabled, model::erase)
    }
    PlaybackControls(model, enabled)
}

@Composable
private fun PlaybackControls(model: DeviceRemoteModel, enabled: Boolean) {
    val playing = model.playing
    if (playing != null) {
        Text(playing.title)
        Text(playing.subtitle)
        var tick by remember { mutableLongStateOf(0) }
        DisposableEffect(playing, model.observedAt) {
            val handler = Handler(Looper.getMainLooper())
            val repaint =
                object : Runnable {
                    override fun run() {
                        tick++
                        handler.postDelayed(this, 1000)
                    }
                }
            if (!playing.paused) handler.postDelayed(repaint, 1000)
            onDispose { handler.removeCallbacks(repaint) }
        }
        val pos = remember(playing, model.observedAt, tick) { model.position() }
        if (playing.duration > 0) {
            var dragging by remember(playing.id) { mutableStateOf(false) }
            val slider =
                remember(playing.id, playing.duration) {
                    SliderState(pos.toFloat(), 0, 0f..playing.duration.toFloat())
                }
            SideEffect { if (!dragging) slider.value = pos.toFloat() }
            Slider(
                slider,
                {
                    dragging = true
                    slider.value = it
                },
                enabled = enabled && playing.canSeek,
                onValueChangeFinished = {
                    model.play("seek", slider.value.toDouble())
                    dragging = false
                },
            )
            fun time(value: Double): String {
                val sec = value.coerceAtLeast(0.0).roundToLong()
                return if (sec >= 3600)
                    String.format(Locale.ROOT, "%d:%02d:%02d", sec / 3600, sec / 60 % 60, sec % 60)
                else String.format(Locale.ROOT, "%d:%02d", sec / 60, sec % 60)
            }
            val shown = if (dragging) slider.value.toDouble() else pos
            Text(time(shown) + " · −" + time(playing.duration - shown))
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for ((name, label) in
            listOf(
                "back" to "Rewind",
                "play" to "Play",
                "pause" to "Pause",
                "forward" to "Fast forward",
            )) {
            if (name == "back" || name == "forward") {
                val handler = remember { Handler(Looper.getMainLooper()) }
                DisposableEffect(model.target) {
                    onDispose { handler.removeCallbacksAndMessages(null) }
                }
                Box(
                    Modifier.pointerInput(enabled, model.target) {
                            if (enabled)
                                detectTapGestures(
                                    onPress = {
                                        var held = false
                                        val repeat =
                                            object : Runnable {
                                                override fun run() {
                                                    held = true
                                                    model.play(name)
                                                    handler.postDelayed(this, 450)
                                                }
                                            }
                                        handler.postDelayed(repeat, 450)
                                        try {
                                            if (tryAwaitRelease() && !held) model.play(name)
                                        } finally {
                                            handler.removeCallbacks(repeat)
                                        }
                                    }
                                )
                        }
                        .semantics {
                            contentDescription = label
                            androidx.compose.ui.semantics.SemanticsActions.OnClick.let { action ->
                                this[action] =
                                    androidx.compose.ui.semantics.AccessibilityAction(label) {
                                        if (enabled) model.play(name)
                                        enabled
                                    }
                            }
                        }
                        .padding(10.dp)
                ) {
                    Text(if (name == "back") "◀◀" else "▶▶")
                }
            } else RemoteKey(label, enabled = enabled) { model.play(name) }
        }
    }
}
