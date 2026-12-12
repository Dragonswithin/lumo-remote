/**
 * Draws firmware controls, inline power-mode guidance and dialogs on the main thread. Only
 * confirmed user input reaches the ViewModel. Draft text is transient and errors come from the
 * domain's validation and device readback.
 */
package app.lumoremote

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        SettingsNote(label)
        Box(Modifier.fillMaxWidth()) {
            SettingsButton(
                (value?.takeIf { it.isNotEmpty() } ?: "Choose…") + "  ▾",
                { open = true },
                Modifier.fillMaxWidth(),
                enabled && choices.isNotEmpty(),
            )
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
    val inlineHelp = kind == "tv" && entry.name == "power_mode"
    val writable = enabled && entry.enabled && !entry.fixed
    val value = entry.value
    val label = entry.label
    key(folder, entry.name) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            when {
                entry.kind == ControlKind.MENU ->
                    SettingsLink(
                        label,
                        { entry.path?.let(open) },
                        enabled = writable,
                        modifier = Modifier.weight(1f),
                    )
                entry.kind == ControlKind.ACTION ->
                    SettingsButton(label, { dialog = "action" }, Modifier.weight(1f), writable)
                entry.kind != ControlKind.CHOICE || entry.fixed || entry.name == "tv_speakers" ->
                    Text(label, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                else ->
                    Box(Modifier.weight(1f)) {
                        ChoiceButton(label, entry.choices, value, writable, select = change)
                    }
            }
            if (entry.fixed || entry.kind == ControlKind.INFO)
                SettingsNote(value ?: "Unavailable", Modifier.weight(1f))
            if (help != null && !inlineHelp) SettingHelpButton(label, help)
        }
        if (inlineHelp && help != null) SettingsNote(help)
        when {
            entry.fixed -> Unit
            entry.kind == ControlKind.CHOICE && entry.name == "tv_speakers" ->
                SettingsChoices(entry.choices, value, writable, change)
            entry.kind == ControlKind.TEXT ->
                SettingsButton(
                    "Rename · " + value.orEmpty(),
                    { dialog = "value" },
                    enabled = writable,
                )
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
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        SettingsButton(
                            "−",
                            { change((current - step).coerceAtLeast(low).toString()) },
                            enabled = writable && current > low,
                        )
                        Slider(
                            slider,
                            { slider.value = it },
                            modifier = Modifier.weight(1f),
                            enabled = writable,
                            onValueChangeFinished = {
                                val n =
                                    (low +
                                            ((slider.value - low) / step).roundToInt().toLong() *
                                                step)
                                        .coerceIn(low.toLong(), high.toLong())
                                change(n.toString())
                            },
                        )
                        SettingsButton(
                            slider.value.roundToInt().toString(),
                            { dialog = "value" },
                            enabled = writable,
                        )
                        SettingsButton(
                            "+",
                            { change((current + step).coerceAtMost(high).toString()) },
                            enabled = writable && current < high,
                        )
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
                        if (dialog == "action") Text(entry.confirm.orEmpty())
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
                        Text("Confirm")
                    }
                },
                dismissButton = { TextButton(onClick = { dialog = "" }) { Text("Cancel") } },
            )
        }
    }
}

@Composable
internal fun SettingHelpButton(label: String, help: String) {
    var open by remember(label) { mutableStateOf(false) }
    Box {
        TextButton(
            onClick = { open = true },
            modifier = Modifier.width(44.dp),
            contentPadding = PaddingValues(0.dp),
        ) {
            Text("ⓘ", Modifier.semantics { contentDescription = "About $label" }, fontSize = 20.sp)
        }
        DropdownMenu(
            open,
            { open = false },
            modifier = Modifier.widthIn(max = 300.dp),
            shape = keyShape,
            containerColor = androidx.compose.ui.graphics.Color(0xFF24352B),
        ) {
            Text(
                help,
                Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}
