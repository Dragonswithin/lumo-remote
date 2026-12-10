/**
 * Draws an advertised firmware control and its help or confirmation dialog on the main thread. Only
 * confirmed user input reaches the ViewModel. Draft text is transient and errors come from the
 * domain's validation and device readback.
 */
package app.lumoremote

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

@Composable
internal fun <T> ChoiceButton(
    label: String,
    choices: List<T>,
    value: String?,
    enabled: Boolean = true,
    optionLabel: (T) -> String = { it.toString() },
    select: (T) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }, enabled = enabled && choices.isNotEmpty()) {
            Text(if (value.isNullOrEmpty()) label else "$label · $value")
        }
        DropdownMenu(open, { open = false }) {
            for (choice in choices) DropdownMenuItem(
                text = { Text(optionLabel(choice)) },
                onClick = {
                    open = false
                    select(choice)
                },
            )
        }
    }
}

@Composable
internal fun SettingControl(
    kind: String,
    folder: String,
    entry: MenuEntry,
    enabled: Boolean,
    change: (String) -> Unit,
    action: (String, String) -> Unit,
    open: (String) -> Unit,
) {
    var dialog by remember(entry.name, folder) { mutableStateOf("") }
    val help = settingHelp(kind, folder, entry.name)
    val writable = enabled && entry.enabled && !entry.fixed
    val value = entry.value
    val label = entry.label
    key(folder, entry.name) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (entry.kind == ControlKind.MENU || entry.kind == ControlKind.ACTION)
                OutlinedButton(
                    onClick = {
                        if (entry.kind == ControlKind.MENU) entry.path?.let(open)
                        else dialog = "action"
                    },
                    enabled = writable,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(label)
                }
            else Text(label, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            if (help != null) TextButton(onClick = { dialog = "help" }) { Text("Info") }
        }
        when {
            entry.fixed || entry.kind == ControlKind.INFO -> Text(value ?: "Unavailable")
            entry.kind == ControlKind.CHOICE ->
                ChoiceButton(label, entry.choices, value, writable, select = change)
            entry.kind == ControlKind.TEXT ->
                OutlinedButton(onClick = { dialog = "value" }, enabled = writable) {
                    Text("Rename · " + value.orEmpty())
                }
            entry.kind == ControlKind.RANGE -> {
                val low = entry.min ?: return
                val high = entry.max ?: return
                val step = entry.step ?: return
                val current = value?.toIntOrNull() ?: low
                if (high > low && step > 0) {
                    val slider =
                        remember(current, low, high) {
                            SliderState(current.toFloat(), 0, low.toFloat()..high.toFloat())
                        }
                    Slider(
                        slider,
                        { slider.value = it },
                        enabled = writable,
                        onValueChangeFinished = {
                            val n =
                                (low + ((slider.value - low) / step).roundToInt().toLong() * step)
                                    .coerceIn(low.toLong(), high.toLong())
                            change(n.toString())
                        },
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(
                            onClick = { change((current - step).coerceAtLeast(low).toString()) },
                            enabled = writable && current > low,
                        ) {
                            Text("−")
                        }
                        OutlinedButton(onClick = { dialog = "value" }, enabled = writable) {
                            Text(slider.value.roundToInt().toString())
                        }
                        TextButton(
                            onClick = { change((current + step).coerceAtMost(high).toString()) },
                            enabled = writable && current < high,
                        ) {
                            Text("+")
                        }
                        Text("$low to $high")
                    }
                }
            }
        }
        if (dialog.isNotEmpty()) {
            var input by
                remember(dialog) { mutableStateOf(if (dialog == "value") value.orEmpty() else "") }
            AlertDialog(
                onDismissRequest = { dialog = "" },
                title = { Text(label) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        when (dialog) {
                            "help" -> Text(help.orEmpty())
                            "action" -> Text(entry.confirm.orEmpty())
                        }
                        if (
                            dialog == "value" ||
                                dialog == "action" && (entry.typed != null || entry.named != null)
                        )
                            OutlinedTextField(
                                input,
                                { input = it },
                                label = {
                                    Text(
                                        entry.typed?.let { "Type $it" }
                                            ?: if (
                                                entry.named != null ||
                                                    entry.kind == ControlKind.TEXT
                                            )
                                                "Name"
                                            else "Value"
                                    )
                                },
                                singleLine = true,
                            )
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            val choice = dialog
                            dialog = ""
                            if (choice == "value") change(input)
                            if (choice == "action")
                                action(
                                    if (entry.typed != null) input else "",
                                    if (entry.named != null) input else "",
                                )
                        },
                        enabled =
                            dialog != "action" ||
                                (entry.typed == null || input == entry.typed) &&
                                    (entry.named == null || printableName(input.trim())),
                    ) {
                        Text(if (dialog == "help") "Close" else "Confirm")
                    }
                },
                dismissButton = {
                    if (dialog != "help") TextButton(onClick = { dialog = "" }) { Text("Cancel") }
                },
            )
        }
    }
}
