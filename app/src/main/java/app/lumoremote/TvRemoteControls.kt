/**
 * Displays the TV's input, pinned apps, handset keys and keyboard on the main thread. Transient
 * focus and popovers stay on screen. The remote model delivers input and reports device failures.
 */
package app.lumoremote

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal val DevicePower.tvControlsNotice: String?
    get() = when (this) {
        DevicePower.ON -> null
        DevicePower.OFF -> "The TV is off. Use the power button on the Remote tab to turn it on."
        DevicePower.UNKNOWN -> "TV controls are available when the TV is on and connected."
    }

@Composable
internal fun TvRemoteControls(
    model: DeviceRemoteModel,
    hasVolumeBar: Boolean,
    artworkVersion: Double?,
    phone: (String) -> Unit,
    navigate: (String) -> Unit,
) {
    val enabled = !model.tvControlsLocked
    val state = model.tv.takeIf { enabled }
    val inputs = state?.inputs.orEmpty()
    val input = inputs.find { it.id == state?.selected }
    val source = if (input?.id == "cast") state?.appName ?: input.label else input?.label
    var showInputs by remember(model.target, enabled) { mutableStateOf(false) }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1f).padding(end = 10.dp)) {
                InputDisplay(source, enabled && !model.changingInput && inputs.isNotEmpty()) {
                    model.loadInputOptions()
                    showInputs = true
                }
            }
            PowerKey(model, "TV")
        }
        if (showInputs && enabled && inputs.isNotEmpty())
            HandsetPicker(
                "TV inputs",
                model.inputOptions,
                model.inputOptions?.find { it.selected },
                maxWidth,
                false,
                { showInputs = false },
                { model.selectInput(it.id, it.uhd) },
                { it.label },
            )
    }
    if (model.tvPowerUnreachable)
        AlertDialog(
            onDismissRequest = model::dismissPowerNotice,
            title = { Text("Lumo can’t connect to the TV") },
            text = { Text("Use the power button on the TV to turn it on.") },
            confirmButton = {
                TextButton(onClick = model::dismissPowerNotice) { Text("OK") }
            },
        )
    val buttons = model.buttons
    if (buttons.pins.isEmpty())
        TextButton(onClick = { navigate("apps") }, enabled = enabled) {
            Text("Pin apps on the Apps tab")
        }
    for (pins in buttons.pins.chunked(3)) Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        for (pin in pins) {
            val custom = buttons.custom.find { it.id == pin.app }
            ConsoleButton(
                { model.openApp(pin.app, phone) },
                Modifier.weight(1f).heightIn(min = 46.dp),
                enabled || buttons.phoneUrl(pin.app) != null,
                fill = if (state?.app == pin.app) litFill else keyFill,
            ) {
                Row(Modifier.padding(5.dp), verticalAlignment = Alignment.CenterVertically) {
                    AppIcon(
                        pin.app,
                        custom?.url ?: artworkVersion,
                        Modifier.padding(end = 4.dp).size(18.dp).clip(RoundedCornerShape(4.dp)),
                    )
                    KeyLabel(buttons.buttonLabel(pin.app, pin.label), Modifier.weight(1f))
                }
            }
        }
        repeat(3 - pins.size) { Spacer(Modifier.weight(1f)) }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (key in listOf("menu", "exit", "info")) RemoteKey(
            key.replaceFirstChar(Char::uppercase),
            enabled = enabled,
            modifier = Modifier.weight(1f),
        ) {
            model.key(key)
        }
    }
    TvNavigationPad(model, enabled, enabled || hasVolumeBar)
    HorizontalDivider(color = Color(0xFF566058))
    KeyboardRow(model, enabled)
    HorizontalDivider(color = Color(0xFF566058))
    PlaybackControls(model, enabled)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun KeyboardRow(model: DeviceRemoteModel, enabled: Boolean) {
    var focused by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val imeVisible = WindowInsets.isImeVisible
    var sawKeyboard by remember { mutableStateOf(false) }
    LaunchedEffect(focused, imeVisible, enabled) {
        if (focused && (!enabled || sawKeyboard && !imeVisible)) focus.clearFocus()
        sawKeyboard = focused && imeVisible
    }
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OutlinedTextField(
            model.text,
            model::edit,
            Modifier.weight(1f)
                .alpha(if (enabled) 1f else .35f)
                .keyFace(if (focused) litFill else keyFill)
                .heightIn(min = 48.dp)
                .semantics { contentDescription = "Keyboard" }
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
            textStyle = TextStyle(color = keyInk, fontSize = 16.sp),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
            colors =
                OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = Color.Transparent,
                    unfocusedBorderColor = Color.Transparent,
                    disabledBorderColor = Color.Transparent,
                ),
            placeholder = {
                if (!focused)
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement =
                            Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
                    ) {
                        RemoteIcon(R.drawable.remote_keyboard, size = 17.dp)
                        KeyLabel("Keyboard")
                    }
            },
        )
        ConsoleButton(model::erase, Modifier.size(52.dp, 46.dp), enabled, "Backspace on the TV") {
            RemoteIcon(R.drawable.remote_erase)
        }
    }
}
